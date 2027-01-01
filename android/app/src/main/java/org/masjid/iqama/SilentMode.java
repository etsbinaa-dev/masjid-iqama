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
    // «تقترب من المسجد»: فحص صامت إضافي بعد دقيقة إن وجدك الفحص قريباً (أقل من 400 م) ولم تدخل بعد
    static final int APPROACH_ID = 3996;
    private static final float APPROACH_M = 400f;
    // بعد الخروج ورجوع الصوت: لا نصمت مرة أخرى لنفس الإقامة (مررت بالسيارة أمام المسجد)
    private static final long AFTER_LEFT_MS = 45 * 60_000L;
    private static final long LEAVE_EVERY_MS = 3 * 60_000L;
    private static final float LEAVE_M = 120f;
    private static final float LEAVE_SURE_M = 80f;
    private static final float LEAVE_ACC_M = 50f;
    // خروج قريب (بيت على بعد ~80 م من المسجد): بموقع دقيق جداً يكفي الابتعاد 70 م
    private static final float NEAR_LEAVE_M = 70f, NEAR_LEAVE_SURE_M = 50f, NEAR_LEAVE_ACC_M = 20f;

    /** هل هذه القراءة بعيدة بوضوح عن مكان الصمت؟ (تحتاج قراءتين متتاليتين) */
    private static boolean awayFrom(Context c, float d, float acc) {
        if (acc <= LEAVE_ACC_M && d >= LEAVE_M && d - acc >= LEAVE_SURE_M) return true;
        // الخروج القريب لا يُحسب في أول 8 دقائق من الصامت (وقت الصلاة): قراءات داخل المسجد قد تبعد 85 م
        long silAt = c.getSharedPreferences(PREFS, 0).getLong("silAt", 0);
        return System.currentTimeMillis() - silAt >= 8 * 60_000L
            && acc <= NEAR_LEAVE_ACC_M && d >= NEAR_LEAVE_M && d - acc >= NEAR_LEAVE_SURE_M;
    }

    /**
     * قراءتان «بعيد» متتاليتان بينهما 50 ثانية على الأقل = خرجت. (الخلل: فحص الإقامة وفحص الخروج في الدقيقة نفسها
     * عُدّا قراءتين فرجع الصوت أثناء الصلاة.) قراءة غير بعيدة تلغي القراءة الأولى.
     */
    private static boolean confirmAway(SharedPreferences sp, boolean away) {
        long now = System.currentTimeMillis(), first = sp.getLong("awayAt", 0);
        if (!away) {
            sp.edit().remove("awayAt").apply();
            return false;
        }
        if (first > 0 && now - first >= 50_000L) {
            sp.edit().remove("awayAt").apply();
            return true;
        }
        if (first <= 0) sp.edit().putLong("awayAt", now).apply();
        return false;
    }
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
                        // فحص بعد الإقامة والجوال صامت منّا: نقيس بُعدك عن مكان الصمت نفسه (لا عن مساجد هذا الفحص، فقد تكون
                        // مساجد أخرى بعيدة إقامتها في وقت آخر: كان يظنّك ابتعدت 2.6 كم فأرجع الصوت وأنت في المسجد).
                        // بعيد بوضوح مرتين متتاليتين (هذا الفحص أو فحص الخروج) = خرجت
                        SharedPreferences sp = c.getSharedPreferences(PREFS, 0);
                        String sla = sp.getString("silLat", null), sln = sp.getString("silLng", null);
                        if (background && sp.contains("before") && sla != null && sln != null && acc <= LEAVE_ACC_M) {
                            float[] ds = new float[1];
                            Location.distanceBetween(loc.getLatitude(), loc.getLongitude(), Double.parseDouble(sla), Double.parseDouble(sln), ds);
                            boolean away = awayFrom(c, ds[0], acc);
                            if (confirmAway(sp, away)) {
                                final JSONObject rr = r;
                                hist(c, new JSONObject().put("k", "s").put("o", "left").put("d", Math.round(ds[0])).put("a", Math.round(acc)));
                                sp.edit().putString("lastLog", r.toString()).apply();
                                markLeft(c, ds[0]);
                                restore(c, () -> { try { done.with(rr); } catch (Exception ignored) {} });
                                return;
                            }
                            // بعيد (أول قراءة): نتأكد بعد دقيقة بفحص الخروج
                            if (away) scheduleLeave(c, 60_000L);
                        }
                    } else if (acc > MAX_ACC_M) {
                        // قريب لكن الموقع غير دقيق: لا نصمت (عدم الصمت أهون من الصمت خارج المسجد)
                        r = result("weak", d, acc, null, background);
                    } else if (background && excluded(c, loc)) {
                        r = result("excluded", d, acc, null, background);
                    } else if (background && leftThisIqama(c, a.optInt("iq", -1))) {
                        r = result("afterLeft", d, acc, null, background);
                    } else {
                        SharedPreferences sp0 = c.getSharedPreferences(PREFS, 0);
                        if (!sp0.contains("before")) sp0.edit().putBoolean("untilLeave", a.optBoolean("untilLeave", false)).apply();
                        String mode = silence(c, a.optInt("mins", 10));
                        if (mode != null && !"extended".equals(mode)) c.getSharedPreferences(PREFS, 0).edit()
                            .putInt("silIq", a.optInt("iq", -1))
                            .putString("silLat", String.valueOf(loc.getLatitude()))
                            .putString("silLng", String.valueOf(loc.getLongitude())).apply();
                        if ("extended".equals(mode)) {
                            // التمديد يجدّد سلسلة فحص الخروج (كانت تتوقف إن اقترب موعد الإرجاع القديم ثم مُدِّد)
                            // (إلا إن كان فحص الخروج ينتظر التأكد بعد دقيقة: لا نؤجّله ثلاث دقائق)
                            // وأنت داخل المسجد: تُلغى أي قراءة «بعيد» سابقة
                            c.getSharedPreferences(PREFS, 0).edit().remove("awayAt").apply();
                            scheduleLeave(c, LEAVE_EVERY_MS);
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
            try { if (a.has("iq")) r.put("iq", a.optInt("iq")); } catch (Exception ignored) {}
            finish(c, done, r);
        });
    }

    interface Loc { void with(Location l); }

    /** موقع حديث (للصامت وفحص الخروج والتخطيط): من Locator، وcb يُستدعى مرة واحدة. */
    static void locate(Context c, LocationManager lm, Loc cb) {
        Locator.get(c, WAIT_MS, GOOD_ACC_M, MAX_AGE_MS, (l, src) -> cb.with(l));
    }

    /** الخروج من المسجد: أثناء الصامت نفحص الموقع كل 3 دقائق، فإن ابتعد الجوال عن مكان الصمت يرجع الصوت فوراً. */
    static void scheduleLeave(Context c, long delay) {
        // المحرك الجديد يتولى فحص الخروج: نوقظه بعد delay
        if (c.getSharedPreferences(PREFS, 0).contains("before")) SilentEngine.armAt(c, System.currentTimeMillis() + delay);
    }

    private static int nowMin() {
        java.util.Calendar cal = java.util.Calendar.getInstance();
        return cal.get(java.util.Calendar.HOUR_OF_DAY) * 60 + cal.get(java.util.Calendar.MINUTE);
    }

    /** مضت 10 دقائق على إقامة الصامت الحالي (أو 12 دقيقة على بدئه إن لم نعرف الإقامة). */
    private static boolean afterPrayer(SharedPreferences sp) {
        int iq = sp.getInt("silIq", -1);
        if (iq < 0) return System.currentTimeMillis() - sp.getLong("silAt", 0) >= 12 * 60_000L;
        int diff = ((nowMin() - iq) % 1440 + 1440) % 1440;
        return diff >= 10 && diff < 720;
    }

    /** خرجت من المسجد ورجع الصوت لهذه الإقامة نفسها قبل قليل؟ */
    private static boolean leftThisIqama(Context c, int iq) {
        SharedPreferences sp = c.getSharedPreferences(PREFS, 0);
        return iq >= 0 && sp.getInt("leftIq", -2) == iq && System.currentTimeMillis() - sp.getLong("leftWhen", 0) < AFTER_LEFT_MS;
    }

    /** المحرك: يصمت الجوال الآن ويحفظ مكان الصمت وإقامته. يرجع كما يرجع silence. */
    static String silenceNow(Context c, int mins, double lat, double lng, int iq) {
        String mode = silence(c, mins);
        if (mode != null && !"extended".equals(mode)) c.getSharedPreferences(PREFS, 0).edit()
            .putInt("silIq", iq).putString("silLat", String.valueOf(lat)).putString("silLng", String.valueOf(lng)).apply();
        return mode;
    }

    /** المحرك: آخر نتيجة (لسطر «آخر نتيجة» في التشخيص وشاشة التطبيق). */
    static void logResult(Context c, String outcome, float dist, float acc, String mode, int iq) {
        if ("left".equals(outcome)) return;   // الخروج يُكتب مع نتيجة الصمت نفسها (markLeft)
        try {
            JSONObject r = result(outcome, dist, acc, mode, true);
            if (iq >= 0) r.put("iq", iq);
            c.getSharedPreferences(PREFS, 0).edit().putString("lastLog", r.toString()).apply();
        } catch (Exception ignored) {
        }
    }

    static void markLeftNow(Context c, float dist) {
        markLeft(c, dist);
    }

    /** «خرجت من المسجد» تُحفظ مع آخر فحص لتظهر في «تشخيص». */
    private static void markLeft(Context c, float dist) {
        try {
            JSONObject l = lastLog(c);
            l.put("leftAt", System.currentTimeMillis());
            l.put("leftDist", Math.round(dist));
            SharedPreferences sp = c.getSharedPreferences(PREFS, 0);
            sp.edit().putString("lastLog", l.toString())
                .putInt("leftIq", sp.getInt("silIq", -1)).putLong("leftWhen", System.currentTimeMillis()).apply();
        } catch (Exception ignored) {
        }
    }

    /** فحص الخروج يُكتب في سجل آخر الفحوص: المسافة من مكان الصمت ودقة الموقع؛ -1 لا موقع، -2 لا إذن. */
    private static void leaveLog(Context c, float dist, float acc) {
        try {
            hist(c, new JSONObject().put("k", "l").put("d", Math.round(dist)).put("a", Math.round(acc)));
        } catch (Exception ignored) {
        }
    }

    /** فحص الخروج القديم: المحرك الجديد يتولاه. */
    static void leaveCheck(Context c, Runnable done) {
        SilentEngine.tick(c, done);
    }

    static float accOf(Location l) {
        return acc(l);
    }

    private static float acc(Location l) {
        return Locator.acc(l);
    }

    /** هل هذا المكان من الأماكن التي قال صاحب الجوال إنها ليست مسجداً؟ */
    static boolean excluded(Context c, Location here) {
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

    /** سجل آخر 40 حدثاً للصامت (فحص، تخطيط، فحص خروج، إرجاع) ليظهر في «تشخيص». */
    static void hist(Context c, JSONObject e) {
        SharedPreferences sp = c.getSharedPreferences(PREFS, 0);
        try {
            JSONArray h = new JSONArray(sp.getString("hist", "[]")), out = new JSONArray();
            for (int i = Math.max(0, h.length() - 39); i < h.length(); i++) out.put(h.get(i));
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
        try {
            hist(c, new JSONObject().put("k", "s").put("o", r.optString("outcome")).put("d", r.optInt("dist", -1))
                .put("a", r.optInt("acc", -1)).put("t", r.optBoolean("test")).put("q", r.optInt("iq", -1)));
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
            // أندرويد 10+: وضع خاص بالتطبيق «الصامت في المسجد» نشغّله ونطفئه بأنفسنا (إطفاؤه مضمون، ولا يختلط بأوضاع أخرى)
            boolean zr = zrSet(c, true);
            if (!zr) {
                try {
                    nm.setInterruptionFilter(NotificationManager.INTERRUPTION_FILTER_ALARMS);
                } catch (Exception e) {
                    return null;
                }
            }
            sp.edit().putBoolean("zr", zr).apply();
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
            .putString("how", how).putLong("until", until).remove("awayAt").remove("awayOnce")
            .putLong("silAt", System.currentTimeMillis()).apply();
        scheduleRestore(c, until);
        SilentEngine.armAt(c, System.currentTimeMillis() + 3 * 60_000L);
        return mode;
    }

    /** هل «عدم الإزعاج» مفعّل فعلاً الآن؟ (-1 = لا نعرف) */
    private static int zenNow(Context c) {
        NotificationManager nm = c.getSystemService(NotificationManager.class);
        if (nm == null || Build.VERSION.SDK_INT < Build.VERSION_CODES.M || !policyGranted(c)) return -1;
        return nm.getCurrentInterruptionFilter();
    }

    private static final long[] SIL_VERIFY_MS = {2000, 3000, 4000};

    /**
     * بعد الصمت: سامسونج قد لا يطبّق «عدم الإزعاج» (التطبيق يكتب «صامت» والجوال يرنّ).
     * نتحقق بعد 2 ثم 5 ثم 9 ثوانٍ، ونعيد التفعيل بطرق مختلفة، ونسجّل النتيجة في السجل.
     */
    static void verifySilent(Context c, Runnable done) {
        verifySilent(c, 0, new StringBuilder(), done);
    }

    private static void verifySilent(Context c, int attempt, StringBuilder dbg, Runnable done) {
        SharedPreferences sp = c.getSharedPreferences(PREFS, 0);
        if (!sp.contains("before") || !"dnd".equals(sp.getString("how", ""))) { if (done != null) done.run(); return; }
        verifyHandler.postDelayed(() -> {
            int f = zenNow(c);
            boolean ok = f < 0 || f > NotificationManager.INTERRUPTION_FILTER_ALL;
            dbg.append(attempt == 0 ? "" : " · ").append(attempt + 1).append(":f").append(f);
            if (ok || attempt + 1 >= SIL_VERIFY_MS.length) {
                try { hist(c, new JSONObject().put("k", "v").put("ok", ok).put("d", dbg.toString() + zrInfo(c))); } catch (Exception ignored) {}
                if (done != null) try { done.run(); } catch (Exception ignored) {}
                return;
            }
            reapplySilent(c, attempt == 0 ? 2 : 1);   // وضع التطبيق لم يُطبَّق: الطريقة القديمة، المنبّهات فقط ثم الأولوية
            verifySilent(c, attempt + 1, dbg, done);
        }, SIL_VERIFY_MS[attempt]);
    }

    private static final String ZR_URI = "condition://org.masjid.iqama/silent";

    /** وضع التطبيق «الصامت في المسجد» (أندرويد 10+): ينشئه مرة واحدة، ثم يشغّله أو يطفئه. يرجع true إن نجح. */
    static boolean zrSet(Context c, boolean on) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q || !policyGranted(c)) return false;
        try {
            NotificationManager nm = c.getSystemService(NotificationManager.class);
            if (nm == null) return false;
            SharedPreferences sp = c.getSharedPreferences(PREFS, 0);
            String id = sp.getString("zrId", null);
            android.app.AutomaticZenRule rule = id == null ? null : nm.getAutomaticZenRule(id);
            if (rule == null) {
                if (!on) return false;
                android.net.Uri uri = android.net.Uri.parse(ZR_URI);
                rule = new android.app.AutomaticZenRule("الصامت في المسجد", null,
                    new android.content.ComponentName(c, MainActivity.class), uri, null,
                    NotificationManager.INTERRUPTION_FILTER_ALARMS, true);
                id = nm.addAutomaticZenRule(rule);
                if (id == null) return false;
                sp.edit().putString("zrId", id).apply();
            } else if (!rule.isEnabled() && on) {
                rule.setEnabled(true);
                nm.updateAutomaticZenRule(id, rule);
            }
            nm.setAutomaticZenRuleState(id, new android.service.notification.Condition(android.net.Uri.parse(ZR_URI),
                "الصامت في المسجد", on ? android.service.notification.Condition.STATE_TRUE : android.service.notification.Condition.STATE_FALSE));
            return true;
        } catch (Exception e) {
            return false;
        }
    }

    /** للتشخيص: حالة وضع التطبيق (مفعّل في الإعدادات؟ وحالته الآن في أندرويد 15+). */
    private static String zrInfo(Context c) {
        try {
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) return "";
            String id = c.getSharedPreferences(PREFS, 0).getString("zrId", null);
            NotificationManager nm = c.getSystemService(NotificationManager.class);
            if (id == null || nm == null) return " zr:-";
            android.app.AutomaticZenRule r = nm.getAutomaticZenRule(id);
            if (r == null) return " zr:gone";
            String st = Build.VERSION.SDK_INT >= 35 ? String.valueOf(nm.getAutomaticZenRuleState(id)) : "?";
            return " zr:" + (r.isEnabled() ? "on" : "off") + "/" + st;
        } catch (Exception e) {
            return " zr:err";
        }
    }

    /** يعيد تفعيل «عدم الإزعاج»: المنبّهات فقط، ثم الأولوية إن رُفض. */
    private static void reapplySilent(Context c, int attempt) {
        NotificationManager nm = c.getSystemService(NotificationManager.class);
        if (nm == null || Build.VERSION.SDK_INT < Build.VERSION_CODES.M || !policyGranted(c)) return;
        // المحاولة الأولى بوضع التطبيق، وإن لم يصمت الجوال فالطريقة القديمة (الإرجاع يطفئ الطريقتين معاً)
        if (attempt == 0 && c.getSharedPreferences(PREFS, 0).getBoolean("zr", false) && zrSet(c, true)) return;
        try {
            nm.setInterruptionFilter(attempt % 2 == 1 ? NotificationManager.INTERRUPTION_FILTER_PRIORITY : NotificationManager.INTERRUPTION_FILTER_ALARMS);
        } catch (Exception ignored) {
        }
    }

    /** أثناء الصامت (كل استيقاظ للمحرك): إن لم يكن «عدم الإزعاج» مفعّلاً، نعيده ونسجّل ذلك. */
    static void keepSilent(Context c) {
        SharedPreferences sp = c.getSharedPreferences(PREFS, 0);
        if (!sp.contains("before") || !"dnd".equals(sp.getString("how", ""))) return;
        if (System.currentTimeMillis() >= sp.getLong("until", 0)) return;
        int f = zenNow(c);
        if (f < 0 || f > NotificationManager.INTERRUPTION_FILTER_ALL) return;
        reapplySilent(c, 2);   // الطريقة القديمة مباشرة (المنبّهات فقط)
        try { hist(c, new JSONObject().put("k", "v").put("ok", zenNow(c) > NotificationManager.INTERRUPTION_FILTER_ALL).put("d", "⟲ f" + f + "→" + zenNow(c) + zrInfo(c))); } catch (Exception ignored) {}
    }

    /** موعد الإرجاع، وإرجاع احتياطي بعده بدقيقة، وإشعار «الجوال صامت» فيه زر «أرجع الصوت الآن». */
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
            IqamaAlarms.setAlarm(c, b, until + BACKUP_MIN[0] * 60_000L);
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
        // رجع الصوت (خروج، أو بيدك، أو انتهت المدة): لا صمت مرة أخرى لنفس الإقامة
        sp.edit().putInt("leftIq", sp.getInt("silIq", -1)).putLong("leftWhen", System.currentTimeMillis()).remove("awayAt").apply();
        SilentEngine.armAt(c, System.currentTimeMillis() + 60_000L);
        boolean zr = sp.getBoolean("zr", false);
        sp.edit().remove("before").remove("set").remove("filter").remove("until").remove("ringVol").remove("how").remove("zr")
            .putBoolean("tgtZr", zr).putInt("tgtRinger", before).putInt("tgtFilter", filter).putInt("tgtVol", ringVol).putString("tgtHow", how)
            .putLong("tgtAt", System.currentTimeMillis()).putInt("tgtTry", 0).remove("tgtOk").apply();
        enforce(c, 0, new StringBuilder(how).append(zr ? "+zr" : ""), done);
    }

    /** مواعيد الإرجاع الاحتياطي بالدقائق بعد موعد الإرجاع: يعيد المحاولة ما دام الصوت لم يرجع. */
    static final int[] BACKUP_MIN = {1, 3, 6, 10};

    /**
     * الإرجاع الاحتياطي: لا يعمل إلا إذا فشلت آخر محاولة، فلا يلغي صامتاً وضعته بيدك بعد رجوع الصوت.
     * إن لم يرجع الصوت، يحاول من جديد ويجدول المحاولة التالية (بعد 1 ثم 3 ثم 6 ثم 10 دقائق).
     */
    static void verifyRestored(Context c, Runnable done) {
        SharedPreferences sp = c.getSharedPreferences(PREFS, 0);
        // لم يصل تنبيه الإرجاع أصلاً: نرجع الصوت الآن
        long until = sp.getLong("until", 0);
        if (sp.contains("before") && until > 0 && System.currentTimeMillis() >= until) {
            restore(c, done);
            return;
        }
        long at = sp.getLong("tgtAt", 0);
        if (at <= 0 || System.currentTimeMillis() - at > 40 * 60_000L || sp.getBoolean("tgtOk", true)) {
            if (done != null) done.run();
            return;
        }
        int k = sp.getInt("tgtTry", 0) + 1;
        sp.edit().putInt("tgtTry", k).apply();
        if (restoredOk(c)) {
            // رجع الصوت متأخراً (من النظام أو بيدك): نسجّله ونتوقف
            record(c, true, new StringBuilder("⟲").append(k).append(" رجع"), done);
            return;
        }
        if (k < BACKUP_MIN.length) {
            try {
                JSONObject b = new JSONObject();
                b.put("id", BACKUP_ID);
                b.put("silentBackup", true);
                b.put("repeat", false);
                IqamaAlarms.setAlarm(c, b, at + BACKUP_MIN[k] * 60_000L);
            } catch (Exception ignored) {
            }
        }
        enforce(c, 0, new StringBuilder(sp.getString("tgtHow", "?")).append(" ⟲").append(k), done);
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
        // وضع التطبيق: نطفئه في كل محاولة أولاً (ثم الطرق القديمة تطفئ أي «عدم إزعاج» بقي من النسخ السابقة)
        if (sp.getBoolean("tgtZr", false) || sp.contains("zrId")) zrSet(c, false);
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
        sp.edit().putBoolean("tgtOk", ok).apply();   // فشل = يعيد الإرجاع الاحتياطي المحاولة
        try {
            NotificationManager nm = c.getSystemService(NotificationManager.class);
            AudioManager am = (AudioManager) c.getSystemService(Context.AUDIO_SERVICE);
            boolean canZen = nm != null && Build.VERSION.SDK_INT >= Build.VERSION_CODES.M && policyGranted(c);
            int ringerNow = am != null ? am.getRingerMode() : -1;
            int filterNow = canZen ? nm.getCurrentInterruptionFilter() : -1;
            JSONObject l = lastLog(c);
            l.put("restoredAt", System.currentTimeMillis());
            l.put("restoreOk", ok);
            String d = dbg + " · r" + sp.getInt("tgtRinger", -1) + "→" + ringerNow + " f" + sp.getInt("tgtFilter", -1) + "→" + filterNow;
            hist(c, new JSONObject().put("k", "r").put("ok", ok).put("d", d));
            l.put("dbg", d);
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
