package com.soundclinic.app

import android.Manifest
import android.graphics.Color
import android.graphics.Paint
import android.graphics.pdf.PdfDocument
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isEnabled
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onLast
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.rule.GrantPermissionRule
import com.soundclinic.app.audio.WavCodec
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileOutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlin.math.PI
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.sin
import org.junit.Rule
import org.junit.Test
import org.junit.rules.ExternalResource
import org.junit.runner.RunWith

/**
 * Live Jetpack Compose Instrumented End-to-End tests executed against [MainActivity].
 *
 * Uses a self-contained synthetic rehearsal fixture (`fixture.mxl`, `fixture.pdf`, `fixture.wav`)
 * generated into app-scoped external storage prior to Activity launch so every test executes
 * deterministically with zero skips on any clean emulator or physical device.
 */
@RunWith(AndroidJUnit4::class)
class SoundClinicInstrumentedTest {

    @get:Rule(order = 0)
    val recordPermissionRule: GrantPermissionRule =
        GrantPermissionRule.grant(Manifest.permission.RECORD_AUDIO)

    @get:Rule(order = 1)
    val fixtureRule: ExternalResource = object : ExternalResource() {
        override fun before() {
            val targetContext = InstrumentationRegistry.getInstrumentation().targetContext
            val samplesDir = targetContext.getExternalFilesDir("samples")
                ?: error("Unable to resolve app-scoped external samples directory")
            SyntheticFixtureGenerator.writeFixtureSet(samplesDir)
        }
    }

    @get:Rule(order = 2)
    val composeRule = createAndroidComposeRule<MainActivity>()

    @Test
    fun homeScreen_displaysSwissSectionsSensitivityAndPitchPipe() {
        composeRule.onNodeWithText("SoundClinic").assertIsDisplayed()
        composeRule.onNodeWithText("楽譜・MIDI").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithText("練習音源・録音").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithText("診断設定").performScrollTo().assertIsDisplayed()

        // Verify all 3 sensitivity presets and switch between 実践 and 標準
        composeRule.onNodeWithText("厳格").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithText("標準").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithText("実践").performScrollTo().assertIsDisplayed()

        composeRule.onNodeWithText("実践").performClick()
        composeRule.onNodeWithText("初見・音取り・ライブ向け", substring = true)
            .performScrollTo()
            .assertIsDisplayed()

        composeRule.onNodeWithText("標準").performScrollTo().performClick()
        composeRule.onNodeWithText("通常練習のバランス基準", substring = true)
            .performScrollTo()
            .assertIsDisplayed()

        // Verify Pitch Pipe collapse/expand toggle and C / B♭ keys
        composeRule.onNodeWithText("音取りピッチパイプ").performScrollTo().assertIsDisplayed()
        if (composeRule.onAllNodes(hasText("閉じる")).fetchSemanticsNodes().isNotEmpty()) {
            composeRule.onNodeWithText("閉じる").performScrollTo().performClick()
            waitForText("開く", timeoutMillis = 3_000L)
        }
        composeRule.onNodeWithText("開く").performScrollTo().performClick()
        composeRule.onNodeWithText("C").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithText("B♭").performScrollTo().assertIsDisplayed()

        // Verify 4-beat count-in toggle state transitions cleanly: OFF -> ON -> OFF
        composeRule.onNode(hasText("4拍カウントイン") and hasText("OFF"))
            .performScrollTo()
            .assertIsDisplayed()
            .performClick()
        composeRule.onNode(hasText("4拍カウントイン") and hasText("ON"))
            .assertIsDisplayed()
            .performClick()
        composeRule.onNode(hasText("4拍カウントイン") and hasText("OFF"))
            .assertIsDisplayed()
    }

