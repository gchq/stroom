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

import stroom.ai.impl.McpElicitations;
import stroom.ai.impl.ToolOutputs;
import stroom.ai.impl.tools.JsonValues;
import stroom.ai.impl.tools.StroomLinks;
import stroom.ai.impl.tools.ToolCallContext;
import stroom.ai.impl.tools.ToolCaller;
import stroom.ai.impl.tools.ToolName;
import stroom.ai.impl.tools.ToolSession;
import stroom.ai.impl.tools.UserQuestions;
import stroom.ai.impl.tools.catalogue.EventType;
import stroom.ai.impl.tools.draft.GroupCatalogues;
import stroom.ai.impl.tools.draft.SourceNotes;
import stroom.ai.impl.tools.generation.MappingFacts;
import stroom.ai.impl.tools.processing.ProcessorFilterAccess;
import stroom.ai.impl.tools.sample.SourceTypeRegistry;
import stroom.ai.impl.workspace.ChatWorkspace;
import stroom.ai.impl.workspace.SessionWorkspace;
import stroom.ai.impl.workspace.WorkspacePath;
import stroom.dashboard.shared.ComponentConfig;
import stroom.dashboard.shared.DashboardConfig;
import stroom.dashboard.shared.DashboardDoc;
import stroom.dashboard.shared.QueryComponentSettings;
import stroom.dictionary.shared.DictionaryDoc;
import stroom.docref.DocRef;
import stroom.docstore.api.DocDependencyService;
import stroom.documentation.shared.DocumentationDoc;
import stroom.explorer.shared.BulkActionResult;
import stroom.explorer.shared.ExplorerNode;
import stroom.explorer.shared.PermissionInheritance;
import stroom.feed.shared.FeedDoc;
import stroom.index.shared.IndexResource;
import stroom.index.shared.IndexShard;
import stroom.index.shared.LuceneIndexDoc;
import stroom.meta.api.MetaService;
import stroom.meta.shared.FindMetaCriteria;
import stroom.meta.shared.Meta;
import stroom.meta.shared.MetaExpressionUtil;
import stroom.meta.shared.MetaFields;
import stroom.meta.shared.MetaRow;
import stroom.meta.shared.SelectionSummary;
import stroom.meta.shared.Status;
import stroom.pipeline.shared.PipelineDoc;
import stroom.pipeline.shared.TextConverterDoc;
import stroom.pipeline.shared.XsltDoc;
import stroom.pipeline.shared.data.PipelineDataBuilder;
import stroom.pipeline.shared.data.PipelineProperty;
import stroom.pipeline.shared.data.PipelinePropertyValue;
import stroom.processor.shared.ProcessorFilter;
import stroom.processor.shared.QueryData;
import stroom.query.api.ExpressionOperator;
import stroom.search.elastic.shared.ElasticIndexDoc;
import stroom.util.shared.Range;
import stroom.util.shared.ResultPage;

import io.modelcontextprotocol.spec.McpSchema.ElicitResult;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.mockito.InOrder;
import org.mockito.Mockito;

import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.function.BiFunction;
import java.util.function.Predicate;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;

/// promote_build: the layout, the documents moved, the versions consolidated, and what `TestE2ePlanWalk` and
/// `TestE2eSourceDocs` (stroom-app) expect of it.
class TestPromoteBuildTool {

    private static final String BUILD = "bb";
    // A Documentation doc's text, whose working copies are still written back (a pipeline's code and an aggregated
    // feed's shared modules change only by a new version).
    private static final String NOTES_V1 = "# ACME notes\n\nDoors, v1.\n";
    private static final String NOTES_V2 = "# ACME notes\n\nDoors, v2.\n";
    private static final String NOTES_BY_HAND = "# ACME notes\n\nDoors, v1 by hand.\n";
    // An unchanged XSLT working copy, only discarded.
    private static final String PLAIN_XSLT = "<xsl:stylesheet>plain-v1</xsl:stylesheet>";
    // The last option of where a role goes.
    private static final String OTHER = "Another folder (type it)";

    private final DocumentationWorld docs = new DocumentationWorld();
    private final BuildWorld world = docs.world;
    private final PromotionProcessing processing = Mockito.mock(PromotionProcessing.class);
    // The tidy-up's view of Stroom: what reads a test feed, its streams, a test index's shards, what uses either.
    private final ProcessorFilters processorFilters = Mockito.mock(ProcessorFilters.class);
    private final MetaService metaService = Mockito.mock(MetaService.class);
    private final IndexResource indexResource = Mockito.mock(IndexResource.class);
    private final DocDependencyService dependencies = Mockito.mock(DocDependencyService.class);
    private final PromoteBuildTool tool = new PromoteBuildTool(docs.facts, new PromotionLayout(docs.places),
            docs.places, world.guard(), world.records(), docs.translation.consent, processing,
            Mockito.mock(OutputFeeds.class), docs.writes,
            world.documentAccess, docs.translation.history, docs.pendingDocs,
            new PromotionTidyUp(world.guard(), world.records(), world.documentAccess, () -> processorFilters,
                    () -> metaService, () -> indexResource, () -> dependencies));

    @BeforeEach
    void setUp() {
        // The user may manage processors, as promote_build needs.
        Mockito.when(processorFilters.canManageProcessors()).thenReturn(true);
        // No follow-on passed over for indexing the same Events twice, unless a test says.
        Mockito.when(processing.withoutDoubleIndexing(any(), any(), any())).thenAnswer(inv ->
                new PromotionProcessing.Followed(inv.getArgument(0), List.of()));
    }

    @Test
    void aNewFeedPromotedWithItsPipelinesIsAmongTheFeedsTheyProcess() {
        // The build's own new feed is promoted with its pipelines: their filters select it (otherwise a pipeline only
        // stepped on a new feed is given no filter at all).
        exists("System/Feeds/Acme");
        listed(doc(FeedDoc.TYPE, "f", "ACME", null), doc(PipelineDoc.TYPE, "ev", "ACME-V1.0-Events", "Events"));

        review(Map.of("Feed", "System/Feeds/Acme"));

        Mockito.verify(processing, Mockito.atLeastOnce()).promotionProcessing(any(), eq(List.of("ACME")), any(),
                any());
    }

    @Test
    void aPromotedPipelineReadingEventsNoOneNamesIsSaidToHaveNoFilter() {
        exists("System/Feeds/Acme");
        listed(doc(FeedDoc.TYPE, "f", "ACME", null), doc(PipelineDoc.TYPE, "cef", "ACME-V1.0-CEF", "CEF"));
        Mockito.when(processing.unplaced(any(), any())).thenReturn(List.of(new DocRef(PipelineDoc.TYPE, "cef",
                "ACME-V1.0-CEF")));

        final Map<String, Object> shown = review(Map.of("Feed", "System/Feeds/Acme"));

        assertThat(shown.get("warnings")).asList().anySatisfy(warning -> assertThat(String.valueOf(warning))
                .startsWith("No filter is made for 'ACME-V1.0-CEF': it reads Events, and neither its samples nor "
                            + "this build name the events pipeline"));
    }

    @Test
    void aPromotionCalledAgainAfterStoppingPartWayMakesTheFiltersOfThePipelinesTheFirstCallMoved() {
        exists("System/Feeds/Acme");
        final DocRef pipeline = world.inBuild(BUILD, PipelineDoc.TYPE, "ACME-V1.0-Events", "p");
        world.inBuild(BUILD, PipelineDoc.TYPE, "ACME-V1.0-Zcef", "x");
        listed(doc(PipelineDoc.TYPE, "p", "ACME-V1.0-Events", null), doc(PipelineDoc.TYPE, "x", "ACME-V1.0-Zcef",
                null));
        // Moving the second pipeline fails (a permission refused, say); every other move is done.
        Mockito.doAnswer(inv -> {
            final List<ExplorerNode> moved = inv.getArgument(0);
            final ExplorerNode destination = inv.getArgument(1);
            if (moved.stream().anyMatch(node -> "x".equals(node.getUuid()))) {
                throw new RuntimeException("you do not have permission to move 'x'");
            }
            moved.forEach(node -> world.move(node.getUuid(), destination.getUuid()));
            return new BulkActionResult(moved, "");
        }).when(world.explorerService).move(any(), any(), any(PermissionInheritance.class));
        final Map<String, Object> destinations = Map.of("Pipeline", "/Feeds/Acme");

        final String refused = docs.refusal(tool, BuildToolCalls.answering(Map.of("value", true)),
                DocumentationWorld.args(args(destinations, review(destinations).get("review_id"))));

        assertThat(world.guard().buildOf(pipeline)).as("moved by the first call").isEmpty();
        assertThat(refused).contains("The promotion stopped while", "The pipelines moved before it stopped "
                                     + "(ACME-V1.0-Events) have no processor filter yet: the next promote_build of "
                                     + "this build makes theirs with the rest.");
        // The build's documents as the build lists them now: what is still in its folder.
        docs.facts.docs.removeIf(d -> world.guard().buildOf(new DocRef(String.valueOf(d.get("type")),
                String.valueOf(d.get("uuid")))).isEmpty());
        Mockito.doAnswer(inv -> {
            final List<ExplorerNode> moved = inv.getArgument(0);
            final ExplorerNode destination = inv.getArgument(1);
            moved.forEach(node -> world.move(node.getUuid(), destination.getUuid()));
            return new BulkActionResult(moved, "");
        }).when(world.explorerService).move(any(), any(), any(PermissionInheritance.class));

        promote(BuildToolCalls.user(Map.of("value", true)), destinations);

        // The second call plans and makes the filters of both: the one it moved, and the one the first call moved.
        final ArgumentCaptor<List<DocRef>> planned = ArgumentCaptor.forClass(List.class);
        Mockito.verify(processing, Mockito.atLeastOnce()).promotionProcessing(planned.capture(), any(), any(),
                any());
        assertThat(planned.getAllValues().getLast()).extracting(DocRef::getUuid).containsExactlyInAnyOrder("x", "p");
        // Made once, by the second call alone (the first stopped before any filter was made), and forgotten once
        // made: never a second filter for the same pipeline.
        final ArgumentCaptor<Set<String>> moved = ArgumentCaptor.forClass(Set.class);
        final ArgumentCaptor<Set<String>> samplesGone = ArgumentCaptor.forClass(Set.class);
        final ArgumentCaptor<Set<String>> eventsGone = ArgumentCaptor.forClass(Set.class);
        Mockito.verify(processing).createPromotionFilters(any(), any(), moved.capture(), samplesGone.capture(),
                eventsGone.capture(), any());
        assertThat(moved.getValue()).contains("p", "x");
        // No new feed's samples tidied up: what the build processed is still there to process again.
        assertThat(samplesGone.getValue()).isEmpty();
        assertThat(eventsGone.getValue()).isEmpty();
        assertThat(world.records().movedWithoutFilters(BUILD)).isEmpty();
    }

    @Test
    void aBuildIsNotPromotedWhileADocItWroteIsPending() {
        // Otherwise the agent can say the documentation is done and go on with nothing written.
        final ToolCallContext context = BuildToolCalls.context();
        docs.pendingDocs.remember(context.session(), "p", "Acme-Events", "## Purpose and data\n\nx\n", Map.of());

        assertThat(docs.refusal(tool, context, DocumentationWorld.args(Map.of("build", BUILD))))
                .contains("pipeline 'Acme-Events'", "not written yet");
    }

    @Test
    void aBuildThatIsntThereIsRefusedNamingTheUsersBuilds() {
        // build_status and promote_build for a name the workspace has no build of must not give an empty plan.
        world.guard().buildFolder("endpoint-logs-v1.0");
        world.guard().buildFolder("acme-door-v1.0");

        assertThat(docs.refusal(tool, BuildToolCalls.context(), DocumentationWorld.args(Map.of("build",
                "endpoint-logs"))))
                .contains("No build 'endpoint-logs' in the workspace")
                .contains("Your builds: acme-door-v1.0, endpoint-logs-v1.0.");
    }

    @Test
    void aBuildDescribingAPipelineInPlaceHasNothingToPromote() {
        // promote_build called on a build that described the pipeline in place must not lay out the source notes'
        // working copy and the survey in its review.
        listed(doc(FeedDoc.TYPE, "f", "ACME", null), doc(DocumentationDoc.TYPE, "n", "bb source notes", null));
        docs.facts.startFrom = Map.of("choice", InPlaceInduction.IN_PLACE, "pipeline", Map.of("name",
                "ACME-Events", "uuid", "p"));

        final String refused = docs.refusal(tool, BuildToolCalls.context(), DocumentationWorld.args(Map.of(
                "build", BUILD, "destinations", Map.of("Feed", "System/Feeds/Acme"))));

        assertThat(refused).contains("Nothing to promote", "describes 'ACME-Events' in place",
                "no new version");
        // Refused before any review: nothing for the user to approve.
        assertThat(refused).doesNotContain("review_id");
    }

    @Test
    void aBuildDescribingAPipelineInPlaceWithOnlyItsDescriptionHasNothingToPromote() {
        // The notes' working copy (written back as the catalogue was confirmed) and a test feed are nothing new.
        listed(doc(FeedDoc.TYPE, "f", "ACME-MCP-TEST", null), docWorkingCopy(doc(DocumentationDoc.TYPE, "n",
                "ACME - Source notes", null), "notes-beside"));
        docs.facts.startFrom = inPlace();

        final String refused = docs.refusal(tool, BuildToolCalls.context(), DocumentationWorld.args(Map.of(
                "build", BUILD, "destinations", Map.of("Feed", "System/Feeds/Acme"))));

        assertThat(refused).contains("Nothing to promote", "describes 'ACME-Events' in place", "no new version");
        assertThat(refused).doesNotContain("review_id");
    }

    @Test
    void aBuildDescribingAPipelineInPlacePromotesOnlyWhatItMadeNew() {
        // An index and its indexing pipeline built on the described pipeline are
        // promoted; the described pipeline and its XSLT never are, though listed in the build, and the review says
        // so.
        exists("System/Feeds/Acme");
        listed(doc(FeedDoc.TYPE, "f", "ACME", null), doc(PipelineDoc.TYPE, "ix", "ACME-V1.0-Indexing", "Indexing"),
                doc(ElasticIndexDoc.TYPE, "ei", "ACME-V1.0-Index", "Indexing"),
                doc(PipelineDoc.TYPE, "p", "ACME-Events", "Events"), doc(XsltDoc.TYPE, "px", "ACME-Events",
                        "Events"));
        docs.facts.startFrom = inPlace();

        final Map<String, Object> shown = review(Map.of("Feed", "System/Feeds/Acme"));

        assertThat(String.valueOf(shown.get("layout"))).contains("ACME-V1.0-Indexing  (Pipeline)",
                "ACME-V1.0-Index  (ElasticIndex)").doesNotContain("ACME-Events");
        assertThat(shown.get("described_in_place")).isEqualTo(List.of(
                "Pipeline 'ACME-Events': described in place, not promoted",
                "XSLT 'ACME-Events': described in place, not promoted"));
        assertThat(String.valueOf(shown.get("hint"))).contains("Say the described_in_place too");
    }

    @Test
    void aBuildStartedFromACopyIsPromotedAsBefore() {
        // The gate is the in-place start's only: a copy (a new version) is promoted.
        exists("System/Feeds/Acme");
        listed(doc(FeedDoc.TYPE, "f", "ACME", null), doc(PipelineDoc.TYPE, "ev", "ACME-V1.1-Events", "Events"));
        docs.facts.startFrom = Map.of("choice", ExistingTranslations.EXISTING, "pipeline", Map.of("name",
                "ACME-V1.0-Events", "uuid", "p"));

        assertThat(review(Map.of("Feed", "System/Feeds/Acme"))).containsKey("layout");
    }

    @Test
    void aCopyOfAnExistingPipelineIsNotPromotedBeforeItsCatalogueIsConfirmed() {
        // A copy of a hand-written pipeline must not be promoted with no catalogue of event types confirmed
        // (catalogue_event_types never called, or its read-back never put to the user).
        exists("System/Feeds/Acme");
        listed(doc(FeedDoc.TYPE, "f", "ACME", null), FakeBuildFacts.doc(PipelineDoc.TYPE, "ev", "ACME-V1.1-Events",
                "role", "Events", "version_of", "p"));
        docs.facts.stages.put("ev", "translation");
        docs.facts.catalogued = false;

        // Copied without the start offer answered: the copy says the build starts from the existing pipeline.
        final String unasked = docs.refusal(tool, BuildToolCalls.context(), DocumentationWorld.args(Map.of(
                "build", BUILD, "destinations", Map.of("Feed", "System/Feeds/Acme"))));

        assertThat(unasked).contains("Not promoted", "catalogue of event types", "catalogue_event_types build=bb",
                "confirm=true").doesNotContain("review_id");
        // The start chosen, the copy still to make: refused all the same.
        docs.facts.docs.removeIf(doc -> "ev".equals(doc.get("uuid")));
        docs.facts.startFrom = Map.of("choice", ExistingTranslations.EXISTING, "pipeline", Map.of("name",
                "ACME-V1.0-Events", "uuid", "p"));
        assertThat(docs.refusal(tool, BuildToolCalls.context(), DocumentationWorld.args(Map.of("build", BUILD,
                "destinations", Map.of("Feed", "System/Feeds/Acme"))))).contains("Not promoted");
    }

    @Test
    void inStroomsChatAFinishedPromotionSaysItIsDoneAndItsTableShownAlready() {
        // Given as needs_showing, the agent read the result as an approval still open, and retyped the filters' states
        // from the table the chat had shown in its own list.
        exists("System/Feeds/Acme");
        world.inBuild(BUILD, PipelineDoc.TYPE, "ACME-Events", "p");
        listed(doc(PipelineDoc.TYPE, "p", "ACME-Events", null));
        final SessionWorkspace workspace = memoryWorkspace();
        final Map<String, Object> destinations = Map.of("Pipeline", "/Feeds/Acme");
        final Map<String, Object> shown = docs.call(tool, inStroomChat(UserQuestions.NONE, workspace),
                DocumentationWorld.args(args(destinations, null)));
        final Map<String, Object> promoted = docs.call(tool, inStroomChat(BuildToolCalls.user(Map.of("value", true)),
                workspace), DocumentationWorld.args(args(destinations, shown.get("review_id"))));

        assertThat(promoted).containsEntry("status", "promoted");
        assertThat(String.valueOf(promoted.get("table"))).startsWith("### Promoted: build '" + BUILD + "'");
        assertThat(String.valueOf(promoted.get("hint"))).startsWith("The promotion is done.")
                .contains("shown to the user in the chat already").doesNotContain("Show the user the table");
        assertThat(ToolOutputs.SHOWN_WHEN_DONE_STATUSES).contains(String.valueOf(promoted.get("status")));
    }

    @Test
    void aRepeatCallOnABuildPromotedInThisChatSaysWhatWasPromotedAndWhen() {
        // An agent unsure the approval was given calls again: told the build is promoted, not refused for a catalogue
        // its moved copy no longer shows (which sent it rebuilding the pipeline).
        exists("System/Feeds/Acme");
        world.inBuild(BUILD, PipelineDoc.TYPE, "ACME-Events", "p");
        listed(doc(PipelineDoc.TYPE, "p", "ACME-Events", null));
        final SessionWorkspace workspace = memoryWorkspace();
        final Map<String, Object> destinations = Map.of("Pipeline", "/Feeds/Acme");
        final Map<String, Object> shown = docs.call(tool, inChat(UserQuestions.NONE, workspace),
                DocumentationWorld.args(args(destinations, null)));
        final Map<String, Object> promoted = docs.call(tool, inChat(BuildToolCalls.user(Map.of("value", true)),
                workspace), DocumentationWorld.args(args(destinations, shown.get("review_id"))));
        // Done: its status says so (needs_showing read as an approval still open); over /mcp the agent shows its table.
        assertThat(promoted).containsEntry("status", "promoted");
        assertThat(String.valueOf(promoted.get("hint"))).startsWith("The promotion is done. Show the user the table");
        // What the promotion left: the survey, kept on purpose, in a build started from an existing pipeline.
        docs.facts.docs.clear();
        listed(doc(DocumentationDoc.TYPE, "s", "ACME - Survey", null));
        docs.facts.keptAtPromotion = Set.of("s");
        docs.facts.startFrom = Map.of("choice", ExistingTranslations.EXISTING, "pipeline", Map.of("name",
                "ACME-V1.0-Events", "uuid", "p0"));
        docs.facts.catalogued = false;

        final Map<String, Object> again = docs.call(tool, inChat(UserQuestions.NONE, workspace),
                DocumentationWorld.args(args(destinations, shown.get("review_id"))));

        assertThat(again).containsEntry("status", PromoteBuildTool.ALREADY_PROMOTED).containsEntry("build", BUILD);
        assertThat(String.valueOf(again.get("promoted_at"))).startsWith("2026-10-22T00:00:00").endsWith("(UTC)");
        assertThat(again.get("promoted")).asList()
                .containsExactly("ACME-Events (Pipeline) moved to System/Feeds/Acme");
        assertThat(again.get("left_in_workspace")).asList().containsExactly("ACME - Survey (Documentation)");
        assertThat(String.valueOf(again.get("next"))).contains("is already promoted", "build_status build=bb")
                .doesNotContain("catalogue");
    }

    @Test
    void aBuildHoldingOnlyWhatItsPromotionKeptIsSaidToBePromotedInAnotherSession() {
        // No promotion kept in this session (another chat): what the build holds still says it was promoted.
        listed(doc(DocumentationDoc.TYPE, "s", "ACME - Survey", null));
        docs.facts.keptAtPromotion = Set.of("s");
        docs.facts.startFrom = Map.of("choice", ExistingTranslations.EXISTING, "pipeline", Map.of("name",
                "ACME-V1.0-Events", "uuid", "p0"));
        docs.facts.catalogued = false;

        final Map<String, Object> again = docs.call(tool, BuildToolCalls.context(), DocumentationWorld.args(Map.of(
                "build", BUILD)));

        assertThat(again).containsEntry("status", PromoteBuildTool.ALREADY_PROMOTED)
                .doesNotContainKey("promoted_at").doesNotContainKey("promoted");
        assertThat(String.valueOf(again.get("next"))).contains("is already promoted", "build_status build=bb");
    }

    @Test
    void aNewVersionMadeInAPromotedBuildOrAKeptDocumentGivenAFolderGoesToTheReview() {
        // A promoted build changed again (a new version copied into it) is promoted again as any build is.
        exists("System/Feeds/Acme");
        listed(doc(DocumentationDoc.TYPE, "s", "ACME - Survey", null), doc(PipelineDoc.TYPE, "ev",
                "ACME-V1.1-Events", "Events"));
        docs.facts.keptAtPromotion = Set.of("s");

        assertThat(review(Map.of("Pipeline", "System/Feeds/Acme", "s", "keep"))).containsKey("layout");

        // Only what was kept, one of its documents now given a folder: promoted as asked, not said to be done.
        docs.facts.docs.clear();
        listed(doc(DocumentationDoc.TYPE, "k", "ACME extra notes", null));
        docs.facts.keptAtPromotion = Set.of("k");
        assertThat(docs.call(tool, BuildToolCalls.context(), DocumentationWorld.args(Map.of("build", BUILD,
                "destinations", Map.of("Feed", "System/Feeds/Acme", "k", "System/Feeds/Acme")))))
                .containsEntry("status", "needs_review");
    }

    @Test
    void aCopyOfAHandWrittenTranslationDescribedInPlaceIsHeldForItsCatalogue() {
        // The same test as the start question's. Its original keeps a mapping
        // read back from its own XSLT (described in place), which is still hand-written.
        exists("System/Feeds/Acme");
        listed(doc(FeedDoc.TYPE, "f", "ACME", null), FakeBuildFacts.doc(PipelineDoc.TYPE, "ev", "ACME-V1.1-Events",
                "role", "Events", "version_of", "p"));
        docs.facts.stages.put("ev", "translation");
        docs.facts.catalogued = false;
        docs.facts.keptXslt = "x";
        docs.facts.translationBuiltByTools = false;

        assertThat(docs.refusal(tool, BuildToolCalls.context(), DocumentationWorld.args(Map.of("build", BUILD,
                "destinations", Map.of("Feed", "System/Feeds/Acme"))))).contains("Not promoted",
                "catalogue of event types");
    }

    @Test
    void aCopyOfATranslationTheToolsWroteAsCodeWithNoStartRecordedIsHeldForItsCatalogue() {
        // One test judges a copy everywhere. Its original's XSLT is tagged as
        // generated (onboard, or save_xslt with code) but keeps no mapping, so the copy is read back as an existing
        // pipeline's, and held for its catalogue as a hand-written one's is.
        exists("System/Feeds/Acme");
        listed(doc(FeedDoc.TYPE, "f", "ACME", null), FakeBuildFacts.doc(PipelineDoc.TYPE, "ev", "ACME-V1.1-Events",
                "role", "Events", "version_of", "p"));
        docs.facts.stages.put("ev", "translation");
        docs.facts.catalogued = false;
        docs.facts.translationBuiltByTools = true;
        docs.facts.translationKeepsGeneratedMapping = false;

        assertThat(docs.refusal(tool, BuildToolCalls.context(), DocumentationWorld.args(Map.of("build", BUILD,
                "destinations", Map.of("Feed", "System/Feeds/Acme"))))).contains("Not promoted",
                "catalogue of event types");
    }

    @Test
    void aCopyOfAToolsBuiltTranslationNeedsNoCatalogueConfirmation() {
        // A copy of one the tools built carries its promoted catalogue.
        exists("System/Feeds/Acme");
        listed(doc(FeedDoc.TYPE, "f", "ACME", null), FakeBuildFacts.doc(PipelineDoc.TYPE, "ev", "ACME-V1.1-Events",
                "role", "Events", "version_of", "p"));
        docs.facts.stages.put("ev", "translation");
        docs.facts.catalogued = false;
        docs.facts.keptXslt = "x";
        docs.facts.translationBuiltByTools = true;

        assertThat(review(Map.of("Feed", "System/Feeds/Acme"))).containsKey("layout");
    }

    @Test
    void aNewVersionOfAnIndexingPipelineAloneNeedsNoCatalogue() {
        exists("System/Feeds/Acme");
        listed(doc(FeedDoc.TYPE, "f", "ACME", null), FakeBuildFacts.doc(PipelineDoc.TYPE, "ix", "ACME-V1.1-Indexing",
                "role", "Indexing", "version_of", "p"));
        docs.facts.stages.put("ix", "indexing");
        docs.facts.catalogued = false;

        assertThat(review(Map.of("Feed", "System/Feeds/Acme"))).containsKey("layout");
    }

