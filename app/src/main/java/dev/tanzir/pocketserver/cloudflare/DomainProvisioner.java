package dev.tanzir.pocketserver.cloudflare;

import android.content.Context;

import dev.tanzir.pocketserver.data.AppSettings;
import dev.tanzir.pocketserver.data.SecretStore;
import dev.tanzir.pocketserver.data.ShareConfig;
import dev.tanzir.pocketserver.http.ShareKind;

import java.io.IOException;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/**
 * Connects, syncs, and disconnects a Cloudflare domain + remotely-managed tunnel.
 */
public final class DomainProvisioner {
    public static final int PUBLIC_WEBSITE_LISTENER_PORT = 8090;

    public record SyncResult(String status, String tunnelToken, List<String> hostnames) {}

    private DomainProvisioner() {}

    public static DomainStore.DomainState connectDomain(
            Context context,
            String apiToken,
            CloudflareApi.ZoneInfo zone
    ) throws IOException {
        CloudflareApi api = new CloudflareApi(apiToken);
        AppSettings settings = new AppSettings(context);
        String tunnelName = "pocket-server-" + settings.getInstallShortId();

        String tunnelId = api.findExistingTunnelId(zone.accountId(), tunnelName);
        if (tunnelId.isEmpty()) {
            tunnelId = api.createTunnel(zone.accountId(), tunnelName);
        }
        String tunnelToken = api.getTunnelToken(zone.accountId(), tunnelId);

        SecretStore.put(context, SecretStore.CF_API_TOKEN, apiToken);
        SecretStore.put(context, SecretStore.CF_TUNNEL_TOKEN, tunnelToken);

        DomainStore.DomainState state = new DomainStore.DomainState(
                true, zone.accountId(), zone.id(), zone.name(),
                tunnelName, tunnelId, List.of()
        );
        new DomainStore(context).save(state);
        return state;
    }

    public static SyncResult syncRoutes(Context context, List<ShareConfig> shares, boolean useUnifiedWebsitePort) throws IOException {
        DomainStore store = new DomainStore(context);
        DomainStore.DomainState state = store.load(context);
        if (!state.connected() || state.tunnelId().isEmpty()) {
            return new SyncResult("Not set up", "", List.of());
        }
        String apiToken = SecretStore.get(context, SecretStore.CF_API_TOKEN);
        if (apiToken.isBlank()) {
            String existingTunnelToken = SecretStore.get(context, SecretStore.CF_TUNNEL_TOKEN);
            return new SyncResult("Connected", existingTunnelToken, state.managedHostnames());
        }

        CloudflareApi api = new CloudflareApi(apiToken);
        List<CloudflareApi.IngressRule> rules = new ArrayList<>();
        Set<String> desiredHosts = new LinkedHashSet<>();
        List<String> websiteHosts = new ArrayList<>();

        for (ShareConfig s : shares) {
            if (s.paused || !s.isPublicDomain()) continue;
            String host = s.hostname;
            if (!(host.equals(state.zoneName()) || host.endsWith("." + state.zoneName()))) continue;
            desiredHosts.add(host);
            int targetPort = (useUnifiedWebsitePort && s.kind == ShareKind.WEBSITE)
                    ? PUBLIC_WEBSITE_LISTENER_PORT : s.port;
            rules.add(new CloudflareApi.IngressRule(host, "http://127.0.0.1:" + targetPort, host));
            if (s.kind == ShareKind.WEBSITE) {
                websiteHosts.add(host);
            }
        }

        api.updateIngress(state.accountId(), state.tunnelId(), rules);

        // Sync DNS records (create/update desired, remove previously managed ones no longer used)
        for (String h : desiredHosts) {
            api.ensureProxiedCname(state.zoneId(), h, state.tunnelId());
        }
        for (String prev : state.managedHostnames()) {
            if (!desiredHosts.contains(prev)) {
                api.deleteManagedDnsRecords(state.zoneId(), prev);
            }
        }

        // Upsert Cache Rule for Website shares only
        if (!websiteHosts.isEmpty()) {
            try {
                api.upsertWebsiteCacheRule(state.zoneId(), websiteHosts);
                api.enableSmartTieredCacheBestEffort(state.zoneId());
            } catch (IOException ignored) {
            }
        }

        String tunnelToken = SecretStore.get(context, SecretStore.CF_TUNNEL_TOKEN);
        if (tunnelToken.isBlank()) {
            tunnelToken = api.getTunnelToken(state.accountId(), state.tunnelId());
            SecretStore.put(context, SecretStore.CF_TUNNEL_TOKEN, tunnelToken);
        }

        List<String> hostList = new ArrayList<>(desiredHosts);
        store.save(new DomainStore.DomainState(
                true, state.accountId(), state.zoneId(), state.zoneName(),
                state.tunnelName(), state.tunnelId(), hostList
        ));
        return new SyncResult("Connected", tunnelToken, hostList);
    }

    public static void disconnectDomain(Context context) throws IOException {
        DomainStore store = new DomainStore(context);
        DomainStore.DomainState state = store.load(context);
        String apiToken = SecretStore.get(context, SecretStore.CF_API_TOKEN);
        if (!apiToken.isBlank() && !state.zoneId().isEmpty()) {
            CloudflareApi api = new CloudflareApi(apiToken);
            // Delete only DNS records tagged pocket-server
            api.deleteManagedDnsRecords(state.zoneId(), null);
            if (!state.accountId().isEmpty() && !state.tunnelId().isEmpty()) {
                try {
                    api.deleteTunnel(state.accountId(), state.tunnelId());
                } catch (IOException ignored) {
                }
            }
        }
        SecretStore.remove(context, SecretStore.CF_API_TOKEN);
        SecretStore.remove(context, SecretStore.CF_TUNNEL_TOKEN);
        store.clear();
    }
}
