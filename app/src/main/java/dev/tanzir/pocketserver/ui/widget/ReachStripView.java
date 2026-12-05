package dev.tanzir.pocketserver.ui.widget;

import android.content.Context;
import android.util.AttributeSet;
import android.view.LayoutInflater;
import android.widget.FrameLayout;
import android.widget.TextView;

import androidx.annotation.Nullable;

import dev.tanzir.pocketserver.R;

public final class ReachStripView extends FrameLayout {
    private StatusLedView wifiLed;
    private TextView wifiSub;
    private StatusLedView devicesLed;
    private TextView devicesSub;
    private StatusLedView internetLed;
    private TextView internetSub;

    public ReachStripView(Context context) {
        super(context);
        init(context);
    }

    public ReachStripView(Context context, @Nullable AttributeSet attrs) {
        super(context, attrs);
        init(context);
    }

    public ReachStripView(Context context, @Nullable AttributeSet attrs, int defStyleAttr) {
        super(context, attrs, defStyleAttr);
        init(context);
    }

    private void init(Context context) {
        LayoutInflater.from(context).inflate(R.layout.view_reach_strip, this, true);
        wifiLed = findViewById(R.id.stripWifiLed);
        wifiSub = findViewById(R.id.stripWifiSub);
        devicesLed = findViewById(R.id.stripDevicesLed);
        devicesSub = findViewById(R.id.stripDevicesSub);
        internetLed = findViewById(R.id.stripInternetLed);
        internetSub = findViewById(R.id.stripInternetSub);
    }

    public void bind(
            StatusLedView.State wifiState, String wifiLabel,
            StatusLedView.State devicesState, String devicesLabel,
            StatusLedView.State internetState, String internetLabel
    ) {
        wifiLed.setState(wifiState);
        wifiSub.setText(wifiLabel);
        devicesLed.setState(devicesState);
        devicesSub.setText(devicesLabel);
        internetLed.setState(internetState);
        internetSub.setText(internetLabel);
    }
}
