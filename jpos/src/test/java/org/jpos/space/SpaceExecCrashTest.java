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

import java.io.ObjectOutputStream;
import java.io.Serializable;
import java.nio.file.Path;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;
import static org.junit.jupiter.api.Assertions.*;

class SpaceExecCrashTest {
    private static final int HALTED = 73;
    private static final class HaltDuringWrite implements Serializable {
        private void writeObject(ObjectOutputStream stream) { Runtime.getRuntime().halt(HALTED); }
    }

    private static Space<String,Object> open(String backend, String file) {
        return backend.equals("je") ? new JESpace<>("test", file) : new JDBMSpace<>(file, file);
    }

    public static void main(String[] args) {
        var space = open(args[0], args[1]);
        space.exec(tx -> {
            Object claim = tx.inp("ready");
            if (claim == null) throw new AssertionError("claim missed");
            tx.put("claimed", claim);
            if (args[2].equals("during")) tx.out("marker", new HaltDuringWrite());
            return claim;
        });
        if (args[2].equals("after")) Runtime.getRuntime().halt(HALTED);
        throw new AssertionError("writer returned unexpectedly");
    }

    @Test @Timeout(120)
    void reopenSeesWholeClaimAfterProcessTermination(@TempDir Path dir) throws Exception {
        for (String backend : new String[]{"je", "jdbm"}) {
            for (String point : new String[]{"during", "after"}) {
                String file = dir.resolve(backend + "-" + point).toString();
                try (var space = open(backend, file)) {
                    space.out("ready", "first");
                    space.out("ready", "second");
                    space.out("claimed", "old");
                }
                var process = new ProcessBuilder(Path.of(System.getProperty("java.home"), "bin/java").toString(),
                    "-cp", System.getProperty("java.class.path"), SpaceExecCrashTest.class.getName(),
                    backend, file, point).inheritIO().start();
                try {
                    assertTrue(process.waitFor(20, TimeUnit.SECONDS));
                    assertEquals(HALTED, process.exitValue());
                } finally {
                    if (process.isAlive()) process.destroyForcibly();
                }
                try (var space = open(backend, file)) {
                    if (point.equals("during")) assertEquals("first", space.inp("ready"));
                    assertEquals("second", space.inp("ready"));
                    assertNull(space.inp("ready"));
                    assertEquals(point.equals("after") ? "first" : "old", space.inp("claimed"));
                    assertNull(space.inp("claimed"));
                    assertNull(space.inp("marker"));
                }
            }
        }
    }
}
