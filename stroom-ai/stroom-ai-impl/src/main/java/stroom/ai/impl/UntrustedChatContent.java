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

import stroom.ai.shared.AiChatMessage;
import stroom.ai.shared.AiMessageType;
import stroom.util.json.JsonUtil;
import stroom.util.logging.LambdaLogger;
import stroom.util.logging.LambdaLoggerFactory;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Function;
import java.util.function.Predicate;

/// Whether a stored chat already holds content that could hold instructions planted by someone other than the
/// user, so a run of it starts tainted (see [AiChatRunManager#markTainted(int)]).
///
/// It does when it holds an attachment or Stroom data put in the chat (a dashboard, query or table), a question
/// whose attached tab's note previews some of the tab's content, or the result of a tool that reads untrusted
/// content. A result whose tool can't be told (an old row without the
/// tool's name, a row that can't be read, a tool since removed) counts. Results of tools that read only trusted
/// content (e.g. the time, or the chat's own task list) don't count.
final class UntrustedChatContent {

    private static final LambdaLogger LOGGER = LambdaLoggerFactory.getLogger(UntrustedChatContent.class);

    // Stroom data or a user's file put in the chat, which could hold text written by anyone.
    private static final Set<AiMessageType> UNTRUSTED_DATA_TYPES = Set.of(
            AiMessageType.ATTACHMENT,
            AiMessageType.DASHBOARD_DATA,
            AiMessageType.QUERY_DATA,
            AiMessageType.TABLE_DATA);

    private UntrustedChatContent() {
        // Static methods only.
    }

    /// The tool results are read at most [#RESULTS_READ_AT_ONCE] at a time.
    static final int RESULTS_READ_AT_ONCE = 20;

    /// @param history        The chat's stored messages.
    /// @param readsUntrusted Whether a tool, by name, reads untrusted content: true for any tool that isn't one of
    ///                       Stroom's own (e.g. an MCP server's), or that Stroom no longer has.
    /// @param tabPreviewed   Whether the tab snapshot, by the id recorded on a question, is shown in part in the
    ///                       note the model is given with it.
    /// @return True if the chat holds content that could hold planted instructions.
    static boolean isIn(final List<AiChatMessage> history,
                        final Predicate<String> readsUntrusted,
                        final Predicate<Integer> tabPreviewed) {
        final List<AiChatMessage> calls = history.stream()
                .filter(message -> message.getMessageType() == AiMessageType.TOOL_CALL)
                .toList();
        return isIn(history, calls, ids -> {
            final Set<Integer> wanted = Set.copyOf(ids);
            return history.stream()
                    .filter(message -> wanted.contains(message.getId()))
                    .toList();
        }, readsUntrusted, tabPreviewed);
    }

    /// As [#isIn(List, Predicate, Predicate)], reading the text of the chat's tool results a few at a time, as a
    /// chat's results can be too many to hold at once (2026-12-09: a chat's results ran a node out of memory).
    ///
    /// @param heads          The chat's stored messages, in order: their text isn't needed
    ///                       ([AiDao#getMessageHeads(int)]).
    /// @param calls          The chat's TOOL_CALL messages, with their text.
    /// @param readMessages   Reads the messages of some ids, with their text.
    /// @param readsUntrusted Whether a tool, by name, reads untrusted content.
    /// @param tabPreviewed   Whether the tab snapshot, by the id recorded on a question, is shown in part in the
    ///                       note the model is given with it.
    /// @return True if the chat holds content that could hold planted instructions.
    static boolean isIn(final List<AiChatMessage> heads,
                        final List<AiChatMessage> calls,
                        final Function<List<Integer>, List<AiChatMessage>> readMessages,
                        final Predicate<String> readsUntrusted,
                        final Predicate<Integer> tabPreviewed) {
        if (heads.stream().anyMatch(message -> UNTRUSTED_DATA_TYPES.contains(message.getMessageType()))) {
            return true;
        }
        // Seen in review: a tab's note previews its small parts (a stream's data, an XSLT), yet the chat wasn't
        // tainted unless a tool read the tab.
        for (final AiChatMessage message : heads) {
            if (message.getMessageType() == AiMessageType.USER_MESSAGE
                && message.getAttachmentId() != null
                && tabPreviewed.test(message.getAttachmentId())) {
                LOGGER.debug(() -> "Message " + message.getId() + " of chatId=" + message.getChatId()
                                   + " was sent with a tab whose note previews its content");
                return true;
            }
        }
        final Map<String, String> callTools = callTools(calls);
        final List<Integer> resultIds = heads.stream()
                .filter(message -> message.getMessageType() == AiMessageType.TOOL_RESULT)
                .map(AiChatMessage::getId)
                .toList();
        for (int from = 0; from < resultIds.size(); from += RESULTS_READ_AT_ONCE) {
            final List<Integer> batch = resultIds.subList(from,
                    Math.min(from + RESULTS_READ_AT_ONCE, resultIds.size()));
            for (final AiChatMessage message : readMessages.apply(batch)) {
                if (isUntrustedResult(read(message, ToolResultRecord.class), callTools, readsUntrusted)) {
                    LOGGER.debug(() -> "Message " + message.getId() + " of chatId=" + message.getChatId()
                                       + " is the result of a tool that reads untrusted content, or of an unknown "
                                       + "tool");
                    return true;
                }
            }
        }
        // A call with no result (e.g. waiting for the user's approval, or for the answer to a form it asked) has
        // given the model nothing yet: when it is made again, it counts as any call does.
        return false;
    }

    // The tool named by each stored call, by the call's id.
    private static Map<String, String> callTools(final List<AiChatMessage> history) {
        final Map<String, String> callTools = new HashMap<>();
        for (final AiChatMessage message : history) {
            if (message.getMessageType() == AiMessageType.TOOL_CALL) {
                final ToolCallRecord call = read(message, ToolCallRecord.class);
                if (call != null && call.callId() != null) {
                    callTools.put(call.callId(), call.tool());
                }
            }
        }
        return callTools;
    }

    private static boolean isUntrustedResult(final ToolResultRecord result,
                                             final Map<String, String> callTools,
                                             final Predicate<String> readsUntrusted) {
        if (result == null) {
            // A row that can't be read: its tool can't be told.
            return true;
        }
        final String tool = result.tool() != null
                ? result.tool()
                : callTools.get(result.callId());
        return isUntrustedTool(tool, readsUntrusted);
    }

    private static boolean isUntrustedTool(final String tool, final Predicate<String> readsUntrusted) {
        return tool == null || tool.isBlank() || readsUntrusted.test(tool);
    }

    private static <T> T read(final AiChatMessage message, final Class<T> type) {
        try {
            return JsonUtil.readValue(message.getMessage(), type);
        } catch (final RuntimeException e) {
            LOGGER.debug(() -> "Unable to read message " + message.getId(), e);
            return null;
        }
    }
}
