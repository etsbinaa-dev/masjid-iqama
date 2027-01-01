package org.masjid.iqama;

import java.util.Calendar;
import java.util.List;

/**
 * عقل الصامت (بلا أندرويد، فيُختبر خارج الجوال): في كل «استيقاظ» يأخذ الموقع والحالة،
 * ويقرر: يصمت الجوال، أو يرجع الصوت، أو لا شيء، ومتى يستيقظ مرة أخرى.
 *
 * الحالات: راحة (لا صلاة قريبة) ← مراقبة (قرب وقت صلاة) ← صامت حتى الإقامة + المدة ← لا صمت مرة أخرى لنفس الإقامة.
 *
 * صف الجدول: [lat, lng, fajr, dhuhr, asr, isha, jumuah, maghrib(الأحد) ... maghrib(السبت)] بالدقائق، و-1 = لا وقت.
 */
final class SilentCore {

    // داخل المسجد: في حدود 50 م من مكانه، وبدقة موقع 100 م على الأكثر
    static final double IN_M = 50;
    static final float MAX_ACC = 100f;
    // المساجد القريبة منك التي نراقبها
    static final double NEAR_M = 4000;
    // يصمت من قبل الإقامة بعشر دقائق إلى بعدها بربع ساعة
    static final int WIN_BEFORE = 10, WIN_AFTER = 15;
    // الجمعة: وقتها المسجّل هو بدء الخطبة، فيرجع الصوت بعد 30 دقيقة منه، ويصمت لمن وصل حتى قبيل ذلك
    static final int FRIDAY_MIN = 30, FRIDAY_AFTER = 27;
    static final long MIN_FROM_ARRIVAL_MS = 10 * 60_000L;
    // المراقبة تبدأ قبل أبكر إقامة في المدينة بنصف ساعة
    static final int WATCH_BEFORE = 30;
    // بعد الخروج ورجوع الصوت: لا صمت لنفس الإقامة 45 دقيقة (مررت بالسيارة أمام المسجد)
    static final long AFTER_LEFT_MS = 45 * 60_000L;
    static final long PRAYED_MS = 40 * 60_000L;
    // حدود معقولة لكل صلاة بالدقائق: الفجر، الظهر والجمعة، العصر، المغرب، العشاء
    static final int[] LO = {180, 660, 840, 960, 1080};
    static final int[] HI = {600, 960, 1110, 1230, 1439};

    private SilentCore() {}

    static final class Fix {
        final double lat, lng;
        final float acc;

        Fix(double lat, double lng, float acc) {
            this.lat = lat;
            this.lng = lng;
            this.acc = acc;
        }
    }

    /** ما يُحفظ بين مرة وأخرى. */
    static final class State {
        boolean session;          // الجوال صامت منّا الآن
        double silLat, silLng;    // مكان الصمت
        long silAt;               // متى صمت
        int silIq = -1;           // إقامة هذا الصمت (دقيقة من اليوم)
        long until;               // موعد الإرجاع الأقصى
        long awayAt;              // أول قراءة «بعيد» تنتظر التأكيد
        int leftIq = -1;          // آخر إقامة خرجت منها
        long leftWhen;
        float lastD = -1;         // آخر بُعد عن أقرب مسجد (لمعرفة هل تقترب)
        double lastLat = Double.NaN, lastLng = Double.NaN;   // آخر موقع (لمعرفة هل تتحرك)
    }

    /** القرار. */
    static final class Out {
        String act = "none";      // none | silence | restore
        String why = "";          // سبب القرار (للسجل)
        long next;                // موعد الاستيقاظ التالي
        boolean idle;             // الاستيقاظ التالي بداية مراقبة صلاة (لا فحص قريب)
        int prayer = -1, iq = -1;
        float d = -1, acc = -1;
        long until;               // للصمت: موعد الإرجاع الأقصى
    }

    static int iqamaOf(double[] row, int p, int wd) {
        if (row == null || row.length < 14 || p < 0 || p > 4) return -1;
        int t;
        switch (p) {
            case 0: t = (int) row[2]; break;
            case 1: t = wd == Calendar.FRIDAY ? (int) row[6] : (int) row[3]; break;
            case 2: t = (int) row[4]; break;
            case 3: t = (int) row[6 + wd]; break;
            default: t = (int) row[5]; break;
        }
        // وقت خارج حدود صلاته (مثل فجر في السادسة مساءً من خطأ في الإدخال) = لا وقت
        return t >= LO[p] && t <= HI[p] ? t : -1;
    }

    static double dist(double lat1, double lng1, double lat2, double lng2) {
        double r = Math.PI / 180, x = (lng2 - lng1) * r * Math.cos((lat1 + lat2) / 2 * r), y = (lat2 - lat1) * r;
        return Math.sqrt(x * x + y * y) * 6371000.0;
    }

