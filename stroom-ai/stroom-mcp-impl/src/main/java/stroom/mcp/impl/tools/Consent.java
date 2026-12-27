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

import stroom.ai.impl.AiAuditLog;
import stroom.ai.impl.ElicitationSchema;
import stroom.ai.impl.McpElicitations;
import stroom.ai.impl.tools.AbstractBuiltInTool;
import stroom.ai.impl.tools.FormPlaceholders;
import stroom.ai.impl.tools.FormText;
import stroom.ai.impl.tools.ToolCall;
import stroom.ai.impl.tools.ToolCallContext;
import stroom.ai.impl.tools.ToolRefusal;
import stroom.ai.impl.tools.ToolSession;
import stroom.ai.impl.tools.ToolText;
import stroom.ai.impl.tools.UserQuestions;
import stroom.ai.impl.tools.sample.ToolJson;
import stroom.docref.DocRef;
import stroom.util.logging.LambdaLogger;
import stroom.util.logging.LambdaLoggerFactory;
import stroom.util.logging.LogUtil;
import stroom.util.shared.NullSafe;

import io.modelcontextprotocol.spec.McpSchema.ElicitResult;
import jakarta.inject.Inject;
import jakarta.inject.Provider;
import jakarta.inject.Singleton;

import java.time.Duration;
import java.time.Instant;
import java.util.AbstractList;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.Collections;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.WeakHashMap;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import java.util.stream.Stream;

/// Confirmations (key details) and approvals (risky actions) before a write tool acts, and choices the user makes in a
/// form.
///
/// The user is always asked directly, as a form ([UserQuestions#canAsk()]), so the model never holds the answer: in the
/// chat the run stops while the form waits, and the same call is made again with the answer (so a tool that asks must
/// be safe to re-run up to its question); over `/mcp` the call waits on the client's elicitation. Where the user can't
/// be asked (an MCP client that can't show forms, a chat the user is away from), nothing is done and the tool is
/// refused, saying why (see [FormsRequired]). No pending id is ever handed to the model to pass back once the user
/// agrees: a model holding one could approve its own call.
///
/// What the user settled on in the call's forms ([#edited], [#changes]) is kept for the call, for the tool and for
/// [BuildPlan#withNext] to read.
///
/// Tools build forms that fit what a form may hold ([ElicitationSchema]); one that still can't be shown (too large, or
/// the client couldn't show it) is asked in the chat, and the user's answer said there is taken on the next call, never
/// asked again in a form that can't be shown: [#takesChatAnswer] says when a tool takes it. A form not shown is kept
/// for the session, by the tool and its question, so the next call, whatever its other arguments, knows it.
///
/// A form the user put aside by sending a message in the chat instead of answering it, or answered with words that are
/// none of its answers (a question, say: [#wroteInstead]), is the same from then on for a question or choice: its
/// answer is said in the chat, and the form isn't shown again. The call that finds it put aside tells the agent to
/// reply to the message first ([McpElicitations#sentInsteadText]). A confirmation or approval is never taken from the
/// chat: put aside, it is asked in its form again on a later call.
@Singleton
public class Consent {

    private static final LambdaLogger LOGGER = LambdaLoggerFactory.getLogger(Consent.class);
    /// The whole answers that say yes in any form that takes one typed: [#saysYes] reads them, and the forms that
    /// match an answer whole ([#exactly]) take them as their yes (survey_feed's go-ahead, draft_index_mapping's plan).
    public static final List<String> YES_ANSWERS = List.of("yes", "y", "true", "ok", "okay", "accept", "accepted",
            "agree", "agreed", "confirm", "confirmed", "go ahead", "proceed");
    // How a longer typed answer that says yes starts ([#saysYes]): each a start of one of [#YES_ANSWERS].
    private static final List<String> YES_STARTS = List.of("yes", "ok", "accept", "go ahead", "proceed", "agree",
            "confirm");
    // Words of a typed answer that asks for a change or asks a question, whatever it starts with.
    private static final Pattern ASKS_FOR_MORE = Pattern.compile("(?i)\\b(?:but|except|change|changed|rename|remove|"
                                                                 + "drop|split|merge|instead|however|rather|not|"
                                                                 + "don't|dont|should)\\b|\\?");

    // The start of a typed answer taking what was proposed, as it is ([#acceptsAsProposed]): "as proposed", or a word
    // taking it with only words naming it between, e.g. "Use the timeline roles proposed", "Keep them as they are";
    // never one with other words first, e.g. "Use focus for the switch, the rest as proposed".
    private static final Pattern TAKES_AS_PROPOSED = Pattern.compile("(?i)(?:as (?:proposed|suggested)|(?:use|keep"
                                                                     + "|take|go with)(?:\\s+(?:the|them|these|those"
                                                                     + "|all|every|timeline|roles?))*\\s+(?:as "
                                                                     + "proposed|as suggested|proposed|suggested|as "
                                                                     + "they are|as is))\\b");

    /// The key [#review] gives the free text under.
    public static final String REVIEW_TEXT = "_text";
    /// What [#chooseOrTypeEach] adds to a question's field's key for its text field's, e.g. `a1_typed`.
    public static final String TYPED_SUFFIX = "_typed";
    /// The key on an open question's typed field naming its choice field and the options that show it: `{"field": "a1",
    /// "options": [...]}`. Clients other than Stroom's ignore it.
    public static final String TYPED_FOR = "x-stroom-typed-for";
    /// What [#chooseAndTypeEach] adds to a question's field's key for the choice of what its typed value is for (its
    /// [OpenQuestion#targets]), e.g. `a1_element`: a choice of one, shown with the text field for the question's
    /// other answer (its [#TYPED_FOR] says so).
    public static final String TARGET_SUFFIX = "_element";
    /// The key on an open question's option saying where it comes from: `records`, `header` or `suggested`.
    public static final String SOURCE = "x-stroom-source";
    /// On a text box: what it shows while empty, an example then what it is for ([FormPlaceholders]).
    public static final String PLACEHOLDER = FormPlaceholders.KEY;
    // The placeholder of a box for the user's own answer beside answers suggested.
    /// The last option of a question offering answers to choose, showing the box for the user's own (never a text box
    /// standing alone under the options).
    public static final String ANOTHER_ANSWER = "Another answer";
    /// The key on an open question's option holding its bare value, to show as a chip.
    public static final String VALUE = "x-stroom-value";
    /// The key on an open question's choice field naming the set it belongs to, at least one of whose questions must be
    /// answered other than by [#LEAVE_OUT].
    public static final String AT_LEAST_ONE = "x-stroom-at-least-one";
    /// The key on such a field holding its [#LEAVE_OUT] option's value, so the client can tell it.
    public static final String LEAVE_OUT_KEY = "x-stroom-leave-out";
    /// The option leaving one question of a set out, the same everywhere.
    public static final String LEAVE_OUT = "Leave this out";
    // Characters of one detail's value shown in the chat above its form ([#chatDetails]).
    private static final int CHAT_DETAIL_LIMIT = 600;
    /// The title of an approval's yes or no field.
    public static final String APPROVE = "Approve";
    /// On a form's field to agree: the words of the button that agrees, in Stroom AI's chat.
    static final String AGREE_KEY = "x-stroom-agree";
    /// On a form's field to agree: the words of the button that declines, in Stroom AI's chat.
    static final String DECLINE_KEY = "x-stroom-decline";
    /// The title of a confirmation's yes or no field.
    public static final String CONFIRM = "Confirm";
    /// The description of a field prefilled with a proposed value, e.g. a name.
    public static final String PROPOSAL_STANDS = "Change it if you want; left empty, the proposal stands.";
    /// What a confirmation's form says in Stroom AI's chat where its details are shown right above it.
    public static final String DETAILS_ABOVE = "Details are in the chat above.";
    // What tells a confirmation's details shown in the chat apart from anything else its call shows.
    private static final String DETAILS_KEY = "details";
    // The key part of a request's details joined to a tool's table in the chat, by the call's id.
    private static final String JOINED_IN_CHAT = "joined in chat\n";
    private static final int HEADING_LIMIT = 150;
    /// The most lines of a list a form's message shows ([#firstLines]); the rest are in the chat.
    public static final int LINES_SHOWN = 5;
    // The most characters of a yes/no field's description: the form's message carries the summary.
    private static final int DESCRIPTION_LIMIT = 300;
    // How long a form not shown is kept for the next call to take the user's chat answer.
    private static final Duration UNSHOWN_KEPT = Duration.ofHours(2);
    // The most sessions whose forms not shown are kept.
    private static final int SESSIONS_KEPT = 1_000;
    // What the mark of a form's detail shown first is kept under, before its key (ShownAgain#showFirst).
    private static final String SHOWN_FIRST = "shown first\n";
    // What a form's answer in a call stopped to show a later form's detail is kept under, before its key.
    private static final String ANSWERED = "answered\n";
    // What a question the agent was told to ask in the chat is kept under, after its topic.
    private static final String ASKED_IN_CHAT = "\nasked in the chat";
    // Why a form that fits wasn't shown: the client answered it with an error.
    private static final String CLIENT_COULD_NOT_SHOW = "the client couldn't show it";
    // Why a question's form isn't shown: the user put it aside for a message in the chat, or wrote in it something
    // that is none of its answers, so its answer is said in the chat.
    private static final String PUT_ASIDE = "the user put it aside for the chat";
    // The key of [#pick]'s list.
    private static final String PICKED = "picked";
    // The argument naming a call's build, whose record keeps the marks of its forms' details shown first too.
    private static final String BUILD_ARG = "build";

    private final Provider<AiAuditLog> auditLogProvider;
    // What each call's forms settled, kept while the call's context is.
    private final Map<ToolCallContext, CallState> calls = Collections.synchronizedMap(new WeakHashMap<>());
    // The forms that couldn't be shown, by session, then by tool and question.
    // The oldest session's are dropped past SESSIONS_KEPT.
    private final Map<String, Map<String, Kept>> unshown = Collections.synchronizedMap(new LinkedHashMap<>());
    // Where a call with a build keeps the marks of its forms' details shown first too; null where not injected.
    private Provider<BuildRecords> buildRecordsProvider;

    /// @param auditLogProvider Records each request, grant and refusal.
    @Inject
    public Consent(final Provider<AiAuditLog> auditLogProvider) {
        this.auditLogProvider = auditLogProvider;
    }

    /// The build records (set by injection; none in tests that make the consent themselves): where the mark of a
    /// form's detail shown first over /mcp is kept for a call that names a build, as well as in the MCP session
    /// ([#shownMarks(ToolCall, ToolCallContext, String)]), so the call made again in another MCP session of the same
    /// build asks its form rather than stopping to show the detail again.
    ///
    /// @param buildRecordsProvider The build records.
    @Inject
    void setBuildRecords(final Provider<BuildRecords> buildRecordsProvider) {
        this.buildRecordsProvider = buildRecordsProvider;
    }

    /// Asks the user, in a form, to agree before the tool acts, and returns once they have.
    ///
    /// @param call    The call asking, whose id tells its forms apart in a chat.
    /// @param context The call's context: how to ask the user, and the session.
    /// @param request What is asked.
    /// @throws ToolRefusal if the user did not agree, or can't be asked a form now (see [FormsRequired]): nothing
    ///                     is to be done.
    /// @throws stroom.ai.impl.AiChatRunManager.WaitingForUserException in a chat, while the form waits for the
    ///                                                                 user: the call is made again with the
    ///                                                                 answer.
    public void require(final ToolCall call,
                        final ToolCallContext context,
                        final Request request) {
        final CallState state = state(context);
        state.edits.clear();
        state.options.clear();
        state.ticks.clear();
        state.chosen.clear();
        if (!context.userQuestions().canAsk()) {
            audit(context.session(), request.kind().word(), request, "refused: no form can be shown", false);
            throw new ToolRefusal(FormsRequired.cannotAsk(context.session(), call.name(), request.summary()));
        }
        // A request bound to what was shown (a layout, a template, a table) shows its details first too, its binding
        // kept (otherwise a promotion's warnings, folders and follow-on filters are shown nowhere).
        final Map<String, Object> schema = schema(request);
        final String problem = ElicitationSchema.check(message(request), schema);
        if (problem == null) {
            ask(call, context, request, shown(call, context, request, null), schema, state);
        } else if (!request.editable().isEmpty()) {
            confirmShown(call, context, request, state);
        } else {
            refuseUnshown(context, request, problem);
        }
    }

    // The form's one message, for every client: the one-line action, then, where it has details, that they are in the
    // chat above it, shown there first ([#shown]).
    private static String message(final Request request) {
        final String headline = linked(heading(request.summary()), request.documents());
        return chatDetails(request).isEmpty()
                ? headline
                : headline + "\n" + DETAILS_ABOVE;
    }

    // The form's message ([#message]), its details shown first (forms short, their details always shown before them).
    // In Stroom AI's chat they are shown there, once for the call, and the form is asked in the same call; for a client
    // over /mcp the call stops there with a needs_showing result ([ShownAgain#showFirst], the mark kept in the
    // session), and the form is asked on the call made again.
    private String shown(final ToolCall call,
                         final ToolCallContext context,
                         final Request request,
                         final String also) {
        final String message = message(request);
        final String details = chatDetails(request);
        if (details.isEmpty()) {
            return message;
        }
        if (context.userQuestions().canShow()) {
            final String key = detailsKey(request);
            if (!joinedInChat(call, context, key)) {
                context.userQuestions().show(call.name(), call.id(), key, details);
            }
            return message;
        }
        final Optional<Map<String, Object>> showing = ShownAgain.showFirst(call, context, this, null, null, null,
                details, context.startedMs(), "a short form asks the user to " + (request.kind() == Kind.APPROVAL
                        ? "approve"
                        : "confirm") + ": " + heading(request.summary()) + NullSafe.string(also));
        if (showing.isPresent()) {
            audit(context.session(), request.kind().word(), request, "not asked yet: its details shown first",
                    false);
            throw ShownAgain.stop(context, showing.get());
        }
        return message;
    }

    /// A table a call stops to show over /mcp, with the details of the confirmation or approval the same call asks next
    /// joined under it, marked as shown: the call made again asks the form at once, the call stopping once, not once
    /// for the table and again for the details (as the catalogue's set would otherwise stop twice). In Stroom AI's
    /// chat, which shows the details right above the form itself, or with no details, the table as it is.
    ///
    /// @param call    The call stopping to show the table.
    /// @param context Its context.
    /// @param table   The table, as Markdown.
    /// @param request The confirmation or approval the call made again asks, as [#require] will be given it.
    /// @return The table, the details under it where they are shown with it.
    String withDetails(final ToolCall call,
                       final ToolCallContext context,
                       final String table,
                       final Request request) {
        final String details = chatDetails(request);
        if (details.isEmpty()) {
            return table;
        }
        if (context.userQuestions().canShow()) {
            // One message in the chat, not the table then the details in another: the form asked under it shows nothing
            // more, in this call or the chat making it again.
            final String key = detailsKey(request);
            state(context).joined.add(key);
            shownMarks(context.session(), JOINED_IN_CHAT + call.id() + "\n" + key).keep(Map.of(ShownAgain.DIGEST, key,
                    ShownAgain.AT, System.currentTimeMillis()));
        } else {
            ShownAgain.markShown(call, context, this, details);
        }
        // Marked whole, as the form asked next reads them; shown without the details only pointing at the table.
        final String joined = chatDetails(request, request.shownByTable());
        return joined.isEmpty()
                ? table
                : table + "\n\n" + joined;
    }

    /// Shows what the user reviews (a layout, an index template, a table) with the request's details joined under it,
    /// then asks the request, in one call wherever forms can be asked: in Stroom AI's chat both right above the form
    /// in this call; over /mcp the call stops once with them (`needs_showing`), and the call made again within
    /// [ShownAgain#SHOWN_FRESH_MS] asks the form at once. Never a `needs_review` round for the agent to show it and
    /// call again: given a review to show, an agent may retype it and end its turn on its own question, the form
    /// never asked.
    ///
    /// @param call    The call asking.
    /// @param context The call's context, titled for the form.
    /// @param shown   What the user reviews, as Markdown (e.g. a code block).
    /// @param request The confirmation or approval, bound to what is shown ([Request#boundTo]).
    /// @throws ToolRefusal as [#require] does.
    /// @throws stroom.ai.impl.tools.NeedsShowing over /mcp, where it is shown first.
    public void requireShown(final ToolCall call,
                             final ToolCallContext context,
                             final String shown,
                             final Request request) {
        showFirst(call, context, shown, request);
        require(call, context, request);
    }

