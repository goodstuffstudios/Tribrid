package app.tribrid.testmodule;

import android.widget.TextView;

import de.robv.android.xposed.IXposedHookLoadPackage;
import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XposedBridge;
import de.robv.android.xposed.callbacks.XC_LoadPackage.LoadPackageParam;

public class Mark implements IXposedHookLoadPackage {
    @Override
    public void handleLoadPackage(LoadPackageParam app) {
        XposedBridge.hookAllMethods(TextView.class, "setText", new XC_MethodHook() {
            @Override
            protected void beforeHookedMethod(MethodHookParam p) { if ("PLAY".equals(p.args[0])) p.args[0] = "PLAY MARKED"; }
        });
    }
}
