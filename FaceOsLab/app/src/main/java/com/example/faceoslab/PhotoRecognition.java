package com.example.faceoslab;

import android.content.ContentResolver;
import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Canvas;
import android.graphics.DashPathEffect;
import android.graphics.Matrix;
import android.graphics.Paint;
import android.graphics.RectF;
import android.media.ExifInterface;
import android.net.Uri;
import android.os.SystemClock;
import java.io.IOException;
import java.io.InputStream;
import java.util.Collections;
import java.util.List;

final class PhotoRecognition {
    private static final int IMAGE_LIMIT = 1600;
    private static final int PREVIEW_LIMIT = 560;

    record Result(String title, IdentityStore.Match match, Bitmap preview,
                  long milliseconds, int faceCount, float[] embedding) {}

    static Result recognize(Context context, Uri uri, Pipeline.Config config, IdentityStore identities,
                            boolean useGallery, UiTheme theme) throws Exception {
        Bitmap image = readImage(context.getContentResolver(), uri);
        Bitmap preview = null;
        UiTheme palette = theme == null ? UiTheme.SKY_STAR : theme;
        try (FaceModels models = new FaceModels(context, config.threads(), config.int8())) {
            long start = SystemClock.elapsedRealtime();
            List<FaceModels.Face> faces = models.detect(image);
            FaceModels.Face face = FaceModels.largestFace(faces);
            if (face == null) {
                preview = renderPreview(image, Collections.emptyList(), false, palette);
                return new Result("未检测到人脸", null, preview, SystemClock.elapsedRealtime() - start, 0, null);
            }
            List<FaceModels.Face> ordered = FaceModels.prioritizeLargest(faces);
            float[] vector = models.embedding(image, face.points());
            IdentityStore.Match match = identities.match(vector, config.int8(), useGallery);
            preview = renderPreview(image, ordered, match.accepted(), palette);
            return new Result(match.accepted() ? "已识别 · " + match.name() : "未知身份",
                    match, preview, SystemClock.elapsedRealtime() - start, faces.size(), vector);
        } catch (Exception | LinkageError error) {
            if (preview != null && !preview.isRecycled()) preview.recycle();
            throw error;
        } finally {
            image.recycle();
        }
    }

    private static Bitmap renderPreview(Bitmap source, List<FaceModels.Face> faces,
                                        boolean accepted, UiTheme theme) {
        int srcW = Math.max(1, source.getWidth());
        int srcH = Math.max(1, source.getHeight());
        float scale = Math.min(1f, (float) PREVIEW_LIMIT / Math.max(srcW, srcH));
        int dstW = Math.max(1, Math.round(srcW * scale));
        int dstH = Math.max(1, Math.round(srcH * scale));
        Bitmap preview = Bitmap.createScaledBitmap(source, dstW, dstH, true);
        if (preview == source) {
            preview = source.copy(Bitmap.Config.ARGB_8888, true);
        } else if (!preview.isMutable()) {
            Bitmap mutable = preview.copy(Bitmap.Config.ARGB_8888, true);
            preview.recycle();
            preview = mutable;
        }
        if (faces.isEmpty()) return preview;

        Canvas canvas = new Canvas(preview);
        Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
        float stroke = Math.max(2f, Math.min(dstW, dstH) / 140f);
        RectF box = new RectF();

        // Draw secondary non-largest faces softly first
        if (faces.size() > 1) {
            DashPathEffect dash = new DashPathEffect(new float[]{stroke * 3f, stroke * 2f}, 0);
            for (int idx = 1; idx < faces.size(); idx++) {
                FaceModels.Face other = faces.get(idx);
                box.set(other.box().left * scale, other.box().top * scale,
                        other.box().right * scale, other.box().bottom * scale);
                paint.setStyle(Paint.Style.STROKE);
                paint.setPathEffect(dash);
                paint.setColor((theme.textSecondary & 0xffffff) | 0x88000000);
                paint.setStrokeWidth(Math.max(1.5f, stroke * 0.85f));
                canvas.drawRoundRect(box, stroke * 2.5f, stroke * 2.5f, paint);
            }
            paint.setPathEffect(null);
        }

        // Highlight the selected largest face (index 0)
        FaceModels.Face primary = faces.get(0);
        int tint = accepted ? theme.success : theme.accent;
        box.set(primary.box().left * scale, primary.box().top * scale,
                primary.box().right * scale, primary.box().bottom * scale);
        paint.setStyle(Paint.Style.STROKE);
        paint.setColor((tint & 0xffffff) | 0x5A000000);
        paint.setStrokeWidth(stroke);
        canvas.drawRoundRect(box, stroke * 3f, stroke * 3f, paint);

        paint.setColor(tint);
        paint.setStrokeWidth(stroke * 1.85f);
        paint.setStrokeCap(Paint.Cap.ROUND);
        float corner = Math.min(stroke * 9f, Math.min(box.width(), box.height()) / 4f);
        canvas.drawLine(box.left, box.top, box.left + corner, box.top, paint);
        canvas.drawLine(box.left, box.top, box.left, box.top + corner, paint);
        canvas.drawLine(box.right, box.top, box.right - corner, box.top, paint);
        canvas.drawLine(box.right, box.top, box.right, box.top + corner, paint);
        canvas.drawLine(box.left, box.bottom, box.left + corner, box.bottom, paint);
        canvas.drawLine(box.left, box.bottom, box.left, box.bottom - corner, paint);
        canvas.drawLine(box.right, box.bottom, box.right - corner, box.bottom, paint);
        canvas.drawLine(box.right, box.bottom, box.right, box.bottom - corner, paint);

        paint.setStyle(Paint.Style.FILL);
        float[] pts = primary.points();
        for (int i = 0; i < pts.length; i += 2) {
            paint.setColor(theme.hudPillBg);
            canvas.drawCircle(pts[i] * scale, pts[i + 1] * scale, stroke * 2.0f, paint);
            paint.setColor(tint);
            canvas.drawCircle(pts[i] * scale, pts[i + 1] * scale, stroke * 1.25f, paint);
        }
        return preview;
    }

