package dev.tanzir.pocketserver;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Intent;
import android.content.SharedPreferences;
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
import androidx.documentfile.provider.DocumentFile;

import dev.tanzir.pocketserver.data.PasswordHasher;
import dev.tanzir.pocketserver.http.AssetProvider;
import dev.tanzir.pocketserver.http.AuthGate;
import dev.tanzir.pocketserver.http.HttpServer;
import dev.tanzir.pocketserver.http.Pages;
import dev.tanzir.pocketserver.http.Router;
import dev.tanzir.pocketserver.http.SafStorage;
import dev.tanzir.pocketserver.http.ShareDescriptor;

import java.io.File;
import java.util.LinkedHashMap;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

public final class ServerService extends Service {
    static final String ACTION_START = "dev.tanzir.pocketserver.action.START";
    static final String ACTION_RELOAD = "dev.tanzir.pocketserver.action.RELOAD";
    static final String ACTION_STOP = "dev.tanzir.pocketserver.action.STOP";
    static final String ACTION_STATE_CHANGED = "dev.tanzir.pocketserver.action.STATE_CHANGED";

    private static final String CHANNEL_ID = "running_server";
    private static final int NOTIFICATION_ID = 1001;

    private final ExecutorService lifecycleExecutor = Executors.newSingleThreadExecutor();
    private final Map<String, RunningSite> runningSites = new LinkedHashMap<>();
    private static volatile boolean serviceCreated;

    private CloudflareConnector cloudflareConnector;
    private ConnectivityManager connectivityManager;
    private ConnectivityManager.NetworkCallback networkCallback;
    private PowerManager.WakeLock wakeLock;
    private WifiManager.WifiLock wifiLock;
    private volatile String cloudflareStatus = "";
    private volatile String globalError = "";

    @Override
    public void onCreate() {
        super.onCreate();
        serviceCreated = true;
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
        connectivityManager.registerDefaultNetworkCallback(networkCallback);
        ServerRuntime.empty().save(this);
        createNotificationChannel();
    }

    static boolean isServiceCreated() {
        return serviceCreated;
    }

    static void requestReload(android.content.Context context) {
        if (!ServerPreferences.get(context).getBoolean(ServerPreferences.KEY_SHOULD_RUN, false)) return;
        Intent reload = new Intent(context, ServerService.class).setAction(ACTION_RELOAD);
        context.startService(reload);
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        String action = intent == null ? ACTION_START : intent.getAction();
        if (ACTION_STOP.equals(action)) {
            lifecycleExecutor.execute(this::stopEverything);
            return START_NOT_STICKY;
        }

        SharedPreferences preferences = ServerPreferences.get(this);
        if (!preferences.getBoolean(ServerPreferences.KEY_SHOULD_RUN, false)) {
            stopSelf();
            return START_NOT_STICKY;
        }

        int foregroundType = Build.VERSION.SDK_INT >= 34
                ? ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE : 0;
        ServiceCompat.startForeground(
                this,
                NOTIFICATION_ID,
                buildNotification(ACTION_RELOAD.equals(action) ? "Applying site changes…" : "Starting sites…"),
                foregroundType);
        lifecycleExecutor.execute(this::syncAll);
        return START_STICKY;
    }

