package talq.app.theme

import androidx.compose.runtime.Immutable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.isSpecified
import androidx.compose.ui.graphics.luminance

/**
 * TalQ's palette, ported from TalQ for desktop's design system (same author, Apache-2.0:
 * github.com/kalinbogatzevski/talq-desktop, src/painter/PainterTheme.cpp).
 * Four themes as on desktop: Ember, Warm and Vivid (dark) and Paper (light); following the
 * phone picks Vivid or Paper. Warm grounds, one teal signal, no cool grays. The base colours are
 * desktop's verbatim; Ember's and Warm's derived ones (accent as text, the soft chip tint, the
 * author inks) were computed with desktop's contrast rules and checked to clear 4.5:1 wherever
 * Vivid does.
 * Every pair that carries text was tuned for WCAG AA on desktop; keep the values together.
 */
@Immutable
data class TalqColors(
    val isLight: Boolean,
    // Grounds: each step up the ladder is a lighter, warmer tint.
    val bgPrimary: Color,
    val bgSidebar: Color,
    val bgSecondary: Color,
    val bgSurface: Color,
    val bgSelected: Color,
    val bgHover: Color,
    val bgMessageOwn: Color,
    val divider: Color,
    // Ink
    val textPrimary: Color,
    val textSecondary: Color,
    /** Timestamps, system messages, muted labels. */
    val textMuted: Color,
    // The one signal
    val accent: Color,
    /** Ink on an accent fill (icons, the send button). For text on a fill, use [inkOn]. */
    val controlInk: Color,
    /** The accent when it is painted as text (corrected for contrast on the light theme). */
    val accentText: Color,
    /** Calm accent tint behind a selected chip, and the ink that reads on it. */
    val accentSoft: Color,
    val accentSoftInk: Color,
    // Semantic
    val amber: Color,
    val online: Color,
    /**
     * Shift status "out of office": a light blue, apart from on shift (green), break (amber) and off shift (muted ink).
     * Drawn as a mark AND as text (the status line), so it clears 4.5:1 as text on every ground of its theme: the
     * three dark themes share one value (6.4:1 or better), Paper takes a deeper blue of the same hue (4.7:1 on its
     * worst ground; no light blue reaches 4.5:1 on cream). Desktop's `PainterTheme::outOfOffice`, same values.
     */
    val outOfOffice: Color,
    val danger: Color,
    /**
     * The grey fill of a muted count (a muted chat, a topic on "never"), with [inkOn] on it (4.7:1 or
     * better). It is seen on every ground it is drawn on (1.9:1 or better) and stands apart from the
     * accent, amber and danger counts by lightness too, not by hue alone (2.1:1 or better).
     */
    val mutedFill: Color,
    // Rich text
    val mention: Color,
    val link: Color,
    val codeBg: Color,
    /** Author identity hues, as text on [bgPrimary]. */
    val authorInks: List<Color>,
    /**
     * The ink on an accent fill when an organisation's colour replaced the accent (organisation mode,
     * 0.11.0): [inkOn] of that colour. Unspecified in the four palettes, which keep [controlInk].
     */
    val accentInk: Color = Color.Unspecified,
) {
    /** The ink for icons and text on an [accent] fill: the palette's [controlInk], or the organisation colour's readable one. */
    val onAccent: Color get() = if (accentInk.isSpecified) accentInk else controlInk

    /**
     * The fill behind `inline code` in running text: the ink itself, faint, so it sits on both
     * bubble fills (a peer's and your own) in every theme. [codeBg] stays for fenced blocks; as an
     * inline fill it was a near-black hole on the dark themes. Decided difference from desktop,
     * which paints [codeBg] behind both.
     */
    val codeSpan: Color get() = textPrimary.copy(alpha = if (isLight) 0.07f else 0.10f)

    /**
     * The fill of an unread count: [accentText], the accent deepened for the light theme (the same
     * as [accent] on the dark ones), so its light [inkOn] ink reads (6.4:1 on Paper). The plain
     * Paper teal forced dark digits, which the owner found hard to read.
     */
    val countFill: Color get() = accentText

    /** Stable identity colour for a name or id. */
    fun authorInk(key: String): Color = authorInks[(key.hashCode() and 0x7fffffff) % authorInks.size]

    /**
     * The ink for text on [fill]: [controlInk] or [textPrimary], whichever contrasts more (TalQ for
     * desktop's PainterTheme::inkOn). Use it for every badge on an accent, danger or amber fill:
     * [controlInk] is tuned for the dark themes' accent, and on Paper's teal it is about 3.7:1, under
     * AA; [textPrimary] is 4.8:1 there. Every theme's accent, danger and amber clear 4.5:1 this way.
     */
    fun inkOn(fill: Color): Color =
        if (contrast(fill, controlInk) >= contrast(fill, textPrimary)) controlInk else textPrimary
}

