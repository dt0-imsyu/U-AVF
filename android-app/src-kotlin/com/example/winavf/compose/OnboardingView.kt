package com.example.winavf.compose

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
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
import androidx.compose.foundation.shape.CircleShape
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
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/**
 * First-launch onboarding wizard:
 *  Step 0: Welcome (OpenAVF emblem + language selector + "Start setup")
 *  Step 1: AVF Permissions via Shizuku (1 tap) + subtle "Set up via ADB" fallback link
 *  Step 2: Run device diagnostics or Skip
 */
@Composable
fun OnboardingView(
    state: AppUiState,
    actions: OpenAvfActions,
    phone: Boolean,
) {
    val p = LocalPalette.current
    val cardShape = RoundedCornerShape(24.dp)

    Box(Modifier.fillMaxSize().background(p.surface)) {
        // Fullscreen bright LED matrix backdrop matching HomeView
        LedMatrix(
            shape = LedShape.OPENAVF,
            mode = LedMode.AMBIENT,
            progress = 0f,
            logoScale = 0.54f,
            modifier = Modifier.fillMaxSize(),
        )

        Box(
            Modifier
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = if (phone) 16.dp else 32.dp, vertical = if (phone) 20.dp else 32.dp),
            contentAlignment = Alignment.Center,
        ) {
            Column(
                Modifier
                    .widthIn(max = 620.dp)
                    .fillMaxWidth()
                    .clip(cardShape)
                    .background(if (p.isLight) p.surface.copy(alpha = 0.90f) else p.bg.copy(alpha = 0.80f))
                    .border(1.dp, p.borderStrong, cardShape)
                    .padding(horizontal = if (phone) 20.dp else 28.dp, vertical = if (phone) 22.dp else 28.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                // Step progress dots
                Row(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier.padding(bottom = 20.dp),
                ) {
                    repeat(3) { idx ->
                        val active = idx == state.onboardingStep
                        val passed = idx < state.onboardingStep
                        Box(
                            Modifier
                                .size(width = if (active) 24.dp else 7.dp, height = 7.dp)
                                .clip(RoundedCornerShape(50))
                                .background(
                                    when {
                                        active -> p.text
                                        passed -> p.ok
                                        else -> p.borderStrong
                                    }
                                )
                        )
                    }
                }

                AnimatedContent(
                    targetState = state.onboardingStep,
                    transitionSpec = {
                        val dir = if (targetState >= initialState) 1 else -1
                        (fadeIn(tween(240)) + slideInHorizontally(tween(280)) { dir * it / 8 }) togetherWith
                            (fadeOut(tween(160)) + slideOutHorizontally(tween(200)) { -dir * it / 10 })
                    },
                    label = "onboarding-step",
                ) { step ->
                    when (step) {
                        0 -> WelcomeStep(state, actions)
                        1 -> PermissionsStep(state, actions)
                        else -> DiagnosticsPromptStep(state, actions)
                    }
                }
            }
        }
    }
}

@Composable
private fun WelcomeStep(state: AppUiState, actions: OpenAvfActions) {
    val p = LocalPalette.current
    val s = strings()
    Column(
        Modifier.fillMaxWidth(),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Box(
            Modifier
                .clip(RoundedCornerShape(20.dp))
                .background(p.surface.copy(alpha = 0.85f))
                .border(1.dp, p.borderStrong, RoundedCornerShape(20.dp))
                .padding(14.dp),
            contentAlignment = Alignment.Center,
        ) {
            BrandMark(size = 48.dp)
        }
        Spacer(Modifier.height(16.dp))
        DotHeading(text = "OPENAVF", step = 3.2.dp, radius = 1.25.dp, color = p.text)
        Spacer(Modifier.height(10.dp))
        Text(
            text = s["onb_welcome_sub"],
            color = p.text2,
            fontSize = 13.sp,
            lineHeight = 19.sp,
            textAlign = TextAlign.Center,
            modifier = Modifier.padding(horizontal = 8.dp),
        )

        Spacer(Modifier.height(22.dp))
        FieldLabel(icon = "globe", text = s["set_lang"], modifier = Modifier.align(Alignment.Start))
        Spacer(Modifier.height(10.dp))

        // Clean 2-row x 3-col language selector pills
        val rows = StringsData.LANGS.chunked(3)
        Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            rows.forEach { rowLangs ->
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    rowLangs.forEach { code ->
                        val selected = state.language == code
                        val name = StringsData.NAMES[code] ?: code
                        val pillShape = RoundedCornerShape(12.dp)
                        Box(
                            Modifier
                                .weight(1f)
                                .clip(pillShape)
                                .background(if (selected) p.pillBg else p.surface.copy(alpha = 0.78f))
                                .border(1.dp, if (selected) p.pillBg else p.borderStrong, pillShape)
                                .pressClick({ actions.setLanguage(code) }, pressScale = 0.96f)
                                .padding(vertical = 10.dp, horizontal = 6.dp),
                            contentAlignment = Alignment.Center,
                        ) {
                            Text(
                                text = name,
                                color = if (selected) p.pillText else p.text2,
                                fontSize = 12.sp,
                                fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }
                }
            }
        }

        Spacer(Modifier.height(24.dp))
        PrimaryButton(
            text = s["onb_start"],
            icon = "play",
            onClick = { actions.onboardingNext() },
            modifier = Modifier.fillMaxWidth(),
        )
    }
}

