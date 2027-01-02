@file:OptIn(ExperimentalTextApi::class)

package com.jiushuin.miniwindow.ui

import androidx.compose.ui.text.ExperimentalTextApi
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontVariation
import androidx.compose.ui.text.font.FontWeight
import com.jiushuin.miniwindow.R

internal val GoogleSansFontFamily: FontFamily = FontFamily(
    Font(
        resId = R.font.google_sans,
        weight = FontWeight.Normal,
        style = FontStyle.Normal,
        variationSettings = FontVariation.Settings(
            FontVariation.weight(400),
            FontVariation.Setting("opsz", 18f),
        ),
    ),
    Font(
        resId = R.font.google_sans,
        weight = FontWeight.Medium,
        style = FontStyle.Normal,
        variationSettings = FontVariation.Settings(
            FontVariation.weight(500),
            FontVariation.Setting("opsz", 18f),
        ),
    ),
    Font(
        resId = R.font.google_sans,
        weight = FontWeight.SemiBold,
        style = FontStyle.Normal,
        variationSettings = FontVariation.Settings(
            FontVariation.weight(600),
            FontVariation.Setting("opsz", 18f),
        ),
    ),
    Font(
        resId = R.font.google_sans,
        weight = FontWeight.Bold,
        style = FontStyle.Normal,
        variationSettings = FontVariation.Settings(
            FontVariation.weight(700),
            FontVariation.Setting("opsz", 18f),
        ),
    ),
)
