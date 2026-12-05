package dev.tanzir.pocketserver;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.content.pm.ServiceInfo;
import android.net.ConnectivityManager;
import android.net.LinkProperties;
import android.net.Network;
import android.net.Uri;
import android.net.wifi.WifiManager;
import android.os.Build;
import android.os.IBinder;
import android.os.PowerManager;

import androidx.annotation.Nullable;
import androidx.core.app.NotificationCompat;
import androidx.core.app.ServiceCompat;
import androidx.core.content.ContextCompat;
import androidx.documentfile.provider.DocumentFile;

import dev.tanzir.pocketserver.app.ServerState;
import dev.tanzir.pocketserver.data.AppSettings;
import dev.tanzir.pocketserver.data.Reach;
import dev.tanzir.pocketserver.data.ShareConfig;
import dev.tanzir.pocketserver.data.ShareRepository;
import dev.tanzir.pocketserver.http.AssetProvider;
import dev.tanzir.pocketserver.http.AuthGate;
import dev.tanzir.pocketserver.http.HttpServer;
import dev.tanzir.pocketserver.http.Pages;
import dev.tanzir.pocketserver.http.ReachClassifier;
import dev.tanzir.pocketserver.http.Router;
import dev.tanzir.pocketserver.http.SafStorage;
import dev.tanzir.pocketserver.http.ShareDescriptor;

import java.io.File;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

public final class ServerService extends Service {
    public static final String ACTION_SYNC = "dev.tanzir.pocketserver.action.SYNC";
    public static final String ACTION_PAUSE_ALL = "dev.tanzir.pocketserver.action.PAUSE_ALL";
    public static final String ACTION_STATE_CHANGED = "dev.tanzir.pocketserver.action.STATE_CHANGED";

    public static final String CHANNEL_RUNNING = "running_server";
    public static final String CHANNEL_UPLOADS = "uploads";
    public static final String CHANNEL_ATTENTION = "attention";
    private static final int NOTIFICATION_ID = 1001;

    private final ExecutorService lifecycleExecutor = Executors.newSingleThreadExecutor();
    private final Map<String, RunningShare> runningShares = new LinkedHashMap<>();
    private static volatile boolean serviceCreated;

    private CloudflareConnector cloudflareConnector;
    private ConnectivityManager connectivityManager;
    private ConnectivityManager.NetworkCallback networkCallback;
    private PowerManager.WakeLock wakeLock;
    private WifiManager.WifiLock wifiLock;
    private volatile String cloudflareStatus = "";
    private volatile String globalError = "";
    private volatile long startedAtMs = 0L;

    public static void sync(Context context) {
        Context app = context.getApplicationContext();
        ShareRepository repo = new ShareRepository(app);
        if (repo.hasActiveShares()) {
            Intent intent = new Intent(app, ServerService.class).setAction(ACTION_SYNC);
            if (serviceCreated) {
                app.startService(intent);
            } else {
                ContextCompat.startForegroundService(app, intent);
            }
        } else if (serviceCreated) {
            Intent intent = new Intent(app, ServerService.class).setAction(ACTION_SYNC);
            app.startService(intent);
        } else {
            publishStoppedState(app);
        }
    }

    public static void pauseAll(Context context) {
        Context app = context.getApplicationContext();
        new ShareRepository(app).pauseAll();
        if (serviceCreated) {
            app.startService(new Intent(app, ServerService.class).setAction(ACTION_PAUSE_ALL));
        } else {
            publishStoppedState(app);
        }
    }

    public static boolean isServiceCreated() {
        return serviceCreated;
    }

    @Override
    public void onCreate() {
        super.onCreate();
        serviceCreated = true;
        startedAtMs = System.currentTimeMillis();
        cloudflareConnector = new CloudflareConnector(this);
        connectivityManager = getSystemService(ConnectivityManager.class);
        networkCallback = new ConnectivityManager.NetworkCallback() {
            @Override
            public void onAvailable(Network network) {
                lifecycleExecutor.execute(ServerService.this::refreshCloudflareNetwork);
            }

            @Override
            public void onLinkPropertiesChanged(Network network, LinkProperties linkProperties) {
                lifecycleExecutor.execute(ServerService.this::refreshCloudflareNetwork);
            }
        };
        if (connectivityManager != null) {
            try {
                connectivityManager.registerDefaultNetworkCallback(networkCallback);
            } catch (Exception ignored) {
            }
        }
        createNotificationChannels();
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        String action = intent == null ? ACTION_SYNC : intent.getAction();
        if (ACTION_PAUSE_ALL.equals(action)) {
            lifecycleExecutor.execute(() -> {
                new ShareRepository(this).pauseAll();
                stopEverything();
            });
            return START_NOT_STICKY;
        }

        int foregroundType = Build.VERSION.SDK_INT >= 34
                ? ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE : 0;
        ServiceCompat.startForeground(
                this,
                NOTIFICATION_ID,
                buildNotification("Starting…"),
                foregroundType);
        lifecycleExecutor.execute(this::syncAll);
        return START_STICKY;
    }

