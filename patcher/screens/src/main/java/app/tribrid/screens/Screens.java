package app.tribrid.screens;

import android.app.Activity;
import android.view.SurfaceView;
import android.view.Window;
import android.view.WindowManager.LayoutParams;

import de.robv.android.xposed.IXposedHookLoadPackage;
import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XposedBridge;
import de.robv.android.xposed.callbacks.XC_LoadPackage.LoadPackageParam;

/**
 * Allows screenshots and recording inside the patched app, by dropping every request to protect a window.
 * Each hook stands alone, so one that a phone's Android lacks doesn't take the others down.
 */
public class Screens implements IXposedHookLoadPackage {
    private static final int SECURE = LayoutParams.FLAG_SECURE;
    private static boolean done;

    @Override
    public void handleLoadPackage(LoadPackageParam app) {
        if (done) return;
        done = true;
        // addFlags ends up here too
        hook(Window.class, "setFlags", new XC_MethodHook() {
            @Override
            protected void beforeHookedMethod(MethodHookParam p) { p.args[0] = (int) p.args[0] & ~SECURE; }
        });
        XC_MethodHook params = new XC_MethodHook() {
            @Override
            protected void beforeHookedMethod(MethodHookParam p) {
                for (Object a : p.args) if (a instanceof LayoutParams) ((LayoutParams) a).flags &= ~SECURE;
            }
        };
        hook(Window.class, "setAttributes", params);
        // Dialogs, pop-ups and windows made without a Window object. Covers every version of these methods
        try {
            Class<?> global = Class.forName("android.view.WindowManagerGlobal");
            hook(global, "addView", params);
            hook(global, "updateViewLayout", params);
        } catch (Throwable e) {
            XposedBridge.log(e);
        }
        XC_MethodHook never = new XC_MethodHook() {
            @Override
            protected void beforeHookedMethod(MethodHookParam p) { p.args[0] = false; }
        };
        hook(SurfaceView.class, "setSecure", never);
        // The picture in the recent apps list
        hook(Activity.class, "setRecentsScreenshotEnabled", new XC_MethodHook() {
            @Override
            protected void beforeHookedMethod(MethodHookParam p) { p.args[0] = true; }
        });
        XposedBridge.log("Tribrid: screenshots allowed in " + app.packageName);
    }

    private static void hook(Class<?> type, String method, XC_MethodHook hook) {
        try {
            XposedBridge.hookAllMethods(type, method, hook);
        } catch (Throwable e) {
            XposedBridge.log(e);
        }
    }
}
