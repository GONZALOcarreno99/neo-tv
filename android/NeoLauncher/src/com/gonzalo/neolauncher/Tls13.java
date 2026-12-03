package com.gonzalo.neolauncher;

import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.math.BigInteger;
import java.net.Socket;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.KeyPair;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.security.Signature;
import java.security.spec.MGF1ParameterSpec;
import java.security.spec.PSSParameterSpec;
import java.util.Arrays;

import javax.crypto.Cipher;
import javax.crypto.Mac;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;

/**
 * Cliente TLS 1.3 mínimo (RFC 8446) solo para vincular con código en Android 11: ahí Android no deja
 * a las apps sacar el «material exportado» de una sesión TLS, y adb lo necesita. Este cliente lo
 * calcula él mismo. Un solo cifrado (TLS_AES_128_GCM_SHA256), curva X25519 y firma RSA-PSS.
 * No verifica el certificado de la TV: en la vinculación eso lo hace el código (SPAKE2), igual que adb.
 */
final class Tls13 {

    private static final int HANDSHAKE = 22, APP_DATA = 23, ALERT = 21, CCS = 20;
    private static final byte[] EMPTY_HASH = sha256(new byte[0]);

    private final Socket sock;
    private final DataInputStream in;
    private final OutputStream out;
    private final MessageDigest transcript;
    private final ByteArrayOutputStream hsBuf = new ByteArrayOutputStream();
    private byte[] readKey, readIv, writeKey, writeIv;
    private long readSeq, writeSeq;
    private byte[] expMaster;
    private byte[] appBuf = new byte[0];
    private int appPos;

    private Tls13(Socket s) throws IOException {
        sock = s;
        in = new DataInputStream(s.getInputStream());
        out = s.getOutputStream();
        try { transcript = MessageDigest.getInstance("SHA-256"); } catch (Exception e) { throw new IOException(e); }
    }

    /** Hace el handshake como cliente presentando el certificado de la llave ADB. */
    static Tls13 connect(Socket s, KeyPair kp, byte[] certDer) throws Exception {
        Tls13 t = new Tls13(s);
        t.handshake(kp, certDer);
        return t;
    }

    // ---------- handshake ----------

