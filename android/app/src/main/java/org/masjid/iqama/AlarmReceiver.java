package org.masjid.iqama;

import android.Manifest;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.SharedPreferences;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.content.res.AssetFileDescriptor;
import android.media.AudioAttributes;
import android.media.MediaPlayer;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.os.PowerManager;
import android.os.VibrationEffect;
import android.os.Vibrator;
import android.os.VibratorManager;
import androidx.core.app.NotificationCompat;
import androidx.core.app.NotificationManagerCompat;
import androidx.core.content.ContextCompat;
import org.json.JSONObject;

/**
 * يستقبل موعد التنبيه: يعرض إشعاراً صامتاً، ويشغّل "حي على الصلاة" بنفسه على صوت المنبّه
 * (مثل منبّه الساعة) فيُسمع حتى في الوضع الصامت، ثم يجدول الموعد القادم.
 */
public class AlarmReceiver extends BroadcastReceiver {

    static final String ACTION_STOP = "org.masjid.iqama.IQAMA_STOP";
    static final String ACTION_SNOOZE = "org.masjid.iqama.IQAMA_SNOOZE";
    static final String EXTRA_NID = "nid";
    private static final String CHANNEL_ID = "iqama_silent";
    private static final long MAX_PLAY_MS = 15000;

    private static MediaPlayer player;
    private static PowerManager.WakeLock wakeLock;
    private static PendingResult pending;
    private static final Handler handler = new Handler(Looper.getMainLooper());
    private static final java.util.Map<Integer, Long> lastFired = new java.util.HashMap<>();

    @Override
    public void onReceive(Context context, Intent intent) {
        Context c = context.getApplicationContext();
        // زر «أرجع الصوت الآن» في إشعار الصامت
        if (SilentMode.ACTION_UNSILENCE.equals(intent.getAction())) {
            SilentMode.restore(c);
            return;
        }
        if (SilentMode.ACTION_NOT_MOSQUE.equals(intent.getAction())) {
            SilentMode.notMosque(c);
            return;
        }
        // شبكة أمان: أي تنبيه يصل بعد موعد إرجاع الصوت يرجعه
        // (إلا تنبيه الإرجاع نفسه: يعمل أدناه وينتظر حتى يتحقق أن الصوت رجع)
        String raw = intent.getStringExtra(IqamaAlarms.EXTRA_ALARM);
        if (raw == null || !(raw.contains("silentRestore") || raw.contains("silentBackup"))) SilentMode.restoreIfDue(c);
        if (ACTION_STOP.equals(intent.getAction())) {
            stopSound();
            return;
        }
        // «ذكّرني بعد N د»: يوقف الصوت ويخفي الإشعار ويجدول تنبيهاً واحداً بعد N دقائق
        if (ACTION_SNOOZE.equals(intent.getAction())) {
            stopSound();
            try {
                NotificationManagerCompat.from(c).cancel(intent.getIntExtra(EXTRA_NID, 0));
                snooze(c, new JSONObject(intent.getStringExtra(IqamaAlarms.EXTRA_ALARM)));
            } catch (Exception ignored) {}
            return;
        }
        JSONObject a;
        try {
            a = new JSONObject(intent.getStringExtra(IqamaAlarms.EXTRA_ALARM));
        } catch (Exception e) {
            return;
        }
        long now = System.currentTimeMillis();
        // الموعد القادم بعد دقيقة على الأقل، حتى لو وصل التنبيه قبل وقته بلحظة
        if (a.optBoolean("repeat", true)) IqamaAlarms.scheduleNext(c, a, now + 60_000L);
        // فحص الموقع قبل الصلاة بساعة: لا صوت ولا إشعار، فقط اختيار أقرب مسجد
        // الصامت في المسجد: فحص الموقع عند وقت الإقامة، أو إرجاع الصوت بعد انتهاء المدة
        if (a.optBoolean("silentRestore", false)) {
            PendingResult pr = goAsync();
            SilentMode.restore(c, pr::finish);
            return;
        }
        // المشرف: فحص الاقتراحات المنتظرة مرة كل مساء
        if (a.optBoolean("adminCheck", false)) {
            PendingResult pr = goAsync();
            AdminCheck.run(c, pr::finish);
            return;
        }
        // الإرجاع الاحتياطي (بعد 3 دقائق): يتحقق أن الصوت رجع فعلاً، وإلا يحاول من جديد
        if (a.optBoolean("silentBackup", false)) {
            PendingResult pr = goAsync();
            SilentMode.verifyRestored(c, pr::finish);
            return;
        }
        // محرك الصامت (ومنبهات النظام القديم: التخطيط وفحص الخروج تذهب إليه)
        if (a.optBoolean("silentEngine", false) || a.optBoolean("silentPlan", false) || a.optBoolean("silentLeave", false)) {
            if (LocationService.start(c, "engine", a)) return;
            PendingResult pr = goAsync();
            SilentEngine.tick(c, pr::finish);
            return;
        }
        // الفحصان يعملان داخل خدمة أمامية قصيرة ليحصلا على GPS والواي فاي كاملين؛
        // إن رفض أندرويد بدءها نفحص هنا بالطريقة القديمة
        if (a.optBoolean("silent", false)) {
            if (LocationService.start(c, "silent", a)) return;
            PendingResult pr = goAsync();
            SilentMode.check(c, a, true, r -> pr.finish());
            return;
        }
        // «فاتتك الجماعة؟»: فحص موقع واحد بعد إقامة أقرب مسجد بـ3 دقائق
        if (a.optBoolean("miss", false)) {
            if (LocationService.start(c, "miss", a)) return;
            PendingResult pr = goAsync();
            MissCheck.run(c, a, pr::finish);
            return;
        }
        if (a.optBoolean("check", false)) {
            if (LocationService.start(c, "check", a)) return;
            LocationCheck.run(c, a.optInt("slot"), goAsync());
            return;
        }
        // حماية: لا يرنّ نفس التنبيه مرتين خلال دقيقة
        // تنبيه متوقف (أثناء السفر): لا صوت ولا إشعار، والموعد القادم مجدول أعلاه
        if (a.optBoolean("off", false)) return;
        synchronized (lastFired) {
            Long last = lastFired.get(a.optInt("id"));
            if (last != null && now - last < 60_000L) return;
            lastFired.put(a.optInt("id"), now);
        }
        // الجوال صامت منّا في المسجد الآن: أنت في المسجد أصلاً، فلا يرنّ تنبيه الإقامة
        // (الصامت يترك المنبّهات تعمل، وتنبيهنا يعمل كمنبّه، فكان يرنّ في الصلاة)
        SharedPreferences silSp = c.getSharedPreferences("iqama_silent", Context.MODE_PRIVATE);
        if (silSp.contains("before") && silSp.getLong("until", 0) > now) return;
        String sound = a.optString("sound", "hayya");
        // صوت طويل من ملف (مثل الأذان كاملاً للفجر): تشغّله خدمة أمامية بإشعارها الخاص.
        // إن لم يوجد الملف أو تعذّر بدء الخدمة نرجع إلى «حي على الصلاة»
        if (sound.startsWith("file:")) {
            if (AdhanService.start(c, sound.substring(5), a)) return;
            sound = "hayya";
        }
        showNotification(c, a);
        // الصوت المختار في الإعدادات: hayya (حي على الصلاة) أو chime (جرس) أو vibrate (اهتزاز فقط)
        playSound(c, goAsync(), sound);
    }

