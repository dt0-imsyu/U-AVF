package com.example.winavf.compose

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.Spring
import androidx.compose.runtime.LaunchedEffect as SideEffect
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.togetherWith
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.ui.draw.alpha
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

@Composable
fun OpenAvfApp(state: AppUiState, actions: OpenAvfActions, modifier: Modifier = Modifier) {
    val palette = paletteFor(state.theme)
    val strings = remember(state.language) { OpenAvfStrings(state.language) }
    val darkScheme = darkColorScheme(
        background = palette.bg, surface = palette.surface, onBackground = palette.text, onSurface = palette.text,
        primary = palette.text, onPrimary = palette.bg, surfaceContainerLow = palette.surface,
        surfaceContainer = palette.surface, surfaceContainerHigh = palette.surface2,
    )
    val lightScheme = lightColorScheme(
        background = palette.bg, surface = palette.surface, onBackground = palette.text, onSurface = palette.text,
        primary = palette.text, onPrimary = palette.bg, surfaceContainerLow = palette.surface,
        surfaceContainer = palette.surface, surfaceContainerHigh = palette.surface2,
    )
    CompositionLocalProvider(LocalPalette provides palette, LocalStrings provides strings) {
        MaterialTheme(colorScheme = if (palette.isLight) lightScheme else darkScheme) {
            BoxWithConstraints(modifier.fillMaxSize()) {
                // Layout follows the real window width only; there is no manual
                // phone/tablet switch.
                val phone = maxWidth < 600.dp
                OpenAvfShell(state, actions, phone)
            }
        }
    }
}

private data class ScreenKey(val view: AppView, val language: String, val theme: UiTheme)

@Composable
private fun OpenAvfShell(state: AppUiState, actions: OpenAvfActions, phone: Boolean) {
    val p = LocalPalette.current

    // A local mirror so the stinger can cover the swap to the fullscreen views.
    var displayView by remember { mutableStateOf(state.view) }
    var stinger by remember { mutableStateOf(false) }
    LaunchedEffect(state.view) {
        if (state.view == displayView) return@LaunchedEffect
        val fullscreenSwap = state.view == AppView.SESSION || state.view == AppView.INSTALLER ||
            displayView == AppView.SESSION || displayView == AppView.INSTALLER
        if (fullscreenSwap) stinger = true else displayView = state.view
    }

    Box(Modifier.fillMaxSize().background(if (displayView == AppView.SESSION) Color.Transparent else p.bg)) {
        if (displayView == AppView.SESSION) {
            SessionView(state, actions, phone)
        } else if (displayView == AppView.INSTALLER) {
            InstallerView(state, actions, phone)
        } else if (displayView == AppView.ONBOARDING) {
            OnboardingView(state, actions, phone)
        } else if (phone) {
            Column(Modifier.fillMaxSize().background(p.bg)) {
                PhoneTopBar(state, actions)
                Box(Modifier.weight(1f).fillMaxWidth()) {
                    AnimatedContent(
                        targetState = ScreenKey(displayView, state.language, state.theme),
                        transitionSpec = {
                            val dir = if (targetState.view.ordinal >= initialState.view.ordinal) 1 else -1
                            (fadeIn(tween(260)) + slideInHorizontally(tween(340)) { dir * it / 12 } + slideInVertically(tween(340)) { it / 42 } + scaleIn(tween(340), initialScale = 0.985f)) togetherWith
                                (fadeOut(tween(150)) + slideOutHorizontally(tween(220)) { -dir * it / 16 })
                        },
                        label = "phone-view",
                    ) { key -> ViewContent(key.view, state, actions, phone = true) }
                }
                PhoneBottomNav(state, actions)
            }
        } else {
            Row(Modifier.fillMaxSize().background(p.bg)) {
                Sidebar(state, actions)
                Box(Modifier.weight(1f).fillMaxHeight()) {
                    AnimatedContent(
                        targetState = ScreenKey(displayView, state.language, state.theme),
                        transitionSpec = {
                            val dir = if (targetState.view.ordinal >= initialState.view.ordinal) 1 else -1
                            (fadeIn(tween(280)) + slideInHorizontally(tween(360)) { dir * it / 16 } + scaleIn(tween(360), initialScale = 0.986f)) togetherWith
                                (fadeOut(tween(150)) + slideOutHorizontally(tween(220)) { -dir * it / 22 })
                        },
                        label = "tablet-view",
                    ) { key -> ViewContent(key.view, state, actions, phone = false) }
                }
            }
        }

        StingerOverlay(
            active = stinger,
            onMidpoint = { displayView = state.view },
            onFinished = { stinger = false },
            modifier = Modifier.fillMaxSize(),
        )

        if (state.transitionMode == "ERROR") {
            TransitionErrorOverlay(state, actions)
        }

        var lastMessage by remember { mutableStateOf<String?>(null) }
        LaunchedEffect(state.message) { if (state.message != null) lastMessage = state.message }
        AnimatedVisibility(
            visible = state.message != null,
            modifier = Modifier.align(Alignment.TopCenter),
            enter = fadeIn(tween(180)) + slideInVertically(spring(dampingRatio = 0.68f, stiffness = 460f)) { -it } + scaleIn(tween(220), initialScale = 0.9f),
            exit = fadeOut(tween(160)) + slideOutVertically(tween(180)) { -it },
        ) {
            Box(Modifier.padding(top = 20.dp)) {
                Text(
                    lastMessage ?: state.message.orEmpty(),
                    color = p.text,
                    fontSize = 13.sp,
                    fontWeight = FontWeight.Medium,
                    modifier = Modifier
                        .background(p.surface, RoundedCornerShape(14.dp))
                        .border(1.dp, p.border, RoundedCornerShape(14.dp))
                        .padding(horizontal = 18.dp, vertical = 10.dp),
                )
            }
        }

        state.dialog?.let { dialog ->
            OpenAvfDialog(dialog, actions)
        }
    }
}

