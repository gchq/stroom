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

import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;

class TestKindEntries {

    private static Map<String, Object> example(final int record, final Integer... blocks) {
        return new LinkedHashMap<>(Map.of("text", "r" + record, "location", Map.of("stream", 1L, "part", 0,
                "record", record), KindEntries.BLOCKS, new ArrayList<>(List.of(blocks))));
    }

    @Test
    void examplesAreKeptWhileThereIsRoomThenOnlyToCoverABlockNoneHas() {
        final Map<String, Object> kind = new LinkedHashMap<>();

        KindEntries.offer(kind, example(0, 1), 2);
        KindEntries.offer(kind, example(1, 1), 2);
        final boolean kept = KindEntries.offer(kind, example(2, 1, 2), 2);
        final boolean again = KindEntries.offer(kind, example(3, 1), 2);

        assertThat(kept).isTrue();
        assertThat(again).isFalse();
        assertThat(((List<?>) kind.get("examples")).stream().map(e -> ((Map<?, ?>) e).get("text")).toList())
                .isEqualTo(List.of("r0", "r2"));
    }

    @Test
    void aBlockNoExampleHasIsSaidWhereARecordOfItIs() {
        final Map<String, Object> kind = new LinkedHashMap<>();
        KindEntries.offer(kind, example(0, 1, 2), 1);

        KindEntries.offer(kind, example(5, 3), 1);

        assertThat(kind.get(KindEntries.UNCOVERED)).isEqualTo(Map.of("3", Map.of("stream", 1L, "part", 0,
                "record", 5)));
    }

    @Test
    @SuppressWarnings("unchecked")
    void aSplitBlocksCountsAndExamplesAreTheBlockItSplitFroms() {
        final Map<String, Object> kind = new LinkedHashMap<>(Map.of("count", 4L));
        KindEntries.count(kind, Set.of(1));
        KindEntries.count(kind, Set.of(1, 2));
        KindEntries.offer(kind, example(0, 1), 2);

        KindEntries.split(kind, Map.of(3, 1));

        assertThat(kind.get(KindEntries.BLOCKS)).isEqualTo(Map.of("1", 2L, "2", 1L, "3", 2L));
        assertThat(KindEntries.blocksOf(((List<Map<String, Object>>) kind.get("examples")).getFirst()))
                .containsExactly(1, 3);
        assertThat(KindEntries.always(Map.of("count", 2L, KindEntries.BLOCKS, Map.of("1", 2L, "2", 1L))))
                .containsExactly(1);
    }
}
