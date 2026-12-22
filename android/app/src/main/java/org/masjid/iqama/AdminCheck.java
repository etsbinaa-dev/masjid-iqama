package org.masjid.iqama;

import android.Manifest;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.os.Build;
import androidx.core.app.NotificationCompat;
import androidx.core.app.NotificationManagerCompat;
import androidx.core.content.ContextCompat;
import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import org.json.JSONObject;

/**
 * للمشرف: فحص واحد كل مساء (9:00 م) لعدد اقتراحات المساجد المنتظرة، وإشعار إن وُجد اقتراح.
 * يستدعي في القاعدة دالة pending_submissions_count التي ترجع رقماً فقط، بالمفتاح العام للتطبيق.
 */
final class AdminCheck {
    private static final String PREFS = "admin_check";
    private static final String CH = "iqama_admin";
    static final int ALARM_ID = 3990;
    private static final int NOTIF_ID = 3991;
    static final int HOUR = 21, MINUTE = 0;

    private AdminCheck() {}

    private static JSONObject alarm() throws Exception {
        JSONObject a = new JSONObject();
        a.put("id", ALARM_ID);
        a.put("adminCheck", true);
        a.put("repeat", true);
        a.put("hour", HOUR);
        a.put("minute", MINUTE);
        a.put("weekday", 0);
        return a;
    }

    /** يشغّل الفحص المسائي أو يوقفه (عند تسجيل دخول المشرف أو خروجه). */
    static void configure(Context c, boolean on, String url, String key) {
        SharedPreferences sp = c.getSharedPreferences(PREFS, 0);
        if (on && url != null && key != null && url.startsWith("https://")) {
            sp.edit().putBoolean("on", true).putString("url", url).putString("key", key).apply();
            try { IqamaAlarms.scheduleNext(c, alarm()); } catch (Exception ignored) {}
        } else {
            sp.edit().clear().apply();
            IqamaAlarms.cancelAlarm(c, ALARM_ID);
        }
    }

    /** بعد إعادة تشغيل الجوال. */
    static void onBoot(Context c) {
        if (!c.getSharedPreferences(PREFS, 0).getBoolean("on", false)) return;
        try { IqamaAlarms.scheduleNext(c, alarm()); } catch (Exception ignored) {}
    }

    static void run(Context c, Runnable done) {
        SharedPreferences sp = c.getSharedPreferences(PREFS, 0);
        if (!sp.getBoolean("on", false)) {
            IqamaAlarms.cancelAlarm(c, ALARM_ID);
            done.run();
            return;
        }
        String url = sp.getString("url", ""), key = sp.getString("key", "");
        new Thread(() -> {
            try {
                int n = fetchCount(url, key);
                sp.edit().putLong("lastAt", System.currentTimeMillis()).putInt("lastN", n).apply();
                if (n > 0) notify(c, n);
            } catch (Exception e) {
                sp.edit().putLong("lastAt", System.currentTimeMillis()).putInt("lastN", -1).apply();
            } finally {
                done.run();
            }
        }).start();
    }

    private static int fetchCount(String base, String key) throws Exception {
        HttpURLConnection h = (HttpURLConnection) new URL(base + "/rest/v1/rpc/pending_submissions_count").openConnection();
        try {
            h.setRequestMethod("POST");
            h.setConnectTimeout(15000);
            h.setReadTimeout(15000);
            h.setRequestProperty("apikey", key);
            h.setRequestProperty("Authorization", "Bearer " + key);
            h.setRequestProperty("Content-Type", "application/json");
            h.setDoOutput(true);
            try (OutputStream o = h.getOutputStream()) { o.write("{}".getBytes("UTF-8")); }
            if (h.getResponseCode() != 200) throw new Exception("http " + h.getResponseCode());
            StringBuilder sb = new StringBuilder();
            try (BufferedReader r = new BufferedReader(new InputStreamReader(h.getInputStream(), "UTF-8"))) {
                String line;
                while ((line = r.readLine()) != null) sb.append(line);
            }
            return Integer.parseInt(sb.toString().trim());
        } finally {
            h.disconnect();
        }
    }

    private static void notify(Context c, int n) {
        if (Build.VERSION.SDK_INT >= 33 && ContextCompat.checkSelfPermission(c, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) return;
        NotificationManager nm = c.getSystemService(NotificationManager.class);
        if (nm != null && Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && nm.getNotificationChannel(CH) == null) {
            nm.createNotificationChannel(new NotificationChannel(CH, "اقتراحات المساجد (المشرف)", NotificationManager.IMPORTANCE_DEFAULT));
        }
        Intent open = c.getPackageManager().getLaunchIntentForPackage(c.getPackageName());
        if (open == null) return;
        open.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_SINGLE_TOP);
        PendingIntent pi = PendingIntent.getActivity(c, NOTIF_ID, open, PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
        String title = n == 1 ? "📥 اقتراح جديد ينتظر الاعتماد" : n == 2 ? "📥 اقتراحان جديدان ينتظران الاعتماد" : "📥 " + n + " اقتراحات جديدة تنتظر الاعتماد";
        NotificationCompat.Builder b = new NotificationCompat.Builder(c, CH)
            .setSmallIcon(R.drawable.ic_stat_iqama)
            .setContentTitle(title)
            .setContentText("افتح التطبيق واضغط شريط الاقتراحات")
            .setPriority(NotificationCompat.PRIORITY_DEFAULT)
            .setContentIntent(pi)
            .setAutoCancel(true);
        try {
            NotificationManagerCompat.from(c).notify(NOTIF_ID, b.build());
        } catch (SecurityException ignored) {
        }
    }
}
