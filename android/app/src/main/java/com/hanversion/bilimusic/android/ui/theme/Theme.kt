package com.hanversion.bilimusic.android.ui.theme

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp
import com.hanversion.bilimusic.android.model.ThemeMode

/** B 站粉作为主色，背景保持 Apple Music 式的安静与透亮。 */
private val BiliPink = Color(0xFFFB7299)
private val BiliPinkDark = Color(0xFFFFB1C5)

private val LightColors = lightColorScheme(
    primary = BiliPink,
    onPrimary = Color.White,
    primaryContainer = Color(0xFFFFD9E2),
    onPrimaryContainer = Color(0xFF3E001D),
    secondary = Color(0xFF74556A),
    onSecondary = Color.White,
    secondaryContainer = Color(0xFFFFD8EC),
    onSecondaryContainer = Color(0xFF2B1222),
    tertiary = Color(0xFF7C5635),
    background = Color(0xFFFBF8F9),
    onBackground = Color(0xFF1F1A1C),
    surface = Color(0xFFFBF8F9),
    onSurface = Color(0xFF1F1A1C),
    surfaceVariant = Color(0xFFF2DDE3),
    onSurfaceVariant = Color(0xFF514347),
    outline = Color(0xFF837377),
    outlineVariant = Color(0xFFD5C2C6),
    error = Color(0xFFBA1A1A),
)

private val DarkColors = darkColorScheme(
    primary = BiliPinkDark,
    onPrimary = Color(0xFF5E1132),
    primaryContainer = Color(0xFF7B2949),
    onPrimaryContainer = Color(0xFFFFD9E2),
    secondary = Color(0xFFE3BDD3),
    onSecondary = Color(0xFF422738),
    secondaryContainer = Color(0xFF5A3D4F),
    onSecondaryContainer = Color(0xFFFFD8EC),
    tertiary = Color(0xFFEFBD94),
    background = Color(0xFF141113),
    onBackground = Color(0xFFE9E0E2),
    surface = Color(0xFF141113),
    onSurface = Color(0xFFE9E0E2),
    surfaceVariant = Color(0xFF514347),
    onSurfaceVariant = Color(0xFFD5C2C6),
    outline = Color(0xFF9E8C90),
    outlineVariant = Color(0xFF514347),
    error = Color(0xFFFFB4AB),
)

private val AppTypography = Typography().let { base ->
    base.copy(
        headlineMedium = base.headlineMedium.copy(fontWeight = FontWeight.Bold),
        titleLarge = base.titleLarge.copy(fontWeight = FontWeight.SemiBold),
        titleMedium = base.titleMedium.copy(fontWeight = FontWeight.SemiBold),
        labelLarge = base.labelLarge.copy(fontWeight = FontWeight.Medium),
        bodySmall = TextStyle(fontSize = 12.sp, lineHeight = 16.sp),
    )
}

@Composable
fun BiliMusicTheme(
    themeMode: ThemeMode = ThemeMode.SYSTEM,
    content: @Composable () -> Unit,
) {
    val dark = when (themeMode) {
        ThemeMode.LIGHT -> false
        ThemeMode.DARK -> true
        ThemeMode.SYSTEM -> isSystemInDarkTheme()
    }
    MaterialTheme(
        colorScheme = if (dark) DarkColors else LightColors,
        typography = AppTypography,
        content = content,
    )
}
