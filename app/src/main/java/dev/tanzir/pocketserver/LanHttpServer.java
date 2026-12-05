package dev.tanzir.pocketserver;

import android.content.Context;
import android.webkit.MimeTypeMap;

import androidx.documentfile.provider.DocumentFile;

import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.Closeable;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.io.UnsupportedEncodingException;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.SocketException;
import java.net.URLDecoder;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Base64;
import java.util.Collections;
import java.util.Comparator;
import java.util.Date;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.TimeZone;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

final class LanHttpServer {
    private static final int MAX_LINE_BYTES = 8192;
    private static final int MAX_HEADER_BYTES = 32768;
    private static final int SOCKET_TIMEOUT_MS = 30000;
    private static final int AUTH_FAILURE_LIMIT = 10;
    private static final long AUTH_WINDOW_MS = 60_000;
    private static final long AUTH_BLOCK_MS = 15 * 60_000;

    private final Context context;
    private final DocumentFile root;
    private final int port;
    private final byte[] expectedAuthorization;
    private final boolean uploadsAllowed;
    private final String siteName;
    private final ExecutorService clients = Executors.newFixedThreadPool(6);
    private final Map<String, AuthAttempts> authAttempts = new ConcurrentHashMap<>();
    private final AuthAttempts overflowAuthAttempts = new AuthAttempts();

    private volatile boolean running;
    private ServerSocket serverSocket;
    private Thread acceptThread;

    LanHttpServer(Context context, DocumentFile root, int port, String password,
                  boolean uploadsAllowed, String siteName) {
        this.context = context.getApplicationContext();
        this.root = root;
        this.port = port;
        this.siteName = siteName == null || siteName.isBlank() ? "Pocket Server" : siteName;
        String token = "Basic " + Base64.getEncoder().encodeToString(
                ("pocket:" + password).getBytes(StandardCharsets.UTF_8));
        this.expectedAuthorization = token.getBytes(StandardCharsets.US_ASCII);
        this.uploadsAllowed = uploadsAllowed;
    }

    synchronized void start() throws IOException {
        if (running) return;
        serverSocket = new ServerSocket(port);
        serverSocket.setReuseAddress(true);
        running = true;
        acceptThread = new Thread(this::acceptLoop, "PocketServer-Accept");
        acceptThread.start();
    }

    boolean isRunning() {
        return running;
    }

    synchronized void stop() {
        running = false;
        closeQuietly(serverSocket);
        if (acceptThread != null) acceptThread.interrupt();
        clients.shutdownNow();
    }

    private void acceptLoop() {
        while (running) {
            try {
                Socket socket = serverSocket.accept();
                socket.setSoTimeout(SOCKET_TIMEOUT_MS);
                clients.execute(() -> handleClient(socket));
            } catch (SocketException exception) {
                if (running) exception.printStackTrace();
                break;
            } catch (IOException exception) {
                if (running) exception.printStackTrace();
            }
        }
    }

    private void handleClient(Socket socket) {
        try (Socket client = socket;
             BufferedInputStream input = new BufferedInputStream(client.getInputStream());
             BufferedOutputStream output = new BufferedOutputStream(client.getOutputStream())) {
            Request request = readRequest(input);
            String clientIdentity = clientIdentity(client, request);
            AuthAttempts attempts = attemptsFor(clientIdentity);
            if (attempts.isBlocked()) {
                sendBytes(output, 429, "Too Many Requests", "text/plain; charset=utf-8",
                        "Too many incorrect passwords. Try again later.".getBytes(StandardCharsets.UTF_8),
                        Map.of("Retry-After", "900"), false);
                return;
            }
            if (!isAuthorized(request)) {
                attempts.recordFailure();
                sendBytes(output, 401, "Unauthorized", "text/plain; charset=utf-8",
                        "Password required".getBytes(StandardCharsets.UTF_8),
                        Map.of("WWW-Authenticate", "Basic realm=\"Pocket Server\", charset=\"UTF-8\""), false);
                return;
            }
            attempts.clear();
            route(request, input, output);
        } catch (Exception ignored) {
            // A browser closing a transfer early is not a server failure.
        }
    }

