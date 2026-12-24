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

package org.jpos.iso;

import org.jpos.core.SimpleConfiguration;
import org.jpos.iso.channel.NACChannel;
import org.jpos.iso.packager.ISO87APackager;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.SocketTimeoutException;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

@Timeout(30)
class ISOServerHostLimitTest {
    private static int freePort() throws IOException {
        try (ServerSocket ss = new ServerSocket(0)) {
            return ss.getLocalPort();
        }
    }

    private static Socket connect(int port) throws IOException {
        Socket s = new Socket();
        s.connect(new InetSocketAddress("127.0.0.1", port), 2000);
        s.setSoTimeout(500);
        return s;
    }

    /** @return true if the server closed the connection, false if it is still open and idle. */
    private static boolean closedByServer(Socket s) throws IOException {
        try {
            return s.getInputStream().read() == -1;
        } catch (SocketTimeoutException e) {
            return false;
        } catch (IOException e) {
            return true; // connection reset
        }
    }

    private static void awaitActive(ISOServer server, int expected) throws InterruptedException {
        for (int i = 0; i < 100 && server.getActiveConnections() != expected; i++)
            Thread.sleep(50);
        assertEquals(expected, server.getActiveConnections(), "active connections");
    }

    @Test
    void sessionsFromOneAddressAreLimited() throws Exception {
        int port = freePort();
        NACChannel template = new NACChannel(new ISO87APackager(), null);
        template.setConfiguration(new SimpleConfiguration());
        ISOServer server = new ISOServer(port, template, 10);
        SimpleConfiguration cfg = new SimpleConfiguration();
        cfg.put("max-sessions-per-host", "2");
        server.setConfiguration(cfg);
        Thread t = new Thread(server, "host-limit-test-server");
        t.setDaemon(true);
        t.start();
        try {
            Socket first = null;
            for (int i = 0; i < 100 && first == null; i++) {
                try {
                    first = connect(port);
                } catch (IOException e) {
                    Thread.sleep(50); // not listening yet
                }
            }
            assertTrue(first != null, "server is listening");
            try (Socket a = first; Socket b = connect(port)) {
                awaitActive(server, 2);
                try (Socket c = connect(port)) {
                    assertTrue(closedByServer(c), "third session from the same address is refused");
                }
                assertFalse(closedByServer(a), "earlier sessions are kept");
                assertEquals(2, server.getActiveConnections(), "refused session holds no permit");
                b.close();
                awaitActive(server, 1);
                try (Socket d = connect(port)) {
                    awaitActive(server, 2);
                    assertFalse(closedByServer(d), "a new session is accepted once one has ended");
                }
            }
        } finally {
            server.shutdown();
        }
    }
}
