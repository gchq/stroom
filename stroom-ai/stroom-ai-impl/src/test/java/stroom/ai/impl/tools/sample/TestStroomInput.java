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

package stroom.ai.impl.tools.sample;

import stroom.ai.impl.tools.NulDelimitedFixtures;

import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;
import java.util.stream.IntStream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.tuple;

/// Text as the build's pipeline reads it: field separators Stroom's parser would take out read as sentinels.
class TestStroomInput {

    // An ERP feed's lines as the external bug report had them (2026-12-02): newline-delimited records, fields
    // NUL-delimited, values holding spaces and any printable ASCII.
    private static final String NUL_FIELDS = String.join("\n",
            "2026-11-30 10:00:01\u0000alice smith\u0000LOGIN\u0000Head office, floor 2",
            "2026-11-30 10:05:12\u0000bob jones\u0000PAY RUN\u0000Batch #42 (approved)",
            "2026-11-30 10:07:40\u0000carol white\u0000LOGOUT\u0000Head office, floor 2",
            "2026-11-30 10:09:03\u0000dan brown\u0000EXPORT\u0000Ledger: Q4 \"draft\"") + "\n";

    @Test
    void nulSeparatedFieldsAreReadAsASentinelNoValueHolds() {
        final String parsed = StroomInput.asParsed(NUL_FIELDS);

        assertThat(parsed).doesNotContain("\u0000")
                .contains("2026-11-30 10:00:01␀alice smith␀LOGIN␀Head office, floor 2");
        assertThat(StroomInput.readers(List.of(NUL_FIELDS))).singleElement().satisfies(reader -> {
            assertThat(reader).containsEntry("type", "FindReplaceFilter")
                    .containsEntry("find", "\\u0000")
                    .containsEntry("replacement", "\\u2400");
            assertThat(String.valueOf(reader.get("why"))).contains("\\x00 separates the fields", "␀ (U+2400)");
        });
    }

    @Test
    void theProfileReadsTheFieldsSplitAndGivesTheReaders() {
        // The bug report: the fields fused, as Stroom's parser takes the NULs out.
        final Map<String, Object> profile = SampleProfiler.profile(NUL_FIELDS);

        assertThat(profile).containsEntry("format", "delimited").containsEntry("delimiter", "␀")
                .containsKey("readers");
        assertThat(String.valueOf(profile.get("columns"))).contains("col4");
        assertThat(String.valueOf(profile.get("removed_characters"))).contains("readers=",
                "fixInvalidChars", "Not a space");
    }

    @Test
    void aSentinelTheValuesHoldIsPassedOver() {
        // The values hold NUL's own picture: the next free Control Picture is taken.
        final String sample = NUL_FIELDS.replace("Head office", "Head ␀ office");

        final StroomInput.Separators separators = StroomInput.separators(List.of(sample));

        assertThat(separators.found()).singleElement().satisfies(separator ->
                assertThat(separator.sentinel()).isEqualTo(0x2401));
        assertThat(StroomInput.asParsed(sample)).contains("10:00:01␁alice smith");
    }

    @Test
    void noFreeSentinelIsSaidPlainly() {
        final StringBuilder every = new StringBuilder();
        for (int c = StroomInput.PICTURES_START; c <= StroomInput.PICTURES_END; c++) {
            if (Character.isDefined(c)) {
                every.appendCodePoint(c);
            }
        }
        final String sample = NUL_FIELDS.replace("Head office", "Head " + every + " office");

        final StroomInput.Separators separators = StroomInput.separators(List.of(sample));

        assertThat(separators.found()).isEmpty();
        assertThat(separators.unresolved()).containsExactly(0);
        assertThat(StroomInput.removedNote(List.of(sample))).hasValueSatisfying(note ->
                assertThat(note).contains("no sentinel is free", "ask the user"));
    }

    @Test
    void aSeparatorOfSomePartsAlonePartsOfOtherEnvelopesHoldingNoneIsFound() {
        // A feed whose parts are in different envelopes (decided 2026-12-04: a format per source type): its
        // NUL-separated parts and its JSON lines, the NULs in under the most of all the lines read.
        final String jsonLines = IntStream.range(0, 12)
                .mapToObj(i -> "{\"time\": \"2026-12-01T11:%02d:00Z\", \"user\": \"u%d\"}".formatted(i, i))
                .collect(Collectors.joining("\n", "", "\n"));

        final StroomInput.Separators separators = StroomInput.separators(List.of(NUL_FIELDS, jsonLines));

        assertThat(separators.found()).singleElement().satisfies(separator ->
                assertThat(separator.sentinel()).isEqualTo(0x2400));
        assertThat(StroomInput.readers(List.of(jsonLines, NUL_FIELDS))).singleElement()
                .satisfies(reader -> assertThat(reader).containsEntry("find", "\\u0000"));
        // A part holding it as noise among them: no separator.
        final String stray = "type=A msg=x uid=0\u0000UID=root\ntype=B msg=y\ntype=C msg=z\n";
        assertThat(StroomInput.separators(List.of(stray, jsonLines)).found()).isEmpty();
        assertThat(StroomInput.separators(List.of(NUL_FIELDS, stray, jsonLines)).found()).isEmpty();
    }

