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

import stroom.ai.impl.tools.JsonValues;
import stroom.ai.impl.tools.catalogue.Catalogue;
import stroom.ai.impl.tools.catalogue.CatalogueCheck;
import stroom.ai.impl.tools.catalogue.CatalogueCheckResult;
import stroom.ai.impl.tools.catalogue.CatalogueSample;
import stroom.ai.impl.tools.draft.DraftMapping;
import stroom.ai.impl.tools.draft.LocalCheck;
import stroom.ai.impl.tools.sample.ToolJson;

import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;

class TestCatalogueEvidence {

    private static final String SECURITY = "web.security.SecurityEventLogger";

    @Test
    void aRareValuePastTheCommonestTenIsShownWithItsCount() {
        // 2026-12-04 (PEGA over Splunk HEC): 30 application loggers and a security logger seen twice; only the ten
        // commonest values were shown, so the security records were never proposed.
        final Map<String, Object> evidence = evidence(logs(30, 600), Set.of(), null);

        final Map<String, Object> logger = field(evidence, "event.logger_name");
        final Map<String, Object> values = JsonValues.mapOrEmpty(logger.get("values"));
        // The ten commonest, then the twenty rarest, the security logger's first.
        assertThat(values).hasSize(30).containsEntry(SECURITY, 2);
        assertThat(new ArrayList<>(values.keySet()).get(10)).isEqualTo(SECURITY);
        assertThat(logger).containsEntry("more_values", 1);
        assertThat(evidence).containsKey("values_said");
    }

    @Test
    void aKindFieldOfTheSurveyShowsUpToAHundredValuesAndPointsToTheSurveyDocPastThem() {
        final Map<String, Object> all = evidence(logs(30, 600), Set.of("event.logger_name"), "ACME survey");
        final Map<String, Object> many = evidence(logs(150, 1_500), Set.of("event.logger_name"), "ACME survey");

        assertThat(JsonValues.mapOrEmpty(field(all, "event.logger_name").get("values"))).hasSize(31);
        assertThat(field(all, "event.logger_name")).doesNotContainKey("more_values");
        assertThat(JsonValues.mapOrEmpty(field(many, "event.logger_name").get("values"))).hasSize(100);
        assertThat(field(many, "event.logger_name")).containsEntry("more_values", 51);
        assertThat((String) many.get("values_said")).contains("the survey doc 'ACME survey'");
    }

    @Test
    void aFieldOfFewValuesShowsThemAllAndSaysNothingMore() {
        final Map<String, Object> evidence = evidence(logs(4, 40), Set.of(), null);

        assertThat(JsonValues.mapOrEmpty(field(evidence, "event.logger_name").get("values"))).hasSize(5);
        assertThat(evidence).doesNotContainKey("values_said");
    }

    @Test
    void aHeldMessageListingWordColonValueItemsIsSaidUnread() {
        // A case management feed's audit messages (2026-12-09): read as one pair and held as text, the items never
        // said; now said, with an example.
        final List<Object> out = new ArrayList<>();
        for (int n = 0; n < 12; n++) {
            out.add(record(SECURITY, "Case is Viewed: ViewedBy:u" + n + "@example.com, CaseID:T-" + n
                                     + ", CaseType:Enquiry, Author's ID:A" + n));
        }
        final Map<String, Object> evidence = evidence(ToolJson.dumps(out), Set.of(), null);

        assertThat(JsonValues.strings(evidence.get(CatalogueEvidence.UNREAD_ITEMS))).singleElement()
                .satisfies(note -> assertThat(note).contains("holds items written word:value, no space after the "
                                                             + "colon, in 12 of 12 values")
                        .contains("(e.g. 'ViewedBy:u0@example.com, CaseID:T-0, CaseType:Enquiry, Author's ID:A0')"));
        assertThat(evidence(logs(4, 40), Set.of(), null)).doesNotContainKey(CatalogueEvidence.UNREAD_ITEMS);
    }

