package dev.tanzir.pocketserver.ui.widget;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.RectF;
import android.util.AttributeSet;
import android.view.View;

import androidx.annotation.Nullable;
import androidx.core.content.ContextCompat;

import dev.tanzir.pocketserver.R;
import dev.tanzir.pocketserver.service.UptimeLog;

import java.util.Collections;
import java.util.List;

/**
 * 30 daily uptime bars: primary colour when >99% uptime, amber otherwise, sunken when no data.
 */
public final class UptimeBarsView extends View {
    private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final RectF rect = new RectF();
    private List<UptimeLog.DayBar> bars = Collections.emptyList();

    public UptimeBarsView(Context context) {
        super(context);
    }

    public UptimeBarsView(Context context, @Nullable AttributeSet attrs) {
        super(context, attrs);
    }

    public UptimeBarsView(Context context, @Nullable AttributeSet attrs, int defStyleAttr) {
        super(context, attrs, defStyleAttr);
    }

    public void setBars(List<UptimeLog.DayBar> bars) {
        this.bars = bars == null ? Collections.emptyList() : bars;
        invalidate();
    }

    @Override
    protected void onDraw(Canvas canvas) {
        int count = 30;
        float w = getWidth();
        float h = getHeight();
        if (w <= 0 || h <= 0) return;

        float gap = 3f * getResources().getDisplayMetrics().density;
        float barW = Math.max(2f, (w - gap * (count - 1)) / count);
        float radius = barW / 2f;

        int colorPrimary = ContextCompat.getColor(getContext(), R.color.ps_primary);
        int colorAmber = ContextCompat.getColor(getContext(), R.color.ps_amber);
        int colorEmpty = ContextCompat.getColor(getContext(), R.color.ps_surface_sunken);

        for (int i = 0; i < count; i++) {
            float left = i * (barW + gap);
            UptimeLog.DayBar bar = i < bars.size() ? bars.get(i) : null;
            if (bar == null || !bar.hasData()) {
                paint.setColor(colorEmpty);
                rect.set(left, h * 0.45f, left + barW, h);
            } else {
                paint.setColor(bar.uptimePercent() > 99.0 ? colorPrimary : colorAmber);
                float frac = (float) Math.max(0.18, Math.min(1.0, bar.uptimePercent() / 100.0));
                rect.set(left, h * (1f - frac), left + barW, h);
            }
            canvas.drawRoundRect(rect, radius, radius, paint);
        }
    }
}
