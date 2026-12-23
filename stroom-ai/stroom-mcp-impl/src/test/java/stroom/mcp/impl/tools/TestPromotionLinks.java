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

import stroom.ai.impl.tools.StroomLinks;
import stroom.docref.DocRef;
import stroom.documentation.shared.DocumentationDoc;
import stroom.index.shared.LuceneIndexDoc;
import stroom.pipeline.shared.PipelineDoc;

import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.IntStream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/// What a promotion shows once done: its card only the steps before enabling a filter, and how to start processing
/// in the chat, each document a plain link.
class TestPromotionLinks {

    private static final DocRef PIPELINE = new DocRef(PipelineDoc.TYPE, "ip-uuid", "ACME - Indexing");
    private static final DocRef OLD = new DocRef(PipelineDoc.TYPE, "old-uuid", "ACME - Indexing V1");
    private static final DocRef INDEX = new DocRef(LuceneIndexDoc.TYPE, "idx-uuid", "ACME-INDEX");
    private static final DocRef NOTES = new DocRef(DocumentationDoc.TYPE, "notes-uuid", "ACME - Source notes");

    @Test
    void theCardHoldsOnlyTheStepsBeforeEnablingNeverAButtonOnlyOpeningADocument() {
        final Map<String, Object> drop = UserActionEntries.esRequest("drop-ecs-acme-v2", "DELETE ecs-acme-v2",
                "Drop 'ecs-acme-v2' so it starts fresh", PIPELINE);
        final List<Map<String, Object>> first = new ArrayList<>();
        first.add(null);
        first.add(drop);

        final List<Map<String, Object>> card = PromotionLinks.card(first);

        assertThat(card).extracting(action -> action.get("id")).containsExactly("drop-ecs-acme-v2");
        assertThat(PromotionLinks.card(List.of())).isEmpty();
    }

    @Test
    void theCardHoldsAtMostItsLimit() {
        final List<Map<String, Object>> many = IntStream.range(0, PromotionLinks.MAX_CARD_ACTIONS + 5)
                .mapToObj(n -> UserActionEntries.esRequest("drop-" + n, "DELETE ecs-acme-v" + n, "Drop it", PIPELINE))
                .toList();

        assertThat(PromotionLinks.card(many)).hasSize(PromotionLinks.MAX_CARD_ACTIONS);
    }

    @Test
    void startingProcessingLinksTheExistingAndNewPipelinesWithEachNewFiltersIdAndState() {
        final Map<String, Object> filter = new LinkedHashMap<>();
        filter.put("filter_id", 186);
        filter.put("pipeline", "ACME - Indexing");
        filter.put("feed", null);
        filter.put("stream_type", "Events");
        filter.put("enabled", false);
        filter.put("before_enabling", "drop 'ecs-acme-v2' first, so it starts fresh");
        filter.put(PromotionProcessing.BUILD_FILTERS, List.of("filter 185, disabled"));

        final String shown = PromotionLinks.startingProcessing(StroomLinks.CHAT, List.of(filter), List.of(),
                List.of(new PromotionLinks.Artefact(PIPELINE, "its new processor filter 186, disabled"),
                        new PromotionLinks.Artefact(OLD, "the earlier version: its processor filters are on its "
                                                         + "Processors tab"),
                        new PromotionLinks.Artefact(INDEX, "the promoted index"),
                        new PromotionLinks.Artefact(NOTES, "the promoted documentation")),
                Set.of("ip-uuid", "idx-uuid", "notes-uuid"), List.of("1. 'ACME - Indexing V1' stays for the feeds "
                                                                     + "this build doesn't move."));

        assertThat(shown).startsWith(PromotionLinks.STARTING_PROCESSING + "\n\n");
        // Each section a heading of its own, each document a plain link.
        assertThat(shown).contains("#### Existing pipelines\n\n- [ACME - Indexing V1](" + link(OLD)
                                   + "): the earlier version: its processor filters are on its Processors tab.")
                .contains("#### New pipelines\n\n- [ACME - Indexing](" + link(PIPELINE) + "): filter 186, "
                          + "disabled, reads Events. Drop 'ecs-acme-v2' first, so it starts fresh. The build's own: "
                          + "filter 185, disabled.")
                .contains("#### Indexes\n\n- [ACME-INDEX](" + link(INDEX) + "): the promoted index.\n\n")
                .contains("#### Before and after enabling\n\n1. 'ACME - Indexing V1' stays")
                .doesNotContain("**", "Source notes", "documentation");
    }

    @Test
    void aFilterIsSaidWithItsPipelineLinkedAndAnIndexingFiltersSourceLinkedToo() {
        final Map<String, Object> events = new LinkedHashMap<>();
        events.put("filter_id", 191);
        events.put("pipeline", "ACME - Events");
        events.put("pipeline_link", "?events");
        final Map<String, Object> noLink = new LinkedHashMap<>();
        noLink.put("filter_id", 7);
        noLink.put("pipeline", "ACME - Old");
        final Map<String, Object> followOn = new LinkedHashMap<>();
        followOn.put("filter_id", 190);
        followOn.put("pipeline", "ACME - Indexing");
        followOn.put("enabled", false);
        followOn.put("reads", "ACME - Indexing V1");

        assertThat(PromotionLinks.filterOn(events)).isEqualTo("filter 191 on [ACME - Events](?events)");
        assertThat(PromotionLinks.filterOn(5, events)).isEqualTo("filter 5 on [ACME - Events](?events)");
        assertThat(PromotionLinks.filterOn(noLink)).isEqualTo("filter 7 on pipeline 'ACME - Old'");
        // What a follow-on reads is linked where the promotion links that pipeline.
        assertThat(PromotionLinks.startingProcessing(StroomLinks.CHAT, List.of(), List.of(followOn),
                List.of(new PromotionLinks.Artefact(OLD, "the earlier version")), Set.of(), List.of()))
                .contains("filter 190, disabled, reads the Events of [ACME - Indexing V1](" + link(OLD) + ").")
                .doesNotContain("#### Indexes");
    }

    @Test
    void withNoExistingPipelinesTheirSectionIsLeftOut() {
        final Map<String, Object> filter = new LinkedHashMap<>();
        filter.put("filter_id", 7);
        filter.put("pipeline", "ACME - Events");
        filter.put("feed", "ACME");
        filter.put("stream_type", "Raw Events");
        filter.put("enabled", false);
        filter.put("pipeline_link", "?action=open-doc&docType=Pipeline&docUuid=ev");

        final String shown = PromotionLinks.startingProcessing(StroomLinks.CHAT, List.of(filter), List.of(),
                List.of(), Set.of(), List.of());

        assertThat(shown).doesNotContain("Existing pipelines").doesNotContain("Before and after")
                .contains("- [ACME - Events](?action=open-doc&docType=Pipeline&docUuid=ev): filter 7, disabled, "
                          + "reads Raw Events of feed 'ACME'.");
    }

    @Test
    void anArtefactNeedsADocumentWithAUuid() {
        assertThatThrownBy(() -> new PromotionLinks.Artefact(null, "x"))
                .isInstanceOf(NullPointerException.class);
    }

    private static String link(final DocRef doc) {
        return StroomLinks.CHAT.documentTarget(doc);
    }
}
