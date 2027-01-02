package com.example.winavf.compose

import androidx.compose.foundation.Canvas
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.toArgb
import kotlin.math.sqrt
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin

enum class LedShape { WINDOWS, UBUNTU, OPENAVF, SHIELD, GPU }
enum class LedMode { IDLE, BOOTING, RUNNING, INSTALLER, ERROR, AMBIENT, UPDATE, QUEUED, DOWNLOAD_WAVE }

/** Flat logo masks from the design's StaticLedMatrix.sampleShapeMask. */
internal fun sampleShapeMask(shape: LedShape, nx: Float, ny: Float): Float {
    when (shape) {
        LedShape.WINDOWS -> {
            val half = 0.64f
            val gap = 0.085f
            if (abs(nx) > half || abs(ny) > half) return 0f
            if (abs(nx) < gap || abs(ny) < gap) return 0f
            return 1f
        }
        LedShape.UBUNTU -> {
            // Reflect into the upper half. All three heads sit on the same radius.
            val y = abs(ny)
            val head = min(hypot(nx + .585f, y), hypot(nx - .2925f, y - .506625f))
            if (head <= .134f) return 1f
            if (head < .184f || hypot(nx, y) !in .355f.. .555f) return 0f
            val gap = if (nx >= 0f) y else abs(.8660254f * nx + .5f * y)
            return if (gap < .035f) 0f else 1f
        }
        LedShape.OPENAVF -> {
            val r = hypot(nx, ny)
            if (r <= 0.23f) return 1f
            val ax = abs(nx)
            val ay = abs(ny)
            val inFrame = (ax <= 0.68f && ay <= 0.68f) && (ax >= 0.55f || ay >= 0.55f)
            if (inFrame) {
                if ((nx > 0.35f && ny < -0.35f && abs(nx + ny) < 0.22f) ||
                    (nx < -0.35f && ny > 0.35f && abs(nx + ny) < 0.22f)
                ) return 0f
                return 1f
            }
            if (r > 0.21f && r < 0.72f && ((nx > 0 && ny < 0) || (nx < 0 && ny > 0))) {
                val distFromDiag = abs(nx + ny) / 1.41421356f
                if (distFromDiag <= 0.045f + (r - 0.21f) * 0.14f) return 1f
            }
            return 0f
        }
        LedShape.SHIELD -> {
            // Crisp symmetric shield matching PixelIcon("shield") for Diagnostics Probe.
            val ax = abs(nx)
            if (ny < -0.62f || ny > 0.66f) return 0f
            val maxW = if (ny <= 0.04f) 0.56f else (0.56f * (1f - ((ny - 0.04f) / 0.62f))).coerceAtLeast(0f)
            if (ax > maxW) return 0f
            val thickness = 0.14f
            val onTop = ny <= -0.62f + thickness
            val onEdge = ax >= maxW - thickness
            // Inner check/core dot inside the shield for balanced silhouette
            val inCore = ax <= 0.13f && ny >= -0.22f && ny <= 0.16f
            return if (onTop || onEdge || inCore) 1f else 0f
        }
        LedShape.GPU -> {
            // Graphics card silhouette matching PixelIcon("gpu"): wide shroud, center fan diamond, bottom PCIe edge connector.
            val ax = abs(nx)
            val inBody = ax <= 0.68f && ny >= -0.44f && ny <= 0.34f
            val inFrame = inBody && (ax >= 0.53f || ny <= -0.29f || ny >= 0.19f)
            // Center fan diamond (matches PixelIcon("gpu") inner fan)
            val fanY = ny + 0.05f
            val inFan = (abs(nx) + abs(fanY)) <= 0.24f
            // Bottom PCIe edge connector teeth (two asymmetric segments just like PixelIcon("gpu"))
            val inPcie = ny > 0.34f && ny <= 0.56f && ((nx >= -0.44f && nx <= 0.12f) || (nx >= 0.24f && nx <= 0.48f))
            return if (inFrame || inFan || inPcie) 1f else 0f
        }
    }
    return 0f
}

private fun dotCoverage(shape: LedShape, x: Float, y: Float, pitch: Float): Float {
    if (shape != LedShape.UBUNTU) return sampleShapeMask(shape, x, y)
    var coverage = 0f
    for (i in -2..2) for (j in -2..2) {
        coverage += sampleShapeMask(shape, x + pitch * i / 5, y + pitch * j / 5)
    }
    return coverage / 25f
}

private class LedDot {
    var x = 0f
    var y = 0f
    var nx = 0f
    var ny = 0f
    var dist = 0f
    var angle = 0f
    var curMask = 0f
    var prevMask = 0f
    var value = 0f
}

private class LedState {
    var width = 0f
    var height = 0f
    var scaleFactor = 0.44f
    var fixedScalePx = 0f
    var centerXFrac = 0.5f
    var centerYFrac = 0.5f
    var stepCached = 0f
    var anchorTopLeftCached = false
    var shape = LedShape.WINDOWS
    var prevShape = LedShape.WINDOWS
    var transition = 1f
    var morphRipple = 0f
    var lastEffectiveScale = 0f
    var grid: List<LedDot> = emptyList()
    var cols = 0
    var rows = 0
    var lastNanos = 0L
    // Fixed pools keep touch traffic independent of the grid size.
    val trail = FloatArray(12 * 3)
    val waves = FloatArray(4 * 3)
    private var tip = 0
    private var wave = 0
    private var lastPoint = -16L
    fun touch(x: Float, y: Float, ms: Long, down: Boolean) {
        if (down) {
            waves[wave] = x
            waves[wave + 1] = y
            waves[wave + 2] = 1f
            wave = (wave + 3) % waves.size
        }
        if (ms - lastPoint < 16) return
        lastPoint = ms
        trail[tip] = x
        trail[tip + 1] = y
        trail[tip + 2] = 1f
        tip = (tip + 3) % trail.size
    }

