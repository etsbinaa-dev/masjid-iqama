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

    // نطلب موقع الشبكة وGPS معاً ونأخذ الأدق؛ نتوقف فوراً إن جاء موقع دقيق، وإلا ننتظر حتى 20 ثانية
    private static final long WAIT_MS = 20000;
    private static final float GOOD_ACC = 50f;
    // موقع أضعف دقة من هذا لا يغيّر المسجد (المساجد متقاربة، فقد يختار مسجداً آخر خطأً)
    private static final float MAX_ACC = 300f;
    // آخر موقع معروف لا نعتمده إن كان أقدم من 10 دقائق (الفحص يتكرر كل 15 دقيقة فالأفضل إبقاء التنبيه)
    private static final long MAX_AGE_MS = 10 * 60 * 1000L;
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
        run(c, slot, pr::finish);
    }

    /** نفس الفحص، وdone يُستدعى في النهاية دائماً (من الخدمة الأمامية). */
    @SuppressLint("MissingPermission")
    static void run(Context c, int slot, Runnable pr) {
        if (!allowed(c)) {
            log(c, slot, "noperm", null, -1, null);
            pr.run();
            return;
        }
        LocationManager lm = (LocationManager) c.getSystemService(Context.LOCATION_SERVICE);
        if (lm == null) {
            log(c, slot, "noloc", null, -1, null);
            pr.run();
            return;
        }
        final boolean[] done = { false };
        final Location[] best = { null };
        final String[] bestSrc = { null };
        final int[] pending = { 0 };
        final java.util.List<CancellationSignal> signals = new java.util.ArrayList<>();
        class Finish {
            void with(Location loc, String src) {
                synchronized (done) {
                    if (done[0]) return;
                    done[0] = true;
                }
                for (CancellationSignal s : signals) try { s.cancel(); } catch (Exception ignored) {}
                try {
                    if (loc == null) { loc = lastKnown(lm); src = "last"; }
                    if (loc != null && (!loc.hasAccuracy() || loc.getAccuracy() <= MAX_ACC)) SilentMode.savePos(c, loc);
                    if (loc == null) log(c, slot, "noloc", null, -1, null);
                    else if (loc.hasAccuracy() && loc.getAccuracy() > MAX_ACC) log(c, slot, "weak", loc, -1, src);
                    else apply(c, slot, loc, src);
                } catch (Exception e) {
                    log(c, slot, "error", null, -1, null);
                } finally {
                    pr.run();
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
        java.util.List<String> providers = new java.util.ArrayList<>();
        if (net) providers.add(LocationManager.NETWORK_PROVIDER);
        if (gps) providers.add(LocationManager.GPS_PROVIDER);
        // المزوّد «المدمج» في أندرويد 12+: يجمع GPS والواي فاي والأبراج (أدق داخل المباني)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) try {
            if (lm.isProviderEnabled(LocationManager.FUSED_PROVIDER)) providers.add(LocationManager.FUSED_PROVIDER);
        } catch (Exception ignored) {}
        pending[0] = providers.size();
        for (String p : providers) {
            CancellationSignal cs = new CancellationSignal();
            signals.add(cs);
            final String src = LocationManager.GPS_PROVIDER.equals(p) ? "gps" : LocationManager.NETWORK_PROVIDER.equals(p) ? "net" : "fused";
            try {
                lm.getCurrentLocation(p, cs, ContextCompat.getMainExecutor(c), l -> {
                    boolean good, last;
                    synchronized (done) {
                        if (done[0]) return;
                        if (l != null && (best[0] == null || acc(l) < acc(best[0]))) { best[0] = l; bestSrc[0] = src; }
                        good = l != null && acc(l) <= GOOD_ACC;
                        last = --pending[0] <= 0;
                    }
                    if (good || last) finish.with(best[0], bestSrc[0]);
                });
            } catch (Exception e) {
                boolean last;
                synchronized (done) { last = --pending[0] <= 0; }
                if (last) finish.with(best[0], bestSrc[0]);
            }
        }
        handler.postDelayed(() -> finish.with(best[0], bestSrc[0]), WAIT_MS);
    }

    private static float acc(Location l) {
        return l.hasAccuracy() ? l.getAccuracy() : 9999f;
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
        // الودجت يعرض المسجد الذي اخترناه الآن (اسمه وأوقاته)
        PrayerWidget.setBg(c, best.optJSONObject("w"));
        JSONArray alarms = best.optJSONArray("alarms");
        if (alarms != null) for (int i = 0; i < alarms.length(); i++) {
            JSONObject a = alarms.optJSONObject(i);
            if (a != null && a.optInt("id") == slot) {
                String outcome = "applied";
                JSONObject cur = IqamaAlarms.find(c, slot);
                long now = System.currentTimeMillis();
                long chosenAt = todayAt(a, a.optInt("hour") * 60 + a.optInt("minute"), now);
                boolean same = cur != null && cur.optInt("hour") == a.optInt("hour")
                    && cur.optInt("minute") == a.optInt("minute") && cur.optString("body").equals(a.optString("body"));
                // تنبيه الأقرب مضى وقته اليوم، وتنبيه المسجد السابق لم يرنّ بعد: لا نتركه يضيع
                if (!same && cur != null && !cur.optBoolean("off", false) && chosenAt > 0 && chosenAt <= now
                        && todayAt(cur, cur.optInt("hour") * 60 + cur.optInt("minute"), now) > now) {
                    if (todayAt(a, a.optInt("iq", -1), now) > now) {
                        // إقامة الأقرب لم تأتِ بعد: يرنّ تنبيهه الآن
                        IqamaAlarms.store(c, a);
                        IqamaAlarms.setAlarm(c, a, now + 2000);
                        outcome = "late";
                    } else {
                        // إقامة الأقرب مضت أيضاً: يبقى تنبيه المسجد السابق كما هو
                        log(c, slot, "passed", here, bestD, src);
                        return;
                    }
                } else {
                    IqamaAlarms.updateOne(c, a);
                }
                JSONObject r = log(c, slot, outcome, here, bestD, src);
                try { r.put("body", a.optString("body")); c.getSharedPreferences(PREFS, 0).edit().putString("last", r.toString()).apply(); } catch (Exception ignored) {}
                return;
            }
        }
        log(c, slot, "noalarm", here, bestD, src);
    }

    /** موعد اليوم (بالدقائق منذ منتصف الليل) لهذا التنبيه، أو -1 إن لم يكن اليوم من أيامه. */
    private static long todayAt(JSONObject a, int mins, long now) {
        if (mins < 0) return -1;
        java.util.Calendar cal = java.util.Calendar.getInstance();
        cal.setTimeInMillis(now);
        int wd = a.optInt("weekday", 0);
        if (wd != 0 && cal.get(java.util.Calendar.DAY_OF_WEEK) != wd) return -1;
        cal.set(java.util.Calendar.HOUR_OF_DAY, mins / 60);
        cal.set(java.util.Calendar.MINUTE, mins % 60);
        cal.set(java.util.Calendar.SECOND, 0);
        cal.set(java.util.Calendar.MILLISECOND, 0);
        return cal.getTimeInMillis();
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
