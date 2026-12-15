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

import stroom.ai.impl.tools.NulDelimitedFixtures;
import stroom.ai.impl.tools.draft.SplitterXml;
import stroom.ai.impl.tools.processing.ErrorTriage;
import stroom.ai.impl.tools.sample.RecordLengths;
import stroom.ai.impl.tools.sample.SampleProfiler;
import stroom.ai.impl.tools.sample.SplitterSpec;
import stroom.ai.impl.tools.sample.StroomSplitterRun;
import stroom.ai.impl.tools.streams.StreamReader;
import stroom.pipeline.shared.TextConverterDoc;
import stroom.pipeline.shared.TextConverterDoc.TextConverterType;
import stroom.util.json.JsonUtil;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.Mockito;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.stream.IntStream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;

/// build_data_splitter, the tool (the spec, its inference and dry run are
/// [stroom.ai.impl.tools.sample.SplitterDryRun]'s, tested with it).
@SuppressWarnings("unchecked")
class TestBuildDataSplitterTool {

    private static final String CSV = "time,user,action\n2026-10-01T10:00:00Z,alice,login\n"
                                       + "2026-10-01T10:05:00Z,bob,logout\n";
    // Fields NUL-delimited (an ERP feed's, 2026-12-02), values holding spaces.
    private static final String NUL_FIELDS = String.join("\n",
            "2026-11-30 10:00:01\u0000alice smith\u0000LOGIN\u0000Head office, floor 2",
            "2026-11-30 10:05:12\u0000bob jones\u0000PAY RUN\u0000Batch #42 (approved)",
            "2026-11-30 10:07:40\u0000carol white\u0000LOGOUT\u0000Head office, floor 2",
            "2026-11-30 10:09:03\u0000dan brown\u0000EXPORT\u0000Ledger: Q4 draft") + "\n";

    private final TranslationWorld world = new TranslationWorld();
    private final BuildDataSplitterTool tool = new BuildDataSplitterTool(world.sampleStreamTexts,
            world.streamReader, world.sampleProfiling, world.docs, world.eventVersions, world.plan,
            world.dataSplitterSchema, world.world::records);

    @Test
    void toolsReadTheSampleFromItsStreamsInsteadOfItsText() {
        // The text goes through the model once, to upload_sample; the tools after it take stream_ids.
        Mockito.when(world.sampleStreamTexts.read(List.of(7L))).thenReturn(new SampleStreamTexts.Texts(
                Map.of("stream 7", CSV), List.of()));

        final Map<String, Object> splitter = world.call(tool, Map.of("stream_ids", List.of(7)));

        assertThat(splitter).containsEntry("records", 2).containsEntry("inferred", true)
                .containsEntry("converter_type", "DATA_SPLITTER");
        assertThat(((Map<?, ?>) splitter.get("spec")).get("kind")).isEqualTo("delimited");
        assertThat((String) splitter.get("hint")).startsWith("Every line parsed.");
    }

    @Test
    void theBufferHoldsTheLongestRecordOfTheWholeStreamNotJustItsStart() {
        // Seen: a buffer sized from the start of a 159 MB stream lost records of over 105,000 characters further in.
        Mockito.when(world.sampleStreamTexts.read(List.of(7L))).thenReturn(new SampleStreamTexts.Texts(
                Map.of("stream 7", CSV), List.of()));
        Mockito.when(world.streamReader.recordLengths(7L, null)).thenReturn(lengths(150_000, true));

        final Map<String, Object> splitter = world.call(tool, Map.of("stream_ids", List.of(7)));

        assertThat(splitter).containsEntry("longest_record", 150_000).containsEntry("buffer_size", 600_000)
                .doesNotContainKey("longest_record_note");
        assertThat((String) splitter.get("converter")).contains("bufferSize=\"600000\"");
    }

    @Test
    void aStreamNotReadThroughSaysALongerRecordMayBeFurtherIn() {
        Mockito.when(world.sampleStreamTexts.read(List.of(7L))).thenReturn(new SampleStreamTexts.Texts(
                Map.of("stream 7", CSV), List.of()));
        Mockito.when(world.streamReader.recordLengths(7L, null)).thenReturn(lengths(30_000, false));

        final Map<String, Object> splitter = world.call(tool, Map.of("stream_ids", List.of(7)));

        assertThat(splitter).containsEntry("buffer_size", 120_000);
        assertThat((String) splitter.get("longest_record_note")).contains("measure_records");
    }

    @Test
    void quotedValuesHoldingNewLinesAreMeasuredWithTheirLinesJoined() {
        final String quoted = "id,note\n1,\"one\ntwo\"\n2,three\n";
        Mockito.when(world.sampleStreamTexts.read(List.of(7L))).thenReturn(new SampleStreamTexts.Texts(
                Map.of("stream 7", quoted), List.of()));
        Mockito.when(world.streamReader.recordLengths(Mockito.eq(7L), Mockito.any()))
                .thenReturn(lengths(0, true));

        world.call(tool, Map.of("stream_ids", List.of(7), "spec", Map.of("kind", "delimited", "delimiter", ",",
                "header", true, "quote", "\"", "quoted_newlines", true)));

        Mockito.verify(world.streamReader).recordLengths(7L, '"');
    }

