package com.example.winavf.compose

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateIntAsState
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
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

@Composable
fun InstallerView(
    state: AppUiState,
    actions: OpenAvfActions,
    phone: Boolean,
) {
    val p = LocalPalette.current
    val s = strings()
    val stages = Stages.INSTALL
    val live = state.winInstall
    val hasError = live.errorMessage.isNotEmpty()
    val target = if (live.active) live.percent.coerceIn(0, 100) else if (state.installActive) state.installProgress.coerceIn(0, 100) else 100
    val progress by animateIntAsState(target, tween(450), label = "installation")
    val stageIndex = when (live.stageKey) {
        "PREP" -> 0
        "INIT", "PARTITION" -> 1
        "DISM" -> 2
        "DRIVERS", "SYNC_TASK" -> 3
        "BOOT", "WINPE_DONE" -> 4
        "FIRST_BOOT" -> 5
        else -> stages.indexOfFirst { progress <= it.end }.coerceAtLeast(0).let {
            if (progress >= 100) stages.lastIndex else it
        }
    }
    val stage = stages[stageIndex]
    val stagePrevEnd = if (stageIndex == 0) 0 else stages[stageIndex - 1].end
    val stageSpan = (stage.end - stagePrevEnd).coerceAtLeast(1)
    val stageProgressFrac = if (stageIndex == 2 && live.dismPercent >= 0f) {
        (live.dismPercent / 100f).coerceIn(0f, 1f)
    } else {
        ((progress - stagePrevEnd).toFloat() / stageSpan.toFloat()).coerceIn(0f, 1f)
    }
    val done = !hasError && (progress >= 100 || (!state.installActive && !live.active))
    var showConsole by remember { mutableStateOf(false) }

    val elapsedText = remember(live.elapsedSeconds) {
        val m = live.elapsedSeconds / 60L
        val sec = live.elapsedSeconds % 60L
        String.format(java.util.Locale.US, "%02d:%02d", m, sec)
    }

    Box(Modifier.fillMaxSize().background(p.bg)) {
        InstallerLedMatrix(
            stageIndex = stageIndex,
            stageProgress = stageProgressFrac,
            hasError = hasError,
            modifier = Modifier.fillMaxSize(),
        )
        Column(
            Modifier
                .fillMaxSize()
                .padding(horizontal = if (phone) 16.dp else 34.dp, vertical = if (phone) 16.dp else 28.dp),
            verticalArrangement = Arrangement.SpaceBetween,
        ) {
            // Top bar
            Row(
                Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                    modifier = Modifier.weight(1f),
                ) {
                    BrandMark(size = 34.dp)
                    Column {
                        Text(s["inst_title"], color = p.text, fontWeight = FontWeight.SemiBold, fontSize = 15.sp)
                        val targetLine = if (live.editionLabel.isNotEmpty()) {
                            "${live.editionLabel} · ${live.language} · ${live.diskSizeGib} ${s["gb"]}"
                        } else if (state.createOs == OsKind.WINDOWS) {
                            s["inst_target_win"]
                        } else {
                            s["inst_target_ubu"]
                        }
                        Text(
                            targetLine,
                            color = p.text2,
                            style = OpenAvfType.mono.copy(fontSize = 11.sp),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (live.elapsedSeconds > 0L) {
                        PillChip(text = elapsedText)
                    }
                    SecondaryButton(
                        text = if (showConsole) s["inst_console_hide"] else s["inst_console"],
                        onClick = { showConsole = !showConsole },
                        small = true,
                    )
                    if (hasError) {
                        PrimaryButton(s["btn_close"], { actions.finishInstall() }, small = true)
                    } else {
                        SecondaryButton(s["btn_abort"], { actions.cancelInstall() }, small = true)
                    }
                }
            }

            // Toggleable live WinPE / DISM console overlay
            AnimatedVisibility(
                visible = showConsole,
                enter = fadeIn(tween(180)) + expandVertically(tween(220)),
                exit = fadeOut(tween(140)) + shrinkVertically(tween(180)),
                modifier = Modifier.weight(1f, fill = false).padding(vertical = 14.dp),
            ) {
                val consoleScroll = rememberScrollState()
                LaunchedEffect(live.consoleLines.size) {
                    consoleScroll.animateScrollTo(consoleScroll.maxValue)
                }
                Column(
                    Modifier
                        .fillMaxWidth()
                        .heightIn(min = 140.dp, max = if (phone) 260.dp else 360.dp)
                        .clip(RoundedCornerShape(18.dp))
                        .background(p.bg.copy(alpha = 0.92f))
                        .border(1.dp, p.borderStrong, RoundedCornerShape(18.dp))
                        .padding(horizontal = 16.dp, vertical = 12.dp),
                ) {
                    Row(
                        Modifier.fillMaxWidth().padding(bottom = 8.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            s["inst_console"].uppercase(),
                            color = p.text3,
                            style = OpenAvfType.monoSmall,
                        )
                        Text(
                            "${live.consoleLines.size} lines",
                            color = p.text3,
                            style = OpenAvfType.monoSmall,
                        )
                    }
                    Column(
                        Modifier
                            .fillMaxWidth()
                            .verticalScroll(consoleScroll),
                    ) {
                        if (live.consoleLines.isEmpty()) {
                            Text(s["inst_console_empty"], color = p.text3, style = OpenAvfType.mono.copy(fontSize = 11.sp))
                        } else {
                            Text(
                                text = live.consoleLines.joinToString("\n"),
                                color = p.text2,
                                style = OpenAvfType.mono.copy(fontSize = 11.sp, lineHeight = 16.sp),
                            )
                        }
                    }
                }
            }

            // Bottom progress card
            Column(
                Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(22.dp))
                    .background(p.surface.copy(alpha = 0.92f))
                    .border(1.dp, if (hasError) p.accent.copy(alpha = 0.65f) else p.borderStrong, RoundedCornerShape(22.dp))
                    .padding(horizontal = 22.dp, vertical = 18.dp),
            ) {
                Row(
                    Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Column(Modifier.weight(1f).padding(end = 14.dp)) {
                        Text(
                            text = when {
                                hasError -> s["inst_error"]
                                state.language == "en" -> stage.titleEn
                                else -> stage.titleRu
                            },
                            color = if (hasError) p.accent else p.text,
                            fontWeight = FontWeight.SemiBold,
                            fontSize = 16.sp,
                        )
                        val detailText = when {
                            hasError -> live.errorMessage
                            live.detail.isNotEmpty() -> live.detail
                            state.language == "en" -> stage.detailEn
                            else -> stage.detailRu
                        }
                        Text(
                            text = detailText,
                            color = if (hasError) p.accent.copy(alpha = 0.9f) else p.text2,
                            style = OpenAvfType.mono.copy(fontSize = 12.sp),
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.padding(top = 4.dp),
                        )
                    }
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        DotHeading(text = "$progress%", step = 3.2.dp, radius = 1.25.dp)
                        if (done) {
                            PrimaryButton(s["btn_launch_now"], { actions.finishInstall() }, small = true)
                        }
                    }
                }
                Spacer(Modifier.height(16.dp))
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    stages.forEachIndexed { index, st ->
                        val reached = index <= stageIndex
                        Column(Modifier.weight(1f)) {
                            val previous = if (index == 0) 0 else stages[index - 1].end
                            PixelProgress(
                                fraction = (progress - previous).toFloat() / (st.end - previous),
                                active = p.accent,
                                track = p.borderStrong,
                            )
                            Spacer(Modifier.height(6.dp))
                            Text(
                                (if (state.language == "ru") st.nameRu else st.nameEn).uppercase(),
                                color = if (reached) p.text2 else p.text3,
                                style = OpenAvfType.monoSmall,
                                fontSize = 9.sp,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }
                }
            }
        }
    }
}