    @Test
    void theReviewSaysWhichTemplateEachPromotedPipelineInheritsWithItsFlags() {
        // Promotion re-parents nothing; it says what each pipeline inherits, and flags a template unlike its
        // predecessor's as a fact.
        exists("System/Feeds/Acme");
        listed(doc(FeedDoc.TYPE, "f", "ACME", null), doc(PipelineDoc.TYPE, "cef", "ACME-V1.1-CEF", "CEF"));
        final PipelineInheritance inheritance = Mockito.mock(PipelineInheritance.class);
        Mockito.when(inheritance.facts(Mockito.eq("cef"), Mockito.any(), Mockito.any())).thenReturn(Optional.of(
                new PipelineInheritance.Facts("ACME-V1.1-CEF", new DocRef(PipelineDoc.TYPE, "pre", "Kafka (pre)"),
                        List.of("'ACME-V1.1-CEF' inherits 'Kafka (pre)'; its predecessor 'ACME-V1.0-CEF' inherits "
                                + "'Kafka'"))));
        tool.setInheritance(() -> inheritance);

        final Map<String, Object> shown = review(Map.of("Feed", "System/Feeds/Acme"));

        assertThat(shown.get("inheritance")).isEqualTo(List.of("'ACME-V1.1-CEF' inherits 'Kafka (pre)'; its "
                                                               + "predecessor 'ACME-V1.0-CEF' inherits 'Kafka'"));
        assertThat(String.valueOf(shown.get("hint"))).contains("Say the inheritance too");
    }

    @Test
    void eachRolesDocumentsGoInTheirRoleThenVersionFolderUnderTheFeed() {
        // <root>/<feed>/<Role>/<version>, role folders always, the version from the pipeline's name.
        exists("System/Feeds/Acme/Events", "System/Feeds/Acme/Indexing", "System/Elastic Indices/Acme");
        listed(doc(FeedDoc.TYPE, "f", "ACME", null), doc(PipelineDoc.TYPE, "ev", "ACME-V1.0-Events", "Events"),
                doc(XsltDoc.TYPE, "x", "ACME-V1.0-Events", "Events"), doc(PipelineDoc.TYPE, "ix",
                        "ACME-V1.0-Indexing", "Indexing"));
        final Map<String, Object> destinations = Map.of("Feed", "System/Feeds/Acme", "Pipeline", "System/Feeds/Acme",
                "XSLT", "System/Feeds/Acme");

        final Map<String, Object> shown = review(destinations);

        assertThat(shown.get("layout")).isEqualTo("System/Feeds/Acme/\n"
                                                  + "├── ACME  (Feed)\n"
                                                  + "├── Events/\n"
                                                  + "│   └── V1.0/  (new)\n"
                                                  + "│       ├── ACME-V1.0-Events  (Pipeline)\n"
                                                  + "│       └── ACME-V1.0-Events  (XSLT)\n"
                                                  + "└── Indexing/\n"
                                                  + "    └── V1.0/  (new)\n"
                                                  + "        └── ACME-V1.0-Indexing  (Pipeline)\n\n"
                                                  + "Where each kind of document goes:"
                                                  + "\n"
                                                  + "- Events: System/Feeds/Acme/Events/V1.0 (proposed: the "
                                                  + "feed's own location)\n"
                                                  + "- Indexing: System/Feeds/Acme/Indexing/V1.0 (proposed: the "
                                                  + "feed's own location)");
        // Without forms, the agent asks in the chat: each role's options, the proposal first.
        assertThat(shown.get("role_locations")).asList().hasSize(2).first().isEqualTo(Map.of("role", "Events",
                "folder", "System/Feeds/Acme/Events/V1.0", "why", "proposed: the feed's own location", "options",
                List.of("System/Feeds/Acme/Events/V1.0")));
        assertThat(String.valueOf(shown.get("hint"))).contains("where each role's documents go")
                .contains("destinations keyed by the role");
        assertThat(tool.definition().toString()).doesNotContain("role_subfolders");

        // A folder given for one document is where it goes, as given.
        final Map<String, Object> given = new LinkedHashMap<>(destinations);
        given.put("ix", "System/Elastic Indices/Acme");
        assertThat(String.valueOf(review(given).get("layout")))
                .contains("Elastic Indices/\n    └── Acme/\n        └── ACME-V1.0-Indexing  (Pipeline)");
    }

    @Test
    void aRolesLocationElsewhereHasNoRoleFolderAndIsCoveredByTheReview() {
        // A role whose root isn't the feed's has no role folder, <root>/<feed>/<version>; the layout the approval is
        // bound to says each role's location.
        exists("System/Feeds/Acme", "System/Elastic Indices");
        listed(doc(FeedDoc.TYPE, "f", "ACME", null), doc(PipelineDoc.TYPE, "ev", "ACME-V1.0-Events", "Events"),
                doc(PipelineDoc.TYPE, "ix", "ACME-V1.0-Indexing", "Indexing"),
                doc(ElasticIndexDoc.TYPE, "ei", "ACME-V1.0-Index", "Indexing"));
        final Map<String, Object> destinations = new LinkedHashMap<>(Map.of("Feed", "/Feeds/Acme"));

        final Map<String, Object> feedsOwn = review(destinations);
        destinations.put("indexing", "/Elastic Indices");
        final Map<String, Object> elsewhere = review(destinations);

        assertThat(String.valueOf(elsewhere.get("layout")))
                .contains("Elastic Indices/\n    └── Acme/  (new)\n        └── V1.0/  (new)\n"
                          + "            ├── ACME-V1.0-Index  (ElasticIndex)\n"
                          + "            └── ACME-V1.0-Indexing  (Pipeline)")
                .contains("Feeds/\n│   └── Acme/\n│       ├── ACME  (Feed)\n│       └── Events/  (new)\n")
                .contains("- Indexing: System/Elastic Indices/Acme/V1.0 (as given)")
                .doesNotContain("Acme/Indexing");
        assertThat(elsewhere.get("review_id")).isNotEqualTo(feedsOwn.get("review_id"));
    }

    @Test
    void eachRolesLocationIsAskedInOneFormWithTheProposalFirstAndKeptForTheApproval() {
        // Per role, (1) where the sibling feeds' pipelines of that role are,
        // pre-selected, (2) the feed's own location where it differs, (3) a folder the user types.
        siblingWithIndexingElsewhere();
        listed(doc(FeedDoc.TYPE, "f", "ACME", null), doc(PipelineDoc.TYPE, "ev", "ACME-V1.0-Events", "Events"),
                doc(PipelineDoc.TYPE, "ix", "ACME-V1.0-Indexing", "Indexing"));
        final Map<String, Object> destinations = Map.of("Feed", "/Feeds/Acme");
        final BuildToolCalls.FormUser user = BuildToolCalls.user(Map.of("a1", "", "a2", "/Custom Indices"));

        final Map<String, Object> shown = chosen(user.context(), destinations);

        // The roles' form, then the approval.
        assertThat(user.forms()).hasSize(2);
        assertThat(String.valueOf(user.schemas().getFirst())).contains(
                "System/Feeds/Acme/Events/V1.0 (proposed, under the feed's folder)",
                "The feed's own folder, where the sibling feeds' Events pipelines are.",
                "System/Elastic Indices/Acme/V1.0 (proposed, beside the sibling feeds')",
                "Where the sibling feeds' Indexing pipelines are.",
                "System/Feeds/Acme/Indexing/V1.0 (under the feed's folder)", OTHER);
        // Option labels short, the why said under the option.
        assertThat(String.valueOf(user.schemas().getFirst())).doesNotContain("(the feed's own folder, ");
        assertThat(String.valueOf(shown.get("layout")))
                .contains("Custom Indices/  (new)\n    └── Acme/  (new)\n        └── V1.0/  (new)\n"
                          + "            └── ACME-V1.0-Indexing  (Pipeline)")
                .contains("- Events: System/Feeds/Acme/Events/V1.0 (as you chose)")
                .contains("- Indexing: System/Custom Indices/Acme/V1.0 (as you chose)");
        // Kept: the approval's call lays out what was reviewed, and asks no more.
        final BuildToolCalls.FormUser later = BuildToolCalls.declining();
        assertThat(docs.refusal(tool, later.context(), DocumentationWorld.args(args(destinations,
                shown.get("review_id"))))).startsWith("The user did not agree to: Promote build");
        assertThat(later.forms()).hasSize(1);
        // Bound to the layout shown, its details shown first too.
        assertThat(user.seen().getLast()).contains("└── Custom Indices/  (new)\n    └── Acme/  (new)\n"
                                                   + "        └── V1.0/  (new)\n");
    }

    @Test
    void withoutFormsTheSiblingsLocationIsProposedAndTheFeedsOwnOffered() {
        siblingWithIndexingElsewhere();
        listed(doc(FeedDoc.TYPE, "f", "ACME", null), doc(PipelineDoc.TYPE, "ix", "ACME-V1.0-Indexing", "Indexing"));

        final Map<String, Object> shown = review(Map.of("Feed", "/Feeds/Acme"));

        assertThat(shown.get("role_locations")).isEqualTo(List.of(Map.of("role", "Indexing", "folder",
                "System/Elastic Indices/Acme/V1.0", "why", "proposed: where the sibling feeds' Indexing pipelines are",
                "options", List.of("System/Elastic Indices/Acme/V1.0", "System/Feeds/Acme/Indexing/V1.0"))));
        assertThat(String.valueOf(shown.get("layout"))).contains("└── Elastic Indices/\n    └── Acme/  (new)\n"
                                                                 + "        └── V1.0/  (new)\n"
                                                                 + "            └── ACME-V1.0-Indexing  (Pipeline)");
    }

    @Test
    void aFeedInAFolderNamedAfterItKeepsItsRoleFoldersWhenItsOwnFolderIsGivenAsARolesLocation() {
        // The feed in System/Feeds and Translations/ABC/ABC-FEED: its documents must not go to ABC-FEED/ABC-FEED/V1.0,
        // Events and Indexing together with no role folders. The question asks for "the folder holding the feed's
        // Events folders": the feed's own folder, given back as the role's location.
        final String own = abcFeed();
        final String expected = own + "/\n"
                                + "├── Events/  (new)\n"
                                + "│   └── V1.0/  (new)\n"
                                + "│       └── ABC-FEED-V1.0-EVENTS  (Pipeline)\n"
                                + "└── Indexing/  (new)\n"
                                + "    └── V1.0/  (new)\n"
                                + "        └── ABC-FEED-V1.0-INDEXING  (Pipeline)";

        // Proposed: the feed's own location.
        assertThat(String.valueOf(review(Map.of()).get("layout"))).startsWith(expected)
                .contains("- Events: " + own + "/Events/V1.0 (proposed: the feed's own location)");
        // Answered in the form (a client sending the folder in the choice's field): the same.
        final BuildToolCalls.FormUser user = BuildToolCalls.user(Map.of("a1", own, "a2", own));
        final Map<String, Object> shown = chosen(user.context(), Map.of());
        assertThat(String.valueOf(shown.get("layout"))).startsWith(expected)
                .contains("- Indexing: " + own + "/Indexing/V1.0 (as you chose)");
        assertThat(String.valueOf(user.forms().getFirst())).doesNotContain("the feed's Events folders");
        // Given in the chat, destinations keyed by the role (a destination given replaces the choice recorded).
        assertThat(String.valueOf(review(Map.of("Events", own, "indexing",
                "/Feeds and Translations/ABC/abc-feed")).get("layout")))
                .startsWith(expected)
                .doesNotContain("ABC-FEED/ABC-FEED")
                .contains("- Events: " + own + "/Events/V1.0 (as you chose)");
    }

    @Test
    void roleLocationsTheAgentGivesAreStillAskedInTheFormTheirsFirstAndOnceChosenNotAskedAgain() {
        // The agent passed each role's folder and the user was never asked: the form asks each role all the same,
        // the agent's folder offered first, as the default.
        final String own = abcFeed();
        final Map<String, Object> given = Map.of("Events", own, "Indexing", own);
        final SequencedUser user = new SequencedUser(List.of((schema, intro) -> answerAll(schema, null, null)));

        final Map<String, Object> shown = chosen(asking(user), given);

        assertThat(user.schemas()).hasSize(2);
        assertThat(String.valueOf(user.schemas().getFirst())).contains("Translation pipeline",
                "Indexing pipeline and index",
                "default=" + own + "/Events/V1.0");
        assertThat(String.valueOf(shown.get("layout")))
                .contains("- Events: " + own + "/Events/V1.0 (as you chose)");
        // Given again once the user chose them: only the approval is asked.
        final SequencedUser again = new SequencedUser(List.of((schema, intro) -> answerAll(schema, null, null)));
        chosen(asking(again), given);
        assertThat(again.schemas()).hasSize(1);
    }

    @Test
    void theSameRoleLocationsGivenAgainKeepTheReviewId() {
        // The layout reviewed with the locations the user chose, then approved with the same locations given keyed by
        // role: "as the user chose" must not become "as given", changing the review id and refusing the approval for a
        // layout no different.
        final String own = abcFeed();
        final BuildToolCalls.FormUser user = BuildToolCalls.user(Map.of("a1", own, "a2", own));
        final Map<String, Object> chosen = chosen(user.context(), Map.of());
        assertThat(String.valueOf(chosen.get("layout"))).contains("(as you chose)");

        final Map<String, Object> given = review(Map.of("Events", own, "Indexing", own));

        assertThat(String.valueOf(given.get("layout"))).contains("(as you chose)").doesNotContain("(as given)");
        assertThat(given.get("review_id")).isEqualTo(chosen.get("review_id"));
        // Another location is another layout.
        assertThat(review(Map.of("Indexing", "/Elastic Indices")).get("review_id"))
                .isNotEqualTo(chosen.get("review_id"));
    }

    @Test
    void aFeedInAFolderNamedAfterItWithSiblingsKeepsItsRoleFolders() {
        final String own = abcFeed();
        world.add(FeedDoc.TYPE, "XYZ-FEED", world.folder("System/Feeds and Translations/ABC/XYZ-FEED").uuid, "xyz");
        world.folder("System/Feeds and Translations/ABC/XYZ-FEED/Events/V1.0");
        Mockito.when(docs.pipelineIndex.read()).thenReturn(Map.of("xyz-ev", new PipelineIndex.Entry("xyz-ev",
                "XYZ-FEED-V1.0-EVENTS", "System/Feeds and Translations/ABC/XYZ-FEED/Events/V1.0", "template", null)));
        docs.facts.stages.put("xyz-ev", "translation");

        final Map<String, Object> proposed = review(Map.of());
        final Map<String, Object> given = review(Map.of("Events", own, "Indexing", own));

        assertThat(String.valueOf(proposed.get("layout")))
                .contains("- Events: System/Feeds and Translations/ABC/ABC-FEED/Events/V1.0 (proposed: where the "
                          + "sibling feeds' Events "
                          + "pipelines are)")
                .contains("ABC-FEED/\n├── Events/  (new)\n│   └── V1.0/  (new)\n");
        assertThat(String.valueOf(given.get("layout"))).doesNotContain("ABC-FEED/ABC-FEED")
                .contains("ABC-FEED/\n├── Events/  (new)\n│   └── V1.0/  (new)\n")
                .contains("└── Indexing/  (new)\n    └── V1.0/  (new)\n");
    }

    @Test
    void eachRolesChoiceShowsItsFullFolderAndATypedAnswerThatIsNoFolderIsAskedAgain() {
        // The feed in System/Feeds/Endpoint, the form offering "System/Feeds" (the folder holding the feed's) as a
        // suggestion with a free box: a typed "feed's location" must not be recorded and laid out as System/feed's
        // location/Endpoint/V1.0.
        endpointFeed();
        final SequencedUser user = new SequencedUser(List.of(
                (schema, intro) -> answerAll(schema, OTHER, "feed's location"),
                (schema, intro) -> answerAll(schema, null, null)));

        final Map<String, Object> shown = chosen(asking(user), Map.of());

        // The roles' form, asked again, then the approval.
        assertThat(user.schemas()).hasSize(3);
        final Map<String, Object> first = asMap(asMap(user.schemas().getFirst().get("properties")).get("a1"));
        assertThat(((List<?>) first.get("oneOf")).stream().map(option -> String.valueOf(((Map<?, ?>) option)
                .get("const"))).toList()).containsExactly(
                "System/Feeds/Endpoint/Events/V1.0 (proposed, under the feed's folder)", OTHER);
        assertThat(String.valueOf(user.schemas().getFirst()) + user.intros().getFirst())
                .doesNotContain("holding the feed's folder").doesNotContain("root");
        // The form says where documents go and that it is for the promotion.
        assertThat(user.intros().getFirst()).startsWith("Choose where build '").contains("once it is promoted");
        // Refused and asked again, saying why; never recorded nor laid out.
        assertThat(user.intros().get(1)).startsWith("Not a folder: Events: 'feed's location' is no folder path");
        assertThat(String.valueOf(shown.get("layout")))
                .doesNotContain("feed's location")
                .startsWith("System/Feeds/Endpoint/\n"
                            + "├── Events/  (new)\n"
                            + "│   └── V1.0/  (new)\n"
                            + "│       └── Endpoint-Logs-V1.0-Events  (Pipeline)\n"
                            + "└── Indexing/  (new)\n"
                            + "    └── V1.0/  (new)\n"
                            + "        └── Endpoint-Logs-V1.0-Indexing  (Pipeline)")
                .contains("- Events: System/Feeds/Endpoint/Events/V1.0 (as you chose)")
                .contains("- Indexing: System/Feeds/Endpoint/Indexing/V1.0 (as you chose)");
        assertThat(world.records().promotionRoots(BUILD)).isEqualTo(Map.of("Events", "System/Feeds", "Indexing",
                "System/Feeds"));
    }

    @Test
    void aRecordedLocationThatIsNoFolderIsDroppedAndAskedAgain() {
        // "System/feed's location", recorded in an earlier chat before typed answers were checked, must not be laid
        // out "as the user chose".
        endpointFeed();
        world.records().rememberPromotionRoot(BUILD, "Events", "System/feed's location", false);
        // A recorded folder path is kept, whether or not it is there yet.
        world.records().rememberPromotionRoot(BUILD, "Indexing", "System/Elastic Indices/New", false);
        final SequencedUser user = new SequencedUser(List.of((schema, intro) -> answerAll(schema, null, null)));

        final Map<String, Object> shown = chosen(asking(user), Map.of());

        // The roles' form, then the approval: the recorded folder for Indexing offered first, to confirm.
        assertThat(user.schemas()).hasSize(2);
        assertThat(String.valueOf(user.schemas().getFirst())).contains("Translation pipeline",
                "Indexing pipeline and index",
                "default=System/Elastic Indices/New/Endpoint/V1.0");
        assertThat(user.intros().getFirst()).contains("The location recorded for Events, 'System/feed's location', "
                                                      + "is no folder path");
        assertThat(String.valueOf(shown.get("layout"))).doesNotContain("feed's location")
                .contains("- Events: System/Feeds/Endpoint/Events/V1.0 (as you chose)")
                .contains("- Indexing: System/Elastic Indices/New/Endpoint/V1.0 (as you chose)");
        assertThat(world.records().promotionRoots(BUILD)).isEqualTo(Map.of("Events", "System/Feeds", "Indexing",
                "System/Elastic Indices/New"));
        // Not asked, it is dropped all the same: the proposal is laid out, to be reviewed.
        world.records().rememberPromotionRoot(BUILD, "Events", "System/feed's location", false);
        assertThat(String.valueOf(review(Map.of()).get("layout"))).doesNotContain("feed's location");
        assertThat(world.records().promotionRoots(BUILD)).doesNotContainKey("Events");
        // One recorded since answers are checked is laid out as chosen: a new folder in System, say.
        world.records().rememberPromotionRoot(BUILD, "Events", "System/Custom Feeds");
        assertThat(String.valueOf(review(Map.of()).get("layout")))
                .contains("- Events: System/Custom Feeds/Endpoint/V1.0 (as you chose)");
    }

    @Test
    void anAnswerThatIsNeverAFolderIsRefusedWithNothingRecorded() {
        endpointFeed();
        final SequencedUser user = new SequencedUser(List.of(
                (schema, intro) -> answerAll(schema, OTHER, "feed's location")));

        final String refused = docs.refusal(tool, asking(user), DocumentationWorld.args(args(Map.of(), null)));

        assertThat(user.schemas()).hasSize(3);
        assertThat(refused).contains("'feed's location' is no folder path", "nothing was recorded or moved",
                "destinations keyed by the role (Events, Indexing)", "the feed's own folder "
                                                                    + "('System/Feeds/Endpoint') under Feed");
        assertThat(world.records().promotionRoots(BUILD)).isEmpty();
        // A folder path typed, or the name of a folder in System, is taken.
        exists("System/Elastic Indices");
        final SequencedUser typing = new SequencedUser(List.of(
                (schema, intro) -> answerAll(schema, OTHER, "Elastic Indices")));
        assertThat(String.valueOf(chosen(asking(typing), Map.of()).get("layout")))
                .contains("- Indexing: System/Elastic Indices/Endpoint/V1.0 (as you chose)");
    }

    @Test
    void theFeedsOwnFolderGivenForTheFeedReplacesEveryRolesRecordedChoice() {
        // The user said "should be System/Feeds/Endpoint"; the agent passed {'Feed': '/Feeds/Endpoint'}, and the
        // recorded choices ("feed's location") must not still place every role.
        endpointFeed();
        world.records().rememberPromotionRoot(BUILD, "Events", "System/feed's location");
        world.records().rememberPromotionRoot(BUILD, "Indexing", "System/feed's location");

        final Map<String, Object> corrected = review(Map.of("Feed", "/Feeds/Endpoint"));

        assertThat(String.valueOf(corrected.get("layout")))
                .doesNotContain("feed's location")
                .contains("Events/  (new)\n│   └── V1.0/  (new)\n│       └── Endpoint-Logs-V1.0-Events  (Pipeline)")
                .contains("- Events: System/Feeds/Endpoint/Events/V1.0 (as given: the feed's own folder)")
                .contains("- Indexing: System/Feeds/Endpoint/Indexing/V1.0 (as given: the feed's own folder)");
        assertThat(asMap(asList(corrected.get("role_locations")).getFirst())).containsEntry("folder",
                "System/Feeds/Endpoint/Events/V1.0");
        // Recorded in place of the earlier choices: a later call without destinations lays out the same.
        assertThat(world.records().promotionRoots(BUILD)).isEqualTo(Map.of("Events", "System/Feeds", "Indexing",
                "System/Feeds"));
        assertThat(String.valueOf(review(Map.of()).get("layout")))
                .contains("- Indexing: System/Feeds/Endpoint/Indexing/V1.0 (as you chose)");
        // A role's own destination replaces its recorded choice too, the folder the layout showed for it read as
        // the feed's own; and the hint says which keys change roles.
        exists("System/Elastic Indices");
        final Map<String, Object> byRole = review(Map.of("Indexing", "/Elastic Indices/Endpoint/V1.0"));
        assertThat(String.valueOf(byRole.get("layout")))
                .contains("- Indexing: System/Elastic Indices/Endpoint/V1.0 (as given)");
        assertThat(world.records().promotionRoots(BUILD)).containsEntry("Indexing", "System/Elastic Indices");
        assertThat(String.valueOf(review(Map.of("Indexing", "System/Feeds/Endpoint/Indexing/V1.0")).get("layout")))
                .contains("- Indexing: System/Feeds/Endpoint/Indexing/V1.0 (as given)");
        assertThat(String.valueOf(byRole.get("hint"))).contains("destinations keyed by the role (Events, Indexing)",
                "the feed's own folder ('System/Feeds/Endpoint') under Feed");
    }

    @Test
    void aCorrectionSentInsteadOfTheApprovalIsToldTheKeysThatChangeRoles() {
        // The user says where the documents should go instead of approving.
        endpointFeed();
        final Map<String, Object> shown = review(Map.of("Feed", "/Feeds/Endpoint"));
        final SequencedUser user = new SequencedUser(List.of((schema, intro) -> new ElicitResult(
                ElicitResult.Action.CANCEL, null, Map.of(McpElicitations.SENT_INSTEAD,
                "location is wrong. should be: System/Feeds/Endpoint"))));

        final String told = docs.refusal(tool, asking(user), DocumentationWorld.args(args(Map.of("Feed",
                "/Feeds/Endpoint"), shown.get("review_id"))));

        assertThat(told).contains("sent a message instead", "should be: System/Feeds/Endpoint",
                "destinations keyed by the role (Events, Indexing)",
                "the feed's own folder ('System/Feeds/Endpoint') under Feed (or under a role) puts every role it "
                + "covers in System/Feeds/Endpoint/<Role>/<version>");
    }

    @Test
    void theLayoutIsShownThenPutToTheUserInItsApprovalFormAlone() {
        // Told to ask the user to confirm the layout in the chat, then call with reviewed= for a short form, the agent
        // would ask in the chat and the form ask again. Instead: shown, then the form straight away, as
        // propose_index_template's template is; the form is where they approve it or say what to change.
        listed(doc(PipelineDoc.TYPE, "p", "ACME-Events", null));
        final Map<String, Object> destinations = Map.of("Pipeline", "/Feeds/Acme");

        final Map<String, Object> shown = review(destinations);

        assertThat(String.valueOf(shown.get("hint")))
                .contains("Show the user the layout", "without asking them anything or waiting for a reply",
                        "reviewed='" + shown.get("review_id") + "'", "where they approve it or say what to change")
                .doesNotContain("ask them to confirm it", "Once they confirm it");
        // What they say to change, sent instead of approving: made through promote_build with no reviewed.
        final SequencedUser user = new SequencedUser(List.of((schema, intro) -> new ElicitResult(
                ElicitResult.Action.CANCEL, null, Map.of(McpElicitations.SENT_INSTEAD, "put it in /Feeds/Other"))));
        final String told = docs.refusal(tool, asking(user), DocumentationWorld.args(args(destinations,
                shown.get("review_id"))));
        assertThat(told).contains("sent a message instead", "put it in /Feeds/Other",
                "call promote_build again with their changes as destinations: the new layout and its approval form "
                + "are shown the same way");
        assertThat(user.intros()).singleElement().asString().startsWith("Promote build");
    }

