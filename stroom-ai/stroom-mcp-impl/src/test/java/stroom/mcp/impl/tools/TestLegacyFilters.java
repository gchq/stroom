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
import stroom.docref.DocRef;
import stroom.feed.shared.FeedDoc;
import stroom.meta.shared.Meta;
import stroom.pipeline.shared.PipelineDoc;
import stroom.processor.shared.ProcessorFilter;
import stroom.processor.shared.QueryData;
import stroom.query.api.ExpressionItem;
import stroom.query.api.ExpressionOperator;
import stroom.query.api.ExpressionTerm;
import stroom.query.api.ExpressionTerm.Condition;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;

/// The processor filters outside a build that would take what the build's processing writes into a feed: named as a
/// warning, never changed.
class TestLegacyFilters {

    private static final DocRef OLD = new DocRef(PipelineDoc.TYPE, "old", "OLD-Indexing");
    private static final DocRef EVENTS_PIPELINE = new DocRef(PipelineDoc.TYPE, "ev", "ACME-V1.0-Events");
    private static final DocRef INDEXING = new DocRef(PipelineDoc.TYPE, "ix", "ACME-V1.0-Indexing");
    private static final Map<String, Set<String>> WRITES = Map.of("ACME", Set.of("Events", "Error"));

    private final List<ProcessorFilter> filters = new ArrayList<>();
    private final ProcessorFilters processorFilters = Mockito.mock(ProcessorFilters.class);
    private final PipelineOutputs pipelineOutputs = Mockito.mock(PipelineOutputs.class);
    private final StreamProcessing streamProcessing = Mockito.mock(StreamProcessing.class);
    private final WriteGuard guard = Mockito.mock(WriteGuard.class);
    private final PromotionSwitchOver switchOver = new PromotionSwitchOver(() -> processorFilters,
            new PipelineFeeds(Mockito.mock(ProcessorFilterAccess.class), Mockito.mock(DocumentAccess.class), null),
            streamProcessing);
    private final LegacyFilters legacy = new LegacyFilters(() -> processorFilters, () -> switchOver,
            pipelineOutputs, streamProcessing, guard);

    @BeforeEach
    void setUp() {
        Mockito.when(processorFilters.all()).thenAnswer(inv -> List.copyOf(filters));
        Mockito.when(guard.buildOf(any())).thenReturn(Optional.empty());
        Mockito.when(pipelineOutputs.writesOutput("ev")).thenReturn(true);
        Mockito.when(pipelineOutputs.outputStreamType("ev")).thenReturn("Events");
        Mockito.when(pipelineOutputs.outputFeed(any())).thenReturn(Optional.empty());
    }

    @Test
    void aFilterSelectingTheFeedsEventsWithNoPipelineConditionIsNamed() {
        // It takes Events whichever pipeline wrote them: the build's too.
        filter(12, OLD, true, all(feed("ACME"), type("Events")));

        final List<LegacyFilters.Legacy> found = legacy.selecting(WRITES, uuid -> false);

        assertThat(found).singleElement().satisfies(filter -> {
            assertThat(filter.filterId()).isEqualTo(12);
            assertThat(filter.pipeline()).isEqualTo(OLD);
            assertThat(filter.enabled()).isTrue();
            assertThat(filter.feeds()).containsExactly("ACME");
            assertThat(filter.types()).containsExactly("Events");
        });
        assertThat(LegacyFilters.said(found, StroomLinks.CHAT)).singleElement().asString()
                .startsWith("Filter 12 of pipeline 'OLD-Indexing' (enabled), outside this build, has no Pipeline "
                            + "condition and takes feed ACME's Events streams: it would process those this build "
                            + "writes there too. Nothing is changed: what to do about it is yours, in Stroom (")
                .contains("docUuid=old");
        // Nothing is changed.
        assertThat(filters.getFirst().isEnabled()).isTrue();
    }

    @Test
    void aFilterWithNoFeedConditionOrNoTypeConditionTakesWhatIsWrittenToo() {
        filter(13, OLD, false, all(type("Events")));
        filter(14, OLD, true, all(feed("ACME")));
        filter(15, OLD, true, all(inDictionary("ACME")));

        assertThat(legacy.selecting(WRITES, uuid -> false))
                .extracting(found -> found.filterId() + "|" + found.enabled() + "|" + found.types())
                .containsExactly("13|false|[Events]", "14|true|[Error, Events]", "15|true|[Error, Events]");
    }

