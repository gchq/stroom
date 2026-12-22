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

import stroom.ai.impl.tools.ToolCall;
import stroom.ai.impl.tools.ToolName;
import stroom.ai.impl.tools.cef.CefEvents;
import stroom.ai.impl.tools.documents.DocumentAccess;
import stroom.ai.impl.tools.documents.KeptMapping;
import stroom.ai.impl.tools.generation.XmlElement;
import stroom.ai.impl.tools.indexing.FieldPlan;
import stroom.ai.impl.tools.processing.ProcessorFilterAccess;
import stroom.ai.impl.tools.sample.SourceTypeScope;
import stroom.ai.impl.tools.streams.StreamReader;
import stroom.ai.impl.tools.time.ToolTimeZone;
import stroom.ai.impl.tools.validation.EventStreams;
import stroom.docref.DocRef;
import stroom.meta.shared.Meta;
import stroom.meta.shared.MetaRow;
import stroom.pipeline.shared.PipelineDoc;
import stroom.pipeline.shared.XsltDoc;
import stroom.processor.api.ProcessorFilterService;
import stroom.processor.shared.FetchProcessorRequest;
import stroom.processor.shared.ProcessorFilter;
import stroom.processor.shared.ProcessorFilterRow;
import stroom.processor.shared.ProcessorListRow;
import stroom.processor.shared.QueryData;
import stroom.query.api.ExpressionOperator;
import stroom.query.api.ExpressionOperator.Op;
import stroom.query.api.ExpressionTerm;
import stroom.query.api.ExpressionTerm.Condition;
import stroom.util.shared.ResultPage;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeSet;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.tuple;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;

/// review_coverage: whole-feed coverage of an events pipeline, and the pipelines that follow it.
class TestReviewCoverageTool {

    static final String EVENTS = """
            <Events xmlns="event-logging:3">
            <Event><EventSource><User><Id>carol</Id></User></EventSource><EventDetail><TypeId>View</TypeId>
             <View><Resource><Type>Secret</Type><Name>Payroll</Name></Resource></View></EventDetail></Event>
            </Events>""";
    // When the raw streams of the logged-records tests were created (from).
    private static final long LOGGED_T0 = 1_790_000_000_000L;

    private final DocumentAccess documentAccess = Mockito.mock(DocumentAccess.class);
    private final KeptMappings keptMappings = Mockito.mock(KeptMappings.class);
    private final CoverageReads reads = Mockito.mock(CoverageReads.class);
    private final ProcessorFilters processorFilters = Mockito.mock(ProcessorFilters.class);
    private final PipelineShapes pipelineShapes = Mockito.mock(PipelineShapes.class);
    private final IndexTemplateAgreements agreements = Mockito.mock(IndexTemplateAgreements.class);
    private final PipelineStepping stepping = Mockito.mock(PipelineStepping.class);
    private final EventStreams eventStreams = Mockito.mock(EventStreams.class);
    private final WriteGuard guard = Mockito.mock(WriteGuard.class);
    private final SourceTypeCoverage sourceTypes = Mockito.mock(SourceTypeCoverage.class);
    private final ReviewCoverageTool tool = new ReviewCoverageTool(documentAccess, keptMappings, reads,
            processorFilters, pipelineShapes, agreements, stepping, eventStreams, guard, sourceTypes);

    @BeforeEach
    void setUp() {
        Mockito.when(documentAccess.read(any(DocRef.class), Mockito.eq(PipelineDoc.class))).thenReturn(Optional.of(
                PipelineDoc.builder().uuid("ev").name("Acme-Events").build()));
        Mockito.when(keptMappings.keptXslt(anyString())).thenReturn(Optional.empty());
        Mockito.when(keptMappings.keptMapping(anyString())).thenReturn(Optional.empty());
        Mockito.when(reads.anyEvents(any())).thenReturn(List.of());
        Mockito.when(reads.logged(any(), any())).thenAnswer(inv -> new CoverageReads.LoggedRecords(List.of(),
                ((List<?>) inv.getArgument(1)).size()));
        Mockito.when(reads.sampledUnknown(any(), anyInt(), anyInt(), any())).thenReturn(
                new CoverageReads.SampledUnknown(Map.of(), Map.of(), new TreeSet<>()));
        Mockito.when(guard.tags(any())).thenReturn(Set.of());
        Mockito.when(processorFilters.followOnPipelines(anyString(), any())).thenReturn(List.of());
    }

