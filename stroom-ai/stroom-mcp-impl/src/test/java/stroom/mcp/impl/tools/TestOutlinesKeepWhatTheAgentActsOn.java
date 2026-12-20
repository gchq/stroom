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

import stroom.ai.impl.tools.JsonValues;
import stroom.ai.impl.tools.LargeResults;
import stroom.ai.impl.tools.ToolCaller;
import stroom.ai.impl.tools.ToolName;
import stroom.ai.impl.workspace.ChatWorkspace;
import stroom.ai.impl.workspace.SessionWorkspace;

import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;

/// Every tool that outlines a result too large to give whole never cuts the parts its own instructions (hint, next,
/// notes) tell the agent to act on: a draft's note asking the agent to match each header of meta_headers, cut by the
/// outline to 3 of 7, would leave 4 never matched or asked. Checked for a client over /mcp
/// ([LargeResults#WHOLE_RESULT_CHARS]) and for Stroom AI's chat ([LargeResults#CHAT_OUTLINE_CHARS]).
class TestOutlinesKeepWhatTheAgentActsOn {

    private static final ToolCaller CLIENT = new ToolCaller(ToolCaller.Kind.EXTERNAL_CLIENT, "claude-code");
    // A part the result's instructions name, which no tool keeps by name.
    private static final String ACT_ON = "headers_to_match";

    static Stream<Tool> tools() {
        return Stream.of(
                new Tool(ToolName.DRAFT_TRANSLATION_MAPPING.id(), (caller, result, workspace, limit) ->
                        DraftOutline.outlineIfLarge(caller, result, workspace, "acme-v1", limit)),
                new Tool(ToolName.CATALOGUE_EVENT_TYPES.id(), (caller, result, workspace, limit) ->
                        CatalogueOutline.outlineIfLarge(caller, workspace, "acme-v1", result, limit)),
                new Tool(ToolName.WRITE_DOCUMENTATION.id(), (caller, result, workspace, limit) ->
                        DocumentationOutline.outlineIfLarge(caller, workspace, "acme-v1", result, limit)),
                new Tool(ToolName.DRAFT_INDEX_MAPPING.id(), (caller, result, workspace, limit) ->
                        IndexMappingOutline.outlineIfLarge(caller, workspace, "acme", result, limit)),
                new Tool(ToolName.SURVEY_FEED.id(), (caller, result, workspace, limit) ->
                        SurveyOutline.outlineIfLarge(caller, workspace, "acme-v1", result, limit)),
                new Tool(ToolName.BUILD_TRANSLATION_XSLT.id(), (caller, result, workspace, limit) ->
                        BuiltRulesTrim.outlineIfLarge(caller, workspace, "acme-v1", result, limit)));
    }

    @ParameterizedTest
    @MethodSource("tools")
    void aPartTheNotesNameIsNeverCutForAClientOverMcp(final Tool tool) {
        final Map<String, Object> result = tooLarge(tool, "notes", List.of("Match each header of " + ACT_ON + "."));
        final Map<String, Object> before = JsonValues.deepCopy(result);

        tool.outline().apply(CLIENT, result, workspace(), LargeResults.WHOLE_RESULT_CHARS);

        assertThat(result).as(tool.name()).containsKey(LargeResults.WHOLE_RESULT);
        assertThat(result.get(ACT_ON)).as(tool.name()).isEqualTo(before.get(ACT_ON));
        assertThat(result.get("filler")).as(tool.name()).isNotEqualTo(before.get("filler"));
    }

    @ParameterizedTest
    @MethodSource("tools")
    void aPartTheHintOrNextNamesIsNeverCutInStroomAisChatsOutline(final Tool tool) {
        for (final String instruction : List.of("hint", "next")) {
            final Map<String, Object> result = tooLarge(tool, instruction, "hint".equals(instruction)
                    ? "Propose what each of " + ACT_ON + " fills."
                    : Map.of("do", "Match each of " + ACT_ON));
            final Map<String, Object> before = JsonValues.deepCopy(result);

            final Map<String, Object> outline = LargeResults.forCaller(ToolCaller.STROOM_AI_CHAT, result,
                    (caller, said, limit) -> tool.outline().apply(caller, said, workspace(), limit));

            assertThat(outline).as(tool.name() + " " + instruction).isNotNull();
            assertThat(outline.get(ACT_ON)).as(tool.name() + " " + instruction).isEqualTo(before.get(ACT_ON));
        }
    }

    @ParameterizedTest
    @MethodSource("tools")
    void aPartNamedThatWouldTakeHalfTheRoomIsStillCut(final Tool tool) {
        final Map<String, Object> result = tooLarge(tool, "notes", List.of("Edit " + ACT_ON + "."));
        result.put(ACT_ON, entries(LargeResults.WHOLE_RESULT_CHARS / 40, "header"));
        final Map<String, Object> before = JsonValues.deepCopy(result);

        tool.outline().apply(CLIENT, result, workspace(), LargeResults.WHOLE_RESULT_CHARS);

        assertThat(result.get(ACT_ON)).as(tool.name()).isNotEqualTo(before.get(ACT_ON));
    }

    // A result of the tool's shape past both limits by a filler list no instruction names, and the part to act on, 7
    // headers named by the given instruction.
    private static Map<String, Object> tooLarge(final Tool tool, final String instruction, final Object said) {
        final Map<String, Object> result = new LinkedHashMap<>();
        if (ToolName.DRAFT_TRANSLATION_MAPPING.id().equals(tool.name())) {
            final List<Map<String, Object>> rules = new ArrayList<>();
            for (int i = 0; i < 300; i++) {
                rules.add(Map.of("name", "process_code" + i,
                        "fields", List.of(Map.of("path", "EventDetail/TypeId", "value", "Process-Code" + i))));
            }
            result.put("mapping", Map.of("input", "json", "events", rules));
        }
        result.put(instruction, said);
        result.put(ACT_ON, entries(7, "header"));
        result.put("filler", entries(1_500, "filler"));
        return result;
    }

    private static List<Map<String, Object>> entries(final int count, final String name) {
        final List<Map<String, Object>> out = new ArrayList<>();
        for (int i = 0; i < count; i++) {
            out.add(Map.of("name", name + i, "values", List.of(Map.of("value", "value of " + name + " " + i,
                    "parts", 4)), "parts", 4, "of", 4));
        }
        return out;
    }

    private static Optional<SessionWorkspace> workspace() {
        final ChatWorkspace chats = TestLargeResults.writable();
        return Optional.of(new SessionWorkspace(chats, 1));
    }


    // --------------------------------------------------------------------------------


    @FunctionalInterface
    private interface Outliner {

        boolean apply(ToolCaller caller, Map<String, Object> result, Optional<SessionWorkspace> workspace, int limit);
    }

    // A tool that outlines its large results, by its name and how it outlines one.
    private record Tool(String name, Outliner outline) {

        @Override
        public String toString() {
            return name;
        }
    }
}
