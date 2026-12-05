package dev.tanzir.pocketserver.ui.widget;

import android.content.Context;
import android.util.AttributeSet;
import android.view.LayoutInflater;
import android.view.View;
import android.widget.CompoundButton;
import android.widget.FrameLayout;
import android.widget.TextView;

import androidx.annotation.Nullable;

import com.google.android.material.materialswitch.MaterialSwitch;

import dev.tanzir.pocketserver.R;

public final class ToggleRowView extends FrameLayout {
    private View textArea;
    private TextView titleView;
    private TextView helperView;
    private MaterialSwitch switchView;

    public ToggleRowView(Context context) {
        super(context);
        init(context);
    }

    public ToggleRowView(Context context, @Nullable AttributeSet attrs) {
        super(context, attrs);
        init(context);
    }

    public ToggleRowView(Context context, @Nullable AttributeSet attrs, int defStyleAttr) {
        super(context, attrs, defStyleAttr);
        init(context);
    }

    private void init(Context context) {
        LayoutInflater.from(context).inflate(R.layout.item_toggle, this, true);
        textArea = findViewById(R.id.toggleTextArea);
        titleView = findViewById(R.id.toggleTitle);
        helperView = findViewById(R.id.toggleHelper);
        switchView = findViewById(R.id.toggleSwitch);
    }

    public void bind(String title, String helper, boolean checked) {
        titleView.setText(title);
        helperView.setText(helper);
        switchView.setChecked(checked);
    }

    public void setHelper(String helper) {
        helperView.setText(helper);
    }

    public void setChecked(boolean checked) {
        switchView.setChecked(checked);
    }

    public boolean isChecked() {
        return switchView.isChecked();
    }

    public void setOnCheckedChangeListener(@Nullable CompoundButton.OnCheckedChangeListener listener) {
        switchView.setOnCheckedChangeListener(listener);
    }

    public void setOnTextClickListener(@Nullable OnClickListener listener) {
        textArea.setOnClickListener(listener);
    }

    public void setRowEnabled(boolean enabled) {
        setEnabled(enabled);
        switchView.setEnabled(enabled);
        setAlpha(enabled ? 1f : 0.5f);
    }
}
