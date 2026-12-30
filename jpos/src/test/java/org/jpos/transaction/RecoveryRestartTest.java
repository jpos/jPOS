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
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.io.Serializable;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;

import static org.jpos.transaction.TransactionConstants.*;
import static org.junit.jupiter.api.Assertions.*;

/**
 * Replay of in-flight transactions when a TransactionManager starts over a store left behind
 * by a JVM that stopped in the middle of them.
 *
 * Each step runs in a JVM of its own ({@link #main}), over the same file-backed JDBMSpace:
 * a writer queues transactions, lets them reach a given point and halts without any shutdown;
 * then a second JVM starts a manager with the same name and configuration, and records every
 * callback its participant receives.
 */
@Timeout(value = 180, unit = TimeUnit.SECONDS, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
public class RecoveryRestartTest {
    private static final String SPACE = "lspace:recovery-restart-test";
    private static final String QUEUE = "recovery-restart";
    /** Ids are reserved, and the tail is stored, this many at a time. */
    private static final long BLOCK = TransactionManager.ID_BLOCK;

    @Test
    public void transactionStoppedInPrepareIsAbortedOnRestart(@TempDir Path dir) throws Exception {
        jvm(dir, "write", "prepare");
        assertEquals(List.of(
            "recover:42:commit=false:DATA=saved-0:TRANSIENT=null",
            "abort:42:ACTIVATED=true:DATA=saved-0"
        ), jvm(dir, "restart"));
    }

    @Test
    public void transactionStoppedInCommitIsCommittedOnRestart(@TempDir Path dir) throws Exception {
        jvm(dir, "write", "commit");
        assertEquals(List.of(
            "recover:42:commit=true:DATA=saved-0:TRANSIENT=null",
            "commit:42:ACTIVATED=true:DATA=saved-0"
        ), jvm(dir, "restart"));
    }

    @Test
    public void everyUnfinishedTransactionIsReplayedAndIdsAreNotReused(@TempDir Path dir) throws Exception {
        // 42 stops in prepare, 43 completes while 42 is still unfinished, 44 stops in commit
        jvm(dir, "write", "prepare", "none", "commit");
        // the restarted manager replays 42 and 44, then takes a new transaction, whose id is
        // past the block of ids the writer had reserved
        assertEquals(List.of(
            "recover:42:commit=false:DATA=saved-0:TRANSIENT=null",
            "abort:42:ACTIVATED=true:DATA=saved-0",
            "recover:44:commit=true:DATA=saved-2:TRANSIENT=null",
            "commit:44:ACTIVATED=true:DATA=saved-2",
            "prepare:" + (42 + BLOCK) + ":DATA=saved-0:TRANSIENT=live",
            "commit:" + (42 + BLOCK) + ":ACTIVATED=null:DATA=saved-0"
        ), jvm(dir, "restart", "none"));
        // nothing is left to replay on the next start
        assertEquals(List.of(
            "prepare:" + (42 + 2 * BLOCK) + ":DATA=saved-0:TRANSIENT=live",
            "commit:" + (42 + 2 * BLOCK) + ":ACTIVATED=null:DATA=saved-0"
        ), jvm(dir, "restart", "none"));
    }

    // ---------- stores written before the manager kept its bounds ----------

    @Test
    public void legacyCheckpointStoppedInPrepareIsAbortedAndItsIdIsNotReused(@TempDir Path dir) throws Exception {
        jvm(dir, "write", "prepare", "legacy");
        assertEquals(List.of(
            "recover:42:commit=false:DATA=saved-0:TRANSIENT=null",
            "abort:42:ACTIVATED=true:DATA=saved-0",
            "prepare:43:DATA=saved-0:TRANSIENT=live",
            "commit:43:ACTIVATED=null:DATA=saved-0",
            "bounds:head=" + (43 + BLOCK) + ":tail=43"
        ), jvm(dir, "restart", "none", "bounds"));
    }

    @Test
    public void legacyCheckpointStoppedInCommitIsCommittedAndItsIdIsNotReused(@TempDir Path dir) throws Exception {
        jvm(dir, "write", "commit", "legacy");
        assertEquals(List.of(
            "recover:42:commit=true:DATA=saved-0:TRANSIENT=null",
            "commit:42:ACTIVATED=true:DATA=saved-0",
            "prepare:43:DATA=saved-0:TRANSIENT=live",
            "commit:43:ACTIVATED=null:DATA=saved-0",
            "bounds:head=" + (43 + BLOCK) + ":tail=43"
        ), jvm(dir, "restart", "none", "bounds"));
    }

    @Test
    public void legacyStoreWithSeveralUnfinishedTransactions(@TempDir Path dir) throws Exception {
        // 42 stops in prepare, 43 completes while 42 is unfinished, 44 stops in commit
        jvm(dir, "write", "prepare", "none", "commit", "legacy");
        assertEquals(List.of(
            "recover:42:commit=false:DATA=saved-0:TRANSIENT=null",
            "abort:42:ACTIVATED=true:DATA=saved-0",
            "recover:44:commit=true:DATA=saved-2:TRANSIENT=null",
            "commit:44:ACTIVATED=true:DATA=saved-2",
            "prepare:45:DATA=saved-0:TRANSIENT=live",
            "commit:45:ACTIVATED=null:DATA=saved-0",
            "bounds:head=" + (45 + BLOCK) + ":tail=45"
        ), jvm(dir, "restart", "none", "bounds"));
    }

    @Test
    public void boundsStoredWithoutCheckingTheRecordsAreReconciled(@TempDir Path dir) throws Exception {
        // what is left after a version that stored head = tail = initial-tail over a legacy store
        jvm(dir, "write", "prepare", "none", "commit", "unchecked");
        assertEquals(List.of(
            "recover:42:commit=false:DATA=saved-0:TRANSIENT=null",
            "abort:42:ACTIVATED=true:DATA=saved-0",
            "recover:44:commit=true:DATA=saved-2:TRANSIENT=null",
            "commit:44:ACTIVATED=true:DATA=saved-2",
            "prepare:45:DATA=saved-0:TRANSIENT=live",
            "commit:45:ACTIVATED=null:DATA=saved-0",
            "bounds:head=" + (45 + BLOCK) + ":tail=45"
        ), jvm(dir, "restart", "none", "bounds"));
        // the reconciled bounds are relied upon afterwards
        assertEquals(List.of(
            "prepare:" + (45 + BLOCK) + ":DATA=saved-0:TRANSIENT=live",
            "commit:" + (45 + BLOCK) + ":ACTIVATED=null:DATA=saved-0"
        ), jvm(dir, "restart", "none"));
    }

    @Test
    public void keyThatOnlyContainsARecordNameIsNotTakenForARecord(@TempDir Path dir) throws Exception {
        jvm(dir, "write", "prepare", "decoy", "legacy");
        assertEquals(List.of(
            "recover:42:commit=false:DATA=saved-0:TRANSIENT=null",
            "abort:42:ACTIVATED=true:DATA=saved-0",
            "prepare:43:DATA=saved-0:TRANSIENT=live",
            "commit:43:ACTIVATED=null:DATA=saved-0",
            "bounds:head=" + (43 + BLOCK) + ":tail=43"
        ), jvm(dir, "restart", "none", "bounds"));
    }

    @Test
    public void newStoreStartsAtTheInitialTail(@TempDir Path dir) throws Exception {
        assertEquals(List.of(
            "prepare:42:DATA=saved-0:TRANSIENT=live",
            "commit:42:ACTIVATED=null:DATA=saved-0",
            "bounds:head=" + (42 + BLOCK) + ":tail=42"
        ), jvm(dir, "start", "none", "bounds"));
    }

    // ---------- parent side ----------

    private static int runs;

    /** Runs {@link #main} in a JVM of its own and returns the callbacks it recorded. */
    private static synchronized List<String> jvm(Path dir, String step, String... holds) throws Exception {
        Path trace = dir.resolve("trace-" + ++runs + ".txt");
        Path log = dir.resolve("jvm-" + runs + ".log");
        Files.createFile(trace);
        List<String> command = new ArrayList<>(List.of(
            Path.of(System.getProperty("java.home"), "bin", "java").toString(),
            "-cp", System.getProperty("java.class.path"),
            RecoveryRestartTest.class.getName(), dir.toString(), trace.toString()));
        command.addAll(List.of(holds));
        Process process = new ProcessBuilder(command)
            .redirectErrorStream(true)
            .redirectOutput(log.toFile())
            .start();
        try {
            assertTrue(process.waitFor(90, TimeUnit.SECONDS), () -> step + " did not finish\n" + read(log));
            assertEquals(0, process.exitValue(), () -> step + " failed\n" + read(log));
        } finally {
            process.destroyForcibly();
        }
        return Files.readAllLines(trace);
    }

    private static String read(Path file) {
        try {
            return Files.readString(file);
        } catch (IOException e) {
            return e.toString();
        }
    }

    // ---------- child side ----------

    private static final BlockingQueue<String> REACHED = new LinkedBlockingQueue<>();
    private static Path trace;

    /**
     * Starts a Q2 with the manager, which replays whatever the store holds, then queues one
     * transaction for each remaining argument and waits until it gets where the argument says:
     * held inside {@code prepare}, held inside {@code commit}, or {@code none} for completed.
     * Finally halts the JVM, with no shutdown of any kind.
     * <p>
     * Two arguments queue nothing: {@code bounds} records the head (the end of the reserved block
     * of ids) and the tail (as of the last time it was stored) found in the store,
     * and {@code legacy} removes them, which leaves the store as a version that did not keep
     * them would have written it (state, context and group records are laid out the same).
     * {@code unchecked} sets both to the initial tail and removes the marker that says they
     * were checked against the records, and {@code decoy} adds an unrelated key that has the
     * name of a record in the middle.
     * </p>
     *
     * @param args store directory, trace file, then prepare, commit, none, bounds, legacy,
     *             unchecked or decoy
     */
    public static void main(String[] args) throws Exception {
        Path dir = Path.of(args[0]);
        trace = Path.of(args[1]);
        Path deploy = dir.resolve("deploy");
        Files.createDirectories(deploy);
        Files.writeString(deploy.resolve("10_" + QUEUE + ".xml"),
            "<" + QUEUE + " class='org.jpos.transaction.TransactionManager'>\n"
          + " <property name='queue' value='" + QUEUE + "' />\n"
          + " <property name='space' value='" + SPACE + "' />\n"
          + " <property name='persistent-space' value='jdbm:" + QUEUE + ":" + dir.resolve("store") + "' />\n"
          + " <property name='recover' value='true' />\n"
          + " <property name='initial-tail' value='42' />\n"
          + " <property name='sessions' value='3' />\n"
          + " <participant class='" + Recorder.class.getName() + "' />\n"
          + "</" + QUEUE + ">\n");
        Q2 q2 = new Q2(deploy.toString());
        q2.start();
        if (!q2.ready(30000L))
            Runtime.getRuntime().halt(2);
        Space<String, Context> sp = SpaceFactory.getSpace(SPACE);
        Space<String, Object> psp = SpaceFactory.getSpace("jdbm:" + QUEUE + ":" + dir.resolve("store"));
        int queued = 0;
        for (int i = 2; i < args.length; i++) {
            if (args[i].equals("bounds")) {
                Recorder.record("bounds:head=" + psp.rdp(QUEUE + "." + TransactionManager.HEAD)
                  + ":tail=" + psp.rdp(QUEUE + "." + TransactionManager.TAIL));
                continue;
            }
            if (args[i].equals("legacy")) {
                psp.inp(QUEUE + "." + TransactionManager.HEAD);
                psp.inp(QUEUE + "." + TransactionManager.TAIL);
                psp.inp(QUEUE + "." + TransactionManager.BOUNDS);
                continue;
            }
            if (args[i].equals("unchecked")) {
                psp.put(QUEUE + "." + TransactionManager.HEAD, 42L);
                psp.put(QUEUE + "." + TransactionManager.TAIL, 42L);
                psp.inp(QUEUE + "." + TransactionManager.BOUNDS);
                continue;
            }
            if (args[i].equals("decoy")) {
                psp.out("audit " + QUEUE + "." + TransactionManager.STATE + "1042 note", "not a record");
                continue;
            }
            Context ctx = new Context();
            ctx.put("DATA", "saved-" + queued++, true);
            ctx.put("TRANSIENT", "live");
            ctx.put("HOLD", args[i]);
            sp.out(QUEUE, ctx);
            String reached = REACHED.poll(30, TimeUnit.SECONDS);
            if (reached == null || !reached.startsWith(args[i] + ":"))
                Runtime.getRuntime().halt(3);
            if (args[i].equals("none") && !completed(dir, reached.substring(5)))
                Runtime.getRuntime().halt(5);
        }
        Runtime.getRuntime().halt(0);
    }

    /** Waits until the manager is done with a transaction whose participant has been committed. */
    private static boolean completed(Path dir, String id) throws InterruptedException {
        Space<String, Object> psp = SpaceFactory.getSpace("jdbm:" + QUEUE + ":" + dir.resolve("store"));
        String stateKey = QUEUE + "." + TransactionManager.STATE + id;
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(30);
        while (System.nanoTime() < deadline) {
            Object state = psp.rdp(stateKey);
            if (state == null || TransactionManager.DONE.equals(state))
                return true;
            Thread.sleep(10);
        }
        return false;
    }

    /** Joins every transaction, records its callbacks and holds where the context says. */
    public static class Recorder implements TransactionParticipant, ContextRecovery {
        @Override
        public int prepare(long id, Serializable context) {
            Context ctx = (Context) context;
            record("prepare:" + id + ":DATA=" + ctx.get("DATA") + ":TRANSIENT=" + ctx.get("TRANSIENT"));
            hold(id, ctx, "prepare");
            return PREPARED;
        }

        @Override
        public void commit(long id, Serializable context) {
            Context ctx = (Context) context;
            record("commit:" + id + ":ACTIVATED=" + ctx.get("ACTIVATED") + ":DATA=" + ctx.get("DATA"));
            hold(id, ctx, "commit");
            if (ctx.hasKey("HOLD"))
                REACHED.add("none:" + id);
        }

        @Override
        public void abort(long id, Serializable context) {
            Context ctx = (Context) context;
            record("abort:" + id + ":ACTIVATED=" + ctx.get("ACTIVATED") + ":DATA=" + ctx.get("DATA"));
        }

        /** Returns a new context, so that the marker is only in what the hook returned. */
        @Override
        public Serializable recover(long id, Serializable context, boolean commit) {
            Context ctx = (Context) context;
            record("recover:" + id + ":commit=" + commit + ":DATA=" + ctx.get("DATA") + ":TRANSIENT=" + ctx.get("TRANSIENT"));
            Context activated = ctx.clone();
            activated.put("ACTIVATED", true);
            return activated;
        }

        private static void hold(long id, Context ctx, String where) {
            if (where.equals(ctx.get("HOLD"))) {
                REACHED.add(where + ":" + id);
                try {
                    new CountDownLatch(1).await();
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                }
            }
        }

        private static synchronized void record(String line) {
            try {
                Files.writeString(trace, line + System.lineSeparator(), StandardOpenOption.APPEND);
            } catch (IOException e) {
                Runtime.getRuntime().halt(4);
            }
        }
    }
}
