package dev.tanzir.pocketserver.ui;

import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Intent;
import android.net.Uri;
import android.os.Bundle;
import android.provider.Settings;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.TextView;
import android.widget.Toast;

import androidx.activity.result.ActivityResultLauncher;
import androidx.activity.result.contract.ActivityResultContracts;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.appcompat.app.AlertDialog;
import androidx.core.content.ContextCompat;
import androidx.fragment.app.Fragment;

import dev.tanzir.pocketserver.R;
import dev.tanzir.pocketserver.ServerService;
import dev.tanzir.pocketserver.app.ServerState;
import dev.tanzir.pocketserver.cloudflare.DomainStore;
import dev.tanzir.pocketserver.data.ShareConfig;
import dev.tanzir.pocketserver.data.ShareRepository;
import dev.tanzir.pocketserver.service.RouteMonitor;
import dev.tanzir.pocketserver.ui.widget.StatusLedView;

import java.util.List;

public final class ReachFragment extends Fragment {
    private StatusLedView wifiLed;
    private TextView wifiBody;
    private View allowNearbyBtn;
    private StatusLedView devicesLed;
    private TextView devicesBody;
    private View getTailscaleBtn;
    private StatusLedView internetLed;
    private TextView internetBody;
    private TextView domainSub;
    private TextView domainTag;
    private View mediaNote;

    private final ActivityResultLauncher<String> nearbyPermLauncher =
            registerForActivityResult(new ActivityResultContracts.RequestPermission(), granted -> {
                if (isAdded()) {
                    ServerService.sync(requireContext());
                    render(ServerState.get().snapshot());
                }
            });

    private final ServerState.Listener stateListener = snapshot -> {
        if (getActivity() != null) {
            getActivity().runOnUiThread(() -> render(snapshot));
        }
    };

    @Nullable
    @Override
    public View onCreateView(@NonNull LayoutInflater inflater, @Nullable ViewGroup container,
                             @Nullable Bundle savedInstanceState) {
        return inflater.inflate(R.layout.fragment_reach, container, false);
    }

    @Override
    public void onViewCreated(@NonNull View view, @Nullable Bundle savedInstanceState) {
        wifiLed = view.findViewById(R.id.reachWifiLed);
        wifiBody = view.findViewById(R.id.reachWifiBody);
        allowNearbyBtn = view.findViewById(R.id.allowNearbyBtn);
        devicesLed = view.findViewById(R.id.reachDevicesLed);
        devicesBody = view.findViewById(R.id.reachDevicesBody);
        getTailscaleBtn = view.findViewById(R.id.reachGetTailscaleBtn);
        internetLed = view.findViewById(R.id.reachInternetLed);
        internetBody = view.findViewById(R.id.reachInternetBody);
        domainSub = view.findViewById(R.id.reachDomainSub);
        domainTag = view.findViewById(R.id.reachDomainTag);
        mediaNote = view.findViewById(R.id.reachMediaNote);

        view.findViewById(R.id.reachWifiCard).setOnClickListener(v -> {
            String ip = ServerState.get().snapshot().lanIp();
            if (!ip.isEmpty()) {
                ClipboardManager cm = requireContext().getSystemService(ClipboardManager.class);
                if (cm != null) {
                    cm.setPrimaryClip(ClipData.newPlainText("Wi-Fi IP", ip));
                    Toast.makeText(requireContext(), R.string.address_copied, Toast.LENGTH_SHORT).show();
                }
            }
        });

        allowNearbyBtn.setOnClickListener(v -> {
            if (shouldShowRequestPermissionRationale(RouteMonitor.PERMISSION_LOCAL_NETWORK)) {
                nearbyPermLauncher.launch(RouteMonitor.PERMISSION_LOCAL_NETWORK);
            } else {
                try {
                    nearbyPermLauncher.launch(RouteMonitor.PERMISSION_LOCAL_NETWORK);
                } catch (Exception e) {
                    Intent settings = new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                            Uri.fromParts("package", requireContext().getPackageName(), null));
                    startActivity(settings);
                }
            }
        });

        view.findViewById(R.id.reachDevicesCard).setOnClickListener(v -> {
            Intent launch = requireContext().getPackageManager().getLaunchIntentForPackage("com.tailscale.ipn");
            if (launch != null) startActivity(launch);
        });

        getTailscaleBtn.setOnClickListener(v -> startActivity(
                new Intent(Intent.ACTION_VIEW, Uri.parse("https://tailscale.com/download/android"))));

