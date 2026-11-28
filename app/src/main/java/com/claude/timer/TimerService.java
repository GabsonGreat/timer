package com.claude.timer;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Intent;
import android.graphics.drawable.Icon;
import android.os.Build;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.os.PowerManager;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import org.json.JSONArray;
import org.json.JSONObject;

/**
 * Keeps time while the app is in the background or the screen is off:
 * fires alert/finish sounds and shows the live time in a notification.
 */
public class TimerService extends Service {
    public interface Listener { void onState(String json); }
    public static volatile Listener listener;
    public static volatile TimerService inst;

    static final String[] KEYS = {"up", "down"};
    static final int PI_FLAGS = 0x04000000 /*IMMUTABLE*/ | 0x08000000 /*UPDATE_CURRENT*/;

    static class Clock {
        double target = 300, elapsed = 0;
        long start = 0;
        boolean done = false;
        ArrayList<Integer> alerts = new ArrayList<Integer>();
        HashSet<Integer> fired = new HashSet<Integer>();
        double now() {
            double e = elapsed + (start > 0 ? (System.currentTimeMillis() - start) / 1000.0 : 0);
            return Math.min(target, e);
        }
        boolean running() { return start > 0; }
        boolean paused() { return start == 0 && elapsed > 0 && !done; }
    }

    final HashMap<String, Clock> clocks = new HashMap<String, Clock>();
    String mode = "down";
    boolean muted = false, show = true;
    String sAlert = "chime", sEnd = "bell";
    double sLen = 5, sVol = 0.8;
    final Handler h = new Handler(Looper.getMainLooper());
    PowerManager.WakeLock wl;
    boolean fg = false;

    final Runnable tick = new Runnable() {
        public void run() {
            step();
            if (anyRunning()) h.postDelayed(this, 500);
        }
    };

    @Override
    public void onCreate() {
        super.onCreate();
        inst = this;
        clocks.put("up", new Clock());
        clocks.put("down", new Clock());
        NotificationManager nm = (NotificationManager) getSystemService(NOTIFICATION_SERVICE);
        NotificationChannel run = new NotificationChannel("timer", "Running timer", NotificationManager.IMPORTANCE_LOW);
        run.setShowBadge(false);
        nm.createNotificationChannel(run);
        NotificationChannel done = new NotificationChannel("done", "Timer finished", NotificationManager.IMPORTANCE_HIGH);
        done.setSound(null, null);
        done.enableVibration(true);
        done.setVibrationPattern(new long[]{0, 300, 150, 300, 150, 600});
        nm.createNotificationChannel(done);
        Sounds.get(this);
    }

    @Override public IBinder onBind(Intent i) { return null; }

    @Override
    public int onStartCommand(Intent i, int flags, int id) {
        String a = i == null ? null : i.getAction();
        if ("STATE".equals(a)) {
            parse(i.getStringExtra("json"));
        } else if ("TOGGLE".equals(a)) {
            String k = shownKey();
            Clock c = clocks.get(k);
            if (c.running()) { c.elapsed = c.now(); c.start = 0; }
            else {
                if (c.done || c.now() >= c.target) reset(c);
                for (int al : c.alerts) if (c.now() > trig(k, c, al)) c.fired.add(al);
                c.start = System.currentTimeMillis();
            }
            tell();
        } else if ("RESET".equals(a)) {
            reset(clocks.get(shownKey()));
            Sounds.get(this).stop();
            tell();
        } else if ("STOPSOUND".equals(a)) {
            Sounds.get(this).stop();
            ((NotificationManager) getSystemService(NOTIFICATION_SERVICE)).cancel(2);
        }
        reconcile();
        return START_NOT_STICKY;
    }

    @Override
    public void onDestroy() {
        h.removeCallbacksAndMessages(null);
        wake(false);
        if (inst == this) inst = null;
        super.onDestroy();
    }

