# MiniWindow

**Android 13+** · **ROOT** · 基于 Android 16 开发 · Xposed 模块 · [GPL-3.0-or-later](LICENSE)

MiniWindow 为原生及类原生 Android 提供多任务小窗。应用可以在全屏、普通小窗和迷你窗之间切换，多个窗口可以同时显示，也可以收纳到屏幕边缘，保留当前任务。

项目由 [JiuShuIn](https://github.com/JiuShuIn) 开发与维护，当前版本为 **1.0.0（37）**。

[使用指南](docx/USAGE.md) · [更新日志](docx/UPDATE.md) · [常见问题](docx/qa_zh-Hans.md) · [开放接口](docx/open_api_zh-Hans.md) · [English API](docx/open_api.md) · [构建与开发](docx/development_zh-Hans.md)

<p align="center">
  <img src="docx/media/README/README001.png" width="31%" alt="MiniWindow 首页">
  <img src="docx/media/README/README006.png" width="31%" alt="桌面上的普通小窗">
  <img src="docx/media/README/README007.png" width="31%" alt="缩到桌面左上角的迷你窗">
</p>

<details>
<summary>查看设置与手势截图</summary>
<p align="center">
  <img src="docx/media/README/README002.png" width="23%" alt="窗口与显示">
  <img src="docx/media/README/README003.png" width="23%" alt="快捷与通知">
  <img src="docx/media/README/README004.png" width="23%" alt="保活与权限">
  <img src="docx/media/README/README005.png" width="23%" alt="手势说明">
</p>
</details>

## 核心功能

- **多种开窗入口**　支持桌面上滑悬停、全局侧边栏、快捷设置磁贴和通知小窗。侧边栏支持应用搜索、快捷应用排序和应用分身。
- **窗口控制**　支持自由移动、等比缩放、手动旋转、恢复全屏和退到后台。竖屏、横屏和迷你窗可分别设置显示比例。
- **多窗管理**　支持多个应用同时打开，输入跟随当前焦点窗口。可设置窗口数量上限，超出时优先将最久未使用的窗口退到后台。
- **迷你窗与贴边收纳**　迷你窗自动错开排列。收纳后，多个窗口共用一个边缘提手，可从列表中单独取回。
- **显示与输入**　支持自定义小窗 DPI、方向锁定和背景压暗。软键盘弹出时，MiniWindow 将键盘遮挡的区域换算成小窗内的尺寸，供当前应用调整布局。

## 工作原理

MiniWindow 通过 Xposed 接入 Android 系统框架、SystemUI 和桌面。应用端负责配置、侧边栏和通知入口，通过 AIDL 与运行在 `system_server` 中的窗口服务通信。

每个小窗使用独立的虚拟显示器（`VirtualDisplay`）承载应用任务，通过 `TextureView` 显示画面。窗口服务负责在主屏幕和虚拟显示器之间迁移任务，并将触摸事件传给对应的应用。

| 模块 | 职责 |
| --- | --- |
| [app](app/) | 应用界面、快捷入口、进程间通信、系统 Hook 和窗口运行时 |
| [window-core](window-core/) | 纯 Kotlin 实现的窗口排序、手势判定、贴边布局、输入法位置计算与弹簧动画模型 |
| [blur-compose](blur-compose/) | Compose 主题、交互组件及渐进模糊效果 |
| [platform-contracts](platform-contracts/) | 编译时使用的 Android 系统回调声明，具体实现由系统提供 |

## 兼容性

项目需要兼容传统 Xposed API 的模块框架。桌面上滑手势目前适配 Launcher3 和 Pixel Launcher，其他桌面仍可通过侧边栏或快捷磁贴开窗。由于系统和桌面的内部接口存在差异，实际兼容性取决于 ROM 与桌面版本。

## 开源与许可

[MiniWindow](https://github.com/JiuShuIn/MiniWindow) 采用 [GNU GPL 第 3 版或更高版本](LICENSE)。渐进模糊渲染代码和噪声纹理来自 [Haze 1.3.1](blur-compose/src/main/assets/licenses/blur-compose/NOTICE.txt)，按 Apache-2.0 许可使用。其他组件及版本见[第三方声明](NOTICE)和[运行依赖清单](licenses/android-dependencies.txt)。
