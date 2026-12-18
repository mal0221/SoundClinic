package com.soundclinic.app.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.soundclinic.app.ui.components.CheckIcon
import com.soundclinic.app.ui.components.SwissHairlineDivider
import com.soundclinic.app.ui.components.SwissOutlineButton
import com.soundclinic.app.ui.state.ClinicFormatters
import com.soundclinic.app.ui.theme.SwissColors
import com.soundclinic.app.ui.theme.tabular
import com.soundclinic.model.AnalysisProgress
import com.soundclinic.model.AnalysisStage

/**
 * Deterministic 5-stage Swiss checklist screen displayed while the DSP analysis pipeline runs.
 */
@Composable
fun AnalysisProgressScreen(
    progress: AnalysisProgress?,
    onCancel: () -> Unit,
    modifier: Modifier = Modifier
) {
    val activeStage = progress?.stage ?: AnalysisStage.SCORE_PARSING
    val overallProgress = progress?.overallProgress ?: 0f
    val stageProgress = progress?.stageProgress ?: 0f
    val messageJa = progress?.messageJa?.takeIf { it.isNotBlank() } ?: "解析を準備しています"
    val orderedStages = AnalysisStage.entries

    Column(
        modifier = modifier
            .fillMaxSize()
            .background(SwissColors.White)
            .statusBarsPadding()
            .navigationBarsPadding()
    ) {
        // Header with giant tabular percentage
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 20.dp, vertical = 20.dp),
            verticalAlignment = Alignment.Bottom,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(
                    text = "解析中",
                    style = MaterialTheme.typography.headlineSmall.copy(fontWeight = FontWeight.Bold),
                    color = SwissColors.Ink
                )
                Text(
                    text = messageJa,
                    style = MaterialTheme.typography.bodySmall,
                    color = SwissColors.InkSecondary
                )
            }
            Text(
                text = ClinicFormatters.formatPercent(overallProgress),
                style = MaterialTheme.typography.displaySmall.tabular().copy(
                    fontSize = 36.sp,
                    fontWeight = FontWeight.Bold
                ),
                color = SwissColors.SwissRed
            )
        }

        // Overall 2dp Swiss Red hairline progress bar
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(3.dp)
                .background(SwissColors.Hairline)
        ) {
            Box(
                modifier = Modifier
                    .fillMaxWidth(overallProgress.coerceIn(0f, 1f))
                    .fillMaxHeight()
                    .background(SwissColors.SwissRed)
            )
        }

        Spacer(modifier = Modifier.height(16.dp))

        // 5-stage deterministic checklist
        Column(
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth()
                .padding(horizontal = 20.dp)
        ) {
            orderedStages.forEach { stage ->
                val isCompleted = stage.ordinal < activeStage.ordinal
                val isActive = stage == activeStage
                val rowProgress = when {
                    isCompleted -> 1f
                    isActive -> stageProgress.coerceIn(0f, 1f)
                    else -> 0f
                }

                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(vertical = 12.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(12.dp)
                        ) {
                            Text(
                                text = ClinicFormatters.stageIndexLabel(stage),
                                style = MaterialTheme.typography.titleMedium.tabular().copy(
                                    fontWeight = FontWeight.Bold
                                ),
                                color = when {
                                    isActive -> SwissColors.SwissRed
                                    isCompleted -> SwissColors.Ink
                                    else -> SwissColors.InkMuted
                                }
                            )
                            Text(
                                text = ClinicFormatters.stageTitleJa(stage),
                                style = MaterialTheme.typography.titleMedium.copy(
                                    fontWeight = if (isActive) FontWeight.Bold else FontWeight.Medium
                                ),
                                color = when {
                                    isActive || isCompleted -> SwissColors.Ink
                                    else -> SwissColors.InkMuted
                                }
                            )
                        }

                        when {
                            isCompleted -> {
                                Box(
                                    modifier = Modifier
                                        .background(SwissColors.Ink)
                                        .padding(4.dp)
                                ) {
                                    CheckIcon(color = SwissColors.White, size = 10.dp)
                                }
                            }
                            isActive -> {
                                Text(
                                    text = ClinicFormatters.formatPercent(rowProgress),
                                    style = MaterialTheme.typography.labelLarge.tabular().copy(
                                        fontWeight = FontWeight.Bold
                                    ),
                                    color = SwissColors.SwissRed
                                )
                            }
                            else -> {
                                Text(
                                    text = "待機",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = SwissColors.InkMuted
                                )
                            }
                        }
                    }

                    // Active stage hairline progress bar
                    if (isActive) {
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(2.dp)
                                .background(SwissColors.Hairline)
                        ) {
                            Box(
                                modifier = Modifier
                                    .fillMaxWidth(rowProgress)
                                    .fillMaxHeight()
                                    .background(SwissColors.SwissRed)
                            )
                        }
                    }
                }
                SwissHairlineDivider()
            }
        }

        // Bottom cancel action
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .border(1.dp, SwissColors.Hairline)
                .background(SwissColors.NeutralSurface)
                .padding(horizontal = 20.dp, vertical = 14.dp),
            horizontalArrangement = Arrangement.End
        ) {
            SwissOutlineButton(
                text = "キャンセル",
                onClick = onCancel,
                modifier = Modifier.width(128.dp)
            )
        }
    }
}
