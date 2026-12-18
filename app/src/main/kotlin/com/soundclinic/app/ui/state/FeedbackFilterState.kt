package com.soundclinic.app.ui.state

import com.soundclinic.model.ClinicIssue
import com.soundclinic.model.IssueCategory
import com.soundclinic.model.IssueSeverity
import com.soundclinic.model.IssueType
import com.soundclinic.model.ScorePart
import kotlin.math.abs

const val DEFAULT_MAX_ISSUES_PER_CATEGORY = 10

/**
 * Filter criteria applied to diagnostic issues across the score canvas,
 * PDF overlay, piano roll, and tabular issue list.
 */
data class FeedbackFilterState(
    val categoryFilter: IssueCategory? = null,
    val severityFilter: IssueSeverity? = null,
    val partFilter: String? = null,
    val unresolvedOnly: Boolean = false,
    val maxIssuesPerCategory: Int? = DEFAULT_MAX_ISSUES_PER_CATEGORY
) {
    val isActive: Boolean
        get() = categoryFilter != null ||
            severityFilter != null ||
            !partFilter.isNullOrBlank() ||
            unresolvedOnly

    val isTopNLimited: Boolean
        get() = maxIssuesPerCategory != null
}

private val CHRONOLOGICAL_ISSUE_COMPARATOR: Comparator<ClinicIssue> =
    compareBy<ClinicIssue>(
        { it.measureNumber },
        { it.beatInMeasure },
        { if (it.severity == IssueSeverity.CRITICAL) 0 else 1 },
        { it.id }
    )

/**
 * Computes a deterministic fallback impact score for an issue when no explicit
 * model-level impact score is supplied.
 */
fun computeDefaultIssueImpactScore(issue: ClinicIssue): Double {
    val severityBase = if (issue.severity == IssueSeverity.CRITICAL) 100.0 else 40.0
    val durationSec = (issue.scoreEndSec - issue.scoreStartSec)
        .takeIf { it.isFinite() && it > 0.0 } ?: 0.0
    val durationBonus = (durationSec * 12.0).coerceIn(0.0, 40.0)
    val deviationMagnitude = when {
        issue.deviationCents != null && issue.deviationCents!!.isFinite() ->
            abs(issue.deviationCents!!).coerceAtMost(150.0)
        issue.deviationMs != null && issue.deviationMs!!.isFinite() ->
            (abs(issue.deviationMs!!) * 0.5).coerceAtMost(150.0)
        issue.localBpm != null && issue.expectedBpm != null &&
            issue.localBpm!!.isFinite() && issue.expectedBpm!!.isFinite() &&
            issue.expectedBpm!! > 0.0 ->
            (abs(issue.localBpm!! - issue.expectedBpm!!) / issue.expectedBpm!! * 400.0).coerceAtMost(150.0)
        issue.type == IssueType.HARMONY_WRONG_TONE -> 80.0
        issue.type == IssueType.HARMONY_MISSING_TONE -> 65.0
        issue.type == IssueType.HARMONY_UNISON_SPREAD -> 55.0
        else -> 30.0
    }
    return severityBase + deviationMagnitude + durationBonus
}

/**
 * Selects up to [maxPerCategory] highest-impact issues per [IssueCategory]
 * (`HARMONY` and `RHYTHM`) and returns the combined selection sorted chronologically
 * by `(measureNumber, beatInMeasure, severity, id)`.
 *
 * - `maxPerCategory == null`: keeps all issues sorted chronologically.
 * - `maxPerCategory <= 0`: returns an empty list.
 * - Within each category, issues are ranked by:
 *   1. `severity` (`CRITICAL` before `WARNING`),
 *   2. impact score DESC (non-finite scores treated as `0.0`),
 *   3. `measureNumber` ASC,
 *   4. `beatInMeasure` ASC,
 *   5. `id` ASC.
 */
