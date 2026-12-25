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

package org.jpos.security;

import static org.apache.commons.lang3.JavaVersion.JAVA_14;
import static org.apache.commons.lang3.SystemUtils.isJavaVersionAtMost;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.fail;

import java.io.IOException;
import java.io.OutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import java.util.Properties;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;

import org.jpos.core.Configuration;
import org.jpos.core.ConfigurationException;
import org.jpos.core.SimpleConfiguration;
import org.jpos.util.Logger;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

public class SimpleKeyFileTest {

    @Test
    public void testConstructor() throws Throwable {
        SimpleKeyFile simpleKeyFile = new SimpleKeyFile();
        assertEquals(0, simpleKeyFile.props.size(), "simpleKeyFile.props.size()");
        assertNull(simpleKeyFile.logger, "simpleKeyFile.logger");
        assertEquals("Key File", simpleKeyFile.header, "simpleKeyFile.header");
        assertNull(simpleKeyFile.realm, "simpleKeyFile.realm");
    }

    @Test
    public void testConstructorThrowsNullPointerException() throws Throwable {
        try {
            new SimpleKeyFile(null);
            fail("Expected NullPointerException to be thrown");
        } catch (NullPointerException ex) {
            assertNull(ex.getMessage(), "ex.getMessage()");
        }
    }

    @Test
    public void testGetLogger() throws Throwable {
        Logger logger = Logger.getLogger("testSimpleKeyFileName");
        SimpleKeyFile simpleKeyFile = new SimpleKeyFile();
        simpleKeyFile.setLogger(logger, "testSimpleKeyFileRealm");
        Logger result = simpleKeyFile.getLogger();
        assertSame(logger, result, "result");
    }

    @Test
    public void testGetPropertyThrowsSecureKeyStoreException() throws Throwable {
        try {
            new SimpleKeyFile().getProperty("testSimpleKeyFileAlias", "testSimpleKeyFileSubName");
            fail("Expected SecureKeyStoreException to be thrown");
        } catch (SecureKeyStore.SecureKeyStoreException ex) {
            assertEquals("Key can't be retrieved. Can't get property: testSimpleKeyFileAlias.testSimpleKeyFileSubName",
                    ex.getMessage(), "ex.getMessage()");
            assertNull(ex.getNested(), "ex.getNested()");
        }
    }

    @Test
    public void testGetRealm() throws Throwable {
        String result = new SimpleKeyFile().getRealm();
        assertNull(result, "result");
    }

    @Test
    public void testGetRealm1() throws Throwable {
        SimpleKeyFile simpleKeyFile = new SimpleKeyFile();
        simpleKeyFile.setLogger(Logger.getLogger("testSimpleKeyFileName"), "testSimpleKeyFileRealm");
        String result = simpleKeyFile.getRealm();
        assertEquals("testSimpleKeyFileRealm", result, "result");
    }

    @Test
    public void testInitThrowsNullPointerException() throws Throwable {
        SimpleKeyFile simpleKeyFile = new SimpleKeyFile();
        try {
            simpleKeyFile.init(null);
            fail("Expected NullPointerException to be thrown");
        } catch (NullPointerException ex) {
            assertNull(ex.getMessage(), "ex.getMessage()");
            assertNull(simpleKeyFile.file, "simpleKeyFile.file");
            assertEquals(0, simpleKeyFile.props.size(), "simpleKeyFile.props.size()");
        }
    }

    @Test
    public void testInitThrowsSecureKeyStoreException() throws Throwable {
        SimpleKeyFile simpleKeyFile = new SimpleKeyFile();
        try {
            simpleKeyFile.init(".");
            fail("Expected SecureKeyStoreException to be thrown");
        } catch (SecureKeyStore.SecureKeyStoreException ex) {
            assertEquals(".", simpleKeyFile.file.getName(), "simpleKeyFile.file.getName()");
            assertEquals(0, simpleKeyFile.props.size(), "simpleKeyFile.props.size()");
        }
    }

    @Test
    public void testLoadThrowsSecureKeyStoreException() throws Throwable {
        SimpleKeyFile simpleKeyFile = new SimpleKeyFile();
        try {
            simpleKeyFile.load();
            fail("Expected SecureKeyStoreException to be thrown");
        } catch (SecureKeyStore.SecureKeyStoreException ex) {
            if (isJavaVersionAtMost(JAVA_14)) {
                assertEquals("java.lang.NullPointerException", ex.getMessage(), "ex.getMessage()");
                assertNull(ex.getNested().getMessage(), "ex.getNested().getMessage()");
            } else {
                assertEquals("java.lang.NullPointerException: Cannot invoke \"java.io.File.canRead()\" because \"this.file\" is null", ex.getMessage(), "ex.getMessage()");
                assertEquals("Cannot invoke \"java.io.File.canRead()\" because \"this.file\" is null", ex.getNested().getMessage(), "ex.getNested().getMessage()");
            }
            assertNull(simpleKeyFile.file, "simpleKeyFile.file");
            assertEquals(0, simpleKeyFile.props.size(), "simpleKeyFile.props.size()");
        }
    }

