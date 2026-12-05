package dev.tanzir.pocketserver.website;

import dev.tanzir.pocketserver.http.HttpServer;
import dev.tanzir.pocketserver.http.Pages;
import dev.tanzir.pocketserver.http.Request;
import dev.tanzir.pocketserver.http.Response;
import dev.tanzir.pocketserver.http.ShareDescriptor;

import java.io.IOException;
import java.net.InetAddress;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Single loopback listener (default port 8090) that routes public requests by the Host header.
 * Unknown Host headers receive a 404 error page.
 */
public final class HostRoutedListener {
    public static final int DEFAULT_PORT = 8090;

    private final Map<String, HttpServer.RequestHandler> hosts = new ConcurrentHashMap<>();
    private final Pages fallbackPages;
    private final HttpServer server;

    public HostRoutedListener(int port, Pages fallbackPages) {
        this.fallbackPages = fallbackPages;
        this.server = new HttpServer(InetAddress.getLoopbackAddress(), port, this::dispatch);
    }

    public void registerHost(String hostname, HttpServer.RequestHandler handler) {
        if (hostname == null || hostname.isBlank() || handler == null) return;
        hosts.put(hostname.trim().toLowerCase(Locale.ROOT), handler);
    }

    public void unregisterHost(String hostname) {
        if (hostname == null) return;
        hosts.remove(hostname.trim().toLowerCase(Locale.ROOT));
    }

    public void replaceAll(Map<String, HttpServer.RequestHandler> mapping) {
        hosts.clear();
        if (mapping != null) {
            for (Map.Entry<String, HttpServer.RequestHandler> e : mapping.entrySet()) {
                registerHost(e.getKey(), e.getValue());
            }
        }
    }

    public void start() throws IOException {
        server.start();
    }

    public void stop() {
        server.stop();
    }

    public int getLocalPort() {
        return server.getLocalPort();
    }

    public boolean isRunning() {
        return server.isRunning();
    }

    public Response dispatch(Request request) {
        String host = request.hostWithoutPort();
        HttpServer.RequestHandler target = host.isEmpty() ? null : hosts.get(host);
        if (target == null) {
            ShareDescriptor unknown = ShareDescriptor.folder("unknown", "Pocket Server", "", "", "", false, false);
            return fallbackPages.renderStandardError(unknown, 404);
        }
        return target.handle(request);
    }
}
