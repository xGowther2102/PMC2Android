package com.pmc2android.xgowther2102;

import android.content.ContentResolver;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.UriPermission;
import android.database.Cursor;
import android.net.Uri;
import android.os.ParcelFileDescriptor;
import android.os.StatFs;
import android.provider.DocumentsContract;
import android.system.Os;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.io.RandomAccessFile;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Gestor de datos de Midnight Club II (version PC).
 *
 * Arquitectura definitiva:
 *  - El usuario elige con ACTION_OPEN_DOCUMENT_TREE la carpeta donde estan los
 *    datos, FUERA de Android/data (por ejemplo Download/Midnight Club II).
 *  - No se copia nada: se conserva la URI persistente del arbol.
 *  - Los archivos se validan y se abren a traves de ContentResolver. Cada
 *    descriptor se registra en el motor C con Native.registerDataFd(), que
 *    lo usa en lugar de fopen(). Esto es necesario porque con targetSdk 34
 *    fopen("/sdcard/Download/...") devuelve EACCES (errno 13), verificado
 *    en un POCO F3 con Android 16 mediante Native.probePath().
 *  - La carpeta privada de la app se usa SOLO para guardados y cache, que si
 *    son escribibles sin permisos.
 */
public final class GameDataManager {

    private static final String PREFS = "mc2_data";
    private static final String KEY_TREE_URI = "tree_uri";
    private static final String KEY_TREE_ID = "tree_id";
    private static final String KEY_TREE_LABEL = "tree_label";
    private static final String KEY_FP_SIG = "val_fp_sig";
    private static final String KEY_FP_OK = "val_fp_ok";

    private static final long SIZE_MC2_EXE = 3854336L;
    private static final long SIZE_ASSETS = 231985152L;
    private static final long SIZE_STREAMS = 545269760L;
    private static final long MIN_MC2_EXE = 3000000L;
    private static final long MAX_MC2_EXE = 16L * 1024L * 1024L;

    private static final byte[] MAGIC_MZ = {'M', 'Z'};
    private static final byte[] MAGIC_DAVE_LOWER = {'D', 'a', 'v', 'e'};
    private static final byte[] MAGIC_DAVE_UPPER = {'D', 'A', 'V', 'E'};
    private static final byte[] MAGIC_BIKI = {'B', 'I', 'K', 'i'};
    private static final byte[] MAGIC_RIFF = {'R', 'I', 'F', 'F'};
    private static final byte[] MAGIC_DLS = {'D', 'L', 'S', ' '};
    private static final byte[] MAGIC_DMSG = {'D', 'M', 'S', 'G'};
    private static final byte[] MAGIC_EOCD = {'P', 'K', 0x05, 0x06};

    private static final int EXPECTED_CPVS_COUNT = 27;
    private static final int EXPECTED_TEXTURE_X_COUNT = 27;
    private static final int EXPECTED_VIDEO_BIK_COUNT = 83;
    private static final int EXPECTED_AUDIO_DLS_COUNT = 26;
    private static final int EXPECTED_AUDIO_SGT_COUNT = 48;

    /** Todas las carpetas del juego son obligatorias: modelos 3D, texturas 2D,
     *  ciudades, audio DirectMusic y videos Bink. No hay recursos opcionales. */
    private static final String[] REQUIRED_DIRS = {
            "texture_x", "city", "audio", "video", "userdata"
    };

    /** Unicas exclusiones permitidas: wrappers y parches de PC (x86/x64/CHPE)
     *  que no se ejecutan en ARM64. No son datos del juego y no se registran.
     *  Cualquier otro archivo del arbol es obligatorio y debe abrirse. */
    private static final String[] EXCLUDED_DIRS = {
            "dgvoodoo2_87_6", "mc2patch", "mods", "_backup_original"
    };

    private static boolean isExcludedDir(String name) {
        String lower = name.toLowerCase(Locale.US);
        for (String d : EXCLUDED_DIRS) {
            if (lower.equals(d)) return true;
        }
        return false;
    }

    private static boolean isExcludedRootFile(String relPath) {
        if (relPath == null) return false;
        String lower = relPath.toLowerCase(Locale.US);
        return lower.equals("unins000.dat") || lower.equals("unins000.exe");
    }

    /** Tope de seguridad del enumerador. La instalacion completa ronda 230-270
     *  archivos; 900 deja margen x4 sin agotar RLIMIT_NOFILE (normalmente 1024
     *  descriptores por proceso, compartidos con EGL, AAudio y el runtime). */
    private static final int MAX_ENUMERATED_FILES = 900;

    private GameDataManager() {
    }

    // ------------------------------------------------------------- carpeta privada

    /** Solo para guardados, userdata y cache. NO es la fuente de los datos. */
    public static File privateDir(Context c) {
        File[] external = c.getExternalFilesDirs(null);
        File base = (external != null && external.length > 0 && external[0] != null)
                ? external[0] : c.getFilesDir();
        return new File(base, "Midnight Club II");
    }

    public static void ensureWritableStructure(Context c) {
        File root = privateDir(c);
        if (!root.exists() && !root.mkdirs()) {
            PortDebug.warn("DATA", "No se pudo crear " + root.getAbsolutePath());
        }
        new File(root, "userdata").mkdirs();
        new File(c.getFilesDir(), "mc2/cache").mkdirs();
    }

    // ------------------------------------------------------------- URI del arbol

    public static void saveTree(Context c, Uri tree) {
        try {
            c.getContentResolver().takePersistableUriPermission(tree,
                    Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_GRANT_WRITE_URI_PERMISSION);
        } catch (Exception e) {
            try {
                c.getContentResolver().takePersistableUriPermission(tree,
                        Intent.FLAG_GRANT_READ_URI_PERMISSION);
                PortDebug.warn("DATA", "Permiso solo lectura (sin escritura SAF): " + e.getMessage());
            } catch (Exception e2) {
                PortDebug.warn("DATA", "Permiso persistente no concedido: " + e2.getMessage());
            }
        }
        final String id = DocumentsContract.getTreeDocumentId(tree);
        final String uriStr = tree.toString();
        final String label = friendlyPath(id);
        ProcessPrefs.update(c, PREFS, p -> {
            ProcessPrefs.putString(p, KEY_TREE_URI, uriStr);
            ProcessPrefs.putString(p, KEY_TREE_ID, id);
            ProcessPrefs.putString(p, KEY_TREE_LABEL, label);
        });
        PortDebug.data("Carpeta SAF guardada · " + friendlyPath(id) + " · write=" + hasTreeWritePermission(c));
    }

    public static boolean hasTreeWritePermission(Context c) {
        Uri tree = loadTree(c);
        if (tree == null) return false;
        try {
            List<UriPermission> perms = c.getContentResolver().getPersistedUriPermissions();
            for (UriPermission p : perms) {
                if (tree.equals(p.getUri()) && p.isWritePermission()) {
                    return true;
                }
            }
        } catch (Exception ignored) {
        }
        return false;
    }

    private static boolean isSaveFileName(String name) {
        if (name == null) return false;
        String lower = name.toLowerCase(Locale.US);
        return lower.endsWith(".sav") || lower.endsWith(".cfg")
                || lower.endsWith(".map") || lower.endsWith(".red");
    }

