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
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

@Composable
fun AppSettingsView(
    state: AppUiState,
    actions: OpenAvfActions,
    phone: Boolean,
) {
    val s = strings()
    val p = LocalPalette.current
    val langNames = StringsData.LANGS.map { StringsData.NAMES[it] ?: it }
    val langIndex = StringsData.indexFor(state.language)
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
            DotHeading(text = s["dot_settings"], step = 3.2.dp, radius = 1.2.dp)
        }

        val diagSummary = if (state.diagPassed > 0 || state.diagObserved > 0) "${state.diagPassed}/${state.diagTotal}" else "—"
        Column(
            Modifier.fillMaxSize().verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            Card(Modifier.fillMaxWidth()) {
                SettingRow(
                    title = s["set_checks"],
                    icon = "check",
                    onClick = { actions.navigate(AppView.DIAGNOSTICS) },
                    trailing = { Text("$diagSummary  ›", color = p.text2, fontSize = 13.sp) },
                )
                SettingRow(
                    title = s["set_about"],
                    icon = "info",
                    onClick = { actions.showAbout() },
                    trailing = { Text("v${state.versionLabel}  ›", color = p.text2, fontSize = 13.sp) },
                )
                SettingRow(
                    title = s["set_contact"],
                    icon = "chat",
                    showDivider = false,
                    onClick = { actions.showContact() },
                    trailing = { Text("›", color = p.text2, fontSize = 15.sp) },
                )
            }

            Card(Modifier.fillMaxWidth()) {
                var verifyTick by remember { mutableIntStateOf(0) }
                var langTick by remember { mutableIntStateOf(0) }
                SettingRow(
                    title = s["set_verify"],
                    icon = "shield",
                    animateTrigger = verifyTick,
                    trailing = { SpringSwitch(state.verifyIso, { verifyTick++; actions.setVerifyIso(it) }) },
                )
                SettingRow(
                    title = s["set_privacy"],
                    icon = "lock",
                    onClick = { actions.showPrivacy() },
                    trailing = { Text("›", color = p.text2, fontSize = 15.sp) },
                )
                SettingRow(
                    title = s["set_lang"],
                    icon = "globe",
                    animateTrigger = langTick,
                    showDivider = false,
                    trailing = {
                        Dropdown(
                            options = langNames,
                            selected = langIndex,
                            onSelect = { langTick++; actions.setLanguage(StringsData.LANGS[it]) },
                            modifier = Modifier.width(180.dp),
                        )
                    },
                )
            }

            Card(Modifier.fillMaxWidth()) {
                Text(s["set_theme"], color = p.text2, fontWeight = FontWeight.SemiBold, fontSize = 13.sp)
                Spacer(Modifier.height(12.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp), modifier = Modifier.fillMaxWidth()) {
                    ThemeSwatch(UiTheme.OLED, state.theme == UiTheme.OLED, Modifier.weight(1f)) { actions.setTheme(UiTheme.OLED) }
                    ThemeSwatch(UiTheme.GRAPHITE, state.theme == UiTheme.GRAPHITE, Modifier.weight(1f)) { actions.setTheme(UiTheme.GRAPHITE) }
                    ThemeSwatch(UiTheme.LIGHT, state.theme == UiTheme.LIGHT, Modifier.weight(1f)) { actions.setTheme(UiTheme.LIGHT) }
                }
            }

            Card(Modifier.fillMaxWidth()) {
                Text(s["set_icon"], color = p.text2, fontWeight = FontWeight.SemiBold, fontSize = 13.sp)
                Spacer(Modifier.height(12.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp), modifier = Modifier.fillMaxWidth()) {
                    IconChoice("dark", s["icon_dark"], state.iconStyle == "dark", Modifier.weight(1f)) { actions.setIconStyle("dark") }
                    IconChoice("light", s["icon_light"], state.iconStyle == "light", Modifier.weight(1f)) { actions.setIconStyle("light") }
                    IconChoice("matrix", s["icon_matrix"], state.iconStyle == "matrix", Modifier.weight(1f)) { actions.setIconStyle("matrix") }
                }
            }
        }
    }
}

@Composable
private fun ThemeSwatch(theme: UiTheme, selected: Boolean, modifier: Modifier, onClick: () -> Unit) {
    val p = LocalPalette.current
    val s = strings()
    val shape = RoundedCornerShape(14.dp)
    val label = when (theme) {
        UiTheme.OLED -> s["theme_oled"]
        UiTheme.GRAPHITE -> s["theme_graphite"]
        UiTheme.LIGHT -> s["theme_light"]
    }
    Column(
        modifier
            .clip(shape)
            .background(if (selected) p.surface2 else p.bg)
            .border(1.dp, if (selected) p.borderStrong else p.border, shape)
            .pressClick(onClick, pressScale = 0.96f)
            .padding(vertical = 12.dp, horizontal = 8.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Box(
            Modifier
                .size(34.dp)
                .clip(CircleShape)
                .background(
                    when (theme) {
                        UiTheme.OLED -> Color(0xFF000000)
                        UiTheme.GRAPHITE -> Color(0xFF191C22)
                        UiTheme.LIGHT -> Color(0xFFF3F3F6)
                    }
                )
                .border(1.dp, p.borderStrong, CircleShape)
        )
        Text(label, color = if (selected) p.text else p.text2, fontSize = 12.sp, fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium)
    }
}

@Composable
private fun IconChoice(variant: String, label: String, selected: Boolean, modifier: Modifier, onClick: () -> Unit) {
    val p = LocalPalette.current
    val shape = RoundedCornerShape(14.dp)
    Column(
        modifier
            .clip(shape)
            .background(if (selected) p.surface2 else p.bg)
            .border(1.dp, if (selected) p.borderStrong else p.border, shape)
            .pressClick(onClick, pressScale = 0.96f)
            .padding(vertical = 12.dp, horizontal = 8.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        BrandMark(variant = variant, size = 48.dp)
        Text(label, color = if (selected) p.text else p.text2, fontSize = 12.sp, fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium)
    }
}