    private void route(Request request, InputStream body, OutputStream output) throws IOException {
        String method = request.method;
        if (!(method.equals("GET") || method.equals("HEAD") || method.equals("PUT") || method.equals("POST"))) {
            sendError(output, 405, "Method Not Allowed", "This server supports GET, HEAD, PUT, and POST.", false);
            return;
        }

        String rawPath = request.rawPath;
        if (method.equals("PUT")) {
            handleUpload(request, body, output);
            return;
        }
        if (method.equals("POST")) {
            handleCreateFolder(request, output);
            return;
        }

        DocumentFile target;
        try {
            target = resolve(rawPath);
        } catch (IllegalArgumentException exception) {
            sendError(output, 400, "Bad Request", exception.getMessage(), method.equals("HEAD"));
            return;
        }
        if (target == null || !target.exists()) {
            sendError(output, 404, "Not Found", "That file or folder does not exist.", method.equals("HEAD"));
            return;
        }
        if (target.isDirectory()) {
            byte[] page = directoryPage(target, rawPath).getBytes(StandardCharsets.UTF_8);
            sendBytes(output, 200, "OK", "text/html; charset=utf-8", page,
                    Collections.emptyMap(), method.equals("HEAD"));
        } else {
            sendFile(output, target, method.equals("HEAD"));
        }
    }

    private void handleUpload(Request request, InputStream body, OutputStream output) throws IOException {
        if (!uploadsAllowed) {
            sendError(output, 403, "Uploads disabled", "Enable uploads in the Pocket Server app first.", false);
            return;
        }
        String name = request.query.get("upload");
        if (!validName(name)) {
            sendError(output, 400, "Invalid filename", "Choose a normal filename without slashes.", false);
            return;
        }
        DocumentFile directory = resolve(request.rawPath);
        if (directory == null || !directory.isDirectory()) {
            sendError(output, 404, "Folder not found", "The destination folder no longer exists.", false);
            return;
        }
        long contentLength = parseContentLength(request.headers.get("content-length"));
        if (contentLength < 0) {
            sendError(output, 411, "Length Required", "The browser did not provide the file size.", false);
            return;
        }

        DocumentFile file = directory.findFile(name);
        if (file != null && file.isDirectory()) {
            sendError(output, 409, "Name already used", "A folder already uses that name.", false);
            return;
        }
        if (file == null) {
            String type = request.headers.getOrDefault("content-type", mimeType(name));
            file = directory.createFile(type, name);
        }
        if (file == null) {
            sendError(output, 500, "Upload failed", "Android could not create that file.", false);
            return;
        }

        try (OutputStream fileOutput = context.getContentResolver().openOutputStream(file.getUri(), "wt")) {
            if (fileOutput == null) throw new IOException("Unable to open destination file");
            copyExactly(body, fileOutput, contentLength);
        } catch (IOException exception) {
            sendError(output, 500, "Upload failed", "The file could not be saved completely.", false);
            return;
        }
        sendBytes(output, 201, "Created", "application/json; charset=utf-8",
                "{\"ok\":true}".getBytes(StandardCharsets.UTF_8), Collections.emptyMap(), false);
    }

    private void handleCreateFolder(Request request, OutputStream output) throws IOException {
        if (!uploadsAllowed) {
            sendError(output, 403, "Changes disabled", "Enable uploads in the Pocket Server app first.", false);
            return;
        }
        String name = request.query.get("mkdir");
        if (!validName(name)) {
            sendError(output, 400, "Invalid folder name", "Choose a normal name without slashes.", false);
            return;
        }
        DocumentFile directory = resolve(request.rawPath);
        if (directory == null || !directory.isDirectory()) {
            sendError(output, 404, "Folder not found", "The destination folder no longer exists.", false);
            return;
        }
        if (directory.findFile(name) != null) {
            sendError(output, 409, "Name already used", "A file or folder already uses that name.", false);
            return;
        }
        if (directory.createDirectory(name) == null) {
            sendError(output, 500, "Folder not created", "Android could not create that folder.", false);
            return;
        }
        sendBytes(output, 201, "Created", "application/json; charset=utf-8",
                "{\"ok\":true}".getBytes(StandardCharsets.UTF_8), Collections.emptyMap(), false);
    }

