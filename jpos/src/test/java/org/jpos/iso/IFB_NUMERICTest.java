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

package org.jpos.iso;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.io.ByteArrayInputStream;

import org.junit.jupiter.api.Test;

/**
 * @author joconnor
 */
public class IFB_NUMERICTest {
    @Test
    public void testPack() throws Exception
    {
        ISOField field = new ISOField(12, "1234");
        IFB_NUMERIC packager = new IFB_NUMERIC(10, "Should be 0000001234", true);
        TestUtils.assertEquals(new byte[] {0x00, 0x00, 0x00, 0x12, 0x34}, packager.pack(field));
    }

    @Test
    public void testUnpack() throws Exception
    {
        byte[] raw = new byte[] {0x00, 0x00, 0x00, 0x12, 0x34};
        IFB_NUMERIC packager = new IFB_NUMERIC(10, "Should be 0000001234", true);
        ISOField field = new ISOField(12);
        packager.unpack(field, raw, 0);
        assertEquals("0000001234", (String) field.getValue());
    }

    @Test
    public void testReversability() throws Exception
    {
        String origin = "1234567890";
        ISOField f = new ISOField(12, origin);
        IFB_NUMERIC packager = new IFB_NUMERIC(10, "Should be 1234567890", true);

        ISOField unpack = new ISOField(12);
        packager.unpack(unpack, packager.pack(f), 0);
        assertEquals(origin, (String) unpack.getValue());
    }

    @Test
    public void testUnpackRejectsNibblesAboveNine() {
        IFB_NUMERIC packager = new IFB_NUMERIC(10, "nibbles", true);
        for (int n = 0xA; n <= 0xF; n++) {
            byte[] raw = new byte[] {0x00, 0x00, 0x00, 0x12, (byte) (0x30 | n)};
            assertThrows(ISOException.class, () -> packager.unpack(new ISOField(12), raw, 0));
            assertThrows(ISOException.class,
              () -> packager.unpack(new ISOField(12), new ByteArrayInputStream(raw)));
        }
    }

    @Test
    public void testUnpackRejectsNibblesAboveNineAfterSetPad() {
        IFB_NUMERIC packager = new IFB_NUMERIC();
        packager.setLength(4);
        packager.setPad(false);
        assertThrows(ISOException.class,
          () -> packager.unpack(new ISOField(12), new byte[] {0x1E, 0x34}, 0));
    }

    @Test
    public void testUnpackIgnoresPaddingNibble() throws Exception {
        // odd length, left padded: the leading pad nibble is not part of the value
        IFB_NUMERIC packager = new IFB_NUMERIC(3, "pad", true);
        ISOField field = new ISOField(12);
        packager.unpack(field, new byte[] {(byte) 0xF1, 0x23}, 0);
        assertEquals("123", field.getValue());
    }

    @Test
    public void testAmount2003RejectsExponentNibble() {
        IFB_AMOUNT2003 packager = new IFB_AMOUNT2003();
        packager.setLength(16);
        packager.setPad(true);
        byte[] raw = ISOUtil.hex2byte("84020000000001E5");
        assertThrows(ISOException.class, () -> packager.unpack(packager.createComponent(4), raw, 0));
    }
}
