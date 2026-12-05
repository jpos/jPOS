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

package org.jpos.transaction.participant;


import org.jpos.core.Configuration;
import org.jpos.core.ConfigurationException;
import org.jpos.core.SimpleConfiguration;
import org.jpos.iso.ISOAmount;
import org.jpos.iso.ISOBinaryField;
import org.jpos.iso.ISODataset;
import org.jpos.iso.ISODatasetField;
import org.jpos.iso.ISOUtil;
import org.jpos.iso.packager.GenericPackager;
import org.jpos.iso.ISODate;
import org.jpos.iso.ISOException;
import org.jpos.iso.ISOMsg;
import org.jpos.iso.LifeCycleId;
import org.jpos.rc.CMF;
import org.jpos.rc.Result;
import org.jpos.q2.SimpleConfigurationFactory;
import org.jdom2.Element;
import org.jpos.transaction.Context;
import org.jpos.transaction.ContextConstants;
import org.jpos.transaction.TransactionConstants;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.util.Date;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;


public class CheckFieldsTest implements TransactionConstants {
    private CheckFields cf;
    private Configuration cfg;

    @BeforeEach
    public void setUp() {
        cfg = new SimpleConfiguration();
        cf = new CheckFields();
    }

    // tests populate cfg after setUp, so the configuration is (re)applied right before prepare
    private int prepare (long id, Context ctx) {
        assertDoesNotThrow(() -> cf.setConfiguration(cfg));
        return cf.prepare(id, ctx);
    }

    @Test
    public void testInvalidTransaction () {
        Context ctx = new Context();
        int action = prepare(1L, ctx);
        assertEquals (ABORTED | NO_JOIN | READONLY, action, "Action should be ABORTED|NO_JOIN|READONLY");
        Result rc = ctx.getResult();
        assertTrue(rc.hasFailures(), "RC should have failures");
        assertEquals(CMF.INVALID_TRANSACTION, rc.failure().getIrc(), "IRC should be INVALID_TRANSACTION");
    }

    @Test
    public void testMandatoryPCodeNotPresent () {
        Context ctx = new Context();
        ISOMsg m = new ISOMsg();
        ctx.put(ContextConstants.REQUEST.toString(), m);
        cfg.put("mandatory", "3");
        int action = prepare(1L, ctx);
        assertEquals (ABORTED | NO_JOIN | READONLY, action, "Action should be ABORTED|NO_JOIN|READONLY");
        Result rc = ctx.getResult();
        assertFalse(rc.hasInfo(), "RC should have no info");
        assertFalse(rc.hasWarnings(), "RC should have no warnings");
        assertTrue(rc.hasFailures(), "RC should have failures");
        assertEquals(CMF.MISSING_FIELD, rc.failure().getIrc(), "IRC should be MISSING_FIELD");
    }
    @Test
    public void testOptionalPCodeNotPresent () {
        Context ctx = new Context();
        ISOMsg m = new ISOMsg();
        ctx.put(ContextConstants.REQUEST.toString(), m);
        int action = prepare(1L, ctx);
        assertEquals (PREPARED | NO_JOIN | READONLY, action, "Action should be PREPARED|NO_JOIN|READONLY");
        Result rc = ctx.getResult();
        assertFalse(rc.hasInfo(), "RC should have no info");
        assertFalse(rc.hasWarnings(), "RC should have no warnings");
        assertFalse(rc.hasFailures(), "RC should have no failures");
    }

    @Test
    public void testNoExtraFields () {
        Context ctx = new Context();
        ISOMsg m = new ISOMsg();
        m.set(3, "000000");
        m.set(11, "000001");
        ctx.put(ContextConstants.REQUEST.toString(), m);
        cfg.put("mandatory", "11");
        cfg.put("optional", "3");
        int action = prepare(1L, ctx);
        assertEquals (PREPARED | NO_JOIN | READONLY, action, "Action should be PREPARED|NO_JOIN|READONLY");
        Result rc = ctx.getResult();
        assertFalse(rc.hasInfo(), "RC should have no info");
        assertFalse(rc.hasWarnings(), "RC should have no warnings");
        assertFalse(rc.hasFailures(), "RC should have no failures");
    }

    @Test
    public void testExtraFields () {
        Context ctx = new Context();
        ISOMsg m = new ISOMsg();
        m.set(3, "000000");
        m.set(11, "000001");
        m.set(41, "29110001");
        m.set(42, "000000000000001");
        ctx.put(ContextConstants.REQUEST.toString(), m);
        cfg.put("mandatory", "11");
        cfg.put("optional", "3");
        int action = prepare(1L, ctx);
        assertEquals (ABORTED | NO_JOIN | READONLY, action, "Action should be ABORTED|NO_JOIN|READONLY");
        Result rc = ctx.getResult();
        assertEquals(CMF.EXTRA_FIELD, rc.failure().getIrc());
        assertFalse(rc.hasInfo());
        assertFalse(rc.hasWarnings());
        assertTrue(rc.hasFailures());
        assertEquals("41 42", rc.failure().getMessage());
    }

