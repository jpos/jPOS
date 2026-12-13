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

import java.math.BigDecimal;
import java.nio.ByteBuffer;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.text.DecimalFormat;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.BitSet;
import java.util.List;
import java.util.Objects;
import java.util.Random;
import java.util.StringJoiner;
import java.util.StringTokenizer;
import java.util.concurrent.locks.LockSupport;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

/**

 * various functions needed to pack/unpack ISO-8583 fields
 *
 * @author apr@jpos.org
 * @author Hani S. Kirollos
 * @author Alwyn Schoeman
 * @author Federico Gonzalez
 * @version $Id$
 * @see ISOComponent
 */
@SuppressWarnings("unused")
public class ISOUtil {
    /**
     * All methods in this class are static, so there's usually no need to instantiate it
     * We provide this public constructor in order to deal with some legacy script integration
     * that needs an instance of this class in a rendering context.
     */
    public ISOUtil() {
        super();
    }
    /** Pre-computed hex strings for each byte value (00-FF). */
    public static final String[] hexStrings;

    static {
        hexStrings = new String[256];
        for (int i = 0; i < 256; i++ ) {
            StringBuilder d = new StringBuilder(2);
            char ch = Character.forDigit((byte)i >> 4 & 0x0F, 16);
            d.append(Character.toUpperCase(ch));
            ch = Character.forDigit((byte)i & 0x0F, 16);
            d.append(Character.toUpperCase(ch));
            hexStrings[i] = d.toString();
        }

    }

    /**
     * Default encoding (charset) for bytes transmissions over network
     * @deprecated use {@link #CHARSET} instead
     */
    @Deprecated
    public static final String ENCODING  = "ISO8859_1";
    /** Pattern for matching Unicode escape sequences. */
    public static final Pattern unicodePattern = Pattern.compile("u00([0-9a-fA-F]{2})+");

    /**
     * Default charset for bytes transmissions over network
     */
    public static final Charset CHARSET  = StandardCharsets.ISO_8859_1;
    /** EBCDIC charset (IBM1047). */
    public static final Charset EBCDIC   = Charset.forName("IBM1047");

    /** ASCII Start of Text (STX) control character. */
    public static final byte STX = 0x02;
    /** ASCII File Separator (FS) control character. */
    public static final byte FS  = 0x1C;
    /** ASCII Unit Separator (US) control character. */
    public static final byte US  = 0x1F;
    /** ASCII Record Separator (RS) control character. */
    public static final byte RS  = 0x1D;
    /** ASCII Group Separator (GS) control character. */
    public static final byte GS  = 0x1E;
    /** ASCII End of Text (ETX) control character. */
    public static final byte ETX = 0x03;

    /**
     * Covered by the jPOS ISOUtil TCK (ISOUTIL-004, ISOUTIL-007).
     * Converts an EBCDIC byte array to an ASCII string.
     *
     * Decodes IBM1047 to a Java string using the charset replacement policy. Offsets and lengths are in bytes. Empty input yields an empty string. The source is unchanged.
     * @param e EBCDIC-encoded byte array
     * @return decoded ASCII string
     * @throws NullPointerException if a required source or destination is null
     */
    public static String ebcdicToAscii(byte[] e) {
        return EBCDIC.decode(ByteBuffer.wrap(e)).toString();
    }

    /**
     * Covered by the jPOS ISOUtil TCK (ISOUTIL-004, ISOUTIL-007).
     * Converts a portion of an EBCDIC byte array to an ASCII string.
     *
     * Decodes IBM1047 to a Java string using the charset replacement policy. Offsets and lengths are in bytes. Empty input yields an empty string. The source is unchanged.
     * @param e      EBCDIC-encoded byte array
     * @param offset start offset within the array
     * @param len    number of bytes to convert
     * @return decoded ASCII string
     * @throws NullPointerException if a required source or destination is null
     * @throws IndexOutOfBoundsException if the requested slice is invalid
     */
    public static String ebcdicToAscii(byte[] e, int offset, int len) {
        return EBCDIC.decode(ByteBuffer.wrap(e, offset, len)).toString();
    }

    /**
     * Covered by the jPOS ISOUtil TCK (ISOUTIL-004, ISOUTIL-007).
     * Converts an EBCDIC byte array to ASCII bytes.
     *
     * Decodes IBM1047, then encodes the resulting string as ISO-8859-1 with replacement for unrepresentable characters. Offsets and lengths are in bytes. Empty input returns a new empty array; the source is unchanged.
     * @param e EBCDIC-encoded byte array
     * @return ASCII-encoded byte array
     * @throws NullPointerException if a required source or destination is null
     */
    public static byte[] ebcdicToAsciiBytes (byte[] e) {
        return ebcdicToAsciiBytes (e, 0, e.length);
    }

    /**
     * Covered by the jPOS ISOUtil TCK (ISOUTIL-004, ISOUTIL-007).
     * Converts a portion of an EBCDIC byte array to ASCII bytes.
     *
     * Decodes IBM1047, then encodes the resulting string as ISO-8859-1 with replacement for unrepresentable characters. Offsets and lengths are in bytes. Empty input returns a new empty array; the source is unchanged.
     * @param e      EBCDIC-encoded byte array
     * @param offset start offset within the array
     * @param len    number of bytes to convert
     * @return ASCII-encoded byte array
     * @throws NullPointerException if a required source or destination is null
     * @throws IndexOutOfBoundsException if the requested slice is invalid
     */
    public static byte[] ebcdicToAsciiBytes (byte[] e, int offset, int len) {
        return ebcdicToAscii(e, offset, len).getBytes(CHARSET);
    }

    /**
     * Covered by the jPOS ISOUtil TCK (ISOUTIL-003, ISOUTIL-007).
     * Converts an ASCII string to an EBCDIC byte array.
     *
     * String input is encoded with IBM1047 and the charset replacement policy for unmappable characters. Byte input is first decoded as ISO-8859-1. Empty input yields an empty array or writes no bytes. Source buffers are unchanged. Destination offsets and capacity are in bytes; copying is bounds-checked before mutation.
     * @param s ASCII string to encode
     * @return EBCDIC-encoded byte array
     * @throws NullPointerException if a required source or destination is null
     */
    public static byte[] asciiToEbcdic(String s) {
        ByteBuffer encoded = EBCDIC.encode(s);
        byte[] result = new byte[encoded.remaining()];
        encoded.get(result);
        return result;
    }

    /**
     * Covered by the jPOS ISOUtil TCK (ISOUTIL-003, ISOUTIL-007).
     * Converts an ASCII byte array to an EBCDIC byte array.
     *
     * String input is encoded with IBM1047 and the charset replacement policy for unmappable characters. Byte input is first decoded as ISO-8859-1. Empty input yields an empty array or writes no bytes. Source buffers are unchanged. Destination offsets and capacity are in bytes; copying is bounds-checked before mutation.
     * @param a ASCII-encoded byte array
     * @return EBCDIC-encoded byte array
     * @throws NullPointerException if a required source or destination is null
     */
    public static byte[] asciiToEbcdic(byte[] a) {
        return asciiToEbcdic(new String(a, CHARSET));
    }

    /**
     * Covered by the jPOS ISOUtil TCK (ISOUTIL-003, ISOUTIL-007).
     * Converts an ASCII string to EBCDIC and copies the result into the destination array.
     *
     * String input is encoded with IBM1047 and the charset replacement policy for unmappable characters. Byte input is first decoded as ISO-8859-1. Empty input yields an empty array or writes no bytes. Source buffers are unchanged. Destination offsets and capacity are in bytes; copying is bounds-checked before mutation.
     * @param s      ASCII string to encode
     * @param e      destination byte array
     * @param offset start offset in the destination array
     * @throws NullPointerException if a required source or destination is null
     * @throws IndexOutOfBoundsException if the requested slice is invalid
     */
    public static void asciiToEbcdic(String s, byte[] e, int offset) {
        byte[] encoded = asciiToEbcdic(s);
        System.arraycopy(encoded, 0, e, offset, encoded.length);
    }

    /**
     * Covered by the jPOS ISOUtil TCK (ISOUTIL-003, ISOUTIL-007).
     * Converts Latin-1 bytes to IBM1047 and writes the result at the destination
     * byte offset. The source is read before writing, so both arguments may refer
     * to the same array. Only the destination slice is modified. Empty input
     * writes nothing; invalid bounds are rejected before any write.
     * @param s Latin-1 source bytes
     * @param e      destination byte array
     * @param offset start offset in the destination array
     * @throws NullPointerException if a required source or destination is null
     * @throws IndexOutOfBoundsException if the requested slice is invalid
     */
    public static void asciiToEbcdic(byte[] s, byte[] e, int offset) {
        asciiToEbcdic(new String(s, CHARSET), e, offset);
    }

    /**
     * Covered by the jPOS ISOUtil TCK (ISOUTIL-024).
     * pad to the left
     * Trims the input before padding to a width measured in Java characters. Empty trimmed input produces only padding. Oversize input, including negative widths, is rejected rather than truncated.
     * @param s - original string
     * @param len - desired len
     * @param c - padding char
     * @return padded string
     * @throws ISOException on error
     * @throws NullPointerException if a required source or destination is null
     */
    public static String padleft(String s, int len, char c)
        throws ISOException 
    {
        s = s.trim();
        if (s.length() > len)
            throw new ISOException("invalid len " +s.length() + "/" +len);
        StringBuilder d = new StringBuilder (len);
        int fill = len - s.length();
        while (fill-- > 0)
            d.append (c);
        d.append(s);
        return d.toString();
    }

    /**
     * Covered by the jPOS ISOUtil TCK (ISOUTIL-012).
     * Width includes the minus sign. Decimal digits are never truncated; a leading minus stays at the left. Nondecimal text uses ordinary left padding. The long overload throws IllegalArgumentException with an ISOException cause on overflow, including zero at width zero.

     * left pad with '0'
     * @param s - original string
     * @param len - desired len
     * @return zero padded string
     * @throws ISOException if string's length greater than len
     * @throws NullPointerException if a required source or destination is null
     */
    public static String zeropad(String s, int len) throws ISOException {
        s = s.trim();
        if (s.matches("-[0-9]+")) {
            if (s.length() > len) throw new ISOException("invalid len " + s.length() + "/" + len);
            return "-" + padleft(s.substring(1), len - 1, '0');
        }
        return padleft(s, len, '0');
    }

    /**
     * Covered by the jPOS ISOUtil TCK (ISOUTIL-012).
     * Width includes the minus sign. Decimal digits are never truncated; a leading minus stays at the left. Nondecimal text uses ordinary left padding. The long overload throws IllegalArgumentException with an ISOException cause on overflow, including zero at width zero.

     * Zero-pads a long without loss of digits.
     *
     * @param l the long
     * @param len the length
     * @return zeropadded value
     * @throws IllegalArgumentException if the decimal value does not fit, with ISOException as cause
     */
    public static String zeropad(long l, int len) {
        try {
            return zeropad(Long.toString(l), len);
        } catch (ISOException e) {
            throw new IllegalArgumentException(e.getMessage(), e);
        }
    }

