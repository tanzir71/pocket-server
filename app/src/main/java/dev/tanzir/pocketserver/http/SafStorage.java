package dev.tanzir.pocketserver.http;

import android.content.ContentResolver;
import android.content.Context;
import android.database.Cursor;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.media.MediaMetadataRetriever;
import android.net.Uri;
import android.os.Build;
import android.os.CancellationSignal;
import android.os.ParcelFileDescriptor;
import android.os.StatFs;
import android.provider.DocumentsContract;
import android.util.Size;

import java.io.ByteArrayOutputStream;
import java.io.FileInputStream;
import java.io.FileNotFoundException;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Android SAF implementation of ShareStorage using DocumentsContract directly (no DocumentFile.listFiles/findFile).
 * Maintains a 2,000-entry LRU cache of path -> docId, invalidated on writes in that folder.
 */
public final class SafStorage implements ShareStorage {
    private static final String[] PROJECTION = {
            DocumentsContract.Document.COLUMN_DOCUMENT_ID,
            DocumentsContract.Document.COLUMN_DISPLAY_NAME,
            DocumentsContract.Document.COLUMN_MIME_TYPE,
            DocumentsContract.Document.COLUMN_SIZE,
            DocumentsContract.Document.COLUMN_LAST_MODIFIED,
            DocumentsContract.Document.COLUMN_FLAGS
    };
    private static final int CACHE_LIMIT = 2000;

    private final Context context;
    private final ContentResolver resolver;
    private final Uri treeUri;
    private final String rootDocId;
    private final String rootName;
    private final Map<String, String> pathToDocId = Collections.synchronizedMap(
            new LinkedHashMap<>(256, 0.75f, true) {
                @Override
                protected boolean removeEldestEntry(Map.Entry<String, String> eldest) {
                    return size() > CACHE_LIMIT;
                }
            });

    public SafStorage(Context context, Uri treeUri, String rootName) {
        this.context = context.getApplicationContext();
        this.resolver = this.context.getContentResolver();
        this.treeUri = treeUri;
        this.rootDocId = DocumentsContract.getTreeDocumentId(treeUri);
        this.rootName = rootName == null ? "" : rootName;
        this.pathToDocId.put("/", rootDocId);
    }

    private String resolveDocId(String normalizedPath) throws IOException {
        String key = normalizeKey(normalizedPath);
        if ("/".equals(key)) return rootDocId;
        String cached = pathToDocId.get(key);
        if (cached != null) return cached;

        List<String> segments = ShareStorage.parseAndValidatePath(key);
        String currentDocId = rootDocId;
        StringBuilder currentPath = new StringBuilder();
        for (String seg : segments) {
            currentPath.append('/').append(seg);
            String stepKey = currentPath.toString();
            String hit = pathToDocId.get(stepKey);
            if (hit != null) {
                currentDocId = hit;
                continue;
            }
            String childId = findChildDocId(currentDocId, seg);
            if (childId == null) return null;
            pathToDocId.put(stepKey, childId);
            currentDocId = childId;
        }
        return currentDocId;
    }

    private String findChildDocId(String parentDocId, String displayName) {
        Uri childrenUri = DocumentsContract.buildChildDocumentsUriUsingTree(treeUri, parentDocId);
        try (Cursor c = resolver.query(childrenUri, new String[]{
                DocumentsContract.Document.COLUMN_DOCUMENT_ID,
                DocumentsContract.Document.COLUMN_DISPLAY_NAME
        }, null, null, null)) {
            if (c == null) return null;
            while (c.moveToNext()) {
                String name = c.getString(1);
                if (displayName.equals(name)) {
                    return c.getString(0);
                }
            }
        } catch (Exception ignored) {
        }
        return null;
    }

    private void invalidateFolder(String folderPath) {
        String prefix = normalizeKey(folderPath);
        synchronized (pathToDocId) {
            pathToDocId.keySet().removeIf(k -> {
                if ("/".equals(k)) return false;
                if ("/".equals(prefix)) return true;
                return k.equals(prefix) || k.startsWith(prefix + "/");
            });
        }
    }

    @Override
    public Entry stat(String normalizedPath) throws IOException {
        String key = normalizeKey(normalizedPath);
        String docId = resolveDocId(key);
        if (docId == null) return null;
        Uri docUri = DocumentsContract.buildDocumentUriUsingTree(treeUri, docId);
        try (Cursor c = resolver.query(docUri, PROJECTION, null, null, null)) {
            if (c == null || !c.moveToFirst()) return null;
            String name = c.isNull(1) ? rootName : c.getString(1);
            String rawMime = c.isNull(2) ? null : c.getString(2);
            boolean isDir = DocumentsContract.Document.MIME_TYPE_DIR.equals(rawMime);
            long size = c.isNull(3) ? 0 : c.getLong(3);
            long mtime = c.isNull(4) ? 0 : c.getLong(4);
            String mime = isDir ? "inode/directory" : Mime.forFilename(name, rawMime);
            return new Entry(name, key, isDir, isDir ? 0 : size, mtime, mime, docId, -1, -1);
        } catch (SecurityException e) {
            throw new IOException("Folder access was revoked", e);
        }
    }

