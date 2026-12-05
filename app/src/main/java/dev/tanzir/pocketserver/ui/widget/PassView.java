package dev.tanzir.pocketserver.ui.widget;

import android.content.Context;
import android.graphics.Bitmap;
import android.util.AttributeSet;
import android.view.LayoutInflater;
import android.view.View;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.TextView;

import androidx.annotation.Nullable;

import dev.tanzir.pocketserver.R;
import dev.tanzir.pocketserver.pass.QrBitmap;

/**
 * The signature Pocket Server pass card (Figma component Pass 6:129).
 * Radius 22 dp, pass background (#1E5A48 in both themes), white QR tile, mono address & password.
 */
public final class PassView extends FrameLayout {
    private TextView nameView;
    private TextView summaryView;
    private StatusLedView ledView;
    private TextView stateView;
    private ImageView qrImage;
    private TextView addressCaption;
    private TextView addressView;
    private View passwordBlock;
    private TextView passwordView;
    private TextView noPasswordNote;

    public PassView(Context context) {
        super(context);
        init(context);
    }

    public PassView(Context context, @Nullable AttributeSet attrs) {
        super(context, attrs);
        init(context);
    }

    public PassView(Context context, @Nullable AttributeSet attrs, int defStyleAttr) {
        super(context, attrs, defStyleAttr);
        init(context);
    }

    private void init(Context context) {
        LayoutInflater.from(context).inflate(R.layout.view_pass, this, true);
        nameView = findViewById(R.id.passName);
        summaryView = findViewById(R.id.passSummary);
        ledView = findViewById(R.id.passLed);
        stateView = findViewById(R.id.passStateText);
        qrImage = findViewById(R.id.passQrImage);
        addressCaption = findViewById(R.id.passAddressCaption);
        addressView = findViewById(R.id.passAddress);
        passwordBlock = findViewById(R.id.passPasswordBlock);
        passwordView = findViewById(R.id.passPassword);
        noPasswordNote = findViewById(R.id.passNoPasswordNote);
    }

    public void bind(String name, String summary, String address, String password,
                     boolean hasPassword, boolean paused, @Nullable String addressLabel) {
        nameView.setText(name == null ? "" : name);
        summaryView.setText(summary == null ? "" : summary);
        ledView.setState(paused ? StatusLedView.State.IDLE : StatusLedView.State.LIVE);
        stateView.setText(paused ? "Paused" : "Live");
        addressCaption.setText(addressLabel != null && !addressLabel.isEmpty() ? addressLabel : "Address");
        String displayAddress = (address == null || address.isBlank()) ? "Starting…" : address;
        addressView.setText(displayAddress);

        if (address != null && !address.isBlank() && (address.startsWith("http://") || address.startsWith("https://"))) {
            Bitmap qr = QrBitmap.encode(address, 264);
            if (qr != null) qrImage.setImageBitmap(qr);
        } else {
            qrImage.setImageResource(R.drawable.ic_qr);
        }

        if (hasPassword) {
            passwordBlock.setVisibility(VISIBLE);
            noPasswordNote.setVisibility(GONE);
            passwordView.setText(formatGrouped(password));
        } else {
            passwordBlock.setVisibility(GONE);
            noPasswordNote.setVisibility(VISIBLE);
        }
    }

    public void setHideNoPasswordLine(boolean hide) {
        if (hide) {
            passwordBlock.setVisibility(GONE);
            noPasswordNote.setVisibility(GONE);
        }
    }

    public static String formatGrouped(String password) {
        if (password == null) return "";
        String trimmed = password.trim();
        if (trimmed.contains(" ")) return trimmed;
        if (trimmed.length() == 12) {
            return trimmed.substring(0, 4) + " " + trimmed.substring(4, 8) + " " + trimmed.substring(8);
        }
        return trimmed;
    }
}
