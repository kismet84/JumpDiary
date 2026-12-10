package com.jumpdiary.app;

import android.content.ContentUris;
import android.content.ContentValues;
import android.content.Context;
import android.database.Cursor;
import android.net.Uri;
import android.os.Build;
import android.os.Environment;
import android.provider.MediaStore;
import android.util.Log;

import androidx.camera.video.MediaStoreOutputOptions;
import androidx.camera.video.Quality;
import androidx.camera.video.QualitySelector;
import androidx.camera.video.Recorder;
import androidx.camera.video.Recording;
import androidx.camera.video.VideoCapture;
import androidx.camera.video.VideoRecordEvent;
import androidx.core.content.ContextCompat;

import java.util.Arrays;
import java.util.function.Consumer;

final class TrainingVideo {
    enum Status { RECORDING, PAUSED, SAVED, SAVED_PARTIAL, FAILED, UNAVAILABLE }

    private static final String TAG = "TrainingVideo";

    private final VideoCapture<Recorder> capture = VideoCapture.withOutput(new Recorder.Builder()
            .setQualitySelector(QualitySelector.fromOrderedList(Arrays.asList(Quality.HD, Quality.SD, Quality.LOWEST)))
            .build());
    private Recording recording;

    VideoCapture<Recorder> capture() {
        return capture;
    }

    void start(Context context, String trainingId, Consumer<Status> listener, Consumer<Uri> onFinished) {
        if (recording != null) {
            return;
        }
        Context app = context.getApplicationContext();
        ContentValues values = new ContentValues();
        values.put(MediaStore.Video.Media.DISPLAY_NAME, fileName(trainingId));
        values.put(MediaStore.Video.Media.MIME_TYPE, "video/mp4");
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            values.put(MediaStore.Video.Media.RELATIVE_PATH, Environment.DIRECTORY_MOVIES + "/JumpDiary");
        }
        try {
            MediaStoreOutputOptions output = new MediaStoreOutputOptions.Builder(
                    app.getContentResolver(), MediaStore.Video.Media.EXTERNAL_CONTENT_URI)
                    .setContentValues(values).build();
            recording = capture.getOutput().prepareRecording(app, output)
                    .start(ContextCompat.getMainExecutor(app), event -> onEvent(app, listener, onFinished, event));
        } catch (RuntimeException failure) {
            Log.w(TAG, "Cannot start video", failure);
            onFinished.accept(null);
            listener.accept(Status.FAILED);
        }
    }

    void setPaused(boolean paused) {
        if (recording != null) {
            if (paused) {
                recording.pause();
            } else {
                recording.resume();
            }
        }
    }

    void stop() {
        if (recording != null) {
            recording.stop();
            recording = null;
        }
    }

    private void onEvent(Context app, Consumer<Status> listener, Consumer<Uri> onFinished, VideoRecordEvent event) {
        if (event instanceof VideoRecordEvent.Finalize finished) {
            recording = null;
            Uri uri = finished.getOutputResults().getOutputUri();
            boolean hasUri = !Uri.EMPTY.equals(uri);
            Status status = outputStatus(finished.getError(), hasUri,
                    finished.getRecordingStats().getNumBytesRecorded());
            if (status == Status.FAILED && hasUri) {
                try {
                    app.getContentResolver().delete(uri, null, null);
                } catch (RuntimeException failure) {
                    Log.w(TAG, "Cannot remove incomplete video", failure);
                }
            }
            onFinished.accept(status == Status.FAILED ? null : uri);
            listener.accept(status);
        } else if (recording != null) {
            if (event instanceof VideoRecordEvent.Start || event instanceof VideoRecordEvent.Resume) {
                listener.accept(Status.RECORDING);
            } else if (event instanceof VideoRecordEvent.Pause) {
                listener.accept(Status.PAUSED);
            }
        }
    }

    private static String fileName(String trainingId) {
        return "JumpDiary_" + trainingId + ".mp4";
    }

    static Uri findSavedVideo(Context context, String trainingId) {
        Uri collection = MediaStore.Video.Media.EXTERNAL_CONTENT_URI;
        String filter = MediaStore.Video.Media.DISPLAY_NAME + " = ? AND " + MediaStore.Video.Media.SIZE
                + " > 0 AND " + MediaStore.Video.Media.DURATION + " > 0";
        String[] args = {fileName(trainingId)};
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            filter += " AND " + MediaStore.Video.Media.IS_PENDING + " = 0 AND "
                    + MediaStore.Video.Media.OWNER_PACKAGE_NAME + " = ?";
            args = new String[]{args[0], context.getPackageName()};
        }
        try (Cursor result = context.getContentResolver().query(collection,
                new String[]{MediaStore.Video.Media._ID}, filter, args, null)) {
            if (result == null || !result.moveToFirst()) {
                return null;
            }
            long id = result.getLong(0);
            return result.moveToNext() ? null : ContentUris.withAppendedId(collection, id);
        }
    }

    static Status outputStatus(int error, boolean hasUri, long bytes) {
        if (!hasUri || bytes <= 0) {
            return Status.FAILED;
        }
        return switch (error) {
            case VideoRecordEvent.Finalize.ERROR_NONE -> Status.SAVED;
            case VideoRecordEvent.Finalize.ERROR_SOURCE_INACTIVE,
                    VideoRecordEvent.Finalize.ERROR_INSUFFICIENT_STORAGE,
                    VideoRecordEvent.Finalize.ERROR_FILE_SIZE_LIMIT_REACHED,
                    VideoRecordEvent.Finalize.ERROR_DURATION_LIMIT_REACHED -> Status.SAVED_PARTIAL;
            default -> Status.FAILED;
        };
    }
}