    /// The first half of [#requireShown]: what the user reviews shown with the request's details joined under it,
    /// where the call asks other forms between showing it and asking the request (they are asked after it).
    ///
    /// @param call    The call asking.
    /// @param context The call's context, titled for the form.
    /// @param shown   What the user reviews, as Markdown.
    /// @param request The confirmation or approval the call asks next.
    /// @throws stroom.ai.impl.tools.NeedsShowing over /mcp, where it is shown first.
    public void showFirst(final ToolCall call,
                          final ToolCallContext context,
                          final String shown,
                          final Request request) {
        if (!context.userQuestions().canAsk()) {
            // No form follows: require refuses, saying so.
            return;
        }
        final String joined = withDetails(call, context, shown, request);
        final Optional<Map<String, Object>> showing = ShownAgain.showFirst(call, context, this, null, null, null,
                joined, context.startedMs(), "a short form asks the user to " + (request.kind() == Kind.APPROVAL
                        ? "approve"
                        : "confirm") + ": " + heading(request.summary()));
        if (showing.isPresent()) {
            audit(context.session(), request.kind().word(), request, "not asked yet: what it is about shown first",
                    false);
            throw ShownAgain.stop(context, showing.get());
        }
    }

    /// As [#withDetails], in Stroom AI's chat only: the table the tool shows there, the details joined under it.
    /// Elsewhere the table as it is, nothing marked.
    ///
    /// @param call    The call showing the table.
    /// @param context Its context.
    /// @param table   The table, as Markdown.
    /// @param request The confirmation or approval the call asks next, as [#require] will be given it.
    /// @return The table, the details under it in the chat.
    String withDetailsInChat(final ToolCall call,
                             final ToolCallContext context,
                             final String table,
                             final Request request) {
        return context.userQuestions().canShow()
                ? withDetails(call, context, table, request)
                : table;
    }

    // The key the chat shows a request's details under, once for the call.
    private String detailsKey(final Request request) {
        return DETAILS_KEY + "-" + digest(request.action(), request.details(), request.binding(),
                request.options(), request.questions()).substring(0, 16);
    }

    // Whether the request's details were joined to a table the tool showed in the chat in this call.
    private boolean joinedInChat(final ToolCall call, final ToolCallContext context, final String key) {
        return state(context).joined.contains(key)
               || !shownMarks(context.session(), JOINED_IN_CHAT + call.id() + "\n" + key).read().isEmpty();
    }

    /// What Stroom AI's chat shows right above a confirmation's or approval's form, as Markdown: the summary's
    /// first line where the form's message cuts it, the summary's other lines, then each detail as a list line
    /// (`- **Label:** value`), a document named a link that opens it. Empty where the form's message says it all.
    ///
    /// @param request The confirmation or approval.
    /// @return What the chat shows, or empty.
    static String chatDetails(final Request request) {
        return chatDetails(request, Set.of());
    }

    // As chatDetails, the details of the keys given left out.
    private static String chatDetails(final Request request, final Set<String> leftOut) {
        final List<String> lines = new ArrayList<>();
        final List<String> summary = NullSafe.string(request.summary()).strip().lines().toList();
        if (!summary.isEmpty() && summary.getFirst().strip().length() > HEADING_LIMIT) {
            lines.add(summary.getFirst().strip());
        }
        summary.stream().skip(1).map(String::strip).filter(NullSafe::isNonBlankString).forEach(lines::add);
        final Map<String, Object> details = new LinkedHashMap<>(request.details());
        details.keySet().removeAll(leftOut);
        if (!details.isEmpty() && !lines.isEmpty()) {
            lines.add("");
        }
        details.forEach((key, value) -> lines.add("- " + key + ":" + chatValue(value, request.documents())));
        return lines.isEmpty()
                ? ""
                : FormText.forChat(linked(String.join("\n", lines), request.documents()));
    }

    // A detail's value as the chat shows it, after its label: a [Listed] in full (on one line, or a line each), a
    // document's name a link, anything else on one line, cut only where very long.
    private static String chatValue(final Object value, final List<DocRef> documents) {
        if (value instanceof final Listed listed) {
            return listed.isInline()
                    ? " " + String.join(", ", listed)
                    : String.join("", listed.stream().map(item -> "\n  - " + item).toList());
        }
        final String text = oneLine(value);
        final String shown = text.length() <= CHAT_DETAIL_LIMIT
                ? text
                : cutAtWord(text, CHAT_DETAIL_LIMIT) + "…";
        return " " + documents.stream()
                .filter(docRef -> shown.equals(docRef.getName()))
                .findFirst()
                .map(Consent::docLink)
                .orElse(shown);
    }

    /// Whether a tool takes the user's answer to one of its questions as said in the chat (an argument the agent
    /// passes) rather than asking it in a form: where no form can be shown now, or where the question's form
    /// couldn't be shown in this session (too large, or the client couldn't show it), so the agent asked in the
    /// chat, or the user put it aside for a message in the chat, or wrote in it something that is none of its
    /// answers ([#wroteInstead]). Never a loop: a form that can't be shown, or that the user put aside, isn't asked
    /// again instead of taking the answer the user gave.
    ///
    /// @param context  The call's context.
    /// @param action   The tool, e.g. `record_source_types`.
    /// @param question The question, as the tool asked it: [#choose]'s title (else its question), [#pick]'s and
    ///                 [#answer]'s question, [#review]'s text, [#chooseEach]'s and [#answerEach]'s intro.
    /// @return True if the tool takes the answer given in the chat.
    public boolean takesChatAnswer(final ToolCallContext context, final String action, final String question) {
        return !context.userQuestions().canAsk() || unshownFor(context.session(), topic(action, question)) != null;
    }

    /// @param context  The call's context.
    /// @param action   The tool.
    /// @param question The question, as for [#takesChatAnswer(ToolCallContext, String, String)].
    /// @return Why the user is asked in the chat, for a tool's hint to begin with: the form was too large to show
    /// (and why), the client couldn't show it, the user put it aside for the chat, or no form can be shown now.
    public String whyInChat(final ToolCallContext context, final String action, final String question) {
        final Unshown form = context.userQuestions().canAsk()
                ? unshownFor(context.session(), topic(action, question))
                : null;
        return form == null
                ? "No form can be shown in this session now"
                : notShown(form.problem());
    }

    /// Notes that the agent was told to ask the user a question in the chat (its form couldn't be shown, or no form
    /// can be now), so that an answer the call gives later that would otherwise be ambiguous (accept_as_is='true':
    /// the agent's wish to go ahead, or the user's yes) is known to be the user's.
    ///
    /// @param context  The call's context.
    /// @param action   The tool.
    /// @param question The question, as for [#takesChatAnswer(ToolCallContext, String, String)].
    public void askInChat(final ToolCallContext context, final String action, final String question) {
        remember(context.session(), topic(action, question) + ASKED_IN_CHAT, new Unshown("asked in the chat",
                Instant.now()));
    }

    /// @param context  The call's context.
    /// @param action   The tool.
    /// @param question The question.
    /// @return True if the agent was told, in this session, to ask the user it in the chat ([#askInChat]), and no
    /// form has asked it since.
    public boolean wasAskedInChat(final ToolCallContext context, final String action, final String question) {
        return unshownFor(context.session(), topic(action, question) + ASKED_IN_CHAT) != null;
    }

    /// Shows a question's form again where the user put it aside for the chat (a message sent instead, or words
    /// that are none of its answers: [#wroteInstead]), the call now asking it over more than before: e.g. a survey's
    /// candidates read from more streams at the user's asking. Nothing changes for a form not put aside.
    ///
    /// @param context  The call's context.
    /// @param action   The tool.
    /// @param question The question, as for [#takesChatAnswer(ToolCallContext, String, String)].
    public void showAgain(final ToolCallContext context, final String action, final String question) {
        final String topic = topic(action, question);
        if (isPutAside(context.session(), topic)) {
            forget(context.session(), topic);
            forget(context.session(), topic + ASKED_IN_CHAT);
        }
    }

    /// The answer the user wrote in a form, as one of the answers it takes: matched whole, ignoring case and the spaces
    /// around it, never by a word it holds (otherwise a question in the form's own-words box saying "pattern" is taken
    /// for "use these patterns").
    ///
    /// @param said     What the user wrote, or null.
    /// @param accepted The answers taken: the form's options, and any other words that say one of them in full.
    /// @return The answer of those it is, as written there; empty if it is none of them.
    public static Optional<String> exactly(final String said, final Collection<String> accepted) {
        final String given = NullSafe.trim(said);
        if (NullSafe.isBlankString(given)) {
            return Optional.empty();
        }
        return NullSafe.collection(accepted).stream()
                .filter(Objects::nonNull)
                .filter(answer -> answer.strip().equalsIgnoreCase(given))
                .findFirst();
    }

    /// Whether what the user wrote says yes: it is one of [#YES_ANSWERS] whole, or starts with an agreeing word
    /// (`yes`, `ok`, `accept`, `go ahead`, `proceed`, `agree`, `confirm`), as a typed answer to a form that
    /// goes ahead does (the survey's go-ahead form reads its answer so).
    ///
    /// @param said What the user wrote, or null.
    /// @return True if it says yes.
    public static boolean saysYes(final String said) {
        final String text = NullSafe.string(said).strip().toLowerCase(Locale.ROOT);
        return exactly(text, YES_ANSWERS).isPresent() || YES_STARTS.stream().anyMatch(text::startsWith);
    }

    /// Whether what the user wrote accepts what the form put to them as it is: it says yes ([#saysYes]) and asks for no
    /// change and no question (no `but`, `except`, `change`, `rename`, `remove`, `drop`, `split`, `merge`, `instead`,
    /// `however`, `rather`, `not`, `don't`, `should`, `?`). E.g. "Accept all 2 event types as they are. Timeline roles
    /// ... are left for the timeline to judge" must not be taken for amendments, or the set is put to the user twice.
    ///
    /// @param said What the user wrote, or null.
    /// @return True if it accepts with nothing asked of the agent.
    public static boolean acceptsAsIs(final String said) {
        return saysYes(said) && !ASKS_FOR_MORE.matcher(NullSafe.string(said)).find();
    }

    /// Whether what the user wrote accepts a proposal as it stands: it accepts as it is ([#acceptsAsIs]), or it starts
    /// with `as proposed`, or with a word taking something (`use`, `keep`, `take`, `go with`) and, with only words
    /// naming it between (`the`, `them`, `timeline roles`, ...), `proposed`, `suggested`, `as is` or `as they are`;
    /// either asking for no change and no question. E.g. with a client showing the timeline roles form's answers as no
    /// buttons, a user typing "As proposed in the table above." must not be taken for role changes, or the roles are
    /// asked again and again.
    ///
    /// @param said What the user wrote, or null.
    /// @return True if it accepts the proposal with nothing asked of the agent.
    public static boolean acceptsAsProposed(final String said) {
        final String text = NullSafe.string(said).strip();
        if (ASKS_FOR_MORE.matcher(text).find()) {
            return false;
        }
        return saysYes(text) || TAKES_AS_PROPOSED.matcher(text).lookingAt();
    }

    /// What the agent is told when the user wrote in a form, whose answer must be one of its options (or a field's
    /// name), something that is none of them: it may be a question for the agent, so the agent is told to answer it
    /// first, and from then on the question's answer is taken as said in the chat ([#takesChatAnswer]), its form not
    /// shown again.
    ///
    /// @param context  The call's context.
    /// @param action   The tool.
    /// @param question The question, as for [#takesChatAnswer(ToolCallContext, String, String)].
    /// @param said     What the user wrote.
    /// @param then     What the agent does once it has answered, e.g. `ask them in the chat which field ..., and
    ///                 call survey_feed again with source_type_field as they say.`
    /// @return The refusal to throw: nothing is done.
    public ToolRefusal wroteInstead(final ToolCallContext context,
                                    final String action,
                                    final String question,
                                    final String said,
                                    final String then) {
        final String topic = topic(action, question);
        auditLogProvider.get().processed(context.session(), null, "answer", action + ": " + heading(question),
                "none of its answers: " + heading(said), false);
        putAside(context.session(), topic);
        return new ToolRefusal("The user wrote \"" + NullSafe.string(said).strip() + "\" in the form instead of "
                               + "choosing an answer to '" + heading(question) + "'. Nothing was done. If it's a "
                               + "question, answer it first; then " + NullSafe.string(then).strip() + " Their "
                               + "answer is taken as they say it in the chat: the form isn't shown again.");
    }

    /// A list for a form's message, short: its first lines, and how many more there are and where they are. Forms
    /// are short plain text; the whole list (a table, say) is shown in the chat, and the form refers to it.
    ///
    /// @param lines The list's lines, in order.
    /// @param where Where the whole list is, e.g. `the table shown in the chat`.
    /// @return The first [#LINES_SHOWN] lines, each cut short, one a line, and for the rest a last line
    /// `And N more (where).`.
    public static String firstLines(final List<String> lines, final String where) {
        final List<String> all = NullSafe.list(lines);
        final List<String> out = new ArrayList<>();
        all.stream().limit(LINES_SHOWN).forEach(line -> out.add(heading(line, DESCRIPTION_LIMIT)));
        if (all.size() > LINES_SHOWN) {
            out.add("And " + (all.size() - LINES_SHOWN) + " more (" + where + ").");
        }
        return String.join("\n", out);
    }

    /// @param context  The call's context.
    /// @param key      A choice's key, as [Request#withOption] gave it.
    /// @param fallback What it is when the call's approval didn't offer it.
    /// @return The user's answer to the choice in the call's last approval or confirmation: ticked or not (left
    /// unanswered, as it started), else the fallback.
    public boolean option(final ToolCallContext context, final String key, final boolean fallback) {
        final Boolean answered = state(context).options.get(key);
        return answered == null
                ? fallback
                : answered;
    }

    /// @param context  The call's context.
    /// @param key      A tick list's key, as [Request#withTicks] gave it.
    /// @param fallback What it is when the call's approval didn't offer it.
    /// @return The choices the user left ticked in the tick list of the call's last approval or confirmation, in the
    /// order offered (as they started, where the form came back without the list), else the fallback.
    public List<String> ticked(final ToolCallContext context, final String key, final List<String> fallback) {
        final List<String> answered = state(context).ticks.get(key);
        return answered == null
                ? fallback
                : answered;
    }

    /// The option the user picks in a form: otherwise an agent asks the choices in the chat, with no picker. Cancelling
    /// the form stops the call, as declining a confirmation does.
    ///
    /// @param call     The call asking.
    /// @param context  The call's context.
    /// @param action   The tool asking, e.g. `create_feed`.
    /// @param question The question.
    /// @param options  The options to choose from.
    /// @param title    The question as its answer's heading, where the question itself is long, or null for the
    ///                 question.
    /// @return The option picked; empty when the session can't show a form now, or the form would be too large to
    /// show (the agent then asks the user), or the answer is not one of the options.
    /// @throws ToolRefusal if the user made no choice.
    public Optional<String> choose(final ToolCall call,
                                   final ToolCallContext context,
                                   final String action,
                                   final String question,
                                   final List<String> options,
                                   final String title) {
        if (NullSafe.isEmptyCollection(options) || !context.userQuestions().canAsk()) {
            return Optional.empty();
        }
        // Keyed on its options too, as every other form is: the same question asked again with other options in the
        // call (a time zone asked of another field, say) is another form, not given the first's answer, which isn't one
        // of its options. A form waiting under the key it had before is found by its question (McpElicitations'
        // same-question lookup) and asked afresh.
        final String key = "choice-" + formDigest(action, question, options);
        final Map<String, Object> field = new LinkedHashMap<>();
        field.put("type", "string");
        field.put("title", heading(NullSafe.nonBlankStringElse(title, question)));
        field.put("enum", List.copyOf(options));
        final Map<String, Object> schema = new LinkedHashMap<>();
        schema.put("type", "object");
        schema.put("required", List.of("choice"));
        schema.put("properties", Map.of("choice", field));
        final Optional<ElicitResult> asked = askShown(call, context, action,
                NullSafe.nonBlankStringElse(title, question), key, question, schema);
        if (asked.isEmpty()) {
            return Optional.empty();
        }
        final ElicitResult answer = asked.get();
        final Object given = answer.action() == ElicitResult.Action.ACCEPT
                ? NullSafe.map(answer.content()).get("choice")
                : null;
        final String chosen = given == null
                ? null
                : NullSafe.trim(String.valueOf(given));
        auditLogProvider.get().processed(context.session(), null, "choice", action + ": " + question,
                NullSafe.isBlankString(chosen)
                        ? "declined"
                        : "chosen: " + chosen, NullSafe.isNonBlankString(chosen));
        if (NullSafe.isBlankString(chosen)) {
            throw new ToolRefusal("The user made no choice: " + question);
        }
        return options.contains(chosen)
                ? Optional.of(chosen)
                : Optional.empty();
    }

