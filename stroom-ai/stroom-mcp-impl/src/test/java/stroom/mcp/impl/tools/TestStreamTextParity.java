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

import stroom.ai.impl.AiConfig;
import stroom.ai.impl.tools.AwkwardValues;
import stroom.ai.impl.tools.catalogue.CatalogueSample;
import stroom.ai.impl.tools.documents.DocumentAccess;
import stroom.ai.impl.tools.draft.DraftMapping;
import stroom.ai.impl.tools.draft.LocalCheck;
import stroom.ai.impl.tools.draft.PairMatches;
import stroom.ai.impl.tools.generation.TranslationMapping;
import stroom.ai.impl.tools.sample.RecordSplitter;
import stroom.ai.impl.tools.sample.SampleProfiler;
import stroom.ai.impl.tools.sample.SampleTexts;
import stroom.ai.impl.tools.sample.SplitterSpec;
import stroom.ai.impl.tools.sample.ToolJson;
import stroom.ai.impl.tools.sample.XmlTree;
import stroom.ai.impl.tools.streams.StreamReader;
import stroom.meta.shared.Meta;

import org.junit.jupiter.api.Test;
import org.mockito.Mockito;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import java.util.stream.IntStream;

import static org.assertj.core.api.Assertions.assertThat;

/// The readers of stream text agree (stream-paths audit, 2026-11-30): each awkward value, in a part of three records
/// and a part of one, in every format a stream holds records in, with a byte order mark and with CRLF line ends, is
/// read by survey_feed's record split, the sample streams' texts, the draft, the catalogue's check, the mapping
/// check's record documents, fetch_events' split and profile_sample's profile: the same records, of the same
/// format, holding the value as the source meant it. The differences that are deliberate are asserted as such, each
/// with its reason.
class TestStreamTextParity {

    private static final long STREAM = 5L;
    private static final List<Integer> COUNTS = List.of(3, 1);
    private static final String BOM = "﻿";
    private static final String HELD = "held json";
    private static final String KEY_VALUE = "key=value";
    private static final String CSV = "csv";
    private static final String XML = "xml";
    private static final Pattern C0 = Pattern.compile("[\\x00-\\x08\\x0b\\x0c\\x0e-\\x1f]");

    // The formats key=value and CSV records are written in here can't carry a value holding a double quote (a
    // key=value value has no escape for one); every other format carries every value it can hold.
    private static final List<String> QUOTED = List.of("quotes_backslashes", "key_value_specials", "csv_specials",
            "json_escapes", "nul");

    @Test
    void everyReaderReadsTheSameRecordsAndValues() {
        final List<String> differences = new ArrayList<>();
        for (final Shape shape : shapes()) {
            for (final AwkwardValues.Value value : shape.values()) {
                for (final int count : COUNTS) {
                    for (final Variant variant : Variant.values()) {
                        final String text = variant.applied(shape.writer().apply(new Written(value, count,
                                variant.lineEnd())));
                        final String said = shape.name() + " / " + value.name() + " / " + count + " / " + variant;
                        try {
                            differences.addAll(compared(said, shape, value, count, text));
                        } catch (final RuntimeException e) {
                            differences.add(said + ": " + e + " at " + List.of(e.getStackTrace()).subList(0,
                                    Math.min(4, e.getStackTrace().length)));
                        }
                    }
                }
            }
        }
        assertThat(differences).as("readers that disagree").isEmpty();
    }

