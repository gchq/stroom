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

import stroom.ai.impl.tools.sample.RecordSplitter;
import stroom.ai.impl.tools.sample.Shapes;
import stroom.ai.impl.tools.sample.SourceTypeRows;
import stroom.ai.impl.tools.sample.SourceTypeScope;
import stroom.ai.impl.tools.sample.SurveyDoc;
import stroom.pipeline.shared.stepping.StepLocation;

import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/// The records the documentation steps where the build has a survey (decided by the user, 2026-12-03): one of each
/// shape first, then a second where one is in a stream already taken, stream by stream, up to a cap.
class TestSurveySteps {

    @Test
    void everyShapeHasOneRecordThenASecondFromAStreamAlreadyTaken() {
        final Map<String, Object> shapes = new LinkedHashMap<>();
        // Stream 1 holds a and b; stream 2 holds c; a has another record in stream 9, which nothing else needs.
        shapes.put("a", shape(List.of(location(9, 0, 5), location(1, 0, 3)), List.of(location(1, 0, 3),
                location(1, 0, 8))));
        shapes.put("b", shape(List.of(location(1, 0, 4)), List.of()));
        shapes.put("c", shape(List.of(location(2, 1, 7)), List.of(location(2, 1, 9))));

        final SurveySteps.Plan plan = SurveySteps.of(List.of(state(shapes)), null, SurveySteps.MOST_RECORDS, null);

        // Stream 9 isn't captured for a's second record: its second is stream 1's other one.
        assertThat(plan.locations()).extracting(TestSurveySteps::key)
                .containsExactly("1:0:3", "1:0:4", "1:0:8", "2:1:7", "2:1:9");
        assertThat(plan.shapes()).isEqualTo(3);
        assertThat(plan.shapesStepped()).isEqualTo(3);
        assertThat(plan.streams()).isEqualTo(2);
    }

    @Test
    void theCapTakesOneOfEachShapeBeforeASecondOfAny() {
        final Map<String, Object> shapes = new LinkedHashMap<>();
        for (int i = 0; i < 10; i++) {
            shapes.put("s" + i, shape(List.of(), List.of(location(100 + i, 0, 0), location(100 + i, 0, 1))));
        }

        final SurveySteps.Plan some = SurveySteps.of(List.of(state(shapes)), null, 13, null);
        assertThat(some.locations()).hasSize(13);
        assertThat(some.locations().stream().map(StepLocation::getMetaId).distinct()).hasSize(10);
        assertThat(some.shapesStepped()).isEqualTo(10);

        final SurveySteps.Plan fewer = SurveySteps.of(List.of(state(shapes)), null, 4, null);
        assertThat(fewer.locations()).hasSize(4);
        assertThat(fewer.shapesStepped()).isEqualTo(4);
        assertThat(fewer.said()).contains("each of 4 of the 10 record shapes")
                .contains("past the most records stepped (" + SurveySteps.MOST_RECORDS + ")");
    }

    @Test
    void theRestOfTheMostRecordsIsSharedOverTheStreamsTaken() {
        final Map<String, Object> shapes = new LinkedHashMap<>();
        shapes.put("a", shape(List.of(location(1, 0, 0)), List.of()));
        shapes.put("b", shape(List.of(location(2, 0, 0)), List.of()));
        shapes.put("c", shape(List.of(location(3, 0, 0)), List.of()));

        // 297 left over 3 streams: 99 each.
        assertThat(SurveySteps.of(List.of(state(shapes)), null, SurveySteps.MOST_RECORDS, null).share()).isEqualTo(99);

        final Map<String, Object> many = new LinkedHashMap<>();
        for (int i = 0; i < 400; i++) {
            many.put("s" + i, shape(List.of(location(1, 0, i)), List.of()));
        }
        // None left once the shapes take every record.
        assertThat(SurveySteps.of(List.of(state(many)), null, SurveySteps.MOST_RECORDS, null).share()).isZero();
    }

