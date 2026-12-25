package android.app;

import android.content.ComponentName;
import android.os.Binder;

/** The real class implements ITaskStackListener.Stub with empty methods, so new callbacks can't break us. */
public abstract class TaskStackListener extends Binder {
    public void onTaskCreated(int taskId, ComponentName componentName) {
    }

    /** Android 9 and older. */
    public void onTaskMovedToFront(int taskId) {
    }

    public void onTaskMovedToFront(ActivityManager.RunningTaskInfo taskInfo) {
    }
}
