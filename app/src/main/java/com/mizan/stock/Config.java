package com.mizan.stock;

import android.content.Context;
import android.os.Build;

import org.json.JSONObject;

/** how this phone is used: {"mode":"solo|main|client", "host", "port", "key", "id", "code"} */
final class Config {
    private Config() { }

    static JSONObject get(Context c) {
        String s = c.getSharedPreferences("mizan", Context.MODE_PRIVATE).getString("cfg", "{}");
        try { return new JSONObject(s); } catch (Exception e) { return new JSONObject(); }
    }

    static boolean set(Context c, String json) {
        try { new JSONObject(json); } catch (Exception e) { return false; }
        return c.getSharedPreferences("mizan", Context.MODE_PRIVATE).edit().putString("cfg", json).commit();
    }

    static String deviceName() {
        String m = Build.MODEL == null ? "" : Build.MODEL;
        String b = Build.MANUFACTURER == null ? "" : Build.MANUFACTURER;
        if (m.toLowerCase().startsWith(b.toLowerCase())) return m;
        return (b + " " + m).trim();
    }
}