    @Override
    public List<Entry> list(String normalizedDirPath) throws IOException {
        String key = normalizeKey(normalizedDirPath);
        String dirDocId = resolveDocId(key);
        if (dirDocId == null) {
            throw new FileNotFoundException("Directory not found: " + key);
        }
        Uri childrenUri = DocumentsContract.buildChildDocumentsUriUsingTree(treeUri, dirDocId);
        String prefix = "/".equals(key) ? "" : key;
        List<Entry> entries = new ArrayList<>();
        try (Cursor c = resolver.query(childrenUri, PROJECTION, null, null, null)) {
            if (c == null) return entries;
            while (c.moveToNext()) {
                String docId = c.getString(0);
                String name = c.getString(1);
                if (!ShareStorage.validName(name)) continue;
                String rawMime = c.isNull(2) ? null : c.getString(2);
                boolean isDir = DocumentsContract.Document.MIME_TYPE_DIR.equals(rawMime);
                long size = c.isNull(3) ? 0 : c.getLong(3);
                long mtime = c.isNull(4) ? 0 : c.getLong(4);
                String childPath = prefix + "/" + name;
                pathToDocId.put(childPath, docId);
                String mime = isDir ? "inode/directory" : Mime.forFilename(name, rawMime);
                entries.add(new Entry(name, childPath, isDir, isDir ? 0 : size, mtime, mime, docId, -1, -1));
            }
        } catch (SecurityException e) {
            throw new IOException("Folder access was revoked", e);
        }
        return entries;
    }

    @Override
    public ReadHandle openRead(String normalizedPath) throws IOException {
        String key = normalizeKey(normalizedPath);
        String docId = resolveDocId(key);
        if (docId == null) {
            throw new FileNotFoundException("File not found: " + key);
        }
        Uri docUri = DocumentsContract.buildDocumentUriUsingTree(treeUri, docId);
        ParcelFileDescriptor pfd = resolver.openFileDescriptor(docUri, "r");
        if (pfd == null) {
            throw new FileNotFoundException("Could not open file: " + key);
        }
        long statSize = pfd.getStatSize();
        boolean seekable = statSize >= 0;
        long knownSize = statSize;
        if (knownSize < 0) {
            Entry e = stat(key);
            knownSize = e != null ? e.size() : -1;
        }
        final long finalSize = knownSize;
        return new ReadHandle() {
            private FileInputStream fis;

            @Override
            public long size() {
                return finalSize;
            }

            @Override
            public boolean isSeekable() {
                return seekable;
            }

            @Override
            public InputStream streamFrom(long offset) throws IOException {
                fis = new FileInputStream(pfd.getFileDescriptor());
                if (seekable && offset > 0) {
                    FileChannel channel = fis.getChannel();
                    channel.position(offset);
                }
                return fis;
            }

            @Override
            public void close() throws IOException {
                IOException first = null;
                if (fis != null) {
                    try {
                        fis.close();
                    } catch (IOException e) {
                        first = e;
                    }
                }
                try {
                    pfd.close();
                } catch (IOException e) {
                    if (first == null) first = e;
                }
                if (first != null) throw first;
            }
        };
    }

    @Override
    public Entry create(String normalizedDirPath, String name, String mime) throws IOException {
        if (!ShareStorage.validName(name)) throw new InvalidPathException("Invalid name");
        String dirKey = normalizeKey(normalizedDirPath);
        String parentDocId = resolveDocId(dirKey);
        if (parentDocId == null) throw new FileNotFoundException("Parent folder not found");
        Uri parentUri = DocumentsContract.buildDocumentUriUsingTree(treeUri, parentDocId);
        String resolvedMime = (mime == null || mime.isEmpty()) ? Mime.forFilename(name) : mime;
        Uri created = DocumentsContract.createDocument(resolver, parentUri, resolvedMime, name);
        if (created == null) {
            throw new IOException("Could not create document: " + name);
        }
        String createdId = DocumentsContract.getDocumentId(created);
        String childPath = ("/".equals(dirKey) ? "" : dirKey) + "/" + name;
        invalidateFolder(dirKey);
        pathToDocId.put(childPath, createdId);
        return new Entry(name, childPath, false, 0, System.currentTimeMillis(), resolvedMime, createdId, -1, -1);
    }

