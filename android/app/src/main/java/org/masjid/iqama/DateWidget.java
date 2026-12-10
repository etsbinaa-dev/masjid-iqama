package org.masjid.iqama;

import android.appwidget.AppWidgetManager;
import android.appwidget.AppWidgetProvider;
import android.content.Context;

/** ودجت «اليوم والتاريخ الهجري». الرسم في DateDraw ويُستدعى من PrayerWidget.refresh. */
public class DateWidget extends AppWidgetProvider {
    @Override
    public void onUpdate(Context c, AppWidgetManager m, int[] ids) {
        PrayerWidget.refresh(c);
    }

    @Override
    public void onAppWidgetOptionsChanged(Context c, AppWidgetManager m, int id, android.os.Bundle o) {
        PrayerWidget.refresh(c);
    }
}
