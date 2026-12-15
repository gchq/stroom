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

import stroom.ai.impl.tools.ToolCallContext;
import stroom.ai.impl.tools.ToolCaller;
import stroom.ai.impl.tools.ToolSession;
import stroom.ai.impl.tools.UserQuestions;
import stroom.ai.impl.tools.catalogue.Catalogue;
import stroom.ai.impl.tools.documents.DocumentAccess;
import stroom.ai.impl.tools.processing.MergedPipeline;
import stroom.ai.impl.tools.sample.SourceTypeRows;
import stroom.ai.impl.tools.sample.SourceTypeScope;
import stroom.ai.impl.tools.sample.SurveyDoc;
import stroom.docref.DocRef;
import stroom.documentation.shared.DocumentationDoc;
import stroom.pipeline.shared.PipelineDoc;
import stroom.pipeline.shared.XsltDoc;
import stroom.pipeline.shared.stepping.StepLocation;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.mockito.Mockito;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;

/// The records the documentation is written from: those the build's survey chooses (up to three of each shape), or the
/// streams' first records without one, kept for the session while nothing they depend on changes. Seen in chat 173:
/// a stream of 10,000 records documented from its first 200, and the same 200 stepped again in each of some 20 rounds
/// of field descriptions.
class TestSteppedSamples {

    private static final DocRef XSLT = new DocRef(XsltDoc.TYPE, "x1");
    private static final String BUILD = "acme-v1";

    private final PipelineStepping stepping = Mockito.mock(PipelineStepping.class);
    private final WriteGuard guard = Mockito.mock(WriteGuard.class);
    private final DocumentAccess documentAccess = Mockito.mock(DocumentAccess.class);
    private final SteppedSamples samples = new SteppedSamples(stepping, guard, () -> documentAccess, () -> 0L);
    private final SteppedPipeline pipeline = Mockito.mock(SteppedPipeline.class);
    private final AtomicReference<String> xsltVersion = new AtomicReference<>("v1");
    private final ToolCallContext context = BuildToolCalls.context();

    @BeforeEach
    void setUp() {
        final MergedPipeline merged = Mockito.mock(MergedPipeline.class);
        Mockito.when(merged.templateChain()).thenReturn(List.of());
        Mockito.when(merged.properties()).thenReturn(Map.of(new MergedPipeline.ElementProperty("translation",
                "xslt"), Map.of("type", XsltDoc.TYPE, "uuid", "x1", "name", "X")));
        Mockito.when(pipeline.merged()).thenReturn(merged);
        Mockito.when(pipeline.ref()).thenReturn(new DocRef(PipelineDoc.TYPE, "p1"));
        Mockito.when(pipeline.name()).thenReturn("ACME-Events");
        Mockito.when(documentAccess.read(new DocRef(PipelineDoc.TYPE, "p1"))).thenReturn(Optional.of(
                PipelineDoc.builder().uuid("p1").version("p-v1").build()));
        Mockito.when(documentAccess.read(XSLT)).thenAnswer(read -> Optional.of(XsltDoc.builder().uuid("x1")
                .version(xsltVersion.get()).build()));
        Mockito.when(guard.folderContents(BUILD)).thenReturn(List.of());
        Mockito.when(stepping.outputs(any(), any(), any(), anyString(), any(), anyInt()))
                .thenReturn(outputs(false, "7:0", "7:1"));
    }

    @Test
    void theSameRecordsAreSteppedOnceASessionWhileNothingChanges() {
        samples.stepped(context, pipeline, List.of(7L), "translation", null, 200, BUILD);
        samples.stepped(context, pipeline, List.of(7L), "translation", null, 200, BUILD);
        Mockito.verify(stepping, Mockito.times(1)).outputs(any(), any(), any(), anyString(), any(), anyInt());

        // The XSLT saved again: stepped afresh.
        xsltVersion.set("v2");
        samples.stepped(context, pipeline, List.of(7L), "translation", null, 200, BUILD);
        Mockito.verify(stepping, Mockito.times(2)).outputs(any(), any(), any(), anyString(), any(), anyInt());

        // Other code stepped in an element's place: stepped afresh too.
        samples.stepped(context, pipeline, List.of(7L), "translation", Map.of("translation", "<xsl/>"), 200, BUILD);
        Mockito.verify(stepping, Mockito.times(3)).outputs(any(), any(), any(), anyString(), any(), anyInt());
    }

