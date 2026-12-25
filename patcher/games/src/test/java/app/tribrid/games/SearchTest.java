package app.tribrid.games;

import static org.junit.Assert.*;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.*;
import org.junit.Test;

public class SearchTest {
    private static final long BASE = 0x7000000000L;
    private static final class Fake implements Search.Memory {
        final byte[] b = new byte[3 << 20];
        final ByteBuffer v = ByteBuffer.wrap(b).order(ByteOrder.LITTLE_ENDIAN);
        public int read(long at, byte[] into, int n) { int i = at < BASE ? -1 : (int) (at - BASE); if (i < 0 || i >= b.length) return 0; n = Math.min(n, b.length - i); System.arraycopy(b, i, into, 0, n); return n; }
        public boolean write(long at, byte[] from) { int i = at < BASE ? -1 : (int) (at - BASE); if (i < 0 || i + from.length > b.length) return false; System.arraycopy(from, 0, b, i, from.length); return true; }
        List<long[]> all() { return Collections.singletonList(new long[] {BASE, BASE + b.length}); }
    }
    private static Search.Wanted w(String s) { return Search.Wanted.of(s); }
    private static Set<Long> places(Search s) { Set<Long> r = new TreeSet<>(); for (int i = 0; i < s.count; i++) r.add(s.at[i] - BASE); return r; }
    private static Set<Long> set(long... a) { Set<Long> r = new TreeSet<>(); for (long x : a) r.add(x); return r; }

    @Test public void findsEveryKindAndNarrows() {
        Fake m = new Fake(); Search s = new Search(m);
        m.v.putInt(100, 1250); m.v.putFloat(204, 1249.6f); m.v.putDouble(304, 1250.4); m.v.putInt(400, 1250); m.v.putInt((2 << 20) - 4, 1250);
        s.first(m.all(), w("1,250"), false);
        assertEquals(set(100, 204, 304, 400, (2 << 20) - 4), places(s));
        m.v.putInt(100, 1200); m.v.putFloat(204, 1200.2f);
        s.narrow(w("1200"), 0);
        assertEquals(set(100, 204), places(s));
        m.v.putInt(100, 1300);
        s.narrow(null, Search.UP);
        assertEquals(set(100), places(s));
        s.narrow(null, Search.SAME);
        assertEquals(1, s.count);
        assertTrue(Search.set(m, s.at[0], s.type[0], w("999999")));
        assertEquals(999999, m.v.getInt(100));
        assertFalse("too big for that place", Search.set(m, s.at[0], s.type[0], w("9999999999")));
        assertFalse("no decimals there", Search.set(m, s.at[0], s.type[0], w("1.5")));
        s.narrow(null, Search.DOWN);
        assertEquals(0, s.count);
    }

    @Test public void eachPlaceOnlyOnceAcrossParts() {
        Fake m = new Fake(); Search s = new Search(m);
        m.v.putDouble((1 << 20) - 8, 77.5); m.v.putInt(1 << 20, 4242);
        s.first(m.all(), w("77.5"), false); assertEquals(1, s.count);
        s.first(m.all(), w("4242"), false); assertEquals(1, s.count);
    }

    @Test public void scrambled() {
        Fake m = new Fake(); Search s = new Search(m);
        int k = 0x5b3f11a7;
        m.v.putInt(800, k); m.v.putInt(804, k ^ 350); m.v.putInt(900, k); m.v.putInt(904, k ^ Float.floatToRawIntBits(350f)); m.v.putInt(1000, 350);
        s.first(m.all(), w("350"), true);
        assertEquals(set(800, 900), places(s));
        for (int i = 0; i < 2; i++) assertTrue(Search.set(m, s.at[i], s.type[i], w("5000")));
        assertEquals(5000, m.v.getInt(800) ^ m.v.getInt(804));
        assertEquals(5000f, Float.intBitsToFloat(m.v.getInt(900) ^ m.v.getInt(904)), 0);
    }

    @Test public void bigAndCommonNumbers() {
        Fake m = new Fake(); Search s = new Search(m);
        m.v.putLong(1600, 5_000_000_000L);
        s.first(m.all(), w("5000000000"), false);
        assertEquals(Search.LONG, s.type[0]);
        assertTrue(Search.set(m, s.at[0], s.type[0], w("6000000000")));
        assertEquals(6_000_000_000L, m.v.getLong(1600));
        Search few = new Search(new Fake());
        List<long[]> lots = new ArrayList<>(); for (int i = 0; i < 4; i++) lots.add(new long[] {BASE, BASE + (3 << 20)});
        few.first(lots, w("0"), false);
        assertTrue(few.tooMany);
        assertEquals(Search.MOST, few.count);
    }

    @Test public void readsWhatIsTyped() {
        for (String bad : new String[] {"", "abc", "1.2.3", "-", "99999999999999999999"}) assertNull(bad, w(bad));
        assertEquals(-5, w(" -5 ").whole);
        assertTrue(w("12.5").fits(12.46)); assertFalse(w("12.5").fits(12.7)); assertFalse(w("0").fits(1e-40));
    }

    @Test public void memoryThatWentAway() {
        Fake m = new Fake(); Search s = new Search(m);
        m.v.putInt(40, 123456); s.first(m.all(), w("123456"), false);
        s.at[0] = 0; s.narrow(w("123456"), 0);
        assertEquals(0, s.count); assertNull(Search.look(m, 0, Search.INT)); assertFalse(Search.set(m, 0, Search.INT, w("1")));
    }

    @Test public void onlyTheGamesOwnMemory() {
        List<long[]> r = Search.regions(Arrays.asList(
            "12c00000-2ac00000 rw-p 00000000 00:00 0                                  [anon:dalvik-main space (region space)]",
            "7000000000-7000100000 rw-p 00000000 00:00 0                              [anon:scudo:primary]",
            "7100000000-7100001000 rw-p 00000000 00:00 0 ",
            "7200000000-7200001000 r--p 00000000 00:00 0                              [anon:libc_malloc]",
            "7300000000-7300001000 rw-s 00000000 00:05 9                              /dev/ashmem/x",
            "7400000000-7400001000 rw-p 00100000 fd:05 77                             /data/app/~~a==/game-b==/lib/arm64/libil2cpp.so",
            "7500000000-7500001000 rw-p 00000000 00:00 0                              [anon:stack_and_tls:123]"));
        assertEquals(3, r.size());
        assertEquals(0x7000000000L, r.get(0)[0]); assertEquals(0x7400001000L, r.get(2)[1]);
    }
}
