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

import stroom.ai.impl.tools.JsonValues;
import stroom.docref.DocRef;
import stroom.documentation.shared.DocumentationDoc;
import stroom.feed.shared.FeedDoc;
import stroom.pipeline.shared.PipelineDoc;
import stroom.pipeline.shared.TextConverterDoc;
import stroom.pipeline.shared.XsltDoc;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;

/// The build record, and the clean steps, verifications and validations kept in it: in a fixed format, so a record
/// already in Stroom (`stored-build-record.md` is one) still reads, and is written back as it was.
class TestBuildRecords {

    private static final String BUILD = "acme-v1";
    private static final DocRef P = new DocRef(PipelineDoc.TYPE, "p", "Acme");

    private final BuildWorld world = new BuildWorld();
    private final BuildRecords records = world.records();

    @BeforeEach
    void setUp() {
        // The template sets the text converter; the pipeline sets its own XSLT.
        PipelineLayers.given(world.pipelineService, "p", PipelineLayers.of(
                PipelineLayers.layer("t")
                        .chain("dsParser", "DSParser", "translationFilter", "XSLTFilter")
                        .property("dsParser", "textConverter", new DocRef(TextConverterDoc.TYPE, "tc", "shared")),
                PipelineLayers.layer("p")
                        .property("translationFilter", "xslt", new DocRef(XsltDoc.TYPE, "x", "Acme"))));
        code("<xsl:stylesheet>v1</xsl:stylesheet>");
        world.docs.put("tc", TextConverterDoc.builder().uuid("tc").name("shared").data("template code").build());
        world.inBuild(BUILD, PipelineDoc.TYPE, "Acme", "p");
        world.inBuild(BUILD, PipelineDoc.TYPE, "Other", "q");
    }

    // A form's detail shown first over /mcp, marked in the record for another MCP session of the build to find.
    @Test
    void aShownMarkIsKeptOnlyWhereTheBuildHasARecordAndOldMarksAreDropped() {
        assertThat(records.rememberShownMark(BUILD, "k1", "d1", 1_000L)).isFalse();
        assertThat(world.guard().folderContents(BUILD, true)).extracting(WriteGuard.BuildDoc::name)
                .doesNotContain(BuildRecords.NAME);
        assertThat(records.shownMark(BUILD, "k1")).isEmpty();

        records.rememberDraftChoice(BUILD, "made", true);
        assertThat(records.rememberShownMark(BUILD, "k1", "d1", 1_000L)).isTrue();
        assertThat(records.shownMark(BUILD, "k1")).isEqualTo(Map.of(ShownAgain.DIGEST, "d1", ShownAgain.AT, 1_000));
        assertThat(records.shownMark(BUILD, "k2")).isEmpty();
        assertThat(records.shownMark(null, "k1")).isEmpty();

        // Within the time kept, the first mark stays; past it, the next mark kept drops it.
        records.rememberShownMark(BUILD, "k2", "d2", 1_000L + BuildRecords.SHOWN_MARKS_KEPT_MS);
        assertThat(records.shownMark(BUILD, "k1")).containsEntry(ShownAgain.DIGEST, "d1");
        records.rememberShownMark(BUILD, "k3", "d3", 1_001L + BuildRecords.SHOWN_MARKS_KEPT_MS);
        assertThat(records.shownMark(BUILD, "k1")).isEmpty();
        assertThat(records.shownMark(BUILD, "k2")).containsEntry(ShownAgain.DIGEST, "d2");
        assertThat(records.draftChoice(BUILD, "made")).contains(true);
    }

    @Test
    void onlyThePipelinesOwnCodeIsFingerprinted() {
        final Map<String, String> prints = records.codeFingerprint("p", null);
        assertThat(prints).containsOnlyKeys("translationFilter");
        // The digest is fixed: were it to change, every clean step already recorded would no longer match.
        assertThat(prints.get("translationFilter"))
                .isEqualTo("61b12115efa32e92a6176df5b0526c120b8df483378e659a67ac1bec0f97152b");
        assertThat(BuildRecords.fingerprintDigest(prints)).isEqualTo("2ab6098c06a45eba");
    }