    @Override
    public WriteHandle openWrite(String normalizedPath, long offset) throws IOException {
        String key = normalizeKey(normalizedPath);
        String docId = resolveDocId(key);
        if (docId == null) throw new FileNotFoundException("Target document not found: " + key);
        Uri docUri = DocumentsContract.buildDocumentUriUsingTree(treeUri, docId);
        try {
            ParcelFileDescriptor pfd = resolver.openFileDescriptor(docUri, "rw");
            if (pfd != null) {
                FileOutputStream fos = new FileOutputStream(pfd.getFileDescriptor());
                FileChannel channel = fos.getChannel();
                channel.position(offset);
                return new WriteHandle() {
                    @Override
                    public void write(byte[] buffer, int off, int len) throws IOException {
                        ByteBuffer bb = ByteBuffer.wrap(buffer, off, len);
                        while (bb.hasRemaining()) {
                            channel.write(bb);
                        }
                    }

                    @Override
                    public void flush() throws IOException {
                        fos.flush();
                    }

                    @Override
                    public void close() throws IOException {
                        IOException first = null;
                        try {
                            fos.close();
                        } catch (IOException e) {
                            first = e;
                        }
                        try {
                            pfd.close();
                        } catch (IOException e) {
                            if (first == null) first = e;
                        }
                        if (first != null) throw first;
                    }
                };
            }
        } catch (Exception ignored) {
            // Fall back to append mode when provider refuses "rw"
        }
        Entry current = stat(key);
        long currentSize = current != null ? current.size() : 0;
        if (offset != currentSize) {
            throw new IOException("Storage provider does not support random write at offset " + offset);
        }
        OutputStream out = resolver.openOutputStream(docUri, "wa");
        if (out == null) throw new IOException("Could not open document for append: " + key);
        return ShareStorage.outputStreamWriteHandle(out);
    }

    @Override
    public Entry mkdir(String normalizedDirPath, String name) throws IOException {
        if (!ShareStorage.validName(name)) throw new InvalidPathException("Invalid folder name");
        String dirKey = normalizeKey(normalizedDirPath);
        String parentDocId = resolveDocId(dirKey);
        if (parentDocId == null) throw new FileNotFoundException("Parent folder not found");
        String existing = findChildDocId(parentDocId, name);
        String childPath = ("/".equals(dirKey) ? "" : dirKey) + "/" + name;
        if (existing != null) {
            pathToDocId.put(childPath, existing);
            return new Entry(name, childPath, true, 0, System.currentTimeMillis(), "inode/directory", existing, -1, -1);
        }
        Uri parentUri = DocumentsContract.buildDocumentUriUsingTree(treeUri, parentDocId);
        Uri created = DocumentsContract.createDocument(resolver, parentUri, DocumentsContract.Document.MIME_TYPE_DIR, name);
        if (created == null) throw new IOException("Could not create folder: " + name);
        String createdId = DocumentsContract.getDocumentId(created);
        invalidateFolder(dirKey);
        pathToDocId.put(childPath, createdId);
        return new Entry(name, childPath, true, 0, System.currentTimeMillis(), "inode/directory", createdId, -1, -1);
    }

    @Override
    public Entry rename(String normalizedPath, String newName) throws IOException {
        if (!ShareStorage.validName(newName)) throw new InvalidPathException("Invalid new name");
        String key = normalizeKey(normalizedPath);
        if ("/".equals(key)) throw new InvalidPathException("Cannot rename root");
        String docId = resolveDocId(key);
        if (docId == null) throw new FileNotFoundException("Not found: " + key);
        Uri docUri = DocumentsContract.buildDocumentUriUsingTree(treeUri, docId);
        Uri renamed = DocumentsContract.renameDocument(resolver, docUri, newName);
        if (renamed == null) throw new IOException("Rename failed");
        String parentDir = parentOf(key);
        invalidateFolder(parentDir);
        String newPath = ("/".equals(parentDir) ? "" : parentDir) + "/" + newName;
        String newDocId = DocumentsContract.getDocumentId(renamed);
        pathToDocId.put(newPath, newDocId);
        Entry updated = stat(newPath);
        return updated != null ? updated : new Entry(newName, newPath, false, 0, System.currentTimeMillis(), Mime.forFilename(newName), newDocId, -1, -1);
    }

    @Override
    public boolean delete(String normalizedPath) throws IOException {
        String key = normalizeKey(normalizedPath);
        if ("/".equals(key)) return false;
        String docId = resolveDocId(key);
        if (docId == null) return false;
        Uri docUri = DocumentsContract.buildDocumentUriUsingTree(treeUri, docId);
        boolean deleted = DocumentsContract.deleteDocument(resolver, docUri);
        if (deleted) {
            invalidateFolder(parentOf(key));
        }
        return deleted;
    }