    @Test
    void aGroupsScopeStepsOnlyItsOwnShapesExamples() {
        final Map<String, Object> shapes = new LinkedHashMap<>();
        final Map<String, Object> security = new LinkedHashMap<>(shape(List.of(location(1, 0, 1)), List.of()));
        security.put("examples", List.of(Map.of("text", "{\"Type\": \"SecurityEvent\"}", "location",
                location(1, 0, 1))));
        final Map<String, Object> audit = new LinkedHashMap<>(shape(List.of(location(2, 0, 9)), List.of()));
        audit.put("examples", List.of(Map.of("text", "{\"Type\": \"AuditLogs\"}", "location", location(3, 0, 4))));
        shapes.put("json:security", security);
        shapes.put("json:audit", audit);
        final SourceTypeScope scope = new SourceTypeScope(null, "Type", List.of(
                new SourceTypeRows.Row("SecurityEvent", SourceTypeRows.VALUE, "SecurityEvent"),
                new SourceTypeRows.Row("AuditLogs", SourceTypeRows.VALUE, "AuditLogs")), List.of("AuditLogs"));

        final SurveySteps.Plan plan = SurveySteps.of(List.of(state(shapes)), scope, SurveySteps.MOST_RECORDS, null);

        // The location of a shape doesn't say its record's source type: its in-scope example is stepped.
        assertThat(plan.locations()).extracting(TestSurveySteps::key).containsExactly("3:0:4");
    }

    @Test
    void noLocationsNoSurveyOrInvalidLocationsChooseNothing() {
        assertThat(SurveySteps.of(List.of(), null, SurveySteps.MOST_RECORDS, null).locations()).isEmpty();
        final Map<String, Object> shapes = new LinkedHashMap<>();
        shapes.put("a", Map.of("examples", List.of(Map.of("text", "a"), Map.of("text", "b", "location",
                Map.of("stream", "seven", "record", 1)))));
        shapes.put("b", "not a shape");
        assertThat(SurveySteps.of(List.of(state(shapes)), null, SurveySteps.MOST_RECORDS, null).locations()).isEmpty();
    }

    @Test
    void theLineSaysTheBuildsSample() {
        final Map<String, Object> shapes = new LinkedHashMap<>();
        shapes.put("a", shape(List.of(location(1, 0, 0)), List.of(location(1, 0, 2))));
        final Map<String, Object> period = state(shapes);
        period.put(SurveyDoc.SAMPLE, Map.of(SurveySamples.KIND, SurveySamples.PERIOD, SurveySamples.COUNT, 1000,
                SurveySamples.SAID, "the 24 hours to 2026-12-03T00:00:00Z"));

        assertThat(SurveySteps.of(List.of(period), null, SurveySteps.MOST_RECORDS, null).said()).isEqualTo(
                "Stepped records chosen from the build's survey: 2 records, one or two of each of the 1 record "
                + "shapes (sets of fields) the survey found in the build's sample (the 24 hours to "
                + "2026-12-03T00:00:00Z, 1,000 streams), from 1 of its streams, then those streams' first records, "
                + "up to 300 in all.\n\n");

        final Map<String, Object> spread = state(shapes);
        spread.put(SurveyDoc.SAMPLE, Map.of(SurveySamples.KIND, SurveySamples.STREAMS, SurveySamples.COUNT, 300,
                SurveySamples.SAID, "300 streams spread over the feed's life"));
        assertThat(SurveySteps.of(List.of(spread), null, SurveySteps.MOST_RECORDS, null).said())
                .contains("(300 streams spread over the feed's life)");
    }

    @Test
    void theStreamsArePickedWithinTheReadingBudgetAndEveryShapeIsStillStepped() {
        // Decided by the user (2026-12-04): the catalogue's budgeted cover, not at most 20 streams. Each shape is
        // first seen in a stream of its own (300 + i) and held by another (100 + i), which the cover picks.
        final Map<String, Object> shapes = thirtyShapes();

        final SurveySteps.Plan plan = SurveySteps.of(List.of(state(shapes)), null, SurveySteps.MOST_RECORDS,
                costs(10, 50));

        // Five streams of 10 fit the budget of 50; the 25 shapes past it are stepped from their own first location.
        assertThat(plan.shapesStepped()).isEqualTo(30);
        assertThat(plan.locations()).hasSize(30);
        assertThat(plan.locations()).extracting(StepLocation::getMetaId)
                .filteredOn(stream -> stream < 300L)
                .containsExactly(100L, 101L, 102L, 103L, 104L);
        assertThat(plan.locations()).extracting(StepLocation::getMetaId)
                .filteredOn(stream -> stream >= 300L)
                .hasSize(25);
        assertThat(plan.locations().getFirst().getMetaId()).isEqualTo(100L);
    }

