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

package stroom.mcp.impl.tools;

import stroom.ai.impl.tools.ChatPlace;
import stroom.ai.impl.tools.NeedsShowing;
import stroom.ai.impl.tools.ToolCall;
import stroom.ai.impl.tools.ToolCallContext;
import stroom.ai.impl.tools.ToolCaller;
import stroom.ai.impl.tools.ToolSession;
import stroom.ai.impl.tools.UserQuestions;
import stroom.query.api.UserTimeZone;
import stroom.util.json.JsonUtil;
import stroom.util.shared.NullSafe;

import io.modelcontextprotocol.spec.McpSchema.ElicitResult;

import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.Supplier;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/// Calls of the build tools for their tests, as an MCP client makes them.
final class BuildToolCalls {

    private BuildToolCalls() {
        // Static methods only.
    }

    /// @return A call of the tool with the arguments, as JSON.
    static ToolCall call(final String name, final String arguments) {
        return new ToolCall("1", name, arguments);
    }

    /// A call as Stroom's /mcp endpoint makes it: a new random id every call (McpTools), so a tool can never tell
    /// that a call is the same one made again.
    ///
    /// @param name      The tool's name.
    /// @param arguments The arguments, as JSON.
    /// @return The call, with an id of its own.
    static ToolCall mcpCall(final String name, final String arguments) {
        return new ToolCall(UUID.randomUUID().toString(), name, arguments);
    }

    /// @return The context of a call from an MCP client that can't show forms, with no workspace: a call that needs
    /// the user's agreement is refused.
    static ToolCallContext context() {
        return context((Duration) null);
    }

    /// @param timeLimit The call's time limit, or null for none.
    /// @return The context of a call from an MCP client that can't show forms, with no workspace, and the time
    /// limit.
    static ToolCallContext context(final Duration timeLimit) {
        return ToolCallContext.builder(new ToolSession(ToolSession.Kind.MCP, "mcp-session-1",
                        new ToolCaller(ToolCaller.Kind.EXTERNAL_CLIENT, "A test client")))
                .userQuestions(UserQuestions.NONE)
                .timeLimit(timeLimit)
                .build();
    }

    /// @param answer What the user answers every form with (accepting it).
    /// @return The context of a call from an MCP client that shows forms, with no workspace, and the user's
    /// answers.
    static ToolCallContext answering(final Map<String, Object> answer) {
        return user(answer).context();
    }

    /// @param answer What the user answers every form with (accepting it).
    /// @return A user of an MCP client that shows forms, who answers every form so, and keeps what they were shown.
    static FormUser user(final Map<String, Object> answer) {
        return new FormUser(new ElicitResult(ElicitResult.Action.ACCEPT, answer));
    }

    /// @return A user of an MCP client that shows forms, who declines every form.
    static FormUser declining() {
        return new FormUser(new ElicitResult(ElicitResult.Action.DECLINE, null));
    }

    /// @return A user of an MCP client that shows forms, who closes every form unanswered (or lets it run out).
    static FormUser cancelling() {
        return new FormUser(new ElicitResult(ElicitResult.Action.CANCEL, null));
    }

    /// @return A result's JSON text, read.
    @SuppressWarnings("unchecked")
    static Map<String, Object> json(final String text) {
        return JsonUtil.readValue(text, Map.class);
    }


    // --------------------------------------------------------------------------------


    /// A user of an MCP client that shows forms: answers every form the same, and keeps the forms' messages.
    static final class FormUser implements UserQuestions {

        // A label whose first word is a plain word FormText capitalised: a capital, then lower case letters only.
        private static final Pattern FIRST_WORD_CAPITALISED = Pattern.compile("[A-Z][a-z]*(?=[ :'\"’]|$)");
        // The heading of the promotion's layout, a section the form's details aren't read from.
        private static final String LAYOUT_SECTION = "Where the build's documents";
        // A detail's section heading, under the layout or table it is shown with.
        private static final Pattern SECTION = Pattern.compile("^#### (.+)$");

