package org.masjid.iqama;

import android.content.Context;
import android.content.SharedPreferences;
import android.location.Location;
import java.util.ArrayList;
import java.util.List;
import org.json.JSONArray;
import org.json.JSONObject;

/**
 * محرك الصامت: منبّه واحد يوقظه، فيأخذ موقعاً حديثاً، ويسأل SilentCore ماذا يفعل،
 * فيصمت الجوال أو يرجع الصوت، ثم يجدول استيقاظه التالي. (بدل التخطيط وفحوص الصامت وفحص الاقتراب وفحص الخروج)
 */
final class SilentEngine {

    static final int ENGINE_ID = 3994;
    private static final String PREFS = "iqama_silent";
    // فحوص النظام القديم: تُلغى مرة واحدة عند أول جدول
    private static final int OLD_DYN_FIRST = 3000, OLD_DYN_MAX = 300, OLD_APPROACH = 3996, OLD_LEAVE = 3997;

    private SilentEngine() {}

    static List<double[]> table(Context c) {
        List<double[]> out = new ArrayList<>();
        try {
            JSONArray t = new JSONArray(c.getSharedPreferences(PREFS, 0).getString("table", "[]"));
            for (int i = 0; i < t.length(); i++) {
                JSONArray r = t.optJSONArray(i);
                if (r == null || r.length() < 14) continue;
                double[] row = new double[r.length()];
                for (int k = 0; k < r.length(); k++) row[k] = r.optDouble(k, -1);
                out.add(row);
            }
        } catch (Exception ignored) {
        }
        return out;
    }

    /** جدول جديد من التطبيق (فارغ = الصامت متوقف). */
    static void setTable(Context c, JSONArray table, int silentMin) {
        SharedPreferences sp = c.getSharedPreferences(PREFS, 0);
        sp.edit().putString("table", table == null ? "[]" : table.toString()).putInt("silentMin", silentMin).apply();
        cleanupOld(c);
        if (table == null || table.length() == 0) stop(c);
        else armAt(c, System.currentTimeMillis() + 5_000L);
    }

    private static void cleanupOld(Context c) {
        SharedPreferences sp = c.getSharedPreferences(PREFS, 0);
        if (sp.getBoolean("v5clean", false)) return;
        for (int id = OLD_DYN_FIRST; id < OLD_DYN_FIRST + OLD_DYN_MAX; id++) IqamaAlarms.cancelAlarm(c, id);
        IqamaAlarms.cancelAlarm(c, OLD_APPROACH);
        IqamaAlarms.cancelAlarm(c, OLD_LEAVE);
        sp.edit().remove("dynIds").remove("dynAts").remove("dynPs").remove("planPrayer").remove("planDay")
            .putBoolean("v5clean", true).apply();
    }

    static void stop(Context c) {
        IqamaAlarms.cancelAlarm(c, ENGINE_ID);
        c.getSharedPreferences(PREFS, 0).edit().remove("eNext").apply();
        PrayerWidget.refresh(c);
    }

    /** يوقظ المحرك في الموعد at (يستبدل الموعد السابق). */
    static void armAt(Context c, long at) {
        SharedPreferences sp = c.getSharedPreferences(PREFS, 0);
        if (sp.getString("table", "[]").length() < 5) return;
        try {
            JSONObject a = new JSONObject();
            a.put("id", ENGINE_ID);
            a.put("silentEngine", true);
            a.put("repeat", false);
            IqamaAlarms.setAlarm(c, a, at);
            sp.edit().putLong("eNext", at).apply();
        } catch (Exception ignored) {
        }
    }

    /** موعد الاستيقاظ التالي، و1 إن كان بداية مراقبة صلاة. */
    static long[] next(Context c) {
        SharedPreferences sp = c.getSharedPreferences(PREFS, 0);
        return new long[] {sp.getLong("eNext", -1), sp.getBoolean("eIdle", false) ? 1 : 0};
    }

    /** بعد إعادة تشغيل الجوال: نوقظ المحرك من جديد. */
    static void onBoot(Context c) {
        if (table(c).isEmpty()) return;
        armAt(c, System.currentTimeMillis() + 30_000L);
    }

    private static SilentCore.State load(SharedPreferences sp) {
        SilentCore.State s = new SilentCore.State();
        s.session = sp.contains("before");
        try {
            s.silLat = Double.parseDouble(sp.getString("silLat", "0"));
            s.silLng = Double.parseDouble(sp.getString("silLng", "0"));
            s.lastLat = Double.parseDouble(sp.getString("eLastLat", "NaN"));
            s.lastLng = Double.parseDouble(sp.getString("eLastLng", "NaN"));
        } catch (Exception ignored) {
        }
        s.silAt = sp.getLong("silAt", 0);
        s.silIq = sp.getInt("silIq", -1);
        s.until = sp.getLong("until", 0);
        s.awayAt = sp.getLong("awayAt", 0);
        s.leftIq = sp.getInt("leftIq", -1);
        s.leftWhen = sp.getLong("leftWhen", 0);
        s.lastD = sp.getFloat("eLastD", -1);
        return s;
    }

