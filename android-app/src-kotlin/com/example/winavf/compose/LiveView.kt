package com.example.winavf.compose

import androidx.compose.animation.AnimatedVisibility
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
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

@Composable
fun LiveView(
    state: AppUiState,
    actions: OpenAvfActions,
    phone: Boolean,
) {
    val p = LocalPalette.current
    val s = strings()
    var showTooltip by remember { mutableStateOf(false) }
    var infoTick by remember { mutableIntStateOf(0) }
    val stageShape = RoundedCornerShape(if (phone) 22.dp else 24.dp)

    Column(
        Modifier
            .fillMaxSize()
            .padding(horizontal = if (phone) 14.dp else 28.dp, vertical = if (phone) 12.dp else 22.dp)
    ) {
        Row(
            Modifier.fillMaxWidth().padding(bottom = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            BackButton(s["btn_back"], { actions.back() })
            PixelIcon("ubuntu", tint = p.text, size = if (phone) 18.dp else 22.dp)
            DotHeading(text = s["live_title"], step = if (phone) 2.6.dp else 3.1.dp, radius = if (phone) 1.0.dp else 1.2.dp)
            Box(
                Modifier
                    .size(28.dp)
                    .clip(RoundedCornerShape(50))
                    .background(if (showTooltip) p.surface2 else p.surface)
                    .border(1.dp, if (showTooltip) p.borderStrong else p.border, RoundedCornerShape(50))
                    .pressClick({ infoTick++; showTooltip = !showTooltip }, pressScale = 0.92f),
                contentAlignment = Alignment.Center,
            ) {
                AnimatedPixelIcon("info", trigger = infoTick, tint = if (showTooltip) p.text else p.text2, size = 14.dp)
            }
        }

        AnimatedVisibility(
            visible = showTooltip,
            enter = fadeIn(tween(160)) + expandVertically(tween(180)),
            exit = fadeOut(tween(130)) + shrinkVertically(tween(150)),
        ) {
            Row(
                Modifier
                    .padding(bottom = 12.dp)
                    .widthIn(max = 580.dp)
                    .clip(RoundedCornerShape(12.dp))
                    .background(p.surface)
                    .border(1.dp, p.borderStrong, RoundedCornerShape(12.dp))
                    .padding(horizontal = 14.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                PixelIcon("info", tint = p.text2, size = 14.dp)
                Text(
                    text = s["live_tooltip"],
                    color = p.text2,
                    fontSize = 12.sp,
                    lineHeight = 17.sp,
                    modifier = Modifier.weight(1f),
                )
            }
        }

        // Exact same bright LED matrix stage as HomeView with animated Ubuntu logo & ambient waves
        Box(
            Modifier
                .weight(1f)
                .fillMaxWidth()
                .clip(stageShape)
                .background(p.surface)
                .border(1.dp, p.border, stageShape)
        ) {
            LedMatrix(
                shape = LedShape.UBUNTU,
                mode = LedMode.AMBIENT,
                progress = 0f,
                logoScale = 0.56f,
                modifier = Modifier.fillMaxSize(),
            )

            Box(
                Modifier
                    .fillMaxSize()
                    .verticalScroll(rememberScrollState())
                    .padding(if (phone) 12.dp else 24.dp),
                contentAlignment = if (phone) Alignment.TopCenter else Alignment.Center,
            ) {
                LiveForm(
                    state = state,
                    actions = actions,
                    modifier = Modifier.fillMaxWidth().widthIn(max = 580.dp),
                )
            }
        }
    }
}

@Composable
private fun LiveForm(state: AppUiState, actions: OpenAvfActions, modifier: Modifier = Modifier) {
    val p = LocalPalette.current
    val s = strings()
    val shape = RoundedCornerShape(22.dp)
    var isoTick by remember { mutableIntStateOf(0) }
    var isoInfoTick by remember { mutableIntStateOf(0) }
    var showIsoHint by remember { mutableStateOf(false) }
    var ramTick by remember { mutableIntStateOf(0) }
    var cpuTick by remember { mutableIntStateOf(0) }
    var gfxTick by remember { mutableIntStateOf(0) }
    var netTick by remember { mutableIntStateOf(0) }
    var sndTick by remember { mutableIntStateOf(0) }

    Column(
        modifier
            .clip(shape)
            .background(if (p.isLight) p.surface.copy(alpha = 0.84f) else p.bg.copy(alpha = 0.72f))
            .border(1.dp, p.borderStrong, shape)
            .padding(horizontal = 22.dp, vertical = 20.dp),
    ) {
        FieldLabel(icon = "iso", text = s["lbl_iso"], trigger = isoTick)
        Spacer(Modifier.height(7.dp))
        IsoFieldBox(
            isoPresent = state.liveIsoPresent,
            isoLabel = state.liveIso.ifEmpty { s["live_iso_missing"] },
            loading = state.ubuntuIsoLoading,
            progress = state.ubuntuIsoProgress,
            showHint = showIsoHint,
            hintTrigger = isoInfoTick,
            onToggleHint = { isoInfoTick++; showIsoHint = !showIsoHint },
            onPick = { isoTick++; actions.livePickIso() },
        )

        IsoHintCard(
            visible = showIsoHint,
            windows = false,
            onOpenUrl = { actions.openUrl(it) },
        )

        Spacer(Modifier.height(16.dp))
        FieldLabel(icon = "ram", text = s["lbl_ram"], trigger = ramTick)
        Spacer(Modifier.height(7.dp))
        val ramOptions = listOf(2048, 3072, 4096, 5120, 5632, 5888, 6144, 7168)
        Segmented(
            options = ramOptions.map { (it / 1024.0).toString().removeSuffix(".0") + " " + s["gb"] },
            selected = ramOptions.indexOf(state.liveRamMiB).coerceAtLeast(0),
            onSelect = { ramTick++; actions.setLiveRam(ramOptions[it]) },
            modifier = Modifier.fillMaxWidth(),
        )

        Spacer(Modifier.height(16.dp))
        FieldLabel(icon = "cpu", text = s["lbl_cpu"], trigger = cpuTick)
        Spacer(Modifier.height(7.dp))
        val hostCpus = Runtime.getRuntime().availableProcessors().coerceAtLeast(1)
        Segmented(
            options = listOf("${s["cpu_all"]} ($hostCpus)", "1 vCPU"),
            selected = if (state.liveOneCpu) 1 else 0,
            onSelect = { cpuTick++; actions.setLiveOneCpu(it == 1) },
            modifier = Modifier.fillMaxWidth(),
        )

        Spacer(Modifier.height(16.dp))
        FieldLabel(icon = "gpu", text = s["lbl_gfx_profile"], trigger = gfxTick)
        Spacer(Modifier.height(7.dp))
        Segmented(
            options = state.graphicsLabels,
            selected = state.liveGfx.coerceIn(0, (state.graphicsLabels.size - 1).coerceAtLeast(0)),
            onSelect = { gfxTick++; actions.setLiveGfx(it) },
            modifier = Modifier.fillMaxWidth(),
        )

        Spacer(Modifier.height(14.dp))
        SettingRow(
            title = s["live_net"],
            icon = "net",
            animateTrigger = netTick,
            trailing = { SpringSwitch(state.liveNetwork, { netTick++; actions.setLiveToggle("network", it) }) },
        )
        SettingRow(
            title = s["live_snd"],
            icon = "sound",
            animateTrigger = sndTick,
            showDivider = false,
            trailing = { SpringSwitch(state.liveSound, { sndTick++; actions.setLiveToggle("sound", it) }) },
        )

        Spacer(Modifier.height(20.dp))
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp, Alignment.End)) {
            SecondaryButton(s["btn_cancel"], { actions.back() })
            PrimaryButton(
                text = s["btn_start_live"],
                onClick = { actions.launchLive() },
                icon = "play",
                enabled = !state.running && !state.booting && state.liveIsoPresent && !state.ubuntuIsoLoading,
            )
        }
    }
}
