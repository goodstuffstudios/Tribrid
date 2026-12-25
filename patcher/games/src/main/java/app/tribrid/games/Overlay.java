package app.tribrid.games;

import android.annotation.SuppressLint;
import android.app.Activity;
import android.app.Application;
import android.graphics.PixelFormat;
import android.os.Bundle;
import android.util.Log;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewConfiguration;
import android.view.WindowManager;
import android.view.WindowManager.LayoutParams;
import android.widget.TextView;

/** A small button over the game that opens the tools. Its windows belong to the game's own screen, so no permission is needed. */
final class Overlay implements Application.ActivityLifecycleCallbacks {
    private static Overlay only;
    private final Tools tools;
    private Activity on;
    private View button;
    private Panel panel;
    private int x = -1, y;

    private Overlay(Application app) { tools = new Tools(app); }

    static void attach(Application app) {
        if (only != null) return;
        only = new Overlay(app);
        app.registerActivityLifecycleCallbacks(only);
    }

    @Override
    public void onActivityResumed(Activity a) {
        clear();
        on = a;
        // The game's window has to be there first
        a.getWindow().getDecorView().post(() -> { if (on == a && button == null && panel == null) showButton(); });
    }

    @Override public void onActivityPaused(Activity a) { if (on == a) clear(); }

    private void clear() {
        remove(button);
        remove(panel);
        button = null; panel = null; on = null;
    }

    private void remove(View v) {
        if (v == null || on == null) return;
        try { on.getWindowManager().removeViewImmediate(v); } catch (RuntimeException ignored) { }
    }

    private boolean add(View v, LayoutParams p) {
        try {
            on.getWindowManager().addView(v, p);
            return true;
        } catch (RuntimeException e) {
            Log.w("GameTools", "no window", e);
            return false;
        }
    }

    @SuppressLint("ClickableViewAccessibility")
    private void showButton() {
        TextView b = new TextView(on);
        int size = Panel.dp(on, 44);
        b.setText("±");
        b.setTextSize(22);
        b.setTextColor(0xffffffff);
        b.setGravity(Gravity.CENTER);
        b.setIncludeFontPadding(false);
        b.setContentDescription("Game tools");
        b.setBackground(Panel.shape(0xb0205a60, size / 2f));
        LayoutParams p = new LayoutParams(size, size, LayoutParams.TYPE_APPLICATION, LayoutParams.FLAG_NOT_FOCUSABLE | LayoutParams.FLAG_NOT_TOUCH_MODAL, PixelFormat.TRANSLUCENT);
        p.gravity = Gravity.TOP | Gravity.LEFT;
        p.setTitle("Game tools button");
        if (x < 0) { x = 0; y = Panel.dp(on, 96); }
        p.x = x; p.y = y;
        int slop = ViewConfiguration.get(on).getScaledTouchSlop();
        WindowManager windows = on.getWindowManager();
        b.setOnClickListener(v -> showPanel());
        b.setOnTouchListener(new View.OnTouchListener() {
            float downX, downY;
            int fromX, fromY;
            boolean moved;

            @Override
            public boolean onTouch(View v, MotionEvent e) {
                switch (e.getActionMasked()) {
                    case MotionEvent.ACTION_DOWN: downX = e.getRawX(); downY = e.getRawY(); fromX = p.x; fromY = p.y; moved = false; return true;
                    case MotionEvent.ACTION_MOVE:
                        float dx = e.getRawX() - downX, dy = e.getRawY() - downY;
                        if (Math.hypot(dx, dy) > slop) moved = true;
                        if (moved) {
                            android.util.DisplayMetrics m = v.getResources().getDisplayMetrics();
                            x = p.x = Math.max(0, Math.min(m.widthPixels - size, fromX + (int) dx));
                            y = p.y = Math.max(0, Math.min(m.heightPixels - size, fromY + (int) dy));
                            windows.updateViewLayout(v, p);
                        }
                        return true;
                    case MotionEvent.ACTION_UP: if (!moved) v.performClick(); return true;
                    default: return true;
                }
            }
        });
        if (add(b, p)) button = b;
    }

    private void showPanel() {
        if (on == null || panel != null) return;
        remove(button);
        button = null;
        Panel made = new Panel(on, tools, () -> { remove(panel); panel = null; if (on != null) showButton(); });
        LayoutParams p = new LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT, LayoutParams.TYPE_APPLICATION, 0, PixelFormat.TRANSLUCENT);
        p.softInputMode = LayoutParams.SOFT_INPUT_ADJUST_RESIZE | LayoutParams.SOFT_INPUT_STATE_HIDDEN;
        p.setTitle("Game tools");
        if (add(made, p)) panel = made; else showButton();
    }

    @Override public void onActivityCreated(Activity a, Bundle b) { }
    @Override public void onActivityStarted(Activity a) { }
    @Override public void onActivityStopped(Activity a) { }
    @Override public void onActivitySaveInstanceState(Activity a, Bundle b) { }
    @Override public void onActivityDestroyed(Activity a) { if (on == a) clear(); }
}
