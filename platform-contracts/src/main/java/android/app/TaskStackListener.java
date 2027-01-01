// Compile-only callback signatures. Android supplies the implementation in system_server.
package android.app;

public abstract class TaskStackListener {
    public abstract void onTaskStackChanged();
    public abstract void onTaskDisplayChanged(int task, int target);
    public abstract void onTaskRemovalStarted(ActivityManager.RunningTaskInfo snapshot);
    public abstract void onTaskMovedToFront(ActivityManager.RunningTaskInfo snapshot);
    public abstract void onTaskRemoved(int task);
    public abstract void onTaskRequestedOrientationChanged(int task, int orientation);
    public abstract void onActivityRequestedOrientationChanged(int task, int orientation);
}
