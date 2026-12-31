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

package org.jpos.q2.cli;

import org.jpos.core.CryptoEnvironmentProvider;
import org.jpos.core.SystemKeyManager;
import org.jpos.q2.CLICommand;
import org.jpos.q2.CLIContext;

/**
 * Encrypt a secret using AES-256-GCM, or generate a new encryption key.
 * <p>
 * Usage: crypto generate [keyName]
 * Usage: crypto encrypt [keyName]
 * <p>
 * {@code crypto encrypt} prompts for the secret with a masked input
 * ({@link CLIContext#readSecurely(String)}); the secret is never taken from
 * the command line, so it does not appear in the CLI (or shell) history.
 * Output: {@code enc::[keyname:]base64-encoded-ciphertext}
 */
public class CRYPTO implements CLICommand {

    @Override
    public void exec(CLIContext cli, String[] args) throws Exception {
        if (args.length < 2 || args.length > 3) {
            usage(cli);
            return;
        }

        if ("generate".equals(args[1])) {
            handleGenerate(cli, args);
        } else if ("encrypt".equals(args[1])) {
            handleEncrypt(cli, args);
        } else {
            usage(cli);
        }
    }

    private void handleGenerate(CLIContext cli, String[] args) {
        String keyName = args.length > 2 ? args[2] : null;
        SystemKeyManager manager = SystemKeyManager.getInstance();

        String keyBase64 = manager.generateKey(keyName);
        String envVarName = manager.getEnvVarName(keyName);

        cli.println("=== Key Generated ===");
        cli.println("Key Name: " + (keyName == null ? "default" : keyName));
        cli.println("Environment Variable: " + envVarName);
        cli.println("Key (Base64): " + keyBase64);
        cli.println("=====================");
    }

    private void handleEncrypt(CLIContext cli, String[] args) {
        String keyName = args.length > 2 ? args[2] : null;

        if (cli.getReader() == null) {
            cli.println("crypto encrypt requires an interactive terminal to prompt securely for the secret.");
            usage(cli);
            return;
        }
        String secret = cli.readSecurely("Enter secret to encrypt: ");
        if (secret == null) {
            cli.println("No secret entered.");
            return;
        }
        String encrypted = CryptoEnvironmentProvider.encrypt(secret, keyName);
        cli.println(encrypted);
    }

    public void usage(CLIContext cli) {
        cli.println("Usage: crypto generate [keyName]");
        cli.println("Usage: crypto encrypt [keyName]");
        cli.println("crypto generate prints a new AES-256 key and its environment variable name.");
        cli.println("Encrypts a secret using AES-256-GCM authenticated encryption.");
        cli.println("crypto encrypt prompts securely for the secret; it is never taken from the command line.");
        cli.println("Output format: enc::keyname:base64-encoded-ciphertext");
        cli.println("If keyName is not provided, uses the default key.");
        cli.println("The encrypted value can be used in db.properties with the enc:: prefix.");
    }
}
