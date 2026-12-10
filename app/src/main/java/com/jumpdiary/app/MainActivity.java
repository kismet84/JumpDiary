package com.jumpdiary.app;

import android.Manifest;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.content.res.AssetFileDescriptor;
import android.database.sqlite.SQLiteException;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.RippleDrawable;
import android.content.res.ColorStateList;
import android.media.AudioManager;
import android.net.Uri;
import android.media.ToneGenerator;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.provider.MediaStore;
import android.text.InputFilter;
import android.text.InputType;
import android.text.TextWatcher;
import android.text.Editable;
import android.view.Gravity;
import android.view.View;
import android.view.WindowManager;
import android.widget.Button;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.MediaController;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;
import android.widget.VideoView;

import androidx.activity.OnBackPressedCallback;
import androidx.activity.result.ActivityResultLauncher;
import androidx.activity.result.contract.ActivityResultContracts;
import androidx.appcompat.app.AlertDialog;
import androidx.appcompat.app.AppCompatActivity;
import androidx.appcompat.widget.SwitchCompat;
import androidx.camera.view.PreviewView;
import androidx.core.view.ViewCompat;
import androidx.core.view.WindowCompat;
import androidx.core.view.WindowInsetsCompat;

import com.jumpdiary.app.core.CameraPause;
import com.jumpdiary.app.core.JumpDetector;
import com.jumpdiary.app.core.PracticeCountdown;
import com.jumpdiary.app.core.Training;
import com.jumpdiary.app.core.TrainingFeedback;
import com.jumpdiary.app.core.TrainingRecord;
import com.jumpdiary.app.core.TrainingTrends;

import java.io.IOException;

import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.OptionalLong;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.function.LongFunction;
import java.util.stream.Collectors;

public final class MainActivity extends AppCompatActivity {
    private static final int PAPER = Color.rgb(247, 248, 242);
    private static final int WHITE = Color.WHITE;
    private static final int INK = Color.rgb(25, 48, 43);
    private static final int MUTED = Color.rgb(70, 91, 83);
    private static final int GREEN = Color.rgb(20, 93, 73);
    private static final int MINT = Color.rgb(225, 242, 229);
    private static final int LINE = Color.rgb(216, 226, 216);
    private static final int AMBER = Color.rgb(132, 70, 15);
    private static final int CAMERA_PERMISSION = 3;
    private static final int VIDEO_STORAGE_PERMISSION = 4;
    private static final int VIDEO_PLAYBACK_PERMISSION = 5;
    private static final long FINAL_FRAME_WAIT = 250;
    private static final long HEALTHY_POSE_AGE_MS = 500;
    private static final int TREND_LIMIT = 12;
    private static final DateTimeFormatter HISTORY_DATE =
            DateTimeFormatter.ofPattern("M月d日  HH:mm", Locale.SIMPLIFIED_CHINESE);

    private enum Screen { HOME, PREPARE, COUNTDOWN, ACTIVE, RESULT, HISTORY, TRENDS }

    private final Handler main = new Handler(Looper.getMainLooper());
    private final ExecutorService backupWorker = Executors.newSingleThreadExecutor();
    private final ActivityResultLauncher<String> backupExport = registerForActivityResult(
            new ActivityResultContracts.CreateDocument("text/csv"), uri -> processBackup(uri, false));
    private final ActivityResultLauncher<String[]> backupImport = registerForActivityResult(
            new ActivityResultContracts.OpenDocument(), uri -> processBackup(uri, true));
    private final ActivityResultLauncher<String[]> videoPicker = registerForActivityResult(
            new ActivityResultContracts.OpenDocument(), this::attachPickedVideo);
    private Screen screen;
    private TrainingStore store;
    private AppUpdater appUpdater;
    private ScrollView pageScroll;
    private LinearLayout body;
    private Training.Mode selected = Training.Mode.TIMED;
    private String timedSeconds = "60";
    private String timedGoal = "";
    private String targetGoal = "100";
    private String confirmedText = "";
    private Training.Plan plan;
    private Training.Session session;
    private String sessionId;
    private Training.Result pending;
    private String pendingId;
    private long pendingDate;
    private int pendingInterruptions;
    private String videoPickerId;
    private String videoPlaybackId;
    private AlertDialog videoDialog;
    private TrainingFeedback feedback;
    private TrainingVoice voice;
    private boolean voiceEnabled;
    private boolean backupBusy;
    private TrainingTrends.Series trendSeries = TrainingTrends.SIXTY_SECONDS;
    private long lastPoseFrame;
    private PracticeCountdown countdown;
    private long armedStart = PracticeCountdown.WAITING;
    private boolean manual;
    private boolean useFrontCamera;
    private boolean feetOnly;
    private boolean videoEnabled;
    private boolean pauseAnnounced;
    private CameraPause cameraPause;
    private boolean cameraReady;
    private boolean poseVisible;
    private boolean cameraSeen;
    private int lastCue;
    private int historyLimit = 30;
    private PoseCamera camera;
    private ToneGenerator tone;
    private PreviewView preview;
    private FrameLayout cameraSurface;
    private LinearLayout practiceCard;
    private LinearLayout countPanel;
    private LinearLayout timePanel;
    private LinearLayout cameraPanel;
    private SwitchCompat feetSwitch;
    private SwitchCompat videoSwitch;
    private LinearLayout sessionActions;
    private LinearLayout lensChoices;
    private TextView countLabel;
    private TextView timeLabel;
    private TextView number;
    private TextView clock;
    private TextView status;

    private final Runnable ticker = new Runnable() {
        @Override
        public void run() {
            long now = SystemClock.uptimeMillis();
            if (screen == Screen.COUNTDOWN) {
                updateCountdown(now);
            }
            if (screen == Screen.ACTIVE) {
                if (cameraPause != null) {
                    cameraPause.update(session, now);
                }
                long grace = manual ? 0 : FINAL_FRAME_WAIT;
                if (now >= session.deadline() && now - session.deadline() >= grace) {
                    session.tick(now);
                }
                if (session.result() != null) {
                    finishSession();
                    return;
                }
                updateLive(now);
            }
            if (screen == Screen.ACTIVE || screen == Screen.COUNTDOWN) {
                main.postDelayed(this, 50);
            }
        }
    };

    @Override
    public void onCreate(Bundle saved) {
        super.onCreate(saved);
        store = new TrainingStore(this);
        appUpdater = new AppUpdater(this);
        voiceEnabled = getPreferences(MODE_PRIVATE).getBoolean("voiceEnabled", true);
        feetOnly = getPreferences(MODE_PRIVATE).getBoolean("feetOnly", false);
        try {
            voice = new TrainingVoice(this);
        } catch (RuntimeException unavailable) {
            // Basic alert tones remain available on devices that cannot load the clips.
        }
        boolean hasFront = getPackageManager().hasSystemFeature(PackageManager.FEATURE_CAMERA_FRONT);
        boolean hasBack = getPackageManager().hasSystemFeature(PackageManager.FEATURE_CAMERA);
        useFrontCamera = !hasBack || (hasFront && getPreferences(MODE_PRIVATE).getBoolean("frontCamera", true));
        getOnBackPressedDispatcher().addCallback(this, new OnBackPressedCallback(true) {
            @Override
            public void handleOnBackPressed() {
                goBack();
            }
        });
        if (saved != null) {
            videoPickerId = saved.getString("videoPickerId");
            videoPlaybackId = saved.getString("videoPlaybackId");
            selected = Training.Mode.valueOf(saved.getString("mode", selected.name()));
            timedSeconds = saved.getString("seconds", timedSeconds);
            timedGoal = saved.getString("minimum", timedGoal);
            targetGoal = saved.getString("target", targetGoal);
            if (saved.containsKey("resultId")) {
                Training.Plan restoredPlan = new Training.Plan(
                        Training.Mode.valueOf(saved.getString("resultMode")), saved.getInt("resultSeconds"),
                        saved.getInt("resultGoal"));
                pending = new Training.Result(restoredPlan,
                        Training.Finish.valueOf(saved.getString("resultEnd")), saved.getLong("resultDuration"),
                        saved.getInt("resultCamera"), saved.getInt("resultDraft"));
                pendingId = saved.getString("resultId");
                pendingDate = saved.getLong("resultDate");
                pendingInterruptions = saved.getInt("trackingInterruptions");
                confirmedText = saved.getString("confirmed", Integer.toString(pending.draftCount()));
                showResult();
                return;
            }
            if (saved.getBoolean("trends")) {
                trendSeries = new TrainingTrends.Series(
                        Training.Mode.valueOf(saved.getString("trendMode", Training.Mode.TIMED.name())),
                        saved.getInt("trendValue", 60));
                showTrends();
                return;
            }
            if (saved.getBoolean("history")) {
                showHistory();
                return;
            }
        }
        showHome();
        appUpdater.restoreReadyUpdate(saved);
    }

