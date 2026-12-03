package com.gonzalo.neolauncher;

import java.math.BigInteger;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.security.MessageDigest;
import java.security.SecureRandom;

/**
 * SPAKE2 sobre edwards25519, igual al de BoringSSL (spake25519.c), que es el que usa Android para
 * «Vincular dispositivo con código de vinculación». Ambos lados prueban que conocen el código de
 * 6 cifras sin mandarlo por la red; de ahí sale la clave con la que se cifra el intercambio de llaves.
 * Aritmética simple con BigInteger: son unas pocas multiplicaciones por emparejamiento.
 */
final class Spake2 {

    private static final BigInteger Q = BigInteger.ONE.shiftLeft(255).subtract(BigInteger.valueOf(19));
    private static final BigInteger L = BigInteger.ONE.shiftLeft(252).add(new BigInteger("27742317777372353535851937790883648493"));
    private static final BigInteger D = BigInteger.valueOf(-121665).multiply(BigInteger.valueOf(121666).modInverse(Q)).mod(Q);
    private static final BigInteger I = BigInteger.valueOf(2).modPow(Q.subtract(BigInteger.ONE).shiftRight(2), Q);
    private static final BigInteger[] ZERO = { BigInteger.ZERO, BigInteger.ONE };
    private static final BigInteger[] B;
    private static final BigInteger[] M, N;

    static {
        BigInteger by = BigInteger.valueOf(4).multiply(BigInteger.valueOf(5).modInverse(Q)).mod(Q);
        B = new BigInteger[] { xRecover(by), by };
        M = genPoint("edwards25519 point generation seed (M)");
        N = genPoint("edwards25519 point generation seed (N)");
    }

    private final boolean alice;
    private final byte[] myName, theirName, passwordHash;
    private final BigInteger priv, passwordScalar;
    final byte[] msg;

    Spake2(boolean alice, byte[] myName, byte[] theirName, byte[] password, SecureRandom rnd) throws Exception {
        this.alice = alice;
        this.myName = myName;
        this.theirName = theirName;
        byte[] r = new byte[64];
        rnd.nextBytes(r);
        priv = le(r).mod(L).shiftLeft(3); // por 8: limpia el cofactor
        passwordHash = MessageDigest.getInstance("SHA-512").digest(password);
        BigInteger ps = le(passwordHash).mod(L);
        // BoringSSL suma un múltiplo de l para que quede múltiplo de 8 (su «password scalar hack»)
        for (int k = 0; k < 8; k++) {
            BigInteger t = ps.add(L.multiply(BigInteger.valueOf(k)));
            if (!t.testBit(0) && !t.testBit(1) && !t.testBit(2)) { ps = t; break; }
        }
        passwordScalar = ps;
        msg = encode(add(mul(priv, B), mul(ps, alice ? M : N)));
    }

    /** Con el mensaje del otro lado devuelve la clave compartida (64 bytes). */
    byte[] process(byte[] theirMsg) throws Exception {
        BigInteger[] qs = decode(theirMsg);
        BigInteger[] mask = mul(passwordScalar, alice ? N : M);
        BigInteger[] qe = add(qs, new BigInteger[] { mask[0].negate().mod(Q), mask[1] });
        byte[] k = encode(mul(priv, qe));
        MessageDigest h = MessageDigest.getInstance("SHA-512");
        byte[][] parts = alice ? new byte[][] { myName, theirName, msg, theirMsg }
                : new byte[][] { theirName, myName, theirMsg, msg };
        for (byte[] p : parts) prefixed(h, p);
        prefixed(h, k);
        prefixed(h, passwordHash);
        return h.digest();
    }

    private static void prefixed(MessageDigest h, byte[] b) {
        h.update(ByteBuffer.allocate(8).order(ByteOrder.LITTLE_ENDIAN).putLong(b.length).array());
        h.update(b);
    }

    // ---------- curva ----------

    private static BigInteger[] add(BigInteger[] p, BigInteger[] q) {
        BigInteger t = D.multiply(p[0]).multiply(q[0]).multiply(p[1]).multiply(q[1]).mod(Q);
        BigInteger x = p[0].multiply(q[1]).add(q[0].multiply(p[1])).multiply(BigInteger.ONE.add(t).modInverse(Q)).mod(Q);
        BigInteger y = p[1].multiply(q[1]).add(p[0].multiply(q[0])).multiply(BigInteger.ONE.subtract(t).mod(Q).modInverse(Q)).mod(Q);
        return new BigInteger[] { x, y };
    }

    private static BigInteger[] mul(BigInteger k, BigInteger[] p) {
        BigInteger[] r = ZERO;
        for (int i = k.bitLength() - 1; i >= 0; i--) {
            r = add(r, r);
            if (k.testBit(i)) r = add(r, p);
        }
        return r;
    }

    private static BigInteger xRecover(BigInteger y) {
        BigInteger yy = y.multiply(y);
        BigInteger xx = yy.subtract(BigInteger.ONE).multiply(D.multiply(yy).add(BigInteger.ONE).modInverse(Q)).mod(Q);
        BigInteger x = xx.modPow(Q.add(BigInteger.valueOf(3)).shiftRight(3), Q);
        if (!x.multiply(x).subtract(xx).mod(Q).equals(BigInteger.ZERO)) x = x.multiply(I).mod(Q);
        if (x.testBit(0)) x = Q.subtract(x);
        return x;
    }

    private static boolean onCurve(BigInteger[] p) {
        BigInteger xx = p[0].multiply(p[0]), yy = p[1].multiply(p[1]);
        return yy.subtract(xx).subtract(BigInteger.ONE).subtract(D.multiply(xx).multiply(yy)).mod(Q).signum() == 0;
    }

    private static BigInteger[] decode(byte[] s) throws Exception {
        if (s.length != 32) throw new Exception("mensaje SPAKE2 inválido");
        BigInteger n = le(s);
        BigInteger y = n.clearBit(255);
        BigInteger x = xRecover(y);
        if (x.testBit(0) != n.testBit(255)) x = Q.subtract(x).mod(Q);
        BigInteger[] p = { x, y };
        if (!onCurve(p)) throw new Exception("mensaje SPAKE2 inválido");
        return p;
    }

    private static byte[] encode(BigInteger[] p) {
        BigInteger v = p[0].testBit(0) ? p[1].setBit(255) : p[1];
        byte[] be = v.toByteArray(), out = new byte[32];
        for (int i = 0; i < 32 && i < be.length; i++) out[i] = be[be.length - 1 - i];
        return out;
    }

    private static BigInteger[] genPoint(String seed) {
        try {
            MessageDigest sha = MessageDigest.getInstance("SHA-256");
            byte[] v = sha.digest(seed.getBytes("US-ASCII"));
            while (true) {
                try {
                    return decode(v);
                } catch (Exception notOnCurve) {
                    v = sha.digest(v);
                }
            }
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    private static BigInteger le(byte[] b) {
        byte[] be = new byte[b.length + 1];
        for (int i = 0; i < b.length; i++) be[b.length - i] = b[i];
        return new BigInteger(be);
    }
}