    @Test
    public void testInvalidPCode () {
        Context ctx = new Context();
        ISOMsg m = new ISOMsg();
        m.set(3, "*00000");
        m.set(11, "000001");
        ctx.put(ContextConstants.REQUEST.toString(), m);
        cfg.put("optional", "PCODE");
        int action = prepare(1L, ctx);
        assertEquals (ABORTED | NO_JOIN | READONLY, action, "Action should be ABORTED|NO_JOIN|READONLY");
        Result rc = ctx.getResult();
        assertEquals(CMF.INVALID_FIELD, rc.failure().getIrc());
        assertFalse(rc.hasInfo());
        assertFalse(rc.hasWarnings());
        assertTrue(rc.hasFailures());
        assertTrue(rc.failure().getMessage().startsWith("Invalid PCODE"));
    }

    @Test
    public void testValidCard () {
        Context ctx = new Context();
        ISOMsg m = new ISOMsg();
        m.set(2, "4111111111111111");
        m.set(14, "2912");
        m.set(35, "4111111111111111=2912");
        m.set(45, "B4111111111111111^TEST CARDHOLDER^29120000000000000000");

        ctx.put(ContextConstants.REQUEST.toString(), m);
        cfg.put("mandatory", "CARD");
        int action = prepare(1L, ctx);
        assertEquals(PREPARED | NO_JOIN | READONLY, action);
    }
    @Test
    public void testInvalidCard () {
        Context ctx = new Context();
        ISOMsg m = new ISOMsg();
        m.set(2, "4111111111111111");
        m.set(14, "2912");
        m.set(35, "4111111111111112=2912");

        ctx.put(ContextConstants.REQUEST.toString(), m);
        cfg.put("mandatory", "CARD");
        int action = prepare(1L, ctx);
        assertEquals(ABORTED | NO_JOIN | READONLY, action);
        Result rc = ctx.getResult();
        assertEquals(CMF.INVALID_CARD_NUMBER, rc.failure().getIrc());
        assertFalse(rc.hasInfo());
        assertFalse(rc.hasWarnings());
        assertTrue(rc.hasFailures());
        assertEquals("track2 PAN mismatch", rc.failure().getMessage());
    }

    @Test
    public void testInvalidMidAndTid () {
        Context ctx = new Context();
        ISOMsg m = new ISOMsg();
        m.set(41, "*1");
        m.set(42, "*2");
        ctx.put(ContextConstants.REQUEST.toString(), m);
        cfg.put("mandatory", "MID, TID");
        int action = prepare(1L, ctx);
        assertEquals(ABORTED | NO_JOIN | READONLY, action);
        Result rc = ctx.getResult();
        assertEquals(CMF.INVALID_FIELD, rc.failure().getIrc());
        assertFalse(rc.hasInfo());
        assertFalse(rc.hasWarnings());
        assertTrue(rc.hasFailures());
        assertEquals(2, rc.failureList().size());
    }

    @Test
    public void testMidAndTidWithSpaces () {
        Context ctx = new Context();
        ISOMsg m = new ISOMsg();
        m.set(41, "0001    ");
        m.set(42, "0000000001     ");
        ctx.put(ContextConstants.REQUEST.toString(), m);
        cfg.put("mandatory", "MID, TID");
        int action = prepare(1L, ctx);
        assertEquals(PREPARED | NO_JOIN | READONLY, action);
        Result rc = ctx.getResult();
        assertFalse(rc.hasFailures());
    }

    @Test
    public void testValidTimestamps () {
        Date now = new Date();
        Context ctx = new Context();
        ISOMsg m = new ISOMsg();
        m.set(7, ISODate.getDateTime(now));
        m.set(12, ISODate.getDateTime(now));
        ctx.put(ContextConstants.REQUEST.toString(), m);
        cfg.put("mandatory", "7 12");
        int action = prepare(1L, ctx);
        assertEquals(PREPARED | NO_JOIN | READONLY, action);
        Result rc = ctx.getResult();
        assertFalse(rc.hasInfo());
        assertFalse(rc.hasWarnings());
        assertFalse(rc.hasFailures());
    }

    @Test
    public void testInvalidTimestamp () {
        Date now = new Date();
        Context ctx = new Context();
        ISOMsg m = new ISOMsg();
        m.set(7, ISODate.getDateTime(now));
        m.set(12, "*");
        ctx.put(ContextConstants.REQUEST.toString(), m);
        cfg.put("mandatory", "TRANSMISSION_TIMESTAMP TRANSACTION_TIMESTAMP");
        int action = prepare(1L, ctx);
        // ctx.dump (System.out, "");
        assertEquals(ABORTED | NO_JOIN | READONLY, action);
        Result rc = ctx.getResult();
        assertFalse(rc.hasInfo());
        assertFalse(rc.hasWarnings());
        assertTrue(rc.hasFailures());
        assertEquals(1, rc.failureList().size());
        assertEquals(CMF.INVALID_FIELD, rc.failure().getIrc());
        assertEquals("Invalid TRANSACTION_TIMESTAMP '*'", rc.failure().getMessage());
    }

