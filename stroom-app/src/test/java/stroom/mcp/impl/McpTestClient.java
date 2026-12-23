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

import stroom.mcp.impl.tools.Consent;
import stroom.security.api.SecurityContext;
import stroom.util.json.JsonUtil;
import stroom.util.logging.LambdaLogger;
import stroom.util.logging.LambdaLoggerFactory;
import stroom.util.logging.LogUtil;
import stroom.util.shared.NullSafe;
import stroom.util.shared.UserRef;

import io.modelcontextprotocol.server.McpAsyncServerExchange;
import io.modelcontextprotocol.spec.McpSchema.CallToolRequest;
import io.modelcontextprotocol.spec.McpSchema.CallToolResult;
import io.modelcontextprotocol.spec.McpSchema.ClientCapabilities;
import io.modelcontextprotocol.spec.McpSchema.CreateMessageRequest;
import io.modelcontextprotocol.spec.McpSchema.CreateMessageResult;
import io.modelcontextprotocol.spec.McpSchema.ElicitFormRequest;
import io.modelcontextprotocol.spec.McpSchema.ElicitResult;
import io.modelcontextprotocol.spec.McpSchema.Implementation;
import io.modelcontextprotocol.spec.McpSchema.Role;
import io.modelcontextprotocol.spec.McpSchema.TextContent;
import io.modelcontextprotocol.spec.McpSchema.Tool;
import org.mockito.Mockito;
import reactor.core.publisher.Mono;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Function;
import java.util.regex.Pattern;

/// An MCP client of Stroom's REAL tools, as a session of `/mcp` has them ([McpTools]): its calls are made as its
/// user, under the user's real tool policies and permissions. Only the transport is left out: the client's
/// requests are made on [McpTools] directly, and the forms Stroom shows the user (MCP elicitation) are answered by a
/// stand-in for the user, who agrees to everything unless told otherwise.
public final class McpTestClient {

    /// What a user agreeing types in a box the option they take needs text in ([#typedWhereNeeded]).
    public static final String TYPED = "Unknown";

    private static final LambdaLogger LOGGER = LambdaLoggerFactory.getLogger(McpTestClient.class);
    // What a needs_showing answer's next call does where it is a short form's, asked on the same call made again.
    private static final String SHORT_FORM = "asks the user in a short form";
    // What a needs_showing answer's next call gives an argument too long to repeat (EventSourceStep.AS_IN_THIS_CALL).
    private static final String AS_IN_THIS_CALL = "<as in this call>";
    // The most short forms' details one call shows first in turn, each followed by the call made again.
    private static final int MOST_SHOWN_FIRST = 4;
    private static final String CATALOGUE = "catalogue_event_types";
    // The starts of the catalogue's short forms' details, shown before the form of the same call.
    private static final Pattern CATALOGUE_SHORT_FORM_DETAIL = Pattern.compile("^(### )?(An existing pipeline already "
                                                                               + "translates|Its translation XSLT '"
                                                                               + "|The catalogue's drop rules:|Not "
                                                                               + "found by the last search step:"
                                                                               + "|Values longer than Stroom's JSON "
                                                                               + "parser keeps)"
                                                                               + "|event type\\(s\\) the build's "
                                                                               + "sample has no record of|not "
                                                                               + "found in the feed \\(");

    // A confirmation or approval's details, shown first even where it is bound to a table shown.
    private static final Pattern CONSENT_DETAIL = Pattern.compile("a short form asks the user to (confirm|approve): ");
    // The jq query giving the sizes, in chars, of a saved result: the whole, and each of its top-level entries.
    private static final String SIZES_QUERY = "{whole: (tostring | length)} + (to_entries | map({(.key): (.value | "
                                              + "tostring | length)}) | add)";