    @Test
    void followOnPipelinesAreThoseWhoseFiltersReadItsEvents() {
        final ProcessorFilterAccess processorFilterAccess = Mockito.mock(ProcessorFilterAccess.class);
        Mockito.when(processorFilterAccess.canManageProcessors()).thenReturn(true);
        final DocumentAccess access = Mockito.mock(DocumentAccess.class);
        Mockito.when(access.canView(any())).thenReturn(true);
        final ProcessorFilterService service = Mockito.mock(ProcessorFilterService.class);
        final List<ProcessorListRow> rows = new ArrayList<>();
        rows.add(row(filter(1, "idx", "Acme-Index", false, ExpressionOperator.builder().op(Op.AND)
                .addOperator(ExpressionOperator.builder().op(Op.AND)
                        .addTerm(term("Feed", "ACME"))
                        .addTerm(term("Type", "Events"))
                        .build())
                .addTerm(ExpressionTerm.builder().field("Pipeline").condition(Condition.IS_DOC_REF)
                        .docRef(new DocRef(PipelineDoc.TYPE, "ev")).build()))));
        // Its Events feed, whatever its case.
        rows.add(row(filter(2, "cef", "Acme-CEF", false, ExpressionOperator.builder().op(Op.AND)
                .addTerm(term("Feed", "acme"))
                .addTerm(term("Type", "Events")))));
        // Reads the raw data, not the Events.
        rows.add(row(filter(3, "raw", null, false, ExpressionOperator.builder().op(Op.AND)
                .addTerm(term("Feed", "ACME"))
                .addTerm(term("Type", "Raw Events")))));
        rows.add(row(filter(4, "gone", null, true, ExpressionOperator.builder().op(Op.AND)
                .addTerm(term("Feed", "ACME"))
                .addTerm(term("Type", "Events")))));
        rows.add(row(filter(5, "ev", null, false, ExpressionOperator.builder().op(Op.AND)
                .addTerm(term("Feed", "ACME")))));
        Mockito.when(service.find(any(FetchProcessorRequest.class))).thenReturn(new ResultPage<>(rows));
        final ProcessorFilters filters = new ProcessorFilters(processorFilterAccess, () -> service, access,
                new PipelineFeeds(Mockito.mock(ProcessorFilterAccess.class), access,
                        Mockito.mock(StreamReader.class)));

        final List<Map<String, Object>> found = filters.followOnPipelines("ev", Set.of("ACME"));

        assertThat(found).extracting(f -> f.get("uuid"), f -> f.get("filters"))
                .containsExactly(tuple("idx", List.of(1)), tuple("cef", List.of(2)));
    }

    @Test
    void anIndexPlanListsTheEventPathsNoFieldTakes() {
        final FieldPlan plan = FieldPlan.fromJson(indexPlan("x", List.of(
                field("UserId", "keyword", "EventSource/User/Id"),
                field("Resource", "keyword", "EventDetail/*/Resource/Name"))));

        assertThat(ReviewCoverageTool.indexGaps(plan, CefEvents.eventsOf(EVENTS))).containsExactly(
                "EventDetail/TypeId (1 of 1 events)", "EventDetail/View/Resource/Type (1 of 1 events)");
    }

    @Test
    @SuppressWarnings("unchecked")
    void anElasticsearchFollowOnGetsTheAdminsDeleteBeforeReindexing() {
        // A reindex is handled carefully. The cluster's admin deletes what the old Events streams put in the index
        // before the affected streams are processed again, or those events are indexed twice.
        final Map<String, Object> plan = indexPlan("ecs-vault-v1", List.of(
                field("StreamId", "long", "@StreamId"),
                field("UserId", "keyword", "EventSource/User/Id")));
        Mockito.when(keptMappings.keptMapping("p-ix")).thenReturn(Optional.of(new KeptMapping.Kept("index", plan)));
        Mockito.when(pipelineShapes.shape("p-ix")).thenReturn(shape("indexing", "elasticsearch"));
        final Map<String, Object> destination = new LinkedHashMap<>();
        destination.put("index name", "ecs-vault-v1");
        destination.put("cluster", "prod-es");
        Mockito.when(agreements.elasticDestination("p-ix")).thenReturn(Optional.of(destination));
        final Map<String, Object> entry = Map.of("uuid", "p-ix", "name", "Vault - Indexing");
        final List<XmlElement> events = CefEvents.eventsOf(EVENTS);

        final Map<String, Object> few = tool.reviewFollowOn(entry, events, Map.of(), List.of(101L, 102L));
        final Map<String, Object> many = tool.reviewFollowOn(entry, events,
                Map.of("from", "2026-10-01T00:00:00Z", "to", "2026-10-02T00:00:00Z"), null);
        final Map<String, Object> none = tool.reviewFollowOn(entry, events, Map.of(), List.of());

        assertThat(few.get("kind")).isEqualTo("index");
        assertThat((List<Object>) few.get("not_indexed"))
                .contains((Object) "EventDetail/View/Resource/Type (1 of 1 events)");
        final Map<?, ?> es = (Map<?, ?>) few.get("elasticsearch");
        assertThat(es.get("index")).isEqualTo("ecs-vault-v1");
        assertThat(es.get("cluster")).isEqualTo("prod-es");
        assertThat((String) es.get("template")).contains("check_index_template");
        assertThat((String) es.get("admin")).contains(
                "POST ecs-vault-v1/_delete_by_query {\"query\": {\"terms\": {\"StreamId\": [101, 102]}}}");
        assertThat((String) ((Map<?, ?>) many.get("elasticsearch")).get("admin"))
                .contains("created from 2026-10-01T00:00:00Z to 2026-10-02T00:00:00Z");
        assertThat(((Map<?, ?>) none.get("elasticsearch")).get("admin"))
                .isEqualTo("No Events streams of the affected raw streams were indexed yet.");
    }

    @Test
    void aCefFollowOnIsGivenWhatItsPlanLacksAndWarnedOfResending() {
        Mockito.when(keptMappings.keptMapping("p-cef")).thenReturn(Optional.of(new KeptMapping.Kept("cef",
                Map.of("output", "text", "vendor", Map.of("value", "Acme"), "product", Map.of("value", "P"),
                        "version", Map.of("value", "1"), "signature", Map.of("source", "EventDetail/TypeId"),
                        "name", Map.of("value", "n"),
                        "common", List.of(Map.of("path", "EventSource/User/Id", "key", "suser"))))));
        Mockito.when(pipelineShapes.shape("p-cef")).thenReturn(shape("forwarding", "text"));

        final Map<String, Object> reviewed = tool.reviewFollowOn(Map.of("uuid", "p-cef"),
                CefEvents.eventsOf(EVENTS), Map.of(), List.of());

        assertThat(reviewed.get("kind")).isEqualTo("cef");
        assertThat((List<?>) reviewed.get("changes")).isNotEmpty();
        assertThat((String) reviewed.get("to_do")).startsWith("draft_cef_mapping uuid=<its XSLT>");
        assertThat((String) reviewed.get("reprocessing")).contains("a second time");
    }