    val paint = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply {
        strokeCap = android.graphics.Paint.Cap.ROUND
    }
    val counts = IntArray(48)
    var points = emptyArray<FloatArray>()

    fun ensure(
        widthPx: Float,
        heightPx: Float,
        shape: LedShape,
        stepPx: Float,
        logoScale: Float = 0.44f,
        centerXFraction: Float = 0.5f,
        centerYFraction: Float = 0.5f,
        fixedLogoRadiusPx: Float = 0f,
        anchorTopLeft: Boolean = false,
    ) {
        val effectiveScale = if (fixedLogoRadiusPx > 0f) fixedLogoRadiusPx else min(widthPx, heightPx) * logoScale
        if (width == widthPx && height == heightPx && cols > 0 && this.shape == shape
            && this.scaleFactor == logoScale && this.fixedScalePx == fixedLogoRadiusPx
            && this.centerXFrac == centerXFraction && this.centerYFrac == centerYFraction
            && this.stepCached == stepPx && this.anchorTopLeftCached == anchorTopLeft
        ) return

        val sizeChangedOnly = cols > 0 && this.shape == shape && this.stepCached == stepPx
            && abs(effectiveScale - lastEffectiveScale) > 1.5f
        if (this.shape != shape && cols > 0) {
            prevShape = this.shape
            transition = 0f
        } else if (sizeChangedOnly) {
            // Trigger a subtle smooth dot-matrix ripple when a card expands/collapses
            morphRipple = 1f
        }
        this.shape = shape
        this.scaleFactor = logoScale
        this.fixedScalePx = fixedLogoRadiusPx
        this.lastEffectiveScale = effectiveScale
        this.centerXFrac = centerXFraction
        this.centerYFrac = centerYFraction
        this.stepCached = stepPx
        this.anchorTopLeftCached = anchorTopLeft
        width = widthPx
        height = heightPx
        cols = max(1, (width / stepPx).toInt())
        rows = max(1, (height / stepPx).toInt())
        val ox = if (anchorTopLeft) stepPx * 0.5f else (width - (cols - 1) * stepPx) / 2f
        val oy = if (anchorTopLeft) stepPx * 0.5f else (height - (rows - 1) * stepPx) / 2f
        val scale = max(12f, effectiveScale)
        // Snap icon center to half-step grid symmetry so symmetric shapes (Windows 4 panes, GPU, Shield)
        // ALWAYS have perfectly equal dot counts on left/right and top/bottom!
        val rawCx = width * centerXFraction
        val rawCy = height * centerYFraction
        val cx = ox + (kotlin.math.floor((rawCx - ox) / stepPx) + 0.5f) * stepPx
        val cy = oy + (kotlin.math.floor((rawCy - oy) / stepPx) + 0.5f) * stepPx
        val dots = ArrayList<LedDot>(rows * cols)
        for (r in 0 until rows) for (c in 0 until cols) {
            val x = ox + c * stepPx
            val y = oy + r * stepPx
            val nx = (x - cx) / scale
            val ny = (y - cy) / scale
            val d = LedDot()
            d.x = x; d.y = y; d.nx = nx; d.ny = ny; d.dist = hypot(nx, ny)
            d.angle = ((atan2(ny, nx) + Math.PI * 2.5) % (Math.PI * 2)).toFloat()
            d.curMask = dotCoverage(shape, nx, ny, stepPx / scale)
            d.prevMask = dotCoverage(prevShape, nx, ny, stepPx / scale)
            dots.add(d)
        }
        grid = dots
        if (points.isEmpty() || points[0].size < dots.size * 2) points = Array(counts.size) { FloatArray(dots.size * 2) }
    }

}

/**
 * Static fine LED matrix with pointer trail, ripples and the four boot phases
 * (scan, arc, ignition, crest) from the design canvas engine.
 */
