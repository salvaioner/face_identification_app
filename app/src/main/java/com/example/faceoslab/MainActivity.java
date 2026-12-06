package com.example.faceoslab;

import android.Manifest;
import android.app.AlertDialog;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.content.res.Configuration;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.hardware.display.DisplayManager;
import android.net.Uri;
import android.os.Bundle;
import android.os.Debug;
import android.os.Handler;
import android.os.Looper;
import android.os.Process;
import android.os.SystemClock;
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
    private static final int BACKGROUND = 0xff101719, PANEL = 0xff1b282b;
    private static final int TEXT = 0xffedf5f3, MUTED = 0xffadc0bc, MINT = 0xff83e2bf;
    private static final int WARNING = 0xffffac9e;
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
    private ScrollView dashboard;
    private TextView outcome, detail, debugText;
    private Button debugButton, permissionButton, crashButton, enrollButton;
    private ProcessCameraProvider camera;
    private ImageAnalysis analysis;
    private Preview cameraPreview;
    private LiveData<CameraState> cameraStates;
    private DisplayManager displays;
    private boolean foreground, cameraLoading;
    private Pipeline.Result latest;
    private Enrollment enrollment;
    private int cameraRotation = Surface.ROTATION_0;
    private long lastResourceTick, lastCpu, lastSampleUptime, lateFrames, windowFrames;
    private volatile int pssKb;
    private double cpuPercent;
    private List<Metrics.Sample> exportSnapshot;
    private boolean cameraProblem;

    private record Enrollment(String name, long request, long deadline) {}

    private final ActivityResultLauncher<String> cameraPermission =
            registerForActivityResult(new ActivityResultContracts.RequestPermission(), granted -> {
                permissionButton.setVisibility(granted ? View.GONE : View.VISIBLE);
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
                toast("注册超时，请保持单张真人脸在镜头内");
            }
            if (latest != null && SystemClock.elapsedRealtimeNanos() - latest.sample().callback > 1_800_000_000L) {
                latest = null;
                overlay.display(null);
                if (analysis != null && !cameraProblem) show("等待推理结果", padHint(), MUTED);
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
            enrollButton.setEnabled(enrollment == null && latest != null && latest.embedding() != null
                    && SystemClock.elapsedRealtimeNanos() - latest.sample().callback < 1_000_000_000L);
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
        getWindow().addOnFrameMetricsAvailableListener(frameMonitor, main);
        if (saved != null && saved.getBoolean("dashboard")) toggleDashboard();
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
        if (analysis != null && rotation == cameraRotation) return;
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
            show("正在启动前摄分析", padHint(), MUTED);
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
        String live = sample.rawLive < 0 ? "活体等待"
                : String.format(Locale.CHINA, "活体分数 %.2f  ·  平滑 %.2f", sample.rawLive, sample.stableLive);
        String similarity = sample.similarity >= -1 && result.embedding() != null
                ? String.format(Locale.CHINA, "  ·  相似度 %.3f", sample.similarity) : "";
        int tint = "attack".equals(sample.outcome) || "error".equals(sample.outcome) ? WARNING
                : "matched".equals(sample.outcome) ? MINT : TEXT;
        show(result.state(), live + similarity, tint);
        Enrollment pending = enrollment;
        if (pending != null && result.embedding() != null && sample.callback >= pending.request()
                && SystemClock.elapsedRealtimeNanos() <= pending.deadline()
                && SystemClock.elapsedRealtimeNanos() - sample.callback < 1_000_000_000L) {
            enrollment = null;
            disk.execute(() -> {
                String message = identities.enroll(pending.name(), result.embedding(), sample.config.int8());
                main.post(() -> { if (!isDestroyed()) toast(message); });
            });
        }
        return true;
    }

    private String padHint() { return config.remote() ? "双进程 · " + pad.status : "单进程 · 本地 CPU"; }

    private void show(String title, String caption, int tint) {
        outcome.setText(title);
        outcome.setTextColor(tint);
        detail.setText(caption);
    }

    private void promptEnrollment() {
        if (latest == null || latest.embedding() == null) return;
        EditText input = new EditText(this);
        input.setSingleLine(true);
        input.setHint("名称或实验编号");
        AlertDialog dialog = new AlertDialog.Builder(this).setTitle("经同意注册")
                .setMessage("仅在本人同意后注册。应用会在本机保存人脸特征向量，可随时删除。")
                .setView(input).setNegativeButton("取消", null).setPositiveButton("同意并采集", null).create();
        dialog.setOnShowListener(ignored -> dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(view -> {
            String name = input.getText().toString().trim();
            if (name.isEmpty() || name.length() > 30 || name.chars().anyMatch(Character::isISOControl)) {
                input.setError("请输入 1 至 30 个有效字符");
                return;
            }
            long now = SystemClock.elapsedRealtimeNanos();
            enrollment = new Enrollment(name, now, now + 8_000_000_000L);
            dialog.dismiss();
            toast("请面向前摄，正在采集通过活体检测的画面");
        }));
        dialog.show();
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
        String[] titles = {"进程模式", "模型算子线程数", "在途任务上限", "识别模型精度"};
        int[] threads = {1, 2, 4}, capacities = {1, 4, 12};
        int checked = switch (field) {
            case 0 -> config.remote() ? 1 : 0;
            case 1 -> config.threads() == 1 ? 0 : config.threads() == 2 ? 1 : 2;
            case 2 -> config.capacity() == 1 ? 0 : config.capacity() == 4 ? 1 : 2;
            default -> config.int8() ? 1 : 0;
        };
        new AlertDialog.Builder(this).setTitle(titles[field]).setSingleChoiceItems(labels[field], checked, (dialog, item) -> {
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
            overlay.display(null);
            pad.setEnabled(config.remote());
            pipeline.start(config, metrics);
            show("应用新配置", padHint(), MUTED);
            updateDashboard();
        }).setNegativeButton("取消", null).show();
    }

    private void toggleDashboard() {
        boolean show = dashboard.getVisibility() != View.VISIBLE;
        dashboard.setVisibility(show ? View.VISIBLE : View.GONE);
        debugButton.setText(show ? "返回预览" : "系统状态");
        if (show) updateDashboard();
    }

    private void updateDashboard() {
        int permits = pipeline.available();
        Metrics.Sample s = latest == null ? null : latest.sample();
        String stages = s == null ? "等待分析帧" : String.format(Locale.CHINA,
                "检测 %.1f  裁剪 %.1f  活体 %.1f  识别 %.1f ms\n帧 #%d · 排队 %.1f ms",
                Metrics.ms(s.detectNs), Metrics.ms(s.cropNs), Metrics.ms(s.padNs), Metrics.ms(s.identityNs),
                s.id, Metrics.ms(Math.max(0, s.started - s.queued)));
        String remote = config.remote() ? String.format(Locale.CHINA,
                "推理进程 PID %d · face-pad TID %d\n连接 %s · 累计请求 %d · 失败 %d\n最近 IPC 往返 %.1f ms · 服务 PSS %.1f MiB",
                pad.pid, pad.tid, pad.status, pad.requests(), pad.failures(),
                Metrics.ms(pad.lastRtt()), pad.pss / 1024.0) : "活体模型由主进程的 face-ai 执行";
        String resource = String.format(Locale.CHINA,
                "主进程 CPU %.1f%%（单核=100%%） · PSS %s\n窗口慢帧 %d / %d（按屏幕刷新周期）",
                cpuPercent, pssKb == 0 ? "采集中" : String.format(Locale.CHINA, "%.1f MiB", pssKb / 1024.0),
                lateFrames, windowFrames);
        debugText.setText(String.format(Locale.CHINA,
                "%s · ORT %d 线程 · SFace %s\n\n主进程 PID %d · UI TID %d\nface-camera TID %d · face-ai TID %d\n%s\n\n"
                        + "信号量许可 %d/%d · 在途 %d\n已处理 %d · 应用丢帧 %d · 错误 %d\n工作线程 %s\n\n%s\n%s\n\n%s",
                config.remote() ? "双进程" : "单进程", config.threads(), config.int8() ? "INT8" : "FP32",
                Process.myPid(), Process.myTid(), pipeline.cameraTid, pipeline.aiTid, remote,
                permits, config.capacity(), config.capacity() - permits, metrics.processed.get(),
                metrics.dropped.get(), metrics.errors.get(), pipeline.task, stages, metrics.recent(), resource));
        crashButton.setEnabled(config.remote() && pad.isConnected());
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
        ViewCompat.setOnApplyWindowInsetsListener(root, (view, insets) -> {
            Insets bars = insets.getInsets(WindowInsetsCompat.Type.systemBars() | WindowInsetsCompat.Type.displayCutout());
            view.setPadding(bars.left + dp(14), bars.top + dp(8), bars.right + dp(14), bars.bottom + dp(8));
            return insets;
        });
        LinearLayout header = new LinearLayout(this);
        header.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout title = column();
        title.addView(label("端侧人脸实验", 22, TEXT, true));
        title.addView(label("前置摄像头 · 离线运行", 12, MUTED, false));
        header.addView(title, new LinearLayout.LayoutParams(0, -2, 1));
        debugButton = button("系统状态", this::toggleDashboard);
        header.addView(debugButton);
        root.addView(header, new LinearLayout.LayoutParams(-1, -2));

        LinearLayout body = new LinearLayout(this);
        body.setOrientation(landscape ? LinearLayout.HORIZONTAL : LinearLayout.VERTICAL);
        root.addView(body, new LinearLayout.LayoutParams(-1, 0, 1));
        FrameLayout stage = new FrameLayout(this);
        stage.setBackground(shape(Color.BLACK, 14));
        stage.setClipToOutline(true);
        LinearLayout.LayoutParams stageSize = landscape
                ? new LinearLayout.LayoutParams(0, -1, 1) : new LinearLayout.LayoutParams(-1, 0, 1);
        stageSize.setMargins(0, dp(5), 0, 0);
        body.addView(stage, stageSize);

        preview = new PreviewView(this);
        preview.setScaleType(PreviewView.ScaleType.FILL_CENTER);
        preview.setImplementationMode(PreviewView.ImplementationMode.COMPATIBLE);
        preview.addOnLayoutChangeListener((v, left, top, right, bottom, oldLeft, oldTop, oldRight, oldBottom) -> {
            if (foreground && analysis == null && right > left && bottom > top) preview.post(this::bindCamera);
        });
        stage.addView(preview, new FrameLayout.LayoutParams(-1, -1));
        overlay = new FaceOverlay(this, preview);
        stage.addView(overlay, new FrameLayout.LayoutParams(-1, -1));

        dashboard = new ScrollView(this);
        dashboard.setFillViewport(true);
        dashboard.setBackgroundColor(PANEL);
        dashboard.setVisibility(View.GONE);
        stage.addView(dashboard, new FrameLayout.LayoutParams(-1, -1));
        LinearLayout board = column();
        board.setPadding(dp(12), dp(10), dp(12), dp(12));
        dashboard.addView(board, new ScrollView.LayoutParams(-1, -2));
        debugText = label("等待数据", 13, TEXT, false);
        debugText.setLineSpacing(dp(2), 1f);
        board.addView(debugText);
        board.addView(row(button("进程", () -> configure(0)), button("线程", () -> configure(1))));
        board.addView(row(button("在途上限", () -> configure(2)), button("识别模型", () -> configure(3))));
        crashButton = button("终止推理进程", pad::crashForExperiment);
        board.addView(row(crashButton, button("导出 CSV", this::exportMetrics)));
        board.addView(button("开始新一轮记录", () -> {
            metrics = new Metrics();
            lateFrames = windowFrames = 0;
            pipeline.start(config, metrics);
            updateDashboard();
            toast("已清空当前帧记录");
        }));

        LinearLayout card = column();
        card.setBackground(shape(PANEL, 14));
        card.setPadding(dp(12), dp(7), dp(12), dp(5));
        if (landscape) card.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout.LayoutParams cardSize = landscape
                ? new LinearLayout.LayoutParams(dp(245), -1) : new LinearLayout.LayoutParams(-1, -2);
        cardSize.setMargins(landscape ? dp(9) : 0, dp(5), 0, 0);
        body.addView(card, cardSize);
        outcome = label("等待摄像头", 17, TEXT, true);
        outcome.setMaxLines(3);
        detail = label("活体等待", 12, MUTED, false);
        card.addView(outcome);
        card.addView(detail);
        enrollButton = button("注册人脸", this::promptEnrollment);
        enrollButton.setEnabled(false);
        card.addView(row(enrollButton, button("本机模板", this::manageTemplates)));
        permissionButton = button("授权相机", this::askPermission);
        permissionButton.setVisibility(View.GONE);
        card.addView(permissionButton);
        setContentView(root);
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
        for (Button button : buttons) result.addView(button, new LinearLayout.LayoutParams(0, -2, 1));
        return result;
    }

    private TextView label(String value, int size, int color, boolean bold) {
        TextView view = new TextView(this);
        view.setText(value);
        view.setTextColor(color);
        view.setTextSize(size);
        if (bold) view.setTypeface(Typeface.DEFAULT, Typeface.BOLD);
        return view;
    }

    private Button button(String value, Runnable action) {
        Button button = new Button(this);
        button.setText(value);
        button.setTextSize(13);
        button.setAllCaps(false);
        button.setTextColor(TEXT);
        button.setMinHeight(dp(42));
        button.setOnClickListener(view -> action.run());
        return button;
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