    // How each reader reads the text, said where it isn't as the source meant it.
    private static List<String> compared(final String said,
                                         final Shape shape,
                                         final AwkwardValues.Value value,
                                         final int count,
                                         final String text) {
        final List<String> out = new ArrayList<>();
        final String expected = asRead(shape, value.text());

        // survey_feed: the part's head split into records (StreamReader.readHead drops a leading BOM first).
        final RecordSplitter.Chunk survey = RecordSplitter.split(dropBom(text), RecordSplitter.MAX_RECORDS, false);
        check(out, said, "survey records", survey.records().size(), count);
        check(out, said, "survey format", survey.format(), shape.splitFormat());
        for (int i = 0; i < survey.records().size(); i++) {
            final Object fields = survey.parsedAt(i) != null
                    ? survey.parsedAt(i)
                    : survey.records().get(i);
            holds(out, said, "survey record " + i, fields, expected);
        }

        // The sample streams' text, as every sample-stream tool reads it.
        final Map<String, String> named = sampled(text);
        check(out, said, "sampled texts", named.size(), 1);
        final List<String> texts = List.copyOf(named.values());

        // The draft (draft_translation_mapping stream_ids, catalogue_event_types' reading).
        final Map<String, Object> draft = DraftMapping.draft(SampleTexts.asRead(named), "", null, null, null,
                null, null, null, PairMatches.create());
        check(out, said, "draft records", draft.get("records"), count);
        check(out, said, "draft format", draft.get("format"), shape.draftFormat());
        final DraftMapping.Records drafted = DraftMapping.records(named, null);
        drafted.records().forEach(record -> holds(out, said, "draft record", record, expected));

        // The catalogue's check and the mapping check read the records as processing will (LocalCheck): a JSON
        // string cut at Stroom's JSONParser's stringTruncateLength, as processing cuts it (TOOLS.md, "The records";
        // ToolJson.loadsAsWritten).
        @SuppressWarnings("unchecked") final Map<String, Object> mapping = (Map<String, Object>) draft.get("mapping");
        final SplitterSpec splitter = draft.get("splitter") instanceof final Map<?, ?> spec
                ? SplitterSpec.fromMap(castMap(spec))
                : null;
        final TranslationMapping reading = CatalogueSample.reading(String.valueOf(mapping.get("input")),
                (String) mapping.get("record"), (String) mapping.get("xml_namespace"),
                strings(mapping.get("json_fields")), strings(mapping.get("xml_fields")), List.of(), List.of());
        final CatalogueSample catalogue = CatalogueSample.read(reading, texts, splitter, LocalCheck.JSON_PARSER_CUT,
                null);
        check(out, said, "catalogue records", catalogue.records().size(), count);
        final String cut = "json".equals(reading.input()) && expected.length() > LocalCheck.JSON_PARSER_CUT
                ? expected.substring(0, LocalCheck.JSON_PARSER_CUT)
                : expected;
        if (HELD.equals(shape.name()) && expected.length() > LocalCheck.JSON_PARSER_CUT) {
            // Held, the value is inside the record's JSON string, which processing cuts as a whole: what is left of
            // it is no JSON, so the held value can't be read (as in processing).
            final String held = "{\"v\":" + value.json() + "}";
            catalogue.records().forEach(record -> holds(out, said, "catalogue record", record,
                    held.substring(0, LocalCheck.JSON_PARSER_CUT)));
        } else {
            catalogue.records().forEach(record -> holds(out, said, "catalogue record", record, cut));
        }
        check(out, said, "mapping check documents", MappingSampleCheck.recordDocuments(reading, texts, splitter)
                .size(), count);

        // fetch_events: a raw stream Stroom holds as one record split as the survey splits it, each record the
        // stream's own text (TOOLS.md, fetch_events: "as Stroom holds it"); one record is Stroom's own, unsplit.
        final List<String> fetched = fetched(text);
        if (count > 1) {
            check(out, said, "fetch records", fetched.size(), count);
            for (final String record : fetched) {
                // An XML document's records too: their character references and quotes as the stream writes them
                // (a record written again had them as characters, so one copied from a fetch might not parse).
                if (!dropBom(text).contains(record)) {
                    out.add(said + ": fetch record isn't the stream's own text: " + ToolJson.dumps(record));
                }
            }
        } else {
            check(out, said, "fetch one record", fetched, null);
        }

        // profile_sample stream_ids.
        final Map<String, Object> profile = SampleProfiler.profile(texts.getFirst());
        check(out, said, "profile format", profile.get("format"), shape.draftFormat());
        return out;
    }

    private static void check(final List<String> out,
                              final String said,
                              final String what,
                              final Object actual,
                              final Object expected) {
        if (!String.valueOf(expected).equals(String.valueOf(actual))) {
            out.add(said + ": " + what + " " + actual + ", not " + expected);
        }
    }

    // The value as the source meant it among the record's values (a held JSON text read too).
    private static void holds(final List<String> out,
                              final String said,
                              final String what,
                              final Object record,
                              final String expected) {
        final List<String> values = new ArrayList<>();
        collect(record, values);
        if (!values.contains(expected)) {
            out.add(said + ": " + what + " doesn't hold the value as meant: " + ToolJson.dumps(values));
        }
    }

