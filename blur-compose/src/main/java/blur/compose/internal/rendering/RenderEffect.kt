// Copyright 2023-2025, Christopher Banes and the Haze project contributors
// SPDX-License-Identifier: Apache-2.0
// Modified for blur-compose: Android-only source set, internal rendering namespace and identifiers.
// The original noise texture is bundled under a module-specific resource ID.

package blur.compose.internal.rendering

import blur.compose.R

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.BitmapShader
import android.graphics.BlendMode
import android.graphics.BlendModeColorFilter
import android.graphics.Paint
import android.graphics.RenderEffect as AndroidRenderEffect
import android.graphics.RuntimeShader
import android.graphics.Shader
import android.graphics.Shader.TileMode.REPEAT
import android.os.Build
import androidx.annotation.ChecksSdkIntAtLeast
import androidx.annotation.RequiresApi
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.geometry.toRect
import androidx.compose.ui.graphics.BlendMode as ComposeBlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.RenderEffect
import androidx.compose.ui.graphics.ShaderBrush
import androidx.compose.ui.graphics.asComposeRenderEffect
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.node.CompositionLocalConsumerModifierNode
import androidx.compose.ui.node.currentValueOf
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.dp
import androidx.core.graphics.createBitmap
import kotlin.concurrent.getOrSet
import kotlin.math.roundToInt

internal fun CompositionLocalConsumerModifierNode.createRenderEffect(params: RenderEffectParams): RenderEffect? {
  if (Build.VERSION.SDK_INT < 31) return null

  require(params.blurRadius >= 0.dp) { "blurRadius needs to be equal or greater than 0.dp" }

  val progressiveShader = params.progressive?.asBrush()?.toShader(params.contentSize)

  val blur = when {
    params.blurRadius <= 0.dp -> AndroidRenderEffect.createOffsetEffect(0f, 0f)

    Build.VERSION.SDK_INT >= 33 && progressiveShader != null -> {
      // If we've been provided with a progressive/gradient blur shader, we need to use
      // our custom blur via a runtime shader
      createBlurImageFilterWithMask(
        blurRadiusPx = with(currentValueOf(LocalDensity)) { params.blurRadius.toPx() },
        bounds = params.contentSize.toRect(),
        mask = progressiveShader,
      )
    }

    else -> {
      try {
        val blurRadiusPx = with(currentValueOf(LocalDensity)) { params.blurRadius.toPx() }
        AndroidRenderEffect.createBlurEffect(blurRadiusPx, blurRadiusPx, Shader.TileMode.CLAMP)
      } catch (e: IllegalArgumentException) {
        throw IllegalArgumentException(
          "Error whilst calling RenderEffect.createBlurEffect. " +
            "This is likely because this device does not support a blur radius of ${params.blurRadius}dp",
          e,
        )
      }
    }
  }

  return blur
    .withNoise(currentValueOf(LocalContext), params.noiseFactor)
    .withTints(params.tints, params.contentSize, params.tintAlphaModulate, progressiveShader)
    .withMask(params.mask, params.contentSize)
    .asComposeRenderEffect()
}

/**
 * This is the technical minimum for blurring to work on Android.
 */
@ChecksSdkIntAtLeast(api = 31)
internal fun DrawScope.canUseGraphicLayers(): Boolean {
  return Build.VERSION.SDK_INT >= 31 && drawContext.canvas.nativeCanvas.isHardwareAccelerated
}

private val noiseTextureCache by unsynchronizedLazy { SimpleLruCache<Int, Bitmap>(3) }

private fun Context.getNoiseTexture(noiseFactor: Float): Bitmap {
  val noiseAlphaInt = (noiseFactor * 255).roundToInt().coerceIn(0, 255)
  val cached = noiseTextureCache[noiseAlphaInt]
  if (cached != null && !cached.isRecycled) {
    return cached
  }

  // We draw the noise with the given opacity
  return BitmapFactory.decodeResource(resources, R.drawable.blur_compose_noise)
    .transform(alpha = noiseAlphaInt)
    .also { noiseTextureCache[noiseAlphaInt] = it }
}

