package com.soundclinic.app

import android.Manifest
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isEnabled
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onLast
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.rule.GrantPermissionRule
import java.io.File
import org.junit.Assume
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Live Jetpack Compose Instrumented End-to-End tests executed against [MainActivity].
 */
@RunWith(AndroidJUnit4::class)
class SoundClinicInstrumentedTest {

    @get:Rule(order = 0)
    val recordPermissionRule: GrantPermissionRule =
        GrantPermissionRule.grant(Manifest.permission.RECORD_AUDIO)

    @get:Rule(order = 1)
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

        // Toggle 4-beat count-in control ON and back OFF
        composeRule.onNodeWithText("4拍カウントイン").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithText("4拍カウントイン").performClick()
        composeRule.onNodeWithText("4拍カウントイン").performClick()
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
        waitForText("全体ピッチ", timeoutMillis = 20_000L)
        composeRule.onNodeWithText("全体ピッチ").assertIsDisplayed()
        composeRule.onNodeWithText("音響単独診断", substring = true).assertIsDisplayed()
    }

    @Test
    fun sampleSong_endToEndAllTabsAndCheckOff() {
        val targetContext = InstrumentationRegistry.getInstrumentation().targetContext
        val appExternalSample = targetContext.getExternalFilesDir(null)
            ?.let { File(it, "samples/sample.mxl") }
        val legacySdcardSample = File("/sdcard/Android/data/com.soundclinic.app/files/samples/sample.mxl")
        val hasSample = (appExternalSample?.isFile == true) || legacySdcardSample.isFile
        Assume.assumeTrue("sample.mxl is not present in device samples directory", hasSample)

        waitForText("サンプル曲を読込", timeoutMillis = 8_000L)
        composeRule.onNodeWithText("サンプル曲を読込").performScrollTo().performClick()

        waitForText("恥ずかしいか青春は", substring = true, timeoutMillis = 15_000L)
        composeRule.waitUntil(timeoutMillis = 10_000L) {
            composeRule.onAllNodes(hasText("解析を開始") and isEnabled())
                .fetchSemanticsNodes()
                .isNotEmpty()
        }
        composeRule.onNodeWithText("解析を開始").performClick()

        // Wait up to 45s for full Score-Guided + PDF DSP analysis to finish
        waitForText("平均 / 基準BPM", timeoutMillis = 45_000L)
        composeRule.onNodeWithText("平均 / 基準BPM").assertIsDisplayed()

        // 1. Score Canvas tab
        composeRule.onNodeWithText("楽譜").assertIsDisplayed()

        // 2. PDF Overlay tab + zoom "+" button
        composeRule.onNodeWithText("PDF原譜").performClick()
        waitForText("+", timeoutMillis = 10_000L)
        composeRule.onNodeWithText("+").assertIsDisplayed().performClick()
        waitForText("150%", timeoutMillis = 5_000L)
        composeRule.onNodeWithText("150%").assertIsDisplayed()

        // 3. Analytics tab ("推移") including Priority Practice Plan Top 5 & Health Index
        composeRule.onNodeWithText("推移").performClick()
        waitForText("優先練習箇所 Top 5", timeoutMillis = 5_000L)
        composeRule.onNodeWithText("優先練習箇所 Top 5").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithText("総合スコア").performScrollTo().assertIsDisplayed()

        // 4. Issue List tab ("一覧") -> open MeasureDetailSheet -> check-off & playback controls
        composeRule.onNodeWithText("一覧").performClick()
        composeRule.waitUntil(timeoutMillis = 5_000L) {
            composeRule.onAllNodes(hasText("拍目", substring = true))
                .fetchSemanticsNodes()
                .isNotEmpty()
        }
        composeRule.onAllNodes(hasText("拍目", substring = true)).onFirst().performClick()

        waitForText("確認済にする", timeoutMillis = 5_000L)
        composeRule.onNodeWithText("確認済にする").assertIsDisplayed().performClick()
        waitForText("確認済", timeoutMillis = 5_000L)
        composeRule.onNodeWithText("確認済").assertIsDisplayed()

        composeRule.onNodeWithText("お手本").assertIsDisplayed().performClick()
        composeRule.onNodeWithText("0.75x").assertIsDisplayed().performClick()

        composeRule.onNodeWithContentDescription("詳細を閉じる").assertIsDisplayed().performClick()
        composeRule.waitUntil(timeoutMillis = 5_000L) {
            composeRule.onAllNodes(hasText("お手本")).fetchSemanticsNodes().isEmpty()
        }

        // Navigate back Home and verify session history persists "恥ずかしいか青春は"
        composeRule.onNodeWithText("戻る").assertIsDisplayed().performClick()
        waitForText("SoundClinic", timeoutMillis = 5_000L)
        composeRule.onNodeWithText("練習履歴").performScrollTo().assertIsDisplayed()
        composeRule.waitUntil(timeoutMillis = 5_000L) {
            composeRule.onAllNodes(hasText("恥ずかしいか青春は", substring = true))
                .fetchSemanticsNodes()
                .size >= 2
        }
        composeRule.onAllNodes(hasText("恥ずかしいか青春は", substring = true))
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
}
