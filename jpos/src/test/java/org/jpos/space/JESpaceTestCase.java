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

package org.jpos.space;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.jpos.iso.ISOMsg;
import org.jpos.iso.packager.ISO87APackager;
import org.jpos.transaction.Context;
import org.jpos.util.Profiler;
import org.jpos.iso.ISOUtil;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInfo;
import org.junit.jupiter.api.condition.DisabledIfEnvironmentVariable;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.io.InvalidObjectException;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;

@SuppressWarnings("unchecked")
public class JESpaceTestCase {
    public static final int COUNT = 100;
    JESpace<String,Object> sp;
    @BeforeEach
    public void setUp (TestInfo testInfo, @TempDir Path spaceTestDir) throws IOException {
        // Owned by the test, so that tearDown releases the store.
        sp = new JESpace<> (testInfo.getDisplayName(), spaceTestDir.toString());
        sp.run();
    }
    @AfterEach
    public void tearDown (){
        sp.close();
    }
    @Test
    void factoryUriSetsDurabilityOnFirstOpen(@TempDir Path dir) throws Exception {
        String full = "SYNC,WRITE_NO_SYNC,ALL";
        for (String option : java.util.List.of(
            "je.txn.durability=WRITE_NO_SYNC",
            "je.txn.durability=WRITE_NO_SYNC,NO_SYNC,SIMPLE_MAJORITY",
            "je.txn.durability=" + full,
            ISOUtil.commaEncode("je.txn.durability=" + full)
        )) {
            String name = java.util.UUID.randomUUID().toString();
            String uri = "je:" + name + ":" + dir.resolve(name) + "," + option + ",lock.timeout=700";
            try {
                JESpace<?,?> space = (JESpace<?,?>) SpaceFactory.getSpace(uri);
                var config = space.dbe.getConfig();
                String expected = option.contains("ALL") ? full : "WRITE_NO_SYNC,NO_SYNC,SIMPLE_MAJORITY";
                assertEquals(expected, config.getDurability().toString());
                assertEquals(700, config.getLockTimeout(java.util.concurrent.TimeUnit.MILLISECONDS));
            } finally {
                org.jpos.util.NameRegistrar.unregister(uri);
                JESpace.releaseForTest(name);
            }
        }
    }

    @Test
    void invalidDurabilityFailsBeforeCreatingStore(@TempDir Path dir) {
        for (String policy : java.util.List.of("", "WRONG", "SYNC,,ALL", "SYNC,NO_SYNC,ALL,EXTRA")) {
            Path store = dir.resolve("invalid");
            assertThrows(SpaceError.class, () -> SpaceFactory.getSpace(
                "je:invalid-policy:" + store + ",je.txn.durability=" + policy));
            assertFalse(java.nio.file.Files.exists(store));
        }
    }

