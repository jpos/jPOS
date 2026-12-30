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
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.TimeUnit;

import static org.jpos.transaction.TransactionConstants.*;
import static org.junit.jupiter.api.Assertions.*;

/**
 * Which participants take part in an abort, and what a participant with a declared
 * Context contract can see and publish.
 *
 * Every callback is recorded, in order, as {@code name:callback}. The record is kept outside the
 * Context because a participant with a contract does not get the transaction's Context.
 */
@Timeout(value = 60, unit = TimeUnit.SECONDS, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
public class ParticipantExecutionTest {
    private static final String SPACE = "lspace:participant-execution-test";
    private static final String DONE = "DONE";
    private static final List<String> TRACE = Collections.synchronizedList(new ArrayList<>());

    private static Q2 q2;
    private static Space<String, Context> sp;

    @BeforeAll
    public static void setUp(@TempDir Path deployDir) throws IOException {
        sp = SpaceFactory.getSpace(SPACE);
        deploy(deployDir, "pe-throwing-hook",
            participant(Recorder.class, "first", "vote", "abort")
          + participant(AbortAware.class, "thrower", "throw", "true")
          + participant(AbortAware.class, "later")
          + participant(Recorder.class, "plain")
          + participant(Done.class, "done"));
        deploy(deployDir, "pe-provides-only",
            participant(Writer.class, "writer", "<provides>RESULT</provides>")
          + participant(Reader.class, "reader")
          + participant(Done.class, "done"));
        deploy(deployDir, "pe-requires",
            participant(Recorder.class, "a")
          + participant(AbortAware.class, "b", "<requires>NEEDED</requires>")
          + participant(AbortAware.class, "c")
          + participant(Done.class, "done"));
        q2 = new Q2(deployDir.toString());
        q2.start();
        assertTrue(q2.ready(20000L));
    }

    @AfterAll
    public static void tearDown() {
        q2.shutdown(true);
    }

    @Test
    public void participantWhoseAbortHookThrowsStillReceivesAbort() {
        List<String> trace = run("pe-throwing-hook", new Context());
        assertEquals(List.of(
            "first:prepare",
            "thrower:prepareForAbort", "later:prepareForAbort", "done:prepareForAbort",
            "first:abort", "thrower:abort", "later:abort", "done:abort"
        ), trace);
    }

    @Test
    public void providesOnlyParticipantWorksOnItsOwnContext() {
        Context ctx = new Context();
        ctx.put("INPUT", "in");
        List<String> trace = run("pe-provides-only", ctx);
        assertEquals(List.of(
            "writer:prepare", "writer:INPUT=null",
            "reader:prepare", "reader:INPUT=in", "reader:RESULT=result", "reader:SCRATCH=null",
            "done:prepare", "writer:commit", "reader:commit", "done:commit"
        ), trace);
        assertEquals("result", ctx.getString("RESULT"));
        assertFalse(ctx.hasKey("SCRATCH"));
        assertEquals("in", ctx.getString("INPUT"));
    }

    @Test
    public void missingRequiredInputAbortsWithoutJoiningTheParticipant() {
        List<String> trace = run("pe-requires", new Context());
        assertEquals(List.of(
            "a:prepare",
            "c:prepareForAbort", "done:prepareForAbort",
            "a:abort", "c:abort", "done:abort"
        ), trace);
    }

    @Test
    public void requiredInputPresentPreparesAndCommits() {
        Context ctx = new Context();
        ctx.put("NEEDED", "here");
        List<String> trace = run("pe-requires", ctx);
        assertEquals(List.of(
            "a:prepare", "b:prepare", "c:prepare", "done:prepare",
            "a:commit", "b:commit", "c:commit", "done:commit"
        ), trace);
    }

    // ---------- harness ----------

    /** The managers run one transaction at a time and so do the tests, so one record is enough. */
    private static synchronized List<String> run(String manager, Context ctx) {
        TRACE.clear();
        ctx.put("manager", manager);
        sp.out(manager, ctx);
        assertNotNull(ctx.get(DONE, 20000L), "transaction did not finish: " + TRACE);
        synchronized (TRACE) {
            return new ArrayList<>(TRACE);
        }
    }

    private static void deploy(Path deployDir, String name, String participants) throws IOException {
        Files.writeString(deployDir.resolve("10_" + name + ".xml"),
            "<" + name + " class='org.jpos.transaction.TransactionManager'>\n"
          + " <property name='queue' value='" + name + "' />\n"
          + " <property name='space' value='" + SPACE + "' />\n"
          + " <property name='sessions' value='1' />\n"
          + participants
          + "</" + name + ">\n");
    }

    /** A participant with its name, then either a contract element or a property name and value. */
    private static String participant(Class<?> c, String name, String... extra) {
        String body = extra.length == 1 ? "  " + extra[0] + "\n"
          : extra.length == 2 ? "  <property name='" + extra[0] + "' value='" + extra[1] + "' />\n" : "";
        return " <participant class='" + c.getName() + "'>\n"
          + "  <property name='name' value='" + name + "' />\n"
          + body
          + " </participant>\n";
    }

    /** Ordinary participant, without an abort hook: records its callbacks and votes as configured. */
    public static class Recorder implements TransactionParticipant, Configurable {
        protected String name;
        protected Configuration cfg;

        @Override
        public void setConfiguration(Configuration cfg) {
            this.cfg = cfg;
            name = cfg.get("name");
        }

        @Override
        public int prepare(long id, Serializable context) {
            record("prepare");
            return "abort".equals(cfg.get("vote")) ? ABORTED : PREPARED;
        }

        @Override
        public void commit(long id, Serializable context) {
            record("commit");
        }

        @Override
        public void abort(long id, Serializable context) {
            record("abort");
        }

        protected void record(String what) {
            TRACE.add(name + ":" + what);
        }
    }

    /** Abort-aware participant; its hook throws if so configured. */
    public static class AbortAware extends Recorder implements AbortParticipant {
        @Override
        public int prepareForAbort(long id, Serializable context) {
            record("prepareForAbort");
            if (cfg.getBoolean("throw"))
                throw new IllegalStateException("prepareForAbort failed");
            return ABORTED;
        }
    }

    /** Reports whether it sees the parent's input, then writes a published and an unpublished key. */
    public static class Writer extends Recorder {
        @Override
        public int prepare(long id, Serializable context) {
            Context ctx = (Context) context;
            record("prepare");
            record("INPUT=" + ctx.get("INPUT"));
            ctx.put("RESULT", "result");
            ctx.put("SCRATCH", "scratch");
            return PREPARED;
        }
    }

    /** Participant without a contract: reports what it finds in the transaction's Context. */
    public static class Reader extends Recorder {
        @Override
        public int prepare(long id, Serializable context) {
            Context ctx = (Context) context;
            record("prepare");
            for (String key : new String[] { "INPUT", "RESULT", "SCRATCH" })
                record(key + "=" + ctx.get(key));
            return PREPARED;
        }
    }

    /** Last participant: marks the end of the transaction, whichever way it goes. */
    public static class Done extends AbortAware {
        @Override
        public void commit(long id, Serializable context) {
            super.commit(id, context);
            ((Context) context).put(DONE, Boolean.TRUE);
        }

        @Override
        public void abort(long id, Serializable context) {
            super.abort(id, context);
            ((Context) context).put(DONE, Boolean.TRUE);
        }
    }
}
