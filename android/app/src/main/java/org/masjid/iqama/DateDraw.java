package org.masjid.iqama;

import android.appwidget.AppWidgetManager;
import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.Typeface;
import android.os.Build;
import android.widget.RemoteViews;

import org.json.JSONObject;

import java.util.Calendar;

/**
 * ودجت «اليوم والتاريخ الهجري»: اسم اليوم بخط أميري ذهبي ومعه هلال صغير، ثم التاريخ الهجري كبيراً، ثم الميلادي.
 * التاريخ الهجري من التطبيق (فيه تعديل رؤية الهلال)، وإن لم يوجد يُحسب هنا بتقويم أم القرى.
 * في الودجت القصير جداً: سطران فقط (اليوم والهجري).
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
            if (wdp <= 0 || hdp <= 0) { wdp = 180; hdp = 80; }
            float d = Math.min(Math.min(2f, c.getResources().getDisplayMetrics().density), (float) Math.sqrt(230000.0 / (wdp * (double) hdp)));
            int W = Math.max(40, Math.round(wdp * d)), H = Math.max(30, Math.round(hdp * d));
            Bitmap b = Bitmap.createBitmap(W, H, Bitmap.Config.ARGB_8888);
            Canvas cv = new Canvas(b);
            boolean two = hdp < 75 || hijri.isEmpty();
            // الودجت المربع: رقم اليوم الهجري كبيراً في الوسط، وتحته الشهر والسنة
            String num = null, rest = null;
            java.util.regex.Matcher mt = java.util.regex.Pattern.compile("^(\\d{1,2})\\s+(.+)$").matcher(hijri);
            if (!two && hdp >= 130 && mt.find()) { num = mt.group(1); rest = mt.group(2); }
            boolean four = num != null;
            // نسب الأسطر من الارتفاع، ونصوصها وألوانها، وأيها بخط أميري
            float[] hs; String[] tx; int[] col; boolean[] am;
            if (four) {
                hs = new float[] { 0.17f, 0.42f, 0.19f, 0.12f };
                tx = new String[] { day, num, rest, greg };
                col = new int[] { 0xFFE0BB63, 0xFFFFFFFF, 0xFFF3EAD2, 0xFFB9C9D6 };
                am = new boolean[] { true, true, true, false };
            } else if (two) {
                hs = new float[] { 0.38f, 0.46f };
                tx = new String[] { day, hijri.isEmpty() ? greg : hijri };
                col = new int[] { 0xFFE0BB63, 0xFFFFFFFF };
                am = new boolean[] { true, true };
            } else {
                hs = new float[] { 0.30f, 0.36f, 0.17f };
                tx = new String[] { day, hijri, greg };
                col = new int[] { 0xFFE0BB63, 0xFFFFFFFF, 0xFFB9C9D6 };
                am = new boolean[] { true, true, false };
            }
            float padX = W * 0.07f, maxW = W - padX * 2, padY = H * 0.06f, avail = H - padY * 2;
            Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
            p.setTextAlign(Paint.Align.CENTER);
            p.setShadowLayer(3 * d, 0, d, 0xAA000000);
            // نقيس كل سطر بحجمه المناسب ثم نوزّعها عمودياً في الوسط
            float[] size = new float[tx.length], asc = new float[tx.length], desc = new float[tx.length];
            float total = 0;
            for (int i = 0; i < tx.length; i++) {
                p.setTypeface(am[i] ? amiri : Typeface.DEFAULT);
                float s = avail * hs[i] / 1.15f;
                p.setTextSize(s);
                float wMax = i == 0 ? maxW * 0.8f : maxW;   // مكان للهلال بجانب اسم اليوم
                float w = p.measureText(tx[i]);
                if (w > wMax) s *= wMax / w;
                p.setTextSize(s);
                Paint.FontMetrics fm = p.getFontMetrics();
                // خط أميري فيه فراغ كبير فوق الحروف وتحتها: نأخذ جزءاً منه فقط
                float k = p.getTypeface() == amiri ? 0.78f : 1f;
                size[i] = s; asc[i] = -fm.ascent * k; desc[i] = fm.descent * k;
                total += asc[i] + desc[i];
            }
            float gap = Math.max(0, (avail - total) / (tx.length + 1)) * 0.6f;
            float y = padY + (avail - total - gap * (tx.length - 1)) / 2f;
            float cx = W / 2f;
            for (int i = 0; i < tx.length; i++) {
                p.setTypeface(am[i] ? amiri : Typeface.DEFAULT);
                p.setTextSize(size[i]);
                p.setColor(col[i]);
                float base = y + asc[i];
                cv.drawText(tx[i], cx, base, p);
                if (i == 0) {
                    // هلال ذهبي صغير يسار اسم اليوم
                    float tw = p.measureText(tx[i]), r = size[i] * 0.22f;
                    float mx = cx - tw / 2f - r * 2.2f, my = base - size[i] * 0.33f;
                    Path moon = new Path(), cut = new Path();
                    moon.addCircle(mx, my, r, Path.Direction.CW);
                    cut.addCircle(mx + r * 0.55f, my - r * 0.2f, r * 0.88f, Path.Direction.CW);
                    moon.op(cut, Path.Op.DIFFERENCE);
                    Paint mp = new Paint(Paint.ANTI_ALIAS_FLAG);
                    mp.setColor(0xFFE0BB63);
                    cv.drawPath(moon, mp);
                }
                y = base + desc[i] + gap;
            }
            return b;
        } catch (Exception e) {
            return null;
        }
    }
}
