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

import java.util.ArrayList;
import java.util.Arrays;
import java.util.EnumSet;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.HashSet;
import java.util.StringTokenizer;
import java.util.TreeMap;
import java.io.Serializable;
import java.nio.charset.StandardCharsets;
import java.util.regex.Pattern;
import java.util.regex.PatternSyntaxException;

import org.jpos.core.*;
import org.jpos.iso.*;
import org.jpos.rc.CMF;
import org.jpos.rc.Result;
import org.jpos.transaction.Context;
import org.jpos.transaction.ContextConstants;
import org.jpos.transaction.TransactionParticipant;
import org.jpos.util.Caller;

import static org.jpos.transaction.ContextConstants.*;

/**
 * Transaction participant that validates the presence and shape of selected
 * ISOMsg fields against the configured rules, marking the transaction with
 * {@link CMF}-coded errors when validation fails.
 *
 * <p>The {@code mandatory} and {@code optional} properties may each be declared
 * more than once. Their values are concatenated in declaration order, with a
 * comma between lists, so shared field lists can be extended per participant.
 *
 * <p>A token of the form {@code trigger:group:group...} declares a conditional rule:
 * when {@code trigger} is present, at least one field of every group must be present.
 * A group is a single field or several alternatives separated by {@code '|'}, so
 * {@code 5:50} requires 50 whenever 5 is present, and {@code 48:48.1|48.2:48.3}
 * requires 48.3 and one of 48.1 or 48.2 whenever 48 is present. The rule is split on
 * {@code ':'} first, so {@code '|'} only binds inside a group: {@code a:b|c:d} reads as
 * "a present implies (b or c) and d". There is no grouping syntax, so "(b and c) or d"
 * cannot be expressed. Both lists are parsed once at configuration time; a token with an
 * empty trigger, group or alternative (such as {@code 5:}, {@code 5::50} or {@code 48:|48.1})
 * is rejected with a {@link ConfigurationException}.
 *
 * <p>Fields named by number in {@code mandatory} or {@code optional} are checked for presence
 * only. Their content can be validated with two more properties, applied to fields present in
 * the message (absent fields are left to the presence rules):
 * <ul>
 *   <li>{@code pattern.<field>}: a regular expression the whole value must match
 *       ({@link java.util.regex.Matcher#matches()}). The field may be a subfield path as
 *       accepted by {@link ISOMsg#getString(String)}, for example {@code pattern.43.1}.</li>
 *   <li>{@code printable}: a space or comma separated list of fields (or subfield paths) that
 *       may contain only printable characters, that is Unicode {@code \p{Print}} plus the space.
 *       C0 and C1 control characters and DEL are rejected; Latin-1 and other non-control
 *       letters are accepted.</li>
 * </ul>
 * A value that fails either check fails the transaction with {@link CMF#INVALID_FIELD}; the
 * failure message names the configured path but not the value. Binary fields and subfields are
 * checked against their hexadecimal representation. These properties do not declare fields, so
 * a field checked here must still appear in {@code mandatory} or {@code optional} unless
 * {@code allow-extra-fields} is set. Patterns and paths are validated at configuration time; an
 * invalid regular expression or a malformed path is rejected with a
 * {@link ConfigurationException} naming the property.
 *
 * <p><b>Composite and dataset fields.</b> A path may address a dataset element of an
 * {@link ISODatasetField}, with the path grammar of {@link ISOMsg#findDatasetElements(String)}:
 * dataset identifier, then element identifier, for a field with a dataset envelope. In
 * {@code cmfv3.xml}, DE-43 (card acceptor name/location) is such a field, for example
 * {@code 43.0x71.2} (name) and {@code 43.0x71.4} (city) in DBM dataset {@code 0x71}, or
 * {@code 43.0x01.0x80} in TLV dataset {@code 0x01}. In the legacy {@code cmf.xml}, DE-43 is a
 * plain composite and its subfields are {@code 43.2}, {@code 43.4}. The rules are:
 * <ul>
 *   <li>Every occurrence of a repeated dataset element is checked.</li>
 *   <li>A dataset element value that is binary (any TLV element, or a DBM element with a binary
 *       packager) carries no charset and is decoded as ISO-8859-1; a DBM element read by a
 *       character packager is checked as that packager decoded it.</li>
 *   <li>{@code printable} on a whole composite or dataset field (for example
 *       {@code printable 43}) checks every leaf: composite subfields as
 *       {@link ISOMsg#getString(int)} reads them, dataset elements as above.</li>
 *   <li>A constructed TLV element is never read as text, because its value is the encoding of
 *       its children: a {@code printable} walk or a {@code pattern.<path>} that reaches one
 *       fails.</li>
 *   <li>{@code pattern.<path>} on a whole composite or dataset field fails, as it has no single
 *       String value.</li>
 *   <li>An absent field or element is not a failure.</li>
 * </ul>
 *
 * <p>The {@code TID} and {@code MID} special names accept word characters and the space
 * (up to 16 and 15 characters respectively); tabs, newlines and other whitespace are rejected.
 *
 * <p>Additional correlation names publish values under the matching
 * {@link ContextConstants} key:
 * <ul>
 *   <li>{@code APPROVAL_CODE}: DE-38, 1–6 ASCII letters, digits or spaces, not all spaces.</li>
 *   <li>{@code RRN}: DE-37, 1–12 ASCII letters, digits or spaces, not all spaces.</li>
 *   <li>{@code STAN}: DE-11, 1–12 ASCII digits (including six-digit legacy STANs).</li>
 *   <li>{@code LIFECYCLE_ID}: DE-21, a {@link LifeCycleId}; exactly 19 bytes with an
 *       alphanumeric support indicator, 15 alphanumeric/space trace bytes and three BCD bytes.
 *       Both binary fields and packager-backed composite fields are accepted.</li>
 * </ul>
 * The first three values are Strings: padding, case and leading zeros are preserved.
 * An absent optional value publishes no key; an absent mandatory value fails with
 * {@link CMF#MISSING_FIELD}. Invalid values fail with {@link CMF#INVALID_FIELD}, without
 * including their content in the error. Numeric declarations remain presence-only and do
 * not extract these keys. Profiles can tighten the text rules with {@code pattern.11},
 * {@code pattern.37} and {@code pattern.38}; lifecycle business rules belong downstream.
 *
 * <p>Sample configuration:
 * <pre>{@code
 * <participant class="org.jpos.transaction.participant.CheckFields">
 *   <property name="mandatory" value="41 42" />
 *   <property name="optional"  value="43" />
 *   <property name="pattern.42" value="[0-9A-Z ]{15}" />
 *   <property name="printable" value="41 42 43" />
 * </participant>
 * }</pre>
 */
