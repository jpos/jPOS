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
import org.jpos.iso.ISOUtil;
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
import java.util.concurrent.TimeUnit;

import static org.jpos.transaction.TransactionConstants.*;
import static org.junit.jupiter.api.Assertions.*;

/**
 * Group selection by transaction state (TM-007) and failures at the point of selection (TM-006).
 *
 * One TransactionManager is deployed for each kind of selector and each value of
 * {@code call-selector-on-abort}, all with the same chain:
 * <pre>
 *   first   ordinary participant
 *   sel     the selector under test
 *   after   ordinary participant
 *   later   an AbortGroupSelector that is not an AbortParticipant
 *   done    AbortParticipant marking the end of the transaction
 * </pre>
 * Every callback is recorded in the context, in order, as {@code name:callback}.
 */
@SuppressWarnings("unchecked")
@Timeout(value = 60, unit = TimeUnit.SECONDS, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
public class AbortGroupSelectorTest {
    private static final String SPACE = "lspace:abort-group-selector-test";
    private static final String TRACE = "TRACE";
    private static final String DONE = "DONE";

    /** The selector kinds: with or without the new interface, with or without AbortParticipant. */
    private static final Class<?>[] SELECTORS = {
        LegacySelector.class, LegacyAbortingSelector.class, CleanupSelector.class, CleanupAbortingSelector.class
    };

    private static Q2 q2;
    private static Space<String, Context> sp;

    @BeforeAll
    public static void setUp(@TempDir Path deployDir) throws IOException {
        sp = SpaceFactory.getSpace(SPACE);
        for (Class<?> selector : SELECTORS) {
            for (boolean onAbort : new boolean[] { true, false }) {
                Files.writeString(deployDir.resolve("10_" + queue(selector, onAbort) + ".xml"), descriptor(selector, onAbort));
                Files.writeString(deployDir.resolve("10_" + forcedQueue(selector, onAbort) + ".xml"),
                    descriptor(selector, onAbort, 1L));
            }
        }
        q2 = new Q2(deployDir.toString());
        q2.start();
        assertTrue(q2.ready(20000L));
    }

    @AfterAll
    public static void tearDown() {
        q2.shutdown(true);
    }

    // ---------- TM-007, first row: preparing normally ----------

    @Test
    public void normalPathCallsSelectWhateverTheSwitch() {
        for (Class<?> selector : SELECTORS) {
            for (boolean onAbort : new boolean[] { true, false }) {
                List<String> trace = run(selector, onAbort, new Context());
                String what = what(selector, onAbort, trace);
                assertEquals(1, count(trace, "sel:select"), what);
                assertEquals(0, count(trace, "sel:selectForAbort"), what);
                assertTrue(trace.contains("normal:prepare"), what);
                assertFalse(ran(trace, "cleanup"), what);
                assertTrue(trace.contains("done:commit"), what);
            }
        }
    }

    // ---------- TM-007, second and third rows: bound to abort ----------

    @Test
    public void ownAbortVoteSelectsByTransactionState() {
        for (Class<?> selector : SELECTORS) {
            for (boolean onAbort : new boolean[] { true, false }) {
                Context ctx = new Context();
                ctx.put("sel.vote", ABORTED | READONLY);
                List<String> trace = run(selector, onAbort, ctx);
                assertAbortSelection(selector, onAbort, trace);
                assertTrue(trace.contains("sel:prepare"), what(selector, onAbort, trace));
            }
        }
    }

    @Test
    public void earlierAbortSelectsByTransactionState() {
        for (Class<?> selector : SELECTORS) {
            for (boolean onAbort : new boolean[] { true, false }) {
                Context ctx = new Context();
                ctx.put("first.vote", ABORTED | READONLY);
                // an AbortParticipant selector answers PREPARED here, which must change nothing
                ctx.put("sel.prepareForAbort", PREPARED | READONLY);
                List<String> trace = run(selector, onAbort, ctx);
                String what = what(selector, onAbort, trace);
                assertAbortSelection(selector, onAbort, trace);
                assertFalse(trace.contains("sel:prepare"), what);
                assertEquals(AbortParticipant.class.isAssignableFrom(selector), trace.contains("sel:prepareForAbort"), what);
                // only an AbortParticipant takes part in the abort itself
                assertEquals(AbortParticipant.class.isAssignableFrom(selector), trace.contains("sel:abort"), what);
            }
        }
    }

    @Test
    public void forcedAbortSelectsByTransactionState() {
        for (Class<?> selector : SELECTORS) {
            for (boolean onAbort : new boolean[] { true, false }) {
                Context ctx = new Context();
                ctx.put("first.delay", 50L);
                List<String> trace = run(forcedQueue(selector, onAbort), ctx);
                String what = what(selector, onAbort, trace);
                assertAbortSelection(selector, onAbort, trace);
                assertFalse(trace.contains("sel:prepare"), what);
                assertEquals(AbortParticipant.class.isAssignableFrom(selector),
                    trace.contains("sel:prepareForAbort"), what);
            }
        }
    }

    private static void assertAbortSelection(Class<?> selector, boolean onAbort, List<String> trace) {
        String what = what(selector, onAbort, trace);
        boolean cleanupAware = AbortGroupSelector.class.isAssignableFrom(selector);
        assertEquals(onAbort && !cleanupAware ? 1 : 0, count(trace, "sel:select"), what);
        assertEquals(onAbort && cleanupAware ? 1 : 0, count(trace, "sel:selectForAbort"), what);
        assertEquals(onAbort && !cleanupAware, ran(trace, "normal"), what);
        assertEquals(onAbort && cleanupAware, ran(trace, "cleanup"), what);
        if (ran(trace, "normal") || ran(trace, "cleanup"))
            assertFalse(trace.contains("normal:prepare") || trace.contains("cleanup:prepare"), "groups run in abort mode: " + what);
        assertFalse(trace.contains("after:prepare"), what);
        assertTrue(trace.contains("done:abort"), what);
        assertFalse(trace.contains("done:commit"), what);
        // the later selector follows the same rule
        assertEquals(0, count(trace, "later:select"), what);
        assertEquals(onAbort ? 1 : 0, count(trace, "later:selectForAbort"), what);
        assertEquals(onAbort, ran(trace, "late-cleanup"), what);
    }

    // ---------- NO_JOIN: routing without membership ----------

    @Test
    public void noJoinSelectorRoutesWithoutPhaseTwo() {
        for (boolean onAbort : new boolean[] { true, false }) {
            Context ctx = new Context();
            ctx.put("sel.vote", PREPARED | READONLY | NO_JOIN);
            List<String> trace = run(CleanupSelector.class, onAbort, ctx);
            String what = what(CleanupSelector.class, onAbort, trace);
            assertEquals(1, count(trace, "sel:select"), what);
            assertTrue(trace.contains("normal:prepare"), what);
            assertTrue(trace.contains("done:commit"), what);
            assertFalse(trace.contains("sel:commit") || trace.contains("sel:abort"), what);
        }

        Context ctx = new Context();
        ctx.put("sel.vote", ABORTED | READONLY | NO_JOIN);
        List<String> trace = run(CleanupSelector.class, true, ctx);
        String what = what(CleanupSelector.class, true, trace);
        assertEquals(1, count(trace, "sel:selectForAbort"), what);
        assertEquals(0, count(trace, "sel:select"), what);
        assertTrue(ran(trace, "cleanup"), what);
        assertTrue(trace.contains("done:abort"), what);
        assertFalse(trace.contains("sel:commit") || trace.contains("sel:abort"), what);
    }

    // ---------- TM-006: exception at the point of selection ----------

    @Test
    public void exceptionInSelectAbortsWithoutASecondAttempt() {
        for (Class<?> selector : SELECTORS) {
            for (boolean onAbort : new boolean[] { true, false }) {
                Context ctx = new Context();
                ctx.put("sel.throw", Boolean.TRUE);
                List<String> trace = run(selector, onAbort, ctx);
                String what = what(selector, onAbort, trace);

                assertEquals(1, count(trace, "sel:select"), what);
                assertEquals(0, count(trace, "sel:selectForAbort"), what);
                assertFalse(ran(trace, "normal") || ran(trace, "cleanup"), what);
                assertFalse(trace.contains("after:prepare"), "the next ordinary participant is skipped: " + what);
                assertFalse(trace.stream().anyMatch(s -> s.endsWith(":commit")), what);

                // a later selector may still select cleanup groups
                assertEquals(0, count(trace, "later:select"), what);
                assertEquals(onAbort ? 1 : 0, count(trace, "later:selectForAbort"), what);

                // membership from the preparation votes is kept, and abort runs in order
                List<String> aborted = new ArrayList<>();
                for (String s : trace)
                    if (s.endsWith(":abort"))
                        aborted.add(s);
                List<String> expected = new ArrayList<>(List.of("first:abort", "sel:abort"));
                if (onAbort)
                    expected.add("late-cleanup:abort");
                expected.add("done:abort");
                assertEquals(expected, aborted, what);
            }
        }
    }

    @Test
    public void exceptionInSelectOverridesAPendingRetry() throws Exception {
        for (Class<?> selector : SELECTORS) {
            for (boolean onAbort : new boolean[] { true, false }) {
                Context ctx = new Context();
                ctx.put("sel.vote", PREPARED | RETRY | READONLY);
                ctx.put("sel.throw", Boolean.TRUE);
                List<String> trace = run(selector, onAbort, ctx);   // fails if the transaction never ends
                String what = what(selector, onAbort, trace);

                assertEquals(1, count(trace, "sel:select"), what);
                assertEquals(0, count(trace, "sel:selectForAbort"), what);
                assertFalse(trace.contains("after:prepare"), what);
                assertTrue(trace.contains("done:prepareForAbort"), "the remaining abort-aware participant is visited: " + what);

                List<String> aborted = new ArrayList<>();
                for (String s : trace)
                    if (s.endsWith(":abort"))
                        aborted.add(s);
                List<String> expected = new ArrayList<>(List.of("first:abort", "sel:abort"));
                if (onAbort)
                    expected.add("late-cleanup:abort");
                expected.add("done:abort");
                assertEquals(expected, aborted, what);

                // the context was not queued for retry, and the chain ran once
                TransactionManager tm = NameRegistrar.get(queue(selector, onAbort));
                assertNull(tm.getPersistentSpace().rdp(TransactionManager.RETRY_QUEUE), what);
                assertEquals(1, count(trace, "first:prepare"), what);
            }
        }
    }

    @Test
    public void exceptionInSelectForAbortDoesNotStopTheAbort() {
        Context ctx = new Context();
        ctx.put("sel.vote", ABORTED | READONLY);
        ctx.put("sel.throw", Boolean.TRUE);
        List<String> trace = run(CleanupSelector.class, true, ctx);
        String what = what(CleanupSelector.class, true, trace);
        assertEquals(1, count(trace, "sel:selectForAbort"), what);
        assertEquals(0, count(trace, "sel:select"), what);
        assertFalse(ran(trace, "cleanup"), what);
        assertEquals(1, count(trace, "later:selectForAbort"), what);
        assertTrue(trace.contains("done:abort"), what);
    }

    @Test
    public void nullOrEmptySelectionAddsNoGroups() {
        for (Class<?> selector : SELECTORS) {
            for (String selection : new String[] { null, "", " " }) {
                Context ctx = new Context();
                ctx.put("sel.select", selection == null ? NONE : selection);
                List<String> trace = run(selector, true, ctx);
                String what = what(selector, true, trace);
                assertEquals(1, count(trace, "sel:select"), what);
                assertFalse(ran(trace, "normal") || ran(trace, "cleanup"), what);
                assertTrue(trace.contains("after:prepare"), what);
                assertTrue(trace.contains("done:commit"), what);
            }
        }
    }

    @Test
    public void nullOrEmptyAbortSelectionAddsNoGroups() {
        for (String selection : new String[] { null, "", " " }) {
            Context ctx = new Context();
            ctx.put("sel.vote", ABORTED | READONLY);
            ctx.put("sel.selectForAbort", selection == null ? NONE : selection);
            List<String> trace = run(CleanupSelector.class, true, ctx);
            String what = what(CleanupSelector.class, true, trace);
            assertEquals(1, count(trace, "sel:selectForAbort"), what);
            assertEquals(0, count(trace, "sel:select"), what);
            assertFalse(ran(trace, "normal") || ran(trace, "cleanup"), what);
            assertFalse(trace.contains("after:prepare"), what);
            assertTrue(trace.contains("done:abort"), what);
            assertEquals(1, count(trace, "later:selectForAbort"), what);
            assertTrue(ran(trace, "late-cleanup"), what);
        }
    }

    // ---------- harness ----------

    private static final String NONE = "<null>";

    private static List<String> run(Class<?> selector, boolean onAbort, Context ctx) {
        return run(queue(selector, onAbort), ctx);
    }

    private static List<String> run(String queue, Context ctx) {
        List<String> trace = Collections.synchronizedList(new ArrayList<>());
        ctx.put(TRACE, trace);
        sp.out(queue, ctx);
        assertNotNull(ctx.get(DONE, 20000L), "transaction did not finish: " + trace);
        synchronized (trace) {
            return new ArrayList<>(trace);
        }
    }

    private static int count(List<String> trace, String entry) {
        return Collections.frequency(trace, entry);
    }

    /** True if any participant of the named group received a callback. */
    private static boolean ran(List<String> trace, String group) {
        return trace.stream().anyMatch(s -> s.startsWith(group + ":"));
    }

    private static String what(Class<?> selector, boolean onAbort, List<String> trace) {
        return selector.getSimpleName() + ", call-selector-on-abort=" + onAbort + ", trace=" + trace;
    }

    private static String queue(Class<?> selector, boolean onAbort) {
        return "ags-" + selector.getSimpleName() + "-" + onAbort;
    }

    private static String forcedQueue(Class<?> selector, boolean onAbort) {
        return "forced-" + queue(selector, onAbort);
    }

    private static String descriptor(Class<?> selector, boolean onAbort) {
        return descriptor(selector, onAbort, 0L);
    }

    private static String descriptor(Class<?> selector, boolean onAbort, long selectorMaxTime) {
        String name = selectorMaxTime > 0 ? forcedQueue(selector, onAbort) : queue(selector, onAbort);
        return "<" + name + " class='org.jpos.transaction.TransactionManager'>\n"
          + " <property name='queue' value='" + name + "' />\n"
          + " <property name='space' value='" + SPACE + "' />\n"
          + " <property name='sessions' value='1' />\n"
          + " <property name='call-selector-on-abort' value='" + onAbort + "' />\n"
          + participant(Plain.class, "first")
          + participant(selector, "sel", selectorMaxTime)
          + participant(Plain.class, "after")
          + participant(CleanupSelector.class, "later")
          + participant(Done.class, "done")
          + group("normal") + group("cleanup") + group("late-cleanup")
          + "</" + name + ">\n";
    }

    private static String group(String name) {
        return " <group name='" + name + "'>\n " + participant(Aborting.class, name) + " </group>\n";
    }

    private static String participant(Class<?> type, String name) {
        return participant(type, name, 0L);
    }

    private static String participant(Class<?> type, String name, long maxTime) {
        return " <participant class='" + type.getName() + "'"
          + (maxTime > 0 ? " max-time='" + maxTime + "'" : "")
          + ">"
          + "<property name='name' value='" + name + "' />"
          + "</participant>\n";
    }

    // ---------- participants ----------

    /** Records its callbacks; its votes come from the context. */
    public static class Plain implements TransactionParticipant, Configurable {
        protected String name;

        @Override
        public void setConfiguration(Configuration cfg) {
            name = cfg.get("name");
        }

        protected void record(Serializable context, String callback) {
            ((List<String>) ((Context) context).get(TRACE)).add(name + ":" + callback);
        }

        protected <T> T option(Serializable context, String option, T def) {
            T value = ((Context) context).get(name + "." + option);
            return value != null ? value : def;
        }

        @Override
        public int prepare(long id, Serializable context) {
            record(context, "prepare");
            long delay = option(context, "delay", 0L);
            if (delay > 0)
                ISOUtil.sleep(delay);
            return option(context, "vote", PREPARED | READONLY);
        }

        @Override
        public void commit(long id, Serializable context) {
            record(context, "commit");
        }

        @Override
        public void abort(long id, Serializable context) {
            record(context, "abort");
        }
    }

    /** A participant that also takes part in an abort. */
    public static class Aborting extends Plain implements AbortParticipant {
        @Override
        public int prepareForAbort(long id, Serializable context) {
            record(context, "prepareForAbort");
            return option(context, "prepareForAbort", PREPARED | READONLY);
        }
    }

    /** Last in the chain: its phase-two callback marks the end of the transaction. */
    public static class Done extends Aborting {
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

    /** A selector that only knows {@code select}. */
    public static class LegacySelector extends Plain implements GroupSelector {
        @Override
        public String select(long id, Serializable context) {
            record(context, "select");
            if (option(context, "throw", Boolean.FALSE))
                throw new IllegalStateException("select failed");
            String selection = option(context, "select", defaultSelection());
            return NONE.equals(selection) ? null : selection;
        }

        protected String defaultSelection() {
            return "sel".equals(name) ? "normal" : NONE;
        }
    }

    /** A legacy selector that is also an AbortParticipant. */
    public static class LegacyAbortingSelector extends LegacySelector implements AbortParticipant {
        @Override
        public int prepareForAbort(long id, Serializable context) {
            record(context, "prepareForAbort");
            return option(context, "prepareForAbort", PREPARED | READONLY);
        }
    }

    /** A selector with distinct normal and cleanup groups, not an AbortParticipant. */
    public static class CleanupSelector extends LegacySelector implements AbortGroupSelector {
        @Override
        public String selectForAbort(long id, Serializable context) {
            record(context, "selectForAbort");
            if (option(context, "throw", Boolean.FALSE))
                throw new IllegalStateException("selectForAbort failed");
            String selection = option(context, "selectForAbort", "sel".equals(name) ? "cleanup" : "late-cleanup");
            return NONE.equals(selection) ? null : selection;
        }
    }

    /** A cleanup-aware selector that is also an AbortParticipant. */
    public static class CleanupAbortingSelector extends CleanupSelector implements AbortParticipant {
        @Override
        public int prepareForAbort(long id, Serializable context) {
            record(context, "prepareForAbort");
            return option(context, "prepareForAbort", PREPARED | READONLY);
        }
    }
}
