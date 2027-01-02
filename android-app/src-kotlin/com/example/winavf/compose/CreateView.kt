package com.example.winavf.compose

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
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
            BackButton(s["btn_back"], {
                if (windows && state.createWinStep > 0) actions.setCreateWinStep(state.createWinStep - 1)
                else actions.back()
            })
            DotHeading(text = if (windows) s["dot_new_win"] else s["dot_new_ubu"], step = 3.2.dp, radius = 1.2.dp)
            if (windows) {
                Spacer(Modifier.weight(1f))
                PillChip(text = "${state.createWinStep + 1} / 4")
            }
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
                    modifier = Modifier.fillMaxWidth().widthIn(max = 580.dp),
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
    var gpuInfoTick by remember { mutableIntStateOf(0) }
    var showGpuHint by remember { mutableStateOf(false) }
    var diskTick by remember { mutableIntStateOf(0) }
    var hzTick by remember { mutableIntStateOf(0) }

    val isoLoading = if (windows) state.windowsIsoLoading else state.ubuntuIsoLoading
    val isoProgress = if (windows) -1f else state.ubuntuIsoProgress
    val step = state.createWinStep.coerceIn(0, 3)

    Column(
        modifier
            .clip(shape)
            .background(if (p.isLight) p.surface.copy(alpha = 0.88f) else p.bg.copy(alpha = 0.78f))
            .border(1.dp, p.borderStrong, shape)
            .padding(horizontal = 22.dp, vertical = 20.dp),
    ) {
        if (windows) {
            WizardStepper(
                current = step,
                labels = listOf(s["wiz_step_sys"], s["wiz_step_res"], s["wiz_step_gfx"], s["wiz_step_dev"]),
                onSelect = { actions.setCreateWinStep(it) },
            )
            Spacer(Modifier.height(18.dp))

            AnimatedContent(
                targetState = step,
                transitionSpec = {
                    val dir = if (targetState > initialState) 1 else -1
                    (fadeIn(tween(220)) + slideInHorizontally(tween(260)) { dir * it / 8 }) togetherWith
                        (fadeOut(tween(150)) + slideOutHorizontally(tween(180)) { -dir * it / 10 })
                },
                label = "win-wizard-step",
            ) { curStep ->
                Column(Modifier.fillMaxWidth()) {
                    when (curStep) {
                        0 -> {
                            // Step 1 · Система
                            Row(horizontalArrangement = Arrangement.spacedBy(10.dp), modifier = Modifier.fillMaxWidth()) {
                                OsChoice("windows", "Windows 11", true, Modifier.weight(1f)) {
                                    actions.setCreateOs(OsKind.WINDOWS)
                                }
                                OsChoice("ubuntu", "Ubuntu 24.04", false, Modifier.weight(1f)) {
                                    actions.setCreateOs(OsKind.UBUNTU)
                                }
                            }
                            Spacer(Modifier.height(16.dp))
                            FieldLabel(icon = "edit", text = s["lbl_ws_name"])
                            Spacer(Modifier.height(6.dp))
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
                                        if (state.createName.isEmpty()) Text(defaultName, color = p.text3, fontSize = 13.sp)
                                        inner()
                                    },
                                )
                            }
                            Spacer(Modifier.height(14.dp))
                            FieldLabel(icon = "iso", text = s["lbl_iso"], trigger = isoTick)
                            Spacer(Modifier.height(6.dp))
                            IsoFieldBox(
                                isoPresent = state.createIsoPresent,
                                isoLabel = if (state.createIsoPresent) state.createIso else s["live_iso_missing"],
                                loading = isoLoading,
                                progress = isoProgress,
                                showHint = showIsoHint,
                                hintTrigger = isoInfoTick,
                                onToggleHint = { isoInfoTick++; showIsoHint = !showIsoHint },
                                onPick = { isoTick++; actions.pickCreateIso() },
                            )
                            IsoHintCard(
                                visible = showIsoHint,
                                windows = true,
                                onOpenUrl = { actions.openUrl(it) },
                            )
                            if (state.winIsoEsd) {
                                Spacer(Modifier.height(8.dp))
                                Text(s["win_esd_unsupported"], color = p.warn, fontSize = 12.sp)
                            }
                            if (state.winIsoEditions.isNotEmpty()) {
                                Spacer(Modifier.height(14.dp))
                                Row(horizontalArrangement = Arrangement.spacedBy(10.dp), modifier = Modifier.fillMaxWidth()) {
                                    Column(Modifier.weight(1.45f)) {
                                        FieldLabel(icon = "windows", text = s["win_edition"])
                                        Spacer(Modifier.height(6.dp))
                                        val edLabels = state.winIsoEditions.map { it.label }
                                        val edIdx = state.winIsoEditions.indexOfFirst { it.index == state.createWinEditionIndex }.coerceAtLeast(0)
                                        Dropdown(
                                            options = edLabels,
                                            selected = edIdx,
                                            onSelect = { actions.setCreateWinEdition(state.winIsoEditions[it].index) },
                                            modifier = Modifier.fillMaxWidth(),
                                        )
                                    }
                                    Column(Modifier.weight(1f)) {
                                        FieldLabel(icon = "lang", text = s["win_lang"])
                                        Spacer(Modifier.height(6.dp))
                                        val langOpts = state.createWinLanguages.ifEmpty { listOf("en-US") }
                                        val langIdx = langOpts.indexOf(state.createWinLanguage).coerceAtLeast(0)
                                        Dropdown(
                                            options = langOpts,
                                            selected = langIdx,
                                            onSelect = { actions.setCreateWinLanguage(langOpts[it]) },
                                            modifier = Modifier.fillMaxWidth(),
                                        )
                                    }
                                }
                            }
                        }

                        1 -> {
                            // Step 2 · Ресурсы
                            Row(
                                Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                FieldLabel(icon = "disk", text = s["win_disk_size"], trigger = diskTick)
                                if (state.freeStorageGib > 0.0) {
                                    PillChip(
                                        text = "${s["st_available"]}: ${String.format(java.util.Locale.US, "%.1f", state.freeStorageGib)} ${s["gb"]}",
                                    )
                                }
                            }
                            Spacer(Modifier.height(8.dp))
                            val diskOpts = state.winDiskSizeOptions.ifEmpty { listOf(28, 32, 48, 64, 128) }
                            Segmented(
                                options = diskOpts.map { "$it ${s["gb"]}" },
                                selected = diskOpts.indexOf(state.createWinDiskGib).coerceAtLeast(0),
                                onSelect = { diskTick++; actions.setCreateWinDiskGib(diskOpts[it]) },
                                modifier = Modifier.fillMaxWidth(),
                            )

                            Spacer(Modifier.height(18.dp))
                            Row(
                                Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                FieldLabel(icon = "ram", text = s["lbl_ram"], trigger = ramTick)
                                Text(
                                    "${state.createWinRamGib} ${s["gb"]}",
                                    color = p.text,
                                    style = OpenAvfType.mono.copy(fontSize = 12.sp),
                                )
                            }
                            Spacer(Modifier.height(8.dp))
                            val winRams = state.winRamPresets.ifEmpty { listOf(4, 6, 8) }
                            Segmented(
                                options = winRams.map { "$it ${s["gb"]}" },
                                selected = winRams.indexOf(state.createWinRamGib).coerceAtLeast(0),
                                onSelect = { ramTick++; actions.setCreateWinRamGib(winRams[it]) },
                                modifier = Modifier.fillMaxWidth(),
                            )

                            Spacer(Modifier.height(18.dp))
                            val hostCpus = Runtime.getRuntime().availableProcessors().coerceAtLeast(1)
                            Row(
                                Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                FieldLabel(icon = "cpu", text = s["lbl_cpu"])
                                Text(
                                    if (state.createWinOneCpu) "1 vCPU" else "$hostCpus vCPU",
                                    color = p.text,
                                    style = OpenAvfType.mono.copy(fontSize = 12.sp),
                                )
                            }
                            Spacer(Modifier.height(8.dp))
                            Segmented(
                                options = listOf("${s["cpu_all"]} ($hostCpus)", "1 vCPU"),
                                selected = if (state.createWinOneCpu) 1 else 0,
                                onSelect = { actions.setCreateWinOneCpu(it == 1) },
                                modifier = Modifier.fillMaxWidth(),
                            )
                        }

                        2 -> {
                            // Step 3 · Графика
                            FieldLabel(icon = "display", text = s["res_resolution"])
                            Spacer(Modifier.height(6.dp))
                            val resOpts = state.winResolutionPresets.ifEmpty { listOf("1920×1200 (16:10)") }
                            val resIdx = resOpts.indexOf(state.createWinResolution).coerceAtLeast(0)
                            Dropdown(
                                options = resOpts,
                                selected = resIdx,
                                onSelect = { actions.setCreateWinResolution(resOpts[it]) },
                                modifier = Modifier.fillMaxWidth(),
                            )

                            if (state.hostSupports120Hz) {
                                Spacer(Modifier.height(14.dp))
                                FieldLabel(icon = "display", text = s["lbl_refresh"], trigger = hzTick)
                                Spacer(Modifier.height(6.dp))
                                val hzOpts = listOf(60, 120)
                                Segmented(
                                    options = hzOpts.map { "$it ${s["hz"]}" },
                                    selected = if (state.createWinRefreshHz >= 90) 1 else 0,
                                    onSelect = { hzTick++; actions.setCreateWinRefreshHz(hzOpts[it]) },
                                    modifier = Modifier.fillMaxWidth(),
                                )
                            }

                            Spacer(Modifier.height(14.dp))
                            Row(
                                Modifier
                                    .fillMaxWidth()
                                    .background(p.surface.copy(alpha = 0.72f), RoundedCornerShape(12.dp))
                                    .border(1.dp, p.borderStrong, RoundedCornerShape(12.dp))
                                    .padding(horizontal = 14.dp, vertical = 10.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                AnimatedPixelIcon("gpu", trigger = gpuInfoTick, tint = p.text2, size = 14.dp)
                                Text(s["win_gpu_accel"], color = p.text, fontSize = 13.sp, modifier = Modifier.weight(1f))
                                IsoHintButton(
                                    active = showGpuHint,
                                    trigger = gpuInfoTick,
                                    onClick = { gpuInfoTick++; showGpuHint = !showGpuHint },
                                )
                                SpringSwitch(
                                    checked = state.createWinGpuAccel,
                                    onChange = { actions.setCreateWinGpuAccel(it) },
                                )
                            }
                            AnimatedVisibility(
                                visible = showGpuHint,
                                enter = fadeIn(tween(160)) + expandVertically(tween(180)),
                                exit = fadeOut(tween(130)) + shrinkVertically(tween(150)),
                            ) {
                                Text(
                                    s["win_gpu_hint"],
                                    color = p.text2,
                                    fontSize = 11.5.sp,
                                    lineHeight = 16.sp,
                                    modifier = Modifier.padding(top = 8.dp, start = 4.dp, end = 4.dp),
                                )
                            }

                            Spacer(Modifier.height(14.dp))
                            FieldLabel(icon = "pkg", text = s["win_drivers"])
                            Spacer(Modifier.height(6.dp))
                            if (state.winDriverVersions.isNotEmpty()) {
                                val drvLabels = state.winDriverVersions.map { "v$it" }
                                val drvIdx = state.winDriverVersions.indexOf(state.createWinDriverVersion).coerceAtLeast(0)
                                Dropdown(
                                    options = drvLabels,
                                    selected = drvIdx,
                                    onSelect = { actions.setCreateWinDriverVersion(state.winDriverVersions[it]) },
                                    modifier = Modifier.fillMaxWidth(),
                                )
                            } else {
                                Box(
                                    Modifier
                                        .fillMaxWidth()
                                        .background(p.surface.copy(alpha = 0.78f), RoundedCornerShape(12.dp))
                                        .border(1.dp, p.borderStrong, RoundedCornerShape(12.dp))
                                        .padding(horizontal = 12.dp, vertical = 11.dp),
                                ) {
                                    Text(s["win_no_drivers"], color = p.text3, fontSize = 12.sp)
                                }
                            }
                            if (state.createWinGpuAccel && (state.winGpuBridge.severity == "warn" || state.winGpuBridge.severity == "error")) {
                                Spacer(Modifier.height(10.dp))
                                GpuBridgeBannerCard(
                                    banner = state.winGpuBridge,
                                    onShowLog = { actions.showWinDriverLog() },
                                    compact = true,
                                )
                            }
                        }

                        else -> {
                            // Step 4 · Устройства + compact summary
                            Column(
                                Modifier
                                    .fillMaxWidth()
                                    .clip(RoundedCornerShape(14.dp))
                                    .background(p.surface.copy(alpha = 0.72f))
                                    .border(1.dp, p.borderStrong, RoundedCornerShape(14.dp))
                                    .padding(horizontal = 14.dp, vertical = 4.dp),
                            ) {
                                SettingRow(
                                    title = s["snd_audio"],
                                    icon = "sound",
                                    trailing = {
                                        SpringSwitch(state.createWinAudio, { actions.setCreateWinDeviceToggle("audio", it) })
                                    },
                                )
                                SettingRow(
                                    title = s["snd_network"],
                                    icon = "globe",
                                    trailing = {
                                        SpringSwitch(state.createWinNetwork, { actions.setCreateWinDeviceToggle("network", it) })
                                    },
                                )
                                SettingRow(
                                    title = s["ctrl_mouse"],
                                    icon = "mouse",
                                    trailing = {
                                        SpringSwitch(state.createWinMouseCapture, { actions.setCreateWinDeviceToggle("mouseCapture", it) })
                                    },
                                )
                                SettingRow(
                                    title = s["ctrl_hotkeys"],
                                    description = s["win_hotkeys_sub"],
                                    icon = "shield",
                                    showDivider = false,
                                    trailing = {
                                        SpringSwitch(state.createWinCaptureHotkeys, { actions.setCreateWinDeviceToggle("captureHotkeys", it) })
                                    },
                                )
                            }

                            Spacer(Modifier.height(14.dp))
                            val edName = state.winIsoEditions.firstOrNull { it.index == state.createWinEditionIndex }?.label ?: "Windows 11"
                            val hostCpus = Runtime.getRuntime().availableProcessors().coerceAtLeast(1)
                            val cpuSummary = if (state.createWinOneCpu) "1 vCPU" else "$hostCpus vCPU"
                            Column(
                                Modifier
                                    .fillMaxWidth()
                                    .clip(RoundedCornerShape(14.dp))
                                    .background(p.surface2.copy(alpha = 0.72f))
                                    .border(1.dp, p.border, RoundedCornerShape(14.dp))
                                    .padding(horizontal = 14.dp, vertical = 11.dp),
                                verticalArrangement = Arrangement.spacedBy(5.dp),
                            ) {
                                SectionLabel(s["wiz_summary"])
                                Text(
                                    "$edName (${state.createWinLanguage}) · ${state.createWinDiskGib} ${s["gb"]} · ${state.createWinRamGib} ${s["gb"]} RAM · $cpuSummary",
                                    color = p.text,
                                    style = OpenAvfType.mono.copy(fontSize = 11.5.sp),
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                                Text(
                                    "${state.createWinResolution} · ${state.createWinRefreshHz} ${s["hz"]} · GPU ${if (state.createWinGpuAccel) "ON" else "OFF"}" +
                                        if (state.createWinDriverVersion.isNotEmpty()) " · v${state.createWinDriverVersion}" else "",
                                    color = p.text2,
                                    style = OpenAvfType.mono.copy(fontSize = 11.sp),
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                        }
                    }
                }
            }

            Spacer(Modifier.height(20.dp))
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                SecondaryButton(
                    text = if (step == 0) s["btn_cancel"] else s["btn_back"],
                    onClick = {
                        if (step == 0) actions.back() else actions.setCreateWinStep(step - 1)
                    },
                )
                if (step < 3) {
                    PrimaryButton(
                        text = s["btn_next"],
                        onClick = { actions.setCreateWinStep(step + 1) },
                        enabled = !(step == 0 && (isoLoading || state.winIsoEsd)),
                    )
                } else {
                    PrimaryButton(
                        text = s["btn_create_install"],
                        onClick = { actions.createWorkspace() },
                        icon = "plus",
                        enabled = !state.running && !state.booting && !isoLoading && !state.winIsoEsd,
                    )
                }
            }
        } else {
            // Ubuntu single-step creation form
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp), modifier = Modifier.fillMaxWidth()) {
                OsChoice("windows", "Windows 11", false, Modifier.weight(1f)) {
                    actions.setCreateOs(OsKind.WINDOWS)
                }
                OsChoice("ubuntu", "Ubuntu 24.04", true, Modifier.weight(1f)) {
                    actions.setCreateOs(OsKind.UBUNTU)
                }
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
                        if (state.createName.isEmpty()) Text(defaultName, color = p.text3, fontSize = 13.sp)
                        inner()
                    },
                )
            }
            Spacer(Modifier.height(16.dp))
            FieldLabel(icon = "iso", text = s["lbl_iso"], trigger = isoTick)
            Spacer(Modifier.height(7.dp))
            val isoName = state.createIso.ifEmpty { "ubuntu-24.04.5-desktop-arm64.iso" }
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
                windows = false,
                onOpenUrl = { actions.openUrl(it) },
            )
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
}

