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

/// What a promotion shows once done: its card only the steps before enabling a filter, and what to do next in the
/// chat as one numbered list, each document linked with its kind.
class TestPromotionLinks {

    private static final DocRef PIPELINE = new DocRef(PipelineDoc.TYPE, "ip-uuid", "ACME - Indexing");
    private static final DocRef EVENTS = new DocRef(PipelineDoc.TYPE, "ev-uuid", "ACME - Events");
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
    void whatToDoNextIsOneNumberedListInTheOrderToDoIt() {
        final Map<String, Object> events = new LinkedHashMap<>();
        events.put("filter_id", 191);
        events.put("pipeline", "ACME - Events");
        events.put("feed", "ACME");
        events.put("stream_type", "Raw Events");
        events.put("enabled", false);
        final Map<String, Object> indexing = new LinkedHashMap<>();
        indexing.put("filter_id", 192);
        indexing.put("pipeline", "ACME - Indexing");
        indexing.put("feed", null);
        indexing.put("stream_type", "Events");
        indexing.put("enabled", false);
        indexing.put(PromotionProcessing.BEFORE, PromotionProcessing.DROP);
        indexing.put(PromotionProcessing.INDEX, "ecs-acme-v2");
        indexing.put(PromotionProcessing.WAITS_FOR, 191);
        indexing.put(UserActionEntries.USER_ACTIONS, List.of(UserActionEntries.esRequest("drop-ecs-acme-v2",
                "DELETE ecs-acme-v2", "Drop 'ecs-acme-v2' so it starts fresh", PIPELINE)));
        final DocRef dashboard = new DocRef("Dashboard", "vd-uuid", "ACME-INDEX-VERIFY");

        // The indexing filter listed first, as the plan may give it: enabled after the translation filter all the same.
        final String shown = PromotionLinks.whatToDoNext(StroomLinks.CHAT, List.of(indexing, events), List.of(),
                List.of(new PromotionLinks.Artefact(EVENTS, "promoted"),
                        new PromotionLinks.Artefact(PIPELINE, "promoted"),
                        new PromotionLinks.Artefact(INDEX, "the promoted index"),
                        new PromotionLinks.Artefact(NOTES, "the promoted documentation")),
                Set.of("ev-uuid", "ip-uuid", "idx-uuid", "notes-uuid"),
                Map.of("ACME - Events", "translation pipeline", "ACME - Indexing", "indexing pipeline"),
                List.of(dashboard), List.of(), List.of());

        assertThat(shown).isEqualTo(String.join("\n",
                PromotionLinks.WHAT_TO_DO_NEXT,
                "",
                "The new processor filters are disabled. Enable them in this order, each on its pipeline's Processors "
                + "tab. Once enabled, a filter processes all its streams, existing ones included. New data on the "
                + "feed waits until the translation filter is enabled.",
                "",
                "1. Ask your cluster admin to empty the Elasticsearch index 'ecs-acme-v2' before you enable the "
                + "indexing filter (step 3): in Kibana Dev Tools, run `DELETE ecs-acme-v2`. The request is also "
                + "shown below, to copy. Stroom can't tell when it has been run, so check with them before you go on.",
                "2. Enable filter 191 on the [translation pipeline ACME - Events](" + link(EVENTS) + "). It "
                + "processes the Raw Events streams of feed 'ACME'.",
                "3. Once filter 191 (step 2) has processed the build's streams, enable filter 192 on the [indexing "
                + "pipeline ACME - Indexing](" + link(PIPELINE) + ").",
                "4. Once the indexing filter has run, check the documents in the [Lucene index ACME-INDEX]("
                + link(INDEX) + "): open the [dashboard ACME-INDEX-VERIFY](" + link(dashboard) + "), which searches "
                + "every stream of the last 7 days.",
                "5. To pause processing, disable a filter again on its pipeline's Processors tab. When you enable it "
                + "again, it carries on from where it stopped."));
    }

    @Test
    void aLuceneIndexIsEmptiedByTheUserAndAProductionIndexIsTheUsersToDecide() {
        final Map<String, Object> lucene = new LinkedHashMap<>();
        lucene.put("filter_id", 7);
        lucene.put("pipeline", "ACME - Indexing");
        lucene.put("enabled", false);
        lucene.put(PromotionProcessing.BEFORE, PromotionProcessing.EMPTY);
        lucene.put(PromotionProcessing.INDEX, "ACME-INDEX");
        final Map<String, Object> production = new LinkedHashMap<>();
        production.put("filter_id", 8);
        production.put("pipeline", "ACME - Indexing V2");
        production.put("enabled", false);
        production.put(PromotionProcessing.BEFORE, PromotionProcessing.PRODUCTION);
        production.put(PromotionProcessing.INDEX, "ecs-prod");
        production.put("before_enabling", "'ecs-prod' is not dropped: it is a production index. Enabled, this "
                                          + "filter indexes into it beside what it holds: you decide whether that "
                                          + "is meant");

        final String shown = PromotionLinks.whatToDoNext(StroomLinks.CHAT, List.of(lucene, production), List.of(),
                List.of(new PromotionLinks.Artefact(INDEX, "the promoted index")), Set.of("idx-uuid"), Map.of(),
                List.of(), List.of(), List.of());

        assertThat(shown).contains("1. Delete the shards of the [Lucene index ACME-INDEX](" + link(INDEX) + ") on "
                                   + "its Shards tab, so it starts empty, before you enable the indexing filter "
                                   + "(step 3).")
                .contains("2. Before you enable the indexing filter (step 4): 'ecs-prod' is not dropped: it is a "
                          + "production index.")
                .contains("3. Enable filter 7 on the indexing pipeline 'ACME - Indexing'.")
                // With no translation filter to enable, nothing is said of new data waiting for one.
                .doesNotContain("New data on the feed");
    }

