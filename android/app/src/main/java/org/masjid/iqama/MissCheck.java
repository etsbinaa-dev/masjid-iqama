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
import android.net.Uri;
import android.os.Build;
import android.os.CancellationSignal;
import android.os.Handler;
import android.os.Looper;
import androidx.core.app.NotificationCompat;
import androidx.core.app.NotificationManagerCompat;
import androidx.core.content.ContextCompat;
import java.util.Calendar;
import org.json.JSONArray;
import org.json.JSONObject;

/**
 * «فاتتك الجماعة؟»: بعد إقامة أقرب مسجد إليك بـ3 دقائق نأخذ موقعك مرة واحدة.
 * إن لم تكن في مسجد، وكان قريباً منك مسجد يقيم الصلاة نفسها بعد قليل وتلحقه مشياً، نرسل إشعاراً بالطريق إليه.
 * الموعد من التطبيق: {miss:true, prayer, g:[[lat,lng]...] أقرب المساجد، groups:[{o: رقم المسجد في g، c:[[اسم، lat، lng، دقائق بعد الموعد]...]}]}
 */
final class MissCheck {

    private static final String CH = "iqama_miss";
    // (كان 3990 مثل إشعار «الجوال صامت»: فكان أحدهما يمحو الآخر)
    private static final int NOTIF_ID = 3995;
    private static final float IN_MOSQUE_M = 100f, MAX_KM = 3f, MAX_ACC = 150f;
    private static final int MIN_LEFT = 3;
    private static final long WAIT_MS = 15000, MAX_AGE_MS = 2 * 60_000L;
    private static final float GOOD_ACC = 25f;

    private MissCheck() {}

    static void run(Context c, JSONObject a, Runnable done) {
        long firedAt = System.currentTimeMillis();
        locate(c, loc -> {
            // بين 50 و100 م من مسجد: قد تكون في بيت قريب منه لا فيه، أو في المسجد وقراءة المبنى خاطئة.
            // نتتبّع الموقع نصف دقيقة متصلة، ثم نعدّك في المسجد فقط إن كنت على 50 م أو أقل
            if (loc != null && !(loc.hasAccuracy() && loc.getAccuracy() > MAX_ACC)) {
                float nd = nearest(a, loc);
                if (nd > IN_MOSQUE_STRICT_M && nd <= IN_MOSQUE_M) {
                    Locator.getPrecise(c, 30_000L, 15f, (p, ps) -> {
                        try {
                            // القراءة المتصلة فقط إن كانت دقتها معقولة (داخل البيت قد تأتي قراءة أبراج خطؤها كيلومترات)،
                            // وإلا آخر قراءة جيدة لمحرك الصامت في الدقائق الثلاث الأخيرة، أيهما أدق
                            Location use = p != null && !(p.hasAccuracy() && p.getAccuracy() > MAX_ACC) ? p : null;
                            Location saved = recentGood(c);
                            if (saved != null && (use == null || saved.getAccuracy() < use.getAccuracy())) use = saved;
                            if (use != null) decide(c, a, use, firedAt, IN_MOSQUE_STRICT_M);
                            else decide(c, a, loc, firedAt, IN_MOSQUE_M);
                        } catch (Exception e) {
                            log(c, "error", a.optString("prayer"), -1, "");
                        } finally {
                            done.run();
                        }
                    });
                    return;
                }
            }
            try {
                if (loc != null && !(loc.hasAccuracy() && loc.getAccuracy() > MAX_ACC)) decide(c, a, loc, firedAt, IN_MOSQUE_M);
                else log(c, loc == null ? "noloc" : "weak", a.optString("prayer"), loc == null ? -1 : Math.round(loc.getAccuracy()), "");
            } catch (Exception e) {
                log(c, "error", a.optString("prayer"), -1, "");
            } finally {
                done.run();
            }
        });
    }

    private static final float IN_MOSQUE_STRICT_M = 50f;
    private static volatile float lastAcc = -1;