    private static String findUserdataDocId(ContentResolver cr, Uri tree, boolean createIfMissing) {
        String rootId = DocumentsContract.getTreeDocumentId(tree);
        Uri children = DocumentsContract.buildChildDocumentsUriUsingTree(tree, rootId);
        try (Cursor cursor = cr.query(children, DOC_PROJECTION, null, null, null)) {
            if (cursor != null) {
                while (cursor.moveToNext()) {
                    String id = cursor.getString(0);
                    String name = cursor.getString(1);
                    String mime = cursor.getString(2);
                    if (id != null && name != null
                            && DocumentsContract.Document.MIME_TYPE_DIR.equals(mime)
                            && name.equalsIgnoreCase("userdata")) {
                        return id;
                    }
                }
            }
        } catch (Exception ignored) {
        }
        if (!createIfMissing) return null;
        try {
            Uri rootDoc = DocumentsContract.buildDocumentUriUsingTree(tree, rootId);
            Uri created = DocumentsContract.createDocument(cr, rootDoc,
                    DocumentsContract.Document.MIME_TYPE_DIR, "userdata");
            if (created != null) return DocumentsContract.getDocumentId(created);
        } catch (Exception e) {
            PortDebug.warn("DATA", "No se pudo crear userdata en SAF: " + e.getMessage());
        }
        return null;
    }

    private static final String[] SAVE_SYNC_PROJECTION = {
            DocumentsContract.Document.COLUMN_DOCUMENT_ID,
            DocumentsContract.Document.COLUMN_DISPLAY_NAME,
            DocumentsContract.Document.COLUMN_MIME_TYPE,
            DocumentsContract.Document.COLUMN_SIZE,
            DocumentsContract.Document.COLUMN_LAST_MODIFIED
    };

    /** Al iniciar: trae desde la carpeta SAF del juego cualquier .sav/.cfg mas reciente. */
    public static int syncSavesFromSafToLocal(Context c, Uri tree) {
        if (tree == null) return 0;
        ensureWritableStructure(c);
        ContentResolver cr = c.getContentResolver();
        String udId = findUserdataDocId(cr, tree, false);
        if (udId == null) return 0;

        File localDir = new File(privateDir(c), "userdata");
        Uri children = DocumentsContract.buildChildDocumentsUriUsingTree(tree, udId);
        int copied = 0;
        try (Cursor cursor = cr.query(children, SAVE_SYNC_PROJECTION, null, null, null)) {
            if (cursor == null) return 0;
            byte[] buf = new byte[16384];
            while (cursor.moveToNext()) {
                String id = cursor.getString(0);
                String name = cursor.getString(1);
                String mime = cursor.getString(2);
                long safSize = cursor.isNull(3) ? 0L : cursor.getLong(3);
                long safMod = cursor.isNull(4) ? 0L : cursor.getLong(4);
                if (id == null || name == null || DocumentsContract.Document.MIME_TYPE_DIR.equals(mime)) continue;
                if (!isSaveFileName(name) || safSize <= 0L) continue;

                File localFile = new File(localDir, name);
                boolean shouldCopy = !localFile.exists()
                        || (safMod > 0L && safMod > localFile.lastModified() + 1500L);
                if (!shouldCopy) continue;

                Uri docUri = DocumentsContract.buildDocumentUriUsingTree(tree, id);
                File tmpFile = new File(localDir, name + ".tmp");
                boolean ok = false;
                try (InputStream in = cr.openInputStream(docUri)) {
                    if (in == null) continue;
                    long written = 0L;
                    try (FileOutputStream out = new FileOutputStream(tmpFile, false)) {
                        int r;
                        while ((r = in.read(buf)) > 0) {
                            out.write(buf, 0, r);
                            written += r;
                        }
                        out.flush();
                        try { out.getFD().sync(); } catch (Throwable ignored) {}
                    }
                    if (written > 0L) {
                        if (safMod > 0L) tmpFile.setLastModified(safMod);
                        if (tmpFile.renameTo(localFile)
                                || (localFile.delete() && tmpFile.renameTo(localFile))) {
                            ok = true;
                            copied++;
                        }
                    }
                } catch (Exception e) {
                    PortDebug.warn("DATA", "Sync SAF->local fallo en " + name + ": " + e.getMessage());
                } finally {
                    if (!ok && tmpFile.exists()) tmpFile.delete();
                }
            }
        } catch (Exception e) {
            PortDebug.warn("DATA", "Error leyendo userdata SAF: " + e.getMessage());
        }
        if (copied > 0) PortDebug.data("Saves sincronizados SAF -> local: " + copied);
        return copied;
    }

    /** Al pausar/salir: respalda hacia la carpeta SAF del juego los .sav/.cfg actualizados. */
    public static synchronized int syncSavesFromLocalToSaf(Context c, Uri tree) {
        if (tree == null || !hasTreeWritePermission(c)) return 0;
        File localDir = new File(privateDir(c), "userdata");
        File[] files = localDir.listFiles();
        if (files == null || files.length == 0) return 0;

        ContentResolver cr = c.getContentResolver();
        String udId = findUserdataDocId(cr, tree, true);
        if (udId == null) return 0;

        Map<String, Uri> safUris = new HashMap<>();
        Map<String, Long> safMods = new HashMap<>();
        Map<String, Long> safSizes = new HashMap<>();
        Uri children = DocumentsContract.buildChildDocumentsUriUsingTree(tree, udId);
        try (Cursor cursor = cr.query(children, SAVE_SYNC_PROJECTION, null, null, null)) {
            if (cursor != null) {
                while (cursor.moveToNext()) {
                    String id = cursor.getString(0);
                    String name = cursor.getString(1);
                    String mime = cursor.getString(2);
                    long sz = cursor.isNull(3) ? 0L : cursor.getLong(3);
                    long mod = cursor.isNull(4) ? 0L : cursor.getLong(4);
                    if (id == null || name == null || DocumentsContract.Document.MIME_TYPE_DIR.equals(mime)) continue;
                    String key = name.toLowerCase(Locale.US);
                    safUris.put(key, DocumentsContract.buildDocumentUriUsingTree(tree, id));
                    safMods.put(key, mod);
                    safSizes.put(key, sz);
                }
            }
        } catch (Exception e) {
            PortDebug.warn("DATA", "No se pudo listar userdata SAF para escribir: " + e.getMessage());
            return 0;
        }

        Uri udDocUri = DocumentsContract.buildDocumentUriUsingTree(tree, udId);
        int copied = 0;
        byte[] buf = new byte[16384];
        for (File f : files) {
            if (!f.isFile() || f.length() <= 0L || !isSaveFileName(f.getName())) continue;
            String key = f.getName().toLowerCase(Locale.US);
            Uri dst = safUris.get(key);
            Long sMod = safMods.get(key);
            Long sSize = safSizes.get(key);
            boolean needWrite = (dst == null)
                    || (sMod != null && f.lastModified() > sMod + 1500L)
                    || (sSize != null && f.length() != sSize);
            if (!needWrite) continue;

            try {
                boolean created = false;
                if (dst == null) {
                    dst = DocumentsContract.createDocument(cr, udDocUri,
                            "application/octet-stream", f.getName());
                    created = (dst != null);
                }
                if (dst == null) continue;
                byte[] payload = readFileBytes(f);
                if (payload == null || payload.length == 0) continue;
                if (!created) {
                    // Write to a sibling temp doc first to avoid truncating existing save on failure
                    Uri tmpDst = null;
                    try {
                        tmpDst = DocumentsContract.createDocument(cr, udDocUri,
                                "application/octet-stream", f.getName() + ".tmp");
                        if (tmpDst != null) {
                            try (OutputStream out = cr.openOutputStream(tmpDst, "wt")) {
                                if (out != null) {
                                    out.write(payload);
                                    out.flush();
                                }
                            }
                            try (OutputStream out = cr.openOutputStream(dst, "wt")) {
                                if (out != null) {
                                    out.write(payload);
                                    out.flush();
                                    copied++;
                                }
                            }
                        } else {
                            try (OutputStream out = cr.openOutputStream(dst, "wt")) {
                                if (out != null) {
                                    out.write(payload);
                                    out.flush();
                                    copied++;
                                }
                            }
                        }
                    } finally {
                        if (tmpDst != null) {
                            try { DocumentsContract.deleteDocument(cr, tmpDst); } catch (Exception ignored) {}
                        }
                    }
                } else {
                    try (OutputStream out = cr.openOutputStream(dst, "wt")) {
                        if (out == null) continue;
                        out.write(payload);
                        out.flush();
                        copied++;
                    }
                }
            } catch (Exception e) {
                PortDebug.warn("DATA", "Sync local->SAF fallo en " + f.getName() + ": " + e.getMessage());
            }
        }
        if (copied > 0) PortDebug.data("Saves respaldados en carpeta del juego (SAF): " + copied);
        return copied;
    }