    // ---- state in/out (same shape the page uses) ----
    void parse(String json) {
        if (json == null) return;
        try {
            JSONObject o = new JSONObject(json);
            mode = o.optString("mode", mode);
            muted = o.optBoolean("muted", muted);
            show = o.optBoolean("show", show);
            JSONObject s = o.optJSONObject("snd");
            if (s != null) {
                sAlert = s.optString("alert", sAlert);
                sEnd = s.optString("end", sEnd);
                sLen = s.optDouble("len", sLen);
                sVol = s.optDouble("vol", sVol);
            }
            JSONObject cs = o.optJSONObject("clocks");
            if (cs != null) for (String k : KEYS) {
                JSONObject j = cs.optJSONObject(k);
                if (j == null) continue;
                Clock c = clocks.get(k);
                c.target = j.optDouble("target", c.target);
                c.elapsed = j.optDouble("elapsed", 0);
                c.start = j.optLong("start", 0);
                c.done = j.optBoolean("done", false);
                c.alerts.clear();
                JSONArray al = j.optJSONArray("alerts");
                if (al != null) for (int n = 0; n < al.length(); n++) c.alerts.add(al.optInt(n));
                Collections.sort(c.alerts);
                c.fired.clear();
                JSONArray fi = j.optJSONArray("fired");
                if (fi != null) for (int n = 0; n < fi.length(); n++) c.fired.add(fi.optInt(n));
            }
        } catch (Exception e) { }
    }

    public String toJson() {
        try {
            JSONObject o = new JSONObject();
            JSONObject cs = new JSONObject();
            for (String k : KEYS) {
                Clock c = clocks.get(k);
                JSONObject j = new JSONObject();
                j.put("target", c.target);
                j.put("elapsed", c.elapsed);
                j.put("start", c.start);
                j.put("done", c.done);
                j.put("alerts", new JSONArray(c.alerts));
                j.put("fired", new JSONArray(new ArrayList<Integer>(c.fired)));
                cs.put(k, j);
            }
            o.put("clocks", cs);
            o.put("mode", mode);
            return o.toString();
        } catch (Exception e) { return ""; }
    }

    // ---- engine ----
    static double trig(String k, Clock c, int a) { return "up".equals(k) ? a : c.target - a; }

    void reset(Clock c) { c.elapsed = 0; c.start = 0; c.done = false; c.fired.clear(); }

    boolean anyRunning() { for (String k : KEYS) if (clocks.get(k).running()) return true; return false; }

    boolean anyActive() {
        for (String k : KEYS) { Clock c = clocks.get(k); if (c.running() || c.paused()) return true; }
        return false;
    }

    void step() {
        boolean changed = false;
        for (String k : KEYS) {
            Clock c = clocks.get(k);
            if (!c.running()) continue;
            double e = c.now();
            boolean rang = false;
            for (int a : c.alerts) {
                if (a < c.target && !c.fired.contains(a) && e >= trig(k, c, a)) {
                    c.fired.add(a);
                    if (!rang && !muted) Sounds.get(this).play(sAlert, sLen, (float) sVol);
                    rang = true;
                    changed = true;
                }
            }
            if (e >= c.target) {
                c.elapsed = c.target; c.start = 0; c.done = true;
                if (!muted) Sounds.get(this).play(sEnd, sLen + 3, (float) sVol);
                finished(k, c);
                changed = true;
            }
        }
        if (changed) { tell(); reconcile(); }
    }

    void tell() {
        Listener l = listener;
        if (l != null) l.onState(toJson());
        if (fg) notifyRunning();
    }

    void reconcile() {
        boolean run = anyRunning();
        if (anyActive()) {
            if (!fg) {
                Notification n = build();
                if (Build.VERSION.SDK_INT >= 34) startForeground(1, n, 0x40000000 /*SPECIAL_USE*/);
                else startForeground(1, n);
                fg = true;
            } else notifyRunning();
            wake(run);
            h.removeCallbacks(tick);
            if (run) h.post(tick);
        } else {
            h.removeCallbacks(tick);
            wake(false);
            if (fg) { stopForeground(true); fg = false; }
            stopSelf();
        }
    }

