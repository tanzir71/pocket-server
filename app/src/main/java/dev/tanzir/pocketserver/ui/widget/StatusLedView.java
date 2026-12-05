package dev.tanzir.pocketserver.ui.widget;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.util.AttributeSet;
import android.view.View;

import androidx.annotation.Nullable;
import androidx.core.content.ContextCompat;

import dev.tanzir.pocketserver.R;

/**
 * 8 dp status LED with a 16 dp 28% halo in LIVE state only.
 * Lamp green (#2FD18B) is reserved exclusively for the LIVE LED.
 */
public final class StatusLedView extends View {
    public enum State {
        LIVE,
        IDLE,
        WARN,
        ERROR
    }

    private final Paint dotPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint haloPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private State state = State.IDLE;

    public StatusLedView(Context context) {
        super(context);
        init();
    }

    public StatusLedView(Context context, @Nullable AttributeSet attrs) {
        super(context, attrs);
        init();
    }

    public StatusLedView(Context context, @Nullable AttributeSet attrs, int defStyleAttr) {
        super(context, attrs, defStyleAttr);
        init();
    }

    private void init() {
        setState(State.IDLE);
    }

    public void setState(State newState) {
        this.state = newState == null ? State.IDLE : newState;
        int colorRes = switch (this.state) {
            case LIVE -> R.color.ps_lamp;
            case IDLE -> R.color.ps_ink_muted;
            case WARN -> R.color.ps_amber;
            case ERROR -> R.color.ps_brick;
        };
        dotPaint.setColor(ContextCompat.getColor(getContext(), colorRes));
        haloPaint.setColor(ContextCompat.getColor(getContext(), R.color.ps_lamp_halo));
        invalidate();
    }

    public State getState() {
        return state;
    }

    @Override
    protected void onMeasure(int widthMeasureSpec, int heightMeasureSpec) {
        int px = Math.round(16f * getResources().getDisplayMetrics().density);
        setMeasuredDimension(px, px);
    }

    @Override
    protected void onDraw(Canvas canvas) {
        float cx = getWidth() / 2f;
        float cy = getHeight() / 2f;
        float density = getResources().getDisplayMetrics().density;
        if (state == State.LIVE) {
            canvas.drawCircle(cx, cy, 8f * density, haloPaint);
        }
        canvas.drawCircle(cx, cy, 4f * density, dotPaint);
    }
}