    public static void clearTree(Context c) {
        ProcessPrefs.clear(c, PREFS);
        if (Native.LOADED) Native.clearDataFds();
    }

    public static Uri loadTree(Context c) {
        String raw = ProcessPrefs.getString(ProcessPrefs.load(c, PREFS), KEY_TREE_URI, null);
        if (raw == null) return null;
        try {
            return Uri.parse(raw);
        } catch (Exception e) {
            return null;
        }
    }

    public static String treeId(Context c) {
        return ProcessPrefs.getString(ProcessPrefs.load(c, PREFS), KEY_TREE_ID, "");
    }

    /** Etiqueta legible para mostrar al usuario, p. ej. "Download/Midnight Club II". */
    public static String selectedFolderLabel(Context c) {
        String label = ProcessPrefs.getString(ProcessPrefs.load(c, PREFS), KEY_TREE_LABEL, null);
        return label == null ? "(ninguna carpeta seleccionada)" : label;
    }

    private static String friendlyPath(String documentId) {
        if (documentId == null) return "(desconocida)";
        String s = documentId;
        int colon = s.indexOf(':');
        if (colon >= 0 && colon + 1 < s.length()) s = s.substring(colon + 1);
        return s.isEmpty() ? documentId : s;
    }

    /** URI de un documento dentro del arbol elegido. */
    public static Uri documentUri(Context c, String relativePath) {
        Uri tree = loadTree(c);
        if (tree == null) return null;
        String id = treeId(c);
        String rel = relativePath;
        while (rel.startsWith("/")) rel = rel.substring(1);
        String childId = rel.isEmpty() ? id : id + "/" + rel;
        return DocumentsContract.buildDocumentUriUsingTree(tree, childId);
    }

    // ------------------------------------------------------------- enumeracion

    public static final class Doc {
        public final String relativePath;
        public final long size;
        public final long lastModified;
        public final Uri uri;

        Doc(String relativePath, long size, Uri uri) {
            this(relativePath, size, 0L, uri);
        }

        Doc(String relativePath, long size, long lastModified, Uri uri) {
            this.relativePath = relativePath;
            this.size = size;
            this.lastModified = lastModified;
            this.uri = uri;
        }
    }

    public static final class ScanSession {
        public final Uri tree;
        public final String treeId;
        public final List<Doc> docs;
        public final Map<String, Doc> byLowerPath;
        public final long totalBytes;

        ScanSession(Uri tree, String treeId, List<Doc> docs) {
            this.tree = tree;
            this.treeId = treeId;
            this.docs = docs;
            this.byLowerPath = new HashMap<>(Math.max(16, docs.size() * 2));
            long sum = 0L;
            for (Doc d : docs) {
                this.byLowerPath.put(d.relativePath.toLowerCase(Locale.US), d);
                if (d.size > 0L) sum += d.size;
            }
            this.totalBytes = sum;
        }

        public Doc find(String relPath) {
            if (relPath == null) return null;
            return byLowerPath.get(relPath.toLowerCase(Locale.US));
        }
    }

    private static final String[] DOC_PROJECTION = {
            DocumentsContract.Document.COLUMN_DOCUMENT_ID,
            DocumentsContract.Document.COLUMN_DISPLAY_NAME,
            DocumentsContract.Document.COLUMN_MIME_TYPE,
            DocumentsContract.Document.COLUMN_SIZE,
            DocumentsContract.Document.COLUMN_LAST_MODIFIED
    };

    public static ScanSession createScanSession(Context c, Uri tree) {
        String id = DocumentsContract.getTreeDocumentId(tree);
        List<Doc> docs = enumerate(c, tree);
        return new ScanSession(tree, id, docs);
    }

    public static List<Doc> enumerate(Context c, Uri tree) {
        List<Doc> out = new ArrayList<>();
        String rootId = DocumentsContract.getTreeDocumentId(tree);
        collect(c.getContentResolver(), tree, rootId, "", out, 0);
        return out;
    }

    private static void collect(ContentResolver cr, Uri tree, String parentId,
                                String prefix, List<Doc> out, int depth) {
        if (depth > 8 || out.size() > MAX_ENUMERATED_FILES) return;
        Uri children = DocumentsContract.buildChildDocumentsUriUsingTree(tree, parentId);
        try (Cursor cursor = cr.query(children, DOC_PROJECTION, null, null, null)) {
            if (cursor == null) return;
            while (cursor.moveToNext()) {
                String id = cursor.getString(0);
                String name = cursor.getString(1);
                String mime = cursor.getString(2);
                long size = cursor.isNull(3) ? 0L : cursor.getLong(3);
                long mod = cursor.isNull(4) ? 0L : cursor.getLong(4);
                if (id == null || name == null) continue;
                String path = prefix.isEmpty() ? name : prefix + "/" + name;
                Uri doc = DocumentsContract.buildDocumentUriUsingTree(tree, id);
                if (mime != null && mime.equals(DocumentsContract.Document.MIME_TYPE_DIR)) {
                    if (isExcludedDir(name)) {
                        PortDebug.data("Carpeta de parches de PC excluida: " + path);
                        continue;
                    }
                    collect(cr, tree, id, path, out, depth + 1);
                } else {
                    if (isExcludedRootFile(path)) continue;
                    out.add(new Doc(path, size, mod, doc));
                }
            }
        } catch (Exception e) {
            PortDebug.warn("DATA", "SAF enumeracion: " + e.getMessage());
        }
    }

    // ------------------------------------------------------------- validacion

    public enum State { OK, MISSING, WRONG_SIZE, BAD_MAGIC, UNREADABLE }

    public static final class Entry {
        public final String name;
        public final State state;
        public final long actualSize;
        public final long expectedSize;
        public final String note;

        Entry(String name, State state, long actualSize, long expectedSize, String note) {
            this.name = name;
            this.state = state;
            this.actualSize = actualSize;
            this.expectedSize = expectedSize;
            this.note = note;
        }

        public boolean ok() {
            return state == State.OK;
        }
    }