    @Test
    public void testGenericFields () {
        Context ctx = new Context();
        ISOMsg m = new ISOMsg();
        m.set(48, "Mandatory field 48");
        m.set(60, "Optional field");
        ctx.put(ContextConstants.REQUEST.toString(), m);
        cfg.put("mandatory", "48");
        cfg.put("optional", "60");
        int action = prepare(1L, ctx);
        assertEquals(PREPARED | NO_JOIN | READONLY, action);
        Result rc = ctx.getResult();
        assertFalse(rc.hasInfo());
        assertFalse(rc.hasWarnings());
        assertFalse(rc.hasFailures());
    }

    @Test
    public void testRepeatedOptionalProperties () throws Exception {
        Element participant = new Element("participant");
        participant.addContent(new Element("property").setAttribute("name", "optional")
            .setAttribute("value", "48,60"));
        participant.addContent(new Element("property").setAttribute("name", "optional")
            .setAttribute("value", "60,61"));
        cfg = new SimpleConfigurationFactory().getConfiguration(participant);
        Context ctx = new Context();
        ISOMsg m = new ISOMsg();
        m.set(48, "First list");
        m.set(60, "Both lists");
        m.set(61, "Second list");
        ctx.put(ContextConstants.REQUEST.toString(), m);

        assertEquals(PREPARED | NO_JOIN | READONLY, prepare(1L, ctx));
        assertFalse(ctx.getResult().hasFailures());

        m.set(62, "Undeclared field");
        Context extra = new Context();
        extra.put(ContextConstants.REQUEST.toString(), m);
        assertEquals(ABORTED | NO_JOIN | READONLY, prepare(2L, extra));
        assertEquals(CMF.EXTRA_FIELD, extra.getResult().failure().getIrc());
    }

    @Test
    public void testRepeatedMandatoryProperties () throws Exception {
        Element participant = new Element("participant");
        participant.addContent(new Element("property").setAttribute("name", "mandatory")
            .setAttribute("value", "48"));
        participant.addContent(new Element("property").setAttribute("name", "mandatory")
            .setAttribute("value", "60"));
        cfg = new SimpleConfigurationFactory().getConfiguration(participant);
        Context missing = new Context();
        ISOMsg m = new ISOMsg();
        m.set(48, "First list");
        missing.put(ContextConstants.REQUEST.toString(), m);

        assertEquals(ABORTED | NO_JOIN | READONLY, prepare(1L, missing));
        assertEquals(1, missing.getResult().failureList().size());
        assertEquals(CMF.MISSING_FIELD, missing.getResult().failure().getIrc());
        assertEquals("60", missing.getResult().failure().getMessage());

        m.set(60, "Second list");
        Context complete = new Context();
        complete.put(ContextConstants.REQUEST.toString(), m);
        assertEquals(PREPARED | NO_JOIN | READONLY, prepare(2L, complete));
        assertFalse(complete.getResult().hasFailures());
    }

    @Test
    public void testConditionalRuleRequiresCompanion () {
        cfg.put("optional", "5:50 6:51");
        ISOMsg m = new ISOMsg();
        m.set(5, "000000001000");
        Context ctx = new Context();
        ctx.put(ContextConstants.REQUEST.toString(), m);
        assertEquals(ABORTED | NO_JOIN | READONLY, prepare(1L, ctx));
        assertEquals(1, ctx.getResult().failureList().size());
        assertEquals(CMF.MISSING_FIELD, ctx.getResult().failure().getIrc());
        assertEquals("50 (required by 5)", ctx.getResult().failure().getMessage());

        m.set(50, "840");
        Context ok = new Context();
        ok.put(ContextConstants.REQUEST.toString(), m);
        assertEquals(PREPARED | NO_JOIN | READONLY, prepare(2L, ok));
        assertFalse(ok.getResult().hasFailures());

        // companion alone is fine, trigger absent means no rule and no extra field
        ISOMsg alone = new ISOMsg();
        alone.set(51, "840");
        Context noTrigger = new Context();
        noTrigger.put(ContextConstants.REQUEST.toString(), alone);
        assertEquals(PREPARED | NO_JOIN | READONLY, prepare(3L, noTrigger));
        assertFalse(noTrigger.getResult().hasFailures());
    }

    @Test
    public void testConditionalRuleAllAndAnyOf () {
        cfg.put("optional", "48:48.1|48.2:48.3");
        ISOMsg m = new ISOMsg();
        m.set("48.3", "C");
        Context missingAny = new Context();
        missingAny.put(ContextConstants.REQUEST.toString(), m);
        assertEquals(ABORTED | NO_JOIN | READONLY, prepare(1L, missingAny));
        assertEquals(1, missingAny.getResult().failureList().size());
        assertEquals("48.1|48.2 (required by 48)", missingAny.getResult().failure().getMessage());

        m.set("48.2", "B");
        Context ok = new Context();
        ok.put(ContextConstants.REQUEST.toString(), m);
        assertEquals(PREPARED | NO_JOIN | READONLY, prepare(2L, ok));
        assertFalse(ok.getResult().hasFailures());

        m.unset("48.3");
        Context missingAll = new Context();
        missingAll.put(ContextConstants.REQUEST.toString(), m);
        assertEquals(ABORTED | NO_JOIN | READONLY, prepare(3L, missingAll));
        assertEquals("48.3 (required by 48)", missingAll.getResult().failure().getMessage());
    }

