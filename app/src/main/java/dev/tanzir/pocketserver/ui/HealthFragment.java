package dev.tanzir.pocketserver.ui;

import android.content.ComponentName;
import android.content.Intent;
import android.content.IntentFilter;
import android.net.Uri;
import android.os.BatteryManager;
import android.os.Build;
import android.os.Bundle;
import android.os.PowerManager;
import android.provider.Settings;
import android.text.format.DateUtils;
import android.view.ContextThemeWrapper;
import android.view.Gravity;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;

import androidx.activity.result.ActivityResultLauncher;
import androidx.activity.result.contract.ActivityResultContracts;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.appcompat.app.AlertDialog;
import androidx.core.content.ContextCompat;
import androidx.fragment.app.Fragment;

import com.google.android.material.button.MaterialButton;

import dev.tanzir.pocketserver.R;
import dev.tanzir.pocketserver.ServerService;
import dev.tanzir.pocketserver.app.ServerState;
import dev.tanzir.pocketserver.data.AppSettings;
import dev.tanzir.pocketserver.service.HealthMonitor;
import dev.tanzir.pocketserver.service.RouteMonitor;
import dev.tanzir.pocketserver.service.UptimeLog;
import dev.tanzir.pocketserver.ui.widget.ToggleRowView;
import dev.tanzir.pocketserver.ui.widget.UptimeBarsView;

import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Locale;

public final class HealthFragment extends Fragment {
    private TextView healthSentence;
    private TextView statChargeValue;
    private TextView statChargeSub;
    private TextView statHeatValue;
    private TextView statHeatSub;
    private TextView statBatteryValue;
    private TextView statBatterySub;
    private TextView uptimePctText;
    private UptimeBarsView uptimeBars;
    private TextView uptimeCaption;
    private TextView checklistCountText;
    private LinearLayout checklistCard;
    private ToggleRowView slowHotToggle;

    private final ActivityResultLauncher<String> nearbyLauncher =
            registerForActivityResult(new ActivityResultContracts.RequestPermission(), g -> {
                if (isAdded()) render(ServerState.get().snapshot());
            });

    private final ServerState.Listener stateListener = snap -> {
        if (getActivity() != null) getActivity().runOnUiThread(() -> render(snap));
    };

    @Nullable
    @Override
    public View onCreateView(@NonNull LayoutInflater inflater, @Nullable ViewGroup container,
                             @Nullable Bundle savedInstanceState) {
        return inflater.inflate(R.layout.fragment_health, container, false);
    }

