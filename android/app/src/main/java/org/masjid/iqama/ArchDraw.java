package org.masjid.iqama;

import android.appwidget.AppWidgetManager;
import android.content.Context;
import android.content.SharedPreferences;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.PathMeasure;
import android.graphics.RadialGradient;
import android.graphics.Shader;
import android.graphics.Typeface;
import android.widget.RemoteViews;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.Calendar;

/**
 * ودجت «باب المسجد»: نفس باب الصفحة الرئيسية في التطبيق.
 * قوس مدبّب فيه سماء هذه اللحظة (ليل، فجر، صباح، ظهيرة، عصر، غروب، شفق) والشمس أو القمر في موضعهما،
 * وإطاره الذهبي يمتلئ من الإقامة السابقة إلى القادمة، وفي أسفله اسم الصلاة ووقت الإقامة والمدة الباقية.
 * إن كان الجوال صامتاً الآن في المسجد يُكتب «أنت في المسجد» ويتوهّج الإطار بالفيروزي.
 */
final class ArchDraw {
    private ArchDraw() {}

    private static Typeface amiri;
    // ألوان السماء لكل مرحلة: أعلى، وسط، أسفل، لون النص، لون النص الخافت (مثل التطبيق)
    private static final String[] PH = { "night", "dawn", "morning", "noon", "afternoon", "sunset", "dusk" };
    private static final int[][] SKY = {
        { 0xFF0F2240, 0xFF183358, 0xFF24466F, 0xFFFFFFFF, 0xBFFFFFFF },
        { 0xFF22305A, 0xFF5F5585, 0xFFD99A8B, 0xFFFFFFFF, 0xBFFFFFFF },
        { 0xFF6FA6D3, 0xFFB4D2E8, 0xFFF3E3C6, 0xFF16283A, 0xB816283A },
        { 0xFF3F88C5, 0xFF86BDE4, 0xFFDCEDF8, 0xFF13283B, 0xB313283B },
        { 0xFF5F93BF, 0xFFA8C4D8, 0xFFEFD5A6, 0xFF1B2A36, 0xB81B2A36 },
        { 0xFF34467A, 0xFFB8657A, 0xFFF0A565, 0xFFFFFFFF, 0xBFFFFFFF },
        { 0xFF16224A, 0xFF2C3870, 0xFF5A4A82, 0xFFFFFFFF, 0xBFFFFFFF },
    };

