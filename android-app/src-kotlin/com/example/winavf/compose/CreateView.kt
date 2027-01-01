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
import androidx.compose.foundation.text.BasicTextField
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
    val stageShape = RoundedCornerShape(if (phone) 22.dp else 24.dp)

    Column(
        Modifier
            .fillMaxSize()
            .padding(horizontal = if (phone) 14.dp else 28.dp, vertical = if (phone) 12.dp else 22.dp)
    ) {
        Row(
            Modifier.fillMaxWidth().padding(bottom = if (phone) 12.dp else 16.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            BackButton(s["btn_back"], { actions.back() })
            DotHeading(text = if (windows) s["dot_new_win"] else s["dot_new_ubu"], step = 3.2.dp, radius = 1.2.dp)
        }

        // Exact same bright LED matrix stage as HomeView, with smooth OS transition + ambient dot waves
        Box(
            Modifier
                .weight(1f)
                .fillMaxWidth()
                .clip(stageShape)
                .background(p.surface)
                .border(1.dp, p.border, stageShape)
        ) {
            LedMatrix(
                shape = if (windows) LedShape.WINDOWS else LedShape.UBUNTU,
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
                CreateForm(
                    state = state,
                    actions = actions,
                    modifier = Modifier.fillMaxWidth().widthIn(max = 560.dp),
                )
            }
        }
    }
}

@Composable
private fun CreateForm(state: AppUiState, actions: OpenAvfActions, modifier: Modifier = Modifier) {
    val p = LocalPalette.current
    val s = strings()
    val windows = state.createOs == OsKind.WINDOWS
    val defaultName = if (windows) s["create_name_win"] else s["create_name_ubu"]
    val shape = RoundedCornerShape(22.dp)
    var ramTick by remember { mutableIntStateOf(0) }
    var isoTick by remember { mutableIntStateOf(0) }
    var isoInfoTick by remember { mutableIntStateOf(0) }
    var showIsoHint by remember { mutableStateOf(false) }

    Column(
        modifier
            .clip(shape)
            .background(if (p.isLight) p.surface.copy(alpha = 0.84f) else p.bg.copy(alpha = 0.72f))
            .border(1.dp, p.borderStrong, shape)
            .padding(horizontal = 22.dp, vertical = 20.dp),
    ) {
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp), modifier = Modifier.fillMaxWidth()) {
            OsChoice(
                icon = "windows",
                title = "Windows 11",
                selected = windows,
                modifier = Modifier.weight(1f),
                onClick = { actions.setCreateOs(OsKind.WINDOWS) },
            )
            OsChoice(
                icon = "ubuntu",
                title = "Ubuntu 24.04",
                selected = !windows,
                modifier = Modifier.weight(1f),
                onClick = { actions.setCreateOs(OsKind.UBUNTU) },
            )
        }

        Spacer(Modifier.height(18.dp))
        FieldLabel(icon = "edit", text = s["lbl_ws_name"])
        Spacer(Modifier.height(7.dp))
        Box(
            Modifier
                .fillMaxWidth()
                .background(p.surface.copy(alpha = 0.78f), RoundedCornerShape(12.dp))
                .border(1.dp, p.borderStrong, RoundedCornerShape(12.dp))
                .padding(horizontal = 14.dp, vertical = 12.dp),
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
        FieldLabel(icon = "iso", text = s["lbl_iso"], trigger = isoTick)
        Spacer(Modifier.height(7.dp))
        val isoName = if (windows) state.createIso else state.createIso.ifEmpty { "ubuntu-24.04.5-desktop-arm64.iso" }
        val isoLoading = if (windows) state.windowsIsoLoading else state.ubuntuIsoLoading
        val isoProgress = if (windows) -1f else state.ubuntuIsoProgress
        IsoFieldBox(
            isoPresent = state.createIsoPresent,
            isoLabel = if (state.createIsoPresent) isoName else s["live_iso_missing"],
            loading = isoLoading,
            progress = isoProgress,
            showHint = showIsoHint,
            hintTrigger = isoInfoTick,
            onToggleHint = { isoInfoTick++; showIsoHint = !showIsoHint },
            onPick = { isoTick++; actions.pickCreateIso() },
        )

        IsoHintCard(
            visible = showIsoHint,
            windows = windows,
            onOpenUrl = { actions.openUrl(it) },
        )

        if (!windows) {
            Spacer(Modifier.height(16.dp))
            FieldLabel(icon = "ram", text = s["lbl_ram"], trigger = ramTick)
            Spacer(Modifier.height(7.dp))
            val ramOptions = listOf(2, 3, 4, 6)
            Segmented(
                options = ramOptions.map { "$it ${s["gb"]}" },
                selected = ramOptions.indexOf(state.createRamGiB).coerceAtLeast(0),
                onSelect = { ramTick++; actions.setCreateRam(ramOptions[it]) },
                modifier = Modifier.fillMaxWidth(),
            )
        }

        Spacer(Modifier.height(22.dp))
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp, Alignment.End)) {
            SecondaryButton(s["btn_cancel"], { actions.back() })
            PrimaryButton(
                text = s["btn_create_install"],
                onClick = { actions.createWorkspace() },
                icon = "plus",
                enabled = !state.running && !state.booting && !isoLoading,
            )
        }
    }
}

