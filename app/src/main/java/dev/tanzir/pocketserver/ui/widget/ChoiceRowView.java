package dev.tanzir.pocketserver.ui.widget;

import android.content.Context;
import android.util.AttributeSet;
import android.view.LayoutInflater;
import android.view.View;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.RadioButton;
import android.widget.TextView;

import androidx.annotation.DrawableRes;
import androidx.annotation.Nullable;

import dev.tanzir.pocketserver.R;

public final class ChoiceRowView extends FrameLayout {
    private View root;
    private ImageView iconView;
    private TextView titleView;
    private TextView descView;
    private RadioButton radioButton;
    private boolean checked;

    public ChoiceRowView(Context context) {
        super(context);
        init(context);
    }

    public ChoiceRowView(Context context, @Nullable AttributeSet attrs) {
        super(context, attrs);
        init(context);
    }

    public ChoiceRowView(Context context, @Nullable AttributeSet attrs, int defStyleAttr) {
        super(context, attrs, defStyleAttr);
        init(context);
    }

    private void init(Context context) {
        LayoutInflater.from(context).inflate(R.layout.item_choice, this, true);
        root = findViewById(R.id.choiceRoot);
        iconView = findViewById(R.id.choiceIcon);
        titleView = findViewById(R.id.choiceTitle);
        descView = findViewById(R.id.choiceDesc);
        radioButton = findViewById(R.id.choiceRadio);
    }

    public void bind(@DrawableRes int iconRes, String title, String description) {
        iconView.setImageResource(iconRes);
        titleView.setText(title);
        descView.setText(description);
    }

    public void setDescription(String description) {
        descView.setText(description);
    }

    public void setChecked(boolean isChecked) {
        this.checked = isChecked;
        radioButton.setChecked(isChecked);
        root.setBackgroundResource(isChecked ? R.drawable.bg_choice_selected : R.drawable.bg_choice_unselected);
    }

    public boolean isChecked() {
        return checked;
    }

    @Override
    public void setOnClickListener(@Nullable OnClickListener l) {
        root.setOnClickListener(l);
    }
}
