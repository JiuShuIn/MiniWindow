// Copyright 2023, Christopher Banes and the Haze project contributors
// SPDX-License-Identifier: Apache-2.0
// Modified for blur-compose: Android-only source set, internal rendering namespace and identifiers.

package blur.compose.internal.rendering

import androidx.compose.runtime.Stable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.node.ModifierNodeElement
import androidx.compose.ui.platform.InspectorInfo
import androidx.compose.ui.unit.Dp
import kotlin.jvm.JvmInline

@Deprecated(
  message = "Renamed to GlassEffectScope",
  replaceWith = ReplaceWith(
    "GlassEffectScope",
    "blur.compose.internal.rendering.GlassEffectScope",
  ),
)
internal interface GlassChildScope : GlassEffectScope

internal interface GlassEffectScope {

  /**
   * Whether the blur effect is enabled or not, when running on platforms which support blurring.
   *
   * When set to `false` a scrim effect will be used. When set to `true`, and running on a platform
   * which does not support blurring, a scrim effect will be used.
   *
   * Defaults to [GlassDefaults.blurEnabled].
   */
  var blurEnabled: Boolean

  /**
   * The opacity that the overall effect will drawn with, in the range of 0..1.
   */
  var alpha: Float

  /**
   * Style set on this specific [GlassEffectNode].
   *
   * There are precedence rules to how each styling property is applied. The order of precedence
   * for each property are as follows:
   *
   *  - Property value set in [GlassEffectScope], if specified.
   *  - Value set here in [GlassEffectScope.style], if specified.
   *  - Value set in the [LocalGlassStyle] composition local.
   */
  var style: GlassStyle

  /**
   * Optional alpha mask which allows effects such as fading via a
   * [Brush.verticalGradient] or similar. This is only applied when [progressive] is null.
   *
   * An alpha mask provides a similar effect as that provided as [GlassProgressive], in a more
   * performant way, but may provide a less pleasing visual result.
   */
  var mask: Brush?

  /**
   * Color to draw behind the blurred content. Ideally should be opaque
   * so that the original content is not visible behind. Typically this would be
   * `MaterialTheme.colorScheme.surface` or similar.
   *
   * There are precedence rules to how this styling property is applied:
   *
   *  - This property value, if specified.
   *  - [GlassStyle.backgroundColor] value set in [style], if specified.
   *  - [GlassStyle.backgroundColor] value set in the [LocalGlassStyle] composition local.
   */
  var backgroundColor: Color

  /**
   * The [GlassTint]s to apply to the blurred content.
   *
   * There are precedence rules to how this styling property is applied:
   *
   *  - This property value, if not empty.
   *  - [GlassStyle.tints] value set in [style], if not empty.
   *  - [GlassStyle.tints] value set in the [LocalGlassStyle] composition local.
   */
  var tints: List<GlassTint>

  /**
   * Radius of the blur.
   *
   * There are precedence rules to how this styling property is applied:
   *
   *  - This property value, if specified.
   *  - [GlassStyle.blurRadius] value set in [style], if specified.
   *  - [GlassStyle.blurRadius] value set in the [LocalGlassStyle] composition local.
   */
  var blurRadius: Dp

  /**
   * Amount of noise applied to the content, in the range `0f` to `1f`.
   * Anything outside of that range will be clamped.
   *
   * There are precedence rules to how this styling property is applied:
   *
   *  - This property value, if in the range 0f..1f.
   *  - [GlassStyle.noiseFactor] value set in [style], if in the range 0f..1f.
   *  - [GlassStyle.noiseFactor] value set in the [LocalGlassStyle] composition local.
   */
  var noiseFactor: Float

  /**
   * The [GlassTint] to use when Glass uses the fallback scrim functionality.
   *
   * There are precedence rules to how this styling property is applied:
   *
   *  - This property value, if specified
   *  - [GlassStyle.fallbackTint] value set in [style], if specified.
   *  - [GlassStyle.fallbackTint] value set in the [LocalGlassStyle] composition local.
   */
  var fallbackTint: GlassTint

  /**
   * Parameters for enabling a progressive (or gradient) blur effect, or null for a uniform
   * blurring effect. Defaults to null.
   *
   * Please note: progressive blurring effects can be expensive, so you should test on a variety
   * of devices to verify that performance is acceptable for your use case. An alternative and
   * more performant way to achieve this effect is via the [mask] parameter, at the cost of
   * visual finesse.
   */
  var progressive: GlassProgressive?

