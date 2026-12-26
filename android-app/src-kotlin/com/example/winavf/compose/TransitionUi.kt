package com.example.winavf.compose

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.delay

/** Compact "shutting down…" card shown on the hero stage during a graceful stop. */
@Composable
fun ShutdownCard(
    title: String,
    forceLabel: String? = null,
    onForceStop: (() -> Unit)? = null,
    modifier: Modifier = Modifier,
) {
    val p = LocalPalette.current
    var tick by remember { mutableStateOf(1) }
    LaunchedEffect(Unit) {
        while (true) {
            delay(420)
            tick = tick % 3 + 1
        }
    }
    Row(
        modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(20.dp))
            .background(p.bg.copy(alpha = 0.86f))
            .border(1.dp, p.borderStrong, RoundedCornerShape(20.dp))
            .padding(horizontal = 18.dp, vertical = 14.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        PixelIcon("clock", tint = p.text2, size = 16.dp)
        Text(title, color = p.text, fontWeight = FontWeight.SemiBold, fontSize = 15.sp, modifier = Modifier.weight(1f))
        Text("•".repeat(tick), color = p.text2, fontSize = 16.sp, letterSpacing = 3.sp)
        if (forceLabel != null && onForceStop != null) {
            PrimaryButton(forceLabel, onForceStop, accent = true, small = true)
        }
    }
}

/**
 * Full-screen error state that replaces the legacy RuntimeTransitionView error
 * layout: the logo glitches in red behind a spring-animated card with real
 * detail text plus dismiss / force-stop / report actions.
 */
@Composable
fun TransitionErrorOverlay(state: AppUiState, actions: OpenAvfActions) {
    val p = LocalPalette.current
    val s = strings()
    var shown by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) { shown = true }
    val enter by animateFloatAsState(
        targetValue = if (shown) 1f else 0f,
        animationSpec = spring(dampingRatio = 0.62f, stiffness = 420f),
        label = "error-enter",
    )
    val pulse = rememberInfiniteTransition(label = "error-pulse")
    val glow by pulse.animateFloat(
        initialValue = 0.35f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(tween(900), RepeatMode.Reverse),
        label = "error-glow",
    )
    val title = state.workspaces.firstOrNull { it.os == state.selectedOs }?.title
        ?: if (state.selectedOs == OsKind.WINDOWS) "Windows" else "Ubuntu"
    val shape = if (state.selectedOs == OsKind.WINDOWS) LedShape.WINDOWS else LedShape.UBUNTU

    Box(
        Modifier
            .fillMaxSize()
            .background(p.bg)
            .pressClick({}, pressScale = 1f),
        contentAlignment = Alignment.Center,
    ) {
        LedMatrix(
            shape = shape,
            mode = LedMode.ERROR,
            progress = 100f,
            interactive = false,
            modifier = Modifier.fillMaxSize().graphicsLayer { alpha = 0.35f + 0.35f * enter },
        )
        Box(
            Modifier
                .fillMaxSize()
                .graphicsLayer {
                    alpha = enter
                    val sc = 0.9f + 0.1f * enter
                    scaleX = sc; scaleY = sc
                    translationY = (1f - enter) * 46f
                },
            contentAlignment = Alignment.Center,
        ) {
            Column(
                Modifier
                    .padding(24.dp)
                    .widthIn(max = 680.dp)
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(24.dp))
                    .background(p.surface.copy(alpha = 0.96f))
                    .border(1.dp, p.accent.copy(alpha = 0.25f + 0.5f * glow), RoundedCornerShape(24.dp))
                    .padding(24.dp),
            ) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                    Box(
                        Modifier
                            .size(44.dp)
                            .graphicsLayer {
                                val sc = 0.92f + 0.08f * glow
                                scaleX = sc; scaleY = sc
                            }
                            .clip(RoundedCornerShape(14.dp))
                            .background(p.accentSoft),
                        contentAlignment = Alignment.Center,
                    ) {
                        PixelIcon("warn", tint = p.accent, size = 20.dp)
                    }
                    Column {
                        Text(
                            if (state.transitionStorageError) s["tr_storage_title"] else s["tr_error_title"],
                            color = p.text,
                            fontWeight = FontWeight.SemiBold,
                            fontSize = 18.sp,
                        )
                        Text(title, color = p.text2, style = OpenAvfType.mono.copy(fontSize = 12.sp))
                    }
                }
                Spacer(Modifier.height(16.dp))
                Text(
                    state.transitionError.ifEmpty { "—" },
                    color = p.text2,
                    fontSize = 13.sp,
                    lineHeight = 19.sp,
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(max = 260.dp)
                        .clip(RoundedCornerShape(14.dp))
                        .background(p.bg)
                        .border(1.dp, p.border, RoundedCornerShape(14.dp))
                        .padding(14.dp)
                        .verticalScroll(rememberScrollState()),
                )
                Spacer(Modifier.height(18.dp))
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp, Alignment.End)) {
                    SecondaryButton(s["tr_dismiss"], { actions.transitionDismiss() })
                    if (state.canForceStop) {
                        PrimaryButton(s["tr_stop"], { actions.transitionStop() }, accent = true)
                    } else if (!state.transitionStorageError) {
                        PrimaryButton(s["tr_report"], { actions.transitionReport() })
                    }
                }
                if (!state.canForceStop && !state.transitionStorageError) {
                    Spacer(Modifier.height(10.dp))
                    Text(s["tr_error_note"], color = p.text3, fontSize = 12.sp)
                }
            }
        }
    }
}