    @Test
    void onlyWhatTheBuildsPipelinesUseIsPromotedAndTheRestIsListed() {
        // An older Data Splitter the build has replaced must not be promoted with the rest: what nothing uses stays
        // in the build, listed in the approval.
        final Map<String, Object> destinations = buildWithAReplacedSplitter();

        final Map<String, Object> shown = review(destinations);

        assertThat(String.valueOf(shown.get("layout")))
                .contains("ACME-V1.0-Splitter  (TextConverter)", "ACME Helpers  (XSLT)", "ACME Lists  (Dictionary)")
                .doesNotContain("ACME-V1.0-Splitter-OLD  (TextConverter)", "ACME-V1.0-Splitter-OLD  (Documentation)",
                        "ACME Unused  (XSLT)")
                .contains("Not promoted, left in the build (nothing uses them): ACME-V1.0-Splitter-OLD "
                          + "(TextConverter), ACME-V1.0-Splitter-OLD (Documentation), ACME Unused (XSLT)");
        // Bound to the layout shown, its details shown first too.
        assertThat(String.valueOf(((Map<?, ?>) approvalForm(destinations, shown.get("review_id")).get("details"))
                .get("not promoted (nothing uses them)")))
                .contains("ACME-V1.0-Splitter-OLD (TextConverter)", "ACME Unused (XSLT)");

        // Promoted: they stay in the build, untouched by the tidy-up; the rest moved.
        promote(BuildToolCalls.user(Map.of("value", true)), destinations);
        final String buildFolder = world.folder("System/" + BuildWorld.WORKSPACE + "/" + BUILD).uuid;
        assertThat(world.nodes.get("old").parent).isEqualTo(buildFolder);
        assertThat(world.nodes.get("old-doc").parent).isEqualTo(buildFolder);
        assertThat(world.nodes.get("unused").parent).isEqualTo(buildFolder);
        assertThat(world.nodes.get("ds").parent).isNotEqualTo(buildFolder);
        assertThat(world.nodes.get("h").parent).isNotEqualTo(buildFolder);
    }

    @Test
    void whatAStageTheUserSkippedMadeIsLeftInTheBuildAndSaid() {
        // An indexing pipeline, its XSLT and its index, made before the user said to skip indexing: not promoted
        // (otherwise it is promoted, with a filter, though the user said no indexing).
        final Map<String, Object> destinations = buildWithAReplacedSplitter();
        world.inBuild(BUILD, PipelineDoc.TYPE, "ACME-V1.0-Indexing", "ix");
        world.inBuild(BUILD, XsltDoc.TYPE, "ACME-V1.0-Indexing", "ixx");
        world.inBuild(BUILD, LuceneIndexDoc.TYPE, "ACME-V1.0-INDEX", "idx");
        world.inBuild(BUILD, DocumentationDoc.TYPE, "ACME-V1.0-Indexing", "ix-doc");
        world.docs.put("ixx", XsltDoc.builder().uuid("ixx").name("ACME-V1.0-Indexing").version("v0")
                .data("<xsl:stylesheet/>").build());
        world.docs.put("ix", PipelineDoc.builder().uuid("ix").name("ACME-V1.0-Indexing").version("v0")
                .pipelineData(new PipelineDataBuilder()
                        .addProperty(new PipelineProperty("xsltFilter", "xslt", new PipelinePropertyValue(
                                new DocRef(XsltDoc.TYPE, "ixx", "ACME-V1.0-Indexing"))))
                        .addProperty(new PipelineProperty("indexingFilter", "index", new PipelinePropertyValue(
                                new DocRef(LuceneIndexDoc.TYPE, "idx", "ACME-V1.0-INDEX"))))
                        .build())
                .build());
        listed(doc(PipelineDoc.TYPE, "ix", "ACME-V1.0-Indexing", "Indexing"),
                doc(XsltDoc.TYPE, "ixx", "ACME-V1.0-Indexing", "Indexing"),
                doc(LuceneIndexDoc.TYPE, "idx", "ACME-V1.0-INDEX", "Indexing"),
                doc(DocumentationDoc.TYPE, "ix-doc", "ACME-V1.0-Indexing", "Indexing"));
        docs.facts.stages.put("ev", "translation");
        docs.facts.stages.put("ix", "indexing");
        docs.facts.rememberSkippedStage(BUILD, BuildPlan.STAGE_INDEXING);

        final Map<String, Object> shown = review(destinations);

        assertThat(String.valueOf(shown.get("layout"))).contains("ACME-V1.0-Events  (Pipeline)")
                .doesNotContain("ACME-V1.0-Indexing  (Pipeline)", "ACME-V1.0-Indexing  (XSLT)",
                        "ACME-V1.0-INDEX  (Index)");
        assertThat(shown.get("skipped_stage")).asList().singleElement().asString()
                .isEqualTo("Not promoted, left in the build's workspace as its indexing stage was skipped: "
                           + "ACME-V1.0-Indexing (Pipeline), ACME-V1.0-Indexing (XSLT), ACME-V1.0-INDEX (Index), "
                           + "ACME-V1.0-Indexing (Documentation)");
        assertThat(String.valueOf(shown.get("hint"))).contains("Say the skipped_stage too");
        // Its pipeline is given no filter.
        Mockito.verify(processing, Mockito.atLeastOnce()).promotionProcessing(Mockito.argThat(pipelines ->
                pipelines.stream().noneMatch(pipeline -> "ix".equals(pipeline.getUuid()))), any(), any(), any());

        // Promoted: they stay in the build, said in the result too; the rest moved.
        final Map<String, Object> promoted = promote(BuildToolCalls.user(Map.of("value", true)), destinations);
        final String buildFolder = world.folder("System/" + BuildWorld.WORKSPACE + "/" + BUILD).uuid;
        for (final String uuid : List.of("ix", "ixx", "idx", "ix-doc")) {
            assertThat(world.nodes.get(uuid).parent).as(uuid).isEqualTo(buildFolder);
        }
        assertThat(world.nodes.get("ev").parent).isNotEqualTo(buildFolder);
        assertThat(promoted.get("skipped_stage")).isEqualTo(shown.get("skipped_stage"));
    }

    @Test
    void aSkippedIndexingPipelinesElasticsearchIndexIsStillOfferedForDropping() {
        // It holds the build's sample, though nothing of the stage is promoted.
        exists("System/Feeds/Acme");
        world.inBuild(BUILD, FeedDoc.TYPE, "ACME", "f");
        world.inBuild(BUILD, PipelineDoc.TYPE, "ACME-V1.0-Events", "ev");
        world.inBuild(BUILD, PipelineDoc.TYPE, "ACME-V1.0-Indexing", "ix");
        listed(doc(FeedDoc.TYPE, "f", "ACME", null), doc(PipelineDoc.TYPE, "ev", "ACME-V1.0-Events", "Events"),
                doc(PipelineDoc.TYPE, "ix", "ACME-V1.0-Indexing", "Indexing"));
        docs.facts.stages.put("ev", "translation");
        docs.facts.stages.put("ix", "indexing");
        docs.facts.rememberSkippedStage(BUILD, BuildPlan.STAGE_INDEXING);
        final Map<String, Object> destination = Map.of("index name", "ecs-acme", "cluster", "ES_DEV");
        Mockito.when(processing.elasticDestination("ix")).thenReturn(Optional.of(destination));
        Mockito.when(processing.leftIndexDrop(any(), eq(destination), any())).thenReturn(Optional.of(
                new PromotionProcessing.LeftIndex("ecs-acme", "'ecs-acme' on cluster ES_DEV holds the build's "
                                                              + "sample", List.of(Map.of("id", "drop-ecs-acme")))));
        final Map<String, Object> destinations = Map.of("Feed", "/Feeds/Acme");

        assertThat(review(destinations).get("skipped_stage")).asList().containsExactly(
                "Not promoted, left in the build's workspace as its indexing stage was skipped: "
                + "ACME-V1.0-Indexing (Pipeline)",
                "'ecs-acme' on cluster ES_DEV holds the build's sample");
        final Map<String, Object> promoted = promote(BuildToolCalls.user(Map.of("value", true)), destinations);

        assertThat(promoted.get("user_actions")).asList().first().isEqualTo(Map.of("id", "drop-ecs-acme"));
    }

    @Test
    void anElasticIndexDocMadeToTestWithIsNotPromotedAndItsIndexOfferedForDropping() {
        // ACME-ES-TEST, made to test with, nothing promoted writing to its index: tidied up as a test index, and its
        // index on the cluster (holding the sample) offered for dropping on the card.
        exists("System/Feeds/Acme");
        world.inBuild(BUILD, FeedDoc.TYPE, "ACME", "f");
        world.inBuild(BUILD, PipelineDoc.TYPE, "ACME-V1.0-Events", "ev");
        world.inBuild(BUILD, ElasticIndexDoc.TYPE, "ACME-ES-TEST", "es");
        listed(doc(FeedDoc.TYPE, "f", "ACME", null), doc(PipelineDoc.TYPE, "ev", "ACME-V1.0-Events", "Events"),
                doc(ElasticIndexDoc.TYPE, "es", "ACME-ES-TEST", "Indexing"));
        world.docs.put("ev", PipelineDoc.builder().uuid("ev").name("ACME-V1.0-Events").version("v0")
                .pipelineData(new PipelineDataBuilder().build()).build());
        world.docs.put("es", ElasticIndexDoc.builder().uuid("es").name("ACME-ES-TEST").indexName("ecs-acme-test")
                .clusterRef(new DocRef("ElasticCluster", "cluster", "ES_DEV")).build());
        Mockito.when(processing.leftIndexDrop(Mockito.isNull(), any(), any())).thenAnswer(inv -> {
            final Map<String, Object> destination = inv.getArgument(1);
            return Optional.of(new PromotionProcessing.LeftIndex(String.valueOf(destination.get("index name")),
                    "'" + destination.get("index name") + "' on cluster " + destination.get("cluster")
                    + " holds the build's sample", List.of(Map.of("id", "drop-" + destination.get("index name")))));
        });
        final Map<String, Object> destinations = Map.of("Feed", "/Feeds/Acme");

        final Map<String, Object> shown = review(destinations);

        assertThat(String.valueOf(shown.get("layout"))).doesNotContain("ACME-ES-TEST  (ElasticIndex)");
        assertThat(shown.get("test_index_drops")).asList()
                .containsExactly("'ecs-acme-test' on cluster ES_DEV holds the build's sample");
        final Map<String, Object> promoted = promote(BuildToolCalls.user(Map.of("value", true)), destinations);
        assertThat(promoted.get("user_actions")).asList().first().isEqualTo(Map.of("id", "drop-ecs-acme-test"));
    }

    @Test
    void aFilterOutsideTheBuildTakingWhatItsPipelinesWriteIsAWarningAndLinkedOnTheCard() {
        // An older pipeline's filter selecting feed ACME's Events with no Pipeline condition would index the promoted
        // translation's Events too: said above the approval and linked on the card, never changed.
        exists("System/Feeds/Acme");
        world.inBuild(BUILD, FeedDoc.TYPE, "ACME", "f");
        final DocRef events = world.inBuild(BUILD, PipelineDoc.TYPE, "ACME-V1.0-Events", "ev");
        listed(doc(FeedDoc.TYPE, "f", "ACME", null), doc(PipelineDoc.TYPE, "ev", "ACME-V1.0-Events", "Events"));
        Mockito.when(processing.promotionProcessing(any(), any(), any(), any())).thenReturn(List.of(
                new PromotionProcessing.Entry(events, List.of("ACME"), "Raw Events", List.of())));
        final ProcessorFilter legacy = ProcessorFilter.builder().id(12).pipelineUuid("old")
                .pipelineName("OLD-Indexing").enabled(true).queryData(QueryData.builder().expression(
                        ProcessorFilterWrites.allOf(List.of(ProcessorFilterWrites.term("Feed", "ACME"),
                                ProcessorFilterWrites.term("Type", "Events")))).build()).build();
        Mockito.when(processorFilters.all()).thenReturn(List.of(legacy));
        final PipelineOutputs outputs = Mockito.mock(PipelineOutputs.class);
        Mockito.when(outputs.writesOutput("ev")).thenReturn(true);
        Mockito.when(outputs.outputStreamType("ev")).thenReturn("Events");
        Mockito.when(outputs.outputFeed(any())).thenReturn(Optional.empty());
        final StreamProcessing streams = Mockito.mock(StreamProcessing.class);
        final PromotionSwitchOver switchOver = new PromotionSwitchOver(() -> processorFilters, new PipelineFeeds(
                Mockito.mock(ProcessorFilterAccess.class), world.documentAccess, null), streams);
        tool.setLegacyFilters(() -> new LegacyFilters(() -> processorFilters, () -> switchOver, outputs, streams,
                world.guard()));
        final Map<String, Object> destinations = Map.of("Feed", "/Feeds/Acme");

        final Map<String, Object> shown = review(destinations);

        final String warned = "Filter 12 of pipeline 'OLD-Indexing' (enabled), outside this build, has no Pipeline "
                              + "condition and takes feed ACME's Events streams: it would process those this build "
                              + "writes there too. Nothing is changed: what to do about it is yours, in Stroom (";
        assertThat(shown.get("warnings")).asList().anySatisfy(warning -> assertThat(String.valueOf(warning))
                .startsWith(warned));
        assertThat(String.valueOf(((Map<?, ?>) approvalForm(destinations, shown.get("review_id")).get("details"))
                .get("warnings"))).contains(warned.substring(1));
        final Map<String, Object> promoted = promote(BuildToolCalls.user(Map.of("value", true)), destinations);
        assertThat(promoted.get("promoted_with_warnings")).asList().anySatisfy(warning ->
                assertThat(String.valueOf(warning)).startsWith(warned));
        assertThat(String.valueOf(promoted.get("table"))).contains("its filter 12 has no Pipeline "
                                                                   + "condition and takes the Events streams "
                                                                   + "this build writes to ACME");
        // Nothing is changed.
        assertThat(legacy.isEnabled()).isTrue();
        Mockito.verify(processing, Mockito.never()).createFollowOnFilters(any(), any());
    }

    @Test
    void aDocumentNothingUsesIsPromotedWhenGivenAFolderOfItsOwn() {
        final Map<String, Object> destinations = new LinkedHashMap<>(buildWithAReplacedSplitter());
        destinations.put("old", "/Feeds/Acme/Old");

        assertThat(String.valueOf(review(destinations).get("layout")))
                .contains("Old/  (new)\n")
                .doesNotContain("ACME-V1.0-Splitter-OLD (TextConverter)");
    }

    @Test
    void aPipelineWithNoVersionInItsNameGoesInV10WithAWarning() {
        exists("System/Feeds/Acme");
        listed(doc(FeedDoc.TYPE, "f", "ACME", null), doc(PipelineDoc.TYPE, "ev", "ACME-Events", "Events"));

        assertThat(String.valueOf(review(Map.of("Feed", "/Feeds/Acme")).get("layout")))
                .contains("Events/  (new)\n    └── V1.0/  (new)\n        └── ACME-Events  (Pipeline)")
                .contains("Pipeline 'ACME-Events' has no version in its name (e.g. -V1.0-): placed in V1.0.");
    }

    @Test
    void aVersionTokenOfTheFeedsOwnNameIsNotThePipelinesVersion() {
        // CISCO-ASA-V9-EVENTS of feed CISCO-ASA-V9 must not be filed in V9.
        exists("System/Feeds/Cisco");
        listed(doc(FeedDoc.TYPE, "f", "CISCO-ASA-V9", null), doc(PipelineDoc.TYPE, "ev", "CISCO-ASA-V9-EVENTS",
                "Events"));

        assertThat(String.valueOf(review(Map.of("Feed", "/Feeds/Cisco")).get("layout")))
                .contains("Events/  (new)\n    └── V1.0/  (new)\n        └── CISCO-ASA-V9-EVENTS  (Pipeline)")
                .contains("Pipeline 'CISCO-ASA-V9-EVENTS' has no version in its name (e.g. -V1.0-): placed in V1.0.")
                .doesNotContain("V9/");
    }

    @Test
    void aCefPipelineAndAReferenceLoaderGoInTheirRolesFolders() {
        // A CEF flattener (Events in, CEF to Kafka) is classed forwarding, filed under CEF; a loader under Reference.
        exists("System/Feeds/Acme");
        listed(doc(FeedDoc.TYPE, "f", "ACME", null), doc(PipelineDoc.TYPE, "cef", "ACME-V1.0-CEF", null),
                doc(XsltDoc.TYPE, "cx", "ACME-V1.0-CEF", "CEF"), doc(PipelineDoc.TYPE, "ref",
                        "ACME-V1.0-Reference", null));
        docs.facts.stages.put("cef", PipelineShapes.classify(Map.of("kafka", "StandardKafkaProducer", "xslt",
                "XSLTFilter", "parser", "XMLParser"), Map.of(), Map.of(), () -> false).stage());
        docs.facts.stages.put("ref", "loader");

        assertThat(String.valueOf(review(Map.of("Feed", "/Feeds/Acme")).get("layout")))
                .contains("├── CEF/  (new)\n│   └── V1.0/  (new)\n│       ├── ACME-V1.0-CEF  (Pipeline)\n"
                          + "│       └── ACME-V1.0-CEF  (XSLT)\n")
                .contains("└── Reference/  (new)\n    └── V1.0/  (new)\n        └── ACME-V1.0-Reference  (Pipeline)");
    }

    @Test
    void aBuildOnAnExistingFeedLeavesItsTestFeedInTheWorkspace() {
        // Onboarding from a feed already in Stroom, the agent copies records into a test feed (named like any other),
        // and promotion must not make it production with the pipeline's filter selecting it.
        exists("System/Feeds/Acme");
        listed(doc(FeedDoc.TYPE, "f", "ACME-COPY", null), doc(PipelineDoc.TYPE, "ev", "ACME-Events", "Events"));
        docs.facts.sources = List.of("ACME");

        assertThat(String.valueOf(review(Map.of("Feed", "System/Feeds/Acme", "Pipeline", "System/Feeds/Acme"))
                .get("layout"))).contains("Left in the workspace: ACME-COPY (Feed)");
        // Promoted when the user gives it a folder of its own (a new version of the feed, say).
        assertThat(String.valueOf(review(Map.of("f", "System/Feeds/Acme", "Pipeline", "System/Feeds/Acme"))
                .get("layout"))).doesNotContain("Left in the workspace");
    }

    @Test
    void theBuildsTestFeedIsNeverPromotedWhateverTheDestinationsSay() {
        // The build's test feed must not be in the layout (under Events), or the agent asks the user whether to
        // promote it.
        exists("System/Feeds/Acme");
        listed(doc(FeedDoc.TYPE, "t", "ACME" + OutputFeeds.TEST_FEED, "Events"), doc(PipelineDoc.TYPE, "ev",
                "ACME-Events", "Events"));

        final String layout = String.valueOf(review(Map.of("t", "System/Feeds/Acme", "Feed", "System/Feeds/Acme",
                "Pipeline", "System/Feeds/Acme")).get("layout"));

        assertThat(layout).doesNotContain("ACME-MCP-TEST  (Feed)")
                .contains("Left in the workspace: ACME-MCP-TEST (Feed)")
                .endsWith("The build's test feed ACME-MCP-TEST stays in the build's workspace: it holds only the "
                          + "sample's Events and is never promoted.");
    }

    @Test
    void aSourceDirectlyInAParentOfSourcesGetsAFolderOfItsOwn() {
        // The feed sits directly in /Feeds, its siblings each in a folder of their own: the registry must not go to
        // /Feeds/<feed>, the output feed and notes to /Feeds, and the rest to /Feeds/Events and /Feeds/Indexing, role
        // folders every source would share.
        final BuildWorld.Node feeds = world.folder("System/Feeds");
        world.add(FeedDoc.TYPE, "NETSKOPE", world.folder("System/Feeds/Netskope").uuid, "n");
        world.add(FeedDoc.TYPE, "AZURE", feeds.uuid, "az");
        Mockito.when(docs.pipelineIndex.named(FeedDoc.TYPE, "AZURE", 20))
                .thenReturn(List.of(new DocRef(FeedDoc.TYPE, "az", "AZURE")));
        docs.facts.sources = List.of("AZURE");
        listed(doc(FeedDoc.TYPE, "t", "AZURE" + OutputFeeds.TEST_FEED, null),
                doc(PipelineDoc.TYPE, "ev", "AZURE Messaging", "Events"),
                doc(XsltDoc.TYPE, "x", "AZURE Messaging", "Events"),
                doc(PipelineDoc.TYPE, "ix", "AZURE Messaging Indexing", "Indexing"),
                doc(DocumentationDoc.TYPE, "r", "AZURE - Source types", null),
                doc(DocumentationDoc.TYPE, "sn", "azure - Source notes", null));
        final String expected = "System/Feeds/AZURE/  (new)\n"
                                + "├── Events/  (new)\n"
                                + "│   └── V1.0/  (new)\n"
                                + "│       ├── AZURE Messaging  (Pipeline)\n"
                                + "│       └── AZURE Messaging  (XSLT)\n"
                                + "├── Indexing/  (new)\n"
                                + "│   └── V1.0/  (new)\n"
                                + "│       └── AZURE Messaging Indexing  (Pipeline)\n"
                                + "├── AZURE - Source types  (Documentation)\n"
                                + "└── azure - Source notes  (Documentation)";

        // The parent of the sources given by type, as the agent gave it: a folder of the source's own in it.
        assertThat(String.valueOf(review(Map.of("Pipeline", "/Feeds", "XSLT", "/Feeds")).get("layout")))
                .startsWith(expected);
        // None given: each role's documents laid out under the source's own folder all the same (a default layout,
        // shown for the user to change).
        assertThat(String.valueOf(review(Map.of()).get("layout"))).startsWith(expected);
        // A folder given for one document is where it goes, as given.
        assertThat(String.valueOf(review(Map.of("Pipeline", "/Feeds", "XSLT", "/Feeds", "ix",
                "/Feeds/Elsewhere")).get("layout")))
                .contains("Elsewhere/");
    }

    @Test
    void anAggregatedFeedsGroupGetsAFolderOfItsOwnBesideTheFeedsSharedDocuments() {
        // <feed>/<group>/<role>, the group's XSLT with its pipeline (seen at the feed's folder
        // beside the common module and helpers), the feed's shared documents beside the feed.
        final String feed = "Azure-Audit-V1.0-EVENTS";
        final BuildWorld.Node feeds = world.folder("System/Feeds");
        world.add(FeedDoc.TYPE, "NETSKOPE", world.folder("System/Feeds/Netskope").uuid, "n");
        world.add(FeedDoc.TYPE, feed, feeds.uuid, "az");
        Mockito.when(docs.pipelineIndex.named(FeedDoc.TYPE, feed, 20))
                .thenReturn(List.of(new DocRef(FeedDoc.TYPE, "az", feed)));
        docs.facts.sources = List.of(feed);
        module("gx", feed + " M365 Messaging", "group", "M365 Messaging");
        module("cx", feed + " - Common", "common", null);
        module("hx", feed + " - Helpers", "helpers", null);
        world.inBuild(BUILD, FeedDoc.TYPE, feed + OutputFeeds.TEST_FEED, "t");
        final DocRef output = world.inBuild(BUILD, FeedDoc.TYPE, "AZURE-M365-MESSAGING-EVENTS", "of");
        world.records().update(BUILD, output, entry -> entry.put(BuildFeeds.GROUP_OUTPUT, "M365 Messaging"));
        world.inBuild(BUILD, DashboardDoc.TYPE, "Azure M365 Messaging overview", "dash");
        world.docs.put("dash", DashboardDoc.builder().uuid("dash").name("Azure M365 Messaging overview").version("v0")
                .dashboardConfig(DashboardConfig.builder().components(List.of(ComponentConfig.builder()
                        .type("query").id("query").name("Query")
                        .settings(QueryComponentSettings.builder()
                                .dataSource(new DocRef(ElasticIndexDoc.TYPE, "ei")).build())
                        .build())).build())
                .build());
        listed(doc(FeedDoc.TYPE, "t", feed + OutputFeeds.TEST_FEED, null),
                doc(FeedDoc.TYPE, "of", "AZURE-M365-MESSAGING-EVENTS", null),
                doc(XsltDoc.TYPE, "gx", feed + " M365 Messaging", "Events"),
                doc(XsltDoc.TYPE, "cx", feed + " - Common", "Events"),
                doc(XsltDoc.TYPE, "hx", feed + " - Helpers", "Events"),
                doc(PipelineDoc.TYPE, "ev", "Azure M365 Messaging", "Events"),
                doc(DocumentationDoc.TYPE, "evd", "Azure M365 Messaging", "Events"),
                doc(ElasticIndexDoc.TYPE, "ei", "Azure M365 Messaging Index", "Indexing"),
                doc(DocumentationDoc.TYPE, "eid", "Azure M365 Messaging Index", "Indexing"),
                doc(PipelineDoc.TYPE, "ix", "Azure M365 Messaging Indexing", "Indexing"),
                doc(XsltDoc.TYPE, "ixx", "Azure M365 Messaging Indexing", "Indexing"),
                doc(DocumentationDoc.TYPE, "ixd", "Azure M365 Messaging Indexing", "Indexing"),
                doc(DashboardDoc.TYPE, "dash", "Azure M365 Messaging overview", "Indexing"),
                doc(DocumentationDoc.TYPE, "r", feed + " - Source types", null),
                doc(DocumentationDoc.TYPE, "sn", feed + " - Source notes", null));
        final Map<String, Object> destinations = Map.of("Pipeline", "/Feeds", "XSLT", "/Feeds", "ElasticIndex",
                "/Feeds", "Documentation", "/Feeds", "Dashboard", "/Feeds");

        assertThat(review(destinations).get("layout")).isEqualTo(
                "System/Feeds/Azure-Audit-V1.0-EVENTS/  (new)\n"
                + "├── M365 Messaging/  (new)\n"
                + "│   ├── AZURE-M365-MESSAGING-EVENTS  (Feed)\n"
                + "│   ├── Events/  (new)\n"
                + "│   │   └── V1.0/  (new)\n"
                + "│   │       ├── Azure M365 Messaging  (Documentation)\n"
                + "│   │       ├── Azure M365 Messaging  (Pipeline)\n"
                + "│   │       └── Azure-Audit-V1.0-EVENTS M365 Messaging  (XSLT)\n"
                + "│   └── Indexing/  (new)\n"
                + "│       └── V1.0/  (new)\n"
                + "│           ├── Azure M365 Messaging Index  (Documentation)\n"
                + "│           ├── Azure M365 Messaging Index  (ElasticIndex)\n"
                + "│           ├── Azure M365 Messaging Indexing  (Documentation)\n"
                + "│           ├── Azure M365 Messaging Indexing  (Pipeline)\n"
                + "│           ├── Azure M365 Messaging Indexing  (XSLT)\n"
                + "│           └── Azure M365 Messaging overview  (Dashboard)\n"
                + "├── Common/  (new)\n"
                + "│   └── V1.0/  (new)\n"
                + "│       └── Azure-Audit-V1.0-EVENTS - Common  (XSLT)\n"
                + "├── Helpers/  (new)\n"
                + "│   └── V1.0/  (new)\n"
                + "│       └── Azure-Audit-V1.0-EVENTS - Helpers  (XSLT)\n"
                + "├── Azure-Audit-V1.0-EVENTS - Source notes  (Documentation)\n"
                + "└── Azure-Audit-V1.0-EVENTS - Source types  (Documentation)\n\n"
                + "Where each kind of document goes:\n"
                + "- Events: System/Feeds/Azure-Audit-V1.0-EVENTS/M365 Messaging/Events/V1.0 (proposed: the "
                + "feed's own location)\n"
                + "- Indexing: System/Feeds/Azure-Audit-V1.0-EVENTS/M365 Messaging/Indexing/V1.0 (proposed: the "
                + "feed's own location)\n\n"
                + "Pipeline 'Azure M365 Messaging' has no version in its name (e.g. -V1.0-): placed in V1.0.\n"
                + "Pipeline 'Azure M365 Messaging Indexing' has no version in its name (e.g. -V1.0-): placed in "
                + "V1.0.\n\n"
                + "Tidy-up after promotion (you can untick it in the approval):\n"
                + "- test feed 'Azure-Audit-V1.0-EVENTS-MCP-TEST': it has no streams; the feed deleted");
        // A role's location elsewhere: <root>/<feed>/<group>/<version>, the shared modules still under the feed.
        final Map<String, Object> elsewhere = new LinkedHashMap<>(destinations);
        elsewhere.put("Indexing", "/Elastic Indices");
        assertThat(String.valueOf(review(elsewhere).get("layout")))
                .contains("Elastic Indices/  (new)\n    └── Azure-Audit-V1.0-EVENTS/  (new)\n"
                          + "        └── M365 Messaging/  (new)\n            └── V1.0/  (new)\n")
                .contains("├── Common/  (new)\n");
    }