  /**
   * The input scale factor, which needs to be in the range 0 < x <= 1.
   * Defaults to `1.0`, resulting in no scaling.
   *
   * The content will be scaled by this value in both the x and y dimensions, allowing the blur
   * effect to be potentially applied over scaled-down content, before being scaled back up
   * and drawn at the original size.
   *
   * Using a value less than 1.0 **may** improve performance, at the sacrifice of
   * quality and crispness. As always, run your own benchmarks as to whether this
   * compromise is worth it.
   *
   * If you're looking for a good value to experiment with, `0.8` results in a reduction in
   * total resolution of ~35%, while being visually imperceptible to most people (probably).
   *
   * The minimum value I would realistically use is somewhere in the region of
   * `0.5`, which results in the total pixel count being only 25% of the original content. This
   * will likely be visually perceptible different to no scaling, but depending on the styling
   * parameters will still look pleasing to the user.
   *
   * This feature is experimental as it's unclear how much gain it provides. It may be removed
   * some point in the future.
   */
  @ExperimentalGlassApi
  var inputScale: GlassInputScale

  /**
   * A block which controls whether this [glassEffect] should draw the given [GlassArea].
   *
   * When null, the default behavior is that this effect will only draw areas with a
   * [GlassArea.zIndex] less than [ModifierLocalCurrentGlassZIndex].
   */
  @ExperimentalGlassApi
  var canDrawArea: ((GlassArea) -> Boolean)?
}

/**
 * Value classes used for [GlassEffectScope.inputScale].
 */
@ExperimentalGlassApi
internal sealed interface GlassInputScale {
  /**
   * No input scaling. This is functionally the same as `Fixed(1.0f)`
   */
  data object None : GlassInputScale

  /**
   * Automatic input scaling. Glass will attempt to use an appropriate input scale depending on
   * the other settings which have been set. The values used underneath may change in the future.
   */
  data object Auto : GlassInputScale

  /**
   * An input scale which uses a fixed scale factor.
   *
   * @param scale The scale factor, in the range 0 < x <= 1.
   */
  @JvmInline
  value class Fixed(val scale: Float) : GlassInputScale {
    init {
      require(scale > 0f && scale <= 1f) {
        "scale needs to be in the range 0 < x <= 1f"
      }
    }
  }

  companion object {
    /**
     * The default [GlassInputScale] value. Currently this resolves to [GlassInputScale.None] but
     * this may change in the future, probably to [GlassInputScale.Auto].
     */
    @ExperimentalGlassApi
    val Default: GlassInputScale get() = None
  }
}

@Deprecated(
  message = "Renamed to Modifier.glassEffect()",
  replaceWith = ReplaceWith("glassEffect(state, style, block)", "blur.compose.internal.rendering.glassEffect"),
)
@Stable
internal fun Modifier.glassChild(
  state: GlassState,
  style: GlassStyle = GlassStyle.Unspecified,
  block: (GlassEffectScope.() -> Unit)? = null,
): Modifier = glassEffect(state, style, block)

/**
 * Mark this composable as being a Glass child composable.
 *
 * This will update the given [GlassState] whenever the layout is placed, enabling any layouts using
 * [Modifier.glassSource] to blur any content behind the host composable.
 *
 * @param style The [GlassStyle] to use on this content. Any specified values in the given
 * style will override that value from the default style, provided to [glassSource].
 * @param block block on GlassChildScope where you define the styling and visual properties.
 */
@Stable
internal fun Modifier.glassEffect(
  state: GlassState,
  style: GlassStyle = GlassStyle.Unspecified,
  block: (GlassEffectScope.() -> Unit)? = null,
): Modifier = this then GlassEffectNodeElement(state, style, block)

private data class GlassEffectNodeElement(
  val state: GlassState,
  val style: GlassStyle = GlassStyle.Unspecified,
  val block: (GlassEffectScope.() -> Unit)? = null,
) : ModifierNodeElement<GlassEffectNode>() {

  override fun create(): GlassEffectNode = GlassEffectNode(state, style, block)

  override fun update(node: GlassEffectNode) {
    node.state = state
    node.style = style
    node.block = block
    node.update()
  }

  override fun InspectorInfo.inspectableProperties() {
    name = "GlassEffect"
  }
}