    /**
     * Covered by the jPOS ISOUtil TCK (ISOUTIL-025).
     * pads to the right
     * Width is in Java characters. Input is not trimmed or truncated; widths at or below the current length leave its content unchanged. Empty input receives the requested padding.
     * @param s - original string
     * @param len - desired len
     * @return space padded string
     * @throws NullPointerException if a required source or destination is null
     */
    public static String strpad(String s, int len) {
        StringBuilder d = new StringBuilder(s);
        while (d.length() < len)
            d.append(' ');
        return d.toString();
    }

    /**
     * Covered by the jPOS ISOUtil TCK (ISOUTIL-025).
     * Pads a string to the right with zeros.
     *
     * Width is in Java characters. Input is not trimmed or truncated; widths at or below the current length leave its content unchanged. Empty input receives the requested padding.
     * @param s   original string
     * @param len desired length
     * @return zero-padded string (zeros appended on right)
     * @throws NullPointerException if a required source or destination is null
     */
    public static String zeropadRight (String s, int len) {
        StringBuilder d = new StringBuilder(s);
        while (d.length() < len)
            d.append('0');
        return d.toString();
    }

    /**
     * Covered by the jPOS ISOUtil TCK (ISOUTIL-001, ISOUTIL-007).
     * Length is measured in characters; two digits occupy one byte. Odd lengths use one padding nibble. Empty input produces zero bytes. A destination slice is fully overwritten after validation; adjacent bytes are unchanged. Explicit fill affects only an odd-length padding nibble.

     * Converts ASCII digits and the track separator {@code =} to BCD.
     * Invalid characters are rejected rather than truncated to a nibble.
     * All validation completes before the destination is modified.
     * @param s - the number
     * @param padLeft - flag indicating left/right padding
     * @param d destination; the complete encoded field is overwritten
     * @param offset Where to start copying into.
     * @return the destination array
     * @throws NullPointerException if the source or destination is null
     * @throws IndexOutOfBoundsException if the destination slice is invalid
     * @throws IllegalArgumentException if a character is not an ASCII digit or {@code =}
     */
    public static byte[] str2bcd(String s, boolean padLeft, byte[] d, int offset) {
        int len = s.length();
        Objects.checkFromIndexSize(offset, (len + 1) >>> 1, d.length);
        validateBcd(s);
        Arrays.fill(d, offset, offset + ((len + 1) >>> 1), (byte) 0);
        int start = (len & 1) == 1 && padLeft ? 1 : 0;
        for (int i=start; i < len+start; i++) 
            d [offset + (i >> 1)] |= s.charAt(i-start)-'0' << ((i & 1) == 1 ? 0 : 4);
        return d;
    }

    /**
     * Covered by the jPOS ISOUtil TCK (ISOUTIL-017).
     * Only ASCII 0–9, A–F and a–f are accepted. Invalid input or destination bounds are rejected before any write. The complete field is overwritten; adjacent bytes remain unchanged. Odd lengths have a zero nibble on the selected side. Empty input writes nothing.

     * Packs hexadecimal characters.
     * @param s ASCII hexadecimal characters
     * @param padLeft - flag indicating left/right padding
     * @param d The byte array to copy into.
     * @param offset starting destination byte offset
     * @return the destination array
     * @throws NullPointerException if a required source or destination is null
     * @throws IndexOutOfBoundsException if the requested slice is invalid
     * @throws IllegalArgumentException if a source character is outside the accepted alphabet
     */
    public static byte[] str2hex(String s, boolean padLeft, byte[] d, int offset) {
        int len = s.length();
        int bytes = (len + 1) >>> 1;
        Objects.checkFromIndexSize(offset, bytes, d.length);
        for (int i = 0; i < len; i++) hexDigit(s.charAt(i));
        Arrays.fill(d, offset, offset + bytes, (byte) 0);
        int start = (len & 1) == 1 && padLeft ? 1 : 0;
        for (int i = start; i < len + start; i++)
            d[offset + (i >> 1)] |= hexDigit(s.charAt(i-start)) << ((i & 1) == 1 ? 0 : 4);
        return d;
    }

    /**
     * Covered by the jPOS ISOUtil TCK (ISOUTIL-001, ISOUTIL-007).
     * Length is measured in characters; two digits occupy one byte. Odd lengths use one padding nibble. Empty input produces zero bytes. A destination slice is fully overwritten after validation; adjacent bytes are unchanged. Explicit fill affects only an odd-length padding nibble.

     * Converts ASCII digits and the track separator {@code =} to BCD.
     * Invalid characters are rejected rather than truncated to a nibble.
     * @param s - the number
     * @param padLeft - flag indicating left/right padding
     * @return BCD representation of the number
     * @throws NullPointerException if a required source or destination is null
     * @throws IllegalArgumentException if a source character is outside the accepted alphabet
     */
    public static byte[] str2bcd(String s, boolean padLeft) {
        int len = s.length();
        byte[] d = new byte[(len + 1) >>> 1];
        return str2bcd(s, padLeft, d, 0);
    }

    /**
     * Covered by the jPOS ISOUtil TCK (ISOUTIL-001, ISOUTIL-007).
     * Length is measured in characters; two digits occupy one byte. Odd lengths use one padding nibble. Empty input produces zero bytes. A destination slice is fully overwritten after validation; adjacent bytes are unchanged. Explicit fill affects only an odd-length padding nibble.

     * Converts ASCII digits and the track separator {@code =} to BCD.
     * Invalid characters are rejected rather than truncated to a nibble.
     * @param s - the number
     * @param padLeft - flag indicating left/right padding
     * @param fill - fill value
     * @return BCD representation of the number
     * @throws NullPointerException if a required source or destination is null
     * @throws IllegalArgumentException if a source character is outside the accepted alphabet
     */
    public static byte[] str2bcd(String s, boolean padLeft, byte fill) {
        int len = s.length();
        validateBcd(s);
        byte[] d = new byte[(len + 1) >>> 1];
        if (d.length > 0) {
            if (padLeft && (len & 1) == 1)
                d[0] = (byte) ((fill & 0xF) << 4);
            int start = (len & 1) == 1 && padLeft ? 1 : 0;
            int i;
            for (i=start; i < len+start; i++)
                d [i >> 1] |= s.charAt(i-start)-'0' << ((i & 1) == 1 ? 0 : 4);
            if ((i & 1) == 1)
                d [i >> 1] |= fill & 0xF;
        }
        return d;
    }

    /**
     * Covered by the jPOS ISOUtil TCK (ISOUTIL-002, ISOUTIL-007).
     * Converts BCD digits to a String, mapping nibble D to {@code =}.
     * Only data nibbles are validated; an odd-length padding nibble is ignored.
     * Nibbles A, B, C, E and F in the data are rejected. Use {@link #hex2str}
     * for hexadecimal data instead.
     * @param b - BCD representation
     * @param offset - starting offset
     * @param len - BCD field len
     * @param padLeft - was padLeft packed?
     * @return the String representation of the number
     * @throws NullPointerException if the array is null, including for an empty slice
     * @throws IndexOutOfBoundsException if the slice is invalid
     * @throws IllegalArgumentException if a data nibble is not decimal or D
     */
    public static String bcd2str(byte[] b, int offset,
                        int len, boolean padLeft)
    {
        Objects.requireNonNull(b);
        if (len < 0) throw new IndexOutOfBoundsException("Negative length");
        Objects.checkFromIndexSize(offset, (len + 1) >>> 1, b.length);
        StringBuilder d = new StringBuilder(len);
        int start = (len & 1) == 1 && padLeft ? 1 : 0;
        for (int i=start; i < len+start; i++) {
            int shift = (i & 1) == 1 ? 0 : 4;
            char c = Character.forDigit (
                    b[offset+ (i>>1)] >> shift & 0x0F, 16);
            if (c == 'd')
                c = '=';
            else if (c > '9')
                throw new IllegalArgumentException("Invalid BCD data nibble");
            d.append (Character.toUpperCase (c));
        }
        return d.toString();
    }

    /**
     * Covered by the jPOS ISOUtil TCK (ISOUTIL-018).
     * converts a a byte array to a String with padding support
     * Length is a nonnegative count of hex characters; offset is in bytes. Odd lengths ignore the padding nibble on the selected side. All data nibbles are accepted and rendered uppercase. Empty slices at array end return an empty string; the source is unchanged.
     * @param b - HEX representation
     * @param offset - starting offset
     * @param len - BCD field len
     * @param padLeft - was padLeft packed?
     * @return the String representation of the number
     * @throws NullPointerException if a required source or destination is null
     * @throws IndexOutOfBoundsException if the requested slice is invalid
     */
    public static String hex2str(byte[] b, int offset,
                                 int len, boolean padLeft)
    {
        Objects.requireNonNull(b);
        if (len < 0) throw new IndexOutOfBoundsException("Negative length");
        Objects.checkFromIndexSize(offset, (len + 1) >>> 1, b.length);
        StringBuilder d = new StringBuilder(len);
        int start = (len & 1) == 1 && padLeft ? 1 : 0;

        for (int i=start; i < len+start; i++) {
            int shift = (i & 1) == 1 ? 0 : 4;
            char c = Character.forDigit (
                    b[offset+ (i>>1)] >> shift & 0x0F, 16);
            d.append (Character.toUpperCase (c));
        }
        return d.toString();
    }

    /**
     * Covered by the jPOS ISOUtil TCK (ISOUTIL-005, ISOUTIL-007).
     * converts a byte array to hex string 
     * (suitable for dumps and ASCII packaging of Binary fields
     * Returns two uppercase ASCII hex characters per byte. Offsets and lengths are bytes; empty slices at the array end are valid. The source is unchanged.
     * @param b - byte array
     * @return String representation
     * @throws NullPointerException if a required source or destination is null
     */
    public static String hexString(byte[] b) {
        StringBuilder d = new StringBuilder(b.length * 2);
        for (byte aB : b) {
            d.append(hexStrings[(int) aB & 0xFF]);
        }
        return d.toString();
    }

    /**
     * Covered by the jPOS ISOUtil TCK (ISOUTIL-005, ISOUTIL-007).
     * converts a byte array to hex string 
     * (suitable for dumps and ASCII packaging of Binary fields
     * Returns two uppercase ASCII hex characters per byte. Offsets and lengths are bytes; empty slices at the array end are valid. The source is unchanged.
     * @param b - byte array
     * @param offset  - starting position
     * @param len the length
     * @return String representation
     * @throws NullPointerException if a required source or destination is null
     * @throws IndexOutOfBoundsException if the requested slice is invalid
     */
    public static String hexString(byte[] b, int offset, int len) {
        Objects.checkFromIndexSize(offset, len, b.length);
        StringBuilder d = new StringBuilder(len * 2);
        len += offset;
        for (int i=offset; i<len; i++) {
            d.append(hexStrings[(int)b[i] & 0xFF]);
        }
        return d.toString();
    }

