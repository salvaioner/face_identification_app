package com.example.faceoslab;

import android.Manifest;
import android.animation.AnimatorSet;
import android.animation.ObjectAnimator;
import android.animation.ValueAnimator;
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
import android.view.MotionEvent;
import android.view.Surface;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.view.animation.DecelerateInterpolator;
import android.view.animation.LinearInterpolator;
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
import androidx.activity.result.PickVisualMediaRequest;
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
import androidx.core.view.WindowCompat;
import androidx.core.view.WindowInsetsCompat;
import androidx.lifecycle.LiveData;
import java.io.BufferedWriter;
import java.io.OutputStream;
import java.io.OutputStreamWriter;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

public final class MainActivity extends ComponentActivity {
    private static final int STAGE_WELCOME = 0;
    private static final int STAGE_INTRO = 1;
    private static final int STAGE_MAIN = 2;

    private static final String WELCOME_TEXT = "欢迎使用眸界智识";
    private static final int[][] DISABLED_STATES = {{-android.R.attr.state_enabled}, {}};
    private static final String[] CONFIG_NAMES = {"进程模式", "模型线程", "在途上限", "识别模型"};

    private enum StatusKind { MUTED, ACCENT, SUCCESS, WARNING, DANGER }

    private final Handler main = new Handler(Looper.getMainLooper());
    private final ExecutorService cameraThread = Executors.newSingleThreadExecutor(r -> new Thread(r, "face-camera"));
    private final ExecutorService disk = Executors.newSingleThreadExecutor(r -> new Thread(r, "face-metrics-io"));
    private final ExecutorService photoWorker = Executors.newSingleThreadExecutor(r -> new Thread(r, "face-photo"));

    private UiTheme theme = UiTheme.SKY_STAR;
    private int stage = STAGE_WELCOME;
    private boolean welcomeSettled;
    private int typedIndex;

    private Pipeline.Config config = new Pipeline.Config(true, 2, 1, false);
    private Metrics metrics = new Metrics();
    private PadClient pad;
    private IdentityStore identities;
    private Pipeline pipeline;

    // Root background layers
    private FrameLayout rootContainer;
    private ImageView bgSkyView, bgMoonView;
    private View scrimView;
    private AtmosphericParticlesView particlesView;

    // Stage 0: Minimalist Typewriter Welcome
    private FrameLayout welcomeView;
    private TextView welcomeTitleView;
    private LinearLayout welcomeSubGroup;
    private View welcomeLineLeft, welcomeLineRight;
    private TextView welcomeSubText;
    private Button welcomeEnterBtn;

    // Stage 1: Intro & Dual-Theme Hub
    private ScrollView introView;
    private TextView introTitle, introThemeBadge, introLead;
    private LinearLayout introThemeSectionCard, introFeatureSectionCard;
    private TextView introThemeHeading, introThemeHint, introFeatureHeading, introPrivacyNote;
    private LinearLayout skyOptionCard, moonOptionCard;
    private TextView skyOptionTitle, skyOptionSub, skyOptionTag;
    private TextView moonOptionTitle, moonOptionSub, moonOptionTag;
    private final List<TextView> introFeatureBadges = new ArrayList<>();
    private final List<TextView> introFeatureTitles = new ArrayList<>();
    private final List<TextView> introFeatureDescs = new ArrayList<>();
    private final List<View> introDividers = new ArrayList<>();
    private Button introDirectUseBtn;

    // Stage 2: Functional Camera & OS Experiment Dashboard
    private LinearLayout mainShell;
    private PreviewView preview;
    private FaceOverlay overlay;
    private FrameLayout cameraStage;
    private View home, statusDot, statusHalo, shutterFlash;
    private LinearLayout statusGlassCard;
    private LinearLayout enrollBanner;
    private ScrollView dashboard;
    private StageBarView stageBar;
    private LatencySparklineView latencyChart;
    private TextView pageTitle, offlineTag, modeBadge, themeSwitchChip, liveBadge, latencyBadge, enrollBannerText;
    private TextView enrollCancelChip, quickEnrollChip, quickPhotoChip, quickLabChip;
    private TextView outcome, detail, timingText, processText, queueText, resourceText;
    private StatusKind currentStatusKind = StatusKind.MUTED;

    private final List<LinearLayout> dashboardCards = new ArrayList<>();
    private final List<TextView> dashboardHeadings = new ArrayList<>();
    private final View[] legendDots = new View[4];
    private final TextView[] legendLabels = new TextView[4];
    private Button menuButton, permissionButton, crashButton, exportCsvBtn, newRecordBtn, backToPreviewBtn;
    private final Button[] configButtons = new Button[CONFIG_NAMES.length];

    private PopupWindow menuPopup;
    private AlertDialog captureDialog;
    private AlertDialog photoDialog;
    private boolean photoBusy;
    private Bitmap pendingSnapshot;
    private Bitmap photoPreviewBitmap;
    private AnimatorSet haloPulseAnimator;
    private OnBackPressedCallback backHandler;

    private ProcessCameraProvider camera;
    private ImageAnalysis analysis;
    private Preview cameraPreview;
    private LiveData<CameraState> cameraStates;
    private DisplayManager displays;

    private boolean askedCameraPermission, foreground, cameraLoading, cameraProblem;
    private Pipeline.Result latest;
    private Enrollment enrollment;
    private int cameraRotation = Surface.ROTATION_0;
    private int boundWidth, boundHeight;
    private long lastResourceTick, lastCpu, lastSampleUptime, lateFrames, windowFrames;
    private volatile int pssKb;
    private double cpuPercent;
    private List<Metrics.Sample> exportSnapshot;

    private record Enrollment(String name, long request, long deadline) {}

    private final Runnable typewriterStep = new Runnable() {
        @Override public void run() {
            if (stage != STAGE_WELCOME || welcomeTitleView == null) return;
            if (typedIndex < WELCOME_TEXT.length()) {
                typedIndex++;
                boolean finished = typedIndex >= WELCOME_TEXT.length();
                String slice = WELCOME_TEXT.substring(0, typedIndex);
                welcomeTitleView.setText(finished ? slice : slice + "｜");
                if (finished) {
                    settleWelcomePage(true);
                } else {
                    main.postDelayed(this, 135L);
                }
            }
        }
    };

    private final ActivityResultLauncher<String> cameraPermission =
            registerForActivityResult(new ActivityResultContracts.RequestPermission(), granted -> {
                if (permissionButton != null) {
                    permissionButton.setVisibility(granted ? View.GONE : View.VISIBLE);
                }
                if (granted) {
                    if (isMainStage() && foreground) openCamera();
                } else {
                    show("相机权限未授权", "点击下方「授权相机」重试，或在系统设置中开启。", StatusKind.DANGER);
                }
            });

    private final ActivityResultLauncher<String> saveCsv =
            registerForActivityResult(new ActivityResultContracts.CreateDocument("text/csv"), this::writeCsv);
    private final ActivityResultLauncher<PickVisualMediaRequest> photoPicker =
            registerForActivityResult(new ActivityResultContracts.PickVisualMedia(), this::recognizePhoto);