    @Test
    void theDocumentsAreCheckedInTheNewVersionsIndexDocNeverInTheEarlierOneLinkedBesideIt() {
        // A new version's own Lucene Index doc is promoted beside the earlier one (its version_of), linked as an
        // artefact too: the new version's filters never index into the earlier one, so it isn't one to check.
        final DocRef newDoc = new DocRef(LuceneIndexDoc.TYPE, "idx-v11-uuid", "ACME-INDEX-V1.1");
        final Map<String, Object> indexing = new LinkedHashMap<>();
        indexing.put("filter_id", 8);
        indexing.put("pipeline", "ACME - Indexing-V1.1");
        indexing.put("enabled", false);

        final String shown = PromotionLinks.whatToDoNext(StroomLinks.CHAT, List.of(indexing), List.of(),
                List.of(new PromotionLinks.Artefact(newDoc, "the promoted index"),
                        new PromotionLinks.Artefact(INDEX, PromotionLinks.EARLIER_INDEX)),
                Set.of("idx-v11-uuid"), Map.of("ACME - Indexing-V1.1", "indexing pipeline"), List.of(), List.of(),
                List.of());

        assertThat(shown).contains("Once the indexing filter has run, check the documents in the [Lucene index "
                                   + "ACME-INDEX-V1.1](" + link(newDoc) + ").")
                .doesNotContain("[Lucene index ACME-INDEX](");
    }

    @Test
    void aFilterIsSaidWithItsPipelineLinkedAndAFollowOnsSourceLinkedToo() {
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
        followOn.put(PromotionLinks.PIPELINE_KIND, "indexing pipeline");

        assertThat(PromotionLinks.filterOn(events)).isEqualTo("filter 191 on the [pipeline ACME - Events](?events)");
        assertThat(PromotionLinks.filterOn(5, events)).isEqualTo("filter 5 on the [pipeline ACME - Events](?events)");
        assertThat(PromotionLinks.filterOn(noLink)).isEqualTo("filter 7 on pipeline 'ACME - Old'");
        // Named by its kind where it is known.
        events.put(PromotionLinks.PIPELINE_KIND, "translation pipeline");
        noLink.put(PromotionLinks.PIPELINE_KIND, "indexing pipeline");
        assertThat(PromotionLinks.filterOn(events)).isEqualTo("filter 191 on the [translation pipeline ACME - Events]"
                                                              + "(?events)");
        assertThat(PromotionLinks.filterOn(noLink)).isEqualTo("filter 7 on indexing pipeline 'ACME - Old'");
        events.remove(PromotionLinks.PIPELINE_KIND);
        noLink.remove(PromotionLinks.PIPELINE_KIND);
        // What a follow-on reads is linked where the promotion links that pipeline, an earlier one listed after.
        assertThat(PromotionLinks.whatToDoNext(StroomLinks.CHAT, List.of(), List.of(followOn),
                List.of(new PromotionLinks.Artefact(OLD, "the earlier version")), Set.of(), Map.of(), List.of(),
                List.of(), List.of()))
                .contains("1. Enable filter 190 on the indexing pipeline 'ACME - Indexing'. It reads the Events of the "
                          + "[translation pipeline ACME - Indexing V1](" + link(OLD) + ").")
                // Linked in the steps already: not listed again.
                .doesNotContain("#### Earlier and related pipelines");
    }

    @Test
    void onlyTheEarlierAndRelatedPipelinesNotLinkedInTheStepsAreListed() {
        final Map<String, Object> followOn = new LinkedHashMap<>();
        followOn.put("filter_id", 190);
        followOn.put("pipeline", "ACME - Indexing");
        followOn.put("enabled", false);
        followOn.put("reads", "ACME - Indexing V1");
        final DocRef related = new DocRef(PipelineDoc.TYPE, "rel-uuid", "ACME - Related");

        final String shown = PromotionLinks.whatToDoNext(StroomLinks.CHAT, List.of(), List.of(followOn),
                List.of(new PromotionLinks.Artefact(OLD, "the earlier version"),
                        new PromotionLinks.Artefact(related, "reads the same feed")), Set.of(), Map.of(), List.of(),
                List.of(), List.of());

        assertThat(shown).endsWith("#### Earlier and related pipelines\n\n- [pipeline ACME - Related](" + link(related)
                                   + "): reads the same feed.")
                .containsOnlyOnce("[translation pipeline ACME - Indexing V1](");
    }

