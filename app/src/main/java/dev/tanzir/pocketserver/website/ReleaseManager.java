package dev.tanzir.pocketserver.website;

import dev.tanzir.pocketserver.http.Mime;
import dev.tanzir.pocketserver.http.MiniJson;
import dev.tanzir.pocketserver.http.ShareStorage;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;

/**
 * Manages immutable website releases under filesDir/sites/<shareId>/releases/<n>/
 * with atomic site.json publication, rollback, SHA-256 diffing, zip import, and retention.
 */
public final class ReleaseManager {
    public static final int MAX_FILES_PER_RELEASE = 20_000;
    public static final long MAX_BYTES_PER_RELEASE = 1024L * 1024L * 1024L; // 1 GB
    public static final long LARGE_VIDEO_BYTES = 50L * 1024L * 1024L;

    public record ReleaseMeta(
            int n,
            long createdAt,
            String source,
            String sourceDetail,
            int files,
            long bytes,
            Map<String, String> sha256Index,
            boolean hasLargeVideo
    ) {}

    public record SiteManifest(int live, List<ReleaseMeta> releases) {}

    public record ReleaseDiff(List<String> changed, List<String> added, List<String> removed) {
        public List<String> allChangedOrRemoved() {
            List<String> all = new ArrayList<>();
            all.addAll(changed);
            all.addAll(added);
            all.addAll(removed);
            return all;
        }
    }

    private final File siteDir;
    private final File releasesDir;
    private final File manifestFile;
    private volatile boolean simulateCrashBeforeRename = false;

    public ReleaseManager(File sitesRootDir, String shareId) {
        this.siteDir = new File(sitesRootDir, shareId);
        this.releasesDir = new File(siteDir, "releases");
        this.manifestFile = new File(siteDir, "site.json");
    }

    public File releaseDir(int n) {
        return new File(releasesDir, String.valueOf(n));
    }

    /** Test hook to verify atomic publish leaves the previous live release intact on crash before rename. */
    void setSimulateCrashBeforeRename(boolean simulate) {
        this.simulateCrashBeforeRename = simulate;
    }

    @SuppressWarnings("unchecked")
    public synchronized SiteManifest loadManifest() {
        if (!manifestFile.exists()) return new SiteManifest(0, List.of());
        try {
            String raw = readUtf8(manifestFile);
            Map<String, Object> root = MiniJson.parseObject(raw);
            int live = MiniJson.optInt(root, "live", 0);
            List<ReleaseMeta> list = new ArrayList<>();
            if (root.get("releases") instanceof List<?> arr) {
                for (Object item : arr) {
                    if (!(item instanceof Map<?, ?> mRaw)) continue;
                    Map<String, Object> m = (Map<String, Object>) mRaw;
                    Map<String, String> idx = new LinkedHashMap<>();
                    if (m.get("sha256Index") instanceof Map<?, ?> idxRaw) {
                        for (Map.Entry<?, ?> e : idxRaw.entrySet()) {
                            idx.put(String.valueOf(e.getKey()), String.valueOf(e.getValue()));
                        }
                    }
                    list.add(new ReleaseMeta(
                            MiniJson.optInt(m, "n", 0),
                            MiniJson.optLong(m, "createdAt", 0),
                            MiniJson.optString(m, "source", "browser"),
                            MiniJson.optString(m, "sourceDetail", ""),
                            MiniJson.optInt(m, "files", 0),
                            MiniJson.optLong(m, "bytes", 0),
                            idx,
                            MiniJson.optBoolean(m, "hasLargeVideo", false)
                    ));
                }
            }
            list.sort(Comparator.comparingInt(ReleaseMeta::n).reversed());
            return new SiteManifest(live, list);
        } catch (Exception e) {
            return new SiteManifest(0, List.of());
        }
    }

    public synchronized ReleaseMeta findRelease(int n) {
        for (ReleaseMeta r : loadManifest().releases()) {
            if (r.n() == n) return r;
        }
        return null;
    }

    public synchronized int nextReleaseNumber() {
        int max = 0;
        for (ReleaseMeta r : loadManifest().releases()) {
            if (r.n() > max) max = r.n();
        }
        if (releasesDir.isDirectory()) {
            String[] names = releasesDir.list();
            if (names != null) {
                for (String name : names) {
                    try {
                        int parsed = Integer.parseInt(name);
                        if (parsed > max) max = parsed;
                    } catch (NumberFormatException ignored) {
                    }
                }
            }
        }
        return max + 1;
    }