    public static final class Report {
        public final boolean ready;
        public final String folderLabel;
        /** Incluye los 3 archivos clave Y todas las carpetas de recursos. */
        public final List<Entry> required;
        public final boolean truncated;
        public final long totalBytes;
        public final int fileCount;
        public final String headline;
        public final String detail;

        Report(boolean ready, String folderLabel, List<Entry> required,
               boolean truncated, long totalBytes, int fileCount,
               String headline, String detail) {
            this.ready = ready;
            this.folderLabel = folderLabel;
            this.required = required;
            this.truncated = truncated;
            this.totalBytes = totalBytes;
            this.fileCount = fileCount;
            this.headline = headline;
            this.detail = detail;
        }
    }

    public static Report validate(Context c, Uri tree) {
        return validate(c, tree, null);
    }

    public static Report validate(Context c, Uri tree, ScanSession session) {
        ScanSession active = (session != null && tree.equals(session.tree)) ? session : createScanSession(c, tree);
        String label = friendlyPath(active.treeId);
        List<Doc> docs = active.docs;
        String fp = buildFingerprint(active);
        java.util.Properties cache = ProcessPrefs.load(c, PREFS);
        boolean fpHit = fp.equals(ProcessPrefs.getString(cache, KEY_FP_SIG, ""))
                && ProcessPrefs.getBoolean(cache, KEY_FP_OK, false);

        List<Entry> required = new ArrayList<>();
        if (fpHit) {
            required.add(checkCached(active, "mc2.exe", MIN_MC2_EXE, MAX_MC2_EXE, SIZE_MC2_EXE, c));
            required.add(checkCached(active, "assets_p.dat", 10L * 1024L * 1024L, 1024L * 1024L * 1024L, SIZE_ASSETS, c));
            required.add(checkCached(active, "streams_pc.dat", 50L * 1024L * 1024L, 2048L * 1024L * 1024L, SIZE_STREAMS, c));
        } else {
            required.add(check(docs, "mc2.exe", MIN_MC2_EXE, MAX_MC2_EXE,
                    SIZE_MC2_EXE, c, false, MAGIC_MZ));
            required.add(check(docs, "assets_p.dat", 10L * 1024L * 1024L, 1024L * 1024L * 1024L,
                    SIZE_ASSETS, c, true, MAGIC_DAVE_LOWER, MAGIC_DAVE_UPPER));
            required.add(check(docs, "streams_pc.dat", 50L * 1024L * 1024L, 2048L * 1024L * 1024L,
                    SIZE_STREAMS, c, false, MAGIC_DAVE_LOWER, MAGIC_DAVE_UPPER));
        }

        /* Todas las carpetas de recursos son obligatorias: sin texture_x/city
           faltan modelos 3D y texturas 2D; sin audio/video faltan sonido y
           cinematicas. No existe la categoria "opcional". */
        for (String dir : REQUIRED_DIRS) {
            int count = 0;
            long bytes = 0L;
            for (Doc d : docs) {
                if (d.relativePath.toLowerCase(Locale.US).startsWith(dir + "/")) {
                    count++;
                    bytes += d.size;
                }
            }
            required.add(new Entry(dir + "/", count > 0 ? State.OK : State.MISSING,
                    bytes, 0L, count > 0
                    ? count + " archivos · " + human(bytes)
                    : "carpeta ausente (obligatoria)"));
        }

        long keyBytes = 0L;
        for (int i = 0; i < 3; i++) keyBytes += required.get(i).actualSize;
        long treeBytes = 0L;
        for (Doc d : docs) treeBytes += Math.max(0L, d.size);

        boolean truncated = docs.size() >= MAX_ENUMERATED_FILES;
        boolean ready = !truncated;
        StringBuilder problems = new StringBuilder();
        for (Entry e : required) {
            if (e.ok()) continue;
            ready = false;
            if (problems.length() > 0) problems.append('\n');
            problems.append("• ").append(e.name).append(": ").append(e.note);
        }
        if (truncated) {
            problems.append("\n• El arbol supera ").append(MAX_ENUMERATED_FILES)
                    .append(" archivos: la validacion no es completa.");
        }

        String headline = ready
                ? "Datos completos · " + human(treeBytes) + " · " + docs.size() + " archivos"
                : "Faltan datos del juego";

        StringBuilder detail = new StringBuilder();
        detail.append("Carpeta seleccionada:\n").append(label).append('\n');
        if (tree.toString().contains("com.android.externalstorage")) {
            detail.append("Ubicacion: /storage/emulated/0/").append(label).append('\n');
        }
        detail.append('\n').append("Archivos clave: ").append(human(keyBytes));
        detail.append(" · Total del arbol: ").append(human(treeBytes));
        detail.append("\nRecursos obligatorios: ");
        for (int i = 0; i < REQUIRED_DIRS.length; i++) {
            if (i > 0) detail.append(", ");
            detail.append(REQUIRED_DIRS[i]).append('/');
        }
        detail.append("\nExcluidos deliberadamente (parches de PC, no ARM64): ");
        for (int i = 0; i < EXCLUDED_DIRS.length; i++) {
            if (i > 0) detail.append(", ");
            detail.append(EXCLUDED_DIRS[i]).append('/');
        }
        detail.append(". Ningun otro archivo se descarta.");
        if (problems.length() > 0) detail.append('\n').append(problems);
        else detail.append('\n').append("Archivos clave verificados por tamano y cabecera; "
                + "todos los recursos obligatorios estan presentes.");
        detail.append("\n\nLos datos NO se copian: se leen directamente desde esta carpeta.");

        if (ready && !fpHit) {
            final String fSig = fp;
            ProcessPrefs.update(c, PREFS, p -> {
                ProcessPrefs.putString(p, KEY_FP_SIG, fSig);
                ProcessPrefs.putBoolean(p, KEY_FP_OK, true);
            });
        } else if (!ready && fpHit) {
            ProcessPrefs.update(c, PREFS, p -> {
                ProcessPrefs.putString(p, KEY_FP_SIG, "");
                ProcessPrefs.putBoolean(p, KEY_FP_OK, false);
            });
        }

        return new Report(ready, label, required, truncated, treeBytes,
                docs.size(), headline, detail.toString());
    }

    private static String buildFingerprint(ScanSession session) {
        Doc exe = session.find("mc2.exe");
        Doc assets = session.find("assets_p.dat");
        Doc streams = session.find("streams_pc.dat");
        return session.treeId + "|" + session.docs.size() + "|" + session.totalBytes
                + "|e=" + (exe == null ? "0" : exe.size + ":" + exe.lastModified)
                + "|a=" + (assets == null ? "0" : assets.size + ":" + assets.lastModified)
                + "|s=" + (streams == null ? "0" : streams.size + ":" + streams.lastModified);
    }

    private static Entry checkCached(ScanSession session, String name, long min, long max,
                                     long reference, Context c) {
        Doc found = session.find(name);
        if (found == null) {
            return new Entry(name, State.MISSING, 0L, reference,
                    "no existe (esperado " + human(reference) + ")");
        }
        long size = found.size > 0L ? found.size : statSize(c, found.uri);
        if (size < min || size > max) {
            return new Entry(name, State.WRONG_SIZE, size, reference,
                    "tamano " + human(size) + ", se esperaba " + human(reference));
        }
        return new Entry(name, State.OK, size, reference, "OK (cache) · " + human(size));
    }

