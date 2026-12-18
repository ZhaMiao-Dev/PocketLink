package app.pocketlink;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.ActivityNotFoundException;
import android.content.ClipData;
import android.content.ContentResolver;
import android.content.ContentValues;
import android.content.Context;
import android.content.Intent;
import android.database.Cursor;
import android.net.Uri;
import android.os.Build;
import android.os.Environment;
import android.provider.DocumentsContract;
import android.provider.MediaStore;
import android.provider.OpenableColumns;
import android.widget.Toast;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * Lists and manages files in the home folder (MediaStore Download/随传 or the picked SAF tree),
 * and opens files: in-app viewers for image / PDF / text, otherwise a system app with read-only grant.
 */
final class LocalFiles {

    static final int TYPE_ALL = 0;
    static final int TYPE_IMAGE = 1;
    static final int TYPE_DOC = 2;
    static final int TYPE_TEXT = 3;
    static final int TYPE_OTHER = 4;

    static final long TEXT_VIEW_LIMIT = 1024L * 1024L;

    private static final Set<String> TEXT_EXT = new HashSet<>(Arrays.asList(
            "txt", "md", "markdown", "json", "xml", "csv", "tsv", "log", "ini", "cfg", "conf", "properties",
            "yaml", "yml", "toml", "java", "kt", "kts", "gradle", "py", "js", "mjs", "ts", "tsx", "jsx",
            "cs", "c", "cc", "cpp", "cxx", "h", "hpp", "go", "rs", "rb", "php", "swift", "m", "lua",
            "html", "htm", "css", "scss", "less", "sql", "sh", "bash", "bat", "cmd", "ps1", "vue", "srt",
            "env", "gitignore"));
    private static final Set<String> IMAGE_EXT = new HashSet<>(Arrays.asList(
            "jpg", "jpeg", "png", "gif", "webp", "bmp", "heic", "heif"));
    private static final Set<String> DOC_EXT = new HashSet<>(Arrays.asList(
            "pdf", "doc", "docx", "xls", "xlsx", "ppt", "pptx", "odt", "ods", "odp", "rtf", "wps", "et", "dps",
            "epub", "pages", "numbers", "key"));

    static final class Entry {
        final Uri uri;
        final String name;
        final long size;
        final long modified;
        final String mime;

        Entry(Uri uri, String name, long size, long modified, String mime) {
            this.uri = uri;
            this.name = name == null ? "" : name;
            this.size = size;
            this.modified = modified;
            this.mime = mime;
        }
    }

    private LocalFiles() {
    }

    // ------------------------------------------------------------------ classification

    static int typeOf(String name) {
        String ext = AutoSaveWriter.extensionOf(name);
        if (ext == null) return TYPE_OTHER;
        if (IMAGE_EXT.contains(ext)) return TYPE_IMAGE;
        if (DOC_EXT.contains(ext)) return TYPE_DOC;
        if (TEXT_EXT.contains(ext)) return TYPE_TEXT;
        return TYPE_OTHER;
    }

    static boolean isPdf(String name) {
        return "pdf".equals(AutoSaveWriter.extensionOf(name));
    }

    static boolean isTextLike(String name) {
        String ext = AutoSaveWriter.extensionOf(name);
        return ext != null && TEXT_EXT.contains(ext);
    }

    static boolean isImage(String name) {
        String ext = AutoSaveWriter.extensionOf(name);
        return ext != null && IMAGE_EXT.contains(ext);
    }

    // ------------------------------------------------------------------ listing (call off main thread)

    static List<Entry> list(Context ctx) {
        List<Entry> out = new ArrayList<>();
        Uri tree = AutoSave.homeTree(ctx);
        try {
            if (tree != null) {
                listTree(ctx.getContentResolver(), tree, out);
            } else if (AutoSave.homeAvailable(ctx) && Build.VERSION.SDK_INT >= 29) {
                listDownloads(ctx.getContentResolver(), out);
            }
        } catch (RuntimeException ignored) {
            // provider unavailable: show what we have
        }
        Collections.sort(out, (a, b) -> Long.compare(b.modified, a.modified));
        return out;
    }

