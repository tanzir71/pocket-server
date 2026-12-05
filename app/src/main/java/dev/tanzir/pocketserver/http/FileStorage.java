package dev.tanzir.pocketserver.http;

import java.io.File;
import java.io.FileNotFoundException;
import java.io.IOException;
import java.io.InputStream;
import java.io.RandomAccessFile;
import java.nio.channels.FileChannel;
import java.util.ArrayList;
import java.util.List;

/**
 * java.io.File implementation of ShareStorage for JVM unit tests and Website releases.
 * Uses only API 24-safe java.io APIs (no java.nio.file).
 */
public final class FileStorage implements ShareStorage {
    private final File root;
    private final String canonicalRootPath;

    public FileStorage(File root) throws IOException {
        if (!root.exists() || !root.isDirectory()) {
            throw new IOException("Root folder does not exist: " + root);
        }
        this.root = root.getCanonicalFile();
        this.canonicalRootPath = this.root.getPath();
    }

    public File getRoot() {
        return root;
    }

    private static boolean isSymlink(File f) throws IOException {
        File parent = f.getParentFile();
        File canonParent = parent == null ? f : new File(parent.getCanonicalFile(), f.getName());
        return !canonParent.getCanonicalFile().equals(canonParent.getAbsoluteFile());
    }

    private File resolve(String normalizedPath) throws IOException {
        if (normalizedPath == null || "/".equals(normalizedPath) || normalizedPath.isEmpty()) {
            return root;
        }
        List<String> segments = ShareStorage.parseAndValidatePath(normalizedPath);
        File current = root;
        for (String seg : segments) {
            current = new File(current, seg);
            if (current.exists() && isSymlink(current)) {
                throw new InvalidPathException("Symlinks are not allowed");
            }
        }
        File canonical = current.getCanonicalFile();
        String cPath = canonical.getPath();
        if (!cPath.equals(canonicalRootPath) && !cPath.startsWith(canonicalRootPath + File.separator)) {
            throw new InvalidPathException("Path escapes root");
        }
        return canonical;
    }

    @Override
    public Entry stat(String normalizedPath) throws IOException {
        File f;
        try {
            f = resolve(normalizedPath);
        } catch (InvalidPathException e) {
            if ("Symlinks are not allowed".equals(e.getMessage())) return null;
            throw e;
        }
        if (!f.exists()) return null;
        boolean isDir = f.isDirectory();
        String name = f.equals(root) ? root.getName() : f.getName();
        String mime = isDir ? "inode/directory" : Mime.forFilename(name);
        int childCount = -1;
        if (isDir) {
            String[] children = f.list();
            if (children != null) childCount = children.length;
        }
        return new Entry(
                name,
                normalizedPath == null || normalizedPath.isEmpty() ? "/" : normalizedPath,
                isDir,
                isDir ? 0 : f.length(),
                f.lastModified(),
                mime,
                null,
                childCount,
                -1
        );
    }

    @Override
    public List<Entry> list(String normalizedDirPath) throws IOException {
        File dir = resolve(normalizedDirPath);
        if (!dir.exists() || !dir.isDirectory()) {
            throw new FileNotFoundException("Directory not found: " + normalizedDirPath);
        }
        File[] files = dir.listFiles();
        List<Entry> result = new ArrayList<>();
        if (files == null) return result;
        String prefix = ("/".equals(normalizedDirPath) || normalizedDirPath.isEmpty())
                ? "" : (normalizedDirPath.endsWith("/")
                ? normalizedDirPath.substring(0, normalizedDirPath.length() - 1)
                : normalizedDirPath);
        boolean countChildren = files.length <= 200;
        for (File f : files) {
            if (isSymlink(f)) continue;
            String name = f.getName();
            if (!ShareStorage.validName(name)) continue;
            boolean isDir = f.isDirectory();
            int children = -1;
            if (isDir && countChildren) {
                String[] sub = f.list();
                if (sub != null) children = sub.length;
            }
            result.add(new Entry(
                    name,
                    prefix + "/" + name,
                    isDir,
                    isDir ? 0 : f.length(),
                    f.lastModified(),
                    isDir ? "inode/directory" : Mime.forFilename(name),
                    null,
                    children,
                    -1
            ));
        }
        return result;
    }

    @Override
    public ReadHandle openRead(String normalizedPath) throws IOException {
        File f = resolve(normalizedPath);
        if (!f.exists() || !f.isFile() || isSymlink(f)) {
            throw new FileNotFoundException("File not found: " + normalizedPath);
        }
        long length = f.length();
        RandomAccessFile raf = new RandomAccessFile(f, "r");
        FileChannel channel = raf.getChannel();
        return new ReadHandle() {
            @Override
            public long size() {
                return length;
            }

            @Override
            public boolean isSeekable() {
                return true;
            }

            @Override
            public InputStream streamFrom(long offset) throws IOException {
                return ShareStorage.channelInputStream(channel, offset);
            }

            @Override
            public void close() throws IOException {
                raf.close();
            }
        };
    }

