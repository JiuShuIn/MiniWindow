// Copyright 2023, Christopher Banes and the Haze project contributors
// SPDX-License-Identifier: Apache-2.0
// Modified for blur-compose: Android-only source set, internal rendering namespace and identifiers.

package blur.compose.internal.rendering

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.geometry.isUnspecified
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.ContentDrawScope
import androidx.compose.ui.graphics.layer.drawLayer
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.modifier.ModifierLocalModifierNode
import androidx.compose.ui.modifier.modifierLocalMapOf
import androidx.compose.ui.node.CompositionLocalConsumerModifierNode
import androidx.compose.ui.node.DrawModifierNode
import androidx.compose.ui.node.GlobalPositionAwareModifierNode
import androidx.compose.ui.node.LayoutAwareModifierNode
import androidx.compose.ui.node.ObserverModifierNode
import androidx.compose.ui.node.currentValueOf
import androidx.compose.ui.node.observeReads
import androidx.compose.ui.platform.LocalGraphicsContext
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.takeOrElse
import androidx.compose.ui.unit.toSize
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import kotlinx.coroutines.launch

@RequiresOptIn(message = "Experimental Glass API", level = RequiresOptIn.Level.WARNING)
@Retention(AnnotationRetention.BINARY)
internal annotation class ExperimentalGlassApi

/**
 * The [Modifier.Node] implementation used by [Modifier.glassSource].
 *
 * This is public API in order to aid custom extensible modifiers, _but_ we reserve the right
 * to be able to change the API in the future, hence why it is marked as experimental forever.
 */
