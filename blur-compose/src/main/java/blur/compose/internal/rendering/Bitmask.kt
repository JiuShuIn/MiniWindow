// Copyright 2024, Christopher Banes and the Haze project contributors
// SPDX-License-Identifier: Apache-2.0
// Modified for blur-compose: Android-only source set, internal rendering namespace and identifiers.

package blur.compose.internal.rendering

import kotlin.jvm.JvmInline

@JvmInline
internal value class Bitmask(private val value: Int = 0) {
  operator fun plus(flag: Int): Bitmask = Bitmask(value or flag)
  operator fun minus(flag: Int): Bitmask = Bitmask(value and flag.inv())
  operator fun contains(flag: Int): Boolean = (flag and value) == flag
  fun any(flag: Int): Boolean = (flag and value) != 0
  fun isEmpty(): Boolean = value == 0
}