@Composable
fun LedMatrix(
    shape: LedShape,
    mode: LedMode,
    progress: Float,
    modifier: Modifier = Modifier,
    interactive: Boolean = true,
    logoScale: Float = 0.44f,
    centerXFraction: Float = 0.5f,
    centerYFraction: Float = 0.5f,
    fixedLogoRadiusDp: Dp = 0.dp,
    anchorTopLeft: Boolean = false,
    dotStepDp: Dp = 10.dp,
    dotRadiusDp: Dp = 2.15.dp,
    accentColor: Color? = null,
    animate: Boolean = true,
    onTap: (() -> Unit)? = null,
) {
    val palette = LocalPalette.current
    val state = remember { LedState() }
    var frame by remember { mutableLongStateOf(0L) }
    var size by remember { mutableStateOf(IntSize.Zero) }

    LaunchedEffect(animate) {
        if (!animate) return@LaunchedEffect
        while (true) {
            withFrameNanos { nanos ->
                state.lastNanos = if (state.lastNanos == 0L) nanos else state.lastNanos
                frame = nanos
            }
        }
    }

    val gesture = if (interactive) Modifier.pointerInput(Unit) {
        awaitEachGesture {
            val down = awaitFirstDown(requireUnconsumed = false)
            state.touch(down.position.x, down.position.y, down.uptimeMillis, true)
            onTap?.invoke()
            do {
                val changes = awaitPointerEvent().changes
                var pressed = false
                for (i in changes.indices) {
                    val change = changes[i]
                    if (!change.pressed) continue
                    pressed = true
                    state.touch(change.position.x, change.position.y, change.uptimeMillis, !change.previousPressed)
                }
            } while (pressed)
        }
    } else Modifier

    Box(modifier.then(gesture).onSizeChanged { size = it }) {
        Canvas(Modifier.fillMaxSize()) {
            frame // read so each animation frame invalidates the draw phase
            val w = this.size.width
            val h = this.size.height
            if (w < 8 || h < 8) return@Canvas
            val ns = frame
            val dt = if (state.lastNanos == 0L) 0f else min(0.05f, (ns - state.lastNanos) / 1_000_000_000f)
            state.lastNanos = ns
            val tSec = ns / 1_000_000_000f

            val step = dotStepDp.toPx()
            val dotR = dotRadiusDp.toPx()
            val fixedRad = fixedLogoRadiusDp.toPx()
            state.ensure(
                w.toFloat(), h.toFloat(), shape, step,
                logoScale, centerXFraction, centerYFraction, fixedRad, anchorTopLeft,
            )

            if (state.transition < 1f) state.transition = min(1f, state.transition + dt * 1.9f)
            if (state.morphRipple > 0f) state.morphRipple = max(0f, state.morphRipple - dt * 2.2f)
            val trail = state.trail
            val waves = state.waves
            for (i in 2 until trail.size step 3) trail[i] = max(0f, trail[i] - dt * 2.2f)
            for (i in 2 until waves.size step 3) waves[i] = max(0f, waves[i] - dt * 1.2f)
            val reach = 62.dp.toPx()
            val bandWidth = 24.dp.toPx()
            state.counts.fill(0)
            val isLight = palette.isLight
            val onColor = if (isLight) Color(0xFF0C0C0F) else Color(0xFFF5F5F7)
            val offAlpha = if (isLight) 0.07f else 0.045f
            val accent = accentColor ?: Color(0xFFD71921)
            val maxDim = hypot(w.toFloat(), h.toFloat()) * 0.55f
            val sweepFront = state.transition * 2.4f - 0.2f
            val prog = (progress / 100f).coerceIn(0f, 1f)
            val twoPi = (Math.PI * 2).toFloat()

            for (index in state.grid.indices) {
                val p = state.grid[index]
                var baseLit = p.curMask
                if (state.transition < 1f) {
                    val wp = (p.nx + 1.1f) * 0.55f + p.dist * 0.45f
                    baseLit = if (wp < sweepFront) p.curMask else p.prevMask
                    if (abs(wp - sweepFront) < 0.09f) baseLit = max(baseLit, 0.88f)
                }
                var target = offAlpha
                var redMix = 0f
                if (baseLit > 0f) {
                    target = if (animate) {
                        baseLit * (0.85f + 0.15f * sin(tSec * 2.3f - p.nx * 3.1f - p.ny * 2.1f))
                    } else {
                        baseLit * 0.85f
                    }
                }
                when (mode) {
                    LedMode.BOOTING -> {
                        val ang = p.angle
                        val arcSpan = min(1f, prog / 0.92f) * twoPi
                        if (prog < 0.30f) {
                            val scanY = -1.1f + (prog / 0.30f) * 2.2f
                            val sw = exp(-((p.ny - scanY) * 9f).let { it * it })
                            if (baseLit > 0f) target = if (p.ny <= scanY) baseLit * 0.92f else offAlpha
                            val sonarR = (tSec * 1.05f) % 1.65f
                            val sd = (p.dist - sonarR) * 8.5f
                            val sonar = exp(-(sd * sd)) * 0.34f
                            target = max(target, sonar + sw * 0.55f)
                            if (sw > 0.45f && baseLit == 0f) redMix = sw * 0.85f
                        } else if (prog < 0.62f) {
                            val inRing = p.dist > 0.88f && p.dist < 1.03f
                            if (inRing) {
                                val tipDist = abs(ang - arcSpan)
                                if (ang <= arcSpan) target = max(target, 0.36f)
                                if (tipDist < 0.22f) { target = max(target, 0.95f); redMix = 0.9f }
                            }
                            val busY = sin(tSec * 2.4f + kotlin.math.floor(p.ny * 6f) * 1.7f)
                            val busX = ((tSec * 1.3f + (p.ny + 1f) * 0.9f) % 2.8f) - 1.4f
                            val bd = (p.nx - busX) * 6.5f
                            val busPulse = exp(-(bd * bd)) * (if (busY > 0.65f) 0.22f else 0f)
                            if (baseLit == 0f && !inRing) target = max(target, busPulse)
                        } else if (prog < 0.92f) {
                            val inRing = p.dist > 0.88f && p.dist < 1.03f
                            if (inRing && ang <= arcSpan) target = max(target, 0.28f)
                            val p3 = (prog - 0.62f) / 0.30f
                            val id = (p.dist - p3 * 1.5f) * 6.5f
                            val ignWave = exp(-(id * id))
                            if (baseLit > 0f) {
                                target = max(target, baseLit * (0.78f + 0.22f * sin(tSec * 4f - p.dist * 3f)))
                            } else if (ignWave > 0.25f) {
                                target = max(target, ignWave * 0.48f)
                                if (ignWave > 0.6f) redMix = ignWave * 0.7f
                            }
                        } else {
                            val p4 = (prog - 0.92f) / 0.08f
                            val cd = (p.dist - p4 * 1.6f) * 5.5f
                            val crest = exp(-(cd * cd))
                            target = max(target, (if (baseLit > 0f) 1.0f else 0f) + crest * 0.65f)
                        }
                    }
                    LedMode.RUNNING -> {
                        val pulse = 0.5f + 0.5f * sin(tSec * 2.1f - p.dist * 3.8f)
                        if (p.dist > 0.78f && p.dist < 1.15f) target = max(target, pulse * 0.18f)
                    }
                    LedMode.INSTALLER -> {
                        val progY = 1f - (progress / 100f) * 2.1f
                        val wd = (p.ny - (progY + 0.05f * sin(p.nx * 4f + tSec * 3f))) * 8f
                        val wave = exp(-(wd * wd))
                        if (p.ny > progY && baseLit == 0f) target = max(target, 0.13f + 0.05f * sin(tSec * 3f + p.nx * 5f))
                        if (wave > 0.25f) { target = max(target, wave * 0.95f); redMix = wave * 0.85f }
                    }
                    LedMode.ERROR -> {
                        // Red glitch: a fast scanline sweeps the logo while the
                        // silhouette flickers; the wave front burns full accent.
                        val scanY = 1.25f - ((tSec * 0.85f) % 2.5f)
                        val sd = (p.ny - scanY) * 7f
                        val wave = exp(-(sd * sd))
                        val flick = 0.55f + 0.45f * sin(tSec * 21f + p.nx * 7f + p.ny * 3f)
                        if (baseLit > 0f) {
                            target = max(target, baseLit * (0.42f + 0.22f * flick + 0.16f * sin(tSec * 3.1f - p.dist * 4f)))
                            redMix = max(redMix, 0.85f)
                        }
                        if (wave > 0.18f) {
                            target = max(target, wave * 0.95f)
                            redMix = 1f
                        }
                    }
                    LedMode.AMBIENT -> {
                        // Bright Home-style logo + subtle Nothing-inspired animated geometric waves
                        // around the perimeter so Create & Temporary Session backdrops feel alive.
                        if (baseLit > 0f) {
                            target = max(target, baseLit * (0.88f + 0.12f * sin(tSec * 2.0f - p.nx * 2.6f - p.ny * 1.8f)))
                        } else {
                            // 1. Slow diagonal light sweep across the matrix
                            val diag = (p.nx * 0.65f + p.ny * 0.75f)
                            val sweepPos = ((tSec * 0.42f) % 3.4f) - 1.7f
                            val sd = (diag - sweepPos) * 4.2f
                            val diagWave = exp(-(sd * sd)) * 0.24f
                            // 2. Expanding concentric radar rings framing the logo
                            val ringWave = if (p.dist > 0.72f) {
                                val rPhase = 0.5f + 0.5f * sin(p.dist * 5.2f - tSec * 1.75f)
                                val env = exp(-((p.dist - 1.25f) * 1.35f).let { it * it })
                                rPhase * rPhase * env * 0.26f
                            } else 0f
                            // 3. Subtle corner dot shimmer
                            val cornerShimmer = if (p.dist > 1.05f) {
                                val g = 0.5f + 0.5f * sin(p.nx * 4.0f + tSec * 1.1f) * cos(p.ny * 4.0f - tSec * 0.9f)
                                g * 0.10f
                            } else 0f
                            val ambient = max(diagWave, ringWave) + cornerShimmer
                            target = max(target, offAlpha + ambient)
                            if (diagWave > 0.19f && p.dist > 0.95f) {
                                redMix = (diagWave - 0.19f) * 4.5f
                            }
                        }
                    }
                    LedMode.UPDATE -> {
                        // Calm emerald/white breathing radar pulse around the logo (no harsh red!).
                        val radar = (tSec * 0.65f) % 1.85f
                        val rd = (p.dist - radar) * 4.8f
                        val ring = exp(-(rd * rd))
                        if (baseLit > 0f) {
                            val pulse = 0.78f + 0.22f * sin(tSec * 2.6f - p.dist * 2.2f)
                            target = max(target, baseLit * pulse)
                            redMix = max(redMix, 0.30f + 0.45f * ring)
                        } else if (ring > 0.14f) {
                            target = max(target, offAlpha + ring * 0.40f)
                            redMix = max(redMix, ring * 0.85f)
                        }
                    }
                    LedMode.DOWNLOAD_WAVE -> {
                        // Pure white smooth wave sweeping left -> right across the card (zero red).
                        val xNorm = (p.x / w.coerceAtLeast(1f)) // 0.0 (left) .. 1.0 (right)
                        val waveFront = ((tSec * 0.58f) % 1.45f) - 0.20f
                        val dx = (xNorm - waveFront) * 6.2f
                        val wave = exp(-(dx * dx))
                        // Keep the wave subtle on the left text side and brightest across the right matrix area
                        val rightWeight = (0.28f + 0.72f * xNorm)
                        val fillTrail = if (xNorm <= prog && baseLit == 0f) 0.09f * rightWeight else 0f
                        if (baseLit > 0f) {
                            target = max(target, baseLit * (0.72f + 0.28f * wave))
                        } else {
                            target = max(target, offAlpha + fillTrail + wave * 0.38f * rightWeight)
                        }
                    }
                    LedMode.QUEUED -> {
                        // Gentle horizontal waiting sweep while queued behind an active download.
                        val xNorm = (p.x / w.coerceAtLeast(1f))
                        val sweepX = ((tSec * 0.35f) % 1.5f) - 0.25f
                        val sd = (xNorm - sweepX) * 5.5f
                        val wave = exp(-(sd * sd)) * 0.24f
                        target = max(target, offAlpha + wave)
                        if (baseLit > 0f) {
                            target = max(target, baseLit * (0.68f + 0.24f * wave))
                        }
                    }
                    LedMode.IDLE -> {
                        if (state.morphRipple > 0.01f) {
                            val rFront = (1f - state.morphRipple) * 1.85f
                            val rd = (p.dist - rFront) * 5.2f
                            val ring = exp(-(rd * rd)) * state.morphRipple * 0.42f
                            target = max(target, offAlpha + ring)
                        }
                    }
                }
                for (i in trail.indices step 3) {
                    val life = trail[i + 2]
                    if (life <= 0f) continue
                    val dx = p.x - trail[i]
                    val dy = p.y - trail[i+1]
                    if (abs(dx) >= reach || abs(dy) >= reach) continue
                    target = max(target, (1f - sqrt(dx*dx + dy*dy) / reach) * life * .78f)
                }
                for (i in waves.indices step 3) {
                    val life = waves[i+2]
                    if (life <= 0f) continue
                    val dx = p.x - waves[i]
                    val dy = p.y - waves[i+1]
                    val radius = (1f - life) * 1.25f * maxDim
                    val r2 = dx*dx + dy*dy
                    val lo = max(0f, radius - 2*bandWidth)
                    val hi = radius + 2*bandWidth
                    if (r2 < lo*lo || r2 > hi*hi) continue
                    val d = (sqrt(r2) - radius) / bandWidth
                    val band = life * .82f / (1f + d*d*(1f+d*d))
                    target = max(target, band)
                    if (baseLit == 0f) redMix = max(redMix, band * .73f)
                }
                if (animate) {
                    p.value += (target - p.value) * min(1f, dt * 12f)
                } else {
                    p.value = target
                }
                val alpha = max(offAlpha, min(1f, p.value))
                val bin = (if (redMix > .25f) 24 else 0) + (alpha*23f+.5f).toInt()
                val pos = state.counts[bin]
                state.points[bin][pos] = p.x
                state.points[bin][pos+1] = p.y
                state.counts[bin] = pos+2
            }
            val paint = state.paint
            paint.strokeWidth = dotR * 2f
            for (bin in state.counts.indices) {
                if (state.counts[bin] == 0) continue
                paint.color = (if (bin >= 24) accent else onColor).toArgb()
                paint.alpha = (max(offAlpha, (bin % 24) / 23f) * 255).toInt()
                drawContext.canvas.nativeCanvas.drawPoints(state.points[bin], 0, state.counts[bin], paint)
            }
        }
    }
}

