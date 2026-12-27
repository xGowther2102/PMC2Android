package com.pmc2android.xgowther2102;

import android.app.Activity;
import android.app.ActivityManager;
import android.app.ApplicationExitInfo;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageInfo;
import android.net.Uri;
import android.os.Build;
import android.os.Process;
import android.os.StatFs;

import java.io.BufferedReader;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.PrintWriter;
import java.io.RandomAccessFile;
import java.io.StringWriter;
import java.nio.charset.StandardCharsets;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Date;
import java.util.List;
import java.util.Locale;
import java.util.Properties;
import java.util.concurrent.TimeUnit;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

/**
 * Captura de crashes Java/nativos, seguimiento de sesion :game, lectura de logs
 * de diagnostico y exportacion/comparticion de bundle .zip via ApkFileProvider.
 */
public final class CrashReporter {

    private static final String PREFS = "mc2_crash";
    private static final String KEY_LAST_ACK_TS = "last_ack_exit_ts";

    private static final String FILE_JAVA_CRASH = "java_crash.log";
    private static final String FILE_NATIVE_CRASH = "mc2_crash.log";
    private static final String FILE_NATIVE_CRASH_PREV = "mc2_crash.prev.log";
    private static final String FILE_SESSION_LOG = "mc2_session.log";
    private static final String FILE_SESSION_LOG_PREV = "mc2_session.prev.log";
    private static final String FILE_SESSION_MARKER = "game_session.marker";
    private static final String FILE_CLEAN_EXITS = "clean_exits.log";

    private static volatile boolean sInstalled = false;

    public static final class PendingCrash {
        public String title;
        public String summary;
        public String fullReport;
        public long timestampMs;

        public PendingCrash(String title, String summary, String fullReport, long timestampMs) {
            this.title = title;
            this.summary = summary;
            this.fullReport = fullReport;
            this.timestampMs = timestampMs;
        }
    }

    private CrashReporter() {
    }

    public static File logsDir(Context ctx) {
        File dir = new File(ctx.getFilesDir(), "mc2/logs");
        if (!dir.exists()) dir.mkdirs();
        return dir;
    }

    public static void installUncaughtHandler(Context ctx) {
        if (sInstalled || ctx == null) return;
        sInstalled = true;
        final Context app = ctx.getApplicationContext() != null ? ctx.getApplicationContext() : ctx;
        final Thread.UncaughtExceptionHandler prev = Thread.getDefaultUncaughtExceptionHandler();
        Thread.setDefaultUncaughtExceptionHandler((thread, ex) -> {
            try {
                String report = buildJavaCrashReport(app, thread, ex);
                writeUtf8(new File(logsDir(app), FILE_JAVA_CRASH), report);
                PortDebug.error("CRASH", "UncaughtException in " + thread.getName() + ": " + ex.getMessage());
            } catch (Throwable ignored) {
            }
            if (prev != null) {
                prev.uncaughtException(thread, ex);
            } else {
                Process.killProcess(Process.myPid());
                System.exit(10);
            }
        });
    }

    public static void markGameSessionStart(Context ctx) {
        if (ctx == null) return;
        File dir = logsDir(ctx);
        writeUtf8(new File(dir, FILE_SESSION_MARKER), System.currentTimeMillis() + ":" + Process.myPid());
        PortDebug.life("Sesion :game iniciada (pid=" + Process.myPid() + ")");
    }

    public static void markGameSessionCleanExit(Context ctx) {
        if (ctx == null) return;
        File dir = logsDir(ctx);
        File marker = new File(dir, FILE_SESSION_MARKER);
        if (marker.exists()) marker.delete();

        File cleanFile = new File(dir, FILE_CLEAN_EXITS);
        List<String> lines = new ArrayList<>();
        if (cleanFile.isFile()) {
            String prev = readUtf8Head(cleanFile, 4096);
            for (String line : prev.split("\\r?\\n")) {
                String t = line.trim();
                if (!t.isEmpty()) lines.add(t);
            }
        }
        lines.add(System.currentTimeMillis() + ":" + Process.myPid());
        while (lines.size() > 16) lines.remove(0);
        StringBuilder sb = new StringBuilder();
        for (String l : lines) sb.append(l).append('\n');
        writeUtf8(cleanFile, sb.toString());
        PortDebug.life("Sesion :game cerrada limpiamente (pid=" + Process.myPid() + ")");
    }

