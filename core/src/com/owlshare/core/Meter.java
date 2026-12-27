package com.owlshare.core;

/** Bytes per second over the last few seconds. */
public final class Meter {
    private final java.util.concurrent.atomic.AtomicLong total = new java.util.concurrent.atomic.AtomicLong();
    private final long[] at = new long[16], sum = new long[16];
    private int n;
    public volatile long peak;

    public void add(long b) { total.addAndGet(b); }
    public long total() { return total.get(); }

    /** Called about four times a second. */
    public synchronized void tick() {
        long now = System.nanoTime();
        at[n & 15] = now;
        sum[n++ & 15] = total.get();
        if (n > 5) peak = Math.max(peak, over(4));
    }

    private long over(int back) {
        int k = Math.min(back, Math.min(n - 1, 15));
        if (k < 1) return 0;
        long dt = at[n - 1 & 15] - at[n - 1 - k & 15];
        return dt <= 0 ? 0 : (long) ((sum[n - 1 & 15] - sum[n - 1 - k & 15]) * 1e9 / dt);
    }

    public synchronized long speed() { return over(12); }
    public synchronized void still() { n = 0; }
}
