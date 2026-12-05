package dev.tanzir.pocketserver.ui;

import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Intent;
import android.os.Bundle;
import android.text.format.DateUtils;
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
import dev.tanzir.pocketserver.data.GuestLink;
import dev.tanzir.pocketserver.data.PasswordHasher;
import dev.tanzir.pocketserver.data.Reach;
import dev.tanzir.pocketserver.data.SecretStore;
import dev.tanzir.pocketserver.data.ShareConfig;
import dev.tanzir.pocketserver.data.ShareRepository;
import dev.tanzir.pocketserver.http.ActivityLog;
import dev.tanzir.pocketserver.ui.widget.PassView;

import java.io.File;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Locale;

public final class ShareDetailActivity extends AppCompatActivity {
    public static final String EXTRA_SHARE_ID = "share_id";
    public static final String EXTRA_SNACKBAR = "snackbar";

    private static final int MENU_EDIT = 1;
    private static final int MENU_CHANGE_PW = 2;
    private static final int MENU_FULLSCREEN = 3;
    private static final int MENU_DELETE = 4;

    private String shareId;
    private ShareRepository repo;
    private ShareConfig share;

    private View rootView;
    private MaterialToolbar toolbar;
    private PassView passView;
    private MaterialButton pauseResumeBtn;
    private LinearLayout addressesContainer;
    private LinearLayout accessSummaryCard;
    private View guestLinksSection;
    private LinearLayout guestLinksCard;
    private LinearLayout activityCard;