    public static PendingCrash checkPendingCrash(Context ctx) {
        if (ctx == null) return null;
        File dir = logsDir(ctx);
        long ackTs = parseLongSafe(ProcessPrefs.getString(ProcessPrefs.load(ctx, PREFS), KEY_LAST_ACK_TS, "0"), 0L);

        // 1. Java uncaught crash file
        File javaCrash = new File(dir, FILE_JAVA_CRASH);
        if (javaCrash.isFile() && javaCrash.length() > 0L) {
            long ts = javaCrash.lastModified();
            if (ts > ackTs) {
                String report = readUtf8Head(javaCrash, 64 * 1024);
                if (!report.trim().isEmpty()) {
                    String summary = firstNonEmptyLine(report, "Excepcion Java no controlada");
                    return new PendingCrash(
                            AppLang.t("Crash Java detectado", "Java crash detected"),
                            summary,
                            report,
                            ts);
                }
            }
        }

        // 2. Native crash log
        File nativeCrash = new File(dir, FILE_NATIVE_CRASH);
        if (nativeCrash.isFile() && nativeCrash.length() > 0L) {
            long ts = nativeCrash.lastModified();
            if (ts > ackTs) {
                String report = readUtf8Head(nativeCrash, 64 * 1024);
                if (!report.trim().isEmpty()) {
                    String summary = firstNonEmptyLine(report, "Crash nativo (libmc2rt.so)");
                    return new PendingCrash(
                            AppLang.t("Crash nativo detectado", "Native crash detected"),
                            summary,
                            report,
                            ts);
                }
            }
        }

        List<long[]> cleanExits = loadCleanExits(dir);

        // 3. API 30+ ApplicationExitInfo for :game process
        if (Build.VERSION.SDK_INT >= 30) {
            try {
                ActivityManager am = (ActivityManager) ctx.getSystemService(Context.ACTIVITY_SERVICE);
                if (am != null) {
                    List<ApplicationExitInfo> exits =
                            am.getHistoricalProcessExitReasons(ctx.getPackageName(), 0, 12);
                    if (exits != null) {
                        for (ApplicationExitInfo info : exits) {
                            long ts = info.getTimestamp();
                            if (ts <= ackTs) break;
                            String proc = info.getProcessName() != null ? info.getProcessName() : "";
                            if (!proc.endsWith(":game")) continue;

                            int reason = info.getReason();
                            boolean cleanMatch = isRecordedCleanExit(info.getPid(), ts, cleanExits);
                            if (cleanMatch) continue;

                            boolean isCrash = reason == ApplicationExitInfo.REASON_CRASH_NATIVE
                                    || reason == ApplicationExitInfo.REASON_ANR
                                    || reason == ApplicationExitInfo.REASON_LOW_MEMORY
                                    || reason == ApplicationExitInfo.REASON_CRASH;
                            if (!isCrash) continue;

                            String reasonName = exitReasonName(reason);
                            String desc = info.getDescription() != null ? info.getDescription() : "";
                            StringBuilder sb = new StringBuilder();
                            sb.append("Process: ").append(proc).append('\n');
                            sb.append("Reason: ").append(reasonName)
                              .append(" (code=").append(reason).append(", status=").append(info.getStatus()).append(")\n");
                            sb.append("PID: ").append(info.getPid()).append('\n');
                            sb.append("Timestamp: ").append(formatTs(ts)).append('\n');
                            sb.append("RSS: ").append(info.getRss()).append(" KB · PSS: ").append(info.getPss()).append(" KB\n");
                            if (!desc.isEmpty()) sb.append("Description: ").append(desc).append('\n');
                            if (nativeCrash.isFile() && nativeCrash.length() > 0L) {
                                sb.append("\n--- mc2_crash.log ---\n").append(readUtf8Head(nativeCrash, 32 * 1024));
                            }
                            return new PendingCrash(
                                    AppLang.t("Cierre inesperado de :game (" + reasonName + ")",
                                            "Unexpected :game exit (" + reasonName + ")"),
                                    desc.isEmpty() ? reasonName : (reasonName + " · " + desc),
                                    sb.toString(),
                                    ts);
                        }
                    }
                }
            } catch (Throwable ignored) {
            }
        }

        // 4. Unclosed game_session.marker while :game is no longer running
        File marker = new File(dir, FILE_SESSION_MARKER);
        if (marker.isFile() && !isGameProcessRunning(ctx)) {
            long sessionTs = parseSessionTs(readUtf8Head(marker, 256));
            long markerTs = sessionTs > 0L ? sessionTs : marker.lastModified();
            boolean hasCleanAfter = false;
            for (long[] pair : cleanExits) {
                if (pair[0] >= markerTs) {
                    hasCleanAfter = true;
                    break;
                }
            }
            if (!hasCleanAfter && markerTs > ackTs && System.currentTimeMillis() - markerTs > 2000L) {
                StringBuilder sb = new StringBuilder();
                sb.append("Unclosed :game session marker detected.\n");
                sb.append("Started: ").append(formatTs(markerTs)).append('\n');
                File sessionLog = new File(dir, FILE_SESSION_LOG);
                if (sessionLog.isFile() && sessionLog.length() > 0L) {
                    sb.append("\n--- Ultimas lineas mc2_session.log ---\n");
                    sb.append(readTailUtf8(sessionLog, 12 * 1024));
                }
                return new PendingCrash(
                        AppLang.t("Cierre abrupto en la ultima sesion", "Abrupt exit in last session"),
                        AppLang.t("La sesion :game no cerro normalmente", ":game session did not close cleanly"),
                        sb.toString(),
                        markerTs);
            }
        }
        return null;
    }

