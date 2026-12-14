package com.example.faceoslab;

import android.animation.ValueAnimator;
import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.RectF;
import android.graphics.Shader;
import android.view.View;
import android.view.animation.AccelerateDecelerateInterpolator;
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
    private final Paint scanPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final RectF box = new RectF();
    private final RectF smoothBox = new RectF();
    private final RectF scanBand = new RectF();
    private final float[] points = new float[10];
    private final ValueAnimator scanAnimator;

    private Pipeline.Result result;
    private boolean hasSmoothBox;
    private float scanPhase;
    private float lastScanTop, lastScanBottom;
    private int lastScanColor;
    private LinearGradient scanGradient;

    FaceOverlay(Context context, PreviewView preview) {
        super(context);
        this.preview = preview;
        setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);

        scanAnimator = ValueAnimator.ofFloat(0f, 1f);
        scanAnimator.setDuration(2200L);
        scanAnimator.setRepeatMode(ValueAnimator.REVERSE);
        scanAnimator.setRepeatCount(ValueAnimator.INFINITE);
        scanAnimator.setInterpolator(new AccelerateDecelerateInterpolator());
        scanAnimator.addUpdateListener(anim -> {
            scanPhase = (float) anim.getAnimatedValue();
            invalidate();
        });
    }

    void display(Pipeline.Result result) {
        this.result = result;
        if (result == null || result.faces().isEmpty()) {
            hasSmoothBox = false;
        }
        invalidate();
    }

    @Override protected void onAttachedToWindow() {
        super.onAttachedToWindow();
        syncAnimatorState();
    }

    @Override protected void onVisibilityChanged(View changedView, int visibility) {
        super.onVisibilityChanged(changedView, visibility);
        syncAnimatorState();
    }

    @Override protected void onDetachedFromWindow() {
        scanAnimator.cancel();
        super.onDetachedFromWindow();
    }

    private void syncAnimatorState() {
        boolean shouldRun = isAttachedToWindow() && getVisibility() == VISIBLE;
        if (shouldRun && !scanAnimator.isStarted()) {
            scanAnimator.start();
        } else if (!shouldRun && scanAnimator.isStarted()) {
            scanAnimator.cancel();
        }
    }

    @Override protected void onDraw(Canvas canvas) {
        super.onDraw(canvas);
        float dp = getResources().getDisplayMetrics().density;
        if (result == null || result.faces().isEmpty()) {
            drawIdleReticle(canvas, dp);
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

        ListFacesLoop:
        for (int idx = 0; idx < result.faces().size(); idx++) {
            FaceModels.Face face = result.faces().get(idx);
            box.set(face.box());
            transform.mapRect(box);
            if (idx == 0) {
                applySmoothBox(box);
            }
            System.arraycopy(face.points(), 0, points, 0, points.length);
            transform.mapPoints(points);

            // Outer ambient glow stroke
            int pulseAlpha = 0x35 + Math.round(0x28 * scanPhase);
            paint.setStyle(Paint.Style.STROKE);
            paint.setColor((tint & 0xffffff) | (pulseAlpha << 24));
            paint.setStrokeWidth(5.5f * dp);
            canvas.drawRoundRect(box, 12 * dp, 12 * dp, paint);

            // Crisp inner frame
            paint.setColor((tint & 0xffffff) | 0x66000000);
            paint.setStrokeWidth(1.2f * dp);
            canvas.drawRoundRect(box, 11 * dp, 11 * dp, paint);

            // Bright corner brackets
            paint.setColor(tint);
            paint.setStrokeWidth(2.6f * dp);
            paint.setStrokeCap(Paint.Cap.ROUND);
            corners(canvas, Math.min(20 * dp, Math.min(box.width(), box.height()) / 4f));

            // Subtle scan shimmer inside face box while stabilizing live check
            if (idx == 0 && "stabilizing".equals(result.sample().outcome)) {
                drawScanSweep(canvas, dp, AMBER, 11 * dp);
            }

            // Dual-ring facial landmarks
            paint.setStyle(Paint.Style.FILL);
            for (int i = 0; i < points.length; i += 2) {
                paint.setColor(0xd80d0f1a);
                canvas.drawCircle(points[i], points[i + 1], 4.0f * dp, paint);
                paint.setColor(tint);
                canvas.drawCircle(points[i], points[i + 1], 2.2f * dp, paint);
            }

            // Glass pill badge above face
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
            paint.setColor((tint & 0xffffff) | 0xa8000000);
            canvas.drawRoundRect(left, y - 16 * dp, left + labelW, y + 5 * dp, 7 * dp, 7 * dp, paint);
            paint.setStyle(Paint.Style.FILL);
            paint.setColor(Color.WHITE);
            canvas.drawText(label, left + 7 * dp, y - 1.5f * dp, paint);
            if (idx >= 5) break ListFacesLoop;
        }
    }

    private void drawIdleReticle(Canvas canvas, float dp) {
        float width = Math.min(getWidth() * .66f, getHeight() * .54f);
        float height = width * 1.18f;
        float x = (getWidth() - width) / 2f;
        float y = (getHeight() - height) / 2f;
        box.set(x, y, x + width, y + height);

        paint.setStyle(Paint.Style.STROKE);
        paint.setColor(0x287c9bff);
        paint.setStrokeWidth(1.2f * dp);
        canvas.drawRoundRect(box, 18 * dp, 18 * dp, paint);

        drawScanSweep(canvas, dp, INDIGO, 18 * dp);

        int glowAlpha = 0x30 + Math.round(0x36 * scanPhase);
        paint.setStyle(Paint.Style.STROKE);
        paint.setColor((INDIGO & 0xffffff) | (glowAlpha << 24));
        paint.setStrokeWidth(6 * dp);
        paint.setStrokeCap(Paint.Cap.ROUND);
        corners(canvas, Math.min(width / 5f, 24 * dp));

        paint.setColor(0xe67c9bff);
        paint.setStrokeWidth(2.6f * dp);
        corners(canvas, Math.min(width / 5f, 24 * dp));
    }

    private void drawScanSweep(Canvas canvas, float dp, int tint, float cornerRadius) {
        float inset = 8 * dp;
        float top = box.top + inset;
        float bottom = box.bottom - inset;
        if (bottom <= top + 8 * dp) return;

        float sweepY = top + (bottom - top) * scanPhase;
        float trail = Math.min(34 * dp, (bottom - top) * 0.35f);
        float bandTop = Math.max(top, sweepY - trail);
        float bandBottom = Math.min(bottom, sweepY + 2 * dp);

        if (scanGradient == null || Math.abs(lastScanTop - bandTop) > 1f
                || Math.abs(lastScanBottom - bandBottom) > 1f || lastScanColor != tint) {
            scanGradient = new LinearGradient(
                    0, bandTop, 0, bandBottom,
                    new int[]{0x00000000, (tint & 0xffffff) | 0x22000000, (tint & 0xffffff) | 0x66000000},
                    new float[]{0f, 0.65f, 1f},
                    Shader.TileMode.CLAMP);
            lastScanTop = bandTop;
            lastScanBottom = bandBottom;
            lastScanColor = tint;
        }
        canvas.save();
        canvas.clipRect(box.left + 2 * dp, box.top + 2 * dp, box.right - 2 * dp, box.bottom - 2 * dp);
        scanPaint.setShader(scanGradient);
        scanPaint.setStyle(Paint.Style.FILL);
        scanBand.set(box.left + 4 * dp, bandTop, box.right - 4 * dp, bandBottom);
        canvas.drawRoundRect(scanBand, cornerRadius * 0.4f, cornerRadius * 0.4f, scanPaint);

        scanPaint.setShader(null);
        scanPaint.setColor((tint & 0xffffff) | 0xcc000000);
        scanPaint.setStrokeWidth(1.8f * dp);
        canvas.drawLine(box.left + 10 * dp, sweepY, box.right - 10 * dp, sweepY, scanPaint);
        canvas.restore();
    }

    private void applySmoothBox(RectF current) {
        if (!hasSmoothBox || FaceModels.iou(smoothBox, current) < 0.25f) {
            smoothBox.set(current);
            hasSmoothBox = true;
            return;
        }
        float alpha = 0.45f;
        smoothBox.left += (current.left - smoothBox.left) * alpha;
        smoothBox.top += (current.top - smoothBox.top) * alpha;
        smoothBox.right += (current.right - smoothBox.right) * alpha;
        smoothBox.bottom += (current.bottom - smoothBox.bottom) * alpha;
        current.set(smoothBox);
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