fun applyCategoryTopN(
    issues: List<ClinicIssue>,
    maxPerCategory: Int?,
    impactScoreProvider: (ClinicIssue) -> Double = ::computeDefaultIssueImpactScore
): List<ClinicIssue> {
    if (maxPerCategory == null) {
        return issues.sortedWith(CHRONOLOGICAL_ISSUE_COMPARATOR)
    }
    if (maxPerCategory <= 0 || issues.isEmpty()) {
        return emptyList()
    }

    val safeImpact: (ClinicIssue) -> Double = { issue ->
        val raw = impactScoreProvider(issue)
        if (raw.isFinite()) raw else 0.0
    }
    val rankComparator = compareBy<ClinicIssue>(
        { if (it.severity == IssueSeverity.CRITICAL) 0 else 1 },
        { -safeImpact(it) },
        { it.measureNumber },
        { it.beatInMeasure },
        { it.id }
    )

    val byCategory = issues.groupBy { it.category }
    val maxCapacity = minOf(
        issues.size.toLong(),
        maxPerCategory.toLong() * IssueCategory.entries.size.toLong()
    ).toInt()
    val selected = ArrayList<ClinicIssue>(maxCapacity)
    for (category in IssueCategory.entries) {
        val bucket = byCategory[category] ?: continue
        selected.addAll(bucket.sortedWith(rankComparator).take(maxPerCategory))
    }
    return selected.sortedWith(CHRONOLOGICAL_ISSUE_COMPARATOR)
}

/**
 * Filters and deterministically sorts [issues] by measure number, beat in measure,
 * severity (`CRITICAL` before `WARNING`), and issue ID, optionally capping each
 * [IssueCategory] to [maxIssuesPerCategory] top-ranked items.
 */
fun filterIssues(
    issues: List<ClinicIssue>,
    categoryFilter: IssueCategory? = null,
    severityFilter: IssueSeverity? = null,
    partFilter: String? = null,
    unresolvedOnly: Boolean = false,
    resolvedIssueIds: Set<String> = emptySet(),
    maxIssuesPerCategory: Int? = null
): List<ClinicIssue> {
    val normalizedPart = partFilter?.trim()?.takeIf { it.isNotEmpty() }
    val filtered = issues
        .asSequence()
        .filter { issue ->
            categoryFilter == null || issue.category == categoryFilter
        }
        .filter { issue ->
            severityFilter == null || issue.severity == severityFilter
        }
        .filter { issue ->
            if (normalizedPart == null) {
                true
            } else {
                issue.attributedParts.any { part ->
                    part.equals(normalizedPart, ignoreCase = true)
                }
            }
        }
        .filter { issue ->
            !unresolvedOnly || issue.id !in resolvedIssueIds
        }
        .toList()

    return applyCategoryTopN(
        issues = filtered,
        maxPerCategory = maxIssuesPerCategory
    )
}

/** Convenience overload accepting [FeedbackFilterState]. */
fun filterIssues(
    issues: List<ClinicIssue>,
    filterState: FeedbackFilterState,
    resolvedIssueIds: Set<String> = emptySet()
): List<ClinicIssue> = filterIssues(
    issues = issues,
    categoryFilter = filterState.categoryFilter,
    severityFilter = filterState.severityFilter,
    partFilter = filterState.partFilter,
    unresolvedOnly = filterState.unresolvedOnly,
    resolvedIssueIds = resolvedIssueIds,
    maxIssuesPerCategory = filterState.maxIssuesPerCategory
)

/**
 * Selects the preferred issue to highlight when tapping [measureNumber]:
 * 1. First prefers the first deterministically sorted issue matching [filterState] (including Top-N)
 *    and [resolvedIssueIds],
 * 2. Next prefers the first issue matching active filters WITHOUT the Top-N cap
 *    (`filterState.copy(maxIssuesPerCategory = null)`) so active filters like `unresolvedOnly`
 *    still take precedence for measures outside the Top-N cut,
 * 3. Finally falls back to the chronologically earliest unfiltered issue in [measureNumber].
 */
