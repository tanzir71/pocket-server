package dev.tanzir.pocketserver.ui;

import android.content.Intent;
import android.os.Bundle;

import androidx.appcompat.app.AppCompatActivity;

import dev.tanzir.pocketserver.R;
import dev.tanzir.pocketserver.data.AppSettings;
import dev.tanzir.pocketserver.ui.widget.PassView;

public final class WelcomeActivity extends AppCompatActivity {
    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_welcome);

        PassView passPreview = findViewById(R.id.welcomePassPreview);
        passPreview.bind("Portfolio", "Website. Open to anyone.", "https://work.tanziro.com",
                "", false, false, "Address");
        passPreview.setHideNoPasswordLine(true);

        AppSettings settings = new AppSettings(this);
        findViewById(R.id.welcomeCreateBtn).setOnClickListener(v -> {
            settings.setWelcomeDismissed(true);
            startActivity(new Intent(this, ShareEditorActivity.class));
            finish();
        });

        findViewById(R.id.welcomeSkipBtn).setOnClickListener(v -> {
            settings.setWelcomeDismissed(true);
            finish();
        });
    }
}
