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

import stroom.ai.impl.tools.sample.KindKeys;

import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/// The survey's counts of the kind fields' values beside the catalogue's sample (decided by the user, 2026-12-09).
class TestSurveyKindCounts {

    private static final String LOGGER = "event.logger_name";
    private static final String AUDIT = "Rule_Obj_Activity.RecordViewToAuditLog._baseclass.Action";
    private static final String MAIN = "com.example.app.Executable";
    private static final String TAIL = "com.example.app.HandlerA";

    @Test
    void aValueFarCommonerInTheSurveyThanInTheSampleIsCommonerThere() {
        // Seen in external testing (2026-12-09): a case audit logger, 40 records in the survey's 10,000, 2 in the
        // catalogue's 5,000; the tail and the commonest as common in both.
        final SurveyKindCounts counts = SurveyKindCounts.of(List.of(state(Map.of(signed(MAIN), 9_955,
                signed(AUDIT), 40, signed(TAIL), 5))));
        final List<Map<String, Object>> sample = sample(Map.of(MAIN, 4_996, AUDIT, 2, TAIL, 2));

        final SurveyKindCounts.Commoner commoner = counts.commoner(sample, null);

        assertThat(commoner.values()).containsOnlyKeys(LOGGER);
        assertThat(commoner.values().get(LOGGER)).containsExactly(Map.entry(AUDIT, 40L));
        assertThat(commoner.surveyRecords()).isEqualTo(10_000L);
        assertThat(commoner.sampleRecords()).isEqualTo(5_000L);
        assertThat(commoner.size()).isOne();
    }

    @Test
    void theRuleNeedsTenSurveyRecordsAndFourTimesTheSampleScaled() {
        final SurveyKindCounts counts = SurveyKindCounts.of(List.of(state(Map.of(signed(MAIN), 10_000))));

        // 10,000 surveyed, 5,000 sampled: a value's survey records are halved to weigh against the sample's.
        assertThat(counts.commoner(9, 0, 5_000)).as("fewer than ten in the survey").isFalse();
        assertThat(counts.commoner(10, 0, 5_000)).as("ten, none in the sample (weighed as one): 5 >= 4").isTrue();
        assertThat(counts.commoner(16, 2, 5_000)).as("8 >= 4 x 2").isTrue();
        assertThat(counts.commoner(15, 2, 5_000)).as("7.5 < 4 x 2").isFalse();
        assertThat(counts.commoner(100, 50, 5_000)).as("as common in both").isFalse();
        // A sample a hundredth of the survey: ten in the survey is a tenth of a record there.
        assertThat(counts.commoner(10, 0, 100)).isFalse();
    }

    @Test
    void aValueTheSampleLacksIsCommonerWhereTheSurveyCountsEnough() {
        final SurveyKindCounts counts = SurveyKindCounts.of(List.of(state(Map.of(signed(MAIN), 9_980,
                signed(AUDIT), 20))));

        assertThat(counts.commoner(sample(Map.of(MAIN, 5_000)), null).values().get(LOGGER))
                .containsExactly(Map.entry(AUDIT, 20L));
    }

    @Test
    void theSourceTypeFieldIsNeverWeighed() {
        final SurveyKindCounts counts = SurveyKindCounts.of(List.of(state(Map.of(signed(MAIN), 9_960,
                signed(AUDIT), 40))));

        assertThat(counts.commoner(sample(Map.of(MAIN, 5_000)), LOGGER).isEmpty()).isTrue();
    }

    @Test
    void aBuildOfSeveralSourceTypesSignsByTheHeldObjectsField() {
        // Seen in external testing (2026-12-09): the appender the source type field, no kind field kept by name, the
        // records signed by their held event's logger.
        // The survey keys such records by kind (2026-12-15): the held object's pairs named by the field and the key.
        final String held = KindKeys.kindKey("fields:@timestamp,event,host > event: json:appender_ref,logger_name,"
                                             + "message | logger_name=" + AUDIT);
        final Map<String, Object> state = state(Map.of(held, 40, KindKeys.kindKey("fields:@timestamp,event,host > "
                                                                                 + "event: json:logger_name,message | "
                                                                                 + "logger_name=" + MAIN), 9_960));
        state.put("kind_fields", Map.of("fields", List.of(), "by", "source_types"));

        final SurveyKindCounts counts = SurveyKindCounts.of(List.of(state));

        assertThat(SurveyKindCounts.namingPairs(held)).containsExactly(Map.entry(LOGGER, AUDIT));
        assertThat(counts.fields()).containsExactly(LOGGER);
        assertThat(counts.records()).isEqualTo(10_000L);
        final SurveyKindCounts.Commoner commoner = counts.commoner(sample(Map.of(MAIN, 5_000, AUDIT, 1)), null);
        assertThat(counts.shapesOf(commoner)).containsExactly(SampleCover.key(0, state, held));
    }

    @Test
    void theKindFieldsChosenAreKindFieldsWhateverTheShapes() {
        final Map<String, Object> state = state(Map.of("text:<*> started", 3));
        state.put("kind_fields", Map.of("fields", List.of("action"), "by", "user"));

        assertThat(SurveyKindCounts.of(List.of(state)).fields()).containsExactly("action");
        assertThat(SurveyKindCounts.of(List.of()).fields()).isEmpty();
        assertThat(SurveyKindCounts.namingPairs("text:<*> started")).isEmpty();
    }

    // A shape signed by its logger, as the survey signs a record whose `event` holds it.
    private static String signed(final String logger) {
        return "fields:event,host | " + LOGGER + "=" + logger;
    }

    private static Map<String, Object> state(final Map<String, Integer> shapes) {
        final Map<String, Object> kept = new LinkedHashMap<>();
        shapes.forEach((signature, count) -> kept.put(signature, Map.of("count", count)));
        final Map<String, Object> state = new LinkedHashMap<>();
        state.put("feed", "F");
        state.put("shapes", kept);
        return state;
    }

    // Records of each logger, as many as given.
    private static List<Map<String, Object>> sample(final Map<String, Integer> loggers) {
        final List<Map<String, Object>> out = new ArrayList<>();
        loggers.forEach((logger, records) -> {
            for (int i = 0; i < records; i++) {
                out.add(Map.of(LOGGER, logger, "host", "h"));
            }
        });
        return out;
    }
}
