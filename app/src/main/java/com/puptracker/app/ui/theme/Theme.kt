package com.puptracker.app.ui.theme

import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.puptracker.app.R

val PlusJakartaFont = FontFamily(
    Font(R.font.plus_jakarta_sans, FontWeight.Normal),
    Font(R.font.plus_jakarta_sans, FontWeight.Medium),
    Font(R.font.plus_jakarta_sans, FontWeight.SemiBold),
    Font(R.font.plus_jakarta_sans, FontWeight.Bold)
)

val JetBrainsMonoFont = FontFamily(
    Font(R.font.jetbrains_mono, FontWeight.Normal),
    Font(R.font.jetbrains_mono, FontWeight.Medium),
    Font(R.font.jetbrains_mono, FontWeight.SemiBold),
    Font(R.font.jetbrains_mono, FontWeight.Bold)
)

object PupType {
    val monoLarge = TextStyle(
        fontFamily = JetBrainsMonoFont,
        fontWeight = FontWeight.SemiBold,
        fontSize = 20.sp,
        lineHeight = 24.sp,
        fontFeatureSettings = "tnum"
    )
    val monoMedium = TextStyle(
        fontFamily = JetBrainsMonoFont,
        fontWeight = FontWeight.Medium,
        fontSize = 14.sp,
        lineHeight = 18.sp,
        fontFeatureSettings = "tnum"
    )
    val monoSmall = TextStyle(
        fontFamily = JetBrainsMonoFont,
        fontWeight = FontWeight.Normal,
        fontSize = 11.sp,
        lineHeight = 15.sp,
        fontFeatureSettings = "tnum"
    )
}

@Immutable
data class PupPalette(
    val bgTop: Color,
    val bgBottom: Color,
    val panel: Color,
    val panelElevated: Color,
    val ink: Color,
    val muted: Color,
    val line: Color,
    val fieldLine: Color,
    val accent: Color,
    val accentDeep: Color,
    val accentInk: Color,
    val mint: Color = Color(0xFF8CD8B0),
    val gold: Color = Color(0xFFE3BC73),
    val danger: Color = Color(0xFFE9949E),
    val checkinGreen: Color = Color(0xFF47B87A),
    val checkinYellow: Color = Color(0xFFD9A94E),
    val checkinRed: Color = Color(0xFFD95B6D)
)

val LocalPupPalette = staticCompositionLocalOf { paletteFor("berry") }

fun paletteFor(themeKey: String): PupPalette = when (themeKey) {
    "lilac" -> PupPalette(
        bgTop = Color(0xFF12131B),
        bgBottom = Color(0xFF12131B),
        panel = Color(0xFF1A1C27),
        panelElevated = Color(0xFF222533),
        ink = Color(0xFFEEEFF6),
        muted = Color(0xFF9C9FB3),
        line = Color(0xFF2D3144),
        fieldLine = Color(0xFF4D5370),
        accent = Color(0xFFB5A6F0),
        accentDeep = Color(0xFF8C7BD4),
        accentInk = Color(0xFF161326)
    )
    "mint" -> PupPalette(
        bgTop = Color(0xFF0F1614),
        bgBottom = Color(0xFF0F1614),
        panel = Color(0xFF16201D),
        panelElevated = Color(0xFF1E2B27),
        ink = Color(0xFFECF6F2),
        muted = Color(0xFF93AEA4),
        line = Color(0xFF283A34),
        fieldLine = Color(0xFF47665B),
        accent = Color(0xFF8CD8B0),
        accentDeep = Color(0xFF60B58B),
        accentInk = Color(0xFF0E2118)
    )
    "honey" -> PupPalette(
        bgTop = Color(0xFF16120D),
        bgBottom = Color(0xFF16120D),
        panel = Color(0xFF201A13),
        panelElevated = Color(0xFF2A2218),
        ink = Color(0xFFF6F1E8),
        muted = Color(0xFFB3A38E),
        line = Color(0xFF392E22),
        fieldLine = Color(0xFF66533D),
        accent = Color(0xFFE3BC73),
        accentDeep = Color(0xFFC79B4B),
        accentInk = Color(0xFF261C0C)
    )
    else -> PupPalette(
        bgTop = Color(0xFF151218),
        bgBottom = Color(0xFF151218),
        panel = Color(0xFF1E1923),
        panelElevated = Color(0xFF27212E),
        ink = Color(0xFFF3EFF6),
        muted = Color(0xFFA69DB0),
        line = Color(0xFF352C3E),
        fieldLine = Color(0xFF5D4E6B),
        accent = Color(0xFFD89CE2),
        accentDeep = Color(0xFFB478BE),
        accentInk = Color(0xFF241428)
    )
}

