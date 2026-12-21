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

import stroom.ai.impl.AiAuditLog;
import stroom.ai.impl.AiChatRunManager;
import stroom.ai.impl.AiToolPolicyService;
import stroom.ai.impl.AiWorkspaceConfig;
import stroom.ai.impl.ToolGrants;
import stroom.ai.impl.downloads.AiDownloads;
import stroom.ai.impl.downloads.DownloadFile;
import stroom.ai.impl.downloads.DownloadOffer;
import stroom.ai.impl.tools.BuiltInTools;
import stroom.ai.impl.tools.ModelSideCalls;
import stroom.ai.impl.tools.SessionLimits;
import stroom.ai.impl.tools.StroomLinks;
import stroom.ai.impl.tools.StroomTool;
import stroom.ai.impl.tools.ToolCall;
import stroom.ai.impl.tools.ToolCallContext;
import stroom.ai.impl.tools.ToolCallGuard;
import stroom.ai.impl.tools.ToolProgress;
import stroom.ai.impl.tools.ToolResult;
import stroom.ai.impl.tools.ToolStoppedException;
import stroom.ai.impl.tools.time.PreferredTimeZones;
import stroom.ai.impl.tools.workspace.OfferDownloadsTool;
import stroom.ai.impl.workspace.ChatWorkspace;
import stroom.ai.impl.workspace.SessionWorkspace;
import stroom.ai.impl.workspace.ToolDeadline;
import stroom.config.common.UriFactory;
import stroom.mcp.impl.tools.FormsRequired;
import stroom.task.api.TaskTerminatedException;
import stroom.util.json.JsonUtil;
import stroom.util.logging.LambdaLogger;
import stroom.util.logging.LambdaLoggerFactory;
import stroom.util.logging.LogUtil;
import stroom.util.shared.NullSafe;
import stroom.util.time.StroomDuration;

import io.modelcontextprotocol.server.McpAsyncServerExchange;
import io.modelcontextprotocol.spec.McpSchema.CallToolRequest;
import io.modelcontextprotocol.spec.McpSchema.CallToolResult;
import io.modelcontextprotocol.spec.McpSchema.Content;
import io.modelcontextprotocol.spec.McpSchema.ProgressNotification;
import io.modelcontextprotocol.spec.McpSchema.ResourceLink;
import io.modelcontextprotocol.spec.McpSchema.TextContent;
import io.modelcontextprotocol.spec.McpSchema.Tool;
import jakarta.inject.Inject;
import jakarta.inject.Provider;
import jakarta.inject.Singleton;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Supplier;

/// The tools Stroom's MCP endpoint offers a session, and the calls of them: Stroom's own tools, as the chat has
/// them, under the session's user's tool policies.
///
/// A call is made as the session's user. It is refused if the tool isn't one the user's policies grant (or is
/// only for the chat), or the call changes something and the tool's category is granted only for reading. A call
/// that changes something needs a client that can show forms (MCP elicitation), and is refused otherwise (see
/// [FormsRequired]); it asks the user first (see [McpApprovals]), unless the tool asks the user itself before each
/// change ([StroomTool#confirmsItself()]) or can only change its build ([StroomTool#changesOnlyItsBuild()]). A heavy
/// call takes one of the user's run slots (see [StroomTool#usesRunSlot()]), given back while it waits for the user.
/// A call runs within the longer of the session's tool and query time limits (see [ToolDeadline]), less any time it
/// waits for the user. Every call is audited.
@Singleton
class McpTools {

    private static final LambdaLogger LOGGER = LambdaLoggerFactory.getLogger(McpTools.class);

    private final Provider<BuiltInTools> builtInToolsProvider;
    private final Provider<AiToolPolicyService> policiesProvider;
    private final McpApprovals approvals;
    private final McpForms forms;
    private final McpWorkspaces workspaces;
    private final Provider<ChatWorkspace> chatWorkspaceProvider;
    private final Provider<AiChatRunManager> runManagerProvider;
    private final Provider<AiAuditLog> auditLogProvider;
    private final Provider<UriFactory> uriFactoryProvider;
    private final ToolCallGuard guard;
    private final PreferredTimeZones preferredTimeZones;

    // A test's model for side calls, where the client doesn't offer MCP sampling; null outside tests.
    private volatile ModelSideCalls samplingStandIn;

