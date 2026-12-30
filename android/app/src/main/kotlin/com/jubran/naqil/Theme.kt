package com.jubran.naqil

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.unit.LayoutDirection

// Teal is this device, amber is the other one: the two arrows of the icon.
private val light = lightColorScheme(
    primary = Color(0xFF0B5D5E), onPrimary = Color.White,
    primaryContainer = Color(0xFFD3EAE8), onPrimaryContainer = Color(0xFF063B3C),
    secondary = Color(0xFF8A5A00), onSecondary = Color.White,
    secondaryContainer = Color(0xFFFBE6BC), onSecondaryContainer = Color(0xFF4A3000),
    background = Color(0xFFF4F7F6), onBackground = Color(0xFF14201F),
    surface = Color(0xFFF4F7F6), onSurface = Color(0xFF14201F),
    surfaceVariant = Color(0xFFE3EAE8), onSurfaceVariant = Color(0xFF4B5B59),
    surfaceContainerLowest = Color.White, surfaceContainerLow = Color.White, surfaceContainer = Color.White,
    surfaceContainerHigh = Color.White, surfaceContainerHighest = Color(0xFFE3EAE8),
    outline = Color(0xFF7A8A88), outlineVariant = Color(0xFFD0DAD8),
    error = Color(0xFFB3261E), onError = Color.White,
)

private val dark = darkColorScheme(
    primary = Color(0xFF7FD1CC), onPrimary = Color(0xFF003736),
    primaryContainer = Color(0xFF12494A), onPrimaryContainer = Color(0xFFCDEEEB),
    secondary = Color(0xFFF4B942), onSecondary = Color(0xFF3F2A00),
    secondaryContainer = Color(0xFF4F3A0C), onSecondaryContainer = Color(0xFFFBE6BC),
    background = Color(0xFF0C1514), onBackground = Color(0xFFE2EAE8),
    surface = Color(0xFF0C1514), onSurface = Color(0xFFE2EAE8),
    surfaceVariant = Color(0xFF263331), onSurfaceVariant = Color(0xFFA9B9B6),
    surfaceContainerLowest = Color(0xFF081010), surfaceContainerLow = Color(0xFF162220), surfaceContainer = Color(0xFF162220),
    surfaceContainerHigh = Color(0xFF1B2927), surfaceContainerHighest = Color(0xFF263331),
    outline = Color(0xFF7F908D), outlineVariant = Color(0xFF2E3D3B),
    error = Color(0xFFF2B8B5), onError = Color(0xFF601410),
)

@Composable
fun NaqilTheme(content: @Composable () -> Unit) {
    MaterialTheme(colorScheme = if (isSystemInDarkTheme()) dark else light) {
        // The app speaks Arabic whatever the phone's language is.
        CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Rtl, content = content)
    }
}
