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

import stroom.ai.impl.tools.skills.SkillRunPlan.Way;
import stroom.util.json.JsonUtil;

import org.junit.jupiter.api.Test;

import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

class TestSkillRunPlan {

    /// Every step an explicit call: runs by code.
    static final String CODE_SKILL = """
            # Logon review

            Reviews a person's logons.

            ## Parameters
            - index (required): the logon index.
            - days (default 7): how many days back.

            ## Steps
            1. Count the person's logons:
               ```json
               {"tool": "count_logons", "arguments": {"index": "{index}", "person": "{person}", "days": "{days}"}}
               ```
            2. Write the findings:
               ```json
               {"tool": "write_findings", "arguments": {"person": "{person}"}}
               ```

            ## Output
            A skill-findings.csv.
            """;

    /// A judgement step (no call): runs by the model.
    static final String MODEL_SKILL = """
            # Transfer review

            Reviews a person's transfers.

            ## Parameters
            - index (required): the transfer index.

            ## Steps
            1. Find the person's transfers:
               ```json
               {"tool": "count_logons", "arguments": {"index": "{index}", "person": "{person}"}}
               ```
            2. Judge whether each transfer is business as usual for the role.

            ## Output
            Findings for each unusual transfer.
            """;

    @Test
    void aSkillOfExplicitCallsRunsByCode() {
        final SkillRunPlan plan = plan(CODE_SKILL);

        assertThat(plan.way()).isEqualTo(Way.CODE);
        assertThat(plan.calls()).extracting(SkillRunPlan.PlannedCall::tool)
                .containsExactly("count_logons", "write_findings");
        assertThat(plan.judgementSteps()).isEmpty();
        assertThat(plan.describe()).startsWith("runs: code")
                .contains("2 calls (count_logons, write_findings)");
    }

    @Test
    void aSkillWithAJudgementStepRunsByTheModelNamingTheStep() {
        final SkillRunPlan plan = plan(MODEL_SKILL);

        assertThat(plan.way()).isEqualTo(Way.MODEL);
        assertThat(plan.judgementSteps()).containsExactly(2);
        assertThat(plan.describe()).startsWith("runs: model (judgement step 2:");
    }

    @Test
    void anIncompleteCallMeansItCantBeRunPerPerson() {
        assertThat(plan(CODE_SKILL.replace("\"{index}\"", "\"[[the logon index]]\"")).describe())
                .isEqualTo("runs: not by run_skill (step 1's call has a template's [[...]] placeholder still "
                           + "to fill)");
        assertThat(plan(CODE_SKILL.replace("\"{index}\"", "\"...\"")).problems())
                .containsExactly("step 1's call leaves a value out ('...')");
        assertThat(plan(CODE_SKILL.replace("{days}", "{weeks}")).problems())
                .containsExactly("step 1's call uses {weeks}, which isn't one of its parameters (or {person})");
        assertThat(plan(CODE_SKILL.replace("{\"tool\": \"write_findings\", ", "{")).problems().getFirst())
                .startsWith("step 2's call can't be read: it doesn't name its tool");
        assertThat(plan(CODE_SKILL).way()).isEqualTo(Way.CODE);
    }

    @Test
    void aSkillWithNoStepsOrNoCallsCantBeRunPerPerson() {
        assertThat(plan("# Empty\n\nNothing.\n").problems()).containsExactly("it has no numbered steps");
        assertThat(plan("# Prose\n\nWords.\n\n## Steps\n1. Look around.\n2. Think.\n").problems())
                .containsExactly("no step makes a call, so there is nothing of a person's to run or judge");
        assertThat(plan("# Prose\n\nWords.\n\n## Steps\n1. Look around.\n").way()).isEqualTo(Way.NONE);
    }

    @Test
    void theTextBeforeTheFirstNumberedStepIsNotAJudgementStep() {
        final SkillRunPlan plan = plan(CODE_SKILL.replace("## Steps\n", "## Steps\nRead these first.\n\n"));

        assertThat(plan.way()).isEqualTo(Way.CODE);
    }

    @Test
    void eachValueIsPutInItsCallsAndTheParametersUsedAreKnown() {
        final SkillRunPlan plan = plan(CODE_SKILL);

        final String arguments = SkillRunPlan.arguments(plan.calls().getFirst(), Map.of("index", "logons-1",
                "person", "O'Brien \"Jo\"", "days", "14"));

        assertThat(JsonUtil.readValue(arguments, Map.class)).isEqualTo(Map.of("index", "logons-1", "person",
                "O'Brien \"Jo\"", "days", "14"));
        assertThat(plan.uses("person")).isTrue();
        assertThat(plan.uses("user")).isFalse();
    }

    private static SkillRunPlan plan(final String markdown) {
        return SkillRunPlan.of(SkillDoc.parse(markdown).skills().getFirst());
    }
}
