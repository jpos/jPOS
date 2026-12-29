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

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Consumer;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Timed waits of JESpace and JDBMSpace keep to one budget however often they are woken.
 * The wake-ups are plain notifications on the space, so nothing is written while a call waits.
 */
@SuppressWarnings("unchecked")
@Timeout(value = 60, unit = TimeUnit.SECONDS, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
public class PersistentSpaceWaitBudgetTest {
    private static final long BUDGET = 400L;
    private static final long SLACK = 3_000L;   // allowance for a loaded machine

    @TempDir
    Path dir;
    private JESpace<String, Object> je;
    private JDBMSpace<String, Object> jdbm;
    private final Map<String, Space<String, Object>> spaces = new LinkedHashMap<>();

    @BeforeEach
    public void setUp() {
        je = new JESpace<>("budget", dir.resolve("je").toString());
        jdbm = (JDBMSpace<String, Object>)
            JDBMSpace.getSpace("budget-" + System.nanoTime(), dir.resolve("jdbm").toString());
        spaces.put("JESpace", je);
        spaces.put("JDBMSpace", jdbm);
        for (Space<String, Object> sp : spaces.values())
            sp.out("present", "A");     // nrd waits while this entry is there
    }

    @AfterEach
    public void tearDown() {
        je.close();
        jdbm.close();
    }

    /** The timed calls, each of which uses up its whole budget against these spaces. */
    private static Map<String, Consumer<Space<String, Object>>> calls(long budget) {
        Map<String, Consumer<Space<String, Object>>> calls = new LinkedHashMap<>();
        calls.put("in", sp -> assertNull(sp.in("missing", budget)));
        calls.put("rd", sp -> assertNull(sp.rd("missing", budget)));
        calls.put("nrd", sp -> assertEquals("A", sp.nrd("present", budget)));
        calls.put("existAny", sp -> assertFalse(sp.existAny(new String[] { "missing", "absent" }, budget)));
        return calls;
    }

    @Test
    public void budgetHoldsAcrossRepeatedWakeUps() throws Exception {
        for (Map.Entry<String, Space<String, Object>> space : spaces.entrySet()) {
            for (Map.Entry<String, Consumer<Space<String, Object>>> call : calls(BUDGET).entrySet()) {
                String what = space.getKey() + "." + call.getKey();
                AtomicBoolean stop = new AtomicBoolean();
                Thread waker = wake(space.getValue(), stop, 0L, 5L);
                try {
                    long elapsed = time(call.getValue(), space.getValue());
                    assertTrue(elapsed >= BUDGET, what + " returned early, after " + elapsed + " ms");
                    assertTrue(elapsed < BUDGET + SLACK, what + " was extended to " + elapsed + " ms");
                } finally {
                    stop.set(true);
                    waker.join();
                }
            }
        }
    }

    @Test
    public void wakeUpJustBeforeExpiryDoesNotRestartTheBudget() throws Exception {
        for (Map.Entry<String, Space<String, Object>> space : spaces.entrySet()) {
            for (Map.Entry<String, Consumer<Space<String, Object>>> call : calls(BUDGET).entrySet()) {
                String what = space.getKey() + "." + call.getKey();
                AtomicBoolean stop = new AtomicBoolean();
                // quiet until shortly before the budget ends, then a burst of wake-ups across the end
                Thread waker = wake(space.getValue(), stop, BUDGET - 30L, 1L);
                try {
                    long elapsed = time(call.getValue(), space.getValue());
                    assertTrue(elapsed >= BUDGET, what + " returned early, after " + elapsed + " ms");
                    assertTrue(elapsed < BUDGET + SLACK, what + " was extended to " + elapsed + " ms");
                } finally {
                    stop.set(true);
                    waker.join();
                }
            }
        }
    }

    @Test
    public void spentBudgetReturnsPromptly() throws Exception {
        for (Map.Entry<String, Space<String, Object>> space : spaces.entrySet()) {
            for (long budget : new long[] { 1L, 0L, -1L }) {
                for (Map.Entry<String, Consumer<Space<String, Object>>> call : calls(budget).entrySet()) {
                    String what = space.getKey() + "." + call.getKey() + " with budget " + budget;
                    AtomicBoolean stop = new AtomicBoolean();
                    Thread waker = wake(space.getValue(), stop, 0L, 1L);
                    try {
                        long elapsed = time(call.getValue(), space.getValue());
                        assertTrue(elapsed < SLACK, what + " took " + elapsed + " ms");
                    } finally {
                        stop.set(true);
                        waker.join();
                    }
                }
            }
        }
    }

    private static long time(Consumer<Space<String, Object>> call, Space<String, Object> sp) {
        long start = System.nanoTime();
        call.accept(sp);
        return TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - start);
    }

    /** Notifies the space's waiters every {@code periodMillis}, starting after {@code delayMillis}. */
    private static Thread wake(Object space, AtomicBoolean stop, long delayMillis, long periodMillis) {
        Thread t = new Thread(() -> {
            try {
                Thread.sleep(delayMillis);
                while (!stop.get()) {
                    synchronized (space) {
                        space.notifyAll();
                    }
                    Thread.sleep(periodMillis);
                }
            } catch (InterruptedException ignored) { }
        }, "wait-budget-waker");
        t.setDaemon(true);
        t.start();
        return t;
    }
}