@Composable
internal fun IsoFieldBox(
    isoPresent: Boolean,
    isoLabel: String,
    loading: Boolean,
    progress: Float,
    showHint: Boolean,
    hintTrigger: Int,
    onToggleHint: () -> Unit,
    onPick: () -> Unit,
) {
    val p = LocalPalette.current
    val s = strings()
    Column(
        Modifier
            .fillMaxWidth()
            .background(p.surface.copy(alpha = 0.78f), RoundedCornerShape(12.dp))
            .border(1.dp, if (loading) p.text2.copy(alpha = 0.65f) else p.borderStrong, RoundedCornerShape(12.dp))
            .padding(horizontal = 14.dp, vertical = 11.dp),
    ) {
        Row(
            Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            StatusDot(
                color = when {
                    loading -> p.warn
                    isoPresent -> p.ok
                    else -> p.warn
                },
                size = 7.dp,
                glow = true,
            )
            Text(
                if (loading) s["iso_loading"] else isoLabel,
                style = OpenAvfType.mono.copy(fontSize = 12.sp),
                color = if (isoPresent || loading) p.text else p.text2,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
            IsoHintButton(
                active = showHint,
                trigger = hintTrigger,
                onClick = onToggleHint,
            )
            SecondaryButton(s["live_pick_iso"], onPick, small = true, enabled = !loading)
        }
        AnimatedVisibility(
            visible = loading,
            enter = fadeIn(tween(180)) + expandVertically(tween(200)),
            exit = fadeOut(tween(140)) + shrinkVertically(tween(160)),
        ) {
            Column(Modifier.fillMaxWidth()) {
                Spacer(Modifier.height(10.dp))
                AnimatedPixelProgressBar(progress = progress, modifier = Modifier.fillMaxWidth())
            }
        }
    }
}

@Composable
internal fun IsoHintButton(active: Boolean, trigger: Int, onClick: () -> Unit) {
    val p = LocalPalette.current
    Box(
        Modifier
            .size(30.dp)
            .clip(RoundedCornerShape(50))
            .background(if (active) p.surface2 else p.bg.copy(alpha = 0.7f))
            .border(1.dp, if (active) p.text2 else p.borderStrong, RoundedCornerShape(50))
            .pressClick(onClick, pressScale = 0.92f),
        contentAlignment = Alignment.Center,
    ) {
        AnimatedPixelIcon("info", trigger = trigger, tint = if (active) p.text else p.text2, size = 14.dp)
    }
}

@Composable
internal fun IsoHintCard(visible: Boolean, windows: Boolean, onOpenUrl: (String) -> Unit) {
    val p = LocalPalette.current
    val s = strings()
    AnimatedVisibility(
        visible = visible,
        enter = fadeIn(tween(160)) + expandVertically(tween(180)),
        exit = fadeOut(tween(130)) + shrinkVertically(tween(150)),
    ) {
        Column(
            Modifier
                .fillMaxWidth()
                .padding(top = 8.dp)
                .clip(RoundedCornerShape(12.dp))
                .background(p.surface.copy(alpha = 0.92f))
                .border(1.dp, p.borderStrong, RoundedCornerShape(12.dp))
                .padding(horizontal = 14.dp, vertical = 11.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Text(
                text = if (windows) s["iso_hint_win"] else s["iso_hint_ubu"],
                color = p.text2,
                fontSize = 12.sp,
                lineHeight = 17.sp,
            )
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                if (windows) {
                    PillChip(
                        text = s["iso_link_ms"],
                        icon = "link",
                        onClick = { onOpenUrl("https://www.microsoft.com/software-download/windows11arm64") },
                    )
                    PillChip(
                        text = s["iso_link_uup"],
                        icon = "link",
                        onClick = { onOpenUrl("https://uupdump.net/") },
                    )
                } else {
                    PillChip(
                        text = s["iso_link_ubu"],
                        icon = "link",
                        onClick = { onOpenUrl("https://cdimage.ubuntu.com/noble/daily-live/current/") },
                    )
                }
            }
        }
    }
}

@Composable
internal fun FieldLabel(icon: String, text: String, trigger: Int = 0, modifier: Modifier = Modifier) {
    val p = LocalPalette.current
    Row(
        modifier = modifier,
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(7.dp),
    ) {
        AnimatedPixelIcon(icon, trigger = trigger, tint = p.text3, size = 12.dp)
        SectionLabel(text)
    }
}

@Composable
private fun OsChoice(icon: String, title: String, selected: Boolean, modifier: Modifier, onClick: () -> Unit) {
    val p = LocalPalette.current
    val shape = RoundedCornerShape(14.dp)
    var tick by remember { mutableIntStateOf(0) }
    Row(
        modifier
            .clip(shape)
            .background(if (selected) p.surface2.copy(alpha = 0.92f) else p.surface.copy(alpha = 0.65f))
            .border(1.dp, if (selected) p.text else p.border, shape)
            .pressClick({ tick++; onClick() }, pressScale = 0.97f)
            .padding(horizontal = 14.dp, vertical = 15.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(11.dp, Alignment.CenterHorizontally),
    ) {
        AnimatedPixelIcon(
            name = icon,
            trigger = tick,
            tint = if (selected) p.text else p.text2,
            size = 20.dp,
        )
        Text(
            title,
            color = if (selected) p.text else p.text2,
            fontWeight = FontWeight.SemiBold,
            fontSize = 14.sp,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}