    @Override
    public void onViewCreated(@NonNull View view, @Nullable Bundle savedInstanceState) {
        healthSentence = view.findViewById(R.id.healthSentence);
        statChargeValue = view.findViewById(R.id.statChargeValue);
        statChargeSub = view.findViewById(R.id.statChargeSub);
        statHeatValue = view.findViewById(R.id.statHeatValue);
        statHeatSub = view.findViewById(R.id.statHeatSub);
        statBatteryValue = view.findViewById(R.id.statBatteryValue);
        statBatterySub = view.findViewById(R.id.statBatterySub);
        uptimePctText = view.findViewById(R.id.uptimePctText);
        uptimeBars = view.findViewById(R.id.uptimeBars);
        uptimeCaption = view.findViewById(R.id.uptimeCaption);
        checklistCountText = view.findViewById(R.id.checklistCountText);
        checklistCard = view.findViewById(R.id.checklistCard);
        slowHotToggle = view.findViewById(R.id.healthSlowHotToggle);

        AppSettings settings = new AppSettings(requireContext());
        slowHotToggle.bind("Slow down when hot",
                "Pauses uploads and zips above 42 °C until the phone cools.",
                settings.isSlowWhenHot());
        slowHotToggle.setOnCheckedChangeListener((b, c) -> settings.setSlowWhenHot(c));

        view.findViewById(R.id.startStandbyBtn).setOnClickListener(v ->
                startActivity(new Intent(requireContext(), StandbyActivity.class)));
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
        long now = System.currentTimeMillis();

        // Uptime summary
        UptimeLog.Summary summary = new UptimeLog(requireContext().getFilesDir()).computeLast30Days(now);
        StringBuilder sentence = new StringBuilder();
        if (snap.running() && snap.startedAtMs() > 0) {
            long totalMins = Math.max(0, (now - snap.startedAtMs()) / 60_000L);
            long days = totalMins / 1440;
            long hrs = (totalMins % 1440) / 60;
            long mins = totalMins % 60;
            if (days > 0) {
                sentence.append("Up ").append(days).append(days == 1 ? " day, " : " days, ")
                        .append(hrs).append(hrs == 1 ? " hour." : " hours.");
            } else if (hrs > 0) {
                sentence.append("Up ").append(hrs).append(hrs == 1 ? " hour, " : " hours, ")
                        .append(mins).append(mins == 1 ? " minute." : " minutes.");
            } else {
                sentence.append("Up ").append(mins).append(mins == 1 ? " minute." : " minutes.");
            }
        } else {
            sentence.append("Server is stopped.");
        }
        if (summary.latestRecovery() != null) {
            CharSequence ago = DateUtils.getRelativeTimeSpanString(
                    summary.latestRecovery().ts(), now, DateUtils.MINUTE_IN_MILLIS);
            sentence.append(" Came back by itself after ")
                    .append(summary.latestRecovery().cause()).append(" ").append(ago).append(".");
        }
        healthSentence.setText(sentence.toString());

        // Battery stats
        HealthMonitor.HealthSnapshot hs = readLiveBattery(snap);
        statChargeValue.setText(hs.levelPct() >= 0 ? hs.levelPct() + "%" : "—");
        statChargeSub.setText(hs.chargeSubLabel());
        statHeatValue.setText(String.format(Locale.US, "%.0f °C", hs.tempC()));
        statHeatSub.setText(hs.heatLabel());
        statHeatSub.setTextColor(ContextCompat.getColor(requireContext(),
                hs.tempC() >= 38f ? R.color.ps_amber : R.color.ps_ink_muted));
        statBatteryValue.setText(hs.batteryHealthLabel());
        statBatterySub.setText(hs.cycleCount() > 0 ? hs.cycleCount() + " cycles" : "");

        // 30-day uptime bars
        uptimePctText.setText(String.format(Locale.US, "%.1f%% up", summary.overallPercent()));
        uptimeBars.setBars(summary.bars());
        if (summary.largestGap() != null) {
            UptimeLog.Event gap = summary.largestGap();
            String date = new SimpleDateFormat("d MMM", Locale.US).format(new Date(gap.ts()));
            uptimeCaption.setText("One " + formatGapDuration(gap.durationMs())
                    + " gap on " + date + ": " + gap.cause().replaceFirst("^a ", "") + ".");
        } else {
            uptimeCaption.setText("No unplanned gaps recorded in the last 30 days.");
        }

        // Keep running checklist
        renderChecklist(hs);
    }

