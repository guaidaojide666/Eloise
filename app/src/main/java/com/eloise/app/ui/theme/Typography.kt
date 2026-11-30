package com.eloise.app.ui.theme

import androidx.compose.material3.Typography
import androidx.compose.ui.text.PlatformTextStyle
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.Hyphens
import androidx.compose.ui.text.style.LineBreak
import androidx.compose.ui.text.style.LineHeightStyle
import androidx.compose.ui.unit.sp
import com.eloise.app.R

/** Bundled Latin faces; Android supplies CJK, IPA or other glyphs missing from these fonts. */
val EloiseBodyFont=FontFamily(
    Font(R.font.source_sans_3_regular,FontWeight.Normal),
    Font(R.font.source_sans_3_medium,FontWeight.Medium),
    Font(R.font.source_sans_3_semibold,FontWeight.SemiBold)
)

private fun uiText(size:Int,height:Int,weight:FontWeight=FontWeight.Normal)=TextStyle(
    fontFamily=EloiseBodyFont,fontWeight=weight,fontSize=size.sp,lineHeight=height.sp,letterSpacing=0.sp,
    platformStyle=PlatformTextStyle(includeFontPadding=false),
    lineHeightStyle=LineHeightStyle(LineHeightStyle.Alignment.Center,LineHeightStyle.Trim.None)
)

val EloiseTypography=Typography(
    displayLarge=uiText(52,60).copy(fontFamily=FontFamily.Serif,letterSpacing=(-.4).sp),
    displayMedium=uiText(42,50).copy(fontFamily=FontFamily.Serif),
    displaySmall=uiText(34,42).copy(fontFamily=FontFamily.Serif),
    headlineLarge=uiText(28,36,FontWeight.Medium),
    headlineMedium=uiText(24,32,FontWeight.Medium),
    headlineSmall=uiText(22,30,FontWeight.SemiBold),
    titleLarge=uiText(20,28,FontWeight.SemiBold),
    titleMedium=uiText(16,24,FontWeight.Medium),
    titleSmall=uiText(14,20,FontWeight.SemiBold),
    bodyLarge=uiText(17,27).copy(lineBreak=LineBreak.Paragraph,hyphens=Hyphens.None),
    bodyMedium=uiText(15,24),
    bodySmall=uiText(13,20),
    labelLarge=uiText(14,20,FontWeight.SemiBold),
    labelMedium=uiText(12,18,FontWeight.Medium),
    labelSmall=uiText(12,18,FontWeight.Medium)
)

/** Stable-width digits for changing durations and counts, without a separate technical-looking font. */
val EloiseNumericText:TextStyle=EloiseTypography.titleLarge.copy(fontFeatureSettings="tnum")
