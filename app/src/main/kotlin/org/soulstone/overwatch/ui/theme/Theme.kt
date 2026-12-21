package org.soulstone.overwatch.ui.theme

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import org.soulstone.overwatch.data.settings.Settings
import org.soulstone.overwatch.fusion.ScanCoverage
import org.soulstone.overwatch.fusion.ThreatLevel

private val DarkColors = darkColorScheme(
    primary = Color(0xFF1FAA59),
    onPrimary = Color.White,
    background = Color(0xFF0B0E12),
    onBackground = Color(0xFFF4F6FA),
    surface = Color(0xFF161A21),
    onSurface = Color(0xFFF4F6FA),
    surfaceVariant = Color(0xFF1E232C),
    onSurfaceVariant = Color(0xFF9AA3B2)
)

private val LightColors = lightColorScheme(
    primary = Color(0xFF1FAA59),
    onPrimary = Color.White,
    background = Color(0xFFF4F6FA),
    onBackground = Color(0xFF0B0E12),
    surface = Color.White,
    onSurface = Color(0xFF0B0E12)
)

object ThreatColors {
    val Green = Color(0xFF1FAA59)
    val Yellow = Color(0xFFF4C20D)
    val Orange = Color(0xFFF26B0F)
    val Red = Color(0xFFD7263D)
    /** Scanning, with nothing found and not every source able to look: neither
     *  the green of "nothing there" nor the dark of a scan that is not running. */
    val Unsure = Color(0xFF7A8494)

    /** The circle's colour while a scan runs. An alert keeps its own colour
     *  whatever else is wrong; only green has to be earned. */
    fun of(level: ThreatLevel, coverage: ScanCoverage): Color = when (level) {
        ThreatLevel.GREEN -> if (coverage.complete) Green else Unsure
        ThreatLevel.YELLOW -> Yellow
        ThreatLevel.ORANGE -> Orange
        ThreatLevel.RED -> Red
    }
}

/** Whether [mode] shows the dark colours, given whether the system is in dark
 *  mode. Shared with MainActivity, which styles the system bars to match. */
fun isDarkTheme(mode: Settings.ThemeMode, systemDark: Boolean): Boolean = when (mode) {
    Settings.ThemeMode.DARK -> true
    Settings.ThemeMode.LIGHT -> false
    Settings.ThemeMode.SYSTEM -> systemDark
}

@Composable
fun OverwatchTheme(
    mode: Settings.ThemeMode = Settings.ThemeMode.DARK,
    content: @Composable () -> Unit
) {
    val dark = isDarkTheme(mode, isSystemInDarkTheme())
    MaterialTheme(
        colorScheme = if (dark) DarkColors else LightColors,
        content = content
    )
}