    /// Several questions put to the user in one form, an option picked for each, as [#choose] picks one.
    ///
    /// @param call      The call asking.
    /// @param context   The call's context.
    /// @param action    The tool asking, e.g. `build_translation_xslt`.
    /// @param intro     What the questions are about, the form's message.
    /// @param questions The questions by key, each with its options (the recommended one first), in the order asked.
    /// @return The option picked for each question, by its key; empty when the session can't show a form now, or
    /// the form would be too large to show (the agent then asks the user).
    /// @throws ToolRefusal if the user made no choice.
    public Optional<Map<String, String>> chooseEach(final ToolCall call,
                                                    final ToolCallContext context,
                                                    final String action,
                                                    final String intro,
                                                    final Map<String, Question> questions) {
        if (NullSafe.isEmptyMap(questions) || !context.userQuestions().canAsk()) {
            return Optional.empty();
        }
        final Map<String, Object> properties = new LinkedHashMap<>();
        final Map<String, String> fieldKeys = new LinkedHashMap<>();
        questions.forEach((key, question) -> {
            final String fieldKey = "q" + (fieldKeys.size() + 1);
            fieldKeys.put(fieldKey, key);
            final Map<String, Object> field = new LinkedHashMap<>();
            field.put("type", "string");
            field.put("title", heading(question.text()));
            if (NullSafe.isNonBlankString(question.detail())) {
                field.put("description", heading(question.detail(), DESCRIPTION_LIMIT));
            }
            field.put("enum", List.copyOf(question.options()));
            properties.put(fieldKey, field);
        });
        final Map<String, Object> schema = new LinkedHashMap<>();
        schema.put("type", "object");
        schema.put("required", List.copyOf(fieldKeys.keySet()));
        schema.put("properties", properties);
        // The questions as one part, written as before: their options' own form holds ", ", so the list isn't
        // listed's to judge; each question's options are.
        final String digest = formDigest(action, questions.keySet(), String.valueOf(questions.values().stream()
                .map(question -> question.text() + "=" + listed(question.options()))
                .toList()));
        final Optional<ElicitResult> asked = askShown(call, context, action, intro, "choices-" + digest, intro,
                schema);
        if (asked.isEmpty()) {
            return Optional.empty();
        }
        final ElicitResult answer = asked.get();
        final Map<String, Object> content = answer.action() == ElicitResult.Action.ACCEPT
                ? NullSafe.map(answer.content())
                : Map.of();
        final Map<String, String> chosen = new LinkedHashMap<>();
        fieldKeys.forEach((fieldKey, key) -> {
            final String given = NullSafe.trim(NullSafe.get(content.get(fieldKey), String::valueOf));
            if (questions.get(key).options().contains(given)) {
                chosen.put(key, given);
            }
        });
        auditLogProvider.get().processed(context.session(), null, "choice", action + ": " + intro,
                chosen.isEmpty()
                        ? "declined"
                        : "chosen: " + chosen, !chosen.isEmpty());
        if (chosen.isEmpty()) {
            throw new ToolRefusal("The user made no choice: " + intro);
        }
        return Optional.of(chosen);
    }

    /// Several questions put to the user in one form, each a choice of options (the proposal first) ending in one to
    /// answer another way, with a text field under it for that answer: where each role's documents go at promotion,
    /// say. Suggested answers with a free box under them may otherwise take "feed's location" for a folder.
    ///
    /// @param call      The call asking.
    /// @param context   The call's context.
    /// @param action    The tool asking, e.g. `promote_build`.
    /// @param intro     What the questions are about, the form's message.
    /// @param questions The questions by key, in the order asked.
    /// @return The answer to each, by its key: what the user typed (trimmed) where they typed anything, else the
    /// option chosen (the question's [OpenQuestion#other] when they chose it and typed nothing; the proposal when
    /// they chose none); empty when the session can't show a form now, or the form would be too large to show (the
    /// agent then asks the user).
    /// @throws ToolRefusal if the user declined the form or closed it unanswered.
    public Optional<Map<String, String>> chooseOrTypeEach(final ToolCall call,
                                                          final ToolCallContext context,
                                                          final String action,
                                                          final String intro,
                                                          final Map<String, OpenQuestion> questions) {
        return chooseOrTypeEach(call, context, action, intro, questions, 1);
    }

    /// As [#chooseOrTypeEach(ToolCall, ToolCallContext, String, String, Map)], the same questions asked again in
    /// the same call (its intro saying why, e.g. an answer that is no folder): each round is a form of its own, so
    /// the answer to an earlier round is never taken for a later one. A form's key is worked out from what it asks,
    /// not its intro, so without the round a re-ask would be the same form, given its first answer again.
    ///
    /// @param call      The call asking.
    /// @param context   The call's context.
    /// @param action    The tool asking, e.g. `promote_build`.
    /// @param intro     What the questions are about, the form's message.
    /// @param questions The questions by key, in the order asked.
    /// @param round     Which time in the call the questions are asked: 1 the first, 2 the second, and so on.
    /// @return As [#chooseOrTypeEach(ToolCall, ToolCallContext, String, String, Map)].
    /// @throws ToolRefusal if the user declined the form or closed it unanswered.
    public Optional<Map<String, String>> chooseOrTypeEach(final ToolCall call,
                                                          final ToolCallContext context,
                                                          final String action,
                                                          final String intro,
                                                          final Map<String, OpenQuestion> questions,
                                                          final int round) {
        return askOpen(call, context, action, intro, questions, round, false).map(answered -> {
            final Map<String, String> answers = new LinkedHashMap<>();
            answered.forEach((key, answer) -> answers.put(key, NullSafe.isNonBlankString(answer.typed())
                    ? answer.typed()
                    : answer.chosen()));
            return answers;
        });
    }

    /// As [#chooseOrTypeEach(ToolCall, ToolCallContext, String, String, Map)], each question's choice and typed text
    /// both given back, for a question whose typed text adds to the choice rather than replacing it: e.g. an
    /// EventSource value read from a header, the typed text the value for parts without it.
    ///
    /// @param call      The call asking.
    /// @param context   The call's context.
    /// @param action    The tool asking, e.g. `draft_translation_mapping`.
    /// @param intro     What the questions are about, the form's message.
    /// @param questions The questions by key, in the order asked.
    /// @return The answer to each, by its key: the option chosen (the proposal when they chose none) and what the
    /// user typed (trimmed, blank when nothing); empty when the session can't show a form now, or the form would be
    /// too large to show (the agent then asks the user).
    /// @throws ToolRefusal if the user declined the form or closed it unanswered.
    public Optional<Map<String, OpenAnswer>> chooseAndTypeEach(final ToolCall call,
                                                               final ToolCallContext context,
                                                               final String action,
                                                               final String intro,
                                                               final Map<String, OpenQuestion> questions) {
        return askOpen(call, context, action, intro, questions, 1, true);
    }

    /// As [#chooseAndTypeEach(ToolCall, ToolCallContext, String, String, Map)], asked again in the same call: e.g.
    /// with an answer refused, the reason in its message.
    ///
    /// @param call      The call asking.
    /// @param context   The call's context.
    /// @param action    The tool asking.
    /// @param intro     What the questions are about, the form's message.
    /// @param questions The questions by key, in the order asked.
    /// @param round     Which time in the call the questions are asked, from 1: each round a form of its own.
    /// @return The answer to each, as [#chooseAndTypeEach(ToolCall, ToolCallContext, String, String, Map)] gives it.
    /// @throws ToolRefusal if the user declined the form or closed it unanswered.
    public Optional<Map<String, OpenAnswer>> chooseAndTypeEach(final ToolCall call,
                                                               final ToolCallContext context,
                                                               final String action,
                                                               final String intro,
                                                               final Map<String, OpenQuestion> questions,
                                                               final int round) {
        return askOpen(call, context, action, intro, questions, round, true);
    }

    // The open questions asked in one form: each one's choice and typed text.
    private Optional<Map<String, OpenAnswer>> askOpen(final ToolCall call,
                                                      final ToolCallContext context,
                                                      final String action,
                                                      final String intro,
                                                      final Map<String, OpenQuestion> questions,
                                                      final int round,
                                                      final boolean reAskable) {
        if (NullSafe.isEmptyMap(questions) || !context.userQuestions().canAsk()) {
            return Optional.empty();
        }
        final Map<String, Object> properties = new LinkedHashMap<>();
        final Map<String, String> fieldKeys = new LinkedHashMap<>();
        final List<String> required = new ArrayList<>();
        questions.forEach((key, question) -> {
            final String fieldKey = "a" + (fieldKeys.size() + 1);
            fieldKeys.put(fieldKey, key);
            final List<String> options = new ArrayList<>(question.options());
            // Last, unless the question places it among its options itself.
            if (!options.contains(question.other())) {
                options.add(question.other());
            }
            final Map<String, Object> choice = new LinkedHashMap<>();
            choice.put("type", "string");
            choice.put("title", heading(question.text()));
            if (NullSafe.isNonBlankString(question.description())) {
                choice.put("description", heading(question.description(), DESCRIPTION_LIMIT));
            }
            choice.put("default", options.getFirst());
            if (NullSafe.isNonBlankString(question.atLeastOne())) {
                // One question of several of which at least one must be answered (an EventSource element any one of
                // whose children will do): the set's name, and the option leaving this one out.
                choice.put(AT_LEAST_ONE, question.atLeastOne());
                if (options.contains(LEAVE_OUT)) {
                    choice.put(LEAVE_OUT_KEY, LEAVE_OUT);
                }
            }
            // Each option a titled choice: its label as both value and title, so the answer is read as before, with a
            // one-line reason, where it comes from and the bare value where given.
            choice.put("oneOf", options.stream().map(option -> openChoice(option, question.notes().get(option)))
                    .toList());
            properties.put(fieldKey, choice);
            required.add(fieldKey);
            final Map<String, Object> typed = new LinkedHashMap<>();
            typed.put("type", "string");
            typed.put("title", heading(question.typedTitle()));
            FormPlaceholders.put(typed, placeholder(question));
            // The options that show the typed box: another answer, and those whose typed text adds to them.
            final List<String> revealing = new ArrayList<>(List.of(question.other()));
            question.revealing().stream().filter(option -> !revealing.contains(option)).forEach(revealing::add);
            final Map<String, Object> typedFor = new LinkedHashMap<>();
            typedFor.put("field", fieldKey);
            typedFor.put("options", List.copyOf(revealing));
            // Where others beside it show the box (a fallback, optional unless needed), those that need text, listed
            // even where every one does.
            final List<String> needing = revealing.stream()
                    .filter(option -> option.equals(question.other())
                                      || question.notes().get(option) != null
                                         && question.notes().get(option).needsText())
                    .toList();
            if (revealing.size() > 1) {
                typedFor.put("required_for", needing);
            }
            typed.put(TYPED_FOR, typedFor);
            properties.put(fieldKey + TYPED_SUFFIX, typed);
            if (question.targets() != null && !question.targets().labels().isEmpty()) {
                properties.put(fieldKey + TARGET_SUFFIX, targetChoice(fieldKey, question));
            }
        });
        final Map<String, Object> schema = new LinkedHashMap<>();
        schema.put("type", "object");
        schema.put("required", required);
        schema.put("properties", properties);
        // The questions as one part, written as before: their options' own form holds ", ", so the list isn't
        // listed's to judge; each question's options are.
        final String digest = formDigest(action, questions.keySet(), String.valueOf(questions.values().stream()
                .map(question -> question.text() + "=" + listed(question.options()) + "|" + question.other())
                .toList()));
        final Optional<ElicitResult> asked;
        if (reAskable) {
            // Put aside by a message in the chat: shown again when the tool is called again, not answered in the chat
            // from then on (as for the EventSource forms).
            final ElicitResult shown = askShownAgain(call, context, action, intro, inRound("answers-" + digest,
                    round), schema);
            asked = Optional.ofNullable(shown);
        } else {
            asked = askShown(call, context, action, intro, inRound("answers-" + digest, round), intro, schema);
        }
        if (asked.isEmpty()) {
            return Optional.empty();
        }
        final ElicitResult answer = asked.get();
        if (answer.action() == ElicitResult.Action.CANCEL) {
            throw new Cancelled(McpElicitations.sentInstead(answer)
                    .map(sent -> McpElicitations.sentInsteadText(heading(intro), action, sent, ""))
                    .orElseGet(() -> notAgreed(heading(intro), action, true)));
        }
        if (answer.action() != ElicitResult.Action.ACCEPT) {
            throw new Declined("The user declined: " + heading(intro));
        }
        final Map<String, Object> content = NullSafe.map(answer.content());
        final Map<String, OpenAnswer> answers = new LinkedHashMap<>();
        fieldKeys.forEach((fieldKey, key) -> {
            final String typed = NullSafe.trim(NullSafe.get(content.get(fieldKey + TYPED_SUFFIX), String::valueOf));
            final String chosen = NullSafe.trim(NullSafe.get(content.get(fieldKey), String::valueOf));
            // A client showing the choice as a text box may send the user's own words in it.
            answers.put(key, new OpenAnswer(NullSafe.nonBlankStringElse(chosen, firstOption(questions.get(key))),
                    NullSafe.string(typed), target(questions.get(key), content.get(fieldKey + TARGET_SUFFIX))));
        });
        auditLogProvider.get().processed(context.session(), null, "answer", action + ": " + heading(intro),
                "answered: " + answers, true);
        return Optional.of(answers);
    }

    // The choice of what an open question's typed value is for: its targets, the first proposed, shown with the text
    // field for its other answer (needed then); not required, so a client not showing it sends the proposal or none.
    private static Map<String, Object> targetChoice(final String fieldKey, final OpenQuestion question) {
        final Map<String, Object> choice = new LinkedHashMap<>();
        choice.put("type", "string");
        choice.put("title", heading(question.targets().title()));
        choice.put("default", question.targets().labels().keySet().iterator().next());
        final List<Map<String, Object>> oneOf = new ArrayList<>();
        question.targets().labels().forEach((value, label) -> {
            final Map<String, Object> one = new LinkedHashMap<>();
            one.put("const", value);
            one.put("title", label);
            oneOf.add(one);
        });
        choice.put("oneOf", oneOf);
        final Map<String, Object> typedFor = new LinkedHashMap<>();
        typedFor.put("field", fieldKey);
        typedFor.put("options", List.of(question.other()));
        typedFor.put("required_for", List.of(question.other()));
        choice.put(TYPED_FOR, typedFor);
        return choice;
    }

    // Which of the question's targets the answer's typed value is for: the one chosen, else the first; null where
    // it has none.
    private static String target(final OpenQuestion question, final Object chosen) {
        if (question == null || question.targets() == null || question.targets().labels().isEmpty()) {
            return null;
        }
        final String given = NullSafe.trim(NullSafe.get(chosen, String::valueOf));
        return question.targets().labels().containsKey(given)
                ? given
                : question.targets().labels().keySet().iterator().next();
    }

    // An open question's typed box's placeholder: the question's own, else the first bare value of its options (a
    // suggestion, say) as its example and the box's title as what it is for.
    private static String placeholder(final OpenQuestion question) {
        if (question.placeholder() != null) {
            return question.placeholder();
        }
        final String example = question.options().stream()
                .map(option -> question.notes().get(option))
                .filter(note -> note != null && NullSafe.isNonBlankString(note.value()))
                .map(OptionNote::value)
                .findFirst()
                .orElse(null);
        return FormPlaceholders.of(example, FormPlaceholders.purposeOf(question.typedTitle()));
    }

    // An open question's option as a titled choice, with what its note says.
    private static Map<String, Object> openChoice(final String option, final OptionNote note) {
        final Map<String, Object> out = new LinkedHashMap<>();
        out.put("const", option);
        out.put("title", option);
        if (note != null) {
            if (NullSafe.isNonBlankString(note.description())) {
                out.put("description", heading(note.description(), DESCRIPTION_LIMIT));
            }
            if (NullSafe.isNonBlankString(note.source())) {
                out.put(SOURCE, note.source());
            }
            if (NullSafe.isNonBlankString(note.value())) {
                out.put(VALUE, note.value());
            }
        }
        return out;
    }

    // What an open question's answer is when the user chose none: its proposal, else its other answer.
    private static String firstOption(final OpenQuestion question) {
        return question.options().isEmpty()
                ? question.other()
                : question.options().getFirst();
    }

    /// Proposals put to the user in one form: a yes/no for each item (its title, and a description that may hold a
    /// table), and one free-text field.
    ///
    /// @param call    The call asking.
    /// @param context The call's context.
    /// @param action  The tool asking, e.g. `catalogue_event_types`.
    /// @param intro   What the form is about, its message.
    /// @param items   The yes/no items by key, in the order shown.
    /// @param text    The free-text field's title.
    /// @return Each item's answer by key, and the free text (blank when none) under [#REVIEW_TEXT]; empty when the
    /// session can't show a form now, or the form would be too large to show (the agent then asks the user).
    /// @throws ToolRefusal if the user declined the form.
    public Optional<Map<String, Object>> review(final ToolCall call,
                                                final ToolCallContext context,
                                                final String action,
                                                final String intro,
                                                final Map<String, Editable> items,
                                                final String text) {
        return review(call, context, action, intro, items, text, null, true);
    }

