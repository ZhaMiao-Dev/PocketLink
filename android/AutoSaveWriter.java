package app.pocketlink;

import android.content.ContentResolver;
import android.content.ContentValues;
import android.content.Context;
import android.database.Cursor;
import android.net.Uri;
import android.os.Build;
import android.os.Environment;
import android.provider.DocumentsContract;
import android.provider.MediaStore;

import java.io.IOException;
import java.io.OutputStream;
import java.text.SimpleDateFormat;
import java.util.Arrays;
import java.util.Date;
import java.util.HashSet;
import java.util.Locale;
import java.util.Set;

/**
 * Writes one received item to public storage: MediaStore Downloads (Android 10+) with IS_PENDING,
 * or a user-picked SAF tree via a temporary document that is renamed only after a complete write.
 * Never overwrites an existing name.
 */
final class AutoSaveWriter {

    static final String PUBLIC_SUBDIR = "随传";
    private static final String TMP_SUFFIX = ".pltmp";
    private static final int MAX_NAME_CHARS = 120;

    private static final Set<String> EXECUTABLE_EXT = new HashSet<>(Arrays.asList(
            "apk", "apks", "xapk", "apkm", "aab", "dex", "so", "jar", "exe", "msi", "msix", "appx",
            "bat", "cmd", "com", "scr", "pif", "cpl", "ps1", "psm1", "vbs", "vbe", "js", "jse", "wsf",
            "wsh", "hta", "lnk", "reg", "sh", "bash", "run", "bin", "elf", "deb", "rpm", "dmg", "pkg",
            "app", "command", "html", "htm", "xhtml", "svg", "mht", "mhtml"));

    interface Body {
        void write(OutputStream out) throws IOException;
    }

    interface TempSink {
        void onTemp(Uri tmp);
    }

    private AutoSaveWriter() {
    }

    static boolean isExecutable(String name) {
        String ext = extensionOf(name);
        return ext != null && EXECUTABLE_EXT.contains(ext);
    }

    static String mimeFor(String name, String kind) {
        if (isExecutable(name)) {
            return "application/octet-stream";
        }
        String mime = TransferItem.guessMimeType(name, kind);
        if (mime == null || mime.contains("*")) {
            return "application/octet-stream";
        }
        return mime;
    }

