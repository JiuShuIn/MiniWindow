# MiniWindow 开放接口

[English](open_api.md) · [常见问题](qa_zh-Hans.md)

以下示例供前台 Android 应用调用，假定 `context` 是当前 Activity。先在 MiniWindow 首页确认小窗服务已连接，在「保活与权限」中启用无障碍或前台通知服务，并授予悬浮窗权限。

## 打开应用选择器

```kotlin
context.startActivity(Intent().setClassName(
    "com.jiushuin.miniwindow",
    "com.jiushuin.miniwindow.feature.sidebar.PickerEntryActivity"
))
```

[快捷磁贴](../app/src/main/java/com/jiushuin/miniwindow/feature/sidebar/PickerTileService.kt)使用同一入口。若使用应用级 Context，启动 Activity 时还需加上 `Intent.FLAG_ACTIVITY_NEW_TASK`。

## 请求打开指定应用

下面的函数接收目标应用可从外部启动的 Activity。使用完整类名，例如由启动 Intent 的 `component` 取得。

```kotlin
import android.content.ComponentName
import android.content.Context
import android.content.Intent

fun openWindow(context: Context, target: ComponentName, userId: Int = 0) {
    val request = Intent("com.jiushuin.miniwindow.action.LAUNCH_WINDOW").apply {
        setPackage("com.jiushuin.miniwindow")
        putExtra("package", target.packageName)
        putExtra("activity", target.className)
        putExtra("user", userId)
    }
    context.sendBroadcast(request)
}
```

也可以将两个名称字段换成 `putExtra(Intent.EXTRA_INTENT, Intent().setComponent(target))`。同时传入时，内层 Intent 优先。当前服务只取其组件名，其他数据和附加参数不会透传。

| 可选字段 | 类型 | 默认值 | 用途 |
| --- | --- | --- | --- |
| `user` | Int | `0` | 目标 Android 用户 ID |
| `mini` | Boolean | `false` | 直接进入迷你窗 |
| `task_id` | Int | `-1` | 已有任务 ID，普通调用可省略 |
| `anchor_x`、`anchor_y` | Int | `-1` | 屏幕坐标，单位为像素。两个值均非负时指定窗口位置。 |

[接收器](../app/src/main/java/com/jiushuin/miniwindow/ipc/WindowLaunchReceiver.kt)由保活服务动态注册。服务未运行时，广播没有接收方。发送操作没有成功回执。参数处理见 [WindowCommandService](../app/src/main/java/com/jiushuin/miniwindow/ipc/WindowCommandService.kt)。
