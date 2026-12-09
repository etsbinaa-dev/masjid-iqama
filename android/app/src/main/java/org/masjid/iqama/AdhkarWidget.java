package org.masjid.iqama;

import android.appwidget.AppWidgetManager;
import android.appwidget.AppWidgetProvider;
import android.content.Context;

/** ودجت أذكار الآن: أذكار الوقت الحالي، والضغط يفتحها. الرسم كله في PrayerWidget.refresh مع باقي الودجات. */
public class AdhkarWidget extends AppWidgetProvider {
    @Override
    public void onUpdate(Context c, AppWidgetManager m, int[] ids) {
        PrayerWidget.refresh(c);
    }

    @Override
    public void onAppWidgetOptionsChanged(Context c, AppWidgetManager m, int id, android.os.Bundle o) {
        PrayerWidget.refresh(c);
    }
}