    @Test
    void anOlderFilterOnTheSameFeedsIsOneShortSentenceWithItsPipelineLinked() {
        final DocRef earlier = new DocRef(PipelineDoc.TYPE, "ev1", "ACME-V1.0-Events");
        final Map<String, Object> running = translation(40, new PromotionSwitchOver.OldSelection(3, earlier, true,
                List.of("ACME"), List.of(), List.of("ACME"), List.of(), null));
        final Map<String, Object> disabled = translation(41, new PromotionSwitchOver.OldSelection(4, earlier, false,
                List.of("ACME"), List.of(), List.of("ACME"), List.of(), null));
        final Map<String, Object> shared = translation(42, new PromotionSwitchOver.OldSelection(5, earlier, true,
                List.of("ACME", "ACME-2"), List.of("OTHER"), List.of(), List.of(), null));

        final String shown = PromotionLinks.whatToDoNext(StroomLinks.CHAT, List.of(running, disabled, shared),
                List.of(), List.of(), Set.of(), Map.of("ACME-V1.1-Events", "translation pipeline"), List.of(),
                List.of(), List.of());

        assertThat(shown).contains("Filter 3 on the [translation pipeline ACME-V1.0-Events](" + link(earlier) + ") "
                                   + "also processes feed ACME: disable it first, or both process the same streams.")
                .contains("Filter 4 on the [translation pipeline ACME-V1.0-Events](" + link(earlier) + "), "
                          + "disabled, also selects feed ACME: if you enable it, both process the same streams.")
                .contains("Filter 5 on the [translation pipeline ACME-V1.0-Events](" + link(earlier) + ") also "
                          + "processes feeds ACME, ACME-2 (and OTHER): take those feeds out of it first, or "
                          + "both process the same streams.")
                .doesNotContain("Older filters");
    }

    @Test
    void withNothingToEnableNoOrderNorPauseIsSaid() {
        final Map<String, Object> drop = UserActionEntries.esRequest("drop-ecs-acme-test", "DELETE ecs-acme-test",
                "Drop the build's test index 'ecs-acme-test'", PIPELINE);

        final String shown = PromotionLinks.whatToDoNext(StroomLinks.CHAT, List.of(), List.of(), List.of(),
                Set.of(), Map.of(), List.of(), List.of("Keep 'ACME - Indexing V1' for the feeds this build doesn't "
                                                       + "move: ACME-2."), List.of(drop));

        assertThat(shown).isEqualTo(String.join("\n",
                PromotionLinks.WHAT_TO_DO_NEXT,
                "",
                "1. Keep 'ACME - Indexing V1' for the feeds this build doesn't move: ACME-2.",
                "2. Your cluster admin can also run `DELETE ecs-acme-test` in Kibana Dev Tools: drop the build's "
                + "test index 'ecs-acme-test'."));
    }

    @Test
    void eachDocumentsKindIsSaidInWords() {
        assertThat(PromotionLinks.kindOf(PipelineDoc.TYPE, "Events")).isEqualTo("translation pipeline");
        assertThat(PromotionLinks.kindOf(PipelineDoc.TYPE, "Indexing")).isEqualTo("indexing pipeline");
        assertThat(PromotionLinks.kindOf(PipelineDoc.TYPE, null)).isEqualTo("pipeline");
        assertThat(PromotionLinks.kindOf("XSLT", "Events")).isEqualTo("translation XSLT");
        assertThat(PromotionLinks.kindOf("XSLT", "Common")).isEqualTo("common XSLT module");
        assertThat(PromotionLinks.kindOf("ElasticIndex", null)).isEqualTo("Elasticsearch index");
        assertThat(PromotionLinks.kindOf(DocumentationDoc.TYPE, "Events")).isEqualTo("documentation");
        assertThat(PromotionLinks.kindOf("Dashboard", null)).isEqualTo("dashboard");
        assertThat(PromotionLinks.kindOf("Unknown", null)).isEqualTo("Unknown");
    }

    @Test
    void anArtefactNeedsADocumentWithAUuid() {
        assertThatThrownBy(() -> new PromotionLinks.Artefact(null, "x"))
                .isInstanceOf(NullPointerException.class);
    }

    private static Map<String, Object> translation(final int filterId,
                                                   final PromotionSwitchOver.OldSelection old) {
        final Map<String, Object> filter = new LinkedHashMap<>();
        filter.put("filter_id", filterId);
        filter.put("pipeline", "ACME-V1.1-Events");
        filter.put("enabled", false);
        filter.put(PromotionSwitchOver.OLD_SELECTIONS, List.of(old));
        return filter;
    }

    private static String link(final DocRef doc) {
        return StroomLinks.CHAT.documentTarget(doc);
    }
}
