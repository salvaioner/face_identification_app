package com.example.faceoslab;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Matrix;
import android.graphics.Rect;
import android.graphics.RectF;
import android.os.Handler;
import android.os.Looper;
import android.os.Process;
import android.os.SystemClock;
import android.os.Trace;
import android.util.Log;
import androidx.annotation.OptIn;
import androidx.camera.core.ImageProxy;
import androidx.camera.view.TransformExperimental;
import androidx.camera.view.transform.ImageProxyTransformFactory;
import androidx.camera.view.transform.OutputTransform;
import java.util.ArrayDeque;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.Semaphore;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;

@OptIn(markerClass = TransformExperimental.class)
final class Pipeline implements AutoCloseable {
    record Config(boolean remote, int threads, int capacity, boolean int8) {}
    record Result(Metrics.Sample sample, List<FaceModels.Face> faces, OutputTransform source,
                  String state, float[] embedding, Bitmap snapshot, long completed) {}

    interface Callback { boolean render(Result result); }
    static final class Run {
        final Config config;
        final Metrics metrics;
        final Semaphore slots;
        Run(Config config, Metrics metrics) {
            this.config = config;
            this.metrics = metrics;
            this.slots = new Semaphore(config.capacity());
        }
    }

    private static final AtomicLong IDS = new AtomicLong();
    private final Context context;
    private final PadClient padClient;
    private final IdentityStore identities;
    private final Callback callback;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final ThreadPoolExecutor worker = new ThreadPoolExecutor(1, 1, 0, TimeUnit.MILLISECONDS,
            new ArrayBlockingQueue<>(12), action -> new Thread(action, "face-ai"));
    private volatile Run active;
    private volatile FaceModels models;
    private volatile boolean captureRequested;
    private Run modelRun;
    private final ArrayDeque<Float> scores = new ArrayDeque<>();
    private RectF lastBox;
    private long lastScoreTime;
    volatile int cameraTid, aiTid;
    volatile String task = "空闲";

    Pipeline(Context context, PadClient padClient, IdentityStore identities, Callback callback) {
        this.context = context.getApplicationContext();
        this.padClient = padClient;
        this.identities = identities;
        this.callback = callback;
    }

    void start(Config config, Metrics metrics) { active = new Run(config, metrics); }

    void pause() {
        active = null;
        captureRequested = false;
    }

    void setCaptureRequested(boolean requested) { captureRequested = requested; }

    int available() { Run run = active; return run == null ? 0 : run.slots.availablePermits(); }

    void analyze(ImageProxy frame) {
        Trace.beginSection("FaceLab.camera.callback");
        Run run = active;
        Bitmap image = null;
        boolean handedOff = false;
        boolean acquired = false;
        Metrics.Sample row = null;
        try {
            if (run == null) return;
            row = new Metrics.Sample(IDS.incrementAndGet(), frame.getImageInfo().getTimestamp(), run.config);
            row.mainPid = Process.myPid();
            row.cameraTid = cameraTid = Process.myTid();
            acquired = run.slots.tryAcquire();
            if (!acquired) {
                drop(run, row);
                return;
            }
            ImageProxyTransformFactory factory = new ImageProxyTransformFactory();
            factory.setUsingRotationDegrees(true);
            factory.setUsingCropRect(true);
            OutputTransform transform = factory.getOutputTransform(frame);
            image = upright(frame);
            Bitmap queuedImage = image;
            Metrics.Sample queuedRow = row;
            row.queued = SystemClock.elapsedRealtimeNanos();
            Trace.beginSection("FaceLab.camera.enqueue");
            try {
                worker.execute(() -> process(run, queuedRow, queuedImage, transform));
                handedOff = true;
            } finally {
                Trace.endSection();
            }
        } catch (RejectedExecutionException full) {
            if (row != null) drop(run, row);
        } catch (RuntimeException failure) {
            Log.w("FaceLab", "摄像头帧转换失败", failure);
            if (row != null) {
                row.finished = SystemClock.elapsedRealtimeNanos();
                run.metrics.errors.incrementAndGet();
                publish(run, new Result(row, Collections.emptyList(), null,
                        "摄像头帧转换失败 · " + failure.getMessage(), null, null, row.finished));
            }
        } finally {
            try { frame.close(); } finally {
                if (!handedOff) {
                    if (image != null) image.recycle();
                    if (acquired) run.slots.release();
                }
                Trace.endSection();
            }
        }
    }

