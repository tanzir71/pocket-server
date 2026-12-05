package dev.tanzir.pocketserver.ui;

import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.Intent;
import android.net.Uri;
import android.os.Bundle;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.TextView;
import android.widget.Toast;

import androidx.activity.result.ActivityResultLauncher;
import androidx.activity.result.contract.ActivityResultContracts;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.documentfile.provider.DocumentFile;

import com.google.android.material.bottomsheet.BottomSheetDialogFragment;

import dev.tanzir.pocketserver.NetworkAddresses;
import dev.tanzir.pocketserver.R;
import dev.tanzir.pocketserver.ServerService;
import dev.tanzir.pocketserver.app.ServerState;
import dev.tanzir.pocketserver.data.ShareConfig;
import dev.tanzir.pocketserver.data.ShareRepository;
import dev.tanzir.pocketserver.website.DeployController;
import dev.tanzir.pocketserver.website.ReleaseManager;
import dev.tanzir.pocketserver.website.SafReleaseImporter;

import java.io.File;
import java.util.concurrent.Executors;

/**
 * Screen 05b: Update site bottom sheet (folder on phone, .zip file, pull from GitHub,
 * and "From your computer" deploy URL + fresh 6-digit single-use deploy code).
 */
public final class UpdateSiteSheet extends BottomSheetDialogFragment {
    private static final String ARG_SHARE_ID = "share_id";

    private String shareId;
    private ShareConfig share;
    private TextView deployAddressText;
    private TextView internetDeploysNote;
    private TextView deployCodeText;
    private TextView githubRowSubtitle;
    private TextView importProgressText;
    private Runnable onReleaseUpdated;

    private final ActivityResultLauncher<Uri> folderPicker =
            registerForActivityResult(new ActivityResultContracts.OpenDocumentTree(), uri -> {
                if (uri != null) importFolder(uri);
            });

    private final ActivityResultLauncher<String[]> zipPicker =
            registerForActivityResult(new ActivityResultContracts.OpenDocument(), uri -> {
                if (uri != null) importZip(uri);
            });

    public static UpdateSiteSheet newInstance(String shareId) {
        UpdateSiteSheet s = new UpdateSiteSheet();
        Bundle b = new Bundle();
        b.putString(ARG_SHARE_ID, shareId);
        s.setArguments(b);
        return s;
    }

    public void setOnReleaseUpdated(Runnable callback) {
        this.onReleaseUpdated = callback;
    }

    @Nullable
    @Override
    public View onCreateView(@NonNull LayoutInflater inflater, @Nullable ViewGroup container,
                             @Nullable Bundle savedInstanceState) {
        return inflater.inflate(R.layout.sheet_update_site, container, false);
    }

    @Override
    public void onViewCreated(@NonNull View view, @Nullable Bundle savedInstanceState) {
        shareId = getArguments() != null ? getArguments().getString(ARG_SHARE_ID) : "";
        share = new ShareRepository(requireContext()).find(shareId);
        if (share == null) {
            dismiss();
            return;
        }

        deployAddressText = view.findViewById(R.id.deployAddressText);
        internetDeploysNote = view.findViewById(R.id.internetDeploysNote);
        deployCodeText = view.findViewById(R.id.deployCodeText);
        githubRowSubtitle = view.findViewById(R.id.githubRowSubtitle);
        importProgressText = view.findViewById(R.id.importProgressText);

        view.findViewById(R.id.rowPickFolder).setOnClickListener(v -> folderPicker.launch(null));
        view.findViewById(R.id.rowPickZip).setOnClickListener(v ->
                zipPicker.launch(new String[]{"application/zip", "application/x-zip-compressed", "*/*"}));

        if (!share.githubRepo.isEmpty()) {
            githubRowSubtitle.setText(share.githubRepo + " (" + share.githubBranch + ")");
        }
        view.findViewById(R.id.rowPullGithub).setOnClickListener(v -> {
            if (share.githubRepo.isEmpty()) {
                Intent i = new Intent(requireContext(), SiteSettingsActivity.class);
                i.putExtra(SiteSettingsActivity.EXTRA_SHARE_ID, shareId);
                startActivity(i);
                dismiss();
            } else {
                pullGithubNow();
            }
        });

        String deployUrl = chooseDeployUrl();
        deployAddressText.setText(deployUrl);
        internetDeploysNote.setVisibility(share.internetDeploys ? View.GONE : View.VISIBLE);

        view.findViewById(R.id.copyDeployAddressBtn).setOnClickListener(v -> {
            ClipboardManager cm = (ClipboardManager) requireContext().getSystemService(Context.CLIPBOARD_SERVICE);
            if (cm != null) {
                cm.setPrimaryClip(ClipData.newPlainText("Deploy address", deployUrl));
                Toast.makeText(requireContext(), "Deploy address copied", Toast.LENGTH_SHORT).show();
            }
        });

        view.findViewById(R.id.refreshCodeBtn).setOnClickListener(v -> issueFreshCode());
        issueFreshCode();
    }

