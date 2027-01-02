package com.example.winavf.compose

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.IntrinsicSize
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
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import java.util.Locale

/**
 * Modular Components tab (Nothing / dot-matrix style):
 * - Disk usage & free space summary
 * - Check updates (`components.json`) & offline SAF import
 * - Clean cards for all 4 packs; active downloads animate right inside the card with a live
 *   LedMatrix backdrop + circular closing progress ring while continuing in the background.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun ComponentsView(
    state: AppUiState,
    actions: OpenAvfActions,
    phone: Boolean,
) {
    val p = LocalPalette.current
    val s = strings()
    var refreshTick by remember { mutableIntStateOf(0) }
    var importTick by remember { mutableIntStateOf(0) }

    Column(
        Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = if (phone) 14.dp else 28.dp, vertical = if (phone) 14.dp else 24.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        // Header row: dot-matrix title + storage summary + update/import actions
        if (phone) {
            Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                DotHeading(text = s["dot_comp"], step = 2.8.dp, radius = 1.1.dp)
                StorageSummaryChip(state.componentsUsedBytes, state.componentsFreeBytes)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    SecondaryButton(
                        text = if (state.componentsChecking) s["comp_checking"] else s["comp_check_updates"],
                        onClick = { refreshTick++; actions.checkComponentUpdates() },
                        icon = "refresh",
                        enabled = !state.componentsChecking,
                        small = true,
                    )
                    SecondaryButton(
                        text = s["comp_import_file"],
                        onClick = { importTick++; actions.importComponentArchive("") },
                        icon = "folder",
                        small = true,
                    )
                }
            }
        } else {
            Row(
                Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(14.dp),
                ) {
                    DotHeading(text = s["dot_comp"], step = 3.2.dp, radius = 1.25.dp)
                    StorageSummaryChip(state.componentsUsedBytes, state.componentsFreeBytes)
                }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    SecondaryButton(
                        text = if (state.componentsChecking) s["comp_checking"] else s["comp_check_updates"],
                        onClick = { refreshTick++; actions.checkComponentUpdates() },
                        icon = "refresh",
                        enabled = !state.componentsChecking,
                        small = true,
                    )
                    SecondaryButton(
                        text = s["comp_import_file"],
                        onClick = { importTick++; actions.importComponentArchive("") },
                        icon = "folder",
                        small = true,
                    )
                }
            }
        }

        // Context notice when user was brought here from Create / Live / Launch
        AnimatedVisibility(
            visible = state.componentDownload.hasPendingAction && state.componentDownload.pendingActionLabel.isNotEmpty(),
            enter = fadeIn(tween(180)) + expandVertically(tween(200)),
            exit = fadeOut(tween(140)) + shrinkVertically(tween(160)),
        ) {
            Row(
                Modifier
                    .widthIn(max = 920.dp)
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(14.dp))
                    .background(p.surface2)
                    .border(1.dp, p.borderStrong, RoundedCornerShape(14.dp))
                    .padding(horizontal = 14.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                PixelIcon("info", tint = p.text, size = 14.dp)
                Text(
                    text = state.componentDownload.pendingActionLabel,
                    color = p.text,
                    fontSize = 12.sp,
                    lineHeight = 17.sp,
                    modifier = Modifier.weight(1f),
                )
            }
        }

        // Manifest fetch warning (non-blocking — offline built-in & local import remain available)
        AnimatedVisibility(
            visible = state.componentsError.isNotEmpty(),
            enter = fadeIn(tween(180)) + expandVertically(tween(200)),
            exit = fadeOut(tween(140)) + shrinkVertically(tween(160)),
        ) {
            Row(
                Modifier
                    .widthIn(max = 920.dp)
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(14.dp))
                    .background(p.warnSoft)
                    .border(1.dp, p.warn.copy(alpha = 0.45f), RoundedCornerShape(14.dp))
                    .padding(horizontal = 14.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                PixelIcon("warn", tint = p.warn, size = 14.dp)
                Text(
                    text = s["comp_offline_note"],
                    color = p.text2,
                    fontSize = 12.sp,
                    lineHeight = 17.sp,
                    modifier = Modifier.weight(1f),
                )
            }
        }

        if (state.components.isEmpty()) {
            Card(Modifier.fillMaxWidth()) {
                Text(s["comp_none"], color = p.text2, fontSize = 13.sp)
            }
        } else {
            Column(
                Modifier.widthIn(max = 920.dp).fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                state.components.forEach { item ->
                    ComponentCard(
                        item = item,
                        transfer = state.componentDownload,
                        actions = actions,
                    )
                }
            }
        }
        Spacer(Modifier.height(12.dp))
    }
}

@Composable
private fun StorageSummaryChip(usedBytes: Long, freeBytes: Long) {
    val p = LocalPalette.current
    val s = strings()
    Row(
        Modifier
            .clip(RoundedCornerShape(50))
            .background(p.surface)
            .border(1.dp, p.borderStrong, RoundedCornerShape(50))
            .padding(horizontal = 12.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        PixelIcon("disk", tint = p.text2, size = 12.dp)
        Text(
            text = "${s["comp_used"]}: ${formatSize(usedBytes)}  ·  ${s["comp_free"]}: ${formatSize(freeBytes)}",
            style = OpenAvfType.mono.copy(fontSize = 11.sp),
            color = p.text2,
            maxLines = 1,
        )
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ComponentCard(
    item: ComponentUiItem,
    transfer: ComponentDownloadState,
    actions: OpenAvfActions,
) {
    val p = LocalPalette.current
    val s = strings()
    val cardShape = RoundedCornerShape(20.dp)
    val isDownloading = item.status == "downloading" && transfer.componentId == item.id
    val hasCardError = transfer.componentId == item.id && transfer.stage == "error" && transfer.errorMessage.isNotEmpty()
    val ledShape = when (item.id) {
        "ubuntu-runtime-pack" -> LedShape.UBUNTU
        "windows-runtime-pack" -> LedShape.WINDOWS
        "windows-driver-pack" -> LedShape.GPU
        else -> LedShape.SHIELD
    }
    val ledMode = when {
        isDownloading -> LedMode.DOWNLOAD_WAVE
        item.status == "update_available" -> LedMode.UPDATE
        item.status == "queued" -> LedMode.QUEUED
        else -> LedMode.IDLE
    }
    var iconTick by remember { mutableIntStateOf(0) }
    var versionsOpen by remember { mutableStateOf(false) }
    val ledAnimate = isDownloading || item.status == "update_available" || item.status == "queued" || versionsOpen
    val progressFraction = if (isDownloading) {
        when {
            transfer.stage == "downloading" && transfer.totalBytes > 0L ->
                (transfer.downloadedBytes.toFloat() / transfer.totalBytes.toFloat()).coerceIn(0.02f, 0.95f)
            transfer.stage == "verifying" -> 0.96f
            transfer.stage == "extracting" -> 0.98f
            else -> -1f
        }
    } else 0f
    val ledProgress100 = if (isDownloading) transfer.percent.toFloat().coerceIn(0f, 100f) else 0f
    val chevronRot by animateFloatAsState(
        targetValue = if (versionsOpen) 180f else 0f,
        animationSpec = tween(220, easing = FastOutSlowInEasing),
        label = "ver-chevron",
    )
    // Keep the exact same dot pitch/resolution when expanding a card, smoothly flowing the
    // icon size & center with a gentle dot-matrix ripple instead of snapping to a different grid.
    val animatedLogoRadiusDp by animateFloatAsState(
        targetValue = when {
            versionsOpen -> 76f
            isDownloading -> 62f
            else -> 46f
        },
        animationSpec = tween(360, easing = FastOutSlowInEasing),
        label = "card-logo-radius",
    )
    val animatedCenterX by animateFloatAsState(
        targetValue = when {
            isDownloading -> 0.74f
            versionsOpen -> 0.82f
            else -> 0.86f
        },
        animationSpec = tween(360, easing = FastOutSlowInEasing),
        label = "card-logo-cx",
    )
    val animatedCenterY by animateFloatAsState(
        targetValue = if (versionsOpen) 0.56f else 0.50f,
        animationSpec = tween(360, easing = FastOutSlowInEasing),
        label = "card-logo-cy",
    )
    val savedCount = item.versions.count { it.installed }

    val (badgeText, badgeColor, badgeBg) = when (item.status) {
        "bundled", "installed" -> Triple(
            s["comp_installed"],
            p.ok,
            p.okSoft,
        )
        "update_available" -> Triple(
            "${s["comp_update_avail"]} · ${item.installedVersion} → ${item.remoteVersion}",
            p.ok,
            p.okSoft,
        )
        "queued" -> Triple(
            s["comp_queued"],
            p.text2,
            p.surface2,
        )
        "downloading" -> Triple(
            stageLabel(transfer.stage, s),
            p.text,
            p.surface2,
        )
        else -> Triple(s["comp_not_installed"], p.text3, p.surface2)
    }
    val hasPartial = !isDownloading && item.status != "queued" && item.partialBytes > 0L && item.partialPercent > 0

    Box(
        Modifier
            .fillMaxWidth()
            .height(IntrinsicSize.Min)
            .clip(cardShape)
            .background(p.surface)
            .border(
                1.dp,
                when {
                    isDownloading -> p.text
                    item.status == "update_available" -> p.ok.copy(alpha = 0.60f)
                    else -> p.borderStrong
                },
                cardShape,
            ),
    ) {
        // Default dot-matrix silhouette on every card matching its icon (fixed dot pitch so
        // expanding a card smoothly morphs/scales the icon in place without jumping the grid).
        LedMatrix(
            shape = ledShape,
            mode = ledMode,
            progress = ledProgress100,
            interactive = false,
            centerXFraction = animatedCenterX,
            centerYFraction = animatedCenterY,
            fixedLogoRadiusDp = animatedLogoRadiusDp.dp,
            anchorTopLeft = true,
            dotStepDp = 5.5.dp,
            dotRadiusDp = 1.25.dp,
            accentColor = if (item.status == "update_available") p.ok else p.text,
            animate = ledAnimate,
            modifier = Modifier.matchParentSize(),
        )
        val scrimBase = if (p.isLight) p.surface else p.bg
        val rightAlpha = when {
            isDownloading -> if (p.isLight) 0.44f else 0.38f
            item.status == "update_available" -> if (p.isLight) 0.46f else 0.38f
            item.status == "not_installed" -> if (p.isLight) 0.70f else 0.64f
            else -> if (p.isLight) 0.54f else 0.46f
        }
        Box(
            Modifier
                .matchParentSize()
                .background(
                    Brush.horizontalGradient(
                        0.0f to scrimBase.copy(alpha = if (p.isLight) 0.96f else 0.94f),
                        0.55f to scrimBase.copy(alpha = if (p.isLight) 0.86f else 0.82f),
                        1.0f to scrimBase.copy(alpha = rightAlpha),
                    )
                )
        )

        Column(
            Modifier
                .fillMaxWidth()
                .padding(horizontal = 18.dp, vertical = 16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Row(
                Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(14.dp),
            ) {
                Box(
                    Modifier
                        .size(44.dp)
                        .clip(RoundedCornerShape(13.dp))
                        .background(p.surface2.copy(alpha = if (isDownloading) 0.88f else 1f))
                        .border(1.dp, p.borderStrong, RoundedCornerShape(13.dp)),
                    contentAlignment = Alignment.Center,
                ) {
                    AnimatedPixelIcon(
                        name = item.icon,
                        trigger = iconTick,
                        tint = if (item.status == "not_installed") p.text2 else p.text,
                        size = 22.dp,
                    )
                }

                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Text(
                            text = item.name,
                            color = p.text,
                            fontWeight = FontWeight.SemiBold,
                            fontSize = 15.sp,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        Row(
                            Modifier
                                .clip(RoundedCornerShape(50))
                                .background(badgeBg)
                                .padding(horizontal = 9.dp, vertical = 3.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(5.dp),
                        ) {
                            StatusDot(
                                badgeColor,
                                size = 6.dp,
                                glow = item.status == "installed" || item.status == "bundled" || item.status == "update_available",
                            )
                            Text(
                                text = badgeText,
                                color = badgeColor,
                                style = OpenAvfType.mono.copy(fontSize = 10.sp),
                                maxLines = 1,
                            )
                        }
                    }
                    val sizeInfo = buildString {
                        val verLabel = item.installedVersion.ifEmpty { item.remoteVersion }
                        if (verLabel.isNotEmpty()) {
                            append("v").append(verLabel)
                        }
                        if (hasPartial) {
                            if (isNotEmpty()) append("  ·  ")
                            append(formatSize(item.partialBytes))
                            if (item.partialTotalBytes > 0L) {
                                append(" / ").append(formatSize(item.partialTotalBytes))
                            }
                            append(" (").append(item.partialPercent).append("%)")
                        } else {
                            if (item.archiveBytes > 0L && item.status != "installed" && item.status != "bundled") {
                                if (isNotEmpty()) append("  ·  ")
                                append(s["comp_archive"]).append(" ").append(formatSize(item.archiveBytes))
                            }
                            if (item.installedBytes > 0L) {
                                if (isNotEmpty()) append("  ·  ")
                                append(s["comp_on_disk"]).append(" ").append(formatSize(item.installedBytes))
                            } else if (item.unpackedBytes > 0L && item.status != "installed" && item.status != "bundled") {
                                if (isNotEmpty()) append("  ·  ")
                                append(s["comp_unpacked"]).append(" ").append(formatSize(item.unpackedBytes))
                            }
                        }
                    }
                    if (sizeInfo.isNotEmpty()) {
                        Text(
                            text = sizeInfo,
                            style = OpenAvfType.mono.copy(fontSize = 11.sp),
                            color = p.text3,
                        )
                    }
                }

                // Closing circular progress ring right beside the card content while downloading!
                if (isDownloading) {
                    CircularClosingProgressRing(
                        progress = progressFraction,
                        percent = transfer.percent,
                        size = 52.dp,
                    )
                }
            }

            // Inline 4-stage pipeline + live metrics when downloading right inside the card
            AnimatedVisibility(
                visible = isDownloading,
                enter = fadeIn(tween(180)) + expandVertically(tween(200)),
                exit = fadeOut(tween(140)) + shrinkVertically(tween(160)),
            ) {
                Column(
                    Modifier.fillMaxWidth(),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    PipelineTracker(stage = transfer.stage)
                    Row(
                        Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            text = formatTransferMetrics(transfer),
                            style = OpenAvfType.mono.copy(fontSize = 11.sp),
                            color = p.text,
                        )
                        SecondaryButton(
                            text = s["btn_cancel"],
                            onClick = { actions.cancelComponentDownload() },
                            icon = "stop",
                            small = true,
                        )
                    }
                }
            }

            // Inline error banner if download / SHA-256 / space check failed
            AnimatedVisibility(
                visible = hasCardError && !isDownloading,
                enter = fadeIn(tween(160)) + expandVertically(tween(180)),
                exit = fadeOut(tween(120)) + shrinkVertically(tween(140)),
            ) {
                Row(
                    Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(12.dp))
                        .background(p.accentSoft)
                        .border(1.dp, p.accent.copy(alpha = 0.45f), RoundedCornerShape(12.dp))
                        .padding(horizontal = 12.dp, vertical = 9.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    PixelIcon("warn", tint = p.accent, size = 14.dp)
                    Text(
                        text = transfer.errorMessage,
                        color = p.text,
                        fontSize = 12.sp,
                        lineHeight = 16.sp,
                        modifier = Modifier.weight(1f),
                    )
                }
            }

            // Actions row (hidden while downloading since Cancel sits next to live metrics)
            if (!isDownloading) {
                FlowRow(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                    itemVerticalAlignment = Alignment.CenterVertically,
                ) {
                    when (item.status) {
                        "not_installed" -> {
                            PrimaryButton(
                                text = when {
                                    hasPartial -> "${s["comp_resume"]} (${item.partialPercent}%)"
                                    hasCardError -> s["comp_retry"]
                                    else -> s["comp_download"]
                                },
                                onClick = { iconTick++; actions.downloadComponent(item.id) },
                                icon = if (hasCardError && !hasPartial) "refresh" else "download",
                                small = true,
                            )
                            if (hasPartial) {
                                SecondaryButton(
                                    text = s["comp_discard"],
                                    onClick = { iconTick++; actions.discardPartialComponent(item.id) },
                                    icon = "stop",
                                    small = true,
                                )
                            }
                        }
                        "queued" -> {
                            SecondaryButton(
                                text = s["comp_dequeue"],
                                onClick = { iconTick++; actions.cancelQueuedComponent(item.id) },
                                icon = "stop",
                                small = true,
                            )
                        }
                        "update_available" -> {
                            PrimaryButton(
                                text = if (hasPartial) "${s["comp_resume"]} (${item.partialPercent}%)" else s["comp_update"],
                                onClick = { iconTick++; actions.downloadComponent(item.id) },
                                icon = "download",
                                small = true,
                            )
                            if (hasPartial) {
                                SecondaryButton(
                                    text = s["comp_discard"],
                                    onClick = { iconTick++; actions.discardPartialComponent(item.id) },
                                    icon = "stop",
                                    small = true,
                                )
                            }
                        }
                        "installed" -> {
                            if (item.canRemove) {
                                SecondaryButton(
                                    text = s["btn_delete"],
                                    onClick = { iconTick++; actions.removeComponent(item.id) },
                                    icon = "trash",
                                    small = true,
                                )
                            }
                        }
                        "bundled" -> {
                            // Clean: no filler text, no delete button on built-in components
                        }
                    }

                    // DroidDeck-style Version Dropdown button (select, download older/newer, or delete cached versions)
                    if (item.versions.isNotEmpty()) {
                        val activeVerLabel = item.installedVersion.ifEmpty { item.remoteVersion }
                        val verChipShape = RoundedCornerShape(50)
                        Row(
                            Modifier
                                .clip(verChipShape)
                                .background(if (versionsOpen) p.surface2 else p.bg)
                                .border(1.dp, if (versionsOpen) p.text else p.borderStrong, verChipShape)
                                .pressClick({ versionsOpen = !versionsOpen }, pressScale = 0.96f)
                                .padding(horizontal = 12.dp, vertical = 8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            PixelIcon("pkg", tint = if (versionsOpen) p.text else p.text2, size = 12.dp)
                            Text(
                                text = buildString {
                                    append(s["comp_versions"])
                                    if (activeVerLabel.isNotEmpty()) append(": v").append(activeVerLabel)
                                    if (savedCount > 1) append(" (").append(savedCount).append(")")
                                },
                                style = OpenAvfType.mono.copy(fontSize = 11.sp),
                                color = if (versionsOpen) p.text else p.text2,
                                maxLines = 1,
                            )
                            Text(
                                text = "▾",
                                color = p.text2,
                                fontSize = 12.sp,
                                modifier = Modifier.rotate(chevronRot),
                            )
                        }
                    }

                    SecondaryButton(
                        text = s["comp_import_short"],
                        onClick = { iconTick++; actions.importComponentArchive(item.id) },
                        icon = "folder",
                        small = true,
                    )
                }

                // Expandable per-component version picker dropdown (choose, download older, or delete saved versions)
                AnimatedVisibility(
                    visible = versionsOpen && item.versions.isNotEmpty(),
                    enter = fadeIn(tween(180)) + expandVertically(tween(220)),
                    exit = fadeOut(tween(140)) + shrinkVertically(tween(180)),
                ) {
                    ComponentVersionsDropdownPanel(
                        componentId = item.id,
                        versions = item.versions,
                        actions = actions,
                    )
                }
            }
        }
    }
}

/**
 * Recessed OLED version picker panel inspired by DroidDeck:
 * lists every built-in, locally cached, and remotely downloadable version for a component,
 * letting the user switch versions in 0 ms, download older/newer releases, or delete unused
 * cached versions to reclaim storage space.
 */