    static void draw(Context c, AppWidgetManager m, int[] ids, JSONObject main, JSONObject w, long now) {
        if (ids == null || ids.length == 0) return;
        Calendar today = Calendar.getInstance();
        today.setTimeInMillis(now);
        // الإقامة القادمة والسابقة (من أمس إلى الغد)
        JSONObject days = w == null ? null : w.optJSONObject("days");
        JSONArray next = null;
        long nextAt = -1, prevAt = -1;
        String nKey = null;
        int nIdx = -1;
        for (int k = -1; k <= 1 && days != null; k++) {
            Calendar day = (Calendar) today.clone();
            day.add(Calendar.DAY_OF_YEAR, k);
            JSONArray list = days.optJSONArray(PrayerWidget.key(day));
            if (list == null) continue;
            for (int i = 0; i < list.length(); i++) {
                JSONArray p = list.optJSONArray(i);
                if (p == null) continue;
                long at = PrayerWidget.at(day, p.optString(1));
                if (at < 0) continue;
                if (at <= now) prevAt = Math.max(prevAt, at);
                else if (next == null) { next = p; nextAt = at; nKey = PrayerWidget.key(day); nIdx = i; }
            }
        }
        if (next != null && prevAt < 0) prevAt = nextAt - 8 * 3_600_000L;
        float pct = next == null ? 0f : Math.max(0.02f, Math.min(1f, (now - prevAt) / (float) Math.max(1, nextAt - prevAt)));

        // مرحلة السماء وموضع الشمس/القمر من مواقيت اليوم
        String tKey = PrayerWidget.key(today);
        JSONArray az = main == null || main.optJSONObject("adhan") == null ? null : main.optJSONObject("adhan").optJSONArray(tKey);
        JSONArray sun = main == null || main.optJSONObject("sun") == null ? null : main.optJSONObject("sun").optJSONArray(tKey);
        int f = mins(az, 0, 360), dh = mins(az, 1, 780), as = mins(az, 2, 960), is = mins(az, 4, 1180);
        int sr = sun != null ? sun.optInt(0, f + 75) : f + 75;
        int mg = sun != null ? sun.optInt(1, mins(az, 3, 1110)) : mins(az, 3, 1110);
        int mn = today.get(Calendar.HOUR_OF_DAY) * 60 + today.get(Calendar.MINUTE);
        int ph = mn < f - 20 || mn >= is + 40 ? 0 : mn < sr + 15 ? 1 : mn < dh - 60 ? 2 : mn < as ? 3 : mn < mg - 40 ? 4 : mn < mg + 20 ? 5 : 6;
        boolean day = mn >= sr && mn < mg;
        float fr = day ? (mn - sr) / (float) Math.max(1, mg - sr) : ((mn - mg + 1440) % 1440) / (float) Math.max(1, (sr - mg + 1440) % 1440);

        // الصامت في المسجد الآن؟
        SharedPreferences sp = c.getSharedPreferences("iqama_silent", Context.MODE_PRIVATE);
        long until = sp.getLong("until", 0);
        boolean sil = sp.contains("before") && until > now;

        String label, name, time = "", ampm = "", line;
        if (next == null) {
            label = ""; name = "افتح التطبيق"; line = "لتحديث الأوقات";
        } else {
            boolean approx = next.optInt(2, 0) == 1;
            label = sil ? "🔕 أنت في المسجد" : approx ? "الإقامة التقريبية القادمة" : "الإقامة القادمة";
            name = next.optString(0);
            String f12 = PrayerWidget.fmt12(next.optString(1));
            int sp2 = f12.indexOf(' ');
            time = (approx ? "~" : "") + (sp2 > 0 ? f12.substring(0, sp2) : f12);
            ampm = sp2 > 0 ? f12.substring(sp2 + 1) : "";
            int left = (int) Math.ceil((nextAt - now) / 60000.0);
            String adhan = PrayerWidget.adhanOf(main, nKey, nIdx);
            line = sil ? "صامت حتى " + PrayerWidget.fmt12(PrayerWidget.hhmmOf(until))
                : PrayerWidget.arDurationOf(left) + (adhan.isEmpty() ? "" : " · الأذان " + PrayerWidget.fmt12(adhan));
        }

        for (int id : ids) {
            RemoteViews v = new RemoteViews(c.getPackageName(), R.layout.arch_widget);
            Bitmap b = render(c, m, id, ph, fr, day, pct, sil, label, name, time, ampm, line);
            if (b != null) v.setImageViewBitmap(R.id.a_img, b);
            v.setOnClickPendingIntent(R.id.a_root, PrayerWidget.openAppOf(c, 12));
            m.updateAppWidget(id, v);
        }
    }

    private static int mins(JSONArray a, int i, int def) {
        try {
            String s = a == null ? "" : a.optString(i, "");
            if (s.isEmpty()) return def;
            String[] t = s.split(":");
            return Integer.parseInt(t[0]) * 60 + Integer.parseInt(t[1]);
        } catch (Exception e) {
            return def;
        }
    }