    @Test
    public void testConditionalRuleRepeatedTrigger () {
        cfg.put("optional", "48 48:48.1 48:48.2");
        ISOMsg m = new ISOMsg();
        m.set("48.1", "A");
        m.set("48.2", "B");
        Context ctx = new Context();
        ctx.put(ContextConstants.REQUEST.toString(), m);
        assertEquals(PREPARED | NO_JOIN | READONLY, prepare(1L, ctx));
        assertFalse(ctx.getResult().hasFailures());
    }

    @Test
    public void testConditionalRuleInMandatory () {
        cfg.put("mandatory", "5:50");
        Context ctx = new Context();
        ctx.put(ContextConstants.REQUEST.toString(), new ISOMsg());
        assertEquals(ABORTED | NO_JOIN | READONLY, prepare(1L, ctx));
        assertEquals(1, ctx.getResult().failureList().size());
        assertEquals("5", ctx.getResult().failure().getMessage());
    }

    @Test
    public void testMalformedRulesRejectedAtConfiguration () {
        for (String bad : new String[] { "5:", ":", "::", "5::50", "48:|48.2", "48:48.1||48.2" }) {
            cfg.put("optional", bad);
            ConfigurationException e = assertThrows(ConfigurationException.class, () -> cf.setConfiguration(cfg), bad);
            assertTrue(e.getMessage().contains("'" + bad + "'"), e.getMessage());
        }
    }

    @Test
    public void testEmptyRepeatedLists () {
        cfg.put("mandatory", new String[] { "", " " });
        cfg.put("optional", new String[] { "", "60", "" });
        Context ctx = new Context();
        ISOMsg m = new ISOMsg();
        m.set(60, "Optional field");
        ctx.put(ContextConstants.REQUEST.toString(), m);

        assertEquals(PREPARED | NO_JOIN | READONLY, prepare(1L, ctx));
        assertFalse(ctx.getResult().hasFailures());
    }

    @Test
    public void testGenericFieldsOptionalNotPresent () {
        Context ctx = new Context();
        ISOMsg m = new ISOMsg();
        m.set(48, "Mandatory field 48");
        ctx.put(ContextConstants.REQUEST.toString(), m);
        cfg.put("mandatory", "48");
        cfg.put("optional", "60");
        int action = prepare(1L, ctx);
        assertEquals(PREPARED | NO_JOIN | READONLY, action);
        Result rc = ctx.getResult();
        assertFalse(rc.hasInfo());
        assertFalse(rc.hasWarnings());
        assertFalse(rc.hasFailures());
    }

    @Test
    public void testGenericFieldsExtraPresent () {
        Context ctx = new Context();
        ISOMsg m = new ISOMsg();
        m.set(48, "Mandatory field 48");
        m.set(60, "Extra field 60");
        ctx.put(ContextConstants.REQUEST.toString(), m);
        cfg.put("mandatory", "48");
        int action = prepare(1L, ctx);
        // ctx.dump (System.out, "");
        assertEquals(ABORTED | NO_JOIN | READONLY, action);
        Result rc = ctx.getResult();
        assertFalse(rc.hasInfo());
        assertFalse(rc.hasWarnings());
        assertTrue(rc.hasFailures());
        assertEquals(CMF.EXTRA_FIELD, rc.failure().getIrc());
    }

    @Test
    public void testPDC () {
        Context ctx = new Context();
        ISOMsg m = new ISOMsg();
        m.set(22, new byte[16]);
        ctx.put(ContextConstants.REQUEST.toString(), m);
        cfg.put("mandatory", "POS_DATA_CODE");
        int action = prepare(1L, ctx);
        assertEquals(PREPARED | NO_JOIN | READONLY, action);
        Result rc = ctx.getResult();
        assertFalse(rc.hasInfo());
        assertFalse(rc.hasWarnings());
        assertFalse(rc.hasFailures());
    }

    @Test
    public void testCaptureDate () {
        Context ctx = new Context();
        ISOMsg m = new ISOMsg();
        m.set(17, "0101");
        ctx.put(ContextConstants.REQUEST.toString(), m);
        cfg.put("mandatory", "CAPTURE_DATE");
        int action = prepare(1L, ctx);
        assertEquals(PREPARED | NO_JOIN | READONLY, action);
        Result rc = ctx.getResult();
        assertFalse(rc.hasInfo());
        assertFalse(rc.hasWarnings());
        assertFalse(rc.hasFailures());
    }
    @Test
    public void testAmounts () throws ISOException {
        Context ctx = new Context();
        ISOMsg m = new ISOMsg();
        ISOAmount local = new ISOAmount(4, 858, new BigDecimal("290.00"));
        ISOAmount settlement = new ISOAmount (5, 840, new BigDecimal("10.00"));
        m.set(local);
        m.set(settlement);

        ctx.put(ContextConstants.REQUEST.toString(), m);
        cfg.put("mandatory", "AMOUNT");
        int action = prepare(1L, ctx);
        assertEquals(PREPARED | NO_JOIN | READONLY, action);
        Result rc = ctx.getResult();
        assertFalse(rc.hasInfo());
        assertFalse(rc.hasWarnings());
        assertFalse(rc.hasFailures());
        assertEquals(local, ctx.get(ContextConstants.LOCAL_AMOUNT.toString()));
        assertEquals(settlement, ctx.get(ContextConstants.AMOUNT.toString()));
    }