    @Test
    void aPipelinesDocumentationGoesWhereThePipelineGoesWhenGivenByUuid() {
        // A pipeline given a folder by uuid (a parent of sources): its Documentation goes beside it, not by type into
        // the source's own folder.
        final BuildWorld.Node feeds = world.folder("System/Feeds");
        world.add(FeedDoc.TYPE, "NETSKOPE", world.folder("System/Feeds/Netskope").uuid, "n");
        world.add(FeedDoc.TYPE, "AZURE", feeds.uuid, "az");
        Mockito.when(docs.pipelineIndex.named(FeedDoc.TYPE, "AZURE", 20))
                .thenReturn(List.of(new DocRef(FeedDoc.TYPE, "az", "AZURE")));
        docs.facts.sources = List.of("AZURE");
        listed(doc(PipelineDoc.TYPE, "ev", "AZURE Messaging", "Events"),
                doc(DocumentationDoc.TYPE, "d", "AZURE Messaging", "Events"),
                doc(PipelineDoc.TYPE, "ix", "AZURE Messaging Indexing", "Indexing"),
                doc(DocumentationDoc.TYPE, "di", "AZURE Messaging Indexing", "Indexing"));

        final String layout = String.valueOf(review(Map.of("ev", "/Feeds", "Pipeline", "/Feeds",
                "Documentation", "/Feeds")).get("layout"));

        assertThat(layout).startsWith("System/Feeds/\n"
                                      + "├── AZURE Messaging  (Documentation)\n"
                                      + "├── AZURE Messaging  (Pipeline)\n"
                                      + "└── AZURE/  (new)\n"
                                      + "    └── Indexing/  (new)\n"
                                      + "        └── V1.0/  (new)\n"
                                      + "            ├── AZURE Messaging Indexing  (Documentation)\n"
                                      + "            └── AZURE Messaging Indexing  (Pipeline)\n\n");
    }

    @Test
    void aDashboardOnAnIndexFromElsewhereGoesWithTheBuildsIndexingPipeline() {
        // A new indexing version searched through the existing index doc; a dashboard of its own (not its verification
        // dashboard, which is tidied up with the test data) needs a place.
        world.add(PipelineDoc.TYPE, "ACME-V1-Indexing", world.folder("System/Indices/Acme").uuid, "v1");
        exists("System/Indices/Acme/V2");
        final Map<String, Object> indexing = doc(PipelineDoc.TYPE, "ix", "ACME-V2-Indexing", "Indexing");
        indexing.put("version_of", "v1");
        listed(doc(DashboardDoc.TYPE, "dash", "ACME overview", "Indexing"), indexing);
        final DocRef dashboard = world.inBuild(BUILD, DashboardDoc.TYPE, "ACME overview", "dash");
        world.docs.put(dashboard.getUuid(), DashboardDoc.builder().uuid("dash").name("ACME overview").version("v0")
                .dashboardConfig(DashboardConfig.builder().components(List.of(ComponentConfig.builder()
                        .type("query").id("query").name("Query")
                        .settings(QueryComponentSettings.builder()
                                .dataSource(new DocRef(ElasticIndexDoc.TYPE, "prod-index")).build())
                        .build())).build())
                .build());
        docs.facts.stages.put("ix", "indexing");

        // The predecessor alone in its feed's folder: the new version in a role folder there.
        assertThat(review(Map.of()).get("layout")).isEqualTo("System/Indices/Acme/Indexing/V2/  (new)\n"
                                                             + "├── ACME overview  (Dashboard)\n"
                                                             + "└── ACME-V2-Indexing  (Pipeline)");
    }

    @Test
    void aBuildOfOneRoleStillGetsItsRoleFolder() {
        // Role folders always, even when one role moves (otherwise where a version's documents go depends on what
        // else the build holds).
        exists("System/Docs");
        listed(doc(DocumentationDoc.TYPE, "d", "ACME-V1.0-Indexing", "Indexing"), doc(PipelineDoc.TYPE, "ix",
                "ACME-V1.0-Indexing", "Indexing"));

        final Map<String, Object> shown = review(Map.of("Documentation", "System/Docs", "Pipeline", "System/Docs"));

        assertThat(String.valueOf(shown.get("layout"))).startsWith("System/Docs/Indexing/V1.0/  (new)\n"
                                                                   + "├── ACME-V1.0-Indexing  (Documentation)\n"
                                                                   + "└── ACME-V1.0-Indexing  (Pipeline)");
    }

    @Test
    void aBuildWithNoDocumentsIsRefused() {
        world.guard().buildFolder("bb");

        assertThat(docs.refusal(tool, BuildToolCalls.context(), "{\"build\": \"bb\"}"))
                .isEqualTo("Build 'bb' has no documents");
    }

    @Test
    void aPipelinesDocumentationFollowsThePipelinePromotedWithIt() {
        listed(doc(PipelineDoc.TYPE, "p", "ACME-Events", null), doc(DocumentationDoc.TYPE, "d", "ACME-Events",
                null));

        final Map<String, Object> shown = review(Map.of("Pipeline", "System/Feeds/Acme"));

        // Every doc had a destination: on to the folders, to be made.
        assertThat(shown.get("layout")).isEqualTo("System/Feeds/Acme/  (new)\n"
                                                  + "├── ACME-Events  (Documentation)\n"
                                                  + "└── ACME-Events  (Pipeline)");
    }

    @Test
    void theSourcesNotesAndReferenceDocsGoBesideTheFeed() {
        // As TestE2eSourceDocs has it: promoted beside the feed, where later work on it looks.
        exists("System/Feeds/Acme");
        listed(doc(FeedDoc.TYPE, "f", "ACME-DIR", null), doc(DocumentationDoc.TYPE, "n",
                "ACME-DIR - Source notes", null), doc(DocumentationDoc.TYPE, "r",
                "ACME-DIR - Reference - audit log reference", null));

        assertThat(review(Map.of("Feed", "System/Feeds/Acme")).get("layout"))
                .isEqualTo("System/Feeds/Acme/\n"
                           + "├── ACME-DIR  (Feed)\n"
                           + "├── ACME-DIR - Reference - audit log reference  (Documentation)\n"
                           + "└── ACME-DIR - Source notes  (Documentation)");
    }

    @Test
    void theSurveyDocStaysInTheBuildAndTheRegistryGoesBesideTheFeed() {
        // The survey doc always stays in the build, unasked; the registry goes beside the feed.
        exists("System/Feeds/Acme");
        listed(doc(FeedDoc.TYPE, "f", "ACME-DIR", null), doc(DocumentationDoc.TYPE, "s", "ACME-DIR - Survey", null),
                doc(DocumentationDoc.TYPE, "r", "ACME-DIR - Source types", null));

        final Map<String, Object> shown = review(Map.of("Feed", "System/Feeds/Acme"));

        assertThat(shown.get("layout")).isEqualTo("System/Feeds/Acme/\n"
                                                  + "├── ACME-DIR  (Feed)\n"
                                                  + "└── ACME-DIR - Source types  (Documentation)\n\n"
                                                  + "Left in the workspace: ACME-DIR - Survey (Documentation)");
        assertThat(shown).doesNotContainKey("registries");
    }

    @Test
    void aDocumentCanBeKeptInTheWorkspaceRatherThanPromoted() {
        // A test feed made while fixing errors must have somewhere to go but production, or the agent never promotes
        // the fix.
        exists("System/Feeds/Acme");
        listed(doc(PipelineDoc.TYPE, "p", "ACME-Events", null), doc(FeedDoc.TYPE, "f", "ACME-TEST", null));

        final Map<String, Object> shown = call(Map.of("Pipeline", "System/Feeds/Acme", "f", "keep"), null);

        // First the layout, a tree for the chat (a list in a form is hard to read).
        assertThat(shown).containsEntry("status", "needs_review").containsEntry("layout", "System/Feeds/Acme/\n└── "
                                                                                          + "ACME-Events  "
                                                                                          + "(Pipeline)\n\nLeft in the "
                                                                                          + "workspace: ACME-TEST "
                                                                                          + "(Feed)");
        // The same folder, written as Stroom's own folder tools write it.
        final Map<String, Object> gate = approvalForm(Map.of("Pipeline", "/Feeds/Acme", "f", "keep"),
                shown.get("review_id"));

        assertThat(gate).containsEntry("status", "needs_approval");
        // Bound to the layout shown, which shows its folders: nothing listed again under it, nor the review id, which
        // meant nothing to the user (the approval is bound to it unseen).
        final Map<?, ?> asked = (Map<?, ?>) gate.get("details");
        assertThat(asked).isEmpty();
    }

    @Test
    void theLayoutCantBeSkippedOnlyReviewedAsShown() {
        // reviewed=true on promote_build's first call must not let the user approve a form whose layout was never
        // shown in the chat.
        listed(doc(PipelineDoc.TYPE, "p", "ACME-Events", null));

        final Map<String, Object> upFront = call(Map.of("Pipeline", "/Feeds/Acme"), true);

        assertThat(upFront).containsEntry("status", "needs_review");
        assertThat(String.valueOf(upFront.get("hint"))).contains("true is not one");
        // Another layout since (the user moved it): reviewed again, not approved on the first one's id.
        final Map<String, Object> moved = call(Map.of("Pipeline", "/Feeds/Elsewhere"), upFront.get("review_id"));
        assertThat(moved).containsEntry("status", "needs_review");
        assertThat(moved.get("review_id")).isNotEqualTo(upFront.get("review_id"));
        assertThat(String.valueOf(moved.get("hint"))).contains("changed since");
        assertThat(approvalForm(Map.of("Pipeline", "/Feeds/Elsewhere"), moved.get("review_id")))
                .containsEntry("status", "needs_approval");
    }

    @Test
    void aLayoutShownInTheChatAndUnchangedIsApprovedWithoutItsReviewId() {
        // The layout shown, the user says "confirmed": the agent must not have to search the chat's history for its
        // review_id before promote_build takes it.
        listed(doc(PipelineDoc.TYPE, "p", "ACME-Events", null));
        final SessionWorkspace workspace = memoryWorkspace();
        final Map<String, Object> destinations = Map.of("Pipeline", "/Feeds/Acme");

        final Map<String, Object> shown = docs.call(tool, inChat(UserQuestions.NONE, workspace),
                DocumentationWorld.args(args(destinations, null)));
        assertThat(shown).containsEntry("status", "needs_review");

        // reviewed left out: the layout shown, unchanged, goes to the short approval form.
        final BuildToolCalls.FormUser user = BuildToolCalls.declining();
        assertThat(docs.refusal(tool, inChat(user, workspace), DocumentationWorld.args(args(destinations, null))))
                .startsWith("The user did not agree to: Promote build");
        assertThat(user.forms()).hasSize(1);

        // Changed since (another folder): shown again, saying so.
        final Map<String, Object> moved = docs.call(tool, inChat(UserQuestions.NONE, workspace),
                DocumentationWorld.args(args(Map.of("Pipeline", "/Feeds/Elsewhere"), null)));
        assertThat(moved).containsEntry("status", "needs_review");
        assertThat(String.valueOf(moved.get("hint"))).contains("has changed since: show this",
                String.valueOf(shown.get("review_id")));
    }

    @Test
    void everyDocumentWithoutADestinationIsNamedAtOnce() {
        // Otherwise the Dashboard's, then the TextConverter's, a failed call each.
        listed(doc(PipelineDoc.TYPE, "p", "ACME-Events", null), doc(DashboardDoc.TYPE, "d", "ACME overview", null),
                doc(TextConverterDoc.TYPE, "t", "ACME wrapper", null));

        final String said = docs.refusal(tool, BuildToolCalls.context(), DocumentationWorld.args(Map.of("build",
                BUILD, "destinations", Map.of("XSLT", "Feeds/Acme"))));

        assertThat(said).contains("Pipeline 'ACME-Events' (p); Dashboard 'ACME overview' (d); TextConverter 'ACME "
                                  + "wrapper' (t)")
                .contains("by type (Dashboard, Pipeline, TextConverter")
                .contains("'keep'")
                .endsWith("Nothing was changed.");
    }

    @Test
    void documentationTheBuildsOwnChangeLeftBehindHoldsPromotionUpAndAHandEditOnlyWarns() {
        // As TestE2ePlanWalk has it: written before the build's change, the documentation holds promotion up,
        // naming the call; after a hand edit of the XSLT, it is a warning in the approval.
        exists("System/Feeds/Acme");
        listed(doc(PipelineDoc.TYPE, "p", "ACME-Events", null));
        final String stale = "Pipeline 'ACME-Events': the documentation's Field mapping predates the current mapping "
                             + "or XSLT (write_documentation build=<this build> pipeline_uuid='p' "
                             + "stream_ids=<its sample streams> change=<what changed>)";
        docs.facts.checks = List.of(stale + BuildChecks.BLOCKS);

        assertThat(docs.refusal(tool, BuildToolCalls.context(), DocumentationWorld.args(Map.of("build", BUILD,
                "destinations", Map.of("Pipeline", "/Feeds/Acme")))))
                .startsWith("Not promoted: " + stale)
                .contains("once promoted, the pipeline's documentation can only change through a working copy");

        docs.facts.checks = List.of(stale);
        final Map<String, Object> shown = call(Map.of("Pipeline", "/Feeds/Acme"), null);
        assertThat(shown.get("warnings")).isEqualTo(List.of(stale));
        final Map<String, Object> gate = approvalForm(Map.of("Pipeline", "/Feeds/Acme"), shown.get("review_id"));
        // Bound to the layout shown, its details shown first too.
        assertThat(String.valueOf(((Map<?, ?>) gate.get("details")).get("warnings")))
                .containsIgnoringCase(stale.substring(0, 100));
    }

    @Test
    void aModuleEditedByHandIsAWarningInTheApprovalNeverHoldingPromotionUp() {
        // The checks before promotion say a module a pipeline imports that was
        // edited by hand (BuildChecks, from GeneratedDrift.moduleEdits); like any hand edit, it only warns.
        exists("System/Feeds/Acme");
        listed(doc(PipelineDoc.TYPE, "p", "ACME-Events", null));
        final String edited = "Pipeline 'ACME-Events': its imported module 'ACME - Common' was edited by hand in "
                              + "Stroom since the tools saved it (by john.smith, 2026-11-20): EventSource/Generator is "
                              + "now \"ACME by hand\" (was \"ACME\"). It runs as edited; a later build that adds to it "
                              + "asks the user whether to keep the edit (read into its mapping) or discard it";
        docs.facts.checks = List.of(edited);

        final Map<String, Object> shown = call(Map.of("Pipeline", "/Feeds/Acme"), null);

        assertThat(shown).doesNotContainKey("error");
        assertThat(shown.get("warnings")).isEqualTo(List.of(edited));
    }

    @Test
    void anUnchangedWorkingCopyIsShownAndReportedAsDiscardedNotUpdated() {
        // An unchanged working copy XSLT must not be listed "updated from its working copy" in the layout and
        // updated_in_place while promotion discards it unchanged.
        exists("System/Feeds/Acme");
        final String prodFolder = world.folder("System/Feeds/Acme").uuid;
        world.add(XsltDoc.TYPE, "ACME-XSLT", prodFolder, "x-prod");
        world.docs.put("x-prod", XsltDoc.builder().uuid("x-prod").name("ACME-XSLT").version("v0")
                .data(PLAIN_XSLT).build());
        world.inBuild(BUILD, PipelineDoc.TYPE, "ACME-Events", "p");
        world.inBuild(BUILD, DocumentationDoc.TYPE, "ACME-Events", "d");
        world.docs.put("d", ((DocumentationDoc) world.docs.get("d")).copy()
                .data(DocumentationVersions.withPending("# ACME-Events\n\nDoors.", "", "Created", "jane (agent)",
                        "", Instant.parse("2026-10-20T00:00:00Z"))).build());
        final DocRef copy = world.inBuild(BUILD, XsltDoc.TYPE, "ACME-XSLT", "x-copy");
        world.docs.put("x-copy", XsltDoc.builder().uuid("x-copy").name("ACME-XSLT").version("v0")
                .data(PLAIN_XSLT).build());
        world.records().update(BUILD, copy, entry -> entry.put("copy_of", "x-prod"));
        listed(doc(PipelineDoc.TYPE, "p", "ACME-Events", null), doc(DocumentationDoc.TYPE, "d", "ACME-Events", null));
        docs.facts.docs.add(FakeBuildFacts.doc(XsltDoc.TYPE, "x-copy", "ACME-XSLT", "working_copy_of", "x-prod"));
        final Map<String, Object> destinations = Map.of("Pipeline", "/Feeds/Acme");

        final Map<String, Object> shown = call(destinations, null);
        assertThat(String.valueOf(shown.get("layout"))).doesNotContain("updated from its working copy");

        final Map<String, Object> promoted = docs.call(tool, BuildToolCalls.answering(Map.of("value", true)),
                DocumentationWorld.args(args(destinations, shown.get("review_id"))));

        assertThat(promoted).doesNotContainKey("updated_in_place");
        assertThat(promoted.get("promoted")).asList().contains("discarded unchanged working copy XSLT 'ACME-XSLT'");
        assertThat(((XsltDoc) world.docs.get("x-prod")).getData()).isEqualTo(PLAIN_XSLT);
        assertThat(world.nodes).doesNotContainKey("x-copy");
    }

    @Test
    void aSourceTypeGroupsWorkingCopyOfTheFeedsNotesWritesBackOnlyItsOwnCatalogueAndTheSharedNotes() {
        exists("System/Feeds/Acme");
        final String prodFolder = world.folder("System/Feeds/Acme").uuid;
        world.add(DocumentationDoc.TYPE, "ACME - Source notes", prodFolder, "x-prod");
        world.docs.put("x-prod", DocumentationDoc.builder().uuid("x-prod").name("ACME - Source notes").version("v0")
                .data(groupNotes("Doors.", Map.of("Security", "Authenticate-Logon"))).build());
        world.inBuild(BUILD, PipelineDoc.TYPE, "ACME-Events", "p");
        // The working copy: the Security group's entry as carried in but changed since (it must not be written
        // back), the build's own Integration group's catalogue, and the shared notes written further.
        final Map<String, String> copied = new LinkedHashMap<>();
        copied.put("Security", "Stale-Type");
        copied.put("Integration", "Send-Message");
        final DocRef copy = world.inBuild(BUILD, DocumentationDoc.TYPE, "ACME - Source notes", "x-copy");
        world.docs.put("x-copy", DocumentationDoc.builder().uuid("x-copy").name("ACME - Source notes").version("v0")
                .data(groupNotes("Doors, documented further.", copied)).build());
        world.records().update(BUILD, copy, entry -> entry.put("copy_of", "x-prod"));
        final Map<String, Object> registry = new LinkedHashMap<>();
        registry.put("feed", "ACME");
        registry.put("scope", Map.of("build", BUILD, "group", "Integration", "source_types", List.of("Mail")));
        world.inBuild(BUILD, DocumentationDoc.TYPE, "ACME - Source types", "registry");
        world.docs.put("registry", DocumentationDoc.builder().uuid("registry").name("ACME - Source types")
                .version("v0").data(SourceTypeRegistry.render(registry)).build());
        listed(doc(PipelineDoc.TYPE, "p", "ACME-Events", null));
        docs.facts.docs.add(FakeBuildFacts.doc(DocumentationDoc.TYPE, "x-copy", "ACME - Source notes",
                "working_copy_of", "x-prod"));
        final Map<String, Object> destinations = Map.of("Pipeline", "/Feeds/Acme");
        final Map<String, Object> shown = call(destinations, null);

        final Map<String, Object> promoted = docs.call(tool, BuildToolCalls.answering(Map.of("value", true)),
                DocumentationWorld.args(args(destinations, shown.get("review_id"))));

        assertThat(promoted.get("promoted")).asList().anySatisfy(done -> assertThat(String.valueOf(done))
                .startsWith("wrote Documentation 'ACME - Source notes' back over"));
        final Map<String, Object> back = SourceNotes.readNotes(((DocumentationDoc) world.docs.get("x-prod"))
                .getData());
        assertThat(back).containsEntry("summary", "Doors, documented further.");
        assertThat(SourceNotes.catalogue(GroupCatalogues.view(back, "Security")).eventTypes())
                .extracting(EventType::typeId).containsExactly("Authenticate-Logon");
        assertThat(SourceNotes.catalogue(GroupCatalogues.view(back, "Integration")).eventTypes())
                .extracting(EventType::typeId).containsExactly("Send-Message");
        assertThat(((DocumentationDoc) world.docs.get("x-prod")).getData()).contains(
                "## Event types: source type group 'Security'", "Authenticate-Logon")
                .doesNotContain("Stale-Type");
    }

    @Test
    void promotionMovesTheBuildIntoPlaceAndWritesItsWorkingCopiesBackAfterABackup() {
        exists("System/Feeds/Acme");
        final String prodFolder = world.folder("System/Feeds/Acme").uuid;
        world.add(DocumentationDoc.TYPE, "ACME notes", prodFolder, "x-prod");
        world.docs.put("x-prod", DocumentationDoc.builder().uuid("x-prod").name("ACME notes").version("v0")
                .data(NOTES_V1).build());
        final DocRef pipeline = world.inBuild(BUILD, PipelineDoc.TYPE, "ACME-Events", "p");
        final DocRef documentation = world.inBuild(BUILD, DocumentationDoc.TYPE, "ACME-Events", "d");
        world.docs.put("d", ((DocumentationDoc) world.docs.get("d")).copy()
                .data(DocumentationVersions.withPending("# ACME-Events\n\nDoors.", "", "Created", "jane (agent)",
                        "", Instant.parse("2026-10-20T00:00:00Z"))).build());
        final DocRef copy = world.inBuild(BUILD, DocumentationDoc.TYPE, "ACME notes", "x-copy");
        world.docs.put("x-copy", DocumentationDoc.builder().uuid("x-copy").name("ACME notes").version("v0")
                .data(NOTES_V2).build());
        world.records().update(BUILD, copy, entry -> entry.put("copy_of", "x-prod"));
        listed(doc(PipelineDoc.TYPE, "p", "ACME-Events", null), doc(DocumentationDoc.TYPE, "d", "ACME-Events", null));
        docs.facts.docs.add(FakeBuildFacts.doc(DocumentationDoc.TYPE, "x-copy", "ACME notes", "working_copy_of",
                "x-prod"));
        final Map<String, Object> destinations = Map.of("Pipeline", "/Feeds/Acme");

        final Map<String, Object> shown = call(destinations, null);
        assertThat(shown.get("layout")).isEqualTo("System/Feeds/Acme/\n"
                                                  + "├── ACME notes  (Documentation: updated from its working copy, "
                                                  + "backed up first)\n"
                                                  + "├── ACME-Events  (Documentation)\n"
                                                  + "└── ACME-Events  (Pipeline)");
        assertThat(approvalForm(destinations, shown.get("review_id"))).containsEntry("status", "needs_approval");
        // Nothing changed until the user approves, which they can't without a form.
        assertThat(docs.refusal(tool, BuildToolCalls.context(), DocumentationWorld.args(args(destinations,
                shown.get("review_id"))))).startsWith("Not done: Promote build '" + BUILD + "': move its documents");
        assertThat(world.guard().buildOf(pipeline)).contains(BUILD);

        final Map<String, Object> promoted = docs.call(tool, BuildToolCalls.answering(Map.of("value", true)),
                DocumentationWorld.args(args(destinations, shown.get("review_id"))));

        // The layout as a tree in a code block, each document named with its kind, then its folder linked.
        assertThat(String.valueOf(promoted.get("table"))).contains("#### Where the build's documents went\n\n"
                                                                   + "```\nSystem/Feeds/Acme/\n"
                                                                   + "├── ACME notes (documentation, updated from its "
                                                                   + "working copy, backed up first)\n"
                                                                   + "├── ACME-Events (documentation)\n"
                                                                   + "└── ACME-Events (pipeline)\n```\n\n"
                                                                   + "Folders:\n\n- [System/Feeds/Acme]("
                                                                   + "?action=open-doc&docType=Folder&"
                                                                   + "docUuid=folder-2)")
                .contains("#### Updated in place\n\n- [documentation ACME notes](")
                .doesNotContain("- **[", "#### Folders");
        assertThat(promoted.get("promoted")).asList().contains(
                "recorded the build's changes as version 1 of documentation 'ACME-Events'",
                "wrote Documentation 'ACME notes' back over 'ACME notes' (backup kept)",
                "moved Pipeline 'ACME-Events' to System/Feeds/Acme",
                "moved Documentation 'ACME-Events' to System/Feeds/Acme",
                "removed the build's workspace folder and its build record, nothing else being left in it");
        // Moved into production: no longer the agent's to change, still known as the tools' own.
        assertThat(world.documentAccess.path(pipeline)).isEqualTo("/Feeds/Acme");
        assertThat(world.tags("p")).containsExactly(WriteGuard.GENERATED);
        assertThat(DocumentationVersions.rowsOf(world.body(documentation.getUuid()))).singleElement()
                .satisfies(row -> assertThat(row).containsEntry("version", "1").containsEntry("change", "Created"));
        // The working copy written back over its original, after a backup, then deleted.
        assertThat(((DocumentationDoc) world.docs.get("x-prod")).getData()).isEqualTo(NOTES_V2);
        assertThat(world.nodes).doesNotContainKey("x-copy");
        assertThat(world.nodes.values()).anySatisfy(node -> {
            assertThat(node.name).isEqualTo("ACME notes backup 20261022000000");
            assertThat(node.tags).contains(WriteGuard.GENERATED);
            assertThat(world.documentAccess.path(node.docRef())).isEqualTo("/MCP Workspace/backups");
        });
        assertThat(world.guard().buildFolder(BUILD, false)).isEmpty();
        // Each folder and each document updated in place a plain link, under the layout.
        assertThat(String.valueOf(promoted.get("table"))).contains("Folders:\n\n- [System/Feeds/Acme](")
                .contains("#### Updated in place\n\n- [documentation ACME notes](");
        // Over /mcp, whose sessions are no evidence, no standing instructions are offered.
        assertThat(promoted).doesNotContainKey("standing_instructions");
    }