    public synchronized ReleaseMeta importZip(InputStream zipIn, String source, String sourceDetail,
                                              String subFolderFilter, int maxFiles, long maxBytes) throws IOException {
        int n = nextReleaseNumber();
        File targetDir = releaseDir(n);
        if (!targetDir.mkdirs() && !targetDir.isDirectory()) {
            throw new IOException("Could not create release directory");
        }

        // First pass: extract to staging temp inside releaseDir so we can unwrap a single top-level folder cleanly
        List<RawZipEntry> entries = new ArrayList<>();
        long totalBytes = 0;
        try (ZipInputStream zis = new ZipInputStream(zipIn)) {
            ZipEntry ze;
            while ((ze = zis.getNextEntry()) != null) {
                if (ze.isDirectory()) continue;
                String rawName = ze.getName().replace('\\', '/');
                if (rawName.startsWith("/") || rawName.contains("..") || rawName.contains("\0")) {
                    deleteRecursive(targetDir);
                    throw new IOException("Rejected unsafe zip entry: " + rawName);
                }
                List<String> segs = validateSegments(rawName);
                if (segs.isEmpty()) continue;

                // Read entry bytes respecting maxBytes
                ByteArrayOutputStream baos = new ByteArrayOutputStream();
                byte[] buf = new byte[16384];
                int read;
                while ((read = zis.read(buf)) >= 0) {
                    totalBytes += read;
                    if (totalBytes > maxBytes) {
                        deleteRecursive(targetDir);
                        throw new IOException("Release exceeds size limit");
                    }
                    baos.write(buf, 0, read);
                }
                entries.add(new RawZipEntry(segs, baos.toByteArray()));
                if (entries.size() > maxFiles) {
                    deleteRecursive(targetDir);
                    throw new IOException("Release exceeds file count limit");
                }
            }
        } catch (IOException e) {
            deleteRecursive(targetDir);
            throw e;
        }

        // Unwrap single top-level folder if every entry shares the same first segment
        if (!entries.isEmpty()) {
            String firstRoot = entries.get(0).segs().size() > 1 ? entries.get(0).segs().get(0) : null;
            if (firstRoot != null) {
                boolean allShare = true;
                for (RawZipEntry e : entries) {
                    if (e.segs().size() <= 1 || !firstRoot.equals(e.segs().get(0))) {
                        allShare = false;
                        break;
                    }
                }
                if (allShare) {
                    List<RawZipEntry> unwrapped = new ArrayList<>(entries.size());
                    for (RawZipEntry e : entries) {
                        unwrapped.add(new RawZipEntry(e.segs().subList(1, e.segs().size()), e.data()));
                    }
                    entries = unwrapped;
                }
            }
        }

        // Optional subfolder filter (for GitHub pull e.g. "dist", "public", "_site")
        List<String> filterSegs = parseFilterFolder(subFolderFilter);
        Map<String, String> shaIndex = new LinkedHashMap<>();
        int fileCount = 0;
        long writtenBytes = 0;
        boolean hasLargeVideo = false;

        for (RawZipEntry e : entries) {
            List<String> segs = e.segs();
            if (!filterSegs.isEmpty()) {
                if (segs.size() <= filterSegs.size()) continue;
                boolean matches = true;
                for (int i = 0; i < filterSegs.size(); i++) {
                    if (!filterSegs.get(i).equals(segs.get(i))) {
                        matches = false;
                        break;
                    }
                }
                if (!matches) continue;
                segs = segs.subList(filterSegs.size(), segs.size());
            }
            if ("_ps".equals(segs.get(0))) {
                deleteRecursive(targetDir);
                throw new IOException("Files under /_ps/ are not allowed in releases");
            }

            File outFile = targetDir;
            for (String s : segs) outFile = new File(outFile, s);
            File parent = outFile.getParentFile();
            if (parent != null && !parent.exists() && !parent.mkdirs()) {
                deleteRecursive(targetDir);
                throw new IOException("Could not create folder for " + outFile.getName());
            }
            try (FileOutputStream fos = new FileOutputStream(outFile)) {
                fos.write(e.data());
            }
            String relPath = "/" + String.join("/", segs);
            shaIndex.put(relPath, sha256Hex(e.data()));
            fileCount++;
            writtenBytes += e.data().length;
            if (e.data().length > LARGE_VIDEO_BYTES && Mime.isVideo(Mime.forFilename(outFile.getName()))) {
                hasLargeVideo = true;
            }
        }

        ReleaseMeta meta = new ReleaseMeta(n, System.currentTimeMillis(), source,
                sourceDetail == null ? "" : sourceDetail, fileCount, writtenBytes, shaIndex, hasLargeVideo);
        registerRelease(meta);
        return meta;
    }

