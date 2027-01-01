package com.example.winavf.compose

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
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
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

@Composable
fun DiagnosticsView(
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
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                BackButton(s["btn_back"], { actions.back() })
                DotHeading(text = s["dot_diag"], step = 3.2.dp, radius = 1.2.dp)
            }
            if (state.platform.isNotEmpty()) PillChip(text = state.platform)
        }

        Column(
            Modifier.weight(1f).fillMaxWidth().verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            if (!state.permissionsGranted) {
                val shizukuStatusText = when (state.shizukuStatus) {
                    "READY" -> s["shizuku_status_ready"]
                    "NEEDS_AUTH" -> s["shizuku_status_auth"]
                    "NOT_RUNNING" -> s["shizuku_status_stopped"]
                    else -> s["shizuku_status_missing"]
                }
                val shizukuCanGrant = state.shizukuStatus == "READY" || state.shizukuStatus == "NEEDS_AUTH"
                Card(Modifier.fillMaxWidth()) {
                    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        Text(s["dlg_permissions_title"], color = p.text, fontWeight = FontWeight.SemiBold, fontSize = 14.sp)
                        Text(shizukuStatusText, color = p.text2, fontSize = 12.sp, lineHeight = 18.sp)
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            PrimaryButton(
                                text = s["shizuku_grant_btn"],
                                onClick = { actions.grantAvfViaShizuku() },
                                small = true,
                                enabled = shizukuCanGrant,
                            )
                            SecondaryButton(
                                text = s["btn_copy_adb"],
                                onClick = { actions.copyAdbPermissions() },
                                small = true,
                            )
                        }
                    }
                }
            }
            if (state.diagSummary.isNotEmpty()) {
                ReadinessSummaryCard(state.diagSummary, state.diagTechDetails, phone)
            }
            state.diagItems.forEach { item -> DiagRow(item) }
        }

        Spacer(Modifier.height(12.dp))
        Card(Modifier.fillMaxWidth()) {
            if (phone) {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        PrimaryButton(s["btn_home"], { actions.navigate(AppView.HOME) }, small = true)
                        SecondaryButton(s["btn_rerun"], { actions.rerunDiagnostics() }, small = true, enabled = !state.diagRunning)
                        SecondaryButton(s["btn_export"], { actions.exportDiagnostics() }, small = true)
                    }
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        Text(s["lbl_send_telemetry"], color = p.text2, fontSize = 12.sp, modifier = Modifier.weight(1f))
                        SpringSwitch(state.telemetry, { actions.setTelemetry(it) })
                    }
                }
            } else {
                Row(
                    Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        PrimaryButton(s["btn_home"], { actions.navigate(AppView.HOME) }, small = true)
                        SecondaryButton(s["btn_rerun"], { actions.rerunDiagnostics() }, small = true, enabled = !state.diagRunning)
                        SecondaryButton(s["btn_export"], { actions.exportDiagnostics() }, small = true)
                    }
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        Text(s["lbl_send_telemetry"], color = p.text2, fontSize = 13.sp)
                        SpringSwitch(state.telemetry, { actions.setTelemetry(it) })
                    }
                }
            }
        }
    }
}