    /**
     * Covered by the jPOS ISOUtil TCK (ISOUTIL-009).
     * converts a BitSet into a binary field
     * used in pack routines
     *
     * This method will set extension bits 1 (and 65) if there's a secondary (and tertiary) bitmap
     * (i.e., if the bitmap length is > 64 (and > 128))
     *
     * Uses one-based bit numbers, ignoring bit zero, and rounds to whole 64-bit blocks. An empty map returns zero bytes. Secondary/tertiary indicators are synthesized when the data requires them. The BitSet is unchanged; explicit empty extension requirements belong to IFB_BITMAP, not this automatic-width overload.
     * @param b - the BitSet
     * @return binary representation
     * @throws NullPointerException if a required source or destination is null
     */
    public static byte[] bitSet2byte (BitSet b)
    {
        int len = b.length()+62 >>6 <<6;        // +62 because we don't use bit 0 in the BitSet
        byte[] d = new byte[len >> 3];
        for (int i=0; i<len; i++) 
            if (b.get(i+1))                     // +1 because we don't use bit 0 of the BitSet
                d[i >> 3] |= 0x80 >> i % 8;
        if (len>64)
            d[0] |= 0x80;
        if (len>128)
            d[8] |= 0x80;
        return d;
    }

    /**
     * Covered by the jPOS ISOUtil TCK (ISOUTIL-008).
     * Converts a binary representation of a Bitmap field
     * into a Java BitSet
     * Bits are numbered from one. Tested maxima are 64, 128 and 192 bits; extension indicators determine how much input is read. At a 128-bit maximum, bit 65 is a field, not an extension indicator. Input must contain the indicated bitmap(s); empty input is not a bitmap. Offset is in bytes. The source is unchanged; other maxima are outside these TCK guarantees.
     * @param b - binary representation
     * @param offset - staring offset
     * @param maxBits - max number of bits (supports 64,128 or 192)
     * @return java BitSet object
     * @throws NullPointerException if a required source or destination is null
     */
    public static BitSet byte2BitSet (byte[] b, int offset, int maxBits) {
        boolean  b1= (b[offset] & 0x80) == 0x80;
        boolean b65= (b.length > offset+8) && ((b[offset+8] & 0x80) == 0x80);

        int len=  (maxBits > 128 && b1 && b65) ?     192 :
                  (maxBits >  64 && b1)        ?     128 :
                  (maxBits <  64)              ? maxBits : 64;

        BitSet bmap = new BitSet (len);
        for (int i=0; i<len; i++)
            if ((b[offset + (i >> 3)] & 0x80 >> i % 8) > 0)
                bmap.set(i+1);
        return bmap;
    }

    /**
     * Covered by the jPOS ISOUtil TCK (ISOUTIL-008).
     * Converts an ASCII representation of a Bitmap field
     * into a Java BitSet
     * Reads ASCII hex bitmap characters, with offset in source bytes and maximum in bits. Tested maxima are 64, 128 and 192. Bits are numbered from one. Tertiary reading requires bit 65 and a 192-bit maximum; with a 128-bit maximum, bit 65 is a field. Input must contain the indicated bitmap(s); empty input is not valid. The source is unchanged. Invalid hex and other maxima are outside these TCK guarantees.
     * @param b - hex representation
     * @param offset - starting offset
     * @param maxBits - max number of bits (supports 8, 16, 24, 32, 48, 52, 64,.. 128 or 192)
     * @return java BitSet object
     * @throws NullPointerException if a required source or destination is null
     */
    public static BitSet hex2BitSet (byte[] b, int offset, int maxBits) {
        int len = maxBits > 64 ?
                    (Character.digit((char)b[offset],16) & 0x08) == 8 ? 128 : 64 :
                  maxBits;
        if (len > 64 && maxBits > 128 &&
            b.length > offset+16 &&
            (Character.digit((char)b[offset+16],16) & 0x08) == 8)
        {
            len = 192;
        }
        BitSet bmap = new BitSet (len);
        for (int i=0; i<len; i++) {
            int digit = Character.digit((char)b[offset + (i >> 2)], 16);
            if ((digit & 0x08 >> i%4) > 0) {
                bmap.set(i+1);
            }
        }
        return bmap;
    }

    /**
     * Covered by the jPOS ISOUtil TCK (ISOUTIL-006, ISOUTIL-007).
     * Converts a hex-encoded byte array to a binary byte array.
     * String input consists of ASCII hexadecimal characters, not encoded bytes; the charset argument is ignored, including when null. An odd character count is left-zero-padded. The byte-array overload takes an offset in source bytes and a length in decoded bytes (two source characters each). Empty input is valid; the source is unchanged.
     * @param   b       source byte array containing hex digits
     * @param   offset  starting offset
     * @param   len     number of bytes in destination (processes len*2)
     * @return  byte[len]
     * @throws NullPointerException if a required source or destination is null
     * @throws IndexOutOfBoundsException if the requested slice is invalid
     * @throws IllegalArgumentException if a source character is outside the accepted alphabet
     */
    public static byte[] hex2byte (byte[] b, int offset, int len) {
        Objects.requireNonNull(b);
        if (len < 0 || len > Integer.MAX_VALUE / 2)
            throw new IndexOutOfBoundsException("Invalid length");
        Objects.checkFromIndexSize(offset, len * 2, b.length);
        byte[] d = new byte[len];
        for (int i = 0; i < len; i++)
            d[i] = (byte) ((hexDigit((char) (b[offset + i * 2] & 0xff)) << 4)
                | hexDigit((char) (b[offset + i * 2 + 1] & 0xff)));
        return d;
    }

    /**
     * Covered by the jPOS ISOUtil TCK (ISOUTIL-006, ISOUTIL-007).
     * Converts a hex string into a byte array
     * String input consists of ASCII hexadecimal characters, not encoded bytes; the charset argument is ignored, including when null. An odd character count is left-zero-padded. The byte-array overload takes an offset in source bytes and a length in decoded bytes (two source characters each). Empty input is valid; the source is unchanged.
     * @param s source string (with Hex representation)
     * @return byte array
     * @throws NullPointerException if a required source or destination is null
     * @throws IllegalArgumentException if a source character is outside the accepted alphabet
     */
    public static byte[] hex2byte (String s) {
        return hex2byte (s, CHARSET);
    }

    /**
     * Covered by the jPOS ISOUtil TCK (ISOUTIL-006, ISOUTIL-007).
     * Converts a hex string into a byte array
     * String input consists of ASCII hexadecimal characters, not encoded bytes; the charset argument is ignored, including when null. An odd character count is left-zero-padded. The byte-array overload takes an offset in source bytes and a length in decoded bytes (two source characters each). Empty input is valid; the source is unchanged.
     * @param s source string (with Hex representation)
     * Odd-length strings have an implicit leading zero nibble.
     * @param charset retained for compatibility; ignored (the String characters are parsed directly)
     * @return byte array
     * @throws NullPointerException if the string is null
     * @throws IllegalArgumentException if a character is not ASCII hexadecimal
     */
    public static byte[] hex2byte (String s, Charset charset) {
        int len = s.length();
        byte[] result = new byte[(len + 1) >>> 1];
        int start = len % 2;
        for (int i = 0; i < len; i++)
            result[(i + start) / 2] |= (byte) (hexDigit(s.charAt(i)) << (((i + start) & 1) == 0 ? 4 : 0));
        return result;
    }

    /**
     * Covered by the jPOS ISOUtil TCK (ISOUTIL-019).
     * Each byte produces two lowercase hexadecimal characters. Length and offset are in bytes. Empty slices, including at the array end, produce an empty string. Null input throws NullPointerException; invalid slices throw IllegalArgumentException.

     * Converts a byte array into a hex string
     * @param bs source byte array
     * @return hexadecimal representation of bytes
     * @throws IllegalArgumentException if the input length or slice is invalid
     * @throws NullPointerException if a required array or string is null
     */
    public static String byte2hex(byte[] bs) {
        return byte2hex(bs, 0, bs.length);
    }

    /**
     * Covered by the jPOS ISOUtil TCK (ISOUTIL-022).
     * Converts an integer into a minimal big-endian byte array.
     *
     * All signed int values are supported without loss. Zero occupies one zero byte, positive values use the shortest one-to-four-byte representation, and negative values use all four bytes.
     * @param value the integer to convert
     * @return bytes representation of integer
     */
    public static byte[] int2byte(int value) {
        if (value < 0) {
            return new byte[]{(byte) (value >>> 24 & 0xFF), (byte) (value >>> 16 & 0xFF),
                    (byte) (value >>> 8 & 0xFF), (byte) (value & 0xFF)};
        } else if (value <= 0xFF) {
            return new byte[]{(byte) (value & 0xFF)};
        } else if (value <= 0xFFFF) {
            return new byte[]{(byte) (value >>> 8 & 0xFF), (byte) (value & 0xFF)};
        } else if (value <= 0xFFFFFF) {
            return new byte[]{(byte) (value >>> 16 & 0xFF), (byte) (value >>> 8 & 0xFF),
                    (byte) (value & 0xFF)};
        } else {
            return new byte[]{(byte) (value >>> 24 & 0xFF), (byte) (value >>> 16 & 0xFF),
                    (byte) (value >>> 8 & 0xFF), (byte) (value & 0xFF)};
        }
    }

    /**
     * Covered by the jPOS ISOUtil TCK (ISOUTIL-023).
     * Accepts one through four big-endian bytes, zero-extending shorter arrays. Four bytes retain the signed integer bit pattern. Null throws NullPointerException; empty or longer arrays throw IllegalArgumentException.

     * Converts a big-endian byte array to an integer.
     *
     * @param bytes the byte array to convert
     * @return integer representation of bytes
     * @throws IllegalArgumentException if the input length or slice is invalid
     * @throws NullPointerException if a required array or string is null
     */
    public static int byte2int(byte[] bytes) {
        Objects.requireNonNull(bytes);
        if (bytes.length == 0 || bytes.length > 4)
            throw new IllegalArgumentException("Expected one to four bytes");
        ByteBuffer byteBuffer = ByteBuffer.allocate(4);
        for (int i = 0; i < 4 - bytes.length; i++) {
            byteBuffer.put((byte) 0);
        }
        for (int i = 0; i < bytes.length; i++) {
            byteBuffer.put(bytes[i]);
        }
        byteBuffer.position(0);
        return byteBuffer.getInt();
    }

    /**
     * Covered by the jPOS ISOUtil TCK (ISOUTIL-019).
     * Each byte produces two lowercase hexadecimal characters. Length and offset are in bytes. Empty slices, including at the array end, produce an empty string. Null input throws NullPointerException; invalid slices throw IllegalArgumentException.

     * Converts a byte array into a string of lower case hex chars.
     *
     * @param bs     A byte array
     * @param off    The index of the first byte to read
     * @param length The number of bytes to read.
     * @return the string of hex chars.
     * @throws IllegalArgumentException if the input length or slice is invalid
     * @throws NullPointerException if a required array or string is null
     */
    public static String byte2hex(byte[] bs, int off, int length) {
        if (off < 0 || length < 0 || off > bs.length - length)
            throw new IllegalArgumentException();
        StringBuilder sb = new StringBuilder(length * 2);
        byte2hexAppend(bs, off, length, sb);
        return sb.toString();
    }

