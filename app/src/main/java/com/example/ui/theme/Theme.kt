package com.example.ui.theme

import android.os.Build
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.dynamicLightColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext

private val AimGuideDarkScheme = darkColorScheme(
    primary = CyanLaser,
    onPrimary = CyanLaserDark,
    primaryContainer = Color(0xFF0A3B36),
    onPrimaryContainer = Color(0xFF9DF7EE),
    secondary = AmberCue,
    onSecondary = AmberCueDark,
    secondaryContainer = Color(0xFF3E2D06),
    onSecondaryContainer = Color(0xFFFFDF9B),
    tertiary = EmeraldLive,
    onTertiary = Color(0xFF003823),
    error = CoralAlert,
    onError = Color(0xFF4F0014),
    errorContainer = CoralAlertContainer,
    onErrorContainer = Color(0xFFFFD9DF),
    background = FeltVoid,
    onBackground = TextPrimary,
    surface = FeltDeep,
    onSurface = TextPrimary,
    surfaceVariant = FeltCard,
    onSurfaceVariant = TextSecondary,
    outline = FeltBorder
)

private val AimGuideLightScheme = lightColorScheme(
    primary = Color(0xFF006B63),
    onPrimary = Color.White,
    primaryContainer = Color(0xFFB5F2EB),
    onPrimaryContainer = Color(0xFF00201D),
    secondary = Color(0xFF8C6200),
    onSecondary = Color.White,
    secondaryContainer = Color(0xFFFFE1A3),
    onSecondaryContainer = Color(0xFF2B1C00),
    tertiary = Color(0xFF0A7D53),
    error = Color(0xFFBA1A3A),
    errorContainer = Color(0xFFFFDAD9),
    onErrorContainer = Color(0xFF41000B),
    background = Color(0xFFF3F8F5),
    onBackground = Color(0xFF0F1F18),
    surface = Color(0xFFFAFDFB),
    onSurface = Color(0xFF0F1F18),
    surfaceVariant = Color(0xFFE1ECE6),
    onSurfaceVariant = Color(0xFF3C5449),
    outline = Color(0xFF8BA89A)
)

@Composable
fun AimGuideTheme(
    darkTheme: Boolean = true,
    dynamicColor: Boolean = false,
    content: @Composable () -> Unit
) {
    val colorScheme = when {
        dynamicColor && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S -> {
            val context = LocalContext.current
            if (darkTheme) dynamicDarkColorScheme(context) else dynamicLightColorScheme(context)
        }
        darkTheme -> AimGuideDarkScheme
        else -> AimGuideLightScheme
    }

    MaterialTheme(
        colorScheme = colorScheme,
        typography = Typography,
        content = content
    )
}
