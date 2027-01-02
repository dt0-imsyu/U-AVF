package com.example.winavf.compose

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.scaleIn
import androidx.compose.animation.shrinkVertically
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.animation.core.tween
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
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

private val UBUNTU_TABS = listOf(
    Triple("tab_res", "cpu", 0),
    Triple("tab_disp", "display", 1),
    Triple("tab_input", "mouse", 2),
    Triple("tab_audio", "sound", 3),
    Triple("tab_storage", "disk", 4),
)

private val WINDOWS_TABS = listOf(
    Triple("wtab_sys", "cpu", 0),
    Triple("wtab_gfx", "gpu", 1),
    Triple("wtab_dev", "mouse", 2),
)

@Composable
fun WorkspaceSettingsView(
    state: AppUiState,
    actions: OpenAvfActions,
    phone: Boolean,
) {
    val p = LocalPalette.current
    val s = strings()
    val ws = state.workspaces.firstOrNull { it.os == state.selectedOs } ?: state.workspaces.firstOrNull()
    if (ws == null) {
        Column(
            Modifier.fillMaxSize().padding(horizontal = if (phone) 14.dp else 28.dp, vertical = if (phone) 12.dp else 22.dp)
        ) {
            BackButton(s["btn_back"], { actions.back() })
            Spacer(Modifier.height(18.dp))
            Text(s["home_empty_body"], color = p.text2, fontSize = 14.sp)
        }
        return
    }
    val windows = ws.os == OsKind.WINDOWS
    val chip = if (windows) "Windows · ARM64" else "Ubuntu · 24.04 LTS"

    Column(
        Modifier
            .fillMaxSize()
            .padding(horizontal = if (phone) 14.dp else 28.dp, vertical = if (phone) 12.dp else 22.dp)
    ) {
        Row(
            Modifier.fillMaxWidth().padding(bottom = 16.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                BackButton(s["btn_back"], { actions.back() })
                DotOrTitle(ws.title)
            }
            PillChip(text = chip)
        }

        if (windows) {
            if (phone) {
                Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(14.dp)) {
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.fillMaxWidth()) {
                        WINDOWS_TABS.forEach { (key, icon, index) ->
                            val active = state.winWsTab == index
                            var tabTick by remember { mutableIntStateOf(0) }
                            Column(
                                Modifier
                                    .weight(1f)
                                    .clip(RoundedCornerShape(14.dp))
                                    .background(if (active) p.pillBg else p.surface)
                                    .border(1.dp, if (active) p.pillBg else p.border, RoundedCornerShape(14.dp))
                                    .pressClick({ tabTick++; actions.setWinWsTab(index) })
                                    .padding(vertical = 10.dp),
                                horizontalAlignment = Alignment.CenterHorizontally,
                                verticalArrangement = Arrangement.spacedBy(4.dp),
                            ) {
                                AnimatedPixelIcon(icon, trigger = tabTick, tint = if (active) p.pillText else p.text2, size = 14.dp)
                                Text(
                                    s[key],
                                    color = if (active) p.pillText else p.text2,
                                    fontSize = 10.sp,
                                    maxLines = 1,
                                    fontWeight = if (active) FontWeight.SemiBold else FontWeight.Medium,
                                )
                            }
                        }
                    }
                    WindowsWorkspacePanel(state, actions)
                }
            } else {
                Row(Modifier.fillMaxSize(), horizontalArrangement = Arrangement.spacedBy(20.dp)) {
                    Column(Modifier.width(240.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                        Box(
                            Modifier
                                .fillMaxWidth()
                                .height(140.dp)
                                .clip(RoundedCornerShape(18.dp))
                                .background(p.surface)
                                .border(1.dp, p.border, RoundedCornerShape(18.dp))
                        ) {
                            LedMatrix(
                                shape = LedShape.WINDOWS,
                                mode = if (state.running) LedMode.RUNNING else LedMode.IDLE,
                                progress = 100f,
                                modifier = Modifier.fillMaxSize(),
                            )
                        }
                        Column(
                            Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(18.dp))
                                .background(p.surface)
                                .border(1.dp, p.border, RoundedCornerShape(18.dp))
                                .padding(8.dp),
                            verticalArrangement = Arrangement.spacedBy(4.dp),
                        ) {
                            WINDOWS_TABS.forEach { (key, icon, index) ->
                                val active = state.winWsTab == index
                                var tabTick by remember { mutableIntStateOf(0) }
                                Row(
                                    Modifier
                                        .fillMaxWidth()
                                        .clip(RoundedCornerShape(14.dp))
                                        .background(if (active) p.pillBg else p.surface)
                                        .pressClick({ tabTick++; actions.setWinWsTab(index) }, pressScale = 0.97f)
                                        .padding(horizontal = 12.dp, vertical = 11.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                                ) {
                                    AnimatedPixelIcon(icon, trigger = tabTick, tint = if (active) p.pillText else p.text2, size = 14.dp)
                                    Text(
                                        s[key],
                                        color = if (active) p.pillText else p.text2,
                                        fontSize = 13.sp,
                                        fontWeight = if (active) FontWeight.SemiBold else FontWeight.Medium,
                                    )
                                }
                            }
                        }
                    }
                    Column(
                        Modifier
                            .weight(1f)
                            .fillMaxHeight()
                            .verticalScroll(rememberScrollState()),
                    ) {
                        AnimatedContent(
                            targetState = state.winWsTab,
                            transitionSpec = {
                                val dir = if (targetState > initialState) 1 else -1
                                (fadeIn(tween(240)) + slideInVertically(tween(300)) { dir * it / 9 } + scaleIn(tween(300), initialScale = 0.985f)) togetherWith
                                    (fadeOut(tween(140)) + slideOutVertically(tween(200)) { -dir * it / 14 })
                            },
                            label = "win-ws-tab",
                        ) { tab ->
                            WindowsWorkspacePanel(state.copy(winWsTab = tab), actions)
                        }
                    }
                }
            }
            return
        }

        if (phone) {
            Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(14.dp)) {
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.fillMaxWidth()) {
                    UBUNTU_TABS.forEach { (key, icon, index) ->
                        val active = state.wsTab == index
                        var tabTick by remember { mutableIntStateOf(0) }
                        Column(
                            Modifier
                                .weight(1f)
                                .clip(RoundedCornerShape(14.dp))
                                .background(if (active) p.pillBg else p.surface)
                                .border(1.dp, if (active) p.pillBg else p.border, RoundedCornerShape(14.dp))
                                .pressClick({ tabTick++; actions.setWsTab(index) })
                                .padding(vertical = 10.dp),
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(4.dp),
                        ) {
                            AnimatedPixelIcon(icon, trigger = tabTick, tint = if (active) p.pillText else p.text2, size = 14.dp)
                            Text(
                                s[key],
                                color = if (active) p.pillText else p.text2,
                                fontSize = 10.sp,
                                maxLines = 1,
                                fontWeight = if (active) FontWeight.SemiBold else FontWeight.Medium,
                            )
                        }
                    }
                }
                WorkspacePanel(state, actions)
            }
        } else {
            Row(Modifier.fillMaxSize(), horizontalArrangement = Arrangement.spacedBy(20.dp)) {
                Column(Modifier.width(240.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Box(
                        Modifier
                            .fillMaxWidth()
                            .height(140.dp)
                            .clip(RoundedCornerShape(18.dp))
                            .background(p.surface)
                            .border(1.dp, p.border, RoundedCornerShape(18.dp))
                    ) {
                        LedMatrix(
                            shape = LedShape.UBUNTU,
                            mode = if (state.running) LedMode.RUNNING else LedMode.IDLE,
                            progress = 100f,
                            modifier = Modifier.fillMaxSize(),
                        )
                    }
                    Column(
                        Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(18.dp))
                            .background(p.surface)
                            .border(1.dp, p.border, RoundedCornerShape(18.dp))
                            .padding(8.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        UBUNTU_TABS.forEach { (key, icon, index) ->
                            val active = state.wsTab == index
                            var tabTick by remember { mutableIntStateOf(0) }
                            Row(
                                Modifier
                                    .fillMaxWidth()
                                    .clip(RoundedCornerShape(14.dp))
                                    .background(if (active) p.pillBg else p.surface)
                                    .pressClick({ tabTick++; actions.setWsTab(index) }, pressScale = 0.97f)
                                    .padding(horizontal = 12.dp, vertical = 11.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(10.dp),
                            ) {
                                AnimatedPixelIcon(icon, trigger = tabTick, tint = if (active) p.pillText else p.text2, size = 14.dp)
                                Text(
                                    s[key],
                                    color = if (active) p.pillText else p.text2,
                                    fontSize = 13.sp,
                                    fontWeight = if (active) FontWeight.SemiBold else FontWeight.Medium,
                                )
                            }
                        }
                    }
                }
                Column(
                    Modifier
                        .weight(1f)
                        .fillMaxHeight()
                        .verticalScroll(rememberScrollState()),
                ) {
                    AnimatedContent(
                        targetState = state.wsTab,
                        transitionSpec = {
                            val dir = if (targetState > initialState) 1 else -1
                            (fadeIn(tween(240)) + slideInVertically(tween(300)) { dir * it / 9 } + scaleIn(tween(300), initialScale = 0.985f)) togetherWith
                                (fadeOut(tween(140)) + slideOutVertically(tween(200)) { -dir * it / 14 })
                        },
                        label = "ws-tab",
                    ) { tab ->
                        WorkspacePanel(state.copy(wsTab = tab), actions)
                    }
                }
            }
        }
    }
}

