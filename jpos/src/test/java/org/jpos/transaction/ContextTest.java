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

import static org.apache.commons.lang3.JavaVersion.JAVA_14;
import static org.apache.commons.lang3.SystemUtils.isJavaVersionAtMost;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.EOFException;
import java.io.IOException;
import java.io.InvalidObjectException;
import java.io.ObjectInputStream;
import java.io.ObjectOutputStream;
import java.io.PrintStream;
import java.util.ConcurrentModificationException;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.atomic.AtomicInteger;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.jpos.log.AuditLogEvent;
import org.jpos.log.AuditLogEventRegistry;
import org.jpos.log.evt.ContextEvt;
import org.jpos.util.Inhibit;
import org.jpos.util.LogEvent;
import org.jpos.util.Profiler;
import org.jpos.util.Serializer;
import org.junit.jupiter.api.Test;

public class ContextTest {
    private enum HiddenKey implements Inhibit {
        SECRET
    }

    @Test
    public void testCheckPoint() throws Throwable {
        new Context().checkPoint("testContextDetail");
        assertTrue(true, "Test completed without Exception");
    }

    @Test
    public void testCheckPointNull() throws Throwable {
        new Context().checkPoint(null);
        assertTrue(true, "Test completed without Exception");
    }

    @Test
    public void testCheckPointNull1() throws Throwable {
        Context context = new Context();
        context.getLogEvent();
        context.checkPoint(null);
        assertTrue(true, "Test completed without Exception");
    }

    @Test
    public void testConstructor() throws Throwable {
        new Context();
        assertTrue(true, "Test completed without Exception");
    }

    @Test
    public void testDump() throws Throwable {
        PrintStream printStream = new PrintStream(new ByteArrayOutputStream(), true);
        Object[] objects = new Object[2];
        printStream.format(Locale.FRANCE, "testContextParam2", objects);
        PrintStream p = new PrintStream(printStream, true, "ISO-8859-1");
        Context context = new Context();
        context.dump(p, "testContextIndent");
    }

    @Test
    public void testDumpThrowsNullPointerException() throws Throwable {
        assertThrows(NullPointerException.class, () -> {
            Context context = new Context();
            context.dump(null, "testContextIndent");
        });
    }

    @Test
    public void testGet() throws Throwable {
        Context context = new Context();
        context.put("", new Object(), true);
        Object result = context.get(Float.valueOf(-10.0F), -100L);
        assertNull(result, "result");
    }

    @Test
    public void testTimedGetOnEmptyContext() {
        assertNull(new Context().get("key", 10L));
    }

    @Test
    public void testTimedGetOnEmptyContextSeesLaterPut() throws Throwable {
        Context context = new Context();
        Thread t = new Thread(() -> context.put("key", "value"));
        t.start();
        try {
            assertEquals("value", context.get("key", 20000L));
        } finally {
            t.join();
        }
    }

    @Test
    public void testGet1() throws Throwable {
        Context context = new Context();
        context.getProfiler();
        Object result = context.get(Integer.valueOf(2), 100L);
        assertNull(result, "result");
    }

    @Test
    public void testGet2() throws Throwable {
        Context context = new Context();
        Object result = context.get("");
        assertNull(result, "result");
    }

    @Test
    public void testGet7() throws Throwable {
        Context context = new Context();
        context.remove(null);
        Double defValue = Double.valueOf(100.0);
        Double result = (Double) context.get("", defValue);
        assertSame(defValue, result, "result");
    }

    @Test
    public void testGet8() throws Throwable {
        Context context = new Context();
        Integer defValue = -1;
        Integer result = (Integer) context.get("", defValue);
        assertSame(defValue, result, "result");
    }

    @Test
    public void testGetLogEvent() throws Throwable {
        LogEvent result = new Context().getLogEvent();
        assertNotNull(result);
    }

    @Test
    public void testGetProfiler() throws Throwable {
        new Context().getProfiler();
        assertTrue(true, "Test completed without Exception");
    }

    @Test
    public void testGetString1() throws Throwable {
        Context context = new Context();
        String result = context.getString("testString");
        assertNull(result, "result");
    }

    @Test
    public void testGetString2() throws Throwable {
        Context context = new Context();
        String result = context.getString("", "");
        assertEquals("", result, "result");
    }

    @Test
    public void testLog1() throws Throwable {
        new Context().log("");
        assertTrue(true, "Test completed without Exception");
    }