    private void showHome() {
        clearPractice();
        screen = Screen.HOME;
        page("跳绳日记", "练习", "训练记录", this::openHistory);
        LinearLayout card = card();
        addText(card, "选择训练模式", 16, INK, true, 0);
        LinearLayout modes = row();
        for (Training.Mode mode : Training.Mode.values()) {
            Button choice = button(mode.title, false, () -> {
                selected = mode;
                showHome();
            });
            choice.setSelected(mode == selected);
            if (mode == selected) {
                choice.setBackground(touchBackground(MINT, GREEN, 12));
                choice.setTextColor(GREEN);
                choice.setTypeface(Typeface.DEFAULT, Typeface.BOLD);
            }
            LinearLayout.LayoutParams share = new LinearLayout.LayoutParams(0, dp(48), 1f);
            if (mode != Training.Mode.TIMED) {
                share.leftMargin = dp(6);
            }
            modes.addView(choice, share);
        }
        card.addView(modes, spacing(12));

        if (selected == Training.Mode.TIMED) {
            field(card, "训练时长（秒）", timedSeconds, "1–3600", 4, value -> timedSeconds = value);
            field(card, "最低次数（可选）", timedGoal, "留空时只记录成绩", 5, value -> timedGoal = value);
        } else if (selected == Training.Mode.TARGET) {
            field(card, "目标次数", targetGoal, "输入要完成的次数", 5, value -> targetGoal = value);
        } else {
            addText(card, "随时结束，记录总次数和实际用时。", 15, MUTED, false, 16);
        }
        SwitchCompat speech = new SwitchCompat(this);
        speech.setText("训练语音播报");
        speech.setTextColor(INK);
        speech.setTextSize(15);
        speech.setMinHeight(dp(44));
        speech.setChecked(voiceEnabled);
        speech.setOnCheckedChangeListener((view, enabled) -> {
            voiceEnabled = enabled;
            getPreferences(MODE_PRIVATE).edit().putBoolean("voiceEnabled", enabled).apply();
            if (!enabled && voice != null) {
                voice.stop();
            }
        });
        card.addView(speech, spacing(12));
        card.addView(button("使用摄像头", true, () -> requestPractice(false)), spacing(12));
        card.addView(button("手动记录", false, () -> requestPractice(true)), spacing(8));
        addText(body, "摄像头画面仅在手机上分析。练习成绩保存在这台手机。", 13, MUTED, false, 14);

        List<TrainingRecord> entries = store.list();
        if (!entries.isEmpty()) {
            TrainingRecord recent = entries.get(0);
            LinearLayout recentCard = card();
            addText(recentCard, "最近练习", 15, MUTED, true, 0);
            addText(recentCard, recent.confirmedCount() + " 下 · " + recent.plan().mode().title, 22, INK, true, 8);
            recentCard.addView(button("查看记录", false, this::openHistory), spacing(12));
        }
        body.addView(button("检查更新", false, appUpdater::check), spacing(14));
    }