    private static Bitmap readImage(ContentResolver resolver, Uri uri) throws IOException {
        BitmapFactory.Options options = new BitmapFactory.Options();
        options.inJustDecodeBounds = true;
        try (InputStream stream = resolver.openInputStream(uri)) {
            BitmapFactory.decodeStream(stream, null, options);
        }
        if (options.outWidth <= 0 || options.outHeight <= 0) throw new IOException("无法读取所选图片");
        options.inSampleSize = 1;
        while (Math.max(options.outWidth, options.outHeight) / options.inSampleSize > IMAGE_LIMIT) {
            options.inSampleSize *= 2;
        }
        options.inJustDecodeBounds = false;
        options.inPreferredConfig = Bitmap.Config.ARGB_8888;
        Bitmap image;
        try (InputStream stream = resolver.openInputStream(uri)) {
            image = BitmapFactory.decodeStream(stream, null, options);
        }
        if (image == null) throw new IOException("无法解码所选图片");

        int orientation;
        try (InputStream stream = resolver.openInputStream(uri)) {
            if (stream == null) return image;
            orientation = new ExifInterface(stream).getAttributeInt(ExifInterface.TAG_ORIENTATION,
                    ExifInterface.ORIENTATION_NORMAL);
        } catch (IOException ignored) {
            return image;
        }
        Matrix rotation = new Matrix();
        switch (orientation) {
            case ExifInterface.ORIENTATION_FLIP_HORIZONTAL -> rotation.setScale(-1, 1);
            case ExifInterface.ORIENTATION_FLIP_VERTICAL -> rotation.setScale(1, -1);
            case ExifInterface.ORIENTATION_ROTATE_90 -> rotation.setRotate(90);
            case ExifInterface.ORIENTATION_ROTATE_180 -> rotation.setRotate(180);
            case ExifInterface.ORIENTATION_ROTATE_270 -> rotation.setRotate(270);
            case ExifInterface.ORIENTATION_TRANSPOSE -> {
                rotation.setRotate(90);
                rotation.postScale(-1, 1);
            }
            case ExifInterface.ORIENTATION_TRANSVERSE -> {
                rotation.setRotate(270);
                rotation.postScale(-1, 1);
            }
            default -> { return image; }
        }
        try {
            return Bitmap.createBitmap(image, 0, 0, image.getWidth(), image.getHeight(), rotation, true);
        } finally {
            image.recycle();
        }
    }
}