    @Test
    void recordsSpanningLinesInAQuotedValueAreNotSavedUntilTheSpecSaysSo() {
        // Seen with Netskope: the quote added, "Every line parsed" on the text profiled, and 40 records further in
        // split in two by processing, their second parts matching no rule; found only after the streams were
        // processed. The agent had given buffer_size, so the streams weren't measured at all.
        Mockito.when(world.sampleStreamTexts.read(List.of(7L))).thenReturn(new SampleStreamTexts.Texts(
                Map.of("stream 7", CSV), List.of()));
        Mockito.when(world.streamReader.recordLengths(7L, '"')).thenReturn(new StreamReader.PartLengths(List.of(
                new RecordLengths.Measured(30_033, 159_000_000, new RecordLengths.Span(751_409, 22_023),
                        new RecordLengths.Span(751_410, 22_023), 20, true)), 1));
        final Map<String, Object> spec = Map.of("kind", "delimited", "delimiter", ",", "header", true, "quote", "\"");

        final Map<String, Object> split = world.call(tool, Map.of("stream_ids", List.of(7), "spec", spec,
                "buffer_size", 3_010_000, "save_as", "ACME-SPLITTER", "build", "acme-v1"));

        assertThat(split).containsEntry("spans_lines", 20).containsEntry("buffer_size", 3_010_000)
                .doesNotContainKey("saved");
        assertThat((String) split.get("hint")).startsWith("20 record(s) of the sample streams have a quoted value "
                                                          + "holding a line break")
                .contains("\"quoted_newlines\": true");
        assertThat((String) split.get("not_saved")).contains("quoted_newlines");

        final Map<String, Object> withNewLines = new LinkedHashMap<>(spec);
        withNewLines.put("quoted_newlines", true);
        final Map<String, Object> fixed = world.call(tool, Map.of("stream_ids", List.of(7), "spec", withNewLines,
                "save_as", "ACME-SPLITTER", "build", "acme-v1"));
        assertThat(fixed).doesNotContainKey("spans_lines").doesNotContainKey("not_saved")
                .containsEntry("longest_record", 751_410).containsKey("saved");
    }

    @Test
    void withoutAQuoteTheStreamsAreMeasuredByTheirLines() {
        Mockito.when(world.sampleStreamTexts.read(List.of(7L))).thenReturn(new SampleStreamTexts.Texts(
                Map.of("stream 7", CSV), List.of()));

        world.call(tool, Map.of("stream_ids", List.of(7), "buffer_size", 100_000, "spec", Map.of("kind",
                "delimited", "delimiter", ",", "header", true)));

        Mockito.verify(world.streamReader, Mockito.never()).recordLengths(Mockito.anyLong(), Mockito.any());
    }

    @Test
    void textGivenInsteadOfStreamsIsNotMeasuredAgain() {
        world.call(tool, Map.of("sample", CSV));

        Mockito.verify(world.streamReader, Mockito.never()).recordLengths(Mockito.anyLong(), Mockito.any());
    }

    @Test
    void recordsWiderThanTheHeaderAreNotSavedAndAMissingQuoteIsNamed() {
        // Seen in both runs of a 185-column CSV: no quote in the spec, "Every line parsed", and quoted values
        // holding a comma split, so every field after them took the next one's value.
        final String quoted = "time,user,group,action\n2026-10-01T10:00:00Z,alice,\"OU=Staff,DC=example\",login\n"
                              + "2026-10-01T10:05:00Z,bob,\"OU=Admins,DC=example\",logout\n";
        final Map<String, Object> spec = Map.of("kind", "delimited", "delimiter", ",", "header", true);

        final Map<String, Object> unquoted = world.call(tool, Map.of("sample", quoted, "spec", spec,
                "save_as", "ACME-SPLITTER", "build", "acme-v1"));

        assertThat(unquoted).containsEntry("wider_than_header", 2).doesNotContainKey("saved");
        assertThat((String) unquoted.get("hint")).startsWith("2 record(s) have more cells than the header names")
                .contains("add \"quote\": \"\\\"\" to the spec");
        assertThat((String) unquoted.get("not_saved")).contains("more cells than the header");

        final Map<String, Object> withQuote = new LinkedHashMap<>(spec);
        withQuote.put("quote", "\"");
        final Map<String, Object> fixed = world.call(tool, Map.of("sample", quoted, "spec", withQuote));
        assertThat(fixed).doesNotContainKey("wider_than_header");
        assertThat((String) fixed.get("hint")).startsWith("Every line parsed.");
    }

    @Test
    void aShortHeaderWithoutQuotesSaysToCompareARecordWithIt() {
        final Map<String, Object> result = world.call(tool, Map.of("sample", "time,user\n2026-10-01,alice,extra\n",
                "spec", Map.of("kind", "delimited", "delimiter", ",", "header", true)));

        assertThat(result).containsEntry("wider_than_header", 1);
        assertThat((String) result.get("hint")).contains("compare a wide record with the header");
    }