    @Test
    public void testPut() throws Throwable {
        Context context = new Context();
        context.checkPoint("testContextDetail");
        context.put("", Long.valueOf(-128L), true);
        assertTrue(true, "Test completed without Exception");
    }

    @Test
    public void testPut1() throws Throwable {
        new Context().put("", new Object(), true);
        assertTrue(true, "Test completed without Exception");
    }

    @Test
    public void testPut2() throws Throwable {
        new Context().put("", "", true);
        assertTrue(true, "Test completed without Exception");
    }


    @Test
    public void testPut6() throws Throwable {
        new Context().put("", "", false);
        assertTrue(true, "Test completed without Exception");
    }

    @Test
    public void testPut7() throws Throwable {
        Context context = new Context();
        context.put("", new Object(), true);
        context.put("testString", new Object());
        assertTrue(true, "Test completed without Exception");
    }

    @Test
    public void testPut8() throws Throwable {
        new Context().put("testString", "");
        assertTrue(true, "Test completed without Exception");
    }

    @Test
    public void testReadExternalThrowsNullPointerException() throws Throwable {
        Context context = new Context();
        try {
            context.readExternal(null);
            fail("Expected NullPointerException to be thrown");
        } catch (NullPointerException ex) {
            if (isJavaVersionAtMost(JAVA_14)) {
                assertNull(ex.getMessage(), "ex.getMessage()");
            } else {
                assertEquals("Cannot invoke \"java.io.ObjectInput.readByte()\" because \"in\" is null", ex.getMessage(), "ex.getMessage()");
            }
        }
    }

    @Test
    public void testReadExternalRejectsNegativeEntryCount() throws Exception {
        Context context = new Context();
        try (ObjectInputStream in = externalizedContextInput(-1, 0)) {
            InvalidObjectException exception = assertThrows(InvalidObjectException.class,
              () -> context.readExternal(in));
            assertEquals("Negative entry count in serialized Context", exception.getMessage());
        }
    }

    @Test
    public void testReadExternalRejectsExcessiveEntryCountBeforeReadingEntries() throws Exception {
        Context context = new Context();
        try (ObjectInputStream in = externalizedContextInput(10_001, 0)) {
            InvalidObjectException exception = assertThrows(InvalidObjectException.class,
              () -> context.readExternal(in));
            assertEquals("Too many entries in serialized Context", exception.getMessage());
        }
    }

    @Test
    public void testReadExternalAcceptsMaximumEntryCount() throws Exception {
        Context context = new Context();
        try (ObjectInputStream in = externalizedContextInput(10_000, 10_000)) {
            context.readExternal(in);
        }
        assertEquals("value", context.get("key"));
        assertTrue(context.hasPersistedKey("key"));
    }

    @Test
    public void testReadExternalDoesNotModifyContextOnTruncatedInput() throws Exception {
        Context context = new Context();
        context.put("persistent", "old", true);
        context.put("transient", "old");
        Map<Object,Object> original = context.getMapClone();

        try (ObjectInputStream in = externalizedContextInput(2, 1)) {
            assertThrows(EOFException.class, () -> context.readExternal(in));
        }

        assertEquals(original, context.getMapClone());
        assertTrue(context.hasPersistedKey("persistent"));
        assertFalse(context.hasPersistedKey("key"));
    }

    @Test
    public void testRemove() throws Throwable {
        Context context = new Context();
        context.getProfiler();
        Object result = context.remove("testString");
        assertNull(result, "result");
    }

    @Test
    public void testRemove1() throws Throwable {
        Context context = new Context();
        Object result = context.remove(Integer.valueOf(33));
        assertNull(result, "result");
    }

    @Test
    public void testWriteExternal1() throws Throwable {
        Context context = new Context();
        context.writeExternal(new ObjectOutputStream(new ByteArrayOutputStream()));
    }

    @Test
    public void testWriteExternalThrowsNullPointerException() throws Throwable {
        Context context = new Context();
        try {
            context.writeExternal(null);
            fail("Expected NullPointerException to be thrown");
        } catch (NullPointerException ex) {
            if (isJavaVersionAtMost(JAVA_14)) {
                assertNull(ex.getMessage(), "ex.getMessage()");
            } else {
                assertEquals("Cannot invoke \"java.io.ObjectOutput.writeByte(int)\" because \"out\" is null", ex.getMessage(), "ex.getMessage()");
            }
        }
    }

