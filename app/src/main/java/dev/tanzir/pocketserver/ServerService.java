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
import android.os.SystemClock;

import androidx.annotation.Nullable;
import androidx.core.app.NotificationCompat;
import androidx.core.app.ServiceCompat;
import androidx.core.content.ContextCompat;
import androidx.documentfile.provider.DocumentFile;

import dev.tanzir.pocketserver.app.ServerState;
import dev.tanzir.pocketserver.cloudflare.CloudflareApi;
import dev.tanzir.pocketserver.cloudflare.DomainProvisioner;
import dev.tanzir.pocketserver.cloudflare.DomainStore;
import dev.tanzir.pocketserver.cloudflare.QuickTunnel;
import dev.tanzir.pocketserver.data.AppSettings;
import dev.tanzir.pocketserver.data.Reach;
import dev.tanzir.pocketserver.data.SecretStore;
import dev.tanzir.pocketserver.data.ShareConfig;
import dev.tanzir.pocketserver.data.ShareRepository;
import dev.tanzir.pocketserver.http.ActivityLog;
import dev.tanzir.pocketserver.http.AssetProvider;
import dev.tanzir.pocketserver.http.AuthGate;
import dev.tanzir.pocketserver.http.HttpServer;
import dev.tanzir.pocketserver.http.Pages;
import dev.tanzir.pocketserver.http.ReachClassifier;
import dev.tanzir.pocketserver.http.Request;
import dev.tanzir.pocketserver.http.Router;
import dev.tanzir.pocketserver.http.SafStorage;
import dev.tanzir.pocketserver.http.ShareDescriptor;
import dev.tanzir.pocketserver.http.ShareKind;
import dev.tanzir.pocketserver.http.UploadHandler;
import dev.tanzir.pocketserver.service.HealthMonitor;
import dev.tanzir.pocketserver.service.RouteMonitor;
import dev.tanzir.pocketserver.service.UptimeLog;
import dev.tanzir.pocketserver.functions.AndroidScopedDb;
import dev.tanzir.pocketserver.functions.FunctionExecutor;
import dev.tanzir.pocketserver.functions.FunctionHostBridge;
import dev.tanzir.pocketserver.functions.IsolatedFunctionClient;
import dev.tanzir.pocketserver.website.AndroidFormStore;
import dev.tanzir.pocketserver.website.DeployController;
import dev.tanzir.pocketserver.website.FormHandler;
import dev.tanzir.pocketserver.website.GitHubPoller;
import dev.tanzir.pocketserver.website.HostRoutedListener;
import dev.tanzir.pocketserver.website.ReleaseManager;
import dev.tanzir.pocketserver.website.SafReleaseImporter;
import dev.tanzir.pocketserver.website.WebsiteExtension;
import dev.tanzir.pocketserver.website.WebsiteHandler;

import android.content.SharedPreferences;
import java.io.File;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;

public final class ServerService extends Service {
    public static final String ACTION_SYNC = "dev.tanzir.pocketserver.action.SYNC";
    public static final String ACTION_PAUSE_ALL = "dev.tanzir.pocketserver.action.PAUSE_ALL";
    public static final String ACTION_STATE_CHANGED = "dev.tanzir.pocketserver.action.STATE_CHANGED";

    public static final String CHANNEL_RUNNING = "running_server";
    public static final String CHANNEL_UPLOADS = "uploads";
    public static final String CHANNEL_ATTENTION = "attention";
    public static final String CHANNEL_MESSAGES = "messages";
    private static final int NOTIFICATION_ID = 1001;
    private static final long BATTERY_WAKELOCK_IDLE_MS = 5L * 60L * 1000L;

    private final ScheduledExecutorService lifecycleExecutor = Executors.newSingleThreadScheduledExecutor();
    private final Map<String, RunningShare> runningShares = new LinkedHashMap<>();
    private final RouteMonitor routeMonitor = new RouteMonitor();
    private static final Map<String, WebsiteExtension> activeWebsites = new ConcurrentHashMap<>();
    private static volatile boolean serviceCreated;

