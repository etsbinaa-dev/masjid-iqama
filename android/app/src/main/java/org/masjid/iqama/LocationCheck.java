package org.masjid.iqama;

import android.Manifest;
import android.annotation.SuppressLint;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.pm.PackageManager;
import android.location.Location;
import android.location.LocationManager;
import android.os.Build;
import android.os.CancellationSignal;
import android.os.Handler;
import android.os.Looper;
import androidx.core.content.ContextCompat;
import org.json.JSONArray;
import org.json.JSONObject;

/**
 * قبل كل صلاة: يأخذ موقع الجوال (والتطبيق مغلق) ويختار أقرب مسجد،
 * ثم يضبط تنبيه تلك الصلاة على وقت ذلك المسجد.
 * يحتاج إذن الموقع "السماح طوال الوقت"؛ دونه يبقى التنبيه على آخر مسجد اختاره التطبيق.
 * نتيجة كل فحص تُحفظ (bgLog) لتظهر في الإعدادات.
 */
final class LocationCheck {

    // موقع الشبكة أولاً (سريع داخل المباني)، ثم GPS إن لم يأتِ
    private static final long NET_WAIT_MS = 8000;
    private static final long GPS_WAIT_MS = 15000;
    // آخر موقع معروف لا نعتمده إن كان أقدم من 20 دقيقة (كان 3 ساعات فيختار مسجد البيت وأنت خارجه)
    private static final long MAX_AGE_MS = 20 * 60 * 1000L;
    private static final String PREFS = "iqama_bg";
    // أبعد من 10 كم عن كل المساجد المحفوظة = سفر: يتوقف تنبيه هذه الصلاة حتى الرجوع
    private static final float TRAVEL_M = 10_000f;

    private LocationCheck() {}

