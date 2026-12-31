package com.jiushuin.miniwindow.ipc

/** Hooked to return true when the Xposed module is active in the app process. */
object ModuleStatus {
    @JvmStatic fun active(): Boolean = false
}

internal enum class KernelVersionStatus {
    DISCONNECTED,
    UNKNOWN,
    MATCHED,
    OUTDATED,
    MISMATCHED,
}

internal fun evaluateKernelVersion(
    serviceConnected: Boolean,
    runningKernelBuild: Int?,
    expectedKernelBuild: Int,
): KernelVersionStatus = when {
    !serviceConnected -> KernelVersionStatus.DISCONNECTED
    runningKernelBuild == null || runningKernelBuild <= 0 -> KernelVersionStatus.UNKNOWN
    runningKernelBuild == expectedKernelBuild -> KernelVersionStatus.MATCHED
    runningKernelBuild < expectedKernelBuild -> KernelVersionStatus.OUTDATED
    else -> KernelVersionStatus.MISMATCHED
}
