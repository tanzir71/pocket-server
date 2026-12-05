package dev.tanzir.pocketserver.ui;

import android.app.DatePickerDialog;
import android.content.Intent;
import android.net.Uri;
import android.os.Bundle;
import android.view.View;
import android.widget.EditText;
import android.widget.TextView;
import android.widget.Toast;

import androidx.activity.result.ActivityResultLauncher;
import androidx.activity.result.contract.ActivityResultContracts;
import androidx.appcompat.app.AppCompatActivity;
import androidx.documentfile.provider.DocumentFile;

import com.google.android.material.appbar.MaterialToolbar;
import com.google.android.material.button.MaterialButton;
import com.google.android.material.button.MaterialButtonToggleGroup;

import dev.tanzir.pocketserver.NetworkAddresses;
import dev.tanzir.pocketserver.R;
import dev.tanzir.pocketserver.ServerService;
import dev.tanzir.pocketserver.cloudflare.DomainStore;
import dev.tanzir.pocketserver.data.PasswordHasher;
import dev.tanzir.pocketserver.data.PublicMode;
import dev.tanzir.pocketserver.data.Reach;
import dev.tanzir.pocketserver.data.SecretStore;
import dev.tanzir.pocketserver.data.ShareConfig;
import dev.tanzir.pocketserver.data.ShareRepository;
import dev.tanzir.pocketserver.http.Mime;
import dev.tanzir.pocketserver.http.ShareKind;
import dev.tanzir.pocketserver.ui.widget.ChoiceRowView;
import dev.tanzir.pocketserver.ui.widget.ToggleRowView;

import java.text.SimpleDateFormat;
import java.util.Calendar;
import java.util.Date;
import java.util.Locale;

public final class ShareEditorActivity extends AppCompatActivity {
    public static final String EXTRA_SHARE_ID = "share_id";

    private MaterialToolbar toolbar;
    private View stepWhatGroup;
    private View stepWhoGroup;
    private ChoiceRowView choiceWebsite;
    private ChoiceRowView choiceFolder;
    private ChoiceRowView choiceDropbox;
    private TextView folderValueText;
    private TextView folderHelperText;
    private TextView folderErrorText;
    private EditText nameInput;

    private ChoiceRowView reachWifi;
    private ChoiceRowView reachDevices;
    private ChoiceRowView reachPublic;
    private View getTailscaleBtn;
    private View publicOptionsGroup;
    private MaterialButtonToggleGroup publicModeToggle;
    private TextView quickNoteText;
    private View domainFieldGroup;
    private View connectDomainBtn;
    private EditText hostnameInput;
    private TextView videoWarningNote;

    private ToggleRowView togglePassword;
    private View dividerForms;
    private ToggleRowView toggleForms;
    private View dividerUploads;
    private ToggleRowView toggleUploads;
    private View dividerModify;
    private ToggleRowView toggleModify;
    private ToggleRowView toggleExpires;
    private View advancedGroup;
    private EditText portInput;
    private EditText forwardPortInput;
    private ToggleRowView toggleAgentAccess;

    private TextView stepCounterText;
    private MaterialButton primaryBtn;

    private ShareRepository repo;
    private ShareConfig editing;
    private boolean editMode;
    private int step = 1;

    private ShareKind selectedKind = ShareKind.WEBSITE;
    private Reach selectedReach = Reach.LAN;
    private PublicMode selectedPublicMode = PublicMode.QUICK;
    private String selectedTreeUri = "";
    private String selectedFolderLabel = "";
    private boolean folderHasIndexHtml = false;
    private boolean folderHasVideos = false;
    private Long selectedExpiresAt = null;
    private String cfZoneName = "";

