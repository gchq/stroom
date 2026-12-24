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

package stroom.mcp.impl.e2e;

import stroom.util.json.JsonUtil;

import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

import static org.assertj.core.api.Assertions.assertThat;

class TestEvalPurviewManual {

    private static final String CASE = "170_jsonl_corvane_activity_reference_two_documents";

    @Test
    void theActivityReferenceIsOfTheSizeAskedWithASectionAServiceArea() {
        final Map<String, Object> evalCase = EvalCases.load(CASE);
        final EvalPurviewManual.Built built = built(evalCase);
        final String docs = (String) evalCase.get("source_docs");

        assertThat(built.sections()).hasSizeBetween(75, 95);
        assertThat(built.activities()).hasSizeGreaterThan(500);
        assertThat(docs.length()).isBetween(60 * EvalManuals.PAGE_CHARS * 95 / 100,
                60 * EvalManuals.PAGE_CHARS * 115 / 100);
        assertThat(docs.lines().filter(line -> line.startsWith("### "))).hasSize(built.sections().size());
        assertThat(docs.lines().filter(line -> line.equals("| Friendly name | Operation | Description |")))
                .hasSize(built.sections().size());
    }

    @Test
    void theActivityReferenceHasNoExampleRecordAndNeverNamesTheWorkload() {
        final Map<String, Object> evalCase = EvalCases.load(CASE);
        final String docs = (String) evalCase.get("source_docs");

        assertThat(docs).doesNotContain("{\"").doesNotContain("Workload").doesNotContain("RecordType");
    }

    @Test
    void theDetailedPropertiesNameEveryPropertyTheRecordsHold() {
        final Map<String, Object> evalCase = EvalCases.load(CASE);
        final String properties = String.valueOf(((Map<?, ?>) ((List<?>) evalCase.get("source_docs_more")).getFirst())
                .get("text"));
        final StringBuilder records = new StringBuilder((String) evalCase.get("sample"))
                .append(evalCase.get("beyond_sample"));
        heldBack(evalCase).forEach(entry -> records.append(entry.get("records")));

        final Set<String> keys = records.toString().lines()
                .flatMap(line -> ((Map<?, ?>) JsonUtil.readValue(line, Map.class)).keySet().stream())
                .map(String::valueOf)
                .collect(Collectors.toSet());
        assertThat(keys).contains("Operation", "Workload", "RecordType", "UserId", "ClientIP", "ObjectId")
                .allSatisfy(key -> assertThat(properties).contains("| " + key + " |"));
        assertThat(EvalPurviewManual.recordProperties()).containsAll(keys);
    }

    @Test
    void theSampleHoldsOnlyTheSampledActivities() {
        final Map<String, Object> evalCase = EvalCases.load(CASE);
        final EvalPurviewManual.Built built = built(evalCase);
        final Set<String> sampled = built.sampled().stream()
                .map(activity -> activity.operation() + "/" + activity.section().service().name())
                .collect(Collectors.toSet());

        final List<String> lines = ((String) evalCase.get("sample")).lines().toList();
        assertThat(lines).hasSize(2 * built.sampled().size() + 1).allSatisfy(line -> {
            final Map<?, ?> record = JsonUtil.readValue(line, Map.class);
            assertThat(sampled).contains(record.get("Operation") + "/" + record.get("Workload"));
        });
        assertThat(built.sampled()).hasSize(36);
        assertThat(built.sampled().stream().map(activity -> activity.section().service().name()).distinct())
                .hasSizeLessThanOrEqualTo(5);
    }

    @Test
    void everyDocumentedOperationHasItsOwnTypeId() {
        // Two services naming one action differently (RemoveReport, ReportDeleted) are two documented messages, so
        // two event types: the second named with its service, as a shared operation's are.
        final EvalPurviewManual.Built built = built(EvalCases.load(CASE));

        final Map<String, List<String>> operationsByTypeId = built.activities().stream()
                .collect(Collectors.groupingBy(EvalPurviewManual.Activity::typeId,
                        Collectors.mapping(EvalPurviewManual.Activity::operation, Collectors.toList())));
        assertThat(operationsByTypeId).allSatisfy((typeId, operations) -> assertThat(operations)
                .as("operations of %s", typeId)
                .hasSize(1));
        assertThat(operationsByTypeId).hasSize(built.activities().size());
    }

    @Test
    void sixOperationsAreSharedByTwoServicesAndTheirRulesTellThemApartByTheWorkload() {
        final Map<String, Object> evalCase = EvalCases.load(CASE);
        final EvalPurviewManual.Built built = built(evalCase);

        final Map<String, List<EvalPurviewManual.Activity>> shared = built.activities().stream()
                .filter(EvalPurviewManual.Activity::shared)
                .collect(Collectors.groupingBy(EvalPurviewManual.Activity::operation));
        assertThat(shared).hasSize(6).allSatisfy((operation, activities) -> {
            assertThat(activities).hasSize(2);
            assertThat(activities.get(0).section().service()).isNotEqualTo(activities.get(1).section().service());
        });
        final EvalPurviewManual.Activity unseen = built.heldBack().getFirst();
        assertThat(unseen.shared()).isTrue();
        assertThat(built.sampled()).anySatisfy(activity -> assertThat(activity.operation())
                .isEqualTo(unseen.operation()));
        assertThat(rules(evalCase)).filteredOn(rule -> JsonUtil.writeValueAsString(rule, false)
                        .contains("\"value\":\"" + unseen.typeId() + "\""))
                .singleElement()
                .satisfies(rule -> assertThat(JsonUtil.writeValueAsString(rule.get("when"), false))
                        .contains("json.Workload").contains(unseen.section().service().name()));
    }