@Composable
private fun PermissionsStep(state: AppUiState, actions: OpenAvfActions) {
    val p = LocalPalette.current
    val s = strings()
    var showAdb by remember { mutableStateOf(false) }
    var shieldTick by remember { mutableIntStateOf(0) }

    val shizukuDot = when (state.shizukuStatus) {
        "READY", "GRANTED" -> p.ok
        "NEEDS_AUTH", "NOT_RUNNING" -> p.warn
        else -> p.text3
    }
    val shizukuText = when (state.shizukuStatus) {
        "GRANTED" -> s["onb_perm_granted_note"]
        "READY" -> s["shizuku_status_ready"]
        "NEEDS_AUTH" -> s["shizuku_status_auth"]
        "NOT_RUNNING" -> s["shizuku_status_stopped"]
        else -> s["shizuku_status_missing"]
    }

    Column(
        Modifier.fillMaxWidth(),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.Start) {
            BackButton(s["btn_back"], {
                if (showAdb) showAdb = false else actions.onboardingBack()
            })
        }
        Spacer(Modifier.height(10.dp))

        Box(
            Modifier
                .size(54.dp)
                .clip(CircleShape)
                .background(if (state.permissionsGranted) p.okSoft else p.surface.copy(alpha = 0.85f))
                .border(1.dp, if (state.permissionsGranted) p.ok else p.borderStrong, CircleShape),
            contentAlignment = Alignment.Center,
        ) {
            AnimatedPixelIcon(
                name = if (state.permissionsGranted) "check" else "shield",
                trigger = shieldTick,
                tint = if (state.permissionsGranted) p.ok else p.text,
                size = 24.dp,
            )
        }
        Spacer(Modifier.height(14.dp))
        Text(
            text = s["onb_perm_title"],
            color = p.text,
            fontWeight = FontWeight.SemiBold,
            fontSize = 18.sp,
            textAlign = TextAlign.Center,
        )
        Spacer(Modifier.height(6.dp))
        Text(
            text = if (showAdb) s["onb_adb_sub"] else s["onb_perm_sub"],
            color = p.text2,
            fontSize = 13.sp,
            lineHeight = 19.sp,
            textAlign = TextAlign.Center,
        )
        Spacer(Modifier.height(18.dp))

        if (state.permissionsGranted) {
            Row(
                Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(14.dp))
                    .background(p.okSoft)
                    .border(1.dp, p.ok.copy(alpha = 0.4f), RoundedCornerShape(14.dp))
                    .padding(horizontal = 14.dp, vertical = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                StatusDot(p.ok, size = 8.dp, glow = true)
                Text(s["onb_perm_granted_note"], color = p.ok, fontSize = 13.sp, fontWeight = FontWeight.Medium)
            }
            Spacer(Modifier.height(20.dp))
            PrimaryButton(
                text = s["onb_continue"],
                icon = "play",
                onClick = { actions.onboardingNext() },
                modifier = Modifier.fillMaxWidth(),
            )
        } else if (!showAdb) {
            Row(
                Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(14.dp))
                    .background(p.surface.copy(alpha = 0.80f))
                    .border(1.dp, p.borderStrong, RoundedCornerShape(14.dp))
                    .padding(horizontal = 14.dp, vertical = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                StatusDot(shizukuDot, size = 8.dp, glow = true)
                Text(shizukuText, color = p.text2, fontSize = 12.sp, lineHeight = 17.sp, modifier = Modifier.weight(1f))
            }
            Spacer(Modifier.height(18.dp))
            val (ctaText, ctaIcon, ctaAction) = when (state.shizukuStatus) {
                "NOT_INSTALLED" -> Triple(s["shizuku_install_btn"], "link") { actions.openOrInstallShizuku() }
                "NOT_RUNNING" -> Triple(s["shizuku_open_btn"], "play") { actions.openOrInstallShizuku() }
                else -> Triple(s["shizuku_grant_btn"], "shield") { actions.grantAvfViaShizuku() }
            }
            PrimaryButton(
                text = ctaText,
                icon = ctaIcon,
                onClick = {
                    shieldTick++
                    ctaAction()
                },
                modifier = Modifier.fillMaxWidth(),
            )
            Spacer(Modifier.height(14.dp))
            // Subtle "Forgot password?"-style fallback link for manual ADB setup
            Text(
                text = s["onb_adb_link"],
                color = p.text3,
                fontSize = 12.sp,
                fontWeight = FontWeight.Medium,
                modifier = Modifier
                    .clip(RoundedCornerShape(50))
                    .pressClick({ showAdb = true }, pressScale = 0.96f)
                    .padding(horizontal = 14.dp, vertical = 7.dp),
            )
        } else {
            // ADB fallback panel
            Box(
                Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(14.dp))
                    .background(p.surface.copy(alpha = 0.88f))
                    .border(1.dp, p.borderStrong, RoundedCornerShape(14.dp))
                    .padding(14.dp),
            ) {
                Text(
                    text = state.adbGrantCommands,
                    color = p.text,
                    style = OpenAvfType.mono.copy(fontSize = 11.sp),
                    lineHeight = 17.sp,
                )
            }
            Spacer(Modifier.height(14.dp))
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                SecondaryButton(
                    text = s["btn_copy_adb"],
                    icon = "copy",
                    onClick = { actions.copyAdbPermissions() },
                    modifier = Modifier.weight(1f),
                )
                PrimaryButton(
                    text = s["onb_check_perms"],
                    icon = "check",
                    onClick = {
                        shieldTick++
                        actions.onboardingRecheckPermissions()
                    },
                    modifier = Modifier.weight(1f),
                )
            }
            Spacer(Modifier.height(14.dp))
            Text(
                text = s["onb_back_shizuku"],
                color = p.text3,
                fontSize = 12.sp,
                fontWeight = FontWeight.Medium,
                modifier = Modifier
                    .clip(RoundedCornerShape(50))
                    .pressClick({ showAdb = false }, pressScale = 0.96f)
                    .padding(horizontal = 14.dp, vertical = 7.dp),
            )
        }
    }
}