    private static Entry check(List<Doc> docs, String name, long min, long max,
                               long reference, Context c, boolean allowZipEocd, byte[]... magics) {
        Doc found = null;
        for (Doc d : docs) {
            if (d.relativePath.equalsIgnoreCase(name)) {
                found = d;
                break;
            }
        }
        if (found == null) {
            return new Entry(name, State.MISSING, 0L, reference,
                    "no existe (esperado " + human(reference) + ")");
        }
        long size = found.size;
        if (size <= 0L) size = statSize(c, found.uri);
        if (size < min || size > max) {
            return new Entry(name, State.WRONG_SIZE, size, reference,
                    "tamano " + human(size) + ", se esperaba " + human(reference)
                            + " - archivo incompleto o de otra version");
        }
        byte[] head = new byte[4];
        try (InputStream in = c.getContentResolver().openInputStream(found.uri)) {
            if (in == null || !readFully(in, head, 4)) {
                return new Entry(name, State.UNREADABLE, size, reference,
                        "no se pudieron leer los primeros 4 bytes");
            }
        } catch (IOException e) {
            return new Entry(name, State.UNREADABLE, size, reference,
                    "sin acceso de lectura: " + e.getMessage());
        }
        for (byte[] magic : magics) {
            if (startsWith(head, magic)) {
                return new Entry(name, State.OK, size, reference, "OK · " + human(size));
            }
        }
        if (allowZipEocd && isValidZipEocdNoComment(c, found.uri, size)) {
            return new Entry(name, State.OK, size, reference, "OK (ZIP) · " + human(size));
        }
        return new Entry(name, State.BAD_MAGIC, size, reference,
                "cabecera invalida (" + hex(head) + ") - archivo corrupto");
    }

    static boolean readFully(InputStream in, byte[] buf, int len) throws IOException {
        int off = 0;
        while (off < len) {
            int r = in.read(buf, off, len - off);
            if (r <= 0) return false;
            off += r;
        }
        return true;
    }

    private static boolean startsWith(byte[] data, byte[] magic) {
        if (data == null || magic == null || data.length < magic.length) return false;
        for (int i = 0; i < magic.length; i++) {
            if (data[i] != magic[i]) return false;
        }
        return true;
    }

    private static long u32le(byte[] b, int off) {
        return ((b[off] & 0xFFL))
                | ((b[off + 1] & 0xFFL) << 8)
                | ((b[off + 2] & 0xFFL) << 16)
                | ((b[off + 3] & 0xFFL) << 24);
    }

    private static int u16le(byte[] b, int off) {
        return (b[off] & 0xFF) | ((b[off + 1] & 0xFF) << 8);
    }

    public static boolean isValidZipFileNoComment(File file) {
        if (file == null || !file.isFile() || file.length() < 22L) return false;
        try (RandomAccessFile raf = new RandomAccessFile(file, "r")) {
            byte[] tail = new byte[22];
            raf.seek(file.length() - 22L);
            raf.readFully(tail);
            return startsWith(tail, MAGIC_EOCD) && u16le(tail, 20) == 0;
        } catch (Throwable ignored) {
            return false;
        }
    }

    static boolean isValidZipEocdNoComment(Context c, Uri uri, long knownSize) {
        try (ParcelFileDescriptor pfd = c.getContentResolver().openFileDescriptor(uri, "r")) {
            if (pfd == null) return false;
            long sz = knownSize > 0L ? knownSize : pfd.getStatSize();
            if (sz < 22L) return false;
            byte[] tail = new byte[22];
            int got = Os.pread(pfd.getFileDescriptor(), tail, 0, 22, sz - 22L);
            if (got != 22) return false;
            return startsWith(tail, MAGIC_EOCD) && u16le(tail, 20) == 0;
        } catch (Throwable ignored) {
            return false;
        }
    }

    static boolean isValidMc2ArchiveUri(Context c, Uri uri, long knownSize) {
        try (ParcelFileDescriptor pfd = c.getContentResolver().openFileDescriptor(uri, "r")) {
            if (pfd == null) return false;
            long sz = knownSize > 0L ? knownSize : pfd.getStatSize();
            if (sz < 16L) return false;
            byte[] hdr = new byte[16];
            if (Os.pread(pfd.getFileDescriptor(), hdr, 0, 16, 0L) != 16) return false;
            if (startsWith(hdr, MAGIC_DAVE_LOWER) || startsWith(hdr, MAGIC_DAVE_UPPER)) {
                return checkDaveBounds(hdr, sz);
            }
            if (sz >= 22L) {
                byte[] tail = new byte[22];
                if (Os.pread(pfd.getFileDescriptor(), tail, 0, 22, sz - 22L) == 22) {
                    return startsWith(tail, MAGIC_EOCD) && u16le(tail, 20) == 0;
                }
            }
        } catch (Throwable ignored) {
        }
        return false;
    }

    private static boolean checkDaveBounds(byte[] hdr16, long fileSize) {
        long nFiles = u32le(hdr16, 4);
        long dirOff = u32le(hdr16, 8);
        long strSz = u32le(hdr16, 12);
        return nFiles > 0L && (2048L + dirOff + strSz) <= fileSize && dirOff <= fileSize && strSz <= fileSize;
    }

    private static byte[] readFileBytes(File f) {
        long len = f.length();
        if (len <= 0L || len > 32L * 1024L * 1024L) return null;
        byte[] out = new byte[(int) len];
        try (FileInputStream fis = new FileInputStream(f)) {
            if (!readFully(fis, out, out.length)) return null;
            return out;
        } catch (IOException e) {
            return null;
        }
    }

    // ------------------------------------------------------------- verificacion profunda

    public static final class VerifyEntry {
        public String category;
        public String path;
        public String status; // OK / WARN / MISSING / WRONG_SIZE / BAD_MAGIC / TRUNCATED / UNREADABLE
        public String detail;

        public VerifyEntry(String category, String path, String status, String detail) {
            this.category = category;
            this.path = path;
            this.status = status;
            this.detail = detail;
        }
    }

    public static final class DeepVerifyReport {
        public boolean ok;
        public int okCount;
        public int warnCount;
        public int errorCount;
        public int totalFiles;
        public long totalBytes;
        public long freeBytes;
        public int fdEstimate;
        public String headline;
        public String summary;
        public List<VerifyEntry> entries;

        public DeepVerifyReport(boolean ok, int okCount, int warnCount, int errorCount,
                                int totalFiles, long totalBytes, long freeBytes, int fdEstimate,
                                String headline, String summary, List<VerifyEntry> entries) {
            this.ok = ok;
            this.okCount = okCount;
            this.warnCount = warnCount;
            this.errorCount = errorCount;
            this.totalFiles = totalFiles;
            this.totalBytes = totalBytes;
            this.freeBytes = freeBytes;
            this.fdEstimate = fdEstimate;
            this.headline = headline;
            this.summary = summary;
            this.entries = entries;
        }
    }

