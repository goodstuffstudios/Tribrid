package app.tribrid.games;

import android.annotation.SuppressLint;
import android.content.Context;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.text.InputType;
import android.text.format.DateUtils;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.View;
import android.view.inputmethod.EditorInfo;
import android.view.inputmethod.InputMethodManager;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import java.io.File;
import java.util.Locale;
import java.util.Map;

/** The tools' screen. Made of plain views, because it runs inside someone else's app and can't use a theme or resources. */
@SuppressLint({"ViewConstructor", "SetTextI18n"})
final class Panel extends FrameLayout {
    private static final int BACK = 0xff101c1f, CARD = 0xff1c2c30, ACCENT = 0xff7fd6cf, TEXT = 0xffe3ecee, MUTED = 0xff9fb3b7;
    private static final int SHOWN = 40;
    private final Tools tools;
    private final Runnable close;
    private final LinearLayout body;
    private final ScrollView scroll;
    private boolean inSaves, hidden;
    private String typed = "";
    /** The result being changed. */
    private long atPlace = -1;
    private byte atType;
    private File file;
    private String key, filter = "";

    Panel(Context c, Tools tools, Runnable close) {
        super(c);
        this.tools = tools;
        this.close = close;
        setBackgroundColor(0x80000000);
        setOnClickListener(v -> close.run());
        scroll = new ScrollView(c);
        scroll.setBackground(shape(BACK, dp(c, 20)));
        scroll.setClickable(true);
        body = new LinearLayout(c);
        body.setOrientation(LinearLayout.VERTICAL);
        int p = dp(c, 16);
        body.setPadding(p, p, p, p);
        scroll.addView(body);
        int width = Math.min(dp(c, 420), c.getResources().getDisplayMetrics().widthPixels - dp(c, 16));
        LayoutParams l = new LayoutParams(width, LayoutParams.WRAP_CONTENT, Gravity.CENTER);
        l.topMargin = l.bottomMargin = dp(c, 8);
        addView(scroll, l);
        show();
    }

    static int dp(Context c, int n) { return Math.round(n * c.getResources().getDisplayMetrics().density); }

    static GradientDrawable shape(int color, float radius) {
        GradientDrawable d = new GradientDrawable();
        d.setColor(color);
        d.setCornerRadius(radius);
        return d;
    }

    @Override
    public boolean dispatchKeyEvent(KeyEvent e) {
        if (e.getKeyCode() != KeyEvent.KEYCODE_BACK) return super.dispatchKeyEvent(e);
        if (e.getAction() == KeyEvent.ACTION_UP) back();
        return true;
    }

    private void back() {
        if (key != null) key = null; else if (file != null) { file = null; filter = ""; } else if (atPlace != -1) atPlace = -1; else { close.run(); return; }
        show();
    }

    // Small pieces

    private TextView text(String s, int size, int color) {
        TextView t = new TextView(getContext());
        t.setText(s);
        t.setTextSize(size);
        t.setTextColor(color);
        t.setPadding(0, dp(getContext(), 4), 0, dp(getContext(), 4));
        return t;
    }

    private void say(String s) { if (!s.isEmpty()) body.addView(text(s, 14, MUTED)); }

    private TextView button(String s, boolean strong, Runnable does) {
        TextView t = text(s, 15, strong ? BACK : TEXT);
        t.setTypeface(Typeface.DEFAULT_BOLD);
        t.setGravity(Gravity.CENTER);
        int h = dp(getContext(), 12), w = dp(getContext(), 10);
        t.setPadding(w, h, w, h);
        t.setMinHeight(dp(getContext(), 48));
        t.setBackground(shape(strong ? ACCENT : CARD, dp(getContext(), 14)));
        t.setAlpha(tools.busy ? 0.5f : 1);
        t.setOnClickListener(v -> { if (!tools.busy) does.run(); });
        return t;
    }