@Composable
private fun DiagnosticsPromptStep(state: AppUiState, actions: OpenAvfActions) {
    val p = LocalPalette.current
    val s = strings()
    Column(
        Modifier.fillMaxWidth(),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Box(
            Modifier
                .size(58.dp)
                .clip(CircleShape)
                .background(p.okSoft)
                .border(1.dp, p.ok, CircleShape),
            contentAlignment = Alignment.Center,
        ) {
            PixelIcon("check", tint = p.ok, size = 26.dp)
        }
        Spacer(Modifier.height(16.dp))
        Text(
            text = s["onb_ready_title"],
            color = p.text,
            fontWeight = FontWeight.SemiBold,
            fontSize = 19.sp,
            textAlign = TextAlign.Center,
        )
        Spacer(Modifier.height(8.dp))
        Text(
            text = s["onb_diag_sub"],
            color = p.text2,
            fontSize = 13.sp,
            lineHeight = 20.sp,
            textAlign = TextAlign.Center,
            modifier = Modifier.padding(horizontal = 6.dp),
        )
        Spacer(Modifier.height(24.dp))
        PrimaryButton(
            text = s["onb_run_diag"],
            icon = "play",
            onClick = { actions.onboardingRunDiagnostics() },
            modifier = Modifier.fillMaxWidth(),
        )
        Spacer(Modifier.height(12.dp))
        Text(
            text = s["onb_skip"],
            color = p.text3,
            fontSize = 13.sp,
            fontWeight = FontWeight.Medium,
            modifier = Modifier
                .clip(RoundedCornerShape(50))
                .pressClick({ actions.onboardingSkip() }, pressScale = 0.96f)
                .padding(horizontal = 18.dp, vertical = 8.dp),
        )
    }
}