    /// As [#review(ToolCall, ToolCallContext, String, String, Map, String)], the free-text field filled with a
    /// suggested answer the user may keep or change (e.g. a proposed name), and the items ticked or not to start.
    ///
    /// @param call      The call asking.
    /// @param context   The call's context.
    /// @param action    The tool asking, e.g. `record_source_types`.
    /// @param intro     What the form is about, its message.
    /// @param items     The yes/no items by key, in the order shown.
    /// @param text      The free-text field's title.
    /// @param suggested The free-text field's suggested answer, or null for none.
    /// @param ticked    True when every item starts ticked (a proposal to accept), false when none does (a choice
    ///                  the user makes, e.g. which source types go in a group).
    /// @return Each item's answer by key, and the free text (blank when none) under [#REVIEW_TEXT]; empty when the
    /// session can't show a form now, or the form would be too large to show (the agent then asks the user).
    /// @throws ToolRefusal if the user declined the form.
    public Optional<Map<String, Object>> review(final ToolCall call,
                                                final ToolCallContext context,
                                                final String action,
                                                final String intro,
                                                final Map<String, Editable> items,
                                                final String text,
                                                final String suggested,
                                                final boolean ticked) {
        if (NullSafe.isEmptyMap(items) || !context.userQuestions().canAsk()) {
            return Optional.empty();
        }
        final Map<String, Object> properties = new LinkedHashMap<>();
        final Map<String, String> fieldKeys = new LinkedHashMap<>();
        items.forEach((key, item) -> {
            final String fieldKey = "i" + (fieldKeys.size() + 1);
            fieldKeys.put(fieldKey, key);
            final Map<String, Object> field = new LinkedHashMap<>();
            field.put("type", "boolean");
            field.put("title", heading(item.title()));
            if (NullSafe.isNonBlankString(item.proposed())) {
                field.put("description", item.proposed());
            }
            field.put("default", ticked);
            properties.put(fieldKey, field);
        });
        final Map<String, Object> textField = new LinkedHashMap<>();
        textField.put("type", "string");
        textField.put("title", heading(text));
        if (NullSafe.isNonBlankString(suggested)) {
            textField.put("default", suggested.strip());
        }
        FormPlaceholders.put(textField, FormPlaceholders.of(suggested, FormPlaceholders.purposeOf(text)));
        properties.put("text", textField);
        final Map<String, Object> schema = new LinkedHashMap<>();
        schema.put("type", "object");
        schema.put("required", List.copyOf(fieldKeys.keySet()));
        schema.put("properties", properties);
        final String digest = formDigest(action, text, items.keySet(), items.values().stream()
                .map(Editable::title)
                .toList());
        final Optional<ElicitResult> asked = askShown(call, context, action, text, "review-" + digest, intro,
                schema);
        if (asked.isEmpty()) {
            return Optional.empty();
        }
        final ElicitResult answer = asked.get();
        if (answer.action() != ElicitResult.Action.ACCEPT) {
            auditLogProvider.get().processed(context.session(), null, "review", action + ": " + heading(intro),
                    "declined", false);
            throw new ToolRefusal("The user declined: " + heading(intro));
        }
        final Map<String, Object> content = NullSafe.map(answer.content());
        final Map<String, Object> answers = new LinkedHashMap<>();
        fieldKeys.forEach((fieldKey, key) -> answers.put(key, Boolean.TRUE.equals(content.get(fieldKey))
                                                              || "true".equals(String.valueOf(content.get(fieldKey)))));
        answers.put(REVIEW_TEXT, NullSafe.trim(NullSafe.get(content.get("text"), String::valueOf)));
        auditLogProvider.get().processed(context.session(), null, "review", action + ": " + heading(intro),
                "answered: " + answers, true);
        return Optional.of(answers);
    }

    /// Options put to the user in one form as one list to tick any number of (none ticked to start: the user chooses),
    /// each with what it is shown under it, and one free-text field filled with a suggested answer: e.g. which source
    /// types go in a build's group, and the group's name. One field however many options, so the form fits where a
    /// yes/no an option wouldn't (a scope form of a field for each of 65 source types can't be shown, and the run never
    /// completes).
    ///
    /// @param call      The call asking.
    /// @param context   The call's context.
    /// @param action    The tool asking, e.g. `record_source_types`.
    /// @param intro     What the form is about, its message.
    /// @param question  The list's title.
    /// @param options   The options by value, each with what it is (blank for nothing), in the order shown.
    /// @param text      The free-text field's title.
    /// @param suggested The free-text field's suggested answer, or null for none.
    /// @return The options ticked, in the order offered, and the free text (blank when none); empty when the
    /// session can't show a form now, or the form can't be shown (the agent then asks the user, and
    /// [#takesChatAnswer] is true for the question on the next call).
    /// @throws ToolRefusal if the user declined the form.
    public Optional<Picked> pick(final ToolCall call,
                                 final ToolCallContext context,
                                 final String action,
                                 final String intro,
                                 final String question,
                                 final Map<String, String> options,
                                 final String text,
                                 final String suggested) {
        return pick(call, context, action, intro, question, options, text, suggested, null);
    }

    /// As [#pick(ToolCall, ToolCallContext, String, String, String, Map, String, String)], the free-text field's
    /// placeholder given ([FormPlaceholders]).
    ///
    /// @param call        The call asking.
    /// @param context     The call's context.
    /// @param action      The tool asking, e.g. `record_source_types`.
    /// @param intro       What the form is about, its message.
    /// @param question    The list's title.
    /// @param options     The options by value, each with what it is (blank for nothing), in the order shown.
    /// @param text        The free-text field's title.
    /// @param suggested   The free-text field's suggested answer, or null for none.
    /// @param placeholder The free-text field's placeholder, e.g. `Messaging (the source type group's name)`; null
    ///                    for its suggested answer, then its title.
    /// @return As [#pick(ToolCall, ToolCallContext, String, String, String, Map, String, String)].
    /// @throws ToolRefusal if the user declined the form.
    @SuppressWarnings("checkstyle:ParameterNumber")
    public Optional<Picked> pick(final ToolCall call,
                                 final ToolCallContext context,
                                 final String action,
                                 final String intro,
                                 final String question,
                                 final Map<String, String> options,
                                 final String text,
                                 final String suggested,
                                 final String placeholder) {
        if (NullSafe.isEmptyMap(options) || !context.userQuestions().canAsk()) {
            return Optional.empty();
        }
        final String shown = placeholder != null
                ? placeholder
                : FormPlaceholders.of(suggested, FormPlaceholders.purposeOf(text));
        Map<String, Object> schema = pickSchema(question, options, text, suggested, shown, true);
        if (ElicitationSchema.check(intro, schema) != null) {
            // Too large with what each option is: the options alone (the table in the chat says what each is).
            schema = pickSchema(question, options, text, suggested, shown, false);
        }
        final String digest = formDigest(action, question, options.keySet(), text);
        final Optional<ElicitResult> asked = askShown(call, context, action, question, "pick-" + digest, intro,
                schema);
        if (asked.isEmpty()) {
            return Optional.empty();
        }
        final ElicitResult answer = asked.get();
        if (answer.action() != ElicitResult.Action.ACCEPT) {
            auditLogProvider.get().processed(context.session(), null, "review", action + ": " + heading(intro),
                    "declined", false);
            throw new ToolRefusal("The user declined: " + heading(intro));
        }
        final Map<String, Object> content = NullSafe.map(answer.content());
        final List<String> ticked = new ArrayList<>();
        if (content.get(PICKED) instanceof final Collection<?> values) {
            values.forEach(value -> ticked.add(String.valueOf(value)));
        } else if (content.get(PICKED) instanceof final String value && !value.isBlank()) {
            ticked.add(value);
        }
        final List<String> chosen = options.keySet().stream().filter(ticked::contains).toList();
        final Picked picked = new Picked(chosen, NullSafe.string(NullSafe.trim(NullSafe.get(content.get("text"),
                String::valueOf))));
        auditLogProvider.get().processed(context.session(), null, "review", action + ": " + heading(intro),
                "answered: " + picked, true);
        return Optional.of(picked);
    }

    // The form of [#pick]: the list, each option's value its title, what it is under it (Stroom's form shows these),
    // and the free-text field.
    private static Map<String, Object> pickSchema(final String question,
                                                  final Map<String, String> options,
                                                  final String text,
                                                  final String suggested,
                                                  final String placeholder,
                                                  final boolean described) {
        final List<Map<String, Object>> choices = new ArrayList<>();
        options.keySet().forEach(value -> {
            final Map<String, Object> choice = new LinkedHashMap<>();
            choice.put("const", value);
            choice.put("title", value);
            choices.add(choice);
        });
        final Map<String, Object> items = new LinkedHashMap<>();
        items.put("type", "string");
        items.put("anyOf", choices);
        if (described) {
            // As ask_user gives them: what each choice means, shown under it.
            items.put("optionDescriptions", options.values().stream().map(NullSafe::string).toList());
        }
        final Map<String, Object> list = new LinkedHashMap<>();
        list.put("type", "array");
        list.put("title", heading(question));
        list.put("items", items);
        list.put("default", List.of());
        final Map<String, Object> textField = new LinkedHashMap<>();
        textField.put("type", "string");
        textField.put("title", heading(text));
        if (NullSafe.isNonBlankString(suggested)) {
            textField.put("default", suggested.strip());
        }
        FormPlaceholders.put(textField, placeholder);
        final Map<String, Object> properties = new LinkedHashMap<>();
        properties.put(PICKED, list);
        properties.put("text", textField);
        final Map<String, Object> schema = new LinkedHashMap<>();
        schema.put("type", "object");
        schema.put("properties", properties);
        return schema;
    }

    /// One question the user answers with the answer suggested (a button) or in their own words, one or the other: e.g.
    /// accept the classifications shown, or say what to change. A yes/no box with a text box beside it would let them
    /// both accept and amend.
    ///
    /// @param call      The call asking.
    /// @param context   The call's context.
    /// @param action    The tool asking, e.g. `catalogue_event_types`.
    /// @param intro     What the form is about, its message.
    /// @param question  The question, its field's title.
    /// @param suggested The answer suggested.
    /// @return The answer, trimmed: the suggested one, or the user's own words; empty when the session can't show a
    /// form now, or the form would be too large to show (the agent then asks the user).
    /// @throws ToolRefusal if the user declined the form or gave no answer.
    public Optional<String> answer(final ToolCall call,
                                   final ToolCallContext context,
                                   final String action,
                                   final String intro,
                                   final String question,
                                   final String suggested) {
        return answer(call, context, action, intro, question, List.of(suggested));
    }

    /// As [#answer(ToolCall, ToolCallContext, String, String, String, String)], with several answers suggested,
    /// each a button: e.g. stop here, read further, or read to the end.
    ///
    /// @param call      The call asking.
    /// @param context   The call's context.
    /// @param action    The tool asking, e.g. `survey_feed`.
    /// @param intro     What the form is about, its message.
    /// @param question  The question, its field's title.
    /// @param suggested The answers suggested, in the order shown.
    /// @return The answer, trimmed: one suggested, or the user's own words; empty when the session can't show a
    /// form now, or the form would be too large to show (the agent then asks the user).
    /// @throws ToolRefusal if the user declined the form or gave no answer.
    public Optional<String> answer(final ToolCall call,
                                   final ToolCallContext context,
                                   final String action,
                                   final String intro,
                                   final String question,
                                   final List<String> suggested) {
        return answer(call, context, action, intro, question, suggested, null);
    }

    /// As [#answer(ToolCall, ToolCallContext, String, String, String, List)], with what else the agent may do
    /// where the user sends a message in the chat instead of answering: e.g. read more before asking again.
    ///
    /// @param call      The call asking.
    /// @param context   The call's context.
    /// @param action    The tool asking, e.g. `survey_feed`.
    /// @param intro     What the form is about, its message.
    /// @param question  The question, its field's title.
    /// @param suggested The answers suggested, in the order shown.
    /// @param instead   What else the agent may do once the user has replied, added to what it is told where they
    ///                  sent a message instead; null for nothing more.
    /// @return The answer, trimmed: one suggested, or the user's own words; empty when the session can't show a
    /// form now, or the form would be too large to show (the agent then asks the user).
    /// @throws ToolRefusal if the user declined the form or gave no answer.
    public Optional<String> answer(final ToolCall call,
                                   final ToolCallContext context,
                                   final String action,
                                   final String intro,
                                   final String question,
                                   final List<String> suggested,
                                   final String instead) {
        return answer(call, context, action, intro, question, suggested, instead, suggested);
    }

    /// As [#answer(ToolCall, ToolCallContext, String, String, String, List, String)], the form keyed by what it asks
    /// about rather than by the answers it suggests, where those say what was read (a field's values, say): read again
    /// with another value seen, the call made again once the user has answered finds their answer under the same key,
    /// not a new form (otherwise survey_feed's source type field is asked again each time, its options listing two
    /// values of a field, then three).
    ///
    /// @param call      The call asking.
    /// @param context   The call's context.
    /// @param action    The tool asking, e.g. `survey_feed`.
    /// @param intro     What the form is about, its message.
    /// @param question  The question, its field's title.
    /// @param suggested The answers suggested, in the order shown.
    /// @param instead   What else the agent may do once the user has replied, or null.
    /// @param keyedBy   What the form is about (e.g. the names of the fields it offers), keying it in its call.
    /// @return The answer, trimmed: one suggested (as it was suggested when the user answered), or the user's own
    /// words; empty when the session can't show a form now, or the form would be too large to show.
    /// @throws ToolRefusal if the user declined the form or gave no answer.
    @SuppressWarnings("checkstyle:ParameterNumber")
    public Optional<String> answer(final ToolCall call,
                                   final ToolCallContext context,
                                   final String action,
                                   final String intro,
                                   final String question,
                                   final List<String> suggested,
                                   final String instead,
                                   final List<String> keyedBy) {
        return answer(call, context, action, intro, question, suggested, instead, keyedBy, Another.ANSWER);
    }

    /// As [#answer(ToolCall, ToolCallContext, String, String, String, String)], its last option, showing the box
    /// for the user's own answer, saying what the answer is, e.g. `Another date`.
    ///
    /// @param call      The call asking.
    /// @param context   The call's context.
    /// @param action    The tool asking, e.g. `promote_build`.
    /// @param intro     What the form is about, its message.
    /// @param question  The question, its field's title.
    /// @param suggested The answer suggested.
    /// @param another   The last option and its box's placeholder.
    /// @return The answer, trimmed: the suggested one, or the user's own words; empty when the session can't show a
    /// form now, or the form would be too large to show (the agent then asks the user).
    /// @throws ToolRefusal if the user declined the form or gave no answer.
    public Optional<String> answer(final ToolCall call,
                                   final ToolCallContext context,
                                   final String action,
                                   final String intro,
                                   final String question,
                                   final String suggested,
                                   final Another another) {
        return answer(call, context, action, intro, question, List.of(suggested), null, List.of(suggested), another);
    }

    /// As [#answer(ToolCall, ToolCallContext, String, String, String, List, String, List)], its last option, showing
    /// the box for the user's own answer, saying what the answer is, e.g. `Another field`.
    ///
    /// @param call      The call asking.
    /// @param context   The call's context.
    /// @param action    The tool asking, e.g. `survey_feed`.
    /// @param intro     What the form is about, its message.
    /// @param question  The question, its field's title.
    /// @param suggested The answers suggested, in the order shown.
    /// @param instead   What else the agent may do once the user has replied, or null.
    /// @param keyedBy   What the form is about, keying it in its call.
    /// @param another   The last option and its box's placeholder.
    /// @return The answer, trimmed: one suggested, or the user's own words; empty when the session can't show a
    /// form now, or the form would be too large to show.
    /// @throws ToolRefusal if the user declined the form or gave no answer.
    @SuppressWarnings("checkstyle:ParameterNumber")
    public Optional<String> answer(final ToolCall call,
                                   final ToolCallContext context,
                                   final String action,
                                   final String intro,
                                   final String question,
                                   final List<String> suggested,
                                   final String instead,
                                   final List<String> keyedBy,
                                   final Another another) {
        if (!context.userQuestions().canAsk()) {
            return Optional.empty();
        }
        final Map<String, Object> properties = new LinkedHashMap<>();
        // The answers suggested as options, the last showing a box for the user's own (never a box standing alone under
        // the options).
        ownAnswerChoice(properties, "answer", heading(question), suggested, another, true, false);
        final Map<String, Object> schema = new LinkedHashMap<>();
        schema.put("type", "object");
        schema.put("required", List.of("answer"));
        schema.put("properties", properties);
        final String digest = formDigest(action, question, keyedBy);
        final Optional<ElicitResult> asked = askShown(call, context, action, question, "answer-" + digest, intro,
                schema, instead);
        if (asked.isEmpty()) {
            return Optional.empty();
        }
        final ElicitResult answer = asked.get();
        final String given = answer.action() == ElicitResult.Action.ACCEPT
                ? ownAnswer(NullSafe.map(answer.content()), "answer", another.option(), false)
                : null;
        auditLogProvider.get().processed(context.session(), null, "answer", action + ": " + heading(question),
                NullSafe.isBlankString(given)
                        ? "declined"
                        : "answered: " + given, NullSafe.isNonBlankString(given));
        if (answer.action() == ElicitResult.Action.CANCEL) {
            // Closed or run out unanswered: not a refusal (taken for one, the same set of classifications would be put
            // to the user again).
            throw new ToolRefusal(notAgreed(heading(question), action, true));
        }
        if (NullSafe.isBlankString(given)) {
            throw new Declined("The user declined: " + heading(question));
        }
        return Optional.of(given);
    }

