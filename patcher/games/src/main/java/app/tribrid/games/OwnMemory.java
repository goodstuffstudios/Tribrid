package app.tribrid.games;

import android.system.ErrnoException;
import android.system.Os;
import android.system.OsConstants;

import java.io.FileDescriptor;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Paths;
import java.util.List;

/** The memory of this process. Reading a part that is gone fails here, where a pointer would crash the game. */
final class OwnMemory implements Search.Memory {
    private static final int GET_DUMPABLE = 3, SET_DUMPABLE = 4;
    private final FileDescriptor file;

    OwnMemory() throws ErrnoException {
        // The file belongs to root while the process isn't "dumpable", so it is that for a moment
        int before = Os.prctl(GET_DUMPABLE, 0, 0, 0, 0);
        if (before != 1) Os.prctl(SET_DUMPABLE, 1, 0, 0, 0);
        try {
            file = Os.open("/proc/self/mem", OsConstants.O_RDWR | OsConstants.O_CLOEXEC, 0);
        } finally {
            if (before == 0) Os.prctl(SET_DUMPABLE, 0, 0, 0, 0);
        }
    }

    @Override
    public int read(long at, byte[] into, int length) {
        try {
            return Os.pread(file, into, 0, length, at);
        } catch (Exception e) {
            return 0;
        }
    }

    @Override
    public boolean write(long at, byte[] from) {
        try {
            return Os.pwrite(file, from, 0, from.length, at) == from.length;
        } catch (Exception e) {
            return false;
        }
    }

    List<long[]> regions() throws IOException { return Search.regions(Files.readAllLines(Paths.get("/proc/self/maps"))); }
}
