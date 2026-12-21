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

package stroom.ai.impl.tools;

import stroom.util.json.JsonUtil;

import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/// Checks a side call's JSON schema keeps to strict mode, as a structured response format sent strict needs: every
/// object closed (`additionalProperties` false) with all its properties required, at every level.
public final class StrictSchemas {

    private StrictSchemas() {
        // Static only.
    }

    /// Asserts the schema keeps to strict mode.
    ///
    /// @param schema The schema, as JSON text.
    public static void assertStrict(final String schema) {
        assertNode(JsonUtil.readValue(schema, Map.class));
    }

    private static void assertNode(final Object node) {
        if (node instanceof final Map<?, ?> map) {
            if ("object".equals(map.get("type"))) {
                assertThat(map.get("additionalProperties")).isEqualTo(false);
                assertThat(map.get("properties")).isInstanceOf(Map.class);
                final List<String> properties = ((Map<?, ?>) map.get("properties")).keySet().stream()
                        .map(String::valueOf)
                        .toList();
                assertThat(map.get("required")).isInstanceOf(List.class);
                final List<String> required = ((List<?>) map.get("required")).stream()
                        .map(String::valueOf)
                        .toList();
                assertThat(required).containsExactlyInAnyOrderElementsOf(properties);
            }
            map.values().forEach(StrictSchemas::assertNode);
        } else if (node instanceof final List<?> list) {
            list.forEach(StrictSchemas::assertNode);
        }
    }
}
