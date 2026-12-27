// Copyright 2024, Christopher Banes and the Haze project contributors
// SPDX-License-Identifier: Apache-2.0
// Modified for blur-compose: Android-only source set, internal rendering namespace and identifiers.

package blur.compose.internal.rendering

import android.os.Build

/**
 * By default we only enable blurring on SDK Level 32 and above, at the moment. You can override
 * this via [GlassEffectScope.blurEnabled] if required.
 *
 * See https://github.com/chrisbanes/haze/issues/77 for more details.
 */
internal fun isBlurEnabledByDefault(): Boolean = Build.VERSION.SDK_INT >= 32