    @Test
    void aFilterSelectingStreamIdsAnotherTypeOrFeedOrTheBuildsOwnIsNotOne() {
        // A sample.
        filter(21, OLD, true, all(ProcessorFilterWrites.term("Id", 6)));
        filter(22, OLD, true, all(feed("ACME"), type("Raw Events")));
        filter(23, OLD, true, all(feed("OTHER"), type("Events")));
        // The build's own pipeline, and one in a build's workspace.
        filter(24, EVENTS_PIPELINE, true, all(feed("ACME"), type("Events")));
        final DocRef inABuild = new DocRef(PipelineDoc.TYPE, "other-build", "Other build's pipeline");
        filter(25, inABuild, true, all(feed("ACME"), type("Events")));
        Mockito.when(guard.buildOf(new DocRef(PipelineDoc.TYPE, "other-build"))).thenReturn(Optional.of("b2"));

        assertThat(legacy.selecting(WRITES, "ev"::equals)).isEmpty();
        // Nothing written: nothing read.
        assertThat(legacy.selecting(Map.of(), uuid -> false)).isEmpty();
    }

    @Test
    void aFilterWithAPipelineConditionIsNamedWithOrWithoutAFeedCondition() {
        // Events of the pipelines it names: one may be the build's, or translate the same data as the build, so the
        // data is processed twice.
        final DocRef prod = new DocRef(PipelineDoc.TYPE, "prod-ev", "ACME-Events");
        filter(20, OLD, true, all(feed("ACME"), type("Events"), ProcessorFilterWrites.pipelineTerm(prod)));
        filter(26, OLD, false, all(type("Events"), ProcessorFilterWrites.pipelineTerm(prod)));
        // Another feed's: not one.
        filter(27, OLD, true, all(feed("OTHER"), type("Events"), ProcessorFilterWrites.pipelineTerm(prod)));

        final List<LegacyFilters.Legacy> found = legacy.selecting(WRITES, uuid -> false);

        assertThat(found).extracting(LegacyFilters.Legacy::filterId).containsExactly(20, 26);
        assertThat(LegacyFilters.said(found, StroomLinks.CHAT).getFirst())
                .startsWith("Filter 20 of pipeline 'OLD-Indexing' (enabled), outside this build, has a Pipeline "
                            + "condition ('ACME-Events') and takes feed ACME's Events streams those write: should one "
                            + "be this build's, or process the same data as this build, it would process that data "
                            + "twice. Nothing is changed: what to do about it is yours, in Stroom (");
        // Nothing is changed.
        assertThat(filters).extracting(ProcessorFilter::isEnabled).containsExactly(true, false, true);
    }

    @Test
    void whatAPipelineWritesIsItsOutputIntoItsFeedAndErrorsBesideItsInputs() {
        // A translation: its Events into the input's feed, or the feed it is given (a build's test feed), or the one
        // its stream appender names; an Error stream beside each input.
        assertThat(legacy.writes(EVENTS_PIPELINE, List.of("ACME"), null))
                .isEqualTo(Map.of("ACME", Set.of("Error", "Events")));
        assertThat(legacy.writes(EVENTS_PIPELINE, List.of("ACME"), "ACME-MCP-TEST"))
                .isEqualTo(Map.of("ACME", Set.of("Error"), "ACME-MCP-TEST", Set.of("Events")));
        Mockito.when(pipelineOutputs.outputFeed("ev")).thenReturn(Optional.of("ACME-GROUP-EVENTS"));
        assertThat(legacy.writes(EVENTS_PIPELINE, List.of("ACME"), null))
                .isEqualTo(Map.of("ACME", Set.of("Error"), "ACME-GROUP-EVENTS", Set.of("Events")));
        // An indexing pipeline writes no stream but its errors.
        assertThat(legacy.writes(INDEXING, List.of("ACME"), null)).isEqualTo(Map.of("ACME", Set.of("Error")));
        // By the streams it processes.
        Mockito.when(streamProcessing.metas(List.of(6L))).thenReturn(List.of(Meta.builder().id(6L)
                .feedName("ACME").build()));
        assertThat(legacy.writes(INDEXING, List.of(6L), null)).isEqualTo(Map.of("ACME", Set.of("Error")));
    }

    private void filter(final int id,
                        final DocRef pipeline,
                        final boolean enabled,
                        final ExpressionOperator expression) {
        filters.add(ProcessorFilter.builder().id(id).pipelineUuid(pipeline.getUuid()).pipelineName(pipeline.getName())
                .enabled(enabled).queryData(QueryData.builder().expression(expression).build()).build());
    }

    private static ExpressionTerm feed(final String name) {
        return ExpressionTerm.builder().field("Feed").condition(Condition.IS_DOC_REF)
                .docRef(new DocRef(FeedDoc.TYPE, name.toLowerCase(), name)).build();
    }

    // A dictionary that can't be read: it may list the feed.
    private static ExpressionTerm inDictionary(final String name) {
        return ExpressionTerm.builder().field("Feed").condition(Condition.IN_DICTIONARY)
                .docRef(new DocRef("Dictionary", "dict", name + " feeds")).build();
    }

    private static ExpressionTerm type(final String streamType) {
        return ProcessorFilterWrites.term("Type", streamType);
    }

    private static ExpressionOperator all(final ExpressionItem... items) {
        return ProcessorFilterWrites.allOf(List.of(items));
    }
}
