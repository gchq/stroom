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

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class TestManualSection {

    @Test
    void aSectionIsKeptAsJsonAndReadBackTheSame() {
        final ManualSection section = new ManualSection("s12", List.of("4. Vehicles", "4.3 Audit events"), 120, 168,
                6_400, "ab12", SectionKind.EVENT_REFERENCE);

        final Map<String, Object> json = section.toJson();

        assertThat(json).containsEntry("kind", "event_reference").containsEntry("heading_path",
                List.of("4. Vehicles", "4.3 Audit events"));
        assertThat(ManualSection.fromJson(json)).isEqualTo(section);
        assertThat(section.title()).isEqualTo("4.3 Audit events");
    }

    @Test
    void textBeforeTheFirstHeadingHasNoTitleAndAnUnknownKindIsOther() {
        final Map<String, Object> json = new LinkedHashMap<>(new ManualSection("s1", null, 0, 3, 90, null, null)
                .toJson());
        json.put("kind", "chapter");
        json.put("start_line", "0");

        final ManualSection read = ManualSection.fromJson(json);

        assertThat(read.title()).isEmpty();
        assertThat(read.kind()).isEqualTo(SectionKind.OTHER);
        assertThat(read.sha256()).isEmpty();
    }

    @Test
    void aSectionEndingBeforeItStartsIsRefused() {
        assertThatThrownBy(() -> new ManualSection("s2", List.of(), 10, 9, 0, "", SectionKind.OTHER))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage("Section s2 runs from line 10 to 9");
    }

    @Test
    void aKindIsFoundByItsIdWhateverItsCase() {
        assertThat(SectionKind.fromId(" Field_Reference ")).contains(SectionKind.FIELD_REFERENCE);
        assertThat(SectionKind.fromId(null)).isEmpty();
        assertThat(SectionKind.GLOSSARY.id()).isEqualTo("glossary");
    }
}
