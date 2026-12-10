package com.jumpdiary.app;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.view.View;

import java.util.List;
import java.util.function.LongFunction;

/** Draws comparable results in session order. Each result is also listed below the graph. */
final class TrendChart extends View {
    private final List<Long> values;
    private final LongFunction<String> format;
    private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final float density;
    private final float labelSize;
    private final int accent;

    TrendChart(Context context, List<Long> values, LongFunction<String> format, int accent) {
        super(context);
        this.values = values;
        this.format = format;
        this.accent = accent;
        density = getResources().getDisplayMetrics().density;
        labelSize = Math.min(18f, 12f * getResources().getConfiguration().fontScale) * density;
        setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
    }

    @Override
    protected void onDraw(Canvas canvas) {
        super.onDraw(canvas);
        long minimum = values.stream().mapToLong(Long::longValue).min().orElse(0);
        long maximum = values.stream().mapToLong(Long::longValue).max().orElse(0);
        long padding = Math.max(1L, Math.max((maximum - minimum) / 8L, maximum / 100L));
        long bottom = Math.max(0L, minimum - padding);
        long top = Math.min(Long.MAX_VALUE - padding, maximum) + padding;

        paint.setStyle(Paint.Style.FILL);
        paint.setTextSize(labelSize);
        paint.setTextAlign(Paint.Align.LEFT);
        String upper = format.apply(top);
        String lower = format.apply(bottom);
        float left = Math.max(paint.measureText(upper), paint.measureText(lower)) + 9f * density;
        float right = getWidth() - 6f * density;
        float graphTop = labelSize;
        float graphBottom = getHeight() - labelSize;
        if (right <= left || graphBottom <= graphTop) {
            return;
        }

        paint.setColor(Color.rgb(70, 91, 83));
        canvas.drawText(upper, 0, graphTop + .3f * labelSize, paint);
        canvas.drawText(lower, 0, graphBottom + .3f * labelSize, paint);
        paint.setStrokeWidth(density);
        paint.setColor(Color.rgb(214, 226, 216));
        canvas.drawLine(left, graphTop, right, graphTop, paint);
        canvas.drawLine(left, graphBottom, right, graphBottom, paint);

        paint.setColor(accent);
        paint.setStrokeCap(Paint.Cap.ROUND);
        paint.setStrokeWidth(2.25f * density);
        float prevX = 0;
        float prevY = 0;
        for (int i = 0; i < values.size(); i++) {
            float x = values.size() == 1 ? (left + right) / 2f
                    : left + (right - left) * i / (values.size() - 1f);
            float y = graphBottom - (graphBottom - graphTop)
                    * (float) ((double) (values.get(i) - bottom) / (top - bottom));
            if (i > 0) {
                canvas.drawLine(prevX, prevY, x, y, paint);
            }
            canvas.drawCircle(x, y, 3.15f * density, paint);
            prevX = x;
            prevY = y;
        }
    }
}