    /** آخر موقع حفظه محرك الصامت: إن كان عمره 3 دقائق أو أقل ودقته 50 م أو أفضل. */
    private static Location recentGood(Context c) {
        try {
            JSONObject j = SilentMode.lastPos(c);
            if (!j.has("at") || System.currentTimeMillis() - j.optLong("at") > 3 * 60_000L || j.optInt("acc", 9999) > 50) return null;
            Location l = new Location("saved");
            l.setLatitude(j.optDouble("lat"));
            l.setLongitude(j.optDouble("lng"));
            l.setAccuracy(j.optInt("acc"));
            return l;
        } catch (Exception e) {
            return null;
        }
    }

    private static float nearest(JSONObject a, Location here) {
        JSONArray g = a.optJSONArray("g");
        float best = Float.MAX_VALUE;
        if (g == null) return best;
        float[] d = new float[1];
        for (int i = 0; i < g.length(); i++) {
            JSONArray p = g.optJSONArray(i);
            if (p == null) continue;
            Location.distanceBetween(here.getLatitude(), here.getLongitude(), p.optDouble(0), p.optDouble(1), d);
            if (d[0] < best) best = d[0];
        }
        return best;
    }

    private static void decide(Context c, JSONObject a, Location here, long firedAt, float inM) throws Exception {
        lastAcc = here.hasAccuracy() ? here.getAccuracy() : -1;
        JSONArray g = a.optJSONArray("g"), groups = a.optJSONArray("groups");
        if (g == null || groups == null) return;
        float[] d = new float[1];
        // أقرب مسجد إليك: إن كنت فيه (أقل من 100 م) فأنت تصلّي، فلا إشعار
        int near = -1; float nearD = Float.MAX_VALUE;
        for (int i = 0; i < g.length(); i++) {
            JSONArray p = g.optJSONArray(i);
            if (p == null) continue;
            Location.distanceBetween(here.getLatitude(), here.getLongitude(), p.optDouble(0), p.optDouble(1), d);
            if (d[0] < nearD) { nearD = d[0]; near = i; }
        }
        String pr = a.optString("prayer");
        if (near < 0 || nearD <= inM) { log(c, "inMosque", pr, Math.round(nearD), ""); return; }
        if (nearD > MAX_KM * 1000) { log(c, "far", pr, Math.round(nearD), ""); return; }
        // الصلاة التي فاتتك: صلاة أقرب مسجد إليك (إن لم تكن إقامته الآن فلا شيء)
        JSONArray cands = null;
        for (int i = 0; i < groups.length(); i++) {
            JSONObject gr = groups.optJSONObject(i);
            if (gr != null && gr.optInt("o", -2) == near) { cands = gr.optJSONArray("c"); break; }
        }
        if (cands == null) { log(c, "notNow", pr, Math.round(nearD), ""); return; }
        long sched = scheduledAt(a, firedAt);
        int late = (int) Math.max(0, (firedAt - sched) / 60000);
        JSONArray best = null; float bestD = Float.MAX_VALUE; int bestLeft = 0;
        for (int i = 0; i < cands.length(); i++) {
            JSONArray m = cands.optJSONArray(i);
            if (m == null) continue;
            Location.distanceBetween(here.getLatitude(), here.getLongitude(), m.optDouble(1), m.optDouble(2), d);
            int left = m.optInt(3) - late;
            if (d[0] > MAX_KM * 1000 || left < MIN_LEFT || walkMin(d[0]) > left) continue;
            if (d[0] < bestD) { bestD = d[0]; best = m; bestLeft = left; }
        }
        if (best == null) { log(c, "none", pr, Math.round(nearD), ""); return; }
        notify(c, a.optString("prayer"), best, bestD, bestLeft, sched + best.optInt(3) * 60_000L);
        log(c, "sent", pr, Math.round(bestD), best.optString(0));
    }

    /** وقت المشي بالدقائق: الطريق أطول من الخط المستقيم بنحو 30%، والسرعة 5 كم/س. */
    private static int walkMin(float meters) {
        return (int) Math.ceil(meters * 1.3 / 5000 * 60);
    }

