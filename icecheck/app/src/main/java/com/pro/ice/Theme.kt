package com.pro.ice

import android.app.Activity
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.view.WindowCompat

/** ICE design tokens. Every screen reads colors from here — no hardcoded
 *  palette values in screen code. */
data class IceTokens(
    val background: Color,
    val backgroundElevated: Color,
    val surface: Color,
    val surfaceVariant: Color,
    val textPrimary: Color,
    val textSecondary: Color,
    val textTertiary: Color,
    val accent: Color,
    val onAccent: Color,
    val accentSecondary: Color,
    val danger: Color,
    val isDark: Boolean,
    /** 0 = nearly solid surfaces, 1 = maximum translucency/highlight. */
    val glassIntensity: Float = 0.65f,
    /** Multiplier applied to every corner radius token. */
    val cornerScale: Float = 1f,
    /** Ambient tint used by Now Playing gradients. */
    val glassTint: Color = accentSecondary,
    /** True only for the strictly monochromatic BLACK & WHITE theme. */
    val monochrome: Boolean = false,
    /** User glass customization (blur/animation/performance only). */
    val glass: GlassConfig = GlassConfig(),
    /** Solid vs gradient rendering for ordinary controls (v2.9). */
    val colorMode: ColorRenderMode = ColorRenderMode.Gradient,
    /** Theme these tokens came from, when known. */
    val themeId: IceThemeId? = null
) {
    // Centralized semantic tokens (v2.9). Every screen/component should
    // read these rather than hardcoding palette values.
    val primary: Color get() = accent
    val secondary: Color get() = accentSecondary
    val elevatedSurface: Color get() = backgroundElevated
    val iconActive: Color get() = accent
    val iconInactive: Color get() = textSecondary
    val sliderActive: Color get() = accent
    val sliderInactive: Color get() = surfaceVariant
    val buttonPrimary: Color get() = accent
    val buttonOnPrimary: Color get() = onAccent
    val dialogSurface: Color get() = surface
    val selected: Color get() = accent
    val onSelected: Color get() = onAccent
    val isSpotify: Boolean get() = themeId == IceThemeId.Spotify

    /**
     * Accent fill for ordinary controls. Solid mode is a single color;
     * Gradient mode keeps the existing accent -> accentSecondary gradient.
     * Glass material gradients are separate and never affected by this.
     */
    val accentBrush: Brush
        get() = if (colorMode == ColorRenderMode.Solid) SolidColor(accent)
        else Brush.verticalGradient(listOf(accent, accentSecondary))

    /** Border brush for selected controls, honoring the color mode. */
    val selectedBorderBrush: Brush
        get() = if (colorMode == ColorRenderMode.Solid) SolidColor(accent.copy(alpha = 0.65f))
        else Brush.verticalGradient(listOf(Color.White.copy(alpha = 0.5f), Color.Transparent))


    /** 0 when animations should be still (reduced motion / battery mode). */
    val animationScale: Float
        get() = when {
            glass.reduceAnimations -> 0f
            glass.performance == GlassPerformance.Battery -> 0f
            glass.performance == GlassPerformance.Balanced -> glass.animationIntensity * 0.7f
            else -> glass.animationIntensity
        }

    /** Backdrop blur radius (dp) for artwork layers; 0 disables. Compose
     *  blur is a RenderEffect on API 31+ and a no-op below that. */
    val backdropBlurDp: Float
        get() = when {
            glass.performance == GlassPerformance.Battery -> 24f * glass.blurIntensity
            else -> 90f * glass.blurIntensity
        }

    // Original (pre-v2.2) glass formulas, restored verbatim in v2.3.
    /** Translucent glass fill derived from the surface color. */
    val glassFill: Color
        get() = if (isDark) {
            Color.White.copy(alpha = 0.03f + 0.075f * glassIntensity)
        } else {
            Color.White.copy(alpha = 0.35f + 0.45f * glassIntensity)
        }

    /** Stronger glass for floating elements (nav bar, mini-player, sheets). */
    val glassFillStrong: Color
        get() = surface.copy(alpha = if (isDark) 0.72f - 0.18f * glassIntensity else 0.78f - 0.10f * glassIntensity)

    val glassBorderTop: Color
        get() = if (isDark) Color.White.copy(alpha = 0.14f + 0.22f * glassIntensity)
        else Color.White.copy(alpha = 0.65f + 0.30f * glassIntensity)

    val glassBorderBottom: Color
        get() = if (isDark) Color.Black.copy(alpha = 0.35f)
        else Color.Black.copy(alpha = 0.08f)

    val hairline: Color
        get() = if (isDark) Color.White.copy(alpha = 0.07f) else Color.Black.copy(alpha = 0.07f)

    val scrim: Color get() = Color.Black.copy(alpha = if (isDark) 0.55f else 0.35f)

    fun radius(base: Dp): Dp = base * cornerScale
}