    private DocumentFile resolve(String rawPath) {
        DocumentFile current = root;
        for (String rawSegment : rawPath.split("/")) {
            if (rawSegment.isEmpty()) continue;
            String segment = decode(rawSegment);
            if (!validName(segment)) throw new IllegalArgumentException("Invalid path");
            current = current.findFile(segment);
            if (current == null) return null;
        }
        return current;
    }

    private String directoryPage(DocumentFile directory, String rawPath) {
        String normalizedPath = rawPath.endsWith("/") ? rawPath : rawPath + "/";
        List<DocumentFile> children = new ArrayList<>(List.of(directory.listFiles()));
        children.sort(Comparator.comparing(DocumentFile::isFile)
                .thenComparing(file -> safeName(file).toLowerCase(Locale.ROOT)));

        StringBuilder items = new StringBuilder();
        if (!normalizedPath.equals("/")) {
            String parent = normalizedPath.substring(0, normalizedPath.length() - 1);
            int slash = parent.lastIndexOf('/');
            parent = parent.substring(0, slash + 1);
            items.append("<a class='item' href='").append(html(parent)).append("'>")
                    .append("<span class='icon'>↩</span><span><strong>Parent folder</strong>")
                    .append("<small>Go up one level</small></span></a>");
        }
        for (DocumentFile child : children) {
            String name = safeName(child);
            String href = normalizedPath + encode(name) + (child.isDirectory() ? "/" : "");
            items.append("<a class='item' href='").append(html(href)).append("'>")
                    .append("<span class='icon'>").append(child.isDirectory() ? "▰" : "↓").append("</span>")
                    .append("<span><strong>").append(html(name)).append("</strong><small>")
                    .append(child.isDirectory() ? "Folder" : humanSize(child.length()))
                    .append("</small></span></a>");
        }
        if (children.isEmpty()) {
            items.append("<div class='empty'>This folder is empty.</div>");
        }

        String controls = uploadsAllowed ? """
                <section class='tools'>
                  <label class='button'>Choose file<input id='file' type='file' hidden></label>
                  <button type='button' onclick='newFolder()'>New folder</button>
                  <div id='progress' role='status'></div>
                </section>
                """ : "<p class='readonly'>Read-only sharing is on</p>";

        String template = """
                <!doctype html><html lang='en'><head><meta charset='utf-8'>
                <meta name='viewport' content='width=device-width,initial-scale=1'>
                <title>%s</title><style>
                :root{color-scheme:light dark;--green:#145542;--mint:#52d3a4;--paper:#f7faf7;--ink:#16201c;--line:#d8e3dd}
                *{box-sizing:border-box}body{margin:0;font-family:system-ui,-apple-system,sans-serif;background:var(--paper);color:var(--ink)}
                main{width:min(760px,100%%);margin:auto;padding:28px 18px 60px}header{display:flex;align-items:center;gap:12px;margin-bottom:24px}
                .mark{display:grid;place-items:center;width:46px;height:46px;border-radius:14px;background:var(--mint);color:#0d3b2e;font-size:22px;font-weight:900}
                h1{font-size:1.35rem;margin:0}header p{margin:2px 0 0;color:#52605a;word-break:break-all}.list{overflow:hidden;border:1px solid var(--line);border-radius:18px;background:white}
                .item{display:flex;gap:14px;align-items:center;padding:15px 16px;color:inherit;text-decoration:none;border-bottom:1px solid var(--line)}.item:last-child{border:0}.item:hover{background:#eef8f3}
                .item span:last-child{min-width:0}.item strong{display:block;white-space:nowrap;overflow:hidden;text-overflow:ellipsis}.item small{display:block;margin-top:3px;color:#617069}.icon{width:30px;text-align:center;color:var(--green);font-size:20px}
                .empty{padding:42px 18px;text-align:center;color:#617069}.tools{display:flex;gap:10px;align-items:center;flex-wrap:wrap;margin:18px 0}.tools button,.button{border:0;border-radius:12px;background:var(--green);color:white;padding:11px 15px;font:inherit;font-weight:700;cursor:pointer}.readonly{color:#617069;font-size:.9rem}
                #progress{width:100%%;min-height:24px;color:#52605a;font-size:.9rem}footer{margin-top:24px;color:#6b7771;font-size:.82rem;text-align:center}
                @media(prefers-color-scheme:dark){:root{--paper:#0d1914;--ink:#e4eee9;--line:#30443a}.list{background:#15251e}.item:hover{background:#20382d}header p,.item small,.readonly,#progress,footer{color:#a9b9b0}}
                </style></head><body><main><header><div class='mark'>P</div><div><h1>%s</h1><p>%s</p></div></header>
                %s<div class='list'>%s</div>
                <footer>Shared securely from an Android phone with Pocket Server.</footer></main>
                <script>
                const file=document.getElementById('file'),progress=document.getElementById('progress');
                if(file)file.addEventListener('change',async()=>{const f=file.files[0];if(!f)return;progress.textContent='Uploading '+f.name+'…';try{const r=await fetch(location.pathname+'?upload='+encodeURIComponent(f.name),{method:'PUT',headers:{'Content-Type':f.type||'application/octet-stream'},body:f});if(!r.ok)throw new Error(await r.text());progress.textContent='Upload complete';location.reload()}catch(e){progress.textContent='Upload failed. '+e.message}});
                async function newFolder(){const n=prompt('Folder name');if(!n)return;progress.textContent='Creating folder…';try{const r=await fetch(location.pathname+'?mkdir='+encodeURIComponent(n),{method:'POST'});if(!r.ok)throw new Error(await r.text());location.reload()}catch(e){progress.textContent='Could not create folder. '+e.message}}
                </script></body></html>
                """;
        return String.format(Locale.ROOT, template,
                html(siteName), html(siteName), html(decodePath(normalizedPath)), controls, items.toString());
    }

