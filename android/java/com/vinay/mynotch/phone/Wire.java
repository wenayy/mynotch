package com.vinay.mynotch.phone;

import java.io.ByteArrayOutputStream;
import java.io.EOFException;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.math.BigInteger;
import java.net.HttpURLConnection;
import java.net.URL;
import java.net.URLConnection;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.AlgorithmParameters;
import java.security.GeneralSecurityException;
import java.security.KeyFactory;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.SecureRandom;
import java.security.interfaces.ECPublicKey;
import java.security.spec.ECGenParameterSpec;
import java.security.spec.ECParameterSpec;
import java.security.spec.ECPoint;
import java.security.spec.ECPublicKeySpec;
import java.util.Arrays;
import java.util.concurrent.atomic.AtomicReference;
import javax.crypto.Cipher;
import javax.crypto.KeyAgreement;
import javax.crypto.Mac;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;

/**
 * Encryption and transport to the Mac. PhoneSeal.swift is the other half; the two must stay the same.
 * No Android classes, so it can be tested on a desktop JVM.
 */
final class Wire {
    /** The Mac doesn't know this key: forgotten there, or a different Mac answers at the old address. */
    static final class Rejected extends IOException {
        Rejected() { super("The Mac doesn't recognise this phone"); }
    }

    static final int PIECE = 256 * 1024, TAG = 16;

    private static final SecureRandom RANDOM = new SecureRandom();

    static byte[] random(int n) { byte[] b = new byte[n]; RANDOM.nextBytes(b); return b; }

    static String requestId() {
        StringBuilder s = new StringBuilder();
        for (byte x : random(16)) s.append(String.format("%02x", x));
        return s.toString();
    }

    // MARK: Keys

    /** What both sides hold after pairing. One key per direction: our own message bounced back at us must not open. */
    static final class Keys {
        final byte[] root;
        private final byte[] up, down;

        Keys(byte[] root) throws GeneralSecurityException {
            this.root = root;
            up = hkdf(root, new byte[0], utf("mynotch 2 phone to mac"));
            down = hkdf(root, new byte[0], utf("mynotch 2 mac to phone"));
        }

        byte[] seal(byte[] plain) throws GeneralSecurityException { return Wire.seal(up, plain); }
        byte[] open(byte[] box) throws GeneralSecurityException { return Wire.open(down, box); }
        Pieces outgoing(String id) throws GeneralSecurityException { return new Pieces(hkdf(root, utf(id), utf("mynotch 2 file to mac"))); }
        Pieces incoming(String id, byte[] salt) throws GeneralSecurityException { return new Pieces(hkdf(root, join(utf(id), salt), utf("mynotch 2 file to phone"))); }
    }

    /** Our half of agreeing on a key (ECDH on P-256). A recording of the exchange doesn't give the key away, not even with the code. */
    static final class Handshake {
        private final KeyPair mine;
        final byte[] pub;

        Handshake() throws GeneralSecurityException {
            KeyPairGenerator g = KeyPairGenerator.getInstance("EC");
            g.initialize(new ECGenParameterSpec("secp256r1"), RANDOM);
            mine = g.generateKeyPair();
            ECPoint w = ((ECPublicKey) mine.getPublic()).getW();
            pub = join(new byte[]{4}, fixed(w.getAffineX()), fixed(w.getAffineY()));
        }

        byte[] finish(byte[] theirs, byte[] secret) throws GeneralSecurityException {
            if (theirs.length != 65 || theirs[0] != 4) throw new GeneralSecurityException("bad key");
            AlgorithmParameters a = AlgorithmParameters.getInstance("EC");
            a.init(new ECGenParameterSpec("secp256r1"));
            ECPoint w = new ECPoint(new BigInteger(1, Arrays.copyOfRange(theirs, 1, 33)), new BigInteger(1, Arrays.copyOfRange(theirs, 33, 65)));
            KeyAgreement k = KeyAgreement.getInstance("ECDH");
            k.init(mine.getPrivate());
            k.doPhase(KeyFactory.getInstance("EC").generatePublic(new ECPublicKeySpec(w, a.getParameterSpec(ECParameterSpec.class))), true);
            return hkdf(k.generateSecret(), secret, join(utf("mynotch 2 pair"), pub, theirs));
        }

        private static byte[] fixed(BigInteger n) {
            byte[] b = n.toByteArray(), out = new byte[32];
            int len = Math.min(32, b.length);
            System.arraycopy(b, b.length - len, out, 32 - len, len);
            return out;
        }
    }

    /** HKDF-SHA256, 32 bytes. */
    static byte[] hkdf(byte[] secret, byte[] salt, byte[] info) throws GeneralSecurityException {
        return hmac(hmac(salt.length == 0 ? new byte[32] : salt, secret), join(info, new byte[]{1}));
    }

    private static byte[] hmac(byte[] key, byte[] d) throws GeneralSecurityException {
        Mac m = Mac.getInstance("HmacSHA256");
        m.init(new SecretKeySpec(key, "HmacSHA256"));
        return m.doFinal(d);
    }

    static byte[] utf(String s) { return s.getBytes(StandardCharsets.UTF_8); }

    private static byte[] join(byte[]... parts) {
        int n = 0;
        for (byte[] p : parts) n += p.length;
        ByteBuffer b = ByteBuffer.allocate(n);
        for (byte[] p : parts) b.put(p);
        return b.array();
    }

