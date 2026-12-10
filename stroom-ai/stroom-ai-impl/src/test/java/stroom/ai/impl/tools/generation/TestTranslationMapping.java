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

package stroom.ai.impl.tools.generation;

import org.junit.jupiter.api.Test;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/// A translation mapping's wrapper_fields (decided by the user 2026-12-07): JSON objects wrapping the source's own
/// fields, read and kept for naming their keys' Data.
class TestTranslationMapping {

    @Test
    void wrapperFieldsAreKeptAndWrittenOnlyWhenGiven() {
        final Map<String, Object> wrapped = mapping("json");
        wrapped.put("wrapper_fields", List.of("event"));

        final TranslationMapping read = TranslationMapping.fromJson(wrapped);

        assertThat(read.wrapperFields()).containsExactly("event");
        assertThat(read.toJson(DumpMode.COMPACT)).containsEntry("wrapper_fields", List.of("event"));
        assertThat(TranslationMapping.fromJson(read.toJson(DumpMode.COMPACT)).wrapperFields())
                .containsExactly("event");
        // A mapping without them (every one kept before 2026-12-07) is written as it was.
        final TranslationMapping plain = TranslationMapping.fromJson(mapping("json"));
        assertThat(plain.wrapperFields()).isEmpty();
        for (final DumpMode mode : DumpMode.values()) {
            assertThat(plain.toJson(mode)).doesNotContainKey("wrapper_fields");
        }
    }

    @Test
    void aWrapperInsideJsonAFieldHoldsIsAKeyOfJson() {
        final Map<String, Object> held = mapping("data_splitter");
        held.put("json_fields", List.of("message"));
        held.put("wrapper_fields", List.of("message.detail"));

        assertThat(TranslationMapping.fromJson(held).wrapperFields()).containsExactly("message.detail");
    }

    @Test
    void aWrapperThatIsAFieldHoldingJsonTextIsRefused() {
        final Map<String, Object> given = mapping("json");
        given.put("json_fields", List.of("event"));
        given.put("wrapper_fields", List.of("event"));

        assertThatThrownBy(() -> TranslationMapping.fromJson(given))
                .isInstanceOf(MappingValidationException.class)
                .hasMessageContaining("wrapper_fields 'event' holds JSON as text, which json_fields names already");
    }

    @Test
    void aWrapperThatIsXmlIsRefused() {
        final Map<String, Object> xmlField = mapping("json");
        xmlField.put("xml_fields", List.of("payload"));
        xmlField.put("wrapper_fields", List.of("payload"));
        assertThatThrownBy(() -> TranslationMapping.fromJson(xmlField))
                .isInstanceOf(MappingValidationException.class)
                .hasMessageContaining("wrapper_fields 'payload' is XML");

        final Map<String, Object> inXml = mapping("json");
        inXml.put("xml_fields", List.of("payload"));
        inXml.put("wrapper_fields", List.of("payload/Envelope"));
        assertThatThrownBy(() -> TranslationMapping.fromJson(inXml))
                .isInstanceOf(MappingValidationException.class)
                .hasMessageContaining("wrapper_fields 'payload/Envelope' is XML");

        final Map<String, Object> xmlInput = mapping("xml");
        xmlInput.put("record", "Event");
        xmlInput.put("wrapper_fields", List.of("EventData"));
        assertThatThrownBy(() -> TranslationMapping.fromJson(xmlInput))
                .isInstanceOf(MappingValidationException.class)
                .hasMessageContaining("wrapper_fields 'EventData' isn't a key of JSON");
    }

    @Test
    void aWrapperOfNoJsonOrASelectorIsRefused() {
        final Map<String, Object> splitter = mapping("data_splitter");
        splitter.put("wrapper_fields", List.of("event"));
        assertThatThrownBy(() -> TranslationMapping.fromJson(splitter))
                .isInstanceOf(MappingValidationException.class)
                .hasMessageContaining("wrapper_fields 'event' isn't a key of JSON");

        final Map<String, Object> selector = mapping("json");
        selector.put("wrapper_fields", List.of("event/Item"));
        assertThatThrownBy(() -> TranslationMapping.fromJson(selector))
                .isInstanceOf(MappingValidationException.class)
                .hasMessageContaining("wrapper_fields 'event/Item' is a path into XML or a selector");

        final Map<String, Object> blank = mapping("json");
        blank.put("wrapper_fields", List.of(" "));
        assertThatThrownBy(() -> TranslationMapping.fromJson(blank))
                .isInstanceOf(MappingValidationException.class)
                .hasMessageContaining("wrapper_fields: a wrapper is a JSON object's field name, not blank");
    }

    @Test
    void theDataNameJoinIsKeptAndWrittenOnlyWhereItIsntUnderscores() {
        final Map<String, Object> joined = mapping("json");
        joined.put("data_name_join", "dot");

        final TranslationMapping read = TranslationMapping.fromJson(joined);

        assertThat(read.dataNameJoin()).isEqualTo(DataNameJoin.DOT);
        assertThat(read.toJson(DumpMode.COMPACT)).containsEntry("data_name_join", "dot");
        assertThat(TranslationMapping.fromJson(mapping("json")).dataNameJoin()).isEqualTo(DataNameJoin.UNDERSCORE);
        for (final DumpMode mode : DumpMode.values()) {
            assertThat(TranslationMapping.fromJson(mapping("json")).toJson(mode)).doesNotContainKey("data_name_join");
        }
        final Map<String, Object> other = mapping("json");
        other.put("data_name_join", "camel");
        assertThatThrownBy(() -> TranslationMapping.fromJson(other))
                .isInstanceOf(MappingValidationException.class)
                .hasMessageContaining("data_name_join");
    }

    // A mapping of one rule, of the given input.
    private static Map<String, Object> mapping(final String input) {
        final Map<String, Object> mapping = new LinkedHashMap<>();
        mapping.put("input", input);
        mapping.put("events", List.of(Map.of("name", "access", "fields", List.of(
                Map.of("path", "EventDetail/TypeId", "value", "Access"),
                Map.of("path", "EventDetail/Process/Action", "value", "Execute")))));
        return mapping;
    }
}