    static boolean allowed(Context c) {
        boolean fg = granted(c, Manifest.permission.ACCESS_COARSE_LOCATION)
            || granted(c, Manifest.permission.ACCESS_FINE_LOCATION);
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) return fg;
        return fg && granted(c, Manifest.permission.ACCESS_BACKGROUND_LOCATION);
    }

    private static boolean granted(Context c, String p) {
        return ContextCompat.checkSelfPermission(c, p) == PackageManager.PERMISSION_GRANTED;
    }

    /** slot = رقم تنبيه الصلاة (1 الفجر، 3 العصر، ...). */
    @SuppressLint("MissingPermission")
    static void run(Context c, int slot, BroadcastReceiver.PendingResult pr) {
        if (!allowed(c)) {
            log(c, slot, "noperm", null, -1, null);
            pr.finish();
            return;
        }
        LocationManager lm = (LocationManager) c.getSystemService(Context.LOCATION_SERVICE);
        if (lm == null) {
            log(c, slot, "noloc", null, -1, null);
            pr.finish();
            return;
        }
        final boolean[] done = { false };
        class Finish {
            void with(Location loc, String src) {
                synchronized (done) {
                    if (done[0]) return;
                    done[0] = true;
                }
                try {
                    if (loc == null) { loc = lastKnown(lm); src = "last"; }
                    if (loc == null) log(c, slot, "noloc", null, -1, null);
                    else apply(c, slot, loc, src);
                } catch (Exception e) {
                    log(c, slot, "error", null, -1, null);
                } finally {
                    pr.finish();
                }
            }
        }
        Finish finish = new Finish();
        boolean net = lm.isProviderEnabled(LocationManager.NETWORK_PROVIDER);
        boolean gps = lm.isProviderEnabled(LocationManager.GPS_PROVIDER);
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R || (!net && !gps)) {
            finish.with(null, null);
            return;
        }
        Handler handler = new Handler(Looper.getMainLooper());
        // GPS بعد فشل الشبكة (أو مباشرة إن كانت الشبكة مطفأة)
        Runnable tryGps = () -> {
            if (!gps) { finish.with(null, null); return; }
            CancellationSignal cg = new CancellationSignal();
            try {
                lm.getCurrentLocation(LocationManager.GPS_PROVIDER, cg, ContextCompat.getMainExecutor(c), l -> finish.with(l, "gps"));
                handler.postDelayed(() -> { cg.cancel(); finish.with(null, null); }, GPS_WAIT_MS);
            } catch (Exception e) {
                finish.with(null, null);
            }
        };
        if (!net) { tryGps.run(); return; }
        CancellationSignal cn = new CancellationSignal();
        final boolean[] netDone = { false };
        try {
            lm.getCurrentLocation(LocationManager.NETWORK_PROVIDER, cn, ContextCompat.getMainExecutor(c), l -> {
                synchronized (netDone) { if (netDone[0]) return; netDone[0] = true; }
                if (l != null) finish.with(l, "net"); else tryGps.run();
            });
            handler.postDelayed(() -> {
                synchronized (netDone) { if (netDone[0]) return; netDone[0] = true; }
                cn.cancel();
                tryGps.run();
            }, NET_WAIT_MS);
        } catch (Exception e) {
            tryGps.run();
        }
    }

    @SuppressLint("MissingPermission")
    private static Location lastKnown(LocationManager lm) {
        Location best = null;
        try {
            for (String p : lm.getProviders(true)) {
                Location l = lm.getLastKnownLocation(p);
                if (l != null && (best == null || l.getTime() > best.getTime())) best = l;
            }
        } catch (SecurityException ignored) {
        }
        if (best == null || System.currentTimeMillis() - best.getTime() > MAX_AGE_MS) return null;
        return best;
    }

    /** يختار أقرب مسجد ويضبط تنبيه هذه الصلاة على وقته. */
    private static void apply(Context c, int slot, Location here, String src) {
        JSONArray variants = IqamaAlarms.loadVariants(c);
        JSONObject best = null;
        float bestD = Float.MAX_VALUE;
        float[] d = new float[1];
        for (int i = 0; i < variants.length(); i++) {
            JSONObject v = variants.optJSONObject(i);
            if (v == null || !v.has("lat") || !v.has("lng")) continue;
            Location.distanceBetween(here.getLatitude(), here.getLongitude(), v.optDouble("lat"), v.optDouble("lng"), d);
            if (d[0] < bestD) {
                bestD = d[0];
                best = v;
            }
        }
        if (best == null) { log(c, slot, "novariant", here, -1, src); return; }
        if (bestD > TRAVEL_M) {
            JSONObject cur = IqamaAlarms.find(c, slot);
            if (cur != null) {
                try { cur.put("off", true); IqamaAlarms.updateOne(c, cur); } catch (Exception ignored) {}
            }
            log(c, slot, "travel", here, bestD, src);
            return;
        }
        JSONArray alarms = best.optJSONArray("alarms");
        if (alarms != null) for (int i = 0; i < alarms.length(); i++) {
            JSONObject a = alarms.optJSONObject(i);
            if (a != null && a.optInt("id") == slot) {
                IqamaAlarms.updateOne(c, a);
                JSONObject r = log(c, slot, "applied", here, bestD, src);
                try { r.put("body", a.optString("body")); c.getSharedPreferences(PREFS, 0).edit().putString("last", r.toString()).apply(); } catch (Exception ignored) {}
                return;
            }
        }
        log(c, slot, "noalarm", here, bestD, src);
    }

    private static JSONObject log(Context c, int slot, String outcome, Location here, float dist, String src) {
        JSONObject r = new JSONObject();
        try {
            r.put("at", System.currentTimeMillis());
            r.put("slot", slot);
            r.put("outcome", outcome);
            if (dist >= 0) r.put("dist", Math.round(dist));
            if (here != null) {
                r.put("acc", Math.round(here.hasAccuracy() ? here.getAccuracy() : 0));
                r.put("ageMin", Math.round((System.currentTimeMillis() - here.getTime()) / 60000f));
            }
            if (src != null) r.put("src", src);
        } catch (Exception ignored) {
        }
        c.getSharedPreferences(PREFS, 0).edit().putString("last", r.toString()).apply();
        return r;
    }

    static JSONObject lastLog(Context c) {
        try {
            return new JSONObject(c.getSharedPreferences(PREFS, 0).getString("last", "{}"));
        } catch (Exception e) {
            return new JSONObject();
        }
    }
}
