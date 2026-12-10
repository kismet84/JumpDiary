package com.jumpdiary.app;

import android.app.Activity;
import android.graphics.Bitmap;
import android.graphics.Matrix;
import android.graphics.Rect;
import android.net.Uri;
import android.view.View;
import android.os.SystemClock;

import androidx.camera.core.Camera;
import androidx.camera.core.CameraSelector;
import androidx.camera.core.CameraState;
import androidx.camera.core.ImageAnalysis;
import androidx.camera.core.ImageProxy;
import androidx.camera.core.Preview;
import androidx.camera.core.UseCaseGroup;
import androidx.camera.core.ViewPort;
import androidx.camera.lifecycle.ProcessCameraProvider;
import androidx.camera.view.PreviewView;
import androidx.core.content.ContextCompat;
import androidx.lifecycle.LifecycleOwner;
import androidx.lifecycle.LiveData;
import androidx.lifecycle.Observer;

import com.google.common.util.concurrent.ListenableFuture;
import com.google.mediapipe.framework.image.BitmapImageBuilder;
import com.google.mediapipe.framework.image.MPImage;
import com.google.mediapipe.tasks.components.containers.NormalizedLandmark;
import com.google.mediapipe.tasks.core.BaseOptions;
import com.google.mediapipe.tasks.vision.core.RunningMode;
import com.google.mediapipe.tasks.vision.poselandmarker.PoseLandmarker;
import com.jumpdiary.app.core.FootTracker;
import com.jumpdiary.app.core.JumpDetector;

import java.nio.ByteBuffer;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.function.Consumer;

final class PoseCamera implements AutoCloseable {
    interface Listener {
        void onPose(long time, boolean visible, JumpDetector.Observation observation);
        void onCameraError();
        void onVideoStatus(TrainingVideo.Status status);
    }

    private final Activity activity;
    private final Listener listener;
    private final CameraSelector lens;
    private final boolean videoRequested;
    private final ExecutorService worker = Executors.newSingleThreadExecutor();
    private final JumpDetector detector = new JumpDetector();
    private final FootTracker feet;
    private final byte[] lumaGrid;
    private ProcessCameraProvider provider;
    private ImageAnalysis analysis;
    private Preview preview;
    private TrainingVideo video;
    private LiveData<CameraState> videoCameraState;
    private Observer<CameraState> videoCameraObserver;
    private PoseLandmarker model;
    private static final int[] TRACKED_POINTS = {0, 11, 12, 23, 24, 27, 28};

    private long lastTimestamp = -1;
    private long firstSensorTime;
    private long firstUptime;
    private volatile long countAfter = Long.MAX_VALUE;
    private volatile boolean closed;
    private boolean counting;

    PoseCamera(Activity activity, boolean front, boolean feetOnly, boolean videoRequested, Listener listener) {
        this.activity = activity;
        this.listener = listener;
        lens = front ? CameraSelector.DEFAULT_FRONT_CAMERA : CameraSelector.DEFAULT_BACK_CAMERA;
        this.videoRequested = videoRequested;
        feet = feetOnly ? new FootTracker() : null;
        lumaGrid = feetOnly ? new byte[FootTracker.WIDTH * FootTracker.HEIGHT] : null;
    }

    void start(LifecycleOwner owner, PreviewView view) {
        if (feet != null) {
            connectWhenLaidOut(owner, view);
            return;
        }
        worker.execute(() -> {
            try {
                BaseOptions base = BaseOptions.builder()
                        .setModelAssetPath("pose_landmarker_lite.task")
                        .build();
                model = PoseLandmarker.createFromOptions(activity,
                        PoseLandmarker.PoseLandmarkerOptions.builder()
                                .setBaseOptions(base)
                                .setRunningMode(RunningMode.VIDEO)
                                .setMinTrackingConfidence(.40f)
                                .setMinPosePresenceConfidence(.45f)
                                .setNumPoses(1)
                                .build());
                activity.runOnUiThread(() -> connect(owner, view));
            } catch (RuntimeException | LinkageError failure) {
                reportError();
            }
        });
    }

    void arm(long firstFrameTime) {
        countAfter = firstFrameTime;
    }

    boolean startVideo(String trainingId, Consumer<Uri> onFinished) {
        if (closed || video == null) {
            return false;
        }
        video.start(activity, trainingId, listener::onVideoStatus, onFinished);
        return true;
    }

    void setVideoPaused(boolean paused) {
        if (!closed && video != null) {
            video.setPaused(paused);
        }
    }