    @Test
    public void testSimpleOut() throws Exception {
        Object o = Boolean.TRUE;
        sp.out ("testSimpleOut_Key", o);
        Object o1 = sp.in ("testSimpleOut_Key");
        assertTrue (o.equals (o1));
    }
    @Test
    public void testOutRdpInpRdp() throws Exception {
        Object o = Boolean.TRUE;
        String k = "testOutRdpInpRdp_Key";
        sp.out (k, o);
        assertTrue (o.equals (sp.rdp (k)));
        assertTrue (o.equals (sp.rd  (k)));
        assertTrue (o.equals (sp.rd  (k, 1000)));
        assertTrue (o.equals (sp.inp (k)));
        assertTrue (sp.rdp (k) == null);
        assertTrue (sp.rd  (k, 100) == null);
    }
    @Test
    public void testMultiKeyLoad() throws Exception {
        String s = "The quick brown fox jumped over the lazy dog";
        Profiler prof = new Profiler ();
        for (int i=0; i<COUNT; i++) {
            sp.out ("testMultiKeyLoad_Key" + Integer.toString (i), s);
            if (i % 100 == 0)
                prof.checkPoint ("out " + i);
        }
        // prof.dump (System.err, "MultiKeyLoad out >");
        prof = new Profiler ();
        for (int i=0; i<COUNT; i++) {
            assertTrue (s.equals (sp.in ("testMultiKeyLoad_Key" + Integer.toString (i))));
            if (i % 100 == 0)
                prof.checkPoint ("in " + i);
        }
        // prof.dump (System.err, "MultiKeyLoad in  >");
    }
    @Test
    public void testSingleKeyLoad() throws Exception {
        String s = "The quick brown fox jumped over the lazy dog";
        String k = "testSingleKeyLoad_Key";
        Profiler prof = new Profiler ();
        for (int i=0; i<COUNT; i++) {
            sp.out (k, s);
            if (i % 100 == 0)
                prof.checkPoint ("out " + i);
        }
        // prof.dump (System.err, "SingleKeyLoad out >");
        prof = new Profiler ();
        for (int i=0; i<COUNT; i++) {
            assertTrue (s.equals (sp.in (k)));
            if (i % 100 == 0)
                prof.checkPoint ("in " + i);
        }
        // prof.dump (System.err, "SingleKeyLoad in  >");
        assertTrue (sp.rdp (k) == null);
    }
    @Test
    public void testTemplate () throws Exception {
        String key = "TemplateTest_Key";
        sp.out (key, "Value 1");
        sp.out (key, "Value 2");
        sp.out (key, "Value 3");

        String k2r = (String)sp.rdp (new MD5Template (key, "Value 2"));
        assertEquals (k2r, "Value 2");

        String k2i = (String)sp.inp (new MD5Template (key, "Value 2"));
        assertEquals (k2i, "Value 2");
        assertEquals ("Value 1", (String) sp.inp (key));
        assertEquals ("Value 3", (String) sp.inp (key));
    }
    @Test
    public void testPush() {
        sp.push ("PUSH", "ONE");
        sp.push ("PUSH", "TWO");
        sp.push ("PUSH", "THREE");
        sp.out  ("PUSH", "FOUR");
        assertEquals ("THREE", sp.rdp ("PUSH"));
        assertEquals ("THREE", sp.inp ("PUSH"));
        assertEquals ("TWO", sp.inp ("PUSH"));
        assertEquals ("ONE", sp.inp ("PUSH"));
        assertEquals ("FOUR", sp.inp ("PUSH"));
        assertNull (sp.rdp ("PUSH"));
    }
    @Test
    @DisabledIfEnvironmentVariable(named = "GITHUB_ACTIONS", matches = "true")
    public void testOutExpire() {
        // JESpace uses transactional Berkeley DB operations, so use wider expiration gaps
        // than the in-memory spaces to avoid timing-sensitive boundary failures on slower hosts.
        sp.out ("OUT", "ONE", 1500L);
        sp.out ("OUT", "TWO", 3000L);
        sp.out ("OUT", "THREE", 4500L);
        sp.out  ("OUT", "FOUR", 6000L);
        assertEquals ("ONE", sp.rdp ("OUT"));
        ISOUtil.sleep (2000L);
        assertEquals ("TWO", sp.rdp ("OUT"));
        ISOUtil.sleep (1500L);
        assertEquals ("THREE", sp.rdp ("OUT"));
        assertEquals ("THREE", sp.inp ("OUT"));
        assertEquals ("FOUR", sp.inp ("OUT"));
        assertNull (sp.rdp ("OUT"));
    }
    @Test
    @DisabledIfEnvironmentVariable(named = "GITHUB_ACTIONS", matches = "true")
    public void testPushExpire() {
        sp.push ("PUSH", "FOUR", 6000L);
        sp.push ("PUSH", "THREE", 4500L);
        sp.push ("PUSH", "TWO", 3000L);
        sp.push  ("PUSH", "ONE", 1500L);
        assertEquals ("ONE", sp.rdp ("PUSH"));
        ISOUtil.sleep (2000L);
        assertEquals ("TWO", sp.rdp ("PUSH"));
        ISOUtil.sleep (1500L);
        assertEquals ("THREE", sp.rdp ("PUSH"));
        assertEquals ("THREE", sp.inp ("PUSH"));
        assertEquals ("FOUR", sp.inp ("PUSH"));
        assertNull (sp.rdp ("PUSH"));
    }
    @Test
    public void testExist() {
        sp.out ("KEYA", Boolean.TRUE);
        sp.out ("KEYB", Boolean.TRUE);

        assertTrue(
            sp.existAny(new String[]{"KEYA"}),
            "existAny ([KEYA])");

        assertTrue(
            sp.existAny(new String[]{"KEYB"}),
            "existAny ([KEYB])");
        assertTrue(
            sp.existAny(new String[]{"KEYA", "KEYB"}),
            "existAny ([KEYA,KEYB])");
        assertFalse(
            sp.existAny(new String[]{"KEYC", "KEYD"}),
            "existAny ([KEYC,KEYD])");
    }
    @Test
    public void testExistWithTimeout() {
        assertFalse(
            sp.existAny(new String[]{"KA", "KB"}),
            "existAnyWithTimeout ([KA,KB])");
        assertFalse(
            sp.existAny(new String[]{"KA", "KB"}, 1000L),
            "existAnyWithTimeout ([KA,KB], delay)");
        new Thread() {
            public void run() {
                ISOUtil.sleep (1000L);
                sp.out ("KA", Boolean.TRUE);
            }
        }.start();
        Instant now = Instant.now();
        assertTrue(
            sp.existAny(new String[]{"KA", "KB"}, 2000L),
            "existAnyWithTimeout ([KA,KB], delay)");
        long elapsed = Duration.between(now, Instant.now()).toMillis();
        assertTrue(elapsed > 900L, "delay was > 1000");
        assertNotNull(sp.inp("KA"), "Entry should not be null");
    }
    @Test
    public void testByteArray() throws Exception {
        String S = "The quick brown fox jumped over the lazy dog";
        sp.out ("ByteArray", S.getBytes());
        assertEquals(S, new String((byte[]) sp.inp("ByteArray")));
    }
    @Test
    public void testGC() throws Exception {
        sp.out ("A", "Entrywithtimeout", 1000L);
        sp.out ("B", "AnotherEntrywithtimeout", 1000L);
        sp.gc();
    }
    @Test
    public void testPut () {
        sp.out ("PUT", "ONE");
        sp.out ("PUT", "TWO");
        sp.put ("PUT", "ZERO");
        assertEquals("ZERO", sp.rdp("PUT"));
        assertEquals("ZERO", sp.inp("PUT"));
        assertNull(sp.rdp("PUT"));
    }
    @Test
    public void testPersistentContext() throws Exception {
        Context ctx = new Context();
        ctx.put("P", "ABC", true);
        ISOMsg m = new ISOMsg("0800");
        m.set(11, "000001");
        ctx.put("ISOMSG", m, true);
        sp.out("CTX", ctx);
        Context restored = (Context) sp.in("CTX");
        assertEquals("ABC", restored.get("P"));
        assertEquals("000001", ((ISOMsg) restored.get("ISOMSG")).getString(11));
    }

