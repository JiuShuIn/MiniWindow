// Copyright 2025, Christopher Banes and the Haze project contributors
// SPDX-License-Identifier: Apache-2.0
// Modified for blur-compose: Android-only source set, internal rendering namespace and identifiers.

package blur.compose.internal.rendering

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.positionOnScreen

/**
 * We use positionOnScreen on Android, to support dialogs, popup windows, etc.
 */
internal fun LayoutCoordinates.positionForGlass(): Offset = positionOnScreen()
