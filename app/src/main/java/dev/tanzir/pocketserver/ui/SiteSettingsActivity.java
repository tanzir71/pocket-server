package dev.tanzir.pocketserver.ui;

import android.content.ClipData;
import android.content.ClipboardManager;
import android.os.Bundle;
import android.widget.EditText;
import android.widget.TextView;
import android.widget.Toast;

import androidx.appcompat.app.AlertDialog;
import androidx.appcompat.app.AppCompatActivity;

import com.google.android.material.appbar.MaterialToolbar;
import com.google.android.material.button.MaterialButton;
import com.google.android.material.button.MaterialButtonToggleGroup;

import dev.tanzir.pocketserver.R;
import dev.tanzir.pocketserver.ServerService;
import dev.tanzir.pocketserver.cloudflare.CloudflareApi;
import dev.tanzir.pocketserver.cloudflare.DomainStore;
import dev.tanzir.pocketserver.data.SecretStore;
import dev.tanzir.pocketserver.data.ShareConfig;
import dev.tanzir.pocketserver.data.ShareRepository;
import dev.tanzir.pocketserver.ui.widget.ToggleRowView;
import dev.tanzir.pocketserver.website.AndroidFormStore;
import dev.tanzir.pocketserver.website.DeployController;

import java.util.concurrent.Executors;

/**
 * Site settings screen for a Website share (content mode, clean URLs, SPA, forms,
 * releases retention, Cloudflare caching check, deploy token, agent instructions, GitHub source).
 */
public final class SiteSettingsActivity extends AppCompatActivity {
    public static final String EXTRA_SHARE_ID = "share_id";

    private String shareId;
    private ShareRepository repo;
    private ShareConfig share;

    private MaterialButtonToggleGroup contentModeToggle;
    private ToggleRowView toggleCleanUrls;
    private ToggleRowView toggleSpaMode;
    private ToggleRowView toggleForms;
    private ToggleRowView toggleInternetDeploys;
    private EditText releasesToKeepInput;
    private TextView cachingStatusText;
    private TextView deployTokenStatusText;
    private MaterialButton deployTokenActionBtn;
    private EditText githubRepoInput;
    private EditText githubBranchInput;
    private EditText githubFolderInput;
    private EditText githubTokenInput;
    private ToggleRowView toggleGithubAutoPublish;
    private TextView githubLastCheckedText;

