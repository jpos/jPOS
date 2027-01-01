package org.jpos.space;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.ObjectOutputStream;
import java.io.PrintStream;
import java.io.Serializable;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;
import static org.junit.jupiter.api.Assertions.*;

@Timeout(20)
class SpaceExecGuardTest {
    @TempDir Path dir;

    @Test
    void nestedExecRejectsBeforeWaitingForTheJdbmMonitor() throws Exception {
        try (var origin = new LSpace<String,String>();
             var target = new JDBMSpace<String,String>("busy", dir.resolve("busy").toString());
             var workers = Executors.newVirtualThreadPerTaskExecutor()) {
            synchronized (target) {
                var rejected = workers.submit(() -> origin.exec(tx ->
                    assertThrows(IllegalStateException.class, () ->
                        target.exec(inner -> fail("nested callback was invoked")))));
                rejected.get(5, TimeUnit.SECONDS);
            }
        }
    }

    @Test
    void jdbmCallbackCannotChangeTheCommitModeOrBlock() {
        JDBMSpace<String,Object> sp = new JDBMSpace<>("proof-jdbm", dir.resolve("jdbm").toString());
        try {
            assertThrows(IllegalStateException.class, () -> sp.exec(tx -> {
                sp.setAutoCommit(true);
                tx.out("good", "should-rollback");
                tx.out("bad", new Object());
                return null;
            }));
            assertNull(sp.rdp("good"), "the first write was committed despite the failed callback");
            assertThrows(IllegalStateException.class, () -> sp.exec(tx -> sp.in("empty", 10)));
        } finally {
            sp.close();
        }
    }

    @Test
    void jespacePutAcceptsAValueThatWritesToTheSpaceWhileSerialized() throws Exception {
        JESpace<String,Object> sp = new JESpace<>("proof-je", dir.resolve("je").toString());
        try {
            sp.put("queue", new ReentrantValue(sp, "metadata"));
            assertEquals("metadata", sp.rdp("metadata"));
            assertEquals("metadata", ((ReentrantValue) sp.inp("queue")).label);
        } finally {
            sp.close();
        }
    }

    @Test
    void lspaceCallbackCannotInspectOrReplaceTheWholeSpace() {
        LSpace<String,Object> sp = new LSpace<>();
        try {
            sp.out("q", "original");
            List<Consumer<LSpace<String,Object>>> calls = List.of(
                s -> s.size("q"),
                LSpace::isEmpty,
                LSpace::getKeySet,
                LSpace::getKeysAsString,
                s -> s.dump(new PrintStream(new ByteArrayOutputStream()), ""),
                LSpace::getEntries,
                s -> s.setEntries(Map.of())
            );
            for (var call : calls) {
                assertThrows(IllegalStateException.class, () -> sp.exec(tx -> {
                    assertEquals("original", tx.inp("q"));
                    call.accept(sp);
                    return null;
                }));
                assertEquals("original", sp.rdp("q"), "the refused callback changed the space");
            }
            assertEquals(1, sp.size("q"));
            assertEquals(Set.of("q"), sp.getKeySet());
        } finally {
            sp.close();
        }
    }

    @Test
    void jdbmCallbackCannotCloseOrCollectTheSpace() {
        for (boolean close : new boolean[] {false, true}) {
            String name = "maintenance-" + close;
            String path = dir.resolve(name).toString();
            JDBMSpace<String,Object> space = JDBMSpace.getSpace(name, path);
            try {
                space.out("ready", "saved");
                assertThrows(IllegalStateException.class, () -> space.exec(tx -> {
                    assertEquals("saved", tx.inp("ready"));
                    if (close) space.close();
                    else space.gc();
                    return null;
                }));
                assertSame(space, JDBMSpace.getSpace(name, path));
            } finally {
                space.close();
            }
            try (var reopened = JDBMSpace.getSpace(name, path)) {
                assertEquals("saved", reopened.inp("ready"));
                assertNull(reopened.inp("ready"));
            }
        }
    }

    private static final class ReentrantValue implements Serializable {
        private final transient Space<String,Object> space;
        private final String label;

        ReentrantValue(Space<String,Object> space, String label) {
            this.space = space;
            this.label = label;
        }

        private void writeObject(ObjectOutputStream stream) throws IOException {
            space.put("metadata", label);
            stream.defaultWriteObject();
        }
    }
}