        view.findViewById(R.id.reachMyDomainRow).setOnClickListener(v -> {
            DomainStore.DomainState ds = new DomainStore(requireContext()).load(requireContext());
            if (ds.connected() && !ds.zoneName().isEmpty()) {
                startActivity(new Intent(requireContext(), DomainManageActivity.class));
            } else {
                startActivity(new Intent(requireContext(), DomainSetupActivity.class));
            }
        });

        view.findViewById(R.id.reachQuickRow).setOnClickListener(v -> showQuickAddressDialog());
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
        boolean nearbyDenied = RouteMonitor.isLocalNetworkPermissionDenied(requireContext());

        // This Wi-Fi
        if (nearbyDenied) {
            wifiLed.setState(StatusLedView.State.ERROR);
            wifiBody.setText("Android is blocking visitors on this Wi-Fi. Allow Nearby devices for Pocket Server.");
            allowNearbyBtn.setVisibility(View.VISIBLE);
        } else if (snap.lanIp().isEmpty()) {
            wifiLed.setState(StatusLedView.State.IDLE);
            wifiBody.setText("Not connected to Wi-Fi.");
            allowNearbyBtn.setVisibility(View.GONE);
        } else {
            wifiLed.setState(toLed(snap.wifiRouteStatus()));
            String ssid = snap.wifiSsid().isEmpty() ? "Wi-Fi" : snap.wifiSsid();
            wifiBody.setText(ssid + " at " + snap.lanIp() + ". Visitors scan the pass instead of typing.");
            allowNearbyBtn.setVisibility(View.GONE);
        }

        // My devices (Tailscale)
        if (!snap.tailscaleIp().isEmpty()) {
            devicesLed.setState(toLed(snap.tailscaleRouteStatus()));
            devicesBody.setText("Tailscale is on as " + snap.tailscaleIp()
                    + ". Private and encrypted, free for up to 6 people.");
            getTailscaleBtn.setVisibility(View.GONE);
        } else {
            devicesLed.setState(StatusLedView.State.IDLE);
            devicesBody.setText("Install Tailscale and sign in. Then every share can reach your own devices privately.");
            getTailscaleBtn.setVisibility(View.VISIBLE);
        }

        // Anyone with the link
        DomainStore.DomainState ds = new DomainStore(requireContext()).load(requireContext());
        internetLed.setState(toLed(snap.internetRouteStatus()));
        if (!snap.internetRouteNote().isEmpty() && snap.internetRouteStatus() == ServerState.RouteStatus.WARN) {
            internetBody.setText(snap.internetRouteNote());
        } else {
            internetBody.setText("Works even when your provider uses carrier NAT. No router settings needed.");
        }

        if (ds.connected() && !ds.zoneName().isEmpty()) {
            domainSub.setText(ds.zoneName());
            domainSub.setVisibility(View.VISIBLE);
            if (snap.cloudflareConnected()) {
                domainTag.setText("Connected");
                domainTag.setBackgroundResource(R.drawable.bg_tag_primary);
                domainTag.setTextColor(ContextCompat.getColor(requireContext(), R.color.ps_primary));
            } else {
                domainTag.setText("Connecting…");
                domainTag.setBackgroundResource(R.drawable.bg_tag_neutral);
                domainTag.setTextColor(ContextCompat.getColor(requireContext(), R.color.ps_ink_muted));
            }
        } else {
            domainSub.setVisibility(View.GONE);
            domainTag.setText("Not set up");
            domainTag.setBackgroundResource(R.drawable.bg_tag_neutral);
            domainTag.setTextColor(ContextCompat.getColor(requireContext(), R.color.ps_ink_muted));
        }

        // Amber media note shown while any share uses My domain
        List<ShareConfig> shares = new ShareRepository(requireContext()).listShares();
        boolean anyUsesDomain = false;
        for (ShareConfig s : shares) {
            if (s.isPublicDomain()) {
                anyUsesDomain = true;
                break;
            }
        }
        mediaNote.setVisibility(anyUsesDomain ? View.VISIBLE : View.GONE);
    }

    private void showQuickAddressDialog() {
        ServerState.Snapshot snap = ServerState.get().snapshot();
        String msg;
        if (!snap.quickTunnelUrl().isEmpty()) {
            ShareConfig owner = new ShareRepository(requireContext()).find(snap.quickTunnelShareId());
            String shareName = owner != null ? owner.name : "a share";
            msg = "Currently active for " + shareName + ":\n\n" + snap.quickTunnelUrl()
                    + "\n\nThis address changes whenever the server restarts.";
        } else {
            msg = "No quick address is running right now. Pick Anyone with the link, then Quick address when creating a share.";
        }
        new AlertDialog.Builder(requireContext())
                .setTitle("Quick address")
                .setMessage(msg)
                .setPositiveButton("OK", null)
                .show();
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
