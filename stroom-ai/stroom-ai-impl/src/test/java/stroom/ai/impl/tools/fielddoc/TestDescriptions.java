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

package stroom.ai.impl.tools.fielddoc;

import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

class TestDescriptions {

    @Test
    void aMeaningFromTheAgentsKnowledgeSaysSo() {
        // Work package E7: the agent's own notes beside the user's documentation, never passed off as the vendor's.
        final Descriptions descriptions = new Descriptions(Map.of(), false, List.of(
                Map.of("field", "LogonType", "meaning", "How the account logged on", "basis", "agent_knowledge",
                        "confidence", "medium"),
                Map.of("field", "IpAddress", "meaning", "The client's address")));
        assertThat(descriptions.vendor(List.of("LogonType"), null))
                .isEqualTo("How the account logged on (the agent's knowledge, medium confidence).");
        assertThat(descriptions.vendor(List.of("IpAddress"), null)).isEqualTo("The client's address.");
    }

    @Test
    void aFieldDocumentedFromTheXsltAsItRunsKeepsItsDescriptionBothWays() {
        // Seen in testing (2026-11-12): the translation edited by hand (documented as it runs, every field "written
        // by the XSLT") and rebuilt from its mapping by turns; each turn asked for all ~150 descriptions again.
        final Descriptions asRuns = new Descriptions(Map.of("subject", "Subject line."), Map.of("subject",
                List.of("`subject`")), true, List.of());
        assertThat(asRuns.of("subject", WrittenEventDocs.WRITTEN, List.of("Hello"), "schema words"))
                .isEqualTo("Subject line.");
        assertThat(asRuns.wanted()).isEmpty();
        // Kept with where it was known to come from.
        assertThat(asRuns.sources()).containsEntry("subject", List.of("`subject`"));

        // Given while documented as it runs, then rebuilt from the mapping: kept too.
        final Descriptions rebuilt = new Descriptions(Map.of("subject", "Subject line."), Map.of("subject",
                List.of(WrittenEventDocs.WRITTEN)), true, List.of());
        assertThat(rebuilt.of("subject", "`subject`", List.of("Hello"), "schema words")).isEqualTo("Subject line.");
        assertThat(rebuilt.wanted()).isEmpty();
        assertThat(rebuilt.sources()).containsEntry("subject", List.of("`subject`"));

        // A field that really comes from elsewhere now is still asked for again.
        final Descriptions moved = new Descriptions(Map.of("subject", "Subject line."), Map.of("subject",
                List.of("`subject`")), true, List.of());
        moved.of("subject", "`title`", List.of("Hello"), "schema words");
        assertThat(moved.wanted()).containsKey("subject");
    }

    @Test
    void aFieldOfRowsOfSeveralSourcesIsKeptWithEachAndAskedAgainOnlyForANewOne() {
        // Eval case 140 (2026-12-03): TypeId described once, its rows (one an event type section) of several
        // sources; only the last row's was kept, so every rewrite asked for it again.
        final Descriptions first = new Descriptions(Map.of("EventDetail/TypeId", "The event type."), true);
        first.of("EventDetail/TypeId", "\"Logon\" (a)", List.of("v"), "schema words");
        first.of("EventDetail/TypeId", "\"View\" (b)", List.of("v"), "schema words");
        assertThat(first.sources()).containsEntry("EventDetail/TypeId", List.of("\"Logon\" (a)", "\"View\" (b)"));

        final Descriptions again = new Descriptions(first.given(), first.sources(), true, List.of());
        again.of("EventDetail/TypeId", "\"Logon\" (a)", List.of("v"), "schema words");
        again.of("EventDetail/TypeId", "\"View\" (b)", List.of("v"), "schema words");
        assertThat(again.wanted()).isEmpty();

        final Descriptions moved = new Descriptions(first.given(), first.sources(), true, List.of());
        moved.of("EventDetail/TypeId", "\"Logon\" (a2)", List.of("v"), "schema words");
        assertThat(moved.wanted()).containsKey("EventDetail/TypeId");
    }
}
