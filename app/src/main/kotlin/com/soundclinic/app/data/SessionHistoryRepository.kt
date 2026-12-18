package com.soundclinic.app.data

import com.soundclinic.model.AnalysisReport
import com.soundclinic.model.IssueCategory
import com.soundclinic.model.IssueSeverity
import java.io.File
import java.io.IOException
import java.nio.charset.StandardCharsets
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/**
 * Thread-safe, atomic local file repository for persisting SoundClinic practice sessions
 * (`index.json` + `<sessionId>.json`) with strict session ID validation and automatic LRU pruning.
 */
class SessionHistoryRepository(
    private val sessionsDir: File,
    private val maxSessions: Int = MAX_SESSIONS,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO
) {
    init {
        require(maxSessions >= 1) { "maxSessions must be >= 1, was $maxSessions" }
    }

    private val mutex = Mutex()

    /**
     * Returns persisted session summaries ordered newest-first (`savedAtEpochMs` descending).
     * Gracefully returns an empty list if `index.json` is missing or corrupted.
     */
    suspend fun listSummaries(): List<SessionSummary> = withContext(ioDispatcher) {
        mutex.withLock {
            readIndexSummariesLocked()
        }
    }

    /**
     * Atomically saves `<report.id>.json` and updates `index.json`, pruning oldest sessions
     * (and removing their JSON files) whenever stored sessions exceed [maxSessions].
     *
     * @throws IllegalArgumentException if [report.id] violates [isValidSessionId].
     */
    suspend fun saveSession(
        report: AnalysisReport,
        healthScore: Int,
        savedAtEpochMs: Long = System.currentTimeMillis()
    ): SessionSummary = withContext(ioDispatcher) {
        require(isValidSessionId(report.id)) {
            "Invalid sessionId '${report.id}': must match ^[A-Za-z0-9_-]{1,64}$"
        }
        mutex.withLock {
            ensureDirectoryLocked()
            val targetReportFile = resolveSessionFileLocked(report.id)
                ?: throw IllegalArgumentException("Rejected unsafe session path for '${report.id}'")

            val summary = SessionSummary(
                id = report.id,
                savedAtEpochMs = savedAtEpochMs,
                scoreTitle = report.scoreTitle,
                audioFileName = report.audioFileName,
                mode = report.mode,
                healthScore = healthScore.coerceIn(0, 100),
                harmonyCount = report.issues.count { it.category == IssueCategory.HARMONY },
                rhythmCount = report.issues.count { it.category == IssueCategory.RHYTHM },
                criticalCount = report.issues.count { it.severity == IssueSeverity.CRITICAL },
                overallPitchDriftCents = report.overallPitchDriftCents?.takeIf { it.isFinite() },
                averageBpm = report.averageBpm?.takeIf { it.isFinite() && it > 0.0 },
                expectedBpm = report.expectedBpm?.takeIf { it.isFinite() && it > 0.0 },
                totalMeasures = report.totalMeasures.coerceAtLeast(0)
            )

            // 1. Atomically write full diagnostic report payload.
            val reportJson = SessionJsonCodec.encodeReport(report)
            writeAtomically(targetReportFile, reportJson)

            // 2. Merge into index, sort newest-first, and prune beyond maxSessions.
            val existing = readIndexSummariesLocked()
            val merged = buildList(existing.size + 1) {
                add(summary)
                for (item in existing) {
                    if (item.id != summary.id) {
                        add(item)
                    }
                }
            }.sortedByDescending { it.savedAtEpochMs }

            val kept = merged.take(maxSessions)
            val pruned = if (merged.size > maxSessions) merged.drop(maxSessions) else emptyList()

            // 3. Atomically persist updated index before removing pruned report files.
            val indexFile = File(sessionsDir, INDEX_FILE_NAME)
            writeAtomically(indexFile, SessionJsonCodec.encodeSummaries(kept))

            for (old in pruned) {
                resolveSessionFileLocked(old.id)?.let { oldFile ->
                    runCatching { oldFile.delete() }
                }
            }

            summary
        }
    }

    /**
     * Loads a previously persisted [AnalysisReport] by [sessionId].
     * Returns `null` if [sessionId] is invalid, the file does not exist, or the JSON is corrupted.
     */
    suspend fun loadReport(sessionId: String): AnalysisReport? = withContext(ioDispatcher) {
        if (!isValidSessionId(sessionId)) return@withContext null
        mutex.withLock {
            val file = resolveSessionFileLocked(sessionId) ?: return@withLock null
            if (!file.exists() || !file.isFile) return@withLock null
            val rawJson = runCatching { file.readText(StandardCharsets.UTF_8) }.getOrNull()
                ?: return@withLock null
            SessionJsonCodec.decodeReportOrNull(rawJson)
        }
    }

    /**
     * Deletes a session from `index.json` and removes `<sessionId>.json`.
     * Rejects invalid/path-traversal IDs and returns `false` without touching the filesystem.
     */
    suspend fun deleteSession(sessionId: String): Boolean = withContext(ioDispatcher) {
        if (!isValidSessionId(sessionId)) return@withContext false
        mutex.withLock {
            val existing = readIndexSummariesLocked()
            val remaining = existing.filter { it.id != sessionId }
            val removedFromIndex = remaining.size != existing.size

            if (removedFromIndex) {
                ensureDirectoryLocked()
                val indexFile = File(sessionsDir, INDEX_FILE_NAME)
                writeAtomically(indexFile, SessionJsonCodec.encodeSummaries(remaining))
            }

            val reportFile = resolveSessionFileLocked(sessionId)
            val deletedFile = reportFile != null && reportFile.exists() && runCatching { reportFile.delete() }.getOrDefault(false)

            removedFromIndex || deletedFile
        }
    }

    // -------------------------------------------------------------------------
    // Internal Helpers (called while holding mutex)
    // -------------------------------------------------------------------------

    private fun ensureDirectoryLocked() {
        if (!sessionsDir.exists()) {
            sessionsDir.mkdirs()
        }
    }

    private fun readIndexSummariesLocked(): List<SessionSummary> {
        val indexFile = File(sessionsDir, INDEX_FILE_NAME)
        if (!indexFile.exists() || !indexFile.isFile) return emptyList()
        val rawJson = runCatching { indexFile.readText(StandardCharsets.UTF_8) }.getOrNull()
            ?: return emptyList()
        val decoded = SessionJsonCodec.decodeSummariesOrNull(rawJson) ?: return emptyList()
        return decoded
            .filter { isValidSessionId(it.id) }
            .sortedByDescending { it.savedAtEpochMs }
    }

    private fun resolveSessionFileLocked(sessionId: String): File? {
        if (!isValidSessionId(sessionId)) return null
        val candidate = File(sessionsDir, "$sessionId.json")
        return try {
            val canonicalDir = sessionsDir.canonicalFile
            val canonicalCandidate = candidate.canonicalFile
            if (canonicalCandidate.parentFile == canonicalDir) {
                candidate
            } else {
                null
            }
        } catch (_: IOException) {
            null
        }
    }

    private fun writeAtomically(target: File, content: String) {
        val parent = target.parentFile ?: sessionsDir
        if (!parent.exists()) {
            parent.mkdirs()
        }
        val tmpFile = File(parent, "${target.name}.${System.nanoTime()}.tmp")
        try {
            tmpFile.writeText(content, StandardCharsets.UTF_8)
            try {
                Files.move(
                    tmpFile.toPath(),
                    target.toPath(),
                    StandardCopyOption.REPLACE_EXISTING,
                    StandardCopyOption.ATOMIC_MOVE
                )
            } catch (_: AtomicMoveNotSupportedException) {
                Files.move(
                    tmpFile.toPath(),
                    target.toPath(),
                    StandardCopyOption.REPLACE_EXISTING
                )
            }
        } finally {
            if (tmpFile.exists()) {
                runCatching { tmpFile.delete() }
            }
        }
    }

    companion object {
        const val MAX_SESSIONS: Int = 50
        private const val INDEX_FILE_NAME: String = "index.json"
        private val SESSION_ID_REGEX: Regex = Regex("^[A-Za-z0-9_-]{1,64}$")

        /**
         * Strictly validates session identifiers to prevent path traversal (`../`, `/`, `\`).
         */
        fun isValidSessionId(sessionId: String): Boolean =
            SESSION_ID_REGEX.matches(sessionId)
    }
}