        private final ElicitResult answer;
        private final List<String> shown = new ArrayList<>();
        private final List<String> callIds = new ArrayList<>();
        // The detail shown first before each form (over /mcp, a needs_showing table), or null, in order.
        private final List<String> details = new ArrayList<>();
        // The detail shown first and not yet followed by its form, or null.
        private String shownFirst;
        private final List<Map<String, Object>> schemas = new ArrayList<>();
        // What Stroom AI's chat shows, in order: each table as `table: <Markdown>`, each form as `form: <message>`.
        private final List<String> chat = new ArrayList<>();
        // Whether tables can be shown in the chat, as in Stroom AI's chat while the user watches it.
        private boolean showsTables;
        // The answer to whether an agreed index template is committed, where this user's own is none of its options.
        private String commitAnswer = TemplateReviews.NOT_YET;
        // The answer to whether to read the cluster again for a template it didn't show.
        private String checkAgainAnswer = TemplateReviews.CHECK_AGAIN;

        private FormUser(final ElicitResult answer) {
            this.answer = answer;
        }

        /// Shows tables in the chat right above the forms, as Stroom AI's chat does ([UserQuestions#show]).
        ///
        /// @return This user.
        FormUser showingTables() {
            showsTables = true;
            return this;
        }

        /// @return What the chat showed, in order: each table as `table: <Markdown>`, each form as
        /// `form: <message>`.
        List<String> chat() {
            return chat;
        }

        /// @return The context of a call in a Stroom AI chat, with no workspace, whose forms this user answers.
        ToolCallContext chatContext() {
            return ToolCallContext.builder(ToolSession.chat(1))
                    .userQuestions(this)
                    .build();
        }

        /// @param talk The chat's conversation, as the call reads it.
        /// @return The context of a call in a Stroom AI chat, with no workspace, whose forms this user answers, that
        /// knows where the chat stands.
        ToolCallContext chatContext(final ChatPlace talk) {
            return ToolCallContext.builder(ToolSession.chat(1))
                    .userQuestions(this)
                    .chatPlace(talk)
                    .build();
        }

        /// @return The context of a call from an MCP client, with no workspace, whose forms this user answers.
        ToolCallContext context() {
            return context((Duration) null);
        }

        /// @param timeLimit The call's time limit, or null for none.
        /// @return The context of a call from an MCP client, with no workspace, whose forms this user answers, and
        /// the time limit.
        ToolCallContext context(final Duration timeLimit) {
            return ToolCallContext.builder(new ToolSession(ToolSession.Kind.MCP, "mcp-session-1",
                            new ToolCaller(ToolCaller.Kind.EXTERNAL_CLIENT, "A test client")))
                    .userQuestions(this)
                    .timeLimit(timeLimit)
                    .build();
        }

        /// @param preference Gives the user's Stroom time zone preference.
        /// @return The context of a call from an MCP client, with no workspace, whose forms this user answers, for
        /// a user with the time zone preference.
        ToolCallContext context(final Supplier<UserTimeZone> preference) {
            return ToolCallContext.builder(new ToolSession(ToolSession.Kind.MCP, "mcp-session-1",
                            new ToolCaller(ToolCaller.Kind.EXTERNAL_CLIENT, "A test client")))
                    .userQuestions(this)
                    .preferredTimeZone(preference)
                    .build();
        }

        /// Keeps a detail shown first, before the form that follows on the call made again ([ShownFirst]), as the
        /// agent shows it to the user in the chat.
        ///
        /// @param table The detail.
        void shownFirst(final String table) {
            shownFirst = table;
            chat.add("table: " + table);
        }

        @Override
        public void showingFirst(final NeedsShowing showing) {
            shownFirst(String.valueOf(showing.result().get("table")));
        }

        /// @return What the user saw of each form shown, in order: the detail shown first right before it (a form's
        /// detail is always shown first, over /mcp as a `needs_showing` table),
        /// then a blank line, then the form's message; the message alone where nothing was shown first.
        List<String> seen() {
            final List<String> seen = new ArrayList<>();
            for (int i = 0; i < shown.size(); i++) {
                seen.add(details.get(i) == null
                        ? shown.get(i)
                        : details.get(i) + "\n\n" + shown.get(i));
            }
            return seen;
        }

        /// @return The message of each form shown, in order, without the detail shown first ([#seen]).
        List<String> shown() {
            return shown;
        }

        /// @return The schema of each form shown (its fields), in order.
        List<Map<String, Object>> schemas() {
            return schemas;
        }

