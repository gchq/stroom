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

package stroom.mcp.impl;

import stroom.ai.impl.tools.ModelSideCalls;
import stroom.ai.impl.workspace.ToolDeadline;
import stroom.util.logging.LambdaLogger;
import stroom.util.logging.LambdaLoggerFactory;
import stroom.util.shared.NullSafe;

import io.modelcontextprotocol.server.McpAsyncServerExchange;
import io.modelcontextprotocol.spec.McpSchema.CreateMessageRequest;
import io.modelcontextprotocol.spec.McpSchema.CreateMessageResult;
import io.modelcontextprotocol.spec.McpSchema.Role;
import io.modelcontextprotocol.spec.McpSchema.SamplingMessage;
import io.modelcontextprotocol.spec.McpSchema.TextContent;

import java.time.Duration;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.CancellationException;

/// A tool's side calls over `/mcp` ([ModelSideCalls]): to the client's model by MCP sampling
/// (`sampling/createMessage`), where the client said it can (approved there, as its user and settings say). Stroom
/// has no model of its own on `/mcp`, so a client that can't sample has none ([#available()] false), and the
/// tool says what it left undone.
///
/// The client may ask its user to approve each request, so the wait doesn't count against the call's time limit
/// ([ToolDeadline#paused]), and is as long as a form's. An answer cut off at its most tokens is asked once more with
/// twice the room, and is a [SideCallException] if cut off again; one cut off with no cap of its own is one at once.
final class McpSampling implements ModelSideCalls {

    private static final LambdaLogger LOGGER = LambdaLoggerFactory.getLogger(McpSampling.class);

    private final McpSession session;
    private final McpAsyncServerExchange exchange;
    private final Duration timeout;

    /// @param session  The session.
    /// @param exchange The request the calls are made in.
    /// @param timeout  The longest a call waits for the client's answer.
    McpSampling(final McpSession session, final McpAsyncServerExchange exchange, final Duration timeout) {
        this.session = Objects.requireNonNull(session, "session");
        this.exchange = Objects.requireNonNull(exchange, "exchange");
        this.timeout = Objects.requireNonNull(timeout, "timeout");
    }

    /// The side calls of a call: the client's model by sampling, or, where the client doesn't offer it, a test's
    /// stand-in for a client that does.
    ///
    /// @param sampling The client's, by sampling.
    /// @param standIn  A test's model, or null (always, outside tests: Stroom has no model of its own on `/mcp`).
    /// @return The side calls to give the call.
    static ModelSideCalls withStandIn(final McpSampling sampling, final ModelSideCalls standIn) {
        return standIn != null && !sampling.available()
                ? standIn
                : sampling;
    }

    @Override
    public boolean available() {
        return session.canSample();
    }

    @Override
    public String via() {
        return session.canSample()
                ? "the client's model, by MCP sampling (" + session.clientName() + ")"
                : session.clientName() + " doesn't offer MCP sampling, and Stroom has no model on /mcp";
    }

    @Override
    public Answer ask(final Question question) {
        if (!session.canSample()) {
            throw new SideCallException(via());
        }
        CreateMessageResult result = sampled(question);
        if (cutOff(result) && question.maxTokens() <= 0) {
            // No cap to raise, so it can't be asked with more room; a cut-off answer would read as a whole one.
            LOGGER.warn(() -> "Side call to " + via() + " cut off with no cap of its own: its answer is not used");
            throw new SideCallException("the client's model's answer was cut off");
        }
        if (cutOff(result)) {
            // A reasoning model's hidden reasoning counts against the answer's tokens: asked once more with twice
            // the room, rather than the cut-off answer reading as none.
            final Question again = question.withTwiceTheRoom();
            result = sampled(again);
            if (cutOff(result)) {
                LOGGER.warn(() -> "Side call to " + via() + " cut off at " + again.maxTokens()
                                  + " tokens twice: its answer is not used");
                throw new SideCallException("the client's model's answer was cut off at " + again.maxTokens()
                                            + " tokens");
            }
        }
        if (result == null || !(result.content() instanceof final TextContent text)
            || NullSafe.isBlankString(text.text())) {
            throw new SideCallException("the client's model gave no text");
        }
        return new Answer(text.text().strip(), 0, 0);
    }

    // The client's answer to the question.
    private CreateMessageResult sampled(final Question question) {
        final CreateMessageRequest request = CreateMessageRequest.builder()
                .messages(List.of(new SamplingMessage(Role.USER, new TextContent(question.user()))))
                .systemPrompt(question.system())
                .maxTokens(question.maxTokens())
                .build();
        final CreateMessageResult result;
        try {
            result = ToolDeadline.paused(() -> exchange.createMessage(request).block(timeout));
        } catch (final RuntimeException e) {
            if (Thread.currentThread().isInterrupted()) {
                throw new CancellationException("The call was cancelled while the client's model answered.");
            }
            throw new SideCallException("the client's model didn't answer: " + NullSafe.nonBlankStringElse(
                    e.getMessage(), e.getClass().getSimpleName()), e);
        }
        return result;
    }

    // True if the answer stopped at its most tokens.
    private static boolean cutOff(final CreateMessageResult result) {
        return result != null && result.stopReason() == CreateMessageResult.StopReason.MAX_TOKENS;
    }
}
