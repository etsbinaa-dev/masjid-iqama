package org.masjid.iqama;

import android.content.Intent;
import android.os.Bundle;
import com.getcapacitor.BridgeActivity;

public class MainActivity extends BridgeActivity {

    @Override
    public void onCreate(Bundle savedInstanceState) {
        // نظام التنبيه الخاص بالتطبيق (يشغّل الصوت على صوت المنبّه)
        registerPlugin(IqamaAlarmPlugin.class);
        PrayerWidget.takeIntent(this, getIntent());
        super.onCreate(savedInstanceState);
    }

    @Override
    protected void onNewIntent(Intent intent) {
        // زر القبلة في الودجت والتطبيق مفتوح في الخلفية
        PrayerWidget.takeIntent(this, intent);
        super.onNewIntent(intent);
    }
}