val LocalIce = staticCompositionLocalOf<IceTokens> {
    error("IceTokens not provided")
}

/** Glass rendering quality / battery trade-off. */
enum class GlassPerformance(val id: String, val label: String) {
    High("high", "High quality"),
    Balanced("balanced", "Balanced"),
    Battery("battery", "Battery saving");

    companion object {
        fun fromId(id: String): GlassPerformance = entries.firstOrNull { it.id == id } ?: Balanced
    }
}

/** Selectable Now Playing layouts (v2.2). */
enum class NowPlayingLayout(val id: String, val label: String, val description: String) {
    LiquidGlass("liquid_glass", "Liquid Glass", "Artwork inside a reflective glass panel"),
    Immersive("immersive", "Immersive Artwork", "Artwork dominates, controls float above"),
    Minimal("minimal", "Minimal", "Clean typography, smaller artwork"),
    Cinematic("cinematic", "Cinematic", "Atmospheric background, ambient lighting");

    companion object {
        fun fromId(id: String): NowPlayingLayout = entries.firstOrNull { it.id == id } ?: LiquidGlass
    }
}

/**
 * Persisted glass/ambient customization. The glass material itself is the
 * original ICE glass (restored in v2.3); these controls only govern the
 * artwork backdrop blur, ambient animation and performance trade-offs.
 */
data class GlassConfig(
    val blurIntensity: Float = 0.7f,
    val animationIntensity: Float = 0.7f,
    val performance: GlassPerformance = GlassPerformance.Balanced,
    val reduceAnimations: Boolean = false
)

/** BLACK & WHITE theme variations. Every color is neutral grayscale. */
enum class BlackWhiteVariant(val id: String, val label: String, val description: String) {
    PureBlack("pure_black", "Pure Black", "Black background, white elements"),
    White("white", "White", "White background, black elements"),
    Balanced("balanced", "Balanced", "Balanced monochrome surfaces");

    companion object {
        fun fromId(id: String): BlackWhiteVariant = entries.firstOrNull { it.id == id } ?: Balanced
    }
}

private fun gray(v: Int): Color = Color(red = v, green = v, blue = v)

/** Grayscale tokens for a BLACK & WHITE variant; R == G == B everywhere. */
fun blackWhiteTokens(variant: BlackWhiteVariant): IceTokens = when (variant) {
    BlackWhiteVariant.PureBlack -> IceTokens(
        background = gray(0x00), backgroundElevated = gray(0x0A),
        surface = gray(0x14), surfaceVariant = gray(0x24),
        textPrimary = gray(0xFF), textSecondary = gray(0xC8),
        textTertiary = gray(0x8A), accent = gray(0xFF),
        onAccent = gray(0x00), accentSecondary = gray(0xB0),
        danger = gray(0xFF), isDark = true,
        glassTint = gray(0x80), monochrome = true
    )
    BlackWhiteVariant.White -> IceTokens(
        background = gray(0xFF), backgroundElevated = gray(0xF7),
        surface = gray(0xF2), surfaceVariant = gray(0xE4),
        textPrimary = gray(0x00), textSecondary = gray(0x3D),
        textTertiary = gray(0x6E), accent = gray(0x00),
        onAccent = gray(0xFF), accentSecondary = gray(0x4A),
        danger = gray(0x00), isDark = false,
        glassTint = gray(0x80), monochrome = true
    )
    BlackWhiteVariant.Balanced -> IceTokens(
        background = gray(0x1A), backgroundElevated = gray(0x24),
        surface = gray(0x2E), surfaceVariant = gray(0x42),
        textPrimary = gray(0xF5), textSecondary = gray(0xC2),
        textTertiary = gray(0x94), accent = gray(0xF5),
        onAccent = gray(0x14), accentSecondary = gray(0xA8),
        danger = gray(0xF5), isDark = true,
        glassTint = gray(0x80), monochrome = true
    )
}

/** Desaturate a color to neutral gray (for artwork-derived UI colors). */
fun Color.toGrayscale(): Color {
    val y = (0.299f * red + 0.587f * green + 0.114f * blue).coerceIn(0f, 1f)
    return Color(y, y, y, alpha)
}