    private final McpTools mcpTools;
    private final SecurityContext securityContext;
    private final McpSession session;
    private final McpAsyncServerExchange exchange = Mockito.mock(McpAsyncServerExchange.class);
    private final List<ElicitFormRequest> forms = Collections.synchronizedList(new ArrayList<>());
    private final List<CreateMessageRequest> samplingRequests = Collections.synchronizedList(new ArrayList<>());
    private final List<Called> called = Collections.synchronizedList(new ArrayList<>());
    private final List<String> tablesShown = Collections.synchronizedList(new ArrayList<>());
    // The sizes of each outlined result's saved file, by its call's place in called(): measured as the call returns,
    // since the tool's next outlined result is saved over it ([#measureSaved]).
    private final Map<Integer, Map<String, Object>> savedSizes = new ConcurrentHashMap<>();
    private volatile boolean measuringSaved;
    // How the user answers each form: held apart from the client, so the stand-in exchange's answers don't refer to
    // the client (which refers to the exchange): Mockito keeps each mock weakly with its answers held strongly, so an
    // answer reaching the mock keeps it, its client and the whole app behind the client's tools for the life of the
    // JVM.
    private final AtomicReference<Function<ElicitFormRequest, ElicitResult>> user = new AtomicReference<>(
            McpTestClient::agree);

    /// A client that doesn't offer sampling.
    ///
    /// @param mcpTools        The endpoint's tools.
    /// @param securityContext Runs each call as the user.
    /// @param owner           The session's user.
    /// @param canShowForms    True if the client says it can show forms (MCP elicitation).
    McpTestClient(final McpTools mcpTools,
                  final SecurityContext securityContext,
                  final UserRef owner,
                  final boolean canShowForms) {
        this(mcpTools, securityContext, owner, canShowForms, null);
    }

    /// @param mcpTools        The endpoint's tools.
    /// @param securityContext Runs each call as the user.
    /// @param owner           The session's user.
    /// @param canShowForms    True if the client says it can show forms (MCP elicitation).
    /// @param model           Answers the server's sampling requests as the client's model would, or null if the
    ///                        client doesn't offer sampling.
    McpTestClient(final McpTools mcpTools,
                  final SecurityContext securityContext,
                  final UserRef owner,
                  final boolean canShowForms,
                  final Function<CreateMessageRequest, String> model) {
        this.mcpTools = mcpTools;
        this.securityContext = securityContext;
        final ClientCapabilities.Builder capabilities = ClientCapabilities.builder();
        if (canShowForms) {
            capabilities.elicitation();
        }
        // The answers below refer only to these, never to the client itself (see user).
        final List<CreateMessageRequest> sampled = samplingRequests;
        final List<ElicitFormRequest> shown = forms;
        final AtomicReference<Function<ElicitFormRequest, ElicitResult>> answering = user;
        if (model != null) {
            capabilities.sampling();
            Mockito.when(exchange.createMessage(Mockito.any())).thenAnswer(invocation -> {
                final CreateMessageRequest request = invocation.getArgument(0);
                sampled.add(request);
                return Mono.just(new CreateMessageResult(Role.ASSISTANT, new TextContent(model.apply(request)),
                        "stand-in", CreateMessageResult.StopReason.END_TURN));
            });
        }
        this.session = new McpSession(UUID.randomUUID().toString(), owner, new Implementation("Test client", "1"),
                capabilities.build(), McpSession.TransportKeeper.NONE);
        Mockito.when(exchange.createElicitation(Mockito.any())).thenAnswer(invocation -> {
            final ElicitFormRequest form = invocation.getArgument(0);
            shown.add(form);
            LOGGER.info(() -> LogUtil.message("Form: {}", form.message()));
            return Mono.just(answering.get().apply(form));
        });
    }

    /// @param user How the user answers each form from now on.
    public void answeringWith(final Function<ElicitFormRequest, ElicitResult> user) {
        this.user.set(user);
    }

    /// @return How the user answers each form now.
    public Function<ElicitFormRequest, ElicitResult> answering() {
        return user.get();
    }