    @Test
    @SuppressWarnings("unchecked")
    void delimitedLinesBesideAnotherFormatsAreReadByAPartWhoseCatchAllKeepsTheOthers() {
        // A feed of line envelopes (decided 2026-12-04): its delimited lines and its JSON lines, in parts of its
        // streams. A delimited spec takes no catch_all, yet the hint said to give one.
        Mockito.when(world.sampleStreamTexts.read(List.of(7L, 8L))).thenReturn(new SampleStreamTexts.Texts(
                orderedOf("stream 7 part 0", "SM20;20261201;USER1;AU1\nSM20;20261201;USER2;AU2\n",
                        "stream 7 part 1", "{\"sourcetype\": \"app:json\", \"user\": \"u1\"}\n"
                                           + "{\"sourcetype\": \"app:json\", \"user\": \"u2\"}\n"), List.of()));
        final Map<String, Object> delimited = Map.of("kind", "delimited", "delimiter", ";", "header",
                List.of("col1", "col2", "col3", "col4"));

        final Map<String, Object> refused = world.call(tool, Map.of("stream_ids", List.of(7, 8), "spec", delimited,
                "save_as", "MIXED-SPLITTER", "build", "acme-v1"));

        assertThat(refused).doesNotContainKey("saved");
        final String notSaved = (String) refused.get("not_saved");
        assertThat(notSaved).contains("2 line(s) match nothing", "a delimited spec takes no catch_all",
                "with_catch_all");
        // The spec given, as is: saved, the other lines kept whole.
        final Map<String, Object> given = (Map<String, Object>) refused.get("with_catch_all");
        assertThat(given).containsEntry("kind", "alternatives").containsEntry("catch_all", true);
        final Map<String, Object> saved = world.call(tool, Map.of("stream_ids", List.of(7, 8), "spec", given,
                "save_as", "MIXED-SPLITTER", "build", "acme-v1"));
        assertThat(saved.get("saved")).as("saved: %s", saved).isNotNull();
        assertThat(saved.get("records")).isEqualTo(4);
    }

    @Test
    void everySampleStreamMustParseNotJustTheFirst() {
        Mockito.when(world.sampleStreamTexts.read(List.of(7L, 8L))).thenReturn(new SampleStreamTexts.Texts(
                orderedOf("stream 7", CSV, "stream 8", "time,user,action\n2026-10-01T11:00:00Z,carol,login\n"
                                                       + "garbled line with no commas\n"), List.of()));

        final Map<String, Object> splitter = world.call(tool, Map.of("stream_ids", List.of(7, 8), "spec",
                Map.of("kind", "regex", "pattern", "^([^ ,]+),([^ ,]+),([^ ,]+)$", "names",
                        List.of("time", "user", "action")), "save_as", "ACME-SPLITTER", "build", "acme-v1"));

        // The header lines are records to a regex: 3 of each, and the garbled line in the second.
        assertThat(splitter.get("records")).isEqualTo(5);
        assertThat(splitter.get("unmatched_count")).isEqualTo(1);
        assertThat((String) splitter.get("not_saved")).contains("1 line(s) match nothing");
        assertThat(splitter).doesNotContainKey("saved");
    }

    @Test
    void longLinesGetAReadBufferBigEnoughForThem() {
        // Seen in testing: CSV lines of about 20,000 characters, longer than the Data Splitter's default buffer,
        // were lost in processing.
        final String csv = "time,user,action\n2026-10-01T10:00:00Z,alice," + "x".repeat(20_000) + "\n";

        final Map<String, Object> splitter = world.call(tool, Map.of("sample", csv));

        assertThat(splitter).containsEntry("buffer_size", 90_000);
        assertThat((String) splitter.get("converter")).contains("version=\"3.0\" bufferSize=\"90000\">");
        // And Stroom's own parser keeps the line whole with it.
        assertThat(stroomCheck(splitter)).containsEntry("matches", true).containsEntry("records", 1);
        assertThat(firstRecord(splitter)).containsEntry("action", "x".repeat(20_000));
        // Agreeing on the sample says nothing of records further in (seen in testing: taken for the whole feed).
        assertThat((String) stroomCheck(splitter).get("summary"))
                .startsWith("writes the same 1 record(s), of the 20,045 characters of sample read.")
                .contains("Records further in, longer or laid out differently, are not checked");
    }

    @Test
    void anExhaustedBufferIsExplainedAsOverHalfOfIt() {
        // Seen in testing: told a record was "longer than the read buffer", the agent took a lost 751,000-character
        // record under a 1,000,000 buffer for a quoting fault.
        assertThat(ErrorTriage.bundled().classify("ERROR", "dsParser", true, "Top level expression 'split[1]' "
                                                  + "matched too much content and exhausted the buffer.").reason())
                .contains("longer than half the Data Splitter's read buffer")
                .contains("measure_records stream_ids=");
    }

    @ParameterizedTest(name = "a line of {0} characters")
    @ValueSource(ints = {9_990, 10_010, 15_000, 19_990, 20_010, 39_990, 100_000})
    void stroomKeepsALongLineWithTheBufferItIsGiven(final int length) {
        // Seen in Stroom: the default buffer keeps a line of 19,990 characters and loses one of 20,010.
        final String csv = "time,user,action\n2026-10-01T10:00:00Z,alice," + "x".repeat(length) + "\n"
                           + "2026-10-01T10:05:00Z,bob,logout\n";

        final Map<String, Object> splitter = world.call(tool, Map.of("sample", csv));

        assertThat(stroomCheck(splitter)).containsEntry("matches", true).containsEntry("records", 2);
    }