    // A form's key within its call, from what the form asks and offers (its questions, fields and choices), never its
    // message: the message may say live counts (e.g. a survey's "N values over M records" changes as a new stream comes
    // in between the ask and the call made again, so the form put aside would be missed and asked anew).
    private static String formDigest(final String action, final Object... asked) {
        final List<String> parts = new ArrayList<>();
        parts.add(action);
        for (final Object part : asked) {
            parts.add(listed(part));
        }
        return XsltCode.sha256(String.join("\n", parts)).substring(0, 16);
    }

    // A part of a form's key: a list (or map) as JSON when an item holds the ", " its plain form joins items with
    // (otherwise ["Stop, then read more"] and ["Stop", "then read more"] are one key), else as before (String.valueOf),
    // so a form asked and answered before the change is still found under its key.
    private static String listed(final Object part) {
        final Collection<?> items = part instanceof final Map<?, ?> map
                ? map.entrySet().stream().flatMap(entry -> Stream.of(entry.getKey(), entry.getValue())).toList()
                : part instanceof final Collection<?> collection
                        ? collection
                        : List.of();
        final boolean ambiguous = items.stream().anyMatch(item -> String.valueOf(item).contains(", "));
        if (!ambiguous) {
            return String.valueOf(part);
        }
        final Object strings = part instanceof final Map<?, ?> map
                ? map.entrySet().stream().map(entry -> List.of(String.valueOf(entry.getKey()),
                        String.valueOf(entry.getValue()))).toList()
                : items.stream().map(String::valueOf).toList();
        return "json:" + ToolJson.dumpsSortedKeys(strings);
    }

    // A form's key in the round it is asked in within its call: the first round's key as it is (so a form asked
    // before rounds were told apart is still found), a later round's its own. No '-' is added: the form's kind is
    // its key up to the last one (McpElicitations.formKind).
    private static String inRound(final String key, final int round) {
        return round <= 1
                ? key
                : key + ".round" + round;
    }

    // The form asked, or empty where it can't be shown: too large (e.g. a stand-ins form of a question for each of ~150
    // values, a hand-edit question naming every field of a wide mapping, a scope form of a field for each of 65 source
    // types), or the client couldn't show it. Shown, a form too large would be refused, stopping the call where the
    // user can never answer it; so it is asked in the chat instead, as when the session can't show forms, and kept as
    // not shown, so the next call takes the user's answer said there ([#takesChatAnswer]). A form shown for the
    // question since forgets it.
    private Optional<ElicitResult> askShown(final ToolCall call,
                                            final ToolCallContext context,
                                            final String action,
                                            final String question,
                                            final String key,
                                            final String message,
                                            final Map<String, Object> schema) {
        return askShown(call, context, action, question, key, message, schema, null);
    }

    // As above, with what else the agent may do where the user sent a message instead (null for nothing more).
    private Optional<ElicitResult> askShown(final ToolCall call,
                                            final ToolCallContext context,
                                            final String action,
                                            final String question,
                                            final String key,
                                            final String message,
                                            final Map<String, Object> schema,
                                            final String instead) {
        final String topic = topic(action, question);
        if (isPutAside(context.session(), topic)) {
            // Answered in the chat from now on: the form isn't shown again.
            LOGGER.debug(() -> LogUtil.message("Form for '{}' from {} not shown: the user put it aside for the chat",
                    heading(message, 80), action));
            return Optional.empty();
        }
        final String problem = ElicitationSchema.check(message, schema);
        if (problem != null) {
            notShownNow(context, action, topic, message, problem);
            return Optional.empty();
        }
        forget(context.session(), topic);
        forget(context.session(), topic + ASKED_IN_CHAT);
        final ElicitResult answer;
        try {
            answer = elicit(call, context, key, message, schema);
        } catch (final ToolRefusal e) {
            // Only a form that can never be shown is refused so (the client answered it with an error).
            notShownNow(context, action, topic, message, CLIENT_COULD_NOT_SHOW);
            return Optional.empty();
        }
        final Optional<String> sent = McpElicitations.sentInstead(answer);
        if (sent.isPresent()) {
            auditLogProvider.get().processed(context.session(), null, "answer", action + ": " + heading(question),
                    "put aside: the user sent a message instead", false);
            putAside(context.session(), topic);
            throw new ToolRefusal(McpElicitations.sentInsteadText(heading(question), action, sent.get(),
                    "Their answer to it is said in the chat now: once they've given it, call " + action + " again, "
                    + "which says how to pass it (its form isn't shown again)." + (instead == null
                            ? ""
                            : " " + instead.strip())));
        }
        return Optional.of(answer);
    }

    // A form shown, a message sent instead of answering it given back as it came (a CANCEL), the form not put aside:
    // null where it can't be shown now.
    private ElicitResult askShownAgain(final ToolCall call,
                                       final ToolCallContext context,
                                       final String action,
                                       final String message,
                                       final String key,
                                       final Map<String, Object> schema) {
        final String topic = topic(action, message);
        final String problem = ElicitationSchema.check(message, schema);
        if (problem != null) {
            notShownNow(context, action, topic, message, problem);
            return null;
        }
        forget(context.session(), topic);
        try {
            return elicit(call, context, key, message, schema);
        } catch (final ToolRefusal e) {
            notShownNow(context, action, topic, message, CLIENT_COULD_NOT_SHOW);
            return null;
        }
    }

    // The question's form put aside for the chat: its answer is taken as said there from now on, and the agent has
    // been told to ask the user it there (so a 'true' it passes later is the user's yes: [#wasAskedInChat]).
    private void putAside(final ToolSession session, final String topic) {
        final Instant now = Instant.now();
        remember(session, topic, new Unshown(PUT_ASIDE, now));
        remember(session, topic + ASKED_IN_CHAT, new Unshown("asked in the chat", now));
    }

    // True if the user put the question's form aside for the chat in the session, and it is kept still.
    private boolean isPutAside(final ToolSession session, final String topic) {
        final Unshown form = unshownFor(session, topic);
        return form != null && PUT_ASIDE.equals(form.problem());
    }

    private void notShownNow(final ToolCallContext context,
                             final String action,
                             final String topic,
                             final String message,
                             final String problem) {
        LOGGER.warn(() -> LogUtil.message("Form for '{}' from {} not shown, as {}: asked in the chat instead",
                heading(message, 80), action, problem));
        auditLogProvider.get().processed(context.session(), null, "choice", action + ": " + heading(message),
                "not asked in a form, as " + problem, false);
        remember(context.session(), topic, new Unshown(problem, Instant.now()));
    }

    /// @param context  The call's context.
    /// @param key      An editable value's key.
    /// @param proposed What the tool proposed.
    /// @return What the user settled on for it in the call's forms: their correction, else the proposal.
    public String edited(final ToolCallContext context, final String key, final String proposed) {
        return NullSafe.nonBlankStringElse(state(context).edits.get(key), proposed);
    }

    /// @param context The call's context.
    /// @return The values the user changed in the call's forms, by key.
    public Map<String, Change> changes(final ToolCallContext context) {
        return Map.copyOf(state(context).changes);
    }

    /// @param context The call's context.
    /// @param key     A question's key ([Request#withQuestion]).
    /// @return The option the user chose for it in the call's form, else empty (not asked).
    public Optional<String> chosen(final ToolCallContext context, final String key) {
        return Optional.ofNullable(state(context).chosen.get(key));
    }

    /// @param text A question.
    /// @return It as the heading of its answer: its first line, cut at a word near 150 characters.
    public static String heading(final String text) {
        return heading(text, HEADING_LIMIT);
    }

    /// @param text  A question.
    /// @param limit The most characters.
    /// @return Its first line, cut at a word near the limit.
    public static String heading(final String text, final int limit) {
        final String stripped = NullSafe.string(text).strip();
        final String first = stripped.isEmpty()
                ? ""
                : stripped.lines().findFirst().orElse("");
        return first.length() <= limit
                ? first
                : cutAtWord(first, limit) + "…";
    }

    /// The id of what a `needs_review` reply shows the user in the chat (a promotion's layout, an index template, the
    /// records kept as Unknown), which the call after the review passes back as reviewed. Otherwise promote_build can
    /// be called with reviewed=true from the start, its layout never shown before the approval form. What it shows
    /// changing since gives another id, so it is reviewed again.
    ///
    /// @param shown What the reply shows.
    /// @return Its review id.
    public static String reviewId(final String shown) {
        return XsltCode.sha256(shown).substring(0, 12);
    }

    /// @param reviewed What the call gave as reviewed.
    /// @param shown    What the reply shows.
    /// @return Whether reviewed is the review id of exactly this (true, or another's id, is not).
    public static boolean wasReviewed(final Object reviewed, final String shown) {
        return reviewed instanceof final String text && text.strip().toLowerCase(Locale.ROOT).equals(reviewId(shown));
    }

    /// @param reviewed What the call gave as reviewed, or null.
    /// @return What a `needs_review` reply says when reviewed was given but isn't its id; empty if none was given.
    public static String reviewNote(final Object reviewed) {
        if (reviewed == null || Boolean.FALSE.equals(reviewed) || "".equals(reviewed)) {
            return "";
        }
        return " reviewed takes the review_id of a needs_review reply, once the user has seen what it shows: "
               + (Boolean.TRUE.equals(reviewed) || "true".equalsIgnoreCase(String.valueOf(reviewed).strip())
                ? "true is not one."
                : "the one given was for something else, or what is shown has changed since: show this.");
    }

    private void ask(final ToolCall call,
                     final ToolCallContext context,
                     final Request request,
                     final String message,
                     final Map<String, Object> schema,
                     final CallState state) {
        final String kind = request.kind().word();
        final String digest = digest(request.action(), request.details(), request.binding(), request.options(),
                request.questions());
        final String key = kind + "-" + digest.substring(0, 16);
        final ElicitResult answer;
        try {
            answer = elicit(call, context, key, message, schema);
        } catch (final ToolRefusal e) {
            // Only a form that can never be shown is refused so (the client answered it with an error).
            refuseUnshown(context, request, CLIENT_COULD_NOT_SHOW);
            return;
        }
        final Optional<String> sent = McpElicitations.sentInstead(answer);
        if (sent.isPresent()) {
            // Never taken from the chat (the agent could agree for the user): asked in its form again once the user
            // says to go on.
            audit(context.session(), kind, request, "put aside: the user sent a message instead", false);
            throw new SentInstead(McpElicitations.sentInsteadText(request.summary(), request.action(), sent.get(),
                    "If they say to go on, call " + request.action() + " again: they are asked to agree in the form "
                    + "again."), sent.get());
        }
        final Map<String, Object> content = NullSafe.map(answer.content());
        final boolean accepted = answer.action() == ElicitResult.Action.ACCEPT;
        // With a value to edit or a question asked (and no yes or no), accepting the form is the confirmation;
        // otherwise its yes or no is.
        final boolean agreed = accepted && (!request.editable().isEmpty() || !request.questions().isEmpty()
                                            || isTrue(content.get("value")));
        final boolean unanswered = answer.action() == ElicitResult.Action.CANCEL;
        final Map<String, String> edits = settled(request.editable(), content);
        final Map<String, String> changed = new LinkedHashMap<>();
        edits.forEach((name, value) -> {
            if (!value.equals(request.editable().get(name).proposed())) {
                changed.put(name, value);
            }
        });
        audit(context.session(), kind, request, agreed
                ? "granted in a form" + (changed.isEmpty()
                        ? ""
                        : ", edited " + changed)
                : unanswered
                        ? "unanswered"
                        : "declined", agreed);
        if (!agreed) {
            throw new ToolRefusal(notAgreed(request.summary(), request.action(), unanswered));
        }
        state.edits.putAll(edits);
        request.options().forEach((name, option) -> {
            if (option.isList()) {
                state.ticks.put(name, tickedOf(option, content.get(name)));
            } else {
                state.options.put(name, content.get(name) == null
                        ? option.ticked()
                        : isTrue(content.get(name)));
            }
        });
        request.questions().forEach((name, question) -> {
            final String given = NullSafe.trim(NullSafe.get(content.get(name), String::valueOf));
            if (question.options().contains(given)) {
                state.chosen.put(name, given);
            } else if (!question.unchosen()) {
                state.chosen.put(name, question.options().getFirst());
            } else {
                // No option chosen for the user: unanswered stays unanswered.
                state.chosen.remove(name);
            }
        });
        changed.forEach((name, theirs) -> state.changes.put(name,
                new Change(request.editable().get(name).proposed(), theirs)));
    }

    // The values to edit are too many for one form (a field each): they are shown first, with the request's details (in
    // Stroom AI's chat right above the form; for a client over /mcp in a needs_showing result, the form asked on the
    // call made again with the same arguments: [#shown]), and the user confirms them in a short form, bound to what was
    // shown. To change one, the user says so in the chat and the call is made with it changed (which shows them again).
    // Forms fit, and what they can't hold is shown in the chat, shown first as every form's detail is.
    private void confirmShown(final ToolCall call,
                              final ToolCallContext context,
                              final Request request,
                              final CallState state) {
        final List<String> values = new ArrayList<>();
        request.editable().values().forEach(value -> values.add(value.title() + ": " + value.proposed()));
        final String shownId = reviewId(String.join("\n", values));
        final Map<String, Object> details = new LinkedHashMap<>(request.details());
        details.put("values proposed", new Listed(values));
        final Request confirming = new Request(request.kind(), request.action(), request.summary(), details,
                Map.of(), request.documents(), NullSafe.string(request.binding()) + "\nshown " + shownId,
                request.options(), request.questions(), request.shownByTable(),
                request.answers());
        final Map<String, Object> schema = schema(confirming);
        final String problem = ElicitationSchema.check(message(confirming), schema);
        if (problem != null) {
            refuseUnshown(context, request, problem);
            return;
        }
        ask(call, context, confirming, shown(call, context, confirming, " (" + values.size() + " values, too "
                + "many to edit in one form: if they want one changed, they say so in the chat, and you call with it "
                + "changed instead, which shows them again)"), schema, state);
    }

    // A form asked of the user. Over /mcp, a form already answered in this call when a later form's detail stopped it
    // ([#keepAnswers]) isn't asked again on the same call made again within ShownAgain.SHOWN_FRESH_MS: its answer is
    // taken, once. Each answer is kept with the call, for a stop to keep.
    private ElicitResult elicit(final ToolCall call,
                                final ToolCallContext context,
                                final String key,
                                final String message,
                                final Map<String, Object> schema) {
        final String form = answeredKey(call, key, message);
        if (!context.userQuestions().canShow() && keptFor(context.session(), form) instanceof final Answered kept) {
            forget(context.session(), form);
            if (ShownAgain.fresh(kept.at().toEpochMilli(), context.startedMs())) {
                LOGGER.debug(() -> LogUtil.message("Form '{}' of {} answered before the call stopped: not asked again",
                        heading(message, 80), call.name()));
                state(context).answered.put(form, kept.answer());
                return kept.answer();
            }
        }
        final ElicitResult answer = context.userQuestions().ask(call.name(), UserQuestions.formCallId(call.id(), key),
                message, schema);
        state(context).answered.put(form, answer);
        return answer;
    }

    /// Keeps the answers of the forms asked so far in a call that stops to show a later form's detail first
    /// ([ShownAgain#showFirst]), so the same call made again (the same tool and arguments, in the same session) within
    /// ShownAgain.SHOWN_FRESH_MS takes them, each once, rather than asking them again. Only a stopped call's answers
    /// are kept: a call that finishes keeps none.
    ///
    /// @param call    The call stopping.
    /// @param context Its context.
    void keepAnswers(final ToolCall call, final ToolCallContext context) {
        if (context.session() == null || context.userQuestions().canShow()) {
            return;
        }
        final Instant now = Instant.now();
        state(context).answered.forEach((form, answer) -> remember(context.session(), form, new Answered(answer,
                now)));
    }

    // Where a form's answer in a stopped call is kept: the call's tool and arguments, and the form.
    private static String answeredKey(final ToolCall call, final String key, final String message) {
        return ANSWERED + ShownAgain.argumentsDigest(call) + "\n" + call.name() + "\n" + key + "\n"
               + reviewId(message);
    }