    private synchronized void syncAll() {
        List<SiteConfig> desiredSites;
        try {
            desiredSites = SiteRepository.load(this);
            SiteRepository.validate(desiredSites);
            globalError = "";
        } catch (Exception exception) {
            globalError = message(exception, "Saved site settings could not be loaded.");
            publishRuntime(List.of());
            return;
        }

        Map<String, SiteConfig> desiredById = new LinkedHashMap<>();
        for (SiteConfig site : desiredSites) desiredById.put(site.id, site);

        // Stop only removed, disabled, or changed listeners. Unchanged sites never blink.
        for (String id : List.copyOf(runningSites.keySet())) {
            RunningSite running = runningSites.get(id);
            SiteConfig desired = desiredById.get(id);
            if (desired == null || !desired.enabled || !running.config.serverEquivalent(desired)) {
                running.server.stop();
                runningSites.remove(id);
            }
        }

        Map<String, String> errors = new LinkedHashMap<>();
        for (SiteConfig site : desiredSites) {
            if (!site.enabled || runningSites.containsKey(site.id)) continue;
            try {
                Uri treeUri = Uri.parse(site.treeUri);
                DocumentFile root = DocumentFile.fromTreeUri(this, treeUri);
                if (root == null || !root.exists() || !root.isDirectory()) {
                    throw new IllegalStateException("Folder access was lost. Edit the site and choose its folder again.");
                }
                PasswordHasher.HashResult hashed = site.password.isEmpty()
                        ? new PasswordHasher.HashResult("", "")
                        : PasswordHasher.hash(site.password);
                ShareDescriptor descriptor = ShareDescriptor.folder(
                        site.id, site.name, "", hashed.saltBase64(), hashed.hashBase64(),
                        site.uploadsAllowed, false);
                SafStorage storage = new SafStorage(this, treeUri, site.folderName);
                File sessionsDir = new File(getFilesDir(), "sessions");
                File activityDir = new File(getFilesDir(), "activity");
                File uploadsState = new File(getFilesDir(), "uploads.json");
                AuthGate authGate = new AuthGate(descriptor, sessionsDir);
                Pages pages = new Pages(AssetProvider.forAndroid(this));
                Router router = new Router(descriptor, storage, authGate, pages,
                        activityDir, uploadsState, getCacheDir());
                router.uploadHandler().cleanupStale();
                HttpServer server = new HttpServer(site.port, router);
                server.start();
                runningSites.put(site.id, new RunningSite(site, server));
            } catch (Exception exception) {
                errors.put(site.id, message(exception, "This site could not start."));
            }
        }

        if (!runningSites.isEmpty()) acquireLocks();
        else releaseLocks();

        List<SiteConfig> activeSites = new ArrayList<>();
        for (RunningSite running : runningSites.values()) activeSites.add(running.config);
        syncCloudflare(activeSites);
        publishRuntime(desiredSites, errors);

        if (runningSites.isEmpty()) {
            globalError = errors.isEmpty() ? "Enable at least one configured site." : "No site could start.";
            ServerPreferences.get(this).edit()
                    .putBoolean(ServerPreferences.KEY_SHOULD_RUN, false)
                    .apply();
            publishRuntime(desiredSites, errors);
            cloudflareConnector.stop();
            stopForeground(STOP_FOREGROUND_REMOVE);
            stopSelf();
        } else {
            updateNotification(runningSites.size() + (runningSites.size() == 1 ? " site running" : " sites running"));
        }
    }

    private void syncCloudflare(List<SiteConfig> sites) {
        CloudflareConfig config = CloudflareConfig.load(this);
        if (!config.enabled) {
            cloudflareConnector.stop();
            cloudflareStatus = "Off";
            return;
        }
        try {
            CloudflareProvisioner.Result result = CloudflareProvisioner.sync(this, sites);
            cloudflareConnector.ensureRunning(result.tunnelToken());
            cloudflareStatus = result.status() + "; connector running";
        } catch (Exception exception) {
            cloudflareStatus = "Error: " + message(exception, "Cloudflare could not connect.");
            // If a previous route exists, keep its connector alive while the account/API issue is repaired.
            try {
                String existingToken = SecretStore.get(this, SecretStore.CF_TUNNEL_TOKEN);
                if (!existingToken.isBlank()) cloudflareConnector.ensureRunning(existingToken);
            } catch (Exception ignored) {
                cloudflareConnector.stop();
            }
        }
    }

    private void refreshCloudflareNetwork() {
        if (cloudflareConnector == null || !CloudflareConfig.load(this).enabled) return;
        try {
            if (!cloudflareConnector.refreshNetwork()) return;
            cloudflareStatus = "Routes synchronized; connector reconnected after network change";
        } catch (Exception exception) {
            cloudflareStatus = "Error: " + message(exception, "Cloudflare could not reconnect.");
        }
        try {
            publishRuntime(SiteRepository.load(this));
        } catch (Exception ignored) {
        }
    }

    private void publishRuntime(List<SiteConfig> sites) {
        publishRuntime(sites, new LinkedHashMap<>());
    }

    private void publishRuntime(List<SiteConfig> sites, Map<String, String> errors) {
        String lan = NetworkAddresses.findLanAddress();
        String tailscale = NetworkAddresses.findTailscaleAddress();
        CloudflareConfig cloudflare = CloudflareConfig.load(this);
        boolean cloudflareAvailable = cloudflare.enabled && cloudflareConnector.isRunning();
        Map<String, ServerRuntime.SiteState> states = new LinkedHashMap<>();
        for (SiteConfig site : sites) {
            boolean running = runningSites.containsKey(site.id);
            String error = errors.getOrDefault(site.id, "");
            String localUrl = running ? NetworkAddresses.httpUrl(lan, site.port) : "";
            String tailscaleUrl = running ? NetworkAddresses.httpUrl(tailscale, site.port) : "";
            String cloudflareUrl = running && cloudflareAvailable
                    && cloudflare.managedHostnames.contains(site.cloudflareHostname)
                    ? "https://" + site.cloudflareHostname + "/" : "";
            states.put(site.id, new ServerRuntime.SiteState(
                    site.id, running, error, localUrl, tailscaleUrl, cloudflareUrl));
        }
        new ServerRuntime(!runningSites.isEmpty(), globalError,
                lan == null ? "" : lan,
                tailscale == null ? "" : tailscale,
                cloudflareStatus,
                states).save(this);
        sendBroadcast(new Intent(ACTION_STATE_CHANGED).setPackage(getPackageName()));
    }

