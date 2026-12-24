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
import stroom.ai.impl.tools.documents.DocumentAccess;
import stroom.ai.impl.tools.processing.ProcessorFilterAccess;
import stroom.dictionary.shared.DictionaryDoc;
import stroom.docref.DocRef;
import stroom.feed.shared.FeedDoc;
import stroom.pipeline.shared.PipelineDoc;
import stroom.processor.shared.ProcessorFilter;
import stroom.processor.shared.QueryData;
import stroom.query.api.ExpressionItem;
import stroom.query.api.ExpressionOperator;
import stroom.query.api.ExpressionOperator.Op;
import stroom.query.api.ExpressionTerm;
import stroom.query.api.ExpressionTerm.Condition;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;

/// Which old filters select a promotion's new filters' feeds: found live, said as facts on the new filters (never
/// changed), and the selection reported afterwards.
class TestPromotionSwitchOver {

    private static final DocRef V10 = new DocRef(PipelineDoc.TYPE, "v10", "ACME-V1.0-Events");
    private static final DocRef V11 = new DocRef(PipelineDoc.TYPE, "v11", "ACME-V1.1-Events");
    private static final DocRef OTHER = new DocRef(PipelineDoc.TYPE, "other", "Other-Events");
    private static final DocRef DICTIONARY = new DocRef(DictionaryDoc.TYPE, "dict-uuid-1", "ACME feeds");
    private static final String RAW = "Raw Events";

    private final List<ProcessorFilter> filters = new ArrayList<>();
    private final Map<String, DictionaryDoc> dictionaries = new HashMap<>();
    private final ProcessorFilters processorFilters = Mockito.mock(ProcessorFilters.class);
    private final DocumentAccess documentAccess = Mockito.mock(DocumentAccess.class);
    private final StreamProcessing streamProcessing = Mockito.mock(StreamProcessing.class);
    private final PromotionSwitchOver switchOver = new PromotionSwitchOver(() -> processorFilters,
            new PipelineFeeds(Mockito.mock(ProcessorFilterAccess.class), documentAccess, null), streamProcessing);

    @BeforeEach
    void setUp() {
        Mockito.when(processorFilters.all()).thenAnswer(inv -> List.copyOf(filters));
        Mockito.when(documentAccess.read(any(DocRef.class), Mockito.eq(DictionaryDoc.class))).thenAnswer(inv ->
                Optional.ofNullable(dictionaries.get(((DocRef) inv.getArgument(0)).getUuid())));
    }

    @Test
    void aPredecessorReadingMoreFeedsThanTheBuildIsNotedWithTheOtherFeedsItSelects() {
        // The next steps must not advise disabling V1.0's filter while it still translates ACME-B; what is said is
        // facts only: both filters process ACME-A's streams if both are enabled.
        filter(12, V10, true, all(either(feed("ACME-A"), feed("ACME-B")), type(RAW)));

        final List<List<PromotionSwitchOver.OldSelection>> overlaps = switchOver.overlaps(List.of(entry("ACME-A")),
                uuid -> false);

        assertThat(overlaps).singleElement().satisfies(found -> assertThat(found).singleElement()
                .satisfies(selection -> {
                    assertThat(selection.filterId()).isEqualTo(12);
                    assertThat(selection.moving()).containsExactly("ACME-A");
                    assertThat(selection.staying()).containsExactly("ACME-B");
                    assertThat(selection.inTerms()).containsExactly("ACME-A");
                    assertThat(selection.unlisted()).isNull();
                }));
        assertThat(PromotionSwitchOver.said(List.of(entry("ACME-A")), overlaps)).containsExactly(
                "filter 12 of pipeline 'ACME-V1.0-Events' selects ACME-A too; it also selects ACME-B: the new filter "
                + "of 'ACME-V1.1-Events' selects the same streams: if both are enabled, both process them");

        final List<Map<String, Object>> made = made(40);
        PromotionSwitchOver.note(overlaps, made);

        assertThat(made.getFirst().get(PromotionSwitchOver.OLD_FILTERS)).asList().containsExactly(
                "filter 12 of pipeline 'ACME-V1.0-Events' selects ACME-A too; it also selects ACME-B");
        assertThat(made.getFirst()).containsEntry("enabled", false)
                .doesNotContainKeys("switch_over", UserActionEntries.USER_ACTIONS);
        // V1.0 keeps ACME-B: never advised to be disabled.
        assertThat(switchOver.keeps(V10, Set.of("acme-a"))).containsExactly("filter 12 (ACME-B)");
    }