    @Test
    fun inAppRecording_capturesWavAndRunsAudioOnlyAnalysis() {
        composeRule.onNodeWithText("録音開始").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithText("録音開始").performClick()

        // Wait for AudioRecord to enter active recording state and capture 1.8 seconds of WAV audio
        waitForText("録音停止", timeoutMillis = 5_000L)
        Thread.sleep(1_800L)

        composeRule.onNodeWithText("録音停止").performScrollTo().performClick()

        // Wait for WAV finalization and verify primary analysis CTA becomes enabled
        composeRule.waitUntil(timeoutMillis = 8_000L) {
            composeRule.onAllNodes(hasText("録音開始")).fetchSemanticsNodes().isNotEmpty() &&
                composeRule.onAllNodes(hasText("解析を開始") and isEnabled())
                    .fetchSemanticsNodes()
                    .isNotEmpty()
        }
        composeRule.onNodeWithText("解析を開始").assertIsEnabled().performClick()

        // Wait up to 20s for Audio-Only FeedbackScreen to complete with zero crashes
        waitForText("表示設定", timeoutMillis = 20_000L)
        composeRule.onNodeWithTag("display_settings_toggle").assertIsDisplayed().performClick()
        waitForText("全体ピッチ", timeoutMillis = 5_000L)
        composeRule.onNodeWithText("全体ピッチ").assertIsDisplayed()
        composeRule.onNodeWithText("音響単独診断", substring = true).assertIsDisplayed()
    }

