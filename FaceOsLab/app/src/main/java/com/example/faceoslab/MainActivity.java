package com.example.faceoslab;

import android.Manifest;
import android.app.AlertDialog;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.content.res.ColorStateList;
import android.content.res.Configuration;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RectF;
import android.graphics.Typeface;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.RippleDrawable;
import android.graphics.drawable.StateListDrawable;
import android.hardware.display.DisplayManager;
import android.net.Uri;
import android.os.Bundle;
import android.os.Debug;
import android.os.Handler;
import android.os.Looper;
import android.os.Process;
import android.os.SystemClock;
import android.text.TextUtils;
import android.util.Log;
import android.util.Size;
import android.view.FrameMetrics;
import android.view.Gravity;
import android.view.Surface;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.widget.Button;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.PopupWindow;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;
import androidx.activity.ComponentActivity;
import androidx.activity.OnBackPressedCallback;
import androidx.activity.result.ActivityResultLauncher;
import androidx.activity.result.contract.ActivityResultContracts;
import androidx.camera.core.CameraSelector;
import androidx.camera.core.CameraState;
import androidx.camera.core.ImageAnalysis;
import androidx.camera.core.Preview;
import androidx.camera.core.UseCaseGroup;
import androidx.camera.core.ViewPort;
import androidx.camera.core.resolutionselector.ResolutionSelector;
import androidx.camera.core.resolutionselector.ResolutionStrategy;
import androidx.camera.lifecycle.ProcessCameraProvider;
import androidx.camera.view.PreviewView;
import androidx.core.content.ContextCompat;
import androidx.core.graphics.Insets;
import androidx.core.view.ViewCompat;
import androidx.core.view.WindowInsetsCompat;
import androidx.lifecycle.LiveData;
import java.io.BufferedWriter;
import java.io.OutputStream;
import java.io.OutputStreamWriter;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

public final class MainActivity extends ComponentActivity {
    private static final int BACKGROUND = 0xff0d0f1a;
    private static final int PANEL = 0xff161929;
    private static final int PANEL_ALT = 0xff1e2338;
    private static final int BORDER = 0xff2b314d;
    private static final int TEXT = 0xfff5f7ff;
    private static final int MUTED = 0xff9aa3c2;
    private static final int ACCENT = 0xff7c9bff;
    private static final int ACCENT_DEEP = 0xff5a76e8;
    private static final int MINT = 0xff34d399;
    private static final int WARNING = 0xfff87171;
    private static final int AMBER = 0xfffbbf24;
    private static final int CYAN = 0xff38bdf8;
    private static final int[][] DISABLED_STATES = {{-android.R.attr.state_enabled}, {}};
    private static final String[] CONFIG_NAMES = {"进程模式", "模型线程", "在途上限", "识别模型"};

    private final Handler main = new Handler(Looper.getMainLooper());
    private final ExecutorService cameraThread = Executors.newSingleThreadExecutor(r -> new Thread(r, "face-camera"));
    private final ExecutorService disk = Executors.newSingleThreadExecutor(r -> new Thread(r, "face-metrics-io"));

    private Pipeline.Config config = new Pipeline.Config(true, 2, 1, false);
    private Metrics metrics = new Metrics();
    private PadClient pad;
    private IdentityStore identities;
    private Pipeline pipeline;

    private View welcomeView;
    private LinearLayout mainShell;
    private PreviewView preview;
    private FaceOverlay overlay;
    private View home, statusDot;
    private LinearLayout enrollBanner;
    private ScrollView dashboard;
    private StageBarView stageBar;
    private LatencySparklineView latencyChart;
    private TextView pageTitle, modeBadge, liveBadge, latencyBadge, enrollBannerText;
    private TextView outcome, detail, timingText, processText, queueText, resourceText;
    private Button menuButton, permissionButton, crashButton;
    private final Button[] configButtons = new Button[CONFIG_NAMES.length];
    private PopupWindow menuPopup;
    private AlertDialog captureDialog;
    private Bitmap pendingSnapshot;
    private OnBackPressedCallback backHandler;

    private ProcessCameraProvider camera;
    private ImageAnalysis analysis;
    private Preview cameraPreview;
    private LiveData<CameraState> cameraStates;
    private DisplayManager displays;

    private boolean enteredApp, askedCameraPermission, foreground, cameraLoading, cameraProblem;
    private Pipeline.Result latest;
    private Enrollment enrollment;
    private int cameraRotation = Surface.ROTATION_0;
    private int boundWidth, boundHeight;
    private long lastResourceTick, lastCpu, lastSampleUptime, lateFrames, windowFrames;
    private volatile int pssKb;
    private double cpuPercent;
    private List<Metrics.Sample> exportSnapshot;

    private record Enrollment(String name, long request, long deadline) {}

    private final ActivityResultLauncher<String> cameraPermission =
            registerForActivityResult(new ActivityResultContracts.RequestPermission(), granted -> {
                if (permissionButton != null) {
                    permissionButton.setVisibility(granted ? View.GONE : View.VISIBLE);
                }
                if (granted) {
                    if (enteredApp && foreground) openCamera();
                } else {
                    show("相机权限未授权", "点击下方「授权相机」重试，或在系统设置中开启。", WARNING);
                }
            });

    private final ActivityResultLauncher<String> saveCsv =
            registerForActivityResult(new ActivityResultContracts.CreateDocument("text/csv"), this::writeCsv);

    private final DisplayManager.DisplayListener displayListener = new DisplayManager.DisplayListener() {
        @Override public void onDisplayAdded(int id) {}
        @Override public void onDisplayRemoved(int id) {}
        @Override public void onDisplayChanged(int id) {
            if (enteredApp && foreground && preview.getDisplay() != null
                    && preview.getDisplay().getDisplayId() == id
                    && cameraRotation != preview.getDisplay().getRotation()) bindCamera();
        }
    };

    private final Window.OnFrameMetricsAvailableListener frameMonitor = (window, frame, dropped) -> {
        long duration = frame.getMetric(FrameMetrics.TOTAL_DURATION);
        if (duration < 0) return;
        float hz = preview == null || preview.getDisplay() == null ? 60 : preview.getDisplay().getRefreshRate();
        windowFrames++;
        if (duration > 1_000_000_000.0 / Math.max(1f, hz)) lateFrames++;
    };

    private final Runnable refresh = new Runnable() {
        @Override public void run() {
            if (!foreground || !enteredApp) return;
            long now = SystemClock.elapsedRealtime();
            if (enrollment != null && SystemClock.elapsedRealtimeNanos() > enrollment.deadline()) {
                clearEnrollment();
                toast("采集超时，请保持单张真人脸正对镜头");
            }
            if (latest != null && SystemClock.elapsedRealtimeNanos() - latest.sample().callback > 1_800_000_000L) {
                latest = null;
                overlay.display(null);
                setText(latencyBadge, "待机中");
                if (analysis != null && !cameraProblem) show("等待人脸入镜", "请面向前置摄像头", MUTED);
            }
            if (now - lastResourceTick >= 1500) {
                long uptime = SystemClock.uptimeMillis();
                long cpu = Process.getElapsedCpuTime();
                if (lastSampleUptime > 0) {
                    cpuPercent = (cpu - lastCpu) * 100.0 / Math.max(1, uptime - lastSampleUptime);
                }
                lastCpu = cpu;
                lastSampleUptime = uptime;
                lastResourceTick = now;
                if (dashboard.isShown()) disk.execute(() -> pssKb = (int) Math.min(Integer.MAX_VALUE, Debug.getPss()));
            }
            if (dashboard.isShown()) updateDashboard();
            main.postDelayed(this, 500);
        }
    };

