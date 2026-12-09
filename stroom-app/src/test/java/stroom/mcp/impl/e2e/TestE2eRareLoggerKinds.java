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

import stroom.ai.impl.tools.CaseAuditFeed;

import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/// Repro (2026-12-09, external testing of a case management feed): a logger that is rare at a stream's start and
/// common further in is counted by the survey over what it read, but the catalogue's evidence counts it over its own
/// sample, the stream's first `ai.sampling.maxCharsPerStream` characters, where it has a record or two among some 100
/// loggers: indistinguishable from noise. The survey's count never reaches the evidence (no `values_said` either,
/// since no value was left out), and the shape counts as held by the catalogue's streams because its first location
/// is inside what was read, so no further example is read for it. The survey itself reads only part of the stream
/// (`head_only`) and calls it covered. Asserts what happens today, to be turned round by the fix.
@SuppressWarnings("unchecked")
class TestE2eRareLoggerKinds extends AbstractE2eTest {

    private static final String FEED = "E2E-RARE-LOGGERS";
    private static final String BUILD = "rare-loggers";
    private static final String LOGGER = "event.logger_name";

    @Test
    void aLoggerRareInTheCataloguesSampleButCommonInTheSurveyIsShownAtItsSampleCount() {
        assertThat(CaseAuditFeed.recordsAtStart(CaseAuditFeed.VIEW, CaseAuditFeed.STREAM_RECORDS)).isEqualTo(117);
        assertThat(CaseAuditFeed.recordsAtStart(CaseAuditFeed.VIEW, CaseAuditFeed.QUIET_START)).isEqualTo(2);
        createFeed(BUILD, FEED);
        final List<Long> raw = List.of(upload(FEED, CaseAuditFeed.stream()));
        json("start_build", args("build", BUILD, "feeds", List.of(FEED)));

        // The survey: the logger chosen as the kind field, every logger a shape, read part of the stream.
        final Map<String, Object> survey = json("survey_feed", args("feed", FEED, "build", BUILD));
        assertThat(strings(map(survey, "kind_fields"), "fields")).containsExactly(LOGGER);
        assertThat(list(survey, "per_stream").getFirst()).containsEntry("head_only", true);
        assertThat(String.valueOf(survey.get("coverage"))).startsWith("covered");
        final Map<String, Object> surveyed = (Map<String, Object>) map(map(survey, "kinds"), LOGGER).get("values");
        final long surveyCount = ((Number) surveyed.get(CaseAuditFeed.VIEW)).longValue();
        assertThat(surveyCount).as("the survey's count, over what it read").isBetween(20L, 116L);

        // The catalogue's evidence: the same logger at its count in the catalogue's sample, among 100 values.
        final Map<String, Object> listed = json(CATALOGUE, args("build", BUILD, "stream_ids", raw));
        final Map<String, Object> evidence = map(listed, "evidence");
        final Map<String, Object> logger = list(evidence, "fields").stream()
                .filter(field -> LOGGER.equals(field.get("field")))
                .findFirst()
                .orElseThrow();
        final Map<String, Object> values = (Map<String, Object>) logger.get("values");
        assertThat(values).hasSizeGreaterThanOrEqualTo(99);
        assertThat(((Number) values.get(CaseAuditFeed.VIEW)).longValue()).as("the evidence's count")
                .isLessThanOrEqualTo(2L);
        CaseAuditFeed.AUDIT_TOTALS.keySet().forEach(audit -> assertThat(((Number) values.get(audit)).longValue())
                .as(audit).isLessThanOrEqualTo(2L));
        assertThat(evidence).doesNotContainKey("values_said");
        assertThat(map(listed, "sample_streams")).containsEntry("shapes_held", 103)
                .doesNotContainKey("shapes_from_examples");
        // Its shape isn't among the evidence's shapes (the commonest seven and the rarest three).
        assertThat(list(evidence, "shapes")).hasSize(10)
                .noneSatisfy(shape -> assertThat(String.valueOf(shape.get("signature"))).contains(CaseAuditFeed.VIEW));
        // The seed is one Unknown-Other: nothing names the loggers as event types.
        assertThat(list(evidence, "seed")).singleElement()
                .satisfies(type -> assertThat(type).containsEntry("type_id", "Unknown-Other"));
    }
}