public class CheckFields implements TransactionParticipant, Configurable {
    /** Default constructor; no instance state to initialise. */
    public CheckFields() {}
    private Configuration cfg;
    private String request;
    private Pattern PCODE_PATTERN = Pattern.compile("^[\\d|\\w]{6}$");
    private Pattern TID_PATTERN = Pattern.compile("^[\\w ]{1,16}");
    private Pattern MID_PATTERN = Pattern.compile("^[\\w ]{1,15}");
    private static final Pattern APPROVAL_CODE_PATTERN = Pattern.compile("[A-Za-z0-9 ]{1,6}");
    private static final Pattern RRN_PATTERN = Pattern.compile("[A-Za-z0-9 ]{1,12}");
    private static final Pattern STAN_PATTERN = Pattern.compile("[0-9]{1,12}");
    private static final Pattern LIFECYCLE_TEXT_PATTERN = Pattern.compile("[A-Za-z0-9][A-Za-z0-9 ]{15}");
    private static final Pattern PRINTABLE_PATTERN = Pattern.compile("[\\p{Print} ]*", Pattern.UNICODE_CHARACTER_CLASS);
    private static final String PATTERN_PREFIX = "pattern.";
    private Pattern TRANSMISSION_TIMESTAMP_PATTERN = Pattern.compile("^\\d{10}");
    private Pattern LOCAL_TIMESTAMP_PATTERN = Pattern.compile("^\\d{14}");
    private Pattern CAPTUREDATE_PATTERN = Pattern.compile("^\\d{4}");
    private Pattern ORIGINAL_DATA_ELEMENTS_PATTERN = Pattern.compile("^\\d{30,41}$");
    private boolean ignoreCardValidation = false;
    private boolean allowExtraFields = false;
    private Pattern track1Pattern = null;
    private Pattern track2Pattern = null;
    private List<Rule> mandatoryRules = List.of();
    private List<Rule> optionalRules = List.of();
    private Map<String,Pattern> contentPatterns = Map.of();
    private List<String> printableFields = List.of();

