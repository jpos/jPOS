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
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.*;

/**
 * What the TransactionManager keeps track of while its oldest transaction stays open and
 * later ones come and go.
 */
@Timeout(value = 120, unit = TimeUnit.SECONDS, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
public class HeldTransactionTest {
    private static final String SPACE = "lspace:held-transaction-test";
    private static final int LATER = 512;

    private static Q2 q2;
    private static Space<String, Context> sp;

    @BeforeAll
    public static void setUp(@TempDir Path deployDir) throws IOException {
        sp = SpaceFactory.getSpace(SPACE);
        for (boolean recover : new boolean[] { true, false })
            Files.writeString(deployDir.resolve("10_" + name(recover) + ".xml"),
                "<" + name(recover) + " class='org.jpos.transaction.TransactionManager'>\n"
              + " <property name='queue' value='" + name(recover) + "' />\n"
              + " <property name='space' value='" + SPACE + "' />\n"
              + " <property name='persistent-space' value='lspace:" + name(recover) + "-psp' />\n"
              + " <property name='recover' value='" + recover + "' />\n"
              + " <property name='sessions' value='64' />\n"
              + " <participant class='" + Holder.class.getName() + "' />\n"
              + "</" + name(recover) + ">\n");
        q2 = new Q2(deployDir.toString());
        q2.start();
        assertTrue(q2.ready(20000L));
    }

    @AfterAll
    public static void tearDown() {
        q2.shutdown(true);
    }

    @Test
    public void laterTransactionsAreNotRememberedWithRecovery() throws Exception {
        holdOldestWhileLaterWorkDrains(true);
    }

    @Test
    public void laterTransactionsAreNotRememberedWithoutRecovery() throws Exception {
        holdOldestWhileLaterWorkDrains(false);
    }

    private static void holdOldestWhileLaterWorkDrains(boolean recover) throws Exception {
        TransactionManager tm = NameRegistrar.get(name(recover));
        CountDownLatch release = new CountDownLatch(1);
        Context held = new Context();
        held.put("release", release);
        sp.out(name(recover), held);
        long heldId = held.<Long>get("id", 20000L);
        try {
            long lastId = heldId;
            Context[] later = new Context[LATER];
            for (int i = 0; i < LATER; i++) {
                later[i] = new Context();
                later[i].put("n", i);
                sp.out(name(recover), later[i]);
            }
            for (int i = 0; i < LATER; i++) {
                assertNotNull(later[i].get("DONE", 20000L), "transaction " + i + " did not finish");
                lastId = Math.max(lastId, later[i].<Long>get("id"));
            }
            assertEquals(heldId + LATER, lastId);
            // only the transaction that is still open is kept track of
            await(() -> tm.unfinishedCount() == 1, "unfinished=" + tm.unfinishedCount());
            assertEquals(heldId, tm.getTail());
            assertEquals(lastId + 1, tm.getHead());
        } finally {
            release.countDown();
        }
        assertNotNull(held.get("DONE", 20000L));
        await(() -> tm.unfinishedCount() == 0 && tm.getTail() == tm.getHead(),
            "unfinished=" + tm.unfinishedCount() + ", tail=" + tm.getTail() + ", head=" + tm.getHead());
    }

    private static void await(java.util.function.BooleanSupplier condition, String what) throws InterruptedException {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(20);
        while (!condition.getAsBoolean() && System.nanoTime() < deadline)
            Thread.sleep(5);
        assertTrue(condition.getAsBoolean(), what);
    }

    private static String name(boolean recover) {
        return "held-recover-" + recover;
    }

    /** Reports its id and, if the context brings a latch, stays in prepare until it is released. */
    public static class Holder implements TransactionParticipant {
        @Override
        public int prepare(long id, Serializable context) {
            Context ctx = (Context) context;
            ctx.put("id", id);
            CountDownLatch release = ctx.get("release");
            if (release != null) {
                try {
                    release.await();
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                }
            }
            return TransactionConstants.PREPARED;
        }

        @Override
        public void commit(long id, Serializable context) {
            ((Context) context).put("DONE", Boolean.TRUE);
        }
    }
}