    @Inject
    McpTools(final Provider<BuiltInTools> builtInToolsProvider,
             final Provider<AiToolPolicyService> policiesProvider,
             final McpApprovals approvals,
             final McpForms forms,
             final McpWorkspaces workspaces,
             final Provider<ChatWorkspace> chatWorkspaceProvider,
             final Provider<AiChatRunManager> runManagerProvider,
             final Provider<AiAuditLog> auditLogProvider,
             final Provider<UriFactory> uriFactoryProvider,
             final ToolCallGuard guard,
             final PreferredTimeZones preferredTimeZones) {
        this.builtInToolsProvider = builtInToolsProvider;
        this.policiesProvider = policiesProvider;
        this.approvals = approvals;
        this.forms = forms;
        this.workspaces = workspaces;
        this.chatWorkspaceProvider = chatWorkspaceProvider;
        this.runManagerProvider = runManagerProvider;
        this.auditLogProvider = auditLogProvider;
        this.uriFactoryProvider = uriFactoryProvider;
        this.guard = guard;
        this.preferredTimeZones = preferredTimeZones;
    }

    /// The tools offered to a session: those its user's policies grant, except the chat's own.
    ///
    /// A client that can't show forms is offered the tools that change things too, though their calls that would
    /// change something are refused: many of them have calls that only read (e.g. a dry run), and a refusal says
    /// why and what the user can do, where a tool left out would leave the model guessing at another way to make
    /// the change.
    ///
    /// @param session A session, whose user is the current user.
    /// @return The tools offered to it.
    List<Tool> list(final McpSession session) {
        final ToolGrants grants = policiesProvider.get().grantsFor(session.owner());
        final List<Tool> tools = new ArrayList<>();
        for (final StroomTool tool : builtInToolsProvider.get().tools()) {
            if (isOffered(tool, grants)) {
                tools.add(McpToolSchemas.toMcpTool(tool));
            }
        }
        return tools;
    }

    /// Makes a call, as the current user (the session's).
    ///
    /// @param session  The session.
    /// @param exchange The request.
    /// @param request  The call.
    /// @return What the tool returned, or why the call wasn't made.
    CallToolResult call(final McpSession session,
                        final McpAsyncServerExchange exchange,
                        final CallToolRequest request) {
        final String name = request.name();
        final String arguments = JsonUtil.writeValueAsString(NullSafe.map(request.arguments()), false);
        return call(session, exchange, request, name, arguments);
    }