    /**
     * One token of a {@code mandatory} or {@code optional} list, parsed once at configuration time.
     * Either a special name handled by a dedicated parser, or a field path with zero or more
     * conditional groups (an AND of OR-groups).
     */
    private record Rule(ContextConstants special, String trigger, String[][] groups) {}

    private static final EnumSet<ContextConstants> SPECIAL = EnumSet.of(
      PCODE, CARD, TID, MID, TRANSMISSION_TIMESTAMP, TRANSACTION_TIMESTAMP,
      POS_DATA_CODE, CAPTURE_DATE, AMOUNT, ORIGINAL_DATA_ELEMENTS,
      APPROVAL_CODE, RRN, STAN, LIFECYCLE_ID
    );

    public int prepare (long id, Serializable context) {
        Context ctx = (Context) context;
        Result rc = ctx.getResult();
        try {
            ISOMsg m = ctx.get (request);
            if (m == null) {
                ctx.getResult().fail(CMF.INVALID_TRANSACTION, Caller.info(), "'%s' not available in Context", request);
                return ABORTED | NO_JOIN | READONLY;
            }
            Set<String> validFields = new HashSet<>();
            assertFields (ctx, m, mandatoryRules, true, validFields, rc);
            assertFields (ctx, m, optionalRules, false, validFields, rc);
            assertContent (m, rc);
            if (!allowExtraFields) assertNoExtraFields (m, validFields, rc);
        } catch (Throwable t) {
            rc.fail(CMF.SYSTEM_ERROR, Caller.info(), t.getMessage());
            ctx.log(t);
        }
        return (rc.hasFailures() ? ABORTED : PREPARED) | NO_JOIN | READONLY;
    }

    public void setConfiguration (Configuration cfg) throws ConfigurationException {
        this.cfg = cfg;
        mandatoryRules = parseRules(cfg.getAll("mandatory"), "mandatory");
        optionalRules = parseRules(cfg.getAll("optional"), "optional");
        request = cfg.get ("request", ContextConstants.REQUEST.toString());
        ignoreCardValidation = cfg.getBoolean("ignore-card-validation", false);
        allowExtraFields = cfg.getBoolean("allow-extra-fields", false);
        String t1 = cfg.get("track1-pattern", null);
        if (t1 != null) {
            track1Pattern = Pattern.compile(t1);
        }
        String t2 = cfg.get("track2-pattern", null);
        if (t2 != null) {
            track2Pattern = Pattern.compile(t2);
        }
        contentPatterns = parsePatterns(cfg);
        printableFields = parseFieldList(cfg.getAll("printable"));
        for (String field : printableFields)
            validatePath("printable", field);
    }

    /**
     * Rejects a malformed field path at configuration time, using the strict path grammar of
     * {@link ISOMsg#findDatasetElements(String)}, so a typo does not turn into a
     * {@code SYSTEM_ERROR} on every transaction.
     */
    private static void validatePath (String property, String path) throws ConfigurationException {
        try {
            new ISOMsg().findDatasetElements(path);
        } catch (IllegalArgumentException | ISOException e) {
            throw new ConfigurationException(String.format("invalid property '%s': %s", property, e.getMessage()), e);
        }
    }