    private void handshake(KeyPair kp, byte[] certDer) throws Exception {
        SecureRandom rnd = new SecureRandom();
        byte[] priv = new byte[32], random = new byte[32], sid = new byte[32];
        rnd.nextBytes(priv);
        rnd.nextBytes(random);
        rnd.nextBytes(sid);
        byte[] pub = x25519(priv, basePoint());

        ByteArrayOutputStream ext = new ByteArrayOutputStream();
        writeExt(ext, 43, new byte[] { 2, 0x03, 0x04 });                         // supported_versions: TLS 1.3
        writeExt(ext, 10, new byte[] { 0, 2, 0x00, 0x1d });                      // supported_groups: x25519
        writeExt(ext, 13, new byte[] { 0, 8, 0x08, 0x04, 0x08, 0x05, 0x08, 0x06, 0x04, 0x03 }); // firmas
        ByteArrayOutputStream ks = new ByteArrayOutputStream();
        u16(ks, 36); u16(ks, 0x1d); u16(ks, 32); ks.write(pub);
        writeExt(ext, 51, ks.toByteArray());                                     // key_share
        ByteArrayOutputStream ch = new ByteArrayOutputStream();
        u16(ch, 0x0303); ch.write(random);
        ch.write(32); ch.write(sid);
        u16(ch, 2); u16(ch, 0x1301);                                             // TLS_AES_128_GCM_SHA256
        ch.write(1); ch.write(0);
        byte[] e = ext.toByteArray();
        u16(ch, e.length); ch.write(e);
        byte[] chMsg = hsMessage(1, ch.toByteArray());
        transcript.update(chMsg);
        writeRecord(HANDSHAKE, 0x0301, chMsg);

        // ServerHello (sin cifrar)
        byte[] sh = nextHandshake();
        if (sh[0] != 2) throw new IOException("TLS: se esperaba ServerHello");
        ByteBuffer b = ByteBuffer.wrap(sh, 4, sh.length - 4);
        b.getShort();
        byte[] srvRandom = new byte[32];
        b.get(srvRandom);
        if (Arrays.equals(srvRandom, sha256("HelloRetryRequest".getBytes(StandardCharsets.US_ASCII))))
            throw new IOException("TLS: la TV pidió otra curva");
        int sidLen = b.get() & 255;
        b.position(b.position() + sidLen);
        if ((b.getShort() & 0xffff) != 0x1301) throw new IOException("TLS: cifrado no soportado");
        b.get();
        int extEnd = (b.getShort() & 0xffff) + b.position();
        byte[] peer = null;
        while (b.position() < extEnd) {
            int type = b.getShort() & 0xffff, len = b.getShort() & 0xffff, start = b.position();
            if (type == 51) { b.getShort(); int kl = b.getShort() & 0xffff; peer = new byte[kl]; b.get(peer); }
            b.position(start + len);
        }
        if (peer == null || peer.length != 32) throw new IOException("TLS: falta key_share");
        transcript.update(sh);

        byte[] shared = x25519(priv, peer);
        byte[] zeros = new byte[32];
        byte[] early = extract(zeros, zeros);
        byte[] hs = extract(deriveSecret(early, "derived", EMPTY_HASH), shared);
        byte[] th = hash();
        byte[] cHs = deriveSecret(hs, "c hs traffic", th), sHs = deriveSecret(hs, "s hs traffic", th);
        readKey = expandLabel(sHs, "key", new byte[0], 16);
        readIv = expandLabel(sHs, "iv", new byte[0], 12);
        readSeq = 0;

        byte[] certReqContext = null;
        boolean finished = false;
        while (!finished) {
            byte[] m = nextHandshake();
            int type = m[0] & 255;
            if (type == 20) { // Finished del servidor
                byte[] want = hmac(expandLabel(sHs, "finished", new byte[0], 32), hash());
                if (!MessageDigest.isEqual(want, Arrays.copyOfRange(m, 4, m.length))) throw new IOException("TLS: Finished inválido");
                finished = true;
            } else if (type == 13) { // CertificateRequest
                int cl = m[4] & 255;
                certReqContext = Arrays.copyOfRange(m, 5, 5 + cl);
            } else if (type != 8 && type != 11 && type != 15) {
                throw new IOException("TLS: mensaje inesperado " + type);
            }
            transcript.update(m);
        }
        byte[] thServerFin = hash();
        byte[] master = extract(deriveSecret(hs, "derived", EMPTY_HASH), zeros);
        byte[] cAp = deriveSecret(master, "c ap traffic", thServerFin), sAp = deriveSecret(master, "s ap traffic", thServerFin);
        expMaster = deriveSecret(master, "exp master", thServerFin);

        // respuesta del cliente, cifrada con las claves de handshake
        writeRecordPlain(CCS, new byte[] { 1 }); // compatibilidad, se ignora
        writeKey = expandLabel(cHs, "key", new byte[0], 16);
        writeIv = expandLabel(cHs, "iv", new byte[0], 12);
        writeSeq = 0;
        if (certReqContext != null) {
            ByteArrayOutputStream c = new ByteArrayOutputStream();
            c.write(certReqContext.length); c.write(certReqContext);
            u24(c, certDer.length + 5); u24(c, certDer.length); c.write(certDer); u16(c, 0);
            byte[] certMsg = hsMessage(11, c.toByteArray());
            transcript.update(certMsg);
            writeRecord(HANDSHAKE, 0x0303, certMsg);

            ByteArrayOutputStream tbs = new ByteArrayOutputStream();
            for (int i = 0; i < 64; i++) tbs.write(0x20);
            tbs.write("TLS 1.3, client CertificateVerify".getBytes(StandardCharsets.US_ASCII));
            tbs.write(0);
            tbs.write(hash());
            byte[] sig = pss(kp, tbs.toByteArray());
            ByteArrayOutputStream cv = new ByteArrayOutputStream();
            u16(cv, 0x0804); u16(cv, sig.length); cv.write(sig);
            byte[] cvMsg = hsMessage(15, cv.toByteArray());
            transcript.update(cvMsg);
            writeRecord(HANDSHAKE, 0x0303, cvMsg);
        }
        byte[] fin = hsMessage(20, hmac(expandLabel(cHs, "finished", new byte[0], 32), hash()));
        transcript.update(fin);
        writeRecord(HANDSHAKE, 0x0303, fin);

        readKey = expandLabel(sAp, "key", new byte[0], 16);
        readIv = expandLabel(sAp, "iv", new byte[0], 12);
        readSeq = 0;
        writeKey = expandLabel(cAp, "key", new byte[0], 16);
        writeIv = expandLabel(cAp, "iv", new byte[0], 12);
        writeSeq = 0;
    }

