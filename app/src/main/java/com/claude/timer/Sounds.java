package com.claude.timer;

import android.content.Context;
import android.content.res.AssetFileDescriptor;
import android.media.AudioAttributes;
import android.media.SoundPool;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import java.util.ArrayList;
import java.util.HashMap;

/** Plays the timer sounds (assets/sounds/*.wav), repeating each for the chosen length. */
public class Sounds {
    private static Sounds inst;
    static final String[] IDS = {"chime", "bell", "marimba", "beep", "rising", "gong"};
    static final double[] PERIOD = {1.3, 3.6, 1.2, 1.0, 0.9, 2.5};

    final SoundPool pool;
    final HashMap<String, Integer> ids = new HashMap<String, Integer>();
    final HashMap<String, Double> period = new HashMap<String, Double>();
    final ArrayList<Integer> streams = new ArrayList<Integer>();
    final Handler h = new Handler(Looper.getMainLooper());

    private Sounds(Context c) {
        AudioAttributes aa = new AudioAttributes.Builder()
                .setUsage(AudioAttributes.USAGE_ALARM)
                .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION).build();
        pool = new SoundPool.Builder().setMaxStreams(12).setAudioAttributes(aa).build();
        for (int i = 0; i < IDS.length; i++) {
            try {
                AssetFileDescriptor fd = c.getAssets().openFd("sounds/" + IDS[i] + ".wav");
                ids.put(IDS[i], pool.load(fd, 1));
                period.put(IDS[i], PERIOD[i]);
            } catch (Exception e) { }
        }
    }

    static synchronized Sounds get(Context c) {
        if (inst == null) inst = new Sounds(c.getApplicationContext());
        return inst;
    }

    public void play(final String id, final double len, final float vol) {
        h.post(new Runnable() {
            public void run() {
                stopNow();
                Integer sid = ids.get(id);
                Double p0 = period.get(id);
                if (sid == null) { sid = ids.get("chime"); p0 = 1.3; }
                if (sid == null) return;
                final int s = sid;
                final long step = (long) ((p0 == null ? 1.3 : p0) * 1000);
                final long end = SystemClock.uptimeMillis() + (long) (Math.max(1, len) * 1000);
                h.post(new Runnable() {
                    public void run() {
                        streams.add(pool.play(s, vol, vol, 1, 0, 1f));
                        if (SystemClock.uptimeMillis() + step < end - 300) h.postDelayed(this, step);
                    }
                });
            }
        });
    }

    public void stop() {
        h.post(new Runnable() { public void run() { stopNow(); } });
    }

    void stopNow() {
        h.removeCallbacksAndMessages(null);
        for (int s : streams) pool.stop(s);
        streams.clear();
    }
}
