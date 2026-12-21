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

import stroom.util.json.JsonUtil;

import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;

class TestSideCallJson {

    @Test
    void theJsonObjectIsReadFromAFenceProseOrEscapesAndNoneIsNull() {
        assertThat(SideCallJson.object("```json\n{\"a\": 1}\n```")).isEqualTo(Map.of("a", 1));
        assertThat(SideCallJson.object("Here it is: {\"a\": [1]} as asked.")).isEqualTo(Map.of("a", List.of(1)));
        assertThat(SideCallJson.object("{\\\"a\\\": \\\"b\\\"}")).isEqualTo(Map.of("a", "b"));
        assertThat(SideCallJson.object("{}")).isEmpty();
        assertThat(SideCallJson.object("I can't tell.")).isNull();
        assertThat(SideCallJson.object("{not json")).isNull();
        assertThat(SideCallJson.object(null)).isNull();
    }

    @Test
    void theJsonArrayIsReadAndNoneIsNull() {
        assertThat(SideCallJson.array("Verdicts: [{\"id\": 1}]")).isEqualTo(List.of(Map.of("id", 1)));
        assertThat(SideCallJson.array("none")).isNull();
        assertThat(SideCallJson.array("[broken")).isNull();
    }

    @Test
    void rowsAreReadAsAMapOfStringsAsIsAnObjectOfThem() {
        assertThat(SideCallJson.rows(List.of(Map.of("value", "Success", "to", true), Map.of("value", "Failed",
                "to", "false"), Map.of("to", "x"), "not a row"), "value", "to"))
                .containsExactly(Map.entry("Success", "true"), Map.entry("Failed", "false"));
        assertThat(SideCallJson.rows(Map.of("Success", true), "value", "to")).isEqualTo(Map.of("Success", "true"));
        assertThat(SideCallJson.rows("text", "value", "to")).isNull();
        assertThat(SideCallJson.rows(null, "value", "to")).isNull();
    }

    @Test
    void theRowsSchemaIsStrict() {
        assertStrict("{\"type\": \"object\", \"properties\": {\"rows\": " + SideCallJson.rowsSchema("value", "to")
                     + "}, \"required\": [\"rows\"], \"additionalProperties\": false}");
    }

    /// Asserts a side call's schema is one a strict response format takes: an object at its root, and every object
    /// in it with additional properties refused and each of its properties required.
    ///
    /// @param schema The schema.
    static void assertStrict(final String schema) {
        final Map<?, ?> root = JsonUtil.readValue(schema, Map.class);
        assertThat(root.get("type")).isEqualTo("object");
        assertStrictNode(root);
    }

    private static void assertStrictNode(final Object node) {
        if (node instanceof final Map<?, ?> map) {
            if ("object".equals(map.get("type"))) {
                assertThat(map.get("additionalProperties")).as("additionalProperties of %s", map).isEqualTo(false);
                assertThat(map.get("properties")).as("properties of %s", map).isInstanceOf(Map.class);
                assertThat(Set.copyOf((List<?>) map.get("required"))).as("required of %s", map)
                        .isEqualTo(((Map<?, ?>) map.get("properties")).keySet());
            }
            map.values().forEach(TestSideCallJson::assertStrictNode);
        } else if (node instanceof final List<?> list) {
            list.forEach(TestSideCallJson::assertStrictNode);
        }
    }
}
