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
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

@Composable
fun CreateView(
    state: AppUiState,
    actions: OpenAvfActions,
    phone: Boolean,
) {
    val p = LocalPalette.current
    val s = strings()
    val windows = state.createOs == OsKind.WINDOWS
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
            DotHeading(text = if (windows) s["dot_new_win"] else s["dot_new_ubu"], step = 3.2.dp, radius = 1.2.dp)
        }

        if (phone) {
            Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(14.dp)) {
                CreatePreview(state, phone = true)
                CreateForm(state, actions)
            }
        } else {
            Row(Modifier.fillMaxSize(), horizontalArrangement = Arrangement.spacedBy(20.dp)) {
                Column(Modifier.width(300.dp)) {
                    CreatePreview(state, phone = false)
                }
                Column(Modifier.weight(1f).fillMaxHeight().verticalScroll(rememberScrollState())) {
                    CreateForm(state, actions)
                }
            }
        }
    }
}

@Composable
private fun CreatePreview(state: AppUiState, phone: Boolean) {
    val p = LocalPalette.current
    Box(
        Modifier
            .fillMaxWidth()
            .height(if (phone) 160.dp else 220.dp)
            .clip(RoundedCornerShape(18.dp))
            .background(p.surface)
            .border(1.dp, p.border, RoundedCornerShape(18.dp))
    ) {
        LedMatrix(
            shape = if (state.createOs == OsKind.WINDOWS) LedShape.WINDOWS else LedShape.UBUNTU,
            mode = LedMode.IDLE,
            progress = 0f,
            modifier = Modifier.fillMaxSize(),
        )
    }
}

@Composable
private fun CreateForm(state: AppUiState, actions: OpenAvfActions) {
    val p = LocalPalette.current
    val s = strings()
    val windows = state.createOs == OsKind.WINDOWS
    val defaultName = if (windows) s["create_name_win"] else s["create_name_ubu"]
    Card(Modifier.fillMaxWidth()) {
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp), modifier = Modifier.fillMaxWidth()) {
            OsChoice(
                title = "Windows 11",
                sub = s["create_win_sub"],
                selected = windows,
                modifier = Modifier.weight(1f),
                onClick = { actions.setCreateOs(OsKind.WINDOWS) },
            )
            OsChoice(
                title = "Ubuntu 24.04 LTS",
                sub = s["create_ubu_sub"],
                selected = !windows,
                modifier = Modifier.weight(1f),
                onClick = { actions.setCreateOs(OsKind.UBUNTU) },
            )
        }

        Spacer(Modifier.height(16.dp))
        SectionLabel(s["lbl_ws_name"])
        Spacer(Modifier.height(6.dp))
        Box(
            Modifier
                .fillMaxWidth()
                .background(p.bg, RoundedCornerShape(10.dp))
                .border(1.dp, p.borderStrong, RoundedCornerShape(10.dp))
                .padding(horizontal = 12.dp, vertical = 11.dp),
        ) {
            BasicTextField(
                value = state.createName,
                onValueChange = { actions.setCreateName(it.take(42)) },
                singleLine = true,
                textStyle = TextStyle(color = p.text, fontSize = 13.sp, fontFamily = OpenAvfFonts.Sans),
                cursorBrush = SolidColor(p.text),
                modifier = Modifier.fillMaxWidth(),
                decorationBox = { inner ->
                    if (state.createName.isEmpty()) {
                        Text(defaultName, color = p.text3, fontSize = 13.sp)
                    }
                    inner()
                },
            )
        }

        Spacer(Modifier.height(16.dp))
        SectionLabel(s["lbl_iso"])
        Spacer(Modifier.height(6.dp))
        val isoName = if (windows) state.createIso else state.createIso.ifEmpty { "ubuntu-24.04.5-desktop-arm64.iso" }
        Row(
            Modifier
                .fillMaxWidth()
                .background(p.bg, RoundedCornerShape(10.dp))
                .border(1.dp, p.borderStrong, RoundedCornerShape(10.dp))
                .padding(horizontal = 14.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            StatusDot(if (state.createIsoPresent) p.ok else p.warn, size = 7.dp, glow = true)
            Text(
                if (state.createIsoPresent) isoName else s["live_iso_missing"],
                style = OpenAvfType.mono.copy(fontSize = 12.sp),
                color = if (state.createIsoPresent) p.text else p.text2,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
            SecondaryButton(s["live_pick_iso"], { actions.pickCreateIso() }, small = true)
        }

        if (!windows) {
            Spacer(Modifier.height(16.dp))
            SectionLabel(s["lbl_ram"])
            Spacer(Modifier.height(6.dp))
            val ramOptions = listOf(2, 3, 4, 6)
            Segmented(
                options = ramOptions.map { "$it ${s["gb"]}" },
                selected = ramOptions.indexOf(state.createRamGiB).coerceAtLeast(0),
                onSelect = { actions.setCreateRam(ramOptions[it]) },
                modifier = Modifier.fillMaxWidth(),
            )
        }

        Spacer(Modifier.height(18.dp))
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp, Alignment.End)) {
            SecondaryButton(s["btn_cancel"], { actions.back() })
            PrimaryButton(
                text = s["btn_create_install"],
                onClick = { actions.createWorkspace() },
                icon = "plus",
                enabled = !state.running && !state.booting,
            )
        }
    }
}

@Composable
private fun OsChoice(title: String, sub: String, selected: Boolean, modifier: Modifier, onClick: () -> Unit) {
    val p = LocalPalette.current
    val shape = RoundedCornerShape(14.dp)
    Column(
        modifier
            .clip(shape)
            .background(if (selected) p.surface2 else p.bg)
            .border(1.dp, if (selected) p.text else p.border, shape)
            .pressClick(onClick, pressScale = 0.97f)
            .padding(horizontal = 12.dp, vertical = 14.dp),
    ) {
        Text(title, color = p.text, fontWeight = FontWeight.SemiBold, fontSize = 14.sp)
        Text(sub, color = p.text2, style = OpenAvfType.mono.copy(fontSize = 10.sp), modifier = Modifier.padding(top = 3.dp))
    }
}
