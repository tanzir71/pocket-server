package dev.tanzir.pocketserver.functions;

import dev.tanzir.pocketserver.http.Pages;
import dev.tanzir.pocketserver.http.Request;
import dev.tanzir.pocketserver.http.Response;
import dev.tanzir.pocketserver.http.ShareDescriptor;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

/**
 * Invokes website functions with strict CPU/timeout, memory, and response size enforcement.
 */
public final class FunctionExecutor {
    private static final int MAX_SCRIPT_BYTES = 512 * 1024;
    private static final int MAX_REQUEST_BODY_BYTES = 1024 * 1024;
    private static final ExecutorService WATCHDOG_POOL = Executors.newCachedThreadPool();

    private final FunctionEngine engine;
    private final long cpuLimitMs;
    private final long memoryLimitBytes;

    public FunctionExecutor(FunctionEngine engine) {
        this(engine, FunctionIpc.DEFAULT_CPU_LIMIT_MS, FunctionIpc.DEFAULT_MEMORY_LIMIT_BYTES);
    }

    public FunctionExecutor(FunctionEngine engine, long cpuLimitMs, long memoryLimitBytes) {
        this.engine = engine;
        this.cpuLimitMs = cpuLimitMs > 0 ? cpuLimitMs : FunctionIpc.DEFAULT_CPU_LIMIT_MS;
        this.memoryLimitBytes = memoryLimitBytes > 0 ? memoryLimitBytes : FunctionIpc.DEFAULT_MEMORY_LIMIT_BYTES;
    }

    public Response invoke(
            File scriptFile,
            Map<String, String> routeParams,
            Request request,
            ShareDescriptor share,
            FunctionHostBridge hostBridge,
            Pages pages
    ) throws IOException {
        if (scriptFile == null || !scriptFile.isFile() || scriptFile.length() > MAX_SCRIPT_BYTES) {
            return pages.renderStandardError(share, 404);
        }
        String script = readUtf8(scriptFile);
        byte[] body;
        try {
            body = request.readBodyBytes(MAX_REQUEST_BODY_BYTES);
        } catch (Request.BodyTooLargeException e) {
            return pages.renderError(share, 413, "413", "Request body exceeds 1 MB function limit.");
        }

        Map<String, String> flatHeaders = new LinkedHashMap<>();
        for (Map.Entry<String, List<String>> e : request.headers.entrySet()) {
            if (!e.getValue().isEmpty()) {
                flatHeaders.put(e.getKey(), e.getValue().get(0));
            }
        }

        FunctionIpc.InvokeRequest ipcReq = new FunctionIpc.InvokeRequest(
                share.id, script, request.method, request.rawPath, request.queryString,
                flatHeaders, routeParams, body, cpuLimitMs, memoryLimitBytes);

        // Wall-clock watchdog gives a small IPC buffer above the strict native CPU limit
        long wallTimeoutMs = Math.max(cpuLimitMs + 150L, cpuLimitMs * 2L);
        Future<FunctionIpc.InvokeResponse> future = WATCHDOG_POOL.submit(() -> engine.evaluate(ipcReq, hostBridge));
        FunctionIpc.InvokeResponse ipcResp;
        try {
            ipcResp = future.get(wallTimeoutMs, TimeUnit.MILLISECONDS);
        } catch (TimeoutException e) {
            future.cancel(true);
            return pages.renderError(share, 503, "503", "Function exceeded its " + cpuLimitMs + " ms CPU limit.")
                    .header("Cache-Control", "no-store");
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return pages.renderStandardError(share, 500);
        } catch (ExecutionException e) {
            return pages.renderError(share, 500, "500", "Function failed to run.")
                    .header("Cache-Control", "no-store");
        }

        if (ipcResp == null || ipcResp.isError()) {
            int status = ipcResp != null && ipcResp.status() >= 400 ? ipcResp.status() : 500;
            String msg = ipcResp != null && ipcResp.error() != null && !ipcResp.error().isEmpty()
                    ? ipcResp.error() : "Function execution error.";
            return pages.renderError(share, status, String.valueOf(status), msg)
                    .header("Cache-Control", "no-store");
        }

        byte[] respBody = ipcResp.body() == null ? new byte[0] : ipcResp.body();
        if (respBody.length > FunctionIpc.MAX_RESPONSE_BYTES) {
            return pages.renderError(share, 500, "500", "Function response exceeded 1 MB limit.")
                    .header("Cache-Control", "no-store");
        }

        int status = (ipcResp.status() >= 200 && ipcResp.status() <= 599) ? ipcResp.status() : 200;
        String ct = "text/plain; charset=utf-8";
        if (ipcResp.headers() != null) {
            for (Map.Entry<String, String> h : ipcResp.headers().entrySet()) {
                if ("content-type".equalsIgnoreCase(h.getKey())) {
                    ct = h.getValue();
                    break;
                }
            }
        }

        Response resp = Response.bytes(status, ct, respBody);
        if (ipcResp.headers() != null) {
            for (Map.Entry<String, String> h : ipcResp.headers().entrySet()) {
                if (!"content-type".equalsIgnoreCase(h.getKey())) {
                    resp.header(h.getKey(), h.getValue());
                }
            }
        }
        if (!resp.hasHeader("Cache-Control")) {
            resp.header("Cache-Control", "no-store");
        }
        return resp;
    }

    private static String readUtf8(File f) throws IOException {
        try (FileInputStream fis = new FileInputStream(f)) {
            ByteArrayOutputStream baos = new ByteArrayOutputStream((int) Math.min(f.length(), MAX_SCRIPT_BYTES));
            byte[] buf = new byte[8192];
            int n;
            while ((n = fis.read(buf)) >= 0) baos.write(buf, 0, n);
            return new String(baos.toByteArray(), StandardCharsets.UTF_8);
        }
    }
}