    @Test
    public void testOriginalDataElements () throws ISOException {
        Context ctx = new Context();
        ISOMsg m = new ISOMsg();
        Date now = new Date();
        m.set(56, "0200000000000001" + ISODate.formatDate(now, "yyyyMMddHHmmss"));
        ctx.put(ContextConstants.REQUEST.toString(), m);
        cfg.put("mandatory", "ORIGINAL_DATA_ELEMENTS");
        int action = prepare(1L, ctx);
        assertEquals(PREPARED | NO_JOIN | READONLY, action);
        Result rc = ctx.getResult();
        assertFalse(rc.hasInfo());
        assertFalse(rc.hasWarnings());
        assertFalse(rc.hasFailures());
        assertEquals("0200", ctx.get(ContextConstants.ORIGINAL_MTI.toString()));
        assertEquals("000000000001", ctx.get(ContextConstants.ORIGINAL_STAN.toString()));
        assertEquals(now.getTime()/1000, ((Date) ctx.get(ContextConstants.ORIGINAL_TIMESTAMP.toString())).getTime()/1000);
    }
    private Context prepareWith (ISOMsg m) {
        Context ctx = new Context();
        ctx.put(ContextConstants.REQUEST.toString(), m);
        prepare(1L, ctx);
        return ctx;
    }

    private static void assertInvalidField (Context ctx, String field) {
        Result rc = ctx.getResult();
        assertTrue(rc.hasFailures(), field);
        assertEquals(1, rc.failureList().size(), rc.failureList().toString());
        assertEquals(CMF.INVALID_FIELD, rc.failure().getIrc());
        assertEquals(field, rc.failure().getMessage());
    }

    @Test
    public void testFieldPattern () {
        cfg.put("mandatory", "42");
        cfg.put("pattern.42", "[0-9A-Z ]{15}");
        ISOMsg m = new ISOMsg();
        m.set(42, "MERCHANT 000001");
        assertFalse(prepareWith(m).getResult().hasFailures());

        m.set(42, "merchant-000001");
        assertInvalidField(prepareWith(m), "42");

        m.set(42, "MERCHANT 000001X"); // whole value must match
        assertInvalidField(prepareWith(m), "42");
    }

    @Test
    public void testSubfieldPattern () {
        cfg.put("optional", "43 43.1 43.2");
        cfg.put("pattern.43.1", "[A-Za-z ]+");
        ISOMsg m = new ISOMsg();
        m.set("43.1", "ACME STORE");
        m.set("43.2", "Montevideo 1");
        assertFalse(prepareWith(m).getResult().hasFailures());

        m.set("43.1", "ACME\u0000STORE");
        assertInvalidField(prepareWith(m), "43.1");
    }

    @Test
    public void testPatternOnAbsentOptionalField () {
        cfg.put("mandatory", "11");
        cfg.put("optional", "42 43.1");
        cfg.put("pattern.42", "[0-9]{15}");
        cfg.put("pattern.43.1", "[A-Z]+");
        cfg.put("printable", "42 43");
        ISOMsg m = new ISOMsg();
        m.set(11, "000001");
        assertFalse(prepareWith(m).getResult().hasFailures());
    }

    @Test
    public void testPrintable () {
        cfg.put("optional", "41 42 43");
        cfg.put("printable", "41, 42 43");
        String[] bad = { "\u0000", "\t", "\n", "\u007F", "\u0085" };
        for (String field : new String[] { "41", "42", "43" }) {
            for (String c : bad) {
                ISOMsg m = new ISOMsg();
                m.set(field, "AB" + c + "CD");
                Context ctx = prepareWith(m);
                assertInvalidField(ctx, field);
            }
        }
        ISOMsg m = new ISOMsg();
        m.set(41, "TERM 001");
        m.set(42, "MERCHANT-1 #$%~");
        m.set(43, "Caf\u00e9 Espa\u00f1a \u00c1\u00fc\u00df Montevideo UY");
        assertFalse(prepareWith(m).getResult().hasFailures());
    }

    @Test
    public void testTidAndMidRejectTab () {
        cfg.put("mandatory", "TID");
        ISOMsg m = new ISOMsg();
        m.set(41, "0001\t");
        Context ctx = prepareWith(m);
        assertEquals(CMF.INVALID_FIELD, ctx.getResult().failure().getIrc());

        cfg.put("mandatory", "MID");
        m = new ISOMsg();
        m.set(42, "000000001\t");
        ctx = prepareWith(m);
        assertEquals(CMF.INVALID_FIELD, ctx.getResult().failure().getIrc());
    }

    @Test
    public void testTidAndMidKeepLengthLimits () {
        cfg.put("mandatory", "MID, TID");
        ISOMsg m = new ISOMsg();
        m.set(41, "12345678901234567");
        m.set(42, "1234567890123456");
        assertEquals(2, prepareWith(m).getResult().failureList().size());
    }

