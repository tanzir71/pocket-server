package dev.tanzir.pocketserver.ui;

import android.content.Intent;
import android.content.IntentFilter;
import android.os.BatteryManager;
import android.os.Build;
import android.os.Bundle;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.core.content.ContextCompat;
import androidx.fragment.app.Fragment;

import dev.tanzir.pocketserver.R;
import dev.tanzir.pocketserver.app.ServerState;
import dev.tanzir.pocketserver.data.Reach;
import dev.tanzir.pocketserver.data.ShareConfig;
import dev.tanzir.pocketserver.data.ShareRepository;
import dev.tanzir.pocketserver.http.ActivityLog;
import dev.tanzir.pocketserver.http.ShareKind;
import dev.tanzir.pocketserver.ui.widget.ReachStripView;
import dev.tanzir.pocketserver.ui.widget.StatusLedView;

import java.io.File;
import java.util.List;
import java.util.Locale;

public final class SharesFragment extends Fragment {
    private TextView deviceLine;
    private TextView statusTitle;
    private TextView statusSentence;
    private ReachStripView reachStrip;
    private TextView sharesCountText;
    private LinearLayout sharesListCard;
    private View emptyState;
    private View newShareFab;

    private final ServerState.Listener stateListener = snapshot -> {
        if (getActivity() != null) {
            getActivity().runOnUiThread(() -> render(snapshot));
        }
    };

    @Nullable
    @Override
    public View onCreateView(@NonNull LayoutInflater inflater, @Nullable ViewGroup container,
                             @Nullable Bundle savedInstanceState) {
        return inflater.inflate(R.layout.fragment_shares, container, false);
    }

    @Override
    public void onViewCreated(@NonNull View view, @Nullable Bundle savedInstanceState) {
        deviceLine = view.findViewById(R.id.deviceLine);
        statusTitle = view.findViewById(R.id.statusTitle);
        statusSentence = view.findViewById(R.id.statusSentence);
        reachStrip = view.findViewById(R.id.reachStrip);
        sharesCountText = view.findViewById(R.id.sharesCountText);
        sharesListCard = view.findViewById(R.id.sharesListCard);
        emptyState = view.findViewById(R.id.emptyState);
        newShareFab = view.findViewById(R.id.newShareFab);

        view.findViewById(R.id.settingsBtn).setOnClickListener(v ->
                startActivity(new Intent(requireContext(), SettingsActivity.class)));

        View.OnClickListener openEditor = v ->
                startActivity(new Intent(requireContext(), ShareEditorActivity.class));
        newShareFab.setOnClickListener(openEditor);
        view.findViewById(R.id.emptyNewShareBtn).setOnClickListener(openEditor);

        reachStrip.setOnClickListener(v -> {
            if (getActivity() instanceof MainActivity main) {
                main.switchToReachTab();
            }
        });
    }

    @Override
    public void onStart() {
        super.onStart();
        ServerState.get().addListener(stateListener);
    }

    @Override
    public void onStop() {
        ServerState.get().removeListener(stateListener);
        super.onStop();
    }