    private static Bitmap upright(ImageProxy frame) {
        Bitmap full = frame.toBitmap();
        Rect crop = frame.getCropRect();
        Matrix matrix = new Matrix();
        matrix.setRotate(frame.getImageInfo().getRotationDegrees());
        try {
            Bitmap result = Bitmap.createBitmap(full, crop.left, crop.top,
                    crop.width(), crop.height(), matrix, true);
            if (result != full) full.recycle();
            return result;
        } catch (RuntimeException error) {
            full.recycle();
            throw error;
        }
    }

    private static void drop(Run run, Metrics.Sample row) {
        run.metrics.dropped.incrementAndGet();
        row.outcome = "dropped";
        run.metrics.record(row);
    }

    private void process(Run run, Metrics.Sample row, Bitmap image, OutputTransform source) {
        List<FaceModels.Face> faces = Collections.emptyList();
        float[] embedding = null;
        Bitmap snapshot = null;
        String state;
        Trace.beginSection("FaceLab.ai.frame");
        try {
            row.started = SystemClock.elapsedRealtimeNanos();
            row.aiTid = aiTid = Process.myTid();
            if (run != active) {
                row.outcome = "cancelled";
                return;
            }
            if (run != modelRun) {
                if (models == null || modelRun == null || !modelRun.config.equals(run.config)) {
                    if (models != null) models.close();
                    models = new FaceModels(context, run.config.threads(), run.config.int8());
                }
                modelRun = run;
                resetScores();
            }
            task = "SCRFD-500M-KPS 检测";
            long start = SystemClock.elapsedRealtimeNanos();
            Trace.beginSection("FaceLab.detect");
            try {
                faces = models.detect(image);
            } finally {
                row.detectNs = SystemClock.elapsedRealtimeNanos() - start;
                Trace.endSection();
            }
            row.faceCount = faces.size();
            FaceModels.Face face = FaceModels.largestFace(faces);
            if (face != null) {
                row.score = face.score();
                faces = FaceModels.prioritizeLargest(faces);
            }
            if (face == null || (captureRequested && row.faceCount > 1)) {
                resetScores();
                row.outcome = face == null ? "no_face" : "multiple_faces";
                state = face == null ? "请将脸移入画面" : "检测到多张脸，请单人入镜完成注册";
            } else {
                task = "MiniFASNetV2 活体";
                start = SystemClock.elapsedRealtimeNanos();
                byte[] crop = FaceModels.padCrop(image, face.box());
                row.cropNs = SystemClock.elapsedRealtimeNanos() - start;
                start = SystemClock.elapsedRealtimeNanos();
                Trace.beginSection("FaceLab.pad");
                try {
                    if (run.config.remote()) {
                        row.remotePid = padClient.pid;
                        row.remoteTid = padClient.tid;
                        row.rawLive = padClient.infer(row.id, run.config.threads(), crop, row);
                        row.padNs = row.ipcEnd - row.ipcStart;
                    } else {
                        row.rawLive = models.liveProbability(crop);
                        row.padNs = SystemClock.elapsedRealtimeNanos() - start;
                    }
                } finally {
                    Trace.endSection();
                }
                row.stableLive = smooth(face.box(), row.rawLive, row.callback);
                if (scores.size() < 3) {
                    row.outcome = "stabilizing";
                    state = "正在稳定活体结果";
                } else if (row.stableLive < .70f || row.rawLive < .50f) {
                    row.outcome = "attack";
                    state = "活体未通过";
                } else {
                    task = "EdgeFace-XXS 识别";
                    start = SystemClock.elapsedRealtimeNanos();
                    Trace.beginSection("FaceLab.identify");
                    try {
                        embedding = models.embedding(image, face.points());
                        boolean useGallery = !run.config.int8() && identities.galleryEnabled();
                        IdentityStore.Match match = identities.match(embedding, run.config.int8(), useGallery);
                        row.similarity = match.score();
                        row.runnerUp = match.runnerUp();
                        row.threshold = match.threshold();
                        row.minimumGap = match.minimumGap();
                        row.gallery = useGallery;
                        boolean accepted = match.accepted();
                        row.outcome = accepted ? "matched" : "unknown";
                        state = accepted ? "已识别 · " + match.name() : match.decision();
                        if (captureRequested && row.faceCount == 1 && run == active) {
                            snapshot = mirrorPreviewSnapshot(image);
                        }
                    } finally {
                        row.identityNs = SystemClock.elapsedRealtimeNanos() - start;
                        Trace.endSection();
                    }
                }
            }
            run.metrics.processed.incrementAndGet();
        } catch (Exception | LinkageError error) {
            resetScores();
            state = error.getMessage() == null ? error.getClass().getSimpleName() : error.getMessage();
            embedding = null;
            if (snapshot != null && !snapshot.isRecycled()) {
                snapshot.recycle();
                snapshot = null;
            }
            run.metrics.errors.incrementAndGet();
            Log.w("FaceLab", "AI id=" + row.id + " failed", error);
        } finally {
            row.finished = SystemClock.elapsedRealtimeNanos();
            task = "空闲";
            image.recycle();
            run.slots.release();
            Trace.endSection();
            if ("cancelled".equals(row.outcome)) {
                if (snapshot != null && !snapshot.isRecycled()) {
                    snapshot.recycle();
                    snapshot = null;
                }
                run.metrics.record(row);
            }
        }
        publish(run, new Result(row, faces, source, state, embedding, snapshot, row.finished));
    }

