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

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

import java.lang.ref.WeakReference;
import java.util.concurrent.Callable;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Regression tests for the Space contract (SPACE-001 through SPACE-008) as it applies to LSpace.
 * Every test runs under a watchdog on a separate thread, so that a regression fails instead of
 * hanging the build even when the call under test does not respond to interruption.
 */
@Timeout(value = 30, unit = TimeUnit.SECONDS, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
public class LSpaceConformanceTest {
    private static final long WAIT = 5_000L;
    private static final long HUGE = Long.MAX_VALUE;

    private LSpace<String, String> sp;

    @BeforeEach
    public void setUp() {
        sp = new LSpace<>();
    }

    // ---------- SPACE-002: producer lifetimes ----------

    @Test
    public void maximumLifetimesRemainReadable() {
        for (long lifetime : new long[] { HUGE, HUGE - 1, HUGE / 1_000_000L + 1, HUGE / 2_000_000L }) {
            sp.out("out", "a", lifetime);
            sp.push("push", "a", lifetime);
            sp.put("put", "a", lifetime);
            sp.gc();
            assertEquals("a", sp.rdp("out"), "out lifetime " + lifetime);
            assertEquals("a", sp.rdp("push"), "push lifetime " + lifetime);
            assertEquals("a", sp.rdp("put"), "put lifetime " + lifetime);
            assertEquals("a", sp.inp("out"));
            assertEquals("a", sp.inp("push"));
            assertEquals("a", sp.inp("put"));
        }
    }

    @Test
    public void expiredEntriesAreSkippedAndOthersKeepTheirOrder() throws Exception {
        sp.out("k", "short", 20L);
        sp.out("k", "a");
        sp.out("k", "b", HUGE);
        Thread.sleep(60);
        assertEquals("a", sp.rdp("k"));
        assertEquals("a", sp.inp("k"));
        assertEquals("b", sp.inp("k"));
        assertNull(sp.inp("k"));
    }

    // ---------- SPACE-003: consumer budgets ----------

    @Test
    public void nonPositiveBudgetsPerformOneImmediateCheck() {
        String[] keys = { "k" };
        for (long budget : new long[] { 0L, -1L, -2L, Long.MIN_VALUE, Long.MIN_VALUE + 1, -HUGE / 1_000_000L - 1 }) {
            long start = System.nanoTime();
            assertNull(sp.in("k", budget), "in " + budget);
            assertNull(sp.rd("k", budget), "rd " + budget);
            assertNull(sp.in(new ObjectTemplate("k", "a"), budget), "template in " + budget);
            assertNull(sp.rd(new ObjectTemplate("k", "a"), budget), "template rd " + budget);
            assertNull(sp.nrd("k", budget), "nrd " + budget);
            assertFalse(sp.existAny(keys, budget), "existAny " + budget);
            assertTrue(elapsedMillis(start) < 1_000L, "budget " + budget + " must not wait");
            assertTrue(sp.isEmpty(), "an immediate check must not leave an empty entry behind");

            sp.out("k", "a");
            start = System.nanoTime();
            assertEquals("a", sp.rd("k", budget));
            assertEquals("a", sp.nrd("k", budget), "nrd returns the observed head");
            assertTrue(sp.existAny(keys, budget));
            assertEquals("a", sp.rd(new ObjectTemplate("k", "a"), budget));
            assertEquals("a", sp.in("k", budget));
            assertTrue(elapsedMillis(start) < 1_000L, "budget " + budget + " must not wait");
            assertNull(sp.rdp("k"));
        }
    }

    @Test
    public void maximumBudgetsWaitForAChange() throws Exception {
        for (long budget : new long[] { HUGE, HUGE - 1, HUGE / 1_000_000L + 1 }) {
            Waiter<String> take = start(() -> sp.in("in", budget));
            Waiter<String> read = start(() -> sp.rd("rd", budget));
            Waiter<String> tmpl = start(() -> sp.in(new ObjectTemplate("tmpl", "a"), budget));
            Waiter<Boolean> any = start(() -> sp.existAny(new String[] { "none", "any" }, budget));
            sp.out("nrd", "x");
            Waiter<String> absent = start(() -> sp.nrd("nrd", budget));

            for (Waiter<?> w : new Waiter<?>[] { take, read, tmpl, any, absent })
                w.awaitWaiting();
            Thread.sleep(50);
            for (Waiter<?> w : new Waiter<?>[] { take, read, tmpl, any, absent })
                assertFalse(w.result.isDone(), "budget " + budget + " must keep waiting");

            sp.out("in", "a");
            sp.out("rd", "a");
            sp.out("tmpl", "a");
            sp.out("any", "a");
            assertEquals("x", sp.inp("nrd"));

            assertEquals("a", take.get());
            assertEquals("a", read.get());
            assertEquals("a", tmpl.get());
            assertEquals(Boolean.TRUE, any.get());
            assertNull(absent.get());

            assertEquals("a", sp.inp("rd"));
            assertEquals("a", sp.inp("any"));
            assertTrue(sp.isEmpty());
        }
    }

    @Test
    public void positiveBudgetExpiresWithNull() {
        long start = System.nanoTime();
        assertNull(sp.in("k", 50L));
        assertNull(sp.rd(new ObjectTemplate("k", "a"), 50L));
        assertFalse(sp.existAny(new String[] { "k" }, 50L));
        long elapsed = elapsedMillis(start);
        assertTrue(elapsed >= 140L, "each call must wait for its budget, waited " + elapsed);
        assertTrue(sp.isEmpty());
    }

    // ---------- SPACE-004: absence and multi-key observations ----------

    @Test
    public void emptyKeyArraysReturnFalseImmediately() {
        String[] none = new String[0];
        long start = System.nanoTime();
        assertFalse(sp.existAny(none));
        assertFalse(sp.existAny(none, WAIT));
        assertFalse(sp.existAny(none, HUGE));
        assertTrue(elapsedMillis(start) < 1_000L, "empty key arrays must not wait");
    }

    @Test
    public void timedAbsenceReturnsTheLiveHeadOnExpiry() {
        sp.out("k", "a");
        sp.out("k", "b");
        assertEquals("a", sp.nrd("k", 50L));
        assertEquals(2, sp.size("k"));
    }

    // ---------- SPACE-005: templates ----------

    @Test
    public void blockingTemplateTakeObservesAMatchingAppend() throws Exception {
        sp.out("k", "A");
        Waiter<String> take = start(() -> sp.in(new ObjectTemplate("k", "B")));
        take.awaitWaiting();
        sp.out("k", "B");
        assertEquals("B", take.get());
        assertEquals("A", sp.inp("k"));
        assertNull(sp.inp("k"));
    }

    @Test
    public void timedTemplateTakeObservesAMatchingAppend() throws Exception {
        sp.out("k", "A");
        Waiter<String> take = start(() -> sp.in(new ObjectTemplate("k", "B"), WAIT));
        take.awaitWaiting();
        sp.out("k", "B");
        assertEquals("B", take.get());
        assertEquals("A", sp.inp("k"));
        assertNull(sp.inp("k"));
    }

    @Test
    public void blockingTemplateReadObservesAMatchingAppend() throws Exception {
        sp.out("k", "A");
        Waiter<String> read = start(() -> sp.rd(new ObjectTemplate("k", "B")));
        read.awaitWaiting();
        sp.out("k", "B");
        assertEquals("B", read.get());
        assertEquals("A", sp.inp("k"));
        assertEquals("B", sp.inp("k"));
        assertNull(sp.inp("k"));
    }

    @Test
    public void timedTemplateReadObservesAMatchingAppend() throws Exception {
        sp.out("k", "A");
        Waiter<String> read = start(() -> sp.rd(new ObjectTemplate("k", "B"), WAIT));
        read.awaitWaiting();
        sp.out("k", "B");
        assertEquals("B", read.get());
        assertEquals("A", sp.inp("k"));
        assertEquals("B", sp.inp("k"));
        assertNull(sp.inp("k"));
    }

    @Test
    public void templateTakeRemovesOnlyTheMatchAndKeepsOrder() {
        sp.out("k", "A");
        sp.out("k", "B");
        sp.out("k", "C");
        sp.out("k", "B");
        assertEquals("B", sp.rdp(new ObjectTemplate("k", "B")));
        assertEquals("B", sp.inp(new ObjectTemplate("k", "B")));
        assertNull(sp.inp(new ObjectTemplate("k", "Z")));
        assertEquals("A", sp.inp("k"));
        assertEquals("C", sp.inp("k"));
        assertEquals("B", sp.inp("k"));
        assertNull(sp.inp("k"));
    }

    // ---------- SPACE-006: interruption ----------

    @Test
    public void readsAndTakesReturnNullOnInterruption() throws Exception {
        sp.out("other", "A");
        Callable<String>[] calls = new Callable[] {
            () -> sp.in("k"),
            () -> sp.rd("k"),
            () -> sp.in("k", WAIT),
            () -> sp.rd("k", WAIT),
            () -> sp.in("k", HUGE),
            () -> sp.in(new ObjectTemplate("other", "B")),
            () -> sp.rd(new ObjectTemplate("other", "B")),
            () -> sp.in(new ObjectTemplate("other", "B"), WAIT),
            () -> sp.rd(new ObjectTemplate("other", "B"), WAIT)
        };
        for (int i = 0; i < calls.length; i++) {
            Waiter<String> w = start(calls[i]);
            w.awaitWaiting();
            w.thread.interrupt();
            assertNull(w.get(), "call " + i + " must return null when interrupted");
            assertTrue(w.interrupted.get(), "call " + i + " must leave the interrupt flag set");
        }
        assertEquals("A", sp.inp("other"), "an interrupted take must consume nothing");
        assertTrue(sp.isEmpty(), "interrupted waits must not leave empty entries behind");
    }

    @Test
    public void interruptedMultiKeyWaitReturnsFalse() throws Exception {
        Waiter<Boolean> w = start(() -> sp.existAny(new String[] { "a", "b" }, WAIT));
        w.awaitWaiting();
        long start = System.nanoTime();
        w.thread.interrupt();
        assertEquals(Boolean.FALSE, w.get());
        assertTrue(elapsedMillis(start) < 2_000L, "must return promptly");
        assertTrue(w.interrupted.get());
    }

    @Test
    public void interruptedAbsenceWaitsPreserveTheQueue() throws Exception {
        sp.out("k", "A");

        AtomicBoolean returned = new AtomicBoolean();
        Waiter<String> untimed = start(() -> { sp.nrd("k"); returned.set(true); return null; });
        untimed.awaitWaiting();
        untimed.thread.interrupt();
        assertNull(untimed.get());
        assertTrue(returned.get(), "untimed nrd must return normally");
        assertTrue(untimed.interrupted.get());

        Waiter<String> timed = start(() -> sp.nrd("k", WAIT));
        timed.awaitWaiting();
        timed.thread.interrupt();
        assertEquals("A", timed.get(), "timed nrd returns the observed live head");
        assertTrue(timed.interrupted.get());

        assertEquals("A", sp.inp("k"));
    }

    // ---------- SPACE-007: null arguments ----------

    @Test
    public void presenceRejectsNullAfterALiveKey() {
        sp.out("k", "A");
        String[] keys = { "k", null };
        assertThrows(NullPointerException.class, () -> sp.existAny(keys));
        assertThrows(NullPointerException.class, () -> sp.existAny(keys, 0L));
        assertThrows(NullPointerException.class, () -> sp.existAny(keys, WAIT));
        assertThrows(NullPointerException.class, () -> sp.existAny(null));
        assertThrows(NullPointerException.class, () -> sp.existAny(null, WAIT));
        assertEquals("A", sp.inp("k"));
        assertNull(sp.inp("k"));
    }

    @Test
    public void nullKeysAndValuesAreRejectedWithoutMutation() {
        sp.out("k", "A");
        sp.out("k", "B");
        assertThrows(NullPointerException.class, () -> sp.out(null, "x"));
        assertThrows(NullPointerException.class, () -> sp.out("k", null));
        assertThrows(NullPointerException.class, () -> sp.push("k", null, 100L));
        assertThrows(NullPointerException.class, () -> sp.put("k", null));
        assertThrows(NullPointerException.class, () -> sp.put("k", null, 100L));
        assertThrows(NullPointerException.class, () -> sp.rdp(null));
        assertThrows(NullPointerException.class, () -> sp.inp(null));
        assertThrows(NullPointerException.class, () -> sp.in(null, 0L));
        assertThrows(NullPointerException.class, () -> sp.rd(null, WAIT));
        assertThrows(NullPointerException.class, () -> sp.nrd(null, 0L));
        assertThrows(NullPointerException.class, () -> sp.inp(new ObjectTemplate(null, "A")));
        assertThrows(NullPointerException.class, () -> sp.rd(new ObjectTemplate(null, "A"), 0L));
        assertThrows(NullPointerException.class, () -> sp.in(new ObjectTemplate(null, "A"), WAIT));
        assertEquals("A", sp.inp("k"));
        assertEquals("B", sp.inp("k"));
        assertNull(sp.inp("k"));
    }

    // ---------- SPACE-008: close ----------

    @Test
    public void repeatedClosePreservesTheQueue() {
        sp.out("k", "A");
        sp.out("k", "B", WAIT);
        sp.close();
        sp.close();
        assertEquals(2, sp.size("k"));
        assertEquals("A", sp.inp("k"));
        assertEquals("B", sp.inp("k"));
        sp.out("k", "C");
        assertEquals("C", sp.inp("k"));
    }

    @Test
    public void waitingTakeReceivesAWriteAfterClose() throws Exception {
        Waiter<String> take = start(() -> sp.in("k"));
        take.awaitWaiting();
        sp.close();
        sp.out("k", "A");
        assertEquals("A", take.get());
    }

    @Test
    public void closeKeepsLeaseCleanupRunning() throws Exception {
        sp.close();
        assertFalse(sp.gcFutureForTest().isCancelled());
        sp.out("k", "A", 20L);
        Thread.sleep(60);
        sp.gc();
        assertTrue(sp.isEmpty(), "expired entries are still collected after close");
    }

    // ---------- maintenance ----------

    @Test
    public void unreachableSpaceIsReclaimedWithoutClose() throws Exception {
        LSpace<String, String> space = new LSpace<>();
        space.out("k", "v", WAIT);
        space.addListener("k", (key, value) -> { });
        ScheduledFuture<?> future = space.gcFutureForTest();
        WeakReference<LSpace<String, String>> ref = new WeakReference<>(space);
        assertFalse(future.isCancelled());
        space = null;

        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(20);
        while ((ref.get() != null || !future.isCancelled()) && System.nanoTime() < deadline) {
            System.gc();
            Thread.sleep(50);
        }
        assertNull(ref.get(), "the GC executor must not keep an unreachable LSpace alive");
        assertTrue(future.isCancelled(), "the periodic task of a reclaimed LSpace must be cancelled");
    }

    // ---------- helpers ----------

    private static long elapsedMillis(long startNanos) {
        return TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - startNanos);
    }

    private static <T> Waiter<T> start(Callable<T> call) {
        return new Waiter<>(call);
    }

    /** Runs a call on its own thread and records its result and final interrupt status. */
    private static final class Waiter<T> {
        final CompletableFuture<T> result = new CompletableFuture<>();
        final AtomicBoolean interrupted = new AtomicBoolean();
        final Thread thread;

        Waiter(Callable<T> call) {
            thread = new Thread(() -> {
                try {
                    T value = call.call();
                    interrupted.set(Thread.currentThread().isInterrupted());
                    result.complete(value);
                } catch (Throwable t) {
                    result.completeExceptionally(t);
                }
            }, "lspace-conformance-waiter");
            thread.setDaemon(true);
            thread.start();
        }

        void awaitWaiting() throws InterruptedException {
            long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
            while (thread.getState() != Thread.State.WAITING && thread.getState() != Thread.State.TIMED_WAITING) {
                assertFalse(result.isDone(), "call returned instead of waiting");
                assertTrue(System.nanoTime() < deadline, "thread did not start waiting");
                Thread.sleep(2);
            }
        }

        T get() throws Exception {
            return result.get(10, TimeUnit.SECONDS);
        }
    }
}
