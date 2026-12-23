package com.audiorouter.ui.theme

import androidx.compose.material3.Typography
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontVariation
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.em
import androidx.compose.ui.unit.sp
import com.audiorouter.R

/**
 * Plus Jakarta Sans (SIL Open Font License, licence in assets/licenses): one variable font file
 * (176 KB) for every weight from 300 to 800.
 */
val Jakarta: FontFamily = FontFamily(
    jakarta(FontWeight.Light, 300),
    jakarta(FontWeight.Normal, 400),
    jakarta(FontWeight.Medium, 500),
    jakarta(FontWeight.SemiBold, 600),
    jakarta(FontWeight.Bold, 700),
    jakarta(FontWeight.ExtraBold, 800),
)

private fun jakarta(weight: FontWeight, axis: Int) =
    Font(R.font.plus_jakarta_sans, weight, variationSettings = FontVariation.Settings(FontVariation.weight(axis)))

private fun style(size: Int, line: Int, weight: FontWeight, tracking: Double) = TextStyle(
    fontFamily = Jakarta,
    fontWeight = weight,
    fontSize = size.sp,
    lineHeight = line.sp,
    letterSpacing = tracking.em,
)

/** Tight, confident headings and calm body text. */
internal val AppTypography = Typography(
    displayLarge = style(54, 60, FontWeight.Bold, -0.025),
    displayMedium = style(44, 52, FontWeight.Bold, -0.022),
    displaySmall = style(36, 44, FontWeight.Bold, -0.02),
    headlineLarge = style(32, 40, FontWeight.Bold, -0.018),
    headlineMedium = style(28, 36, FontWeight.Bold, -0.015),
    headlineSmall = style(24, 32, FontWeight.SemiBold, -0.01),
    titleLarge = style(21, 28, FontWeight.SemiBold, -0.006),
    titleMedium = style(16, 24, FontWeight.SemiBold, 0.0),
    titleSmall = style(14, 20, FontWeight.SemiBold, 0.002),
    bodyLarge = style(16, 24, FontWeight.Normal, 0.0),
    bodyMedium = style(14, 20, FontWeight.Normal, 0.004),
    bodySmall = style(12, 17, FontWeight.Medium, 0.01),
    labelLarge = style(14, 20, FontWeight.SemiBold, 0.004),
    labelMedium = style(12, 16, FontWeight.SemiBold, 0.02),
    labelSmall = style(11, 16, FontWeight.SemiBold, 0.03),
)

/** Digits all the same width, so a ticking clock doesn't wobble. */
fun TextStyle.tabular(): TextStyle = copy(fontFeatureSettings = "tnum")
