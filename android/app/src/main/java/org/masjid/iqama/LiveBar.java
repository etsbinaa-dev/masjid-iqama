package org.masjid.iqama;

import android.app.AlarmManager;
import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.os.Build;
import android.os.Bundle;
import java.util.Calendar;
import org.json.JSONArray;
import org.json.JSONObject;

/**
 * «الشريط الحي»: إشعار حيّ (Live Update في أندرويد 16+) تعرضه سامسونج في الشريط أسفل شاشة القفل.
 * قبل الإقامة بنصف ساعة: الصلاة والمسجد وعدّ تنازلي حتى الإقامة. وأثناء الصامت: «صامت في المسجد» حتى رجوع الصوت.
 * وفي غير ذلك لا شيء. في الأندرويد الأقدم يبقى إشعاراً ثابتاً عادياً فيه العدّ.
 */
public class LiveBar extends BroadcastReceiver {
    private static final String CH = "iqama_live";
    private static final int NOTIF_ID = 3970;
    private static final long BEFORE_MS = 30 * 60_000L;
    private static final String ACTION = "org.masjid.iqama.LIVE_BAR";

    @Override
    public void onReceive(Context c, Intent i) {
        update(c);
    }

    static void update(Context c) {
        try {
            NotificationManager nm = (NotificationManager) c.getSystemService(Context.NOTIFICATION_SERVICE);
            if (nm == null) return;
            long now = System.currentTimeMillis();
            JSONObject main = PrayerWidget.load(c, "main");
            JSONObject st = main == null ? null : main.optJSONObject("style");
            if (st == null || !st.optBoolean("live", false)) { nm.cancel(NOTIF_ID); cancelAlarm(c); return; }

            // الصامت في المسجد الآن؟
            SharedPreferences sp = c.getSharedPreferences("iqama_silent", Context.MODE_PRIVATE);
            long until = sp.getLong("until", 0);
            if (sp.contains("before") && until > now) {
                post(c, nm, "🔕 صامت في المسجد", "يرجع الصوت " + PrayerWidget.fmt12(PrayerWidget.hhmmOf(until)), until, "🔕", now, null);
                arm(c, until + 30_000L);
                return;
            }

            // الإقامة القادمة (من بيانات الودجت: المسجد المختار أو مسجد الخلفية)
            JSONObject w = PrayerWidget.pickOf(c, main);
            String name = null, mosque = w == null ? "" : w.optString("name");
            long at = -1;
            JSONObject days = w == null ? null : w.optJSONObject("days");
            for (int k = 0; k < 2 && at < 0 && days != null; k++) {
                Calendar day = Calendar.getInstance();
                day.setTimeInMillis(now);
                day.add(Calendar.DAY_OF_YEAR, k);
                JSONArray list = days.optJSONArray(PrayerWidget.key(day));
                if (list == null) continue;
                for (int i = 0; i < list.length(); i++) {
                    JSONArray p = list.optJSONArray(i);
                    if (p == null) continue;
                    long t = PrayerWidget.at(day, p.optString(1));
                    if (t > now) { at = t; name = p.optString(0); break; }
                }
            }
            if (at < 0) { nm.cancel(NOTIF_ID); arm(c, now + 3_600_000L); return; }
            if (at - now <= BEFORE_MS) {
                String hm = PrayerWidget.fmt12(PrayerWidget.hhmmOf(at));
                String title = mosque.isEmpty() ? name : name + " · " + mosque;
                post(c, nm, title, "الإقامة " + hm, at, hm.replaceAll("\\s*[صم]$", ""), now, nameIcon(c, name));
                arm(c, at + 1_000L);
            } else {
                nm.cancel(NOTIF_ID);
                arm(c, at - BEFORE_MS);
            }
        } catch (Exception ignored) {
        }
    }

