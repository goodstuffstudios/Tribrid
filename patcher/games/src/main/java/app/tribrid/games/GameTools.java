package app.tribrid.games;

import android.app.Application;
import android.app.Instrumentation;

import de.robv.android.xposed.IXposedHookLoadPackage;
import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XposedBridge;
import de.robv.android.xposed.callbacks.XC_LoadPackage.LoadPackageParam;

/** Starts the tools inside the patched game. */
public class GameTools implements IXposedHookLoadPackage {
    private static boolean done;

    @Override
    public void handleLoadPackage(LoadPackageParam app) {
        if (done) return;
        done = true;
        XposedBridge.hookAllMethods(Instrumentation.class, "callApplicationOnCreate", new XC_MethodHook() {
            @Override
            protected void beforeHookedMethod(MethodHookParam p) {
                try {
                    Overlay.attach((Application) p.args[0]);
                } catch (Throwable e) {
                    XposedBridge.log(e);
                }
            }
        });
    }
}