    @Override
    public String uniqueName(String normalizedDirPath, String desiredName) throws IOException {
        if (!ShareStorage.validName(desiredName)) throw new InvalidPathException("Invalid name");
        List<Entry> children = list(normalizedDirPath);
        Set<String> names = new HashSet<>(children.size() * 2);
        for (Entry e : children) {
            names.add(e.name());
        }
        if (!names.contains(desiredName)) return desiredName;
        String[] parts = ShareStorage.splitNameAndExtension(desiredName);
        for (int i = 2; i < 100_000; i++) {
            String candidate = parts[0] + " (" + i + ")" + parts[1];
            if (!names.contains(candidate)) return candidate;
        }
        throw new IOException("Could not allocate unique name for " + desiredName);
    }

    @Override
    public byte[] thumbnail(String normalizedPath, int sizePx) throws IOException {
        String key = normalizeKey(normalizedPath);
        Entry entry = stat(key);
        if (entry == null || entry.isDir() || entry.docId() == null) return null;
        Uri docUri = DocumentsContract.buildDocumentUriUsingTree(treeUri, entry.docId());
        Bitmap bitmap = null;
        try {
            if (Build.VERSION.SDK_INT >= 29) {
                CancellationSignal signal = new CancellationSignal();
                try {
                    bitmap = resolver.loadThumbnail(docUri, new Size(sizePx, sizePx), signal);
                } catch (Exception ignored) {
                }
            }
            if (bitmap == null && Mime.isImage(entry.mime())) {
                bitmap = decodeScaledBitmap(docUri, sizePx);
            } else if (bitmap == null && Mime.isVideo(entry.mime())) {
                bitmap = extractVideoFrame(docUri, sizePx);
            }
            if (bitmap == null) return null;
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            bitmap.compress(Bitmap.CompressFormat.JPEG, 80, out);
            return out.toByteArray();
        } finally {
            if (bitmap != null && !bitmap.isRecycled()) {
                bitmap.recycle();
            }
        }
    }

    private Bitmap decodeScaledBitmap(Uri docUri, int sizePx) throws IOException {
        BitmapFactory.Options bounds = new BitmapFactory.Options();
        bounds.inJustDecodeBounds = true;
        try (InputStream is = resolver.openInputStream(docUri)) {
            if (is == null) return null;
            BitmapFactory.decodeStream(is, null, bounds);
        }
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null;
        int sample = 1;
        while ((bounds.outWidth / (sample * 2)) >= sizePx && (bounds.outHeight / (sample * 2)) >= sizePx) {
            sample *= 2;
        }
        BitmapFactory.Options opts = new BitmapFactory.Options();
        opts.inSampleSize = sample;
        try (InputStream is = resolver.openInputStream(docUri)) {
            if (is == null) return null;
            return BitmapFactory.decodeStream(is, null, opts);
        }
    }

    private Bitmap extractVideoFrame(Uri docUri, int sizePx) {
        MediaMetadataRetriever retriever = new MediaMetadataRetriever();
        try {
            retriever.setDataSource(context, docUri);
            Bitmap frame = retriever.getFrameAtTime(1_000_000L, MediaMetadataRetriever.OPTION_CLOSEST_SYNC);
            if (frame == null) frame = retriever.getFrameAtTime(0L);
            if (frame == null) return null;
            int w = frame.getWidth();
            int h = frame.getHeight();
            if (w <= sizePx && h <= sizePx) return frame;
            float scale = Math.min((float) sizePx / w, (float) sizePx / h);
            Bitmap scaled = Bitmap.createScaledBitmap(frame, Math.max(1, Math.round(w * scale)),
                    Math.max(1, Math.round(h * scale)), true);
            if (scaled != frame) frame.recycle();
            return scaled;
        } catch (Exception ignored) {
            return null;
        } finally {
            try {
                retriever.release();
            } catch (Exception ignored) {
            }
        }
    }

    @Override
    public long usableSpaceBytes() {
        try {
            StatFs statFs = new StatFs(context.getFilesDir().getAbsolutePath());
            return statFs.getAvailableBytes();
        } catch (Exception ignored) {
            return Long.MAX_VALUE;
        }
    }

    private static String normalizeKey(String path) {
        if (path == null || path.isEmpty() || "/".equals(path)) return "/";
        String p = path.endsWith("/") && path.length() > 1 ? path.substring(0, path.length() - 1) : path;
        return p.startsWith("/") ? p : "/" + p;
    }

    private static String parentOf(String path) {
        int idx = path.lastIndexOf('/');
        return idx <= 0 ? "/" : path.substring(0, idx);
    }
}