@Composable
private fun ReadinessSummaryCard(
    items: List<ReadinessItem>,
    techDetails: List<DiagTechDetail>,
    phone: Boolean,
) {
    val p = LocalPalette.current
    val s = strings()
    var detailsOpen by remember { mutableStateOf(false) }
    val chev by animateFloatAsState(if (detailsOpen) 180f else 0f, spring(0.7f, 500f), label = "tech-chev")
    Card(Modifier.fillMaxWidth()) {
        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Text(s["diag_summary_title"], color = p.text, fontWeight = FontWeight.SemiBold, fontSize = 14.sp)
            if (phone) {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    items.forEach { item -> ReadinessBadgeRow(item, Modifier.fillMaxWidth()) }
                }
            } else {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    items.forEach { item -> ReadinessBadgeRow(item, Modifier.weight(1f)) }
                }
            }
            if (techDetails.isNotEmpty()) {
                var techTick by remember { mutableIntStateOf(0) }
                Box(Modifier.fillMaxWidth().height(1.dp).background(p.border))
                Row(
                    Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(10.dp))
                        .pressClick({ techTick++; detailsOpen = !detailsOpen }, pressScale = 0.99f)
                        .padding(vertical = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        AnimatedPixelIcon("info", trigger = techTick, tint = p.text3, size = 13.dp)
                        Text(s["diag_tech_details"], color = p.text2, fontSize = 12.sp, fontWeight = FontWeight.Medium)
                    }
                    PixelIcon("chev", tint = p.text3, size = 12.dp, modifier = Modifier.rotate(chev))
                }
                AnimatedVisibility(
                    visible = detailsOpen,
                    enter = expandVertically(spring(0.85f, 450f)) + fadeIn(tween(180)),
                    exit = shrinkVertically(spring(0.9f, 600f)) + fadeOut(tween(120)),
                ) {
                    Column(
                        Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(12.dp))
                            .background(p.bg)
                            .border(1.dp, p.border, RoundedCornerShape(12.dp))
                            .padding(horizontal = 12.dp, vertical = 10.dp),
                        verticalArrangement = Arrangement.spacedBy(7.dp),
                    ) {
                        techDetails.forEach { row ->
                            Row(
                                Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.SpaceBetween,
                            ) {
                                Text(
                                    row.label,
                                    color = p.text2,
                                    fontSize = 12.sp,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.weight(0.45f),
                                )
                                Spacer(Modifier.size(8.dp))
                                Text(
                                    row.value,
                                    color = when (row.status) {
                                        "pass" -> p.ok
                                        "warn" -> p.warn
                                        "fail" -> p.accent
                                        else -> p.text
                                    },
                                    style = OpenAvfType.mono.copy(fontSize = 11.sp),
                                    maxLines = 2,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun ReadinessBadgeRow(item: ReadinessItem, modifier: Modifier) {
    val p = LocalPalette.current
    val (fg, bg) = when (item.status) {
        "pass" -> p.ok to p.okSoft
        "warn" -> p.warn to p.warnSoft
        "fail" -> p.accent to p.accentSoft
        "scan" -> p.text to p.surface2
        else -> p.text3 to p.surface2
    }
    Column(
        modifier
            .clip(RoundedCornerShape(12.dp))
            .background(bg)
            .border(1.dp, p.border, RoundedCornerShape(12.dp))
            .padding(horizontal = 12.dp, vertical = 9.dp),
        verticalArrangement = Arrangement.spacedBy(3.dp),
    ) {
        Text(item.title, color = p.text2, fontSize = 11.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
        Text(item.value, color = fg, fontWeight = FontWeight.SemiBold, fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

@Composable
private fun DiagRow(item: DiagItem) {
    val p = LocalPalette.current
    val s = strings()
    var open by remember(item.name) { mutableStateOf(false) }
    val live = item.status == "scan"
    val passed = item.status == "pass"
    val failed = item.status == "fail"
    val waiting = item.status == "wait"
    val target = when {
        waiting -> 0f
        live -> if (item.total > 0) item.observed.toFloat() / item.total else 0.35f
        else -> if (item.total > 0) item.passed.toFloat() / item.total else 0f
    }
    val progress by animateFloatAsState(target, spring(Spring.DampingRatioNoBouncy, Spring.StiffnessLow), label = "diag-progress")
    val chev by animateFloatAsState(if (open) 180f else 0f, spring(0.7f, 500f), label = "diag-chev")
    val badgeColor = when {
        live -> p.text
        passed -> p.ok
        failed -> p.accent
        waiting -> p.text3
        else -> p.warn
    }
    val badgeBg = when {
        live -> p.surface2
        passed -> p.okSoft
        failed -> p.accentSoft
        waiting -> p.surface2
        else -> p.warnSoft
    }
    val barColor = when {
        live -> p.text2
        passed -> p.pillBg
        failed -> p.accent
        waiting -> p.border
        else -> p.warn
    }
    val badgeIcon = when {
        live -> "scan"
        passed -> "check"
        waiting -> "clock"
        else -> "warn"
    }
    val statusText = when {
        live -> "${s["active"]}…"
        passed -> "${s["passed"]} ${item.passed}/${item.total}"
        waiting -> s["diag_not_checked"]
        else -> "${s["partial"]} ${item.passed}/${item.total}"
    }
    val hasBody = item.items.isNotEmpty()
    val shape = RoundedCornerShape(18.dp)
    Column(
        Modifier
            .fillMaxWidth()
            .clip(shape)
            .background(p.surface)
            .border(1.dp, if (open) p.borderStrong else p.border, shape)
            .pressClick({ if (hasBody) open = !open }, pressScale = 0.99f, pressable = hasBody)
            .padding(horizontal = 18.dp, vertical = 14.dp),
    ) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                Box(
                    Modifier.size(32.dp).clip(RoundedCornerShape(10.dp)).background(badgeBg),
                    contentAlignment = Alignment.Center,
                ) {
                    androidx.compose.animation.Crossfade(badgeIcon to badgeColor, animationSpec = tween(180), label = "check") { (icon, color) ->
                        PixelIcon(icon, tint = color, size = 14.dp)
                    }
                }
                Text(item.name, color = p.text, fontWeight = FontWeight.Medium, fontSize = 14.sp)
            }
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(statusText, color = if (passed) p.ok else p.text2, fontWeight = FontWeight.Medium, fontSize = 13.sp)
                if (hasBody) {
                    PixelIcon("chev", tint = p.text3, size = 12.dp, modifier = Modifier.rotate(chev))
                }
            }
        }
        Spacer(Modifier.height(10.dp))
        PixelProgress(progress, barColor, p.border)
        AnimatedVisibility(
            visible = open && hasBody,
            enter = expandVertically(spring(0.85f, 450f)) + fadeIn(tween(180)),
            exit = shrinkVertically(spring(0.9f, 600f)) + fadeOut(tween(120)),
        ) {
            Column(Modifier.padding(top = 10.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                item.items.forEach { sub ->
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween) {
                        Text(
                            sub.label,
                            color = p.text2,
                            fontSize = 12.sp,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f),
                        )
                        Spacer(Modifier.size(8.dp))
                        Text(
                            sub.value,
                            color = when {
                                sub.passed -> p.ok
                                sub.failed -> p.accent
                                else -> p.text3
                            },
                            style = OpenAvfType.mono.copy(fontSize = 11.sp),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
            }
        }
    }
}