    private ObjectInputStream externalizedContextInput(int size, int entries) throws IOException {
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        try (ObjectOutputStream out = new ObjectOutputStream(bytes)) {
            out.writeByte(0);
            out.writeInt(size);
            for (int i = 0; i < entries; i++) {
                out.writeObject("key");
                out.writeObject("value");
            }
        }
        return new ObjectInputStream(new ByteArrayInputStream(bytes.toByteArray()));
    }

    @Test
    public void testPersist() throws IOException, ClassNotFoundException {
        Context context = new Context();
        context.put ("A", "ABC");
        context.put ("B", "BCD");
        context.persist("A");
        context.persist("B");
        Context deser = Serializer.serializeDeserialize(context);
        assertEquals(deser.get("A"), "ABC");
        assertEquals(deser.get("B"), "BCD");
        deser.evict("A");
        deser = Serializer.serializeDeserialize(deser);
        assertEquals(deser.get("B"), "BCD");
        assertNull(deser.get("A"), "A should be null");
    }

    @Test
    public void testClone() throws IOException, ClassNotFoundException {
        Context context = new Context();
        context.put ("A", "ABC", true);
        context.put ("B", "BCD");
        Context cloned = context.clone();
        assertEquals(cloned.get("A"), "ABC");
        assertEquals(cloned.get("B"), "BCD");
        assertEquals(context, cloned);

        context = Serializer.serializeDeserialize(cloned);
        assertEquals(context.get("A"), "ABC");
        assertNull(context.get("B"), "A should be null");
    }

    @Test
    public void testConcurrentException() throws InterruptedException {
        final Context ctx = new Context();
        CountDownLatch latch = new CountDownLatch(1);
        AtomicInteger errorsPut = new AtomicInteger();
        AtomicInteger errorsDump = new AtomicInteger();
        Runnable addEvent = () -> {
            for (int i=0; i<10000; i++) {
                try {
                    ctx.put("Prop-" + i, i);
                } catch (ConcurrentModificationException e) {
                    errorsPut.incrementAndGet();
                }
                Thread.yield();
            }
            latch.countDown();
        };

        Runnable newFrozen = () -> {
            while (latch.getCount() > 0) {
                ByteArrayOutputStream baos = new ByteArrayOutputStream();
                try {
                    ctx.dumpMap(new PrintStream(baos), "");
                } catch (ConcurrentModificationException e) {
                    errorsDump.incrementAndGet();
                }
                Thread.yield();
            }
        };
        new Thread(addEvent).start();
        Thread t1 = new Thread(newFrozen);
        t1.start();
        t1.join();
        if (errorsPut.get() + errorsDump.get() > 0)
            fail ("Concurrent Exception has been raised " + errorsPut.get() + "/" + errorsDump.get() + " time(s)");
    }

    @Test
    public void testHasKeyAndMove () {
        Context ctx = new Context();
        ctx.put ("A", "ABC");
        ctx.put ("P", "XYZ", true);
        assertTrue(ctx.hasKey("A"));
        assertFalse(ctx.hasKey("B"));
        assertFalse(ctx.hasPersistedKey("A"));
        assertTrue(ctx.hasPersistedKey("P"));

        // Move A to B (transient)
        ctx.move ("A", "B");
        assertTrue(ctx.hasKey("B"));
        assertFalse(ctx.hasKey("A"));
        assertFalse(ctx.hasPersistedKey("A"));
        assertFalse(ctx.hasPersistedKey("B"));

        // Persist B
        ctx.persist ("B");
        assertTrue(ctx.hasPersistedKey("B"));

        // Move B to C (should retain persistence)
        ctx.move ("B", "C");
        assertTrue(ctx.hasKey("C"));
        assertTrue(ctx.hasPersistedKey("C"));
        assertFalse(ctx.hasPersistedKey("B"));
    }

    @Test
    public void testCloneKeys() {
        Context ctx = new Context();
        ctx.put ("A", "ABC");
        ctx.put ("B", "BCD");
        ctx.put ("C", "XYZ", true);

        assertEquals(ctx, ctx.clone("A", "B", "C"));
        assertEquals(ctx, ctx.clone("A", "B", "C", "D"));
        assertEquals(ctx, ctx.clone(" A ", " B ", " C ", " D "));
        assertEquals(ctx, ctx.clone(new String[] {"A"} , new String[] {"B", "C"}));
        assertEquals(ctx, ctx.clone("A", "B|C", "D"));

        assertFalse (ctx.clone("A", "B").hasKey("C"));
        assertTrue(ctx.clone("A", "B", "C").hasPersistedKey("C"));

        ctx.put(ContextConstants.REQUEST, "REQ");
        Context enumClone = ctx.clone(ContextConstants.REQUEST);
        assertEquals("REQ", enumClone.get(ContextConstants.REQUEST));
        assertFalse(enumClone.hasKey(ContextConstants.REQUEST.toString()));
    }

