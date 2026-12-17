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

import stroom.ai.impl.workspace.SessionWorkspace;
import stroom.query.api.UserTimeZone;

import java.time.Duration;
import java.util.Objects;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.BooleanSupplier;
import java.util.function.Supplier;

/// What a [StroomTool] is given with each call, in place of the chat it used to be given: the session it is made
/// in (and so who for), the session's workspace if it has one, how to ask the user, where to report progress, the
/// session's limits (including the time limit), how to link to Stroom objects for the caller, and the agent run the
/// call is part of, if any.
///
/// A chat's contexts are made by [ChatToolCallContexts]. Nothing here is specific to the chat, so the same tools
/// can be called from other sessions (e.g. over MCP) with other contexts.
public final class ToolCallContext {

    private final ToolSession session;
    private final SessionWorkspace workspace;
    private final Supplier<SessionWorkspace> userWorkspace;
    private final UserQuestions userQuestions;
    private final ToolProgress progress;
    private final Duration timeLimit;
    private final SessionLimits limits;
    private final ToolRunContext runContext;
    private final StroomLinks links;
    private final String localZoneId;
    private final Supplier<Optional<UserTimeZone>> preferredTimeZone;
    private final ModelSideCalls sideCalls;
    private final ChatPlace chatPlace;
    // The thread the call is served on (the context is made on it): an MCP client's cancel interrupts it.
    private final Thread callThread;
    // The context standing for the call: this one, or the one a titled context was made from (formTitled).
    private final ToolCallContext identity;
    // When the call started: when its context was made, right before the tool runs.
    private final long startedMs;

    private ToolCallContext(final Builder builder) {
        this.session = Objects.requireNonNull(builder.session, "session");
        this.workspace = builder.workspace;
        this.userWorkspace = builder.userWorkspace;
        this.userQuestions = Objects.requireNonNullElse(builder.userQuestions, UserQuestions.NONE);
        this.progress = Objects.requireNonNullElse(builder.progress, ToolProgress.NONE);
        this.timeLimit = builder.timeLimit;
        this.limits = builder.limits;
        this.runContext = builder.runContext;
        this.links = Objects.requireNonNullElse(builder.links, StroomLinks.CHAT);
        this.localZoneId = builder.localZoneId;
        this.preferredTimeZone = once(builder.preferredTimeZone);
        this.sideCalls = Objects.requireNonNullElse(builder.sideCalls, ModelSideCalls.NONE);
        this.chatPlace = Objects.requireNonNullElse(builder.chatPlace, ChatPlace.NONE);
        this.callThread = Thread.currentThread();
        this.identity = this;
        this.startedMs = System.currentTimeMillis();
    }

    // The same call's context, asking the user with the questions given.
    private ToolCallContext(final ToolCallContext source, final UserQuestions userQuestions) {
        this.session = source.session;
        this.workspace = source.workspace;
        this.userWorkspace = source.userWorkspace;
        this.userQuestions = userQuestions;
        this.progress = source.progress;
        this.timeLimit = source.timeLimit;
        this.limits = source.limits;
        this.runContext = source.runContext;
        this.links = source.links;
        this.localZoneId = source.localZoneId;
        this.preferredTimeZone = source.preferredTimeZone;
        this.sideCalls = source.sideCalls;
        this.chatPlace = source.chatPlace;
        this.callThread = source.callThread;
        this.identity = source.identity;
        this.startedMs = source.startedMs;
    }

    /// @param session The session the call is made in.
    /// @return A builder for a context.
    public static Builder builder(final ToolSession session) {
        return new Builder(session);
    }

    /// @return When the call started, in epoch milliseconds: when its context was made, right before the tool ran.
    public long startedMs() {
        return startedMs;
    }

    /// @return The session the call is made in.
    public ToolSession session() {
        return session;
    }

    /// @return Who the call is made for.
    public ToolCaller caller() {
        return session.caller();
    }

    /// @return The session's workspace, or empty if it has none. A chat has one.
    public Optional<SessionWorkspace> workspace() {
        return Optional.ofNullable(workspace);
    }

    /// @return The user's own workspace, which outlasts the session: what is kept with the user's builds between
    /// their sessions (e.g. a build's draft translation mapping, so a session the client starts again picks it up).
    /// Only the user reaches it. Empty if the session has none (made when first asked for).
    public Optional<SessionWorkspace> userWorkspace() {
        return Optional.ofNullable(userWorkspace).map(Supplier::get);
    }

    /// @param toolName The tool that needs the workspace, to say so if there is none.
    /// @return The session's workspace.
    /// @throws ToolSessionException if the session has none.
    public SessionWorkspace requireWorkspace(final String toolName) {
        if (workspace == null) {
            throw new ToolSessionException(toolName + " can only be used in a chat.");
        }
        return workspace;
    }

    /// @return How to ask the user questions in the session.
    public UserQuestions userQuestions() {
        return userQuestions;
    }

    /// @return Where to report how a long call is getting on.
    public ToolProgress progress() {
        return progress;
    }