    private static long atMin(Calendar day0, int min) {
        Calendar c = (Calendar) day0.clone();
        c.add(Calendar.MINUTE, min);
        return c.getTimeInMillis();
    }

    /** أول دقيقة وآخر دقيقة إقامة لهذه الصلاة في كل المدينة (أو null). */
    private static int[] cityRange(List<double[]> table, int p, int wd) {
        int lo = -1, hi = -1;
        for (double[] row : table) {
            int t = iqamaOf(row, p, wd);
            if (t < 0) continue;
            if (lo < 0 || t < lo) lo = t;
            if (t > hi) hi = t;
        }
        return lo < 0 ? null : new int[] {lo, hi};
    }

    /** بداية المراقبة التالية بعد nowMin (اليوم أو غداً)، بالميلي ثانية. -1 = لا أوقات أصلاً. */
    private static long nextWatchStart(List<double[]> table, Calendar day0, int nowMin, int wd) {
        for (int k = 0; k < 2; k++) {
            int w = k == 0 ? wd : wd % 7 + 1;
            long best = -1;
            for (int p = 0; p < 5; p++) {
                int[] r = cityRange(table, p, w);
                if (r == null) continue;
                int start = Math.max(0, r[0] - WATCH_BEFORE) + k * 1440;
                if (start <= nowMin) continue;
                long t = atMin(day0, start);
                if (best < 0 || t < best) best = t;
            }
            if (best > 0) return best;
        }
        return -1;
    }

    /**
     * القرار. now: الوقت الآن. fix: الموقع (أو null). silentMin: مدة الصامت (0 = حتى أخرج من المسجد).
     * excluded: هذا المكان من «لست في المسجد». يعدّل s.
     */
    /** هل يوجد مسجد على بعد maxM أو أقل نافذةُ صمته مفتوحة الآن (من قبل الإقامة بـ10 د إلى بعدها بـ15 د)؟ */
    static boolean openNear(List<double[]> table, long now, double lat, double lng, double maxM) {
        Calendar cal = Calendar.getInstance();
        cal.setTimeInMillis(now);
        int nowMin = cal.get(Calendar.HOUR_OF_DAY) * 60 + cal.get(Calendar.MINUTE);
        int wd = cal.get(Calendar.DAY_OF_WEEK);
        for (double[] row : table) {
            if (dist(lat, lng, row[0], row[1]) > maxM) continue;
            for (int p = 0; p < 5; p++) {
                int iq = iqamaOf(row, p, wd);
                if (iq < 0) continue;
                int after = p == 1 && wd == Calendar.FRIDAY ? FRIDAY_AFTER : WIN_AFTER;
                if (nowMin >= iq - WIN_BEFORE && nowMin <= iq + after) return true;
            }
        }
        return false;
    }