    @Test
    void characterInOnlySomeLinesIsNoiseTakenOut() {
        // auditd's ENRICHED group separator, in under half the lines: noise, taken out; a space reads it.
        final String sample = "type=A msg=x uid=0\u001dUID=\"root\"\ntype=B msg=y\ntype=C msg=z\n";

        final StroomInput.Separators separators = StroomInput.separators(List.of(sample));

        assertThat(separators.found()).isEmpty();
        assertThat(separators.noise()).containsOnlyKeys(0x1d);
        assertThat(StroomInput.asParsed(sample)).contains("uid=0UID=");
        assertThat(StroomInput.removedNote(List.of(sample))).hasValueSatisfying(note ->
                assertThat(note).contains("replacement: ' '"));
    }

    @Test
    void aCharacterInsideAValueOfEveryLineIsNoiseNotASeparator() {
        // TestStreamTextParity's awkward values: a backspace or ANSI colour codes in each line's message, one or two
        // a line, steady: the lines are key=value with the sentinel in place, not delimited by it.
        final String backspace = "id=0 action=login msg=\"typo\b fixed\"\nid=1 action=logout msg=\"typo\b fixed\"\n"
                                 + "id=2 action=login msg=\"typo\b fixed\"\n";
        final String colour = "id=0 action=login msg=\"\u001b[31mred\u001b[0m text\"\n"
                              + "id=1 action=logout msg=\"\u001b[31mred\u001b[0m text\"\n"
                              + "id=2 action=login msg=\"\u001b[31mred\u001b[0m text\"\n";

        assertThat(StroomInput.separators(List.of(backspace)).found()).isEmpty();
        assertThat(StroomInput.separators(List.of(colour)).found()).isEmpty();
        assertThat(StroomInput.asParsed(backspace)).contains("typo fixed");
    }

    @Test
    void anUnevenCountOrACharacterAtTheLineEndIsNoSeparator() {
        final String uneven = "a\u0000b\nc\u0000d\u0000e\u0000f\ng\u0000h\u0000\u0000i\n"
                              + "j\u0000k\u0000l\u0000m\u0000n\n";
        final String trailing = "a\u0000\nb\u0000\nc\u0000\n";

        assertThat(StroomInput.separators(List.of(uneven)).found()).isEmpty();
        assertThat(StroomInput.separators(List.of(trailing)).found()).isEmpty();
        assertThat(StroomInput.asParsed(trailing)).isEqualTo("a\nb\nc\n");
    }

    @Test
    void textWithNothingTakenOutIsUnchanged() {
        assertThat(StroomInput.asParsed("a,b\n")).isEqualTo("a,b\n");
        assertThat(StroomInput.removedNote(List.of("a,b\n"))).isEmpty();
        assertThat(StroomInput.readers(List.of("a,b\n"))).isEmpty();
    }

    @Test
    void aSentinelIsPrintableXmlValidAndNoPrivateUseCharacter() {
        assertThat(StroomInput.usable(0x241F)).isTrue();
        assertThat(StroomInput.usable(0xE001)).isFalse();
        assertThat(StroomInput.usable(0x0000)).isFalse();
        assertThat(StroomInput.usable(' ')).isFalse();
    }

    @Test
    void withinABuildTheRecordedSentinelIsReadWhereTheTextAloneWouldGetAnother() {
        // Recorded as ␁ (the build's first sample held ␀ in a value); this text alone would get ␀.
        final StroomInput.Sentinels sentinels = new StroomInput.Sentinels(Map.of(0x00, 0x2401));

        final List<Map<String, Object>> readers = StroomInput.within(sentinels, () ->
                StroomInput.readers(List.of(NUL_FIELDS)));
        final String parsed = StroomInput.within(sentinels, () -> StroomInput.asParsed(NUL_FIELDS));

        assertThat(readers).singleElement().satisfies(reader ->
                assertThat(reader).containsEntry("replacement", "\\u2401"));
        assertThat(parsed).contains("10:00:01␁alice smith");
        assertThat(sentinels.chosen()).isEmpty();
        // Outside the build, as before.
        assertThat(StroomInput.asParsed(NUL_FIELDS)).contains("10:00:01␀alice smith");
    }

    @Test
    void theFirstSentinelChosenInABuildsWorkServesEveryTextAfter() {
        // The first text's values hold ␀, so its NULs read as ␁; the second's would read as ␀ alone.
        final String first = NUL_FIELDS.replace("Head office", "Head ␀ office");
        final StroomInput.Sentinels sentinels = new StroomInput.Sentinels(Map.of());

        final String second = StroomInput.within(sentinels, () -> {
            StroomInput.asParsed(first);
            return StroomInput.asParsed(NUL_FIELDS);
        });

        assertThat(second).contains("10:00:01␁alice smith");
        assertThat(sentinels.chosen()).containsExactly(Map.entry(0x00, 0x2401));
    }

