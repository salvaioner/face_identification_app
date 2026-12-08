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
            float width = Math.min(getWidth() * .68f, getHeight() * .56f);
            float height = width * 1.14f;
            float x = (getWidth() - width) / 2;
            float y = (getHeight() - height) / 2;
            box.set(x, y, x + width, y + height);
            paint.setColor(0xbdede7ff);
            paint.setStrokeWidth(2 * dp);
            paint.setStrokeCap(Paint.Cap.ROUND);
            corners(canvas, Math.min(width / 5, 22 * dp));
            return;
        }
        if (result.source() == null) return;
        OutputTransform target = preview.getOutputTransform();
        if (target == null) return;
        CoordinateTransform transform = new CoordinateTransform(result.source(), target);
        int tint = switch (result.sample().outcome) {
            case "attack" -> 0xffffb3a8;
            case "matched" -> 0xff8ee5bf;
            default -> 0xffc7bcff;
        };
        for (FaceModels.Face face : result.faces()) {
            box.set(face.box());
            transform.mapRect(box);
            System.arraycopy(face.points(), 0, points, 0, points.length);
            transform.mapPoints(points);
            paint.setColor((tint & 0xffffff) | 0x60000000);
            paint.setStrokeWidth(dp);
            paint.setStyle(Paint.Style.STROKE);
            canvas.drawRoundRect(box, 7 * dp, 7 * dp, paint);
            paint.setColor(tint);
            paint.setStrokeWidth(2 * dp);
            paint.setStrokeCap(Paint.Cap.ROUND);
            corners(canvas, Math.min(18 * dp, Math.min(box.width(), box.height()) / 4));
            paint.setStyle(Paint.Style.FILL);
            for (int i = 0; i < points.length; i += 2) canvas.drawCircle(points[i], points[i + 1], 2.5f * dp, paint);
            String label = String.format(Locale.US, "%.0f%%  ·  %.0f ms", face.score() * 100,
                    Metrics.ms(result.sample().detectNs));
            paint.setTextSize(12 * dp);
            float y = Math.max(21 * dp, box.top - 6 * dp);
            float left = Math.max(0, Math.min(box.left, getWidth() - paint.measureText(label) - 12 * dp));
            paint.setColor(0xe611121b);
            canvas.drawRoundRect(left, y - 16 * dp, left + paint.measureText(label) + 11 * dp,
                    y + 4 * dp, 4 * dp, 4 * dp, paint);
            paint.setColor(Color.WHITE);
            canvas.drawText(label, left + 5 * dp, y, paint);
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
