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

import org.jpos.core.Configurable;
import org.jpos.core.Configuration;
import org.jpos.q2.Q2;
import org.jpos.space.Space;
import org.jpos.space.SpaceFactory;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.io.Serializable;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.concurrent.TimeUnit;

import static org.jpos.transaction.TransactionConstants.*;
import static org.junit.jupiter.api.Assertions.*;

/**
 * What the TransactionManager writes to its persistent space while a transaction is in flight,
 * with and without {@code recover}.
 *
 * A joined participant looks at the state and context entries of its own transaction from inside
 * {@code prepare} and {@code commit}, that is, before completion can purge them.
 */
@Timeout(value = 60, unit = TimeUnit.SECONDS, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
public class RecoveryStateWriteTest {
    private static final String SPACE = "lspace:recovery-state-write-test";
    private static final String ABSENT = "<absent>";
    private static final String SAME = "<the transaction's context>";
    private static final String DONE = "DONE";

    private static Q2 q2;
    private static Space<String, Context> sp;

    @BeforeAll
    public static void setUp(@TempDir Path deployDir) throws IOException {
        sp = SpaceFactory.getSpace(SPACE);
        for (boolean recover : new boolean[] { true, false })
            Files.writeString(deployDir.resolve("10_" + name(recover) + ".xml"), descriptor(recover));
        q2 = new Q2(deployDir.toString());
        q2.start();
        assertTrue(q2.ready(20000L));
    }

    @AfterAll
    public static void tearDown() {
        q2.shutdown(true);
    }

    @Test
    public void withoutRecoveryNothingIsWrittenBeforeCommit() {
        Context ctx = run(false);
        assertEquals(ABSENT, ctx.get("prepare.state"));
        assertEquals(ABSENT, ctx.get("prepare.context"));
        assertEquals(ABSENT, ctx.get("commit.state"), "COMMITTING must not be written when recover=false");
        assertEquals(ABSENT, ctx.get("commit.context"));
        assertEquals(ABSENT, ctx.get("commit.groups"), "selected groups must not be written when recover=false");
        assertEquals("commit", ctx.get("selected"), "the selected group still takes part");
    }

    @Test
    public void withRecoveryCommittingIsWrittenBeforeTheFirstCommit() {
        Context ctx = run(true);
        assertEquals(TransactionManager.PREPARING, ctx.get("prepare.state"));
        assertEquals(SAME, ctx.get("prepare.context"));
        assertEquals(TransactionManager.COMMITTING, ctx.get("commit.state"));
        assertEquals(SAME, ctx.get("commit.context"));
        assertEquals("selected", ctx.get("commit.groups"));
        assertEquals("commit", ctx.get("selected"));
    }

    @Test
    public void completedTransactionsLeaveNothingBehindEitherWay() {
        for (boolean recover : new boolean[] { true, false }) {
            Context ctx = run(recover);
            long id = ctx.get("id");
            Space<String, Object> psp = SpaceFactory.getSpace(psp(recover));
            String stateKey = name(recover) + "." + TransactionManager.STATE + id;
            // the entries are purged right after the participants are done
            long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(20);
            while (psp.rdp(stateKey) != null && System.nanoTime() < deadline)
                Thread.yield();
            assertNull(psp.rdp(stateKey), "recover=" + recover);
            assertNull(psp.rdp(name(recover) + "." + TransactionManager.CONTEXT + id), "recover=" + recover);
            assertNull(psp.rdp(name(recover) + "." + TransactionManager.GROUPS + id), "recover=" + recover);
            assertEquals("commit", ctx.get("last"), "recover=" + recover);
        }
    }

    @Test
    public void recoveryBoundsAreKeptOnlyWithRecovery() {
        for (boolean recover : new boolean[] { true, false }) {
            Context ctx = run(recover);
            long id = ctx.get("id");
            Space<String, Object> psp = SpaceFactory.getSpace(psp(recover));
            Object head = psp.rdp(name(recover) + "." + TransactionManager.HEAD);
            Object tail = psp.rdp(name(recover) + "." + TransactionManager.TAIL);
            if (recover) {
                assertTrue(head instanceof Long h && h > id, "head=" + head + ", id=" + id);
                assertTrue(tail instanceof Long, "tail=" + tail);
            } else {
                assertNull(head, "no head must be written when recover=false");
                assertNull(tail, "no tail must be written when recover=false");
            }
        }
    }

    @Test
    public void recoveryBoundsAreStoredOncePerBlockOfIds() {
        Space<String, Object> psp = SpaceFactory.getSpace(psp(true));
        String headKey = name(true) + "." + TransactionManager.HEAD;
        String tailKey = name(true) + "." + TransactionManager.TAIL;
        long firstId = run(true).<Long>get("id");
        long head = (Long) psp.rdp(headKey);
        long tail = (Long) psp.rdp(tailKey);
        assertTrue(head > firstId && head - firstId <= TransactionManager.ID_BLOCK, "head=" + head + ", id=" + firstId);

        // up to the end of the reserved block nothing is written to either
        long id = firstId;
        while (id < head - 1) {
            id = run(true).<Long>get("id");
            assertEquals(head, psp.rdp(headKey), "id=" + id);
        }
        // the next id is past the block: a new one is reserved before it is used
        assertEquals(head, run(true).<Long>get("id"));
        assertEquals(head + TransactionManager.ID_BLOCK, psp.rdp(headKey));
        // and by now the tail has been stored again, no further than the transactions that finished
        long newTail = awaitChange(psp, tailKey, tail);
        assertTrue(newTail >= tail + TransactionManager.ID_BLOCK && newTail <= head + 1, "tail=" + newTail);
    }

    private static long awaitChange(Space<String, Object> psp, String key, long previous) {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(20);
        while ((Long) psp.rdp(key) == previous && System.nanoTime() < deadline)
            Thread.yield();
        return (Long) psp.rdp(key);
    }

    // ---------- harness ----------

    private static Context run(boolean recover) {
        Context ctx = new Context();
        ctx.put("recover", recover);
        sp.out(name(recover), ctx);
        assertNotNull(ctx.get(DONE, 20000L), "transaction did not finish, recover=" + recover);
        return ctx;
    }

    private static String name(boolean recover) {
        return "rsw-recover-" + recover;
    }

    private static String psp(boolean recover) {
        return "lspace:" + name(recover) + "-psp";
    }

    private static String descriptor(boolean recover) {
        String name = name(recover);
        return "<" + name + " class='org.jpos.transaction.TransactionManager'>\n"
          + " <property name='queue' value='" + name + "' />\n"
          + " <property name='space' value='" + SPACE + "' />\n"
          + " <property name='persistent-space' value='" + psp(recover) + "' />\n"
          + " <property name='recover' value='" + recover + "' />\n"
          + " <property name='sessions' value='4' />\n"   // with one, the manager pauses between transactions
          + " <participant class='" + Probe.class.getName() + "'>\n"
          + "  <property name='manager' value='" + name + "' />\n"
          + "  <property name='persistent-space' value='" + psp(recover) + "' />\n"
          + " </participant>\n"
          + " <participant class='" + Done.class.getName() + "' />\n"
          + " <group name='selected'>\n"
          + "  <participant class='" + Selected.class.getName() + "' />\n"
          + " </group>\n"
          + "</" + name + ">\n";
    }

    /** Joins the transaction and records what the persistent space holds for it in each callback. */
    public static class Probe implements GroupSelector, Configurable {
        private String manager;
        private Space<String, Object> psp;

        @Override
        public void setConfiguration(Configuration cfg) {
            manager = cfg.get("manager");
            psp = SpaceFactory.getSpace(cfg.get("persistent-space"));
        }

        @Override
        public int prepare(long id, Serializable context) {
            ((Context) context).put("id", id);
            look("prepare", id, (Context) context);
            return PREPARED;
        }

        @Override
        public String select(long id, Serializable context) {
            return "selected";
        }

        @Override
        public void commit(long id, Serializable context) {
            look("commit", id, (Context) context);
        }

        private void look(String callback, long id, Context ctx) {
            Object state = psp.rdp(manager + "." + TransactionManager.STATE + id);
            Object snapshot = psp.rdp(manager + "." + TransactionManager.CONTEXT + id);
            ctx.put(callback + ".state", state != null ? state : ABSENT);
            // not the snapshot itself: here it is this very Context, which would then contain itself
            ctx.put(callback + ".context", snapshot == null ? ABSENT : snapshot == ctx ? SAME : "another context");
            Object groups = psp.rdp(manager + "." + TransactionManager.GROUPS + id);
            ctx.put(callback + ".groups", groups != null ? groups : ABSENT);
        }
    }

    /** Member of the group the probe selects. */
    public static class Selected implements TransactionParticipant {
        @Override
        public int prepare(long id, Serializable context) {
            return PREPARED;
        }

        @Override
        public void commit(long id, Serializable context) {
            ((Context) context).put("selected", "commit");
        }
    }

    /** Last participant: its commit marks the end of the transaction. */
    public static class Done implements TransactionParticipant {
        @Override
        public int prepare(long id, Serializable context) {
            return PREPARED | READONLY;
        }

        @Override
        public void commit(long id, Serializable context) {
            ((Context) context).put("last", "commit");
            ((Context) context).put(DONE, Boolean.TRUE);
        }
    }
}
