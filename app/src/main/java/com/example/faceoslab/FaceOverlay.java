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
        if (result == null || result.source() == null || result.faces().isEmpty()) return;
        OutputTransform target = preview.getOutputTransform();
        if (target == null) return;
        CoordinateTransform transform = new CoordinateTransform(result.source(), target);
        float dp = getResources().getDisplayMetrics().density;
        int tint = "attack".equals(result.sample().outcome) ? 0xffffa696 : 0xff83e2bf;
        for (FaceModels.Face face : result.faces()) {
            box.set(face.box());
            transform.mapRect(box);
            System.arraycopy(face.points(), 0, points, 0, points.length);
            transform.mapPoints(points);
            paint.setColor(tint);
            paint.setStrokeWidth(2 * dp);
            paint.setStyle(Paint.Style.STROKE);
            canvas.drawRoundRect(box, 7 * dp, 7 * dp, paint);
            paint.setStyle(Paint.Style.FILL);
            for (int i = 0; i < points.length; i += 2) canvas.drawCircle(points[i], points[i + 1], 3 * dp, paint);
            String label = String.format(Locale.US, "%.0f%%  ·  %.0f ms", face.score() * 100,
                    Metrics.ms(result.sample().detectNs));
            paint.setTextSize(12 * dp);
            float y = Math.max(21 * dp, box.top - 6 * dp);
            float left = Math.max(0, Math.min(box.left, getWidth() - paint.measureText(label) - 12 * dp));
            paint.setColor(0xdd101719);
            canvas.drawRoundRect(left, y - 16 * dp, left + paint.measureText(label) + 11 * dp,
                    y + 4 * dp, 4 * dp, 4 * dp, paint);
            paint.setColor(Color.WHITE);
            canvas.drawText(label, left + 5 * dp, y, paint);
        }
    }
}