    /** تنبيه واحد (لا يتكرر) بعد عدد الدقائق المختار، برقم مختلف حتى لا يلغي التنبيه اليومي. */
    static void snooze(Context c, JSONObject a) throws Exception {
        int mins = Math.max(1, a.optInt("snooze", 5));
        JSONObject s = new JSONObject(a.toString());
        s.put("id", 5000 + (a.optInt("id") % 5000));
        s.put("repeat", false);
        s.put("check", false);
        String title = a.optString("title").replaceFirst("^تذكير: ", "");
        s.put("title", "تذكير: " + title);
        IqamaAlarms.setAlarm(c, s, System.currentTimeMillis() + mins * 60_000L);
    }

    /** زر «ذكّرني بعد N د» لإشعار تنبيه (يستعمله الإشعار العادي وإشعار الأذان). */
    static void addSnoozeAction(Context c, NotificationCompat.Builder b, JSONObject a, int nid) {
        int mins = a.optInt("snooze", 5);
        if (mins <= 0) return;
        Intent i = new Intent(c, AlarmReceiver.class).setAction(ACTION_SNOOZE)
            .putExtra(IqamaAlarms.EXTRA_ALARM, a.toString()).putExtra(EXTRA_NID, nid);
        int flags = PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE;
        PendingIntent pi = PendingIntent.getBroadcast(c, 2000 + (a.optInt("id") % 5000), i, flags);
        b.addAction(0, "ذكّرني بعد " + mins + " د", pi);
    }

    private static Vibrator vibrator;

