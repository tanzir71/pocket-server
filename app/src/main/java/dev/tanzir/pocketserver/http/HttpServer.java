package dev.tanzir.pocketserver.http;

import java.io.IOException;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.SynchronousQueue;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Accept loop for one listener port (one share, or the host-routed website listener in M5b).
 * Hands connections to a shared ThreadPoolExecutor (core 4, max 48, SynchronousQueue).
 */
public final class HttpServer {
    public static final int CORE_POOL_SIZE = 4;
    public static final int MAX_POOL_SIZE = 48;
    public static final int HOT_MAX_POOL_SIZE = 8;
    public static final int MAX_CONNS_PER_CLIENT = 8;

    @FunctionalInterface
    public interface RequestHandler {
        Response handle(Request request);
    }

    public static final class ClientConnectionTracker {
        private final ConcurrentHashMap<String, AtomicInteger> counts = new ConcurrentHashMap<>();
        private final int maxPerClient;

        public ClientConnectionTracker(int maxPerClient) {
            this.maxPerClient = maxPerClient;
        }

        public boolean acquire(String clientIp) {
            AtomicInteger c = counts.computeIfAbsent(clientIp, ignored -> new AtomicInteger(0));
            while (true) {
                int current = c.get();
                if (current >= maxPerClient) return false;
                if (c.compareAndSet(current, current + 1)) return true;
            }
        }

        public void release(String clientIp) {
            AtomicInteger c = counts.get(clientIp);
            if (c != null && c.decrementAndGet() <= 0) {
                counts.remove(clientIp, c);
            }
        }
    }

    private static final AtomicInteger THREAD_NUM = new AtomicInteger(1);
    private static final ThreadPoolExecutor SHARED_EXECUTOR = createSharedExecutor();
    private static final ClientConnectionTracker SHARED_CLIENT_TRACKER =
            new ClientConnectionTracker(MAX_CONNS_PER_CLIENT);
    private static volatile Runnable activityHook;

    private final InetAddress bindAddress;
    private final int port;
    private final RequestHandler handler;
    private final ThreadPoolExecutor executor;
    private final ClientConnectionTracker clientTracker;
    private volatile boolean running;
    private ServerSocket serverSocket;
    private Thread acceptThread;

    public HttpServer(int port, Router router) {
        this(null, port, router::route, SHARED_EXECUTOR, SHARED_CLIENT_TRACKER);
    }

    public HttpServer(InetAddress bindAddress, int port, RequestHandler handler) {
        this(bindAddress, port, handler, SHARED_EXECUTOR, SHARED_CLIENT_TRACKER);
    }

    public HttpServer(InetAddress bindAddress, int port, RequestHandler handler,
                      ThreadPoolExecutor executor, ClientConnectionTracker clientTracker) {
        this.bindAddress = bindAddress;
        this.port = port;
        this.handler = handler;
        this.executor = executor;
        this.clientTracker = clientTracker;
    }

    public static void setThermalSlowdown(boolean hot) {
        int targetMax = hot ? HOT_MAX_POOL_SIZE : MAX_POOL_SIZE;
        if (SHARED_EXECUTOR.getMaximumPoolSize() != targetMax) {
            SHARED_EXECUTOR.setMaximumPoolSize(targetMax);
        }
    }

    public static void setActivityHook(Runnable hook) {
        activityHook = hook;
    }

    public static int activeConnections() {
        return SHARED_EXECUTOR.getActiveCount();
    }

    public synchronized void start() throws IOException {
        if (running) return;
        serverSocket = new ServerSocket();
        serverSocket.setReuseAddress(true);
        if (bindAddress != null) {
            serverSocket.bind(new InetSocketAddress(bindAddress, port), 128);
        } else {
            serverSocket.bind(new InetSocketAddress(port), 128);
        }
        running = true;
        acceptThread = new Thread(this::acceptLoop, "PocketServer-Accept-" + getLocalPort());
        acceptThread.setDaemon(true);
        acceptThread.start();
    }

    public int getLocalPort() {
        return serverSocket != null ? serverSocket.getLocalPort() : port;
    }

    public boolean isRunning() {
        return running;
    }

    public synchronized void stop() {
        running = false;
        if (serverSocket != null) {
            try {
                serverSocket.close();
            } catch (IOException ignored) {
            }
            serverSocket = null;
        }
        if (acceptThread != null) {
            acceptThread.interrupt();
            acceptThread = null;
        }
    }

    private void acceptLoop() {
        while (running) {
            Socket socket;
            try {
                ServerSocket ss = serverSocket;
                if (ss == null) break;
                socket = ss.accept();
            } catch (IOException e) {
                if (!running) break;
                continue;
            }
            Runnable hook = activityHook;
            if (hook != null) {
                try {
                    hook.run();
                } catch (Throwable ignored) {
                }
            }
            try {
                executor.execute(() -> new Connection(socket, handler, clientTracker).run());
            } catch (RejectedExecutionException rejected) {
                sendBusy503(socket);
            }
        }
    }

    private static void sendBusy503(Socket socket) {
        try (Socket s = socket) {
            OutputStream out = s.getOutputStream();
            String body = "Server busy. Please try again in a few seconds.";
            String resp = "HTTP/1.1 503 Service Unavailable\r\n"
                    + "Server: PocketServer/2\r\n"
                    + "X-Content-Type-Options: nosniff\r\n"
                    + "Referrer-Policy: no-referrer\r\n"
                    + "Retry-After: 5\r\n"
                    + "Content-Type: text/plain; charset=utf-8\r\n"
                    + "Content-Length: " + body.length() + "\r\n"
                    + "Connection: close\r\n\r\n"
                    + body;
            out.write(resp.getBytes(StandardCharsets.ISO_8859_1));
            out.flush();
        } catch (IOException ignored) {
        }
    }

    private static ThreadPoolExecutor createSharedExecutor() {
        ThreadFactory factory = r -> {
            Thread t = new Thread(r, "PocketServer-Http-" + THREAD_NUM.getAndIncrement());
            t.setDaemon(true);
            return t;
        };
        ThreadPoolExecutor exec = new ThreadPoolExecutor(
                CORE_POOL_SIZE,
                MAX_POOL_SIZE,
                60L,
                TimeUnit.SECONDS,
                new SynchronousQueue<>(),
                factory
        );
        exec.allowCoreThreadTimeOut(true);
        return exec;
    }
}