    private static Map<String,Pattern> parsePatterns (Configuration cfg) throws ConfigurationException {
        Map<String,Pattern> patterns = new TreeMap<>();
        for (String key : cfg.keySet()) {
            if (!key.startsWith(PATTERN_PREFIX))
                continue;
            String field = key.substring(PATTERN_PREFIX.length());
            if (field.isEmpty())
                throw new ConfigurationException(String.format("invalid property '%s': missing field", key));
            validatePath(key, field);
            String regex = cfg.get(key, null);
            if (regex == null)
                throw new ConfigurationException(String.format("invalid property '%s': missing value", key));
            try {
                patterns.put(field, Pattern.compile(regex));
            } catch (PatternSyntaxException e) {
                throw new ConfigurationException(String.format("invalid property '%s': %s", key, e.getDescription()), e);
            }
        }
        return Collections.unmodifiableMap(patterns);
    }

    private static List<String> parseFieldList (String[] lists) {
        List<String> fields = new ArrayList<>();
        StringTokenizer st = new StringTokenizer (String.join(",", lists), ", ");
        while (st.hasMoreTokens())
            fields.add(st.nextToken());
        return List.copyOf(fields);
    }

    private static List<Rule> parseRules (String[] lists, String property) throws ConfigurationException {
        List<Rule> rules = new ArrayList<>();
        StringTokenizer st = new StringTokenizer (String.join(",", lists), ", ");
        while (st.hasMoreTokens()) {
            String s = st.nextToken();
            ContextConstants k = null;
            try {
                k = ContextConstants.valueOf(s);
            } catch (IllegalArgumentException ignored) { }
            if (k != null && SPECIAL.contains(k)) {
                rules.add(new Rule(k, null, null));
                continue;
            }
            String[] parts = s.split(":", -1);
            String[][] groups = new String[parts.length - 1][];
            for (int i=1; i<parts.length; i++)
                groups[i-1] = parts[i].split("\\|", -1);
            if (parts[0].isEmpty() || Arrays.stream(groups).flatMap(Arrays::stream).anyMatch(String::isEmpty))
                throw new ConfigurationException(
                  String.format("invalid %s token '%s': empty trigger, group or alternative", property, s)
                );
            rules.add(new Rule(null, parts[0], groups));
        }
        return rules;
    }

    private void assertFields(Context ctx, ISOMsg m, List<Rule> rules, boolean mandatory, Set<String> validFields, Result rc) {
        for (Rule r : rules) {
            if (r.special() != null) {
                switch (r.special()) {
                    case PCODE:
                        putPCode(ctx, m, mandatory, validFields, rc);
                        break;
                    case CARD:
                        putCard(ctx, m, mandatory, validFields, rc);
                        break;
                    case TID:
                        putTid(ctx, m, mandatory, validFields, rc);
                        break;
                    case MID:
                        putMid(ctx, m, mandatory, validFields, rc);
                        break;
                    case TRANSMISSION_TIMESTAMP:
                        putTimestamp(ctx, m, TRANSMISSION_TIMESTAMP.toString(), 7, TRANSMISSION_TIMESTAMP_PATTERN, mandatory, validFields, rc);
                        break;
                    case TRANSACTION_TIMESTAMP:
                        putTimestamp(ctx, m, TRANSACTION_TIMESTAMP.toString(), 12, LOCAL_TIMESTAMP_PATTERN, mandatory, validFields, rc);
                        break;
                    case POS_DATA_CODE:
                        putPDC(ctx, m, mandatory, validFields, rc);
                        break;
                    case CAPTURE_DATE:
                        putCaptureDate(ctx, m, mandatory, validFields, rc);
                        break;
                    case AMOUNT:
                        putAmount(ctx, m, mandatory, validFields, rc);
                        break;
                    case APPROVAL_CODE:
                        putIdentifier(ctx, m, APPROVAL_CODE, 38, APPROVAL_CODE_PATTERN, mandatory, validFields, rc);
                        break;
                    case RRN:
                        putIdentifier(ctx, m, RRN, 37, RRN_PATTERN, mandatory, validFields, rc);
                        break;
                    case STAN:
                        putIdentifier(ctx, m, STAN, 11, STAN_PATTERN, mandatory, validFields, rc);
                        break;
                    case LIFECYCLE_ID:
                        putLifeCycleId(ctx, m, mandatory, validFields, rc);
                        break;
                    case ORIGINAL_DATA_ELEMENTS:
                        putOriginalDataElements(ctx, m, mandatory, validFields, rc);
                        break;
                }
            } else {
                assertRule(m, r, mandatory, validFields, rc);
            }
        }
    }