    @Test
    void steppingsPastTheLimitDropTheLeastRecentlyUsedAcrossSessions() {
        // Decided by the user (2026-12-07): at most SteppedSamples.MOST_BYTES of stepped records kept in all.
        final long one = SteppedSamples.bytesOf(outputs(false, "7:0", "7:1"));
        final SteppedSamples small = new SteppedSamples(stepping, guard, () -> documentAccess, () -> 0L,
                one * 2 + one / 2);
        final ToolCallContext a = context("session-a");
        final ToolCallContext b = context("session-b");

        small.stepped(a, pipeline, List.of(7L), "translation", null, 200, BUILD);
        small.stepped(b, pipeline, List.of(7L), "translation", null, 200, BUILD);
        // Session a's used again, so b's is the least recently used.
        small.stepped(a, pipeline, List.of(7L), "translation", null, 200, BUILD);
        assertThat(small.keptBytes()).isEqualTo(one * 2);
        small.stepped(a, pipeline, List.of(8L), "translation", null, 200, BUILD);
        Mockito.verify(stepping, Mockito.times(3)).outputs(any(), any(), any(), anyString(), any(), anyInt());
        assertThat(small.keptBytes()).isEqualTo(one * 2);

        // Session a's first stepping is still kept; session b's was dropped, so it is stepped again.
        small.stepped(a, pipeline, List.of(7L), "translation", null, 200, BUILD);
        Mockito.verify(stepping, Mockito.times(3)).outputs(any(), any(), any(), anyString(), any(), anyInt());
        small.stepped(b, pipeline, List.of(7L), "translation", null, 200, BUILD);
        Mockito.verify(stepping, Mockito.times(4)).outputs(any(), any(), any(), anyString(), any(), anyInt());
        assertThat(small.keptBytes()).isLessThanOrEqualTo(one * 2 + one / 2);
    }

    @Test
    void aSteppingLargerThanTheLimitIsReturnedButNotKept() {
        final long one = SteppedSamples.bytesOf(outputs(false, "7:0", "7:1"));
        final SteppedSamples small = new SteppedSamples(stepping, guard, () -> documentAccess, () -> 0L, one - 1);

        final SteppedSamples.Sample first = small.stepped(context, pipeline, List.of(7L), "translation", null, 200,
                BUILD);
        assertThat(first.outputs().outputs()).containsOnlyKeys("7:0", "7:1");
        assertThat(small.keptBytes()).isZero();

        small.stepped(context, pipeline, List.of(7L), "translation", null, 200, BUILD);
        Mockito.verify(stepping, Mockito.times(2)).outputs(any(), any(), any(), anyString(), any(), anyInt());
    }

    @Test
    void aSteppingsSizeCountsItsOutputsAndInputs() {
        final long empty = SteppedSamples.bytesOf(new PipelineStepping.Outputs(Map.of(), Map.of(), false));
        final long one = SteppedSamples.bytesOf(new PipelineStepping.Outputs(Map.of("7:0", "<Events/>"),
                Map.of("7:0", "abc"), false));

        assertThat(empty).isZero();
        assertThat(one).isGreaterThan(("7:0<Events/>" + "7:0abc").length() * 2L);
    }

    @Test
    void aSteppingTheCallsTimeCutShortIsNotKept() {
        Mockito.when(stepping.outputs(any(), any(), any(), anyString(), any(), anyInt()))
                .thenReturn(outputs(true, "7:0"));

        samples.stepped(context, pipeline, List.of(7L), "translation", null, 200, BUILD);
        samples.stepped(context, pipeline, List.of(7L), "translation", null, 200, BUILD);

        Mockito.verify(stepping, Mockito.times(2)).outputs(any(), any(), any(), anyString(), any(), anyInt());
    }

