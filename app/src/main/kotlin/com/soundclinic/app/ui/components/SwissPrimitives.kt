package com.soundclinic.app.ui.components

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.soundclinic.app.ui.state.ClinicFormatters
import com.soundclinic.app.ui.theme.SwissColors
import com.soundclinic.app.ui.theme.tabular
import com.soundclinic.model.IssueCategory
import com.soundclinic.model.IssueSeverity

/** Crisp Swiss Red-tinted error banner with an explicit dismiss control. */
@Composable
fun SwissErrorBanner(
    message: String,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier
) {
    Column(modifier = modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .background(SwissColors.SwissRedTint)
                .padding(horizontal = 16.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Text(
                text = message,
                style = MaterialTheme.typography.bodySmall.copy(fontWeight = FontWeight.Medium),
                color = SwissColors.SwissRed,
                modifier = Modifier.weight(1f)
            )
            Spacer(modifier = Modifier.width(8.dp))
            Box(
                modifier = Modifier
                    .clickable(onClick = onDismiss)
                    .padding(4.dp)
            ) {
                CloseIcon(color = SwissColors.SwissRed, size = 12.dp)
            }
        }
        SwissHairlineDivider(color = SwissColors.SwissRed)
    }
}

/**
 * Compact 1-row horizontally scrollable Swiss hairline strip (`セクション移動: [Intro] [1A] ...`)
 * providing 1-tap rehearsal mark navigation across both Score Canvas and PDF Overlay.
 */
@Composable
fun RehearsalSectionJumpBar(
    sections: List<RehearsalSectionTarget>,
    activeSectionMeasure: Int?,
    onSelectSection: (RehearsalSectionTarget) -> Unit,
    modifier: Modifier = Modifier
) {
    if (sections.isEmpty()) return
    Column(modifier = modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .background(SwissColors.White)
                .horizontalScroll(rememberScrollState())
                .padding(horizontal = 12.dp, vertical = 5.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(5.dp)
        ) {
            Text(
                text = "セクション移動:",
                style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.Bold),
                color = SwissColors.InkSecondary,
                maxLines = 1,
                modifier = Modifier.padding(end = 2.dp)
            )
            sections.forEach { section ->
                val isSelected = section.measureNumber == activeSectionMeasure
                Box(
                    modifier = Modifier
                        .background(if (isSelected) SwissColors.Ink else SwissColors.White)
                        .border(1.dp, if (isSelected) SwissColors.Ink else SwissColors.Hairline)
                        .clickable { onSelectSection(section) }
                        .padding(horizontal = 8.dp, vertical = 4.dp),
                    contentAlignment = Alignment.Center
                ) {
                    Text(
                        text = section.markText,
                        style = MaterialTheme.typography.labelSmall.tabular().copy(
                            fontWeight = FontWeight.Bold
                        ),
                        color = if (isSelected) SwissColors.White else SwissColors.Ink,
                        maxLines = 1
                    )
                }
            }
        }
        SwissHairlineDivider()
    }
}

/** Crisp 1px/1dp Swiss architectural horizontal hairline rule. */
@Composable
fun SwissHairlineDivider(
    modifier: Modifier = Modifier,
    color: Color = SwissColors.Hairline,
    thickness: Dp = 1.dp
) {
    Box(
        modifier = modifier
            .fillMaxWidth()
            .height(thickness)
            .background(color)
    )
}