    /**
     * Evaluates a field rule parsed by {@link #parseRules}. A plain field has no groups.
     * When the trigger field is present, at least one field of every group must be present
     * too. The trigger and every alternative are considered valid fields regardless of the
     * outcome.
     */
    private void assertRule (ISOMsg m, Rule r, boolean mandatory, Set<String> validFields, Result rc) {
        String trigger = r.trigger();
        boolean present = m.hasField(trigger);
        if (mandatory && !present)
            rc.fail(CMF.MISSING_FIELD, Caller.info(), trigger);
        validFields.add(trigger);
        for (String[] group : r.groups()) {
            boolean satisfied = !present;
            for (String f : group) { // no short-circuit: every alternative is a valid field
                validFields.add(f);
                satisfied |= m.hasField(f);
            }
            if (!satisfied)
                rc.fail(CMF.MISSING_FIELD, Caller.info(), "%s (required by %s)", String.join("|", group), trigger);
        }
    }
    /**
     * Applies {@code pattern.<path>} and {@code printable} content checks to the fields and
     * dataset elements present in the message. Absent fields and elements are left to the
     * presence rules. A failure names the configured path only, never the value, which may
     * hold binary data; each configured path fails at most once.
     */
    private void assertContent (ISOMsg m, Result rc) throws ISOException {
        for (Map.Entry<String,Pattern> e : contentPatterns.entrySet()) {
            String path = e.getKey();
            if (!matchesPattern(m, path, e.getValue()))
                rc.fail(CMF.INVALID_FIELD, Caller.info(), "%s", path);
        }
        for (String path : printableFields) {
            if (!isPrintable(m, path))
                rc.fail(CMF.INVALID_FIELD, Caller.info(), "%s", path);
        }
    }

    /**
     * Whole-value match of a field, subfield or dataset element. Every occurrence of a
     * dataset element must match. A present field or element without a text value (a
     * composite, a dataset field, a constructed TLV element) cannot match.
     */
    private static boolean matchesPattern (ISOMsg m, String path, Pattern pattern) throws ISOException {
        List<DatasetElement> elements = m.findDatasetElements(path);
        if (!elements.isEmpty()) {
            for (DatasetElement element : elements) {
                String s = elementText(element);
                if (s == null || !pattern.matcher(s).matches())
                    return false;
            }
            return true;
        }
        if (!m.hasField(path))
            return true;
        String s = m.getString(path);
        return s != null && pattern.matcher(s).matches();
    }

    /**
     * Printable check of a field, subfield or dataset element. A composite field or a dataset
     * field is walked down to its leaves.
     */
    private static boolean isPrintable (ISOMsg m, String path) throws ISOException {
        List<DatasetElement> elements = m.findDatasetElements(path);
        if (!elements.isEmpty()) {
            for (DatasetElement element : elements) {
                if (!isPrintable(element))
                    return false;
            }
            return true;
        }
        if (!m.hasField(path))
            return true;
        ISOComponent c = m.getComponent(path);
        if (c instanceof ISOMsg || c instanceof ISODatasetField)
            return isPrintable(c);
        String s = m.getString(path);
        return s != null && isPrintable(s);
    }

