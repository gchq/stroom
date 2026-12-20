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

import stroom.ai.impl.ToolConsent;
import stroom.ai.impl.ToolGrants;
import stroom.ai.impl.tools.ToolCallContext;
import stroom.ai.impl.tools.ToolCallGuard;
import stroom.ai.impl.tools.ToolName;
import stroom.ai.impl.tools.ToolResult;
import stroom.ai.impl.tools.ToolSession;
import stroom.ai.impl.workspace.ToolTimeoutException;
import stroom.ai.shared.AiToolAccess;
import stroom.ai.shared.AiToolCategory;
import stroom.task.api.TaskTerminatedException;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.mockito.Mockito;

import java.nio.file.Path;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/// A skill's step is called as a direct call of the session is: Stroom's own tools only, the user's policies, the
/// chat's consent rules, the guard and the audit; never a change, never `run_skill` or `ask_user`.
class TestSkillStepCalls {

    private static final String WHY = "run_skill 'Logon review' for P1, step 1";

    @TempDir
    Path tempDir;

    private SkillRunWorld world;
    private SkillStepCalls stepCalls;

    @BeforeEach
    void setUp() {
        world = new SkillRunWorld(tempDir)
                .tool("count_logons", true, (call, context) -> ToolResult.text("3 logons"))
                .tool("failing", true, (call, context) -> ToolResult.text("Error: no such index"))
                .tool("throwing", true, (call, context) -> {
                    throw new IllegalStateException("broken");
                })
                .tool("stopped", true, (call, context) -> {
                    throw new TaskTerminatedException();
                })
                .tool("too_long", true, (call, context) -> {
                    throw new ToolTimeoutException();
                })
                .tool("write_file", false, (call, context) -> ToolResult.text("Wrote it"))
                .tool(ToolName.RUN_SKILL.id(), true, (call, context) -> ToolResult.text("ran"))
                .tool("ask_user", true, (call, context) -> ToolResult.text("asked"))
                .chatOnlyTool("read_turn");
        stepCalls = world.stepCalls();
    }

    @Test
    void aReadCallIsMadeAndAuditedAsADirectCallIs() {
        final SkillStepCalls.Outcome outcome = stepCalls.call(world.mcp(), "count_logons", "{\"person\":\"P1\"}",
                WHY);

        assertThat(outcome).isEqualTo(new SkillStepCalls.Outcome(true, false, "3 logons"));
        assertThat(world.calls).containsExactly("count_logons {\"person\":\"P1\"}");
        Mockito.verify(world.auditLog).toolCall(Mockito.any(), Mockito.eq("count_logons"),
                Mockito.eq("{\"person\":\"P1\"}"), Mockito.eq("Run (" + WHY + ")"), Mockito.eq(true),
                Mockito.eq(false));
    }

    @Test
    void aFailedCallIsAuditedAsFailed() {
        assertThat(stepCalls.call(world.mcp(), "failing", "{}", WHY).ran()).isFalse();
        assertThat(stepCalls.call(world.mcp(), "throwing", "{}", WHY).text())
                .isEqualTo("Error running tool 'throwing': broken");

        Mockito.verify(world.auditLog, Mockito.times(2)).toolCall(Mockito.any(), Mockito.any(), Mockito.any(),
                Mockito.eq("Failed (" + WHY + ")"), Mockito.eq(false), Mockito.eq(false));
    }

    @Test
    void aStopOrTheTimeLimitIsAuditedAndPassedOn() {
        assertThatThrownBy(() -> stepCalls.call(world.mcp(), "stopped", "{}", WHY))
                .isInstanceOf(TaskTerminatedException.class);
        assertThatThrownBy(() -> stepCalls.call(world.mcp(), "too_long", "{}", WHY))
                .isInstanceOf(ToolTimeoutException.class);

        Mockito.verify(world.auditLog, Mockito.times(2)).toolCall(Mockito.any(), Mockito.any(), Mockito.any(),
                Mockito.eq("Stopped (" + WHY + ")"), Mockito.eq(false), Mockito.eq(false));
    }

