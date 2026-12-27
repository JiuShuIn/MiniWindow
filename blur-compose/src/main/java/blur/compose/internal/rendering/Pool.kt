// Copyright 2025, Christopher Banes and the Haze project contributors
// SPDX-License-Identifier: Apache-2.0
// Modified for blur-compose: Android-only source set, internal rendering namespace and identifiers.

package blur.compose.internal.rendering

internal open class Pool<T>(private val maxSize: Int) {
  private val pool = mutableListOf<T>()

  fun get(): T? = pool.removeFirstOrNull()

  fun release(instance: T) {
    pool.add(instance)
    maintainSize()
  }

  private fun maintainSize() {
    while (pool.size > maxSize) {
      pool.removeFirst()
    }
  }
}
