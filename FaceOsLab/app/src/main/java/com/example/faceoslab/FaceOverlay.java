package com.example.faceoslab;

import android.animation.ValueAnimator;
import android.content.Context;
import android.graphics.Canvas;
import android.graphics.DashPathEffect;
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
import java.util.List;
import java.util.Locale;

@OptIn(markerClass = TransformExperimental.class)
final class FaceOverlay extends View {
    private final PreviewView preview;
    private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint scanPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final RectF box = new RectF();
    private final RectF smoothBox = new RectF();
    private final RectF scanBand = new RectF();
    private final float[] points = new float[10];
    private final ValueAnimator scanAnimator;
    private DashPathEffect secondaryDash;
    private float cachedDp;

    private UiTheme theme = UiTheme.SKY_STAR;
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
        scanAnimator.setDuration(2300L);
        scanAnimator.setRepeatMode(ValueAnimator.REVERSE);
        scanAnimator.setRepeatCount(ValueAnimator.INFINITE);
        scanAnimator.setInterpolator(new AccelerateDecelerateInterpolator());
        scanAnimator.addUpdateListener(anim -> {
            scanPhase = (float) anim.getAnimatedValue();
            invalidate();
        });
    }

    void setTheme(UiTheme nextTheme) {
        if (nextTheme == null || this.theme == nextTheme) return;
        this.theme = nextTheme;
        this.scanGradient = null;
        invalidate();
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
        if (secondaryDash == null || Math.abs(cachedDp - dp) > 0.01f) {
            secondaryDash = new DashPathEffect(new float[]{6 * dp, 4 * dp}, 0);
            cachedDp = dp;
        }
        if (result == null || result.faces().isEmpty()) {
            drawIdleReticle(canvas, dp);
            return;
        }
        if (result.source() == null) return;
        OutputTransform target = preview.getOutputTransform();
        if (target == null) return;
        CoordinateTransform transform = new CoordinateTransform(result.source(), target);
        String outcome = result.sample().outcome;
        boolean enrollMultiConflict = "multiple_faces".equals(outcome);
        int primaryTint = switch (outcome) {
            case "attack", "multiple_faces" -> theme.danger;
            case "matched" -> theme.success;
            case "stabilizing" -> theme.warning;
            default -> theme.accent;
        };

        List<FaceModels.Face> faces = result.faces();
        int totalFaces = faces.size();

        // Draw secondary faces first so the primary largest face renders crisply on top
        for (int idx = Math.min(totalFaces - 1, 5); idx >= 1; idx--) {
            FaceModels.Face secondary = faces.get(idx);
            box.set(secondary.box());
            transform.mapRect(box);
            paint.setStyle(Paint.Style.STROKE);
            paint.setStrokeWidth(1.4f * dp);
            if (enrollMultiConflict) {
                paint.setPathEffect(null);
                paint.setColor((theme.danger & 0xffffff) | 0xAA000000);
                canvas.drawRoundRect(box, 10 * dp, 10 * dp, paint);
            } else {
                paint.setPathEffect(secondaryDash);
                paint.setColor((theme.textSecondary & 0xffffff) | 0x78000000);
                canvas.drawRoundRect(box, 10 * dp, 10 * dp, paint);
                paint.setPathEffect(null);

                String subTag = "辅框";
                paint.setStyle(Paint.Style.FILL);
                paint.setTextSize(10f * dp);
                float tagW = paint.measureText(subTag) + 10 * dp;
                float tagY = Math.max(18 * dp, box.top - 5 * dp);
                float tagLeft = Math.max(4 * dp, Math.min(box.left, getWidth() - tagW - 4 * dp));
                paint.setColor(theme.hudPillBg);
                canvas.drawRoundRect(tagLeft, tagY - 13 * dp, tagLeft + tagW, tagY + 3 * dp, 5 * dp, 5 * dp, paint);
                paint.setColor(theme.textSecondary);
                canvas.drawText(subTag, tagLeft + 5 * dp, tagY - 1 * dp, paint);
            }
        }
        paint.setPathEffect(null);

        // Primary largest face (index 0)
        FaceModels.Face face = faces.get(0);
        box.set(face.box());
        transform.mapRect(box);
        applySmoothBox(box);
        System.arraycopy(face.points(), 0, points, 0, points.length);
        transform.mapPoints(points);

        int pulseAlpha = 0x32 + Math.round(0x2A * scanPhase);
        paint.setStyle(Paint.Style.STROKE);
        paint.setColor((primaryTint & 0xffffff) | (pulseAlpha << 24));
        paint.setStrokeWidth(5.5f * dp);
        canvas.drawRoundRect(box, 13 * dp, 13 * dp, paint);

        paint.setColor((primaryTint & 0xffffff) | 0x6E000000);
        paint.setStrokeWidth(1.2f * dp);
        canvas.drawRoundRect(box, 12 * dp, 12 * dp, paint);

        paint.setColor(primaryTint);
        paint.setStrokeWidth(2.7f * dp);
        paint.setStrokeCap(Paint.Cap.ROUND);
        corners(canvas, Math.min(21 * dp, Math.min(box.width(), box.height()) / 4f));

        if ("stabilizing".equals(outcome)) {
            drawScanSweep(canvas, dp, theme.warning, 12 * dp);
        }

        paint.setStyle(Paint.Style.FILL);
        for (int i = 0; i < points.length; i += 2) {
            paint.setColor(theme.hudPillBg);
            canvas.drawCircle(points[i], points[i + 1], 4.0f * dp, paint);
            paint.setColor(primaryTint);
            canvas.drawCircle(points[i], points[i + 1], 2.2f * dp, paint);
        }

        String prefix = totalFaces > 1 && !enrollMultiConflict ? "最大脸 · " : "置信度 ";
        String label = String.format(Locale.US, "%s%.0f%%  ·  %.0f ms",
                prefix, face.score() * 100, Metrics.ms(result.sample().detectNs));
        paint.setTextSize(11.5f * dp);
        float labelW = paint.measureText(label) + 14 * dp;
        float y = Math.max(24 * dp, box.top - 8 * dp);
        float left = Math.max(4 * dp, Math.min(box.left, getWidth() - labelW - 4 * dp));
        paint.setColor(theme.hudPillBg);
        canvas.drawRoundRect(left, y - 16 * dp, left + labelW, y + 5 * dp, 7 * dp, 7 * dp, paint);
        paint.setStyle(Paint.Style.STROKE);
        paint.setStrokeWidth(dp);
        paint.setColor((primaryTint & 0xffffff) | 0xAA000000);
        canvas.drawRoundRect(left, y - 16 * dp, left + labelW, y + 5 * dp, 7 * dp, 7 * dp, paint);
        paint.setStyle(Paint.Style.FILL);
        paint.setColor(theme.textPrimary);
        canvas.drawText(label, left + 7 * dp, y - 1.5f * dp, paint);
    }

    private void drawIdleReticle(Canvas canvas, float dp) {
        float width = Math.min(getWidth() * .66f, getHeight() * .54f);
        float height = width * 1.18f;
        float x = (getWidth() - width) / 2f;
        float y = (getHeight() - height) / 2f;
        box.set(x, y, x + width, y + height);

        paint.setStyle(Paint.Style.STROKE);
        paint.setColor((theme.accent & 0xffffff) | 0x30000000);
        paint.setStrokeWidth(1.2f * dp);
        canvas.drawRoundRect(box, 18 * dp, 18 * dp, paint);

        drawScanSweep(canvas, dp, theme.accent, 18 * dp);

        int glowAlpha = 0x2E + Math.round(0x36 * scanPhase);
        paint.setStyle(Paint.Style.STROKE);
        paint.setColor((theme.accent & 0xffffff) | (glowAlpha << 24));
        paint.setStrokeWidth(6 * dp);
        paint.setStrokeCap(Paint.Cap.ROUND);
        corners(canvas, Math.min(width / 5f, 24 * dp));

        paint.setColor((theme.accentBright & 0xffffff) | 0xEB000000);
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
                    new int[]{0x00000000, (tint & 0xffffff) | 0x24000000, (tint & 0xffffff) | 0x6A000000},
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
        scanPaint.setColor((tint & 0xffffff) | 0xD0000000);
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