/**
 * Dedicated 6-stage 120 Hz dot-matrix choreography for the fullscreen Windows 11 installer.
 *
 * Zero per-frame allocations (pre-allocated point arrays + single Paint, batched drawPoints),
 * smooth 400 ms cross-fade when advancing stages, strict Nothing palette (dark grid, crisp white
 * geometry, pinpoint orange-red accent only on scanlines, active printing frontier & pulses).
 *
 * Stages:
 *   0 = ОБРАЗ ISO  (rotating concentric disc rings + thin radial scanner + inward packets)
 *   1 = ДИСК GPT   (sector grid + left->right vertical scanline carving EFI / MSR / NTFS blocks)
 *   2 = СИСТЕМА    (4-pane Windows logo physically assembling 0..100% DISM + orthogonal packets + 1-2 dot laser line)
 *   3 = ДРАЙВЕРЫ   (central dot-matrix chip + orthogonal 4-side traces + pulses to pins)
 *   4 = ЗАГРУЗКА   (ascending dot-matrix chevrons '^' rising through central UEFI gate)
 *   5 = ЗАПУСК     (assembled logo pulse + concentric waves radiating to screen edges)
 */
private class InstallerMatrixState {
    var width = 0f
    var height = 0f
    var stepCached = 0f
    var cols = 0
    var rows = 0
    var count = 0
    var xArr = FloatArray(0)
    var yArr = FloatArray(0)
    var nxArr = FloatArray(0)
    var nyArr = FloatArray(0)
    var distArr = FloatArray(0)
    var angArr = FloatArray(0)
    var winMask = FloatArray(0)
    var prevStage = -1
    var curStage = 0
    var blend = 1f
    var lastNanos = 0L
    val paint = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply {
        strokeCap = android.graphics.Paint.Cap.ROUND
    }
    val binCounts = IntArray(48)
    var binPoints = emptyArray<FloatArray>()

