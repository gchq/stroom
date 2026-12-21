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

import stroom.security.api.SecurityContext;
import stroom.util.shared.UserRef;

import org.junit.jupiter.api.Test;
import org.mockito.Mockito;

import java.lang.ref.WeakReference;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/// The MCP test client ([McpTestClient]) as a test holds it: once dropped, nothing keeps it (or the app behind its
/// tools) alive, so the e2e classes run one after another in a test JVM don't each keep their app.
class TestMcpTestClient {

    @Test
    void aClientDroppedIsNotKeptByItsStandInExchange() throws InterruptedException {
        final WeakReference<McpTestClient> dropped = new WeakReference<>(client(true));

        assertThat(collected(dropped)).isTrue();
    }

    @Test
    void aPipelinesDocumentationGetsTheSectionsItCantBeSavedWithoutAndOthersAreSentAsTheyAre() {
        final Map<String, Object> pipeline = Map.of("pipeline_uuid", "p", "markdown",
                "# Acme\n\n## Purpose and data\n\nLogons.\n\n### open items\n\nOne.\n");

        assertThat(McpTestClient.withDocumentationSections("write_documentation", pipeline).get("markdown"))
                .isEqualTo("# Acme\n\n## Purpose and data\n\nLogons.\n\n### open items\n\nOne.\n\n"
                           + "## Conformance\n\nNone.\n");
        final Map<String, Object> placeholder = Map.of("pipeline_uuid", "p", "markdown", "unused");
        final Map<String, Object> evaluation = Map.of("pipeline_uuid", "p", "evaluation", true, "markdown",
                "## Findings\n\nClean.");
        final Map<String, Object> index = Map.of("index_uuid", "i", "markdown", "## Output\n\nx");
        assertThat(McpTestClient.withDocumentationSections("write_documentation", placeholder)).isSameAs(placeholder);
        assertThat(McpTestClient.withDocumentationSections("write_documentation", evaluation)).isSameAs(evaluation);
        assertThat(McpTestClient.withDocumentationSections("write_documentation", index)).isSameAs(index);
        assertThat(McpTestClient.withDocumentationSections("propose_skill", pipeline)).isSameAs(pipeline);
    }

    @Test
    void aClientOfferingSamplingDroppedIsNotKeptByItsStandInExchange() throws InterruptedException {
        final WeakReference<McpTestClient> dropped = new WeakReference<>(new McpTestClient(
                Mockito.mock(McpTools.class), Mockito.mock(SecurityContext.class), owner(), true,
                request -> "a reply"));

        assertThat(collected(dropped)).isTrue();
    }

    private static McpTestClient client(final boolean canShowForms) {
        return new McpTestClient(Mockito.mock(McpTools.class), Mockito.mock(SecurityContext.class), owner(),
                canShowForms);
    }

    private static UserRef owner() {
        return UserRef.builder().uuid("owner-uuid").subjectId("owner").build();
    }

    // Whether the referent is collected within a few garbage collections.
    private static boolean collected(final WeakReference<?> reference) throws InterruptedException {
        for (int i = 0; i < 50 && reference.get() != null; i++) {
            System.gc();
            Thread.sleep(20);
        }
        return reference.get() == null;
    }
}