@RequiresApi(31)
private fun AndroidRenderEffect.withNoise(
  context: Context,
  noiseFactor: Float,
): AndroidRenderEffect = when {
  noiseFactor >= 0.005f -> {
    val noiseShader = BitmapShader(context.getNoiseTexture(noiseFactor), REPEAT, REPEAT)
    AndroidRenderEffect.createBlendModeEffect(
      AndroidRenderEffect.createShaderEffect(noiseShader), // dst
      this, // src
      BlendMode.DST_ATOP, // blendMode
    )
  }

  else -> this
}

@RequiresApi(31)
private fun AndroidRenderEffect.withMask(
  mask: Brush?,
  size: Size,
  blendMode: BlendMode = BlendMode.DST_IN,
): AndroidRenderEffect {
  val shader = mask?.toShader(size) ?: return this
  return blendWith(AndroidRenderEffect.createShaderEffect(shader), blendMode)
}

private fun Brush.toShader(size: Size): Shader? = when (this) {
  is ShaderBrush -> createShader(size)
  else -> null
}

@RequiresApi(31)
private fun AndroidRenderEffect.withTints(
  tints: List<GlassTint>,
  size: Size,
  alphaModulate: Float = 1f,
  mask: Shader?,
): AndroidRenderEffect = tints.fold(this) { acc, tint ->
  acc.withTint(tint, size, alphaModulate, mask)
}

@RequiresApi(31)
private fun AndroidRenderEffect.withTint(
  tint: GlassTint,
  size: Size,
  alphaModulate: Float = 1f,
  mask: Shader?,
): AndroidRenderEffect {
  if (!tint.isSpecified) return this

  val tintBrush = tint.brush?.toShader(size)
  if (tintBrush != null) {
    val brushEffect = when {
      alphaModulate >= 1f -> {
        AndroidRenderEffect.createShaderEffect(tintBrush)
      }
      else -> {
        // If we need to modulate the alpha, we'll need to wrap it in a ColorFilter
        AndroidRenderEffect.createColorFilterEffect(
          BlendModeColorFilter(Color.Blue.copy(alpha = alphaModulate).toArgb(), BlendMode.SRC_IN),
          AndroidRenderEffect.createShaderEffect(tintBrush),
        )
      }
    }

    return if (mask != null) {
      blendWith(
        AndroidRenderEffect.createBlendModeEffect(
          AndroidRenderEffect.createShaderEffect(mask),
          brushEffect,
          BlendMode.SRC_IN,
        ),
        blendMode = tint.blendMode.toAndroidBlendMode(),
      )
    } else {
      blendWith(
        foreground = brushEffect,
        blendMode = tint.blendMode.toAndroidBlendMode(),
      )
    }
  }

  val tintColor = when {
    alphaModulate < 1f -> tint.color.copy(alpha = tint.color.alpha * alphaModulate)
    else -> tint.color
  }
  if (tintColor.alpha >= 0.005f) {
    return if (mask != null) {
      return blendWith(
        foreground = AndroidRenderEffect.createColorFilterEffect(
          BlendModeColorFilter(tintColor.toArgb(), BlendMode.SRC_IN),
          AndroidRenderEffect.createShaderEffect(mask),
        ),
        blendMode = tint.blendMode.toAndroidBlendMode(),
      )
    } else {
      AndroidRenderEffect.createColorFilterEffect(
        BlendModeColorFilter(tintColor.toArgb(), tint.blendMode.toAndroidBlendMode()),
        this,
      )
    }
  }

  return this
}

@RequiresApi(31)
private fun AndroidRenderEffect.blendWith(
  foreground: AndroidRenderEffect,
  blendMode: BlendMode,
): AndroidRenderEffect = AndroidRenderEffect.createBlendModeEffect(this, foreground, blendMode)

@RequiresApi(33)
private fun createBlurImageFilterWithMask(
  blurRadiusPx: Float,
  bounds: Rect,
  mask: Shader,
): AndroidRenderEffect {
  fun shader(vertical: Boolean): AndroidRenderEffect {
    val shader = RuntimeShader(BLUR_SKSL).apply {
      setFloatUniform("blurRadius", blurRadiusPx)
      setIntUniform("direction", if (vertical) 1 else 0)
      setFloatUniform("crop", bounds.left, bounds.top, bounds.right, bounds.bottom)
      setInputShader("mask", mask)
    }
    return AndroidRenderEffect.createRuntimeShaderEffect(shader, "content")
  }

  // Our blur runtime shader is separated, therefore requires two passes, one in each direction
  return shader(vertical = false).chainWith(shader(vertical = true))
}

