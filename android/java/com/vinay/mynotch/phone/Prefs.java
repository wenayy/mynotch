package com.vinay.mynotch.phone;

import android.content.Context;
import android.content.SharedPreferences;

/** Choices that belong to this phone. They outlive re-pairing. */
final class Prefs {
    private Prefs() { }
    static SharedPreferences of(Context c) { return c.getSharedPreferences("app", Context.MODE_PRIVATE); }
    static boolean on(Context c, String k, boolean unset) { return of(c).getBoolean(k, unset); }
    static void set(Context c, String k, boolean v) { of(c).edit().putBoolean(k, v).apply(); }
    static int number(Context c, String k) { return of(c).getInt(k, 0); }
    static void set(Context c, String k, int v) { of(c).edit().putInt(k, v).apply(); }
}
