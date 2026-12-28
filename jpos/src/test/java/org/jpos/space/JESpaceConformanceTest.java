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

import org.jpos.util.NameRegistrar;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.util.Set;
import java.util.concurrent.Callable;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Regression tests for the Space contract (SPACE-001 through SPACE-008) as it applies to JESpace.
 * Every test runs under a watchdog on a separate thread, so that a regression fails instead of
 * hanging the build even when the call under test does not respond to interruption.
 */
@SuppressWarnings("unchecked")
@Timeout(value = 60, unit = TimeUnit.SECONDS, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
public class JESpaceConformanceTest {
    private static final long WAIT = 5_000L;
    private static final long HUGE = Long.MAX_VALUE;
    private static final int ROUNDS = 100;

    @TempDir
    Path dir;
    private JESpace<String, Object> sp;

    @BeforeEach
    public void setUp() {
        sp = new JESpace<>("conformance", dir.resolve("owned").toString());
    }

    @AfterEach
    public void tearDown() {
        sp.close();
    }

    // ---------- SPACE-001: atomic take and replacement ----------

    @Test
    public void concurrentTakesDeliverTheValueOnce() throws Exception {
        for (int round = 0; round < ROUNDS; round++) {
            sp.out("k", "v" + round);
            CyclicBarrier barrier = new CyclicBarrier(2);
            Callable<Object> take = () -> {
                barrier.await(5, TimeUnit.SECONDS);
                return sp.inp("k");
            };
            Waiter<Object> a = start(take);
            Waiter<Object> b = start(take);
            Object ra = a.get();    // get() fails if the call threw
            Object rb = b.get();
            assertTrue(ra == null ^ rb == null, "round " + round + ": got " + ra + " and " + rb);
            assertEquals("v" + round, ra != null ? ra : rb);
            assertNull(sp.rdp("k"));
        }
    }

    @Test
    public void replacementIsAtomicForReaders() throws Exception {
        for (int round = 0; round < ROUNDS; round++) {
            final boolean leased = (round & 1) == 1;
            sp.out("k", "head");
            for (int i = 0; i < 5; i++)
                sp.out("k", "tail" + i);

            AtomicBoolean stop = new AtomicBoolean();
            Set<Object> seen = ConcurrentHashMap.newKeySet();
            CyclicBarrier barrier = new CyclicBarrier(2);
            Waiter<Object> reader = start(() -> {
                barrier.await(5, TimeUnit.SECONDS);
                while (!stop.get()) {
                    Object o = sp.rdp("k");
                    seen.add(o == null ? "<null>" : o);
                }
                return null;
            });
            barrier.await(5, TimeUnit.SECONDS);
            if (leased)
                sp.put("k", "replacement", HUGE);
            else
                sp.put("k", "replacement");
            seen.add(sp.rdp("k"));
            stop.set(true);
            reader.get();

            assertTrue(Set.of("head", "replacement").containsAll(seen), "round " + round + ": readers saw " + seen);
            assertEquals("replacement", sp.inp("k"));
            assertNull(sp.inp("k"), "the queue must hold the replacement only");
        }
    }

    @Test
    public void concurrentReplacementsLeaveOneEntry() throws Exception {
        for (int round = 0; round < ROUNDS; round++) {
            CyclicBarrier barrier = new CyclicBarrier(2);
            Waiter<Object> a = start(() -> { barrier.await(5, TimeUnit.SECONDS); sp.put("k", "a"); return null; });
            Waiter<Object> b = start(() -> { barrier.await(5, TimeUnit.SECONDS); sp.put("k", "b", HUGE); return null; });
            a.get();
            b.get();
            assertEquals(1, sp.size("k"), "round " + round);
            assertNotNull(sp.inp("k"));
            assertNull(sp.inp("k"));
        }
    }

    @Test
    public void concurrentProducersAndTakersLoseNothing() throws Exception {
        final int perProducer = 50;
        Set<Object> taken = ConcurrentHashMap.newKeySet();
        Waiter<Object>[] producers = new Waiter[2];
        Waiter<Object>[] takers = new Waiter[2];
        for (int p = 0; p < producers.length; p++) {
            final int id = p;
            producers[p] = start(() -> {
                for (int i = 0; i < perProducer; i++) {
                    if ((i & 1) == 0)
                        sp.out("k", id + ":" + i);
                    else
                        sp.push("k", id + ":" + i);
                }
                return null;
            });
        }
        for (int t = 0; t < takers.length; t++) {
            takers[t] = start(() -> {
                for (int i = 0; i < perProducer; i++) {
                    Object o = sp.in("k", 20_000L);
                    assertNotNull(o);
                    assertTrue(taken.add(o), "taken twice: " + o);
                }
                return null;
            });
        }
        for (Waiter<Object> w : producers)
            w.get(30);
        for (Waiter<Object> w : takers)
            w.get(30);
        assertEquals(2 * perProducer, taken.size());
        assertNull(sp.inp("k"));
    }

    // ---------- SPACE-002: producer lifetimes ----------

    @Test
    public void maximumLifetimesRemainReadable() {
        for (long lifetime : new long[] { HUGE, HUGE - 1, HUGE - System.currentTimeMillis(), HUGE / 2 }) {
            sp.out("out", "a", lifetime);
            sp.push("push", "a", lifetime);
            sp.put("put", "a", lifetime);
            sp.gc();
            assertEquals("a", sp.inp("out"), "out, lifetime " + lifetime);
            assertEquals("a", sp.inp("push"), "push, lifetime " + lifetime);
            assertEquals("a", sp.inp("put"), "put, lifetime " + lifetime);
        }
    }

    @Test
    public void gcRemovesExpiredEntriesHoweverTheyWereWritten() throws Exception {
        sp.out("out", "a", 50L);
        sp.push("push", "a", 50L);
        sp.put("put", "a", 50L);
        sp.out("kept", "a", HUGE);
        sp.push("kept", "b", HUGE);
        Thread.sleep(250L);
        sp.gc();    // nothing has read the expired entries, so only gc can have removed them
        assertEquals(Set.of("kept"), sp.getKeySet());
        assertEquals("b", sp.inp("kept"));
        assertEquals("a", sp.inp("kept"));
    }

    @Test
    public void gcRunsAlongsideTakes() throws Exception {
        AtomicBoolean stop = new AtomicBoolean();
        Waiter<Object> collector = start(() -> {
            while (!stop.get())
                sp.gc();
            return null;
        });
        try {
            for (int i = 0; i < ROUNDS; i++) {
                sp.out("k", "v" + i, 1L + (i % 3));     // some expire before they are taken
                sp.push("k", "w" + i, HUGE);
                assertEquals("w" + i, sp.inp("k"));
                sp.inp("k");
            }
        } finally {
            stop.set(true);
            collector.get();
        }
        Thread.sleep(20L);
        sp.gc();
        assertTrue(sp.getKeySet().isEmpty(), "left behind: " + sp.getKeySet());
    }

    @Test
    public void expirationKeepsTheFullLifetime() {
        long now = 1_800_000_000_000L;
        assertEquals(now + 1, JESpace.Ref.expiration(now, 1));
        assertEquals(HUGE - 1, JESpace.Ref.expiration(now, HUGE - now - 1));
        assertEquals(HUGE, JESpace.Ref.expiration(now, HUGE - now));
        // Beyond the last time the clock can show: leased, and live at every reading.
        assertEquals(HUGE, JESpace.Ref.expiration(now, HUGE - now + 1));
        assertEquals(HUGE, JESpace.Ref.expiration(now, HUGE));
        assertEquals(HUGE, JESpace.Ref.expiration(HUGE, 1));
    }

    @Test
    public void longLeaseEventuallyExpires() {
        // Ends about a million milliseconds before the last time the clock can show.
        long lifetime = HUGE - System.currentTimeMillis() - 1_000_000L;
        JESpace.Ref ref = new JESpace.Ref("k", "v", lifetime);
        long end = ref.getExpiration();
        assertTrue(ref.hasExpiration(), "the entry must be leased");
        assertTrue(end > HUGE - 2_000_000L && end < HUGE, "end=" + end);
        assertFalse(ref.isExpired(System.currentTimeMillis()));
        assertFalse(ref.isExpired(end));
        assertTrue(ref.isExpired(end + 1), "the lease must end, not be kept for ever");
    }

    @Test
    public void longestLeaseIsLeasedAndLiveAtEveryClockReading() {
        JESpace.Ref ref = new JESpace.Ref("k", "v", HUGE);
        assertTrue(ref.hasExpiration(), "a positive lifetime must not turn into an unleased entry");
        assertEquals(HUGE, ref.getExpiration());
        assertFalse(ref.isExpired(System.currentTimeMillis()));
        assertFalse(ref.isExpired(HUGE));
    }

    @Test
    public void nonPositiveLifetimesAreUnleased() {
        for (long lifetime : new long[] { 0L, -1L, Long.MIN_VALUE }) {
            JESpace.Ref ref = new JESpace.Ref("k", "v", lifetime);
            assertFalse(ref.hasExpiration());
            assertFalse(ref.isExpired(HUGE));
        }
    }

    // ---------- SPACE-003 and SPACE-004: wait budgets and multi-key checks ----------

    @Test
    public void nonPositiveBudgetsMakeOneImmediateScan() {
        sp.out("k", "A");
        String[] keys = { "missing", "k" };
        for (long budget : new long[] { 0L, -1L, Long.MIN_VALUE, Long.MIN_VALUE + 1 }) {
            long start = System.nanoTime();
            assertTrue(sp.existAny(keys, budget), "budget " + budget);
            assertFalse(sp.existAny(new String[] { "missing" }, budget), "budget " + budget);
            assertEquals("A", sp.rd("k", budget), "budget " + budget);
            assertNull(sp.in("missing", budget), "budget " + budget);
            assertEquals("A", sp.nrd("k", budget), "budget " + budget);
            assertTrue(elapsedMillis(start) < 2_000L, "budget " + budget + " must not wait");
        }
        assertEquals("A", sp.inp("k"), "the entry must be preserved");
    }

    @Test
    public void emptyKeyArrayReturnsFalseAtOnce() {
        sp.out("k", "A");
        long start = System.nanoTime();
        assertFalse(sp.existAny(new String[0]));
        assertFalse(sp.existAny(new String[0], WAIT));
        assertFalse(sp.existAny(new String[0], HUGE));
        assertTrue(elapsedMillis(start) < 2_000L, "must not wait");
    }

    @Test
    public void timedMultiKeyCheckSeesALaterWrite() throws Exception {
        Waiter<Boolean> w = start(() -> sp.existAny(new String[] { "a", "b" }, HUGE));
        w.awaitWaiting();
        sp.out("b", "B");
        assertTrue(w.get());
    }

    @Test
    public void positiveBudgetExpiresDespiteWakeUps() throws Exception {
        AtomicBoolean stop = new AtomicBoolean();
        Waiter<Object> noise = start(() -> {
            // every write wakes the waiter, which must keep to its original budget
            while (!stop.get()) {
                sp.out("other", "x");
                sp.inp("other");
            }
            return null;
        });
        try {
            long start = System.nanoTime();
            assertNull(sp.rd("k", 300L));
            long elapsed = elapsedMillis(start);
            assertTrue(elapsed >= 300L, "returned early, after " + elapsed + " ms");
            assertTrue(elapsed < 5_000L, "budget was extended to " + elapsed + " ms");

            start = System.nanoTime();
            assertFalse(sp.existAny(new String[] { "k" }, 300L));
            elapsed = elapsedMillis(start);
            assertTrue(elapsed >= 300L && elapsed < 5_000L, "existAny took " + elapsed + " ms");
        } finally {
            stop.set(true);
            noise.get();
        }
    }

    // ---------- SPACE-006: interruption ----------

    @Test
    public void readsAndTakesReturnNullOnInterruption() throws Exception {
        sp.out("other", "A");
        Callable<Object>[] calls = new Callable[] {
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
            Waiter<Object> w = start(calls[i]);
            w.awaitWaiting();
            w.thread.interrupt();
            assertNull(w.get(), "call " + i + " must return null when interrupted");
            assertTrue(w.interrupted.get(), "call " + i + " must leave the interrupt flag set");
        }
        assertEquals("A", sp.inp("other"), "an interrupted take must consume nothing");
        assertNull(sp.inp("other"));
    }

    @Test
    public void interruptedMultiKeyWaitReturnsFalse() throws Exception {
        Waiter<Boolean> w = start(() -> sp.existAny(new String[] { "a", "b" }, WAIT));
        w.awaitWaiting();
        w.thread.interrupt();
        assertFalse(w.get());
        assertTrue(w.interrupted.get());
    }

    @Test
    public void interruptedAbsenceWaitsPreserveTheQueue() throws Exception {
        sp.out("k", "A");
        sp.out("k", "B");

        Waiter<Object> untimed = start(() -> { sp.nrd("k"); return "returned"; });
        untimed.awaitWaiting();
        untimed.thread.interrupt();
        assertEquals("returned", untimed.get());
        assertTrue(untimed.interrupted.get());

        Waiter<Object> timed = start(() -> sp.nrd("k", WAIT));
        timed.awaitWaiting();
        timed.thread.interrupt();
        assertEquals("A", timed.get(), "a timed nrd returns the live head it observed");
        assertTrue(timed.interrupted.get());

        assertEquals("A", sp.inp("k"));
        assertEquals("B", sp.inp("k"));
        assertNull(sp.inp("k"));
    }

    @Test
    public void operationsWorkWithAPendingInterrupt() throws Exception {
        Waiter<Object> w = start(() -> {
            Thread.currentThread().interrupt();
            sp.out("k", "A");
            sp.push("k", "B");
            assertEquals("B", sp.rdp("k"));
            assertEquals("B", sp.inp("k"));
            sp.put("k", "C");
            assertNull(sp.rd("missing"), "a wait with a pending interrupt returns at once");
            return sp.inp("k");
        });
        assertEquals("C", w.get());
        assertTrue(w.interrupted.get(), "the pending interrupt must still be set");
        // the store must still be usable by other threads
        sp.out("k", "D");
        assertEquals("D", sp.inp("k"));
    }

    // ---------- SPACE-007: argument validation ----------

    @Test
    public void producersRejectNullsWithoutMutation() {
        sp.out("k", "A");
        sp.out("k", "B");

        assertThrows(NullPointerException.class, () -> sp.out(null, "x"));
        assertThrows(NullPointerException.class, () -> sp.out("k", null));
        assertThrows(NullPointerException.class, () -> sp.out(null, "x", WAIT));
        assertThrows(NullPointerException.class, () -> sp.out("k", null, WAIT));
        assertThrows(NullPointerException.class, () -> sp.push(null, "x"));
        assertThrows(NullPointerException.class, () -> sp.push("k", null));
        assertThrows(NullPointerException.class, () -> sp.push(null, "x", WAIT));
        assertThrows(NullPointerException.class, () -> sp.push("k", null, WAIT));
        assertThrows(NullPointerException.class, () -> sp.put(null, "x"));
        assertThrows(NullPointerException.class, () -> sp.put("k", null));
        assertThrows(NullPointerException.class, () -> sp.put(null, "x", WAIT));
        assertThrows(NullPointerException.class, () -> sp.put("k", null, WAIT));

        assertEquals("A", sp.inp("k"), "a rejected replacement must not drain the queue");
        assertEquals("B", sp.inp("k"));
        assertNull(sp.inp("k"));
    }

    @Test
    public void multiKeyChecksValidateTheWholeArray() {
        sp.out("k", "A");
        String[][] invalid = { { "k", null }, { null, "k" } };
        long start = System.nanoTime();
        for (String[] keys : invalid) {
            assertThrows(NullPointerException.class, () -> sp.existAny(keys));
            assertThrows(NullPointerException.class, () -> sp.existAny(keys, WAIT));
            assertThrows(NullPointerException.class, () -> sp.existAny(keys, 0L));
        }
        assertThrows(NullPointerException.class, () -> sp.existAny(null));
        assertThrows(NullPointerException.class, () -> sp.existAny(null, WAIT));
        assertTrue(elapsedMillis(start) < 2_000L, "must not wait");
        assertEquals("A", sp.inp("k"), "the live entry must remain available");
    }

    // ---------- SPACE-008: close and ownership ----------

    @Test
    public void closingABorrowedSpaceIsANoOp() throws Exception {
        String name = "shared-" + System.nanoTime();
        String uri = "je:" + name + ":" + dir.resolve("shared");
        try {
            Space<String, Object> first = SpaceFactory.getSpace(uri);
            Space<String, Object> second = SpaceFactory.getSpace(uri);
            assertSame(first, second);
            assertTrue(first instanceof JESpace);

            first.out("k", "A");
            Waiter<Object> waiter = start(() -> second.in("later", HUGE));
            waiter.awaitWaiting();

            ((JESpace<String, Object>) first).close();
            ((JESpace<String, Object>) first).close();

            assertEquals("A", second.inp("k"));
            second.out("k", "B");
            assertEquals("B", SpaceFactory.getSpace(uri).inp("k"));
            assertSame(first, JESpace.getSpace(name, dir.resolve("shared").toString()));

            first.out("later", "C");
            assertEquals("C", waiter.get(), "a waiter must survive a borrowed close");
        } finally {
            NameRegistrar.unregister(uri);
            JESpace.releaseForTest(name);
        }
    }

    @Test
    public void ownerCloseReleasesTheStore() {
        String path = dir.resolve("handover").toString();
        JESpace<String, Object> owner = new JESpace<>("handover", path);
        owner.out("k", "A");
        owner.close();

        JESpace<String, Object> next = new JESpace<>("handover", path);
        try {
            assertEquals("A", next.inp("k"), "entries written by the previous owner must be readable");
        } finally {
            next.close();
        }
    }

    // ---------- helpers ----------

    private static long elapsedMillis(long startNanos) {
        return TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - startNanos);
    }

    private static <T> Waiter<T> start(Callable<T> call) {
        return new Waiter<>(call);
    }

    /** Runs a call on its own thread and records the thread's interrupt flag as the call returns. */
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
            }, "jespace-conformance-waiter");
            thread.setDaemon(true);
            thread.start();
        }

        /** Returns once the thread has been seen parked on several checks in a row. */
        void awaitWaiting() throws InterruptedException {
            long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
            int parked = 0;
            while (parked < 10) {
                Thread.State state = thread.getState();
                parked = state == Thread.State.WAITING || state == Thread.State.TIMED_WAITING ? parked + 1 : 0;
                assertFalse(result.isDone(), "call returned instead of waiting");
                assertTrue(System.nanoTime() < deadline, "thread did not start waiting");
                Thread.sleep(5);
            }
        }

        T get() throws Exception {
            return get(10);
        }

        T get(int seconds) throws Exception {
            return result.get(seconds, TimeUnit.SECONDS);
        }
    }
}
