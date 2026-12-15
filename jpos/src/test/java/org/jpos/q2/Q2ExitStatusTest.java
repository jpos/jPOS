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

package org.jpos.q2;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * A QBean that refuses its configuration stops Q2 with {@link Q2#shutdown(int)},
 * and the status reaches the process exit code.
 */
class Q2ExitStatusTest {
    private static final int STATUS = 3;

    /** Refuses to start: stops its Q2 with {@link #STATUS}. */
    public static class Refuse extends QBeanSupport {
        @Override
        protected void startService() {
            getServer().shutdown(STATUS);
        }
    }

    /** Stops its Q2 with {@link #STATUS}, then with a clean {@code shutdown()}. */
    public static class RefuseThenStop extends QBeanSupport {
        @Override
        protected void startService() {
            getServer().shutdown(STATUS);
            getServer().shutdown();
        }
    }

    @Test
    void standaloneQ2ExitsWithTheStatus(@TempDir Path dir) throws Exception {
        Path deploy = deployDir(dir, Refuse.class);
        Process process = new ProcessBuilder(
            Path.of(System.getProperty("java.home"), "bin", "java").toString(),
            "-cp", System.getProperty("java.class.path"),
            Q2.class.getName(), "-d", deploy.toString())
            .redirectErrorStream(true)
            .redirectOutput(dir.resolve("q2.log").toFile())
            .start();
        assertTrue(process.waitFor(60, TimeUnit.SECONDS), "Q2 stops by itself");
        assertEquals(STATUS, process.exitValue(), Files.readString(dir.resolve("q2.log")));
    }

    @Test
    void embeddedQ2RecordsTheStatus(@TempDir Path dir) throws Exception {
        assertEquals(STATUS, runEmbedded(deployDir(dir, Refuse.class)).getExitStatus());
    }

    @Test
    void aLaterCleanShutdownKeepsTheStatus(@TempDir Path dir) throws Exception {
        assertEquals(STATUS, runEmbedded(deployDir(dir, RefuseThenStop.class)).getExitStatus());
    }

    @Test
    void aCleanShutdownExitsWithZero() {
        Q2 q2 = new Q2(new String[0]);
        q2.shutdown();
        assertEquals(0, q2.getExitStatus());
    }

    private static Q2 runEmbedded(Path deploy) throws InterruptedException {
        Q2 q2 = new Q2(new String[] { "-d", deploy.toString(), "-Nh" });
        q2.start();
        long deadline = System.currentTimeMillis() + 60_000;
        while (System.currentTimeMillis() < deadline && (q2.getExitStatus() == 0 || q2.running()))
            Thread.sleep(50);
        assertFalse(q2.running(), "Q2 stops by itself");
        q2.shutdown(true);
        return q2;
    }

    private static Path deployDir(Path dir, Class<? extends QBeanSupport> qbean) throws Exception {
        Path deploy = Files.createDirectory(dir.resolve("deploy"));
        Files.writeString(deploy.resolve("10_refuse.xml"),
            "<qbean name='refuse' class='" + qbean.getName() + "'/>");
        return deploy;
    }
}