    private final DisplayManager.DisplayListener displayListener = new DisplayManager.DisplayListener() {
        @Override public void onDisplayAdded(int id) {}
        @Override public void onDisplayRemoved(int id) {}
        @Override public void onDisplayChanged(int id) {
            if (isMainStage() && foreground && preview.getDisplay() != null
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
            if (!foreground || !isMainStage()) return;
            long now = SystemClock.elapsedRealtime();
            if (enrollment != null && SystemClock.elapsedRealtimeNanos() > enrollment.deadline()) {
                clearEnrollment();
                toast("采集超时，请保持单张真人脸正对镜头");
            }
            if (latest != null && SystemClock.elapsedRealtimeNanos() - latest.sample().callback > 1_800_000_000L) {
                latest = null;
                overlay.display(null);
                setText(latencyBadge, "待机中");
                if (analysis != null && !cameraProblem) show("等待人脸入镜", "请面向前置摄像头", StatusKind.MUTED);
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

    private boolean isMainStage() {
        return stage == STAGE_MAIN;
    }

    @Override protected void onCreate(Bundle saved) {
        super.onCreate(saved);
        WindowCompat.setDecorFitsSystemWindows(getWindow(), false);
        theme = UiTheme.load(this);

        if (saved != null) {
            config = new Pipeline.Config(saved.getBoolean("remote", true),
                    saved.getInt("threads", 2), saved.getInt("capacity", 1), saved.getBoolean("int8"));
            stage = saved.getInt("stage", STAGE_WELCOME);
            welcomeSettled = saved.getBoolean("welcomeSettled", stage != STAGE_WELCOME);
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
                } else if (stage == STAGE_MAIN && dashboard.isShown()) {
                    showDashboard(false);
                } else if (stage == STAGE_MAIN && enrollment != null) {
                    clearEnrollment();
                    toast("已取消人脸采集");
                } else if (stage == STAGE_INTRO) {
                    replayWelcome();
                }
            }
        };
        getOnBackPressedDispatcher().addCallback(this, backHandler);
        getWindow().addOnFrameMetricsAvailableListener(frameMonitor, main);

        applyTheme(theme, false);
        applyStageVisibility();
        showDashboard(isMainStage() && saved != null && saved.getBoolean("dashboard"));
        updateModeBadge();

        if (stage == STAGE_WELCOME) {
            if (welcomeSettled) {
                settleWelcomePage(false);
            } else {
                startWelcomeTypewriter();
            }
        }
    }

    @Override protected void onSaveInstanceState(Bundle out) {
        super.onSaveInstanceState(out);
        out.putBoolean("remote", config.remote());
        out.putBoolean("int8", config.int8());
        out.putInt("threads", config.threads());
        out.putInt("capacity", config.capacity());
        out.putInt("stage", stage);
        out.putBoolean("welcomeSettled", welcomeSettled);
        out.putBoolean("askedCameraPermission", askedCameraPermission);
        out.putBoolean("dashboard", dashboard != null && dashboard.isShown());
    }

    @Override protected void onStart() {
        super.onStart();
        foreground = true;
        displays.registerDisplayListener(displayListener, main);
        if (isMainStage()) {
            activateRecognitionSession();
        }
        syncHaloPulse();
    }

    @Override protected void onStop() {
        foreground = false;
        syncHaloPulse();
        dismissTransientUi();
        displays.unregisterDisplayListener(displayListener);
        pauseCameraAndPipeline();
        super.onStop();
    }

    @Override protected void onDestroy() {
        main.removeCallbacks(typewriterStep);
        if (haloPulseAnimator != null) haloPulseAnimator.cancel();
        dismissTransientUi();
        getWindow().removeOnFrameMetricsAvailableListener(frameMonitor);
        pipeline.close();
        cameraThread.shutdown();
        disk.shutdown();
        photoWorker.shutdownNow();
        super.onDestroy();
    }

    // ==================== Stage Flow & Navigation ====================

    private void startWelcomeTypewriter() {
        main.removeCallbacks(typewriterStep);
        welcomeSettled = false;
        typedIndex = 0;
        welcomeTitleView.setText("");
        welcomeSubGroup.setAlpha(0f);
        welcomeEnterBtn.setAlpha(0f);
        welcomeEnterBtn.setTranslationY(dp(12));
        welcomeEnterBtn.setEnabled(false);
        main.postDelayed(typewriterStep, 260L);
    }

    private void settleWelcomePage(boolean animate) {
        main.removeCallbacks(typewriterStep);
        welcomeSettled = true;
        typedIndex = WELCOME_TEXT.length();
        welcomeTitleView.setText(WELCOME_TEXT);
        welcomeEnterBtn.setEnabled(true);
        if (animate) {
            welcomeSubGroup.animate().alpha(1f).setDuration(420L)
                    .setInterpolator(new DecelerateInterpolator()).start();
            welcomeEnterBtn.animate().alpha(1f).translationY(0f).setStartDelay(120L).setDuration(460L)
                    .setInterpolator(new DecelerateInterpolator(1.4f)).start();
        } else {
            welcomeSubGroup.setAlpha(1f);
            welcomeEnterBtn.setAlpha(1f);
            welcomeEnterBtn.setTranslationY(0f);
        }
    }

    private void onWelcomeScreenTapped() {
        if (!welcomeSettled) {
            settleWelcomePage(true);
        } else {
            enterIntroHub();
        }
    }

    private void enterIntroHub() {
        main.removeCallbacks(typewriterStep);
        dismissTransientUi();
        if (isMainStage()) {
            pauseCameraAndPipeline();
        }
        stage = STAGE_INTRO;
        showDashboard(false);
        applyStageVisibility();
        updateScrimForStage();
        introView.scrollTo(0, 0);
        introView.setAlpha(0f);
        introView.setTranslationY(dp(18));
        introView.animate().alpha(1f).translationY(0f).setDuration(320L)
                .setInterpolator(new DecelerateInterpolator(1.4f)).start();
    }

    private void enterRecognition() {
        main.removeCallbacks(typewriterStep);
        stage = STAGE_MAIN;
        applyStageVisibility();
        updateScrimForStage();
        mainShell.setAlpha(0f);
        mainShell.animate().alpha(1f).setDuration(280L)
                .setInterpolator(new DecelerateInterpolator()).start();
        showDashboard(false);
        if (foreground) {
            activateRecognitionSession();
            if (!hasCameraPermission() && !askedCameraPermission) {
                requestCameraPermission();
            }
        }
    }

    private void replayWelcome() {
        dismissTransientUi();
        pauseCameraAndPipeline();
        stage = STAGE_WELCOME;
        showDashboard(false);
        applyStageVisibility();
        updateScrimForStage();
        welcomeView.setAlpha(0f);
        welcomeView.animate().alpha(1f).setDuration(260L).start();
        startWelcomeTypewriter();
    }

    private void applyStageVisibility() {
        welcomeView.setVisibility(stage == STAGE_WELCOME ? View.VISIBLE : View.GONE);
        introView.setVisibility(stage == STAGE_INTRO ? View.VISIBLE : View.GONE);
        mainShell.setVisibility(stage == STAGE_MAIN ? View.VISIBLE : View.GONE);
        syncHaloPulse();
        updateBackHandler();
    }

    private void updateScrimForStage() {
        if (scrimView == null) return;
        int[] colors = stage == STAGE_WELCOME ? theme.welcomeScrim : theme.pageScrim;
        scrimView.setBackground(new GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM, colors));
    }

    // ==================== Live Dual-Theme Engine ====================

    private void selectTheme(UiTheme next) {
        if (next == null || next == theme) return;
        theme = next;
        UiTheme.save(this, next);
        applyTheme(next, true);
    }

    private void applyTheme(UiTheme t, boolean animateBg) {
        rootContainer.setBackgroundColor(t.baseColor);
        getWindow().getDecorView().setBackgroundColor(t.baseColor);
        float skyAlpha = t == UiTheme.SKY_STAR ? 1f : 0f;
        float moonAlpha = t == UiTheme.WATER_MOON ? 1f : 0f;
        if (animateBg) {
            bgSkyView.animate().alpha(skyAlpha).setDuration(380L).start();
            bgMoonView.animate().alpha(moonAlpha).setDuration(380L).start();
        } else {
            bgSkyView.setAlpha(skyAlpha);
            bgMoonView.setAlpha(moonAlpha);
        }
        updateScrimForStage();
        if (particlesView != null) particlesView.setTheme(t);

        // Stage 0: Welcome
        welcomeTitleView.setTextColor(t.textPrimary);
        welcomeTitleView.setShadowLayer(dp(12), 0f, dp(2), (t.accent & 0x00ffffff) | 0x80000000);
        welcomeLineLeft.setBackgroundColor(t.borderStrong);
        welcomeLineRight.setBackgroundColor(t.borderStrong);
        welcomeSubText.setTextColor(t.accentBright);
        GradientDrawable enterBg = new GradientDrawable(GradientDrawable.Orientation.LEFT_RIGHT,
                new int[]{(t.cardAlt & 0x00ffffff) | 0xB8000000, (t.cardSolid & 0x00ffffff) | 0xCC000000});
        enterBg.setCornerRadius(dp(999));
        enterBg.setStroke(dp(1.2f), t.borderStrong);
        welcomeEnterBtn.setTextColor(t.textPrimary);
        welcomeEnterBtn.setBackground(new RippleDrawable(ColorStateList.valueOf(t.ripple), enterBg, null));

        // Stage 1: Intro & Theme Hub
        introTitle.setTextColor(t.textPrimary);
        introTitle.setShadowLayer(dp(8), 0f, dp(1), 0x66000000);
        stylePill(introThemeBadge, "当前意境 · " + t.title, t.accentBright, t.pillBgAccent, t.border);
        introLead.setTextColor(t.textSecondary);

        styleGlassContainer(introThemeSectionCard, t);
        introThemeHeading.setTextColor(t.textPrimary);
        introThemeHint.setTextColor(t.textSecondary);
        styleThemeOptionCard(skyOptionCard, skyOptionTitle, skyOptionSub, skyOptionTag,
                UiTheme.SKY_STAR, t == UiTheme.SKY_STAR, t);
        styleThemeOptionCard(moonOptionCard, moonOptionTitle, moonOptionSub, moonOptionTag,
                UiTheme.WATER_MOON, t == UiTheme.WATER_MOON, t);

        styleGlassContainer(introFeatureSectionCard, t);
        introFeatureHeading.setTextColor(t.textPrimary);
        for (int i = 0; i < introFeatureTitles.size(); i++) {
            stylePill(introFeatureBadges.get(i), String.format(Locale.US, "0%d", i + 1),
                    t.accentBright, t.pillBgAccent, t.border);
            introFeatureTitles.get(i).setTextColor(t.textPrimary);
            introFeatureDescs.get(i).setTextColor(t.textSecondary);
        }
        for (View div : introDividers) div.setBackgroundColor(t.divider);
        introPrivacyNote.setTextColor(t.textSecondary);
        styleGradientButton(introDirectUseBtn, t);

        // Stage 2: Main Functional & Dashboard
        pageTitle.setTextColor(t.textPrimary);
        pageTitle.setShadowLayer(dp(6), 0f, dp(1), 0x55000000);
        stylePill(offlineTag, "离线端侧推理", t.success, t.pillBgSuccess, 0);
        styleActionPill(modeBadge, t.accentBright, t.pillBgAccent, t.border);
        String themeLabel = (t == UiTheme.SKY_STAR ? "✦ " : "☾ ") + t.title;
        themeSwitchChip.setText(themeLabel);
        styleActionPill(themeSwitchChip, t.accentBright, t.cardAlt, t.borderStrong);
        styleMenuButton(menuButton, t);

        GradientDrawable stageBg = shape(t.baseColor, 22);
        stageBg.setStroke(dp(1.2f), t.borderStrong);
        cameraStage.setBackground(stageBg);
        overlay.setTheme(t);
        stylePill(liveBadge, "前置活体门控", t.textPrimary, t.hudPillBg, t.border);
        stylePill(latencyBadge, latencyBadge.getText().toString(), t.accentBright, t.hudPillBg, t.border);

        GradientDrawable bannerBg = shape(t.hudPillBg, 14);
        bannerBg.setStroke(dp(1), t.accent);
        enrollBanner.setBackground(bannerBg);
        enrollBannerText.setTextColor(t.textPrimary);
        styleActionPill(enrollCancelChip, t.danger, t.pillBgDanger, (t.danger & 0xffffff) | 0x66000000);

        styleGlassContainer(statusGlassCard, t);
        detail.setTextColor(t.textSecondary);
        applyStatusTint();
        styleActionPill(quickEnrollChip, t.success, t.pillBgSuccess, (t.success & 0xffffff) | 0x55000000);
        styleActionPill(quickPhotoChip, t.secondaryAccent, t.pillBgSecondary, (t.secondaryAccent & 0xffffff) | 0x55000000);
        styleActionPill(quickLabChip, t.accentBright, t.pillBgAccent, t.border);
        styleGradientButton(permissionButton, t);

        // Dashboard styling
        for (LinearLayout card : dashboardCards) styleGlassContainer(card, t);
        for (TextView heading : dashboardHeadings) heading.setTextColor(t.textPrimary);
        for (TextView body : new TextView[]{timingText, processText, queueText, resourceText}) {
            if (body != null) body.setTextColor(t.textSecondary);
        }
        int[] stageColors = {t.accent, t.secondaryAccent, t.success, t.warning};
        for (int i = 0; i < 4; i++) {
            if (legendDots[i] != null) legendDots[i].setBackground(shape(stageColors[i], 4));
            if (legendLabels[i] != null) legendLabels[i].setTextColor(t.textSecondary);
        }
        if (stageBar != null) stageBar.setTheme(t);
        if (latencyChart != null) latencyChart.setTheme(t);
        for (Button cfgBtn : configButtons) {
            if (cfgBtn != null) styleStandardButton(cfgBtn, false, t);
        }
        if (exportCsvBtn != null) styleStandardButton(exportCsvBtn, true, t);
        if (newRecordBtn != null) styleStandardButton(newRecordBtn, false, t);
        if (backToPreviewBtn != null) styleStandardButton(backToPreviewBtn, false, t);
        if (crashButton != null) styleStandardButton(crashButton, false, t);
    }

    private void styleThemeOptionCard(LinearLayout card, TextView title, TextView sub, TextView tag,
                                      UiTheme cardTheme, boolean selected, UiTheme active) {
        GradientDrawable bg = shape(selected ? active.cardAlt : active.cardSolid, 18);
        bg.setStroke(dp(selected ? 2f : 1f), selected ? active.accentBright : active.border);
        card.setBackground(new RippleDrawable(ColorStateList.valueOf(active.ripple), bg, null));
        title.setTextColor(active.textPrimary);
        sub.setTextColor(active.textSecondary);
        if (selected) {
            stylePill(tag, "当前使用", active.onPrimaryBtn, active.btnEnd, 0);
        } else {
            stylePill(tag, "点击切换", active.accentBright, active.pillBgAccent, active.border);
        }
    }

    private int resolveTint(StatusKind kind) {
        return switch (kind) {
            case SUCCESS -> theme.success;
            case ACCENT -> theme.accentBright;
            case WARNING -> theme.warning;
            case DANGER -> theme.danger;
            case MUTED -> theme.textSecondary;
        };
    }

    private void applyStatusTint() {
        int tint = resolveTint(currentStatusKind);
        outcome.setTextColor(currentStatusKind == StatusKind.MUTED ? theme.textPrimary : tint);
        statusDot.setBackground(shape(tint, 5));
        if (statusHalo != null) {
            statusHalo.setBackground(shape((tint & 0xffffff) | 0x55000000, 10));
        }
    }

    // ==================== Camera & Recognition Lifecycle ====================

    private void activateRecognitionSession() {
        pad.setEnabled(config.remote());
        pipeline.start(config, metrics);
        if (hasCameraPermission()) {
            openCamera();
        } else {
            permissionButton.setVisibility(View.VISIBLE);
            show("需要相机权限", "请点击下方「授权相机」开启前置人脸识别。", StatusKind.MUTED);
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
        if (photoDialog != null && photoDialog.isShowing()) photoDialog.dismiss();
        photoDialog = null;
        photoBusy = false;
        recyclePendingSnapshot();
        recyclePhotoPreview();
    }

    private void syncHaloPulse() {
        if (statusHalo == null) return;
        boolean shouldRun = foreground && isMainStage() && (dashboard == null || !dashboard.isShown());
        if (shouldRun) {
            if (haloPulseAnimator == null) {
                ObjectAnimator sx = ObjectAnimator.ofFloat(statusHalo, View.SCALE_X, 1f, 2.2f);
                ObjectAnimator sy = ObjectAnimator.ofFloat(statusHalo, View.SCALE_Y, 1f, 2.2f);
                ObjectAnimator alpha = ObjectAnimator.ofFloat(statusHalo, View.ALPHA, 0.75f, 0f);
                for (ObjectAnimator anim : new ObjectAnimator[]{sx, sy, alpha}) {
                    anim.setRepeatCount(ValueAnimator.INFINITE);
                    anim.setRepeatMode(ValueAnimator.RESTART);
                }
                haloPulseAnimator = new AnimatorSet();
                haloPulseAnimator.playTogether(sx, sy, alpha);
                haloPulseAnimator.setDuration(1500L);
                haloPulseAnimator.setInterpolator(new DecelerateInterpolator());
            }
            if (!haloPulseAnimator.isStarted()) haloPulseAnimator.start();
        } else if (haloPulseAnimator != null && haloPulseAnimator.isStarted()) {
            haloPulseAnimator.cancel();
            statusHalo.setScaleX(1f);
            statusHalo.setScaleY(1f);
            statusHalo.setAlpha(0f);
        }
    }

    private void updateBackHandler() {
        if (backHandler == null) return;
        boolean shouldIntercept = (menuPopup != null && menuPopup.isShowing())
                || stage == STAGE_INTRO
                || (isMainStage() && ((dashboard != null && dashboard.isShown()) || enrollment != null));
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
        if (!isMainStage() || !foreground || !hasCameraPermission()) return;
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
                if (isMainStage() && foreground) preview.post(this::bindCamera);
            } catch (Exception error) {
                show("相机初始化失败", readable(error), StatusKind.DANGER);
            }
        }, ContextCompat.getMainExecutor(this));
    }

    private void bindCamera() {
        if (!isMainStage() || !foreground || camera == null || !hasCameraPermission()) return;
        int rotation = preview.getDisplay() == null ? Surface.ROTATION_0 : preview.getDisplay().getRotation();
        if (analysis != null && rotation == cameraRotation
                && preview.getWidth() == boundWidth && preview.getHeight() == boundHeight) return;
        ViewPort viewPort = preview.getViewPort(rotation);
        if (viewPort == null) return;
        try {
            if (!camera.hasCamera(CameraSelector.DEFAULT_FRONT_CAMERA)) {
                show("设备没有前置摄像头", "请在有前置摄像头的 Android 手机上运行。", StatusKind.DANGER);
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
            show("正在开启前置摄像头", "相机就绪后自动开始识别", StatusKind.MUTED);
            cameraStates = camera.bindToLifecycle(this, CameraSelector.DEFAULT_FRONT_CAMERA, group)
                    .getCameraInfo().getCameraState();
            cameraStates.observe(this, state -> {
                if (state.getError() != null && foreground && isMainStage()) {
                    cameraProblem = true;
                    show("摄像头不可用", "CameraX 错误码 " + state.getError().getCode(), StatusKind.DANGER);
                } else if (state.getType() == CameraState.Type.OPEN) {
                    cameraProblem = false;
                }
            });
        } catch (Exception error) {
            if (analysis != null) analysis.clearAnalyzer();
            analysis = null;
            cameraProblem = true;
            show("前置摄像头开启失败", readable(error), StatusKind.DANGER);
        }
    }

    private boolean render(Pipeline.Result result) {
        Bitmap snapshot = result.snapshot();
        if (!isMainStage() || cameraProblem) {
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
        String multiNote = sample.faceCount > 1 ? "  ·  " + sample.faceCount + "人同框取最大脸" : "";
        switch (sample.outcome) {
            case "matched" -> show(result.state(), live + similarity(sample) + multiNote, StatusKind.SUCCESS);
            case "unknown" -> show("未知身份", live + "  ·  " + result.state()
                    + (sample.similarity >= -1 ? similarity(sample) : "") + multiNote, StatusKind.ACCENT);
            case "no_face" -> show("等待人脸入镜", "请面向前置摄像头，保持光线充足", StatusKind.MUTED);
            case "multiple_faces" -> show("画面中有多张人脸", result.state(), StatusKind.DANGER);
            case "stabilizing" -> show("正在校验活体",
                    "请保持正脸并轻微眨眼或静止片刻" + multiNote, StatusKind.WARNING);
            case "attack" -> show("活体检测未通过", live + "  ·  请确保真人正对镜头" + multiNote, StatusKind.DANGER);
            default -> show("暂时无法识别", result.state(), StatusKind.DANGER);
        }

        Enrollment pending = enrollment;
        if (pending != null && result.embedding() != null && snapshot != null
                && sample.callback >= pending.request()
                && SystemClock.elapsedRealtimeNanos() <= pending.deadline()
                && SystemClock.elapsedRealtimeNanos() - sample.callback < 1_500_000_000L) {
            clearEnrollment();
            triggerShutterFlash();
            showCaptureConfirmDialog(pending.name(), result.embedding(), snapshot, sample);
            return true;
        }
        recycleBitmap(snapshot);
        return true;
    }

    private void triggerShutterFlash() {
        if (shutterFlash == null) return;
        shutterFlash.animate().cancel();
        shutterFlash.setAlpha(0.68f);
        shutterFlash.setVisibility(View.VISIBLE);
        shutterFlash.animate()
                .alpha(0f)
                .setDuration(220L)
                .setInterpolator(new DecelerateInterpolator())
                .withEndAction(() -> {
                    if (shutterFlash != null) shutterFlash.setVisibility(View.GONE);
                })
                .start();
    }

    private String similarity(Metrics.Sample sample) {
        return String.format(Locale.CHINA, "  ·  余弦相似度 %.3f", sample.similarity);
    }

    // ==================== Photo Recognition & Direct Photo Template Enroll ====================

    private void pickPhoto() {
        if (!photoBusy) {
            photoPicker.launch(new PickVisualMediaRequest.Builder()
                    .setMediaType(ActivityResultContracts.PickVisualMedia.ImageOnly.INSTANCE).build());
        }
    }

    private void recognizePhoto(Uri uri) {
        if (uri == null || photoBusy || !isMainStage() || isDestroyed()) return;
        Pipeline.Config selected = config;
        UiTheme activeTheme = theme;
        boolean useGallery = !selected.int8() && identities.galleryEnabled();
        photoBusy = true;
        if (photoDialog != null && photoDialog.isShowing()) photoDialog.dismiss();

        LinearLayout loadingBody = column();
        loadingBody.setPadding(dp(22), dp(14), dp(22), dp(18));
        TextView msg = label("正在端侧执行 SCRFD-500M-KPS 人脸检测、最大人脸五点对齐与 EdgeFace-XXS 模板匹配...",
                13.5f, theme.textSecondary, false);
        msg.setLineSpacing(dp(4), 1f);
        loadingBody.addView(msg, new LinearLayout.LayoutParams(-1, -2));
        AlertDialog loading = buildThemedDialog("正在离线识别照片", loadingBody, null, null, null, null, null, null);
        loading.setCancelable(false);
        loading.show();
        photoDialog = loading;

        photoWorker.execute(() -> {
            try {
                PhotoRecognition.Result result = PhotoRecognition.recognize(
                        getApplicationContext(), uri, selected, identities, useGallery, activeTheme);
                main.post(() -> showPhotoResult(result, selected, useGallery));
            } catch (Exception | LinkageError error) {
                Log.w("FaceLab", "Photo recognition failed", error);
                main.post(() -> {
                    if (finishPhoto()) {
                        photoDialog = showSimpleMessageDialog("照片识别失败", readable(error), "关闭", null, null, null);
                    }
                });
            }
        });
    }

    private boolean finishPhoto() {
        photoBusy = false;
        if (photoDialog != null && photoDialog.isShowing()) photoDialog.dismiss();
        photoDialog = null;
        return !isFinishing() && !isDestroyed() && isMainStage() && foreground;
    }

    private void showPhotoResult(PhotoRecognition.Result result, Pipeline.Config selected, boolean useGallery) {
        if (!finishPhoto()) {
            recycleBitmap(result.preview());
            return;
        }
        recyclePhotoPreview();
        photoPreviewBitmap = result.preview();

        LinearLayout container = column();
        container.setPadding(dp(20), dp(10), dp(20), dp(6));

        if (photoPreviewBitmap != null) {
            FrameLayout frameBox = new FrameLayout(this);
            GradientDrawable frameBg = shape(theme.baseColor, 16);
            frameBg.setStroke(dp(1), theme.border);
            frameBox.setBackground(frameBg);
            frameBox.setPadding(dp(4), dp(4), dp(4), dp(4));

            ImageView photoView = new ImageView(this);
            photoView.setImageBitmap(photoPreviewBitmap);
            photoView.setScaleType(ImageView.ScaleType.FIT_CENTER);
            photoView.setAdjustViewBounds(true);
            photoView.setMaxHeight(dp(220));
            frameBox.addView(photoView, new FrameLayout.LayoutParams(-1, -2));
            container.addView(frameBox, new LinearLayout.LayoutParams(-1, -2));
        }

        IdentityStore.Match match = result.match();
        boolean accepted = match != null && match.accepted();
        int badgeFg = accepted ? theme.success : (result.faceCount() == 0 ? theme.danger : theme.accentBright);
        int badgeBg = accepted ? theme.pillBgSuccess : (result.faceCount() == 0 ? theme.pillBgDanger : theme.pillBgAccent);

        LinearLayout badgeRow = new LinearLayout(this);
        badgeRow.setGravity(Gravity.CENTER_VERTICAL);
        TextView statusBadge = pill(result.title(), badgeFg, badgeBg);
        badgeRow.addView(statusBadge);
        View gap = new View(this);
        badgeRow.addView(gap, new LinearLayout.LayoutParams(0, 1, 1));
        badgeRow.addView(pill(result.milliseconds() + " ms", theme.textSecondary, theme.cardAlt));
        addWithMargin(container, badgeRow, 12, 0);

        if (match != null && match.name() != null) {
            SimilarityBarView simBar = new SimilarityBarView(this, theme);
            simBar.update(match.score(), match.runnerUp(), match.threshold(), accepted);
            addWithMargin(container, simBar, 10, 0);
        }

        StringBuilder info = new StringBuilder("静态照片 · 未进行活体检测\n")
                .append(selected.int8() ? "EdgeFace-XXS INT8" : "EdgeFace-XXS FP32")
                .append(useGallery ? " · LFW " + IdentityStore.GALLERY_COUNT + " 实验库及本机模板" : " · 仅本机模板");
        if (result.faceCount() > 1) {
            info.append("\n检测到 ").append(result.faceCount()).append(" 张人脸，已高亮匹配面积最大的一张");
        }
        if (match != null) {
            info.append("\n判定结果：").append(match.decision());
            if (match.name() != null) {
                info.append(String.format(Locale.CHINA, "\n最高匹配：%s（%.3f / 阈值 %.3f）",
                        match.name(), match.score(), match.threshold()));
                if (match.runnerUp() >= -1) {
                    info.append(String.format(Locale.CHINA, "\n前两名分差：%.3f（要求 ≥ %.3f）",
                            match.score() - match.runnerUp(), match.minimumGap()));
                }
            }
        }
        TextView detailText = label(info.toString(), 12.5f, theme.textSecondary, false);
        detailText.setLineSpacing(dp(4), 1f);
        addWithMargin(container, detailText, 10, 0);

        String enrollActionLabel = result.embedding() != null ? "录入本机模板" : null;
        Runnable enrollAction = result.embedding() != null
                ? () -> promptPhotoEnrollment(result.embedding(), selected.int8()) : null;

        AlertDialog dialog = buildThemedDialog("相册照片识别结果", container,
                "关闭", null,
                "再选一张", this::pickPhoto,
                enrollActionLabel, enrollAction);
        dialog.setOnDismissListener(d -> {
            recyclePhotoPreview();
            if (photoDialog == dialog) photoDialog = null;
        });
        photoDialog = dialog;
        dialog.show();
    }

    private void promptPhotoEnrollment(float[] embedding, boolean int8) {
        LinearLayout body = column();
        body.setPadding(dp(20), dp(10), dp(20), dp(6));
        TextView tip = label("将刚才照片中面积最大的人脸特征录入本机 " + (int8 ? "INT8" : "FP32")
                + " 模板库（仅限已获授权图像，自动校验重复人脸）。", 13f, theme.textSecondary, false);
        tip.setLineSpacing(dp(3), 1f);
        body.addView(tip, new LinearLayout.LayoutParams(-1, -2));

        EditText input = themedInput("输入姓名或学号（1~30 字符）");
        addWithMargin(body, input, 12, 4);

        AlertDialog dialog = buildThemedDialog("相册人脸录入本机", body,
                "确认录入", null, "取消", null, null, null);
        dialog.setOnShowListener(ignored -> dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(v -> {
            String name = input.getText().toString().trim();
            if (name.isEmpty() || name.length() > 30 || name.chars().anyMatch(Character::isISOControl)) {
                input.setError("请输入 1 至 30 个有效字符");
                return;
            }
            dialog.dismiss();
            disk.execute(() -> {
                String message = identities.enroll(name, embedding, int8);
                main.post(() -> { if (!isDestroyed()) toast(message); });
            });
        }));
        dialog.show();
    }

    private void showGallerySetting() {
        boolean enabled = identities.galleryEnabled();
        String msg = String.format(Locale.CHINA,
                "内置 %d 个 EdgeFace-XXS FP32 身份模板。启用时，前摄和相册识别都会在本地一并匹配这些身份，采用校准规则（阈值 %.3f / 分差 %.2f）。\n\n仅匹配本机模板时采用阈值 %.2f / 分差 %.2f；INT8 模式仅使用本机注册的 INT8 模板。",
                IdentityStore.GALLERY_COUNT, IdentityStore.GALLERY_ACCEPTANCE, IdentityStore.GALLERY_MINIMUM_GAP,
                IdentityStore.ACCEPTANCE, IdentityStore.MINIMUM_GAP);
        showSimpleMessageDialog("LFW 实验模板库", msg,
                enabled ? "停用实验库" : "启用实验库", () -> {
                    identities.setGalleryEnabled(!enabled);
                    updateModeBadge();
                    toast(enabled ? "已停用 LFW 实验模板库" : "已启用 LFW 实验模板库");
                }, "取消", null);
    }

    private void show(String title, String caption, StatusKind kind) {
        setText(outcome, title);
        setText(detail, caption);
        if (currentStatusKind != kind) {
            currentStatusKind = kind;
        }
        applyStatusTint();
    }

    // ==================== Camera Live Freeze-Frame Enrollment ====================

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

        LinearLayout body = column();
        body.setPadding(dp(20), dp(10), dp(20), dp(6));
        TextView tip = label("仅在本人知情同意后采集。请保持单人入镜，系统将在捕获通过活体检测的画面后定格预览，经您二次确认再存入本机。",
                13f, theme.textSecondary, false);
        tip.setLineSpacing(dp(3.5f), 1f);
        body.addView(tip, new LinearLayout.LayoutParams(-1, -2));

        EditText input = themedInput("输入姓名或学号（1~30 字符）");
        addWithMargin(body, input, 12, 4);

        AlertDialog dialog = buildThemedDialog("同意并采集人脸", body,
                "同意并开始采集", null, "取消", null, null, null);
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
        setText(enrollBannerText, "正在采集「" + name + "」· 请单人正视镜头，活体通过后自动定格");
        setText(quickEnrollChip, "取消采集");
        enrollBanner.setVisibility(View.VISIBLE);
        enrollBanner.setAlpha(0f);
        enrollBanner.animate().alpha(1f).setDuration(200L).start();
        updateBackHandler();
        toast("请单人正对前摄，等待活体通过后自动定格");
    }

    private void clearEnrollment() {
        enrollment = null;
        if (pipeline != null) pipeline.setCaptureRequested(false);
        if (enrollBanner != null) enrollBanner.setVisibility(View.GONE);
        if (quickEnrollChip != null) setText(quickEnrollChip, "注册人脸");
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
        container.setPadding(dp(20), dp(12), dp(20), dp(4));

        FrameLayout frameBox = new FrameLayout(this);
        GradientDrawable frameBg = shape(theme.baseColor, 16);
        frameBg.setStroke(dp(1), theme.border);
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
                name, sample.config.int8() ? "EdgeFace-XXS INT8" : "EdgeFace-XXS FP32",
                sample.score * 100f, sample.stableLive), 13, theme.textSecondary, false);
        summary.setLineSpacing(dp(4), 1f);
        addWithMargin(container, summary, 12, 0);

        final boolean[] decided = {false};
        AlertDialog dialog = buildThemedDialog("定格照片确认", container,
                "确认使用并注册", () -> {
                    decided[0] = true;
                    Bitmap toRecycle = pendingSnapshot;
                    pendingSnapshot = null;
                    recycleBitmap(toRecycle);
                    disk.execute(() -> {
                        String message = identities.enroll(name, embedding, sample.config.int8());
                        main.post(() -> { if (!isDestroyed()) toast(message); });
                    });
                },
                "取消", () -> {
                    decided[0] = true;
                    recyclePendingSnapshot();
                    toast("已放弃本次定格照片");
                },
                "重新采集", () -> {
                    decided[0] = true;
                    recyclePendingSnapshot();
                    if (isMainStage() && foreground) startEnrollmentCapture(name);
                });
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

    private void recyclePhotoPreview() {
        recycleBitmap(photoPreviewBitmap);
        photoPreviewBitmap = null;
    }

    private static void recycleBitmap(Bitmap bitmap) {
        if (bitmap != null && !bitmap.isRecycled()) bitmap.recycle();
    }

    // ==================== Template Management & Experiment Config ====================

    private void manageTemplates() {
        boolean int8 = config.int8();
        String[] names = identities.names(int8).toArray(new String[0]);
        String modelTag = int8 ? "INT8" : "FP32";
        String title = modelTag + " 本机模板（" + names.length + "）";
        if (names.length == 0) {
            showSimpleMessageDialog(title, "当前 " + modelTag + " 模型下暂无已注册人脸模板。\n可通过前摄活体定格或相册识别结果弹窗录入。",
                    "关闭", null, null, null);
            return;
        }
        showThemedListDialog(title, names, -1, index -> {
            String name = names[index];
            showSimpleMessageDialog("删除「" + name + "」？", "删除后需要重新注册才能匹配此模板。",
                    "删除", () -> disk.execute(() -> {
                        boolean removed = identities.delete(name, int8);
                        main.post(() -> { if (!isDestroyed()) toast(removed ? "已删除模板「" + name + "」" : "删除失败"); });
                    }), "取消", null);
        }, "清空全部", () -> showSimpleMessageDialog("清空所有 " + modelTag + " 模板？",
                "将删除本机保存的全部 " + names.length + " 个人脸模板，此操作不可恢复。",
                "确认清空", () -> disk.execute(() -> {
                    int removed = identities.clearAll(int8);
                    main.post(() -> { if (!isDestroyed()) toast("已清空 " + removed + " 个模板"); });
                }), "取消", null));
    }

    private void openQuickConfigMenu() {
        String[] items = {
                "进程模式：" + (config.remote() ? "双进程 (:inference)" : "单进程"),
                "模型线程：" + config.threads() + " 线程",
                "在途上限：" + config.capacity(),
                "识别模型：" + (config.int8() ? "EdgeFace-XXS INT8" : "EdgeFace-XXS FP32")
        };
        showThemedListDialog("快捷实验配置", items, -1, this::configure, null, null);
    }

    private void configure(int field) {
        String[][] labels = {
                {"单进程（主进程本地推理）", "双进程（Binder IPC :inference）"},
                {"1 线程", "2 线程（默认）", "4 线程"},
                {"1 · 忙时丢帧（低延迟）", "4 · 短队列", "12 · 长队列"},
                {"EdgeFace-XXS FP32 · 基线", "EdgeFace-XXS INT8 · 量化"}
        };
        int[] threads = {1, 2, 4}, capacities = {1, 4, 12};
        int checked = switch (field) {
            case 0 -> config.remote() ? 1 : 0;
            case 1 -> config.threads() == 1 ? 0 : config.threads() == 2 ? 1 : 2;
            case 2 -> config.capacity() == 1 ? 0 : config.capacity() == 4 ? 1 : 2;
            default -> config.int8() ? 1 : 0;
        };
        showThemedListDialog(CONFIG_NAMES[field], labels[field], checked, item -> {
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
            show("正在应用新配置", "相机继续运行", StatusKind.MUTED);
            updateDashboard();
        }, null, null);
    }

    private void updateModeBadge() {
        if (modeBadge == null) return;
        String text = (config.remote() ? "双进程" : "单进程") + " · "
                + (config.int8() ? "INT8" : "FP32")
                + (!config.int8() && identities.galleryEnabled() ? "+LFW" : "")
                + " · " + config.threads() + "T";
        setText(modeBadge, text);
    }

    private void showDashboard(boolean show) {
        dashboard.setVisibility(show ? View.VISIBLE : View.GONE);
        home.setVisibility(show ? View.INVISIBLE : View.VISIBLE);
        home.setImportantForAccessibility(show ? View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
                : View.IMPORTANT_FOR_ACCESSIBILITY_AUTO);
        setText(pageTitle, show ? "系统状态与实验面板" : "眸界智识");
        setText(quickLabChip, show ? "实时预览" : "实验面板");
        syncHaloPulse();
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

    // ==================== Top-Right Themed Dropdown Menu ====================

    private void showTopRightMenu() {
        if (menuPopup != null && menuPopup.isShowing()) {
            menuPopup.dismiss();
            return;
        }
        LinearLayout menuCard = column();
        GradientDrawable bg = shape(theme.menuBg, 18);
        bg.setStroke(dp(1), theme.borderStrong);
        menuCard.setBackground(bg);
        menuCard.setPadding(dp(8), dp(8), dp(8), dp(8));

        boolean onDashboard = dashboard.isShown();
        int templateCount = identities.count(config.int8());
        UiTheme other = theme.toggle();

        addMenuItem(menuCard,
                enrollment == null ? "注册人脸" : "取消当前采集",
                enrollment == null ? "单人活体通过后定格照片并确认注册" : "中止等待采集状态",
                enrollment == null ? theme.success : theme.danger,
                this::promptEnrollment);
        addMenuDivider(menuCard);
        addMenuItem(menuCard,
                "从相册识别",
                "自动锁定照片中最大人脸匹配或录入本机",
                theme.secondaryAccent,
                this::pickPhoto);
        addMenuDivider(menuCard);
        addMenuItem(menuCard,
                "本机模板管理（" + templateCount + "）",
                "查看、删除或清空本地人脸模板",
                theme.textPrimary,
                this::manageTemplates);
        addMenuDivider(menuCard);
        addMenuItem(menuCard,
                "LFW 实验模板库",
                config.int8() ? "切换至 FP32 后可用（" + IdentityStore.GALLERY_COUNT + " 身份）"
                        : (identities.galleryEnabled() ? "已启用 · " + IdentityStore.GALLERY_COUNT + " 个校准身份" : "已停用 · 仅匹配本机"),
                theme.textPrimary,
                this::showGallerySetting);
        addMenuDivider(menuCard);
        addMenuItem(menuCard,
                onDashboard ? "返回实时识别预览" : "系统状态与实验面板",
                onDashboard ? "回到前置摄像头实时画面" : "进程 PID、IPC 时延、信号量与 CSV 导出",
                theme.accentBright,
                () -> showDashboard(!onDashboard));
        addMenuDivider(menuCard);
        addMenuItem(menuCard,
                "快捷实验配置",
                (config.remote() ? "双进程" : "单进程") + " · " + config.threads() + " 线程 · 在途 "
                        + config.capacity() + " · " + (config.int8() ? "INT8" : "FP32"),
                theme.textPrimary,
                this::openQuickConfigMenu);
        addMenuDivider(menuCard);
        addMenuItem(menuCard,
                "切换为「" + other.title + "」主题",
                "当前：" + theme.title + "（" + theme.subtitle + "）",
                theme.accent,
                () -> selectTheme(other));
        addMenuDivider(menuCard);
        addMenuItem(menuCard,
                "功能导览与主题页",
                "查看功能简介或预览切换双主题",
                theme.textSecondary,
                this::enterIntroHub);
        addMenuDivider(menuCard);
        addMenuItem(menuCard,
                "重播欢迎页",
                "重新展示逐字打字启动欢迎画面",
                theme.textSecondary,
                this::replayWelcome);

        ScrollView menuScroll = new ScrollView(this);
        menuScroll.setVerticalScrollBarEnabled(false);
        menuScroll.addView(menuCard, new ScrollView.LayoutParams(-1, -2));

        menuScroll.setAlpha(0f);
        menuScroll.setScaleX(0.94f);
        menuScroll.setScaleY(0.94f);
        menuScroll.setTranslationY(-dp(8));

        PopupWindow popup = new PopupWindow(menuScroll, dp(264), ViewGroup.LayoutParams.WRAP_CONTENT, true);
        popup.setBackgroundDrawable(new ColorDrawable(0x00000000));
        popup.setOutsideTouchable(true);
        popup.setElevation(dp(16));
        popup.setOnDismissListener(() -> {
            if (menuPopup == popup) menuPopup = null;
            updateBackHandler();
        });
        menuPopup = popup;
        updateBackHandler();
        popup.showAsDropDown(menuButton, menuButton.getWidth() - dp(264), dp(8));
        menuScroll.animate()
                .alpha(1f)
                .scaleX(1f)
                .scaleY(1f)
                .translationY(0f)
                .setDuration(170L)
                .setInterpolator(new DecelerateInterpolator(1.5f))
                .start();
    }

    private void addMenuItem(LinearLayout parent, String title, String subtitle, int titleColor, Runnable action) {
        LinearLayout item = column();
        item.setPadding(dp(12), dp(8), dp(12), dp(8));
        GradientDrawable normal = shape(0x00000000, 10);
        item.setBackground(new RippleDrawable(ColorStateList.valueOf(theme.ripple), normal, shape(0xffffffff, 10)));
        TextView titleView = label(title, 13.8f, titleColor, true);
        TextView subView = label(subtitle, 11.2f, theme.textSecondary, false);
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
        divider.setBackgroundColor(theme.divider);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, dp(1));
        lp.setMargins(dp(10), dp(1), dp(10), dp(1));
        parent.addView(divider, lp);
    }

    // ==================== Full UI Tree Construction ====================

    private void buildUi() {
        boolean landscape = getResources().getConfiguration().orientation == Configuration.ORIENTATION_LANDSCAPE;
        dashboardCards.clear();
        dashboardHeadings.clear();
        introFeatureBadges.clear();
        introFeatureTitles.clear();
        introFeatureDescs.clear();
        introDividers.clear();

        rootContainer = new FrameLayout(this);
        rootContainer.setBackgroundColor(theme.baseColor);

        bgSkyView = new ImageView(this);
        bgSkyView.setImageResource(UiTheme.SKY_STAR.backgroundRes);
        bgSkyView.setScaleType(ImageView.ScaleType.CENTER_CROP);
        bgSkyView.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        rootContainer.addView(bgSkyView, new FrameLayout.LayoutParams(-1, -1));

        bgMoonView = new ImageView(this);
        bgMoonView.setImageResource(UiTheme.WATER_MOON.backgroundRes);
        bgMoonView.setScaleType(ImageView.ScaleType.CENTER_CROP);
        bgMoonView.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        rootContainer.addView(bgMoonView, new FrameLayout.LayoutParams(-1, -1));

        scrimView = new View(this);
        rootContainer.addView(scrimView, new FrameLayout.LayoutParams(-1, -1));

        particlesView = new AtmosphericParticlesView(this, theme);
        rootContainer.addView(particlesView, new FrameLayout.LayoutParams(-1, -1));

        welcomeView = buildWelcomeView();
        rootContainer.addView(welcomeView, new FrameLayout.LayoutParams(-1, -1));

        introView = buildIntroView();
        rootContainer.addView(introView, new FrameLayout.LayoutParams(-1, -1));

        mainShell = buildMainShell(landscape);
        rootContainer.addView(mainShell, new FrameLayout.LayoutParams(-1, -1));

        setContentView(rootContainer);
        ViewCompat.requestApplyInsets(rootContainer);
    }

    private FrameLayout buildWelcomeView() {
        FrameLayout wrapper = new FrameLayout(this);
        wrapper.setClickable(true);
        wrapper.setOnClickListener(v -> onWelcomeScreenTapped());

        LinearLayout centerCol = column();
        centerCol.setGravity(Gravity.CENTER);
        int padH = dp(28);
        ViewCompat.setOnApplyWindowInsetsListener(wrapper, (view, insets) -> {
            Insets bars = insets.getInsets(WindowInsetsCompat.Type.systemBars() | WindowInsetsCompat.Type.displayCutout());
            centerCol.setPadding(bars.left + padH, bars.top + dp(24), bars.right + padH, bars.bottom + dp(32));
            return insets;
        });

        welcomeTitleView = label("", 31f, theme.textPrimary, true);
        welcomeTitleView.setGravity(Gravity.CENTER);
        welcomeTitleView.setLetterSpacing(0.14f);
        centerCol.addView(welcomeTitleView, new LinearLayout.LayoutParams(-1, -2));

        welcomeSubGroup = new LinearLayout(this);
        welcomeSubGroup.setOrientation(LinearLayout.HORIZONTAL);
        welcomeSubGroup.setGravity(Gravity.CENTER);
        welcomeSubGroup.setAlpha(0f);

        welcomeLineLeft = new View(this);
        welcomeSubGroup.addView(welcomeLineLeft, new LinearLayout.LayoutParams(dp(26), dp(1)));

        welcomeSubText = label("星月映眸 · 端侧智识", 13f, theme.accentBright, false);
        welcomeSubText.setLetterSpacing(0.18f);
        LinearLayout.LayoutParams subTextLp = new LinearLayout.LayoutParams(-2, -2);
        subTextLp.setMargins(dp(12), 0, dp(12), 0);
        welcomeSubGroup.addView(welcomeSubText, subTextLp);

        welcomeLineRight = new View(this);
        welcomeSubGroup.addView(welcomeLineRight, new LinearLayout.LayoutParams(dp(26), dp(1)));

        addWithMargin(centerCol, welcomeSubGroup, 16, 0);

        welcomeEnterBtn = new Button(this);
        welcomeEnterBtn.setText("点击进入");
        welcomeEnterBtn.setAllCaps(false);
        welcomeEnterBtn.setTextSize(15f);
        welcomeEnterBtn.setTypeface(Typeface.DEFAULT, Typeface.BOLD);
        welcomeEnterBtn.setLetterSpacing(0.12f);
        welcomeEnterBtn.setPadding(dp(34), dp(12), dp(34), dp(12));
        welcomeEnterBtn.setMinimumHeight(dp(48));
        welcomeEnterBtn.setMinHeight(dp(48));
        welcomeEnterBtn.setStateListAnimator(null);
        welcomeEnterBtn.setAlpha(0f);
        attachPressScale(welcomeEnterBtn);
        welcomeEnterBtn.setOnClickListener(v -> enterIntroHub());

        LinearLayout.LayoutParams btnLp = new LinearLayout.LayoutParams(-2, -2);
        btnLp.gravity = Gravity.CENTER_HORIZONTAL;
        btnLp.topMargin = dp(46);
        centerCol.addView(welcomeEnterBtn, btnLp);

        wrapper.addView(centerCol, new FrameLayout.LayoutParams(-1, -1));
        return wrapper;
    }

    private ScrollView buildIntroView() {
        LinearLayout page = column();
        int padH = dp(18);
        ViewCompat.setOnApplyWindowInsetsListener(page, (view, insets) -> {
            Insets bars = insets.getInsets(WindowInsetsCompat.Type.systemBars() | WindowInsetsCompat.Type.displayCutout());
            view.setPadding(bars.left + padH, bars.top + dp(18), bars.right + padH, bars.bottom + dp(24));
            return insets;
        });

        // Top editorial header
        LinearLayout topRow = new LinearLayout(this);
        topRow.setGravity(Gravity.CENTER_VERTICAL);
        introTitle = label("眸界智识", 26f, theme.textPrimary, true);
        introTitle.setLetterSpacing(0.06f);
        topRow.addView(introTitle, new LinearLayout.LayoutParams(0, -2, 1));
        introThemeBadge = pill("当前意境 · " + theme.title, theme.accentBright, theme.pillBgAccent);
        topRow.addView(introThemeBadge, new LinearLayout.LayoutParams(-2, -2));
        page.addView(topRow, new LinearLayout.LayoutParams(-1, -2));

        introLead = label("轻量化端侧人脸检测、活体防伪与身份识别 · 全流程本机离线运行", 13f, theme.textSecondary, false);
        addWithMargin(page, introLead, 6, 0);

        // Theme Switcher Section Card
        introThemeSectionCard = column();
        introThemeSectionCard.setPadding(dp(15), dp(14), dp(15), dp(15));
        introThemeHeading = label("意境主题切换", 16f, theme.textPrimary, true);
        introThemeSectionCard.addView(introThemeHeading, new LinearLayout.LayoutParams(-1, -2));
        introThemeHint = label("选择偏好的背景画卷与视觉色调，全局界面与扫描取景框将同步焕新", 12.2f, theme.textSecondary, false);
        addWithMargin(introThemeSectionCard, introThemeHint, 3, 10);

        LinearLayout themeRow = new LinearLayout(this);
        themeRow.setOrientation(LinearLayout.HORIZONTAL);

        skyOptionCard = buildThemeChoiceCard(UiTheme.SKY_STAR, true);
        moonOptionCard = buildThemeChoiceCard(UiTheme.WATER_MOON, false);

        LinearLayout.LayoutParams leftLp = new LinearLayout.LayoutParams(0, -2, 1);
        leftLp.setMarginEnd(dp(6));
        LinearLayout.LayoutParams rightLp = new LinearLayout.LayoutParams(0, -2, 1);
        rightLp.setMarginStart(dp(6));
        themeRow.addView(skyOptionCard, leftLp);
        themeRow.addView(moonOptionCard, rightLp);
        introThemeSectionCard.addView(themeRow, new LinearLayout.LayoutParams(-1, -2));
        addWithMargin(page, introThemeSectionCard, 16, 0);

        // Feature Overview Section Card
        introFeatureSectionCard = column();
        introFeatureSectionCard.setPadding(dp(15), dp(14), dp(15), dp(14));
        introFeatureHeading = label("核心功能简介", 16f, theme.textPrimary, true);
        introFeatureSectionCard.addView(introFeatureHeading, new LinearLayout.LayoutParams(-1, -2));

        addIntroFeatureRow(introFeatureSectionCard,
                "实时最大人脸追踪与识别",
                "部署 SCRFD-500M-KPS 与 EdgeFace-XXS，多人同框自动锁定面积最大人脸，内置 5,727 人校准实验库。",
                true);
        addIntroFeatureRow(introFeatureSectionCard,
                "双进程活体防伪门控",
                "MiniFASNetV2 运行于独立 :inference 进程，通过 Binder Messenger 通信并结合连续帧平滑抵御照片/屏幕翻拍。",
                true);
        addIntroFeatureRow(introFeatureSectionCard,
                "活体定格注册与相册识别",
                "前摄采集通过活体后自动快门定格、二次确认入库；支持相册静态图片离线多人脸检测匹配及一键录入本机模板。",
                true);
        addIntroFeatureRow(introFeatureSectionCard,
                "操作系统机制实时观测",
                "可视化观测 Semaphore 背压限流、多线程池、IPC 断连重连恢复与分阶段耗时曲线，支持导出逐帧 CSV 实验数据。",
                false);

        View privacyDivider = new View(this);
        introDividers.add(privacyDivider);
        addWithMargin(introFeatureSectionCard, privacyDivider, 10, 8);
        privacyDivider.getLayoutParams().height = dp(1);

        introPrivacyNote = label("隐私说明：仅在点击下方「直接使用」后按需调用前置摄像头，所有图像与特征向量均留存在本机沙盒，不作任何网络上传。",
                11.8f, theme.textSecondary, false);
        introPrivacyNote.setLineSpacing(dp(3), 1f);
        introFeatureSectionCard.addView(introPrivacyNote, new LinearLayout.LayoutParams(-1, -2));

        addWithMargin(page, introFeatureSectionCard, 14, 0);

        introDirectUseBtn = gradientPrimaryButton("直接使用", this::enterRecognition);
        addWithMargin(page, introDirectUseBtn, 18, 6);

        return scroll(page);
    }

    private LinearLayout buildThemeChoiceCard(UiTheme target, boolean isSky) {
        LinearLayout card = column();
        card.setPadding(dp(10), dp(10), dp(10), dp(11));
        card.setClickable(true);
        attachPressScale(card);
        card.setOnClickListener(v -> selectTheme(target));

        FrameLayout thumbFrame = new FrameLayout(this);
        GradientDrawable thumbClip = shape(target.baseColor, 12);
        thumbFrame.setBackground(thumbClip);
        thumbFrame.setClipToOutline(true);

        ImageView thumb = new ImageView(this);
        thumb.setImageResource(target.backgroundRes);
        thumb.setScaleType(ImageView.ScaleType.CENTER_CROP);
        thumbFrame.addView(thumb, new FrameLayout.LayoutParams(-1, dp(74)));
        card.addView(thumbFrame, new LinearLayout.LayoutParams(-1, dp(74)));

        LinearLayout titleRow = new LinearLayout(this);
        titleRow.setGravity(Gravity.CENTER_VERTICAL);
        TextView titleView = label(target.title, 15.5f, theme.textPrimary, true);
        titleRow.addView(titleView, new LinearLayout.LayoutParams(0, -2, 1));
        TextView tagView = pill("点击切换", theme.accentBright, theme.pillBgAccent);
        titleRow.addView(tagView, new LinearLayout.LayoutParams(-2, -2));
        addWithMargin(card, titleRow, 9, 0);

        TextView subView = label(target.subtitle, 11.8f, theme.textSecondary, false);
        addWithMargin(card, subView, 3, 0);

        if (isSky) {
            skyOptionTitle = titleView;
            skyOptionSub = subView;
            skyOptionTag = tagView;
        } else {
            moonOptionTitle = titleView;
            moonOptionSub = subView;
            moonOptionTag = tagView;
        }
        return card;
    }

    private void addIntroFeatureRow(LinearLayout parent, String title, String desc, boolean withDivider) {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.TOP);

        TextView numBadge = pill("01", theme.accentBright, theme.pillBgAccent);
        introFeatureBadges.add(numBadge);
        LinearLayout.LayoutParams badgeLp = new LinearLayout.LayoutParams(-2, -2);
        badgeLp.topMargin = dp(1);
        badgeLp.setMarginEnd(dp(10));
        row.addView(numBadge, badgeLp);

        LinearLayout textCol = column();
        TextView titleTv = label(title, 14f, theme.textPrimary, true);
        TextView descTv = label(desc, 12.2f, theme.textSecondary, false);
        descTv.setLineSpacing(dp(3), 1f);
        introFeatureTitles.add(titleTv);
        introFeatureDescs.add(descTv);
        textCol.addView(titleTv, new LinearLayout.LayoutParams(-1, -2));
        addWithMargin(textCol, descTv, 3, 0);
        row.addView(textCol, new LinearLayout.LayoutParams(0, -2, 1));

        addWithMargin(parent, row, 11, 0);
        if (withDivider) {
            View div = new View(this);
            introDividers.add(div);
            LinearLayout.LayoutParams dlp = new LinearLayout.LayoutParams(-1, dp(1));
            dlp.topMargin = dp(10);
            parent.addView(div, dlp);
        }
    }

    private LinearLayout buildMainShell(boolean landscape) {
        LinearLayout shell = column();
        int spacing = dp(16);
        ViewCompat.setOnApplyWindowInsetsListener(shell, (view, insets) -> {
            Insets bars = insets.getInsets(WindowInsetsCompat.Type.systemBars() | WindowInsetsCompat.Type.displayCutout());
            view.setPadding(bars.left + spacing, bars.top, bars.right + spacing, bars.bottom + dp(10));
            return insets;
        });

        LinearLayout header = new LinearLayout(this);
        header.setGravity(Gravity.CENTER_VERTICAL);
        header.setPadding(0, dp(10), 0, dp(10));

        LinearLayout titleCol = column();
        pageTitle = label("眸界智识", 21.5f, theme.textPrimary, true);
        ViewCompat.setAccessibilityHeading(pageTitle, true);
        titleCol.addView(pageTitle, new LinearLayout.LayoutParams(-2, -2));

        LinearLayout subBadges = new LinearLayout(this);
        subBadges.setGravity(Gravity.CENTER_VERTICAL);
        offlineTag = pill("离线端侧推理", theme.success, theme.pillBgSuccess);
        subBadges.addView(offlineTag);

        modeBadge = actionPill("双进程 · FP32+LFW · 2T", theme.accentBright, theme.pillBgAccent, this::openQuickConfigMenu);
        LinearLayout.LayoutParams modeLp = new LinearLayout.LayoutParams(-2, -2);
        modeLp.setMarginStart(dp(6));
        subBadges.addView(modeBadge, modeLp);
        addWithMargin(titleCol, subBadges, 4, 0);

        header.addView(titleCol, new LinearLayout.LayoutParams(0, -2, 1));

        themeSwitchChip = actionPill("✦ " + theme.title, theme.accentBright, theme.cardAlt,
                () -> selectTheme(theme.toggle()));
        LinearLayout.LayoutParams themeLp = new LinearLayout.LayoutParams(-2, -2);
        themeLp.setMarginEnd(dp(8));
        header.addView(themeSwitchChip, themeLp);

        menuButton = compactMenuButton();
        header.addView(menuButton, new LinearLayout.LayoutParams(-2, -2));
        shell.addView(header, new LinearLayout.LayoutParams(-1, -2));

        FrameLayout pages = new FrameLayout(this);
        shell.addView(pages, new LinearLayout.LayoutParams(-1, 0, 1));
        home = buildHome(landscape);
        pages.addView(home, new FrameLayout.LayoutParams(-1, -1));
        dashboard = buildDashboard();
        pages.addView(dashboard, new FrameLayout.LayoutParams(-1, -1));
        return shell;
    }

    private View buildHome(boolean landscape) {
        LinearLayout body = column();
        body.setOrientation(landscape ? LinearLayout.HORIZONTAL : LinearLayout.VERTICAL);

        cameraStage = new FrameLayout(this);
        cameraStage.setClipToOutline(true);
        LinearLayout.LayoutParams stageSize = landscape
                ? new LinearLayout.LayoutParams(0, -1, 1) : new LinearLayout.LayoutParams(-1, 0, 1);
        body.addView(cameraStage, stageSize);

        preview = new PreviewView(this);
        preview.setScaleType(PreviewView.ScaleType.FILL_CENTER);
        preview.setImplementationMode(PreviewView.ImplementationMode.COMPATIBLE);
        preview.addOnLayoutChangeListener((v, left, top, right, bottom, oldLeft, oldTop, oldRight, oldBottom) -> {
            if (isMainStage() && foreground && right > left && bottom > top
                    && (analysis == null || right - left != boundWidth || bottom - top != boundHeight)) {
                preview.post(this::bindCamera);
            }
        });
        cameraStage.addView(preview, new FrameLayout.LayoutParams(-1, -1));

        overlay = new FaceOverlay(this, preview);
        overlay.setTheme(theme);
        cameraStage.addView(overlay, new FrameLayout.LayoutParams(-1, -1));

        shutterFlash = new View(this);
        shutterFlash.setBackgroundColor(0xffffffff);
        shutterFlash.setAlpha(0f);
        shutterFlash.setVisibility(View.GONE);
        cameraStage.addView(shutterFlash, new FrameLayout.LayoutParams(-1, -1));

        LinearLayout topHud = new LinearLayout(this);
        topHud.setGravity(Gravity.CENTER_VERTICAL);
        topHud.setPadding(dp(12), dp(12), dp(12), 0);
        liveBadge = pill("前置活体门控", theme.textPrimary, theme.hudPillBg);
        topHud.addView(liveBadge);
        View spacer = new View(this);
        topHud.addView(spacer, new LinearLayout.LayoutParams(0, 1, 1));
        latencyBadge = pill("待机中", theme.accentBright, theme.hudPillBg);
        topHud.addView(latencyBadge);
        cameraStage.addView(topHud, new FrameLayout.LayoutParams(-1, -2, Gravity.TOP));

        enrollBanner = new LinearLayout(this);
        enrollBanner.setGravity(Gravity.CENTER_VERTICAL);
        enrollBanner.setPadding(dp(12), dp(8), dp(10), dp(8));
        enrollBannerText = label("正在采集 · 请正视镜头", 12.5f, theme.textPrimary, true);
        enrollBannerText.setSingleLine(true);
        enrollBannerText.setEllipsize(TextUtils.TruncateAt.END);
        enrollBanner.addView(enrollBannerText, new LinearLayout.LayoutParams(0, -2, 1));
        enrollCancelChip = actionPill("取消", theme.danger, theme.pillBgDanger, () -> {
            clearEnrollment();
            toast("已取消人脸采集");
        });
        LinearLayout.LayoutParams cancelLp = new LinearLayout.LayoutParams(-2, -2);
        cancelLp.setMarginStart(dp(8));
        enrollBanner.addView(enrollCancelChip, cancelLp);
        enrollBanner.setVisibility(View.GONE);
        FrameLayout.LayoutParams bannerLp = new FrameLayout.LayoutParams(-1, -2, Gravity.BOTTOM);
        bannerLp.setMargins(dp(12), 0, dp(12), dp(12));
        cameraStage.addView(enrollBanner, bannerLp);

        LinearLayout statusPanel = column();
        statusGlassCard = column();
        statusGlassCard.setPadding(dp(14), dp(13), dp(14), dp(13));

        LinearLayout resultLine = new LinearLayout(this);
        resultLine.setGravity(Gravity.CENTER_VERTICAL);

        FrameLayout dotBox = new FrameLayout(this);
        statusHalo = new View(this);
        statusHalo.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        statusHalo.setAlpha(0f);
        dotBox.addView(statusHalo, new FrameLayout.LayoutParams(dp(14), dp(14), Gravity.CENTER));
        statusDot = new View(this);
        statusDot.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        dotBox.addView(statusDot, new FrameLayout.LayoutParams(dp(10), dp(10), Gravity.CENTER));

        LinearLayout.LayoutParams dotBoxLp = new LinearLayout.LayoutParams(dp(20), dp(20));
        dotBoxLp.setMarginEnd(dp(8));
        resultLine.addView(dotBox, dotBoxLp);

        outcome = label("等待摄像头", 17.5f, theme.textPrimary, true);
        outcome.setSingleLine(true);
        outcome.setEllipsize(TextUtils.TruncateAt.END);
        resultLine.addView(outcome, new LinearLayout.LayoutParams(0, -2, 1));
        statusGlassCard.addView(resultLine, new LinearLayout.LayoutParams(-1, -2));

        detail = label("相机就绪后会自动开始检测与识别", 13, theme.textSecondary, false);
        detail.setLines(2);
        detail.setEllipsize(TextUtils.TruncateAt.END);
        addWithMargin(statusGlassCard, detail, 5, 0);

        // Sleek quick-action pill strip for fast live demo operation
        LinearLayout quickRow = new LinearLayout(this);
        quickRow.setGravity(Gravity.CENTER_VERTICAL);
        quickEnrollChip = actionPill("注册人脸", theme.success, theme.pillBgSuccess, this::promptEnrollment);
        quickPhotoChip = actionPill("相册识别", theme.secondaryAccent, theme.pillBgSecondary, this::pickPhoto);
        quickLabChip = actionPill("实验面板", theme.accentBright, theme.pillBgAccent, () -> showDashboard(true));
        quickRow.addView(quickEnrollChip, new LinearLayout.LayoutParams(-2, -2));
        LinearLayout.LayoutParams qpLp = new LinearLayout.LayoutParams(-2, -2);
        qpLp.setMarginStart(dp(8));
        quickRow.addView(quickPhotoChip, qpLp);
        View qSpacer = new View(this);
        quickRow.addView(qSpacer, new LinearLayout.LayoutParams(0, 1, 1));
        quickRow.addView(quickLabChip, new LinearLayout.LayoutParams(-2, -2));
        addWithMargin(statusGlassCard, quickRow, 9, 0);

        statusPanel.addView(statusGlassCard, new LinearLayout.LayoutParams(-1, -2));

        permissionButton = gradientPrimaryButton("授权相机", this::askPermission);
        permissionButton.setVisibility(View.GONE);
        addWithMargin(statusPanel, permissionButton, 10, 0);

        if (landscape) {
            LinearLayout.LayoutParams rightSize = new LinearLayout.LayoutParams(0, -1, .82f);
            rightSize.setMarginStart(dp(12));
            body.addView(statusPanel, rightSize);
            return body;
        }
        addWithMargin(body, statusPanel, 12, 0);
        return body;
    }

    private ScrollView buildDashboard() {
        LinearLayout board = column();

        backToPreviewBtn = button("← 返回实时人脸预览", () -> showDashboard(false), false);
        board.addView(backToPreviewBtn, new LinearLayout.LayoutParams(-1, -2));

        LinearLayout settings = dashboardCard();
        dashboardHeading(settings, "实验配置");
        for (int i = 0; i < configButtons.length; i++) {
            final int field = i;
            configButtons[i] = button(CONFIG_NAMES[i], () -> configure(field), false);
        }
        addWithMargin(settings, row(configButtons[0], configButtons[1]), 9, 8);
        settings.addView(row(configButtons[2], configButtons[3]), new LinearLayout.LayoutParams(-1, -2));
        addWithMargin(board, settings, 10, 0);

        LinearLayout records = dashboardCard();
        dashboardHeading(records, "实验记录");
        exportCsvBtn = button("导出 CSV", this::exportMetrics, true);
        newRecordBtn = button("新建记录", this::confirmNewRecording, false);
        addWithMargin(records, row(exportCsvBtn, newRecordBtn), 9, 0);
        addWithMargin(board, records, 10, 0);

        LinearLayout timingCard = dashboardCard();
        dashboardHeading(timingCard, "帧率与分阶段耗时");
        stageBar = new StageBarView(this, theme);
        addWithMargin(timingCard, stageBar, 8, 2);

        LinearLayout legendRow = new LinearLayout(this);
        legendRow.setGravity(Gravity.CENTER_VERTICAL);
        String[] stageNames = {"检测", "裁剪", "活体", "识别"};
        int[] stageCols = {theme.accent, theme.secondaryAccent, theme.success, theme.warning};
        for (int i = 0; i < 4; i++) {
            View dot = new View(this);
            dot.setBackground(shape(stageCols[i], 4));
            legendDots[i] = dot;
            LinearLayout.LayoutParams dotLp = new LinearLayout.LayoutParams(dp(8), dp(8));
            dotLp.setMarginEnd(dp(4));
            legendRow.addView(dot, dotLp);
            TextView tv = label(stageNames[i], 11, theme.textSecondary, false);
            legendLabels[i] = tv;
            LinearLayout.LayoutParams tvLp = new LinearLayout.LayoutParams(-2, -2);
            tvLp.setMarginEnd(dp(12));
            legendRow.addView(tv, tvLp);
        }
        addWithMargin(timingCard, legendRow, 4, 4);

        latencyChart = new LatencySparklineView(this, theme);
        addWithMargin(timingCard, latencyChart, 4, 6);
        timingText = label("等待数据", 13, theme.textSecondary, false);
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
        addWithMargin(board, crashButton, 10, 14);

        ScrollView page = scroll(board);
        page.setClickable(true);
        return page;
    }

    private void confirmNewRecording() {
        showSimpleMessageDialog("开始新一轮记录？", "当前帧记录会清空。需要保留时，请先导出 CSV。",
                "开始", () -> {
                    metrics = new Metrics();
                    lateFrames = windowFrames = 0;
                    pipeline.start(config, metrics);
                    updateDashboard();
                    toast("已开始新一轮记录");
                }, "取消", null);
    }

    private void askPermission() {
        if (askedCameraPermission && !shouldShowRequestPermissionRationale(Manifest.permission.CAMERA)) {
            startActivity(new Intent(android.provider.Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                    Uri.fromParts("package", getPackageName(), null)));
        } else {
            requestCameraPermission();
        }
    }

    // ==================== Themed Dialog & Widget Helpers ====================

    private EditText themedInput(String hint) {
        EditText input = new EditText(this);
        input.setSingleLine(true);
        input.setHint(hint);
        input.setTextSize(14.5f);
        input.setTextColor(theme.textPrimary);
        input.setHintTextColor((theme.textSecondary & 0x00ffffff) | 0x99000000);
        input.setPadding(dp(14), dp(11), dp(14), dp(11));
        GradientDrawable bg = shape(theme.cardAlt, 12);
        bg.setStroke(dp(1), theme.borderStrong);
        input.setBackground(bg);
        return input;
    }

    private AlertDialog showSimpleMessageDialog(String title, String message,
                                                String posLabel, Runnable posAction,
                                                String negLabel, Runnable negAction) {
        LinearLayout body = column();
        body.setPadding(dp(20), dp(10), dp(20), dp(6));
        TextView tv = label(message, 13.5f, theme.textSecondary, false);
        tv.setLineSpacing(dp(4), 1f);
        body.addView(tv, new LinearLayout.LayoutParams(-1, -2));
        AlertDialog dialog = buildThemedDialog(title, body, posLabel, posAction, negLabel, negAction, null, null);
        dialog.show();
        return dialog;
    }

    private interface IndexConsumer { void accept(int index); }

    private void showThemedListDialog(String title, String[] items, int checkedIndex,
                                      IndexConsumer onSelect, String neutralLabel, Runnable neutralAction) {
        LinearLayout listCol = column();
        listCol.setPadding(dp(12), dp(8), dp(12), dp(4));

        final AlertDialog[] holder = new AlertDialog[1];
        for (int i = 0; i < items.length; i++) {
            final int idx = i;
            boolean selected = i == checkedIndex;
            LinearLayout row = new LinearLayout(this);
            row.setGravity(Gravity.CENTER_VERTICAL);
            row.setPadding(dp(14), dp(12), dp(14), dp(12));
            GradientDrawable rowBg = shape(selected ? theme.cardAlt : 0x00000000, 12);
            if (selected) rowBg.setStroke(dp(1), theme.borderStrong);
            row.setBackground(new RippleDrawable(ColorStateList.valueOf(theme.ripple), rowBg, shape(0xffffffff, 12)));

            TextView itemTv = label(items[i], 14f, selected ? theme.accentBright : theme.textPrimary, selected);
            row.addView(itemTv, new LinearLayout.LayoutParams(0, -2, 1));
            if (checkedIndex >= 0) {
                TextView mark = label(selected ? "●" : "○", 14f,
                        selected ? theme.accentBright : theme.textSecondary, true);
                row.addView(mark, new LinearLayout.LayoutParams(-2, -2));
            }
            row.setOnClickListener(v -> {
                if (holder[0] != null) holder[0].dismiss();
                onSelect.accept(idx);
            });
            listCol.addView(row, new LinearLayout.LayoutParams(-1, -2));
            if (i < items.length - 1) {
                View div = new View(this);
                div.setBackgroundColor(theme.divider);
                LinearLayout.LayoutParams dlp = new LinearLayout.LayoutParams(-1, dp(1));
                dlp.setMargins(dp(10), dp(2), dp(10), dp(2));
                listCol.addView(div, dlp);
            }
        }

        ScrollView scroll = new ScrollView(this);
        scroll.addView(listCol, new ScrollView.LayoutParams(-1, -2));
        AlertDialog dialog = buildThemedDialog(title, scroll, null, null, "关闭", null, neutralLabel, neutralAction);
        holder[0] = dialog;
        dialog.show();
    }

    private AlertDialog buildThemedDialog(String title, View content,
                                          String posLabel, Runnable posAction,
                                          String negLabel, Runnable negAction,
                                          String neuLabel, Runnable neuAction) {
        LinearLayout header = column();
        header.setPadding(dp(20), dp(18), dp(20), dp(4));
        TextView titleView = label(title, 17.5f, theme.textPrimary, true);
        header.addView(titleView, new LinearLayout.LayoutParams(-1, -2));

        AlertDialog.Builder builder = new AlertDialog.Builder(this)
                .setCustomTitle(header)
                .setView(content);
        if (posLabel != null) {
            builder.setPositiveButton(posLabel, (d, w) -> { if (posAction != null) posAction.run(); });
        }
        if (negLabel != null) {
            builder.setNegativeButton(negLabel, (d, w) -> { if (negAction != null) negAction.run(); });
        }
        if (neuLabel != null) {
            builder.setNeutralButton(neuLabel, (d, w) -> { if (neuAction != null) neuAction.run(); });
        }
        AlertDialog dialog = builder.create();
        dialog.setOnShowListener(d -> styleAlertDialogWindow(dialog));
        return dialog;
    }

    private void styleAlertDialogWindow(AlertDialog dialog) {
        if (dialog.getWindow() != null) {
            GradientDrawable winBg = shape(theme.dialogBg, 22);
            winBg.setStroke(dp(1.2f), theme.borderStrong);
            dialog.getWindow().setBackgroundDrawable(winBg);
        }
        Button pos = dialog.getButton(AlertDialog.BUTTON_POSITIVE);
        if (pos != null) {
            pos.setAllCaps(false);
            pos.setTextColor(theme.accentBright);
            pos.setTypeface(Typeface.DEFAULT, Typeface.BOLD);
        }
        Button neg = dialog.getButton(AlertDialog.BUTTON_NEGATIVE);
        if (neg != null) {
            neg.setAllCaps(false);
            neg.setTextColor(theme.textSecondary);
        }
        Button neu = dialog.getButton(AlertDialog.BUTTON_NEUTRAL);
        if (neu != null) {
            neu.setAllCaps(false);
            neu.setTextColor(theme.secondaryAccent);
            neu.setTypeface(Typeface.DEFAULT, Typeface.BOLD);
        }
    }

    private void styleGlassContainer(LinearLayout card, UiTheme t) {
        GradientDrawable background = new GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM, t.glassGradient);
        background.setCornerRadius(dp(20));
        background.setStroke(dp(1), t.border);
        card.setBackground(background);
    }

    private Button compactMenuButton() {
        Button btn = new Button(this);
        btn.setText("功能 ▾");
        btn.setTextSize(13.5f);
        btn.setAllCaps(false);
        btn.setTypeface(Typeface.DEFAULT, Typeface.BOLD);
        btn.setPadding(dp(14), dp(8), dp(14), dp(8));
        btn.setMinimumHeight(dp(38));
        btn.setMinHeight(dp(38));
        btn.setMinimumWidth(0);
        btn.setMinWidth(0);
        btn.setStateListAnimator(null);
        styleMenuButton(btn, theme);
        attachPressScale(btn);
        btn.setOnClickListener(v -> showTopRightMenu());
        return btn;
    }

    private void styleMenuButton(Button btn, UiTheme t) {
        btn.setTextColor(t.textPrimary);
        GradientDrawable fill = shape(t.cardAlt, 999);
        fill.setStroke(dp(1), t.borderStrong);
        btn.setBackground(new RippleDrawable(ColorStateList.valueOf(t.ripple), fill, null));
    }

    private Button gradientPrimaryButton(String value, Runnable action) {
        Button button = new Button(this);
        button.setText(value);
        button.setTextSize(15.5f);
        button.setAllCaps(false);
        button.setGravity(Gravity.CENTER);
        button.setTypeface(Typeface.DEFAULT, Typeface.BOLD);
        button.setLetterSpacing(0.06f);
        button.setMinimumHeight(dp(50));
        button.setMinHeight(dp(50));
        button.setPadding(dp(16), dp(11), dp(16), dp(11));
        button.setStateListAnimator(null);
        styleGradientButton(button, theme);
        attachPressScale(button);
        button.setOnClickListener(v -> action.run());
        return button;
    }

    private void styleGradientButton(Button button, UiTheme t) {
        button.setTextColor(t.onPrimaryBtn);
        GradientDrawable grad = new GradientDrawable(GradientDrawable.Orientation.LEFT_RIGHT,
                new int[]{t.btnStart, t.btnEnd});
        grad.setCornerRadius(dp(16));
        grad.setStroke(dp(1), t.borderStrong);
        button.setBackground(new RippleDrawable(ColorStateList.valueOf(0x40ffffff), grad, null));
    }

    private TextView actionPill(String text, int fg, int bg, Runnable action) {
        TextView view = label(text, 12, fg, true);
        view.setPadding(dp(11), dp(5), dp(11), dp(5));
        styleActionPill(view, fg, bg, (fg & 0xffffff) | 0x55000000);
        attachPressScale(view);
        view.setOnClickListener(v -> action.run());
        return view;
    }

    private void styleActionPill(TextView view, int fg, int bg, int strokeColor) {
        view.setTextColor(fg);
        GradientDrawable drawable = shape(bg, 999);
        if (strokeColor != 0) drawable.setStroke(dp(1), strokeColor);
        view.setBackground(new RippleDrawable(ColorStateList.valueOf((fg & 0xffffff) | 0x33000000), drawable, null));
    }

    private void stylePill(TextView view, String text, int fg, int bg, int strokeColor) {
        setText(view, text);
        view.setTextColor(fg);
        GradientDrawable drawable = shape(bg, 999);
        if (strokeColor != 0) drawable.setStroke(dp(1), strokeColor);
        view.setBackground(drawable);
    }

    private void attachPressScale(View view) {
        view.setOnTouchListener((v, event) -> {
            switch (event.getActionMasked()) {
                case MotionEvent.ACTION_DOWN ->
                        v.animate().scaleX(0.96f).scaleY(0.96f).setDuration(90L).start();
                case MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL ->
                        v.animate().scaleX(1f).scaleY(1f).setDuration(140L).start();
                default -> {}
            }
            return false;
        });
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

    private LinearLayout dashboardCard() {
        LinearLayout card = column();
        card.setPadding(dp(14), dp(12), dp(14), dp(12));
        styleGlassContainer(card, theme);
        dashboardCards.add(card);
        return card;
    }

    private void dashboardHeading(LinearLayout card, String title) {
        TextView heading = label(title, 15.5f, theme.textPrimary, true);
        ViewCompat.setAccessibilityHeading(heading, true);
        dashboardHeadings.add(heading);
        card.addView(heading, new LinearLayout.LayoutParams(-1, -2));
    }

    private TextView metricCard(LinearLayout board, String title) {
        LinearLayout card = dashboardCard();
        dashboardHeading(card, title);
        TextView body = label("等待数据", 13, theme.textSecondary, false);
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
        button.setTextSize(13.8f);
        button.setAllCaps(false);
        button.setGravity(Gravity.CENTER);
        button.setTypeface(Typeface.DEFAULT, Typeface.BOLD);
        button.setMinimumHeight(dp(46));
        button.setMinHeight(dp(46));
        button.setMinimumWidth(0);
        button.setMinWidth(0);
        button.setPadding(dp(10), dp(8), dp(10), dp(8));
        button.setStateListAnimator(null);
        styleStandardButton(button, primary, theme);
        attachPressScale(button);
        button.setOnClickListener(view -> action.run());
        return button;
    }

    private void styleStandardButton(Button button, boolean primary, UiTheme t) {
        int disabledFg = (t.textSecondary & 0x00ffffff) | 0x66000000;
        button.setTextColor(new ColorStateList(DISABLED_STATES,
                new int[]{disabledFg, primary ? t.onPrimaryBtn : t.textPrimary}));
        StateListDrawable fill = new StateListDrawable();
        fill.addState(DISABLED_STATES[0], shape((t.cardSolid & 0x00ffffff) | 0x66000000, 14));
        GradientDrawable enabledBg;
        if (primary) {
            enabledBg = new GradientDrawable(GradientDrawable.Orientation.LEFT_RIGHT,
                    new int[]{t.btnStart, t.btnEnd});
            enabledBg.setCornerRadius(dp(14));
            enabledBg.setStroke(dp(1), t.borderStrong);
        } else {
            enabledBg = shape(t.cardAlt, 14);
            enabledBg.setStroke(dp(1), t.border);
        }
        fill.addState(DISABLED_STATES[1], enabledBg);
        button.setBackground(new RippleDrawable(ColorStateList.valueOf(t.ripple), fill, null));
    }

    private static void setText(TextView view, String text) {
        if (view != null && !TextUtils.equals(view.getText(), text)) view.setText(text);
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

    // ==================== Custom Visual Components ====================

    private static final class AtmosphericParticlesView extends View {
        private static final float[] SEED_X = {0.12f, 0.28f, 0.44f, 0.63f, 0.81f, 0.19f, 0.52f, 0.74f, 0.89f, 0.36f};
        private static final float[] SEED_Y = {0.18f, 0.34f, 0.15f, 0.27f, 0.21f, 0.68f, 0.76f, 0.62f, 0.82f, 0.51f};
        private static final float[] SEED_R = {1.5f, 2.1f, 1.3f, 2.4f, 1.7f, 2.2f, 1.6f, 2.5f, 1.4f, 1.9f};

        private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final ValueAnimator animator;
        private UiTheme theme;
        private float phase;

        AtmosphericParticlesView(MainActivity context, UiTheme theme) {
            super(context);
            this.theme = theme;
            setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
            animator = ValueAnimator.ofFloat(0f, (float) (Math.PI * 2.0));
            animator.setDuration(8500L);
            animator.setRepeatCount(ValueAnimator.INFINITE);
            animator.setInterpolator(new LinearInterpolator());
            animator.addUpdateListener(anim -> {
                phase = (float) anim.getAnimatedValue();
                invalidate();
            });
        }

        void setTheme(UiTheme next) {
            this.theme = next;
            invalidate();
        }

        @Override protected void onAttachedToWindow() {
            super.onAttachedToWindow();
            sync();
        }

        @Override protected void onVisibilityChanged(View changedView, int visibility) {
            super.onVisibilityChanged(changedView, visibility);
            sync();
        }

        @Override protected void onDetachedFromWindow() {
            animator.cancel();
            super.onDetachedFromWindow();
        }

        private void sync() {
            boolean run = isAttachedToWindow() && isShown();
            if (run && !animator.isStarted()) animator.start();
            else if (!run && animator.isStarted()) animator.cancel();
        }

        @Override protected void onDraw(Canvas canvas) {
            super.onDraw(canvas);
            int w = getWidth(), h = getHeight();
            if (w <= 0 || h <= 0) return;
            float dp = getResources().getDisplayMetrics().density;
            int baseRgb = theme.accentBright & 0x00ffffff;
            paint.setStyle(Paint.Style.FILL);
            for (int i = 0; i < SEED_X.length; i++) {
                float offset = phase + i * 0.68f;
                float x = w * SEED_X[i] + (float) Math.sin(offset) * 8f * dp;
                float y = h * SEED_Y[i] + (float) Math.cos(offset * 0.9f) * 7f * dp;
                float twinkle = 0.35f + 0.65f * (0.5f + 0.5f * (float) Math.sin(offset * 1.4f));
                int alpha = Math.round(0x58 * twinkle);
                paint.setColor(baseRgb | (alpha << 24));
                canvas.drawCircle(x, y, SEED_R[i] * dp, paint);
            }
        }
    }

    private static final class SimilarityBarView extends View {
        private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final RectF bar = new RectF();
        private final UiTheme theme;
        private float score, runnerUp, threshold;
        private boolean accepted;

        SimilarityBarView(MainActivity context, UiTheme theme) {
            super(context);
            this.theme = theme;
            setMinimumHeight(context.dp(30));
        }

        void update(float score, float runnerUp, float threshold, boolean accepted) {
            this.score = Math.max(0f, Math.min(1f, score));
            this.runnerUp = runnerUp;
            this.threshold = Math.max(0f, Math.min(1f, threshold));
            this.accepted = accepted;
            invalidate();
        }

        @Override protected void onMeasure(int widthMeasureSpec, int heightMeasureSpec) {
            int h = Math.round(30 * getResources().getDisplayMetrics().density);
            setMeasuredDimension(getDefaultSize(getSuggestedMinimumWidth(), widthMeasureSpec), h);
        }

        @Override protected void onDraw(Canvas canvas) {
            super.onDraw(canvas);
            float dp = getResources().getDisplayMetrics().density;
            float w = getWidth();
            float trackTop = 14 * dp;
            float trackBottom = 22 * dp;
            float r = 4 * dp;

            paint.setStyle(Paint.Style.FILL);
            paint.setColor(theme.cardAlt);
            bar.set(0, trackTop, w, trackBottom);
            canvas.drawRoundRect(bar, r, r, paint);

            if (runnerUp > 0) {
                float rw = Math.max(2 * dp, w * Math.min(1f, runnerUp));
                paint.setColor((theme.textSecondary & 0x00ffffff) | 0x55000000);
                bar.set(0, trackTop, rw, trackBottom);
                canvas.drawRoundRect(bar, r, r, paint);
            }

            float sw = Math.max(4 * dp, w * score);
            paint.setColor(accepted ? theme.success : theme.accent);
            bar.set(0, trackTop, sw, trackBottom);
            canvas.drawRoundRect(bar, r, r, paint);

            float tx = w * threshold;
            paint.setColor(theme.warning);
            paint.setStrokeWidth(2 * dp);
            canvas.drawLine(tx, trackTop - 3 * dp, tx, trackBottom + 3 * dp, paint);

            paint.setTextSize(10.5f * dp);
            paint.setColor(theme.textSecondary);
            canvas.drawText(String.format(Locale.US, "相似度 %.3f", score), 0, 10 * dp, paint);
            String thLabel = String.format(Locale.US, "阈值 %.3f", threshold);
            float tw = paint.measureText(thLabel);
            paint.setColor(theme.warning);
            canvas.drawText(thLabel, Math.max(0, Math.min(w - tw, tx - tw / 2f)), 10 * dp, paint);
        }
    }

    private static final class StageBarView extends View {
        private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final RectF seg = new RectF();
        private UiTheme theme;
        private long d, c, p, i;

        StageBarView(MainActivity context, UiTheme theme) {
            super(context);
            this.theme = theme;
            setMinimumHeight(context.dp(10));
        }

        void setTheme(UiTheme next) {
            this.theme = next;
            invalidate();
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
            paint.setColor(theme.cardAlt);
            seg.set(0, 0, w, h);
            canvas.drawRoundRect(seg, r, r, paint);
            long total = d + c + p + i;
            if (total <= 0) return;
            long[] vals = {d, c, p, i};
            int[] cols = {theme.accent, theme.secondaryAccent, theme.success, theme.warning};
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
        private UiTheme theme;
        private float[] values = new float[0];

        LatencySparklineView(MainActivity context, UiTheme theme) {
            super(context);
            this.theme = theme;
            setMinimumHeight(context.dp(56));
        }

        void setTheme(UiTheme next) {
            this.theme = next;
            invalidate();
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
            paint.setColor(theme.cardAlt);
            canvas.drawRoundRect(box, 10 * dp, 10 * dp, paint);
            paint.setStyle(Paint.Style.STROKE);
            paint.setStrokeWidth(dp);
            paint.setColor(theme.border);
            canvas.drawRoundRect(box, 10 * dp, 10 * dp, paint);

            if (values.length == 0) {
                paint.setStyle(Paint.Style.FILL);
                paint.setColor(theme.textSecondary);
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
            paint.setColor(theme.divider);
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
                paint.setColor((theme.accent & 0x00ffffff) | 0x30000000);
                canvas.drawPath(areaPath, paint);
                paint.setStyle(Paint.Style.STROKE);
                paint.setStrokeWidth(1.8f * dp);
                paint.setColor(theme.accentBright);
                canvas.drawPath(linePath, paint);
            }

            paint.setStyle(Paint.Style.FILL);
            paint.setColor(theme.success);
            canvas.drawCircle(lastX, lastY, 3 * dp, paint);

            paint.setColor(theme.textSecondary);
            paint.setTextSize(10.5f * dp);
            String caption = String.format(Locale.US, "近%d帧端到端 %.0f~%.0f ms", values.length, min, max);
            canvas.drawText(caption, padX, 13 * dp, paint);
        }
    }
}