    private HealthMonitor.HealthSnapshot readLiveBattery(ServerState.Snapshot snap) {
        Intent bat = requireContext().registerReceiver(null, new IntentFilter(Intent.ACTION_BATTERY_CHANGED));
        int level = -1;
        boolean plugged = false;
        int status = BatteryManager.BATTERY_STATUS_UNKNOWN;
        int health = BatteryManager.BATTERY_HEALTH_GOOD;
        float tempC = snap.batteryTempC();
        int cycles = -1;
        if (bat != null) {
            int l = bat.getIntExtra(BatteryManager.EXTRA_LEVEL, -1);
            int s = bat.getIntExtra(BatteryManager.EXTRA_SCALE, 100);
            if (l >= 0 && s > 0) level = Math.round(l * 100f / s);
            plugged = bat.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0) != 0;
            status = bat.getIntExtra(BatteryManager.EXTRA_STATUS, BatteryManager.BATTERY_STATUS_UNKNOWN);
            health = bat.getIntExtra(BatteryManager.EXTRA_HEALTH, BatteryManager.BATTERY_HEALTH_GOOD);
            tempC = bat.getIntExtra(BatteryManager.EXTRA_TEMPERATURE, 0) / 10f;
            if (Build.VERSION.SDK_INT >= 34) {
                cycles = bat.getIntExtra("android.os.extra.CYCLE_COUNT", -1);
            }
        }
        return new HealthMonitor.HealthSnapshot(level, plugged, status, health, tempC, cycles, 0,
                snap.chargeLimitActive(), snap.isHot());
    }

    private record CheckItem(String label, boolean done, Runnable onFix) {}

    private void renderChecklist(HealthMonitor.HealthSnapshot hs) {
        AppSettings settings = new AppSettings(requireContext());
        PowerManager pm = requireContext().getSystemService(PowerManager.class);
        boolean batteryUnrestricted = pm != null && pm.isIgnoringBatteryOptimizations(requireContext().getPackageName());
        boolean restartOn = settings.isStartAfterRestart();
        long lastLimit = settings.getLastChargeLimitObservedMs();
        boolean chargeLimitOk = hs.chargeLimitActive()
                || (lastLimit > 0 && (System.currentTimeMillis() - lastLimit) < UptimeLog.DAY_MS);
        boolean nearbyOk = !RouteMonitor.isLocalNetworkPermissionDenied(requireContext());

        List<CheckItem> items = new ArrayList<>();
        items.add(new CheckItem("Battery use set to Unrestricted", batteryUnrestricted, this::fixBatteryOptimization));
        items.add(new CheckItem("Starts again after a restart", restartOn, () -> {
            settings.setStartAfterRestart(true);
            render(ServerState.get().snapshot());
        }));
        items.add(new CheckItem("Charging stops at 80%", chargeLimitOk, this::fixChargeLimit));

        String oemCopy = oemSleepCopy();
        if (oemCopy != null) {
            String oemKey = Build.MANUFACTURER.toLowerCase(Locale.ROOT);
            boolean oemDone = settings.getOemChecks().contains(oemKey);
            items.add(new CheckItem(oemCopy, oemDone, () -> fixOemSleep(oemKey)));
        }
        items.add(new CheckItem("Nearby devices allowed for Wi-Fi visitors", nearbyOk, this::fixNearbyPermission));

        int doneCount = 0;
        for (CheckItem item : items) if (item.done()) doneCount++;
        checklistCountText.setText(doneCount + " of " + items.size() + " done");

        checklistCard.removeAllViews();
        int padH = Math.round(16f * getResources().getDisplayMetrics().density);
        int padV = Math.round(12f * getResources().getDisplayMetrics().density);
        int iconPx = Math.round(20f * getResources().getDisplayMetrics().density);

        for (int i = 0; i < items.size(); i++) {
            CheckItem item = items.get(i);
            LinearLayout row = new LinearLayout(requireContext());
            row.setOrientation(LinearLayout.HORIZONTAL);
            row.setGravity(Gravity.CENTER_VERTICAL);
            row.setPadding(padH, padV, padH / 2, padV);

            ImageView icon = new ImageView(requireContext());
            icon.setLayoutParams(new LinearLayout.LayoutParams(iconPx, iconPx));
            icon.setImageResource(item.done() ? R.drawable.ic_check : R.drawable.ic_clock);
            icon.setColorFilter(ContextCompat.getColor(requireContext(),
                    item.done() ? R.color.ps_primary : R.color.ps_amber));
            row.addView(icon);

            TextView label = new TextView(requireContext());
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
            lp.setMarginStart(Math.round(12f * getResources().getDisplayMetrics().density));
            label.setLayoutParams(lp);
            label.setText(item.label());
            label.setTextAppearance(R.style.TextAppearance_PS_BodyS);
            label.setTextColor(ContextCompat.getColor(requireContext(), R.color.ps_ink));
            row.addView(label);

            if (!item.done()) {
                MaterialButton fixBtn = new MaterialButton(
                        new ContextThemeWrapper(requireContext(), R.style.Widget_PS_Button_Quiet));
                fixBtn.setText("Fix");
                fixBtn.setOnClickListener(v -> item.onFix().run());
                row.addView(fixBtn);
            }

            checklistCard.addView(row);
            if (i < items.size() - 1) {
                View div = new View(requireContext());
                div.setLayoutParams(new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 1));
                div.setBackgroundColor(ContextCompat.getColor(requireContext(), R.color.ps_line));
                checklistCard.addView(div);
            }
        }
    }

    private void fixBatteryOptimization() {
        try {
            Intent i = new Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS,
                    Uri.parse("package:" + requireContext().getPackageName()));
            startActivity(i);
        } catch (Exception e) {
            try {
                startActivity(new Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS));
            } catch (Exception ignored) {
            }
        }
    }

    private void fixChargeLimit() {
        Intent[] candidates = new Intent[]{
                new Intent().setComponent(new ComponentName("com.android.settings",
                        "com.android.settings.fuelgauge.batteryusage.PowerUsageSummary")),
                new Intent().setComponent(new ComponentName("com.samsung.android.lool",
                        "com.samsung.android.sm.battery.ui.BatteryActivity")),
                new Intent(Intent.ACTION_POWER_USAGE_SUMMARY),
                new Intent(Settings.ACTION_SETTINGS)
        };
        for (Intent intent : candidates) {
            try {
                startActivity(intent);
                return;
            } catch (Exception ignored) {
            }
        }
    }

    private void fixOemSleep(String oemKey) {
        Intent[] oemIntents = switch (oemKey) {
            case "samsung" -> new Intent[]{
                    new Intent().setComponent(new ComponentName("com.samsung.android.lool",
                            "com.samsung.android.sm.battery.ui.BatteryActivity")),
                    appDetailsIntent()
            };
            case "xiaomi", "redmi", "poco" -> new Intent[]{
                    new Intent().setComponent(new ComponentName("com.miui.securitycenter",
                            "com.miui.permcenter.autostart.AutoStartManagementActivity")),
                    appDetailsIntent()
            };
            default -> new Intent[]{appDetailsIntent()};
        };
        for (Intent i : oemIntents) {
            try {
                startActivity(i);
                break;
            } catch (Exception ignored) {
            }
        }
        new AlertDialog.Builder(requireContext())
                .setTitle("Did you add Pocket Server?")
                .setMessage("Mark this step done once Pocket Server is excluded from your phone's sleep list.")
                .setNegativeButton("Not yet", null)
                .setPositiveButton("Yes, done", (d, w) -> {
                    new AppSettings(requireContext()).markOemCheckDone(oemKey);
                    render(ServerState.get().snapshot());
                })
                .show();
    }

    private void fixNearbyPermission() {
        try {
            nearbyLauncher.launch(RouteMonitor.PERMISSION_LOCAL_NETWORK);
        } catch (Exception e) {
            startActivity(appDetailsIntent());
        }
    }

    private Intent appDetailsIntent() {
        return new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                Uri.fromParts("package", requireContext().getPackageName(), null));
    }

    @Nullable
    private static String oemSleepCopy() {
        String m = Build.MANUFACTURER == null ? "" : Build.MANUFACTURER.toLowerCase(Locale.ROOT);
        if (m.contains("samsung")) return "Samsung may put it to sleep. Add it to Never sleeping apps.";
        if (m.contains("xiaomi") || m.contains("redmi") || m.contains("poco")) {
            return "Allow Autostart and set Battery saver to No restrictions.";
        }
        if (m.contains("oneplus") || m.contains("oppo") || m.contains("realme")
                || m.contains("vivo") || m.contains("huawei") || m.contains("honor")) {
            return "Turn off battery optimisation for Pocket Server in your phone's battery settings.";
        }
        return null;
    }

    private static String formatGapDuration(long ms) {
        long secs = Math.max(1, ms / 1000L);
        if (secs < 60) return secs + "-second";
        long mins = secs / 60;
        if (mins < 60) return mins + "-minute";
        long hrs = mins / 60;
        return hrs + "-hour";
    }
}
