package dev.phonemic;

import android.content.Context;
import android.content.SharedPreferences;

/** Settings: network on/off, the shared password, and the Bluetooth microphone switch. */
final class Prefs {
    private static final String FILE = "phonemic";
    private static final String KEY_NET = "network";
    private static final String KEY_SECRET = "secret";
    private static final String KEY_BT_MIC = "bt_mic";

    private Prefs() {
    }

    private static SharedPreferences p(Context c) {
        return c.getSharedPreferences(FILE, Context.MODE_PRIVATE);
    }

    static boolean networkEnabled(Context c) {
        return p(c).getBoolean(KEY_NET, false);
    }

    static String secret(Context c) {
        String s = p(c).getString(KEY_SECRET, "");
        return s == null ? "" : s;
    }

    static void save(Context c, boolean network, String secret) {
        p(c).edit().putBoolean(KEY_NET, network).putString(KEY_SECRET, secret).apply();
    }

    /** Use a connected Bluetooth headset's microphone? On unless switched off. */
    static boolean btMic(Context c) {
        return p(c).getBoolean(KEY_BT_MIC, true);
    }

    static void setBtMic(Context c, boolean on) {
        p(c).edit().putBoolean(KEY_BT_MIC, on).apply();
    }
}