    public synchronized ReleaseMeta importZip(InputStream zipIn, String source, String sourceDetail) throws IOException {
        return importZip(zipIn, source, sourceDetail, "/", MAX_FILES_PER_RELEASE, MAX_BYTES_PER_RELEASE);
    }

    public synchronized ReleaseMeta importDirectory(File sourceDir, String source, String sourceDetail) throws IOException {
        int n = nextReleaseNumber();
        File targetDir = releaseDir(n);
        if (!targetDir.mkdirs() && !targetDir.isDirectory()) {
            throw new IOException("Could not create release directory");
        }
        Map<String, String> shaIndex = new LinkedHashMap<>();
        long[] stats = new long[]{0, 0, 0}; // files, bytes, largeVideoFlag
        try {
            copyDirRecursive(sourceDir, targetDir, "", shaIndex, stats);
        } catch (IOException e) {
            deleteRecursive(targetDir);
            throw e;
        }
        ReleaseMeta meta = new ReleaseMeta(n, System.currentTimeMillis(), source,
                sourceDetail == null ? "" : sourceDetail, (int) stats[0], stats[1], shaIndex, stats[2] > 0);
        registerRelease(meta);
        return meta;
    }

    public synchronized ReleaseMeta finalizeStagedDirectory(int n, String source, String sourceDetail) throws IOException {
        File dir = releaseDir(n);
        if (!dir.isDirectory()) throw new IOException("Staged release not found: " + n);
        Map<String, String> shaIndex = new LinkedHashMap<>();
        long[] stats = new long[]{0, 0, 0};
        indexDirRecursive(dir, "", shaIndex, stats);
        ReleaseMeta meta = new ReleaseMeta(n, System.currentTimeMillis(), source,
                sourceDetail == null ? "" : sourceDetail, (int) stats[0], stats[1], shaIndex, stats[2] > 0);
        registerRelease(meta);
        return meta;
    }

    public synchronized ReleaseDiff diffAgainstLive(int candidateRelease) {
        SiteManifest m = loadManifest();
        ReleaseMeta live = null;
        ReleaseMeta cand = null;
        for (ReleaseMeta r : m.releases()) {
            if (r.n() == m.live()) live = r;
            if (r.n() == candidateRelease) cand = r;
        }
        if (cand == null) return new ReleaseDiff(List.of(), List.of(), List.of());
        Map<String, String> oldIdx = live != null ? live.sha256Index() : Collections.emptyMap();
        Map<String, String> newIdx = cand.sha256Index();

        List<String> changed = new ArrayList<>();
        List<String> added = new ArrayList<>();
        List<String> removed = new ArrayList<>();

        for (Map.Entry<String, String> e : newIdx.entrySet()) {
            String prev = oldIdx.get(e.getKey());
            if (prev == null) added.add(e.getKey());
            else if (!prev.equals(e.getValue())) changed.add(e.getKey());
        }
        for (String oldPath : oldIdx.keySet()) {
            if (!newIdx.containsKey(oldPath)) removed.add(oldPath);
        }
        return new ReleaseDiff(changed, added, removed);
    }

    public synchronized void publish(int releaseNumber, int keepCount) throws IOException {
        SiteManifest current = loadManifest();
        boolean exists = false;
        for (ReleaseMeta r : current.releases()) {
            if (r.n() == releaseNumber) {
                exists = true;
                break;
            }
        }
        if (!exists || !releaseDir(releaseNumber).isDirectory()) {
            throw new IOException("Release " + releaseNumber + " does not exist");
        }
        saveManifestAtomic(new SiteManifest(releaseNumber, current.releases()));
        pruneOldReleases(keepCount);
    }

    public synchronized void rollback(int targetRelease, int keepCount) throws IOException {
        publish(targetRelease, keepCount);
    }

