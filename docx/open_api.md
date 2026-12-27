# MiniWindow API

[简体中文](open_api_zh-Hans.md) · [Project overview](../README.md)

These examples assume a foreground Android app with an Activity context. Check that MiniWindow is connected to its window service, has overlay access and is running either its accessibility service or its foreground service.

## Open the app picker

```kotlin
context.startActivity(Intent().setClassName(
    "com.jiushuin.miniwindow",
    "com.jiushuin.miniwindow.feature.sidebar.PickerEntryActivity"
))
```

The [Quick Settings tile](../app/src/main/java/com/jiushuin/miniwindow/feature/sidebar/PickerTileService.kt) uses the same entry point. Add `Intent.FLAG_ACTIVITY_NEW_TASK` if starting the activity from an application context.

## Request a window

Pass a component that other apps can launch. Use a fully qualified activity class name, such as the one in the target app's launcher intent.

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

You can replace both name fields with `putExtra(Intent.EXTRA_INTENT, Intent().setComponent(target))`. The nested intent takes precedence when both forms are present. The service reads only its component and discards its data and extras.

| Optional field | Type | Default | Purpose |
| --- | --- | --- | --- |
| `user` | Int | `0` | Target Android user ID |
| `mini` | Boolean | `false` | Start in a minimized window |
| `task_id` | Int | `-1` | Existing task ID. Omit for a normal launch. |
| `anchor_x`, `anchor_y` | Int | `-1` | Screen coordinates in pixels. Pass both for a positioned launch. |

The active keep-alive service registers the [receiver](../app/src/main/java/com/jiushuin/miniwindow/ipc/WindowLaunchReceiver.kt) at runtime. When neither service is running, the broadcast has no receiver. There is no success callback. See [WindowCommandService](../app/src/main/java/com/jiushuin/miniwindow/ipc/WindowCommandService.kt) for dispatch details.