@Composable
private fun WindowsWorkspacePanel(state: AppUiState, actions: OpenAvfActions) {
    val p = LocalPalette.current
    val s = strings()
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(14.dp)) {
        when (state.winWsTab) {
            0 -> {
                // Tab 0 · Система (RAM + Virtual Disk + ISO)
                if (state.windowsRamOptions.isNotEmpty()) {
                    val ramIdx = state.windowsRamOptions.indexOf(state.windowsMemory).coerceAtLeast(0)
                    Card {
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                            Text(s["lbl_ram"], color = p.text2, fontWeight = FontWeight.SemiBold, fontSize = 13.sp)
                            Text("${state.windowsRamOptions[ramIdx]} ${s["gb"]}", color = p.text, style = OpenAvfType.mono.copy(fontSize = 12.sp))
                        }
                        Spacer(Modifier.height(12.dp))
                        Segmented(
                            options = state.windowsRamOptions.map { "$it ${s["gb"]}" },
                            selected = ramIdx,
                            onSelect = { actions.setRam(state.windowsRamOptions[it]) },
                            modifier = Modifier.fillMaxWidth(),
                        )
                    }
                }
                Card {
                    val hostCpus = Runtime.getRuntime().availableProcessors().coerceAtLeast(1)
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                        Text(s["lbl_cpu"], color = p.text2, fontWeight = FontWeight.SemiBold, fontSize = 13.sp)
                        Text(
                            if (state.winOneCpu) "1 vCPU" else "$hostCpus vCPU",
                            color = p.text,
                            style = OpenAvfType.mono.copy(fontSize = 12.sp),
                        )
                    }
                    Spacer(Modifier.height(12.dp))
                    Segmented(
                        options = listOf("${s["cpu_all"]} ($hostCpus)", "1 vCPU"),
                        selected = if (state.winOneCpu) 1 else 0,
                        onSelect = { actions.setWinOneCpu(it == 1) },
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
                StorageCard(state, actions, s, p)
            }
            1 -> {
                // Tab 1 · Графика (Resolution + Refresh + GPU Accel + Driver Version + Real GPU Bridge Status)
                var showGpuHint by remember { mutableStateOf(false) }
                var gpuInfoTick by remember { mutableIntStateOf(0) }
                if (state.winGpuBridge.title.isNotEmpty()) {
                    GpuBridgeBannerCard(
                        banner = state.winGpuBridge,
                        onShowLog = { actions.showWinDriverLog() },
                    )
                }
                Card {
                    FieldLabel(icon = "display", text = s["res_resolution"])
                    Spacer(Modifier.height(8.dp))
                    val resOpts = state.winResolutionPresets.ifEmpty { listOf("1920×1200 (16:10)") }
                    val resIdx = resOpts.indexOf(state.winResolution).coerceAtLeast(0)
                    Dropdown(
                        options = resOpts,
                        selected = resIdx,
                        onSelect = { actions.setWinResolution(resOpts[it]) },
                        modifier = Modifier.fillMaxWidth(),
                    )
                    if (state.hostSupports120Hz) {
                        Spacer(Modifier.height(14.dp))
                        val hzOptions = listOf(60, 120)
                        Text(s["lbl_refresh"], color = p.text2, fontSize = 13.sp)
                        Spacer(Modifier.height(10.dp))
                        Segmented(
                            options = hzOptions.map { "$it ${s["hz"]}" },
                            selected = if (state.windowsRefreshHz >= 90) 1 else 0,
                            onSelect = { actions.setWindowsRefreshHz(hzOptions[it]) },
                            modifier = Modifier.fillMaxWidth(),
                        )
                    }
                }
                Card {
                    Row(
                        Modifier.fillMaxWidth(),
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
                            checked = state.winGpuAccelEnabled,
                            onChange = { actions.setWinGpuAccel(it) },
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
                            modifier = Modifier.padding(top = 8.dp),
                        )
                    }
                    Spacer(Modifier.height(14.dp))
                    Row(
                        Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        FieldLabel(icon = "pkg", text = s["win_drivers"])
                        val syncText = when {
                            state.winDriverSyncPending -> s["win_drivers_pending"]
                            state.winAppliedDriverVersion.isNotEmpty() -> "${s["win_drivers_synced"]} · v${state.winAppliedDriverVersion}"
                            else -> s["win_drivers_pending"]
                        }
                        PillChip(
                            text = syncText,
                            dotColor = if (state.winDriverSyncPending) p.warn else p.ok,
                        )
                    }
                    Spacer(Modifier.height(8.dp))
                    if (state.winDriverVersions.isNotEmpty()) {
                        val drvLabels = state.winDriverVersions.map { "v$it" }
                        val drvIdx = state.winDriverVersions.indexOf(state.winTargetDriverVersion).coerceAtLeast(0)
                        Dropdown(
                            options = drvLabels,
                            selected = drvIdx,
                            onSelect = { actions.setWinTargetDriverVersion(state.winDriverVersions[it]) },
                            modifier = Modifier.fillMaxWidth(),
                        )
                    } else {
                        Text(s["win_no_drivers"], color = p.text3, fontSize = 12.sp)
                    }
                }
            }
            else -> {
                // Tab 2 · Устройства и ввод (Audio, Network, Mouse Capture, System Hotkeys)
                Card {
                    SettingRow(
                        title = s["snd_audio"],
                        icon = "sound",
                        trailing = { SpringSwitch(state.winAudioEnabled, { actions.setWinDeviceToggle("audio", it) }) },
                    )
                    SettingRow(
                        title = s["snd_network"],
                        icon = "globe",
                        trailing = { SpringSwitch(state.winNetworkEnabled, { actions.setWinDeviceToggle("network", it) }) },
                    )
                    SettingRow(
                        title = s["ctrl_mouse"],
                        icon = "mouse",
                        trailing = { SpringSwitch(state.winMouseCaptureEnabled, { actions.setWinDeviceToggle("mouseCapture", it) }) },
                    )
                    SettingRow(
                        title = s["ctrl_hotkeys"],
                        description = s["win_hotkeys_sub"],
                        icon = "shield",
                        showDivider = false,
                        trailing = { SpringSwitch(state.winCaptureHotkeysEnabled, { actions.setWinDeviceToggle("captureHotkeys", it) }) },
                    )
                }
            }
        }
    }
}