    public static DeepVerifyReport runDeepVerify(Context ctx, Uri treeUri) {
        List<VerifyEntry> entries = new ArrayList<>();
        if (treeUri == null) {
            entries.add(new VerifyEntry("DATOS", "(SAF)", "MISSING", "No hay carpeta SAF seleccionada"));
            return new DeepVerifyReport(false, 0, 0, 1, 0, 0L, getFreeBytes(ctx), 0,
                    "Sin carpeta SAF", "Selecciona la carpeta Midnight Club II PC primero.", entries);
        }
        ScanSession session = createScanSession(ctx, treeUri);
        List<Doc> docs = session.docs;
        ContentResolver cr = ctx.getContentResolver();

        // 1. mc2.exe (MZ + PE\0\0)
        verifyExecutable(cr, session.find("mc2.exe"), entries);
        // 2. assets_p.dat (Dave/DAVE + bounds OR ZIP EOCD no comment)
        verifyArchive(ctx, cr, session.find("assets_p.dat"), "CORE", "assets_p.dat",
                10L * 1024L * 1024L, 1024L * 1024L * 1024L, SIZE_ASSETS, true, entries);
        // 3. streams_pc.dat (DAVE/Dave + bounds)
        verifyArchive(ctx, cr, session.find("streams_pc.dat"), "CORE", "streams_pc.dat",
                50L * 1024L * 1024L, 2048L * 1024L * 1024L, SIZE_STREAMS, false, entries);

        // 4. city/*/*/*_cpvs.dat (expect 27)
        int cpvsOk = 0, cpvsBad = 0;
        for (Doc d : docs) {
            String low = d.relativePath.toLowerCase(Locale.US);
            if (low.startsWith("city/") && low.endsWith("_cpvs.dat")) {
                String st = checkDaveUri(cr, d);
                if ("OK".equals(st)) cpvsOk++;
                else {
                    cpvsBad++;
                    entries.add(new VerifyEntry("CIUDADES", d.relativePath, st, "Cabecera/bounds invalido (" + human(d.size) + ")"));
                }
            }
        }
        entries.add(new VerifyEntry("CIUDADES", "city/*/*/*_cpvs.dat",
                (cpvsBad > 0) ? "BAD_MAGIC" : (cpvsOk >= EXPECTED_CPVS_COUNT ? "OK" : (cpvsOk > 0 ? "WARN" : "MISSING")),
                cpvsOk + "/" + EXPECTED_CPVS_COUNT + " validos" + (cpvsBad > 0 ? " · " + cpvsBad + " corruptos" : "")));

        // 5. texture_x/*.dat (expect 27)
        int texOk = 0, texBad = 0;
        for (Doc d : docs) {
            String low = d.relativePath.toLowerCase(Locale.US);
            if (low.startsWith("texture_x/") && low.endsWith(".dat")) {
                String st = checkDaveUri(cr, d);
                if ("OK".equals(st)) texOk++;
                else {
                    texBad++;
                    entries.add(new VerifyEntry("TEXTURAS", d.relativePath, st, "Cabecera/bounds invalido (" + human(d.size) + ")"));
                }
            }
        }
        entries.add(new VerifyEntry("TEXTURAS", "texture_x/*.dat",
                (texBad > 0) ? "BAD_MAGIC" : (texOk >= EXPECTED_TEXTURE_X_COUNT ? "OK" : (texOk > 0 ? "WARN" : "MISSING")),
                texOk + "/" + EXPECTED_TEXTURE_X_COUNT + " validos" + (texBad > 0 ? " · " + texBad + " corruptos" : "")));

        // 6. video/**/*.bik (expect 83, BIKi + u32(hdr+4)+8 <= fileSize)
        int bikOk = 0, bikBad = 0;
        for (Doc d : docs) {
            String low = d.relativePath.toLowerCase(Locale.US);
            if (low.startsWith("video/") && low.endsWith(".bik")) {
                String st = checkBikUri(cr, d);
                if ("OK".equals(st)) bikOk++;
                else {
                    bikBad++;
                    entries.add(new VerifyEntry("VIDEOS", d.relativePath, st, "Cabecera BIKi/tamano invalido (" + human(d.size) + ")"));
                }
            }
        }
        entries.add(new VerifyEntry("VIDEOS", "video/**/*.bik",
                (bikBad > 0) ? "TRUNCATED" : (bikOk >= EXPECTED_VIDEO_BIK_COUNT ? "OK" : (bikOk > 0 ? "WARN" : "MISSING")),
                bikOk + "/" + EXPECTED_VIDEO_BIK_COUNT + " validos" + (bikBad > 0 ? " · " + bikBad + " corruptos" : "")));

        // 7. audio/directmusic/pc/ (26 .dls RIFF..DLS , 48 .sgt RIFF..DMSG) + optional Miles plugins
        int dlsOk = 0, dlsBad = 0, sgtOk = 0, sgtBad = 0, milesOk = 0;
        for (Doc d : docs) {
            String low = d.relativePath.toLowerCase(Locale.US);
            if (!low.startsWith("audio/")) continue;
            if (low.endsWith(".dls")) {
                String st = checkRiffUri(cr, d, MAGIC_DLS);
                if ("OK".equals(st)) dlsOk++;
                else {
                    dlsBad++;
                    entries.add(new VerifyEntry("AUDIO", d.relativePath, st, "RIFF/DLS invalido"));
                }
            } else if (low.endsWith(".sgt")) {
                String st = checkRiffUri(cr, d, MAGIC_DMSG);
                if ("OK".equals(st)) sgtOk++;
                else {
                    sgtBad++;
                    entries.add(new VerifyEntry("AUDIO", d.relativePath, st, "RIFF/DMSG invalido"));
                }
            } else if (low.endsWith(".asi") || low.endsWith(".flt") || low.endsWith(".m3d")) {
                milesOk++;
            }
        }
        entries.add(new VerifyEntry("AUDIO", "audio/directmusic/pc/*.dls",
                (dlsBad > 0) ? "BAD_MAGIC" : (dlsOk >= EXPECTED_AUDIO_DLS_COUNT ? "OK" : (dlsOk > 0 ? "WARN" : "MISSING")),
                dlsOk + "/" + EXPECTED_AUDIO_DLS_COUNT + " bancos DLS validos"));
        entries.add(new VerifyEntry("AUDIO", "audio/directmusic/pc/*.sgt",
                (sgtBad > 0) ? "BAD_MAGIC" : (sgtOk >= EXPECTED_AUDIO_SGT_COUNT ? "OK" : (sgtOk > 0 ? "WARN" : "MISSING")),
                sgtOk + "/" + EXPECTED_AUDIO_SGT_COUNT + " segmentos SGT validos"));
        entries.add(new VerifyEntry("AUDIO", "Miles plugins (.asi/.flt/.m3d)",
                milesOk > 0 ? "OK" : "WARN",
                milesOk + " archivo(s) (opcionales en ARM64)"));

        // 8. userdata/ (private writable + SAF)
        File localUd = new File(privateDir(ctx), "userdata");
        boolean privOk = localUd.isDirectory() || localUd.mkdirs();
        File[] localSaves = localUd.listFiles();
        int localSaveCount = 0;
        if (localSaves != null) {
            for (File f : localSaves) if (f.isFile() && isSaveFileName(f.getName())) localSaveCount++;
        }
        int safSaveCount = 0;
        for (Doc d : docs) {
            String low = d.relativePath.toLowerCase(Locale.US);
            if (low.startsWith("userdata/") && isSaveFileName(d.relativePath)) safSaveCount++;
        }
        entries.add(new VerifyEntry("SAVES", "userdata/",
                privOk ? "OK" : "UNREADABLE",
                "local=" + localSaveCount + " · SAF=" + safSaveCount
                        + " · writeSAF=" + (hasTreeWritePermission(ctx) ? "SI" : "NO")));

        // 9. System / Storage / FD headroom / Mods
        long freeBytes = getFreeBytes(ctx);
        long rlimit = getNofileSoftLimit();
        int fdEst = docs.size();
        entries.add(new VerifyEntry("SISTEMA", "Almacenamiento libre",
                freeBytes >= 512L * 1024L * 1024L ? "OK" : (freeBytes >= 128L * 1024L * 1024L ? "WARN" : "MISSING"),
                human(freeBytes) + " libres (overlay/backup/cache)"));
        entries.add(new VerifyEntry("SISTEMA", "Descriptores FD / RLIMIT_NOFILE",
                (rlimit <= 0L || fdEst < rlimit - 128L) ? "OK" : "WARN",
                "estimado=" + fdEst + " · limite=" + (rlimit > 0L ? rlimit : "N/A")));
        List<ModManager.ModInfo> mods = ModManager.scanMods(ctx, treeUri);
        int enabledMods = 0;
        for (ModManager.ModInfo mi : mods) if (mi.enabled) enabledMods++;
        entries.add(new VerifyEntry("MODS", "mods/",
                "OK",
                mods.size() + " detectado(s) · " + enabledMods + " activo(s)"));

        int okC = 0, warnC = 0, errC = 0;
        for (VerifyEntry ve : entries) {
            if ("OK".equals(ve.status)) okC++;
            else if ("WARN".equals(ve.status)) warnC++;
            else errC++;
        }
        boolean allOk = errC == 0;
        String headline = allOk
                ? (warnC == 0 ? "Verificacion profunda OK" : "OK con " + warnC + " aviso(s)")
                : ("Se detectaron " + errC + " error(es)");
        String summary = okC + " OK · " + warnC + " WARN · " + errC + " ERROR · "
                + docs.size() + " archivos (" + human(session.totalBytes) + ") · "
                + human(freeBytes) + " libres";
        return new DeepVerifyReport(allOk, okC, warnC, errC, docs.size(), session.totalBytes,
                freeBytes, fdEst, headline, summary, entries);
    }

