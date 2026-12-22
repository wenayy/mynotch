package com.vinay.mynotch.phone;

import android.content.Context;
import android.content.SharedPreferences;
import android.net.Uri;
import android.util.Base64;
import java.util.Collections;
import java.util.HashSet;
import java.util.Set;

/** What the QR code gave us, plus the Mac's last known address. */
final class Pairing {
    static final String BASE = "https://mynotch-link.cachetray-vinay.workers.dev";

    final String id, token;
    final byte[] key;

    private Pairing(String id, String token, byte[] key) { this.id = id; this.token = token; this.key = key; }

    static SharedPreferences prefs(Context c) { return c.getSharedPreferences("link", Context.MODE_PRIVATE); }

    static Pairing load(Context c) {
        SharedPreferences p = prefs(c);
        return make(p.getString("id", null), p.getString("secret", null));
    }

    /** https://…/p/<id>#<token>.<key>  or  mynotch://pair/<id>/<token>.<key> */
    static Pairing parse(Uri u) {
        if (u == null || u.getPathSegments().isEmpty()) return null;
        java.util.List<String> path = u.getPathSegments();
        if ("mynotch".equals(u.getScheme()) && path.size() == 2) return make(path.get(0), path.get(1));
        if ("https".equals(u.getScheme()) && path.size() == 2 && "p".equals(path.get(0))) return make(path.get(1), u.getFragment());
        return null;
    }

    private static Pairing make(String id, String secret) {
        if (id == null || secret == null || !id.matches("[0-9a-f]{32}")) return null;
        int dot = secret.indexOf('.');
        if (dot < 20 || !secret.matches("[A-Za-z0-9_-]+\\.[A-Za-z0-9_-]+")) return null;
        try {
            byte[] key = Base64.decode(secret.substring(dot + 1), Base64.URL_SAFE | Base64.NO_PADDING | Base64.NO_WRAP);
            return key.length == 32 ? new Pairing(id, secret.substring(0, dot), key) : null;
        } catch (IllegalArgumentException e) { return null; }
    }

    void save(Context c) {
        String k = Base64.encodeToString(key, Base64.URL_SAFE | Base64.NO_PADDING | Base64.NO_WRAP);
        prefs(c).edit().clear().putString("id", id).putString("secret", token + "." + k).putBoolean("fresh", true).apply();
    }

    /** Random name for this install, so a Mac listens to one phone at a time. Outlives re-pairing. */
    static synchronized String device(Context c) {
        SharedPreferences p = c.getSharedPreferences("device", Context.MODE_PRIVATE);
        String d = p.getString("id", null);
        if (d == null) p.edit().putString("id", d = Wire.requestId()).apply();
        return d;
    }

    static void forget(Context c) { prefs(c).edit().clear().apply(); }

    /** Apps switched to "Never send" on the Mac. */
    static Set<String> off(Context c) { return prefs(c).getStringSet("off", Collections.emptySet()); }
    static void setOff(Context c, Set<String> pkgs) { prefs(c).edit().putStringSet("off", new HashSet<>(pkgs)).apply(); }
}