@Composable
private fun WorkspacePanel(state: AppUiState, actions: OpenAvfActions) {
    val p = LocalPalette.current
    val s = strings()
    Column(modifier = Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(14.dp)) {
        when (state.wsTab) {
            0 -> {
                val ramOptions = listOf(2, 3, 4, 6)
                val ramIndex = ramOptions.indexOf(state.ramGiB).coerceAtLeast(0)
                Card {
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                        Text(s["lbl_ram"], color = p.text2, fontWeight = FontWeight.SemiBold, fontSize = 13.sp)
                        Text("${state.ramGiB} ${s["gb"]}", color = p.text, style = OpenAvfType.mono.copy(fontSize = 12.sp))
                    }
                    Spacer(Modifier.height(14.dp))
                    Segmented(
                        options = ramOptions.map { "$it ${s["gb"]}" },
                        selected = ramIndex,
                        onSelect = { actions.setRam(ramOptions[it]) },
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
                Card {
                    Text(s["lbl_cpu"], color = p.text2, fontWeight = FontWeight.SemiBold, fontSize = 13.sp)
                    Spacer(Modifier.height(14.dp))
                    val hostCpus = Runtime.getRuntime().availableProcessors().coerceAtLeast(1)
                    Segmented(
                        options = listOf("${s["cpu_all"]} ($hostCpus)", "1 vCPU"),
                        selected = if (state.oneCpu) 1 else 0,
                        onSelect = { actions.setOneCpu(it == 1) },
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
            }
            1 -> {
                Card {
                    Text(s["lbl_gfx_profile"], color = p.text2, fontWeight = FontWeight.SemiBold, fontSize = 13.sp)
                    Spacer(Modifier.height(14.dp))
                    Segmented(
                        options = state.graphicsLabels,
                        selected = state.graphicsIndex.coerceIn(0, (state.graphicsLabels.size - 1).coerceAtLeast(0)),
                        onSelect = { actions.setGraphics(it) },
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
                Card {
                    SectionLabel(s["res_resolution"])
                    Spacer(Modifier.height(6.dp))
                    Dropdown(
                        options = state.resolutions,
                        selected = state.resolutions.indexOf(state.resolution).coerceAtLeast(0),
                        onSelect = { actions.setResolution(state.resolutions[it]) },
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
            }
            2 -> {
                Card {
                    SettingRow(
                        title = s["cur_clip"],
                        showDivider = false,
                        trailing = { SpringSwitch(state.clipboard, { actions.setSessionToggle("clipboard", it) }) },
                    )
                }
            }
            3 -> {
                Card {
                    SettingRow(
                        title = s["snd_audio"],
                        trailing = { SpringSwitch(state.sound, { actions.setSessionToggle("sound", it) }) },
                    )
                    SettingRow(
                        title = s["snd_network"],
                        showDivider = false,
                        trailing = { SpringSwitch(state.network, { actions.setSessionToggle("network", it) }) },
                    )
                }
            }
            else -> StorageCard(state, actions, s, p)
        }
    }
}

@Composable
private fun StorageCard(state: AppUiState, actions: OpenAvfActions, s: OpenAvfStrings, p: Palette) {
    val ws = state.workspaces.firstOrNull { it.os == state.selectedOs } ?: state.workspaces.firstOrNull()
    val isWindows = ws?.os == OsKind.WINDOWS
    val expandOptions = if (isWindows && state.winDiskLogicalGib > 0) {
        listOf(32, 48, 64, 96, 128).filter { it > state.winDiskLogicalGib }
    } else emptyList()
    Card {
        SettingRow(
            title = s["st_title"],
            icon = "disk",
            trailing = { ValueChip(state.diskCapacity.ifEmpty { "—" }) },
        )
        if (isWindows && state.winDiskActualUsedLabel.isNotEmpty()) {
            SettingRow(
                title = s["win_disk_used"],
                icon = "disk",
                trailing = { ValueChip(state.winDiskActualUsedLabel) },
            )
        }
        SettingRow(
            title = s["st_iso"],
            icon = "folder",
            trailing = {
                ValueChip(
                    if (isWindows) {
                        if (state.hasWindowsIso) state.createIso.ifEmpty { "Windows ISO" } else s["live_iso_missing"]
                    } else if (state.hasUbuntuIso) "ubuntu-24.04.5-desktop-arm64.iso" else s["live_iso_missing"],
                    modifier = Modifier.width(200.dp),
                )
            },
        )
        SettingRow(
            title = s["st_available"],
            icon = "folder",
            showDivider = expandOptions.isNotEmpty(),
            trailing = { ValueChip(state.availableSpace.ifEmpty { "—" }) },
        )
        if (expandOptions.isNotEmpty()) {
            Spacer(Modifier.height(10.dp))
            Row(
                Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(s["win_disk_expand"], color = p.text2, fontSize = 13.sp)
                if (state.winPendingDiskExpand) {
                    PillChip(text = s["win_drivers_pending"], dotColor = p.warn)
                }
            }
            Spacer(Modifier.height(8.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                expandOptions.take(4).forEach { targetGib ->
                    SecondaryButton(
                        text = "$targetGib ${s["gb"]}",
                        onClick = { actions.expandWinDisk(targetGib) },
                        small = true,
                        enabled = !state.running && !state.booting,
                    )
                }
            }
        }
    }
}