    private static void verifyExecutable(ContentResolver cr, Doc doc, List<VerifyEntry> out) {
        if (doc == null) {
            out.add(new VerifyEntry("CORE", "mc2.exe", "MISSING", "No existe (esperado " + human(SIZE_MC2_EXE) + ")"));
            return;
        }
        if (doc.size < MIN_MC2_EXE || doc.size > MAX_MC2_EXE) {
            out.add(new VerifyEntry("CORE", "mc2.exe", "WRONG_SIZE", human(doc.size) + " (ref " + human(SIZE_MC2_EXE) + ")"));
            return;
        }
        try (ParcelFileDescriptor pfd = cr.openFileDescriptor(doc.uri, "r")) {
            if (pfd == null) {
                out.add(new VerifyEntry("CORE", "mc2.exe", "UNREADABLE", "FD nulo"));
                return;
            }
            byte[] dos = new byte[64];
            if (Os.pread(pfd.getFileDescriptor(), dos, 0, 64, 0L) != 64 || !startsWith(dos, MAGIC_MZ)) {
                out.add(new VerifyEntry("CORE", "mc2.exe", "BAD_MAGIC", "Sin firma MZ"));
                return;
            }
            long peOff = u32le(dos, 0x3C);
            if (peOff < 64L || peOff + 4L > doc.size) {
                out.add(new VerifyEntry("CORE", "mc2.exe", "TRUNCATED", "e_lfanew fuera de rango"));
                return;
            }
            byte[] pe = new byte[4];
            if (Os.pread(pfd.getFileDescriptor(), pe, 0, 4, peOff) != 4
                    || pe[0] != 'P' || pe[1] != 'E' || pe[2] != 0 || pe[3] != 0) {
                out.add(new VerifyEntry("CORE", "mc2.exe", "BAD_MAGIC", "Sin firma PE\\0\\0"));
                return;
            }
            out.add(new VerifyEntry("CORE", "mc2.exe", "OK", "MZ+PE OK · " + human(doc.size)));
        } catch (Throwable t) {
            out.add(new VerifyEntry("CORE", "mc2.exe", "UNREADABLE", t.getMessage()));
        }
    }

    private static void verifyArchive(Context ctx, ContentResolver cr, Doc doc, String cat, String name,
                                      long minSz, long maxSz, long refSz, boolean allowZip,
                                      List<VerifyEntry> out) {
        if (doc == null) {
            out.add(new VerifyEntry(cat, name, "MISSING", "No existe (ref " + human(refSz) + ")"));
            return;
        }
        long sz = doc.size > 0L ? doc.size : statSize(ctx, doc.uri);
        if (sz < minSz || sz > maxSz) {
            out.add(new VerifyEntry(cat, name, "WRONG_SIZE", human(sz) + " (ref " + human(refSz) + ")"));
            return;
        }
        try (ParcelFileDescriptor pfd = cr.openFileDescriptor(doc.uri, "r")) {
            if (pfd == null) {
                out.add(new VerifyEntry(cat, name, "UNREADABLE", "FD nulo"));
                return;
            }
            byte[] hdr = new byte[16];
            if (Os.pread(pfd.getFileDescriptor(), hdr, 0, 16, 0L) != 16) {
                out.add(new VerifyEntry(cat, name, "UNREADABLE", "No se pudo leer cabecera"));
                return;
            }
            if (startsWith(hdr, MAGIC_DAVE_LOWER) || startsWith(hdr, MAGIC_DAVE_UPPER)) {
                if (checkDaveBounds(hdr, sz)) {
                    out.add(new VerifyEntry(cat, name, "OK",
                            new String(hdr, 0, 4) + " · " + u32le(hdr, 4) + " entradas · " + human(sz)));
                } else {
                    out.add(new VerifyEntry(cat, name, "TRUNCATED",
                            "Indice DAVE excede tamano (" + human(sz) + ")"));
                }
                return;
            }
            if (allowZip && isValidZipEocdNoComment(ctx, doc.uri, sz)) {
                out.add(new VerifyEntry(cat, name, "OK", "ZIP (EOCD sin comentario) · " + human(sz)));
                return;
            }
            out.add(new VerifyEntry(cat, name, "BAD_MAGIC", "Cabecera invalida (" + hex(new byte[]{hdr[0], hdr[1], hdr[2], hdr[3]}) + ")"));
        } catch (Throwable t) {
            out.add(new VerifyEntry(cat, name, "UNREADABLE", t.getMessage()));
        }
    }

    private static String checkDaveUri(ContentResolver cr, Doc doc) {
        if (doc.size < 16L) return "TRUNCATED";
        try (ParcelFileDescriptor pfd = cr.openFileDescriptor(doc.uri, "r")) {
            if (pfd == null) return "UNREADABLE";
            byte[] hdr = new byte[16];
            if (Os.pread(pfd.getFileDescriptor(), hdr, 0, 16, 0L) != 16) return "UNREADABLE";
            if (!startsWith(hdr, MAGIC_DAVE_LOWER) && !startsWith(hdr, MAGIC_DAVE_UPPER)) return "BAD_MAGIC";
            return checkDaveBounds(hdr, doc.size) ? "OK" : "TRUNCATED";
        } catch (Throwable ignored) {
            return "UNREADABLE";
        }
    }

