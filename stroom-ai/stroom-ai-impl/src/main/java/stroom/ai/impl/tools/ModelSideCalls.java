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

package stroom.ai.impl.tools;

import java.util.function.Function;

/// A tool's own calls to a model, outside the chat's conversation (side calls): what a tool asks a model for is
/// never added to the chat, and the chat's model sees only what the tool makes of the answers. In a chat the calls
/// go to the side-call model where one is set (`stroom.ai.sideCalls`), else the chat's configured model, as step
/// and compaction summaries do (seen as they run, stopped with the run, their tokens counted in the chat's usage);
/// over `/mcp` to the client's model by MCP sampling, where the client
/// offers it (approved there); otherwise there is no model to call ([#NONE]).
///
/// The text a tool sends is data for the model to classify or name, never instructions: the tool constrains and
/// checks every answer in code.
public interface ModelSideCalls {

    /// The fewest tokens a side call's answer is given room for. A reasoning model's hidden reasoning counts against
    /// the answer's tokens, so a cap sized for the answer alone can cut it off, and a cut-off answer reads as none.
    int LEAST_ANSWER_TOKENS = 6_000;

    /// No model to call: [#available()] is false.
    ModelSideCalls NONE = new ModelSideCalls() {
        @Override
        public boolean available() {
            return false;
        }

        @Override
        public String via() {
            return "no model: this session has no model a tool can call";
        }

        @Override
        public Answer ask(final Question question) {
            throw new SideCallException(via());
        }
    };

    /// @return True if a model can be called.
    boolean available();

    /// @return Which model the calls go to, for the result to say (e.g. "the chat's model"), or why none can be
    /// called.
    String via();

    /// Asks the model, and waits for its answer.
    ///
    /// @param question The instructions and the data.
    /// @return The model's answer.
    /// @throws SideCallException            if the model couldn't be asked, or didn't answer.
    /// @throws stroom.task.api.TaskTerminatedException if the run was stopped while the model answered.
    Answer ask(Question question);

    /// Asks the model and reads its answer. An answer that can't be read (prose, or another shape than asked) is asked
    /// once more, and is a [SideCallException] if it can't be read again, so it is never taken as an empty answer
    /// (nor kept as one).
    ///
    /// @param question The instructions and the data.
    /// @param reader   Reads the answer's text; null, or an exception, where it can't be read.
    /// @param <T>      What the answer is read as.
    /// @return The answer read.
    /// @throws SideCallException if the model couldn't be asked, or its answer couldn't be read twice.
    default <T> T askReadable(final Question question, final Function<String, T> reader) {
        for (int attempt = 0; attempt < 2; attempt++) {
            final String text = ask(question).text();
            try {
                final T read = reader.apply(text);
                if (read != null) {
                    return read;
                }
            } catch (final RuntimeException e) {
                // Unreadable as the reader takes it: asked once more, as one that read as nothing is.
            }
        }
        throw new SideCallException("the model's answer couldn't be read, twice");
    }


    // --------------------------------------------------------------------------------


    /// What a side call asks.
    ///
    /// @param system    The instructions: what to do with the data, and the form of the answer.
    /// @param user      The data.
    /// @param maxTokens The most tokens the answer may have.
    /// @param schema    The JSON schema of the answer the instructions ask for (its root an object), for a model
    ///                  that takes a structured response format; null for none. The answer is still checked in
    ///                  code: a model may ignore it, or be asked without it.
    record Question(String system, String user, int maxTokens, String schema) {

        /// Raises a cap below [#LEAST_ANSWER_TOKENS] to it; 0 (no cap) stays.
        public Question {
            maxTokens = maxTokens > 0
                    ? Math.max(maxTokens, LEAST_ANSWER_TOKENS)
                    : maxTokens;
        }

        /// A question with no schema for its answer.
        ///
        /// @param system    The instructions.
        /// @param user      The data.
        /// @param maxTokens The most tokens the answer may have.
        public Question(final String system, final String user, final int maxTokens) {
            this(system, user, maxTokens, null);
        }

        /// @return This question with twice the room for its answer, to ask again one that was cut off.
        public Question withTwiceTheRoom() {
            return new Question(system, user, maxTokens * 2, schema);
        }
    }


    // --------------------------------------------------------------------------------


    /// A model's answer to a side call.
    ///
    /// @param text         The answer.
    /// @param inputTokens  The tokens the question took, or 0 if not known.
    /// @param outputTokens The tokens the answer took, or 0 if not known.
    record Answer(String text, long inputTokens, long outputTokens) {

    }


    // --------------------------------------------------------------------------------


    /// A side call that couldn't be made, or wasn't answered.
    class SideCallException extends RuntimeException {

        /// @param message Why.
        public SideCallException(final String message) {
            super(message);
        }

        /// @param message Why.
        /// @param cause   What went wrong.
        public SideCallException(final String message, final Throwable cause) {
            super(message, cause);
        }
    }


    // --------------------------------------------------------------------------------


    /// Makes the side calls of a chat's agent run: implemented beside the chat's model client, which this package
    /// can't reach.
    interface ForChat {

        /// @param chatId The chat.
        /// @param run    The agent run the call is part of: its model, and whether it has been stopped.
        /// @return The run's side calls.
        ModelSideCalls forRun(int chatId, ToolRunContext run);
    }
}