    private static Bitmap render(Context c, AppWidgetManager m, int id, int ph, float fr, boolean day, float pct, boolean sil,
                                 String label, String name, String time, String ampm, String line) {
        try {
            if (amiri == null) amiri = androidx.core.content.res.ResourcesCompat.getFont(c, R.font.amiri_bold);
            android.os.Bundle o = m.getAppWidgetOptions(id);
            int wdp = o.getInt(AppWidgetManager.OPTION_APPWIDGET_MIN_WIDTH, 0), hdp = o.getInt(AppWidgetManager.OPTION_APPWIDGET_MAX_HEIGHT, 0);
            if (wdp <= 0 || hdp <= 0) { wdp = 160; hdp = 180; }
            // حجم الصورة محدود (الودجت يرفض الصور الكبيرة جداً)
            float d = Math.min(Math.min(2f, c.getResources().getDisplayMetrics().density), (float) Math.sqrt(230000.0 / (wdp * (double) hdp)));
            int W = Math.max(60, Math.round(wdp * d)), H = Math.max(60, Math.round(hdp * d));
            Bitmap b = Bitmap.createBitmap(W, H, Bitmap.Config.ARGB_8888);
            Canvas cv = new Canvas(b);
            // الباب: عرضه لا يزيد عن 0.9 من ارتفاعه، في الوسط
            float sw = Math.max(2f, 1.6f * d);
            float aw = Math.min(W - sw * 2, H * 0.9f), ah = H - sw, x0 = (W - aw) / 2f, y0 = sw;
            Path ln = new Path();
            ln.moveTo(x(x0, aw, 197), y0 + ah);
            ln.lineTo(x(x0, aw, 197), y(y0, ah, 70));
            ln.cubicTo(x(x0, aw, 197), y(y0, ah, 46), x(x0, aw, 139), y(y0, ah, 32), x(x0, aw, 100), y(y0, ah, 3));
            ln.cubicTo(x(x0, aw, 61), y(y0, ah, 32), x(x0, aw, 3), y(y0, ah, 46), x(x0, aw, 3), y(y0, ah, 70));
            ln.lineTo(x(x0, aw, 3), y0 + ah);
            Path fill = new Path(ln);
            fill.close();
            int[] k = SKY[ph];
            Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
            p.setShader(new LinearGradient(0, y0, 0, y0 + ah, new int[] { k[0], k[1], k[2] }, new float[] { 0f, 0.55f, 1f }, Shader.TileMode.CLAMP));
            cv.drawPath(fill, p);
            p.setShader(null);
            cv.save();
            cv.clipPath(fill);
            // نجوم في الليل والشفق
            if (ph == 0 || ph == 6) {
                p.setColor(0xBFFFFFFF);
                float[][] st = { { .38f, .30f }, { .62f, .24f }, { .55f, .44f }, { .72f, .38f }, { .28f, .42f }, { .46f, .20f }, { .80f, .30f } };
                for (float[] s : st) cv.drawCircle(x0 + aw * s[0], y0 + ah * s[1], Math.max(1f, d * 0.9f), p);
            }
            // الشمس أو القمر
            float ox = x0 + aw * (0.84f - 0.68f * fr), oy = y0 + ah * (0.40f - 0.22f * (float) Math.sin(Math.PI * fr)), r = aw * 0.055f;
            if (day) {
                p.setShader(new RadialGradient(ox, oy, r * 2.6f, new int[] { 0x99FFD66E, 0x00FFD66E }, null, Shader.TileMode.CLAMP));
                cv.drawCircle(ox, oy, r * 2.6f, p);
                p.setShader(null);
                p.setColor(0xFFFFE39A);
                cv.drawCircle(ox, oy, r, p);
            } else {
                Path moon = new Path(), cut = new Path();
                moon.addCircle(ox, oy, r, Path.Direction.CW);
                cut.addCircle(ox + r * 0.55f, oy - r * 0.2f, r * 0.9f, Path.Direction.CW);
                moon.op(cut, Path.Op.DIFFERENCE);
                p.setColor(0xFFF3EAD2);
                cv.drawPath(moon, p);
            }
            cv.restore();
            // الإطار، ثم الجزء الممتلئ ذهبياً (من أسفل اليمين صعوداً)
            Paint s = new Paint(Paint.ANTI_ALIAS_FLAG);
            s.setStyle(Paint.Style.STROKE);
            s.setStrokeWidth(sw);
            s.setColor(sil ? 0x8C5ED6C4 : 0x61D9B25A);
            if (sil) s.setShadowLayer(sw * 3, 0, 0, 0xCC5ED6C4);
            cv.drawPath(ln, s);
            s.clearShadowLayer();
            if (pct > 0) {
                PathMeasure pm = new PathMeasure(ln, false);
                Path seg = new Path();
                pm.getSegment(0, pm.getLength() * pct, seg, true);
                s.setColor(sil ? 0xFF7FE6D6 : 0xFFFFE39A);
                s.setStrokeCap(Paint.Cap.ROUND);
                cv.drawPath(seg, s);
            }
            // النصوص من الأسفل إلى الأعلى
            float base = Math.min(aw, ah * 0.85f), maxW = aw * 0.86f, cx = W / 2f;
            float yb = y0 + ah - base * 0.07f;
            Paint t = new Paint(Paint.ANTI_ALIAS_FLAG);
            t.setTextAlign(Paint.Align.CENTER);
            // سطر المدة
            t.setTypeface(Typeface.DEFAULT_BOLD);
            t.setColor(k[3]);
            fit(t, line, base * 0.072f, maxW);
            cv.drawText(line, cx, yb, t);
            yb -= t.getTextSize() * 1.25f;
            // الوقت: أرقام كبيرة نحيفة، و«ص/م» صغيرة على يمينها
            if (!time.isEmpty()) {
                t.setTypeface(Typeface.create("sans-serif-light", Typeface.NORMAL));
                fit(t, time + "  " + ampm, base * 0.24f, maxW);
                float ts = t.getTextSize(), tw = t.measureText(time);
                Paint a = new Paint(t);
                a.setTypeface(Typeface.DEFAULT);
                a.setTextSize(ts * 0.34f);
                a.setTextAlign(Paint.Align.LEFT);
                float aW = a.measureText(ampm) + ts * 0.08f, left = cx - (tw + aW) / 2f;
                t.setTextAlign(Paint.Align.LEFT);
                cv.drawText(time, left, yb, t);
                cv.drawText(ampm, left + tw + ts * 0.08f, yb, a);
                t.setTextAlign(Paint.Align.CENTER);
                yb -= ts * 0.98f;
            }
            // اسم الصلاة بخط أميري
            t.setTypeface(amiri != null ? amiri : Typeface.DEFAULT_BOLD);
            t.setColor(k[3]);
            fit(t, name, base * 0.15f, maxW);
            cv.drawText(name, cx, yb, t);
            yb -= t.getTextSize() * 1.15f;
            // العنوان، أو شارة الصامت
            if (!label.isEmpty()) {
                t.setTypeface(sil ? Typeface.DEFAULT_BOLD : Typeface.DEFAULT);
                fit(t, label, base * 0.066f, maxW * 0.9f);
                if (sil) {
                    float lw = t.measureText(label), th = t.getTextSize(), px = th * 0.7f;
                    Paint pill = new Paint(Paint.ANTI_ALIAS_FLAG);
                    pill.setColor(0x662BB3A6);
                    android.graphics.RectF rr = new android.graphics.RectF(cx - lw / 2 - px, yb - th * 1.05f, cx + lw / 2 + px, yb + th * 0.4f);
                    cv.drawRoundRect(rr, th, th, pill);
                    pill.setStyle(Paint.Style.STROKE);
                    pill.setStrokeWidth(Math.max(1f, d * 0.8f));
                    pill.setColor(0x995ED6C4);
                    cv.drawRoundRect(rr, th, th, pill);
                    t.setColor(k[3]);
                } else t.setColor(k[4]);
                cv.drawText(label, cx, yb, t);
            }
            return b;
        } catch (Exception e) {
            return null;
        }
    }

    private static float x(float x0, float aw, float u) { return x0 + u / 200f * aw; }
    private static float y(float y0, float ah, float u) { return y0 + u / 200f * ah; }

    /** يصغّر النص حتى يسع العرض المتاح. */
    private static void fit(Paint t, String s, float size, float maxW) {
        t.setTextSize(size);
        float w = t.measureText(s);
        if (w > maxW) t.setTextSize(size * maxW / w);
    }
}