    @Test
    void aFollowOnWithNoPlanIsSteppedByHand() {
        Mockito.when(pipelineShapes.shape("p-x")).thenReturn(shape("forwarding", "kafka"));

        final Map<String, Object> reviewed = tool.reviewFollowOn(Map.of("uuid", "p-x"), List.of(), Map.of(),
                List.of());

        assertThat(reviewed.get("kind")).isEqualTo("hand-written");
        assertThat((String) reviewed.get("to_do")).startsWith("Its XSLT keeps no plan");
    }

    @Test
    void aPipelineThatHasProcessedNothingIsRefused() {
        Mockito.when(reads.errorBatch(any(), anyLong(), anyInt())).thenReturn(new CoverageReads.ErrorBatch(
                List.of(), null));

        final String said = text(ShownFirst.execute(tool, call("{\"pipeline_uuid\": \"ev\"}"),
                new SteppingWorld().context()));

        assertThat(said).contains("Pipeline 'Acme-Events' has processed nothing yet");
    }

    @Test
    void anEventTypeKeptFromTheDocumentationIsSaidWithItsRecordsSincePromotion() {
        Mockito.when(reads.errorBatch(any(), anyLong(), anyInt())).thenReturn(new CoverageReads.ErrorBatch(
                List.of(new CoverageReads.ErrorStream(10, 3L, 1_790_000_000_000L, Map.of())), null));
        Mockito.when(documentAccess.read(any(DocRef.class), Mockito.eq(PipelineDoc.class))).thenReturn(Optional.of(
                PipelineDoc.builder().uuid("ev").name("Acme-Events").updateTimeMs(1_790_000_000_000L).build()));
        final CatalogueNotes notes = Mockito.mock(CatalogueNotes.class);
        Mockito.when(notes.notesReadBeside(any())).thenReturn(keptFromTheDocumentation("Clear-AuditLog",
                "Delete-Backup"));
        tool.setCatalogueNotes(() -> notes);
        Mockito.when(reads.typesSeen(any(), Mockito.eq(1_790_000_000_000L), any(), Mockito.eq(
                ReviewCoverageTool.KEPT_UNSEEN_STREAMS))).thenReturn(new CoverageReads.TypesSeen(Map.of(
                "Clear-AuditLog", new CoverageReads.Seen(3, 1_790_000_100_000L)), 4, true));

        final Map<String, Object> result = tool.review(new SteppingWorld().context(), new ReviewCoverageTool.Request(
                "ev", null, 500, List.of(), false, null, List.of()));

        final Map<?, ?> kept = (Map<?, ?>) result.get("kept_unseen");
        assertThat(kept.get("types")).isEqualTo(Map.of(
                "Clear-AuditLog", "first seen 2026-09-21T14:15:00Z, 3 record(s)",
                "Delete-Backup", "none yet"));
        assertThat((String) kept.get("read")).isEqualTo("4 Events stream(s) created since 2026-09-21T14:13:20Z, "
                                                        + "when the pipeline was promoted (last changed), all of "
                                                        + "them");
    }

    @Test
    void aPartialReadingSaysATypeNoneYetMayHaveRecordsInOlderStreams() {
        final Map<String, Object> said = ReviewCoverageTool.keptUnseenSaid(List.of("Clear-AuditLog"),
                new CoverageReads.TypesSeen(Map.of(), 200, false), null, ToolTimeZone.UTC);

        assertThat(said.get("types")).isEqualTo(Map.of("Clear-AuditLog", "none yet"));
        assertThat((String) said.get("read")).isEqualTo("200 Events stream(s) created since the pipeline was "
                                                        + "promoted, the newest 200 of more: a type said as none "
                                                        + "yet may have records in older ones");
    }

    @Test
    void aPipelineWithNoTypeKeptFromTheDocumentationSaysNothingOfThem() {
        Mockito.when(reads.errorBatch(any(), anyLong(), anyInt())).thenReturn(new CoverageReads.ErrorBatch(
                List.of(new CoverageReads.ErrorStream(10, 3L, 1_790_000_000_000L, Map.of())), null));
        final CatalogueNotes notes = Mockito.mock(CatalogueNotes.class);
        Mockito.when(notes.notesReadBeside(any())).thenReturn(Map.of());
        tool.setCatalogueNotes(() -> notes);

        final Map<String, Object> result = tool.review(new SteppingWorld().context(), new ReviewCoverageTool.Request(
                "ev", null, 500, List.of(), false, null, List.of()));

        assertThat(result).doesNotContainKey("kept_unseen");
        Mockito.verify(reads, Mockito.never()).typesSeen(any(), anyLong(), any(), anyInt());
    }

