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

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class TestToolName {

    @Test
    void aToolIsFoundByTheNameTheAgentCallsItBy() {
        assertThat(ToolName.of("build_translation_xslt")).contains(ToolName.BUILD_TRANSLATION_XSLT);
        assertThat(ToolName.of("get_current_time")).contains(ToolName.GET_CURRENT_TIME);
        assertThat(ToolName.BUILD_TRANSLATION_XSLT.id()).isEqualTo("build_translation_xslt");
    }

    @Test
    void aNameNoStroomToolHasIsNotFound() {
        assertThat(ToolName.of(null)).isEmpty();
        assertThat(ToolName.of("")).isEmpty();
        assertThat(ToolName.of("BUILD_TRANSLATION_XSLT")).isEmpty();
        assertThat(ToolName.of("create_text_converter")).isEmpty();
        assertThat(ToolName.of("mcp__server__tool")).isEmpty();
    }

    @Test
    void theDefinitionOfAToolTakesItsName() {
        assertThat(ToolDefinition.builder(ToolName.JQ).build().name()).isEqualTo("jq");
    }
}
