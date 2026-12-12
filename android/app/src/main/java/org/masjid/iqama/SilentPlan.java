package org.masjid.iqama;

import android.content.Context;
import android.content.SharedPreferences;
import android.location.Location;
import android.location.LocationManager;
import java.util.ArrayList;
import java.util.Calendar;
import java.util.List;
import java.util.TreeMap;
import org.json.JSONArray;
import org.json.JSONObject;

/**
 * الصامت يتبع الموقع: الجوال يحفظ جدولاً صغيراً لكل المساجد (المكان وأوقات الإقامة فقط).
 * قبل كل صلاة («فحص التخطيط») يأخذ الموقع، فيجد المساجد القريبة منك الآن من بين كل المساجد،
 * ويجدول فحوص الصامت عند إقاماتها فقط (بضعة تنبيهات بدل المئات).
 *
 * صف الجدول: [lat, lng, fajr, dhuhr, asr, isha, jumuah, maghrib(الأحد) ... maghrib(السبت)] بالدقائق، و-1 = لا وقت.
 */
final class SilentPlan {

    private static final String PREFS = "iqama_silent";
    private static final int[] OFFSETS = {-1, 2, 5, 8, 12};
    private static final float NEAR_PLAN_M = 4000f;   // المساجد القريبة منك وقت التخطيط
    private static final int MAX_NEAR = 40;
    static final int DYN_FIRST = 3000, DYN_MAX = 300;

    private SilentPlan() {}

    static void setTable(Context c, JSONArray table, int silentMin) {
        c.getSharedPreferences(PREFS, 0).edit()
            .putString("table", table == null ? "[]" : table.toString())
            .putInt("silentMin", silentMin).apply();
        // الصامت متوقف: نلغي فحوص التخطيط الأخير أيضاً
        if (table == null || table.length() == 0) {
            cancelDyn(c);
            c.getSharedPreferences(PREFS, 0).edit().remove("dynIds").remove("dynAts").remove("dynPs").apply();
        }
    }

    private static JSONArray table(Context c) {
        try {
            return new JSONArray(c.getSharedPreferences(PREFS, 0).getString("table", "[]"));
        } catch (Exception e) {
            return new JSONArray();
        }
    }

    /** وقت إقامة الصلاة p (0 الفجر، 1 الظهر، 2 العصر، 3 المغرب، 4 العشاء) لهذا المسجد في اليوم wd (1 الأحد ... 7 السبت). */
    private static int iqamaOf(JSONArray row, int p, int wd) {
        if (p < 0 || p > 4) return -1;
        int t = rawIqama(row, p, wd);
        // وقت خارج حدود صلاته (مثل فجر في السادسة مساءً من خطأ في الإدخال) = لا وقت
        return t >= LO[p] && t <= HI[p] ? t : -1;
    }

    // حدود معقولة لكل صلاة بالدقائق: الفجر، الظهر (والجمعة)، العصر، المغرب، العشاء
    private static final int[] LO = {180, 660, 840, 960, 1080};
    private static final int[] HI = {600, 960, 1110, 1230, 1439};

    private static int rawIqama(JSONArray row, int p, int wd) {
        switch (p) {
            case 0: return row.optInt(2, -1);
            case 1: return wd == Calendar.FRIDAY ? row.optInt(6, -1) : row.optInt(3, -1);
            case 2: return row.optInt(4, -1);
            case 3: return row.optInt(6 + wd, -1);
            case 4: return row.optInt(5, -1);
            default: return -1;
        }
    }

    /** فحص التخطيط: a = {prayer}. done يُستدعى دائماً. */
    static void run(Context c, JSONObject a, Runnable done) {
        LocationManager lm = (LocationManager) c.getSystemService(Context.LOCATION_SERVICE);
        if (lm == null || !LocationCheck.allowed(c)) {
            log(c, a.optInt("prayer"), "noperm", -1, 0);
            done.run();
            return;
        }
        SilentMode.locate(c, lm, loc -> {
            try {
                SharedPreferences sp = c.getSharedPreferences(PREFS, 0);
                double lat, lng;
                if (loc != null && SilentMode.accOf(loc) <= 500) {
                    lat = loc.getLatitude();
                    lng = loc.getLongitude();
                    sp.edit().putString("planLat", String.valueOf(lat)).putString("planLng", String.valueOf(lng)).apply();
                } else if (sp.contains("planLat")) {
                    // تعذّر الموقع: نخطط على آخر موقع معروف (أفضل من لا شيء)
                    lat = Double.parseDouble(sp.getString("planLat", "0"));
                    lng = Double.parseDouble(sp.getString("planLng", "0"));
                } else {
                    log(c, a.optInt("prayer"), "noloc", -1, 0);
                    done.run();
                    return;
                }
                plan(c, a.optInt("prayer"), lat, lng, loc == null);
            } catch (Exception ignored) {
            }
            done.run();
        });
    }