    /**
     * Covered by the jPOS ISOUtil TCK (ISOUTIL-013, ISOUTIL-014, ISOUTIL-015, ISOUTIL-016).
     * PANs longer than ten characters retain the first six and last four PAN characters. Short values are fully masked. The first Track 2 separator (equals or uppercase D) is preserved; the entire suffix is masked. Track 1 retains the carets delimiting the name.

     * Protects PAN, Track2, CVC (suitable for logs).
     *
     * <pre>
     * "40000101010001" is converted to "400001____0001"
     * "40000101010001=020128375" is converted to "400001____0001=_________"
     * "40000101010001D020128375" is converted to "400001____0001D_________"
     * "123" is converted to "___"
     * </pre>
     * Non-numeric legacy inputs retain their prior handling outside the tested PAN/Track 2 domain.
     * @param s string to be protected
     * @param mask char used to protect the string
     * @return 'protected' String
     * @throws NullPointerException if a required source or destination is null
     */

    public static String protect(String s, char mask) {
        int end = s.length();
        for (int i = 0; i < s.length(); i++) {
            if (s.charAt(i) == '=' || s.charAt(i) == 'D' || s.charAt(i) == '^') {
                end = i;
                break;
            }
        }
        if (!s.substring(0, end).matches("[0-9]+")) return protectLegacy(s, mask);
        StringBuilder ps = new StringBuilder(s);
        int first = end > 10 ? 6 : 0;
        int last = end > 10 ? end - 4 : end;
        for (int i = first; i < last; i++) ps.setCharAt(i, mask);
        int secondCaret = end < s.length() && s.charAt(end) == '^' ? s.indexOf('^', end + 1) : -1;
        for (int i = end + 1; i < s.length(); i++) {
            if (i != secondCaret) ps.setCharAt(i, mask);
        }
        return ps.toString();
    }

    /**
     * Covered by the jPOS ISOUtil TCK (ISOUTIL-013, ISOUTIL-014, ISOUTIL-015, ISOUTIL-016).
     * PANs longer than ten characters retain the first six and last four PAN characters. Short values are fully masked. The first Track 2 separator (equals or uppercase D) is preserved; the entire suffix is masked. Track 1 retains the carets delimiting the name.

     * Protects PAN, Track2, CVC using the default underscore mask character.
     *
     * Non-numeric legacy inputs retain their prior handling outside the tested PAN/Track 2 domain.
     * @param s string to be protected
     * @return 'protected' String
     * @throws NullPointerException if a required source or destination is null
     */
    public static String protect(String s) {
        return protect(s, '_');
    }

    /**
     * Covered by the jPOS ISOUtil TCK (ISOUTIL-020).
     * Returns a new array of the shorter operand length, without modifying either input. Empty operands yield an empty result. Null operands throw NullPointerException.

     * Bitwise XOR between corresponding bytes
     * @param op1 byteArray1
     * @param op2 byteArray2
     * @return an array of length = the smallest between op1 and op2
     */
    public static byte[] xor (byte[] op1, byte[] op2) {
        byte[] result;
        // Use the smallest array
        if (op2.length > op1.length) {
            result = new byte[op1.length];
        }
        else {
            result = new byte[op2.length];
        }
        for (int i = 0; i < result.length; i++) {
            result[i] = (byte)(op1[i] ^ op2[i]);
        }
        return  result;
    }

    /**
     * Covered by the jPOS ISOUtil TCK (ISOUTIL-021).
     * Returns an independent array without modifying either source. Slice offsets and lengths are in bytes and checked independently; negative or out-of-range slices throw IndexOutOfBoundsException. Empty slices at the array end are valid. Null arrays throw NullPointerException.

     * Concatenates two byte arrays (array1 and array2)
     * @param array1 first part
     * @param array2 last part
     * @return the concatenated array
     * @throws NullPointerException if a required array or string is null
     */
    public static byte[] concat (byte[] array1, byte[] array2) {
        byte[] concatArray = new byte[array1.length + array2.length];
        System.arraycopy(array1, 0, concatArray, 0, array1.length);
        System.arraycopy(array2, 0, concatArray, array1.length, array2.length);
        return  concatArray;
    }

    /**
     * Covered by the jPOS ISOUtil TCK (ISOUTIL-021).
     * Returns an independent array without modifying either source. Slice offsets and lengths are in bytes and checked independently; negative or out-of-range slices throw IndexOutOfBoundsException. Empty slices at the array end are valid. Null arrays throw NullPointerException.

     * Concatenates two byte arrays (array1 and array2)
     * @param array1 first part
     * @param beginIndex1 initial index
     * @param length1  length
     * @param array2 last part
     * @param beginIndex2 last part index
     * @param length2 last part length
     * @return the concatenated array
     * @throws IndexOutOfBoundsException if either slice is invalid
     * @throws NullPointerException if a required array or string is null
     */
    public static byte[] concat (byte[] array1, int beginIndex1, int length1, byte[] array2,
            int beginIndex2, int length2) {
        Objects.checkFromIndexSize(beginIndex1, length1, array1.length);
        Objects.checkFromIndexSize(beginIndex2, length2, array2.length);
        byte[] concatArray = new byte[Math.addExact(length1, length2)];
        System.arraycopy(array1, beginIndex1, concatArray, 0, length1);
        System.arraycopy(array2, beginIndex2, concatArray, length1, length2);
        return  concatArray;
    }

    /**
     * Covered by the jPOS ISOUtil TCK (ISOUTIL-035).
     * Returns an independent copy followed by byte 0x80 and enough zero bytes to reach the next eight-byte boundary. Empty and aligned inputs receive a full block. The source is unchanged.
     * Pads {@code data} as per ISO/IEC 9797-1, method 2.
     * @param data Data to be padded.
     * @return Returns {@code data} padded as per ISO/IEC 9797-1, method 2.
     * @throws NullPointerException if a required input is null
     */
    public static byte[] padISO9797Method2(byte[] data) {
        byte[] t = new byte[data.length - data.length % 8 + 8];
        System.arraycopy(data, 0, t, 0, data.length);
        for (int i = data.length; i < t.length; i++)
            t[i] = (byte) (i == data.length ? 0x80 : 0x00);
        data = t;
        return data;
    }

    /**
     * Covered by the jPOS ISOUtil TCK (ISOUTIL-026).
     * Exact width is in bytes. Rejects a field above 8L * bytes with IllegalArgumentException. Bit zero is ignored. Widths above eight synthesize bit 1; widths above sixteen synthesize bit 65. At sixteen bytes bit 65 remains data. Empty input still produces the requested width. The input is unchanged.
     * converts a BitSet into a binary field
     * used in pack routines
     *
     * This method will set bits 0 (and 65) if there's a secondary (and tertiary) bitmap
     * (i.e., if the bitmap length is > 64 (and > 128))
     *
     * @param b - the BitSet
     * @param bytes - number of bytes to return
     * @return binary representation
     * @throws NullPointerException if a required input is null
     * @throws IllegalArgumentException if width is negative or a field exceeds its capacity
     */    
    public static byte[] bitSet2byte (BitSet b, int bytes)
    {
        Objects.requireNonNull(b);
        if (bytes < 0) throw new IllegalArgumentException("Negative bitmap width");
        if ((long) b.length() - 1 > 8L * bytes)
            throw new IllegalArgumentException("Field exceeds bitmap width");
        int len = Math.multiplyExact(bytes, 8);
        
        byte[] d = new byte[bytes];
        for (int i=0; i<len; i++) 
            if (b.get(i+1))                     // +1 because we don't use bit 0 of the BitSet
                d[i >> 3] |= 0x80 >> i % 8;
        if (len>64)
            d[0] |= 0x80;
        if (len>128)
            d[8] |= 0x80;
        return d;
    }

    /**
     * Covered by the jPOS ISOUtil TCK (ISOUTIL-028).
     * Reads from the supplied byte offset, ignoring trailing bytes. Disabled extension handling reads 64 bits. When enabled, bit 1 extends reading to 128 bits; bit 65 is always field data. Returns a new one-based BitSet and does not modify input. The caller must supply the indicated complete bitmap.
     * Converts a binary representation of a Bitmap field
     * into a Java BitSet
     * @param b - binary representation
     * @param offset - staring offset
     * @param bitZeroMeansExtended - true for ISO-8583
     * @return java BitSet object
     * @throws NullPointerException if a required input is null
     */
    public static BitSet byte2BitSet 
        (byte[] b, int offset, boolean bitZeroMeansExtended)
    {
        int len = bitZeroMeansExtended ?
                (b[offset] & 0x80) == 0x80 ? 128 : 64 : 64;
        BitSet bmap = new BitSet (len);
        for (int i=0; i<len; i++) 
            if ((b[offset + (i >> 3)] & 0x80 >> i % 8) > 0)
                bmap.set(i+1);
        return bmap;
    }

    /**
     * Covered by the jPOS ISOUtil TCK (ISOUTIL-027).
     * Accumulates ones MSB-first at one-based field bitOffset + 1, preserving existing fields on zero bits and returning the same BitSet. Source is unchanged. Both arguments and the complete final bit range (8 bits per byte, including zeros) are validated before mutation. Negative or overflowing bit offsets throw IndexOutOfBoundsException.
     * Converts a binary representation of a Bitmap field
     * into a Java BitSet.
     *
     * The byte[] will be fully consumed, and fed into the given BitSet starting at bitOffset+1
     *
     * @param bmap - BitSet
     * @param b - hex representation
     * @param bitOffset - (i.e. 0 for primary bitmap, 64 for secondary)
     * @return the same java BitSet object given as first argument
     * @throws NullPointerException if a required input is null
     * @throws IndexOutOfBoundsException if the bit offset or final position is invalid
     */
    public static BitSet byte2BitSet (BitSet bmap, byte[] b, int bitOffset)
    {
        Objects.requireNonNull(bmap);
        Objects.requireNonNull(b);
        long end = (long) bitOffset + 8L * b.length;
        if (bitOffset < 0 || end > Integer.MAX_VALUE)
            throw new IndexOutOfBoundsException("Bitmap position outside integer range");

        int len = b.length << 3;
        for (int i=0; i<len; i++) 
            if ((b[i >> 3] & 0x80 >> i % 8) > 0)
                bmap.set(bitOffset + i + 1);
        return bmap;
    }

    /**
     * Covered by the jPOS ISOUtil TCK (ISOUTIL-028).
     * Reads from the supplied byte offset, ignoring trailing bytes. Disabled extension handling reads 64 bits. When enabled, bit 1 extends reading to 128 bits; bit 65 is always field data. Returns a new one-based BitSet and does not modify input. The caller must supply the indicated complete bitmap.
     * Converts an ASCII representation of a Bitmap field
     * into a Java BitSet
     * @param b - hex representation
     * @param offset - starting offset
     * @param bitZeroMeansExtended - true for ISO-8583
     * @return java BitSet object
     * @throws NullPointerException if a required input is null
     */
    public static BitSet hex2BitSet 
        (byte[] b, int offset, boolean bitZeroMeansExtended)
    {
        int len = bitZeroMeansExtended ?
                    (Character.digit((char)b[offset],16) & 0x08) == 8 ? 128 : 64 :
                  64;
        BitSet bmap = new BitSet (len);
        for (int i=0; i<len; i++) {
            int digit = Character.digit((char)b[offset + (i >> 2)], 16);
            if ((digit & 0x08 >> i%4) > 0)
                bmap.set(i+1);
        }
        return bmap;
    }