    private static Bitmap mirrorPreviewSnapshot(Bitmap source) {
        int width = source.getWidth();
        int height = source.getHeight();
        float scale = Math.min(1f, 640f / Math.max(1, Math.max(width, height)));
        Matrix matrix = new Matrix();
        matrix.postScale(-scale, scale);
        Bitmap copy = Bitmap.createBitmap(source, 0, 0, width, height, matrix, true);
        return copy != source ? copy : source.copy(Bitmap.Config.ARGB_8888, false);
    }

    private void publish(Run run, Result result) {
        main.post(() -> {
            if (run == active) {
                Trace.beginSection("FaceLab.ui.result");
                try {
                    if (callback.render(result)) result.sample.displayed = SystemClock.elapsedRealtimeNanos();
                } finally {
                    Trace.endSection();
                }
            } else if (result.snapshot() != null && !result.snapshot().isRecycled()) {
                result.snapshot().recycle();
            }
            run.metrics.record(result.sample);
        });
    }

    private float smooth(RectF box, float probability, long callbackTime) {
        if (!Float.isFinite(probability)) throw new IllegalArgumentException("活体分数无效");
        if (lastBox == null || FaceModels.iou(box, lastBox) < .45f
                || callbackTime - lastScoreTime > 1_500_000_000L) resetScores();
        lastBox = box;
        lastScoreTime = callbackTime;
        if (scores.size() == 5) scores.removeFirst();
        scores.addLast(probability);
        float sum = 0;
        for (float score : scores) sum += score;
        return sum / scores.size();
    }

    private void resetScores() {
        scores.clear();
        lastBox = null;
        lastScoreTime = 0;
    }

    @Override public void close() {
        pause();
        try {
            worker.execute(() -> { if (models != null) models.close(); });
        } catch (RejectedExecutionException full) {
            // Queued tasks skip canceled generations. Close after the worker drains.
            new Thread(() -> {
                try {
                    while (!worker.awaitTermination(1, TimeUnit.SECONDS)) { }
                    if (models != null) models.close();
                } catch (InterruptedException interrupted) {
                    Thread.currentThread().interrupt();
                }
            }, "face-ai-cleanup").start();
        }
        worker.shutdown();
    }
}
