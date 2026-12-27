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

import stroom.ai.impl.tools.ToolRefusal;
import stroom.ai.impl.tools.indexing.FieldPlan;
import stroom.ai.impl.tools.indexing.IndexVariable;
import stroom.ai.impl.tools.indexing.PlanFunction;
import stroom.ai.impl.tools.indexing.PlannedField;

import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/// What a draft shows of its plan's value expressions and index names over the sample, and what it refuses.
class TestPlanSampleValues {

    private static final String NS = "event-logging:3";
    private static final String CODE = "if (matches(., '^\\d+@')) then replace(., '^(\\d+)@.*$', '$1') else ()";

    @Test
    void theValuesEachExpressionGivesAndTheIndexNamesAreShownWithTheTable() {
        final FieldPlan plan = plan(List.of(PlannedField.builder().name("event.code").type("long")
                        .source("EventDetail/TypeId").expression(CODE).build()),
                "windows-{_log}-v1", List.of(new IndexVariable("_log", List.of(),
                        "replace(EventDetail/TypeId, '^[^@]*@([^@]+)@.*$', '$1')", "other")));

        final PlanSampleValues.Sampled sampled = PlanSampleValues.of(plan, List.of(event("4624@Security@1"),
                event("4634@Security@0"), event("7@System@2")), List.of());

        assertThat(sampled.markdown()).contains("### Values the expressions give over the sample (3 events)")
                .contains("| `event.code` | `" + CODE + "` | 3 of 3 | `4624`, `4634`, `7` |")
                .contains("### Index names over the sample (3 events)")
                .contains("| `windows-security-v1` | 2 |")
                .contains("| `windows-system-v1` | 1 |");
        assertThat(sampled.notes()).isEmpty();
        final Map<String, Object> result = new LinkedHashMap<>();
        result.put("draft_notes", List.of("an earlier note"));
        sampled.addTo(result);
        assertThat(result).containsKey(IndexPlans.SHOWN_WITH_TABLE)
                .containsKey(PlanSampleValues.SAMPLE_VALUES)
                .containsEntry(PlanSampleValues.INDEX_NAMES, Map.of("windows-security-v1", 2, "windows-system-v1",
                        1))
                .containsEntry("draft_notes", List.of("an earlier note"));
    }

    @Test
    void valuesIdenticalToTheSourceAndFieldsLeftEmptyAreNoted() {
        final FieldPlan plan = plan(List.of(
                PlannedField.builder().name("event.code").type("keyword").source("EventDetail/TypeId")
                        .expression("replace(., '^(\\d+)@.*$', '$1')").build(),
                PlannedField.builder().name("event.kind").type("keyword").source("EventDetail/TypeId")
                        .expression("if (starts-with(., 'x')) then 'x' else ()").build()),
                "windows", List.of());

        final PlanSampleValues.Sampled sampled = PlanSampleValues.of(plan, List.of(event("4624@Security@1"),
                event("heartbeat")), List.of());

        assertThat(sampled.notes()).anySatisfy(note -> assertThat(note).startsWith("event.code: 1 of the 2 values")
                .contains("unchanged").contains("if (matches(., '<pattern>'))"));
        assertThat(sampled.notes()).anySatisfy(note -> assertThat(note).startsWith("event.kind: its value expression "
                                                                                   + "gives no value"));
    }

    @Test
    void theFunctionsAreCalledOverTheSampleAndOneNoExpressionCallsIsNoted() {
        final FieldPlan plan = plan(List.of(PlannedField.builder().name("event.code").type("long")
                .source("EventDetail/TypeId").expression("plan:part(., 1)").build()), "windows", List.of())
                .withFunctions(List.of(new PlanFunction("part", List.of("t", "n"), "xs:string?",
                                "tokenize(string($t), '@')[$n]"),
                        new PlanFunction("upper", List.of("s"), null, "upper-case($s)")));

        final PlanSampleValues.Sampled sampled = PlanSampleValues.of(plan, List.of(event("4624@Security@1"),
                event("7@System@2")), List.of());

        assertThat(sampled.markdown()).contains("| `event.code` | `plan:part(., 1)` | 2 of 2 | `4624`, `7` |");
        assertThat(sampled.notes()).singleElement().asString().startsWith("function upper is called by no field "
                                                                          + "value or index variable");
        // A plan with functions but no expression calling any reads no events, and still says so.
        final FieldPlan uncalled = plan(List.of(), "windows", List.of())
                .withFunctions(List.of(new PlanFunction("upper", List.of("s"), null, "upper-case($s)")));
        assertThat(PlanSampleValues.read(null, uncalled, List.of(1L)).notes()).singleElement().asString()
                .contains("function upper");
    }

