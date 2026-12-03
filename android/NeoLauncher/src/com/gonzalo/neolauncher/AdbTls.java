package com.gonzalo.neolauncher;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.security.KeyPair;
import java.security.Principal;
import java.security.PrivateKey;
import java.security.SecureRandom;
import java.security.Signature;
import java.security.cert.CertificateFactory;
import java.security.cert.X509Certificate;

import javax.crypto.Cipher;
import javax.crypto.Mac;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;
import javax.net.ssl.KeyManager;
import javax.net.ssl.SSLContext;
import javax.net.ssl.SSLEngine;
import javax.net.ssl.SSLSocket;
import javax.net.ssl.TrustManager;
import javax.net.ssl.X509ExtendedKeyManager;
import javax.net.ssl.X509TrustManager;

/**
 * «Depuración inalámbrica» de Android 11 en adelante: vincular con el código de 6 cifras
 * (pairing_connection.cpp de adb) y conexiones ADB cifradas con TLS 1.3. Sin librerías extra.
 */
final class AdbTls {

    private static final byte[] CLIENT = "adb pair client\0".getBytes(StandardCharsets.US_ASCII);
    private static final byte[] SERVER = "adb pair server\0".getBytes(StandardCharsets.US_ASCII);
    private static final int PEER_INFO = 8192;

    private AdbTls() { }

    /** Abre TLS 1.3 sobre un socket ya conectado, presentando la llave ADB de esta app. */
    static SSLSocket wrap(Socket s, String host, int port, KeyPair kp) throws Exception {
        SSLContext ctx;
        try { ctx = SSLContext.getInstance("TLSv1.3"); } catch (Exception e) { ctx = SSLContext.getInstance("TLS"); }
        ctx.init(new KeyManager[] { keyManager(kp) }, new TrustManager[] { TRUST_ANY }, new SecureRandom());
        SSLSocket ss = (SSLSocket) ctx.getSocketFactory().createSocket(s, host, port, true);
        ss.setEnabledProtocols(new String[] { "TLSv1.3" });
        ss.setUseClientMode(true);
        ss.startHandshake();
        return ss;
    }

    /**
     * Vincula con la TV (puerto que muestra «Vincular dispositivo con código de vinculación»).
     * myKey: la llave pública en formato adb ("base64 nombre\0"). Devuelve el nombre de la TV (adb-SERIE-xxxx).
     */
    static String pair(String host, int port, String code, KeyPair kp, byte[] myKey) throws Exception {
        Socket raw = new Socket();
        raw.connect(new InetSocketAddress(host, port), 5000);
        raw.setSoTimeout(15000);
        if (ownTls || !platformExporter()) {
            // Android 11: TLS 1.3 propio, porque la API del material exportado está bloqueada para apps
            final Tls13 t;
            try {
                t = Tls13.connect(raw, kp, certificate(kp).getEncoded());
            } catch (Exception e) {
                try { raw.close(); } catch (IOException ignored) { /* ya cerrado */ }
                throw new IOException("No se pudo abrir la conexión segura con la TV. ¿Es el puerto de «Vincular»?", e);
            }
            try {
                return exchange(t.export(LABEL, 64), code, myKey, new Chan() {
                    @Override public void write(byte[] b) throws IOException { t.write(b); }
                    @Override public void readFully(byte[] b) throws IOException { t.readFully(b); }
                });
            } finally {
                t.close();
            }
        }
        final SSLSocket s;
        try {
            s = wrap(raw, host, port, kp);
        } catch (Exception e) {
            try { raw.close(); } catch (IOException ignored) { /* ya cerrado */ }
            throw new IOException("No se pudo abrir la conexión segura con la TV. ¿Es el puerto de «Vincular»?", e);
        }
        try {
            final OutputStream out = s.getOutputStream();
            final DataInputStream in = new DataInputStream(s.getInputStream());
            return exchange(exportKeyingMaterial(s), code, myKey, new Chan() {
                @Override public void write(byte[] b) throws IOException { out.write(b); out.flush(); }
                @Override public void readFully(byte[] b) throws IOException { in.readFully(b); }
            });
        } finally {
            try { s.close(); } catch (IOException ignored) { /* ya cerrado */ }
        }
    }

    /** Para probar en la PC el camino de Android 11. */
    static boolean ownTls;

    private static final byte[] LABEL = "adb-label\0".getBytes(StandardCharsets.US_ASCII);

    private interface Chan {
        void write(byte[] b) throws IOException;
        void readFully(byte[] b) throws IOException;
    }

