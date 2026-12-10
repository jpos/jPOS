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

import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class ISOUtilConvertersTest {
    @Test
    void ebcdicUsesEncodedLengthAndRetainsNul() {
        assertArrayEquals(new byte[] {(byte) 0xc1, 0x3f, (byte) 0xc2}, ISOUtil.asciiToEbcdic("A😀B"));
        assertArrayEquals(new byte[] {(byte) 0xc1, 0}, ISOUtil.asciiToEbcdic("A\0"));
        byte[] target = {9, 9, 9, 9, 9};
        ISOUtil.asciiToEbcdic("A😀B", target, 1);
        assertArrayEquals(new byte[] {9, (byte) 0xc1, 0x3f, (byte) 0xc2, 9}, target);
    }

    @Test
    void hexReadsCharactersNotEncodedBytes() {
        for (Charset c : new Charset[] {null, StandardCharsets.UTF_16BE, Charset.forName("IBM1047")})
            assertArrayEquals(new byte[] {0x41}, ISOUtil.hex2byte("41", c));
        assertArrayEquals(new byte[] {0x0a, (byte) 0xbc}, ISOUtil.hex2byte("aBc"));
        assertThrows(IllegalArgumentException.class, () -> ISOUtil.hex2byte("0G"));
        assertThrows(IllegalArgumentException.class, () -> ISOUtil.hex2byte("４１"));
        assertArrayEquals(new byte[] {0x41}, ISOUtil.hex2byte(new byte[] {'G', '4', '1', 'G'}, 1, 1));
        assertThrows(IllegalArgumentException.class, () -> ISOUtil.hex2byte(new byte[] {'0', 'G'}, 0, 1));
    }

    @Test
    void bcdRejectsBeforeWritingAndPreservesLegacyOrAndFill() {
        byte[] target = {(byte) 0x80};
        assertThrows(IndexOutOfBoundsException.class, () -> ISOUtil.str2bcd("1234", false, target, 0));
        assertArrayEquals(new byte[] {(byte) 0x80}, target);
        byte[] enough = {(byte) 0x80, 0};
        assertThrows(IllegalArgumentException.class, () -> ISOUtil.str2bcd("123F", false, enough, 0));
        assertArrayEquals(new byte[] {(byte) 0x80, 0}, enough);
        assertArrayEquals(new byte[] {(byte) 0x92}, ISOUtil.str2bcd("12", false, target, 0));
        assertArrayEquals(new byte[] {0x1d, 0x20}, ISOUtil.str2bcd("1=2", false));
        assertArrayEquals(new byte[] {(byte) 0xf2}, ISOUtil.str2bcd("12", true, (byte) 0xf));
        assertThrows(IllegalArgumentException.class, () -> ISOUtil.str2bcd("12F", false, (byte) 0xf));
    }

    @Test
    void bcdValidatesOnlyDataNibbles() {
        byte[] bytes = {0x12, 0x3f};
        assertEquals("123", ISOUtil.bcd2str(bytes, 0, 3, false));
        assertThrows(IllegalArgumentException.class, () -> ISOUtil.bcd2str(bytes, 0, 4, false));
        assertEquals("=", ISOUtil.bcd2str(new byte[] {(byte) 0xfd}, 0, 1, true));
    }

    @Test
    void emptySlicesStillValidateNullAndBounds() {
        assertThrows(NullPointerException.class, () -> ISOUtil.hexString(null, 0, 0));
        assertThrows(NullPointerException.class, () -> ISOUtil.bcd2str(null, 0, 0, false));
        assertThrows(NullPointerException.class, () -> ISOUtil.str2bcd("", false, null, 0));
        assertThrows(NullPointerException.class, () -> ISOUtil.hex2byte((byte[])null, 0, 0));
        for (int n : new int[] {-1, Integer.MAX_VALUE}) {
            assertThrows(IndexOutOfBoundsException.class, () -> ISOUtil.hexString(new byte[1], 1, n));
            assertThrows(IndexOutOfBoundsException.class, () -> ISOUtil.hex2byte(new byte[1], 1, n));
            assertThrows(IndexOutOfBoundsException.class, () -> ISOUtil.bcd2str(new byte[1], 1, n, false));
        }
        assertThrows(IndexOutOfBoundsException.class, () -> ISOUtil.hexString(new byte[1], 2, 0));
        assertEquals("", ISOUtil.hexString(new byte[1], 1, 0));
        assertEquals("", ISOUtil.bcd2str(new byte[1], 1, 0, false));
    }
    @Test
    void bcdRoundTripsDigitsAndSeparatorsForBothPaddingDirections() {
        for (String text : new String[] {"", "0", "01", "012", "1234567890", "12=34", "="}) {
            for (boolean left : new boolean[] {false, true}) {
                byte[] packed = ISOUtil.str2bcd(text, left);
                assertEquals(text, ISOUtil.bcd2str(packed, 0, text.length(), left));
            }
        }
    }

    @Test
    void allInvalidDataNibblesAreRejectedButPaddingIsIgnored() {
        for (int nibble : new int[] {10, 11, 12, 14, 15}) {
            byte[] right = {(byte) (0x10 | nibble)};
            byte[] left = {(byte) ((nibble << 4) | 1)};
            assertThrows(IllegalArgumentException.class, () -> ISOUtil.bcd2str(right, 0, 2, false));
            assertThrows(IllegalArgumentException.class, () -> ISOUtil.bcd2str(left, 0, 2, true));
            assertEquals("1", ISOUtil.bcd2str(right, 0, 1, false));
            assertEquals("1", ISOUtil.bcd2str(left, 0, 1, true));
        }
    }

    @Test
    void invalidSourceCharactersNeverModifyDestination() {
        for (String text : new String[] {"12F", "12a", "12 ", "12-", "12\u0661", "12\uff11"}) {
            for (boolean left : new boolean[] {false, true}) {
                byte[] target = {5, 6, 7, 8};
                assertThrows(IllegalArgumentException.class, () -> ISOUtil.str2bcd(text, left, target, 1));
                assertArrayEquals(new byte[] {5, 6, 7, 8}, target);
                assertThrows(IllegalArgumentException.class, () -> ISOUtil.str2bcd(text, left));
                assertThrows(IllegalArgumentException.class, () -> ISOUtil.str2bcd(text, left, (byte) 0xf));
            }
        }
    }

    @Test
    void emptyOperationsHaveTheSameNullAndRangeContracts() {
        assertThrows(NullPointerException.class, () -> ISOUtil.asciiToEbcdic("", null, 0));
        assertThrows(NullPointerException.class, () -> ISOUtil.ebcdicToAscii(null, 0, 0));
        assertThrows(NullPointerException.class, () -> ISOUtil.str2bcd(null, false));
        assertThrows(NullPointerException.class, () -> ISOUtil.hex2byte((String) null, null));
        byte[] target = {1, 2};
        assertSame(target, ISOUtil.str2bcd("", false, target, 2));
        assertArrayEquals(new byte[0], ISOUtil.hex2byte(target, 2, 0));
        for (int offset : new int[] {-1, 3, Integer.MAX_VALUE}) {
            assertThrows(IndexOutOfBoundsException.class, () -> ISOUtil.str2bcd("", false, target, offset));
            assertThrows(IndexOutOfBoundsException.class, () -> ISOUtil.hex2byte(target, offset, 0));
            assertThrows(IndexOutOfBoundsException.class, () -> ISOUtil.bcd2str(target, offset, 0, true));
        }
        assertArrayEquals(new byte[] {1, 2}, target);
    }

}