    @Test
    void missedRecordsAreGroupedByKindWithTheAffectedStreamsAndWhatToDo() {
        Mockito.when(reads.errorBatch(any(), anyLong(), anyInt())).thenReturn(new CoverageReads.ErrorBatch(
                List.of(new CoverageReads.ErrorStream(10, 3L, 1_790_000_000_000L, Map.of()),
                        new CoverageReads.ErrorStream(11, 4L, 1_790_000_100_000L, Map.of())), null));
        Mockito.doReturn(new CoverageReads.LoggedRecords(List.of(
                new CoverageReads.Logged(3, 1_790_000_000_000L, 1, null, Map.of("action", "view")),
                new CoverageReads.Logged(4, 1_790_000_100_000L, 0, null, Map.of("action", "view")),
                new CoverageReads.Logged(4, 1_790_000_100_000L, 5, "other", Map.of("action", "export"))), 2))
                .when(reads).logged(any(), any());
        // Its XSLT logs Unknown records: none are sampled.
        Mockito.when(keptMappings.keptXslt("ev")).thenReturn(Optional.of(new KeptMappings.KeptXslt(
                new KeptMapping.Kept("index", Map.of()), "translationFilter",
                XsltDoc.builder().uuid("x").name("X").data("Kept as Unknown by rule").build())));

        final Map<String, Object> result = tool.review(new SteppingWorld().context(), new ReviewCoverageTool.Request(
                "ev", null, 500, List.of(), false, null, List.of()));

        final List<?> missed = (List<?>) result.get("missed");
        assertThat(missed).hasSize(2);
        final Map<?, ?> first = (Map<?, ?>) missed.getFirst();
        assertThat(first.get("found_as")).isEqualTo("no rule matched");
        assertThat(first.get("records")).isEqualTo(2);
        assertThat(first.get("raw_streams")).isEqualTo(List.of(3L, 4L));
        assertThat(((Map<?, ?>) missed.get(1)).get("found_as")).isEqualTo("kept as Unknown by rule 'other'");
        final Map<?, ?> affected = (Map<?, ?>) result.get("affected_raw_streams");
        assertThat(affected.get("count")).isEqualTo(2);
        assertThat(affected.get("from")).isEqualTo("2026-09-21T14:13:20Z");
        assertThat(result.get("affected_raw_stream_ids")).isEqualTo(List.of(3L, 4L));
        // The kept-Unknown kind is logged once a stream: its streams counted, not its records.
        assertThat(((Map<?, ?>) missed.get(1)).get("streams")).isEqualTo(1);
        assertThat((String) result.get("tell_user")).startsWith("Found untranslated events: 2 record(s) of 1 "
                                                                + "kind(s) the sample didn't have, and 1 kind(s) "
                                                                + "kept as Unknown");
        // In production: a working copy first, and reprocessing is the user's.
        final List<?> next = (List<?>) result.get("next");
        assertThat((String) next.get(1)).contains("copy_pipeline into a build first, a new version");
        assertThat((String) next.get(3)).startsWith("Processing the affected raw streams again is the user's");
        assertThat(((Map<?, ?>) result.get("progress")).get("done")).isEqualTo(true);
    }

    @Test
    void errorStreamsWrittenBeforeThePipelinesCodeLastChangedAreLeftOutAndSaid() {
        // Error streams the older code wrote (their raw streams not processed again since) must not be read as current
        // misses, or a kind the new code translates is still reported missed.
        Mockito.when(reads.errorBatch(any(), anyLong(), anyInt())).thenReturn(new CoverageReads.ErrorBatch(
                List.of(new CoverageReads.ErrorStream(10, 3L, 1_000L, Map.of()),
                        new CoverageReads.ErrorStream(11, 4L, 3_000L, Map.of())), null));
        final Map<Long, CoverageReads.Logged> loggedIn = Map.of(
                10L, new CoverageReads.Logged(3, 900L, 1, null, Map.of("action", "export")),
                11L, new CoverageReads.Logged(4, 2_900L, 1, null, Map.of("action", "view")));
        Mockito.doAnswer(inv -> {
            final List<CoverageReads.ErrorStream> read = inv.getArgument(1);
            return new CoverageReads.LoggedRecords(read.stream().map(error -> loggedIn.get(error.id())).toList(),
                    read.size());
        }).when(reads).logged(any(), any());
        final EventsFreshness freshness = Mockito.mock(EventsFreshness.class);
        Mockito.when(freshness.codeChange("ev")).thenReturn(new EventsFreshness.CodeChange(2_000L, "XSLT saved"));
        tool.setFreshness(() -> freshness);

        final Map<String, Object> result = tool.review(new SteppingWorld().context(), new ReviewCoverageTool.Request(
                "ev", null, 500, List.of(), false, null, List.of()));

        assertThat((List<?>) result.get("missed")).as("%s", result).singleElement()
                .satisfies(group -> assertThat(String.valueOf(((Map<?, ?>) group).get("kind"))).contains("view"));
        assertThat(result.get("affected_raw_stream_ids")).isEqualTo(List.of(4L));
        assertThat(String.valueOf(result.get("old_error_streams"))).contains("1 Error stream(s)",
                "written before the pipeline's code last changed", "raw stream(s) [3]");
    }

