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

/// An embedding model, as an OpenAI-compatible embeddings server running in-process on a random port, so that a
/// semantic search goes through Stroom's real model client and HTTP client. Each text's vector is the function's,
/// so the nearest documents are known; every text asked for is recorded.
final class FakeEmbeddingServer implements AutoCloseable {

    private final HttpServer server;
    private final Function<String, List<Double>> vectors;
    private final List<String> texts = Collections.synchronizedList(new ArrayList<>());

    private FakeEmbeddingServer(final Function<String, List<Double>> vectors) throws IOException {
        this.vectors = vectors;
        server = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
        server.createContext("/v1/embeddings", this::handle);
        server.start();
    }

    /// @param vectors Each text's embedding.
    /// @return A server, started.
    /// @throws IOException if it can't be started.
    static FakeEmbeddingServer start(final Function<String, List<Double>> vectors) throws IOException {
        return new FakeEmbeddingServer(vectors);
    }

    /// @return The base URL to give the model client.
    String baseUrl() {
        return "http://127.0.0.1:" + server.getAddress().getPort() + "/v1";
    }

    /// @return Every text an embedding was asked for, in order.
    List<String> texts() {
        synchronized (texts) {
            return List.copyOf(texts);
        }
    }

    @SuppressWarnings("unchecked")
    private void handle(final HttpExchange exchange) throws IOException {
        try (exchange) {
            final String body = new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
            final Map<String, Object> request = JsonUtil.readValue(body, Map.class);
            final Object input = request.get("input");
            final List<String> given = input instanceof final List<?> list
                    ? list.stream().map(String::valueOf).toList()
                    : List.of(String.valueOf(input));
            final List<Map<String, Object>> data = new ArrayList<>();
            for (int i = 0; i < given.size(); i++) {
                texts.add(given.get(i));
                final Map<String, Object> embedding = new LinkedHashMap<>();
                embedding.put("object", "embedding");
                embedding.put("index", i);
                embedding.put("embedding", vectors.apply(given.get(i)));
                data.add(embedding);
            }
            final Map<String, Object> reply = new LinkedHashMap<>();
            reply.put("object", "list");
            reply.put("data", data);
            reply.put("model", String.valueOf(request.get("model")));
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
