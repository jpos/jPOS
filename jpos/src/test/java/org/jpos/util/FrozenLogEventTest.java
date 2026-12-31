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

package org.jpos.util;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;

import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

/**
 * What a snapshot of a LogEvent keeps: the tags, the timing and the text of the original, and
 * a shallow copy of its payload.
 */
public class FrozenLogEventTest {
    @Test
    public void keepsTraceIdAndCustomTags() {
        LogEvent evt = new LogEvent("commit")
          .withTraceId("0123456789abcdef")
          .withTag("merchant", "M-1");
        evt.addMessage("payload");

        FrozenLogEvent frozen = new FrozenLogEvent(evt);

        assertEquals("0123456789abcdef", frozen.getTags().get("trace-id"));
        assertEquals("0123456789abcdef", frozen.getTraceId());
        assertEquals("M-1", frozen.getTags().get("merchant"));
        assertEquals(evt.getTags(), frozen.getTags());
        assertEquals("commit", frozen.getTag());
    }

    @Test
    public void tagsAddedToTheSnapshotDoNotReachTheOriginal() {
        LogEvent evt = new LogEvent("commit").withTag("merchant", "M-1");
        FrozenLogEvent frozen = new FrozenLogEvent(evt);

        frozen.withTag("writer", "w1");

        assertFalse(evt.getTags().containsKey("writer"));
        assertEquals("w1", frozen.getTags().get("writer"));
    }

    @Test
    public void anEventWithoutTagsStaysWithoutTags() {
        LogEvent evt = new LogEvent("info", "payload");
        FrozenLogEvent frozen = new FrozenLogEvent(evt);
        assertTrue(frozen.getTags().isEmpty());
        assertTrue(evt.getTags().isEmpty());
    }

    @Test
    public void keepsCreationTimeAndAnEstablishedDumpTime() throws Exception {
        LogEvent evt = new LogEvent("commit", "payload");
        Thread.sleep(30);
        Instant dumped = evt.getDumpedAt();      // first dump of the original
        Thread.sleep(30);

        FrozenLogEvent frozen = new FrozenLogEvent(evt);

        assertEquals(evt.getCreatedAt(), frozen.getCreatedAt());
        assertEquals(dumped, frozen.getDumpedAt());
        assertEquals(dumped, evt.getDumpedAt());
    }

    @Test
    public void freezingAnEventNotYetDumpedIsItsFirstDump() throws Exception {
        LogEvent evt = new LogEvent("commit", "payload");
        Thread.sleep(30);
        Instant before = Instant.now();
        FrozenLogEvent frozen = new FrozenLogEvent(evt);
        Instant after = Instant.now();
        Thread.sleep(30);

        Instant dumped = frozen.getDumpedAt();
        assertFalse(dumped.isBefore(before), "dump time is taken when freezing");
        assertFalse(dumped.isAfter(after), "dump time is taken when freezing");
        assertEquals(dumped, evt.getDumpedAt(), "the original shares the dump time");
        assertEquals(evt.getCreatedAt(), frozen.getCreatedAt());
    }

    @Test
    public void sameRuleForAnEventWithoutArmor() {
        LogEvent evt = new LogEvent("commit", "payload");
        evt.setNoArmor(true);
        FrozenLogEvent frozen = new FrozenLogEvent(evt);
        assertEquals(evt.getDumpedAt(), frozen.getDumpedAt());
        assertEquals(evt.getCreatedAt(), frozen.getCreatedAt());
    }

    @Test
    public void structuredWriterReportsTheOriginalTimingWhenItRendersLater() throws Exception {
        LogEvent evt = new LogEvent("commit", "payload").withTraceId("feedfacefeedface");
        Thread.sleep(40);                        // the work the event covers
        FrozenLogEvent frozen = new FrozenLogEvent(evt);
        long lifespan = Duration.between(evt.getCreatedAt(), evt.getDumpedAt()).toMillis();
        assertTrue(lifespan >= 30, "lifespan=" + lifespan);

        Thread.sleep(60);                        // the snapshot waits in a queue
        JsonNode node = jsonl(frozen);

        assertEquals(lifespan, node.get("lifespan").asLong());
        assertEquals(evt.getDumpedAt(), Instant.parse(node.get("ts").asText()));
        assertEquals("feedfacefeedface", node.get("tags").get("trace-id").asText());
        assertEquals("commit", node.get("kind").asText());
    }

    @Test
    public void textDumpIsTheOneTakenWhenFreezing() {
        List<String> mutable = new ArrayList<>(List.of("first"));
        LogEvent evt = new LogEvent("commit").withTraceId("feedfacefeedface");
        evt.addMessage(mutable);
        String atCapture = evt.toString();

        FrozenLogEvent frozen = new FrozenLogEvent(evt);
        mutable.add("second");                   // a payload entry changes
        evt.addMessage("added-later");           // and so does the payload itself
        evt.setTag("abort");

        assertEquals(atCapture, frozen.toString());
        ByteArrayOutputStream baos = new ByteArrayOutputStream();
        frozen.dump(new PrintStream(baos), "");
        assertEquals(atCapture, baos.toString());
        assertTrue(atCapture.contains("trace-id=\"feedfacefeedface\""));
        assertFalse(frozen.toString().contains("second"));
        assertFalse(frozen.toString().contains("added-later"));
        assertTrue(evt.toString().contains("added-later"));
    }

    @Test
    public void payloadCopyIsShallow() throws Exception {
        List<String> mutable = new ArrayList<>(List.of("first"));
        LogEvent evt = new LogEvent("commit");
        evt.addMessage(mutable);

        FrozenLogEvent frozen = new FrozenLogEvent(evt);
        evt.addMessage("added-later");
        mutable.add("second");

        // the list of entries is the snapshot's own ...
        assertEquals(1, frozen.getPayLoad().size());
        // ... but each entry is the original object, so a structured writer shows it as it is now
        assertSame(mutable, frozen.getPayLoad().get(0));
        String rendered = jsonl(frozen).get("payload").toString();
        assertTrue(rendered.contains("second"), rendered);
        assertFalse(rendered.contains("added-later"), rendered);
    }

    @Test
    public void keepsTheExceptionFlag() {
        LogEvent evt = new LogEvent("warn");
        evt.addMessage(new IllegalStateException("boom"));
        assertTrue(new FrozenLogEvent(evt).hasException());
        assertFalse(new FrozenLogEvent(new LogEvent("info", "fine")).hasException());
    }

    @Test
    public void preRenderedTextStillWorks() {
        FrozenLogEvent frozen = new FrozenLogEvent("already rendered");
        assertEquals("already rendered", frozen.toString());
        assertTrue(frozen.getTags().isEmpty());
    }

    private static JsonNode jsonl(LogEvent evt) throws Exception {
        JsonlLogWriter writer = new JsonlLogWriter();
        ByteArrayOutputStream baos = new ByteArrayOutputStream();
        writer.setPrintStream(new PrintStream(baos));
        writer.write(evt);
        return new ObjectMapper().readTree(baos.toString().trim());
    }
}
