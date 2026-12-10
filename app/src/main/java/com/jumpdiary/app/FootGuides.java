package com.jumpdiary.app;

import android.annotation.SuppressLint;
import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.view.View;

import com.jumpdiary.app.core.FootTracker;

@SuppressLint("ViewConstructor")
final class FootGuides extends View {
    private final Paint outline = new Paint(Paint.ANTI_ALIAS_FLAG);

    FootGuides(Context context) {
        super(context);
        outline.setColor(Color.WHITE);
        outline.setStyle(Paint.Style.STROKE);
        outline.setStrokeWidth(2f * getResources().getDisplayMetrics().density);
        setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
    }

    @Override
    protected void onDraw(Canvas canvas) {
        super.onDraw(canvas);
        float xScale = getWidth() / (float) FootTracker.WIDTH;
        float yScale = getHeight() / (float) FootTracker.HEIGHT;
        float top = FootTracker.TOP * yScale;
        float bottom = FootTracker.BOTTOM * yScale;
        canvas.drawRoundRect(FootTracker.LEFT_START * xScale, top,
                FootTracker.LEFT_END * xScale, bottom, 8f, 8f, outline);
        canvas.drawRoundRect(FootTracker.RIGHT_START * xScale, top,
                FootTracker.RIGHT_END * xScale, bottom, 8f, 8f, outline);
    }
}