    /// @return The time limit of a call in the session: the one given to the builder, else the session's tool time
    /// limit ([SessionLimits#toolTimeLimit()]), or empty if neither is set. Tools that need longer (e.g. to run a
    /// query) take theirs from [#limits()].
    public Optional<Duration> timeLimit() {
        if (timeLimit != null) {
            return Optional.of(timeLimit);
        }
        return limits == null
                ? Optional.empty()
                : limits.toolTimeLimit();
    }

    /// @return The time limit given to the builder for this call, or empty when the call takes its session's.
    public Optional<Duration> givenTimeLimit() {
        return Optional.ofNullable(timeLimit);
    }

    /// @return The limits that apply to the session's calls (how much a call may return, how long it may take,
    /// and so on), or [SessionLimits#DEFAULTS] if the session sets none.
    public SessionLimits limits() {
        return Objects.requireNonNullElse(limits, SessionLimits.DEFAULTS);
    }

    /// Records that something a tool tried in the session failed, for tools that fall back to something else once
    /// a thing has failed a few times (e.g. the table tool). It is counted by the agent run the call is part of, as
    /// a chat's counts start afresh with each run.
    ///
    /// @param key What failed, e.g. "table:/attachments/1.md".
    /// @return How many times it has now failed, or 0 if the call isn't part of a run, so nothing is counted.
    public int recordFailure(final String key) {
        return runContext()
                .map(run -> run.recordFailure(key))
                .orElse(0);
    }

    /// @return The agent run the call is part of (its model, whether it has been stopped, and what it has
    /// counted), or empty if it isn't part of one.
    public Optional<ToolRunContext> runContext() {
        return Optional.ofNullable(runContext);
    }

    /// @return True once the call has been stopped, for tools that wait on long work (e.g. a query in
    /// Elasticsearch) to give up on it: the agent run the call is part of has been asked to stop (the user stopped
    /// the chat), or the thread serving the call (the one the context was made on) has been interrupted (an MCP
    /// client cancelled it). It may be asked from any thread, so it can be handed to workers.
    public BooleanSupplier stopped() {
        final BooleanSupplier run = runContext()
                .map(ToolRunContext::getCancelled)
                .orElse(() -> false);
        final Thread thread = callThread;
        return () -> thread.isInterrupted() || run.getAsBoolean();
    }

    /// @return How to make links to Stroom objects (documents, streams and events) in what the call returns, in the
    /// form its caller can open.
    public StroomLinks links() {
        return links;
    }

    /// @return The time zone id of the user's browser (e.g. `Australia/Canberra`), when the session's client sent it
    /// (the Stroom AI chat sends it with each question), or empty if it isn't known (e.g. over MCP).
    public Optional<String> localZoneId() {
        return Optional.ofNullable(localZoneId).filter(id -> !id.isBlank());
    }

    /// @return The user's Stroom time zone preference ([stroom.ui.config.shared.UserPreferences#getTimeZone()]),
    /// read when first asked for and then the same for the rest of the call, or empty if it isn't known (none was
    /// given to the builder, or it couldn't be read).
    public Optional<UserTimeZone> preferredTimeZone() {
        return preferredTimeZone.get();
    }

    /// @return How the call's tool may ask a model for something outside the chat's conversation (a side call): the
    /// chat's model in a chat, the client's by MCP sampling over `/mcp` where the client offers it, else
    /// [ModelSideCalls#NONE].
    public ModelSideCalls sideCalls() {
        return sideCalls;
    }

    /// @return Where Stroom AI's chat stands at this call and what was said in it since an earlier place (see
    /// [ChatPlace]); [ChatPlace#NONE] outside a chat whose messages can be read.
    public ChatPlace chatPlace() {
        return chatPlace;
    }

    @Override
    public String toString() {
        return "ToolCallContext{session=" + session.kind() + " " + session.id() + ", caller=" + caller().name()
               + "}";
    }

    /// The same call's context, giving each form it asks the user a title ([UserQuestions#FORM_TITLE]): a short name
    /// for the form, e.g. `Promote the build`, set where the form is asked, which Stroom AI's chat shows as the
    /// heading of the form's card. It is the same call: what is kept for the call is kept for both ([#identity()]).
    ///
    /// @param title The title of the forms asked with it, in sentence case.
    /// @return The call's context, titling its forms.
    public ToolCallContext formTitled(final String title) {
        return new ToolCallContext(this, new TitledUserQuestions(userQuestions, title));
    }

    /// @return The context standing for the call: the same for this context and every one [#formTitled] gives, so
    /// what is kept for a call (by context) is kept for the call, whichever of them is given.
    public ToolCallContext identity() {
        return identity;
    }