    @Test
    void whenEveryErrorStreamIsOfTheOlderCodeNothingIsMissedAndTheyAreSaid() {
        Mockito.when(reads.errorBatch(any(), anyLong(), anyInt())).thenReturn(new CoverageReads.ErrorBatch(
                List.of(new CoverageReads.ErrorStream(10, 3L, 1_000L, Map.of())), null));
        Mockito.doAnswer(inv -> new CoverageReads.LoggedRecords(((List<?>) inv.getArgument(1)).isEmpty()
                ? List.of()
                : List.of(new CoverageReads.Logged(3, 900L, 1, null, Map.of("action", "export"))),
                ((List<?>) inv.getArgument(1)).size())).when(reads).logged(any(), any());
        final EventsFreshness freshness = Mockito.mock(EventsFreshness.class);
        Mockito.when(freshness.codeChange("ev")).thenReturn(new EventsFreshness.CodeChange(2_000L, null));
        tool.setFreshness(() -> freshness);

        final Map<String, Object> result = tool.review(new SteppingWorld().context(), new ReviewCoverageTool.Request(
                "ev", null, 500, List.of(), false, null, List.of()));

        assertThat((List<?>) result.get("missed")).isEmpty();
        assertThat(String.valueOf(result.get("old_error_streams"))).startsWith("1 Error stream(s) written before "
                                                                               + "the pipeline's code last changed "
                                                                               + "(1970-01-01T00:00:02Z) left out");
    }

    @Test
    void anAggregatedFeedsKindsOutsideTheBuildsScopeArePassedOverNotMissed() {
        Mockito.when(reads.errorBatch(any(), anyLong(), anyInt())).thenReturn(new CoverageReads.ErrorBatch(
                List.of(new CoverageReads.ErrorStream(10, 3L, 1_790_000_000_000L, Map.of()),
                        new CoverageReads.ErrorStream(11, 4L, 1_790_000_100_000L, Map.of())), null));
        Mockito.doReturn(new CoverageReads.LoggedRecords(List.of(
                new CoverageReads.Logged(3, 1_790_000_000_000L, 1, null, Map.of("action", "login")),
                new CoverageReads.Logged(4, 1_790_000_100_000L, 0, null, Map.of("action", "query")),
                new CoverageReads.Logged(4, 1_790_000_100_000L, 2, null, Map.of("action", "query"))), 2))
                .when(reads).logged(any(), any());
        final SourceTypeScope scope = new SourceTypeScope("b", "sourcetype", List.of(), List.of("Security"));
        Mockito.when(sourceTypes.judge(any(), any(), any(), any(), any(), any())).thenAnswer(inv -> {
            final List<Map<String, Object>> groups = inv.getArgument(3);
            final List<Map<String, Object>> missed = groups.stream()
                    .filter(group -> String.valueOf(group.get("kind")).contains("login"))
                    .toList();
            final List<Map<String, Object>> passed = groups.stream().filter(group -> !missed.contains(group))
                    .toList();
            return Optional.of(new SourceTypeCoverage.Judged(missed, passed, List.of(), scope, null, Map.of("field",
                    "sourcetype",
                    "scope", Map.of("share_percent", 12.5), "passed_over", Map.of("Database", 2))));
        });

        final Map<String, Object> result = tool.review(new SteppingWorld().context(), new ReviewCoverageTool.Request(
                "ev", null, 500, List.of(), false, null, List.of()));

        assertThat((List<?>) result.get("missed")).as("%s", result).hasSize(1);
        assertThat((List<?>) result.get("passed_over")).hasSize(1);
        // Only the raw streams of the kinds missed within the scope need processing again.
        assertThat(result.get("affected_raw_stream_ids")).isEqualTo(List.of(3L));
        assertThat((String) result.get("tell_user")).startsWith("Judged within build 'b''s scope, Security (about "
                                                                + "12.5% of the feed's records the survey read). "
                                                                + "Found untranslated events: 1 record(s)")
                .contains("1 kind(s) of source types outside the scope [Database] were passed over, not missed");
        assertThat((Map<String, Object>) result.get("source_types")).containsEntry("field", "sourcetype");
    }

    @Test
    void kindsKeptAsUnknownAsTheUserAgreedNeedNoRule() {
        // The agent must not be told agreed Unknown kinds need rules.
        Mockito.when(reads.errorBatch(any(), anyLong(), anyInt())).thenReturn(new CoverageReads.ErrorBatch(
                List.of(new CoverageReads.ErrorStream(11, 4L, 1_790_000_100_000L, Map.of())), null));
        Mockito.doReturn(new CoverageReads.LoggedRecords(List.of(
                new CoverageReads.Logged(4, 1_790_000_100_000L, 5, "other", Map.of("action", "export"))), 1))
                .when(reads).logged(any(), any());
        loggingXslt();

        final Map<String, Object> result = tool.review(new SteppingWorld().context(), new ReviewCoverageTool.Request(
                "ev", null, 500, List.of(), false, null, List.of()));

        assertThat((String) result.get("tell_user")).contains("1 kind(s) kept as Unknown")
                .endsWith("The kinds kept as Unknown were agreed with the user: they need no rule.")
                .doesNotContain("needs a rule");
        assertThat((List<?>) result.get("next")).singleElement().asString()
                .startsWith("Show the user the kinds kept as Unknown");
        assertThat(result).doesNotContainKey("counts_capped");
    }