    public static void dismissPendingCrash(Context ctx) {
        if (ctx == null) return;
        File dir = logsDir(ctx);
        long now = System.currentTimeMillis();
        File javaCrash = new File(dir, FILE_JAVA_CRASH);
        File nativeCrash = new File(dir, FILE_NATIVE_CRASH);
        File marker = new File(dir, FILE_SESSION_MARKER);
        long maxTs = now;
        if (javaCrash.isFile()) {
            maxTs = Math.max(maxTs, javaCrash.lastModified());
            javaCrash.delete();
        }
        if (nativeCrash.isFile()) {
            maxTs = Math.max(maxTs, nativeCrash.lastModified());
            File prev = new File(dir, FILE_NATIVE_CRASH_PREV);
            if (prev.exists()) prev.delete();
            nativeCrash.renameTo(prev);
        }
        if (marker.exists()) marker.delete();
        final long ack = maxTs;
        ProcessPrefs.update(ctx, PREFS, p -> ProcessPrefs.putString(p, KEY_LAST_ACK_TS, Long.toString(ack)));
    }

    public static String lastCrashShortStatus(Context ctx) {
        if (ctx == null) return AppLang.t("Sin datos", "No data");
        File dir = logsDir(ctx);
        File javaCrash = new File(dir, FILE_JAVA_CRASH);
        File nativeCrash = new File(dir, FILE_NATIVE_CRASH);
        File nativePrev = new File(dir, FILE_NATIVE_CRASH_PREV);
        File newest = null;
        String label = null;
        if (javaCrash.isFile() && javaCrash.length() > 0L) {
            newest = javaCrash;
            label = "Java";
        }
        if (nativeCrash.isFile() && nativeCrash.length() > 0L
                && (newest == null || nativeCrash.lastModified() >= newest.lastModified())) {
            newest = nativeCrash;
            label = "Nativo";
        }
        if (newest == null && nativePrev.isFile() && nativePrev.length() > 0L) {
            newest = nativePrev;
            label = "Prev";
        }
        if (newest == null) return AppLang.t("Ninguno", "None");
        return label + " · " + formatTs(newest.lastModified()) + " (" + GameDataManager.human(newest.length()) + ")";
    }