    private static void collect(final Object value, final List<String> into) {
        switch (value) {
            case null -> {
            }
            case final Map<?, ?> map -> map.values().forEach(item -> collect(item, into));
            case final List<?> list -> list.forEach(item -> collect(item, into));
            case final ToolJson.Repeated repeated -> repeated.values().forEach(item -> collect(item, into));
            case final XmlTree.Element element -> collect(LocalCheck.xmlFlat(element), into);
            case final String text -> {
                into.add(text);
                if (text.startsWith("{")) {
                    try {
                        collect(ToolJson.loads(text), into);
                    } catch (final ToolJson.JsonDecodeException e) {
                        // Not JSON text.
                    }
                }
            }
            default -> into.add(String.valueOf(value));
        }
    }

    // The value as every reader reads it from the shape, where that differs from the text the source meant; the
    // same in every reader, so the readers agree.
    private static String asRead(final Shape shape, final String text) {
        String read = text;
        if (KEY_VALUE.equals(shape.name()) || CSV.equals(shape.name())) {
            // A raw C0 control in a text format is taken out as Stroom's parsers take it out (StroomInput.asParsed:
            // XML 1.0 can't hold one), so processing never sees it either.
            read = C0.matcher(read).replaceAll("");
        }
        if (CSV.equals(shape.name()) || KEY_VALUE.equals(shape.name())) {
            // A CSV field's or a key=value value's leading and trailing white space is trimmed, as Stroom's Data
            // Splitter trims it, quoted or not (DS3Parser.normaliseBuffer; TestE2eAwkwardCharacters, the padded
            // value stored trimmed; the key=value dry run trims it too since 2026-12-08). An XML element's is kept,
            // as Stroom's XML parser keeps it (stored with its spaces there).
            read = read.strip();
        }
        return read;
    }

    // The text as SampleStreamTexts reads a stream of one part holding it.
    private static Map<String, String> sampled(final String text) {
        final StreamReader reader = Mockito.mock(StreamReader.class);
        Mockito.when(reader.meta(STREAM)).thenReturn(Meta.builder().id(STREAM).feedName("AWKWARD").build());
        Mockito.when(reader.partCount(STREAM)).thenReturn(1);
        Mockito.when(reader.charsetReport(STREAM)).thenReturn(null);
        SampledParts.stub(reader, STREAM, part -> text);
        final DocumentAccess access = Mockito.mock(DocumentAccess.class);
        Mockito.when(access.canViewData()).thenReturn(true);
        return new SampleStreamTexts(reader, access, AiConfig::new).read(List.of(STREAM)).texts();
    }

    // fetch_events' records of a raw stream holding the text as one record (StreamReader.splitRaw); null where it
    // is one record after all.
    @SuppressWarnings("unchecked")
    private static List<String> fetched(final String text) {
        final StreamReader reader = Mockito.mock(StreamReader.class);
        Mockito.when(reader.cachedRawText(STREAM, 0, StreamReader.MAX_SAMPLE_CHARS))
                .thenReturn(new StreamReader.RawText(dropBom(text), false));
        Mockito.when(reader.splitRaw(STREAM, 0, 0, 100, 1_000_000)).thenCallRealMethod();
        final Map<String, Object> split = reader.splitRaw(STREAM, 0, 0, 100, 1_000_000);
        return split == null
                ? null
                : (List<String>) split.get("records");
    }

    private static String dropBom(final String text) {
        return text.startsWith(BOM)
                ? text.substring(1)
                : text;
    }

    @SuppressWarnings("unchecked")
    private static Map<String, ?> castMap(final Map<?, ?> map) {
        return (Map<String, ?>) map;
    }

    private static List<String> strings(final Object value) {
        return value instanceof final List<?> list
                ? list.stream().map(String::valueOf).toList()
                : List.of();
    }

