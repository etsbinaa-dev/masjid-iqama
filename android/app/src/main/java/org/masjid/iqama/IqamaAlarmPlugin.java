package org.masjid.iqama;

import android.Manifest;
import android.content.Intent;
import android.net.Uri;
import android.os.Build;
import android.provider.Settings;
import androidx.core.app.ActivityCompat;
import com.getcapacitor.JSArray;
import com.getcapacitor.JSObject;
import com.getcapacitor.Plugin;
import com.getcapacitor.PluginCall;
import com.getcapacitor.PluginMethod;
import com.getcapacitor.annotation.CapacitorPlugin;
import org.json.JSONObject;

/** الجسر بين شاشة التطبيق (JavaScript) ونظام التنبيه. */
@CapacitorPlugin(name = "IqamaAlarm")
public class IqamaAlarmPlugin extends Plugin {

    @PluginMethod
    public void schedule(PluginCall call) {
        JSArray alarms = call.getArray("alarms");
        if (alarms == null) {
            call.reject("alarms missing");
            return;
        }
        // الصامت يتبع الموقع: جدول كل المساجد (المكان وأوقات الإقامة)
        JSArray table = call.getArray("silentAll");
        if (table != null) SilentPlan.setTable(getContext(), table, call.getInt("silentMin", 15));
        IqamaAlarms.replaceAll(getContext(), alarms, call.getArray("variants"));
        call.resolve();
    }

    /** المشرف: فحص مسائي لعدد الاقتراحات المنتظرة (on=false يوقفه). */
    @PluginMethod
    public void setAdminCheck(PluginCall call) {
        AdminCheck.configure(getContext(), Boolean.TRUE.equals(call.getBoolean("on", false)), call.getString("url"), call.getString("key"));
        call.resolve();
    }

    @PluginMethod
    public void cancelAll(PluginCall call) {
        IqamaAlarms.cancelAll(getContext());
        SilentPlan.setTable(getContext(), new org.json.JSONArray(), 15);
        call.resolve();
    }

    @PluginMethod
    public void test(PluginCall call) {
        try {
            JSONObject a = new JSONObject();
            a.put("id", 99);
            a.put("title", call.getString("title", "تجربة التنبيه"));
            a.put("body", call.getString("body", ""));
            a.put("repeat", false);
            a.put("sound", call.getString("sound", "hayya"));
            a.put("snooze", call.getInt("snooze", 5));
            long at = System.currentTimeMillis() + call.getInt("seconds", 5) * 1000L;
            IqamaAlarms.setAlarm(getContext(), a, at);
            call.resolve();
        } catch (Exception e) {
            call.reject(e.getMessage());
        }
    }

    /** هل يسمح الجوال بقراءة الموقع والتطبيق مغلق ("السماح طوال الوقت")؟ */
    @PluginMethod
    public void bgLocationStatus(PluginCall call) {
        JSObject r = new JSObject();
        r.put("granted", LocationCheck.allowed(getContext()));
        call.resolve(r);
    }