    @Test
    void theVersionHistoryCommentIsNotCode() {
        code("<!-- stroom-mcp version history\n| v1 | 2026-10-10 |\nend of version history -->\n"
             + "<xsl:stylesheet>v1</xsl:stylesheet>");
        assertThat(BuildRecords.fingerprintDigest(records.codeFingerprint("p", null))).isEqualTo("2ab6098c06a45eba");
    }

    @Test
    void aCleanDraftCountsOnceItIsSavedAndALaterEditDoesNot() {
        assertThat(records.steppedClean(P)).isFalse();
        final Map<String, String> draft = Map.of("translationFilter", "<xsl:stylesheet>v2</xsl:stylesheet>");
        assertThat(records.recordPassed(P, BuildRecords.STEPPED, draft, null)).contains("recorded");
        // The saved code is still v1.
        assertThat(records.steppedClean(P)).isFalse();
        code(draft.get("translationFilter"));
        assertThat(records.steppedClean(P)).isTrue();
        // Another node, or a restart: a fresh reader reads the same record.
        assertThat(new BuildWorldReader(world).records().steppedClean(P)).isTrue();
        code("<xsl:stylesheet>v3</xsl:stylesheet>");
        assertThat(records.steppedClean(P)).isFalse();
    }

    @Test
    void thePipelinesAPromotionMovedBeforeItStoppedAreKeptUntilTheirFiltersAreMade() {
        assertThat(records.movedWithoutFilters(BUILD)).isEmpty();
        records.rememberMovedWithoutFilters(BUILD, List.of(new DocRef(PipelineDoc.TYPE, "p", "ACME-Events")));
        // A second stop adds to them, each once.
        records.rememberMovedWithoutFilters(BUILD, List.of(new DocRef(PipelineDoc.TYPE, "p", "ACME-Events"),
                new DocRef(PipelineDoc.TYPE, "q", "ACME-CEF")));
        assertThat(new BuildWorldReader(world).records().movedWithoutFilters(BUILD)).containsExactly(
                new DocRef(PipelineDoc.TYPE, "p", "ACME-Events"), new DocRef(PipelineDoc.TYPE, "q", "ACME-CEF"));
        // None given: forgotten, their filters made.
        records.rememberMovedWithoutFilters(BUILD, List.of());
        assertThat(records.movedWithoutFilters(BUILD)).isEmpty();
        assertThat(records.movedWithoutFilters(null)).isEmpty();
    }

    @Test
    void theStreamsTheBuildUploadedAndSteppedAreItsSamplesAndNoOthers() {
        final DocRef feed = new DocRef(FeedDoc.TYPE, "nf", "ACME");
        assertThat(records.buildSampleStreams(BUILD, "nf")).isEmpty();
        records.addUploadedStream(BUILD, feed, 1L);
        records.addUploadedStream(BUILD, feed, 2L);
        records.addUploadedStream(BUILD, feed, 1L);
        // A user's own upload of a sample, once a pipeline of the build stepped it.
        records.update(BUILD, P, entry -> entry.put("stepped_streams", List.of(5, 6)));
        // Another feed's uploads aren't this feed's.
        records.addUploadedStream(BUILD, new DocRef(FeedDoc.TYPE, "of", "OTHER"), 9L);

        assertThat(new BuildWorldReader(world).records().entry(BUILD, "nf").get(BuildRecords.UPLOADED_STREAMS))
                .isEqualTo(List.of(1, 2));
        assertThat(new BuildWorldReader(world).records().buildSampleStreams(BUILD, "nf"))
                .containsExactlyInAnyOrder(1L, 2L, 5L, 6L);
        assertThat(records.buildSampleStreams(null, "nf")).isEmpty();
    }