@Composable
private fun ComponentVersionsDropdownPanel(
    componentId: String,
    versions: List<ComponentVersionUiItem>,
    actions: OpenAvfActions,
) {
    val p = LocalPalette.current
    val s = strings()
    val panelShape = RoundedCornerShape(14.dp)
    Column(
        Modifier
            .fillMaxWidth()
            .clip(panelShape)
            .background(p.bg)
            .border(1.dp, p.borderStrong, panelShape)
            .padding(horizontal = 12.dp, vertical = 8.dp),
        verticalArrangement = Arrangement.spacedBy(2.dp),
    ) {
        versions.forEachIndexed { idx, ver ->
            Row(
                Modifier
                    .fillMaxWidth()
                    .padding(vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                StatusDot(
                    color = when {
                        ver.active -> p.ok
                        ver.installed || ver.bundled -> p.text2
                        else -> p.text3
                    },
                    size = 6.dp,
                    glow = ver.active,
                )
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        Text(
                            text = "v${ver.version}",
                            style = OpenAvfType.mono.copy(fontSize = 12.sp),
                            color = p.text,
                            fontWeight = if (ver.active) FontWeight.SemiBold else FontWeight.Medium,
                        )
                        if (ver.active) {
                            Text(
                                text = s["comp_version_active"],
                                style = OpenAvfType.mono.copy(fontSize = 10.sp),
                                color = p.ok,
                                modifier = Modifier
                                    .clip(RoundedCornerShape(50))
                                    .background(p.okSoft)
                                    .padding(horizontal = 7.dp, vertical = 2.dp),
                            )
                        }
                        if (ver.bundled) {
                            Text(
                                text = s["comp_bundled"],
                                style = OpenAvfType.mono.copy(fontSize = 10.sp),
                                color = p.text2,
                                modifier = Modifier
                                    .clip(RoundedCornerShape(50))
                                    .background(p.surface2)
                                    .padding(horizontal = 7.dp, vertical = 2.dp),
                            )
                        }
                    }
                    val metaText = when {
                        ver.installed && ver.diskBytes > 0L -> formatSize(ver.diskBytes)
                        ver.installed -> s["comp_version_saved"]
                        ver.bundled -> ""
                        ver.archiveBytes > 0L -> formatSize(ver.archiveBytes)
                        else -> ""
                    }
                    if (metaText.isNotEmpty()) {
                        Text(
                            text = metaText,
                            style = OpenAvfType.mono.copy(fontSize = 10.sp),
                            color = p.text3,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }

                // Instant switch to already-saved or built-in version
                if (!ver.active && (ver.installed || ver.bundled)) {
                    SecondaryButton(
                        text = s["comp_version_use"],
                        onClick = {
                            actions.selectComponentVersion(
                                componentId,
                                ver.version,
                                useBundled = ver.bundled && !ver.installed,
                            )
                        },
                        icon = "check",
                        small = true,
                    )
                }

                // Download specific version if not saved locally (and not purely built-in)
                if (!ver.installed && !ver.bundled && ver.remoteAvailable) {
                    SecondaryButton(
                        text = s["comp_download"],
                        onClick = { actions.downloadComponentVersion(componentId, ver.version) },
                        icon = "download",
                        small = true,
                    )
                }

                // Delete locally cached version only when allowed by protection rules
                if (ver.canDelete) {
                    Box(
                        Modifier
                            .size(32.dp)
                            .clip(RoundedCornerShape(10.dp))
                            .background(p.surface)
                            .border(1.dp, p.borderStrong, RoundedCornerShape(10.dp))
                            .pressClick({ actions.deleteComponentVersion(componentId, ver.version) }, pressScale = 0.92f),
                        contentAlignment = Alignment.Center,
                    ) {
                        PixelIcon("trash", tint = p.text2, size = 14.dp)
                    }
                }
            }
            if (idx < versions.lastIndex) {
                Box(Modifier.fillMaxWidth().height(1.dp).background(p.border))
            }
        }
    }
}

/**
 * Circular closing progress ring shown beside an actively downloading component card:
 * smoothly closes clockwise from 0° to 360° with a subtle segmented dot track and live % inside.
 */
@Composable
fun CircularClosingProgressRing(
    progress: Float,
    percent: Int,
    size: Dp = 52.dp,
    modifier: Modifier = Modifier,
) {
    val p = LocalPalette.current
    val determinate = progress >= 0f
    val smoothSweep by animateFloatAsState(
        targetValue = if (determinate) (progress.coerceIn(0.02f, 1f) * 360f) else 95f,
        animationSpec = tween(durationMillis = 480, easing = FastOutSlowInEasing),
        label = "ring-sweep",
    )
    val inf = rememberInfiniteTransition(label = "ring-spin")
    val spin by inf.animateFloat(
        initialValue = 0f,
        targetValue = 360f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 1200, easing = LinearEasing),
            repeatMode = RepeatMode.Restart,
        ),
        label = "ring-angle",
    )
    val trackColor = p.borderStrong.copy(alpha = 0.65f)
    val activeColor = p.text
    val fillBg = if (p.isLight) p.surface.copy(alpha = 0.90f) else p.bg.copy(alpha = 0.85f)

    Box(modifier.size(size), contentAlignment = Alignment.Center) {
        Canvas(Modifier.fillMaxSize()) {
            val strokePx = 3.5.dp.toPx()
            val inset = strokePx * 0.5f + 1.dp.toPx()
            val arcSize = Size(this.size.width - inset * 2f, this.size.height - inset * 2f)
            val topLeft = Offset(inset, inset)

            // Recessed circular background
            drawCircle(color = fillBg, radius = this.size.minDimension * 0.5f)
            // Base track circle
            drawArc(
                color = trackColor,
                startAngle = 0f,
                sweepAngle = 360f,
                useCenter = false,
                topLeft = topLeft,
                size = arcSize,
                style = Stroke(width = strokePx, cap = StrokeCap.Round),
            )
            // Gradually closing progress arc
            drawArc(
                color = activeColor,
                startAngle = if (determinate) -90f else (-90f + spin),
                sweepAngle = smoothSweep,
                useCenter = false,
                topLeft = topLeft,
                size = arcSize,
                style = Stroke(width = strokePx, cap = StrokeCap.Round),
            )
        }
        Text(
            text = if (determinate) "$percent%" else "…",
            style = OpenAvfType.mono.copy(fontSize = 11.sp),
            color = p.text,
            fontWeight = FontWeight.SemiBold,
        )
    }
}

