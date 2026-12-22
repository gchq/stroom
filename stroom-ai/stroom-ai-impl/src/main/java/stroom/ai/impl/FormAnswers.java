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

import stroom.ai.impl.ElicitationRecord.Status;
import stroom.ai.impl.tools.UserQuestions;
import stroom.ai.shared.AiChatMessage;
import stroom.ai.shared.AiMessageType;
import stroom.util.json.JsonUtil;
import stroom.util.shared.NullSafe;

import dev.langchain4j.agent.tool.ToolExecutionRequest;
import dev.langchain4j.data.message.AiMessage;
import dev.langchain4j.data.message.ChatMessage;
import dev.langchain4j.data.message.UserMessage;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.function.Supplier;
import java.util.stream.Collectors;

/// The user's answers in the forms the tool calls of the question being answered asked them to fill in (any tool's
/// form, read from its stored ELICITATION message), one line a form: the form's title, the tool, and each question's
/// title with the answer, e.g.
/// `Source type group (record_source_types): Source types to put in the group = ExchangeOnline, MicrosoftTeams; What
/// is the group called? = Messaging`.
///
/// A tool's form's answer is otherwise only in that tool's result, which is shortened and summarised as any result is,
/// and the agent can then take the user's choice for its own proposal and ask again. The lines are kept word for word
/// where a result is removed to save space (its placeholder), where earlier steps are put briefly in a note, and in a
/// summary of earlier steps, apart from the results kept for reference (not within
/// [ReferenceResults#KEPT_MAX_CHARS]). Nothing is stored for them: the chat's forms are the one record.
public final class FormAnswers {

    /// No answers.
    static final FormAnswers NONE = new FormAnswers(Map::of);
    /// The most characters of an answer's value kept in its line: the start is kept, saying how long it was.
    public static final int VALUE_MAX_CHARS = 1_000;
    /// Heads the answers a summary of earlier steps keeps, after the summary.
    static final String SUMMARY_INTRO = "[The user's answers in the forms of those steps, kept word for word. They "
                                        + "are what the user chose: don't ask them again, and don't take them for "
                                        + "your own proposals. Only what the user has said in the chat since "
                                        + "changes them.]";
    /// Heads the answers kept in the placeholder of a removed result.
    static final String RESULT_INTRO = "[The user's answers in this call's forms, kept word for word:]";
    /// Starts each answer kept in a note of earlier steps put briefly.
    static final String COLLAPSED_START = "- The user answered a form: ";
    /// Heads the answers given with the steps to summarise.
    static final String SUMMARY_INPUT_INTRO = "The user's answers in forms (kept word for word beside the summary, "
                                              + "so they need not be repeated, but never contradict them):";
    private static final String LINE_START = "- ";
    private static final int TITLE_MAX_CHARS = 160;
    private static final String CUT_NOTE = "… [cut at %,d of %,d characters: read_turn shows the whole answer]";

    private final Supplier<Map<String, List<String>>> source;
    private Map<String, List<String>> linesByCall;

    private FormAnswers(final Supplier<Map<String, List<String>>> source) {
        this.source = source;
    }

    /// @param messages The chat's messages, or some of them, oldest first: the questions (USER_MESSAGE), forms
    ///                 (ELICITATION) and, for a form with no call id (an MCP server's), the tool calls (TOOL_CALL).
    /// @return The answers in the forms of the latest question's turn.
    static FormAnswers of(final List<AiChatMessage> messages) {
        return new FormAnswers(() -> linesByCall(messages));
    }

    /// @param messages Gives the messages, as [#of] takes them, when an answer is first looked for.
    /// @return The answers, read only when first needed.
    static FormAnswers lazy(final Supplier<List<AiChatMessage>> messages) {
        return new FormAnswers(() -> linesByCall(messages.get()));
    }

    /// @param callId A tool call's id.
    /// @return The lines of the forms the call asked that the user answered or declined, in the order asked.
    List<String> forCall(final String callId) {
        if (linesByCall == null) {
            linesByCall = source.get();
        }
        return callId == null
                ? List.of()
                : linesByCall.getOrDefault(callId, List.of());
    }

    /// @param messages Forms, as [#of] takes them.
    /// @return True if a form of the latest question's turn was answered with no call id, so the tool calls are
    /// needed to tell which call asked it.
    static boolean needsCalls(final List<AiChatMessage> messages) {
        boolean needs = false;
        for (final AiChatMessage message : sorted(messages)) {
            if (message.getMessageType() == AiMessageType.USER_MESSAGE) {
                needs = false;
            } else if (message.getMessageType() == AiMessageType.ELICITATION) {
                needs |= McpElicitations.read(message)
                        .filter(form -> form.callId() == null && isKept(form))
                        .isPresent();
            }
        }
        return needs;
    }

