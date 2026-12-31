package com.jiushuin.miniwindow

import com.jiushuin.miniwindow.ipc.KernelVersionStatus
import com.jiushuin.miniwindow.ipc.evaluateKernelVersion
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class KernelVersionTest {
    @Test
    fun reportsDisconnectedBeforeCheckingBuildNumbers() {
        assertEquals(
            KernelVersionStatus.DISCONNECTED,
            evaluateKernelVersion(serviceConnected = false, runningKernelBuild = 55, expectedKernelBuild = 55),
        )
        assertEquals(
            KernelVersionStatus.DISCONNECTED,
            evaluateKernelVersion(serviceConnected = false, runningKernelBuild = 54, expectedKernelBuild = 55),
        )
    }

    @Test
    fun reportsUnknownForMissingOrNonPositiveKernelBuild() {
        assertEquals(
            KernelVersionStatus.UNKNOWN,
            evaluateKernelVersion(serviceConnected = true, runningKernelBuild = null, expectedKernelBuild = 55),
        )
        assertEquals(
            KernelVersionStatus.UNKNOWN,
            evaluateKernelVersion(serviceConnected = true, runningKernelBuild = 0, expectedKernelBuild = 55),
        )
        assertEquals(
            KernelVersionStatus.UNKNOWN,
            evaluateKernelVersion(serviceConnected = true, runningKernelBuild = -1, expectedKernelBuild = 55),
        )
    }

    @Test
    fun matchesExpectedKernelIndependentlyOfAppVersionCode() {
        val expected = BuildConfig.KERNEL_VERSION_CODE
        assertEquals(
            KernelVersionStatus.MATCHED,
            evaluateKernelVersion(serviceConnected = true, runningKernelBuild = expected, expectedKernelBuild = expected),
        )
        assertEquals(
            KernelVersionStatus.MATCHED,
            evaluateKernelVersion(
                serviceConnected = true,
                runningKernelBuild = BuildConfig.VERSION_CODE - 2,
                expectedKernelBuild = BuildConfig.VERSION_CODE - 2,
            ),
        )
    }

    @Test
    fun distinguishesOutdatedAndMismatchedKernelBuilds() {
        assertEquals(
            KernelVersionStatus.OUTDATED,
            evaluateKernelVersion(serviceConnected = true, runningKernelBuild = 54, expectedKernelBuild = 55),
        )
        assertEquals(
            KernelVersionStatus.MISMATCHED,
            evaluateKernelVersion(serviceConnected = true, runningKernelBuild = 56, expectedKernelBuild = 55),
        )
    }

    @Test
    fun configuredKernelAndAppVersionCodesMeetCompatibilityFloor() {
        assertTrue("KERNEL_VERSION_CODE must stay >= 41 for LauncherSwipeHook", BuildConfig.KERNEL_VERSION_CODE >= 41)
        assertTrue("VERSION_CODE must be positive", BuildConfig.VERSION_CODE > 0)
    }
}