    /**
     * يطلب إذن "السماح طوال الوقت": في أندرويد 11 وما بعده يفتح الجوال صفحة إذن الموقع
     * فيختار الشخص "السماح طوال الوقت"؛ وإن لم تُفتح نفتح صفحة إعدادات التطبيق.
     */
    @PluginMethod
    public void requestBgLocation(PluginCall call) {
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                // أول مرة (أو إن سمح الجوال بالسؤال مجدداً) نطلب الإذن؛ بعد الرفض المتكرر لا يظهر الطلب فنفتح الإعدادات
                android.content.SharedPreferences sp = getContext().getSharedPreferences("iqama_alarms", 0);
                if (ActivityCompat.shouldShowRequestPermissionRationale(getActivity(), Manifest.permission.ACCESS_BACKGROUND_LOCATION)
                    || !sp.getBoolean("bgAsked", false)) {
                    sp.edit().putBoolean("bgAsked", true).apply();
                    ActivityCompat.requestPermissions(getActivity(),
                        new String[] { Manifest.permission.ACCESS_BACKGROUND_LOCATION }, 4242);
                } else {
                    Intent i = new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                        Uri.fromParts("package", getContext().getPackageName(), null));
                    i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                    getContext().startActivity(i);
                }
            }
            call.resolve();
        } catch (Exception e) {
            call.reject(e.getMessage());
        }
    }

    /** يحفظ ملف صوت (من الواجهة، بصيغة base64) في مجلد sounds ليشغّله التنبيه والتطبيق مغلق. */
    @PluginMethod
    public void saveSound(PluginCall call) {
        String name = call.getString("name", "");
        String data = call.getString("data");
        // اسم بسيط فقط (حروف وأرقام ونقطة وشرطة)، لا مسارات
        if (data == null || !name.matches("[A-Za-z0-9_.-]{1,64}") || name.startsWith(".")) {
            call.reject("bad sound");
            return;
        }
        try {
            java.io.File f = AdhanService.soundFile(getContext(), name);
            java.io.File dir = f.getParentFile();
            if (dir != null && !dir.exists() && !dir.mkdirs()) throw new java.io.IOException("mkdir");
            java.io.File tmp = new java.io.File(dir, name + ".tmp");
            try (java.io.FileOutputStream out = new java.io.FileOutputStream(tmp)) {
                out.write(android.util.Base64.decode(data, android.util.Base64.DEFAULT));
            }
            if (!tmp.renameTo(f)) throw new java.io.IOException("rename");
            JSObject r = new JSObject();
            r.put("size", f.length());
            call.resolve(r);
        } catch (Exception e) {
            call.reject(e.getMessage());
        }
    }

    /** حجم ملف صوت محفوظ (0 إن لم يوجد)، لتعرف الواجهة هل تحتاج نسخه مرة أخرى. */
    @PluginMethod
    public void soundInfo(PluginCall call) {
        String name = call.getString("name", "");
        JSObject r = new JSObject();
        java.io.File f = name.matches("[A-Za-z0-9_.-]{1,64}") ? AdhanService.soundFile(getContext(), name) : null;
        r.put("size", f != null && f.exists() ? f.length() : 0);
        call.resolve(r);
    }

    /** ما يدعمه هذا النظام الداخلي، لتُظهر الواجهة الإعدادات المناسبة. */
    @PluginMethod
    public void features(PluginCall call) {
        JSObject r = new JSObject();
        r.put("snooze", true);
        r.put("silent", true);
        r.put("silentLog", true);
        r.put("silentRestore", true);
        r.put("silentV2", true);
        r.put("bgLog", true);
        r.put("widget", true);
        r.put("widget2", true);
        r.put("silentV3", true);
        r.put("widget3", true);
        r.put("miss", true);
        r.put("missLog", true);
        r.put("silentV4", true);
        r.put("silentLeave", true);
        r.put("bgPos", true);
        r.put("silentKeep", true);
        r.put("notifTimeout", true);
        r.put("silentFast", true);
        r.put("silentV5", true);
        r.put("silentFixed", true);
        r.put("bgAll", true);
        r.put("restoreRetry", true);
        r.put("adminCheck", true);
        r.put("silentVerify", true);
        r.put("liveBar", true);
        r.put("apkInstall", true);
        r.put("liveTest", true);
        r.put("silentZr", true);
        call.resolve(r);
    }

    /** موعد فحص الصامت القادم (أو التجهيز القادم قبل الصلاة). */
    @PluginMethod
    public void silentNext(PluginCall call) {
        long[] n = IqamaAlarms.nextSilentInfo(getContext(), System.currentTimeMillis());
        JSObject r = new JSObject();
        r.put("at", n[0]);
        r.put("plan", n[1] == 1);
        call.resolve(r);
    }

    /** آخر موقع أخذه الجوال في الخلفية. */
    @PluginMethod
    public void bgLastPos(PluginCall call) {
        try {
            call.resolve(JSObject.fromJSONObject(SilentMode.lastPos(getContext())));
        } catch (Exception e) {
            call.resolve(new JSObject());
        }
    }

    /** سجل آخر أحداث الصامت. */
    @PluginMethod
    public void silentHistory(PluginCall call) {
        JSObject r = new JSObject();
        r.put("items", SilentMode.history(getContext()).toString());
        call.resolve(r);
    }

    /** آخر «تخطيط» للصامت (للتشخيص). */
    @PluginMethod
    public void silentPlanLog(PluginCall call) {
        try {
            call.resolve(JSObject.fromJSONObject(SilentPlan.lastLog(getContext())));
        } catch (Exception e) {
            call.resolve(new JSObject());
        }
    }

    /** عدد الأماكن المحفوظة «لست في المسجد». */
    @PluginMethod
    public void silentExclusions(PluginCall call) {
        JSObject r = new JSObject();
        r.put("count", SilentMode.exclusions(getContext()).length());
        call.resolve(r);
    }

    @PluginMethod
    public void clearSilentExclusions(PluginCall call) {
        SilentMode.clearExclusions(getContext());
        call.resolve();
    }

    /** طلب من الودجت ينتظر الواجهة (مثل فتح القبلة)، ويُمسح بعد قراءته. */
    @PluginMethod
    public void widgetAction(PluginCall call) {
        JSObject r = new JSObject();
        r.put("action", PrayerWidget.popAction(getContext()));
        call.resolve(r);
    }

    /** بيانات الودجت: اسم المسجد وأوقات ثمانية أيام {name, days}. */
    @PluginMethod
    public void setWidget(PluginCall call) {
        try {
            PrayerWidget.setMain(getContext(), new JSONObject(call.getData().toString()));
            call.resolve();
        } catch (Exception e) {
            call.reject(e.getMessage());
        }
    }

    /** نتيجة آخر اختيار لأقرب مسجد في الخلفية (قبل الصلاة والتطبيق مغلق). */
    @PluginMethod
    public void bgLog(PluginCall call) {
        try {
            call.resolve(JSObject.fromJSONObject(LocationCheck.lastLog(getContext())));
        } catch (Exception e) {
            call.resolve(new JSObject());
        }
    }

    /** يرجع الصوت إن فات موعد إرجاعه (يُستدعى عند فتح التطبيق). */
    @PluginMethod
    public void silentRestoreIfDue(PluginCall call) {
        SilentMode.restoreIfDue(getContext());
        call.resolve();
    }

    /** نتيجة آخر فحص للصامت في المسجد (مجدول أو اختبار). */
    @PluginMethod
    public void silentLog(PluginCall call) {
        try {
            call.resolve(JSObject.fromJSONObject(SilentMode.lastLog(getContext())));
        } catch (Exception e) {
            call.resolve(new JSObject());
        }
    }

    /** آخر فحص «فاتتك الجماعة؟» (للتشخيص). */
    @PluginMethod
    public void missLog(PluginCall call) {
        try {
            call.resolve(JSObject.fromJSONObject(MissCheck.lastLog(getContext())));
        } catch (Exception e) {
            call.resolve(new JSObject());
        }
    }

    /** «اختبر الآن»: يفحص الموقع فوراً مقابل المساجد المرسلة، ويصمت الجوال دقيقة إن كان داخل أحدها. */
    @PluginMethod
    public void silentTest(PluginCall call) {
        try {
            JSONObject a = new JSONObject();
            a.put("mins", call.getInt("mins", 1));
            a.put("mosques", call.getArray("mosques"));
            SilentMode.check(getContext(), a, false, r -> {
                try {
                    call.resolve(JSObject.fromJSONObject(r));
                } catch (Exception e) {
                    call.reject(e.getMessage());
                }
            });
        } catch (Exception e) {
            call.reject(e.getMessage());
        }
    }

    /** هل أُعطي التطبيق إذن «عدم الإزعاج» (ليضع الجوال على الصامت في المسجد)؟ */
    @PluginMethod
    public void dndStatus(PluginCall call) {
        JSObject r = new JSObject();
        r.put("granted", SilentMode.policyGranted(getContext()));
        call.resolve(r);
    }

    /** يفتح صفحة إذن «عدم الإزعاج» في إعدادات الجوال. */
    @PluginMethod
    public void requestDnd(PluginCall call) {
        try {
            Intent i = new Intent(Settings.ACTION_NOTIFICATION_POLICY_ACCESS_SETTINGS);
            i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            getContext().startActivity(i);
            call.resolve();
        } catch (Exception e) {
            call.reject(e.getMessage());
        }
    }

    @PluginMethod
    public void stopSound(PluginCall call) {
        AlarmReceiver.stopSound();
        call.resolve();
    }

    /**
     * تحديث بضغطتين: ينزّل ملف التطبيق إلى ذاكرة التطبيق المؤقتة، ثم يفتح نافذة التثبيت في أندرويد.
     * أول مرة قد يطلب أندرويد السماح للتطبيق بتثبيت التحديثات: نفتح تلك الصفحة ونرجع {perm:true}.
     */
    /** الشريط الحي: تجربة فورية، وحالته للتقرير. */
    @PluginMethod
    public void liveBarTest(PluginCall call) {
        LiveBar.test(getContext());
        call.resolve();
    }

    @PluginMethod
    public void liveBarStatus(PluginCall call) {
        try { call.resolve(JSObject.fromJSONObject(LiveBar.status(getContext()))); }
        catch (Exception e) { call.reject(String.valueOf(e.getMessage())); }
    }

    @PluginMethod
    public void installApk(PluginCall call) {
        final String url = call.getString("url", "");
        new Thread(() -> {
            try {
                android.content.Context c = getContext();
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && !c.getPackageManager().canRequestPackageInstalls()) {
                    Intent s = new Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:" + c.getPackageName()))
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                    c.startActivity(s);
                    JSObject r = new JSObject(); r.put("perm", true); call.resolve(r);
                    return;
                }
                java.io.File f = new java.io.File(c.getCacheDir(), "update.apk");
                java.net.HttpURLConnection h = null;
                String u = url;
                // روابط GitHub تحوّل إلى خادم آخر: نتبع التحويل يدوياً (حتى 5 مرات)
                for (int k = 0; k < 5; k++) {
                    h = (java.net.HttpURLConnection) new java.net.URL(u).openConnection();
                    h.setInstanceFollowRedirects(false);
                    h.setConnectTimeout(20000);
                    h.setReadTimeout(30000);
                    int code = h.getResponseCode();
                    if (code >= 300 && code < 400 && h.getHeaderField("Location") != null) { u = h.getHeaderField("Location"); h.disconnect(); continue; }
                    if (code != 200) throw new Exception("HTTP " + code);
                    break;
                }
                try (java.io.InputStream in = h.getInputStream(); java.io.FileOutputStream out = new java.io.FileOutputStream(f)) {
                    byte[] buf = new byte[65536];
                    int n;
                    while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
                }
                h.disconnect();
                Uri uri = androidx.core.content.FileProvider.getUriForFile(c, c.getPackageName() + ".fileprovider", f);
                Intent i = new Intent(Intent.ACTION_VIEW).setDataAndType(uri, "application/vnd.android.package-archive")
                    .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_ACTIVITY_NEW_TASK);
                c.startActivity(i);
                JSObject r = new JSObject(); r.put("ok", true); call.resolve(r);
            } catch (Exception e) {
                call.reject(String.valueOf(e.getMessage()));
            }
        }).start();
    }
}
