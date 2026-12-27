package org.masjid.iqama;

import android.app.AlarmManager;
import android.app.PendingIntent;
import android.appwidget.AppWidgetManager;
import android.appwidget.AppWidgetProvider;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.os.Build;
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
    static final String EXTRA_ACTION = "widgetAction";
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

    static final int[] BG = { R.drawable.widget_bg_0, R.drawable.widget_bg_1, R.drawable.widget_bg_2, R.drawable.widget_bg_3, R.drawable.widget_bg_4 };
    static final String[] DAYS = { "الأحد", "الاثنين", "الثلاثاء", "الأربعاء", "الخميس", "الجمعة", "السبت" };
    private static android.graphics.Typeface amiri;

    /** اسم اليوم مرسوماً بخط أميري الذهبي. */
    static final String[] MONTHS = { "يناير", "فبراير", "مارس", "أبريل", "مايو", "يونيو", "يوليو", "أغسطس", "سبتمبر", "أكتوبر", "نوفمبر", "ديسمبر" };
    private static final float[] HN_ALPHA = { 0f, 0.16f, 0.25f, 0.35f };
    private static String hbKey;
    private static android.graphics.Bitmap hbImg;

    /** رقم اليوم الهجري كبيراً بخط أميري واسم الشهر فوقه، أبيض شفاف بحجم الودجت. النص مثل «28 جمادى الآخرة 1448 هـ». */
    private static android.graphics.Bitmap hijriBitmap(Context c, AppWidgetManager m, int id, String hijri, float a) {
        try {
            String day = null; StringBuilder mon = new StringBuilder();
            for (String t : hijri.replaceAll("[\\u200e\\u200f\\u061c]", "").trim().split("\\s+")) {
                if (t.matches("\\d{1,2}") && day == null) day = t;
                else if (t.matches("\\d{3,}") || t.equals("هـ")) continue;
                else { if (mon.length() > 0) mon.append(' '); mon.append(t); }
            }
            if (day == null) return null;
            android.os.Bundle o = m.getAppWidgetOptions(id);
            int wdp = o.getInt(AppWidgetManager.OPTION_APPWIDGET_MIN_WIDTH, 0), hdp = o.getInt(AppWidgetManager.OPTION_APPWIDGET_MAX_HEIGHT, 0);
            if (wdp <= 0 || hdp <= 0) { wdp = 320; hdp = 170; }
            String key = day + "|" + mon + "|" + wdp + "|" + hdp + "|" + a;
            if (key.equals(hbKey) && hbImg != null) return hbImg;
            if (amiri == null) amiri = androidx.core.content.res.ResourcesCompat.getFont(c, R.font.amiri_bold);
            float d = Math.min(2f, c.getResources().getDisplayMetrics().density);
            int W = Math.max(1, (int) (wdp * d)), H = Math.max(1, (int) (hdp * d));
            android.graphics.Bitmap b = android.graphics.Bitmap.createBitmap(W, H, android.graphics.Bitmap.Config.ARGB_8888);
            android.graphics.Canvas cv = new android.graphics.Canvas(b);
            android.graphics.Paint p = new android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG);
            p.setTypeface(amiri);
            p.setTextAlign(android.graphics.Paint.Align.CENTER);
            android.graphics.Rect r = new android.graphics.Rect();
            // الرقم: ارتفاعه 92% من الودجت، في الوسط
            p.setTextSize(100);
            p.getTextBounds(day, 0, day.length(), r);
            p.setTextSize(100 * Math.min(H * 0.92f / Math.max(1, r.height()), W * 0.8f / Math.max(1, r.width())));
            p.getTextBounds(day, 0, day.length(), r);
            p.setColor(android.graphics.Color.argb((int) (255 * a), 255, 255, 255));
            cv.drawText(day, W / 2f, H / 2f - r.exactCenterY(), p);
            // اسم الشهر: أوضح قليلاً، يعبر وسط الرقم، وعرضه لا يتجاوز 90%
            String ms = mon.toString();
            if (!ms.isEmpty()) {
                p.setTextSize(100);
                p.getTextBounds(ms, 0, ms.length(), r);
                p.setTextSize(100 * Math.min(H * 0.30f / Math.max(1, r.height()), W * 0.9f / Math.max(1, r.width())));
                p.getTextBounds(ms, 0, ms.length(), r);
                p.setColor(android.graphics.Color.argb((int) (255 * Math.min(1f, a * 2.2f)), 255, 255, 255));
                cv.drawText(ms, W / 2f, H * 0.52f - r.exactCenterY(), p);
            }
            hbKey = key; hbImg = b;
            return b;
        } catch (Exception e) {
            return null;
        }
    }

    private static android.graphics.Bitmap dayBitmap(Context c, String text, float k) {
        try {
            if (amiri == null) amiri = androidx.core.content.res.ResourcesCompat.getFont(c, R.font.amiri_bold);
            float dp = c.getResources().getDisplayMetrics().density;
            android.graphics.Paint p = new android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG);
            p.setTypeface(amiri);
            p.setTextSize(26 * k * dp);
            p.setColor(0xFFE0BB63);
            android.graphics.Paint.FontMetrics fm = p.getFontMetrics();
            int w = (int) Math.ceil(p.measureText(text)) + (int) (4 * dp);
            int h = (int) Math.ceil(fm.descent - fm.ascent);
            android.graphics.Bitmap b = android.graphics.Bitmap.createBitmap(Math.max(1, w), Math.max(1, h), android.graphics.Bitmap.Config.ARGB_8888);
            new android.graphics.Canvas(b).drawText(text, 2 * dp, -fm.ascent, p);
            return b;
        } catch (Exception e) {
            return null;
        }
    }

    private static final int[] COL = { R.id.w_c0, R.id.w_c1, R.id.w_c2, R.id.w_c3, R.id.w_c4 };
    private static final int[] COL_N = { R.id.w_n0, R.id.w_n1, R.id.w_n2, R.id.w_n3, R.id.w_n4 };
    private static final int[] COL_T = { R.id.w_t0, R.id.w_t1, R.id.w_t2, R.id.w_t3, R.id.w_t4 };

    static void refresh(Context c) {
        LiveBar.update(c);   // الشريط الحي يُحدَّث مع كل تحديث للودجت (حتى بلا ودجت على الشاشة)
        try {
            AppWidgetManager m = AppWidgetManager.getInstance(c);
            int[] ids = m.getAppWidgetIds(new ComponentName(c, PrayerWidget.class));
            int[] nIds = m.getAppWidgetIds(new ComponentName(c, NextWidget.class));
            int[] sIds = m.getAppWidgetIds(new ComponentName(c, SilentWidget.class));
            int[] aIds = m.getAppWidgetIds(new ComponentName(c, AdhkarWidget.class));
            int[] bIds = m.getAppWidgetIds(new ComponentName(c, ArchWidget.class));
            int[] dIds = m.getAppWidgetIds(new ComponentName(c, DateWidget.class));
            if (ids == null) ids = new int[0];
            if (ids.length + len(nIds) + len(sIds) + len(aIds) + len(bIds) + len(dIds) == 0) return;
            long now = System.currentTimeMillis();
            JSONObject main = load(c, "main"), w = pick(c, main);
            long nextAt = -1;
            JSONArray dayList = null, next = null;
            int nextIdx = -1;
            String dayKey = null;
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
                        if (at > now) {
                            next = p; nextIdx = i; nextAt = at; dayList = list; dayKey = key(day);
                            break;
                        }
                    }
                }
            }
            for (int id : ids) {
                RemoteViews v = new RemoteViews(c.getPackageName(), R.layout.prayer_widget);
                v.setTextViewText(R.id.w_band, band());
                // إعدادات الودجت من التطبيق: الشفافية (0 معتم ... 3) وشريط الزخرفة
                JSONObject st = main == null ? null : main.optJSONObject("style");
                int alpha = st == null ? 0 : Math.max(0, Math.min(4, st.optInt("alpha", 0)));
                v.setInt(R.id.w_root, "setBackgroundResource", BG[alpha]);
                v.setViewVisibility(R.id.w_band, st == null || st.optBoolean("band", true) ? android.view.View.VISIBLE : android.view.View.GONE);
                // اليوم بخط أميري ذهبي (صورة، لأن الودجت لا يقبل خطوطاً خاصة مباشرة)
                Calendar today = Calendar.getInstance();
                today.setTimeInMillis(now);
                // الحجم يتكيّف مع حجم الودجت: يكبر النص كلما كبّرته (المرجع 300×170 dp)
                float k = scale(m, id);
                android.graphics.Bitmap dayImg = dayBitmap(c, DAYS[today.get(Calendar.DAY_OF_WEEK) - 1], k);
                sp(v, R.id.w_date, 14, k);
                sp(v, R.id.w_prayer, 20, k);
                sp(v, R.id.w_left, 15, k);
                sp(v, R.id.w_time, 40, k);
                for (int i = 0; i < 5; i++) { sp(v, COL_N[i], 13, k); sp(v, COL_T[i], 17, k); }
                if (dayImg != null) v.setImageViewBitmap(R.id.w_day, dayImg);
                if (next == null) {
                    v.setTextViewText(R.id.w_date, "");
                    v.setTextViewText(R.id.w_prayer, "افتح التطبيق");
                    v.setTextViewText(R.id.w_left, "لتحديث الأوقات");
                    v.setTextViewText(R.id.w_time, "");
                    v.setViewVisibility(R.id.w_cd, android.view.View.GONE);
                    v.setViewVisibility(R.id.w_bottom, android.view.View.GONE);
                } else {
                    String hijri = main == null ? "" : optPath(main, "hijri", key(today));
                    // رقم اليوم الهجري خلفيةً (0 بلا، 1 هادئ، 2 متوسط، 3 واضح)؛ وحينها سطر التاريخ يعرض الميلادي
                    int hn = st == null ? 2 : Math.max(0, Math.min(3, st.optInt("hnum", 2)));
                    android.graphics.Bitmap hb = hn == 0 ? null : hijriBitmap(c, m, id, hijri, HN_ALPHA[hn]);
                    v.setViewVisibility(R.id.w_hbg, hb == null ? android.view.View.GONE : android.view.View.VISIBLE);
                    if (hb != null) v.setImageViewBitmap(R.id.w_hbg, hb);
                    String dateLine = hb == null ? hijri : today.get(Calendar.DAY_OF_MONTH) + " " + MONTHS[today.get(Calendar.MONTH)] + " " + today.get(Calendar.YEAR);
                    // عدّاد رمضان (في رجب وشعبان) تكتبه الواجهة لكل يوم، فيتحدّث وحده كل يوم
                    String ram = main == null ? "" : optPath(main, "ram", key(today));
                    if (!ram.isEmpty()) {
                        // نحذف السنة الهجرية حتى يتّسع السطر للعدّاد: «14 رجب · 🌙 رمضان بعد 47 يوماً»
                        if (hb == null) dateLine = dateLine.replaceAll("[\\u200e\\u200f\\u061c]", "").replaceAll("\\s*\\d{4}\\s*هـ?\\s*$", "").trim();
                        dateLine = dateLine + " · " + ram;
                    }
                    v.setTextViewText(R.id.w_date, dateLine);
                    // سطر واحد للصلاة والمسجد، والعدّ تحته «الإقامة بعد ...» (يوفّر سطراً فتظهر أوقات الأعمدة كاملة)
                    // بلا «(غداً)»: الأعمدة والعدّ توضّح ذلك؛ والاسم الطويل نحذف «مسجد» من أوله قبل أن يُقطع
                    String mName = w.optString("name"), line = next.optString(0) + " · " + mName;
                    if (line.length() > 21 && mName.startsWith("مسجد ")) line = next.optString(0) + " · " + mName.substring(5);
                    v.setTextViewText(R.id.w_prayer, line);
                    v.setTextViewText(R.id.w_time, (next.optInt(2, 0) == 1 ? "~" : "") + fmt12(next.optString(1)));
                    String adhan = adhanOf(main, dayKey, nextIdx);
                    int mins = (int) Math.ceil((nextAt - now) / 60000.0);
                    // مع الأذان وأكثر من ساعة: صيغة قصيرة (بعد 9 س 24 د) حتى لا ينقطع السطر
                    String left = adhan.isEmpty() || mins < 60 ? arDuration(mins) : shortDuration(mins);
                    // العدّ يتحرك وحده كل ثانية؛ وفي أندرويد قديم (قبل 7) يبقى النص «بعد ...» يتحدّث كل دقيقة
                    sp(v, R.id.w_cd, 14, k);
                    if (countdown(v, R.id.w_cd, nextAt, now)) v.setTextViewText(R.id.w_left, adhan.isEmpty() ? "" : "أذان " + fmt12short(adhan));   // «أذان» أقصر فلا يُقطع الوقت بجانب العدّاد
                    else v.setTextViewText(R.id.w_left, adhan.isEmpty() ? left : left + " · الأذان " + fmt12short(adhan));
                    // الأعمدة: صلوات يوم الصلاة القادمة، والقادمة بإطار ذهبي، وما مضى باهت
                    boolean big = isBig(m, id);
                    v.setViewVisibility(R.id.w_bottom, big ? android.view.View.VISIBLE : android.view.View.GONE);
                    for (int i = 0; i < 5; i++) {
                        JSONArray p = dayList.optJSONArray(i);
                        if (p == null) { v.setViewVisibility(COL[i], android.view.View.GONE); continue; }
                        v.setViewVisibility(COL[i], android.view.View.VISIBLE);
                        v.setTextViewText(COL_N[i], p.optString(0));
                        // بلا «~» في الأعمدة الضيقة (كانت تقطع الوقت: «~6:...»)؛ التقريب يظهر في التطبيق
                        v.setTextViewText(COL_T[i], fmt12short(p.optString(1)));
                        boolean isNext = i == nextIdx, past = i < nextIdx;
                        v.setInt(COL[i], "setBackgroundResource", isNext ? R.drawable.widget_hl : 0);
                        v.setTextColor(COL_N[i], isNext ? 0xFFFFE39A : past ? 0xAAD0D8E4 : 0xFFD0D8E4);
                        v.setTextColor(COL_T[i], isNext ? 0xFFFFE39A : past ? 0xAAFFFFFF : 0xFFFFFFFF);
                    }
                }
                Intent open = new Intent(c, MainActivity.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                v.setOnClickPendingIntent(R.id.w_root, PendingIntent.getActivity(c, 0, open,
                    PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE));
                Intent qibla = new Intent(c, MainActivity.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    .putExtra(EXTRA_ACTION, "qibla");
                v.setOnClickPendingIntent(R.id.w_qibla, PendingIntent.getActivity(c, 1, qibla,
                    PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE));
                m.updateAppWidget(id, v);
            }
            JSONObject st0 = main == null ? null : main.optJSONObject("style");
            int alpha0 = st0 == null ? 0 : Math.max(0, Math.min(4, st0.optInt("alpha", 0)));
            drawNext(c, m, nIds, next, nextAt, now, alpha0);
            drawSilent(c, m, sIds, now, alpha0);
            drawAdhkar(c, m, aIds, w, now, alpha0);
            ArchDraw.draw(c, m, bIds, main, w, now);
            DateDraw.draw(c, m, dIds, main, now, alpha0);
            // التحديث القادم: كل دقيقة للعدّ (منبّه غير موقظ: لا يعمل والشاشة مطفأة)، أو بعد ساعة إن لم توجد بيانات
            long at = nextAt > 0 ? Math.min(nextAt + 1_000L, (now / 60_000L + 1) * 60_000L + 1_000L) : now + 3_600_000L;
            AlarmManager am = (AlarmManager) c.getSystemService(Context.ALARM_SERVICE);
            if (am != null) {
                if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S || am.canScheduleExactAlarms()) am.setExact(AlarmManager.RTC, at, tickIntent(c));
                else am.set(AlarmManager.RTC, at, tickIntent(c));
            }
        } catch (Exception ignored) {
        }
    }

    private static int len(int[] a) {
        return a == null ? 0 : a.length;
    }

    /** عدّ تنازلي يتحرك وحده حتى وقت الإقامة (أندرويد 7 فأحدث). */
    private static boolean countdown(RemoteViews v, int id, long at, long now) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.N || at <= now) {
            v.setViewVisibility(id, android.view.View.GONE);
            return false;
        }
        v.setChronometer(id, android.os.SystemClock.elapsedRealtime() + (at - now), "باقي %s", true);
        v.setChronometerCountDown(id, true);
        v.setViewVisibility(id, android.view.View.VISIBLE);
        return true;
    }

    private static PendingIntent openApp(Context c, int req, String action) {
        Intent i = new Intent(c, MainActivity.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        if (action != null) i.putExtra(EXTRA_ACTION, action);
        return PendingIntent.getActivity(c, req, i, PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
    }

    /** الودجت الصغير: «إقامة المغرب» ووقتها والعدّ. */
    private static void drawNext(Context c, AppWidgetManager m, int[] ids, JSONArray next, long nextAt, long now, int alpha) {
        if (ids == null) return;
        for (int id : ids) {
            RemoteViews v = new RemoteViews(c.getPackageName(), R.layout.next_widget);
            v.setInt(R.id.n_root, "setBackgroundResource", BG[alpha]);
            if (next == null) {
                v.setTextViewText(R.id.n_label, "افتح التطبيق");
                v.setTextViewText(R.id.n_time, "");
                v.setTextViewText(R.id.n_left, "لتحديث الأوقات");
                v.setViewVisibility(R.id.n_cd, android.view.View.GONE);
            } else {
                v.setTextViewText(R.id.n_label, "إقامة " + next.optString(0));
                v.setTextViewText(R.id.n_time, (next.optInt(2, 0) == 1 ? "~" : "") + fmt12(next.optString(1)));
                int mins = (int) Math.ceil((nextAt - now) / 60000.0);
                boolean cd = countdown(v, R.id.n_cd, nextAt, now);
                v.setTextViewText(R.id.n_left, cd ? "" : mins < 60 ? arDuration(mins) : shortDuration(mins));
                v.setViewVisibility(R.id.n_left, cd ? android.view.View.GONE : android.view.View.VISIBLE);
            }
            v.setOnClickPendingIntent(R.id.n_root, openApp(c, 10, null));
            m.updateAppWidget(id, v);
        }
    }

    /** ودجت الصامت: صامت حتى كذا (مع زر الإرجاع)، أو مفعّل والفحص القادم، أو متوقف. */
    private static void drawSilent(Context c, AppWidgetManager m, int[] ids, long now, int alpha) {
        if (ids == null || ids.length == 0) return;
        SharedPreferences sp = c.getSharedPreferences("iqama_silent", Context.MODE_PRIVATE);
        long until = sp.getLong("until", 0);
        boolean on = sp.contains("before") && until > now;
        String state;
        if (on) state = "🔕 صامت حتى " + fmt12(hhmm(until));
        else {
            long nx = IqamaAlarms.nextSilentAt(c, now);
            state = nx < 0 ? "متوقف · فعّله من الإعدادات" : "مفعّل ✓ · القادم " + fmt12(hhmm(nx));
        }
        for (int id : ids) {
            RemoteViews v = new RemoteViews(c.getPackageName(), R.layout.silent_widget);
            v.setInt(R.id.s_root, "setBackgroundResource", BG[alpha]);
            v.setTextViewText(R.id.s_state, state);
            v.setViewVisibility(R.id.s_btn, on ? android.view.View.VISIBLE : android.view.View.GONE);
            Intent un = new Intent(c, AlarmReceiver.class).setAction(SilentMode.ACTION_UNSILENCE);
            v.setOnClickPendingIntent(R.id.s_btn, PendingIntent.getBroadcast(c, 7710, un,
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE));
            v.setOnClickPendingIntent(R.id.s_root, openApp(c, 11, null));
            m.updateAppWidget(id, v);
        }
    }

    /** ودجت الأذكار: نفس منطق التطبيق (بعد الصلاة، الكهف يوم الجمعة، الصباح، المساء، النوم). */
    private static void drawAdhkar(Context c, AppWidgetManager m, int[] ids, JSONObject w, long now, int alpha) {
        if (ids == null || ids.length == 0) return;
        Calendar today = Calendar.getInstance();
        today.setTimeInMillis(now);
        JSONObject days = w == null ? null : w.optJSONObject("days");
        JSONArray list = days == null ? null : days.optJSONArray(key(today));
        String sec = "";
        if (list != null && list.length() >= 5) {
            long[] t = new long[5];
            for (int i = 0; i < 5; i++) t[i] = at(today, list.optJSONArray(i) == null ? "" : list.optJSONArray(i).optString(1));
            int last = -1;
            for (int i = 0; i < 5; i++) if (t[i] > 0 && t[i] <= now) last = i;
            long since = last >= 0 ? (now - t[last]) / 60000 : -1;
            if (since >= 5 && since <= 40) sec = "after";
            else if (today.get(Calendar.DAY_OF_WEEK) == Calendar.FRIDAY && now < t[2]) sec = "kahf";
            else if (now >= t[0] && now < t[1]) sec = "morning";
            else if (now >= t[2] && now < t[4]) sec = "evening";
            else if (now >= t[4] || today.get(Calendar.HOUR_OF_DAY) < 3) sec = "sleep";
        }
        String ic, title, sub;
        switch (sec) {
            case "after": ic = "🕌"; title = "أذكار بعد الصلاة"; sub = "وقتها الآن · اضغط لتبدأ"; break;
            case "kahf": ic = "📖"; title = "سورة الكهف"; sub = "يوم الجمعة · اضغط لتقرأ"; break;
            case "morning": ic = "☀️"; title = "أذكار الصباح"; sub = "وقتها الآن · اضغط لتبدأ"; break;
            case "evening": ic = "🌇"; title = "أذكار المساء"; sub = "وقتها الآن · اضغط لتبدأ"; break;
            case "sleep": ic = "🌙"; title = "أذكار النوم"; sub = "وقتها الآن · اضغط لتبدأ"; break;
            default: ic = "📿"; title = "الأذكار"; sub = "اضغط لتختار"; break;
        }
        for (int id : ids) {
            RemoteViews v = new RemoteViews(c.getPackageName(), R.layout.adhkar_widget);
            v.setInt(R.id.a_root, "setBackgroundResource", BG[alpha]);
            v.setTextViewText(R.id.a_ic, ic);
            v.setTextViewText(R.id.a_title, title);
            v.setTextViewText(R.id.a_sub, sub);
            v.setOnClickPendingIntent(R.id.a_root, openApp(c, 12, "adhkar:" + sec));
            m.updateAppWidget(id, v);
        }
    }

    static String hhmmOf(long t) { return hhmm(t); }
    static String arDurationOf(int total) { return arDuration(total); }
    static PendingIntent openAppOf(Context c, int req) { return openApp(c, req, null); }

    private static String hhmm(long t) {
        Calendar cal = Calendar.getInstance();
        cal.setTimeInMillis(t);
        return String.format(Locale.US, "%02d:%02d", cal.get(Calendar.HOUR_OF_DAY), cal.get(Calendar.MINUTE));
    }

    @Override
    public void onAppWidgetOptionsChanged(Context c, AppWidgetManager m, int id, android.os.Bundle o) {
        refresh(c);
    }

    /** ودجت بارتفاع كافٍ لأعمدة الصلوات (عند التصغير إلى سطرين نخفيها). */
    private static void sp(RemoteViews v, int id, float size, float k) {
        v.setTextViewTextSize(id, android.util.TypedValue.COMPLEX_UNIT_SP, Math.round(size * k));
    }

    /** نسبة تكبير النصوص من حجم الودجت الفعلي (بين 0.8 و1.5). */
    private static float scale(AppWidgetManager m, int id) {
        try {
            android.os.Bundle o = m.getAppWidgetOptions(id);
            int w = o.getInt(AppWidgetManager.OPTION_APPWIDGET_MIN_WIDTH, 0), h = o.getInt(AppWidgetManager.OPTION_APPWIDGET_MAX_HEIGHT, 0);
            if (w <= 0 || h <= 0) return 1f;
            // المرجع 320×200 dp: في ودجت أقصر تصغر النصوص قليلاً حتى لا تُقصّ أوقات الأعمدة
            float k = Math.min(w / 320f, h / 200f);
            return Math.max(0.7f, Math.min(1.5f, k));
        } catch (Exception e) {
            return 1f;
        }
    }

    private static boolean isBig(AppWidgetManager m, int id) {
        try {
            int h = m.getAppWidgetOptions(id).getInt(AppWidgetManager.OPTION_APPWIDGET_MAX_HEIGHT, 0);
            return h == 0 || h >= 130;
        } catch (Exception e) {
            return true;
        }
    }

    /** شريط زخرفة كشريط التطبيق: معيّنات ذهبية وفيروزية متناوبة. */
    private static CharSequence band() {
        android.text.SpannableStringBuilder b = new android.text.SpannableStringBuilder();
        for (int i = 0; i < 40; i++) {
            int st = b.length();
            b.append("◆");
            b.setSpan(new android.text.style.ForegroundColorSpan(i % 2 == 0 ? 0xFFD4AF5A : 0xFF2BB3A6), st, b.length(), 0);
            if (i < 39) b.append(" ");
        }
        return b;
    }

    private static String optPath(JSONObject o, String a, String b) {
        JSONObject x = o.optJSONObject(a);
        return x == null || b == null ? "" : x.optString(b, "");
    }

    static String adhanOf(JSONObject main, String dayKey, int i) {
        if (main == null || dayKey == null) return "";
        JSONObject a = main.optJSONObject("adhan");
        JSONArray l = a == null ? null : a.optJSONArray(dayKey);
        return l == null ? "" : l.optString(i, "");
    }

    /** «بعد 25 دقيقة» / «بعد ساعة و5 دقائق» كما في التطبيق. */
    private static String shortDuration(int total) {
        int h = total / 60, m = total % 60;
        return m == 0 ? "بعد " + h + " س" : "بعد " + h + " س " + m + " د";
    }

    private static String arDuration(int total) {
        int h = total / 60, m = total % 60;
        String mins = m == 1 ? "دقيقة" : m == 2 ? "دقيقتين" : m <= 10 ? m + " دقائق" : m + " دقيقة";
        String hrs = h == 1 ? "ساعة" : h == 2 ? "ساعتين" : h <= 10 ? h + " ساعات" : h + " ساعة";
        if (h == 0) return m == 0 ? "الآن" : "بعد " + mins;
        return m == 0 ? "بعد " + hrs : "بعد " + hrs + " و" + mins;
    }

    /** بيانات المسجد الذي اختاره فحص الخلفية إن كانت أحدث من آخر فتح للتطبيق، وإلا بيانات التطبيق. */
    private static JSONObject pick(Context c, JSONObject main) {
        SharedPreferences sp = prefs(c);
        if (sp.getLong("bgAt", 0) > sp.getLong("mainAt", 0)) {
            JSONObject bg = load(c, "bg");
            if (bg != null) return bg;
        }
        return main;
    }

    static JSONObject pickOf(Context c, JSONObject main) { return pick(c, main); }

    static JSONObject load(Context c, String key) {
        try {
            String s = prefs(c).getString(key, null);
            return s == null ? null : new JSONObject(s);
        } catch (Exception e) {
            return null;
        }
    }

    /** زر القبلة في الودجت: يفتح التطبيق ويحفظ الطلب لتقرأه الواجهة. */
    static void takeIntent(Context c, Intent i) {
        if (i == null) return;
        String a = i.getStringExtra(EXTRA_ACTION);
        if (a == null) return;
        prefs(c).edit().putString("action", a).apply();
        i.removeExtra(EXTRA_ACTION);
    }

    static String popAction(Context c) {
        String a = prefs(c).getString("action", "");
        prefs(c).edit().remove("action").apply();
        return a;
    }

    static String key(Calendar d) {
        return String.format(Locale.US, "%04d-%02d-%02d", d.get(Calendar.YEAR), d.get(Calendar.MONTH) + 1, d.get(Calendar.DAY_OF_MONTH));
    }

    static long at(Calendar day, String hhmm) {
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

    /** للأعمدة الضيقة: الوقت بلا ص/م. */
    private static String fmt12short(String hhmm) {
        try {
            String[] t = hhmm.split(":");
            int h = Integer.parseInt(t[0]) % 12;
            return (h == 0 ? 12 : h) + ":" + t[1];
        } catch (Exception e) {
            return hhmm;
        }
    }

    static String fmt12(String hhmm) {
        try {
            String[] t = hhmm.split(":");
            int h = Integer.parseInt(t[0]);
            String s = h < 12 ? "ص" : "م";
            h = h % 12 == 0 ? 12 : h % 12;
            return h + ":" + t[1] + "\u00A0" + s;   // مسافة لا تنكسر: لا تنفصل ص/م عن الوقت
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