    /// @param form          A form.
    /// @param valueMaxChars The most characters of each answer's value to give.
    /// @return The form's line: its title, the tool that asked, and each question's title with the answer, or that
    /// the user declined it.
    public static String line(final ElicitationRecord form, final int valueMaxChars) {
        final String start = title(form) + " (" + NullSafe.nonBlankStringElse(form.tool(),
                NullSafe.nonBlankStringElse(form.server(), "a tool")) + "): ";
        if (form.status() == Status.DECLINED) {
            return start + "declined";
        }
        final Map<String, Object> answer = NullSafe.map(form.content());
        final Map<String, Object> fields = asMap(NullSafe.map(form.schema()).get("properties"));
        final List<String> answers = new ArrayList<>();
        final Set<String> named = new LinkedHashSet<>(fields.keySet());
        named.addAll(answer.keySet());
        for (final String name : named) {
            if (answer.get(name) != null) {
                final Map<String, Object> field = asMap(fields.get(name));
                answers.add(fieldTitle(name, field) + " = " + capped(answerText(field, answer.get(name)),
                        valueMaxChars));
            }
        }
        return start + (answers.isEmpty()
                ? "sent with nothing filled in"
                : String.join("; ", answers));
    }

    /// @param form A form.
    /// @return The form's line, each value cut to [#VALUE_MAX_CHARS].
    static String line(final ElicitationRecord form) {
        return line(form, VALUE_MAX_CHARS);
    }

    /// @param form A form.
    /// @return True if its answer is kept: the user answered it, or declined it.
    public static boolean isKept(final ElicitationRecord form) {
        return form.status() == Status.ACCEPTED || form.status() == Status.DECLINED;
    }

    /// @param lines The lines of a removed result's call.
    /// @return What its placeholder ends with to keep them, or an empty string if there are none.
    static String forResult(final List<String> lines) {
        return lines.isEmpty()
                ? ""
                : "\n" + RESULT_INTRO + "\n" + LINE_START + String.join("\n" + LINE_START, lines);
    }

    /// @param lines The lines kept by a summary of earlier steps, as [#before] gives them.
    /// @return What the summary's note holds after the summary to keep them, or an empty string if there are none.
    static String toKeep(final List<String> lines) {
        return lines.isEmpty()
                ? ""
                : "\n\n" + SUMMARY_INTRO + "\n" + LINE_START + String.join("\n" + LINE_START, lines);
    }

    /// @param lines The lines kept by a summary of earlier steps, as [#before] gives them.
    /// @return What the steps to summarise start with to give them, or an empty string if there are none.
    static String forSummaryInput(final List<String> lines) {
        return lines.isEmpty()
                ? ""
                : SUMMARY_INPUT_INTRO + "\n" + LINE_START + String.join("\n" + LINE_START, lines) + "\n\n";
    }

    /// @param conversation The conversation.
    /// @param keptFrom     The index of the first step a summary leaves as it is.
    /// @param answers      The answers in the turn's forms.
    /// @return The lines of the forms answered in the steps before `keptFrom`, in the order asked: those an
    /// earlier summary or note kept, then those of the calls of the steps.
    static List<String> before(final List<ChatMessage> conversation,
                               final int keptFrom,
                               final FormAnswers answers) {
        final Set<String> lines = new LinkedHashSet<>();
        for (int i = 0; i < Math.min(keptFrom, conversation.size()); i++) {
            final ChatMessage message = conversation.get(i);
            if (message instanceof final AiMessage step && step.hasToolExecutionRequests()) {
                step.toolExecutionRequests().stream()
                        .map(ToolExecutionRequest::id)
                        .forEach(id -> lines.addAll(answers.forCall(id)));
            } else if (ConversationShortening.isNote(message, ConversationShortening.TURN_SUMMARY_NOTE)) {
                lines.addAll(keptIn(((UserMessage) message).singleText()));
            } else if (ConversationShortening.isNote(message, ConversationShortening.COLLAPSED_STEPS_NOTE)) {
                lines.addAll(collapsedIn(((UserMessage) message).singleText()));
            }
        }
        return List.copyOf(lines);
    }

    /// @param summaryNote What a summary's note says.
    /// @return Where the answers it keeps start in it, or -1 if it keeps none.
    static int startIn(final String summaryNote) {
        return NullSafe.string(summaryNote).indexOf(SUMMARY_INTRO);
    }

