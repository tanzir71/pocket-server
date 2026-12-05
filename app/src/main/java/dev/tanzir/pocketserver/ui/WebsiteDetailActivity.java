package dev.tanzir.pocketserver.ui;

import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Intent;
import android.os.Bundle;
import android.text.format.DateUtils;
import android.view.ContextThemeWrapper;
import android.view.LayoutInflater;
import android.view.Menu;
import android.view.MenuItem;
import android.view.View;
import android.view.ViewGroup;
import android.widget.ImageButton;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;

import androidx.appcompat.app.AlertDialog;
import androidx.appcompat.app.AppCompatActivity;
import androidx.core.content.ContextCompat;

import com.google.android.material.appbar.MaterialToolbar;
import com.google.android.material.button.MaterialButton;
import com.google.android.material.snackbar.Snackbar;

import dev.tanzir.pocketserver.NetworkAddresses;
import dev.tanzir.pocketserver.R;
import dev.tanzir.pocketserver.ServerService;
import dev.tanzir.pocketserver.app.ServerState;
import dev.tanzir.pocketserver.cloudflare.CloudflareApi;
import dev.tanzir.pocketserver.cloudflare.DomainStore;
import dev.tanzir.pocketserver.data.Reach;
import dev.tanzir.pocketserver.data.SecretStore;
import dev.tanzir.pocketserver.data.ShareConfig;
import dev.tanzir.pocketserver.data.ShareRepository;
import dev.tanzir.pocketserver.http.ActivityLog;
import dev.tanzir.pocketserver.ui.widget.PassView;
import dev.tanzir.pocketserver.website.AndroidFormStore;
import dev.tanzir.pocketserver.website.FormStore;
import dev.tanzir.pocketserver.website.ReleaseManager;

import java.io.File;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.Executors;

/**
 * Screen 04b: Website share detail with Pass, Update site, This week analytics,
 * Releases (last 3 + Roll back), Form messages preview, Site settings summary, and Addresses.
 */
public final class WebsiteDetailActivity extends AppCompatActivity {
    public static final String EXTRA_SHARE_ID = "share_id";
    public static final String EXTRA_SNACKBAR = "snackbar";

    private static final int MENU_EDIT = 1;
    private static final int MENU_SEND_PASS = 2;
    private static final int MENU_FULLSCREEN = 3;
    private static final int MENU_DELETE = 4;

    private String shareId;
    private ShareRepository repo;
    private ShareConfig share;
    private AndroidFormStore formStore;

    private View rootView;
    private MaterialToolbar toolbar;
    private PassView passView;
    private MaterialButton pauseResumeBtn;
    private TextView statVisits;
    private TextView statFromCache;
    private TextView statMessages;
    private TextView statCaption;
    private LinearLayout releasesCard;
    private TextView rulesWarningBanner;
    private LinearLayout messagesPreviewCard;
    private LinearLayout siteSettingsSummaryCard;
    private LinearLayout addressesContainer;
    private boolean analyticsLoaded;

