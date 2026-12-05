package dev.tanzir.pocketserver;

import android.content.Context;
import android.net.ConnectivityManager;
import android.net.LinkProperties;
import android.net.Network;
import android.os.Build;

import java.io.BufferedReader;
import java.io.File;
import java.io.InputStreamReader;
import java.net.InetAddress;
import java.util.Map;
import java.util.concurrent.TimeUnit;

final class CloudflareConnector {
    private final Context context;
    private Process process;
    private String activeToken = "";
    private String activeDnsServer = "";
    private volatile String lastLine = "";

    CloudflareConnector(Context context) {
        this.context = context.getApplicationContext();
    }

    synchronized void ensureRunning(String token) throws Exception {
        if (token == null || token.isBlank()) throw new IllegalArgumentException("Tunnel token is missing.");
        String dnsServer = findDnsServer();
        if (isAlive(process) && token.equals(activeToken) && dnsServer.equals(activeDnsServer)) return;
        stop();

        File binary = new File(context.getApplicationInfo().nativeLibraryDir, "libcloudflared.so");
        if (!binary.isFile() || !binary.canExecute()) {
            throw new IllegalStateException("The Cloudflare connector is unavailable for this phone architecture.");
        }
        ProcessBuilder builder = new ProcessBuilder(
                binary.getAbsolutePath(),
                "tunnel",
                "--no-autoupdate",
                "--metrics", "127.0.0.1:0",
                "--loglevel", "info",
                "run");
        Map<String, String> environment = builder.environment();
        environment.put("TUNNEL_TOKEN", token);
        environment.put("NO_AUTOUPDATE", "true");
        environment.put("POCKET_DNS_SERVER", dnsServer);
        environment.put("TUNNEL_DNS_RESOLVER_ADDRS", dnsServer);
        environment.put("SSL_CERT_DIR", "/system/etc/security/cacerts");
        builder.redirectErrorStream(true);
        Process started = builder.start();
        process = started;
        activeToken = token;
        activeDnsServer = dnsServer;
        lastLine = "Starting secure tunnel…";
        Thread logs = new Thread(() -> consumeLogs(started), "PocketServer-Cloudflare-Logs");
        logs.setDaemon(true);
        logs.start();

        Thread.sleep(350);
        if (!isAlive(process)) {
            int exit = process.exitValue();
            process = null;
            activeToken = "";
            activeDnsServer = "";
            throw new IllegalStateException("Cloudflare connector stopped (exit " + exit + "). " + lastLine);
        }
    }

    synchronized boolean refreshNetwork() throws Exception {
        if (activeToken.isBlank()) return false;
        String token = activeToken;
        String dnsServer = findDnsServer();
        if (isAlive(process) && dnsServer.equals(activeDnsServer)) return false;
        ensureRunning(token);
        return true;
    }

    synchronized boolean isRunning() {
        return isAlive(process);
    }

    String statusLine() {
        return lastLine;
    }

    synchronized void stop() {
        if (process != null) {
            process.destroy();
            if (Build.VERSION.SDK_INT >= 26) {
                try {
                    if (!process.waitFor(2, TimeUnit.SECONDS)) process.destroyForcibly();
                } catch (InterruptedException exception) {
                    Thread.currentThread().interrupt();
                    process.destroyForcibly();
                }
            }
        }
        process = null;
        activeToken = "";
        activeDnsServer = "";
        lastLine = "";
    }

    private String findDnsServer() {
        ConnectivityManager manager = (ConnectivityManager)
                context.getSystemService(Context.CONNECTIVITY_SERVICE);
        Network active = manager.getActiveNetwork();
        String result = dnsServer(manager.getLinkProperties(active));
        if (!result.isBlank()) return result;
        for (Network network : manager.getAllNetworks()) {
            result = dnsServer(manager.getLinkProperties(network));
            if (!result.isBlank()) return result;
        }
        throw new IllegalStateException("Android did not report a DNS server for the active network.");
    }

    private static String dnsServer(LinkProperties properties) {
        if (properties == null) return "";
        for (InetAddress address : properties.getDnsServers()) {
            if (address.isAnyLocalAddress() || address.isLoopbackAddress()) continue;
            String host = address.getHostAddress();
            if (host == null || host.isBlank()) continue;
            return host.contains(":") ? "[" + host + "]:53" : host + ":53";
        }
        return "";
    }

    private void consumeLogs(Process source) {
        try (BufferedReader reader = new BufferedReader(new InputStreamReader(source.getInputStream()))) {
            String line;
            while ((line = reader.readLine()) != null) {
                String sanitized = sanitize(line);
                if (!sanitized.isBlank()) lastLine = sanitized;
            }
        } catch (Exception ignored) {
        }
    }

    private static String sanitize(String line) {
        String result = line.replaceAll("eyJ[a-zA-Z0-9._=-]{20,}", "[secret]");
        if (result.length() > 300) result = result.substring(0, 300);
        return result;
    }

    private static boolean isAlive(Process candidate) {
        if (candidate == null) return false;
        try {
            candidate.exitValue();
            return false;
        } catch (IllegalThreadStateException ignored) {
            return true;
        }
    }
}