    // A confirmation whose form can't be shown (too large however it is cut, or the client couldn't show it) is
    // refused: a confirmation is only ever given in a form, never said in the chat, so the agent can't approve for the
    // user. The refusal says why the form wasn't shown, not that no form can be shown here.
    private void refuseUnshown(final ToolCallContext context, final Request request, final String problem) {
        audit(context.session(), request.kind().word(), request, "refused: the form couldn't be shown, as "
                                                                 + problem, false);
        throw new ToolRefusal(notShown(problem) + ", so the user wasn't asked to agree and nothing was done: "
                              + request.summary() + " A confirmation is given only in a form, not in the chat, so "
                              + "don't repeat the call as it was. Tell the user what you were doing and why its form "
                              + "couldn't be shown, and ask them how to go on (e.g. doing it in smaller parts).");
    }

    // Why a form wasn't shown, as a tool's reply begins.
    private static String notShown(final String problem) {
        if (PUT_ASIDE.equals(problem)) {
            return "The form isn't shown again: the user put it aside for the chat (they sent a message instead of "
                   + "answering it, or wrote in it something that is none of its answers), so their answer is the "
                   + "one they say in the chat";
        }
        return CLIENT_COULD_NOT_SHOW.equals(problem)
                ? "The client couldn't show the form"
                : "The form was too large to show (" + problem + ")";
    }

    private static String topic(final String action, final String question) {
        return action + "\n" + heading(question);
    }

    private static String sessionKey(final ToolSession session) {
        return session.kind() + ":" + session.id();
    }

    private void remember(final ToolSession session, final String key, final Kept form) {
        synchronized (unshown) {
            unshown.computeIfAbsent(sessionKey(session), ignored -> new LinkedHashMap<>()).put(key, form);
            if (unshown.size() > SESSIONS_KEPT) {
                unshown.remove(unshown.keySet().iterator().next());
            }
        }
    }

    private void forget(final ToolSession session, final String key) {
        synchronized (unshown) {
            final Map<String, Kept> forms = unshown.get(sessionKey(session));
            if (forms != null) {
                forms.remove(key);
            }
        }
    }

    // What the session keeps under the key, if it is kept still.
    private Kept keptFor(final ToolSession session, final String key) {
        synchronized (unshown) {
            final Map<String, Kept> forms = unshown.get(sessionKey(session));
            final Kept form = forms == null
                    ? null
                    : forms.get(key);
            if (form != null && expired(form)) {
                forms.remove(key);
                return null;
            }
            return form;
        }
    }

    // The form not shown for the key in the session, if it is kept still.
    private Unshown unshownFor(final ToolSession session, final String key) {
        return keptFor(session, key) instanceof final Unshown form
                ? form
                : null;
    }

    private static boolean expired(final Kept form) {
        return form.at().plus(UNSHOWN_KEPT).isBefore(Instant.now());
    }

    /// Where the mark of a form's detail shown first over /mcp ([ShownAgain#showFirst], [ShownAgain#markShown]) is
    /// kept: the MCP session's own state ([#shownMarks(ToolSession, String)]) and, where the call names a build that
    /// has a record, the build's record too ([BuildRecords#shownMark]), so a call in another MCP session of the same
    /// build finds it (a client opening a session for each message would otherwise be stopped again each time). Read,
    /// the later of the two marks is given; one from the record has no [ShownAgain#ASKED_BY], whose call ids are the
    /// session's.
    ///
    /// @param call    The call showing the detail, or asking its form; its `build` argument names the build.
    /// @param context Its context.
    /// @param key     What tells the mark apart, e.g. the tool, a digest of the detail and of what its form asks.
    /// @return The marks of the key.
    ShownAgain.Marks shownMarks(final ToolCall call, final ToolCallContext context, final String key) {
        final ShownAgain.Marks inSession = shownMarks(context.session(), key);
        final String build = buildOf(call);
        if (build == null || buildRecordsProvider == null) {
            return inSession;
        }
        final String recordKey = reviewId(key);
        return new ShownAgain.Marks() {
            // The record's mark as last read, so a mark kept again unchanged (its asking call added) isn't written.
            private Map<String, Object> inRecord = Map.of();

            @Override
            public Map<String, Object> read() {
                inRecord = recordMark(build, recordKey);
                final Map<String, Object> session = inSession.read();
                return atOf(inRecord) > atOf(session)
                        ? inRecord
                        : session;
            }

            @Override
            public void keep(final Map<String, Object> mark) {
                inSession.keep(mark);
                if (mark.get(ShownAgain.AT) instanceof final Number at
                    && !(Objects.equals(mark.get(ShownAgain.DIGEST), inRecord.get(ShownAgain.DIGEST))
                         && at.longValue() == atOf(inRecord))) {
                    keepInRecord(build, recordKey, String.valueOf(mark.get(ShownAgain.DIGEST)), at.longValue());
                }
            }
        };
    }

    // The build a call names, or null.
    private static String buildOf(final ToolCall call) {
        return AbstractBuiltInTool.argsMap(call).get(BUILD_ARG) instanceof final String build
               && NullSafe.isNonBlankString(build)
                ? build
                : null;
    }

    // When a mark says its detail was shown, or 0 for none.
    private static long atOf(final Map<String, Object> mark) {
        return mark.get(ShownAgain.AT) instanceof final Number at
                ? at.longValue()
                : 0L;
    }

    // The mark kept in the build's record under the key: its digest and when it was shown, else empty.
    private Map<String, Object> recordMark(final String build, final String key) {
        try {
            final Map<String, Object> kept = buildRecordsProvider.get().shownMark(build, key);
            if (kept.get(ShownAgain.AT) instanceof final Number at && kept.get(ShownAgain.DIGEST) != null) {
                final Map<String, Object> out = new LinkedHashMap<>();
                out.put(ShownAgain.DIGEST, String.valueOf(kept.get(ShownAgain.DIGEST)));
                out.put(ShownAgain.AT, at.longValue());
                return out;
            }
        } catch (final RuntimeException e) {
            LOGGER.debug(() -> LogUtil.message("Couldn't read build {}'s shown mark {}: {}", build, key,
                    e.getMessage()));
        }
        return Map.of();
    }

    // Keeps the mark in the build's record, where it has one; the session keeps it all the same.
    private void keepInRecord(final String build, final String key, final String digest, final long atMs) {
        try {
            buildRecordsProvider.get().rememberShownMark(build, key, digest, atMs);
        } catch (final RuntimeException e) {
            LOGGER.debug(() -> LogUtil.message("Couldn't keep build {}'s shown mark {}: {}", build, key,
                    e.getMessage()));
        }
    }

    /// Where the mark of a form's detail shown first ([ShownAgain#showFirst]) is kept in the session's own state, with
    /// the forms not shown, so it never crosses into another session (every form shows its detail first, over /mcp
    /// too); a call naming a build keeps it in the build's record as well
    /// ([#shownMarks(ToolCall, ToolCallContext, String)]).
    ///
    /// @param session The session.
    /// @param key     What tells the mark apart, e.g. the tool, a digest of its arguments and one of the detail.
    /// @return The session's marks of the key.
    ShownAgain.Marks shownMarks(final ToolSession session, final String key) {
        final String kept = SHOWN_FIRST + key;
        return new ShownAgain.Marks() {
            @Override
            public Map<String, Object> read() {
                if (session == null || !(keptFor(session, kept) instanceof final ShownMark mark)) {
                    return Map.of();
                }
                final Map<String, Object> out = new LinkedHashMap<>();
                out.put(ShownAgain.DIGEST, mark.digest());
                out.put(ShownAgain.AT, mark.at().toEpochMilli());
                if (mark.askedBy() != null) {
                    out.put(ShownAgain.ASKED_BY, mark.askedBy());
                }
                return out;
            }

            @Override
            public void keep(final Map<String, Object> mark) {
                if (session != null && mark.get(ShownAgain.AT) instanceof final Number at) {
                    remember(session, kept, new ShownMark(String.valueOf(mark.get(ShownAgain.DIGEST)),
                            NullSafe.get(mark.get(ShownAgain.ASKED_BY), String::valueOf),
                            Instant.ofEpochMilli(at.longValue())));
                }
            }
        };
    }

    // With a value to edit, the form is just that field, prefilled: accepting it confirms (clients step through
    // fields one at a time, so a yes or no beside it would be a second prompt).
    private static Map<String, Object> schema(final Request request) {
        final Map<String, Object> properties = new LinkedHashMap<>();
        final Map<String, Object> schema = new LinkedHashMap<>();
        // The fields the user must answer.
        final List<String> required = new ArrayList<>();
        schema.put("type", "object");
        if (request.editable().isEmpty() && request.questions().isEmpty()) {
            final Map<String, Object> field = new LinkedHashMap<>();
            field.put("type", "boolean");
            // A short title and no description: the form's message says what is agreed, never repeated here (otherwise
            // the summary is the field's title and its description too).
            field.put("title", request.kind() == Kind.APPROVAL
                    ? APPROVE
                    : CONFIRM);
            if (request.answers() != null) {
                // Read by Stroom AI's chat, which shows the two answers as buttons; other clients ignore them.
                field.put(AGREE_KEY, request.answers().agree());
                field.put(DECLINE_KEY, request.answers().decline());
            }
            properties.put("value", field);
            required.add("value");
            request.options().forEach((name, option) -> properties.put(name, optionField(option)));
        } else if (!request.editable().isEmpty()) {
            request.editable().forEach((name, editable) -> {
                if (editable.isSuggested()) {
                    // The answers as options (buttons in Stroom AI's chat), the last showing a box for the user's own
                    // words (never a box standing alone under them). One the user must give.
                    ownAnswerChoice(properties, name, editable.title(), editable.suggested(),
                            editable.anotherShown(), !editable.proposed().isEmpty(), editable.another() != null);
                    required.add(name);
                    return;
                }
                final Map<String, Object> field = new LinkedHashMap<>();
                field.put("type", "string");
                field.put("title", editable.title());
                FormPlaceholders.put(field, editable.placeholderShown());
                // Prefilled with the proposal, which the field's description doesn't repeat.
                field.put("default", editable.proposed());
                field.put("description", PROPOSAL_STANDS);
                properties.put(name, field);
            });
        }
        // Each question a choice, its recommended option first and chosen where the user picks none, unless it is
        // one they must answer. Asked before any value to edit, as the choice can decide what the values may be (the
        // cluster an index doc is made on, which says which index names are free there).
        final Map<String, Object> asked = new LinkedHashMap<>();
        request.questions().forEach((name, question) -> {
            final Map<String, Object> field = new LinkedHashMap<>();
            field.put("type", "string");
            field.put("title", heading(question.text()));
            if (NullSafe.isNonBlankString(question.detail())) {
                field.put("description", heading(question.detail(), DESCRIPTION_LIMIT));
            }
            field.put("enum", List.copyOf(question.options()));
            if (question.unchosen()) {
                // A question with no option chosen for the user is one they must answer.
                required.add(name);
            } else {
                field.put("default", question.options().getFirst());
            }
            asked.put(name, field);
        });
        asked.putAll(properties);
        if (!required.isEmpty()) {
            schema.put("required", List.copyOf(required));
        }
        schema.put("properties", asked);
        return schema;
    }

    // A choice beside agreeing: a yes or no, or a tick list of several values (an array of its choices, those
    // starting ticked its default, at least one to be left ticked).
    private static Map<String, Object> optionField(final Option option) {
        final Map<String, Object> field = new LinkedHashMap<>();
        if (option.isList()) {
            final Map<String, Object> items = new LinkedHashMap<>();
            items.put("type", "string");
            items.put("enum", option.choices());
            field.put("type", "array");
            field.put("title", option.title());
            field.put("items", items);
            field.put("minItems", 1);
            field.put("default", option.chosen());
        } else {
            field.put("type", "boolean");
            field.put("title", option.title());
            field.put("default", option.ticked());
        }
        return field;
    }

    // A tick list's answer: the choices ticked, in the order offered; as it started where the form gave no list, or
    // a list with none of its choices.
    private static List<String> tickedOf(final Option option, final Object answer) {
        if (!(answer instanceof final Collection<?> given)) {
            return option.chosen();
        }
        final Set<String> said = given.stream()
                .map(value -> NullSafe.trim(String.valueOf(value)))
                .collect(Collectors.toSet());
        final List<String> ticked = option.choices().stream()
                .filter(said::contains)
                .toList();
        return ticked.isEmpty()
                ? option.chosen()
                : ticked;
    }

    // Each editable value as answered, or the proposal where the answer is empty.
    private static Map<String, String> settled(final Map<String, Editable> editable, final Map<String, Object> answer) {
        final Map<String, String> settled = new LinkedHashMap<>();
        editable.forEach((name, value) -> settled.put(name, NullSafe.nonBlankStringElse(value.isSuggested()
                ? ownAnswer(answer, name, value.anotherShown().option(), value.another() != null)
                : NullSafe.trim(answer.get(name) == null
                        ? null
                        : String.valueOf(answer.get(name))), value.proposed())));
        return settled;
    }

    // A question offering answers to choose, put in a form's properties: a choice of the answers and, last,
    // [#ANOTHER_ANSWER], which shows the box for the user's own words under it ([#TYPED_FOR]), as the EventSource
    // forms' "Another value" does; the first answer chosen to start, unless none is chosen for the user. Where the
    // box is required for its option, it says so (required_for), so a client can't send the option with it empty.
    private static void ownAnswerChoice(final Map<String, Object> properties,
                                        final String key,
                                        final String title,
                                        final List<String> answers,
                                        final Another another,
                                        final boolean firstChosen,
                                        final boolean typedRequired) {
        final List<String> options = new ArrayList<>(answers);
        options.remove(another.option());
        options.add(another.option());
        final Map<String, Object> choice = new LinkedHashMap<>();
        choice.put("type", "string");
        choice.put("title", title);
        if (firstChosen) {
            choice.put("default", options.getFirst());
        }
        choice.put("oneOf", options.stream().map(option -> openChoice(option, null)).toList());
        properties.put(key, choice);
        final Map<String, Object> typed = new LinkedHashMap<>();
        typed.put("type", "string");
        typed.put("title", another.option());
        FormPlaceholders.put(typed, another.placeholder());
        final Map<String, Object> typedFor = new LinkedHashMap<>();
        typedFor.put("field", key);
        typedFor.put("options", List.of(another.option()));
        if (typedRequired) {
            typedFor.put("required_for", List.of(another.option()));
        }
        typed.put(TYPED_FOR, typedFor);
        properties.put(key + TYPED_SUFFIX, typed);
    }

    // The answer to a question of [#ownAnswerChoice]: the user's own words where they chose its last option (or
    // chose nothing and typed), else the answer chosen, which a client showing the choice as a text box may hold the
    // user's own words in; null for none. Where the last option is an answer of its own (Give corrections, say), it
    // chosen with its box empty is that option, never none (which may stand for the proposal).
    private static String ownAnswer(final Map<String, Object> content,
                                    final String key,
                                    final String another,
                                    final boolean anotherAnswers) {
        final String chosen = NullSafe.trim(NullSafe.get(content.get(key), String::valueOf));
        final String typed = NullSafe.trim(NullSafe.get(content.get(key + TYPED_SUFFIX), String::valueOf));
        if (another.equals(chosen) || NullSafe.isBlankString(chosen)) {
            if (NullSafe.isNonBlankString(typed)) {
                return typed;
            }
            return anotherAnswers && another.equals(chosen)
                    ? chosen
                    : null;
        }
        return chosen;
    }

    /// What the agent is told when a form wasn't accepted. A form closed or run out without an answer (cancel) is not
    /// the user declining: Stroom answers cancel when its form expires, and an agent may take 'did not agree' for a
    /// refusal.
    ///
    /// @param summary    What the user was asked to agree to.
    /// @param action     The tool.
    /// @param unanswered True if the form was closed or ran out unanswered.
    /// @return What the agent is told.
    static String notAgreed(final String summary, final String action, final boolean unanswered) {
        if (unanswered) {
            return "No answer yet to: " + summary + ". The form was closed or ran out before the user answered; "
                   + "they didn't decline, and nothing was done. When the user is back, call " + action + " again "
                   + "with the same arguments: they are asked again.";
        }
        return "The user did not agree to: " + summary;
    }

    private static String digest(final String action,
                                 final Map<String, Object> details,
                                 final String binding,
                                 final Map<String, Option> options,
                                 final Map<String, Question> questions) {
        final List<Object> request = new ArrayList<>();
        request.add(action);
        request.add(NullSafe.map(details));
        if (binding != null) {
            request.add(binding);
        }
        if (!NullSafe.isEmptyMap(options)) {
            // Only a request with a choice: the others' forms keep their ids.
            final Map<String, Object> offered = new LinkedHashMap<>();
            options.forEach((name, option) -> offered.put(name, option.title() + "=" + (option.isList()
                    ? option.choices() + "/" + option.chosen()
                    : option.ticked())));
            request.add(offered);
        }
        if (!NullSafe.isEmptyMap(questions)) {
            // Only a request with a question: the others' forms keep their ids.
            final Map<String, Object> asked = new LinkedHashMap<>();
            questions.forEach((name, question) -> asked.put(name, question.text() + "=" + question.options()));
            request.add(asked);
        }
        return XsltCode.sha256(ToolJson.dumpsSortedKeys(request));
    }

