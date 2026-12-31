// Copyright 2024, Christopher Banes and the Haze project contributors
// SPDX-License-Identifier: Apache-2.0
// Modified for blur-compose: Android-only source set, internal rendering namespace and identifiers.

package blur.compose.internal.rendering

import kotlin.math.PI

/**
 * Adapted from https://www.shadertoy.com/view/Mtl3Rj
 */
internal const val BLUR_SKSL = """
  uniform shader content;
  // 0 for horizontal pass, 1 for vertical
  uniform int direction;
  uniform half blurRadius;
  uniform float4 crop;
  uniform shader mask;

  const int maxRadius = 150;
  const half2 directionHorizontal = half2(1.0, 0.0);
  const half2 directionVertical = half2(0.0, 1.0);

  half gaussian(half x, half sigma) {
    return exp(-(x * x) / (2.0 * sigma * sigma)) / (2.0 * ${PI.toFloat()} * sigma * sigma);
  }

  half4 blur(vec2 coord, half radius) {
    if (radius < half(0.01)) {
      return content.eval(coord);
    }
    half2 directionVec = direction == 0 ? directionHorizontal : directionVertical;
    half sigma = max(radius / half(2.0), half(0.5));

    half weight = gaussian(half(0.0), sigma);
    half4 result = weight * content.eval(coord);
    half weightSum = weight;

    // We need to use a constant max size Skia to know the size of the program. We use a large
    // number, along with a break
    for (int i = 1; i <= maxRadius; i++) {
      half halfI = half(i);
      if (halfI - half(1.0) >= radius) { break; }

      half tapScale = clamp(radius - halfI + half(1.0), half(0.0), half(1.0));
      half weight = gaussian(halfI, sigma) * tapScale;
      half2 offset = halfI * directionVec;

      vec2 newCoord = coord - offset;
      if (newCoord.x >= crop[0] && newCoord.y >= crop[1]) {
        result += weight * content.eval(newCoord);
        weightSum += weight;
      }

      newCoord = coord + offset;
      if (newCoord.x < crop[2] && newCoord.y < crop[3]) {
        result += weight * content.eval(newCoord);
        weightSum += weight;
      }
    }

    result /= weightSum;
    return result;
  }

  half4 main(vec2 coord) {
    half intensity = mask.eval(coord).a;
    return blur(coord, mix(0.0, blurRadius, intensity));
  }
"""
