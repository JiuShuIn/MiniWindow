# Entry point is read from assets/xposed_init by the host.
-keep class com.jiushuin.miniwindow.host.hook.MiniWindowModule { *; }
-keep class com.jiushuin.miniwindow.ipc.ModuleStatus { *; }
-keep class com.jiushuin.miniwindow.ipc.IWindowHost** { *; }
-keep class com.jiushuin.miniwindow.ipc.IWindowPresence** { *; }
-keep class com.jiushuin.miniwindow.ipc.ISwipePreviewCallback** { *; }
-keepclassmembers class * extends android.app.TaskStackListener { public void on*(...); }
-keep class com.jiushuin.miniwindow.ipc.WindowCommandService { public <init>(); }
-keep class com.jiushuin.miniwindow.feature.sidebar.PickerEntryActivity { public <init>(); }
