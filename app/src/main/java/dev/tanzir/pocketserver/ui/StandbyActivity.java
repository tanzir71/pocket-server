package dev.tanzir.pocketserver.ui;

import android.content.Intent;
import android.content.IntentFilter;
import android.os.BatteryManager;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.provider.Settings;
import android.view.View;
import android.view.WindowManager;
import android.widget.TextView;

import androidx.appcompat.app.AppCompatActivity;
import androidx.core.view.WindowCompat;
import androidx.core.view.WindowInsetsCompat;
import androidx.core.view.WindowInsetsControllerCompat;

import dev.tanzir.pocketserver.R;
import dev.tanzir.pocketserver.app.ServerState;
import dev.tanzir.pocketserver.data.ShareConfig;
import dev.tanzir.pocketserver.data.ShareRepository;
import dev.tanzir.pocketserver.http.ActivityLog;
import dev.tanzir.pocketserver.ui.widget.StatusLedView;

import java.io.File;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.List;
import java.util.Locale;
import java.util.Random;

/**
 * True-black, dim (5% brightness), burn-in-safe standby status screen for a shelved server phone.
 */
public final class StandbyActivity extends AppCompatActivity {
    private static final long TICK_MS = 60_000L;
    private static final long HINT_HIDE_MS = 10_000L;

    private final Handler handler = new Handler(Looper.getMainLooper());
    private final Random random = new Random();

    private View contentBlock;
    private TextView clockView;
    private StatusLedView ledView;
    private TextView headlineView;
    private TextView newsView;
    private TextView footerStatsView;
    private TextView hintView;

    private final Runnable minuteTick = new Runnable() {
        @Override
        public void run() {
            updateContent();
            driftContent();
            handler.postDelayed(this, TICK_MS);
        }
    };

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        WindowManager.LayoutParams lp = getWindow().getAttributes();
        lp.screenBrightness = 0.05f;
        getWindow().setAttributes(lp);

        setContentView(R.layout.activity_standby);
        hideSystemBars();

        contentBlock = findViewById(R.id.standbyContent);
        clockView = findViewById(R.id.standbyClock);
        ledView = findViewById(R.id.standbyLed);
        headlineView = findViewById(R.id.standbyHeadline);
        newsView = findViewById(R.id.standbyNews);
        footerStatsView = findViewById(R.id.standbyFooterStats);
        hintView = findViewById(R.id.standbyHint);

        findViewById(R.id.standbyRoot).setOnClickListener(v -> finish());

        updateContent();
        handler.postDelayed(() -> {
            if (hintView != null) hintView.setVisibility(View.GONE);
        }, HINT_HIDE_MS);
    }

    @Override
    protected void onResume() {
        super.onResume();
        hideSystemBars();
        handler.removeCallbacks(minuteTick);
        handler.postDelayed(minuteTick, TICK_MS);
    }

    @Override
    protected void onPause() {
        handler.removeCallbacks(minuteTick);
        super.onPause();
    }

    private void hideSystemBars() {
        WindowCompat.setDecorFitsSystemWindows(getWindow(), false);
        WindowInsetsControllerCompat controller =
                WindowCompat.getInsetsController(getWindow(), getWindow().getDecorView());
        controller.setSystemBarsBehavior(WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE);
        controller.hide(WindowInsetsCompat.Type.systemBars());
    }

    private void updateContent() {
        clockView.setText(new SimpleDateFormat("HH:mm", Locale.US).format(new Date()));

        ServerState.Snapshot snap = ServerState.get().snapshot();
        int live = snap.liveCount();
        int errs = snap.errorCount();
        if (errs > 0) {
            ledView.setState(StatusLedView.State.WARN);
            headlineView.setText(errs == 1 ? "1 share needs attention" : errs + " shares need attention");
        } else if (live > 0) {
            ledView.setState(StatusLedView.State.LIVE);
            headlineView.setText(live == 1 ? "1 share live" : live + " shares live");
        } else {
            ledView.setState(StatusLedView.State.IDLE);
            headlineView.setText("Stopped");
        }

        // Per-job news lines
        File activityDir = new File(getFilesDir(), "activity");
        List<ShareConfig> shares = new ShareRepository(this).listShares();
        StringBuilder news = new StringBuilder();
        for (ShareConfig s : shares) {
            ActivityLog log = new ActivityLog(activityDir, s.id);
            int uploads = log.countToday(ActivityLog.EventType.UPLOAD);
            int downloads = log.countToday(ActivityLog.EventType.DOWNLOAD);
            int forms = log.countToday(ActivityLog.EventType.FORM);
            if (uploads > 0 || forms > 0) {
                if (news.length() > 0) news.append('\n');
                if (uploads > 0) {
                    news.append(uploads).append(uploads == 1 ? " new file in " : " new files in ").append(s.name);
                    if (forms > 0) news.append(", ").append(forms).append(forms == 1 ? " form message" : " form messages");
                } else {
                    news.append(forms).append(forms == 1 ? " form message on " : " form messages on ").append(s.name);
                }
            } else if (downloads > 0) {
                if (news.length() > 0) news.append('\n');
                news.append(downloads).append(downloads == 1 ? " download from " : " downloads from ").append(s.name);
            }
        }
        newsView.setText(news.toString());
        newsView.setVisibility(news.length() > 0 ? View.VISIBLE : View.GONE);

        // Footer stats: Up N days. 80%, 31 °C
        int pct = snap.batteryLevel();
        float tempC = snap.batteryTempC();
        if (pct < 0) {
            Intent bat = registerReceiver(null, new IntentFilter(Intent.ACTION_BATTERY_CHANGED));
            if (bat != null) {
                int l = bat.getIntExtra(BatteryManager.EXTRA_LEVEL, -1);
                int sc = bat.getIntExtra(BatteryManager.EXTRA_SCALE, 100);
                if (l >= 0 && sc > 0) pct = Math.round(l * 100f / sc);
                tempC = bat.getIntExtra(BatteryManager.EXTRA_TEMPERATURE, 0) / 10f;
            }
        }
        StringBuilder stats = new StringBuilder();
        if (snap.running() && snap.startedAtMs() > 0) {
            long days = (System.currentTimeMillis() - snap.startedAtMs()) / (24L * 60L * 60L * 1000L);
            stats.append(days > 0 ? ("Up " + days + (days == 1 ? " day. " : " days. ")) : "Running. ");
        }
        if (pct >= 0) {
            stats.append(pct).append("%, ").append(String.format(Locale.US, "%.0f °C", tempC));
        }
        footerStatsView.setText(stats.toString().trim());
    }

    private void driftContent() {
        float boxPx = 48f * getResources().getDisplayMetrics().density;
        float dx = (random.nextFloat() - 0.5f) * boxPx;
        float dy = (random.nextFloat() - 0.5f) * boxPx;

        float animScale = 1f;
        try {
            animScale = Settings.Global.getFloat(getContentResolver(), Settings.Global.ANIMATOR_DURATION_SCALE, 1f);
        } catch (Exception ignored) {
        }

        if (animScale == 0f) {
            contentBlock.setTranslationX(dx);
            contentBlock.setTranslationY(dy);
        } else {
            contentBlock.animate().alpha(0f).setDuration(500).withEndAction(() -> {
                contentBlock.setTranslationX(dx);
                contentBlock.setTranslationY(dy);
                contentBlock.animate().alpha(1f).setDuration(500).start();
            }).start();
        }
    }
}
