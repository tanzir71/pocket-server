package dev.tanzir.pocketserver.service;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;

import dev.tanzir.pocketserver.ServerService;
import dev.tanzir.pocketserver.data.AppSettings;
import dev.tanzir.pocketserver.data.ShareRepository;

/**
 * Restarts ServerService after a device reboot or app update when "Start after restart" is enabled
 * and at least one share is unpaused.
 */
public final class BootReceiver extends BroadcastReceiver {
    @Override
    public void onReceive(Context context, Intent intent) {
        if (intent == null) return;
        String action = intent.getAction();
        if (!Intent.ACTION_BOOT_COMPLETED.equals(action)
                && !Intent.ACTION_MY_PACKAGE_REPLACED.equals(action)) {
            return;
        }
        AppSettings settings = new AppSettings(context);
        if (!settings.isStartAfterRestart()) return;
        if (new ShareRepository(context).hasActiveShares()) {
            ServerService.sync(context);
        }
    }
}