    fun ensure(w: Float, h: Float, step: Float) {
        if (width == w && height == h && stepCached == step && count > 0) return
        width = w
        height = h
        stepCached = step
        cols = max(1, (w / step).toInt())
        rows = max(1, (h / step).toInt())
        val total = cols * rows
        count = total
        val ox = (w - (cols - 1) * step) / 2f
        val oy = (h - (rows - 1) * step) / 2f
        // Center slightly above vertical midpoint to sit gracefully above the bottom progress card
        val rawCx = w * 0.5f
        val rawCy = h * 0.44f
        val cx = ox + (kotlin.math.floor((rawCx - ox) / step) + 0.5f) * step
        val cy = oy + (kotlin.math.floor((rawCy - oy) / step) + 0.5f) * step
        val scale = max(48f, min(w, h) * 0.34f)
        xArr = FloatArray(total)
        yArr = FloatArray(total)
        nxArr = FloatArray(total)
        nyArr = FloatArray(total)
        distArr = FloatArray(total)
        angArr = FloatArray(total)
        winMask = FloatArray(total)
        var i = 0
        for (r in 0 until rows) {
            val y = oy + r * step
            val ny = (y - cy) / scale
            for (c in 0 until cols) {
                val x = ox + c * step
                val nx = (x - cx) / scale
                xArr[i] = x
                yArr[i] = y
                nxArr[i] = nx
                nyArr[i] = ny
                distArr[i] = hypot(nx, ny)
                angArr[i] = ((atan2(ny, nx) + Math.PI * 2.0) % (Math.PI * 2.0)).toFloat()
                winMask[i] = sampleShapeMask(LedShape.WINDOWS, nx, ny)
                i++
            }
        }
        if (binPoints.isEmpty() || binPoints[0].size < total * 2) {
            binPoints = Array(48) { FloatArray(total * 2) }
        }
    }
}