    @Test
    void aChangedWorkingCopyOfAPromotedPipelinesCodeIsRefusedAtPromotion() {
        // A promoted pipeline and the code it runs change only by a new version. A build opened before keeps its
        // working copies: not written back, refused saying what to do.
        exists("System/Feeds/Acme");
        final String prodFolder = world.folder("System/Feeds/Acme").uuid;
        world.add(XsltDoc.TYPE, "ACME-XSLT", prodFolder, "x-prod");
        world.docs.put("x-prod", XsltDoc.builder().uuid("x-prod").name("ACME-XSLT").version("v0")
                .data("<xsl:stylesheet>plain-v1</xsl:stylesheet>").build());
        world.inBuild(BUILD, PipelineDoc.TYPE, "ACME-Events", "p");
        final DocRef copy = world.inBuild(BUILD, XsltDoc.TYPE, "ACME-XSLT", "x-copy");
        world.docs.put("x-copy", XsltDoc.builder().uuid("x-copy").name("ACME-XSLT").version("v0")
                .data("<xsl:stylesheet>plain-v2</xsl:stylesheet>").build());
        world.records().update(BUILD, copy, entry -> entry.put("copy_of", "x-prod"));
        listed(doc(PipelineDoc.TYPE, "p", "ACME-Events", null));
        docs.facts.docs.add(FakeBuildFacts.doc(XsltDoc.TYPE, "x-copy", "ACME-XSLT", "working_copy_of", "x-prod"));

        assertThat(docs.refusal(tool, BuildToolCalls.context(), DocumentationWorld.args(args(Map.of("Pipeline",
                "/Feeds/Acme"), null))))
                .contains("XSLT 'ACME-XSLT' is a working copy of a promoted pipeline's code")
                .contains("make a new version")
                .contains("Nothing was changed");
        assertThat(((XsltDoc) world.docs.get("x-prod")).getData())
                .isEqualTo("<xsl:stylesheet>plain-v1</xsl:stylesheet>");
    }

    @Test
    void theApprovalNamesAnOriginalChangedSinceItWasCopiedWhoChangedItWhenAndItsBackup() {
        // A production original changed since its working copy was taken is
        // overwritten after its backup, said in the approval the user confirms anyway, never asked on its own.
        final Map<String, Object> destinations = workingCopyOfAChangedOriginal();
        final BuildToolCalls.FormUser user = BuildToolCalls.declining();

        assertThat(docs.refusal(tool, user.context(), DocumentationWorld.args(args(destinations, null))))
                .startsWith("The user did not agree to: Promote build");
        final Map<String, Object> shown = review(destinations);

        final String said = "Documentation 'ACME notes' was changed in production by john.smith on 2026-10-21 "
                            + "09:30 UTC since it was copied: it is overwritten, its earlier version kept as a "
                            + "backup in System/" + BuildWorld.WORKSPACE + "/backups ('ACME notes backup <date and "
                            + "time>')";
        assertThat(shown.get("changed_in_production")).isEqualTo(List.of(said));
        assertThat(String.valueOf(shown.get("hint"))).contains("Say the changed_in_production too");
        // The approval is the only form, its details shown first in full.
        assertThat(user.shown()).singleElement().isEqualTo("Promote build '" + BUILD + "': move its documents into the "
                + "folders shown above and create its processing filters (turned off)\n" + Consent.DETAILS_ABOVE);
        assertThat(user.seen()).singleElement().asString().contains(said);
        // Declined: nothing promoted, production as it was.
        assertThat(((DocumentationDoc) world.docs.get("x-prod")).getData()).isEqualTo(NOTES_BY_HAND);
        assertThat(world.nodes).containsKey("x-copy");
    }

    @Test
    void anOriginalChangedSinceItWasCopiedIsOverwrittenAfterItsBackupNothingElseAsked() {
        final Map<String, Object> destinations = workingCopyOfAChangedOriginal();
        final BuildToolCalls.FormUser user = BuildToolCalls.user(Map.of("value", true));

        final Map<String, Object> shown = review(destinations);
        assertThat(String.valueOf(shown.get("layout"))).contains("ACME notes  (Documentation: updated from its "
                                                                 + "working copy, backed up first)");
        final Map<String, Object> promoted = promote(user, destinations);

        assertThat(user.shown()).singleElement().satisfies(form -> assertThat(form).startsWith("Promote build"));
        assertThat(promoted.get("promoted")).asList()
                .contains("wrote Documentation 'ACME notes' back over 'ACME notes' (backup kept)");
        assertThat(((DocumentationDoc) world.docs.get("x-prod")).getData()).isEqualTo(NOTES_V2);
        assertThat(world.nodes).doesNotContainKey("x-copy");
        // The production edit survives in its backup.
        assertThat(world.nodes.values()).anySatisfy(node -> {
            assertThat(node.name).startsWith("ACME notes backup ");
            assertThat(world.documentAccess.path(node.docRef())).isEqualTo("/" + BuildWorld.WORKSPACE + "/backups");
            assertThat(((DocumentationDoc) world.docs.get(node.uuid)).getData()).isEqualTo(NOTES_BY_HAND);
        });
    }

    @Test
    void changedOriginalsIsNoLongerAnArgumentAndKeepIsNotHonoured() {
        // The old answer in the chat: not an argument any more (the call guard drops it as unknown), so it can't
        // keep production from the overwrite the approval says.
        assertThat(tool.definition().toString()).doesNotContain("changed_originals");
        final Map<String, Object> destinations = workingCopyOfAChangedOriginal();
        final BuildToolCalls.FormUser user = BuildToolCalls.user(Map.of("value", true));
        final Map<String, Object> withAnswer = args(destinations, null);
        withAnswer.put("changed_originals", Map.of("x-copy", "keep"));

        docs.call(tool, user.context(), DocumentationWorld.args(withAnswer));

        assertThat(((DocumentationDoc) world.docs.get("x-prod")).getData()).isEqualTo(NOTES_V2);
    }

    @Test
    void aBackupThatIsNotMadeStopsTheWriteBack() {
        // Production is only ever overwritten with its earlier version kept.
        final Map<String, Object> destinations = workingCopyOfAChangedOriginal();
        final BuildToolCalls.FormUser user = BuildToolCalls.user(Map.of("value", true));
        Mockito.when(world.explorerService.copy(any(), any(), Mockito.anyBoolean(), any(),
                any(PermissionInheritance.class))).thenReturn(null);

        assertThat(docs.refusal(tool, user.context(), DocumentationWorld.args(args(destinations, null))))
                .contains("wasn't backed up to System/" + BuildWorld.WORKSPACE + "/backups, so it wasn't "
                          + "overwritten");
        assertThat(((DocumentationDoc) world.docs.get("x-prod")).getData()).isEqualTo(NOTES_BY_HAND);
        assertThat(world.nodes).containsKey("x-copy");
    }

    @Test
    void aWorkingCopyOverAnUnchangedOriginalAsksNothingMore() {
        final Map<String, Object> destinations = workingCopyOfAChangedOriginal();
        // As it was when copied.
        world.docs.put("x-prod", ((DocumentationDoc) world.docs.get("x-prod")).copy().version("v0").build());
        final BuildToolCalls.FormUser user = BuildToolCalls.user(Map.of("value", true));

        final Map<String, Object> shown = review(destinations);
        promote(user, destinations);

        assertThat(shown).doesNotContainKey("changed_in_production");
        assertThat(user.shown()).noneMatch(form -> form.contains("was changed in production"));
        assertThat(((DocumentationDoc) world.docs.get("x-prod")).getData()).isEqualTo(NOTES_V2);
    }

    @Test
    void aWorkingCopyWithNoCopiedVersionSaysItsOriginalMayHaveChangedAndIsStillWrittenBack() {
        // Before, a copy whose record held no copied version (an older build's) was said nothing of, so a hand
        // edit in production was overwritten without the approval saying so.
        final Map<String, Object> destinations = workingCopyOfAChangedOriginal();
        world.records().update(BUILD, new DocRef(DocumentationDoc.TYPE, "x-copy", "ACME notes"),
                entry -> entry.remove(BuildRecords.COPY_OF_VERSION));
        final BuildToolCalls.FormUser user = BuildToolCalls.user(Map.of("value", true));

        final Map<String, Object> shown = review(destinations);
        promote(user, destinations);

        final String said = "Documentation 'ACME notes' may have been changed in production since it was copied "
                            + "(the version it was copied at wasn't recorded, so it can't be checked): it is "
                            + "overwritten, its earlier version kept as a backup in System/" + BuildWorld.WORKSPACE
                            + "/backups ('ACME notes backup <date and time>')";
        assertThat(shown.get("changed_in_production")).isEqualTo(List.of(said));
        assertThat(user.seen()).singleElement().asString().contains(said);
        // What is promoted and the backup are as for any write-back.
        assertThat(((DocumentationDoc) world.docs.get("x-prod")).getData()).isEqualTo(NOTES_V2);
        assertThat(world.nodes.values()).anySatisfy(node -> {
            assertThat(node.name).startsWith("ACME notes backup ");
            assertThat(((DocumentationDoc) world.docs.get(node.uuid)).getData()).isEqualTo(NOTES_BY_HAND);
        });
    }

    // A build whose working copy of production Documentation 'ACME notes' (copied at version v0) is v2, while
    // production was edited by hand since (v1, by john.smith on 2026-10-21 09:30): the destinations to promote it
    // with.
    private Map<String, Object> workingCopyOfAChangedOriginal() {
        exists("System/Feeds/Acme");
        final String prodFolder = world.folder("System/Feeds/Acme").uuid;
        world.add(DocumentationDoc.TYPE, "ACME notes", prodFolder, "x-prod");
        world.docs.put("x-prod", DocumentationDoc.builder().uuid("x-prod").name("ACME notes").version("v1")
                .updateUser("john.smith").updateTimeMs(Instant.parse("2026-10-21T09:30:00Z").toEpochMilli())
                .data(NOTES_BY_HAND).build());
        world.inBuild(BUILD, PipelineDoc.TYPE, "ACME-Events", "p");
        final DocRef documentation = world.inBuild(BUILD, DocumentationDoc.TYPE, "ACME-Events", "d");
        world.docs.put("d", ((DocumentationDoc) world.docs.get("d")).copy()
                .data(DocumentationVersions.withPending("# ACME-Events\n\nDoors.", "", "Created", "jane (agent)",
                        "", Instant.parse("2026-10-20T00:00:00Z"))).build());
        final DocRef copy = world.inBuild(BUILD, DocumentationDoc.TYPE, "ACME notes", "x-copy");
        world.docs.put("x-copy", DocumentationDoc.builder().uuid("x-copy").name("ACME notes").version("v0")
                .data(NOTES_V2).build());
        world.records().update(BUILD, copy, entry -> {
            entry.put("copy_of", "x-prod");
            entry.put(BuildRecords.COPY_OF_VERSION, "v0");
        });
        listed(doc(PipelineDoc.TYPE, "p", "ACME-Events", null), doc(DocumentationDoc.TYPE, "d", "ACME-Events", null));
        docs.facts.docs.add(FakeBuildFacts.doc(DocumentationDoc.TYPE, "x-copy", "ACME notes", "working_copy_of",
                "x-prod"));
        assertThat(documentation).isNotNull();
        return Map.of("Pipeline", "/Feeds/Acme");
    }

    @Test
    void theTidyUpIsListedInTheReviewAndOnByDefaultInTheApproval() {
        // The review lists everything the tidy-up will do; the approval refers to it and offers it as a choice,
        // ticked to start.
        final Map<String, Object> destinations = buildWithTestData();
        final BuildToolCalls.FormUser user = BuildToolCalls.declining();

        // One call: the layout and the approval's details shown right above its form.
        assertThat(docs.refusal(tool, user.context(), DocumentationWorld.args(args(destinations, null))))
                .startsWith("The user did not agree to: Promote build");
        final Map<String, Object> shown = review(destinations);

        assertThat(shown.get("tidy_up")).isEqualTo(List.of(
                "test feed 'ACME-MCP-TEST': its 2 streams (3.1 kB) marked deleted, as Stroom's Data screen deletes "
                + "them (data retention purges them later), then the feed deleted",
                "test index 'ACME-INDEX-MCP-TEST': its 3 shards deleted, then the index doc deleted",
                "survey doc 'ACME - Survey': deleted (a later build of the feed surveys it afresh)"));
        // What the tidy-up deletes isn't also said to be left in the workspace.
        assertThat(String.valueOf(shown.get("layout")))
                .doesNotContain("Left in the workspace")
                .contains("Tidy-up after promotion (you can untick it in the approval):\n- test feed "
                          + "'ACME-MCP-TEST': its 2 streams")
                .doesNotContain("stays in the build's workspace");
        assertThat(String.valueOf(shown.get("hint"))).contains("Say the tidy_up too");

        // Bound to the layout shown, its tree shown first with each item of the tidy-up listed in it: the build, its
        // folders and the tidy-up not listed again under it.
        assertThat(user.forms().getLast().get("details")).isEqualTo(Map.of());
        assertThat(user.seen().getLast())
                .contains("#### Where the build's documents will go\n\n```\nSystem/Feeds/Acme/\n",
                        "Folders:\n\n- [System/Feeds/Acme](")
                .contains("Tidy-up after promotion (you can untick it in the approval):")
                .doesNotContain("as listed in the chat", "as shown in the chat");
        final Map<String, Object> fields = asMap(user.schemas().getLast().get("properties"));
        assertThat(asMap(fields.get(PromotionTidyUp.TIDY_UP))).containsEntry("type", "boolean")
                .containsEntry("title", PromotionTidyUp.CHOICE_TITLE).containsEntry("default", true);
        // Declined: nothing tidied.
        Mockito.verify(metaService, Mockito.never()).updateStatus(any(FindMetaCriteria.class), any(), any());
        assertThat(world.nodes).containsKeys("t", "ti", "vd");
    }

    @Test
    void approvedTheTestDataIsTidiedStreamsThenShardsThenDocumentsAndNothingElseTouched() {
        final Map<String, Object> destinations = buildWithTestData();
        final BuildToolCalls.FormUser user = BuildToolCalls.user(Map.of("value", true));

        final Map<String, Object> promoted = promote(user, destinations);

        assertThat(promoted.get("tidied_up")).isEqualTo(List.of(
                Map.of("document", "feed 'ACME-MCP-TEST'", "streams_marked_deleted", 2, "deleted", true),
                Map.of("document", "Lucene index 'ACME-INDEX-MCP-TEST'", "shards_deleted", 3, "deleted", true),
                Map.of("document", "documentation 'ACME - Survey'", "deleted", true)));
        // Nothing failed: the agent isn't asked to retell the tidy-up, the table says what was removed.
        assertThat(String.valueOf(promoted.get("hint"))).doesNotContain("tidy-up")
                .contains("Then close with exactly this, and nothing more about the promotion");
        // What the tidy-up deleted isn't said to be left in the workspace, in the layout nor the steps.
        assertThat(String.valueOf(promoted.get("table"))).doesNotContain("Left in the workspace");
        assertThat(asList(promoted.get("promoted")))
                .noneMatch(step -> String.valueOf(step).contains("ACME-MCP-TEST"))
                .noneMatch(step -> String.valueOf(step).contains("left Documentation 'ACME - Survey'"));
        // Shown as the tool gives it: each folder's link after the layout's code block, never in it.
        assertThat(String.valueOf(promoted.get("hint"))).contains("Show the user the table exactly as it is");
        assertThat(String.valueOf(promoted.get("table"))).containsSubsequence("#### Where the build's documents went",
                "```\nSystem/Feeds/Acme/\n", "```", "Folders:\n\n- [System/Feeds/Acme](", "#### Test data removed");
        // Its layout and tidy-up are for the user to see as they are: content to show, which Stroom AI's chat gives
        // its model whole, not in a stub (stubbed, without layout or tidied_up, the agent reads the saved result
        // again).
        assertThat(promoted).containsEntry("status", "promoted");
        assertThat(ToolOutputs.SHOWN_TO_USER_STATUSES).contains(String.valueOf(promoted.get("status")));
        // Streams, then shards, then the documents.
        final InOrder order = Mockito.inOrder(metaService, indexResource, world.explorerService);
        order.verify(metaService).updateStatus(any(FindMetaCriteria.class), Mockito.<Status>isNull(),
                Mockito.eq(Status.DELETED));
        order.verify(indexResource).reset("ti");
        order.verify(world.explorerService).delete(Mockito.argThat(nodes -> "ti".equals(nodes.getFirst()
                .getUuid())));
        order.verify(world.explorerService).delete(Mockito.argThat(nodes -> "t".equals(nodes.getFirst()
                .getUuid())));
        // Only the test feed's streams, and only marked deleted, as the Data screen marks them.
        final ArgumentCaptor<FindMetaCriteria> criteria = ArgumentCaptor.forClass(FindMetaCriteria.class);
        Mockito.verify(metaService).updateStatus(criteria.capture(), Mockito.<Status>isNull(),
                Mockito.eq(Status.DELETED));
        assertThat(criteria.getValue().getExpression()).isEqualTo(MetaExpressionUtil.createFeedExpression(
                new DocRef(FeedDoc.TYPE, "t", "ACME-MCP-TEST")));
        Mockito.verify(metaService, Mockito.never()).delete(Mockito.anyLong());
        Mockito.verify(indexResource, Mockito.times(1)).reset(any());
        assertThat(world.nodes).doesNotContainKeys("t", "ti", "s");
        // The verification dashboard is promoted, searching the production index the test index stood in for, every
        // stream of it, over the last 7 days.
        assertThat(world.guard().buildOf(new DocRef(DashboardDoc.TYPE, "vd"))).isEmpty();
        assertThat(((DashboardDoc) world.docs.get("vd")).getDashboardConfig().getComponents())
                .anySatisfy(component -> assertThat(((QueryComponentSettings) component.getSettings())
                        .getDataSource().getUuid()).isEqualTo("prod-ix"));
        // Named for the production index it searches now, and linked by that name in the step to check the index.
        assertThat(world.nodes.get("vd").name).isEqualTo("ACME-INDEX-VERIFY");
        assertThat(asList(promoted.get("promoted"))).contains("set verification dashboard 'ACME-INDEX-VERIFY' to "
                                                               + "search every stream of its index over the last 7 "
                                                               + "days")
                .anySatisfy(line -> assertThat(String.valueOf(line)).contains("'ACME-INDEX-VERIFY'",
                        "renamed from 'ACME-INDEX-MCP-TEST-VERIFY', named for the production index it searches"));
        assertThat(String.valueOf(promoted.get("table"))).contains("Dashboard 'ACME-INDEX-MCP-TEST-VERIFY' is "
                                                                   + "promoted as 'ACME-INDEX-VERIFY', named for the "
                                                                   + "production index it searches.",
                "[dashboard ACME-INDEX-VERIFY](").doesNotContain("[dashboard ACME-INDEX-MCP-TEST-VERIFY]");
        // The promoted documents and production stay; with nothing else left, the build folder goes with its
        // record.
        assertThat(world.documentAccess.path(new DocRef(PipelineDoc.TYPE, "p"))).isEqualTo("/Feeds/Acme");
        assertThat(world.nodes).containsKeys("p", "d", "prod-feed", "prod-p");
        assertThat(world.guard().folderContents(BUILD, true)).isEmpty();
        // The record keeps nothing of what was tidied.
        assertThat(world.records().entry(BUILD, "ti")).doesNotContainKey(BuildTestIndexes.TEST_INDEX_FOR);
    }

    @Test
    void aPromotedVerificationDashboardKeepsItsNameWhereTheProductionIndexsNameIsTakenInItsFolder() {
        final Map<String, Object> destinations = buildWithTestData();
        world.add(DashboardDoc.TYPE, "ACME-INDEX-VERIFY", world.folder("System/Feeds/Acme").uuid, "taken");
        final BuildToolCalls.FormUser user = BuildToolCalls.user(Map.of("value", true)).showingTables();

        final Map<String, Object> promoted = docs.call(tool, user.chatContext(), DocumentationWorld.args(args(
                destinations, null)));

        assertThat(user.chat().getFirst()).contains("Dashboard 'ACME-INDEX-MCP-TEST-VERIFY' keeps its name: a "
                                                    + "dashboard 'ACME-INDEX-VERIFY' is already in System/Feeds/Acme.");
        assertThat(world.nodes.get("vd").name).isEqualTo("ACME-INDEX-MCP-TEST-VERIFY");
        assertThat(String.valueOf(promoted.get("table"))).contains("[dashboard ACME-INDEX-MCP-TEST-VERIFY](");
    }

    @Test
    void keepGivenForDashboardsByTypeIsSaidToBeOverriddenForAVerificationDashboardMovingWithItsIndex() {
        // 'keep' leaves a document in the workspace by its uuid; given by type, a verification dashboard still goes
        // with the index it searches. Said in the layout, not silently.
        final Map<String, Object> destinations = new LinkedHashMap<>(buildWithTestData());
        destinations.put(DashboardDoc.TYPE, "keep");

        final Map<String, Object> shown = review(destinations);

        // Never a folder named 'keep'.
        assertThat(String.valueOf(shown.get("layout"))).contains("Dashboard 'ACME-INDEX-MCP-TEST-VERIFY' is promoted "
                                                                 + "to System/Feeds/Acme, though 'keep' was given for "
                                                                 + "Dashboard: 'keep' leaves a document in the "
                                                                 + "workspace only by its uuid (give vd 'keep' to "
                                                                 + "leave it).")
                .doesNotContain("keep/");

        // Given by its uuid: left in the workspace, and nothing said.
        destinations.remove(DashboardDoc.TYPE);
        destinations.put("vd", "keep");
        final Map<String, Object> kept = review(destinations);
        assertThat(String.valueOf(kept.get("layout"))).doesNotContain("though 'keep' was given")
                .doesNotContain("ACME-INDEX-MCP-TEST-VERIFY (dashboard)\n");
    }

    @Test
    void untickedInTheApprovalNothingIsTidied() {
        final Map<String, Object> destinations = buildWithTestData();
        final BuildToolCalls.FormUser user = BuildToolCalls.user(Map.of("value", true, PromotionTidyUp.TIDY_UP,
                false));

        final Map<String, Object> promoted = promote(user, destinations);

        assertThat(promoted).doesNotContainKey("tidied_up").containsEntry("tidy_up", "not done, as the user chose: "
                                                                                    + "the build's test data is "
                                                                                    + "kept, each where the table's "
                                                                                    + "'Test data kept' says");
        // Each kept by what it is and where it is: not as "staying in its workspace", which may be gone.
        assertThat(String.valueOf(promoted.get("table"))).contains("#### Test data kept\n\nAs you chose, none of "
                                                                   + "the build's test data was deleted:\n",
                "- Test feed 'ACME-MCP-TEST' and its 2 streams, in the build's workspace.")
                .doesNotContain("stays in its workspace");
        Mockito.verify(metaService, Mockito.never()).updateStatus(any(FindMetaCriteria.class), any(), any());
        Mockito.verify(indexResource, Mockito.never()).reset(any());
        assertThat(world.nodes).containsKeys("t", "ti", "vd");
        assertThat(world.documentAccess.path(new DocRef(PipelineDoc.TYPE, "p"))).isEqualTo("/Feeds/Acme");
    }

    @Test
    void theToolArgumentTurnsTheTidyUpOffAndTheReviewChangesWithIt() {
        // Without forms the user can't untick it: tidy_up=false keeps the test data, and is another layout to review.
        final Map<String, Object> destinations = buildWithTestData();
        final Map<String, Object> on = review(destinations);
        final Map<String, Object> args = new LinkedHashMap<>(args(destinations, null));
        args.put(PromotionTidyUp.TIDY_UP, false);
        final Map<String, Object> off = docs.call(tool, BuildToolCalls.context(), DocumentationWorld.args(args));

        assertThat(off).doesNotContainKey("tidy_up");
        assertThat(String.valueOf(off.get("layout"))).doesNotContain("Tidy-up")
                .endsWith("The build's test feed ACME-MCP-TEST stays in the build's workspace: it holds only the "
                          + "sample's Events and is never promoted.");
        assertThat(off.get("review_id")).isNotEqualTo(on.get("review_id"));
        assertThat(tool.definition().toString()).contains(PromotionTidyUp.TIDY_UP);

        final BuildToolCalls.FormUser user = BuildToolCalls.user(Map.of("value", true));
        args.put("reviewed", off.get("review_id"));
        final Map<String, Object> promoted = docs.call(tool, user.context(), DocumentationWorld.args(args));

        assertThat(promoted).doesNotContainKeys("tidied_up", "tidy_up");
        assertThat(asMap(user.schemas().getLast().get("properties"))).doesNotContainKey(PromotionTidyUp.TIDY_UP);
        Mockito.verify(metaService, Mockito.never()).updateStatus(any(FindMetaCriteria.class), any(), any());
        assertThat(world.nodes).containsKeys("t", "ti", "vd");
    }