    /// The context of a call another call makes as one of its steps (a skill's step `run_skill` makes): the same
    /// session, limits, run, stop and links, with a workspace of its own (so what the step wrote can be told), no
    /// questions to the user (a step can't ask, and a tool that would gets a decline) and no side calls to a model
    /// (a step's model calls would be outside the cost the user agreed to).
    ///
    /// @param stepWorkspace The step's workspace, or null for none.
    /// @return The step's context.
    public ToolCallContext forStepCall(final SessionWorkspace stepWorkspace) {
        return builder(session)
                .workspace(stepWorkspace)
                .userWorkspace(userWorkspace)
                .userQuestions(UserQuestions.NONE)
                .progress(progress)
                .timeLimit(timeLimit)
                .limits(limits)
                .runContext(runContext)
                .links(links)
                .localZoneId(localZoneId)
                .preferredTimeZone(() -> preferredTimeZone().orElse(null))
                .sideCalls(ModelSideCalls.NONE)
                .build();
    }

    // The supplier's value, got when first asked for and then kept; empty if there is no supplier or it gave none.
    private static Supplier<Optional<UserTimeZone>> once(final Supplier<UserTimeZone> supplier) {
        if (supplier == null) {
            return Optional::empty;
        }
        final AtomicReference<Optional<UserTimeZone>> got = new AtomicReference<>();
        return () -> got.updateAndGet(existing -> existing != null
                ? existing
                : Optional.ofNullable(supplier.get()));
    }

    /// Builds a [ToolCallContext].
    public static final class Builder {

        private final ToolSession session;
        private SessionWorkspace workspace;
        private Supplier<SessionWorkspace> userWorkspace;
        private UserQuestions userQuestions;
        private ToolProgress progress;
        private Duration timeLimit;
        private SessionLimits limits;
        private ToolRunContext runContext;
        private StroomLinks links;
        private String localZoneId;
        private Supplier<UserTimeZone> preferredTimeZone;
        private ModelSideCalls sideCalls;
        private ChatPlace chatPlace;

        private Builder(final ToolSession session) {
            this.session = session;
        }

        /// @param workspace The session's workspace, or null if it has none.
        /// @return This builder.
        public Builder workspace(final SessionWorkspace workspace) {
            this.workspace = workspace;
            return this;
        }

        /// @param userWorkspace Gives the user's own workspace (see [ToolCallContext#userWorkspace()]) when first
        ///                      asked for, or null if the session has none.
        /// @return This builder.
        public Builder userWorkspace(final Supplier<SessionWorkspace> userWorkspace) {
            this.userWorkspace = userWorkspace;
            return this;
        }

        /// @param userQuestions How to ask the user questions; [UserQuestions#NONE] if not given.
        /// @return This builder.
        public Builder userQuestions(final UserQuestions userQuestions) {
            this.userQuestions = userQuestions;
            return this;
        }

        /// @param progress Where to report progress; [ToolProgress#NONE] if not given.
        /// @return This builder.
        public Builder progress(final ToolProgress progress) {
            this.progress = progress;
            return this;
        }

        /// @param timeLimit The time limit of a call, or null for none.
        /// @return This builder.
        public Builder timeLimit(final Duration timeLimit) {
            this.timeLimit = timeLimit;
            return this;
        }

        /// @param limits The limits that apply to the session's calls, or null for [SessionLimits#DEFAULTS] (and no
        ///               time limit, unless one is given).
        /// @return This builder.
        public Builder limits(final SessionLimits limits) {
            this.limits = limits;
            return this;
        }

        /// @param runContext The agent run the call is part of, or null.
        /// @return This builder.
        public Builder runContext(final ToolRunContext runContext) {
            this.runContext = runContext;
            return this;
        }

        /// @param links How to make links to Stroom objects for the caller; [StroomLinks#CHAT] if not given.
        /// @return This builder.
        public Builder links(final StroomLinks links) {
            this.links = links;
            return this;
        }

        /// @param localZoneId The time zone id of the user's browser, or null if it isn't known.
        /// @return This builder.
        public Builder localZoneId(final String localZoneId) {
            this.localZoneId = localZoneId;
            return this;
        }

        /// @param preferredTimeZone Gives the user's Stroom time zone preference when a tool first asks for it (it
        ///                          is asked at most once in the call), giving null if it can't be read; or null if
        ///                          it isn't known.
        /// @return This builder.
        public Builder preferredTimeZone(final Supplier<UserTimeZone> preferredTimeZone) {
            this.preferredTimeZone = preferredTimeZone;
            return this;
        }

        /// @param sideCalls How a tool may ask a model outside the chat's conversation; [ModelSideCalls#NONE] if
        ///                  not given.
        /// @return This builder.
        public Builder sideCalls(final ModelSideCalls sideCalls) {
            this.sideCalls = sideCalls;
            return this;
        }

        /// @param chatPlace Where the chat stands at the call ([ChatPlace]); [ChatPlace#NONE] if not given.
        /// @return This builder.
        public Builder chatPlace(final ChatPlace chatPlace) {
            this.chatPlace = chatPlace;
            return this;
        }

        /// @return The context.
        public ToolCallContext build() {
            return new ToolCallContext(this);
        }
    }
}
