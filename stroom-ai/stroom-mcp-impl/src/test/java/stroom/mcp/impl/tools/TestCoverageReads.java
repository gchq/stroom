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

import stroom.ai.impl.tools.CallProgress;
import stroom.ai.impl.tools.cef.CefKeys;
import stroom.ai.impl.tools.generation.XsltGenerator;
import stroom.ai.impl.tools.processing.ErrorTriage;
import stroom.ai.impl.tools.streams.StreamReader;
import stroom.ai.impl.tools.streams.StreamSummaries;
import stroom.docref.DocRef;
import stroom.meta.shared.Meta;
import stroom.meta.shared.MetaRow;
import stroom.meta.shared.Status;
import stroom.pipeline.shared.PipelineDoc;
import stroom.query.api.ExpressionItem;
import stroom.query.api.ExpressionOperator;
import stroom.query.api.ExpressionTerm;
import stroom.util.shared.ResultPage;

import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.mockito.Mockito;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.stream.LongStream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.tuple;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyLong;

/// What review_coverage reads of the Error streams and the streams a pipeline wrote.
class TestCoverageReads {

    private static final DocRef PIPELINE = new DocRef(PipelineDoc.TYPE, "p", "P");

    private final StreamReader streamReader = Mockito.mock(StreamReader.class);
    private final StreamSummaries streamSummaries = Mockito.mock(StreamSummaries.class);
    private final SampleStreamTexts sampleStreamTexts = Mockito.mock(SampleStreamTexts.class);
    private final CoverageReads reads = new CoverageReads(streamReader, streamSummaries, sampleStreamTexts);
    private final CallProgress progress = CallProgress.of(new SteppingWorld().context());

    @Test
    void theEventsOfTheTypesLookedForAreCountedAndTheOldestStreamHoldingThemSaid() {
        final String events = "<Events xmlns=\"event-logging:3\"><Event><EventDetail><TypeId>Clear-AuditLog</TypeId>"
                              + "</EventDetail></Event><Event><EventDetail><TypeId>Authenticate-Logon</TypeId>"
                              + "</EventDetail></Event></Events>";
        Mockito.when(streamReader.find(any(), anyInt(), anyBoolean())).thenReturn(new ResultPage<>(List.of(
                new MetaRow(Meta.builder().id(21L).createMs(2_000L).build(), null, Map.of()),
                new MetaRow(Meta.builder().id(20L).createMs(1_000L).build(), null, Map.of()))));
        Mockito.when(streamReader.fetch(anyLong(), anyLong(), Mockito.isNull())).thenReturn(new StreamReader.Fetched(
                "ACME", "Events", events, true, 1L, List.of(), List.of()));

        final CoverageReads.TypesSeen seen = reads.typesSeen(PIPELINE, 500L, List.of("Clear-AuditLog",
                "Delete-Backup"), 10);

        assertThat(seen.seen()).containsExactly(Map.entry("Clear-AuditLog", new CoverageReads.Seen(2, 1_000L)));
        assertThat(seen.read()).isEqualTo(2);
        assertThat(seen.whole()).isTrue();
        assertThat(CoverageReads.typeIdsIn("<evt:TypeId> Clear-AuditLog </evt:TypeId><TypeId>Other</TypeId>",
                List.of("Clear-AuditLog"))).containsExactly(Map.entry("Clear-AuditLog", 1));
    }

