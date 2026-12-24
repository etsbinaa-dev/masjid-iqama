package org.masjid.iqama;

import android.app.Activity;
import android.appwidget.AppWidgetManager;
import android.content.Intent;
import android.os.Bundle;

/**
 * «إعدادات الودجت» من الضغط المطوّل على الودجت: يفتح صفحة «العرض والودجت» في التطبيق
 * (الشفافية، شريط الزخرفة، الألوان...). اختياري عند وضع الودجت، فلا يظهر حينها.
 */
public class WidgetConfigActivity extends Activity {
    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);
        int id = getIntent() == null ? AppWidgetManager.INVALID_APPWIDGET_ID
            : getIntent().getIntExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, AppWidgetManager.INVALID_APPWIDGET_ID);
        setResult(RESULT_OK, new Intent().putExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, id));
        try {
            startActivity(new Intent(this, MainActivity.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                .putExtra(PrayerWidget.EXTRA_ACTION, "settings:view"));
        } catch (Exception ignored) {}
        finish();
    }
}
