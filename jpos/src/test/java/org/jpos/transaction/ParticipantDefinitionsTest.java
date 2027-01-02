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

package org.jpos.transaction;

import org.jdom2.Element;
import org.jdom2.input.SAXBuilder;
import org.jpos.core.Configurable;
import org.jpos.core.Configuration;
import org.jpos.core.ConfigurationException;
import org.jpos.core.XmlConfigurable;
import org.jpos.q2.Q2;
import org.jpos.space.Space;
import org.jpos.space.SpaceFactory;
import org.jpos.iso.ISOUtil;
import org.jpos.util.Destroyable;
import org.jpos.util.LogSource;
import org.jpos.util.Logger;
import org.jpos.util.NameRegistrar;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.io.Serializable;
import java.io.StringReader;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.TimeUnit;
import java.util.stream.Collectors;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Participants defined once under {@code <participant-definitions>} and placed in a route with
 * {@code <participant ref="..."/>}.
 */
@SuppressWarnings("unchecked")
@Timeout(value = 60, unit = TimeUnit.SECONDS, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
public class ParticipantDefinitionsTest {
    private static final String SPACE = "lspace:participant-definitions-test";
    private static final String TRACE = "TRACE";
    private static final String DONE = "DONE";
    private static final String P = Recorder.class.getName();

    /** Every Recorder created, in creation order. */
    private static final List<Recorder> CREATED = Collections.synchronizedList(new ArrayList<>());

    private static Q2 q2;
    private static Space<String, Context> sp;

    private static final String AUDIT_BODY =
        "<property name='label' value='audit' />"
      + "<property name='category' value='payments' />";

    private static final String ROUTE_INLINE =
        participant("label' value='audit' /><property name='category' value='payments")
      + selector()
      + "<group name='online'>"
      +   participant("label' value='authorize")
      +   participant("label' value='audit' /><property name='category' value='payments")
      + "</group>"
      + done();

    private static final String ROUTE_REFS =
        "<participant-definitions>"
      +   "<participant id='audit' class='" + P + "' realm='audit'>" + AUDIT_BODY + "</participant>"
      +   "<participant id='unused' class='" + P + "'><property name='label' value='unused' /></participant>"
      + "</participant-definitions>"
      + "<participant ref='audit' />"
      + selector()
      + "<group name='online'>"
      +   participant("label' value='authorize")
      +   "<participant ref='audit' />"
      + "</group>"
      + done();

    /** name, slow definition, slow reference, late definition, late reference, expected outcome. */
    private static final String[][] LIMITS = {
        { "pd-limit-0", "timeout='60000'", "",                "max-time='60000'", "",                 "commit" },
        { "pd-limit-1", "timeout='1'",     "",                "",                 "",                 "abort" },
        { "pd-limit-2", "timeout='60000'", "timeout='1'",     "",                 "",                 "abort" },
        { "pd-limit-3", "timeout='1'",     "timeout='60000'", "",                 "",                 "commit" },
        { "pd-limit-4", "",                "",                "max-time='1'",     "",                 "abort" },
        { "pd-limit-5", "",                "",                "max-time='60000'", "max-time='1'",     "abort" },
        { "pd-limit-6", "",                "",                "max-time='1'",     "max-time='60000'", "commit" },
    };

    @BeforeAll
    public static void setUp(@TempDir Path deployDir) throws IOException {
        sp = SpaceFactory.getSpace(SPACE);
        deploy(deployDir, "pd-inline", ROUTE_INLINE);
        deploy(deployDir, "pd-refs", ROUTE_REFS);
        deploy(deployDir, "pd-other",
            "<participant-definitions>"
          +   "<participant id='audit' class='" + P + "'><property name='label' value='other-audit' /></participant>"
          + "</participant-definitions>"
          + "<participant ref='audit' />"
          + "<participant ref='missing' enabled='false' />"
          + done());
        deploy(deployDir, "pd-switch",
            "<participant-definitions>"
          +   "<participant id='debug' class='" + P + "' enabled='false'><property name='label' value='debug' /></participant>"
          +   "<participant id='trace' class='" + P + "' enabled='true'><property name='label' value='trace' /></participant>"
          + "</participant-definitions>"
          + "<participant ref='debug' />"
          + "<participant ref='trace' />"
          + "<participant ref='trace' enabled='false' />"
          + selector()
          + "<group name='online'>"
          +   "<participant ref='debug' />"
          +   "<participant ref='debug' enabled='true' />"
          + "</group>"
          + done());
        deploy(deployDir, "pd-xml",
            "<participant-definitions>"
          +   "<participant id='x' class='" + XmlRecorder.class.getName() + "'>"
          +     "<property name='label' value='x' />"
          +     "<mode>defined</mode>"
          +   "</participant>"
          + "</participant-definitions>"
          + "<participant ref='x' />"
          + selector()
          + "<group name='online'>"
          +   "<participant ref='x'><mode>online</mode></participant>"
          +   "<participant ref='x'><property name='label' value='x' /><property name='category' value='own' /></participant>"
          + "</group>"
          + done());
        deploy(deployDir, "pd-override",
            "<participant-definitions>"
          +   "<participant id='audit' class='" + P + "'>"
          +     "<property name='label' value='audit' />"
          +     "<property name='category' value='payments' />"
          +     "<property name='tag' value='a' /><property name='tag' value='b' />"
          +     "<requires>ALLOWED</requires>"
          +   "</participant>"
          + "</participant-definitions>"
          + "<participant ref='audit' />"
          + "<participant ref='audit'>"
          +   "<property name='category' value='batch' />"
          +   "<property name='tag' value='c' />"
          +   "<requires>ALLOWED, HIDDEN</requires>"
          + "</participant>"
          + "<participant ref='audit' />"
          + done());
        for (String[] limit : LIMITS)
            deploy(deployDir, limit[0],
                "<participant-definitions>"
              +   "<participant id='slow' class='" + P + "' " + limit[1] + ">"
              +     "<property name='label' value='slow' /><property name='sleep' value='50' />"
              +   "</participant>"
              +   "<participant id='late' class='" + P + "' " + limit[3] + ">"
              +     "<property name='label' value='late' />"
              +   "</participant>"
              + "</participant-definitions>"
              + "<participant ref='slow' " + limit[2] + " />"
              + "<participant ref='late' " + limit[4] + " />"
              + done());
        deploy(deployDir, "pd-logging",
            "<participant-definitions>"
          +   "<participant id='audit' class='" + P + "' logger='pd-defined' realm='defined'>"
          +     "<property name='label' value='audit' />"
          +   "</participant>"
          + "</participant-definitions>"
          + "<participant ref='audit' />"
          + "<participant ref='audit' logger='pd-placed' realm='placed' />"
          + done());
        deploy(deployDir, "pd-context",
            "<participant-definitions>"
          +   "<participant id='needs' class='" + P + "'>"
          +     "<property name='label' value='needs' />"
          +     "<requires>ALLOWED</requires>"
          +   "</participant>"
          + "</participant-definitions>"
          + "<participant ref='needs' />"
          + done());
        q2 = new Q2(deployDir.toString());
        q2.start();
        assertTrue(q2.ready(20000L));
    }

    @AfterAll
    public static void tearDown() {
        if (q2 != null)
            q2.shutdown(true);
    }

    @BeforeEach
    public void started() {
        for (String tm : new String[] { "pd-inline", "pd-refs", "pd-other", "pd-switch", "pd-xml", "pd-override", "pd-context" })
            assertNotNull(NameRegistrar.getIfExists(tm), tm + " did not start");
    }

    // ---------- equivalence with the inline form ----------

    @Test
    public void referencesRunLikeTheSameParticipantsWrittenInline() {
        for (String route : new String[] { null, "online" }) {
            for (boolean abort : new boolean[] { false, true }) {
                List<String> inline = run("pd-inline", route, abort);
                List<String> refs = run("pd-refs", route, abort);
                assertEquals(inline, refs, "route=" + route + " abort=" + abort);
                assertEquals(route == null ? 1 : 2, count(refs, "audit:prepare"), refs.toString());
                assertEquals(abort ? 0 : (route == null ? 1 : 2), count(refs, "audit:commit"), refs.toString());
                assertEquals(abort ? (route == null ? 1 : 2) : 0, count(refs, "audit:abort"), refs.toString());
            }
        }
        assertEquals(
            List.of("audit:prepare", "selector:prepare", "authorize:prepare", "audit:prepare", "done:prepare"),
            prepares(run("pd-refs", "online", false)));
    }

    // ---------- instances ----------

    @Test
    public void everyReferenceGetsItsOwnInstanceAndUnusedDefinitionsGetNone() {
        List<Recorder> audits = created("pd-refs", "audit");
        assertEquals(2, audits.size(), "one instance for each reference");
        assertNotSame(audits.get(0), audits.get(1));
        for (Recorder r : audits) {
            assertEquals("payments", r.category);
            assertEquals(1, r.configured);
        }
        assertTrue(created("pd-refs", "unused").isEmpty(), "an unused definition was instantiated");

        List<Integer> first = auditIdentities();
        List<Integer> second = auditIdentities();
        assertEquals(first, second, "instances are reused across transactions");
        assertEquals(2, first.stream().distinct().count(), first.toString());
    }

    @Test
    public void sameIdInTwoManagersNamesDifferentDefinitions() {
        assertEquals(1, created("pd-other", "other-audit").size());
        assertTrue(created("pd-other", "audit").isEmpty());
        assertEquals(List.of("other-audit:prepare", "done:prepare"), prepares(run("pd-other", null, false)));
    }

    @Test
    public void disablingADefinitionRemovesEveryReferenceToIt() {
        assertTrue(created("pd-switch", "debug").isEmpty(), "a disabled definition was instantiated");
        assertEquals(1, created("pd-switch", "trace").size(), "an enabled definition runs where its reference is enabled");
        assertEquals(List.of("trace:prepare", "selector:prepare", "done:prepare"),
            prepares(run("pd-switch", "online", false)));
    }

    @Test
    public void xmlContentOfAReferenceIsGivenToTheParticipantAfterItsDefinition() {
        List<Recorder> created = created("pd-xml", "x");
        assertEquals(3, created.size());
        XmlRecorder plain = (XmlRecorder) created.get(0);
        XmlRecorder online = (XmlRecorder) created.get(1);
        XmlRecorder propertiesOnly = (XmlRecorder) created.get(2);
        assertEquals(List.of("defined"), plain.xml, "an empty reference adds no call");
        assertEquals(List.of("defined", "online"), online.xml);
        assertEquals(1, online.configured, "the properties are applied once");
        assertEquals(List.of("defined"), propertiesOnly.xml, "properties alone add no call");
        assertEquals("own", propertiesOnly.category);
    }

    @Test
    public void aReferenceCanReplacePropertiesAndContextDeclarations() {
        List<Recorder> audits = created("pd-override", "audit");
        assertEquals(3, audits.size());
        Context ctx = new Context();
        ctx.put("ALLOWED", "yes");
        ctx.put("HIDDEN", "yes");
        run("pd-override", ctx);
        for (int i : new int[] { 0, 2 }) {
            assertEquals("payments", audits.get(i).category, "the definition is not changed by another reference");
            assertEquals(List.of("a", "b"), audits.get(i).tags);
            assertEquals(List.of("ALLOWED"), audits.get(i).seen);
        }
        Recorder batch = audits.get(1);
        assertEquals("batch", batch.category);
        assertEquals("audit", batch.label, "a property the reference does not name keeps its defined value");
        assertEquals(List.of("c"), batch.tags, "every value of a replaced property is replaced");
        assertEquals(List.of("ALLOWED", "HIDDEN"), batch.seen);
        assertEquals(1, batch.configured);
    }

    @Test
    public void timeLimitsComeFromTheDefinitionUnlessTheReferenceSetsThem() {
        for (String[] limit : LIMITS) {
            List<String> trace = run(limit[0], null, false);
            assertTrue(trace.contains("done:" + limit[5]), String.join(" ", limit) + " -> " + trace);
        }
    }

    @Test
    public void loggerAndRealmComeFromTheDefinitionUnlessTheReferenceSetsThem() {
        List<Recorder> audits = created("pd-logging", "audit");
        assertEquals(2, audits.size());
        assertEquals("defined", audits.get(0).realm);
        assertEquals("pd-defined", audits.get(0).logger.getName());
        assertEquals("placed", audits.get(1).realm);
        assertEquals("pd-placed", audits.get(1).logger.getName());
    }

    @Test
    public void participantsThatAreEqualAreStillTrackedOneByOne() throws Exception {
        String twin = Twin.class.getName();
        TransactionManager tm = manager("pd-twins",
            "<participant-definitions>"
          +   "<participant id='t' class='" + twin + "'><property name='label' value='twin' /></participant>"
          + "</participant-definitions>"
          + "<participant ref='t'><requires>ALLOWED</requires></participant>"
          + "<participant ref='t'><requires>HIDDEN</requires></participant>"
          + done());
        tm.init();
        List<Recorder> twins = created("pd-twins", "twin");
        assertEquals(2, twins.size());
        assertEquals(twins.get(0), twins.get(1));
        tm.start();
        try {
            Context ctx = new Context();
            ctx.put("ALLOWED", "yes");
            ctx.put("HIDDEN", "yes");
            run("pd-twins", ctx);
            assertEquals(List.of("ALLOWED"), twins.get(0).seen);
            assertEquals(List.of("HIDDEN"), twins.get(1).seen);
        } finally {
            tm.stop();
        }
        for (Recorder r : twins)
            assertEquals(1, r.destroyed);
    }

    @Test
    public void aParticipantThatChangesItsElementDoesNotAffectOtherReferences() throws Exception {
        TransactionManager tm = manager("pd-detach",
            "<participant-definitions>"
          +   "<participant id='d' class='" + Detaching.class.getName() + "'>"
          +     "<property name='label' value='detaching' /><mode>defined</mode>"
          +   "</participant>"
          + "</participant-definitions>"
          + "<participant ref='d' /><participant ref='d' /><participant ref='d' realm='x' />");
        tm.initService();
        List<Recorder> created = created("pd-detach", "detaching");
        assertEquals(3, created.size());
        for (Recorder r : created)
            assertEquals(List.of("defined"), ((XmlRecorder) r).xml);
    }

    @Test
    public void aParticipantThatDetachesItsElementDoesNotRemoveTheNextOneFromTheRoute() throws Exception {
        String owner = Owning.class.getName();
        TransactionManager tm = manager("pd-owning",
            "<participant-definitions>"
          +   "<participant id='o' class='" + owner + "'><property name='label' value='ref' /></participant>"
          + "</participant-definitions>"
          + "<participant ref='o'><mode>first</mode></participant>"
          + "<participant ref='o'><mode>second</mode></participant>"
          + "<participant class='" + owner + "'><property name='label' value='inline' /><mode>third</mode></participant>"
          + "<participant class='" + owner + "'><property name='label' value='inline' /><mode>fourth</mode></participant>"
          + done());
        tm.init();
        assertEquals(2, created("pd-owning", "ref").size());
        assertEquals(2, created("pd-owning", "inline").size());
        tm.start();
        try {
            assertEquals(List.of("ref:prepare", "ref:prepare", "inline:prepare", "inline:prepare", "done:prepare"),
                prepares(run("pd-owning", null, false)));
        } finally {
            tm.stop();
        }
    }

    @Test
    public void namespacedContentOfAReferenceIsTheParticipants() throws Exception {
        TransactionManager tm = manager("pd-ns",
            "<participant-definitions>"
          +   "<participant id='x' class='" + XmlRecorder.class.getName() + "'>"
          +     "<property name='label' value='x' /><property name='category' value='defined' /><mode>defined</mode>"
          +   "</participant>"
          + "</participant-definitions>"
          + "<participant ref='x' xmlns:app='urn:app' xml:base='file:/included.xml'>"
          +   "<app:property name='category' value='ignored' /><mode>placed</mode>"
          + "</participant>");
        tm.initService();
        XmlRecorder x = (XmlRecorder) created("pd-ns", "x").get(0);
        assertEquals("defined", x.category, "a property in another namespace is not an override");
        assertEquals(List.of("defined", "placed"), x.xml);
    }

    @Test
    public void contextDeclarationsOfADefinitionApply() {
        Context ctx = new Context();
        ctx.put("ALLOWED", "yes");
        ctx.put("HIDDEN", "no");
        run("pd-context", ctx);
        Recorder needs = created("pd-context", "needs").get(0);
        assertEquals(List.of("ALLOWED"), needs.seen, "the participant sees what its definition requires, and only that");
    }

    @Test
    public void referencedParticipantsAreDestroyedOnce(@TempDir Path dir) throws Exception {
        TransactionManager tm = manager("pd-destroy",
            "<participant-definitions>"
          +   "<participant id='a' class='" + P + "'><property name='label' value='a' /></participant>"
          + "</participant-definitions>"
          + "<participant ref='a' /><participant ref='a' />");
        tm.initService();
        List<Recorder> created = created("pd-destroy", "a");
        assertEquals(2, created.size());
        tm.startService();
        tm.stopService();
        for (Recorder r : created)
            assertEquals(1, r.destroyed);
    }

    // ---------- descriptors that must not start ----------

    @Test
    public void invalidDescriptorsFailInitialization() throws Exception {
        String def = "<participant-definitions><participant id='a' class='" + P + "' /></participant-definitions>";
        String[][] cases = {
            { "<participant-definitions><participant id='a' class='" + P + "' /><participant id='a' class='" + P + "' /></participant-definitions>",
              "'a' already defined" },
            { "<participant-definitions><participant class='" + P + "' /></participant-definitions>", "without an id" },
            { "<participant-definitions><participant id=' ' class='" + P + "' /></participant-definitions>", "without an id" },
            { "<participant-definitions><participant id='a' /></participant-definitions>", "'a' has no class" },
            { "<participant-definitions><participant id='a' class=' ' /></participant-definitions>", "'a' has no class" },
            { "<participant-definitions><participant id='a' ref='b' /></participant-definitions>", "'a' cannot have a ref" },
            { "<participant-definitions><group name='g' /></participant-definitions>", "unexpected <group>" },
            { def + "<participant ref='b' />", "ref 'b' in the default group is not defined" },
            { def + "<group name='g'><participant ref='b' /></group>", "ref 'b' in group 'g' is not defined" },
            { def + "<participant ref=' ' />", "blank ref in the default group" },
            { def + "<participant ref='a' class='" + P + "' />", "both class and ref 'a'" },
            { "<participant-definitions><participant id='off' enabled='false' /></participant-definitions>", "'off' has no class" },
            { def + "<group name='g'><participant /></group>", "without class or ref in group 'g'" },
            { def + "<participant ref='a' id='x' />", "ref 'a' in the default group cannot override 'id'" },
            { def + "<participant ref='a' xmlns:app='urn:app' app:realm='x' />", "cannot override 'app:realm'" },
            { def + "<participant ref='a' xmlns:app='urn:app'><app:property name='x' value='y' /></participant>",
              "has XML content, but " + P + " is not XmlConfigurable" },
            { def + "<group name='g'><participant ref='a'><mode>x</mode></participant></group>",
              "ref 'a' in group 'g' has XML content, but " + P + " is not XmlConfigurable" },
        };
        for (int i = 0; i < cases.length; i++) {
            String name = "pd-bad-" + i;
            TransactionManager tm = manager(name, cases[i][0]);
            ConfigurationException e = assertThrows(ConfigurationException.class, tm::initService, cases[i][0]);
            assertTrue(e.getMessage().contains(name), "manager not named in: " + e.getMessage());
            assertTrue(e.getMessage().contains(cases[i][1]), cases[i][1] + " not in: " + e.getMessage());
        }
    }

    @Test
    public void noParticipantIsCreatedFromADefinitionThatFailsValidation() throws Exception {
        TransactionManager tm = manager("pd-bad-early",
            "<participant class='" + P + "'><property name='label' value='early' /></participant>"
          + "<participant-definitions><participant id='a' /></participant-definitions>");
        assertThrows(ConfigurationException.class, tm::initService);
        assertTrue(created("pd-bad-early", "early").isEmpty(), "definitions are checked before anything is created");
    }

    // ---------- harness ----------

    private static void deploy(Path deployDir, String name, String body) throws IOException {
        Files.writeString(deployDir.resolve("10_" + name + ".xml"), descriptor(name, body));
    }

    private static String descriptor(String name, String body) {
        return "<" + name + " class='org.jpos.transaction.TransactionManager'>\n"
          + " <property name='queue' value='" + name + "' />\n"
          + " <property name='space' value='" + SPACE + "' />\n"
          + " <property name='sessions' value='1' />\n"
          + body
          + "</" + name + ">\n";
    }

    private static String participant(String labelProperty) {
        return "<participant class='" + P + "'><property name='" + labelProperty + "' /></participant>";
    }

    private static String selector() {
        return "<participant class='" + Selector.class.getName() + "'><property name='label' value='selector' /></participant>";
    }

    private static String done() {
        return "<participant class='" + Done.class.getName() + "'><property name='label' value='done' /></participant>";
    }

    /** A manager that is configured by hand, so that its initialization error can be examined. */
    private static TransactionManager manager(String name, String body) throws Exception {
        Element e = new SAXBuilder().build(new StringReader(descriptor(name, body))).getRootElement();
        TransactionManager tm = new TransactionManager();
        tm.setServer(q2);
        tm.setName(name);
        tm.setPersist(e);
        q2.getFactory().setConfiguration(tm, e);
        return tm;
    }

    private static List<String> run(String queue, String route, boolean abort) {
        Context ctx = new Context();
        if (route != null)
            ctx.put("ROUTE", route);
        if (abort)
            ctx.put("ABORT", Boolean.TRUE);
        return labels(run(queue, ctx));
    }

    private static List<String> run(String queue, Context ctx) {
        List<String> trace = Collections.synchronizedList(new ArrayList<>());
        ctx.put(TRACE, trace);
        sp.out(queue, ctx);
        assertNotNull(ctx.get(DONE, 20000L), "transaction did not finish: " + trace);
        synchronized (trace) {
            return new ArrayList<>(trace);
        }
    }

    /** Trace entries are {@code label:callback:identity}. */
    private static List<String> labels(List<String> trace) {
        return trace.stream().map(s -> s.substring(0, s.lastIndexOf(':'))).collect(Collectors.toList());
    }

    private static List<String> prepares(List<String> labels) {
        return labels.stream().filter(s -> s.endsWith(":prepare")).collect(Collectors.toList());
    }

    /** Identities of the two audit instances of the online route, from a new transaction. */
    private static List<Integer> auditIdentities() {
        Context ctx = new Context();
        ctx.put("ROUTE", "online");
        return run("pd-refs", ctx).stream()
          .filter(s -> s.startsWith("audit:prepare:"))
          .map(s -> Integer.valueOf(s.substring(s.lastIndexOf(':') + 1)))
          .collect(Collectors.toList());
    }

    private static long count(List<String> trace, String entry) {
        return trace.stream().filter(entry::equals).count();
    }

    private static List<Recorder> created(String manager, String label) {
        synchronized (CREATED) {
            return CREATED.stream()
              .filter(r -> manager.equals(r.manager) && label.equals(r.label))
              .collect(Collectors.toList());
        }
    }

    // ---------- participants ----------

    public static class Recorder implements TransactionParticipant, Configurable, Destroyable, LogSource {
        volatile Logger logger;
        volatile String realm;
        volatile long sleep;

        @Override
        public void setLogger(Logger logger, String realm) {
            this.logger = logger;
            this.realm = realm;
        }

        @Override
        public String getRealm() {
            return realm;
        }

        @Override
        public Logger getLogger() {
            return logger;
        }

        volatile String manager;
        volatile String label;
        volatile String category;
        volatile List<String> tags = List.of();
        volatile int configured;
        volatile int destroyed;
        volatile List<String> seen = List.of();

        public Recorder() {
            CREATED.add(this);
        }

        public void setTransactionManager(TransactionManager tm) {
            manager = tm.getName();
        }

        @Override
        public void setConfiguration(Configuration cfg) {
            label = cfg.get("label");
            category = cfg.get("category", null);
            tags = List.of(cfg.getAll("tag"));
            sleep = cfg.getLong("sleep", 0L);
            configured++;
        }

        protected void record(Serializable context, String callback) {
            Context ctx = (Context) context;
            List<String> trace = ctx.get(TRACE);
            if (trace != null)
                trace.add(label + ":" + callback + ":" + System.identityHashCode(this));
        }

        @Override
        public int prepare(long id, Serializable context) {
            Context ctx = (Context) context;
            List<String> visible = new ArrayList<>();
            for (String key : new String[] { "ALLOWED", "HIDDEN" }) {
                if (ctx.get(key) != null)
                    visible.add(key);
            }
            seen = visible;
            record(context, "prepare");
            if (sleep > 0)
                ISOUtil.sleep(sleep);
            return PREPARED;
        }

        @Override
        public void commit(long id, Serializable context) {
            record(context, "commit");
        }

        @Override
        public void abort(long id, Serializable context) {
            record(context, "abort");
        }

        @Override
        public void destroy() {
            destroyed++;
        }
    }

    /** Records the mode of every XML configuration call. */
    public static class XmlRecorder extends Recorder implements XmlConfigurable {
        final List<String> xml = Collections.synchronizedList(new ArrayList<>());

        @Override
        public void setConfiguration(Element e) {
            xml.add(e.getChildTextTrim("mode"));
        }
    }

    /** Removes the mode from the element it is configured with. */
    public static class Detaching extends XmlRecorder {
        @Override
        public void setConfiguration(Element e) {
            super.setConfiguration(e);
            e.removeChild("mode");
        }
    }

    /** Takes the element it is configured with out of its document. */
    public static class Owning extends XmlRecorder {
        @Override
        public void setConfiguration(Element e) {
            super.setConfiguration(e);
            e.detach();
        }
    }

    /** Every instance is equal to every other. */
    public static class Twin extends Recorder {
        @Override
        public boolean equals(Object o) {
            return o instanceof Twin;
        }

        @Override
        public int hashCode() {
            return 1;
        }
    }

    public static class Selector extends Recorder implements GroupSelector {
        @Override
        public String select(long id, Serializable context) {
            return ((Context) context).get("ROUTE");
        }
    }

    /** Last participant: votes for the abort when asked to, and reports the end of the transaction. */
    public static class Done extends Recorder implements AbortParticipant {
        @Override
        public int prepare(long id, Serializable context) {
            super.prepare(id, context);
            return ((Context) context).get("ABORT") != null ? ABORTED : PREPARED;
        }

        @Override
        public int prepareForAbort(long id, Serializable context) {
            return PREPARED;
        }

        @Override
        public void commit(long id, Serializable context) {
            super.commit(id, context);
            ((Context) context).put(DONE, Boolean.TRUE);
        }

        @Override
        public void abort(long id, Serializable context) {
            super.abort(id, context);
            ((Context) context).put(DONE, Boolean.TRUE);
        }
    }
}
