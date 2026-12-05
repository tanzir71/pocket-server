package dev.tanzir.pocketserver.ui;

import android.content.ClipData;
import android.content.ClipboardManager;
import android.graphics.Bitmap;
import android.os.Bundle;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.TextView;
import android.widget.Toast;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.google.android.material.bottomsheet.BottomSheetDialogFragment;
import com.google.android.material.chip.ChipGroup;

import dev.tanzir.pocketserver.R;
import dev.tanzir.pocketserver.ServerService;
import dev.tanzir.pocketserver.app.ServerState;
import dev.tanzir.pocketserver.data.GuestLink;
import dev.tanzir.pocketserver.data.PasswordHasher;
import dev.tanzir.pocketserver.data.SecretStore;
import dev.tanzir.pocketserver.data.ShareConfig;
import dev.tanzir.pocketserver.data.ShareRepository;
import dev.tanzir.pocketserver.http.ShareKind;
import dev.tanzir.pocketserver.pass.PassRenderer;
import dev.tanzir.pocketserver.ui.widget.ToggleRowView;

import java.util.ArrayList;
import java.util.List;

public final class SendPassSheet extends BottomSheetDialogFragment {
    private static final String ARG_SHARE_ID = "share_id";

    public static SendPassSheet newInstance(String shareId) {
        SendPassSheet sheet = new SendPassSheet();
        Bundle b = new Bundle();
        b.putString(ARG_SHARE_ID, shareId);
        sheet.setArguments(b);
        return sheet;
    }

    @Nullable
    @Override
    public View onCreateView(@NonNull LayoutInflater inflater, @Nullable ViewGroup container,
                             @Nullable Bundle savedInstanceState) {
        return inflater.inflate(R.layout.sheet_send_pass, container, false);
    }

    @Override
    public void onViewCreated(@NonNull View view, @Nullable Bundle savedInstanceState) {
        String shareId = getArguments() != null ? getArguments().getString(ARG_SHARE_ID) : null;
        ShareRepository repo = new ShareRepository(requireContext());
        ShareConfig share = repo.find(shareId);
        if (share == null) {
            dismiss();
            return;
        }

        ServerState.Snapshot snap = ServerState.get().snapshot();
        ServerState.ShareRuntime rt = snap.shares().get(share.id);
        String bestAddr = ShareDetailActivity.bestAddressFor(share, snap, rt);
        String baseUrl = bestAddr.endsWith("/") ? bestAddr.substring(0, bestAddr.length() - 1) : bestAddr;
        String password = share.passwordOn ? SecretStore.get(requireContext(), share.passwordSecretRef) : "";
        String previewToken = PasswordHasher.randomTokenBase64Url(16); // 22 base64url chars
        String fullGuestUrl = baseUrl + "/g/" + previewToken;

        TextView previewView = view.findViewById(R.id.guestLinkPreview);
        previewView.setText(fullGuestUrl);

        ToggleRowView uploadOnlyToggle = view.findViewById(R.id.guestUploadOnlyToggle);
        if (share.kind == ShareKind.FOLDER) {
            uploadOnlyToggle.setVisibility(View.VISIBLE);
            uploadOnlyToggle.bind("Upload-only", "Guests can add files but not see any.", false);
        } else {
            uploadOnlyToggle.setVisibility(View.GONE);
        }

        view.findViewById(R.id.tilePassImage).setOnClickListener(v -> {
            try {
                Bitmap bmp = PassRenderer.renderBitmap(requireContext(), share.name, share.passSummary(),
                        bestAddr, password, share.passwordOn, share.paused,
                        share.isQuickTunnel() ? "Temporary address" : "Address");
                PassRenderer.sharePng(requireContext(), share.id, share.name, bmp);
                dismiss();
            } catch (Exception e) {
                Toast.makeText(requireContext(), "Could not export pass image.", Toast.LENGTH_SHORT).show();
            }
        });

        view.findViewById(R.id.tileCopyAddress).setOnClickListener(v -> {
            ClipboardManager cm = requireContext().getSystemService(ClipboardManager.class);
            if (cm != null) {
                cm.setPrimaryClip(ClipData.newPlainText("Address", bestAddr));
                Toast.makeText(requireContext(), R.string.address_copied, Toast.LENGTH_SHORT).show();
            }
            dismiss();
        });

        view.findViewById(R.id.tilePrintPass).setOnClickListener(v -> {
            Bitmap bmp = PassRenderer.renderBitmap(requireContext(), share.name, share.passSummary(),
                    bestAddr, password, share.passwordOn, share.paused,
                    share.isQuickTunnel() ? "Temporary address" : "Address");
            PassRenderer.printPass(requireContext(), share.name + " pass", bmp);
            dismiss();
        });

        ChipGroup chips = view.findViewById(R.id.guestExpiryChips);
        view.findViewById(R.id.createGuestLinkBtn).setOnClickListener(v -> {
            long now = System.currentTimeMillis();
            Long expiresAt = null;
            Integer maxDownloads = null;
            int checked = chips.getCheckedChipId();
            if (checked == R.id.chip1Hour) {
                expiresAt = now + 60L * 60 * 1000;
            } else if (checked == R.id.chip7Days) {
                expiresAt = now + 7L * 24 * 60 * 60 * 1000;
            } else if (checked == R.id.chip10Downloads) {
                maxDownloads = 10;
            } else {
                expiresAt = now + 24L * 60 * 60 * 1000;
            }

            boolean uploadOnly = share.kind == ShareKind.FOLDER && uploadOnlyToggle.isChecked();
            String tokenHash = PasswordHasher.sha256Base64Url(previewToken);
            GuestLink link = new GuestLink(
                    ShareRepository.newGuestLinkId(),
                    tokenHash,
                    "",
                    expiresAt,
                    maxDownloads,
                    0,
                    uploadOnly,
                    false,
                    now
            );

            ShareConfig current = repo.find(share.id);
            if (current != null) {
                List<GuestLink> updated = new ArrayList<>(current.guestLinks);
                updated.add(link);
                ShareConfig.Builder b = current.toBuilder();
                b.guestLinks = updated;
                repo.saveShare(b.build());
                ServerService.sync(requireContext());
            }

            ClipboardManager cm = requireContext().getSystemService(ClipboardManager.class);
            if (cm != null) {
                cm.setPrimaryClip(ClipData.newPlainText("Guest link", fullGuestUrl));
                Toast.makeText(requireContext(), R.string.guest_link_copied, Toast.LENGTH_SHORT).show();
            }
            dismiss();
        });
    }
}
