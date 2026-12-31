// Copyright 2023, Christopher Banes and the Haze project contributors
// SPDX-License-Identifier: Apache-2.0
// Modified for blur-compose: Android-only source set, internal rendering namespace and identifiers.

@file:OptIn(ExperimentalGlassApi::class)

package blur.compose.internal.rendering

import android.os.Build
import androidx.annotation.RequiresApi
import androidx.compose.runtime.Stable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.layer.GraphicsLayer
import androidx.compose.ui.graphics.layer.drawLayer
import androidx.compose.ui.node.ModifierNodeElement
import androidx.compose.ui.node.currentValueOf
import androidx.compose.ui.platform.InspectorInfo
import androidx.compose.ui.platform.LocalGraphicsContext
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.takeOrElse
import blur.compose.internal.rendering.GlassEffectNode.Companion.TAG
import kotlin.jvm.JvmInline
import kotlin.math.ceil
import kotlin.math.max
import kotlin.math.min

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

  /** Monotonic or packed redraw key to trigger lightweight draw invalidation without rebuilding RenderEffect. */
  var redrawKey: Long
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

@OptIn(ExperimentalGlassApi::class)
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

private const val USE_RUNTIME_SHADER = true

@RequiresApi(31)
internal fun GlassEffectNode.drawProgressiveEffect(
  drawScope: DrawScope,
  progressive: GlassProgressive,
  contentLayer: GraphicsLayer,
) {
  if (USE_RUNTIME_SHADER && Build.VERSION.SDK_INT >= 33) {
    with(drawScope) {
      contentLayer.renderEffect = getOrCreateRenderEffect(progressive = progressive)
      contentLayer.alpha = alpha

      // Finally draw the layer
      drawLayer(contentLayer)
    }
  } else if (progressive is GlassProgressive.LinearGradient && !progressive.preferPerformance) {
    // If it's a linear gradient, and the 'preferPerformance' flag is not enabled, we can use
    // our slow approximated version
    drawLinearGradientProgressiveEffectUsingLayers(
      drawScope = drawScope,
      progressive = progressive,
      contentLayer = contentLayer,
    )
  } else {
    // Otherwise we convert it to a mask
    with(drawScope) {
      contentLayer.renderEffect = getOrCreateRenderEffect(mask = progressive.asBrush())
      contentLayer.alpha = alpha

      // Finally draw the layer
      drawLayer(contentLayer)
    }
  }
}

private fun GlassEffectNode.drawLinearGradientProgressiveEffectUsingLayers(
  drawScope: DrawScope,
  progressive: GlassProgressive.LinearGradient,
  contentLayer: GraphicsLayer,
) = with(drawScope) {
  require(progressive.startIntensity in 0f..1f)
  require(progressive.endIntensity in 0f..1f)

  // Here we're going to calculate an appropriate amount of steps for the length.
  // We use a calculation of 60dp per step, which is a good balance between
  // quality vs performance
  val stepHeightPx = with(drawContext.density) { 60.dp.toPx() }
  val length = calculateLength(progressive.start, progressive.end, size)
  val steps = ceil(length / stepHeightPx).toInt().coerceAtLeast(2)

  val graphicsContext = currentValueOf(LocalGraphicsContext)

  val seq = when {
    progressive.endIntensity >= progressive.startIntensity -> 0..steps
    else -> steps downTo 0
  }

  val tints = resolveTints()
  val noiseFactor = resolveNoiseFactor()
  val blurRadius = resolveBlurRadius().takeOrElse { 0.dp } * calculateInputScaleFactor()

  for (i in seq) {
    val fraction = i / steps.toFloat()
    val intensity = lerp(
      progressive.startIntensity,
      progressive.endIntensity,
      progressive.easing.transform(fraction),
    )

    val layer = graphicsContext.createGraphicsLayer()
    layer.record(contentLayer.size) {
      drawLayer(contentLayer)
    }

    log(TAG) {
      "drawProgressiveEffect. " +
        "step=$i, " +
        "fraction=$fraction, " +
        "intensity=$intensity"
    }

    val min = min(progressive.startIntensity, progressive.endIntensity)
    val max = max(progressive.startIntensity, progressive.endIntensity)

    layer.renderEffect = getOrCreateRenderEffect(
      blurRadius = blurRadius * intensity,
      noiseFactor = noiseFactor,
      tints = tints,
      tintAlphaModulate = intensity,
      mask = Brush.linearGradient(
        lerp(min, max, (i - 2f) / steps) to Color.Transparent,
        lerp(min, max, (i - 1f) / steps) to Color.Black,
        lerp(min, max, (i + 0f) / steps) to Color.Black,
        lerp(min, max, (i + 1f) / steps) to Color.Transparent,
        start = progressive.start,
        end = progressive.end,
      ),
    )
    layer.alpha = alpha

    // Since we included a border around the content, we need to translate so that
    // we don't see it (but it still affects the RenderEffect)
    drawLayer(layer)

    graphicsContext.releaseGraphicsLayer(layer)
  }
}
