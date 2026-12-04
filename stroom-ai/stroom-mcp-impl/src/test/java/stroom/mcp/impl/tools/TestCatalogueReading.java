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

import org.junit.jupiter.api.Test;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Predicate;

import static org.assertj.core.api.Assertions.assertThat;

class TestCatalogueReading {

    @Test
    void aLocationIsWithinTheReadOnlyWhereItsPartWasReadToIt() {
        // Review #12 (2026-12-04): stream 3 read only to its share, three records of it; stream 4 whole; stream 5's
        // part 2 not read at all.
        final Map<String, String> texts = new LinkedHashMap<>();
        texts.put("stream 3", "[{\"a\": 1}, {\"a\": 2}, {\"a\": 3}]");
        texts.put("stream 4", "{\"a\": 1}\n");
        texts.put("stream 5 part 0", "{\"a\": 1}\n{\"a\": 2}\n");
        final SampleStreamTexts.Texts read = new SampleStreamTexts.Texts(texts, List.of(),
                List.of(new SampleStreamTexts.Cut("stream 3", 3L, 0)));

        final Predicate<List<Long>> readAt = CatalogueReading.readAt(read);

        assertThat(readAt.test(List.of(3L, 0L, 2L))).isTrue();
        assertThat(readAt.test(List.of(3L, 0L, 3L))).isFalse();
        assertThat(readAt.test(List.of(3L, 0L, 0L))).isTrue();
        // Read whole: every record of it.
        assertThat(readAt.test(List.of(4L, 0L, 40L))).isTrue();
        assertThat(readAt.test(List.of(5L, 0L, 1L))).isTrue();
        assertThat(readAt.test(List.of(5L, 2L, 0L))).isFalse();
        // A stream not read.
        assertThat(readAt.test(List.of(6L, 0L, 0L))).isFalse();
    }
}