enum class IceThemeId(val id: String, val label: String, val description: String) {
    Midnight("midnight", "Midnight Black", "Deep black with ice-blue light"),
    Arctic("arctic", "Arctic Dark", "Deep navy and icy cyan"),
    PureWhite("pure_white", "Pure White", "Clean white, silver glass"),
    FrostedLight("frosted_light", "Frosted Light", "Cool white with pale blue frost"),
    Graphite("graphite", "Graphite", "Monochrome silver on graphite"),
    Amoled("amoled", "AMOLED", "True black, minimal light"),
    // v2.2 Liquid Glass themes
    ArcticBlueGlass("arctic_blue_glass", "Arctic Blue Glass", "Bright arctic blue liquid glass"),
    DeepOceanGlass("deep_ocean_glass", "Deep Ocean Glass", "Deep translucent ocean blue"),
    CrystalClear("crystal_clear", "Crystal Clear", "Clear glass over bright white"),
    MidnightGlass("midnight_glass", "Midnight Glass", "Dark blue-black reflective glass"),
    PurpleAuroraGlass("purple_aurora_glass", "Purple Aurora Glass", "Violet aurora glass"),
    EmeraldGlass("emerald_glass", "Emerald Glass", "Deep emerald liquid glass"),
    FrostedWhiteGlass("frosted_white_glass", "Frosted White Glass", "White frost with blue edges"),
    AmoledGlass("amoled_glass", "AMOLED Glass", "True black with blue glass edges"),
    // v2.9 expanded theme system
    Spotify("spotify", "Spotify", "Charcoal black with vivid green, solid controls"),
    MidnightBlue("midnight_blue", "Midnight Blue", "Deep midnight blue, calm light"),
    Emerald("emerald", "Emerald", "Rich emerald green on dark pine"),
    Violet("violet", "Violet", "Deep violet with soft lilac light"),
    Amber("amber", "Amber", "Warm amber glow on dark bronze"),
    Crimson("crimson", "Crimson", "Bold crimson on near-black"),
    Rose("rose", "Rose", "Soft rose pink on dark plum"),
    Ocean("ocean", "Ocean", "Teal ocean depths with seafoam light"),
    Monochrome("monochrome", "Monochrome", "Neutral grayscale, no color accents"),
    PureBlack("pure_black", "Pure Black", "True black, white elements, grayscale"),
    BlackWhite("black_white", "BLACK & WHITE", "Strictly monochromatic grayscale"),
    System("system", "System", "Follows your device appearance"),
    Custom("custom", "Custom", "Your accent, glass and corners");

    companion object {
        fun fromId(id: String): IceThemeId = entries.firstOrNull { it.id == id } ?: Midnight
    }
}

/** Accent swatches offered for the custom accent picker. */
val AccentSwatches: List<Pair<String, Color>> = listOf(
    "Ice" to Color(0xFF8FD8FF),
    "Cyan" to Color(0xFF4FE3D2),
    "Azure" to Color(0xFF5B9DFF),
    "Violet" to Color(0xFFB79CFF),
    "Rose" to Color(0xFFFF9EBB),
    "Coral" to Color(0xFFFFAB8A),
    "Amber" to Color(0xFFFFCE7A),
    "Mint" to Color(0xFF8FE6B0),
    "Silver" to Color(0xFFD7DCE2)
)