fun collarColor(collar: String): Color = when (collar) {
    "purple" -> Color(0xFFB496EA)
    "mint" -> Color(0xFF7FD0A5)
    "gold" -> Color(0xFFE0B866)
    "blue" -> Color(0xFF7EB0EC)
    "red" -> Color(0xFFE27484)
    "black" -> Color(0xFF454050)
    "silver" -> Color(0xFFBFC4CF)
    else -> Color(0xFFE091BA) // pink
}

fun checkinColor(colorKey: String, p: PupPalette): Color = when (colorKey) {
    "green" -> p.checkinGreen
    "yellow" -> p.checkinYellow
    "red" -> p.checkinRed
    else -> p.line
}

private fun colorSchemeFrom(p: PupPalette): ColorScheme = darkColorScheme(
    primary = p.accent,
    onPrimary = p.accentInk,
    primaryContainer = p.panelElevated,
    onPrimaryContainer = p.ink,
    secondary = p.mint,
    onSecondary = Color(0xFF0E2118),
    secondaryContainer = p.panelElevated,
    onSecondaryContainer = p.ink,
    tertiary = p.gold,
    onTertiary = Color(0xFF261C0C),
    background = p.bgBottom,
    onBackground = p.ink,
    surface = p.panel,
    onSurface = p.ink,
    surfaceVariant = p.panelElevated,
    onSurfaceVariant = p.muted,
    outline = p.fieldLine,
    outlineVariant = p.line,
    error = p.danger,
    onError = Color(0xFF360D16),
    errorContainer = Color(0xFF451D27),
    onErrorContainer = Color(0xFFFFD8DE)
)

private val PupTypography = Typography(
    headlineLarge = TextStyle(fontFamily = PlusJakartaFont, fontWeight = FontWeight.Bold, fontSize = 22.sp, lineHeight = 28.sp, letterSpacing = (-0.3).sp),
    headlineMedium = TextStyle(fontFamily = PlusJakartaFont, fontWeight = FontWeight.Bold, fontSize = 19.sp, lineHeight = 25.sp, letterSpacing = (-0.2).sp),
    headlineSmall = TextStyle(fontFamily = PlusJakartaFont, fontWeight = FontWeight.SemiBold, fontSize = 17.sp, lineHeight = 22.sp, letterSpacing = (-0.1).sp),
    titleLarge = TextStyle(fontFamily = PlusJakartaFont, fontWeight = FontWeight.SemiBold, fontSize = 16.sp, lineHeight = 22.sp),
    titleMedium = TextStyle(fontFamily = PlusJakartaFont, fontWeight = FontWeight.SemiBold, fontSize = 15.sp, lineHeight = 20.sp),
    titleSmall = TextStyle(fontFamily = PlusJakartaFont, fontWeight = FontWeight.Medium, fontSize = 14.sp, lineHeight = 19.sp),
    bodyLarge = TextStyle(fontFamily = PlusJakartaFont, fontWeight = FontWeight.Normal, fontSize = 15.sp, lineHeight = 21.sp),
    bodyMedium = TextStyle(fontFamily = PlusJakartaFont, fontWeight = FontWeight.Normal, fontSize = 14.sp, lineHeight = 19.sp),
    bodySmall = TextStyle(fontFamily = PlusJakartaFont, fontWeight = FontWeight.Normal, fontSize = 12.sp, lineHeight = 17.sp),
    labelLarge = TextStyle(fontFamily = PlusJakartaFont, fontWeight = FontWeight.SemiBold, fontSize = 13.sp, lineHeight = 17.sp),
    labelMedium = TextStyle(fontFamily = PlusJakartaFont, fontWeight = FontWeight.Medium, fontSize = 12.sp, lineHeight = 16.sp),
    labelSmall = TextStyle(fontFamily = PlusJakartaFont, fontWeight = FontWeight.Medium, fontSize = 11.sp, lineHeight = 14.sp)
)

private val PupShapes = Shapes(
    small = RoundedCornerShape(6.dp),
    medium = RoundedCornerShape(8.dp),
    large = RoundedCornerShape(10.dp),
    extraLarge = RoundedCornerShape(14.dp)
)

@Composable
fun PupTrackerTheme(
    themeKey: String = "berry",
    content: @Composable () -> Unit
) {
    val palette = paletteFor(themeKey)
    CompositionLocalProvider(LocalPupPalette provides palette) {
        MaterialTheme(
            colorScheme = colorSchemeFrom(palette),
            typography = PupTypography,
            shapes = PupShapes,
            content = content
        )
    }
}
