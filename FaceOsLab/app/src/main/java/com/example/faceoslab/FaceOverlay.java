package com.example.faceoslab;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.RectF;
import android.view.View;
import androidx.annotation.OptIn;
import androidx.camera.view.PreviewView;
import androidx.camera.view.TransformExperimental;
import androidx.camera.view.transform.CoordinateTransform;
import androidx.camera.view.transform.OutputTransform;
import java.util.Locale;

@OptIn(markerClass = TransformExperimental.class)
final class FaceOverlay extends View {
    private static final int INDIGO = 0xff7c9bff;
    private static final int EMERALD = 0xff34d399;
    private static final int CORAL = 0xfff87171;
    private static final int AMBER = 0xfffbbf24;

    private final PreviewView preview;
    private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final RectF box = new RectF();
    private final float[] points = new float[10];
    private Pipeline.Result result;

    FaceOverlay(Context context, PreviewView preview) {
        super(context);
        this.preview = preview;
        setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
    }

    void display(Pipeline.Result result) {
        this.result = result;
        invalidate();
    }

    @Override protected void onDraw(Canvas canvas) {
        super.onDraw(canvas);
        float dp = getResources().getDisplayMetrics().density;
        if (result == null || result.faces().isEmpty()) {
            float width = Math.min(getWidth() * .66f, getHeight() * .54f);
            float height = width * 1.18f;
            float x = (getWidth() - width) / 2f;
            float y = (getHeight() - height) / 2f;
            box.set(x, y, x + width, y + height);
            paint.setStyle(Paint.Style.STROKE);
            paint.setColor(0x287c9bff);
            paint.setStrokeWidth(1.2f * dp);
            canvas.drawRoundRect(box, 18 * dp, 18 * dp, paint);
            paint.setColor(0xd87c9bff);
            paint.setStrokeWidth(2.6f * dp);
            paint.setStrokeCap(Paint.Cap.ROUND);
            corners(canvas, Math.min(width / 5f, 24 * dp));
            return;
        }
        if (result.source() == null) return;
        OutputTransform target = preview.getOutputTransform();
        if (target == null) return;
        CoordinateTransform transform = new CoordinateTransform(result.source(), target);
        int tint = switch (result.sample().outcome) {
            case "attack" -> CORAL;
            case "matched" -> EMERALD;
            case "stabilizing" -> AMBER;
            default -> INDIGO;
        };
        for (FaceModels.Face face : result.faces()) {
            box.set(face.box());
            transform.mapRect(box);
            System.arraycopy(face.points(), 0, points, 0, points.length);
            transform.mapPoints(points);

            paint.setStyle(Paint.Style.STROKE);
            paint.setColor((tint & 0xffffff) | 0x45000000);
            paint.setStrokeWidth(1.2f * dp);
            canvas.drawRoundRect(box, 10 * dp, 10 * dp, paint);

            paint.setColor(tint);
            paint.setStrokeWidth(2.6f * dp);
            paint.setStrokeCap(Paint.Cap.ROUND);
            corners(canvas, Math.min(20 * dp, Math.min(box.width(), box.height()) / 4f));

            paint.setStyle(Paint.Style.FILL);
            for (int i = 0; i < points.length; i += 2) {
                paint.setColor(0xcc0d0f1a);
                canvas.drawCircle(points[i], points[i + 1], 3.8f * dp, paint);
                paint.setColor(tint);
                canvas.drawCircle(points[i], points[i + 1], 2.2f * dp, paint);
            }

            String label = String.format(Locale.US, "置信度 %.0f%%  ·  %.0f ms",
                    face.score() * 100, Metrics.ms(result.sample().detectNs));
            paint.setTextSize(11.5f * dp);
            float labelW = paint.measureText(label) + 14 * dp;
            float y = Math.max(24 * dp, box.top - 8 * dp);
            float left = Math.max(4 * dp, Math.min(box.left, getWidth() - labelW - 4 * dp));
            paint.setColor(0xeb0d0f1a);
            canvas.drawRoundRect(left, y - 16 * dp, left + labelW, y + 5 * dp, 7 * dp, 7 * dp, paint);
            paint.setStyle(Paint.Style.STROKE);
            paint.setStrokeWidth(dp);
            paint.setColor((tint & 0xffffff) | 0x99000000);
            canvas.drawRoundRect(left, y - 16 * dp, left + labelW, y + 5 * dp, 7 * dp, 7 * dp, paint);
            paint.setStyle(Paint.Style.FILL);
            paint.setColor(Color.WHITE);
            canvas.drawText(label, left + 7 * dp, y - 1.5f * dp, paint);
        }
    }

    private void corners(Canvas canvas, float length) {
        canvas.drawLine(box.left, box.top, box.left + length, box.top, paint);
        canvas.drawLine(box.left, box.top, box.left, box.top + length, paint);
        canvas.drawLine(box.right, box.top, box.right - length, box.top, paint);
        canvas.drawLine(box.right, box.top, box.right, box.top + length, paint);
        canvas.drawLine(box.left, box.bottom, box.left + length, box.bottom, paint);
        canvas.drawLine(box.left, box.bottom, box.left, box.bottom - length, paint);
        canvas.drawLine(box.right, box.bottom, box.right - length, box.bottom, paint);
        canvas.drawLine(box.right, box.bottom, box.right, box.bottom - length, paint);
    }
}
