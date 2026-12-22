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

import stroom.documentation.shared.DocumentationDoc;
import stroom.feed.shared.FeedDoc;

import org.junit.jupiter.api.Test;
import org.mockito.Mockito;

import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/// A build's test feeds, as promotion finds them, and the test feeds a text names.
class TestBuildTestFeeds {

    private static final String BUILD = "bb";

    private final BuildRecords records = Mockito.mock(BuildRecords.class);
    private final BuildFacts facts = Mockito.mock(BuildFacts.class);

    @Test
    void aFeedNamedAsTheToolsNameATestFeedIsOneInAnyCase() {
        Mockito.when(records.entry(Mockito.anyString(), Mockito.anyString())).thenReturn(Map.of());

        assertThat(BuildTestFeeds.isTestFeed(records, BUILD, feed("t", "ACME-MCP-TEST"))).isTrue();
        assertThat(BuildTestFeeds.isTestFeed(records, BUILD, feed("t", "acme-mcp-test"))).isTrue();
        assertThat(BuildTestFeeds.isTestFeed(records, BUILD, feed("f", "ACME"))).isFalse();
    }

    @Test
    void aFeedRecordedAsTheEventsOutputOfTheFeedsTheBuildWorksFromIsOneButNotAGroupsOwnOutput() {
        Mockito.when(records.entry(BUILD, "out")).thenReturn(Map.of(BuildFeeds.OUTPUT_FOR, List.of("ACME")));
        final Map<String, Object> group = new HashMap<>();
        group.put(BuildFeeds.OUTPUT_FOR, List.of("ACME"));
        group.put(BuildFeeds.GROUP_OUTPUT, "Messaging");
        Mockito.when(records.entry(BUILD, "grp")).thenReturn(group);

        assertThat(BuildTestFeeds.isTestFeed(records, BUILD, feed("out", "ACME-EVENTS"))).isTrue();
        assertThat(BuildTestFeeds.isTestFeed(records, BUILD, feed("grp", "ACME-MESSAGING"))).isFalse();
    }

    @Test
    void aWorkingCopyOrAnotherTypeOfDocumentIsNeverATestFeed() {
        final Map<String, Object> copy = new HashMap<>(feed("c", "ACME-MCP-TEST"));
        copy.put("working_copy_of", "prod");

        assertThat(BuildTestFeeds.isTestFeed(records, BUILD, copy)).isFalse();
        assertThat(BuildTestFeeds.isTestFeed(records, BUILD, Map.of("type", DocumentationDoc.TYPE, "uuid", "d",
                "name", "ACME-MCP-TEST"))).isFalse();
    }

    @Test
    void theBuildsTestFeedsAreNamedAndItsProductionFeedsAreTheFeedsItWorksFrom() {
        final List<Map<String, Object>> docs = List.of(feed("t", "ACME-MCP-TEST"), feed("f", "ACME-COPY"),
                Map.of("type", DocumentationDoc.TYPE, "uuid", "d", "name", "ACME-Events"));
        Mockito.when(facts.buildDocs(BUILD)).thenReturn(docs);
        Mockito.when(facts.buildSourceFeeds(BUILD, docs)).thenReturn(List.of("ACME"));
        Mockito.when(records.entry(Mockito.anyString(), Mockito.anyString())).thenReturn(Map.of());
        final BuildTestFeeds testFeeds = new BuildTestFeeds(facts, records);

        assertThat(testFeeds.names(BUILD)).containsExactly("ACME-MCP-TEST");
        assertThat(testFeeds.productionFeeds(BUILD)).containsExactly("ACME");
    }

    @Test
    void aTextNamesATestFeedOnlyByItsWholeNameInAnyCase() {
        final List<String> names = List.of("ACME-MCP-TEST", "OTHER-MCP-TEST");

        assertThat(BuildTestFeeds.named("Reads acme-mcp-test's Events.", names)).containsExactly("ACME-MCP-TEST");
        assertThat(BuildTestFeeds.named("Feeds: ACME-MCP-TEST, OTHER-MCP-TEST.", names))
                .containsExactly("ACME-MCP-TEST", "OTHER-MCP-TEST");
        assertThat(BuildTestFeeds.named("[feed](?docName=ACME-MCP-TEST)", names)).containsExactly("ACME-MCP-TEST");
        // A longer name that starts or ends with it is another feed.
        assertThat(BuildTestFeeds.named("ACME-MCP-TESTING and X-ACME-MCP-TEST and ACME_MCP-TEST", names)).isEmpty();
        assertThat(BuildTestFeeds.named("ACME", names)).isEmpty();
    }

    @Test
    void noTextOrNoNameNamesNothing() {
        assertThat(BuildTestFeeds.named(null, List.of("ACME-MCP-TEST"))).isEmpty();
        assertThat(BuildTestFeeds.named("", List.of("ACME-MCP-TEST"))).isEmpty();
        assertThat(BuildTestFeeds.named("ACME-MCP-TEST", List.of())).isEmpty();
        assertThat(BuildTestFeeds.named("ACME-MCP-TEST", List.of(" "))).isEmpty();
    }

    @Test
    void whatToNameInsteadIsTheProductionFeedByNameWhereKnown() {
        assertThat(BuildTestFeeds.nameInstead(List.of())).isEqualTo("the production feed the pipeline reads");
        assertThat(BuildTestFeeds.nameInstead(List.of("ACME"))).isEqualTo(
                "the production feed the pipeline reads ('ACME')");
        assertThat(BuildTestFeeds.nameInstead(List.of("A", "B"))).isEqualTo(
                "the production feeds the pipeline reads ('A', 'B')");
    }

    private static Map<String, Object> feed(final String uuid, final String name) {
        return Map.of("type", FeedDoc.TYPE, "uuid", uuid, "name", name);
    }
}
