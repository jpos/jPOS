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