private fun baseTokens(theme: IceThemeId, systemDark: Boolean, bwVariant: BlackWhiteVariant = BlackWhiteVariant.Balanced): IceTokens = when (theme) {
    IceThemeId.Midnight -> IceTokens(
        background = Color(0xFF05070B), backgroundElevated = Color(0xFF0A0E15),
        surface = Color(0xFF11161F), surfaceVariant = Color(0xFF1A212E),
        textPrimary = Color(0xFFF2F7FB), textSecondary = Color(0xFFA7B8C6),
        textTertiary = Color(0xFF6E8296), accent = Color(0xFF8FD8FF),
        onAccent = Color(0xFF06222F), accentSecondary = Color(0xFF4FA8D8),
        danger = Color(0xFFFF9AA8), isDark = true
    )
    IceThemeId.Arctic -> IceTokens(
        background = Color(0xFF06121F), backgroundElevated = Color(0xFF0A1B2E),
        surface = Color(0xFF0E2338), surfaceVariant = Color(0xFF16304A),
        textPrimary = Color(0xFFEEF7FC), textSecondary = Color(0xFF9FC0D4),
        textTertiary = Color(0xFF6B8CA3), accent = Color(0xFF5EE7E0),
        onAccent = Color(0xFF04302E), accentSecondary = Color(0xFF57B8E8),
        danger = Color(0xFFFF9AA8), isDark = true
    )
    IceThemeId.PureWhite -> IceTokens(
        background = Color(0xFFFFFFFF), backgroundElevated = Color(0xFFF7F9FB),
        surface = Color(0xFFF1F4F7), surfaceVariant = Color(0xFFE6ECF1),
        textPrimary = Color(0xFF10161D), textSecondary = Color(0xFF4C5B68),
        textTertiary = Color(0xFF8494A3), accent = Color(0xFF0B7FB8),
        onAccent = Color(0xFFFFFFFF), accentSecondary = Color(0xFF39A8D8),
        danger = Color(0xFFC62F45), isDark = false
    )
    IceThemeId.FrostedLight -> IceTokens(
        background = Color(0xFFE9F1F7), backgroundElevated = Color(0xFFF4F9FC),
        surface = Color(0xFFF8FCFE), surfaceVariant = Color(0xFFDFECF4),
        textPrimary = Color(0xFF0E1B26), textSecondary = Color(0xFF476274),
        textTertiary = Color(0xFF7E97A9), accent = Color(0xFF1488C4),
        onAccent = Color(0xFFFFFFFF), accentSecondary = Color(0xFF5FBFE8),
        danger = Color(0xFFC62F45), isDark = false
    )
    IceThemeId.Graphite -> IceTokens(
        background = Color(0xFF141517), backgroundElevated = Color(0xFF1B1D20),
        surface = Color(0xFF222428), surfaceVariant = Color(0xFF2D3036),
        textPrimary = Color(0xFFF4F5F7), textSecondary = Color(0xFFB4B9C0),
        textTertiary = Color(0xFF7E858F), accent = Color(0xFFD7DCE2),
        onAccent = Color(0xFF17191C), accentSecondary = Color(0xFF9AA3AD),
        danger = Color(0xFFFF9AA8), isDark = true
    )
    IceThemeId.Amoled -> IceTokens(
        background = Color(0xFF000000), backgroundElevated = Color(0xFF050505),
        surface = Color(0xFF0B0B0C), surfaceVariant = Color(0xFF16171A),
        textPrimary = Color(0xFFF5F9FC), textSecondary = Color(0xFF9DB2C1),
        textTertiary = Color(0xFF62707C), accent = Color(0xFF8FD8FF),
        onAccent = Color(0xFF06222F), accentSecondary = Color(0xFF4FA8D8),
        danger = Color(0xFFFF9AA8), isDark = true
    )
    IceThemeId.ArcticBlueGlass -> IceTokens(
        background = Color(0xFF04101F), backgroundElevated = Color(0xFF071C33),
        surface = Color(0xFF0A2A4A), surfaceVariant = Color(0xFF123A63),
        textPrimary = Color(0xFFF0F8FF), textSecondary = Color(0xFFA9CCE8),
        textTertiary = Color(0xFF6E97B8), accent = Color(0xFF7FD4FF),
        onAccent = Color(0xFF03263B), accentSecondary = Color(0xFF2E9BE6),
        danger = Color(0xFFFF9AA8), isDark = true, glassTint = Color(0xFF1B7FD4)
    )
    IceThemeId.DeepOceanGlass -> IceTokens(
        background = Color(0xFF020B18), backgroundElevated = Color(0xFF04182E),
        surface = Color(0xFF07263F), surfaceVariant = Color(0xFF0C3557),
        textPrimary = Color(0xFFEAF6FF), textSecondary = Color(0xFF93B8D4),
        textTertiary = Color(0xFF5D82A0), accent = Color(0xFF4FC3FF),
        onAccent = Color(0xFF022238), accentSecondary = Color(0xFF0E7CC4),
        danger = Color(0xFFFF9AA8), isDark = true, glassTint = Color(0xFF0A5FA8)
    )
    IceThemeId.CrystalClear -> IceTokens(
        background = Color(0xFFF4FAFD), backgroundElevated = Color(0xFFFFFFFF),
        surface = Color(0xFFFFFFFF), surfaceVariant = Color(0xFFE3F0F7),
        textPrimary = Color(0xFF0A1C29), textSecondary = Color(0xFF3E5C70),
        textTertiary = Color(0xFF7B99AC), accent = Color(0xFF0A84C6),
        onAccent = Color(0xFFFFFFFF), accentSecondary = Color(0xFF57C4EE),
        danger = Color(0xFFC62F45), isDark = false, glassTint = Color(0xFF9AD8F5)
    )
    IceThemeId.MidnightGlass -> IceTokens(
        background = Color(0xFF030712), backgroundElevated = Color(0xFF07101F),
        surface = Color(0xFF0B1A2E), surfaceVariant = Color(0xFF13263F),
        textPrimary = Color(0xFFEDF5FD), textSecondary = Color(0xFF9DB4C9),
        textTertiary = Color(0xFF63798E), accent = Color(0xFF8FD8FF),
        onAccent = Color(0xFF06222F), accentSecondary = Color(0xFF3E8FC9),
        danger = Color(0xFFFF9AA8), isDark = true, glassTint = Color(0xFF14507F)
    )
    IceThemeId.PurpleAuroraGlass -> IceTokens(
        background = Color(0xFF0B0618), backgroundElevated = Color(0xFF150C2B),
        surface = Color(0xFF1E123D), surfaceVariant = Color(0xFF2B1B54),
        textPrimary = Color(0xFFF4EFFF), textSecondary = Color(0xFFBCA9E0),
        textTertiary = Color(0xFF8471B3), accent = Color(0xFFC4A6FF),
        onAccent = Color(0xFF22104A), accentSecondary = Color(0xFF7FE0D4),
        danger = Color(0xFFFF9AA8), isDark = true, glassTint = Color(0xFF5B3FA8)
    )
    IceThemeId.EmeraldGlass -> IceTokens(
        background = Color(0xFF02120D), backgroundElevated = Color(0xFF06231A),
        surface = Color(0xFF0A3325), surfaceVariant = Color(0xFF114633),
        textPrimary = Color(0xFFECFBF3), textSecondary = Color(0xFF9CCDB6),
        textTertiary = Color(0xFF63907C), accent = Color(0xFF5FE8B4),
        onAccent = Color(0xFF03301F), accentSecondary = Color(0xFF1FA87C),
        danger = Color(0xFFFF9AA8), isDark = true, glassTint = Color(0xFF0E7A55)
    )
    IceThemeId.FrostedWhiteGlass -> IceTokens(
        background = Color(0xFFEAF3F9), backgroundElevated = Color(0xFFF7FBFD),
        surface = Color(0xFFFFFFFF), surfaceVariant = Color(0xFFDCEBF4),
        textPrimary = Color(0xFF0C1E2B), textSecondary = Color(0xFF446276),
        textTertiary = Color(0xFF7E99AA), accent = Color(0xFF1283BE),
        onAccent = Color(0xFFFFFFFF), accentSecondary = Color(0xFF6FC6EC),
        danger = Color(0xFFC62F45), isDark = false, glassTint = Color(0xFFA8DCF2)
    )
    IceThemeId.AmoledGlass -> IceTokens(
        background = Color(0xFF000000), backgroundElevated = Color(0xFF03070C),
        surface = Color(0xFF07121E), surfaceVariant = Color(0xFF0E2033),
        textPrimary = Color(0xFFF2F8FC), textSecondary = Color(0xFF9DB4C6),
        textTertiary = Color(0xFF5F7588), accent = Color(0xFF8FD8FF),
        onAccent = Color(0xFF06222F), accentSecondary = Color(0xFF2E86C4),
        danger = Color(0xFFFF9AA8), isDark = true, glassTint = Color(0xFF0F5C96)
    )

    IceThemeId.Spotify -> IceTokens(
        // Original ICE implementation inspired by Spotify's design
        // language: deep charcoal, vivid green, clean white type.
        background = Color(0xFF121212), backgroundElevated = Color(0xFF1A1A1A),
        surface = Color(0xFF232323), surfaceVariant = Color(0xFF2E2E2E),
        textPrimary = Color(0xFFFFFFFF), textSecondary = Color(0xFFB3B3B3),
        textTertiary = Color(0xFF8A8A8A), accent = Color(0xFF1ED760),
        onAccent = Color(0xFF000000), accentSecondary = Color(0xFF1DB954),
        danger = Color(0xFFFF6B81), isDark = true,
        glassTint = Color(0xFF1A3D28), colorMode = ColorRenderMode.Solid
    )
    IceThemeId.MidnightBlue -> IceTokens(
        background = Color(0xFF050B1E), backgroundElevated = Color(0xFF0A1430),
        surface = Color(0xFF101E42), surfaceVariant = Color(0xFF1A2C58),
        textPrimary = Color(0xFFF0F4FF), textSecondary = Color(0xFFA8BCE0),
        textTertiary = Color(0xFF7288B0), accent = Color(0xFF6E9BFF),
        onAccent = Color(0xFF04122E), accentSecondary = Color(0xFF3E6BD8),
        danger = Color(0xFFFF9AA8), isDark = true, glassTint = Color(0xFF16306E)
    )
    IceThemeId.Emerald -> IceTokens(
        background = Color(0xFF04150E), backgroundElevated = Color(0xFF08231A),
        surface = Color(0xFF0D3325), surfaceVariant = Color(0xFF154A36),
        textPrimary = Color(0xFFEDFBF2), textSecondary = Color(0xFFA3D4BA),
        textTertiary = Color(0xFF6B9C82), accent = Color(0xFF2ED573),
        onAccent = Color(0xFF03240F), accentSecondary = Color(0xFF12A85C),
        danger = Color(0xFFFF9AA8), isDark = true, glassTint = Color(0xFF0C5C3A)
    )
    IceThemeId.Violet -> IceTokens(
        background = Color(0xFF100722), backgroundElevated = Color(0xFF190D33),
        surface = Color(0xFF241447), surfaceVariant = Color(0xFF331E5E),
        textPrimary = Color(0xFFF6F0FF), textSecondary = Color(0xFFC6B2E8),
        textTertiary = Color(0xFF8F78B8), accent = Color(0xFFB388FF),
        onAccent = Color(0xFF22084A), accentSecondary = Color(0xFF7C4DFF),
        danger = Color(0xFFFF9AA8), isDark = true, glassTint = Color(0xFF4527A0)
    )
    IceThemeId.Amber -> IceTokens(
        background = Color(0xFF171003), backgroundElevated = Color(0xFF241806),
        surface = Color(0xFF33220A), surfaceVariant = Color(0xFF47300F),
        textPrimary = Color(0xFFFFF8E8), textSecondary = Color(0xFFE3CDA3),
        textTertiary = Color(0xFFB09668), accent = Color(0xFFFFB300),
        onAccent = Color(0xFF2E1D00), accentSecondary = Color(0xFFFF8F00),
        danger = Color(0xFFFF9AA8), isDark = true, glassTint = Color(0xFF6D4C00)
    )
    IceThemeId.Crimson -> IceTokens(
        background = Color(0xFF160507), backgroundElevated = Color(0xFF220A0D),
        surface = Color(0xFF301014), surfaceVariant = Color(0xFF451A20),
        textPrimary = Color(0xFFFFF1F2), textSecondary = Color(0xFFE0B0B5),
        textTertiary = Color(0xFFAC7C83), accent = Color(0xFFFF3B57),
        onAccent = Color(0xFFFFFFFF), accentSecondary = Color(0xFFD81B3A),
        danger = Color(0xFFFFB3BC), isDark = true, glassTint = Color(0xFF6E1220)
    )
    IceThemeId.Rose -> IceTokens(
        background = Color(0xFF1B0A14), backgroundElevated = Color(0xFF28101E),
        surface = Color(0xFF37182A), surfaceVariant = Color(0xFF4A2239),
        textPrimary = Color(0xFFFFF2F8), textSecondary = Color(0xFFE3B8CF),
        textTertiary = Color(0xFFB0829C), accent = Color(0xFFFF7EB6),
        onAccent = Color(0xFF38071F), accentSecondary = Color(0xFFE7549B),
        danger = Color(0xFFFF9AA8), isDark = true, glassTint = Color(0xFF7A2A52)
    )
    IceThemeId.Ocean -> IceTokens(
        background = Color(0xFF02181D), backgroundElevated = Color(0xFF05262E),
        surface = Color(0xFF0A3641), surfaceVariant = Color(0xFF114A57),
        textPrimary = Color(0xFFECFBFD), textSecondary = Color(0xFF9FD0DA),
        textTertiary = Color(0xFF6398A5), accent = Color(0xFF2ED3C6),
        onAccent = Color(0xFF022B28), accentSecondary = Color(0xFF0E9BB5),
        danger = Color(0xFFFF9AA8), isDark = true, glassTint = Color(0xFF0A5E6E)
    )
    IceThemeId.Monochrome -> IceTokens(
        background = gray(0x12), backgroundElevated = gray(0x1C),
        surface = gray(0x26), surfaceVariant = gray(0x38),
        textPrimary = gray(0xF5), textSecondary = gray(0xC2),
        textTertiary = gray(0x94), accent = gray(0xF5),
        onAccent = gray(0x12), accentSecondary = gray(0xA8),
        danger = gray(0xF5), isDark = true,
        glassTint = gray(0x80), monochrome = true
    )
    IceThemeId.PureBlack -> blackWhiteTokens(BlackWhiteVariant.PureBlack)
    IceThemeId.BlackWhite -> blackWhiteTokens(bwVariant)
    IceThemeId.System -> baseTokens(
        if (systemDark) IceThemeId.Midnight else IceThemeId.FrostedLight, systemDark
    )
    IceThemeId.Custom -> IceTokens(
        background = Color(0xFF090C12), backgroundElevated = Color(0xFF0F141D),
        surface = Color(0xFF151C28), surfaceVariant = Color(0xFF1E2838),
        textPrimary = Color(0xFFF2F7FB), textSecondary = Color(0xFFA7B8C6),
        textTertiary = Color(0xFF6E8296), accent = Color(0xFFB79CFF),
        onAccent = Color(0xFF1D1038), accentSecondary = Color(0xFF8FD8FF),
        danger = Color(0xFFFF9AA8), isDark = true
    )
}

