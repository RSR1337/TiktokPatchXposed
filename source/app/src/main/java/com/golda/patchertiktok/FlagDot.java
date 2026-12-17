package com.golda.patchertiktok;

import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.drawable.ShapeDrawable;
import android.graphics.drawable.shapes.OvalShape;
import android.graphics.drawable.shapes.Shape;

/** A country flag cropped to a small circle: the flag emoji drawn oversized and clipped. */
final class FlagDot extends ShapeDrawable {
    private final String emoji;
    private final Path circle = new Path();

    FlagDot(String emoji, int size) {
        super(new OvalShape());
        this.emoji = emoji;
        setIntrinsicWidth(size);
        setIntrinsicHeight(size);
        // Emoji flags are wider than tall and have a margin; this size makes the flag cover the circle.
        getPaint().setTextSize(size * 1.6f);
        getPaint().setTextAlign(Paint.Align.CENTER);
        setBounds(0, 0, size, size);
    }

    @Override protected void onDraw(Shape shape, Canvas canvas, Paint paint) {
        float cx = shape.getWidth() / 2f;
        float cy = shape.getHeight() / 2f;
        circle.reset();
        circle.addCircle(cx, cy, cx, Path.Direction.CW);
        canvas.clipPath(circle);
        Paint.FontMetrics metrics = paint.getFontMetrics();
        float baseline = cy - (metrics.ascent + metrics.descent) / 2f;
        canvas.drawText(emoji, cx, baseline, paint);
    }

    @Override public ConstantState getConstantState() { return null; }
}
