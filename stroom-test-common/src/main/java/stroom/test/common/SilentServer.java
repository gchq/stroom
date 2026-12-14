/*
 * Copyright 2026 Crown Copyright
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */

package stroom.test.common;

import stroom.util.logging.LambdaLogger;
import stroom.util.logging.LambdaLoggerFactory;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.SocketException;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;

/// A server that accepts every connection on a local port but never reads from it or
/// replies, holding each socket open until [#close()] is called.
///
/// It stands in for a node that is running but unresponsive, e.g. one whose request
/// threads are all busy, so a test can show that a client gives up rather than waiting
/// forever.
public class SilentServer implements AutoCloseable {

    private static final LambdaLogger LOGGER = LambdaLoggerFactory.getLogger(SilentServer.class);

    private final ServerSocket serverSocket;
    private final List<Socket> acceptedSockets = new CopyOnWriteArrayList<>();
    private final Thread acceptThread;

    /// Starts the server on a free port on the loopback address.
    public SilentServer() {
        try {
            serverSocket = new ServerSocket(0, 50, InetAddress.getLoopbackAddress());
        } catch (final IOException e) {
            throw new UncheckedIOException("Unable to open a server socket", e);
        }
        acceptThread = Thread.ofVirtual()
                .name("SilentServer-" + serverSocket.getLocalPort())
                .start(this::acceptConnections);
    }

    /// @return The base URL of the server, e.g. `http://127.0.0.1:41234`.
    public String getUrl() {
        return "http://" + serverSocket.getInetAddress().getHostAddress() + ":" + serverSocket.getLocalPort();
    }

    /// @return The number of connections accepted so far.
    public int getAcceptedCount() {
        return acceptedSockets.size();
    }

    /// Closes the server socket and every accepted socket.
    @Override
    public void close() {
        try {
            serverSocket.close();
        } catch (final IOException e) {
            LOGGER.debug("Error closing server socket", e);
        }
        for (final Socket socket : acceptedSockets) {
            try {
                socket.close();
            } catch (final IOException e) {
                LOGGER.debug("Error closing accepted socket", e);
            }
        }
        try {
            acceptThread.join();
        } catch (final InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    private void acceptConnections() {
        while (!serverSocket.isClosed()) {
            try {
                final Socket socket = serverSocket.accept();
                // Hold the socket open without reading or writing.
                acceptedSockets.add(socket);
            } catch (final SocketException e) {
                // Expected when the server socket is closed.
                LOGGER.debug("Server socket closed", e);
            } catch (final IOException e) {
                LOGGER.debug("Error accepting connection", e);
            }
        }
    }
}
