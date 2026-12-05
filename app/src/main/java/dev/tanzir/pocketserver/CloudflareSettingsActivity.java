package dev.tanzir.pocketserver;

import android.os.Bundle;
import android.view.View;

import androidx.annotation.Nullable;
import androidx.appcompat.app.AppCompatActivity;

import com.google.android.material.snackbar.Snackbar;

import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

import dev.tanzir.pocketserver.databinding.ActivityCloudflareSettingsBinding;

public final class CloudflareSettingsActivity extends AppCompatActivity {
    private ActivityCloudflareSettingsBinding binding;
    private final ExecutorService executor = Executors.newSingleThreadExecutor();

    @Override
    protected void onCreate(@Nullable Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        binding = ActivityCloudflareSettingsBinding.inflate(getLayoutInflater());
        setContentView(binding.getRoot());
        populate();
        binding.enabledSwitch.setOnCheckedChangeListener((button, checked) -> setFieldsEnabled(checked));
        binding.saveButton.setOnClickListener(view -> save());
    }

    private void populate() {
        CloudflareConfig config = CloudflareConfig.load(this);
        config.save(this);
        binding.enabledSwitch.setChecked(config.enabled);
        binding.accountInput.setText(config.accountId);
        binding.zoneInput.setText(config.zoneId);
        binding.tunnelNameInput.setText(config.tunnelName);
        if (SecretStore.contains(this, SecretStore.CF_API_TOKEN)) {
            binding.tokenLayout.setPlaceholderText("Saved securely — leave blank to keep it");
        }
        ServerRuntime runtime = ServerRuntime.load(this);
        binding.statusText.setText(runtime.cloudflareStatus.isBlank()
                ? (config.tunnelId.isBlank() ? "No tunnel created yet."
                : "Tunnel " + config.tunnelName + " is configured.")
                : runtime.cloudflareStatus);
        setFieldsEnabled(config.enabled);
    }

    private void setFieldsEnabled(boolean enabled) {
        binding.accountInput.setEnabled(enabled);
        binding.zoneInput.setEnabled(enabled);
        binding.tokenInput.setEnabled(enabled);
        binding.tunnelNameInput.setEnabled(enabled);
        binding.saveButton.setText(enabled ? R.string.save_and_connect : R.string.save_settings);
    }

    private void save() {
        clearErrors();
        CloudflareConfig old = CloudflareConfig.load(this);
        boolean enabled = binding.enabledSwitch.isChecked();
        String account = text(binding.accountInput);
        String zone = text(binding.zoneInput);
        String token = text(binding.tokenInput);
        String tunnelName = text(binding.tunnelNameInput);

        if (enabled) {
            if (!account.matches("[0-9a-fA-F]{32}")) {
                binding.accountLayout.setError("Cloudflare Account IDs contain 32 hexadecimal characters");
                return;
            }
            if (!zone.matches("[0-9a-fA-F]{32}")) {
                binding.zoneLayout.setError("Cloudflare Zone IDs contain 32 hexadecimal characters");
                return;
            }
            if (tunnelName.isBlank()) {
                binding.tunnelNameLayout.setError("Enter a tunnel name");
                return;
            }
            if (token.isBlank() && !SecretStore.contains(this, SecretStore.CF_API_TOKEN)) {
                binding.tokenLayout.setError("Enter an API token");
                return;
            }
        }

        boolean sameTunnel = old.accountId.equals(account) && old.tunnelName.equals(tunnelName);
        boolean sameZone = old.zoneId.equals(zone);
        CloudflareConfig updated = new CloudflareConfig(
                enabled,
                account,
                zone,
                sameZone ? old.zoneName : "",
                tunnelName,
                sameTunnel ? old.tunnelId : "",
                sameZone && sameTunnel ? old.managedHostnames : List.of());
        updated.save(this);
        if (!token.isBlank()) SecretStore.put(this, SecretStore.CF_API_TOKEN, token);
        if (!sameTunnel) SecretStore.remove(this, SecretStore.CF_TUNNEL_TOKEN);

        if (!enabled) {
            ServerService.requestReload(this);
            finish();
            return;
        }

        setBusy(true, "Validating the account and synchronizing every hostname…");
        executor.execute(() -> {
            try {
                CloudflareProvisioner.Result result = CloudflareProvisioner.sync(
                        this, SiteRepository.load(this));
                runOnUiThread(() -> {
                    binding.statusText.setText(result.status());
                    setBusy(false, result.status());
                    ServerService.requestReload(this);
                    showMessage("Cloudflare routes synchronized");
                });
            } catch (Exception exception) {
                String message = exception.getMessage() == null
                        ? "Cloudflare could not be configured." : exception.getMessage();
                runOnUiThread(() -> {
                    setBusy(false, "Could not connect: " + message);
                    showMessage(message);
                });
            }
        });
    }

    private void setBusy(boolean busy, String status) {
        binding.progress.setVisibility(busy ? View.VISIBLE : View.GONE);
        binding.saveButton.setEnabled(!busy);
        binding.enabledSwitch.setEnabled(!busy);
        binding.statusText.setText(status);
        if (!busy) setFieldsEnabled(binding.enabledSwitch.isChecked());
    }

    private void clearErrors() {
        binding.accountLayout.setError(null);
        binding.zoneLayout.setError(null);
        binding.tokenLayout.setError(null);
        binding.tunnelNameLayout.setError(null);
    }

    private static String text(android.widget.EditText view) {
        return view.getText() == null ? "" : view.getText().toString().trim();
    }

    private void showMessage(String message) {
        Snackbar.make(binding.getRoot(), message, Snackbar.LENGTH_LONG).show();
    }

    @Override
    protected void onDestroy() {
        executor.shutdownNow();
        super.onDestroy();
    }
}
