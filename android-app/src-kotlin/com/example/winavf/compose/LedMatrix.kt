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
            // Symmetric shield outline matching PixelIcon("shield") for Diagnostics Probe.
            val ax = abs(nx)
            if (ny < -0.64f || ny > 0.68f) return 0f
            val maxW = if (ny <= 0.02f) 0.56f else (0.56f * (1f - ((ny - 0.02f) / 0.66f))).coerceAtLeast(0f)
            if (ax > maxW) return 0f
            val thickness = 0.145f
            val onTop = ny <= -0.64f + thickness
            val onEdge = ax >= maxW - thickness
            return if (onTop || onEdge) 1f else 0f
        }
        LedShape.GPU -> {
            // Crisp symmetric GPU chip matching PixelIcon("gpu"): square frame + center core + 2 pins per side.
            val ax = abs(nx)
            val ay = abs(ny)
            val inBody = ax <= 0.46f && ay <= 0.46f
            val inCore = ax <= 0.16f && ay <= 0.16f
            val inFrame = inBody && (ax >= 0.32f || ay >= 0.32f)
            if (inFrame || inCore) return 1f
            val pinH = ax > 0.46f && ax <= 0.68f && abs(ay - 0.19f) < 0.075f
            val pinV = ay > 0.46f && ay <= 0.68f && abs(ax - 0.19f) < 0.075f
            return if (pinH || pinV) 1f else 0f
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
    var centerXFrac = 0.5f
    var stepCached = 0f
    var shape = LedShape.WINDOWS
    var prevShape = LedShape.WINDOWS
    var transition = 1f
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

    fun ensure(widthPx: Float, heightPx: Float, shape: LedShape, stepPx: Float, logoScale: Float = 0.44f, centerXFraction: Float = 0.5f) {
        if (width == widthPx && height == heightPx && cols > 0 && this.shape == shape && this.scaleFactor == logoScale && this.centerXFrac == centerXFraction && this.stepCached == stepPx) return
        if (this.shape != shape && cols > 0) {
            prevShape = this.shape
            transition = 0f
        }
        this.shape = shape
        this.scaleFactor = logoScale
        this.centerXFrac = centerXFraction
        this.stepCached = stepPx
        width = widthPx
        height = heightPx
        cols = (width / stepPx).toInt()
        rows = (height / stepPx).toInt()
        val ox = (width - (cols - 1) * stepPx) / 2f
        val oy = (height - (rows - 1) * stepPx) / 2f
        val scale = min(width, height) * logoScale
        val cx = width * centerXFraction
        val cy = height / 2f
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
            state.ensure(w.toFloat(), h.toFloat(), shape, step, logoScale, centerXFraction)

            if (state.transition < 1f) state.transition = min(1f, state.transition + dt * 1.9f)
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
                    LedMode.IDLE -> Unit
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