    private void audit(final ToolSession session,
                       final String kind,
                       final Request request,
                       final String outcome,
                       final boolean success) {
        auditLogProvider.get().processed(session, null, kind, request.action() + ": " + request.summary(), outcome,
                success);
    }

    private CallState state(final ToolCallContext context) {
        // By the call: a titled context (ToolCallContext.formTitled) is the same call's.
        return calls.computeIfAbsent(context.identity(), ignored -> new CallState());
    }

    private static boolean isTrue(final Object value) {
        return Boolean.TRUE.equals(value) || "true".equalsIgnoreCase(String.valueOf(value));
    }

    // The summary with each document it names in quotes a link.
    private static String linked(final String summary, final List<DocRef> documents) {
        String out = summary;
        for (final DocRef docRef : documents) {
            final String quoted = "'" + docRef.getName() + "'";
            final int at = out.indexOf(quoted);
            if (NullSafe.isNonBlankString(docRef.getName()) && at >= 0) {
                out = out.substring(0, at) + "'" + docLink(docRef) + "'" + out.substring(at + quoted.length());
            }
        }
        return out;
    }

    // A link that opens the document, as the chat's answers write one.
    private static String docLink(final DocRef docRef) {
        final StringBuilder name = new StringBuilder();
        for (final char c : docRef.getName().toCharArray()) {
            if ("\\`*_[]()<>#!|~".indexOf(c) >= 0) {
                name.append('\\');
            }
            name.append(c);
        }
        return "[" + name + "](?action=open-doc&docType=" + docRef.getType() + "&docUuid=" + docRef.getUuid() + ")";
    }

    // A detail's value on one line: a list's items separated by commas, runs of white space a single space.
    private static String oneLine(final Object value) {
        final String raw;
        if (value instanceof final Collection<?> collection) {
            raw = String.join(", ", collection.stream().map(ToolText::str).toList());
        } else {
            raw = ToolText.str(value);
        }
        return String.join(" ", raw.strip().split("\\s+"));
    }

    // The text cut at the last word break before the limit, without a trailing ',', ';' or ':'.
    private static String cutAtWord(final String text, final int limit) {
        final String cut = text.substring(0, limit);
        final int space = cut.lastIndexOf(' ');
        String word = space < 0
                ? cut
                : cut.substring(0, space);
        while (!word.isEmpty() && ",;:".indexOf(word.charAt(word.length() - 1)) >= 0) {
            word = word.substring(0, word.length() - 1);
        }
        return word;
    }


    // --------------------------------------------------------------------------------


    /// The kinds of request.
    public enum Kind {
        /// The key details of a change, e.g. a feed's name.
        CONFIRMATION("confirmation"),
        /// A risky action, e.g. a promotion.
        APPROVAL("approval");

        private final String word;

        Kind(final String word) {
            this.word = word;
        }

        /// @return The kind as the audit log names it, e.g. `confirmation`.
        public String word() {
            return word;
        }
    }

    /// A value the user may correct in the form itself.
    ///
    /// @param title     Its field's title, e.g. `Feed name`.
    /// @param proposed  The tool's proposal, e.g. `ACME-VPN-V1.0`, standing where the user leaves the field empty;
    ///                  empty for none (several answers suggested, one of which, or their own, the user must give).
    /// @param suggested The answers offered to choose (buttons in Stroom AI's chat), with a box under them for the
    ///                  user's own words; empty if the proposal fills the field, to accept or change.
    /// @param placeholder Its field's placeholder ([FormPlaceholders]); null for one made from its proposal and title.
    /// @param another     The option of the answers suggested that shows the box for the user's own words, its box
    ///                    required when it is chosen (e.g. `Give corrections`); null for [#ANOTHER_ANSWER], its box
    ///                    showing the placeholder.
    public record Editable(String title, String proposed, List<String> suggested, String placeholder,
                           Another another) {

        /// @param title       Its field's title.
        /// @param proposed    The tool's proposal, or empty for none.
        /// @param suggested   The answers offered to choose, or empty.
        /// @param placeholder Its field's placeholder, or null.
        /// @param another     The option showing the box for the user's own words, or null for [#ANOTHER_ANSWER].
        public Editable {
            proposed = NullSafe.string(proposed);
            suggested = List.copyOf(NullSafe.list(suggested));
        }

        /// A value whose box for the user's own words is under [#ANOTHER_ANSWER].
        ///
        /// @param title       Its field's title.
        /// @param proposed    The tool's proposal, or empty for none.
        /// @param suggested   The answers offered to choose, or empty.
        /// @param placeholder Its field's placeholder, or null.
        public Editable(final String title, final String proposed, final List<String> suggested,
                        final String placeholder) {
            this(title, proposed, suggested, placeholder, null);
        }

        /// A value whose field's placeholder is made from its proposal and title.
        ///
        /// @param title     Its field's title.
        /// @param proposed  The tool's proposal, or empty for none.
        /// @param suggested The answers offered to choose, or empty.
        public Editable(final String title, final String proposed, final List<String> suggested) {
            this(title, proposed, suggested, null);
        }

        /// A value whose proposal fills its field.
        ///
        /// @param title    Its field's title.
        /// @param proposed The tool's proposal.
        public Editable(final String title, final String proposed) {
            this(title, proposed, List.of());
        }

        /// @return Its field's placeholder: as given, else the user's own answer beside answers suggested, else its
        /// proposal as the example and its title as what it is for (e.g. `ACME-VPN-V1.0 (feed name)`).
        public String placeholderShown() {
            if (placeholder != null) {
                return placeholder;
            }
            return isSuggested()
                    ? FormPlaceholders.of(null, "your answer")
                    : FormPlaceholders.of(proposed, FormPlaceholders.purposeOf(title));
        }

        /// @return True if answers are offered to choose, with a box for the user's own words.
        public boolean isSuggested() {
            return !suggested.isEmpty();
        }

        /// @return The option of the answers suggested showing the box for the user's own words: as given, else
        /// [#ANOTHER_ANSWER] with [#placeholderShown()].
        public Another anotherShown() {
            return another != null
                    ? another
                    : new Another(ANOTHER_ANSWER, placeholderShown());
        }
    }

    /// A value the user changed in a form.
    ///
    /// @param proposed What the tool proposed.
    /// @param theirs   What the user settled on.
    public record Change(String proposed, String theirs) {

    }

    /// The last option of a question offering answers to choose, showing the box for the user's own answer (never a
    /// text box standing alone under the options).
    ///
    /// @param option      The option, saying what the user's own answer is, e.g. `Another date`.
    /// @param placeholder Its box's placeholder ([FormPlaceholders]), e.g. `yyyy-MM-dd (another date)`.
    public record Another(String option, String placeholder) {

        /// Another answer, of any kind.
        public static final Another ANSWER = new Another(ANOTHER_ANSWER, ANOTHER_ANSWER);
    }

    /// A choice the user makes in an approval or confirmation beside agreeing to it, e.g. whether promotion tidies
    /// up after itself, or a tick list of several, e.g. a dashboard's columns.
    ///
    /// @param title   Its field's title.
    /// @param ticked  True if it starts ticked (for a tick list, if any of its choices does).
    /// @param choices What a tick list offers, in the order shown; none for a single choice.
    /// @param chosen  Those of a tick list's choices that start ticked.
    public record Option(String title, boolean ticked, List<String> choices, List<String> chosen) {

        /// @param title   Its field's title.
        /// @param ticked  True if it starts ticked (for a tick list, if any of its choices does).
        /// @param choices What a tick list offers, in the order shown; none for a single choice.
        /// @param chosen  Those of a tick list's choices that start ticked.
        public Option {
            choices = List.copyOf(NullSafe.list(choices));
            chosen = List.copyOf(NullSafe.list(chosen));
        }

        /// @param title  Its field's title.
        /// @param ticked True if it starts ticked.
        public Option(final String title, final boolean ticked) {
            this(title, ticked, List.of(), List.of());
        }

        /// @return True for a tick list ([Request#withTicks]), one field of several choices; false for a single
        /// choice.
        public boolean isList() {
            return !choices.isEmpty();
        }
    }

    /// A question asked with [#chooseEach].
    ///
    /// @param text    The question, short enough to be its field's heading whole.
    /// @param options Its options, the recommended one first.
    /// @param detail  What the question is about, said under it, or null: where saying it in the question would make
    ///                the heading too long to show whole.
    public record Question(String text, List<String> options, String detail, boolean unchosen) {

        /// A question with nothing said under it, its first option chosen where the user picks none.
        ///
        /// @param text    The question.
        /// @param options Its options, the recommended one first.
        public Question(final String text, final List<String> options) {
            this(text, options, null, false);
        }

        /// A question with its detail said under it, its first option chosen where the user picks none.
        ///
        /// @param text    The question.
        /// @param options Its options, the recommended one first.
        /// @param detail  What is said under it, or null.
        public Question(final String text, final List<String> options, final String detail) {
            this(text, options, detail, false);
        }

        /// A question with no option chosen for the user: they must pick one (the timeline roles, say, as for the
        /// wrapper question).
        ///
        /// @param text    The question.
        /// @param options Its options, in the order shown.
        /// @return The question.
        public static Question unchosen(final String text, final List<String> options) {
            return new Question(text, options, null, true);
        }
    }

    /// A question asked with [#chooseOrTypeEach].
    ///
    /// @param text       The question.
    /// @param options    Its options, the proposal first.
    /// @param other      The last option: to answer another way, in the text field under it, e.g. `another folder
    ///                   (type it)`.
    /// @param typedTitle The text field's title, saying what to type there.
    /// @param notes      What the form says of an option beside its label, by its label; none for most.
    /// @param revealing   The options beside [#other] whose typed text adds to them (e.g. a header's fallback), so
    ///                    the text field is shown for them too.
    /// @param description The fuller question shown on the form's page for it, 1 to 3 short plain sentences (forms are
    ///                    paged, the [#text] a short tab label); null for none.
    /// @param atLeastOne  The set of questions it belongs to, at least one of which must be answered other than by
    ///                    [Consent#LEAVE_OUT] (e.g. `Device`); null for none.
    /// @param targets     What a value typed for [#other] may be (e.g. which of Device's values), chosen beside the
    ///                    text field ([Consent#TARGET_SUFFIX]); null for none.
    /// @param placeholder The text field's placeholder ([FormPlaceholders]): an example then what it is for; null for
    ///                    the first bare value of its options' notes and its title.
    public record OpenQuestion(String text,
                               List<String> options,
                               String other,
                               String typedTitle,
                               Map<String, OptionNote> notes,
                               List<String> revealing,
                               String description,
                               String atLeastOne,
                               Targets targets,
                               String placeholder) {

        /// @param text        The question.
        /// @param options     Its options, the proposal first.
        /// @param other       The last option: to answer another way, typed.
        /// @param typedTitle  The text field's title.
        /// @param notes       What the form says of an option, by its label, or null for none.
        /// @param revealing   The options beside `other` that show the text field, or null for none.
        /// @param description The fuller question shown on its page, or null.
        /// @param atLeastOne  The set it belongs to, or null.
        /// @param targets     What a value typed for `other` may be, or null.
        /// @param placeholder The text field's placeholder, or null.
        public OpenQuestion {
            notes = NullSafe.map(notes);
            revealing = NullSafe.list(revealing);
        }

        /// A question whose text field's placeholder is made from its notes and title.
        ///
        /// @param text        The question.
        /// @param options     Its options, the proposal first.
        /// @param other       The last option: to answer another way, typed.
        /// @param typedTitle  The text field's title.
        /// @param notes       What the form says of an option, by its label, or null for none.
        /// @param revealing   The options beside `other` that show the text field, or null for none.
        /// @param description The fuller question shown on its page, or null.
        /// @param atLeastOne  The set it belongs to, or null.
        /// @param targets     What a value typed for `other` may be, or null.
        public OpenQuestion(final String text,
                            final List<String> options,
                            final String other,
                            final String typedTitle,
                            final Map<String, OptionNote> notes,
                            final List<String> revealing,
                            final String description,
                            final String atLeastOne,
                            final Targets targets) {
            this(text, options, other, typedTitle, notes, revealing, description, atLeastOne, targets, null);
        }

        /// @param shown The text field's placeholder ([FormPlaceholders]), e.g. `Production (written where the
        ///              Environment header is missing)`.
        /// @return The question with it.
        public OpenQuestion withPlaceholder(final String shown) {
            return new OpenQuestion(text, options, other, typedTitle, notes, revealing, description, atLeastOne,
                    targets, shown);
        }

        /// A question whose typed value has one target, its own.
        ///
        /// @param text        The question.
        /// @param options     Its options, the proposal first.
        /// @param other       The last option: to answer another way, typed.
        /// @param typedTitle  The text field's title.
        /// @param notes       What the form says of an option, by its label, or null for none.
        /// @param revealing   The options beside `other` that show the text field, or null for none.
        /// @param description The fuller question shown on its page, or null.
        /// @param atLeastOne  The set it belongs to, or null.
        public OpenQuestion(final String text,
                            final List<String> options,
                            final String other,
                            final String typedTitle,
                            final Map<String, OptionNote> notes,
                            final List<String> revealing,
                            final String description,
                            final String atLeastOne) {
            this(text, options, other, typedTitle, notes, revealing, description, atLeastOne, null);
        }

        /// A question whose options carry no notes, its text field shown for `other` only.
        ///
        /// @param text       The question.
        /// @param options    Its options, the proposal first.
        /// @param other      The last option: to answer another way, typed.
        /// @param typedTitle The text field's title.
        public OpenQuestion(final String text, final List<String> options, final String other,
                            final String typedTitle) {
            this(text, options, other, typedTitle, Map.of(), List.of(), null, null, null);
        }
    }


    /// What a value typed for an open question's [OpenQuestion#other] may be, chosen beside its text field (for
    /// Device's values, say: one "Another value" in place of an option for each).
    ///
    /// @param title  The choice's title.
    /// @param labels Each target's label, by its value, the proposal first.
    public record Targets(String title, Map<String, String> labels) {

        /// @param title  The choice's title.
        /// @param labels Each target's label, by its value, the proposal first.
        public Targets {
            labels = Collections.unmodifiableMap(new LinkedHashMap<>(labels));
        }
    }


    /// What an open question's form says of an option beside its label.
    ///
    /// @param description A one-line reason, or null.
    /// @param source      Where it comes from: `records`, `header` or `suggested`; or null.
    /// @param value       Its bare value, to show as a chip, or null.
    /// @param needsText   True where, chosen, it needs the typed text (it shows the typed box, as
    ///                    [OpenQuestion#other] does); false where it takes none or optional text.
    public record OptionNote(String description, String source, String value, boolean needsText) {

        /// A note of an option needing no typed text.
        ///
        /// @param description A one-line reason, or null.
        /// @param source      Where it comes from, or null.
        /// @param value       Its bare value, or null.
        public OptionNote(final String description, final String source, final String value) {
            this(description, source, value, false);
        }
    }


    /// The answer to an [OpenQuestion] ([#chooseAndTypeEach]).
    ///
    /// @param chosen The option chosen: one of its options, or its [OpenQuestion#other].
    /// @param typed  What the user typed, trimmed; blank when nothing.
    /// @param target Which of its [OpenQuestion#targets] the typed value is for; null where it has none.
    public record OpenAnswer(String chosen, String typed, String target) {

        /// An answer with no target.
        ///
        /// @param chosen The option chosen.
        /// @param typed  What the user typed, trimmed; blank when nothing.
        public OpenAnswer(final String chosen, final String typed) {
            this(chosen, typed, null);
        }
    }

