package rikka.shizuku.server;

import static rikka.shizuku.server.ServerConstants.PERMISSION;

import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import android.os.Build;
import android.util.AtomicFile;

import androidx.annotation.Nullable;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileNotFoundException;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStreamReader;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

import kotlin.collections.ArraysKt;
import rikka.hidden.compat.PackageManagerApis;
import rikka.shizuku.server.util.Android17Compat;
import rikka.shizuku.server.util.InstalledPackagesCompat;
import rikka.hidden.compat.UserManagerApis;
import rikka.shizuku.server.ktx.HandlerKt;

public class ShizukuConfigManager extends ConfigManager {

    private static final Gson GSON_IN = new GsonBuilder()
            .create();
    private static final Gson GSON_OUT = new GsonBuilder()
            .setVersion(ShizukuConfig.LATEST_VERSION)
            .create();

    // Short, so a grant isn't lost if the server is killed right after it
    private static final long WRITE_DELAY = 500;

    private static final File FILE = new File("/data/user_de/0/com.android.shell/tribrid.json");
    private static final AtomicFile ATOMIC_FILE = new AtomicFile(FILE);
    // Last config that was read back successfully; used when the main file is damaged
    private static final AtomicFile BACKUP_FILE = new AtomicFile(new File(FILE.getPath() + ".good"));

    // Where Shizuku 13.5 and older kept its config
    private static final AtomicFile OLD_SHIZUKU_FILE = new AtomicFile(new File("/data/local/tmp/shizuku/shizuku.json"));
    // Packages whose approval was lost, one per line. The manager offers them and then deletes this file.
    private static final File LOST_FILE = new File("/data/user_de/0/com.android.shell/tribrid-approved-before.txt");

    private static Set<String> allowedPackages(@Nullable ShizukuConfig config) {
        Set<String> result = new LinkedHashSet<>();
        if (config == null || config.packages == null) return result;
        for (ShizukuConfig.PackageEntry entry : config.packages) {
            if (entry.packages != null && (entry.flags & ConfigManager.FLAG_ALLOWED) != 0) {
                result.addAll(entry.packages);
            }
        }
        return result;
    }

    /** Reinstalling the manager resets every client's permission, so note who had it. */
    private static void rememberLost(Set<String> lost) {
        if (lost.isEmpty()) return;
        try {
            if (LOST_FILE.exists()) {
                for (String line : new String(new AtomicFile(LOST_FILE).readFully()).split("\n")) {
                    if (!line.isEmpty()) lost.add(line);
                }
            }
            try (FileOutputStream out = new FileOutputStream(LOST_FILE)) {
                out.write(String.join("\n", lost).getBytes());
            }
        } catch (IOException e) {
            LOGGER.w(e, "can't save earlier approvals");
        }
    }

    public static ShizukuConfig load() {
        ShizukuConfig config = read(ATOMIC_FILE);
        if (config != null) {
            writeTo(BACKUP_FILE, config);
            return config;
        }
        config = read(BACKUP_FILE);
        if (config != null) {
            LOGGER.w("config file is missing or damaged, restored the last good copy");
            return config;
        }
        LOGGER.i("no usable config file, starting empty");
        return new ShizukuConfig();
    }

    @Nullable
    private static ShizukuConfig read(AtomicFile file) {
        FileInputStream stream;
        try {
            stream = file.openRead();
        } catch (FileNotFoundException e) {
            return null;
        }

        ShizukuConfig config = null;
        try {
            config = GSON_IN.fromJson(new InputStreamReader(stream), ShizukuConfig.class);
        } catch (Throwable tr) {
            LOGGER.w(tr, "load config");
        } finally {
            try {
                stream.close();
            } catch (IOException e) {
                LOGGER.w("failed to close: " + e);
            }
        }
        return config;
    }

    public static void write(ShizukuConfig config) {
        writeTo(ATOMIC_FILE, config);
    }

    private static void writeTo(AtomicFile file, ShizukuConfig config) {
        synchronized (ATOMIC_FILE) {
            FileOutputStream stream;
            try {
                stream = file.startWrite();
            } catch (IOException e) {
                LOGGER.w("failed to write state: " + e);
                return;
            }

            try {
                String json = GSON_OUT.toJson(config);
                stream.write(json.getBytes());

                file.finishWrite(stream);
                LOGGER.v("config saved");
            } catch (Throwable tr) {
                LOGGER.w(tr, "can't save %s, restoring backup.", file.getBaseFile());
                file.failWrite(stream);
            }
        }
    }

    private final Runnable mWriteRunner = new Runnable() {

        @Override
        public void run() {
            synchronized (ShizukuConfigManager.this) {
                write(config);
            }
        }
    };

