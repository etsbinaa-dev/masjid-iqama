package org.masjid.iqama;

import android.appwidget.AppWidgetManager;
import android.appwidget.AppWidgetProvider;
import android.content.Context;

/** ودجت الصامت في المسجد: الحالة الآن وزر «أرجع الصوت». الرسم كله في PrayerWidget.refresh مع باقي الودجات. */
public class SilentWidget extends AppWidgetProvider {
    @Override
    public void onUpdate(Context c, AppWidgetManager m, int[] ids) {
        PrayerWidget.refresh(c);
    }

    @Override
    public void onAppWidgetOptionsChanged(Context c, AppWidgetManager m, int id, android.os.Bundle o) {
        PrayerWidget.refresh(c);
    }
}