    /**
     * فحص صامت وجدك بعيداً عن المساجد المجهّزة (انتقلت إلى حيّ آخر بعد التخطيط): نعيد التخطيط فوراً من موقعك الآن،
     * بلا طلب موقع جديد. (الخلل: خُطّط والجوال قرب مسجد الفرقان، ثم ذهب إلى مسجد الدهاه للجمعة فلم يُجهَّز له فحص)
     */
    static void replan(Context c, Location loc, int checkPrayer) {
        SharedPreferences sp = c.getSharedPreferences(PREFS, 0);
        long now = System.currentTimeMillis();
        if (!sp.contains("planPrayer") || sp.getInt("planDay", -1) != dayKey() || now - sp.getLong("replanAt", 0) < 2 * 60_000L) return;
        sp.edit().putLong("replanAt", now).apply();
        try {
            // نعيد تخطيط صلاة الفحص نفسه (لا آخر صلاة خُطّط لها، فقد تكون فحوص صلاتين معاً)
            plan(c, checkPrayer >= 0 ? checkPrayer : sp.getInt("planPrayer", 0), loc.getLatitude(), loc.getLongitude(), false);
        } catch (Exception ignored) {
        }
    }

    private static int dayKey() {
        Calendar cal = Calendar.getInstance();
        return cal.get(Calendar.YEAR) * 1000 + cal.get(Calendar.DAY_OF_YEAR);
    }

    private static void plan(Context c, int p, double lat, double lng, boolean oldLoc) {
        SharedPreferences sp = c.getSharedPreferences(PREFS, 0);
        int silentMin = sp.getInt("silentMin", 15);
        // 0 = «حتى أخرج من المسجد»: حدّ أقصى للاحتياط ساعة، والجمعة ساعة ونصف
        boolean leave = silentMin <= 0;
        Calendar cal = Calendar.getInstance();
        int wd = cal.get(Calendar.DAY_OF_WEEK);
        int cap = p == 1 && wd == Calendar.FRIDAY ? 90 : 60;
        sp.edit().putInt("planPrayer", p).putInt("planDay", dayKey()).apply();
        long now = System.currentTimeMillis();
        int nowMin = cal.get(Calendar.HOUR_OF_DAY) * 60 + cal.get(Calendar.MINUTE);
        JSONArray t = table(c);
        // المساجد القريبة منك الآن: أقربها أولاً
        List<float[]> near = new ArrayList<>();   // {distance, row index}
        float[] d = new float[1];
        float nearest = -1;
        for (int i = 0; i < t.length(); i++) {
            JSONArray row = t.optJSONArray(i);
            if (row == null || row.length() < 7) continue;
            Location.distanceBetween(lat, lng, row.optDouble(0), row.optDouble(1), d);
            if (nearest < 0 || d[0] < nearest) nearest = d[0];
            if (d[0] <= NEAR_PLAN_M) near.add(new float[] {d[0], i});
        }
        java.util.Collections.sort(near, (x, y) -> Float.compare(x[0], y[0]));
        // أوقات إقامة هذه الصلاة في المساجد القريبة (التي لم تمضِ بعد)
        TreeMap<Integer, Boolean> times = new TreeMap<>();
        for (int k = 0; k < near.size() && k < MAX_NEAR; k++) {
            int iq = iqamaOf(t.optJSONArray((int) near.get(k)[1]), p, wd);
            if (iq >= 0 && iq + OFFSETS[OFFSETS.length - 1] >= nowMin) times.put(iq, true);
        }
        // نلغي فحوص التخطيط السابق لهذه الصلاة، ونُبقي فحوص صلاة أخرى لم يأتِ وقتها بعد
        // (الخلل: تخطيط الفجر بوقت خاطئ في 2:29 مسح فحوص الظهر 2:30 فلم يصمت الجوال)
        JSONArray ids = new JSONArray(), ats = new JSONArray(), ps = new JSONArray();
        java.util.HashSet<Integer> kept = new java.util.HashSet<>();
        try {
            JSONArray oi = new JSONArray(sp.getString("dynIds", "[]")), oa = new JSONArray(sp.getString("dynAts", "[]")),
                op = new JSONArray(sp.getString("dynPs", "[]"));
            for (int i = 0; i < oi.length(); i++) {
                int pp = op.optInt(i, -1);
                long at0 = oa.optLong(i, 0);
                if (pp >= 0 && pp != p && at0 > now) {
                    ids.put(oi.optInt(i));
                    ats.put(at0);
                    ps.put(pp);
                    kept.add(oi.optInt(i));
                } else {
                    IqamaAlarms.cancelAlarm(c, oi.optInt(i));
                }
            }
        } catch (Exception e) {
            cancelDyn(c);
            ids = new JSONArray();
            ats = new JSONArray();
            ps = new JSONArray();
            kept.clear();
        }
        int id = DYN_FIRST;
        for (int iq : times.keySet()) {
            // كل مساجد المدينة التي إقامتها في هذا الوقت (فلو انتقلت إلى مسجد آخر بنفس الوقت يصمت أيضاً)
            JSONArray mosques = new JSONArray();
            for (int i = 0; i < t.length(); i++) {
                JSONArray row = t.optJSONArray(i);
                if (row != null && iqamaOf(row, p, wd) == iq) {
                    try { mosques.put(new JSONArray().put(row.optDouble(0)).put(row.optDouble(1))); } catch (Exception ignored) {}
                }
            }
            for (int off : OFFSETS) {
                while (kept.contains(id)) id++;
                if (id >= DYN_FIRST + DYN_MAX) break;
                Calendar at = Calendar.getInstance();
                at.set(Calendar.HOUR_OF_DAY, 0);
                at.set(Calendar.MINUTE, 0);
                at.set(Calendar.SECOND, 0);
                at.set(Calendar.MILLISECOND, 0);
                at.add(Calendar.MINUTE, iq + off);
                long ms = at.getTimeInMillis();
                if (ms <= now) continue;
                try {
                    JSONObject a = new JSONObject();
                    a.put("id", id);
                    a.put("silent", true);
                    a.put("repeat", false);
                    a.put("mins", leave ? Math.max(8, cap - Math.max(0, off)) : Math.max(off >= 8 ? 8 : 3, silentMin - off));
                    a.put("untilLeave", leave);
                    a.put("iq", iq);
                    a.put("p", p);
                    a.put("mosques", mosques);
                    IqamaAlarms.setAlarm(c, a, ms);
                    ids.put(id);
                    ats.put(ms);
                    ps.put(p);
                    id++;
                } catch (Exception ignored) {
                }
            }
        }
        sp.edit().putString("dynIds", ids.toString()).putString("dynAts", ats.toString()).putString("dynPs", ps.toString()).apply();
        log(c, p, oldLoc ? "oldloc" : "ok", nearest, times.size());
        PrayerWidget.refresh(c);   // ودجت الصامت: موعد الفحص القادم
    }