    /**
     * Covered by the jPOS ISOUtil TCK (ISOUTIL-027).
     * Accumulates ASCII hex bits MSB-first at one-based field bitOffset + 1, preserving existing fields on zero bits and returning the same BitSet. Source is unchanged. Both arguments, all hex digits and the complete final bit range (4 bits per source byte, including zeros) are validated before mutation. Invalid digits throw IllegalArgumentException; negative or overflowing bit offsets throw IndexOutOfBoundsException.
     * Converts an ASCII representation of a Bitmap field
     * into a Java BitSet
     * @param bmap - BitSet
     * @param b - hex representation
     * @param bitOffset - (i.e. 0 for primary bitmap, 64 for secondary)
     * @return java BitSet object
     * @throws NullPointerException if a required input is null
     * @throws IndexOutOfBoundsException if the bit offset or final position is invalid
     * @throws IllegalArgumentException if a source byte is not ASCII hexadecimal
     */
    public static BitSet hex2BitSet (BitSet bmap, byte[] b, int bitOffset)
    {
        Objects.requireNonNull(bmap);
        Objects.requireNonNull(b);
        long end = (long) bitOffset + 4L * b.length;
        if (bitOffset < 0 || end > Integer.MAX_VALUE)
            throw new IndexOutOfBoundsException("Bitmap position outside integer range");
        for (byte c : b) hexDigit((char) (c & 0xff));

        int len = b.length << 2;
        for (int i=0; i<len; i++) {
            int digit = Character.digit((char)b[i >> 2], 16);
            if ((digit & 0x08 >> i%4) > 0)
                bmap.set (bitOffset + i + 1);
        }
        return bmap;
    }

    /**
     * Covered by the jPOS ISOUtil TCK (ISOUTIL-034).
     * Formats the full signed long range exactly as cents, with at least one integer digit, a period and two fractional digits. Width counts the sign and period in characters; space padding is on the left. Throws ISOException rather than truncating when the value cannot fit.
     * prepare long value used as amount for display
     * (implicit 2 decimals)
     * @param l value
     * @param len display len
     * @return formated field
     * @exception ISOException if the formatted value exceeds the requested length
     */
    public static String formatAmount(long l, int len) throws ISOException {
        return padleft(BigDecimal.valueOf(l, 2).toPlainString(), len, ' ');
    }

    /**
     * Covered by the jPOS ISOUtil TCK (ISOUTIL-038).
     * Canonical mode (the default overload) renders CR and LF as literal backslash-u000d and backslash-u000a. Noncanonical mode emits &amp;#13; and &amp;#10;. CRLF emits both in order. Null and empty input return an empty string.
     * XML normalizer
     * @param s source String
     * @param canonical true if we want to normalize \r and \n as well
     * @return normalized string suitable for XML Output
     */
    public static String normalize (String s, boolean canonical) {
        StringBuilder str = new StringBuilder();

        int len = s != null ? s.length() : 0;
        for (int i = 0; i < len; i++) {
            char ch = s.charAt(i);
            switch (ch) {
                case '<': 
                    str.append("&lt;");
                    break;
                case '>': 
                    str.append("&gt;");
                    break;
                case '&': 
                    str.append("&amp;");
                    break;
                case '"': 
                    str.append("&quot;");
                    break;
                case '\'':
                    str.append("&apos;");
                    break;
                case '\r':
                case '\n':
                    if (!canonical) {
                        str.append("&#");
                        str.append(Integer.toString(ch & 0xFF));
                        str.append(';');
                        break;
                    }
                    // else, default append char
                default: 
                    if (ch < 0x20) {
                        str.append(String.format("\\u%04x", (int) (ch & 0xFF)));
                    } else {
                        str.append(ch);
                    }
            }
        }
        return str.toString();
    }

    /**
     * Covered by the jPOS ISOUtil TCK (ISOUTIL-039).
     * Decodes a literal backslash, lowercase u and four ASCII hexadecimal digits to one UTF-16 code unit; adjacent surrogate escapes form supplementary characters. Invalid/incomplete escapes are retained. Actual Unicode characters are unchanged. Null and empty input return an empty string. XMLPackager field value attributes use this decoding, so literal escape text is interpreted rather than preserved.
     * Reverses the {@code \\uXXXX} escapes produced by {@code escapeUnicode}-style
     * helpers, returning the original characters.
     *
     * @param s string possibly containing {@code \\uXXXX} escapes; may be {@code null}
     * @return decoded string, or empty string when {@code s} is {@code null}
     */
    public static String stripUnicode (String s) {
        StringBuilder sb = new StringBuilder();
        int len = s != null ? s.length() : 0;
        boolean escape = false;
        for (int i = 0; i < len; i++) {
            char ch = s.charAt(i);
            if (ch == '\\' && i < len-5 && isInternalUnicodeSequence(s.substring(i+1, i+6))) {
                sb.append((char) Integer.parseInt(s.substring(i + 2, i + 6), 16));
                i += 5;
            } else
                sb.append(ch);
        }
        return sb.toString();
    }

    /**
     * Covered by the jPOS ISOUtil TCK (ISOUTIL-038).
     * Canonical mode (the default overload) renders CR and LF as literal backslash-u000d and backslash-u000a. Noncanonical mode emits &amp;#13; and &amp;#10;. CRLF emits both in order. Null and empty input return an empty string.
     * XML normalizer (default canonical)
     * @param s source String
     * @return normalized string suitable for XML Output
     */
    public static String normalize (String s) {
        return normalize(s, true);
    }

    /**
     * Covered by the jPOS ISOUtil TCK (ISOUTIL-040).
     * Tokens must match [+-]?[0-9]+ and fit signed 32-bit range. Any malformed, non-ASCII or overflowing token throws NumberFormatException for the whole call. Separators are space, tab, CR, LF and form feed. Order is preserved; no tokens yields an empty array.
     * Converts a whitespace-delimited string of numbers to an int array.
     *
     * @param s whitespace-delimited string of integer values
     * @return array of parsed integers
     * @throws NullPointerException if a required input is null
     * @throws NumberFormatException if any token is malformed, non-ASCII or out of range
     */
    public static int[] toIntArray(String s) {
        StringTokenizer st = new StringTokenizer (s);
        int[] array = new int [st.countTokens()];
        for (int i=0; st.hasMoreTokens(); i++) {
            String token = st.nextToken();
            if (!token.matches("[+-]?[0-9]+")) throw new NumberFormatException("Invalid integer token");
            array[i] = Integer.parseInt(token);
        }
        return array;
    }

    /**
     * Covered by the jPOS ISOUtil TCK (ISOUTIL-040).
     * Splits on space, tab, CR, LF and form feed, retaining token text and order without numeric conversion. No tokens yields an empty array.
     * Converts a whitespace-delimited string of tokens to a String array.
     *
     * @param s whitespace-delimited string of tokens
     * @return array of string tokens
     * @throws NullPointerException if a required input is null
     */
    public static String[] toStringArray(String s) {
        StringTokenizer st = new StringTokenizer (s);
        String[] array = new String [st.countTokens()];
        for (int i=0; st.hasMoreTokens(); i++) 
            array[i] = st.nextToken();
        return array;
    }

    /**
     * Covered by the jPOS ISOUtil TCK (ISOUTIL-033).
     * Returns a fresh exact-length byte prefix without changing the source. Zero length returns a fresh empty array. Negative lengths throw NegativeArraySizeException; lengths above the source size throw ArrayIndexOutOfBoundsException.
     * Trims a byte[] to a certain length
     * @param array the byte[] to be trimmed
     * @param length the wanted length
     * @return the trimmed byte[]
     * @throws NullPointerException if a required input is null
     */
    public static byte[] trim (byte[] array, int length) {
        byte[] trimmedArray = new byte[length];
        System.arraycopy(array, 0, trimmedArray, 0, length);
        return  trimmedArray;
    }

    /**
     * Covered by the jPOS ISOUtil TCK (ISOUTIL-031).
     * Requires at least one ASCII zero. Empty text, spaces, decimal points and non-ASCII zero digits are refused.
     * Returns true if the string is zero-filled (all '0' characters).
     * @param s the string to test
     * @return true if the string is zero-filled ( 0 char filled )
     **/
    public static boolean isZero( String s ) {
        int i = 0, len = s.length();
        while ( i < len && s.charAt( i ) == '0'){
            i++;
        }
        return len > 0 && i >= len;
    }

    /**
     * Covered by the jPOS ISOUtil TCK (ISOUTIL-030).
     * Equivalent to s.trim().isEmpty(): accepts empty input and only UTF-16 characters U+0000 through U+0020. The historical name might better have been isWhiteSpace; this is not the Unicode whitespace predicate.
     * Returns true if trimming U+0000 through U+0020 leaves no characters.
     * @param s the string to test
     * @return true for empty text or only characters removed by String.trim()
     * @throws NullPointerException if a required input is null
     */
    public static boolean isBlank( String s ){
        return s.trim().length() == 0;
    }