    @Test
    void aRecordedSentinelTheValuesHoldIsKeptAndSaid() {
        // Not switched silently: a new sentinel would need the reader and the splitter changed together.
        final String holding = NUL_FIELDS.replace("Head office", "Head ␀ office");
        final StroomInput.Sentinels sentinels = new StroomInput.Sentinels(Map.of(0x00, 0x2400));

        final StroomInput.Separators separators = StroomInput.within(sentinels, () ->
                StroomInput.separators(List.of(holding)));
        final List<String> warnings = StroomInput.within(sentinels, () ->
                StroomInput.sentinelsInValues(Map.of("stream 8", holding, "stream 9", NUL_FIELDS)));
        final String note = StroomInput.within(sentinels, () -> StroomInput.removedNote(List.of(holding)))
                .orElseThrow();

        assertThat(separators.found()).singleElement().satisfies(separator -> {
            assertThat(separator.sentinel()).isEqualTo(0x2400);
            assertThat(separator.inValues()).isTrue();
        });
        assertThat(warnings).singleElement().satisfies(warning ->
                assertThat(warning).startsWith("stream 8: its values hold ␀ (U+2400)")
                        .contains("\\x00", "ask the user", "reader and the Data Splitter changed together"));
        assertThat(note).contains("though values here hold it too");
        assertThat(sentinels.chosen()).isEmpty();
    }

    @Test
    void withoutSentinelsInForceNoValuesAreWarnedOf() {
        final String holding = NUL_FIELDS.replace("Head office", "Head ␀ office");

        assertThat(StroomInput.sentinelsInValues(Map.of("stream 8", holding))).isEmpty();
        assertThat(StroomInput.separators(List.of(holding)).found()).singleElement().satisfies(separator ->
                assertThat(separator.inValues()).isFalse());
    }

    @Test
    void twoSeparatorsOfOneFeedEachKeepTheirOwnSentinel() {
        // NUL between a record's parts and US between the fields of each: each its own sentinel, recorded or not.
        final String twoKinds = String.join("\n",
                "2026-11-30 10:00:01\u0000alice smith\u0000LOGIN\u001fHead office\u001ffloor 2\u001fok",
                "2026-11-30 10:05:12\u0000bob jones\u0000PAY RUN\u001fBatch #42\u001fapproved\u001fok",
                "2026-11-30 10:07:40\u0000carol white\u0000LOGOUT\u001fHead office\u001ffloor 2\u001fok",
                "2026-11-30 10:09:03\u0000dan brown\u0000EXPORT\u001fLedger: Q4\u001fdraft\u001fno") + "\n";
        // US's own picture is taken by NUL's recorded sentinel: US is given another.
        final StroomInput.Sentinels sentinels = new StroomInput.Sentinels(Map.of(0x00, 0x241F));

        final StroomInput.Separators separators = StroomInput.within(sentinels, () ->
                StroomInput.separators(List.of(twoKinds)));

        assertThat(separators.found()).extracting(StroomInput.Separator::codePoint, StroomInput.Separator::sentinel)
                .containsExactly(tuple(0x00, 0x241F),
                        tuple(0x1f, 0x2400));
        assertThat(sentinels.chosen()).containsExactly(Map.entry(0x1f, 0x2400));
    }

    @Test
    void aShortTextReadsTheSentinelInForceAsThePipelinesReaderWritesIt() {
        // A stream's first part of one record (2026-12-04): alone, its NULs can't be told to separate fields, and
        // were taken out, the fields running together. The pipeline's reader writes the sentinel for every NUL.
        final String shortPart = NulDelimitedFixtures.part(0, 1, true);
        final StroomInput.Sentinels sentinels = new StroomInput.Sentinels(Map.of(0x00, 0x2400));

        final String parsed = StroomInput.within(sentinels, () -> StroomInput.asParsed(shortPart));

        assertThat(parsed).startsWith("20261201␀000000␀sapprd00_PRD_00␀100␀USER0000␀")
                .endsWith("␀" + NulDelimitedFixtures.ODD_MESSAGE + "\n");
    }

    @Test
    void textsReadTogetherJudgeTheSeparatorOverAllTheirLines() {
        // Outside a build: the short part read beside the others, as one sample.
        final String shortPart = NulDelimitedFixtures.part(0, 1, true);
        final String longPart = NulDelimitedFixtures.part(1, 200, false);

        final String parsed = StroomInput.together(List.of(shortPart, longPart), () ->
                StroomInput.asParsed(shortPart));

        assertThat(parsed).startsWith("20261201␀000000␀sapprd00_PRD_00␀");
        // Alone, as before: nothing tells the NULs separate fields.
        assertThat(StroomInput.asParsed(shortPart)).startsWith("20261201000000sapprd00_PRD_00");
    }
}