    public static String readDiagnosticTail(Context ctx, int maxChars) {
        int cap = maxChars > 1024 ? maxChars : 24000;
        StringBuilder sb = new StringBuilder();
        File dir = logsDir(ctx);

        // 1. Logcat (includes PortDiag + -b crash) with bounded 1500 ms timeout
        sb.append("=== LOGCAT (PortDebug / PortDiag / MC2PC / MC2RT / crash) ===\n");
        appendCmdTail(sb, new String[]{
                "logcat", "-d", "-t", "240", "-s", "PortDebug", "PortDiag", "MC2PC", "MC2RT"
        }, 1200L, cap / 2);
        appendCmdTail(sb, new String[]{
                "logcat", "-d", "-b", "crash", "-t", "80"
        }, 600L, cap / 6);

        // 2. Session log tail
        File session = new File(dir, FILE_SESSION_LOG);
        if (session.isFile() && session.length() > 0L) {
            sb.append("\n=== mc2_session.log (").append(GameDataManager.human(session.length())).append(") ===\n");
            sb.append(readTailUtf8(session, Math.min(16 * 1024, cap / 3))).append('\n');
        }

        // 3. Crash logs
        File nativeCrash = new File(dir, FILE_NATIVE_CRASH);
        if (nativeCrash.isFile() && nativeCrash.length() > 0L) {
            sb.append("\n=== mc2_crash.log (").append(GameDataManager.human(nativeCrash.length())).append(") ===\n");
            sb.append(readTailUtf8(nativeCrash, 8 * 1024)).append('\n');
        }
        File javaCrash = new File(dir, FILE_JAVA_CRASH);
        if (javaCrash.isFile() && javaCrash.length() > 0L) {
            sb.append("\n=== java_crash.log (").append(GameDataManager.human(javaCrash.length())).append(") ===\n");
            sb.append(readTailUtf8(javaCrash, 8 * 1024)).append('\n');
        }

        // 4. mc2_diag.txt contents (not just size!)
        File diagExt = new File(ctx.getExternalFilesDir(null), "mc2_diag.txt");
        File diagPriv = new File(GameDataManager.privateDir(ctx), "mc2_diag.txt");
        File diag = diagExt.isFile() ? diagExt : (diagPriv.isFile() ? diagPriv : null);
        if (diag != null) {
            sb.append("\n=== mc2_diag.txt (").append(GameDataManager.human(diag.length())).append(") ===\n");
            sb.append(readTailUtf8(diag, 12 * 1024)).append('\n');
        }

        if (sb.length() > cap) {
            return "...(truncado)...\n" + sb.substring(sb.length() - cap);
        }
        return sb.toString();
    }

