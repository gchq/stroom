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

import stroom.util.json.JsonUtil;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/// For tests that a side call's JSON schema is one a strict response format takes: every object closed
/// (`additionalProperties` false) with each of its properties required, at every level. An object of free keys
/// (`additionalProperties` a schema) isn't, so a model taking only strict schemas refuses it.
final class StrictSchemaCheck {

    private StrictSchemaCheck() {
        // Static only.
    }

    /// Asserts the schema is strict at every level.
    ///
    /// @param schema The schema's JSON.
    static void assertStrict(final String schema) {
        assertThat(schema).isNotBlank();
        assertNode(JsonUtil.readValue(schema, Map.class), "$");
    }

    private static void assertNode(final Object node, final String at) {
        if (node instanceof final List<?> list) {
            for (int i = 0; i < list.size(); i++) {
                assertNode(list.get(i), at + "[" + i + "]");
            }
            return;
        }
        if (!(node instanceof final Map<?, ?> map)) {
            return;
        }
        if ("object".equals(map.get("type")) || map.containsKey("properties")) {
            assertThat(map.get("additionalProperties")).as("additionalProperties at " + at).isEqualTo(false);
            final Map<?, ?> properties = (Map<?, ?>) map.get("properties");
            assertThat(properties).as("properties at " + at).isNotNull();
            assertThat(map.get("required")).as("required at " + at).isInstanceOf(List.class);
            final List<Object> required = new ArrayList<>((List<?>) map.get("required"));
            assertThat(required).as("required at " + at)
                    .containsExactlyInAnyOrderElementsOf(new ArrayList<>(properties.keySet()));
            properties.forEach((key, value) -> assertNode(value, at + "." + key));
        }
        for (final String key : List.of("items", "anyOf", "prefixItems")) {
            if (map.containsKey(key)) {
                assertNode(map.get(key), at + "." + key);
            }
        }
    }
}