    @Test
    public void testhasKeys() {
        Context ctx = new Context();
        ctx.put ("A", "ABC");
        assertTrue (ctx.hasKeys("A"));
        assertFalse (ctx.hasKeys("B"));
        ctx.put ("B", "BCD");
        assertTrue (ctx.hasKeys("A", "B"));
        assertFalse (ctx.hasKeys("A", "B", "C"));
        assertTrue (ctx.hasKeys("A", "B|C"));
        assertTrue (ctx.hasKeys(" A ", "B | C"));
        assertEquals ("C", ctx.keysNotPresent("A", "B", "C"));
        assertEquals ("C,D,E|F", ctx.keysNotPresent("A", "B", "C", "D", "E|F"));
        ctx.put(ContextConstants.REQUEST, "REQ");
        assertTrue(ctx.hasKeys(ContextConstants.REQUEST));
        assertEquals("", ctx.keysNotPresent(ContextConstants.REQUEST));
        assertEquals("RESPONSE", ctx.keysNotPresent(ContextConstants.RESPONSE));
    }

    @Test
    public void testMerge() {
        Context ctx = new Context();
        ctx.put ("A", "ABC");
        Context ctx1 = new Context();
        ctx1.put ("B", "BCD");
        ctx.merge(ctx1);
        assertTrue (ctx.hasKeys("A", "B"));
    }

    @Test
    public void transientPutClearsThePersistentEntry() throws Exception {
        Context ctx = new Context();
        ctx.put("TIMING", "old", true);
        ctx.put("OTHER", "kept", true);
        ctx.put("TIMING", "elapsed");

        assertEquals("elapsed", ctx.getString("TIMING"));
        assertFalse(ctx.hasPersistedKey("TIMING"));
        Context restored = Serializer.serializeDeserialize(ctx);
        assertFalse(restored.hasKey("TIMING"));
        assertEquals("kept", restored.getString("OTHER"));
    }

    @Test
    public void putWithPersistFalseClearsThePersistentEntry() throws Exception {
        Context ctx = new Context();
        ctx.put("TIMING", "old", true);
        ctx.put("OTHER", "kept", true);
        ctx.put("TIMING", "elapsed", false);

        assertEquals("elapsed", ctx.getString("TIMING"));
        assertFalse(ctx.hasPersistedKey("TIMING"));
        Context restored = Serializer.serializeDeserialize(ctx);
        assertFalse(restored.hasKey("TIMING"));
        assertEquals("kept", restored.getString("OTHER"));
    }

    @Test
    public void persistentPutOfANonSerializableValueClearsThePersistentEntry() throws Exception {
        Context ctx = new Context();
        Object live = new Object();
        ctx.put("TIMING", "old", true);
        ctx.put("TIMING", live, true);

        assertSame(live, ctx.get("TIMING"));
        assertFalse(ctx.hasPersistedKey("TIMING"));
        assertFalse(Serializer.serializeDeserialize(ctx).hasKey("TIMING"));
    }

    @Test
    public void persistentPutAfterATransientOneIsSerialized() throws Exception {
        Context ctx = new Context();
        ctx.put("TIMING", "old", true);
        ctx.put("TIMING", "elapsed");
        ctx.put("TIMING", "final", true);

        assertEquals("final", ctx.getString("TIMING"));
        assertTrue(ctx.hasPersistedKey("TIMING"));
        assertEquals("final", Serializer.serializeDeserialize(ctx).getString("TIMING"));
    }

    @Test
    public void transientPutOnAContextWithoutPersistentEntries() throws Exception {
        Context ctx = new Context();
        ctx.put("TIMING", "elapsed");
        ctx.put("OTHER", "value", false);

        assertEquals("elapsed", ctx.getString("TIMING"));
        assertFalse(ctx.hasPersistedKey("TIMING"));
        assertFalse(Serializer.serializeDeserialize(ctx).hasKeys("TIMING", "OTHER"));
    }