    void wake(boolean on) {
        if (on && wl == null) {
            PowerManager pm = (PowerManager) getSystemService(POWER_SERVICE);
            wl = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "timer:running");
            wl.acquire(12 * 60 * 60 * 1000L);
        } else if (!on && wl != null) {
            if (wl.isHeld()) wl.release();
            wl = null;
        }
    }

    // ---- notifications ----
    String shownKey() {
        Clock c = clocks.get(mode);
        if (c != null && (c.running() || c.paused())) return mode;
        for (String k : KEYS) { Clock o = clocks.get(k); if (o.running() || o.paused()) return k; }
        return mode == null || clocks.get(mode) == null ? "down" : mode;
    }

    static String fmt(double s) {
        long t = Math.max(0, Math.round(s));
        long hh = t / 3600, m = t % 3600 / 60, x = t % 60;
        return hh > 0 ? String.format("%d:%02d:%02d", hh, m, x) : String.format("%d:%02d", m, x);
    }

    int icon() {
        int id = getResources().getIdentifier("ic_stat", "drawable", getPackageName());
        return id != 0 ? id : getApplicationInfo().icon;
    }

    PendingIntent openApp() {
        Intent i = new Intent(this, MainActivity.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_SINGLE_TOP);
        return PendingIntent.getActivity(this, 0, i, PI_FLAGS);
    }

    PendingIntent action(String a, int req) {
        return PendingIntent.getService(this, req, new Intent(this, TimerService.class).setAction(a), PI_FLAGS);
    }

    Notification build() {
        String k = shownKey();
        Clock c = clocks.get(k);
        boolean up = "up".equals(k);
        Notification.Builder b = new Notification.Builder(this, "timer")
                .setSmallIcon(icon()).setOngoing(true).setOnlyAlertOnce(true)
                .setCategory("stopwatch").setContentIntent(openApp())
                .setVisibility(Notification.VISIBILITY_PUBLIC);
        if (show) {
            if (c.running()) {
                b.setUsesChronometer(true).setShowWhen(true);
                if (up) b.setWhen(System.currentTimeMillis() - (long) (c.now() * 1000));
                else { b.setChronometerCountDown(true); b.setWhen(System.currentTimeMillis() + (long) ((c.target - c.now()) * 1000)); }
                b.setContentTitle(up ? "Counting up to " + fmt(c.target) : "Counting down from " + fmt(c.target));
            } else {
                b.setShowWhen(false);
                b.setContentTitle("Paused · " + (up ? fmt(Math.floor(c.now())) : fmt(Math.ceil(c.target - c.now())) + " left"));
            }
            b.setContentText(nextText(k, c));
        } else {
            b.setShowWhen(false).setContentTitle(c.running() ? "Timer running" : "Timer paused").setContentText("Tap to open");
        }
        String other = up ? "down" : "up";
        Clock oc = clocks.get(other);
        if (oc.running()) b.setSubText(up ? "Countdown also running" : "Count up also running");
        b.addAction(new Notification.Action.Builder((Icon) null, c.running() ? "Pause" : "Resume", action("TOGGLE", 1)).build());
        b.addAction(new Notification.Action.Builder((Icon) null, "Reset", action("RESET", 2)).build());
        return b.build();
    }

    String nextText(String k, Clock c) {
        double e = c.now();
        Integer best = null;
        for (int a : c.alerts) {
            if (a >= c.target || c.fired.contains(a) || trig(k, c, a) < e) continue;
            if (best == null || trig(k, c, a) < trig(k, c, best)) best = a;
        }
        if (best != null) return "Next chime at " + fmt(best) + ("up".equals(k) ? "" : " left");
        return c.alerts.isEmpty() ? "No sound alerts set" : "All alerts played";
    }

    void notifyRunning() {
        if (!fg || !anyActive()) return;
        ((NotificationManager) getSystemService(NOTIFICATION_SERVICE)).notify(1, build());
    }

    void finished(String k, Clock c) {
        boolean up = "up".equals(k);
        Notification n = new Notification.Builder(this, "done")
                .setSmallIcon(icon())
                .setContentTitle(up ? "Reached " + fmt(c.target) : "Time’s up!")
                .setContentText(up ? "Count up finished" : "Countdown from " + fmt(c.target) + " finished")
                .setCategory(Notification.CATEGORY_ALARM)
                .setAutoCancel(true)
                .setContentIntent(openApp())
                .setVisibility(Notification.VISIBILITY_PUBLIC)
                .addAction(new Notification.Action.Builder((Icon) null, "Stop sound", action("STOPSOUND", 3)).build())
                .build();
        ((NotificationManager) getSystemService(NOTIFICATION_SERVICE)).notify(2, n);
    }
}
