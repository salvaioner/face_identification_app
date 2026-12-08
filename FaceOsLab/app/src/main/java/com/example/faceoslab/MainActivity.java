package com.example.faceoslab;

import android.Manifest;
import android.app.AlertDialog;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.content.res.Configuration;
import android.content.res.ColorStateList;
import android.graphics.Typeface;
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
import android.view.Window;
import android.widget.Button;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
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
    private static final int BACKGROUND = 0xff11121b, PANEL = 0xff1c1d29, BORDER = 0xff343545;
    private static final int TEXT = 0xfff4f3fb, MUTED = 0xffb6b6cb, ACCENT = 0xffc7bcff;
    private static final int MINT = 0xff8ee5bf, WARNING = 0xffffb3a8;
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
    private PreviewView preview;
    private FaceOverlay overlay;
    private View home, statusDot;
    private ScrollView dashboard;
    private TextView pageTitle, outcome, detail, timingText, processText, queueText, resourceText;
    private Button homeTab, systemTab, permissionButton, crashButton, enrollButton;
    private final Button[] configButtons = new Button[CONFIG_NAMES.length];
    private OnBackPressedCallback returnToCamera;
    private ProcessCameraProvider camera;
    private ImageAnalysis analysis;
    private Preview cameraPreview;
    private LiveData<CameraState> cameraStates;
    private DisplayManager displays;
    private boolean foreground, cameraLoading;
    private Pipeline.Result latest;
    private Enrollment enrollment;
    private int cameraRotation = Surface.ROTATION_0;
    private int boundWidth, boundHeight;
    private long lastResourceTick, lastCpu, lastSampleUptime, lateFrames, windowFrames;
    private volatile int pssKb;
    private double cpuPercent;
    private List<Metrics.Sample> exportSnapshot;
    private boolean cameraProblem;

    private record Enrollment(String name, long request, long deadline) {}

    private final ActivityResultLauncher<String> cameraPermission =
            registerForActivityResult(new ActivityResultContracts.RequestPermission(), granted -> {
                permissionButton.setVisibility(granted ? View.GONE : View.VISIBLE);
                updateEnrollmentButton();
                if (granted) openCamera();
                else show("相机权限未授权", "点下方按钮重试，或在系统应用设置中授权。", WARNING);
            });
    private final ActivityResultLauncher<String> saveCsv =
            registerForActivityResult(new ActivityResultContracts.CreateDocument("text/csv"), this::writeCsv);

    private final DisplayManager.DisplayListener displayListener = new DisplayManager.DisplayListener() {
        @Override public void onDisplayAdded(int id) {}
        @Override public void onDisplayRemoved(int id) {}
        @Override public void onDisplayChanged(int id) {
            if (foreground && preview.getDisplay() != null
                    && preview.getDisplay().getDisplayId() == id
                    && cameraRotation != preview.getDisplay().getRotation()) bindCamera();
        }
    };

    private final Window.OnFrameMetricsAvailableListener frameMonitor = (window, frame, dropped) -> {
        long duration = frame.getMetric(FrameMetrics.TOTAL_DURATION);
        if (duration < 0) return;
        float hz = preview.getDisplay() == null ? 60 : preview.getDisplay().getRefreshRate();
        windowFrames++;
        if (duration > 1_000_000_000.0 / Math.max(1f, hz)) lateFrames++;
    };

    private final Runnable refresh = new Runnable() {
        @Override public void run() {
            if (!foreground) return;
            long now = SystemClock.elapsedRealtime();
            if (enrollment != null && SystemClock.elapsedRealtimeNanos() > enrollment.deadline()) {
                enrollment = null;
                updateEnrollmentButton();
                toast("注册超时，请保持单张真人脸在镜头内");
            }
            if (latest != null && SystemClock.elapsedRealtimeNanos() - latest.sample().callback > 1_800_000_000L) {
                latest = null;
                overlay.display(null);
                if (analysis != null && !cameraProblem) show("等待画面分析", "请面向前置摄像头", MUTED);
            }
            if (now - lastResourceTick >= 1500) {
                long uptime = SystemClock.uptimeMillis();
                long cpu = Process.getElapsedCpuTime();
                if (lastSampleUptime > 0) cpuPercent = (cpu - lastCpu) * 100.0 / Math.max(1, uptime - lastSampleUptime);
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
        if (saved != null) config = new Pipeline.Config(saved.getBoolean("remote", true),
                saved.getInt("threads", 2), saved.getInt("capacity", 1), saved.getBoolean("int8"));
        pad = new PadClient(this);
        identities = new IdentityStore(this);
        pipeline = new Pipeline(this, pad, identities, this::render);
        displays = getSystemService(DisplayManager.class);
        buildUi();
        returnToCamera = new OnBackPressedCallback(false) {
            @Override public void handleOnBackPressed() { showDashboard(false); }
        };
        getOnBackPressedDispatcher().addCallback(this, returnToCamera);
        getWindow().addOnFrameMetricsAvailableListener(frameMonitor, main);
        showDashboard(saved != null && saved.getBoolean("dashboard"));
        if (saved == null && !hasCameraPermission()) cameraPermission.launch(Manifest.permission.CAMERA);
    }

    @Override protected void onSaveInstanceState(Bundle out) {
        super.onSaveInstanceState(out);
        out.putBoolean("remote", config.remote());
        out.putBoolean("int8", config.int8());
        out.putInt("threads", config.threads());
        out.putInt("capacity", config.capacity());
        out.putBoolean("dashboard", dashboard.isShown());
    }

    @Override protected void onStart() {
        super.onStart();
        foreground = true;
        displays.registerDisplayListener(displayListener, main);
        pad.setEnabled(config.remote());
        pipeline.start(config, metrics);
        updateEnrollmentButton();
        if (hasCameraPermission()) openCamera();
        else {
            permissionButton.setVisibility(View.VISIBLE);
            show("需要相机权限", "用于前置摄像头预览和端侧分析。", MUTED);
        }
        refresh.run();
    }

    @Override protected void onStop() {
        foreground = false;
        main.removeCallbacks(refresh);
        displays.unregisterDisplayListener(displayListener);
        enrollment = null;
        updateEnrollmentButton();
        latest = null;
        overlay.display(null);
        pipeline.pause();
        if (analysis != null) analysis.clearAnalyzer();
        if (cameraStates != null) cameraStates.removeObservers(this);
        cameraStates = null;
        if (camera != null && cameraPreview != null && analysis != null) camera.unbind(cameraPreview, analysis);
        analysis = null;
        cameraPreview = null;
        cameraRotation = Surface.ROTATION_0;
        pad.setEnabled(false);
        super.onStop();
    }

    @Override protected void onDestroy() {
        getWindow().removeOnFrameMetricsAvailableListener(frameMonitor);
        pipeline.close();
        cameraThread.shutdown();
        disk.shutdown();
        super.onDestroy();
    }

    private boolean hasCameraPermission() {
        return checkSelfPermission(Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED;
    }

    private void openCamera() {
        if (!foreground || !hasCameraPermission()) return;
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
                if (foreground) preview.post(this::bindCamera);
            } catch (Exception error) {
                show("相机初始化失败", readable(error), WARNING);
            }
        }, ContextCompat.getMainExecutor(this));
    }

    private void bindCamera() {
        if (!foreground || camera == null || !hasCameraPermission()) return;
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
            show("正在打开前摄", "相机就绪后会自动开始识别", MUTED);
            cameraStates = camera.bindToLifecycle(this, CameraSelector.DEFAULT_FRONT_CAMERA, group)
                    .getCameraInfo().getCameraState();
            cameraStates.observe(this, state -> {
                        if (state.getError() != null && foreground) {
                            cameraProblem = true;
                            show("摄像头不可用", "CameraX 错误码 " + state.getError().getCode(), WARNING);
                        } else if (state.getType() == CameraState.Type.OPEN) cameraProblem = false;
                    });
        } catch (Exception error) {
            if (analysis != null) analysis.clearAnalyzer();
            analysis = null;
            cameraProblem = true;
            show("前置摄像头开启失败", readable(error), WARNING);
        }
    }

    private boolean render(Pipeline.Result result) {
        if (cameraProblem) return false;
        latest = result;
        overlay.display(result);
        Metrics.Sample sample = result.sample();
        String live = String.format(Locale.CHINA, "活体 %.2f", sample.stableLive);
        switch (sample.outcome) {
            case "matched" -> show(result.state(), live + similarity(sample), MINT);
            case "unknown" -> show("未知身份", live + (sample.similarity >= -1
                    ? similarity(sample) : "  ·  可注册至本机"), ACCENT);
            case "no_face" -> show("等待人脸", "请面向前置摄像头", MUTED);
            case "multiple_faces" -> show("画面中有多张脸", "请保持一人入镜", WARNING);
            case "stabilizing" -> show("正在确认活体", "请保持正脸片刻", ACCENT);
            case "attack" -> show("活体未通过", live + "  ·  请让真人正对镜头", WARNING);
            default -> show("暂时无法识别", result.state(), WARNING);
        }
        Enrollment pending = enrollment;
        if (pending != null && result.embedding() != null && sample.callback >= pending.request()
                && SystemClock.elapsedRealtimeNanos() <= pending.deadline()
                && SystemClock.elapsedRealtimeNanos() - sample.callback < 1_000_000_000L) {
            enrollment = null;
            updateEnrollmentButton();
            disk.execute(() -> {
                String message = identities.enroll(pending.name(), result.embedding(), sample.config.int8());
                main.post(() -> { if (!isDestroyed()) toast(message); });
            });
        }
        return true;
    }

    private String similarity(Metrics.Sample sample) {
        return String.format(Locale.CHINA, "  ·  相似度 %.3f", sample.similarity);
    }

    private void show(String title, String caption, int tint) {
        setText(outcome, title);
        setText(detail, caption);
        if (outcome.getCurrentTextColor() != tint) {
            outcome.setTextColor(tint);
            statusDot.setBackground(shape(tint, 4));
        }
    }

    private void promptEnrollment() {
        if (enrollment != null) {
            enrollment = null;
            updateEnrollmentButton();
            return;
        }
        EditText input = new EditText(this);
        input.setSingleLine(true);
        input.setHint("名称或实验编号");
        FrameLayout form = new FrameLayout(this);
        form.setPadding(dp(24), dp(4), dp(24), 0);
        form.addView(input, new FrameLayout.LayoutParams(-1, -2));
        AlertDialog dialog = new AlertDialog.Builder(this).setTitle("注册人脸")
                .setMessage("仅在本人同意后注册。应用会在本机保存人脸特征向量，可随时删除。")
                .setView(form).setNegativeButton("取消", null).setPositiveButton("同意并采集", null).create();
        dialog.setOnShowListener(ignored -> dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(view -> {
            String name = input.getText().toString().trim();
            if (name.isEmpty() || name.length() > 30 || name.chars().anyMatch(Character::isISOControl)) {
                input.setError("请输入 1 至 30 个有效字符");
                return;
            }
            long now = SystemClock.elapsedRealtimeNanos();
            enrollment = new Enrollment(name, now, now + 8_000_000_000L);
            updateEnrollmentButton();
            dialog.dismiss();
            toast("请面向前摄，正在采集通过活体检测的画面");
        }));
        dialog.show();
    }

    private void updateEnrollmentButton() {
        enrollButton.setEnabled(hasCameraPermission());
        setText(enrollButton, enrollment == null ? "注册人脸" : "取消采集");
    }

    private void manageTemplates() {
        boolean int8 = config.int8();
        String[] names = identities.names(int8).toArray(new String[0]);
        AlertDialog.Builder builder = new AlertDialog.Builder(this)
                .setTitle(int8 ? "INT8 本机模板" : "FP32 本机模板").setNegativeButton("关闭", null);
        if (names.length == 0) builder.setMessage("当前模型暂无已注册模板。");
        else builder.setItems(names, (dialog, index) -> {
            String name = names[index];
            new AlertDialog.Builder(this).setTitle("删除「" + name + "」？")
                    .setMessage("删除后需要重新注册才能匹配此模板。")
                    .setNegativeButton("取消", null).setPositiveButton("删除", (confirm, which) ->
                            disk.execute(() -> {
                                boolean removed = identities.delete(name, int8);
                                main.post(() -> { if (!isDestroyed()) toast(removed ? "模板已删除" : "删除失败"); });
                            })).show();
        });
        builder.show();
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
            enrollment = null;
            updateEnrollmentButton();
            overlay.display(null);
            pad.setEnabled(config.remote());
            pipeline.start(config, metrics);
            show("正在切换配置", "相机继续运行", MUTED);
            updateDashboard();
        }).setNegativeButton("取消", null).show();
    }

    private void showDashboard(boolean show) {
        // Keep the camera surface laid out while the opaque system page covers it.
        dashboard.setVisibility(show ? View.VISIBLE : View.GONE);
        home.setImportantForAccessibility(show ? View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
                : View.IMPORTANT_FOR_ACCESSIBILITY_AUTO);
        homeTab.setSelected(!show);
        systemTab.setSelected(show);
        pageTitle.setText(show ? "系统状态" : "端侧人脸");
        returnToCamera.setEnabled(show);
        if (show) updateDashboard();
    }

    private void updateDashboard() {
        int permits = pipeline.available();
        Metrics.Sample s = latest == null ? null : latest.sample();
        String stages = s == null ? "等待分析帧" : String.format(Locale.CHINA,
                "检测 %s  ·  裁剪 %s\n活体 %s  ·  识别 %s\n帧 #%d  ·  排队 %.1f ms%s",
                duration(s.detectNs), duration(s.cropNs), duration(s.padNs), duration(s.identityNs),
                s.id, Metrics.ms(Math.max(0, s.started - s.queued)),
                s.rawLive < 0 ? "" : String.format(Locale.CHINA, "\n活体分数 %.2f  ·  平滑 %.2f", s.rawLive, s.stableLive));
        String remote = config.remote() ? String.format(Locale.CHINA,
                "推理 PID %d  ·  face-pad TID %d\n%s  ·  请求 %d  ·  失败 %d\nIPC 往返 %s  ·  PSS %s",
                pad.pid, pad.tid, pad.status, pad.requests(), pad.failures(),
                duration(pad.lastRtt()), pss(pad.pss)) : "活体模型由主进程的 face-ai 执行";
        setText(timingText, stages + "\n" + metrics.recent());
        setText(processText, String.format(Locale.CHINA,
                "主进程 PID %d  ·  UI TID %d\nface-camera TID %d  ·  face-ai TID %d\n%s",
                Process.myPid(), Process.myTid(), pipeline.cameraTid, pipeline.aiTid, remote));
        setText(queueText, String.format(Locale.CHINA,
                "信号量许可 %d/%d  ·  在途 %d\n已处理 %d  ·  丢帧 %d  ·  错误 %d\n工作线程 %s",
                permits, config.capacity(), config.capacity() - permits, metrics.processed.get(),
                metrics.dropped.get(), metrics.errors.get(), pipeline.task));
        setText(resourceText, String.format(Locale.CHINA,
                "主进程 CPU %.1f%%（单核为 100%%）\nPSS %s  ·  窗口慢帧 %d/%d",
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

    private void buildUi() {
        boolean landscape = getResources().getConfiguration().orientation == Configuration.ORIENTATION_LANDSCAPE;
        LinearLayout root = column();
        root.setBackgroundColor(BACKGROUND);
        int spacing = dp(16);
        ViewCompat.setOnApplyWindowInsetsListener(root, (view, insets) -> {
            Insets bars = insets.getInsets(WindowInsetsCompat.Type.systemBars() | WindowInsetsCompat.Type.displayCutout());
            view.setPadding(bars.left + spacing, bars.top, bars.right + spacing, bars.bottom);
            return insets;
        });
        LinearLayout header = new LinearLayout(this);
        header.setGravity(Gravity.CENTER_VERTICAL);
        header.setPadding(0, dp(8), 0, dp(10));
        pageTitle = label("端侧人脸", 23, TEXT, true);
        ViewCompat.setAccessibilityHeading(pageTitle, true);
        header.addView(pageTitle, new LinearLayout.LayoutParams(0, -2, 1));
        TextView offline = label("离线运行", 12, ACCENT, true);
        offline.setPadding(dp(10), dp(5), dp(10), dp(5));
        offline.setBackground(shape(0xff29243e, 999));
        header.addView(offline);
        root.addView(header, new LinearLayout.LayoutParams(-1, -2));

        FrameLayout pages = new FrameLayout(this);
        root.addView(pages, new LinearLayout.LayoutParams(-1, 0, 1));
        home = buildHome(landscape);
        pages.addView(home, new FrameLayout.LayoutParams(-1, -1));
        dashboard = buildDashboard();
        pages.addView(dashboard, new FrameLayout.LayoutParams(-1, -1));
        LinearLayout navigation = row(homeTab = tab("识别", () -> showDashboard(false)),
                systemTab = tab("系统", () -> showDashboard(true)));
        navigation.setPadding(dp(4), dp(4), dp(4), dp(4));
        navigation.setBackground(shape(PANEL, 18));
        addWithMargin(root, navigation, 8, 8);
        setContentView(root);
        ViewCompat.requestApplyInsets(root);
    }

    private View buildHome(boolean landscape) {
        LinearLayout body = column();
        body.setOrientation(landscape ? LinearLayout.HORIZONTAL : LinearLayout.VERTICAL);
        FrameLayout stage = new FrameLayout(this);
        stage.setBackground(shape(0xff181925, 22));
        stage.setClipToOutline(true);
        LinearLayout.LayoutParams stageSize = landscape
                ? new LinearLayout.LayoutParams(0, -1, 1) : new LinearLayout.LayoutParams(-1, dp(270), 1);
        body.addView(stage, stageSize);

        preview = new PreviewView(this);
        preview.setScaleType(PreviewView.ScaleType.FILL_CENTER);
        preview.setImplementationMode(PreviewView.ImplementationMode.COMPATIBLE);
        preview.addOnLayoutChangeListener((v, left, top, right, bottom, oldLeft, oldTop, oldRight, oldBottom) -> {
            if (foreground && right > left && bottom > top
                    && (analysis == null || right - left != boundWidth || bottom - top != boundHeight)) {
                preview.post(this::bindCamera);
            }
        });
        stage.addView(preview, new FrameLayout.LayoutParams(-1, -1));
        overlay = new FaceOverlay(this, preview);
        stage.addView(overlay, new FrameLayout.LayoutParams(-1, -1));

        LinearLayout actions = column();
        LinearLayout card = card();
        LinearLayout resultLine = new LinearLayout(this);
        resultLine.setGravity(Gravity.CENTER_VERTICAL);
        statusDot = new View(this);
        statusDot.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        statusDot.setBackground(shape(MUTED, 4));
        LinearLayout.LayoutParams dotSize = new LinearLayout.LayoutParams(dp(8), dp(8));
        dotSize.setMarginEnd(dp(9));
        resultLine.addView(statusDot, dotSize);
        outcome = label("等待摄像头", 19, MUTED, true);
        outcome.setSingleLine(true);
        outcome.setEllipsize(TextUtils.TruncateAt.END);
        resultLine.addView(outcome, new LinearLayout.LayoutParams(0, -2, 1));
        card.addView(resultLine, new LinearLayout.LayoutParams(-1, -2));
        detail = label("相机就绪后会自动开始识别", 13, MUTED, false);
        detail.setLines(2);
        detail.setEllipsize(TextUtils.TruncateAt.END);
        addWithMargin(card, detail, 5, 0);
        actions.addView(card, new LinearLayout.LayoutParams(-1, -2));

        enrollButton = button("注册人脸", this::promptEnrollment, true);
        Button templates = button("本机模板", this::manageTemplates, false);
        addWithMargin(actions, row(enrollButton, templates), 8, 0);
        permissionButton = button("授权相机", this::askPermission, true);
        permissionButton.setVisibility(View.GONE);
        addWithMargin(actions, permissionButton, 8, 0);
        if (landscape) {
            ScrollView right = scroll(actions);
            LinearLayout.LayoutParams rightSize = new LinearLayout.LayoutParams(0, -1, .85f);
            rightSize.setMarginStart(dp(12));
            body.addView(right, rightSize);
            return body;
        }
        addWithMargin(body, actions, 10, 0);
        return scroll(body);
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
        timingText = metricCard(board, "帧率与耗时");
        processText = metricCard(board, "进程与通信");
        queueText = metricCard(board, "队列与信号量");
        resourceText = metricCard(board, "资源占用");
        crashButton = button("终止推理进程", pad::crashForExperiment, false);
        addWithMargin(board, crashButton, 10, 4);
        ScrollView page = scroll(board);
        page.setBackgroundColor(BACKGROUND);
        page.setClickable(true);
        return page;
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
        if (!shouldShowRequestPermissionRationale(Manifest.permission.CAMERA)) {
            startActivity(new Intent(android.provider.Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                    Uri.fromParts("package", getPackageName(), null)));
        } else cameraPermission.launch(Manifest.permission.CAMERA);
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
        GradientDrawable background = shape(PANEL, 17);
        background.setStroke(dp(1), BORDER);
        card.setBackground(background);
        return card;
    }

    private void heading(LinearLayout card, String title) {
        TextView heading = label(title, 16, TEXT, true);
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

    private TextView label(String value, int size, int color, boolean bold) {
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
        button.setTextColor(new ColorStateList(DISABLED_STATES, new int[]{0xff9292a5, primary ? 0xff231b42 : TEXT}));
        button.setMinimumHeight(dp(48));
        button.setMinHeight(dp(48));
        button.setMinimumWidth(0);
        button.setMinWidth(0);
        button.setPadding(dp(10), dp(8), dp(10), dp(8));
        button.setStateListAnimator(null);
        StateListDrawable fill = new StateListDrawable();
        fill.addState(DISABLED_STATES[0], shape(0xff262735, 12));
        fill.addState(DISABLED_STATES[1], shape(primary ? ACCENT : 0xff2b2c3d, 12));
        button.setBackground(new RippleDrawable(ColorStateList.valueOf(0x228a78ca), fill, null));
        button.setOnClickListener(view -> action.run());
        return button;
    }

    private Button tab(String value, Runnable action) {
        Button button = button(value, action, false);
        int[][] states = {{android.R.attr.state_selected}, {}};
        StateListDrawable fill = new StateListDrawable();
        fill.addState(states[0], shape(0xff353052, 14));
        fill.addState(states[1], shape(0x001c1d29, 14));
        button.setBackground(new RippleDrawable(ColorStateList.valueOf(0x228a78ca), fill, shape(0xffffffff, 14)));
        button.setTextColor(new ColorStateList(states, new int[]{ACCENT, MUTED}));
        return button;
    }

    private static void setText(TextView view, String text) {
        if (!TextUtils.equals(view.getText(), text)) view.setText(text);
    }

    private GradientDrawable shape(int color, int radius) {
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
}