    private void requestPractice(boolean manualInput) {
        try {
            plan = switch (selected) {
                case TIMED -> new Training.Plan(selected, readRequired(timedSeconds),
                        timedGoal.trim().isEmpty() ? 0 : readPositive(timedGoal));
                case FREE -> new Training.Plan(selected, 0, 0);
                case TARGET -> new Training.Plan(selected, 0, readPositive(targetGoal));
            };
        } catch (IllegalArgumentException error) {
            String message = selected == Training.Mode.TIMED
                    ? "请输入 1–3600 秒。最低次数可留空，填写时须为 1–99999。"
                    : "请输入 1–99999 的目标次数。";
            new AlertDialog.Builder(this).setMessage(message).setPositiveButton("知道了", null).show();
            return;
        }
        videoEnabled = false;
        if (manualInput || checkSelfPermission(Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED) {
            showPractice(manualInput);
        } else {
            requestPermissions(new String[]{Manifest.permission.CAMERA}, CAMERA_PERMISSION);
        }
    }

    @Override
    public void onRequestPermissionsResult(int requestCode, String[] permissions, int[] results) {
        super.onRequestPermissionsResult(requestCode, permissions, results);
        if (requestCode == CAMERA_PERMISSION && plan != null && screen == Screen.HOME) {
            boolean granted = results.length != 0 && results[0] == PackageManager.PERMISSION_GRANTED;
            showPractice(!granted);
            if (!granted) {
                setText(status, "相机权限未开启，可手动记录。");
            }
        } else if (requestCode == VIDEO_STORAGE_PERMISSION && screen == Screen.PREPARE && !manual) {
            if (results.length != 0 && results[0] == PackageManager.PERMISSION_GRANTED) {
                setVideoEnabled(true);
            } else {
                Toast.makeText(this, "保存视频权限未开启，可以继续计数。", Toast.LENGTH_SHORT).show();
            }
        } else if (requestCode == VIDEO_PLAYBACK_PERMISSION) {
            String id = videoPlaybackId;
            videoPlaybackId = null;
            if (id != null && screen == Screen.HISTORY) {
                if (results.length != 0 && results[0] == PackageManager.PERMISSION_GRANTED) {
                    openTrainingVideo(id);
                } else {
                    Toast.makeText(this, "读取视频权限未开启，可在详情中重新选择视频。", Toast.LENGTH_SHORT).show();
                }
            }
        }
    }

    private void showPractice(boolean manualInput) {
        screen = Screen.PREPARE;
        manual = manualInput;
        cameraReady = false;
        countdown = new PracticeCountdown();
        cameraSeen = false;
        poseVisible = false;
        lastPoseFrame = -1L;
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        page(plan.mode().title, describePlan(plan), "返回", this::goBack);
        body.setLayoutParams(new LinearLayout.LayoutParams(-1, -2, 1f));
        practiceCard = card();
        lensChoices = row();
        addCameraChoice("前置摄像头", true);
        addCameraChoice("后置摄像头", false);
        practiceCard.addView(lensChoices, spacing(0));
        feetSwitch = new SwitchCompat(this);
        feetSwitch.setText("仅双脚入镜");
        feetSwitch.setTextColor(INK);
        feetSwitch.setMinHeight(dp(44));
        feetSwitch.setChecked(feetOnly);
        feetSwitch.setOnCheckedChangeListener((view, enabled) -> {
            if (screen == Screen.PREPARE && !manual && feetOnly != enabled) {
                feetOnly = enabled;
                getPreferences(MODE_PRIVATE).edit().putBoolean("feetOnly", enabled).apply();
                closeCamera();
                showPractice(false);
            }
        });
        practiceCard.addView(feetSwitch, spacing(4));
        videoSwitch = new SwitchCompat(this);
        videoSwitch.setText("录制训练视频");
        videoSwitch.setTextColor(INK);
        videoSwitch.setMinHeight(dp(44));
        videoSwitch.setChecked(videoEnabled);
        videoSwitch.setOnCheckedChangeListener((view, enabled) -> {
            if (screen != Screen.PREPARE || manual || videoEnabled == enabled) {
                return;
            }
            if (enabled && Build.VERSION.SDK_INT <= Build.VERSION_CODES.P
                    && checkSelfPermission(Manifest.permission.WRITE_EXTERNAL_STORAGE)
                    != PackageManager.PERMISSION_GRANTED) {
                view.setChecked(false);
                requestPermissions(new String[]{Manifest.permission.WRITE_EXTERNAL_STORAGE}, VIDEO_STORAGE_PERMISSION);
            } else {
                setVideoEnabled(enabled);
            }
        });
        practiceCard.addView(videoSwitch, spacing(4));

        countPanel = practicePanel();
        countLabel = addText(countPanel, plan.mode() == Training.Mode.TARGET
                ? "次数 · 目标 " + plan.goal() : "次数", 16, MUTED, false, 0);
        countLabel.setGravity(Gravity.CENTER);
        number = addText(countPanel, "0", 62, GREEN, true, 0);
        number.setGravity(Gravity.CENTER);

        timePanel = practicePanel();
        timeLabel = addText(timePanel, "", 16, MUTED, false, 0);
        timeLabel.setGravity(Gravity.CENTER);
        clock = addText(timePanel, "", 20, INK, true, 0);
        clock.setGravity(Gravity.CENTER);

        cameraPanel = practicePanel();
        status = addText(cameraPanel, "", 15, MUTED, false, 0);
        status.setGravity(Gravity.CENTER);
        preview = new PreviewView(this);
        preview.setImplementationMode(PreviewView.ImplementationMode.COMPATIBLE);
        preview.setScaleType(feetOnly ? PreviewView.ScaleType.FILL_CENTER : PreviewView.ScaleType.FIT_CENTER);
        preview.setBackgroundColor(INK);
        cameraSurface = new FrameLayout(this);
        cameraSurface.addView(preview, new FrameLayout.LayoutParams(-1, -1));
        if (feetOnly && !manual) {
            cameraSurface.addView(new FootGuides(this), new FrameLayout.LayoutParams(-1, -1));
        }
        TextView videoBadge = text("", 14, WHITE, true);
        videoBadge.setPadding(dp(10), dp(5), dp(10), dp(5));
        videoBadge.setBackground(background(INK, INK, 8));
        videoBadge.setVisibility(View.GONE);
        FrameLayout.LayoutParams badgeSize = new FrameLayout.LayoutParams(-2, -2, Gravity.TOP | Gravity.START);
        badgeSize.topMargin = dp(8);
        badgeSize.setMarginStart(dp(8));
        cameraSurface.addView(videoBadge, badgeSize);
        cameraPanel.addView(cameraSurface);

        sessionActions = new LinearLayout(this);
        sessionActions.setOrientation(LinearLayout.VERTICAL);
        body.addView(sessionActions, spacing(14));
        showPrepareActions();
        if (!manual) {
            camera = new PoseCamera(this, useFrontCamera, feetOnly, videoEnabled, new PoseCamera.Listener() {
                @Override
                public void onPose(long time, boolean visible, JumpDetector.Observation observation) {
                    cameraSeen = true;
                    poseVisible = visible;
                    lastPoseFrame = time;
                    cameraReady = visible && observation.ready();
                    if (screen == Screen.PREPARE || screen == Screen.COUNTDOWN) {
                        countdown.onFrame(time, cameraReady);
                    }
                    if (screen == Screen.PREPARE) {
                        updatePrepare();
                    } else if (screen == Screen.ACTIVE && cameraPause != null) {
                        boolean alreadyPaused = session.isPaused();
                        cameraPause.onFrame(session, time, visible, cameraReady);
                        if (!alreadyPaused && observation.counted()) {
                            session.addRep(time, true);
                        }
                        if (session.result() != null) {
                            finishSession();
                        }
                    }
                }

                @Override
                public void onCameraError() {
                    switchToManual("摄像头暂不可用，已切换为手动记录。");
                }

                @Override
                public void onVideoStatus(TrainingVideo.Status update) {
                    showVideoStatus(videoBadge, update);
                }
            });
            camera.start(this, preview);
        }
    }

    private void setVideoEnabled(boolean enabled) {
        videoEnabled = enabled;
        closeCamera();
        showPractice(false);
    }

    private void showVideoStatus(TextView badge, TrainingVideo.Status update) {
        if (update == TrainingVideo.Status.UNAVAILABLE && badge.getParent() == cameraSurface) {
            videoEnabled = false;
            videoSwitch.setChecked(false);
        }
        String label = switch (update) {
            case RECORDING -> "录像中";
            case PAUSED -> "录像已暂停";
            case UNAVAILABLE -> "当前摄像头无法同时录像和计数";
            case FAILED -> "训练视频未保存";
            case SAVED, SAVED_PARTIAL -> "";
        };
        setText(badge, label);
        badge.setVisibility(label.isEmpty() ? View.GONE : View.VISIBLE);
        String message = switch (update) {
            case SAVED -> "训练视频已保存到相册。";
            case SAVED_PARTIAL -> "已将录到的片段保存到相册。";
            case FAILED -> "训练视频未保存，可以继续记录成绩。";
            default -> "";
        };
        if (!message.isEmpty()) {
            Toast.makeText(getApplicationContext(), message, Toast.LENGTH_SHORT).show();
        }
    }

    private LinearLayout practicePanel() {
        LinearLayout panel = new LinearLayout(this);
        panel.setOrientation(LinearLayout.VERTICAL);
        panel.setGravity(Gravity.CENTER_VERTICAL);
        practiceCard.addView(panel);
        return panel;
    }

    private void layoutPractice(boolean started) {
        boolean expand = started && !manual;
        int preparationPadding = started ? 0 : dp(16);
        practiceCard.setPadding(preparationPadding, preparationPadding, preparationPadding, preparationPadding);
        practiceCard.setBackground(started ? null : background(WHITE, LINE, 18));
        LinearLayout.LayoutParams practiceSize = spacing(14);
        practiceSize.weight = expand ? 1f : 0f;
        practiceCard.setLayoutParams(practiceSize);

        layoutPracticePanel(countPanel, started, 0, expand ? 1f : 0f);
        layoutPracticePanel(timePanel, started, started ? 10 : 2, expand ? 1f : 0f);
        layoutPracticePanel(cameraPanel, started, started ? 10 : 8, expand ? 2f : 0f);
        countPanel.setMinimumHeight(started ? dp(104) : 0);
        timePanel.setMinimumHeight(started ? dp(104) : 0);
        countLabel.setVisibility(started ? View.VISIBLE : View.GONE);
        timeLabel.setVisibility(started ? View.VISIBLE : View.GONE);
        clock.setTextSize(started ? 54 : 20);
        status.setMinLines(expand ? 2 : 0);

        // The feet tracker uses the viewport bound in preparation, so keep that preview's aspect ratio.
        boolean stretchPreview = expand && !feetOnly;
        LinearLayout.LayoutParams previewSize = new LinearLayout.LayoutParams(
                -1, dp(stretchPreview ? 168 : 228), stretchPreview ? 1f : 0f);
        previewSize.topMargin = dp(started ? 8 : 12);
        cameraSurface.setLayoutParams(previewSize);
        cameraSurface.setVisibility(manual ? View.GONE : View.VISIBLE);
    }

    private void layoutPracticePanel(LinearLayout panel, boolean started, int top, float weight) {
        LinearLayout.LayoutParams size = spacing(top);
        size.weight = weight;
        panel.setLayoutParams(size);
        int horizontal = dp(started ? 16 : 0);
        int vertical = dp(started ? 8 : 0);
        panel.setPadding(horizontal, vertical, horizontal, vertical);
        panel.setBackground(started ? background(WHITE, LINE, 18) : null);
    }

    private void addCameraChoice(String label, boolean front) {
        Button choice = button(label, false, () -> {
            if (screen == Screen.PREPARE && !manual && useFrontCamera != front) {
                useFrontCamera = front;
                getPreferences(MODE_PRIVATE).edit().putBoolean("frontCamera", front).apply();
                closeCamera();
                showPractice(false);
            }
        });
        choice.setSelected(useFrontCamera == front);
        if (choice.isSelected()) {
            choice.setBackground(touchBackground(MINT, GREEN, 12));
        }
        String feature = front ? PackageManager.FEATURE_CAMERA_FRONT : PackageManager.FEATURE_CAMERA;
        choice.setEnabled(getPackageManager().hasSystemFeature(feature));
        choice.setAlpha(choice.isEnabled() ? 1f : .54f);
        LinearLayout.LayoutParams share = new LinearLayout.LayoutParams(0, dp(48), 1f);
        if (!front) {
            share.leftMargin = dp(8);
        }
        lensChoices.addView(choice, share);
    }

    private void showPrepareActions() {
        lensChoices.setVisibility(manual ? View.GONE : View.VISIBLE);
        feetSwitch.setVisibility(manual ? View.GONE : View.VISIBLE);
        videoSwitch.setVisibility(manual ? View.GONE : View.VISIBLE);
        layoutPractice(false);
        sessionActions.removeAllViews();
        sessionActions.addView(button("开始练习", true, this::requestPracticeStart), spacing(0));
        if (!manual) {
            sessionActions.addView(button("改用手动记录", false, () -> switchToManual(null)), spacing(8));
        }
        setText(number, "0");
        showPlannedTime();
        updatePrepare();
    }

    private void updatePrepare() {
        if (manual) {
            setText(status, "家长可逐次点按，或在结束后直接填写次数。");
        } else if (cameraReady) {
            setText(status, "已就位。点击开始练习后会倒数 5 秒。");
        } else if (!cameraSeen) {
            setText(status, "正在打开摄像头…");
        } else {
            setText(status, feetOnly ? "手机放稳，先让定位框空出来，再把双脚分别放到框内。"
                    : "可以先点开始练习，再退到镜头内站稳。");
        }
    }

    private void requestPracticeStart() {
        if (screen != Screen.PREPARE) {
            return;
        }
        screen = Screen.COUNTDOWN;
        lensChoices.setVisibility(View.GONE);
        feetSwitch.setVisibility(View.GONE);
        videoSwitch.setVisibility(View.GONE);
        layoutPractice(true);
        sessionActions.removeAllViews();
        sessionActions.addView(button("取消开始", false, this::cancelPracticeStart), spacing(0));
        pageScroll.scrollTo(0, 0);
        ticker.run();
    }

    private void cancelPracticeStart() {
        main.removeCallbacks(ticker);
        countdown.cancel();
        armCamera(PracticeCountdown.WAITING);
        screen = Screen.PREPARE;
        showPrepareActions();
    }

    private void updateCountdown(long now) {
        long startsAt = countdown.update(now, !manual);
        armCamera(startsAt);
        if (startsAt == PracticeCountdown.WAITING) {
            setText(number, "0");
            showPlannedTime();
            setText(status, poseVisible ? "请站稳，识别成功后自动倒数。"
                    : feetOnly ? "把双脚分别放到定位框内，站稳后自动倒数。"
                    : "请走到镜头前，让头部和双脚入镜。站稳后会自动倒数。");
            return;
        }
        if (now >= startsAt) {
            session = new Training.Session(plan, startsAt);
            sessionId = UUID.randomUUID().toString();
            feedback = new TrainingFeedback(plan);
            cameraPause = manual ? null : new CameraPause(startsAt);
            pauseAnnounced = false;
            screen = Screen.ACTIVE;
            setText(timeLabel, practiceTimeLabel());
            showActiveActions();
            if (camera != null && videoEnabled) {
                startTrainingVideo(sessionId);
            }
            if (voiceEnabled) {
                playCue(TrainingFeedback.Cue.START);
            } else {
                beep(ToneGenerator.TONE_PROP_BEEP2);
            }
            return;
        }
        int cue = (int) ((startsAt - now + 999) / 1000);
        setText(status, "倒数结束后开始跳。");
        if (cue != lastCue) {
            setText(timeLabel, "开始倒数");
            setText(clock, duration(cue * 1000L));
            if (voiceEnabled) {
                playCue(TrainingFeedback.countdown(cue));
            } else {
                beep(ToneGenerator.TONE_PROP_BEEP);
            }
            lastCue = cue;
        }
    }

    private void startTrainingVideo(String id) {
        try {
            store.reserveVideo(id);
        } catch (SQLiteException failure) {
            Toast.makeText(this, "录像会保存到相册，可稍后手动关联。", Toast.LENGTH_SHORT).show();
        }
        if (!camera.startVideo(id, uri -> completeTrainingVideo(id, uri))) {
            completeTrainingVideo(id, null);
        }
    }

    private void completeTrainingVideo(String id, Uri uri) {
        // CameraX can finalize after the activity that started the recording has closed its database.
        boolean changed;
        try (TrainingStore videoStore = new TrainingStore(getApplicationContext())) {
            changed = videoStore.completeVideo(id, uri == null ? null : uri.toString());
        } catch (SQLiteException failure) {
            if (uri != null) {
                Toast.makeText(getApplicationContext(), "视频已保存到相册，可在历史详情手动关联。",
                        Toast.LENGTH_SHORT).show();
            }
            return;
        }
        if (changed) {
            refreshHistory();
        }
    }

    private void showPlannedTime() {
        setText(timeLabel, practiceTimeLabel());
        setText(clock, plan.mode() == Training.Mode.TIMED ? duration(plan.seconds() * 1000L) : "00:00");
    }

    private String practiceTimeLabel() {
        return plan.mode() == Training.Mode.TIMED ? "剩余时间" : "已用时间";
    }

    private void armCamera(long startsAt) {
        if (armedStart != startsAt) {
            armedStart = startsAt;
            lastCue = 0;
            if (startsAt == PracticeCountdown.WAITING && voice != null) {
                voice.stop();
            }
            if (camera != null) {
                camera.arm(startsAt == PracticeCountdown.WAITING ? Long.MAX_VALUE : startsAt);
            }
        }
    }

    private void showActiveActions() {
        sessionActions.removeAllViews();
        if (manual) {
            sessionActions.addView(button("+1", true, () -> {
                session.addRep(SystemClock.uptimeMillis(), false);
                if (session.result() != null) {
                    finishSession();
                } else {
                    updateLive(SystemClock.uptimeMillis());
                }
            }), spacing(0));
        }
        sessionActions.addView(button("结束练习", !manual, () -> stop(false)), spacing(manual ? 8 : 0));
        if (!manual) {
            sessionActions.addView(button("改用手动记录", false, () -> switchToManual(null)), spacing(8));
        }
    }

    private void switchToManual(String message) {
        closeCamera();
        manual = true;
        cameraPause = null;
        if (screen == Screen.COUNTDOWN) {
            cancelPracticeStart();
        } else if (screen == Screen.PREPARE) {
            showPrepareActions();
        } else if (screen == Screen.ACTIVE) {
            layoutPractice(true);
            session.resume(SystemClock.uptimeMillis());
            showActiveActions();
        }
        if (message != null) {
            setText(status, message);
        }
    }

    private void updateLive(long now) {
        setText(number, Integer.toString(session.count()));
        long elapsed = session.elapsed(now);
        if (plan.mode() == Training.Mode.TIMED) {
            long remaining = plan.seconds() * 1000L - elapsed;
            setText(clock, duration((remaining + 999) / 1000 * 1000));
        } else {
            setText(clock, duration(elapsed));
        }
        boolean reliable = cameraReady && lastPoseFrame >= 0 && now - lastPoseFrame < HEALTHY_POSE_AGE_MS;
        TrainingFeedback.Update update = feedback.update(now, elapsed, session.count(), !manual, reliable);
        boolean paused = session.isPaused();
        TrainingFeedback.Cue cue = null;
        if (pauseAnnounced != paused) {
            pauseAnnounced = paused;
            if (camera != null) {
                camera.setVideoPaused(paused);
            }
            cue = paused ? TrainingFeedback.Cue.PAUSED : TrainingFeedback.Cue.RESUMED;
        } else if (!paused) {
            cue = update.tracking() != null ? update.tracking() : update.milestone();
        }
        if (voiceEnabled && cue != null) {
            playCue(cue);
        }
        if (manual) {
            setText(status, "手动计数");
        } else if (paused) {
            setText(status, feetOnly ? "计时已暂停 · 双脚重新入框后继续"
                    : "计时已暂停 · 重新入镜后继续");
        } else if (feedback.trackingInterrupted()) {
            setText(status, feetOnly ? "识别中断 · 请让双脚回到定位框" : "识别中断 · 请让全身重新入镜");
        } else if (reliable) {
            setText(status, "正在估算跳跃次数");
        } else {
            setText(status, feetOnly ? "请让双脚保持在定位框内" : "请让头部和双脚保持在镜头内");
        }
    }

    private void stop(boolean interrupted) {
        if (screen == Screen.ACTIVE && session != null) {
            session.stop(SystemClock.uptimeMillis(), interrupted);
            finishSession();
        }
    }

    private void finishSession() {
        pending = session.result();
        pendingId = sessionId;
        pendingDate = System.currentTimeMillis();
        pendingInterruptions = feedback.interruptions();
        confirmedText = Integer.toString(pending.draftCount());
        clearPractice();
        TrainingFeedback.Cue completed = TrainingFeedback.completion(pending.reason());
        if (voiceEnabled && completed != null) {
            playCue(completed);
        } else if (pending.reason() != Training.Finish.INTERRUPTED) {
            beep(ToneGenerator.TONE_PROP_BEEP2);
        }
        showResult();
    }

    private void showResult() {
        screen = Screen.RESULT;
        page("确认成绩", pending.plan().mode().title + " · 用时 " + duration(pending.durationMs()),
                "放弃", this::confirmDiscard);
        LinearLayout result = card();
        addText(result, "自动计数 " + pending.cameraCount() + " 下", 15, MUTED, false, 0);
        if (pending.draftCount() != pending.cameraCount()) {
            addText(result, "含手动计数共 " + pending.draftCount() + " 下", 15, MUTED, false, 6);
        }
        if (pending.reason() == Training.Finish.INTERRUPTED) {
            addText(result, "练习中断，已保留退出前的数据。", 14, AMBER, false, 6);
        }
        if (pendingInterruptions > 0) {
            addText(result, "摄像头识别中断 " + pendingInterruptions + " 次，请核对次数。", 14, AMBER, false, 6);
        }
        addText(result, "请核对有效过绳次数，必要时可修改。", 14, MUTED, false, 10);
        TextView verdict = text("", 16, GREEN, true);
        field(result, "确认次数（下）", confirmedText, "0–99999", 5, value -> {
            confirmedText = value;
            updateVerdict(verdict);
        });
        result.addView(verdict, spacing(14));
        updateVerdict(verdict);
        result.addView(button("保存训练记录", true, this::saveResult), spacing(20));
    }

    private void updateVerdict(TextView label) {
        try {
            Training.Verdict verdict = pending.plan().verdict(pending.reason(), readRequired(confirmedText));
            String goal = pending.plan().goal() > 0 ? " · 目标 " + pending.plan().goal() + " 下" : "";
            setText(label, verdict.title + goal);
            label.setTextColor(verdict == Training.Verdict.MISSED || verdict == Training.Verdict.INCOMPLETE
                    ? AMBER : GREEN);
        } catch (IllegalArgumentException invalid) {
            setText(label, "请输入 0–99999 的次数");
            label.setTextColor(AMBER);
        }
    }

    private void saveResult() {
        try {
            int confirmed = readRequired(confirmedText);
            store.save(new TrainingRecord(pendingId, pendingDate, pending.plan(), pending.reason(),
                    pending.durationMs(), pending.cameraCount(), pending.draftCount(), confirmed,
                    pendingInterruptions));
        } catch (IllegalArgumentException invalid) {
            new AlertDialog.Builder(this).setMessage("请输入 0–99999 的确认次数。")
                    .setPositiveButton("知道了", null).show();
            return;
        } catch (SQLiteException failure) {
            new AlertDialog.Builder(this).setMessage("成绩未保存，请稍后重试。")
                    .setPositiveButton("知道了", null).show();
            return;
        }
        pending = null;
        openHistory();
    }

    private void openHistory() {
        historyLimit = 30;
        showHistory();
    }

    private void showHistory() {
        screen = Screen.HISTORY;
        page("训练记录", "成绩以确认次数为准", "开始练习", this::showHome);
        List<TrainingRecord> entries = store.list();
        Map<String, String> videos = store.videoLinks();
        LinearLayout overview = card();
        ZoneId zone = ZoneId.systemDefault();
        LocalDate today = LocalDate.now(zone);
        Set<LocalDate> activeDays = new HashSet<>();
        int recentCount = 0;
        int best = -1;
        for (TrainingRecord entry : entries) {
            LocalDate date = Instant.ofEpochMilli(entry.date()).atZone(zone).toLocalDate();
            if (!date.isBefore(today.minusDays(6)) && !date.isAfter(today)) {
                activeDays.add(date);
                recentCount++;
            }
            if (TrainingTrends.isCompleteMinute(entry)) {
                best = Math.max(best, entry.confirmedCount());
            }
        }
        addText(overview, "最近 7 天", 15, MUTED, true, 0);
        addText(overview, "练习 " + activeDays.size() + " 天 · " + recentCount + " 次", 23, INK, true, 7);
        addText(overview, best < 0 ? "暂无完整的 60 秒成绩" : "60 秒最好成绩  " + best + " 下", 15, GREEN, true, 11);
        overview.addView(button("成绩趋势", false, this::showTrends), spacing(12));
        body.addView(button("备份和恢复", false, this::showBackupOptions), spacing(12));
        if (entries.isEmpty()) {
            addText(body, "完成一次练习后，记录会显示在这里。", 15, MUTED, false, 20);
        }

        for (TrainingRecord entry : entries.subList(0, Math.min(historyLimit, entries.size()))) {
            LinearLayout item = card();
            addText(item, Instant.ofEpochMilli(entry.date()).atZone(zone).format(HISTORY_DATE), 13, MUTED, false, 0);
            addText(item, entry.confirmedCount() + " 下 · " + describePlan(entry.plan()), 18, INK, true, 6);
            addText(item, duration(entry.durationMs()) + "  ·  " + entry.verdict().title, 14, GREEN, false, 6);
            if (videos.containsKey(entry.id())) {
                item.addView(button("回看视频", true, () -> openTrainingVideo(entry.id())), spacing(10));
            }
            item.addView(button("查看详情", false, () -> openEntry(entry, entries)), spacing(10));
        }
        if (historyLimit < entries.size()) {
            body.addView(button("显示更多记录", false, () -> {
                historyLimit += 30;
                showHistory();
            }), spacing(15));
        }
    }

    private void refreshHistory() {
        if (screen == Screen.HISTORY && !isFinishing() && !isDestroyed()) {
            int scrollPosition = pageScroll.getScrollY();
            showHistory();
            ScrollView updated = pageScroll;
            updated.post(() -> updated.scrollTo(0, scrollPosition));
        }
    }

    private void openEntry(TrainingRecord entry, List<TrainingRecord> entries) {
        String details = "确认次数 " + entry.confirmedCount() + " 下\n"
                + "自动计数 " + entry.cameraCount() + " 下\n"
                + "用时 " + duration(entry.durationMs()) + "\n" + entry.verdict().title;
        if (entry.trackingInterruptions() > 0) {
            details += "\n摄像头识别中断 " + entry.trackingInterruptions() + " 次";
        }
        if (entry.plan().mode() == Training.Mode.TARGET) {
            OptionalLong fastest = entries.stream()
                    .filter(candidate -> TrainingTrends.isCompletedTarget(candidate, entry.plan().goal()))
                    .mapToLong(TrainingRecord::durationMs).min();
            if (fastest.isPresent()) {
                details += "\n同目标最快 " + duration(fastest.getAsLong());
            }
        }
        String video = store.videoUri(entry.id());
        new AlertDialog.Builder(this).setTitle(describePlan(entry.plan())).setMessage(details)
                .setPositiveButton("关闭", null)
                .setNegativeButton(video == null ? "关联视频" : "更换视频", (dialog, which) -> {
                    videoPickerId = entry.id();
                    videoPicker.launch(new String[]{"video/*"});
                })
                .setNeutralButton("删除", (dialog, which) -> new AlertDialog.Builder(this)
                        .setMessage("删除这条训练记录？").setNegativeButton("取消", null)
                        .setPositiveButton("删除", (confirmation, ignored) -> {
                            String removedVideo = store.videoUri(entry.id());
                            store.delete(entry.id());
                            releaseUnusedVideoPermission(removedVideo);
                            showHistory();
                        }).show()).show();
    }

    private void attachPickedVideo(Uri uri) {
        String id = videoPickerId;
        videoPickerId = null;
        if (id == null || uri == null) {
            return;
        }
        if (!"content".equals(uri.getScheme())) {
            showVideoUnavailable("请选择系统文件选择器中可访问的视频。");
            return;
        }
        String path = uri.toString();
        boolean permissionTaken = false;
        String previous;
        try {
            previous = store.videoUri(id);
            String mimeType = getContentResolver().getType(uri);
            if (mimeType != null && !mimeType.startsWith("video/")) {
                throw new IOException("Selected document is not a video");
            }
            try (AssetFileDescriptor file = getContentResolver().openAssetFileDescriptor(uri, "r")) {
                if (file == null || file.getLength() == 0) {
                    throw new IOException("Selected video is unreadable or empty");
                }
            }
            getContentResolver().takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION);
            permissionTaken = true;
            if (!store.attachVideo(id, path)) {
                releaseUnusedVideoPermission(path);
                showVideoUnavailable("这条训练记录已不存在。");
                return;
            }
        } catch (IOException | SQLiteException | SecurityException | IllegalArgumentException failure) {
            if (permissionTaken) {
                releaseUnusedVideoPermission(path);
            }
            showVideoUnavailable("无法关联该视频，请选择可读取的文件。");
            return;
        }
        if (!path.equals(previous)) {
            releaseUnusedVideoPermission(previous);
        }
        refreshHistory();
    }