    private final ActivityResultLauncher<Uri> folderPicker =
            registerForActivityResult(new ActivityResultContracts.OpenDocumentTree(), uri -> {
                if (uri == null) return;
                int flags = Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_GRANT_WRITE_URI_PERMISSION;
                try {
                    getContentResolver().takePersistableUriPermission(uri, flags);
                } catch (SecurityException ignored) {
                    try {
                        getContentResolver().takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION);
                    } catch (SecurityException ignored2) {
                    }
                }
                selectedTreeUri = uri.toString();
                inspectPickedFolder(uri);
                updateStepState();
            });

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_share_editor);
        repo = new ShareRepository(this);
        cfZoneName = new DomainStore(this).load(this).zoneName();

        bindViews();
        setupChoices();

        String editId = getIntent().getStringExtra(EXTRA_SHARE_ID);
        if (editId != null && !editId.isEmpty()) {
            editing = repo.find(editId);
            editMode = editing != null;
        }

        if (editMode) {
            populateForEdit(editing);
        } else {
            selectedKind = ShareKind.WEBSITE;
            selectedReach = Reach.LAN;
            selectedPublicMode = cfZoneName.isEmpty() ? PublicMode.QUICK : PublicMode.DOMAIN;
            applyKindDefaults(selectedKind);
            showStep(1);
        }

        toolbar.setNavigationOnClickListener(v -> {
            if (!editMode && step == 2) {
                showStep(1);
            } else {
                finish();
            }
        });

        primaryBtn.setOnClickListener(v -> {
            if (!editMode && step == 1) {
                if (validateStep1()) showStep(2);
            } else {
                saveShare();
            }
        });
    }

    private void bindViews() {
        toolbar = findViewById(R.id.editorToolbar);
        stepWhatGroup = findViewById(R.id.stepWhatGroup);
        stepWhoGroup = findViewById(R.id.stepWhoGroup);
        choiceWebsite = findViewById(R.id.choiceWebsite);
        choiceFolder = findViewById(R.id.choiceFolder);
        choiceDropbox = findViewById(R.id.choiceDropbox);
        folderValueText = findViewById(R.id.folderValueText);
        folderHelperText = findViewById(R.id.folderHelperText);
        folderErrorText = findViewById(R.id.folderErrorText);
        nameInput = findViewById(R.id.nameInput);

        reachWifi = findViewById(R.id.reachWifi);
        reachDevices = findViewById(R.id.reachDevices);
        reachPublic = findViewById(R.id.reachPublic);
        getTailscaleBtn = findViewById(R.id.getTailscaleBtn);
        publicOptionsGroup = findViewById(R.id.publicOptionsGroup);
        publicModeToggle = findViewById(R.id.publicModeToggle);
        quickNoteText = findViewById(R.id.quickNoteText);
        domainFieldGroup = findViewById(R.id.domainFieldGroup);
        connectDomainBtn = findViewById(R.id.connectDomainBtn);
        hostnameInput = findViewById(R.id.hostnameInput);
        videoWarningNote = findViewById(R.id.videoWarningNote);

        togglePassword = findViewById(R.id.togglePassword);
        dividerForms = findViewById(R.id.dividerForms);
        toggleForms = findViewById(R.id.toggleForms);
        dividerUploads = findViewById(R.id.dividerUploads);
        toggleUploads = findViewById(R.id.toggleUploads);
        dividerModify = findViewById(R.id.dividerModify);
        toggleModify = findViewById(R.id.toggleModify);
        toggleExpires = findViewById(R.id.toggleExpires);
        advancedGroup = findViewById(R.id.advancedGroup);
        portInput = findViewById(R.id.portInput);
        forwardPortInput = findViewById(R.id.forwardPortInput);
        toggleAgentAccess = findViewById(R.id.toggleAgentAccess);

        stepCounterText = findViewById(R.id.stepCounterText);
        primaryBtn = findViewById(R.id.editorPrimaryBtn);
    }

    private void setupChoices() {
        choiceWebsite.bind(R.drawable.ic_website, getString(R.string.kind_website), getString(R.string.kind_website_desc));
        choiceFolder.bind(R.drawable.ic_folder, getString(R.string.kind_folder), getString(R.string.kind_folder_desc));
        choiceDropbox.bind(R.drawable.ic_inbox, getString(R.string.kind_dropbox), getString(R.string.kind_dropbox_desc));

        choiceWebsite.setOnClickListener(v -> { selectedKind = ShareKind.WEBSITE; applyKindDefaults(selectedKind); updateStepState(); });
        choiceFolder.setOnClickListener(v -> { selectedKind = ShareKind.FOLDER; applyKindDefaults(selectedKind); updateStepState(); });
        choiceDropbox.setOnClickListener(v -> { selectedKind = ShareKind.DROPBOX; applyKindDefaults(selectedKind); updateStepState(); });

        findViewById(R.id.folderPickerRow).setOnClickListener(v -> folderPicker.launch(null));

        boolean hasTailscale = NetworkAddresses.findTailscaleAddress() != null;
        reachWifi.bind(R.drawable.ic_wifi, getString(R.string.reach_wifi), getString(R.string.reach_wifi_desc));
        reachDevices.bind(R.drawable.ic_devices, getString(R.string.reach_devices),
                hasTailscale ? getString(R.string.reach_devices_desc) : getString(R.string.reach_devices_missing));
        reachPublic.bind(R.drawable.ic_globe, getString(R.string.reach_public), getString(R.string.reach_public_desc));
        getTailscaleBtn.setVisibility(hasTailscale ? View.GONE : View.VISIBLE);
        getTailscaleBtn.setOnClickListener(v -> startActivity(
                new Intent(Intent.ACTION_VIEW, Uri.parse("https://tailscale.com/download/android"))));

        reachWifi.setOnClickListener(v -> { selectedReach = Reach.LAN; updateReachUi(); });
        reachDevices.setOnClickListener(v -> { selectedReach = Reach.TAILNET; updateReachUi(); });
        reachPublic.setOnClickListener(v -> { selectedReach = Reach.PUBLIC; updateReachUi(); });

        publicModeToggle.addOnButtonCheckedListener((group, checkedId, isChecked) -> {
            if (!isChecked) return;
            selectedPublicMode = (checkedId == R.id.modeDomainBtn) ? PublicMode.DOMAIN : PublicMode.QUICK;
            updatePublicModeUi();
        });
        connectDomainBtn.setOnClickListener(v -> startActivity(new Intent(this, DomainSetupActivity.class)));

        togglePassword.bind(getString(R.string.toggle_password), getString(R.string.toggle_password_helper), true);
        toggleForms.bind("Forms", "Form posts save to this phone and notify you.", true);
        toggleUploads.bind(getString(R.string.toggle_uploads), getString(R.string.toggle_uploads_helper), false);
        toggleModify.bind(getString(R.string.toggle_modify), getString(R.string.toggle_modify_helper), false);
        toggleExpires.bind(getString(R.string.toggle_expires), getString(R.string.toggle_expires_helper), false);
        toggleAgentAccess.bind("Agent access (llms.txt)", "Expose a read-only /llms.txt summary behind this share's auth.", false);

        toggleUploads.setOnCheckedChangeListener((b, isChecked) -> {
            if (editMode && selectedKind == ShareKind.FOLDER) {
                dividerModify.setVisibility(isChecked ? View.VISIBLE : View.GONE);
                toggleModify.setVisibility(isChecked ? View.VISIBLE : View.GONE);
                if (!isChecked) toggleModify.setChecked(false);
            }
        });

        toggleExpires.setOnCheckedChangeListener((b, isChecked) -> {
            if (isChecked) {
                if (selectedExpiresAt == null) {
                    selectedExpiresAt = System.currentTimeMillis() + 7L * 24 * 60 * 60 * 1000;
                }
                updateExpiryHelper();
            } else {
                selectedExpiresAt = null;
                toggleExpires.setHelper(getString(R.string.toggle_expires_helper));
            }
        });
        toggleExpires.setOnTextClickListener(v -> openExpiryDatePicker());
    }

    private void populateForEdit(ShareConfig s) {
        toolbar.setTitle("Edit " + s.name);
        stepWhatGroup.setVisibility(View.VISIBLE);
        stepWhoGroup.setVisibility(View.VISIBLE);
        advancedGroup.setVisibility(View.VISIBLE);
        stepCounterText.setText("");
        primaryBtn.setText(R.string.save_changes);

        selectedKind = s.kind;
        selectedTreeUri = s.treeUri;
        selectedFolderLabel = s.folderLabel;
        selectedReach = s.reach;
        selectedPublicMode = s.publicMode;
        selectedExpiresAt = s.expiresAt;
        folderHasIndexHtml = true;
        folderHasVideos = s.hasVideoWarning;

        folderValueText.setText(s.folderLabel.isEmpty() ? getString(R.string.folder_pick) : s.folderLabel);
        nameInput.setText(s.name);
        hostnameInput.setText(s.hostname);
        portInput.setText(String.valueOf(s.port));
        forwardPortInput.setText(s.forwardLocalPort >= 1024 ? String.valueOf(s.forwardLocalPort) : "");
        toggleAgentAccess.setChecked(s.agentAccess);
        togglePassword.setChecked(s.passwordOn);
        toggleForms.setChecked(s.formsEnabled);
        toggleUploads.setChecked(s.allowUploads);
        toggleModify.setChecked(s.allowModify);
        toggleExpires.setChecked(s.expiresAt != null && s.expiresAt > 0);
        if (s.expiresAt != null && s.expiresAt > 0) updateExpiryHelper();

        updateStepState();
        updateReachUi();
    }

    private void applyKindDefaults(ShareKind kind) {
        if (editMode) return;
        if (kind == ShareKind.WEBSITE) {
            togglePassword.setChecked(false);
            togglePassword.setHelper("Off. Anyone with the address can open the site.");
            toggleForms.setChecked(true);
            toggleUploads.setChecked(false);
        } else if (kind == ShareKind.DROPBOX) {
            togglePassword.setChecked(true);
            togglePassword.setHelper(getString(R.string.toggle_password_helper));
            toggleUploads.setChecked(true);
        } else {
            togglePassword.setChecked(true);
            togglePassword.setHelper(getString(R.string.toggle_password_helper));
            toggleUploads.setChecked(false);
        }
    }

    private void showStep(int newStep) {
        this.step = newStep;
        if (step == 1) {
            toolbar.setTitle(R.string.new_share);
            stepWhatGroup.setVisibility(View.VISIBLE);
            stepWhoGroup.setVisibility(View.GONE);
            stepCounterText.setText(R.string.step_1_of_2);
            primaryBtn.setText(R.string.choose_who);
        } else {
            toolbar.setTitle(R.string.who_can_open);
            stepWhatGroup.setVisibility(View.GONE);
            stepWhoGroup.setVisibility(View.VISIBLE);
            stepCounterText.setText(R.string.step_2_of_2);
            primaryBtn.setText(R.string.start_sharing);
            if (!cfZoneName.isEmpty() && hostnameInput.getText().toString().isBlank()) {
                String slug = ShareConfig.slugify(nameInput.getText().toString());
                hostnameInput.setText(slug + "." + cfZoneName);
            }
            updateReachUi();
        }
        updateStepState();
    }

    private void updateStepState() {
        choiceWebsite.setChecked(selectedKind == ShareKind.WEBSITE);
        choiceFolder.setChecked(selectedKind == ShareKind.FOLDER);
        choiceDropbox.setChecked(selectedKind == ShareKind.DROPBOX);

        boolean showForms = selectedKind == ShareKind.WEBSITE;
        dividerForms.setVisibility(showForms ? View.VISIBLE : View.GONE);
        toggleForms.setVisibility(showForms ? View.VISIBLE : View.GONE);

        boolean showUploads = selectedKind == ShareKind.FOLDER;
        dividerUploads.setVisibility(showUploads ? View.VISIBLE : View.GONE);
        toggleUploads.setVisibility(showUploads ? View.VISIBLE : View.GONE);
        boolean showModify = editMode && showUploads && toggleUploads.isChecked();
        dividerModify.setVisibility(showModify ? View.VISIBLE : View.GONE);
        toggleModify.setVisibility(showModify ? View.VISIBLE : View.GONE);

        if (selectedKind == ShareKind.WEBSITE && !selectedTreeUri.isEmpty() && !folderHasIndexHtml) {
            folderErrorText.setText(R.string.website_missing_index);
            folderErrorText.setVisibility(View.VISIBLE);
        } else {
            folderErrorText.setVisibility(View.GONE);
        }

        if (!editMode && step == 1) {
            boolean ready = !selectedTreeUri.isEmpty()
                    && (selectedKind != ShareKind.WEBSITE || folderHasIndexHtml);
            primaryBtn.setEnabled(ready);
        } else {
            primaryBtn.setEnabled(true);
        }
    }

    private void updateReachUi() {
        reachWifi.setChecked(selectedReach == Reach.LAN);
        reachDevices.setChecked(selectedReach == Reach.TAILNET);
        reachPublic.setChecked(selectedReach == Reach.PUBLIC);
        publicOptionsGroup.setVisibility(selectedReach == Reach.PUBLIC ? View.VISIBLE : View.GONE);
        if (selectedReach == Reach.PUBLIC) {
            publicModeToggle.check(selectedPublicMode == PublicMode.DOMAIN ? R.id.modeDomainBtn : R.id.modeQuickBtn);
            updatePublicModeUi();
        }
        // Public folders/dropboxes require a password unless guest links exist
        if (selectedReach == Reach.PUBLIC && selectedKind != ShareKind.WEBSITE) {
            togglePassword.setChecked(true);
        }
        videoWarningNote.setVisibility(
                selectedKind == ShareKind.FOLDER && selectedReach == Reach.PUBLIC
                        && selectedPublicMode == PublicMode.DOMAIN && folderHasVideos
                        ? View.VISIBLE : View.GONE
        );
    }

    @Override
    protected void onResume() {
        super.onResume();
        cfZoneName = new DomainStore(this).load(this).zoneName();
        if (!cfZoneName.isEmpty() && hostnameInput.getText().toString().isBlank()) {
            String slug = ShareConfig.slugify(nameInput.getText().toString());
            hostnameInput.setText(slug + "." + cfZoneName);
        }
        updateReachUi();
    }

    private void updatePublicModeUi() {
        boolean isQuick = selectedPublicMode == PublicMode.QUICK;
        boolean hasDomain = !cfZoneName.isEmpty();
        quickNoteText.setVisibility(isQuick ? View.VISIBLE : View.GONE);
        domainFieldGroup.setVisibility(!isQuick && hasDomain ? View.VISIBLE : View.GONE);
        connectDomainBtn.setVisibility(!isQuick && !hasDomain ? View.VISIBLE : View.GONE);
        if (isQuick) {
            ShareConfig existing = repo.findQuickTunnelUser(editing != null ? editing.id : "");
            if (existing != null) {
                quickNoteText.setText(existing.name + " already uses the quick address. Pause it or connect a domain.");
            } else {
                quickNoteText.setText(R.string.quick_note);
            }
        }
        videoWarningNote.setVisibility(
                selectedKind == ShareKind.FOLDER && selectedReach == Reach.PUBLIC
                        && selectedPublicMode == PublicMode.DOMAIN && folderHasVideos
                        ? View.VISIBLE : View.GONE
        );
    }

    private void inspectPickedFolder(Uri uri) {
        DocumentFile root = DocumentFile.fromTreeUri(this, uri);
        String name = root != null && root.getName() != null ? root.getName() : "Selected folder";
        selectedFolderLabel = name;
        folderValueText.setText(name);
        if (nameInput.getText().toString().isBlank()) {
            nameInput.setText(name);
        }
        folderHasIndexHtml = false;
        folderHasVideos = false;
        int otherFiles = 0;
        if (root != null && root.isDirectory()) {
            DocumentFile[] files = root.listFiles();
            for (DocumentFile f : files) {
                String fn = f.getName();
                if (fn == null) continue;
                if ("index.html".equalsIgnoreCase(fn) && f.isFile()) {
                    folderHasIndexHtml = true;
                } else {
                    otherFiles++;
                    if (Mime.isVideo(Mime.forFilename(fn))) folderHasVideos = true;
                }
            }
        }
        if (selectedKind == ShareKind.WEBSITE && folderHasIndexHtml) {
            folderHelperText.setText("Needs an index.html. Found one, plus " + otherFiles + " other files.");
        } else {
            folderHelperText.setText(R.string.folder_helper);
        }
    }

    private void openExpiryDatePicker() {
        Calendar cal = Calendar.getInstance();
        if (selectedExpiresAt != null) cal.setTimeInMillis(selectedExpiresAt);
        else cal.add(Calendar.DAY_OF_YEAR, 7);
        new DatePickerDialog(this, (view, year, month, dayOfMonth) -> {
            Calendar chosen = Calendar.getInstance();
            chosen.set(year, month, dayOfMonth, 23, 59, 59);
            selectedExpiresAt = chosen.getTimeInMillis();
            toggleExpires.setChecked(true);
            updateExpiryHelper();
        }, cal.get(Calendar.YEAR), cal.get(Calendar.MONTH), cal.get(Calendar.DAY_OF_MONTH)).show();
    }

    private void updateExpiryHelper() {
        if (selectedExpiresAt == null) return;
        String dateStr = new SimpleDateFormat("d MMM yyyy", Locale.US).format(new Date(selectedExpiresAt));
        toggleExpires.setHelper("Stops working on " + dateStr + ".");
    }

    private boolean validateStep1() {
        if (selectedTreeUri.isEmpty()) {
            Toast.makeText(this, "Pick a folder first.", Toast.LENGTH_SHORT).show();
            return false;
        }
        if (selectedKind == ShareKind.WEBSITE && !folderHasIndexHtml) {
            folderErrorText.setText(R.string.website_missing_index);
            folderErrorText.setVisibility(View.VISIBLE);
            return false;
        }
        if (nameInput.getText().toString().trim().isEmpty()) {
            nameInput.setText(selectedFolderLabel.isEmpty() ? "Share" : selectedFolderLabel);
        }
        return true;
    }

    private void saveShare() {
        if (!validateStep1()) return;
        String name = nameInput.getText().toString().trim();
        String host = ShareConfig.normalizeHostname(hostnameInput.getText().toString());
        if (selectedReach == Reach.PUBLIC && selectedPublicMode == PublicMode.QUICK) {
            ShareConfig existing = repo.findQuickTunnelUser(editing != null ? editing.id : "");
            if (existing != null) {
                Toast.makeText(this, existing.name + " already uses the quick address.", Toast.LENGTH_LONG).show();
                return;
            }
        }
        if (selectedReach == Reach.PUBLIC && selectedPublicMode == PublicMode.DOMAIN && !ShareConfig.validHostname(host)) {
            Toast.makeText(this, "Enter a valid domain address.", Toast.LENGTH_SHORT).show();
            return;
        }

        String id = editMode ? editing.id : ShareRepository.newShareId();
        ShareConfig.Builder b = editMode ? editing.toBuilder() : new ShareConfig.Builder(id);
        b.kind = selectedKind;
        b.name = name;
        b.treeUri = selectedTreeUri;
        b.folderLabel = selectedFolderLabel;
        b.reach = selectedReach;
        b.publicMode = selectedPublicMode;
        b.hostname = selectedReach == Reach.PUBLIC && selectedPublicMode == PublicMode.DOMAIN ? host : "";
        b.allowUploads = selectedKind == ShareKind.DROPBOX || (selectedKind == ShareKind.FOLDER && toggleUploads.isChecked());
        b.allowModify = editMode && selectedKind == ShareKind.FOLDER && b.allowUploads && toggleModify.isChecked();
        b.formsEnabled = selectedKind == ShareKind.WEBSITE && toggleForms.isChecked();
        b.expiresAt = toggleExpires.isChecked() ? selectedExpiresAt : null;
        b.hasVideoWarning = folderHasVideos;

        if (!editMode) {
            b.port = repo.nextAvailablePort();
            b.paused = false;
            b.createdAt = System.currentTimeMillis();
        } else {
            try {
                int p = Integer.parseInt(portInput.getText().toString().trim());
                if (p >= 1024 && p <= 65535) b.port = p;
            } catch (NumberFormatException ignored) {
            }
            String fwdRaw = forwardPortInput.getText().toString().trim();
            if (fwdRaw.isEmpty()) {
                b.forwardLocalPort = 0;
            } else {
                try {
                    int fp = Integer.parseInt(fwdRaw);
                    b.forwardLocalPort = (fp >= 1024 && fp <= 65535) ? fp : 0;
                } catch (NumberFormatException ignored) {
                    b.forwardLocalPort = 0;
                }
            }
            b.agentAccess = toggleAgentAccess.isChecked();
        }

        boolean wantPassword = togglePassword.isChecked();
        b.passwordOn = wantPassword;
        if (wantPassword && b.pwHash.isEmpty()) {
            String generated = PasswordHasher.generatePassword();
            SecretStore.put(this, b.passwordSecretRef, generated);
            PasswordHasher.HashResult hashed = PasswordHasher.hash(generated);
            b.pwSalt = hashed.saltBase64();
            b.pwHash = hashed.hashBase64();
            b.passwordChangedAt = System.currentTimeMillis();
        }

        try {
            ShareConfig saved = b.build();
            repo.saveShare(saved);
            ServerService.sync(this);
            if (!editMode) {
                if (saved.kind == ShareKind.WEBSITE) {
                    Intent detail = new Intent(this, WebsiteDetailActivity.class);
                    detail.putExtra(WebsiteDetailActivity.EXTRA_SHARE_ID, saved.id);
                    detail.putExtra(WebsiteDetailActivity.EXTRA_SNACKBAR, saved.name + " is live");
                    startActivity(detail);
                } else {
                    Intent detail = new Intent(this, ShareDetailActivity.class);
                    detail.putExtra(ShareDetailActivity.EXTRA_SHARE_ID, saved.id);
                    detail.putExtra(ShareDetailActivity.EXTRA_SNACKBAR, saved.name + " is live");
                    startActivity(detail);
                }
            }
            finish();
        } catch (Exception e) {
            Toast.makeText(this, e.getMessage() != null ? e.getMessage() : "Could not save share.", Toast.LENGTH_LONG).show();
        }
    }
}