    /// @return Every form the user has been shown, in order.
    public List<ElicitFormRequest> forms() {
        synchronized (forms) {
            return List.copyOf(forms);
        }
    }

    /// @return Every sampling request the server made of the client's model, in order.
    public List<CreateMessageRequest> samplingRequests() {
        synchronized (samplingRequests) {
            return List.copyOf(samplingRequests);
        }
    }

    /// @return Every tool call made, in order, each with its result.
    public List<Called> called() {
        synchronized (called) {
            return List.copyOf(called);
        }
    }

    /// @return The tools the session is offered (`tools/list`).
    public List<String> toolNames() {
        return securityContext.asUserResult(session.owner(), () -> mcpTools.list(session)).stream()
                .map(Tool::name)
                .toList();
    }

    /// Calls a tool (`tools/call`) as an agent following its hint does: a short form's detail shown first
    /// (`needs_showing`, its next call the same call, then asking the user in a short form; every form's detail
    /// shown first over /mcp too) is kept as shown ([#tablesShown]) and the call made
    /// again with the same arguments, for its form. The catalogue's other tables, shown before a form of another call,
    /// are the caller's to read.
    ///
    /// @param tool      The tool's name.
    /// @param arguments Its arguments.
    /// @return Its result, once no short form's detail is waiting to be shown.
    public CallToolResult call(final String tool, final Map<String, Object> arguments) {
        // As sent (otherwise a short form's next call, naming the markdown as sent, is never the call made).
        final Map<String, Object> sent = withDocumentationSections(tool, arguments);
        CallToolResult result = callOnce(tool, sent);
        for (int shown = 0; shown < MOST_SHOWN_FIRST; shown++) {
            final Map<String, Object> showing = shortFormDetail(tool, sent, result);
            if (showing == null) {
                break;
            }
            tablesShown.add(String.valueOf(showing.get("table")));
            result = callOnce(tool, sent);
        }
        return result;
    }

    /// @return Every table shown before its form ([#call]: a short form's detail; or kept by [#shown]), in order.
    public List<String> tablesShown() {
        synchronized (tablesShown) {
            return List.copyOf(tablesShown);
        }
    }

    /// Keeps a table as shown to the user, for a caller that followed a `needs_showing` answer itself.
    ///
    /// @param table The table.
    public void shown(final String table) {
        tablesShown.add(table);
    }

    // A needs_showing answer of a short form's detail, its form on the same call made again; else null.
    @SuppressWarnings("unchecked")
    private static Map<String, Object> shortFormDetail(final String tool,
                                                       final Map<String, Object> arguments,
                                                       final CallToolResult result) {
        final String text = text(result);
        if (Boolean.TRUE.equals(result.isError()) || !text.contains("\"needs_showing\"")) {
            return null;
        }
        final Map<String, Object> answer;
        try {
            answer = JsonUtil.readValue(text, Map.class);
        } catch (final RuntimeException e) {
            return null;
        }
        if (!"needs_showing".equals(answer.get("status")) || !(answer.get("next") instanceof final Map<?, ?> next)
            || !tool.equals(next.get("tool")) || !SHORT_FORM.equals(next.get("then"))
            || !(next.get("arguments") instanceof final Map<?, ?> again) || !sameCall(asJson(arguments), again)) {
            return null;
        }
        // The catalogue's sets and catch-all, shown before the form of confirm=true, are the caller's to read; its
        // short forms' details, and its confirmations' details, are followed.
        return !CATALOGUE.equals(tool)
               || CATALOGUE_SHORT_FORM_DETAIL.matcher(String.valueOf(answer.get("table"))).find()
               || CONSENT_DETAIL.matcher(String.valueOf(answer.get("hint"))).find()
                ? answer
                : null;
    }

    // Whether the next call is the one made: every argument it names as given, or given and too long to repeat (an
    // argument the tool doesn't take, e.g. verify_index's dashboard_name, isn't named in it).
    private static boolean sameCall(final Map<String, Object> given, final Map<?, ?> next) {
        return next.entrySet().stream().allMatch(entry -> {
            final String name = String.valueOf(entry.getKey());
            return Objects.equals(given.get(name), entry.getValue())
                   || (given.containsKey(name) && AS_IN_THIS_CALL.equals(entry.getValue()));
        });
    }

