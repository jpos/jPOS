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

/**
 * ISOFieldPackager Binary Numeric
 *
 * @author apr@cs.com.uy
 * @version $Id$
 * @see ISOComponent
 */
public class IFB_NUMERIC extends ISOStringFieldPackager {
    /** Default constructor. */
    public IFB_NUMERIC() {
        super(LeftPadder.ZERO_PADDER, DigitsOnly.RIGHT_PADDED, NullPrefixer.INSTANCE);
    }
    /**
     * Constructs a packager with the given length and description.
     * @param len - field len
     * @param description symbolic descrption
     * @param isLeftPadded if true, apply padding
     */
    public IFB_NUMERIC(int len, String description, boolean isLeftPadded) {
        super(len, description, LeftPadder.ZERO_PADDER,
                isLeftPadded ? DigitsOnly.LEFT_PADDED : DigitsOnly.RIGHT_PADDED,
                NullPrefixer.INSTANCE);
    }

    /** Must override ISOFieldPackager method to set the Interpreter correctly */
    public void setPad(boolean pad)
    {
        setInterpreter(pad ? DigitsOnly.LEFT_PADDED : DigitsOnly.RIGHT_PADDED);
        this.pad = pad;
    }

    /**
     * BCD interpreter that rejects nibbles above 9 on unpack. Padding nibbles
     * are not part of the uninterpreted value and are not checked.
     */
    private static final class DigitsOnly implements Interpreter {
        static final DigitsOnly LEFT_PADDED = new DigitsOnly(BCDInterpreter.LEFT_PADDED);
        static final DigitsOnly RIGHT_PADDED = new DigitsOnly(BCDInterpreter.RIGHT_PADDED);

        private final BCDInterpreter bcd;

        private DigitsOnly(BCDInterpreter bcd) {
            this.bcd = bcd;
        }

        @Override
        public void interpret(String data, byte[] b, int offset) {
            bcd.interpret(data, b, offset);
        }

        @Override
        public String uninterpret(byte[] rawData, int offset, int length) throws ISOException {
            String s;
            try {
                s = bcd.uninterpret(rawData, offset, length);
            } catch (IllegalArgumentException e) {
                throw new ISOException("Invalid BCD digit", e);
            }
            for (int i = 0; i < s.length(); i++) {
                char c = s.charAt(i);
                if (c < '0' || c > '9')
                    throw new ISOException("Invalid BCD digit at position " + i);
            }
            return s;
        }

        @Override
        public int getPackedLength(int nDataUnits) {
            return bcd.getPackedLength(nDataUnits);
        }
    }
}
