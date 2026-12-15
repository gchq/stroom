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

/// A logger rare at a stream's start and common further in (seen in external testing of a case management feed,
/// 2026-12-09): the survey counts it over what it read, but the catalogue's evidence counts it over its own sample,
/// the stream's first `ai.sampling.maxCharsPerStream` characters, where it has a record or two among some 100
/// loggers, indistinguishable from noise. Since 2026-12-09 (decided by the user) the evidence shows the survey's count
/// beside such a value, far commoner there ([stroom.mcp.impl.tools.SurveyKindCounts]), and reads its shape's survey
/// examples, so its message is among the examples; a logger past 60 characters signs its records whole.
@SuppressWarnings("unchecked")
class TestE2eRareLoggerKinds extends AbstractE2eTest {

    private static final String FEED = "E2E-RARE-LOGGERS";
    private static final String BUILD = "rare-loggers";
    private static final String LOGGER = "event.logger_name";
    // The longest logger, past the 60 characters a kind value was once cut at.
    private static final String LONG = "com.pega.pegarules.session.internal.async.agent.QueueProcessor";

    @Test
    void aLoggerRareInTheCataloguesSampleButCommonInTheSurveyIsShownWithItsSurveyCountAndExample() {
        assertThat(CaseAuditFeed.recordsAtStart(CaseAuditFeed.VIEW, CaseAuditFeed.STREAM_RECORDS)).isEqualTo(117);
        assertThat(CaseAuditFeed.recordsAtStart(CaseAuditFeed.VIEW, CaseAuditFeed.QUIET_START)).isEqualTo(2);
        assertThat(LONG.length()).isGreaterThan(60);
        createFeed(BUILD, FEED);
        final List<Long> raw = List.of(upload(FEED, CaseAuditFeed.stream()));
        json("start_build", args("build", BUILD, "feeds", List.of(FEED)));

        // The survey: the logger chosen as the kind field, every logger a shape, the long one whole.
        final Map<String, Object> survey = json("survey_feed", args("feed", FEED, "build", BUILD));
        assertThat(strings(map(survey, "kind_fields"), "fields")).containsExactly(LOGGER);
        final Map<String, Object> surveyed = (Map<String, Object>) map(map(survey, "kind_values"), LOGGER)
                .get("values");
        assertThat(surveyed).hasSize(100).containsKey(LONG);
        final long surveyCount = ((Number) surveyed.get(CaseAuditFeed.VIEW)).longValue();
        assertThat(surveyCount).as("the survey's count, over what it read").isBetween(20L, 116L);

        // The catalogue's evidence: the logger at its count in the catalogue's sample and the survey's beside it,
        // flagged; its message among the examples; its shape read from the survey's examples too.
        final Map<String, Object> listed = json(CATALOGUE, args("build", BUILD, "stream_ids", raw));
        dump("listed", listed);
        final Map<String, Object> evidence = map(listed, "evidence");
        final Map<String, Object> logger = list(evidence, "fields").stream()
                .filter(field -> LOGGER.equals(field.get("field")))
                .findFirst()
                .orElseThrow();
        final Map<String, Object> values = (Map<String, Object>) logger.get("values");
        assertThat(values).hasSize(100).containsKey(LONG);
        assertThat(((Number) values.get(CaseAuditFeed.VIEW)).longValue()).as("the evidence's count")
                .isLessThanOrEqualTo(2L + 3L);
        assertThat((Map<String, Object>) logger.get("survey_counts")).as("the survey's counts, flagged")
                .containsEntry(CaseAuditFeed.VIEW, surveyCount);
        assertThat(String.valueOf(evidence.get("commoner_in_survey"))).contains(LOGGER, "times commoner in the "
                                                                                       + "survey");
        assertThat(strings(evidence, "examples")).anySatisfy(example -> assertThat(example)
                .contains(CaseAuditFeed.VIEW, "Case is Viewed: ViewedBy:"));
        assertThat(map(listed, "sample_streams")).containsEntry("shapes_held", 100)
                .hasEntrySatisfying("shapes_commoner_in_survey", shapes -> assertThat(((Number) shapes).intValue())
                        .isPositive());
        assertThat(String.valueOf(map(listed, "sample_streams").get("said"))).contains("far commoner in the survey");
    }

    @Test
    void aLoggerTheSurveySignsByInAnAggregatedBuildIsGivenAKindFieldsValuesInTheEvidence() {
        // Seen in external testing (2026-12-09): the feed's appender recorded as its source type field, the kinds of
        // event told apart within each source type, so the survey keeps no kind field by name.
        final String feed = "E2E-RARE-LOGGERS-AGG";
        final String build = "rare-loggers-agg";
        final String group = "Case platform";
        createFeed(build, feed);
        final List<Long> raw = List.of(upload(feed, CaseAuditFeed.stream()));
        client.answeringWith(TestE2eSourceTypeGroups.scopeOf(CaseAuditFeed.APPENDERS, group));
        json("start_build", args("build", build, "feeds", List.of(feed)));
        json("survey_feed", args("feed", feed, "build", build, "source_type_field", "event>appender_ref"));
        final Map<String, Object> shown = json("record_source_types", args("build", build, "feed", feed,
                "patterns", "exact"));
        json("record_source_types", args("build", build, "feed", feed, "patterns", "exact", "reviewed",
                shown.get("review_id"), "group", group));
        json("survey_feed", args("feed", feed, "build", build));

        final Map<String, Object> listed = json(CATALOGUE, args("build", build, "stream_ids", raw));
        dump("listed", listed);
        final Map<String, Object> logger = list(map(listed, "evidence"), "fields").stream()
                .filter(field -> LOGGER.equals(field.get("field")))
                .findFirst()
                .orElseThrow();
        assertThat((Map<String, Object>) logger.get("values")).as("a kind field's values, not another field's 30")
                .hasSize(100);
        assertThat((Map<String, Object>) logger.get("survey_counts")).containsKey(CaseAuditFeed.VIEW);
    }
}
