// Copyright 2024, Christopher Banes and the Haze project contributors
// SPDX-License-Identifier: Apache-2.0
// Modified for blur-compose: Android-only source set, internal rendering namespace and identifiers.

package blur.compose.internal.rendering

import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color

internal fun GlassProgressive.asBrush(numStops: Int = 20): Brush? = when (this) {
  is GlassProgressive.LinearGradient -> asBrush(numStops)
  is GlassProgressive.RadialGradient -> asBrush(numStops)
  else -> null
}

private fun GlassProgressive.LinearGradient.asBrush(numStops: Int = 20): Brush =
  Brush.linearGradient(
    colors = List(numStops) { i ->
      val x = i * 1f / (numStops - 1)
      Color.Magenta.copy(alpha = lerp(startIntensity, endIntensity, easing.transform(x)))
    },
    start = start,
    end = end,
  )

private fun GlassProgressive.RadialGradient.asBrush(numStops: Int = 20): Brush =
  Brush.radialGradient(
    colors = List(numStops) { i ->
      val x = i * 1f / (numStops - 1)
      Color.Magenta.copy(alpha = lerp(centerIntensity, radiusIntensity, easing.transform(x)))
    },
    center = center,
    radius = radius,
  )
