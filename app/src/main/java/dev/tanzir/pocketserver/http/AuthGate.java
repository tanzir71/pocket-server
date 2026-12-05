package dev.tanzir.pocketserver.http;

import dev.tanzir.pocketserver.data.PasswordHasher;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Base64;
import java.util.Deque;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.LongSupplier;

/**
 * Handles visitor sessions, sign-in, Basic fallback, guest links, rate limiting, and CSRF.
 */
public final class AuthGate {
    public static final long SESSION_TTL_MS = 30L * 24 * 60 * 60 * 1000; // 30 days
    public static final int MAX_SESSIONS = 500;
    public static final int MAX_FAILURES_PER_MINUTE = 10;
    public static final long RATE_WINDOW_MS = 60_000L;
    public static final long BLOCK_DURATION_MS = 15L * 60_000L;

    public static final class Session {
        public final String tokenHash;
        public final String shareId;
        public final long created;
        public final long expires;
        public final String guestLinkId;
        public final boolean uploadOnly;
        public final String csrf;
        public final boolean viaBasic;

        public Session(String tokenHash, String shareId, long created, long expires,
                       String guestLinkId, boolean uploadOnly, String csrf, boolean viaBasic) {
            this.tokenHash = tokenHash;
            this.shareId = shareId;
            this.created = created;
            this.expires = expires;
            this.guestLinkId = guestLinkId;
            this.uploadOnly = uploadOnly;
            this.csrf = csrf;
            this.viaBasic = viaBasic;
        }
    }

    public interface Listener {
        void onBlocked(String maskedIp, Request request);
        void onGuestLinkUsed(String guestLinkId, String label, Request request);
        void onGuestLinkDownload(String guestLinkId);
        ShareDescriptor.GuestLinkRecord findGuestLinkByHash(String tokenHash);
    }

    private final ShareDescriptor share;
    private final File sessionFile;
    private final LongSupplier clock;
    private final int pbkdf2Iterations;
    private final LinkedHashMap<String, Session> sessions = new LinkedHashMap<>();
    private final Map<String, RateState> rateStates = new ConcurrentHashMap<>();
    private final Map<String, Integer> liveGuestDownloads = new ConcurrentHashMap<>();
    private volatile Listener listener;

    private static final class RateState {
        final Deque<Long> failures = new ArrayDeque<>();
        long blockedUntil = 0;
    }

    public AuthGate(ShareDescriptor share, File sessionsDir) {
        this(share, sessionsDir, System::currentTimeMillis, PasswordHasher.DEFAULT_ITERATIONS);
    }

    public AuthGate(ShareDescriptor share, File sessionsDir, LongSupplier clock, int pbkdf2Iterations) {
        this.share = share;
        this.clock = clock;
        this.pbkdf2Iterations = pbkdf2Iterations;
        this.sessionFile = sessionsDir == null ? null : new File(sessionsDir, share.id + ".json");
        loadSessions();
    }

    public void setListener(Listener listener) {
        this.listener = listener;
    }

    public String cookieName() {
        return "ps_" + share.shareId8();
    }

    public boolean isBlocked(String clientIp) {
        RateState st = rateStates.get(clientIp);
        if (st == null) return false;
        synchronized (st) {
            return clock.getAsLong() < st.blockedUntil;
        }
    }

    public boolean recordFailure(String clientIp, Request request) {
        RateState st = rateStates.computeIfAbsent(clientIp, ignored -> new RateState());
        long now = clock.getAsLong();
        boolean newlyBlocked = false;
        synchronized (st) {
            while (!st.failures.isEmpty() && now - st.failures.peekFirst() > RATE_WINDOW_MS) {
                st.failures.removeFirst();
            }
            st.failures.addLast(now);
            if (st.failures.size() >= MAX_FAILURES_PER_MINUTE) {
                st.blockedUntil = now + BLOCK_DURATION_MS;
                st.failures.clear();
                newlyBlocked = true;
            }
        }
        if (newlyBlocked && listener != null) {
            listener.onBlocked(Request.maskIp(clientIp), request);
        }
        return newlyBlocked;
    }