    @Test
    void onlyARecordUpToHalfTheBufferIsSureToFit() {
        // Seen in testing: a 751,000-character record lost with bufferSize 1000000, after many shorter ones. Stroom
        // refills the buffer only once less than half of it is unread, so a record over half fits or not by where
        // it starts (a long line near the start of a sample fits, which the tests above rely on).
        final int buffer = 40_000;
        final String converter = SplitterXml.withBufferSize(lines(), buffer);
        assertThat(StroomSplitterRun.run(converter, after(15_000, 19_000)).errors()).as("under half").isEmpty();
        assertThat(StroomSplitterRun.run(converter, after(15_000, 25_000)).errors()).as("over half, started late")
                .anyMatch(error -> error.contains("exhausted the buffer"));
        assertThat(StroomSplitterRun.run(converter, after(0, 25_000)).errors()).as("over half, started early")
                .isEmpty();

        // The size the tool gives (four times the longest) keeps it wherever it starts.
        final String sized = SplitterXml.withBufferSize(lines(), SplitterXml.bufferSizeFor(25_000).orElseThrow());
        for (int before = 0; before <= 60_000; before += 7_500) {
            assertThat(StroomSplitterRun.run(sized, after(before, 25_000)).errors()).as("after %s", before)
                    .isEmpty();
        }
    }

    @Test
    void aLongLineInALaterSampleStreamSizesTheBufferToo() {
        final String longCsv = "time,user,action\n2026-10-01T11:00:00Z,carol," + "y".repeat(30_000) + "\n";
        Mockito.when(world.sampleStreamTexts.read(List.of(7L, 8L))).thenReturn(new SampleStreamTexts.Texts(
                orderedOf("stream 7", CSV, "stream 8", longCsv), List.of()));

        final Map<String, Object> splitter = world.call(tool, Map.of("stream_ids", List.of(7, 8)));

        assertThat(splitter).containsEntry("buffer_size", 130_000);
        assertThat(stroomCheck(splitter)).containsEntry("matches", true).containsEntry("records", 3);
    }

    @Test
    void aRecordOverSeveralLinesIsSizedWhole() {
        // A stack trace of short lines: no line is long, the record is. Sized by its longest line, it was lost.
        final StringBuilder trace = new StringBuilder("2026-10-01 ERROR boom\n");
        for (int i = 0; i < 1_000; i++) {
            trace.append("    at com.example.Service.method").append(i).append("(Service.java:").append(i)
                    .append(")\n");
        }
        final String sample = trace + "2026-10-02 INFO next\n";

        final Map<String, Object> splitter = world.call(tool, Map.of("sample", sample, "spec", Map.of("kind",
                "regex", "record_start", "\\d{4}-\\d{2}-\\d{2}", "pattern", "(?s)^(\\S+) (\\S+) (.*)$", "names",
                List.of("time", "level", "message"))));

        assertThat((Integer) splitter.get("buffer_size")).isGreaterThan(trace.length());
        assertThat(stroomCheck(splitter)).containsEntry("matches", true).containsEntry("records", 2);
    }

    @Test
    void aQuotedValueOverSeveralLinesIsSizedWhole() {
        final StringBuilder value = new StringBuilder();
        for (int i = 0; i < 1_000; i++) {
            value.append("line ").append(i).append(" of a long ticket description\n");
        }
        final String sample = "id,description\n1,\"" + value + "\"\n2,short\n";

        final Map<String, Object> splitter = world.call(tool, Map.of("sample", sample, "spec", Map.of("kind",
                "delimited", "delimiter", ",", "header", true, "quote", "\"", "quoted_newlines", true)));

        assertThat((Integer) splitter.get("buffer_size")).isGreaterThan(value.length());
        assertThat(stroomCheck(splitter)).containsEntry("matches", true).containsEntry("records", 2);
    }

    @Test
    void aBufferGivenForTheFeedsLongerRecordsKeepsThemInStroom() {
        // The sample's lines are short; the feed's are not (seen in testing: found only in processing).
        final Map<String, Object> splitter = world.call(tool, Map.of("sample", CSV, "buffer_size", 100_000));
        final String feed = "time,user,action\n2026-10-01T10:00:00Z,alice," + "z".repeat(60_000) + "\n";

        assertThat(StroomSplitterRun.run((String) splitter.get("converter"), feed).clean()).isTrue();
        assertThat(StroomSplitterRun.run(SplitterXml.converter(SplitterSpec.fromMap(
                (Map<String, Object>) splitter.get("spec"))), feed).errors())
                .first().asString().contains("exhausted the buffer");
    }

    @Test
    void charactersStroomTakesOutAreTakenOutByTheDryRunTooAndNamed() {
        // Stroom's parser takes control characters out of the text before the Data Splitter reads it; the dry run
        // once kept them, so the two disagreed (al\u0007ice against alice).
        final Map<String, Object> splitter = world.call(tool, Map.of("sample",
                "time,user,action\n2026-10-01T10:00:00Z,al\u0007ice,login\n", "save_as", "ACME-SPLITTER", "build",
                "acme-v1"));

        assertThat(stroomCheck(splitter)).containsEntry("matches", true);
        assertThat(String.valueOf(splitter.get("removed_characters"))).contains("\\x07 x1", "FindReplaceFilter");
        assertThat(splitter).containsKey("saved");
    }

    @Test
    void shortLinesKeepStroomsDefaultBuffer() {
        final Map<String, Object> splitter = world.call(tool, Map.of("sample", CSV));

        assertThat(splitter).doesNotContainKey("buffer_size");
        assertThat((String) splitter.get("converter")).doesNotContain("bufferSize");
    }

    @Test
    void theBufferMayBeGivenForRecordsTheSampleDoesNotHold() {
        final Map<String, Object> splitter = world.call(tool, Map.of("sample", CSV, "buffer_size", 200_000));

        assertThat(splitter).containsEntry("buffer_size", 200_000);
        assertThat((String) splitter.get("converter")).contains("bufferSize=\"200000\"");
        // Less than Stroom's default, or more than its most, is no buffer it takes.
        assertThat((String) world.call(tool, Map.of("sample", CSV, "buffer_size", 1_000)).get("error"))
                .startsWith("buffer_size is from 20000 (Stroom's default) to 1000000000 characters, not 1000");
    }

