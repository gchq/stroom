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

package stroom.ai.impl;

import stroom.ai.shared.AiChartMarkers;
import stroom.ai.shared.AiChatMessage;
import stroom.ai.shared.AiDownloadMarkers;
import stroom.ai.shared.AiMessageType;
import stroom.util.json.JsonUtil;
import stroom.util.shared.NullSafe;

import java.util.HashMap;
import java.util.List;
import java.util.Map;

/// Writes a chat's reasoning and tool activity as markdown, for downloading the chat's history.
public final class AiActivityExport {

    private static final String FENCE = "~~~~~~~~";

    private AiActivityExport() {
        // Static only.
    }

    /// @param type A message type.
    /// @return True if it is reasoning or tool activity.
    static boolean isActivity(final AiMessageType type) {
        return type == AiMessageType.THINKING
               || type == AiMessageType.TOOL_CALL
               || type == AiMessageType.TOOL_RESULT
               || type == AiMessageType.MEMORY_UPDATE;
    }

    /// @param msg A THINKING, TOOL_CALL, TOOL_RESULT or MEMORY_UPDATE message.
    /// @return The message as markdown.
    static String body(final AiChatMessage msg) {
        final String text = NullSafe.string(msg.getMessage());
        return switch (msg.getMessageType()) {
            case THINKING -> thinkingText(text);
            case TOOL_CALL -> {
                final ToolCallRecord call = read(text, ToolCallRecord.class);
                yield call == null
                        ? fenced(text)
                        : "`" + call.tool() + "`\n\n" + fenced(NullSafe.string(call.arguments()));
            }
            case TOOL_RESULT -> {
                final ToolResultRecord result = read(text, ToolResultRecord.class);
                if (result == null) {
                    yield fenced(text);
                }
                final String note = result.path() != null
                        ? "The full result was saved to `" + result.path() + "`.\n\n"
                        : "";
                yield "`" + result.tool() + "`" + (result.error()
                        ? " (failed)"
                        : "") + "\n\n" + note + fenced(NullSafe.string(result.text()));
            }
            default -> fenced(text);
        };
    }

    /// @param json A THINKING message: JSON (see [ThinkingRecord]), or plain text in older messages.
    /// @return The reasoning text.
    static String thinkingText(final String json) {
        if (json != null && json.startsWith("{")) {
            final ThinkingRecord thinking = read(json, ThinkingRecord.class);
            if (thinking != null && thinking.text() != null) {
                return thinking.text();
            }
        }
        return NullSafe.string(json);
    }

    /// @param messages A chat's messages.
    /// @return The charts its tool results keep for the chat to draw at their markers, by id.
    public static Map<String, String> charts(final List<AiChatMessage> messages) {
        final Map<String, String> charts = new HashMap<>();
        for (final AiChatMessage msg : NullSafe.list(messages)) {
            if (msg.getMessageType() == AiMessageType.TOOL_RESULT
                && NullSafe.string(msg.getMessage()).contains("\"charts\"")) {
                final ToolResultRecord result = read(msg.getMessage(), ToolResultRecord.class);
                if (result != null && result.charts() != null) {
                    charts.putAll(result.charts());
                }
            }
        }
        return charts;
    }

    /// @param answer An answer's Markdown, as stored.
    /// @param charts The chat's charts ([#charts]).
    /// @return The answer as it is downloaded: each chart marker in it as its chart's Mermaid block, as the chat
    /// draws it, or a note where its chart isn't known ([AiChartMarkers#expand]).
    static String answer(final String answer, final Map<String, String> charts) {
        return AiChartMarkers.expand(NullSafe.string(answer), charts::get);
    }

    /// As [#answer(String, Map)], with each offer of files for download in it as a plain list of the files' names
    /// ([AiDownloadMarkers#asList]), or a note where its offer isn't known.
    ///
    /// @param answer    An answer's Markdown, as stored.
    /// @param charts    The chat's charts ([#charts]).
    /// @param downloads The names of the files of each offer made in the chat, by the offer's id
    ///                  ([stroom.ai.impl.downloads.DownloadOffers#namesById]).
    /// @return The answer as it is downloaded.
    static String answer(final String answer,
                         final Map<String, String> charts,
                         final Map<String, List<String>> downloads) {
        return AiDownloadMarkers.replace(answer(answer, charts), id -> AiDownloadMarkers.asList(downloads.get(id)));
    }

    // A long fence, so text holding a shorter one can't end the block early.
    private static String fenced(final String text) {
        return FENCE + "\n" + text.replace(FENCE, "~~~~~~~ ~") + "\n" + FENCE;
    }

    private static <T> T read(final String json, final Class<T> type) {
        try {
            return JsonUtil.readValue(json, type);
        } catch (final RuntimeException e) {
            return null;
        }
    }
}