    private void sendFile(OutputStream output, DocumentFile file, boolean headOnly) throws IOException {
        long length = file.length();
        Map<String, String> headers = new HashMap<>();
        headers.put("Content-Disposition", "inline; filename*=UTF-8''" + encode(safeName(file)));
        writeHeaders(output, 200, "OK", file.getType() == null ? mimeType(safeName(file)) : file.getType(), length, headers);
        if (headOnly) {
            output.flush();
            return;
        }
        try (InputStream fileInput = context.getContentResolver().openInputStream(file.getUri())) {
            if (fileInput == null) throw new IOException("Unable to open file");
            byte[] buffer = new byte[64 * 1024];
            int read;
            while ((read = fileInput.read(buffer)) != -1) output.write(buffer, 0, read);
            output.flush();
        }
    }

    private Request readRequest(InputStream input) throws IOException {
        int consumed = 0;
        String requestLine = readLine(input);
        consumed += requestLine.length();
        String[] parts = requestLine.split(" ");
        if (parts.length != 3) throw new IOException("Malformed request");

        Map<String, String> headers = new HashMap<>();
        while (true) {
            String line = readLine(input);
            consumed += line.length();
            if (consumed > MAX_HEADER_BYTES) throw new IOException("Headers too large");
            if (line.isEmpty()) break;
            int colon = line.indexOf(':');
            if (colon > 0) {
                headers.put(line.substring(0, colon).trim().toLowerCase(Locale.ROOT),
                        line.substring(colon + 1).trim());
            }
        }

        String target = parts[1];
        int question = target.indexOf('?');
        String rawPath = question >= 0 ? target.substring(0, question) : target;
        if (rawPath.isEmpty() || !rawPath.startsWith("/")) throw new IOException("Invalid path");
        Map<String, String> query = question >= 0 ? parseQuery(target.substring(question + 1)) : new HashMap<>();
        return new Request(parts[0].toUpperCase(Locale.ROOT), rawPath, headers, query);
    }

    private boolean isAuthorized(Request request) {
        String provided = request.headers.get("authorization");
        return provided != null && MessageDigest.isEqual(
                expectedAuthorization, provided.getBytes(StandardCharsets.US_ASCII));
    }