    private static boolean platformExporter() {
        try {
            Class.forName("android.net.ssl.SSLSockets").getMethod("exportKeyingMaterial",
                    SSLSocket.class, String.class, byte[].class, int.class);
            return true;
        } catch (Exception e) {
            try {
                Class.forName("org.conscrypt.Conscrypt"); // pruebas en la PC
                return true;
            } catch (Exception e2) {
                return false;
            }
        }
    }

    /** SPAKE2 + intercambio cifrado de llaves (pairing_connection.cpp). */
    private static String exchange(byte[] ekm, String code, byte[] myKey, Chan ch) throws Exception {
        byte[] codeBytes = code.trim().getBytes(StandardCharsets.US_ASCII);
        byte[] pw = new byte[codeBytes.length + ekm.length];
        System.arraycopy(codeBytes, 0, pw, 0, codeBytes.length);
        System.arraycopy(ekm, 0, pw, codeBytes.length, ekm.length);
        Spake2 sp = new Spake2(true, CLIENT, SERVER, pw, new SecureRandom());

        writePacket(ch, 0, sp.msg);
        byte[] theirMsg = readPacket(ch, 0);
        byte[] key = hkdf(sp.process(theirMsg), "adb pairing_auth aes-128-gcm key", 16);

        byte[] info = new byte[PEER_INFO];
        info[0] = 0; // ADB_RSA_PUB_KEY
        System.arraycopy(myKey, 0, info, 1, Math.min(myKey.length, PEER_INFO - 1));
        writePacket(ch, 1, gcm(key, Cipher.ENCRYPT_MODE, 0, info));
        byte[] enc;
        try {
            enc = readPacket(ch, 1);
        } catch (IOException e) {
            throw new IOException("Código incorrecto o vencido", e);
        }
        byte[] theirs;
        try {
            theirs = gcm(key, Cipher.DECRYPT_MODE, 0, enc);
        } catch (Exception e) {
            throw new IOException("Código incorrecto o vencido", e);
        }
        int end = 1;
        while (end < theirs.length && theirs[end] != 0) end++;
        return new String(theirs, 1, end - 1, StandardCharsets.UTF_8);
    }

    // ---------- marco de pairing_connection ----------

    private static void writePacket(Chan ch, int type, byte[] payload) throws IOException {
        ByteBuffer b = ByteBuffer.allocate(6 + payload.length); // big endian
        b.put((byte) 1).put((byte) type).putInt(payload.length).put(payload);
        ch.write(b.array());
    }

    private static byte[] readPacket(Chan ch, int wantType) throws IOException {
        byte[] h = new byte[6];
        ch.readFully(h);
        ByteBuffer hb = ByteBuffer.wrap(h);
        int version = hb.get() & 255, type = hb.get() & 255, len = hb.getInt();
        if (version != 1 || type != wantType || len < 0 || len > 2 * PEER_INFO + 64)
            throw new IOException("respuesta inesperada de la TV");
        byte[] b = new byte[len];
        ch.readFully(b);
        return b;
    }

    private static byte[] gcm(byte[] key, int mode, long counter, byte[] data) throws Exception {
        byte[] nonce = new byte[12];
        ByteBuffer.wrap(nonce).order(ByteOrder.LITTLE_ENDIAN).putLong(counter);
        Cipher c = Cipher.getInstance("AES/GCM/NoPadding");
        c.init(mode, new SecretKeySpec(key, "AES"), new GCMParameterSpec(128, nonce));
        return c.doFinal(data);
    }

    /** HKDF-SHA256 sin sal (RFC 5869). */
    private static byte[] hkdf(byte[] ikm, String info, int len) throws Exception {
        Mac mac = Mac.getInstance("HmacSHA256");
        mac.init(new SecretKeySpec(new byte[32], "HmacSHA256"));
        byte[] prk = mac.doFinal(ikm);
        mac.init(new SecretKeySpec(prk, "HmacSHA256"));
        mac.update(info.getBytes(StandardCharsets.US_ASCII));
        mac.update((byte) 1);
        byte[] okm = mac.doFinal(), out = new byte[len];
        System.arraycopy(okm, 0, out, 0, len);
        return out;
    }

    /** true si este Android puede vincular con código (la API pública existe desde Android 12). */
    static boolean canPair() {
        return true; // Android 12+: API pública; Android 11: Tls13 propio
    }

    /** RFC 5705 con la etiqueta de adb. Android 12+ lo trae público (en Android 11 está bloqueado para apps). */
    static byte[] exportKeyingMaterial(SSLSocket s) throws Exception {
        String label = "adb-label\0";
        String[][] where = {
                { "android.net.ssl.SSLSockets" },
                { "com.android.org.conscrypt.Conscrypt" },
                { "org.conscrypt.Conscrypt" } };
        Exception last = null;
        for (String[] w : where) {
            try {
                Object r = Class.forName(w[0]).getMethod("exportKeyingMaterial", SSLSocket.class, String.class, byte[].class, int.class)
                        .invoke(null, s, label, null, 64);
                if (r instanceof byte[]) return (byte[]) r;
            } catch (Exception e) {
                last = e;
            }
        }
        throw new IOException("Vincular con código necesita Android 12 o más nuevo en este equipo", last);
    }

