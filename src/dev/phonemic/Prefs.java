package dev.phonemic;

import android.content.Context;
import android.content.SharedPreferences;

/** The two network settings: on/off and the shared password. */
final class Prefs {
    private static final String FILE = "phonemic";
    private static final String KEY_NET = "network";
    private static final String KEY_SECRET = "secret";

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
}