    @Test
    @SuppressWarnings("unchecked")
    void stroomsOwnParserChecksTheConverter() {
        final Map<String, Object> splitter = world.call(tool, Map.of("sample", CSV));

        final Map<String, Object> check = (Map<String, Object>) splitter.get("stroom_check");
        assertThat(check).containsEntry("matches", true).containsEntry("records", 2)
                .containsEntry("loses_records", false);
        // The converter named in its parts, which Stroom's errors give.
        assertThat((String) splitter.get("converter")).contains("<split id=\"record\"");
    }

    @Test
    @SuppressWarnings("unchecked")
    void aConverterStroomLosesRecordsWithIsNotSaved() {
        // Seen in testing: a value holding a space, read as pairs ending at the space; Stroom kept zones=Zone and
        // reported the rest.
        final Map<String, Object> splitter = world.call(tool, Map.of("sample", "zones=Zone 1, Zone 2 user=al\n",
                "spec", Map.of("kind", "key_value", "delimiter", " "), "save_as", "ACME-SPLITTER", "build",
                "acme-v1"));

        final Map<String, Object> check = (Map<String, Object>) splitter.get("stroom_check");
        assertThat(check).containsEntry("matches", false).containsEntry("loses_records", true);
        assertThat((List<String>) check.get("errors")).first().asString()
                .contains("failed to match from the start of the content");
        assertThat((List<String>) check.get("error_hints")).singleElement().asString().contains("spaced_values");
        assertThat((String) splitter.get("hint")).startsWith("Stroom's own parser doesn't agree with the dry run");
        assertThat(splitter).containsKey("not_saved").doesNotContainKey("saved");
    }

    @Test
    @SuppressWarnings("unchecked")
    void aLineHoldingABracketedSpacedPairMatchesNothingSoTheSpecIsNotSaved() {
        // Lane 2b (2026-12-02) reported a key=value spec writing no record for a NetScaler line holding
        // `[Remote ip = ...]`. The dry run counts the line as matching nothing, so the save is refused with the line
        // shown, and Stroom's own parser agrees it loses it: the model sees it before the converter is saved.
        final String line = "src=10.0.0.9 user=jo [Remote ip = 10.1.2.3][Username = jo] action=login";
        for (final Map<String, Object> spec : List.<Map<String, Object>>of(Map.of("kind", "key_value", "delimiter",
                " "), Map.of("kind", "key_value", "delimiter", " ", "spaced_values", true))) {
            final Map<String, Object> splitter = world.call(tool, Map.of("sample", "src=1.2.3.4 user=al action=login\n"
                                                                                   + line + "\n", "spec", spec,
                    "save_as", "ACME-SPLITTER", "build", "acme-v1"));

            assertThat(splitter).as("%s", spec).containsEntry("records", 1).containsEntry("unmatched_count", 1)
                    .containsEntry("unmatched_lines", List.of(line)).doesNotContainKey("saved");
            assertThat((String) splitter.get("not_saved")).startsWith("1 line(s) match nothing");
            assertThat((Map<String, Object>) splitter.get("stroom_check")).containsEntry("loses_records", true);
        }
    }

    @Test
    @SuppressWarnings("unchecked")
    void valuesHoldingSpacesAreReadFromTheEnd() {
        final Map<String, Object> splitter = world.call(tool, Map.of("sample",
                "ipAddress=123.123.123.123 zones=Zone 1, Zone 2 location=loc1 A user=An end user\n"
                + "ipAddress=1.2.3.4 zones=Zone 3 location=loc2 user=someone else\n"));

        assertThat((Map<String, Object>) splitter.get("spec")).containsEntry("spaced_values", true);
        assertThat(splitter.get("unmatched_count")).isEqualTo(0);
        assertThat((Map<String, Object>) splitter.get("stroom_check")).containsEntry("matches", true);
        assertThat(((List<Map<String, String>>) splitter.get("first_records")).getFirst())
                .containsEntry("zones", "Zone 1, Zone 2").containsEntry("user", "An end user");
    }

    @Test
    void aSpecOfMoreThanAHundredNamedColumnsIsRefusedBeforeSaving() {
        // Reported 2026-12-02: an ERP feed of about 150 delimited fields with no header. Data Splitter's schema allows
        // at most 100 children in one element, so a data element a column is an invalid converter past 100.
        final List<String> columns = IntStream.rangeClosed(1, 150).mapToObj(n -> "f" + n).toList();
        final String line = String.join("|", columns.stream().map(name -> name + "v").toList());

        final Map<String, Object> refused = world.call(tool, Map.of("sample", line + "\n" + line + "\n", "spec",
                Map.of("kind", "delimited", "delimiter", "|", "header", columns), "save_as", "ACME-SPLITTER",
                "build", "acme-v1"));

        assertThat((String) refused.get("error")).startsWith("The converter would put 150 elements in one <regex>, "
                                                             + "and Stroom's Data Splitter schema allows at most 100")
                .contains("Give positional: true in place of the column names");
        assertThat(world.world.guard().folderContents("acme-v1")).isEmpty();
    }

