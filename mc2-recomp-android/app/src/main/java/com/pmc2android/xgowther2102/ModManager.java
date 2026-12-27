package com.pmc2android.xgowther2102;

import android.content.ContentResolver;
import android.content.Context;
import android.database.Cursor;
import android.net.Uri;
import android.os.ParcelFileDescriptor;
import android.provider.DocumentsContract;
import android.provider.OpenableColumns;

import java.io.BufferedOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Enumeration;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.zip.CRC32;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;
import java.util.zip.ZipOutputStream;

/**
 * Gestor de Mods por Overlay (sin modificar los archivos originales) y
 * Backup/Restauracion del juego original dentro de la carpeta SAF del usuario:
 *
 *  - <Carpeta del Juego>/mods/<NombreMod>/...
 *  - <Carpeta del Juego>/_backup_original/...
 */
public final class ModManager {

    private static final String PREFS = "mc2_mods";
    private static final String KEY_ENABLED = "enabled_mods";
    public static final String MODS_DIR = "mods";
    public static final String BACKUP_DIR = "_backup_original";

    private static final int MAX_MOD_SCAN_DEPTH = 10;
    private static final int MAX_MOD_SCAN_DOCS = 5000;
    private static final String OVERLAY_ZIP_NAME = "mods_overlay.zip";
    private static final String OVERLAY_SIG_NAME = "mods_cache.sig";

    public static final class ModRegisterSummary {
        public int activeCount;
        public int mountedArchives;
        public int loosePackedFiles;
        public int directOverrides;
        public String warning = "";
    }

    private static volatile ModRegisterSummary lastRegisterSummary = new ModRegisterSummary();

    public static ModRegisterSummary getLastRegisterSummary() {
        return lastRegisterSummary;
    }

    private static final String[] PROJ = {
            DocumentsContract.Document.COLUMN_DOCUMENT_ID,
            DocumentsContract.Document.COLUMN_DISPLAY_NAME,
            DocumentsContract.Document.COLUMN_MIME_TYPE,
            DocumentsContract.Document.COLUMN_SIZE,
            DocumentsContract.Document.COLUMN_LAST_MODIFIED
    };

    private static final String[] BACKUP_CORE_FILES = {
            "assets_p.dat", "streams_pc.dat", "mc2.exe"
    };

    private ModManager() {
    }

    public enum Status {
        COMPATIBLE,
        MIXED_PC_AND_DATA,
        PC_ONLY_UNSUPPORTED,
        EMPTY
    }

    public static final class ModInfo {
        public final String name;
        public final String docId;
        public final int assetFiles;
        public final int pcFiles;
        public final long totalBytes;
        public final Status status;
        public final boolean enabled;
        public final int priority; // 1..N si activo, 0 si desactivado

        ModInfo(String name, String docId, int assetFiles, int pcFiles,
                long totalBytes, Status status, boolean enabled, int priority) {
            this.name = name;
            this.docId = docId;
            this.assetFiles = assetFiles;
            this.pcFiles = pcFiles;
            this.totalBytes = totalBytes;
            this.status = status;
            this.enabled = enabled;
            this.priority = priority;
        }
    }

    public static final class BackupStatus {
        public final boolean exists;
        public final int fileCount;
        public final long totalBytes;
        public final String summary;

        BackupStatus(boolean exists, int fileCount, long totalBytes, String summary) {
            this.exists = exists;
            this.fileCount = fileCount;
            this.totalBytes = totalBytes;
            this.summary = summary;
        }
    }

    public interface ProgressCallback {
        void onProgress(String message);
    }

    // ------------------------------------------------------------- Preferencias

    public static List<String> getEnabledMods(Context c) {
        String raw = ProcessPrefs.getString(ProcessPrefs.load(c, PREFS), KEY_ENABLED, "");
        List<String> out = new ArrayList<>();
        if (raw == null || raw.isEmpty()) return out;
        for (String line : raw.split("\n")) {
            String s = line.trim();
            if (!s.isEmpty() && !out.contains(s)) out.add(s);
        }
        return out;
    }

