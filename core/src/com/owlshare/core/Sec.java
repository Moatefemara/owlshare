package com.owlshare.core;

import java.io.EOFException;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.channels.SocketChannel;
import java.security.GeneralSecurityException;

import javax.crypto.Cipher;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;

/**
 * One encrypted connection. Every record is a 4-byte length and an AES-256-GCM box; the counter that
 * numbers the records is the nonce, so a record that is changed, dropped, repeated or moved ends the connection.
 */
public final class Sec {
    /** The most that one record carries. */
    public static final int REC = 256 * 1024 + 1;
    private static final int TAG = 16;

    public final SocketChannel ch;
    private final Cipher enc, dec;
    private final SecretKeySpec ek, dk;
    private long en, dn;
    private final ByteBuffer out = ByteBuffer.allocateDirect(4 + REC + TAG);
    private final ByteBuffer in = ByteBuffer.allocateDirect(2 * (4 + REC + TAG));
    private final ByteBuffer plain = ByteBuffer.allocateDirect(REC + TAG);
    public volatile long wire;

    public Sec(SocketChannel ch, byte[] sendKey, byte[] recvKey) throws GeneralSecurityException {
        this.ch = ch;
        enc = Cipher.getInstance("AES/GCM/NoPadding");
        dec = Cipher.getInstance("AES/GCM/NoPadding");
        ek = new SecretKeySpec(sendKey, "AES");
        dk = new SecretKeySpec(recvKey, "AES");
        in.limit(0);
    }

    private static GCMParameterSpec iv(long n) {
        byte[] b = new byte[12];
        for (int i = 11; i >= 4; i--) { b[i] = (byte) n; n >>>= 8; }
        return new GCMParameterSpec(128, b);
    }

    /** Sends one record. Not safe for two threads at once. */
    public void send(ByteBuffer p) throws IOException {
        int n = p.remaining();
        if (n > REC) throw new IOException("record too long");
        out.clear();
        out.position(4);
        try {
            enc.init(Cipher.ENCRYPT_MODE, ek, iv(en++));
            enc.doFinal(p, out);
        } catch (GeneralSecurityException e) { throw new IOException("encrypt", e); }
        out.putInt(0, out.position() - 4);
        out.flip();
        while (out.hasRemaining()) if (ch.write(out) < 0) throw new EOFException();
        wire += n;
    }

    private void need(int n) throws IOException {
        if (in.remaining() >= n) return;
        if (in.capacity() - in.position() < n) in.compact();
        else { int p = in.position(), l = in.limit(); in.position(l); in.limit(in.capacity()); mark = p; fill(n); return; }
        mark = 0;
        fill(n);
    }

    private int mark;

    private void fill(int n) throws IOException {
        // Here "in" is open for writing and its unread part starts at "mark".
        while (in.position() - mark < n) {
            if (ch.read(in) < 0) { in.limit(in.position()); in.position(mark); throw new EOFException("closed"); }
        }
        in.limit(in.position());
        in.position(mark);
    }

    /** Waits for one record. The buffer is good until the next call. */
    public ByteBuffer recv() throws IOException {
        need(4);
        int n = in.getInt(in.position());
        if (n < TAG || n > REC + TAG) throw new IOException("bad record");
        need(4 + n);
        in.position(in.position() + 4);
        int end = in.limit();
        in.limit(in.position() + n);
        plain.clear();
        try {
            dec.init(Cipher.DECRYPT_MODE, dk, iv(dn++));
            dec.doFinal(in, plain);
        } catch (GeneralSecurityException e) { throw new IOException("damaged data", e); }
        in.limit(end);
        plain.flip();
        wire += plain.remaining();
        return plain;
    }

    public void close() {
        try { ch.close(); } catch (IOException ignored) { }
    }

    /** Plain helper for the opening exchange, before there are keys. */
    public static byte[] readFully(SocketChannel ch, int n) throws IOException {
        ByteBuffer b = ByteBuffer.allocate(n);
        while (b.hasRemaining()) if (ch.read(b) < 0) throw new EOFException("closed");
        return b.array();
    }

    public static void writeFully(SocketChannel ch, byte[] d) throws IOException {
        ByteBuffer b = ByteBuffer.wrap(d);
        while (b.hasRemaining()) ch.write(b);
    }
}
