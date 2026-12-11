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
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class ISOUtilTckRegressionTest {
    @Test void decimalPadding() throws Exception {
        assertEquals("-0012", ISOUtil.zeropad("-12", 5));
        assertEquals("-0012", ISOUtil.zeropad(-12L, 5));
        assertEquals("9007199254740993", ISOUtil.zeropad(9007199254740993L, 16));
        assertThrows(ISOException.class, () -> ISOUtil.zeropad("0", 0));
        assertInstanceOf(ISOException.class, assertThrows(IllegalArgumentException.class, () -> ISOUtil.zeropad(0L, 0)).getCause());
    }
    @Test void masking() {
        assertEquals("123456_8901=_____", ISOUtil.protect("12345678901=12=34"));
        assertEquals("123456*8901D*****", ISOUtil.protect("12345678901D12D34", '*'));
        for (int n=1; n<=10; n++) assertEquals("_".repeat(n), ISOUtil.protect("1".repeat(n)));
    }
    @Test void maskingPreservesOnlyTrackOneDelimiters() {
        String track = "1234567890123456^NAME^1234";
        assertEquals("123456______3456^____^____", ISOUtil.protect(track));
        assertEquals("123456******3456^****^****", ISOUtil.protect(track, '*'));
        assertEquals("123456______3456=_________", ISOUtil.protect("1234567890123456=NAME^1234"));
    }
    @Test void latinOneBytesCanBeConvertedInPlace() {
        byte[] bytes = {(byte) 0xC1, 0x41};
        ISOUtil.asciiToEbcdic(bytes, bytes, 0);
        assertArrayEquals(new byte[]{0x65, (byte) 0xC1}, bytes);
    }
    @Test void writesAndAtomicValidation() throws Exception {
        for (boolean left : new boolean[] {false,true}) {
            byte[] d = {9, (byte)0xa0, 11, 9};
            ISOUtil.str2hex("123", left, d, 1);
            assertArrayEquals(left ? new byte[] {9,1,0x23,9} : new byte[] {9,0x12,0x30,9}, d);
            d = new byte[] {9,(byte)0xa0,11,9};
            ISOUtil.str2bcd("123", left, d, 1);
            assertArrayEquals(left ? new byte[] {9,1,0x23,9} : new byte[] {9,0x12,0x30,9}, d);
        }
        byte[] d={5,6,7,8};
        assertThrows(IllegalArgumentException.class, () -> HEXInterpreter.RIGHT_PADDED.interpret("12G4", d, 1));
        assertArrayEquals(new byte[] {5,6,7,8}, d);
        assertArrayEquals(new byte[] {(byte)0xf1,0x23}, ISOUtil.str2bcd("123",true,(byte)15));
        assertArrayEquals(new byte[] {0x12,0x3f}, ISOUtil.str2bcd("123",false,(byte)15));
    }
    @Test void emptyAndInvalidSlices() {
        assertEquals("", ISOUtil.byte2hex(new byte[0]));
        assertEquals("", ISOUtil.byte2hex(new byte[1],1,0));
        assertThrows(IndexOutOfBoundsException.class, () -> ISOUtil.concat(new byte[0],0,-1,new byte[0],0,0));
        assertThrows(IndexOutOfBoundsException.class, () -> ISOUtil.concat(new byte[0],0,0,new byte[0],0,-1));
        assertThrows(NullPointerException.class, () -> ISOUtil.byte2int(null));
        assertThrows(IllegalArgumentException.class, () -> ISOUtil.byte2int(new byte[0]));
        assertThrows(IllegalArgumentException.class, () -> ISOUtil.byte2int(new byte[5]));
    }
    @Test void bitmapRejectsFirstFieldBeyondCapacity() throws ISOException {
        IFB_BITMAP packager = new IFB_BITMAP(16, "bitmap");
        BitSet fields = new BitSet();
        fields.set(65);
        fields.set(128);
        ISOBitMap bitmap = new ISOBitMap(-1, fields);
        assertArrayEquals(ISOUtil.hex2byte("80000000000000008000000000000001"), packager.pack(bitmap));
        fields.set(129);
        assertThrows(ISOException.class, () -> packager.pack(bitmap));
    }
    @Test void bitmapExtensions() throws Exception {
        BitSet b=new BitSet(); b.set(1); b.set(66);
        byte[] secondary=ISOUtil.bitSet2byte(b);
        assertEquals(b, ISOUtil.hex2BitSet(ISOUtil.hexString(secondary).getBytes(ISOUtil.CHARSET),0,192));
        b.set(65);
        byte[] wire=new byte[16]; wire[0]=(byte)0x80; wire[8]=(byte)0xc0;
        assertEquals(b, ISOUtil.hex2BitSet(ISOUtil.hexString(wire).getBytes(ISOUtil.CHARSET),0,128));
        assertEquals(b, ISOUtil.byte2BitSet(wire,0,128));
        for (int size : new int[] {1,2}) {
            assertArrayEquals(new byte[size],new IFB_BITMAP(size,"presence").pack(new ISOBitMap(-1,new BitSet())));
        }
        assertEquals(0,ISOUtil.bitSet2byte(new BitSet()).length);
        for (int max : new int[] {8,16,24}) {
            IFB_BITMAP p=new IFB_BITMAP(max,"bitmap");
            assertArrayEquals(new byte[8],p.pack(new ISOBitMap(-1,new BitSet())));
            BitSet ext=new BitSet(); ext.set(1);
            assertEquals(Math.min(max,16),p.pack(new ISOBitMap(-1,ext)).length);
            ext.set(65);
            if (max == 8)
                assertThrows(ISOException.class, () -> p.pack(new ISOBitMap(-1, ext)));
            else
                assertEquals(Math.min(max,24),p.pack(new ISOBitMap(-1,ext)).length);
        }
    }
}