    @Override protected void onCreate(Bundle saved) {
        super.onCreate(saved);
        if (saved != null) {
            config = new Pipeline.Config(saved.getBoolean("remote", true),
                    saved.getInt("threads", 2), saved.getInt("capacity", 1), saved.getBoolean("int8"));
            enteredApp = saved.getBoolean("enteredApp", false);
            askedCameraPermission = saved.getBoolean("askedCameraPermission", false);
        }
        pad = new PadClient(this);
        identities = new IdentityStore(this);
        pipeline = new Pipeline(this, pad, identities, this::render);
        displays = getSystemService(DisplayManager.class);
        buildUi();

        backHandler = new OnBackPressedCallback(false) {
            @Override public void handleOnBackPressed() {
                if (menuPopup != null && menuPopup.isShowing()) {
                    menuPopup.dismiss();
                } else if (dashboard.isShown()) {
                    showDashboard(false);
                } else if (enrollment != null) {
                    clearEnrollment();
                    toast("已取消人脸采集");
                }
            }
        };
        getOnBackPressedDispatcher().addCallback(this, backHandler);
        getWindow().addOnFrameMetricsAvailableListener(frameMonitor, main);

        applyEntryVisibility();
        showDashboard(enteredApp && saved != null && saved.getBoolean("dashboard"));
        updateModeBadge();
    }

    @Override protected void onSaveInstanceState(Bundle out) {
        super.onSaveInstanceState(out);
        out.putBoolean("remote", config.remote());
        out.putBoolean("int8", config.int8());
        out.putInt("threads", config.threads());
        out.putInt("capacity", config.capacity());
        out.putBoolean("enteredApp", enteredApp);
        out.putBoolean("askedCameraPermission", askedCameraPermission);
        out.putBoolean("dashboard", dashboard.isShown());
    }

    @Override protected void onStart() {
        super.onStart();
        foreground = true;
        displays.registerDisplayListener(displayListener, main);
        if (enteredApp) {
            activateRecognitionSession();
        }
    }

    @Override protected void onStop() {
        foreground = false;
        dismissTransientUi();
        displays.unregisterDisplayListener(displayListener);
        pauseCameraAndPipeline();
        super.onStop();
    }

    @Override protected void onDestroy() {
        dismissTransientUi();
        getWindow().removeOnFrameMetricsAvailableListener(frameMonitor);
        pipeline.close();
        cameraThread.shutdown();
        disk.shutdown();
        super.onDestroy();
    }

    private void applyEntryVisibility() {
        welcomeView.setVisibility(enteredApp ? View.GONE : View.VISIBLE);
        mainShell.setVisibility(enteredApp ? View.VISIBLE : View.GONE);
        updateBackHandler();
    }

    private void enterRecognition() {
        enteredApp = true;
        applyEntryVisibility();
        showDashboard(false);
        if (foreground) {
            activateRecognitionSession();
            if (!hasCameraPermission() && !askedCameraPermission) {
                requestCameraPermission();
            }
        }
    }

    private void returnToWelcome() {
        dismissTransientUi();
        pauseCameraAndPipeline();
        enteredApp = false;
        showDashboard(false);
        applyEntryVisibility();
    }

    private void activateRecognitionSession() {
        pad.setEnabled(config.remote());
        pipeline.start(config, metrics);
        if (hasCameraPermission()) {
            openCamera();
        } else {
            permissionButton.setVisibility(View.VISIBLE);
            show("需要相机权限", "请点击下方「授权相机」开启前置人脸识别。", MUTED);
        }
        main.removeCallbacks(refresh);
        refresh.run();
    }

    private void pauseCameraAndPipeline() {
        main.removeCallbacks(refresh);
        clearEnrollment();
        latest = null;
        if (overlay != null) overlay.display(null);
        pipeline.pause();
        if (analysis != null) analysis.clearAnalyzer();
        if (cameraStates != null) cameraStates.removeObservers(this);
        cameraStates = null;
        if (camera != null && cameraPreview != null && analysis != null) {
            camera.unbind(cameraPreview, analysis);
        }
        analysis = null;
        cameraPreview = null;
        cameraRotation = Surface.ROTATION_0;
        pad.setEnabled(false);
    }

    private void dismissTransientUi() {
        if (menuPopup != null && menuPopup.isShowing()) menuPopup.dismiss();
        if (captureDialog != null && captureDialog.isShowing()) captureDialog.dismiss();
        captureDialog = null;
        recyclePendingSnapshot();
    }

    private void updateBackHandler() {
        if (backHandler == null) return;
        boolean shouldIntercept = (menuPopup != null && menuPopup.isShowing())
                || (enteredApp && (dashboard.isShown() || enrollment != null));
        backHandler.setEnabled(shouldIntercept);
    }