    @Test
    fun sampleSong_endToEndAllTabsAndCheckOff() {
        waitForText("サンプル曲を読込", timeoutMillis = 8_000L)
        composeRule.onNodeWithText("サンプル曲を読込").performScrollTo().performClick()

        waitForText(FIXTURE_TITLE, substring = true, timeoutMillis = 15_000L)
        composeRule.waitUntil(timeoutMillis = 10_000L) {
            composeRule.onAllNodes(hasText("解析を開始") and isEnabled())
                .fetchSemanticsNodes()
                .isNotEmpty()
        }
        composeRule.onNodeWithText("解析を開始").performClick()

        // Wait up to 45s for full Score-Guided + PDF DSP analysis to finish
        waitForText("表示設定", timeoutMillis = 45_000L)
        composeRule.onNodeWithTag("display_settings_toggle").assertIsDisplayed().performClick()
        waitForText("平均 / 基準BPM", timeoutMillis = 5_000L)
        composeRule.onNodeWithText("平均 / 基準BPM").assertIsDisplayed()
        composeRule.onNodeWithTag("top_n_issue_slider").assertIsDisplayed()
        composeRule.onNodeWithTag("display_settings_toggle").performClick()

        // 1. Score tab defaults to Piano-Roll, supports switching to Staff, full-song play, loop & minimap toggles
        composeRule.onNodeWithText("楽譜").assertIsDisplayed()
        composeRule.onNodeWithTag("piano_roll_canvas").assertIsDisplayed()
        composeRule.onNodeWithTag("full_song_play_button").assertIsDisplayed()
        composeRule.onNodeWithTag("score_view_mode_toggle").assertIsDisplayed()
        composeRule.onNodeWithText("五線譜").performClick()
        composeRule.onNodeWithText("ピアノロール").performClick()
        composeRule.onNodeWithTag("piano_roll_canvas").assertIsDisplayed()

        // Expand Loop Range and Minimap toggles when in portrait mode
        if (composeRule.onAllNodes(hasTestTag("loop_range_toggle")).fetchSemanticsNodes().isNotEmpty()) {
            composeRule.onNodeWithTag("loop_range_toggle").performScrollTo().performClick()
            waitForText("をループ再生", substring = true, timeoutMillis = 5_000L)
            composeRule.onNodeWithText("前後+1小節").assertIsDisplayed()
            composeRule.onNodeWithTag("loop_range_toggle").performScrollTo().performClick()
        }
        if (composeRule.onAllNodes(hasTestTag("minimap_toggle")).fetchSemanticsNodes().isNotEmpty()) {
            composeRule.onNodeWithTag("minimap_toggle").performScrollTo().performClick()
        }
        composeRule.waitUntil(timeoutMillis = 5_000L) {
            composeRule.onAllNodes(hasContentDescription("全体ミニマップ（全8小節）"))
                .fetchSemanticsNodes()
                .isNotEmpty()
        }
        composeRule.onNode(hasContentDescription("全体ミニマップ（全8小節）")).assertIsDisplayed()

        // 2. PDF Overlay tab + zoom "+" button -> 150% + Global Minimap
        composeRule.onNodeWithText("PDF原譜").performClick()
        waitForText("+", timeoutMillis = 10_000L)
        composeRule.onNode(hasContentDescription("全体ミニマップ（全8小節）")).assertIsDisplayed()
        composeRule.onNodeWithText("+").assertIsDisplayed().performClick()
        waitForText("150%", timeoutMillis = 5_000L)
        composeRule.onNodeWithText("150%").assertIsDisplayed()

        // 3. Analytics tab ("総評") including Macro Overall Review, Priority Practice Plan Top 5 & Health Index
        composeRule.onNodeWithText("総評").performClick()
        composeRule.waitUntil(timeoutMillis = 5_000L) {
            composeRule.onAllNodes(hasTestTag("macro_review_card"))
                .fetchSemanticsNodes()
                .isNotEmpty()
        }
        composeRule.onNodeWithTag("macro_review_card").assertIsDisplayed()
        composeRule.onNodeWithText("全体総評", substring = true).assertIsDisplayed()
        waitForText("優先練習箇所 Top 5", timeoutMillis = 5_000L)
        composeRule.onNodeWithText("優先練習箇所 Top 5").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithText("総合スコア").performScrollTo().assertIsDisplayed()

        // 4. Issue List tab ("一覧") -> verify Top-N slider -> open MeasureDetailSheet -> expand, check-off, playback, Just Intonation guide
        composeRule.onNodeWithText("一覧").performClick()
        composeRule.onNodeWithTag("top_n_issue_slider").assertIsDisplayed()
        composeRule.waitUntil(timeoutMillis = 5_000L) {
            composeRule.onAllNodes(hasText("拍目", substring = true))
                .fetchSemanticsNodes()
                .isNotEmpty()
        }
        composeRule.onAllNodes(hasText("拍目", substring = true)).onFirst().performClick()

        composeRule.waitUntil(timeoutMillis = 5_000L) {
            composeRule.onAllNodes(hasTestTag("detail_resolve_toggle"))
                .fetchSemanticsNodes()
                .isNotEmpty()
        }
        if (composeRule.onAllNodes(hasTestTag("detail_expand_toggle")).fetchSemanticsNodes().isNotEmpty()) {
            composeRule.onNodeWithTag("detail_expand_toggle")
                .assertIsDisplayed()
                .assertTextEquals("拡大")
                .performClick()
            composeRule.onNodeWithTag("detail_expand_toggle")
                .assertIsDisplayed()
                .assertTextEquals("標準")
                .performClick()
        }
        composeRule.onNodeWithTag("detail_resolve_toggle")
            .assertIsDisplayed()
            .assertTextEquals("確認済にする")
            .performClick()
        composeRule.waitUntil(timeoutMillis = 5_000L) {
            composeRule.onAllNodes(hasTestTag("detail_resolve_toggle") and hasText("確認済"))
                .fetchSemanticsNodes()
                .isNotEmpty()
        }
        composeRule.onNodeWithTag("detail_resolve_toggle")
            .assertIsDisplayed()
            .assertTextEquals("確認済")

        // Verify pinned bottom playback dock is immediately visible without scrolling:
        // 3-way playback segments (MIX "重ね聴き", REFERENCE "お手本"), Part Mixer ("全パート"), & slowdown ("0.75x")
        composeRule.onNodeWithText("重ね聴き").assertIsDisplayed().performClick()
        composeRule.onNodeWithText("お手本").assertIsDisplayed().performClick()
        waitForText("全パート", timeoutMillis = 5_000L)
        composeRule.onNodeWithText("全パート").assertIsDisplayed()
        composeRule.onNodeWithText("0.75x").assertIsDisplayed().performClick()

        // Expand Just Intonation Voicing Guide ("純正律ガイド") and verify real chord voicing rows (Lead, Bass)
        composeRule.onNode(hasText("純正律ガイド", substring = true))
            .performScrollTo()
            .assertIsDisplayed()
            .performClick()
        waitForText("純正律ボイシングガイド", timeoutMillis = 5_000L)
        composeRule.onNodeWithText("純正律ボイシングガイド").performScrollTo().assertIsDisplayed()
        composeRule.onNode(
            hasContentDescription("Lead", substring = true) and
                hasContentDescription("純正律目標", substring = true)
        ).performScrollTo().assertIsDisplayed()
        composeRule.onNode(
            hasContentDescription("Bass", substring = true) and
                hasContentDescription("純正律目標", substring = true)
        ).performScrollTo().assertIsDisplayed()

        composeRule.onNodeWithContentDescription("詳細を閉じる").assertIsDisplayed().performClick()
        composeRule.waitUntil(timeoutMillis = 5_000L) {
            composeRule.onAllNodes(hasContentDescription("詳細を閉じる"))
                .fetchSemanticsNodes()
                .isEmpty()
        }

        // Navigate back Home and verify session history persists "SoundClinic Fixture"
        composeRule.onNodeWithText("戻る").assertIsDisplayed().performClick()
        waitForText("SoundClinic", timeoutMillis = 5_000L)
        composeRule.onNodeWithText("練習履歴").performScrollTo().assertIsDisplayed()
        composeRule.waitUntil(timeoutMillis = 5_000L) {
            composeRule.onAllNodes(hasText(FIXTURE_TITLE, substring = true))
                .fetchSemanticsNodes()
                .size >= 2
        }
        composeRule.onAllNodes(hasText(FIXTURE_TITLE, substring = true))
            .onLast()
            .performScrollTo()
            .assertIsDisplayed()
    }

