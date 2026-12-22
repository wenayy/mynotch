package com.vinay.mynotch.phone;

import android.content.Context;
import org.json.JSONException;
import org.json.JSONObject;

/** The Mac's own settings, as it last told us. It owns them: a change here is a request, and its answer is what counts. */
final class Mac {
    private static JSONObject state;
    static volatile int version;
    static volatile boolean ringing;            // "Find my Mac" is on

    private Mac() { }

    private static synchronized JSONObject state(Context c) {
        if (state == null) try { state = new JSONObject(Pairing.prefs(c).getString("mac", "{}")); } catch (JSONException e) { state = new JSONObject(); }
        return state;
    }

    static synchronized void save(Context c, JSONObject s) {
        state = s;
        version++;
        Pairing.prefs(c).edit().putString("mac", s.toString()).apply();
    }
    static synchronized void forget() { state = null; version++; ringing = false; }

    /** False until a Mac with MyNotch 1.3 or newer has said hello. */
    static boolean known(Context c) { return state(c).has("tones"); }
    static boolean on(Context c, String k, boolean unset) { return state(c).optBoolean(k, unset); }
    static String text(Context c, String k) { return state(c).optString(k); }
    static int number(Context c, String k, int unset) { return state(c).optInt(k, unset); }
    static long pausedUntil(Context c) { long t = state(c).optLong("pause"); return t > System.currentTimeMillis() ? t : 0; }
    static JSONObject map(Context c, String k) { JSONObject o = state(c).optJSONObject(k); return o == null ? new JSONObject() : o; }
    static org.json.JSONArray tones(Context c) { org.json.JSONArray a = state(c).optJSONArray("tones"); return a == null ? new org.json.JSONArray() : a; }

    static void change(Context c, String key, Object value) {
        try {
            synchronized (Mac.class) {
                if (key.equals("pause")) { int m = (Integer) value; state(c).put("pause", m == 0 ? 0 : System.currentTimeMillis() + m * 60_000L); }
                else state(c).put(key, value);
                version++;
            }
            NoteService.emit(new JSONObject().put("e", "set").put("k", key).put("v", value));
        } catch (JSONException ignored) { }
    }

    static void rule(Context c, String pkg, String rule) {
        try {
            synchronized (Mac.class) {
                JSONObject r = map(c, "rules");
                if (rule.equals("auto")) r.remove(pkg); else r.put(pkg, rule);
                state(c).put("rules", r);
                version++;
            }
            // "Never send" has to hold from this second, not from when the Mac confirms.
            java.util.Set<String> off = new java.util.HashSet<>(Pairing.off(c));
            if (rule.equals("off")) off.add(pkg); else off.remove(pkg);
            Pairing.setOff(c, off);
            NoteService.emit(new JSONObject().put("e", "set").put("k", "rule").put("pkg", pkg).put("v", rule));
        } catch (JSONException ignored) { }
    }

    static void ring(boolean on) {
        ringing = on;
        version++;
        try { NoteService.emit(new JSONObject().put("e", "findmac").put("on", on)); } catch (JSONException ignored) { }
    }
}