    private static void cancelDyn(Context c) {
        try {
            JSONArray ids = new JSONArray(c.getSharedPreferences(PREFS, 0).getString("dynIds", "[]"));
            for (int i = 0; i < ids.length(); i++) IqamaAlarms.cancelAlarm(c, ids.optInt(i));
        } catch (Exception ignored) {
        }
    }

    /** أقرب فحص صامت مجدول من آخر تخطيط (أو -1). */
    static long nextDyn(Context c, long now) {
        long best = -1;
        try {
            JSONArray ats = new JSONArray(c.getSharedPreferences(PREFS, 0).getString("dynAts", "[]"));
            for (int i = 0; i < ats.length(); i++) {
                long t = ats.optLong(i);
                if (t > now && (best < 0 || t < best)) best = t;
            }
        } catch (Exception ignored) {
        }
        return best;
    }

    /** آخر تخطيط (للتشخيص): الصلاة، والنتيجة، وأقرب مسجد، وعدد أوقات الإقامة القريبة التي جُدول لها فحص. */
    private static void log(Context c, int p, String outcome, float nearest, int count) {
        try {
            JSONObject r = new JSONObject();
            r.put("at", System.currentTimeMillis());
            r.put("prayer", p);
            r.put("outcome", outcome);
            r.put("nearest", Math.round(nearest));
            r.put("count", count);
            c.getSharedPreferences(PREFS, 0).edit().putString("planLog", r.toString()).apply();
            SilentMode.hist(c, new JSONObject().put("k", "p").put("p", p).put("o", outcome).put("d", Math.round(nearest)).put("n", count));
        } catch (Exception ignored) {
        }
    }

    static JSONObject lastLog(Context c) {
        try {
            return new JSONObject(c.getSharedPreferences(PREFS, 0).getString("planLog", "{}"));
        } catch (Exception e) {
            return new JSONObject();
        }
    }
}