    @Test
    public void testBadPatternRejectedAtConfiguration () {
        cfg.put("pattern.42", "[0-9");
        ConfigurationException e = assertThrows(ConfigurationException.class, () -> cf.setConfiguration(cfg));
        assertTrue(e.getMessage().contains("pattern.42"), e.getMessage());
    }
    // DE-43 dataset paths in cmfv3: TLV dataset 0x01 (0x80 name, 0x82 city) and DBM dataset 0x71 (2 name, 4 city)
    private static final String TLV_NAME = "43.0x01.0x80";
    private static final String TLV_CITY = "43.0x01.0x82";
    private static final String DBM_NAME = "43.0x71.2";
    private static final String DBM_CITY = "43.0x71.4";
    private static final String[] CONTROLS = { "\u0000", "\t", "\n", "\u007F", "\u0085" };

    private static ISOMsg cmf (String packagerConfig) throws ISOException {
        ISOMsg m = new ISOMsg("2100");
        m.setPackager(new GenericPackager(packagerConfig));
        return m;
    }

    private static ISOMsg cmfv3 () throws ISOException {
        return cmf("jar:packager/cmfv3.xml");
    }

    private static byte[] latin1 (String s) {
        return s.getBytes(StandardCharsets.ISO_8859_1);
    }

    /** Packs and unpacks {@code m} with its own packager, as a station would receive it. */
    private static ISOMsg wire (ISOMsg m) throws ISOException {
        byte[] b = m.pack();
        ISOMsg u = new ISOMsg();
        u.setPackager(m.getPackager());
        u.unpack(b);
        return u;
    }

    private static ISOMsg de43 (String name, String city) throws ISOException {
        ISOMsg m = cmfv3();
        m.set(TLV_NAME, latin1(name));
        m.set(TLV_CITY, latin1(city));
        m.set(DBM_NAME, name);
        m.set(DBM_CITY, city);
        return wire(m);
    }

    @Test
    public void testDatasetElementsPrintable () throws ISOException {
        cfg.put("optional", "43");
        cfg.put("printable", String.join(" ", TLV_NAME, TLV_CITY, DBM_NAME, DBM_CITY));
        assertFalse(prepareWith(de43("ACME MARKET", "MONTEVIDEO")).getResult().hasFailures());
        assertFalse(prepareWith(de43("CAFÉ", "Montevideo")).getResult().hasFailures());
        for (String c : CONTROLS) {
            for (String path : new String[] { TLV_NAME, DBM_NAME }) {
                ISOMsg m = de43("ACME MARKET", "MONTEVIDEO");
                ISOMsg bad = cmfv3();
                bad.set(TLV_NAME, latin1(path.equals(TLV_NAME) ? "AC" + c + "ME" : "ACME"));
                bad.set(TLV_CITY, latin1(m.findValue(DBM_CITY).orElseThrow().toString()));
                bad.set(DBM_NAME, path.equals(DBM_NAME) ? "AC" + c + "ME" : "ACME");
                bad.set(DBM_CITY, "MONTEVIDEO");
                assertInvalidField(prepareWith(wire(bad)), path);
            }
            for (String path : new String[] { TLV_CITY, DBM_CITY }) {
                ISOMsg bad = cmfv3();
                bad.set(TLV_NAME, latin1("ACME"));
                bad.set(TLV_CITY, latin1(path.equals(TLV_CITY) ? "MONTE" + c + "VIDEO" : "MONTEVIDEO"));
                bad.set(DBM_NAME, "ACME");
                bad.set(DBM_CITY, path.equals(DBM_CITY) ? "MONTE" + c + "VIDEO" : "MONTEVIDEO");
                assertInvalidField(prepareWith(wire(bad)), path);
            }
        }
    }

    @Test
    public void testWholeDatasetFieldPrintable () throws ISOException {
        cfg.put("optional", "43");
        cfg.put("printable", "43");
        assertFalse(prepareWith(de43("CAFÉ", "Montevideo")).getResult().hasFailures());
        for (String c : CONTROLS) {
            assertInvalidField(prepareWith(de43("AC" + c + "ME", "MONTEVIDEO")), "43");
            ISOMsg dbmOnly = cmfv3();
            dbmOnly.set(DBM_CITY, "MONTE" + c + "VIDEO");
            assertInvalidField(prepareWith(wire(dbmOnly)), "43");
        }
    }

    @Test
    public void testLegacyCompositePrintable () throws ISOException {
        cfg.put("optional", "43");
        cfg.put("printable", "43 43.2 43.4");
        ISOMsg m = cmf("jar:packager/cmf.xml");
        m.set("43.2", "CAFÉ");
        m.set("43.4", "Montevideo");
        assertFalse(prepareWith(wire(m)).getResult().hasFailures());

        cfg.put("printable", "43.4");
        m.set("43.4", "Monte\u0000video");
        assertInvalidField(prepareWith(wire(m)), "43.4");

        cfg.put("printable", "43");
        assertInvalidField(prepareWith(wire(m)), "43");
    }