    private synchronized void syncAll() {
        ShareRepository repo = new ShareRepository(this);
        ShareRepository.StoreData store = repo.load();
        List<ShareConfig> desiredShares = store.shares();
        String ownerName = store.ownerName();
        long now = System.currentTimeMillis();

        // Automatically pause expired shares
        boolean anyExpired = false;
        List<ShareConfig> checked = new ArrayList<>(desiredShares.size());
        for (ShareConfig s : desiredShares) {
            if (!s.paused && s.expiresAt != null && s.expiresAt > 0 && now >= s.expiresAt) {
                ShareConfig.Builder b = s.toBuilder();
                b.paused = true;
                ShareConfig pausedShare = b.build();
                checked.add(pausedShare);
                anyExpired = true;
                postAttentionNotification(s.name + " expired and is now paused.");
            } else {
                checked.add(s);
            }
        }
        if (anyExpired) {
            repo.writeAll(new ShareRepository.StoreData(ShareRepository.SCHEMA_VERSION, ownerName, checked));
            desiredShares = checked;
        }

        Map<String, ShareConfig> desiredById = new LinkedHashMap<>();
        for (ShareConfig s : desiredShares) desiredById.put(s.id, s);

        // Stop only removed, paused, or changed listeners
        for (String id : List.copyOf(runningShares.keySet())) {
            RunningShare running = runningShares.get(id);
            ShareConfig desired = desiredById.get(id);
            if (desired == null || desired.paused || !running.config.serverEquivalent(desired)) {
                running.server.stop();
                runningShares.remove(id);
            }
        }

        Map<String, String> errors = new LinkedHashMap<>();
        File sessionsDir = new File(getFilesDir(), "sessions");
        File activityDir = new File(getFilesDir(), "activity");
        File uploadsState = new File(getFilesDir(), "uploads.json");
        Pages pages = new Pages(AssetProvider.forAndroid(this));

        for (ShareConfig share : desiredShares) {
            if (share.paused || runningShares.containsKey(share.id)) continue;
            try {
                Uri treeUri = Uri.parse(share.treeUri);
                DocumentFile root = DocumentFile.fromTreeUri(this, treeUri);
                if (root == null || !root.exists() || !root.isDirectory()) {
                    throw new IllegalStateException("Folder access was lost. Edit the share and pick its folder again.");
                }
                ShareDescriptor descriptor = share.toDescriptor(ownerName, BuildConfig.VERSION_NAME);
                SafStorage storage = new SafStorage(this, treeUri, share.folderLabel);
                AuthGate authGate = new AuthGate(descriptor, sessionsDir);
                Router router = new Router(descriptor, storage, authGate, pages,
                        activityDir, uploadsState, getCacheDir());
                router.setReachPredicate(req -> ReachClassifier.isAllowed(share.reach, ReachClassifier.classify(req)));
                router.setGuestDownloadRecorder(guestId -> repo.recordGuestLinkDownload(share.id, guestId));
                router.uploadHandler().cleanupStale();

                HttpServer server = new HttpServer(share.port, router);
                server.start();
                runningShares.put(share.id, new RunningShare(share, server, router));
            } catch (Exception e) {
                errors.put(share.id, message(e, "This share could not start."));
            }
        }

        if (!runningShares.isEmpty()) {
            acquireLocks();
            syncCloudflare(desiredShares);
            publishState(desiredShares, errors);
            int count = runningShares.size();
            String summary = errors.isEmpty()
                    ? (count == 1 ? "1 share live" : count + " shares live")
                    : (errors.size() == 1 ? "1 share needs attention" : errors.size() + " shares need attention");
            updateNotification(summary);
        } else {
            stopEverything();
        }
    }

