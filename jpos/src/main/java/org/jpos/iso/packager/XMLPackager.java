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

package org.jpos.iso.packager;

import org.jpos.iso.*;
import org.jpos.iso.header.BaseHeader;
import org.jpos.util.LogEvent;
import org.jpos.util.LogSource;
import org.jpos.util.Logger;
import org.xml.sax.Attributes;
import org.xml.sax.InputSource;
import org.xml.sax.SAXException;
import org.xml.sax.XMLReader;
import org.xml.sax.helpers.DefaultHandler;
import org.xml.sax.helpers.XMLReaderFactory;

import java.io.*;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.util.IdentityHashMap;
import java.util.Map;
import java.util.Stack;
import java.util.concurrent.locks.Lock;
import java.util.concurrent.locks.ReentrantLock;

/**
 * Field value attributes decode literal backslash-u plus four ASCII hex digits
 * into UTF-16 code units (ISOUTIL-039). Adjacent surrogate escapes produce a
 * supplementary character. Actual Unicode characters round-trip through UTF-8;
 * literal escape text is interpreted by {@link ISOUtil#stripUnicode(String)}.
 * Malformed or incomplete escapes remain literal.

 * packs/unpacks ISOMsgs into XML representation
 *
 * @author apr@cs.com.uy
 * @version $Id$
 * @see ISOPackager
 */