fun resolveTokens(
    theme: IceThemeId,
    systemDark: Boolean,
    accentOverride: Color?,
    glassIntensity: Float,
    cornerScale: Float,
    glass: GlassConfig = GlassConfig(),
    bwVariant: BlackWhiteVariant = BlackWhiteVariant.Balanced,
    colorMode: ColorRenderMode? = null,
    customPalette: CustomPalette? = null
): IceTokens {
    var tokens = baseTokens(theme, systemDark, bwVariant)
    // A saved custom palette applied through the Custom theme replaces the
    // base palette wholesale (accent, surfaces, text) with contrast-guarded
    // generated colors.
    if (theme == IceThemeId.Custom && customPalette != null) {
        tokens = tokens.copy(
            background = Color(customPalette.backgroundArgb),
            backgroundElevated = Color(customPalette.surfaceArgb),
            surface = Color(customPalette.surfaceArgb),
            surfaceVariant = Color(customPalette.surfaceVariantArgb),
            textPrimary = Color(customPalette.textPrimaryArgb),
            textSecondary = Color(customPalette.textSecondaryArgb),
            textTertiary = Color(customPalette.textSecondaryArgb).copy(alpha = 0.75f),
            accent = Color(customPalette.accentArgb),
            onAccent = Color(onColorArgb(customPalette.accentArgb)),
            accentSecondary = Color(customPalette.secondaryArgb),
            isDark = customPalette.dark,
            glassTint = Color(customPalette.secondaryArgb)
        )
    }
    // Strictly grayscale themes: accent overrides never apply.
    if (accentOverride != null && !tokens.monochrome) {
        tokens = tokens.copy(
            accent = accentOverride,
            onAccent = if (accentOverride.luminance() > 0.45f) Color(0xFF0B141C) else Color.White
        )
    }
    return tokens.copy(
        glassIntensity = glassIntensity,
        cornerScale = cornerScale,
        glass = glass,
        // Explicit user mode wins; otherwise the theme's own default
        // (Spotify is solid, everything else keeps the gradient look).
        colorMode = colorMode ?: tokens.colorMode,
        themeId = theme
    )
}