    private String pendingTokenHash;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_site_settings);
        shareId = getIntent().getStringExtra(EXTRA_SHARE_ID);
        repo = new ShareRepository(this);
        share = repo.find(shareId);
        if (share == null) {
            finish();
            return;
        }
        pendingTokenHash = share.deployTokenHash;

        MaterialToolbar toolbar = findViewById(R.id.siteSettingsToolbar);
        toolbar.setNavigationOnClickListener(v -> finish());

        contentModeToggle = findViewById(R.id.contentModeToggle);
        toggleCleanUrls = findViewById(R.id.toggleCleanUrls);
        toggleSpaMode = findViewById(R.id.toggleSpaMode);
        toggleForms = findViewById(R.id.toggleForms);
        toggleInternetDeploys = findViewById(R.id.toggleInternetDeploys);
        releasesToKeepInput = findViewById(R.id.releasesToKeepInput);
        cachingStatusText = findViewById(R.id.cachingStatusText);
        deployTokenStatusText = findViewById(R.id.deployTokenStatusText);
        deployTokenActionBtn = findViewById(R.id.deployTokenActionBtn);
        githubRepoInput = findViewById(R.id.githubRepoInput);
        githubBranchInput = findViewById(R.id.githubBranchInput);
        githubFolderInput = findViewById(R.id.githubFolderInput);
        githubTokenInput = findViewById(R.id.githubTokenInput);
        toggleGithubAutoPublish = findViewById(R.id.toggleGithubAutoPublish);
        githubLastCheckedText = findViewById(R.id.githubLastCheckedText);

        contentModeToggle.check(ShareConfig.CONTENT_MODE_LIVE.equals(share.contentMode)
                ? R.id.modeLiveBtn : R.id.modeReleasesBtn);

        toggleCleanUrls.bind("Clean URLs", "Serve /about from about.html and strip .html.", share.cleanUrls);
        toggleSpaMode.bind("Single-page app", "Serve /index.html for unknown paths with no file extension.", share.spaMode);
        toggleForms.bind("Forms", "Form posts save to this phone and notify you.", share.formsEnabled);
        toggleInternetDeploys.bind("Deploy page on the internet", "Off by default. Lets you open /_ps/deploy from outside this Wi-Fi.", share.internetDeploys);
        toggleGithubAutoPublish.bind("Auto-publish pulls", "Make new commits live right away.", share.githubAutoPublish);

        releasesToKeepInput.setText(String.valueOf(share.releasesToKeep));
        githubRepoInput.setText(share.githubRepo);
        githubBranchInput.setText(share.githubBranch);
        githubFolderInput.setText(share.githubFolder);
        githubLastCheckedText.setText("Last checked: " + ServerService.getGitHubLastChecked(this, share.id));

        if (!share.isPublicDomain()) {
            cachingStatusText.setText("Connect a domain to cache visits at Cloudflare.");
        }

        updateTokenUi();

        findViewById(R.id.checkCachingBtn).setOnClickListener(v -> checkCaching());
        deployTokenActionBtn.setOnClickListener(v -> handleDeployTokenAction());
        findViewById(R.id.copyAgentPromptBtn).setOnClickListener(v -> copyAgentInstructions());
        findViewById(R.id.deleteAllMessagesBtn).setOnClickListener(v -> confirmDeleteAllMessages());
        findViewById(R.id.saveSiteSettingsBtn).setOnClickListener(v -> save());
    }

    private void updateTokenUi() {
        boolean hasToken = pendingTokenHash != null && !pendingTokenHash.isEmpty();
        deployTokenStatusText.setText(hasToken
                ? "A deploy token is active. Works over the internet with Authorization: Bearer."
                : "No deploy token created.");
        deployTokenActionBtn.setText(hasToken ? "Revoke" : "Create deploy token");
    }

    private void handleDeployTokenAction() {
        boolean hasToken = pendingTokenHash != null && !pendingTokenHash.isEmpty();
        if (hasToken) {
            new AlertDialog.Builder(this)
                    .setTitle("Revoke deploy token?")
                    .setMessage("Scripts or agents using this token will stop being able to deploy.")
                    .setPositiveButton("Revoke", (d, w) -> {
                        pendingTokenHash = "";
                        updateTokenUi();
                    })
                    .setNegativeButton("Cancel", null)
                    .show();
        } else {
            String raw = DeployController.generateRawDeployToken();
            pendingTokenHash = DeployController.hashDeployToken(raw);
            updateTokenUi();
            new AlertDialog.Builder(this)
                    .setTitle("Deploy token")
                    .setMessage("Copy this token now. It is stored only as a hash and will not be shown again.\n\n" + raw)
                    .setPositiveButton("Copy", (d, w) -> {
                        copyToClipboard("Deploy token", raw);
                        Toast.makeText(this, "Token copied. Tap Save changes to keep it.", Toast.LENGTH_LONG).show();
                    })
                    .setNegativeButton("Done", null)
                    .show();
        }
    }

    private void copyAgentInstructions() {
        String host = share.isPublicDomain() ? ("https://" + share.hostname) : "http://<phone-lan-address>";
        String prompt = "Deploy built static output for " + share.name + " to Pocket Server:\n"
                + "1. Build the static site locally (nothing is built on the phone).\n"
                + "2. Zip the built output directory (e.g. dist/, public/, or _site/) so index.html is at the root.\n"
                + "3. Upload with: curl -X PUT \"" + host + "/_ps/deploy?publish=1\" "
                + "-H \"Authorization: Bearer $POCKET_DEPLOY_TOKEN\" --data-binary @site.zip\n"
                + "4. Omit ?publish=1 to stage a preview at /_ps/preview/<n>/, then POST /_ps/deploy/<n>/publish.\n"
                + "Ask me for the deploy token; do not hardcode it in source files.";
        copyToClipboard("Coding agent deploy instructions", prompt);
        Toast.makeText(this, "Instructions copied (no token included).", Toast.LENGTH_SHORT).show();
    }

    private void checkCaching() {
        if (!share.isPublicDomain()) {
            cachingStatusText.setText("Connect a domain to check Cloudflare caching.");
            return;
        }
        cachingStatusText.setText("Checking Cloudflare cache…");
        Executors.newSingleThreadExecutor().execute(() -> {
            boolean hit = CloudflareApi.checkEdgeCacheHit(share.hostname);
            if (!hit) {
                try {
                    DomainStore.DomainState ds = new DomainStore(this).load(this);
                    String token = SecretStore.get(this, SecretStore.CF_API_TOKEN);
                    if (ds.connected() && !ds.zoneId().isEmpty() && !token.isBlank()) {
                        new CloudflareApi(token).createCacheEverythingPageRuleBestEffort(ds.zoneId(), share.hostname);
                        hit = CloudflareApi.checkEdgeCacheHit(share.hostname);
                    }
                } catch (Exception ignored) {
                }
            }
            boolean finalHit = hit;
            runOnUiThread(() -> cachingStatusText.setText(finalHit
                    ? "Caching: working"
                    : "Not cached. Every visit reaches the phone."));
        });
    }

    private void confirmDeleteAllMessages() {
        new AlertDialog.Builder(this)
                .setTitle("Delete all form messages?")
                .setMessage("This removes every saved message for " + share.name + " from this phone.")
                .setPositiveButton("Delete all", (d, w) -> {
                    try (AndroidFormStore store = new AndroidFormStore(this)) {
                        store.deleteAllForShare(share.id);
                    }
                    Toast.makeText(this, "All form messages deleted.", Toast.LENGTH_SHORT).show();
                })
                .setNegativeButton("Cancel", null)
                .show();
    }

    private void save() {
        ShareConfig.Builder b = share.toBuilder();
        b.contentMode = contentModeToggle.getCheckedButtonId() == R.id.modeLiveBtn
                ? ShareConfig.CONTENT_MODE_LIVE : ShareConfig.CONTENT_MODE_RELEASES;
        b.cleanUrls = toggleCleanUrls.isChecked();
        b.spaMode = toggleSpaMode.isChecked();
        b.formsEnabled = toggleForms.isChecked();
        b.internetDeploys = toggleInternetDeploys.isChecked();
        b.deployTokenHash = pendingTokenHash == null ? "" : pendingTokenHash;
        try {
            int keep = Integer.parseInt(releasesToKeepInput.getText().toString().trim());
            b.releasesToKeep = Math.max(3, Math.min(30, keep));
        } catch (NumberFormatException ignored) {
        }
        b.githubRepo = githubRepoInput.getText().toString().trim();
        b.githubBranch = githubBranchInput.getText().toString().trim();
        if (b.githubBranch.isEmpty()) b.githubBranch = "main";
        b.githubFolder = githubFolderInput.getText().toString().trim();
        if (b.githubFolder.isEmpty()) b.githubFolder = "/";
        b.githubAutoPublish = toggleGithubAutoPublish.isChecked();

        String ghToken = githubTokenInput.getText().toString().trim();
        if (!ghToken.isEmpty()) {
            SecretStore.put(this, "github_token_" + share.id, ghToken);
        }

        repo.saveShare(b.build());
        ServerService.sync(this);
        Toast.makeText(this, "Site settings saved.", Toast.LENGTH_SHORT).show();
        finish();
    }

    private void copyToClipboard(String label, String text) {
        ClipboardManager cm = (ClipboardManager) getSystemService(CLIPBOARD_SERVICE);
        if (cm != null) {
            cm.setPrimaryClip(ClipData.newPlainText(label, text));
        }
    }
}