    private static void sendError(OutputStream output, int code, String reason, String detail, boolean headOnly)
            throws IOException {
        String body = "<!doctype html><meta name='viewport' content='width=device-width'><title>" + html(reason)
                + "</title><style>body{font-family:system-ui;margin:3rem;max-width:42rem}h1{color:#145542}</style>"
                + "<h1>" + html(reason) + "</h1><p>" + html(detail == null ? "" : detail) + "</p>";
        sendBytes(output, code, reason, "text/html; charset=utf-8",
                body.getBytes(StandardCharsets.UTF_8), Collections.emptyMap(), headOnly);
    }

    private static void sendBytes(OutputStream output, int code, String reason, String contentType,
                                  byte[] bytes, Map<String, String> headers, boolean headOnly) throws IOException {
        writeHeaders(output, code, reason, contentType, bytes.length, headers);
        if (!headOnly) output.write(bytes);
        output.flush();
    }

    private static void writeHeaders(OutputStream output, int code, String reason, String contentType,
                                     long length, Map<String, String> extra) throws IOException {
        StringBuilder response = new StringBuilder()
                .append("HTTP/1.1 ").append(code).append(' ').append(reason).append("\r\n")
                .append("Date: ").append(httpDate()).append("\r\n")
                .append("Server: PocketServer/1.1\r\n")
                .append("Content-Type: ").append(contentType).append("\r\n")
                .append("Content-Length: ").append(length).append("\r\n")
                .append("X-Content-Type-Options: nosniff\r\n")
                .append("Cache-Control: no-store\r\n")
                .append("Connection: close\r\n");
        for (Map.Entry<String, String> header : extra.entrySet()) {
            response.append(header.getKey()).append(": ").append(header.getValue()).append("\r\n");
        }
        response.append("\r\n");
        output.write(response.toString().getBytes(StandardCharsets.US_ASCII));
    }

    private static String readLine(InputStream input) throws IOException {
        ByteArrayOutputStream line = new ByteArrayOutputStream();
        int previous = -1;
        while (line.size() <= MAX_LINE_BYTES) {
            int current = input.read();
            if (current == -1) throw new IOException("Unexpected end of request");
            if (previous == '\r' && current == '\n') {
                byte[] bytes = line.toByteArray();
                return new String(bytes, 0, Math.max(0, bytes.length - 1), StandardCharsets.US_ASCII);
            }
            line.write(current);
            previous = current;
        }
        throw new IOException("Request line too long");
    }

    static Map<String, String> parseQuery(String rawQuery) {
        Map<String, String> values = new HashMap<>();
        for (String pair : rawQuery.split("&")) {
            int equals = pair.indexOf('=');
            if (equals >= 0) values.put(decode(pair.substring(0, equals)), decode(pair.substring(equals + 1)));
        }
        return values;
    }

    private static void copyExactly(InputStream input, OutputStream output, long length) throws IOException {
        byte[] buffer = new byte[64 * 1024];
        long remaining = length;
        while (remaining > 0) {
            int read = input.read(buffer, 0, (int) Math.min(buffer.length, remaining));
            if (read == -1) throw new IOException("Upload ended early");
            output.write(buffer, 0, read);
            remaining -= read;
        }
        output.flush();
    }

    private static long parseContentLength(String value) {
        if (value == null) return -1;
        try {
            long parsed = Long.parseLong(value);
            return parsed < 0 ? -1 : parsed;
        } catch (NumberFormatException exception) {
            return -1;
        }
    }

    private static String safeName(DocumentFile file) {
        return file.getName() == null ? "Unnamed" : file.getName();
    }

    static boolean validName(String name) {
        return name != null && !name.isBlank() && !name.equals(".") && !name.equals("..")
                && !name.contains("/") && !name.contains("\\") && name.length() <= 255;
    }

    private static String mimeType(String name) {
        int dot = name.lastIndexOf('.');
        String extension = dot >= 0 ? name.substring(dot + 1).toLowerCase(Locale.ROOT) : "";
        String type = MimeTypeMap.getSingleton().getMimeTypeFromExtension(extension);
        return type == null ? "application/octet-stream" : type;
    }