    private fun waitForText(
        text: String,
        substring: Boolean = false,
        timeoutMillis: Long = 10_000L
    ) {
        composeRule.waitUntil(timeoutMillis = timeoutMillis) {
            composeRule.onAllNodes(hasText(text, substring = substring))
                .fetchSemanticsNodes()
                .isNotEmpty()
        }
    }

    companion object {
        private const val FIXTURE_TITLE = "SoundClinic Fixture"
    }
}

/**
 * Deterministic generator for a self-contained 4-part, 8-measure, 120 BPM rehearsal fixture:
 * - `fixture.mxl`: Valid compressed MusicXML with `Lead`, `Alto`, `Tenor`, `Bass`, rehearsal marks
 *   `Intro` and `1A`, and explicit page/system layout hints.
 * - `fixture.pdf`: Valid 1-page A4 sheet music PDF generated via [PdfDocument].
 * - `fixture.wav`: 16-second 16 kHz mono WAV matching the score with a deliberate `-32¢` flat Bass
 *   note in measure 4 to guarantee real harmony diagnostic issues.
 */
private object SyntheticFixtureGenerator {

    private const val SAMPLE_RATE = 16_000
    private const val BPM = 120.0
    private const val MEASURE_COUNT = 8
    private const val BEATS_PER_MEASURE = 4
    private const val FLAT_BASS_MEASURE = 4
    private const val FLAT_BASS_CENTS = -32.0

    private data class PartSpec(
        val id: String,
        val name: String,
        val shortName: String,
        val clefSign: String,
        val clefLine: Int,
        val clefOctaveChange: Int? = null
    )

