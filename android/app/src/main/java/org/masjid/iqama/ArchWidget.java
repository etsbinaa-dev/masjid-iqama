package org.masjid.iqama;

import android.appwidget.AppWidgetManager;
import android.appwidget.AppWidgetProvider;
import android.content.Context;

/** ودجت «باب المسجد»: قوس فيه سماء اللحظة والإقامة القادمة. الرسم في ArchDraw ويُستدعى من PrayerWidget.refresh. */
public class ArchWidget extends AppWidgetProvider {
    @Override
    public void onUpdate(Context c, AppWidgetManager m, int[] ids) {
        PrayerWidget.refresh(c);
    }

    @Override
    public void onAppWidgetOptionsChanged(Context c, AppWidgetManager m, int id, android.os.Bundle o) {
        PrayerWidget.refresh(c);
    }
}
