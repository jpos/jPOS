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

import com.sun.jdi.Bootstrap;
import com.sun.jdi.event.MethodExitEvent;
import com.sun.jdi.event.VMDeathEvent;
import com.sun.jdi.event.VMDisconnectEvent;
import java.nio.file.Path;
import java.util.concurrent.TimeUnit;
import org.jpos.space.JDBMSpace;
import org.jpos.space.JESpace;
import org.jpos.space.Space;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;

/** Reopens a persistent store after abruptly terminating a checkpoint writer. */
public class CheckpointBoundaryTest extends TransactionManager {
    static final long ID = 41;

    enum Backend {
        JE(JESpace.class, "insert", "clearKey"),
        JDBM(JDBMSpace.class, "out", "inp");

        final Class<?> storage;
        final String insert;
        final String clear;

        Backend(Class<?> storage, String insert, String clear) {
            this.storage = storage;
            this.insert = insert;
            this.clear = clear;
        }
    }

    void worker(Backend backend, String mode, String operation, String point, String path) throws Exception {
        setName("probe");
        Space<String,Object> store = backend == Backend.JE
            ? new JESpace<>("probe", path) : JDBMSpace.getSpace("probe", path);
        for (var setting : java.util.Map.of("psp", (Object) store, "doRecover", true).entrySet()) {
            var field = TransactionManager.class.getDeclaredField(setting.getKey());
            field.setAccessible(true);
            field.set(this, setting.getValue());
        }
        String ctx = getKey(CONTEXT, ID), state = getKey(STATE, ID), groups = getKey(GROUPS, ID);
        boolean initial = operation.equals("initial");
        if (mode.equals("inspect")) {
            boolean exists = initial == point.equals("after");
            check(java.util.Objects.equals(store.inp(ctx), exists ? "saved" : null), "context");
            check(java.util.Objects.equals(store.inp(state), exists ? PREPARING : null), "state");
            if (!initial && exists) {
                check("a".equals(store.inp(groups)), "first group");
                check("b".equals(store.inp(groups)), "second group");
            }
            check(store.inp(groups) == null && store.inp(ctx) == null && store.inp(state) == null, "extra records");
            store.close();
            return;
        }
        if (!initial) {
            snapshot(ID, "saved", PREPARING);
            store.out(groups, "a");
            store.out(groups, "b");
        }
        if (point.equals("before")) Runtime.getRuntime().halt(73);
        if (initial) snapshot(ID, "saved", PREPARING);
        else purge(ID, true);
        if (point.equals("after")) Runtime.getRuntime().halt(73);
        throw new AssertionError("debugger missed the intermediate mutation");
    }

    static void check(boolean condition, String message) {
        if (!condition) throw new AssertionError(message);
    }

    // Kill the unmodified candidate after the first key mutation and before the second.
    static void killDuring(Backend backend, String operation, Path store) throws Exception {
        var connector = Bootstrap.virtualMachineManager().defaultConnector();
        var args = connector.defaultArguments();
        args.get("options").setValue("-cp \"" + System.getProperty("java.class.path") + "\"");
        args.get("main").setValue("org.jpos.transaction.CheckpointBoundaryTest " + backend + " write " + operation + " during \"" + store + "\"");
        var vm = connector.launch(args);
        var process = vm.process();
        try {
            var request = vm.eventRequestManager().createMethodExitRequest();
            request.addClassFilter(backend.storage.getName());
            request.enable();
            vm.resume();
            while (true) {
                var events = vm.eventQueue().remove(30000);
                check(events != null, "debugger timeout");
                for (var event : events) {
                    check(!(event instanceof VMDeathEvent || event instanceof VMDisconnectEvent), "missed boundary");
                    if (!(event instanceof MethodExitEvent exit)) continue;
                    if (!exit.method().name().equals(operation.equals("initial") ? backend.insert : backend.clear)) continue;
                    var frames = exit.thread().frames();
                    if (frames.stream().noneMatch(f -> f.location().method().name().equals("exec"))) continue;
                    if (frames.stream().noneMatch(f -> f.location().method().name().equals(
                            operation.equals("initial") ? "snapshot" : "purge"))) continue;
                    process.destroyForcibly();
                    check(process.waitFor(10, TimeUnit.SECONDS), "kill timeout");
                    return;
                }
                events.resume();
            }
        } finally {
            if (process.isAlive()) process.destroyForcibly();
        }
    }

    static void child(Backend backend, String mode, String op, String point, Path store, int expected) throws Exception {
        var process = new ProcessBuilder(Path.of(System.getProperty("java.home"), "bin/java").toString(),
                "-cp", System.getProperty("java.class.path"), CheckpointBoundaryTest.class.getName(),
                backend.name(), mode, op, point, store.toString()).inheritIO().start();
        try {
            check(process.waitFor(45, TimeUnit.SECONDS) && process.exitValue() == expected, mode + " " + op);
        } finally {
            if (process.isAlive()) process.destroyForcibly();
        }
    }

    public static void main(String[] args) throws Exception {
        new CheckpointBoundaryTest().worker(Backend.valueOf(args[0]), args[1], args[2], args[3], args[4]);
        System.exit(0);
    }

    @ParameterizedTest
    @EnumSource(Backend.class)
    @Timeout(180)
    void recoversWholeCheckpointsAcrossProcessCrashes(Backend backend, @TempDir Path out) throws Exception {
        for (String op : new String[]{"initial", "purge"}) {
            for (String point : new String[]{"before", "during", "after"}) {
                Path store = out.resolve(op + "-" + point);
                if (point.equals("during")) killDuring(backend, op, store);
                else child(backend, "write", op, point, store, 73);
                child(backend, "inspect", op, point, store, 0);
            }
        }
    }
}