    // The arguments as the tool reads them, back from JSON.
    @SuppressWarnings("unchecked")
    private static Map<String, Object> asJson(final Map<String, Object> arguments) {
        return JsonUtil.readValue(JsonUtil.writeValueAsString(NullSafe.map(arguments), false), Map.class);
    }

    /// Calls a tool (`tools/call`) once, its result as it is: a `needs_showing` answer not followed.
    ///
    /// @param tool      The tool's name.
    /// @param arguments Its arguments.
    /// @return Its result.
    public CallToolResult callOnce(final String tool, final Map<String, Object> arguments) {
        return callAsGiven(tool, withDocumentationSections(tool, arguments));
    }

    /// Calls a tool (`tools/call`) once with its arguments exactly as given (no documentation sections added, as
    /// [#callOnce] adds them), its result as it is: a recorded agent's call made again as it made it.
    ///
    /// @param tool      The tool's name.
    /// @param arguments Its arguments.
    /// @return Its result.
    public CallToolResult callAsGiven(final String tool, final Map<String, Object> arguments) {
        final Map<String, Object> sent = arguments;
        final CallToolRequest request = new CallToolRequest(tool, sent);
        final CallToolResult result = securityContext.asUserResult(session.owner(),
                () -> mcpTools.call(session, exchange, request));
        LOGGER.info(() -> LogUtil.message("{} {} -> {}", tool, sent, abbreviated(text(result))));
        called.add(new Called(tool, sent, result, System.currentTimeMillis()));
        if (measuringSaved) {
            measureSaved(called.size() - 1, result);
        }
        return result;
    }

    /// From now on, measures each outlined result's saved file as its call returns ([#savedSizes]).
    public void measureSaved() {
        measuringSaved = true;
    }

    /// @param index The call's place in [#called].
    /// @return For an outlined result measured ([#measureSaved]), the sizes in chars of its saved file: the whole
    ///         (`whole`) and each of its top-level entries; else empty.
    public Map<String, Object> savedSizes(final int index) {
        return savedSizes.getOrDefault(index, Map.of());
    }

    // The sizes of an outlined result's saved file, read with jq straight away and not kept as a call.
    @SuppressWarnings("unchecked")
    private void measureSaved(final int index, final CallToolResult result) {
        final String text = text(result);
        if (Boolean.TRUE.equals(result.isError()) || !text.contains("\"whole_result\"")) {
            return;
        }
        try {
            final Map<String, Object> answer = JsonUtil.readValue(text, Map.class);
            if (answer.get("whole_result") instanceof final Map<?, ?> note) {
                final CallToolRequest request = new CallToolRequest("jq", Map.of(
                        "path", String.valueOf(note.get("saved")),
                        "query", SIZES_QUERY));
                final CallToolResult sizes = securityContext.asUserResult(session.owner(),
                        () -> mcpTools.call(session, exchange, request));
                savedSizes.put(index, JsonUtil.readValue(text(sizes), Map.class));
            }
        } catch (final RuntimeException e) {
            savedSizes.put(index, Map.of("unread", String.valueOf(e.getMessage())));
        }
    }

