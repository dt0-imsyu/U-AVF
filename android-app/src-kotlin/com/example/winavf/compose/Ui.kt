package com.example.winavf.compose

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.winavf.R

/** Scale-on-press + click without ripple, matching the design's spring presses. */
@Composable
fun Modifier.pressClick(
    onClick: () -> Unit,
    enabled: Boolean = true,
    pressScale: Float = 0.96f,
    pressable: Boolean = true,
): Modifier {
    val interaction = remember { MutableInteractionSource() }
    val pressed by interaction.collectIsPressedAsState()
    val scale by animateFloatAsState(
        targetValue = if (pressed && enabled && pressable) pressScale else 1f,
        animationSpec = spring(dampingRatio = 0.55f, stiffness = 900f),
        label = "press-scale",
    )
    return this
        .graphicsLayer { scaleX = scale; scaleY = scale }
        .clickable(interactionSource = interaction, indication = null, enabled = enabled, onClick = onClick)
}

@Composable
fun PixelIcon(
    name: String,
    modifier: Modifier = Modifier,
    tint: Color = LocalPalette.current.text,
    size: Dp = 16.dp,
) {
    androidx.compose.animation.Crossfade(name, modifier, label = "pixel-icon") { glyph ->
        PixelGlyph(glyph, tint, size)
    }
}

@Composable
private fun PixelGlyph(name: String, tint: Color, size: Dp) {
    val rects = PixelIconData.RECTS[name] ?: emptyList()
    Canvas(Modifier.size(size)) {
        val s = this.size.minDimension / 16f
        for (r in rects) {
            drawRect(
                color = tint,
                topLeft = Offset(r[0] * s, r[1] * s),
                size = Size(r[2] * s, r[3] * s),
            )
        }
    }
}

/** OpenAVF emblem: transparent theme-aware logo when variant is null, or original launcher icon preview. */
@Composable
fun BrandMark(
    modifier: Modifier = Modifier,
    variant: String? = null,
    size: Dp = 30.dp,
) {
    val isLight = LocalPalette.current.isLight
    val resId = when (variant) {
        "dark" -> R.drawable.ic_openavf_preview_dark
        "light" -> R.drawable.ic_openavf_preview_light
        "matrix" -> R.drawable.ic_openavf_preview_matrix
        else -> if (isLight) R.drawable.ic_openavf_logo_black else R.drawable.ic_openavf_logo_white
    }
    Image(
        painter = painterResource(id = resId),
        contentDescription = "OpenAVF",
        contentScale = ContentScale.Fit,
        modifier = modifier.size(size),
    )
}

/** Dot-matrix heading rendered from the 5x7 font. */
@Composable
fun DotHeading(
    text: String,
    modifier: Modifier = Modifier,
    step: Dp = 3.2.dp,
    radius: Dp = 1.2.dp,
    color: Color = LocalPalette.current.text,
) {
    val upper = text.uppercase()
    val width = step * (upper.length * 6) + step
    val height = step * 7 + 2.dp
    Canvas(modifier.size(width, height)) {
        val st = step.toPx()
        val r = radius.toPx()
        for (i in upper.indices) {
            val glyph = DotFontData.GLYPHS[upper[i]] ?: DotFontData.GLYPHS[' '] ?: continue
            val ox = i * st * 6f
            for (row in 0 until 7) {
                val line = glyph.getOrNull(row) ?: continue
                for (col in 0 until 5) {
                    if (line.getOrNull(col) == '1') {
                        drawCircle(color, r, Offset(ox + col * st + r, row * st + r))
                    }
                }
            }
        }
    }
}

@Composable
fun StatusDot(color: Color, modifier: Modifier = Modifier, size: Dp = 7.dp, glow: Boolean = false) {
    Canvas(modifier.size(size)) {
        if (glow) drawCircle(color.copy(alpha = 0.28f), radius = this.size.minDimension * 1.1f)
        drawCircle(color)
    }
}

@Composable
fun Card(
    modifier: Modifier = Modifier,
    onClick: (() -> Unit)? = null,
    padding: Dp = 18.dp,
    content: @Composable ColumnScope.() -> Unit,
) {
    val p = LocalPalette.current
    val shape = RoundedCornerShape(18.dp)
    val base = Modifier
        .background(p.surface, shape)
        .border(1.dp, p.border, shape)
        .then(if (onClick != null) Modifier.pressClick(onClick, pressScale = 0.985f) else Modifier)
        .padding(horizontal = padding + 2.dp, vertical = padding)
    Column(modifier.then(base), content = content)
}

