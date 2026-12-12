package com.tiktokstreakbot.ui

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color

object MonoColors {
    val BgDark = Color(0xFF121212)
    val PanelBg = Color(0xFF1A1A1A)
    val Border = Color(0xFF333333)
    val TextWhite = Color(0xFFFFFFFF)
    val TextMuted = Color(0xFF888888)
    val ActiveBg = Color(0xFF2B2B2B)
    val ButtonWhite = Color(0xFFEDEDED)
    val StatusGreen = Color(0xFF16A34A)
    val StatusGreenPulse = Color(0xFF86EFAC)
    val StatusAmber = Color(0xFFF59E0B)
    val StatusRed = Color(0xFFDC2626)
    val StatusRedPulse = Color(0xFFFCA5A5)
    val WarningBg = Color(0xFF2A1F12)
    val WarningBorder = Color(0xFF78350F)
    val UpdateBannerBg = Color(0xFF132318)
}

private val MonochromeScheme = darkColorScheme(
    primary = MonoColors.ButtonWhite,
    onPrimary = MonoColors.BgDark,
    background = MonoColors.BgDark,
    onBackground = MonoColors.TextWhite,
    surface = MonoColors.PanelBg,
    onSurface = MonoColors.TextWhite,
    surfaceVariant = MonoColors.ActiveBg,
    onSurfaceVariant = MonoColors.TextMuted,
    surfaceContainerHighest = MonoColors.ActiveBg,
    outline = MonoColors.Border
)

@Composable
fun TikTokStreakTheme(content: @Composable () -> Unit) {
    MaterialTheme(
        colorScheme = MonochromeScheme,
        content = content
    )
}