    private val PARTS = listOf(
        PartSpec("P1", "Lead", "Lead", "G", 2),
        PartSpec("P2", "Alto", "Alto", "G", 2),
        PartSpec("P3", "Tenor", "Ten", "G", 2, clefOctaveChange = -1),
        PartSpec("P4", "Bass", "Bass", "F", 4)
    )

    // 8-measure diatonic chord progression (Lead, Alto, Tenor, Bass MIDI pitches)
    private val MEASURE_CHORDS: List<IntArray> = listOf(
        intArrayOf(72, 67, 64, 48), // m.1: C major
        intArrayOf(72, 69, 65, 53), // m.2: F major
        intArrayOf(74, 71, 67, 55), // m.3: G major
        intArrayOf(72, 67, 64, 48), // m.4: C major (Bass flat -32¢ in audio)
        intArrayOf(76, 72, 69, 45), // m.5: A minor
        intArrayOf(72, 69, 65, 53), // m.6: F major
        intArrayOf(74, 71, 67, 55), // m.7: G major
        intArrayOf(72, 67, 64, 48)  // m.8: C major
    )

    fun writeFixtureSet(samplesDir: File) {
        if (!samplesDir.exists()) {
            samplesDir.mkdirs()
        }
        samplesDir.listFiles()?.forEach { child ->
            if (child.isFile) {
                child.delete()
            }
        }

        File(samplesDir, "fixture.mxl").writeBytes(buildMxlBytes())
        writeSheetPdf(File(samplesDir, "fixture.pdf"))
        File(samplesDir, "fixture.wav").writeBytes(buildFixtureWavBytes())
    }

    private fun buildMxlBytes(): ByteArray {
        val containerXml = """
            <?xml version="1.0" encoding="UTF-8"?>
            <container>
              <rootfiles>
                <rootfile full-path="score.xml" media-type="application/vnd.recordare.musicxml+xml"/>
              </rootfiles>
            </container>
        """.trimIndent()

        val scoreXml = buildScoreXml()
        val baos = ByteArrayOutputStream()
        ZipOutputStream(baos).use { zip ->
            zip.putNextEntry(ZipEntry("META-INF/container.xml"))
            zip.write(containerXml.toByteArray(Charsets.UTF_8))
            zip.closeEntry()

            zip.putNextEntry(ZipEntry("score.xml"))
            zip.write(scoreXml.toByteArray(Charsets.UTF_8))
            zip.closeEntry()
        }
        return baos.toByteArray()
    }

