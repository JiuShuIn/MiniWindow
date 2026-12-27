// Copyright 2025, Christopher Banes and the Haze project contributors
// SPDX-License-Identifier: Apache-2.0
// Modified for blur-compose: Android-only source set, internal rendering namespace and identifiers.

package blur.compose.internal.rendering

import androidx.compose.ui.graphics.Paint

internal val PaintPool: Pool<Paint> = Pool(3)

internal fun Pool<Paint>.getOrCreate(): Paint = get() ?: Paint()


internal inline fun Pool<Paint>.usePaint(block: (Paint) -> Unit) {
  val paint = getOrCreate()
  try {
    block(paint)
  } finally {
    paint.reset()
    release(paint)
  }
}
