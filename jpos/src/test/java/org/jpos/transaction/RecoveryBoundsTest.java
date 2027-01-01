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

import org.jpos.q2.Q2;
import org.jpos.space.JESpace;
import org.jpos.space.LSpace;
import org.jpos.space.Space;
import org.jpos.space.SpaceError;
import org.jpos.space.SpaceFactory;
import org.jpos.space.SpaceInterceptor;
import org.jpos.space.SpaceTxn;
import org.jpos.space.TSpace;
import java.util.function.Function;
import org.jpos.util.NameRegistrar;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;

import java.io.Serializable;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Recovery bounds on a persistent space that cannot list its keys, where the manager has no way
 * to tell whether records of a previous version are waiting to be replayed.
 */
@Timeout(value = 60, unit = TimeUnit.SECONDS, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
public class RecoveryBoundsTest {
    private static final String SPACE = "lspace:recovery-bounds-test";

    @Test
    public void managerDoesNotStartWithoutBoundsOnASpaceThatCannotListKeys(@TempDir Path deployDir) throws Exception {
        String name = "rb-no-bounds";
        Space<String, Object> psp = opaqueSpace(name);
        deploy(deployDir, name);
        Q2 q2 = new Q2(deployDir.toString());
        q2.start();
        try {
            assertTrue(q2.ready(20000L));
            assertNull(psp.rdp(name + "." + TransactionManager.HEAD), "no default head must be written");
            assertNull(psp.rdp(name + "." + TransactionManager.TAIL), "no default tail must be written");
            Context ctx = new Context();
            ctx.put("queued", true);
            SpaceFactory.getSpace(SPACE).out(name, ctx);
            assertNull(ctx.get("id", 500L), "no transaction must be admitted");
        } finally {
            q2.shutdown(true);
        }
    }

    @Test
    public void boundsWithoutTheMarkerAreNotTrusted(@TempDir Path deployDir) throws Exception {
        String name = "rb-unverified-bounds";
        Space<String, Object> psp = opaqueSpace(name);
        psp.out(name + "." + TransactionManager.TAIL, 100L);
        psp.out(name + "." + TransactionManager.HEAD, 100L);
        deploy(deployDir, name);
        Q2 q2 = new Q2(deployDir.toString());
        q2.start();
        try {
            assertTrue(q2.ready(20000L));
            Context ctx = new Context();
            ctx.put("queued", true);
            SpaceFactory.getSpace(SPACE).out(name, ctx);
            assertNull(ctx.get("id", 500L), "no transaction must be admitted");
            assertNull(psp.rdp(name + "." + TransactionManager.BOUNDS));
        } finally {
            q2.shutdown(true);
        }
    }

    @Test
    public void managerStartsOnceTheBoundsAreStored(@TempDir Path deployDir) throws Exception {
        String name = "rb-with-bounds";
        Space<String, Object> psp = opaqueSpace(name);
        psp.out(name + "." + TransactionManager.TAIL, 100L);
        psp.out(name + "." + TransactionManager.HEAD, 100L);
        psp.out(name + "." + TransactionManager.BOUNDS, 1);
        deploy(deployDir, name);
        Q2 q2 = new Q2(deployDir.toString());
        q2.start();
        try {
            assertTrue(q2.ready(20000L));
            Context ctx = new Context();
            ctx.put("queued", true);
            SpaceFactory.getSpace(SPACE).out(name, ctx);
            assertEquals(Long.valueOf(100L), ctx.get("id", 20000L));
        } finally {
            q2.shutdown(true);
        }
    }

    @Test
    public void failedCheckpointReplacementKeepsPreviousContext(@TempDir Path dir) throws Exception {
        String name = "rb-checkpoint-replacement";
        JESpace<String, Object> store = new JESpace<>(name, dir.resolve("store").toString());
        NameRegistrar.register("spacelet:" + name, store);
        Path deployDir = Files.createDirectory(dir.resolve("deploy"));
        deploy(deployDir, name);
        Q2 q2 = new Q2(deployDir.toString());
        try {
            q2.start();
            assertTrue(q2.ready(20000L));
            TransactionManager tm = NameRegistrar.get(name);
            tm.snapshot(42L, "saved", TransactionManager.PREPARING);
            // The array is Serializable, but its element cannot be written.
            assertThrows(SpaceError.class, () -> tm.snapshot(42L, new Object[] { new Object() }));
            assertEquals("saved", store.rdp(tm.getKey(TransactionManager.CONTEXT, 42L)));
            assertEquals(TransactionManager.PREPARING, store.rdp(tm.getKey(TransactionManager.STATE, 42L)));
        } finally {
            q2.shutdown(true);
            NameRegistrar.unregister("spacelet:" + name);
            store.close();
        }
    }

    @Test
    void recoveryRequiresExecBeforeInitializingBounds(@TempDir Path dir) throws Exception {
        for (boolean recover : new boolean[]{true, false}) {
            String name = "rb-no-exec-" + recover;
            var store = new TSpace<String,Object>();
            NameRegistrar.register("spacelet:" + name, store);
            Path deployDir = Files.createDirectory(dir.resolve(name));
            deploy(deployDir, name, recover);
            Q2 q2 = new Q2(deployDir.toString());
            try {
                q2.start();
                assertTrue(q2.ready(20000L));
                if (recover) {
                    assertNull(NameRegistrar.getIfExists(name));
                } else {
                    TransactionManager tm = NameRegistrar.get(name);
                    Context ctx = new Context();
                    tm.queue(ctx);
                    assertEquals(Long.valueOf(42L), ctx.get("id", 20000L));
                }
                assertTrue(store.getKeySet().isEmpty(), "no recovery metadata should be written");
            } finally {
                q2.shutdown(true);
                NameRegistrar.unregister("spacelet:" + name);
            }
        }
    }

    /** A space reachable by name that is neither a LocalSpace nor a JDBMSpace. */
    private static Space<String, Object> opaqueSpace(String name) {
        Space<String, Object> space = new SpaceInterceptor<>(new LSpace<String,Object>()) {
            @Override
            public <R> R exec(Function<SpaceTxn<String,Object>,R> body) {
                return sp.exec(body);
            }
        };
        NameRegistrar.register("spacelet:" + name, space);
        return space;
    }

    private static Path deploy(Path deployDir, String name) throws Exception {
        return deploy(deployDir, name, true);
    }

    private static Path deploy(Path deployDir, String name, boolean recover) throws Exception {
        Path descriptor = deployDir.resolve("10_" + name + ".xml");
        Files.writeString(descriptor,
            "<" + name + " class='org.jpos.transaction.TransactionManager'>\n"
          + " <property name='queue' value='" + name + "' />\n"
          + " <property name='space' value='" + SPACE + "' />\n"
          + " <property name='persistent-space' value='spacelet:" + name + "' />\n"
          + " <property name='recover' value='" + recover + "' />\n"
          + " <property name='initial-tail' value='42' />\n"
          + " <participant class='" + Id.class.getName() + "' />\n"
          + "</" + name + ">\n");
        return descriptor;
    }

    /** Tells the test which id its transaction got. */
    public static class Id implements TransactionParticipant {
        @Override
        public int prepare(long id, Serializable context) {
            ((Context) context).put("id", id);
            return TransactionConstants.PREPARED | TransactionConstants.READONLY;
        }
    }
}
