package com.owlshare.core;

import java.math.BigInteger;
import java.nio.charset.Charset;
import java.security.AlgorithmParameters;
import java.security.GeneralSecurityException;
import java.security.KeyFactory;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.MessageDigest;
import java.security.PrivateKey;
import java.security.PublicKey;
import java.security.SecureRandom;
import java.security.Signature;
import java.security.interfaces.ECPublicKey;
import java.security.spec.ECGenParameterSpec;
import java.security.spec.ECParameterSpec;
import java.security.spec.ECPoint;
import java.security.spec.ECPublicKeySpec;
import java.security.spec.PKCS8EncodedKeySpec;

import javax.crypto.KeyAgreement;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;

/** The key work: P-256 for agreeing on keys and for a device's lasting identity, HKDF for the rest. */
public final class Keys {
    public static final Charset UTF8 = Charset.forName("UTF-8");
    private static final SecureRandom RND = new SecureRandom();

    private Keys() { }

    public static byte[] random(int n) { byte[] b = new byte[n]; RND.nextBytes(b); return b; }
    public static int randomInt(int bound) { return RND.nextInt(bound); }

    public static KeyPair pair() throws GeneralSecurityException {
        KeyPairGenerator g = KeyPairGenerator.getInstance("EC");
        g.initialize(new ECGenParameterSpec("secp256r1"), RND);
        return g.generateKeyPair();
    }

    /** The public key as the 65 bytes 04 | x | y. */
    public static byte[] raw(PublicKey k) {
        ECPoint w = ((ECPublicKey) k).getW();
        byte[] o = new byte[65];
        o[0] = 4;
        put(w.getAffineX(), o, 1);
        put(w.getAffineY(), o, 33);
        return o;
    }

    private static void put(BigInteger v, byte[] o, int at) {
        byte[] b = v.toByteArray();
        int n = Math.min(32, b.length);
        System.arraycopy(b, b.length - n, o, at + 32 - n, n);
    }

    public static PublicKey pub(byte[] raw) throws GeneralSecurityException {
        if (raw.length != 65 || raw[0] != 4) throw new GeneralSecurityException("bad key");
        AlgorithmParameters a = AlgorithmParameters.getInstance("EC");
        a.init(new ECGenParameterSpec("secp256r1"));
        ECParameterSpec spec = a.getParameterSpec(ECParameterSpec.class);
        byte[] x = new byte[32], y = new byte[32];
        System.arraycopy(raw, 1, x, 0, 32);
        System.arraycopy(raw, 33, y, 0, 32);
        BigInteger bx = new BigInteger(1, x), by = new BigInteger(1, y);
        // y^2 = x^3 + ax + b: never use a point that isn't on the curve.
        BigInteger pr = ((java.security.spec.ECFieldFp) spec.getCurve().getField()).getP();
        BigInteger r = bx.modPow(BigInteger.valueOf(3), pr).add(spec.getCurve().getA().multiply(bx)).add(spec.getCurve().getB()).mod(pr);
        if (bx.compareTo(pr) >= 0 || by.compareTo(pr) >= 0 || !by.multiply(by).mod(pr).equals(r)) throw new GeneralSecurityException("bad point");
        return KeyFactory.getInstance("EC").generatePublic(new ECPublicKeySpec(new ECPoint(bx, by), spec));
    }

    public static PrivateKey priv(byte[] pkcs8) throws GeneralSecurityException {
        return KeyFactory.getInstance("EC").generatePrivate(new PKCS8EncodedKeySpec(pkcs8));
    }

    public static byte[] agree(PrivateKey mine, PublicKey theirs) throws GeneralSecurityException {
        KeyAgreement k = KeyAgreement.getInstance("ECDH");
        k.init(mine);
        k.doPhase(theirs, true);
        return k.generateSecret();
    }

    public static byte[] sign(PrivateKey k, byte[]... m) throws GeneralSecurityException {
        Signature s = Signature.getInstance("SHA256withECDSA");
        s.initSign(k);
        for (byte[] b : m) s.update(b);
        return s.sign();
    }

    public static boolean check(PublicKey k, byte[] sig, byte[]... m) {
        try {
            Signature s = Signature.getInstance("SHA256withECDSA");
            s.initVerify(k);
            for (byte[] b : m) s.update(b);
            return s.verify(sig);
        } catch (GeneralSecurityException e) { return false; }
    }

    public static byte[] sha(byte[]... m) {
        try {
            MessageDigest d = MessageDigest.getInstance("SHA-256");
            for (byte[] b : m) d.update(b);
            return d.digest();
        } catch (GeneralSecurityException e) { throw new IllegalStateException(e); }
    }

    public static byte[] hmac(byte[] key, byte[]... m) {
        try {
            Mac h = Mac.getInstance("HmacSHA256");
            h.init(new SecretKeySpec(key, "HmacSHA256"));
            for (byte[] b : m) h.update(b);
            return h.doFinal();
        } catch (GeneralSecurityException e) { throw new IllegalStateException(e); }
    }

    public static byte[] expand(byte[] prk, String info, int n) {
        byte[] o = new byte[n], t = new byte[0], i = info.getBytes(UTF8);
        for (int at = 0, c = 1; at < n; c++) {
            t = hmac(prk, t, i, new byte[]{(byte) c});
            int k = Math.min(t.length, n - at);
            System.arraycopy(t, 0, o, at, k);
            at += k;
        }
        return o;
    }

    public static boolean same(byte[] a, byte[] b) { return MessageDigest.isEqual(a, b); }

    public static byte[] join(byte[]... m) {
        int n = 0;
        for (byte[] b : m) n += b.length;
        byte[] o = new byte[n];
        n = 0;
        for (byte[] b : m) { System.arraycopy(b, 0, o, n, b.length); n += b.length; }
        return o;
    }

    public static String hex(byte[] b) {
        StringBuilder s = new StringBuilder(b.length * 2);
        for (byte x : b) s.append(Character.forDigit((x >> 4) & 15, 16)).append(Character.forDigit(x & 15, 16));
        return s.toString();
    }

    public static byte[] unhex(String s) {
        if ((s.length() & 1) != 0) throw new IllegalArgumentException("hex");
        byte[] b = new byte[s.length() / 2];
        for (int i = 0; i < b.length; i++) {
            int h = Character.digit(s.charAt(2 * i), 16), l = Character.digit(s.charAt(2 * i + 1), 16);
            if (h < 0 || l < 0) throw new IllegalArgumentException("hex");
            b[i] = (byte) (h << 4 | l);
        }
        return b;
    }

    public static String b64(byte[] b) { return java.util.Base64.getEncoder().encodeToString(b); }
    public static byte[] unb64(String s) { return java.util.Base64.getDecoder().decode(s); }

    /** A device's short name for its key: the first 16 bytes of its SHA-256. */
    public static String print(byte[] rawPub) {
        byte[] h = sha(rawPub), o = new byte[16];
        System.arraycopy(h, 0, o, 0, 16);
        return hex(o);
    }
}
