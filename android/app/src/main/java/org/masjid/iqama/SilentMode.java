package org.masjid.iqama;

import android.Manifest;
import android.annotation.SuppressLint;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.location.Location;
import android.location.LocationManager;
import android.media.AudioManager;
import android.os.Build;
import android.os.CancellationSignal;
import android.os.Handler;
import android.os.Looper;
import android.text.format.DateFormat;
import androidx.core.app.NotificationCompat;
import androidx.core.app.NotificationManagerCompat;
import androidx.core.content.ContextCompat;
import java.util.Date;
import org.json.JSONArray;
import org.json.JSONObject;

/**
 * الصامت في المسجد: عند وقت إقامة مجموعة من المساجد يأخذ موقع الجوال (والتطبيق مغلق)،
 * فإن كان داخل أحدها (في حدود ~100 م مع هامش لخطأ الموقع) يضع الجوال على الصامت دقائق معدودة ثم يرجعه كما كان.
 * الصامت الكامل يحتاج إذن «عدم الإزعاج»؛ دونه نكتفي بالاهتزاز. ونتيجة كل فحص تُحفظ لتظهر في الإعدادات.
 */
final class SilentMode {

    interface Done { void with(JSONObject result); }

    private static final String PREFS = "iqama_silent";
    // داخل المسجد = في حدود 50 م من موقعه، وبموقع دقته 100 م أو أفضل.
    // (كان 100 م + هامش حتى 150 م: فصمت الجوال في بيت على بعد 80 م من المسجد)
    private static final float NEAR_M = 50f;
    private static final float MAX_ACC_M = 100f;
    // نطلب الشبكة وGPS معاً ونأخذ الأدق؛ نتوقف فوراً إن جاء موقع دقيق جداً
    private static final long WAIT_MS = 15000;
    private static final float GOOD_ACC_M = 20f;
    private static final long MAX_AGE_MS = 2 * 60 * 1000L;
    // «لست في المسجد»: أماكن حفظها صاحب الجوال لا يصمت فيها أبداً (في حدود 40 م)
    private static final float EXCL_M = 40f;
    private static final int EXCL_MAX = 20;
    static final String ACTION_NOT_MOSQUE = "org.masjid.iqama.NOT_MOSQUE";
    static final int RESTORE_ID = 3999;
    // إرجاع احتياطي بعد الموعد بـ3 دقائق، لو تأخر الأول أو لم يصل
    static final int BACKUP_ID = 3998;
    static final int NOTIF_ID = 3990;
    // فحص الخروج من المسجد أثناء الصامت
    static final int LEAVE_ID = 3997;
    private static final long LEAVE_EVERY_MS = 3 * 60_000L;
    private static final float LEAVE_M = 120f;
    private static final float LEAVE_SURE_M = 80f;
    private static final float LEAVE_ACC_M = 50f;
    static final String ACTION_UNSILENCE = "org.masjid.iqama.UNSILENCE";
    private static final String CH_ON = "iqama_silent_on";

    private SilentMode() {}

