package com.pmc2android.xgowther2102;

import android.content.Context;
import android.content.SharedPreferences;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.RandomAccessFile;
import java.nio.channels.FileChannel;
import java.nio.channels.FileLock;
import java.util.Map;
import java.util.Properties;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Persistencia atómica cross-process (Launcher <-> :game) basada en archivos
 * .properties con lock exclusivo (en proceso y entre procesos) + fsync + rename.
 * Reemplaza SharedPreferences(MODE_PRIVATE), que no sincroniza entre procesos.
 */
public final class ProcessPrefs {

    public interface Updater {
        void apply(Properties props);
    }

    private static final ConcurrentHashMap<String, Object> LOCKS = new ConcurrentHashMap<>();

    private ProcessPrefs() {}

    private static Object lockFor(String name) {
        Object existing = LOCKS.get(name);
        if (existing != null) return existing;
        Object created = new Object();
        Object prev = LOCKS.putIfAbsent(name, created);
        return prev != null ? prev : created;
    }

    private static File dataFile(Context c, String name) {
        return new File(c.getFilesDir(), "prefs_" + name + ".properties");
    }

    private static File lockFile(Context c, String name) {
        return new File(c.getFilesDir(), "prefs_" + name + ".lock");
    }

    private static Properties readFileLocked(File file) {
        Properties props = new Properties();
        if (!file.isFile()) return props;
        try (FileInputStream fis = new FileInputStream(file)) {
            props.load(fis);
        } catch (IOException ignored) {}
        return props;
    }

    private static void writeFileAtomicLocked(File target, Properties props) {
        File parent = target.getParentFile();
        if (parent != null && !parent.exists()) {
            parent.mkdirs();
        }
        File tmp = new File(parent, target.getName() + ".tmp");
        try (FileOutputStream fos = new FileOutputStream(tmp)) {
            props.store(fos, null);
            fos.flush();
            fos.getFD().sync();
        } catch (IOException e) {
            tmp.delete();
            return;
        }
        if (!tmp.renameTo(target)) {
            // Fallback por si el FS requiere reemplazo explícito
            try (FileOutputStream fos = new FileOutputStream(target)) {
                props.store(fos, null);
                fos.flush();
                fos.getFD().sync();
            } catch (IOException ignored) {
            } finally {
                tmp.delete();
            }
        }
    }

    private static Properties loadOrMigrateLocked(Context c, String name, File file) {
        if (file.isFile()) {
            return readFileLocked(file);
        }
        Properties props = new Properties();
        SharedPreferences legacy = c.getSharedPreferences(name, Context.MODE_PRIVATE);
        Map<String, ?> all = legacy.getAll();
        if (all != null) {
            for (Map.Entry<String, ?> e : all.entrySet()) {
                Object v = e.getValue();
                if (v instanceof Boolean || v instanceof Integer || v instanceof Long
                        || v instanceof Float || v instanceof String) {
                    props.setProperty(e.getKey(), String.valueOf(v));
                }
            }
        }
        writeFileAtomicLocked(file, props);
        return props;
    }

    public static Properties load(Context c, String name) {
        Context app = c.getApplicationContext() != null ? c.getApplicationContext() : c;
        File file = dataFile(app, name);
        File lck = lockFile(app, name);
        synchronized (lockFor(name)) {
            File parent = lck.getParentFile();
            if (parent != null && !parent.exists()) parent.mkdirs();
            try (RandomAccessFile raf = new RandomAccessFile(lck, "rw");
                 FileChannel ch = raf.getChannel();
                 FileLock fl = ch.lock()) {
                return loadOrMigrateLocked(app, name, file);
            } catch (IOException ignored) {
                return readFileLocked(file);
            }
        }
    }

    public static void update(Context c, String name, Updater updater) {
        Context app = c.getApplicationContext() != null ? c.getApplicationContext() : c;
        File file = dataFile(app, name);
        File lck = lockFile(app, name);
        synchronized (lockFor(name)) {
            File parent = lck.getParentFile();
            if (parent != null && !parent.exists()) parent.mkdirs();
            try (RandomAccessFile raf = new RandomAccessFile(lck, "rw");
                 FileChannel ch = raf.getChannel();
                 FileLock fl = ch.lock()) {
                Properties props = loadOrMigrateLocked(app, name, file);
                updater.apply(props);
                writeFileAtomicLocked(file, props);
            } catch (IOException ignored) {}
        }
    }

    public static void clear(Context c, String name) {
        update(c, name, Properties::clear);
    }

    public static boolean contains(Properties p, String key) {
        return p != null && p.containsKey(key);
    }

    public static int getInt(Properties p, String key, int def) {
        if (p == null) return def;
        String v = p.getProperty(key);
        if (v == null) return def;
        try {
            return Integer.parseInt(v.trim());
        } catch (NumberFormatException ignored) {
            return def;
        }
    }

    public static int getInt(Context c, String name, String key, int def) {
        return getInt(load(c, name), key, def);
    }

    public static boolean getBoolean(Properties p, String key, boolean def) {
        if (p == null) return def;
        String v = p.getProperty(key);
        if (v == null) return def;
        String t = v.trim();
        if ("true".equalsIgnoreCase(t) || "1".equals(t)) return true;
        if ("false".equalsIgnoreCase(t) || "0".equals(t)) return false;
        return def;
    }

    public static String getString(Properties p, String key, String def) {
        if (p == null) return def;
        return p.getProperty(key, def);
    }

    public static void putInt(Properties p, String key, int val) {
        p.setProperty(key, Integer.toString(val));
    }

    public static void putBoolean(Properties p, String key, boolean val) {
        p.setProperty(key, Boolean.toString(val));
    }

    public static void putString(Properties p, String key, String val) {
        if (val == null) {
            p.remove(key);
        } else {
            p.setProperty(key, val);
        }
    }
}