    /** اسم الصلاة بخط أميري الذهبي على خلفية داكنة مستديرة: صورة كبيرة للإشعار (الشريط نفسه بخط الجوال، لا يقبل خطاً خاصاً). */
    private static android.graphics.Bitmap nameIcon(Context c, String name) {
        try {
            if (name == null || name.isEmpty()) return null;
            android.graphics.Typeface tf = androidx.core.content.res.ResourcesCompat.getFont(c, R.font.amiri_bold);
            int S = 256;
            android.graphics.Bitmap b = android.graphics.Bitmap.createBitmap(S, S, android.graphics.Bitmap.Config.ARGB_8888);
            android.graphics.Canvas cv = new android.graphics.Canvas(b);
            android.graphics.Paint bg = new android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG);
            bg.setColor(0xFF0E2036);
            cv.drawCircle(S / 2f, S / 2f, S / 2f, bg);
            android.graphics.Paint p = new android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG);
            p.setTypeface(tf);
            p.setColor(0xFFE0BB63);
            p.setTextAlign(android.graphics.Paint.Align.CENTER);
            float size = 110f;
            p.setTextSize(size);
            while (p.measureText(name) > S * 0.74f && size > 40f) { size -= 4f; p.setTextSize(size); }
            android.graphics.Rect r = new android.graphics.Rect();
            p.getTextBounds(name, 0, name.length(), r);
            cv.drawText(name, S / 2f, S / 2f - r.exactCenterY(), p);
            return b;
        } catch (Exception e) {
            return null;
        }
    }

    private static void post(Context c, NotificationManager nm, String title, String text, long target, String chip, long now, android.graphics.Bitmap icon) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && nm.getNotificationChannel(CH) == null) {
            NotificationChannel ch = new NotificationChannel(CH, "الصلاة القادمة (الشريط الحي)", NotificationManager.IMPORTANCE_DEFAULT);
            ch.setDescription("العدّ حتى الإقامة في شاشة القفل، وحالة الصامت في المسجد");
            ch.setSound(null, null);
            ch.enableVibration(false);
            ch.setShowBadge(false);
            nm.createNotificationChannel(ch);
        }
        Notification.Builder b = Build.VERSION.SDK_INT >= Build.VERSION_CODES.O ? new Notification.Builder(c, CH) : new Notification.Builder(c);
        b.setSmallIcon(R.drawable.ic_stat_iqama)
            .setContentTitle(title)
            .setContentText(text)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setShowWhen(true)
            .setWhen(target)
            .setUsesChronometer(true)
            .setCategory(Notification.CATEGORY_REMINDER)
            .setVisibility(Notification.VISIBILITY_PUBLIC)
            .setContentIntent(PrayerWidget.openAppOf(c, 21));
        if (icon != null) b.setLargeIcon(icon);
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) b.setChronometerCountDown(true);
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) b.setTimeoutAfter(Math.max(60_000L, target - now + 60_000L));
        // طلب العرض «حيّاً» في الشريط (أندرويد 16+، ويلزمه بناء التطبيق على مستوى 36)
        Bundle x = new Bundle();
        x.putBoolean("android.requestPromotedOngoing", true);   // = Notification.EXTRA_REQUEST_PROMOTED_ONGOING
        b.addExtras(x);
        if (Build.VERSION.SDK_INT >= 36) b.setShortCriticalText(chip);
        else { Bundle y = new Bundle(); y.putString("android.shortCriticalText", chip); b.addExtras(y); }
        nm.notify(NOTIF_ID, b.build());
    }

    /** تجربة فورية: إشعار حيّ بعدّ دقيقتين، يختفي وحده بعدهما. */
    static void test(Context c) {
        NotificationManager nm = (NotificationManager) c.getSystemService(Context.NOTIFICATION_SERVICE);
        if (nm == null) return;
        long now = System.currentTimeMillis(), at = now + 2 * 60_000L;
        String hm = PrayerWidget.fmt12(PrayerWidget.hhmmOf(at));
        post(c, nm, "تجربة الشريط الحي", "الإقامة " + hm, at, hm.replaceAll("\\s*[صم]$", ""), now, nameIcon(c, "العشاء"));
    }

    /** للتقرير: هل يسمح الجوال بالإشعارات الحية؟ وهل الإشعار الظاهر الآن قُبل حيّاً؟ */
    static JSONObject status(Context c) {
        JSONObject r = new JSONObject();
        try {
            NotificationManager nm = (NotificationManager) c.getSystemService(Context.NOTIFICATION_SERVICE);
            r.put("sdk", Build.VERSION.SDK_INT);
            r.put("target", c.getApplicationInfo().targetSdkVersion);
            if (nm == null) return r;
            try { r.put("canPromote", (boolean) NotificationManager.class.getMethod("canPostPromotedNotifications").invoke(nm)); }
            catch (Exception e) { r.put("canPromote", "n/a"); }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                NotificationChannel ch = nm.getNotificationChannel(CH);
                r.put("channel", ch == null ? "none" : String.valueOf(ch.getImportance()));
            }
            int flag = -1;
            try { flag = Notification.class.getField("FLAG_PROMOTED_ONGOING").getInt(null); } catch (Exception ignored) {}
            r.put("shown", false);
            for (android.service.notification.StatusBarNotification sb : nm.getActiveNotifications()) {
                if (sb.getId() != NOTIF_ID) continue;
                Notification n = sb.getNotification();
                r.put("shown", true);
                r.put("promoted", flag == -1 ? "n/a" : String.valueOf((n.flags & flag) != 0));
                try { r.put("promotable", (boolean) Notification.class.getMethod("hasPromotableCharacteristics").invoke(n)); }
                catch (Exception e) { r.put("promotable", "n/a"); }
                r.put("title", String.valueOf(n.extras.getCharSequence(Notification.EXTRA_TITLE)));
            }
        } catch (Exception e) {
            try { r.put("error", String.valueOf(e.getMessage())); } catch (Exception ignored) {}
        }
        return r;
    }

    private static PendingIntent alarmIntent(Context c) {
        Intent i = new Intent(c, LiveBar.class).setAction(ACTION);
        return PendingIntent.getBroadcast(c, 7720, i, PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
    }

    private static void arm(Context c, long at) {
        AlarmManager am = (AlarmManager) c.getSystemService(Context.ALARM_SERVICE);
        if (am == null) return;
        try {
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S || am.canScheduleExactAlarms()) am.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, alarmIntent(c));
            else am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, alarmIntent(c));
        } catch (Exception ignored) {}
    }

    private static void cancelAlarm(Context c) {
        AlarmManager am = (AlarmManager) c.getSystemService(Context.ALARM_SERVICE);
        if (am != null) try { am.cancel(alarmIntent(c)); } catch (Exception ignored) {}
    }
}