    @Test
    void stagesSkippedAndIndexPlansAreKeptInTheRecordForAnyNode() {
        // Not kept in one node's memory, where skip_stage and an amended index plan would be lost to another node or a
        // restart.
        assertThat(records.skippedStages(BUILD)).isEmpty();
        records.rememberSkippedStage(BUILD, "2 indexing");
        records.rememberSkippedStage(BUILD, "2 indexing");
        assertThat(new BuildWorldReader(world).records().skippedStages(BUILD)).containsExactly("2 indexing");
        assertThat(records.skippedStages(null)).isEmpty();

        assertThat(records.indexPlan(BUILD, "acme-v1")).isEmpty();
        records.rememberIndexPlan(BUILD, "acme-v1", Map.of("index_name", "acme-v1", "fields", List.of()));
        records.rememberIndexPlan(BUILD, "acme-v2", Map.of("index_name", "acme-v2", "fields", List.of()));
        assertThat(new BuildWorldReader(world).records().indexPlan(BUILD, "acme-v1"))
                .contains(Map.of("index_name", "acme-v1", "fields", List.of()));
        assertThat(records.indexPlan(BUILD, null)).isEmpty();
        // The index planned last, last (save_xslt takes its plan when nothing else names one).
        assertThat(records.indexPlannedLast(BUILD)).contains("acme-v2");
        records.rememberIndexPlan(BUILD, "acme-v1", Map.of("index_name", "acme-v1", "fields", List.of()));
        assertThat(new BuildWorldReader(world).records().indexPlannedLast(BUILD)).contains("acme-v1");
        assertThat(records.indexPlannedLast(null)).isEmpty();
    }

    @Test
    void recordsAreKeptInTheBuildRecordNotAsTags() {
        // Tags are what people filter the explorer by, and per-build and per-digest tags grew the list with every
        // build. Only mcp-managed and mcp-generated are on the build's documents.
        records.recordPassed(P, BuildRecords.STEPPED, null, null);
        records.recordPassed(P, BuildRecords.VERIFIED, null, null);
        records.recordPassed(P, BuildRecords.VALIDATED, null, null);
        assertThat(world.tags("p")).containsExactlyInAnyOrder(WriteGuard.MANAGED, WriteGuard.GENERATED);
        final Map<String, Object> entry = records.entry(BUILD, "p");
        assertThat(entry.get("stepped")).isEqualTo(entry.get("verified")).isEqualTo(entry.get("validated"));
        assertThat(entry.get("name")).isEqualTo("Acme");
        final String text = world.body(recordUuid());
        assertThat(text).contains("don't edit it. Don't move or rename it").contains("| Acme | Pipeline |");
        // Not one of the build's documents: build_status and promotion don't list it.
        assertThat(world.guard().folderContents(BUILD)).extracting(WriteGuard.BuildDoc::name)
                .doesNotContain(BuildRecords.NAME);
    }

    @Test
    void aLookupThatFailsIsSaidNotTakenForNotInABuild() {
        records.recordPassed(P, BuildRecords.STEPPED, null, null);
        assertThat(records.steppedCleanCheck(P)).isEqualTo(new BuildRecords.Passed(true, null));
        // Outside a build, or never stepped: not passed, and nothing failed.
        final DocRef prod = world.add(PipelineDoc.TYPE, "Prod", world.folder("System/Feeds").uuid, "prod")
                .docRef();
        assertThat(records.steppedCleanCheck(prod)).isEqualTo(BuildRecords.Passed.NOT);
        assertThat(records.steppedCleanCheck(new DocRef(PipelineDoc.TYPE, "q", "Other")))
                .isEqualTo(BuildRecords.Passed.NOT);

        // The explorer can't be read: not passed, and why said, rather than "not in a build".
        Mockito.when(world.documentAccess.nodeOrThrow(Mockito.any())).thenThrow(new IllegalStateException(
                "explorer unavailable"));
        final BuildRecords.Passed failed = records.steppedCleanCheck(P);
        assertThat(failed.passed()).isFalse();
        assertThat(failed.failure()).contains("explorer unavailable");
        assertThat(failed.said()).contains("couldn't be checked", "explorer unavailable");
        assertThat(records.steppedClean(P)).isFalse();
        assertThat(records.recordPassed(P, BuildRecords.STEPPED, null, null)).hasValueSatisfying(said ->
                assertThat(said).contains("couldn't be looked up", "explorer unavailable"));
        assertThat(world.guard().placement(P)).satisfies(placed -> {
            assertThat(placed.failed()).isTrue();
            assertThat(placed.tags()).isEmpty();
        });
    }

