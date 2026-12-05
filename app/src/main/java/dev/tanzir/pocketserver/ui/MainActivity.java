package dev.tanzir.pocketserver.ui;

import android.Manifest;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.os.Build;
import android.os.Bundle;

import androidx.activity.result.ActivityResultLauncher;
import androidx.activity.result.contract.ActivityResultContracts;
import androidx.appcompat.app.AppCompatActivity;
import androidx.core.content.ContextCompat;
import androidx.fragment.app.Fragment;

import com.google.android.material.bottomnavigation.BottomNavigationView;

import dev.tanzir.pocketserver.R;
import dev.tanzir.pocketserver.ServerService;
import dev.tanzir.pocketserver.data.AppSettings;
import dev.tanzir.pocketserver.data.ShareRepository;

public final class MainActivity extends AppCompatActivity {
    private BottomNavigationView bottomNav;

    private final ActivityResultLauncher<String> notificationPermissionLauncher =
            registerForActivityResult(new ActivityResultContracts.RequestPermission(), granted -> {});

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_main_v2);

        bottomNav = findViewById(R.id.bottomNav);
        bottomNav.setOnItemSelectedListener(item -> {
            int id = item.getItemId();
            if (id == R.id.nav_shares) {
                showFragment(new SharesFragment());
                return true;
            } else if (id == R.id.nav_reach) {
                showFragment(new ReachFragment());
                return true;
            } else if (id == R.id.nav_health) {
                showFragment(new HealthFragment());
                return true;
            }
            return false;
        });

        if (savedInstanceState == null) {
            showFragment(new SharesFragment());
        }

        requestNotificationPermissionIfNeeded();

        ShareRepository repo = new ShareRepository(this);
        AppSettings settings = new AppSettings(this);
        if (repo.listShares().isEmpty() && !settings.isWelcomeDismissed()) {
            startActivity(new Intent(this, WelcomeActivity.class));
        }
    }

    @Override
    protected void onResume() {
        super.onResume();
        ServerService.sync(this);
    }

    public void switchToReachTab() {
        if (bottomNav != null) {
            bottomNav.setSelectedItemId(R.id.nav_reach);
        }
    }

    private void showFragment(Fragment fragment) {
        getSupportFragmentManager()
                .beginTransaction()
                .replace(R.id.mainFragmentContainer, fragment)
                .commit();
    }

    private void requestNotificationPermissionIfNeeded() {
        if (Build.VERSION.SDK_INT >= 33
                && ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS)
                != PackageManager.PERMISSION_GRANTED) {
            notificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS);
        }
    }
}