    private void row(View... all) {
        LinearLayout r = new LinearLayout(getContext());
        for (View v : all) {
            LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(0, LayoutParams.MATCH_PARENT, 1);
            if (r.getChildCount() > 0) p.leftMargin = dp(getContext(), 8);
            r.addView(v, p);
        }
        LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT);
        p.topMargin = dp(getContext(), 8);
        body.addView(r, p);
    }

    private void item(String title, String below, Runnable does) {
        LinearLayout r = new LinearLayout(getContext());
        r.setOrientation(LinearLayout.VERTICAL);
        int p = dp(getContext(), 12);
        r.setPadding(p, dp(getContext(), 6), p, dp(getContext(), 6));
        r.setBackground(shape(CARD, dp(getContext(), 12)));
        r.addView(text(title, 16, TEXT));
        if (!below.isEmpty()) r.addView(text(below, 13, MUTED));
        r.setOnClickListener(v -> { if (!tools.busy) does.run(); });
        LinearLayout.LayoutParams l = new LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT);
        l.topMargin = dp(getContext(), 8);
        body.addView(r, l);
    }

    private EditText field(String value, String hint, int type) {
        EditText e = new EditText(getContext());
        e.setInputType(type);
        e.setText(value);
        e.setHint(hint);
        e.setTextColor(TEXT);
        e.setHintTextColor(MUTED);
        e.setTextSize(18);
        e.setImeOptions(EditorInfo.IME_FLAG_NO_EXTRACT_UI | EditorInfo.IME_FLAG_NO_FULLSCREEN | EditorInfo.IME_ACTION_DONE);
        int p = dp(getContext(), 12);
        e.setPadding(p, p, p, p);
        e.setBackground(shape(CARD, dp(getContext(), 12)));
        LinearLayout.LayoutParams l = new LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT);
        l.topMargin = dp(getContext(), 8);
        body.addView(e, l);
        return e;
    }

    private static final int NUMBER = InputType.TYPE_CLASS_NUMBER | InputType.TYPE_NUMBER_FLAG_SIGNED | InputType.TYPE_NUMBER_FLAG_DECIMAL;
    private static final int LINE = InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS;

    private void hideKeyboard() { getContext().getSystemService(InputMethodManager.class).hideSoftInputFromWindow(getWindowToken(), 0); }

    private static String number(double v) {
        return v == Math.rint(v) && Math.abs(v) < 1e15 ? String.format(Locale.ROOT, "%d", (long) v) : String.format(Locale.ROOT, "%.4g", v).replaceAll("(\\.\\d*?)0+$", "$1");
    }

    // The screens

    private void show() {
        body.removeAllViews();
        LinearLayout top = new LinearLayout(getContext());
        top.setGravity(Gravity.CENTER_VERTICAL);
        TextView title = text("Game tools", 20, TEXT);
        title.setTypeface(Typeface.DEFAULT_BOLD);
        top.addView(title, new LinearLayout.LayoutParams(0, LayoutParams.WRAP_CONTENT, 1));
        boolean deeper = file != null || atPlace != -1;
        top.addView(button(deeper ? "Back" : "Close", false, this::back));
        body.addView(top);
        if (!deeper) row(button("Numbers", !inSaves, () -> { inSaves = false; show(); }), button("Saves", inSaves, () -> { inSaves = true; tools.said = ""; show(); }));
        if (inSaves) saves(); else if (atPlace != -1) change(); else numbers();
    }

    private void after() { if (isAttachedToWindow()) show(); }

    private void numbers() {
        Search s = tools.search();
        if (tools.busy) { say("Searching…"); return; }
        boolean going = tools.started && s != null && s.count > 0;
        say(going ? "Now let the number change in the game, come back and type what it is now." : "Type a number you see in the game, like your gold.");
        EditText e = field(typed, "Number", NUMBER);
        if (going) {
            row(button("Narrow down", true, () -> { Search.Wanted w = read(e); if (w != null) { tools.narrow(w, 0, this::after); show(); } }),
                button("Start over", false, () -> { tools.started = false; tools.said = ""; show(); }));
            say("No exact number? Say how it moved since the last search:");
            row(button("Up", false, () -> way(Search.UP)), button("Down", false, () -> way(Search.DOWN)), button("Same", false, () -> way(Search.SAME)));
        } else {
            row(button("Plain", !hidden, () -> { typed = e.getText().toString(); hidden = false; show(); }), button("Scrambled", hidden, () -> { typed = e.getText().toString(); hidden = true; show(); }));
            row(button("Search", true, () -> { Search.Wanted w = read(e); if (w != null) { tools.find(w, hidden, this::after); show(); } }));
        }
        say(tools.said);
        if (tools.heldCount() > 0) row(button("Stop keeping " + tools.heldCount() + (tools.heldCount() == 1 ? " number" : " numbers"), false, () -> { tools.letGo(); show(); }));
        if (!going) return;
        body.addView(text(s.count == 1 ? "1 place" : String.format(Locale.ROOT, "%,d places", s.count), 16, ACCENT));
        if (s.count > SHOWN) { say("Narrow it down to " + SHOWN + " or fewer to see them."); return; }
        for (int i = 0; i < s.count; i++) {
            long at = s.at[i];
            byte t = s.type[i];
            Long now = tools.look(at, t);
            item(now == null ? "Gone" : number(Search.value(t, now)), (t == Search.INT || t == Search.LONG ? "Whole number" : t == Search.FLOAT || t == Search.DOUBLE ? "Decimal number" : "Scrambled")
                + (tools.isHeld(at) ? " · kept there" : ""), () -> { atPlace = at; atType = t; tools.said = ""; show(); });
        }
    }

    private Search.Wanted read(EditText e) {
        typed = e.getText().toString();
        Search.Wanted w = Search.Wanted.of(typed);
        if (w == null) { tools.said = "Type a number first"; show(); } else hideKeyboard();
        return w;
    }

    private void way(int which) { tools.narrow(null, which, this::after); show(); }

    private void change() {
        Long now = tools.look(atPlace, atType);
        say("It is " + (now == null ? "gone" : number(Search.value(atType, now))) + " now. Change it to:");
        EditText e = field("", "New number", NUMBER);
        row(button("Change", true, () -> set(e, false)), button("Change and keep", false, () -> set(e, true)));
        say(tools.said);
        say("Keep writes it again ten times a second, for things like health.");
    }

    private void set(EditText e, boolean keep) {
        Search.Wanted w = Search.Wanted.of(e.getText().toString());
        if (w == null) { tools.said = "Type a number first"; show(); return; }
        hideKeyboard();
        long at = atPlace;
        byte t = atType;
        atPlace = -1;
        tools.set(at, t, w, keep, this::after);
        show();
    }

    private void saves() {
        if (file == null) {
            say("Files this game changed last come first. Saving a change closes the game, so finish what you're doing before you start.");
            say(tools.said);
            boolean any = false;
            for (File f : tools.saves.list()) {
                any = true;
                item(Saves.readable(f.getName()), (tools.saves.isSettings(f) ? "Settings · " : "File · ") + DateUtils.getRelativeTimeSpanString(f.lastModified()), () -> { file = f; tools.said = ""; show(); scroll.scrollTo(0, 0); });
            }
            if (!any) say("This game has no saves yet.");
            return;
        }
        body.addView(text(Saves.readable(file.getName()), 16, ACCENT));
        try {
            if (tools.saves.hasEarlier(file) && key == null) row(button("Undo the last change and close the game", false, () -> attempt(() -> tools.saves.putBack(file))));
            say(tools.said);
            if (tools.saves.isSettings(file)) settings(); else textFile();
        } catch (Exception e) {
            say("This can't be read: " + e.getMessage());
        }
    }

    private void settings() {
        Map<String, Object> all = tools.saves.values(file);
        if (key != null && all.containsKey(key)) {
            Object old = all.get(key);
            say(Saves.readable(key));
            EditText e = field(Saves.readable(String.valueOf(old)), "New value", old instanceof String ? InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_MULTI_LINE | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
                : old instanceof Boolean ? LINE : NUMBER);
            row(button("Save and close the game", true, () -> {
                Object now = Saves.same(old, e.getText().toString());
                if (now == null) { tools.said = old instanceof Boolean ? "Type true or false" : "Type a number that fits"; show(); }
                else attempt(() -> tools.saves.saveValue(file, key, now));
            }));
            return;
        }
        EditText e = field(filter, "Find, like level or gold", LINE);
        row(button("Find", false, () -> { filter = e.getText().toString().trim(); hideKeyboard(); show(); }));
        int shown = 0;
        for (Map.Entry<String, Object> v : all.entrySet()) {
            String name = Saves.readable(v.getKey()), value = Saves.readable(String.valueOf(v.getValue()));
            if (!name.toLowerCase(Locale.ROOT).contains(filter.toLowerCase(Locale.ROOT)) && !value.contains(filter)) continue;
            if (++shown > 150) { say("There are more. Use Find."); break; }
            item(name, value.length() > 80 ? value.substring(0, 80) + "…" : value, () -> { key = v.getKey(); tools.said = ""; show(); scroll.scrollTo(0, 0); });
        }
        if (shown == 0) say("Nothing here" + (filter.isEmpty() ? "." : " with that name or value."));
    }

    private void textFile() throws Exception {
        String s = Saves.text(file);
        if (s == null) { say("This file isn't text, so it can't be changed here."); return; }
        say("Change only the values. A mistake in the rest can make the game ignore this save.");
        EditText e = field(s, "", InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_MULTI_LINE | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
        e.setTextSize(14);
        e.setTypeface(Typeface.MONOSPACE);
        e.setMaxLines(14);
        e.setImeOptions(EditorInfo.IME_FLAG_NO_EXTRACT_UI | EditorInfo.IME_FLAG_NO_FULLSCREEN);
        row(button("Save and close the game", true, () -> attempt(() -> tools.saves.saveText(file, e.getText().toString()))));
    }

    private interface Risky { void run() throws Exception; }

    private void attempt(Risky r) {
        try {
            r.run();
        } catch (Exception e) {
            tools.said = "That didn't work: " + e.getMessage();
            show();
        }
    }
}