    private CloudflareConnector cloudflareConnector;
    private QuickTunnel quickTunnel;
    private HostRoutedListener hostRoutedListener;
    private AndroidFormStore formStore;
    private FunctionExecutor functionExecutor;
    private final Map<String, AndroidScopedDb> scopedDbs = new ConcurrentHashMap<>();
    private HealthMonitor healthMonitor;
    private UptimeLog uptimeLog;
    private ConnectivityManager connectivityManager;
    private ConnectivityManager.NetworkCallback networkCallback;
    private PowerManager.WakeLock wakeLock;
    private WifiManager.WifiLock wifiLock;

    private volatile String cloudflareStatus = "";
    private volatile String globalError = "";
    private volatile long startedAtMs = 0L;
    private volatile long lastTrafficAtMs = 0L;
    private volatile boolean notifiedRouteWarn = false;
    private volatile boolean wasPlugged = false;
    private volatile String recoveryLine = "";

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

    @Nullable
    public static DeployController.DeployCode generateDeployCode(String shareId) {
        WebsiteExtension ext = activeWebsites.get(shareId);
        return ext != null ? ext.deployController().generateDeployCode() : null;
    }

    public static void notifyWebsitePublished(Context context, ShareConfig share, int releaseNum,
                                              ReleaseManager.ReleaseDiff diff, String sourceLabel, boolean isRollback) {
        Context app = context.getApplicationContext();
        File activityDir = new File(app.getFilesDir(), "activity");
        ActivityLog log = new ActivityLog(activityDir, share.id);
        if (isRollback) {
            log.record(ActivityLog.EventType.ROLLED_BACK,
                    "Rolled back to release " + releaseNum, "Phone", "local", String.valueOf(releaseNum));
        } else {
            log.record(ActivityLog.EventType.PUBLISHED,
                    "Release " + releaseNum + " published from " + sourceLabel, "Phone", "local", String.valueOf(releaseNum));
        }
        if (share.isPublicDomain()) {
            Executors.newSingleThreadExecutor().execute(() -> {
                try {
                    DomainStore.DomainState ds = new DomainStore(app).load(app);
                    String token = SecretStore.get(app, SecretStore.CF_API_TOKEN);
                    if (ds.connected() && !ds.zoneId().isEmpty() && !token.isBlank()) {
                        CloudflareApi api = new CloudflareApi(token);
                        List<String> paths = isRollback || diff == null ? null : diff.allChangedOrRemoved();
                        api.purgeCache(ds.zoneId(), share.hostname, paths);
                    }
                } catch (Exception ignored) {
                }
            });
        }
    }

    public static String getGitHubLastChecked(Context context, String shareId) {
        SharedPreferences prefs = context.getSharedPreferences("github_poller", MODE_PRIVATE);
        long ts = prefs.getLong("checked_" + shareId, 0L);
        String err = prefs.getString("err_" + shareId, "");
        if (!err.isEmpty()) return "Error: " + err;
        if (ts <= 0L) return "Not checked yet";
        long mins = Math.max(0, (System.currentTimeMillis() - ts) / 60_000L);
        if (mins == 0) return "Just now";
        if (mins == 1) return "1 minute ago";
        if (mins < 60) return mins + " minutes ago";
        long hrs = mins / 60;
        return hrs == 1 ? "1 hour ago" : hrs + " hours ago";
    }