    private CallToolResult call(final McpSession session,
                                final McpAsyncServerExchange exchange,
                                final CallToolRequest request,
                                final String name,
                                final String arguments) {
        final ToolGrants grants = policiesProvider.get().grantsFor(session.owner());
        final StroomTool tool = builtInToolsProvider.get().tool(name)
                .filter(found -> isOffered(found, grants))
                .orElse(null);
        if (tool == null) {
            audit(session, name, arguments, "No such tool", false);
            return error("Error: there is no tool '" + name + "'. List the tools to see what you can use.");
        }
        final ToolCall toolCall = new ToolCall(UUID.randomUUID().toString(), name, arguments);
        final boolean readOnlyCall = tool.isReadOnly(toolCall);
        if (!grants.allowsCall(tool.category(), readOnlyCall)) {
            audit(session, name, arguments, "Not allowed by tool policy", false);
            return text("Not run: your tool policies allow the " + tool.category().getDisplayValue()
                        + " tools only for calls that cannot change anything, and this call would change something. "
                        + "Ask an administrator for a policy that grants read and write.");
        }
        // A change needs the user's agreement in a form: without one, nothing is changed (no id is given to pass
        // back instead, as the model could approve its own call with it).
        if (!readOnlyCall && !session.canShowForms()) {
            audit(session, name, arguments, "Refused: the client can't show forms", false);
            return text(FormsRequired.noForms(name));
        }
        // A tool that confirms each change itself asks the user in its own form, which is the approval; one that
        // can only change its build needs none, as nothing outside the build changes until promote_build asks.
        if (!readOnlyCall && !tool.confirmsItself() && !tool.changesOnlyItsBuild()) {
            final Optional<String> notApproved = approvals.approve(session, exchange, name, arguments);
            if (notApproved.isPresent()) {
                audit(session, name, arguments, "Not approved", false);
                return text(notApproved.get());
            }
        }
        final Optional<McpCallSlot> slot = tool.usesRunSlot()
                ? McpCallSlot.take(() -> runManagerProvider.get().takeToolCallSlot(session.owner().getUuid()))
                : Optional.of(McpCallSlot.none());
        if (slot.isEmpty()) {
            audit(session, name, arguments, "No free run slot", false);
            return text("Not run: you already have as many chat runs and heavy tool calls working as you may. Try "
                        + "again when one has finished.");
        }
        try (final McpCallSlot held = slot.get()) {
            final ChatWorkspace chatWorkspace = chatWorkspaceProvider.get();
            final ToolCallContext context = context(session, exchange, request, held, chatWorkspace);
            // As in the chat: arguments read leniently, and calls that keep failing stopped (see ToolCallGuard).
            final Duration limit = tool.callTimeLimit(callTimeLimit(chatWorkspace.limits()));
            final Supplier<ToolResult> work = () -> guard.run(tool, toolCall, context, tool::execute);
            // A limit of zero is taken as none.
            final ToolResult run = limit.isPositive()
                    ? ToolDeadline.run(limit, work)
                    : work.get();
            // A form's detail shown first is the call's result, even where the tool took the stop for a failure.
            final ToolResult result = context.userQuestions().shownFirst()
                    .map(showing -> ToolResult.text(JsonUtil.writeValueAsString(showing.result(), false)))
                    .orElse(run);
            final String text = NullSafe.string(result.text());
            final boolean error = result.isError() || text.startsWith("Error");
            audit(session, name, arguments, error
                    ? "Failed"
                    : "Run", !error);
            final CallToolResult.Builder builder = CallToolResult.builder()
                    .content(content(session, text, error
                            ? null
                            : result.downloads()))
                    .isError(error);
            // A tool's structured form (e.g. a build tool's result as JSON), beside its text.
            if (!result.structuredContent().isEmpty()) {
                builder.structuredContent(result.structuredContent());
            }
            return builder.build();
        } catch (final TaskTerminatedException e) {
            // Stopped part way: the client cancelled the call (its thread interrupted), not a fault. A cancelled
            // call isn't answered, but the text says how far it got, should it be.
            LOGGER.debug(() -> LogUtil.message("Tool '{}' stopped in an MCP session of {}", name,
                    session.owner().toDisplayString()));
            audit(session, name, arguments, "Stopped", false);
            return error("Stopped: the call was cancelled before it finished, so nothing it was working out is "
                         + "complete." + (e instanceof final ToolStoppedException stopped
                    ? " " + stopped.detail()
                    : ""));
        } catch (final RuntimeException e) {
            LOGGER.warn(() -> LogUtil.message(
                    "Tool '{}' failed in an MCP session of {}",
                    name,
                    session.owner().toDisplayString()),
                    e);
            audit(session, name, arguments, "Failed", false);
            return error("Error running tool '" + name + "': "
                         + NullSafe.nonBlankStringElse(e.getMessage(), e.toString()));
        }
    }

    /// The content of a call's result: its text, then, for files it offered for download (`offer_downloads`), a
    /// resource link to each one the client can read whole, the offer kept in the session so it can
    /// ([McpResources#read]). The files the call wrote (the result's resources) aren't linked: the text names them,
    /// and they are offered with `offer_downloads` when wanted.
    ///
    /// @param session The session.
    /// @param text    The result's text.
    /// @param offer   The files it offered for download, or null if none.
    /// @return The content.
    static List<Content> content(final McpSession session, final String text, final DownloadOffer offer) {
        final List<Content> content = new ArrayList<>();
        content.add(new TextContent(text));
        if (offer != null) {
            session.keepOffer(offer);
            for (final DownloadFile file : offer.files()) {
                if (!AiDownloads.isTooLargeToRead(file)) {
                    content.add(ResourceLink.builder()
                            .uri(McpResources.downloadUri(offer, file))
                            .name(file.name())
                            .description(OfferDownloadsTool.describe(file))
                            .mimeType(AiDownloads.mediaType(file))
                            .size(file.sizeBytes())
                            .build());
                }
            }
        }
        return content;
    }

