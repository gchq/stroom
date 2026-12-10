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

package stroom.node.api;

import jakarta.ws.rs.ProcessingException;
import jakarta.ws.rs.WebApplicationException;
import org.apache.hc.client5.http.ConnectTimeoutException;
import org.apache.hc.client5.http.impl.classic.RequestFailedException;
import org.apache.hc.core5.http.ConnectionRequestTimeoutException;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.io.InterruptedIOException;
import java.net.ConnectException;
import java.net.SocketTimeoutException;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class TestNodeCallUtil {

    private static final String NODE_NAME = "node2";
    private static final String URL = "http://node2:8080/api/node/v1/ping/node2";

    @Test
    void testReadTimeout() {
        final ProcessingException processingException = new ProcessingException(
                "java.net.SocketTimeoutException: Read timed out",
                new SocketTimeoutException("Read timed out"));

        final RuntimeException result = NodeCallUtil.handleExceptionsOnNodeCall(
                NODE_NAME, URL, processingException);

        assertThat(result)
                .isInstanceOf(NodeCallException.class)
                .hasCause(processingException)
                .hasMessageContaining("Timed out calling node 'node2'")
                .hasMessageContaining(URL)
                .hasMessageContaining("Read timed out");
        assertThat(((NodeCallException) result).getNodeName())
                .isEqualTo(NODE_NAME);
    }

    @Test
    void testReadTimeout_nestedCause() {
        final ProcessingException processingException = new ProcessingException(
                new RuntimeException(new SocketTimeoutException("Read timed out")));

        final RuntimeException result = NodeCallUtil.handleExceptionsOnNodeCall(
                NODE_NAME, URL, processingException);

        assertThat(result)
                .isInstanceOf(NodeCallException.class)
                .hasMessageContaining("Timed out calling node 'node2'");
    }

    @Test
    void testConnectRefused() {
        final ProcessingException processingException = new ProcessingException(
                new ConnectException("Connection refused"));

        final RuntimeException result = NodeCallUtil.handleExceptionsOnNodeCall(
                NODE_NAME, URL, processingException);

        assertThat(result)
                .isInstanceOf(NodeCallException.class)
                .hasMessageContaining("Unable to connect to node 'node2'");
    }

    @Test
    void testInterruptedNotReportedAsTimeout() {
        // Thrown when the calling thread is interrupted, e.g. the task was stopped
        final ProcessingException processingException = new ProcessingException(
                new InterruptedIOException("Interrupted"));

        final RuntimeException result = NodeCallUtil.handleExceptionsOnNodeCall(
                NODE_NAME, URL, processingException);

        assertThat(result)
                .isNotInstanceOf(NodeCallException.class)
                .hasCause(processingException);
    }

    @Test
    void testAbortedNotReportedAsTimeout() {
        // Thrown by the HTTP client when a call is cancelled
        final ProcessingException processingException = new ProcessingException(
                new RequestFailedException("Request aborted"));

        final RuntimeException result = NodeCallUtil.handleExceptionsOnNodeCall(
                NODE_NAME, URL, processingException);

        assertThat(result)
                .isNotInstanceOf(NodeCallException.class)
                .hasCause(processingException);
    }

    @Test
    void testHttpClientConnectTimeout() {
        final ProcessingException processingException = new ProcessingException(
                new ConnectTimeoutException("Connect to node2:8080 failed: connect timed out"));

        final RuntimeException result = NodeCallUtil.handleExceptionsOnNodeCall(
                NODE_NAME, URL, processingException);

        assertThat(result)
                .isInstanceOf(NodeCallException.class)
                .hasMessageContaining("Timed out calling node 'node2'");
    }

    @Test
    void testHttpClientConnectionRequestTimeout() {
        // Checks the class name NodeCallUtil matches against, so a rename in the HTTP client fails here
        final ProcessingException processingException = new ProcessingException(
                new ConnectionRequestTimeoutException("Timeout deadline: 30000 MILLISECONDS"));

        final RuntimeException result = NodeCallUtil.handleExceptionsOnNodeCall(
                NODE_NAME, URL, processingException);

        assertThat(result)
                .isInstanceOf(NodeCallException.class)
                .hasMessageContaining("Timed out calling node 'node2'");
    }

    @Test
    void testOtherProcessingException() {
        final ProcessingException processingException = new ProcessingException(
                new IOException("Something else"));

        final RuntimeException result = NodeCallUtil.handleExceptionsOnNodeCall(
                NODE_NAME, URL, processingException);

        assertThat(result)
                .isNotInstanceOf(NodeCallException.class)
                .hasCause(processingException);
    }

    @Test
    void testWebApplicationExceptionRethrown() {
        final WebApplicationException webApplicationException = new WebApplicationException(500);

        assertThatThrownBy(() -> NodeCallUtil.handleExceptionsOnNodeCall(NODE_NAME, URL, webApplicationException))
                .isSameAs(webApplicationException);
    }
}
