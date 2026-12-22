package com.vinay.mynotch.phone;

import android.content.Context;
import java.io.IOException;
import java.security.GeneralSecurityException;
import org.json.JSONException;
import org.json.JSONObject;

/** Files and long texts to and from the Mac (POST /x), sealed like everything else. */
final class Pipe implements AutoCloseable {
    final Wire.Transfer t;
    JSONObject head;             // the Mac's answer
    private final String id = Wire.requestId();

    /** Connected on begin(), so the caller can keep a hand on it first. */
    Pipe(Context c, JSONObject ask, long size, int timeout) throws IOException, GeneralSecurityException, JSONException {
        Pairing p = Link.agreed(c);
        ask.put("n", id).put("t", Link.now()).put("dev", Pairing.device(c));
        if (size > 0) ask.put("size", size);
        t = new Wire.Transfer(Link.ip(c), Link.port(c), p.keys(), id, Wire.utf(ask.toString()), size, timeout);
    }

    JSONObject answer() throws IOException, GeneralSecurityException, JSONException { return head = Link.parse(t.answer(), id); }

    long size() { return head.optLong("size"); }

    @Override public void close() { t.close(); }

    /** A question without content of its own. The answer may have some: read it from the pipe, then close that. */
    static Pipe ask(Context c, JSONObject q, int timeout) throws IOException, GeneralSecurityException, JSONException {
        for (int tries = 1; ; tries++) {
            Pipe p = new Pipe(c, q, 0, timeout);
            boolean keep = false;
            try {
                p.t.begin();
                keep = !Link.late(p.answer());
                if (keep) return p;
                if (tries > 2) throw new IOException("clocks disagree");
            } finally { if (!keep) p.close(); }
        }
    }

    /** All of an answer's content, handed over a piece at a time. Throws if any of it is missing or changed. */
    void each(Sink to) throws IOException, GeneralSecurityException {
        byte[] buf = new byte[Wire.PIECE + Wire.TAG];
        for (long left = size(); left > 0; ) {
            byte[] d = t.read(left, buf);
            to.take(d);
            left -= d.length;
        }
    }
    interface Sink { void take(byte[] d) throws IOException; }
}
