package com.example.winavf.compose

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.wrapContentHeight
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/**
 * Fullscreen session overlay. The Compose layer stays transparent in the middle
 * so the real FrameSurfaceView underneath keeps rendering the guest and
 * receiving pointer/keyboard input; only the HUD and the control drawer take
 * touches.
 */
@Composable
fun SessionView(
    state: AppUiState,
    actions: OpenAvfActions,
    phone: Boolean,
) {
    val p = LocalPalette.current
    val s = strings()
    val open = state.drawerOpen
    val fabBg = Color(0xE60E0E12)
    val fabBorder = Color(0x33FFFFFF)
    var gpuBannerDismissed by remember(state.winGpuBridge.title) { mutableStateOf(false) }

    Box(Modifier.fillMaxSize()) {
        if (!state.desktopVisible) {
            Box(Modifier.fillMaxSize().background(Color(0xFF050507))) {
                LedMatrix(
                    shape = if (state.selectedOs == OsKind.WINDOWS) LedShape.WINDOWS else LedShape.UBUNTU,
                    mode = LedMode.RUNNING,
                    progress = 100f,
                    modifier = Modifier.fillMaxSize(),
                )
            }
        }

        // FPS badge (top-left)
        if (state.showFps && state.fpsLabel.isNotEmpty()) {
            Row(
                Modifier
                    .align(Alignment.TopStart)
                    .padding(16.dp)
                    .clip(RoundedCornerShape(50))
                    .background(Color(0xC7000000))
                    .border(1.dp, Color(0x29FFFFFF), RoundedCornerShape(50))
                    .padding(horizontal = 12.dp, vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(7.dp),
            ) {
                StatusDot(p.ok, size = 7.dp, glow = true)
                Text(state.fpsLabel, color = Color.White, style = OpenAvfType.mono.copy(fontSize = 12.sp))
            }
        }

        // Explicit GPU bridge warning/error banner in the VM window (never silent when GPU accel is ON!)
        val showFloatingBanner = state.selectedOs == OsKind.WINDOWS
            && !open
            && !gpuBannerDismissed
            && (state.winGpuBridge.severity == "warn" || state.winGpuBridge.severity == "error")
            && state.winGpuBridge.title.isNotEmpty()
        if (showFloatingBanner) {
            val dotColor = if (state.winGpuBridge.severity == "error") p.accent else p.warn
            Row(
                Modifier
                    .align(Alignment.TopCenter)
                    .padding(top = 16.dp, start = 110.dp, end = 180.dp)
                    .clip(RoundedCornerShape(14.dp))
                    .background(Color(0xE60E0E12))
                    .border(1.dp, dotColor.copy(alpha = 0.65f), RoundedCornerShape(14.dp))
                    .padding(horizontal = 12.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(9.dp),
            ) {
                StatusDot(dotColor, size = 7.dp, glow = true)
                Text(
                    text = state.winGpuBridge.title,
                    color = Color.White,
                    fontSize = 11.5.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f, fill = false),
                )
                SecondaryButton(
                    text = s["gpu_bridge_log_btn"],
                    onClick = { actions.showWinDriverLog() },
                    small = true,
                )
                Box(
                    Modifier
                        .clip(RoundedCornerShape(50))
                        .pressClick({ gpuBannerDismissed = true })
                        .padding(horizontal = 6.dp, vertical = 2.dp),
                ) {
                    Text("×", color = Color(0xAAFFFFFF), fontSize = 14.sp, fontWeight = FontWeight.Bold)
                }
            }
        }

        // Control FAB (top-right)
        Row(
            Modifier
                .align(Alignment.TopEnd)
                .padding(16.dp)
                .clip(RoundedCornerShape(50))
                .background(if (open) Color.White else fabBg)
                .border(1.dp, fabBorder, RoundedCornerShape(50))
                .pressClick({ actions.setDrawerOpen(!open) }, pressScale = 0.95f)
                .padding(horizontal = 14.dp, vertical = 9.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            PixelIcon("more", tint = if (open) Color.Black else Color.White, size = 14.dp, modifier = Modifier.rotate(if (open) 90f else 0f))
            Text(
                s["ctrl_title"],
                color = if (open) Color.Black else Color.White,
                fontWeight = FontWeight.SemiBold,
                fontSize = 12.sp,
            )
        }

        AnimatedVisibility(visible = open, enter = fadeIn(tween(180)), exit = fadeOut(tween(160))) {
            Box(
                Modifier
                    .fillMaxSize()
                    .background(Color(0x77000000))
                    .clickable(
                        interactionSource = remember { MutableInteractionSource() },
                        indication = null,
                    ) { actions.setDrawerOpen(false) }
            )
        }

        AnimatedVisibility(
            visible = open,
            enter = slideInHorizontally(spring(dampingRatio = 0.82f, stiffness = 400f)) { it + 60 } + fadeIn(tween(200)),
            exit = slideOutHorizontally(tween(200)) { it + 60 } + fadeOut(tween(160)),
            modifier = Modifier.fillMaxSize(),
        ) {
            BoxWithConstraints(Modifier.fillMaxSize(), contentAlignment = Alignment.TopEnd) {
                val drawerWidth: Dp = if (phone || maxWidth < 520.dp) maxWidth else 360.dp
                val maxDrawerHeight: Dp = (maxHeight - if (phone) 20.dp else 28.dp).coerceAtLeast(240.dp)
                ControlDrawer(state, actions, phone, drawerWidth, maxDrawerHeight)
            }
        }
    }
}

@Composable
private fun ControlDrawer(
    state: AppUiState,
    actions: OpenAvfActions,
    phone: Boolean,
    drawerWidth: Dp,
    maxDrawerHeight: Dp,
) {
    val s = strings()
    val shape = RoundedCornerShape(22.dp)
    val ws = state.workspaces.firstOrNull { it.os == state.selectedOs }
    val windows = state.selectedOs == OsKind.WINDOWS
    val sessionTitle = when {
        ws != null -> ws.title
        windows -> "Windows"
        else -> "Ubuntu Live"
    }
    Column(
        Modifier
            .padding(if (phone) 10.dp else 14.dp)
            .width(drawerWidth)
            .wrapContentHeight()
            .heightIn(max = maxDrawerHeight)
            .clip(shape)
            .background(Color(0xF20C0C10))
            .border(1.dp, Color(0xFF2B2B35), shape)
            .padding(16.dp)
            .verticalScroll(rememberScrollState()),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
            modifier = Modifier.fillMaxWidth(),
        ) {
            Box(
                Modifier
                    .clip(RoundedCornerShape(10.dp))
                    .background(Color(0xFF1A1A22))
                    .border(1.dp, Color(0xFF2F2F3A), RoundedCornerShape(10.dp))
                    .padding(8.dp),
            ) {
                PixelIcon("display", tint = Color.White, size = 15.dp)
            }
            Column(Modifier.weight(1f)) {
                Text(sessionTitle, color = Color.White, fontWeight = FontWeight.SemiBold, fontSize = 15.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(s["ctrl_sub"], color = Color(0xFF8A8A9A), style = OpenAvfType.mono.copy(fontSize = 11.sp), maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            SecondaryButton(s["btn_close"], { actions.setDrawerOpen(false) }, small = true)
        }

        if (windows && (state.winGpuBridge.severity == "warn" || state.winGpuBridge.severity == "error")) {
            GpuBridgeBannerCard(
                banner = state.winGpuBridge,
                onShowLog = { actions.showWinDriverLog() },
                compact = true,
            )
        }

        DrawerSection(s["ctrl_sec_disp"]) {
            DrawerToggle("display", s["ctrl_fps"], state.showFps) { actions.setSessionToggle("showFps", it) }
            if (windows) {
                DrawerToggle("mouse", s["ctrl_android_cursor"], state.androidCursor) { actions.setSessionToggle("androidCursor", it) }
                DrawerToggle("mouse", s["ctrl_cursor"], state.vmCursor) { actions.setSessionToggle("vmCursor", it) }
            } else {
                DrawerToggle("mouse", s["ctrl_mouse"], state.mouseCaptured) { actions.setSessionToggle("mouseCaptured", it) }
            }
            DrawerToggle("shield", s["ctrl_hotkeys"], state.captureHotkeys) { actions.setSessionToggle("captureHotkeys", it) }
        }

        if (windows) {
            DrawerSection(s["ctrl_sec_keys"]) {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    QuickKey("shield", "Ctrl + Alt + Del", Modifier.weight(1.35f)) { actions.sendHotkey("cad") }
                    QuickKey("lock", "Win + L", Modifier.weight(0.9f)) { actions.sendHotkey("winl") }
                }
                Spacer(Modifier.height(4.dp))
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    QuickKey("menu", "Alt + Tab", Modifier.weight(1f)) { actions.sendHotkey("alttab") }
                }
            }
            DrawerSection(s["ctrl_sec_io"]) {
                DrawerToggle("sound", s["snd_audio"], state.sound) { actions.setSessionToggle("sound", it) }
                DrawerToggle("net", s["snd_network"], state.network) { actions.setSessionToggle("network", it) }
                DrawerToggle("chat", s["snd_clipboard"], state.clipboard) { actions.setSessionToggle("clipboard", it) }
                DrawerToggle("folder", s["snd_shared"], state.sharedFolder) { actions.setSessionToggle("sharedFolder", it) }
            }
        } else {
            DrawerSection(s["ctrl_sec_io"]) {
                DrawerToggle("sound", s["snd_audio"], state.sound) { actions.setSessionToggle("sound", it) }
                DrawerToggle("net", s["snd_network"], state.network) { actions.setSessionToggle("network", it) }
                DrawerToggle("chat", s["snd_clipboard"], state.clipboard) { actions.setSessionToggle("clipboard", it) }
            }
        }

        Row(Modifier.fillMaxWidth().padding(top = 2.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            PowerButton(
                icon = "restart",
                label = s["btn_restart"],
                modifier = Modifier.weight(1f),
                danger = false,
            ) { actions.restartSession() }
            PowerButton(
                icon = "power",
                label = s["btn_poweroff"],
                modifier = Modifier.weight(1f),
                danger = true,
            ) { actions.stopVm() }
        }
    }
}

@Composable
private fun DrawerSection(label: String, content: @Composable () -> Unit) {
    Column(
        Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(14.dp))
            .background(Color(0xFF13131A))
            .border(1.dp, Color(0xFF23232D), RoundedCornerShape(14.dp))
            .padding(horizontal = 12.dp, vertical = 10.dp),
        verticalArrangement = Arrangement.spacedBy(2.dp),
    ) {
        Text(label.uppercase(), color = Color(0xFF8A8A9A), style = OpenAvfType.monoSmall)
        Spacer(Modifier.height(4.dp))
        content()
    }
}

@Composable
private fun DrawerToggle(icon: String, label: String, checked: Boolean, onChange: (Boolean) -> Unit) {
    var tick by remember { mutableIntStateOf(0) }
    Row(
        Modifier.fillMaxWidth().padding(vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Box(
            Modifier
                .clip(RoundedCornerShape(8.dp))
                .background(if (checked) Color(0xFF242430) else Color(0xFF191922))
                .padding(6.dp),
        ) {
            AnimatedPixelIcon(icon, trigger = tick, tint = if (checked) Color.White else Color(0xFF7D7D8C), size = 13.dp)
        }
        Text(label, color = Color(0xFFE8E8EE), fontSize = 13.sp, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
        SpringSwitch(checked = checked, onChange = { tick++; onChange(it) })
    }
}

@Composable
private fun QuickKey(icon: String, label: String, modifier: Modifier = Modifier, onClick: () -> Unit) {
    var tick by remember { mutableIntStateOf(0) }
    Row(
        modifier
            .clip(RoundedCornerShape(12.dp))
            .background(Color(0xFF1B1B24))
            .border(1.dp, Color(0xFF32323F), RoundedCornerShape(12.dp))
            .pressClick({ tick++; onClick() })
            .padding(horizontal = 11.dp, vertical = 9.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.Center,
    ) {
        AnimatedPixelIcon(icon, trigger = tick, tint = Color(0xFFB8B8C8), size = 12.dp)
        Spacer(Modifier.width(7.dp))
        Text(
            text = label,
            color = Color(0xFFE8E8EE),
            style = OpenAvfType.mono.copy(fontSize = 11.sp),
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

@Composable
private fun PowerButton(
    icon: String,
    label: String,
    modifier: Modifier,
    danger: Boolean,
    onClick: () -> Unit,
) {
    val shape = RoundedCornerShape(14.dp)
    var tick by remember { mutableIntStateOf(0) }
    Row(
        modifier
            .clip(shape)
            .background(if (danger) Color(0x2AD71921) else Color(0xFF1B1B24))
            .border(1.dp, if (danger) Color(0x73D71921) else Color(0xFF32323F), shape)
            .pressClick({ tick++; onClick() })
            .padding(horizontal = 10.dp, vertical = 11.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.Center,
    ) {
        AnimatedPixelIcon(
            icon,
            trigger = tick,
            tint = if (danger) Color(0xFFFF6B70) else Color(0xFFD0D0DC),
            size = 14.dp,
        )
        Spacer(Modifier.width(7.dp))
        Text(
            label,
            color = if (danger) Color(0xFFFF6B70) else Color.White,
            fontWeight = FontWeight.Medium,
            fontSize = 12.sp,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}