@Composable
private fun PipelineTracker(stage: String) {
    val p = LocalPalette.current
    val s = strings()
    val steps = listOf(
        "checking_space" to s["comp_step_space"],
        "downloading" to s["comp_step_download"],
        "verifying" to s["comp_step_verify"],
        "extracting" to s["comp_step_extract"],
    )
    val activeIdx = when (stage) {
        "checking_space" -> 0
        "downloading" -> 1
        "verifying" -> 2
        "extracting" -> 3
        "done" -> 4
        else -> -1
    }
    Row(
        Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        steps.forEachIndexed { idx, (_, label) ->
            val passed = activeIdx > idx
            val current = activeIdx == idx
            val pillShape = RoundedCornerShape(10.dp)
            Row(
                Modifier
                    .weight(1f)
                    .clip(pillShape)
                    .background(
                        when {
                            passed -> p.okSoft
                            current -> p.surface2.copy(alpha = 0.92f)
                            else -> p.surface.copy(alpha = 0.60f)
                        }
                    )
                    .border(
                        1.dp,
                        when {
                            passed -> p.ok.copy(alpha = 0.45f)
                            current -> p.text
                            else -> p.border
                        },
                        pillShape,
                    )
                    .padding(horizontal = 6.dp, vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(5.dp, Alignment.CenterHorizontally),
            ) {
                if (passed) {
                    PixelIcon("check", tint = p.ok, size = 10.dp)
                } else {
                    StatusDot(if (current) p.text else p.text3, size = 6.dp, glow = current)
                }
                Text(
                    text = label,
                    color = when {
                        passed -> p.ok
                        current -> p.text
                        else -> p.text3
                    },
                    fontSize = 10.sp,
                    fontWeight = if (current || passed) FontWeight.SemiBold else FontWeight.Medium,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}

private fun stageLabel(stage: String, s: OpenAvfStrings): String = when (stage) {
    "checking_space" -> s["comp_step_space"]
    "downloading" -> s["comp_step_download"]
    "verifying" -> s["comp_step_verify"]
    "extracting" -> s["comp_step_extract"]
    "done" -> s["comp_install_done"]
    "error" -> s["comp_err_generic"]
    else -> s["comp_prepare"]
}

private fun formatTransferMetrics(t: ComponentDownloadState): String {
    val parts = mutableListOf<String>()
    if (t.totalBytes > 0L) {
        parts.add("${formatSize(t.downloadedBytes)} / ${formatSize(t.totalBytes)}")
    } else if (t.downloadedBytes > 0L) {
        parts.add(formatSize(t.downloadedBytes))
    }
    if (t.speedBytesPerSec > 0L) {
        parts.add("${formatSize(t.speedBytesPerSec)}/s")
    }
    return parts.joinToString(" · ")
}

internal fun formatSize(bytes: Long): String {
    val b = bytes.coerceAtLeast(0L)
    return when {
        b >= (1L shl 30) -> String.format(Locale.US, "%.2f GB", b / (1024.0 * 1024.0 * 1024.0))
        b >= (1L shl 20) -> String.format(Locale.US, "%.1f MB", b / (1024.0 * 1024.0))
        b >= (1L shl 10) -> String.format(Locale.US, "%.0f KB", b / 1024.0)
        else -> "$b B"
    }
}