    @Test
    public void mergeOfATransientEntryClearsThePersistentEntry() throws Exception {
        Context parent = new Context();
        parent.put("TIMING", "old", true);
        parent.put("UNTOUCHED", "kept", true);
        parent.put("LIVE", "live");
        Context incoming = new Context();
        incoming.put("TIMING", "elapsed");

        parent.merge(incoming);

        assertEquals("elapsed", parent.getString("TIMING"));
        assertFalse(parent.hasPersistedKey("TIMING"));
        assertEquals("kept", parent.getString("UNTOUCHED"));
        assertTrue(parent.hasPersistedKey("UNTOUCHED"));
        assertEquals("live", parent.getString("LIVE"));
        Context restored = Serializer.serializeDeserialize(parent);
        assertFalse(restored.hasKey("TIMING"));
        assertEquals("kept", restored.getString("UNTOUCHED"));
    }

    @Test
    public void mergeOfAPersistentEntryReplacesThePersistentEntry() throws Exception {
        Context parent = new Context();
        parent.put("TIMING", "old", true);
        Context incoming = new Context();
        incoming.put("TIMING", "new", true);

        parent.merge(incoming);

        assertTrue(parent.hasPersistedKey("TIMING"));
        assertEquals("new", Serializer.serializeDeserialize(parent).getString("TIMING"));
    }

    @Test
    public void toAuditEventRoundTripsOpaqueValue() throws Exception {
        Context ctx = new Context();
        ctx.put("STR", "hello");
        ctx.put("NUM", 42);
        // anonymous Object: no Jackson serializer, would trigger
        // FAIL_ON_EMPTY_BEANS without the toString() fallback.
        Object opaque = new Object() {
            @Override public String toString() { return "opaque-value"; }
        };
        ctx.put("OPAQUE", opaque);

        ObjectMapper mapper = AuditLogEventRegistry.register(new ObjectMapper());
        AuditLogEvent evt = ctx.toAuditEvent();
        String json = mapper.writeValueAsString(evt);

        JsonNode node = mapper.readTree(json);
        assertEquals("context", node.get("t").asText());
        JsonNode entries = node.get("entries");
        assertEquals("hello", entries.get("STR").asText());
        assertEquals(42, entries.get("NUM").asInt());
        assertEquals("opaque-value", entries.get("OPAQUE").asText());
    }

    @Test
    public void toAuditEventConvertsNestedMapAndCollection() throws Exception {
        Context ctx = new Context();
        Map<String,Object> nested = new LinkedHashMap<>();
        nested.put("k", "v");
        nested.put("opaque", new Object() {
            @Override public String toString() { return "inner"; }
        });
        ctx.put("M", nested);
        ctx.put("L", List.of("a", "b"));

        ObjectMapper mapper = AuditLogEventRegistry.register(new ObjectMapper());
        String json = mapper.writeValueAsString(ctx.toAuditEvent());
        JsonNode entries = mapper.readTree(json).get("entries");
        assertEquals("v", entries.get("M").get("k").asText());
        assertEquals("inner", entries.get("M").get("opaque").asText());
        assertEquals("a", entries.get("L").get(0).asText());
        assertEquals("b", entries.get("L").get(1).asText());
    }

    @Test
    public void toAuditEventExpandsAuditLogEventConvertible() {
        Context ctx = new Context();
        Profiler prof = new Profiler();
        prof.checkPoint("step-a");
        ctx.put("PROFILER", prof);

        ContextEvt evt = (ContextEvt) ctx.toAuditEvent();
        Object converted = evt.entries().get("PROFILER");
        assertTrue(converted instanceof AuditLogEvent,
            "Profiler should expand to nested AuditLogEvent (got " + converted + ")");
    }

    @Test
    public void inhibitsSensitiveContextKeysFromLogs() {
        Context ctx = new Context();
        ctx.setTrace(true);
        ctx.put(HiddenKey.SECRET, "do-not-log");
        ctx.put("visible", "safe");
        assertEquals("do-not-log", ctx.get(HiddenKey.SECRET));

        ByteArrayOutputStream out = new ByteArrayOutputStream();
        ctx.dump(new PrintStream(out), "");
        ctx.getProfiler().dump(new PrintStream(out), "");
        String rendered = out.toString();

        assertFalse(rendered.contains("do-not-log"));
        assertTrue(rendered.contains("safe"));
        assertFalse(((ContextEvt) ctx.toAuditEvent()).entries().containsValue("do-not-log"));
    }
}