    private boolean hasCameraPermission() {
        return checkSelfPermission(Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED;
    }

    private void requestCameraPermission() {
        askedCameraPermission = true;
        cameraPermission.launch(Manifest.permission.CAMERA);
    }

    private void openCamera() {
        if (!enteredApp || !foreground || !hasCameraPermission()) return;
        permissionButton.setVisibility(View.GONE);
        if (camera != null) {
            if (analysis == null) preview.post(this::bindCamera);
            return;
        }
        if (cameraLoading) return;
        cameraLoading = true;
        var future = ProcessCameraProvider.getInstance(this);
        future.addListener(() -> {
            cameraLoading = false;
            if (isDestroyed()) return;
            try {
                camera = future.get();
                if (enteredApp && foreground) preview.post(this::bindCamera);
            } catch (Exception error) {
                show("相机初始化失败", readable(error), WARNING);
            }
        }, ContextCompat.getMainExecutor(this));
    }

    private void bindCamera() {
        if (!enteredApp || !foreground || camera == null || !hasCameraPermission()) return;
        int rotation = preview.getDisplay() == null ? Surface.ROTATION_0 : preview.getDisplay().getRotation();
        if (analysis != null && rotation == cameraRotation
                && preview.getWidth() == boundWidth && preview.getHeight() == boundHeight) return;
        ViewPort viewPort = preview.getViewPort(rotation);
        if (viewPort == null) return;
        try {
            if (!camera.hasCamera(CameraSelector.DEFAULT_FRONT_CAMERA)) {
                show("设备没有前置摄像头", "请在有前置摄像头的 Android 手机上运行。", WARNING);
                return;
            }
            if (analysis != null) analysis.clearAnalyzer();
            if (cameraStates != null) cameraStates.removeObservers(this);
            if (cameraPreview != null && analysis != null) camera.unbind(cameraPreview, analysis);
            latest = null;
            overlay.display(null);
            pipeline.start(config, metrics);
            pipeline.setCaptureRequested(enrollment != null);
            cameraRotation = rotation;
            boundWidth = preview.getWidth();
            boundHeight = preview.getHeight();
            cameraPreview = new Preview.Builder().setTargetRotation(rotation).build();
            cameraPreview.setSurfaceProvider(preview.getSurfaceProvider());
            ResolutionSelector selector = new ResolutionSelector.Builder()
                    .setResolutionStrategy(new ResolutionStrategy(new Size(640, 480),
                            ResolutionStrategy.FALLBACK_RULE_CLOSEST_HIGHER_THEN_LOWER)).build();
            analysis = new ImageAnalysis.Builder().setTargetRotation(rotation)
                    .setResolutionSelector(selector)
                    .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
                    .setOutputImageFormat(ImageAnalysis.OUTPUT_IMAGE_FORMAT_RGBA_8888).build();
            analysis.setAnalyzer(cameraThread, pipeline::analyze);
            UseCaseGroup group = new UseCaseGroup.Builder().setViewPort(viewPort)
                    .addUseCase(cameraPreview).addUseCase(analysis).build();
            cameraProblem = false;
            show("正在开启前置摄像头", "相机就绪后自动开始识别", MUTED);
            cameraStates = camera.bindToLifecycle(this, CameraSelector.DEFAULT_FRONT_CAMERA, group)
                    .getCameraInfo().getCameraState();
            cameraStates.observe(this, state -> {
                if (state.getError() != null && foreground && enteredApp) {
                    cameraProblem = true;
                    show("摄像头不可用", "CameraX 错误码 " + state.getError().getCode(), WARNING);
                } else if (state.getType() == CameraState.Type.OPEN) {
                    cameraProblem = false;
                }
            });
        } catch (Exception error) {
            if (analysis != null) analysis.clearAnalyzer();
            analysis = null;
            cameraProblem = true;
            show("前置摄像头开启失败", readable(error), WARNING);
        }
    }

    private boolean render(Pipeline.Result result) {
        Bitmap snapshot = result.snapshot();
        if (!enteredApp || cameraProblem) {
            recycleBitmap(snapshot);
            return false;
        }
        latest = result;
        overlay.display(result);
        Metrics.Sample sample = result.sample();
        if (sample.finished > sample.callback) {
            setText(latencyBadge, String.format(Locale.US, "%.0f ms", Metrics.ms(sample.finished - sample.callback)));
        }
        String live = String.format(Locale.CHINA, "活体分 %.2f", sample.stableLive);
        switch (sample.outcome) {
            case "matched" -> show(result.state(), live + similarity(sample), MINT);
            case "unknown" -> show("未知身份", live + (sample.similarity >= -1
                    ? similarity(sample) : "  ·  可从右上角菜单注册"), ACCENT);
            case "no_face" -> show("等待人脸入镜", "请面向前置摄像头，保持光线充足", MUTED);
            case "multiple_faces" -> show("画面中有多张人脸", "请保持单人入镜以完成识别", WARNING);
            case "stabilizing" -> show("正在校验活体", "请保持正脸并轻微眨眼或静止片刻", AMBER);
            case "attack" -> show("活体检测未通过", live + "  ·  请确保真人正对镜头", WARNING);
            default -> show("暂时无法识别", result.state(), WARNING);
        }

        Enrollment pending = enrollment;
        if (pending != null && result.embedding() != null && snapshot != null
                && sample.callback >= pending.request()
                && SystemClock.elapsedRealtimeNanos() <= pending.deadline()
                && SystemClock.elapsedRealtimeNanos() - sample.callback < 1_500_000_000L) {
            clearEnrollment();
            showCaptureConfirmDialog(pending.name(), result.embedding(), snapshot, sample);
            return true;
        }
        recycleBitmap(snapshot);
        return true;
    }

    private String similarity(Metrics.Sample sample) {
        return String.format(Locale.CHINA, "  ·  余弦相似度 %.3f", sample.similarity);
    }

    private void show(String title, String caption, int tint) {
        setText(outcome, title);
        setText(detail, caption);
        if (outcome.getCurrentTextColor() != tint) {
            outcome.setTextColor(tint);
            statusDot.setBackground(shape(tint, 5));
        }
    }

    private void promptEnrollment() {
        if (!hasCameraPermission()) {
            toast("请先授予相机权限后再采集人脸");
            askPermission();
            return;
        }
        if (enrollment != null) {
            clearEnrollment();
            toast("已取消当前人脸采集");
            return;
        }
        if (dashboard.isShown()) showDashboard(false);

        EditText input = new EditText(this);
        input.setSingleLine(true);
        input.setHint("输入姓名或学号（1~30 字符）");
        FrameLayout form = new FrameLayout(this);
        form.setPadding(dp(24), dp(8), dp(24), 0);
        form.addView(input, new FrameLayout.LayoutParams(-1, -2));

        AlertDialog dialog = new AlertDialog.Builder(this)
                .setTitle("同意并采集人脸")
                .setMessage("仅在本人知情同意后采集。系统将在捕获通过活体检测的画面后定格预览，经您二次确认再存入本机。")
                .setView(form)
                .setNegativeButton("取消", null)
                .setPositiveButton("同意并开始采集", null)
                .create();
        dialog.setOnShowListener(ignored -> dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(view -> {
            String name = input.getText().toString().trim();
            if (name.isEmpty() || name.length() > 30 || name.chars().anyMatch(Character::isISOControl)) {
                input.setError("请输入 1 至 30 个有效字符");
                return;
            }
            dialog.dismiss();
            startEnrollmentCapture(name);
        }));
        dialog.show();
    }

    private void startEnrollmentCapture(String name) {
        long now = SystemClock.elapsedRealtimeNanos();
        enrollment = new Enrollment(name, now, now + 12_000_000_000L);
        pipeline.setCaptureRequested(true);
        setText(enrollBannerText, "正在采集「" + name + "」· 请正视镜头，活体通过后自动定格");
        enrollBanner.setVisibility(View.VISIBLE);
        updateBackHandler();
        toast("请正对前摄，等待活体通过后自动定格");
    }

    private void clearEnrollment() {
        enrollment = null;
        if (pipeline != null) pipeline.setCaptureRequested(false);
        if (enrollBanner != null) enrollBanner.setVisibility(View.GONE);
        updateBackHandler();
    }

    private void showCaptureConfirmDialog(String name, float[] embedding, Bitmap snapshot, Metrics.Sample sample) {
        if (isDestroyed() || !foreground) {
            recycleBitmap(snapshot);
            return;
        }
        if (captureDialog != null && captureDialog.isShowing()) captureDialog.dismiss();
        recyclePendingSnapshot();
        pendingSnapshot = snapshot;

        LinearLayout container = column();
        container.setPadding(dp(20), dp(14), dp(20), dp(4));

        FrameLayout frameBox = new FrameLayout(this);
        GradientDrawable frameBg = shape(BACKGROUND, 16);
        frameBg.setStroke(dp(1), BORDER);
        frameBox.setBackground(frameBg);
        frameBox.setPadding(dp(4), dp(4), dp(4), dp(4));

        ImageView photo = new ImageView(this);
        photo.setImageBitmap(snapshot);
        photo.setScaleType(ImageView.ScaleType.FIT_CENTER);
        photo.setAdjustViewBounds(true);
        photo.setMaxHeight(dp(240));
        frameBox.addView(photo, new FrameLayout.LayoutParams(-1, -2));
        container.addView(frameBox, new LinearLayout.LayoutParams(-1, -2));

        TextView summary = label(String.format(Locale.CHINA,
                "注册名称：%s\n模型版本：%s\n检测置信度：%.1f%%   ·   活体分数：%.2f",
                name, sample.config.int8() ? "SFace INT8" : "SFace FP32",
                sample.score * 100f, sample.stableLive), 13, MUTED, false);
        summary.setLineSpacing(dp(4), 1f);
        addWithMargin(container, summary, 12, 0);

        final boolean[] decided = {false};
        AlertDialog dialog = new AlertDialog.Builder(this)
                .setTitle("定格照片确认")
                .setView(container)
                .setPositiveButton("确认使用并注册", (d, w) -> {
                    decided[0] = true;
                    Bitmap toRecycle = pendingSnapshot;
                    pendingSnapshot = null;
                    recycleBitmap(toRecycle);
                    disk.execute(() -> {
                        String message = identities.enroll(name, embedding, sample.config.int8());
                        main.post(() -> { if (!isDestroyed()) toast(message); });
                    });
                })
                .setNeutralButton("重新采集", (d, w) -> {
                    decided[0] = true;
                    recyclePendingSnapshot();
                    if (enteredApp && foreground) startEnrollmentCapture(name);
                })
                .setNegativeButton("取消", (d, w) -> {
                    decided[0] = true;
                    recyclePendingSnapshot();
                    toast("已放弃本次定格照片");
                })
                .create();
        dialog.setCanceledOnTouchOutside(false);
        dialog.setOnDismissListener(d -> {
            if (!decided[0]) recyclePendingSnapshot();
            if (captureDialog == dialog) captureDialog = null;
        });
        captureDialog = dialog;
        dialog.show();
    }

    private void recyclePendingSnapshot() {
        recycleBitmap(pendingSnapshot);
        pendingSnapshot = null;
    }

    private static void recycleBitmap(Bitmap bitmap) {
        if (bitmap != null && !bitmap.isRecycled()) bitmap.recycle();
    }

    private void manageTemplates() {
        boolean int8 = config.int8();
        String[] names = identities.names(int8).toArray(new String[0]);
        String modelTag = int8 ? "INT8" : "FP32";
        AlertDialog.Builder builder = new AlertDialog.Builder(this)
                .setTitle(modelTag + " 本机模板（" + names.length + "）")
                .setNegativeButton("关闭", null);
        if (names.length == 0) {
            builder.setMessage("当前 " + modelTag + " 模型下暂无已注册人脸模板。");
        } else {
            builder.setItems(names, (dialog, index) -> {
                String name = names[index];
                new AlertDialog.Builder(this).setTitle("删除「" + name + "」？")
                        .setMessage("删除后需要重新注册才能匹配此模板。")
                        .setNegativeButton("取消", null)
                        .setPositiveButton("删除", (confirm, which) -> disk.execute(() -> {
                            boolean removed = identities.delete(name, int8);
                            main.post(() -> { if (!isDestroyed()) toast(removed ? "已删除模板「" + name + "」" : "删除失败"); });
                        })).show();
            });
            builder.setNeutralButton("清空全部", (d, w) ->
                    new AlertDialog.Builder(this)
                            .setTitle("清空所有 " + modelTag + " 模板？")
                            .setMessage("将删除本机保存的全部 " + names.length + " 个人脸模板，此操作不可恢复。")
                            .setNegativeButton("取消", null)
                            .setPositiveButton("确认清空", (confirm, which) -> disk.execute(() -> {
                                int removed = identities.clearAll(int8);
                                main.post(() -> { if (!isDestroyed()) toast("已清空 " + removed + " 个模板"); });
                            })).show());
        }
        builder.show();
    }

    private void openQuickConfigMenu() {
        String[] items = {
                "进程模式：" + (config.remote() ? "双进程 (:inference)" : "单进程"),
                "模型线程：" + config.threads() + " 线程",
                "在途上限：" + config.capacity(),
                "识别模型：" + (config.int8() ? "SFace INT8" : "SFace FP32")
        };
        new AlertDialog.Builder(this)
                .setTitle("快捷实验配置")
                .setItems(items, (dialog, which) -> configure(which))
                .setNegativeButton("关闭", null)
                .show();
    }

    private void configure(int field) {
        String[][] labels = {{"单进程", "双进程"}, {"1", "2", "4"}, {"1 · 忙时丢帧", "4 · 短队列", "12 · 长队列"},
                {"FP32 · 基线", "INT8 · 量化"}};
        int[] threads = {1, 2, 4}, capacities = {1, 4, 12};
        int checked = switch (field) {
            case 0 -> config.remote() ? 1 : 0;
            case 1 -> config.threads() == 1 ? 0 : config.threads() == 2 ? 1 : 2;
            case 2 -> config.capacity() == 1 ? 0 : config.capacity() == 4 ? 1 : 2;
            default -> config.int8() ? 1 : 0;
        };
        new AlertDialog.Builder(this).setTitle(CONFIG_NAMES[field]).setSingleChoiceItems(labels[field], checked, (dialog, item) -> {
            dialog.dismiss();
            if (item == checked) return;
            config = switch (field) {
                case 0 -> new Pipeline.Config(item == 1, config.threads(), config.capacity(), config.int8());
                case 1 -> new Pipeline.Config(config.remote(), threads[item], config.capacity(), config.int8());
                case 2 -> new Pipeline.Config(config.remote(), config.threads(), capacities[item], config.int8());
                default -> new Pipeline.Config(config.remote(), config.threads(), config.capacity(), item == 1);
            };
            latest = null;
            clearEnrollment();
            overlay.display(null);
            pad.setEnabled(config.remote());
            pipeline.start(config, metrics);
            updateModeBadge();
            show("正在应用新配置", "相机继续运行", MUTED);
            updateDashboard();
        }).setNegativeButton("取消", null).show();
    }

    private void updateModeBadge() {
        if (modeBadge == null) return;
        String text = (config.remote() ? "双进程" : "单进程") + " · "
                + (config.int8() ? "INT8" : "FP32") + " · " + config.threads() + "T";
        setText(modeBadge, text);
    }

    private void showDashboard(boolean show) {
        dashboard.setVisibility(show ? View.VISIBLE : View.GONE);
        home.setImportantForAccessibility(show ? View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
                : View.IMPORTANT_FOR_ACCESSIBILITY_AUTO);
        setText(pageTitle, show ? "系统状态与实验面板" : "眸界智识");
        updateBackHandler();
        if (show) updateDashboard();
    }

    private void updateDashboard() {
        int permits = pipeline.available();
        Metrics.Sample s = latest == null ? null : latest.sample();
        if (stageBar != null) {
            if (s == null) stageBar.update(0, 0, 0, 0);
            else stageBar.update(s.detectNs, s.cropNs, s.padNs, s.identityNs);
        }
        if (latencyChart != null) {
            latencyChart.update(metrics.recentLatenciesMs(30));
        }
        String stages = s == null ? "等待分析帧" : String.format(Locale.CHINA,
                "检测 %s  ·  裁剪 %s\n活体 %s  ·  识别 %s\n帧 #%d  ·  排队 %.1f ms%s",
                duration(s.detectNs), duration(s.cropNs), duration(s.padNs), duration(s.identityNs),
                s.id, Metrics.ms(Math.max(0, s.started - s.queued)),
                s.rawLive < 0 ? "" : String.format(Locale.CHINA, "\n活体分数 %.2f  ·  平滑 %.2f", s.rawLive, s.stableLive));
        String remote = config.remote() ? String.format(Locale.CHINA,
                "推理 PID %d  ·  face-pad TID %d\n%s  ·  请求 %d  ·  失败 %d\nIPC 往返 %s  ·  PSS %s\n最近 IPC 事件：\n%s",
                pad.pid, pad.tid, pad.status, pad.requests(), pad.failures(),
                duration(pad.lastRtt()), pss(pad.pss), pad.recentEvents())
                : "活体模型由主进程的 face-ai 执行\n最近 IPC 事件：\n" + pad.recentEvents();
        setText(timingText, stages + "\n" + metrics.recent());
        setText(processText, String.format(Locale.CHINA,
                "主进程 PID %d  ·  UI TID %d\nface-camera TID %d  ·  face-ai TID %d\n%s",
                Process.myPid(), Process.myTid(), pipeline.cameraTid, pipeline.aiTid, remote));
        String poolInfo = "face-camera(1) · face-ai(1, 队列12) · ORT(" + config.threads() + "线程)"
                + (config.remote() ? " · face-pad(1)" : "");
        setText(queueText, String.format(Locale.CHINA,
                "信号量许可 %d/%d  ·  在途 %d\n已处理 %d  ·  丢帧 %d  ·  错误 %d\n工作线程 %s\n线程池：%s",
                permits, config.capacity(), config.capacity() - permits, metrics.processed.get(),
                metrics.dropped.get(), metrics.errors.get(), pipeline.task, poolInfo));
        setText(resourceText, String.format(Locale.CHINA,
                "主进程 CPU %.1f%%（单核为 100%%）\n主进程 PSS %s  ·  窗口慢帧 %d/%d",
                cpuPercent, pss(pssKb), lateFrames, windowFrames));
        String[] values = {config.remote() ? "双进程" : "单进程", config.threads() + " 线程",
                String.valueOf(config.capacity()), config.int8() ? "INT8" : "FP32"};
        for (int i = 0; i < values.length; i++) {
            setText(configButtons[i], CONFIG_NAMES[i] + "\n" + values[i]);
        }
        crashButton.setEnabled(config.remote() && pad.isConnected());
    }

    private static String duration(long ns) {
        return ns == 0 ? "—" : String.format(Locale.CHINA, "%.1f ms", Metrics.ms(ns));
    }

    private static String pss(int kb) {
        return kb == 0 ? "—" : String.format(Locale.CHINA, "%.1f MiB", kb / 1024.0);
    }

    private void exportMetrics() {
        exportSnapshot = metrics.snapshot();
        if (exportSnapshot.isEmpty()) {
            toast("暂无可导出的帧记录");
            return;
        }
        saveCsv.launch("face-lab-" + System.currentTimeMillis() + ".csv");
    }

    private void writeCsv(Uri target) {
        List<Metrics.Sample> rows = exportSnapshot;
        exportSnapshot = null;
        if (target == null) return;
        if (rows == null || rows.isEmpty()) {
            toast("导出快照已丢失，请重新导出");
            return;
        }
        disk.execute(() -> {
            try (OutputStream stream = getContentResolver().openOutputStream(target, "wt")) {
                if (stream == null) throw new IllegalStateException("无法打开目标文件");
                try (BufferedWriter writer = new BufferedWriter(new OutputStreamWriter(stream, StandardCharsets.UTF_8))) {
                    writer.write(Metrics.HEADER);
                    for (Metrics.Sample row : rows) writer.write(row.csv());
                }
                main.post(() -> { if (!isDestroyed()) toast("已导出 " + rows.size() + " 条帧记录"); });
            } catch (Exception error) {
                main.post(() -> { if (!isDestroyed()) toast("导出失败 · " + readable(error)); });
            }
        });
    }

    private void showTopRightMenu() {
        if (menuPopup != null && menuPopup.isShowing()) {
            menuPopup.dismiss();
            return;
        }
        LinearLayout menuCard = column();
        GradientDrawable bg = shape(0xf5191d30, 16);
        bg.setStroke(dp(1), BORDER);
        menuCard.setBackground(bg);
        menuCard.setPadding(dp(8), dp(8), dp(8), dp(8));

        boolean onDashboard = dashboard.isShown();
        int templateCount = identities.count(config.int8());

        addMenuItem(menuCard,
                enrollment == null ? "注册人脸" : "取消当前采集",
                enrollment == null ? "活体通过后定格照片并确认注册" : "中止等待采集状态",
                enrollment == null ? MINT : WARNING,
                this::promptEnrollment);
        addMenuDivider(menuCard);
        addMenuItem(menuCard,
                "本机模板管理（" + templateCount + "）",
                "查看、删除或清空本地人脸模板",
                TEXT,
                this::manageTemplates);
        addMenuDivider(menuCard);
        addMenuItem(menuCard,
                onDashboard ? "返回人脸识别" : "系统状态与实验面板",
                onDashboard ? "回到前置摄像头实时预览页" : "进程 PID、IPC 时延、信号量与导出",
                ACCENT,
                () -> showDashboard(!onDashboard));
        addMenuDivider(menuCard);
        addMenuItem(menuCard,
                "快捷实验配置",
                (config.remote() ? "双进程" : "单进程") + " · " + config.threads() + " 线程 · 在途 "
                        + config.capacity() + " · " + (config.int8() ? "INT8" : "FP32"),
                TEXT,
                this::openQuickConfigMenu);
        addMenuDivider(menuCard);
        addMenuItem(menuCard,
                "返回欢迎确认页",
                "重新展示启动确认与隐私说明界面",
                MUTED,
                this::returnToWelcome);

        PopupWindow popup = new PopupWindow(menuCard, dp(248), ViewGroup.LayoutParams.WRAP_CONTENT, true);
        popup.setBackgroundDrawable(new ColorDrawable(0x00000000));
        popup.setOutsideTouchable(true);
        popup.setElevation(dp(12));
        popup.setOnDismissListener(() -> {
            if (menuPopup == popup) menuPopup = null;
            updateBackHandler();
        });
        menuPopup = popup;
        updateBackHandler();
        popup.showAsDropDown(menuButton, menuButton.getWidth() - dp(248), dp(8));
    }

    private void addMenuItem(LinearLayout parent, String title, String subtitle, int titleColor, Runnable action) {
        LinearLayout item = column();
        item.setPadding(dp(12), dp(10), dp(12), dp(10));
        GradientDrawable normal = shape(0x00000000, 10);
        item.setBackground(new RippleDrawable(ColorStateList.valueOf(0x287c9bff), normal, shape(0xffffffff, 10)));
        TextView titleView = label(title, 14, titleColor, true);
        TextView subView = label(subtitle, 11.5f, MUTED, false);
        item.addView(titleView, new LinearLayout.LayoutParams(-1, -2));
        addWithMargin(item, subView, 2, 0);
        item.setOnClickListener(v -> {
            if (menuPopup != null) menuPopup.dismiss();
            action.run();
        });
        parent.addView(item, new LinearLayout.LayoutParams(-1, -2));
    }

    private void addMenuDivider(LinearLayout parent) {
        View divider = new View(this);
        divider.setBackgroundColor(0x552b314d);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, dp(1));
        lp.setMargins(dp(10), dp(2), dp(10), dp(2));
        parent.addView(divider, lp);
    }

