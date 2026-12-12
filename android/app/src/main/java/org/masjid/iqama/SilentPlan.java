package org.masjid.iqama;

import android.content.Context;
import org.json.JSONArray;
import org.json.JSONObject;

/** بقية النظام القديم: جدول المساجد يذهب إلى المحرك الجديد (SilentEngine). */
final class SilentPlan {

    private SilentPlan() {}

    static void setTable(Context c, JSONArray table, int silentMin) {
        SilentEngine.setTable(c, table, silentMin);
    }

    static JSONObject lastLog(Context c) {
        try {
            return new JSONObject(c.getSharedPreferences("iqama_silent", 0).getString("planLog", "{}"));
        } catch (Exception e) {
            return new JSONObject();
        }
    }
}