@Composable
fun InstallerLedMatrix(
    stageIndex: Int,
    stageProgress: Float, // 0..1 within current stage (e.g. real DISM 0..100% for stage 2)
    hasError: Boolean,
    modifier: Modifier = Modifier,
) {
    val palette = LocalPalette.current
    val st = remember { InstallerMatrixState() }
    var frame by remember { mutableLongStateOf(0L) }

    LaunchedEffect(Unit) {
        while (true) {
            withFrameNanos { ns ->
                if (st.lastNanos == 0L) st.lastNanos = ns
                frame = ns
            }
        }
    }

    Canvas(modifier.fillMaxSize()) {
        frame
        val w = size.width
        val h = size.height
        if (w < 16f || h < 16f) return@Canvas
        val ns = frame
        val dt = if (st.lastNanos == 0L) 0.008f else min(0.05f, (ns - st.lastNanos) / 1_000_000_000f)
        st.lastNanos = ns
        val tSec = ns / 1_000_000_000f

        val clampedStage = stageIndex.coerceIn(0, 5)
        if (st.prevStage < 0) {
            st.prevStage = clampedStage
            st.curStage = clampedStage
            st.blend = 1f
        } else if (clampedStage != st.curStage) {
            st.prevStage = st.curStage
            st.curStage = clampedStage
            st.blend = 0f
        }
        if (st.blend < 1f) {
            // Smooth 400 ms cross-fade between stages
            st.blend = min(1f, st.blend + dt / 0.40f)
        }

        val step = 10.dp.toPx()
        val dotR = 2.05.dp.toPx()
        st.ensure(w, h, step)
        st.binCounts.fill(0)

        val isLight = palette.isLight
        val onColor = (if (isLight) Color(0xFF0C0C0F) else Color(0xFFF5F5F7)).toArgb()
        val accentColor = Color(0xFFFF3B1F).toArgb()
        val offAlpha = if (isLight) 0.065f else 0.042f
        val pStage = stageProgress.coerceIn(0f, 1f)
        val blend = st.blend
        val twoPi = (Math.PI * 2.0).toFloat()

        // Inline zero-alloc evaluator: packs white luminance & accent mix into a single Float
        // (lower bits aren't needed; we evaluate into local vars via helper function returning packed Long).
        fun evalStage(stage: Int, nx: Float, ny: Float, dist: Float, ang: Float, wMask: Float): Long {
            var lum = offAlpha
            var acc = 0f
            when (stage) {
                0 -> {
                    // 1. ОБРАЗ ISO: rotating concentric optical disc rings + thin radial scanner + inward packets
                    val inOuter = abs(dist - 0.88f) < 0.055f
                    val inMid = abs(dist - 0.60f) < 0.050f
                    val inHub = abs(dist - 0.24f) < 0.050f || dist < 0.08f
                    val rot1 = (ang - tSec * 1.15f + twoPi * 10f) % twoPi
                    val rot2 = (ang + tSec * 0.85f + twoPi * 10f) % twoPi
                    if (inOuter) {
                        val dash = if ((rot1 * 4f / twoPi) % 1f < 0.72f) 0.72f else 0.18f
                        lum = max(lum, dash)
                    }
                    if (inMid) {
                        val dash = if ((rot2 * 6f / twoPi) % 1f < 0.62f) 0.62f else 0.16f
                        lum = max(lum, dash)
                    }
                    if (inHub) lum = max(lum, 0.88f)
                    // Thin radial scanner beam
                    val beamAng = (tSec * 1.7f) % twoPi
                    var dAng = abs(ang - beamAng)
                    if (dAng > Math.PI.toFloat()) dAng = twoPi - dAng
                    if (dist > 0.12f && dist < 0.96f && dAng < 0.09f) {
                        val intensity = (1f - dAng / 0.09f)
                        lum = max(lum, 0.35f + intensity * 0.65f)
                        if (dAng < 0.042f) acc = max(acc, intensity)
                    }
                    // Inward data packets converging from perimeter along 4 cardinal axes
                    val onCardinal = (abs(nx) < 0.055f || abs(ny) < 0.055f) && dist > 0.26f && dist < 1.55f
                    if (onCardinal) {
                        val pktPhase = (dist + tSec * 1.15f) % 0.55f
                        if (pktPhase < 0.11f) {
                            lum = max(lum, 0.82f)
                            if (pktPhase < 0.05f) acc = max(acc, 0.85f)
                        }
                    }
                }
                1 -> {
                    // 2. ДИСК GPT: rectangular disk sector grid; vertical accent scanline sweeps L->R carving EFI / MSR / NTFS
                    val ax = abs(nx)
                    val ay = abs(ny)
                    val inBox = ax <= 1.25f && ay <= 0.54f
                    if (inBox) {
                        val onBorder = ax >= 1.17f || ay >= 0.46f
                        val efiEnd = -0.78f
                        val msrEnd = -0.62f
                        val scanX = -1.25f + ((tSec * 0.55f) % 1.0f) * 2.50f
                        val carved = nx <= scanX
                        val onDivider = abs(nx - efiEnd) < 0.045f || abs(nx - msrEnd) < 0.045f
                        if (onBorder) {
                            lum = max(lum, 0.78f)
                        } else if (onDivider && carved) {
                            lum = max(lum, 0.95f)
                        } else {
                            // Subtle sector cells
                            val sectorGrid = ((kotlin.math.floor((nx + 2f) * 5f).toInt() + kotlin.math.floor((ny + 2f) * 5f).toInt()) and 1) == 0
                            if (carved) {
                                val regionBase = when {
                                    nx < efiEnd -> 0.55f
                                    nx < msrEnd -> 0.35f
                                    else -> if (sectorGrid) 0.30f else 0.18f
                                }
                                lum = max(lum, regionBase)
                            } else {
                                lum = max(lum, 0.09f)
                            }
                        }
                        // Thin vertical accent scanline
                        val dScan = abs(nx - scanX)
                        if (dScan < 0.065f) {
                            val sInt = 1f - dScan / 0.065f
                            lum = max(lum, 0.45f + sInt * 0.55f)
                            acc = max(acc, sInt)
                        }
                    }
                }
                2 -> {
                    // 3. СИСТЕМА (DISM /Apply-Image): 4-pane Windows logo physically assembles bottom->top by real % (0..100%)
                    val fillFrac = pStage.coerceIn(0.02f, 1f)
                    // Logo spans ny in [-0.64, +0.64]; fill advances bottom (+0.64) -> top (-0.64)
                    val frontierY = 0.64f - fillFrac * 1.28f
                    if (wMask > 0f) {
                        if (ny > frontierY + 0.045f) {
                            // Assembled portion: solid crisp white
                            lum = max(lum, 0.90f + 0.08f * sin(tSec * 2.2f - nx * 2.5f))
                        } else if (abs(ny - frontierY) <= 0.055f) {
                            // Active printing frontier: razor-thin 1-2 dot accent laser line gliding horizontally
                            val laserX = sin(tSec * 3.8f) * 0.64f
                            val dLaser = abs(nx - laserX)
                            val beam = exp(-(dLaser * 4.2f) * (dLaser * 4.2f))
                            lum = max(lum, 0.58f + 0.42f * beam)
                            acc = max(acc, 0.58f + 0.42f * beam)
                        } else {
                            // Unfilled portion: dim structural wireframe/skeleton
                            val edge = (abs(abs(nx) - 0.64f) < 0.08f || abs(abs(ny) - 0.64f) < 0.08f
                                || abs(abs(nx) - 0.085f) < 0.06f || abs(abs(ny) - 0.085f) < 0.06f)
                            lum = max(lum, if (edge) 0.22f else 0.11f)
                        }
                    } else {
                        // Laser beam also stays visible when frontier crosses the thin horizontal pane gap
                        if (abs(ny - frontierY) <= 0.048f && abs(nx) <= 0.64f) {
                            val laserX = sin(tSec * 3.8f) * 0.64f
                            val dLaser = abs(nx - laserX)
                            val beam = exp(-(dLaser * 4.0f) * (dLaser * 4.0f))
                            lum = max(lum, 0.45f + 0.55f * beam)
                            acc = max(acc, 0.55f + 0.45f * beam)
                        }
                        // Orthogonal data packets flying from screen edges into the active frontier
                        val onHorizTrack = abs(ny - frontierY) < 0.055f && abs(nx) > 0.68f && abs(nx) < 1.95f
                        val onVertTrack = (abs(nx + 0.36f) < 0.055f || abs(nx - 0.36f) < 0.055f) && abs(ny) > 0.68f && abs(ny) < 1.55f
                        if (onHorizTrack) {
                            val dEdge = abs(nx) - 0.68f
                            val pulse = (dEdge + tSec * 1.45f) % 0.52f
                            if (pulse < 0.12f) {
                                lum = max(lum, 0.78f)
                                if (pulse < 0.05f) acc = max(acc, 0.90f)
                            } else {
                                lum = max(lum, 0.10f)
                            }
                        } else if (onVertTrack) {
                            val dEdge = abs(ny) - 0.68f
                            val pulse = (dEdge + tSec * 1.25f) % 0.58f
                            if (pulse < 0.11f) {
                                lum = max(lum, 0.64f)
                            } else {
                                lum = max(lum, 0.08f)
                            }
                        }
                    }
                }
                3 -> {
                    // 4. ДРАЙВЕРЫ: dot-matrix chip/crystal in center with orthogonal traces to 4 sides & pulsing signals
                    val ax = abs(nx)
                    val ay = abs(ny)
                    val inBody = ax <= 0.44f && ay <= 0.44f
                    val inFrame = inBody && (ax >= 0.31f || ay >= 0.31f)
                    val inCore = (ax + ay) <= 0.20f
                    if (inFrame) {
                        lum = max(lum, 0.88f)
                    } else if (inCore) {
                        val pulse = 0.65f + 0.35f * sin(tSec * 4.2f)
                        lum = max(lum, pulse)
                        if (pulse > 0.86f) acc = max(acc, (pulse - 0.86f) * 6f)
                    }
                    // 3 parallel orthogonal traces on each of the 4 sides
                    val traceOffsets = (abs(ay) < 0.048f || abs(ay - 0.24f) < 0.048f)
                    val traceOffsetsV = (abs(ax) < 0.048f || abs(ax - 0.24f) < 0.048f)
                    val onHTrace = traceOffsets && ax > 0.44f && ax < 1.55f
                    val onVTrace = traceOffsetsV && ay > 0.44f && ay < 1.25f
                    if (onHTrace || onVTrace) {
                        val coord = if (onHTrace) ax - 0.44f else ay - 0.44f
                        val wave = ((coord - tSec * 1.1f) % 0.48f + 0.48f) % 0.48f
                        lum = max(lum, 0.20f)
                        if (wave < 0.11f) {
                            val intensity = 1f - wave / 0.11f
                            lum = max(lum, 0.48f + intensity * 0.52f)
                            if (wave < 0.052f) acc = max(acc, intensity)
                        }
                    }
                }
                4 -> {
                    // 5. ЗАГРУЗКА (UEFI): ascending stream of crisp dot-matrix chevrons '^' through central UEFI gate
                    val ax = abs(nx)
                    val ay = abs(ny)
                    // Central UEFI gate pillars
                    val onPillar = abs(ax - 0.72f) < 0.06f && ay <= 0.62f
                    val onCap = (abs(ay - 0.62f) < 0.055f) && ax >= 0.50f && ax <= 0.76f
                    if (onPillar || onCap) {
                        lum = max(lum, 0.74f)
                    }
                    // Ascending chevrons '^' inside the gate
                    if (ax <= 0.58f && ay <= 0.85f) {
                        val chevPhase = ((ny - ax * 0.72f + tSec * 0.95f) % 0.44f + 0.44f) % 0.44f
                        if (chevPhase < 0.085f) {
                            val env = 1f - (ay / 0.85f) * 0.35f
                            lum = max(lum, 0.88f * env)
                            // Pinpoint accent right as a chevron crosses the center threshold (ny ~ 0)
                            if (abs(ny) < 0.14f) acc = max(acc, (1f - abs(ny) / 0.14f) * 0.92f)
                        }
                    }
                }
                else -> {
                    // 6. ЗАПУСК (First Boot): assembled logo pulse + concentric dot-matrix waves radiating outward
                    if (wMask > 0f) {
                        val breathe = 0.82f + 0.18f * sin(tSec * 3.0f - dist * 2.5f)
                        lum = max(lum, breathe)
                    } else if (dist > 0.74f) {
                        val r1 = ((tSec * 0.72f) % 1.65f) + 0.72f
                        val r2 = (((tSec * 0.72f) + 0.825f) % 1.65f) + 0.72f
                        val w1 = exp(-((dist - r1) * 5.2f).let { it * it })
                        val w2 = exp(-((dist - r2) * 5.2f).let { it * it })
                        val wMax = max(w1, w2)
                        val fade = (1f - ((dist - 0.72f) / 1.75f).coerceIn(0f, 1f))
                        lum = max(lum, offAlpha + wMax * 0.62f * fade)
                        if (w1 > 0.72f && dist < 1.25f) acc = max(acc, (w1 - 0.72f) * 3.2f)
                    }
                }
            }
            val lBits = java.lang.Float.floatToRawIntBits(lum).toLong() and 0xFFFFFFFFL
            val aBits = java.lang.Float.floatToRawIntBits(acc).toLong() and 0xFFFFFFFFL
            return (lBits shl 32) or aBits
        }

        val count = st.count
        for (i in 0 until count) {
            val nx = st.nxArr[i]
            val ny = st.nyArr[i]
            val dist = st.distArr[i]
            val ang = st.angArr[i]
            val wMask = st.winMask[i]

            var lum: Float
            var acc: Float
            if (hasError) {
                val scanY = 1.15f - ((tSec * 0.85f) % 2.3f)
                val sd = (ny - scanY) * 8f
                val sw = exp(-(sd * sd))
                lum = if (wMask > 0f) 0.55f else offAlpha
                acc = if (wMask > 0f) 0.85f else 0f
                if (sw > 0.25f) { lum = max(lum, sw * 0.92f); acc = 1f }
            } else if (blend >= 0.999f || st.prevStage == st.curStage) {
                val packed = evalStage(st.curStage, nx, ny, dist, ang, wMask)
                lum = java.lang.Float.intBitsToFloat((packed ushr 32).toInt())
                acc = java.lang.Float.intBitsToFloat((packed and 0xFFFFFFFFL).toInt())
            } else {
                val p0 = evalStage(st.prevStage, nx, ny, dist, ang, wMask)
                val p1 = evalStage(st.curStage, nx, ny, dist, ang, wMask)
                val l0 = java.lang.Float.intBitsToFloat((p0 ushr 32).toInt())
                val a0 = java.lang.Float.intBitsToFloat((p0 and 0xFFFFFFFFL).toInt())
                val l1 = java.lang.Float.intBitsToFloat((p1 ushr 32).toInt())
                val a1 = java.lang.Float.intBitsToFloat((p1 and 0xFFFFFFFFL).toInt())
                lum = l0 + (l1 - l0) * blend
                acc = a0 + (a1 - a0) * blend
            }

            val alpha = max(offAlpha, min(1f, lum))
            val bin = (if (acc > 0.30f) 24 else 0) + (alpha * 23f + 0.5f).toInt()
            val pos = st.binCounts[bin]
            val arr = st.binPoints[bin]
            arr[pos] = st.xArr[i]
            arr[pos + 1] = st.yArr[i]
            st.binCounts[bin] = pos + 2
        }

        val paint = st.paint
        paint.strokeWidth = dotR * 2f
        val canvas = drawContext.canvas.nativeCanvas
        for (bin in 0 until 48) {
            val cnt = st.binCounts[bin]
            if (cnt == 0) continue
            paint.color = if (bin >= 24) accentColor else onColor
            paint.alpha = (max(offAlpha, (bin % 24) / 23f) * 255).toInt()
            canvas.drawPoints(st.binPoints[bin], 0, cnt, paint)
        }
    }
}