    private static void saveEnabledMods(Context c, List<String> list) {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < list.size(); i++) {
            if (i > 0) sb.append('\n');
            sb.append(list.get(i));
        }
        final String encoded = sb.toString();
        ProcessPrefs.update(c, PREFS, p -> ProcessPrefs.putString(p, KEY_ENABLED, encoded));
    }

    public static void setModEnabled(Context c, String modName, boolean enabled) {
        List<String> list = getEnabledMods(c);
        list.remove(modName);
        if (enabled) list.add(modName);
        saveEnabledMods(c, list);
    }

    /** delta = -1 sube prioridad (hacia #1); delta = +1 baja prioridad. */
    public static boolean moveModPriority(Context c, String modName, int delta) {
        List<String> list = getEnabledMods(c);
        int idx = list.indexOf(modName);
        if (idx < 0) return false;
        int target = idx + delta;
        if (target < 0 || target >= list.size()) return false;
        String item = list.remove(idx);
        list.add(target, item);
        saveEnabledMods(c, list);
        return true;
    }

    public static void disableAllMods(Context c) {
        saveEnabledMods(c, new ArrayList<>());
    }

    public static String queryDisplayName(Context ctx, Uri uri) {
        if (ctx == null || uri == null) return null;
        try (Cursor c = ctx.getContentResolver().query(
                uri, new String[]{OpenableColumns.DISPLAY_NAME}, null, null, null)) {
            if (c != null && c.moveToFirst()) {
                String n = c.getString(0);
                if (n != null && !n.trim().isEmpty()) return n.trim();
            }
        } catch (Exception ignored) {
        }
        String last = uri.getLastPathSegment();
        if (last != null) {
            int slash = last.lastIndexOf('/');
            if (slash >= 0 && slash + 1 < last.length()) last = last.substring(slash + 1);
            int colon = last.lastIndexOf(':');
            if (colon >= 0 && colon + 1 < last.length()) last = last.substring(colon + 1);
            if (!last.trim().isEmpty()) return last.trim();
        }
        return null;
    }

    public static String summary(Context c) {
        List<String> enabled = getEnabledMods(c);
        if (enabled.isEmpty()) return AppLang.t("Sin mods activos", "No active mods");
        if (enabled.size() == 1) return AppLang.t("1 mod activo (", "1 active mod (") + enabled.get(0) + ")";
        return enabled.size() + AppLang.t(" mods activos", " active mods");
    }

    // ------------------------------------------------------------- Clasificacion

    private static boolean isPcBinaryOrConfig(String relPath) {
        String lower = relPath.toLowerCase(Locale.US);
        if (lower.startsWith(".trex/") || lower.startsWith("rtx-remix/")) return true;
        return lower.endsWith(".dll") || lower.endsWith(".exe") || lower.endsWith(".asi")
                || lower.endsWith(".bat") || lower.endsWith(".cmd")
                || lower.equals("dxvk.conf") || lower.equals("rtx.conf")
                || lower.equals("mc2hook.ini");
    }

    private static boolean isIgnoredDocOrMeta(String relPath) {
        String lower = relPath.toLowerCase(Locale.US);
        String base = lower.contains("/") ? lower.substring(lower.lastIndexOf('/') + 1) : lower;
        if (base.startsWith(".")) return true;
        return base.endsWith(".txt") || base.endsWith(".md") || base.equals("license")
                || base.endsWith(".png") || base.endsWith(".jpg") || base.endsWith(".jpeg")
                || base.endsWith(".url") || base.equals("dxvk.conf") || base.equals("rtx.conf")
                || base.equals("mc2hook.ini");
    }

    private static boolean isArchiveExtension(String relPath) {
        String lower = relPath.toLowerCase(Locale.US);
        return lower.endsWith(".dat") || lower.endsWith(".zip");
    }

    private static boolean isDirectOverridePath(String relPath) {
        String lower = relPath.toLowerCase(Locale.US);
        return lower.equals("streams_pc.dat")
                || lower.startsWith("video/")
                || lower.startsWith("audio/directmusic/")
                || (lower.startsWith("city/") && lower.endsWith("_cpvs.dat"))
                || (lower.startsWith("texture_x/") && lower.endsWith(".dat"));
    }

    private static boolean isModdableGameAsset(String relPath) {
        String lower = relPath.toLowerCase(Locale.US);
        if (isPcBinaryOrConfig(lower) || isIgnoredDocOrMeta(lower)) return false;
        if (lower.endsWith(".dat") || lower.endsWith(".zip")) return true;
        return lower.startsWith("city/") || lower.startsWith("texture_x/")
                || lower.startsWith("audio/") || lower.startsWith("video/")
                || lower.startsWith("tune/") || lower.startsWith("model/")
                || lower.startsWith("geometry/") || lower.startsWith("bound/")
                || lower.startsWith("anim/") || lower.startsWith("fonts/")
                || lower.startsWith("userdata/");
    }

    // ------------------------------------------------------------- Helpers SAF

    private static String findChildDirId(ContentResolver cr, Uri tree, String parentId,
                                         String dirName, boolean createIfMissing) {
        Uri children = DocumentsContract.buildChildDocumentsUriUsingTree(tree, parentId);
        try (Cursor c = cr.query(children, PROJ, null, null, null)) {
            if (c != null) {
                while (c.moveToNext()) {
                    String id = c.getString(0);
                    String name = c.getString(1);
                    String mime = c.getString(2);
                    if (id != null && name != null
                            && DocumentsContract.Document.MIME_TYPE_DIR.equals(mime)
                            && name.equalsIgnoreCase(dirName)) {
                        return id;
                    }
                }
            }
        } catch (Exception ignored) {
        }
        if (!createIfMissing) return null;
        try {
            Uri parentUri = DocumentsContract.buildDocumentUriUsingTree(tree, parentId);
            Uri created = DocumentsContract.createDocument(cr, parentUri,
                    DocumentsContract.Document.MIME_TYPE_DIR, dirName);
            if (created != null) return DocumentsContract.getDocumentId(created);
        } catch (Exception e) {
            PortDebug.warn("DATA", "No se pudo crear carpeta SAF " + dirName + ": " + e.getMessage());
        }
        return null;
    }

    private static Map<String, Uri> listChildFiles(ContentResolver cr, Uri tree, String parentId) {
        Map<String, Uri> out = new HashMap<>();
        Uri children = DocumentsContract.buildChildDocumentsUriUsingTree(tree, parentId);
        try (Cursor c = cr.query(children, PROJ, null, null, null)) {
            if (c == null) return out;
            while (c.moveToNext()) {
                String id = c.getString(0);
                String name = c.getString(1);
                String mime = c.getString(2);
                if (id == null || name == null) continue;
                if (DocumentsContract.Document.MIME_TYPE_DIR.equals(mime)) continue;
                out.put(name.toLowerCase(Locale.US), DocumentsContract.buildDocumentUriUsingTree(tree, id));
            }
        } catch (Exception ignored) {
        }
        return out;
    }

    private static final class ModDoc {
        final String relPath;
        final long size;
        final long lastModified;
        final Uri uri;

        ModDoc(String relPath, long size, long lastModified, Uri uri) {
            this.relPath = relPath;
            this.size = size;
            this.lastModified = lastModified;
            this.uri = uri;
        }
    }

    private static boolean collectModDocs(ContentResolver cr, Uri tree, String parentId,
                                          String prefix, List<ModDoc> out, int depth) {
        if (depth > MAX_MOD_SCAN_DEPTH || out.size() >= MAX_MOD_SCAN_DOCS) return true;
        boolean truncated = false;
        Uri children = DocumentsContract.buildChildDocumentsUriUsingTree(tree, parentId);
        try (Cursor c = cr.query(children, PROJ, null, null, null)) {
            if (c == null) return false;
            while (c.moveToNext()) {
                if (out.size() >= MAX_MOD_SCAN_DOCS) {
                    truncated = true;
                    break;
                }
                String id = c.getString(0);
                String name = c.getString(1);
                String mime = c.getString(2);
                long size = c.isNull(3) ? 0L : c.getLong(3);
                long mod = c.isNull(4) ? 0L : c.getLong(4);
                if (id == null || name == null) continue;
                String rel = prefix.isEmpty() ? name : prefix + "/" + name;
                if (DocumentsContract.Document.MIME_TYPE_DIR.equals(mime)) {
                    if (collectModDocs(cr, tree, id, rel, out, depth + 1)) truncated = true;
                } else {
                    out.add(new ModDoc(rel, size, mod, DocumentsContract.buildDocumentUriUsingTree(tree, id)));
                }
            }
        } catch (Exception ignored) {
        }
        return truncated;
    }

    // ------------------------------------------------------------- Escaneo de Mods

    public static List<ModInfo> scanMods(Context c, Uri tree) {
        List<ModInfo> out = new ArrayList<>();
        if (tree == null) return out;
        ContentResolver cr = c.getContentResolver();
        String rootId = DocumentsContract.getTreeDocumentId(tree);
        String modsDirId = findChildDirId(cr, tree, rootId, MODS_DIR, false);
        if (modsDirId == null) return out;

        List<String> enabledOrder = getEnabledMods(c);
        Map<String, ModInfo> found = new HashMap<>();
        List<ModInfo> inactive = new ArrayList<>();

        Uri children = DocumentsContract.buildChildDocumentsUriUsingTree(tree, modsDirId);
        try (Cursor cur = cr.query(children, PROJ, null, null, null)) {
            if (cur == null) return out;
            while (cur.moveToNext()) {
                String id = cur.getString(0);
                String name = cur.getString(1);
                String mime = cur.getString(2);
                long size = cur.isNull(3) ? 0L : cur.getLong(3);
                if (id == null || name == null) continue;

                boolean isDir = DocumentsContract.Document.MIME_TYPE_DIR.equals(mime);
                if (!isDir) {
                    // Support loose mods/*.dat and mods/*.zip directly if valid MC2 archive
                    if (!isArchiveExtension(name)) continue;
                    Uri docUri = DocumentsContract.buildDocumentUriUsingTree(tree, id);
                    boolean validArchive = GameDataManager.isValidMc2ArchiveUri(c, docUri, size);
                    Status st = validArchive ? Status.COMPATIBLE : Status.EMPTY;
                    int idx = enabledOrder.indexOf(name);
                    boolean en = (idx >= 0) && validArchive;
                    ModInfo mi = new ModInfo(name, id, validArchive ? 1 : 0, 0, Math.max(0L, size),
                            st, en, en ? (idx + 1) : 0);
                    if (en) found.put(name, mi);
                    else inactive.add(mi);
                    continue;
                }

                List<ModDoc> docs = new ArrayList<>();
                boolean truncated = collectModDocs(cr, tree, id, "", docs, 0);
                if (truncated) {
                    PortDebug.warn("MOD", "Mod '" + name + "' alcanzo el limite de escaneo (" + MAX_MOD_SCAN_DOCS + " archivos)");
                }
                int assets = 0;
                int pcs = 0;
                long bytes = 0L;
                for (ModDoc d : docs) {
                    if (isPcBinaryOrConfig(d.relPath)) {
                        pcs++;
                    } else if (isModdableGameAsset(d.relPath)) {
                        assets++;
                        bytes += Math.max(0L, d.size);
                    }
                }
                Status st;
                if (assets > 0 && pcs == 0) st = Status.COMPATIBLE;
                else if (assets > 0) st = Status.MIXED_PC_AND_DATA;
                else if (pcs > 0) st = Status.PC_ONLY_UNSUPPORTED;
                else st = Status.EMPTY;

                int idx = enabledOrder.indexOf(name);
                boolean canEnable = (st == Status.COMPATIBLE || st == Status.MIXED_PC_AND_DATA);
                boolean en = (idx >= 0) && canEnable;
                ModInfo mi = new ModInfo(name, id, assets, pcs, bytes, st, en, en ? (idx + 1) : 0);
                if (en) found.put(name, mi);
                else inactive.add(mi);
            }
        } catch (Exception e) {
            PortDebug.warn("DATA", "Error escaneando mods/: " + e.getMessage());
        }
        int prio = 1;
        for (String name : enabledOrder) {
            ModInfo mi = found.get(name);
            if (mi != null) {
                out.add(new ModInfo(mi.name, mi.docId, mi.assetFiles, mi.pcFiles,
                        mi.totalBytes, mi.status, true, prio++));
            }
        }
        out.addAll(inactive);
        return out;
    }

    /** Aplica en memoria (overlay) los mods activos al arrancar GameActivity.
     *  - Archivos sueltos se empaquetan en un unico cache/mods_overlay.zip (STORED, sin comentario).
     *  - Archivos directos (video/, audio/directmusic/, *_cpvs.dat, texture_x/*.dat, streams_pc.dat)
     *    y paquetes .dat/.zip validos se registran en orden inverso (menor -> mayor prioridad)
     *    para que el prepend de 0x85D1C4 deje al mod #1 y el overlay al frente. */
    public static int registerActiveMods(Context c, Uri tree) {
        ModRegisterSummary summary = new ModRegisterSummary();
        lastRegisterSummary = summary;
        if (tree == null || !Native.LOADED) return 0;
        List<String> enabledOrder = getEnabledMods(c);
        if (enabledOrder.isEmpty()) return 0;

        List<ModInfo> mods = scanMods(c, tree);
        Map<String, ModInfo> byName = new HashMap<>();
        for (ModInfo m : mods) byName.put(m.name, m);

        ContentResolver cr = c.getContentResolver();
        List<ModDoc> archivesLowToHigh = new ArrayList<>();
        // LinkedHashMap keeps first writer (highest priority mod #1)
        Map<String, ModDoc> looseHighWins = new LinkedHashMap<>();
        StringBuilder warn = new StringBuilder();

        // First collect loose files from highest -> lowest so Mod #1 wins deduplication
        for (int i = 0; i < enabledOrder.size(); i++) {
            String name = enabledOrder.get(i);
            ModInfo info = byName.get(name);
            if (info == null || (info.status != Status.COMPATIBLE && info.status != Status.MIXED_PC_AND_DATA)) {
                continue;
            }
            summary.activeCount++;
            boolean isLooseFileMod = !isDirDoc(cr, tree, info.docId);
            if (isLooseFileMod) continue; // handled in archive pass
            List<ModDoc> docs = new ArrayList<>();
            boolean trunc = collectModDocs(cr, tree, info.docId, "", docs, 0);
            if (trunc) {
                if (warn.length() > 0) warn.append("; ");
                warn.append(name).append(" truncado >").append(MAX_MOD_SCAN_DOCS);
            }
            for (ModDoc d : docs) {
                if (!isModdableGameAsset(d.relPath)) continue;
                String norm = d.relPath.replace('\\', '/').toLowerCase(Locale.US);
                while (norm.startsWith("/")) norm = norm.substring(1);
                if (isArchiveExtension(norm) || isDirectOverridePath(norm)) continue;
                if (!looseHighWins.containsKey(norm)) {
                    looseHighWins.put(norm, d);
                }
            }
        }

        // Now register direct overrides & valid archives in reverse (lowest -> highest priority)
        int totalApplied = 0;
        for (int i = enabledOrder.size() - 1; i >= 0; i--) {
            String name = enabledOrder.get(i);
            ModInfo info = byName.get(name);
            if (info == null || (info.status != Status.COMPATIBLE && info.status != Status.MIXED_PC_AND_DATA)) {
                continue;
            }
            boolean isLooseFileMod = !isDirDoc(cr, tree, info.docId);
            if (isLooseFileMod) {
                Uri uri = DocumentsContract.buildDocumentUriUsingTree(tree, info.docId);
                archivesLowToHigh.add(new ModDoc("mods/" + name, info.totalBytes, 0L, uri));
                continue;
            }
            List<ModDoc> docs = new ArrayList<>();
            collectModDocs(cr, tree, info.docId, "", docs, 0);
            for (ModDoc d : docs) {
                if (!isModdableGameAsset(d.relPath)) continue;
                String norm = d.relPath.replace('\\', '/').toLowerCase(Locale.US);
                while (norm.startsWith("/")) norm = norm.substring(1);
                if (isDirectOverridePath(norm)) {
                    if (registerUriFd(cr, norm, d.uri, d.size, true)) {
                        summary.directOverrides++;
                        totalApplied++;
                    }
                } else if (isArchiveExtension(norm)) {
                    if (GameDataManager.isValidMc2ArchiveUri(c, d.uri, d.size)) {
                        String mountName = norm.equals("assets_p.dat")
                                ? ("mod_" + sanitizeKey(name) + "_assets_p.dat")
                                : ("mod_" + sanitizeKey(name) + "_" + norm.replace('/', '_'));
                        archivesLowToHigh.add(new ModDoc(mountName, d.size, d.lastModified, d.uri));
                    } else {
                        PortDebug.warn("MOD", "Archivo ignorado (no es Dave/DAVE/ZIP valido): " + name + "/" + norm);
                        if (warn.length() > 0) warn.append("; ");
                        warn.append(norm).append(" invalido");
                    }
                }
            }
        }

        // Mount collected mod archives (lowest -> highest so 0x85D1C4 prepend puts highest at HEAD)
        for (ModDoc arch : archivesLowToHigh) {
            if (registerUriFd(cr, arch.relPath, arch.uri, arch.size, true)) {
                summary.mountedArchives++;
                totalApplied++;
                PortDebug.mod("Archivo mod registrado: " + arch.relPath + " (" + GameDataManager.human(arch.size) + ")");
            }
        }

        // Build/reuse single cached overlay ZIP for loose mod files and register LAST (highest priority HEAD)
        if (!looseHighWins.isEmpty()) {
            File overlay = buildOrReuseOverlayZip(c, looseHighWins);
            if (overlay != null && overlay.isFile()) {
                try (ParcelFileDescriptor pfd = ParcelFileDescriptor.open(overlay, ParcelFileDescriptor.MODE_READ_ONLY)) {
                    Native.registerDataFdEx("mods_overlay.zip", pfd.getFd(), overlay.length(), true);
                    summary.mountedArchives++;
                    summary.loosePackedFiles = looseHighWins.size();
                    totalApplied++;
                    PortDebug.mod("Overlay suelto montado: mods_overlay.zip (" + looseHighWins.size()
                            + " archivos, " + GameDataManager.human(overlay.length()) + ")");
                } catch (Exception e) {
                    PortDebug.warn("MOD", "No se pudo registrar mods_overlay.zip: " + e.getMessage());
                    if (warn.length() > 0) warn.append("; ");
                    warn.append("overlay fallo");
                }
            }
        }

        summary.warning = warn.toString();
        lastRegisterSummary = summary;
        PortDebug.mod("Resumen mods: activos=" + summary.activeCount
                + " archives=" + summary.mountedArchives
                + " loose=" + summary.loosePackedFiles
                + " direct=" + summary.directOverrides
                + (summary.warning.isEmpty() ? "" : (" warn=" + summary.warning)));
        return totalApplied;
    }

    private static boolean registerUriFd(ContentResolver cr, String relPath, Uri uri, long hintSize, boolean isMod) {
        try (ParcelFileDescriptor pfd = cr.openFileDescriptor(uri, "r")) {
            if (pfd == null) return false;
            long sz = hintSize > 0L ? hintSize : pfd.getStatSize();
            Native.registerDataFdEx(relPath, pfd.getFd(), sz, isMod);
            return true;
        } catch (Exception e) {
            PortDebug.warn("MOD", "Fallo abriendo FD mod " + relPath + ": " + e.getMessage());
            return false;
        }
    }

    private static boolean isDirDoc(ContentResolver cr, Uri tree, String docId) {
        Uri uri = DocumentsContract.buildDocumentUriUsingTree(tree, docId);
        try (Cursor c = cr.query(uri, new String[]{DocumentsContract.Document.COLUMN_MIME_TYPE}, null, null, null)) {
            if (c != null && c.moveToFirst()) {
                return DocumentsContract.Document.MIME_TYPE_DIR.equals(c.getString(0));
            }
        } catch (Exception ignored) {
        }
        return false;
    }

    private static String sanitizeKey(String s) {
        return s.replaceAll("[^a-zA-Z0-9._-]", "_").toLowerCase(Locale.US);
    }

    private static File buildOrReuseOverlayZip(Context c, Map<String, ModDoc> merged) {
        File cacheDir = new File(c.getFilesDir(), "mc2/cache");
        if (!cacheDir.exists()) cacheDir.mkdirs();
        File zipFile = new File(cacheDir, OVERLAY_ZIP_NAME);
        File sigFile = new File(cacheDir, OVERLAY_SIG_NAME);

        StringBuilder sigSb = new StringBuilder();
        sigSb.append("v1|").append(merged.size()).append('\n');
        for (Map.Entry<String, ModDoc> e : merged.entrySet()) {
            ModDoc d = e.getValue();
            sigSb.append(e.getKey()).append('|').append(d.size).append('|').append(d.lastModified)
                 .append('|').append(d.uri).append('\n');
        }
        String sig = sigSb.toString();

        if (zipFile.isFile() && zipFile.length() > 22L && sigFile.isFile()) {
            String prev = readSmallText(sigFile);
            if (sig.equals(prev)) {
                return zipFile;
            }
        }

        File tmp = new File(cacheDir, OVERLAY_ZIP_NAME + ".tmp");
        ContentResolver cr = c.getContentResolver();
        byte[] buf = new byte[65536];
        int packed = 0;
        try (FileOutputStream fos = new FileOutputStream(tmp, false);
             BufferedOutputStream bos = new BufferedOutputStream(fos, 65536);
             ZipOutputStream zos = new ZipOutputStream(bos)) {
            zos.setMethod(ZipOutputStream.STORED);
            zos.setComment(null); // MC2 rejects ZIP files with zipfile comments
            for (Map.Entry<String, ModDoc> e : merged.entrySet()) {
                File scratch = readUriToTempFile(cr, e.getValue().uri, cacheDir);
                if (scratch == null) continue;
                try {
                    long len = scratch.length();
                    long crc = computeCrc32(scratch, buf);
                    ZipEntry ze = new ZipEntry(e.getKey());
                    ze.setMethod(ZipEntry.STORED);
                    ze.setSize(len);
                    ze.setCompressedSize(len);
                    ze.setCrc(crc);
                    zos.putNextEntry(ze);
                    try (FileInputStream in = new FileInputStream(scratch)) {
                        int r;
                        while ((r = in.read(buf)) > 0) zos.write(buf, 0, r);
                    }
                    zos.closeEntry();
                    packed++;
                } finally {
                    scratch.delete();
                }
            }
            zos.finish();
            zos.flush();
        } catch (Exception e) {
            PortDebug.warn("MOD", "Error generando mods_overlay.zip: " + e.getMessage());
            tmp.delete();
            return null;
        }
        if (packed == 0) {
            tmp.delete();
            return null;
        }
        if (!tmp.renameTo(zipFile)) {
            if (zipFile.delete() && !tmp.renameTo(zipFile)) {
                tmp.delete();
                return null;
            }
        }
        writeSmallText(sigFile, sig);
        return zipFile;
    }

    private static File readUriToTempFile(ContentResolver cr, Uri uri, File dir) {
        File tmp = new File(dir, "mod_entry_" + System.nanoTime() + ".tmp");
        byte[] buf = new byte[65536];
        try (InputStream in = cr.openInputStream(uri);
             FileOutputStream out = new FileOutputStream(tmp, false)) {
            if (in == null) {
                tmp.delete();
                return null;
            }
            int r;
            while ((r = in.read(buf)) > 0) out.write(buf, 0, r);
            out.flush();
            return tmp;
        } catch (Exception e) {
            tmp.delete();
            return null;
        }
    }

    private static long computeCrc32(File f, byte[] buf) throws IOException {
        CRC32 crc = new CRC32();
        try (FileInputStream in = new FileInputStream(f)) {
            int r;
            while ((r = in.read(buf)) > 0) crc.update(buf, 0, r);
        }
        return crc.getValue();
    }

    private static String readSmallText(File f) {
        try (FileInputStream fis = new FileInputStream(f)) {
            byte[] data = new byte[(int) Math.min(f.length(), 2 * 1024 * 1024)];
            int off = 0;
            while (off < data.length) {
                int r = fis.read(data, off, data.length - off);
                if (r <= 0) break;
                off += r;
            }
            return new String(data, 0, off, StandardCharsets.UTF_8);
        } catch (Exception ignored) {
            return "";
        }
    }

    private static void writeSmallText(File f, String content) {
        try (FileOutputStream fos = new FileOutputStream(f, false)) {
            fos.write(content.getBytes(StandardCharsets.UTF_8));
            fos.flush();
        } catch (Exception ignored) {
        }
    }

    // ------------------------------------------------------------- Importar / Borrar

    public static String importZipMod(Context c, Uri tree, Uri zipUri, String displayName,
                                      ProgressCallback cb) {
        if (tree == null || !GameDataManager.hasTreeWritePermission(c)) {
            return "Se requiere permiso de escritura en la carpeta del juego (tocar Cambiar una vez).";
        }
        String resolvedName = (displayName == null || displayName.trim().isEmpty())
                ? queryDisplayName(c, zipUri)
                : displayName.trim();
        String baseName = (resolvedName == null || resolvedName.trim().isEmpty())
                ? "Mod_" + System.currentTimeMillis()
                : resolvedName.trim();
        String lowerBase = baseName.toLowerCase(Locale.US);
        boolean isDatDirect = lowerBase.endsWith(".dat");
        if (lowerBase.endsWith(".zip")) {
            baseName = baseName.substring(0, baseName.length() - 4);
        }
        baseName = baseName.replaceAll("[\\\\/:*?\"<>|]", "_");

        ContentResolver cr = c.getContentResolver();
        String rootId = DocumentsContract.getTreeDocumentId(tree);
        String modsDirId = findChildDirId(cr, tree, rootId, MODS_DIR, true);
        if (modsDirId == null) return "No se pudo crear la carpeta mods/.";

        // Fast path: direct .dat archive
        if (isDatDirect) {
            if (!GameDataManager.isValidMc2ArchiveUri(c, zipUri, 0L)) {
                return "El archivo .dat no es un paquete Dave/DAVE/ZIP valido para MC2.";
            }
            Map<String, Uri> rootMods = listChildFiles(cr, tree, modsDirId);
            Uri dst = rootMods.get(baseName.toLowerCase(Locale.US));
            try {
                if (dst == null) {
                    Uri modsUri = DocumentsContract.buildDocumentUriUsingTree(tree, modsDirId);
                    dst = DocumentsContract.createDocument(cr, modsUri, "application/octet-stream", baseName);
                }
                if (dst == null) return "No se pudo crear mods/" + baseName;
                copyUri(cr, zipUri, dst);
                return "Paquete mod '" + baseName + "' importado.";
            } catch (Exception e) {
                return "Error copiando .dat: " + e.getMessage();
            }
        }

        // Copy ZIP once into app cache so we can use random-access ZipFile (no double SAF pass)
        File cacheDir = new File(c.getFilesDir(), "mc2/cache");
        if (!cacheDir.exists()) cacheDir.mkdirs();
        File tmpZip = new File(cacheDir, "import_mod_" + System.nanoTime() + ".zip");
        byte[] buf = new byte[65536];
        try (InputStream raw = cr.openInputStream(zipUri);
             FileOutputStream fos = new FileOutputStream(tmpZip, false)) {
            if (raw == null) return "No se pudo abrir el ZIP.";
            int r;
            while ((r = raw.read(buf)) > 0) fos.write(buf, 0, r);
            fos.flush();
        } catch (Exception e) {
            tmpZip.delete();
            return "No se pudo leer el ZIP: " + e.getMessage();
        }

        try (ZipFile zf = new ZipFile(tmpZip)) {
            // Detect single wrapper root folder AND check if ZIP itself is already an MC2 archive
            String commonPrefix = null;
            boolean hasAssets = false;
            boolean hasDirectMc2Dirs = false;
            Enumeration<? extends ZipEntry> scan = zf.entries();
            while (scan.hasMoreElements()) {
                ZipEntry e = scan.nextElement();
                String n = e.getName().replace('\\', '/');
                while (n.startsWith("/")) n = n.substring(1);
                if (n.isEmpty() || n.contains("..")) continue;
                int slash = n.indexOf('/');
                if (slash > 0) {
                    String top = n.substring(0, slash);
                    String lowTop = top.toLowerCase(Locale.US);
                    if (isTopLevelMc2Dir(lowTop)) hasDirectMc2Dirs = true;
                    if (commonPrefix == null) commonPrefix = top;
                    else if (!commonPrefix.equals(top)) commonPrefix = "";
                } else {
                    commonPrefix = "";
                }
                if (!e.isDirectory() && isModdableGameAsset(n)) hasAssets = true;
            }
            if (commonPrefix != null && !commonPrefix.isEmpty() && isTopLevelMc2Dir(commonPrefix.toLowerCase(Locale.US))) {
                commonPrefix = "";
            }

            // If it is already an MC2-ready flat archive (e.g. tune/, city/, model/... with no PC junk),
            // store as a single mods/<name>.zip without exploding thousands of SAF documents.
            if (hasDirectMc2Dirs && commonPrefix != null && commonPrefix.isEmpty() && hasAssets
                    && !hasUnsupportedCompression(zf)
                    && GameDataManager.isValidZipFileNoComment(tmpZip)) {
                String zipFileName = baseName + ".zip";
                Map<String, Uri> existingRoot = listChildFiles(cr, tree, modsDirId);
                Uri dst = existingRoot.get(zipFileName.toLowerCase(Locale.US));
                if (dst == null) {
                    Uri modsUri = DocumentsContract.buildDocumentUriUsingTree(tree, modsDirId);
                    dst = DocumentsContract.createDocument(cr, modsUri, "application/zip", zipFileName);
                }
                if (dst != null) {
                    try (FileInputStream in = new FileInputStream(tmpZip);
                         OutputStream out = cr.openOutputStream(dst, "wt")) {
                        if (out != null) {
                            int r;
                            while ((r = in.read(buf)) > 0) out.write(buf, 0, r);
                            out.flush();
                            return "Paquete mod '" + zipFileName + "' importado (directo, sin extraer).";
                        }
                    }
                }
            }

            String targetModId = findChildDirId(cr, tree, modsDirId, baseName, true);
            if (targetModId == null) return "No se pudo crear mods/" + baseName;

            int extracted = 0;
            int skippedPc = 0;
            Map<String, String> dirCache = new HashMap<>();
            Map<String, Map<String, Uri>> fileCache = new HashMap<>();
            dirCache.put("", targetModId);

            Enumeration<? extends ZipEntry> entries = zf.entries();
            while (entries.hasMoreElements()) {
                ZipEntry e = entries.nextElement();
                if (e.isDirectory()) continue;
                String rel = e.getName().replace('\\', '/');
                while (rel.startsWith("/")) rel = rel.substring(1);
                if (rel.isEmpty() || rel.contains("..")) continue;
                if (commonPrefix != null && !commonPrefix.isEmpty()
                        && rel.startsWith(commonPrefix + "/")) {
                    rel = rel.substring(commonPrefix.length() + 1);
                }
                if (rel.isEmpty()) continue;
                if (isPcBinaryOrConfig(rel) || isIgnoredDocOrMeta(rel)) {
                    skippedPc++;
                    continue;
                }

                int lastSlash = rel.lastIndexOf('/');
                String parentRel = (lastSlash > 0) ? rel.substring(0, lastSlash) : "";
                String fileName = (lastSlash >= 0) ? rel.substring(lastSlash + 1) : rel;
                if (fileName.isEmpty()) continue;

                String parentId = ensureRelDir(cr, tree, targetModId, parentRel, dirCache);
                if (parentId == null) continue;

                Map<String, Uri> existing = fileCache.get(parentId);
                if (existing == null) {
                    existing = listChildFiles(cr, tree, parentId);
                    fileCache.put(parentId, existing);
                }
                String key = fileName.toLowerCase(Locale.US);
                Uri dst = existing.get(key);
                if (dst == null) {
                    Uri parentUri = DocumentsContract.buildDocumentUriUsingTree(tree, parentId);
                    dst = DocumentsContract.createDocument(cr, parentUri,
                            "application/octet-stream", fileName);
                    if (dst != null) existing.put(key, dst);
                }
                if (dst == null) continue;

                try (InputStream in = zf.getInputStream(e);
                     OutputStream out = cr.openOutputStream(dst, "wt")) {
                    if (out == null) continue;
                    int r;
                    while ((r = in.read(buf)) > 0) out.write(buf, 0, r);
                    out.flush();
                    extracted++;
                    if (cb != null && (extracted % 10 == 0 || extracted == 1)) {
                        cb.onProgress("Importando " + fileName + " (" + extracted + ")...");
                    }
                }
            }
            if (extracted > 0) {
                return "Mod '" + baseName + "' importado (" + extracted + " archivos"
                        + (skippedPc > 0 ? ", " + skippedPc + " PC/meta omitidos" : "") + ").";
            }
            return skippedPc > 0
                    ? "ZIP omitido: solo contenia archivos PC/doc (" + skippedPc + ")."
                    : "El archivo ZIP no contenia archivos validos.";
        } catch (Exception e) {
            return "Error extrayendo ZIP: " + e.getMessage();
        } finally {
            tmpZip.delete();
        }
    }

    private static boolean hasUnsupportedCompression(ZipFile zf) {
        Enumeration<? extends ZipEntry> it = zf.entries();
        while (it.hasMoreElements()) {
            ZipEntry ze = it.nextElement();
            if (ze.isDirectory()) continue;
            int m = ze.getMethod();
            if (m != ZipEntry.STORED && m != ZipEntry.DEFLATED) return true;
        }
        return false;
    }

    private static boolean isTopLevelMc2Dir(String lowTop) {
        return lowTop.equals("city") || lowTop.equals("texture_x") || lowTop.equals("audio")
                || lowTop.equals("video") || lowTop.equals("tune") || lowTop.equals("model")
                || lowTop.equals("geometry") || lowTop.equals("bound") || lowTop.equals("anim")
                || lowTop.equals("fonts") || lowTop.equals("userdata");
    }

    private static String ensureRelDir(ContentResolver cr, Uri tree, String rootId,
                                       String relDir, Map<String, String> cache) {
        if (relDir.isEmpty()) return rootId;
        String cached = cache.get(relDir);
        if (cached != null) return cached;

        String curId = rootId;
        StringBuilder acc = new StringBuilder();
        for (String seg : relDir.split("/")) {
            if (seg.isEmpty()) continue;
            if (acc.length() > 0) acc.append('/');
            acc.append(seg);
            String key = acc.toString();
            String hit = cache.get(key);
            if (hit == null) {
                hit = findChildDirId(cr, tree, curId, seg, true);
                if (hit == null) return null;
                cache.put(key, hit);
            }
            curId = hit;
        }
        return curId;
    }

    public static boolean deleteMod(Context c, Uri tree, ModInfo mod) {
        if (tree == null || mod == null || !GameDataManager.hasTreeWritePermission(c)) return false;
        setModEnabled(c, mod.name, false);
        try {
            Uri modUri = DocumentsContract.buildDocumentUriUsingTree(tree, mod.docId);
            return DocumentsContract.deleteDocument(c.getContentResolver(), modUri);
        } catch (Exception e) {
            PortDebug.warn("DATA", "No se pudo borrar mod " + mod.name + ": " + e.getMessage());
            return false;
        }
    }

    // ------------------------------------------------------------- Backup / Restaurar

    public static BackupStatus getBackupStatus(Context c, Uri tree) {
        if (tree == null) return new BackupStatus(false, 0, 0L, "Sin carpeta seleccionada");
        ContentResolver cr = c.getContentResolver();
        String rootId = DocumentsContract.getTreeDocumentId(tree);
        String backupId = findChildDirId(cr, tree, rootId, BACKUP_DIR, false);
        if (backupId == null) {
            return new BackupStatus(false, 0, 0L, "Sin respaldo original todavía en _backup_original/");
        }
        List<ModDoc> docs = new ArrayList<>();
        collectModDocs(cr, tree, backupId, "", docs, 0);
        long bytes = 0L;
        for (ModDoc d : docs) bytes += d.size;
        if (docs.isEmpty()) {
            return new BackupStatus(false, 0, 0L, "Carpeta _backup_original/ vacía");
        }
        return new BackupStatus(true, docs.size(), bytes,
                "Respaldo listo: " + docs.size() + " archivos (" + GameDataManager.human(bytes) + ")");
    }

    public static String createOriginalBackup(Context c, Uri tree, ProgressCallback cb) {
        if (tree == null || !GameDataManager.hasTreeWritePermission(c)) {
            return "Se requiere permiso de escritura en la carpeta del juego (tocar Cambiar una vez).";
        }
        ContentResolver cr = c.getContentResolver();
        String rootId = DocumentsContract.getTreeDocumentId(tree);
        String backupId = findChildDirId(cr, tree, rootId, BACKUP_DIR, true);
        if (backupId == null) return "No se pudo crear _backup_original/.";

        Map<String, Uri> rootFiles = listChildFiles(cr, tree, rootId);
        Map<String, Uri> backupFiles = listChildFiles(cr, tree, backupId);
        Uri backupDirUri = DocumentsContract.buildDocumentUriUsingTree(tree, backupId);

        int copied = 0;
        for (String name : BACKUP_CORE_FILES) {
            Uri src = rootFiles.get(name.toLowerCase(Locale.US));
            if (src == null) continue;
            if (cb != null) cb.onProgress("Respaldando " + name + "...");
            try {
                Uri dst = backupFiles.get(name.toLowerCase(Locale.US));
                if (dst == null) {
                    dst = DocumentsContract.createDocument(cr, backupDirUri,
                            "application/octet-stream", name);
                }
                if (dst != null) {
                    copyUri(cr, src, dst);
                    copied++;
                }
            } catch (Exception e) {
                return "Error respaldando " + name + ": " + e.getMessage();
            }
        }
        return "Backup original creado (" + copied + " archivos en _backup_original/).";
    }

    public static String restoreOriginalBackup(Context c, Uri tree, ProgressCallback cb) {
        if (tree == null || !GameDataManager.hasTreeWritePermission(c)) {
            return "Se requiere permiso de escritura en la carpeta del juego (tocar Cambiar una vez).";
        }
        disableAllMods(c);
        ContentResolver cr = c.getContentResolver();
        String rootId = DocumentsContract.getTreeDocumentId(tree);
        String backupId = findChildDirId(cr, tree, rootId, BACKUP_DIR, false);
        if (backupId == null) {
            return "No existe _backup_original/ todavía. Todos los mods fueron desactivados.";
        }
        Map<String, Uri> backupFiles = listChildFiles(cr, tree, backupId);
        Map<String, Uri> rootFiles = listChildFiles(cr, tree, rootId);
        Uri rootDirUri = DocumentsContract.buildDocumentUriUsingTree(tree, rootId);

        int restored = 0;
        for (String name : BACKUP_CORE_FILES) {
            Uri src = backupFiles.get(name.toLowerCase(Locale.US));
            if (src == null) continue;
            if (cb != null) cb.onProgress("Restaurando " + name + "...");
            try {
                Uri dst = rootFiles.get(name.toLowerCase(Locale.US));
                if (dst == null) {
                    dst = DocumentsContract.createDocument(cr, rootDirUri,
                            "application/octet-stream", name);
                }
                if (dst != null) {
                    copyUri(cr, src, dst);
                    restored++;
                }
            } catch (Exception e) {
                return "Error restaurando " + name + ": " + e.getMessage();
            }
        }
        return restored > 0
                ? "Juego restaurado al original (" + restored + " archivos) y mods desactivados."
                : "No había archivos principales en _backup_original/. Mods desactivados.";
    }

    private static void copyUri(ContentResolver cr, Uri src, Uri dst) throws IOException {
        byte[] buf = new byte[65536];
        try (InputStream in = cr.openInputStream(src);
             OutputStream out = cr.openOutputStream(dst, "wt")) {
            if (in == null || out == null) {
                throw new IOException("No se pudo abrir stream de copia");
            }
            int r;
            while ((r = in.read(buf)) > 0) {
                out.write(buf, 0, r);
            }
            out.flush();
        }
    }
}