    public static File exportLogBundleZip(Context ctx, String extraDeviceSummary) {
        if (ctx == null) return null;
        File exportsDir = ApkFileProvider.getExportsDir(ctx);
        String stamp = new SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(new Date());
        File zipFile = new File(exportsDir, "mc2_logs_" + stamp + ".zip");
        File logsDir = logsDir(ctx);

        try (FileOutputStream fos = new FileOutputStream(zipFile);
             ZipOutputStream zos = new ZipOutputStream(fos)) {

            // Device / runtime summary
            StringBuilder info = new StringBuilder();
            info.append("PMC2Android Diagnostic Bundle\n");
            info.append("Generated: ").append(formatTs(System.currentTimeMillis())).append('\n');
            info.append("Package: ").append(ctx.getPackageName()).append('\n');
            try {
                PackageInfo pi = ctx.getPackageManager().getPackageInfo(ctx.getPackageName(), 0);
                info.append("Version: ").append(pi.versionName).append(" (").append(pi.getLongVersionCode()).append(")\n");
            } catch (Throwable ignored) {
            }
            info.append("BuildTag: ").append(BuildConfig.VERSION_TAG).append('\n');
            info.append("Device: ").append(Build.MANUFACTURER).append(' ').append(Build.MODEL)
                .append(" (Android ").append(Build.VERSION.RELEASE).append(" / API ").append(Build.VERSION.SDK_INT).append(")\n");
            info.append("ABIs: ").append(Arrays.toString(Build.SUPPORTED_ABIS)).append('\n');
            try {
                StatFs sf = new StatFs(ctx.getFilesDir().getAbsolutePath());
                info.append("InternalFree: ").append(GameDataManager.human(sf.getAvailableBytes())).append('\n');
            } catch (Throwable ignored) {
            }
            info.append("SAF Folder: ").append(GameDataManager.selectedFolderLabel(ctx))
                .append(" (write=").append(GameDataManager.hasTreeWritePermission(ctx)).append(")\n");
            info.append("Active Mods: ").append(ModManager.summary(ctx)).append('\n');
            info.append("Last Crash: ").append(lastCrashShortStatus(ctx)).append('\n');
            if (extraDeviceSummary != null && !extraDeviceSummary.trim().isEmpty()) {
                info.append("\n--- Extra Device / Runtime Summary ---\n").append(extraDeviceSummary).append('\n');
            }
            putStringEntry(zos, "device_report.txt", info.toString());

            // Session and crash logs
            addFileEntry(zos, new File(logsDir, FILE_SESSION_LOG), "logs/" + FILE_SESSION_LOG);
            addFileEntry(zos, new File(logsDir, FILE_SESSION_LOG_PREV), "logs/" + FILE_SESSION_LOG_PREV);
            addFileEntry(zos, new File(logsDir, FILE_NATIVE_CRASH), "logs/" + FILE_NATIVE_CRASH);
            addFileEntry(zos, new File(logsDir, FILE_NATIVE_CRASH_PREV), "logs/" + FILE_NATIVE_CRASH_PREV);
            addFileEntry(zos, new File(logsDir, FILE_JAVA_CRASH), "logs/" + FILE_JAVA_CRASH);

            // mc2_diag.txt if present
            File diagExt = new File(ctx.getExternalFilesDir(null), "mc2_diag.txt");
            if (diagExt.isFile()) addFileEntry(zos, diagExt, "logs/mc2_diag.txt");
            File diagPriv = new File(GameDataManager.privateDir(ctx), "mc2_diag.txt");
            if (diagPriv.isFile() && !diagPriv.equals(diagExt)) addFileEntry(zos, diagPriv, "logs/mc2_diag_private.txt");

            // ProcessPrefs files (prefs_mc2_*.properties)
            File[] prefFiles = ctx.getFilesDir().listFiles();
            if (prefFiles != null) {
                for (File pf : prefFiles) {
                    if (pf.isFile() && pf.getName().startsWith("prefs_mc2_") && pf.getName().endsWith(".properties")) {
                        addFileEntry(zos, pf, "prefs/" + pf.getName());
                    }
                }
            }

            // Recent logcat tail
            putStringEntry(zos, "logs/logcat_tail.txt", readDiagnosticTail(ctx, 48 * 1024));
            zos.finish();
            return zipFile;
        } catch (Throwable t) {
            PortDebug.error("CRASH", "exportLogBundleZip fallo: " + t.getMessage());
            if (zipFile.exists()) zipFile.delete();
            return null;
        }
    }

    public static boolean shareLogBundle(Activity act, File zipFile) {
        if (act == null || zipFile == null || !zipFile.isFile()) return false;
        try {
            File exportsDir = ApkFileProvider.getExportsDir(act);
            File target = zipFile;
            String expBase = exportsDir.getCanonicalPath() + File.separator;
            if (!zipFile.getCanonicalPath().startsWith(expBase)) {
                target = new File(exportsDir, zipFile.getName());
                copyFile(zipFile, target);
            }
            // ApkFileProvider expects /exports/<name>.zip for getExportsDir()
            Uri uri = Uri.parse("content://" + act.getPackageName()
                    + ".apkprovider/exports/" + Uri.encode(target.getName()));
            Intent send = new Intent(Intent.ACTION_SEND);
            send.setType("application/zip");
            send.putExtra(Intent.EXTRA_STREAM, uri);
            send.putExtra(Intent.EXTRA_SUBJECT, "PMC2Android Logs - " + target.getName());
            send.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
            Intent chooser = Intent.createChooser(send,
                    AppLang.t("Compartir logs (.zip)", "Share logs (.zip)"));
            chooser.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
            act.startActivity(chooser);
            return true;
        } catch (Throwable t) {
            PortDebug.error("CRASH", "shareLogBundle fallo: " + t.getMessage());
            return false;
        }
    }