    @Test
    void theApprovalIsBoundToTheTidyUpsItemsNotTheirLiveCounts() {
        // Bound to the stream counts, a test feed still being written to would give a new review id on every call,
        // and the promotion would never be approved. A test feed with more streams since the
        // review is the same tidy-up: approved as reviewed, the counts said as of the review.
        final Map<String, Object> destinations = buildWithTestData();
        final BuildToolCalls.FormUser user = BuildToolCalls.user(Map.of("value", true));
        final Map<String, Object> shown = ShownFirst.once(tool, BuildToolCalls.call(ToolName.PROMOTE_BUILD.id(),
                DocumentationWorld.args(args(destinations, null))), user.context());
        assertThat(shown).containsEntry("status", "needs_showing");
        assertThat(String.valueOf(shown.get("table"))).contains("its 2 streams");
        Mockito.when(metaService.findRows(any())).thenReturn(new ResultPage<>(List.of(row(1, "1024"), row(2, "2048"),
                row(3, "10"))));

        final Map<String, Object> promoted = promote(user, destinations);

        assertThat(promoted.get("status")).isNotIn("needs_review", "needs_approval");
        assertThat(promoted).containsKey("tidied_up");
        // Approved as it is now, its counts shown as they are when it is asked.
        assertThat(user.seen().getLast()).contains("its 3 streams");
    }

    @Test
    void anotherTidyUpItemSinceTheReviewIsReviewedAgain() {
        final Map<String, Object> destinations = buildWithTestData();
        final Map<String, Object> shown = review(destinations);
        world.inBuild(BUILD, FeedDoc.TYPE, "ACME2" + OutputFeeds.TEST_FEED, "t2");
        listed(doc(FeedDoc.TYPE, "t2", "ACME2" + OutputFeeds.TEST_FEED, null));

        final Map<String, Object> again = call(destinations, shown.get("review_id"));

        assertThat(again).containsEntry("status", "needs_review");
        assertThat(again.get("review_id")).isNotEqualTo(shown.get("review_id"));
        assertThat(String.valueOf(again.get("layout"))).contains("ACME2" + OutputFeeds.TEST_FEED);
    }

    @Test
    void aFailedItemIsSaidAndKeptWhileTheOthersAreTidiedAndThePromotionStands() {
        final Map<String, Object> destinations = buildWithTestData();
        Mockito.when(metaService.updateStatus(any(FindMetaCriteria.class), Mockito.<Status>isNull(),
                        Mockito.eq(Status.DELETED)))
                .thenThrow(new RuntimeException("You do not have permission to delete data"));
        final BuildToolCalls.FormUser user = BuildToolCalls.user(Map.of("value", true));

        final Map<String, Object> promoted = promote(user, destinations);

        assertThat(promoted.get("tidied_up")).asList().first().isEqualTo(Map.of("document", "feed 'ACME-MCP-TEST'",
                "deleted", false, "failed", "marking its streams deleted: You do not have permission to delete data "
                                            + "(its later steps were skipped; it is left in the workspace)"));
        assertThat(world.nodes).containsKeys("t", "vd").doesNotContainKeys("ti");
        assertThat(world.documentAccess.path(new DocRef(PipelineDoc.TYPE, "p"))).isEqualTo("/Feeds/Acme");
    }

    @Test
    void aTestFeedAProductionPipelineReadsOrOneOutsideTheBuildIsNeverTidied() {
        // A feed a pipeline outside the build reads, or one not in the build's workspace, is never a test feed.
        final Map<String, Object> destinations = buildWithTestData();
        Mockito.when(processorFilters.pipelinesReading(eq("ACME-MCP-TEST"), any())).thenReturn(List.of(Map.of(
                "uuid", "prod-p", "name", "ACME-Prod", "reads_events", true)));
        world.add(FeedDoc.TYPE, "OTHER-MCP-TEST", world.folder("System/Feeds/Acme").uuid, "o");
        listed(doc(FeedDoc.TYPE, "o", "OTHER-MCP-TEST", null));
        final BuildToolCalls.FormUser user = BuildToolCalls.user(Map.of("value", true));

        final Map<String, Object> shown = review(destinations);

        assertThat(String.valueOf(shown.get("layout"))).contains("Not tidied up, left in the workspace:\n"
                + "- test feed 'ACME-MCP-TEST': used outside the build, by pipeline 'ACME-Prod' (its processor "
                + "filter reads it)\n"
                + "- test feed 'OTHER-MCP-TEST': it isn't in the build's workspace")
                .endsWith("The build's test feed ACME-MCP-TEST, OTHER-MCP-TEST stays in the build's workspace: it "
                          + "holds only the sample's Events and is never promoted.");
        assertThat(shown.get("tidy_up")).asList().hasSize(2).noneMatch(line -> String.valueOf(line)
                .contains("test feed"));

        final Map<String, Object> promoted = promote(user, destinations);

        Mockito.verify(metaService, Mockito.never()).updateStatus(any(FindMetaCriteria.class), any(), any());
        assertThat(promoted.get("tidied_up")).asList().hasSize(2);
        assertThat(world.nodes).containsKeys("t", "o", "prod-feed", "prod-p", "vd").doesNotContainKeys("ti");
    }

    @Test
    void aWorkingCopyOfAFeedsCommonModuleIsRefusedAtPromotion() {
        // An aggregated feed's shared modules change only by a new version too. A build opened before keeps its working
        // copy of one: not written back, refused saying what to do.
        exists("System/Feeds/Acme");
        world.add(XsltDoc.TYPE, "ACME - Common", world.folder("System/Feeds/Acme").uuid, "x-prod");
        world.docs.put("x-prod", XsltDoc.builder().uuid("x-prod").name("ACME - Common").version("v0")
                .data(commonModule("v1")).build());
        world.inBuild(BUILD, PipelineDoc.TYPE, "ACME-Events", "p");
        final DocRef copy = world.inBuild(BUILD, XsltDoc.TYPE, "ACME - Common", "x-copy");
        world.docs.put("x-copy", XsltDoc.builder().uuid("x-copy").name("ACME - Common").version("v0")
                .data(commonModule("v2")).build());
        world.records().update(BUILD, copy, entry -> entry.put("copy_of", "x-prod"));
        listed(doc(PipelineDoc.TYPE, "p", "ACME-Events", null));
        docs.facts.docs.add(FakeBuildFacts.doc(XsltDoc.TYPE, "x-copy", "ACME - Common", "working_copy_of", "x-prod"));

        assertThat(docs.refusal(tool, BuildToolCalls.context(), DocumentationWorld.args(args(Map.of("Pipeline",
                "/Feeds/Acme"), null))))
                .contains("XSLT 'ACME - Common' is a working copy")
                .contains("build_translation_xslt of the build's group makes the new version of it")
                .contains("Nothing was changed");
        assertThat(((XsltDoc) world.docs.get("x-prod")).getData()).isEqualTo(commonModule("v1"));
    }

    @Test
    void aNewVersionOfAFeedsCommonModuleGoesBesideItsPredecessorAndNothingPromotedIsWritten() {
        // A promoted module changes only by a new version, placed beside its predecessor in a version folder as a
        // pipeline's new version is. The build's other documents don't join it there: they aren't the module's.
        exists("System/Feeds/Acme");
        world.add(XsltDoc.TYPE, "ACME - Common", world.folder("System/Feeds/Acme").uuid, "x-common");
        world.docs.put("x-common", XsltDoc.builder().uuid("x-common").name("ACME - Common").version("v0")
                .data(commonModule("v1")).build());
        world.inBuild(BUILD, PipelineDoc.TYPE, "ACME-Events", "p");
        final DocRef version = world.inBuild(BUILD, XsltDoc.TYPE, "ACME - Common V1.1", "x-v11");
        world.docs.put("x-v11", XsltDoc.builder().uuid("x-v11").name("ACME - Common V1.1").version("v0")
                .data(commonModule("v2")).build());
        world.records().update(BUILD, version, entry -> entry.put("version_of", "x-common"));
        listed(doc(PipelineDoc.TYPE, "p", "ACME-Events", null));
        docs.facts.docs.add(FakeBuildFacts.doc(XsltDoc.TYPE, "x-v11", "ACME - Common V1.1", "version_of",
                "x-common"));
        final Map<String, Object> destinations = Map.of("Pipeline", "/Feeds/Acme");

        final Map<String, Object> shown = call(destinations, null);
        assertThat(shown.get("layout")).isEqualTo("System/Feeds/Acme/\n"
                                                  + "├── ACME-Events  (Pipeline)\n"
                                                  + "└── Common/  (new)\n"
                                                  + "    └── V1.1/  (new)\n"
                                                  + "        └── ACME - Common V1.1  (XSLT)");
        final Map<String, Object> promoted = docs.call(tool, BuildToolCalls.answering(Map.of("value", true)),
                DocumentationWorld.args(args(destinations, shown.get("review_id"))));

        assertThat(promoted.get("promoted")).asList().contains(
                "moved XSLT 'ACME - Common V1.1' to System/Feeds/Acme/Common/V1.1",
                "moved Pipeline 'ACME-Events' to System/Feeds/Acme");
        assertThat(promoted).doesNotContainKey("updated_in_place");
        assertThat(((XsltDoc) world.docs.get("x-common")).getData()).isEqualTo(commonModule("v1"));
        assertThat(world.documentAccess.path(version)).isEqualTo("/Feeds/Acme/Common/V1.1");
    }

    @Test
    void aGroupsNewXsltGoesInItsPipelinesVersionFolderWhateverItsOwnName() {
        // The group's new XSLT, named for its pipeline's next version before the user settled the pipeline's name
        // (PEGA security-V2, the pipeline given 'v2'), must not go in a V2 folder of its own, apart from its pipeline
        // in v2.
        exists("System/Feeds/Acme/Messaging");
        final String folder = world.folder("System/Feeds/Acme/Messaging").uuid;
        world.add(PipelineDoc.TYPE, "Acme Messaging", folder, "p-prod");
        world.add(XsltDoc.TYPE, "Messaging", folder, "x-prod");
        final DocRef pipeline = world.inBuild(BUILD, PipelineDoc.TYPE, "Acme Messaging v2", "p-v2");
        world.records().update(BUILD, pipeline, entry -> entry.put("version_of", "p-prod"));
        module("x-v2", "Messaging-V2", "group", "Messaging");
        world.records().update(BUILD, new DocRef(XsltDoc.TYPE, "x-v2", "Messaging-V2"),
                entry -> entry.put("version_of", "x-prod"));
        final Map<String, Object> listedPipeline = FakeBuildFacts.doc(PipelineDoc.TYPE, "p-v2", "Acme Messaging v2",
                "version_of", "p-prod");
        listedPipeline.put("role", "Events");
        docs.facts.docs.add(listedPipeline);
        docs.facts.docs.add(FakeBuildFacts.doc(XsltDoc.TYPE, "x-v2", "Messaging-V2", "version_of", "x-prod"));

        assertThat(call(Map.of("XSLT", "/Feeds/Acme/Messaging"), null).get("layout")).isEqualTo(
                "System/Feeds/Acme/Messaging/Events/v2/  (new)\n"
                + "├── Acme Messaging v2  (Pipeline)\n"
                + "└── Messaging-V2  (XSLT)");
    }

    @Test
    void aNewEventsVersionGoesBesideItsPredecessorAndItsFollowOnsGainFiltersTheUserManagesInStroom() {
        // The new version in a sibling version folder; each promoted pipeline reading the predecessor's Events gains a
        // new filter, disabled, reading the new version's (listed in the approval). The predecessor's filter selects
        // the build's feed: said as a fact, never changed; the predecessor keeps no feed, so the follow-on reading
        // its Events may be retired by the user once the new version's output is right.
        final Map<String, Object> promoted = newVersionPromoted(ProcessorFilterWrites.allOf(List.of(
                ProcessorFilterWrites.term("Feed", "ACME"), ProcessorFilterWrites.term("Type", "Raw Events"))));

        assertThat(promoted.get("follow_on_filters")).asList().hasSize(1);
        assertThat(promoted).doesNotContainKey("next_steps");
        assertThat(String.valueOf(promoted.get("table"))).containsSubsequence(
                "1. Enable filter 40 on the [translation pipeline ACME-V1.1-Events]("
                + "?action=open-doc&docType=Pipeline&docUuid=ev2). It processes the streams of feed 'ACME'. "
                + "Filter 3 on the [translation pipeline ACME-V1.0-Events](?action=open-doc&docType=Pipeline&"
                + "docUuid=ev1) also processes feed ACME: disable it first, or both process the same streams.",
                "2. Enable filter 41 on the [pipeline ACME-CEF](",
                "). It reads the Events of the [translation pipeline ACME-V1.1-Events](",
                "3. Once the new version's output is right, disable filter 5 on the [pipeline ACME-CEF]("
                + "?action=open-doc&docType=Pipeline&docUuid=cef), which reads the earlier version's Events.",
                "4. To pause processing");
        assertThat(asList(promoted.get("processing_filters")).getFirst()).asString()
                .contains(PromotionSwitchOver.OLD_FILTERS)
                .doesNotContain(PromotionSwitchOver.OLD_SELECTIONS);
    }

    @Test
    void whatToDoNextLinksTheNewAndOldVersionsPipelinesWithNoButtons() {
        // Managing the transition is the user's, in Stroom: no button enables, disables or ends a filter, nor only
        // opens a document. The chat's table says how to start processing: the earlier version's pipeline (its
        // filters), then the new version's (its new filter, by id, disabled) and the follow-on pipeline, each a link.
        final Map<String, Object> promoted = newVersionPromoted(ProcessorFilterWrites.allOf(List.of(
                ProcessorFilterWrites.term("Feed", "ACME"), ProcessorFilterWrites.term("Type", "Raw Events"))));

        assertThat(promoted).doesNotContainKey("user_actions");
        final String table = String.valueOf(promoted.get("table"));
        assertThat(table).containsSubsequence(PromotionLinks.WHAT_TO_DO_NEXT, "Enable filter 40 on the [translation "
                                                                              + "pipeline ACME-V1.1-Events](",
                        "'ACME'. Filter 3 on the [translation pipeline ACME-V1.0-Events](",
                        ") also processes feed ACME: disable it first, or both process the same streams.",
                        "[pipeline ACME-CEF](",
                        "Once the new version's output is right, disable filter 5 on the [pipeline ACME-CEF](",
                        "), which reads the earlier version's Events.")
                .doesNotContain("enable_processor_filter", "disable_processor_filter", "Older filters",
                        "you may end or disable")
                // Every pipeline is linked in the numbered list already: no section listing them again.
                .doesNotContain("#### Earlier and related pipelines");
        // Closed with the tool's own sentence: the agent lists no steps of its own, so none are reordered.
        assertThat(String.valueOf(promoted.get("hint"))).contains("\"The build is finished: build '" + BUILD
                                                                  + "' is promoted. Its processing filters are turned "
                                                                  + "off until you enable them, in the order the "
                                                                  + "steps above give.\"",
                "don't list them again, in any order, nor add open items of your own");
    }

    @Test
    void thePromotionsClosingSaysTheBuildIsFinishedAndItsFiltersAreOffOnlyWhereItMadeSome() {
        assertThat(PromoteBuildTool.closing("bb", true)).contains("\"The build is finished: build 'bb' is promoted. "
                                                                 + "Its processing filters are turned off until you "
                                                                 + "enable them");
        assertThat(PromoteBuildTool.closing("bb", false)).contains("\"The build is finished: build 'bb' is promoted. "
                                                                  + "The steps above say what to do next.\"")
                .doesNotContain("filters are turned off");
    }

    @Test
    void theTableSaysEachNewFilterReadsEveryStreamAndNoNextIsGiven() {
        final Map<String, Object> promoted = newVersionPromoted(ProcessorFilterWrites.allOf(List.of(
                ProcessorFilterWrites.term("Feed", "ACME"), ProcessorFilterWrites.term("Type", "Raw Events"))));

        assertThat(promoted).doesNotContainKey("new_version_reads").doesNotContainKey("next");
        assertThat(String.valueOf(promoted.get("table"))).contains("The new processor filters are disabled. Enable "
                                                                   + "them in this order, each on its pipeline's "
                                                                   + "Processors tab. Once enabled, a filter "
                                                                   + "processes all its streams, existing ones "
                                                                   + "included. New data on the feed waits until the "
                                                                   + "translation filter is enabled.")
                .doesNotContain("from promotion on", "reads_from");
        assertThat(String.valueOf(promoted.get("hint"))).doesNotContain("Say ", "next_steps");
    }

    @Test
    void theArtefactsAreThePipelinesTheIndexesWithTheirEarlierVersionsAndTheDocumentation() {
        final DocRef events = new DocRef(PipelineDoc.TYPE, "ev2", "ACME-V1.1-Events");
        final Map<String, Object> index = FakeBuildFacts.doc(ElasticIndexDoc.TYPE, "es2", "ACME-V1.1", "version_of",
                "es1");
        final List<PromotionLayout.Step> plan = List.of(
                new PromotionLayout.Step(doc(PipelineDoc.TYPE, "ev2", "ACME-V1.1-Events", "Events"),
                        PromotionLayout.MOVE, "/Feeds/Acme/Events/V1.1", "Events"),
                new PromotionLayout.Step(index, PromotionLayout.MOVE, "/Elastic/Acme/V1.1", "Index"),
                new PromotionLayout.Step(doc(DocumentationDoc.TYPE, "d", "ACME", "Events"), PromotionLayout.MOVE,
                        "/Feeds/Acme/Events/V1.1", "Events"),
                // A test feed kept in the build: not linked.
                new PromotionLayout.Step(doc(FeedDoc.TYPE, "tf", "ACME-MCP-TEST", null), PromotionLayout.KEEP, null,
                        null));
        final List<Map<String, Object>> filters = List.of(new LinkedHashMap<>(Map.of("filter_id", 40)));

        final List<PromotionLinks.Artefact> artefacts = PromoteBuildTool.artefacts(plan,
                List.of(new PromotionProcessing.Entry(events, List.of("ACME"), "Raw Events", List.of())), filters,
                List.of(), List.of(), Map.of("ev2", "ev1"), List.of(List.of()));

        assertThat(artefacts).extracting(artefact -> artefact.doc().getType() + ":" + artefact.doc().getUuid())
                .containsExactly("Pipeline:ev2", "Pipeline:ev1", "ElasticIndex:es2", "ElasticIndex:es1",
                        "Documentation:d");
        assertThat(artefacts).extracting(PromotionLinks.Artefact::why).containsExactly(
                "its new processor filter 40, disabled, is on its Processors tab",
                "the earlier version: its processor filters are on its Processors tab",
                "the promoted index", "the earlier version's index", "the promoted documentation");
    }

    @Test
    void theReviewSaysEachNewFiltersFeedsStreamsAndVolumeWithoutBindingTheReviewToThem() {
        // A new filter processes every matching stream it hasn't, a dormant feed's
        // history too, so each feed's streams and volume are said before a filter can run. A live feed's count
        // changes between calls: the review shown is still the one confirmed.
        exists("System/Feeds/Acme");
        final DocRef pipeline = world.inBuild(BUILD, PipelineDoc.TYPE, "ACME-Events", "p");
        listed(doc(PipelineDoc.TYPE, "p", "ACME-Events", null));
        Mockito.when(processing.promotionProcessing(any(), any(), any(), any())).thenReturn(List.of(
                new PromotionProcessing.Entry(pipeline, List.of("ACME-A", "ACME-B"), "Raw Events", List.of())));
        final long[] count = {120};
        Mockito.when(metaService.getSelectionSummary(any())).thenAnswer(inv -> new SelectionSummary(count[0], 1,
                Set.of(), 1, Set.of(), 0, 0, 1, Set.of(), new Range<>(0L, 86_400_000L)));
        Mockito.when(metaService.findRows(any())).thenReturn(new ResultPage<>(List.of(row(1, "2048"))));
        tool.setSwitchOver(null, () -> new FeedVolumes(() -> metaService));
        final Map<String, Object> destinations = Map.of("Pipeline", "/Feeds/Acme");

        final Map<String, Object> shown = review(destinations);
        count[0] = 121;
        final Map<String, Object> later = review(destinations);

        assertThat(shown.get(PromotionReview.FEED_STREAMS)).asList().containsExactly(
                "ACME-A (Raw Events): 120 streams, about 246 kB, received 1 Jan 1970 00:00 to 2 Jan 1970 00:00",
                "ACME-B (Raw Events): 120 streams, about 246 kB, received 1 Jan 1970 00:00 to 2 Jan 1970 00:00");
        // The existing streams counted are read too, once the user enables the new filter.
        assertThat(String.valueOf(shown.get("hint"))).contains("Say the feed_streams too: each new filter, created "
                                                               + "disabled, reads every stream of its selection once "
                                                               + "enabled, these existing streams included")
                .doesNotContain("from promotion on");
        assertThat(shown.get("processing_after_promotion")).asList().last().asString()
                .isEqualTo(PromotionProcessing.READS_EVERY_STREAM);
        assertThat(String.valueOf(later.get(PromotionReview.FEED_STREAMS))).contains("121 streams");
        assertThat(later.get("review_id")).isEqualTo(shown.get("review_id"));
        assertThat(PromotionReview.shownDigest(later)).isEqualTo(PromotionReview.shownDigest(shown));
    }

    @Test
    void aBuildOfFeedsInOneFolderPutsItsSharedDocumentsThereAsForOneFeed() {
        // Where all the source feeds are in one folder, it is used as for one.
        twoFeeds("System/Feeds/Acme", "System/Feeds/Acme");

        final Map<String, Object> shown = review(Map.of());

        assertThat(asMap(asList(shown.get("role_locations")).getFirst()).get("folder"))
                .isEqualTo("System/Feeds/Acme/Events/V1.0");
    }

    @Test
    void aBuildOfFeedsInDifferentFoldersAsksWhereItsSharedDocumentsGo() {
        // The first feed's folder must not be taken without a word.
        twoFeeds("System/Feeds/Acme-A", "System/Feeds/Acme-B");

        // Without forms: the question, for the agent to ask.
        assertThat(docs.refusal(tool, BuildToolCalls.context(), DocumentationWorld.args(args(Map.of(), null))))
                .contains("feeds in different folders (ACME-A in System/Feeds/Acme-A; ACME-B in "
                          + "System/Feeds/Acme-B)", "the first feed's folder, or another folder you name",
                        "destinations {'Feed': '<the folder>'} (System/Feeds/Acme-A for the first feed's)",
                        "Nothing was changed");
        // The user's answer, given as the Feed destination.
        assertThat(asMap(asList(review(Map.of("Feed", "/Feeds/Shared")).get("role_locations")).getFirst())
                .get("folder")).isEqualTo("System/Feeds/Shared/Events/V1.0");
        // Asked in a form: the first feed's folder suggested; the answer kept for the calls that follow.
        final SessionWorkspace workspace = memoryWorkspace();
        final List<Map<String, Object>> asked = new ArrayList<>();
        final UserQuestions questions = new SequencedUser(List.of((schema, intro) -> {
            asked.add(schema);
            return answerAll(schema, null, "System/Feeds/Acme-B");
        }));
        assertThat(docs.refusal(tool, inChat(questions, workspace), DocumentationWorld.args(args(Map.of(), null))))
                .startsWith("The user did not agree to: Promote build");
        assertThat(String.valueOf(asked.getFirst())).contains("Folder for the shared documents",
                "System/Feeds/Acme-A");
        // Called again in the chat (no forms now): the folder isn't asked again, the layout laid out with it.
        final Map<String, Object> shown = docs.call(tool, inChat(BuildToolCalls.context().userQuestions(),
                workspace), DocumentationWorld.args(args(Map.of(), null)));
        assertThat(shown).containsEntry("status", "needs_review");
        assertThat(asMap(asList(shown.get("role_locations")).getFirst()).get("folder"))
                .isEqualTo("System/Feeds/Acme-B/Events/V1.0");
    }

    @Test
    void inTheChatTheFeedsFoldersAreShownAboveAShortForm() {
        // Form wording short, each feed's folder in the chat before the form.
        twoFeeds("System/Feeds/Acme-A", "System/Feeds/Acme-B");
        final BuildToolCalls.FormUser user = BuildToolCalls.user(Map.of("answer", "System/Feeds/Acme-B"))
                .showingTables();

        assertThat(docs.refusal(tool, inChat(user.context().userQuestions(), memoryWorkspace()),
                DocumentationWorld.args(args(Map.of(), null)))).startsWith("The user did not agree to: Promote build");

        // The layout and its approval's details shown above the approval, in the same call.
        assertThat(user.chat()).anySatisfy(line -> assertThat(line)
                .contains("System/Feeds/Acme-B/Events/V1.0/  (new)\n"));
        final String question = "Build 'bb' is for feeds in different folders (shown above). Where do the documents "
                                + "they share go: the first feed's folder, or another folder you name?";
        assertThat(user.chat()).startsWith("table: The folders of build 'bb''s feeds:\n\n| Feed | Folder |\n|---|---|"
                                           + "\n| ACME-A | System/Feeds/Acme-A |\n| ACME-B | System/Feeds/Acme-B |",
                "form: " + question);
    }