    /** RFC 8446 §7.5 sin contexto (lo mismo que SSL_export_keying_material con use_context=0). */
    byte[] export(byte[] label, int len) throws Exception {
        return expandLabel(deriveSecret(expMaster, label, EMPTY_HASH), "exporter", EMPTY_HASH, len);
    }

    // ---------- datos ----------

    void write(byte[] data) throws IOException {
        for (int off = 0; off < data.length; off += 16384)
            writeRecord(APP_DATA, 0x0303, Arrays.copyOfRange(data, off, Math.min(data.length, off + 16384)));
    }

    void readFully(byte[] dst) throws IOException {
        int n = 0;
        while (n < dst.length) {
            if (appPos >= appBuf.length) {
                byte[][] r = readRecord();
                if (r[0][0] == HANDSHAKE) continue; // NewSessionTicket: no hace falta
                if (r[0][0] != APP_DATA) throw new IOException("TLS: registro inesperado");
                appBuf = r[1];
                appPos = 0;
                continue;
            }
            int k = Math.min(dst.length - n, appBuf.length - appPos);
            System.arraycopy(appBuf, appPos, dst, n, k);
            appPos += k;
            n += k;
        }
    }

    void close() {
        try { sock.close(); } catch (IOException ignored) { /* ya cerrado */ }
    }

    // ---------- registros ----------

    private byte[] nextHandshake() throws IOException {
        while (true) {
            byte[] buf = hsBuf.toByteArray();
            if (buf.length >= 4) {
                int len = ((buf[1] & 255) << 16) | ((buf[2] & 255) << 8) | (buf[3] & 255);
                if (buf.length >= 4 + len) {
                    hsBuf.reset();
                    hsBuf.write(buf, 4 + len, buf.length - 4 - len);
                    return Arrays.copyOf(buf, 4 + len);
                }
            }
            byte[][] r = readRecord();
            if (r[0][0] != HANDSHAKE) throw new IOException("TLS: se esperaba handshake");
            hsBuf.write(r[1], 0, r[1].length);
        }
    }

    /** {tipo, contenido}; descifra si ya hay claves y se salta ChangeCipherSpec. */
    private byte[][] readRecord() throws IOException {
        while (true) {
            int type = in.readUnsignedByte();
            in.readUnsignedShort();
            int len = in.readUnsignedShort();
            if (len > 16384 + 256) throw new IOException("TLS: registro muy largo");
            byte[] body = new byte[len];
            in.readFully(body);
            if (type == CCS) continue;
            if (type == ALERT) throw new IOException("TLS: la TV cerró la conexión (alerta " + (len > 1 ? body[1] & 255 : 0) + ")");
            if (readKey == null) return new byte[][] { { (byte) type }, body };
            if (type != APP_DATA) throw new IOException("TLS: registro sin cifrar");
            byte[] plain;
            try {
                byte[] aad = { (byte) type, 3, 3, (byte) (len >> 8), (byte) len };
                plain = gcm(Cipher.DECRYPT_MODE, readKey, readIv, readSeq++, aad, body);
            } catch (Exception e) {
                throw new IOException("TLS: no se pudo descifrar", e);
            }
            int end = plain.length - 1;
            while (end >= 0 && plain[end] == 0) end--;
            if (end < 0) throw new IOException("TLS: registro vacío");
            int inner = plain[end] & 255;
            if (inner == ALERT) throw new IOException("TLS: la TV cerró la conexión (alerta " + (end > 1 ? plain[1] & 255 : 0) + ")");
            return new byte[][] { { (byte) inner }, Arrays.copyOf(plain, end) };
        }
    }