    private fun buildScoreXml(): String {
        val sb = StringBuilder(4096)
        sb.appendLine("""<?xml version="1.0" encoding="UTF-8"?>""")
        sb.appendLine("""<score-partwise version="4.0">""")
        sb.appendLine("""  <work><work-title>SoundClinic Fixture</work-title></work>""")
        sb.appendLine("""  <defaults>""")
        sb.appendLine("""    <page-layout>""")
        sb.appendLine("""      <page-height>1684</page-height>""")
        sb.appendLine("""      <page-width>1190</page-width>""")
        sb.appendLine("""      <page-margins type="both">""")
        sb.appendLine("""        <left-margin>80</left-margin>""")
        sb.appendLine("""        <right-margin>80</right-margin>""")
        sb.appendLine("""        <top-margin>80</top-margin>""")
        sb.appendLine("""        <bottom-margin>80</bottom-margin>""")
        sb.appendLine("""      </page-margins>""")
        sb.appendLine("""    </page-layout>""")
        sb.appendLine("""  </defaults>""")
        sb.appendLine("""  <part-list>""")
        for (part in PARTS) {
            sb.appendLine("""    <score-part id="${part.id}">""")
            sb.appendLine("""      <part-name>${part.name}</part-name>""")
            sb.appendLine("""      <part-abbreviation>${part.shortName}</part-abbreviation>""")
            sb.appendLine("""    </score-part>""")
        }
        sb.appendLine("""  </part-list>""")

        for ((partIdx, part) in PARTS.withIndex()) {
            sb.appendLine("""  <part id="${part.id}">""")
            for (measureNum in 1..MEASURE_COUNT) {
                sb.appendLine("""    <measure number="$measureNum" width="240">""")
                if (partIdx == 0 && measureNum == 1) {
                    sb.appendLine("""      <print new-page="yes">""")
                    sb.appendLine("""        <system-layout>""")
                    sb.appendLine("""          <system-margins><left-margin>0</left-margin><right-margin>0</right-margin></system-margins>""")
                    sb.appendLine("""          <top-system-distance>180</top-system-distance>""")
                    sb.appendLine("""        </system-layout>""")
                    sb.appendLine("""      </print>""")
                } else if (partIdx == 0 && measureNum == 5) {
                    sb.appendLine("""      <print new-system="yes">""")
                    sb.appendLine("""        <system-layout>""")
                    sb.appendLine("""          <system-margins><left-margin>0</left-margin><right-margin>0</right-margin></system-margins>""")
                    sb.appendLine("""          <system-distance>160</system-distance>""")
                    sb.appendLine("""        </system-layout>""")
                    sb.appendLine("""      </print>""")
                }

                if (measureNum == 1) {
                    sb.appendLine("""      <attributes>""")
                    sb.appendLine("""        <divisions>1</divisions>""")
                    sb.appendLine("""        <key><fifths>0</fifths></key>""")
                    sb.appendLine("""        <time><beats>4</beats><beat-type>4</beat-type></time>""")
                    sb.appendLine("""        <clef>""")
                    sb.appendLine("""          <sign>${part.clefSign}</sign>""")
                    sb.appendLine("""          <line>${part.clefLine}</line>""")
                    part.clefOctaveChange?.let { oct ->
                        sb.appendLine("""          <clef-octave-change>$oct</clef-octave-change>""")
                    }
                    sb.appendLine("""        </clef>""")
                    sb.appendLine("""      </attributes>""")
                }

                if (partIdx == 0 && measureNum == 1) {
                    sb.appendLine("""      <direction placement="above">""")
                    sb.appendLine("""        <direction-type><rehearsal>Intro</rehearsal></direction-type>""")
                    sb.appendLine("""        <sound tempo="120"/>""")
                    sb.appendLine("""      </direction>""")
                } else if (partIdx == 0 && measureNum == 5) {
                    sb.appendLine("""      <direction placement="above">""")
                    sb.appendLine("""        <direction-type><rehearsal>1A</rehearsal></direction-type>""")
                    sb.appendLine("""      </direction>""")
                }

                val midiPitch = MEASURE_CHORDS[measureNum - 1][partIdx]
                val (step, octave) = midiToNaturalStepOctave(midiPitch)
                for (beat in 0 until BEATS_PER_MEASURE) {
                    sb.appendLine("""      <note>""")
                    sb.appendLine("""        <pitch><step>$step</step><octave>$octave</octave></pitch>""")
                    sb.appendLine("""        <duration>1</duration>""")
                    sb.appendLine("""        <type>quarter</type>""")
                    sb.appendLine("""      </note>""")
                }
                sb.appendLine("""    </measure>""")
            }
            sb.appendLine("""  </part>""")
        }
        sb.appendLine("""</score-partwise>""")
        return sb.toString()
    }

    private fun writeSheetPdf(outFile: File) {
        val document = PdfDocument()
        try {
            val pageInfo = PdfDocument.PageInfo.Builder(595, 842, 1).create()
            val page = document.startPage(pageInfo)
            val canvas = page.canvas
            canvas.drawColor(Color.WHITE)

            val titlePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = Color.BLACK
                textSize = 20f
                isFakeBoldText = true
            }
            val staffPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = Color.BLACK
                strokeWidth = 1f
            }

            canvas.drawText("SoundClinic Fixture", 48f, 64f, titlePaint)

