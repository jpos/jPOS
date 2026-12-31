package org.jpos.space;

import java.nio.file.Path;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.*;
import java.util.function.Function;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.io.TempDir;
import static org.junit.jupiter.api.Assertions.*;

@Timeout(45)
class SpaceExecTest {
    @TempDir Path dir;
    abstract class Contract {
        Space<String,Object> sp;
        abstract Space<String,Object> open();
        @BeforeEach void start() { sp = open(); }
        @AfterEach void end() { sp.close(); }

        @Test void claimAndRouteUsingValueLearnedInCallback() {
            var calls = new AtomicInteger();
            Function<SpaceTxn<String,Object>,Object> claim = tx -> {
                calls.incrementAndGet();
                Object route = tx.inp("ready");
                if (route != null) tx.out(route.toString(), route);
                return route;
            };
            assertNull(sp.exec(claim));
            sp.out("ready", "route.chosen.at.runtime");
            assertEquals("route.chosen.at.runtime", sp.exec(claim));
            assertEquals("route.chosen.at.runtime", sp.inp("route.chosen.at.runtime"));
            assertNull(sp.inp("ready"));
            assertEquals(2, calls.get());
        }
        @Test void throwingBodyRestoresSourceAndDestination() {
            sp.out("s", "first"); sp.out("s", "second"); sp.out("d", "old");
            var calls = new AtomicInteger();
            assertThrows(ArithmeticException.class, () -> sp.exec(tx -> {
                calls.incrementAndGet();
                tx.put("d", tx.inp("s"));
                throw new ArithmeticException();
            }));
            assertEquals(1, calls.get());
            assertEquals("first", sp.inp("s"));
            assertEquals("second", sp.inp("s"));
            assertEquals("old", sp.inp("d"));
        }
        @Test void caughtInvalidOperationStillAborts() {
            sp.out("s", "original");
            var failure = assertThrows(IllegalStateException.class, () -> sp.exec(tx -> {
                tx.inp("s");
                assertThrows(NullPointerException.class, () -> tx.out("other", null));
                // once an operation has failed the others are refused, and the first failure is kept
                assertThrows(IllegalStateException.class, () -> tx.out("other", "late"));
                return null;
            }));
            assertInstanceOf(NullPointerException.class, failure.getCause());
            assertEquals("original", sp.rdp("s"));
            assertNull(sp.rdp("other"));
        }
        @Test void replacementAndConcurrentAppendEndInAPossibleOrder() throws Exception {
            sp.out("k", "old");
            var replaced = new CountDownLatch(1);
            var appended = new CountDownLatch(1);
            try (var executor = Executors.newVirtualThreadPerTaskExecutor()) {
                var producer = executor.submit(() -> {
                    replaced.await();
                    sp.out("k", "other");
                    appended.countDown();
                    return null;
                });
                sp.exec(tx -> {
                    tx.put("k", "replacement");
                    replaced.countDown();
                    // give the append every chance to get in before the callback returns
                    try { appended.await(500, TimeUnit.MILLISECONDS); }
                    catch (InterruptedException e) { throw new AssertionError(e); }
                    return null;
                });
                producer.get();
            }
            // the append came after the replacement started, so it can only be behind it
            assertEquals("replacement", sp.inp("k"));
            assertEquals("other", sp.inp("k"));
            assertNull(sp.inp("k"));
        }
        @Test void checkedExceptionThrownWithoutDeclarationRollsBack() {
            sp.out("s", "original"); sp.out("d", "old");
            var failure = new java.io.IOException("undeclared");
            assertSame(failure, assertThrows(java.io.IOException.class, () -> sp.exec(tx -> {
                tx.put("d", tx.inp("s"));
                return SpaceExecTest.<RuntimeException>sneak(failure);
            })));
            sp.out("unrelated", "write");        // must not carry the failed callback's changes along
            assertEquals("original", sp.inp("s"));
            assertNull(sp.inp("s"));
            assertEquals("old", sp.inp("d"));
            assertNull(sp.inp("d"));
        }
        @Test void scopeIsThreadConfinedAndExpires() {
            SpaceTxn<String,Object> captured = sp.exec(tx -> {
                try (var executor = Executors.newVirtualThreadPerTaskExecutor()) {
                    executor.submit(() -> assertThrows(IllegalStateException.class, () -> tx.inp("s"))).get();
                } catch (Exception e) { throw new AssertionError(e); }
                assertThrows(IllegalStateException.class, () -> sp.exec(inner -> 1));
                return tx;
            });
            assertThrows(IllegalStateException.class, () -> captured.rdp("s"));
        }
        @Test void mixedQueueOperations() throws Exception {
            sp.out("q", "old");
            assertEquals("old", sp.exec(tx -> {
                tx.push("q", "first"); tx.out("q", "last");
                assertEquals("first", tx.rdp("q"));
                assertEquals("first", tx.inp("q"));
                Object old = tx.inp("q");
                tx.wipe("q"); tx.put("q", old); tx.push("q", "expires", 15);
                return old;
            }));
            Thread.sleep(50);
            assertEquals("old", sp.inp("q")); assertNull(sp.rdp("q"));
        }
    }
    @SuppressWarnings("unchecked")
    static <E extends Throwable> Object sneak(Throwable t) throws E {
        throw (E) t;
    }