    private static void listDownloads(ContentResolver cr, List<Entry> out) {
        Uri coll = MediaStore.Downloads.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY);
        String rel = Environment.DIRECTORY_DOWNLOADS + "/" + AutoSaveWriter.PUBLIC_SUBDIR;
        String sel = "(" + MediaStore.MediaColumns.RELATIVE_PATH + "=? OR "
                + MediaStore.MediaColumns.RELATIVE_PATH + "=?) AND "
                + MediaStore.MediaColumns.IS_PENDING + "=0";
        String[] proj = {MediaStore.MediaColumns._ID, MediaStore.MediaColumns.DISPLAY_NAME,
                MediaStore.MediaColumns.SIZE, MediaStore.MediaColumns.DATE_MODIFIED,
                MediaStore.MediaColumns.MIME_TYPE};
        try (Cursor c = cr.query(coll, proj, sel, new String[]{rel + "/", rel}, null)) {
            if (c == null) return;
            while (c.moveToNext()) {
                long id = c.getLong(0);
                String name = c.getString(1);
                if (name == null || name.endsWith(".pltmp")) continue;
                out.add(new Entry(android.content.ContentUris.withAppendedId(coll, id), name,
                        c.isNull(2) ? -1L : c.getLong(2), c.isNull(3) ? 0L : c.getLong(3) * 1000L,
                        c.getString(4)));
            }
        }
    }

    private static void listTree(ContentResolver cr, Uri tree, List<Entry> out) {
        String treeDoc = DocumentsContract.getTreeDocumentId(tree);
        Uri children = DocumentsContract.buildChildDocumentsUriUsingTree(tree, treeDoc);
        String[] proj = {DocumentsContract.Document.COLUMN_DOCUMENT_ID,
                DocumentsContract.Document.COLUMN_DISPLAY_NAME, DocumentsContract.Document.COLUMN_SIZE,
                DocumentsContract.Document.COLUMN_LAST_MODIFIED, DocumentsContract.Document.COLUMN_MIME_TYPE};
        try (Cursor c = cr.query(children, proj, null, null, null)) {
            if (c == null) return;
            while (c.moveToNext()) {
                String mime = c.getString(4);
                String name = c.getString(1);
                if (DocumentsContract.Document.MIME_TYPE_DIR.equals(mime)) continue;
                if (name == null || name.endsWith(".pltmp")) continue;
                out.add(new Entry(DocumentsContract.buildDocumentUriUsingTree(tree, c.getString(0)), name,
                        c.isNull(2) ? -1L : c.getLong(2), c.isNull(3) ? 0L : c.getLong(3), mime));
            }
        }
    }

    /** Reads display name / size of any content Uri. */
    static Entry describe(Context ctx, Uri uri) {
        String name = null;
        long size = -1L;
        try (Cursor c = ctx.getContentResolver().query(uri,
                new String[]{OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE}, null, null, null)) {
            if (c != null && c.moveToFirst()) {
                if (!c.isNull(0)) name = c.getString(0);
                if (!c.isNull(1)) size = c.getLong(1);
            }
        } catch (RuntimeException ignored) {
        }
        return new Entry(uri, name == null ? "文件" : name, size, 0L, null);
    }

    // ------------------------------------------------------------------ management (call off main thread)

    static boolean delete(Context ctx, Uri uri) {
        if (uri == null) return false;
        try {
            if (DocumentsContract.isDocumentUri(ctx, uri)) {
                return DocumentsContract.deleteDocument(ctx.getContentResolver(), uri);
            }
            return ctx.getContentResolver().delete(uri, null, null) > 0;
        } catch (Exception e) {
            return false;
        }
    }

    /** Returns the (possibly new) Uri after rename, or null on failure. */
    static Uri rename(Context ctx, Uri uri, String newName) {
        String safe = sanitize(newName);
        if (uri == null || safe == null) return null;
        try {
            if (DocumentsContract.isDocumentUri(ctx, uri) && !"media".equals(uri.getAuthority())) {
                return DocumentsContract.renameDocument(ctx.getContentResolver(), uri, safe);
            }
            ContentValues v = new ContentValues();
            v.put(MediaStore.MediaColumns.DISPLAY_NAME, safe);
            return ctx.getContentResolver().update(uri, v, null, null) > 0 ? uri : null;
        } catch (Exception e) {
            return null;
        }
    }

    /** Same rules as auto-save names; returns null when unusable. */
    static String sanitize(String name) {
        if (name == null) return null;
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < name.length(); i++) {
            char ch = name.charAt(i);
            boolean bad = ch < 0x20 || ch == 0x7f || "\\/:*?\"<>|".indexOf(ch) >= 0
                    || (ch >= 0x202a && ch <= 0x202e) || (ch >= 0x2066 && ch <= 0x2069)
                    || ch == 0x200e || ch == 0x200f || ch == 0xfeff;
            sb.append(bad ? '_' : ch);
        }
        String s = sb.toString().trim();
        while (s.startsWith(".")) s = s.substring(1);
        while (s.endsWith(".") || s.endsWith(" ")) s = s.substring(0, s.length() - 1);
        if (s.isEmpty() || s.length() > 120 || s.toLowerCase(Locale.US).endsWith(".pltmp")) return null;
        return s;
    }

    /** Reads at most {@code max} bytes as UTF-8; truncated[0] tells whether the file was longer. */
    static String readText(Context ctx, Uri uri, long max, boolean[] truncated) throws IOException {
        try (InputStream in = ctx.getContentResolver().openInputStream(uri)) {
            if (in == null) throw new IOException("无法读取文件");
            ByteArrayOutputStream bos = new ByteArrayOutputStream();
            byte[] buf = new byte[16384];
            long total = 0;
            int n;
            while ((n = in.read(buf)) > 0) {
                int take = (int) Math.min(n, max - total);
                bos.write(buf, 0, take);
                total += take;
                if (total >= max) {
                    if (truncated != null) truncated[0] = in.read() >= 0 || take < n;
                    break;
                }
            }
            return PreviewText.decode(bos.toByteArray(), truncated != null && truncated[0]);
        }
    }

    // ------------------------------------------------------------------ open / share

    static String mimeOf(String name, String kind, String hint) {
        if (AutoSaveWriter.isExecutable(name)) return "application/octet-stream";
        if (hint != null && !hint.isEmpty() && !hint.contains("*") && !"application/octet-stream".equals(hint)) {
            return hint;
        }
        return AutoSaveWriter.mimeFor(name, kind == null ? TransferItem.KIND_FILE : kind);
    }

    /** Opens with a system app, read-only. chooser=true forces the picker ("用其他应用打开"). */
    static boolean openExternal(Activity a, Uri uri, String name, String kind, boolean chooser) {
        if (uri == null) return false;
        if (AutoSaveWriter.isExecutable(name)) {
            new AlertDialog.Builder(a, UiKit.dialogTheme(a))
                    .setTitle("安全提示")
                    .setMessage("「" + name + "」是可执行或脚本类文件，随传不会直接打开或运行它。"
                            + "如确认来源可信，请在系统文件管理中自行处理。")
                    .setPositiveButton("知道了", null)
                    .show();
            return false;
        }
        Intent view = new Intent(Intent.ACTION_VIEW);
        view.setDataAndType(uri, mimeOf(name, kind, null));
        view.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
        view.setClipData(ClipData.newRawUri(name, uri));
        try {
            if (chooser) {
                a.startActivity(Intent.createChooser(view, "用其他应用打开"));
            } else {
                try {
                    a.startActivity(view);
                } catch (ActivityNotFoundException e) {
                    Intent any = new Intent(Intent.ACTION_VIEW);
                    any.setDataAndType(uri, "*/*");
                    any.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
                    a.startActivity(Intent.createChooser(any, "打开方式"));
                }
            }
            return true;
        } catch (ActivityNotFoundException | SecurityException e) {
            Toast.makeText(a, "没有可打开此文件的应用", Toast.LENGTH_SHORT).show();
            return false;
        }
    }

    static void share(Activity a, Uri uri, String name, String kind) {
        if (uri == null) return;
        Intent send = new Intent(Intent.ACTION_SEND);
        send.setType(mimeOf(name, kind, null));
        send.putExtra(Intent.EXTRA_STREAM, uri);
        send.setClipData(ClipData.newRawUri(name, uri));
        send.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
        try {
            a.startActivity(Intent.createChooser(send, "分享"));
        } catch (ActivityNotFoundException | SecurityException e) {
            Toast.makeText(a, "没有可分享的应用", Toast.LENGTH_SHORT).show();
        }
    }

    /** Opens in-app for image / PDF / text, otherwise a system app. */
    static void preview(Activity a, Uri uri, String name, String kind, long size, Actions actions) {
        if (uri == null) return;
        if (isPdf(name)) {
            PdfViewerDialog.show(a, uri, name, actions);
        } else if (isTextLike(name) || TransferItem.KIND_TEXT.equals(kind)) {
            TextFileViewer.show(a, uri, name, actions);
        } else if (isImage(name) || TransferItem.KIND_IMAGE.equals(kind)) {
            ImageFileViewer.show(a, uri, name, size, actions);
        } else {
            openExternal(a, uri, name, kind, false);
        }
    }

    /** Optional actions offered by the viewers (may be null). */
    interface Actions {
        void onDelete(Uri uri);
    }

    /** Extended viewer actions supporting an in-place context menu (used by chat stream previews). */
    interface MenuActions extends Actions {
        void onMore(Runnable dismissViewer);
    }
}