            // Draw 2 systems (4 staves each) with 4 measure columns per system
            val systemTops = listOf(120f, 440f)
            val leftX = 48f
            val rightX = 547f
            val colWidth = (rightX - leftX) / 4f
            for (sysTop in systemTops) {
                for (staffIdx in 0 until 4) {
                    val staffTop = sysTop + staffIdx * 64f
                    for (line in 0 until 5) {
                        val y = staffTop + line * 7f
                        canvas.drawLine(leftX, y, rightX, y, staffPaint)
                    }
                }
                val sysBottom = sysTop + 3 * 64f + 4 * 7f
                for (col in 0..4) {
                    val x = leftX + col * colWidth
                    canvas.drawLine(x, sysTop, x, sysBottom, staffPaint)
                }
            }

            document.finishPage(page)
            FileOutputStream(outFile).use { fos ->
                document.writeTo(fos)
            }
        } finally {
            document.close()
        }
    }

    private fun buildFixtureWavBytes(): ByteArray {
        val beatDurationSec = 60.0 / BPM // 0.5s
        val measureDurationSec = beatDurationSec * BEATS_PER_MEASURE // 2.0s
        val totalDurationSec = measureDurationSec * MEASURE_COUNT // 16.0s
        val totalSamples = (totalDurationSec * SAMPLE_RATE).roundToInt()
        val mix = DoubleArray(totalSamples)

        val beatSamples = (beatDurationSec * SAMPLE_RATE).roundToInt()
        val attackSamples = (0.015 * SAMPLE_RATE).roundToInt()
        val releaseSamples = (0.030 * SAMPLE_RATE).roundToInt()

        for (measureIdx in 0 until MEASURE_COUNT) {
            val measureNumber = measureIdx + 1
            val chord = MEASURE_CHORDS[measureIdx]
            for (beatIdx in 0 until BEATS_PER_MEASURE) {
                val startSample = (measureIdx * BEATS_PER_MEASURE + beatIdx) * beatSamples
                val endSample = minOf(totalSamples, startSample + beatSamples)
                val noteLen = endSample - startSample

                for (partIdx in chord.indices) {
                    val baseMidi = chord[partIdx].toDouble()
                    val centsOffset = if (measureNumber == FLAT_BASS_MEASURE && partIdx == 3) {
                        FLAT_BASS_CENTS
                    } else {
                        0.0
                    }
                    val freqHz = 440.0 * 2.0.pow((baseMidi + centsOffset / 100.0 - 69.0) / 12.0)
                    val partGain = if (partIdx == 3) 0.24 else 0.18

                    for (i in 0 until noteLen) {
                        val env = when {
                            i < attackSamples -> i.toDouble() / attackSamples
                            i > noteLen - releaseSamples -> (noteLen - i).coerceAtLeast(0).toDouble() / releaseSamples
                            else -> 1.0
                        }
                        val t = i.toDouble() / SAMPLE_RATE
                        val phase = 2.0 * PI * freqHz * t
                        val tone = 0.70 * sin(phase) + 0.22 * sin(2.0 * phase) + 0.08 * sin(3.0 * phase)
                        mix[startSample + i] += partGain * env * tone
                    }
                }
            }
        }

        val pcm16 = ShortArray(totalSamples) { i ->
            (mix[i].coerceIn(-0.95, 0.95) * Short.MAX_VALUE).roundToInt().toShort()
        }
        return WavCodec.encodePcm16Mono(pcm16, SAMPLE_RATE)
    }

    private fun midiToNaturalStepOctave(midi: Int): Pair<String, Int> {
        val octave = (midi / 12) - 1
        val step = when (midi % 12) {
            0 -> "C"
            2 -> "D"
            4 -> "E"
            5 -> "F"
            7 -> "G"
            9 -> "A"
            11 -> "B"
            else -> error("Fixture chord uses only natural pitches, got MIDI $midi")
        }
        return step to octave
    }
}