    @Nested class Memory extends Contract {
        Space<String,Object> open() { return new LSpace<>(); }

        @Test void operationsOnTheSpaceItselfAreRefusedForKeysInUse() {
            sp.out("s", "original");
            var refused = new AtomicInteger();
            sp.exec(tx -> {
                tx.rdp("s");
                for (Runnable direct : List.<Runnable>of(
                    () -> sp.out("s", "direct"), () -> sp.push("s", "direct"), () -> sp.put("s", "direct"),
                    () -> sp.inp("s"), () -> sp.rdp("s"), () -> sp.in("s", 10), () -> sp.rd("s", 10),
                    () -> sp.nrd("s", 10))) {
                    assertThrows(IllegalStateException.class, direct::run);
                    refused.incrementAndGet();
                }
                sp.out("elsewhere", "direct");   // a key the callback does not use is not its business
                tx.out("s", "added");
                return null;
            });
            assertEquals(8, refused.get());
            assertEquals("original", sp.inp("s"));
            assertEquals("added", sp.inp("s"));
            assertNull(sp.inp("s"));
            assertEquals("direct", sp.inp("elsewhere"));
            sp.out("s", "afterwards");           // and nothing is refused once the callback is over
            assertEquals("afterwards", sp.inp("s"));
        }
    }
    abstract class Persistent extends Contract {
        @Test void failedCommitPreservesStoredValues() {
            sp.out("s", "first"); sp.out("d", "old");
            var calls = new AtomicInteger();
            assertThrows(SpaceError.class, () -> sp.exec(tx -> {
                calls.incrementAndGet();
                tx.put("d", tx.inp("s")); tx.out("bad", new Object()); return null;
            }));
            assertEquals(1,calls.get());
            sp.close(); sp=open();
            assertEquals("first", sp.inp("s")); assertEquals("old", sp.inp("d")); assertNull(sp.inp("bad"));
        }
    }
    private static final class ReentrantValue implements java.io.Serializable {
        private final transient Space<String,Object> space;
        private final String label;

        ReentrantValue(Space<String,Object> space, String label) {
            this.space = space;
            this.label = label;
        }

        private void writeObject(java.io.ObjectOutputStream stream) throws java.io.IOException {
            space.put("metadata", label);
            stream.defaultWriteObject();
        }
    }

    @Nested class Je extends Persistent {
        Space<String,Object> open() { return new JESpace<>("exec",dir.toString()); }

        @Test void operationsOnTheSpaceItselfAreRefusedInsideACallback() {
            sp.out("s", "original");
            var refused = new AtomicInteger();
            sp.exec(tx -> {
                tx.rdp("s");
                for (Runnable direct : List.<Runnable>of(
                    () -> sp.out("s", "direct"), () -> sp.push("other", "direct"), () -> sp.put("s", "direct"),
                    () -> sp.inp("s"), () -> sp.rdp("other"), () -> sp.in("s", 10), () -> sp.rd("s", 10))) {
                    assertThrows(IllegalStateException.class, direct::run);
                    refused.incrementAndGet();
                }
                tx.out("s", "added");
                return null;
            });
            assertEquals(7, refused.get());
            assertEquals("original", sp.inp("s"));
            assertEquals("added", sp.inp("s"));
            assertNull(sp.inp("s"));
            assertNull(sp.inp("other"));
            sp.out("s", "afterwards");
            assertEquals("afterwards", sp.inp("s"));
        }