@SuppressWarnings("unchecked")
public class XMLPackager extends DefaultHandler
                         implements ISOPackager, LogSource
{
    private static final int MAX_ISOMSG_NESTING_DEPTH = 32;
    private static final int MAX_FIELD_NUMBER = Short.MAX_VALUE;
    /** Logger used to emit pack/unpack events. */
    protected Logger logger = null;
    /** Logging realm associated with this packager. */
    protected String realm = null;
    private XMLReader reader;
    private Stack stk;
    private final Map<ISOField, StringBuilder> fieldValues = new IdentityHashMap<>();
    private final StringBuilder headerValue = new StringBuilder();
    private Lock parserLock = new ReentrantLock();

    /** XML element name used for ISO messages. */
    public static final String ISOMSG_TAG    = "isomsg";
    /** XML element name used for ISO fields. */
    public static final String ISOFIELD_TAG  = "field";
    /** XML attribute name holding field identifiers. */
    public static final String ID_ATTR       = "id";
    /** XML attribute name holding scalar values. */
    public static final String VALUE_ATTR    = "value";
    /** XML attribute name holding type metadata. */
    public static final String TYPE_ATTR     = "type";
    /** XML type marker for binary field content. */
    public static final String TYPE_BINARY   = "binary";
    /** XML type marker for bitmap field content. */
    public static final String TYPE_BITMAP   = "bitmap";
    /** XML type marker for amount field content. */
    public static final String TYPE_AMOUNT   = "amount";
    /** XML type marker for dataset field content. */
    public static final String TYPE_DATASET  = "dataset";
    /** XML attribute name holding currency metadata. */
    public static final String CURRENCY_ATTR = "currency";
    /** XML element name used for message headers. */
    public static final String HEADER_TAG    = "header";
    /** XML attribute name used for charset declarations. */
    public static final String ENCODING_ATTR = "encoding";
    /** Literal name for ASCII encoding declarations. */
    public static final String ASCII_ENCODING= "ascii";
    /** XML element name used for datasets. */
    public static final String DATASET_TAG   = "dataset";
    /** XML element name used for dataset elements. */
    public static final String ELEMENT_TAG   = "element";
    /** XML attribute name holding dataset format metadata. */
    public static final String FORMAT_ATTR   = "format";

    // fields that will be forced to be interpreted as binary data
    private int[] binaryFields= null;

    /**
     * Creates an XML packager with a hardened SAX parser configuration.
     *
     * @throws ISOException if the XML reader cannot be created or configured
     */
    public XMLPackager() throws ISOException {
        super();
        stk = new Stack();
        try {
            reader = createXMLReader();

            // some parser restrictions have been set for security and maybe PCI compliance
            setXMLParserFeature("http://xml.org/sax/features/validation", false);
            setXMLParserFeature("http://apache.org/xml/features/disallow-doctype-decl", true);
            setXMLParserFeature("http://xml.org/sax/features/external-general-entities", false);
            setXMLParserFeature("http://xml.org/sax/features/external-parameter-entities", false);
        } catch (Exception e) {
            throw new ISOException (e.toString());
        }
    }

    /**
     * Marks the supplied fields so their XML values are always decoded as binary.
     *
     * @param bfields field numbers to force as binary
     */
    public void forceBinary(int ... bfields) {
        binaryFields= bfields;
    }

    public byte[] pack (ISOComponent c) throws ISOException {
        LogEvent evt = new LogEvent (this, "pack");

        try {
            if (!(c instanceof ISOMsg m))
                throw new ISOException ("cannot pack "+c.getClass());

            // heuristics for initial size 40: a typical <field> with 2 chars of id + 12 of value + 2 indent
            ByteArrayOutputStream out = new ByteArrayOutputStream(40 * (m.getChildren().size()+2));
            PrintStream p = new PrintStream(out, false, StandardCharsets.UTF_8);

            m.setDirection(0);  // avoid "direction=xxxxxx" in XML msg
            m.dump (p, "");
            byte[] b = out.toByteArray();

            if (logger != null)
                evt.addMessage (m);
            return b;
        } catch (ISOException e) {
            evt.addMessage (e);
            throw e;
        } finally {
            Logger.log(evt);
        }
    }

    public int unpack (ISOComponent c, byte[] b) throws ISOException {
        unpack(c, new InputSource(new ByteArrayInputStream(b)));
        return b.length;
    }

    public void unpack (ISOComponent c, InputStream in) throws ISOException, IOException {
        unpack(c, new InputSource(in));
    }

    private void unpack (ISOComponent c, InputSource in) throws ISOException {
        LogEvent evt = new LogEvent (this, "unpack");

        parserLock.lock();
        try {
            if (!(c instanceof ISOMsg m))
                throw new ISOException("Can't call packager on non Composite");

            while (!stk.empty())    // purge from possible previous error
                stk.pop();
            fieldValues.clear();

            reader.parse (in);
            if (stk.empty())
                throw new ISOException ("error parsing");

            ISOMsg m1 = (ISOMsg) stk.pop();
            m.merge (m1);
            m.setHeader (m1.getHeader());

            fixupBinary(m, binaryFields);

            if (logger != null)
                evt.addMessage (m);
        } catch (ISOException e) {
            evt.addMessage (e);
            throw e;
        } catch (IOException e) {
            evt.addMessage (e);
            throw new ISOException (e.toString());
        } catch (SAXException e) {
            evt.addMessage (e);
            throw new ISOException (e.toString());
        } catch (RuntimeException e) {
            evt.addMessage (e);
            throw new ISOException (e.toString(), e);
        } finally {
            fieldValues.clear();
            Logger.log (evt);
            parserLock.unlock();
        }
    }

    public void startElement
        (String ns, String name, String qName, Attributes atts)
        throws SAXException
    {
        try {
            if (name.equals (ISOMSG_TAG)) {
                if (stk.size() >= MAX_ISOMSG_NESTING_DEPTH)
                    throw new SAXException("Maximum isomsg nesting depth exceeded");
                int fieldNumber = parseDecimalId(atts.getValue(ID_ATTR));
                if (fieldNumber >= 0) {
                    if (stk.empty())
                        throw new SAXException ("inner without outer");

                    ISOMsg inner = new ISOMsg(fieldNumber);
                    ((ISOMsg)stk.peek()).set (inner);
                    stk.push (inner);
                } else {
                    stk.push (new ISOMsg(0));
                }
            } else if (name.equals (ISOFIELD_TAG)) {
                int fieldNumber = parseDecimalId(atts.getValue(ID_ATTR));
                ISOMsg m     = (ISOMsg) stk.peek();
                String id    = atts.getValue(ID_ATTR);
                String value = atts.getValue(VALUE_ATTR);
                String type  = atts.getValue(TYPE_ATTR);
                if (id == null || fieldNumber < 0)
                    throw new SAXException ("invalid field");
                value = value == null ? "" : value;

                ISOComponent ic;
                if (TYPE_DATASET.equals(type)) {
                    ic = new ISODatasetField(fieldNumber);
                }
                else if (TYPE_BINARY.equals (type)) {
                    ic = new ISOBinaryField (
                        fieldNumber,
                            ISOUtil.hex2byte (
                                value.getBytes(), 0, value.length()/2
                            )
                        );
                }
                else if (TYPE_AMOUNT.equals (type)) {
                    ic =  new ISOAmount(
                        fieldNumber,
                        Integer.parseInt (atts.getValue(CURRENCY_ATTR)),
                        new BigDecimal (value)
                    );
                }
                else {
                    String normalizedValue = ISOUtil.stripUnicode(value);
                    ISOField field = new ISOField (fieldNumber, normalizedValue);
                    fieldValues.put(field, new StringBuilder(normalizedValue));
                    ic = field;
                }
                m.set (ic);
                stk.push (ic);
            } else if (DATASET_TAG.equals(name)) {
                if (!(stk.peek() instanceof ISODatasetField))
                    throw new SAXException("dataset without dataset field");
                String id = atts.getValue(ID_ATTR);
                String format = atts.getValue(FORMAT_ATTR);
                if (id == null || format == null)
                    throw new SAXException("invalid dataset");
                ISODataset dataset = new ISODataset(parseHexId(id), DatasetFormat.valueOf(format));
                ((ISODatasetField) stk.peek()).addDataset(dataset);
                stk.push(dataset);
            } else if (ELEMENT_TAG.equals(name)) {
                if (!(stk.peek() instanceof ISODataset))
                    throw new SAXException("element without dataset");
                ISODataset dataset = (ISODataset) stk.peek();
                String id = atts.getValue(ID_ATTR);
                String value = atts.getValue(VALUE_ATTR);
                if (id == null)
                    throw new SAXException("invalid dataset element");
                int elementId = dataset.getFormat() == DatasetFormat.TLV ? parseHexId(id) : parseDecimalOrHexId(id);
                byte[] bytes = value == null ? new byte[0] : ISOUtil.hex2byte(value.getBytes(), 0, value.length() / 2);
                dataset.addElement(elementId, new ISOBinaryField(elementId, bytes), dataset.getFormat() == DatasetFormat.TLV && DatasetElement.isConstructedTag(elementId));
            } else if (HEADER_TAG.equals (name)) {
                BaseHeader bh = new BaseHeader();
                bh.setAsciiEncoding (ASCII_ENCODING.equalsIgnoreCase(atts.getValue(ENCODING_ATTR)));
                headerValue.setLength(0);
                stk.push (bh);
            }
        } catch (ISOException e) {
            throw new SAXException ("ISOException unpacking XML dataset", e);
        }
    }

    public void characters (char ch[], int start, int length) {
        Object obj = stk.peek();
        if (obj instanceof ISOField) {
            StringBuilder value = fieldValues.get(obj);
            if (value != null)
                value.append(ch, start, length);
        }
        else if (obj instanceof BaseHeader) {
            headerValue.append(ch, start, length); // may arrive in several chunks
        }
    }

    public void endElement (String ns, String name, String qname)
        throws SAXException
    {
        if (name.equals (ISOMSG_TAG)) {
            ISOMsg m = (ISOMsg) stk.pop();
            if (stk.empty())
                stk.push (m); // push outer message
        } else if (DATASET_TAG.equals(name)) {
            stk.pop();
        } else if (ISOFIELD_TAG.equals (name)) {
            Object field = stk.pop();
            if (field instanceof ISOField) {
                StringBuilder value = fieldValues.remove(field);
                if (value != null) {
                    try {
                        ((ISOField) field).setValue(value.toString());
                    } catch (ISOException e) {
                        throw new SAXException("ISOException unpacking XML field", e);
                    }
                }
            }
        } else if (HEADER_TAG.equals (name)) {
            BaseHeader h = (BaseHeader) stk.pop();
            if (headerValue.length() > 0) {
                String s = headerValue.toString();
                headerValue.setLength(0);
                if (h.isAsciiEncoding()) {
                    h.unpack (s.getBytes());
                } else {
                    h.unpack (ISOUtil.hex2byte (s));
                }
            }
            ISOMsg m = (ISOMsg) stk.peek ();
            m.setHeader (h);
        }
    }

    // we may want to force fome fields to be interpreted as binary data
    /**
     * Converts selected message fields from hexadecimal strings into binary values.
     *
     * @param m message being adjusted
     * @param bfields field numbers to convert
     * @throws ISOException if any field cannot be converted
     */
    protected void fixupBinary(ISOMsg m, int[] bfields) throws ISOException {
        if (bfields != null) {
            for (int f : bfields) {
                if (m.hasField(f)) {
                    ISOComponent c = m.getComponent(f);
                    if (c instanceof ISOField)
                        m.set(f, ((ISOField) c).getBytes());
                }
            }
        }
    }

    public String getFieldDescription(ISOComponent m, int fldNumber) {
        return "Data element " + fldNumber;
    }
    public void setLogger (Logger logger, String realm) {
        this.logger = logger;
        this.realm  = realm;
    }
    public String getRealm () {
        return realm;
    }
    public Logger getLogger() {
        return logger;
    }
    public ISOMsg createISOMsg () {
        return new ISOMsg();
    }
    public String getDescription () {
        return getClass().getName();
    }

    /**
     * Creates the SAX reader used to parse XML ISO messages.
     *
     * @return configured XML reader instance
     * @throws SAXException if the reader cannot be created
     */
    protected XMLReader createXMLReader () throws SAXException {
        XMLReader reader;
        try {
            reader = XMLReaderFactory.createXMLReader();
        } catch (SAXException e) {
            reader = XMLReaderFactory.createXMLReader (
                System.getProperty(
                    "org.xml.sax.driver",
                    "org.apache.crimson.parser.XMLReaderImpl"
                )
            );
        }

        reader.setContentHandler(this);
        reader.setErrorHandler(this);
        return reader;
    }

    /**
     * Sets a SAX feature on the underlying XML parser.
     *
     * @param fname feature name URI
     * @param val feature value to apply
     * @throws SAXException if the parser rejects the feature
     */
    public void setXMLParserFeature(String fname, boolean val) throws SAXException  {
        reader.setFeature(fname, val);
    }

    private int parseDecimalId(String id) throws SAXException {
        if (id == null)
            return -1;
        int n;
        try {
            n = Integer.parseInt(id);
        } catch (NumberFormatException ex) {
            throw new SAXException("Invalid id " + id, ex);
        }
        if (n > MAX_FIELD_NUMBER)
            throw new SAXException("Invalid id " + id);
        return n;
    }

    private int parseDecimalOrHexId(String id) throws SAXException {
        int n;
        try {
            n = id.startsWith("0x") || id.startsWith("0X") ? Integer.parseInt(id.substring(2), 16) : Integer.parseInt(id);
        } catch (NumberFormatException ex) {
            throw new SAXException("Invalid id " + id, ex);
        }
        if (n < 0)
            throw new SAXException("Invalid id " + id);
        return n;
    }

    private int parseHexId(String id) throws SAXException {
        int n;
        try {
            String normalized = id.startsWith("0x") || id.startsWith("0X") ? id.substring(2) : id;
            n = Integer.parseInt(normalized, 16);
        } catch (NumberFormatException ex) {
            throw new SAXException("Invalid hex id " + id, ex);
        }
        if (n < 0)
            throw new SAXException("Invalid hex id " + id);
        return n;
    }
}