    @Test
    void aBuildRecordThatCantBeReadIsSaid() {
        records.recordPassed(P, BuildRecords.STEPPED, null, null);
        Mockito.when(world.documentAccess.read(Mockito.any(DocRef.class), Mockito.eq(DocumentationDoc.class)))
                .thenThrow(new IllegalStateException("record unreadable"));

        assertThat(records.steppedCleanCheck(P).failure()).contains("record unreadable");
    }

    @Test
    void pipelinesTheServerDoesNotManageAreNeverRecorded() {
        final DocRef prod = world.add(PipelineDoc.TYPE, "Prod", world.folder("System/Feeds").uuid, "prod")
                .docRef();
        assertThat(records.recordPassed(prod, BuildRecords.VERIFIED, null, null)).isEmpty();
        assertThat(world.docs.values()).noneMatch(DocumentationDoc.class::isInstance);
        assertThat(world.tags("prod")).isEmpty();
    }

    @Test
    void onlyTheRecordsThatCanStillMatterAreKept() {
        // The new record, and the one for the code saved now: a draft stepped clean doesn't drop the saved code's.
        records.recordPassed(P, BuildRecords.STEPPED, null, Map.of("stepped_streams", List.of(7)));
        for (int n = 0; n < 8; n++) {
            records.recordPassed(P, BuildRecords.STEPPED, Map.of("translationFilter", "draft " + n), null);
        }
        assertThat(JsonValues.strings(records.entry(BUILD, "p").get("stepped"))).hasSize(2);
        assertThat(records.steppedClean(P)).isTrue();
        assertThat(records.entry(BUILD, "p").get("stepped_streams")).isEqualTo(List.of(7));
        // The last draft saved: recorded, as stepped before it was saved.
        code("draft 7");
        assertThat(records.steppedClean(P)).isTrue();
    }

    @Test
    void aVerificationKeepsTheStreamsItSearched() {
        // After an Events reprocess the plan would otherwise still say indexed, the index holding the Events the
        // reprocess replaced. The streams verified tell the plan which Events the index holds.
        assertThat(records.indexedStreams(P)).isEmpty();
        records.recordPassed(P, BuildRecords.VERIFIED, null, Map.of(BuildRecords.INDEXED_STREAMS, List.of(9L, 10L)));

        assertThat(records.verified(P)).isTrue();
        assertThat(records.indexedStreams(P)).containsExactly(9L, 10L);
        // Reprocessing another of the build's pipelines (its events pipeline): the verified one is named, for the
        // offer to index the new Events.
        assertThat(records.verifiedIndexingBesides(new DocRef(PipelineDoc.TYPE, "q", "Other")))
                .containsExactly("Acme");
        assertThat(records.verifiedIndexingBesides(P)).isEmpty();
        assertThat(BuildRecords.streamIds(List.of(1, "2", "x", 3L))).containsExactly(1L, 2L, 3L);
        assertThat(BuildRecords.streamIds(null)).isEmpty();
    }

    @Test
    void tagsOfEarlierVersionsAreFoldedIntoTheRecordAndRemoved() {
        // A build in progress when the server was upgraded, its records still tags.
        final String digest = BuildRecords.fingerprintDigest(records.codeFingerprint("p", null));
        world.tags("p").addAll(List.of("mcp-build-" + BUILD, "mcp-stepped-20261010005129-" + digest,
                "mcp-validated-" + digest));
        world.tags("q").addAll(List.of("mcp-build-" + BUILD, "mcp-copy-of-1a2b-3c4d"));
        assertThat(records.steppedClean(P)).isTrue();
        assertThat(records.validated(P)).isTrue();
        assertThat(records.verified(P)).isFalse();
        assertThat(world.tags("p")).containsExactlyInAnyOrder(WriteGuard.MANAGED, WriteGuard.GENERATED);
        assertThat(world.tags("q")).containsExactlyInAnyOrder(WriteGuard.MANAGED, WriteGuard.GENERATED);
        assertThat(records.entry(BUILD, "q").get("copy_of")).isEqualTo("1a2b-3c4d");
        assertThat(world.guard().copyOf(new DocRef(PipelineDoc.TYPE, "q", "Other"))).contains("1a2b-3c4d");
    }

