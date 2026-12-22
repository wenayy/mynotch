package com.vinay.mynotch.phone;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.security.GeneralSecurityException;
import java.security.SecureRandom;
import java.util.Arrays;
import java.util.concurrent.atomic.AtomicReference;
import javax.crypto.Cipher;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;

/** Sealed request/response with the Mac. No Android classes, so it can be tested on a desktop JVM. */
final class Wire {
    static final class Rejected extends IOException {
        Rejected() { super("The Mac doesn't recognise this phone"); }
    }

    private static final SecureRandom RANDOM = new SecureRandom();

    /** 12-byte nonce, ciphertext, 16-byte tag: the layout CryptoKit calls "combined". */
    static byte[] seal(byte[] key, byte[] plain) throws GeneralSecurityException {
        byte[] nonce = new byte[12];
        RANDOM.nextBytes(nonce);
        Cipher c = Cipher.getInstance("AES/GCM/NoPadding");
        c.init(Cipher.ENCRYPT_MODE, new SecretKeySpec(key, "AES"), new GCMParameterSpec(128, nonce));
        byte[] body = c.doFinal(plain);
        byte[] out = Arrays.copyOf(nonce, 12 + body.length);
        System.arraycopy(body, 0, out, 12, body.length);
        return out;
    }

    static byte[] open(byte[] key, byte[] box) throws GeneralSecurityException {
        if (box.length < 28) throw new GeneralSecurityException("short");
        Cipher c = Cipher.getInstance("AES/GCM/NoPadding");
        c.init(Cipher.DECRYPT_MODE, new SecretKeySpec(key, "AES"), new GCMParameterSpec(128, box, 0, 12));
        return c.doFinal(box, 12, box.length - 12);
    }

    static String requestId() {
        byte[] b = new byte[16];
        RANDOM.nextBytes(b);
        StringBuilder s = new StringBuilder();
        for (byte x : b) s.append(String.format("%02x", x));
        return s.toString();
    }

    static byte[] post(String host, int port, byte[] key, byte[] plain, int readTimeoutMs,
                       AtomicReference<HttpURLConnection> current) throws IOException, GeneralSecurityException {
        byte[] body = seal(key, plain);
        HttpURLConnection c = (HttpURLConnection) new URL("http://" + host + ":" + port + "/l").openConnection();
        if (current != null) current.set(c);       // lets another thread cut a parked request short
        try {
            c.setConnectTimeout(4000);
            c.setReadTimeout(readTimeoutMs);
            c.setRequestMethod("POST");
            c.setDoOutput(true);
            c.setUseCaches(false);
            c.setRequestProperty("Content-Type", "application/octet-stream");
            c.setRequestProperty("Connection", "close");
            c.setFixedLengthStreamingMode(body.length);
            try (OutputStream o = c.getOutputStream()) { o.write(body); }
            int code = c.getResponseCode();
            if (code == 403) throw new Rejected();
            if (code != 200) throw new IOException("HTTP " + code);
            return open(key, readAll(c.getInputStream(), 4 << 20));
        } finally {
            if (current != null) current.compareAndSet(c, null);
            c.disconnect();
        }
    }

    static byte[] readAll(InputStream in, int max) throws IOException {
        try (InputStream i = in) {
            ByteArrayOutputStream o = new ByteArrayOutputStream();
            byte[] buf = new byte[16384];
            for (int n; (n = i.read(buf)) > 0; ) {
                o.write(buf, 0, n);
                if (o.size() > max) throw new IOException("too long");
            }
            return o.toByteArray();
        }
    }
}
