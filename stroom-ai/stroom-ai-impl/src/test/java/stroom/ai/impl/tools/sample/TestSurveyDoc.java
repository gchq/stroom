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

package stroom.ai.impl.tools.sample;

import stroom.ai.impl.tools.JsonValues;
import stroom.ai.impl.tools.ToolRefusal;

import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class TestSurveyDoc {

    private static Map<String, Object> shape(final int count, final long stream, final String text,
                                             final int record) {
        final List<Object> examples = new ArrayList<>();
        examples.add(SampleProfiler.map("text", text, "location",
                SampleProfiler.map("stream", stream, "part", 0, "record", record)));
        return SampleProfiler.map("count", count, "streams", new ArrayList<>(List.of(stream)), "examples", examples);
    }

    private static Map<String, Object> result(final List<Long> streams, final int records, final boolean saturated) {
        return SampleProfiler.map("feed", "SRC", "format", "json array", "streams_read", streams,
                "records_read", records, "saturated", saturated, "new_kinds", 1,
                "time_range", SampleProfiler.map("oldest", "t0", "newest", "t1"));
    }

    @Test
    void aSurveyKeepsItsWindowsEarliestStartAndLatestEndAnOpenEndStayingOpen() {
        final Map<String, Object> state = SurveyDoc.merge(null, windowed(List.of(1L), "2026-11-30T14:55:00Z",
                "2026-12-02T14:55:00Z"), Map.of(), 2, "now");
        SurveyDoc.merge(state, windowed(List.of(2L), "2026-12-01T00:00:00Z", "2026-12-03T00:00:00Z"), Map.of(), 2,
                "now");

        assertThat(SurveyDoc.windowFrom(state)).contains(Instant.parse("2026-11-30T14:55:00Z"));
        assertThat(SurveyDoc.windowTo(state)).contains(Instant.parse("2026-12-03T00:00:00Z"));
        // Another call with no window leaves it as it is.
        SurveyDoc.merge(state, result(List.of(3L), 5, true), Map.of(), 2, "now");
        assertThat(SurveyDoc.windowFrom(state)).contains(Instant.parse("2026-11-30T14:55:00Z"));

        // A window open at its start: the survey's start is open from then on.
        SurveyDoc.merge(state, windowed(List.of(4L), null, "2026-11-01T00:00:00Z"), Map.of(), 2, "now");
        assertThat(SurveyDoc.windowFrom(state)).isEmpty();
        assertThat(SurveyDoc.windowTo(state)).contains(Instant.parse("2026-12-03T00:00:00Z"));
    }

    @Test
    void aSurveyThatReadASpreadFirstHasNoWindow() {
        final Map<String, Object> state = SurveyDoc.merge(null, result(List.of(1L), 5, false), Map.of(), 2, "now");
        SurveyDoc.merge(state, windowed(List.of(2L), "2026-11-30T14:55:00Z", "2026-12-02T14:55:00Z"), Map.of(), 2,
                "now");

        assertThat(state).doesNotContainKey(SurveyDoc.WINDOW);
        assertThat(SurveyDoc.windowFrom(state)).isEmpty();
        assertThat(SurveyDoc.windowFrom(null)).isEmpty();
    }

    // A call's result over a window of time, its ends ISO times or null for open.
    private static Map<String, Object> windowed(final List<Long> streams, final String from, final String to) {
        final Map<String, Object> result = result(streams, 5, true);
        final Map<String, Object> window = new LinkedHashMap<>();
        window.put("time_from", from);
        window.put("time_to", to);
        window.put("said", "a window");
        result.put(SurveyDoc.WINDOW, window);
        return result;
    }

    @Test
    void streamsGoneSinceTheSurveyAreDroppedWithTheShapesSeenOnlyInThem() {
        // Seen in testing: a feed's streams deleted part-way through a build; the survey kept pointing at them.
        final Map<String, Object> state = new LinkedHashMap<>();
        state.put("streams_read", List.of(1L, 2L));
        state.put("saturated", true);
        state.put("shapes", new LinkedHashMap<>(Map.of(
                "only-in-1", Map.of("count", 3L, "streams", List.of(1L), "examples",
                        List.of(Map.of("text", "a", "location", Map.of("stream", 1L, "part", 0L, "record", 0L)))),
                "in-both", Map.of("count", 4L, "streams", List.of(1L, 2L), "examples", List.of(
                        Map.of("text", "b", "location", Map.of("stream", 1L, "part", 0L, "record", 1L)),
                        Map.of("text", "c", "location", Map.of("stream", 2L, "part", 0L, "record", 5L)))))));

        assertThat(SurveyDoc.streams(state)).containsExactly(1L, 2L);
        assertThat(SurveyDoc.withoutStreams(state, Set.of(3L))).isSameAs(state);

        final Map<String, Object> kept = SurveyDoc.withoutStreams(state, Set.of(1L));

        assertThat(kept.get("streams_read")).isEqualTo(List.of(2L));
        assertThat(kept.get("saturated")).isEqualTo(false);
        assertThat(List.copyOf(((Map<?, ?>) kept.get("shapes")).keySet())).isEqualTo(List.of("in-both"));
        final Map<?, ?> both = (Map<?, ?>) ((Map<?, ?>) kept.get("shapes")).get("in-both");
        assertThat(both.get("streams")).isEqualTo(List.of(2L));
        assertThat((List<?>) both.get("examples")).hasSize(1);
        // The state read is left as it was.
        assertThat(state.get("streams_read")).isEqualTo(List.of(1L, 2L));
    }

    // Seen in user testing (2026-12-04): a stream a part of which was skipped was taken as read.
    @Test
    void aStreamReadShortOfTheSampleStaysSoUntilReadAgainInFull() {
        final Map<String, Object> first = new LinkedHashMap<>();
        first.put("feed", "F");
        first.put("streams_read", List.of(1L, 2L));
        first.put(SurveyDoc.SHORT_OF_SAMPLE, List.of(2L));
        Map<String, Object> state = SurveyDoc.merge(null, first, Map.of(), 2, "2026-12-04T00:00:00Z");

        assertThat(state.get(SurveyDoc.SHORT_OF_SAMPLE)).isEqualTo(List.of(2L));

        // Another stream read: stream 2 still short.
        final Map<String, Object> other = new LinkedHashMap<>();
        other.put("streams_read", List.of(3L));
        state = SurveyDoc.merge(state, other, Map.of(), 2, "2026-12-04T00:00:01Z");

        assertThat(state.get(SurveyDoc.SHORT_OF_SAMPLE)).isEqualTo(List.of(2L));

        // Stream 2 read again in full.
        final Map<String, Object> again = new LinkedHashMap<>();
        again.put("streams_read", List.of(2L));
        state = SurveyDoc.merge(state, again, Map.of(), 2, "2026-12-04T00:00:02Z");

        assertThat(state).doesNotContainKey(SurveyDoc.SHORT_OF_SAMPLE);
    }

    // Decided by the user (2026-12-04): a sample stream a call's time cut short is kept as such until a later call
    // reads it again; the call's judgement (still to read, or read as far as a call can) takes the kept one's place.
    @Test
    void streamsCutShortAreKeptUntilReadAgainAndReplacedByTheCallsJudgement() {
        final Map<String, Object> first = new LinkedHashMap<>();
        first.put("feed", "F");
        first.put("streams_read", List.of(1L, 2L));
        first.put(SurveyDoc.CUT_SHORT, Map.of("2", Map.of("records", 10, "stalls", 0)));
        Map<String, Object> state = SurveyDoc.merge(null, first, Map.of(), 2, "2026-12-04T00:00:00Z");

        assertThat(state.get(SurveyDoc.CUT_SHORT)).isEqualTo(Map.of("2", Map.of("records", 10, "stalls", 0)));

        // Another stream read: stream 2 still cut short.
        final Map<String, Object> other = new LinkedHashMap<>();
        other.put("streams_read", List.of(3L));
        state = SurveyDoc.merge(state, other, Map.of(), 2, "2026-12-04T00:00:01Z");

        assertThat(state.get(SurveyDoc.CUT_SHORT)).isEqualTo(Map.of("2", Map.of("records", 10, "stalls", 0)));

        // Read again, no further: read as far as a call can.
        final Map<String, Object> stalled = new LinkedHashMap<>();
        stalled.put("streams_read", List.of(2L));
        stalled.put(SurveyDoc.AS_FAR_AS_A_CALL_CAN, Map.of("2", Map.of("records", 10)));
        state = SurveyDoc.merge(state, stalled, Map.of(), 2, "2026-12-04T00:00:02Z");

        assertThat(state).doesNotContainKey(SurveyDoc.CUT_SHORT);
        assertThat(state.get(SurveyDoc.AS_FAR_AS_A_CALL_CAN)).isEqualTo(Map.of("2", Map.of("records", 10)));

        // Read again to the depth: neither.
        final Map<String, Object> again = new LinkedHashMap<>();
        again.put("streams_read", List.of(2L));
        state = SurveyDoc.merge(state, again, Map.of(), 2, "2026-12-04T00:00:03Z");

        assertThat(state).doesNotContainKey(SurveyDoc.CUT_SHORT).doesNotContainKey(SurveyDoc.AS_FAR_AS_A_CALL_CAN);
    }

    @Test
    @SuppressWarnings("unchecked")
    void surveyDocRoundTripsAndMerges() {
        final Map<String, Map<String, Object>> firstShapes = new LinkedHashMap<>();
        firstShapes.put("fields:action | action=login", shape(5, 4, "{\"action\": \"login\", \"user\": \"a|b\"}", 0));

        final Map<String, Object> state = SurveyDoc.merge(null, result(List.of(4L, 1L), 5, false), firstShapes, 2,
                "now");
        final String markdown = SurveyDoc.render(state);

        assertThat(markdown).contains("| 1 | action=login; no other fields | 5 | 100.0% | 1 |")
                .contains("1. `fields:action | action=login`: 4:0:0")
                .contains("| {\"action\": \"login\", \"user\": \"a\\|b\"} |");
        final Map<String, Object> again = SurveyDoc.readState(markdown);
        assertThat(ToolJson.dumps(again)).isEqualTo(ToolJson.dumps(state));
        final Map<String, Map<String, Object>> more = new LinkedHashMap<>();
        more.put("fields:action | action=login", shape(2, 2, "{\"action\": \"login\", \"user\": \"c\"}", 1));
        more.put("fields:action | action=logout", shape(1, 2, "{\"action\": \"logout\"}", 2));
        final Map<String, Object> merged = SurveyDoc.merge(again, result(List.of(2L), 3, true), more, 2, "later");
        final Map<String, Object> login = (Map<String, Object>) ((Map<String, Object>) merged.get("shapes"))
                .get("fields:action | action=login");
        assertThat(login).containsEntry("count", 7L).containsEntry("streams", List.of(2L, 4L));
        assertThat((List<?>) login.get("examples")).hasSize(2);
        assertThat(merged).containsEntry("streams_read", List.of(1L, 2L, 4L)).containsEntry("saturated", true);
        assertThat((List<?>) merged.get("surveys")).hasSize(2);
        assertThat(SurveyDoc.render(merged)).contains("the feed looks covered");
        assertThat(SurveyDoc.readState("no state here")).isNull();
    }

    @Test
    void theStreamsAWindowCouldntReadAddUpCallByCall() {
        final Map<String, Object> first = new LinkedHashMap<>(result(List.of(4L, 5L), 2, false));
        first.put(SurveyDoc.UNREADABLE, List.of(5L));
        final Map<String, Object> state = SurveyDoc.merge(null, first, Map.of(), 2, "now");

        assertThat(state).containsEntry(SurveyDoc.UNREADABLE, List.of(5L));
        // A call with none, or an empty list, keeps them; another adds to them.
        SurveyDoc.merge(state, result(List.of(6L), 1, false), Map.of(), 2, "later");
        final Map<String, Object> none = new LinkedHashMap<>(result(List.of(), 0, false));
        none.put(SurveyDoc.UNREADABLE, List.of());
        SurveyDoc.merge(state, none, Map.of(), 2, "later");
        assertThat(state).containsEntry(SurveyDoc.UNREADABLE, List.of(5L));
        final Map<String, Object> more = new LinkedHashMap<>(result(List.of(7L, 2L), 0, false));
        more.put(SurveyDoc.UNREADABLE, List.of(7L, 2L, 5L));
        final Map<String, Object> merged = SurveyDoc.merge(SurveyDoc.readState(SurveyDoc.render(state)), more,
                Map.of(), 2, "later");

        assertThat(merged).containsEntry(SurveyDoc.UNREADABLE, List.of(2L, 5L, 7L));
    }

    @Test
    @SuppressWarnings("unchecked")
    void aKnownShapeUnderAWiderTemplateIsKeptAsTheKindItWidens() {
        final String root = "text:CRON|session opened for user root by <n>";
        final String wider = "text:CRON|session opened for user <*> by <n>";
        final Map<String, Object> state = SurveyDoc.merge(null, result(List.of(1L), 2, false), Map.of(root,
                SampleProfiler.map("signature", root, "known", false, "count", 2, "streams", List.of(1L),
                        "examples", List.of())), 2, "now");

        // Read on: the template widened by a routine record, counted as known.
        SurveyDoc.merge(state, result(List.of(2L), 2, false), Map.of(wider, SampleProfiler.map("signature", wider,
                "known", true, "count", 2, "streams", List.of(2L), "examples", List.of())), 2, "later");
        // And a kind not seen before.
        final String cmd = "text:CRON|(root) CMD (run-parts <*>)";
        SurveyDoc.merge(state, result(List.of(3L), 1, false), Map.of(cmd, SampleProfiler.map("signature", cmd,
                "known", false, "count", 1, "streams", List.of(3L), "examples", List.of())), 2, "later");

        final Map<String, Object> shapes = (Map<String, Object>) state.get("shapes");
        assertThat(SurveyDoc.kindsOf(wider, (Map<?, ?>) shapes.get(wider))).containsExactly(root);
        assertThat(SurveyDoc.kindsOf(root, (Map<?, ?>) shapes.get(root))).containsExactly(root);
        assertThat((Map<String, Object>) shapes.get(cmd)).doesNotContainKey(SurveyDoc.WIDENS);
    }

    @Test
    void anUnreadableStreamReadSinceLeavesTheUnreadableStreamsWithItsStatus() {
        // Tried again once its status changed (written since): read now, it is unreadable no more.
        final Map<String, Object> first = new LinkedHashMap<>(result(List.of(4L, 5L, 6L), 2, false));
        first.put(SurveyDoc.UNREADABLE, List.of(5L, 6L));
        first.put(SurveyDoc.UNREADABLE_STATUS, Map.of("5", "Locked", "6", "Unlocked"));
        final Map<String, Object> state = SurveyDoc.merge(null, first, Map.of(), 2, "now");

        assertThat(state).containsEntry(SurveyDoc.UNREADABLE, List.of(5L, 6L))
                .containsEntry(SurveyDoc.UNREADABLE_STATUS, Map.of("5", "Locked", "6", "Unlocked"));

        final Map<String, Object> merged = SurveyDoc.merge(SurveyDoc.readState(SurveyDoc.render(state)),
                result(List.of(5L), 3, false), Map.of(), 2, "later");

        assertThat(merged).containsEntry(SurveyDoc.UNREADABLE, List.of(6L))
                .containsEntry(SurveyDoc.UNREADABLE_STATUS, Map.of("6", "Unlocked"));

        // Failed again: kept, with its status now.
        final Map<String, Object> again = new LinkedHashMap<>(result(List.of(6L), 0, false));
        again.put(SurveyDoc.UNREADABLE, List.of(6L));
        again.put(SurveyDoc.UNREADABLE_STATUS, Map.of("6", "Unlocked"));
        SurveyDoc.merge(merged, again, Map.of(), 2, "later");
        assertThat(merged).containsEntry(SurveyDoc.UNREADABLE, List.of(6L));

        // Read at last: none left, and neither key kept.
        SurveyDoc.merge(merged, result(List.of(6L), 1, false), Map.of(), 2, "later");
        assertThat(merged).doesNotContainKeys(SurveyDoc.UNREADABLE, SurveyDoc.UNREADABLE_STATUS);
    }

    @Test
    void kindsLeftUntranslatedAreRecordedAndShown() {
        final Map<String, Object> shapes = new LinkedHashMap<>();
        shapes.put("fields:a | loggerName=org.jgroups.TCP", SampleProfiler.map("count", 3, "streams", List.of(1),
                "examples", List.of()));
        shapes.put("fields:a | loggerName=org.keycloak.events", SampleProfiler.map("count", 1, "streams", List.of(1),
                "examples", List.of()));
        final Map<String, Object> state = SampleProfiler.map("feed", "F", "format", "json array", "streams_read",
                List.of(1), "surveys", new ArrayList<>(), "saturated", true, "shapes", shapes);

        final List<String> signatures = SurveyDoc.resolve(state, List.of("org.jgroups"));

        assertThat(signatures).containsExactly("fields:a | loggerName=org.jgroups.TCP");
        assertThatThrownBy(() -> SurveyDoc.resolve(state, List.of("loggerName=")))
                .isInstanceOf(ToolRefusal.class)
                .hasMessageStartingWith("'loggerName=' matches 2 kinds of event in the survey (fields:a | "
                                        + "loggerName=org.jgroups.TCP; fields:a | loggerName=org.keycloak.events)");
        SurveyDoc.setHandling(state, signatures, "drop", "cluster chatter", "now");
        assertThat(SurveyDoc.dropped(state)).isEqualTo(Map.of("fields:a | loggerName=org.jgroups.TCP",
                "cluster chatter"));
        final String markdown = SurveyDoc.render(state);
        assertThat(markdown).contains("left untranslated: cluster chatter")
                .contains("1 kind(s) are left untranslated");
        // Survives the round trip through the doc.
        assertThat(SurveyDoc.dropped(SurveyDoc.readState(markdown))).isEqualTo(SurveyDoc.dropped(state));
        SurveyDoc.setHandling(state, signatures, "translate", "", "later");
        assertThat(SurveyDoc.dropped(state)).isEmpty();
    }

    @Test
    void aRecordInTheStoredFormatReadsAndRendersTheSame() {
        // A record in the established layout (JSON indented by one): it must read, and be written back alike.
        final String python = """
                # SRC - Survey

                ## Survey state

                ```json survey-state
                {
                 "feed": "SRC",
                 "format": "json array",
                 "streams_read": [
                  1,
                  4
                 ],
                 "surveys": [],
                 "shapes": {
                  "fields:action | action=login": {
                   "count": 5,
                   "streams": [
                    4
                   ],
                   "examples": [
                    {
                     "text": "{\\"action\\": \\"login\\", \\"user\\": \\"caf\\u00e9\\"}",
                     "location": {
                      "stream": 4,
                      "part": 0,
                      "record": 0
                     }
                    }
                   ],
                   "first_seen": "2026-10-01T10:00:00Z"
                  }
                 },
                 "saturated": false,
                 "time_range": {}
                }
                ```
                """;

        final Map<String, Object> state = SurveyDoc.readState(python);

        assertThat(state).containsEntry("feed", "SRC");
        assertThat(SurveyDoc.render(state)).contains(python.substring(python.indexOf("```json survey-state")))
                .contains("{\"action\": \"login\", \"user\": \"café\"}");
    }

    @Test
    void longExamplesAreKeptCut() {
        final Map<String, Map<String, Object>> shapes = new LinkedHashMap<>();
        shapes.put("fields:a", shape(1, 1, "x".repeat(5000), 0));

        final Map<String, Object> state = SurveyDoc.merge(null, result(List.of(1L), 1, false), shapes, 2, "now");

        assertThat(ToolJson.dumps(state)).contains("x".repeat(SurveyDoc.MAX_EXAMPLE_CHARS) + "\"")
                .doesNotContain("x".repeat(SurveyDoc.MAX_EXAMPLE_CHARS + 1));
        assertThat(SurveyDoc.docName("ACME")).isEqualTo("ACME - Survey");
    }

    @Test
    void eachStreamIsSignedByTheScopeItWasReadThroughAndShapesKeepTheirSourceValues() {
        final Map<String, Map<String, Object>> shapes = new LinkedHashMap<>();
        final Map<String, Object> first = shape(2, 1, "{\"source\": \"db\"}", 0);
        first.put(Shapes.SOURCE_VALUES, new ArrayList<>(List.of("db")));
        shapes.put("fields:source", first);
        final Map<String, Object> scoped = result(List.of(1L, 2L), 4, false);
        scoped.put(SurveyDoc.SCOPE_READ, Map.of("2", List.of("db")));

        final Map<String, Object> state = SurveyDoc.merge(null, scoped, shapes, 2, "now");

        // Read before scopes were kept, or with none: for every source type.
        assertThat(SurveyDoc.readFor(state, 1L)).containsExactly(SourceTypeScope.ALL);
        assertThat(SurveyDoc.readFor(state, 2L)).containsExactly("db");
        assertThat(SurveyDoc.readFor(state, 3L)).isEmpty();

        final Map<String, Map<String, Object>> more = new LinkedHashMap<>();
        final Map<String, Object> again = shape(1, 2, "{\"source\": \"web\"}", 1);
        again.put(Shapes.SOURCE_VALUES, new ArrayList<>(List.of("web")));
        more.put("fields:source", again);
        final Map<String, Object> wider = result(List.of(2L), 1, false);
        wider.put(SurveyDoc.SCOPE_READ, Map.of("2", List.of("web")));
        final Map<String, Object> merged = SurveyDoc.merge(state, wider, more, 2, "later");

        assertThat(SurveyDoc.readFor(merged, 2L)).containsExactly("db", "web");
        assertThat(JsonValues.strings(JsonValues.mapOrEmpty(JsonValues.mapOrEmpty(merged.get("shapes"))
                .get("fields:source")).get(Shapes.SOURCE_VALUES))).containsExactly("db", "web");
        final Map<String, Object> all = result(List.of(2L), 1, false);
        all.put(SurveyDoc.SCOPE_READ, Map.of("2", List.of(SourceTypeScope.ALL)));
        assertThat(SurveyDoc.readFor(SurveyDoc.merge(merged, all, Map.of(), 2, "last"), 2L))
                .containsExactly(SourceTypeScope.ALL);
    }

    @Test
    void theUsersGoAheadStandsWhenReadingOnFindsNothingNew() {
        // Decided by the user (2026-12-01): the go-ahead stands unless reading on finds new shapes. Seen (lane 5a):
        // any read-on dropped it, and the plan sent the agent back to the survey at indexing time.
        final Map<String, Map<String, Object>> shapes = new LinkedHashMap<>();
        shapes.put("fields:action | action=login", shape(5, 1, "{\"action\": \"login\"}", 0));
        final Map<String, Object> state = SurveyDoc.merge(null, result(List.of(1L), 5, false), shapes, 2, "now");
        final Map<String, Object> goAhead = result(List.of(), 0, true);
        goAhead.put("new_kinds", 0);
        goAhead.put(SurveyDoc.ACCEPTED, SampleProfiler.map("at", "now", "streams_read", List.of(1L)));
        SurveyDoc.merge(state, goAhead, Map.of(), 2, "now");
        final Map<String, Map<String, Object>> same = new LinkedHashMap<>();
        same.put("fields:action | action=login", shape(2, 2, "{\"action\": \"login\"}", 0));
        final Map<String, Object> readOn = result(List.of(2L), 2, false);
        readOn.put("new_kinds", 0);

        final Map<String, Object> merged = SurveyDoc.merge(state, readOn, same, 2, "later");

        assertThat(merged).containsKey(SurveyDoc.ACCEPTED).containsEntry("saturated", true);
    }

    @Test
    void theUsersGoAheadLapsesWhenReadingOnFindsANewShape() {
        final Map<String, Map<String, Object>> shapes = new LinkedHashMap<>();
        shapes.put("fields:action | action=login", shape(5, 1, "{\"action\": \"login\"}", 0));
        final Map<String, Object> state = SurveyDoc.merge(null, result(List.of(1L), 5, false), shapes, 2, "now");
        final Map<String, Object> goAhead = result(List.of(), 0, true);
        goAhead.put("new_kinds", 0);
        goAhead.put(SurveyDoc.ACCEPTED, SampleProfiler.map("at", "now", "streams_read", List.of(1L)));
        SurveyDoc.merge(state, goAhead, Map.of(), 2, "now");
        final Map<String, Map<String, Object>> more = new LinkedHashMap<>();
        more.put("fields:action | action=logout", shape(1, 2, "{\"action\": \"logout\"}", 0));
        final Map<String, Object> readOn = result(List.of(2L), 1, false);

        final Map<String, Object> merged = SurveyDoc.merge(state, readOn, more, 2, "later");

        assertThat(merged).doesNotContainKey(SurveyDoc.ACCEPTED).containsEntry("saturated", false);
    }

    @Test
    void theSurveyDocListsEveryValueOfEachKindField() {
        final Map<String, Map<String, Object>> shapes = new LinkedHashMap<>();
        for (int i = 0; i < 140; i++) {
            shapes.put("fields:logger,message | logger=com.example.C" + i, shape(200 - i, 4, "{}", i));
        }

        final String markdown = SurveyDoc.render(SurveyDoc.merge(null, result(List.of(4L), 5, false), shapes, 2,
                "now"));

        assertThat(markdown).contains(SurveyDoc.KIND_VALUES_HEADING)
                .contains("- `logger`, 140 values: `com.example.C0` (200), `com.example.C1` (199)")
                .contains("`com.example.C139` (61)");
    }

    @Test
    void aSurveyWithNoKindFieldsHasNoKindValues() {
        final Map<String, Map<String, Object>> shapes = new LinkedHashMap<>();
        shapes.put("text:sshd|Accepted password for <*>", shape(3, 4, "Accepted", 0));

        assertThat(SurveyDoc.render(SurveyDoc.merge(null, result(List.of(4L), 3, false), shapes, 2, "now")))
                .doesNotContain(SurveyDoc.KIND_VALUES_HEADING);
    }

    @Test
    @SuppressWarnings("unchecked")
    void aShapesLocationsAreKeptCallByCallEachInAnotherStreamUpToAFew() {
        final Map<String, Object> first = shape(2, 1, "x", 0);
        first.put(Shapes.LOCATIONS, List.of(location(1, 0), location(2, 4)));
        final Map<String, Object> state = SurveyDoc.merge(null, result(List.of(1L, 2L), 2, false),
                Map.of("s", first), 2, "now");
        final Map<String, Object> second = shape(3, 2, "y", 1);
        second.put(Shapes.LOCATIONS, List.of(location(2, 9), location(3, 1), location(4, 2)));

        SurveyDoc.merge(state, result(List.of(3L, 4L), 3, false), Map.of("s", second), 2, "now");

        final Map<String, Object> kept = (Map<String, Object>) JsonValues.mapOrEmpty(state.get("shapes")).get("s");
        // The first call's two, then the second's in a stream not held yet (2 is): 3.
        assertThat((List<Object>) kept.get(Shapes.LOCATIONS)).containsExactly(location(1, 0), location(2, 4),
                location(3, 1));
        // Round trip through the doc.
        final Map<String, Object> read = SurveyDoc.readState(SurveyDoc.render(state));
        assertThat((List<?>) ((Map<?, ?>) JsonValues.mapOrEmpty(read.get("shapes")).get("s"))
                .get(Shapes.LOCATIONS)).hasSize(3);
    }

    @Test
    @SuppressWarnings("unchecked")
    void pastTheMostLocationsAStateKeepsAShapeKeepsOne() {
        final Map<String, Map<String, Object>> shapes = new LinkedHashMap<>();
        for (int i = 0; i < SurveyDoc.MOST_LOCATIONS / 3 + 1; i++) {
            final Map<String, Object> shape = shape(1, 1, "t" + i, i);
            shape.put(Shapes.LOCATIONS, List.of(location(1, i), location(2, i), location(3, i)));
            shapes.put("s" + i, shape);
        }

        final Map<String, Object> state = SurveyDoc.merge(null, result(List.of(1L, 2L, 3L), 1, false), shapes, 2,
                "now");

        final Map<String, Object> kept = JsonValues.mapOrEmpty(state.get("shapes"));
        final int last = SurveyDoc.MOST_LOCATIONS / 3;
        assertThat((List<?>) ((Map<String, Object>) kept.get("s0")).get(Shapes.LOCATIONS)).hasSize(3);
        assertThat((List<?>) ((Map<String, Object>) kept.get("s" + last)).get(Shapes.LOCATIONS)).hasSize(1);
    }

    @Test
    @SuppressWarnings("unchecked")
    void aStreamGoneSinceLeavesItsShapesLocations() {
        final Map<String, Object> shape = shape(2, 2, "x", 0);
        shape.put(Shapes.LOCATIONS, List.of(location(1, 0), location(2, 4)));
        final Map<String, Object> state = new LinkedHashMap<>();
        state.put("streams_read", List.of(1L, 2L));
        state.put("shapes", new LinkedHashMap<>(Map.of("s", shape)));

        final Map<String, Object> kept = SurveyDoc.withoutStreams(state, Set.of(1L));

        assertThat((List<Object>) ((Map<String, Object>) JsonValues.mapOrEmpty(kept.get("shapes")).get("s"))
                .get(Shapes.LOCATIONS)).containsExactly(location(2, 4));
    }

    @Test
    void theBuildsSampleIsKeptInTheState() {
        final Map<String, Object> result = result(List.of(1L), 1, false);
        result.put(SurveyDoc.SAMPLE, Map.of("chosen", "25 streams spread over the feed's life", "reading", 25));

        final Map<String, Object> state = SurveyDoc.merge(null, result, Map.of(), 2, "now");

        assertThat(JsonValues.mapOrEmpty(state.get(SurveyDoc.SAMPLE))).containsEntry("reading", 25);
    }

    private static Map<String, Object> location(final long stream, final int record) {
        return SampleProfiler.map("stream", stream, "part", 0, "record", record);
    }

    @Test
    void eachExampleIsKeptOnceInTheSurveyState() {
        // Seen in chat 211 (2026-12-05): every example written in the Examples section and again in the state.
        final Map<String, Map<String, Object>> shapes = new LinkedHashMap<>();
        shapes.put("fields:Operation,Workload | Operation=Send", shape(3, 7, "{\"Operation\": \"Send\", "
                                                                             + "\"Workload\": \"unique-marker\"}", 4));
        final String markdown = SurveyDoc.render(SurveyDoc.merge(null, result(List.of(7L), 3, false), shapes, 2,
                "now"));

        final String examples = markdown.substring(markdown.indexOf("## Examples"), markdown.indexOf("## Surveys"));
        assertThat(examples).contains("1. `fields:Operation,Workload | Operation=Send`: 7:0:4")
                .doesNotContain("unique-marker");
        final String state = markdown.substring(markdown.indexOf("## Survey state"));
        assertThat(state).contains("unique-marker");
    }

    @Test
    @SuppressWarnings("unchecked")
    void anExamplesLongFreeTextValuesAreCutAndItsStructuredDataKeptWhole() {
        final String body = "<div><p>The vendor says the invoice was paid on the third, but our ledger shows it is "
                            + "still outstanding and needs chasing.</p></div>";
        final String held = "{\"logger_name\": \"com.example.Service\", \"note\": \"a b c d e f g h i j k l m n "
                            + "o p q r s t u v w x y z\"}";
        final String windowsXml = "<Event><System><EventID>4624</EventID><Computer>host.example</Computer>"
                                  + "<Channel>Security</Channel></System><EventData><Data Name=\"a\">1</Data>"
                                  + "</EventData></Event>";
        final Map<String, Object> record = new LinkedHashMap<>();
        record.put("Operation", "MessageSent");
        record.put("event", SampleProfiler.map("Body", SampleProfiler.map("Content", body), "Held", held,
                "Xml", windowsXml, "Short", "a short note of six words"));
        final String text = ToolJson.dumps(record);
        final Map<String, Map<String, Object>> shapes = new LinkedHashMap<>();
        shapes.put("fields:Operation | Operation=MessageSent", shape(1, 7, text, 0));

        final Map<String, Object> state = SurveyDoc.merge(null, result(List.of(7L), 1, false), shapes, 2, "now");
        final Map<String, Object> example = ((List<Map<String, Object>>) ((Map<String, Object>)
                ((Map<String, Object>) state.get("shapes")).get("fields:Operation | Operation=MessageSent"))
                .get("examples")).getFirst();
        final String kept = (String) example.get("text");

        assertThat(example).containsEntry(SurveyDoc.VALUES_CUT, 1);
        assertThat(kept).doesNotContain("outstanding")
                .contains("\"Content\": \"<div><p>The vendor says … [cut from " + body.length() + " characters]\"")
                .contains(ToolJson.dumps(held)).contains(ToolJson.dumps(windowsXml))
                .contains("a short note of six words");
        assertThat(ToolJson.loads(kept)).isInstanceOf(Map.class);
        assertThat(SurveyDoc.render(state)).doesNotContain("outstanding");

        // The same record read again by a later call is not kept twice, its cut example the record's.
        SurveyDoc.merge(state, result(List.of(8L), 1, false), shapes, 2, "later");
        assertThat((List<?>) ((Map<String, Object>) ((Map<String, Object>) state.get("shapes"))
                .get("fields:Operation | Operation=MessageSent")).get("examples")).hasSize(1);
    }

    @Test
    @SuppressWarnings("unchecked")
    void anExampleKeptWholeBeforeIsCutAtTheNextSurvey() {
        final String text = "{\"Subject\": \"" + "word ".repeat(30).strip() + "\"}";
        final Map<String, Object> earlier = SurveyDoc.merge(null, result(List.of(1L), 1, false), Map.of(), 2, "now");
        ((Map<String, Object>) earlier.get("shapes")).put("fields:Subject", shape(1, 1, text, 0));

        SurveyDoc.merge(earlier, result(List.of(2L), 0, false), Map.of(), 2, "later");

        final Map<String, Object> example = ((List<Map<String, Object>>) ((Map<String, Object>)
                ((Map<String, Object>) earlier.get("shapes")).get("fields:Subject")).get("examples")).getFirst();
        assertThat((String) example.get("text")).isEqualTo("{\"Subject\": \"word word word word word… [cut from 149 "
                                                             + "characters]\"}");
        assertThat(example).containsEntry("location", location(1, 0));
    }

    @Test
    @SuppressWarnings("unchecked")
    void kindsKeptByAFieldWhoseValuesAreEachARecordsOwnAreMergedIntoOne() {
        // A survey kept before 2026-12-05: a per-message id signed with the operation, a kind a message.
        final Map<String, Map<String, Object>> shapes = new LinkedHashMap<>();
        shapes.put("fields:Operation,event.MessageId | Operation=Send", shape(20, 1, "{\"Operation\": \"Send\"}",
                0));
        for (int i = 0; i < 70; i++) {
            shapes.put("fields:Operation,event.MessageId | Operation=MessageSent, event.MessageId=m" + i,
                    shape(1, 1 + i % 2, "{\"Operation\": \"MessageSent\", \"event\": {\"MessageId\": \"m" + i
                                        + "\"}}", i + 1));
        }
        final Map<String, Object> state = SurveyDoc.merge(null, result(List.of(1L, 2L), 90, false), shapes, 2, "now");

        final Map<String, Object> kept = (Map<String, Object>) state.get("shapes");
        assertThat(kept.keySet()).containsExactly("fields:Operation,event.MessageId | Operation=Send",
                "fields:Operation,event.MessageId | Operation=MessageSent");
        final Map<String, Object> sent = (Map<String, Object>) kept.get(
                "fields:Operation,event.MessageId | Operation=MessageSent");
        assertThat(sent).containsEntry("count", 70L).containsEntry("streams", List.of(1L, 2L));
        assertThat((List<?>) sent.get("examples")).hasSize(2);
        assertThat(state).containsEntry(SurveyDoc.NOT_KINDS, List.of("event.MessageId"));
        assertThat(SurveyDoc.render(state)).doesNotContain("event.MessageId`, ");

        // A later call's own (already merged) keeps them kept.
        final Map<String, Object> later = new LinkedHashMap<>(result(List.of(3L), 1, false));
        later.put(SurveyDoc.NOT_KINDS, List.of("event.MessageId"));
        SurveyDoc.merge(state, later, Map.of("fields:Operation,event.MessageId | Operation=MessageSent",
                shape(1, 3, "{\"Operation\": \"MessageSent\", \"event\": {\"MessageId\": \"x\"}}", 0)), 2,
                "later");
        assertThat(((Map<String, Object>) state.get("shapes")).keySet()).hasSize(2);
    }

    @Test
    void aKindFieldWithFewValuesIsNotTakenForOneOfEachRecordsOwn() {
        final Map<String, Map<String, Object>> shapes = new LinkedHashMap<>();
        for (int i = 0; i < 30; i++) {
            shapes.put("fields:event_id | event_id=" + (4600 + i), shape(3, 1, "{\"event_id\": " + (4600 + i) + "}",
                    i));
        }
        final Map<String, Object> state = SurveyDoc.merge(null, result(List.of(1L), 90, false), shapes, 2, "now");

        assertThat((Map<?, ?>) state.get("shapes")).hasSize(30);
        assertThat(state).doesNotContainKey(SurveyDoc.NOT_KINDS);
    }

    @Test
    void theShapeColumnShowsWhatTellsTheKindsApartFirst() {
        // Seen in chat 211 (2026-12-05): every Shape cell the same first 90 characters of the keys.
        final String keys = "fields:ClientIP,CreationTime,Id,Operation,OrganizationId,RecordType,UserId,UserKey,"
                            + "UserType,Version,Workload";
        final Map<String, Map<String, Object>> shapes = new LinkedHashMap<>();
        shapes.put(keys + ",event.Folders | Operation=MailItemsAccessed", shape(5, 1, "{}", 0));
        shapes.put(keys + ",event.Subject | Operation=Send", shape(4, 1, "{}", 1));
        shapes.put(keys + ",AppAccessContext.ClientAppId,event.Subject | Operation=Send", shape(3, 1, "{}", 2));

        final String markdown = SurveyDoc.render(SurveyDoc.merge(null, result(List.of(1L), 12, false), shapes, 2,
                "now"));

        assertThat(markdown).contains("| 1 | Operation=MailItemsAccessed; +event.Folders | 5 |")
                .contains("| 2 | Operation=Send; +event.Subject | 4 |")
                .contains("| 3 | Operation=Send; +AppAccessContext.ClientAppId,event.Subject | 3 |");
    }

    @Test
    void aSurveyWithinABuildsSourceTypesSaysItsKindsAreThoseSourceTypesOnly() {
        // Seen in chat 211 (2026-12-05): "Kinds of event found in feed ... the feed looks covered", over the kinds of
        // the build's group, 41% of the records read.
        final Map<String, Map<String, Object>> shapes = new LinkedHashMap<>();
        shapes.put("fields:Operation,Workload | Operation=Send", shape(40, 1, "{}", 0));
        final Map<String, Object> state = SurveyDoc.merge(null, result(List.of(1L), 100, true), shapes, 2, "now");
        state.put(SourceTypeProfiles.STATE_KEY, SampleProfiler.map(SourceTypeProfiles.FIELD, "Workload",
                SourceTypeProfiles.SCOPE, SampleProfiler.map("build", "b1", "source_types", List.of("Mail", "Chat"))));

        final String markdown = SurveyDoc.render(state);

        assertThat(markdown).contains("Kinds of event found in feed **SRC** (json array) for build 'b1', in the "
                                      + "records of its source types (Chat, Mail) only: 1 from 40 of the 100 "
                                      + "records read in 1 streams")
                .contains("these source types look covered")
                .contains("The other 60 records read (60.0%) are of other source types")
                .doesNotContain("the feed looks covered");
    }

    // A survey call over wide records of a few kinds, each with optional fields, as survey_feed makes it: its result
    // (with the field blocks FeedSampling#keep hands on) and its kinds.
    private static Map<String, Object> wideCall(final Map<String, Object> state,
                                                final long stream,
                                                final int records,
                                                final long seed) {
        final java.util.Random random = new java.util.Random(seed);
        final StringBuilder text = new StringBuilder();
        for (int i = 0; i < records; i++) {
            final Map<String, Object> record = new LinkedHashMap<>();
            record.put("Operation", "Op" + random.nextInt(20));
            record.put("Id", "id-" + seed + "-" + i);
            for (int f = 0; f < 300; f++) {
                if (f < 60 || random.nextDouble() < 0.4) {
                    record.put("SomeRatherLongFieldName" + f, "value-" + random.nextInt(50));
                }
            }
            text.append(ToolJson.dumps(record)).append('\n');
        }
        final Shapes shapes = new Shapes(state == null
                ? List.of()
                : new ArrayList<>(JsonValues.mapOrEmpty(state.get("shapes")).keySet()), 3);
        shapes.seed(state);
        final RecordSplitter.Chunk chunk = RecordSplitter.split(text.toString());
        for (int i = 0; i < chunk.records().size(); i++) {
            shapes.add(chunk, i, stream);
        }
        final Map<String, Object> result = result(List.of(stream), records, false);
        result.put(SurveyDoc.FIELD_BLOCKS, shapes.fieldBlocks().toState());
        final Map<String, Object> splits = new LinkedHashMap<>();
        shapes.splits().forEach((made, from) -> splits.put(String.valueOf(made), from));
        result.put(SurveyDoc.BLOCK_SPLITS, splits);
        return SurveyDoc.merge(state, result, shapes.shapes(), 3, "now");
    }

    @Test
    void aSurveyDocOfWideRecordsStaysSmallHoweverManyRecordsAreRead() {
        // Measured 2026-12-15: every wide record its own shape, the doc 2-16 KB a record, out of memory at about
        // 3,000 records. Grouped by kind, the doc is bounded by kinds and fields, not records.
        Map<String, Object> state = null;
        for (int call = 0; call < 5; call++) {
            state = wideCall(state, call + 1, 1_000, call);
        }
        final int afterFive = SurveyDoc.render(state).length();
        for (int call = 5; call < 20; call++) {
            state = wideCall(state, call + 1, 1_000, call);
        }
        final String doc = SurveyDoc.render(state);

        assertThat(JsonValues.mapOrEmpty(state.get("shapes"))).hasSize(20);
        assertThat(doc.length()).isLessThan(1_000_000);
        assertThat(doc.length()).isLessThan(afterFive + afterFive / 5);
        assertThat(doc).contains("## Field blocks").contains("## Fields of each kind");
    }

    @Test
    void theKindsKeptSplitAsTheCallsRecordsSplitTheBlocks() {
        final Map<String, Object> kept = SampleProfiler.map("count", 2L, "streams", new ArrayList<>(List.of(1L)),
                "examples", new ArrayList<>(List.of(SampleProfiler.map("text", "{}", "location",
                        SampleProfiler.map("stream", 1L, "part", 0, "record", 0), KindEntries.BLOCKS,
                        new ArrayList<>(List.of(1))))), KindEntries.BLOCKS,
                new LinkedHashMap<>(Map.of("1", 2L)));
        final Map<String, Object> state = SampleProfiler.map("feed", "SRC", "format", "json lines",
                "streams_read", new ArrayList<>(List.of(1L)), "surveys", new ArrayList<>(),
                "shapes", new LinkedHashMap<>(Map.of("Operation=Send", kept)));
        final Map<String, Object> result = result(List.of(2L), 0, false);
        result.put(SurveyDoc.BLOCK_SPLITS, Map.of("2", 1));
        result.put(SurveyDoc.FIELD_BLOCKS, List.of(List.of("b"), List.of("a")));

        SurveyDoc.merge(state, result, Map.of(), 2, "now");

        assertThat(kept.get(KindEntries.BLOCKS)).isEqualTo(Map.of("1", 2L, "2", 2L));
        assertThat(KindEntries.blocksOf(JsonValues.maps(kept.get("examples")).getFirst())).containsExactly(1, 2);
        assertThat(state.get(SurveyDoc.FIELD_BLOCKS)).isEqualTo(List.of(List.of("b"), List.of("a")));
    }

    @Test
    void aDocPastTheMostCharactersHasItsExamplesCutNotItsKinds() {
        final Map<String, Object> kinds = new LinkedHashMap<>();
        for (int i = 0; i < 400; i++) {
            final List<Map<String, Object>> examples = new ArrayList<>();
            for (int e = 0; e < 3; e++) {
                examples.add(SampleProfiler.map("text", "x".repeat(4_000), "location",
                        SampleProfiler.map("stream", 1L, "part", 0, "record", e)));
            }
            kinds.put("Operation=Op" + i, SampleProfiler.map("count", 3L, "streams", List.of(1L),
                    "examples", examples));
        }
        final Map<String, Object> state = SampleProfiler.map("feed", "SRC", "format", "json lines",
                "streams_read", List.of(1L), "surveys", List.of(), "shapes", kinds);

        final String doc = SurveyDoc.render(state);

        assertThat(doc.length()).isLessThanOrEqualTo(SurveyDoc.MAX_DOC_CHARS);
        assertThat(JsonValues.mapOrEmpty(SurveyDoc.readState(doc).get("shapes"))).hasSize(400);
        assertThat(doc).contains("1:0:2");
    }

    @Test
    void aKindIsNamedByItsPairsAndAPairSeveralHoldNamesThemAll() {
        final Map<String, Object> state = SampleProfiler.map("shapes", SampleProfiler.map(
                "Operation=Send, Workload=Exchange", SampleProfiler.map("count", 1),
                "Operation=New-InboxRule, Workload=Exchange", SampleProfiler.map("count", 1),
                "Operation=TenantHeartbeat", SampleProfiler.map("count", 1),
                "Operation=TenantHeartbeatAgain", SampleProfiler.map("count", 1)));

        assertThat(SurveyDoc.resolve(state, List.of("Operation=TenantHeartbeat")))
                .containsExactly("Operation=TenantHeartbeat");
        assertThat(SurveyDoc.resolve(state, List.of("Workload=Exchange")))
                .containsExactly("Operation=Send, Workload=Exchange", "Operation=New-InboxRule, Workload=Exchange");
        assertThat(SurveyDoc.resolve(state, List.of("Operation=Send, Workload=Exchange")))
                .containsExactly("Operation=Send, Workload=Exchange");
        assertThatThrownBy(() -> SurveyDoc.resolve(state, List.of("Tenant")))
                .isInstanceOf(ToolRefusal.class)
                .hasMessageContaining("matches 2 kinds")
                .hasMessageContaining("Operation=TenantHeartbeat");
    }
}
