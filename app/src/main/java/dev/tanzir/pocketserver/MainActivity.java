package dev.tanzir.pocketserver;

import android.Manifest;
import android.content.BroadcastReceiver;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.content.res.ColorStateList;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.view.LayoutInflater;
import android.view.View;
import android.widget.TextView;

import androidx.activity.result.ActivityResultLauncher;
import androidx.activity.result.contract.ActivityResultContracts;
import androidx.annotation.Nullable;
import androidx.appcompat.app.AppCompatActivity;
import androidx.core.content.ContextCompat;

import com.google.android.material.button.MaterialButton;
import com.google.android.material.snackbar.Snackbar;

import java.util.List;

import dev.tanzir.pocketserver.databinding.ActivityMainBinding;

public final class MainActivity extends AppCompatActivity {
    private static final String TAILSCALE_PACKAGE = "com.tailscale.ipn";

    private ActivityMainBinding binding;
    private SharedPreferences preferences;
    private boolean receiverRegistered;
    private String shownError = "";

    private final ActivityResultLauncher<String> notificationPermission = registerForActivityResult(
            new ActivityResultContracts.RequestPermission(), granted -> startServiceAfterPermissionPrompt());

    private final ActivityResultLauncher<String> localNetworkPermission = registerForActivityResult(
            new ActivityResultContracts.RequestPermission(), granted -> {
                if (granted) requestNotificationOrStart();
                else {
                    preferences.edit().putBoolean(ServerPreferences.KEY_SHOULD_RUN, false).apply();
                    renderState();
                    showMessage("Local network access is required for LAN and Tailscale connections.");
                }
            });

    private final BroadcastReceiver stateReceiver = new BroadcastReceiver() {
        @Override
        public void onReceive(Context context, Intent intent) {
            renderState();
        }
    };

    @Override
    protected void onCreate(@Nullable Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        binding = ActivityMainBinding.inflate(getLayoutInflater());
        setContentView(binding.getRoot());
        preferences = ServerPreferences.get(this);
        SiteRepository.load(this); // Performs the v1.0 single-site migration once.

        binding.addSiteButton.setOnClickListener(view -> openSiteEditor(null));
        binding.serverButton.setOnClickListener(view -> toggleServer());
        binding.tailscaleButton.setOnClickListener(view -> openTailscale());
        binding.cloudflareButton.setOnClickListener(view ->
                startActivity(new Intent(this, CloudflareSettingsActivity.class)));
        reconcileRuntimeState();
        renderState();
    }

    @Override
    protected void onStart() {
        super.onStart();
        reconcileRuntimeState();
        IntentFilter filter = new IntentFilter(ServerService.ACTION_STATE_CHANGED);
        ContextCompat.registerReceiver(this, stateReceiver, filter, ContextCompat.RECEIVER_NOT_EXPORTED);
        receiverRegistered = true;
        renderState();
    }

    @Override
    protected void onStop() {
        if (receiverRegistered) {
            unregisterReceiver(stateReceiver);
            receiverRegistered = false;
        }
        super.onStop();
    }

    private void reconcileRuntimeState() {
        ServerRuntime runtime = ServerRuntime.load(this);
        boolean expectedToRun = preferences.getBoolean(ServerPreferences.KEY_SHOULD_RUN, false);
        if (!ServerService.isServiceCreated() && (runtime.serviceRunning || expectedToRun)) {
            ServerRuntime.empty().save(this);
            preferences.edit().putBoolean(ServerPreferences.KEY_SHOULD_RUN, false).apply();
        }
    }

