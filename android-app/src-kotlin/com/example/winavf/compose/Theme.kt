package com.example.winavf.compose

import androidx.compose.runtime.Composable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp

/** Nothing OS 3.0 themes from the OpenAVF design. */
enum class UiTheme(val key: String) { OLED("oled"), GRAPHITE("graphite"), LIGHT("light") }

data class Palette(
    val bg: Color,
    val sidebar: Color,
    val surface: Color,
    val surface2: Color,
    val surfaceHover: Color,
    val border: Color,
    val borderStrong: Color,
    val text: Color,
    val text2: Color,
    val text3: Color,
    val accent: Color,
    val accentSoft: Color,
    val ok: Color,
    val okSoft: Color,
    val warn: Color,
    val warnSoft: Color,
    val pillBg: Color,
    val pillText: Color,
    val dotOff: Color,
    val isLight: Boolean,
)

val OledPalette = Palette(
    bg = Color(0xFF000000),
    sidebar = Color(0xFF09090B),
    surface = Color(0xFF101013),
    surface2 = Color(0xFF17171C),
    surfaceHover = Color(0xFF1E1E24),
    border = Color(0xFF222228),
    borderStrong = Color(0xFF32323B),
    text = Color(0xFFF5F5F7),
    text2 = Color(0xFF9A9AA6),
    text3 = Color(0xFF5B5B67),
    accent = Color(0xFFD71921),
    accentSoft = Color(0x24D71921),
    ok = Color(0xFF4AC99B),
    okSoft = Color(0x1F4AC99B),
    warn = Color(0xFFD9A441),
    warnSoft = Color(0x21D9A441),
    pillBg = Color(0xFFF5F5F7),
    pillText = Color(0xFF09090B),
    dotOff = Color(0x0BFFFFFF),
    isLight = false,
)

val GraphitePalette = Palette(
    bg = Color(0xFF0D0E12),
    sidebar = Color(0xFF13151B),
    surface = Color(0xFF181B22),
    surface2 = Color(0xFF20242D),
    surfaceHover = Color(0xFF272C37),
    border = Color(0xFF2B303C),
    borderStrong = Color(0xFF3C4353),
    text = Color(0xFFF5F5F7),
    text2 = Color(0xFF9A9AA6),
    text3 = Color(0xFF667085),
    accent = Color(0xFFD71921),
    accentSoft = Color(0x24D71921),
    ok = Color(0xFF4AC99B),
    okSoft = Color(0x1F4AC99B),
    warn = Color(0xFFD9A441),
    warnSoft = Color(0x21D9A441),
    pillBg = Color(0xFFF5F5F7),
    pillText = Color(0xFF09090B),
    dotOff = Color(0x0EFFFFFF),
    isLight = false,
)

val LightPalette = Palette(
    bg = Color(0xFFF3F3F6),
    sidebar = Color(0xFFEAEAEF),
    surface = Color(0xFFFFFFFF),
    surface2 = Color(0xFFEFEFF4),
    surfaceHover = Color(0xFFE5E5EC),
    border = Color(0xFFDCDCE4),
    borderStrong = Color(0xFFC2C2CE),
    text = Color(0xFF0C0C0F),
    text2 = Color(0xFF575765),
    text3 = Color(0xFF8D8D9B),
    accent = Color(0xFFD71921),
    accentSoft = Color(0x24D71921),
    ok = Color(0xFF259B72),
    okSoft = Color(0x1F259B72),
    warn = Color(0xFFB88323),
    warnSoft = Color(0x21B88323),
    pillBg = Color(0xFF0C0C0F),
    pillText = Color(0xFFFFFFFF),
    dotOff = Color(0x130C0C0F),
    isLight = true,
)

fun paletteFor(theme: UiTheme): Palette = when (theme) {
    UiTheme.OLED -> OledPalette
    UiTheme.GRAPHITE -> GraphitePalette
    UiTheme.LIGHT -> LightPalette
}

val LocalPalette = staticCompositionLocalOf { OledPalette }

/** Runtime strings for the six application languages (see StringsData). */
class OpenAvfStrings(val lang: String) {
    private val primary: Map<String, String> = StringsData.MAP[lang] ?: StringsData.MAP.getValue("en")
    private val fallback: Map<String, String> = StringsData.MAP.getValue("en")
    operator fun get(key: String): String = primary[key] ?: fallback[key] ?: key
}

val LocalStrings = staticCompositionLocalOf { OpenAvfStrings("en") }

@Composable
fun strings(): OpenAvfStrings = LocalStrings.current

@Composable
fun t(key: String): String = LocalStrings.current[key]

object OpenAvfFonts {
    val Sans = FontFamily.SansSerif
    val Mono = FontFamily.Monospace
}

object OpenAvfType {
    val heading = TextStyle(fontFamily = OpenAvfFonts.Sans, fontWeight = FontWeight.SemiBold, fontSize = 16.sp, letterSpacing = (-0.2).sp)
    val body = TextStyle(fontFamily = OpenAvfFonts.Sans, fontWeight = FontWeight.Normal, fontSize = 14.sp)
    val label = TextStyle(fontFamily = OpenAvfFonts.Sans, fontWeight = FontWeight.Medium, fontSize = 13.sp)
    val mono = TextStyle(fontFamily = OpenAvfFonts.Mono, fontSize = 11.sp)
    val monoSmall = TextStyle(fontFamily = OpenAvfFonts.Mono, fontSize = 10.sp, letterSpacing = 1.1.sp)
    val value = TextStyle(fontFamily = OpenAvfFonts.Sans, fontWeight = FontWeight.SemiBold, fontSize = 14.sp)
    val big = TextStyle(fontFamily = OpenAvfFonts.Sans, fontWeight = FontWeight.SemiBold, fontSize = 24.sp, letterSpacing = (-0.5).sp)
}
