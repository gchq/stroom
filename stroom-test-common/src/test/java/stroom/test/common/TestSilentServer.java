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

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.ConnectException;
import java.net.Socket;
import java.net.SocketTimeoutException;
import java.net.URI;
import java.nio.charset.StandardCharsets;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class TestSilentServer {

    @Test
    @Timeout(10)
    void testAcceptsButNeverReplies() throws IOException {
        try (final SilentServer silentServer = new SilentServer();
                final Socket socket = connect(silentServer)) {

            final OutputStream outputStream = socket.getOutputStream();
            outputStream.write("GET / HTTP/1.1\r\nHost: localhost\r\n\r\n".getBytes(StandardCharsets.US_ASCII));
            outputStream.flush();

            socket.setSoTimeout(500);
            final InputStream inputStream = socket.getInputStream();
            assertThatThrownBy(inputStream::read)
                    .isInstanceOf(SocketTimeoutException.class);
        }
    }

    @Test
    @Timeout(10)
    void testCountsConnections() throws IOException, InterruptedException {
        try (final SilentServer silentServer = new SilentServer();
                final Socket socket1 = connect(silentServer);
                final Socket socket2 = connect(silentServer)) {

            // Accepting happens on another thread, so give it a moment.
            final long deadline = System.currentTimeMillis() + 5_000;
            while (silentServer.getAcceptedCount() < 2 && System.currentTimeMillis() < deadline) {
                Thread.sleep(10);
            }
            assertThat(silentServer.getAcceptedCount())
                    .isEqualTo(2);
            assertThat(socket1.isConnected())
                    .isTrue();
            assertThat(socket2.isConnected())
                    .isTrue();
        }
    }

    @Test
    @Timeout(10)
    void testCloseRefusesNewConnections() {
        final SilentServer silentServer = new SilentServer();
        final String url = silentServer.getUrl();
        silentServer.close();

        final URI uri = URI.create(url);
        assertThatThrownBy(() -> new Socket(uri.getHost(), uri.getPort()).close())
                .isInstanceOf(ConnectException.class);
    }

    private static Socket connect(final SilentServer silentServer) throws IOException {
        final URI uri = URI.create(silentServer.getUrl());
        return new Socket(uri.getHost(), uri.getPort());
    }
}
