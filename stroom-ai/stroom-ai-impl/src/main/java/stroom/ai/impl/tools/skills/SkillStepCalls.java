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

package stroom.ai.impl.tools.skills;

import stroom.ai.impl.AiAuditLog;
import stroom.ai.impl.CurrentToolGrants;
import stroom.ai.impl.ToolConsent;
import stroom.ai.impl.ToolConsentGate;
import stroom.ai.impl.ToolGrants;
import stroom.ai.impl.tools.BuiltInTools;
import stroom.ai.impl.tools.StroomTool;
import stroom.ai.impl.tools.ToolCall;
import stroom.ai.impl.tools.ToolCallContext;
import stroom.ai.impl.tools.ToolCallGuard;
import stroom.ai.impl.tools.ToolName;
import stroom.ai.impl.tools.ToolResult;
import stroom.ai.impl.tools.ToolSession;
import stroom.ai.impl.workspace.ToolTimeoutException;
import stroom.task.api.TaskTerminatedException;
import stroom.util.logging.LambdaLogger;
import stroom.util.logging.LambdaLoggerFactory;
import stroom.util.logging.LogUtil;
import stroom.util.shared.NullSafe;

import jakarta.inject.Inject;
import jakarta.inject.Provider;
import jakarta.inject.Singleton;

import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

/// Makes the calls of a skill's steps that `run_skill` runs by code, each as the session would make it directly:
/// the tool offered to the user (one of Stroom's own, granted by their tool policies, and over MCP not one only for
/// the chat), the call allowed by the policies, the consent rules' verdict (in the chat, [ToolConsent]'s), the same
/// guard ([ToolCallGuard]) and the same audit as a direct call ([AiAuditLog]).
///
/// The safe option where a step would need the user (decided for `run_skill`, as the design left it open): a call
/// that could change anything (a write, even to the workspace, as over MCP that needs the user's approval), or
/// that the consent rules would ask the user about, is refused in a code run and never made, so a skill run for
/// many people never makes a change nobody looked at. A step can't ask the user anything either (its context has
/// no forms, [ToolCallContext#forStepCall]), and `run_skill` itself is never a step.
@Singleton
public class SkillStepCalls {

    private static final LambdaLogger LOGGER = LambdaLoggerFactory.getLogger(SkillStepCalls.class);

    /// The tools a step may never call: `run_skill` (no run within a run), and `ask_user` (a step can't ask).
    static final Set<String> NEVER = Set.of(ToolName.RUN_SKILL.id(), ToolName.ASK_USER.id());

    private final Provider<BuiltInTools> builtInToolsProvider;
    private final Provider<AiAuditLog> auditLogProvider;
    private final ToolCallGuard guard;
    // The user's tool policies and the chat's consent rules: unbound only in a test's wiring, where every step is
    // refused (never made unchecked).
    private CurrentToolGrants grants;
    private ToolConsentGate consentGate;

    /// @param builtInToolsProvider Stroom's own tools.
    /// @param auditLogProvider     Audits each call.
    /// @param guard                What every call goes through.
    @Inject
    SkillStepCalls(final Provider<BuiltInTools> builtInToolsProvider,
                   final Provider<AiAuditLog> auditLogProvider,
                   final ToolCallGuard guard) {
        this.builtInToolsProvider = builtInToolsProvider;
        this.auditLogProvider = auditLogProvider;
        this.guard = guard;
    }

    /// @param grants      The user's tool policies.
    /// @param consentGate The chat's consent rules.
    SkillStepCalls(final Provider<BuiltInTools> builtInToolsProvider,
                   final Provider<AiAuditLog> auditLogProvider,
                   final ToolCallGuard guard,
                   final CurrentToolGrants grants,
                   final ToolConsentGate consentGate) {
        this(builtInToolsProvider, auditLogProvider, guard);
        this.grants = grants;
        this.consentGate = consentGate;
    }

    /// @param grants What the user's tool policies grant.
    @com.google.inject.Inject(optional = true)
    void setGrants(final CurrentToolGrants grants) {
        this.grants = grants;
    }

    /// @param consentGate The chat's consent rules.
    @com.google.inject.Inject(optional = true)
    void setConsentGate(final ToolConsentGate consentGate) {
        this.consentGate = consentGate;
    }

    /// Checks a call as it would be made, without making it or auditing it: for refusing a whole run before any
    /// person's calls are made.
    ///
    /// @param context   The `run_skill` call's context.
    /// @param tool      The step's tool.
    /// @param arguments Its arguments as JSON.
    /// @return Why it would be refused, or empty if it would be made.
    public Optional<String> refusal(final ToolCallContext context, final String tool, final String arguments) {
        return refusal(context, tool, arguments, currentGrants()).map(Refusal::text);
    }

