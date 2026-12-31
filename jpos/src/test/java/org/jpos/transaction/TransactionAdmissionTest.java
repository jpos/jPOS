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

package org.jpos.transaction;

import org.jpos.q2.Q2;
import org.jpos.space.Space;
import org.jpos.space.SpaceFactory;
import org.jpos.util.NameRegistrar;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.io.Serializable;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

import static org.jpos.transaction.TransactionConstants.*;
import static org.junit.jupiter.api.Assertions.*;

/**
 * Admission of transactions when every session of a manager is busy: the next one waits, is
 * started when a session is given back, in the order it was queued, and never beyond the limit.
 *
 * Transactions are held and released with latches. Where a test has to show that something
 * does <em>not</em> happen, it waits {@link #QUIET} first; no test depends on how fast a
 * transaction is admitted.
 */
@Timeout(value = 120, unit = TimeUnit.SECONDS, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
public class TransactionAdmissionTest {
    private static final String SPACE = "lspace:transaction-admission-test";
    private static final long QUIET = 400L;
    private static final long PATIENCE = 20000L;
    private static final Map<String, Txn> TXNS = new ConcurrentHashMap<>();
    private static final AtomicInteger SEQ = new AtomicInteger();

    private static Q2 q2;
    private static Space<String, Context> sp;

    private String manager;
    private final List<String> order = Collections.synchronizedList(new ArrayList<>());
    private final AtomicInteger running = new AtomicInteger();
    private final AtomicInteger highWater = new AtomicInteger();

    public TransactionAdmissionTest() {
        // each test has a manager of its own, so that one left busy cannot disturb the next
        manager = "ta-" + SEQ.incrementAndGet();
    }

    @BeforeAll
    public static void setUp(@TempDir Path deployDir) throws IOException {
        sp = SpaceFactory.getSpace(SPACE);
        for (int i = 1; i <= 10; i++)
            deploy(deployDir, "ta-" + i, TransactionManager.class, 2);
        deploy(deployDir, "ta-single", TransactionManager.class, 1);
        deploy(deployDir, "ta-probed", ProbedManager.class, 1);
        q2 = new Q2(deployDir.toString());
        q2.start();
        assertTrue(q2.ready(20000L));
    }

    @AfterAll
    public static void tearDown() {
        TXNS.values().forEach(Txn::releaseAll);
        q2.shutdown(true);
    }

    @Test
    public void thirdTransactionWaitsAndStartsWhenOneSessionIsReleased() throws Exception {
        Txn a = queue("a"), b = queue("b");
        a.awaitPrepare();
        b.awaitPrepare();
        Txn c = queue("c");

        assertFalse(c.prepareEntered.await(QUIET, TimeUnit.MILLISECONDS), "c started beyond the limit");
        assertEquals(2, tm().getActiveSessions());

        a.release.countDown();
        c.awaitPrepare();                        // b is still holding its session
        assertEquals(1, b.finished.getCount());
        assertEquals("c", snapshot().get(2));

        b.release.countDown();
        c.release.countDown();
        awaitIdle();
        assertEquals(2, highWater.get());
    }

    @Test
    public void queuedTransactionsAreAdmittedInOrderAndWithinTheLimit() throws Exception {
        Txn a = queue("a"), b = queue("b");
        a.awaitPrepare();
        b.awaitPrepare();
        List<Txn> queued = new ArrayList<>();
        for (int i = 0; i < 6; i++)
            queued.add(queue("q" + i));

        // sessions are given back one at a time; each lets exactly the next one in
        List<Txn> holders = new ArrayList<>(List.of(a, b));
        for (Txn next : queued) {
            holders.remove(0).release.countDown();
            next.awaitPrepare();
            holders.add(next);
        }
        holders.forEach(t -> t.release.countDown());
        awaitIdle();

        // a and b start side by side; from there on one transaction is admitted at a time
        List<String> started = snapshot();
        assertEquals(List.of("a", "b"), started.subList(0, 2).stream().sorted().toList());
        assertEquals(List.of("q0", "q1", "q2", "q3", "q4", "q5"), started.subList(2, started.size()));
        assertEquals(2, highWater.get());
    }

    @Test
    public void sessionIsKeptThroughPauseAndCommit() throws Exception {
        Txn a = queue("a", "pause"), b = queue("b");
        a.holdCommit();
        a.awaitPrepare();
        b.awaitPrepare();
        a.release.countDown();
        assertTrue(a.paused.await(PATIENCE, TimeUnit.MILLISECONDS), "a did not pause");
        Txn c = queue("c");

        // a is paused: it is not running, but its session is still its own
        assertFalse(c.prepareEntered.await(QUIET, TimeUnit.MILLISECONDS), "c took the session of a paused transaction");
        assertEquals(2, tm().getActiveSessions());

        a.ctx.resume(PREPARED);
        assertTrue(a.commitEntered.await(PATIENCE, TimeUnit.MILLISECONDS), "a did not reach commit");
        assertFalse(c.prepareEntered.await(QUIET, TimeUnit.MILLISECONDS), "c took the session of a committing transaction");

        a.commitRelease.countDown();
        c.awaitPrepare();
        assertEquals(1, b.finished.getCount());

        b.release.countDown();
        c.release.countDown();
        awaitIdle();
        assertEquals(2, highWater.get());
    }

    @Test
    public void sessionIsGivenBackWhenParticipantsThrow() throws Exception {
        Txn a = queue("a", "throw"), b = queue("b", "throw-everywhere");
        a.awaitPrepare();
        b.awaitPrepare();
        Txn c = queue("c"), d = queue("d");
        assertFalse(c.prepareEntered.await(QUIET, TimeUnit.MILLISECONDS));

        a.release.countDown();                   // a throws in prepare, and c takes its session
        c.awaitPrepare();
        b.release.countDown();                   // b throws in prepare and again in abort
        d.awaitPrepare();

        c.release.countDown();
        d.release.countDown();
        awaitIdle();
        assertEquals(2, highWater.get());
    }

    @Test
    public void limitIsCrossedManyTimes() throws Exception {
        for (int round = 0; round < 100; round++) {
            Txn a = queue("a" + round), b = queue("b" + round);
            a.awaitPrepare();
            b.awaitPrepare();
            Txn c = queue("c" + round);
            // alternate which holder goes first, and let some rounds drain completely
            (round % 2 == 0 ? a : b).release.countDown();
            c.awaitPrepare();
            (round % 2 == 0 ? b : a).release.countDown();
            c.release.countDown();
            if (round % 3 == 0)
                awaitIdle();
        }
        awaitIdle();
        assertEquals(300, order.size());
        assertEquals(2, highWater.get());
    }

    @Test
    public void burstAboveTheLimitIsProcessedCompletely() throws Exception {
        List<Txn> all = new ArrayList<>();
        for (int i = 0; i < 200; i++) {
            Txn t = queue("t" + i);
            t.release.countDown();               // nobody is held: sessions are taken and given back freely
            all.add(t);
        }
        for (Txn t : all)
            assertTrue(t.finished.await(PATIENCE, TimeUnit.MILLISECONDS), t.key + " did not finish");
        awaitIdle();
        assertTrue(highWater.get() <= 2, "high water " + highWater.get());
        // two run at a time, so the order in which they record their start says nothing here
        List<String> started = snapshot();
        assertEquals(200, started.size());
        assertEquals(200, started.stream().distinct().count());
    }

    @Test
    public void stopAndRestartWhileTheDispatcherWaits() throws Exception {
        TransactionManager tm = tm();
        Txn a = queue("a"), b = queue("b");
        a.awaitPrepare();
        b.awaitPrepare();
        Txn c = queue("c");
        awaitDispatcher(true);
        Thread.sleep(QUIET);                     // let it settle into its long wait

        tm.stop();
        awaitDispatcher(false);                  // it saw the stop, well before its wait would end
        assertEquals(1, c.prepareEntered.getCount(), "c started while stopping");

        // both sessions are still busy when the manager comes back
        tm.start();
        assertFalse(c.prepareEntered.await(QUIET, TimeUnit.MILLISECONDS), "c started beyond the limit after restart");
        a.release.countDown();
        c.awaitPrepare();
        b.release.countDown();
        c.release.countDown();
        awaitIdle();
        assertEquals(2, highWater.get());
    }

    @Test
    public void idleStopAndStartKeepsTheLimit() throws Exception {
        manager = "ta-single";
        TransactionManager tm = tm();
        Thread.sleep(QUIET);                     // idle: its dispatcher is reading the queue

        tm.stop();
        tm.start();                              // at once, while that read is still going on

        Txn a = queue("a");
        a.awaitPrepare();
        Txn b = queue("b");
        assertFalse(b.prepareEntered.await(QUIET, TimeUnit.MILLISECONDS), "b started beyond the limit");
        assertEquals(1, tm.getActiveSessions());

        a.release.countDown();
        b.awaitPrepare();
        b.release.countDown();
        awaitIdle();
        assertEquals(1, highWater.get());
    }

    @Test
    public void stopRequestedJustBeforeTheDispatcherWaitsIsNotMissed() throws Exception {
        manager = "ta-probed";
        ProbedManager tm = (ProbedManager) tm();
        Txn a = queue("a");
        a.awaitPrepare();
        Txn b = queue("b");
        awaitDispatcher(true);
        Thread.sleep(QUIET);                     // let it settle into its long wait

        // wake the dispatcher with the session still busy and hold it right after it has
        // found the manager running, before it waits again
        tm.reached = new CountDownLatch(1);
        tm.proceed = new CountDownLatch(1);
        tm.armed.set(true);
        tm.signalCapacity();
        assertTrue(tm.reached.await(PATIENCE, TimeUnit.MILLISECONDS), "dispatcher did not check again");

        Thread stopper = new Thread(tm::stop);
        stopper.start();
        while (tm.reallyRunning())
            Thread.sleep(5);
        stopper.join(QUIET);                     // the stop has been requested, and signalled if it could be
        tm.proceed.countDown();

        awaitDispatcher(false);                  // within seconds, not at the end of a long wait
        stopper.join(PATIENCE);
        assertFalse(stopper.isAlive());
        assertEquals(1, b.prepareEntered.getCount(), "b started while stopping");

        tm.start();                              // b is still in the queue
        a.release.countDown();
        b.awaitPrepare();
        b.release.countDown();
        awaitIdle();
        assertEquals(1, highWater.get());
    }

    // ---------- harness ----------

    private TransactionManager tm() throws NameRegistrar.NotFoundException {
        return NameRegistrar.get(manager);
    }

    private Txn queue(String key) {
        return queue(key, "hold");
    }

    private Txn queue(String key, String mode) {
        Txn t = new Txn(key, mode, this);
        TXNS.put(manager + "/" + key, t);
        t.ctx.put("TXN", manager + "/" + key);
        sp.out(manager, t.ctx);
        return t;
    }

    private List<String> snapshot() {
        synchronized (order) {
            return new ArrayList<>(order);
        }
    }

    private void awaitIdle() throws Exception {
        long deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(PATIENCE);
        while (tm().getActiveSessions() != 0 || running.get() != 0) {
            assertTrue(System.nanoTime() < deadline,
              "sessions not given back: active=" + tm().getActiveSessions() + " running=" + running.get());
            Thread.sleep(5);
        }
    }

    /** Waits until a thread is (or no thread is) waiting for a free session. */
    private static void awaitDispatcher(boolean waiting) throws InterruptedException {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
        while (dispatcherWaiting() != waiting) {
            assertTrue(System.nanoTime() < deadline, "dispatcher waiting=" + !waiting + " after 5s");
            Thread.sleep(5);
        }
    }

    private static boolean dispatcherWaiting() {
        for (StackTraceElement[] stack : Thread.getAllStackTraces().values())
            for (StackTraceElement frame : stack)
                if (TransactionManager.class.getName().equals(frame.getClassName())
                  && "awaitCapacity".equals(frame.getMethodName()))
                    return true;
        return false;
    }

    private static void deploy(Path deployDir, String name, Class<?> c, int sessions) throws IOException {
        Files.writeString(deployDir.resolve("10_" + name + ".xml"),
            "<" + name + " class='" + c.getName() + "'>\n"
          + " <property name='queue' value='" + name + "' />\n"
          + " <property name='space' value='" + SPACE + "' />\n"
          + " <property name='sessions' value='" + sessions + "' />\n"
          + " <property name='max-sessions' value='" + sessions + "' />\n"
          + " <participant class='" + Holder.class.getName() + "' />\n"
          + "</" + name + ">\n");
    }

    /** Can hold its dispatcher right after a check of running() made while waiting for a session. */
    public static class ProbedManager extends TransactionManager {
        final AtomicBoolean armed = new AtomicBoolean();
        volatile CountDownLatch reached = new CountDownLatch(1);
        volatile CountDownLatch proceed = new CountDownLatch(0);

        @Override
        public boolean running() {
            boolean r = super.running();
            if (armed.get() && waitingForCapacity() && armed.compareAndSet(true, false)) {
                reached.countDown();
                try {
                    proceed.await(60, TimeUnit.SECONDS);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                }
            }
            return r;
        }

        boolean reallyRunning() {
            return super.running();
        }

        private static boolean waitingForCapacity() {
            return StackWalker.getInstance().walk(
              frames -> frames.anyMatch(f -> "awaitCapacity".equals(f.getMethodName())));
        }
    }

    /** One transaction of a test, with the latches that hold it and tell where it is. */
    static class Txn {
        final String key;
        final String mode;
        final TransactionAdmissionTest test;
        final SignallingContext ctx = new SignallingContext(this);
        final CountDownLatch prepareEntered = new CountDownLatch(1);
        final CountDownLatch release = new CountDownLatch(1);
        final CountDownLatch paused = new CountDownLatch(1);
        final CountDownLatch commitEntered = new CountDownLatch(1);
        volatile CountDownLatch commitRelease = new CountDownLatch(0);
        final CountDownLatch finished = new CountDownLatch(1);

        Txn(String key, String mode, TransactionAdmissionTest test) {
            this.key = key;
            this.mode = mode;
            this.test = test;
        }

        void holdCommit() {
            commitRelease = new CountDownLatch(1);
        }

        void awaitPrepare() throws InterruptedException {
            assertTrue(prepareEntered.await(PATIENCE, TimeUnit.MILLISECONDS), key + " was not started");
        }

        void releaseAll() {
            release.countDown();
            commitRelease.countDown();
            ctx.resume(PREPARED);
        }
    }

    /** Tells the test when the transaction manager has paused the transaction. */
    static class SignallingContext extends Context {
        private final transient Txn txn;

        SignallingContext(Txn txn) {
            this.txn = txn;
        }

        @Override
        public Future<Integer> pause() {
            Future<Integer> f = super.pause();
            txn.paused.countDown();
            return f;
        }
    }

    /** Holds its transaction in prepare, and in commit if asked to, until the test lets go. */
    public static class Holder implements TransactionParticipant {
        @Override
        public int prepare(long id, Serializable context) {
            Txn t = txn(context);
            t.test.order.add(t.key);
            int now = t.test.running.incrementAndGet();
            t.test.highWater.accumulateAndGet(now, Math::max);
            t.prepareEntered.countDown();
            await(t.release);
            if (t.mode.startsWith("throw"))
                throw new IllegalStateException("prepare " + t.key);
            return "pause".equals(t.mode) ? PREPARED | PAUSE : PREPARED;
        }

        @Override
        public void commit(long id, Serializable context) {
            Txn t = txn(context);
            t.commitEntered.countDown();
            await(t.commitRelease);
            done(t);
        }

        @Override
        public void abort(long id, Serializable context) {
            Txn t = txn(context);
            done(t);
            if ("throw-everywhere".equals(t.mode))
                throw new IllegalStateException("abort " + t.key);
        }

        private static void done(Txn t) {
            t.test.running.decrementAndGet();
            t.finished.countDown();
        }

        private static Txn txn(Serializable context) {
            return TXNS.get(((Context) context).getString("TXN"));
        }

        private static void await(CountDownLatch latch) {
            try {
                if (!latch.await(60, TimeUnit.SECONDS))
                    throw new IllegalStateException("held for too long");
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        }
    }
}