    // ------------------------------------------------------------- Helpers

    private static String buildJavaCrashReport(Context ctx, Thread t, Throwable ex) {
        StringWriter sw = new StringWriter();
        ex.printStackTrace(new PrintWriter(sw));
        StringBuilder sb = new StringBuilder();
        sb.append("PMC2Android Java Crash Report\n");
        sb.append("Timestamp: ").append(formatTs(System.currentTimeMillis())).append('\n');
        sb.append("Version: ").append(BuildConfig.VERSION_TAG).append('\n');
        sb.append("Process: ").append(Process.myPid()).append(" · Thread: ").append(t != null ? t.getName() : "?")
          .append('\n');
        sb.append("Device: ").append(Build.MANUFACTURER).append(' ').append(Build.MODEL)
          .append(" (API ").append(Build.VERSION.SDK_INT).append(")\n\n");
        sb.append(sw).append('\n');
        File session = new File(logsDir(ctx), FILE_SESSION_LOG);
        if (session.isFile() && session.length() > 0L) {
            sb.append("\n--- mc2_session.log tail ---\n").append(readTailUtf8(session, 8 * 1024));
        }
        return sb.toString();
    }

    private static void appendCmdTail(StringBuilder out, String[] cmd, long timeoutMs, int maxBytes) {
        java.lang.Process p = null;
        try {
            p = new ProcessBuilder(cmd).redirectErrorStream(true).start();
            final InputStream is = p.getInputStream();
            final ByteArrayOutputStream baos = new ByteArrayOutputStream();
            Thread reader = new Thread(() -> {
                byte[] buf = new byte[4096];
                try {
                    int r;
                    while ((r = is.read(buf)) > 0) {
                        baos.write(buf, 0, r);
                        if (baos.size() > 256 * 1024) break;
                    }
                } catch (Throwable ignored) {
                }
            }, "mc2-logcat-tail");
            reader.setDaemon(true);
            reader.start();
            p.waitFor(timeoutMs, TimeUnit.MILLISECONDS);
            reader.join(250L);
            byte[] data = baos.toByteArray();
            if (data.length == 0) {
                out.append("(sin salidas)\n");
                return;
            }
            int off = Math.max(0, data.length - maxBytes);
            out.append(new String(data, off, data.length - off, StandardCharsets.UTF_8)).append('\n');
        } catch (Throwable t) {
            out.append("(error ejecutando logcat: ").append(t.getMessage()).append(")\n");
        } finally {
            if (p != null) {
                try { p.destroy(); } catch (Throwable ignored) {}
            }
        }
    }

    private static void addFileEntry(ZipOutputStream zos, File f, String entryName) {
        if (f == null || !f.isFile() || f.length() <= 0L) return;
        byte[] buf = new byte[16384];
        try (FileInputStream fis = new FileInputStream(f)) {
            zos.putNextEntry(new ZipEntry(entryName));
            int r;
            while ((r = fis.read(buf)) > 0) zos.write(buf, 0, r);
            zos.closeEntry();
        } catch (Throwable ignored) {
        }
    }

    private static void putStringEntry(ZipOutputStream zos, String entryName, String content) {
        try {
            byte[] bytes = content.getBytes(StandardCharsets.UTF_8);
            zos.putNextEntry(new ZipEntry(entryName));
            zos.write(bytes);
            zos.closeEntry();
        } catch (Throwable ignored) {
        }
    }

    private static void copyFile(File src, File dst) throws Exception {
        byte[] buf = new byte[32768];
        try (FileInputStream in = new FileInputStream(src);
             FileOutputStream out = new FileOutputStream(dst)) {
            int r;
            while ((r = in.read(buf)) > 0) out.write(buf, 0, r);
            out.flush();
        }
    }

    private static void writeUtf8(File f, String content) {
        File parent = f.getParentFile();
        if (parent != null && !parent.exists()) parent.mkdirs();
        try (FileOutputStream fos = new FileOutputStream(f, false)) {
            fos.write(content.getBytes(StandardCharsets.UTF_8));
            fos.flush();
        } catch (Throwable ignored) {
        }
    }