    @Test
    void aHeaderLineOfMoreThanAHundredColumnsIsPointedTo() {
        final List<String> columns = IntStream.rangeClosed(1, 150).mapToObj(n -> "name" + n).toList();
        final String line = String.join("|", IntStream.rangeClosed(1, 150).mapToObj(n -> String.valueOf(n * 7))
                .toList());

        final Map<String, Object> refused = world.call(tool, Map.of("sample", String.join("|", columns) + "\n"
                                                                              + line + "\n" + line + "\n", "spec",
                Map.of("kind", "delimited", "delimiter", "|", "header", columns)));

        assertThat((String) refused.get("error")).contains("The sample's first line names the columns: give "
                                                           + "header: true");
    }

    @Test
    void moreThanAHundredHeaderlessColumnsAreInferredPositionalAndSaved() {
        final String line = String.join("|", IntStream.rangeClosed(1, 150).mapToObj(n -> "v" + n).toList());

        final Map<String, Object> split = world.call(tool, Map.of("sample", line + "\n" + line.replace("v7", "w7")
                                                                            + "\n", "save_as", "ACME-SPLITTER",
                "build", "acme-v1"));

        assertThat((Map<String, Object>) split.get("spec")).containsEntry("positional", true)
                .doesNotContainKey("header");
        assertThat((String) split.get("converter")).contains("<data value=\"$1\" />");
        assertThat((Map<String, Object>) split.get("stroom_check")).containsEntry("matches", true);
        assertThat(((List<Map<String, String>>) split.get("first_records")).get(1)).hasSize(150)
                .containsEntry("#1", "v1").containsEntry("#7", "w7").containsEntry("#150", "v150");
        assertThat((String) split.get("hint")).contains("the translation mapping's columns name them");
        assertThat(split).containsKey("saved").doesNotContainKey("wider_than_header");
    }

    @Test
    void aHundredHeaderlessColumnsStayNamed() {
        final String line = String.join("|", IntStream.rangeClosed(1, 100).mapToObj(n -> "v" + n).toList());

        final Map<String, Object> split = world.call(tool, Map.of("sample", line + "\n" + line + "\n"));

        assertThat((Map<String, Object>) split.get("spec")).doesNotContainKey("positional").containsKey("header");
        assertThat(((List<Map<String, String>>) split.get("first_records")).getFirst()).containsEntry("col100",
                "v100");
    }

    @Test
    void linesEndedByACarriageReturnAloneAreNotSaved() {
        // Seen in Stroom: such a stream is one line to the Data Splitter, which writes no records and no error.
        final Map<String, Object> splitter = world.call(tool, Map.of("sample", CSV.replace("\n", "\r"), "save_as",
                "ACME-SPLITTER", "build", "acme-v1"));

        assertThat((String) splitter.get("line_endings")).contains("carriage return alone");
        assertThat((String) splitter.get("not_saved")).contains("FindReplaceFilter");
        assertThat(splitter).doesNotContainKey("saved");
    }

    @Test
    void saveAsSavesTheConverterInTheBuildWhenEveryLineParsed() {
        final Map<String, Object> splitter = world.call(tool, Map.of("sample", CSV, "save_as", "ACME-SPLITTER",
                "build", "acme-v1"));

        final Map<?, ?> saved = (Map<?, ?>) splitter.get("saved");
        assertThat(saved.get("type")).isEqualTo(TextConverterDoc.TYPE);
        final TextConverterDoc doc = (TextConverterDoc) world.world.docs.get(String.valueOf(saved.get("uuid")));
        assertThat(doc.getConverterType()).isEqualTo(TextConverterType.DATA_SPLITTER);
        assertThat(doc.getData()).isEqualTo(splitter.get("converter"));
        // Made in the build's Events folder, until a pipeline writing Records runs it.
        assertThat(world.world.guard().folderContents("acme-v1")).anySatisfy(found ->
                assertThat(found.role()).isEqualTo("Events"));
    }

    @Test
    void jsonAndXmlNeedNoDataSplitter() {
        final Map<String, Object> refused = world.call(tool, Map.of("sample",
                "{\"user\": \"alice\"}\n{\"user\": \"bob\"}\n"));

        assertThat((String) refused.get("error")).startsWith("The sample is json lines: it needs no Data Splitter.")
                .endsWith("Go on to build_translation_xslt (input json).");
    }

    @Test
    void aSpecThatIsNotOneSaysWhatOneLooksLike() {
        final Map<String, Object> refused = world.call(tool, Map.of("sample", CSV, "spec", Map.of("kind", "nope")));

        assertThat((String) refused.get("error")).startsWith("spec is not a splitter spec (")
                .contains("For delimited data it looks like {'kind': 'delimited'")
                .endsWith("or leave spec out and it is inferred from the sample.");
    }

    @Test
    void neitherSampleNorSpecIsRefused() {
        assertThat(world.call(tool, Map.of())).containsEntry("error", "Give the sample (the file's text, or "
                                                                      + "stream_ids): the spec is inferred from it");
    }