    public Session authenticate(Request request) {
        long now = clock.getAsLong();
        // 1. Cookie session
        String cookieVal = request.cookie(cookieName());
        if (cookieVal != null && !cookieVal.isEmpty()) {
            String hash = PasswordHasher.sha256Base64Url(cookieVal);
            Session found;
            synchronized (sessions) {
                found = sessions.get(hash);
                if (found != null && found.expires <= now) {
                    sessions.remove(hash);
                    saveSessionsLocked();
                    found = null;
                }
            }
            if (found != null) {
                if (found.guestLinkId != null && !isGuestLinkStillValid(found.guestLinkId, now)) {
                    revokeSession(hash);
                    return null;
                }
                return found;
            }
        }

        // 2. Basic auth fallback (for curl, wget, WebDAV)
        String authHeader = request.header("Authorization");
        if (authHeader != null && authHeader.regionMatches(true, 0, "Basic ", 0, 6)) {
            if (isBlocked(request.clientIp)) {
                return null;
            }
            String candidate = extractBasicPassword(authHeader.substring(6).trim());
            if (candidate != null && verifySharePassword(candidate)) {
                return new Session("", share.id, now, now + SESSION_TTL_MS, null, false,
                        PasswordHasher.randomTokenBase64Url(16), true);
            } else {
                recordFailure(request.clientIp, request);
                return null;
            }
        }

        // 3. If share has no password, allow an anonymous session (with ephemeral CSRF cookie if needed)
        if (!share.passwordEnabled) {
            return new Session("", share.id, now, now + SESSION_TTL_MS, null, false,
                    "open-" + share.shareId8(), false);
        }
        return null;
    }

    public Response handleLoginPost(Request request, Pages pages) throws IOException {
        if (isBlocked(request.clientIp)) {
            return pages.renderSignIn(share, "/", "Too many tries from this network. Try again in 15 minutes.", true)
                    .header("Retry-After", "900");
        }
        byte[] bodyBytes;
        try {
            bodyBytes = request.readBodyBytes(16 * 1024);
        } catch (Request.BodyTooLargeException e) {
            return pages.renderError(share, 413, "413", "That request was too large.");
        }
        Map<String, String> form = Request.parseFormUrlEncoded(new String(bodyBytes, StandardCharsets.UTF_8));
        String password = form.getOrDefault("password", "");
        String next = Pages.sanitizeNext(form.get("next"));

        if (!share.passwordEnabled || verifySharePassword(password)) {
            String rawToken = createSession(null, false);
            return Response.redirect(303, next)
                    .addHeader("Set-Cookie", buildSetCookie(rawToken, request.isHttps, 2592000))
                    .header("Cache-Control", "no-store");
        }

        boolean blocked = recordFailure(request.clientIp, request);
        if (blocked) {
            return pages.renderSignIn(share, next, "Too many tries from this network. Try again in 15 minutes.", true)
                    .header("Retry-After", "900");
        }
        return pages.renderSignIn(share, next, "That password doesn't match. Check the pass and try again.", false);
    }

    public Response handleLogout(Request request) {
        String cookieVal = request.cookie(cookieName());
        if (cookieVal != null && !cookieVal.isEmpty()) {
            revokeSession(PasswordHasher.sha256Base64Url(cookieVal));
        }
        return Response.redirect(303, "/")
                .addHeader("Set-Cookie", buildSetCookie("", request.isHttps, 0))
                .header("Cache-Control", "no-store");
    }

    public void recordGuestDownload(String guestLinkId) {
        if (guestLinkId == null || guestLinkId.isEmpty()) return;
        liveGuestDownloads.merge(guestLinkId, 1, Integer::sum);
        if (listener != null) listener.onGuestLinkDownload(guestLinkId);
    }

    private int totalDownloadsFor(ShareDescriptor.GuestLinkRecord rec) {
        return rec.downloads() + liveGuestDownloads.getOrDefault(rec.id(), 0);
    }

