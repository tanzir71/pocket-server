package dev.tanzir.pocketserver.cloudflare;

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
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Runs a temporary Cloudflare Quick Tunnel (trycloudflare.com) for at most one share at a time.
 */
public final class QuickTunnel {
    private static final Pattern QUICK_URL_PATTERN =
            Pattern.compile("(https://[a-z0-9-]+\\.trycloudflare\\.com)");

    public interface UrlListener {
        void onQuickUrl(String shareId, String url);
    }

    private final Context context;
    private volatile boolean active;
    private volatile String currentShareId = "";
    private volatile int currentPort = 0;
    private volatile String currentUrl = "";
    private Process process;
    private Thread supervisorThread;

    public QuickTunnel(Context context) {
        this.context = context.getApplicationContext();
    }

    public static String extractQuickUrl(String logLine) {
        if (logLine == null || logLine.isEmpty()) return null;
        Matcher m = QUICK_URL_PATTERN.matcher(logLine);
        return m.find() ? m.group(1) : null;
    }

    public String currentUrl() {
        return currentUrl;
    }

    public String currentShareId() {
        return currentShareId;
    }

    public synchronized void ensureRunning(String shareId, int port, UrlListener listener) {
        if (active && shareId.equals(currentShareId) && port == currentPort) return;
        stop();
        active = true;
        currentShareId = shareId;
        currentPort = port;
        currentUrl = "";
        supervisorThread = new Thread(() -> supervise(shareId, port, listener), "PocketServer-QuickTunnel");
        supervisorThread.setDaemon(true);
        supervisorThread.start();
    }

    public synchronized void stop() {
        active = false;
        currentShareId = "";
        currentPort = 0;
        currentUrl = "";
        destroyProcess();
        if (supervisorThread != null) {
            supervisorThread.interrupt();
            supervisorThread = null;
        }
    }

    private void supervise(String shareId, int port, UrlListener listener) {
        long backoffMs = 2_000L;
        while (active) {
            try {
                File binary = new File(context.getApplicationInfo().nativeLibraryDir, "libcloudflared.so");
                if (!binary.isFile() || !binary.canExecute()) return;

                ProcessBuilder pb = new ProcessBuilder(
                        binary.getAbsolutePath(),
                        "tunnel",
                        "--no-autoupdate",
                        "--url", "http://127.0.0.1:" + port
                );
                Map<String, String> env = pb.environment();
                String dns = findDnsServer();
                if (!dns.isEmpty()) {
                    env.put("POCKET_DNS_SERVER", dns);
                    env.put("TUNNEL_DNS_RESOLVER_ADDRS", dns);
                }
                env.put("NO_AUTOUPDATE", "true");
                env.put("SSL_CERT_DIR", "/system/etc/security/cacerts");
                pb.redirectErrorStream(true);

                Process p = pb.start();
                synchronized (this) {
                    if (!active) {
                        p.destroy();
                        return;
                    }
                    process = p;
                }

                try (BufferedReader reader = new BufferedReader(new InputStreamReader(p.getInputStream()))) {
                    String line;
                    while ((line = reader.readLine()) != null && active) {
                        String url = extractQuickUrl(line);
                        if (url != null && !url.equals(currentUrl)) {
                            currentUrl = url + "/";
                            backoffMs = 2_000L;
                            if (listener != null) listener.onQuickUrl(shareId, currentUrl);
                        }
                    }
                }
                p.waitFor();
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return;
            } catch (Exception ignored) {
            }
            if (!active) return;
            try {
                Thread.sleep(backoffMs);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return;
            }
            backoffMs = Math.min(30_000L, backoffMs * 2);
        }
    }

    private synchronized void destroyProcess() {
        if (process != null) {
            process.destroy();
            if (Build.VERSION.SDK_INT >= 26) {
                try {
                    if (!process.waitFor(2, TimeUnit.SECONDS)) process.destroyForcibly();
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    process.destroyForcibly();
                }
            }
            process = null;
        }
    }

    private String findDnsServer() {
        try {
            ConnectivityManager cm = (ConnectivityManager) context.getSystemService(Context.CONNECTIVITY_SERVICE);
            if (cm == null) return "";
            Network net = cm.getActiveNetwork();
            if (net == null) return "";
            LinkProperties lp = cm.getLinkProperties(net);
            if (lp == null) return "";
            for (InetAddress addr : lp.getDnsServers()) {
                if (addr.isAnyLocalAddress() || addr.isLoopbackAddress()) continue;
                String h = addr.getHostAddress();
                if (h != null && !h.isBlank()) {
                    return h.contains(":") ? "[" + h + "]:53" : h + ":53";
                }
            }
        } catch (Exception ignored) {
        }
        return "";
    }
}