    @Test
    void theConverterStepGivesFragmentsTheirWrapperRatherThanSkippingIt() {
        // Seen: the plan's converter step called build_data_splitter, which said "no Data Splitter", and none was
        // saved.
        final FragmentWrappers wrappers = Mockito.mock(FragmentWrappers.class);
        final Map<String, Object> live = new LinkedHashMap<>();
        live.put("name", "Event Logging v3.4.2 Fragments");
        live.put("uuid", "w1");
        live.put("path", "/Format Handling");
        live.put("code", TestSampleProfiling.LIVE_WRAPPER);
        live.put("root", "Events");
        live.put("namespace", "event-logging:3");
        Mockito.when(wrappers.find()).thenReturn(List.of(live));
        Mockito.when(wrappers.version(any())).thenReturn(TranslationWorld.VERSION);
        final BuildDataSplitterTool environment = new BuildDataSplitterTool(world.sampleStreamTexts,
                world.streamReader, new SampleProfiling.Profiled(wrappers), world.docs, world.eventVersions,
                world.plan, world.dataSplitterSchema, world.world::records);

        final Map<String, Object> result = world.call(environment, Map.of("sample", TestSampleProfiling.FRAGMENTS,
                "save_as", "ACME-WRAPPER", "build", "acme-v1"));

        assertThat(result).containsEntry("converter_type", "XML_FRAGMENT")
                .containsEntry("converter", SampleProfiler.cleanWrapper(TestSampleProfiling.LIVE_WRAPPER));
        assertThat(((Map<?, ?>) ((Map<?, ?>) result.get("xslt_input")).get("mapping")).get("xml_namespace"))
                .isEqualTo("event-logging:3");
        assertThat((String) result.get("hint")).contains("xml_namespace 'event-logging:3'");
        final TextConverterDoc doc = (TextConverterDoc) world.world.docs.get(String.valueOf(
                ((Map<?, ?>) result.get("saved")).get("uuid")));
        assertThat(doc.getConverterType()).isEqualTo(TextConverterType.XML_FRAGMENT);
    }

    @Test
    void aBuildReadsEveryStreamsSeparatorAsTheSentinelFirstChosenForIt() {
        // Stream 7's values hold NUL's own picture, so its separator is read as the next, ␁; stream 8's don't, and
        // read on its own it would get ␀. One build, one sentinel (decided 2026-12-02): the pipeline's reader
        // writes ␁ for every stream, so stream 8 is read with ␁ too.
        Mockito.when(world.sampleStreamTexts.read(List.of(7L))).thenReturn(new SampleStreamTexts.Texts(
                Map.of("stream 7", NUL_FIELDS.replace("floor 2", "floor ␀ 2")), List.of()));
        Mockito.when(world.sampleStreamTexts.read(List.of(8L))).thenReturn(new SampleStreamTexts.Texts(
                Map.of("stream 8", NUL_FIELDS), List.of()));

        final Map<String, Object> first = world.call(tool, Map.of("stream_ids", List.of(7), "build", "acme-v1"));
        final Map<String, Object> later = world.call(tool, Map.of("stream_ids", List.of(8), "build", "acme-v1"));

        assertThat(replacements(first)).containsExactly("\\u2401");
        assertThat(replacements(later)).containsExactly("\\u2401");
        assertThat(firstRecord(later)).containsValue("alice smith");
    }

    private static List<Object> replacements(final Map<String, Object> splitter) {
        return ((List<Map<String, Object>>) splitter.get("readers")).stream()
                .map(reader -> reader.get("replacement"))
                .toList();
    }

    private static Map<String, String> orderedOf(final String k1, final String v1, final String k2, final String v2) {
        final Map<String, String> map = new LinkedHashMap<>();
        map.put(k1, v1);
        map.put(k2, v2);
        return map;
    }

    private static Map<String, String> orderedOf(final String k1, final String v1, final String k2, final String v2,
                                                 final String k3, final String v3) {
        final Map<String, String> map = orderedOf(k1, v1, k2, v2);
        map.put(k3, v3);
        return map;
    }

    @SuppressWarnings("unchecked")
    // A Data Splitter of one record a line.
    private static String lines() {
        return "<?xml version=\"1.1\" encoding=\"UTF-8\"?>\n<dataSplitter xmlns=\"data-splitter:3\" "
               + "xmlns:xsi=\"http://www.w3.org/2001/XMLSchema-instance\" xsi:schemaLocation=\"data-splitter:3 "
               + "file://data-splitter-v3.0.xsd\" version=\"3.0\">\n<split id=\"record\" delimiter=\"\\n\">"
               + "<data name=\"line\" value=\"$1\"/></split>\n</dataSplitter>";
    }

    // Short lines to about `before` characters, then a line of `length`, then a short one.
    private static String after(final int before, final int length) {
        final StringBuilder text = new StringBuilder();
        while (text.length() < before) {
            text.append("a short line of text, as most of a feed's records are 0123456789\n");
        }
        return text.append("y".repeat(length)).append("\nafter\n").toString();
    }

    private static Map<String, Object> stroomCheck(final Map<String, Object> splitter) {
        return (Map<String, Object>) splitter.get("stroom_check");
    }

    @SuppressWarnings("unchecked")
    private static Map<String, String> firstRecord(final Map<String, Object> splitter) {
        return ((List<Map<String, String>>) splitter.get("first_records")).getFirst();
    }

    private static StreamReader.PartLengths lengths(final int longest, final boolean complete) {
        return new StreamReader.PartLengths(List.of(new RecordLengths.Measured(10, longest, new RecordLengths.Span(
                longest, 3), null, 0, complete)), 1);
    }