    static String humanSize(long bytes) {
        if (bytes < 1024) return bytes + " B";
        double value = bytes;
        String[] units = {"KB", "MB", "GB", "TB"};
        int unit = -1;
        do {
            value /= 1024;
            unit++;
        } while (value >= 1024 && unit < units.length - 1);
        return String.format(Locale.ROOT, value >= 10 ? "%.0f %s" : "%.1f %s", value, units[unit]);
    }

    private static String decodePath(String rawPath) {
        StringBuilder result = new StringBuilder("/");
        boolean first = true;
        for (String segment : rawPath.split("/")) {
            if (segment.isEmpty()) continue;
            if (!first) result.append('/');
            result.append(decode(segment));
            first = false;
        }
        return result.toString();
    }

    private static String decode(String value) {
        try {
            return URLDecoder.decode(value.replace("+", "%2B"), "UTF-8");
        } catch (UnsupportedEncodingException exception) {
            throw new AssertionError(exception);
        }
    }

    private static String encode(String value) {
        try {
            return URLEncoder.encode(value, "UTF-8").replace("+", "%20");
        } catch (UnsupportedEncodingException exception) {
            throw new AssertionError(exception);
        }
    }

    static String html(String value) {
        return value.replace("&", "&amp;").replace("<", "&lt;")
                .replace(">", "&gt;").replace("\"", "&quot;").replace("'", "&#39;");
    }

    private static String httpDate() {
        SimpleDateFormat format = new SimpleDateFormat("EEE, dd MMM yyyy HH:mm:ss 'GMT'", Locale.US);
        format.setTimeZone(TimeZone.getTimeZone("GMT"));
        return format.format(new Date());
    }

    private static void closeQuietly(Closeable closeable) {
        if (closeable == null) return;
        try {
            closeable.close();
        } catch (IOException ignored) {
        }
    }

    private static String clientIdentity(Socket socket, Request request) {
        String direct = socket.getInetAddress() == null
                ? "unknown" : socket.getInetAddress().getHostAddress();
        if (socket.getInetAddress() != null && socket.getInetAddress().isLoopbackAddress()) {
            String cloudflare = request.headers.get("cf-connecting-ip");
            if (cloudflare != null && cloudflare.matches("[0-9a-fA-F:.]{2,64}")) return cloudflare;
        }
        return direct;
    }

    private AuthAttempts attemptsFor(String identity) {
        AuthAttempts existing = authAttempts.get(identity);
        if (existing != null) return existing;
        if (authAttempts.size() >= 2048) {
            authAttempts.entrySet().removeIf(entry -> entry.getValue().isExpired());
            if (authAttempts.size() >= 2048) return overflowAuthAttempts;
        }
        AuthAttempts created = new AuthAttempts();
        AuthAttempts raced = authAttempts.putIfAbsent(identity, created);
        return raced == null ? created : raced;
    }

    private static final class AuthAttempts {
        private int failures;
        private long windowStarted;
        private long blockedUntil;
        private long lastSeen = System.currentTimeMillis();

        synchronized boolean isBlocked() {
            long now = System.currentTimeMillis();
            lastSeen = now;
            if (blockedUntil > now) return true;
            if (blockedUntil != 0) clear();
            return false;
        }

        synchronized void recordFailure() {
            long now = System.currentTimeMillis();
            lastSeen = now;
            if (windowStarted == 0 || now - windowStarted > AUTH_WINDOW_MS) {
                failures = 0;
                windowStarted = now;
            }
            failures++;
            if (failures >= AUTH_FAILURE_LIMIT) blockedUntil = now + AUTH_BLOCK_MS;
        }

        synchronized void clear() {
            failures = 0;
            windowStarted = 0;
            blockedUntil = 0;
            lastSeen = System.currentTimeMillis();
        }

        synchronized boolean isExpired() {
            return System.currentTimeMillis() - lastSeen > AUTH_BLOCK_MS && blockedUntil == 0;
        }
    }

    private record Request(String method, String rawPath, Map<String, String> headers,
                           Map<String, String> query) {}
}