@Composable
fun SectionLabel(text: String, modifier: Modifier = Modifier, color: Color = LocalPalette.current.text3) {
    Text(
        text = text.uppercase(),
        modifier = modifier,
        style = OpenAvfType.monoSmall,
        color = color,
        lineHeight = 14.sp,
    )
}

@Composable
fun PillChip(
    text: String,
    modifier: Modifier = Modifier,
    icon: String? = null,
    dotColor: Color? = null,
    onClick: (() -> Unit)? = null,
) {
    val p = LocalPalette.current
    val shape = RoundedCornerShape(50)
    val row = Modifier
        .background(p.surface, shape)
        .border(1.dp, p.border, shape)
        .then(if (onClick != null) Modifier.pressClick(onClick) else Modifier)
        .padding(horizontal = 14.dp, vertical = 7.dp)
    Row(row, verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        if (icon != null) PixelIcon(icon, tint = p.text2, size = 14.dp)
        if (dotColor != null) StatusDot(dotColor, size = 7.dp, glow = true)
        Text(
            text = text,
            style = OpenAvfType.mono.copy(fontSize = 12.sp),
            color = p.text2,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

@Composable
fun BackButton(text: String, onClick: () -> Unit, modifier: Modifier = Modifier) {
    val p = LocalPalette.current
    val shape = RoundedCornerShape(50)
    Row(
        modifier
            .background(p.surface, shape)
            .border(1.dp, p.border, shape)
            .pressClick(onClick)
            .padding(horizontal = 14.dp, vertical = 7.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        PixelIcon("back", tint = p.text2, size = 14.dp)
        Text(text, style = OpenAvfType.mono.copy(fontSize = 12.sp), color = p.text2)
    }
}

@Composable
fun PrimaryButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    icon: String? = null,
    enabled: Boolean = true,
    accent: Boolean = false,
    small: Boolean = false,
) {
    val p = LocalPalette.current
    val shape = RoundedCornerShape(50)
    val bg = if (accent) p.accent else p.pillBg
    val fg = if (accent) Color.White else p.pillText
    Row(
        modifier
            .graphicsLayer { alpha = if (enabled) 1f else 0.45f }
            .background(bg, shape)
            .pressClick(onClick, enabled = enabled, pressScale = 0.95f)
            .padding(horizontal = if (small) 16.dp else 24.dp, vertical = if (small) 8.dp else 12.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.Center,
    ) {
        if (icon != null) PixelIcon(icon, tint = fg, size = if (small) 14.dp else 16.dp)
        if (icon != null) Spacer(Modifier.width(9.dp))
        Text(text, color = fg, fontWeight = FontWeight.SemiBold, fontSize = if (small) 12.sp else 14.sp)
    }
}

@Composable
fun SecondaryButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    icon: String? = null,
    enabled: Boolean = true,
    small: Boolean = false,
) {
    val p = LocalPalette.current
    val shape = RoundedCornerShape(50)
    Row(
        modifier
            .graphicsLayer { alpha = if (enabled) 1f else 0.55f }
            .background(p.surface, shape)
            .border(1.dp, p.borderStrong, shape)
            .pressClick(onClick, enabled = enabled, pressScale = 0.96f)
            .padding(horizontal = if (small) 16.dp else 20.dp, vertical = if (small) 8.dp else 12.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.Center,
    ) {
        if (icon != null) PixelIcon(icon, tint = p.text, size = 14.dp)
        if (icon != null) Spacer(Modifier.width(8.dp))
        Text(text, color = p.text, fontWeight = FontWeight.Medium, fontSize = if (small) 12.sp else 14.sp)
    }
}

@Composable
fun IconButton(
    icon: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    tint: Color = LocalPalette.current.text2,
) {
    val p = LocalPalette.current
    val shape = RoundedCornerShape(50)
    Box(
        modifier
            .background(p.surface, shape)
            .border(1.dp, p.border, shape)
            .pressClick(onClick)
            .padding(10.dp),
        contentAlignment = Alignment.Center,
    ) { PixelIcon(icon, tint = tint, size = 16.dp) }
}

/** Sliding-thumb segmented control (spring thumb, animated label colours). */
@Composable
fun Segmented(
    options: List<String>,
    selected: Int,
    onSelect: (Int) -> Unit,
    modifier: Modifier = Modifier,
) {
    val p = LocalPalette.current
    val shape = RoundedCornerShape(50)
    val gap = 4.dp
    BoxWithConstraints(
        modifier
            .background(p.bg, shape)
            .border(1.dp, p.border, shape)
            .padding(4.dp)
    ) {
        val n = options.size
        val itemWidth = if (n > 0) (maxWidth - gap * (n - 1)) / n else 0.dp
        val thumbX by animateDpAsState(
            targetValue = itemWidth * selected + gap * selected,
            animationSpec = spring(dampingRatio = 0.72f, stiffness = 520f),
            label = "seg-thumb",
        )
        Box(Modifier.fillMaxWidth()) {
            Box(
                Modifier
                    .padding(top = 0.dp)
                    .graphicsLayer { translationX = thumbX.toPx() }
                    .width(itemWidth)
                    .height(36.dp)
                    .background(p.pillBg, shape)
            )
            Row(horizontalArrangement = Arrangement.spacedBy(gap)) {
                options.forEachIndexed { index, label ->
                    val active = index == selected
                    val textColor by animateColorAsState(
                        targetValue = if (active) p.pillText else p.text2,
                        animationSpec = tween(240),
                        label = "seg-color",
                    )
                    Box(
                        Modifier
                            .width(itemWidth)
                            .height(36.dp)
                            .pressClick({ if (!active) onSelect(index) }, pressScale = 0.97f),
                        contentAlignment = Alignment.Center,
                    ) {
                        Text(
                            text = label,
                            color = textColor,
                            fontSize = 13.sp,
                            fontWeight = if (active) FontWeight.SemiBold else FontWeight.Medium,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            textAlign = TextAlign.Center,
                            modifier = Modifier.padding(horizontal = 4.dp),
                        )
                    }
                }
            }
        }
    }
}

/** Spring switch: thumb travels while the track fills with the pill colour. */
@Composable
fun SpringSwitch(checked: Boolean, onChange: (Boolean) -> Unit, modifier: Modifier = Modifier, enabled: Boolean = true) {
    val p = LocalPalette.current
    val shape = RoundedCornerShape(50)
    val offset by animateDpAsState(
        targetValue = if (checked) 20.dp else 0.dp,
        animationSpec = spring(dampingRatio = 0.55f, stiffness = 520f),
        label = "switch-thumb",
    )
    val track by androidx.compose.animation.animateColorAsState(
        targetValue = if (checked) p.pillBg else p.surface2, animationSpec = tween(250), label = "switch-track",
    )
    val knob by androidx.compose.animation.animateColorAsState(
        targetValue = if (checked) p.pillText else p.text2, animationSpec = tween(250), label = "switch-knob",
    )
    Box(
        modifier
            .graphicsLayer { alpha = if (enabled) 1f else 0.5f }
            .size(46.dp, 26.dp)
            .background(track, shape)
            .border(1.dp, if (checked) p.pillBg else p.borderStrong, shape)
            .pressClick({ if (enabled) onChange(!checked) }, enabled = enabled, pressScale = 0.94f)
            .padding(3.dp),
        contentAlignment = Alignment.CenterStart,
    ) {
        Box(
            Modifier
                .graphicsLayer { translationX = offset.toPx() }
                .size(18.dp)
                .background(knob, CircleShape)
        )
    }
}

/** Animated dropdown from the design (chevron rotates, menu springs). */
@Composable
fun Dropdown(
    options: List<String>,
    selected: Int,
    onSelect: (Int) -> Unit,
    modifier: Modifier = Modifier,
) {
    val p = LocalPalette.current
    var open by remember { mutableStateOf(false) }
    val chevRotate by animateFloatAsState(if (open) 180f else 0f, spring(0.7f, 500f), label = "chev")
    Column(modifier) {
        Row(
            Modifier
                .fillMaxWidth()
                .background(p.bg, RoundedCornerShape(10.dp))
                .border(1.dp, if (open) p.text2 else p.borderStrong, RoundedCornerShape(10.dp))
                .pressClick({ open = !open }, pressScale = 0.98f)
                .padding(horizontal = 14.dp, vertical = 11.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Text(
                options.getOrElse(selected) { "" },
                style = OpenAvfType.mono.copy(fontSize = 12.sp),
                color = p.text,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
            PixelIcon("chev", tint = p.text2, size = 14.dp, modifier = Modifier.rotate(chevRotate))
        }
        AnimatedVisibility(
            visible = open,
            enter = expandVertically(spring(0.8f, 450f)) + fadeIn(tween(180)),
            exit = shrinkVertically(spring(0.9f, 600f)) + fadeOut(tween(120)),
        ) {
            Column(
                Modifier
                    .fillMaxWidth()
                    .padding(top = 6.dp)
                    .background(p.surface, RoundedCornerShape(14.dp))
                    .border(1.dp, p.borderStrong, RoundedCornerShape(14.dp))
                    .padding(6.dp),
            ) {
                options.forEachIndexed { index, option ->
                    val sel = index == selected
                    Row(
                        Modifier
                            .fillMaxWidth()
                            .background(if (sel) p.surface2 else Color.Transparent, RoundedCornerShape(8.dp))
                            .clickable { open = false; if (!sel) onSelect(index) }
                            .padding(horizontal = 11.dp, vertical = 9.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        Text(
                            option,
                            style = OpenAvfType.mono.copy(fontSize = 12.sp),
                            color = if (sel) p.text else p.text2,
                            fontWeight = if (sel) FontWeight.SemiBold else FontWeight.Normal,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f),
                        )
                        if (sel) PixelIcon("check", tint = p.ok, size = 12.dp)
                    }
                }
            }
        }
    }
}

@Composable
fun SettingRow(
    title: String,
    description: String? = null,
    icon: String? = null,
    showDivider: Boolean = true,
    onClick: (() -> Unit)? = null,
    trailing: @Composable () -> Unit = {},
) {
    val p = LocalPalette.current
    Column {
        Row(
            Modifier
                .fillMaxWidth()
                .then(if (onClick != null) Modifier.pressClick(onClick, pressScale = 0.99f) else Modifier)
                .padding(vertical = 13.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            if (icon != null) PixelIcon(icon, tint = p.text2, size = 16.dp)
            Column(Modifier.weight(1f)) {
                Text(title, color = p.text, fontWeight = FontWeight.Medium, fontSize = 14.sp)
                if (!description.isNullOrEmpty()) {
                    Text(description, color = p.text2, fontSize = 12.sp, lineHeight = 16.sp, modifier = Modifier.padding(top = 2.dp))
                }
            }
            trailing()
        }
        if (showDivider) Box(Modifier.fillMaxWidth().height(1.dp).background(p.border))
    }
}

@Composable
fun ValueChip(text: String, modifier: Modifier = Modifier) {
    val p = LocalPalette.current
    Text(
        text = text,
        modifier = modifier
            .background(p.surface2, RoundedCornerShape(50))
            .border(1.dp, p.border, RoundedCornerShape(50))
            .padding(horizontal = 10.dp, vertical = 4.dp),
        style = OpenAvfType.mono,
        color = p.text2,
    )
}

@Composable
internal fun PixelProgress(fraction: Float, active: Color, track: Color) {
    Canvas(Modifier.fillMaxWidth().height(5.dp)) {
        val dots = (size.width / 7.dp.toPx()).toInt().coerceAtLeast(1)
        val step = size.width / dots
        val fill = fraction.coerceIn(0f, 1f) * dots
        for (i in 0 until dots) {
            val color = androidx.compose.ui.graphics.lerp(track, active, (fill - i).coerceIn(0f, 1f))
            drawRect(color, Offset(i * step, 0f), androidx.compose.ui.geometry.Size(step * .68f, size.height))
        }
    }
}

internal fun formatBytes(bytes: Long): String {
    val units = arrayOf("B", "KiB", "MiB", "GiB", "TiB")
    var value = bytes.coerceAtLeast(0L).toDouble()
    var unit = 0
    while (value >= 1024.0 && unit < units.lastIndex) {
        value /= 1024.0
        unit++
    }
    return if (unit == 0) "${value.toLong()} B" else String.format(java.util.Locale.ROOT, "%.1f %s", value, units[unit])
}