    private void releaseUnusedVideoPermission(String path) {
        if (path != null) {
            try {
                if (!store.hasVideoReference(path)) {
                    getContentResolver().releasePersistableUriPermission(Uri.parse(path),
                            Intent.FLAG_GRANT_READ_URI_PERMISSION);
                }
            } catch (SQLiteException | SecurityException | IllegalArgumentException ignored) {
                // MediaStore videos do not use a separately persisted document grant.
            }
        }
    }

    private void openTrainingVideo(String id) {
        try {
            String path = store.videoUri(id);
            if (path == null && !store.videoLinks().containsKey(id)) {
                showVideoUnavailable("这条训练记录还没有关联视频。");
                return;
            }
            Uri uri = path == null ? null : Uri.parse(path);
            if (Build.VERSION.SDK_INT <= Build.VERSION_CODES.P
                    && (uri == null || MediaStore.AUTHORITY.equals(uri.getAuthority()))
                    && checkSelfPermission(Manifest.permission.READ_EXTERNAL_STORAGE)
                    != PackageManager.PERMISSION_GRANTED) {
                videoPlaybackId = id;
                requestPermissions(new String[]{Manifest.permission.READ_EXTERNAL_STORAGE}, VIDEO_PLAYBACK_PERMISSION);
                return;
            }
            if (uri == null) {
                uri = TrainingVideo.findSavedVideo(this, id);
                if (uri == null || !store.completeVideo(id, uri.toString())) {
                    showVideoUnavailable("视频尚未可用，可在详情中重新关联。");
                    return;
                }
            }
            showVideoPlayer(uri);
        } catch (SQLiteException | SecurityException | IllegalArgumentException failure) {
            showVideoUnavailable("视频无法读取，可在详情中重新关联。");
        }
    }