    private static String checkBikUri(ContentResolver cr, Doc doc) {
        if (doc.size < 16L) return "TRUNCATED";
        try (ParcelFileDescriptor pfd = cr.openFileDescriptor(doc.uri, "r")) {
            if (pfd == null) return "UNREADABLE";
            byte[] hdr = new byte[8];
            if (Os.pread(pfd.getFileDescriptor(), hdr, 0, 8, 0L) != 8) return "UNREADABLE";
            if (!startsWith(hdr, MAGIC_BIKI)) return "BAD_MAGIC";
            long declared = u32le(hdr, 4) + 8L;
            if (declared <= 8L || declared > doc.size) return "TRUNCATED";
            return "OK";
        } catch (Throwable ignored) {
            return "UNREADABLE";
        }
    }

    private static String checkRiffUri(ContentResolver cr, Doc doc, byte[] form) {
        if (doc.size < 12L) return "TRUNCATED";
        try (ParcelFileDescriptor pfd = cr.openFileDescriptor(doc.uri, "r")) {
            if (pfd == null) return "UNREADABLE";
            byte[] hdr = new byte[12];
            if (Os.pread(pfd.getFileDescriptor(), hdr, 0, 12, 0L) != 12) return "UNREADABLE";
            if (!startsWith(hdr, MAGIC_RIFF)) return "BAD_MAGIC";
            for (int i = 0; i < 4; i++) {
                if (hdr[8 + i] != form[i]) return "BAD_MAGIC";
            }
            return "OK";
        } catch (Throwable ignored) {
            return "UNREADABLE";
        }
    }

    private static long getFreeBytes(Context ctx) {
        try {
            File target = privateDir(ctx);
            if (!target.exists()) target = ctx.getFilesDir();
            StatFs sf = new StatFs(target.getAbsolutePath());
            return sf.getAvailableBytes();
        } catch (Throwable ignored) {
            return 0L;
        }
    }

    private static long getNofileSoftLimit() {
        try {
            java.io.File f = new File("/proc/self/limits");
            if (!f.isFile()) return -1L;
            try (java.io.BufferedReader br = new java.io.BufferedReader(new java.io.FileReader(f))) {
                String line;
                while ((line = br.readLine()) != null) {
                    if (line.startsWith("Max open files")) {
                        String[] parts = line.substring("Max open files".length()).trim().split("\\s+");
                        if (parts.length > 0) return Long.parseLong(parts[0]);
                    }
                }
            }
        } catch (Throwable ignored) {
        }
        return -1L;
    }

    private static long statSize(Context c, Uri uri) {
        try (ParcelFileDescriptor pfd = c.getContentResolver().openFileDescriptor(uri, "r")) {
            return pfd == null ? 0L : pfd.getStatSize();
        } catch (Exception e) {
            return 0L;
        }
    }

    // ------------------------------------------------------------- descriptores

    public static final class RegisterResult {
        public final int files;
        public final long bytes;
        public final String error;

        RegisterResult(int files, long bytes, String error) {
            this.files = files;
            this.bytes = bytes;
            this.error = error;
        }

        public boolean ok() {
            return error == null;
        }
    }

    public interface Progress {
        void onProgress(String name, int done, int total);
    }

    /** Registra en el motor C un fd por cada documento del arbol elegido. */
    public static RegisterResult registerAll(Context c, Uri tree, Progress progress) {
        return registerAll(c, tree, null, progress);
    }

    public static RegisterResult registerAll(Context c, Uri tree, ScanSession session) {
        return registerAll(c, tree, session, null);
    }

    public static RegisterResult registerAll(Context c, Uri tree, ScanSession session, Progress progress) {
        if (!Native.LOADED) return new RegisterResult(0, 0L, "Runtime nativo no cargado");
        Native.clearDataFds();
        ScanSession active = (session != null && tree.equals(session.tree)) ? session : createScanSession(c, tree);
        List<Doc> docs = active.docs;
        int done = 0;
        int rejected = 0;
        long bytes = 0L;
        StringBuilder failures = new StringBuilder();
        for (Doc d : docs) {
            try (ParcelFileDescriptor pfd =
                         c.getContentResolver().openFileDescriptor(d.uri, "r")) {
                if (pfd == null) {
                    rejected++;
                    if (failures.length() < 600) failures.append(d.relativePath).append(" (fd nulo); ");
                    continue;
                }
                long size = d.size > 0L ? d.size : pfd.getStatSize();
                Native.registerDataFdEx(d.relativePath.toLowerCase(Locale.US),
                        pfd.getFd(), size, false);
                done++;
                bytes += size;
                if (progress != null) {
                    progress.onProgress(d.relativePath, done, docs.size());
                }
            } catch (Exception e) {
                rejected++;
                if (failures.length() < 600) {
                    failures.append(d.relativePath).append(" (")
                            .append(e.getMessage()).append("); ");
                }
                PortDebug.error("DATA", "ARCHIVO RECHAZADO: " + d.relativePath
                        + " · " + e.getMessage());
            }
        }
        int nativeCount = Native.dataFdCount();
        PortDebug.data("SAF: " + done + " abiertos · " + human(bytes)
                + " · rechazados=" + rejected + " · fdCount=" + nativeCount
                + " · total del arbol=" + docs.size());
        if (done == 0) return new RegisterResult(0, 0L, "No se pudo abrir ningun archivo");
        if (rejected > 0) {
            return new RegisterResult(done, bytes,
                    "No se pudieron abrir " + rejected + " de " + docs.size()
                            + " archivos: " + failures);
        }
        if (nativeCount != done) {
            return new RegisterResult(done, bytes,
                    "El motor registro " + nativeCount + " de " + done
                            + " descriptores: hay archivos que el juego no podra leer");
        }
        ModManager.registerActiveMods(c, tree);
        return new RegisterResult(done, bytes, null);
    }

    /** Abre mc2.exe por SAF para Native.boot(fd, size). */
    public static ParcelFileDescriptor openExecutable(Context c, Uri tree) throws IOException {
        return openExecutable(c, tree, null);
    }

    public static ParcelFileDescriptor openExecutable(Context c, Uri tree, ScanSession session) throws IOException {
        Doc exe = (session != null && tree.equals(session.tree)) ? session.find("mc2.exe") : null;
        if (exe != null) {
            ParcelFileDescriptor pfd = c.getContentResolver().openFileDescriptor(exe.uri, "r");
            if (pfd == null) throw new IOException("mc2.exe no se pudo abrir por SAF");
            return pfd;
        }
        List<Doc> docs = enumerate(c, tree);
        for (Doc d : docs) {
            if (d.relativePath.equalsIgnoreCase("mc2.exe")) {
                ParcelFileDescriptor pfd =
                        c.getContentResolver().openFileDescriptor(d.uri, "r");
                if (pfd == null) throw new IOException("mc2.exe no se pudo abrir por SAF");
                return pfd;
            }
        }
        throw new IOException("mc2.exe no encontrado en la carpeta seleccionada");
    }

    // ------------------------------------------------------------- utilidades

    public static String human(long bytes) {
        if (bytes < 1024L) return bytes + " B";
        if (bytes < 1024L * 1024L) return String.format(Locale.US, "%.1f KB", bytes / 1024.0);
        if (bytes < 1024L * 1024L * 1024L) {
            return String.format(Locale.US, "%.1f MB", bytes / (1024.0 * 1024.0));
        }
        return String.format(Locale.US, "%.2f GB", bytes / (1024.0 * 1024.0 * 1024.0));
    }

    private static String hex(byte[] b) {
        StringBuilder sb = new StringBuilder();
        for (byte v : b) sb.append(String.format(Locale.US, "%02X", v & 0xFF));
        return sb.toString();
    }
}