@Composable
private fun ViewContent(view: AppView, state: AppUiState, actions: OpenAvfActions, phone: Boolean) {
    when (view) {
        AppView.HOME -> HomeView(state, actions, phone)
        AppView.WS_SETTINGS -> WorkspaceSettingsView(state, actions, phone)
        AppView.LIVE -> LiveView(state, actions, phone)
        AppView.COMPONENTS -> ComponentsView(state, actions, phone)
        AppView.DIAGNOSTICS -> DiagnosticsView(state, actions, phone)
        AppView.APP_SETTINGS -> AppSettingsView(state, actions, phone)
        AppView.ABOUT -> AboutView(state, actions, phone)
        AppView.CREATE -> CreateView(state, actions, phone)
        AppView.SESSION, AppView.INSTALLER, AppView.ONBOARDING -> Box(Modifier.fillMaxSize())
    }
}

@Composable
private fun Sidebar(state: AppUiState, actions: OpenAvfActions) {
    val p = LocalPalette.current
    val s = strings()
    Row(Modifier.width(268.dp).fillMaxHeight()) {
        Column(
            Modifier
                .weight(1f)
                .fillMaxHeight()
                .background(p.sidebar)
                .padding(start = 16.dp, end = 16.dp, top = 20.dp, bottom = 16.dp),
        ) {
        Row(
            Modifier.fillMaxWidth().padding(top = 6.dp, bottom = 18.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp, Alignment.CenterHorizontally),
        ) {
            BrandMark(size = 32.dp)
            DotHeading(text = "OPENAVF", step = 2.9.dp, radius = 1.1.dp, color = p.text)
        }
        Box(Modifier.fillMaxWidth().height(1.dp).background(p.border))
        Spacer(Modifier.height(14.dp))
        SectionLabel(s["nav_vms"], modifier = Modifier.padding(start = 8.dp, bottom = 8.dp))

        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            if (state.workspaces.isEmpty()) {
                Text(
                    s["home_empty_body"],
                    color = p.text3,
                    fontSize = 12.sp,
                    lineHeight = 17.sp,
                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp),
                )
            } else {
                state.workspaces.forEach { ws -> WorkspaceListItem(ws, state, actions) }
            }
        }

        // Create workspace (pill with one-shot +90 deg event animation on tap)
        var plusTick by remember { mutableIntStateOf(0) }
        Row(
            Modifier
                .fillMaxWidth()
                .padding(top = 12.dp)
                .clip(RoundedCornerShape(50))
                .border(1.dp, p.borderStrong, RoundedCornerShape(50))
                .pressClick({ plusTick++; actions.navigate(AppView.CREATE) }, pressScale = 0.97f)
                .padding(horizontal = 14.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.Center,
        ) {
            AnimatedPixelIcon("plus", trigger = plusTick, tint = p.text2, size = 14.dp)
            Spacer(Modifier.width(8.dp))
            Text(s["btn_create_ws"], color = p.text2, fontSize = 13.sp, fontWeight = FontWeight.Medium)
        }

        Spacer(Modifier.height(12.dp))
        Box(Modifier.fillMaxWidth().height(1.dp).background(p.border))
        Spacer(Modifier.height(10.dp))

        val settingsActive = state.view == AppView.APP_SETTINGS || state.view == AppView.DIAGNOSTICS || state.view == AppView.ABOUT
        val liveActive = state.view == AppView.LIVE
        val compActive = state.view == AppView.COMPONENTS
        val compDownloading = state.componentDownload.stage in setOf("checking_space", "downloading", "verifying", "extracting")
        var liveTick by remember { mutableIntStateOf(0) }
        var compTick by remember { mutableIntStateOf(0) }
        var gearTick by remember { mutableIntStateOf(0) }
        LaunchedEffect(liveActive) { if (liveActive) liveTick++ }
        LaunchedEffect(compActive) { if (compActive) compTick++ }
        LaunchedEffect(settingsActive) { if (settingsActive) gearTick++ }

        SidebarNavButton(
            label = s["nav_live"],
            icon = "live",
            active = liveActive,
            trigger = liveTick,
        ) { liveTick++; actions.navigate(AppView.LIVE) }
        SidebarNavButton(
            label = s["nav_components"],
            icon = "pkg",
            active = compActive,
            trigger = compTick,
            notificationDot = state.hasComponentUpdates,
            trailingProgress = if (compDownloading) state.componentDownload.percent else null,
        ) { compTick++; actions.navigate(AppView.COMPONENTS) }
        SidebarNavButton(
            label = s["nav_settings"],
            icon = "gear",
            active = settingsActive,
            trigger = gearTick,
        ) { gearTick++; actions.navigate(AppView.APP_SETTINGS) }
        }
        Box(Modifier.width(1.dp).fillMaxHeight().background(p.border))
    }
}

