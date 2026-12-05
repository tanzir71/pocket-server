package dev.tanzir.pocketserver;

import android.content.Intent;
import android.net.Uri;
import android.os.Bundle;
import android.view.View;

import androidx.activity.result.ActivityResultLauncher;
import androidx.activity.result.contract.ActivityResultContracts;
import androidx.annotation.Nullable;
import androidx.appcompat.app.AppCompatActivity;
import androidx.documentfile.provider.DocumentFile;

import com.google.android.material.dialog.MaterialAlertDialogBuilder;
import com.google.android.material.snackbar.Snackbar;

import java.util.Locale;

import dev.tanzir.pocketserver.databinding.ActivitySiteEditorBinding;

public final class SiteEditorActivity extends AppCompatActivity {
    static final String EXTRA_SITE_ID = "site_id";

    private ActivitySiteEditorBinding binding;
    private String siteId;
    private String treeUri = "";
    private String folderName = "";
    private boolean existing;

    private final ActivityResultLauncher<Intent> folderPicker = registerForActivityResult(
            new ActivityResultContracts.StartActivityForResult(), result -> {
                if (result.getResultCode() != RESULT_OK || result.getData() == null) return;
                Uri selected = result.getData().getData();
                if (selected == null) return;
                int flags = result.getData().getFlags()
                        & (Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_GRANT_WRITE_URI_PERMISSION);
                try {
                    getContentResolver().takePersistableUriPermission(selected, flags);
                } catch (SecurityException exception) {
                    showMessage("Android did not allow permanent access to that folder.");
                    return;
                }
                DocumentFile folder = DocumentFile.fromTreeUri(this, selected);
                treeUri = selected.toString();
                folderName = folder != null && folder.getName() != null
                        ? folder.getName() : "Selected folder";
                binding.folderNameText.setText(folderName);
            });

    @Override
    protected void onCreate(@Nullable Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        binding = ActivitySiteEditorBinding.inflate(getLayoutInflater());
        setContentView(binding.getRoot());

        String requestedId = getIntent().getStringExtra(EXTRA_SITE_ID);
        SiteConfig site = requestedId == null ? null : SiteRepository.find(this, requestedId);
        existing = site != null;
        siteId = existing ? site.id : SiteRepository.newId();
        if (existing) populate(site);
        else populateNew();

        binding.folderCard.setOnClickListener(view -> chooseFolder());
        binding.generatePasswordButton.setOnClickListener(view ->
                binding.passwordInput.setText(SiteRepository.generatePassword()));
        binding.saveButton.setOnClickListener(view -> save());
        binding.deleteButton.setVisibility(existing ? View.VISIBLE : View.GONE);
        binding.deleteButton.setOnClickListener(view -> confirmDelete());
    }

    private void populate(SiteConfig site) {
        binding.editorTitle.setText(R.string.edit_site);
        binding.nameInput.setText(site.name);
        treeUri = site.treeUri;
        folderName = site.folderName;
        binding.folderNameText.setText(folderName);
        binding.passwordInput.setText(site.password);
        binding.portInput.setText(String.format(Locale.ROOT, "%d", site.port));
        binding.uploadSwitch.setChecked(site.uploadsAllowed);
        binding.enabledSwitch.setChecked(site.enabled);
        binding.hostnameInput.setText(site.cloudflareHostname);
    }

    private void populateNew() {
        int number = SiteRepository.load(this).size() + 1;
        binding.nameInput.setText("Site " + number);
        binding.passwordInput.setText(SiteRepository.generatePassword());
        binding.portInput.setText(String.format(Locale.ROOT, "%d", SiteRepository.nextAvailablePort(this)));
        binding.enabledSwitch.setChecked(true);
    }

    private void chooseFolder() {
        Intent intent = new Intent(Intent.ACTION_OPEN_DOCUMENT_TREE)
                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                .addFlags(Intent.FLAG_GRANT_WRITE_URI_PERMISSION)
                .addFlags(Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION)
                .addFlags(Intent.FLAG_GRANT_PREFIX_URI_PERMISSION);
        folderPicker.launch(intent);
    }

    private void save() {
        clearErrors();
        String name = text(binding.nameInput);
        String password = text(binding.passwordInput);
        String hostname = SiteConfig.normalizeHostname(text(binding.hostnameInput));
        int port;
        try {
            port = Integer.parseInt(text(binding.portInput));
        } catch (NumberFormatException exception) {
            binding.portLayout.setError("Enter a port from 1024 to 65535");
            return;
        }
        if (name.isBlank()) {
            binding.nameLayout.setError("Enter a site name");
            return;
        }
        if (treeUri.isBlank()) {
            showMessage("Choose the folder this site will share.");
            return;
        }
        if (password.length() < (hostname.isBlank() ? 6 : 12)) {
            binding.passwordLayout.setError(hostname.isBlank()
                    ? "Use at least 6 characters" : "Public sites require at least 12 characters");
            return;
        }
        if (!hostname.isBlank() && !SiteConfig.validHostname(hostname)) {
            binding.hostnameLayout.setError("Enter a complete hostname such as files.example.com");
            return;
        }

        SiteConfig site = new SiteConfig(
                siteId, name, treeUri, folderName, port, password,
                binding.uploadSwitch.isChecked(), binding.enabledSwitch.isChecked(), hostname);
        try {
            SiteRepository.save(this, site);
        } catch (IllegalArgumentException exception) {
            showMessage(exception.getMessage());
            return;
        }
        ServerService.requestReload(this);
        setResult(RESULT_OK);
        finish();
    }

    private void confirmDelete() {
        new MaterialAlertDialogBuilder(this)
                .setTitle("Delete this site?")
                .setMessage("Its listener and managed Cloudflare route will be removed. Other sites keep running.")
                .setNegativeButton("Cancel", null)
                .setPositiveButton("Delete", (dialog, which) -> {
                    SiteRepository.delete(this, siteId);
                    ServerService.requestReload(this);
                    setResult(RESULT_OK);
                    finish();
                })
                .show();
    }

    private void clearErrors() {
        binding.nameLayout.setError(null);
        binding.passwordLayout.setError(null);
        binding.portLayout.setError(null);
        binding.hostnameLayout.setError(null);
    }

    private static String text(android.widget.EditText view) {
        return view.getText() == null ? "" : view.getText().toString().trim();
    }

    private void showMessage(String message) {
        Snackbar.make(binding.getRoot(), message, Snackbar.LENGTH_LONG).show();
    }
}