/** Preview tokens for the theme picker (ignores user accent/glass). */
fun previewTokens(theme: IceThemeId, systemDark: Boolean, bwVariant: BlackWhiteVariant = BlackWhiteVariant.Balanced): IceTokens =
    baseTokens(theme, systemDark, bwVariant).copy(themeId = theme)

val ManropeFamily = FontFamily(
    Font(R.font.manrope_regular, FontWeight.Normal),
    Font(R.font.manrope_medium, FontWeight.Medium),
    Font(R.font.manrope_semibold, FontWeight.SemiBold),
    Font(R.font.manrope_bold, FontWeight.Bold),
    Font(R.font.manrope_extrabold, FontWeight.ExtraBold)
)

/** Typography tokens. */
object IceType {
    val display = TextStyle(fontFamily = ManropeFamily, fontWeight = FontWeight.ExtraBold, fontSize = 30.sp, letterSpacing = (-0.5).sp)
    val screenTitle = TextStyle(fontFamily = ManropeFamily, fontWeight = FontWeight.ExtraBold, fontSize = 24.sp, letterSpacing = (-0.4).sp)
    val sectionTitle = TextStyle(fontFamily = ManropeFamily, fontWeight = FontWeight.Bold, fontSize = 18.sp, letterSpacing = (-0.2).sp)
    val songTitle = TextStyle(fontFamily = ManropeFamily, fontWeight = FontWeight.SemiBold, fontSize = 15.sp)
    val body = TextStyle(fontFamily = ManropeFamily, fontWeight = FontWeight.Normal, fontSize = 14.sp, lineHeight = 20.sp)
    val bodyMedium = TextStyle(fontFamily = ManropeFamily, fontWeight = FontWeight.Medium, fontSize = 14.sp, lineHeight = 20.sp)
    val metadata = TextStyle(fontFamily = ManropeFamily, fontWeight = FontWeight.Normal, fontSize = 13.sp)
    val caption = TextStyle(fontFamily = ManropeFamily, fontWeight = FontWeight.Medium, fontSize = 12.sp)
    val label = TextStyle(fontFamily = ManropeFamily, fontWeight = FontWeight.SemiBold, fontSize = 13.sp)
    val button = TextStyle(fontFamily = ManropeFamily, fontWeight = FontWeight.Bold, fontSize = 14.sp)
    val timer = TextStyle(fontFamily = ManropeFamily, fontWeight = FontWeight.Medium, fontSize = 12.sp)
    val wordmark = TextStyle(fontFamily = ManropeFamily, fontWeight = FontWeight.ExtraBold, fontSize = 22.sp, letterSpacing = 6.sp)
}

