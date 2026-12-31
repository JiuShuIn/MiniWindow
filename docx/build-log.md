# 更新日志

[English](build-log.en.md) · [项目首页](../README.md) · [构建与开发](development.md) · [开放接口](open-api.md) · [应用升级日志](changelog.md)

按版本记录内核与应用端的代码变更、接口调整与测试补充。正式版本面向用户的更新说明见[应用升级日志](changelog.md)。

## V1.1.0 · Build 90（内核 86）

相对 V1.0.0（`d225fef`，tag `v1.0.0`）的完整技术变更汇总。

### 内核与系统运行时（Kernel 86）

- **内核与应用版本分离**：`app/build.gradle.kts` 独立维护 `miniWindowKernelBuild`（`KERNEL_VERSION_CODE = 86`），`WindowHostBinder.getVersionCode()` 返回内核构建号，仅改动应用端时无需重启设备。
- **AIDL 接口扩展**：[IWindowHost.aidl](../app/src/main/aidl/com/jiushuin/miniwindow/ipc/IWindowHost.aidl) 在末尾追加 `updateFrameRateConfig(focusedFps, unfocusedFps, miniFps)`、`updateAppLanguage(languageTag)` 与 `getAppLanguage()`，保持已有方法签名与顺序兼容。
- **分状态帧率与画面节拍**：`window-core` 新增 `FrameRatePolicy.kt`（`WindowFrameRole`、`TextureFramePacer`、`FrameRateAggregator`、`FrameRateOverrides`）；`host/runtime` 新增 `FrameRateController.kt`，调用系统 UID 级帧率覆写并自动豁免主屏可见应用及桌面/SystemUI/本应用；`WindowSurfaceTexture.kt` 新增单调时钟节拍与 Choreographer VSync 同步（静止小窗无额外回调，贴边隐藏或熄屏暂停回调），系统覆写不可用时作为回退方案。
- **几何、横竖屏与全屏过渡重构**：`window-core` 新增 `WindowGeometry.kt`、`FullscreenGeometry.kt` 与 `SwipeHandoff.kt`；`host/runtime` 新增 `SwipeWindowTransition.kt`、`WindowTransitions.kt`（`FullscreenTransition` 与双图层固定裁剪卡片 `WindowRotationTransition`）、`WindowFrameCapture.kt` 与 `WindowManagerCompat.kt`（兼容 Android 16 内联转屏常量与多代 `windowForClient` 签名）；优化横屏上滑回竖屏桌面与横屏小窗恢复全屏时的转屏同步、首帧交接、状态栏预排版及正反横屏适配。
- **系统侧双语与常驻开销优化**：`AndroidHostServices.kt` 新增 `HostStrings` 支持中英双语提示与菜单文案；`WindowRuntime.kt` 与 `WindowImeBridge.kt` 在无活跃小窗时于 Hook/任务栈入口快速短路；`HiddenDockController.kt` 按帧合并边缘提手拖动更新；`WindowControls.kt` 按需延迟创建顶部菜单与操作提示胶囊；按职责重构为 `WindowRegistry`、`WindowLaunchController`、`LauncherSwipeHook`、`LauncherSwipePrompt`、`SystemServerHook`、`SystemUiHook`、`TaskMigrationHook`、`DisplayChangeObserver`、`SystemTaskController`、`VirtualDisplaySession`、`WindowGestures`、`WindowMotion`。
- **核心与真机回归测试**：补充 `WindowGeometryTest`、`FullscreenGeometryTest`、`FrameRatePolicyTest`、`WindowRegistryTest`、`SwipeArbiterTest`、`MotionTest`、`WindowManagerCompatTest` 及真机测试 `FrameRateControlTest`、`VirtualDisplaySessionTest`、`WindowFrameCaptureTest`、`WindowSurfaceTextureTest`。

### 应用端与界面（Build 90）

- **设置页重构与交互优化**：拆分为 `WindowLayoutScreen`、`FrameRateSettingsScreen`、`AppearanceScreen`、`AboutScreen`、`AppSelectionScreens`、`SidebarNotificationScreen`、`PermissionsServiceScreen`（状态刷新按钮移至右上角）与矢量示意图版 `GestureGuideScreen`；更新 `HomeScreen`、`MiniWindowApp` 与 `MiniWindowState`。
- **中英双语本地化**：补齐 `values/strings.xml`、`values-zh-rCN/strings.xml`、`blur-compose` 双语资源及 `locales_config.xml`，在「外观」中新增「语言」设置（跟随系统 / 简体中文 / English）并同步至系统侧 `HostStrings`；补充 `LocalizationTest` 与 `KernelVersionTest`。
- **`blur-compose` 模块化与原生模糊**：整理为 `BlurTheme`、`BlurMotion`、`BlurMaterials`、`BlurContainers`、`BlurControls`、`BlurModal`、`BlurScaffold`、`BlurGlassView`；`BlurGlassView` 通过半分辨率（`0.5×`）`RenderNode` + `RuntimeShader`（`BLUR_SKSL`）实现原生悬浮窗渐进模糊与跨窗背景模糊同步，缓存 `RenderEffect`/着色器并在解绑时释放节点，支持省电与减少透明度降级。
- **侧边栏、IPC 与通知开销优化**：合并整理 `SidebarEntryPoints.kt`、`WindowCommands.kt`、`AppPreferences.kt`、`AppSelectionDatabase.kt`、`AppSelectionRepository.kt`、`PlatformUtils.kt`；`AppCatalog` 在快捷应用较多时切换按 Profile 批量查询，`AppIcons` 限制并发并引入 `2 MB` 有界 LRU 缓存；`NotificationBridgeService` 新增 30 秒有界小图标 LRU 缓存（最多 12 项，不缓存用户图片与文本）。
- **文档双语化与官网**：重构并补齐中英双语仓库文档与英文截图（`docx/media/en/`），正式上线 [MiniWindow 官网](https://miniwindow.jiushuin.com)。

## V1.0.0（`d225fef`，tag `v1.0.0`）

- 首个正式基线：确立 `app`、`window-core`、`blur-compose`、`platform-contracts` 四个模块，基于 `VirtualDisplay` + `TextureView` 与 Xposed Hook（`system_server` / SystemUI / Launcher3 & Pixel Launcher）实现多任务小窗、AIDL 通信、侧边栏/磁贴/通知/外部广播入口、软键盘换算以及许可检查任务（`verifyRuntimeNotices` / `sourceZip`）。