    private void writeRecord(int type, int version, byte[] data) throws IOException {
        if (writeKey == null) {
            writeRecordPlain(type, version, data);
            return;
        }
        byte[] inner = Arrays.copyOf(data, data.length + 1);
        inner[data.length] = (byte) type;
        int len = inner.length + 16;
        byte[] aad = { APP_DATA, 3, 3, (byte) (len >> 8), (byte) len };
        byte[] enc;
        try {
            enc = gcm(Cipher.ENCRYPT_MODE, writeKey, writeIv, writeSeq++, aad, inner);
        } catch (Exception e) {
            throw new IOException(e);
        }
        ByteArrayOutputStream o = new ByteArrayOutputStream();
        o.write(aad, 0, 5);
        o.write(enc, 0, enc.length);
        out.write(o.toByteArray());
        out.flush();
    }

    private void writeRecordPlain(int type, byte[] data) throws IOException {
        writeRecordPlain(type, 0x0303, data);
    }

    private void writeRecordPlain(int type, int version, byte[] data) throws IOException {
        ByteArrayOutputStream o = new ByteArrayOutputStream();
        o.write(type);
        u16(o, version);
        u16(o, data.length);
        o.write(data, 0, data.length);
        out.write(o.toByteArray());
        out.flush();
    }

    private static byte[] gcm(int mode, byte[] key, byte[] iv, long seq, byte[] aad, byte[] data) throws Exception {
        byte[] nonce = iv.clone();
        for (int i = 0; i < 8; i++) nonce[11 - i] ^= (byte) (seq >>> (8 * i));
        Cipher c = Cipher.getInstance("AES/GCM/NoPadding");
        c.init(mode, new SecretKeySpec(key, "AES"), new GCMParameterSpec(128, nonce));
        c.updateAAD(aad);
        return c.doFinal(data);
    }

    // ---------- claves (RFC 8446 §7.1) ----------

    private byte[] hash() {
        try {
            return ((MessageDigest) transcript.clone()).digest();
        } catch (CloneNotSupportedException e) {
            throw new IllegalStateException(e);
        }
    }

    private static byte[] extract(byte[] salt, byte[] ikm) throws Exception {
        return hmac(salt, ikm);
    }

    private static byte[] deriveSecret(byte[] secret, String label, byte[] th) throws Exception {
        return expandLabel(secret, label.getBytes(StandardCharsets.US_ASCII), th, 32);
    }

    private static byte[] deriveSecret(byte[] secret, byte[] label, byte[] th) throws Exception {
        return expandLabel(secret, label, th, 32);
    }

    private static byte[] expandLabel(byte[] secret, String label, byte[] ctx, int len) throws Exception {
        return expandLabel(secret, label.getBytes(StandardCharsets.US_ASCII), ctx, len);
    }

    private static byte[] expandLabel(byte[] secret, byte[] label, byte[] ctx, int len) throws Exception {
        ByteArrayOutputStream info = new ByteArrayOutputStream();
        u16(info, len);
        info.write(6 + label.length);
        info.write("tls13 ".getBytes(StandardCharsets.US_ASCII));
        info.write(label);
        info.write(ctx.length);
        info.write(ctx);
        Mac mac = Mac.getInstance("HmacSHA256");
        mac.init(new SecretKeySpec(secret, "HmacSHA256"));
        ByteArrayOutputStream okm = new ByteArrayOutputStream();
        byte[] t = new byte[0];
        for (int i = 1; okm.size() < len; i++) {
            mac.update(t);
            mac.update(info.toByteArray());
            mac.update((byte) i);
            t = mac.doFinal();
            okm.write(t);
        }
        return Arrays.copyOf(okm.toByteArray(), len);
    }

    private static byte[] hmac(byte[] key, byte[] data) throws Exception {
        Mac mac = Mac.getInstance("HmacSHA256");
        mac.init(new SecretKeySpec(key, "HmacSHA256"));
        return mac.doFinal(data);
    }