    @Test
    void aRecordSavedByAnotherNodeMeanwhileIsKept() {
        // Two nodes recording at once: Stroom refuses the save of a doc changed since it was read, and the change is
        // made again on the newer one.
        records.update(BUILD, P, entry -> entry.put("stepped", List.of("a")));
        final boolean[] raced = {false};
        world.beforeSave = () -> {
            if (!raced[0]) {
                raced[0] = true;
                final String uuid = recordUuid();
                final DocumentationDoc current = (DocumentationDoc) world.docs.get(uuid);
                final Map<String, Object> state = BuildRecords.parse(current.getData());
                final Map<String, Object> other = new LinkedHashMap<>();
                other.put("name", "Other");
                other.put("verified", List.of("b"));
                BuildRecords.docs(state).put("q", other);
                // The other node's save lands first.
                world.docs.put(uuid, current.copy().data(BuildRecords.render(BUILD, state)).version("other")
                        .build());
            }
        };
        records.update(BUILD, P, entry -> entry.put("validated", List.of("c")));
        final Map<String, Object> state = records.load(BUILD);
        assertThat(((Map<?, ?>) BuildRecords.docs(state).get("q")).get("verified")).isEqualTo(List.of("b"));
        assertThat(((Map<?, ?>) BuildRecords.docs(state).get("p")).get("validated")).isEqualTo(List.of("c"));
    }

    @Test
    void theRecordGoesOnceNothingItKeptIsLeftInTheBuild() {
        records.recordPassed(P, BuildRecords.STEPPED, null, null);
        records.update(BUILD, new DocRef(PipelineDoc.TYPE, "q", "Other"), entry -> entry.put("stepped",
                List.of("x")));
        // q kept in the workspace.
        records.forget(BUILD, List.of("p"));
        assertThat(BuildRecords.docs(records.load(BUILD))).containsOnlyKeys("q");
        records.forget(BUILD, List.of("q"));
        assertThat(world.guard().folderContents(BUILD, true)).extracting(WriteGuard.BuildDoc::name)
                .doesNotContain(BuildRecords.NAME);
    }

    @Test
    void aManagedPipelineOutsideABuildFolderSaysItsStepWasNotRecorded() {
        world.move("p", world.folder("System/Feeds").uuid);
        final Optional<String> outcome = records.recordPassed(P, BuildRecords.STEPPED, null, null);
        assertThat(outcome).hasValueSatisfying(said -> assertThat(said)
                .contains("not in a build folder")
                .contains("promotion will report it as not done"));
    }

    @Test
    void existingFeedsTheBuildWorksFromAreRecordedOnce() {
        records.addSourceFeeds(BUILD, List.of("ACME"));
        records.addSourceFeeds(BUILD, List.of("ACME", "ACME-2"));
        assertThat(records.load(BUILD).get(BuildRecords.SOURCE_FEEDS)).isEqualTo(List.of("ACME", "ACME-2"));
        assertThat(world.body(recordUuid())).contains("Works from existing feeds: ACME, ACME-2.");
    }

    @Test
    void aRecordIsWrittenInTheStoredForm() throws IOException {
        final String python = resource("stored-build-record.md");
        final Map<String, Object> state = BuildRecords.parse(python);
        assertThat(BuildRecords.render(BUILD, state)).isEqualTo(python);
        // And reads back to the same state.
        assertThat(BuildRecords.parse(BuildRecords.render(BUILD, state))).isEqualTo(state);
    }

    @Test
    void aRecordInTheStoredFormatIsRead() throws IOException {
        final DocRef record = world.inBuild(BUILD, DocumentationDoc.TYPE, BuildRecords.NAME, "r");
        world.docs.put("r", ((DocumentationDoc) world.docs.get("r")).copy().data(resource("stored-build-record.md"))
                .build());
        assertThat(records.entry(BUILD, "p").get("copy_of")).isEqualTo("prod-1");
        assertThat(world.guard().copyOf(P)).contains("prod-1");
        assertThat(record.getName()).isEqualTo(BuildRecords.NAME);
    }