        /// Each form shown, as a map of its `status` (`needs_confirmation` or `needs_approval`, as the form's id
        /// says), its `summary` (the form's message, without its line saying the details are above) and its
        /// `details` (the labelled lines of the detail shown first, labels without their bold).
        ///
        /// @return The forms shown, in order.
        List<Map<String, Object>> forms() {
            final List<Map<String, Object>> forms = new ArrayList<>();
            for (int i = 0; i < shown.size(); i++) {
                final String message = shown.get(i);
                final String key = callIds.get(i).substring(callIds.get(i).indexOf(UserQuestions.FORM_SEPARATOR)
                                                            + UserQuestions.FORM_SEPARATOR.length());
                final Map<String, Object> details = labelled(this.details.get(i));
                final Map<String, Object> form = new LinkedHashMap<>();
                form.put("status", "needs_" + key.substring(0, key.indexOf('-')));
                form.put("summary", summary(message, this.details.get(i)));
                form.put("details", details);
                forms.add(form);
            }
            return forms;
        }

        // The labelled lines of a detail shown first, outside any code block: `- **Label:** value`, or `- **Label:**`
        // with its values listed under it (`  - value`), given joined by ", " as a value inline is.
        private static Map<String, Object> labelled(final String detail) {
            final Map<String, Object> details = new LinkedHashMap<>();
            boolean inFence = false;
            String listing = null;
            boolean sectioned = false;
            boolean inLayout = false;
            final List<String> listed = new ArrayList<>();
            for (final String line : NullSafe.string(detail).lines().toList()) {
                if (line.strip().startsWith("```")) {
                    inFence = !inFence;
                    continue;
                }
                if (inFence) {
                    continue;
                }
                // A section of its own (`#### Label`), its values listed under it (`- value`).
                final Matcher section = SECTION.matcher(line);
                if (section.matches() && section.group(1).startsWith(LAYOUT_SECTION)) {
                    // The layout, a nested list of folders, is no detail of the form: as a code block was.
                    if (listing != null) {
                        details.put(listing, String.join(", ", listed));
                        listed.clear();
                    }
                    listing = null;
                    sectioned = false;
                    inLayout = true;
                    continue;
                }
                if (inLayout && !section.matches()) {
                    continue;
                }
                inLayout = false;
                if (section.matches()) {
                    if (listing != null) {
                        details.put(listing, String.join(", ", listed));
                        listed.clear();
                    }
                    listing = Character.toLowerCase(section.group(1).charAt(0)) + section.group(1).substring(1);
                    sectioned = true;
                    continue;
                }
                if (sectioned && line.isBlank()) {
                    continue;
                }
                if (sectioned && line.startsWith("- ")) {
                    final String item = line.substring(2).replaceFirst("^\\*\\*([^*]+):\\*\\*", "$1:");
                    listed.add(FIRST_WORD_CAPITALISED.matcher(item).lookingAt()
                            ? asGiven(item)
                            : item);
                    continue;
                }
                sectioned = false;
                if (listing != null && line.startsWith("  - ")) {
                    final String item = line.substring(4).replaceFirst("^\\*\\*([^*]+):\\*\\*", "$1:");
                    listed.add(FIRST_WORD_CAPITALISED.matcher(item).lookingAt()
                            ? asGiven(item)
                            : item);
                    continue;
                }
                if (listing != null) {
                    details.put(listing, String.join(", ", listed));
                    listing = null;
                    listed.clear();
                }
                if (!line.startsWith("- ") || !line.contains(":")) {
                    continue;
                }
                final String plain = line.substring(2).replaceFirst("^\\*\\*([^*]+):\\*\\*", "$1:");
                if (plain.endsWith(":")) {
                    listing = asGiven(plain.substring(0, plain.length() - 1));
                } else if (plain.contains(": ")) {
                    details.put(asGiven(plain.substring(0, plain.indexOf(": "))),
                            plain.substring(plain.indexOf(": ") + 2));
                }
            }
            if (listing != null) {
                details.put(listing, String.join(", ", listed));
            }
            return details;
        }