    @Test
    void anOldFilterSelectingOnlyTheBuildsFeedsIsNotedAndLeftAsItIs() {
        // No step ends or disables it: neither the tools nor the card change an old filter.
        filter(12, V10, true, all(feed("ACME-A"), type(RAW)));

        final List<List<PromotionSwitchOver.OldSelection>> overlaps = switchOver.overlaps(List.of(entry("ACME-A")),
                uuid -> false);
        final List<Map<String, Object>> made = made(40);
        final Map<String, Object> before = new LinkedHashMap<>(made.getFirst());
        PromotionSwitchOver.note(overlaps, made);

        assertThat(made.getFirst().get(PromotionSwitchOver.OLD_FILTERS)).asList().containsExactly(
                "filter 12 of pipeline 'ACME-V1.0-Events' selects ACME-A too; it selects no other feed");
        assertThat(made.getFirst().get(PromotionSwitchOver.OLD_SELECTIONS)).isEqualTo(overlaps.getFirst());
        before.put(PromotionSwitchOver.OLD_FILTERS, made.getFirst().get(PromotionSwitchOver.OLD_FILTERS));
        before.put(PromotionSwitchOver.OLD_SELECTIONS, overlaps.getFirst());
        assertThat(made.getFirst()).isEqualTo(before);
        assertThat(filters.getFirst().isEnabled()).isTrue();
        assertThat(filters.getFirst().getMaxMetaCreateTimeMs()).isNull();
        Mockito.verifyNoInteractions(streamProcessing);
        assertThat(switchOver.keeps(V10, Set.of("ACME-A"))).isEmpty();
    }

    @Test
    void aTextTermOldFilterNamesItsFeedsByNameAndIsReadAllTheSame() {
        filter(12, V10, true, all(ExpressionTerm.builder().field("Feed").condition(Condition.EQUALS)
                .value("ACME-A,ACME-B").build(), type(RAW)));
        filter(13, OTHER, true, all(ExpressionTerm.builder().field("Feed").condition(Condition.IN)
                .value("acme-a, ACME-C").build()));

        final List<PromotionSwitchOver.OldSelection> found = switchOver.overlaps(List.of(entry("ACME-A")),
                uuid -> false).getFirst();

        assertThat(found).extracting(selection -> selection.filterId() + ":" + selection.moving() + ":"
                                                  + selection.staying() + ":" + selection.inTerms())
                .containsExactly("12:[ACME-A]:[ACME-B]:[ACME-A]", "13:[ACME-A]:[ACME-C]:[ACME-A]");
    }

    @Test
    void aDictionarySelectedOldFilterIsNotedWithItsDictionary() {
        dictionaries.put(DICTIONARY.getUuid(), DictionaryDoc.builder().uuid(DICTIONARY.getUuid())
                .name(DICTIONARY.getName()).data("ACME-A\nACME-B\n").build());
        filter(12, V10, true, all(inDictionary(), type(RAW)));
        filter(14, OTHER, true, all(inDictionary()));

        final List<List<PromotionSwitchOver.OldSelection>> overlaps = switchOver.overlaps(List.of(entry("ACME-A")),
                uuid -> false);

        final PromotionSwitchOver.OldSelection ofV10 = overlaps.getFirst().getFirst();
        assertThat(ofV10.inTerms()).isEmpty();
        assertThat(ofV10.dictionaries()).singleElement().satisfies(use -> assertThat(use.moving())
                .containsExactly("ACME-A"));
        assertThat(ofV10.said()).contains("(ACME-A through dictionary 'ACME feeds') too", "it also selects ACME-B");
        // The other filter selecting by the same dictionary is noted too.
        assertThat(overlaps.getFirst()).extracting(PromotionSwitchOver.OldSelection::filterId)
                .containsExactly(12, 14);
    }