private fun iceTypography(): Typography = Typography(
    displayLarge = IceType.display,
    headlineMedium = IceType.screenTitle,
    titleLarge = IceType.sectionTitle,
    titleMedium = IceType.songTitle,
    bodyLarge = IceType.body,
    bodyMedium = IceType.body,
    bodySmall = IceType.metadata,
    labelLarge = IceType.button,
    labelMedium = IceType.label,
    labelSmall = IceType.caption
)

@Composable
fun IceTheme(tokens: IceTokens, content: @Composable () -> Unit) {
    val view = LocalView.current
    SideEffect {
        val window = (view.context as? Activity)?.window ?: return@SideEffect
        window.statusBarColor = tokens.background.toArgb()
        window.navigationBarColor = tokens.background.toArgb()
        val controller = WindowCompat.getInsetsController(window, view)
        controller.isAppearanceLightStatusBars = !tokens.isDark
        controller.isAppearanceLightNavigationBars = !tokens.isDark
    }
    val scheme = if (tokens.isDark) {
        darkColorScheme(
            primary = tokens.accent, onPrimary = tokens.onAccent,
            secondary = tokens.accentSecondary, onSecondary = tokens.onAccent,
            background = tokens.background, onBackground = tokens.textPrimary,
            surface = tokens.surface, onSurface = tokens.textPrimary,
            surfaceVariant = tokens.surfaceVariant, onSurfaceVariant = tokens.textSecondary,
            outline = tokens.hairline, error = tokens.danger,
            surfaceContainer = tokens.surface, surfaceContainerHigh = tokens.surfaceVariant,
            surfaceContainerLow = tokens.backgroundElevated, onError = tokens.onAccent,
            tertiary = tokens.accentSecondary, onTertiary = tokens.onAccent
        )
    } else {
        lightColorScheme(
            primary = tokens.accent, onPrimary = tokens.onAccent,
            secondary = tokens.accentSecondary, onSecondary = tokens.onAccent,
            background = tokens.background, onBackground = tokens.textPrimary,
            surface = tokens.surface, onSurface = tokens.textPrimary,
            surfaceVariant = tokens.surfaceVariant, onSurfaceVariant = tokens.textSecondary,
            outline = tokens.hairline, error = tokens.danger,
            surfaceContainer = tokens.surface, surfaceContainerHigh = tokens.surfaceVariant,
            surfaceContainerLow = tokens.backgroundElevated, onError = tokens.onAccent,
            tertiary = tokens.accentSecondary, onTertiary = tokens.onAccent
        )
    }
    CompositionLocalProvider(LocalIce provides tokens) {
        MaterialTheme(colorScheme = scheme, typography = iceTypography(), content = content)
    }
}

@Composable
fun rememberSystemDark(): Boolean = isSystemInDarkTheme()
