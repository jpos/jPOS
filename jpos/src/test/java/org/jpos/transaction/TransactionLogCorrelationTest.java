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

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.jpos.q2.Q2;
import org.jpos.space.Space;
import org.jpos.space.SpaceFactory;
import org.jpos.util.JsonlLogWriter;
import org.jpos.util.Logger;
import org.jpos.util.NameRegistrar;
import org.jpos.util.SimpleLogListener;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.PrintStream;
import java.io.Serializable;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static org.jpos.transaction.TransactionConstants.*;
import static org.junit.jupiter.api.Assertions.*;

/**
 * The records a transaction leaves in a structured (JSONL) log, written by a synchronous
 * SimpleLogListener: the terminal record carries the trace id supplied in the Context, the
 * transaction id and the outcome, with freeze-log on and off, and the warning logged for a
 * participant that throws carries that same trace id.
 */
@Timeout(value = 60, unit = TimeUnit.SECONDS, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
public class TransactionLogCorrelationTest {
    private static final String SPACE = "lspace:transaction-log-correlation-test";
    private static final String LOGGER = "transaction-log-correlation-test";
    private static final String TRACE_ID = ContextConstants.TRACE_ID.toString();
    private static final long WORK = 50L;
    private static final AtomicInteger SEQ = new AtomicInteger();
    private static final ObjectMapper MAPPER = new ObjectMapper();
    private static final ByteArrayOutputStream OUT = new ByteArrayOutputStream();

    private static Q2 q2;
    private static Space<String, Context> sp;
    private static SimpleLogListener listener;

    @BeforeAll
    public static void setUp(@TempDir Path deployDir) throws IOException {
        sp = SpaceFactory.getSpace(SPACE);
        listener = new SimpleLogListener(new PrintStream(OUT, true));
        listener.setLogEventWriter(new JsonlLogWriter());
        Logger.getLogger(LOGGER).addListener(listener);

        for (String freeze : new String[] { "true", "false" }) {
            deploy(deployDir, "tlc-plain-" + freeze, freeze, "");
            // a status listener that fails when told that a transaction is done
            deploy(deployDir, "tlc-listener-" + freeze, freeze, "",
              " <status-listener class='" + FailingListener.class.getName() + "' />\n");
            // the worker gets a copy of the Context that does not carry the trace id
            deploy(deployDir, "tlc-contract-" + freeze, freeze, "  <requires>MODE</requires>\n");
        }
        q2 = new Q2(deployDir.toString());
        q2.start();
        assertTrue(q2.ready(20000L));
    }

    @AfterAll
    public static void tearDown() {
        q2.shutdown(true);
        Logger.getLogger(LOGGER).removeListener(listener);
    }

    @ParameterizedTest(name = "{0} freeze-log={1} mode={2}")
    @CsvSource({
        "plain,true,commit",    "plain,false,commit",
        "plain,true,abort",     "plain,false,abort",
        "plain,true,throw",     "plain,false,throw",
        "contract,true,commit", "contract,false,commit",
        "contract,true,throw",  "contract,false,throw"
    })
    public void terminalRecordAndWarningCarryTheSuppliedTraceId(String kind, boolean freeze, String mode)
        throws Exception
    {
        String manager = "tlc-" + kind + "-" + freeze;
        String traceId = "trace%012d".formatted(SEQ.incrementAndGet());
        Context ctx = new Context();
        ctx.put(TRACE_ID, traceId);
        ctx.put("MODE", mode);
        sp.out(manager, ctx);

        String expectedKind = "commit".equals(mode) ? "commit" : "abort";
        JsonNode terminal = await(traceId, expectedKind);
        Long id = ctx.get("ID", 20000L);
        assertNotNull(id, "transaction did not run");

        // the supplied trace id, the outcome and the transaction
        assertEquals(traceId, terminal.get("tags").get("trace-id").asText());
        assertEquals(expectedKind, terminal.get("kind").asText());
        JsonNode txn = payload(terminal, "txn");
        assertNotNull(txn, terminal.toString());
        assertEquals(manager, txn.get("name").asText());
        assertEquals(id.longValue(), txn.get("id").asLong());

        // the record agrees with its own Context payload
        assertTrue(terminal.get("payload").toString().contains(traceId), terminal.toString());

        // the event was created before the participant worked, and its lifespan says so
        assertTrue(terminal.get("lifespan").asLong() >= WORK / 2, terminal.toString());

        List<JsonNode> warnings = records(traceId, "warn");
        if ("throw".equals(mode)) {
            assertEquals(1, warnings.size(), "one warning correlated with the transaction");
            JsonNode warning = warnings.get(0);
            assertEquals("worker", warning.get("tags").get("participant").asText());
            assertTrue(warning.get("payload").toString().contains("PREPARE: " + id), warning.toString());
            assertTrue(warning.get("payload").toString().contains("boom"), warning.toString());
        } else {
            assertTrue(warnings.isEmpty(), warnings.toString());
        }
        assertEquals(1, records(traceId, expectedKind).size(), "one terminal record");
        awaitNothingKept(manager);
    }

    @ParameterizedTest(name = "freeze-log={0} mode={1}")
    @CsvSource({ "true,commit", "false,commit", "true,throw", "false,throw" })
    public void nothingIsKeptWhenTheDoneListenerThrows(boolean freeze, String mode) throws Exception {
        String manager = "tlc-listener-" + freeze;
        for (int i = 0; i < 5; i++) {
            String traceId = "trace%012d".formatted(SEQ.incrementAndGet());
            Context ctx = new Context();
            ctx.put(TRACE_ID, traceId);
            ctx.put("MODE", mode);
            sp.out(manager, ctx);
            assertNotNull(ctx.get("ID", 20000L), "transaction did not run");
            if ("throw".equals(mode))
                assertEquals(1, awaitRecords(traceId, "warn").size(), "the warning is still correlated");
        }
        awaitNothingKept(manager);
    }

    // ---------- harness ----------

    private static JsonNode await(String traceId, String kind) throws Exception {
        return awaitRecords(traceId, kind).get(0);
    }

    private static List<JsonNode> awaitRecords(String traceId, String kind) throws Exception {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(20);
        while (System.nanoTime() < deadline) {
            List<JsonNode> found = records(traceId, kind);
            if (!found.isEmpty())
                return found;
            Thread.sleep(10);
        }
        return fail("no '" + kind + "' record with trace id " + traceId + " in:\n" + OUT);
    }

    /** Once the manager is idle, it keeps no trace id. */
    private static void awaitNothingKept(String manager) throws Exception {
        TransactionManager tm = NameRegistrar.get(manager);
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(20);
        while (tm.getActiveSessions() != 0) {
            assertTrue(System.nanoTime() < deadline, "sessions still active");
            Thread.sleep(5);
        }
        assertEquals(0, tm.traceIdCount(), "trace ids kept by an idle manager");
    }

    private static List<JsonNode> records(String traceId, String kind) throws Exception {
        String log;
        synchronized (OUT) {
            log = OUT.toString();
        }
        List<JsonNode> found = new ArrayList<>();
        for (String line : log.split("\n")) {
            if (line.isBlank())
                continue;
            JsonNode node = MAPPER.readTree(line);
            JsonNode tags = node.get("tags");
            if (tags != null && tags.has("trace-id")
              && traceId.equals(tags.get("trace-id").asText())
              && kind.equals(node.get("kind").asText()))
                found.add(node);
        }
        return found;
    }

    private static JsonNode payload(JsonNode record, String type) {
        for (JsonNode entry : record.get("payload"))
            if (entry.has("t") && type.equals(entry.get("t").asText()))
                return entry;
        return null;
    }

    private static void deploy(Path deployDir, String name, String freeze, String contract) throws IOException {
        deploy(deployDir, name, freeze, contract, "");
    }

    private static void deploy(Path deployDir, String name, String freeze, String contract, String extra) throws IOException {
        Files.writeString(deployDir.resolve("10_" + name + ".xml"),
            "<" + name + " class='org.jpos.transaction.TransactionManager' logger='" + LOGGER + "'>\n"
          + " <property name='queue' value='" + name + "' />\n"
          + " <property name='space' value='" + SPACE + "' />\n"
          + " <property name='sessions' value='2' />\n"
          + " <property name='freeze-log' value='" + freeze + "' />\n"
          + " <participant class='" + Worker.class.getName() + "' realm='worker'>\n"
          + contract
          + " </participant>\n"
          + " <participant class='" + Done.class.getName() + "' />\n"
          + extra
          + "</" + name + ">\n");
    }

    /** Works for a while in prepare, then prepares, votes to abort or throws, as MODE says. */
    public static class Worker implements TransactionParticipant {
        @Override
        public int prepare(long id, Serializable context) {
            try {
                Thread.sleep(WORK);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
            String mode = ((Context) context).getString("MODE");
            if ("throw".equals(mode))
                throw new IllegalStateException("boom");
            return "abort".equals(mode) ? ABORTED : PREPARED;
        }
    }

    /** Fails when a transaction is done. */
    public static class FailingListener implements TransactionStatusListener {
        @Override
        public void update(TransactionStatusEvent e) {
            if (e.getState() == TransactionStatusEvent.State.DONE)
                throw new IllegalStateException("listener failed");
        }
    }

    /** Publishes the transaction id, whatever the outcome. */
    public static class Done implements AbortParticipant {
        @Override
        public int prepare(long id, Serializable context) {
            ((Context) context).put("ID", id);
            return PREPARED | READONLY | NO_JOIN;
        }

        @Override
        public int prepareForAbort(long id, Serializable context) {
            ((Context) context).put("ID", id);
            return ABORTED | READONLY | NO_JOIN;
        }
    }
}