    @Test
    void aStreamOfMorePartsThanTheCapLeavesTheReadingPartial() {
        Mockito.when(streamReader.find(any(), anyInt(), anyBoolean())).thenReturn(new ResultPage<>(List.of(
                new MetaRow(Meta.builder().id(21L).createMs(2_000L).build(), null, Map.of()))));
        Mockito.when(streamReader.fetch(anyLong(), anyLong(), Mockito.isNull())).thenReturn(new StreamReader.Fetched(
                "ACME", "Events", "<Events><Event><EventDetail><TypeId>Clear-AuditLog</TypeId></EventDetail></Event>"
                                  + "</Events>", true, 5_000L, List.of(), List.of()));

        final CoverageReads.TypesSeen seen = reads.typesSeen(PIPELINE, 0L, List.of("Clear-AuditLog"), 10);

        // The parts read up to the cap counted, and the reading said to be partial.
        assertThat(seen.seen()).containsExactly(Map.entry("Clear-AuditLog", new CoverageReads.Seen(2_000, 2_000L)));
        assertThat(seen.whole()).isFalse();
        Mockito.verify(streamReader, Mockito.times(2_000)).fetch(anyLong(), anyLong(), Mockito.isNull());
    }

    @Test
    void moreStreamsThanReadSinceTheTimeLeaveTheReadingPartial() {
        Mockito.when(streamReader.find(any(), anyInt(), anyBoolean())).thenReturn(new ResultPage<>(List.of(
                new MetaRow(Meta.builder().id(22L).createMs(3_000L).build(), null, Map.of()),
                new MetaRow(Meta.builder().id(21L).createMs(2_000L).build(), null, Map.of()))));
        Mockito.when(streamReader.fetch(anyLong(), anyLong(), Mockito.isNull())).thenReturn(new StreamReader.Fetched(
                "ACME", "Events", "<Events/>", true, 1L, List.of(), List.of()));

        final CoverageReads.TypesSeen seen = reads.typesSeen(PIPELINE, 0L, List.of("Clear-AuditLog"), 1);

        assertThat(seen.seen()).isEmpty();
        assertThat(seen.read()).isEqualTo(1);
        assertThat(seen.whole()).isFalse();
    }

    @Test
    void missedRecordsComeFromTheErrorStreamsOfTheRawStreamsTheyWereIn() throws Exception {
        final List<CoverageReads.ErrorStream> errors = List.of(
                new CoverageReads.ErrorStream(10, 3L, 1L, Map.of("Warning Count", "2")),
                new CoverageReads.ErrorStream(11, 4L, null, Map.of("Warning Count", "0", "Error Count", "0",
                        "Info Count", "0")),
                // Counts not given: read.
                new CoverageReads.ErrorStream(12, 5L, null, Map.of("Rule", "None")));
        final Map<Long, List<String>> markers = Map.of(
                10L, List.of("Log - No event mapping matched record 1 (action=view | type=)",
                        // An older XSLT's line.
                        "Log - No event mapping matched record 2"),
                12L, List.of("Log - Kept as Unknown by rule 'other': record 0 (action=export)", "some other warning"));
        Mockito.when(streamSummaries.errorMarkers(anyLong(), anyInt())).thenAnswer(inv -> markers
                .getOrDefault((long) inv.getArgument(0), List.of()).stream()
                .map(message -> new ErrorTriage.Marker("WARNING", "translationFilter", message, null, null, null))
                .toList());

        final CoverageReads.LoggedRecords found = reads.logged(progress, errors);

        assertThat(found.records()).extracting(CoverageReads.Logged::raw, CoverageReads.Logged::record,
                        CoverageReads.Logged::rule, CoverageReads.Logged::values)
                .containsExactly(
                        tuple(3L, 1, null, Map.of("action", "view", "type", "")),
                        tuple(3L, 2, null, Map.of()),
                        tuple(5L, 0, "other", Map.of("action", "export")));
        // The counted-clean one isn't read.
        final ArgumentCaptor<Long> read = ArgumentCaptor.forClass(Long.class);
        Mockito.verify(streamSummaries, Mockito.times(2)).errorMarkers(read.capture(), anyInt());
        assertThat(read.getAllValues()).containsExactly(10L, 12L);
        assertThat(found.read()).isEqualTo(3);
    }

