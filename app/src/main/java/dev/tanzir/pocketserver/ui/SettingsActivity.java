package dev.tanzir.pocketserver.ui;

import android.content.Intent;
import android.net.Uri;
import android.os.Bundle;
import android.widget.EditText;
import android.widget.Toast;

import androidx.appcompat.app.AlertDialog;
import androidx.appcompat.app.AppCompatActivity;
import androidx.core.content.FileProvider;

import com.google.android.material.appbar.MaterialToolbar;
import com.google.android.material.button.MaterialButtonToggleGroup;

import dev.tanzir.pocketserver.R;
import dev.tanzir.pocketserver.ServerService;
import dev.tanzir.pocketserver.data.AppSettings;
import dev.tanzir.pocketserver.data.ShareRepository;
import dev.tanzir.pocketserver.ui.widget.ToggleRowView;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;

public final class SettingsActivity extends AppCompatActivity {
    private EditText ownerNameInput;
    private ShareRepository repo;
    private AppSettings settings;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_settings);
        repo = new ShareRepository(this);
        settings = new AppSettings(this);

        MaterialToolbar toolbar = findViewById(R.id.settingsToolbar);
        toolbar.setNavigationOnClickListener(v -> finish());

        ownerNameInput = findViewById(R.id.ownerNameInput);
        ownerNameInput.setText(repo.getOwnerName());

        ToggleRowView restart = findViewById(R.id.settingRestart);
        restart.bind("Start after restart", "Bring live shares back after a reboot or power cut.", settings.isStartAfterRestart());
        restart.setOnCheckedChangeListener((b, c) -> settings.setStartAfterRestart(c));

        ToggleRowView hot = findViewById(R.id.settingHot);
        hot.bind("Slow down when hot", "Pauses uploads and zips above 42 °C until the phone cools.", settings.isSlowWhenHot());
        hot.setOnCheckedChangeListener((b, c) -> settings.setSlowWhenHot(c));

        ToggleRowView wifi = findViewById(R.id.settingWifi);
        wifi.bind("Keep Wi-Fi awake", "Hold a Wi-Fi lock while shares are running.", settings.isKeepWifiAwake());
        wifi.setOnCheckedChangeListener((b, c) -> settings.setKeepWifiAwake(c));

        MaterialButtonToggleGroup themeGroup = findViewById(R.id.themeToggleGroup);
        String theme = settings.getTheme();
        int checkedId = switch (theme) {
            case AppSettings.THEME_LIGHT -> R.id.themeLightBtn;
            case AppSettings.THEME_DARK -> R.id.themeDarkBtn;
            default -> R.id.themeSystemBtn;
        };
        themeGroup.check(checkedId);
        themeGroup.addOnButtonCheckedListener((g, id, isChecked) -> {
            if (!isChecked) return;
            if (id == R.id.themeLightBtn) settings.setTheme(AppSettings.THEME_LIGHT);
            else if (id == R.id.themeDarkBtn) settings.setTheme(AppSettings.THEME_DARK);
            else settings.setTheme(AppSettings.THEME_SYSTEM);
        });

        findViewById(R.id.stopEverythingRow).setOnClickListener(v -> {
            new AlertDialog.Builder(this)
                    .setTitle("Stop everything?")
                    .setMessage("All shares will be paused until you resume them.")
                    .setNegativeButton("Cancel", null)
                    .setPositiveButton("Stop", (d, w) -> {
                        ServerService.pauseAll(this);
                        Toast.makeText(this, "All shares paused", Toast.LENGTH_SHORT).show();
                    })
                    .show();
        });

        findViewById(R.id.exportSettingsRow).setOnClickListener(v -> exportSettings());
        findViewById(R.id.aboutLicencesRow).setOnClickListener(v -> showLicences());
    }

    @Override
    protected void onPause() {
        super.onPause();
        if (ownerNameInput != null && repo != null) {
            repo.setOwnerName(ownerNameInput.getText().toString());
        }
    }

    private void exportSettings() {
        try {
            File dir = new File(getCacheDir(), "exports");
            if (!dir.exists()) dir.mkdirs();
            File out = new File(dir, "pocket-server-settings.json");
            try (FileOutputStream fos = new FileOutputStream(out)) {
                fos.write(repo.exportWithoutSecrets().getBytes(StandardCharsets.UTF_8));
            }
            Uri uri = FileProvider.getUriForFile(this, getPackageName() + ".fileprovider", out);
            Intent intent = new Intent(Intent.ACTION_SEND);
            intent.setType("application/json");
            intent.putExtra(Intent.EXTRA_STREAM, uri);
            intent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
            startActivity(Intent.createChooser(intent, "Export settings"));
        } catch (Exception e) {
            Toast.makeText(this, "Could not export settings.", Toast.LENGTH_SHORT).show();
        }
    }

    private void showLicences() {
        String text;
        try (InputStream is = getAssets().open("THIRD_PARTY_NOTICES.md")) {
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            byte[] buf = new byte[4096];
            int n;
            while ((n = is.read(buf)) >= 0) out.write(buf, 0, n);
            text = new String(out.toByteArray(), StandardCharsets.UTF_8);
        } catch (Exception e) {
            text = "Pocket Server is licensed under Apache License 2.0.";
        }
        new AlertDialog.Builder(this)
                .setTitle("About and licences")
                .setMessage(text)
                .setPositiveButton("Close", null)
                .show();
    }
}