    public synchronized void discard(int releaseNumber) throws IOException {
        SiteManifest current = loadManifest();
        if (current.live() == releaseNumber) {
            throw new IOException("Cannot discard the live release");
        }
        List<ReleaseMeta> remaining = new ArrayList<>();
        for (ReleaseMeta r : current.releases()) {
            if (r.n() != releaseNumber) remaining.add(r);
        }
        saveManifestAtomic(new SiteManifest(current.live(), remaining));
        deleteRecursive(releaseDir(releaseNumber));
    }

    public synchronized void pruneOldReleases(int keepCount) throws IOException {
        int limit = Math.max(3, Math.min(30, keepCount));
        SiteManifest m = loadManifest();
        List<ReleaseMeta> sorted = new ArrayList<>(m.releases());
        sorted.sort(Comparator.comparingInt(ReleaseMeta::n).reversed());
        if (sorted.size() <= limit) return;

        // Protect live and live-1 (the release immediately preceding live in sorted order)
        Set<Integer> protectedNums = new LinkedHashSet<>();
        protectedNums.add(m.live());
        for (int i = 0; i < sorted.size(); i++) {
            if (sorted.get(i).n() == m.live() && i + 1 < sorted.size()) {
                protectedNums.add(sorted.get(i + 1).n());
                break;
            }
        }

        List<ReleaseMeta> kept = new ArrayList<>();
        List<ReleaseMeta> toDelete = new ArrayList<>();
        for (ReleaseMeta r : sorted) {
            if (kept.size() < limit || protectedNums.contains(r.n())) {
                kept.add(r);
            } else {
                toDelete.add(r);
            }
        }
        // If adding protected items pushed size > limit, drop oldest unprotected
        while (kept.size() > limit) {
            boolean removedAny = false;
            for (int i = kept.size() - 1; i >= 0; i--) {
                if (!protectedNums.contains(kept.get(i).n())) {
                    toDelete.add(kept.remove(i));
                    removedAny = true;
                    break;
                }
            }
            if (!removedAny) break;
        }

        if (!toDelete.isEmpty()) {
            saveManifestAtomic(new SiteManifest(m.live(), kept));
            for (ReleaseMeta r : toDelete) {
                deleteRecursive(releaseDir(r.n()));
            }
        }
    }

    private void registerRelease(ReleaseMeta meta) throws IOException {
        SiteManifest current = loadManifest();
        List<ReleaseMeta> updated = new ArrayList<>();
        updated.add(meta);
        for (ReleaseMeta r : current.releases()) {
            if (r.n() != meta.n()) updated.add(r);
        }
        updated.sort(Comparator.comparingInt(ReleaseMeta::n).reversed());
        saveManifestAtomic(new SiteManifest(current.live(), updated));
    }

    private void saveManifestAtomic(SiteManifest manifest) throws IOException {
        if (!siteDir.exists() && !siteDir.mkdirs()) {
            throw new IOException("Could not create site dir");
        }
        Map<String, Object> root = new LinkedHashMap<>();
        root.put("live", manifest.live());
        List<Map<String, Object>> arr = new ArrayList<>(manifest.releases().size());
        for (ReleaseMeta r : manifest.releases()) {
            Map<String, Object> rm = new LinkedHashMap<>();
            rm.put("n", r.n());
            rm.put("createdAt", r.createdAt());
            rm.put("source", r.source());
            rm.put("sourceDetail", r.sourceDetail());
            rm.put("files", r.files());
            rm.put("bytes", r.bytes());
            rm.put("sha256Index", r.sha256Index());
            rm.put("hasLargeVideo", r.hasLargeVideo());
            arr.add(rm);
        }
        root.put("releases", arr);
        byte[] bytes = MiniJson.stringify(root).getBytes(StandardCharsets.UTF_8);

        File tmp = new File(siteDir, "site.json.tmp");
        try (FileOutputStream fos = new FileOutputStream(tmp)) {
            fos.write(bytes);
            fos.getFD().sync();
        }
        if (simulateCrashBeforeRename) {
            throw new IOException("Simulated crash before atomic rename");
        }
        if (!tmp.renameTo(manifestFile)) {
            // Windows renameTo fails if destination exists; replace safely
            File backup = new File(siteDir, "site.json.bak");
            if (backup.exists()) backup.delete();
            if (manifestFile.exists()) manifestFile.renameTo(backup);
            if (!tmp.renameTo(manifestFile)) {
                if (backup.exists()) backup.renameTo(manifestFile);
                throw new IOException("Atomic manifest rename failed");
            }
            if (backup.exists()) backup.delete();
        }
    }