    static Out tick(State s, long now, Fix fix, List<double[]> table, int silentMin, boolean excluded) {
        Out o = new Out();
        Calendar cal = Calendar.getInstance();
        cal.setTimeInMillis(now);
        int nowMin = cal.get(Calendar.HOUR_OF_DAY) * 60 + cal.get(Calendar.MINUTE);
        int wd = cal.get(Calendar.DAY_OF_WEEK);
        Calendar day0 = (Calendar) cal.clone();
        day0.set(Calendar.HOUR_OF_DAY, 0);
        day0.set(Calendar.MINUTE, 0);
        day0.set(Calendar.SECOND, 0);
        day0.set(Calendar.MILLISECOND, 0);
        if (fix != null) o.acc = fix.acc;

        // ===== صامت: لا كشف للخروج (غير دقيق قرب البيوت)؛ يرجع الصوت في موعده المحدد من الإقامة =====
        if (s.session) {
            o.iq = s.silIq;
            o.why = "wait";
            o.next = s.until > now ? s.until + 30_000L : now + 60_000L;
            return o;
        }
        s.awayAt = 0;

        // ===== مراقبة: هل نحن قرب وقت صلاة؟ =====
        boolean[] active = new boolean[5];
        int windowEnd = -1;
        boolean any = false;
        for (int p = 0; p < 5; p++) {
            int[] r = cityRange(table, p, wd);
            if (r == null) continue;
            int after = p == 1 && wd == Calendar.FRIDAY ? FRIDAY_AFTER : WIN_AFTER;
            if (nowMin >= r[0] - WATCH_BEFORE && nowMin <= r[1] + after) {
                active[p] = true;
                any = true;
                windowEnd = Math.max(windowEnd, r[1] + after);
            }
        }
        if (!any) {
            s.lastD = -1;
            s.lastLat = Double.NaN;
            o.why = "idle";
            o.idle = true;
            o.next = nextWatchStart(table, day0, nowMin, wd);
            return o;
        }
        long endAt = atMin(day0, windowEnd + 1);
        if (fix == null || fix.acc > MAX_ACC) {
            o.why = fix == null ? "noloc" : "weak";
            o.next = Math.min(now + (fix == null ? 3 : 2) * 60_000L, endAt);
            return o;
        }

        // تتحرك أم ثابت في مكانك (بيت، عمل)؟ الثابت لا يصل إلى مسجد بعيد فجأة، فنفحص أقل
        boolean moving = Double.isNaN(s.lastLat)
            || dist(fix.lat, fix.lng, s.lastLat, s.lastLng) > Math.max(30, fix.acc);
        s.lastLat = fix.lat;
        s.lastLng = fix.lng;
        // المساجد القريبة منك التي لم تنتهِ إقامتها بعد
        double inD = -1, dmin = -1;
        int inIq = -1, inP = -1;
        long wake = now + 20 * 60_000L;
        for (double[] row : table) {
            double d = dist(fix.lat, fix.lng, row[0], row[1]);
            if (d > NEAR_M) continue;
            for (int p = 0; p < 5; p++) {
                if (!active[p]) continue;
                int iq = iqamaOf(row, p, wd);
                if (iq < 0 || nowMin > iq + (p == 1 && wd == Calendar.FRIDAY ? FRIDAY_AFTER : WIN_AFTER)) continue;
                if (dmin < 0 || d < dmin) dmin = d;
                boolean open = nowMin >= iq - WIN_BEFORE;
                if (open && d <= IN_M && (inD < 0 || d < inD)) {
                    inD = d;
                    inIq = iq;
                    inP = p;
                }
                // متى نحتاج أن نستيقظ لأجل هذا المسجد
                long w;
                if (!open) {
                    // قبل نافذته: نستيقظ عند بدايتها (أو قبلها إن كنت بعيداً، فقد تتحرك)
                    w = Math.min(atMin(day0, iq - WIN_BEFORE), now + (moving ? 10 : 15) * 60_000L);
                } else if (d < 400) {
                    // قريب جداً: كل دقيقة إن كنت تقترب أو حول الإقامة نفسها، وإلا كل 3 دقائق (جالس في بيت قرب المسجد)
                    boolean approaching = s.lastD < 0 || d < s.lastD - 15;
                    boolean atIqama = nowMin >= iq - 2 && nowMin <= iq + 4;
                    w = now + (approaching || atIqama ? 1 : moving ? 2 : 3) * 60_000L;
                } else if (d < 1500) {
                    w = now + (moving ? 2 : 5) * 60_000L;
                } else {
                    w = now + (moving ? 4 : 8) * 60_000L;
                }
                wake = Math.min(wake, w);
            }
        }
        o.d = (float) dmin;
        if (inD >= 0) {
            o.iq = inIq;
            o.prayer = inP;
            o.d = (float) inD;
            if (excluded) {
                o.why = "excluded";
            } else if ((s.leftIq == inIq && now - s.leftWhen < AFTER_LEFT_MS)
                    // صليت هذه الصلاة للتو في مسجد آخر (إقامته قريبة من هذه): مررت بمسجد وأنت راجع، فلا صمت
                    || (s.leftIq >= 0 && Math.abs(s.leftIq - inIq) <= 45 && now - s.leftWhen < PRAYED_MS)) {
                o.why = "afterLeft";
            } else {
                // يرجع الصوت بعد الإقامة بالمدة المختارة (15 دقيقة عادةً)، والجمعة بعد 30 دقيقة من بدء الخطبة
                boolean friday = inP == 1 && wd == Calendar.FRIDAY;
                int mins = friday ? FRIDAY_MIN : (silentMin <= 0 ? 15 : silentMin);
                o.until = atMin(day0, inIq + mins);
                if (o.until - now >= 2 * 60_000L) {
                    // وصلت متأخراً: يبقى صامتاً 10 دقائق على الأقل من وصولك (لا يرنّ وأنت ما زلت تصلي)
                    o.until = Math.max(o.until, now + MIN_FROM_ARRIVAL_MS);
                    o.act = "silence";
                    o.why = "silence";
                } else {
                    o.why = "late";   // وصلت والصلاة على وشك الانتهاء: لا داعي
                }
            }
            o.next = now + 3 * 60_000L;
            s.lastD = (float) inD;
            return o;
        }
        if (dmin < 0) {
            o.why = "none";
            wake = now + 10 * 60_000L;
        } else {
            o.why = "far";
        }
        s.lastD = (float) dmin;
        if (wake > endAt) {
            // انتهت نافذة هذه الصلاة: راحة حتى الصلاة التالية
            long nx = nextWatchStart(table, day0, windowEnd, wd);
            o.next = Math.max(endAt, nx > 0 ? nx : endAt);
            o.idle = true;
        } else {
            o.next = Math.max(wake, now + 60_000L);
        }
        return o;
    }
}
