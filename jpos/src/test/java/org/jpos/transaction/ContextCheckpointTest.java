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
 * The checkpoint the TransactionManager takes after a participant replaces a persistent
 * context entry with a transient value.
 *
 * The chain, on a manager with {@code recover} enabled:
 * <pre>
 *   persist   stores TIMING and KEEP as persistent entries
 *   replace   replaces TIMING with a transient value
 *   probe     serializes the checkpoint found in the persistent space
 *   done      marks the end of the transaction
 * </pre>
 * {@code replace} is deployed twice: writing straight into the transaction's Context, and as a
 * constrained participant whose output is merged into it.
 */
@Timeout(value = 60, unit = TimeUnit.SECONDS, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
public class ContextCheckpointTest {
    private static final String SPACE = "lspace:context-checkpoint-test";
    private static final String DONE = "DONE";

    private static Q2 q2;
    private static Space<String, Context> sp;

    @BeforeAll
    public static void setUp(@TempDir Path deployDir) throws IOException {
        sp = SpaceFactory.getSpace(SPACE);
        for (boolean constrained : new boolean[] { true, false })
            Files.writeString(deployDir.resolve("10_" + name(constrained) + ".xml"), descriptor(constrained));
        q2 = new Q2(deployDir.toString());
        q2.start();
        assertTrue(q2.ready(20000L));
    }

    @AfterAll
    public static void tearDown() {
        q2.shutdown(true);
    }

    @Test
    public void checkpointOmitsAKeyReplacedByATransientValue() {
        assertCheckpoint(run(false));
    }

    @Test
    public void checkpointOmitsAKeyReplacedThroughAConstrainedParticipant() {
        assertCheckpoint(run(true));
    }

    private static void assertCheckpoint(Context ctx) {
        assertEquals("elapsed", ctx.getString("TIMING"), "live value");
        assertFalse(ctx.hasPersistedKey("TIMING"));
        Context checkpoint = ctx.get("checkpoint");
        assertFalse(checkpoint.hasKey("TIMING"), "checkpoint still holds " + checkpoint.getString("TIMING"));
        assertEquals("kept", checkpoint.getString("KEEP"));
    }

    // ---------- harness ----------

    private static Context run(boolean constrained) {
        Context ctx = new Context();
        ctx.put("constrained", constrained);
        sp.out(name(constrained), ctx);
        assertNotNull(ctx.get(DONE, 20000L), "transaction did not finish, constrained=" + constrained);
        assertNull(ctx.get("failure"), () -> "probe failed: " + ctx.get("failure"));
        return ctx;
    }

    private static String name(boolean constrained) {
        return "ctx-checkpoint-" + (constrained ? "constrained" : "direct");
    }

    private static String psp(boolean constrained) {
        return "lspace:" + name(constrained) + "-psp";
    }

    private static String descriptor(boolean constrained) {
        String name = name(constrained);
        return "<" + name + " class='org.jpos.transaction.TransactionManager'>\n"
          + " <property name='queue' value='" + name + "' />\n"
          + " <property name='space' value='" + SPACE + "' />\n"
          + " <property name='persistent-space' value='" + psp(constrained) + "' />\n"
          + " <property name='recover' value='true' />\n"
          + " <property name='sessions' value='1' />\n"
          + " <participant class='" + Persist.class.getName() + "' />\n"
          + " <participant class='" + Replace.class.getName() + "'>\n"
          + (constrained ? "  <requires>TIMING</requires>\n  <provides>TIMING</provides>\n" : "")
          + " </participant>\n"
          + " <participant class='" + Probe.class.getName() + "'>\n"
          + "  <property name='manager' value='" + name + "' />\n"
          + "  <property name='persistent-space' value='" + psp(constrained) + "' />\n"
          + " </participant>\n"
          + " <participant class='" + Done.class.getName() + "' />\n"
          + "</" + name + ">\n";
    }

    /** Stores two persistent entries; not read-only, so the manager takes a checkpoint. */
    public static class Persist implements TransactionParticipant {
        @Override
        public int prepare(long id, Serializable context) {
            ((Context) context).put("TIMING", "old", true);
            ((Context) context).put("KEEP", "kept", true);
            return PREPARED;
        }
    }

    /** Replaces a persistent entry with a transient value; not read-only, so a fresh checkpoint follows. */
    public static class Replace implements TransactionParticipant {
        @Override
        public int prepare(long id, Serializable context) {
            ((Context) context).put("TIMING", "elapsed");
            return PREPARED;
        }
    }

    /** Restores, from its serialized form, the checkpoint the manager holds for this transaction. */
    public static class Probe implements TransactionParticipant, Configurable {
        private String manager;
        private Space<String, Object> psp;

        @Override
        public void setConfiguration(Configuration cfg) {
            manager = cfg.get("manager");
            psp = SpaceFactory.getSpace(cfg.get("persistent-space"));
        }

        @Override
        public int prepare(long id, Serializable context) {
            Context ctx = (Context) context;
            try {
                Object snapshot = psp.rdp(manager + "." + TransactionManager.CONTEXT + id);
                if (snapshot == null)
                    ctx.put("failure", "no checkpoint in the persistent space");
                else
                    ctx.put("checkpoint", Serializer.deserialize(Serializer.serialize(snapshot), Context.class));
            } catch (Exception e) {
                ctx.put("failure", e.toString());
            }
            return PREPARED | READONLY;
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
            ((Context) context).put(DONE, Boolean.TRUE);
        }
    }
}
