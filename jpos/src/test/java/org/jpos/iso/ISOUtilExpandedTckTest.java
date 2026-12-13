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

import java.util.BitSet;
import java.nio.charset.StandardCharsets;
import org.jpos.iso.packager.XMLPackager;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class ISOUtilExpandedTckTest {
    @Test void exactBitmapWidth() throws Exception {
        BitSet b=new BitSet(); b.set(8);
        assertEquals("01",ISOUtil.hexString(ISOUtil.bitSet2byte(b,1)));
        b.set(9); assertThrows(IllegalArgumentException.class,()->ISOUtil.bitSet2byte(b,1));
        assertEquals(16,ISOUtil.bitSet2byte(new BitSet(),16).length);
        assertEquals(8,new IFB_BITMAP(16,"bitmap").pack(new ISOBitMap(-1,new BitSet())).length);
    }
    @Test
    void highestBitSetIndexExceedsOneByte() {
        BitSet fields = new BitSet();
        fields.set(Integer.MAX_VALUE);
        assertThrows(IllegalArgumentException.class, () -> ISOUtil.bitSet2byte(fields, 1));
    }

    @Test
    void bitmapWidthCanExceedIntegerMaxValueInBits() {
        int width = 1 << 28;
        byte[] bitmap = ISOUtil.bitSet2byte(new BitSet(), width);
        assertEquals(width, bitmap.length);
        assertEquals((byte) 0x80, bitmap[0]);
        assertEquals((byte) 0x80, bitmap[8]);
        assertEquals(0, bitmap[width - 1]);
    }

    @Test void accumulatorsValidateBeforeMutation() {
        BitSet b=new BitSet(); b.set(2); b.set(65); BitSet before=(BitSet)b.clone();
        assertThrows(IllegalArgumentException.class,()->ISOUtil.hex2BitSet(b,"40G0".getBytes(StandardCharsets.US_ASCII),64));
        assertEquals(before,b);
        assertSame(b,ISOUtil.hex2BitSet(b,"40".getBytes(StandardCharsets.US_ASCII),64));
        before.set(66); assertEquals(before,b);
        assertSame(b,ISOUtil.byte2BitSet(b,new byte[]{0},64)); assertEquals(before,b);
        assertThrows(NullPointerException.class,()->ISOUtil.byte2BitSet(null,new byte[0],0));
        assertThrows(NullPointerException.class,()->ISOUtil.hex2BitSet(null,new byte[0],0));
        assertThrows(IndexOutOfBoundsException.class,()->ISOUtil.byte2BitSet(b,new byte[]{0},Integer.MAX_VALUE-7));
        assertThrows(IndexOutOfBoundsException.class,()->ISOUtil.hex2BitSet(b,new byte[]{'0'},Integer.MAX_VALUE-3));
        assertThrows(IndexOutOfBoundsException.class,()->ISOUtil.byte2BitSet(b,new byte[0],-1));
        assertThrows(NullPointerException.class,()->ISOUtil.byte2BitSet(b,null,0));
        assertThrows(NullPointerException.class,()->ISOUtil.hex2BitSet(b,null,0));
        assertThrows(IndexOutOfBoundsException.class,()->ISOUtil.hex2BitSet(b,new byte[0],-1));
        assertEquals(before,b);
    }
    @Test void unicodeAndAsciiAreExplicit() {
        assertFalse(ISOUtil.isNumeric("١٢",10)); assertTrue(ISOUtil.isNumericUnicode("١٢",10));
        assertTrue(ISOUtil.isNumeric("aF",16)); assertFalse(ISOUtil.isNumeric("G",16));
        for(String s:new String[]{"CAFÉ7","𐐀"}) {
            assertFalse(ISOUtil.isAlphaNumeric(s)); assertTrue(ISOUtil.isAlphaNumericUnicode(s));
        }
        for(int radix:new int[]{1,37}) {
            assertThrows(IllegalArgumentException.class,()->ISOUtil.isNumeric("",radix));
            assertThrows(IllegalArgumentException.class,()->ISOUtil.isNumericUnicode("",radix));
        }
    }
    @Test void zeroAndSlices() throws Exception {
        for(String s:new String[]{""," 0","0.0","٠"}) assertFalse(ISOUtil.isZero(s));
        assertTrue(ISOUtil.isZero("000"));
        assertThrows(IllegalArgumentException.class,()->ISOUtil.takeFirstN("",-1));
        assertThrows(IllegalArgumentException.class,()->ISOUtil.takeLastN("",-1));
        assertEquals("",ISOUtil.takeFirstN("abc",0)); assertEquals("",ISOUtil.takeLastN("abc",0));
        assertEquals("-007",ISOUtil.takeFirstN("-7",4)); assertEquals("-007",ISOUtil.takeLastN("-7",4));
        assertEquals(" a ",ISOUtil.takeFirstN(" a ",3));
    }
    @Test void exactSignedAmounts() throws Exception {
        assertEquals(" -0.01",ISOUtil.formatAmount(-1,6));
        assertEquals(" -1.00",ISOUtil.formatAmount(-100,6));
        assertEquals("-92233720368547758.08",ISOUtil.formatAmount(Long.MIN_VALUE,21));
        assertEquals("92233720368547758.07",ISOUtil.formatAmount(Long.MAX_VALUE,20));
        assertThrows(ISOException.class,()->ISOUtil.formatAmount(-1,4));
    }
    @Test void indexedElements() {
        assertEquals("",ISOUtil.charDecode("A,",',',1));
        assertNull(ISOUtil.charDecode("A,",',',2)); assertNull(ISOUtil.charDecode("A,",',',-1));
        assertNull(ISOUtil.charDecode("",',',0));
        assertThrows(NullPointerException.class,()->ISOUtil.charDecode(null,',',0));
    }
    @Test void xmlAttributesDecodeEscapesAndUnicode() throws Exception {
        String slash=Character.toString((char)92);
        String[] values={"€","漢","😀",slash+"u20AC",slash+"uD83D"+slash+"uDE00"};
        String[] expected={"€","漢","😀","€","😀"};
        for(int i=0;i<values.length;i++) {
            ISOMsg m=new ISOMsg(); m.setPackager(new XMLPackager());
            m.unpack(("<isomsg><field id=\"48\" value=\""+values[i]+"\"/></isomsg>").getBytes(StandardCharsets.UTF_8));
            assertEquals(expected[i],m.getString(48));
            ISOMsg copy=new ISOMsg(); copy.setPackager(new XMLPackager()); copy.unpack(m.pack());
            assertEquals(expected[i],copy.getString(48));
        }
        assertEquals(slash+"u12G4",ISOUtil.stripUnicode(slash+"u12G4"));
    }
    @Test void integerListsAreAsciiAndBounded() {
        assertArrayEquals(new int[]{2,3,-4},ISOUtil.toIntArray("02 +3 -4"));
        assertArrayEquals(new int[]{Integer.MIN_VALUE,Integer.MAX_VALUE},ISOUtil.toIntArray("-2147483648 2147483647"));
        for(String s:new String[]{"١٢","１２","11 1٢ 41","2147483648","-2147483649"})
            assertThrows(NumberFormatException.class,()->ISOUtil.toIntArray(s));
        assertArrayEquals(new String[]{"١٢"},ISOUtil.toStringArray("١٢"));
    }
}
