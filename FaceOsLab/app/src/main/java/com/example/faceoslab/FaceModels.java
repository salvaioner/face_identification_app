package com.example.faceoslab;

import android.content.Context;
import android.content.res.AssetFileDescriptor;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Matrix;
import android.graphics.Paint;
import android.graphics.RectF;
import android.os.Trace;
import ai.onnxruntime.OnnxTensor;
import ai.onnxruntime.OrtEnvironment;
import ai.onnxruntime.OrtSession;
import java.io.FileInputStream;
import java.nio.ByteBuffer;
import java.nio.FloatBuffer;
import java.nio.channels.FileChannel;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;

final class FaceModels implements AutoCloseable {
    static final int PAD_SIZE = 80;
    private static final int DET_SIZE = 640;
    private static final int ID_SIZE = 112;
    private static final float[] ALIGN = {38.2946f, 51.6963f, 73.5318f, 51.5014f,
            56.0252f, 71.7366f, 41.5493f, 92.3655f, 70.7299f, 92.2041f};
    private static final Paint FILTER = new Paint(Paint.FILTER_BITMAP_FLAG);

    record Face(RectF box, float[] points, float score) {}

    private final Context context;
    private final int threads;
    private final boolean int8;
    private OrtSession detector;
    private OrtSession recognizer;
    private OrtSession pad;

    FaceModels(Context context, int threads, boolean int8) {
        this.context = context;
        this.threads = threads;
        this.int8 = int8;
    }

    private OrtSession open(String filename) throws Exception {
        Trace.beginSection("FaceLab.load." + filename);
        try (AssetFileDescriptor asset = context.getAssets().openFd("models/" + filename);
             FileInputStream input = asset.createInputStream();
             OrtSession.SessionOptions options = new OrtSession.SessionOptions()) {
            ByteBuffer bytes = input.getChannel().map(FileChannel.MapMode.READ_ONLY,
                    asset.getStartOffset(), asset.getLength());
            options.setIntraOpNumThreads(threads);
            options.setInterOpNumThreads(1);
            options.setOptimizationLevel(OrtSession.SessionOptions.OptLevel.ALL_OPT);
            return OrtEnvironment.getEnvironment().createSession(bytes, options);
        } catch (Exception error) {
            throw new IllegalStateException("模型加载失败 " + filename + " · " + error.getMessage(), error);
        } finally {
            Trace.endSection();
        }
    }

    private static OrtSession.Result run(OrtSession session, float[] data, int size) throws Exception {
        try (OnnxTensor tensor = OnnxTensor.createTensor(OrtEnvironment.getEnvironment(),
                FloatBuffer.wrap(data), new long[]{1, 3, size, size})) {
            return session.run(Collections.singletonMap(session.getInputNames().iterator().next(), tensor));
        }
    }

    private static float[] tensor(Bitmap image, boolean rgb) {
        int size = image.getWidth();
        int plane = size * size;
        int[] pixels = new int[plane];
        image.getPixels(pixels, 0, size, 0, 0, size, size);
        float[] data = new float[3 * plane];
        for (int i = 0; i < plane; i++) {
            int p = pixels[i];
            data[i] = rgb ? (p >> 16) & 255 : p & 255;
            data[i + plane] = (p >> 8) & 255;
            data[i + 2 * plane] = rgb ? p & 255 : (p >> 16) & 255;
        }
        return data;
    }

    List<Face> detect(Bitmap image) throws Exception {
        if (detector == null) detector = open("scrfd-500m-kps.onnx");
        float scale = (float) DET_SIZE / Math.max(image.getWidth(), image.getHeight());
        Bitmap square = Bitmap.createBitmap(DET_SIZE, DET_SIZE, Bitmap.Config.ARGB_8888);
        float[] input;
        try {
            new Canvas(square).drawBitmap(image, null,
                    new RectF(0, 0, image.getWidth() * scale, image.getHeight() * scale), FILTER);
            input = tensor(square, true);
            for (int i = 0; i < input.length; i++) input[i] = (input[i] - 127.5f) / 128f;
        } finally {
            square.recycle();
        }
        List<Face> candidates = new ArrayList<>();
        try (OrtSession.Result output = run(detector, input, DET_SIZE)) {
            for (int level = 0; level < 3; level++) {
                int stride = 8 << level;
                int grid = DET_SIZE / stride;
                float[][] scores = (float[][]) output.get(level).getValue();
                float[][] bbox = (float[][]) output.get(level + 3).getValue();
                float[][] kps = (float[][]) output.get(level + 6).getValue();
                for (int i = 0; i < scores.length; i++) {
                    float score = scores[i][0];
                    if (!(score >= .65f)) continue;
                    int x = (i / 2) % grid;
                    int y = (i / 2) / grid;
                    RectF box = new RectF(Math.max(0, (x - bbox[i][0]) * stride / scale),
                            Math.max(0, (y - bbox[i][1]) * stride / scale),
                            Math.min(image.getWidth(), (x + bbox[i][2]) * stride / scale),
                            Math.min(image.getHeight(), (y + bbox[i][3]) * stride / scale));
                    if (box.width() < 12 || box.height() < 12) continue;
                    float[] points = new float[10];
                    for (int k = 0; k < 5; k++) {
                        points[2 * k] = (x + kps[i][2 * k]) * stride / scale;
                        points[2 * k + 1] = (y + kps[i][2 * k + 1]) * stride / scale;
                    }
                    candidates.add(new Face(box, points, score));
                }
            }
        }
        candidates.sort(Comparator.comparingDouble(Face::score).reversed());
        List<Face> selected = new ArrayList<>();
        for (Face face : candidates) {
            if (selected.stream().noneMatch(previous -> iou(previous.box, face.box) > .30f)) {
                selected.add(face);
                if (selected.size() == 10) break;
            }
        }
        return selected;
    }

