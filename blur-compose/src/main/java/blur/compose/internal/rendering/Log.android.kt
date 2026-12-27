// Copyright 2024, Christopher Banes and the Haze project contributors
// SPDX-License-Identifier: Apache-2.0
// Modified for blur-compose: Android-only source set, internal rendering namespace and identifiers.

package blur.compose.internal.rendering

import android.util.Log
import androidx.compose.runtime.snapshots.Snapshot

internal fun log(tag: String, message: () -> String) {
  if (LOG_ENABLED) {
    Snapshot.withoutReadObservation {
      Log.d(tag, message())
    }
  }
}