    private final ServerState.Listener stateListener = snapshot -> runOnUiThread(() -> render(snapshot));

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_website_detail);
        shareId = getIntent().getStringExtra(EXTRA_SHARE_ID);
        repo = new ShareRepository(this);
        formStore = new AndroidFormStore(this);

        rootView = findViewById(R.id.webDetailRoot);
        toolbar = findViewById(R.id.webDetailToolbar);
        passView = findViewById(R.id.webDetailPass);
        pauseResumeBtn = findViewById(R.id.webPauseResumeBtn);
        statVisits = findViewById(R.id.statVisits);
        statFromCache = findViewById(R.id.statFromCache);
        statMessages = findViewById(R.id.statMessages);
        statCaption = findViewById(R.id.statCaption);
        releasesCard = findViewById(R.id.releasesCard);
        rulesWarningBanner = findViewById(R.id.rulesWarningBanner);
        messagesPreviewCard = findViewById(R.id.messagesPreviewCard);
        siteSettingsSummaryCard = findViewById(R.id.siteSettingsSummaryCard);
        addressesContainer = findViewById(R.id.webAddressesContainer);

        setSupportActionBar(toolbar);
        toolbar.setNavigationOnClickListener(v -> finish());

        findViewById(R.id.updateSiteBtn).setOnClickListener(v -> openUpdateSiteSheet());
        pauseResumeBtn.setOnClickListener(v -> togglePause());
        findViewById(R.id.openInboxBtn).setOnClickListener(v -> openInbox());
        findViewById(R.id.editSiteSettingsBtn).setOnClickListener(v -> openSiteSettings());
        passView.setOnClickListener(v -> openPassFullscreen());

        String snack = getIntent().getStringExtra(EXTRA_SNACKBAR);
        if (snack != null && !snack.isEmpty()) {
            Snackbar.make(rootView, snack, Snackbar.LENGTH_SHORT).show();
        }
    }

    @Override
    protected void onDestroy() {
        if (formStore != null) formStore.close();
        super.onDestroy();
    }

    @Override
    public boolean onCreateOptionsMenu(Menu menu) {
        menu.add(0, MENU_EDIT, 1, "Edit share");
        menu.add(0, MENU_SEND_PASS, 2, "Send pass");
        menu.add(0, MENU_FULLSCREEN, 3, "Show pass full screen");
        menu.add(0, MENU_DELETE, 4, "Delete share");
        return true;
    }

    @Override
    public boolean onOptionsItemSelected(MenuItem item) {
        return switch (item.getItemId()) {
            case MENU_EDIT -> {
                Intent i = new Intent(this, ShareEditorActivity.class);
                i.putExtra(ShareEditorActivity.EXTRA_SHARE_ID, shareId);
                startActivity(i);
                yield true;
            }
            case MENU_SEND_PASS -> { openSendPassSheet(); yield true; }
            case MENU_FULLSCREEN -> { openPassFullscreen(); yield true; }
            case MENU_DELETE -> { confirmDelete(); yield true; }
            default -> super.onOptionsItemSelected(item);
        };
    }

    @Override
    protected void onStart() {
        super.onStart();
        ServerState.get().addListener(stateListener);
    }

    @Override
    protected void onStop() {
        ServerState.get().removeListener(stateListener);
        super.onStop();
    }

    @Override
    protected void onResume() {
        super.onResume();
        render(ServerState.get().snapshot());
    }

    private void render(ServerState.Snapshot snap) {
        share = repo.find(shareId);
        if (share == null) {
            finish();
            return;
        }
        toolbar.setTitle(share.name);

        ServerState.ShareRuntime rt = snap.shares().get(share.id);
        String bestAddr = ShareDetailActivity.bestAddressFor(share, snap, rt);
        String password = share.passwordOn ? SecretStore.get(this, share.passwordSecretRef) : "";
        String addrCaption = share.isQuickTunnel() ? "Temporary address" : "Address";
        passView.bind(share.name, share.passSummary(), bestAddr, password, share.passwordOn, share.paused, addrCaption);

        pauseResumeBtn.setText(share.paused ? R.string.resume : R.string.pause);

        renderStats();
        renderReleases();
        renderMessagesPreview();
        renderSiteSettingsSummary();
        renderAddresses(snap, rt);
    }

    private void renderStats() {
        List<FormStore.Submission> subs = formStore.list(share.id, 5000);
        long weekAgo = System.currentTimeMillis() - 7L * 24L * 60L * 60L * 1000L;
        int weeklyMsgs = 0;
        for (FormStore.Submission s : subs) {
            if (s.created() >= weekAgo) weeklyMsgs++;
        }
        statMessages.setText(String.valueOf(weeklyMsgs));

        if (!analyticsLoaded) {
            analyticsLoaded = true;
            ActivityLog log = new ActivityLog(new File(getFilesDir(), "activity"), share.id);
            int localOpens = 0;
            for (ActivityLog.Event e : log.recent(500)) {
                if (e.timestamp() >= weekAgo && e.type() == ActivityLog.EventType.OPEN) localOpens++;
            }
            statVisits.setText(String.valueOf(localOpens));
            statFromCache.setText("—");
            statCaption.setText("Seen by the phone (cached visits not counted)");

            if (share.isPublicDomain()) {
                Executors.newSingleThreadExecutor().execute(() -> {
                    try {
                        DomainStore.DomainState ds = new DomainStore(this).load(this);
                        String token = SecretStore.get(this, SecretStore.CF_API_TOKEN);
                        if (ds.connected() && !ds.zoneId().isEmpty() && !token.isBlank()) {
                            Instant now = Instant.now();
                            String since = now.minus(7, ChronoUnit.DAYS).toString();
                            String until = now.toString();
                            CloudflareApi.AnalyticsSummary sum = new CloudflareApi(token)
                                    .fetchWeeklyAnalytics(ds.zoneId(), share.hostname, since, until);
                            runOnUiThread(() -> {
                                statVisits.setText(String.valueOf(sum.totalRequests()));
                                statFromCache.setText(sum.totalRequests() > 0 ? (sum.cachedPercent() + "%") : "—");
                                statCaption.setText("From Cloudflare analytics for the last 7 days.");
                            });
                        }
                    } catch (Exception ignored) {
                    }
                });
            }
        }
    }

    private void renderReleases() {
        releasesCard.removeAllViews();
        ReleaseManager rm = new ReleaseManager(new File(getFilesDir(), "sites"), share.id);
        ReleaseManager.SiteManifest m = rm.loadManifest();
        List<ReleaseManager.ReleaseMeta> list = m.releases();
        if (ShareConfig.CONTENT_MODE_LIVE.equals(share.contentMode)) {
            addSimpleMessageRow(releasesCard, "Serving directly from live folder " + share.folderLabel + ".");
            rulesWarningBanner.setVisibility(View.GONE);
            return;
        }
        if (list.isEmpty()) {
            addSimpleMessageRow(releasesCard, "No releases yet. Tap Update site to publish.");
            rulesWarningBanner.setVisibility(View.GONE);
            return;
        }

        int shown = Math.min(3, list.size());
        int padH = dp(16);
        int padV = dp(12);
        for (int i = 0; i < shown; i++) {
            ReleaseManager.ReleaseMeta r = list.get(i);
            LinearLayout row = new LinearLayout(this);
            row.setOrientation(LinearLayout.HORIZONTAL);
            row.setGravity(android.view.Gravity.CENTER_VERTICAL);
            row.setPadding(padH, padV, padH, padV);

            LinearLayout col = new LinearLayout(this);
            col.setOrientation(LinearLayout.VERTICAL);
            col.setLayoutParams(new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

            TextView title = new TextView(this);
            title.setText("Release " + r.n());
            title.setTextAppearance(R.style.TextAppearance_PS_Body);
            col.addView(title);

            CharSequence ago = DateUtils.getRelativeTimeSpanString(
                    r.createdAt(), System.currentTimeMillis(), DateUtils.MINUTE_IN_MILLIS);
            String detail = r.files() + " files, " + formatBytes(r.bytes()) + ", " + ago;
            if (!r.sourceDetail().isEmpty()) detail += " (" + r.sourceDetail() + ")";
            TextView sub = new TextView(this);
            sub.setText(detail);
            sub.setTextAppearance(R.style.TextAppearance_PS_Caption);
            col.addView(sub);
            row.addView(col);

            if (r.n() == m.live()) {
                TextView badge = new TextView(this);
                badge.setText("Live");
                badge.setTextAppearance(R.style.TextAppearance_PS_Caption);
                badge.setTextColor(ContextCompat.getColor(this, R.color.ps_primary));
                badge.setPadding(dp(10), dp(4), dp(10), dp(4));
                row.addView(badge);
            } else {
                MaterialButton rb = new MaterialButton(new ContextThemeWrapper(this, R.style.Widget_PS_Button_Quiet));
                rb.setText("Roll back");
                rb.setOnClickListener(v -> confirmRollback(rm, r.n(), m.live()));
                row.addView(rb);
            }
            releasesCard.addView(row);

            if (i < shown - 1) {
                addDivider(releasesCard);
            }
        }
        rulesWarningBanner.setVisibility(View.GONE);
    }

    private void confirmRollback(ReleaseManager rm, int targetRelease, int liveRelease) {
        String msg = "Roll back to release " + targetRelease
                + "? Visitors see it right away. Release " + liveRelease + " stays available.";
        new AlertDialog.Builder(this)
                .setTitle("Roll back site")
                .setMessage(msg)
                .setPositiveButton("Roll back", (d, w) -> {
                    try {
                        rm.rollback(targetRelease, share.releasesToKeep);
                        ServerService.notifyWebsitePublished(this, share, targetRelease, null, "this phone", true);
                        renderReleases();
                        Snackbar.make(rootView, "Rolled back to release " + targetRelease, Snackbar.LENGTH_SHORT).show();
                    } catch (Exception e) {
                        Snackbar.make(rootView, "Could not roll back.", Snackbar.LENGTH_SHORT).show();
                    }
                })
                .setNegativeButton("Cancel", null)
                .show();
    }

    private void renderMessagesPreview() {
        messagesPreviewCard.removeAllViews();
        List<FormStore.Submission> subs = formStore.list(share.id, 2);
        if (subs.isEmpty()) {
            addSimpleMessageRow(messagesPreviewCard, "No form messages yet.");
            return;
        }
        int padH = dp(16);
        int padV = dp(12);
        for (int i = 0; i < subs.size(); i++) {
            FormStore.Submission s = subs.get(i);
            LinearLayout row = new LinearLayout(this);
            row.setOrientation(LinearLayout.VERTICAL);
            row.setPadding(padH, padV, padH, padV);
            row.setOnClickListener(v -> openInbox());

            TextView top = new TextView(this);
            String prefix = s.read() ? "" : "Unread: ";
            top.setText(prefix + s.senderDisplay() + " (" + s.form() + ")");
            top.setTextAppearance(R.style.TextAppearance_PS_Body);
            row.addView(top);

            String snippet = s.fields().getOrDefault("message", "");
            if (snippet.isEmpty() && !s.fields().isEmpty()) {
                snippet = s.fields().values().iterator().next();
            }
            CharSequence ago = DateUtils.getRelativeTimeSpanString(
                    s.created(), System.currentTimeMillis(), DateUtils.MINUTE_IN_MILLIS);
            TextView sub = new TextView(this);
            sub.setText((snippet.isEmpty() ? "Form submission" : snippet) + " (" + ago + ")");
            sub.setMaxLines(2);
            sub.setTextAppearance(R.style.TextAppearance_PS_Caption);
            row.addView(sub);

            messagesPreviewCard.addView(row);
            if (i < subs.size() - 1) addDivider(messagesPreviewCard);
        }
    }

    private void renderSiteSettingsSummary() {
        siteSettingsSummaryCard.removeAllViews();
        addKeyValueRow(siteSettingsSummaryCard, "Content mode",
                ShareConfig.CONTENT_MODE_LIVE.equals(share.contentMode) ? "Live folder" : "Releases", true);
        addKeyValueRow(siteSettingsSummaryCard, "Clean URLs", share.cleanUrls ? "On" : "Off", true);
        addKeyValueRow(siteSettingsSummaryCard, "Single-page app", share.spaMode ? "On" : "Off", true);
        addKeyValueRow(siteSettingsSummaryCard, "Forms", share.formsEnabled ? "On" : "Off", true);
        addKeyValueRow(siteSettingsSummaryCard, "Deploy page on internet", share.internetDeploys ? "On" : "Off", false);
    }

    private void renderAddresses(ServerState.Snapshot snap, ServerState.ShareRuntime rt) {
        addressesContainer.removeAllViews();
        LayoutInflater inflater = LayoutInflater.from(this);
        if (share.reach == Reach.PUBLIC) {
            String pub = rt != null && !rt.publicUrl().isEmpty() ? rt.publicUrl()
                    : (share.isPublicDomain() ? "https://" + share.hostname + "/" : snap.quickTunnelUrl());
            if (pub != null && !pub.isEmpty()) {
                addAddressRow(inflater, R.drawable.ic_globe,
                        share.isQuickTunnel() ? "Temporary address" : "Anyone with the link", pub);
            }
        }
        if (share.reach == Reach.TAILNET || share.reach == Reach.PUBLIC) {
            String ts = rt != null && !rt.tailscaleUrl().isEmpty() ? rt.tailscaleUrl()
                    : NetworkAddresses.httpUrl(snap.tailscaleIp(), share.port);
            if (!ts.isEmpty()) {
                addAddressRow(inflater, R.drawable.ic_devices, "My devices (Tailscale)", ts);
            }
        }
        String lan = rt != null && !rt.lanUrl().isEmpty() ? rt.lanUrl()
                : NetworkAddresses.httpUrl(snap.lanIp(), share.port);
        if (!lan.isEmpty()) {
            addAddressRow(inflater, R.drawable.ic_wifi, "This Wi-Fi", lan);
        }
    }

    private void addAddressRow(LayoutInflater inflater, int iconRes, String routeLabel, String url) {
        View row = inflater.inflate(R.layout.item_address, addressesContainer, false);
        ((ImageView) row.findViewById(R.id.addressIcon)).setImageResource(iconRes);
        ((TextView) row.findViewById(R.id.addressRouteLabel)).setText(routeLabel);
        ((TextView) row.findViewById(R.id.addressValue)).setText(url);
        ImageButton copyBtn = row.findViewById(R.id.addressCopyBtn);
        copyBtn.setOnClickListener(v -> copyText(url, getString(R.string.address_copied)));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.bottomMargin = dp(8);
        row.setLayoutParams(lp);
        addressesContainer.addView(row);
    }

    private void addKeyValueRow(LinearLayout parent, String key, String value, boolean divider) {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setPadding(dp(16), dp(12), dp(16), dp(12));
        TextView k = new TextView(this);
        k.setText(key);
        k.setTextAppearance(R.style.TextAppearance_PS_Body);
        k.setLayoutParams(new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        TextView v = new TextView(this);
        v.setText(value);
        v.setTextAppearance(R.style.TextAppearance_PS_BodyS);
        row.addView(k);
        row.addView(v);
        parent.addView(row);
        if (divider) addDivider(parent);
    }

    private void addSimpleMessageRow(LinearLayout parent, String text) {
        TextView tv = new TextView(this);
        tv.setText(text);
        tv.setTextAppearance(R.style.TextAppearance_PS_BodyS);
        tv.setPadding(dp(16), dp(14), dp(16), dp(14));
        parent.addView(tv);
    }

    private void addDivider(LinearLayout parent) {
        View d = new View(this);
        d.setLayoutParams(new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 1));
        d.setBackgroundColor(ContextCompat.getColor(this, R.color.ps_line));
        parent.addView(d);
    }

    private void openUpdateSiteSheet() {
        UpdateSiteSheet sheet = UpdateSiteSheet.newInstance(shareId);
        sheet.setOnReleaseUpdated(() -> runOnUiThread(() -> render(ServerState.get().snapshot())));
        sheet.show(getSupportFragmentManager(), "update_site");
    }

    private void openInbox() {
        Intent i = new Intent(this, FormInboxActivity.class);
        i.putExtra(FormInboxActivity.EXTRA_SHARE_ID, shareId);
        startActivity(i);
    }

    private void openSiteSettings() {
        Intent i = new Intent(this, SiteSettingsActivity.class);
        i.putExtra(SiteSettingsActivity.EXTRA_SHARE_ID, shareId);
        startActivity(i);
    }

    private void openSendPassSheet() {
        SendPassSheet.newInstance(shareId).show(getSupportFragmentManager(), "send_pass");
    }

    private void openPassFullscreen() {
        Intent i = new Intent(this, PassFullscreenActivity.class);
        i.putExtra(PassFullscreenActivity.EXTRA_SHARE_ID, shareId);
        startActivity(i);
    }

    private void togglePause() {
        if (share == null) return;
        ShareConfig.Builder b = share.toBuilder();
        b.paused = !share.paused;
        repo.saveShare(b.build());
        ServerService.sync(this);
        render(ServerState.get().snapshot());
    }

    private void confirmDelete() {
        if (share == null) return;
        new AlertDialog.Builder(this)
                .setTitle("Delete " + share.name + "?")
                .setMessage("Your files stay on the phone. Saved releases and form messages for this share will be removed.")
                .setPositiveButton("Delete", (d, w) -> {
                    formStore.deleteAllForShare(share.id);
                    repo.deleteShare(share.id, SecretStore.android(this));
                    ServerService.sync(this);
                    finish();
                })
                .setNegativeButton("Cancel", null)
                .show();
    }

    private void copyText(String text, String confirmation) {
        ClipboardManager cm = (ClipboardManager) getSystemService(CLIPBOARD_SERVICE);
        if (cm != null) {
            cm.setPrimaryClip(ClipData.newPlainText("Pocket Server", text));
            Snackbar.make(rootView, confirmation, Snackbar.LENGTH_SHORT).show();
        }
    }

    private int dp(int v) {
        return Math.round(v * getResources().getDisplayMetrics().density);
    }

    private static String formatBytes(long b) {
        if (b < 1024) return b + " B";
        if (b < 1048576) return String.format(Locale.US, "%.1f KB", b / 1024.0);
        return String.format(Locale.US, "%.1f MB", b / 1048576.0);
    }
}