    @Test
    public void testSetConfigurationThrowsConfigurationException() throws Throwable {
        SimpleKeyFile simpleKeyFile = new SimpleKeyFile();
        Configuration cfg = new SimpleConfiguration(new Properties());
        try {
            simpleKeyFile.setConfiguration(cfg);
            fail("Expected ConfigurationException to be thrown");
        } catch (ConfigurationException ex) {
            assertEquals("", simpleKeyFile.file.getName(), "simpleKeyFile.file.getName()");
            assertEquals("Key File", simpleKeyFile.header, "simpleKeyFile.header");
            assertEquals(0, simpleKeyFile.props.size(), "simpleKeyFile.props.size()");
        }
    }

    @Test
    public void testSetKeyThrowsSecureKeyStoreException() throws Throwable {
        SimpleKeyFile simpleKeyFile = new SimpleKeyFile();
        try {
            simpleKeyFile.setKey("testSimpleKeyFileAlias", null);
            fail("Expected SecureKeyStoreException to be thrown");
        } catch (SecureKeyStore.SecureKeyStoreException ex) {
            if (isJavaVersionAtMost(JAVA_14)) {
                assertEquals("java.lang.NullPointerException", ex.getMessage(), "ex.getMessage()");
                assertNull(ex.getNested().getMessage(), "ex.getNested().getMessage()");
            } else {
                assertEquals("java.lang.NullPointerException: Cannot invoke \"Object.getClass()\" because \"secureKey\" is null", ex.getMessage(), "ex.getMessage()");
                assertEquals("Cannot invoke \"Object.getClass()\" because \"secureKey\" is null", ex.getNested().getMessage(), "ex.getNested().getMessage()");
            }
            assertEquals(0, simpleKeyFile.props.size(), "simpleKeyFile.props.size()");
            assertNull(simpleKeyFile.file, "simpleKeyFile.file");
        }
    }

    @Test
    public void testGetKeyRejectsUnsupportedClassWithoutInitializingOrConstructing(@TempDir Path tempDir)
            throws Exception {
        String initializedProperty = "SimpleKeyFileTest.UnsupportedKey.initialized";
        String constructedProperty = "SimpleKeyFileTest.UnsupportedKey.constructed";
        System.clearProperty(initializedProperty);
        System.clearProperty(constructedProperty);
        Path keyFile = createKeyFile(tempDir, UnsupportedKey.class);

        try {
            SimpleKeyFile simpleKeyFile = new SimpleKeyFile(keyFile.toString());

            SecureKeyStore.SecureKeyStoreException exception = assertThrows(
              SecureKeyStore.SecureKeyStoreException.class,
              () -> simpleKeyFile.getKey("test")
            );

            assertEquals("Unsupported SecureKey class: " + UnsupportedKey.class.getName(),
              exception.getMessage());
            assertNull(System.getProperty(initializedProperty));
            assertNull(System.getProperty(constructedProperty));
        } finally {
            System.clearProperty(initializedProperty);
            System.clearProperty(constructedProperty);
        }
    }

    @Test
    public void testGetKeyAcceptsLegacySubclassNameWithoutInitializingOrConstructing(@TempDir Path tempDir)
            throws Exception {
        String initializedProperty = "SimpleKeyFileTest.LegacySecureDESKey.initialized";
        String constructedProperty = "SimpleKeyFileTest.LegacySecureDESKey.constructed";
        System.clearProperty(initializedProperty);
        System.clearProperty(constructedProperty);
        Path keyFile = createKeyFile(tempDir, LegacySecureDESKey.class);

        try {
            SecureKey key = new SimpleKeyFile(keyFile.toString()).getKey("test");

            assertEquals(SecureDESKey.class, key.getClass());
            assertEquals(64, key.getKeyLength());
            assertEquals("ZPK", key.getKeyType());
            assertNull(System.getProperty(initializedProperty));
            assertNull(System.getProperty(constructedProperty));
        } finally {
            System.clearProperty(initializedProperty);
            System.clearProperty(constructedProperty);
        }
    }

    @Test
    public void testGetKeysLoadsKeyFileOnce(@TempDir Path tempDir) throws Exception {
        Path keyFile = tempDir.resolve("keys");
        writeKeyFile(keyFile, "k1", "k2", "k3");
        AtomicInteger loads = new AtomicInteger();
        SimpleKeyFile simpleKeyFile = new SimpleKeyFile() {
            @Override
            void load() throws SecureKeyStore.SecureKeyStoreException {
                loads.incrementAndGet();
                super.load();
            }
        };
        simpleKeyFile.init(keyFile.toString());
        loads.set(0);

        Map<String, SecureKey> keys = simpleKeyFile.getKeys();

        assertEquals(Set.of("k1", "k2", "k3"), keys.keySet());
        assertEquals(1, loads.get(), "key file loads during getKeys()");
    }