    private void connectWhenLaidOut(LifecycleOwner owner, PreviewView view) {
        if (view.getViewPort() != null) {
            connect(owner, view);
            return;
        }
        view.addOnLayoutChangeListener(new View.OnLayoutChangeListener() {
            @Override
            public void onLayoutChange(View changed, int left, int top, int right, int bottom,
                                       int oldLeft, int oldTop, int oldRight, int oldBottom) {
                if (closed || view.getViewPort() != null) {
                    changed.removeOnLayoutChangeListener(this);
                    if (!closed) {
                        connect(owner, view);
                    }
                }
            }
        });
    }

    private void connect(LifecycleOwner owner, PreviewView view) {
        if (closed) {
            return;
        }
        ListenableFuture<ProcessCameraProvider> future = ProcessCameraProvider.getInstance(activity);
        future.addListener(() -> {
            if (closed) {
                return;
            }
            try {
                provider = future.get();
                preview = new Preview.Builder().build();
                preview.setSurfaceProvider(view.getSurfaceProvider());
                analysis = new ImageAnalysis.Builder()
                        .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
                        .build();
                analysis.setAnalyzer(worker, this::analyze);
                ViewPort viewPort = feet == null ? null : view.getViewPort();
                if (feet != null && viewPort == null) {
                    reportError();
                    return;
                }
                if (!videoRequested || !bindWithVideo(owner, viewPort)) {
                    bind(owner, viewPort, null);
                    if (videoRequested) {
                        listener.onVideoStatus(TrainingVideo.Status.UNAVAILABLE);
                    }
                }
            } catch (Exception failure) {
                reportError();
            }
        }, ContextCompat.getMainExecutor(activity));
    }

    private boolean bindWithVideo(LifecycleOwner owner, ViewPort viewPort) {
        TrainingVideo candidate = null;
        try {
            candidate = new TrainingVideo();
            Camera bound = bind(owner, viewPort, candidate);
            video = candidate;
            observeVideoCamera(bound, owner, viewPort);
            return true;
        } catch (RuntimeException unsupported) {
            stopObservingVideoCamera();
            video = null;
            if (candidate != null) {
                provider.unbind(preview, analysis, candidate.capture());
            }
            return false;
        }
    }

    private void observeVideoCamera(Camera bound, LifecycleOwner owner, ViewPort viewPort) {
        videoCameraState = bound.getCameraInfo().getCameraState();
        videoCameraObserver = state -> {
            if (closed || video == null || state == null || state.getError() == null
                    || state.getError().getCode() != CameraState.ERROR_STREAM_CONFIG) {
                return;
            }
            // A device can reject the session's stream configuration after binding succeeds.
            TrainingVideo unsupported = video;
            video = null;
            stopObservingVideoCamera();
            unsupported.stop();
            try {
                provider.unbind(preview, analysis, unsupported.capture());
                bind(owner, viewPort, null);
                listener.onVideoStatus(TrainingVideo.Status.UNAVAILABLE);
            } catch (RuntimeException failure) {
                reportError();
            }
        };
        videoCameraState.observe(owner, videoCameraObserver);
    }

    private void stopObservingVideoCamera() {
        if (videoCameraState != null) {
            videoCameraState.removeObserver(videoCameraObserver);
            videoCameraState = null;
            videoCameraObserver = null;
        }
    }

    private Camera bind(LifecycleOwner owner, ViewPort viewPort, TrainingVideo video) {
        UseCaseGroup.Builder group = new UseCaseGroup.Builder().addUseCase(preview).addUseCase(analysis);
        if (viewPort != null) {
            group.setViewPort(viewPort);
        }
        if (video != null) {
            group.addUseCase(video.capture());
        }
        return provider.bindToLifecycle(owner, lens, group.build());
    }

    private void analyze(ImageProxy frame) {
        Bitmap source = null;
        Bitmap upright = null;
        MPImage image = null;
        boolean frameClosed = false;
        try {
            if (closed) {
                return;
            }
            long time = captureTime(frame.getImageInfo().getTimestamp());
            int rotation = frame.getImageInfo().getRotationDegrees();
            boolean activeFrame = time >= countAfter;
            if (feet != null) {
                readFootFrame(frame, rotation);
                if (activeFrame && !counting) {
                    feet.beginCounting();
                }
                counting = activeFrame;
                FootTracker.Frame result = feet.accept(lumaGrid, time);
                publish(time, result.visible(), result.observation());
                return;
            }
            source = frame.toBitmap();
            frame.close();
            frameClosed = true;
            if (rotation == 0) {
                upright = source;
            } else {
                Matrix transform = new Matrix();
                transform.postRotate(rotation);
                upright = Bitmap.createBitmap(source, 0, 0, source.getWidth(), source.getHeight(),
                        transform, true);
            }
            image = new BitmapImageBuilder(upright).build();
            List<List<NormalizedLandmark>> poses = model.detectForVideo(image, time).landmarks();
            JumpDetector.Sample sample = poses.isEmpty() ? null : sample(time, poses.get(0));
            if (sample == null) {
                publish(time, false, new JumpDetector.Observation(false, false));
                return;
            }
            if (activeFrame && !counting) {
                detector.beginCounting();
            }
            counting = activeFrame;
            JumpDetector.Observation observation = detector.accept(sample);
            publish(time, true, observation);
        } catch (RuntimeException | LinkageError failure) {
            reportError();
        } finally {
            if (image != null) {
                image.close();
            }
            if (upright != null && upright != source) {
                upright.recycle();
            }
            if (source != null) {
                source.recycle();
            }
            if (!frameClosed) {
                frame.close();
            }
        }
    }

