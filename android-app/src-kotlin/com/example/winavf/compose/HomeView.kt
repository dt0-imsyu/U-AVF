package com.example.winavf.compose

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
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
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlin.math.floor
import kotlin.math.min

/** Dot heading when the custom title uses glyphs from the dot font, plain text otherwise. */
@Composable
fun DotOrTitle(text: String, modifier: Modifier = Modifier) {
    val upper = text.uppercase()
    val supported = upper.isNotEmpty() && upper.all { DotFontData.GLYPHS.containsKey(it) }
    if (supported) {
        DotHeading(text = upper, modifier = modifier, step = 4.dp, radius = 1.45.dp)
    } else {
        Text(
            text.uppercase(),
            color = LocalPalette.current.text,
            fontWeight = FontWeight.SemiBold,
            fontSize = 24.sp,
            letterSpacing = (-0.4).sp,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = modifier,
        )
    }
}

/** Estimated seconds per boot stage, used for the smooth progress estimate. */
private fun stageSeconds(os: OsKind): FloatArray =
    if (os == OsKind.WINDOWS) floatArrayOf(6f, 11f, 20f, 25f, 38f, 10f)
    else floatArrayOf(5f, 7f, 16f, 15f, 32f)

@Composable
private fun DiagChip(state: AppUiState, onClick: () -> Unit) {
    val p = LocalPalette.current
    val s = strings()
    val dot = when (state.diagStatus) {
        "pass" -> p.ok
        "scan" -> p.warn
        "partial" -> p.warn
        "fail" -> p.accent
        else -> p.text3
    }
    val text = when (state.diagStatus) {
        "scan" -> "${s["chip_diag_running"]} ${state.diagPassed}/${state.diagTotal}"
        "pass" -> "${s["chip_diag_pass"]} · ${state.diagPassed}/${state.diagTotal}"
        "partial", "fail" -> "${s["chip_diag_partial"]} · ${state.diagPassed}/${state.diagTotal}"
        else -> s["chip_diag_wait"]
    }
    PillChip(text = text, dotColor = dot, onClick = onClick)
}

