// Provided once at the theme root so scrolled rows never repeat luminance math or ContentResolver lookups.
@file:Suppress("ktlint:compose:compositionlocal-allowlist")

package dev.bullskanr.ui.theme

import android.content.Context
import android.provider.Settings
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.dynamicLightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.compose.LifecycleResumeEffect

internal val LocalIsDark = staticCompositionLocalOf { false }
internal val LocalAnimationsOff = staticCompositionLocalOf { false }

/** Material 3 theme with the phone's wallpaper (dynamic) colours, light or dark like the system. */
@Composable
fun BullSkanrTheme(content: @Composable () -> Unit) {
    val context = LocalContext.current
    val dark = isSystemInDarkTheme()
    val scheme = remember(context, dark) { if (dark) dynamicDarkColorScheme(context) else dynamicLightColorScheme(context) }
    // Read up front so the very first frame honours "Remove animations" (AGENTS.md: it must be instant), and again on
    // resume in case it changed while the app was in the background. The system caches this setting, so it's cheap.
    var animOff by remember(context) { mutableStateOf(readAnimationsOff(context)) }
    LifecycleResumeEffect(context) {
        animOff = readAnimationsOff(context)
        onPauseOrDispose { }
    }
    CompositionLocalProvider(LocalIsDark provides dark, LocalAnimationsOff provides animOff) {
        MaterialTheme(colorScheme = scheme, content = content)
    }
}

private fun readAnimationsOff(context: Context): Boolean =
    Settings.Global.getFloat(context.contentResolver, Settings.Global.ANIMATOR_DURATION_SCALE, 1f) == 0f