    @Test
    public void testGetKeysSeesKeysAddedToFileAfterInit(@TempDir Path tempDir) throws Exception {
        Path keyFile = tempDir.resolve("keys");
        writeKeyFile(keyFile, "k1");
        SimpleKeyFile simpleKeyFile = new SimpleKeyFile(keyFile.toString());
        writeKeyFile(keyFile, "k1", "k2");

        Map<String, SecureKey> keys = simpleKeyFile.getKeys();

        assertEquals(Set.of("k1", "k2"), keys.keySet());
        assertEquals("ZPK", keys.get("k2").getKeyType());
    }

    @Test
    public void testSetLogger() throws Throwable {
        Logger logger = Logger.getLogger("testSimpleKeyFileName");
        SimpleKeyFile simpleKeyFile = new SimpleKeyFile();
        simpleKeyFile.setLogger(logger, "testSimpleKeyFileRealm");
        assertSame(logger, simpleKeyFile.logger, "simpleKeyFile.logger");
        assertEquals("testSimpleKeyFileRealm", simpleKeyFile.realm, "simpleKeyFile.realm");
    }

    @Test
    public void testSetProperty() throws Throwable {
        SimpleKeyFile simpleKeyFile = new SimpleKeyFile();
        simpleKeyFile.setProperty("testSimpleKeyFileAlias", "testSimpleKeyFileSubName", "testSimpleKeyFileValue");
        assertEquals(1, simpleKeyFile.props.size(), "simpleKeyFile.props.size()");
        assertEquals("testSimpleKeyFileValue", simpleKeyFile.props.get("testSimpleKeyFileAlias.testSimpleKeyFileSubName"),
                "simpleKeyFile.props.get(\"testSimpleKeyFileAlias.testSimpleKeyFileSubName\")");
    }

    @Test
    public void testSetPropertyThrowsNullPointerException() throws Throwable {
        SimpleKeyFile simpleKeyFile = new SimpleKeyFile();
        try {
            simpleKeyFile.setProperty("testSimpleKeyFileAlias", "testSimpleKeyFileSubName", null);
            fail("Expected NullPointerException to be thrown");
        } catch (NullPointerException ex) {
            assertNull(ex.getMessage(), "ex.getMessage()");
            assertEquals(0, simpleKeyFile.props.size(), "simpleKeyFile.props.size()");
        }
    }

    @Test
    public void testStoreThrowsSecureKeyStoreException() throws Throwable {
        SimpleKeyFile simpleKeyFile = new SimpleKeyFile();
        try {
            simpleKeyFile.store();
            fail("Expected SecureKeyStoreException to be thrown");
        } catch (SecureKeyStore.SecureKeyStoreException ex) {
            if (isJavaVersionAtMost(JAVA_14)) {
                assertEquals("java.lang.NullPointerException", ex.getMessage(), "ex.getMessage()");
                assertNull(ex.getNested().getMessage(), "ex.getNested().getMessage()");
            } else {
                assertEquals("java.lang.NullPointerException: Cannot invoke \"java.io.File.canWrite()\" because \"this.file\" is null", ex.getMessage(), "ex.getMessage()");
                assertEquals("Cannot invoke \"java.io.File.canWrite()\" because \"this.file\" is null", ex.getNested().getMessage(), "ex.getNested().getMessage()");
            }
            assertNull(simpleKeyFile.file, "simpleKeyFile.file");
        }
    }

    private Path createKeyFile(Path tempDir, Class<?> keyClass) throws IOException {
        Properties properties = new Properties();
        properties.setProperty("test.class", keyClass.getName());
        properties.setProperty("test.key", "0011223344556677");
        properties.setProperty("test.length", "64");
        properties.setProperty("test.type", "ZPK");
        properties.setProperty("test.checkvalue", "000000");
        Path keyFile = tempDir.resolve("keys");
        try (OutputStream out = Files.newOutputStream(keyFile)) {
            properties.store(out, "test");
        }
        return keyFile;
    }

    private void writeKeyFile(Path keyFile, String... aliases) throws IOException {
        Properties properties = new Properties();
        for (String alias : aliases) {
            properties.setProperty(alias + ".class", SecureDESKey.class.getName());
            properties.setProperty(alias + ".key", "0011223344556677");
            properties.setProperty(alias + ".length", "64");
            properties.setProperty(alias + ".type", "ZPK");
            properties.setProperty(alias + ".checkvalue", "000000");
        }
        try (OutputStream out = Files.newOutputStream(keyFile)) {
            properties.store(out, "test");
        }
    }

    public static class UnsupportedKey {
        static {
            System.setProperty("SimpleKeyFileTest.UnsupportedKey.initialized", "true");
        }

        public UnsupportedKey() {
            System.setProperty("SimpleKeyFileTest.UnsupportedKey.constructed", "true");
        }
    }

    public static class LegacySecureDESKey extends SecureDESKey {
        static {
            System.setProperty("SimpleKeyFileTest.LegacySecureDESKey.initialized", "true");
        }

        public LegacySecureDESKey() {
            System.setProperty("SimpleKeyFileTest.LegacySecureDESKey.constructed", "true");
        }
    }
}