    private String chooseDeployUrl() {
        ServerState.Snapshot snap = ServerState.get().snapshot();
        String base;
        if (share.internetDeploys && share.isPublicDomain()) {
            base = "https://" + share.hostname;
        } else if (!snap.lanIp().isEmpty()) {
            base = NetworkAddresses.httpUrl(snap.lanIp(), share.port).replaceAll("/$", "");
        } else if (!snap.tailscaleIp().isEmpty()) {
            base = NetworkAddresses.httpUrl(snap.tailscaleIp(), share.port).replaceAll("/$", "");
        } else {
            base = "http://127.0.0.1:" + share.port;
        }
        return base + "/_ps/deploy";
    }

    private void issueFreshCode() {
        DeployController.DeployCode code = ServerService.generateDeployCode(shareId);
        if (code == null) {
            deployCodeText.setText("Paused");
        } else {
            String raw = code.code();
            deployCodeText.setText(raw.substring(0, 3) + " " + raw.substring(3));
        }
    }

    private void importFolder(Uri uri) {
        Context app = requireContext().getApplicationContext();
        showProgress("Copying files…");
        Executors.newSingleThreadExecutor().execute(() -> {
            try {
                DocumentFile root = DocumentFile.fromTreeUri(app, uri);
                String label = root != null && root.getName() != null ? root.getName() : "Phone folder";
                ReleaseManager rm = new ReleaseManager(new File(app.getFilesDir(), "sites"), share.id);
                ReleaseManager.ReleaseMeta meta = SafReleaseImporter.importSafFolder(
                        app, uri, rm, label, count -> postProgress("Copied " + count + " files…"));
                ReleaseManager.ReleaseDiff diff = rm.diffAgainstLive(meta.n());
                rm.publish(meta.n(), share.releasesToKeep);
                ServerService.notifyWebsitePublished(app, share, meta.n(), diff, "this phone", false);
                finishImport("Release " + meta.n() + " is live (" + meta.files() + " files).");
            } catch (Exception e) {
                finishImport("Import failed: " + (e.getMessage() == null ? "could not read folder" : e.getMessage()));
            }
        });
    }

    private void importZip(Uri uri) {
        Context app = requireContext().getApplicationContext();
        showProgress("Unzipping release…");
        Executors.newSingleThreadExecutor().execute(() -> {
            try {
                ReleaseManager rm = new ReleaseManager(new File(app.getFilesDir(), "sites"), share.id);
                ReleaseManager.ReleaseMeta meta = SafReleaseImporter.importSafZip(app, uri, rm, "Zip file");
                ReleaseManager.ReleaseDiff diff = rm.diffAgainstLive(meta.n());
                rm.publish(meta.n(), share.releasesToKeep);
                ServerService.notifyWebsitePublished(app, share, meta.n(), diff, "a zip file", false);
                finishImport("Release " + meta.n() + " is live (" + meta.files() + " files).");
            } catch (Exception e) {
                finishImport("Zip import failed: " + (e.getMessage() == null ? "invalid zip" : e.getMessage()));
            }
        });
    }

    private void pullGithubNow() {
        Context app = requireContext().getApplicationContext();
        showProgress("Checking GitHub…");
        Executors.newSingleThreadExecutor().execute(() -> {
            ServerService.pollGitHubForShare(app, share);
            finishImport("Checked GitHub (" + ServerService.getGitHubLastChecked(app, share.id) + ").");
        });
    }

    private void showProgress(String text) {
        importProgressText.setText(text);
        importProgressText.setVisibility(View.VISIBLE);
    }

    private void postProgress(String text) {
        if (getActivity() != null) {
            getActivity().runOnUiThread(() -> showProgress(text));
        }
    }

    private void finishImport(String message) {
        if (getActivity() != null) {
            getActivity().runOnUiThread(() -> {
                Toast.makeText(getActivity(), message, Toast.LENGTH_LONG).show();
                if (onReleaseUpdated != null) onReleaseUpdated.run();
                dismissAllowingStateLoss();
            });
        }
    }
}