    public static void pollGitHubForShare(Context context, ShareConfig share) {
        if (share == null || share.kind != ShareKind.WEBSITE || share.githubRepo.isEmpty()) return;
        Context app = context.getApplicationContext();
        SharedPreferences prefs = app.getSharedPreferences("github_poller", MODE_PRIVATE);
        try {
            String lastSha = prefs.getString("sha_" + share.id, "");
            String ghToken = SecretStore.get(app, "github_token_" + share.id);
            ReleaseManager rm = new ReleaseManager(new File(app.getFilesDir(), "sites"), share.id);
            GitHubPoller poller = new GitHubPoller();
            GitHubPoller.PollResult res = poller.poll(
                    share.githubRepo, share.githubBranch, share.githubFolder,
                    ghToken, lastSha, rm, share.githubAutoPublish, share.releasesToKeep);
            prefs.edit()
                    .putLong("checked_" + share.id, System.currentTimeMillis())
                    .putString("err_" + share.id, "")
                    .apply();
            if (res.updated() && res.release() != null) {
                prefs.edit().putString("sha_" + share.id, res.sha()).apply();
                ActivityLog log = new ActivityLog(new File(app.getFilesDir(), "activity"), share.id);
                log.record(ActivityLog.EventType.GITHUB_PULL,
                        "Pulled " + res.release().sourceDetail(), "GitHub", "the internet", res.sha());
                if (res.published()) {
                    ReleaseManager.ReleaseDiff diff = rm.diffAgainstLive(res.release().n());
                    notifyWebsitePublished(app, share, res.release().n(), diff, "GitHub", false);
                }
            }
        } catch (Exception e) {
            prefs.edit()
                    .putLong("checked_" + share.id, System.currentTimeMillis())
                    .putString("err_" + share.id, e.getMessage() == null ? "Pull failed" : e.getMessage())
                    .apply();
        }
    }