    @Test
    @SuppressWarnings("unchecked")
    void recordsTheCatchAllCaughtAreGroupedByShapeAndProposedForTheCatalogue() {
        Mockito.when(reads.errorBatch(any(), anyLong(), anyInt())).thenReturn(new CoverageReads.ErrorBatch(
                List.of(new CoverageReads.ErrorStream(11, 4L, 1_790_000_100_000L, Map.of()),
                        new CoverageReads.ErrorStream(12, 5L, 1_790_000_200_000L, Map.of())), null));
        // Two views (one a stream) and an export, caught by the catch-all; a rule's own Unknown kept apart.
        Mockito.doReturn(new CoverageReads.LoggedRecords(List.of(
                new CoverageReads.Logged(4, 1_790_000_100_000L, 11, "uncatalogued", Map.of("action", "view",
                        "resource", "Payroll"), true),
                new CoverageReads.Logged(5, 1_790_000_200_000L, 31, "uncatalogued", Map.of("action", "view",
                        "resource", "Firewall"), true),
                new CoverageReads.Logged(5, 1_790_000_200_000L, 32, "uncatalogued", Map.of("action", "export"),
                        true),
                new CoverageReads.Logged(5, 1_790_000_200_000L, 33, "status", Map.of("action", "status"))), 2))
                .when(reads).logged(any(), any());
        loggingXslt();
        Mockito.when(guard.buildOf(any())).thenReturn(Optional.of("acme-v1"));
        Mockito.when(guard.tags(any())).thenReturn(Set.of(WriteGuard.MANAGED));

        final Map<String, Object> result = tool.review(new SteppingWorld().context(), new ReviewCoverageTool.Request(
                "ev", null, 500, List.of(), false, null, List.of()));

        final Map<String, Object> uncatalogued = (Map<String, Object>) result.get("uncatalogued");
        final List<Map<String, Object>> shapes = (List<Map<String, Object>>) uncatalogued.get("shapes");
        assertThat(shapes).extracting(shape -> shape.get("logged_by")).containsExactly(List.of("uncatalogued"),
                List.of("uncatalogued"));
        assertThat(shapes.getFirst().get("values")).isEqualTo(List.of(Map.of("action", "view", "resource",
                "Payroll"), Map.of("action", "view", "resource", "Firewall")));
        assertThat(shapes.getFirst().get("raw_streams")).isEqualTo(List.of(4L, 5L));
        assertThat((List<?>) shapes.getFirst().get("examples")).hasSize(2);
        assertThat(shapes.get(1).get("values")).isEqualTo(List.of(Map.of("action", "export")));
        assertThat((String) uncatalogued.get("note")).contains("uncatalogued records", "event type");

        // next: the catalogue, its event types for these records proposed with op: add, then confirmed.
        final Map<String, Object> next = (Map<String, Object>) result.get("next");
        assertThat(next).containsEntry("step", "catalogue");
        final Map<String, Object> call = (Map<String, Object>) next.get("call");
        assertThat(call).containsEntry("tool", "catalogue_event_types");
        assertThat((Map<String, Object>) call.get("arguments")).containsEntry("build", "acme-v1")
                .containsEntry("stream_ids", List.of(4L, 5L));
        assertThat((String) next.get("do")).contains("op: add", "uncatalogued.shapes", "confirm: true")
                .doesNotContain("kind");
        assertThat((List<?>) next.get("then")).isNotEmpty();
        assertThat((String) result.get("tell_user")).contains("2 shape(s) of uncatalogued records the catch-all "
                                                              + "took")
                .doesNotContain("classify_kinds");
    }

    @Test
    void countsCutShortByStroomsLimitOfLogLinesAreSaid() {
        Mockito.when(reads.errorBatch(any(), anyLong(), anyInt())).thenReturn(new CoverageReads.ErrorBatch(
                List.of(new CoverageReads.ErrorStream(11, 4L, 1_790_000_100_000L, Map.of())), null));
        Mockito.doReturn(new CoverageReads.LoggedRecords(List.of(
                new CoverageReads.Logged(4, 1_790_000_100_000L, 5, null, Map.of("action", "export"))), 1,
                List.of(4L))).when(reads).logged(any(), any());
        loggingXslt();

        final Map<String, Object> result = tool.review(new SteppingWorld().context(), new ReviewCoverageTool.Request(
                "ev", null, 500, List.of(), false, null, List.of()));

        assertThat((String) result.get("tell_user")).contains("The mapping needs a rule for each kind not kept as "
                                                              + "Unknown;")
                .endsWith("Counts are short for 1 raw stream(s): their Error streams reached Stroom's limit of "
                          + "1000 log lines (see counts_capped).");
        final Map<?, ?> capped = (Map<?, ?>) result.get("counts_capped");
        assertThat(capped.get("raw_streams")).isEqualTo(List.of(4L));
    }

    @Test
    void examplesAreReadWithThePipelinesOwnDataSplitter() {
        // Examples read with an inferred spec must not come from a different split.
        Mockito.when(reads.errorBatch(any(), anyLong(), anyInt())).thenReturn(new CoverageReads.ErrorBatch(
                List.of(new CoverageReads.ErrorStream(11, 4L, 1_790_000_100_000L, Map.of())), null));
        Mockito.doReturn(new CoverageReads.LoggedRecords(List.of(
                new CoverageReads.Logged(4, 1_790_000_100_000L, 5, null, Map.of("action", "export"))), 1))
                .when(reads).logged(any(), any());
        Mockito.when(keptMappings.keptXslt("ev")).thenReturn(Optional.of(new KeptMappings.KeptXslt(
                new KeptMapping.Kept(XsltSaves.TRANSLATION, Map.of("mapping", TranslationWorld.mapping())),
                "translationFilter", XsltDoc.builder().uuid("x").name("X").data("Kept as Unknown by rule").build())));
        Mockito.when(keptMappings.dataSplitter("ev")).thenReturn(Optional.of("<dataSplitter/>"));
        Mockito.when(reads.example(any(), any(), anyLong(), anyInt())).thenReturn("action=export");

        tool.review(new SteppingWorld().context(), new ReviewCoverageTool.Request("ev", null, 500, List.of(), false,
                null, List.of()));

        Mockito.verify(reads).example(any(), Mockito.eq("<dataSplitter/>"), Mockito.eq(4L), Mockito.eq(4));
    }