    private synchronized void stopEverything() {
        for (RunningSite running : runningSites.values()) running.server.stop();
        runningSites.clear();
        cloudflareConnector.stop();
        cloudflareStatus = "";
        globalError = "";
        releaseLocks();
        ServerPreferences.get(this).edit()
                .putBoolean(ServerPreferences.KEY_SHOULD_RUN, false)
                .apply();
        ServerRuntime.empty().save(this);
        sendBroadcast(new Intent(ACTION_STATE_CHANGED).setPackage(getPackageName()));
        stopForeground(STOP_FOREGROUND_REMOVE);
        stopSelf();
    }

    private void acquireLocks() {
        if (wakeLock == null) {
            PowerManager powerManager = (PowerManager) getSystemService(POWER_SERVICE);
            wakeLock = powerManager.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "PocketServer:HttpServer");
            wakeLock.setReferenceCounted(false);
            wakeLock.acquire();
        }
        if (wifiLock == null) {
            WifiManager wifiManager = (WifiManager) getApplicationContext().getSystemService(WIFI_SERVICE);
            wifiLock = wifiManager.createWifiLock(WifiManager.WIFI_MODE_FULL_HIGH_PERF, "PocketServer:Wifi");
            wifiLock.setReferenceCounted(false);
            wifiLock.acquire();
        }
    }

    private void releaseLocks() {
        if (wakeLock != null && wakeLock.isHeld()) wakeLock.release();
        if (wifiLock != null && wifiLock.isHeld()) wifiLock.release();
        wakeLock = null;
        wifiLock = null;
    }

    private void createNotificationChannel() {
        if (Build.VERSION.SDK_INT < 26) return;
        NotificationChannel channel = new NotificationChannel(
                CHANNEL_ID,
                getString(R.string.notification_channel_name),
                NotificationManager.IMPORTANCE_LOW);
        channel.setDescription(getString(R.string.notification_channel_description));
        getSystemService(NotificationManager.class).createNotificationChannel(channel);
    }

    private Notification buildNotification(String summary) {
        Intent openIntent = new Intent(this, MainActivity.class)
                .addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP);
        PendingIntent openPendingIntent = PendingIntent.getActivity(
                this, 1, openIntent, PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);

        Intent stopIntent = new Intent(this, ServerService.class).setAction(ACTION_STOP);
        PendingIntent stopPendingIntent = PendingIntent.getService(
                this, 2, stopIntent, PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);

        return new NotificationCompat.Builder(this, CHANNEL_ID)
                .setSmallIcon(R.drawable.ic_server)
                .setContentTitle(getString(R.string.notification_title))
                .setContentText(summary)
                .setContentIntent(openPendingIntent)
                .setOngoing(true)
                .setSilent(true)
                .setCategory(NotificationCompat.CATEGORY_SERVICE)
                .addAction(0, getString(R.string.notification_stop), stopPendingIntent)
                .build();
    }

    private void updateNotification(String summary) {
        getSystemService(NotificationManager.class).notify(NOTIFICATION_ID, buildNotification(summary));
    }

    @Override
    public void onDestroy() {
        for (RunningSite running : runningSites.values()) running.server.stop();
        runningSites.clear();
        if (cloudflareConnector != null) cloudflareConnector.stop();
        if (connectivityManager != null && networkCallback != null) {
            try {
                connectivityManager.unregisterNetworkCallback(networkCallback);
            } catch (IllegalArgumentException ignored) {
            }
        }
        releaseLocks();
        serviceCreated = false;
        ServerRuntime.empty().save(this);
        lifecycleExecutor.shutdownNow();
        super.onDestroy();
    }

    @Nullable
    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }

    private static String message(Exception exception, String fallback) {
        String value = exception.getMessage();
        return value == null || value.isBlank() ? fallback : value;
    }

    private record RunningSite(SiteConfig config, HttpServer server) {}
}