    @Test
    void anErrorStreamStroomCantReadLeavesTheOthersCounted() throws Exception {
        Mockito.when(streamSummaries.errorMarkers(Mockito.eq(10L), anyInt()))
                .thenThrow(new java.io.IOException("volume gone"));
        Mockito.when(streamSummaries.errorMarkers(Mockito.eq(11L), anyInt())).thenReturn(List.of(
                new ErrorTriage.Marker("WARNING", "x", "No event mapping matched record 7 (a=b)", null, null, null)));

        final CoverageReads.LoggedRecords found = reads.logged(progress, List.of(
                new CoverageReads.ErrorStream(10, 1L, null, Map.of()),
                new CoverageReads.ErrorStream(11, 2L, null, Map.of()),
                // Not a raw stream's: nothing to reprocess.
                new CoverageReads.ErrorStream(12, null, null, Map.of())));

        assertThat(found.records()).extracting(CoverageReads.Logged::raw).containsExactly(2L);
    }

    @Test
    void anOlderGroupsPassedOverLinesAreTakenOutAndAWholeTranslationsUnseenValuesKept() throws Exception {
        // As an older group XSLT logged them: its count at the end of each document (two in stream 1); and as a whole
        // translation logs a value its survey didn't see, once a stream a value.
        Mockito.when(streamSummaries.errorMarkers(Mockito.eq(10L), anyInt())).thenReturn(List.of(
                info(passedOver(40)),
                info(passedOver(3)),
                info(unseen("PowerBI")),
                info(unseen("Teams")),
                new ErrorTriage.Marker("WARNING", "x", "No event mapping matched record 2 (a=b)", null, null,
                        null)));
        Mockito.when(streamSummaries.errorMarkers(Mockito.eq(11L), anyInt())).thenReturn(List.of(
                info(passedOver(2)),
                info(unseen("PowerBI"))));

        final CoverageReads.LoggedRecords found = reads.logged(progress, List.of(
                new CoverageReads.ErrorStream(10, 1L, null, Map.of()),
                new CoverageReads.ErrorStream(11, 2L, null, Map.of())));

        // The records the rules missed are read as before; the source type lines apart.
        assertThat(found.records()).extracting(CoverageReads.Logged::raw).containsExactly(1L);
        final CoverageReads.SourceTypeLines lines = found.sourceTypes();
        // An older group XSLT's lines of the records it passed over are taken out, not counted: the raw streams tell
        // them now.
        assertThat(lines.unseen()).containsExactly(Map.entry("PowerBI", Set.of(1L, 2L)),
                Map.entry("Teams", Set.of(1L)));
        assertThat(lines.field()).isEqualTo("Workload");
        assertThat(lines.rawStreams()).containsExactly(1L, 2L);
        assertThat(new CoverageReads.SourceTypeLines().add(1L, passedOver(4))).isTrue();
    }

    @Test
    void otherLinesAreNotSourceTypeLines() {
        final CoverageReads.SourceTypeLines lines = new CoverageReads.SourceTypeLines();

        assertThat(lines.add(1L, "Passed over the record")).isFalse();
        assertThat(lines.add(1L, null)).isFalse();
        // The dispatcher's lines, from before each group had a pipeline of its own, are no longer read.
        assertThat(lines.add(1L, "Passed over 40 record(s) of source type PegaDB")).isFalse();
        assertThat(lines.add(1L, "New source type: no registry row matches sourcetype 'PegaBatch': its records "
                                 + "are passed over (review_coverage adds it to the registry as new)")).isFalse();
        assertThat(lines.isEmpty()).isTrue();
    }

    private static String passedOver(final int records) {
        return XsltGenerator.PASSED_OVER + records + XsltGenerator.PASSED_OVER_END;
    }

    private static String unseen(final String value) {
        return XsltGenerator.UNSEEN_SOURCE_TYPE + value + XsltGenerator.UNSEEN_SOURCE_TYPE_IN + "Workload"
               + XsltGenerator.UNSEEN_SOURCE_TYPE_END;
    }

