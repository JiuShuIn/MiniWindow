// Copyright 2023, Christopher Banes and the Haze project contributors
// SPDX-License-Identifier: Apache-2.0
// Modified for blur-compose: Android-only source set, internal rendering namespace and identifiers.

package blur.compose.internal.rendering

import android.os.Build
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.geometry.isSpecified
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.isSpecified
import androidx.compose.ui.graphics.layer.GraphicsLayer
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.node.ModifierNodeElement
import androidx.compose.ui.platform.InspectorInfo
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

@Stable
internal class GlassState {
  private val _areas = mutableStateListOf<GlassArea>()
  val areas: List<GlassArea> get() = _areas.toList()

  internal fun addArea(area: GlassArea) {
    _areas += area
  }

  internal fun removeArea(area: GlassArea) {
    _areas -= area
  }

  @Deprecated("Inspect areas instead")
  var positionOnScreen: Offset
    get() = areas.firstOrNull()?.positionOnScreen ?: Offset.Unspecified
    set(value) {
      areas.firstOrNull()?.apply {
        positionOnScreen = value
      }
    }

  @Deprecated("Inspect areas instead")
  var contentLayer: GraphicsLayer?
    get() = areas.firstOrNull()?.contentLayer
    set(value) {
      areas.firstOrNull()?.apply {
        contentLayer = value
      }
    }
}

@Stable
internal class GlassArea {

  var positionOnScreen: Offset by mutableStateOf(Offset.Unspecified)
    internal set

  var size: Size by mutableStateOf(Size.Unspecified)
    internal set

  var zIndex: Float by mutableFloatStateOf(0f)
    internal set

  var key: Any? = null
    internal set

  /**
   * The content [GraphicsLayer].
   */
  var contentLayer: GraphicsLayer? by mutableStateOf(null)
    internal set

  internal var coordinates: LayoutCoordinates? = null

  internal val bounds: Rect? get() = when {
    size.isSpecified && positionOnScreen.isSpecified -> Rect(positionOnScreen, size)
    else -> null
  }

  internal var contentDrawing = false

  override fun toString(): String = buildString {
    append("GlassArea(")
    append("positionOnScreen=$positionOnScreen, ")
    append("size=$size, ")
    append("zIndex=$zIndex, ")
    append("contentLayer=$contentLayer, ")
    append("contentDrawing=$contentDrawing")
    append(")")
  }
}

@Deprecated(
  message = "Renamed to Modifier.glassSource()",
  replaceWith = ReplaceWith("glassSource(state)", "blur.compose.internal.rendering.glassSource"),
)
@Stable
internal fun Modifier.glass(state: GlassState): Modifier = glassSource(state)

/**
 * Captures background content for [glassEffect] child nodes, which will be drawn with a blur
 * in a 'glassmorphism' style.
 *
 * When running on Android 12 devices (and newer), usage of this API renders the corresponding composable
 * into a separate graphics layer. On older Android platforms, a translucent scrim will be drawn
 * instead.
 */
@Stable
internal fun Modifier.glassSource(
  state: GlassState,
  zIndex: Float = 0f,
  key: Any? = null,
): Modifier = this then GlassSourceElement(state, zIndex, key)

/**
 * Default values for the [glassSource] and [glassEffect] modifiers.
 */
@Suppress("ktlint:standard:property-naming")
internal object GlassDefaults {
  /**
   * Default blur radius. Larger values produce a stronger blur effect.
   */
  val blurRadius: Dp = 20.dp

  /**
   * Noise factor.
   */
  const val noiseFactor = 0.15f

  /**
   * Default alpha used for the tint color. Used by the [tint] function.
   */
  const val tintAlpha: Float = 0.7f

  /**
   * Default builder for the 'tint' color. Transforms the provided [color].
   */
  fun tint(color: Color): GlassTint = when {
    color.isSpecified -> color.copy(alpha = color.alpha * tintAlpha)
    else -> color
  }.let(::GlassTint)

  /**
   * Default [GlassStyle] for usage with [Modifier.glassSource].
   *
   * @param backgroundColor Color to draw behind the blurred content. Ideally should be opaque
   * so that the original content is not visible behind. Typically this would be
   * `MaterialTheme.colorScheme.surface` or similar.
   * @param tint Default color to tint the blurred content. Should be translucent, otherwise you
   * will not see the blurred content.
   * @param blurRadius Radius of the blur.
   * @param noiseFactor Amount of noise applied to the content, in the range `0f` to `1f`.
   * Anything outside of that range will be clamped.
   */
  fun style(
    backgroundColor: Color,
    tint: GlassTint = tint(backgroundColor),
    blurRadius: Dp = this.blurRadius,
    noiseFactor: Float = this.noiseFactor,
  ): GlassStyle = GlassStyle(backgroundColor, tint, blurRadius, noiseFactor)

  /**
   * Default values for [GlassEffectScope.blurEnabled]. This function only returns `true` on
   * platforms where we know blurring works reliably.
   *
   * This is not the same as everywhere where it technically works. The key omission here
   * is Android SDK Level 31, which is known to have some issues with
   * RenderNode invalidation.
   *
   * The devices excluded by this function may change in the future.
   */
  fun blurEnabled(): Boolean = isBlurEnabledByDefault()
}

@OptIn(ExperimentalGlassApi::class)
internal data class GlassSourceElement(
  val state: GlassState,
  val zIndex: Float = 0f,
  val key: Any? = null,
) : ModifierNodeElement<GlassSourceNode>() {

  override fun create(): GlassSourceNode = GlassSourceNode(state = state, zIndex = zIndex, key = key)

  override fun update(node: GlassSourceNode) {
    node.state = state
    node.zIndex = zIndex
    node.key = key
  }

  override fun InspectorInfo.inspectableProperties() {
    name = "glassSource"
    properties["zIndex"] = zIndex
    properties["key"] = key
  }
}

/**
 * By default we only enable blurring on SDK Level 32 and above, at the moment. You can override
 * this via [GlassEffectScope.blurEnabled] if required.
 *
 * See https://github.com/chrisbanes/haze/issues/77 for more details.
 */
internal fun isBlurEnabledByDefault(): Boolean = Build.VERSION.SDK_INT >= 32
