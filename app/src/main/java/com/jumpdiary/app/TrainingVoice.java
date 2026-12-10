package com.jumpdiary.app;

import android.content.Context;
import android.media.AudioAttributes;
import android.media.SoundPool;
import android.util.SparseBooleanArray;

import com.jumpdiary.app.core.TrainingFeedback.Cue;

import java.util.EnumMap;

final class TrainingVoice implements AutoCloseable {
    private final SoundPool pool = new SoundPool.Builder()
            .setMaxStreams(1)
            .setAudioAttributes(new AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_MEDIA)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                    .build())
            .build();
    private final EnumMap<Cue, Integer> clips = new EnumMap<>(Cue.class);
    private final SparseBooleanArray ready = new SparseBooleanArray();
    private int playing;

    TrainingVoice(Context context) {
        pool.setOnLoadCompleteListener((source, sound, status) -> ready.put(sound, status == 0));
        for (Cue cue : Cue.values()) {
            int resource = switch (cue) {
                case TEN_SECONDS -> R.raw.voice_ten_seconds;
                case FIVE -> R.raw.voice_five;
                case FOUR -> R.raw.voice_four;
                case THREE -> R.raw.voice_three;
                case TWO -> R.raw.voice_two;
                case ONE -> R.raw.voice_one;
                case START -> R.raw.voice_start;
                case TEN_REPS -> R.raw.voice_ten_reps;
                case TIME_DONE -> R.raw.voice_time_done;
                case TARGET_REACHED -> R.raw.voice_target_reached;
                case RETURN_TO_FRAME -> R.raw.voice_return_to_frame;
                case CONTINUE -> R.raw.voice_continue_jumping;
                case PAUSED -> R.raw.voice_paused;
                case RESUMED -> R.raw.voice_resumed;
            };
            clips.put(cue, pool.load(context, resource, 1));
        }
    }

    boolean play(Cue cue) {
        int sound = clips.get(cue);
        if (!ready.get(sound)) {
            return false;
        }
        stop();
        playing = pool.play(sound, 1f, 1f, 1, 0, 1f);
        return playing != 0;
    }

    void stop() {
        if (playing != 0) {
            pool.stop(playing);
            playing = 0;
        }
    }

    @Override
    public void close() {
        pool.setOnLoadCompleteListener(null);
        pool.release();
        playing = 0;
    }
}