        // A form's summary: its message's one line, then the summary's other lines, shown first above the details'
        // list ([Consent#chatDetails]).
        private static String summary(final String message, final String detail) {
            if (!message.endsWith("\n" + Consent.DETAILS_ABOVE)) {
                return message;
            }
            final List<String> lines = new ArrayList<>(List.of(message.substring(0, message.length()
                                                                                    - Consent.DETAILS_ABOVE.length()
                                                                                    - 1)));
            // What a code block shows above the details (a layout, a template) is no part of the summary.
            final String shown = NullSafe.string(detail);
            final int fenced = shown.lastIndexOf("```");
            shown.substring(fenced < 0
                            ? 0
                            : fenced + 3).lines()
                    .takeWhile(line -> !line.startsWith("- ") && !SECTION.matcher(line).matches())
                    // The heading naming what the detail is for is no part of the summary.
                    .filter(line -> !line.isBlank() && !line.startsWith("#"))
                    .forEach(lines::add);
            // A heading cut short in the form is given whole first in the detail.
            final String heading = lines.getFirst();
            if (lines.size() > 1 && heading.endsWith("…")
                && lines.get(1).startsWith(heading.substring(0, heading.length() - 1))) {
                lines.removeFirst();
            }
            return String.join("\n", lines);
        }

        // A label as the tool gave it: the chat's detail starts each label's first plain word with a capital
        // ([FormText#forChat]); the tools give them in lower case.
        private static String asGiven(final String label) {
            return FIRST_WORD_CAPITALISED.matcher(label).lookingAt()
                    ? Character.toLowerCase(label.charAt(0)) + label.substring(1)
                    : label;
        }

        @Override
        public boolean canAsk() {
            return true;
        }

        @Override
        public boolean canShow() {
            return showsTables;
        }

        @Override
        public boolean show(final String toolName, final String callId, final String key, final String markdown) {
            if (!showsTables) {
                return false;
            }
            chat.add("table: " + markdown);
            return true;
        }

        @Override
        public ElicitResult ask(final String toolName,
                                final String callId,
                                final String intro,
                                final Map<String, Object> form) {
            shown.add(intro);
            details.add(shownFirst);
            shownFirst = null;
            chat.add("form: " + intro);
            callIds.add(callId);
            schemas.add(form);
            if (checkAgainQuestion(form) && !choosesFrom(form)) {
                return new ElicitResult(ElicitResult.Action.ACCEPT, Map.of("choice", checkAgainAnswer));
            }
            return commitQuestion(form) && !choosesFrom(form)
                    ? new ElicitResult(ElicitResult.Action.ACCEPT, Map.of("choice", commitAnswer))
                    : answer;
        }

        /// Answers the question whether to read the cluster again for a template it didn't show
        /// ([TemplateReviews#CHECK_AGAIN] or [TemplateReviews#NOT_YET]) with the answer given (by default
        /// [TemplateReviews#CHECK_AGAIN]).
        ///
        /// @param checkAgainAnswer The answer.
        /// @return This user.
        FormUser checkingAgain(final String checkAgainAnswer) {
            this.checkAgainAnswer = checkAgainAnswer;
            return this;
        }

        /// Answers the question whether an agreed index template is committed ([TemplateReviews#COMMITTED] or
        /// [TemplateReviews#NOT_YET]) with the answer given, where this user's own answer is none of its options
        /// (by default [TemplateReviews#NOT_YET]).
        ///
        /// @param commitAnswer The answer.
        /// @return This user.
        FormUser committing(final String commitAnswer) {
            this.commitAnswer = commitAnswer;
            return this;
        }

        // Whether a form asks whether an agreed index template is committed.
        private static boolean checkAgainQuestion(final Map<String, Object> form) {
            return String.valueOf(form.get("properties")).contains(TemplateReviews.CHECK_AGAIN);
        }

        private static boolean commitQuestion(final Map<String, Object> form) {
            return String.valueOf(form.get("properties")).contains(TemplateReviews.COMMITTED);
        }

        // Whether this user's answer chooses one of the form's options.
        private boolean choosesFrom(final Map<String, Object> form) {
            final Object chosen = answer.content() == null
                    ? null
                    : answer.content().get("choice");
            return chosen != null && String.valueOf(form.get("properties")).contains(String.valueOf(chosen));
        }
    }
}