    // The formats a stream holds records in, each written with the value in field v of every record.
    private static List<Shape> shapes() {
        final List<AwkwardValues.Value> all = AwkwardValues.ALL;
        final List<AwkwardValues.Value> lineSafe = AwkwardValues.lineSafe().stream()
                .filter(value -> !QUOTED.contains(value.name()))
                .toList();
        return List.of(
                new Shape("json lines", all, TestStreamTextParity::jsonLines, "json lines", "json lines"),
                new Shape("json array", all, TestStreamTextParity::jsonArray, "json array", "json array"),
                new Shape(HELD, all, TestStreamTextParity::heldJson, "json lines", "json lines"),
                new Shape("translation input", all, written -> ToolJson.dumps(records(written)),
                        "json array", "json array"),
                new Shape(KEY_VALUE, lineSafe, TestStreamTextParity::keyValue, "key=value", "key=value"),
                new Shape(CSV, lineSafe, TestStreamTextParity::csv, "delimited", "delimited"),
                new Shape(XML, AwkwardValues.xmlSafe(), TestStreamTextParity::xml, "xml", "xml"));
    }

    private static List<Map<String, Object>> records(final Written written) {
        return IntStream.range(0, written.count())
                .mapToObj(n -> {
                    final Map<String, Object> record = new LinkedHashMap<>();
                    record.put("n", n);
                    record.put("kind", n % 2 == 0
                            ? "login"
                            : "logout");
                    record.put("v", written.value().text());
                    return record;
                })
                .toList();
    }

    private static List<String> jsonRecords(final Written written) {
        return IntStream.range(0, written.count())
                .mapToObj(n -> "{\"n\":" + n + ",\"kind\":\"" + kind(n) + "\",\"v\":" + written.value().json() + "}")
                .toList();
    }

    private static String jsonLines(final Written written) {
        return jsonRecords(written).stream().map(line -> line + written.lineEnd()).collect(Collectors.joining());
    }

    private static String jsonArray(final Written written) {
        return "[" + String.join("," + written.lineEnd(), jsonRecords(written)) + "]" + written.lineEnd();
    }

    private static String heldJson(final Written written) {
        return IntStream.range(0, written.count())
                .mapToObj(n -> "{\"n\":" + n + ",\"kind\":\"" + kind(n) + "\",\"event\":"
                               + ToolJson.dumps("{\"v\":" + written.value().json() + "}") + "}" + written.lineEnd())
                .collect(Collectors.joining());
    }

    private static String keyValue(final Written written) {
        return IntStream.range(0, written.count())
                .mapToObj(n -> "n=" + n + " kind=" + kind(n) + " v=\"" + written.value().text() + "\""
                               + written.lineEnd())
                .collect(Collectors.joining());
    }

    private static String csv(final Written written) {
        final String quoted = "\"" + written.value().text().replace("\"", "\"\"") + "\"";
        return "n,kind,v" + written.lineEnd() + IntStream.range(0, written.count())
                .mapToObj(n -> n + "," + kind(n) + "," + quoted + written.lineEnd())
                .collect(Collectors.joining());
    }

    private static String xml(final Written written) {
        return "<?xml version=\"1.1\" encoding=\"UTF-8\"?>" + written.lineEnd() + "<Events>" + written.lineEnd()
               + IntStream.range(0, written.count())
                       .mapToObj(n -> "<Event><n>" + n + "</n><kind>" + kind(n) + "</kind><v>"
                                      + AwkwardValues.xml11Text(written.value().text()) + "</v></Event>"
                                      + written.lineEnd())
                       .collect(Collectors.joining())
               + "</Events>" + written.lineEnd();
    }

    private static String kind(final int n) {
        return n % 2 == 0
                ? "login"
                : "logout";
    }


    // --------------------------------------------------------------------------------


    // A format: its name, the values it carries, how a part of it is written, and the format the survey's split and
    // the draft (and profile) say it is.
    private record Shape(String name,
                         List<AwkwardValues.Value> values,
                         Function<Written, String> writer,
                         String splitFormat,
                         String draftFormat) {

    }


    // What a part is written of.
    private record Written(AwkwardValues.Value value, int count, String lineEnd) {

    }


    // How a part's text is written: as it is, with a byte order mark first, or with CRLF line ends.
    private enum Variant {
        PLAIN("\n", ""),
        BOM("\n", TestStreamTextParity.BOM),
        CRLF("\r\n", "");

        private final String lineEnd;
        private final String prefix;

        Variant(final String lineEnd, final String prefix) {
            this.lineEnd = lineEnd;
            this.prefix = prefix;
        }

        String lineEnd() {
            return lineEnd;
        }

        String applied(final String text) {
            return prefix + text;
        }
    }
}