/** WCAG contrast ratio of two opaque colours. */
private fun contrast(a: Color, b: Color): Float {
    val la = a.luminance()
    val lb = b.luminance()
    return (maxOf(la, lb) + 0.05f) / (minOf(la, lb) + 0.05f)
}

/** Avatar disc fills (white initials go on top). Shared by both themes. */
val AvatarFills = listOf(
    Color(0xFF0D9488), Color(0xFFC25A4B), Color(0xFFB8741F), Color(0xFF3E9A4B),
    Color(0xFF7C5FC0), Color(0xFFC75A90), Color(0xFF2F8FA1), Color(0xFF3F7FB3),
)

// KEEP IN STEP: the grounds, inks and accent tokens of the four palettes below are copied into
// talq.core.org.THEME_GROUNDS (shared/.../org/OrgColors.kt), which fits an organisation's colour to
// each theme for the phone and reports it in the owner's issuing tool. Change both together.
val VividColors = TalqColors(
    isLight = false,
    bgPrimary = Color(0xFF271D12),
    bgSidebar = Color(0xFF211810),
    bgSecondary = Color(0xFF312517),
    bgSurface = Color(0xFF3D2E1B),
    bgSelected = Color(0xFF46341D),
    bgHover = Color(0xFF342711),
    bgMessageOwn = Color(0xFF133630),
    divider = Color(0xFF4B3A23),
    textPrimary = Color(0xFFFCF5E7),
    textSecondary = Color(0xFFC8B89A),
    textMuted = Color(0xFFAFA38A),
    accent = Color(0xFF21E3C8),
    controlInk = Color(0xFF06201C),
    accentText = Color(0xFF21E3C8),
    accentSoft = Color(0xFF2E473A),
    accentSoftInk = Color(0xFF21E3C8),
    amber = Color(0xFFFFB84A),
    online = Color(0xFF66DD76),
    outOfOffice = Color(0xFF7CC8F2),
    danger = Color(0xFFFF9163),
    mutedFill = Color(0xFF746C60),
    mention = Color(0xFF14B8A6),
    link = Color(0xFF62A3D1),
    codeBg = Color(0xFF19120A),
    authorInks = listOf(
        Color(0xFF21E3C8), Color(0xFFE07060), Color(0xFFF0A050), Color(0xFF5EC76A),
        Color(0xFFA98CDD), Color(0xFFE87AAE), Color(0xFF50B8C8), Color(0xFF5A9ECF),
    ),
)

