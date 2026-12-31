// Copyright 2024-2025, Christopher Banes and the Haze project contributors
// SPDX-License-Identifier: Apache-2.0
// Modified for blur-compose: Android-only source set, internal rendering namespace and identifiers.

@file:Suppress("NOTHING_TO_INLINE")

package blur.compose.internal.rendering

import android.util.Log
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.geometry.isFinite
import androidx.compose.ui.graphics.Paint
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.positionOnScreen
import kotlin.jvm.JvmInline
import kotlin.math.hypot

internal fun calculateLength(
  start: Offset,
  end: Offset,
  size: Size,
): Float {
  val (startX, startY) = start
  val endX = end.x.coerceAtMost(size.width)
  val endY = end.y.coerceAtMost(size.height)
  return hypot(endX - startX, endY - startY)
}

internal fun Size.expand(expansion: Float): Size {
  return Size(width = width + expansion, height = height + expansion)
}

internal fun lerp(start: Float, stop: Float, fraction: Float): Float {
  return start + fraction * (stop - start)
}

internal inline fun <T> unsynchronizedLazy(noinline initializer: () -> T): Lazy<T> {
  return lazy(mode = LazyThreadSafetyMode.NONE, initializer)
}

/**
 * We use positionOnScreen on Android, to support dialogs, popup windows, etc.
 */
internal fun LayoutCoordinates.positionForGlass(): Offset = positionOnScreen()

@JvmInline
internal value class Bitmask(private val value: Int = 0) {
  operator fun plus(flag: Int): Bitmask = Bitmask(value or flag)
  operator fun contains(flag: Int): Boolean = (flag and value) == flag
  fun any(flag: Int): Boolean = (flag and value) != 0
  fun isEmpty(): Boolean = value == 0
}

internal inline fun DrawScope.translate(
  offset: Offset,
  block: DrawScope.() -> Unit,
) {
  if (offset.isFinite && offset != Offset.Zero) {
    translate(offset.x, offset.y, block)
  } else {
    block()
  }
}

internal const val LOG_ENABLED = false

internal fun log(tag: String, message: () -> String) {
  if (LOG_ENABLED) {
    Snapshot.withoutReadObservation {
      Log.d(tag, message())
    }
  }
}

internal open class Pool<T>(private val maxSize: Int) {
  private val pool = ArrayDeque<T>(maxSize)

  fun get(): T? = pool.removeFirstOrNull()

  fun release(instance: T) {
    pool.addLast(instance)
    if (pool.size > maxSize) pool.removeFirst()
  }
}

internal val PaintPool: Pool<Paint> = Pool(3)

internal fun Pool<Paint>.getOrCreate(): Paint = get() ?: Paint()

internal fun Paint.reset() {
  asFrameworkPaint().reset()
}

internal inline fun Pool<Paint>.usePaint(block: (Paint) -> Unit) {
  val paint = getOrCreate()
  try {
    block(paint)
  } finally {
    paint.reset()
    release(paint)
  }
}

/**
 * An extremely simple LruCache that wraps a mutable map underneath. It is not thread-safe.
 */
internal class SimpleLruCache<K, V>(private val limit: Int) {

  private val map = mutableMapOf<K, CacheEntry<V>>()

  operator fun get(key: K): V? = map[key]?.also { it.updateAccessTime() }?.value

  operator fun set(key: K, value: V) {
    map[key] = CacheEntry(value)

    // Now remove the oldest items until we're below our limit again
    while (map.size > limit) {
      map.minByOrNull { it.value.lastAccessTime }?.also { map.remove(it.key) }
    }
  }

  fun clear() {
    map.clear()
  }
}

private class CacheEntry<V>(val value: V) {
  var lastAccessTime: Long = System.currentTimeMillis()

  fun updateAccessTime() {
    lastAccessTime = System.currentTimeMillis()
  }
}