    @Override
    public void onCreate() {
        super.onCreate();
        serviceCreated = true;
        startedAtMs = System.currentTimeMillis();
        lastTrafficAtMs = startedAtMs;

        cloudflareConnector = new CloudflareConnector(this);
        quickTunnel = new QuickTunnel(this);
        formStore = new AndroidFormStore(this);
        functionExecutor = new FunctionExecutor(new IsolatedFunctionClient(this));
        uptimeLog = new UptimeLog(getFilesDir());

        long bootTimeMs = System.currentTimeMillis() - SystemClock.elapsedRealtime();
        UptimeLog.RecoveryInfo recovery = uptimeLog.recordStart(startedAtMs, bootTimeMs);
        if (recovery != null) {
            recoveryLine = "Came back by itself after " + recovery.cause() + ".";
            File activityDir = new File(getFilesDir(), "activity");
            for (ShareConfig s : new ShareRepository(this).listShares()) {
                new ActivityLog(activityDir, s.id).recordRecovered(recovery.cause());
            }
        }

        healthMonitor = new HealthMonitor(this, (snap, newlyHot) -> {
            boolean slow = new AppSettings(this).isSlowWhenHot() && snap.isHot();
            HttpServer.setThermalSlowdown(slow);
            if (newlyHot && slow) {
                postAttentionNotification("Phone is warm. Pausing uploads and zips until it cools.");
            }
            if (wasPlugged && !snap.plugged()) {
                uptimeLog.recordEvent(UptimeLog.EV_POWER_OFF, System.currentTimeMillis());
            } else if (!wasPlugged && snap.plugged()) {
                uptimeLog.recordEvent(UptimeLog.EV_POWER_ON, System.currentTimeMillis());
            }
            wasPlugged = snap.plugged();
            updateWakeLockPolicy();
            lifecycleExecutor.execute(() ->
                    publishState(new ShareRepository(this).listShares(), new LinkedHashMap<>()));
        });
        healthMonitor.start();

        HttpServer.setActivityHook(() -> {
            lastTrafficAtMs = System.currentTimeMillis();
            updateWakeLockPolicy();
        });

        connectivityManager = getSystemService(ConnectivityManager.class);
        networkCallback = new ConnectivityManager.NetworkCallback() {
            @Override
            public void onAvailable(Network network) {
                uptimeLog.recordEvent(UptimeLog.EV_WIFI_UP, System.currentTimeMillis());
                lifecycleExecutor.execute(() -> {
                    refreshCloudflareNetwork();
                    runRouteProbe();
                });
            }

            @Override
            public void onLost(Network network) {
                uptimeLog.recordEvent(UptimeLog.EV_WIFI_DOWN, System.currentTimeMillis());
            }

            @Override
            public void onLinkPropertiesChanged(Network network, LinkProperties linkProperties) {
                lifecycleExecutor.execute(() -> {
                    refreshCloudflareNetwork();
                    runRouteProbe();
                });
            }
        };
        if (connectivityManager != null) {
            try {
                connectivityManager.registerDefaultNetworkCallback(networkCallback);
            } catch (Exception ignored) {
            }
        }
        createNotificationChannels();

        // 60-second heartbeat & wake lock check
        lifecycleExecutor.scheduleWithFixedDelay(() -> {
            if (!runningShares.isEmpty()) {
                uptimeLog.recordBeat(System.currentTimeMillis());
                updateWakeLockPolicy();
            }
        }, 60, 60, TimeUnit.SECONDS);

        // Periodic 5-minute route health probe
        lifecycleExecutor.scheduleWithFixedDelay(this::runRouteProbe, 15, 300, TimeUnit.SECONDS);
        // Periodic 15-minute GitHub repository poll for configured websites
        lifecycleExecutor.scheduleWithFixedDelay(this::runGitHubPolls, 60, 900, TimeUnit.SECONDS);
        // Periodic 6-hour cleanup of stale upload parts & expired sessions
        lifecycleExecutor.scheduleWithFixedDelay(this::runCleanup, 6, 6, TimeUnit.HOURS);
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

    private boolean isThermalSlowdownActive() {
        return healthMonitor != null && healthMonitor.isHot() && new AppSettings(this).isSlowWhenHot();
    }

    private synchronized void syncAll() {
        ShareRepository repo = new ShareRepository(this);
        ShareRepository.StoreData store = repo.load();
        List<ShareConfig> desiredShares = store.shares();
        String ownerName = store.ownerName();
        long now = System.currentTimeMillis();

        boolean anyExpired = false;
        List<ShareConfig> checked = new ArrayList<>(desiredShares.size());
        for (ShareConfig s : desiredShares) {
            if (!s.paused && s.expiresAt != null && s.expiresAt > 0 && now >= s.expiresAt) {
                ShareConfig.Builder b = s.toBuilder();
                b.paused = true;
                checked.add(b.build());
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

        for (String id : List.copyOf(runningShares.keySet())) {
            RunningShare running = runningShares.get(id);
            ShareConfig desired = desiredById.get(id);
            if (desired == null || desired.paused || !running.config.serverEquivalent(desired)) {
                running.server.stop();
                runningShares.remove(id);
                activeWebsites.remove(id);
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
                Uri treeUri = share.treeUri.isEmpty() ? null : Uri.parse(share.treeUri);
                dev.tanzir.pocketserver.http.ShareStorage storage;
                if (share.forwardLocalPort >= 1024 && treeUri == null) {
                    storage = new dev.tanzir.pocketserver.http.FileStorage(new File(getCacheDir(), "proxy_" + share.id));
                } else {
                    DocumentFile root = treeUri == null ? null : DocumentFile.fromTreeUri(this, treeUri);
                    if (root == null || !root.exists() || !root.isDirectory()) {
                        throw new IllegalStateException("Folder access was lost. Edit the share and pick its folder again.");
                    }
                    storage = new SafStorage(this, treeUri, share.folderLabel);
                }
                ShareDescriptor descriptor = share.toDescriptor(ownerName, BuildConfig.VERSION_NAME);
                AuthGate authGate = new AuthGate(descriptor, sessionsDir);
                Router router = new Router(descriptor, storage, authGate, pages,
                        activityDir, uploadsState, getCacheDir());
                router.setReachPredicate(req -> ReachClassifier.isAllowed(share.reach, ReachClassifier.classify(req)));
                router.setHotSupplier(this::isThermalSlowdownActive);
                router.setGuestDownloadRecorder(guestId -> repo.recordGuestLinkDownload(share.id, guestId));
                router.uploadHandler().setListener(new UploadHandler.UploadListener() {
                    @Override
                    public void onUploadComplete(String shareId, String finalName, String finalPath, Request request) {
                        if (share.kind == ShareKind.DROPBOX) {
                            postUploadNotification(share.id, share.name + ": " + finalName + " received");
                        }
                    }

                    @Override
                    public void onStorageMutated() {
                        router.listingHandler().invalidateSearchIndex();
                    }
                });
                router.uploadHandler().cleanupStale();

                if (share.kind == ShareKind.WEBSITE) {
                    ReleaseManager rm = new ReleaseManager(new File(getFilesDir(), "sites"), share.id);
                    boolean liveMode = ShareConfig.CONTENT_MODE_LIVE.equals(share.contentMode);
                    if (!liveMode && rm.loadManifest().live() == 0 && !share.treeUri.isEmpty()) {
                        try {
                            ReleaseManager.ReleaseMeta first = SafReleaseImporter.importSafFolder(
                                    this, treeUri, rm, share.folderLabel, null);
                            rm.publish(first.n(), share.releasesToKeep);
                        } catch (Exception ignored) {
                        }
                    }
                    WebsiteHandler wh = new WebsiteHandler(rm, liveMode);
                    FormHandler fh = new FormHandler(formStore);
                    fh.setListener((submission, req) -> {
                        router.activityLog().record(ActivityLog.EventType.FORM,
                                "New message on " + submission.form(), req, submission.form());
                        postMessageNotification(share.id,
                                share.name + ": new message from " + submission.senderDisplay());
                    });
                    DeployController dc = new DeployController(
                            rm, wh,
                            () -> {
                                ShareConfig cur = repo.find(share.id);
                                return cur != null && cur.internetDeploys;
                            },
                            () -> {
                                ShareConfig cur = repo.find(share.id);
                                return cur != null ? cur.deployTokenHash : "";
                            },
                            () -> {
                                ShareConfig cur = repo.find(share.id);
                                return cur != null ? cur.releasesToKeep : 10;
                            },
                            () -> {
                                ShareConfig cur = repo.find(share.id);
                                return (cur != null && !cur.githubRepo.isEmpty())
                                        ? (cur.githubRepo + " (" + cur.githubBranch + ")") : "";
                            },
                            System::currentTimeMillis
                    );
                    dc.setPublishCallback((relNum, diff, sourceLabel, isRollback) -> {
                        ShareConfig cur = repo.find(share.id);
                        notifyWebsitePublished(this, cur != null ? cur : share, relNum, diff, sourceLabel, isRollback);
                    });
                    WebsiteExtension ext = new WebsiteExtension(wh, fh, dc);
                    ext.enableFunctions(rm, functionExecutor, () -> {
                        AndroidScopedDb db = scopedDbs.computeIfAbsent(share.id,
                                k -> new AndroidScopedDb(new File(new File(getFilesDir(), "sites/" + k), "site.db")));
                        return new FunctionHostBridge(share.id, db, formStore,
                                (sid, msg) -> postMessageNotification(sid, share.name + ": " + msg));
                    });
                    router.setExtensionHandler(ext);
                    activeWebsites.put(share.id, ext);
                }

                HttpServer server = new HttpServer(share.port, router);
                server.start();
                runningShares.put(share.id, new RunningShare(share, server, router));
            } catch (Exception e) {
                errors.put(share.id, message(e, "This share could not start."));
            }
        }

        if (!runningShares.isEmpty()) {
            syncHostRoutedListener(pages);
            acquireWifiLockIfEnabled();
            updateWakeLockPolicy();
            syncCloudflare(desiredShares);
            syncQuickTunnel(desiredShares);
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
        DomainStore.DomainState ds = new DomainStore(this).load(this);
        if (!ds.connected()) {
            cloudflareConnector.stop();
            cloudflareStatus = "Not set up";
            return;
        }
        try {
            DomainProvisioner.SyncResult res = DomainProvisioner.syncRoutes(this, shares, true);
            if (!res.tunnelToken().isBlank()) {
                cloudflareConnector.ensureRunning(res.tunnelToken());
            }
            cloudflareStatus = res.status();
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

    private void syncQuickTunnel(List<ShareConfig> shares) {
        ShareConfig quickShare = null;
        for (ShareConfig s : shares) {
            if (!s.paused && s.isQuickTunnel() && runningShares.containsKey(s.id)) {
                quickShare = s;
                break;
            }
        }
        if (quickShare == null) {
            quickTunnel.stop();
            return;
        }
        quickTunnel.ensureRunning(quickShare.id, quickShare.port, (shareId, url) ->
                lifecycleExecutor.execute(() ->
                        publishState(new ShareRepository(this).listShares(), new LinkedHashMap<>())));
    }

    private void runRouteProbe() {
        if (runningShares.isEmpty()) return;
        String lan = NetworkAddresses.findLanAddress();
        String ts = NetworkAddresses.findTailscaleAddress();
        DomainStore.DomainState ds = new DomainStore(this).load(this);

        String lanProbe = "";
        String tsProbe = "";
        String pubProbe = "";
        for (RunningShare r : runningShares.values()) {
            if (lanProbe.isEmpty() && lan != null && !lan.isBlank()) {
                lanProbe = NetworkAddresses.httpUrl(lan, r.config.port);
            }
            if (tsProbe.isEmpty() && ts != null && !ts.isBlank()
                    && (r.config.reach == Reach.TAILNET || r.config.reach == Reach.PUBLIC)) {
                tsProbe = NetworkAddresses.httpUrl(ts, r.config.port);
            }
            if (pubProbe.isEmpty() && r.config.isPublicDomain() && ds.connected()) {
                pubProbe = "https://" + r.config.hostname + "/";
            } else if (pubProbe.isEmpty() && r.config.isQuickTunnel() && !quickTunnel.currentUrl().isEmpty()) {
                pubProbe = quickTunnel.currentUrl();
            }
        }

        routeMonitor.checkAll(this, lanProbe, tsProbe, pubProbe, ds.connected());
        long now = System.currentTimeMillis();
        if (!notifiedRouteWarn && routeMonitor.internet().failingLongerThan(10L * 60_000L, now)) {
            notifiedRouteWarn = true;
            postAttentionNotification("Public route hasn't answered for 10 minutes.");
        } else if (routeMonitor.internet().status() == ServerState.RouteStatus.LIVE) {
            notifiedRouteWarn = false;
        }
        publishState(new ShareRepository(this).listShares(), new LinkedHashMap<>());
    }

    private void syncHostRoutedListener(Pages pages) {
        Map<String, HttpServer.RequestHandler> hostMap = new LinkedHashMap<>();
        for (RunningShare r : runningShares.values()) {
            if (r.config.isPublicDomain()) {
                hostMap.put(r.config.hostname, r.router::route);
            }
        }
        if (hostMap.isEmpty()) {
            if (hostRoutedListener != null) {
                hostRoutedListener.stop();
                hostRoutedListener = null;
            }
            return;
        }
        if (hostRoutedListener == null) {
            hostRoutedListener = new HostRoutedListener(DomainProvisioner.PUBLIC_WEBSITE_LISTENER_PORT, pages);
            try {
                hostRoutedListener.start();
            } catch (Exception ignored) {
            }
        }
        hostRoutedListener.replaceAll(hostMap);
    }

    private void runGitHubPolls() {
        for (RunningShare r : List.copyOf(runningShares.values())) {
            if (r.config.kind == ShareKind.WEBSITE && !r.config.githubRepo.isEmpty()) {
                pollGitHubForShare(this, r.config);
            }
        }
    }

    private void runCleanup() {
        for (RunningShare r : runningShares.values()) {
            r.router.uploadHandler().cleanupStale();
            r.router.authGate().cleanupExpired();
        }
    }

    private void refreshCloudflareNetwork() {
        DomainStore.DomainState ds = new DomainStore(this).load(this);
        if (cloudflareConnector == null || !ds.connected()) return;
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
        DomainStore.DomainState ds = new DomainStore(this).load(this);
        boolean cfRunning = ds.connected() && cloudflareConnector != null && cloudflareConnector.isRunning();
        String qUrl = quickTunnel != null ? quickTunnel.currentUrl() : "";
        String qId = quickTunnel != null ? quickTunnel.currentShareId() : "";
        HealthMonitor.HealthSnapshot hs = healthMonitor != null ? healthMonitor.snapshot() : null;

        Map<String, ServerState.ShareRuntime> map = new LinkedHashMap<>();
        for (ShareConfig s : shares) {
            boolean live = runningShares.containsKey(s.id);
            String err = errors.getOrDefault(s.id, "");
            String lanUrl = live ? NetworkAddresses.httpUrl(lan, s.port) : "";
            String tsUrl = live && (s.reach == Reach.TAILNET || s.reach == Reach.PUBLIC)
                    ? NetworkAddresses.httpUrl(tailscale, s.port) : "";
            String pubUrl = "";
            if (live && s.isPublicDomain() && cfRunning) {
                pubUrl = "https://" + s.hostname + "/";
            } else if (live && s.isQuickTunnel() && s.id.equals(qId) && !qUrl.isEmpty()) {
                pubUrl = qUrl;
            }
            map.put(s.id, new ServerState.ShareRuntime(s.id, live, err, lanUrl, tsUrl, pubUrl));
        }

        ServerState.RouteStatus wifiSt = RouteMonitor.isLocalNetworkPermissionDenied(this)
                ? ServerState.RouteStatus.ERROR
                : (routeMonitor.wifi().status() != ServerState.RouteStatus.IDLE
                ? routeMonitor.wifi().status()
                : ((lan != null && !lan.isBlank()) ? ServerState.RouteStatus.LIVE : ServerState.RouteStatus.IDLE));

        ServerState.RouteStatus tsSt = routeMonitor.tailscale().status() != ServerState.RouteStatus.IDLE
                ? routeMonitor.tailscale().status()
                : ((tailscale != null && !tailscale.isBlank()) ? ServerState.RouteStatus.LIVE : ServerState.RouteStatus.IDLE);

        ServerState.RouteStatus netSt = routeMonitor.internet().status() != ServerState.RouteStatus.IDLE
                ? routeMonitor.internet().status()
                : ((cfRunning || !qUrl.isEmpty()) ? ServerState.RouteStatus.LIVE
                : (ds.connected() ? ServerState.RouteStatus.WARN : ServerState.RouteStatus.IDLE));

        ServerState.get().update(ServerState.withMap(
                !runningShares.isEmpty(), false, globalError,
                lan, "", tailscale,
                cfRunning, ds.zoneName(), cloudflareStatus,
                qUrl, qId,
                wifiSt, routeMonitor.wifi().reason(),
                tsSt, routeMonitor.tailscale().reason(),
                netSt, routeMonitor.internet().reason(),
                startedAtMs,
                hs != null ? hs.levelPct() : -1,
                hs != null ? hs.tempC() : 0f,
                hs != null && hs.chargeLimitActive(),
                hs != null && hs.isHot(),
                recoveryLine,
                map
        ));
        sendBroadcast(new Intent(ACTION_STATE_CHANGED).setPackage(getPackageName()));
    }

    private static void publishStoppedState(Context context) {
        String lan = NetworkAddresses.findLanAddress();
        String tailscale = NetworkAddresses.findTailscaleAddress();
        DomainStore.DomainState ds = new DomainStore(context).load(context);
        ServerState.RouteStatus wifiSt = RouteMonitor.isLocalNetworkPermissionDenied(context)
                ? ServerState.RouteStatus.ERROR
                : ((lan != null && !lan.isBlank()) ? ServerState.RouteStatus.LIVE : ServerState.RouteStatus.IDLE);
        ServerState.get().update(ServerState.withMap(
                false, false, "",
                lan, "", tailscale,
                false, ds.zoneName(), "",
                "", "",
                wifiSt, "",
                (tailscale != null && !tailscale.isBlank()) ? ServerState.RouteStatus.LIVE : ServerState.RouteStatus.IDLE, "",
                ServerState.RouteStatus.IDLE, "",
                0L, -1, 0f, false, false, "",
                new LinkedHashMap<>()
        ));
    }

    private synchronized void stopEverything() {
        for (RunningShare r : runningShares.values()) r.server.stop();
        runningShares.clear();
        activeWebsites.clear();
        if (hostRoutedListener != null) {
            hostRoutedListener.stop();
            hostRoutedListener = null;
        }
        if (cloudflareConnector != null) cloudflareConnector.stop();
        if (quickTunnel != null) quickTunnel.stop();
        if (uptimeLog != null) uptimeLog.recordCleanStop(System.currentTimeMillis());
        cloudflareStatus = "";
        globalError = "";
        releaseLocks();
        publishStoppedState(this);
        sendBroadcast(new Intent(ACTION_STATE_CHANGED).setPackage(getPackageName()));
        stopForeground(STOP_FOREGROUND_REMOVE);
        stopSelf();
    }

    /**
     * Wake lock policy (06-android-spec):
     * Hold a partial wake lock while plugged in, OR while connections are active / within 5 min of last traffic.
     * Release when on battery after 5 minutes idle.
     */
    private synchronized void updateWakeLockPolicy() {
        if (runningShares.isEmpty()) {
            releaseWakeLock();
            return;
        }
        boolean plugged = healthMonitor != null && healthMonitor.isPluggedIn();
        boolean activeTraffic = HttpServer.activeConnections() > 0
                || (System.currentTimeMillis() - lastTrafficAtMs) < BATTERY_WAKELOCK_IDLE_MS;
        if (plugged || activeTraffic) {
            if (wakeLock == null) {
                PowerManager pm = (PowerManager) getSystemService(POWER_SERVICE);
                if (pm != null) {
                    wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "PocketServer:HttpServer");
                    wakeLock.setReferenceCounted(false);
                }
            }
            if (wakeLock != null && !wakeLock.isHeld()) {
                wakeLock.acquire(10L * 60L * 1000L);
            }
        } else {
            releaseWakeLock();
        }
    }

    private synchronized void releaseWakeLock() {
        if (wakeLock != null && wakeLock.isHeld()) {
            wakeLock.release();
        }
        wakeLock = null;
    }

    private synchronized void acquireWifiLockIfEnabled() {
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

    private synchronized void releaseLocks() {
        releaseWakeLock();
        if (wifiLock != null && wifiLock.isHeld()) wifiLock.release();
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
        nm.createNotificationChannel(new NotificationChannel(
                CHANNEL_MESSAGES, "Messages", NotificationManager.IMPORTANCE_DEFAULT));
    }

    private void postUploadNotification(String shareId, String text) {
        NotificationManager nm = getSystemService(NotificationManager.class);
        if (nm == null) return;
        Notification n = new NotificationCompat.Builder(this, CHANNEL_UPLOADS)
                .setSmallIcon(R.drawable.ic_server)
                .setContentTitle(getString(R.string.app_name))
                .setContentText(text)
                .setGroup("uploads_" + shareId)
                .setAutoCancel(true)
                .build();
        nm.notify((int) (System.currentTimeMillis() & 0x7FFF), n);
    }

    private void postMessageNotification(String shareId, String text) {
        NotificationManager nm = getSystemService(NotificationManager.class);
        if (nm == null) return;
        Intent inboxIntent = new Intent(this, dev.tanzir.pocketserver.ui.FormInboxActivity.class)
                .putExtra(dev.tanzir.pocketserver.ui.FormInboxActivity.EXTRA_SHARE_ID, shareId);
        PendingIntent pi = PendingIntent.getActivity(
                this, shareId.hashCode() & 0x7FFF, inboxIntent,
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
        Notification n = new NotificationCompat.Builder(this, CHANNEL_MESSAGES)
                .setSmallIcon(R.drawable.ic_server)
                .setContentTitle(getString(R.string.app_name))
                .setContentText(text)
                .setContentIntent(pi)
                .setAutoCancel(true)
                .build();
        nm.notify((int) ((System.currentTimeMillis() & 0x7FFF) + 49152), n);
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
        nm.notify((int) ((System.currentTimeMillis() & 0x7FFF) + 32768), n);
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
        activeWebsites.clear();
        if (hostRoutedListener != null) {
            hostRoutedListener.stop();
            hostRoutedListener = null;
        }
        if (formStore != null) formStore.close();
        for (AndroidScopedDb db : scopedDbs.values()) db.close();
        scopedDbs.clear();
        if (cloudflareConnector != null) cloudflareConnector.stop();
        if (quickTunnel != null) quickTunnel.stop();
        if (healthMonitor != null) healthMonitor.stop();
        HttpServer.setActivityHook(null);
        HttpServer.setThermalSlowdown(false);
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
