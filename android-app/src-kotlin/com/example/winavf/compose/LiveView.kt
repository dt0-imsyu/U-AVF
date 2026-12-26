package com.example.winavf.compose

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
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontWeight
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

    Column(
        Modifier
            .fillMaxSize()
            .padding(horizontal = if (phone) 14.dp else 28.dp, vertical = if (phone) 12.dp else 22.dp)
    ) {
        Row(
            Modifier.fillMaxWidth().padding(bottom = 16.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            BackButton(s["btn_back"], { actions.back() })
            DotHeading(text = s["live_title"], step = 3.2.dp, radius = 1.2.dp)
        }

        if (phone) {
            Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(14.dp)) {
                LivePreview(phone = true)
                LiveForm(state, actions)
            }
        } else {
            Row(Modifier.fillMaxSize(), horizontalArrangement = Arrangement.spacedBy(20.dp)) {
                Column(Modifier.width(300.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
                    LivePreview(phone = false)
                    Card {
                        Text(s["live_card_title"], color = p.text, fontWeight = FontWeight.SemiBold, fontSize = 15.sp)
                    }
                }
                Column(
                    Modifier.weight(1f).fillMaxHeight().verticalScroll(rememberScrollState()),
                ) {
                    LiveForm(state, actions)
                }
            }
        }
    }
}

@Composable
private fun LivePreview(phone: Boolean) {
    val p = LocalPalette.current
    Box(
        Modifier
            .fillMaxWidth()
            .height(if (phone) 170.dp else 220.dp)
            .clip(RoundedCornerShape(18.dp))
            .background(p.surface)
            .border(1.dp, p.border, RoundedCornerShape(18.dp))
    ) {
        LedMatrix(shape = LedShape.UBUNTU, mode = LedMode.IDLE, progress = 0f, modifier = Modifier.fillMaxSize())
    }
}

@Composable
private fun LiveForm(state: AppUiState, actions: OpenAvfActions) {
    val p = LocalPalette.current
    val s = strings()
    Card(Modifier.fillMaxWidth()) {
        SectionLabel(s["lbl_iso"])
        Spacer(Modifier.height(6.dp))
        Row(
            Modifier
                .fillMaxWidth()
                .background(p.bg, RoundedCornerShape(10.dp))
                .border(1.dp, p.borderStrong, RoundedCornerShape(10.dp))
                .padding(horizontal = 14.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            StatusDot(if (state.liveIsoPresent) p.ok else p.warn, size = 7.dp, glow = true)
            Text(
                state.liveIso.ifEmpty { s["live_iso_missing"] },
                style = OpenAvfType.mono.copy(fontSize = 12.sp),
                color = if (state.liveIsoPresent) p.text else p.text2,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
            SecondaryButton(s["live_pick_iso"], { actions.livePickIso() }, small = true)
        }

        Spacer(Modifier.height(16.dp))
        SectionLabel(s["lbl_ram"])
        Spacer(Modifier.height(6.dp))
        val ramOptions = listOf(2048, 3072, 4096, 5120, 5632, 5888, 6144, 7168)
        Segmented(
            options = ramOptions.map { (it / 1024.0).toString().removeSuffix(".0") + " " + s["gb"] },
            selected = ramOptions.indexOf(state.liveRamMiB).coerceAtLeast(0),
            onSelect = { actions.setLiveRam(ramOptions[it]) },
            modifier = Modifier.fillMaxWidth(),
        )

        Spacer(Modifier.height(16.dp))
        SectionLabel(s["lbl_cpu"])
        Spacer(Modifier.height(6.dp))
        Segmented(
            options = listOf("${s["cpu_all"]} (8)", "1 vCPU"),
            selected = if (state.liveOneCpu) 1 else 0,
            onSelect = { actions.setLiveOneCpu(it == 1) },
            modifier = Modifier.fillMaxWidth(),
        )

        Spacer(Modifier.height(16.dp))
        SectionLabel(s["lbl_gfx_profile"])
        Spacer(Modifier.height(6.dp))
        Segmented(
            options = state.graphicsLabels,
            selected = state.liveGfx.coerceIn(0, (state.graphicsLabels.size - 1).coerceAtLeast(0)),
            onSelect = { actions.setLiveGfx(it) },
            modifier = Modifier.fillMaxWidth(),
        )

        Spacer(Modifier.height(14.dp))
        SettingRow(
            title = s["live_net"],
            trailing = { SpringSwitch(state.liveNetwork, { actions.setLiveToggle("network", it) }) },
        )
        SettingRow(
            title = s["live_snd"],
            showDivider = false,
            trailing = { SpringSwitch(state.liveSound, { actions.setLiveToggle("sound", it) }) },
        )

        Spacer(Modifier.height(18.dp))
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp, Alignment.End)) {
            SecondaryButton(s["btn_cancel"], { actions.back() })
            PrimaryButton(
                text = s["btn_start_live"],
                onClick = { actions.launchLive() },
                icon = "play",
                enabled = !state.running && !state.booting && state.liveIsoPresent,
            )
        }
    }
}