    /// @param limits The session's limits.
    /// @return How long a call may take in all: the longer of the tool and query time limits, as tools that run
    /// queries have the query time limit (and keep to it themselves). A tool may take longer still
    /// ([StroomTool#callTimeLimit(Duration)]).
    static Duration callTimeLimit(final AiWorkspaceConfig limits) {
        final AiWorkspaceConfig config = Objects.requireNonNullElseGet(limits, AiWorkspaceConfig::new);
        final Duration tool = NullSafe.getOrElse(config.getToolTimeLimit(), StroomDuration::getDuration,
                Duration.ZERO);
        final Duration query = NullSafe.getOrElse(config.getQueryTimeLimit(), StroomDuration::getDuration,
                Duration.ZERO);
        return tool.compareTo(query) >= 0
                ? tool
                : query;
    }

    /// For tests only: the side calls of a client that doesn't offer MCP sampling answered by this model, as a client
    /// that samples would answer them (an evaluation's agent client, say, that can't). Never set outside tests.
    ///
    /// @param standIn The model, or null for none.
    void standInForSampling(final ModelSideCalls standIn) {
        this.samplingStandIn = standIn;
    }

    private ToolCallContext context(final McpSession session,
                                    final McpAsyncServerExchange exchange,
                                    final CallToolRequest request,
                                    final McpCallSlot slot,
                                    final ChatWorkspace chatWorkspace) {
        return ToolCallContext.builder(session.toolSession())
                // Gone with the session: a file missing from it names the tool to call again.
                .workspace(SessionWorkspace.forItsSessionOnly(chatWorkspace, workspaces.chatIdFor(session),
                        name -> builtInToolsProvider.get().tool(name).isPresent()))
                .userWorkspace(userWorkspace(session, chatWorkspace))
                .userQuestions(new McpUserQuestions(session, exchange, forms, slot))
                .progress(progress(session, exchange, request.progressToken()))
                .limits(SessionLimits.lookedUp(chatWorkspace::limits))
                .links(StroomLinks.absolute(uriFactoryProvider.get().uiUri("").toString()))
                .sideCalls(McpSampling.withStandIn(new McpSampling(session, exchange, forms.formTimeout()),
                        samplingStandIn))
                // The session's user's, read as them (the call is served as them on this thread).
                .preferredTimeZone(preferredTimeZones.forCurrentUser())
                .build();
    }

    // The user's own workspace, which outlasts the session (see McpWorkspaces#userChatIdFor), found or made when a
    // tool first asks for it in the call, then the same for the rest of the call.
    private Supplier<SessionWorkspace> userWorkspace(final McpSession session, final ChatWorkspace chatWorkspace) {
        final AtomicReference<SessionWorkspace> found = new AtomicReference<>();
        return () -> found.updateAndGet(existing -> existing != null
                ? existing
                : new SessionWorkspace(chatWorkspace, workspaces.userChatIdFor(session.owner())));
    }

    // Tells the client how the call is getting on, if it asked to be told. Each message is sent as it is reported, on
    // the call's thread; one that can't be sent (the client gave up on the call) makes the transport drop the whole
    // session, which is put back (see McpSession#keepInTransport).
    private static ToolProgress progress(final McpSession session,
                                         final McpAsyncServerExchange exchange,
                                         final Object progressToken) {
        if (progressToken == null) {
            return ToolProgress.NONE;
        }
        final AtomicInteger step = new AtomicInteger();
        return message -> {
            exchange.progressNotification(new ProgressNotification(progressToken,
                            (double) step.incrementAndGet(), null, message, null))
                    .subscribe(ignored -> {
                    }, e -> LOGGER.debug(() -> LogUtil.message("Unable to send progress: {}", e.getMessage()), e));
            session.keepInTransport();
        };
    }

    private static boolean isOffered(final StroomTool tool, final ToolGrants grants) {
        return !tool.isChatOnly() && grants.offers(tool.category(), tool.isReadOnly(), tool.hasReadOnlyCalls());
    }

    private void audit(final McpSession session,
                       final String name,
                       final String arguments,
                       final String outcome,
                       final boolean success) {
        auditLogProvider.get().toolCall(session.toolSession(), name, arguments, outcome, success, false);
    }

    private static CallToolResult text(final String text) {
        return CallToolResult.builder().content(List.of(new TextContent(text))).isError(false).build();
    }

    private static CallToolResult error(final String text) {
        return CallToolResult.builder().content(List.of(new TextContent(text))).isError(true).build();
    }
}