    @Test
    void aWindowGoAheadIsKeptByFeedForAnyNodeAndAnotherWindowTakesItsPlace() {
        records.rememberWindowGoAhead(BUILD, "ACME", "latest_hours=48", "the 48 hours to the newest stream", null);
        records.rememberWindowGoAhead(BUILD, "OTHER", "from=2026-11-23T00:00:00.000Z;to=", "the streams from ...",
                null);
        records.rememberWindowGoAhead(null, "ACME", "latest_hours=1", "no build: nothing kept", null);

        final BuildRecords another = new BuildWorldReader(world).records();
        assertThat(another.windowGoAhead(BUILD, "ACME")).contains("latest_hours=48");
        assertThat(another.windowGoAhead(BUILD, "OTHER")).contains("from=2026-11-23T00:00:00.000Z;to=");
        assertThat(another.windowGoAhead(BUILD, "NONE")).isEmpty();
        assertThat(another.windowGoAhead("another-build", "ACME")).isEmpty();
        assertThat(another.windowGoAhead(null, "ACME")).isEmpty();
        assertThat(another.windowGoAhead(BUILD, null)).isEmpty();

        another.rememberWindowGoAhead(BUILD, "ACME", "latest_hours=24", "the 24 hours to the newest stream",
                Map.of("from", "2026-11-23T00:00:00.000Z", "to", "2026-11-24T00:00:00.000Z"));
        assertThat(records.windowGoAhead(BUILD, "ACME")).contains("latest_hours=24");
        assertThat(records.windowGoAhead(BUILD, "OTHER")).contains("from=2026-11-23T00:00:00.000Z;to=");
        // Its ends kept with it, for its later calls; none where none were given.
        assertThat(records.windowGoAheadEnds(BUILD, "ACME")).contains(Map.of("from", "2026-11-23T00:00:00.000Z",
                "to", "2026-11-24T00:00:00.000Z"));
        assertThat(records.windowGoAheadEnds(BUILD, "OTHER")).isEmpty();
        assertThat(records.windowGoAheadEnds(null, "ACME")).isEmpty();
    }

    @Test
    void aWindowGoAheadIsForgottenOnceItsWindowIsRead() {
        records.rememberWindowGoAhead(BUILD, "ACME", "latest_hours=48", "the 48 hours to the newest stream",
                Map.of("to", "2026-11-24T00:00:00.000Z"));
        records.rememberWindowGoAhead(BUILD, "OTHER", "latest_hours=2", "the 2 hours to the newest stream", null);

        records.forgetWindowGoAhead(BUILD, "ACME");
        // Nothing to forget: nothing changes.
        records.forgetWindowGoAhead(BUILD, "NONE");
        records.forgetWindowGoAhead(null, "OTHER");

        final BuildRecords another = new BuildWorldReader(world).records();
        assertThat(another.windowGoAhead(BUILD, "ACME")).isEmpty();
        assertThat(another.windowGoAheadEnds(BUILD, "ACME")).isEmpty();
        assertThat(another.windowGoAhead(BUILD, "OTHER")).contains("latest_hours=2");
    }