    private void showVideoPlayer(Uri uri) {
        if (videoDialog != null) {
            videoDialog.dismiss();
        }
        VideoView player = new VideoView(this);
        FrameLayout frame = new FrameLayout(this);
        frame.setBackgroundColor(Color.BLACK);
        int height = Math.min(dp(420), getResources().getDisplayMetrics().heightPixels / 2);
        frame.addView(player, new FrameLayout.LayoutParams(-1, height, Gravity.CENTER));
        MediaController controls = new MediaController(this);
        controls.setAnchorView(player);
        player.setMediaController(controls);
        AlertDialog dialog = new AlertDialog.Builder(this).setTitle("训练视频").setView(frame)
                .setPositiveButton("关闭", null).create();
        videoDialog = dialog;
        player.setOnErrorListener((media, what, extra) -> {
            dialog.dismiss();
            showVideoUnavailable("视频已删除或无法播放，可在详情中重新关联。");
            return true;
        });
        dialog.setOnDismissListener(closed -> {
            controls.hide();
            player.stopPlayback();
            if (videoDialog == dialog) {
                videoDialog = null;
            }
        });
        dialog.show();
        try {
            player.setVideoURI(uri);
            player.start();
        } catch (SecurityException | IllegalArgumentException failure) {
            dialog.dismiss();
            throw failure;
        }
    }