    @Test
    void recordsReadOnceShowTheExpressionsAndNothingForAPlanWithoutAny() {
        final PlanSampleValues.Read read = new PlanSampleValues.Read(List.of(event("4624@Security@1")),
                List.of("9 (no records)"));
        final FieldPlan plan = plan(List.of(PlannedField.builder().name("event.code").type("long")
                .source("EventDetail/TypeId").expression(CODE).build()), "windows", List.of());

        assertThat(PlanSampleValues.of(plan, read).markdown()).contains("| `event.code` | `" + CODE + "` | 1 of 1 |");
        assertThat(PlanSampleValues.of(plan, read).notes()).singleElement().asString()
                .isEqualTo("Streams not read to show what the plan's expressions give: 9 (no records)");
        // Nothing to evaluate: nothing shown, whatever was read.
        assertThat(PlanSampleValues.of(plan(List.of(PlannedField.of("user.name", "keyword", "EventSource/User/Id")),
                "windows", List.of()), read)).isSameAs(PlanSampleValues.Sampled.NONE);
    }

    @Test
    void anExpressionFailingOnTheSampleIsRefused() {
        final FieldPlan plan = plan(List.of(PlannedField.builder().name("event.code").type("long")
                .source("EventDetail/TypeId").expression("xs:integer(.)").build()), "windows", List.of());

        assertThatThrownBy(() -> PlanSampleValues.of(plan, List.of(event("4624@Security@1")), List.of()))
                .isInstanceOf(ToolRefusal.class).hasMessageContaining("FORG0001")
                .hasMessageContaining("Nothing was kept");
    }

    @Test
    void aZeroLengthMatchBehindAGuardIsRefusedOnTheSample() {
        final FieldPlan plan = plan(List.of(PlannedField.builder().name("event.code").type("keyword")
                .source("EventDetail/TypeId").expression("if (contains(., '@')) then replace(., '\\d*', '') else ()")
                .build()), "windows", List.of());

        assertThatThrownBy(() -> PlanSampleValues.of(plan, List.of(event("4624@Security@1")), List.of()))
                .isInstanceOf(ToolRefusal.class).hasMessageContaining("FORX0003");
    }

    @Test
    void valuesThatAreNotNumbersInANumberFieldAreRefused() {
        final FieldPlan plan = plan(List.of(PlannedField.builder().name("event.code").type("long")
                .source("EventDetail/TypeId").expression("replace(., '@.*$', '')").build()), "windows", List.of());

        assertThatThrownBy(() -> PlanSampleValues.of(plan, List.of(event("4624@Security@1"), event("heartbeat")),
                List.of()))
                .isInstanceOf(ToolRefusal.class).hasMessageContaining("'heartbeat'")
                .hasMessageContaining("aren't numbers");
    }

    @Test
    void anIndexNameElasticsearchWouldRefuseIsRefused() {
        // Every value is lower-cased and its invalid characters made hyphens: one starting the name is refused.
        final FieldPlan plan = plan(List.of(), "{_log}-v1", List.of(new IndexVariable("_log", List.of(),
                "EventDetail/TypeId", "other")));

        assertThatThrownBy(() -> PlanSampleValues.of(plan, List.of(event("/security")), List.of()))
                .isInstanceOf(ToolRefusal.class).hasMessageContaining("-security-v1")
                .hasMessageContaining("starts with -");
    }

    @Test
    void noEventsReadIsNotedAndNothingShown() {
        final FieldPlan plan = plan(List.of(PlannedField.builder().name("event.code").type("long")
                .source("EventDetail/TypeId").expression(CODE).build()), "windows", List.of());

        final PlanSampleValues.Sampled sampled = PlanSampleValues.of(plan, List.of(), List.of("123: gone"));

        assertThat(sampled.markdown()).isNull();
        assertThat(sampled.notes()).hasSize(2).first().asString().contains("123: gone");
    }

    private static FieldPlan plan(final List<PlannedField> fields,
                                  final String indexName,
                                  final List<IndexVariable> variables) {
        final List<PlannedField> all = new ArrayList<>();
        all.add(PlannedField.of("@timestamp", "date", "EventTime/TimeCreated"));
        all.addAll(fields);
        return FieldPlan.of("elasticsearch", indexName, "@timestamp", all).withIndexVariables(variables);
    }

    private static String event(final String typeId) {
        return "<Events xmlns=\"" + NS + "\"><Event><EventTime><TimeCreated>2026-01-01T00:00:00.000Z</TimeCreated>"
               + "</EventTime><EventDetail><TypeId>" + typeId + "</TypeId></EventDetail></Event></Events>";
    }
}