    private void readFootFrame(ImageProxy frame, int rotation) {
        Rect crop = frame.getCropRect();
        ImageProxy.PlaneProxy plane = frame.getPlanes()[0];
        ByteBuffer luma = plane.getBuffer();
        int firstPixel = luma.position();
        int rowStride = plane.getRowStride();
        int pixelStride = plane.getPixelStride();
        for (int y = 0; y < FootTracker.HEIGHT; y++) {
            float vertical = (y + .5f) / FootTracker.HEIGHT;
            for (int x = 0; x < FootTracker.WIDTH; x++) {
                float horizontal = (x + .5f) / FootTracker.WIDTH;
                float sourceX;
                float sourceY;
                switch (rotation) {
                    case 90 -> {
                        sourceX = vertical;
                        sourceY = 1f - horizontal;
                    }
                    case 180 -> {
                        sourceX = 1f - horizontal;
                        sourceY = 1f - vertical;
                    }
                    case 270 -> {
                        sourceX = 1f - vertical;
                        sourceY = horizontal;
                    }
                    default -> {
                        sourceX = horizontal;
                        sourceY = vertical;
                    }
                }
                int column = crop.left + (int) (sourceX * crop.width());
                int row = crop.top + (int) (sourceY * crop.height());
                lumaGrid[y * FootTracker.WIDTH + x] =
                        luma.get(firstPixel + row * rowStride + column * pixelStride);
            }
        }
    }

    private long captureTime(long sensorTime) {
        long now = SystemClock.uptimeMillis();
        if (firstSensorTime == 0 || sensorTime < firstSensorTime) {
            firstSensorTime = sensorTime;
            firstUptime = now;
        }
        long capture = firstUptime + (sensorTime - firstSensorTime) / 1_000_000L;
        if (now - capture > 800 || capture > now + 80) {
            firstSensorTime = sensorTime;
            firstUptime = now;
            capture = now;
        }
        lastTimestamp = Math.max(lastTimestamp + 1, Math.min(capture, now));
        return lastTimestamp;
    }

    private JumpDetector.Sample sample(long time, List<NormalizedLandmark> points) {
        for (int index : TRACKED_POINTS) {
            NormalizedLandmark point = points.get(index);
            float minimumVisibility = index >= 27 ? .34f : .42f;
            if (point.visibility().orElse(0f) < minimumVisibility
                    || point.x() < .015f || point.x() > .985f
                    || point.y() < .015f || point.y() > .985f) {
                return null;
            }
        }
        float shoulders = averageY(points, 11, 12);
        float hips = averageY(points, 23, 24);
        float torso = hips - shoulders;
        if (torso < .055f) {
            return null;
        }
        return new JumpDetector.Sample(time, hips, points.get(27).y(), points.get(28).y(), torso);
    }

    private static float averageY(List<NormalizedLandmark> points, int first, int second) {
        return (points.get(first).y() + points.get(second).y()) / 2f;
    }

    private void publish(long time, boolean visible, JumpDetector.Observation observation) {
        activity.runOnUiThread(() -> {
            if (!closed) {
                listener.onPose(time, visible, observation);
            }
        });
    }

    private void reportError() {
        activity.runOnUiThread(() -> {
            if (!closed) {
                listener.onCameraError();
            }
        });
    }

    @Override
    public void close() {
        if (closed) {
            return;
        }
        closed = true;
        stopObservingVideoCamera();
        if (video != null) {
            video.stop();
        }
        if (analysis != null) {
            analysis.clearAnalyzer();
        }
        if (provider != null && preview != null && analysis != null) {
            if (video == null) {
                provider.unbind(preview, analysis);
            } else {
                provider.unbind(preview, analysis, video.capture());
            }
        }
        worker.execute(() -> {
            if (model != null) {
                model.close();
            }
        });
        worker.shutdown();
    }
}