    private void showVideoUnavailable(String message) {
        Toast.makeText(this, message, Toast.LENGTH_SHORT).show();
    }

    private void showBackupOptions() {
        if (backupBusy) {
            Toast.makeText(this, "正在处理备份文件。", Toast.LENGTH_SHORT).show();
            return;
        }
        new AlertDialog.Builder(this)
                .setTitle("备份和恢复")
                .setMessage("导出后可在另一台设备恢复。导入会合并记录，已存在的记录会跳过。")
                .setPositiveButton("导出备份", (dialog, which) ->
                        backupExport.launch("JumpDiary-backup-" + LocalDate.now() + ".csv"))
                .setNeutralButton("导入备份", (dialog, which) -> backupImport.launch(
                        new String[]{"text/*", "application/octet-stream", "application/vnd.ms-excel"}))
                .setNegativeButton("取消", null)
                .show();
    }

    private void processBackup(Uri document, boolean restoring) {
        if (document == null || backupBusy) {
            return;
        }
        backupBusy = true;
        Context context = getApplicationContext();
        Toast.makeText(this, restoring ? "正在导入备份…" : "正在导出备份…", Toast.LENGTH_SHORT).show();
        backupWorker.execute(() -> {
            String title;
            String message;
            boolean success = false;
            try {
                if (restoring) {
                    BackupFiles.Restore result = BackupFiles.restoreFile(context, document);
                    title = "备份已导入";
                    message = "新增 " + result.added() + " 条 · 跳过重复 " + result.skipped() + " 条";
                } else {
                    int count = BackupFiles.exportFile(context, document);
                    title = "备份已导出";
                    message = "已保存 " + count + " 条训练记录。";
                }
                success = true;
            } catch (IOException failure) {
                title = restoring ? "导入失败" : "导出失败";
                message = failure.getMessage() == null ? "请检查所选文件后重试。" : failure.getMessage();
            } catch (SecurityException | SQLiteException | IllegalArgumentException failure) {
                title = restoring ? "导入失败" : "导出失败";
                message = "无法访问备份文件或训练记录，请重试。";
            }
            boolean refresh = success && restoring;
            String resultTitle = title;
            String resultMessage = message;
            main.post(() -> {
                if (isFinishing() || isDestroyed()) {
                    return;
                }
                backupBusy = false;
                if (refresh && screen == Screen.HISTORY) {
                    showHistory();
                }
                new AlertDialog.Builder(this).setTitle(resultTitle).setMessage(resultMessage)
                        .setPositiveButton("知道了", null).show();
            });
        });
    }

