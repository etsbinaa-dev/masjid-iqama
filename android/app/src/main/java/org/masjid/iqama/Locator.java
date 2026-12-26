package org.masjid.iqama;

import android.annotation.SuppressLint;
import android.content.Context;
import android.location.Location;
import android.location.LocationManager;
import android.os.Build;
import android.os.CancellationSignal;
import android.os.Handler;
import android.os.Looper;
import androidx.core.content.ContextCompat;
import java.util.ArrayList;
import java.util.List;

/**
 * أخذ الموقع لكل الفحوص (اختيار المسجد، الصامت، فاتتك الجماعة) في مكان واحد:
 * نطلب الشبكة وGPS والمدمج معاً ونأخذ الأدق، ونتوقف فوراً إن جاء موقع دقيق بما يكفي،
 * وإلا فبعد مهلة؛ وإن لم يأتِ شيء فآخر موقع معروف حديث. cb يُستدعى مرة واحدة دائماً.
 */
final class Locator {

    interface Cb { void on(Location loc, String src); }

    private Locator() {}

    static float acc(Location l) {
        return l.hasAccuracy() ? l.getAccuracy() : 9999f;
    }

    private static long ageMs(Location l) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.JELLY_BEAN_MR1)
            return (android.os.SystemClock.elapsedRealtimeNanos() - l.getElapsedRealtimeNanos()) / 1_000_000L;
        return System.currentTimeMillis() - l.getTime();
    }

    private static boolean stale(Location l) {
        return ageMs(l) > 20_000L;
    }

    private static float score(Location l) {
        return acc(l) + (stale(l) ? 10000f : 0f);
    }
    // موقع الواي فاي والأبراج داخل المباني قد يدّعي دقة 10 م وهو مخطئ بنحو 100 م (المسجد):
    // يُقبل احتياطاً فقط، فلا يُفضَّل على موقع الأقمار أو المدمج، ولا يُنهي الانتظار وحده
    private static float score(Location l, String src) {
        return score(l) + ("net".equals(src) ? 60f : 0f);
    }

    /** waitMs: أقصى انتظار. goodAcc: دقة كافية للتوقف فوراً. maxAgeMs: أقدم عمر مقبول لآخر موقع معروف. */
    @SuppressLint("MissingPermission")
    static void get(Context c, long waitMs, float goodAcc, long maxAgeMs, Cb cb) {
        LocationManager lm = (LocationManager) c.getSystemService(Context.LOCATION_SERVICE);
        if (lm == null) {
            cb.on(null, null);
            return;
        }
        final boolean[] fired = { false };
        final Location[] best = { null };
        final String[] bestSrc = { null };
        final int[] pending = { 0 };
        final List<CancellationSignal> signals = new ArrayList<>();
        Runnable finish = () -> {
            synchronized (fired) {
                if (fired[0]) return;
                fired[0] = true;
            }
            for (CancellationSignal cs : signals) try { cs.cancel(); } catch (Exception ignored) {}
            Location loc = best[0];
            String src = bestSrc[0];
            if (loc == null) {
                loc = lastKnown(lm, maxAgeMs);
                src = loc == null ? null : "last";
            }
            // آخر موقع في الخلفية: تبدأ به الشاشة عند فتح التطبيق
            if (loc != null && acc(loc) <= 300) SilentMode.savePos(c, loc);
            cb.on(loc, src);
        };
        boolean net = false, gps = false;
        try {
            net = lm.isProviderEnabled(LocationManager.NETWORK_PROVIDER);
            gps = lm.isProviderEnabled(LocationManager.GPS_PROVIDER);
        } catch (Exception ignored) {
        }
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R || (!net && !gps)) {
            finish.run();
            return;
        }
        List<String> providers = new ArrayList<>();
        if (net) providers.add(LocationManager.NETWORK_PROVIDER);
        if (gps) providers.add(LocationManager.GPS_PROVIDER);
        // المزوّد «المدمج» في أندرويد 12+: يجمع GPS والواي فاي والأبراج (أدق داخل المباني)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) try {
            if (lm.isProviderEnabled(LocationManager.FUSED_PROVIDER)) providers.add(LocationManager.FUSED_PROVIDER);
        } catch (Exception ignored) {}
        pending[0] = providers.size();
        for (String p : providers) {
            CancellationSignal cs = new CancellationSignal();
            signals.add(cs);
            final String src = LocationManager.GPS_PROVIDER.equals(p) ? "gps" : LocationManager.NETWORK_PROVIDER.equals(p) ? "net" : "fused";
            try {
                lm.getCurrentLocation(p, cs, ContextCompat.getMainExecutor(c), l -> {
                    boolean go;
                    synchronized (fired) {
                        if (fired[0]) return;
                        // موقع قديم محفوظ (أكثر من 20 ثانية) يُقبل احتياطاً فقط: لا يُفضَّل على موقع حديث ولا يُنهي الانتظار
                        // (الخلل: فحص الخروج أخذ موقعاً من داخل المسجد وأنت قد ابتعدت 280 م)
                        if (l != null && (best[0] == null || score(l, src) < score(best[0], bestSrc[0]))) {
                            best[0] = l;
                            bestSrc[0] = src;
                        }
                        go = (l != null && !stale(l) && acc(l) <= goodAcc && !"net".equals(src)) | --pending[0] <= 0;
                    }
                    if (go) finish.run();
                });
            } catch (Exception e) {
                boolean last;
                synchronized (fired) { last = --pending[0] <= 0; }
                if (last) finish.run();
            }
        }
        new Handler(Looper.getMainLooper()).postDelayed(finish, waitMs);
    }

    /**
     * قراءة دقيقة: تتبّع متصل بالأقمار الصناعية والمدمج طوال waitMs (كما يحدث والتطبيق مفتوح)،
     * لأن أول قراءة داخل المبنى تخطئ بنحو 80 م وتدّعي دقة 15 م، ثم تستقر مع استمرار التتبّع.
     * نأخذ آخر قراءة حديثة (الأكثر استقراراً)، وإلا الأدق. null إن لم يأتِ شيء.
     */
    @SuppressLint("MissingPermission")
    static void getPrecise(Context c, long waitMs, float goodAcc, Cb cb) {
        LocationManager lm = (LocationManager) c.getSystemService(Context.LOCATION_SERVICE);
        if (lm == null) { cb.on(null, null); return; }
        List<String> providers = new ArrayList<>();
        try { if (lm.isProviderEnabled(LocationManager.GPS_PROVIDER)) providers.add(LocationManager.GPS_PROVIDER); } catch (Exception ignored) {}
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) try {
            if (lm.isProviderEnabled(LocationManager.FUSED_PROVIDER)) providers.add(LocationManager.FUSED_PROVIDER);
        } catch (Exception ignored) {}
        if (providers.isEmpty()) { cb.on(null, null); return; }
        final boolean[] fired = { false };
        final Location[] last = { null }, best = { null };
        final String[] lastSrc = { null }, bestSrc = { null };
        final List<android.location.LocationListener> listeners = new ArrayList<>();
        Runnable finish = () -> {
            synchronized (fired) { if (fired[0]) return; fired[0] = true; }
            for (android.location.LocationListener l : listeners) try { lm.removeUpdates(l); } catch (Exception ignored) {}
            Location loc = null; String src = null;
            // آخر قراءة إن كانت دقتها معقولة، وإلا الأدق مما جاء
            if (last[0] != null && !stale(last[0]) && acc(last[0]) <= Math.max(goodAcc * 2, 30f)) { loc = last[0]; src = lastSrc[0]; }
            else if (best[0] != null && !stale(best[0])) { loc = best[0]; src = bestSrc[0]; }
            if (loc != null && acc(loc) <= 300) SilentMode.savePos(c, loc);
            cb.on(loc, loc == null ? null : src + "+");
        };
        for (String p : providers) {
            final String src = LocationManager.GPS_PROVIDER.equals(p) ? "gps" : "fused";
            android.location.LocationListener ll = l -> {
                synchronized (fired) {
                    if (fired[0] || l == null) return;
                    last[0] = l; lastSrc[0] = src;
                    if (best[0] == null || acc(l) < acc(best[0])) { best[0] = l; bestSrc[0] = src; }
                }
            };
            try {
                lm.requestLocationUpdates(p, 1000L, 0f, ll, Looper.getMainLooper());
                listeners.add(ll);
            } catch (Exception ignored) {}
        }
        if (listeners.isEmpty()) { cb.on(null, null); return; }
        new Handler(Looper.getMainLooper()).postDelayed(finish, waitMs);
    }

    @SuppressLint("MissingPermission")
    private static Location lastKnown(LocationManager lm, long maxAgeMs) {
        Location best = null;
        try {
            for (String p : lm.getProviders(true)) {
                Location l = lm.getLastKnownLocation(p);
                if (l != null && (best == null || l.getTime() > best.getTime())) best = l;
            }
        } catch (SecurityException ignored) {
        }
        if (best == null || System.currentTimeMillis() - best.getTime() > maxAgeMs) return null;
        return best;
    }
}