    @Test
    void smallStreamsArePickedPastTwenty() {
        final Map<String, Object> shapes = thirtyShapes();

        final SurveySteps.Plan plan = SurveySteps.of(List.of(state(shapes)), null, SurveySteps.MOST_RECORDS,
                costs(1, 1_000));

        // All 30 covering streams fit: each shape stepped where the cover holds it, none from its first location.
        assertThat(plan.locations()).extracting(StepLocation::getMetaId).allMatch(stream -> stream < 300L)
                .hasSize(30);
        assertThat(plan.streams()).isEqualTo(30);
    }

    // Thirty shapes, each first seen in stream 300 + i, and held by stream 100 + i too.
    @Test
    void recordsWithAnIdOfTheirOwnBesideTheKindAreSteppedAsTheirKindNotEachOne() {
        // Seen in chat 211 (2026-12-05): 250 of the 296 records stepped were messages sent, each its own kind by its
        // message id. Signed as the survey signs them, the messages are one kind, stepped as each other kind is.
        final Shapes shapes = new Shapes(List.of(), 2);
        final List<String> lines = new ArrayList<>();
        for (int i = 0; i < 120; i++) {
            final String operation = i % 10 < 8
                    ? "MessageSent"
                    : i % 10 == 8
                            ? "Send"
                            : "MoveToDeletedItems";
            lines.add("{\"Operation\": \"" + operation + "\", \"event\": {\"MessageId\": \""
                      + (6_100_214_132_535L + 7_919L * i) + "\"}}");
        }
        final RecordSplitter.Chunk chunk = RecordSplitter.split(String.join("\n", lines) + "\n");
        for (int i = 0; i < chunk.records().size(); i++) {
            shapes.add(chunk, i, 1L + i % 2, 0, 0);
        }
        final Map<String, Object> state = SurveyDoc.merge(null, new LinkedHashMap<>(Map.of("feed", "F",
                "format", "json lines", "streams_read", List.of(1L, 2L), "records_read", 120)), shapes.shapes(), 2,
                "now");

        final SurveySteps.Plan plan = SurveySteps.of(List.of(state), null, SurveySteps.MOST_RECORDS, null);

        assertThat(plan.shapes()).isEqualTo(3);
        assertThat(plan.locations()).hasSize(6);
    }

    @Test
    void anEventTypeWhoseShapesFallPastTheMostRecordsIsStillStepped() {
        // Decided by the user (2026-12-07): seen from an external tester, some 15,500 shapes, so an event type whose
        // shapes came past the first 300 had no record stepped and its Field mapping rows "(not in the sample)".
        final Map<String, Object> shapes = new LinkedHashMap<>();
        for (int i = 0; i < 400; i++) {
            shapes.put("s" + i, shape(List.of(location(1_000 + i, 0, 0)), List.of()));
        }
        final SurveyEventTypes.Typed typed = typed(Map.of("Common", List.of(example("s0", 1_000, 0, 0)), "Rare",
                List.of(example("s399", 1_399, 0, 0))), List.of());

        final SurveySteps.Plan plan = SurveySteps.of(List.of(state(shapes)), null, SurveySteps.MOST_RECORDS, null,
                typed);

        assertThat(plan.locations()).hasSize(SurveySteps.MOST_RECORDS);
        assertThat(plan.locations()).extracting(TestSurveySteps::key).contains("1000:0:0", "1399:0:0");
        assertThat(plan.typesStepped()).isEqualTo(2);
        assertThat(plan.missing()).isEmpty();
    }

    @Test
    void everyEventTypeIsSteppedBeforeAnyShapesSecondRecord() {
        // Ten shapes of two records each; three event types seen only in the second records of the last three.
        final Map<String, Object> shapes = new LinkedHashMap<>();
        for (int i = 0; i < 10; i++) {
            shapes.put("s" + i, shape(List.of(), List.of(location(100 + i, 0, 0), location(100 + i, 0, 1))));
        }
        final Map<String, List<SurveyEventTypes.Example>> byType = new LinkedHashMap<>();
        byType.put("T7", List.of(example("s7", 107, 0, 1)));
        byType.put("T8", List.of(example("s8", 108, 0, 1)));
        byType.put("T9", List.of(example("s9", 109, 0, 1)));
        byType.put("Unseen", List.of());

        final SurveySteps.Plan plan = SurveySteps.of(List.of(state(shapes)), null, 11, null, typed(byType,
                List.of()));

        // The three event types' records, then the first of each shape not yet stepped (s0 to s6), then one second.
        assertThat(plan.locations()).extracting(TestSurveySteps::key).containsExactly("100:0:0", "100:0:1",
                "101:0:0", "102:0:0", "103:0:0", "104:0:0", "105:0:0", "106:0:0", "107:0:1", "108:0:1", "109:0:1");
        assertThat(plan.shapesStepped()).isEqualTo(10);
        assertThat(plan.types()).isEqualTo(4);
        assertThat(plan.typesStepped()).isEqualTo(3);
        assertThat(plan.missing()).containsExactly("Unseen");
        assertThat(plan.said()).contains("one of each of 3 of the 4 event types of the build's catalogue")
                .contains("No sample record of: Unseen (none of the survey's examples read is recognised as it, so "
                          + "its rules show no sample record here).");
    }