    @Test
    void aSurveyThatReadNothingIsKeptInTheRecordForAnyNodeAndForgottenOnceRead() {
        // Kept in node memory before, a restart or another node lost it, and classify_kinds waited for a survey
        // that could never be made.
        records.rememberUnreadableSurvey(BUILD, "ACME", "stream 7 part 0: could not split records");
        records.rememberUnreadableSurvey(BUILD, "OTHER", "stream 8 part 0: Stroom couldn't read it");
        records.rememberUnreadableSurvey(null, "ACME", "no build: nothing kept");

        final BuildRecords another = new BuildWorldReader(world).records();
        assertThat(another.unreadableSurveys(BUILD)).containsExactly(
                Map.entry("ACME", "stream 7 part 0: could not split records"),
                Map.entry("OTHER", "stream 8 part 0: Stroom couldn't read it"));
        assertThat(world.body(recordUuid())).contains("\"" + BuildRecords.UNREADABLE_SURVEYS + "\"");
        assertThat(another.unreadableSurveys("another-build")).isEmpty();
        assertThat(another.unreadableSurveys(null)).isEmpty();

        another.forgetUnreadableSurvey(BUILD, "ACME");
        assertThat(records.unreadableSurveys(BUILD)).containsOnlyKeys("OTHER");
        records.forgetUnreadableSurvey(BUILD, "OTHER");
        assertThat(records.unreadableSurveys(BUILD)).isEmpty();
        assertThat(world.body(recordUuid())).doesNotContain(BuildRecords.UNREADABLE_SURVEYS);
    }

    @Test
    void anUnreadableRecordIsAnEmptyOne() {
        assertThat(BuildRecords.parse(null)).isEqualTo(BuildRecords.empty());
        assertThat(BuildRecords.parse("```json build-record\nnot json\n```")).isEqualTo(BuildRecords.empty());
        assertThat(BuildRecords.parse("```json build-record\n{\"docs\": []}\n```")).isEqualTo(BuildRecords.empty());
    }

    @Test
    void aSeparatorsSentinelIsTheFirstRecordedForItWhicheverFeed() {
        // One sentinel per build: kept by feed and separator, read by separator.
        records.rememberSeparatorSentinels(BUILD, "ACME-ERP", Map.of(0x00, 0x2401));
        records.rememberSeparatorSentinels(BUILD, "ACME-ERP", Map.of(0x00, 0x2400, 0x1f, 0x241F));
        records.rememberSeparatorSentinels(BUILD, "ACME-HR", Map.of(0x00, 0x2402));

        assertThat(records.separatorSentinels(BUILD)).containsExactlyInAnyOrderEntriesOf(Map.of(0x00, 0x2401,
                0x1f, 0x241F));
        assertThat(world.body(recordUuid())).contains("\"separator_sentinels\"", "\"ACME-ERP\"",
                "\"U+0000\": \"U+2401\"");
        assertThat(records.separatorSentinels(null)).isEmpty();
        assertThat(records.separatorSentinels("another-build")).isEmpty();
        // By feed, for the readers of a pipeline of one feed's input.
        assertThat(records.separatorSentinelsByFeed(BUILD)).containsExactly(
                Map.entry("ACME-ERP", Map.of(0x00, 0x2401, 0x1f, 0x241F)), Map.entry("ACME-HR", Map.of(0x00, 0x2402)));
        assertThat(records.separatorSentinelsByFeed(null)).isEmpty();
    }

    @Test
    void aSentinelTheRecordDoesNotHoldAsACodePointIsLeftOut() {
        records.rememberSeparatorSentinels(BUILD, "ACME-ERP", Map.of(0x00, 0x2401));
        final String body = world.body(recordUuid()).replace("\"U+2401\"", "\"two\"");
        world.docs.put(recordUuid(), ((DocumentationDoc) world.docs.get(recordUuid())).copyWithData(body));

        assertThat(records.separatorSentinels(BUILD)).isEmpty();
    }

    private void code(final String xslt) {
        world.docs.put("x", XsltDoc.builder().uuid("x").name("Acme").data(xslt).build());
    }

    private String recordUuid() {
        return world.guard().folderContents(BUILD, true).stream()
                .filter(doc -> BuildRecords.NAME.equals(doc.name()))
                .findFirst()
                .orElseThrow()
                .uuid();
    }

    private static String resource(final String name) throws IOException {
        try (final InputStream in = TestBuildRecords.class.getResourceAsStream(name)) {
            return new String(in.readAllBytes(), StandardCharsets.UTF_8);
        }
    }

    // A second reader of the same explorer, as another node is.
    private record BuildWorldReader(BuildWorld world) {

        BuildRecords records() {
            return new BuildRecords(world::guard, world.documentAccess, new DocumentWrites(world.documentAccess),
                    () -> world.explorerService, world.pipelineShapes);
        }
    }
}
