package com.jiushuin.miniwindow

import android.content.pm.ActivityInfo
import com.jiushuin.miniwindow.host.runtime.isFixedOrientationRequest
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class RotationPolicyTest {
    @Test
    fun fixedSingleOrientationRequestsReturnTrue() {
        val fixed = listOf(
            ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE,
            ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE,
            ActivityInfo.SCREEN_ORIENTATION_REVERSE_LANDSCAPE,
            ActivityInfo.SCREEN_ORIENTATION_USER_LANDSCAPE,
            ActivityInfo.SCREEN_ORIENTATION_PORTRAIT,
            ActivityInfo.SCREEN_ORIENTATION_SENSOR_PORTRAIT,
            ActivityInfo.SCREEN_ORIENTATION_REVERSE_PORTRAIT,
            ActivityInfo.SCREEN_ORIENTATION_USER_PORTRAIT,
            ActivityInfo.SCREEN_ORIENTATION_LOCKED,
        )
        for (value in fixed) {
            assertTrue("Expected fixed for orientation=$value", isFixedOrientationRequest(value))
        }
    }

    @Test
    fun flexibleOrientationRequestsReturnFalse() {
        val flexible = listOf(
            ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED,
            ActivityInfo.SCREEN_ORIENTATION_USER,
            ActivityInfo.SCREEN_ORIENTATION_BEHIND,
            ActivityInfo.SCREEN_ORIENTATION_SENSOR,
            ActivityInfo.SCREEN_ORIENTATION_NOSENSOR,
            ActivityInfo.SCREEN_ORIENTATION_FULL_SENSOR,
            ActivityInfo.SCREEN_ORIENTATION_FULL_USER,
        )
        for (value in flexible) {
            assertFalse("Expected flexible for orientation=$value", isFixedOrientationRequest(value))
        }
    }
}