    private static String readUtf8Head(File f, int maxBytes) {
        if (f == null || !f.isFile()) return "";
        int cap = (int) Math.min(f.length(), maxBytes);
        byte[] buf = new byte[Math.max(0, cap)];
        int off = 0;
        try (FileInputStream fis = new FileInputStream(f)) {
            while (off < cap) {
                int r = fis.read(buf, off, cap - off);
                if (r <= 0) break;
                off += r;
            }
        } catch (Throwable ignored) {
        }
        return new String(buf, 0, off, StandardCharsets.UTF_8);
    }

    private static String readTailUtf8(File f, int maxBytes) {
        if (f == null || !f.isFile()) return "";
        long len = f.length();
        if (len <= 0L) return "";
        int take = (int) Math.min(len, maxBytes);
        byte[] buf = new byte[take];
        int off = 0;
        try (RandomAccessFile raf = new RandomAccessFile(f, "r")) {
            raf.seek(len - take);
            while (off < take) {
                int r = raf.read(buf, off, take - off);
                if (r <= 0) break;
                off += r;
            }
        } catch (Throwable ignored) {
        }
        return new String(buf, 0, off, StandardCharsets.UTF_8);
    }

    private static List<long[]> loadCleanExits(File dir) {
        List<long[]> out = new ArrayList<>();
        File clean = new File(dir, FILE_CLEAN_EXITS);
        if (!clean.isFile()) return out;
        String text = readUtf8Head(clean, 4096);
        for (String line : text.split("\\r?\\n")) {
            int sep = line.indexOf(':');
            if (sep <= 0) continue;
            try {
                long ts = Long.parseLong(line.substring(0, sep).trim());
                long pid = Long.parseLong(line.substring(sep + 1).trim());
                out.add(new long[]{ts, pid});
            } catch (NumberFormatException ignored) {
            }
        }
        return out;
    }

    private static boolean isRecordedCleanExit(int pid, long exitTs, List<long[]> cleanExits) {
        for (long[] pair : cleanExits) {
            if (pair[1] == pid && Math.abs(exitTs - pair[0]) <= 10_000L) {
                return true;
            }
        }
        return false;
    }

    private static long parseLongSafe(String raw, long fallback) {
        if (raw == null) return fallback;
        try {
            return Long.parseLong(raw.trim());
        } catch (NumberFormatException ignored) {
            return fallback;
        }
    }

    private static long parseSessionTs(String raw) {
        if (raw == null) return 0L;
        int sep = raw.indexOf(':');
        String part = (sep > 0 ? raw.substring(0, sep) : raw).trim();
        try {
            return Long.parseLong(part);
        } catch (NumberFormatException e) {
            return 0L;
        }
    }

    private static boolean isGameProcessRunning(Context ctx) {
        try {
            ActivityManager am = (ActivityManager) ctx.getSystemService(Context.ACTIVITY_SERVICE);
            if (am == null) return false;
            List<ActivityManager.RunningAppProcessInfo> procs = am.getRunningAppProcesses();
            if (procs == null) return false;
            String target = ctx.getPackageName() + ":game";
            for (ActivityManager.RunningAppProcessInfo info : procs) {
                if (target.equals(info.processName)) return true;
            }
        } catch (Throwable ignored) {
        }
        return false;
    }

    private static String firstNonEmptyLine(String s, String fallback) {
        if (s == null) return fallback;
        for (String line : s.split("\\r?\\n")) {
            String t = line.trim();
            if (!t.isEmpty()) return t.length() > 140 ? t.substring(0, 140) : t;
        }
        return fallback;
    }

    private static String exitReasonName(int reason) {
        if (Build.VERSION.SDK_INT >= 30) {
            if (reason == ApplicationExitInfo.REASON_CRASH_NATIVE) return "NATIVE_CRASH";
            if (reason == ApplicationExitInfo.REASON_CRASH) return "JAVA_CRASH";
            if (reason == ApplicationExitInfo.REASON_ANR) return "ANR";
            if (reason == ApplicationExitInfo.REASON_LOW_MEMORY) return "LOW_MEMORY";
        }
        return "CODE_" + reason;
    }

    private static String formatTs(long ms) {
        return new SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US).format(new Date(ms));
    }
}
