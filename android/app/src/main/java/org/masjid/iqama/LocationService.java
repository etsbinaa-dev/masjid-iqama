package org.masjid.iqama;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.content.pm.ServiceInfo;
import android.os.Build;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import androidx.core.app.NotificationCompat;
import androidx.core.app.ServiceCompat;
import androidx.core.content.ContextCompat;
import org.json.JSONObject;

/**
 * خدمة أمامية قصيرة (ثوانٍ) أثناء فحص الموقع والتطبيق مغلق: الصامت في المسجد، واختيار أقرب مسجد قبل الصلاة.
 * أندرويد يقيّد الموقع للتطبيقات في الخلفية (موقع تقريبي ± 400 م أو لا شيء)، أما الخدمة الأمامية
 * فتأخذ GPS والواي فاي كاملين. في أندرويد 12+ لا يظهر إشعارها أصلاً إن انتهت خلال 10 ثوانٍ.
 */
public class LocationService extends Service {

    private static final String CH = "iqama_check";
    private static final int NOTIF_ID = 3980;
    private static final String EXTRA_KIND = "kind";
    private int active = 0;
    private final Handler handler = new Handler(Looper.getMainLooper());

    /** يبدأ الخدمة للفحص؛ false إن رفض أندرويد بدءها (فيفحص المستدعي بالطريقة القديمة). */
    static boolean start(Context c, String kind, JSONObject alarm) {
        try {
            Intent i = new Intent(c, LocationService.class)
                .putExtra(EXTRA_KIND, kind)
                .putExtra(IqamaAlarms.EXTRA_ALARM, alarm.toString());
            ContextCompat.startForegroundService(c, i);
            return true;
        } catch (Exception e) {
            return false;
        }
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        try {
            ServiceCompat.startForeground(this, NOTIF_ID, notification(),
                Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q ? ServiceInfo.FOREGROUND_SERVICE_TYPE_LOCATION : 0);
        } catch (Exception e) {
            // لم يُسمح بالخدمة الأمامية: نفحص على أي حال (قد يكون الموقع أضعف)
        }
        active++;
        Runnable done = () -> {
            active--;
            if (active <= 0) stopAll();
        };
        try {
            String kind = intent == null ? null : intent.getStringExtra(EXTRA_KIND);
            JSONObject a = new JSONObject(intent.getStringExtra(IqamaAlarms.EXTRA_ALARM));
            if ("silent".equals(kind)) SilentMode.check(this, a, true, r -> done.run());
            else if ("miss".equals(kind)) MissCheck.run(this, a, done);
            else if ("engine".equals(kind) || "leave".equals(kind) || "plan".equals(kind)) SilentEngine.tick(this, done);
            else LocationCheck.run(this, a.optInt("slot"), done);
        } catch (Exception e) {
            done.run();
        }
        // أمان: لا تبقى الخدمة أكثر من 75 ثانية مهما حدث (الفحص العادي 15 ث + التتبّع المتصل قرب المسجد 30 ث)
        handler.postDelayed(this::stopAll, 75_000L);
        return START_NOT_STICKY;
    }

    private void stopAll() {
        handler.removeCallbacksAndMessages(null);
        try { ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE); } catch (Exception ignored) {}
        stopSelf();
    }

    private Notification notification() {
        NotificationManager nm = getSystemService(NotificationManager.class);
        if (nm != null && Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && nm.getNotificationChannel(CH) == null) {
            NotificationChannel ch = new NotificationChannel(CH, "تحديد الموقع قبل الصلاة", NotificationManager.IMPORTANCE_MIN);
            ch.setSound(null, null);
            ch.enableVibration(false);
            nm.createNotificationChannel(ch);
        }
        return new NotificationCompat.Builder(this, CH)
            .setSmallIcon(R.drawable.ic_stat_iqama)
            .setContentTitle("🕌 يحدد موقعك قبل الصلاة…")
            .setSilent(true)
            .setPriority(NotificationCompat.PRIORITY_MIN)
            .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_DEFERRED)
            .build();
    }

    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }
}
