package com.example.winavf.compose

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
import androidx.compose.foundation.layout.widthIn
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

private data class OssLicense(val name: String, val role: String, val license: String)

private val OSS_COMPONENTS = listOf(
    OssLicense("Android Virtualization Framework", "Host hypervisor & crosvm", "Apache-2.0"),
    OssLicense("MaliBridge / Mesa", "Host Vulkan / AHB GPU bridge", "MIT"),
    OssLicense("DXVK", "Direct3D to Vulkan translation", "zlib"),
    OssLicense("EDK II (TianoCore)", "ARM64 UEFI & ACPI firmware", "BSD-2-Clause-Patent"),
    OssLicense("VirtIO / WinFsp", "Guest storage, input & Z:\\ share", "BSD / GPLv3"),
    OssLicense("Shizuku", "ADB-free AVF permission grant", "Apache-2.0"),
)

@Composable
fun AboutView(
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
            DotHeading(text = s["dot_about"], step = 3.2.dp, radius = 1.2.dp)
        }

        Column(
            Modifier
                .fillMaxSize()
                .verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(16.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            // Hero identity & build info card
            Card(Modifier.fillMaxWidth().widthIn(max = 760.dp)) {
                Row(
                    Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(16.dp),
                ) {
                    Box(
                        Modifier
                            .clip(RoundedCornerShape(16.dp))
                            .background(p.bg)
                            .border(1.dp, p.borderStrong, RoundedCornerShape(16.dp))
                            .padding(10.dp),
                        contentAlignment = Alignment.Center,
                    ) {
                        BrandMark(size = 44.dp)
                    }
                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        DotHeading(text = "OPENAVF", step = 3.0.dp, radius = 1.15.dp)
                        val cleanVersion = state.versionLabel.substringBefore('/').ifEmpty { "1.3.0" }
                        Text(
                            text = "v$cleanVersion · build ${state.buildCode}",
                            color = p.text2,
                            style = OpenAvfType.mono.copy(fontSize = 12.sp),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        if (state.deviceModel.isNotEmpty() || state.platform.isNotEmpty()) {
                            Text(
                                text = listOf(state.deviceModel, state.platform).filter { it.isNotEmpty() }.joinToString(" · "),
                                color = p.text3,
                                style = OpenAvfType.mono.copy(fontSize = 11.sp),
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }
                    if (!phone) {
                        SecondaryButton(
                            text = s["about_copy_build"],
                            icon = "copy",
                            small = true,
                            onClick = { actions.copyBuildInfo() },
                        )
                    }
                }
                Spacer(Modifier.height(14.dp))
                Text(
                    text = s["dlg_about_body"],
                    color = p.text2,
                    fontSize = 13.sp,
                    lineHeight = 19.sp,
                )
                if (phone) {
                    Spacer(Modifier.height(12.dp))
                    SecondaryButton(
                        text = s["about_copy_build"],
                        icon = "copy",
                        small = true,
                        onClick = { actions.copyBuildInfo() },
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
            }

            // Development & links card
            Card(Modifier.fillMaxWidth().widthIn(max = 760.dp)) {
                SectionLabel(s["about_dev_title"])
                Spacer(Modifier.height(8.dp))
                SettingRow(
                    title = s["about_author"],
                    icon = "shield",
                    trailing = {
                        Text("dt0-imsyu", color = p.text2, style = OpenAvfType.mono.copy(fontSize = 12.sp))
                    },
                )
                SettingRow(
                    title = s["about_github"],
                    icon = "link",
                    onClick = { actions.openUrl("https://github.com/dt0-imsyu/U-AVF") },
                    trailing = { Text("dt0-imsyu/U-AVF  ›", color = p.text2, style = OpenAvfType.mono.copy(fontSize = 12.sp)) },
                )
                SettingRow(
                    title = s["about_issues"],
                    icon = "chat",
                    onClick = { actions.openUrl("https://github.com/dt0-imsyu/U-AVF/issues") },
                    trailing = { Text("›", color = p.text2, fontSize = 15.sp) },
                )
                SettingRow(
                    title = s["about_releases"],
                    icon = "pkg",
                    onClick = { actions.openUrl("https://github.com/dt0-imsyu/U-AVF/releases") },
                    trailing = { Text("›", color = p.text2, fontSize = 15.sp) },
                )
                SettingRow(
                    title = s["about_thanks_title"],
                    icon = "check",
                    showDivider = false,
                    onClick = { actions.showThanks() },
                    trailing = { Text("›", color = p.text2, fontSize = 15.sp) },
                )
            }

            // Compact Open-Source components & licenses card
            Card(Modifier.fillMaxWidth().widthIn(max = 760.dp)) {
                SectionLabel(s["about_oss_title"])
                Spacer(Modifier.height(10.dp))
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    OSS_COMPONENTS.forEachIndexed { idx, comp ->
                        Row(
                            Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween,
                        ) {
                            Column(Modifier.weight(1f)) {
                                Text(comp.name, color = p.text, fontWeight = FontWeight.Medium, fontSize = 13.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                Text(comp.role, color = p.text3, fontSize = 11.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            }
                            Text(
                                comp.license,
                                color = p.text2,
                                style = OpenAvfType.mono.copy(fontSize = 11.sp),
                                modifier = Modifier
                                    .clip(RoundedCornerShape(50))
                                    .background(p.bg)
                                    .border(1.dp, p.border, RoundedCornerShape(50))
                                    .padding(horizontal = 9.dp, vertical = 3.dp),
                            )
                        }
                        if (idx < OSS_COMPONENTS.lastIndex) {
                            Box(Modifier.fillMaxWidth().height(1.dp).background(p.border))
                        }
                    }
                }
            }
        }
    }
}