    public Response handleGuestLink(String rawToken, Request request, Pages pages) {
        if (isBlocked(request.clientIp)) {
            return pages.renderStandardError(share, 429).header("Retry-After", "900");
        }
        if (rawToken == null || rawToken.isEmpty()) {
            recordFailure(request.clientIp, request);
            return pages.renderEnded(share);
        }
        String tokenHash = PasswordHasher.sha256Base64Url(rawToken);
        ShareDescriptor.GuestLinkRecord link = findGuestLink(tokenHash);
        long now = clock.getAsLong();
        if (link == null) {
            recordFailure(request.clientIp, request);
            return pages.renderEnded(share);
        }
        if (link.revoked()
                || (link.expiresAt() != null && link.expiresAt() > 0 && now >= link.expiresAt())
                || (link.maxDownloads() != null && link.maxDownloads() > 0 && totalDownloadsFor(link) >= link.maxDownloads())) {
            return pages.renderEnded(share);
        }
        String sessionToken = createSession(link.id(), link.uploadOnly());
        if (listener != null) {
            listener.onGuestLinkUsed(link.id(), link.label(), request);
        }
        return Response.redirect(303, "/")
                .addHeader("Set-Cookie", buildSetCookie(sessionToken, request.isHttps, 2592000))
                .header("Cache-Control", "no-store");
    }

    public boolean verifyCsrf(Request request, Session session) {
        if (session == null) return false;
        // Origin check: if Origin header is present, it must match Host
        String origin = request.header("Origin");
        if (origin != null && !origin.isEmpty()) {
            String host = request.header("Host");
            if (host == null || !originMatchesHost(origin, host)) {
                return false;
            }
        }
        // Basic auth clients (curl/WebDAV) do not use browser cookies, so CSRF header is not required
        if (session.viaBasic) return true;
        String token = request.header("X-PS-CSRF");
        return token != null && !token.isEmpty() && token.equals(session.csrf);
    }

    public boolean verifySharePassword(String candidate) {
        if (!share.passwordEnabled) return true;
        return PasswordHasher.verify(candidate, share.passwordSalt, share.passwordHash, pbkdf2Iterations);
    }

    public String createSession(String guestLinkId, boolean uploadOnly) {
        long now = clock.getAsLong();
        String rawToken = PasswordHasher.randomTokenBase64Url(32);
        String tokenHash = PasswordHasher.sha256Base64Url(rawToken);
        String csrf = PasswordHasher.randomTokenBase64Url(24);
        Session session = new Session(tokenHash, share.id, now, now + SESSION_TTL_MS,
                guestLinkId, uploadOnly, csrf, false);
        synchronized (sessions) {
            sessions.put(tokenHash, session);
            while (sessions.size() > MAX_SESSIONS) {
                Iterator<String> it = sessions.keySet().iterator();
                if (it.hasNext()) {
                    it.next();
                    it.remove();
                }
            }
            saveSessionsLocked();
        }
        return rawToken;
    }

    public void cleanupExpired() {
        long now = clock.getAsLong();
        synchronized (sessions) {
            boolean changed = sessions.values().removeIf(s -> s.expires <= now);
            if (changed) saveSessionsLocked();
        }
    }

    private void revokeSession(String tokenHash) {
        synchronized (sessions) {
            if (sessions.remove(tokenHash) != null) {
                saveSessionsLocked();
            }
        }
    }

    private ShareDescriptor.GuestLinkRecord findGuestLink(String tokenHash) {
        if (listener != null) {
            ShareDescriptor.GuestLinkRecord dynamic = listener.findGuestLinkByHash(tokenHash);
            if (dynamic != null) return dynamic;
        }
        for (ShareDescriptor.GuestLinkRecord rec : share.guestLinks) {
            if (tokenHash.equals(rec.tokenHash())) return rec;
        }
        return null;
    }

    private boolean isGuestLinkStillValid(String guestLinkId, long now) {
        for (ShareDescriptor.GuestLinkRecord rec : share.guestLinks) {
            if (guestLinkId.equals(rec.id())) {
                if (rec.revoked()) return false;
                if (rec.expiresAt() != null && rec.expiresAt() > 0 && now >= rec.expiresAt()) return false;
                if (rec.maxDownloads() != null && rec.maxDownloads() > 0 && totalDownloadsFor(rec) >= rec.maxDownloads()) return false;
                return true;
            }
        }
        return listener != null;
    }