    @Test
    @SuppressWarnings("unchecked")
    void theSurveysRecordsAreSteppedInPlaceOfTheStreamsFirstRecords() {
        // Decided by the user (2026-12-03): with a survey, the records stepped are chosen for coverage, not the
        // streams' first records.
        final Map<String, Map<String, Object>> shapes = new LinkedHashMap<>();
        shapes.put("row:a", shape("row:a", "a", 1));
        shapes.put("row:b", shape("row:b", "b", 4500));
        keepsASurvey(shapes);
        Mockito.when(stepping.outputsAt(any(), any(), any(), anyString(), any(), anyInt()))
                .thenReturn(located(false, 2, "7:1", "7:4500"));

        final SteppedSamples.Sample stepped = samples.stepped(context, pipeline, List.of(7L), "translation", null,
                200, BUILD);

        final ArgumentCaptor<List<StepLocation>> located = ArgumentCaptor.forClass(List.class);
        Mockito.verify(stepping).outputsAt(any(), any(), located.capture(), anyString(), any(), anyInt());
        assertThat(located.getValue()).extracting(StepLocation::getRecordIndex).containsExactly(1L, 4500L);
        Mockito.verify(stepping, Mockito.never()).outputs(any(), any(), any(), anyString(), any(), anyInt());
        assertThat(stepped.outputs().outputs()).containsOnlyKeys("7:1", "7:4500");
        assertThat(stepped.said()).contains("2 records, up to three of each of the 2 kinds of record (by the "
                                            + "values naming them, else by their fields)")
                .contains("(1 streams surveyed)");
    }

    @Test
    void theStreamsFirstRecordsAreSteppedWhereTheSurveyKeptNoLocations() {
        final Map<String, Map<String, Object>> shapes = new LinkedHashMap<>();
        // A survey kept before shapes kept locations, with no examples.
        shapes.put("row:a", new LinkedHashMap<>(Map.of("signature", "row:a", "count", 1, "streams", List.of(7L),
                "examples", List.of())));
        keepsASurvey(shapes);

        final SteppedSamples.Sample stepped = samples.stepped(context, pipeline, List.of(7L), "translation", null,
                200, BUILD);

        Mockito.verify(stepping).outputs(any(), any(), any(), anyString(), any(), anyInt());
        Mockito.verify(stepping, Mockito.never()).outputsAt(any(), any(), any(), anyString(), any(), anyInt());
        assertThat(stepped.said()).isNull();
        assertThat(stepped.outputs().outputs()).containsOnlyKeys("7:0", "7:1");
    }

    @Test
    @SuppressWarnings("unchecked")
    void aSurveysRecordsTheCallsTimeCutShortAreCarriedOnFromWhereTheyStopped() {
        final Map<String, Map<String, Object>> shapes = new LinkedHashMap<>();
        shapes.put("row:a", shape("row:a", "a", 1));
        shapes.put("row:b", shape("row:b", "b", 2));
        shapes.put("row:c", shape("row:c", "c", 900_000));
        keepsASurvey(shapes);
        final PipelineStepping.Located cut = new PipelineStepping.Located(new PipelineStepping.Outputs(
                new LinkedHashMap<>(Map.of("7:1", "<Events/>", "7:2", "<Events/>")), Map.of(), true), 2,
                List.of(Map.of("stream", 7L, "part", 0L, "record", 900_000L, "capture_reached",
                        Map.of("part", 0L, "record", 500_000L))), true);
        Mockito.when(stepping.outputsAt(any(), any(), any(), anyString(), any(), anyInt()))
                .thenReturn(cut, located(false, 1, "7:900000"));

        final SteppedSamples.Sample first = samples.stepped(context, pipeline, List.of(7L), "translation", null,
                200, BUILD);
        assertThat(first.outputs().stopped()).isTrue();
        assertThat(first.carriesOn()).isTrue();
        assertThat(first.cutNote())
                .contains("1 of the 3 records chosen were not stepped")
                .contains("had not reached part 0 record 900000 (it had got to part 0 record 500000)")
                .contains("Call write_documentation again with the same arguments to carry on")
                .contains("Stroom's capture of it carries on");

        final SteppedSamples.Sample second = samples.stepped(context, pipeline, List.of(7L), "translation", null,
                200, BUILD);

        final ArgumentCaptor<List<StepLocation>> located = ArgumentCaptor.forClass(List.class);
        Mockito.verify(stepping, Mockito.times(2)).outputsAt(any(), any(), located.capture(), anyString(), any(),
                anyInt());
        // Only the record not reached is stepped again.
        assertThat(located.getAllValues().get(1)).extracting(StepLocation::getRecordIndex)
                .containsExactly(900_000L);
        assertThat(second.outputs().stopped()).isFalse();
        assertThat(second.outputs().outputs()).containsOnlyKeys("7:1", "7:2", "7:900000");
        assertThat(second.cutNote()).isEmpty();

        // All stepped: kept, not stepped again.
        samples.stepped(context, pipeline, List.of(7L), "translation", null, 200, BUILD);
        Mockito.verify(stepping, Mockito.times(2)).outputsAt(any(), any(), any(), anyString(), any(), anyInt());
    }

