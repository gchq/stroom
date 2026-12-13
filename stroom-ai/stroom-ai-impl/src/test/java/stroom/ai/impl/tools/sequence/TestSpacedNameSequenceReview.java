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

package stroom.ai.impl.tools.sequence;

import stroom.ai.api.ElasticEql.Event;
import stroom.ai.api.ElasticEql.Sequence;
import stroom.ai.impl.tools.sequence.EqlQueryWriter.Step;
import stroom.ai.impl.tools.sequence.EqlSequenceResults.Review;
import stroom.ai.impl.tools.sequence.EqlSequenceResults.Row;
import stroom.docref.DocRef;
import stroom.search.elastic.shared.ElasticIndexDoc;

import org.junit.jupiter.api.Disabled;
import org.junit.jupiter.api.Test;

import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/// Audit of 2026-12-13: an eql_sequence review query over index fields whose names hold a space. StroomQL reads a
/// double-quoted name in select as that text in every row (QuotedSelectFields, seen with "Create Time"); a field
/// whose name has a space is ${...} there, as SequenceStroomQl writes it.
class TestSpacedNameSequenceReview {

    private static final String TIME = "event time";
    private static final long T0 = 1_767_225_600_000L;
    private static final DocRef DEVICES = new DocRef(ElasticIndexDoc.TYPE, "devices-uuid", "Devices");

    @Test
    void theJoinOfSequenceStroomQlNamesASpacedFieldByItsReference() {
        assertThat(SequenceStroomQl.field(null, "User Name")).isEqualTo("${User Name}");
        assertThat(SequenceStroomQl.field(null, "user")).isEqualTo("user");
    }

    @Test
    @Disabled("gh-5848 spaced field names: EqlSequenceResults.name() writes a spaced field in double quotes, "
              + "which a StroomQL select and sort read as text")
    void theReviewQuerySelectsASpacedFieldByItsReference() {
        final List<Step> steps = List.of(new Step(1, List.of(), List.of("User Name"), false, 1, List.of(), Map.of()),
                new Step(2, List.of(), List.of("Subject User"), false, 1, List.of(), Map.of()));
        final List<Row> rows = EqlSequenceResults.rows(List.of(new Sequence(List.of("alice"), List.of(
                event(T0, 1, 1), event(T0 + 60_000, 2, 2)))), steps, TIME);

        final Review review = EqlSequenceResults.review(DEVICES, TIME, true, rows, steps, 1, 10_000);

        // Seen: sort by "event time" and select StreamId, EventId, "event time", "User Name".
        assertThat(review.query()).contains("sort by ${event time}")
                .contains("select StreamId, EventId, ${event time}, ${User Name}");
    }

    private static Event event(final long time, final long streamId, final long eventId) {
        final Map<String, List<Object>> all = new HashMap<>();
        all.put(TIME, List.of(time));
        all.put("StreamId", List.of(streamId));
        all.put("EventId", List.of(eventId));
        return new Event("index", "id-" + eventId, false, all);
    }
}