    /**
     * Walks a composite or dataset field. Composite leaves are read as
     * {@link ISOMsg#getString(int)} reads them (binary as hexadecimal); bitmaps are skipped.
     */
    private static boolean isPrintable (ISOComponent c) throws ISOException {
        if (c instanceof ISODatasetField field) {
            for (Dataset dataset : field.getDatasets()) {
                for (DatasetElement element : dataset.getElements()) {
                    if (!isPrintable(element))
                        return false;
                }
            }
            return true;
        }
        if (c instanceof ISOMsg composite) {
            for (Object o : composite.getChildren().entrySet()) {
                Map.Entry<?,?> entry = (Map.Entry<?,?>) o;
                ISOComponent child = (ISOComponent) entry.getValue();
                if (child instanceof ISOBitMap)
                    continue;
                if (child instanceof ISOMsg || child instanceof ISODatasetField) {
                    if (!isPrintable(child))
                        return false;
                    continue;
                }
                String s = composite.getString((Integer) entry.getKey());
                if (s == null || !isPrintable(s))
                    return false;
            }
            return true;
        }
        return false;
    }

    private static boolean isPrintable (DatasetElement element) throws ISOException {
        ISOComponent c = element.getComponent();
        if (!element.isConstructed() && (c instanceof ISOMsg || c instanceof ISODatasetField))
            return isPrintable(c);
        String s = elementText(element);
        return s != null && isPrintable(s);
    }

    private static boolean isPrintable (String s) {
        return PRINTABLE_PATTERN.matcher(s).matches();
    }

    /**
     * The text of a dataset element, or {@code null} when it has none. A constructed TLV
     * element is never read as text: its value is the encoding of its children. Binary
     * values (TLV elements, binary DBM elements) carry no charset and are decoded as
     * ISO-8859-1, one character per byte.
     */
    private static String elementText (DatasetElement element) throws ISOException {
        if (element.isConstructed())
            return null;
        Object value = element.getValue();
        if (value instanceof String s)
            return s;
        if (value instanceof byte[] b)
            return new String(b, StandardCharsets.ISO_8859_1);
        return null;
    }

    private void assertNoExtraFields (ISOMsg m, Set validFields, Result rc) {
        StringBuilder sb = new StringBuilder();
        for (Object o : m.getChildren().keySet()) {
            int i = (Integer) o;
            if (i < 1) // we start at 1, MTI is always valid
                continue;
            String s = Integer.toString (i);
            if (m.hasField(i) && !validFields.contains (s)) {
                if (sb.length() > 0)
                    sb.append (' ');
                sb.append (s);
            }
        }
        if (sb.length() > 0)
            rc.fail(CMF.EXTRA_FIELD, Caller.info(), sb.toString());
    }

    private void putCard (Context ctx, ISOMsg m, boolean mandatory, Set<String> validFields, Result rc) {
        boolean hasCard = m.hasAny("2", "14", "35", "45");
        if (!mandatory && !hasCard)
            return; // nothing to do, card is optional

        try {
            Card.Builder cb = Card.builder();
            if (track1Pattern != null)
                cb.withTrack1Builder(Track1.builder().pattern(track1Pattern));
            if (track2Pattern != null)
                cb.withTrack2Builder(Track2.builder().pattern(track2Pattern));
            cb.isomsg(m);
            if (ignoreCardValidation)
                cb.validator(null);
            Card card = cb.build();
            ctx.put (ContextConstants.CARD.toString(), card);
            if (card.hasTrack1())
                validFields.add("45");
            if (card.hasTrack2())
                validFields.add("35");
            if (card.getPan() != null && m.hasField(2))
                validFields.add("2");
            if (card.getExp() != null && m.hasField(14))
                validFields.add("14");
        } catch (InvalidCardException e) {
            validFields.addAll(Arrays.asList("2", "14", "35", "45"));
            if (hasCard) {
                rc.fail(CMF.INVALID_CARD_NUMBER, Caller.info(), e.getMessage());
            } else if (mandatory) {
                rc.fail(CMF.MISSING_FIELD, Caller.info(), e.getMessage());
            }
        }
    }

