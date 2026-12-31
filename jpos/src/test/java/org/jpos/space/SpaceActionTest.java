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
            sp.exec(tx -> {
                tx.out("q", "last");
                tx.push("q", "first");
                assertEquals("first", tx.rdp("q"));
                assertEquals("first", tx.inp("q"));
                assertEquals("old1", tx.inp("q"));
                tx.put("other", "gone");
                tx.wipe("other");
                assertNull(tx.inp("other"));
                tx.out("other", "new", Long.MAX_VALUE);
                return null;
            });
            assertEquals("old2", sp.inp("q"));
            assertEquals("last", sp.inp("q"));
            assertEquals("new", sp.inp("other"));
            assertNull(sp.inp("q"));
        }

        @Test void guardMissPreservesStateAndActionsCanBeReused() {
            sp.out("dest", "original");
            java.util.function.Function<SpaceTxn<String,Object>,Object> claim = tx -> {
                var value = tx.inp("source");
                if (value != null) tx.put("dest", value);
                return value;
            };
            assertNull(sp.exec(claim));
            assertEquals("original", sp.rdp("dest"));
            sp.out("source", "payment");
            assertEquals("payment", sp.exec(claim));
            assertEquals("payment", sp.inp("dest"));
            assertNull(sp.inp("source"));
        }

        @Test void readGuardPreservesSourceAndLeasesExpireIndependently() throws Exception {
            sp.out("s", "live");
            sp.exec(tx -> {
                var value = tx.rdp("s");
                if (value != null) {
                    tx.push("q", value, 30);
                    tx.out("q", "unleased");
                }
                return null;
            });
            Thread.sleep(100);
            assertEquals("unleased", sp.inp("q"));
            assertEquals("live", sp.inp("s"));
        }

        @Test void actionsObserveConsistentPairsEvenWithReverseKeyOrder() throws Exception {
            java.util.function.IntConsumer update = n -> sp.exec(tx -> {
                tx.put("a", n);
                tx.put("b", n);
                return null;
            });
            update.accept(-1);
            var start = new CountDownLatch(1);
            try (var pool = Executors.newVirtualThreadPerTaskExecutor()) {
                var writer = pool.submit(() -> {
                    start.await();
                    for (int i = 0; i < 50; i++)
                        update.accept(i);
                    return null;
                });
                var reader = pool.submit(() -> {
                    start.await();
                    for (int i = 0; i < 75; i++) {
                        sp.exec(tx -> {
                            assertEquals(tx.rdp("b"), tx.rdp("a"));
                            return null;
                        });
                    }
                    return null;
                });
                start.countDown();
                writer.get(20, TimeUnit.SECONDS);
                reader.get(20, TimeUnit.SECONDS);
            }
        }

        @Test void ordinaryTakeAndAtomicClaimsCompeteForEachOccurrence() throws Exception {
            java.util.function.Function<SpaceTxn<String,Object>,Object> claim = tx -> {
                var value = tx.inp("s");
                if (value != null) tx.out("claimed", value);
                return value;
            };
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
                        return ordinary ? sp.inp("s") : sp.exec(claim);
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
            assertThrows(SpaceError.class, () -> sp.exec(tx -> {
                tx.put("d", tx.inp("s"));
                tx.out("bad", new Object());
                return null;
            }));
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
                    () -> db.exec(tx -> { tx.put("other", "new"); return null; }));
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
                sp.exec(tx -> {
                    tx.push("q", "gone");
                    tx.inp("q");
                    tx.out("q", "live");
                    tx.put("state", "complete");
                    return null;
                });
                assertEquals("live", waiter.get(6, TimeUnit.SECONDS));
            }
            assertEquals(List.of("live"), notices);
        }

    @Test void unsupportedBackendRejectsBeforeInvokingCallback() {
        assertThrows(UnsupportedOperationException.class,
            () -> new TSpace<String,String>().exec(tx -> fail("unexpected callback")));
    }
}