        @Test void ordinaryProducersAllowReentryDuringSerialization() throws Exception {
            var producer = new FutureTask<Void>(() -> {
                sp.out("queue", new ReentrantValue(sp, "tail"));
                assertEquals("tail", sp.rdp("metadata"));
                sp.push("queue", new ReentrantValue(sp, "head"));
                return null;
            });
            Thread.startVirtualThread(producer);
            producer.get(5, TimeUnit.SECONDS);
            assertEquals("head", sp.inp("metadata"));
            assertEquals("head", ((ReentrantValue) sp.inp("queue")).label);
            assertEquals("tail", ((ReentrantValue) sp.inp("queue")).label);
            assertNull(sp.inp("queue"));
        }

        @Test void noTransactionIsLeftOpenAfterAnyFailure() {
            var je = (JESpace<String,Object>) sp;
            sp.out("s", "original");
            assertThrows(java.io.IOException.class, () -> sp.exec(tx -> {
                tx.inp("s");
                return SpaceExecTest.<RuntimeException>sneak(new java.io.IOException("undeclared"));
            }));
            assertThrows(StackOverflowError.class, () -> sp.exec(tx -> {
                tx.inp("s");
                throw new StackOverflowError();
            }));
            assertEquals(0, je.dbe.getTransactionStats(null).getNActive());
            assertEquals("original", sp.inp("s"));
        }

        @Test void directCallIsRefusedEvenWhileAnotherThreadWaitsInsideTheSpace() throws Exception {
            var started = new CountDownLatch(1);
            try (var executor = Executors.newCachedThreadPool()) {
                var waiter = new java.util.concurrent.atomic.AtomicReference<Thread>();
                var taken = executor.submit(() -> {
                    waiter.set(Thread.currentThread());
                    started.await();
                    return sp.in("k", 20000);    // waits, inside the space, for the callback to end
                });
                sp.exec(tx -> {
                    started.countDown();
                    try {
                        // until the other thread is parked on the callback's lock
                        for (Thread t; (t = waiter.get()) == null || t.getState() != Thread.State.WAITING; )
                            Thread.sleep(5);
                    } catch (InterruptedException e) { throw new AssertionError(e); }
                    assertThrows(IllegalStateException.class, () -> sp.rd("k", 100));
                    assertThrows(IllegalStateException.class, () -> sp.in("k", 100));
                    assertThrows(IllegalStateException.class, () -> sp.nrd("k", 100));
                    assertThrows(IllegalStateException.class, () -> sp.nrd("k"));
                    assertThrows(IllegalStateException.class, () -> sp.existAny(new String[] { "k" }, 100));
                    tx.out("k", "value");
                    return null;
                });
                assertEquals("value", taken.get(20, TimeUnit.SECONDS));
            }
        }

        @Test void callbackFailureIsReportedAsItIs() {
            sp.out("s", "original");
            assertThrows(ArithmeticException.class, () -> sp.exec(tx -> {
                tx.inp("s");
                throw new ArithmeticException();
            }));
            assertEquals("original", sp.inp("s"));
        }
    }
    @Nested class Jdbm extends Persistent { Space<String,Object> open() { return new JDBMSpace<>("exec",dir.resolve("db").toString()); } }

    @Test void serializedCallbackBlocksAnotherCallbackButAllowsUnrelatedOrdinaryOperations() throws Exception {
        var space = new LSpace<String,Integer>();
        var entered = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        var waiting = new CountDownLatch(1);
        try (var pool = Executors.newVirtualThreadPerTaskExecutor()) {
            var first = pool.submit(() -> space.exec(tx -> {
                tx.put("a", 1);
                entered.countDown();
                try { if (!release.await(5,TimeUnit.SECONDS)) throw new AssertionError("release timeout"); }
                catch (InterruptedException e) { throw new AssertionError(e); }
                tx.put("b", 1);
                return 1;
            }));
            try {
                assertTrue(entered.await(5,TimeUnit.SECONDS));
                var second = pool.submit(() -> {
                    waiting.countDown();
                    return space.exec(tx -> {
                        tx.put("b", tx.inp("b")+1);
                        tx.put("a", tx.inp("a")+1);
                        return 2;
                    });
                });
                assertTrue(waiting.await(5,TimeUnit.SECONDS));
                var ordinary = pool.submit(() -> { space.out("c", 7); return space.inp("c"); });
                assertEquals(7, ordinary.get(2,TimeUnit.SECONDS));
                assertThrows(TimeoutException.class, () -> second.get(80,TimeUnit.MILLISECONDS));
                release.countDown();
                assertEquals(1, first.get(2,TimeUnit.SECONDS));
                assertEquals(2, second.get(2,TimeUnit.SECONDS));
                assertEquals(2, space.inp("a")); assertEquals(2, space.inp("b"));
            } finally { release.countDown(); }
        }
    }

}
