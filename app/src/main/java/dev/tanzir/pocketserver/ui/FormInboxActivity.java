package dev.tanzir.pocketserver.ui;

import android.content.Intent;
import android.net.Uri;
import android.os.Bundle;
import android.text.format.DateUtils;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;

import androidx.appcompat.app.AlertDialog;
import androidx.appcompat.app.AppCompatActivity;
import androidx.core.content.ContextCompat;
import androidx.core.content.FileProvider;

import com.google.android.material.appbar.MaterialToolbar;

import dev.tanzir.pocketserver.R;
import dev.tanzir.pocketserver.data.ShareConfig;
import dev.tanzir.pocketserver.data.ShareRepository;
import dev.tanzir.pocketserver.website.AndroidFormStore;
import dev.tanzir.pocketserver.website.FormStore;

import java.io.File;
import java.io.FileOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;

/**
 * Screen 10: Form messages inbox (newest first, unread dots, tap to read, delete, Export as CSV).
 */
public final class FormInboxActivity extends AppCompatActivity {
    public static final String EXTRA_SHARE_ID = "share_id";

    private String shareId;
    private AndroidFormStore formStore;
    private LinearLayout inboxListCard;
    private TextView inboxEmptyText;
    private View exportCsvBtn;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_form_inbox);
        shareId = getIntent().getStringExtra(EXTRA_SHARE_ID);
        formStore = new AndroidFormStore(this);

        MaterialToolbar toolbar = findViewById(R.id.inboxToolbar);
        ShareConfig share = new ShareRepository(this).find(shareId);
        if (share != null) toolbar.setTitle(share.name + " messages");
        toolbar.setNavigationOnClickListener(v -> finish());

        inboxListCard = findViewById(R.id.inboxListCard);
        inboxEmptyText = findViewById(R.id.inboxEmptyText);
        exportCsvBtn = findViewById(R.id.exportCsvBtn);

        exportCsvBtn.setOnClickListener(v -> exportCsv());
        renderList();
    }

    @Override
    protected void onDestroy() {
        if (formStore != null) formStore.close();
        super.onDestroy();
    }

    private void renderList() {
        inboxListCard.removeAllViews();
        List<FormStore.Submission> list = formStore.list(shareId, 500);
        if (list.isEmpty()) {
            inboxListCard.setVisibility(View.GONE);
            inboxEmptyText.setVisibility(View.VISIBLE);
            exportCsvBtn.setEnabled(false);
            return;
        }
        inboxListCard.setVisibility(View.VISIBLE);
        inboxEmptyText.setVisibility(View.GONE);
        exportCsvBtn.setEnabled(true);

        int padH = dp(16);
        int padV = dp(14);
        for (int i = 0; i < list.size(); i++) {
            FormStore.Submission s = list.get(i);
            LinearLayout row = new LinearLayout(this);
            row.setOrientation(LinearLayout.HORIZONTAL);
            row.setGravity(Gravity.CENTER_VERTICAL);
            row.setPadding(padH, padV, padH, padV);

            // Unread dot
            View dot = new View(this);
            LinearLayout.LayoutParams dotLp = new LinearLayout.LayoutParams(dp(8), dp(8));
            dotLp.setMarginEnd(dp(12));
            dot.setLayoutParams(dotLp);
            dot.setBackgroundResource(R.drawable.bg_surface_card);
            dot.setBackgroundColor(ContextCompat.getColor(this, s.read() ? android.R.color.transparent : R.color.ps_primary));
            row.addView(dot);

            LinearLayout col = new LinearLayout(this);
            col.setOrientation(LinearLayout.VERTICAL);
            col.setLayoutParams(new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

            TextView title = new TextView(this);
            title.setText(s.senderDisplay() + " (" + s.form() + ")");
            title.setTextAppearance(R.style.TextAppearance_PS_Body);
            col.addView(title);

            CharSequence ago = DateUtils.getRelativeTimeSpanString(
                    s.created(), System.currentTimeMillis(), DateUtils.MINUTE_IN_MILLIS);
            String preview = s.fields().getOrDefault("message", "");
            if (preview.isEmpty() && !s.fields().isEmpty()) {
                preview = s.fields().values().iterator().next();
            }
            TextView sub = new TextView(this);
            sub.setText((preview.isEmpty() ? "Form submission" : preview) + " (" + ago + ")");
            sub.setMaxLines(2);
            sub.setTextAppearance(R.style.TextAppearance_PS_Caption);
            col.addView(sub);
            row.addView(col);

            row.setOnClickListener(v -> showSubmissionDialog(s));
            inboxListCard.addView(row);

            if (i < list.size() - 1) {
                View d = new View(this);
                d.setLayoutParams(new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 1));
                d.setBackgroundColor(ContextCompat.getColor(this, R.color.ps_line));
                inboxListCard.addView(d);
            }
        }
    }

    private void showSubmissionDialog(FormStore.Submission s) {
        if (!s.read()) {
            formStore.markRead(s.id());
            renderList();
        }
        StringBuilder sb = new StringBuilder();
        sb.append("Form: ").append(s.form()).append('\n');
        sb.append("From network: ").append(s.client()).append("\n\n");
        for (Map.Entry<String, String> e : s.fields().entrySet()) {
            sb.append(e.getKey()).append(": ").append(e.getValue()).append('\n');
        }
        new AlertDialog.Builder(this)
                .setTitle(s.senderDisplay())
                .setMessage(sb.toString().trim())
                .setPositiveButton("Close", null)
                .setNeutralButton("Delete", (d, w) -> {
                    formStore.delete(s.id());
                    renderList();
                })
                .show();
    }

    private void exportCsv() {
        List<FormStore.Submission> all = formStore.list(shareId, FormStore.MAX_SUBMISSIONS_PER_SHARE);
        if (all.isEmpty()) return;
        try {
            String csv = FormStore.toCsv(all);
            File exportDir = new File(getCacheDir(), "exports");
            if (!exportDir.exists()) exportDir.mkdirs();
            File csvFile = new File(exportDir, "form-messages-" + shareId + ".csv");
            try (FileOutputStream fos = new FileOutputStream(csvFile)) {
                fos.write(csv.getBytes(StandardCharsets.UTF_8));
            }
            Uri uri = FileProvider.getUriForFile(this, getPackageName() + ".fileprovider", csvFile);
            Intent shareIntent = new Intent(Intent.ACTION_SEND);
            shareIntent.setType("text/csv");
            shareIntent.putExtra(Intent.EXTRA_STREAM, uri);
            shareIntent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
            startActivity(Intent.createChooser(shareIntent, "Export form messages"));
        } catch (Exception e) {
            Toast.makeText(this, "Could not export CSV.", Toast.LENGTH_SHORT).show();
        }
    }

    private int dp(int v) {
        return Math.round(v * getResources().getDisplayMetrics().density);
    }
}