    /// What a tool asks the user to agree to.
    ///
    /// @param kind     A confirmation or an approval.
    /// @param action   The tool, e.g. `create_feed`.
    /// @param summary  What the user agrees to, in a line, e.g. `Create feed 'ACME-VPN-V1.0'`.
    /// @param details  Its details, e.g. `{"feed name": "ACME-VPN-V1.0"}`.
    /// @param editable  The values the user may correct in the form, by key.
    /// @param documents The documents it names (in quotes in the summary, or as a detail's value), which its form
    ///                  links to open them; not part of what is agreed to.
    /// @param binding   What the answer is bound to beyond the details, not shown in the form (the review id of what
    ///                  the chat showed), or null: a changed one asks again.
    /// @param options   The choices the user makes in the form beside agreeing (a form with no value to edit), by
    ///                  key ([Consent#option]).
    /// @param questions The questions asked in the form beside agreeing, each a choice of its options, by key
    ///                  ([Consent#chosen]).
    /// @param shownByTable The keys of the details that only point at what the tool's own table shows (the rows
    ///                  "in the chat", the document the table links): left out where the details are joined under
    ///                  that table ([Consent#withDetails]), kept where they are shown on their own.
    /// @param answers   The words of the form's two answers ([#withAnswers]), or null for its usual tick to agree.
    public record Request(Kind kind,
                          String action,
                          String summary,
                          Map<String, Object> details,
                          Map<String, Editable> editable,
                          List<DocRef> documents,
                          String binding,
                          Map<String, Option> options,
                          Map<String, Question> questions,
                          Set<String> shownByTable,
                          Answers answers) {

        /// @param kind      A confirmation or an approval.
        /// @param action    The tool.
        /// @param summary   What the user agrees to.
        /// @param details   Its details.
        /// @param editable  The values the user may correct in the form.
        /// @param documents The documents it names, which its form links.
        /// @param binding   What the answer is bound to beyond the details, not shown, or null.
        /// @param options   The choices made in the form beside agreeing, by key.
        /// @param questions The questions asked in the form beside agreeing, by key.
        /// @param shownByTable The keys of the details only pointing at what the tool's own table shows.
        /// @param answers   The words of the form's two answers, or null.
        public Request {
            Objects.requireNonNull(kind, "kind");
            Objects.requireNonNull(action, "action");
            summary = NullSafe.string(summary);
            details = Collections.unmodifiableMap(new LinkedHashMap<>(NullSafe.map(details)));
            editable = Collections.unmodifiableMap(new LinkedHashMap<>(NullSafe.map(editable)));
            documents = List.copyOf(NullSafe.list(documents));
            options = Collections.unmodifiableMap(new LinkedHashMap<>(NullSafe.map(options)));
            questions = Collections.unmodifiableMap(new LinkedHashMap<>(NullSafe.map(questions)));
            shownByTable = Set.copyOf(NullSafe.set(shownByTable));
        }

        /// A request with no detail only pointing at a table.
        ///
        /// @param kind      A confirmation or an approval.
        /// @param action    The tool.
        /// @param summary   What the user agrees to.
        /// @param details   Its details.
        /// @param editable  The values the user may correct in the form.
        /// @param documents The documents it names, which its form links.
        /// @param binding   What the answer is bound to beyond the details, not shown, or null.
        /// @param options   The choices made in the form beside agreeing, by key.
        /// @param questions The questions asked in the form beside agreeing, by key.
        public Request(final Kind kind,
                       final String action,
                       final String summary,
                       final Map<String, Object> details,
                       final Map<String, Editable> editable,
                       final List<DocRef> documents,
                       final String binding,
                       final Map<String, Option> options,
                       final Map<String, Question> questions) {
            this(kind, action, summary, details, editable, documents, binding, options, questions, Set.of(), null);
        }

        /// A request whose form has its usual tick to agree.
        ///
        /// @param kind         A confirmation or an approval.
        /// @param action       The tool.
        /// @param summary      What the user agrees to.
        /// @param details      Its details.
        /// @param editable     The values the user may correct in the form.
        /// @param documents    The documents it names, which its form links.
        /// @param binding      What the answer is bound to beyond the details, not shown, or null.
        /// @param options      The choices made in the form beside agreeing, by key.
        /// @param questions    The questions asked in the form beside agreeing, by key.
        /// @param shownByTable The keys of the details only pointing at what the tool's own table shows.
        public Request(final Kind kind,
                       final String action,
                       final String summary,
                       final Map<String, Object> details,
                       final Map<String, Editable> editable,
                       final List<DocRef> documents,
                       final String binding,
                       final Map<String, Option> options,
                       final Map<String, Question> questions,
                       final Set<String> shownByTable) {
            this(kind, action, summary, details, editable, documents, binding, options, questions, shownByTable,
                    null);
        }

        /// @param keys The keys of the details that only point at what the tool's own table shows, e.g. the set
        ///             "in the chat" or the document the table's first line links.
        /// @return This request, those details left out where they are joined under that table (e.g. "Event types: the
        /// 6 event types in the chat, as they are" and "Every row: <source notes>" under the catalogue's table, whose
        /// first line links the source notes).
        public Request withShownByTable(final String... keys) {
            final Set<String> more = new HashSet<>(shownByTable);
            more.addAll(Arrays.asList(keys));
            return new Request(kind, action, summary, details, editable, documents, binding, options, questions,
                    more, answers);
        }

        /// @param action  The tool.
        /// @param summary What the user confirms.
        /// @param details Its details.
        /// @return A confirmation.
        public static Request confirmation(final String action,
                                           final String summary,
                                           final Map<String, Object> details) {
            return new Request(Kind.CONFIRMATION, action, summary, details, Map.of(), List.of(), null, Map.of(),
                    Map.of());
        }

        /// @param action  The tool.
        /// @param summary What the user approves.
        /// @param details Its details.
        /// @return An approval.
        public static Request approval(final String action,
                                       final String summary,
                                       final Map<String, Object> details) {
            return new Request(Kind.APPROVAL, action, summary, details, Map.of(), List.of(), null, Map.of(),
                    Map.of());
        }

        /// @param key      The value's key, e.g. `name`.
        /// @param title    Its field's title, e.g. `Feed name`.
        /// @param proposed The proposal.
        /// @return This request, with the value editable in its form.
        public Request withEditable(final String key, final String title, final String proposed) {
            final Map<String, Editable> more = new LinkedHashMap<>(editable);
            more.put(key, new Editable(title, proposed));
            return new Request(kind, action, summary, details, more, documents, binding, options, questions,
                    shownByTable, answers);
        }

        /// @param key      The value's key, e.g. `amendments`.
        /// @param title    Its field's title, e.g. `Accept all 6 event types, or type your amendments`.
        /// @param proposed The proposal, offered as an answer to choose, e.g. `Accept all 6 event types`.
        /// @return This request, with the value answered in its form by choosing the proposal (a button in Stroom
        /// AI's chat) or typing the user's own words; left empty, the proposal stands.
        public Request withSuggested(final String key, final String title, final String proposed) {
            final Map<String, Editable> more = new LinkedHashMap<>(editable);
            more.put(key, new Editable(title, proposed, List.of(proposed)));
            return new Request(kind, action, summary, details, more, documents, binding, options, questions,
                    shownByTable, answers);
        }

        /// @param key       The value's key, e.g. `timeline_roles`.
        /// @param title     Its field's title, the question, e.g. `Timeline roles for the event types above?`.
        /// @param suggested The answers offered to choose, in the order shown, e.g. `Accept the proposed roles`.
        /// @return This request, with the value answered in its form by choosing one of the answers (buttons in Stroom
        /// AI's chat) or typing the user's own words; none stands for an empty answer, which [Consent#edited] gives as
        /// the proposal passed it (the catalogue's timeline roles question, say, as buttons with a box under them).
        public Request withSuggested(final String key, final String title, final List<String> suggested) {
            final Map<String, Editable> more = new LinkedHashMap<>(editable);
            more.put(key, new Editable(title, "", suggested));
            return new Request(kind, action, summary, details, more, documents, binding, options, questions,
                    shownByTable, answers);
        }

        /// @param key       The value's key, e.g. `suggested_placements`.
        /// @param title     Its field's title, the question.
        /// @param suggested The answers offered to choose, in the order shown, e.g. `Apply all 3 (recommended)`.
        /// @param another   The answer that shows the box for the user's own words, shown last whether or not among
        ///                  those suggested, e.g. `Give corrections`: in place of [Consent#ANOTHER_ANSWER], its box
        ///                  required when it is chosen.
        /// @return This request, with the value answered in its form by choosing one of the answers, or `another`
        /// and typing the user's own words, which [Consent#edited] gives (`another`'s option where the box came
        /// back empty all the same).
        public Request withSuggested(final String key,
                                     final String title,
                                     final List<String> suggested,
                                     final Another another) {
            final Map<String, Editable> more = new LinkedHashMap<>(editable);
            more.put(key, new Editable(title, "", suggested, null, another));
            return new Request(kind, action, summary, details, more, documents, binding, options, questions,
                    shownByTable, answers);
        }

        /// @param key         The value's key, as given to [#withEditable] or [#withSuggested].
        /// @param placeholder Its field's placeholder ([FormPlaceholders]), e.g. `Rename Send-Send to Send-Mail (your
        ///                    changes)`.
        /// @return This request, the value's field showing it; as it was where it has no such value.
        public Request withPlaceholder(final String key, final String placeholder) {
            final Editable was = editable.get(key);
            if (was == null) {
                return this;
            }
            final Map<String, Editable> more = new LinkedHashMap<>(editable);
            more.put(key, new Editable(was.title(), was.proposed(), was.suggested(), placeholder, was.another()));
            return new Request(kind, action, summary, details, more, documents, binding, options, questions,
                    shownByTable, answers);
        }

        /// @param named The documents the request names, by their names in it.
        /// @return This request, its form linking them by their UUIDs (otherwise the pipeline an approval names doesn't
        /// open from it).
        public Request withDocuments(final DocRef... named) {
            final List<DocRef> more = new ArrayList<>(documents);
            for (final DocRef docRef : named) {
                if (docRef != null) {
                    more.add(docRef);
                }
            }
            return new Request(kind, action, summary, details, editable, more, binding, options, questions,
                    shownByTable, answers);
        }

        /// @param shown What the chat showed the user, which the answer is to agree to (a layout, a template, a
        ///              table).
        /// @return This request, its answer bound to exactly that, by its review id ([Consent#reviewId]), which the
        /// form doesn't show ("as shown in the chat: e998d10dadc5" would mean nothing to the user).
        public Request boundTo(final String shown) {
            return new Request(kind, action, summary, details, editable, documents, reviewId(shown), options,
                    questions, shownByTable, answers);
        }

        /// @param agree   What agreeing does, as its button says it, e.g. `Promote`.
        /// @param decline What declining does, e.g. `Don't promote`.
        /// @return This request, its form (with no value to edit or question) answered by one of two buttons so
        /// worded in Stroom AI's chat, any choices beside agreeing ticked on the same page; other clients show the
        /// usual tick to agree, its title unchanged.
        public Request withAnswers(final String agree, final String decline) {
            return new Request(kind, action, summary, details, editable, documents, binding, options, questions,
                    shownByTable, new Answers(agree, decline));
        }

        /// @param key    The choice's key, as [Consent#option] reads its answer.
        /// @param title  Its field's title, e.g. `Tidy up the build's test data`.
        /// @param ticked True if it starts ticked.
        /// @return This request, its form offering the choice beside agreeing (only a form with no value to edit).
        public Request withOption(final String key, final String title, final boolean ticked) {
            final Map<String, Option> more = new LinkedHashMap<>(options);
            more.put(key, new Option(title, ticked));
            return new Request(kind, action, summary, details, editable, documents, binding, more, questions,
                    shownByTable, answers);
        }

        /// @param key     The tick list's key, as [Consent#ticked] reads its answer.
        /// @param title   Its field's title, e.g. `Columns`.
        /// @param choices What it offers, in the order shown.
        /// @param ticked  Those of the choices that start ticked.
        /// @return This request, its form offering the choices beside agreeing as one field of several values (a tick
        /// list, not a yes or no for each), at least one to be left ticked (only a form with no value to edit).
        public Request withTicks(final String key,
                                 final String title,
                                 final List<String> choices,
                                 final List<String> ticked) {
            final List<String> starting = NullSafe.list(ticked).stream()
                    .filter(NullSafe.list(choices)::contains)
                    .toList();
            final Map<String, Option> more = new LinkedHashMap<>(options);
            more.put(key, new Option(title, !starting.isEmpty(), choices, starting));
            return new Request(kind, action, summary, details, editable, documents, binding, more, questions,
                    shownByTable, answers);
        }

        /// @param key      The question's key, as [Consent#chosen] reads its answer.
        /// @param question The question, its options the recommended one first.
        /// @return This request, its form asking the question beside agreeing; with no value to edit, the question is
        /// the form's only field, no yes or no beside it, accepting the form agreeing (the catalogue set's timeline
        /// roles, say, asked in a form of their own). Answered by its first option where the client sends none, unless
        /// it is [Question#unchosen].
        public Request withQuestion(final String key, final Question question) {
            final Map<String, Question> more = new LinkedHashMap<>(questions);
            more.put(key, question);
            return new Request(kind, action, summary, details, editable, documents, binding, options, more,
                    shownByTable, answers);
        }
    }

    /// The words of an approval form's two answers, as Stroom AI's chat shows them as buttons.
    ///
    /// @param agree   What agreeing does, e.g. `Promote`.
    /// @param decline What declining does, e.g. `Don't promote`.
    public record Answers(String agree, String decline) {
    }

    /// What the user answered in a [Consent#pick] form.
    ///
    /// @param chosen The options ticked, in the order offered.
    /// @param text   The free text, trimmed (blank when none).
    public record Picked(List<String> chosen, String text) {

        /// @param chosen The options ticked.
        /// @param text   The free text.
        public Picked {
            chosen = List.copyOf(NullSafe.list(chosen));
            text = NullSafe.string(text);
        }
    }

    // What a session keeps of its forms: one that couldn't be shown, or a form's detail shown first.
    private sealed interface Kept permits Unshown, ShownMark, Answered {

        // When it was kept.
        Instant at();
    }

    // A form that couldn't be shown: why, and when.
    private record Unshown(String problem, Instant at) implements Kept {

    }

    // A form's detail shown first: the digest of what was shown, the call asking its form (or null), and when it was
    // shown.
    private record ShownMark(String digest, String askedBy, Instant at) implements Kept {

    }

    // A form's answer in a call stopped to show a later form's detail, and when the call stopped.
    private record Answered(ElicitResult answer, Instant at) implements Kept {

    }

    // What a call's forms settled: the value of each editable field, those the user changed, and each choice made.
    private static final class CallState {

        private final Map<String, String> edits = new LinkedHashMap<>();
        private final Map<String, Change> changes = new LinkedHashMap<>();
        private final Map<String, Boolean> options = new LinkedHashMap<>();
        private final Map<String, List<String>> ticks = new LinkedHashMap<>();
        private final Map<String, String> chosen = new LinkedHashMap<>();
        // Each form's answer, by where it is kept should the call stop ([#keepAnswers]).
        private final Map<String, ElicitResult> answered = new LinkedHashMap<>();
        // The keys of the requests' details joined to a tool's table in the chat ([#withDetails]).
        private final Set<String> joined = new HashSet<>();
    }


    // --------------------------------------------------------------------------------


    /// A form detail's values shown in full, not cut to a line as other details are: for what the user must see whole
    /// to agree to it (a verification dashboard's columns cut with "…" would leave the user unable to see what they
    /// approved). Each on a line of its own, or [#inline] on one line separated by commas (short values, such as field
    /// names). A list for everything else (digests, JSON), so it is kept as any list is.
    public static final class Listed extends AbstractList<String> {

        private final List<String> values;
        private final boolean inline;

        /// @param values The values, each shown on a line of its own.
        public Listed(final List<String> values) {
            this(values, false);
        }

        private Listed(final List<String> values, final boolean inline) {
            this.values = List.copyOf(NullSafe.list(values));
            this.inline = inline;
        }

        /// @param values The values, shown in full on one line, separated by commas: for short values, which one per
        ///               line would make a long list in the form (a verification dashboard's columns, say).
        /// @return Them, listed inline.
        public static Listed inline(final List<String> values) {
            return new Listed(values, true);
        }

        /// @return True where the values are shown on one line, separated by commas.
        public boolean isInline() {
            return inline;
        }

        @Override
        public String get(final int index) {
            return values.get(index);
        }

        @Override
        public int size() {
            return values.size();
        }
    }

    /// The user declined a form that asked for an answer ([#answer]): a refusal, told apart from a form closed or run
    /// out unanswered, which isn't one.
    static final class Declined extends ToolRefusal {

        /// @param message What the agent is told.
        Declined(final String message) {
            super(message);
        }
    }


    /// An open questions' form ([#chooseAndTypeEach]) closed unanswered, e.g. put aside by a message in the chat: not
    /// declined, so asked again when the agent calls again.
    static final class Cancelled extends ToolRefusal {

        /// @param message What the agent is told.
        Cancelled(final String message) {
            super(message);
        }
    }


    // --------------------------------------------------------------------------------


    /// A confirmation or approval form ([#require]) the user put aside by sending a message in the chat instead of
    /// answering it: a refusal, carrying what they sent, so a tool whose form the user may well ask about (the
    /// catalogue's) can tell the agent how to read the message; others give its message as it is.
    static final class SentInstead extends ToolRefusal {

        private final String sent;

        /// @param message What the agent is told.
        /// @param sent    What the user sent instead (blank when it couldn't be read).
        SentInstead(final String message, final String sent) {
            super(message);
            this.sent = NullSafe.string(sent);
        }

        /// @return What the user sent instead, blank when it couldn't be read.
        String sent() {
            return sent;
        }
    }
}
