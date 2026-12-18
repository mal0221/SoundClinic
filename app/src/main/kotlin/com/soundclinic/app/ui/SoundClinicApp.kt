package com.soundclinic.app.ui

import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import com.soundclinic.app.ui.screens.AnalysisProgressScreen
import com.soundclinic.app.ui.screens.FeedbackScreen
import com.soundclinic.app.ui.screens.HomeScreen
import com.soundclinic.app.ui.state.AppScreen
import com.soundclinic.app.ui.state.ClinicUiCallbacks
import com.soundclinic.app.ui.state.ClinicUiState
import com.soundclinic.app.ui.theme.SoundClinicTheme

/**
 * Root Jetpack Compose entry point for the Swiss-styled SoundClinic UI.
 * PR-6 (`MainActivity` + `ClinicViewModel`) plugs straight into this composable via
 * unidirectional [ClinicUiState] and [ClinicUiCallbacks].
 */
@Composable
fun SoundClinicApp(
    state: ClinicUiState,
    callbacks: ClinicUiCallbacks,
    modifier: Modifier = Modifier
) {
    SoundClinicTheme {
        when (state.screen) {
            AppScreen.HOME -> HomeScreen(
                state = state,
                callbacks = callbacks,
                modifier = modifier
            )

            AppScreen.ANALYZING -> AnalysisProgressScreen(
                progress = state.analysisProgress,
                onCancel = callbacks.onCancelAnalysis,
                modifier = modifier
            )

            AppScreen.FEEDBACK -> FeedbackScreen(
                state = state,
                callbacks = callbacks,
                modifier = modifier
            )
        }
    }
}