    /**
     * Covered by the jPOS ISOUtil TCK (ISOUTIL-029).
     * Accepts only ASCII letters A–Z, a–z and digits 0–9; empty input returns false. Use isAlphaNumericUnicode for Unicode letters and digits.
     * Returns true if the string contains only alphanumeric characters.
     * @param s the string to test
     * @return true if the string is alphanumeric
     **/
    public static boolean isAlphaNumeric ( String s ) {
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (!(c >= '0' && c <= '9' || c >= 'A' && c <= 'Z' || c >= 'a' && c <= 'z')) return false;
        }
        return !s.isEmpty();
    }

    /**
     * Covered by the jPOS ISOUtil TCK (ISOUTIL-029).
     * Accepts only ASCII radix digits: 0–9 and case-insensitive letters with values 10–35. Empty input returns false. A radix outside 2–36 throws IllegalArgumentException even for empty text. Use isNumericUnicode for Unicode code points.
     * Returns true if the string represents a number in the specified radix.
     * @param s the string to test
     * @param radix the radix to use for digit validation
     * @return true if the string represents a valid number in the given radix
     ** @throws IllegalArgumentException if radix is outside 2–36
     */
    public static boolean isNumeric ( String s, int radix ) {
        if (radix < 2 || radix > 36) throw new IllegalArgumentException("Invalid radix");
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            int digit = c >= '0' && c <= '9' ? c - '0'
                : c >= 'A' && c <= 'Z' ? c - 'A' + 10
                : c >= 'a' && c <= 'z' ? c - 'a' + 10 : -1;
            if (digit < 0 || digit >= radix) return false;
        }
        return !s.isEmpty();
    }

    /**
     * Covered by the jPOS ISOUtil TCK (ISOUTIL-032).
     * Width is in UTF-16 code units. Negative widths throw IllegalArgumentException, including on empty input. Zero returns empty text. Original length is compared before trimming: exact-width text is preserved, longer text is sliced, shorter text uses zeropad(String,int), preserving a leading minus.
     * Returns the last n characters of the passed String, left-padding with '0' where required.
     * 
     * @param s String to take from
     * @param n number of characters to take
     * @return selected or zero-padded text
     * @throws ISOException if zero-padding fails
     * @throws NullPointerException if a required input is null
     * @throws IllegalArgumentException if n is negative
     */
    public static String takeLastN(String s,int n) throws ISOException {
        if (n < 0) throw new IllegalArgumentException("Negative width");
        if (s.length()>n) {
            return s.substring(s.length()-n);
        }
        else {
            if (s.length()<n){
                return zeropad(s,n);                
            }
            else {
                return s;
            }
        }
    }

    /**
     * Covered by the jPOS ISOUtil TCK (ISOUTIL-032).
     * Width is in UTF-16 code units. Negative widths throw IllegalArgumentException, including on empty input. Zero returns empty text. Original length is compared before trimming: exact-width text is preserved, longer text is sliced, shorter text uses zeropad(String,int), preserving a leading minus.
     * Returns the first n characters of the passed String, left-padding with '0' where required.
     * 
     * @param s String to take from
     * @param n number of characters to take
     * @return selected or zero-padded text
     * @throws ISOException if zero-padding fails
     * @throws NullPointerException if a required input is null
     * @throws IllegalArgumentException if n is negative
     */
    public static String takeFirstN(String s,int n) throws ISOException {
        if (n < 0) throw new IllegalArgumentException("Negative width");
        if (s.length()>n) {
            return s.substring(0,n);
        }
        else {
            if (s.length()<n){
                return zeropad(s,n);                
            }
            else {
                return s;
            }
        }
    }

    /**
     * Covered by the jPOS ISOUtil TCK (ISOUTIL-036).
     * For non-null elements and delimiters other than backslash, encoders escape delimiters and backslashes and decoders restore them. Zero elements and one empty string share the empty encoding, which decodes to zero elements. With two or more elements, all empty positions survive. Inputs are unchanged.
     * Converts a string[] or multiple strings into one comma-delimited String.
     *
     * Takes care of escaping commas using a backlash
     * @see ISOUtil#commaDecode(String)
     * @param ss string array to be comma encoded
     * @return comma encoded string
     * @throws NullPointerException if a required input is null
     */
    public static String commaEncode (String... ss) {
        return charEncode(',', ss);
    }

    /**
     * Covered by the jPOS ISOUtil TCK (ISOUTIL-036).
     * For non-null elements and delimiters other than backslash, encoders escape delimiters and backslashes and decoders restore them. Zero elements and one empty string share the empty encoding, which decodes to zero elements. With two or more elements, all empty positions survive. Inputs are unchanged.
     * Decodes a comma encoded String as encoded by commaEncode
     * @see ISOUtil#commaEncode(String[])
     * @param s the command encoded String
     * @return String[]
     * Null source returns null.
     */
    public static String[] commaDecode (String s) {
        return charDecode(',', s);
    }

    /**
     * Covered by the jPOS ISOUtil TCK (ISOUTIL-037).
     * Returns the element at a zero-based index or null for any missing index, including negative indexes. Empty source has zero elements; trailing empty elements in nonempty encodings are retained. Null input throws NullPointerException.
     * Decodes a comma encoded String returning element in position i
     * @param s comma encoded string
     * @param i position (starts at 0)
     * @return element in position i of comma encoded string, or null
     * @throws NullPointerException if a required input is null
     */
    public static String commaDecode (String s, int i) {
        String[] ss = commaDecode(s);
        int l = ss.length;
        return i >= 0 && i < l ? ss[i] : null;
    }

    /**
     * Covered by the jPOS ISOUtil TCK (ISOUTIL-036).
     * For non-null elements and delimiters other than backslash, encoders escape delimiters and backslashes and decoders restore them. Zero elements and one empty string share the empty encoding, which decodes to zero elements. With two or more elements, all empty positions survive. Inputs are unchanged.
     * Converts a string[] or multiple strings into one char-delimited String.
     *
     * Takes care of escaping char using a backlash
     *
     * NOTE: for backward compatibility, an empty String returns a zero-length array
     *
     * @see ISOUtil#charDecode(char, String)
     * @param delimiter char used to delimit
     * @param ss string array to be char encoded
     * @return char encoded string
     * @throws NullPointerException if a required input is null
     */
    public static String charEncode (char delimiter, String... ss) {
        StringJoiner sj = new StringJoiner(String.valueOf(delimiter));
        for (String s : ss) {
            if (s == null || s.length() == 0) {
                sj.add("");
                continue;
            }
            StringBuilder sb = new StringBuilder();
            for (char c : s.toCharArray()) {
                if (c == delimiter || c == '\\') {
                    sb.append("\\");
                }
                sb.append(c);
            }
            sj.add(sb.toString());
        }
        return sj.toString();
    }

    /**
     * Covered by the jPOS ISOUtil TCK (ISOUTIL-036).
     * For non-null elements and delimiters other than backslash, encoders escape delimiters and backslashes and decoders restore them. Zero elements and one empty string share the empty encoding, which decodes to zero elements. With two or more elements, all empty positions survive. Inputs are unchanged.
     * Decodes a char encoded String as encoded by charEncode
     * @see ISOUtil#charEncode(char, String[])
     * @param delimiter char used to delimit
     * @param s the char encoded String
     * @return String[]
     * Null source returns null.
     */
    public static String[] charDecode (char delimiter, String s) {
        if (s == null) {
            return null;
        }
        if (s.length() == 0) {
            return new String[0];
        }
        List<String> l = new ArrayList<>();
        StringBuilder sb = new StringBuilder();
        boolean escaped = false;
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (!escaped) {
                if (c == '\\'){
                    escaped = true;
                    continue;
                }
                if (c == delimiter){
                    l.add(sb.toString());
                    sb = new StringBuilder();
                    continue;
                }
            }
            sb.append(c);
            escaped = false;
        }
        l.add(sb.toString());
        return l.toArray(new String[l.size()]);
    }

    /**
     * Covered by the jPOS ISOUtil TCK (ISOUTIL-037).
     * Returns the element at a zero-based index or null for any missing index, including negative indexes. Empty source has zero elements; trailing empty elements in nonempty encodings are retained. Null input throws NullPointerException.
     * Decodes a char encoded String returning element in position i
     * @param s comma encoded string
     * @param delimiter char used to delimit
     * @param i position (starts at 0)
     * @return element in position i of comma encoded string, or null if missing
     * @throws NullPointerException if a required input is null
     */
    public static String charDecode(String s, char delimiter, int i) {
        Objects.requireNonNull(s);
        String[] split = charDecode(delimiter, s);
        return i >= 0 && i < split.length ? split[i] : null;
    }

    /**
     * Tests whole Unicode code points as radix digits. Covered by the jPOS ISOUtil TCK (ISOUTIL-029).
     * @param s text; empty text returns false
     * @param radix radix from 2 through 36
     * @return true when every code point is a digit in the radix
     * @throws IllegalArgumentException if radix is outside 2–36, even for empty text
     * @throws NullPointerException if s is null and the radix is valid
     */
    public static boolean isNumericUnicode(String s, int radix) {
        if (radix < 2 || radix > 36) throw new IllegalArgumentException("Invalid radix");
        return !s.isEmpty() && s.codePoints().allMatch(c -> Character.digit(c, radix) >= 0);
    }

    /**
     * Tests whole Unicode code points as letters or digits. Covered by the jPOS ISOUtil TCK (ISOUTIL-029).
     * @param s text; empty text returns false
     * @return true when every code point is a letter or digit
     * @throws NullPointerException if s is null
     */
    public static boolean isAlphaNumericUnicode(String s) {
        return !s.isEmpty() && s.codePoints().allMatch(Character::isLetterOrDigit);
    }

    // ───── Methods outside current ISOUtil TCK coverage ─────

    private static String protectLegacy(String s, char mask) {
        // Validation for minimum length
        if (s.length() <= 4) {
            char[] maskedArray = new char[s.length()];
            Arrays.fill(maskedArray, mask);// 6 (BIN) + 4 (last digits) = 10
            return new String(maskedArray);
        }
        StringBuilder ps = new StringBuilder(s);

        // Identify the positions of separators (^ and =)
        String separator = s.contains("^") ? "^" : s.contains("=") ? "=" : null;
        int firstSeparatorIndex = separator != null ? ps.indexOf(separator) : s.length();
        if (firstSeparatorIndex < 6) {
            return s; // nothing to do
        }
        int lastDigitIndex = firstSeparatorIndex - 4;

        // Replace characters with underscore except BIN, last four digits and separators
        for (int i = 6; i < lastDigitIndex; i++) {
            ps.setCharAt(i, mask);
        }
        if (separator != null) {
            for (int i = firstSeparatorIndex + 1; i < ps.length(); i++) {
                char c = ps.charAt(i);
                if ((c != '=' && c != '^')) {
                    ps.setCharAt(i, mask);
                }
            }
        }
        return ps.toString();
    }

    /**
     * pad to the right
     * 
     * @param s -
     *            original string
     * @param len -
     *            desired len
     * @param c -
     *            padding char
     * @return padded string
     * @throws ISOException if String's length greater than pad length
     */
    public static String padright(String s, int len, char c) throws ISOException {
        s = s.trim();
        if (s.length() > len)
            throw new ISOException("invalid len " + s.length() + "/" + len);
        StringBuilder d = new StringBuilder(len);
        int fill = len - s.length();
        d.append(s);
        while (fill-- > 0)
            d.append(c);
        return d.toString();
    }

   /**
    * trim String (if not null)
    * @param s String to trim
    * @return String (may be null)
    */
    public static String trim (String s) {
        return s != null ? s.trim() : null;
    }










    private static void validateBcd(String s) {
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if ((c < '0' || c > '9') && c != '=')
                throw new IllegalArgumentException("Invalid BCD character");
        }
    }

    private static int hexDigit(char c) {
        if (c >= '0' && c <= '9') return c - '0';
        if (c >= 'A' && c <= 'F') return c - 'A' + 10;
        if (c >= 'a' && c <= 'f') return c - 'a' + 10;
        throw new IllegalArgumentException("Invalid hexadecimal character");
    }











    /**
     * converts a byte array to printable characters
     * @param b - byte array
     * @return String representation
     */
    public static String dumpString(byte[] b) {
        StringBuilder d = new StringBuilder(b.length * 2);
        for (byte aB : b) {
            char c = (char) aB;
            if (Character.isISOControl(c)) {
                switch (c) {
                    case '\r':
                        d.append("{CR}");
                        break;
                    case '\n':
                        d.append("{LF}");
                        break;
                    case '\000':
                        d.append("{NULL}");
                        break;
                    case '\001':
                        d.append("{SOH}");
                        break;
                    case '\002':
                        d.append("{STX}");
                        break;
                    case '\003':
                        d.append("{ETX}");
                        break;
                    case '\004':
                        d.append("{EOT}");
                        break;
                    case '\005':
                        d.append("{ENQ}");
                        break;
                    case '\006':
                        d.append("{ACK}");
                        break;
                    case '\007':
                        d.append("{BEL}");
                        break;
                    case '\020':
                        d.append("{DLE}");
                        break;
                    case '\025':
                        d.append("{NAK}");
                        break;
                    case '\026':
                        d.append("{SYN}");
                        break;
                    case '\034':
                        d.append("{FS}");
                        break;
                    case '\036':
                        d.append("{RS}");
                        break;
                    default:
                        d.append('[');
                        d.append(hexStrings[(int) aB & 0xFF]);
                        d.append(']');
                        break;
                }
            } else
                d.append(c);

        }
        return d.toString();
    }


    /**
     * bit representation of a BitSet
     * suitable for dumps and debugging
     * @param b - the BitSet
     * @return string representing the bits (i.e. 011010010...)
     */
    public static String bitSet2String (BitSet b) {
        int len = b.size();                             // BBB Should be length()?
        len = len > 128 ? 128: len;                     // BBB existence of 3rd bitmap not considered here
        StringBuilder d = new StringBuilder(len);
        for (int i=0; i<len; i++)
            d.append (b.get(i) ? '1' : '0');
        return d.toString();
    }

    

    
    /**
     * Converts a BitSet to an int value.
     *
     * @param bs the BitSet to convert
     * @return integer representation of the BitSet
     */
    public static int bitSet2Int(BitSet bs) {
        int total = 0;
        int b = bs.length() - 1;
        if (b > 0) {
            int value = (int) Math.pow(2,b);
            for (int i = 0; i <= b; i++) {
                if (bs.get(i))
                    total += value;

                value = value >> 1;
            }
        }
        
        return total;
    }
    
    /**
     * Converts an int value to a BitSet.
     *
     * @param value the integer to convert
     * @return BitSet representation of the value
     */
    public static BitSet int2BitSet(int value) {
        
        return int2BitSet(value,0);
    }

    /**
     * Converts an int value to a BitSet with a given bit offset.
     *
     * @param value  the integer to convert
     * @param offset bit offset to apply when setting bits
     * @return BitSet representation of the value at the given offset
     */
    public static BitSet int2BitSet(int value, int offset) {
        
        BitSet bs = new BitSet();
        
        String hex = Integer.toHexString(value);
        hex2BitSet(bs, hex.getBytes(), offset);
        
        return bs;
    }
























    private static void byte2hexAppend(byte[] bs, int off, int length, StringBuilder sb) {
        if (off < 0 || length < 0 || off > bs.length - length)
            throw new IllegalArgumentException();
        sb.ensureCapacity(sb.length() + length * 2);
        for (int i = off; i < off + length; i++) {
            sb.append(Character.forDigit(bs[i] >>> 4 & 0xf, 16));
            sb.append(Character.forDigit(bs[i] & 0xf, 16));
        }
    }

    /**
     * format double value
     * @param d    the amount
     * @param len  the field len
     * @return a String of fieldLen characters (right justified)
     */
    public static String formatDouble(double d, int len) {
        String prefix = Long.toString((long) d);
        String suffix = Integer.toString (
            (int) (Math.round(d * 100f) % 100) );
        try {
            if (len > 3)
                prefix = ISOUtil.padleft(prefix,len-3,' ');
            suffix = ISOUtil.zeropad(suffix, 2);
        } catch (ISOException e) {
            // should not happen
        }
        return prefix + "." + suffix;
    }






    private static boolean isInternalUnicodeSequence(String s) {
        if (s.length() != 5 || s.charAt(0) != 'u') return false;
        for (int i = 1; i < 5; i++) {
            char c = s.charAt(i);
            if (!(c >= '0' && c <= '9' || c >= 'a' && c <= 'f' || c >= 'A' && c <= 'F')) return false;
        }
        return true;
    }








    /**
     * Bitwise XOR between corresponding byte arrays represented in hex
     * @param op1 hexstring 1
     * @param op2 hexstring 2
     * @return an array of length = the smallest between op1 and op2
     */
    public static String hexor (String op1, String op2) {
        byte[] xor = xor (hex2byte (op1), hex2byte (op2));
        return hexString (xor);
    }






    /** 
     * Causes the currently executing thread to sleep (temporarily cease 
     * execution) for the specified number of milliseconds. The thread 
     * does not lose ownership of any monitors.
     *
     * @param      millis   the length of time to sleep in milliseconds.
     */
    public static void sleep (long millis) {
        if (millis > 0)
            LockSupport.parkNanos(Duration.ofMillis(millis).toNanos());
        else if (millis == 0)
            Thread.yield();
        else
            throw new IllegalArgumentException ("timeout value is negative");
    }

    /**
     * Left unPad with '0'
     * @param s - original string
     * @return zero unPadded string
     */
    public static String zeroUnPad( String s ) {
        return unPadLeft(s, '0');
    }
    /**
     * Right unPad with ' '
     * @param s - original string
     * @return blank unPadded string
     */
    public static String blankUnPad( String s ) {
        return unPadRight(s, ' ');
    }

    /**
     * Unpad from right. 
     * @param s - original string
     * @param c - padding char
     * @return unPadded string.
     */
    public static String unPadRight(String s, char c) {
        int end = s.length();
        if (end == 0)
            return s;
        while ( 0 < end && s.charAt(end-1) == c) end --;
        return 0 < end ? s.substring( 0, end ): s.substring( 0, 1 );
    }

    /**
     * Unpad from left. 
     * @param s - original string
     * @param c - padding char
     * @return unPadded string.
     */
    public static String unPadLeft(String s, char c) {
        int fill = 0, end = s.length();
        if (end == 0)
            return s;
        while ( fill < end && s.charAt(fill) == c) fill ++;
        return fill < end ? s.substring( fill, end ): s.substring( fill-1, end );
    }









    /**
     * Converts a BitSet into an extended binary field
     * used in pack routines. The result is always in the
     * extended format: (16 bytes of length)
     * <br><br>
     * @param b the BitSet
     * @return binary representation
     */
    public static byte[] bitSet2extendedByte ( BitSet b ){
        int len = 128;
        byte[] d = new byte[len >> 3];
        for ( int i=0; i<len; i++ )
            if (b.get(i+1))
                d[i >> 3] |= 0x80 >> i % 8;
        d[0] |= 0x80;
        return d;
    }

    /**
     * Converts a String to an integer of base radix.
     * <br><br>
     * String constraints are:
     * <ul>
     * <li>Number must be less than 10 digits</li>
     * <li>Number must be positive</li>
     * </ul>
     * @param s String representation of number
     * @param radix Number base to use
     * @return integer value of number
     * @throws NumberFormatException if the string contains non-digit characters or exceeds 9 digits
     */
    public static int parseInt (String s, int radix) throws NumberFormatException {
        int length = s.length();
        if (length > 9)
            throw new NumberFormatException ("Number can have maximum 9 digits");
        int result;
        int index = 0;
        int digit = Character.digit (s.charAt(index++), radix);
        if (digit == -1)
            throw new NumberFormatException ("String contains non-digit");
        result = digit;
        while (index < length) {
            result *= radix;
            digit = Character.digit (s.charAt(index++), radix);
            if (digit == -1)
                throw new NumberFormatException ("String contains non-digit");
            result += digit;
        }
        return result;
    }

    /**
     * Converts a String to an integer of radix 10.
     * <br><br>
     * String constraints are:
     * <ul>
     * <li>Number must be less than 10 digits</li>
     * <li>Number must be positive</li>
     * </ul>
     * @param s String representation of number
     * @return integer value of number
     * @throws NumberFormatException if the string contains non-digit characters or exceeds 9 digits
     */
    public static int parseInt (String s) throws NumberFormatException {
        return parseInt (s, 10);
    }

    /**
     * Converts a character array to an integer of base radix.
     * <br><br>
     * Array constraints are:
     * <ul>
     * <li>Number must be less than 10 digits</li>
     * <li>Number must be positive</li>
     * </ul>
     * @param cArray Character Array representation of number
     * @param radix Number base to use
     * @return integer value of number
     * @throws NumberFormatException if the array contains non-digit characters or exceeds 9 digits
     */
    public static int parseInt (char[] cArray, int radix) throws NumberFormatException {
        int length = cArray.length;
        if (length > 9)
            throw new NumberFormatException ("Number can have maximum 9 digits");
        int result;
        int index = 0;
        int digit = Character.digit(cArray[index++], radix);
        if (digit == -1)
            throw new NumberFormatException ("Char array contains non-digit");
        result = digit;
        while (index < length) {
            result *= radix;
            digit = Character.digit(cArray[index++],radix);
            if (digit == -1)
                throw new NumberFormatException ("Char array contains non-digit");
            result += digit;
        }
        return result;
    }

    /**
     * Converts a character array to an integer of radix 10.
     * <br><br>
     * Array constraints are:
     * <ul>
     * <li>Number must be less than 10 digits</li>
     * <li>Number must be positive</li>
     * </ul>
     * @param cArray Character Array representation of number
     * @return integer value of number
     * @throws NumberFormatException if the array contains non-digit characters or exceeds 9 digits
     */
    public static int parseInt (char[] cArray) throws NumberFormatException {
        return parseInt (cArray,10);
    }

    /**
     * Converts a byte array to an integer of base radix.
     * <br><br>
     * Array constraints are:
     * <ul>
     * <li>Number must be less than 10 digits</li>
     * <li>Number must be positive</li>
     * </ul>
     * @param bArray Byte Array representation of number
     * @param radix Number base to use
     * @return integer value of number
     * @throws NumberFormatException if the array contains non-digit characters or exceeds 9 digits
     */
    public static int parseInt (byte[] bArray, int radix) throws NumberFormatException {
        int length = bArray.length;
        if (length > 9)
            throw new NumberFormatException ("Number can have maximum 9 digits");
        int result;
        int index = 0;
        int digit = Character.digit((char)bArray[index++], radix);
        if (digit == -1)
            throw new NumberFormatException ("Byte array contains non-digit");
        result = digit;
        while (index < length) {
            result *= radix;
            digit = Character.digit((char)bArray[index++],radix);
            if (digit == -1)
                throw new NumberFormatException ("Byte array contains non-digit");
            result += digit;
        }
        return result;
    }

    /**
     * Converts a byte array to an integer of radix 10.
     * <br><br>
     * Array constraints are:
     * <ul>
     * <li>Number must be less than 10 digits</li>
     * <li>Number must be positive</li>
     * </ul>
     * @param bArray Byte Array representation of number
     * @return integer value of number
     * @throws NumberFormatException if the array contains non-digit characters or exceeds 9 digits
     */
    public static int parseInt (byte[] bArray) throws NumberFormatException {
        return parseInt (bArray,10);
    }
    private static String hexOffset (int i) {
        i = i>>4 << 4;
        int w = i > 0xFFFF ? 8 : 4;
        try {
            return zeropad (Integer.toString (i, 16), w);
        } catch (ISOException e) {
            // should not happen
            return e.getMessage();
        }
    }

    /**
     * Returns a formatted hexdump of a byte buffer.
     * @param b a byte[] buffer
     * @return hexdump string
     */
    public static String hexdump (byte[] b) {
        return hexdump (b, 0, b.length);
    }

    /**
     * Returns a formatted hexdump of a byte buffer starting at the given offset.
     * @param b a byte[] buffer
     * @param offset starting offset
     * @return hexdump string from offset to end of buffer
     */
    public static String hexdump (byte[] b, int offset) {
        return hexdump (b, offset, b.length-offset);
    }

    /**
     * Returns a formatted hexdump of a byte buffer region.
     * @param b a byte[] buffer
     * @param offset starting offset
     * @param len the number of bytes to dump
     * @return hexdump string for the specified region
     */
    public static String hexdump (byte[] b, int offset, int len) {
        StringBuilder sb    = new StringBuilder ();
        StringBuilder hex   = new StringBuilder ();
        StringBuilder ascii = new StringBuilder ();
        String sep         = "  ";
        String lineSep     = System.getProperty ("line.separator");
        len = offset + len;

        for (int i=offset; i<len; i++) {
            hex.append(hexStrings[(int)b[i] & 0xFF]);
            hex.append (' ');
            char c = (char) b[i];
            ascii.append (c >= 32 && c < 127 ? c : '.');

            int j = i % 16;
            switch (j) {
                case 7 :
                    hex.append (' ');
                    break;
                case 15 :
                    sb.append (hexOffset (i));
                    sb.append (sep);
                    sb.append (hex.toString());
                    sb.append (' ');
                    sb.append (ascii.toString());
                    sb.append (lineSep);
                    hex   = new StringBuilder ();
                    ascii = new StringBuilder ();
                    break;
            }
        }
        if (hex.length() > 0) {
            while (hex.length () < 49)
                hex.append (' ');

            sb.append (hexOffset (len));
            sb.append (sep);
            sb.append (hex.toString());
            sb.append (' ');
            sb.append (ascii.toString());
            sb.append (lineSep);
        }
        return sb.toString();
    }
    /**
     * pads a string with 'F's (useful for pinoffset management)
     * @param s an [hex]string
     * @param len desired length
     * @return string right padded with 'F's
     */
    public static String strpadf (String s, int len) {
        StringBuilder d = new StringBuilder(s);
        while (d.length() < len)
            d.append('F');
        return d.toString();
    }
    /**
     * reverse the effect of strpadf
     * @param s F padded string
     * @return trimmed string
     */
    public static String trimf (String s) {
        if (s != null) {
            int l = s.length();
            if (l > 0) {
                while (--l >= 0) {
                    if (s.charAt (l) != 'F')
                        break;
                }
                s = l == 0 ? "" : s.substring (0, l+1);
            }
        }
        return s;
    }
    

    

    /**
     * Converts a duration in milliseconds to a human-readable string (e.g. "1d 2h 3m 4s 500ms").
     *
     * @param millis duration in milliseconds
     * @return human-readable duration string
     */
    public static String millisToString (long millis) {
        StringBuilder sb = new StringBuilder();
        if (millis < 0) {
            millis = -millis;
            sb.append('-');
        }
        int ms = (int) (millis % 1000);
        millis /= 1000;
        int dd = (int) (millis/86400);
        millis -= dd * 86400;
        int hh = (int) (millis/3600);
        millis -= hh * 3600;
        int mm = (int) (millis/60);
        millis -= mm * 60;
        int ss = (int) millis;
        if (dd > 0) {
            sb.append (Long.toString(dd));
            sb.append ("d ");
        }
        sb.append (zeropad (hh, 2));
        sb.append (':');
        sb.append (zeropad (mm, 2));
        sb.append (':');
        sb.append (zeropad (ss, 2));
        sb.append ('.');
        sb.append (zeropad (ms, 3));
        return sb.toString();
    }

    /**
     * Format a string containing a amount conversion rate in the proper format
     * <p>
     * Format:
     * The leftmost digit (i.e., position 1) of this data element denotes the number of
     * positions the decimal separator must be moved from the right. Positions 2–8 of
     * this data element specify the rate. For example, a conversion rate value of
     * 91234567 in this data element would equate to 0.001234567.
     *
     * @param convRate amount conversion rate
     * @return a string containing a amount conversion rate in the proper format,
     *         which is suitable for creating fields 10 and 11
     * @throws ISOException if zero-padding fails during formatting
     */
    public static String formatAmountConversionRate(double convRate) throws ISOException {
        if (convRate == 0)
            return null;
        BigDecimal cr = new BigDecimal(convRate);
        int x = 7 - cr.precision() + cr.scale();
        String bds = cr.movePointRight(cr.scale()).toString();
        if (x > 9)
            bds = ISOUtil.zeropad(bds, bds.length() + x - 9);
        String ret = ISOUtil.zeropadRight(bds, 7);
        return Math.min(9, x) + ISOUtil.takeFirstN(ret, 7);
    }

    /**
     * Parse currency amount conversion rate string
     * <p>
     * Suitble for parse fields 10 and 11
     *
     * @param convRate amount conversion rate string (8 characters)
     * @return parsed currency amount conversion rate as a double
     * @throws IllegalArgumentException if the string is null or not exactly 8 characters
     */
    public static double parseAmountConversionRate(String convRate) {
        if (convRate == null || convRate.length() != 8)
            throw new IllegalArgumentException("Invalid amount converion rate argument: '" +
                    convRate + "'");
        BigDecimal bd = new BigDecimal(convRate);
        int pow = bd.movePointLeft(7).intValue();
        bd = new BigDecimal(convRate.substring(1));
        return bd.movePointLeft(pow).doubleValue();
    }








    /**
     * Compute card's check digit (LUHN)
     * @param p PAN (without checkdigit)
     * @return the checkdigit
     */
    public static char calcLUHN (String p) {
        int i, crc;
        int odd = p.length() % 2;

        for (i=crc=0; i<p.length(); i++) {
            char c = p.charAt(i);
            if (!Character.isDigit (c)) {
                throw new IllegalArgumentException("Invalid PAN " + p);
            }
            c = (char) (c - '0');
            if (i % 2 != odd)
                crc+= c*2 >= 10 ? c*2 -9 : c*2;
            else
                crc+=c;
        }

        return (char) ((crc % 10 == 0 ? 0 : 10 - crc % 10) + '0');
    }

    /**
     * Generates a string of {@code l} random digits using the given radix.
     *
     * @param r     random number generator to use
     * @param l     number of digits to generate
     * @param radix the radix (base) for digit generation
     * @return string of {@code l} random digits
     */
    public static String getRandomDigits(Random r, int l, int radix) {
        StringBuilder sb = new StringBuilder();
        for (int i=0; i<l; i++) {
            sb.append (r.nextInt(radix));
        }
        return sb.toString();
    }

    // See http://stackoverflow.com/questions/3263892/format-file-size-as-mb-gb-etc
    // and http://physics.nist.gov/cuu/Units/binary.html
    /**
     * Formats a file size in bytes as a human-readable string (e.g. "1.5 MiB").
     *
     * @param size file size in bytes
     * @return human-readable file size string
     */
    public static String readableFileSize(long size) {
        if(size <= 0) return "0";
        final String[] units = new String[] { "Bi", "KiB", "MiB", "GiB", "TiB", "PiB", "EiB" };
        int digitGroups = (int) (Math.log10(size)/Math.log10(1024));
        return new DecimalFormat("#,##0.#").format(size/Math.pow(1024, digitGroups)) + " " + units[digitGroups];
    }
    
    /**
     * At times when the charset is not the default usual one the dump will have more unprintable characters than printable.
     * The charset will allow printing of more printable character. Usually when your data is in EBCDIC format you will run into this.
     * 
     * The standard hexdump that exists would print a byte array of F0F1F2 as 
     * F0 F1 F2        ...
     * 
     * This hexdump, if the Charset.forName("IBM1047") is passedin as charset will print
     * F0 F1 F2       | 123      
     * 
     * 
     * @param array
     *            the array that needs to be dumped.
     * @param offset
     *            From where the data needs to be dumped.
     * @param length
     *            The number of byte that ned to be dumped.
     * @param charSet
     *            The Charset encoding the array is i.
     * @return The hexdump string.
     */
    public static String hexDump(byte[] array, int offset, int length, Charset charSet) {
        // https://gist.github.com/jen20/906db194bd97c14d91df
        final int width = 16;

        StringBuilder builder = new StringBuilder();

        for (int rowOffset = offset; rowOffset < offset + length; rowOffset += width) {
            builder.append(String.format("%06d:  ", rowOffset));

            for (int index = 0; index < width; index++) {
                if (rowOffset + index < array.length) {
                    builder.append(String.format("%02x ", array[rowOffset + index]).toUpperCase());
                }
                else {
                    builder.append("   ");
                }
            }

            if (rowOffset < array.length) {
                int asciiWidth = Math.min(width, array.length - rowOffset);
                builder.append("  |  ");
                builder.append(new String(array, rowOffset, asciiWidth, charSet).replaceAll("\r\n", " ")
                        .replaceAll("\n", " "));
            }

            builder.append(String.format("%n"));
        }

        return builder.toString();
    }

    /**
     * Decodes a hex dump string (as produced by hexdump) back into a byte array.
     *
     * @param s hex dump string to decode
     * @return decoded byte array
     */
    public static byte[] decodeHexDump(String s) {
        return hex2byte(
            Arrays.stream(s.split("\\r\\n|[\\r\\n]"))
                .map(x ->
                         x.replaceAll("^.{4}  ", "").
                             replaceAll("\\s\\s", " ").
                             replaceAll("(([0-9A-F][0-9A-F]\\s){1,16}).*$", "$1").
                             replaceAll("\\s", "")
                ).collect(Collectors.joining()));
    }







    /**
     * Converts each character in the string to its Unicode escape sequence (&#92;uXXXX format).
     *
     * @param input the string to convert
     * @return string with all characters encoded as Unicode escapes
     */
    public static String toUnicodeString(String input) {
        StringBuilder sb = new StringBuilder();
        for (char c : input.toCharArray()) {
            sb.append(String.format("\\u%04x", (int) c));
        }
        return sb.toString();
    }

    /**
     * Converts a string to ASCII by replacing characters above 0x7F with a space.
     *
     * @param s the string to convert
     * @return ASCII-safe string
     */
    public static String toASCII(String s) {
        return toSingleByte (s, 0x7F);
    }

    /**
     * Converts a string to Latin-1 by replacing characters above 0xFF with a space.
     *
     * @param s the string to convert
     * @return Latin-1-safe string
     */
    public static String toLatin(String s) {
        return toSingleByte (s, 0xFF);
    }
    
    private static String toSingleByte(String s, int mask) {
        StringBuilder sb = new StringBuilder();
        s.codePoints().forEach(cp -> {
            if (cp > mask) {
                sb.append(" ");
                if (cp > 0xFFFF) // multi-byte character
                    sb.append(" ");
            } else
                sb.appendCodePoint(cp); // Append the single-byte character
        });
        return sb.toString();
    }

}