    @Test
    void oldFiltersWhoseFeedsCantBeListedSaySoPlainly() {
        // A wildcard, a stream type only, an unreadable dictionary: PipelineFeeds can't list their feeds.
        filter(12, V10, true, all(ExpressionTerm.builder().field("Feed").condition(Condition.EQUALS)
                .value("ACME-*").build()));
        filter(13, OTHER, true, all(type(RAW)));
        filter(14, OTHER, true, all(inDictionary()));
        // A wildcard not matching, another stream type: not overlapping.
        filter(15, OTHER, true, all(ExpressionTerm.builder().field("Feed").condition(Condition.EQUALS)
                .value("OTHER-*").build()));
        filter(16, OTHER, true, all(type("Events")));

        final List<PromotionSwitchOver.OldSelection> found = switchOver.overlaps(List.of(entry("ACME-A")),
                uuid -> false).getFirst();

        assertThat(found).extracting(PromotionSwitchOver.OldSelection::filterId).containsExactly(12, 13, 14);
        assertThat(found).extracting(PromotionSwitchOver.OldSelection::unlisted).containsExactly(
                "it selects by the wildcard 'ACME-*'", "it selects by stream type only, any feed's",
                "it selects through dictionary 'ACME feeds', which can't be read");
        assertThat(found.getFirst().said()).isEqualTo("filter 12 of pipeline 'ACME-V1.0-Events' selects ACME-A too; "
                                                      + "it selects by the wildcard 'ACME-*', so which other feeds it "
                                                      + "selects can't be listed");
        assertThat(switchOver.keeps(V10, Set.of("ACME-A"))).containsExactly("filter 12 (it selects by the wildcard "
                                                                            + "'ACME-*')");
    }

    @Test
    void aBrandNewFeedNoOldFilterSelectsKeepsItsFilterAsBefore() {
        // Sample filters (by stream id), filters reading Events (a Pipeline term) and the build's own are passed over.
        filter(12, V10, true, all(feed("ACME-OTHER"), type(RAW)));
        filter(13, V10, true, ExpressionOperator.builder().op(Op.OR).addTerm(ProcessorFilterWrites.term("Id", 5))
                .build());
        filter(14, OTHER, true, all(feed("ACME-A"), ProcessorFilterWrites.pipelineTerm(V10)));
        filter(15, V11, true, all(feed("ACME-A"), type(RAW)));
        filter(16, new DocRef(PipelineDoc.TYPE, "built", "Built"), true, all(feed("ACME-A"), type(RAW)));

        final List<List<PromotionSwitchOver.OldSelection>> overlaps = switchOver.overlaps(List.of(entry("ACME-A"),
                new PromotionProcessing.Entry(OTHER, List.of(), "Events", List.of())), "built"::equals);

        assertThat(overlaps).containsExactly(List.of(), List.of());
        final List<Map<String, Object>> made = made(40);
        final Map<String, Object> before = new LinkedHashMap<>(made.getFirst());
        PromotionSwitchOver.note(overlaps, made);
        assertThat(made.getFirst()).isEqualTo(before);
        assertThat(PromotionSwitchOver.said(List.of(entry("ACME-A")), overlaps.subList(0, 1))).isEmpty();
    }

    @Test
    void aFilterWithNoConditionSelectsEveryFeed() {
        filters.add(ProcessorFilter.builder().id(12).pipelineUuid(V10.getUuid()).pipelineName(V10.getName())
                .enabled(true).build());

        assertThat(switchOver.overlaps(List.of(entry("ACME-A")), uuid -> false).getFirst())
                .singleElement().satisfies(selection -> assertThat(selection.unlisted())
                        .isEqualTo("it has no condition, so it selects every feed's streams"));
    }

    @Test
    void theSelectionReportSaysAFeedSelectedTwiceOrByNoEnabledFilterAndTheOldTasksStillOpen() {
        filter(12, V10, true, all(either(feed("ACME-A"), feed("ACME-B")), type(RAW)));
        filter(40, V11, false, all(feed("ACME-A"), type(RAW)));
        Mockito.when(streamProcessing.openTasks(anyInt(), any())).thenReturn(0);
        Mockito.when(streamProcessing.openTasks(12, List.of("ACME-A"))).thenReturn(3);

        assertThat(switchOver.selectionReport(List.of("ACME-A"), RAW, Set.of(40))).containsExactly(
                "ACME-A (Raw Events) is selected twice, by filters of 2 pipelines: filter 12 ('ACME-V1.0-Events'), "
                + "filter 40 ('ACME-V1.1-Events', disabled). Once both are enabled, each of its streams is processed "
                + "by each: enabling, ending or splitting them is the user's, in Stroom",
                "filter 12 ('ACME-V1.0-Events') still has 3 tasks open for ACME-A");

        // ACME-A removed from filter 12, the new filter not yet enabled: selected by none enabled.
        filters.set(0, filter(12, V10, true, all(feed("ACME-B"), type(RAW))));
        filters.removeLast();
        assertThat(switchOver.selectionReport(List.of("ACME-A"), RAW, Set.of(40))).containsExactly(
                "ACME-A (Raw Events) is selected by no enabled filter, so its new streams aren't processed (filter 40 "
                + "('ACME-V1.1-Events', disabled))");

        // The user switched over in Stroom: nothing to say.
        filters.set(1, filter(40, V11, true, all(feed("ACME-A"), type(RAW))));
        filters.removeLast();
        assertThat(switchOver.selectionReport(List.of("ACME-A"), RAW, Set.of(40))).isEmpty();
    }