    private void toggleServer() {
        boolean shouldRun = preferences.getBoolean(ServerPreferences.KEY_SHOULD_RUN, false);
        if (shouldRun) {
            startService(new Intent(this, ServerService.class).setAction(ServerService.ACTION_STOP));
            return;
        }

        List<SiteConfig> sites = SiteRepository.load(this);
        if (sites.stream().noneMatch(site -> site.enabled)) {
            showMessage(sites.isEmpty() ? "Add a site before starting Pocket Server."
                    : "Enable at least one site before starting.");
            if (sites.isEmpty()) openSiteEditor(null);
            return;
        }
        try {
            SiteRepository.validate(sites);
        } catch (IllegalArgumentException exception) {
            showMessage(exception.getMessage());
            return;
        }

        preferences.edit().putBoolean(ServerPreferences.KEY_SHOULD_RUN, true).apply();
        renderState();
        if (Build.VERSION.SDK_INT >= 37
                && ContextCompat.checkSelfPermission(this, Manifest.permission.ACCESS_LOCAL_NETWORK)
                != PackageManager.PERMISSION_GRANTED) {
            localNetworkPermission.launch(Manifest.permission.ACCESS_LOCAL_NETWORK);
        } else {
            requestNotificationOrStart();
        }
    }

    private void requestNotificationOrStart() {
        if (Build.VERSION.SDK_INT >= 33
                && ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS)
                != PackageManager.PERMISSION_GRANTED) {
            notificationPermission.launch(Manifest.permission.POST_NOTIFICATIONS);
        } else {
            startServiceAfterPermissionPrompt();
        }
    }

    private void startServiceAfterPermissionPrompt() {
        Intent start = new Intent(this, ServerService.class).setAction(ServerService.ACTION_START);
        ContextCompat.startForegroundService(this, start);
    }

    private void renderState() {
        List<SiteConfig> sites = SiteRepository.load(this);
        ServerRuntime runtime = ServerRuntime.load(this);
        boolean shouldRun = preferences.getBoolean(ServerPreferences.KEY_SHOULD_RUN, false);
        boolean starting = shouldRun && !runtime.serviceRunning;

        int runningCount = 0;
        for (ServerRuntime.SiteState state : runtime.sites.values()) if (state.running) runningCount++;
        binding.statusText.setText(runtime.serviceRunning ? R.string.status_running
                : starting ? R.string.status_starting : R.string.status_stopped);
        int dotColor = ContextCompat.getColor(this,
                runtime.serviceRunning ? R.color.mint_500 : R.color.ink_600);
        binding.statusDot.setBackgroundTintList(ColorStateList.valueOf(dotColor));
        if (runtime.serviceRunning) {
            binding.statusDetailText.setText(runningCount + (runningCount == 1
                    ? " site is available. Edits apply live."
                    : " sites are available. Edits apply live."));
        } else if (starting) {
            binding.statusDetailText.setText("Opening listeners and refreshing remote routes…");
        } else {
            binding.statusDetailText.setText(sites.isEmpty()
                    ? getString(R.string.add_first_site)
                    : sites.size() + (sites.size() == 1 ? " site configured." : " sites configured."));
        }

        renderSites(sites, runtime);
        renderTailscale(runtime);
        renderCloudflare(runtime);

        binding.serverButton.setText(shouldRun ? R.string.stop_server : R.string.start_server);
        binding.serverButton.setEnabled(!starting || ServerService.isServiceCreated());

        if (!runtime.globalError.isBlank() && !runtime.globalError.equals(shownError)) {
            shownError = runtime.globalError;
            showMessage(runtime.globalError);
        }
    }

    private void renderSites(List<SiteConfig> sites, ServerRuntime runtime) {
        binding.sitesContainer.removeAllViews();
        binding.emptySitesText.setVisibility(sites.isEmpty() ? View.VISIBLE : View.GONE);
        LayoutInflater inflater = LayoutInflater.from(this);
        for (SiteConfig site : sites) {
            View card = inflater.inflate(R.layout.site_card, binding.sitesContainer, false);
            TextView name = card.findViewById(R.id.siteNameText);
            TextView status = card.findViewById(R.id.siteStatusText);
            TextView folder = card.findViewById(R.id.siteFolderText);
            TextView local = card.findViewById(R.id.localAddressText);
            TextView tailscale = card.findViewById(R.id.tailscaleAddressText);
            TextView cloudflare = card.findViewById(R.id.cloudflareAddressText);
            TextView error = card.findViewById(R.id.siteErrorText);
            MaterialButton copy = card.findViewById(R.id.copySiteButton);
            MaterialButton open = card.findViewById(R.id.openSiteButton);
            MaterialButton edit = card.findViewById(R.id.editSiteButton);

            ServerRuntime.SiteState state = runtime.sites.get(site.id);
            boolean running = state != null && state.running;
            name.setText(site.name);
            status.setText(!site.enabled ? "PAUSED" : running ? "RUNNING" : "STOPPED");
            status.setTextColor(ContextCompat.getColor(this,
                    running ? R.color.green_800 : R.color.ink_600));
            folder.setText(site.folderName + "  •  port " + site.port
                    + (site.uploadsAllowed ? "  •  uploads on" : "  •  read-only"));
            setAddress(local, "LAN", state == null ? "" : state.localUrl);
            setAddress(tailscale, "TAILSCALE", state == null ? "" : state.tailscaleUrl);
            setAddress(cloudflare, "INTERNET", state == null ? "" : state.cloudflareUrl);

            String siteError = state == null ? "" : state.error;
            error.setVisibility(siteError.isBlank() ? View.GONE : View.VISIBLE);
            error.setText(siteError);
            String bestAddress = bestAddress(state);
            copy.setEnabled(!bestAddress.isBlank());
            open.setEnabled(!bestAddress.isBlank());
            copy.setOnClickListener(view -> copyAddress(site.name, bestAddress));
            open.setOnClickListener(view -> openAddress(bestAddress));
            edit.setOnClickListener(view -> openSiteEditor(site.id));
            binding.sitesContainer.addView(card);
        }
    }

    private void renderTailscale(ServerRuntime runtime) {
        String address = runtime.tailscaleAddress;
        if (address.isBlank()) address = NetworkAddresses.findTailscaleAddress();
        boolean connected = address != null && !address.isBlank();
        binding.tailscaleStatusText.setText(connected
                ? "Connected as " + address + ". Every running site has a private Tailscale URL."
                : getString(R.string.tailscale_not_connected));
        binding.tailscaleButton.setText(connected ? "Open" : getString(R.string.setup));
    }

    private void renderCloudflare(ServerRuntime runtime) {
        CloudflareConfig config = CloudflareConfig.load(this);
        String status = runtime.cloudflareStatus;
        if (status.isBlank()) {
            status = config.enabled ? "Configured. Start the server to connect and synchronize routes."
                    : getString(R.string.cloudflare_not_configured);
        }
        binding.cloudflareStatusText.setText(status);
    }

    private void openSiteEditor(@Nullable String id) {
        Intent editor = new Intent(this, SiteEditorActivity.class);
        if (id != null) editor.putExtra(SiteEditorActivity.EXTRA_SITE_ID, id);
        startActivity(editor);
    }

    private void openTailscale() {
        Intent launch = getPackageManager().getLaunchIntentForPackage(TAILSCALE_PACKAGE);
        if (launch != null) {
            startActivity(launch);
            return;
        }
        try {
            startActivity(new Intent(Intent.ACTION_VIEW,
                    Uri.parse("market://details?id=" + TAILSCALE_PACKAGE)));
        } catch (Exception exception) {
            openAddress("https://tailscale.com/download/android");
        }
    }

    private void copyAddress(String siteName, String address) {
        if (address.isBlank()) return;
        ClipboardManager clipboard = (ClipboardManager) getSystemService(CLIPBOARD_SERVICE);
        clipboard.setPrimaryClip(ClipData.newPlainText(siteName + " address", address));
        showMessage("Address copied");
    }

    private void openAddress(String address) {
        if (address == null || address.isBlank()) return;
        try {
            startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse(address)));
        } catch (Exception exception) {
            showMessage("No browser is available to open this address.");
        }
    }

    private static void setAddress(TextView view, String label, String address) {
        boolean visible = address != null && !address.isBlank();
        view.setVisibility(visible ? View.VISIBLE : View.GONE);
        if (visible) view.setText(label + "  " + address);
    }

    private static String bestAddress(@Nullable ServerRuntime.SiteState state) {
        if (state == null || !state.running) return "";
        if (!state.cloudflareUrl.isBlank()) return state.cloudflareUrl;
        if (!state.tailscaleUrl.isBlank()) return state.tailscaleUrl;
        return state.localUrl;
    }

    private void showMessage(String message) {
        Snackbar.make(binding.getRoot(), message, Snackbar.LENGTH_LONG).show();
    }
}