    @Test
    void aCutNoteSaysACallMadeAgainCarriesOnOnlyWhereItDoes() {
        final PipelineStepping.Outputs stopped = new PipelineStepping.Outputs(Map.of("7:1", "<Events/>"), Map.of(),
                true);
        final SteppedSamples.Sample notKept = new SteppedSamples.Sample(stopped, "Stepped ...", List.of(), 4, false,
                false, 5, false);
        assertThat(notKept.cutNote()).contains("4 of the 5 records chosen were not stepped")
                .contains("A call made again steps the records from the start again.")
                .doesNotContain("carry on");
        final SteppedSamples.Sample sessionNotKept = new SteppedSamples.Sample(stopped, "Stepped ...", List.of(), 4,
                true, false, 5, false);
        assertThat(sessionNotKept.cutNote()).contains("to carry on: the records stepped are kept for this session.")
                .doesNotContain("capture of it carries on");
        assertThat(sessionNotKept.cutNote()).doesNotContain("Low temp space");
        final SteppedSamples.Sample lowSpace = new SteppedSamples.Sample(stopped, "Stepped ...", List.of(), 4, true,
                false, 5, true);
        assertThat(lowSpace.cutNote()).contains("kept for this session. Low temp space on this node: stepping "
                                                + "sessions aren't kept between calls.");
        final SteppedSamples.Sample head = new SteppedSamples.Sample(stopped, null, List.of(), 0, false);
        assertThat(head.cutNote()).contains("the values above come from 1 records");
        assertThat(new SteppedSamples.Sample(new PipelineStepping.Outputs(Map.of(), Map.of(), false), null,
                List.of(), 0, false).cutNote()).isEmpty();
    }

    @Test
    @SuppressWarnings("unchecked")
    void aGroupsPipelineStepsOnlyTheSurveysExamplesOfItsOwnSourceTypes() {
        // Seen in eval case 134 (2026-12-01): of the 32 survey examples stepped for an aggregated feed's Identity
        // group, 4 were its own (AuditLogs); the limit of examples taken before the others were left out.
        final Map<String, Map<String, Object>> shapes = new LinkedHashMap<>();
        shapes.put("json:security", shape("json:security", "{\"Type\": \"SecurityEvent\", \"a\": 1}", 3));
        shapes.put("json:audit", shape("json:audit", "{\"Type\": \"AuditLogs\", \"b\": 2}", 4500));
        keepsASurvey(shapes);
        Mockito.when(stepping.groupScope(pipeline)).thenReturn(Optional.of(new SourceTypeScope(null, "Type",
                List.of(new SourceTypeRows.Row("SecurityEvent", SourceTypeRows.VALUE, "SecurityEvent"),
                        new SourceTypeRows.Row("AuditLogs", SourceTypeRows.VALUE, "AuditLogs")),
                List.of("AuditLogs"))));
        Mockito.when(stepping.outputsAt(any(), any(), any(), anyString(), any(), anyInt())).thenReturn(
                new PipelineStepping.Located(new PipelineStepping.Outputs(Map.of("7:4500", "<Events/>"), Map.of(),
                        false, 9), 1, List.of(), false));

        final SteppedSamples.Sample stepped = samples.stepped(context, pipeline, List.of(7L), "translation", null,
                200, BUILD);

        final ArgumentCaptor<List<StepLocation>> located = ArgumentCaptor.forClass(List.class);
        Mockito.verify(stepping).outputsAt(any(), any(), located.capture(), anyString(), any(), anyInt());
        assertThat(located.getValue()).extracting(StepLocation::getRecordIndex).containsExactly(4500L);
        // The records passed over while stepping are counted, for the section to say.
        assertThat(stepped.outputs().passedOver()).isEqualTo(9);
    }