    /// A pipeline's documentation as an agent following the documentation guide writes it: the sections
    /// write_documentation can't save without (Conformance, Open items) added where the test's markdown, written for
    /// what the test checks, has none. An evaluation's, an index's and markdown without any heading (a description
    /// round's placeholder) are sent as they are.
    ///
    /// @param tool      The tool's name.
    /// @param arguments Its arguments.
    /// @return The arguments, with the sections added where they were missing.
    static Map<String, Object> withDocumentationSections(final String tool, final Map<String, Object> arguments) {
        if (!"write_documentation".equals(tool) || arguments == null
            || !(arguments.get("markdown") instanceof final String markdown)
            || arguments.get("index_uuid") != null || "true".equals(String.valueOf(arguments.get("evaluation")))) {
            return arguments;
        }
        final List<String> headings = markdown.lines()
                .map(String::strip)
                .filter(line -> line.startsWith("#"))
                .map(line -> line.replaceFirst("^#+", "").strip().toLowerCase(Locale.ROOT))
                .toList();
        if (headings.isEmpty()) {
            return arguments;
        }
        final StringBuilder added = new StringBuilder(markdown.stripTrailing());
        for (final String section : List.of("Conformance", "Open items")) {
            if (headings.stream().noneMatch(heading -> heading.startsWith(section.toLowerCase(Locale.ROOT)))) {
                added.append("\n\n## ").append(section).append("\n\nNone.");
            }
        }
        if (added.length() == markdown.stripTrailing().length()) {
            return arguments;
        }
        final Map<String, Object> out = new LinkedHashMap<>(arguments);
        out.put("markdown", added.append('\n').toString());
        return out;
    }

    /// Calls a tool that answers in JSON, and fails if it refuses or fails. A result too large to give whole, given
    /// in outline, is read back whole from the workspace as an agent would ([WholeResults]); [#jsonAsGiven] gives
    /// it as it came.
    ///
    /// @param tool      The tool's name.
    /// @param arguments Its arguments.
    /// @return Its result, as JSON.
    public Map<String, Object> json(final String tool, final Map<String, Object> arguments) {
        return WholeResults.of(this, jsonAsGiven(tool, arguments));
    }

    /// Calls a tool that answers in JSON, and fails if it refuses or fails.
    ///
    /// @param tool      The tool's name.
    /// @param arguments Its arguments.
    /// @return Its result, as JSON, as the client was given it (in outline, if too large to give whole).
    @SuppressWarnings("unchecked")
    public Map<String, Object> jsonAsGiven(final String tool, final Map<String, Object> arguments) {
        final CallToolResult result = call(tool, arguments);
        final String text = text(result);
        if (Boolean.TRUE.equals(result.isError())) {
            throw new AssertionError(tool + " failed: " + text);
        }
        if (result.structuredContent() instanceof final Map<?, ?> structured) {
            return (Map<String, Object>) structured;
        }
        try {
            return JsonUtil.readValue(text, Map.class);
        } catch (final RuntimeException e) {
            throw new AssertionError(tool + " did not answer in JSON: " + text, e);
        }
    }

    /// @param result A tool's result.
    /// @return Its text.
    public static String text(final CallToolResult result) {
        final StringBuilder sb = new StringBuilder();
        for (final Object content : NullSafe.list(result.content())) {
            if (content instanceof final TextContent text) {
                sb.append(text.text());
            }
        }
        return sb.toString();
    }

    /// The user agreeing to a form: yes to a yes or no, the proposal where a value is proposed, and the first of
    /// the choices offered.
    ///
    /// @param form The form.
    /// @return The user's answer.
    public static ElicitResult agree(final ElicitFormRequest form) {
        final Map<String, Object> content = new LinkedHashMap<>();
        final Object properties = NullSafe.map(form.requestedSchema()).get("properties");
        if (properties instanceof final Map<?, ?> fields) {
            fields.forEach((name, field) -> {
                final Object answer = answer(field);
                if (answer != null) {
                    content.put(String.valueOf(name), answer);
                }
            });
        }
        content.putAll(typedWhereNeeded(NullSafe.map(form.requestedSchema()), content));
        return new ElicitResult(ElicitResult.Action.ACCEPT, content, null);
    }