    @Test
    public void testDatasetElementPattern () throws ISOException {
        cfg.put("optional", "43");
        cfg.put("pattern." + TLV_CITY, "[A-Z ]{1,13}");
        cfg.put("pattern." + DBM_CITY, "[A-Z ]{1,13}");
        assertFalse(prepareWith(de43("ACME", "MONTEVIDEO")).getResult().hasFailures());

        ISOMsg tlvBad = cmfv3();
        tlvBad.set(TLV_CITY, latin1("Montevideo"));
        assertInvalidField(prepareWith(wire(tlvBad)), TLV_CITY);

        ISOMsg dbmBad = cmfv3();
        dbmBad.set(DBM_CITY, "MONTEVIDEO URUGUAY"); // whole value must match
        assertInvalidField(prepareWith(wire(dbmBad)), DBM_CITY);
    }

    @Test
    public void testRepeatedDatasetElement () throws ISOException {
        cfg.put("optional", "43");
        cfg.put("printable", TLV_NAME);
        ISOMsg m = cmfv3();
        m.set(TLV_NAME, latin1("ACME"));
        ISODataset tlv = (ISODataset) ((ISODatasetField) m.getComponent(43)).getDataset(0x01);
        tlv.addElement(0x80, new ISOBinaryField(0x80, latin1("AC\u0000ME")), false);
        ISOMsg u = wire(m);
        assertEquals(2, u.findDatasetElements(TLV_NAME).size());
        assertInvalidField(prepareWith(u), TLV_NAME);
    }

    @Test
    public void testConstructedElementFailsClosed () throws ISOException {
        cfg.put("optional", "43");
        cfg.put("printable", "43");
        ISOMsg m = cmfv3();
        m.set(TLV_NAME, latin1("ACME"));
        m.set("43.0x01.0xA0", ISOUtil.hex2byte("8003414243")); // constructed, child 0x80 "ABC"
        ISOMsg u = wire(m);
        assertTrue(u.findDatasetElements("43.0x01.0xA0").get(0).isConstructed());
        assertInvalidField(prepareWith(u), "43");

        cfg.put("printable", "");
        cfg.put("pattern.43.0x01.0xA0", ".*");
        assertInvalidField(prepareWith(u), "43.0x01.0xA0");

        // primitive siblings are still checked normally
        cfg = new SimpleConfiguration();
        cfg.put("optional", "43");
        cfg.put("printable", TLV_NAME);
        assertFalse(prepareWith(u).getResult().hasFailures());
    }

    @Test
    public void testAbsentDatasetFieldPasses () throws ISOException {
        cfg.put("mandatory", "11");
        cfg.put("optional", "43");
        cfg.put("printable", "43 " + TLV_NAME + " " + DBM_NAME);
        cfg.put("pattern." + DBM_CITY, "[A-Z]+");
        ISOMsg m = cmfv3();
        m.set(11, "000000000001");
        assertFalse(prepareWith(wire(m)).getResult().hasFailures());

        // DE-43 present, addressed element absent
        ISOMsg other = cmfv3();
        other.set(11, "000000000001");
        other.set(TLV_CITY, latin1("MONTEVIDEO"));
        assertFalse(prepareWith(wire(other)).getResult().hasFailures());
    }

    @Test
    public void testMalformedPathsRejectedAtConfiguration () {
        cfg.put("printable", "43.0x7G.2");
        ConfigurationException e = assertThrows(ConfigurationException.class, () -> cf.setConfiguration(cfg));
        assertTrue(e.getMessage().contains("printable"), e.getMessage());

        cfg.put("printable", "");
        cfg.put("pattern.43..2", ".*");
        e = assertThrows(ConfigurationException.class, () -> cf.setConfiguration(cfg));
        assertTrue(e.getMessage().contains("pattern.43..2"), e.getMessage());
    }
    @ParameterizedTest
    @CsvSource({
        "APPROVAL_CODE,38,00AB12", "RRN,37,000000123456", "STAN,11,000123",
        "STAN,11,000000123456"
    })
    public void correlationNamesExtractStrings(String name, int field, String value) {
        cfg.put("mandatory", name);
        ISOMsg m = new ISOMsg();
        m.set(field, value);
        Context ctx = correlationContext(m);
        assertEquals(PREPARED | NO_JOIN | READONLY, prepare(1L, ctx));
        assertEquals(value, ctx.getString(name));
    }

    @Test
    public void correlationCodesPreservePaddingAndCase() {
        cfg.put("mandatory", "APPROVAL_CODE RRN");
        ISOMsg m = new ISOMsg();
        m.set(38, "a123  ");
        m.set(37, "000abc      ");
        Context ctx = correlationContext(m);
        assertEquals(PREPARED | NO_JOIN | READONLY, prepare(1L, ctx));
        assertEquals("a123  ", ctx.getString("APPROVAL_CODE"));
        assertEquals("000abc      ", ctx.getString("RRN"));
    }

