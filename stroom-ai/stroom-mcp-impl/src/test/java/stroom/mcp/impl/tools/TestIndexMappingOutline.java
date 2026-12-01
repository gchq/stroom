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
import stroom.ai.impl.workspace.ChatWorkspace;
import stroom.ai.impl.workspace.SessionWorkspace;
import stroom.util.json.JsonUtil;

import org.junit.jupiter.api.Test;
import org.mockito.Mockito;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;

/// A draft_index_mapping result too large for a client outside Stroom: seen in eval case 140 on Haiku, six results
/// of about 100,000 characters, each saved by the client to a file of its own, so its problems and the sample's paths
/// not mapped went unread.
class TestIndexMappingOutline {

    private static final int LIMIT = LargeResults.WHOLE_RESULT_CHARS;
    private static final String SAVED = "/outputs/draft_index_mapping/ecs-acme-v1.json";

    @Test
    void aLargePlanIsOutlinedWithWhatToActOnKeptWhole() {
        final ChatWorkspace chats = TestLargeResults.writable();
        final Map<String, Object> result = drafted(400);
        final Map<String, Object> before = JsonValues.deepCopy(new LinkedHashMap<>(result));
        assertThat(LargeResults.length(result)).isGreaterThan(LIMIT);

        assertThat(IndexMappingOutline.outlineIfLarge(TestLargeResults.CLIENT,
                Optional.of(new SessionWorkspace(chats, 1)), "ecs-acme-v1", result, LIMIT)).isTrue();

        assertThat(LargeResults.length(result)).isLessThanOrEqualTo(LIMIT);
        for (final String kept : List.of("status", "table", "changed", "problems", "populated_paths_not_mapped",
                "fields_not_in_sample", "draft_notes", "hint")) {
            assertThat(result.get(kept)).as(kept).isEqualTo(before.get(kept));
        }
        final Map<?, ?> plan = (Map<?, ?>) result.get("plan");
        assertThat(JsonValues.strings(plan.get("fields"))).hasSize(400)
                .startsWith("field0 (keyword) <- EventDetail/Network/Permit/Data[@Name='Name0']/@Value");
        assertThat(plan.get("index_name")).isEqualTo("ecs-acme-v1");
        assertThat(String.valueOf(plan.get("outlined"))).contains("save_xslt with index_plan left out");
        assertThat(((Map<?, ?>) result.get("rendered")).get("characters")).isEqualTo(
                LargeResults.length(before.get("rendered")));
        assertThat(result).containsKey(LargeResults.WHOLE_RESULT);
        final Map<?, ?> saved = JsonUtil.readValue(TestLargeResults.written(chats, SAVED), Map.class);
        assertThat(JsonValues.maps(((Map<?, ?>) saved.get("plan")).get("fields"))).hasSize(400)
                .first().satisfies(field -> assertThat(field.get("description"))
                        .isEqualTo("The value of Data Name0 as the source gives it."));
    }

    @Test
    void aSmallResultOrOneForStroomAisChatOrWithoutAWorkspaceIsGivenWhole() {
        final ChatWorkspace chats = Mockito.mock(ChatWorkspace.class);
        final Map<String, Object> small = drafted(3);
        final Map<String, Object> smallBefore = new LinkedHashMap<>(small);
        assertThat(IndexMappingOutline.outlineIfLarge(TestLargeResults.CLIENT,
                Optional.of(new SessionWorkspace(chats, 1)), "ecs-acme-v1", small, LIMIT)).isFalse();
        assertThat(small).isEqualTo(smallBefore);

        final Map<String, Object> chat = drafted(400);
        final Map<String, Object> chatBefore = new LinkedHashMap<>(chat);
        assertThat(IndexMappingOutline.outlineIfLarge(ToolCaller.STROOM_AI_CHAT,
                Optional.of(new SessionWorkspace(chats, 1)), "ecs-acme-v1", chat, LIMIT)).isFalse();
        assertThat(chat).isEqualTo(chatBefore);
        Mockito.verifyNoInteractions(chats);

        final Map<String, Object> noWorkspace = drafted(400);
        final Map<String, Object> noWorkspaceBefore = new LinkedHashMap<>(noWorkspace);
        assertThat(IndexMappingOutline.outlineIfLarge(TestLargeResults.CLIENT, Optional.empty(), "ecs-acme-v1",
                noWorkspace, LIMIT)).isFalse();
        assertThat(noWorkspace).isEqualTo(noWorkspaceBefore);
    }

    @Test
    void aPartNotOfTheShapeExpectedIsLeftAsItIs() {
        final ChatWorkspace chats = TestLargeResults.writable();
        final Map<String, Object> result = drafted(400);
        result.put("plan", "x".repeat(60_000));

        assertThat(IndexMappingOutline.outlineIfLarge(TestLargeResults.CLIENT,
                Optional.of(new SessionWorkspace(chats, 1)), "ecs-acme-v1", result, LIMIT)).isTrue();

        // Cut as any other text is, never dropped.
        assertThat(result).containsKey("plan");
        assertThat(LargeResults.length(result)).isLessThanOrEqualTo(LIMIT);
    }

    // A draft amended, as draft_index_mapping changes= gives it back.
    private static Map<String, Object> drafted(final int count) {
        final List<Map<String, Object>> fields = new ArrayList<>();
        final StringBuilder table = new StringBuilder("| Field | Type |\n| --- | --- |\n");
        final StringBuilder mapping = new StringBuilder();
        final List<Map<String, Object>> rendered = new ArrayList<>();
        for (int k = 0; k < count; k++) {
            final Map<String, Object> field = new LinkedHashMap<>();
            field.put("name", "field" + k);
            field.put("type", "keyword");
            field.put("source", "EventDetail/Network/Permit/Data[@Name='Name" + k + "']/@Value");
            field.put("description", "The value of Data Name" + k + " as the source gives it.");
            field.put("transform", null);
            field.put("multiple", false);
            fields.add(field);
            if (k < 40) {
                table.append("| field").append(k).append(" | keyword |\n");
            }
            mapping.append("- `field").append(k).append("`: from Data Name").append(k).append('\n');
            rendered.add(Map.of("name", "field" + k, "mapping", Map.of("type", "keyword", "ignore_above", 1024)));
        }
        final Map<String, Object> plan = new LinkedHashMap<>();
        plan.put("backend", "elasticsearch");
        plan.put("index_name", "ecs-acme-v1");
        plan.put("time_field", "@timestamp");
        plan.put("fields", fields);
        final Map<String, Object> result = new LinkedHashMap<>();
        result.put("status", "needs_showing");
        result.put("table", table.toString());
        result.put("changed", List.of("renamed field1 to user.name"));
        result.put("plan", plan);
        result.put("problems", List.of("field2: 'EventDetail/Network/Permit/Data' holds no Value in the sample"));
        result.put("rendered", rendered);
        result.put("populated_paths_not_mapped", List.of("EventDetail/Network/Permit/Data[@Name='Zone']/@Value"));
        result.put("fields_not_in_sample", List.of("field3"));
        result.put("field_mapping", mapping.toString());
        result.put("draft_notes", List.of("one note"));
        result.put("hint", "Show the user the plan's fields (table).");
        return result;
    }
}