    @Test
    @SuppressWarnings("unchecked")
    void everySurveyShapeHasARecordSteppedBeforeASecondOfAny() {
        // Seen 2026-12-03: 40 shapes, 2 examples each (the default examples_per_shape), 80 locations; the most
        // stepped were taken in the survey's shape order, so the last 10 shapes' records were never stepped.
        final Map<String, Map<String, Object>> shapes = new LinkedHashMap<>();
        for (int i = 0; i < 40; i++) {
            final String signature = "json:kind" + i;
            shapes.put(signature, new LinkedHashMap<>(Map.of("signature", signature, "count", 1,
                    "streams", List.of(100L + i), "examples", List.of(
                            Map.of("text", "{}", "location", Map.of("stream", 100 + i, "part", 0, "record", 0)),
                            Map.of("text", "{}", "location", Map.of("stream", 100 + i, "part", 0, "record", 1))))));
        }
        keepsASurvey(shapes);
        Mockito.when(stepping.outputsAt(any(), any(), any(), anyString(), any(), anyInt()))
                .thenReturn(located(false, 80));

        samples.stepped(context, pipeline, List.of(7L), "translation", null, 200, BUILD);

        final ArgumentCaptor<List<StepLocation>> located = ArgumentCaptor.forClass(List.class);
        Mockito.verify(stepping).outputsAt(any(), any(), located.capture(), anyString(), any(), anyInt());
        assertThat(located.getValue().stream().map(StepLocation::getMetaId).distinct().toList())
                .as("streams of the shapes stepped").hasSize(40);
        assertThat(located.getValue()).hasSize(80);
    }

    @Test
    @SuppressWarnings("unchecked")
    void theSurveysStreamsArePickedWithinTheCataloguesReadingBudgetAndNoneIsCapturedPastIt() {
        // Decided by the user (2026-12-04 and 2026-12-07): the catalogue's budgeted cover, and no stream captured
        // past the budget. Each shape is first seen in a stream of its own (300 + i) and held by another (100 + i),
        // which the cover picks while it fits.
        budgetedThirtyShapes();

        samples.stepped(context, pipeline, List.of(7L), "translation", null, 200, BUILD);

        final ArgumentCaptor<List<StepLocation>> located = ArgumentCaptor.forClass(List.class);
        Mockito.verify(stepping).outputsAt(any(), any(), located.capture(), anyString(), any(), anyInt());
        // The cover's four within the budget, each other shape's first at its own first location (decided by the
        // user, 2026-12-07), and no second record past the budget.
        assertThat(located.getValue()).hasSize(30);
        assertThat(located.getValue()).extracting(StepLocation::getMetaId)
                .filteredOn(stream -> stream < 300L)
                .containsExactly(100L, 101L, 102L, 103L);
    }

    @Test
    @SuppressWarnings("unchecked")
    void theUsersAnswerToGoOnStepsPastTheBudget() {
        budgetedThirtyShapes();
        final Consent consent = Mockito.mock(Consent.class);
        Mockito.when(consent.chooseOrTypeEach(any(), any(), anyString(), anyString(), any()))
                .thenReturn(Optional.of(Map.of("go_on", DocumentationSampling.ALL_OPTION)));
        final DocumentationSampling sampling = new DocumentationSampling(consent, () -> Mockito.mock(
                BuildRecords.class));

        final SteppedSamples.Sample stepped = samples.stepped(context, pipeline, List.of(7L), "translation", null,
                200, BUILD, sampling.asker(BuildToolCalls.call(WriteDocumentationTool.NAME, "{}"), context, BUILD));

        final ArgumentCaptor<List<StepLocation>> located = ArgumentCaptor.forClass(List.class);
        Mockito.verify(stepping).outputsAt(any(), any(), located.capture(), anyString(), any(), anyInt());
        assertThat(located.getValue()).hasSize(60);
        assertThat(stepped.said()).contains("The user chose to go on until every event type and kind of record has "
                                            + "three records.");
    }