    private static byte[] sha256(byte[] b) {
        try {
            return MessageDigest.getInstance("SHA-256").digest(b);
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    /** rsa_pss_rsae_sha256: sal de 32 bytes y MGF1-SHA256. */
    private static byte[] pss(KeyPair kp, byte[] data) throws Exception {
        Signature s;
        try {
            s = Signature.getInstance("SHA256withRSA/PSS");
            s.initSign(kp.getPrivate());
        } catch (Exception e) {
            s = Signature.getInstance("RSASSA-PSS");
            s.setParameter(new PSSParameterSpec("SHA-256", "MGF1", MGF1ParameterSpec.SHA256, 32, 1));
            s.initSign(kp.getPrivate());
        }
        s.update(data);
        return s.sign();
    }

    // ---------- X25519 (RFC 7748) ----------

    private static final BigInteger P = BigInteger.ONE.shiftLeft(255).subtract(BigInteger.valueOf(19));
    private static final BigInteger A24 = BigInteger.valueOf(121665);

    private static byte[] basePoint() {
        byte[] u = new byte[32];
        u[0] = 9;
        return u;
    }

    static byte[] x25519(byte[] scalar, byte[] uBytes) throws IOException {
        byte[] k = scalar.clone();
        k[0] &= (byte) 248;
        k[31] &= 127;
        k[31] |= 64;
        BigInteger kk = le(k);
        byte[] ub = uBytes.clone();
        ub[31] &= 127;
        BigInteger x1 = le(ub).mod(P), x2 = BigInteger.ONE, z2 = BigInteger.ZERO, x3 = x1, z3 = BigInteger.ONE;
        int swap = 0;
        for (int t = 254; t >= 0; t--) {
            int kt = kk.testBit(t) ? 1 : 0;
            swap ^= kt;
            if (swap == 1) { BigInteger tmp = x2; x2 = x3; x3 = tmp; tmp = z2; z2 = z3; z3 = tmp; }
            swap = kt;
            BigInteger a = x2.add(z2), aa = a.multiply(a).mod(P), b = x2.subtract(z2), bb = b.multiply(b).mod(P);
            BigInteger e = aa.subtract(bb), c = x3.add(z3), d = x3.subtract(z3);
            BigInteger da = d.multiply(a).mod(P), cb = c.multiply(b).mod(P);
            x3 = da.add(cb).pow(2).mod(P);
            z3 = x1.multiply(da.subtract(cb).pow(2)).mod(P);
            x2 = aa.multiply(bb).mod(P);
            z2 = e.multiply(aa.add(A24.multiply(e))).mod(P);
        }
        if (swap == 1) { x2 = x3; z2 = z3; }
        BigInteger r = x2.multiply(z2.modPow(P.subtract(BigInteger.valueOf(2)), P)).mod(P);
        byte[] be = r.toByteArray(), outb = new byte[32];
        for (int i = 0; i < 32 && i < be.length; i++) outb[i] = be[be.length - 1 - i];
        boolean zero = true;
        for (byte x : outb) if (x != 0) { zero = false; break; }
        if (zero) throw new IOException("TLS: clave X25519 inválida");
        return outb;
    }

    private static BigInteger le(byte[] b) {
        byte[] be = new byte[b.length + 1];
        for (int i = 0; i < b.length; i++) be[b.length - i] = b[i];
        return new BigInteger(be);
    }

    // ---------- bytes ----------

    private static byte[] hsMessage(int type, byte[] body) {
        ByteArrayOutputStream o = new ByteArrayOutputStream();
        o.write(type);
        u24(o, body.length);
        o.write(body, 0, body.length);
        return o.toByteArray();
    }

    private static void writeExt(ByteArrayOutputStream o, int type, byte[] data) {
        u16(o, type);
        u16(o, data.length);
        o.write(data, 0, data.length);
    }

    private static void u16(ByteArrayOutputStream o, int v) { o.write(v >> 8); o.write(v); }

    private static void u16(OutputStream o, int v) throws IOException { o.write(v >> 8); o.write(v); }

    private static void u24(ByteArrayOutputStream o, int v) { o.write(v >> 16); o.write(v >> 8); o.write(v); }
}
