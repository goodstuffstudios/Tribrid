package app.tribrid.games;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/** Finds numbers in memory and narrows them down. Knows nothing about Android, so it can be tested on a computer. */
final class Search {
    interface Memory {
        /** How many bytes were read, 0 or less if none. */
        int read(long at, byte[] into, int length);
        boolean write(long at, byte[] from);
    }

    static final byte INT = 0, LONG = 1, FLOAT = 2, DOUBLE = 3, /* two neighbours that give the number when XORed */ HIDDEN_INT = 4, HIDDEN_FLOAT = 5;
    static final int SAME = 0, CHANGED = 1, UP = 2, DOWN = 3;
    static final int MOST = 2_000_000;
    private static final int CHUNK = 1 << 20;

    /** What the player typed. */
    static final class Wanted {
        final double number;
        final long whole;
        final boolean isWhole;
        /** Games show 99.6 as 99 or 100, so decimals match anything that could be shown this way. */
        final double slack;

        private Wanted(double number, long whole, boolean isWhole, double slack) {
            this.number = number; this.whole = whole; this.isWhole = isWhole; this.slack = slack;
        }

        /** Null if it isn't a number. */
        static Wanted of(String typed) {
            String t = typed.trim().replace(" ", "").replace(",", "");
            if (!t.matches("-?\\d{1,18}(\\.\\d{1,6})?")) return null;
            int dot = t.indexOf('.');
            double number = Double.parseDouble(t);
            return dot < 0 ? new Wanted(number, Long.parseLong(t), true, 1) : new Wanted(number, 0, false, Math.pow(10, dot + 1 - t.length()));
        }

        boolean fits(double v) {
            // Tiny values are other data that only looks like a decimal number
            return v == number || (Math.abs(v - number) < slack && (v == 0 || Math.abs(v) > 1e-6));
        }

        boolean fitsInt() { return isWhole && whole >= Integer.MIN_VALUE && whole <= Integer.MAX_VALUE; }
    }

    private final Memory memory;
    long[] at = new long[1024];
    /** The bits last seen there. */
    long[] seen = new long[1024];
    byte[] type = new byte[1024];
    int count;
    /** There were more than can be kept, so this result is incomplete. */
    boolean tooMany;
    volatile boolean stop;

    Search(Memory memory) { this.memory = memory; }

    private boolean add(long where, byte t, long bits) {
        if (count == MOST) { tooMany = true; return false; }
        if (count == at.length) {
            int size = Math.min(MOST, count * 2);
            at = Arrays.copyOf(at, size); seen = Arrays.copyOf(seen, size); type = Arrays.copyOf(type, size);
        }
        at[count] = where; type[count] = t; seen[count++] = bits;
        return true;
    }

    /** Looks through all [from, to) pairs. */
    void first(List<long[]> regions, Wanted w, boolean hidden) {
        count = 0;
        tooMany = false;
        byte[] raw = new byte[CHUNK + 8];
        int[] ints = new int[CHUNK / 4 + 2];
        for (long[] r : regions) for (long from = r[0]; from < r[1]; from += CHUNK) {
            if (stop) return;
            // A little of the next part too, for numbers across the border
            int got = memory.read(from, raw, (int) Math.min(CHUNK + 8, r[1] - from));
            if (got < 4) continue;
            int n = got / 4, own = Math.min(n, CHUNK / 4);
            ByteBuffer.wrap(raw, 0, n * 4).order(ByteOrder.LITTLE_ENDIAN).asIntBuffer().get(ints, 0, n);
            if (!(hidden ? hidden(ints, n, own, from, w) : plain(ints, n, own, from, w))) return;
        }
    }

    private boolean plain(int[] a, int n, int own, long base, Wanted w) {
        boolean isInt = w.fitsInt();
        int whole = (int) w.whole;
        for (int i = 0; i < own; i++) {
            int v = a[i];
            if (isInt) { if (v == whole) { if (!add(base + i * 4L, INT, v & 0xffffffffL)) return false; continue; } }
            else if (w.isWhole && (i & 1) == 0 && i + 1 < n && pair(a, i) == w.whole && !add(base + i * 4L, LONG, w.whole)) return false;
            if (v != 0 && w.fits(Float.intBitsToFloat(v)) && !add(base + i * 4L, FLOAT, v & 0xffffffffL)) return false;
            if ((i & 1) == 0 && i + 1 < n && a[i + 1] != 0) {
                long d = pair(a, i);
                if (w.fits(Double.longBitsToDouble(d)) && !add(base + i * 4L, DOUBLE, d)) return false;
            }
        }
        return true;
    }

    private boolean hidden(int[] a, int n, int own, long base, Wanted w) {
        boolean isInt = w.fitsInt();
        for (int i = 0; i < own && i + 1 < n; i++) {
            if (a[i] == 0 || a[i + 1] == 0) continue; // one of them zero means it isn't hidden
            int v = a[i] ^ a[i + 1];
            if (isInt && v == (int) w.whole) { if (!add(base + i * 4L, HIDDEN_INT, v & 0xffffffffL)) return false; }
            else if (v != 0 && w.fits(Float.intBitsToFloat(v)) && !add(base + i * 4L, HIDDEN_FLOAT, v & 0xffffffffL)) return false;
        }
        return true;
    }