@Composable
private fun SidebarNavButton(
    label: String,
    icon: String,
    active: Boolean,
    enabled: Boolean = true,
    trigger: Int = 0,
    notificationDot: Boolean = false,
    trailingProgress: Int? = null,
    onClick: () -> Unit,
) {
    val p = LocalPalette.current
    val shape = RoundedCornerShape(12.dp)
    val bg by animateColorAsState(if (active) p.surface else Color.Transparent, tween(220), label = "nav-bg")
    var tapTick by remember { mutableIntStateOf(0) }
    Row(
        Modifier
            .fillMaxWidth()
            .padding(vertical = 2.dp)
            .clip(shape)
            .background(bg)
            .alpha(if (enabled) 1f else .42f)
            .pressClick({ tapTick++; onClick() }, enabled = enabled, pressScale = 0.97f)
            .padding(horizontal = 10.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Box(Modifier.size(19.dp), contentAlignment = Alignment.Center) {
            AnimatedPixelIcon(
                name = icon,
                trigger = trigger + tapTick,
                tint = if (active) p.text else p.text2,
                size = 15.dp,
            )
            if (notificationDot) {
                // Crisp red pixel notification dot at top-right of the Components icon
                Box(
                    Modifier
                        .align(Alignment.TopEnd)
                        .size(6.dp)
                        .clip(RoundedCornerShape(1.5.dp))
                        .background(p.accent)
                )
            }
        }
        Text(
            label,
            color = if (active) p.text else p.text2,
            fontSize = 14.sp,
            fontWeight = if (active) FontWeight.Medium else FontWeight.Normal,
            modifier = Modifier.weight(1f),
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        if (trailingProgress != null) {
            Text(
                text = "$trailingProgress%",
                style = OpenAvfType.mono.copy(fontSize = 10.sp),
                color = p.text2,
                modifier = Modifier
                    .clip(RoundedCornerShape(50))
                    .background(p.surface2)
                    .padding(horizontal = 6.dp, vertical = 2.dp),
            )
        }
    }
}

@Composable
private fun WorkspaceListItem(ws: WorkspaceItem, state: AppUiState, actions: OpenAvfActions) {
    val p = LocalPalette.current
    val s = strings()
    val selected = state.selectedOs == ws.os
    val running = selected && state.running
    val booting = selected && state.booting
    val shape = RoundedCornerShape(14.dp)
    val bg by animateColorAsState(if (selected) p.surface else Color.Transparent, tween(220), label = "ws-bg")
    val borderColor by animateColorAsState(if (selected) p.borderStrong else Color.Transparent, tween(220), label = "ws-border")
    Row(
        Modifier
            .fillMaxWidth()
            .clip(shape)
            .background(bg)
            .border(1.dp, borderColor, shape)
            .pressClick({ actions.openWorkspace(ws.os) }, pressScale = 0.975f)
            .padding(12.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        val dotColor = when {
            booting -> p.accent
            running -> p.ok
            selected -> p.text
            else -> p.text3
        }
        Box(Modifier.size(if (selected) 8.dp else 7.dp).clip(RoundedCornerShape(50)).background(dotColor))
        Column(Modifier.weight(1f)) {
            Text(ws.title, color = p.text, fontWeight = FontWeight.Medium, fontSize = 14.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(
                ws.sub,
                color = p.text3,
                style = OpenAvfType.mono.copy(fontSize = 11.sp),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.padding(top = 2.dp),
            )
        }
        if (running) {
            Text(
                s["active"],
                color = p.ok,
                style = OpenAvfType.mono.copy(fontSize = 10.sp),
                modifier = Modifier.clip(RoundedCornerShape(50)).background(p.okSoft).padding(horizontal = 6.dp, vertical = 2.dp),
            )
        } else if (booting) {
            Text(
                s["btn_booting"],
                color = p.accent,
                style = OpenAvfType.mono.copy(fontSize = 10.sp),
                modifier = Modifier.clip(RoundedCornerShape(50)).background(p.accentSoft).padding(horizontal = 6.dp, vertical = 2.dp),
            )
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun PhoneTopBar(state: AppUiState, actions: OpenAvfActions) {
    val p = LocalPalette.current
    val s = strings()
    var sheet by remember { mutableStateOf(false) }
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = false)
    val current = state.workspaces.firstOrNull { it.os == state.selectedOs }

    Row(
        Modifier
            .fillMaxWidth()
            .background(p.bg)
            .padding(start = 16.dp, end = 16.dp, top = 12.dp, bottom = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            BrandMark(size = 26.dp)
            Row(
                Modifier
                    .clip(RoundedCornerShape(50))
                    .background(p.surface)
                    .border(1.dp, p.borderStrong, RoundedCornerShape(50))
                    .pressClick({ sheet = true }, pressScale = 0.96f)
                    .padding(horizontal = 12.dp, vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Box(
                    Modifier.size(7.dp).clip(RoundedCornerShape(50)).background(
                        when {
                            state.booting && current != null -> p.accent
                            state.running && current != null -> p.ok
                            else -> p.text3
                        }
                    )
                )
                Text(
                    current?.title ?: s["nav_vms"],
                    color = p.text, fontWeight = FontWeight.SemiBold, fontSize = 13.sp,
                    maxLines = 1, overflow = TextOverflow.Ellipsis,
                )
                PixelIcon("chev", tint = p.text2, size = 12.dp, modifier = Modifier.rotate(180f))
            }
        }
    }

    if (sheet) {
        ModalBottomSheet(
            onDismissRequest = { sheet = false },
            sheetState = sheetState,
            containerColor = p.surface,
            contentColor = p.text,
        ) {
            Column(Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, bottom = 24.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                SectionLabel(s["nav_vms"], modifier = Modifier.padding(start = 4.dp, bottom = 4.dp))
                if (state.workspaces.isEmpty()) {
                    Text(s["home_empty_body"], color = p.text2, fontSize = 13.sp, modifier = Modifier.padding(horizontal = 4.dp, vertical = 6.dp))
                } else {
                    state.workspaces.forEach { ws ->
                        WorkspaceListItem(ws, state, OpenAvfActionsWrapper(actions, onPicked = { sheet = false }))
                    }
                }
                Row(
                    Modifier
                        .fillMaxWidth()
                        .padding(top = 6.dp)
                        .clip(RoundedCornerShape(50))
                        .border(1.dp, p.borderStrong, RoundedCornerShape(50))
                        .pressClick({ sheet = false; actions.navigate(AppView.CREATE) })
                        .padding(vertical = 12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.Center,
                ) {
                    PixelIcon("plus", tint = p.text2, size = 14.dp)
                    Spacer(Modifier.width(8.dp))
                    Text(s["btn_create_ws"], color = p.text2, fontSize = 13.sp, fontWeight = FontWeight.Medium)
                }
            }
        }
    }
}

/** Wraps the host actions so picking a workspace in the phone sheet closes it. */
private class OpenAvfActionsWrapper(
    private val delegate: OpenAvfActions,
    private val onPicked: () -> Unit,
) : OpenAvfActions by delegate {
    override fun openWorkspace(os: OsKind) {
        onPicked()
        delegate.openWorkspace(os)
    }
}

@Composable
private fun PhoneBottomNav(state: AppUiState, actions: OpenAvfActions) {
    val p = LocalPalette.current
    val s = strings()
    data class Item(val key: String, val label: String, val icon: String, val view: AppView)
    val items = listOf(
        Item("home", s["pnav_vms"], "display", AppView.HOME),
        Item("live", s["pnav_live"], "live", AppView.LIVE),
        Item("components", s["pnav_comp"], "pkg", AppView.COMPONENTS),
        Item("settings", s["pnav_set"], "gear", AppView.APP_SETTINGS),
    )
    val mapped = when (state.view) {
        AppView.WS_SETTINGS, AppView.CREATE -> "home"
        AppView.LIVE -> "live"
        AppView.COMPONENTS -> "components"
        AppView.APP_SETTINGS, AppView.DIAGNOSTICS, AppView.ABOUT -> "settings"
        else -> "home"
    }
    val activeIndex = items.indexOfFirst { it.key == mapped }.coerceAtLeast(0)

    BoxWithConstraints(Modifier.fillMaxWidth().background(p.sidebar)) {
        val n = items.size
        val seg = maxWidth / n
        val pillX by animateDpAsState(seg * activeIndex, spring(dampingRatio = 0.72f, stiffness = 480f), label = "pnav-pill")
        Box(
            Modifier
                .offset(x = pillX + 10.dp)
                .padding(vertical = 8.dp)
                .width(seg - 20.dp)
                .height(44.dp)
                .clip(RoundedCornerShape(50))
                .background(p.surface)
        )
        Row(Modifier.fillMaxWidth().padding(vertical = 4.dp)) {
            items.forEachIndexed { index, item ->
                val active = index == activeIndex
                var itemTick by remember { mutableIntStateOf(0) }
                Column(
                    Modifier
                        .weight(1f)
                        .height(52.dp)
                        .pressClick({ itemTick++; actions.navigate(item.view) }, pressScale = 0.95f),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.Center,
                ) {
                    Box(Modifier.size(20.dp), contentAlignment = Alignment.Center) {
                        AnimatedPixelIcon(item.icon, trigger = itemTick, tint = if (active) p.text else p.text3, size = 16.dp)
                        if (item.view == AppView.COMPONENTS && state.hasComponentUpdates) {
                            Box(
                                Modifier
                                    .align(Alignment.TopEnd)
                                    .size(6.dp)
                                    .clip(RoundedCornerShape(1.5.dp))
                                    .background(p.accent)
                            )
                        }
                    }
                    Spacer(Modifier.height(3.dp))
                    Text(
                        item.label,
                        color = if (active) p.text else p.text3,
                        fontSize = 10.sp,
                        fontWeight = if (active) FontWeight.SemiBold else FontWeight.Medium,
                        maxLines = 1,
                    )
                }
            }
        }
    }
}
