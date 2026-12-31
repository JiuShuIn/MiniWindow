# Changelog

[简体中文](build-log.md) · [Home](../README_EN.md) · [Build & Development](development.en.md) · [Open API](open-api.en.md) · [Release Notes](changelog.en.md)

Technical code changes, interface updates, and added tests per release, separated by kernel and companion app. For user-facing release highlights, see [Release Notes](changelog.en.md).

## V1.1.0 · Build 90 (Kernel 86)

Consolidated technical summary relative to V1.0.0 (`d225fef`, tag `v1.0.0`).

### Kernel & System Runtime (Kernel 86)

- **Decoupled kernel & app versioning**: `app/build.gradle.kts` maintains `miniWindowKernelBuild` (`KERNEL_VERSION_CODE = 86`) independently; `WindowHostBinder.getVersionCode()` returns the kernel build number so app-only updates do not prompt for a reboot.
- **AIDL extensions**: Appended `updateFrameRateConfig(focusedFps, unfocusedFps, miniFps)`, `updateAppLanguage(languageTag)`, and `getAppLanguage()` to the end of [IWindowHost.aidl](../app/src/main/aidl/com/jiushuin/miniwindow/ipc/IWindowHost.aidl), preserving existing method signatures and ordering.
- **Per-state frame rate & texture pacing**: Added `FrameRatePolicy.kt` (`WindowFrameRole`, `TextureFramePacer`, `FrameRateAggregator`, `FrameRateOverrides`) in `window-core` and `FrameRateController.kt` in `host/runtime` to apply OS UID-level frame rate overrides while exempting apps on the main display, launcher, SystemUI, and MiniWindow itself. Added monotonic pacing and Choreographer VSync synchronization in `WindowSurfaceTexture.kt` (zero extra callbacks for static windows; paused when edge-hidden or screen-off) as the fallback when OS overrides are unavailable.
- **Geometry, rotation & fullscreen transitions**: Added `WindowGeometry.kt`, `FullscreenGeometry.kt`, and `SwipeHandoff.kt` in `window-core`, plus `SwipeWindowTransition.kt`, `WindowTransitions.kt` (`FullscreenTransition` and fixed-clip dual-layer `WindowRotationTransition`), `WindowFrameCapture.kt`, and `WindowManagerCompat.kt` (supporting inlined Android 16 rotation constants and multi-generation `windowForClient` signatures) in `host/runtime`. Improved rotation sync, first-frame handoff, status bar pre-layout, and both landscape orientations across swipe-up and fullscreen restore flows.
- **Host localization & idle overhead reductions**: Added `HostStrings` in `AndroidHostServices.kt` for bilingual floating-window prompts and menus; added fast-path short-circuiting in `WindowRuntime.kt` and `WindowImeBridge.kt` when no windows are active; coalesced frame-aligned edge-handle drag updates in `HiddenDockController.kt`; lazily created top menus and action hint pills in `WindowControls.kt`; reorganized code into `WindowRegistry`, `WindowLaunchController`, `LauncherSwipeHook`, `LauncherSwipePrompt`, `SystemServerHook`, `SystemUiHook`, `TaskMigrationHook`, `DisplayChangeObserver`, `SystemTaskController`, `VirtualDisplaySession`, `WindowGestures`, and `WindowMotion`.
- **Core & device regression tests**: Added `WindowGeometryTest`, `FullscreenGeometryTest`, `FrameRatePolicyTest`, `WindowRegistryTest`, `SwipeArbiterTest`, `MotionTest`, and `WindowManagerCompatTest`, plus instrumentation tests `FrameRateControlTest`, `VirtualDisplaySessionTest`, `WindowFrameCaptureTest`, and `WindowSurfaceTextureTest`.

### Companion App & UI (Build 90)

- **Settings redesign & navigation**: Split settings into `WindowLayoutScreen`, `FrameRateSettingsScreen`, `AppearanceScreen`, `AboutScreen`, `AppSelectionScreens`, `SidebarNotificationScreen`, `PermissionsServiceScreen` (status refresh moved to the top-right corner), and vector-diagram `GestureGuideScreen`, updating `HomeScreen`, `MiniWindowApp`, and `MiniWindowState`.
- **Bilingual localization**: Completed `values/strings.xml`, `values-zh-rCN/strings.xml`, `blur-compose` localized resources, and `locales_config.xml`; added the **Language** selector under **Appearance** (**Follow system** / **简体中文** / **English**) synced to host `HostStrings`; added `LocalizationTest` and `KernelVersionTest`.
- **`blur-compose` modularization & native blur**: Organized the module into `BlurTheme`, `BlurMotion`, `BlurMaterials`, `BlurContainers`, `BlurControls`, `BlurModal`, `BlurScaffold`, and `BlurGlassView`. `BlurGlassView` renders progressive blur and cross-window backdrop sync for native overlays via half-resolution (`0.5×`) `RenderNode` + `RuntimeShader` (`BLUR_SKSL`), caches `RenderEffect`/shaders, releases nodes on detach, and falls back gracefully under Battery Saver or reduced transparency.
- **Sidebar, IPC & notification optimizations**: Consolidated `SidebarEntryPoints.kt`, `WindowCommands.kt`, `AppPreferences.kt`, `AppSelectionDatabase.kt`, `AppSelectionRepository.kt`, and `PlatformUtils.kt`. `AppCatalog` switches to per-profile bulk lookups for larger shortcut lists; `AppIcons` bounds concurrency with a `2 MB` LRU cache; `NotificationBridgeService` adds a 30-second bounded small-icon LRU cache (up to 12 entries; never retains user photos or text).
- **Bilingual documentation & website**: Reorganized and completed bilingual repository docs with English screenshots (`docx/media/en/`), and launched the [MiniWindow official website](https://miniwindow.jiushuin.com).

## V1.0.0 (`d225fef`, tag `v1.0.0`)

- Initial baseline release: established the `app`, `window-core`, `blur-compose`, and `platform-contracts` modules, delivering multi-window multitasking on `VirtualDisplay` + `TextureView` with Xposed hooks (`system_server`, SystemUI, Launcher3 & Pixel Launcher), AIDL IPC, sidebar/tile/notification/broadcast launch entries, IME coordinate mapping, and notice/packaging tasks (`verifyRuntimeNotices` / `sourceZip`).
