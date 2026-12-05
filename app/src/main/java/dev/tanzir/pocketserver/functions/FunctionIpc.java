package dev.tanzir.pocketserver.functions;

import dev.tanzir.pocketserver.http.MiniJson;

import java.util.Base64;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Serializable IPC wire messages exchanged between the main process (FunctionExecutor / FunctionHostBridge)
 * and the isolatedProcess sandbox (IsolatedFunctionService / QuickJsNative).
 */
public final class FunctionIpc {
    public static final long DEFAULT_CPU_LIMIT_MS = 50L;
    public static final long DEFAULT_MEMORY_LIMIT_BYTES = 64L * 1024L * 1024L;
    public static final long DEFAULT_DB_LIMIT_BYTES = 10L * 1024L * 1024L;
    public static final int MAX_RESPONSE_BYTES = 1024 * 1024;
    public static final int MAX_HOST_CALLS_PER_REQUEST = 50;
    public static final int MAX_NOTIFICATIONS_PER_REQUEST = 3;

    private FunctionIpc() {}

    public record InvokeRequest(
            String shareId,
            String scriptSource,
            String method,
            String path,
            String query,
            Map<String, String> headers,
            Map<String, String> params,
            byte[] body,
            long cpuLimitMs,
            long memoryLimitBytes
    ) {
        public String toJson() {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("shareId", shareId);
            m.put("scriptSource", scriptSource);
            m.put("method", method);
            m.put("path", path);
            m.put("query", query == null ? "" : query);
            m.put("headers", headers == null ? Map.of() : headers);
            m.put("params", params == null ? Map.of() : params);
            m.put("bodyBase64", body == null ? "" : Base64.getEncoder().encodeToString(body));
            m.put("cpuLimitMs", cpuLimitMs);
            m.put("memoryLimitBytes", memoryLimitBytes);
            return MiniJson.stringify(m);
        }

        @SuppressWarnings("unchecked")
        public static InvokeRequest fromJson(String json) {
            Map<String, Object> m = MiniJson.parseObject(json);
            Map<String, String> hdrs = toStringMap(m.get("headers"));
            Map<String, String> prms = toStringMap(m.get("params"));
            String b64 = MiniJson.optString(m, "bodyBase64", "");
            byte[] body = b64.isEmpty() ? new byte[0] : Base64.getDecoder().decode(b64);
            return new InvokeRequest(
                    MiniJson.optString(m, "shareId", ""),
                    MiniJson.optString(m, "scriptSource", ""),
                    MiniJson.optString(m, "method", "GET"),
                    MiniJson.optString(m, "path", "/"),
                    MiniJson.optString(m, "query", ""),
                    hdrs,
                    prms,
                    body,
                    MiniJson.optLong(m, "cpuLimitMs", DEFAULT_CPU_LIMIT_MS),
                    MiniJson.optLong(m, "memoryLimitBytes", DEFAULT_MEMORY_LIMIT_BYTES)
            );
        }
    }

    public record InvokeResponse(
            int status,
            Map<String, String> headers,
            byte[] body,
            String error
    ) {
        public boolean isError() {
            return error != null && !error.isEmpty();
        }

        public String toJson() {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("status", status);
            m.put("headers", headers == null ? Map.of() : headers);
            m.put("bodyBase64", body == null ? "" : Base64.getEncoder().encodeToString(body));
            if (error != null && !error.isEmpty()) m.put("error", error);
            return MiniJson.stringify(m);
        }

        public static InvokeResponse fromJson(String json) {
            Map<String, Object> m = MiniJson.parseObject(json);
            String err = MiniJson.optString(m, "error", "");
            int status = MiniJson.optInt(m, "status", err.isEmpty() ? 200 : 500);
            Map<String, String> hdrs = toStringMap(m.get("headers"));
            String b64 = MiniJson.optString(m, "bodyBase64", "");
            byte[] body = b64.isEmpty() ? new byte[0] : Base64.getDecoder().decode(b64);
            return new InvokeResponse(status, hdrs, body, err);
        }

        public static InvokeResponse error(int status, String message) {
            return new InvokeResponse(status, Map.of(), new byte[0], message);
        }
    }

    public record HostCall(String op, Map<String, Object> args) {
        @SuppressWarnings("unchecked")
        public static HostCall fromJson(String json) {
            Map<String, Object> m = MiniJson.parseObject(json);
            String op = MiniJson.optString(m, "op", "");
            Map<String, Object> args = m.get("args") instanceof Map<?, ?> raw
                    ? (Map<String, Object>) raw : Collections.emptyMap();
            return new HostCall(op, args);
        }

        public String toJson() {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("op", op);
            m.put("args", args == null ? Map.of() : args);
            return MiniJson.stringify(m);
        }
    }

    private static Map<String, String> toStringMap(Object obj) {
        if (!(obj instanceof Map<?, ?> raw)) return Map.of();
        Map<String, String> out = new LinkedHashMap<>();
        for (Map.Entry<?, ?> e : raw.entrySet()) {
            out.put(String.valueOf(e.getKey()), e.getValue() == null ? "" : String.valueOf(e.getValue()));
        }
        return out;
    }

    public static List<Object> toList(Object obj) {
        if (obj instanceof List<?> list) {
            return new java.util.ArrayList<>(list);
        }
        return List.of();
    }
}
