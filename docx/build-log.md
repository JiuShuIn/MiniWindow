# 更新日志

[English](build-log.en.md) · [项目首页](../README.md) · [构建与开发](development.md) · [开放接口](open-api.md) · [应用升级日志](changelog.md)

按版本记录内核与应用端的代码变更、接口调整与测试补充。正式版本面向用户的更新说明见[应用升级日志](changelog.md)。

## V1.2.1 · Build 107（内核 95）

相对 V1.2.0（`c56f424`，tag `V1.2.0`）的完整技术变更汇总。

### 内核与系统运行时（Kernel 95）

- **版本递增**：`app/build.gradle.kts` 将 `miniWindowKernelBuild` 从 `90` 递增至 `95`。
- **拖动惯性与弹簧物理**：`WindowGeometry.kt` 新增 `NORMAL_DRAG_EDGE_FRACTION`、`DRAG_INERTIA_*` 常量、`DragGlide`、`rubberBand()`、`Viewport.projectDragGlide()` 与 `Viewport.cushionDragOffset()`；`WindowSpring.kt` 支持可配置的 `restOffset`/`restVelocity`；`WindowMotion.kt` 将 `SpringAnimator` 改为亚像素（`0.05f`）浮点更新并补偿首帧时间差，同时调快 `MiniWindowMotion`（`stiffness = 300/310`、`dampingRatio = 0.85`）；`WindowScene.settleTopDrag()` 接入惯性滑行与边缘缓冲，移除 `slideUpAndClose()` 与 `MiniDrag.close()`。
- **多指追踪与顶部控制区尺寸**：`WindowGestures.kt` 中的 `WindowDrag` 与 `CornerResize` 改为按初始 `pointerId` 追踪触点与速度（`findPointerIndex`、`getRawX(index)`、`getXVelocity(pointerId)`）；`WindowScene.kt` 为 `WindowCard` 关闭 `isMotionEventSplittingEnabled`，在拖动开始时取消延迟单击回调，并在多指中断与 `forwardingTouch` 派发中补充边界防护；`WindowLayout.kt` 将顶部三点高度调整为 `38dp`，`WindowControls.kt` 将顶部三点最大宽度增至 `128dp`（比例 `46%`），弹出菜单顶部间距调整为 `28dp`。
- **异步虚拟显示与上滑交接**：`VirtualDisplaySession.kt` 新增 `connectAsync()` 与空闲自动退出的守护线程池（`MiniWindow-Display`），将延迟释放移入后台执行，`WindowScene.ensureVirtualDisplayAttached()` 在异常时保留主线程回退路径；`LauncherSwipeHook.kt` 提前快速上滑的预热入队、按手势缓存 `DropMetrics` 并与 `WindowHostBinder.getSwipeConfiguration()` 同步 3 元素短边宽度缓存；`LauncherSwipeAnimation.kt` 按 `SpringFrame.owner` 与 `activeHandler()` 隔离连续滑动；`LauncherSwipePrompt.kt` 支持 `480 ms` 提示层暂存复用与首选窗口类型缓存；`DisplayChangeObserver.kt` 新增 `matchesScreen()` / `displayBounds()`，`SystemTaskQuery.kt` 在 `inTransition() == false` 时提前短路。
- **测试补充**：扩展 `MotionTest`、`WindowGeometryTest` 与 `VirtualDisplaySessionTest`。

### 应用端、界面与官网（Build 107）

- **版本递增**：`app/build.gradle.kts` 将 `miniWindowVersion` 递增至 `1.2.1`、`miniWindowBuild` 递增至 `107`。
- **Google Sans 字体与许可**：内置 `app/src/main/res/font/google_sans.ttf`、`google_sans_family.xml` 与 `licenses/google-sans-ofl.txt`；新增 `ui/AppTypography.kt`（`GoogleSansFontFamily`），在 `blur-compose` 的 `BlurTheme.kt` 新增 `blurTypography(fontFamily)`；接入 `MiniWindowApp.kt`、`themes.xml`、`view_picker_grid.xml`、`item_picker_app.xml`、`AppAlphabetIndex.kt`、`NOTICE` 与 `AboutScreen.kt`。
- **设置页精简与首页底部卡片**：精简 `WindowLayoutScreen`、`FrameRateSettingsScreen`、`SidebarNotificationScreen`、`AppearanceScreen`、`PermissionsServiceScreen`、`AboutScreen` 的冗余副标题（`BlurContainers.kt` 中 `RadioSettingRow.summary` 改为可空，同步清理中英未用字符串）；新增可关闭的 `StarPromptBanner`（`ic_github.xml`、`PrefKeys.STAR_BANNER_DISMISSED`）及官网驱动公告子系统 `update/RemoteNotice.kt`（`RemoteNoticeParser`、`RemoteNoticeController`、`RemoteNoticeManager`，从 `UpdateParser.kt` 暴露 `MiniJsonReader`，接入 `MiniWindowApplication`、`AppPreferences`、`MiniWindowState`、`HomeScreen`），并补充 `RemoteNoticeTest`。
- **官网与媒体资源**：更新 `docx/media/` 双语截图、`web/public/showcase/` 与 `web/src/assets/screens/` 展示资源及 `showcaseManifest.ts`；升级移动端顶部弹出导航菜单（`Header.astro`、`BaseLayout.astro`、`global.css`、`docs.css`）；更新 `web/src/data/project.ts` 的 `FALLBACK_VERSION`；新增默认未启用的 `web/public/app/notice.json`（`enabled: false`）、`robots.txt` 的 `/app/` 规则与 `_headers` 缓存策略。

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
