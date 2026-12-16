package com.lokalapps.sdk.calling.demo.ui.theme

import com.lokalapps.sdk.calling.demo.presentation.Tone

import androidx.compose.material3.lightColorScheme
import androidx.compose.ui.graphics.Color

/** The Payment demo's palette, so both demos look like one family. */
internal object DemoColors {
    val Ink = Color(0xFF111827)
    val Body = Color(0xFF344054)
    val Muted = Color(0xFF667085)
    val Paper = Color(0xFFF5F7FA)
    val White = Color(0xFFFFFFFF)
    val Line = Color(0xFFD8DEE8)
    val Navy = Color(0xFF101C3A)
    val NavyRaised = Color(0xFF22345E)
    val NavyLine = Color(0xFF34466D)
    val Blue = Color(0xFF2854C5)
    val BlueSoft = Color(0xFFE9EFFF)
    val BlueBorder = Color(0xFFB9C7EA)
    val Green = Color(0xFF147A55)
    val GreenSoft = Color(0xFFE5F5EE)
    val Amber = Color(0xFF9A6700)
    val AmberSoft = Color(0xFFFFF4D6)
    val Red = Color(0xFFB42318)
    val RedSoft = Color(0xFFFEECEB)
    /** Text on the navy header and in raw-JSON blocks. */
    val OnNavy = Color(0xFFE6ECFF)
    val OnNavyMuted = Color(0xFF93A4CB)
    val Code = Color(0xFFDDE6FF)
}

internal val demoColorScheme = lightColorScheme(
    primary = DemoColors.Blue, onPrimary = DemoColors.White,
    background = DemoColors.Paper, onBackground = DemoColors.Ink,
    surface = DemoColors.White, onSurface = DemoColors.Ink,
    secondary = DemoColors.Muted, error = DemoColors.Red,
)

/** Each tone's soft background. */
internal val Tone.background: Color get() = when (this) {
    Tone.GOOD -> DemoColors.GreenSoft
    Tone.INFO -> DemoColors.BlueSoft
    Tone.WARN -> DemoColors.AmberSoft
    Tone.BAD -> DemoColors.RedSoft
    Tone.NEUTRAL -> Color(0xFFEEF1F5)
}

/** Each tone's strong text colour. */
internal val Tone.foreground: Color get() = when (this) {
    Tone.GOOD -> DemoColors.Green
    Tone.INFO -> DemoColors.Blue
    Tone.WARN -> DemoColors.Amber
    Tone.BAD -> DemoColors.Red
    Tone.NEUTRAL -> DemoColors.Muted
}