    private final ServerState.Listener stateListener = snapshot -> runOnUiThread(() -> render(snapshot));

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_share_detail);
        shareId = getIntent().getStringExtra(EXTRA_SHARE_ID);
        repo = new ShareRepository(this);

        rootView = findViewById(R.id.detailRoot);
        toolbar = findViewById(R.id.detailToolbar);
        passView = findViewById(R.id.detailPass);
        pauseResumeBtn = findViewById(R.id.pauseResumeBtn);
        addressesContainer = findViewById(R.id.addressesContainer);
        accessSummaryCard = findViewById(R.id.accessSummaryCard);
        guestLinksSection = findViewById(R.id.guestLinksSection);
        guestLinksCard = findViewById(R.id.guestLinksCard);
        activityCard = findViewById(R.id.activityCard);

        setSupportActionBar(toolbar);
        toolbar.setNavigationOnClickListener(v -> finish());

        findViewById(R.id.sendPassBtn).setOnClickListener(v -> openSendPassSheet());
        pauseResumeBtn.setOnClickListener(v -> togglePause());
        findViewById(R.id.editAccessBtn).setOnClickListener(v -> openEditor());
        passView.setOnClickListener(v -> openPassFullscreen());

        String snack = getIntent().getStringExtra(EXTRA_SNACKBAR);
        if (snack != null && !snack.isEmpty()) {
            Snackbar.make(rootView, snack, Snackbar.LENGTH_SHORT).show();
        }
    }

    @Override
    public boolean onCreateOptionsMenu(Menu menu) {
        menu.add(0, MENU_EDIT, 1, "Edit");
        menu.add(0, MENU_CHANGE_PW, 2, "Change password");
        menu.add(0, MENU_FULLSCREEN, 3, "Show pass full screen");
        menu.add(0, MENU_DELETE, 4, "Delete share");
        return true;
    }

    @Override
    public boolean onOptionsItemSelected(MenuItem item) {
        return switch (item.getItemId()) {
            case MENU_EDIT -> { openEditor(); yield true; }
            case MENU_CHANGE_PW -> { rotatePassword(); yield true; }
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

    private void render(ServerState.Snapshot snap) {
        share = repo.find(shareId);
        if (share == null) {
            finish();
            return;
        }
        toolbar.setTitle(share.name);

        ServerState.ShareRuntime rt = snap.shares().get(share.id);
        String bestAddr = bestAddressFor(share, snap, rt);
        String password = share.passwordOn ? SecretStore.get(this, share.passwordSecretRef) : "";
        String addrCaption = share.isQuickTunnel() ? "Temporary address" : "Address";
        passView.bind(share.name, share.passSummary(), bestAddr, password, share.passwordOn, share.paused, addrCaption);

        pauseResumeBtn.setText(share.paused ? R.string.resume : R.string.pause);

        renderAddresses(snap, rt);
        renderAccessSummary();
        renderGuestLinks();
        renderActivity();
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
        lp.bottomMargin = Math.round(8f * getResources().getDisplayMetrics().density);
        row.setLayoutParams(lp);
        addressesContainer.addView(row);
    }

    private void renderAccessSummary() {
        accessSummaryCard.removeAllViews();
        String pwDesc;
        if (!share.passwordOn) {
            pwDesc = "Off";
        } else {
            long days = Math.max(0, (System.currentTimeMillis() - share.passwordChangedAt) / (24L * 60 * 60 * 1000));
            pwDesc = days == 0 ? "On. Changed today" : "On. Changed " + days + (days == 1 ? " day ago" : " days ago");
        }
        addKeyValueRow(accessSummaryCard, "Password", pwDesc, true);
        addKeyValueRow(accessSummaryCard, "Uploads", share.allowUploads ? "On" : "Off", true);
        String expDesc = "Never";
        if (share.expiresAt != null && share.expiresAt > 0) {
            String d = new SimpleDateFormat("d MMM", Locale.US).format(new Date(share.expiresAt));
            long daysLeft = Math.max(0, (share.expiresAt - System.currentTimeMillis()) / (24L * 60 * 60 * 1000));
            expDesc = d + ", in " + daysLeft + (daysLeft == 1 ? " day" : " days");
        }
        addKeyValueRow(accessSummaryCard, "Expires", expDesc, true);
        int activeLinks = share.activeGuestLinkCount(System.currentTimeMillis());
        addKeyValueRow(accessSummaryCard, "Guest links", activeLinks + " active", false);
    }

    private void renderGuestLinks() {
        long now = System.currentTimeMillis();
        List<GuestLink> active = new ArrayList<>();
        for (GuestLink g : share.guestLinks) {
            if (g.isActive(now)) active.add(g);
        }
        guestLinksCard.removeAllViews();
        if (active.isEmpty()) {
            guestLinksSection.setVisibility(View.GONE);
            return;
        }
        guestLinksSection.setVisibility(View.VISIBLE);
        int pad = Math.round(16f * getResources().getDisplayMetrics().density);
        for (int i = 0; i < active.size(); i++) {
            GuestLink g = active.get(i);
            LinearLayout row = new LinearLayout(this);
            row.setOrientation(LinearLayout.HORIZONTAL);
            row.setGravity(android.view.Gravity.CENTER_VERTICAL);
            row.setPadding(pad, pad / 2, pad / 2, pad / 2);

            LinearLayout col = new LinearLayout(this);
            col.setOrientation(LinearLayout.VERTICAL);
            col.setLayoutParams(new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
            TextView title = new TextView(this);
            title.setTextAppearance(R.style.TextAppearance_PS_Body);
            title.setText(g.label.isEmpty() ? "Guest link" : g.label);
            TextView sub = new TextView(this);
            sub.setTextAppearance(R.style.TextAppearance_PS_Caption);
            sub.setText(guestLinkSummary(g));
            col.addView(title);
            col.addView(sub);
            row.addView(col);

            MaterialButton revokeBtn = new MaterialButton(
                    new android.view.ContextThemeWrapper(this, R.style.Widget_PS_Button_Quiet));
            revokeBtn.setText("Revoke");
            revokeBtn.setTextColor(ContextCompat.getColor(this, R.color.ps_brick));
            revokeBtn.setOnClickListener(v -> revokeGuestLink(g.id));
            row.addView(revokeBtn);

            guestLinksCard.addView(row);
            if (i < active.size() - 1) addDivider(guestLinksCard);
        }
    }

    private void renderActivity() {
        activityCard.removeAllViews();
        File activityDir = new File(getFilesDir(), "activity");
        List<ActivityLog.Event> recent = new ActivityLog(activityDir, share.id).recent(20);
        int pad = Math.round(16f * getResources().getDisplayMetrics().density);
        if (recent.isEmpty()) {
            TextView empty = new TextView(this);
            empty.setText("No visitor activity yet.");
            empty.setTextAppearance(R.style.TextAppearance_PS_BodyS);
            empty.setPadding(pad, pad, pad, pad);
            activityCard.addView(empty);
            return;
        }
        for (int i = 0; i < recent.size(); i++) {
            ActivityLog.Event ev = recent.get(i);
            LinearLayout row = new LinearLayout(this);
            row.setOrientation(LinearLayout.VERTICAL);
            row.setPadding(pad, pad * 3 / 4, pad, pad * 3 / 4);

            TextView title = new TextView(this);
            title.setTextAppearance(R.style.TextAppearance_PS_Body);
            title.setText(ev.sentence());
            TextView meta = new TextView(this);
            meta.setTextAppearance(R.style.TextAppearance_PS_Caption);
            CharSequence ago = DateUtils.getRelativeTimeSpanString(
                    ev.timestamp(), System.currentTimeMillis(), DateUtils.MINUTE_IN_MILLIS);
            meta.setText(ev.device() + " on " + ev.route() + ", " + ago);
            row.addView(title);
            row.addView(meta);
            activityCard.addView(row);
            if (i < recent.size() - 1) addDivider(activityCard);
        }
    }

    private void addKeyValueRow(LinearLayout parent, String key, String value, boolean divider) {
        int padH = Math.round(16f * getResources().getDisplayMetrics().density);
        int padV = Math.round(12f * getResources().getDisplayMetrics().density);
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setPadding(padH, padV, padH, padV);

        TextView k = new TextView(this);
        k.setTextAppearance(R.style.TextAppearance_PS_Body);
        k.setText(key);
        k.setLayoutParams(new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        TextView v = new TextView(this);
        v.setTextAppearance(R.style.TextAppearance_PS_BodyS);
        v.setText(value);
        row.addView(k);
        row.addView(v);
        parent.addView(row);
        if (divider) addDivider(parent);
    }

    private void addDivider(LinearLayout parent) {
        View d = new View(this);
        d.setLayoutParams(new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 1));
        d.setBackgroundColor(ContextCompat.getColor(this, R.color.ps_line));
        parent.addView(d);
    }

    private static String guestLinkSummary(GuestLink g) {
        StringBuilder sb = new StringBuilder();
        if (g.uploadOnly) sb.append("Upload-only. ");
        if (g.maxDownloads != null && g.maxDownloads > 0) {
            sb.append(g.downloads).append(" of ").append(g.maxDownloads).append(" downloads");
        } else if (g.expiresAt != null && g.expiresAt > 0) {
            String d = new SimpleDateFormat("d MMM HH:mm", Locale.US).format(new Date(g.expiresAt));
            sb.append("Ends ").append(d);
        } else {
            sb.append("Active");
        }
        return sb.toString();
    }

    private void togglePause() {
        if (share == null) return;
        ShareConfig.Builder b = share.toBuilder();
        b.paused = !share.paused;
        repo.saveShare(b.build());
        ServerService.sync(this);
        render(ServerState.get().snapshot());
    }

    private void rotatePassword() {
        if (share == null) return;
        String newPw = PasswordHasher.generatePassword();
        SecretStore.put(this, share.passwordSecretRef, newPw);
        PasswordHasher.HashResult hashed = PasswordHasher.hash(newPw);
        ShareConfig.Builder b = share.toBuilder();
        b.passwordOn = true;
        b.pwSalt = hashed.saltBase64();
        b.pwHash = hashed.hashBase64();
        b.passwordChangedAt = System.currentTimeMillis();
        repo.saveShare(b.build());
        ServerService.sync(this);
        render(ServerState.get().snapshot());
        Snackbar.make(rootView, "Password updated", Snackbar.LENGTH_SHORT).show();
    }

    private void revokeGuestLink(String linkId) {
        if (share == null) return;
        List<GuestLink> updated = new ArrayList<>();
        for (GuestLink g : share.guestLinks) {
            updated.add(g.id.equals(linkId) ? g.withRevoked(true) : g);
        }
        ShareConfig.Builder b = share.toBuilder();
        b.guestLinks = updated;
        repo.saveShare(b.build());
        ServerService.sync(this);
        render(ServerState.get().snapshot());
        Snackbar.make(rootView, "Guest link revoked", Snackbar.LENGTH_SHORT).show();
    }

    private void confirmDelete() {
        if (share == null) return;
        new AlertDialog.Builder(this)
                .setTitle("Delete " + share.name + "?")
                .setMessage("Visitors lose access. Files on the phone stay where they are.")
                .setNegativeButton("Cancel", null)
                .setPositiveButton("Delete", (d, w) -> {
                    repo.deleteShare(share.id, SecretStore.android(this));
                    ServerService.sync(this);
                    finish();
                })
                .show();
    }

    private void openEditor() {
        Intent intent = new Intent(this, ShareEditorActivity.class);
        intent.putExtra(ShareEditorActivity.EXTRA_SHARE_ID, shareId);
        startActivity(intent);
    }

    private void openSendPassSheet() {
        if (share == null) return;
        SendPassSheet.newInstance(share.id).show(getSupportFragmentManager(), "send_pass");
    }

    private void openPassFullscreen() {
        if (share == null) return;
        Intent intent = new Intent(this, PassFullscreenActivity.class);
        intent.putExtra(PassFullscreenActivity.EXTRA_SHARE_ID, share.id);
        startActivity(intent);
    }

    private void copyText(String text, String toast) {
        ClipboardManager cm = getSystemService(ClipboardManager.class);
        if (cm != null) {
            cm.setPrimaryClip(ClipData.newPlainText("Address", text));
            Snackbar.make(rootView, toast, Snackbar.LENGTH_SHORT).show();
        }
    }

    public static String bestAddressFor(ShareConfig share, ServerState.Snapshot snap,
                                        ServerState.ShareRuntime rt) {
        if (rt != null && !rt.bestUrl().isEmpty()) return rt.bestUrl();
        if (share.reach == Reach.PUBLIC) {
            if (share.isPublicDomain()) return "https://" + share.hostname + "/";
            if (!snap.quickTunnelUrl().isEmpty() && share.id.equals(snap.quickTunnelShareId())) {
                return snap.quickTunnelUrl();
            }
        }
        if ((share.reach == Reach.TAILNET || share.reach == Reach.PUBLIC) && !snap.tailscaleIp().isEmpty()) {
            return NetworkAddresses.httpUrl(snap.tailscaleIp(), share.port);
        }
        if (!snap.lanIp().isEmpty()) {
            return NetworkAddresses.httpUrl(snap.lanIp(), share.port);
        }
        return "http://127.0.0.1:" + share.port + "/";
    }
}