    // A build of two existing source feeds in the folders given, and a new events pipeline.
    private void twoFeeds(final String folderA, final String folderB) {
        world.add(FeedDoc.TYPE, "ACME-A", world.folder(folderA).uuid, "fa");
        world.add(FeedDoc.TYPE, "ACME-B", world.folder(folderB).uuid, "fb");
        Mockito.when(docs.pipelineIndex.named(FeedDoc.TYPE, "ACME-A", 20))
                .thenReturn(List.of(new DocRef(FeedDoc.TYPE, "fa", "ACME-A")));
        Mockito.when(docs.pipelineIndex.named(FeedDoc.TYPE, "ACME-B", 20))
                .thenReturn(List.of(new DocRef(FeedDoc.TYPE, "fb", "ACME-B")));
        docs.facts.sources = List.of("ACME-A", "ACME-B");
        world.inBuild(BUILD, PipelineDoc.TYPE, "ACME-V1.0-Events", "ev");
        listed(doc(PipelineDoc.TYPE, "ev", "ACME-V1.0-Events", "Events"));
    }

    @Test
    void anEarlierVersionStillTranslatingOtherFeedsAndWhatReadsItsEventsAreNeverAdvisedToBeRetired() {
        // The next steps must not advise disabling the earlier version's filters while they still translate feeds
        // outside the build, nor the follow-on filters reading its Events.
        final Map<String, Object> promoted = newVersionPromoted(ProcessorFilterWrites.allOf(List.of(
                ProcessorFilterWrites.term("Feed", "ACME,ACME-B"), ProcessorFilterWrites.term("Type",
                        "Raw Events"))));

        final String steps = String.valueOf(promoted.get("table"));
        assertThat(steps).contains("Filter 3 on the [translation pipeline ACME-V1.0-Events](?action=open-doc&"
                                   + "docType=Pipeline&docUuid=ev1) also processes feed ACME (and ACME-B): take the "
                                   + "feed out of it first, or both process the same streams.")
                .contains("3. Keep 'ACME-V1.0-Events' for the feeds this build doesn't move: filter 3 (ACME-B). Don't "
                          + "disable or remove it while it serves them.")
                .containsSubsequence("4. Keep these too, as the earlier version they read still translates feeds: "
                                     + "filter 5 on ", "(reading the Events of 'ACME-V1.0-Events').")
                .doesNotContain("may end or disable", "disables or removes");
    }

    // A new events version (ev2, of ev1) of the build, its predecessor's filter 3 selecting as given, a CEF flattener
    // reading the predecessor's Events (filter 5), promoted: what promote_build returned.
    private Map<String, Object> newVersionPromoted(final ExpressionOperator predecessorSelects) {
        final DocRef before = world.add(PipelineDoc.TYPE, "ACME-V1.0-Events",
                world.folder("System/Feeds/Acme/Events/V1.0").uuid, "ev1").docRef();
        final DocRef version = world.inBuild(BUILD, PipelineDoc.TYPE, "ACME-V1.1-Events", "ev2");
        world.records().update(BUILD, version, entry -> entry.put("version_of", "ev1"));
        final Map<String, Object> listed = FakeBuildFacts.doc(PipelineDoc.TYPE, "ev2", "ACME-V1.1-Events", "version_of",
                "ev1");
        listed.put("role", "Events");
        docs.facts.docs.add(listed);
        final DocRef cef = new DocRef(PipelineDoc.TYPE, "cef", "ACME-CEF");
        final ProcessorFilter reading = ProcessorFilter.builder().id(5).pipelineUuid("cef").pipelineName("ACME-CEF")
                .enabled(true).queryData(QueryData.builder().expression(ProcessorFilterWrites.allOf(List.of(
                        ProcessorFilterWrites.term("Type", "Events"), ProcessorFilterWrites.pipelineTerm(before))))
                        .build()).build();
        final ProcessorFilter old = ProcessorFilter.builder().id(3).pipelineUuid("ev1")
                .pipelineName("ACME-V1.0-Events").enabled(true)
                .queryData(QueryData.builder().expression(predecessorSelects).build()).build();
        Mockito.when(processorFilters.all()).thenReturn(List.of(old, reading));
        final PromotionProcessing.FollowOn followOn = new PromotionProcessing.FollowOn(cef, reading,
                new DocRef(PipelineDoc.TYPE, "ev1", "ACME-V1.0-Events"), version);
        Mockito.when(processing.followOns(any(), any())).thenReturn(List.of(followOn));
        Mockito.when(processing.promotionProcessing(any(), any(), any(), any())).thenReturn(List.of(
                new PromotionProcessing.Entry(version, List.of("ACME"), "Raw Events", List.of())));
        Mockito.when(processing.createPromotionFilters(any(), any(), any(), any(), any(), any())).thenAnswer(inv ->
                new ArrayList<>(List.of(new LinkedHashMap<>(Map.of("filter_id", 40, "pipeline", "ACME-V1.1-Events",
                        "feed", "ACME", "enabled", false, "pipeline_link",
                        StroomLinks.CHAT.documentTarget(version))))));
        Mockito.when(processing.createFollowOnFilters(any(), any())).thenReturn(List.of(
                new LinkedHashMap<>(Map.of("filter_id", 41, "pipeline", "ACME-CEF", "reads", "ACME-V1.1-Events",
                        "in_place_of", "ACME-V1.0-Events", "copied_from", 5, "enabled", false, "pipeline_link",
                        StroomLinks.CHAT.documentTarget(cef)))));
        tool.setSwitchOver(() -> new PromotionSwitchOver(() -> processorFilters, new PipelineFeeds(
                Mockito.mock(ProcessorFilterAccess.class), world.documentAccess, null),
                Mockito.mock(StreamProcessing.class)), null);
        final Map<String, Object> destinations = Map.of();

        final Map<String, Object> shown = call(destinations, null);
        assertThat(String.valueOf(shown.get("layout"))).startsWith("System/Feeds/Acme/Events/V1.1/  (new)\n"
                                                                   + "└── ACME-V1.1-Events  (Pipeline)");
        assertThat(String.valueOf(shown.get("follow_on_filters"))).contains("'ACME-CEF': a new filter, disabled");
        assertThat(String.valueOf(shown.get(PromotionSwitchOver.OLD_FILTERS))).contains("filter 3 of pipeline "
                                                                                        + "'ACME-V1.0-Events' selects "
                                                                                        + "ACME too");
        final BuildToolCalls.FormUser user = BuildToolCalls.user(Map.of("value", true));
        final Map<String, Object> promoted = docs.call(tool, user.context(),
                DocumentationWorld.args(args(destinations, shown.get("review_id"))));
        // Bound to the layout shown, its details shown first too.
        assertThat(user.seen()).anySatisfy(form -> assertThat(form).contains("Existing filters on the same "
                                                                             + "feeds"));
        assertThat(world.documentAccess.path(version)).isEqualTo("/Feeds/Acme/Events/V1.1");
        assertThat(world.documentAccess.path(before)).isEqualTo("/Feeds/Acme/Events/V1.0");
        return promoted;
    }

    @Test
    void aNewVersionIsPromotedWithNoBackfillFormItsFiltersReadingEveryStream() {
        // No form asks which streams a new version reads: like every filter promotion makes, it reads every stream of
        // its selection once the user enables it, as the approval says.
        world.add(PipelineDoc.TYPE, "Azure-Audit-V1.0-EVENTS Messaging V1.0",
                world.folder("System/Feeds/Azure/Messaging/Events/V1.0").uuid, "ev1");
        final DocRef version = world.inBuild(BUILD, PipelineDoc.TYPE, "Azure-Audit-V1.0-EVENTS Messaging V1.1",
                "ev2");
        world.records().update(BUILD, version, entry -> entry.put("version_of", "ev1"));
        final Map<String, Object> listed = FakeBuildFacts.doc(PipelineDoc.TYPE, "ev2",
                "Azure-Audit-V1.0-EVENTS Messaging V1.1", "version_of", "ev1");
        listed.put("role", "Events");
        docs.facts.docs.add(listed);
        Mockito.when(processing.promotionProcessing(any(), any(), any(), any())).thenReturn(List.of(
                new PromotionProcessing.Entry(version, List.of("Azure-Audit-V1.0-EVENTS"), "Raw Events",
                        List.of())));
        final Map<String, Object> destinations = Map.of();
        final Map<String, Object> shown = call(destinations, null);

        assertThat(String.valueOf(approvalForm(destinations, shown.get("review_id"))))
                .contains("the new filters are turned off. You turn each on in Stroom")
                .doesNotContain("new filters=", "Which streams");
        final BuildToolCalls.FormUser user = BuildToolCalls.user(Map.of("value", true));
        final Map<String, Object> promoted = docs.call(tool, user.context(),
                DocumentationWorld.args(args(destinations, shown.get("review_id"))));

        assertThat(user.forms()).hasSize(1);
        assertThat(user.shown()).noneSatisfy(form -> assertThat(form).contains("Which streams"));
        Mockito.verify(processing).createPromotionFilters(any(), any(), any(), any(), any(), any());
        assertThat(promoted).doesNotContainKey("new_version_reads");
    }

    @Test
    void aNewVersionsLuceneIndexDocIsMovedBesideTheOldAndTheCutOverIsTheUsersSteps() {
        // The new version's own Index doc goes to production beside the old one, empty (nothing before enabling its
        // filter), and the result's next steps say the cut-over, naming the dashboards that use the old doc.
        world.add(LuceneIndexDoc.TYPE, "ACME-INDEX V1.0", world.folder("System/Feeds/Acme/Index").uuid, "prod-ix");
        final DocRef pipeline = world.inBuild(BUILD, PipelineDoc.TYPE, "ACME-Indexing V1.1", "ip");
        final DocRef fresh = world.inBuild(BUILD, LuceneIndexDoc.TYPE, "ACME-INDEX V1.1", "nix");
        world.records().update(BUILD, fresh, entry -> entry.put(LuceneIndexVersions.VERSION_OF, "prod-ix"));
        listed(doc(PipelineDoc.TYPE, "ip", "ACME-Indexing V1.1", null),
                FakeBuildFacts.doc(LuceneIndexDoc.TYPE, "nix", "ACME-INDEX V1.1", LuceneIndexVersions.VERSION_OF,
                        "prod-ix"));
        Mockito.when(processing.promotionProcessing(any(), any(), any(), any())).thenReturn(List.of(
                new PromotionProcessing.Entry(pipeline, List.of(), "Events", List.of())));
        final LuceneIndexVersions versions = Mockito.mock(LuceneIndexVersions.class);
        Mockito.when(versions.cutOver(any(), any())).thenReturn(List.of("Once the indexing filter has processed "
                                                                        + "every stream into 'ACME-INDEX V1.1', "
                                                                        + "update each dashboard that uses it."));
        Mockito.when(versions.reviewSaid(any())).thenReturn(List.of("A new Index doc 'ACME-INDEX V1.1' goes to "
                                                                    + "production beside 'ACME-INDEX V1.0'."));
        tool.setLuceneVersions(() -> versions);
        final Map<String, Object> destinations = Map.of("Pipeline", "/Feeds/Acme", "Index", "/Feeds/Acme/Index");
        final BuildToolCalls.FormUser user = BuildToolCalls.user(Map.of("value", true));

        // Said briefly in the review before approval too.
        final Map<String, Object> review = call(destinations, null);
        assertThat(review).containsEntry("new_index_docs", List.of("A new Index doc 'ACME-INDEX V1.1' goes to "
                                                                   + "production beside 'ACME-INDEX V1.0'."));
        assertThat(String.valueOf(review.get("hint"))).contains("Say the new_index_docs too");
        final Map<String, Object> promoted = docs.call(tool, user.context(), DocumentationWorld.args(args(
                destinations, review.get("review_id"))));

        assertThat(promoted).containsKey("promoted");
        assertThat(world.documentAccess.path(fresh)).startsWith("/Feeds/Acme/Index");
        assertThat(world.documentAccess.path(new DocRef(LuceneIndexDoc.TYPE, "prod-ix")))
                .isEqualTo("/Feeds/Acme/Index");
        final ArgumentCaptor<Set<String>> newVersions = ArgumentCaptor.forClass(Set.class);
        Mockito.verify(processing).createPromotionFilters(any(), any(), any(), any(), any(), newVersions.capture());
        assertThat(newVersions.getValue()).containsExactly("nix");
        final ArgumentCaptor<List<PromotionLayout.Step>> plan = ArgumentCaptor.forClass(List.class);
        Mockito.verify(versions).cutOver(any(), plan.capture());
        assertThat(plan.getValue()).anySatisfy(step -> assertThat(step.doc()).containsEntry("uuid", "nix"));
        assertThat(String.valueOf(promoted.get("table"))).contains("Once the indexing filter has processed every "
                                                                   + "stream into 'ACME-INDEX V1.1'");
    }

    @Test
    void aProductionLuceneIndexLackingTheFieldsOfANewVersionOfItsIndexingPipelineHoldsThePromotion() {
        // A new version of a Lucene indexing pipeline writes to a new Index doc of its own: pointed back at the
        // production index, the plan's fields that index lacks are said and never added.
        world.inBuild(BUILD, PipelineDoc.TYPE, "ACME-Indexing", "ip");
        listed(doc(PipelineDoc.TYPE, "ip", "ACME-Indexing", null));
        final BuildTestIndexes testIndexes = Mockito.mock(BuildTestIndexes.class);
        Mockito.when(testIndexes.promotionAdditions(any(), any(), any())).thenReturn(List.of(
                new BuildTestIndexes.FieldAddition("prod-ix", "ACME-INDEX", List.of("FileName"), List.of(),
                        BuildTestIndexes.Target.PRODUCTION_FROM_NEW_VERSION)));
        tool.setTestIndexes(() -> testIndexes);

        final String refused = docs.refusal(tool, BuildToolCalls.context(), DocumentationWorld.args(args(Map.of(
                "Pipeline", "/Feeds/Acme"), null)));

        assertThat(refused).contains("Not promoted: production index ACME-INDEX lacks FileName, which the index "
                                     + "plan of a new version of its indexing pipeline writes", "a new Index doc of "
                                                                                                + "its own",
                "copy_pipeline");
        Mockito.verify(testIndexes, Mockito.never()).apply(any());
    }

    @Test
    void aProductionLuceneIndexTheBuildsPipelineWritesToGainsThePlansFieldsItLacks() {
        // A group joining another group's index (no new version of its indexing pipeline): the shared production
        // index gains the plan's fields at promotion, said in the review.
        world.inBuild(BUILD, PipelineDoc.TYPE, "ACME-Indexing", "ip");
        listed(doc(PipelineDoc.TYPE, "ip", "ACME-Indexing", null));
        final BuildTestIndexes testIndexes = Mockito.mock(BuildTestIndexes.class);
        final BuildTestIndexes.FieldAddition addition = new BuildTestIndexes.FieldAddition("prod-ix", "ACME-INDEX",
                List.of("FileName"), List.of(), BuildTestIndexes.Target.PRODUCTION);
        Mockito.when(testIndexes.promotionAdditions(any(), any(), any())).thenReturn(List.of(addition));
        Mockito.when(testIndexes.apply(any())).thenReturn(List.of("index doc ACME-INDEX gained fields FileName"));
        tool.setTestIndexes(() -> testIndexes);
        final Map<String, Object> destinations = Map.of("Pipeline", "/Feeds/Acme");

        final Map<String, Object> review = call(destinations, null);
        assertThat(review).containsEntry("index_changes", List.of("index ACME-INDEX: adds FileName (forward only: "
                                                                  + "documents indexed before don't have them)"));
        final Map<String, Object> promoted = docs.call(tool, BuildToolCalls.user(Map.of("value", true)).context(),
                DocumentationWorld.args(args(destinations, review.get("review_id"))));

        assertThat(promoted).containsKey("promoted");
        Mockito.verify(testIndexes).apply(List.of(addition));
    }

    @Test
    void aFollowOnIndexingTheNewEventsTwiceIsPassedOverAndSaidInTheReviewTheFormAndTheResult() {
        // The production indexing pipeline must not gain a follow-on filter reading the V1.1 Events while the
        // build's own indexing pipeline indexes them into the same index.
        final DocRef version = world.inBuild(BUILD, PipelineDoc.TYPE, "ACME-V1.1-Events", "ev2");
        world.add(PipelineDoc.TYPE, "ACME-V1.0-Events", world.folder("System/Feeds/Acme/Events/V1.0").uuid, "ev1");
        world.records().update(BUILD, version, entry -> entry.put("version_of", "ev1"));
        final Map<String, Object> listed = FakeBuildFacts.doc(PipelineDoc.TYPE, "ev2", "ACME-V1.1-Events", "version_of",
                "ev1");
        listed.put("role", "Events");
        docs.facts.docs.add(listed);
        final DocRef indexing = new DocRef(PipelineDoc.TYPE, "ip", "ACME - Indexing");
        final PromotionProcessing.FollowOn followOn = new PromotionProcessing.FollowOn(indexing,
                ProcessorFilter.builder().id(5).pipelineUuid("ip").enabled(true).build(),
                new DocRef(PipelineDoc.TYPE, "ev1", "ACME-V1.0-Events"), version);
        Mockito.when(processing.followOns(any(), any())).thenReturn(List.of(followOn));
        final String said = "'ACME - Indexing': no new filter, as 'ACME - Indexing V1.1' already indexes the Events "
                            + "of 'ACME-V1.1-Events' into the same index";
        Mockito.when(processing.withoutDoubleIndexing(any(), any(), any())).thenReturn(
                new PromotionProcessing.Followed(List.of(), List.of(said)));
        Mockito.when(processing.createPromotionFilters(any(), any(), any(), any(), any(), any())).thenReturn(List.of());
        final Map<String, Object> destinations = Map.of();

        final Map<String, Object> shown = call(destinations, null);

        assertThat(shown).doesNotContainKey("follow_on_filters")
                .containsEntry("follow_on_filters_passed_over", List.of(said));
        // Bound to the layout shown, its details shown first too.
        assertThat(String.valueOf(approvalForm(destinations, shown.get("review_id"))))
                .contains("filters not added for pipelines reading the earlier version");
        final Map<String, Object> promoted = docs.call(tool, BuildToolCalls.answering(Map.of("value", true)),
                DocumentationWorld.args(args(destinations, shown.get("review_id"))));
        assertThat(promoted).doesNotContainKey("follow_on_filters")
                .containsEntry("follow_on_filters_passed_over", List.of(said));
        Mockito.verify(processing, Mockito.never()).createFollowOnFilters(any(), any());
    }

    @Test
    void aFollowOnWithItsOwnNewVersionInTheBuildGainsNoFilterReadingTheNewEvents() {
        // A build making new versions of both the events pipeline and the CEF flattener reading its Events: the CEF
        // flattener's new version reads the new Events by its own filter, so its predecessor gains none (two filters
        // would make the CEF output twice once both were enabled).
        world.add(PipelineDoc.TYPE, "ACME-V1.0-Events", world.folder("System/Feeds/Acme/Events/V1.0").uuid, "ev1");
        world.add(PipelineDoc.TYPE, "ACME-V1.0-CEF", world.folder("System/Feeds/Acme/CEF/V1.0").uuid, "cef1");
        final DocRef events = world.inBuild(BUILD, PipelineDoc.TYPE, "ACME-V1.1-Events", "ev2");
        world.records().update(BUILD, events, entry -> entry.put("version_of", "ev1"));
        final DocRef cef = world.inBuild(BUILD, PipelineDoc.TYPE, "ACME-V1.1-CEF", "cef2");
        world.records().update(BUILD, cef, entry -> entry.put("version_of", "cef1"));
        final Map<String, Object> listedEvents = FakeBuildFacts.doc(PipelineDoc.TYPE, "ev2", "ACME-V1.1-Events",
                "version_of", "ev1");
        listedEvents.put("role", "Events");
        docs.facts.docs.add(listedEvents);
        final Map<String, Object> listedCef = FakeBuildFacts.doc(PipelineDoc.TYPE, "cef2", "ACME-V1.1-CEF",
                "version_of", "cef1");
        listedCef.put("role", "CEF");
        docs.facts.docs.add(listedCef);
        @SuppressWarnings("unchecked") final ArgumentCaptor<Predicate<DocRef>> outside =
                ArgumentCaptor.forClass(Predicate.class);
        Mockito.when(processing.followOns(any(), outside.capture())).thenReturn(List.of());

        call(Map.of(), null);

        assertThat(outside.getValue().test(new DocRef(PipelineDoc.TYPE, "cef1", "ACME-V1.0-CEF"))).isFalse();
        assertThat(outside.getValue().test(new DocRef(PipelineDoc.TYPE, "other", "OTHER-Indexing"))).isTrue();
    }

    @Test
    void inTheChatPromotionOffersStandingInstructionsFromTheUsersChats() {
        exists("System/Feeds/Acme");
        world.inBuild(BUILD, PipelineDoc.TYPE, "ACME-Events", "p");
        final DocRef documentation = world.inBuild(BUILD, DocumentationDoc.TYPE, "ACME-Events", "d");
        world.docs.put("d", ((DocumentationDoc) world.docs.get("d")).copy()
                .data(DocumentationVersions.withPending("# ACME-Events\n\nDoors.", "", "Created", "jane (agent)",
                        "", Instant.parse("2026-10-20T00:00:00Z"))).build());
        listed(doc(PipelineDoc.TYPE, "p", "ACME-Events", null), doc(DocumentationDoc.TYPE, "d", "ACME-Events", null));
        final Map<String, Object> destinations = Map.of("Pipeline", "/Feeds/Acme");
        final BuildToolCalls.FormUser user = BuildToolCalls.user(Map.of("value", true));

        final Map<String, Object> shown = docs.call(tool, user.chatContext(),
                DocumentationWorld.args(args(destinations, null)));
        final Map<String, Object> promoted = docs.call(tool, user.chatContext(),
                DocumentationWorld.args(args(destinations, shown.get("review_id"))));

        assertThat(world.documentAccess.path(documentation)).isEqualTo("/Feeds/Acme");
        assertThat(String.valueOf(promoted.get("standing_instructions")))
                .contains("call instruction_evidence", "offer once", "propose_instructions", "Don't offer if it "
                                                                                           + "finds none");
    }

    @Test
    void itAsksTheUserItselfBeforeEveryChange() {
        // promote_build is no read-only tool, and confirms itself, so /mcp doesn't approve the call as a whole as
        // well.
        assertThat(tool.isReadOnly()).isFalse();
        assertThat(tool.confirmsItself()).isTrue();
        assertThat(tool.definition().description()).startsWith("Onboarding step 18 of 18 (promoted): ");
    }

    @Test
    void roleFoldersPromotionLeavesEmptyAreRemovedButNotOnesStillHoldingAnything() {
        // A folder that isn't a role's keeps the build folder alive, so it isn't removed whole: promotion left an
        // empty Events folder behind (as in TestE2eProductionHandEdits).
        final Map<String, Object> destinations = buildWithTestData();
        final String buildPath = "System/" + BuildWorld.WORKSPACE + "/" + BUILD;
        world.move("p", world.folder(buildPath + "/Events").uuid);
        world.folder(buildPath + "/Indexing/Notes");
        final BuildWorld.Node secret = world.add(XsltDoc.TYPE, "Secret", world.folder(buildPath + "/Reference").uuid,
                "secret");
        world.hidden.add(secret.uuid);
        final String scratch = world.folder(buildPath + "/Scratch").uuid;
        final BuildToolCalls.FormUser user = BuildToolCalls.user(Map.of("value", true));

        final Map<String, Object> promoted = promote(user, destinations);

        assertThat(world.documentAccess.path(new DocRef(PipelineDoc.TYPE, "p"))).isEqualTo("/Feeds/Acme");
        final List<String> left = world.nodes.get(world.folder(buildPath).uuid).children.stream()
                .map(uuid -> world.nodes.get(uuid).name)
                .toList();
        // Events, emptied by the move, goes; a role folder holding a folder or a doc the user can't see stays, and
        // so does a folder that isn't a role's.
        // The survey doc is tidied up, and the record, then keeping nothing, with it.
        assertThat(left).containsExactlyInAnyOrder("Indexing", "Reference", "Scratch");
        assertThat(world.nodes).containsKeys("secret", scratch);
        assertThat(asList(promoted.get("promoted"))).contains("removed the build's empty folder: Events");
    }

    // A build with test data, and the destinations to promote it with: its test feed (2 streams, 3 KiB), its Lucene
    // test index (3 shards) standing in for a production index, the -VERIFY dashboard on it, a pipeline and its
    // documentation to promote, its survey doc, and a production feed and pipeline beside where it goes.
    private Map<String, Object> buildWithTestData() {
        exists("System/Feeds/Acme");
        final String production = world.folder("System/Feeds/Acme").uuid;
        world.add(FeedDoc.TYPE, "ACME", production, "prod-feed");
        world.add(PipelineDoc.TYPE, "ACME-Prod", production, "prod-p");
        world.add(LuceneIndexDoc.TYPE, "ACME-INDEX", production, "prod-ix");
        world.inBuild(BUILD, FeedDoc.TYPE, "ACME" + OutputFeeds.TEST_FEED, "t");
        final DocRef index = world.inBuild(BUILD, LuceneIndexDoc.TYPE, "ACME-INDEX" + BuildTestIndexes.TEST_INDEX,
                "ti");
        world.records().update(BUILD, index, entry -> entry.put(BuildTestIndexes.TEST_INDEX_FOR, "prod-ix"));
        world.inBuild(BUILD, DashboardDoc.TYPE, "ACME-INDEX-MCP-TEST-VERIFY", "vd");
        world.docs.put("vd", DashboardDoc.builder().uuid("vd").name("ACME-INDEX-MCP-TEST-VERIFY").version("v0")
                .dashboardConfig(DashboardConfig.builder().components(List.of(ComponentConfig.builder()
                        .type("query").id("query").name("Query")
                        .settings(QueryComponentSettings.builder()
                                .dataSource(new DocRef(LuceneIndexDoc.TYPE, "ti")).build())
                        .build())).build())
                .build());
        world.inBuild(BUILD, DocumentationDoc.TYPE, "ACME - Survey", "s");
        world.inBuild(BUILD, PipelineDoc.TYPE, "ACME-Events", "p");
        world.inBuild(BUILD, DocumentationDoc.TYPE, "ACME-Events", "d");
        world.docs.put("d", ((DocumentationDoc) world.docs.get("d")).copy()
                .data(DocumentationVersions.withPending("# ACME-Events\n\nDoors.", "", "Created", "jane (agent)",
                        "", Instant.parse("2026-10-20T00:00:00Z"))).build());
        listed(doc(FeedDoc.TYPE, "t", "ACME" + OutputFeeds.TEST_FEED, null),
                doc(LuceneIndexDoc.TYPE, "ti", "ACME-INDEX" + BuildTestIndexes.TEST_INDEX, null),
                doc(DashboardDoc.TYPE, "vd", "ACME-INDEX-MCP-TEST-VERIFY", null),
                doc(DocumentationDoc.TYPE, "s", "ACME - Survey", null),
                doc(PipelineDoc.TYPE, "p", "ACME-Events", null),
                doc(DocumentationDoc.TYPE, "d", "ACME-Events", null));
        final BuildTestIndexes testIndexes = Mockito.mock(BuildTestIndexes.class);
        Mockito.when(testIndexes.testIndexes(BUILD)).thenReturn(Map.of("ti", "prod-ix"));
        tool.setTestIndexes(() -> testIndexes);
        Mockito.when(metaService.findRows(any())).thenReturn(new ResultPage<>(List.of(row(1, "1024"),
                row(2, "2048"))));
        Mockito.when(metaService.updateStatus(any(FindMetaCriteria.class), Mockito.<Status>isNull(),
                Mockito.eq(Status.DELETED))).thenReturn(2);
        Mockito.when(indexResource.find(any())).thenReturn(new ResultPage<>(List.of(shard(1), shard(2), shard(3))));
        Mockito.when(indexResource.reset("ti")).thenReturn(3L);
        return Map.of("Pipeline", "/Feeds/Acme");
    }

