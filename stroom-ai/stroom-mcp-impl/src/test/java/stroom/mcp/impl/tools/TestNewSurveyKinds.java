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

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/// The new kinds a survey found that nothing in its build's catalogue recognises: what the draft reads to judge them.
class TestNewSurveyKinds {

    @Test
    void theDraftReadsTheFirstExampleOfAtMostTheCapsShapesTheMostRecordedFirst() {
        // Seen in testing: some 15,500 shapes, three examples each drafted on every plan status.
        final Map<String, Object> shapes = new LinkedHashMap<>();
        for (int n = 0; n < 1_000; n++) {
            final List<Object> examples = new ArrayList<>();
            for (int e = 0; e < 3; e++) {
                examples.add(Map.of("text", "{\"n\": " + n + ", \"e\": " + e + "}"));
            }
            shapes.put("json:n" + n, Map.of("count", (long) n, "examples", examples));
        }

        final List<String> read = NewSurveyKinds.draftInput(List.of(Map.of("shapes", shapes)));

        assertThat(read).hasSize(NewSurveyKinds.MOST_DRAFT_SHAPES);
        assertThat(read.getFirst()).isEqualTo("{\"n\": 999, \"e\": 0}");
        assertThat(read.getLast()).isEqualTo("{\"n\": 800, \"e\": 0}");
        // Fewer shapes than the cap: one example of each.
        assertThat(NewSurveyKinds.draftInput(List.of(Map.of("shapes", Map.of("json:a", Map.of("examples",
                List.of(Map.of("text", "a1"), Map.of("text", "a2")))))))).containsExactly("a1");
    }
}
