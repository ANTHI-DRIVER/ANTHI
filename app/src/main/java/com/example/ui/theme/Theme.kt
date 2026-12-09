package com.example.ui.theme

import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.unit.dp

private val DarkColorScheme =
  darkColorScheme(
    primary = VoltEmerald,
    onPrimary = OnVoltEmerald,
    primaryContainer = VoltContainer,
    onPrimaryContainer = VoltEmerald,
    secondary = AmberSignal,
    onSecondary = OnAmberSignal,
    secondaryContainer = AmberContainer,
    onSecondaryContainer = AmberSignal,
    error = CrimsonAlert,
    onError = OnCrimsonAlert,
    errorContainer = CrimsonContainer,
    onErrorContainer = CrimsonAlert,
    background = ObsidianBg,
    onBackground = TextPrimaryDark,
    surface = SlateSurface,
    onSurface = TextPrimaryDark,
    surfaceVariant = SlateSurfaceVariant,
    onSurfaceVariant = TextSecondaryDark,
    outline = SlateOutline,
  )

private val LightColorScheme =
  lightColorScheme(
    primary = DaylightPrimary,
    onPrimary = DaylightSurface,
    primaryContainer = DaylightPrimaryContainer,
    onPrimaryContainer = DaylightPrimary,
    secondary = DaylightSecondary,
    onSecondary = DaylightSurface,
    secondaryContainer = DaylightSecondaryContainer,
    onSecondaryContainer = DaylightSecondary,
    error = CrimsonAlert,
    onError = OnCrimsonAlert,
    errorContainer = ColorTokens.ErrorContainerLight,
    onErrorContainer = ColorTokens.ErrorTextLight,
    background = DaylightBg,
    onBackground = TextPrimaryLight,
    surface = DaylightSurface,
    onSurface = TextPrimaryLight,
    surfaceVariant = DaylightSurfaceVariant,
    onSurfaceVariant = TextSecondaryLight,
    outline = DaylightOutline,
  )

private object ColorTokens {
  val ErrorContainerLight = androidx.compose.ui.graphics.Color(0xFFFFE5E8)
  val ErrorTextLight = androidx.compose.ui.graphics.Color(0xFFB00020)
}

private val AppShapes =
  Shapes(
    small = RoundedCornerShape(10.dp),
    medium = RoundedCornerShape(16.dp),
    large = RoundedCornerShape(24.dp),
  )

@Composable
fun RutaPilotTheme(
  darkTheme: Boolean = true,
  content: @Composable () -> Unit,
) {
  val colorScheme = if (darkTheme) DarkColorScheme else LightColorScheme
  MaterialTheme(
    colorScheme = colorScheme,
    typography = Typography,
    shapes = AppShapes,
    content = content,
  )
}
