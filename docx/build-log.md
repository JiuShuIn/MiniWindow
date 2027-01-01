# 更新日志

[English](build-log.en.md) · [项目首页](../README.md) · [构建与开发](development.md) · [开放接口](open-api.md) · [应用升级日志](changelog.md)

按版本记录内核与应用端的代码变更、接口调整与测试补充。正式版本面向用户的更新说明见[应用升级日志](changelog.md)。

## V1.2.0 · Build 95（内核 90）

相对 V1.1.0（`9b896f6`，tag `V1.1.0`）的完整技术变更汇总。

### 内核与系统运行时（Kernel 90）

- **版本递增**：`app/build.gradle.kts` 将 `miniWindowKernelBuild` 从 `86` 递增至 `90`。
- **AIDL 与进程间状态扩展**：[IWindowHost.aidl](../app/src/main/aidl/com/jiushuin/miniwindow/ipc/IWindowHost.aidl) 将原 `manual` 参数位重命名为 `boolean reserved` 保持 ABI 兼容，并在末尾追加 `updateAlwaysShowRotate(boolean alwaysShow)`、`revealSwipePreview(task, left, top, width, height, ISwipePreviewCallback)` 与 `getSwipeConfiguration(out int[] widths)`；新增单向回调接口 [ISwipePreviewCallback.aidl](../app/src/main/aidl/com/jiushuin/miniwindow/ipc/ISwipePreviewCallback.aidl)；更新 [IWindowPresence.aidl](../app/src/main/aidl/com/jiushuin/miniwindow/ipc/IWindowPresence.aidl) 语义，奇数修订号对应窗口焦点或收纳选择器开启时的主屏输入转发需求。
- **旋转按钮策略与模块拆分**：`WindowOptions.kt` 移除 `manualRotation` 并新增 `alwaysShowRotate`（默认 `false`），默认依据任务固定方向状态隐藏顶部菜单旋转按钮；将原 `LauncherSwipeHook.kt` 拆出 `LauncherSwipeAnimation.kt`（内核 ≥ 89 使用异步 `ISwipePreviewCallback`，旧内核回退同步 `revealSwipeWindow`），将 `SystemTaskController.kt` 拆出 `SystemTaskQuery.kt`，将 `WindowScene.kt` / `WindowControls.kt` 拆出 `WindowLayout.kt` 与 `WindowPreview.kt`（`SnapshotBridgeView`）；`SwipeHandoff.kt` 的 `HandoffKey` 纳入 `wide` 横竖屏标记。
- **帧率释放、生产端节拍与时钟对齐**：`TaskStackListener.java` 补充 `onTaskStackChanged()`；`FrameRatePolicy.kt` 新增 `producerFps(role, paused)`、`primaryCandidates(...)` 与 `FrameRateOverrides.releaseForForeground(...)`；`FrameRateController.kt` 合并任务栈回调并在 `onTaskOutsideWindows` 时快速释放主屏前台应用覆写；`WindowSurfaceTexture.kt` 统一采用 `System.nanoTime()` 单调时钟对齐 `Choreographer` 帧时间戳并改进暂停/恢复解绑。
- **核心与真机测试**：新增 `RotationPolicyTest`，扩展 `FrameRatePolicyTest`、`SwipeArbiterTest`、`WindowRegistryTest`、`FrameRateControlTest`、`WindowSurfaceTextureTest` 与 `DeviceSmokeTest`。

### 应用端与界面（Build 95）

- **版本与权限**：`app/build.gradle.kts` 将 `miniWindowVersion` 递增至 `1.2.0`、`miniWindowBuild` 递增至 `95`；`AndroidManifest.xml` 新增可选 `INTERNET` 与 `REQUEST_INSTALL_PACKAGES` 权限，并注册 `androidx.core.content.FileProvider`（`${applicationId}.update.fileprovider`、`@xml/update_file_paths`）。
- **应用内更新子系统**：新增 `app/src/main/java/com/jiushuin/miniwindow/update/`（`AppUpdateManager.kt`、`UpdateParser.kt`），支持从官网下载页（`miniwindow.jiushuin.com/download/`）与 GitHub Releases API 双源检查更新、HTTPS 域名白名单校验（`miniwindow.jiushuin.com`、`github.com`、`api.github.com`、`*.githubusercontent.com`）、下载前后的包名/版本/`GET_SIGNING_CERTIFICATES` 签名与轮换链校验、取消/重试下载与本地缓存清理；`AboutScreen` 新增官网入口与「版本」分组（应用版本、运行内核、自动检查/后台下载更新与操作状态）；`HomeScreen`「关于」入口增加更新提示圆点；`MiniWindowApp` 在后台自动下载完成后弹出安装确认对话框；补充 `AppUpdateTest` 与真机测试 `AppUpdateDeviceTest`。
- **深色模式与布局设置简化**：`PlatformUtils.kt` 新增 `AppThemeMode`（`SYSTEM` / `DARK` / `LIGHT`），`AppearanceScreen`、`MainActivity`、`MiniWindowApp`、`BlurScaffold` 与 `BlurMaterials` 适配深色模式并同步状态栏/导航栏外观；`WindowLayoutScreen` 移除「锁定小窗方向」与独立「重置位置与大小」，改为「始终显示旋转按钮」与统一底部的「恢复默认」（窗口服务离线时提示仅恢复本地设置）。
- **通知小窗与侧边栏改进**：`NotificationBridgeService` 保留原通知 `actions`（快捷回复、语义操作与锁屏验证）并与「小窗打开」并存；`SidebarNotificationScreen` 在启用通知小窗时检查通知开关、「小窗应用通知」渠道（`IMPORTANCE_NONE`）及通知使用权并引导至系统设置；`SidebarController` 在屏幕宽高或 `densityDpi` 变化时重建侧边栏布局。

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