    /// The text a user agreeing types in each box the option chosen needs text in (its `x-stroom-typed-for`'s
    /// `required_for`, else every option showing it), left blank in the answers: as Stroom's form never sends such
    /// a box blank, [#TYPED].
    ///
    /// @param schema  The form's schema.
    /// @param answers The answers so far, by field.
    /// @return The text to add, by box field; none where no box needs it.
    public static Map<String, String> typedWhereNeeded(final Map<?, ?> schema, final Map<String, ?> answers) {
        final Map<String, String> typed = new LinkedHashMap<>();
        if (!(schema.get("properties") instanceof final Map<?, ?> fields)) {
            return typed;
        }
        fields.forEach((name, field) -> {
            if (field instanceof final Map<?, ?> box && box.get(Consent.TYPED_FOR) instanceof final Map<?, ?> typedFor
                && choices(box) == null) {
                final Object needing = typedFor.get("required_for") != null
                        ? typedFor.get("required_for")
                        : typedFor.get("options");
                final Object chosen = answers.get(String.valueOf(typedFor.get("field")));
                final Object given = answers.get(String.valueOf(name));
                if (needing instanceof final List<?> options && chosen != null
                    && options.contains(String.valueOf(chosen))
                    && (given == null || String.valueOf(given).isBlank())) {
                    typed.put(String.valueOf(name), TYPED);
                }
            }
        });
        return typed;
    }

    /// The user declining a form.
    ///
    /// @param form The form.
    /// @return The user's answer.
    public static ElicitResult decline(final ElicitFormRequest form) {
        return new ElicitResult(ElicitResult.Action.DECLINE, null, null);
    }

    /// @param list A form's field that is a list to tick.
    /// @return Its choices' values, in order.
    public static List<String> options(final Map<?, ?> list) {
        final Object items = list.get("items");
        if (!(items instanceof final Map<?, ?> choices)) {
            return List.of();
        }
        if (choices.get("enum") instanceof final List<?> values) {
            return values.stream().map(String::valueOf).toList();
        }
        final Object listed = choices.get("anyOf") != null
                ? choices.get("anyOf")
                : choices.get("oneOf");
        return listed instanceof final List<?> each
                ? each.stream()
                        .filter(Map.class::isInstance)
                        .map(choice -> String.valueOf(((Map<?, ?>) choice).get("const")))
                        .toList()
                : List.of();
    }

    /// @param field A form's field.
    /// @return Its choices' values, in order: its `enum`, else its `oneOf` list's `const` values (an open question's
    /// options); null where it has neither.
    public static List<String> choices(final Map<?, ?> field) {
        if (field == null) {
            return null;
        }
        if (field.get("enum") instanceof final List<?> values) {
            return values.stream().map(String::valueOf).toList();
        }
        return field.get("oneOf") instanceof final List<?> each
                ? each.stream()
                        .filter(Map.class::isInstance)
                        .map(choice -> String.valueOf(((Map<?, ?>) choice).get("const")))
                        .toList()
                : null;
    }

    private static Object answer(final Object field) {
        if (!(field instanceof final Map<?, ?> schema)) {
            return null;
        }
        if ("boolean".equals(schema.get("type"))) {
            return true;
        }
        // A list to tick: every choice, as a user agreeing ticks every box.
        if ("array".equals(schema.get("type"))) {
            return options(schema);
        }
        if (schema.get("default") != null) {
            return schema.get("default");
        }
        if (choices(schema) instanceof final List<?> options && !options.isEmpty()) {
            return options.getFirst();
        }
        // A question with answers suggested (buttons): the first, as a user taking the suggestion does.
        if (schema.get("examples") instanceof final List<?> suggested && !suggested.isEmpty()) {
            return suggested.getFirst();
        }
        return null;
    }

    private static String abbreviated(final String text) {
        return text.length() > 4_000
                ? text.substring(0, 4_000) + "…"
                : text;
    }

    /// A tool call made, with its result.
    ///
    /// @param tool      The tool.
    /// @param arguments Its arguments.
    /// @param result    Its result.
    /// @param doneMs    When it returned, in epoch milliseconds.
    public record Called(String tool, Map<String, Object> arguments, CallToolResult result, long doneMs) {

    }
}
