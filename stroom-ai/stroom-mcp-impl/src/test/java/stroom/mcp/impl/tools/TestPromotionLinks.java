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
import stroom.index.shared.LuceneIndexDoc;
import stroom.pipeline.shared.PipelineDoc;

import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.stream.IntStream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/// The buttons a promotion's card gives: the steps before enabling a filter first, then the artefacts linked.
class TestPromotionLinks {

    private static final DocRef PIPELINE = new DocRef(PipelineDoc.TYPE, "ip-uuid", "ACME - Indexing");
    private static final DocRef INDEX = new DocRef(LuceneIndexDoc.TYPE, "idx-uuid", "ACME-INDEX");

    @Test
    void theDropComesFirstThenEachArtefactOnceAsALink() {
        final Map<String, Object> drop = UserActionEntries.esRequest("drop-ecs-acme-v2", "DELETE ecs-acme-v2",
                "Drop 'ecs-acme-v2' so it starts fresh", PIPELINE);

        final List<Map<String, Object>> card = PromotionLinks.card(StroomLinks.CHAT, List.of(drop), List.of(
                new PromotionLinks.Artefact(PIPELINE, "its new processor filter 40, disabled"),
                new PromotionLinks.Artefact(INDEX, "the promoted index"),
                new PromotionLinks.Artefact(PIPELINE, "again")));

        assertThat(card).extracting(action -> action.get("id")).containsExactly("drop-ecs-acme-v2",
                "link-ip-uuid", "link-idx-uuid");
        assertThat(card).extracting(action -> action.get("action")).containsExactly("elasticsearch_request",
                "open_document", "open_document");
        assertThat(String.valueOf(card.get(1).get("summary"))).isEqualTo("Open Pipeline 'ACME - Indexing': its new "
                                                                          + "processor filter 40, disabled");
        assertThat(String.valueOf(card))
                .doesNotContain("enable_processor_filter", "disable_processor_filter");
    }

    @Test
    void aDocumentAStepOpensAlreadyIsNotLinkedAgainAndANullStepIsLeftOut() {
        // The build's Lucene index, opened to delete its shards before enabling: not linked a second time.
        final Map<String, Object> shards = UserActionEntries.openDocument(StroomLinks.CHAT, INDEX,
                "delete its shards on the Shards tab, so it starts fresh");
        final List<Map<String, Object>> first = new ArrayList<>();
        first.add(null);
        first.add(shards);

        final List<Map<String, Object>> card = PromotionLinks.card(StroomLinks.CHAT, first, List.of(
                new PromotionLinks.Artefact(INDEX, "the promoted index"),
                new PromotionLinks.Artefact(PIPELINE, "its new processor filter 40, disabled")));

        assertThat(card).extracting(action -> action.get("id")).containsExactly(shards.get("id"), "link-ip-uuid");
    }

    @Test
    void theCardHoldsAtMostItsLimitTheStepsKeptFirst() {
        final Map<String, Object> drop = UserActionEntries.esRequest("drop-ecs-acme-v2", "DELETE ecs-acme-v2",
                "Drop 'ecs-acme-v2' so it starts fresh", PIPELINE);
        final List<PromotionLinks.Artefact> many = IntStream.range(0, PromotionLinks.MAX_CARD_ACTIONS + 5)
                .mapToObj(n -> new PromotionLinks.Artefact(new DocRef(PipelineDoc.TYPE, "p-" + n, "P" + n), "promoted"))
                .toList();

        final List<Map<String, Object>> card = PromotionLinks.card(StroomLinks.CHAT, List.of(drop), many);

        assertThat(card).hasSize(PromotionLinks.MAX_CARD_ACTIONS);
        assertThat(card.getFirst().get("id")).isEqualTo("drop-ecs-acme-v2");
        assertThat(card.getLast().get("id")).isEqualTo("link-p-" + (PromotionLinks.MAX_CARD_ACTIONS - 2));
    }

    @Test
    void anArtefactNeedsADocumentWithAUuid() {
        assertThat(PromotionLinks.card(StroomLinks.CHAT, List.of(), List.of())).isEmpty();
        assertThatThrownBy(() -> new PromotionLinks.Artefact(null, "x"))
                .isInstanceOf(NullPointerException.class);
    }
}