    // The lines a summary's note keeps, in order.
    private static List<String> keptIn(final String summaryNote) {
        final int start = startIn(summaryNote);
        if (start < 0) {
            return List.of();
        }
        final List<String> lines = new ArrayList<>();
        for (final String line : summaryNote.substring(start + SUMMARY_INTRO.length()).split("\n")) {
            if (line.startsWith(LINE_START)) {
                lines.add(line.substring(LINE_START.length()));
            } else if (!line.isBlank()) {
                // The results kept for reference follow.
                break;
            }
        }
        return lines;
    }

    // The lines a note of earlier steps put briefly keeps, in order.
    private static List<String> collapsedIn(final String note) {
        return note.lines()
                .filter(line -> line.startsWith(COLLAPSED_START))
                .map(line -> line.substring(COLLAPSED_START.length()))
                .toList();
    }

    // The lines of the forms of the latest question's turn, by the id of the tool call that asked them.
    private static Map<String, List<String>> linesByCall(final List<AiChatMessage> messages) {
        final Map<String, List<String>> lines = new LinkedHashMap<>();
        // The call a form with no call id (an MCP server's) was asked in: the call made last before it, which waits
        // for the answer.
        String latestCall = null;
        for (final AiChatMessage message : sorted(messages)) {
            if (message.getMessageType() == AiMessageType.USER_MESSAGE) {
                lines.clear();
                latestCall = null;
            } else if (message.getMessageType() == AiMessageType.TOOL_CALL) {
                latestCall = NullSafe.get(readCall(message), ToolCallRecord::callId);
            } else if (message.getMessageType() == AiMessageType.ELICITATION) {
                final ElicitationRecord form = McpElicitations.read(message).orElse(null);
                if (form != null && isKept(form)) {
                    final String callId = form.callId() != null
                            ? UserQuestions.toolCallId(form.callId())
                            : latestCall;
                    if (callId != null) {
                        final List<String> callLines = lines.computeIfAbsent(callId, id -> new ArrayList<>());
                        final String line = line(form);
                        if (!callLines.contains(line)) {
                            callLines.add(line);
                        }
                    }
                }
            }
        }
        return lines;
    }

    private static List<AiChatMessage> sorted(final List<AiChatMessage> messages) {
        return NullSafe.list(messages).stream()
                .filter(Objects::nonNull)
                .sorted(Comparator.comparingInt(AiChatMessage::getId))
                .toList();
    }

    private static ToolCallRecord readCall(final AiChatMessage message) {
        try {
            return JsonUtil.readValue(message.getMessage(), ToolCallRecord.class);
        } catch (final RuntimeException e) {
            return null;
        }
    }

    // The form's title, or else the first line of what it says.
    private static String title(final ElicitationRecord form) {
        if (NullSafe.map(form.schema()).get(UserQuestions.FORM_TITLE) instanceof final String title
            && !title.isBlank()) {
            return ConversationShortening.oneLine(title, TITLE_MAX_CHARS);
        }
        return NullSafe.string(form.message()).lines()
                .filter(NullSafe::isNonBlankString)
                .findFirst()
                .map(line -> ConversationShortening.oneLine(line, TITLE_MAX_CHARS))
                .orElse("Form");
    }

    private static String fieldTitle(final String name, final Map<String, Object> field) {
        return field.get("title") instanceof final String title && !title.isBlank()
                ? ConversationShortening.oneLine(title, TITLE_MAX_CHARS)
                : name;
    }

    // The answer as the user saw it: each option by its title, a yes or no as such.
    private static String answerText(final Map<String, Object> field, final Object value) {
        if (value instanceof final List<?> values) {
            final Map<String, Object> items = asMap(field.get("items"));
            return values.stream()
                    .map(item -> optionTitle(items, item))
                    .collect(Collectors.joining(", "));
        }
        if (value instanceof final Boolean yes) {
            return yes
                    ? "yes"
                    : "no";
        }
        return optionTitle(field, value);
    }

    private static String optionTitle(final Map<String, Object> definition, final Object value) {
        final String text = String.valueOf(value);
        final Object choices = definition.get("oneOf") != null
                ? definition.get("oneOf")
                : definition.get("anyOf");
        if (choices instanceof final List<?> list) {
            for (final Object choice : list) {
                final Map<String, Object> option = asMap(choice);
                if (text.equals(String.valueOf(option.get("const")))
                    && option.get("title") instanceof final String title && !title.isBlank()) {
                    return title.strip();
                }
            }
        }
        return text;
    }

    // The value on one line, cut to the most characters given.
    private static String capped(final String value, final int maxChars) {
        final String text = NullSafe.string(value).replaceAll("\\s+", " ").strip();
        return text.length() <= maxChars
                ? text
                : text.substring(0, maxChars).strip() + CUT_NOTE.formatted(maxChars, text.length());
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> asMap(final Object value) {
        return value instanceof final Map<?, ?> map
                ? (Map<String, Object>) map
                : Map.of();
    }
}
