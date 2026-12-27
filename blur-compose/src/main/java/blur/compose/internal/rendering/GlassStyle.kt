// Copyright 2024, Christopher Banes and the Haze project contributors
// SPDX-License-Identifier: Apache-2.0
// Modified for blur-compose: Android-only source set, internal rendering namespace and identifiers.

package blur.compose.internal.rendering

import androidx.compose.runtime.Immutable
import androidx.compose.runtime.ProvidableCompositionLocal
import androidx.compose.runtime.Stable
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.isSpecified
import androidx.compose.ui.unit.Dp

/**
 * A [ProvidableCompositionLocal] which provides the default [GlassStyle] for all [glassEffect]
 * layout nodes placed within this composition local's content.
 *
 * There are precedence rules to how each styling property is applied. The order of precedence
 * for each property are as follows:
 *
 *  - Value set in [GlassEffectScope], if specified.
 *  - Value set in style provided to [glassEffect] (or [GlassEffectScope.style]), if specified.
 *  - Value set in this composition local.
 */
internal val LocalGlassStyle: ProvidableCompositionLocal<GlassStyle> =
  compositionLocalOf { GlassStyle.Unspecified }

/**
 * A holder for the style properties used by Glass.
 *
 * Can be set via [glassSource] and [glassEffect].
 *
 * @property backgroundColor Color to draw behind the blurred content. Ideally should be opaque
 * so that the original content is not visible behind. Typically this would be
 * `MaterialTheme.colorScheme.surface` or similar.
 * @property tints The [GlassTint]s to apply to the blurred content.
 * @property blurRadius Radius of the blur.
 * @property noiseFactor Amount of noise applied to the content, in the range `0f` to `1f`.
 * Anything outside of that range will be clamped.
 * @property fallbackTint The [GlassTint] to use when Glass uses the fallback scrim functionality.
 * In this scenario, the tints provided in [tints] are ignored.
 */
@Immutable
internal data class GlassStyle(
  val backgroundColor: Color = Color.Unspecified,
  val tints: List<GlassTint> = emptyList(),
  val blurRadius: Dp = Dp.Unspecified,
  val noiseFactor: Float = -1f,
  val fallbackTint: GlassTint = GlassTint.Unspecified,
) {
  constructor(
    backgroundColor: Color = Color.Unspecified,
    tint: GlassTint? = null,
    blurRadius: Dp = Dp.Unspecified,
    noiseFactor: Float = -1f,
    fallbackTint: GlassTint = GlassTint.Unspecified,
  ) : this(
    backgroundColor = backgroundColor,
    tints = listOfNotNull(tint),
    blurRadius = blurRadius,
    noiseFactor = noiseFactor,
    fallbackTint = fallbackTint,
  )

  companion object {
    val Unspecified: GlassStyle = GlassStyle(tints = emptyList())
  }
}

/**
 * Describes a 'tint' drawn by the glass effect.
 *
 * Ideally this class would be a sealed class, but unfortunately that would require breaking the
 * API so we need to use this merged class for v1.x.
 */
@ExposedCopyVisibility
@Stable
internal data class GlassTint internal constructor(
  val color: Color,
  val blendMode: BlendMode,
  val brush: Brush?,
) {
  constructor(color: Color, blendMode: BlendMode = BlendMode.SrcOver) : this(color = color, brush = null, blendMode = blendMode)

  constructor(brush: Brush, blendMode: BlendMode = BlendMode.SrcOver) : this(color = Color.Unspecified, brush = brush, blendMode = blendMode)

  companion object {
    val Unspecified: GlassTint = GlassTint(Color.Unspecified, BlendMode.SrcOver, null)
  }

  val isSpecified: Boolean get() = color.isSpecified || brush != null
}

internal inline fun Float.takeOrElse(block: () -> Float): Float =
  if (this in 0f..1f) this else block()