    static Face largestFace(List<Face> faces) {
        return faces.isEmpty() ? null : Collections.max(faces,
                Comparator.comparingDouble(face -> face.box().width() * face.box().height()));
    }

    static List<Face> prioritizeLargest(List<Face> faces) {
        if (faces == null || faces.size() <= 1) return faces == null ? Collections.emptyList() : faces;
        Face primary = largestFace(faces);
        List<Face> ordered = new ArrayList<>(faces.size());
        ordered.add(primary);
        for (Face f : faces) {
            if (f != primary) ordered.add(f);
        }
        return ordered;
    }

    static float iou(RectF a, RectF b) {
        float w = Math.max(0, Math.min(a.right, b.right) - Math.max(a.left, b.left));
        float h = Math.max(0, Math.min(a.bottom, b.bottom) - Math.max(a.top, b.top));
        float area = w * h;
        return area / (a.width() * a.height() + b.width() * b.height() - area);
    }

    static byte[] padCrop(Bitmap image, RectF box) {
        float boxW = Math.max(1f, box.width());
        float boxH = Math.max(1f, box.height());
        float scale = Math.min(2.7f, Math.min((image.getWidth() - 1f) / boxW,
                (image.getHeight() - 1f) / boxH));
        scale = Math.max(0.01f, scale);
        float width = Math.max(1f, boxW * scale);
        float height = Math.max(1f, boxH * scale);
        float left = Math.max(0, Math.min(box.centerX() - width / 2, image.getWidth() - width));
        float top = Math.max(0, Math.min(box.centerY() - height / 2, image.getHeight() - height));
        Bitmap crop = Bitmap.createBitmap(PAD_SIZE, PAD_SIZE, Bitmap.Config.ARGB_8888);
        try {
            Matrix transform = new Matrix();
            transform.setRectToRect(new RectF(left, top, left + width, top + height),
                    new RectF(0, 0, PAD_SIZE, PAD_SIZE), Matrix.ScaleToFit.FILL);
            new Canvas(crop).drawBitmap(image, transform, FILTER);
            float[] floats = tensor(crop, false);
            byte[] data = new byte[floats.length];
            for (int i = 0; i < data.length; i++) data[i] = (byte) floats[i];
            return data;
        } finally {
            crop.recycle();
        }
    }

    float liveProbability(byte[] data) throws Exception {
        if (data.length != 3 * PAD_SIZE * PAD_SIZE) throw new IllegalArgumentException("活体输入尺寸错误");
        if (pad == null) pad = open("minifasnetv2.onnx");
        float[] input = new float[data.length];
        for (int i = 0; i < input.length; i++) input[i] = data[i] & 255;
        try (OrtSession.Result output = run(pad, input, PAD_SIZE)) {
            float[] logits = ((float[][]) output.get(0).getValue())[0];
            float max = Math.max(logits[0], Math.max(logits[1], logits[2]));
            double live = Math.exp(logits[1] - max);
            return (float) (live / (Math.exp(logits[0] - max) + live + Math.exp(logits[2] - max)));
        }
    }

    float[] embedding(Bitmap image, float[] points) throws Exception {
        if (recognizer == null) recognizer = open(int8 ? "edgeface-int8.onnx" : "edgeface-fp32.onnx");
        Bitmap aligned = Bitmap.createBitmap(ID_SIZE, ID_SIZE, Bitmap.Config.ARGB_8888);
        float[] input;
        try {
            new Canvas(aligned).drawBitmap(image, similarity(points), FILTER);
            input = tensor(aligned, true);
            for (int i = 0; i < input.length; i++) input[i] = input[i] / 127.5f - 1f;
        } finally {
            aligned.recycle();
        }
        try (OrtSession.Result output = run(recognizer, input, ID_SIZE)) {
            return normalize(((float[][]) output.get(0).getValue())[0]);
        }
    }

    private static Matrix similarity(float[] points) {
        float sx = 0, sy = 0, dx = 0, dy = 0;
        for (int i = 0; i < 10; i += 2) {
            sx += points[i] / 5;
            sy += points[i + 1] / 5;
            dx += ALIGN[i] / 5;
            dy += ALIGN[i + 1] / 5;
        }
        float a = 0, b = 0, norm = 0;
        for (int i = 0; i < 10; i += 2) {
            float x = points[i] - sx, y = points[i + 1] - sy;
            float u = ALIGN[i] - dx, v = ALIGN[i + 1] - dy;
            a += x * u + y * v;
            b += x * v - y * u;
            norm += x * x + y * y;
        }
        if (!(norm > 1)) throw new IllegalArgumentException("人脸关键点无效");
        a /= norm;
        b /= norm;
        Matrix matrix = new Matrix();
        matrix.setValues(new float[]{a, -b, dx - a * sx + b * sy,
                b, a, dy - b * sx - a * sy, 0, 0, 1});
        return matrix;
    }

    static float[] normalize(float[] output) {
        double sum = 0;
        for (float x : output) sum += (double) x * x;
        if (!Double.isFinite(sum) || sum <= 0) throw new IllegalArgumentException("无效特征向量");
        float length = (float) Math.sqrt(sum);
        for (int i = 0; i < output.length; i++) output[i] /= length;
        return output;
    }

    @Override public void close() {
        for (OrtSession session : new OrtSession[]{detector, recognizer, pad}) {
            if (session == null) continue;
            try { session.close(); } catch (Exception error) {
                android.util.Log.w("FaceLab", "关闭模型会话失败", error);
            }
        }
        detector = recognizer = pad = null;
    }
}