    @Test
    @SuppressWarnings("unchecked")
    void goingOnAfterTheDefaultSampleStepsTheWholeNewSampleAgain() {
        // Decided by the user (2026-12-07, to keep heap down): an answer to go on that comes after the default sample
        // was stepped steps the whole new sample from the start, and nothing of the earlier one stays in the section.
        budgetedThirtyShapes();
        Mockito.when(stepping.outputsAt(any(), any(), any(), anyString(), any(), anyInt()))
                .thenReturn(located(false, 30, "100:0"), located(false, 60, "300:0"));
        samples.stepped(context, pipeline, List.of(7L), "translation", null, 200, BUILD);

        final SteppedSamples.Sample more = samples.stepped(context, pipeline, List.of(7L), "translation", null, 200,
                BUILD, new DocumentationSampling(Mockito.mock(Consent.class), () -> Mockito.mock(BuildRecords.class))
                        .asker(BuildToolCalls.call(WriteDocumentationTool.NAME, "{\"sampling\": \"all\"}"), context,
                                BUILD));

        final ArgumentCaptor<List<StepLocation>> located = ArgumentCaptor.forClass(List.class);
        Mockito.verify(stepping, Mockito.times(2)).outputsAt(any(), any(), located.capture(), anyString(), any(),
                anyInt());
        assertThat(located.getAllValues().get(0)).hasSize(30);
        assertThat(located.getAllValues().get(1)).hasSize(60).containsAll(located.getAllValues().get(0));
        assertThat(more.outputs().outputs()).containsOnlyKeys("300:0");
        assertThat(more.chosen()).isEqualTo(60);
    }

    // The context of a call in the session given.
    private static ToolCallContext context(final String session) {
        return ToolCallContext.builder(new ToolSession(ToolSession.Kind.MCP, session,
                        new ToolCaller(ToolCaller.Kind.EXTERNAL_CLIENT, "A test client")))
                .userQuestions(UserQuestions.NONE)
                .build();
    }

    // Thirty shapes, each seen in stream 300 + i and 100 + i, each stream costing 10 of a budget of 40.
    private void budgetedThirtyShapes() {
        final Map<String, Map<String, Object>> shapes = new LinkedHashMap<>();
        for (int i = 0; i < 30; i++) {
            final String signature = "json:kind" + i;
            shapes.put(signature, new LinkedHashMap<>(Map.of("signature", signature, "count", 1,
                    "streams", List.of(300L + i, 100L + i), "examples", List.of(
                            Map.of("text", "{}", "location", Map.of("stream", 300 + i, "part", 0, "record", 0)),
                            Map.of("text", "{}", "location", Map.of("stream", 100 + i, "part", 0, "record", 0))))));
        }
        keepsASurvey(shapes);
        Mockito.when(stepping.outputsAt(any(), any(), any(), anyString(), any(), anyInt()))
                .thenReturn(located(false, 30));
        final SampleStreamTexts texts = Mockito.mock(SampleStreamTexts.class);
        Mockito.when(texts.costs()).thenReturn(new SampleCover.Costs() {
            @Override
            public long cost(final long streamId) {
                return 10;
            }

            @Override
            public long budget() {
                return 40;
            }
        });
        samples.setSampleStreamTexts(() -> texts);
    }

    @Test
    @SuppressWarnings("unchecked")
    void aRecordOfEachOfTheCataloguesEventTypesIsSteppedFirst() {
        // Decided by the user (2026-12-07): seen from an external tester, some 15,500 shapes, so an event type whose
        // shapes came past the most records stepped showed "(not in the sample)".
        final Map<String, Map<String, Object>> shapes = new LinkedHashMap<>();
        for (int i = 0; i < 1_200; i++) {
            final String signature = "json:kind" + i;
            final String text = "{\"action\": \"a" + i + "\"}";
            shapes.put(signature, new LinkedHashMap<>(Map.of("signature", signature, "count", 1,
                    "streams", List.of(1_000L + i), "examples", List.of(Map.of("text", text, "location",
                            Map.of("stream", 1_000 + i, "part", 0, "record", 0))))));
        }
        keepsASurvey(shapes);
        Mockito.when(stepping.outputsAt(any(), any(), any(), anyString(), any(), anyInt()))
                .thenReturn(located(false, 300));
        final InputDigests digests = Mockito.mock(InputDigests.class);
        final Catalogue catalogue = Catalogue.fromJson(Map.of("event_types", List.of(eventType("Rare", "a1199"),
                eventType("Never", "none"))));
        Mockito.when(digests.catalogueRead(BUILD)).thenReturn(Optional.of(new InputDigests.CatalogueRead(catalogue,
                null, null, null, 0)));
        samples.setInputDigests(() -> digests);

        final SteppedSamples.Sample stepped = samples.stepped(context, pipeline, List.of(7L), "translation", null,
                200, BUILD);

        final ArgumentCaptor<List<StepLocation>> located = ArgumentCaptor.forClass(List.class);
        Mockito.verify(stepping).outputsAt(any(), any(), located.capture(), anyString(), any(), anyInt());
        assertThat(located.getValue()).hasSize(SurveySteps.MOST_RECORDS);
        assertThat(located.getValue()).extracting(StepLocation::getMetaId).contains(2_199L);
        assertThat(stepped.said()).contains("up to three of each of 1 of the 2 event types of the build's catalogue")
                .contains("No sample record of: Never");
    }

