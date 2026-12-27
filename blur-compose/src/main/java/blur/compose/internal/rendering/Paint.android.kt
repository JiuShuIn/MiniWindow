// Copyright 2025, Christopher Banes and the Haze project contributors
// SPDX-License-Identifier: Apache-2.0
// Modified for blur-compose: Android-only source set, internal rendering namespace and identifiers.

package blur.compose.internal.rendering

import androidx.compose.ui.graphics.Paint

internal fun Paint.reset() {
  asFrameworkPaint().reset()
}