    private String buildSetCookie(String value, boolean secure, int maxAgeSeconds) {
        StringBuilder sb = new StringBuilder();
        sb.append(cookieName()).append('=').append(value)
                .append("; HttpOnly; SameSite=Lax; Path=/; Max-Age=").append(maxAgeSeconds);
        if (secure) sb.append("; Secure");
        return sb.toString();
    }

    private static String extractBasicPassword(String b64) {
        try {
            String decoded = new String(Base64.getDecoder().decode(b64), StandardCharsets.UTF_8);
            int colon = decoded.indexOf(':');
            return colon < 0 ? null : decoded.substring(colon + 1);
        } catch (IllegalArgumentException e) {
            return null;
        }
    }

    private static boolean originMatchesHost(String origin, String host) {
        String lower = origin.trim().toLowerCase(Locale.ROOT);
        if (lower.startsWith("https://")) lower = lower.substring(8);
        else if (lower.startsWith("http://")) lower = lower.substring(7);
        else return false;
        int slash = lower.indexOf('/');
        if (slash >= 0) lower = lower.substring(0, slash);
        return lower.equals(host.trim().toLowerCase(Locale.ROOT));
    }

    @SuppressWarnings("unchecked")
    private void loadSessions() {
        if (sessionFile == null || !sessionFile.exists()) return;
        try {
            String content = readFileUtf8(sessionFile);
            List<Object> arr = MiniJson.parseArray(content);
            long now = clock.getAsLong();
            synchronized (sessions) {
                for (Object item : arr) {
                    if (!(item instanceof Map<?, ?> raw)) continue;
                    Map<String, Object> m = (Map<String, Object>) raw;
                    String hash = MiniJson.optString(m, "tokenHash", "");
                    long expires = MiniJson.optLong(m, "expires", 0);
                    if (hash.isEmpty() || expires <= now) continue;
                    sessions.put(hash, new Session(
                            hash,
                            MiniJson.optString(m, "shareId", share.id),
                            MiniJson.optLong(m, "created", now),
                            expires,
                            MiniJson.optString(m, "guestLinkId", null),
                            MiniJson.optBoolean(m, "uploadOnly", false),
                            MiniJson.optString(m, "csrf", ""),
                            false
                    ));
                }
            }
        } catch (Exception ignored) {
        }
    }

    private void saveSessionsLocked() {
        if (sessionFile == null) return;
        try {
            File parent = sessionFile.getParentFile();
            if (parent != null && !parent.exists()) parent.mkdirs();
            List<Map<String, Object>> out = new ArrayList<>(sessions.size());
            for (Session s : sessions.values()) {
                Map<String, Object> m = new LinkedHashMap<>();
                m.put("tokenHash", s.tokenHash);
                m.put("shareId", s.shareId);
                m.put("created", s.created);
                m.put("expires", s.expires);
                if (s.guestLinkId != null) m.put("guestLinkId", s.guestLinkId);
                m.put("uploadOnly", s.uploadOnly);
                m.put("csrf", s.csrf);
                out.add(m);
            }
            File tmp = new File(sessionFile.getParentFile(), sessionFile.getName() + ".tmp");
            try (FileOutputStream fos = new FileOutputStream(tmp)) {
                fos.write(MiniJson.stringify(out).getBytes(StandardCharsets.UTF_8));
                fos.getFD().sync();
            }
            if (!tmp.renameTo(sessionFile)) {
                try (FileOutputStream fos = new FileOutputStream(sessionFile)) {
                    fos.write(MiniJson.stringify(out).getBytes(StandardCharsets.UTF_8));
                    fos.getFD().sync();
                }
                tmp.delete();
            }
        } catch (IOException ignored) {
        }
    }

    private static String readFileUtf8(File file) throws IOException {
        try (FileInputStream fis = new FileInputStream(file)) {
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            byte[] buf = new byte[4096];
            int n;
            while ((n = fis.read(buf)) >= 0) {
                out.write(buf, 0, n);
            }
            return new String(out.toByteArray(), StandardCharsets.UTF_8);
        }
    }
}