    private void syncCloudflare(List<ShareConfig> shares) {
        CloudflareConfig config = CloudflareConfig.load(this);
        if (!config.enabled) {
            cloudflareConnector.stop();
            cloudflareStatus = "Off";
            return;
        }
        List<SiteConfig> legacyShim = new ArrayList<>();
        for (ShareConfig s : shares) {
            if (!s.paused && s.isPublicDomain()) {
                legacyShim.add(new SiteConfig(s.id, s.name, s.treeUri, s.folderLabel,
                        s.port, "", s.allowUploads, true, s.hostname));
            }
        }
        try {
            CloudflareProvisioner.Result result = CloudflareProvisioner.sync(this, legacyShim);
            cloudflareConnector.ensureRunning(result.tunnelToken());
            cloudflareStatus = "Connected";
        } catch (Exception e) {
            cloudflareStatus = "Error: " + message(e, "Cloudflare could not connect.");
            try {
                String existing = dev.tanzir.pocketserver.data.SecretStore.get(
                        this, dev.tanzir.pocketserver.data.SecretStore.CF_TUNNEL_TOKEN);
                if (!existing.isBlank()) cloudflareConnector.ensureRunning(existing);
            } catch (Exception ignored) {
                cloudflareConnector.stop();
            }
        }
    }

    private void refreshCloudflareNetwork() {
        if (cloudflareConnector == null || !CloudflareConfig.load(this).enabled) return;
        try {
            if (cloudflareConnector.refreshNetwork()) {
                cloudflareStatus = "Connected";
            }
        } catch (Exception e) {
            cloudflareStatus = "Error: " + message(e, "Cloudflare could not reconnect.");
        }
        publishState(new ShareRepository(this).listShares(), new LinkedHashMap<>());
    }

    private void publishState(List<ShareConfig> shares, Map<String, String> errors) {
        String lan = NetworkAddresses.findLanAddress();
        String tailscale = NetworkAddresses.findTailscaleAddress();
        CloudflareConfig cf = CloudflareConfig.load(this);
        boolean cfRunning = cf.enabled && cloudflareConnector != null && cloudflareConnector.isRunning();

        Map<String, ServerState.ShareRuntime> map = new LinkedHashMap<>();
        for (ShareConfig s : shares) {
            boolean live = runningShares.containsKey(s.id);
            String err = errors.getOrDefault(s.id, "");
            String lanUrl = live ? NetworkAddresses.httpUrl(lan, s.port) : "";
            String tsUrl = live && (s.reach == Reach.TAILNET || s.reach == Reach.PUBLIC)
                    ? NetworkAddresses.httpUrl(tailscale, s.port) : "";
            String pubUrl = live && s.isPublicDomain() && cfRunning
                    ? "https://" + s.hostname + "/" : "";
            map.put(s.id, new ServerState.ShareRuntime(s.id, live, err, lanUrl, tsUrl, pubUrl));
        }

        ServerState.RouteStatus wifiSt = (lan != null && !lan.isBlank())
                ? ServerState.RouteStatus.LIVE : ServerState.RouteStatus.IDLE;
        ServerState.RouteStatus tsSt = (tailscale != null && !tailscale.isBlank())
                ? ServerState.RouteStatus.LIVE : ServerState.RouteStatus.IDLE;
        ServerState.RouteStatus netSt = cfRunning
                ? ServerState.RouteStatus.LIVE
                : (cf.enabled ? ServerState.RouteStatus.WARN : ServerState.RouteStatus.IDLE);

        ServerState.get().update(ServerState.withMap(
                !runningShares.isEmpty(), false, globalError,
                lan, "", tailscale,
                cfRunning, cf.zoneName, cloudflareStatus,
                "", "",
                wifiSt, "",
                tsSt, "",
                netSt, cloudflareStatus,
                startedAtMs, -1, 0f, false, false, "",
                map
        ));
        sendBroadcast(new Intent(ACTION_STATE_CHANGED).setPackage(getPackageName()));
    }

    private static void publishStoppedState(Context context) {
        String lan = NetworkAddresses.findLanAddress();
        String tailscale = NetworkAddresses.findTailscaleAddress();
        CloudflareConfig cf = CloudflareConfig.load(context);
        ServerState.get().update(ServerState.withMap(
                false, false, "",
                lan, "", tailscale,
                false, cf.zoneName, "",
                "", "",
                (lan != null && !lan.isBlank()) ? ServerState.RouteStatus.LIVE : ServerState.RouteStatus.IDLE, "",
                (tailscale != null && !tailscale.isBlank()) ? ServerState.RouteStatus.LIVE : ServerState.RouteStatus.IDLE, "",
                ServerState.RouteStatus.IDLE, "",
                0L, -1, 0f, false, false, "",
                new LinkedHashMap<>()
        ));
    }

    private synchronized void stopEverything() {
        for (RunningShare r : runningShares.values()) r.server.stop();
        runningShares.clear();
        if (cloudflareConnector != null) cloudflareConnector.stop();
        cloudflareStatus = "";
        globalError = "";
        releaseLocks();
        publishStoppedState(this);
        sendBroadcast(new Intent(ACTION_STATE_CHANGED).setPackage(getPackageName()));
        stopForeground(STOP_FOREGROUND_REMOVE);
        stopSelf();
    }

