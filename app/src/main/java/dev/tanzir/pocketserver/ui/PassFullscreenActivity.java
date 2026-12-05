package dev.tanzir.pocketserver.ui;

import android.os.Bundle;
import android.view.WindowManager;

import androidx.appcompat.app.AppCompatActivity;

import dev.tanzir.pocketserver.R;
import dev.tanzir.pocketserver.app.ServerState;
import dev.tanzir.pocketserver.data.SecretStore;
import dev.tanzir.pocketserver.data.ShareConfig;
import dev.tanzir.pocketserver.data.ShareRepository;
import dev.tanzir.pocketserver.ui.widget.PassView;

public final class PassFullscreenActivity extends AppCompatActivity {
    public static final String EXTRA_SHARE_ID = "share_id";

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        WindowManager.LayoutParams lp = getWindow().getAttributes();
        lp.screenBrightness = 1.0f;
        getWindow().setAttributes(lp);

        setContentView(R.layout.activity_pass_fullscreen);
        findViewById(R.id.fullscreenCloseBtn).setOnClickListener(v -> finish());

        String id = getIntent().getStringExtra(EXTRA_SHARE_ID);
        ShareConfig share = new ShareRepository(this).find(id);
        if (share == null) {
            finish();
            return;
        }
        ServerState.Snapshot snap = ServerState.get().snapshot();
        String addr = ShareDetailActivity.bestAddressFor(share, snap, snap.shares().get(share.id));
        String pw = share.passwordOn ? SecretStore.get(this, share.passwordSecretRef) : "";
        PassView passView = findViewById(R.id.fullscreenPassView);
        passView.bind(share.name, share.passSummary(), addr, pw, share.passwordOn, share.paused,
                share.isQuickTunnel() ? "Temporary address" : "Address");
    }
}
