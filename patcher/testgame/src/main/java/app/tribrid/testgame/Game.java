package app.tribrid.testgame;

import android.app.Activity;
import android.app.Application;
import android.content.SharedPreferences;
import android.os.Bundle;
import android.view.Gravity;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.TextView;

import java.io.File;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.nio.file.Files;

/** Keeps its numbers in native memory, like games made with Unity or Unreal. */
public class Game extends Activity {
    private static long at;
    private static Object unsafe;
    private static final int KEY = 0x3c5a7e91;
    private TextView shown;

    private static Object call(String name, Class<?>[] types, Object... args) throws Exception { Method m = unsafe.getClass().getMethod(name, types); return m.invoke(unsafe, args); }
    private static int get(int i) throws Exception { return (int) call("getInt", new Class<?>[] {long.class}, at + i * 4L); }
    private static void put(int i, int v) throws Exception { call("putInt", new Class<?>[] {long.class, int.class}, at + i * 4L, v); }

    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);
        try {
            if (getIntent().getBooleanExtra("direct", false)) {
                Method m = Class.forName("app.tribrid.games.Overlay").getDeclaredMethod("attach", Application.class);
                m.setAccessible(true);
                m.invoke(null, getApplication());
            }
            if (unsafe == null) {
                Field f = Class.forName("sun.misc.Unsafe").getDeclaredField("theUnsafe");
                f.setAccessible(true);
                unsafe = f.get(null);
                at = (long) call("allocateMemory", new Class<?>[] {long.class}, 4096L);
                // As much as a big game uses, to see how long a search takes: --ei big 600
                for (int i = getIntent().getIntExtra("big", 0); i > 0; i--) call("setMemory", new Class<?>[] {long.class, long.class, byte.class}, call("allocateMemory", new Class<?>[] {long.class}, 1L << 20), 1L << 20, (byte) (i % 100 + 1));
                put(0, 7315); put(10, Float.floatToRawIntBits(86.5f)); put(20, KEY); put(21, KEY ^ 4417);
            }
            SharedPreferences p = getSharedPreferences(getPackageName() + ".v2.playerprefs", 0);
            if (!p.contains("Unlocked%20Level")) p.edit().putInt("Unlocked%20Level", 2).commit();
            File save = new File(getExternalFilesDir(null), "save.json");
            if (!save.exists()) Files.write(save.toPath(), "{\"stagePasses\":3}".getBytes());
        } catch (Exception e) {
            throw new RuntimeException(e);
        }
        LinearLayout l = new LinearLayout(this);
        l.setOrientation(LinearLayout.VERTICAL);
        l.setGravity(Gravity.CENTER);
        shown = new TextView(this);
        shown.setTextSize(20);
        l.addView(shown);
        Button hit = new Button(this);
        hit.setText("PLAY");
        hit.setOnClickListener(v -> {
            try {
                put(0, get(0) - 13);
                put(10, Float.floatToRawIntBits(Float.intBitsToFloat(get(10)) - 2.25f));
                put(21, ((get(20) ^ get(21)) + 5) ^ get(20));
            } catch (Exception e) { throw new RuntimeException(e); }
        });
        l.addView(hit);
        setContentView(l);
        shown.post(new Runnable() { @Override public void run() { draw(); shown.postDelayed(this, 300); } });
    }

    private void draw() {
        try {
            shown.setText("gold=" + get(0) + " health=" + Float.intBitsToFloat(get(10)) + " gems=" + (get(20) ^ get(21))
                + "\nlevel=" + getSharedPreferences(getPackageName() + ".v2.playerprefs", 0).getInt("Unlocked%20Level", 0)
                + " passes=" + new String(Files.readAllBytes(new File(getExternalFilesDir(null), "save.json").toPath())));
        } catch (Exception e) { shown.setText(e.toString()); }
    }
}