    private void buildUi() {
        boolean landscape = getResources().getConfiguration().orientation == Configuration.ORIENTATION_LANDSCAPE;
        FrameLayout rootContainer = new FrameLayout(this);
        rootContainer.setBackgroundColor(BACKGROUND);

        welcomeView = buildWelcomeView();
        rootContainer.addView(welcomeView, new FrameLayout.LayoutParams(-1, -1));

        mainShell = column();
        GradientDrawable mainBg = new GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM,
                new int[]{0xff0d0f1a, 0xff111528, 0xff0d0f1a});
        mainShell.setBackground(mainBg);
        int spacing = dp(16);
        ViewCompat.setOnApplyWindowInsetsListener(mainShell, (view, insets) -> {
            Insets bars = insets.getInsets(WindowInsetsCompat.Type.systemBars() | WindowInsetsCompat.Type.displayCutout());
            view.setPadding(bars.left + spacing, bars.top, bars.right + spacing, bars.bottom + dp(10));
            return insets;
        });

        LinearLayout header = new LinearLayout(this);
        header.setGravity(Gravity.CENTER_VERTICAL);
        header.setPadding(0, dp(10), 0, dp(10));

        LinearLayout titleCol = column();
        pageTitle = label("眸界智识", 22, TEXT, true);
        ViewCompat.setAccessibilityHeading(pageTitle, true);
        titleCol.addView(pageTitle, new LinearLayout.LayoutParams(-2, -2));