    @Test
    void mayReadMatchesWildcardsAndStreamTypesAndTakesAnythingElseAsMaybe() {
        final Map<Object, Object> known = new HashMap<>();
        final ExpressionTerm wildcard = ExpressionTerm.builder().field("Feed").condition(Condition.EQUALS)
                .value("AC?E-*").build();
        assertThat(switchOver.mayRead(wildcard, "ACME-A", RAW, known)).isTrue();
        assertThat(switchOver.mayRead(wildcard, "OTHER", RAW, known)).isFalse();
        assertThat(switchOver.mayRead(ExpressionTerm.builder().field("Feed").condition(Condition.NOT_EQUALS)
                .value("ACME-A").build(), "acme-a", RAW, known)).isFalse();
        assertThat(switchOver.mayRead(ExpressionOperator.builder().op(Op.NOT).addTerm(feed("ACME-A")).build(),
                "ACME-A", RAW, known)).isTrue();
        assertThat(switchOver.mayRead(all(feed("ACME-A"), type("Events")), "ACME-A", RAW, known)).isFalse();
        assertThat(switchOver.mayRead(ExpressionTerm.builder().field("Status").condition(Condition.EQUALS)
                .value("Unlocked").build(), "ACME-A", RAW, known)).isTrue();
    }

    // A filter of the pipeline selecting the expression, listed.
    private ProcessorFilter filter(final int id,
                                   final DocRef pipeline,
                                   final boolean enabled,
                                   final ExpressionOperator expression) {
        final ProcessorFilter filter = ProcessorFilter.builder().id(id).pipelineUuid(pipeline.getUuid())
                .pipelineName(pipeline.getName()).enabled(enabled)
                .queryData(QueryData.builder().expression(expression).build())
                .build();
        filters.add(filter);
        return filter;
    }

    // The new filter V1.1's promotion made, disabled, with no button.
    private static List<Map<String, Object>> made(final int id) {
        final Map<String, Object> result = new LinkedHashMap<>();
        result.put("filter_id", id);
        result.put("pipeline", V11.getName());
        result.put("feed", "ACME-A");
        result.put("enabled", false);
        result.put("pipeline_link", StroomLinks.CHAT.documentTarget(V11));
        return new ArrayList<>(List.of(result));
    }

    private static PromotionProcessing.Entry entry(final String feed) {
        return new PromotionProcessing.Entry(V11, List.of(feed), RAW, List.of());
    }

    private static ExpressionTerm feed(final String name) {
        return ExpressionTerm.builder().field("Feed").condition(Condition.IS_DOC_REF)
                .docRef(new DocRef(FeedDoc.TYPE, name.toLowerCase(), name)).build();
    }

    private static ExpressionTerm type(final String streamType) {
        return ProcessorFilterWrites.term("Type", streamType);
    }

    private static ExpressionTerm inDictionary() {
        return ExpressionTerm.builder().field("Feed").condition(Condition.IN_DICTIONARY).docRef(DICTIONARY).build();
    }

    private static ExpressionOperator all(final ExpressionItem... items) {
        return ProcessorFilterWrites.allOf(List.of(items));
    }

    private static ExpressionOperator either(final ExpressionItem... items) {
        final ExpressionOperator.Builder builder = ExpressionOperator.builder().op(Op.OR);
        for (final ExpressionItem item : items) {
            builder.addItem(item);
        }
        return builder.build();
    }
}
