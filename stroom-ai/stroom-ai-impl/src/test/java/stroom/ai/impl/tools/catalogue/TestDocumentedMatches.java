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

package stroom.ai.impl.tools.catalogue;

import stroom.ai.impl.tools.generation.Condition;
import stroom.ai.impl.tools.generation.TranslationMapping;

import org.junit.jupiter.api.Test;

import java.util.BitSet;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/// The documented search's matching (decided by the user 2026-12-05): which records each documented event type
/// recognises, as the catalogue's check counts them, and the near misses of the conditions of those not found.
class TestDocumentedMatches {

    private static final TranslationMapping JSON = CatalogueSample.reading("json", null, null, List.of(), null,
            null, null);

    @Test
    void eachTypeRecognisesTheRecordsItsWaysHoldOn() {
        final CatalogueSample sample = sample("{\"code\":\"A1\",\"user\":\"alice\"}",
                "{\"code\":\"B2\",\"user\":\"bob\"}",
                "{\"code\":\"A1\",\"user\":\"carol\"}");
        final List<EventType> types = List.of(type("Logon-User", way(equalsTo("code", "A1"))),
                type("Logoff-User", way(equalsTo("code", "B2"), equalsTo("user", "bob"))),
                type("Delete-User", way(equalsTo("code", "C3"))));

        final List<BitSet> matched = new DocumentedMatches(types).match(sample);

        assertThat(matched).extracting(BitSet::cardinality).containsExactly(2, 1, 0);
        assertThat(matched.getFirst().get(0)).isTrue();
        assertThat(matched.getFirst().get(2)).isTrue();
        assertThat(DocumentedMatches.recognised(sample, types)).isEqualTo(matched);
    }

    @Test
    void aValueDifferingOnlyInCaseIsTheClosestNearMiss() {
        final EventType type = type("Delete-User", way(equalsTo("code", "user_deleted")));
        final DocumentedMatches matches = new DocumentedMatches(List.of(type));
        matches.match(sample("{\"code\":\"USER_DELETED\"}", "{\"code\":\"USER_DELETED\"}",
                "{\"code\":\"user_created\"}", "{\"code\":\"login\"}"));

        final List<Map<String, Object>> near = matches.nearMisses(type, List.of());

        assertThat(near).singleElement().satisfies(miss -> {
            assertThat(miss).containsEntry(DocumentedMatches.FIELD, "code")
                    .containsEntry(DocumentedMatches.TEST, "equals 'user_deleted'")
                    .containsEntry(DocumentedMatches.RECORDS_WITH_FIELD, 4L);
            assertThat((List<?>) miss.get(DocumentedMatches.CLOSEST_VALUES)).hasSize(3).first()
                    .isEqualTo(Map.of("value", "USER_DELETED", "records", 2L, "how", "differs only in case"));
        });
        assertThat(DocumentedMatches.said(near.getFirst()))
                .startsWith("code (equals 'user_deleted'): closest 'USER_DELETED' (2 records, differs only in case), "
                            + "'user_created' (1 records, ");
    }

    @Test
    void aFieldNoRecordHasGivesTheNearestFieldNames() {
        final EventType type = type("Delete-User", way(equalsTo("event_code", "9")));
        final DocumentedMatches matches = new DocumentedMatches(List.of(type));
        matches.match(sample("{\"eventCode\":\"7\",\"user\":\"alice\",\"host\":\"h1\"}"));

        final List<Map<String, Object>> near = matches.nearMisses(type, List.of());

        assertThat(near).singleElement().satisfies(miss -> {
            assertThat(miss).containsEntry(DocumentedMatches.RECORDS_WITH_FIELD, 0L);
            assertThat((List<?>) miss.get(DocumentedMatches.NEAREST_FIELDS)).first().isEqualTo("eventCode");
        });
        assertThat(DocumentedMatches.said(near.getFirst()))
                .startsWith("event_code (equals '9'): no record read has it; nearest fields: eventCode");
    }

    @Test
    void anEarlierCallsNearMissesAreMergedIn() {
        final EventType type = type("Delete-User", way(equalsTo("code", "user_deleted")));
        final DocumentedMatches first = new DocumentedMatches(List.of(type));
        first.match(sample("{\"code\":\"user-deleted\"}"));
        final List<Map<String, Object>> earlier = first.nearMisses(type, List.of());
        final DocumentedMatches second = new DocumentedMatches(List.of(type));
        second.match(sample("{\"code\":\"user-deleted\"}", "{\"code\":\"login\"}"));

        final List<Map<String, Object>> near = second.nearMisses(type, earlier);

        assertThat(near).singleElement().satisfies(miss -> {
            assertThat(miss).containsEntry(DocumentedMatches.RECORDS_WITH_FIELD, 3L);
            assertThat((List<?>) miss.get(DocumentedMatches.CLOSEST_VALUES)).first()
                    .isEqualTo(Map.of("value", "user-deleted", "records", 2L, "how",
                            "differs only in spaces or punctuation"));
        });
    }

    @Test
    void negatedConditionsAndRegexesAreSaidAsTheyCan() {
        final EventType type = type("Delete-User", way(not(equalsTo("level", "DEBUG")), matches("msg",
                "^deleted .*")));
        final DocumentedMatches matches = new DocumentedMatches(List.of(type));
        matches.match(sample("{\"level\":\"INFO\",\"msg\":\"created x\"}", "{\"level\":\"INFO\",\"msg\":\"created "
                                                                           + "x\"}"));

        final List<Map<String, Object>> near = matches.nearMisses(type, List.of());

        // The negated condition says nothing of a near miss; the regex's commonest values are given.
        assertThat(near).singleElement().satisfies(miss -> {
            assertThat(miss).containsEntry(DocumentedMatches.FIELD, "msg");
            assertThat((List<?>) miss.get(DocumentedMatches.CLOSEST_VALUES)).singleElement()
                    .isEqualTo(Map.of("value", "created x", "records", 2L, "how", "one of the commonest"));
        });
    }

    @Test
    void editsCountInsertionsDeletionsAndSubstitutions() {
        assertThat(DocumentedMatches.edits("kitten", "sitting")).isEqualTo(3);
        assertThat(DocumentedMatches.edits("", "abc")).isEqualTo(3);
        assertThat(DocumentedMatches.edits("same", "same")).isZero();
    }

    private static CatalogueSample sample(final String... lines) {
        return CatalogueSample.read(JSON, String.join("\n", lines) + "\n", null, 0, null);
    }

    private static EventType type(final String typeId, final Way... ways) {
        return EventType.builder()
                .typeId(typeId)
                .title(typeId)
                .eventDetail("Process")
                .recognisedBy(List.of(ways))
                .basis(EventType.DOCUMENTATION)
                .confidence("high")
                .status(EventType.PROPOSED)
                .build();
    }

    private static Way way(final Condition... conditions) {
        return new Way(List.of(conditions), List.of());
    }

    private static Condition equalsTo(final String field, final String value) {
        return Condition.fromJson(Map.of("field", field, "equals", value));
    }

    private static Condition matches(final String field, final String regex) {
        return Condition.fromJson(Map.of("field", field, "matches", regex));
    }

    private static Condition not(final Condition condition) {
        return Condition.fromJson(Map.of("field", condition.field(), "equals", condition.equalTo(), "not", true));
    }
}