        LinearLayout subBadges = new LinearLayout(this);
        subBadges.setGravity(Gravity.CENTER_VERTICAL);
        TextView offlineTag = pill("离线端侧推理", MINT, 0xff112e2a);
        subBadges.addView(offlineTag);
        modeBadge = pill("双进程 · FP32 · 2T", ACCENT, 0xff1c2442);
        LinearLayout.LayoutParams modeLp = new LinearLayout.LayoutParams(-2, -2);
        modeLp.setMarginStart(dp(6));
        subBadges.addView(modeBadge, modeLp);
        addWithMargin(titleCol, subBadges, 4, 0);

        header.addView(titleCol, new LinearLayout.LayoutParams(0, -2, 1));

        menuButton = compactMenuButton();
        header.addView(menuButton, new LinearLayout.LayoutParams(-2, -2));
        mainShell.addView(header, new LinearLayout.LayoutParams(-1, -2));

        FrameLayout pages = new FrameLayout(this);
        mainShell.addView(pages, new LinearLayout.LayoutParams(-1, 0, 1));
        home = buildHome(landscape);
        pages.addView(home, new FrameLayout.LayoutParams(-1, -1));
        dashboard = buildDashboard();
        pages.addView(dashboard, new FrameLayout.LayoutParams(-1, -1));

