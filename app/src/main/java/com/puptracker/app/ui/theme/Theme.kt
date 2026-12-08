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

val NunitoFont = FontFamily(
    Font(R.font.nunito, FontWeight.Normal),
    Font(R.font.nunito, FontWeight.SemiBold),
    Font(R.font.nunito, FontWeight.Bold),
    Font(R.font.nunito, FontWeight.ExtraBold)
)

val PlusJakartaFont = FontFamily(
    Font(R.font.plus_jakarta_sans, FontWeight.Normal),
    Font(R.font.plus_jakarta_sans, FontWeight.Medium),
    Font(R.font.plus_jakarta_sans, FontWeight.SemiBold),
    Font(R.font.plus_jakarta_sans, FontWeight.Bold)
)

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
    val mint: Color = Color(0xFFA9E8C2),
    val gold: Color = Color(0xFFF3D18A),
    val danger: Color = Color(0xFFFFC0C6),
    val checkinGreen: Color = Color(0xFF43C57E),
    val checkinYellow: Color = Color(0xFFE4B44B),
    val checkinRed: Color = Color(0xFFEC5B6F)
)

val LocalPupPalette = staticCompositionLocalOf { paletteFor("berry") }

fun paletteFor(themeKey: String): PupPalette = when (themeKey) {
    "lilac" -> PupPalette(
        bgTop = Color(0xFF282144),
        bgBottom = Color(0xFF151224),
        panel = Color(0xFF211C38),
        panelElevated = Color(0xFF2C2547),
        ink = Color(0xFFF4F1FF),
        muted = Color(0xFFB9B2D9),
        line = Color(0xFF3E3563),
        fieldLine = Color(0xFF7B6EA8),
        accent = Color(0xFFC9B5FF),
        accentDeep = Color(0xFF9D86E8),
        accentInk = Color(0xFF1D1533)
    )
    "mint" -> PupPalette(
        bgTop = Color(0xFF172D28),
        bgBottom = Color(0xFF101C19),
        panel = Color(0xFF172924),
        panelElevated = Color(0xFF203831),
        ink = Color(0xFFEEFFF8),
        muted = Color(0xFFA8C9BE),
        line = Color(0xFF2E4D44),
        fieldLine = Color(0xFF5D8F81),
        accent = Color(0xFFA9E8C2),
        accentDeep = Color(0xFF6FC79A),
        accentInk = Color(0xFF10261B)
    )
    "honey" -> PupPalette(
        bgTop = Color(0xFF312516),
        bgBottom = Color(0xFF1B150E),
        panel = Color(0xFF261E14),
        panelElevated = Color(0xFF34291B),
        ink = Color(0xFFFFF8EC),
        muted = Color(0xFFD1BE9E),
        line = Color(0xFF4C3C28),
        fieldLine = Color(0xFF927855),
        accent = Color(0xFFF3D18A),
        accentDeep = Color(0xFFE0AC53),
        accentInk = Color(0xFF2D2210)
    )
    else -> PupPalette(
        bgTop = Color(0xFF34213F),
        bgBottom = Color(0xFF17111F),
        panel = Color(0xFF251B30),
        panelElevated = Color(0xFF30213D),
        ink = Color(0xFFF7EFFF),
        muted = Color(0xFFC4B4D1),
        line = Color(0xFF493653),
        fieldLine = Color(0xFF86709A),
        accent = Color(0xFFE6A4EF),
        accentDeep = Color(0xFFC987DF),
        accentInk = Color(0xFF28172F)
    )
}

fun collarColor(collar: String): Color = when (collar) {
    "purple" -> Color(0xFFC49EFF)
    "mint" -> Color(0xFF8CE2B2)
    "gold" -> Color(0xFFF4CA70)
    "blue" -> Color(0xFF8ABCF9)
    "red" -> Color(0xFFF47B8C)
    "black" -> Color(0xFF494258)
    "silver" -> Color(0xFFC9CDD8)
    else -> Color(0xFFF39AC9) // pink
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
    onSecondary = Color(0xFF10261B),
    secondaryContainer = p.panelElevated,
    onSecondaryContainer = p.ink,
    tertiary = p.gold,
    onTertiary = Color(0xFF2D2210),
    background = p.bgBottom,
    onBackground = p.ink,
    surface = p.panel,
    onSurface = p.ink,
    surfaceVariant = p.panelElevated,
    onSurfaceVariant = p.muted,
    outline = p.fieldLine,
    outlineVariant = p.line,
    error = p.danger,
    onError = Color(0xFF390B15),
    errorContainer = Color(0xFF4D1E2A),
    onErrorContainer = Color(0xFFFFD9DE)
)

private val PupTypography = Typography(
    headlineLarge = TextStyle(fontFamily = NunitoFont, fontWeight = FontWeight.ExtraBold, fontSize = 26.sp, lineHeight = 32.sp),
    headlineMedium = TextStyle(fontFamily = NunitoFont, fontWeight = FontWeight.Bold, fontSize = 22.sp, lineHeight = 28.sp),
    headlineSmall = TextStyle(fontFamily = NunitoFont, fontWeight = FontWeight.Bold, fontSize = 19.sp, lineHeight = 25.sp),
    titleLarge = TextStyle(fontFamily = NunitoFont, fontWeight = FontWeight.Bold, fontSize = 18.sp, lineHeight = 24.sp),
    titleMedium = TextStyle(fontFamily = NunitoFont, fontWeight = FontWeight.Bold, fontSize = 16.sp, lineHeight = 22.sp),
    titleSmall = TextStyle(fontFamily = NunitoFont, fontWeight = FontWeight.SemiBold, fontSize = 14.sp, lineHeight = 20.sp),
    bodyLarge = TextStyle(fontFamily = PlusJakartaFont, fontWeight = FontWeight.Normal, fontSize = 15.sp, lineHeight = 22.sp),
    bodyMedium = TextStyle(fontFamily = PlusJakartaFont, fontWeight = FontWeight.Normal, fontSize = 14.sp, lineHeight = 20.sp),
    bodySmall = TextStyle(fontFamily = PlusJakartaFont, fontWeight = FontWeight.Normal, fontSize = 12.sp, lineHeight = 17.sp),
    labelLarge = TextStyle(fontFamily = PlusJakartaFont, fontWeight = FontWeight.SemiBold, fontSize = 14.sp, lineHeight = 18.sp),
    labelMedium = TextStyle(fontFamily = PlusJakartaFont, fontWeight = FontWeight.SemiBold, fontSize = 12.sp, lineHeight = 16.sp),
    labelSmall = TextStyle(fontFamily = PlusJakartaFont, fontWeight = FontWeight.Medium, fontSize = 11.sp, lineHeight = 14.sp)
)

private val PupShapes = Shapes(
    small = RoundedCornerShape(12.dp),
    medium = RoundedCornerShape(18.dp),
    large = RoundedCornerShape(22.dp),
    extraLarge = RoundedCornerShape(28.dp)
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
