package dev.tanzir.pocketserver.app;

import android.app.Application;

import dev.tanzir.pocketserver.data.AppSettings;
import dev.tanzir.pocketserver.data.Migration;

public final class PocketServerApp extends Application {
    @Override
    public void onCreate() {
        super.onCreate();
        Migration.runIfNeeded(this);
        AppSettings settings = new AppSettings(this);
        AppSettings.applyTheme(settings.getTheme());
    }
}
