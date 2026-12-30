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
import org.jpos.util.Serializer;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;

import java.io.Serializable;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Replay of a checkpoint through a {@link ContextRecovery} participant that has a Context
 * contract, followed by a participant without one.
 *
 * The checkpoint is placed in the manager's persistent space before the manager starts: the
 * state, a Context restored from its serialized form, and the bounds that make the manager
 * replay it. Every callback is recorded, in order, outside the Context.
 */
@Timeout(value = 60, unit = TimeUnit.SECONDS, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
public class ConstrainedRecoveryTest {
    private static final long ID = 7L;
    private static final List<String> TRACE = Collections.synchronizedList(new ArrayList<>());

    @Test
    public void abortReplayKeepsTheSavedContextAndPublishesTheHookOutput(@TempDir Path deployDir) throws Exception {
        assertEquals(List.of(
            "hook:recover:commit=false:SAVED=null",
            "hook:abort:SAVED=null:ACTIVATED=null:PRIVATE=null",   // its contract has no inputs
            "next:abort:SAVED=saved:ACTIVATED=from-hook:PRIVATE=null"
        ), replay(deployDir, "cr-abort", TransactionManager.PREPARING));
    }

    @Test
    public void commitReplayKeepsTheSavedContextAndPublishesTheHookOutput(@TempDir Path deployDir) throws Exception {
        assertEquals(List.of(
            "hook:recover:commit=true:SAVED=null",
            "hook:commit:SAVED=null:ACTIVATED=null:PRIVATE=null",   // its contract has no inputs
            "next:commit:SAVED=saved:ACTIVATED=from-hook:PRIVATE=null"
        ), replay(deployDir, "cr-commit", TransactionManager.COMMITTING));
    }

    private static synchronized List<String> replay(Path deployDir, String name, Integer state) throws Exception {
        String pspUri = "lspace:" + name + "-psp";
        Space<String, Object> psp = SpaceFactory.getSpace(pspUri);
        Context saved = new Context();
        saved.put("SAVED", "saved", true);
        psp.out(name + "." + TransactionManager.CONTEXT + ID, Serializer.serializeDeserialize(saved));
        psp.out(name + "." + TransactionManager.STATE + ID, state);
        psp.out(name + "." + TransactionManager.TAIL, ID);
        psp.out(name + "." + TransactionManager.HEAD, ID + 1);

        Files.writeString(deployDir.resolve("10_" + name + ".xml"),
            "<" + name + " class='org.jpos.transaction.TransactionManager'>\n"
          + " <property name='queue' value='" + name + "' />\n"
          + " <property name='space' value='lspace:constrained-recovery-test' />\n"
          + " <property name='persistent-space' value='" + pspUri + "' />\n"
          + " <property name='recover' value='true' />\n"
          + " <participant class='" + Hook.class.getName() + "'>\n"
          + "  <property name='name' value='hook' />\n"
          + "  <provides>ACTIVATED</provides>\n"
          + " </participant>\n"
          + " <participant class='" + Recorder.class.getName() + "'>\n"
          + "  <property name='name' value='next' />\n"
          + " </participant>\n"
          + "</" + name + ">\n");
        TRACE.clear();
        Q2 q2 = new Q2(deployDir.toString());
        q2.start();
        try {
            // the replay runs while the manager starts
            assertTrue(q2.ready(20000L));
            assertNull(psp.rdp(name + "." + TransactionManager.STATE + ID), "the checkpoint is gone after the replay");
            synchronized (TRACE) {
                return new ArrayList<>(TRACE);
            }
        } finally {
            q2.shutdown(true);
        }
    }

    /** Records what it finds in the Context it is given. */
    public static class Recorder implements TransactionParticipant, Configurable {
        protected String name;

        @Override
        public void setConfiguration(Configuration cfg) {
            name = cfg.get("name");
        }

        @Override
        public int prepare(long id, Serializable context) {
            TRACE.add(name + ":prepare");
            return TransactionConstants.PREPARED;
        }

        @Override
        public void commit(long id, Serializable context) {
            record("commit", (Context) context);
        }

        @Override
        public void abort(long id, Serializable context) {
            record("abort", (Context) context);
        }

        private void record(String callback, Context ctx) {
            TRACE.add(name + ":" + callback + ":SAVED=" + ctx.get("SAVED")
              + ":ACTIVATED=" + ctx.get("ACTIVATED") + ":PRIVATE=" + ctx.get("PRIVATE"));
        }
    }

    /** Recovery hook: writes its declared output and an undeclared entry into the Context it is given. */
    public static class Hook extends Recorder implements ContextRecovery {
        @Override
        public Serializable recover(long id, Serializable context, boolean commit) {
            Context ctx = (Context) context;
            TRACE.add(name + ":recover:commit=" + commit + ":SAVED=" + ctx.get("SAVED"));
            ctx.put("ACTIVATED", "from-hook");
            ctx.put("PRIVATE", "private");
            return ctx;
        }
    }
}
