/*
 * jPOS Project [http://jpos.org]
 * Copyright (C) 2000-2026 jPOS Software SRL
 *
 * This program is free software: you can redistribute it and/or modify
 * it under the terms of the GNU Affero General Public License as
 * published by the Free Software Foundation, either version 3 of the
 * License, or (at your option) any later version.
 *
 * This program is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 * GNU Affero General Public License for more details.
 *
 * You should have received a copy of the GNU Affero General Public License
 * along with this program.  If not, see <http://www.gnu.org/licenses/>.
 */

package org.jpos.util;

import java.util.function.LongSupplier;

/**
 * ThroughputControl limits the throughput
 * of a process to a maximum number of transactions in
 * a given period of time.
 *
 * As an example, the following code will cap the transaction count
 * at 15 every second (a.k.a. 15 TPS).
 *
 * <pre>
 *
 *  ThroughputControl throughput = new ThroughputControl(15, 1000);
 *
 *  while (isConditionTrue()) {
 *      throughput.control();
 *      // Do stuff.
 *  }
 *
 * </pre>
 */
public class ThroughputControl {
    private int[] period;
    private int[] max;
    private int[] cnt;
    private long[] start;
    private long[] sleep;
    private final LongSupplier nanoTimeSource;

    /**
     * Constructs a throttle limiting throughput to {@code maxTransactions} per period.
     *
     * @param maxTransactions Transaction count threshold.
     * @param periodInMillis Time window, expressed in milliseconds.
     */
    public ThroughputControl (int maxTransactions, int periodInMillis) {
        this (new int[] { maxTransactions },
              new int[] { periodInMillis });
    }



    /**
     * Constructs a throttle with multiple parallel rate-limit windows.
     *
     * @param maxTransactions An array with transaction count thresholds.
     * @param periodInMillis An array of time windows, expressed in milliseconds.
     */
    public ThroughputControl (int[] maxTransactions, int[] periodInMillis) {
        this (maxTransactions, periodInMillis, System::nanoTime);
    }



    /**
     * Internal constructor that allows injecting a nano time source for tests.
     */
    ThroughputControl (int[] maxTransactions, int[] periodInMillis, LongSupplier nanoTimeSource) {
        super();
        this.nanoTimeSource = nanoTimeSource;
        int l = maxTransactions.length;
        period = new int[l];
        max = new int[l];
        cnt = new int[l];
        start = new long[l];
        sleep = new long[l];
        for (int i=0; i<l; i++) {
            this.max[i]    = maxTransactions[i];
            this.period[i] = periodInMillis[i];
            this.sleep[i]  = pollInterval(periodInMillis[i]);
            this.start[i]  = nanoTimeSource.getAsLong();
        }
    }



    /**
     * Polling interval used while a thread waits for the window to refill:
     * 10% of the period, clamped to the [50, 500] ms range.
     */
    static long pollInterval(int periodInMillis) {
        return Math.clamp(periodInMillis / 10, 50L, 500L);
    }



    /**
     * This method should be called on every transaction.
     * It will pause the thread for a while when the threshold is reached
     * in order to control the process throughput.
     *
     * @return Returns sleep time in milliseconds when threshold is reached. Otherwise, zero.
     */
    public long control() {
        boolean delayed = false;
        long init = nanoTimeSource.getAsLong();
        for (int i=0; i<cnt.length; i++) {
            synchronized (this) {
                cnt[i]++;
            }
            do {
                if (cnt[i] > max[i]) {
                    delayed = true;
                    try {
                        Thread.sleep (sleep[i]);
                    } catch (InterruptedException e) { }
                }
                synchronized (this) {
                    long now = nanoTimeSource.getAsLong();
                    long elapsed = toMillis(now - start[i]);
                    if (elapsed > period[i]) {
                        // A long idle time must not overflow. The cap still releases a full window.
                        long allowed = Math.min (elapsed, Integer.MAX_VALUE) * max[i] / period[i];
                        start[i] = now;
                        cnt[i] = (int) Math.max (cnt[i] - allowed, 0L);
                    }
                }
            } while (cnt[i] > max[i]);
        }
        return delayed ? toMillis(nanoTimeSource.getAsLong() - init) : 0L;
    }

    private static long toMillis(long nanos) {
        return nanos / 1_000_000L;
    }

    @Override
    public String toString() {
        StringBuilder sb = new StringBuilder("ThroughputControl [");
        for (int i = 0; i < max.length; i++) {
            sb.append(String.format(
                "%d: max = %d, period = %dms",
                i, max[i], period[i]
            ));
            if (i < max.length - 1) {
                sb.append("; ");
            }
        }
        sb.append("]");
        return sb.toString();
    }
}

