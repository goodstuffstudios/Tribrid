package app.tribrid.games;

import android.content.Context;
import android.content.SharedPreferences;
import android.net.Uri;
import android.os.Process;

import java.io.File;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;

/** The game's settings and save files. Every change keeps the version before it, and ends the game so it can't write over the change. */
final class Saves {
    private static final int BIGGEST_TEXT = 512 * 1024;
    private final Context c;
    private final File prefs;

    Saves(Context c) {
        this.c = c;
        prefs = new File(c.getDataDir(), "shared_prefs");
    }

    /** Most recently changed first, because that is usually the save. */
    List<File> list() {
        List<File> found = new ArrayList<>();
        File[] settings = prefs.listFiles((d, n) -> n.endsWith(".xml"));
        if (settings != null) Collections.addAll(found, settings);
        walk(c.getFilesDir(), 0, found);
        File outside = c.getExternalFilesDir(null);
        if (outside != null) walk(outside, 0, found);
        Collections.sort(found, (a, b) -> Long.compare(b.lastModified(), a.lastModified()));
        return found.subList(0, Math.min(200, found.size()));
    }

    private static void walk(File dir, int depth, List<File> into) {
        File[] all = dir.listFiles();
        if (all == null || depth > 5) return;
        for (File f : all) {
            if (into.size() > 5000) return;
            if (f.isDirectory()) walk(f, depth + 1, into);
            else if (f.length() > 0 && f.length() <= BIGGEST_TEXT) into.add(f);
        }
    }

    boolean isSettings(File f) { return prefs.equals(f.getParentFile()); }

    private SharedPreferences open(File f) { return c.getSharedPreferences(f.getName().substring(0, f.getName().length() - 4), Context.MODE_PRIVATE); }

    /** Raw key to value. Lists are left out. */
    Map<String, Object> values(File f) {
        Map<String, Object> found = new TreeMap<>();
        for (Map.Entry<String, ?> e : open(f).getAll().entrySet()) if (e.getValue() != null && !(e.getValue() instanceof Set)) found.put(e.getKey(), e.getValue());
        return found;
    }

    /** Unity writes names and text like in a web address. */
    static String readable(String s) { return s.indexOf('%') < 0 ? s : Uri.decode(s); }

    /** The same kind of value as before, or null if the text doesn't fit it. */
    static Object same(Object before, String typed) {
        try {
            String t = typed.trim();
            if (before instanceof Integer) return Integer.valueOf(t);
            if (before instanceof Long) return Long.valueOf(t);
            if (before instanceof Float) { Float f = Float.valueOf(t); return f.isNaN() || f.isInfinite() ? null : f; }
            if (before instanceof Boolean) return t.equalsIgnoreCase("true") ? Boolean.TRUE : t.equalsIgnoreCase("false") ? Boolean.FALSE : null;
            return ((String) before).indexOf('%') < 0 ? typed : Uri.encode(typed);
        } catch (NumberFormatException e) {
            return null;
        }
    }

    void saveValue(File f, String key, Object value) throws IOException {
        keep(f);
        SharedPreferences.Editor e = open(f).edit();
        if (value instanceof Integer) e.putInt(key, (Integer) value);
        else if (value instanceof Long) e.putLong(key, (Long) value);
        else if (value instanceof Float) e.putFloat(key, (Float) value);
        else if (value instanceof Boolean) e.putBoolean(key, (Boolean) value);
        else e.putString(key, (String) value);
        if (!e.commit()) throw new IOException("The phone didn't save it");
        end();
    }

    /** Null if it isn't text. */
    static String text(File f) throws IOException {
        byte[] raw = Files.readAllBytes(f.toPath());
        for (byte b : raw) if (b == 0) return null;
        try {
            return StandardCharsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(raw)).toString();
        } catch (CharacterCodingException e) {
            return null;
        }
    }

    void saveText(File f, String text) throws IOException {
        keep(f);
        // Into the same file, so it keeps its permissions
        Files.write(f.toPath(), text.getBytes(StandardCharsets.UTF_8));
        end();
    }

    private File copyOf(File f) { return new File(new File(c.getNoBackupFilesDir(), "tribrid_saves"), Uri.encode(f.getPath())); }

    private void keep(File f) throws IOException {
        File copy = copyOf(f);
        Files.createDirectories(copy.getParentFile().toPath());
        Files.copy(f.toPath(), copy.toPath(), StandardCopyOption.REPLACE_EXISTING);
    }

    boolean hasEarlier(File f) { return copyOf(f).exists(); }

    void putBack(File f) throws IOException {
        File copy = copyOf(f);
        Files.write(f.toPath(), Files.readAllBytes(copy.toPath()));
        Files.delete(copy.toPath());
        end();
    }

    private static void end() { Process.killProcess(Process.myPid()); }
}
