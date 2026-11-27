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


package stroom.ai.impl.tools.timeline;

import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/// Tests [TimelineReader]'s reading of every value of a field an event holds.
class TestTimelineReader {

    @Test
    void everyValueOfAMultiValuedFieldIsReadAndANestedLeafFromItsObjects() {
        final Map<String, List<Object>> fields = Map.of("to", List.of("bob", "ann", " "), "bytes", List.of(12.0),
                "Recipients", List.of(Map.of("Name", List.of("bob"), "Type", List.of("to")),
                        Map.of("Name", List.of("carol"), "Type", List.of("bcc"))));

        assertThat(TimelineReader.all(fields, "to")).containsExactly("bob", "ann");
        // A whole number as the index gives it, without its decimal point.
        assertThat(TimelineReader.all(fields, "bytes")).containsExactly("12");
        // The fields option gives a nested field's leaves as its objects.
        assertThat(TimelineReader.all(fields, "Recipients.Name")).containsExactly("bob", "carol");
        // As the key streams give a nested object: its JSON.
        assertThat(TimelineReader.all(Map.of("Recipients", List.of("{\"Name\":[\"dan\"]}", "not json")),
                "Recipients.Name")).containsExactly("dan");
        assertThat(TimelineReader.all(fields, "missing")).isEmpty();
        assertThat(TimelineReader.all(fields, null)).isEmpty();
    }
}
