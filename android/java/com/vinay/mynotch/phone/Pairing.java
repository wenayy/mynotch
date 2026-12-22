package com.vinay.mynotch.phone;

import android.content.Context;
import android.content.SharedPreferences;
import android.net.Uri;
import android.util.Base64;
import java.security.GeneralSecurityException;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/** Who the Mac is. The scanned code's secret works once; `agreed` is the lasting key the two then made (Link.agree). */
final class Pairing {
    static final String BASE = "https://mynotch-link.cachetray-vinay.workers.dev";
    private static final int B64 = Base64.URL_SAFE | Base64.NO_PADDING | Base64.NO_WRAP;

    final String id;
    final byte[] code, agreed;       // one of them may be null

    private Pairing(String id, byte[] code, byte[] agreed) { this.id = id; this.code = code; this.agreed = agreed; }

    static SharedPreferences prefs(Context c) { return c.getSharedPreferences("link", Context.MODE_PRIVATE); }

    static Pairing load(Context c) {
        SharedPreferences p = prefs(c);
        String id = p.getString("id", null), secret = p.getString("secret", null);
        if (id == null) return null;
        byte[] code = secret == null ? null : key(secret.substring(secret.indexOf('.') + 1)), agreed = key(p.getString("key", null));
        return code == null && agreed == null ? null : new Pairing(id, code, agreed);
    }

    /** https://…/p/<id>#<page token>.<secret>  or  mynotch://pair/<id>/<page token>.<secret>. The token is for browsers. */
    static Pairing parse(Uri u) {
        if (u == null || u.getPathSegments().isEmpty()) return null;
        List<String> path = u.getPathSegments();
        String id = null, s = null;
        if ("mynotch".equals(u.getScheme()) && path.size() == 2) { id = path.get(0); s = path.get(1); }
        if ("https".equals(u.getScheme()) && path.size() == 2 && "p".equals(path.get(0))) { id = path.get(1); s = u.getFragment(); }
        if (id == null || s == null || !id.matches("[0-9a-f]{32}") || !s.matches("[A-Za-z0-9_-]+\\.[A-Za-z0-9_-]+")) return null;
        byte[] code = key(s.substring(s.indexOf('.') + 1));
        return code == null ? null : new Pairing(id, code, null);
    }

    private static byte[] key(String s) {
        try { byte[] k = s == null ? null : Base64.decode(s, B64); return k != null && k.length == 32 ? k : null; }
        catch (IllegalArgumentException e) { return null; }
    }

    Wire.Keys keys() throws GeneralSecurityException { return new Wire.Keys(agreed); }

    /** Replaces whatever Mac there was. */
    void save(Context c) { prefs(c).edit().clear().putString("id", id).putString("secret", "-." + Base64.encodeToString(code, B64)).commit(); }

    /** The code's secret stays until the Mac has answered to the new key, in case its last word got lost. */
    static void agree(Context c, byte[] root) { prefs(c).edit().putString("key", Base64.encodeToString(root, B64)).commit(); }
    static void settled(Context c) { if (prefs(c).contains("secret")) prefs(c).edit().remove("secret").apply(); }

    /** Random name for this install, so a Mac listens to one phone at a time. Outlives re-pairing. */
    static synchronized String device(Context c) {
        SharedPreferences p = c.getSharedPreferences("device", Context.MODE_PRIVATE);
        String d = p.getString("id", null);
        if (d == null) p.edit().putString("id", d = Wire.requestId()).apply();
        return d;
    }

    static void forget(Context c) { prefs(c).edit().clear().commit(); }

    /** Blocked apps. */
    static Set<String> off(Context c) { return prefs(c).getStringSet("off", Collections.emptySet()); }
    static void setOff(Context c, Set<String> pkgs) { prefs(c).edit().putStringSet("off", new HashSet<>(pkgs)).apply(); }
}