    private void showTrends() {
        screen = Screen.TRENDS;
        page("成绩趋势", "按同样的时长或目标比较", "训练记录", this::showHistory);
        List<TrainingRecord> records = store.list();
        LinearLayout chartCard = card();
        List<TrainingTrends.Series> choices = TrainingTrends.choices(records);
        if (!choices.contains(trendSeries)) {
            trendSeries = TrainingTrends.SIXTY_SECONDS;
        }
        chartCard.addView(button(trendSeries.title() + "　切换", false, () -> pickTrend(choices)), spacing(0));
        List<TrainingRecord> points = TrainingTrends.recent(records, trendSeries, TREND_LIMIT);
        boolean timed = trendSeries.timed();
        if (points.isEmpty()) {
            addText(chartCard, timed ? "暂无完整的 " + trendSeries.value() + " 秒成绩。"
                    : "暂无达到该目标并确认次数的成绩。", 15, MUTED, false, 14);
            return;
        }
        LongFunction<String> format = timed ? n -> n + " 下"
                : n -> String.format(Locale.ROOT, "%.2f 秒", n / 1000.0);
        List<Long> values = points.stream()
                .map(record -> timed ? (long) record.confirmedCount() : record.durationMs())
                .collect(Collectors.toList());
        long latest = values.get(values.size() - 1);
        long best = timed ? values.stream().mapToLong(Long::longValue).max().orElse(latest)
                : values.stream().mapToLong(Long::longValue).min().orElse(latest);
        addText(chartCard, "最近 " + format.apply(latest) + "  ·  最好 " + format.apply(best),
                17, INK, true, 14);
        addText(chartCard, "最近 " + points.size() + " 次可比较成绩 · " + (timed ? "次数越多越好" : "用时越短越好"),
                13, MUTED, false, 6);
        TrendChart chart = new TrendChart(this, values, format, GREEN);
        LinearLayout.LayoutParams chartSize = new LinearLayout.LayoutParams(-1, dp(150));
        chartSize.topMargin = dp(12);
        chartCard.addView(chart, chartSize);
        ZoneId zone = ZoneId.systemDefault();
        for (int i = points.size() - 1; i >= 0; i--) {
            String date = Instant.ofEpochMilli(points.get(i).date()).atZone(zone).format(HISTORY_DATE);
            addText(chartCard, date + "  ·  " + format.apply(values.get(i)), 14, INK, false, 9);
        }
    }

    private void pickTrend(List<TrainingTrends.Series> choices) {
        String[] labels = choices.stream().map(TrainingTrends.Series::title).toArray(String[]::new);
        new AlertDialog.Builder(this).setTitle("选择对比口径")
                .setSingleChoiceItems(labels, choices.indexOf(trendSeries), (dialog, index) -> {
                    trendSeries = choices.get(index);
                    dialog.dismiss();
                    showTrends();
                }).setNegativeButton("取消", null).show();
    }

    private void confirmDiscard() {
        new AlertDialog.Builder(this).setMessage("放弃这次尚未保存的成绩？")
                .setNegativeButton("继续填写", null)
                .setPositiveButton("放弃", (dialog, which) -> {
                    try {
                        store.discardPendingVideo(pendingId);
                    } catch (SQLiteException ignored) {
                        // An unconfirmed result is absent from history even if the link cannot be cleared.
                    }
                    pending = null;
                    showHome();
                }).show();
    }

    private void clearPractice() {
        main.removeCallbacks(ticker);
        closeCamera();
        armedStart = PracticeCountdown.WAITING;
        cameraPause = null;
        session = null;
        sessionId = null;
        feedback = null;
        if (voice != null) {
            voice.stop();
        }
        getWindow().clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
    }

    private void closeCamera() {
        if (camera != null) {
            camera.close();
            camera = null;
        }
    }

    private void goBack() {
        switch (screen) {
            case HOME -> finish();
            case HISTORY, PREPARE, COUNTDOWN -> showHome();
            case TRENDS -> showHistory();
            case RESULT -> confirmDiscard();
            case ACTIVE -> stop(false);
        }
    }

    @Override
    protected void onStop() {
        super.onStop();
        if (videoDialog != null) {
            videoDialog.dismiss();
        }
        if (screen == Screen.ACTIVE) {
            stop(true);
        } else if (screen == Screen.COUNTDOWN || screen == Screen.PREPARE) {
            showHome();
        }
        if (voice != null) {
            voice.stop();
        }
    }

    @Override
    protected void onSaveInstanceState(Bundle out) {
        if (screen == Screen.ACTIVE) {
            stop(true);
        }
        out.putString("mode", selected.name());
        out.putString("seconds", timedSeconds);
        out.putString("minimum", timedGoal);
        out.putString("target", targetGoal);
        out.putBoolean("history", screen == Screen.HISTORY);
        out.putString("videoPickerId", videoPickerId);
        out.putString("videoPlaybackId", videoPlaybackId);
        appUpdater.saveReadyUpdate(out);
        out.putBoolean("trends", screen == Screen.TRENDS);
        out.putString("trendMode", trendSeries.mode().name());
        out.putInt("trendValue", trendSeries.value());
        if (pending != null) {
            out.putString("resultId", pendingId);
            out.putLong("resultDate", pendingDate);
            out.putInt("trackingInterruptions", pendingInterruptions);
            out.putString("resultMode", pending.plan().mode().name());
            out.putInt("resultSeconds", pending.plan().seconds());
            out.putInt("resultGoal", pending.plan().goal());
            out.putString("resultEnd", pending.reason().name());
            out.putLong("resultDuration", pending.durationMs());
            out.putInt("resultCamera", pending.cameraCount());
            out.putInt("resultDraft", pending.draftCount());
            out.putString("confirmed", confirmedText);
        }
        super.onSaveInstanceState(out);
    }

