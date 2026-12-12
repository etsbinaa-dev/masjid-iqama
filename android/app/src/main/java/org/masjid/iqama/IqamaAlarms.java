package org.masjid.iqama;

import android.app.AlarmManager;
import android.app.PendingIntent;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.os.Build;
import java.util.Calendar;
import org.json.JSONArray;
import org.json.JSONObject;

/**
 * جدولة تنبيهات الإقامة بنفسنا عبر AlarmManager.
 * كل تنبيه: {id, hour, minute, weekday (0 = كل يوم، 1 = الأحد ... 7 = السبت), title, body}.
 * تُحفظ القائمة في SharedPreferences لإعادة الجدولة بعد إعادة تشغيل الجوال.
 */
public final class IqamaAlarms {

    static final String ACTION_FIRE = "org.masjid.iqama.IQAMA_ALARM";
    static final String EXTRA_ALARM = "alarm";
    private static final String PREFS = "iqama_alarms";
    private static final String KEY = "alarms";
    // لكل مسجد له موقع: تنبيهاته الجاهزة {lat, lng, alarms}، لاختيار الأقرب قبل كل صلاة بساعة
    private static final String KEY_VARIANTS = "variants";

    private IqamaAlarms() {}

    /** يلغي التنبيهات السابقة ويحفظ القائمة الجديدة ويجدولها. */
    static void replaceAll(Context c, JSONArray alarms, JSONArray variants) {
        cancelAll(c);
        prefs(c).edit()
            .putString(KEY, alarms.toString())
            .putString(KEY_VARIANTS, variants == null ? "[]" : variants.toString())
            .apply();
        scheduleAll(c);
    }

    /** يستبدل تنبيهاً واحداً (بنفس الرقم) ويجدوله؛ يُستعمل بعد اختيار أقرب مسجد. */
    static void updateOne(Context c, JSONObject item) {
        if (store(c, item)) scheduleNext(c, item);
    }

    /** يحفظ التنبيه (بنفس الرقم) دون جدولته؛ false إن لم يوجد تنبيه بهذا الرقم. */
    static boolean store(Context c, JSONObject item) {
        JSONArray alarms = load(c);
        for (int i = 0; i < alarms.length(); i++) {
            JSONObject a = alarms.optJSONObject(i);
            if (a != null && a.optInt("id") == item.optInt("id")) {
                try {
                    alarms.put(i, item);
                } catch (Exception ignored) {
                }
                prefs(c).edit().putString(KEY, alarms.toString()).apply();
                return true;
            }
        }
        return false;
    }

    static JSONArray loadVariants(Context c) {
        try {
            return new JSONArray(prefs(c).getString(KEY_VARIANTS, "[]"));
        } catch (Exception e) {
            return new JSONArray();
        }
    }

    static void scheduleAll(Context c) {
        JSONArray alarms = load(c);
        for (int i = 0; i < alarms.length(); i++) {
            JSONObject a = alarms.optJSONObject(i);
            if (a != null) scheduleNext(c, a);
        }
    }

    static void cancelAll(Context c) {
        JSONArray alarms = load(c);
        AlarmManager am = (AlarmManager) c.getSystemService(Context.ALARM_SERVICE);
        for (int i = 0; i < alarms.length(); i++) {
            JSONObject a = alarms.optJSONObject(i);
            if (a != null && am != null) am.cancel(pendingIntent(c, a));
        }
        prefs(c).edit().remove(KEY).remove(KEY_VARIANTS).apply();
    }

    /** يجدول الموعد القادم لتنبيه متكرر. */
    static void scheduleNext(Context c, JSONObject a) {
        scheduleNext(c, a, System.currentTimeMillis());
    }

    /** يجدول أول موعد بعد اللحظة after (عند الرنين نمرّر الآن + دقيقة حتى لا يتكرر في نفس الدقيقة). */
    static void scheduleNext(Context c, JSONObject a, long after) {
        long at = nextTime(a.optInt("hour"), a.optInt("minute"), a.optInt("weekday", 0), after);
        setAlarm(c, a, at);
    }