    @Test
    void anErrorStreamThatReachedStroomsLimitOfLogLinesIsSaidToBeCapped() throws Exception {
        // 1,000 "Kept as Unknown" lines for 2,003 records must not leave the rest unwritten.
        final List<ErrorTriage.Marker> full = new ArrayList<>();
        for (int n = 0; n < CoverageReads.MAX_WRITTEN_MARKERS; n++) {
            full.add(new ErrorTriage.Marker("INFO", "x", "Kept as Unknown by rule 'other': record " + n + " (a=b)",
                    null, null, null));
        }
        Mockito.when(streamSummaries.errorMarkers(Mockito.eq(10L), anyInt())).thenReturn(full);
        // As many lines of another severity, none of them logged records: not this check's.
        final List<ErrorTriage.Marker> warnings = new ArrayList<>(Collections.nCopies(
                CoverageReads.MAX_WRITTEN_MARKERS, new ErrorTriage.Marker("WARNING", "x", "Some warning", null, null,
                        null)));
        warnings.add(new ErrorTriage.Marker("INFO", "x", "No event mapping matched record 7 (a=b)", null, null,
                null));
        Mockito.when(streamSummaries.errorMarkers(Mockito.eq(11L), anyInt())).thenReturn(warnings);

        final CoverageReads.LoggedRecords found = reads.logged(progress, List.of(
                new CoverageReads.ErrorStream(10, 1L, null, Map.of()),
                new CoverageReads.ErrorStream(11, 2L, null, Map.of())));

        assertThat(found.capped()).containsExactly(1L);
        assertThat(found.records()).hasSize(CoverageReads.MAX_WRITTEN_MARKERS + 1);
    }

    @Test
    void aLargeFeedIsReadInBoundedBatchesThatCarryOn() {
        // A feed can have hundreds of thousands of streams. Pages by Id, at most the budget a call.
        Mockito.when(streamReader.find(any(), anyInt(), anyBoolean())).thenAnswer(inv -> {
            final long after = Long.parseLong(idTerm(inv.getArgument(0)).getValue());
            final int limit = inv.getArgument(1);
            return new ResultPage<>(LongStream.rangeClosed(1, 1000)
                    .filter(i -> i > after)
                    .limit(limit)
                    .mapToObj(i -> new MetaRow(Meta.builder().id(i).status(Status.UNLOCKED).build(), null, Map.of()))
                    .toList());
        });

        final CoverageReads.ErrorBatch first = reads.errorBatch(PIPELINE, 0, 450);
        assertThat(first.errors()).hasSize(450);
        assertThat(first.more()).isEqualTo(450L);
        // Pages of 200 at most, oldest first.
        Mockito.verify(streamReader, Mockito.times(3)).find(any(), anyInt(), Mockito.eq(false));

        final CoverageReads.ErrorBatch rest = reads.errorBatch(PIPELINE, 450, 1000);
        assertThat(rest.errors()).hasSize(550);
        assertThat(rest.more()).isNull();
        assertThat(rest.errors().getFirst().id()).isEqualTo(451);
    }

    @Test
    void aChangedCopyIsSteppedOverTheFeedsNewestRawStreamsByDefault() {
        // A working copy can't process production streams: the follow-on pipelines are checked against what it
        // gives.
        final List<MetaRow> rows = new ArrayList<>();
        for (final long id : List.of(4L, 9L, 7L, 2L)) {
            rows.add(new MetaRow(Meta.builder().id(id).createMs(id * 1000).build(), null, Map.of()));
        }
        Mockito.when(streamReader.find(any(), anyInt(), anyBoolean())).thenReturn(new ResultPage<>(rows));

        assertThat(reads.newestRaw(List.of(new MetaRow(Meta.builder().feedName("ACME").build(), null, Map.of()))))
                .containsExactly(9L, 7L, 4L);
        final ArgumentCaptor<ExpressionOperator> asked = ArgumentCaptor.forClass(ExpressionOperator.class);
        Mockito.verify(streamReader).find(asked.capture(), anyInt(), anyBoolean());
        assertThat(asked.getValue().getChildren()).extracting(item -> ((ExpressionTerm) item).getField(),
                        item -> ((ExpressionTerm) item).getValue())
                .containsExactly(tuple("Feed", "ACME"),
                        tuple("Type", "Raw Events"));
        assertThat(reads.newestRaw(List.of())).isEmpty();
    }

