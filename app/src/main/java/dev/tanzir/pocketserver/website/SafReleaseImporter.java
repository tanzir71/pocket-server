package dev.tanzir.pocketserver.website;

import android.content.Context;
import android.net.Uri;

import androidx.documentfile.provider.DocumentFile;

import dev.tanzir.pocketserver.http.ShareStorage;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.util.function.IntConsumer;

/**
 * Imports website releases from Android SAF DocumentFile trees or zip Uri streams
 * into a pure-JVM ReleaseManager.
 */
public final class SafReleaseImporter {
    private SafReleaseImporter() {}

    public static ReleaseManager.ReleaseMeta importSafFolder(
            Context context,
            Uri treeUri,
            ReleaseManager manager,
            String sourceDetail,
            IntConsumer progressFiles
    ) throws IOException {
        DocumentFile root = DocumentFile.fromTreeUri(context, treeUri);
        if (root == null || !root.exists() || !root.isDirectory()) {
            throw new IOException("Selected folder is not accessible.");
        }
        int n = manager.nextReleaseNumber();
        File targetDir = manager.releaseDir(n);
        if (!targetDir.mkdirs() && !targetDir.isDirectory()) {
            throw new IOException("Could not create release folder.");
        }
        long[] stats = new long[]{0, 0}; // files, bytes
        try {
            copyDocTree(context, root, targetDir, true, stats, progressFiles);
            return manager.finalizeStagedDirectory(n, "phone-folder", sourceDetail);
        } catch (IOException e) {
            deleteRecursive(targetDir);
            throw e;
        }
    }

    public static ReleaseManager.ReleaseMeta importSafZip(
            Context context,
            Uri zipUri,
            ReleaseManager manager,
            String sourceDetail
    ) throws IOException {
        try (InputStream is = context.getContentResolver().openInputStream(zipUri)) {
            if (is == null) throw new IOException("Could not read selected .zip file.");
            return manager.importZip(is, "phone-zip", sourceDetail);
        }
    }

    private static void copyDocTree(Context context, DocumentFile srcDir, File dstDir, boolean isRoot,
                                    long[] stats, IntConsumer progressFiles) throws IOException {
        for (DocumentFile child : srcDir.listFiles()) {
            String name = child.getName();
            if (name == null || !ShareStorage.validName(name)) continue;
            if (isRoot && "_ps".equals(name)) {
                throw new IOException("Files under /_ps/ are not allowed.");
            }
            File out = new File(dstDir, name);
            if (child.isDirectory()) {
                if (!out.exists() && !out.mkdirs()) {
                    throw new IOException("Could not create folder " + name);
                }
                copyDocTree(context, child, out, false, stats, progressFiles);
            } else if (child.isFile()) {
                stats[0]++;
                if (stats[0] > ReleaseManager.MAX_FILES_PER_RELEASE) {
                    throw new IOException("Release exceeds 20,000 files limit.");
                }
                try (InputStream is = context.getContentResolver().openInputStream(child.getUri());
                     FileOutputStream fos = new FileOutputStream(out)) {
                    if (is == null) continue;
                    byte[] buf = new byte[32768];
                    int read;
                    while ((read = is.read(buf)) >= 0) {
                        stats[1] += read;
                        if (stats[1] > ReleaseManager.MAX_BYTES_PER_RELEASE) {
                            throw new IOException("Release exceeds 1 GB limit.");
                        }
                        fos.write(buf, 0, read);
                    }
                }
                if (progressFiles != null) progressFiles.accept((int) stats[0]);
            }
        }
    }

    private static void deleteRecursive(File f) {
        if (f == null || !f.exists()) return;
        if (f.isDirectory()) {
            File[] kids = f.listFiles();
            if (kids != null) for (File k : kids) deleteRecursive(k);
        }
        f.delete();
    }
}