    @Override
    public Entry create(String normalizedDirPath, String name, String mime) throws IOException {
        if (!ShareStorage.validName(name)) throw new InvalidPathException("Invalid name");
        File dir = resolve(normalizedDirPath);
        if (!dir.exists() || !dir.isDirectory()) {
            throw new FileNotFoundException("Parent folder not found");
        }
        File target = new File(dir, name);
        if (!target.exists() && !target.createNewFile()) {
            throw new IOException("Could not create file: " + name);
        }
        String path = ("/".equals(normalizedDirPath) ? "" : normalizedDirPath) + "/" + name;
        return new Entry(name, path, false, target.length(), target.lastModified(),
                Mime.forFilename(name, mime));
    }

    @Override
    public WriteHandle openWrite(String normalizedPath, long offset) throws IOException {
        File f = resolve(normalizedPath);
        if (!f.exists() || f.isDirectory()) {
            throw new FileNotFoundException("Target file not found: " + normalizedPath);
        }
        RandomAccessFile raf = new RandomAccessFile(f, "rw");
        raf.seek(offset);
        return new WriteHandle() {
            @Override
            public void write(byte[] buffer, int off, int len) throws IOException {
                raf.write(buffer, off, len);
            }

            @Override
            public void flush() throws IOException {
                raf.getFD().sync();
            }

            @Override
            public void close() throws IOException {
                raf.close();
            }
        };
    }

    @Override
    public Entry mkdir(String normalizedDirPath, String name) throws IOException {
        if (!ShareStorage.validName(name)) throw new InvalidPathException("Invalid folder name");
        File dir = resolve(normalizedDirPath);
        if (!dir.exists() || !dir.isDirectory()) {
            throw new FileNotFoundException("Parent folder not found");
        }
        File created = new File(dir, name);
        if (!created.exists() && !created.mkdir()) {
            throw new IOException("Could not create folder: " + name);
        }
        String path = ("/".equals(normalizedDirPath) ? "" : normalizedDirPath) + "/" + name;
        return new Entry(name, path, true, 0, created.lastModified(), "inode/directory");
    }

    @Override
    public Entry rename(String normalizedPath, String newName) throws IOException {
        if (!ShareStorage.validName(newName)) throw new InvalidPathException("Invalid new name");
        File src = resolve(normalizedPath);
        if (!src.exists() || src.equals(root)) {
            throw new FileNotFoundException("Cannot rename: " + normalizedPath);
        }
        File dst = new File(src.getParentFile(), newName);
        if (dst.exists()) {
            throw new IOException("Destination already exists: " + newName);
        }
        if (!src.renameTo(dst)) {
            throw new IOException("Rename failed");
        }
        int lastSlash = normalizedPath.lastIndexOf('/');
        String parent = lastSlash <= 0 ? "" : normalizedPath.substring(0, lastSlash);
        String newPath = parent + "/" + newName;
        boolean isDir = dst.isDirectory();
        return new Entry(newName, newPath, isDir, isDir ? 0 : dst.length(), dst.lastModified(),
                isDir ? "inode/directory" : Mime.forFilename(newName));
    }

    @Override
    public boolean delete(String normalizedPath) throws IOException {
        File target = resolve(normalizedPath);
        if (!target.exists() || target.equals(root)) return false;
        return deleteRecursive(target);
    }

    private static boolean deleteRecursive(File f) throws IOException {
        if (f.isDirectory() && !isSymlink(f)) {
            File[] children = f.listFiles();
            if (children != null) {
                for (File child : children) {
                    if (!deleteRecursive(child)) return false;
                }
            }
        }
        return f.delete();
    }

    @Override
    public String uniqueName(String normalizedDirPath, String desiredName) throws IOException {
        if (!ShareStorage.validName(desiredName)) throw new InvalidPathException("Invalid name");
        File dir = resolve(normalizedDirPath);
        if (!new File(dir, desiredName).exists()) return desiredName;
        String[] parts = ShareStorage.splitNameAndExtension(desiredName);
        for (int i = 2; i < 100_000; i++) {
            String candidate = parts[0] + " (" + i + ")" + parts[1];
            if (!new File(dir, candidate).exists()) return candidate;
        }
        throw new IOException("Could not find unique filename for " + desiredName);
    }

    @Override
    public byte[] thumbnail(String normalizedPath, int sizePx) {
        return null;
    }

    @Override
    public long usableSpaceBytes() {
        return root.getUsableSpace();
    }
}