    private final ShizukuConfig config;

    public ShizukuConfigManager() {
        boolean firstRun = !FILE.exists() && !BACKUP_FILE.getBaseFile().exists();
        this.config = load();

        Set<String> before = allowedPackages(config);
        if (firstRun) before.addAll(allowedPackages(read(OLD_SHIZUKU_FILE)));

        boolean changed = firstRun;

        if (config.packages == null) {
            config.packages = new ArrayList<>();
            changed = true;
        }

        for (ShizukuConfig.PackageEntry entry : new ArrayList<>(config.packages)) {
            if (entry.packages == null) {
                entry.packages = new ArrayList<>();
            }

            List<String> packages = PackageManagerApis.getPackagesForUidNoThrow(entry.uid);
            if (packages.isEmpty()) {
                LOGGER.i("remove config for uid %d since it has gone", entry.uid);
                config.packages.remove(entry);
                changed = true;
                continue;
            }

            boolean packagesChanged = true;

            for (String packageName : entry.packages) {
                if (packages.contains(packageName)) {
                    packagesChanged = false;
                    break;
                }
            }

            final int rawSize = entry.packages.size();
            Set<String> s = new LinkedHashSet<>(entry.packages);
            entry.packages.clear();
            entry.packages.addAll(s);
            final int shrunkSize = entry.packages.size();
            if (shrunkSize < rawSize) {
                LOGGER.w("entry.packages has duplicate! Shrunk. (%d -> %d)", rawSize, shrunkSize);
            }

            if (packagesChanged) {
                LOGGER.i("remove config for uid %d since the packages for it changed", entry.uid);
                config.packages.remove(entry);
                changed = true;
            }
        }

        for (int userId : UserManagerApis.getUserIdsNoThrow()) {
            for (PackageInfo pi : InstalledPackagesCompat.getInstalledPackagesNoThrow(PackageManager.GET_PERMISSIONS, userId)) {
                if (pi == null
                        || pi.applicationInfo == null
                        || pi.requestedPermissions == null
                        || !ArraysKt.contains(pi.requestedPermissions, PERMISSION)) {
                    continue;
                }

                int uid = pi.applicationInfo.uid;
                boolean allowed;
                try {
                    allowed = Android17Compat.checkPermission(PERMISSION, uid) == PackageManager.PERMISSION_GRANTED;
                } catch (Throwable e) {
                    LOGGER.w("checkPermission");
                    continue;
                }

                List<String> packages = new ArrayList<>();
                packages.add(pi.packageName);

                updateLocked(uid, packages, ConfigManager.MASK_PERMISSION, allowed ? ConfigManager.FLAG_ALLOWED : 0);
                changed = true;
            }
        }

        before.removeAll(allowedPackages(config));
        rememberLost(before);

        if (changed) {
            scheduleWriteLocked();
        }
    }

    private void scheduleWriteLocked() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            if (HandlerKt.getWorkerHandler().hasCallbacks(mWriteRunner)) {
                return;
            }
        } else {
            HandlerKt.getWorkerHandler().removeCallbacks(mWriteRunner);
        }
        HandlerKt.getWorkerHandler().postDelayed(mWriteRunner, WRITE_DELAY);
    }

    private ShizukuConfig.PackageEntry findLocked(int uid) {
        for (ShizukuConfig.PackageEntry entry : config.packages) {
            if (uid == entry.uid) {
                return entry;
            }
        }
        return null;
    }

    @Nullable
    public ShizukuConfig.PackageEntry find(int uid) {
        synchronized (this) {
            return findLocked(uid);
        }
    }

    private void updateLocked(int uid, List<String> packages, int mask, int values) {
        ShizukuConfig.PackageEntry entry = findLocked(uid);
        if (entry == null) {
            entry = new ShizukuConfig.PackageEntry(uid, mask & values);
            config.packages.add(entry);
        } else {
            int newValue = (entry.flags & ~mask) | (mask & values);
            if (newValue == entry.flags) {
                return;
            }
            entry.flags = newValue;
        }
        if (packages != null) {
            for (String packageName : packages) {
                if (entry.packages.contains(packageName)) {
                    continue;
                }
                entry.packages.add(packageName);
            }
        }
        scheduleWriteLocked();
    }

    public void update(int uid, List<String> packages, int mask, int values) {
        synchronized (this) {
            updateLocked(uid, packages, mask, values);
        }
    }

    private void removeLocked(int uid) {
        ShizukuConfig.PackageEntry entry = findLocked(uid);
        if (entry == null) {
            return;
        }
        config.packages.remove(entry);
        scheduleWriteLocked();
    }

    public void remove(int uid) {
        synchronized (this) {
            removeLocked(uid);
        }
    }
}
