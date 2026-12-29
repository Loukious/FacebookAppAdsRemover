package tn.loukious.facebookappadsremover.hooks

/**
 * Gives Facebook's dark greys a touch of the system's accent, as Material You
 * does with pages, cards and buttons. Android-free, so it can be tested.
 *
 * The tint comes from the accent and not from the system's own greys: those
 * can be plain black, for example on phones with a black system theme.
 *
 * Every grey keeps its lightness, so text on it stays as readable, and pages
 * and cards stay apart. Only dark greys: the light theme's surfaces are plain
 * white, which reaches the screen in too many ways that also draw text.
 */
internal object SurfaceTintRule {
    /** How much of the accent's shade a surface takes. */
    private const val SURFACE_SHARE = 0.40
    /** Buttons and input fields stand out more. */
    private const val BUTTON_SHARE = 0.60

    /** Facebook draws these as faint white over the page in the dark theme. */
    private val BUTTON_TOKENS = setOf(
        "SECONDARY_BUTTON_BACKGROUND", "SECONDARY_BUTTON_BACKGROUND_OPAQUE", "SECONDARY_BUTTON_BACKGROUND_FLOATING",
        "SECONDARY_ACTION_CHIP_BACKGROUND", "TEXT_INPUT_BAR_BACKGROUND", "UFI_TRAY_ICON_BUTTON_BACKGROUND",
    )
    /** The alpha Facebook gives its own tinted buttons in the dark theme. */
    private const val BUTTON_ALPHA = 0x33
    private const val TONE_80 = 4

    /** A colour the scheme resolved for [tokenName]; [palette] holds the 13 accent shades. */
    fun resolver(color: Int, tokenName: String?, palette: IntArray?): Int {
        if (palette == null || palette.size != AccentColorRule.TONES.size) return color
        if (tokenName !in BUTTON_TOKENS) return surface(color, palette)
        val alpha = color ushr 24
        return when {
            isDarkGrey(color) -> mix(color, palette, BUTTON_SHARE)
            alpha in 1..BUTTON_ALPHA && (color and 0xFFFFFF) == 0xFFFFFF ->
                (BUTTON_ALPHA shl 24) or (palette[TONE_80] and 0xFFFFFF)
            else -> color
        }
    }

    /** Any colour on its way to the screen. */
    fun surface(color: Int, palette: IntArray?): Int =
        if (palette == null || palette.size != AccentColorRule.TONES.size || !isDarkGrey(color)) color
        else mix(color, palette, SURFACE_SHARE)

    /**
     * Facebook's dark surfaces, #101011 to #46484B. Blacker is text or the
     * space around photos. A grey that already has a tint is no longer one.
     */
    fun isDarkGrey(color: Int): Boolean {
        if ((color ushr 24) != 0xFF) return false
        val r = (color ushr 16) and 0xFF
        val g = (color ushr 8) and 0xFF
        val b = color and 0xFF
        val high = maxOf(r, g, b)
        return high in 0x10..0x4B && high - minOf(r, g, b) <= 5
    }

    private fun mix(color: Int, palette: IntArray, share: Double): Int {
        val shade = shadeAt(AccentColorRule.lightness(color), palette)
        fun channel(shift: Int): Int {
            val from = (color ushr shift) and 0xFF
            return Math.round(from + (shade[(16 - shift) / 8] - from) * share).toInt().coerceIn(0, 255) shl shift
        }
        return (color and 0xFF000000.toInt()) or channel(16) or channel(8) or channel(0)
    }

    /** The accent at exactly this lightness, between its two nearest shades. */
    private fun shadeAt(tone: Double, palette: IntArray): DoubleArray {
        val tones = AccentColorRule.TONES
        val below = tones.indexOfFirst { it <= tone }.coerceAtLeast(1)
        val part = ((tone - tones[below]) / (tones[below - 1] - tones[below])).coerceIn(0.0, 1.0)
        return DoubleArray(3) { i ->
            val shift = 16 - i * 8
            val dark = (palette[below] ushr shift) and 0xFF
            val light = (palette[below - 1] ushr shift) and 0xFF
            dark + (light - dark) * part
        }
    }
}