    private static long pair(int[] a, int i) { return (a[i] & 0xffffffffL) | ((long) a[i + 1] << 32); }

    /** Keeps what now has this number, or with w = null, what went the given way since the last look. */
    void narrow(Wanted w, int way) {
        byte[] raw = new byte[1 << 16];
        long start = 0;
        int got = 0, kept = 0;
        for (int i = 0; i < count; i++) {
            if (stop) break;
            int size = size(type[i]);
            // The addresses are in order, so one read serves many
            if (got <= 0 || at[i] < start || at[i] + size > start + got) { start = at[i]; got = memory.read(start, raw, raw.length); if (got < size) { got = 0; continue; } }
            long now = bits(raw, (int) (at[i] - start), type[i]);
            boolean keep;
            if (w != null) keep = matches(w, type[i], now);
            else {
                int c = Double.compare(value(type[i], now), value(type[i], seen[i]));
                keep = way == SAME ? now == seen[i] : way == CHANGED ? now != seen[i] : way == UP ? c > 0 : c < 0;
            }
            if (keep) { at[kept] = at[i]; type[kept] = type[i]; seen[kept++] = now; }
        }
        count = kept;
    }

    private static boolean matches(Wanted w, byte t, long bits) {
        if (t == INT || t == HIDDEN_INT) return w.fitsInt() && (int) bits == (int) w.whole;
        if (t == LONG) return w.isWhole && bits == w.whole;
        return w.fits(value(t, bits));
    }

    static int size(byte t) { return t == INT || t == FLOAT ? 4 : 8; }

    private static long bits(byte[] raw, int i, byte t) {
        ByteBuffer b = ByteBuffer.wrap(raw).order(ByteOrder.LITTLE_ENDIAN);
        if (t == LONG || t == DOUBLE) return b.getLong(i);
        return (t == HIDDEN_INT || t == HIDDEN_FLOAT ? b.getInt(i) ^ b.getInt(i + 4) : b.getInt(i)) & 0xffffffffL;
    }

    static double value(byte t, long bits) {
        return t == LONG ? bits : t == DOUBLE ? Double.longBitsToDouble(bits) : t == FLOAT || t == HIDDEN_FLOAT ? Float.intBitsToFloat((int) bits) : (int) bits;
    }

    /** What is there now, or null if that memory is gone. */
    static Long look(Memory m, long at, byte t) {
        byte[] raw = new byte[8];
        return m.read(at, raw, size(t)) < size(t) ? null : bits(raw, 0, t);
    }

    static boolean fits(Wanted w, byte t) { return t == LONG ? w.isWhole : t != INT && t != HIDDEN_INT || w.fitsInt(); }

    static boolean set(Memory m, long at, byte t, Wanted w) {
        if (!fits(w, t)) return false;
        ByteBuffer b = ByteBuffer.allocate(t == LONG || t == DOUBLE ? 8 : 4).order(ByteOrder.LITTLE_ENDIAN);
        int four = t == INT || t == HIDDEN_INT ? (int) w.whole : Float.floatToRawIntBits((float) w.number);
        if (t == LONG) b.putLong(w.whole);
        else if (t == DOUBLE) b.putDouble(w.number);
        else if (t == INT || t == FLOAT) b.putInt(four);
        else {
            // Keep the first half and change the second, so together they give the new number
            byte[] key = new byte[4];
            if (m.read(at, key, 4) < 4) return false;
            b.putInt(four ^ ByteBuffer.wrap(key).order(ByteOrder.LITTLE_ENDIAN).getInt());
            at += 4;
        }
        return m.write(at, b.array());
    }

    /**
     * The memory where native engines keep their numbers, from /proc/self/maps. Java's own memory is left out:
     * Android moves things around in it, so a kept address would soon belong to something else.
     */
    static List<long[]> regions(List<String> maps) {
        List<long[]> found = new ArrayList<>();
        for (String line : maps) {
            String[] p = line.trim().split("\\s+", 6);
            if (p.length < 5 || !p[1].startsWith("rw") || !p[1].endsWith("p")) continue;
            String name = p.length > 5 ? p[5] : "";
            if (name.contains("dalvik") || name.contains("stack") || name.startsWith("/dev/") || name.startsWith("/system") || name.startsWith("/apex/")
                || name.startsWith("/vendor/") || name.startsWith("/product/") || name.contains("jit") || name.contains("linker") || name.startsWith("[v")
                || name.contains(".art") || name.contains(".oat")) continue;
            String[] ends = p[0].split("-");
            found.add(new long[] {Long.parseUnsignedLong(ends[0], 16), Long.parseUnsignedLong(ends[1], 16)});
        }
        return found;
    }
}