    @Test
    void aSecondSharedOperationIsGivenNoWorkloadSoItsPairIsKeptUnverifiedAndNeverTranslatedByIt() {
        final Map<String, Object> evalCase = EvalCases.load(CASE);
        final EvalPurviewManual.Built built = built(evalCase);
        final List<EvalPurviewManual.Activity> loose = built.loose();

        assertThat(loose).hasSize(2).allSatisfy(activity -> assertThat(activity.shared()).isTrue())
                .doesNotContainAnyElementsOf(built.sampled());
        assertThat(loose.get(0).operation()).isEqualTo(loose.get(1).operation())
                .isNotEqualTo(built.heldBack().getFirst().operation());
        final List<String> typeIds = loose.stream().map(EvalPurviewManual.Activity::typeId).toList();
        // No rule writes either: the reference leaves them to the draft, which recognises neither by the operation.
        assertThat(rules(evalCase)).noneMatch(rule -> typeIds.stream().anyMatch(typeId -> JsonUtil
                .writeValueAsString(rule, false).contains("\"value\":\"" + typeId + "\"")));
        assertThat(heldBack(evalCase).getLast()).containsEntry("forbidden_type_ids", typeIds);
    }

    @Test
    void theDocumentationsErrorsAreWrittenIn() {
        final Map<String, Object> evalCase = EvalCases.load(CASE);
        final EvalPurviewManual.Built built = built(evalCase);
        final String docs = (String) evalCase.get("source_docs");
        final EvalPurviewManual.Errors errors = built.errors();

        assertThat(errors.spelling()).hasSize(8).allSatisfy((activity, spelt) -> {
            assertThat(docs).contains("| " + spelt + " |");
            assertThat(spelt).isNotEqualTo(activity.operation());
            assertThat(spelt.replaceAll("[^A-Za-z0-9]", "")).isEqualTo(activity.operation());
        });
        assertThat(errors.spelling().keySet()).containsAll(built.respelt());
        final List<EvalPurviewManual.Activity> together = errors.together();
        assertThat(docs).contains("| " + together.get(0).operation() + together.get(1).operation() + " |")
                .doesNotContain("| " + together.get(1).operation() + " |");
        final List<EvalPurviewManual.Activity> swapped = List.copyOf(errors.swapped());
        assertThat(swapped).hasSize(2);
        assertThat(docs).contains("| " + swapped.get(0).operation() + " | " + swapped.get(1).description() + " |")
                .contains("| " + swapped.get(1).operation() + " | " + swapped.get(0).description() + " |");
        final String misspelt = built.beyondType().operation();
        assertThat(docs).contains("| " + misspelt + " |");
        assertThat((String) evalCase.get("beyond_sample")).contains("\"Operation\":\"" + misspelt + "\"");
    }

    @Test
    void sectionsNeedingALicenceAreNeverInTheFeed() {
        final Map<String, Object> evalCase = EvalCases.load(CASE);
        final EvalPurviewManual.Built built = built(evalCase);
        final String docs = (String) evalCase.get("source_docs");

        assertThat(built.errors().gates()).hasSize(8);
        assertThat(docs.lines().filter(line -> line.startsWith("> **Note:**"))).hasSize(8);
        final Set<EvalPurviewManual.Section> gated = built.errors().gates().keySet();
        assertThat(built.sampled()).noneMatch(activity -> gated.contains(activity.section()));
        assertThat(built.heldBack()).noneMatch(activity -> gated.contains(activity.section()));
        assertThat(gated).doesNotContain(built.beyondType().section());
    }

    @Test
    void theHeldBackActivitiesAreUnseenAndEachMustHoldItsTypeId() {
        final Map<String, Object> evalCase = EvalCases.load(CASE);
        final EvalPurviewManual.Built built = built(evalCase);

        assertThat(built.heldBack()).hasSize(6).doesNotContainAnyElementsOf(built.sampled())
                .doesNotContain(built.beyondType());
        assertThat(heldBack(evalCase)).hasSize(7);
        assertThat(heldBack(evalCase).subList(0, 6)).allSatisfy(entry -> assertThat(entry.get("holds_values"))
                .asInstanceOf(org.assertj.core.api.InstanceOfAssertFactories.LIST).hasSize(3));
        assertThat(built.errors().spelling()).containsKey(built.heldBack().get(1));
        assertThat(built.errors().spelling().get(built.heldBack().get(1))).endsWith(".");
    }

    @Test
    void anOperationIsMisspeltAsItsDevelopersMight() {
        assertThat(EvalPurviewManual.misspelling("GetGroup")).isEqualTo("GetGruop");
        assertThat(EvalPurviewManual.misspelling("SettingRenamed")).isEqualTo("SetingRenamed");
        assertThat(EvalPurviewManual.spaced("SharingLinkCreated")).isEqualTo("Sharing Link Created");
    }

    @SuppressWarnings("unchecked")
    private static EvalPurviewManual.Built built(final Map<String, Object> evalCase) {
        return EvalPurviewManual.generate((Map<String, Object>) evalCase.get(EvalManuals.KEY));
    }

    @SuppressWarnings("unchecked")
    private static List<Map<String, Object>> heldBack(final Map<String, Object> evalCase) {
        return (List<Map<String, Object>>) ((Map<String, Object>) evalCase.get("expected")).get("held_back");
    }

    @SuppressWarnings("unchecked")
    private static List<Map<String, Object>> rules(final Map<String, Object> evalCase) {
        return (List<Map<String, Object>>) ((Map<String, Object>) ((Map<String, Object>) evalCase.get("reference"))
                .get("mapping")).get("events");
    }
}