    private static synchronized void playSound(Context c, PendingResult result, String sound) {
        stopSound();
        pending = result;
        PowerManager pm = (PowerManager) c.getSystemService(Context.POWER_SERVICE);
        if (pm != null) {
            wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "iqama:sound");
            wakeLock.acquire(MAX_PLAY_MS + 5000);
        }
        if ("vibrate".equals(sound)) {
            vibrate(c);
            handler.postDelayed(AlarmReceiver::stopSound, 4000);
            return;
        }
        try {
            player = new MediaPlayer();
            player.setAudioAttributes(new AudioAttributes.Builder()
                .setUsage(AudioAttributes.USAGE_ALARM)
                .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                .build());
            int res = "chime".equals(sound) ? R.raw.iqama_chime : R.raw.hayya_salah;
            AssetFileDescriptor afd = c.getResources().openRawResourceFd(res);
            player.setDataSource(afd.getFileDescriptor(), afd.getStartOffset(), afd.getLength());
            afd.close();
            player.setOnCompletionListener(mp -> stopSound());
            player.setOnErrorListener((mp, what, extra) -> {
                stopSound();
                return true;
            });
            player.prepare();
            player.start();
            handler.postDelayed(AlarmReceiver::stopSound, MAX_PLAY_MS);
        } catch (Exception e) {
            stopSound();
        }
    }

    /** اهتزاز فقط، كاهتزاز المنبّه (يعمل في الوضع الصامت). */
    private static void vibrate(Context c) {
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                VibratorManager vm = (VibratorManager) c.getSystemService(Context.VIBRATOR_MANAGER_SERVICE);
                vibrator = vm != null ? vm.getDefaultVibrator() : null;
            } else {
                vibrator = (Vibrator) c.getSystemService(Context.VIBRATOR_SERVICE);
            }
            if (vibrator == null) return;
            long[] pattern = { 0, 600, 300, 600, 300, 900 };
            AudioAttributes attrs = new AudioAttributes.Builder()
                .setUsage(AudioAttributes.USAGE_ALARM)
                .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                .build();
            vibrator.vibrate(VibrationEffect.createWaveform(pattern, -1), attrs);
        } catch (Exception ignored) {}
    }

    /** يوقف الصوت ويحرّر كل شيء. آمن للاستدعاء أكثر من مرة. */
    static synchronized void stopSound() {
        AdhanService.stopNow();
        handler.removeCallbacksAndMessages(null);
        if (vibrator != null) {
            try {
                vibrator.cancel();
            } catch (Exception ignored) {}
            vibrator = null;
        }
        if (player != null) {
            try {
                player.stop();
            } catch (Exception ignored) {}
            player.release();
            player = null;
        }
        if (wakeLock != null) {
            if (wakeLock.isHeld()) wakeLock.release();
            wakeLock = null;
        }
        if (pending != null) {
            pending.finish();
            pending = null;
        }
    }

    private static void showNotification(Context c, JSONObject a) {
        if (Build.VERSION.SDK_INT >= 33
            && ContextCompat.checkSelfPermission(c, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
            return;
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            NotificationManager nm = c.getSystemService(NotificationManager.class);
            if (nm != null && nm.getNotificationChannel(CHANNEL_ID) == null) {
                NotificationChannel ch = new NotificationChannel(CHANNEL_ID, "تنبيه الإقامة", NotificationManager.IMPORTANCE_HIGH);
                ch.setDescription("إشعار الإقامة؛ الصوت يشغّله التطبيق على صوت المنبّه");
                ch.setSound(null, null);
                ch.enableVibration(true);
                nm.createNotificationChannel(ch);
            }
        }
        int flags = PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE;
        Intent open = new Intent(c, MainActivity.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TOP);
        PendingIntent openPi = PendingIntent.getActivity(c, 0, open, flags);
        Intent stop = new Intent(c, AlarmReceiver.class).setAction(ACTION_STOP);
        PendingIntent stopPi = PendingIntent.getBroadcast(c, 1000, stop, flags);

        NotificationCompat.Builder b = new NotificationCompat.Builder(c, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_stat_iqama)
            .setColor(0xFFD4A84B)
            .setContentTitle(a.optString("title"))
            .setContentText(a.optString("body"))
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setCategory(NotificationCompat.CATEGORY_ALARM)
            .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
            .setSilent(true)
            .setAutoCancel(true)
            .setContentIntent(openPi)
            .setDeleteIntent(stopPi)
            .addAction(0, "إيقاف الصوت", stopPi);
        addSnoozeAction(c, b, a, a.optInt("id"));
        // يختفي الإشعار وحده بعد الإقامة بربع ساعة (كان يبقى ساعات في قائمة الإشعارات)
        int iq = a.optInt("iq", -1);
        long keepMin = 60;
        if (iq >= 0) {
            java.util.Calendar now = java.util.Calendar.getInstance();
            int nowMin = now.get(java.util.Calendar.HOUR_OF_DAY) * 60 + now.get(java.util.Calendar.MINUTE);
            long left = ((iq + 15 - nowMin) % 1440 + 1440) % 1440;
            if (left <= 180) keepMin = Math.max(5, left);
        }
        b.setTimeoutAfter(keepMin * 60_000L);
        try {
            NotificationManagerCompat.from(c).notify(a.optInt("id"), b.build());
        } catch (SecurityException ignored) {}
    }
}
