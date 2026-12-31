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

package org.jpos.space;

import org.junit.jupiter.api.*;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.util.*;
import java.util.concurrent.*;
import static org.junit.jupiter.api.Assertions.*;

@Timeout(45)
class SpaceActionTest {
    @TempDir Path dir;

    abstract class Contract {
        Space<String,Object> sp;
        abstract Space<String,Object> open();
        @BeforeEach void setup() { sp = open(); }
        @AfterEach void close() { sp.close(); }

        @Test void orderedOperationsReadTheirOwnWritesAndKeepExistingOrder() {
            sp.out("q", "old1");
            sp.out("q", "old2");
            var b = SpaceAction.<String,Object>builder();
            b.out("q", "last").push("q", "first");
            var peek = b.rdp("q");
            var take = b.inp("q");
            var original = b.inp("q");
            b.put("other", "gone").wipe("other");
            var absent = b.inp("other");
            b.out("other", "new", Long.MAX_VALUE);
            var r = sp.execute(b.build());
            assertTrue(r.applied());
            assertEquals("first", r.value(peek));
            assertEquals("first", r.value(take));
            assertEquals("old1", r.value(original));
            assertNull(r.value(absent));
            assertEquals("old2", sp.inp("q"));
            assertEquals("last", sp.inp("q"));
            assertEquals("new", sp.inp("other"));
            assertNull(sp.inp("q"));
        }

        @Test void guardMissPreservesStateAndActionsCanBeReused() {
            sp.out("dest", "original");
            var b = SpaceAction.<String,Object>builder();
            var value = b.whenInp("source");
            var action = b.put("dest", value).build();
            b.wipe("dest");
            var miss = sp.execute(action);
            assertFalse(miss.applied());
            assertNull(miss.value(value));
            assertEquals("original", sp.rdp("dest"));
            sp.out("source", "payment");
            var hit = sp.execute(action);
            assertTrue(hit.applied());
            assertEquals("payment", hit.value(value));
            assertEquals("payment", sp.inp("dest"));
            assertNull(sp.inp("source"));
        }

        @Test void readGuardPreservesSourceAndLeasesExpireIndependently() throws Exception {
            sp.out("s", "live");
            var b = SpaceAction.<String,Object>builder();
            var v = b.whenRdp("s");
            sp.execute(b.push("q", v, 30).out("q", "unleased", 0).build());
            Thread.sleep(100);
            assertEquals("unleased", sp.inp("q"));
            assertEquals("live", sp.inp("s"));
        }

        @Test void actionsObserveConsistentPairsEvenWithReverseKeyOrder() throws Exception {
            sp.execute(SpaceAction.<String,Object>builder().put("a", -1).put("b", -1).build());
            var b = SpaceAction.<String,Object>builder();
            var second = b.rdp("b");
            var first = b.rdp("a");
            var read = b.build();
            var start = new CountDownLatch(1);
            try (var pool = Executors.newVirtualThreadPerTaskExecutor()) {
                var writer = pool.submit(() -> {
                    start.await();
                    for (int i = 0; i < 50; i++)
                        sp.execute(SpaceAction.<String,Object>builder().put("a", i).put("b", i).build());
                    return null;
                });
                var reader = pool.submit(() -> {
                    start.await();
                    for (int i = 0; i < 75; i++) {
                        var pair = sp.execute(read);
                        assertEquals(pair.value(first), pair.value(second));
                    }
                    return null;
                });
                start.countDown();
                writer.get(20, TimeUnit.SECONDS);
                reader.get(20, TimeUnit.SECONDS);
            }
        }