/**
 * OBS-style dot-matrix stinger: a diagonal curtain sweeps in, the OpenAVF
 * emblem flashes at the midpoint, then the curtain opens onto the new view.
 */
@Composable
fun StingerOverlay(
    active: Boolean,
    onMidpoint: () -> Unit,
    onFinished: () -> Unit,
    modifier: Modifier = Modifier,
) {
    var t by remember { mutableStateOf(0f) }
    var switched by remember { mutableStateOf(false) }
    var last by remember { mutableLongStateOf(0L) }

    LaunchedEffect(active) {
        if (active) { t = 0f; switched = false; last = 0L }
    }
    LaunchedEffect(active) {
        if (!active) return@LaunchedEffect
        while (t < 1f) {
            withFrameNanos { ns ->
                val dt = if (last == 0L) 0.016f else min(0.05f, (ns - last) / 1_000_000_000f)
                last = ns
                t += dt * 2.25f
                if (t >= 0.48f && !switched) { switched = true; onMidpoint() }
            }
        }
        onFinished()
    }
    if (!active && t >= 1f) return
    Canvas(modifier.fillMaxSize()) {
        val w = size.width
        val h = size.height
        val p = t.coerceIn(0f, 1f)
        val cover = if (p < 0.5f) p * 2f else (1f - p) * 2f
        val ease = cover.coerceIn(0f, 1f)
        drawRect(Color.Black.copy(alpha = ease * 0.94f))
        val step = 20.dp.toPx()
        val cols = (w / step).toInt() + 1
        val rows = (h / step).toInt() + 1
        val scale = min(w, h) * 0.24f
        val cx = w / 2f
        val cy = h / 2f
        val front = p * 2.2f
        for (r in 0 until rows) for (c in 0 until cols) {
            val x = c * step + step * 0.5f
            val y = r * step + step * 0.5f
            val diag = (x / w + y / h) * 0.5f
            val wd = (diag - (front - 0.55f)) * 7f
            val wave = exp(-(wd * wd))
            val nx = (x - cx) / scale
            val ny = (y - cy) / scale
            val inLogo = ease > 0.35f && sampleShapeMask(LedShape.OPENAVF, nx, ny) > 0f
            if (inLogo) {
                drawCircle(Color.White.copy(alpha = ease * 0.95f), 3.2.dp.toPx(), Offset(x, y))
            } else if (wave > 0.18f) {
                val color = if (wave > 0.65f) Color(0xFFD71921).copy(alpha = wave * 0.85f)
                else Color.White.copy(alpha = wave * 0.35f)
                drawCircle(color, 2.2.dp.toPx(), Offset(x, y))
            }
        }
    }
}
