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

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.time.Instant;
import java.util.Arrays;
import java.util.PrimitiveIterator;
import java.util.concurrent.CountDownLatch;
import java.util.function.LongSupplier;


public class ThroughputControlTestCase {
    @Test
    public void testSingleThread () throws Exception {
        ThroughputControl tc = new ThroughputControl (2, 1000);
        Instant start = Instant.now();
        assertTrue (tc.control() == 0L, "Control should return 0L");
        // Allow for low system timer accuracy via a tolerance of 25 milliseconds either way:
        assertTrue (
                Duration.between(start, Instant.now()).toMillis() < 1000L + 25L,
                "Elapsed time should be less than one second"
        );
        tc.control();
        assertTrue (
                Duration.between(start, Instant.now()).toMillis() < 1000L + 25L,
                "Elapsed time should still be less than one second"
        );
        tc.control();
        assertTrue (
                Duration.between(start, Instant.now()).toMillis() > 1000L - 25L,
                "Elapsed time should be greater than one second"
        );
        tc.control();
        assertTrue (
                Duration.between(start, Instant.now()).toMillis() < 2000L - 25L,
                "second transaction should be less than two seconds"
        );
    }
    @Test
    public void testFifty () throws Exception {
        ThroughputControl tc = new ThroughputControl(10, 1000);
        long start = System.nanoTime();
        for (int i = 0; i < 50; i++)
            tc.control();

        long elapsed = (System.nanoTime() - start) / 1_000_000; // Convert to milliseconds
        assertTrue(
          elapsed >= 4000L,
          "50 transactions should take at least 4 seconds but took " + elapsed
        );
        assertTrue(
          elapsed < 6000L,
          "50 transactions shouldn't take more than approximately 6 seconds but took " + elapsed
        );


    }
    @Test
    public void testDualPeriod () throws Exception {
        ThroughputControl tc = new ThroughputControl (
            new int[] { 100, 150 }, 
            new int[] { 1000, 5000 }
        );
        Instant start = Instant.now();
        for (int i=0; i<100; i++)
            tc.control();

        long elapsed = Duration.between(start, Instant.now()).toMillis();
        assertTrue (
            elapsed <= 500L,
            "100 initial transactions should take more than about one second but took " + elapsed
        );
        for (int i=0; i<100; i++)
            tc.control();

        elapsed = Duration.between(start, Instant.now()).toMillis();
        assertTrue (
            elapsed >= 4000L,
            "100 additional transactions should take more than aprox five seconds but took " + elapsed
        );
    }
    @Test
    public void testMultiThread() throws Exception {
        final ThroughputControl tc = new ThroughputControl(2, 1000);
        int threadCount = 10;
        CountDownLatch startLatch = new CountDownLatch(1);
        CountDownLatch endLatch = new CountDownLatch(threadCount);
        long start = System.nanoTime();

        for (int i = 0; i < threadCount; i++) {
            new Thread(() -> {
                try {
                    startLatch.await(); // Ensure all threads start together
                    tc.control();
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                } finally {
                    endLatch.countDown(); // Signal thread completion
                }
            }).start();
        }

        startLatch.countDown(); // Release all threads
        endLatch.await(); // Wait for all threads to finish

        long elapsed = (System.nanoTime() - start) / 1_000_000; // Convert to milliseconds
        assertTrue(
          elapsed > 4000L && elapsed < 5000L,
          "10 transactions should take about four seconds but took " + elapsed
        );
    }


    @Test
    void pollIntervalScalesWithPeriod() {
        assertEquals(50L, ThroughputControl.pollInterval(200), "floor");
        assertEquals(100L, ThroughputControl.pollInterval(1000), "10 percent");
        assertEquals(500L, ThroughputControl.pollInterval(10000), "ceiling");
    }

    @Test
    void saturatedWindowReplenishesAfterThePeriod() {
        // Clock readings: constructor, first call (entry, check), second call (entry, three checks, return)
        PrimitiveIterator.OfLong readings = millis(0L, 0L, 0L, 40L, 90L, 100L, 101L, 103L);
        ThroughputControl tc = new ThroughputControl(new int[] { 1 }, new int[] { 100 }, readings::nextLong);

        assertEquals(0L, tc.control(), "below the threshold");
        assertEquals(63L, tc.control(), "delay from 40 to 103");
        assertFalse(readings.hasNext(), "should still be throttled at exactly 100 ms");
    }

    @Test
    void replenishesWhenTheTimeSourceWrapsAround() {
        long origin = Long.MAX_VALUE - 50_000_000L;
        PrimitiveIterator.OfLong readings = millis(0L, 0L, 0L, 40L, 101L, 101L);
        LongSupplier clock = () -> origin + readings.nextLong();
        ThroughputControl tc = new ThroughputControl(new int[] { 1 }, new int[] { 100 }, clock);

        assertEquals(0L, tc.control(), "below the threshold");
        assertEquals(61L, tc.control(), "delay from 40 to 101");
    }

    @Test
    void firstCallAfterFiveIdleDaysIsNotThrottled() {
        assertPassesAfterIdle(5000, Duration.ofDays(5));
    }

    @Test
    void firstCallAfterTwentyFiveIdleDaysIsNotThrottled() {
        assertPassesAfterIdle(1000, Duration.ofDays(25));
    }

    @Test
    void firstCallAfterAnIdleTimeThatOverflowsALongProductIsNotThrottled() {
        assertPassesAfterIdle(1_000_000_000, Duration.ofDays(109));
    }

    private static void assertPassesAfterIdle(int maxPerSecond, Duration idle) {
        // Clock readings: constructor, first call (entry, check), second call (entry, check).
        // A throttled second call asks for one more reading and fails.
        long later = idle.toMillis();
        PrimitiveIterator.OfLong readings = millis(0L, 0L, 0L, later, later);
        ThroughputControl tc = new ThroughputControl(
          new int[] { maxPerSecond }, new int[] { 1000 }, readings::nextLong);

        assertEquals(0L, tc.control(), "first call");
        assertEquals(0L, tc.control(), "call after the idle time");
    }

    private static PrimitiveIterator.OfLong millis(long... values) {
        return Arrays.stream(values).map(v -> v * 1_000_000L).iterator();
    }
}

