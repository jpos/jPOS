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

package org.jpos.tlv;

import org.jpos.iso.ISOBinaryField;
import org.jpos.iso.ISOComponent;
import org.jpos.iso.ISOException;
import org.jpos.iso.ISOField;
import org.jpos.iso.ISOMsg;

import java.util.LinkedList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;

/**
 * Abstract base for {@link TagSequence} implementations.
 * @author Vishnu Pillai
 */
public abstract class TagSequenceBase implements TagSequence {

    private final String tag;
    private final TreeMap<String, List<TagValue>> tagMap = new TreeMap();
    private final LinkedList<TagValue> orderedList = new LinkedList();

    /** Default constructor. */
    public TagSequenceBase() {
        this.tag = "Root";
    }

    /**
     * Constructs a sequence anchored under the given tag.
     *
     * @param tag tag identifier
     */
    protected TagSequenceBase(String tag) {
        this.tag = tag;
    }

    @Override
    public boolean isComposite() {
        return true;
    }

    @Override
    public Map<String, List<TagValue>> getChildren() {
        return tagMap;
    }

    @Override
    public synchronized void add(TagValue tagValue) {
        String tag = tagValue.getTag();
        LinkedList<TagValue> values = (LinkedList<TagValue>) tagMap.get(tag);
        if (values == null) {
            values = new LinkedList();
            tagMap.put(tag, values);
        }
        values.add(tagValue);
        orderedList.add(tagValue);
    }

    @Override
    public List<TagValue> getOrderedList() {
        return orderedList;
    }

    @Override
    public String getTag() {
        return tag;
    }

    @Override
    public synchronized boolean hasTag(String tag) {
        return tagMap.containsKey(tag);
    }

    @Override
    public Object getValue() throws ISOException {
        return null;
    }

    @Override
    public synchronized TagValue getFirst(String tag) {
        TagValue tagValue = null;
        LinkedList<TagValue> values = (LinkedList<TagValue>) tagMap.get(tag);
        if (values != null) {
            tagValue = values.peekFirst();
        }
        return tagValue;
    }

    @Override
    public synchronized List<TagValue> get(String tag) {
        return (LinkedList<TagValue>) tagMap.get(tag);
    }

    @Override
    public synchronized Map<String, List<TagValue>> getAll() {
        return tagMap;
    }

    @Override
    public synchronized void writeTo(ISOMsg isoMsg) throws ISOException {
        int maxField = isoMsg.getMaxField();
        List<TagValue> tagValueList = getOrderedList();
        if (maxField > Integer.MAX_VALUE - tagValueList.size())
            throw new ISOException("Invalid field number " + maxField);
        int fieldNumber = 0;
        for (TagValue tagValue : tagValueList) {
            Object value = tagValue.getValue();
            if (value != null) {
                ISOComponent subField;
                if (value instanceof byte[]) {
                    subField = new ISOBinaryField(fieldNumber + maxField + 1, (byte[]) value);
                } else if (value instanceof String) {
                    subField = new ISOField(fieldNumber + maxField + 1, (String) value);
                } else if (value instanceof TagSequence) {
                    TagSequence subSequence = (TagSequence) tagValue;
                    subField = new ISOMsg(fieldNumber + maxField + 1);
                    subSequence.writeTo((ISOMsg) subField);
                } else if (value instanceof ISOMsg) {
                    ISOMsgTagValue subSequence = (ISOMsgTagValue) tagValue;
                    subField = subSequence.getValue();
                    subField.setFieldNumber(fieldNumber + maxField + 1);
                } else {
                    throw new ISOException("Unknown TagValue subclass: " + tagValue.getClass());
                }
                isoMsg.set(new ISOTaggedField(tagValue.getTag(), subField));
            }
            fieldNumber++;
        }
    }

    @Override
    public synchronized void readFrom(ISOMsg isoMsg) throws ISOException {
        Set keys = isoMsg.getChildren().keySet();
        int minField = -1;
        for (Object o : keys) {
            int i = (Integer) o;
            if (i < 0)
                continue;
            ISOComponent child = isoMsg.getComponent(i);
            if (child instanceof ISOTaggedField) {
                minField = i;
                break;
            }
        }
        if (minField == -1) {
            //No TaggedFields to read
            return;
        }
        for (Object o : keys) {
            int i = (Integer) o;
            if (i < minField)
                continue;
            ISOComponent child = isoMsg.getComponent(i);
            if (child != null) {
                if (child instanceof ISOTaggedField) {
                    TagValue tagValue;
                    ISOTaggedField taggedSubField = (ISOTaggedField) child;
                    ISOComponent delegate = taggedSubField.getDelegate();
                    if (delegate instanceof ISOMsg) {
                        Map subChildren = delegate.getChildren();
                        boolean allTaggedValue = true;
                        for (Object subChild : subChildren.values()) {
                            if (!(subChild instanceof ISOTaggedField)) {
                                allTaggedValue = false;
                                break;
                            }
                        }
                        if (allTaggedValue) {
                            tagValue = createTagValueSequence(taggedSubField.getTag());
                            ((TagSequence) tagValue).readFrom((ISOMsg) delegate);
                        } else {
                            tagValue = new ISOMsgTagValue(getTag(), isoMsg);
                        }
                    } else if (delegate instanceof ISOBinaryField) {
                        tagValue = createBinaryTagValuePair(taggedSubField.getTag(), taggedSubField.getBytes());
                    } else if (delegate instanceof ISOField) {
                        tagValue = createLiteralTagValuePair(taggedSubField.getTag(), taggedSubField.getValue().toString());
                    } else {
                        throw new ISOException("Unknown ISOComponent subclass in ISOTaggedField: " + delegate.getClass());
                    }
                    this.add(tagValue);
                } else {
                    throw new ISOException("Children after first ISOTaggedField should be instance of ISOTaggedField." +
                            " Field " + i + " is not an ISOTaggedField");
                }
            }
        }

    }

    /**
     * Creates a new nested TagSequence for the given tag identifier.
     * @param tag the tag identifier for the new nested sequence
     * @return a new TagSequence for the given tag
     */
    protected abstract TagSequence createTagValueSequence(String tag);

    /**
     * Creates a new literal string TagValue pair.
     * @param tag the tag identifier
     * @param value the literal string value
     * @return a new TagValue containing the string value
     * @throws ISOException on encoding error
     */
    protected abstract TagValue createLiteralTagValuePair(String tag, String value) throws ISOException;

    /**
     * Creates a new binary TagValue pair.
     * @param tag the tag identifier
     * @param value the binary value bytes
     * @return a new TagValue containing the binary value
     * @throws ISOException on encoding error
     */
    protected abstract TagValue createBinaryTagValuePair(String tag, byte[] value) throws ISOException;

}
