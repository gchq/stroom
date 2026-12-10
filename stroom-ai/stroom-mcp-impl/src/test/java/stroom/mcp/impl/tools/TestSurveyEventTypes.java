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

import stroom.ai.impl.tools.catalogue.Catalogue;

import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/// Which of the survey's examples each event type of the build's catalogue recognises (decided by the user,
/// 2026-12-07), so the documentation steps one record of each before it steps by shape.
class TestSurveyEventTypes {

    @Test
    void eachEventTypeHasTheExamplesItRecognisesDropRulesAsideAndTheRestAreTheCatchAlls() {
        final Map<String, Object> shapes = new LinkedHashMap<>();
        shapes.put("kv:action=login", shape(1, example("login", 1)));
        shapes.put("kv:action=logout", shape(1, example("logout", 2)));
        shapes.put("kv:action=heartbeat", shape(1, example("heartbeat", 3)));
        final List<Map<String, Object>> states = List.of(state(shapes));
        final Catalogue catalogue = Catalogue.fromJson(Map.of("event_types", List.of(
                eventType("Authenticate-Logon", "login"),
                eventType("Authenticate-Logoff", "logoff"),
                dropRule("heartbeat"))));

        final SurveyEventTypes.Typed typed = SurveyEventTypes.typed(catalogue, states, null,
                NewSurveyKinds.read(NewSurveyKinds.draftInput(states), null, null), 0);

        assertThat(typed).isNotNull();
        assertThat(typed.byType()).containsOnlyKeys("Authenticate-Logon", "Authenticate-Logoff");
        assertThat(typed.byType().get("Authenticate-Logon")).extracting(SurveyEventTypes.Example::location)
                .containsExactly(List.of(1L, 0L, 1L));
        assertThat(typed.missing()).containsExactly("Authenticate-Logoff");
        // The heartbeat is dropped, so neither an event type's nor the catch-all's.
        assertThat(typed.uncatalogued()).extracting(SurveyEventTypes.Example::location)
                .containsExactly(List.of(1L, 0L, 2L));
        assertThat(typed.judged()).isEqualTo(3);
    }

    @Test
    void nothingIsToldWithoutEventTypesOrWhereNoExampleIsRecognised() {
        final Map<String, Object> shapes = new LinkedHashMap<>();
        shapes.put("kv:action=login", shape(1, example("login", 1)));
        final List<Map<String, Object>> states = List.of(state(shapes));
        final NewSurveyKinds.Read read = NewSurveyKinds.read(NewSurveyKinds.draftInput(states), null, null);

        assertThat(SurveyEventTypes.typed(Catalogue.fromJson(Map.of("event_types", List.of())), states, null, read,
                0)).isNull();
        assertThat(SurveyEventTypes.typed(Catalogue.fromJson(Map.of("event_types", List.of(eventType("Other",
                "purge")))), states, null, read, 0)).isNull();
        assertThat(SurveyEventTypes.typed(Catalogue.fromJson(Map.of("event_types", List.of(eventType("Logon",
                "login")))), states, null, null, 0)).isNull();
    }

    @Test
    void theExamplesJudgedAreBoundedAndTakenFromBothEndsOfTheShapesRecordCounts() {
        // Seen from an external tester: some 15,500 shapes.
        final Map<String, Object> shapes = new LinkedHashMap<>();
        for (int n = 0; n < 1_500; n++) {
            shapes.put("json:n" + n, shape(n, example("n" + n, n), example("n" + n + "-2", 10_000 + n)));
        }

        final List<SurveyEventTypes.Example> examples = SurveyEventTypes.examples(List.of(state(shapes)), null);

        assertThat(examples).hasSize(SurveyEventTypes.MOST_JUDGED);
        // The most recorded shape, then the least, then the second most, ...
        assertThat(examples.subList(0, 3)).extracting(SurveyEventTypes.Example::location)
                .containsExactly(List.of(1L, 0L, 1_499L), List.of(1L, 0L, 0L), List.of(1L, 0L, 1_498L));
        // Every shape's first before any shape's second.
        assertThat(examples.subList(0, 1_500)).extracting(example -> example.location().get(2))
                .allMatch(record -> record < 10_000L);
        assertThat(examples.get(1_500).location().get(2)).isEqualTo(11_499L);
    }

    @Test
    void aVerdictIsJudgedOnceWhileWhatItIsJudgedFromIsUnchanged() {
        final Map<String, Object> shapes = new LinkedHashMap<>();
        shapes.put("kv:action=login", shape(1, example("login", 1)));
        final Catalogue catalogue = Catalogue.fromJson(Map.of("event_types", List.of(eventType("Logon-Kept",
                "login"))));

        final long before = SurveyEventTypes.JUDGED.get();
        final SurveyEventTypes.Typed first = SurveyEventTypes.typedKept(catalogue, List.of(state(shapes)), null, null,
                null, null, 0);
        final SurveyEventTypes.Typed again = SurveyEventTypes.typedKept(catalogue, List.of(state(shapes)), null, null,
                null, null, 0);

        assertThat(first).isNotNull().isSameAs(again);
        assertThat(SurveyEventTypes.JUDGED.get() - before).isOne();
    }

    private static Map<String, Object> state(final Map<String, Object> shapes) {
        final Map<String, Object> state = new LinkedHashMap<>();
        state.put("feed", "ACME");
        state.put("shapes", shapes);
        return state;
    }

    @SafeVarargs
    private static Map<String, Object> shape(final long count, final Map<String, Object>... examples) {
        final Map<String, Object> shape = new LinkedHashMap<>();
        shape.put("count", count);
        shape.put("examples", new ArrayList<>(List.of(examples)));
        return shape;
    }

    // An example `{"action": "<action>", "user": "bob"}` at record `record` of stream 1.
    private static Map<String, Object> example(final String action, final long record) {
        return Map.of("text", "{\"action\": \"" + action + "\", \"user\": \"bob\"}", "location", Map.of("stream", 1L,
                "part", 0L, "record", record));
    }

    // An event type recognised by action = the value given.
    private static Map<String, Object> eventType(final String typeId, final String action) {
        return Map.of("type_id", typeId, "title", typeId, "description", "An event", "event_detail", "Authenticate",
                "action", "Logon", "recognised_by", List.of(Map.of("when", List.of(Map.of("field", "action", "equals",
                        action)))), "basis", "user_confirmed", "confidence", "high", "status", "confirmed");
    }

    // A drop rule on action = the value given.
    private static Map<String, Object> dropRule(final String action) {
        return Map.of("title", "Heartbeats", "description", "Keep-alives", "drop", true, "recognised_by",
                List.of(Map.of("when", List.of(Map.of("field", "action", "equals", action)))), "basis",
                "user_confirmed", "confidence", "high", "status", "confirmed");
    }
}
