package com.example.winavf.compose

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Host-side tests for the pure Compose UI logic (no Android framework). */
class OpenAvfLogicTest {

    @Test fun sixLanguagesShareTheSameKeySet() {
        assertEquals(listOf("ru", "en", "es", "de", "zh", "ja"), StringsData.LANGS)
        assertEquals(6, StringsData.NAMES.size)
        val english = StringsData.MAP.getValue("en")
        assertTrue(english.size > 150)
        for (lang in StringsData.LANGS) {
            val map = StringsData.MAP.getValue(lang)
            assertEquals("key set differs for $lang", english.keys, map.keys)
            assertTrue("empty strings in $lang", map.values.none { it.isBlank() })
        }
    }

    @Test fun languageCodeMappingRoundTrips() {
        for ((index, code) in StringsData.LANGS.withIndex()) {
            assertEquals(code, StringsData.codeFor(index))
            assertEquals(index, StringsData.indexFor(code))
        }
        // Unknown codes fall back to English, never crash.
        assertEquals("en", StringsData.codeFor(99))
        assertEquals(1, StringsData.indexFor("xx"))
    }

    @Test fun stringsResolveEveryLanguageAndFallBackToEnglish() {
        for (lang in StringsData.LANGS) {
            val s = OpenAvfStrings(lang)
            assertEquals(StringsData.MAP.getValue(lang)["btn_launch"], s["btn_launch"])
            assertEquals("no_such_key", s["no_such_key"])
        }
        assertTrue(OpenAvfStrings("ru")["btn_launch"] != OpenAvfStrings("en")["btn_launch"])
        assertTrue(OpenAvfStrings("ja")["btn_launch"] != OpenAvfStrings("en")["btn_launch"])
        // Unknown language code falls back to English entries.
        assertEquals(StringsData.MAP.getValue("en")["btn_back"], OpenAvfStrings("kr")["btn_back"])
    }

    @Test fun diagnosticsHaveAll32ChecksInEightSections() {
        val expected = mapOf(
            "diag_perm" to listOf(2, 1),
            "diag_avf" to listOf(0, 26, 4, 3),
            "diag_uefi" to listOf(9, 10, 11, 12, 14, 15),
            "diag_guest" to listOf(5, 16, 6, 13, 7, 8, 17),
            "diag_gpu" to listOf(24, 29, 30, 31),
            "diag_desktop" to listOf(21, 22, 23, 25),
            "diag_audio" to listOf(27, 28),
            "diag_lifecycle" to listOf(18, 19, 20),
        )
        val all = expected.values.flatten().sorted()
        assertEquals((0..31).toList(), all)
        for (lang in StringsData.LANGS) {
            val map = StringsData.MAP.getValue(lang)
            for (key in expected.keys) assertTrue("$key missing in $lang", map.containsKey(key))
            for (i in 0..31) assertTrue("chk_$i missing in $lang", map.containsKey("chk_$i"))
        }
    }

    @Test fun stageTablesAreMonotonicAndFinishAt100() {
        for (stages in listOf(Stages.WINDOWS, Stages.UBUNTU, Stages.INSTALL)) {
            assertTrue(stages.isNotEmpty())
            var previous = 0
            for (stage in stages) {
                assertTrue("end must grow: ${stage.end}", stage.end > previous)
                previous = stage.end
            }
            assertEquals(100, stages.last().end)
        }
        assertEquals(Stages.WINDOWS, Stages.forOs(OsKind.WINDOWS))
        assertEquals(Stages.UBUNTU, Stages.forOs(OsKind.UBUNTU))
    }

    @Test fun ledMasksDrawTheThreeLogos() {
        assertEquals(1f, sampleShapeMask(LedShape.WINDOWS, 0.3f, 0.3f), 0f)
        assertEquals(0f, sampleShapeMask(LedShape.WINDOWS, 0.0f, 0.3f), 0f)
        assertEquals(0f, sampleShapeMask(LedShape.WINDOWS, 0.9f, 0.0f), 0f)
        assertEquals(0f, sampleShapeMask(LedShape.UBUNTU, 0f, 0f), 0f)
        var lit = 0
        var total = 0
        for (ix in -20..20) for (iy in -20..20) {
            val nx = ix / 20f
            val ny = iy / 20f
            total++
            if (sampleShapeMask(LedShape.UBUNTU, nx, ny) > 0f) lit++
        }
        assertTrue("ubuntu mask should cover part of the grid", lit in 20..(total / 2))
        assertEquals(1f, sampleShapeMask(LedShape.OPENAVF, 0f, 0f), 0f)
        assertFalse(sampleShapeMask(LedShape.OPENAVF, 0.5f, 0.5f) > 0f)
    }

    @Test fun pixelIconsAreWellFormed16pxGrids() {
        assertTrue(PixelIconData.RECTS.size >= 36)
        for (req in listOf("power", "restart", "stop", "gear", "iso", "ram", "gpu", "globe", "copy", "link", "edit")) {
            assertTrue("missing icon $req", PixelIconData.RECTS.containsKey(req))
        }
        for ((name, rects) in PixelIconData.RECTS) {
            assertTrue("$name has no rectangles", rects.isNotEmpty())
            for (r in rects) {
                assertEquals("$name rect arity", 4, r.size)
                assertTrue("$name x out of grid", r[0] >= 0f && r[0] + r[2] <= 16.01f)
                assertTrue("$name y out of grid", r[1] >= 0f && r[1] + r[3] <= 16.01f)
            }
        }
    }

    @Test fun dotFontGlyphsAre7x5() {
        assertTrue(DotFontData.GLYPHS.size >= 71)
        for (ch in listOf('Ж', 'Ф', 'Х', 'Ц', 'Ш', 'Щ', 'Э', 'Ю', 'J', 'Q', 'Z', '-')) {
            assertTrue("missing glyph $ch", DotFontData.GLYPHS.containsKey(ch))
        }
        for ((ch, rows) in DotFontData.GLYPHS) {
            assertEquals("glyph $ch rows", 7, rows.size)
            for (row in rows) {
                assertEquals("glyph $ch width", 5, row.length)
                assertTrue("glyph $ch bits", row.all { it == '0' || it == '1' })
            }
        }
    }

    @Test fun byteFormattingIsLocaleIndependent() {
        assertEquals("512 B", formatBytes(512))
        assertEquals("1.5 KiB", formatBytes(1536))
        assertEquals("2.0 MiB", formatBytes(2L * 1024 * 1024))
        assertEquals("1.0 GiB", formatBytes(1L shl 30))
    }

    @Test fun themePalettesKeepDesignTokens() {
        assertEquals(3, UiTheme.entries.size)
        assertEquals(androidx.compose.ui.graphics.Color(0xFF000000), OledPalette.bg)
        assertEquals(androidx.compose.ui.graphics.Color(0xFFD71921), OledPalette.accent)
        assertEquals(androidx.compose.ui.graphics.Color(0xFF4AC99B), OledPalette.ok)
        assertEquals(androidx.compose.ui.graphics.Color(0xFFD9A441), OledPalette.warn)
        assertTrue(LightPalette.isLight)
        assertFalse(OledPalette.isLight)
        assertFalse(GraphitePalette.isLight)
    }
}