    @Test
    void eachEventTypesSurveyExamplesAreGivenForStepSampleToStep() {
        // Decided by the user (2026-12-11): step_sample steps an event type's survey example where a stream's head
        // didn't step it.
        final Map<String, Map<String, Object>> shapes = new LinkedHashMap<>();
        shapes.put("json:a", shape("json:a", "{\"action\": \"common\"}", 0));
        shapes.put("json:b", shape("json:b", "{\"action\": \"rare\"}", 812));
        keepsASurvey(shapes);
        Mockito.when(stepping.buildOf(any())).thenReturn(Optional.of(BUILD));
        Mockito.when(stepping.groupScope(any())).thenReturn(Optional.empty());
        final InputDigests digests = Mockito.mock(InputDigests.class);
        final Catalogue catalogue = Catalogue.fromJson(Map.of("event_types", List.of(eventType("Common", "common"),
                eventType("Rare", "rare"), eventType("Never", "none"))));
        Mockito.when(digests.catalogueRead(BUILD)).thenReturn(Optional.of(new InputDigests.CatalogueRead(catalogue,
                null, null, null, 0)));
        samples.setInputDigests(() -> digests);

        assertThat(samples.exampleLocations(pipeline)).isEqualTo(Map.of(
                "Common", List.of(new StepLocation(7L, 0L, 0L)),
                "Rare", List.of(new StepLocation(7L, 0L, 812L))));

        // Outside a build: none.
        Mockito.when(stepping.buildOf(any())).thenReturn(Optional.empty());
        assertThat(samples.exampleLocations(pipeline)).isEmpty();
    }

    // An event type recognised by action = the value given.
    private static Map<String, Object> eventType(final String typeId, final String action) {
        return Map.of("type_id", typeId, "title", typeId, "description", "An event", "event_detail", "Authenticate",
                "action", "Logon", "recognised_by", List.of(Map.of("when", List.of(Map.of("field", "action", "equals",
                        action)))), "basis", "user_confirmed", "confidence", "high", "status", "confirmed");
    }

    // Keeps the build's survey of the feed, with its shapes.
    private void keepsASurvey(final Map<String, Map<String, Object>> shapes) {
        final WriteGuard.BuildDoc survey = new WriteGuard.BuildDoc(DocumentationDoc.TYPE, "s1",
                "ACME" + StroomBuildFacts.SURVEY, List.of(), BUILD, null);
        Mockito.when(guard.folderContents(BUILD)).thenReturn(List.of(survey));
        final Map<String, Object> result = new LinkedHashMap<>();
        result.put("feed", "ACME");
        result.put("format", "delimited");
        result.put("streams_read", List.of(7));
        result.put("saturated", true);
        result.put("records_read", shapes.size());
        result.put("new_kinds", shapes.size());
        final Map<String, Object> state = SurveyDoc.merge(null, result, shapes, shapes.size(),
                "2026-11-12T00:00:00Z");
        final DocumentationDoc surveyDoc = DocumentationDoc.builder().uuid("s1").name(survey.name())
                .data(SurveyDoc.render(state)).build();
        Mockito.when(documentAccess.read(eq(survey.docRef()), eq(DocumentationDoc.class)))
                .thenReturn(Optional.of(surveyDoc));
    }

    // A shape the survey kept, with one example at a record of stream 7.
    private static Map<String, Object> shape(final String signature, final String text, final int record) {
        return new LinkedHashMap<>(Map.of("signature", signature, "count", 1, "streams", List.of(7L),
                "examples", List.of(Map.of("text", text, "location", Map.of("stream", 7, "part", 0,
                        "record", record)))));
    }

    private static PipelineStepping.Located located(final boolean stopped, final int stepped, final String... keys) {
        return new PipelineStepping.Located(outputs(stopped, keys), stepped, List.of(), false);
    }

    private static PipelineStepping.Outputs outputs(final boolean stopped, final String... keys) {
        final Map<String, String> out = new LinkedHashMap<>();
        for (final String key : keys) {
            out.put(key, "<Events/>");
        }
        return new PipelineStepping.Outputs(out, Map.of(), stopped);
    }
}