val EmberColors = TalqColors(
    isLight = false,
    bgPrimary = Color(0xFF221C16),
    bgSidebar = Color(0xFF1D1813),
    bgSecondary = Color(0xFF281F18),
    bgSurface = Color(0xFF322820),
    bgSelected = Color(0xFF382C1F),
    bgHover = Color(0xFF2B221A),
    bgMessageOwn = Color(0xFF18312D),
    divider = Color(0xFF3A3027),
    textPrimary = Color(0xFFF6F1E8),
    textSecondary = Color(0xFFB4AB9C),
    textMuted = Color(0xFFA1988B),
    accent = Color(0xFF1AC2AF),
    controlInk = Color(0xFF0E1817),
    accentText = Color(0xFF1AC2AF),
    accentSoft = Color(0xFF253C33),
    accentSoftInk = Color(0xFF1AC2AF),
    amber = Color(0xFFF3A948),
    online = Color(0xFF5FCE72),
    outOfOffice = Color(0xFF7CC8F2),
    danger = Color(0xFFEC8A64),
    mutedFill = Color(0xFF6E675E),
    mention = Color(0xFF14B8A6),
    link = Color(0xFF62A3D1),
    codeBg = Color(0xFF16110D),
    authorInks = listOf(
        Color(0xFF1AC2AF), Color(0xFFE27868), Color(0xFFF0A050), Color(0xFF5EC76A),
        Color(0xFFA488D8), Color(0xFFE87AAE), Color(0xFF50B8C8), Color(0xFF5A9ECF),
    ),
)

val WarmColors = TalqColors(
    isLight = false,
    bgPrimary = Color(0xFF241D15),
    bgSidebar = Color(0xFF1F1812),
    bgSecondary = Color(0xFF2C2318),
    bgSurface = Color(0xFF382C1D),
    bgSelected = Color(0xFF3F311E),
    bgHover = Color(0xFF2E2418),
    bgMessageOwn = Color(0xFF17332D),
    divider = Color(0xFF43372A),
    textPrimary = Color(0xFFF7F1E6),
    textSecondary = Color(0xFFBCAE99),
    textMuted = Color(0xFFA99E8B),
    accent = Color(0xFF1ECDB6),
    controlInk = Color(0xFF0E1817),
    accentText = Color(0xFF1ECDB6),
    accentSoft = Color(0xFF294134),
    accentSoftInk = Color(0xFF1ECDB6),
    amber = Color(0xFFF6AD3E),
    online = Color(0xFF61D36F),
    outOfOffice = Color(0xFF7CC8F2),
    danger = Color(0xFFF08A62),
    mutedFill = Color(0xFF70695D),
    mention = Color(0xFF14B8A6),
    link = Color(0xFF62A3D1),
    codeBg = Color(0xFF17120C),
    authorInks = listOf(
        Color(0xFF1ECDB6), Color(0xFFE47F71), Color(0xFFF0A050), Color(0xFF5EC76A),
        Color(0xFFAA8FDB), Color(0xFFE87AAE), Color(0xFF50B8C8), Color(0xFF62A3D2),
    ),
)

val PaperColors = TalqColors(
    isLight = true,
    bgPrimary = Color(0xFFFBF6ED),
    bgSidebar = Color(0xFFF3EDDF),
    bgSecondary = Color(0xFFEFE8D8),
    bgSurface = Color(0xFFFFFDF5),
    bgSelected = Color(0xFFE9E0CD),
    bgHover = Color(0xFFEFE8D8),
    bgMessageOwn = Color(0xFFD7ECE6),
    divider = Color(0xFFE1D8C4),
    textPrimary = Color(0xFF1A1613),
    textSecondary = Color(0xFF5F5A52),
    textMuted = Color(0xFF666055),
    accent = Color(0xFF0D9488),
    controlInk = Color(0xFFFFFDF5),
    accentText = Color(0xFF0C6A5F),
    accentSoft = Color(0xFFC6D9CA),
    accentSoftInk = Color(0xFF0A574E),
    amber = Color(0xFF855615),
    online = Color(0xFF296D33),
    outOfOffice = Color(0xFF17669A),
    danger = Color(0xFF9E462D),
    mutedFill = Color(0xFF9F988C),
    mention = Color(0xFF0C6A5F),
    link = Color(0xFF1D5F8A),
    codeBg = Color(0xFFECE2CD),
    authorInks = listOf(
        Color(0xFF0C6A5F), Color(0xFFA84436), Color(0xFF8A5510), Color(0xFF2B6F35),
        Color(0xFF6B4BB0), Color(0xFFAD3F78), Color(0xFF1F6F7E), Color(0xFF2B6594),
    ),
)

val LocalTalqColors = staticCompositionLocalOf { VividColors }