    private static void save(SharedPreferences sp, SilentCore.State s) {
        sp.edit().putLong("awayAt", s.awayAt).putInt("leftIq", s.leftIq).putLong("leftWhen", s.leftWhen)
            .putFloat("eLastD", s.lastD).putString("eLastLat", String.valueOf(s.lastLat))
            .putString("eLastLng", String.valueOf(s.lastLng)).apply();
    }

    /** الاستيقاظ: done يُستدعى دائماً. */
    static void tick(Context c, Runnable done) {
        SharedPreferences sp = c.getSharedPreferences(PREFS, 0);
        List<double[]> t = table(c);
        if (t.isEmpty()) {
            stop(c);
            done.run();
            return;
        }
        // أمان: إن لم يُجدول الاستيقاظ التالي لأي سبب، نستيقظ بعد 5 دقائق
        armAt(c, System.currentTimeMillis() + 5 * 60_000L);
        // صامت الآن: ينتظر موعد الإرجاع، بلا موقع
        if (sp.contains("before")) {
            SilentMode.keepSilent(c);
            decide(c, null, false, done);
            return;
        }
        if (!LocationCheck.allowed(c)) {
            decide(c, null, true, done);
            return;
        }
        Locator.get(c, 15_000L, 20f, 60_000L, (loc, src) -> {
            // «قرب المسجد لا فيه» (بين 50 و250 م من مسجد): قد تكون القراءة خاطئة داخل المبنى،
            // فنتتبّع الموقع نصف دقيقة متصلة (كالتطبيق مفتوحاً) قبل أن نقرر أنك خارج المسجد
            // (مرة كل دقيقتين ونصف على الأكثر، حتى لا يُرهق البطارية من كان بيته قرب المسجد)
            SharedPreferences ps0 = c.getSharedPreferences(PREFS, 0);
            long t0 = System.currentTimeMillis();
            if (loc != null && nearButOut(c, loc) && t0 - ps0.getLong("precAt", 0) > 150_000L) {
                ps0.edit().putLong("precAt", t0).apply();
                Locator.getPrecise(c, 30_000L, 15f, (p, ps) -> {
                    if (p != null) decide(c, p, false, done, ps);
                    else decide(c, loc, false, done, src);
                });
                return;
            }
            decide(c, loc, false, done, src);
        });
    }

    private static boolean nearButOut(Context c, Location loc) {
        double dmin = -1;
        for (double[] row : table(c)) {
            double d = SilentCore.dist(loc.getLatitude(), loc.getLongitude(), row[0], row[1]);
            if (dmin < 0 || d < dmin) dmin = d;
        }
        // وفقط إن كانت نافذة صمت مسجد قريب مفتوحة الآن: قبلها لا فائدة (البيت قرب المسجد كان يشغّل الأقمار ساعة كاملة)
        return dmin > SilentCore.IN_M && dmin <= 250
            && SilentCore.openNear(table(c), System.currentTimeMillis(), loc.getLatitude(), loc.getLongitude(), 250);
    }

    private static void decide(Context c, Location loc, boolean noperm, Runnable done) {
        decide(c, loc, noperm, done, null);
    }

    private static void decide(Context c, Location loc, boolean noperm, Runnable done, String src) {
        SharedPreferences sp = c.getSharedPreferences(PREFS, 0);
        long now = System.currentTimeMillis();
        try {
            SilentCore.State s = load(sp);
            SilentCore.Fix fix = loc == null ? null : new SilentCore.Fix(loc.getLatitude(), loc.getLongitude(), Locator.acc(loc));
            boolean excluded = loc != null && SilentMode.excluded(c, loc);
            SilentCore.Out o = SilentCore.tick(s, now, fix, table(c), sp.getInt("silentMin", 15), excluded);
            if (noperm) o.why = "noperm";
            save(sp, s);
            Runnable fin = done;
            if ("silence".equals(o.act) && fix != null) {
                int mins = (int) Math.max(1, Math.round((o.until - now) / 60_000.0));
                sp.edit().putBoolean("untilLeave", false).apply();
                String mode = SilentMode.silenceNow(c, mins, fix.lat, fix.lng, o.iq);
                if (mode == null) {
                    // صامت أصلاً بيدك: لا نلمسه، ولا نحاول مرة أخرى لهذه الإقامة
                    o.why = "already";
                    s.leftIq = o.iq;
                    s.leftWhen = now;
                    save(sp, s);
                }
                SilentMode.logResult(c, mode == null ? "already" : "silenced", o.d, o.acc, mode, o.iq);
                if (mode != null) fin = () -> SilentMode.verifySilent(c, done);
            } else if ("restore".equals(o.act)) {
                SilentMode.logResult(c, "left", o.d, o.acc, null, o.iq);
                SilentMode.markLeftNow(c, o.d);
                fin = null;
                SilentMode.restore(c, done);
            }
            sp.edit().putBoolean("eIdle", o.idle).apply();
            if (o.next > now) armAt(c, o.next);
            SilentMode.hist(c, new JSONObject().put("k", "e").put("o", o.why).put("d", Math.round(o.d))
                .put("a", Math.round(o.acc)).put("q", o.iq).put("n", o.next).put("s", src == null ? "" : src));
            PrayerWidget.refresh(c);
            if (fin != null) fin.run();
        } catch (Exception e) {
            done.run();
        }
    }
}
