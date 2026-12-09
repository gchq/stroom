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

package stroom.mcp.impl;

import stroom.ai.impl.tools.AbstractBuiltInTool;
import stroom.ai.impl.tools.StroomTool;
import stroom.ai.impl.tools.ToolSchema;
import stroom.ai.impl.tools.ToolSchema.AnyOfSchema;
import stroom.ai.impl.tools.ToolSchema.ArraySchema;
import stroom.ai.impl.tools.ToolSchema.IntegerSchema;
import stroom.ai.impl.tools.ToolSchema.ObjectSchema;
import stroom.ai.impl.tools.ToolSchema.StringSchema;
import stroom.util.shared.NullSafe;

import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/// A tool's schema as an MCP client is given it, as JSON Schema.
class TestMcpToolSchemas {

    @Test
    void aValueOfAnyOfSeveralFormsIsJsonSchemasAnyOf() {
        final ToolSchema schema = ArraySchema.builder()
                .items(AnyOfSchema.of("A source.", StringSchema.builder().description("A name.").build(),
                        ObjectSchema.builder().addStringProperty("index", "The index.").required("index").build()))
                .description("The sources.")
                .build();

        assertThat(McpToolSchemas.toJsonSchema(schema)).isEqualTo(Map.of(
                "type", "array",
                "description", "The sources.",
                "items", Map.of(
                        "description", "A source.",
                        "anyOf", List.of(
                                Map.of("type", "string", "description", "A name."),
                                Map.of("type", "object",
                                        "properties", Map.of("index", Map.of("type", "string",
                                                "description", "The index.")),
                                        "required", List.of("index"))))));
    }

    @Test
    void everyStreamIdListTakesWholeNumbersAndARequiredOneAtLeastOne() {
        // With string items a local model sent [], blanks or ["[1, 2]"] for the ids; with integer items and
        // minItems 1 it sent them.
        final List<String> problems = new ArrayList<>();
        final List<String> found = new ArrayList<>();
        for (final StroomTool tool : new EveryTool().tools()) {
            final ObjectSchema parameters = tool.definition().parameters();
            if (parameters != null) {
                streamIdLists(tool.definition().name(), parameters, found, problems);
            }
        }

        assertThat(found).as("the stream id lists walked").hasSizeGreaterThan(25)
                .contains("step_sample.stream_ids", "review_coverage.raw_stream_ids", "processor_tasks.streams");
        assertThat(problems).isEmpty();
    }

    @Test
    void aListsFewestItemsIsJsonSchemasMinItems() {
        assertThat(McpToolSchemas.toJsonSchema(AbstractBuiltInTool.nonEmptyStreamIdsSchema("Streams.")))
                .isEqualTo(Map.of(
                        "type", "array",
                        "description", "Streams.",
                        "items", Map.of("type", "integer", "description", "A stream id."),
                        "minItems", 1));
        assertThat(McpToolSchemas.toJsonSchema(AbstractBuiltInTool.streamIdsSchema("Streams.")))
                .doesNotContainKey("minItems");
    }

    private static void streamIdLists(final String where,
                                      final ObjectSchema object,
                                      final List<String> found,
                                      final List<String> problems) {
        object.properties().forEach((name, property) -> {
            final String at = where + "." + name;
            if (name.endsWith("stream_ids") || "processor_tasks.streams".equals(at)) {
                found.add(at);
                if (!(property instanceof final ArraySchema array) || !(array.items() instanceof IntegerSchema)) {
                    problems.add(at + " is not a list of whole numbers");
                } else if (NullSafe.list(object.required()).contains(name)
                           && !Integer.valueOf(1).equals(array.minItems())) {
                    problems.add(at + " is required but may be empty");
                }
            } else if (property instanceof final ObjectSchema nested) {
                streamIdLists(at, nested, found, problems);
            } else if (property instanceof final ArraySchema array
                       && array.items() instanceof final ObjectSchema nested) {
                streamIdLists(at + "[]", nested, found, problems);
            }
        });
    }
}