    private void putPCode (Context ctx, ISOMsg m, boolean mandatory, Set<String> validFields, Result rc) {
        if (m.hasField(3)) {
            String s = m.getString(3);

            validFields.add("3");
            if (PCODE_PATTERN.matcher(s).matches()) {
                ctx.put(ContextConstants.PCODE.toString(), m.getString(3));
            } else
                rc.fail(CMF.INVALID_FIELD, Caller.info(), "Invalid PCODE '%s'", s);
        } else if (mandatory) {
            rc.fail(CMF.MISSING_FIELD, Caller.info(), "PCODE");
        }
    }

    private void putIdentifier(Context ctx, ISOMsg m, ContextConstants key, int field,
                               Pattern pattern, boolean mandatory, Set<String> validFields, Result rc) {
        validFields.add(Integer.toString(field));
        if (!m.hasField(field)) {
            if (mandatory)
                rc.fail(CMF.MISSING_FIELD, Caller.info(), key.toString());
            return;
        }
        Object value = m.getValue(field);
        if (value instanceof String s && !s.isBlank() && pattern.matcher(s).matches())
            ctx.put(key.toString(), s);
        else
            rc.fail(CMF.INVALID_FIELD, Caller.info(), key.toString());
    }

    private void putLifeCycleId(Context ctx, ISOMsg m, boolean mandatory, Set<String> validFields, Result rc) {
        validFields.add("21");
        if (!m.hasField(21)) {
            if (mandatory)
                rc.fail(CMF.MISSING_FIELD, Caller.info(), LIFECYCLE_ID.toString());
            return;
        }
        try {
            byte[] data = m.getComponent(21) instanceof ISOMsg composite ? composite.pack() : m.getBytes(21);
            if (data == null || data.length != LifeCycleId.WIRE_LENGTH
                || !LIFECYCLE_TEXT_PATTERN.matcher(new String(data, 0, 16, StandardCharsets.ISO_8859_1)).matches())
                throw new IllegalArgumentException();
            for (int i = 16; i < data.length; i++)
                if ((data[i] & 0x0f) > 9 || ((data[i] & 0xff) >>> 4) > 9)
                    throw new IllegalArgumentException();
            ctx.put(LIFECYCLE_ID.toString(), LifeCycleId.unpack(data));
        } catch (ISOException | IllegalArgumentException e) {
            rc.fail(CMF.INVALID_FIELD, Caller.info(), LIFECYCLE_ID.toString());
        }
    }

    private void putTid (Context ctx, ISOMsg m, boolean mandatory, Set<String> validFields, Result rc) {
        if (m.hasField(41)) {
            String s = m.getString(41);
            validFields.add("41");
            if (TID_PATTERN.matcher(s).matches()) {
                ctx.put(ContextConstants.TID.toString(), m.getString(41));
            } else
                rc.fail(CMF.INVALID_FIELD, Caller.info(), "Invalid TID '%s'", s);
        } else if (mandatory) {
            rc.fail(CMF.MISSING_FIELD, Caller.info(), "TID");
        }
    }

    private void putMid (Context ctx, ISOMsg m, boolean mandatory, Set<String> validFields, Result rc) {
        if (m.hasField(42)) {
            String s = m.getString(42);
            validFields.add("42");
            if (MID_PATTERN.matcher(s).matches()) {
                ctx.put(ContextConstants.MID.toString(), m.getString(42));
            } else
                rc.fail(CMF.INVALID_FIELD, Caller.info(), "Invalid MID '%s'", s);
        } else if (mandatory) {
            rc.fail(CMF.MISSING_FIELD, Caller.info(), "MID");
        }
    }
    private void putTimestamp (Context ctx, ISOMsg m, String key, int fieldNumber, Pattern ptrn, boolean mandatory, Set<String> validFields, Result rc) {
        if (m.hasField(fieldNumber)) {
            String s = m.getString(fieldNumber);
            validFields.add(Integer.toString(fieldNumber));
            if (ptrn.matcher(s).matches())
                ctx.put (key, ISODate.parseISODate(s));
            else
                rc.fail(CMF.INVALID_FIELD, Caller.info(), "Invalid %s '%s'", key, s);
        } else if (mandatory) {
            rc.fail(CMF.MISSING_FIELD, Caller.info(), TRANSMISSION_TIMESTAMP.toString());
        }
    }