    /** 12-byte nonce, ciphertext, 16-byte tag: the layout CryptoKit calls "combined". */
    static byte[] seal(byte[] key, byte[] plain) throws GeneralSecurityException {
        byte[] nonce = random(12);
        return join(nonce, cipher(Cipher.ENCRYPT_MODE, key, nonce).doFinal(plain));
    }

    static byte[] open(byte[] key, byte[] box) throws GeneralSecurityException {
        if (box.length < 12 + TAG) throw new GeneralSecurityException("short");
        return cipher(Cipher.DECRYPT_MODE, key, Arrays.copyOf(box, 12)).doFinal(box, 12, box.length - 12);
    }

    private static Cipher cipher(int mode, byte[] key, byte[] nonce) throws GeneralSecurityException {
        Cipher c = Cipher.getInstance("AES/GCM/NoPadding");
        c.init(mode, new SecretKeySpec(key, "AES"), new GCMParameterSpec(8 * TAG, nonce));
        return c;
    }

    /**
     * Content sealed piece by piece. The key is used for one transfer only, so the piece number can be the
     * nonce: a piece that is changed, repeated, moved or missing doesn't open.
     */
    static final class Pieces {
        private final byte[] key;
        private long n;

        private Pieces(byte[] key) { this.key = key; }

        byte[] seal(byte[] d, int len) throws GeneralSecurityException { return next(Cipher.ENCRYPT_MODE).doFinal(d, 0, len); }
        byte[] open(byte[] d, int len) throws GeneralSecurityException { return next(Cipher.DECRYPT_MODE).doFinal(d, 0, len); }
        private Cipher next(int mode) throws GeneralSecurityException { return cipher(mode, key, ByteBuffer.allocate(12).putInt(0).putLong(n++).array()); }
    }

    /** What sealing adds. */
    static long sealed(long size) { return size + TAG * ((size + PIECE - 1) / PIECE); }

    // MARK: HTTP

    interface Opener { URLConnection open(URL u) throws IOException; }
    static volatile Opener opener = URL::openConnection;

    static HttpURLConnection connect(String host, int port, String path, long length, int readTimeoutMs) throws IOException {
        HttpURLConnection c = (HttpURLConnection) opener.open(new URL("http://" + host + ":" + port + path));
        c.setConnectTimeout(4000);
        c.setReadTimeout(readTimeoutMs);
        c.setRequestMethod("POST");
        c.setDoOutput(true);
        c.setUseCaches(false);
        c.setInstanceFollowRedirects(false);
        c.setRequestProperty("Content-Type", "application/octet-stream");
        c.setRequestProperty("Connection", "close");
        c.setFixedLengthStreamingMode(length);
        return c;
    }

    /** One message, one answer. */
    static byte[] post(String host, int port, Keys keys, byte[] plain, int readTimeoutMs, AtomicReference<HttpURLConnection> current) throws IOException, GeneralSecurityException {
        byte[] body = keys.seal(plain);
        HttpURLConnection c = connect(host, port, "/l", body.length, readTimeoutMs);
        if (current != null) current.set(c);       // lets another thread cut a parked request short
        try {
            try (OutputStream o = c.getOutputStream()) { o.write(body); }
            check(c);
            return keys.open(readAll(c.getInputStream(), 4 << 20));
        } finally {
            if (current != null) current.compareAndSet(c, null);
            c.disconnect();
        }
    }

    static void check(HttpURLConnection c) throws IOException {
        int code = c.getResponseCode();
        if (code == 403) throw new Rejected();
        if (code != 200) throw new IOException("HTTP " + code);
    }

    /** An open file transfer (POST /x). Write the content if there is any, then read the answer. */
    static final class Transfer implements AutoCloseable {
        final HttpURLConnection c;
        private final Keys keys;
        private final String id;
        private final Pieces out;
        private OutputStream o;
        private InputStream in;
        private Pieces from;

        /** id is the one inside the head; size is how much content will be written. */
        Transfer(String host, int port, Keys keys, String id, byte[] head, long size, int readTimeoutMs) throws IOException, GeneralSecurityException {
            this.keys = keys;
            this.id = id;
            out = keys.outgoing(id);
            box = keys.seal(head);
            c = connect(host, port, "/x", 4 + box.length + sealed(size), readTimeoutMs);
        }
        private final byte[] box;

        void begin() throws IOException {
            o = c.getOutputStream();
            o.write(ByteBuffer.allocate(4).putInt(box.length).array());
            o.write(box);
        }

        /** Every piece but the last must be PIECE long. */
        void write(byte[] d, int len) throws IOException, GeneralSecurityException { o.write(out.seal(d, len)); }

        /** The Mac's word on it. Only this counts as delivered: anyone can say "200 OK", nobody else can seal it. */
        byte[] answer() throws IOException, GeneralSecurityException {
            o.close();
            check(c);
            in = c.getInputStream();
            from = keys.incoming(id, exactly(new byte[16], 16));
            int n = ByteBuffer.wrap(exactly(new byte[4], 4)).getInt();
            if (n < TAG || n > 1 << 20) throw new IOException("bad answer");
            return from.open(exactly(new byte[n], n), n);
        }

        /** The next stretch of content, given how much is left. */
        byte[] read(long left, byte[] buf) throws IOException, GeneralSecurityException {
            int n = (int) Math.min(left, PIECE) + TAG;
            return from.open(exactly(buf, n), n);
        }

        private byte[] exactly(byte[] b, int n) throws IOException {
            for (int at = 0, r; at < n; at += r) if ((r = in.read(b, at, n - at)) < 0) throw new EOFException("cut short");
            return b;
        }

        @Override public void close() { c.disconnect(); }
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