    /** موعد الفحص كما جُدول (قد يصل متأخراً قليلاً). */
    private static long scheduledAt(JSONObject a, long now) {
        Calendar cal = Calendar.getInstance();
        cal.setTimeInMillis(now);
        cal.set(Calendar.HOUR_OF_DAY, a.optInt("hour"));
        cal.set(Calendar.MINUTE, a.optInt("minute"));
        cal.set(Calendar.SECOND, 0);
        cal.set(Calendar.MILLISECOND, 0);
        long t = cal.getTimeInMillis();
        if (t > now + 60_000L) t -= 86_400_000L;
        return t;
    }

    private static void notify(Context c, String prayer, JSONArray m, float dist, int left, long iqamaAt) {
        if (Build.VERSION.SDK_INT >= 33 && ContextCompat.checkSelfPermission(c, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) return;
        NotificationManager nm = c.getSystemService(NotificationManager.class);
        if (nm != null && Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && nm.getNotificationChannel(CH) == null) {
            nm.createNotificationChannel(new NotificationChannel(CH, "فاتتك الجماعة؟", NotificationManager.IMPORTANCE_HIGH));
        }
        String dest = m.optDouble(1) + "," + m.optDouble(2);
        Intent go = new Intent(Intent.ACTION_VIEW, Uri.parse("https://www.google.com/maps/dir/?api=1&travelmode=walking&destination=" + dest))
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        int flags = PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE;
        PendingIntent pi = PendingIntent.getActivity(c, NOTIF_ID, go, flags);
        Calendar at = Calendar.getInstance();
        at.setTimeInMillis(iqamaAt);
        int h = at.get(Calendar.HOUR_OF_DAY), mi = at.get(Calendar.MINUTE);
        String time = ((h % 12 == 0) ? 12 : h % 12) + ":" + (mi < 10 ? "0" : "") + mi + (h < 12 ? " ص" : " م");
        String distTxt = dist < 1000 ? Math.round(dist / 10f) * 10 + " م" : String.format(java.util.Locale.US, "%.1f كم", dist / 1000f);
        String body = m.optString(0) + " يقيم " + time + " · بعد " + left + " دقيقة · " + distTxt;
        NotificationCompat.Builder b = new NotificationCompat.Builder(c, CH)
            .setSmallIcon(R.drawable.ic_stat_iqama)
            .setContentTitle("🕐 فاتتك جماعة " + prayer + "؟")
            .setContentText(body)
            .setStyle(new NotificationCompat.BigTextStyle().bigText(body))
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setCategory(NotificationCompat.CATEGORY_REMINDER)
            .setContentIntent(pi)
            .addAction(0, "الطريق", pi)
            .setAutoCancel(true)
            .setTimeoutAfter(Math.max(60_000L, left * 60_000L));
        try {
            NotificationManagerCompat.from(c).notify(NOTIF_ID, b.build());
        } catch (SecurityException ignored) {
        }
    }

    // ---------- الموقع: GPS والشبكة والمدمج معاً، ونأخذ الأدق خلال 15 ثانية ----------
    interface Got { void on(Location l); }

    private static void locate(Context c, Got cb) {
        if (!LocationCheck.allowed(c)) { cb.on(null); return; }
        Locator.get(c, WAIT_MS, GOOD_ACC, MAX_AGE_MS, (l, src) -> cb.on(l));
    }

    /** آخر نتيجة (للتشخيص): sent، none، inMosque، far، notNow، noloc، weak، error؛ dist: بعد أقرب مسجد (أو المرسَل إليه، أو دقة الموقع). */
    private static void log(Context c, String outcome, String prayer, int dist, String mosque) {
        try {
            JSONObject r = new JSONObject();
            r.put("outcome", outcome);
            r.put("at", System.currentTimeMillis());
            r.put("prayer", prayer);
            r.put("dist", dist);
            r.put("mosque", mosque);
            if (lastAcc >= 0) r.put("acc", Math.round(lastAcc));
            lastAcc = -1;
            c.getSharedPreferences("iqama_miss", Context.MODE_PRIVATE).edit().putString("last", r.toString()).apply();
        } catch (Exception ignored) {
        }
    }

    static JSONObject lastLog(Context c) {
        try {
            return new JSONObject(c.getSharedPreferences("iqama_miss", Context.MODE_PRIVATE).getString("last", "{}"));
        } catch (Exception e) {
            return new JSONObject();
        }
    }
}
