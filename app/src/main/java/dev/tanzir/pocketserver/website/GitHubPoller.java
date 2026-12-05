package dev.tanzir.pocketserver.website;

import dev.tanzir.pocketserver.http.MiniJson;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Polls a GitHub repository branch for new commits and imports the configured subfolder
 * into a new website release.
 */
public final class GitHubPoller {

    public record HttpResponse(int status, byte[] body) {}

    public interface HttpFetcher {
        HttpResponse get(String url, Map<String, String> headers) throws IOException;
    }

    public record PollResult(boolean updated, String sha, ReleaseManager.ReleaseMeta release, boolean published) {}

    private final HttpFetcher fetcher;

    public GitHubPoller() {
        this(GitHubPoller::defaultGet);
    }

    public GitHubPoller(HttpFetcher fetcher) {
        this.fetcher = fetcher;
    }

    public PollResult poll(
            String repo,
            String branch,
            String folder,
            String optionalToken,
            String lastKnownSha,
            ReleaseManager releaseManager,
            boolean autoPublish,
            int keepCount
    ) throws IOException {
        if (repo == null || !repo.contains("/")) {
            throw new IOException("GitHub repo must be in owner/repo format");
        }
        String cleanRepo = repo.trim().replaceAll("^https?://github\\.com/", "").replaceAll("^/+|/+$", "");
        String cleanBranch = (branch == null || branch.isBlank()) ? "main" : branch.trim();

        Map<String, String> headers = new LinkedHashMap<>();
        headers.put("Accept", "application/vnd.github+json");
        headers.put("User-Agent", "PocketServer/2.0");
        if (optionalToken != null && !optionalToken.isBlank()) {
            headers.put("Authorization", "Bearer " + optionalToken.trim());
        }

        String commitUrl = "https://api.github.com/repos/" + cleanRepo + "/commits/" + cleanBranch;
        HttpResponse commitResp = fetcher.get(commitUrl, headers);
        if (commitResp.status() < 200 || commitResp.status() >= 300) {
            throw new IOException("GitHub commit check failed (" + commitResp.status() + ")");
        }
        Map<String, Object> commitJson = MiniJson.parseObject(new String(commitResp.body(), StandardCharsets.UTF_8));
        String sha = MiniJson.optString(commitJson, "sha", "");
        if (sha.isEmpty()) {
            throw new IOException("GitHub commit response missing sha");
        }
        if (sha.equals(lastKnownSha)) {
            return new PollResult(false, sha, null, false);
        }

        String zipUrl = "https://api.github.com/repos/" + cleanRepo + "/zipball/" + sha;
        HttpResponse zipResp = fetcher.get(zipUrl, headers);
        if (zipResp.status() < 200 || zipResp.status() >= 300) {
            throw new IOException("GitHub zipball download failed (" + zipResp.status() + ")");
        }

        String sha7 = sha.length() >= 7 ? sha.substring(0, 7) : sha;
        String detail = cleanBranch + " " + sha7;
        ReleaseManager.ReleaseMeta meta = releaseManager.importZip(
                new ByteArrayInputStream(zipResp.body()),
                "github",
                detail,
                folder,
                ReleaseManager.MAX_FILES_PER_RELEASE,
                ReleaseManager.MAX_BYTES_PER_RELEASE
        );

        if (autoPublish) {
            releaseManager.publish(meta.n(), keepCount);
        }
        return new PollResult(true, sha, meta, autoPublish);
    }

    private static HttpResponse defaultGet(String urlStr, Map<String, String> headers) throws IOException {
        HttpURLConnection conn = (HttpURLConnection) new URL(urlStr).openConnection();
        conn.setRequestMethod("GET");
        conn.setConnectTimeout(15_000);
        conn.setReadTimeout(60_000);
        conn.setInstanceFollowRedirects(true);
        for (Map.Entry<String, String> e : headers.entrySet()) {
            conn.setRequestProperty(e.getKey(), e.getValue());
        }
        int status = conn.getResponseCode();
        InputStream in = status >= 400 ? conn.getErrorStream() : conn.getInputStream();
        byte[] body = new byte[0];
        if (in != null) {
            try (InputStream is = in) {
                ByteArrayOutputStream baos = new ByteArrayOutputStream();
                byte[] buf = new byte[16384];
                int n;
                while ((n = is.read(buf)) >= 0) baos.write(buf, 0, n);
                body = baos.toByteArray();
            }
        }
        conn.disconnect();
        return new HttpResponse(status, body);
    }
}
