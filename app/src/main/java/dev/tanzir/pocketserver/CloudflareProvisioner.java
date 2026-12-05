package dev.tanzir.pocketserver;

import android.content.Context;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

final class CloudflareProvisioner {
    private CloudflareProvisioner() {}

    static Result sync(Context context, List<SiteConfig> sites) throws Exception {
        CloudflareConfig config = CloudflareConfig.load(context);
        if (!config.enabled) return new Result("Cloudflare is off", "");
        if (!config.hasAccountDetails()) {
            throw new IllegalStateException("Add the Cloudflare Account ID, Zone ID, and tunnel name.");
        }
        String apiToken = SecretStore.get(context, SecretStore.CF_API_TOKEN);
        if (apiToken.isBlank()) throw new IllegalStateException("Enter a Cloudflare API token.");

        CloudflareApi api = new CloudflareApi(apiToken);
        CloudflareApi.Zone zone = api.validateZone(config.accountId, config.zoneId);
        List<String> desired = desiredHostnames(sites, zone.name());

        if (config.tunnelId.isBlank()) {
            String tunnelId = api.createTunnel(config.accountId, config.tunnelName);
            config = config.withTunnel(tunnelId);
            config.save(context);
        }

        String tunnelToken = api.getTunnelToken(config.accountId, config.tunnelId);
        SecretStore.put(context, SecretStore.CF_TUNNEL_TOKEN, tunnelToken);

        // Update the origin mapping before publishing DNS for new routes.
        api.updateIngress(config.accountId, config.tunnelId, sites);
        api.syncDns(config.zoneId, config.tunnelId, config.managedHostnames, desired);

        config = config.afterSync(zone.name(), desired);
        config.save(context);
        return new Result(desired.isEmpty() ? "Routes synchronized; no public hostnames configured"
                : "Routes synchronized; " + desired.size() + (desired.size() == 1 ? " public site" : " public sites"),
                tunnelToken);
    }

    private static List<String> desiredHostnames(List<SiteConfig> sites, String zoneName) {
        Set<String> desired = new LinkedHashSet<>();
        for (SiteConfig site : sites) {
            if (!site.enabled || site.cloudflareHostname.isBlank()) continue;
            String hostname = SiteConfig.normalizeHostname(site.cloudflareHostname);
            if (!(hostname.equals(zoneName) || hostname.endsWith("." + zoneName))) {
                throw new IllegalArgumentException(hostname + " is outside the configured zone " + zoneName + ".");
            }
            desired.add(hostname);
        }
        return new ArrayList<>(desired);
    }

    record Result(String status, String tunnelToken) {}
}
