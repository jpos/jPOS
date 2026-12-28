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

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Test SpaceFactory support for LSpace creation via 'lspace' URI prefix.
 */
public class SpaceFactoryLSpaceTest {

    @Test
    public void testCreateLSpaceViaFactory() {
        Space sp = SpaceFactory.getSpace("lspace:test");
        assertNotNull(sp, "Space should be created");
        assertTrue(sp instanceof LSpace, "Should be an instance of LSpace");
        assertTrue(sp instanceof LocalSpace, "Should implement LocalSpace");
    }

    @Test
    public void testLSpaceBasicOperations() {
        Space sp = SpaceFactory.getSpace("lspace:functional-test");

        // Test basic operations
        sp.out("testKey", "testValue");
        assertEquals("testValue", sp.rdp("testKey"));
        assertEquals("testValue", sp.inp("testKey"));
        assertNull(sp.rdp("testKey"));
    }

    @Test
    public void testDefaultSpaceIsSharedLSpace() {
        Space sp = SpaceFactory.getSpace();
        assertTrue(sp instanceof LSpace, "Default space should be LSpace");
        assertSame(sp, SpaceFactory.getSpace((String) null));
        assertSame(sp, SpaceFactory.getSpace(""));
        assertSame(sp, SpaceFactory.getSpace("default"));
        assertSame(sp, SpaceFactory.getSpace("lspace:default"));
        assertSame(sp, SpaceFactory.getSpace(SpaceFactory.LSPACE, SpaceFactory.DEFAULT, null));
    }

    @Test
    public void testBareNameIsLSpaceName() {
        Space<String,String> bare = SpaceFactory.getSpace("orders-848");
        Space<String,String> qualified = SpaceFactory.getSpace("lspace:orders-848");
        assertTrue(bare instanceof LSpace, "Bare name should resolve to an LSpace");
        assertSame(bare, qualified);

        bare.out("k", "from-bare");
        assertEquals("from-bare", qualified.inp("k"));
        qualified.out("k", "from-qualified");
        assertEquals("from-qualified", bare.inp("k"));
        assertNull(bare.rdp("k"));
    }

    @Test
    public void testExplicitTSpaceSchemesStillSelectTSpace() {
        Space tsp = SpaceFactory.getSpace("tspace:legacy");
        assertTrue(tsp instanceof TSpace, "tspace prefix should create TSpace");
        assertSame(tsp, SpaceFactory.getSpace("tspace:legacy"));

        Space transientSp = SpaceFactory.getSpace("transient:legacy");
        assertTrue(transientSp instanceof TSpace, "transient prefix should create TSpace");

        Space tDefault = SpaceFactory.getSpace("tspace:default");
        assertTrue(tDefault instanceof TSpace);
        assertNotSame(SpaceFactory.getSpace(), tDefault, "tspace:default is not the default space");
    }

    @Test
    public void testRepeatedCloseKeepsDefaultSpaceUsable() throws Exception {
        Space<String,String> sp = SpaceFactory.getSpace();
        String key = "close-848-" + System.nanoTime();
        sp.out(key, "before");
        sp.close();
        sp.close();
        assertSame(sp, SpaceFactory.getSpace(), "close must not unregister the shared space");
        assertEquals("before", sp.inp(key), "close must preserve queued entries");

        // A take that is already waiting when another borrower closes must still be served.
        String waitKey = key + "-wait";
        var taken = new java.util.concurrent.CompletableFuture<String>();
        Thread t = Thread.ofVirtual().start(() -> taken.complete(sp.in(waitKey, 10_000L)));
        try {
            awaitWaiting(t);
            Space<String,String> other = SpaceFactory.getSpace("lspace:default");
            other.close();
            other.out(waitKey, "after");
            assertEquals("after", taken.get(5, java.util.concurrent.TimeUnit.SECONDS));
        } finally {
            t.interrupt();
        }
    }

    private static void awaitWaiting(Thread t) throws InterruptedException {
        long deadline = System.nanoTime() + java.util.concurrent.TimeUnit.SECONDS.toNanos(5);
        while (t.getState() != Thread.State.WAITING && t.getState() != Thread.State.TIMED_WAITING) {
            assertTrue(System.nanoTime() < deadline, "thread did not start waiting");
            Thread.sleep(2);
        }
    }
}
