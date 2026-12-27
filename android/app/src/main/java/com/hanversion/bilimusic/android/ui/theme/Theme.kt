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
internal val BiliPink = Color(0xFFFB7299)
private val BiliPinkDark = Color(0xFFFF89AB)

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
    background = Color.White,
    onBackground = Color(0xFF151518),
    surface = Color.White,
    onSurface = Color(0xFF151518),
    surfaceVariant = Color(0xFFF0F0F4),
    onSurfaceVariant = Color(0xFF6E6E78),
    surfaceContainer = Color(0xFFF5F5F8),
    surfaceContainerLow = Color(0xFFF8F8FB),
    outline = Color(0xFF8C8C95),
    outlineVariant = Color(0xFFDCDCE1),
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
    background = Color(0xFF0A0A0E),
    onBackground = Color(0xFFF6F6FA),
    surface = Color(0xFF0A0A0E),
    onSurface = Color(0xFFF6F6FA),
    surfaceVariant = Color(0xFF28282E),
    onSurfaceVariant = Color(0xFFA9A9B2),
    surfaceContainer = Color(0xFF202026),
    surfaceContainerLow = Color(0xFF19191E),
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
