package org.masjid.iqama;

import android.appwidget.AppWidgetManager;
import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Rect;
import android.graphics.Typeface;
import android.os.Build;
import android.widget.RemoteViews;

import org.json.JSONObject;

import java.util.Calendar;

/**
 * ودجت «اليوم والتاريخ الهجري»: رقم اليوم الهجري ضخماً شفافاً خلفيةً، واسم الشهر كبيراً بخط أميري فوقه،
 * وتحتهما اسم اليوم والتاريخ الميلادي.
 * التاريخ الهجري من التطبيق (فيه تعديل رؤية الهلال)، وإن لم يوجد يُحسب هنا بتقويم أم القرى.
 */
final class DateDraw {
    private DateDraw() {}

    private static Typeface amiri;
    private static final String[] HM = { "محرم", "صفر", "ربيع الأول", "ربيع الآخر", "جمادى الأولى", "جمادى الآخرة",
        "رجب", "شعبان", "رمضان", "شوال", "ذو القعدة", "ذو الحجة" };

    static void draw(Context c, AppWidgetManager m, int[] ids, JSONObject main, long now, int alpha) {
        if (ids == null || ids.length == 0) return;
        Calendar today = Calendar.getInstance();
        today.setTimeInMillis(now);
        String day = PrayerWidget.DAYS[today.get(Calendar.DAY_OF_WEEK) - 1];
        String greg = today.get(Calendar.DAY_OF_MONTH) + " " + PrayerWidget.MONTHS[today.get(Calendar.MONTH)] + " " + today.get(Calendar.YEAR);
        String hijri = main == null || main.optJSONObject("hijri") == null ? "" : main.optJSONObject("hijri").optString(PrayerWidget.key(today), "");
        hijri = hijri.replaceAll("[\\u200e\\u200f\\u061c]", "").trim();
        if (hijri.isEmpty()) {
            JSONObject st = main == null ? null : main.optJSONObject("style");
            hijri = icuHijri(now + (st == null ? 0 : st.optInt("hadj", 0)) * 86_400_000L);
        }
        for (int id : ids) {
            RemoteViews v = new RemoteViews(c.getPackageName(), R.layout.date_widget);
            v.setInt(R.id.d_root, "setBackgroundResource", PrayerWidget.BG[alpha]);
            Bitmap b = render(c, m, id, day, hijri, greg);
            if (b != null) v.setImageViewBitmap(R.id.d_img, b);
            v.setOnClickPendingIntent(R.id.d_root, PrayerWidget.openAppOf(c, 13));
            m.updateAppWidget(id, v);
        }
    }

    private static String icuHijri(long t) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.N) return "";
        try {
            android.icu.util.IslamicCalendar ic = new android.icu.util.IslamicCalendar();
            ic.setCalculationType(android.icu.util.IslamicCalendar.CalculationType.ISLAMIC_UMALQURA);
            ic.setTimeInMillis(t);
            return ic.get(android.icu.util.Calendar.DAY_OF_MONTH) + " " + HM[ic.get(android.icu.util.Calendar.MONTH)] + " " + ic.get(android.icu.util.Calendar.YEAR) + " هـ";
        } catch (Exception e) {
            return "";
        }
    }

    private static Bitmap render(Context c, AppWidgetManager m, int id, String day, String hijri, String greg) {
        try {
            if (amiri == null) amiri = androidx.core.content.res.ResourcesCompat.getFont(c, R.font.amiri_bold);
            android.os.Bundle o = m.getAppWidgetOptions(id);
            int wdp = o.getInt(AppWidgetManager.OPTION_APPWIDGET_MIN_WIDTH, 0), hdp = o.getInt(AppWidgetManager.OPTION_APPWIDGET_MAX_HEIGHT, 0);
            if (wdp <= 0 || hdp <= 0) { wdp = 180; hdp = 90; }
            float d = Math.min(Math.min(2f, c.getResources().getDisplayMetrics().density), (float) Math.sqrt(230000.0 / (wdp * (double) hdp)));
            int W = Math.max(40, Math.round(wdp * d)), H = Math.max(30, Math.round(hdp * d));
            Bitmap b = Bitmap.createBitmap(W, H, Bitmap.Config.ARGB_8888);
            Canvas cv = new Canvas(b);
            // من «1 رجب 1448 هـ»: رقم اليوم واسم الشهر
            String num = null; StringBuilder mon = new StringBuilder();
            for (String t : hijri.split("\\s+")) {
                if (t.matches("\\d{1,2}") && num == null) num = t;
                else if (t.matches("\\d{3,}") || t.equals("هـ") || t.isEmpty()) continue;
                else { if (mon.length() > 0) mon.append(' '); mon.append(t); }
            }
            String ms = mon.length() > 0 ? mon.toString() : day;
            boolean low = hdp < 75;
            // سطر صغير في الأسفل: اسم اليوم والميلادي (في الودجت القصير: اسم اليوم وحده)
            String foot = low ? day : day + "، " + greg.replaceAll("\\s\\d{4}$", "");
            float footH = H * (low ? 0.26f : 0.19f), bodyH = H - footH;
            Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
            p.setTypeface(amiri);
            p.setTextAlign(Paint.Align.CENTER);
            Rect r = new Rect();
            float cx = W / 2f;
            // 1) رقم اليوم الهجري ضخماً، أبيض شفافاً، يملأ ارتفاع الودجت تقريباً
            if (num != null) {
                p.setTypeface(Typeface.create("sans-serif", Typeface.BOLD));   // أرقام عريضة كما في الصورة
                p.setTextSize(100);
                p.getTextBounds(num, 0, num.length(), r);
                p.setTextSize(100 * Math.min(H * 0.92f / Math.max(1, r.height()), W * 0.9f / Math.max(1, r.width())));
                p.getTextBounds(num, 0, num.length(), r);
                p.setColor(0x5CFFFFFF);
                cv.drawText(num, cx, H / 2f - r.exactCenterY(), p);
            }
            // 2) اسم الشهر كبيراً أبيض فوق الرقم، يعبر وسطه
            p.setTypeface(amiri);
            p.setShadowLayer(4 * d, 0, d, 0x99000000);
            p.setTextSize(100);
            p.getTextBounds(ms, 0, ms.length(), r);
            p.setTextSize(100 * Math.min(bodyH * 0.46f / Math.max(1, r.height()), W * 0.92f / Math.max(1, r.width())));
            p.getTextBounds(ms, 0, ms.length(), r);
            p.setColor(0xFFFFFFFF);
            cv.drawText(ms, cx, bodyH * 0.52f - r.exactCenterY(), p);
            // 3) اسم اليوم والتاريخ الميلادي، ذهبياً صغيراً تحت
            p.setTypeface(Typeface.DEFAULT_BOLD);
            p.setTextSize(footH * 0.62f);
            float fw = p.measureText(foot);
            if (fw > W * 0.9f) p.setTextSize(p.getTextSize() * W * 0.9f / fw);
            p.getTextBounds(foot, 0, foot.length(), r);
            p.setColor(0xFFF3E2B0);
            cv.drawText(foot, cx, H - footH * 0.5f - r.exactCenterY() - H * 0.02f, p);
            return b;
        } catch (Exception e) {
            return null;
        }
    }
}