@ExperimentalGlassApi
internal class GlassSourceNode(
  state: GlassState,
  zIndex: Float = 0f,
  key: Any? = null,
) : Modifier.Node(),
  CompositionLocalConsumerModifierNode,
  GlobalPositionAwareModifierNode,
  LayoutAwareModifierNode,
  DrawModifierNode,
  ObserverModifierNode,
  ModifierLocalModifierNode {

  override val providedValues = modifierLocalMapOf(ModifierLocalCurrentGlassZIndex to zIndex)

  internal val area = GlassArea()

  var zIndex: Float by mutableFloatStateOf(zIndex)

  var state: GlassState = state
    set(value) {
      val attachedToState = area in field.areas
      if (attachedToState) {
        // Detach ourselves from the old GlassState
        field.removeArea(area)
      }
      field = value
      if (attachedToState) {
        // Finally re-attach ourselves to the new state
        value.addArea(area)
      }
    }

  var key: Any?
    get() = area.key
    set(value) {
      area.key = value
    }

  init {
    this.key = key
  }

  /**
   * We manually invalidate when things have changed
   */
  override val shouldAutoInvalidate: Boolean = false

  override fun onAttach() {
    log(TAG) { "onAttach. Adding GlassArea: $area" }
    state.addArea(area)
    onObservedReadsChanged()
    clearGlassAreaLayerOnStop()
  }

  override fun onObservedReadsChanged() {
    observeReads {
      updateCompoundZIndex()
    }
  }

  private fun updateCompoundZIndex() {
    val upstream = ModifierLocalCurrentGlassZIndex.current
    // We increment the compound zIndex at each layer by at least 1
    val compound = (upstream ?: 0f) + zIndex

    log(TAG) {
      "updateCompoundZIndex(). Upstream=$upstream, zIndex=$zIndex. Resulting compound=$compound"
    }

    provide(ModifierLocalCurrentGlassZIndex, compound)
    area.zIndex = compound
  }

  override fun onPlaced(coordinates: LayoutCoordinates) {
    // If the positionOnScreen has not been placed yet, we use the value on onPlaced,
    // otherwise we ignore it. This primarily fixes screenshot tests which only run tests
    // up to the first draw. We need onGloballyPositioned which tends to happen after
    // the first pass
    Snapshot.withoutReadObservation {
      if (area.positionOnScreen.isUnspecified) {
        onPositioned(coordinates, "onPlaced")
      }
    }
  }

  override fun onGloballyPositioned(coordinates: LayoutCoordinates) {
    onPositioned(coordinates, "onGloballyPositioned")
  }

  private fun onPositioned(coordinates: LayoutCoordinates, source: String) {
    area.coordinates = coordinates
    area.positionOnScreen = coordinates.positionForGlass()
    area.size = coordinates.size.toSize()

    log(TAG) {
      "$source: positionOnScreen=${area.positionOnScreen}, " +
        "size=${area.size}, " +
        "positionOnScreens=${area.positionOnScreen}"
    }
  }

  override fun ContentDrawScope.draw() {
    log(TAG) { "start draw()" }

    area.contentDrawing = true

    if (canUseGraphicLayers()) {
      val graphicsContext = currentValueOf(LocalGraphicsContext)

      val contentLayer = area.contentLayer
        ?.takeUnless { it.isReleased }
        ?: graphicsContext.createGraphicsLayer().also {
          area.contentLayer = it
          log(TAG) { "Updated contentLayer in GlassArea: $area" }
        }

      // First we draw the composable content into a graphics layer
      contentLayer.record {
        this@draw.drawContent()
        log(TAG) { "Drawn content into layer: $contentLayer" }
      }

      // Now we draw `content` into the window canvas
      drawLayer(contentLayer)
      log(TAG) { "Drawn layer to canvas: $contentLayer" }
    } else {
      log(TAG) { "Not using graphics layer, so drawing content direct to canvas" }
      // If we're not using graphics layers, just call drawContent and return early
      drawContent()
    }

    area.contentDrawing = false

    log(TAG) { "end draw()" }
  }

  override fun onDetach() {
    log(TAG) { "onDetach. Removing GlassArea: $area" }
    area.reset()
    area.releaseLayer()
    state.removeArea(area)
  }

  override fun onReset() {
    log(TAG) { "onReset. Resetting GlassArea: $area" }
    area.reset()
  }

  private fun GlassArea.reset() {
    coordinates = null
    positionOnScreen = Offset.Unspecified
    size = Size.Unspecified
    contentDrawing = false
  }

  internal fun GlassArea.releaseLayer() {
    contentLayer?.let { layer ->
      log(TAG) { "Releasing content layer: $layer" }
      currentValueOf(LocalGraphicsContext).releaseGraphicsLayer(layer)
    }
    contentLayer = null
  }

  private companion object {
    const val TAG = "GlassSource"
  }
}



internal fun GlassTint.boostForFallback(blurRadius: Dp): GlassTint {
  if (brush != null) {
    // We can't boost brush tints
    return this
  }

  // For color, we can boost the alpha
  val resolved = blurRadius.takeOrElse { GlassDefaults.blurRadius }
  val boosted = color.boostAlphaForBlurRadius(resolved)
  return copy(color = boosted)
}

/**
 * In this implementation, the only tool we have is translucency.
 */
private fun Color.boostAlphaForBlurRadius(blurRadius: Dp): Color {
  // We treat a blur radius of 72.dp as near 'opaque', and linearly boost using that
  val factor = 1 + (blurRadius.value / 72)
  return copy(alpha = (alpha * factor).coerceAtMost(1f))
}

@OptIn(ExperimentalGlassApi::class)
internal fun GlassSourceNode.clearGlassAreaLayerOnStop() {
  val lifecycleOwner = currentValueOf(LocalLifecycleOwner)
  coroutineScope.launch {
    lifecycleOwner.lifecycle.currentStateFlow.collect { state ->
      if (state <= Lifecycle.State.CREATED) {
        // When the UI host is stopped, release the GraphicsLayer. Android seems to have a issue
        // tracking layers re-paints after an Activity stop + start. Clearing the layer once
        // we're no longer visible fixes it 🤷: https://github.com/chrisbanes/haze/issues/497
        area.releaseLayer()
      }
    }
  }
}
