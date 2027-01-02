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

package org.jpos.core;

import org.jpos.q2.CLI;
import org.jpos.q2.CLIContext;
import org.jpos.q2.cli.CRYPTO;
import org.jline.reader.LineReader;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import javax.crypto.SecretKey;
import javax.crypto.spec.SecretKeySpec;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.util.Base64;
import java.util.HashMap;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * Unit tests for the {@link CRYPTO} CLI command.
 * <p>
 * The CRYPTO command supports two separate subcommands:
 * <pre>{@code
 * crypto generate [keyName]            # print a new key and its env var name
 * crypto encrypt [keyName]             # prompt securely for the secret, print enc::...
 * }</pre>
 * </p>
 * <p>
 * {@code crypto encrypt} never takes the secret as a command-line argument;
 * it reads it through {@link CLIContext#readSecurely(String)} so the secret
 * does not appear in CLI/shell history. Tests stub {@link LineReader} to
 * supply the prompted secret.
 * </p>
 * <h3>Test Key Injection Pattern</h3>
 * <p>
 * These tests use the same {@link SystemKeyManager.KeySupplier} injection pattern as other
 * SystemKeyManager tests. The supplier is set up in {@link #setup()} with a default key,
 * and individual test methods add additional named keys as needed via {@code testKeys.put()}.
 * </p>
 * <p>
 * Cleanup happens in {@link #cleanup()}, which resets the supplier to null (restoring
 * environment-variable behavior) and clears the local test key map.
 * </p>
 */
public class CRYPTOTest {

    // Local storage for test keys: maps key names to their raw byte values.
    // Populated in setup() with the default key, and extended by individual test methods.
    private final Map<String, byte[]> testKeys = new HashMap<>();

    /**
     * Sets up a test supplier with a randomly generated default key before each test.
     * This ensures every test starts with a valid encryption key without relying on
     * environment variables.
     */
    @BeforeEach
    void setup() {
        SystemKeyManager manager = SystemKeyManager.getInstance();
        String base64Key = manager.generateKey("default");
        testKeys.put("default", Base64.getDecoder().decode(base64Key));
        manager.setKeySupplier(this::getTestKey);
    }

    /**
     * Cleans up the supplier after each test to ensure test isolation.
     */
    @AfterEach
    void cleanup() {
        SystemKeyManager.getInstance().setKeySupplier(null);
        testKeys.clear();
    }

    /**
     * Returns a SecretKey for the given key name by looking it up in the testKeys map.
     * This method is used as a method reference for {@link SystemKeyManager#setKeySupplier(KeySupplier)}.
     *
     * @param name the key name to look up
     * @return the SecretKey, or null if not found
     */
    private SecretKey getTestKey(String name) {
        byte[] bytes = testKeys.get(name);
        return bytes != null ? new SecretKeySpec(bytes, "AES") : null;
    }

    /** Builds a non-interactive CLIContext writing to {@code out}, with an optional reader. */
    private CLIContext newCli(ByteArrayOutputStream out, LineReader reader) throws Exception {
        CLI cliObj = new CLI(null, new ByteArrayInputStream(new byte[0]), out, null, false, false);
        CLIContext.Builder builder = CLIContext.builder().cli(cliObj).out(out);
        if (reader != null) {
            builder.reader(reader);
        }
        return builder.build();
    }

    /** A LineReader whose masked readLine returns {@code secret}, as readSecurely() uses. */
    private LineReader secureReaderReturning(String secret) {
        LineReader reader = mock(LineReader.class);
        when(reader.readLine(anyString(), eq('*'))).thenReturn(secret);
        return reader;
    }

    /**
     * Verifies that the CRYPTO command encrypts a secret and produces output
     * starting with {@code enc::}, which is the prefix used by {@link CryptoEnvironmentProvider}.
     * <p>
     * The test then decrypts the output to verify the round-trip produces the original input.
     * </p>
     */
    @Test
    public void testCryptoCommandEncryptsDirectly() throws Exception {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        LineReader reader = secureReaderReturning("my-secret-password");
        CLIContext cli = newCli(out, reader);

        CRYPTO cmd = new CRYPTO();

        // args[0] = "crypto", args[1] = "encrypt"; the secret comes only from the prompt
        cmd.exec(cli, new String[]{"crypto", "encrypt"});

        String output = out.toString().trim();
        assertNotNull(output);
        assertTrue(output.startsWith("enc::"), "Output should start with 'enc::'");

        // Decrypt the output to verify the round-trip produces the original input
        CryptoEnvironmentProvider provider = new CryptoEnvironmentProvider();
        String decrypted = provider.get(output.substring(5));
        assertEquals("my-secret-password", decrypted, "Decrypted text should match the CLI input");
        verify(reader).readLine(anyString(), eq('*'));
    }

    /**
     * Verifies that the CRYPTO command with a named key ("db") produces output
     * starting with {@code enc::db:}, which includes the key name in the ciphertext.
     */
    @Test
    public void testCryptoCommandWithKeyName() throws Exception {
        SystemKeyManager manager = SystemKeyManager.getInstance();
        String base64Key = manager.generateKey("db");
        testKeys.put("db", Base64.getDecoder().decode(base64Key));

        ByteArrayOutputStream out = new ByteArrayOutputStream();
        CLIContext cli = newCli(out, secureReaderReturning("my-secret-password"));

        CRYPTO cmd = new CRYPTO();

        // args[0] = "crypto", args[1] = "encrypt", args[2] = "db"
        cmd.exec(cli, new String[]{"crypto", "encrypt", "db"});

        String output = out.toString().trim();
        assertNotNull(output);
        assertTrue(output.startsWith("enc::db:"), "Output should start with 'enc::db:'");

        // Decrypt to verify the round-trip produces the original input
        CryptoEnvironmentProvider provider = new CryptoEnvironmentProvider();
        String decrypted = provider.get(output.substring(5));
        assertEquals("my-secret-password", decrypted, "Decrypted text should match the CLI input");
    }

    /**
     * The literal value {@code generate} must be encryptable: with the old
     * {@code crypto <secret>} form it was hijacked by key generation. Now it is
     * entered only via the secure prompt, so it round-trips as a secret.
     */
    @Test
    public void testEncryptLiteralGenerate() throws Exception {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        CLIContext cli = newCli(out, secureReaderReturning("generate"));

        new CRYPTO().exec(cli, new String[]{"crypto", "encrypt"});

        String output = out.toString().trim();
        assertTrue(output.startsWith("enc::"), "Should encrypt, not generate a key: " + output);
        assertFalse(output.contains("Key Generated"));
        assertEquals("generate",
                new CryptoEnvironmentProvider().get(output.substring(5)));
    }

    /**
     * The secret must be absent from the command line (what CLI/shell history
     * records) and from the output: only {@code crypto encrypt [keyName]} is
     * passed as args, the secret arrives via a masked prompt, and the output
     * is ciphertext only.
     */
    @Test
    public void testEncryptSecretAbsentFromCommandLineAndOutput() throws Exception {
        String secret = "DUMMY-SECRET-9f8e7d6c";
        String[] args = {"crypto", "encrypt", "default"};
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        LineReader reader = secureReaderReturning(secret);
        CLIContext cli = newCli(out, reader);

        new CRYPTO().exec(cli, args);

        assertFalse(String.join(" ", args).contains(secret),
                "Secret must not appear in the command-line arguments recorded in history");
        String output = out.toString();
        assertFalse(output.contains(secret), "Secret must not appear in the output");
        assertTrue(output.trim().startsWith("enc::"), "Output should be ciphertext: " + output);
        verify(reader).readLine(anyString(), eq('*'));
        verify(reader, never()).readLine(anyString());
    }

    /**
     * {@code crypto generate [keyName]} remains a separate command and prints
     * the generated key plus its environment variable name.
     */
    @Test
    public void testCryptoGenerate() throws Exception {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        CLIContext cli = newCli(out, null);

        new CRYPTO().exec(cli, new String[]{"crypto", "generate", "db"});

        String output = out.toString();
        assertTrue(output.contains("=== Key Generated ==="), output);
        assertTrue(output.contains("Key Name: db"), output);
        assertTrue(output.contains("Environment Variable: JPOS_ENCRYPTION_KEY_DB"), output);
        assertTrue(output.contains("Key (Base64): "), output);
    }

    /**
     * Without a reader there is no secure prompt, so {@code crypto encrypt}
     * must fail gracefully instead of throwing a NullPointerException.
     */
    @Test
    public void testEncryptWithoutReaderShowsUsage() throws Exception {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        CLIContext cli = newCli(out, null);

        new CRYPTO().exec(cli, new String[]{"crypto", "encrypt"});

        String output = out.toString();
        assertTrue(output.contains("interactive terminal"), output);
        assertFalse(output.trim().startsWith("enc::"));
    }

    /**
     * The old {@code crypto <secret>} form is no longer accepted: a bare
     * secret argument shows usage and never reaches the output.
     */
    @Test
    public void testOldSecretArgumentFormShowsUsage() throws Exception {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        CLIContext cli = newCli(out, null);

        new CRYPTO().exec(cli, new String[]{"crypto", "my-secret-password"});

        String output = out.toString();
        assertTrue(output.contains("Usage: crypto generate"), output);
        assertTrue(output.contains("Usage: crypto encrypt"), output);
        assertFalse(output.contains("my-secret-password"));
    }

    /**
     * Verifies that the CRYPTO command rejects too many arguments by printing usage instructions.
     */
    @Test
    public void testCryptoCommandTooManyArguments() throws Exception {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        CLIContext cli = newCli(out, null);

        CRYPTO cmd = new CRYPTO();

        // passing 4 arguments: args[0]="crypto", args[1]="encrypt", args[2]="db", args[3]="extra"
        cmd.exec(cli, new String[]{"crypto", "encrypt", "db", "extra"});

        String output = out.toString().trim();
        assertTrue(output.contains("Usage: crypto generate"),
                "Output should contain usage instructions when given too many arguments");
    }

    /**
     * Verifies that {@link CryptoEnvironmentProvider#encrypt(String)} produces valid encrypted output
     * with the correct prefix and a ciphertext long enough to indicate real encryption.
     */
    @Test
    public void testCryptoDirectly() throws Exception {
        String input = "my-password";
        String encrypted = CryptoEnvironmentProvider.encrypt(input);

        assertNotNull(encrypted);
        assertTrue(encrypted.startsWith("enc::"), "Output should start with 'enc::'");

        String encryptedPart = encrypted.substring(5);

        byte[] decoded = java.util.Base64.getDecoder().decode(encryptedPart);
        assertNotNull(decoded);
        assertTrue(decoded.length > 12, "Ciphertext should be longer than just the plaintext");
    }

    /**
     * Verifies that encrypting the same value twice produces different ciphertexts.
     * This confirms that AES-GCM is using a random IV (initialization vector) each time,
     * which is essential for semantic security — identical plaintexts should not produce
     * identical ciphertexts.
     */
    @Test
    public void testDifferentEncryptions() throws Exception {
        String input = "same-password";
        String encrypted1 = CryptoEnvironmentProvider.encrypt(input);
        String encrypted2 = CryptoEnvironmentProvider.encrypt(input);

        assertNotEquals(encrypted1, encrypted2);
    }

    /**
     * Verifies that encrypting with a named key ("db") produces output starting with
     * {@code enc::db:}, confirming the key name is embedded in the ciphertext prefix.
     */
    @Test
    public void testEncryptWithKeyName() throws Exception {
        SystemKeyManager manager = SystemKeyManager.getInstance();
        String base64Key = manager.generateKey("db");
        testKeys.put("db", Base64.getDecoder().decode(base64Key));

        String input = "my-password";
        String encrypted = CryptoEnvironmentProvider.encrypt(input, "db");

        assertNotNull(encrypted);
        assertTrue(encrypted.startsWith("enc::db:"), "Output should start with 'enc::db:'");
    }

    /**
     * Verifies that encrypting with multiple named keys ("db", "api", "cache") produces
     * distinct ciphertexts for each key. This confirms that different keys produce
     * different encrypted outputs even when the plaintext is identical.
     */
    @Test
    public void testEncryptWithMultipleKeyNames() throws Exception {
        SystemKeyManager manager = SystemKeyManager.getInstance();
        String base64Db = manager.generateKey("db");
        String base64Api = manager.generateKey("api");
        String base64Cache = manager.generateKey("cache");
        testKeys.put("db", Base64.getDecoder().decode(base64Db));
        testKeys.put("api", Base64.getDecoder().decode(base64Api));
        testKeys.put("cache", Base64.getDecoder().decode(base64Cache));

        String input = "test-password";
        String encryptedDb = CryptoEnvironmentProvider.encrypt(input, "db");
        String encryptedApi = CryptoEnvironmentProvider.encrypt(input, "api");
        String encryptedCache = CryptoEnvironmentProvider.encrypt(input, "cache");

        assertNotNull(encryptedDb);
        assertNotNull(encryptedApi);
        assertNotNull(encryptedCache);

        assertTrue(encryptedDb.startsWith("enc::db:"));
        assertTrue(encryptedApi.startsWith("enc::api:"));
        assertTrue(encryptedCache.startsWith("enc::cache:"));

        // Extract the ciphertext portion (after the key name prefix)
        String encryptedPartDb = encryptedDb.substring(7);
        String encryptedPartApi = encryptedApi.substring(8);
        String encryptedPartCache = encryptedCache.substring(9);

        assertNotEquals(encryptedPartDb, encryptedPartApi, "Base64 parts should be different for different keys");
        assertNotEquals(encryptedPartApi, encryptedPartCache, "Base64 parts should be different for different keys");
        assertNotEquals(encryptedPartDb, encryptedPartCache, "Base64 parts should be different for different keys");
    }

}