    static boolean policyGranted(Context c) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.M) return true;
        NotificationManager nm = c.getSystemService(NotificationManager.class);
        return nm != null && nm.isNotificationPolicyAccessGranted();
    }

    private static boolean fgLocation(Context c) {
        return ContextCompat.checkSelfPermission(c, Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED
            || ContextCompat.checkSelfPermission(c, Manifest.permission.ACCESS_COARSE_LOCATION) == PackageManager.PERMISSION_GRANTED;
    }

    /**
     * a = {mins, mosques:[[lat,lng],...]}. background = الفحص المجدول والتطبيق مغلق (يحتاج الموقع «طوال الوقت»)،
     * وإلا فهو «اختبر الآن» من داخل التطبيق. done يُستدعى دائماً بالنتيجة.
     */
    @SuppressLint("MissingPermission")
    static void check(Context c, JSONObject a, boolean background, Done done) {
        if (background ? !LocationCheck.allowed(c) : !fgLocation(c)) {
            finish(c, done, result("noperm", -1, -1, null, background));
            return;
        }
        LocationManager lm = (LocationManager) c.getSystemService(Context.LOCATION_SERVICE);
        if (lm == null) {
            finish(c, done, result("noloc", -1, -1, null, background));
            return;
        }
        locate(c, lm, loc -> {
            JSONObject r;
            try {
                if (loc == null) {
                    r = result("noloc", -1, -1, null, background);
                } else {
                    float acc = acc(loc);
                    float d = nearest(loc, a.optJSONArray("mosques"));
                    if (d < 0 || d > NEAR_M) {
                        r = result("far", d, acc, null, background);
                        // فحص من التخطيط وجدك بعيداً: ربما انتقلت إلى حيّ آخر، فنعيد التخطيط من موقعك الآن
                        int aid = a.optInt("id", -1);
                        if (background && !c.getSharedPreferences(PREFS, 0).contains("before")
                                && aid >= SilentPlan.DYN_FIRST && aid < SilentPlan.DYN_FIRST + SilentPlan.DYN_MAX) SilentPlan.replan(c, loc);
                        // فحص بعد الإقامة وجدك بعيداً عن المسجد بوضوح والجوال صامت منّا: خرجت، نرجع الصوت الآن
                        SharedPreferences sp = c.getSharedPreferences(PREFS, 0);
                        if (background && sp.contains("before") && d >= LEAVE_M && acc <= LEAVE_ACC_M && d - acc >= LEAVE_SURE_M) {
                            final JSONObject rr = r;
                            carryLeave(c, r);
                            hist(c, new JSONObject().put("k", "s").put("o", "left").put("d", Math.round(d)).put("a", Math.round(acc)));
                            c.getSharedPreferences(PREFS, 0).edit().putString("lastLog", r.toString()).apply();
                            markLeft(c, d);
                            restore(c, () -> { try { done.with(rr); } catch (Exception ignored) {} });
                            return;
                        }
                    } else if (acc > MAX_ACC_M) {
                        // قريب لكن الموقع غير دقيق: لا نصمت (عدم الصمت أهون من الصمت خارج المسجد)
                        r = result("weak", d, acc, null, background);
                    } else if (background && excluded(c, loc)) {
                        r = result("excluded", d, acc, null, background);
                    } else {
                        SharedPreferences sp0 = c.getSharedPreferences(PREFS, 0);
                        if (!sp0.contains("before")) sp0.edit().putBoolean("untilLeave", a.optBoolean("untilLeave", false)).apply();
                        String mode = silence(c, a.optInt("mins", 10));
                        if (mode != null && !"extended".equals(mode)) c.getSharedPreferences(PREFS, 0).edit()
                            .putString("silLat", String.valueOf(loc.getLatitude()))
                            .putString("silLng", String.valueOf(loc.getLongitude())).apply();
                        if ("extended".equals(mode)) {
                            // التمديد يجدّد سلسلة فحص الخروج (كانت تتوقف إن اقترب موعد الإرجاع القديم ثم مُدِّد)
                            // (إلا إن كان فحص الخروج ينتظر التأكد بعد دقيقة: لا نؤجّله ثلاث دقائق)
                            if (!c.getSharedPreferences(PREFS, 0).getBoolean("awayOnce", false)) scheduleLeave(c, LEAVE_EVERY_MS);
                            r = result("extended", d, acc, null, background);
                            r.put("until", c.getSharedPreferences(PREFS, 0).getLong("until", 0));
                        } else {
                            r = result(mode == null ? "already" : "silenced", d, acc, mode, background);
                        }
                    }
                }
            } catch (Exception e) {
                r = result("error", -1, -1, null, background);
            }
            finish(c, done, r);
        });
    }

    interface Loc { void with(Location l); }

    /** موقع حديث: نطلب الشبكة وGPS معاً ونأخذ الأدق (أو آخر موقع معروف حديث)، وcb يُستدعى مرة واحدة. */
    @SuppressLint("MissingPermission")
    static void locate(Context c, LocationManager lm, Loc cb) {
        final boolean[] fired = { false };
        final Location[] best = { null };
        final int[] pending = { 0 };
        final java.util.List<CancellationSignal> signals = new java.util.ArrayList<>();
        Loc got = loc -> {
            synchronized (fired) {
                if (fired[0]) return;
                fired[0] = true;
            }
            for (CancellationSignal cs : signals) try { cs.cancel(); } catch (Exception ignored) {}
            if (loc == null) loc = lastKnown(lm);
            savePos(c, loc);
            cb.with(loc);
        };
        boolean net = lm.isProviderEnabled(LocationManager.NETWORK_PROVIDER);
        boolean gps = lm.isProviderEnabled(LocationManager.GPS_PROVIDER);
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R || (!net && !gps)) {
            got.with(null);
            return;
        }
        java.util.List<String> providers = new java.util.ArrayList<>();
        if (net) providers.add(LocationManager.NETWORK_PROVIDER);
        if (gps) providers.add(LocationManager.GPS_PROVIDER);
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) try {
            if (lm.isProviderEnabled(LocationManager.FUSED_PROVIDER)) providers.add(LocationManager.FUSED_PROVIDER);
        } catch (Exception ignored) {}
        pending[0] = providers.size();
        for (String p : providers) {
            CancellationSignal cs = new CancellationSignal();
            signals.add(cs);
            try {
                lm.getCurrentLocation(p, cs, ContextCompat.getMainExecutor(c), l -> {
                    boolean good, last;
                    synchronized (fired) {
                        if (fired[0]) return;
                        if (l != null && (best[0] == null || acc(l) < acc(best[0]))) best[0] = l;
                        good = l != null && acc(l) <= GOOD_ACC_M;
                        last = --pending[0] <= 0;
                    }
                    if (good || last) got.with(best[0]);
                });
            } catch (Exception e) {
                boolean last;
                synchronized (fired) { last = --pending[0] <= 0; }
                if (last) got.with(best[0]);
            }
        }
        new Handler(Looper.getMainLooper()).postDelayed(() -> got.with(best[0]), WAIT_MS);
    }

    /** الخروج من المسجد: أثناء الصامت نفحص الموقع كل 3 دقائق، فإن ابتعد الجوال عن مكان الصمت يرجع الصوت فوراً. */
    static void scheduleLeave(Context c, long delay) {
        SharedPreferences sp = c.getSharedPreferences(PREFS, 0);
        long at = System.currentTimeMillis() + delay;
        // لا داعي للفحص إن كان الإرجاع العادي قريباً (أقل من دقيقة بعده)
        if (!sp.contains("before") || at > sp.getLong("until", 0) - 60_000L) return;
        try {
            JSONObject l = new JSONObject();
            l.put("id", LEAVE_ID);
            l.put("silentLeave", true);
            l.put("repeat", false);
            IqamaAlarms.setAlarm(c, l, at);
        } catch (Exception ignored) {
        }
    }

    /** فحوص الخروج في جلسة الصامت الحالية تبقى ظاهرة في «تشخيص» حتى لو جاء بعدها فحص إقامة. */
    private static void carryLeave(Context c, JSONObject r) {
        try {
            JSONObject old = lastLog(c);
            long silAt = c.getSharedPreferences(PREFS, 0).getLong("silAt", 0);
            if (old.has("lvAt") && silAt > 0 && old.optLong("lvAt") >= silAt && !r.has("lvAt")) {
                for (String k : new String[] {"lvAt", "lvDist", "lvAcc", "lvN"}) r.put(k, old.get(k));
            }
        } catch (Exception ignored) {
        }
    }

    /** «خرجت من المسجد» تُحفظ مع آخر فحص لتظهر في «تشخيص». */
    private static void markLeft(Context c, float dist) {
        try {
            JSONObject l = lastLog(c);
            l.put("leftAt", System.currentTimeMillis());
            l.put("leftDist", Math.round(dist));
            c.getSharedPreferences(PREFS, 0).edit().putString("lastLog", l.toString()).apply();
        } catch (Exception ignored) {
        }
    }

    /** آخر فحص للخروج (للتشخيص): المسافة من مكان الصمت ودقة الموقع؛ -1 لا موقع، -2 لا إذن. */
    private static void leaveLog(Context c, float dist, float acc) {
        try {
            hist(c, new JSONObject().put("k", "l").put("d", Math.round(dist)).put("a", Math.round(acc)));
        } catch (Exception ignored) {
        }
        try {
            JSONObject l = lastLog(c);
            l.put("lvAt", System.currentTimeMillis());
            l.put("lvDist", Math.round(dist));
            l.put("lvAcc", Math.round(acc));
            l.put("lvN", l.optInt("lvN", 0) + 1);
            c.getSharedPreferences(PREFS, 0).edit().putString("lastLog", l.toString()).apply();
        } catch (Exception ignored) {
        }
    }

    @SuppressLint("MissingPermission")
    static void leaveCheck(Context c, Runnable done) {
        SharedPreferences sp = c.getSharedPreferences(PREFS, 0);
        String la = sp.getString("silLat", null), ln = sp.getString("silLng", null);
        LocationManager lm = (LocationManager) c.getSystemService(Context.LOCATION_SERVICE);
        if (!sp.contains("before") || la == null || ln == null || lm == null || !LocationCheck.allowed(c)) {
            if (sp.contains("before")) leaveLog(c, -2, -1);
            done.run();
            return;
        }
        locate(c, lm, loc -> {
            try {
                if (loc == null) leaveLog(c, -1, -1);
                if (loc != null && sp.contains("before")) {
                    float acc = acc(loc);
                    float[] d = new float[1];
                    Location.distanceBetween(loc.getLatitude(), loc.getLongitude(), Double.parseDouble(la), Double.parseDouble(ln), d);
                    leaveLog(c, d[0], acc);
                    // بعيد بوضوح: أكثر من 120 م، وحتى مع خطأ الموقع يبقى أبعد من 80 م
                    boolean away = acc <= LEAVE_ACC_M && d[0] >= LEAVE_M && d[0] - acc >= LEAVE_SURE_M;
                    if (away && sp.getBoolean("awayOnce", false)) {
                        // ابتعد في فحصين متتاليين: خرج من المسجد
                        sp.edit().remove("awayOnce").apply();
                        markLeft(c, d[0]);
                        restore(c, done);
                        return;
                    }
                    sp.edit().putBoolean("awayOnce", away).apply();
                    // بعيد مرة واحدة: نتأكد بعد دقيقة، وإلا فبعد 3 دقائق
                    scheduleLeave(c, away ? 60_000L : LEAVE_EVERY_MS);
                } else if (sp.contains("before")) {
                    scheduleLeave(c, LEAVE_EVERY_MS);
                }
            } catch (Exception ignored) {
            }
            done.run();
        });
    }

    static float accOf(Location l) {
        return acc(l);
    }

    private static float acc(Location l) {
        return l.hasAccuracy() ? l.getAccuracy() : 9999f;
    }

    /** هل هذا المكان من الأماكن التي قال صاحب الجوال إنها ليست مسجداً؟ */
    private static boolean excluded(Context c, Location here) {
        JSONArray ex = exclusions(c);
        float[] d = new float[1];
        for (int i = 0; i < ex.length(); i++) {
            JSONArray p = ex.optJSONArray(i);
            if (p == null) continue;
            Location.distanceBetween(here.getLatitude(), here.getLongitude(), p.optDouble(0), p.optDouble(1), d);
            if (d[0] <= EXCL_M) return true;
        }
        return false;
    }

    static JSONArray exclusions(Context c) {
        try {
            return new JSONArray(c.getSharedPreferences(PREFS, 0).getString("excl", "[]"));
        } catch (Exception e) {
            return new JSONArray();
        }
    }

    static void clearExclusions(Context c) {
        c.getSharedPreferences(PREFS, 0).edit().remove("excl").apply();
    }

    /** زر «لست في المسجد»: يرجع الصوت ويحفظ مكان الصمت حتى لا يصمت فيه مرة أخرى. */
    static void notMosque(Context c) {
        SharedPreferences sp = c.getSharedPreferences(PREFS, 0);
        try {
            String la = sp.getString("silLat", null), ln = sp.getString("silLng", null);
            if (la != null && ln != null) {
                JSONArray ex = exclusions(c), out = new JSONArray();
                int from = Math.max(0, ex.length() - (EXCL_MAX - 1));   // نُبقي أحدث الأماكن فقط
                for (int i = from; i < ex.length(); i++) out.put(ex.get(i));
                out.put(new JSONArray().put(Double.parseDouble(la)).put(Double.parseDouble(ln)));
                sp.edit().putString("excl", out.toString()).apply();
            }
        } catch (Exception ignored) {
        }
        restore(c);
        try {
            JSONObject l = lastLog(c);
            l.put("notMosque", true);
            sp.edit().putString("lastLog", l.toString()).apply();
        } catch (Exception ignored) {
        }
    }

    private static JSONObject result(String outcome, float dist, float acc, String mode, boolean background) {
        JSONObject r = new JSONObject();
        try {
            r.put("at", System.currentTimeMillis());
            r.put("outcome", outcome);
            r.put("dist", Math.round(dist));
            r.put("acc", Math.round(acc));
            if (mode != null) r.put("mode", mode);
            r.put("test", !background);
        } catch (Exception ignored) {
        }
        return r;
    }

    /** آخر موقع أخذه الجوال في الخلفية: تعرض به الشاشة المسجد الصحيح فور فتح التطبيق. */
    static void savePos(Context c, Location l) {
        if (l == null) return;
        c.getSharedPreferences(PREFS, 0).edit()
            .putString("bgLat", String.valueOf(l.getLatitude())).putString("bgLng", String.valueOf(l.getLongitude()))
            .putLong("bgAt", System.currentTimeMillis()).putInt("bgAcc", Math.round(acc(l))).apply();
    }

    static JSONObject lastPos(Context c) {
        SharedPreferences sp = c.getSharedPreferences(PREFS, 0);
        JSONObject r = new JSONObject();
        try {
            if (sp.contains("bgAt")) {
                r.put("lat", Double.parseDouble(sp.getString("bgLat", "0")));
                r.put("lng", Double.parseDouble(sp.getString("bgLng", "0")));
                r.put("at", sp.getLong("bgAt", 0));
                r.put("acc", sp.getInt("bgAcc", 9999));
            }
        } catch (Exception ignored) {
        }
        return r;
    }

    /** سجل آخر 15 حدثاً للصامت (فحص، تخطيط، فحص خروج، إرجاع) ليظهر في «تشخيص». */
    static void hist(Context c, JSONObject e) {
        SharedPreferences sp = c.getSharedPreferences(PREFS, 0);
        try {
            JSONArray h = new JSONArray(sp.getString("hist", "[]")), out = new JSONArray();
            for (int i = Math.max(0, h.length() - 14); i < h.length(); i++) out.put(h.get(i));
            e.put("at", System.currentTimeMillis());
            out.put(e);
            sp.edit().putString("hist", out.toString()).apply();
        } catch (Exception ignored) {
        }
    }

    static JSONArray history(Context c) {
        try {
            return new JSONArray(c.getSharedPreferences(PREFS, 0).getString("hist", "[]"));
        } catch (Exception e) {
            return new JSONArray();
        }
    }

    private static void finish(Context c, Done done, JSONObject r) {
        carryLeave(c, r);
        try {
            hist(c, new JSONObject().put("k", "s").put("o", r.optString("outcome")).put("d", r.optInt("dist", -1))
                .put("a", r.optInt("acc", -1)).put("t", r.optBoolean("test")));
        } catch (Exception ignored) {
        }
        c.getSharedPreferences(PREFS, 0).edit().putString("lastLog", r.toString()).apply();
        try {
            done.with(r);
        } catch (Exception ignored) {
        }
    }

    static JSONObject lastLog(Context c) {
        try {
            return new JSONObject(c.getSharedPreferences(PREFS, 0).getString("lastLog", "{}"));
        } catch (Exception e) {
            return new JSONObject();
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

    /** المسافة (م) إلى أقرب مسجد في القائمة، أو -1 إن كانت فارغة. */
    private static float nearest(Location here, JSONArray mosques) {
        if (mosques == null) return -1;
        float best = -1;
        float[] d = new float[1];
        for (int i = 0; i < mosques.length(); i++) {
            JSONArray m = mosques.optJSONArray(i);
            if (m == null || m.length() < 2) continue;
            Location.distanceBetween(here.getLatitude(), here.getLongitude(), m.optDouble(0), m.optDouble(1), d);
            if (best < 0 || d[0] < best) best = d[0];
        }
        return best;
    }

    /**
     * يُصمت الجوال بـ«عدم الإزعاج» (المنبّهات فقط) إن كان إذنه مفعّلاً، وإلا فالاهتزاز (من الرنين)،
     * ويجدول الرجوع بعد mins دقيقة. يرجع "silent" أو "vibrate"، أو "extended" إن مدّد صامتاً بدأه هو، أو null إن لم يتغيّر شيء (صامت أصلاً).
     */
    private static String silence(Context c, int mins) {
        AudioManager am = (AudioManager) c.getSystemService(Context.AUDIO_SERVICE);
        if (am == null) return null;
        SharedPreferences sp = c.getSharedPreferences(PREFS, 0);
        // الخلل السابق: فحص ثانٍ (بعد الإقامة بدقيقتين أو 5) والجوال صامت منّا كان يحفظ «الوضع قبل الصامت» = الصامت نفسه
        // (في سامسونج قد لا يُقرأ الصامت كصامت)، فيرجعه الإرجاع صامتاً. الآن: إن كانت هناك جلسة صامت منّا نمدّد موعدها فقط.
        if (sp.contains("before")) {
            long until = Math.max(sp.getLong("until", 0), System.currentTimeMillis() + Math.max(1, mins) * 60_000L);
            sp.edit().putLong("until", until).apply();
            scheduleRestore(c, until);
            return "extended";
        }
        int before = am.getRingerMode();
        int ringVol = am.getStreamVolume(AudioManager.STREAM_RING);
        boolean dnd = policyGranted(c);
        NotificationManager nm = c.getSystemService(NotificationManager.class);
        int filterBefore = nm != null && Build.VERSION.SDK_INT >= Build.VERSION_CODES.M ? nm.getCurrentInterruptionFilter() : -1;
        // صامت أصلاً (بيدك): لا نلمسه، ولا نرجعه بعد الصلاة
        if (before == AudioManager.RINGER_MODE_SILENT || filterBefore > NotificationManager.INTERRUPTION_FILTER_ALL) return null;
        String how, mode;
        if (dnd && nm != null && Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            // التجربة على سامسونج: إرجاع وضع الرنين من الصامت يُرفض. فنستعمل «عدم الإزعاج» (المنبّهات فقط):
            // يكتم المكالمات والإشعارات والاهتزاز، ولا نغيّر وضع الرنين أبداً، وإطفاؤه مضمون بنفس الإذن
            try {
                nm.setInterruptionFilter(NotificationManager.INTERRUPTION_FILTER_ALARMS);
            } catch (Exception e) {
                return null;
            }
            how = "dnd";
            mode = "silent";
        } else {
            if (before != AudioManager.RINGER_MODE_NORMAL) return null;   // على الاهتزاز أصلاً ولا إذن لـ«عدم الإزعاج»
            try {
                am.setRingerMode(AudioManager.RINGER_MODE_VIBRATE);
            } catch (Exception e) {
                return null;
            }
            how = "ringer";
            mode = "vibrate";
        }
        long until = System.currentTimeMillis() + Math.max(1, mins) * 60_000L;
        sp.edit().putInt("before", before).putInt("filter", filterBefore).putInt("ringVol", ringVol)
            .putString("how", how).putLong("until", until).remove("awayOnce")
            .putLong("silAt", System.currentTimeMillis()).apply();
        scheduleRestore(c, until);
        scheduleLeave(c, LEAVE_EVERY_MS);
        return mode;
    }

    /** موعد الإرجاع، وإرجاع احتياطي بعده بـ3 دقائق، وإشعار «الجوال صامت» فيه زر «أرجع الصوت الآن». */
    private static void scheduleRestore(Context c, long until) {
        try {
            JSONObject r = new JSONObject();
            r.put("id", RESTORE_ID);
            r.put("silentRestore", true);
            r.put("repeat", false);
            IqamaAlarms.setAlarm(c, r, until);
            JSONObject b = new JSONObject();
            b.put("id", BACKUP_ID);
            b.put("silentBackup", true);
            b.put("repeat", false);
            IqamaAlarms.setAlarm(c, b, until + 3 * 60_000L);
        } catch (Exception ignored) {
        }
        showOn(c, until);
        PrayerWidget.refresh(c);   // ودجت الصامت: «صامت حتى ...»
    }

    private static void showOn(Context c, long until) {
        try {
            NotificationManager nm = c.getSystemService(NotificationManager.class);
            if (nm != null && Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && nm.getNotificationChannel(CH_ON) == null) {
                NotificationChannel ch = new NotificationChannel(CH_ON, "الصامت في المسجد", NotificationManager.IMPORTANCE_LOW);
                ch.setSound(null, null);
                ch.enableVibration(false);
                nm.createNotificationChannel(ch);
            }
            Intent i = new Intent(c, AlarmReceiver.class).setAction(ACTION_UNSILENCE);
            PendingIntent pi = PendingIntent.getBroadcast(c, NOTIF_ID, i, PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
            String t = DateFormat.getTimeFormat(c).format(new Date(until));
            NotificationCompat.Builder b = new NotificationCompat.Builder(c, CH_ON)
                .setSmallIcon(R.drawable.ic_stat_iqama)
                .setContentTitle("🔕 الجوال صامت في المسجد")
                .setContentText(c.getSharedPreferences(PREFS, 0).getBoolean("untilLeave", false)
                    ? "يرجع الصوت عند خروجك من المسجد (أو " + t + " على الأكثر)" : "يرجع الصوت وحده " + t)
                .setOngoing(true)
                .setOnlyAlertOnce(true)
                .setSilent(true)
                .setPriority(NotificationCompat.PRIORITY_LOW)
                .addAction(0, "أرجع الصوت الآن", pi)
                .addAction(0, "لست في المسجد", PendingIntent.getBroadcast(c, NOTIF_ID + 1,
                    new Intent(c, AlarmReceiver.class).setAction(ACTION_NOT_MOSQUE),
                    PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE));
            NotificationManagerCompat.from(c).notify(NOTIF_ID, b.build());
        } catch (Exception ignored) {
        }
    }

    /** يرجع وضع «عدم الإزعاج» ووضع الصوت كما كانا قبل الصامت. */
    static void restore(Context c) {
        restore(c, null);
    }

    /**
     * الإرجاع على مراحل: سامسونج (أندرويد 15) يطبّق تغيير «عدم الإزعاج» متأخراً، فقراءة الحالة فوراً بعد الإطفاء
     * كانت تجده ما زال مفعّلاً، وتغيير الرنين وقتها كان يبقيه صامتاً (التشخيص: r2→0 f1→2).
     * الآن: نطفئ «عدم الإزعاج»، ثم نتحقق بعد ثانيتين و5 و9 ثوانٍ، ونعيد المحاولة بطرق مختلفة حتى يرجع.
     * والإرجاع الاحتياطي بعد 3 دقائق يتحقق مرة أخرى.
     */
    static void restore(Context c, Runnable done) {
        SharedPreferences sp = c.getSharedPreferences(PREFS, 0);
        try { NotificationManagerCompat.from(c).cancel(NOTIF_ID); } catch (Exception ignored) {}
        if (!sp.contains("before")) {
            if (done != null) done.run();
            return;
        }
        int before = sp.getInt("before", -1), filter = sp.getInt("filter", -1), ringVol = sp.getInt("ringVol", -1);
        String how = sp.getString("how", "ringer");
        sp.edit().remove("before").remove("set").remove("filter").remove("until").remove("ringVol").remove("how")
            .putInt("tgtRinger", before).putInt("tgtFilter", filter).putInt("tgtVol", ringVol).putString("tgtHow", how)
            .putLong("tgtAt", System.currentTimeMillis()).apply();
        enforce(c, 0, new StringBuilder(how), done);
    }

    /** موعد الإرجاع الاحتياطي (بعد 3 دقائق): إن لم يرجع الصوت بعد، نحاول من جديد. */
    static void verifyRestored(Context c, Runnable done) {
        SharedPreferences sp = c.getSharedPreferences(PREFS, 0);
        long at = sp.getLong("tgtAt", 0);
        if (at <= 0 || System.currentTimeMillis() - at > 40 * 60_000L || restoredOk(c)) {
            if (done != null) done.run();
            return;
        }
        enforce(c, 0, new StringBuilder(sp.getString("tgtHow", "?")).append(" ⟲"), done);
    }

    private static boolean restoredOk(Context c) {
        SharedPreferences sp = c.getSharedPreferences(PREFS, 0);
        int before = sp.getInt("tgtRinger", -1), filter = sp.getInt("tgtFilter", -1);
        NotificationManager nm = c.getSystemService(NotificationManager.class);
        AudioManager am = (AudioManager) c.getSystemService(Context.AUDIO_SERVICE);
        boolean canZen = nm != null && Build.VERSION.SDK_INT >= Build.VERSION_CODES.M && policyGranted(c);
        int ringerNow = am != null ? am.getRingerMode() : -1;
        int filterNow = canZen ? nm.getCurrentInterruptionFilter() : -1;
        return (before < 0 || ringerNow == before) && (filter <= 0 || !canZen || filterNow == filter);
    }

    private static final long[] VERIFY_MS = {2000, 3000, 4000};
    private static final Handler verifyHandler = new Handler(Looper.getMainLooper());

    private static void enforce(Context c, int attempt, StringBuilder dbg, Runnable done) {
        SharedPreferences sp = c.getSharedPreferences(PREFS, 0);
        int before = sp.getInt("tgtRinger", -1), filter = sp.getInt("tgtFilter", -1), ringVol = sp.getInt("tgtVol", -1);
        NotificationManager nm = c.getSystemService(NotificationManager.class);
        AudioManager am = (AudioManager) c.getSystemService(Context.AUDIO_SERVICE);
        boolean canZen = nm != null && Build.VERSION.SDK_INT >= Build.VERSION_CODES.M && policyGranted(c);
        if (attempt == 0) {
            // المحاولة الأولى: نطفئ «عدم الإزعاج» فقط، ونترك الرنين حتى يطبّق النظام الإطفاء
            if (filter > 0 && canZen) {
                try { if (nm.getCurrentInterruptionFilter() != filter) nm.setInterruptionFilter(filter); } catch (Exception ignored) {}
            }
            if (am != null && before >= 0 && filter <= 0) {
                try { if (am.getRingerMode() != before) am.setRingerMode(before); } catch (Exception ignored) {}
            }
        } else if (am != null) {
            int ringerNow = am.getRingerMode();
            int filterNow = canZen ? nm.getCurrentInterruptionFilter() : -1;
            dbg.append(" · ").append(attempt).append(":r").append(ringerNow).append(" f").append(filterNow);
            if (attempt % 2 == 1) {
                // الطريقة الثانية: رفع الكتم ومستوى الرنين ثم وضع الرنين العادي (يُخرج النظامَ من «عدم الإزعاج» أيضاً)، ثم الإطفاء مرة أخرى
                if (before == AudioManager.RINGER_MODE_NORMAL) {
                    try { am.adjustStreamVolume(AudioManager.STREAM_RING, AudioManager.ADJUST_UNMUTE, 0); } catch (Exception ignored) {}
                    try {
                        if (am.getStreamVolume(AudioManager.STREAM_RING) == 0) {
                            int v = ringVol > 0 ? ringVol : Math.max(1, am.getStreamMaxVolume(AudioManager.STREAM_RING) / 2);
                            am.setStreamVolume(AudioManager.STREAM_RING, v, 0);
                        }
                    } catch (Exception ignored) {}
                }
                try { if (before >= 0) am.setRingerMode(before); } catch (Exception ignored) {}
                if (filter > 0 && canZen) {
                    try { nm.setInterruptionFilter(filter); } catch (Exception ignored) {}
                }
            } else {
                // الطريقة الثالثة: الإطفاء أولاً ثم الرنين
                if (filter > 0 && canZen) {
                    try { nm.setInterruptionFilter(filter); } catch (Exception ignored) {}
                }
                try { if (before >= 0) am.setRingerMode(before); } catch (Exception ignored) {}
            }
        }
        if (attempt < VERIFY_MS.length && !(attempt > 0 && restoredOk(c))) {
            final int next = attempt + 1;
            verifyHandler.postDelayed(() -> {
                if (restoredOk(c)) record(c, true, dbg, done);
                else enforce(c, next, dbg, done);
            }, VERIFY_MS[attempt]);
            return;
        }
        record(c, restoredOk(c), dbg, done);
    }

    /** نتيجة الإرجاع وتفاصيلها تُحفظ مع آخر فحص لتظهر في «تشخيص». */
    private static void record(Context c, boolean ok, StringBuilder dbg, Runnable done) {
        SharedPreferences sp = c.getSharedPreferences(PREFS, 0);
        try {
            NotificationManager nm = c.getSystemService(NotificationManager.class);
            AudioManager am = (AudioManager) c.getSystemService(Context.AUDIO_SERVICE);
            boolean canZen = nm != null && Build.VERSION.SDK_INT >= Build.VERSION_CODES.M && policyGranted(c);
            int ringerNow = am != null ? am.getRingerMode() : -1;
            int filterNow = canZen ? nm.getCurrentInterruptionFilter() : -1;
            JSONObject l = lastLog(c);
            l.put("restoredAt", System.currentTimeMillis());
            l.put("restoreOk", ok);
            hist(c, new JSONObject().put("k", "r").put("ok", ok));
            l.put("dbg", dbg + " · r" + sp.getInt("tgtRinger", -1) + "→" + ringerNow + " f" + sp.getInt("tgtFilter", -1) + "→" + filterNow);
            sp.edit().putString("lastLog", l.toString()).apply();
        } catch (Exception ignored) {
        }
        PrayerWidget.refresh(c);   // ودجت الصامت يرجع إلى «مفعّل»
        if (done != null) {
            try { done.run(); } catch (Exception ignored) {}
        }
    }

    /** شبكة أمان: إن فات موعد الإرجاع لأي سبب (أُعيد تشغيل الجوال، أو لم يصل التنبيه) نرجع الصوت الآن. */
    static void restoreIfDue(Context c) {
        long until = c.getSharedPreferences(PREFS, 0).getLong("until", 0);
        if (until > 0 && System.currentTimeMillis() >= until) restore(c);
    }
}
