package com.phequals7.muesli.theme

import androidx.compose.material3.Typography
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp
import com.phequals7.muesli.R

/**
 * Bundled Nunito Sans family (ported from muesli-ios Shared/Fonts/).
 * All six static faces match the macOS/iOS typography system.
 */
val NunitoSansFontFamily =
  FontFamily(
    Font(resId = R.font.nunito_sans_regular, weight = FontWeight.Normal, style = FontStyle.Normal),
    Font(resId = R.font.nunito_sans_medium, weight = FontWeight.Medium, style = FontStyle.Normal),
    Font(resId = R.font.nunito_sans_semibold, weight = FontWeight.SemiBold, style = FontStyle.Normal),
    Font(resId = R.font.nunito_sans_bold, weight = FontWeight.Bold, style = FontStyle.Normal),
    Font(resId = R.font.nunito_sans_italic, weight = FontWeight.Normal, style = FontStyle.Italic),
    Font(resId = R.font.nunito_sans_bold_italic, weight = FontWeight.Bold, style = FontStyle.Italic),
  )

/**
 * Semantic typography roles matching muesli-ios Shared/MuesliTheme.swift.
 * Use these roles directly on custom Muesli surfaces for parity with iOS.
 */
object MuesliTypography {
  /** 28sp Bold — screen titles. */
  val title1 =
    TextStyle(
      fontFamily = NunitoSansFontFamily,
      fontWeight = FontWeight.Bold,
      fontSize = 28.sp,
      lineHeight = 34.sp,
      letterSpacing = (-0.5).sp,
    )

  /** 22sp SemiBold — section titles & brand header. */
  val title2 =
    TextStyle(
      fontFamily = NunitoSansFontFamily,
      fontWeight = FontWeight.SemiBold,
      fontSize = 22.sp,
      lineHeight = 28.sp,
      letterSpacing = (-0.4).sp,
    )

  /** 19sp SemiBold — smaller titles & sidebar header. */
  val title3 =
    TextStyle(
      fontFamily = NunitoSansFontFamily,
      fontWeight = FontWeight.SemiBold,
      fontSize = 19.sp,
      lineHeight = 24.sp,
      letterSpacing = (-0.25).sp,
    )

  /** 16sp SemiBold — card headers, buttons, row titles. */
  val headline =
    TextStyle(
      fontFamily = NunitoSansFontFamily,
      fontWeight = FontWeight.SemiBold,
      fontSize = 16.sp,
      lineHeight = 21.sp,
      letterSpacing = (-0.15).sp,
    )

  /** 16sp Regular — general body copy. */
  val body =
    TextStyle(
      fontFamily = NunitoSansFontFamily,
      fontWeight = FontWeight.Normal,
      fontSize = 16.sp,
      lineHeight = 22.sp,
      letterSpacing = (-0.1).sp,
    )

  /** 17sp Regular — transcript reading text. */
  val transcript =
    TextStyle(
      fontFamily = NunitoSansFontFamily,
      fontWeight = FontWeight.Normal,
      fontSize = 17.sp,
      lineHeight = 24.sp,
      letterSpacing = (-0.15).sp,
    )

  /** 15sp Regular — secondary descriptions & metadata. */
  val callout =
    TextStyle(
      fontFamily = NunitoSansFontFamily,
      fontWeight = FontWeight.Normal,
      fontSize = 15.sp,
      lineHeight = 20.sp,
      letterSpacing = (-0.1).sp,
    )

  /** 13sp Regular — helper text & timestamps. */
  val caption =
    TextStyle(
      fontFamily = NunitoSansFontFamily,
      fontWeight = FontWeight.Normal,
      fontSize = 13.sp,
      lineHeight = 18.sp,
      letterSpacing = 0.1.sp,
    )

  /** 13sp Medium — tab labels & emphasized helper text. */
  val captionMedium =
    TextStyle(
      fontFamily = NunitoSansFontFamily,
      fontWeight = FontWeight.Medium,
      fontSize = 13.sp,
      lineHeight = 18.sp,
      letterSpacing = 0.1.sp,
    )
}

// Material 3 Typography backed by Nunito Sans and aligned with MuesliTypography.
val Typography =
  Typography(
    displayLarge = MuesliTypography.title1,
    displayMedium = MuesliTypography.title1,
    displaySmall = MuesliTypography.title1,
    headlineLarge = MuesliTypography.title1,
    headlineMedium = MuesliTypography.title2,
    headlineSmall = MuesliTypography.title3,
    titleLarge = MuesliTypography.title2,
    titleMedium = MuesliTypography.headline,
    titleSmall = MuesliTypography.captionMedium,
    bodyLarge = MuesliTypography.transcript,
    bodyMedium = MuesliTypography.body,
    bodySmall = MuesliTypography.callout,
    labelLarge =
      TextStyle(
        fontFamily = NunitoSansFontFamily,
        fontWeight = FontWeight.Medium,
        fontSize = 14.sp,
        lineHeight = 20.sp,
        letterSpacing = 0.1.sp,
      ),
    labelMedium = MuesliTypography.captionMedium,
    labelSmall = MuesliTypography.caption,
  )