        @Test void ordinaryTakeAndAtomicClaimsCompeteForEachOccurrence() throws Exception {
            var b = SpaceAction.<String,Object>builder();
            var v = b.whenInp("s");
            var claim = b.out("claimed", v).build();
            var start = new CountDownLatch(1);
            int count = 24;
            for (int i = 0; i < count; i++) sp.out("s", i);
            Set<Object> seen = new HashSet<>(), claimed = new HashSet<>();
            try (var pool = Executors.newVirtualThreadPerTaskExecutor()) {
                List<Future<Object>> runs = new ArrayList<>();
                for (int i = 0; i < count * 2; i++) {
                    boolean ordinary = i % 2 == 0;
                    runs.add(pool.submit(() -> {
                        start.await();
                        return ordinary ? sp.inp("s") : sp.execute(claim).value(v);
                    }));
                }
                start.countDown();
                for (int i = 0; i < runs.size(); i++) {
                    Object x = runs.get(i).get(15, TimeUnit.SECONDS);
                    if (x != null) {
                        assertTrue(seen.add(x));
                        if (i % 2 != 0) claimed.add(x);
                    }
                }
            }
            assertEquals(count, seen.size());
            Object x;
            while ((x = sp.inp("claimed")) != null) assertTrue(claimed.remove(x));
            assertTrue(claimed.isEmpty());
        }
    }

    abstract class PersistentContract extends Contract {
        @Test void failingWriteRestoresClaimAndOldDestinationEvenAfterReopen() {
            sp.out("s", "first");
            sp.out("s", "second");
            sp.out("d", "before");
            var b = SpaceAction.<String,Object>builder();
            var v = b.whenInp("s");
            b.put("d", v).out("bad", new Object());
            assertThrows(SpaceError.class, () -> sp.execute(b.build()));
            assertEquals("first", sp.rdp("s"));
            sp.close();
            sp = open();
            assertEquals("first", sp.inp("s"));
            assertEquals("second", sp.inp("s"));
            assertEquals("before", sp.inp("d"));
            assertNull(sp.inp("bad"));
        }
    }

    @Nested class Memory extends Contract {
        Space<String,Object> open() { return new LSpace<>(); }
        @Test void waiterAndListenersSeeOnlyPublishedWrites() throws Exception {
            checkListeners((LocalSpace<String,Object>) sp);
        }
    }
    @Nested class Jdbm extends PersistentContract {
        Space<String,Object> open() { return new JDBMSpace<>(dir.toString(), dir.resolve("store").toString()); }
        @Test void actionCannotCommitAnExistingManualTransaction() {
            var db = (JDBMSpace<String,Object>) sp;
            synchronized (db) {
                db.setAutoCommit(false);
                db.out("manual", "pending");
                assertThrows(IllegalStateException.class,
                    () -> db.execute(SpaceAction.<String,Object>builder().put("other","new").build()));
                db.rollback();
                db.setAutoCommit(true);
            }
            assertNull(db.rdp("manual"));
        }
    }
    @Nested class Je extends PersistentContract {
        @Test void waiterAndListenersSeeOnlyPublishedWrites() throws Exception {
            checkListeners((LocalSpace<String,Object>) sp);
        }
        Space<String,Object> open() { return new JESpace<>("test", dir.toString()); }
    }

    private void checkListeners(LocalSpace<String,Object> sp) throws Exception {
            var notices = new ArrayList<Object>();
            sp.addListener("q", (k,v) -> {
                assertEquals("complete", sp.rdp("state"));
                notices.add(v);
            });
            try (var pool = Executors.newVirtualThreadPerTaskExecutor()) {
                var waiter = pool.submit(() -> sp.rd("q", 5000));
                var b = SpaceAction.<String,Object>builder();
                b.push("q", "gone");
                b.inp("q");
                sp.execute(b.out("q", "live").put("state", "complete").build());
                assertEquals("live", waiter.get(6, TimeUnit.SECONDS));
            }
            assertEquals(List.of("live"), notices);
        }

    @Test void invalidBindingsAndUnsupportedBackendsFailExplicitly() {
        var a = SpaceAction.<String,String>builder();
        var v = a.whenRdp("x");
        var b = SpaceAction.<String,String>builder();
        assertThrows(IllegalArgumentException.class, () -> b.out("x", v));
        assertThrows(IllegalStateException.class, () -> a.whenInp("other"));
        assertThrows(UnsupportedOperationException.class, () -> new TSpace<String,String>().execute(a.build()));
    }
}
