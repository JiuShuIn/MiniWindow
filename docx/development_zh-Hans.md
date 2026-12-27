# MiniWindow 构建与开发

[项目首页](../README.md) · [使用指南](USAGE.md) · [开放接口](open_api_zh-Hans.md)

应用标识为 `com.jiushuin.miniwindow`。版本定义见 [app/build.gradle.kts](../app/build.gradle.kts)。

## 构建

使用 JDK 21、Android SDK 平台 36 和随仓库提供的 Gradle Wrapper。设置 `ANDROID_HOME` 或按 [local.properties.example](../local.properties.example) 配置本机路径。首次构建需要下载依赖。

```powershell
.\gradlew.bat :window-core:test :app:testDebugUnitTest :app:lintDebug
.\gradlew.bat :app:assembleRelease :app:sourceZip
```

macOS 和 Linux 使用 `./gradlew`。APK 输出到 `app/build/outputs/apk/release/MiniWindow-release.apk`，对应源码包输出到 `build/distributions/MiniWindow-<版本号>-<构建号>-source.zip`。未配置正式签名时使用本机调试签名，仅供开发验证。发布时使用自己的密钥，私密配置留在本机。

运行隔离版设备测试时，连接一台测试设备并执行以下命令。调试应用和测试包使用独立标识，不覆盖主应用。

```powershell
.\gradlew.bat -PisolatedTest=true :app:connectedDebugAndroidTest
```

## 仓库架构

| 模块 / 包 | 职责 |
| --- | --- |
| [window-core](../window-core/) | 纯 Kotlin 窗口顺序、焦点、边缘排布、手势仲裁、输入法几何与弹簧模型 |
| [platform-contracts](../platform-contracts/) | 仅用于编译的 Android 系统回调签名 |
| [blur-compose](../blur-compose/) | 界面组件与 Haze 渐进模糊渲染适配 |
| [app 根包](../app/src/main/java/com/jiushuin/miniwindow/) | `MiniWindowApplication` 应用入口 |
| [app/data](../app/src/main/java/com/jiushuin/miniwindow/data/) | 偏好键定义与 Room 本地数据库 |
| [app/ipc](../app/src/main/java/com/jiushuin/miniwindow/ipc/) | 应用 ↔ `system_server` AIDL 握手、客户端队列与外部唤起分发 |
| [app/feature](../app/src/main/java/com/jiushuin/miniwindow/feature/) | 全局侧边栏（`sidebar`）与通知接管（`notification`） |
| [app/ui](../app/src/main/java/com/jiushuin/miniwindow/ui/) | Compose 主界面、状态管理与各设置页面（`screen`） |
| [app/platform](../app/src/main/java/com/jiushuin/miniwindow/platform/) | 轻量级 Android 权限、Profile 与物理边缘辅助函数 |
| [app/host](../app/src/main/java/com/jiushuin/miniwindow/host/) | 注入系统进程的 Hook 入口（`hook`）、窗口运行时（`runtime`）与浮窗控件（`window`） |

## 发布与许可

MiniWindow 按 [GNU GPL 第 3 版或更高版本](../LICENSE) 分发。适用的版权与组件声明见 [NOTICE](../NOTICE)。

| 组件 | 用途 | 许可证 |
| --- | --- | --- |
| [Haze 1.3.1](../blur-compose/src/main/assets/licenses/blur-compose/NOTICE.txt) | `blur-compose` 中的渲染代码和噪声纹理 | [Apache-2.0](../blur-compose/src/main/assets/licenses/blur-compose/LICENSE.txt) |
| [AndroidX、Compose、Kotlin、协程、序列化、注解及 ListenableFuture](../licenses/android-dependencies.txt) | 正式版运行依赖，具体版本见清单 | Apache-2.0 |
| Xposed API 82 | 仅编译时引用，运行时由宿主提供 | Apache-2.0 |

发布 APK 时请在同一下载页提供对应源码包，并附上 LICENSE 与 NOTICE。更新依赖后核对运行依赖清单及许可。发布构建会运行 `:app:verifyRuntimeNotices` 检查依赖版本。应用内可在「外观与关于」离线查看许可文件。