/** Sharp rectangular Swiss outline button with 1dp architectural border and zero corner radius. */
@Composable
fun SwissOutlineButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    accent: Boolean = false,
    leadingIcon: (@Composable () -> Unit)? = null
) {
    val borderColor = when {
        !enabled -> SwissColors.Hairline
        accent -> SwissColors.SwissRed
        else -> SwissColors.Ink
    }
    val contentColor = when {
        !enabled -> SwissColors.InkMuted
        accent -> SwissColors.SwissRed
        else -> SwissColors.Ink
    }
    Row(
        modifier = modifier
            .defaultMinSize(minHeight = 40.dp)
            .background(SwissColors.White)
            .border(BorderStroke(1.dp, borderColor))
            .clickable(enabled = enabled, onClick = onClick)
            .padding(horizontal = 12.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.Start
    ) {
        if (leadingIcon != null) {
            leadingIcon()
            Spacer(modifier = Modifier.width(8.dp))
        }
        Text(
            text = text,
            style = MaterialTheme.typography.labelLarge.tabular(),
            color = contentColor,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
    }
}

/** Solid Swiss action button (Swiss Red primary or solid Ink secondary). */
@Composable
fun SwissSolidButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    backgroundColor: Color = SwissColors.SwissRed,
    contentColor: Color = SwissColors.White,
    leadingIcon: (@Composable () -> Unit)? = null
) {
    val bg = if (enabled) backgroundColor else SwissColors.Hairline
    val fg = if (enabled) contentColor else SwissColors.InkMuted
    Row(
        modifier = modifier
            .defaultMinSize(minHeight = 44.dp)
            .background(bg)
            .clickable(enabled = enabled, onClick = onClick)
            .padding(horizontal = 16.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.Center
    ) {
        if (leadingIcon != null) {
            leadingIcon()
            Spacer(modifier = Modifier.width(8.dp))
        }
        Text(
            text = text,
            style = MaterialTheme.typography.labelLarge.tabular().copy(fontWeight = FontWeight.Bold),
            color = fg,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
    }
}

/**
 * Swiss segmented grid switcher. Active cell uses inverted Ink/White polarity;
 * inactive cells stay pure White with 1dp hairline boundaries.
 */
@Composable
fun <T> SwissSegmentedSwitch(
    items: List<Pair<T, String>>,
    selected: T,
    onSelect: (T) -> Unit,
    modifier: Modifier = Modifier,
    activeBackground: Color = SwissColors.Ink,
    activeContent: Color = SwissColors.White
) {
    Row(
        modifier = modifier
            .border(1.dp, SwissColors.Ink)
            .background(SwissColors.White)
    ) {
        items.forEachIndexed { index, (value, label) ->
            val isSelected = value == selected
            if (index > 0) {
                Box(
                    modifier = Modifier
                        .width(1.dp)
                        .height(36.dp)
                        .background(SwissColors.Ink)
                )
            }
            Box(
                modifier = Modifier
                    .weight(1f)
                    .height(36.dp)
                    .background(if (isSelected) activeBackground else SwissColors.White)
                    .clickable { onSelect(value) }
                    .padding(horizontal = 4.dp),
                contentAlignment = Alignment.Center
            ) {
                Text(
                    text = label,
                    style = MaterialTheme.typography.labelLarge.tabular(),
                    color = if (isSelected) activeContent else SwissColors.Ink,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }
    }
}

/**
 * Swiss Red severity badge distinguished strictly by geometry:
 * - CRITICAL: solid Swiss Red fill + white text
 * - WARNING: white fill + 1.5dp Swiss Red hairline border + Swiss Red text
 */
@Composable
fun SwissSeverityBadge(
    severity: IssueSeverity,
    modifier: Modifier = Modifier,
    textOverride: String? = null
) {
    val label = textOverride ?: ClinicFormatters.severityLabelJa(severity)
    val isCritical = severity == IssueSeverity.CRITICAL
    Box(
        modifier = modifier
            .background(if (isCritical) SwissColors.SwissRed else SwissColors.White)
            .then(
                if (isCritical) {
                    Modifier
                } else {
                    Modifier.border(1.5.dp, SwissColors.SwissRed)
                }
            )
            .padding(horizontal = 6.dp, vertical = 2.dp),
        contentAlignment = Alignment.Center
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall.tabular().copy(fontWeight = FontWeight.Bold),
            color = if (isCritical) SwissColors.White else SwissColors.SwissRed,
            maxLines = 1
        )
    }
}

/**
 * Structural category tag distinguishing Harmony (note-bracket icon) vs Rhythm (beat-tick icon)
 * strictly via iconography and Japanese label rather than extra colors.
 */
@Composable
fun SwissCategoryTag(
    category: IssueCategory,
    modifier: Modifier = Modifier
) {
    Row(
        modifier = modifier
            .border(1.dp, SwissColors.Hairline)
            .background(SwissColors.NeutralSurface)
            .padding(horizontal = 6.dp, vertical = 2.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(4.dp)
    ) {
        when (category) {
            IssueCategory.HARMONY -> HarmonyBracketIcon(color = SwissColors.Ink, size = 10.dp)
            IssueCategory.RHYTHM -> RhythmTickIcon(color = SwissColors.Ink, size = 10.dp)
        }
        Text(
            text = ClinicFormatters.categoryLabelJa(category),
            style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.SemiBold),
            color = SwissColors.Ink,
            maxLines = 1
        )
    }
}

/** Filter chip with strict rectangular Swiss border. */
@Composable
fun SwissFilterChip(
    label: String,
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    accentWhenSelected: Boolean = false
) {
    val bg = when {
        selected && accentWhenSelected -> SwissColors.SwissRed
        selected -> SwissColors.Ink
        else -> SwissColors.White
    }
    val fg = if (selected) SwissColors.White else SwissColors.Ink
    val border = when {
        selected && accentWhenSelected -> SwissColors.SwissRed
        selected -> SwissColors.Ink
        else -> SwissColors.Hairline
    }
    Box(
        modifier = modifier
            .background(bg)
            .border(1.dp, border)
            .clickable(onClick = onClick)
            .padding(horizontal = 10.dp, vertical = 6.dp),
        contentAlignment = Alignment.Center
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelMedium.tabular().copy(
                fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium
            ),
            color = fg,
            maxLines = 1
        )
    }
}

// --- Crisp Geometric Compose Canvas Vector Icons (Zero Unicode-Glyph Substitutes) ---

@Composable
fun HarmonyBracketIcon(color: Color, size: Dp = 12.dp) {
    Canvas(modifier = Modifier.size(size)) {
        val stroke = Stroke(width = this.size.minDimension * 0.14f, cap = StrokeCap.Square)
        val w = this.size.width
        val h = this.size.height
        // Left vertical chord bracket + two pitch ticks
        drawLine(color, Offset(w * 0.25f, h * 0.12f), Offset(w * 0.25f, h * 0.88f), stroke.width)
        drawLine(color, Offset(w * 0.25f, h * 0.12f), Offset(w * 0.62f, h * 0.12f), stroke.width)
        drawLine(color, Offset(w * 0.25f, h * 0.88f), Offset(w * 0.62f, h * 0.88f), stroke.width)
        drawCircle(color, radius = w * 0.14f, center = Offset(w * 0.72f, h * 0.34f))
        drawCircle(color, radius = w * 0.14f, center = Offset(w * 0.72f, h * 0.68f))
    }
}

@Composable
fun RhythmTickIcon(color: Color, size: Dp = 12.dp) {
    Canvas(modifier = Modifier.size(size)) {
        val w = this.size.width
        val h = this.size.height
        val sw = this.size.minDimension * 0.14f
        // Horizontal beat baseline + three crisp vertical pulse ticks
        drawLine(color, Offset(w * 0.08f, h * 0.82f), Offset(w * 0.92f, h * 0.82f), sw)
        drawLine(color, Offset(w * 0.22f, h * 0.20f), Offset(w * 0.22f, h * 0.82f), sw)
        drawLine(color, Offset(w * 0.52f, h * 0.40f), Offset(w * 0.52f, h * 0.82f), sw)
        drawLine(color, Offset(w * 0.80f, h * 0.28f), Offset(w * 0.80f, h * 0.82f), sw)
    }
}

@Composable
fun PlayIcon(color: Color, size: Dp = 14.dp) {
    Canvas(modifier = Modifier.size(size)) {
        val w = this.size.width
        val h = this.size.height
        val path = Path().apply {
            moveTo(w * 0.22f, h * 0.14f)
            lineTo(w * 0.86f, h * 0.50f)
            lineTo(w * 0.22f, h * 0.86f)
            close()
        }
        drawPath(path, color = color)
    }
}

@Composable
fun StopIcon(color: Color, size: Dp = 14.dp) {
    Canvas(modifier = Modifier.size(size)) {
        val inset = this.size.minDimension * 0.18f
        drawRect(
            color = color,
            topLeft = Offset(inset, inset),
            size = Size(this.size.width - inset * 2f, this.size.height - inset * 2f)
        )
    }
}

@Composable
fun RecordDotIcon(color: Color, size: Dp = 12.dp) {
    Canvas(modifier = Modifier.size(size)) {
        drawCircle(color = color, radius = this.size.minDimension * 0.36f)
    }
}

@Composable
fun CloseIcon(color: Color, size: Dp = 14.dp) {
    Canvas(modifier = Modifier.size(size)) {
        val sw = this.size.minDimension * 0.13f
        val pad = this.size.minDimension * 0.2f
        drawLine(color, Offset(pad, pad), Offset(this.size.width - pad, this.size.height - pad), sw)
        drawLine(color, Offset(this.size.width - pad, pad), Offset(pad, this.size.height - pad), sw)
    }
}

@Composable
fun ChevronLeftIcon(color: Color, size: Dp = 14.dp) {
    Canvas(modifier = Modifier.size(size)) {
        val w = this.size.width
        val h = this.size.height
        val path = Path().apply {
            moveTo(w * 0.68f, h * 0.18f)
            lineTo(w * 0.32f, h * 0.50f)
            lineTo(w * 0.68f, h * 0.82f)
        }
        drawPath(
            path = path,
            color = color,
            style = Stroke(width = this.size.minDimension * 0.13f, cap = StrokeCap.Square, join = StrokeJoin.Miter)
        )
    }
}

@Composable
fun ChevronRightIcon(color: Color, size: Dp = 14.dp) {
    Canvas(modifier = Modifier.size(size)) {
        val w = this.size.width
        val h = this.size.height
        val path = Path().apply {
            moveTo(w * 0.32f, h * 0.18f)
            lineTo(w * 0.68f, h * 0.50f)
            lineTo(w * 0.32f, h * 0.82f)
        }
        drawPath(
            path = path,
            color = color,
            style = Stroke(width = this.size.minDimension * 0.13f, cap = StrokeCap.Square, join = StrokeJoin.Miter)
        )
    }
}

@Composable
fun PlusIcon(color: Color, size: Dp = 12.dp) {
    Canvas(modifier = Modifier.size(size)) {
        val sw = this.size.minDimension * 0.14f
        val pad = this.size.minDimension * 0.16f
        val cx = this.size.width * 0.5f
        val cy = this.size.height * 0.5f
        drawLine(color, Offset(pad, cy), Offset(this.size.width - pad, cy), sw)
        drawLine(color, Offset(cx, pad), Offset(cx, this.size.height - pad), sw)
    }
}

@Composable
fun MinusIcon(color: Color, size: Dp = 12.dp) {
    Canvas(modifier = Modifier.size(size)) {
        val sw = this.size.minDimension * 0.14f
        val pad = this.size.minDimension * 0.16f
        val cy = this.size.height * 0.5f
        drawLine(color, Offset(pad, cy), Offset(this.size.width - pad, cy), sw)
    }
}

@Composable
fun CheckIcon(color: Color, size: Dp = 14.dp) {
    Canvas(modifier = Modifier.size(size)) {
        val w = this.size.width
        val h = this.size.height
        val path = Path().apply {
            moveTo(w * 0.16f, h * 0.52f)
            lineTo(w * 0.40f, h * 0.76f)
            lineTo(w * 0.84f, h * 0.24f)
        }
        drawPath(
            path = path,
            color = color,
            style = Stroke(width = this.size.minDimension * 0.14f, cap = StrokeCap.Square, join = StrokeJoin.Miter)
        )
    }
}