    @Test
    void inStroomsChatOneCallShowsTheLayoutAndTidyUpRightAboveTheApprovalAndPromotesOnItsAnswer() {
        // An agent told to show a review and call again retyped the layout and ended its turn on "Do you approve?",
        // the user answering in prose. In the chat the layout and every detail are shown right above the approval's
        // form, asked in the same call: no review round.
        final Map<String, Object> destinations = buildWithTestData();
        final BuildToolCalls.FormUser user = BuildToolCalls.user(Map.of("value", true)).showingTables();

        final Map<String, Object> promoted = docs.call(tool, user.chatContext(), DocumentationWorld.args(args(
                destinations, null)));

        assertThat(promoted).doesNotContainKey("review_id").containsKey("promoted").containsKey("tidied_up");
        assertThat(user.shown()).singleElement().asString().startsWith("Promote build '" + BUILD + "'")
                .doesNotContain("as shown in the chat", "as listed in the chat");
        // The layout as a tree, then the details, every tidy-up item listed, right above the form.
        assertThat(user.chat()).hasSize(2);
        assertThat(user.chat().getFirst()).startsWith("table: ### Promote the build\n\nPromoting build '" + BUILD
                                                      + "' moves its documents")
                .contains("#### Where the build's documents will go\n\n```\nSystem/Feeds/Acme/\n",
                        "Folders:\n\n- [System/Feeds/Acme](", "Test feed 'ACME-MCP-TEST':",
                        "Test index 'ACME-INDEX-MCP-TEST':")
                // Each once: in the layout, not listed again under it.
                .doesNotContain("#### Tidy-up")
                .doesNotContain("as shown in the chat", "as listed in the chat");
        assertThat(user.chat()).last().asString().startsWith("form: Promote build '" + BUILD + "'");
    }

    @Test
    void aPromotedDocumentationNamingTheBuildsTestFeedIsWarnedOfRightAboveTheApproval() {
        // The test feed is never promoted and is tidied up after promotion: documentation promoted naming it names a
        // feed production doesn't have.
        final Map<String, Object> destinations = buildWithTestData();
        world.docs.put("d", ((DocumentationDoc) world.docs.get("d")).copy()
                .data("# ACME-Events\n\nIt reads the Events of acme-mcp-test.").build());
        final BuildToolCalls.FormUser user = BuildToolCalls.user(Map.of("value", true)).showingTables();

        final Map<String, Object> promoted = docs.call(tool, user.chatContext(), DocumentationWorld.args(args(
                destinations, null)));

        assertThat(user.chat().getFirst()).containsIgnoringCase("Documentation 'ACME-Events' names the build's test "
                                                                + "feed 'ACME-MCP-TEST', which isn't promoted")
                .contains("write_documentation to name the production feed the pipeline reads instead");
        assertThat(asList(promoted.get("promoted_with_warnings"))).singleElement().asString()
                .contains("'ACME-MCP-TEST'");
    }

    @Test
    void aPromotedDocumentationNamingNoTestFeedIsNotWarnedOf() {
        // Names that only start with the test feed's, or the production feed's own, are not the test feed.
        final Map<String, Object> destinations = buildWithTestData();
        world.docs.put("d", ((DocumentationDoc) world.docs.get("d")).copy()
                .data("# ACME-Events\n\nIt reads ACME, not ACME-MCP-TESTING.").build());

        assertThat(String.valueOf(review(destinations))).doesNotContain("names the build's test feed");
    }

    @Test
    void overMcpTheLayoutStopsTheCallOnceThenTheSameCallAsksItsApproval() {
        final Map<String, Object> destinations = buildWithTestData();
        final BuildToolCalls.FormUser user = BuildToolCalls.user(Map.of("value", true));

        final Map<String, Object> stopped = ShownFirst.once(tool, BuildToolCalls.call(ToolName.PROMOTE_BUILD.id(),
                DocumentationWorld.args(args(destinations, null))), user.context());

        assertThat(stopped).containsEntry("status", "needs_showing").doesNotContainKey("review_id");
        assertThat(String.valueOf(stopped.get("table"))).startsWith("### Promote the build\n\n")
                .contains("```\nSystem/Feeds/Acme/\n", "Folders:\n\n- [System/Feeds/Acme](",
                        "Test feed 'ACME-MCP-TEST':");
        assertThat(user.shown()).isEmpty();
        Mockito.verify(metaService, Mockito.never()).updateStatus(any(FindMetaCriteria.class), any(), any());

        // The same call made again: no second stop, the approval asked, and on its answer promoted.
        final Map<String, Object> promoted = ShownFirst.once(tool, BuildToolCalls.call(ToolName.PROMOTE_BUILD.id(),
                DocumentationWorld.args(args(destinations, null))), user.context());

        assertThat(user.shown()).singleElement().asString().startsWith("Promote build '" + BUILD + "'");
        assertThat(promoted).containsKey("promoted").containsKey("tidied_up");
    }

    // Shown and approved in the user's form, in one call: the promotion's result.
    private Map<String, Object> promote(final BuildToolCalls.FormUser user, final Map<String, Object> destinations) {
        return docs.call(tool, user.context(), DocumentationWorld.args(args(destinations, null)));
    }

    // The roles' forms answered and the approval declined, in one call where forms can be shown; then the layout as a
    // client without forms is given it to review (the user's choices kept in the build's record).
    private Map<String, Object> chosen(final ToolCallContext context, final Map<String, Object> destinations) {
        assertThat(docs.refusal(tool, context, DocumentationWorld.args(args(destinations, null))))
                .startsWith("The user did not agree to: Promote build");
        return review(destinations);
    }

    // A stream of the size given (its File Size attribute).
    private static MetaRow row(final long id, final String size) {
        return new MetaRow(Meta.builder().id(id).build(), null, Map.of(MetaFields.FILE_SIZE.getFldName(), size));
    }

    private static IndexShard shard(final long id) {
        return IndexShard.builder().id(id).indexUuid("ti").status(IndexShard.IndexShardStatus.CLOSED).build();
    }

    private Map<String, Object> review(final Map<String, Object> destinations) {
        final Map<String, Object> args = new LinkedHashMap<>();
        args.put("build", BUILD);
        args.put("destinations", destinations);
        final Map<String, Object> shown = docs.call(tool, BuildToolCalls.context(), DocumentationWorld.args(args));
        assertThat(shown).containsEntry("status", "needs_review");
        return shown;
    }

    // A call from a client without forms: the layout to review, or the refusal to promote without a form.
    // A call's context in one chat, its workspace the one given (what the chat remembers between calls).
    private static ToolCallContext inStroomChat(final UserQuestions questions, final SessionWorkspace workspace) {
        return ToolCallContext.builder(ToolSession.chat(1))
                .userQuestions(questions)
                .workspace(workspace)
                .build();
    }

    private static ToolCallContext inChat(final UserQuestions questions, final SessionWorkspace workspace) {
        return ToolCallContext.builder(new ToolSession(ToolSession.Kind.MCP, "mcp-session-1",
                        new ToolCaller(ToolCaller.Kind.EXTERNAL_CLIENT, "A test client")))
                .userQuestions(questions)
                .workspace(workspace)
                .build();
    }

    // A chat's workspace, its files kept in memory.
    private static SessionWorkspace memoryWorkspace() {
        final Map<String, String> files = new LinkedHashMap<>();
        final ChatWorkspace chat = Mockito.mock(ChatWorkspace.class);
        Mockito.when(chat.write(Mockito.anyInt(), any(WorkspacePath.class), Mockito.anyString(), any()))
                .thenAnswer(inv -> {
                    files.put(String.valueOf((Object) inv.getArgument(1)), inv.getArgument(2));
                    return files.size();
                });
        Mockito.when(chat.find(Mockito.anyInt(), any(WorkspacePath.class))).thenAnswer(inv ->
                files.containsKey(String.valueOf((Object) inv.getArgument(1)))
                        ? Optional.of(1)
                        : Optional.empty());
        Mockito.when(chat.readLines(Mockito.anyInt(), any(WorkspacePath.class), Mockito.anyLong(),
                Mockito.anyInt())).thenAnswer(inv ->
                List.of(files.get(String.valueOf((Object) inv.getArgument(1))).split("\n", -1)));
        return new SessionWorkspace(chat, 1);
    }

    private Map<String, Object> call(final Map<String, Object> destinations, final Object reviewed) {
        return docs.call(tool, BuildToolCalls.context(), DocumentationWorld.args(args(destinations, reviewed)));
    }

    // The approval form a call from a client that shows forms asks, its details shown first; the user declines it,
    // so nothing is promoted.
    private Map<String, Object> approvalForm(final Map<String, Object> destinations, final Object reviewed) {
        final BuildToolCalls.FormUser user = BuildToolCalls.declining();
        assertThat(docs.refusal(tool, user.context(), DocumentationWorld.args(args(destinations, reviewed))))
                .startsWith("The user did not agree to: Promote build");
        assertThat(user.forms()).last().satisfies(form -> assertThat(form).containsEntry("status", "needs_approval"));
        return user.forms().getLast();
    }

    private static Map<String, Object> args(final Map<String, Object> destinations, final Object reviewed) {
        final Map<String, Object> args = new LinkedHashMap<>();
        args.put("build", BUILD);
        args.put("destinations", destinations);
        if (reviewed != null) {
            args.put("reviewed", reviewed);
        }
        return args;
    }

    // A module XSLT in the build, marked as the generator marks it.
    private void module(final String uuid, final String name, final String kind, final String group) {
        world.inBuild(BUILD, XsltDoc.TYPE, name, uuid);
        world.docs.put(uuid, XsltDoc.builder().uuid(uuid).name(name).version("v0")
                .data("<xsl:stylesheet xmlns:xsl=\"http://www.w3.org/1999/XSL/Transform\" xmlns:mcp=\""
                      + MappingFacts.MCP_NS + "\" version=\"3.0\"><mcp:module kind=\"" + kind + "\""
                      + (group == null
                        ? ""
                        : " name=\"" + group + "\" mode=\"m365\"") + "/></xsl:stylesheet>")
                .build());
    }

    // A feed's common module, marked as the generator marks it, with the text given.
    private static String commonModule(final String text) {
        return "<xsl:stylesheet xmlns:xsl=\"http://www.w3.org/1999/XSL/Transform\" xmlns:mcp=\"" + MappingFacts.MCP_NS
               + "\" version=\"3.0\"><mcp:module kind=\"common\"/>\n<xsl:variable name=\"v\">" + text
               + "</xsl:variable>\n</xsl:stylesheet>";
    }

    // A sibling feed beside ACME's folder (System/Feeds/Acme), its events pipeline under its own folder and its
    // indexing pipeline under System/Elastic Indices.
    private void siblingWithIndexingElsewhere() {
        exists("System/Feeds/Acme", "System/Elastic Indices/Beta/V1.0", "System/Feeds/Beta/Events/V1.0");
        world.add(FeedDoc.TYPE, "BETA", world.folder("System/Feeds/Beta").uuid, "beta");
        Mockito.when(docs.pipelineIndex.read()).thenReturn(Map.of(
                "beta-ev", new PipelineIndex.Entry("beta-ev", "BETA-V1.0-Events", "System/Feeds/Beta/Events/V1.0",
                        "template", null),
                "beta-ix", new PipelineIndex.Entry("beta-ix", "BETA-V1.0-Indexing", "System/Elastic Indices/Beta/V1.0",
                        "template", null)));
        docs.facts.stages.put("beta-ev", "translation");
        docs.facts.stages.put("beta-ix", "indexing");
    }

    // Production feed ABC-FEED in a folder named after it, the build's pipelines working from it: the feed's folder.
    private String abcFeed() {
        final String own = "System/Feeds and Translations/ABC/ABC-FEED";
        world.add(FeedDoc.TYPE, "ABC-FEED", world.folder(own).uuid, "abc");
        Mockito.when(docs.pipelineIndex.named(FeedDoc.TYPE, "ABC-FEED", 20))
                .thenReturn(List.of(new DocRef(FeedDoc.TYPE, "abc", "ABC-FEED")));
        docs.facts.sources = List.of("ABC-FEED");
        listed(doc(PipelineDoc.TYPE, "ev", "ABC-FEED-V1.0-EVENTS", "Events"),
                doc(PipelineDoc.TYPE, "ix", "ABC-FEED-V1.0-INDEXING", "Indexing"));
        return own;
    }

    // A build whose pipeline uses its new splitter and XSLT (which imports its helpers and reads a dictionary
    // importing another), beside the splitter it replaced (with its documentation) and an XSLT nothing imports.
    private Map<String, Object> buildWithAReplacedSplitter() {
        exists("System/Feeds/Acme");
        world.inBuild(BUILD, FeedDoc.TYPE, "ACME", "f");
        world.inBuild(BUILD, PipelineDoc.TYPE, "ACME-V1.0-Events", "ev");
        world.inBuild(BUILD, TextConverterDoc.TYPE, "ACME-V1.0-Splitter", "ds");
        world.inBuild(BUILD, TextConverterDoc.TYPE, "ACME-V1.0-Splitter-OLD", "old");
        world.inBuild(BUILD, DocumentationDoc.TYPE, "ACME-V1.0-Splitter-OLD", "old-doc");
        world.inBuild(BUILD, XsltDoc.TYPE, "ACME-V1.0-Events", "x");
        world.inBuild(BUILD, XsltDoc.TYPE, "ACME Helpers", "h");
        world.inBuild(BUILD, XsltDoc.TYPE, "ACME Unused", "unused");
        world.inBuild(BUILD, DictionaryDoc.TYPE, "ACME Words", "dict");
        world.inBuild(BUILD, DictionaryDoc.TYPE, "ACME Lists", "lists");
        world.docs.put("x", XsltDoc.builder().uuid("x").name("ACME-V1.0-Events").version("v0")
                .data("<xsl:stylesheet><xsl:import href=\"ACME Helpers\"/>"
                      + "<xsl:variable name=\"w\" select=\"stroom:dictionary('ACME Words')\"/></xsl:stylesheet>")
                .build());
        world.docs.put("dict", DictionaryDoc.builder().uuid("dict").name("ACME Words").version("v0")
                .imports(List.of(new DocRef(DictionaryDoc.TYPE, "lists", "ACME Lists"))).build());
        world.docs.put("ev", PipelineDoc.builder().uuid("ev").name("ACME-V1.0-Events").version("v0")
                .pipelineData(new PipelineDataBuilder()
                        .addProperty(new PipelineProperty("dsParser", "textConverter", new PipelinePropertyValue(
                                new DocRef(TextConverterDoc.TYPE, "ds", "ACME-V1.0-Splitter"))))
                        .addProperty(new PipelineProperty("translationFilter", "xslt", new PipelinePropertyValue(
                                new DocRef(XsltDoc.TYPE, "x", "ACME-V1.0-Events"))))
                        .build())
                .build());
        listed(doc(FeedDoc.TYPE, "f", "ACME", null), doc(PipelineDoc.TYPE, "ev", "ACME-V1.0-Events", "Events"),
                doc(TextConverterDoc.TYPE, "ds", "ACME-V1.0-Splitter", "Events"),
                doc(TextConverterDoc.TYPE, "old", "ACME-V1.0-Splitter-OLD", "Events"),
                doc(DocumentationDoc.TYPE, "old-doc", "ACME-V1.0-Splitter-OLD", "Events"),
                doc(XsltDoc.TYPE, "x", "ACME-V1.0-Events", "Events"), doc(XsltDoc.TYPE, "h", "ACME Helpers", "Events"),
                doc(XsltDoc.TYPE, "unused", "ACME Unused", "Events"),
                doc(DictionaryDoc.TYPE, "dict", "ACME Words", "Events"),
                doc(DictionaryDoc.TYPE, "lists", "ACME Lists", "Events"));
        return Map.of("Feed", "/Feeds/Acme");
    }

    // A call's context from an MCP client whose forms the user given answers.
    private static ToolCallContext asking(final UserQuestions questions) {
        return ToolCallContext.builder(new ToolSession(ToolSession.Kind.MCP, "mcp-session-1",
                        new ToolCaller(ToolCaller.Kind.EXTERNAL_CLIENT, "A test client")))
                .userQuestions(questions)
                .build();
    }

    // A build of production feed ENDPOINT-LOGS-V1.0-EVENTS in System/Feeds/Endpoint, a sibling feed's
    // pipelines in its own role folders under System/Feeds, and the build's Events and Indexing pipelines.
    private void endpointFeed() {
        final String own = "System/Feeds/Endpoint";
        world.add(FeedDoc.TYPE, "ENDPOINT-LOGS-V1.0-EVENTS", world.folder(own).uuid, "endpoint");
        Mockito.when(docs.pipelineIndex.named(FeedDoc.TYPE, "ENDPOINT-LOGS-V1.0-EVENTS", 20))
                .thenReturn(List.of(new DocRef(FeedDoc.TYPE, "endpoint", "ENDPOINT-LOGS-V1.0-EVENTS")));
        docs.facts.sources = List.of("ENDPOINT-LOGS-V1.0-EVENTS");
        exists("System/Feeds/Firewall/Events/V1.0", "System/Feeds/Firewall/Indexing/V1.0");
        world.add(FeedDoc.TYPE, "FIREWALL", world.folder("System/Feeds/Firewall").uuid, "firewall");
        Mockito.when(docs.pipelineIndex.read()).thenReturn(Map.of(
                "fw-ev", new PipelineIndex.Entry("fw-ev", "FIREWALL-V1.0-Events", "System/Feeds/Firewall/Events/V1.0",
                        "template", null),
                "fw-ix", new PipelineIndex.Entry("fw-ix", "FIREWALL-V1.0-Indexing",
                        "System/Feeds/Firewall/Indexing/V1.0", "template", null)));
        docs.facts.stages.put("fw-ev", "translation");
        docs.facts.stages.put("fw-ix", "indexing");
        listed(doc(PipelineDoc.TYPE, "ev", "Endpoint-Logs-V1.0-Events", "Events"),
                doc(PipelineDoc.TYPE, "ix", "Endpoint-Logs-V1.0-Indexing", "Indexing"));
    }

    // A form's answer: every choice the option given (the first, for null), every text field the text given.
    private static ElicitResult answerAll(final Map<String, Object> schema, final String option, final String typed) {
        final Map<String, Object> content = new LinkedHashMap<>();
        asMap(schema.get("properties")).forEach((key, field) -> {
            final Object options = asMap(field).get("enum");
            if (options instanceof final List<?> list) {
                content.put(key, option == null
                        ? list.getFirst()
                        : option);
            } else if (typed != null) {
                content.put(key, typed);
            }
        });
        return new ElicitResult(ElicitResult.Action.ACCEPT, content);
    }

    @SuppressWarnings("unchecked")
    private static List<Object> asList(final Object value) {
        return (List<Object>) value;
    }

    // The folders, made.
    // A feed's source notes: the summary, and each group's catalogue of one confirmed event type.
    private static String groupNotes(final String summary, final Map<String, String> typeIdByGroup) {
        final List<Map<String, Object>> entries = new ArrayList<>();
        typeIdByGroup.forEach((group, typeId) -> {
            final Map<String, Object> type = new LinkedHashMap<>();
            type.put("type_id", typeId);
            type.put("event_detail", "Authenticate");
            type.put("recognised_by", List.of(Map.of("when", List.of(Map.of("field", "action", "equals",
                    typeId)))));
            type.put("status", "confirmed");
            final Map<String, Object> entry = new LinkedHashMap<>();
            entry.put(GroupCatalogues.GROUP, group);
            entry.put(SourceNotes.EVENT_TYPES, List.of(type));
            entry.put(SourceNotes.CATCH_ALL, Map.of("status", "confirmed"));
            entries.add(entry);
        });
        final Map<String, Object> block = new LinkedHashMap<>();
        block.put("source", "ACME");
        block.put("summary", summary);
        block.put("fields", List.of());
        block.put(GroupCatalogues.CATALOGUES, entries);
        return "# ACME source notes\n\n" + summary + "\n\n" + SourceNotes.block(block) + "\n";
    }

    private void exists(final String... folders) {
        for (final String folder : folders) {
            world.folder(folder);
        }
    }

    @SafeVarargs
    private void listed(final Map<String, Object>... listedDocs) {
        docs.facts.docs.addAll(List.of(listedDocs));
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> asMap(final Object value) {
        return (Map<String, Object>) value;
    }

    private static Map<String, Object> doc(final String type, final String uuid, final String name, final String role) {
        return FakeBuildFacts.doc(type, uuid, name, "role", role);
    }

    private static Map<String, Object> docWorkingCopy(final Map<String, Object> doc, final String of) {
        final Map<String, Object> copy = new LinkedHashMap<>(doc);
        copy.put("working_copy_of", of);
        return copy;
    }

    // The build's start: pipeline 'ACME-Events' (p) described in place, its translation XSLT px, its notes beside
    // it notes-beside.
    private static Map<String, Object> inPlace() {
        return Map.of("choice", InPlaceInduction.IN_PLACE, "pipeline", Map.of("name", "ACME-Events", "uuid", "p"),
                InPlaceInduction.IN_PLACE, Map.of(InPlaceInduction.XSLT, Map.of("type", XsltDoc.TYPE, "uuid", "px",
                        "name", "ACME-Events"), "notes", Map.of("type", DocumentationDoc.TYPE, "uuid",
                        "notes-beside", "name", "ACME - Source notes")));
    }


    @Test
    void aPipelinesDocumentationGoesWithThePipelineWhenAnIndexSharesItsName() {
        // The index doc named as the events pipeline is: the pipeline's documentation, of that name too, goes beside
        // the pipeline, not into the index's folder.
        final Map<String, Object> index = FakeBuildFacts.doc(ElasticIndexDoc.TYPE, "ix", "ACME Group V1.0");
        final Map<String, Object> pipeline = FakeBuildFacts.doc(PipelineDoc.TYPE, "pp", "ACME Group V1.0");
        final Map<String, Object> doc = FakeBuildFacts.doc(DocumentationDoc.TYPE, "dd", "ACME Group V1.0");
        final Map<String, Object> evaluation = FakeBuildFacts.doc(DocumentationDoc.TYPE, "ee",
                "ACME Group V1.0" + WriteDocumentationTool.EVALUATION);
        final List<PromotionLayout.Step> plan = new ArrayList<>(List.of(
                new PromotionLayout.Step(index, PromotionLayout.MOVE, "System/Elastic Indices/ACME/V1.0", "Indexing"),
                new PromotionLayout.Step(pipeline, PromotionLayout.MOVE, "System/Feeds/ACME/Events/V1.0", "Events"),
                new PromotionLayout.Step(doc, PromotionLayout.MOVE, "System/Feeds/ACME", null),
                new PromotionLayout.Step(evaluation, PromotionLayout.MOVE, "System/Feeds/ACME", null)));

        PromoteBuildTool.besideWhatItDocuments(plan, Map.of());

        assertThat(plan.get(2).target()).isEqualTo("System/Feeds/ACME/Events/V1.0");
        assertThat(plan.get(2).role()).isEqualTo("Events");
        assertThat(plan.get(3).target()).isEqualTo("System/Feeds/ACME/Events/V1.0");
        // An index's own documentation, with no pipeline of its name, still goes beside the index.
        final List<PromotionLayout.Step> alone = new ArrayList<>(List.of(
                new PromotionLayout.Step(index, PromotionLayout.MOVE, "System/Elastic Indices/ACME/V1.0", "Indexing"),
                new PromotionLayout.Step(doc, PromotionLayout.MOVE, "System/Feeds/ACME", null)));
        PromoteBuildTool.besideWhatItDocuments(alone, Map.of());
        assertThat(alone.get(1).target()).isEqualTo("System/Elastic Indices/ACME/V1.0");
    }

    // --------------------------------------------------------------------------------


    /// A user of a client that shows forms, answering each form in turn as given (the last answer again after the
    /// rest), keeping each form's message and fields. As the chat does (McpElicitations finds a call's form by its
    /// id), a form asked again under an id already answered is given that answer again, unshown: a re-ask the
    /// tool doesn't tell apart by its id never reaches the user.
    private static final class SequencedUser implements UserQuestions {

        private final List<BiFunction<Map<String, Object>, String, ElicitResult>> answers;
        private final List<String> intros = new ArrayList<>();
        private final List<Map<String, Object>> schemas = new ArrayList<>();
        private final Map<String, ElicitResult> answeredById = new LinkedHashMap<>();

        private SequencedUser(final List<BiFunction<Map<String, Object>, String, ElicitResult>> answers) {
            this.answers = answers;
        }

        List<String> intros() {
            return intros;
        }

        List<Map<String, Object>> schemas() {
            return schemas;
        }

        @Override
        public boolean canAsk() {
            return true;
        }

        @Override
        public ElicitResult ask(final String toolName,
                                final String callId,
                                final String intro,
                                final Map<String, Object> form) {
            if (callId != null && answeredById.containsKey(callId)) {
                return answeredById.get(callId);
            }
            intros.add(intro);
            schemas.add(form);
            final ElicitResult answer = answers.get(Math.min(answers.size(), intros.size()) - 1).apply(form, intro);
            if (callId != null) {
                answeredById.put(callId, answer);
            }
            return answer;
        }
    }
}