    @Test
    @SuppressWarnings("unchecked")
    void theGuidesCefAfterASyslogHeaderExampleReadsBothTheHeaderAndTheCefFields() throws IOException {
        // The data-splitter guide's hand-written CEF part (seen in testing: some twelve tries before the inferred
        // spec was copied): its header as the cef part's body, beside a part for other lines, as Stroom's parser
        // reads it.
        final String guide;
        try (InputStream in = TestBuildDataSplitterTool.class.getResourceAsStream(
                "/stroom/mcp/impl/knowledge/guides/data-splitter.md")) {
            guide = new String(Objects.requireNonNull(in).readAllBytes(), StandardCharsets.UTF_8);
        }
        final int start = guide.indexOf("{\"kind\": \"alternatives\", \"parts\": [\n  {\"kind\": \"cef\"");
        final String json = guide.substring(start, guide.indexOf("\n```", start));
        final SplitterSpec spec = SplitterSpec.fromMap(JsonUtil.readValue(json, Map.class));
        final String sample = "2026-11-16T00:00:12+00:00 ns-gw01 ns: CEF:0|Citrix|NetScaler|NS13.1|APPFW|APPFW_SQL|6|"
                              + "src=203.0.113.16 spt=61406 method=POST msg=SQL Keyword check failed\n"
                              + "2026-11-16T00:00:13+00:00 web02 sshd[6522]: Accepted publickey for alice from "
                              + "10.0.0.2 port 51000 ssh2\n";

        final StroomSplitterRun.Result run = StroomSplitterRun.run(SplitterXml.converter(spec), sample);

        assertThat(run.errors()).as("Stroom's parser").isEmpty();
        assertThat(run.records()).hasSize(2);
        assertThat(run.records().getFirst()).containsEntry("time", "2026-11-16T00:00:12+00:00")
                .containsEntry("host", "ns-gw01").containsEntry("cef_name", "APPFW_SQL")
                .containsEntry("src", "203.0.113.16");
        assertThat(run.records().getLast()).containsEntry("program", "sshd").containsEntry("pid", "6522");
    }

    @Test
    @SuppressWarnings("unchecked")
    void theGuidesNonStandardSyslogHeaderExampleReadsThePriorityTimeHostAndMessage() throws IOException {
        // Decided by the user 2026-12-15: no inference for a syslog header that is neither RFC 3164's nor 5424's
        // (it fell to a ' - ' delimited reading or 'unknown text'); the guide's example reads it instead.
        final String guide;
        try (InputStream in = TestBuildDataSplitterTool.class.getResourceAsStream(
                "/stroom/mcp/impl/knowledge/guides/data-splitter.md")) {
            guide = new String(Objects.requireNonNull(in).readAllBytes(), StandardCharsets.UTF_8);
        }
        final int start = guide.indexOf("{\"kind\": \"regex\", \"pattern\": \"^<(");
        assertThat(start).as("the guide's example").isNotNegative();
        final String json = guide.substring(start, guide.indexOf("\n```", start));
        final SplitterSpec spec = SplitterSpec.fromMap(JsonUtil.readValue(json, Map.class));
        final String sample = "<134> 12/15/2026:10:00:00 GMT fw-01 app-7 : user=alice action=login\n"
                              + "<134>12/15/2026:10:00:01 fw-02 app-7 : default LOGIN 123 0 - done\n";

        final StroomSplitterRun.Result run = StroomSplitterRun.run(SplitterXml.converter(spec), sample);

        assertThat(run.errors()).as("Stroom's parser").isEmpty();
        assertThat(run.records()).hasSize(2);
        assertThat(run.records().getFirst()).containsEntry("pri", "134")
                .containsEntry("time", "12/15/2026:10:00:00 GMT").containsEntry("host", "fw-01")
                .containsEntry("message", "app-7 : user=alice action=login");
        assertThat(run.records().getLast()).containsEntry("time", "12/15/2026:10:00:01")
                .containsEntry("host", "fw-02").containsEntry("message", "app-7 : default LOGIN 123 0 - done");
    }

    @Test
    @SuppressWarnings("unchecked")
    void aShortFirstStreamIsReadAsTheOthersAreItsSeparatorsTheirs() {
        // 2026-12-04: the first stream's first part held one record; alone, its NULs were taken out, a ',' header
        // spec was inferred from its message, and an explicit ␀ spec found its line matched nothing.
        Mockito.when(world.sampleStreamTexts.read(List.of(7L, 8L, 9L))).thenReturn(new SampleStreamTexts.Texts(
                orderedOf("stream 7", NulDelimitedFixtures.part(0, 1, true), "stream 8",
                        NulDelimitedFixtures.part(1, 200, false), "stream 9", NulDelimitedFixtures.part(0, 2, true)),
                List.of()));
        final List<String> columns = IntStream.rangeClosed(1, 15).mapToObj(i -> "col" + i).toList();

        final Map<String, Object> inferred = world.call(tool, Map.of("stream_ids", List.of(7, 8, 9)));
        final Map<String, Object> given = world.call(tool, Map.of("stream_ids", List.of(7, 8, 9), "spec",
                Map.of("kind", "delimited", "delimiter", "␀", "header", columns), "save_as", "ERP-SPLITTER",
                "build", "erp-v1"));

        assertThat((Map<String, Object>) inferred.get("spec")).containsEntry("delimiter", "␀")
                .doesNotContainKey("quote").doesNotContainEntry("header", true);
        assertThat((Map<String, Object>) inferred.get("stroom_check")).containsEntry("matches", true)
                .containsEntry("records", 203);
        assertThat(given.getOrDefault("unmatched_count", 0)).isEqualTo(0);
        assertThat((Map<String, Object>) given.get("stroom_check")).containsEntry("matches", true);
        assertThat(given).containsKey("saved").doesNotContainKey("not_saved");
    }
}
