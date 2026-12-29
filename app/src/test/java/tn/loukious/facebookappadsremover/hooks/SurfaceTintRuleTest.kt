package tn.loukious.facebookappadsremover.hooks

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs

class SurfaceTintRuleTest {
    private fun c(rgb: Int) = 0xFF000000.toInt() or rgb
    /** A light blue accent, lightest shade first. */
    private val palette = intArrayOf(
        c(0xFFFFFF), c(0xFCFCFF), c(0xE8F2FF), c(0xCDE5FF), c(0x95CCFF), c(0x72B1E8), c(0x5696CC),
        c(0x397CB0), c(0x156397), c(0x004A75), c(0x003352), c(0x001D32), c(0x000000),
    )
    private val surfaces = listOf(0x101011, 0x1C1C1D, 0x252728, 0x333334, 0x3B3C3E, 0x46484B).map(::c)

    @Test fun surfacesAreTintedAtTheirOwnLightness() {
        for (grey in surfaces) {
            val out = SurfaceTintRule.surface(grey, palette)
            assertTrue("%08X".format(out), (out and 0xFF) - ((out ushr 16) and 0xFF) >= 6)
            assertTrue("%08X".format(out), abs(AccentColorRule.lightness(out) - AccentColorRule.lightness(grey)) < 1.5)
        }
    }

    @Test fun pagesCardsAndPopoversStayApart() {
        val tones = surfaces.map { AccentColorRule.lightness(SurfaceTintRule.surface(it, palette)) }
        assertEquals(tones.sorted(), tones)
        assertEquals(tones.size, tones.toSet().size)
    }

    @Test fun aTintedSurfaceIsNotTintedAgain() {
        for (grey in surfaces) {
            val once = SurfaceTintRule.surface(grey, palette)
            assertEquals("%08X".format(once), once, SurfaceTintRule.surface(once, palette))
        }
    }

    @Test fun textBlackMediaAndColoursStay() {
        for (color in listOf(c(0x000000), c(0x080809), c(0xFFFFFF), c(0xE2E5E9), c(0x65686C), c(0x152B14), 0x99252728.toInt()))
            assertEquals(color, SurfaceTintRule.surface(color, palette))
    }

    @Test fun greyButtonsTakeTheAccentAlsoWithAmoled() {
        val button = AmoledColorRule.resolver(0x19FFFFFF, "SECONDARY_BUTTON_BACKGROUND")
        assertEquals(0x3395CCFF, SurfaceTintRule.resolver(button, "SECONDARY_BUTTON_BACKGROUND", palette))
        assertEquals(0x19FFFFFF, SurfaceTintRule.resolver(0x19FFFFFF, "DIVIDER", palette))
        assertEquals(c(0xE2E5E9), SurfaceTintRule.resolver(c(0xE2E5E9), "SECONDARY_BUTTON_BACKGROUND", palette))
        val page = AmoledColorRule.resolver(c(0x252728), "SURFACE_BACKGROUND")
        assertEquals(AmoledColorRule.BLACK, SurfaceTintRule.resolver(page, "SURFACE_BACKGROUND", palette))
    }

    @Test fun withoutAPaletteNothingChanges() {
        assertFalse(surfaces.any { SurfaceTintRule.surface(it, null) != it })
        assertEquals(0x19FFFFFF, SurfaceTintRule.resolver(0x19FFFFFF, "SECONDARY_BUTTON_BACKGROUND", null))
    }
}
