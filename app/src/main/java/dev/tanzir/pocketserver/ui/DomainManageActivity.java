package dev.tanzir.pocketserver.ui;

import android.os.Bundle;
import android.view.View;
import android.view.ViewGroup;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;

import androidx.appcompat.app.AlertDialog;
import androidx.appcompat.app.AppCompatActivity;
import androidx.core.content.ContextCompat;

import com.google.android.material.appbar.MaterialToolbar;

import dev.tanzir.pocketserver.R;
import dev.tanzir.pocketserver.ServerService;
import dev.tanzir.pocketserver.cloudflare.CloudflareApi;
import dev.tanzir.pocketserver.cloudflare.DomainProvisioner;
import dev.tanzir.pocketserver.cloudflare.DomainStore;
import dev.tanzir.pocketserver.data.SecretStore;
import dev.tanzir.pocketserver.data.ShareConfig;
import dev.tanzir.pocketserver.data.ShareRepository;

import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

public final class DomainManageActivity extends AppCompatActivity {
    private final ExecutorService io = Executors.newSingleThreadExecutor();

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_domain_manage);

        MaterialToolbar toolbar = findViewById(R.id.domainManageToolbar);
        toolbar.setNavigationOnClickListener(v -> finish());

        DomainStore.DomainState ds = new DomainStore(this).load(this);
        if (!ds.connected()) {
            finish();
            return;
        }

        ((TextView) findViewById(R.id.manageZoneName)).setText(ds.zoneName());
        ((TextView) findViewById(R.id.manageTunnelName)).setText(ds.tunnelName());

        LinearLayout listCard = findViewById(R.id.manageHostnamesCard);
        List<ShareConfig> shares = new ShareRepository(this).listShares();
        int pad = Math.round(16f * getResources().getDisplayMetrics().density);
        int count = 0;
        for (ShareConfig s : shares) {
            if (!s.isPublicDomain()) continue;
            if (count > 0) {
                View div = new View(this);
                div.setLayoutParams(new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 1));
                div.setBackgroundColor(ContextCompat.getColor(this, R.color.ps_line));
                listCard.addView(div);
            }
            LinearLayout row = new LinearLayout(this);
            row.setOrientation(LinearLayout.VERTICAL);
            row.setPadding(pad, pad * 3 / 4, pad, pad * 3 / 4);
            TextView h = new TextView(this);
            h.setTextAppearance(R.style.TextAppearance_PS_CodeAddress);
            h.setText(s.hostname);
            TextView n = new TextView(this);
            n.setTextAppearance(R.style.TextAppearance_PS_Caption);
            n.setText(s.name + (s.paused ? " (Paused)" : ""));
            row.addView(h);
            row.addView(n);
            listCard.addView(row);
            count++;
        }
        if (count == 0) {
            TextView empty = new TextView(this);
            empty.setText("No shares use this domain yet.");
            empty.setTextAppearance(R.style.TextAppearance_PS_BodyS);
            empty.setPadding(pad, pad, pad, pad);
            listCard.addView(empty);
        }

        // Check DNS record count for the 150-record warning (free zones cap at 200)
        TextView dnsWarn = findViewById(R.id.dnsLimitWarning);
        io.execute(() -> {
            try {
                String token = SecretStore.get(this, SecretStore.CF_API_TOKEN);
                if (!token.isBlank() && !ds.zoneId().isEmpty()) {
                    int total = new CloudflareApi(token).countDnsRecords(ds.zoneId());
                    if (total >= 150) {
                        runOnUiThread(() -> {
                            dnsWarn.setText("This Cloudflare zone has " + total
                                    + " DNS records. Free zones created after Sep 2024 allow up to 200.");
                            dnsWarn.setVisibility(View.VISIBLE);
                        });
                    }
                }
            } catch (Exception ignored) {
            }
        });

        findViewById(R.id.disconnectDomainBtn).setOnClickListener(v -> confirmDisconnect(ds.zoneName()));
    }

    private void confirmDisconnect(String zoneName) {
        new AlertDialog.Builder(this)
                .setTitle("Disconnect " + zoneName + "?")
                .setMessage("Pocket Server will remove the DNS records it created and delete its tunnel. Other DNS records stay untouched.")
                .setNegativeButton("Cancel", null)
                .setPositiveButton("Disconnect", (d, w) -> {
                    io.execute(() -> {
                        try {
                            DomainProvisioner.disconnectDomain(this);
                            runOnUiThread(() -> {
                                ServerService.sync(this);
                                Toast.makeText(this, zoneName + " disconnected", Toast.LENGTH_SHORT).show();
                                finish();
                            });
                        } catch (Exception e) {
                            runOnUiThread(() -> Toast.makeText(this,
                                    e.getMessage() != null ? e.getMessage() : "Could not disconnect domain.",
                                    Toast.LENGTH_LONG).show());
                        }
                    });
                })
                .show();
    }

    @Override
    protected void onDestroy() {
        io.shutdownNow();
        super.onDestroy();
    }
}
