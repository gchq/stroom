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

package stroom.mcp.impl.e2e;

import stroom.util.json.JsonUtil;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;

import java.io.IOException;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Function;

/// A rerank model, as a Jina-compatible rerank server (`POST <base>/rerank`) running in-process on a random port,
/// so that a semantic search's hits are scored through Stroom's real scoring model client and HTTP client. Each
/// document's score is the function's, so the order the scores give is known; every document asked for is
/// recorded.
final class FakeRerankServer implements AutoCloseable {

    private final HttpServer server;
    private final Function<String, Double> scores;
    private final List<String> documents = Collections.synchronizedList(new ArrayList<>());

    private FakeRerankServer(final Function<String, Double> scores) throws IOException {
        this.scores = scores;
        server = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
        server.createContext("/v1/rerank", this::handle);
        server.start();
    }

    /// @param scores Each document's rerank score.
    /// @return A server, started.
    /// @throws IOException if it can't be started.
    static FakeRerankServer start(final Function<String, Double> scores) throws IOException {
        return new FakeRerankServer(scores);
    }

    /// @return The base URL to give the model client.
    String baseUrl() {
        return "http://127.0.0.1:" + server.getAddress().getPort() + "/v1/";
    }

    /// @return Every document a score was asked for, in order.
    List<String> documents() {
        synchronized (documents) {
            return List.copyOf(documents);
        }
    }

    @SuppressWarnings("unchecked")
    private void handle(final HttpExchange exchange) throws IOException {
        try (exchange) {
            final String body = new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
            final Map<String, Object> request = JsonUtil.readValue(body, Map.class);
            final List<String> given = ((List<Object>) request.get("documents")).stream()
                    .map(String::valueOf)
                    .toList();
            final List<Map<String, Object>> results = new ArrayList<>();
            for (int i = 0; i < given.size(); i++) {
                documents.add(given.get(i));
                final Map<String, Object> result = new LinkedHashMap<>();
                result.put("index", i);
                result.put("relevance_score", scores.apply(given.get(i)));
                results.add(result);
            }
            final Map<String, Object> reply = new LinkedHashMap<>();
            reply.put("model", String.valueOf(request.get("model")));
            reply.put("results", results);
            reply.put("usage", Map.of("prompt_tokens", given.size(), "total_tokens", given.size()));
            final byte[] bytes = JsonUtil.writeValueAsString(reply, false).getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().add("Content-Type", "application/json");
            exchange.sendResponseHeaders(200, bytes.length);
            try (OutputStream out = exchange.getResponseBody()) {
                out.write(bytes);
            }
        }
    }

    @Override
    public void close() {
        server.stop(0);
    }
}