    private void acquireLocks() {
        if (wakeLock == null) {
            PowerManager pm = (PowerManager) getSystemService(POWER_SERVICE);
            if (pm != null) {
                wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "PocketServer:HttpServer");
                wakeLock.setReferenceCounted(false);
                wakeLock.acquire(60L * 60L * 1000L);
            }
        }
        AppSettings settings = new AppSettings(this);
        if (settings.isKeepWifiAwake() && wifiLock == null) {
            WifiManager wm = (WifiManager) getApplicationContext().getSystemService(WIFI_SERVICE);
            if (wm != null) {
                wifiLock = wm.createWifiLock(WifiManager.WIFI_MODE_FULL_HIGH_PERF, "PocketServer:Wifi");
                wifiLock.setReferenceCounted(false);
                wifiLock.acquire();
            }
        }
    }

    private void releaseLocks() {
        if (wakeLock != null && wakeLock.isHeld()) wakeLock.release();
        if (wifiLock != null && wifiLock.isHeld()) wifiLock.release();
        wakeLock = null;
        wifiLock = null;
    }

    private void createNotificationChannels() {
        if (Build.VERSION.SDK_INT < 26) return;
        NotificationManager nm = getSystemService(NotificationManager.class);
        if (nm == null) return;
        NotificationChannel running = new NotificationChannel(
                CHANNEL_RUNNING, getString(R.string.notification_channel_name),
                NotificationManager.IMPORTANCE_LOW);
        running.setDescription(getString(R.string.notification_channel_description));
        nm.createNotificationChannel(running);

        nm.createNotificationChannel(new NotificationChannel(
                CHANNEL_UPLOADS, "Uploads", NotificationManager.IMPORTANCE_DEFAULT));
        nm.createNotificationChannel(new NotificationChannel(
                CHANNEL_ATTENTION, "Attention", NotificationManager.IMPORTANCE_DEFAULT));
    }

    private void postAttentionNotification(String message) {
        NotificationManager nm = getSystemService(NotificationManager.class);
        if (nm == null) return;
        Notification n = new NotificationCompat.Builder(this, CHANNEL_ATTENTION)
                .setSmallIcon(R.drawable.ic_server)
                .setContentTitle(getString(R.string.app_name))
                .setContentText(message)
                .setAutoCancel(true)
                .build();
        nm.notify((int) (System.currentTimeMillis() & 0xFFFF), n);
    }

    private Notification buildNotification(String summary) {
        Intent openIntent = new Intent(this, dev.tanzir.pocketserver.ui.MainActivity.class)
                .addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP);
        PendingIntent openPi = PendingIntent.getActivity(
                this, 1, openIntent, PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);

        Intent pauseIntent = new Intent(this, ServerService.class).setAction(ACTION_PAUSE_ALL);
        PendingIntent pausePi = PendingIntent.getService(
                this, 2, pauseIntent, PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);

        return new NotificationCompat.Builder(this, CHANNEL_RUNNING)
                .setSmallIcon(R.drawable.ic_server)
                .setContentTitle(getString(R.string.notification_title))
                .setContentText(summary)
                .setContentIntent(openPi)
                .setOngoing(true)
                .setSilent(true)
                .setCategory(NotificationCompat.CATEGORY_SERVICE)
                .addAction(0, getString(R.string.notification_stop), pausePi)
                .addAction(0, getString(R.string.notification_open), openPi)
                .build();
    }

    private void updateNotification(String summary) {
        NotificationManager nm = getSystemService(NotificationManager.class);
        if (nm != null) nm.notify(NOTIFICATION_ID, buildNotification(summary));
    }

    @Override
    public void onDestroy() {
        for (RunningShare r : runningShares.values()) r.server.stop();
        runningShares.clear();
        if (cloudflareConnector != null) cloudflareConnector.stop();
        if (connectivityManager != null && networkCallback != null) {
            try {
                connectivityManager.unregisterNetworkCallback(networkCallback);
            } catch (IllegalArgumentException ignored) {
            }
        }
        releaseLocks();
        serviceCreated = false;
        lifecycleExecutor.shutdownNow();
        super.onDestroy();
    }

    @Nullable
    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }

    private static String message(Exception e, String fallback) {
        String m = e.getMessage();
        return m == null || m.isBlank() ? fallback : m;
    }

    private record RunningShare(ShareConfig config, HttpServer server, Router router) {}
}
