package org.masjid.iqama;

import android.app.AlarmManager;
import android.app.PendingIntent;
import android.appwidget.AppWidgetManager;
import android.appwidget.AppWidgetProvider;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.widget.RemoteViews;
import java.util.Calendar;
import java.util.Locale;
import org.json.JSONArray;
import org.json.JSONObject;

/**
 * الودجت على الشاشة الرئيسية للجوال: اسم المسجد، والصلاة القادمة ووقت إقامتها، وباقي أوقات اليوم.
 * البيانات: {name, days: {"2026-12-08": [["الفجر","06:15",0], ...]}} لثمانية أيام.
 * - main: يرسلها التطبيق عند فتحه (المسجد المعروض).
 * - bg: يحفظها فحص الموقع والتطبيق مغلق حين يختار مسجداً آخر؛ نعرضها إن كانت أحدث.
 * يتحدّث بعد كل إقامة بمنبّه غير موقظ (لا يستهلك البطارية)، وكل 30 دقيقة من النظام احتياطاً.
 */
public class PrayerWidget extends AppWidgetProvider {

    static final String ACTION_TICK = "org.masjid.iqama.WIDGET_TICK";
    private static final String PREFS = "iqama_widget";

    @Override
    public void onUpdate(Context c, AppWidgetManager m, int[] ids) {
        refresh(c);
    }

    @Override
    public void onReceive(Context c, Intent i) {
        super.onReceive(c, i);
        if (ACTION_TICK.equals(i.getAction())) refresh(c);
    }

    @Override
    public void onDisabled(Context c) {
        AlarmManager am = (AlarmManager) c.getSystemService(Context.ALARM_SERVICE);
        if (am != null) am.cancel(tickIntent(c));
    }

    static void setMain(Context c, JSONObject w) {
        prefs(c).edit().putString("main", w.toString()).putLong("mainAt", System.currentTimeMillis()).apply();
        refresh(c);
    }

    static void setBg(Context c, JSONObject w) {
        if (w == null) return;
        prefs(c).edit().putString("bg", w.toString()).putLong("bgAt", System.currentTimeMillis()).apply();
        refresh(c);
    }

    static void refresh(Context c) {
        try {
            AppWidgetManager m = AppWidgetManager.getInstance(c);
            int[] ids = m.getAppWidgetIds(new ComponentName(c, PrayerWidget.class));
            if (ids == null || ids.length == 0) return;
            long now = System.currentTimeMillis();
            JSONObject w = pick(c);
            RemoteViews v = new RemoteViews(c.getPackageName(), R.layout.prayer_widget);
            long nextAt = -1;
            JSONArray today = null, next = null;
            boolean tomorrow = false;
            if (w != null) {
                JSONObject days = w.optJSONObject("days");
                for (int k = 0; k < 2 && next == null && days != null; k++) {
                    Calendar day = Calendar.getInstance();
                    day.setTimeInMillis(now);
                    day.add(Calendar.DAY_OF_YEAR, k);
                    JSONArray list = days.optJSONArray(key(day));
                    if (list == null) continue;
                    for (int i = 0; i < list.length(); i++) {
                        JSONArray p = list.optJSONArray(i);
                        if (p == null) continue;
                        long at = at(day, p.optString(1));
                        if (at > now) { next = p; nextAt = at; today = list; tomorrow = k == 1; break; }
                    }
                }
            }
            if (next == null) {
                v.setTextViewText(R.id.w_mosque, "أوقات الإقامة");
                v.setTextViewText(R.id.w_prayer, "افتح التطبيق");
                v.setTextViewText(R.id.w_time, "");
                v.setTextViewText(R.id.w_others, "لتحديث الأوقات");
            } else {
                String ap = next.optInt(2, 0) == 1 ? "~" : "";
                v.setTextViewText(R.id.w_mosque, "🕌 " + w.optString("name"));
                v.setTextViewText(R.id.w_prayer, next.optString(0) + (tomorrow ? " (غداً)" : "") + " · الإقامة");
                v.setTextViewText(R.id.w_time, ap + fmt12(next.optString(1)));
                StringBuilder sb = new StringBuilder();
                for (int i = 0; i < today.length(); i++) {
                    JSONArray p = today.optJSONArray(i);
                    if (p == null || p == next) continue;
                    if (sb.length() > 0) sb.append(" · ");
                    sb.append(p.optString(0)).append(' ').append(p.optInt(2, 0) == 1 ? "~" : "").append(fmt12(p.optString(1)));
                }
                v.setTextViewText(R.id.w_others, sb.toString());
            }
            Intent open = new Intent(c, MainActivity.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            v.setOnClickPendingIntent(R.id.w_root, PendingIntent.getActivity(c, 0, open,
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE));
            m.updateAppWidget(ids, v);
            // التحديث القادم: بعد الإقامة القادمة بدقيقة (أو بعد ساعة إن لم توجد بيانات)
            AlarmManager am = (AlarmManager) c.getSystemService(Context.ALARM_SERVICE);
            if (am != null) am.set(AlarmManager.RTC, nextAt > 0 ? nextAt + 60_000L : now + 3_600_000L, tickIntent(c));
        } catch (Exception ignored) {
        }
    }

    /** بيانات المسجد الذي اختاره فحص الخلفية إن كانت أحدث من آخر فتح للتطبيق، وإلا بيانات التطبيق. */
    private static JSONObject pick(Context c) {
        SharedPreferences sp = prefs(c);
        String key = sp.getLong("bgAt", 0) > sp.getLong("mainAt", 0) ? "bg" : "main";
        try {
            String s = sp.getString(key, null);
            if (s == null) s = sp.getString("main", null);
            return s == null ? null : new JSONObject(s);
        } catch (Exception e) {
            return null;
        }
    }

    private static String key(Calendar d) {
        return String.format(Locale.US, "%04d-%02d-%02d", d.get(Calendar.YEAR), d.get(Calendar.MONTH) + 1, d.get(Calendar.DAY_OF_MONTH));
    }

    private static long at(Calendar day, String hhmm) {
        try {
            String[] t = hhmm.split(":");
            Calendar cal = (Calendar) day.clone();
            cal.set(Calendar.HOUR_OF_DAY, Integer.parseInt(t[0]));
            cal.set(Calendar.MINUTE, Integer.parseInt(t[1]));
            cal.set(Calendar.SECOND, 0);
            cal.set(Calendar.MILLISECOND, 0);
            return cal.getTimeInMillis();
        } catch (Exception e) {
            return -1;
        }
    }

    private static String fmt12(String hhmm) {
        try {
            String[] t = hhmm.split(":");
            int h = Integer.parseInt(t[0]);
            String s = h < 12 ? "ص" : "م";
            h = h % 12 == 0 ? 12 : h % 12;
            return h + ":" + t[1] + " " + s;
        } catch (Exception e) {
            return hhmm;
        }
    }

    private static PendingIntent tickIntent(Context c) {
        Intent i = new Intent(c, PrayerWidget.class).setAction(ACTION_TICK);
        return PendingIntent.getBroadcast(c, 7700, i, PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
    }

    private static SharedPreferences prefs(Context c) {
        return c.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
    }
}