    static void setAlarm(Context c, JSONObject a, long at) {
        AlarmManager am = (AlarmManager) c.getSystemService(Context.ALARM_SERVICE);
        if (am == null) return;
        PendingIntent pi = pendingIntent(c, a);
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && !am.canScheduleExactAlarms()) {
            am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, pi);
        } else {
            am.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, pi);
        }
    }

    /** يلغي تنبيهاً غير محفوظ في القائمة (مثل فحوص الصامت التي يجدولها التخطيط). */
    static void cancelAlarm(Context c, int id) {
        AlarmManager am = (AlarmManager) c.getSystemService(Context.ALARM_SERVICE);
        if (am == null) return;
        try {
            JSONObject a = new JSONObject();
            a.put("id", id);
            am.cancel(pendingIntent(c, a));
        } catch (Exception ignored) {
        }
    }

    static long nextTime(int hour, int minute, int weekday, long now) {
        Calendar cal = Calendar.getInstance();
        cal.set(Calendar.HOUR_OF_DAY, hour);
        cal.set(Calendar.MINUTE, minute);
        cal.set(Calendar.SECOND, 0);
        cal.set(Calendar.MILLISECOND, 0);
        for (int i = 0; i < 8; i++) {
            boolean dayOk = weekday == 0 || cal.get(Calendar.DAY_OF_WEEK) == weekday;
            if (dayOk && cal.getTimeInMillis() > now) break;
            cal.add(Calendar.DAY_OF_YEAR, 1);
        }
        return cal.getTimeInMillis();
    }

    private static PendingIntent pendingIntent(Context c, JSONObject a) {
        Intent intent = new Intent(c, AlarmReceiver.class)
            .setAction(ACTION_FIRE)
            .putExtra(EXTRA_ALARM, a.toString());
        int flags = PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE;
        return PendingIntent.getBroadcast(c, a.optInt("id"), intent, flags);
    }

    /** موعد أقرب فحص «صامت في المسجد» قادم، أو -1 إن كان الصامت متوقفاً (لودجت الصامت). */
    static long nextSilentAt(Context c, long now) {
        return nextSilentInfo(c, now)[0];
    }

    /**
     * {موعد, 1 إن كان «تجهيزاً» قبل الصلاة لا فحص صامت}. فحص الصامت المجدول من آخر تجهيز يُقدَّم،
     * وإلا فأقرب تجهيز (حين لا فحص مجدولاً بعد لهذه الصلاة). -1 = الصامت متوقف.
     */
    static long[] nextSilentInfo(Context c, long now) {
        // الأقرب فعلاً: من فحوص التخطيط الأخير أو من التنبيهات الثابتة (كان يُظهر فحصاً قديماً بعيداً ويُخفي تجهيزاً أقرب)
        long dyn = SilentPlan.nextDyn(c, now);
        JSONArray alarms = load(c);
        long best = dyn, plan = 0;
        for (int i = 0; i < alarms.length(); i++) {
            JSONObject a = alarms.optJSONObject(i);
            if (a == null || !(a.optBoolean("silent", false) || a.optBoolean("silentPlan", false))) continue;
            long t = nextTime(a.optInt("hour"), a.optInt("minute"), a.optInt("weekday", 0), now);
            if (best < 0 || t < best) { best = t; plan = a.optBoolean("silentPlan", false) ? 1 : 0; }
        }
        return new long[] {best, plan};
    }

    /** التنبيه المحفوظ بهذا الرقم (أو null). */
    static JSONObject find(Context c, int id) {
        JSONArray alarms = load(c);
        for (int i = 0; i < alarms.length(); i++) {
            JSONObject a = alarms.optJSONObject(i);
            if (a != null && a.optInt("id") == id) return a;
        }
        return null;
    }

    private static JSONArray load(Context c) {
        try {
            return new JSONArray(prefs(c).getString(KEY, "[]"));
        } catch (Exception e) {
            return new JSONArray();
        }
    }

    private static SharedPreferences prefs(Context c) {
        return c.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
    }
}