    /** Builds a safe display name: no separators, control or bidi chars, no leading dots, bounded length. */
    static String safeName(TransferItem item) {
        String stamp = new SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US)
                .format(new Date(item.time > 0 ? item.time : System.currentTimeMillis()));
        String fallback = (item.isText() ? "随传文字_" : item.isImage() ? "随传图片_" : "随传文件_") + stamp;
        String raw = item.name == null ? "" : item.name;
        StringBuilder sb = new StringBuilder(raw.length());
        for (int i = 0; i < raw.length(); i++) {
            char ch = raw.charAt(i);
            boolean bad = ch < 0x20 || ch == 0x7f || "\\/:*?\"<>|".indexOf(ch) >= 0
                    || (ch >= 0x202a && ch <= 0x202e) || (ch >= 0x2066 && ch <= 0x2069)
                    || ch == 0x200e || ch == 0x200f || ch == 0xfeff;
            sb.append(bad ? '_' : ch);
        }
        String name = sb.toString().trim();
        while (name.startsWith(".")) {
            name = name.substring(1);
        }
        while (name.endsWith(".") || name.endsWith(" ")) {
            name = name.substring(0, name.length() - 1);
        }
        if (name.isEmpty() || name.replace("_", "").trim().isEmpty()) {
            name = fallback;
        }
        if (name.toLowerCase(Locale.US).endsWith(TMP_SUFFIX)) {
            name = name + "_";
        }
        if (item.isText() && extensionOf(name) == null) {
            name = name + ".txt";
        }
        if (name.length() > MAX_NAME_CHARS) {
            String ext = extensionOf(name);
            String tail = (ext != null && ext.length() <= 16) ? "." + ext : "";
            name = name.substring(0, MAX_NAME_CHARS - tail.length()).trim() + tail;
        }
        return name;
    }

    static String extensionOf(String name) {
        if (name == null) {
            return null;
        }
        int dot = name.lastIndexOf('.');
        if (dot <= 0 || dot + 1 >= name.length()) {
            return null;
        }
        return name.substring(dot + 1).toLowerCase(Locale.US).trim();
    }

    private static String candidate(String name, int i) {
        if (i == 0) {
            return name;
        }
        int dot = name.lastIndexOf('.');
        if (dot <= 0) {
            return name + " (" + i + ")";
        }
        return name.substring(0, dot) + " (" + i + ")" + name.substring(dot);
    }

    /** Saves and returns the final public Uri. tree == null means default MediaStore location (Android 10+). */
    static Uri save(Context ctx, Uri tree, String name, String mime, Body body, TempSink sink) throws IOException {
        if (tree != null) {
            return saveToTree(ctx, tree, name, body, sink);
        }
        if (Build.VERSION.SDK_INT < 29) {
            throw new IOException("需要选择保存文件夹");
        }
        return saveToDownloads(ctx, name, mime, body, sink);
    }

    private static Uri saveToDownloads(Context ctx, String name, String mime, Body body, TempSink sink)
            throws IOException {
        ContentResolver cr = ctx.getContentResolver();
        Uri coll = MediaStore.Downloads.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY);
        String rel = Environment.DIRECTORY_DOWNLOADS + "/" + PUBLIC_SUBDIR + "/";
        String unique = null;
        for (int i = 0; i < 1000 && unique == null; i++) {
            String c = candidate(name, i);
            if (!existsInDownloads(cr, coll, rel, c)) {
                unique = c;
            }
        }
        if (unique == null) {
            throw new IOException("同名文件过多");
        }
        ContentValues v = new ContentValues();
        v.put(MediaStore.MediaColumns.DISPLAY_NAME, unique);
        v.put(MediaStore.MediaColumns.MIME_TYPE, mime);
        v.put(MediaStore.MediaColumns.RELATIVE_PATH, rel);
        v.put(MediaStore.MediaColumns.IS_PENDING, 1);
        Uri uri = cr.insert(coll, v);
        if (uri == null) {
            throw new IOException("无法在下载目录创建文件");
        }
        boolean ok = false;
        try {
            if (sink != null) {
                sink.onTemp(uri);
            }
            try (OutputStream os = cr.openOutputStream(uri, "w")) {
                if (os == null) {
                    throw new IOException("无法写入下载目录");
                }
                body.write(os);
            }
            ContentValues done = new ContentValues();
            done.put(MediaStore.MediaColumns.IS_PENDING, 0);
            if (cr.update(uri, done, null, null) <= 0) {
                throw new IOException("无法公开已保存的文件");
            }
            ok = true;
            return uri;
        } finally {
            if (!ok) {
                deleteQuietly(ctx, uri);
            }
        }
    }

    private static boolean existsInDownloads(ContentResolver cr, Uri coll, String rel, String name) {
        String sel = MediaStore.MediaColumns.DISPLAY_NAME + "=? AND "
                + MediaStore.MediaColumns.RELATIVE_PATH + "=?";
        try (Cursor c = cr.query(coll, new String[]{MediaStore.MediaColumns._ID}, sel,
                new String[]{name, rel}, null)) {
            return c != null && c.getCount() > 0;
        } catch (RuntimeException e) {
            return false;
        }
    }

    private static Uri saveToTree(Context ctx, Uri tree, String name, Body body, TempSink sink) throws IOException {
        ContentResolver cr = ctx.getContentResolver();
        String treeDoc = DocumentsContract.getTreeDocumentId(tree);
        Uri parent = DocumentsContract.buildDocumentUriUsingTree(tree, treeDoc);
        Set<String> names = listNames(cr, tree, treeDoc);
        String unique = null;
        for (int i = 0; i < 1000 && unique == null; i++) {
            String c = candidate(name, i);
            if (!names.contains(c.toLowerCase(Locale.ROOT))) {
                unique = c;
            }
        }
        if (unique == null) {
            throw new IOException("同名文件过多");
        }
        Uri tmp = DocumentsContract.createDocument(cr, parent, "application/octet-stream", unique + TMP_SUFFIX);
        if (tmp == null) {
            throw new IOException("无法在所选文件夹创建文件");
        }
        Uri current = tmp;
        boolean ok = false;
        try {
            if (sink != null) {
                sink.onTemp(tmp);
            }
            try (OutputStream os = cr.openOutputStream(tmp, "w")) {
                if (os == null) {
                    throw new IOException("无法写入所选文件夹");
                }
                body.write(os);
            }
            Uri renamed = DocumentsContract.renameDocument(cr, tmp, unique);
            if (renamed == null) throw new IOException("文件夹不支持重命名");
            current = renamed;
            ok = true;
            return current;
        } finally {
            if (!ok) {
                deleteQuietly(ctx, current);
            }
        }
    }

    private static Set<String> listNames(ContentResolver cr, Uri tree, String treeDoc) {
        Set<String> out = new HashSet<>();
        Uri children = DocumentsContract.buildChildDocumentsUriUsingTree(tree, treeDoc);
        try (Cursor c = cr.query(children, new String[]{DocumentsContract.Document.COLUMN_DISPLAY_NAME},
                null, null, null)) {
            if (c != null) {
                while (c.moveToNext()) {
                    String n = c.getString(0);
                    if (n != null) {
                        out.add(n.toLowerCase(Locale.ROOT));
                    }
                }
            }
        } catch (RuntimeException ignored) {
            // Provider may reject listing; creation will still avoid overwrite by auto-renaming.
        }
        return out;
    }

    // If the app stopped between publishing a file and recording its URI, keep the finished file.
    static void removeIfUnfinished(Context ctx, Uri uri) {
        try {
            boolean doc = DocumentsContract.isDocumentUri(ctx, uri);
            String field = doc ? DocumentsContract.Document.COLUMN_DISPLAY_NAME : MediaStore.MediaColumns.IS_PENDING;
            boolean partial;
            try (Cursor c = ctx.getContentResolver().query(uri, new String[]{field}, null, null, null)) {
                if (c == null || !c.moveToFirst() || c.isNull(0)) return;
                partial = doc ? c.getString(0).endsWith(TMP_SUFFIX) : c.getInt(0) == 1;
            }
            if (partial) deleteQuietly(ctx, uri);
        } catch (RuntimeException unavailable) {
            // When the provider cannot report the state, leave the file alone.
        }
    }

    /** Deletes a temporary/partial item; never called for completed saved files. */
    static void deleteQuietly(Context ctx, Uri uri) {
        if (uri == null) {
            return;
        }
        try {
            if (DocumentsContract.isDocumentUri(ctx, uri)) {
                DocumentsContract.deleteDocument(ctx.getContentResolver(), uri);
            } else {
                ctx.getContentResolver().delete(uri, null, null);
            }
        } catch (Exception ignored) {
            // Best effort; MediaStore also expires stale pending items.
        }
    }
}