    @Override
    protected void onDestroy() {
        clearPractice();
        if (tone != null) {
            tone.release();
        }
        if (voice != null) {
            voice.close();
        }
        backupWorker.shutdown();
        appUpdater.close();
        store.close();
        super.onDestroy();
    }

    private void playCue(TrainingFeedback.Cue cue) {
        if (voice == null || !voice.play(cue)) {
            beep(cue == TrainingFeedback.Cue.RETURN_TO_FRAME
                    ? ToneGenerator.TONE_PROP_NACK : ToneGenerator.TONE_PROP_BEEP2);
        }
    }

    private void beep(int sound) {
        try {
            if (tone == null) {
                tone = new ToneGenerator(AudioManager.STREAM_MUSIC, 65);
            }
            tone.startTone(sound, 140);
        } catch (RuntimeException unavailable) {
            // The visual countdown also works on devices without an audio output.
        }
    }

    private void page(String title, String subtitle, String action, Runnable onAction) {
        ScrollView scroll = new ScrollView(this);
        pageScroll = scroll;
        scroll.setFillViewport(true);
        scroll.setBackgroundColor(PAPER);
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setFocusableInTouchMode(true);
        scroll.addView(root, new ScrollView.LayoutParams(-1, -2));
        body = new LinearLayout(this);
        body.setPadding(dp(20), dp(18), dp(20), dp(28));
        body.setOrientation(LinearLayout.VERTICAL);
        root.addView(body, new LinearLayout.LayoutParams(-1, -2));
        WindowCompat.setDecorFitsSystemWindows(getWindow(), false);
        ViewCompat.setOnApplyWindowInsetsListener(scroll, (view, insets) -> {
            androidx.core.graphics.Insets bars = insets.getInsets(
                    WindowInsetsCompat.Type.systemBars() | WindowInsetsCompat.Type.displayCutout());
            int bottom = Math.max(bars.bottom, insets.getInsets(WindowInsetsCompat.Type.ime()).bottom);
            view.setPadding(bars.left, bars.top, bars.right, bottom);
            return insets;
        });
        setContentView(scroll);
        ViewCompat.requestApplyInsets(scroll);
        LinearLayout header = row();
        TextView headline = text(title, 28, INK, true);
        headline.setAccessibilityHeading(true);
        header.addView(headline, new LinearLayout.LayoutParams(0, -2, 1f));
        header.addView(button(action, false, onAction), new LinearLayout.LayoutParams(-2, dp(44)));
        body.addView(header, spacing(0));
        addText(body, subtitle, 15, MUTED, false, 4);
    }

    private LinearLayout card() {
        LinearLayout card = new LinearLayout(this);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setPadding(dp(16), dp(16), dp(16), dp(16));
        card.setBackground(background(WHITE, LINE, 18));
        body.addView(card, spacing(14));
        return card;
    }

    private LinearLayout row() {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        return row;
    }

    private TextView text(String value, int size, int color, boolean bold) {
        TextView view = new TextView(this);
        view.setText(value);
        view.setTextSize(size);
        view.setTextColor(color);
        if (bold) {
            view.setTypeface(Typeface.DEFAULT, Typeface.BOLD);
        }
        return view;
    }

    private TextView addText(LinearLayout parent, String value, int size, int color, boolean bold, int top) {
        TextView view = text(value, size, color, bold);
        parent.addView(view, spacing(top));
        return view;
    }

    private Button button(String label, boolean primary, Runnable onClick) {
        Button button = new Button(this);
        button.setText(label);
        button.setAllCaps(false);
        button.setTextSize(15);
        button.setTextColor(primary ? WHITE : GREEN);
        button.setMinWidth(0);
        button.setMinimumWidth(0);
        button.setMinHeight(dp(46));
        button.setMinimumHeight(dp(46));
        button.setPadding(dp(10), dp(7), dp(10), dp(7));
        button.setBackground(touchBackground(primary ? GREEN : WHITE, primary ? GREEN : LINE, 12));
        button.setOnClickListener(view -> onClick.run());
        return button;
    }

    private void field(LinearLayout parent, String label, String value, String hint, int length,
                       java.util.function.Consumer<String> onChange) {
        TextView labelView = addText(parent, label, 14, INK, true, 14);
        EditText edit = new EditText(this);
        edit.setId(View.generateViewId());
        labelView.setLabelFor(edit.getId());
        edit.setInputType(InputType.TYPE_CLASS_NUMBER);
        edit.setSingleLine(true);
        edit.setTextColor(INK);
        edit.setHintTextColor(MUTED);
        edit.setTextSize(17);
        edit.setMinHeight(dp(50));
        edit.setPadding(dp(12), dp(8), dp(12), dp(8));
        edit.setBackground(background(PAPER, LINE, 10));
        edit.setFilters(new InputFilter[]{new InputFilter.LengthFilter(length)});
        edit.setText(value);
        edit.setHint(hint);
        edit.addTextChangedListener(new TextWatcher() {
            public void beforeTextChanged(CharSequence text, int start, int count, int after) {}
            public void onTextChanged(CharSequence text, int start, int before, int count) {
                onChange.accept(text.toString());
            }
            public void afterTextChanged(Editable text) {}
        });
        parent.addView(edit, spacing(5));
    }

    private GradientDrawable background(int fill, int stroke, int radius) {
        GradientDrawable drawable = new GradientDrawable();
        drawable.setColor(fill);
        drawable.setCornerRadius(dp(radius));
        drawable.setStroke(dp(1), stroke);
        return drawable;
    }

    private RippleDrawable touchBackground(int fill, int stroke, int radius) {
        return new RippleDrawable(ColorStateList.valueOf(0x22682050), background(fill, stroke, radius), null);
    }

    private LinearLayout.LayoutParams spacing(int top) {
        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(-1, -2);
        params.topMargin = dp(top);
        return params;
    }

    private int dp(int value) {
        return Math.round(value * getResources().getDisplayMetrics().density);
    }

    private static void setText(TextView view, String value) {
        if (!value.contentEquals(view.getText())) {
            view.setText(value);
        }
    }

    private static int readRequired(String input) {
        int number = Integer.parseInt(input.trim());
        if (number < 0 || number > Training.MAX_REPS) {
            throw new IllegalArgumentException("次数超限");
        }
        return number;
    }

    private static int readPositive(String input) {
        int number = readRequired(input);
        if (number == 0) {
            throw new IllegalArgumentException("次数必须大于零");
        }
        return number;
    }

    private static String describePlan(Training.Plan plan) {
        return switch (plan.mode()) {
            case TIMED -> "限时 " + plan.seconds() + " 秒";
            case FREE -> "自由跳";
            case TARGET -> "目标 " + plan.goal() + " 下";
        };
    }

    private static String duration(long durationMs) {
        long seconds = durationMs / 1000;
        return String.format(Locale.ROOT, "%02d:%02d", seconds / 60, seconds % 60);
    }
}