    @Test
    void aKindValueFarCommonerInTheSurveyIsShownWithItsSurveyCountAndARecordAmongTheExamples() {
        // Decided by the user (2026-12-09): a case audit logger with 117 records in the survey and 1 or 2 in the
        // catalogue's sample was shown among 100 loggers as noise.
        final SurveyKindCounts.Commoner commoner = new SurveyKindCounts.Commoner(12_000, 602, Map.of(
                "event.logger_name", Map.of(SECURITY, 117L, "app.NotRead", 40L)));

        final Map<String, Object> evidence = evidence(logs(30, 600), Set.of("event.logger_name"), "ACME survey",
                commoner);

        final Map<String, Object> logger = field(evidence, "event.logger_name");
        assertThat(JsonValues.mapOrEmpty(logger.get("values"))).containsEntry(SECURITY, 2)
                .containsEntry("app.NotRead", 0);
        assertThat(JsonValues.mapOrEmpty(logger.get("survey_counts"))).containsOnly(Map.entry(SECURITY, 117L),
                Map.entry("app.NotRead", 40L));
        assertThat((String) evidence.get("commoner_in_survey")).isEqualTo(
                "2 values of event.logger_name are at least 4 times commoner in the survey's 12000 records than in "
                + "these 602 (the survey's count scaled to these records): the survey's counts are in survey_counts "
                + "beside values, and a record of each is among the examples where these records hold one.");
        assertThat(JsonValues.strings(evidence.get("examples"))).anySatisfy(example -> assertThat(example)
                .contains(SECURITY, "View case"));
    }

    @Test
    void noValueCommonerInTheSurveyAddsNothing() {
        final Map<String, Object> evidence = evidence(logs(30, 600), Set.of("event.logger_name"), null,
                SurveyKindCounts.Commoner.NONE);

        assertThat(field(evidence, "event.logger_name")).doesNotContainKey("survey_counts");
        assertThat(evidence).doesNotContainKey("commoner_in_survey");
    }

    private static Map<String, Object> evidence(final String text,
                                                final Set<String> kindFields,
                                                final String surveyDoc) {
        return evidence(text, kindFields, surveyDoc, SurveyKindCounts.Commoner.NONE);
    }

    private static Map<String, Object> evidence(final String text,
                                                final Set<String> kindFields,
                                                final String surveyDoc,
                                                final SurveyKindCounts.Commoner commoner) {
        final List<Map<String, Object>> records = DraftMapping.records(Map.of("s1", text), null).records();
        final CatalogueCheckResult asIs = CatalogueCheck.check(new Catalogue(List.of(), null, Catalogue.Scope.NONE),
                CatalogueSample.read(CatalogueSample.reading("json", null, null, null, null, null, null), text, null,
                        LocalCheck.JSON_PARSER_CUT, null), null);
        return CatalogueEvidence.of(records, asIs, List.of(), null, kindFields, surveyDoc, commoner);
    }

    private static Map<String, Object> field(final Map<String, Object> evidence, final String name) {
        return JsonValues.maps(evidence.get("fields")).stream()
                .filter(field -> name.equals(field.get("field")))
                .findFirst()
                .orElseThrow();
    }

    // `records` application records from `loggers` loggers (the first ones commonest), and two security records.
    private static String logs(final int loggers, final int records) {
        final List<Object> out = new ArrayList<>();
        for (int n = 0; n < records; n++) {
            final int logger = n % (loggers + loggers / 2) % loggers;
            out.add(record("app.Logger" + logger, "Step " + n + " done"));
        }
        out.add(record(SECURITY, "View case"));
        out.add(record(SECURITY, "Operator login"));
        return ToolJson.dumps(out);
    }

    private static Map<String, Object> record(final String logger, final String message) {
        final Map<String, Object> event = new LinkedHashMap<>();
        event.put("logger_name", logger);
        event.put("message", message);
        return Map.of("time", "2026-12-04T10:00:00.000Z", "event", event);
    }
}