    @Test
    void theCatchAllsRecordIsSteppedWithTheEventTypes() {
        final Map<String, Object> shapes = new LinkedHashMap<>();
        for (int i = 0; i < 5; i++) {
            shapes.put("s" + i, shape(List.of(location(100 + i, 0, 0)), List.of()));
        }

        final SurveySteps.Plan plan = SurveySteps.of(List.of(state(shapes)), null, 2, null, typed(Map.of("T",
                List.of(example("s3", 103, 0, 0))), List.of(example("s4", 104, 0, 0))));

        assertThat(plan.locations()).extracting(TestSurveySteps::key).containsExactly("103:0:0", "104:0:0");
    }

    @Test
    void withNoCatalogueTheChoiceIsAsBefore() {
        final Map<String, Object> shapes = new LinkedHashMap<>();
        shapes.put("a", shape(List.of(location(9, 0, 5), location(1, 0, 3)), List.of(location(1, 0, 3),
                location(1, 0, 8))));
        shapes.put("b", shape(List.of(location(1, 0, 4)), List.of()));
        shapes.put("c", shape(List.of(location(2, 1, 7)), List.of(location(2, 1, 9))));

        final SurveySteps.Plan plan = SurveySteps.of(List.of(state(shapes)), null, SurveySteps.MOST_RECORDS, null,
                null);

        assertThat(plan.locations()).extracting(TestSurveySteps::key)
                .containsExactly("1:0:3", "1:0:4", "1:0:8", "2:1:7", "2:1:9");
        assertThat(plan.types()).isZero();
        assertThat(plan.said()).doesNotContain("event type").doesNotContain("No sample record");
    }

    private static SurveyEventTypes.Typed typed(final Map<String, List<SurveyEventTypes.Example>> byType,
                                                final List<SurveyEventTypes.Example> uncatalogued) {
        return new SurveyEventTypes.Typed(new LinkedHashMap<>(byType), uncatalogued, 0);
    }

    // An example of the state's shape, as SurveySteps keys them.
    private static SurveyEventTypes.Example example(final String signature,
                                                    final long stream,
                                                    final long part,
                                                    final long record) {
        return new SurveyEventTypes.Example(SurveySteps.shapeKey(0, "ACME", signature), List.of(stream, part, record),
                "x");
    }

    private static Map<String, Object> thirtyShapes() {
        final Map<String, Object> shapes = new LinkedHashMap<>();
        for (int i = 0; i < 30; i++) {
            shapes.put("s" + i, shape(List.of(location(300 + i, 0, 0), location(100 + i, 0, 0)), List.of()));
        }
        return shapes;
    }

    // Each stream costing the same; the budget in characters.
    private static SampleCover.Costs costs(final long each, final long budget) {
        return new SampleCover.Costs() {
            @Override
            public long cost(final long streamId) {
                return each;
            }

            @Override
            public long budget() {
                return budget;
            }
        };
    }

    private static Map<String, Object> state(final Map<String, Object> shapes) {
        final Map<String, Object> state = new LinkedHashMap<>();
        state.put("feed", "ACME");
        state.put("streams_read", List.of(1, 2));
        state.put("shapes", shapes);
        return state;
    }

    private static Map<String, Object> shape(final List<Map<String, Object>> locations,
                                             final List<Map<String, Object>> examples) {
        final Map<String, Object> shape = new LinkedHashMap<>();
        shape.put("count", 1);
        shape.put(Shapes.LOCATIONS, locations);
        final List<Map<String, Object>> kept = new ArrayList<>();
        examples.forEach(location -> kept.add(Map.of("text", "x", "location", location)));
        shape.put("examples", kept);
        return shape;
    }

    private static Map<String, Object> location(final long stream, final long part, final long record) {
        return Map.of("stream", stream, "part", part, "record", record);
    }

    private static String key(final StepLocation location) {
        return location.getMetaId() + ":" + location.getPartIndex() + ":" + location.getRecordIndex();
    }
}
