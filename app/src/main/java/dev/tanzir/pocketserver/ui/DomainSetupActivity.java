package dev.tanzir.pocketserver.ui;

import android.content.Intent;
import android.net.Uri;
import android.os.Bundle;
import android.text.Editable;
import android.text.TextWatcher;
import android.view.View;
import android.widget.EditText;
import android.widget.RadioButton;
import android.widget.RadioGroup;
import android.widget.TextView;
import android.widget.Toast;

import androidx.appcompat.app.AppCompatActivity;
import androidx.core.content.ContextCompat;

import com.google.android.material.appbar.MaterialToolbar;
import com.google.android.material.button.MaterialButton;

import dev.tanzir.pocketserver.R;
import dev.tanzir.pocketserver.ServerService;
import dev.tanzir.pocketserver.cloudflare.CloudflareApi;
import dev.tanzir.pocketserver.cloudflare.DomainProvisioner;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

public final class DomainSetupActivity extends AppCompatActivity {
    private final ExecutorService io = Executors.newSingleThreadExecutor();
    private MaterialButton openCloudflareBtn;
    private EditText tokenInput;
    private TextView tokenStatusText;
    private View stepPickDomainGroup;
    private TextView domainsCountText;
    private RadioGroup zonesRadioGroup;
    private MaterialButton connectBtn;

    private List<CloudflareApi.ZoneInfo> editableZones = new ArrayList<>();
    private CloudflareApi.ZoneInfo selectedZone;
    private String verifiedToken = "";

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_domain_setup);

        MaterialToolbar toolbar = findViewById(R.id.domainSetupToolbar);
        toolbar.setNavigationOnClickListener(v -> finish());

        openCloudflareBtn = findViewById(R.id.openCloudflareBtn);
        tokenInput = findViewById(R.id.tokenInput);
        tokenStatusText = findViewById(R.id.tokenStatusText);
        stepPickDomainGroup = findViewById(R.id.stepPickDomainGroup);
        domainsCountText = findViewById(R.id.domainsCountText);
        zonesRadioGroup = findViewById(R.id.zonesRadioGroup);
        connectBtn = findViewById(R.id.connectDomainBtn);

        openCloudflareBtn.setOnClickListener(v -> {
            openCloudflareBtn.setText("Open Cloudflare again");
            startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse(CloudflareApi.TOKEN_TEMPLATE_URL)));
        });

        findViewById(R.id.checkTokenBtn).setOnClickListener(v -> verifyToken());
        tokenInput.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int start, int count, int after) {}
            @Override public void onTextChanged(CharSequence s, int start, int before, int count) {}
            @Override public void afterTextChanged(Editable s) {
                if (s != null && s.length() >= 30 && !s.toString().trim().equals(verifiedToken)) {
                    verifyToken();
                }
            }
        });

        connectBtn.setOnClickListener(v -> connectSelectedZone());
    }

    private void verifyToken() {
        String token = tokenInput.getText().toString().trim();
        if (token.isEmpty()) return;
        tokenStatusText.setTextColor(ContextCompat.getColor(this, R.color.ps_ink_muted));
        tokenStatusText.setText("Checking token…");
        connectBtn.setEnabled(false);

        io.execute(() -> {
            CloudflareApi api = new CloudflareApi(token);
            try {
                if (!api.verifyToken()) {
                    showTokenError("That token isn't valid. Copy it again from Cloudflare.");
                    return;
                }
                List<CloudflareApi.ZoneInfo> allZones = api.listActiveZones();
                if (allZones.isEmpty()) {
                    showTokenError("No domains found. Add a domain to Cloudflare first.");
                    return;
                }
                List<CloudflareApi.ZoneInfo> editable = new ArrayList<>();
                for (CloudflareApi.ZoneInfo z : allZones) {
                    if (api.canEditDns(z.id())) editable.add(z);
                }
                if (editable.isEmpty()) {
                    showTokenError("This token can't edit DNS. Create it again with the template.");
                    return;
                }
                runOnUiThread(() -> showZones(token, editable));
            } catch (Exception e) {
                showTokenError("That token isn't valid. Copy it again from Cloudflare.");
            }
        });
    }

    private void showTokenError(String msg) {
        runOnUiThread(() -> {
            verifiedToken = "";
            editableZones.clear();
            selectedZone = null;
            stepPickDomainGroup.setVisibility(View.GONE);
            connectBtn.setEnabled(false);
            tokenStatusText.setTextColor(ContextCompat.getColor(this, R.color.ps_brick));
            tokenStatusText.setText(msg);
        });
    }

    private void showZones(String token, List<CloudflareApi.ZoneInfo> zones) {
        verifiedToken = token;
        editableZones = zones;
        tokenStatusText.setTextColor(ContextCompat.getColor(this, R.color.ps_primary));
        tokenStatusText.setText("Checked. Stored encrypted on this phone only.");

        stepPickDomainGroup.setVisibility(View.VISIBLE);
        int n = zones.size();
        domainsCountText.setText("This token can edit " + n + (n == 1 ? " domain." : " domains."));
        zonesRadioGroup.removeAllViews();

        for (int i = 0; i < zones.size(); i++) {
            CloudflareApi.ZoneInfo z = zones.get(i);
            RadioButton rb = new RadioButton(this);
            rb.setId(View.generateViewId());
            rb.setText(z.name());
            rb.setTextAppearance(R.style.TextAppearance_PS_CodeAddress);
            rb.setMinHeight(Math.round(48f * getResources().getDisplayMetrics().density));
            final CloudflareApi.ZoneInfo target = z;
            rb.setOnCheckedChangeListener((buttonView, isChecked) -> {
                if (isChecked) {
                    selectedZone = target;
                    connectBtn.setEnabled(true);
                    connectBtn.setText("Connect " + target.name());
                }
            });
            zonesRadioGroup.addView(rb);
            if (i == 0) rb.setChecked(true);
        }
    }

    private void connectSelectedZone() {
        if (selectedZone == null || verifiedToken.isEmpty()) return;
        connectBtn.setEnabled(false);
        connectBtn.setText("Connecting…");
        final CloudflareApi.ZoneInfo zone = selectedZone;
        final String token = verifiedToken;

        io.execute(() -> {
            try {
                DomainProvisioner.connectDomain(this, token, zone);
                runOnUiThread(() -> {
                    ServerService.sync(this);
                    Toast.makeText(this, zone.name() + " connected", Toast.LENGTH_SHORT).show();
                    finish();
                });
            } catch (Exception e) {
                runOnUiThread(() -> {
                    connectBtn.setEnabled(true);
                    connectBtn.setText("Connect " + zone.name());
                    Toast.makeText(this, e.getMessage() != null ? e.getMessage() : "Could not connect domain.", Toast.LENGTH_LONG).show();
                });
            }
        });
    }

    @Override
    protected void onDestroy() {
        io.shutdownNow();
        super.onDestroy();
    }
}