    @Test
    void aCallThatWouldChangeSomethingIsNeverMade() {
        final SkillStepCalls.Outcome outcome = stepCalls.call(world.mcp(), "write_file", "{\"path\":\"/outputs/a\"}",
                WHY);

        assertThat(outcome.refused()).isTrue();
        assertThat(outcome.text()).contains("would change something").contains("only calls that read");
        assertThat(world.calls).isEmpty();
        Mockito.verify(world.auditLog).toolCall(Mockito.any(), Mockito.eq("write_file"), Mockito.any(),
                Mockito.eq("Refused: a change in a code run (" + WHY + ")"), Mockito.eq(false), Mockito.eq(false));
    }

    @Test
    void runSkillAskUserAndToolsThatArentStroomsOwnAreNeverCalled() {
        for (final String tool : List.of(ToolName.RUN_SKILL.id(), "ask_user", "some_mcp_server_tool")) {
            assertThat(stepCalls.refusal(world.mcp(), tool, "{}")).get().asString()
                    .startsWith("Not run: '" + tool + "' isn't a tool a skill's step can call here");
        }
        assertThat(world.calls).isEmpty();
    }

    @Test
    void aChatOnlyToolIsRefusedOverMcpAsADirectCallWouldBe() {
        assertThat(stepCalls.refusal(world.mcp(), "read_turn", "{}")).isPresent();
        assertThat(stepCalls.refusal(chat(), "read_turn", "{}")).isEmpty();
    }

    @Test
    void theUsersToolPoliciesApply() {
        Mockito.when(world.grants.forCurrentUser()).thenReturn(ToolGrants.NONE);
        assertThat(stepCalls.refusal(world.mcp(), "count_logons", "{}")).get().asString()
                .contains("isn't a tool a skill's step can call here");

        Mockito.when(world.grants.forCurrentUser()).thenReturn(new ToolGrants(Map.of(AiToolCategory.SEARCH,
                AiToolAccess.READ_ONLY)));
        assertThat(stepCalls.refusal(world.mcp(), "count_logons", "{}")).isEmpty();
        assertThat(stepCalls.call(world.mcp(), "write_file", "{}", WHY).refused()).isTrue();
    }

    @Test
    void withNoPoliciesOrConsentRulesBoundEveryStepIsRefused() {
        final SkillStepCalls unbound = new SkillStepCalls(world::builtIns, () -> world.auditLog,
                new ToolCallGuard());

        assertThat(unbound.call(world.mcp(), "count_logons", "{}", WHY).refused()).isTrue();
        assertThat(unbound.refusal(chat(), "count_logons", "{}")).isPresent();
        assertThat(world.calls).isEmpty();
    }

    @Test
    void inTheChatTheConsentRulesDecideAndACallTheyWouldAskAboutIsRefused() {
        Mockito.when(world.consentGate.checkCall(Mockito.any(), Mockito.eq("count_logons"), Mockito.any(),
                Mockito.any(), Mockito.any(), Mockito.anyBoolean())).thenReturn(new ToolConsent.Verdict(
                ToolConsent.Kind.ASK, "the chat read untrusted content", null, false, false, List.of()));

        final SkillStepCalls.Outcome outcome = stepCalls.call(chat(), "count_logons", "{}", WHY);

        assertThat(outcome.refused()).isTrue();
        assertThat(outcome.text()).contains("needs your approval (the chat read untrusted content)")
                .contains("never asks for");
        assertThat(world.calls).isEmpty();
        Mockito.verify(world.consentGate).checkCall(Mockito.eq(ToolSession.chat(SkillRunWorld.CHAT_ID)),
                Mockito.eq("count_logons"), Mockito.eq("{}"), Mockito.any(), Mockito.isNull(), Mockito.eq(false));
    }

    @Test
    void aCallWhileTheUserIsAwayIsAuditedAsUnattended() {
        Mockito.when(world.consentGate.isUserAway(Mockito.any())).thenReturn(true);

        stepCalls.call(chat(), "count_logons", "{}", WHY);

        Mockito.verify(world.auditLog).toolCall(Mockito.any(), Mockito.any(), Mockito.any(),
                Mockito.eq("Run (" + WHY + ")"), Mockito.eq(true), Mockito.eq(true));
    }

    private ToolCallContext chat() {
        return ToolCallContext.builder(ToolSession.chat(SkillRunWorld.CHAT_ID)).workspace(world.workspace()).build();
    }
}
