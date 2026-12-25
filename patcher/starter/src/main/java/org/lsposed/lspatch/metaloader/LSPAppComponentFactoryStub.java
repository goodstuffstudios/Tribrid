package org.lsposed.lspatch.metaloader;

import android.app.AppComponentFactory;
import android.os.Process;
import android.util.Log;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.lang.reflect.Field;
import java.net.URL;
import java.util.Enumeration;

/**
 * The first code a patched app runs. Replaces LSPatch's own starter, whose name and {@link #dex} field the
 * native loader looks up, to make apps with sandboxed processes work (every Chromium browser, for one).
 *
 * Those processes can't read the app's private folder, where LSPatch keeps the original app, so the app's
 * code has to stay in the patched file too. But then the framework would be loaded on top of that code and
 * use the app's shrunken copies of shared libraries such as Kotlin. So the framework gets a class loader
 * that finds the patch's files and nothing of the app.
 */
public class LSPAppComponentFactoryStub extends AppComponentFactory {
    private static final String TAG = "TribridStarter";

    /** Read by the native loader. */
    public static byte[] dex;

    static {
        // Sandboxed processes, and the process they are copied from, run the app as it is
        if (Process.myUid() % 100_000 < 90_000) {
            try {
                Object thread = Class.forName("android.app.ActivityThread").getMethod("currentActivityThread").invoke(null);
                if (thread != null) start(thread);
            } catch (Throwable e) {
                throw new ExceptionInInitializerError(e);
            }
        }
    }

    private static void start(Object thread) throws Exception {
        ClassLoader own = LSPAppComponentFactoryStub.class.getClassLoader();
        try (InputStream in = own.getResourceAsStream("assets/lspatch/loader.dex")) {
            dex = read(in);
        }
        // The loader takes the class loader for the framework from here, and puts the app's own back later
        Object bound = field(thread.getClass(), "mBoundApplication").get(thread);
        Object apk = field(bound.getClass(), "info").get(bound);
        field(apk.getClass(), "mClassLoader").set(apk, new CleanLoader(own));

        String library = own.getResource("assets/lspatch/so/" + abi() + "/liblspatch.so").getPath();
        Log.i(TAG, "Starting");
        System.load(library.substring(library.indexOf("file:") + 5));
    }

    private static String abi() throws Exception {
        Class<?> runtime = Class.forName("dalvik.system.VMRuntime");
        Object now = runtime.getMethod("getRuntime").invoke(null);
        switch ((String) runtime.getMethod("vmInstructionSet").invoke(now)) {
            case "arm": return "armeabi-v7a";
            case "arm64": return "arm64-v8a";
            case "x86": return "x86";
            default: return "x86_64";
        }
    }

    private static Field field(Class<?> type, String name) throws NoSuchFieldException {
        Field f = type.getDeclaredField(name);
        f.setAccessible(true);
        return f;
    }

    private static byte[] read(InputStream in) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream(1 << 20);
        byte[] part = new byte[1 << 16];
        for (int n; (n = in.read(part)) != -1; ) out.write(part, 0, n);
        return out.toByteArray();
    }

    /** Android's own classes plus the files of the patched app, but none of its classes. */
    private static final class CleanLoader extends ClassLoader {
        private final ClassLoader files;

        CleanLoader(ClassLoader files) {
            super(ClassLoader.getSystemClassLoader().getParent());
            this.files = files;
        }

        @Override
        protected Class<?> findClass(String name) throws ClassNotFoundException {
            if (name.equals(LSPAppComponentFactoryStub.class.getName())) return LSPAppComponentFactoryStub.class;
            throw new ClassNotFoundException(name);
        }

        @Override
        public URL getResource(String name) { return files.getResource(name); }

        @Override
        public Enumeration<URL> getResources(String name) throws IOException { return files.getResources(name); }

        @Override
        public InputStream getResourceAsStream(String name) { return files.getResourceAsStream(name); }
    }
}