fun selectPreferredIssueForMeasure(
    issues: List<ClinicIssue>,
    measureNumber: Int,
    filterState: FeedbackFilterState,
    resolvedIssueIds: Set<String> = emptySet()
): ClinicIssue? {
    val topNMatch = filterIssues(
        issues = issues,
        filterState = filterState,
        resolvedIssueIds = resolvedIssueIds
    ).firstOrNull { it.measureNumber == measureNumber }
    if (topNMatch != null) return topNMatch

    if (filterState.maxIssuesPerCategory != null) {
        val activeFilterMatch = filterIssues(
            issues = issues,
            filterState = filterState.copy(maxIssuesPerCategory = null),
            resolvedIssueIds = resolvedIssueIds
        ).firstOrNull { it.measureNumber == measureNumber }
        if (activeFilterMatch != null) return activeFilterMatch
    }

    return issues
        .asSequence()
        .filter { it.measureNumber == measureNumber }
        .minWithOrNull(CHRONOLOGICAL_ISSUE_COMPARATOR)
}

/**
 * Collects distinct attributed part names appearing in [issues] in stable display order.
 */
fun extractAttributedPartNames(issues: List<ClinicIssue>): List<String> {
    val seen = LinkedHashSet<String>()
    for (issue in issues) {
        for (part in issue.attributedParts) {
            val trimmed = part.trim()
            if (trimmed.isNotEmpty()) {
                seen.add(trimmed)
            }
        }
    }
    return seen.toList()
}

/**
 * Derives part filter chip labels in exact [scoreParts] score order (e.g. `Lead` through `Bass`),
 * appending any extra attributed part names not found in [scoreParts], and falling back to
 * [extractAttributedPartNames] when [scoreParts] is empty (e.g. audio-only mode).
 */
fun extractOrderedPartFilterNames(
    issues: List<ClinicIssue>,
    scoreParts: List<ScorePart>
): List<String> {
    if (scoreParts.isEmpty()) {
        return extractAttributedPartNames(issues)
    }

    val ordered = ArrayList<String>(scoreParts.size)
    val seenLower = HashSet<String>()
    val aliasLower = HashSet<String>()

    for (part in scoreParts) {
        val canonical = part.name.trim()
        if (canonical.isNotEmpty() && seenLower.add(canonical.lowercase())) {
            ordered.add(canonical)
        }
        val shortTrim = part.shortName.trim()
        if (shortTrim.isNotEmpty()) aliasLower.add(shortTrim.lowercase())
        val idTrim = part.id.trim()
        if (idTrim.isNotEmpty()) aliasLower.add(idTrim.lowercase())
    }

    for (attr in extractAttributedPartNames(issues)) {
        val key = attr.lowercase()
        if (key !in seenLower && key !in aliasLower) {
            seenLower.add(key)
            ordered.add(attr)
        }
    }

    return ordered
}

/**
 * Cycles deterministically to the previous (`forward = false`) or next (`forward = true`)
 * issue in [visibleIssues], wrapping cleanly around the list boundaries.
 */
fun findAdjacentIssue(
    visibleIssues: List<ClinicIssue>,
    currentIssueId: String?,
    currentMeasureNumber: Int?,
    forward: Boolean
): ClinicIssue? {
    if (visibleIssues.isEmpty()) return null
    if (currentIssueId != null) {
        val currentIdx = visibleIssues.indexOfFirst { it.id == currentIssueId }
        if (currentIdx >= 0) {
            val nextIdx = if (forward) {
                (currentIdx + 1) % visibleIssues.size
            } else {
                (currentIdx - 1 + visibleIssues.size) % visibleIssues.size
            }
            return visibleIssues[nextIdx]
        }
    }
    if (currentMeasureNumber != null) {
        return if (forward) {
            visibleIssues.firstOrNull { it.measureNumber > currentMeasureNumber } ?: visibleIssues.first()
        } else {
            visibleIssues.lastOrNull { it.measureNumber < currentMeasureNumber } ?: visibleIssues.last()
        }
    }
    return if (forward) visibleIssues.first() else visibleIssues.last()
}