    @Test
    void aBatchCutShortCarriesOnFromTheLastErrorStreamRead() {
        Mockito.when(reads.errorBatch(any(), anyLong(), anyInt())).thenReturn(new CoverageReads.ErrorBatch(
                List.of(new CoverageReads.ErrorStream(10, 3L, null, Map.of()),
                        new CoverageReads.ErrorStream(11, 4L, null, Map.of())), null));
        // The call's time ran out after the first.
        Mockito.doReturn(new CoverageReads.LoggedRecords(List.of(), 1)).when(reads).logged(any(), any());

        final Map<String, Object> result = tool.review(new SteppingWorld().context(), new ReviewCoverageTool.Request(
                "ev", null, 500, List.of(), false, null, List.of()));

        final Map<?, ?> progress = (Map<?, ?>) result.get("progress");
        assertThat(progress.get("error_streams_read")).isEqualTo(1);
        assertThat(progress.get("continue_from")).isEqualTo(10L);
        assertThat(progress.get("done")).isEqualTo(false);
        assertThat((String) result.get("tell_user")).startsWith("No untranslated events (in the 1 Error streams "
                                                                + "this call read; there are more)");
    }

    // With wide records, the catch-all's caught groups and the Unknown events sampled from the same records would
    // otherwise be reported twice (32 entries, the sampled ones split by optional fields).
    @Test
    void unknownEventsAreNotSampledWhenTheCatchAllThatKeepsThemLogsWhatItCatches() {
        keptCatchAll("<xsl:message>Caught by rule 'other': record 1</xsl:message>");

        reviewOfEv();

        Mockito.verify(reads, Mockito.never()).sampledUnknown(any(), anyInt(), anyInt(), any());
    }

    @Test
    void unknownEventsAreSampledByTheKindFieldsTheRulesTestWhenNothingLogsThem() {
        keptCatchAll("<xsl:stylesheet/>");

        reviewOfEv();

        Mockito.verify(reads).sampledUnknown(any(), anyInt(), anyInt(), Mockito.eq(List.of("action")));
    }

    // The pipeline's XSLT from the mapping whose last rule is a catch-all keeping the rest as Unknown; one Error
    // stream read, logging nothing.
    @SuppressWarnings("unchecked")
    private void keptCatchAll(final String xslt) {
        final Map<String, Object> mapping = new LinkedHashMap<>(TranslationWorld.mapping());
        final List<Map<String, Object>> events = new ArrayList<>((List<Map<String, Object>>) mapping.get("events"));
        final Map<String, Object> other = new LinkedHashMap<>(events.getLast());
        other.put("catch_all", true);
        other.put("allow_unknown", "kept as Unknown");
        events.set(events.size() - 1, other);
        mapping.put("events", events);
        Mockito.when(keptMappings.keptXslt("ev")).thenReturn(Optional.of(new KeptMappings.KeptXslt(
                new KeptMapping.Kept(XsltSaves.TRANSLATION, Map.of("mapping", mapping)),
                "translationFilter", XsltDoc.builder().uuid("x").name("X").data(xslt).build())));
        Mockito.when(reads.errorBatch(any(), anyLong(), anyInt())).thenReturn(new CoverageReads.ErrorBatch(
                List.of(new CoverageReads.ErrorStream(11, 4L, 1_790_000_100_000L, Map.of())), null));
        Mockito.doReturn(new CoverageReads.LoggedRecords(List.of(), 1)).when(reads).logged(any(), any());
    }

    @Test
    void maxStreamsOutOfRangeIsRefused() {
        final String said = text(ShownFirst.execute(tool, call("{\"pipeline_uuid\": \"ev\", \"max_streams\": 9000}"),
                new SteppingWorld().context()));

        assertThat(said).contains("max_streams must be a whole number from 1 to 5000");
    }

    // The pipeline's XSLT logs its Unknown records: none are sampled.
    // One missed kind in 60 raw streams, and a kind of another source type (passed over) in one more. With the
    // judgement, the streams to process again must not be read from the kind's raw_streams list, which keeps 50.
    @Test
    void theAffectedRawStreamsOfAJudgedFeedAreEveryStreamOfTheKindsMissed() {
        loggedLogins(60);
        judgedLoginMissed();

        final Map<String, Object> result = reviewOfEv();

        final Map<?, ?> affected = (Map<?, ?>) result.get("affected_raw_streams");
        assertThat(affected.get("count")).as("affected raw streams of the missed kind").isEqualTo(60);
        assertThat((List<?>) result.get("affected_raw_stream_ids")).hasSize(60);
    }

    // The passed-over stream created before every missed one must not give the affected streams' time range its start.
    @Test
    void theAffectedRawStreamsTimeRangeIsTheirOwn() {
        loggedLogins(3);
        judgedLoginMissed();

        final Map<String, Object> result = reviewOfEv();

        final Map<?, ?> affected = (Map<?, ?>) result.get("affected_raw_streams");
        assertThat(affected.get("count")).isEqualTo(3);
        assertThat(affected.get("first_id")).isEqualTo(1L);
        // Raw stream 1 was created at LOGGED_T0 + 1 day; the passed-over raw stream 900 at LOGGED_T0.
        assertThat(affected.get("from")).as("from, of the affected streams").isEqualTo("2026-09-22T14:13:20Z");
    }

