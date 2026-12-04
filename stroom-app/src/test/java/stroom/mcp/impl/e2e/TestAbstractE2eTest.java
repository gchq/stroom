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

import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

@SuppressWarnings("unchecked")
class TestAbstractE2eTest {

    @Test
    void aMappingOfManyFieldsIsDescribedOverAsManyRoundsAsItTakes() {
        // 400 fields, 25 a round (case 140's mapping asked for more than six rounds' worth).
        final List<Map<String, Object>> calls = new ArrayList<>();
        final Map<String, Object> done = AbstractE2eTest.answered("write_documentation", Map.of("build", "b"),
                call -> {
                    calls.add(new LinkedHashMap<>(call));
                    final int given = ((Map<?, ?>) call.getOrDefault("field_descriptions", Map.of())).size();
                    return given >= 400
                            ? Map.of("status", "written")
                            : descriptionsRound(given, 25);
                });

        assertThat(done).containsEntry("status", "written");
        assertThat(calls).hasSize(17);
        assertThat((Map<String, Object>) calls.getLast().get("field_descriptions")).hasSize(400)
                .containsEntry("f0", "E2E: f0, seen as v0")
                .containsKey("f399");
        assertThat(calls.getLast()).containsEntry("build", "b");
    }

    @Test
    void aReviewIsConfirmedByItsIdBeforeTheDescriptions() {
        final Map<String, Object> done = AbstractE2eTest.answered("write_documentation", Map.of(), call -> {
            if (call.get("reviewed") == null) {
                return Map.of("status", "needs_review", "review_id", "r1");
            }
            return call.get("field_descriptions") == null
                    ? descriptionsRound(0, 2)
                    : Map.of("status", "written", "given", call);
        });

        assertThat((Map<String, Object>) done.get("given")).containsEntry("reviewed", "r1")
                .containsKey("field_descriptions");
    }

    @Test
    void aRoundAskingOnlyForFieldsAlreadyDescribedFailsAtOnce() {
        final List<Integer> rounds = new ArrayList<>();

        assertThatThrownBy(() -> AbstractE2eTest.answered("write_documentation", Map.of(), call -> {
            rounds.add(rounds.size());
            return descriptionsRound(0, 3);
        }))
                .isInstanceOf(AssertionError.class)
                .hasMessageStartingWith("write_documentation asked again for fields already described, [f0, f1, f2], "
                                        + "in round 2");
        assertThat(rounds).hasSize(2);
    }

    @Test
    void aToolThatNeverStopsAskingFailsAfterTheMostRoundsSayingSo() {
        assertThatThrownBy(() -> AbstractE2eTest.answered("write_documentation", Map.of(), call ->
                descriptionsRound(((Map<?, ?>) call.getOrDefault("field_descriptions", Map.of())).size(), 1)))
                .isInstanceOf(AssertionError.class)
                .hasMessageStartingWith("write_documentation still asked after " + AbstractE2eTest.MOST_ROUNDS
                                        + " rounds (0 review(s) confirmed, " + AbstractE2eTest.MOST_ROUNDS
                                        + " field(s) described)");
    }

    // A needs_descriptions round asking for the fields f<from> to f<from + count - 1>.
    private static Map<String, Object> descriptionsRound(final int from, final int count) {
        final List<Map<String, Object>> fields = new ArrayList<>();
        for (int n = from; n < from + count; n++) {
            fields.add(Map.of("field", "f" + n, "values", List.of("v" + n)));
        }
        return Map.of("status", "needs_descriptions", "fields", fields);
    }
}