    @Test
    public void testConfiguredSerializationByteLimit(@TempDir Path spaceDir) {
        String name = "serialization-limit";
        String value = "0123456789".repeat(20);
        JESpace<String,Object> limited = new JESpace<>(
            name, ISOUtil.commaEncode(spaceDir.toString(), "serial.max-bytes=64")
        );
        try {
            limited.out("VALUE", value);
            SpaceError failure = assertThrows(SpaceError.class, () -> limited.rdp("VALUE"));
            assertTrue(failure.getCause() instanceof InvalidObjectException);
        } finally {
            limited.close();
        }

        JESpace<String,Object> expanded = new JESpace<>(
            name, ISOUtil.commaEncode(spaceDir.toString(), "serial.max-bytes=1024")
        );
        try {
            assertEquals(value, expanded.rdp("VALUE"));
        } finally {
            expanded.close();
        }
    }

    @Test
    public void testPackagerMetadataRequiresExplicitOptIn(@TempDir Path spaceDir) throws Exception {
        String name = "packager-metadata";
        ISOMsg message = new ISOMsg("0800");
        message.setPackager(new ISO87APackager());
        JESpace<String,Object> restricted = new JESpace<>(name, spaceDir.toString());
        try {
            restricted.out("MESSAGE", message);
            assertThrows(SpaceError.class, () -> restricted.rdp("MESSAGE"));
        } finally {
            restricted.close();
        }

        JESpace<String,Object> compatible = new JESpace<>(
            name, ISOUtil.commaEncode(spaceDir.toString(), "serial.allow-packager-metadata=true")
        );
        try {
            ISOMsg restored = (ISOMsg) compatible.rdp("MESSAGE");
            assertEquals("0800", restored.getMTI());
            assertEquals(ISO87APackager.class, restored.getPackager().getClass());
        } finally {
            compatible.close();
        }
    }

    @Test
    public void testRejectsInvalidPackagerMetadataPolicy(@TempDir Path spaceDir) {
        String params = ISOUtil.commaEncode(
          spaceDir.toString(), "serial.allow-packager-metadata=perhaps"
        );

        SpaceError failure = assertThrows(
          SpaceError.class, () -> new JESpace<>("invalid-packager-policy", params)
        );
        assertTrue(failure.getCause() instanceof IllegalArgumentException);
    }

    @Test
    public void testRejectsNonPositiveSerializationLimits(@TempDir Path spaceDir) {
        String[] parameters = {
            "serial.max-depth=0",
            "serial.max-references=0",
            "serial.max-array-length=0",
            "serial.max-bytes=0"
        };
        for (int i = 0; i < parameters.length; i++) {
            int index = i;
            String params = ISOUtil.commaEncode(spaceDir.resolve(Integer.toString(i)).toString(), parameters[i]);
            SpaceError failure = assertThrows(SpaceError.class,
              () -> new JESpace<>("invalid-serialization-limit-" + index, params));
            assertTrue(failure.getCause() instanceof IllegalArgumentException);
        }
    }
}