@Composable
private fun WizardStepper(
    current: Int,
    labels: List<String>,
    onSelect: (Int) -> Unit,
) {
    val p = LocalPalette.current
    Row(
        Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        labels.forEachIndexed { idx, label ->
            val active = idx == current
            val done = idx < current
            Column(
                Modifier
                    .weight(1f)
                    .clip(RoundedCornerShape(10.dp))
                    .pressClick({ onSelect(idx) }, pressScale = 0.97f)
                    .padding(vertical = 4.dp),
                verticalArrangement = Arrangement.spacedBy(5.dp),
            ) {
                PixelProgress(
                    fraction = if (done || active) 1f else 0f,
                    active = if (active) p.accent else p.text2,
                    track = p.borderStrong,
                )
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    Text(
                        "${idx + 1}.",
                        color = if (active) p.accent else if (done) p.text2 else p.text3,
                        style = OpenAvfType.monoSmall,
                        fontSize = 9.5.sp,
                    )
                    Text(
                        label.uppercase(),
                        color = if (active) p.text else if (done) p.text2 else p.text3,
                        style = OpenAvfType.monoSmall,
                        fontSize = 9.5.sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        }
    }
}

@Composable
internal fun GpuBridgeBannerCard(
    banner: WinGpuBridgeBanner,
    onShowLog: () -> Unit,
    compact: Boolean = false,
) {
    val p = LocalPalette.current
    val s = strings()
    val (bg, border, dotColor) = when (banner.severity) {
        "error" -> Triple(p.accentSoft, p.accent.copy(alpha = 0.55f), p.accent)
        "warn" -> Triple(p.warnSoft, p.warn.copy(alpha = 0.55f), p.warn)
        "ok" -> Triple(p.okSoft, p.ok.copy(alpha = 0.45f), p.ok)
        else -> Triple(p.surface2, p.borderStrong, p.text3)
    }
    Row(
        Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(14.dp))
            .background(bg)
            .border(1.dp, border, RoundedCornerShape(14.dp))
            .padding(horizontal = 13.dp, vertical = if (compact) 9.dp else 11.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        StatusDot(dotColor, size = 7.dp, glow = banner.severity != "none")
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(
                text = banner.title,
                color = p.text,
                fontWeight = FontWeight.SemiBold,
                fontSize = if (compact) 11.5.sp else 12.5.sp,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
            if (banner.detail.isNotEmpty()) {
                Text(
                    text = banner.detail,
                    color = p.text2,
                    fontSize = 11.sp,
                    lineHeight = 15.sp,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
        SecondaryButton(
            text = s["gpu_bridge_log_btn"],
            onClick = onShowLog,
            small = true,
        )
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
            .padding(horizontal = 14.dp, vertical = 14.dp),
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
