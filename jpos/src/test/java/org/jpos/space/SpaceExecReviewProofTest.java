package org.jpos.space;

import java.io.IOException;
import java.io.ObjectOutputStream;
import java.io.Serializable;
import java.nio.file.Path;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;
import static org.junit.jupiter.api.Assertions.*;

@Timeout(20)
class SpaceExecReviewProofTest {
    @TempDir Path dir;

    @Test
    void jdbmAutoCommitBreaksCallbackAtomicity() {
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
    void jespacePutRejectsReentrantSerialization() throws Exception {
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
    void lspaceSizeReadsPreCallbackQueue() {
        LSpace<String,Object> sp = new LSpace<>();
        try {
            sp.out("q", "original");
            assertThrows(IllegalStateException.class, () -> sp.exec(tx -> {
                assertEquals("original", tx.inp("q"));
                sp.size("q");
                return null;
            }));
            assertEquals("original", sp.inp("q"));
        } finally {
            sp.close();
        }
    }

    @Test
    void lspaceNewKeyIsVisibleBeforeCommit() throws Exception {
        LSpace<String,Object> sp = new LSpace<>();
        CountDownLatch inside = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        try (var pool = Executors.newVirtualThreadPerTaskExecutor()) {
            Future<?> callback = pool.submit((java.util.concurrent.Callable<Void>) () -> {
                sp.exec(tx -> {
                    tx.out("new", "value");
                    inside.countDown();
                    try {
                        release.await();
                    } catch (InterruptedException e) {
                        Thread.currentThread().interrupt();
                        throw new AssertionError(e);
                    }
                    return null;
                });
                return null;
            });
            try {
                assertTrue(inside.await(5, TimeUnit.SECONDS), "callback did not reach the checkpoint");
                assertFalse(sp.getKeySet().contains("new"), "new key was visible before commit");
                assertFalse(sp.getKeysAsString().contains("new"), "new key was visible in the string view");
                var output = new java.io.ByteArrayOutputStream();
                sp.dump(new java.io.PrintStream(output), "");
                assertFalse(output.toString().contains("new"), "new key was visible in dump output");
            } finally {
                release.countDown();
                callback.get(5, TimeUnit.SECONDS);
            }
        } finally {
            sp.close();
        }
    }

    @Test
    void jdbmMaintenanceCannotCommitAProvisionalTake() {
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

    /** A stable key that can pause the writer's next lookup after the callback returns. */
    private static final class PausingKey {
        final CountDownLatch reached = new CountDownLatch(1);
        final CountDownLatch release = new CountDownLatch(1);
        Thread writer;

        @Override public int hashCode() {
            if (Thread.currentThread() == writer) {
                writer = null;
                reached.countDown();
                try {
                    assertTrue(release.await(5, TimeUnit.SECONDS));
                } catch (InterruptedException e) {
                    throw new AssertionError(e);
                }
            }
            return 19;
        }
    }

    @Test
    void keyListingsNeverExposePartialPublicationOrReadMisses() throws Exception {
        for (boolean write : new boolean[] {false, true}) {
            var last = new PausingKey();
            try (var space = new LSpace<Object,String>();
                 var pool = Executors.newVirtualThreadPerTaskExecutor()) {
                var callback = pool.submit(() -> space.exec(tx -> {
                    // Only the first key has a pending insert, so the last key's next
                    // hash lookup occurs while the prepared queue copies are installed.
                    if (write) tx.out("first", "value");
                    else tx.rdp("first");
                    tx.rdp(last);
                    last.writer = Thread.currentThread();
                    return null;
                }));
                try {
                    assertTrue(last.reached.await(5, TimeUnit.SECONDS));
                    assertTrue(space.getKeySet().isEmpty());
                    assertTrue(space.getEntries().isEmpty());
                    assertTrue(space.isEmpty());
                } finally {
                    last.release.countDown();
                }
                callback.get(5, TimeUnit.SECONDS);
                assertEquals(write ? java.util.Set.of("first") : java.util.Set.of(), space.getKeySet());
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