    @ParameterizedTest
    @ValueSource(strings = {"APPROVAL_CODE", "RRN", "STAN", "LIFECYCLE_ID"})
    public void correlationNamesRespectPresence(String name) {
        cfg.put("optional", name);
        Context optional = correlationContext(new ISOMsg());
        assertEquals(PREPARED | NO_JOIN | READONLY, prepare(1L, optional));
        assertFalse(optional.hasKey(name));
        cfg.put("mandatory", name);
        Context mandatory = correlationContext(new ISOMsg());
        assertEquals(ABORTED | NO_JOIN | READONLY, prepare(1L, mandatory));
        assertEquals(CMF.MISSING_FIELD, mandatory.getResult().failure().getIrc());
        assertEquals(name, mandatory.getResult().failure().getMessage());
    }

    @ParameterizedTest
    @CsvSource({"APPROVAL_CODE,38,6", "RRN,37,12", "STAN,11,12"})
    public void correlationNamesRejectMalformedValues(String name, int field, int max) {
        cfg.put("optional", name);
        for (String value : new String[] {"", " ", "1".repeat(max + 1), "12\n", "12\t", "12é", "12!"}) {
            ISOMsg m = new ISOMsg();
            m.set(field, value);
            Context ctx = correlationContext(m);
            assertEquals(ABORTED | NO_JOIN | READONLY, prepare(1L, ctx), name + " rejects malformed content");
            assertEquals(CMF.INVALID_FIELD, ctx.getResult().failure().getIrc());
            assertEquals(name, ctx.getResult().failure().getMessage(), "does not disclose the value");
            assertFalse(ctx.hasKey(name));
        }
        ISOMsg binary = new ISOMsg();
        binary.set(field, new byte[] {0x12, 0x34});
        Context ctx = correlationContext(binary);
        assertEquals(ABORTED | NO_JOIN | READONLY, prepare(1L, ctx));
        assertEquals(CMF.INVALID_FIELD, ctx.getResult().failure().getIrc());
    }

    @Test
    public void stanRejectsLettersAndNumericRulesRemainPresenceOnly() {
        ISOMsg m = new ISOMsg();
        m.set(11, "ABC123");
        cfg.put("mandatory", "STAN");
        Context invalid = correlationContext(m);
        assertEquals(ABORTED | NO_JOIN | READONLY, prepare(1L, invalid));
        cfg.put("mandatory", "11");
        Context numeric = correlationContext(m);
        assertEquals(PREPARED | NO_JOIN | READONLY, prepare(1L, numeric));
        assertFalse(numeric.hasKey("STAN"));
    }

    @Test
    public void correlationNameStillHonorsConfiguredContentPattern() {
        cfg.put("mandatory", "APPROVAL_CODE");
        cfg.put("pattern.38", "[0-9]{6}");
        ISOMsg m = new ISOMsg();
        m.set(38, "ABC123");
        Context ctx = correlationContext(m);
        assertEquals(ABORTED | NO_JOIN | READONLY, prepare(1L, ctx));
        assertEquals(CMF.INVALID_FIELD, ctx.getResult().failure().getIrc());
    }

    @Test
    public void lifecycleNameParsesBinaryAndUnpackedCmfComposite() throws Exception {
        cfg.put("mandatory", "LIFECYCLE_ID");
        LifeCycleId original = LifeCycleId.builder()
            .supportIndicator('1').traceId("000ABC").sequenceNumber(12).authToken(3456).build();
        ISOMsg m = new ISOMsg("2100");
        m.set(21, original.pack());
        Context binary = correlationContext(m);
        assertEquals(PREPARED | NO_JOIN | READONLY, prepare(1L, binary));
        LifeCycleId parsed = binary.get("LIFECYCLE_ID");
        assertArrayEquals(original.pack(), parsed.pack());

        m.setPackager(new GenericPackager("jar:packager/cmfv3.xml"));
        ISOMsg decoded = new ISOMsg();
        decoded.setPackager(m.getPackager());
        decoded.unpack(m.pack());
        assertTrue(decoded.getComponent(21) instanceof ISOMsg);
        Context composite = correlationContext(decoded);
        assertEquals(PREPARED | NO_JOIN | READONLY, prepare(1L, composite));
        parsed = composite.get("LIFECYCLE_ID");
        assertArrayEquals(original.pack(), parsed.pack());
    }

    @Test
    public void lifecycleNameRejectsMalformedLengthTextAndBcd() {
        cfg.put("optional", "LIFECYCLE_ID");
        byte[] valid = LifeCycleId.builder().supportIndicator('1').traceId("ABC").build().pack();
        byte[] badText = valid.clone();
        badText[1] = 10;
        byte[] badBcd = valid.clone();
        badBcd[18] = (byte) 0xfa;
        for (byte[] value : new byte[][] {new byte[0], new byte[18], new byte[20], badText, badBcd}) {
            ISOMsg m = new ISOMsg();
            m.set(21, value);
            Context ctx = correlationContext(m);
            assertEquals(ABORTED | NO_JOIN | READONLY, prepare(1L, ctx));
            assertEquals(CMF.INVALID_FIELD, ctx.getResult().failure().getIrc());
            assertEquals("LIFECYCLE_ID", ctx.getResult().failure().getMessage());
            assertFalse(ctx.hasKey("LIFECYCLE_ID"));
        }
    }

    private static Context correlationContext(ISOMsg m) {
        Context ctx = new Context();
        ctx.put(ContextConstants.REQUEST.toString(), m);
        return ctx;
    }

}