    // Raw streams 1..n each log one login record (the missed kind); raw stream 900, created first, one query.
    private void loggedLogins(final int n) {
        final List<CoverageReads.ErrorStream> errors = new ArrayList<>();
        final List<CoverageReads.Logged> records = new ArrayList<>();
        errors.add(new CoverageReads.ErrorStream(2_000, 900L, LOGGED_T0, Map.of()));
        records.add(new CoverageReads.Logged(900, LOGGED_T0, 1, null, Map.of("action", "query")));
        for (int i = 1; i <= n; i++) {
            final long created = LOGGED_T0 + 86_400_000L + i;
            errors.add(new CoverageReads.ErrorStream(1_000 + i, (long) i, created, Map.of()));
            records.add(new CoverageReads.Logged(i, created, 1, null, Map.of("action", "login")));
        }
        Mockito.when(reads.errorBatch(any(), anyLong(), anyInt())).thenReturn(new CoverageReads.ErrorBatch(errors,
                null));
        Mockito.doReturn(new CoverageReads.LoggedRecords(records, errors.size())).when(reads).logged(any(), any());
    }

    // The login kind judged missed; every other kind passed over (another source type).
    private void judgedLoginMissed() {
        final SourceTypeScope scope = new SourceTypeScope("b", "sourcetype", List.of(), List.of("Security"));
        Mockito.when(sourceTypes.judge(any(), any(), any(), any(), any(), any())).thenAnswer(inv -> {
            final List<Map<String, Object>> groups = inv.getArgument(3);
            final List<Map<String, Object>> missed = groups.stream()
                    .filter(group -> String.valueOf(group.get("kind")).contains("login"))
                    .toList();
            final List<Map<String, Object>> passed = groups.stream().filter(group -> !missed.contains(group))
                    .toList();
            return Optional.of(new SourceTypeCoverage.Judged(missed, passed, List.of(), scope, null,
                    Map.of("field", "sourcetype", "scope", Map.of("share_percent", 50.0), "passed_over",
                            Map.of("Database", 1))));
        });
    }

    private Map<String, Object> reviewOfEv() {
        return tool.review(new SteppingWorld().context(), new ReviewCoverageTool.Request("ev", null, 500, List.of(),
                false, null, List.of()));
    }

    private void loggingXslt() {
        Mockito.when(keptMappings.keptXslt("ev")).thenReturn(Optional.of(new KeptMappings.KeptXslt(
                new KeptMapping.Kept("index", Map.of()), "translationFilter",
                XsltDoc.builder().uuid("x").name("X").data("Kept as Unknown by rule").build())));
    }

    static Map<String, Object> indexPlan(final String index, final List<Map<String, Object>> fields) {
        final Map<String, Object> plan = new LinkedHashMap<>();
        plan.put("backend", "elasticsearch");
        plan.put("index_name", index);
        plan.put("time_field", "@timestamp");
        plan.put("fields", fields);
        return plan;
    }

    static Map<String, Object> field(final String name, final String type, final String source) {
        return Map.of("name", name, "type", type, "source", source);
    }

    private static PipelineShapes.Shape shape(final String stage, final String backend) {
        return new PipelineShapes.Shape(stage, backend, List.of(), null, List.of(), List.of(), List.of(), Map.of());
    }

    private static ProcessorListRow row(final ProcessorFilter filter) {
        return new ProcessorFilterRow(filter);
    }

    private static ProcessorFilter filter(final int id,
                                          final String pipelineUuid,
                                          final String pipelineName,
                                          final boolean deleted,
                                          final ExpressionOperator.Builder expression) {
        return ProcessorFilter.builder()
                .id(id)
                .pipelineUuid(pipelineUuid)
                .pipelineName(pipelineName)
                .deleted(deleted)
                .queryData(QueryData.builder().expression(expression.build()).build())
                .build();
    }

    private static ExpressionTerm term(final String field, final String value) {
        return ExpressionTerm.builder().field(field).condition(Condition.EQUALS).value(value).build();
    }

    static ToolCall call(final String arguments) {
        return new ToolCall("1", ToolName.REVIEW_COVERAGE.id(), arguments);
    }

    static String text(final stroom.ai.impl.tools.ToolResult result) {
        return result.text();
    }

    static MetaRow events(final long id, final String feed) {
        return new MetaRow(Meta.builder().id(id).feedName(feed).build(), null, Map.of());
    }

    // Source notes whose catalogue holds the event types, from the vendor documentation, kept with no record seen.
    private static Map<String, Object> keptFromTheDocumentation(final String... typeIds) {
        final List<Map<String, Object>> types = new ArrayList<>();
        final Map<String, Object> decisions = new LinkedHashMap<>();
        for (final String typeId : typeIds) {
            final Map<String, Object> type = new LinkedHashMap<>();
            type.put("type_id", typeId);
            type.put("title", typeId);
            type.put("description", "A documented event.");
            type.put("event_detail", "Delete");
            type.put("basis", "documentation");
            type.put("recognised_by", List.of(Map.of("when", List.of(Map.of("field", "EventID", "equals",
                    typeId)), "names", List.of())));
            types.add(type);
            decisions.put(typeId, DocumentedTypes.KEEP);
        }
        final Map<String, Object> notes = new LinkedHashMap<>();
        notes.put("event_types", types);
        notes.put(RecordSourceNotesTool.CONFIRMING, Map.of(DocumentedTypes.KEY, Map.of(DocumentedTypes.DECISIONS,
                decisions)));
        return notes;
    }
}
