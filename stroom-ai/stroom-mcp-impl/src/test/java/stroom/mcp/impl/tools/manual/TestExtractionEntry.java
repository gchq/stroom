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

package stroom.mcp.impl.tools.manual;

import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class TestExtractionEntry {

    @Test
    void anEntryIsKeptAsJsonWithoutItsDefaultsAndReadBackTheSame() {
        final ExtractionEntry entry = new ExtractionEntry("s40", "VEHICLE_ASSIGNED", "Vehicle assigned",
                "A vehicle was assigned to a driver.", List.of(Map.of("field", "op", "equals", "VEHICLE_ASSIGNED")),
                List.of("Acting user", "Vehicle"), List.of(new ExamplePointer("s40", 9, 1)), false, null);

        final Map<String, Object> json = entry.toJson();

        assertThat(json).doesNotContainKeys("shared_value", "documentation_error");
        assertThat(json.get("examples")).isEqualTo(List.of(Map.of("section", "s40", "line", 9, "lines", 1)));
        assertThat(ExtractionEntry.fromJson(json)).isEqualTo(entry);
        assertThat(entry.unverified()).isFalse();
    }

    @Test
    void aSharedValueOrADocumentationErrorIsKeptUnverified() {
        final ExtractionEntry shared = new ExtractionEntry("s7", "FileAccessed", "Accessed file", "", null, null,
                null, true, "");
        final ExtractionEntry misspelt = new ExtractionEntry("s9", "NewGroup.", "Added group", "", null, null, null,
                false, "A trailing full stop the records may not write");

        assertThat(shared.unverified()).isTrue();
        assertThat(ExtractionEntry.fromJson(shared.toJson())).isEqualTo(shared);
        assertThat(misspelt.unverified()).isTrue();
        assertThat(misspelt.toJson()).containsEntry("documentation_error",
                "A trailing full stop the records may not write");
        assertThat(ExtractionEntry.fromJson(misspelt.toJson())).isEqualTo(misspelt);
    }

    @Test
    void anEntryWithoutItsSectionOrValueIsRefused() {
        assertThatThrownBy(() -> new ExtractionEntry("s1", " ", "t", "", null, null, null, false, null))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage("An extracted event type needs its section and value");
    }

    @Test
    void anExampleCountsItsLinesFromOneAndDefaultsToOneLine() {
        assertThat(ExamplePointer.fromJson(Map.of("section", "s3", "line", "4"))).isEqualTo(
                new ExamplePointer("s3", 4, 1));
        assertThatThrownBy(() -> new ExamplePointer("s3", 0, 1)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new ExamplePointer("", 1, 1)).isInstanceOf(IllegalArgumentException.class);
    }
}