    /// Makes a step's call, as a direct call of the session would be made, and audits it.
    ///
    /// @param context   The step's context ([ToolCallContext#forStepCall]).
    /// @param tool      The step's tool.
    /// @param arguments Its arguments as JSON.
    /// @param why       What the audit says the call was for, e.g. `run_skill 'Leaver review' for P1001`.
    /// @return What became of it.
    /// @throws TaskTerminatedException if the call was stopped.
    /// @throws ToolTimeoutException    if it ran past the time limit.
    public Outcome call(final ToolCallContext context, final String tool, final String arguments, final String why) {
        final ToolSession session = context.session();
        final boolean unattended = session.isChat() && consentGate != null && consentGate.isUserAway(session);
        final Optional<Refusal> refused = refusal(context, tool, arguments, currentGrants());
        if (refused.isPresent()) {
            audit(session, tool, arguments, refused.get().outcome() + " (" + why + ")", false, unattended);
            return new Outcome(false, true, refused.get().text());
        }
        final StroomTool stroomTool = builtInToolsProvider.get().tool(tool).orElseThrow();
        final ToolCall call = new ToolCall(UUID.randomUUID().toString(), tool, arguments);
        final ToolResult result;
        try {
            result = guard.run(stroomTool, call, context, stroomTool::execute);
        } catch (final TaskTerminatedException | ToolTimeoutException e) {
            audit(session, tool, arguments, "Stopped (" + why + ")", false, unattended);
            throw e;
        } catch (final RuntimeException e) {
            LOGGER.warn(() -> LogUtil.message("Tool '{}' failed as a skill's step: {}", tool, e.getMessage()), e);
            audit(session, tool, arguments, "Failed (" + why + ")", false, unattended);
            return new Outcome(false, false, "Error running tool '" + tool + "': "
                                             + NullSafe.nonBlankStringElse(e.getMessage(), e.toString()));
        }
        final String text = NullSafe.string(result.text());
        final boolean error = result.isError() || text.startsWith("Error");
        audit(session, tool, arguments, (error
                ? "Failed"
                : "Run") + " (" + why + ")", !error, unattended);
        return new Outcome(!error, false, text);
    }

    // The user's grants; none (every step refused) where no policies are bound.
    private ToolGrants currentGrants() {
        return grants == null
                ? ToolGrants.NONE
                : Objects.requireNonNullElse(grants.forCurrentUser(), ToolGrants.NONE);
    }

    private Optional<Refusal> refusal(final ToolCallContext context,
                                      final String tool,
                                      final String arguments,
                                      final ToolGrants grants) {
        final BuiltInTools builtInTools = builtInToolsProvider.get();
        final ToolSession session = context.session();
        final StroomTool stroomTool = builtInTools.tool(tool).orElse(null);
        if (stroomTool == null || NEVER.contains(tool)
            || (!session.isChat() && stroomTool.isChatOnly())
            || !grants.offers(stroomTool.category(), stroomTool.isReadOnly(), stroomTool.hasReadOnlyCalls())) {
            return Optional.of(new Refusal("No such tool", "Not run: '" + tool + "' isn't a tool a skill's step "
                                                           + "can call here (only Stroom's own tools your "
                                                           + "policies grant, never " + String.join(" or ",
                    NEVER.stream().sorted().toList()) + ")."));
        }
        final boolean readOnlyCall = stroomTool.isReadOnly(new ToolCall(null, tool, arguments));
        if (!grants.allowsCall(stroomTool.category(), readOnlyCall)) {
            return Optional.of(new Refusal("Not allowed by tool policy", "Not run: your tool policies don't "
                                                                         + "allow this call of '" + tool + "'."));
        }
        if (!readOnlyCall) {
            return Optional.of(new Refusal("Refused: a change in a code run", "Not run: this call of '" + tool
                                                                              + "' would change something, and "
                                                                              + "run_skill makes only calls that "
                                                                              + "read, so nothing is changed "
                                                                              + "without your approval of each "
                                                                              + "change. Make it directly, or "
                                                                              + "write findings with table out."));
        }
        if (session.isChat() && consentGate == null) {
            return Optional.of(new Refusal("Refused: no consent rules", "Not run: the chat's consent rules "
                                                                        + "can't be checked here."));
        }
        if (session.isChat()) {
            final ToolConsentGate gate = consentGate;
            final ToolConsent.Verdict verdict = gate.checkCall(session, tool, arguments, builtInTools, null,
                    gate.isUserAway(session));
            if (verdict.kind() != ToolConsent.Kind.RUN) {
                return Optional.of(new Refusal("Refused: needs approval in a code run", "Not run: this call of '"
                                                                                       + tool + "' needs your "
                                                                                       + "approval ("
                                                                                       + verdict.reason()
                                                                                       + "), which a code run "
                                                                                       + "never asks for. Make "
                                                                                       + "it directly."));
            }
        }
        return Optional.empty();
    }

    private void audit(final ToolSession session,
                       final String tool,
                       final String arguments,
                       final String outcome,
                       final boolean success,
                       final boolean unattended) {
        auditLogProvider.get().toolCall(session, tool, arguments, outcome, success, unattended);
    }


    // --------------------------------------------------------------------------------


    /// What became of a step's call.
    ///
    /// @param ran     True if it was made and didn't fail.
    /// @param refused True if it wasn't made, as a direct call wouldn't be (or would need the user).
    /// @param text    Its result's text, or why it wasn't made.
    public record Outcome(boolean ran, boolean refused, String text) {

    }

    private record Refusal(String outcome, String text) {

    }
}
