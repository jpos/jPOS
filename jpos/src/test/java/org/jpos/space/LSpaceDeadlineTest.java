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

package org.jpos.space;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Lifetimes and wait budgets longer than one step of nanoTime arithmetic.
 * Time is supplied by the test, so nothing here waits.
 */
public class LSpaceDeadlineTest {
    private static final long MS = 1_000_000L;
    private static final long STEP = LSpace.MAX_MILLIS * MS;    // longest single step, in nanos
    // Start points include values next to the ends of the long range, where nanoTime wraps.
    private static final long[] STARTS = { 0L, 12345L, Long.MAX_VALUE - 7, Long.MIN_VALUE + 7, -1L };

    @Test
    public void shortDeadlineExpiresExactly() {
        for (long start : STARTS) {
            LSpace.Deadline d = new LSpace.Deadline(start, 5);
            assertEquals(5 * MS, d.remaining(start));
            assertEquals(1, d.remaining(start + 5 * MS - 1));
            assertTrue(d.remaining(start + 5 * MS) <= 0);
            assertTrue(d.remaining(start + 6 * MS) <= 0);
        }
    }

    @Test
    public void remainderBeyondOneStepIsPreserved() {
        for (long start : STARTS) {
            LSpace.Deadline d = new LSpace.Deadline(start, LSpace.MAX_MILLIS + 5);
            assertEquals(STEP, d.remaining(start));
            assertEquals(1, d.remaining(start + STEP - 1));
            // the first step is over, five milliseconds are still owed
            assertEquals(5 * MS, d.remaining(start + STEP));
            assertEquals(1, d.remaining(start + STEP + 5 * MS - 1));
            assertTrue(d.remaining(start + STEP + 5 * MS) <= 0);
        }
    }

    @Test
    public void lateObservationDoesNotExtendTheDeadline() {
        long start = Long.MAX_VALUE - 7;
        LSpace.Deadline d = new LSpace.Deadline(start, LSpace.MAX_MILLIS + 5);
        // first look happens three milliseconds into the second step
        assertEquals(2 * MS, d.remaining(start + STEP + 3 * MS));

        d = new LSpace.Deadline(start, LSpace.MAX_MILLIS + 5);
        // first look happens after the whole deadline has passed
        assertTrue(d.remaining(start + STEP + 6 * MS) <= 0);
    }

    @Test
    public void longestBudgetExpiresAfterExactlyThatLong() {
        for (long start : STARTS) {
            LSpace.Deadline d = new LSpace.Deadline(start, Long.MAX_VALUE);
            long now = start;
            long elapsed = 0;       // milliseconds
            int steps = 0;
            while (Long.MAX_VALUE - elapsed > LSpace.MAX_MILLIS) {
                now += STEP;
                elapsed += LSpace.MAX_MILLIS;
                steps++;
                assertTrue(d.remaining(now) > 0, "expired early after " + elapsed + " ms");
            }
            assertTrue(steps > 1_000_000, "the loop must cross the step boundary many times");
            long last = (Long.MAX_VALUE - elapsed) * MS;
            assertEquals(last, d.remaining(now));
            assertEquals(1, d.remaining(now + last - 1));
            assertTrue(d.remaining(now + last) <= 0);
        }
    }

    @Test
    public void leaseBeyondOneStepStaysVisibleUntilItsEnd() {
        long start = Long.MAX_VALUE - 7;
        LSpace.Expirable e = new LSpace.Expirable("v", new LSpace.Deadline(start, LSpace.MAX_MILLIS + 5));
        assertFalse(e.isExpired(start));
        assertFalse(e.isExpired(start + STEP));
        assertFalse(e.isExpired(start + STEP + 5 * MS - 1));
        assertTrue(e.isExpired(start + STEP + 5 * MS));
    }

    @Test
    public void deadlinesOrderByTheirEnd() {
        long start = 12345L;
        LSpace.Deadline shorter = new LSpace.Deadline(start, LSpace.MAX_MILLIS + 5);
        LSpace.Deadline longer = new LSpace.Deadline(start, LSpace.MAX_MILLIS + 6);
        LSpace.Deadline longest = new LSpace.Deadline(start, Long.MAX_VALUE);
        assertTrue(shorter.compareTo(longer) < 0);
        assertTrue(longer.compareTo(shorter) > 0);
        assertTrue(longer.compareTo(longest) < 0);
        assertEquals(0, shorter.compareTo(new LSpace.Deadline(start, LSpace.MAX_MILLIS + 5)));

        // advancing one of them into its second step must not change the order
        shorter.remaining(start + STEP + 1);
        assertTrue(shorter.compareTo(longer) < 0);
        assertTrue(new LSpace.Deadline(start + STEP, 4).compareTo(shorter) < 0);
        assertTrue(new LSpace.Deadline(start + STEP, 6).compareTo(shorter) > 0);
    }
}
