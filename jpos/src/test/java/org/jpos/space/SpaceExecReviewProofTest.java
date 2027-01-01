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