    private void copyDirRecursive(File src, File dst, String prefix,
                                  Map<String, String> shaIndex, long[] stats) throws IOException {
        File[] children = src.listFiles();
        if (children == null) return;
        for (File f : children) {
            String name = f.getName();
            if (!ShareStorage.validName(name)) continue;
            if (prefix.isEmpty() && "_ps".equals(name)) {
                throw new IOException("Files under /_ps/ are not allowed");
            }
            if (isSymlink(f)) throw new IOException("Symlinks are not allowed");
            String rel = prefix + "/" + name;
            File out = new File(dst, name);
            if (f.isDirectory()) {
                out.mkdirs();
                copyDirRecursive(f, out, rel, shaIndex, stats);
            } else {
                stats[0]++;
                if (stats[0] > MAX_FILES_PER_RELEASE) throw new IOException("Too many files");
                byte[] data = readBytes(f);
                stats[1] += data.length;
                if (stats[1] > MAX_BYTES_PER_RELEASE) throw new IOException("Release exceeds 1 GB limit");
                try (FileOutputStream fos = new FileOutputStream(out)) {
                    fos.write(data);
                }
                shaIndex.put(rel, sha256Hex(data));
                if (data.length > LARGE_VIDEO_BYTES && Mime.isVideo(Mime.forFilename(name))) {
                    stats[2] = 1;
                }
            }
        }
    }

    private void indexDirRecursive(File dir, String prefix,
                                   Map<String, String> shaIndex, long[] stats) throws IOException {
        File[] children = dir.listFiles();
        if (children == null) return;
        for (File f : children) {
            String rel = prefix + "/" + f.getName();
            if (f.isDirectory()) {
                indexDirRecursive(f, rel, shaIndex, stats);
            } else {
                byte[] data = readBytes(f);
                stats[0]++;
                stats[1] += data.length;
                shaIndex.put(rel, sha256Hex(data));
                if (data.length > LARGE_VIDEO_BYTES && Mime.isVideo(Mime.forFilename(f.getName()))) {
                    stats[2] = 1;
                }
            }
        }
    }

    private static List<String> validateSegments(String rawPath) throws IOException {
        List<String> out = new ArrayList<>();
        for (String part : rawPath.split("/")) {
            if (part.isEmpty()) continue;
            if (!ShareStorage.validName(part)) throw new IOException("Invalid entry segment: " + part);
            out.add(part);
        }
        return out;
    }

    private static List<String> parseFilterFolder(String folder) {
        if (folder == null || folder.isBlank() || "/".equals(folder.trim())) return List.of();
        List<String> segs = new ArrayList<>();
        for (String p : folder.replace('\\', '/').split("/")) {
            if (!p.isEmpty()) segs.add(p);
        }
        return segs;
    }

    private static boolean isSymlink(File f) throws IOException {
        File parent = f.getParentFile();
        File canonParent = parent == null ? f : new File(parent.getCanonicalFile(), f.getName());
        return !canonParent.getCanonicalFile().equals(canonParent.getAbsoluteFile());
    }

    private static void deleteRecursive(File f) {
        if (f == null || !f.exists()) return;
        if (f.isDirectory()) {
            File[] children = f.listFiles();
            if (children != null) for (File c : children) deleteRecursive(c);
        }
        f.delete();
    }

    private static String sha256Hex(byte[] data) {
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            byte[] d = md.digest(data);
            StringBuilder sb = new StringBuilder(d.length * 2);
            for (byte b : d) sb.append(String.format("%02x", b & 0xFF));
            return sb.toString();
        } catch (Exception e) {
            return "";
        }
    }

    private static byte[] readBytes(File f) throws IOException {
        try (FileInputStream fis = new FileInputStream(f)) {
            ByteArrayOutputStream out = new ByteArrayOutputStream((int) Math.min(f.length(), 1024 * 1024));
            byte[] buf = new byte[16384];
            int n;
            while ((n = fis.read(buf)) >= 0) out.write(buf, 0, n);
            return out.toByteArray();
        }
    }

    private static String readUtf8(File f) throws IOException {
        return new String(readBytes(f), StandardCharsets.UTF_8);
    }

    private record RawZipEntry(List<String> segs, byte[] data) {}
}
