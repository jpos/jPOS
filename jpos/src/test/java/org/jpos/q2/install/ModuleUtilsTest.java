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

package org.jpos.q2.install;

import org.junit.jupiter.api.Test;

import java.io.InputStream;
import java.net.JarURLConnection;
import java.net.URL;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

public class ModuleUtilsTest {
    private static final String PREFIX = "org/junit/jupiter/api/";
    private static final String RESOURCE = PREFIX + "Test.class";

    @Test
    public void testGetModuleEntriesLeavesTheSharedJarFileOpen() throws Exception {
        URL url = ModuleUtils.class.getClassLoader().getResource(RESOURCE);
        assertEquals("jar", url.getProtocol(), "the test needs a resource that comes from a jar");

        // The JDK caches this JarFile, every reader of the same jar URL shares it.
        JarURLConnection reader = (JarURLConnection) url.openConnection();
        reader.setUseCaches(true);
        try (InputStream in = reader.getInputStream()) {
            List<String> entries = ModuleUtils.getModuleEntries(PREFIX);

            assertTrue(entries.contains(RESOURCE));
            assertTrue(in.readAllBytes().length > 0);
        }
    }
}