@RequiresApi(31)
private fun AndroidRenderEffect.chainWith(imageFilter: AndroidRenderEffect): AndroidRenderEffect {
  return AndroidRenderEffect.createChainEffect(imageFilter, this)
}

/**
 * Returns a copy of the current [Bitmap], drawn with the given [alpha] value.
 *
 * There might be a better way to do this via a [BlendMode], but none of the results looked as
 * good.
 */
private fun Bitmap.transform(alpha: Int): Bitmap {
  val paint = paintLocal.getOrSet { Paint() }
  paint.reset()
  paint.alpha = alpha

  val bitmap = createBitmap(width, height, Bitmap.Config.ARGB_8888)
  android.graphics.Canvas(bitmap).apply {
    drawBitmap(this@transform, 0f, 0f, paint)
  }
  return bitmap
}

private val paintLocal = ThreadLocal<Paint>()

@RequiresApi(29)
internal fun ComposeBlendMode.toAndroidBlendMode(): BlendMode = when {
  this == ComposeBlendMode.Clear -> BlendMode.CLEAR
  this == ComposeBlendMode.Color -> BlendMode.COLOR
  this == ComposeBlendMode.ColorBurn -> BlendMode.COLOR_BURN
  this == ComposeBlendMode.ColorDodge -> BlendMode.COLOR_DODGE
  this == ComposeBlendMode.Darken -> BlendMode.DARKEN
  this == ComposeBlendMode.Difference -> BlendMode.DIFFERENCE
  this == ComposeBlendMode.Dst -> BlendMode.DST
  this == ComposeBlendMode.DstAtop -> BlendMode.DST_ATOP
  this == ComposeBlendMode.DstIn -> BlendMode.DST_IN
  this == ComposeBlendMode.DstOut -> BlendMode.DST_OUT
  this == ComposeBlendMode.DstOver -> BlendMode.DST_OVER
  this == ComposeBlendMode.Exclusion -> BlendMode.EXCLUSION
  this == ComposeBlendMode.Hardlight -> BlendMode.HARD_LIGHT
  this == ComposeBlendMode.Hue -> BlendMode.HUE
  this == ComposeBlendMode.Lighten -> BlendMode.LIGHTEN
  this == ComposeBlendMode.Luminosity -> BlendMode.LUMINOSITY
  this == ComposeBlendMode.Modulate -> BlendMode.MODULATE
  this == ComposeBlendMode.Multiply -> BlendMode.MULTIPLY
  this == ComposeBlendMode.Overlay -> BlendMode.OVERLAY
  this == ComposeBlendMode.Saturation -> BlendMode.SATURATION
  this == ComposeBlendMode.Screen -> BlendMode.SCREEN
  this == ComposeBlendMode.Softlight -> BlendMode.SOFT_LIGHT
  this == ComposeBlendMode.Src -> BlendMode.SRC
  this == ComposeBlendMode.SrcAtop -> BlendMode.SRC_ATOP
  this == ComposeBlendMode.SrcIn -> BlendMode.SRC_IN
  this == ComposeBlendMode.SrcOut -> BlendMode.SRC_OUT
  this == ComposeBlendMode.SrcOver -> BlendMode.SRC_OVER
  else -> BlendMode.SRC_IN
}

internal fun GlassProgressive.asBrush(numStops: Int = 48): Brush? = when (this) {
  is GlassProgressive.LinearGradient -> asBrush(numStops)
  is GlassProgressive.RadialGradient -> asBrush(numStops)
}

private fun GlassProgressive.LinearGradient.asBrush(numStops: Int = 48): Brush =
  Brush.linearGradient(
    colors = List(numStops) { i ->
      val x = i * 1f / (numStops - 1)
      Color.Magenta.copy(alpha = lerp(startIntensity, endIntensity, easing.transform(x)))
    },
    start = start,
    end = end,
  )

private fun GlassProgressive.RadialGradient.asBrush(numStops: Int = 48): Brush =
  Brush.radialGradient(
    colors = List(numStops) { i ->
      val x = i * 1f / (numStops - 1)
      Color.Magenta.copy(alpha = lerp(centerIntensity, radiusIntensity, easing.transform(x)))
    },
    center = center,
    radius = radius,
  )
