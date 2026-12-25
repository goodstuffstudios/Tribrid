package app.tribrid.games;

import android.content.Context;
import android.os.Handler;
import android.os.HandlerThread;
import android.os.Looper;

import java.util.LinkedHashMap;
import java.util.Map;

/** What outlives the panel: the search and the numbers being kept. */
final class Tools {
    static final class Held { final byte type; final Search.Wanted value; Held(byte t, Search.Wanted v) { type = t; value = v; } }

    final Saves saves;
    final Handler main = new Handler(Looper.getMainLooper());
    /** By address. Only used on the worker. */
    private final Map<Long, Held> held = new LinkedHashMap<>();
    private final Handler worker, keeper;
    private OwnMemory memory;
    private volatile Search search;
    volatile boolean busy;
    boolean started;
    String said = "";

    Tools(Context c) {
        saves = new Saves(c);
        worker = handler("Tribrid search");
        keeper = handler("Tribrid keep");
    }

    private static Handler handler(String name) {
        HandlerThread t = new HandlerThread(name, android.os.Process.THREAD_PRIORITY_BACKGROUND);
        t.start();
        return new Handler(t.getLooper());
    }

    Search search() { return search; }

    private OwnMemory memory() throws Exception {
        if (memory == null) memory = new OwnMemory();
        return memory;
    }

    interface Work { void run(OwnMemory m) throws Exception; }

    /** Runs away from the game's own thread, then tells the panel. */
    void run(Work work, Runnable after) {
        if (busy) return;
        busy = true;
        worker.post(() -> {
            String problem = null;
            try {
                work.run(memory());
            } catch (OutOfMemoryError e) {
                search = null;
                started = false;
                problem = "The game has too little memory left for this search";
            } catch (Throwable e) {
                android.util.Log.w("GameTools", e);
                problem = "This phone doesn't let the game read its own memory";
            }
            String p = problem;
            main.post(() -> { busy = false; if (p != null) said = p; after.run(); });
        });
    }

    void find(Search.Wanted w, boolean hidden, Runnable after) {
        run(m -> {
            search = null; // frees the last one
            Search s = new Search(m);
            search = s;
            java.util.List<long[]> regions = m.regions();
            long size = 0, start = System.currentTimeMillis();
            for (long[] r : regions) size += r[1] - r[0];
            s.first(regions, w, hidden);
            android.util.Log.i("GameTools", "searched " + (size >> 20) + " MB in " + (System.currentTimeMillis() - start) + " ms");
            started = !s.tooMany;
            said = s.tooMany ? "This number is in too many places. Play until it is a less common number, then search again."
                : s.count == 0 ? "Nothing found. Try Scrambled, or look in Saves." : "";
        }, after);
    }

    void narrow(Search.Wanted w, int way, Runnable after) {
        run(m -> {
            Search s = search;
            if (s == null) return;
            s.narrow(w, way);
            said = s.count == 0 ? "None of them match any more. Start over." : "";
        }, after);
    }

    void set(long at, byte type, Search.Wanted w, boolean keep, Runnable after) {
        run(m -> {
            boolean ok = Search.set(m, at, type, w);
            synchronized (held) { if (ok && keep) held.put(at, new Held(type, w)); else held.remove(at); }
            if (ok && keep) { keeper.removeCallbacks(again); keeper.post(again); }
            said = ok ? (keep ? "Changed, and kept there" : "Changed. If the game shows the old number, let it change once") : "That didn't fit there";
        }, after);
    }

    private final Runnable again = new Runnable() {
        @Override
        public void run() {
            OwnMemory m = memory;
            synchronized (held) {
                if (m == null || held.isEmpty()) return;
                held.entrySet().removeIf(e -> !Search.set(m, e.getKey(), e.getValue().type, e.getValue().value));
            }
            keeper.postDelayed(this, 100);
        }
    };

    boolean isHeld(long at) { synchronized (held) { return held.containsKey(at); } }
    int heldCount() { synchronized (held) { return held.size(); } }
    void letGo() { synchronized (held) { held.clear(); } }
    Long look(long at, byte type) { return memory == null ? null : Search.look(memory, at, type); }
}