@Composable
fun HomeView(
    state: AppUiState,
    actions: OpenAvfActions,
    phone: Boolean,
) {
    val p = LocalPalette.current
    val s = strings()
    val ws = state.workspaces.firstOrNull { it.os == state.selectedOs } ?: state.workspaces.firstOrNull()?.takeUnless { state.booting || state.shuttingDown }
    val bootOs = state.selectedOs ?: ws?.os ?: OsKind.UBUNTU
    val stages = Stages.forOs(bootOs)
    val booting = state.booting
    val shuttingDown = state.shuttingDown

    // Estimate only within the last confirmed stage. Later events move the
    // target immediately, but the visual rate stays bounded across jumps.
    var smooth by remember(bootOs, booting) { mutableFloatStateOf(0f) }
    val liveTarget by rememberUpdatedState(state.bootProgress.coerceIn(0, 100).toFloat())
    LaunchedEffect(booting, bootOs) {
        if (!booting) return@LaunchedEffect
        val seconds = stageSeconds(bootOs)
        var last = withFrameNanos { it }
        while (true) {
            withFrameNanos { now ->
                val dt = ((now - last) / 1e9f).coerceIn(0f, .06f)
                last = now
                val goal = liveTarget
                val idx = stages.indexOfFirst { goal <= it.end }.coerceAtLeast(0)
                val end = stages[idx].end.toFloat()
                // Slow down towards the stage boundary instead of hitting a hard cap.
                val rate = (end - smooth) * 1.45f / seconds[idx]
                smooth = when {
                    goal == 100f -> min(100f, smooth + dt * 160f)
                    smooth < goal -> min(goal, smooth + dt * min(35f, 5f + 3f * (goal - smooth)))
                    else -> min(99.9f, smooth + dt * rate)
                }
            }
        }
    }
    val pct = if (booting) smooth else 0f
    val activeIdx = stages.indexOfFirst { pct <= it.end }.let { if (it < 0) stages.lastIndex else it }
    val prevEnd = if (activeIdx == 0) 0f else stages[activeIdx - 1].end.toFloat()
    val stageEnd = stages[activeIdx].end.toFloat()
    val localPct = ((pct - prevEnd) / (stageEnd - prevEnd).coerceAtLeast(1f)).coerceIn(0f, 1f)

    Column(
        Modifier
            .fillMaxSize()
            .padding(horizontal = if (phone) 14.dp else 28.dp, vertical = if (phone) 12.dp else 22.dp)
    ) {
        // ---------- top bar ----------
        Row(
            Modifier.fillMaxWidth().padding(bottom = if (phone) 10.dp else 16.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            PillChip(
                text = s["chip_storage"] + (if (state.storageLabel.isNotEmpty()) " · " + state.storageLabel else ""),
                icon = "disk",
                onClick = { if (ws != null) actions.navigate(AppView.WS_SETTINGS) else actions.navigate(AppView.CREATE) },
            )
            if (!phone) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    state.recentLabel?.let { recent ->
                        PillChip(text = recent, icon = "clock", onClick = { actions.navigate(AppView.DIAGNOSTICS) })
                    }
                    DiagChip(state) { actions.navigate(AppView.DIAGNOSTICS) }
                }
            }
        }

        // ---------- hero LED stage ----------
        Box(
            Modifier
                .weight(1f)
                .fillMaxWidth()
                .clip(RoundedCornerShape(if (phone) 22.dp else 24.dp))
                .background(p.surface)
                .border(1.dp, p.border, RoundedCornerShape(if (phone) 22.dp else 24.dp))
        ) {
            val osShape = if (bootOs == OsKind.WINDOWS) LedShape.WINDOWS else LedShape.UBUNTU
            val heroShape = if (booting || state.running) osShape else LedShape.OPENAVF
            val heroMode = when {
                booting -> LedMode.BOOTING
                state.running -> LedMode.RUNNING
                else -> LedMode.IDLE
            }
            LedMatrix(
                shape = heroShape,
                mode = heroMode,
                progress = if (booting) pct else state.bootProgress.toFloat(),
                modifier = Modifier.fillMaxSize(),
            )

            androidx.compose.animation.AnimatedVisibility(
                visible = booting,
                modifier = Modifier.align(Alignment.BottomCenter),
                enter = fadeIn(tween(220)) + slideInVertically(tween(320)) { it / 4 },
                exit = fadeOut(tween(150)) + slideOutVertically(tween(200)) { it / 4 },
            ) {
                Column(
                    Modifier
                        .fillMaxWidth()
                        .padding(if (phone) 14.dp else 20.dp)
                        .clip(RoundedCornerShape(18.dp))
                        .background(p.bg.copy(alpha = 0.88f))
                        .border(1.dp, p.borderStrong, RoundedCornerShape(18.dp))
                        .padding(horizontal = 18.dp, vertical = 15.dp)
                ) {
                    Row(
                        Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        Column(Modifier.weight(1f)) {
                            val st = stages[activeIdx]
                            Text(
                                text = "${activeIdx + 1}/${stages.size} · " + (if (state.language == "ru") st.titleRu else st.titleEn),
                                color = p.text,
                                fontWeight = FontWeight.SemiBold,
                                fontSize = 13.sp,
                            )
                            Text(
                                text = if (state.language == "ru") st.detailRu else st.detailEn,
                                color = p.text2,
                                style = OpenAvfType.mono.copy(fontSize = 11.sp),
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.padding(top = 2.dp),
                            )
                        }
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            DotHeading(text = "${floor(pct).toInt()}%", step = 3.2.dp, radius = 1.2.dp)
                            if (state.transitionWaiting) {
                                SecondaryButton(text = s["tr_wait"], onClick = { actions.transitionWait() }, small = true)
                            }
                            if (state.canForceStop) {
                                SecondaryButton(text = s["tr_stop"], onClick = { actions.transitionStop() }, small = true)
                            }
                        }
                    }
                    Spacer(Modifier.height(12.dp))
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        stages.forEachIndexed { index, stage ->
                            val fill = when {
                                index < activeIdx -> 1f
                                index == activeIdx -> localPct
                                else -> 0f
                            }
                            val fillColor = when {
                                index < activeIdx -> p.ok
                                index == activeIdx -> p.accent
                                else -> p.text3
                            }
                            Column(Modifier.weight(1f)) {
                                PixelProgress(fill, fillColor, p.border)
                                Spacer(Modifier.height(5.dp))
                                Text(
                                    text = (if (state.language == "ru") stage.nameRu else stage.nameEn).uppercase(),
                                    color = when {
                                        index == activeIdx -> p.text
                                        index < activeIdx -> p.text2
                                        else -> p.text3
                                    },
                                    style = OpenAvfType.mono.copy(fontSize = 10.sp),
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                        }
                    }
                }
            }
            androidx.compose.animation.AnimatedVisibility(
                visible = shuttingDown && !booting,
                modifier = Modifier.align(Alignment.BottomCenter),
                enter = fadeIn(tween(220)) + slideInVertically(tween(320)) { it / 4 },
                exit = fadeOut(tween(150)) + slideOutVertically(tween(200)) { it / 4 },
            ) {
                Box(
                    Modifier
                        .fillMaxWidth()
                        .padding(if (phone) 16.dp else 22.dp)
                ) {
                    ShutdownCard(
                        title = s["tr_shutting"],
                        forceLabel = s["tr_force_stop"],
                        onForceStop = { actions.forceStopVm() },
                    )
                }
            }
        }

        // ---------- footer ----------
        if (ws == null && (booting || shuttingDown)) return@Column
        if (ws == null) {
            // Empty state: no workspace exists in storage yet.
            if (phone) {
                Column(Modifier.fillMaxWidth().padding(top = 12.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Column {
                        DotHeading(text = s["home_empty_title"], step = 3.4.dp, radius = 1.25.dp)
                        Text(s["home_empty_body"], color = p.text2, fontSize = 12.sp, modifier = Modifier.padding(top = 4.dp))
                    }
                    PrimaryButton(
                        text = s["btn_create_ws"],
                        onClick = { actions.navigate(AppView.CREATE) },
                        icon = "plus",
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
            } else {
                Row(
                    Modifier.fillMaxWidth().padding(top = 18.dp),
                    verticalAlignment = Alignment.Bottom,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Column {
                        DotHeading(text = s["home_empty_title"], step = 3.6.dp, radius = 1.3.dp)
                        Text(s["home_empty_body"], color = p.text2, fontSize = 13.sp, modifier = Modifier.padding(top = 4.dp))
                    }
                    PrimaryButton(s["btn_create_ws"], { actions.navigate(AppView.CREATE) }, icon = "plus")
                }
            }
        } else if (phone) {
            Column(Modifier.fillMaxWidth().padding(top = 12.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Column {
                    DotOrTitle(ws.title)
                    Text(ws.sub, color = p.text2, style = OpenAvfType.mono.copy(fontSize = 12.sp), modifier = Modifier.padding(top = 4.dp))
                }
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (state.running && state.desktopVisible) {
                        SecondaryButton(s["btn_open_screen"], { actions.openSession() }, icon = "display", modifier = Modifier.weight(1f))
                    }
                    if (state.running || shuttingDown) {
                        PrimaryButton(
                            text = if (shuttingDown) s["tr_force_stop"] else s["btn_stop"],
                            onClick = { if (shuttingDown) actions.forceStopVm() else actions.stopVm() },
                            accent = true,
                            modifier = Modifier.weight(1f),
                        )
                    } else {
                        PrimaryButton(
                            text = if (booting) s["btn_booting"] else s["btn_launch"],
                            onClick = { if (booting) actions.transitionStop() else actions.launchSelected() },
                            icon = if (booting) null else "play",
                            modifier = Modifier.weight(1f),
                        )
                    }
                    IconButton("more", { actions.openWorkspaceMenu() })
                }
            }
        } else {
            Row(
                Modifier.fillMaxWidth().padding(top = 18.dp),
                verticalAlignment = Alignment.Bottom,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Column {
                    DotOrTitle(ws.title)
                    Text(ws.sub, color = p.text2, style = OpenAvfType.mono.copy(fontSize = 12.sp), modifier = Modifier.padding(top = 4.dp))
                }
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    if (state.running && state.desktopVisible) {
                        SecondaryButton(s["btn_open_screen"], { actions.openSession() }, icon = "display")
                    }
                    SecondaryButton(s["nav_settings"], { actions.navigate(AppView.WS_SETTINGS) })
                    if (state.running || shuttingDown) {
                        PrimaryButton(
                            text = if (shuttingDown) s["tr_force_stop"] else s["btn_stop"],
                            onClick = { if (shuttingDown) actions.forceStopVm() else actions.stopVm() },
                            accent = true,
                        )
                    } else {
                        PrimaryButton(
                            text = if (booting) s["btn_booting"] else s["btn_launch"],
                            onClick = { if (booting) actions.transitionStop() else actions.launchSelected() },
                            icon = if (booting) null else "play",
                        )
                    }
                    IconButton("more", { actions.openWorkspaceMenu() })
                }
            }
        }
    }
}
