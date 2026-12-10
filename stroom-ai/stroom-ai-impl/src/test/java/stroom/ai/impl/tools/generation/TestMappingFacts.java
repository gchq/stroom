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

import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

class TestMappingFacts {

    private static TranslationMapping mapping(final String input,
                                              final List<String> jsonFields,
                                              final List<String> xmlFields) {
        return TranslationMapping.fromJson(Map.of("input", input, "json_fields", jsonFields, "xml_fields", xmlFields,
                "events", List.of(Map.of("name", "x", "fields", List.of(
                        Map.of("path", "EventDetail/TypeId", "value", "X"),
                        Map.of("path", "EventDetail/Authenticate/Action", "value", "Logon"))))));
    }

    @Test
    void theInnermostHeldFieldOfEitherKindReadsAField() {
        final List<String> json = List.of("payload/Rec/Body", "outer");
        final List<String> xml = List.of("payload", "outer.inner");

        assertThat(MappingFacts.heldField(json, xml, "payload/Rec/Body.user"))
                .isEqualTo(new MappingFacts.HeldField("payload/Rec/Body", false));
        assertThat(MappingFacts.heldField(json, xml, "payload/Rec/Kind"))
                .isEqualTo(new MappingFacts.HeldField("payload", true));
        assertThat(MappingFacts.heldField(json, xml, "outer.inner/Root/User"))
                .isEqualTo(new MappingFacts.HeldField("outer.inner", true));
        assertThat(MappingFacts.heldField(json, xml, "outer.kind"))
                .isEqualTo(new MappingFacts.HeldField("outer", false));
        assertThat(MappingFacts.heldField(json, xml, "time")).isNull();
        assertThat(MappingFacts.heldField(null, null, "time")).isNull();
    }

    @Test
    void aFieldsKindIsToldFromTheMapping() {
        final TranslationMapping json = mapping("json", List.of("held"), List.of("payload"));
        final TranslationMapping xml = mapping("xml", List.of(), List.of());
        final TranslationMapping splitter = mapping("data_splitter", List.of(), List.of());

        assertThat(MappingFacts.fieldKind(json, "event.user")).isEqualTo(MappingFacts.FieldKind.JSON_KEY);
        assertThat(MappingFacts.fieldKind(json, "held.user")).isEqualTo(MappingFacts.FieldKind.HELD_JSON_KEY);
        assertThat(MappingFacts.fieldKind(json, "payload/Root/User"))
                .isEqualTo(MappingFacts.FieldKind.HELD_XML_NODE);
        assertThat(MappingFacts.fieldKind(xml, "EventData/Data[@Name='X']"))
                .isEqualTo(MappingFacts.FieldKind.XML_NODE);
        assertThat(MappingFacts.fieldKind(splitter, "src_ip")).isEqualTo(MappingFacts.FieldKind.FIELD);
    }
}