    // ---------- certificado y llaves ----------

    private static final TrustManager TRUST_ANY = new X509TrustManager() {
        // La TV no tiene un certificado verificable: en la vinculación la autenticidad la da el código
        // (SPAKE2 sobre el material exportado de esta misma sesión TLS), igual que en adb.
        @Override public void checkClientTrusted(X509Certificate[] c, String a) { }
        @Override public void checkServerTrusted(X509Certificate[] c, String a) { }
        @Override public X509Certificate[] getAcceptedIssuers() { return new X509Certificate[0]; }
    };

    private static X509ExtendedKeyManager keyManager(final KeyPair kp) throws Exception {
        final X509Certificate cert = certificate(kp);
        return new X509ExtendedKeyManager() {
            @Override public String[] getClientAliases(String t, Principal[] i) { return new String[] { "adb" }; }
            @Override public String chooseClientAlias(String[] t, Principal[] i, Socket s) { return "adb"; }
            @Override public String chooseEngineClientAlias(String[] t, Principal[] i, SSLEngine e) { return "adb"; }
            @Override public String[] getServerAliases(String t, Principal[] i) { return null; }
            @Override public String chooseServerAlias(String t, Principal[] i, Socket s) { return null; }
            @Override public X509Certificate[] getCertificateChain(String a) { return new X509Certificate[] { cert }; }
            @Override public PrivateKey getPrivateKey(String a) { return kp.getPrivate(); }
        };
    }

    /** Certificado X.509 autofirmado con la llave ADB (adbd solo mira la llave pública). */
    static X509Certificate certificate(KeyPair kp) throws Exception {
        byte[] alg = seq(oid(new int[] { 1, 2, 840, 113549, 1, 1, 11 }), new byte[] { 0x05, 0x00 });
        byte[] name = seq(set(seq(oid(new int[] { 2, 5, 4, 3 }), tlv(0x0C, "neo".getBytes(StandardCharsets.UTF_8)))));
        byte[] validity = seq(tlv(0x17, "200101000000Z".getBytes(StandardCharsets.US_ASCII)),
                tlv(0x17, "491231235959Z".getBytes(StandardCharsets.US_ASCII)));
        byte[] tbs = seq(tlv(0xA0, tlv(0x02, new byte[] { 2 })), tlv(0x02, new byte[] { 1 }), alg, name, validity, name,
                kp.getPublic().getEncoded());
        Signature sig = Signature.getInstance("SHA256withRSA");
        sig.initSign(kp.getPrivate());
        sig.update(tbs);
        byte[] s = sig.sign(), bits = new byte[s.length + 1];
        System.arraycopy(s, 0, bits, 1, s.length);
        byte[] der = seq(tbs, alg, tlv(0x03, bits));
        return (X509Certificate) CertificateFactory.getInstance("X.509").generateCertificate(new ByteArrayInputStream(der));
    }

    private static byte[] tlv(int tag, byte[] v) {
        ByteArrayOutputStream o = new ByteArrayOutputStream();
        o.write(tag);
        int n = v.length;
        if (n < 128) o.write(n);
        else if (n < 256) { o.write(0x81); o.write(n); }
        else if (n < 65536) { o.write(0x82); o.write(n >> 8); o.write(n & 255); }
        else { o.write(0x83); o.write(n >> 16); o.write((n >> 8) & 255); o.write(n & 255); }
        o.write(v, 0, n);
        return o.toByteArray();
    }

    private static byte[] seq(byte[]... parts) { return tlv(0x30, cat(parts)); }

    private static byte[] set(byte[]... parts) { return tlv(0x31, cat(parts)); }

    private static byte[] cat(byte[][] parts) {
        ByteArrayOutputStream o = new ByteArrayOutputStream();
        for (byte[] p : parts) o.write(p, 0, p.length);
        return o.toByteArray();
    }

    private static byte[] oid(int[] c) {
        ByteArrayOutputStream o = new ByteArrayOutputStream();
        o.write(40 * c[0] + c[1]);
        for (int i = 2; i < c.length; i++) {
            int v = c[i];
            byte[] tmp = new byte[5];
            int n = 0;
            do { tmp[n++] = (byte) (v & 0x7F); v >>>= 7; } while (v != 0);
            for (int j = n - 1; j >= 0; j--) o.write(tmp[j] | (j > 0 ? 0x80 : 0));
        }
        return tlv(0x06, o.toByteArray());
    }
}