    private void putCaptureDate (Context ctx, ISOMsg m, boolean mandatory, Set<String> validFields, Result rc) {
        if (m.hasField(17)) {
            String s = m.getString(17);
            validFields.add("17");
            if (CAPTUREDATE_PATTERN.matcher(s).matches())
                ctx.put (CAPTURE_DATE.toString(), ISODate.parseISODate(s + "120000"));
            else
                rc.fail(CMF.INVALID_FIELD, Caller.info(), "Invalid %s '%s'", CAPTURE_DATE, s);
        } else if (mandatory) {
            rc.fail(CMF.MISSING_FIELD, Caller.info(), CAPTURE_DATE.toString());
        }
    }

    private void putPDC (Context ctx, ISOMsg m, boolean mandatory, Set<String> validFields, Result rc) {
        if (m.hasField(22)) {
            byte[] b = m.getBytes(22);
            validFields.add("22");
            if (b.length != 16) {
                rc.fail(
                  CMF.INVALID_FIELD,
                  Caller.info(), "Invalid %s '%s'",
                  ContextConstants.POS_DATA_CODE.toString(),
                  ISOUtil.hexString(b)
                );
            }
            else {
                ctx.put(ContextConstants.POS_DATA_CODE.toString(), PosDataCode.valueOf(m.getBytes(22)));
            }
        } else if (mandatory) {
            rc.fail(CMF.MISSING_FIELD, Caller.info(), ContextConstants.POS_DATA_CODE.toString());
        }
    }

    private void putAmount (Context ctx, ISOMsg m, boolean mandatory,Set<String> validFields, Result rc) {
        Object o4 = m.getComponent(4);
        Object o5 = m.getComponent(5);
        ISOAmount a4 = null;
        ISOAmount a5 = null;
        if (o4 instanceof ISOAmount) {
            a4 = (ISOAmount) o4;
            validFields.add("4");
        }
        if (o5 instanceof ISOAmount) {
            a5 = (ISOAmount) o5;
            validFields.add("5");
        }
        if (a5 != null) {
            ctx.put (AMOUNT.toString(), a5);
            if (a4 != null) {
                ctx.put (LOCAL_AMOUNT.toString(), a4);
            }
        } else if (a4 != null) {
            ctx.put (AMOUNT.toString(), a4);
        }
        if (mandatory && (a4 == null && a5 == null))
            rc.fail(CMF.MISSING_FIELD, Caller.info(), ContextConstants.AMOUNT.toString());
    }

    private void putOriginalDataElements (Context ctx, ISOMsg m, boolean mandatory, Set<String> validFields, Result rc) {
        String s = m.getString(56);
        if (s != null) {
            validFields.add("56");
            if (ORIGINAL_DATA_ELEMENTS_PATTERN.matcher(s).matches()) {
                ctx.put (ORIGINAL_MTI.toString(), s.substring(0,4));
                ctx.put (ORIGINAL_STAN.toString(), s.substring(4,16));
                ctx.put (ORIGINAL_TIMESTAMP.toString(), ISODate.parseISODate (s.substring(16,30)));
            } else {
                rc.fail(CMF.INVALID_FIELD, Caller.info(), "Invalid %s '%s'", ORIGINAL_DATA_ELEMENTS, s);
            }
        } else if (mandatory) {
            rc.fail(CMF.MISSING_FIELD, Caller.info(), ContextConstants.ORIGINAL_DATA_ELEMENTS.toString());
        }
    }
}