        rootContainer.addView(mainShell, new FrameLayout.LayoutParams(-1, -1));
        setContentView(rootContainer);
        ViewCompat.requestApplyInsets(mainShell);
    }

    private ScrollView buildWelcomeView() {
        LinearLayout page = column();
        page.setGravity(Gravity.CENTER);
        int padH = dp(22);
        GradientDrawable bg = new GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM,
                new int[]{0xff0a0c16, 0xff141a33, 0xff0d0f1a});
        page.setBackground(bg);
        ViewCompat.setOnApplyWindowInsetsListener(page, (view, insets) -> {
            Insets bars = insets.getInsets(WindowInsetsCompat.Type.systemBars() | WindowInsetsCompat.Type.displayCutout());
            view.setPadding(bars.left + padH, bars.top + dp(16), bars.right + padH, bars.bottom + dp(20));
            return insets;
        });

        LinearLayout heroCard = column();
        heroCard.setGravity(Gravity.CENTER_HORIZONTAL);
        heroCard.setPadding(dp(20), dp(24), dp(20), dp(22));
        GradientDrawable cardBg = shape(0xe6151a2e, 24);
        cardBg.setStroke(dp(1), 0xaa303a60);
        heroCard.setBackground(cardBg);

        FrameLayout iconBadge = new FrameLayout(this);
        GradientDrawable iconBg = shape(0xff1c2444, 22);
        iconBg.setStroke(dp(1.2f), 0x887c9bff);
        iconBadge.setBackground(iconBg);
        iconBadge.setPadding(dp(10), dp(10), dp(10), dp(10));
        ImageView icon = new ImageView(this);
        icon.setImageResource(R.drawable.ic_launcher);
        iconBadge.addView(icon, new FrameLayout.LayoutParams(dp(56), dp(56)));
        heroCard.addView(iconBadge, new LinearLayout.LayoutParams(-2, -2));

        TextView appTitle = label("眸界智识", 28, TEXT, true);
        appTitle.setGravity(Gravity.CENTER);
        addWithMargin(heroCard, appTitle, 16, 0);

        TextView subtitle = label("AURA FACE · 轻量化端侧生物特征识别", 13, ACCENT, true);
        subtitle.setGravity(Gravity.CENTER);
        addWithMargin(heroCard, subtitle, 4, 0);

        LinearLayout tagsRow = new LinearLayout(this);
        tagsRow.setGravity(Gravity.CENTER);
        TextView t1 = pill("离线推理", MINT, 0xff112e2a);
        TextView t2 = pill("活体防伪", ACCENT, 0xff1c2442);
        TextView t3 = pill("双进程隔离", AMBER, 0xff2f2514);
        tagsRow.addView(t1);
        LinearLayout.LayoutParams lp2 = new LinearLayout.LayoutParams(-2, -2);
        lp2.setMarginStart(dp(6));
        tagsRow.addView(t2, lp2);
        LinearLayout.LayoutParams lp3 = new LinearLayout.LayoutParams(-2, -2);
        lp3.setMarginStart(dp(6));
        tagsRow.addView(t3, lp3);
        addWithMargin(heroCard, tagsRow, 14, 0);

        LinearLayout noticeCard = column();
        noticeCard.setPadding(dp(14), dp(12), dp(14), dp(12));
        GradientDrawable noticeBg = shape(PANEL_ALT, 16);
        noticeBg.setStroke(dp(1), BORDER);
        noticeCard.setBackground(noticeBg);
        TextView noticeTitle = label("启动确认与隐私承诺", 14, TEXT, true);
        noticeCard.addView(noticeTitle, new LinearLayout.LayoutParams(-1, -2));
        TextView noticeBody = label(
                "• 全流程在手机端侧离线运行，不向云端上传任何图像或人脸数据。\n"
                + "• 仅在您确认进入后调用前置摄像头进行实时检测、活体防伪与身份识别。\n"
                + "• 注册人脸时将先定格照片由您二次确认，本机仅保存特征向量，可随时删除。",
                12.5f, MUTED, false);
        noticeBody.setLineSpacing(dp(4), 1f);
        addWithMargin(noticeCard, noticeBody, 6, 0);
        addWithMargin(heroCard, noticeCard, 18, 0);

        Button enterBtn = gradientPrimaryButton("同意并进入人脸识别", this::enterRecognition);
        addWithMargin(heroCard, enterBtn, 18, 0);

        Button exitBtn = button("暂不确认，退出软件", this::finishAffinity, false);
        addWithMargin(heroCard, exitBtn, 10, 0);

        page.addView(heroCard, new LinearLayout.LayoutParams(-1, -2));
        ScrollView scroll = scroll(page);
        scroll.setBackgroundColor(BACKGROUND);
        return scroll;
    }

    private View buildHome(boolean landscape) {
        LinearLayout body = column();
        body.setOrientation(landscape ? LinearLayout.HORIZONTAL : LinearLayout.VERTICAL);

        FrameLayout stage = new FrameLayout(this);
        GradientDrawable stageBg = shape(0xff131626, 22);
        stageBg.setStroke(dp(1), BORDER);
        stage.setBackground(stageBg);
        stage.setClipToOutline(true);
        LinearLayout.LayoutParams stageSize = landscape
                ? new LinearLayout.LayoutParams(0, -1, 1) : new LinearLayout.LayoutParams(-1, 0, 1);
        body.addView(stage, stageSize);

        preview = new PreviewView(this);
        preview.setScaleType(PreviewView.ScaleType.FILL_CENTER);
        preview.setImplementationMode(PreviewView.ImplementationMode.COMPATIBLE);
        preview.addOnLayoutChangeListener((v, left, top, right, bottom, oldLeft, oldTop, oldRight, oldBottom) -> {
            if (enteredApp && foreground && right > left && bottom > top
                    && (analysis == null || right - left != boundWidth || bottom - top != boundHeight)) {
                preview.post(this::bindCamera);
            }
        });
        stage.addView(preview, new FrameLayout.LayoutParams(-1, -1));

        overlay = new FaceOverlay(this, preview);
        stage.addView(overlay, new FrameLayout.LayoutParams(-1, -1));

        LinearLayout topHud = new LinearLayout(this);
        topHud.setGravity(Gravity.CENTER_VERTICAL);
        topHud.setPadding(dp(12), dp(12), dp(12), 0);
        liveBadge = pill("前置活体门控", TEXT, 0xb30d0f1a);
        topHud.addView(liveBadge);
        View spacer = new View(this);
        topHud.addView(spacer, new LinearLayout.LayoutParams(0, 1, 1));
        latencyBadge = pill("待机中", ACCENT, 0xb30d0f1a);
        topHud.addView(latencyBadge);
        stage.addView(topHud, new FrameLayout.LayoutParams(-1, -2, Gravity.TOP));

        enrollBanner = new LinearLayout(this);
        enrollBanner.setGravity(Gravity.CENTER_VERTICAL);
        enrollBanner.setPadding(dp(12), dp(8), dp(10), dp(8));
        GradientDrawable bannerBg = shape(0xe617243d, 14);
        bannerBg.setStroke(dp(1), ACCENT);
        enrollBanner.setBackground(bannerBg);
        enrollBannerText = label("正在采集 · 请正视镜头", 12.5f, TEXT, true);
        enrollBannerText.setSingleLine(true);
        enrollBannerText.setEllipsize(TextUtils.TruncateAt.END);
        enrollBanner.addView(enrollBannerText, new LinearLayout.LayoutParams(0, -2, 1));
        TextView cancelChip = pill("取消", WARNING, 0xff3b1b22);
        cancelChip.setOnClickListener(v -> {
            clearEnrollment();
            toast("已取消人脸采集");
        });
        LinearLayout.LayoutParams cancelLp = new LinearLayout.LayoutParams(-2, -2);
        cancelLp.setMarginStart(dp(8));
        enrollBanner.addView(cancelChip, cancelLp);
        enrollBanner.setVisibility(View.GONE);
        FrameLayout.LayoutParams bannerLp = new FrameLayout.LayoutParams(-1, -2, Gravity.BOTTOM);
        bannerLp.setMargins(dp(12), 0, dp(12), dp(12));
        stage.addView(enrollBanner, bannerLp);

        LinearLayout statusPanel = column();
        LinearLayout card = card();
        LinearLayout resultLine = new LinearLayout(this);
        resultLine.setGravity(Gravity.CENTER_VERTICAL);
        statusDot = new View(this);
        statusDot.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        statusDot.setBackground(shape(MUTED, 5));
        LinearLayout.LayoutParams dotSize = new LinearLayout.LayoutParams(dp(10), dp(10));
        dotSize.setMarginEnd(dp(10));
        resultLine.addView(statusDot, dotSize);
        outcome = label("等待摄像头", 18, MUTED, true);
        outcome.setSingleLine(true);
        outcome.setEllipsize(TextUtils.TruncateAt.END);
        resultLine.addView(outcome, new LinearLayout.LayoutParams(0, -2, 1));
        card.addView(resultLine, new LinearLayout.LayoutParams(-1, -2));

        detail = label("相机就绪后会自动开始检测与识别", 13, MUTED, false);
        detail.setLines(2);
        detail.setEllipsize(TextUtils.TruncateAt.END);
        addWithMargin(card, detail, 6, 0);
        statusPanel.addView(card, new LinearLayout.LayoutParams(-1, -2));

        permissionButton = gradientPrimaryButton("授权相机", this::askPermission);
        permissionButton.setVisibility(View.GONE);
        addWithMargin(statusPanel, permissionButton, 10, 0);

        if (landscape) {
            LinearLayout.LayoutParams rightSize = new LinearLayout.LayoutParams(0, -1, .75f);
            rightSize.setMarginStart(dp(12));
            body.addView(statusPanel, rightSize);
            return body;
        }
        addWithMargin(body, statusPanel, 12, 0);
        return body;
    }

    private ScrollView buildDashboard() {
        LinearLayout board = column();
        LinearLayout settings = card();
        heading(settings, "实验配置");
        for (int i = 0; i < configButtons.length; i++) {
            final int field = i;
            configButtons[i] = button(CONFIG_NAMES[i], () -> configure(field), false);
        }
        addWithMargin(settings, row(configButtons[0], configButtons[1]), 9, 8);
        settings.addView(row(configButtons[2], configButtons[3]), new LinearLayout.LayoutParams(-1, -2));
        board.addView(settings, new LinearLayout.LayoutParams(-1, -2));

        LinearLayout records = card();
        heading(records, "实验记录");
        addWithMargin(records, row(button("导出 CSV", this::exportMetrics, true),
                button("新建记录", this::confirmNewRecording, false)), 9, 0);
        addWithMargin(board, records, 10, 0);

        LinearLayout timingCard = card();
        heading(timingCard, "帧率与分阶段耗时");
        stageBar = new StageBarView(this);
        addWithMargin(timingCard, stageBar, 8, 2);
        LinearLayout legendRow = new LinearLayout(this);
        legendRow.setGravity(Gravity.CENTER_VERTICAL);
        addLegendDot(legendRow, ACCENT, "检测");
        addLegendDot(legendRow, CYAN, "裁剪");
        addLegendDot(legendRow, MINT, "活体");
        addLegendDot(legendRow, AMBER, "识别");
        addWithMargin(timingCard, legendRow, 4, 4);
        latencyChart = new LatencySparklineView(this);
        addWithMargin(timingCard, latencyChart, 4, 6);
        timingText = label("等待数据", 13, MUTED, false);
        timingText.setLineSpacing(dp(3), 1f);
        addWithMargin(timingCard, timingText, 4, 0);
        addWithMargin(board, timingCard, 10, 0);

        processText = metricCard(board, "进程与 Binder IPC");
        queueText = metricCard(board, "Semaphore 与队列");
        resourceText = metricCard(board, "资源占用与慢帧");
        crashButton = button("终止推理进程（模拟异常重连）", () -> {
            pad.crashForExperiment();
            toast("已触发推理进程终止，观察断连提示与自动重连");
            main.postDelayed(this::updateDashboard, 200);
        }, false);
        addWithMargin(board, crashButton, 10, 12);

        ScrollView page = scroll(board);
        page.setBackgroundColor(BACKGROUND);
        page.setClickable(true);
        return page;
    }

    private void addLegendDot(LinearLayout row, int color, String text) {
        View dot = new View(this);
        dot.setBackground(shape(color, 4));
        LinearLayout.LayoutParams dotLp = new LinearLayout.LayoutParams(dp(8), dp(8));
        dotLp.setMarginEnd(dp(4));
        row.addView(dot, dotLp);
        TextView tv = label(text, 11, MUTED, false);
        LinearLayout.LayoutParams tvLp = new LinearLayout.LayoutParams(-2, -2);
        tvLp.setMarginEnd(dp(12));
        row.addView(tv, tvLp);
    }

    private void confirmNewRecording() {
        new AlertDialog.Builder(this).setTitle("开始新一轮记录？")
                .setMessage("当前帧记录会清空。需要保留时，请先导出 CSV。")
                .setNegativeButton("取消", null)
                .setPositiveButton("开始", (dialog, which) -> {
                    metrics = new Metrics();
                    lateFrames = windowFrames = 0;
                    pipeline.start(config, metrics);
                    updateDashboard();
                    toast("已开始新一轮记录");
                }).show();
    }

    private void askPermission() {
        if (askedCameraPermission && !shouldShowRequestPermissionRationale(Manifest.permission.CAMERA)) {
            startActivity(new Intent(android.provider.Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                    Uri.fromParts("package", getPackageName(), null)));
        } else {
            requestCameraPermission();
        }
    }

    private Button compactMenuButton() {
        Button btn = new Button(this);
        btn.setText("功能 ▾");
        btn.setTextSize(13.5f);
        btn.setAllCaps(false);
        btn.setTextColor(TEXT);
        btn.setTypeface(Typeface.DEFAULT, Typeface.BOLD);
        btn.setPadding(dp(14), dp(8), dp(14), dp(8));
        btn.setMinimumHeight(dp(40));
        btn.setMinHeight(dp(40));
        btn.setMinimumWidth(0);
        btn.setMinWidth(0);
        btn.setStateListAnimator(null);
        GradientDrawable fill = shape(PANEL_ALT, 999);
        fill.setStroke(dp(1), BORDER);
        btn.setBackground(new RippleDrawable(ColorStateList.valueOf(0x337c9bff), fill, null));
        btn.setOnClickListener(v -> showTopRightMenu());
        return btn;
    }

    private Button gradientPrimaryButton(String value, Runnable action) {
        Button button = new Button(this);
        button.setText(value);
        button.setTextSize(15);
        button.setAllCaps(false);
        button.setGravity(Gravity.CENTER);
        button.setTypeface(Typeface.DEFAULT, Typeface.BOLD);
        button.setTextColor(TEXT);
        button.setMinimumHeight(dp(50));
        button.setMinHeight(dp(50));
        button.setPadding(dp(14), dp(10), dp(14), dp(10));
        button.setStateListAnimator(null);
        GradientDrawable grad = new GradientDrawable(GradientDrawable.Orientation.LEFT_RIGHT,
                new int[]{ACCENT_DEEP, ACCENT});
        grad.setCornerRadius(dp(14));
        button.setBackground(new RippleDrawable(ColorStateList.valueOf(0x33ffffff), grad, null));
        button.setOnClickListener(v -> action.run());
        return button;
    }

    private TextView pill(String text, int fg, int bg) {
        TextView view = label(text, 11.5f, fg, true);
        view.setPadding(dp(9), dp(4), dp(9), dp(4));
        view.setBackground(shape(bg, 999));
        return view;
    }

    private LinearLayout column() {
        LinearLayout view = new LinearLayout(this);
        view.setOrientation(LinearLayout.VERTICAL);
        return view;
    }

    private LinearLayout row(Button... buttons) {
        LinearLayout result = new LinearLayout(this);
        result.setGravity(Gravity.CENTER_VERTICAL);
        for (int i = 0; i < buttons.length; i++) {
            LinearLayout.LayoutParams size = new LinearLayout.LayoutParams(0, -2, 1);
            if (i > 0) size.setMarginStart(dp(8));
            result.addView(buttons[i], size);
        }
        return result;
    }

    private ScrollView scroll(View contents) {
        ScrollView scroll = new ScrollView(this);
        scroll.setFillViewport(true);
        scroll.setVerticalScrollBarEnabled(false);
        scroll.addView(contents, new ScrollView.LayoutParams(-1, -2));
        return scroll;
    }

    private LinearLayout card() {
        LinearLayout card = column();
        card.setPadding(dp(14), dp(12), dp(14), dp(12));
        GradientDrawable background = shape(PANEL, 18);
        background.setStroke(dp(1), BORDER);
        card.setBackground(background);
        return card;
    }

    private void heading(LinearLayout card, String title) {
        TextView heading = label(title, 15.5f, TEXT, true);
        ViewCompat.setAccessibilityHeading(heading, true);
        card.addView(heading, new LinearLayout.LayoutParams(-1, -2));
    }

    private TextView metricCard(LinearLayout board, String title) {
        LinearLayout card = card();
        heading(card, title);
        TextView body = label("等待数据", 13, MUTED, false);
        body.setLineSpacing(dp(3), 1f);
        addWithMargin(card, body, 6, 0);
        addWithMargin(board, card, 10, 0);
        return body;
    }

    private void addWithMargin(LinearLayout column, View view, int top, int bottom) {
        LinearLayout.LayoutParams size = new LinearLayout.LayoutParams(-1, -2);
        size.setMargins(0, dp(top), 0, dp(bottom));
        column.addView(view, size);
    }

    private TextView label(String value, float size, int color, boolean bold) {
        TextView view = new TextView(this);
        view.setText(value);
        view.setTextColor(color);
        view.setTextSize(size);
        if (bold) view.setTypeface(Typeface.DEFAULT, Typeface.BOLD);
        return view;
    }

    private Button button(String value, Runnable action, boolean primary) {
        Button button = new Button(this);
        button.setText(value);
        button.setTextSize(14);
        button.setAllCaps(false);
        button.setGravity(Gravity.CENTER);
        button.setTypeface(Typeface.DEFAULT, Typeface.BOLD);
        button.setTextColor(new ColorStateList(DISABLED_STATES, new int[]{0xff6e7694, primary ? BACKGROUND : TEXT}));
        button.setMinimumHeight(dp(48));
        button.setMinHeight(dp(48));
        button.setMinimumWidth(0);
        button.setMinWidth(0);
        button.setPadding(dp(10), dp(8), dp(10), dp(8));
        button.setStateListAnimator(null);
        StateListDrawable fill = new StateListDrawable();
        fill.addState(DISABLED_STATES[0], shape(0xff191d2e, 14));
        GradientDrawable enabledBg = shape(primary ? ACCENT : PANEL_ALT, 14);
        if (!primary) enabledBg.setStroke(dp(1), BORDER);
        fill.addState(DISABLED_STATES[1], enabledBg);
        button.setBackground(new RippleDrawable(ColorStateList.valueOf(0x287c9bff), fill, null));
        button.setOnClickListener(view -> action.run());
        return button;
    }

    private static void setText(TextView view, String text) {
        if (!TextUtils.equals(view.getText(), text)) view.setText(text);
    }

    private GradientDrawable shape(int color, float radius) {
        GradientDrawable drawable = new GradientDrawable();
        drawable.setColor(color);
        drawable.setCornerRadius(dp(radius));
        return drawable;
    }

    private int dp(float size) { return Math.round(size * getResources().getDisplayMetrics().density); }
    private void toast(String text) { Toast.makeText(this, text, Toast.LENGTH_SHORT).show(); }
    private static String readable(Throwable error) {
        Log.w("FaceLab", "设备操作失败", error);
        return error.getMessage() == null ? error.getClass().getSimpleName() : error.getMessage();
    }

    private static final class StageBarView extends View {
        private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final RectF seg = new RectF();
        private long d, c, p, i;

        StageBarView(MainActivity context) {
            super(context);
            setMinimumHeight(context.dp(10));
        }

        void update(long detectNs, long cropNs, long padNs, long identityNs) {
            if (d == detectNs && c == cropNs && p == padNs && i == identityNs) return;
            d = Math.max(0, detectNs);
            c = Math.max(0, cropNs);
            p = Math.max(0, padNs);
            i = Math.max(0, identityNs);
            invalidate();
        }

        @Override protected void onMeasure(int widthMeasureSpec, int heightMeasureSpec) {
            int h = Math.round(10 * getResources().getDisplayMetrics().density);
            setMeasuredDimension(getDefaultSize(getSuggestedMinimumWidth(), widthMeasureSpec), h);
        }

        @Override protected void onDraw(Canvas canvas) {
            super.onDraw(canvas);
            float w = getWidth();
            float h = getHeight();
            float r = h / 2f;
            paint.setColor(PANEL_ALT);
            seg.set(0, 0, w, h);
            canvas.drawRoundRect(seg, r, r, paint);
            long total = d + c + p + i;
            if (total <= 0) return;
            long[] vals = {d, c, p, i};
            int[] cols = {ACCENT, CYAN, MINT, AMBER};
            float x = 0;
            for (int idx = 0; idx < vals.length; idx++) {
                if (vals[idx] <= 0) continue;
                float sw = w * vals[idx] / (float) total;
                paint.setColor(cols[idx]);
                seg.set(x, 0, Math.min(w, x + Math.max(2f, sw)), h);
                canvas.drawRoundRect(seg, r, r, paint);
                x += sw;
            }
        }
    }

    private static final class LatencySparklineView extends View {
        private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Path linePath = new Path();
        private final Path areaPath = new Path();
        private final RectF box = new RectF();
        private float[] values = new float[0];

        LatencySparklineView(MainActivity context) {
            super(context);
            setMinimumHeight(context.dp(56));
        }

        void update(float[] next) {
            this.values = next == null ? new float[0] : next;
            invalidate();
        }

        @Override protected void onMeasure(int widthMeasureSpec, int heightMeasureSpec) {
            int h = Math.round(56 * getResources().getDisplayMetrics().density);
            setMeasuredDimension(getDefaultSize(getSuggestedMinimumWidth(), widthMeasureSpec), h);
        }

        @Override protected void onDraw(Canvas canvas) {
            super.onDraw(canvas);
            float dp = getResources().getDisplayMetrics().density;
            float w = getWidth();
            float h = getHeight();
            if (w <= 0 || h <= 0) return;

            box.set(0, 0, w, h);
            paint.setStyle(Paint.Style.FILL);
            paint.setColor(PANEL_ALT);
            canvas.drawRoundRect(box, 10 * dp, 10 * dp, paint);
            paint.setStyle(Paint.Style.STROKE);
            paint.setStrokeWidth(dp);
            paint.setColor(BORDER);
            canvas.drawRoundRect(box, 10 * dp, 10 * dp, paint);

            if (values.length == 0) {
                paint.setStyle(Paint.Style.FILL);
                paint.setColor(MUTED);
                paint.setTextSize(11 * dp);
                canvas.drawText("端到端延迟趋势 · 等待有效帧...", 10 * dp, h / 2f + 4 * dp, paint);
                return;
            }

            float min = values[0], max = values[0];
            for (float v : values) {
                if (v < min) min = v;
                if (v > max) max = v;
            }
            float span = Math.max(10f, max - min);
            float padX = 10 * dp;
            float padTop = 18 * dp;
            float padBottom = 8 * dp;
            float plotW = Math.max(1f, w - padX * 2f);
            float plotH = Math.max(1f, h - padTop - padBottom);

            paint.setStyle(Paint.Style.STROKE);
            paint.setStrokeWidth(0.8f * dp);
            paint.setColor(0x442b314d);
            float midY = padTop + plotH / 2f;
            canvas.drawLine(padX, midY, w - padX, midY, paint);

            linePath.reset();
            areaPath.reset();
            float lastX = padX, lastY = padTop + plotH / 2f;
            for (int i = 0; i < values.length; i++) {
                float x = values.length == 1 ? w / 2f : padX + plotW * i / (values.length - 1f);
                float y = padTop + plotH * (1f - (values[i] - min) / span);
                if (i == 0) {
                    linePath.moveTo(x, y);
                    areaPath.moveTo(x, h - padBottom);
                    areaPath.lineTo(x, y);
                } else {
                    linePath.lineTo(x, y);
                    areaPath.lineTo(x, y);
                }
                lastX = x;
                lastY = y;
            }
            if (values.length > 1) {
                areaPath.lineTo(lastX, h - padBottom);
                areaPath.close();
                paint.setStyle(Paint.Style.FILL);
                paint.setColor(0x287c9bff);
                canvas.drawPath(areaPath, paint);
                paint.setStyle(Paint.Style.STROKE);
                paint.setStrokeWidth(1.8f * dp);
                paint.setColor(ACCENT);
                canvas.drawPath(linePath, paint);
            }

            paint.setStyle(Paint.Style.FILL);
            paint.setColor(MINT);
            canvas.drawCircle(lastX, lastY, 3 * dp, paint);

            paint.setColor(MUTED);
            paint.setTextSize(10.5f * dp);
            String caption = String.format(Locale.US, "近%d帧端到端 %.0f~%.0f ms", values.length, min, max);
            canvas.drawText(caption, padX, 13 * dp, paint);
        }
    }
}