    private void render(ServerState.Snapshot snap) {
        if (!isAdded()) return;
        ShareRepository repo = new ShareRepository(requireContext());
        List<ShareConfig> shares = repo.listShares();

        // Device line
        String model = Build.MODEL != null ? Build.MODEL : "This phone";
        if (snap.lanIp().isEmpty()) {
            deviceLine.setText("Not on Wi-Fi");
        } else {
            String ssid = snap.wifiSsid().isEmpty() ? "this Wi-Fi" : snap.wifiSsid();
            deviceLine.setText(model + " on " + ssid);
        }

        // Status title
        int liveCount = snap.liveCount();
        if (snap.starting()) {
            statusTitle.setText("Starting…");
        } else if (liveCount == 0) {
            statusTitle.setText("Stopped");
        } else if (liveCount == 1) {
            statusTitle.setText("1 share live");
        } else {
            statusTitle.setText(liveCount + " shares live");
        }

        // Status sentence
        statusSentence.setText(buildStatusSentence(snap));

        // Reach strip
        String wifiSub = snap.lanIp().isEmpty() ? "Off" : snap.lanIp();
        String tsSub = snap.tailscaleIp().isEmpty() ? "Off" : "Tailscale";
        String netSub = snap.cloudflareConnected() && !snap.cloudflareZone().isEmpty()
                ? snap.cloudflareZone()
                : (!snap.quickTunnelUrl().isEmpty() ? "Quick address" : "Off");
        reachStrip.bind(
                toLed(snap.wifiRouteStatus()), wifiSub,
                toLed(snap.tailscaleRouteStatus()), tsSub,
                toLed(snap.internetRouteStatus()), netSub
        );

        // Shares list
        sharesCountText.setText(liveCount + " of " + shares.size() + " live");
        sharesListCard.removeAllViews();

        if (shares.isEmpty()) {
            sharesListCard.setVisibility(View.GONE);
            emptyState.setVisibility(View.VISIBLE);
            newShareFab.setVisibility(View.GONE);
            return;
        }
        sharesListCard.setVisibility(View.VISIBLE);
        emptyState.setVisibility(View.GONE);
        newShareFab.setVisibility(View.VISIBLE);

        LayoutInflater inflater = LayoutInflater.from(requireContext());
        File activityDir = new File(requireContext().getFilesDir(), "activity");

        for (int i = 0; i < shares.size(); i++) {
            ShareConfig share = shares.get(i);
            View row = inflater.inflate(R.layout.item_share, sharesListCard, false);
            ImageView icon = row.findViewById(R.id.shareKindIcon);
            TextView name = row.findViewById(R.id.shareName);
            TextView meta = row.findViewById(R.id.shareMeta);
            StatusLedView led = row.findViewById(R.id.shareLed);

            icon.setImageResource(iconForKind(share.kind));
            name.setText(share.name);

            ServerState.ShareRuntime rt = snap.shares().get(share.id);
            boolean isLive = rt != null && rt.running();
            boolean hasErr = rt != null && !rt.error().isEmpty();

            meta.setText(buildMetaLine(share, isLive, hasErr, rt, activityDir));
            if (hasErr) led.setState(StatusLedView.State.ERROR);
            else if (share.paused || !isLive) led.setState(StatusLedView.State.IDLE);
            else led.setState(StatusLedView.State.LIVE);

            row.setOnClickListener(v -> {
                if (share.kind == ShareKind.WEBSITE) {
                    Intent intent = new Intent(requireContext(), WebsiteDetailActivity.class);
                    intent.putExtra(WebsiteDetailActivity.EXTRA_SHARE_ID, share.id);
                    startActivity(intent);
                } else {
                    Intent intent = new Intent(requireContext(), ShareDetailActivity.class);
                    intent.putExtra(ShareDetailActivity.EXTRA_SHARE_ID, share.id);
                    startActivity(intent);
                }
            });

            sharesListCard.addView(row);
            if (i < shares.size() - 1) {
                View divider = new View(requireContext());
                LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT, 1);
                divider.setLayoutParams(lp);
                divider.setBackgroundColor(ContextCompat.getColor(requireContext(), R.color.ps_line));
                sharesListCard.addView(divider);
            }
        }
    }

    private String buildStatusSentence(ServerState.Snapshot snap) {
        int pct = snap.batteryLevel();
        float tempC = snap.batteryTempC();
        if (pct < 0) {
            Intent bat = requireContext().registerReceiver(null, new IntentFilter(Intent.ACTION_BATTERY_CHANGED));
            if (bat != null) {
                int level = bat.getIntExtra(BatteryManager.EXTRA_LEVEL, -1);
                int scale = bat.getIntExtra(BatteryManager.EXTRA_SCALE, 100);
                if (level >= 0 && scale > 0) pct = Math.round(level * 100f / scale);
                tempC = bat.getIntExtra(BatteryManager.EXTRA_TEMPERATURE, 0) / 10f;
            }
        }
        StringBuilder sb = new StringBuilder();
        if (snap.running() && snap.startedAtMs() > 0) {
            long mins = Math.max(0, (System.currentTimeMillis() - snap.startedAtMs()) / 60_000L);
            if (mins >= 1440) {
                long days = mins / 1440;
                sb.append("Up ").append(days).append(days == 1 ? " day. " : " days. ");
            } else if (mins >= 60) {
                long hrs = mins / 60;
                sb.append("Up ").append(hrs).append(hrs == 1 ? " hour. " : " hours. ");
            } else {
                sb.append("Up ").append(mins).append(mins == 1 ? " minute. " : " minutes. ");
            }
        }
        if (pct >= 0) {
            String tempStr = String.format(Locale.US, "%.0f °C.", tempC);
            if (snap.chargeLimitActive()) {
                sb.append("Battery held at ").append(pct).append("% and ").append(tempStr);
            } else {
                sb.append("Battery at ").append(pct).append("% and ").append(tempStr);
            }
        }
        return sb.toString().trim();
    }

    private static String buildMetaLine(ShareConfig share, boolean isLive, boolean hasErr,
                                        @Nullable ServerState.ShareRuntime rt, File activityDir) {
        if (hasErr && rt != null) return rt.error();
        if (share.kind == ShareKind.WEBSITE && share.isPublicDomain()) {
            return share.paused ? "Website on " + share.hostname + ". Paused" : "Website on " + share.hostname;
        }
        String reachText = switch (share.reach) {
            case LAN -> "This Wi-Fi";
            case TAILNET -> "My devices";
            case PUBLIC -> "Anyone with the link";
        };
        if (share.paused) return reachText + ". Paused";
        if (isLive && (share.kind == ShareKind.DROPBOX || share.allowUploads)) {
            int uploadsToday = new ActivityLog(activityDir, share.id).countToday(ActivityLog.EventType.UPLOAD);
            if (uploadsToday > 0) {
                return reachText + ". " + uploadsToday + (uploadsToday == 1 ? " new file today" : " new files today");
            }
        }
        return reachText;
    }

    public static int iconForKind(ShareKind kind) {
        return switch (kind) {
            case WEBSITE -> R.drawable.ic_website;
            case DROPBOX -> R.drawable.ic_inbox;
            case FOLDER -> R.drawable.ic_folder;
        };
    }

    private static StatusLedView.State toLed(ServerState.RouteStatus status) {
        return switch (status) {
            case LIVE -> StatusLedView.State.LIVE;
            case WARN -> StatusLedView.State.WARN;
            case ERROR -> StatusLedView.State.ERROR;
            case IDLE -> StatusLedView.State.IDLE;
        };
    }
}
