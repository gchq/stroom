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

import stroom.ai.impl.AiCompactionConfig;
import stroom.ai.impl.tools.ToolCallContext;
import stroom.ai.impl.tools.ToolCaller;
import stroom.ai.impl.tools.ToolSession;
import stroom.ai.impl.tools.UserQuestions;
import stroom.mcp.impl.tools.manual.ManualThreshold;

import org.junit.jupiter.api.Test;

import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

class TestKeptManuals {

    @Test
    void theThresholdIsTheGivenWindowsElseTheChatModelsElseTheDefault() {
        final AiCompactionConfig config = new AiCompactionConfig();

        assertThat(KeptManuals.threshold(null, 200_000, config)).isEqualTo(new KeptManuals.Threshold(
                ManualThreshold.longManualChars(200_000, config), "the chat's model's context window of 200000 "
                                                                  + "tokens"));
        assertThat(KeptManuals.threshold(50_000, 200_000, config).basis()).isEqualTo("your context window of "
                                                                                     + "50000 tokens");
        // Over /mcp, nothing given: a 131k model's.
        final KeptManuals.Threshold unknown = KeptManuals.threshold(context(), 0, config);
        assertThat(unknown.chars()).isEqualTo(20_316);
        assertThat(unknown.basis()).startsWith("a 131072-token context window, Stroom's default");
    }

    @Test
    void aShortManualIsReadWholeAndNothingIsOutlined() {
        final Map<String, Object> read = KeptManuals.reading("ACME - Reference - Codes", "u1", "## Codes\n",
                new KeptManuals.Threshold(100, "a test"), null);

        assertThat(read).isEqualTo(Map.of("name", "ACME - Reference - Codes", "uuid", "u1", "chars", 9, "read",
                "whole"));
    }

    @Test
    @SuppressWarnings("unchecked")
    void aLongManualWithoutAWorkspaceIsOutlinedButNotSaved() {
        final Map<String, Object> read = KeptManuals.reading("ACME - Reference - Codes", "u1",
                "## Events\n\n" + "Event A1, B2 and C3. ".repeat(10), new KeptManuals.Threshold(100, "a test"),
                null);

        assertThat(read).containsEntry("read", "by section").containsKey("outline");
        assertThat((Map<String, Object>) read.get("outline")).doesNotContainKey("saved");
        assertThat((String) read.get("how")).contains("catalogue_event_types section=<id>").doesNotContain("jq");
        assertThat((Map<String, Object>) read.get("outline")).doesNotContainKey("event_reference");
    }

    private static ToolCallContext context() {
        return ToolCallContext.builder(new ToolSession(ToolSession.Kind.MCP, "mcp-session-1",
                        new ToolCaller(ToolCaller.Kind.EXTERNAL_CLIENT, "A test client")))
                .userQuestions(UserQuestions.NONE)
                .build();
    }
}