    @Test
    void aLoggedLineGivesItsRecordRuleAndValues() {
        final CoverageReads.Logged kept = CoverageReads.parseLogged(
                "Kept as Unknown by rule 'other': record 12 (action=view | user=a=b)");
        assertThat(kept.record()).isEqualTo(12);
        assertThat(kept.rule()).isEqualTo("other");
        assertThat(kept.values()).containsExactly(Map.entry("action", "view"), Map.entry("user", "a=b"));
        assertThat(kept.caught()).isFalse();
        // A catch-all rule's record: a kind no rule names.
        final CoverageReads.Logged caught = CoverageReads.parseLogged(
                "Caught by rule 'cef_other': record 19642 (variant=cef | cef_name=APPFW_CSRF)");
        assertThat(caught.record()).isEqualTo(19_642);
        assertThat(caught.rule()).isEqualTo("cef_other");
        assertThat(caught.caught()).isTrue();
        assertThat(caught.values()).containsEntry("cef_name", "APPFW_CSRF");
        assertThat(CoverageReads.parseLogged("No event mapping matched record 3 (action=x)").rule()).isNull();
        assertThat(CoverageReads.parseLogged("Some other warning")).isNull();
        assertThat(CoverageReads.parseLogged(null)).isNull();
    }

    @Test
    void aRecordIsShownBriefly() {
        assertThat(CoverageReads.shown(Map.of("a", 1))).isEqualTo("a=1");
        assertThat(CoverageReads.shown("x".repeat(500))).hasSize(400);
    }

    private static ExpressionTerm idTerm(final ExpressionOperator expression) {
        for (final ExpressionItem item : expression.getChildren()) {
            if (item instanceof final ExpressionTerm term && "Id".equals(term.getField())) {
                return term;
            }
        }
        throw new IllegalStateException("No Id term");
    }

    private static ErrorTriage.Marker info(final String message) {
        return new ErrorTriage.Marker("INFO", "translationFilter", message, null, null, null);
    }

    // Grouped by TypeId and their first six Data names, optional fields would split the Unknown events of one kind
    // into many (as with wide records).
    @Test
    void unknownEventsAreCountedByTheirKindValueWhateverOtherDataTheyCarry() {
        final String data = "<Events xmlns=\"" + CefKeys.EL + "\">"
                            + unknown("Set-Mailbox", "<Data Name=\"ClientIP\" Value=\"10.0.0.1\"/>")
                            + unknown("Set-Mailbox", "<Data Name=\"Folder\" Value=\"Inbox\"/>")
                            + unknown("MailboxLogin", "")
                            + "</Events>";
        final Map<CoverageReads.UnknownKind, Integer> kinds = new LinkedHashMap<>();
        final Set<Long> raws = new TreeSet<>();

        CoverageReads.unknownIn(data, Meta.builder().id(5).parentDataId(4L).build(), List.of("Operation"), kinds,
                new LinkedHashMap<>(), raws);

        assertThat(kinds).containsExactly(
                Map.entry(new CoverageReads.UnknownKind("Unknown", "Operation=Set-Mailbox", List.of()), 2),
                Map.entry(new CoverageReads.UnknownKind("Unknown", "Operation=MailboxLogin", List.of()), 1));
        assertThat(raws).containsExactly(4L);
    }

    private static String unknown(final String operation, final String more) {
        return "<Event><EventTime><TimeCreated>2026-12-01T00:00:00.000Z</TimeCreated></EventTime><EventDetail>"
               + "<TypeId>Unknown</TypeId><Unknown><Data Name=\"Operation\" Value=\"" + operation + "\"/>"
               + "<Data Name=\"UserId\" Value=\"u\"/>" + more + "</Unknown></EventDetail></Event>";
    }
}
