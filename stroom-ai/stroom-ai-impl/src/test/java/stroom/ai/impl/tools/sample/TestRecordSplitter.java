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
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;
import java.util.stream.IntStream;

import static org.assertj.core.api.Assertions.assertThat;

class TestRecordSplitter {

    @Test
    void recordsWrittenBackInTheirContainerSplitAsThePartDid() {
        final List<String> parts = List.of("[{\"a\": 1},\n{\"a\": 2,\n \"b\": [1, 2]}]",
                "﻿{\"events\": [{\"a\": 1}, {\"a\": 2}], \"next\": \"x\"}",
                "<?xml version=\"1.0\"?>\n<Events xmlns=\"urn:e\">\n<Event><Id>1</Id></Event>\n<Event><Id>2</Id>"
                + "</Event>\n</Events>\n");
        for (final String text : parts) {
            final RecordSplitter.Chunk chunk = RecordSplitter.split(text);
            final String container = RecordSplitter.container(text, chunk);

            final RecordSplitter.Chunk again = RecordSplitter.split(RecordSplitter.inContainer(container,
                    chunk.records().subList(1, 2)));

            assertThat(again.format()).isEqualTo(chunk.format());
            assertThat(again.records()).containsExactly(chunk.records().get(1));
        }
        assertThat(RecordSplitter.container("{\"events\": [{\"a\": 1}, {\"a\": 2}]}", RecordSplitter.split(
                "{\"events\": [{\"a\": 1}, {\"a\": 2}]}"))).isEqualTo("{\"events\": [{records}]}");
    }

    @Test
    void partsWhoseRecordsStandAloneHaveNoContainer() {
        for (final String text : List.of("{\"a\": 1}\n{\"a\": 2}\n", "<E><Id>1</Id></E>\n<E><Id>2</Id></E>\n",
                "2026-12-04 a=1\n2026-12-04 a=2\n")) {
            assertThat(RecordSplitter.container(text, RecordSplitter.split(text))).isNull();
        }
    }

    @Test
    void aSingleJsonLineIsJsonLinesNotDelimited() {
        // Seen in the many-feeds e2e (2026-11-25): a dormant feed's only stream, one JSON object on one line, was
        // surveyed as delimited text (its commas and colons read as columns).
        final String line = "{\"time\": \"2026-05-09 08:00:01\", \"user\": \"u0\", \"action\": \"login\", "
                            + "\"host\": \"vpn-0\"}\n";

        final RecordSplitter.Chunk chunk = RecordSplitter.split(line);

        assertThat(chunk.format()).isEqualTo(RecordSplitter.JSON_LINES);
        assertThat(chunk.records()).hasSize(1);
        assertThat(chunk.parsedAt(0)).containsEntry("action", "login");
        assertThat(SampleProfiler.profile(line).get("format")).isEqualTo(SampleProfiler.JSON_LINES);
    }

    private static final String WINDOWS = "http://schemas.microsoft.com/win/2004/08/events/event";

    @Test
    void timestampedTextLinesAndJsonObjectLinesAreMixedLinesARecordALine() {
        // Seen in the evals (2026-12-04, a PEGA-like stream of log4j text lines and JSON lines only): read as
        // multi-line text, each JSON line folded into the text record before it, and only the text heads signed.
        final String text = """
                2026-12-02 02:00:54,113 INFO  [exec-13] com.example.workflow.engine.Scheduler - Tick in 14 ms
                {"@timestamp":"2026-12-02T02:01:03.139Z","level":"DEBUG","logger_name":"Rule.Heartbeat","message":"ok"}
                {"@timestamp":"2026-12-02T02:01:17.221Z","level":"DEBUG","logger_name":"Rule.Heartbeat","message":"ok"}
                2026-12-02 02:02:25,215 INFO  [exec-12] com.example.workflow.cache.CacheManager - Evicted 15 entries
                {"@timestamp":"2026-12-02T02:02:51.842Z","level":"INFO","logger_name":"Rule.Reassign","case":"C-1"}
                {"@timestamp":"2026-12-02T02:03:10.476Z","level":"DEBUG","logger_name":"Rule.Queue_Poll","n":37}
                2026-12-02 02:04:21,767 INFO  [exec-6] com.example.workflow.db.ConnectionPool - Pool stats: active=4
                {"@timestamp":"2026-12-02T02:05:53.692Z","level":"DEBUG","logger_name":"Rule.Cache_Refresh","n":1}
                """;

        final RecordSplitter.Chunk chunk = RecordSplitter.split(text, 100, false);

        assertThat(chunk.format()).isEqualTo(SampleProfiler.MIXED_LINES);
        assertThat(chunk.records()).hasSize(8);
        assertThat(chunk.parsedAt(1)).containsEntry("logger_name", "Rule.Heartbeat");
    }

    @Test
    void textLinesWithStackTracesAndJsonSpreadOverLinesStayMultiLineRecords() {
        // Continuation lines that are part of the record (a stack trace, an object written over several lines) are
        // no JSON line of their own.
        final String text = """
                2026-12-02 02:00:54,113 ERROR [exec-13] com.example.Pay - Gateway call failed
                java.net.SocketTimeoutException: Read timed out
                    at com.example.Pay.call(Pay.java:42)
                2026-12-02 02:01:54,113 INFO  [exec-13] com.example.Pay - Request body
                {
                  "path": "/a"
                }
                2026-12-02 02:02:54,113 INFO  [exec-13] com.example.Pay - Gateway call done
                """;

        final RecordSplitter.Chunk chunk = RecordSplitter.split(text, 100, false);

        assertThat(chunk.format()).isEqualTo(SampleProfiler.MULTI_LINE);
        assertThat(chunk.records()).hasSize(3);
    }


    @Test
    void linesFromFurtherIntoAMixedPartAreItsRecordsWhateverTheirFormat() {
        // A stretch of one format's lines, from a part read as mixed lines: a record a line, as the part's, the
        // cut-off last line dropped.
        final RecordSplitter.Chunk chunk = RecordSplitter.splitAs(SampleProfiler.MIXED_LINES,
                "user=bob action=logout\nuser=carol action=login\nuser=da", 10, true);

        assertThat(chunk.format()).isEqualTo(SampleProfiler.MIXED_LINES);
        assertThat(chunk.records()).containsExactly("user=bob action=logout", "user=carol action=login");
        assertThat(RecordSplitter.splitAs(SampleProfiler.MIXED_LINES, "a\nb\nc\n", 2, false).records())
                .containsExactly("a", "b");
        // Other formats split as ever.
        assertThat(RecordSplitter.splitAs(RecordSplitter.JSON_LINES, "{\"a\": 1}\n{\"a\": 2}\n", 10, false)
                .format()).isEqualTo(RecordSplitter.JSON_LINES);
    }

    @Test
    void controlCharactersXmlDoesNotAllowAreTakenOutAsStroomsParserTakesThemOut() {
        // Seen: JSON lines holding a raw (unescaped) form feed and NUL inside a string didn't parse, and the survey
        // called the feed unreadable; Stroom's parser takes them out first, and processed every record.
        final String text = "{\"a\": \"x\fy\", \"b\": 1}\n{\"a\": \"p\0q\", \"b\": 2}\n"
                            + "{\"a\": \"z\", \"b\": 3}\n";

        final RecordSplitter.Chunk chunk = RecordSplitter.split(text, 1000, false);

        assertThat(chunk.format()).isEqualTo(RecordSplitter.JSON_LINES);
        assertThat(chunk.records()).hasSize(3);
        assertThat(chunk.parsedAt(0)).containsEntry("a", "xy");
        assertThat(chunk.parsedAt(1)).containsEntry("a", "pq");
        assertThat(String.join("", chunk.records())).doesNotContain("\f", "\0");
    }

    @Test
    void jsonLinesWhoseValuesHoldLineSeparatorsAreARecordALine() {
        // Seen in chat 176: Azure audit JSON lines split at a \u2028 in a value, each piece failing to parse.
        final String text = "{\"a\": \"x\u2028y\"}\n{\"a\": \"p\u2029q\u0085r\"}\r\n{\"a\": \"z\"}\n";

        final RecordSplitter.Chunk chunk = RecordSplitter.split(text, 1000, false);

        assertThat(chunk.format()).isEqualTo("json lines");
        assertThat(chunk.records()).hasSize(3);
        assertThat(chunk.parsedAt(0)).containsEntry("a", "x\u2028y");
    }

    @Test
    void xmlFragmentsAreRecordsWithTheirOwnNamespace() {
        final String text = IntStream.range(0, 5)
                .mapToObj(n -> "<Event xmlns=\"urn:win\"><Id>" + n + "</Id></Event>")
                .reduce("", (a, b) -> a + b + "\n");

        final RecordSplitter.Chunk chunk = RecordSplitter.split(text, 1000, false);

        assertThat(chunk.format()).isEqualTo(RecordSplitter.XML_FRAGMENTS);
        assertThat(chunk.records()).hasSize(5);
        assertThat(chunk.records().get(2)).isEqualTo("<Event xmlns=\"urn:win\"><Id>2</Id></Event>");
    }

    @Test
    void theChildrenOfAnXmlRootAreRecordsEvenWhenItIsCutOff() {
        final String text = "<?xml version=\"1.0\"?><records><r><a>1</a></r><r><a>2</a></r><r><a>3";

        final RecordSplitter.Chunk chunk = RecordSplitter.split(text, 1000, true);

        assertThat(chunk.format()).isEqualTo(RecordSplitter.XML);
        assertThat(chunk.records()).containsExactly("<r><a>1</a></r>", "<r><a>2</a></r>");
        assertThat(chunk.root()).isEqualTo("<records>\n{records}\n</records>");
    }

    @Test
    void theItemsOfAJsonArrayAreRecordsUpToACutOffEnd() {
        final RecordSplitter.Chunk chunk = RecordSplitter.split("[{\"a\": 1},\n {\"a\": 2},\n {\"a\": 3", 1000,
                true);

        assertThat(chunk.format()).isEqualTo(RecordSplitter.JSON_ARRAY);
        assertThat(chunk.records()).containsExactly("{\"a\": 1}", "{\"a\": 2}");
    }

    @Test
    void theArrayOneObjectWrapsTheRecordsInHoldsThem() {
        // As AWS CloudTrail writes them.
        final RecordSplitter.Chunk chunk = RecordSplitter.split(
                "{\"Records\": [{\"e\": 1}, {\"e\": 2}, {\"e\": 3}], \"n\": [1]}", 1000, false);

        assertThat(chunk.format()).isEqualTo(RecordSplitter.JSON_OBJECT);
        assertThat(chunk.records()).containsExactly("{\"e\": 1}", "{\"e\": 2}", "{\"e\": 3}");
        assertThat(chunk.parsed().getFirst()).isEqualTo(Map.of("e", 1L));
    }

    // A JSON record's text as the stream holds it, not written again (stream-paths audit, 2026-11-30: written with
    // ToolJson.dumps, non-ASCII was escaped, numbers re-spelt and a repeated key dropped, in fetch_events' records,
    // scoped texts and survey examples).
    private static final String AS_WRITTEN = "{\"user\":\"José\",\"n\":1.50,\"tag\":\"a\",\"tag\":\"b\"}";

    @Test
    void aJsonArraysRecordsAreTheirTextAsTheStreamHoldsIt() {
        final RecordSplitter.Chunk chunk = RecordSplitter.split("[" + AS_WRITTEN + ",\n  {\"user\": \"Zoë\"}]",
                1000, false);

        assertThat(chunk.format()).isEqualTo(RecordSplitter.JSON_ARRAY);
        assertThat(chunk.records()).containsExactly(AS_WRITTEN, "{\"user\": \"Zoë\"}");
        assertThat(chunk.parsedAt(1)).containsEntry("user", "Zoë");
    }

    @Test
    void theRecordsOneObjectWrapsAreTheirTextAsTheStreamHoldsIt() {
        final RecordSplitter.Chunk chunk = RecordSplitter.split("{\"n\": [1], \"Records\": [" + AS_WRITTEN
                                                                + ", {\"user\": \"Zoë\"}]}", 1000, false);
        // Cut off: the records whole before the cut.
        final RecordSplitter.Chunk cut = RecordSplitter.split("{\"Records\": [" + AS_WRITTEN + ", {\"user\": \"Zo",
                1000, true);

        assertThat(chunk.format()).isEqualTo(RecordSplitter.JSON_OBJECT);
        assertThat(chunk.records()).containsExactly(AS_WRITTEN, "{\"user\": \"Zoë\"}");
        assertThat(cut.records()).containsExactly(AS_WRITTEN);
    }

    @Test
    void aDelimitedStreamsHeaderIsGivenApartFromItsRecords() {
        // Seen in e2e (evaluate_and_fix): the header line was dropped from the records and given nowhere.
        final RecordSplitter.Chunk chunk = RecordSplitter.split(
                "time,user,host\n2026-09-28T10:00:00,alice,ws01\n2026-09-28T10:05:00,bob,ws02\n", 1000, false);

        assertThat(chunk.format()).isEqualTo(RecordSplitter.DELIMITED);
        assertThat(chunk.header()).isEqualTo("time,user,host");
        assertThat(chunk.records()).containsExactly("2026-09-28T10:00:00,alice,ws01", "2026-09-28T10:05:00,bob,ws02");
        assertThat(chunk.parsed().get(1)).isEqualTo(Map.of("time", "2026-09-28T10:05:00", "user", "bob",
                "host", "ws02"));
    }

    @Test
    @Timeout(30)
    void aDelimitedRecordWithAVeryLongFieldIsSplit() {
        // Seen in testing: a 250,000-character URL query stopped the whole stream part being split, so the survey
        // read none of it ("could not split records: field larger than field limit (131072)").
        final String url = "https://api.example.com/export?ids=" + "0123456789abcdef".repeat(15_625);
        final RecordSplitter.Chunk chunk = RecordSplitter.split(
                "time,user,url\n2026-09-28T10:00:00,alice,/a\n2026-09-28T10:05:00,bob," + url
                + "\n2026-09-28T10:10:00,carol,/c\n", 1000, false);

        assertThat(chunk.format()).isEqualTo(RecordSplitter.DELIMITED);
        assertThat(chunk.records()).hasSize(3);
        assertThat(chunk.parsed().get(1)).isEqualTo(Map.of("time", "2026-09-28T10:05:00", "user", "bob",
                "url", url));
        assertThat(chunk.parsed().get(2)).containsEntry("user", "carol");
    }

    @Test
    void jsonLinesAreRecordsALine() {
        final RecordSplitter.Chunk chunk = RecordSplitter.split("{\"a\":1}\n{\"a\":2}\n", 1000, false);

        assertThat(chunk.format()).isEqualTo(RecordSplitter.JSON_LINES);
        assertThat(chunk.records()).containsExactly("{\"a\":1}", "{\"a\":2}");
    }

    @Test
    void otherTextIsALineARecordWithACutOffLastLineDropped() {
        final RecordSplitter.Chunk chunk = RecordSplitter.split("one thing\nanother thing\nhalf a th", 1000, true);

        assertThat(chunk.format()).isEqualTo(RecordSplitter.UNKNOWN_TEXT);
        assertThat(chunk.records()).isEqualTo(List.of("one thing", "another thing"));
    }

    @Test
    void cutOffHeadsKeepOnlyCompleteRecords() {
        final List<Object> items = new ArrayList<>();
        IntStream.range(0, 50).forEach(i -> items.add(SampleProfiler.map("n", (long) i, "action", "x")));
        final String array = ToolJson.dumps(items);

        final RecordSplitter.Chunk json = RecordSplitter.split(array.substring(0, 500), 5000, true);

        assertThat(json.format()).isEqualTo("json array");
        assertThat(json.records()).hasSizeBetween(1, 49).allSatisfy(r -> assertThat(ToolJson.loads(r)).isNotNull());
        final String xml = "<audit>" + IntStream.range(0, 50).mapToObj(i -> "<entry><op>read</op><n>" + i
                                                                            + "</n></entry>")
                .collect(Collectors.joining()) + "</audit>";
        final RecordSplitter.Chunk cutXml = RecordSplitter.split(xml.substring(0, 600), 5000, true);
        assertThat(cutXml.format()).isEqualTo("xml");
        assertThat(cutXml.records().getLast()).endsWith("</entry>");
        assertThat(cutXml.records()).hasSizeLessThan(50);
        final String lines = IntStream.range(0, 30).mapToObj(i -> "2026-09-28T15:00:0" + (i % 10) + "Z fw "
                                                                  + "action=allow src=10.0.0." + i + " dport=53\n")
                .collect(Collectors.joining());
        final RecordSplitter.Chunk cutLines = RecordSplitter.split(lines.substring(0, 700), 5000, true);
        assertThat(cutLines.records()).allMatch(r -> r.endsWith("dport=53"));
    }

    @Test
    void xmlFragmentsKeepTheirNamespaceInTheExamples() {
        // Seen in Ask Stroom AI: Windows events shown as <Event> without their xmlns, which the XSLT must match;
        // the agent read the stream again to find it.
        final RecordSplitter.Chunk chunk = RecordSplitter.split("<Event xmlns=\"" + WINDOWS + "\"><EventID>1000"
                                                                + "</EventID></Event>\n<Event xmlns=\"" + WINDOWS
                                                                + "\"><EventID>1001</EventID></Event>\n");

        assertThat(chunk.format()).isEqualTo("xml fragments");
        assertThat(chunk.records()).allMatch(r -> r.startsWith("<Event xmlns=\"" + WINDOWS + "\">"));
        final RecordSplitter.Chunk document = RecordSplitter.split("<Events xmlns=\"" + WINDOWS + "\"><Event>"
                                                                   + "<EventID>1</EventID></Event><Event><EventID>2"
                                                                   + "</EventID></Event></Events>");
        assertThat(document.records().getFirst()).isEqualTo("<Event><EventID>1</EventID></Event>");
        assertThat(document.root()).contains("xmlns=\"" + WINDOWS + "\"");
    }

    @Test
    void surveySplitsFragmentsIntoRecordsAndWritesThemBackAsLines() {
        final String sample = SampleFixtures.eval("12_xml_fragments_events").getFirst();

        final RecordSplitter.Chunk chunk = RecordSplitter.split(sample);

        assertThat(chunk.format()).isEqualTo("xml fragments");
        assertThat(chunk.records()).hasSize(3);
        assertThat(chunk.parsed().getFirst()).containsEntry("EventID", "4624");
        assertThat((String) chunk.parsed().getFirst().get("TimeCreated@SystemTime")).startsWith("2026-10-01");
        // The cut-off last fragment is dropped.
        assertThat(RecordSplitter.split(sample.substring(0, sample.length() - 40), 5000, true).records()).hasSize(2);
    }

    @Test
    void theSurveyReadsTheDataLinesUnderTheirColumns() {
        final RecordSplitter.Chunk chunk = RecordSplitter.split(TestSplitterDryRun.BLUECOAT);

        assertThat(chunk.records()).hasSize(4).noneMatch(r -> r.startsWith("#"));
        assertThat(chunk.parsed().get(1)).containsEntry("s-action", "TCP_DENIED");
    }

    @Test
    void aRecordThatEndsAtAMarkedLineIsOneRecord() {
        assertThat(RecordSplitter.split(TestSplitterDryRun.CRI_TEXT).records()).hasSize(3);
    }

    @Test
    void recordsOfSeveralLinesAreGroupedFromWhereEachStarts() {
        final String log = "2026-10-01 10:00:00 ERROR Failed\n\tat a.b(C.java:1)\n2026-10-01 10:00:01 INFO Fine\n"
                           + "2026-10-01 10:00:02 WARN Odd\n\tat d.e(F.java:2)\n";

        final RecordSplitter.Chunk chunk = RecordSplitter.split(log);

        assertThat(chunk.format()).isEqualTo("multi-line text");
        assertThat(chunk.records()).containsExactly("2026-10-01 10:00:00 ERROR Failed\n\tat a.b(C.java:1)",
                "2026-10-01 10:00:01 INFO Fine", "2026-10-01 10:00:02 WARN Odd\n\tat d.e(F.java:2)");
    }

    @Test
    void quotedValuesHoldingNewLinesAreOneRecord() {
        final String tickets = "id,opened,summary\n1,2026-10-01T10:00:00Z,\"Printer jams\non floor 2\"\n"
                               + "2,2026-10-01T11:00:00Z,\"VPN drops\"\n3,2026-10-01T12:00:00Z,\"Screen\nflickers\"\n";

        final RecordSplitter.Chunk chunk = RecordSplitter.split(tickets);

        assertThat(chunk.header()).isEqualTo("id,opened,summary");
        assertThat(chunk.records()).hasSize(3);
        assertThat(chunk.parsed().getFirst()).containsEntry("summary", "Printer jams\non floor 2");
    }

    @Test
    void keyValueLinesAreReadAsTheirPairs() {
        final RecordSplitter.Chunk chunk = RecordSplitter.split(SampleFixtures.format("kv_quoted"));

        assertThat(chunk.format()).isEqualTo("key=value");
        assertThat(chunk.parsed().get(1)).containsEntry("user", "bob smith").containsEntry("action", "deny");
    }

    @Test
    void anXmlDocumentsRecordsKeepTheirRootApart() {
        final RecordSplitter.Chunk xml = RecordSplitter.split("<audit xmlns=\"urn:x\"><entry><op>read</op></entry>"
                                                              + "</audit>");
        assertThat(xml.records().getFirst()).doesNotContain("xmlns");
        assertThat(xml.root()).startsWith("<audit xmlns=\"urn:x\">");
    }

    @Test
    void anXmlDocumentsRecordsAreTheStreamsOwnText() {
        // As a JSON array's items are (stream-paths audit, 2026-11-30): written again, a character reference came
        // back as the character (a form feed XML 1.0 can't hold, a NEL that XML 1.1 reads as a line end) and an
        // attribute's &quot; as a quote, so a record copied from a fetch might not parse.
        final List<String> records = List.of(
                "<r a=\"&quot;q&quot; &amp; 1\"><v>form&#xc;feed&#x85;nel&#x2028;ls&#13;cr</v></r>",
                "<r><!-- a > comment --><v><![CDATA[<b> & ]]>c</v><e x='>'/></r>",
                "<r/>");
        final String text = "<?xml version=\"1.1\" encoding=\"UTF-8\"?>\r\n<audit>\r\n" + String.join("\r\n",
                records) + "\r\n</audit>\r\n";

        final RecordSplitter.Chunk xml = RecordSplitter.split(text);

        assertThat(xml.format()).isEqualTo(RecordSplitter.XML);
        assertThat(xml.records()).isEqualTo(records);
        assertThat(xml.parsedAt(0)).containsEntry("v", "form\ffeed\u0085nel\u2028ls\rcr");
    }

    @Test
    void xmlFragmentsAreTheStreamsOwnText() {
        final List<String> records = List.of("<Event xmlns=\"urn:win\"><Id>1</Id><Data>&quot;a&quot;</Data></Event>",
                "<Event xmlns=\"urn:win\"><Id>2</Id><Data>&#x9;</Data></Event>");

        final RecordSplitter.Chunk chunk = RecordSplitter.split(String.join("\n", records) + "\n");

        assertThat(chunk.format()).isEqualTo(RecordSplitter.XML_FRAGMENTS);
        assertThat(chunk.records()).isEqualTo(records);
    }

    @Test
    void anXmlElementsLeadingAndTrailingSpacesAreKeptAsStroomsXmlParserKeepsThem() {
        // Processing keeps them (TestE2eAwkwardCharacters: the padded value stored with its spaces); a Data
        // Splitter's field is trimmed.
        final RecordSplitter.Chunk xml = RecordSplitter.split("<audit><entry><op>  read  </op><n>1</n></entry>"
                                                              + "<entry><op> write</op><n>2</n></entry></audit>");

        assertThat(xml.parsedAt(0)).containsEntry("op", "  read  ");
        assertThat(xml.parsedAt(1)).containsEntry("op", " write");
    }

    static List<String> allSamples() {
        return TestSampleProfiler.allSamples();
    }

    @Test
    void aJsonArrayCutAtTheReadLimitSaysSoRatherThanStoppingSilently() {
        // Seen in user testing: a one-line array cut inside a \\u escape stopped the split, its part said to hold no
        // records and nothing said why.
        final String part = OpenWebUiParts.part(150_000, OpenWebUiParts.ESCAPE_AT);

        final RecordSplitter.Chunk chunk = RecordSplitter.split(part.substring(0, OpenWebUiParts.PART_READ), 100,
                true);

        assertThat(chunk.records()).isEmpty();
        assertThat(chunk.note()).isEqualTo("the array is cut at the read limit (100,000 characters) inside record 1: "
                                           + "the 0 whole records before it are read");
    }

    @Test
    void aJsonArrayRecordThatIsntValidIsSaidWhere() {
        final RecordSplitter.Chunk chunk = RecordSplitter.split("[{\"a\": 1}, {\"a\": \"x\\+y\"}, {\"a\": 3}]",
                100, false);

        assertThat(chunk.records()).hasSize(1);
        assertThat(chunk.note()).startsWith("record 2 isn't valid JSON (").endsWith("the 1 records before it are read");
    }

    @Test
    void aWholeJsonArrayHasNoNote() {
        assertThat(RecordSplitter.split("[{\"a\": 1}]").note()).isNull();
    }

    @ParameterizedTest
    @MethodSource("allSamples")
    void everySampleSourcesSendSplitsIntoRecords(final String name) {
        final RecordSplitter.Chunk chunk = RecordSplitter.split(TestSampleProfiler.sample(name));

        assertThat(chunk.records()).as(name).isNotEmpty();
        assertThat(chunk.parsed()).as(name).hasSameSizeAs(chunk.records());
    }

    @Test
    void aWholeJsonObjectAmongMixedLinesHasItsFieldsAsItsView() {
        final RecordSplitter.Chunk chunk = RecordSplitter.split(TestShapes.mixedWithJson(3));

        assertThat(chunk.format()).isEqualTo(SampleProfiler.MIXED_LINES);
        for (int i = 0; i < chunk.records().size(); i++) {
            if (chunk.records().get(i).startsWith("{")) {
                assertThat(chunk.parsedAt(i)).containsKeys("logger_name", "level", "message");
            } else {
                assertThat(chunk.parsedAt(i)).as(chunk.records().get(i)).isNull();
            }
        }
    }

    @Test
    void aWholeJsonObjectAmongLinesSplitFurtherInAsMixedLinesHasItsView() {
        final RecordSplitter.Chunk chunk = RecordSplitter.splitAs(SampleProfiler.MIXED_LINES,
                "plain text line\n{\"logger_name\": \"a.B\"}\n{\"cut\": \n", 10, false);

        assertThat(chunk.parsedAt(0)).isNull();
        assertThat(chunk.parsedAt(1)).containsEntry("logger_name", "a.B");
        assertThat(chunk.parsedAt(2)).isNull();
    }

    @Test
    void aHeadOfOneRecordLongerThanTheReadSaysSoAndIsNotCef() {
        // Seen in testing (2026-12-03): a JSON line holding a multi-megabyte image, cut by the read with no line
        // end, split into no record and called CEF.
        final String head = "{\"user\": \"u1\", \"image\": \"data:image/png;base64," + "QUJD".repeat(5_000);

        final RecordSplitter.Chunk chunk = RecordSplitter.split(head, 100, true);

        assertThat(chunk.format()).isNotEqualTo(SampleProfiler.CEF_FORMAT);
        assertThat(chunk.records()).isEmpty();
        assertThat(chunk.note()).isEqualTo("its first record is longer than the read (20,047 characters, with no "
                                           + "line end): no whole record was read");
    }

    @Test
    void aWholeHeadOfOneLineWithNoLineEndIsARecord() {
        final RecordSplitter.Chunk chunk = RecordSplitter.split("plain text with no line end", 100, false);

        assertThat(chunk.records()).containsExactly("plain text with no line end");
        assertThat(chunk.note()).isNull();
    }

    @Test
    void linesOfTheFormatDetectedBeforeAreSplitByItAsDetectingWouldSplitThem() {
        final RecordSplitter.Split first = RecordSplitter.splitFor(TestShapes.mixedWithJson(3), 1000, false, null);
        final String later = TestShapes.mixedWithJson(5);

        final RecordSplitter.Split split = RecordSplitter.splitFor(later, 1000, false, first.detected());

        assertThat(first.detected().format()).isEqualTo(SampleProfiler.MIXED_LINES);
        assertThat(split.detected()).isSameAs(first.detected());
        final RecordSplitter.Chunk detecting = RecordSplitter.split(later, 1000, false);
        assertThat(split.chunk().format()).isEqualTo(detecting.format());
        assertThat(split.chunk().records()).isEqualTo(detecting.records());
        assertThat(split.chunk().parsed()).isEqualTo(detecting.parsed());
    }

    @Test
    void linesThatDontReadAsTheFormatDetectedBeforeAreDetectedAfresh() {
        final RecordSplitter.Split first = RecordSplitter.splitFor(TestShapes.mixedWithJson(3), 1000, false, null);
        final String jsonLines = "{\"action\": \"login\"}\n{\"action\": \"logout\"}\n{\"action\": \"login\"}\n";

        final RecordSplitter.Split split = RecordSplitter.splitFor(jsonLines, 1000, false, first.detected());

        assertThat(split.chunk().format()).isEqualTo(RecordSplitter.JSON_LINES);
        assertThat(split.detected().format()).isEqualTo(RecordSplitter.JSON_LINES);
        assertThat(split.chunk().records()).hasSize(3);
    }

    @Test
    void linesThatStopReadingAsTheFormatDetectedBeforePastItsProbeAreDetectedAfresh() {
        final List<String> lines = new ArrayList<>();
        for (int i = 0; i < 300; i++) {
            lines.add("{\"n\": " + i + "}");
        }
        final RecordSplitter.Split first = RecordSplitter.splitFor(String.join("\n", lines) + "\n", 1000, false,
                null);
        for (int i = 0; i < 300; i++) {
            lines.add("plain text line " + i);
        }
        final String later = String.join("\n", lines) + "\n";

        final RecordSplitter.Split split = RecordSplitter.splitFor(later, 1000, false, first.detected());

        assertThat(first.detected().format()).isEqualTo(RecordSplitter.JSON_LINES);
        assertThat(split.chunk().format()).isEqualTo(RecordSplitter.split(later, 1000, false).format());
        assertThat(split.chunk().records()).hasSize(600);
    }

    @Test
    void textNotOfLinesTellsNoLineFormat() {
        final RecordSplitter.Split split = RecordSplitter.splitFor("[{\"a\": 1}, {\"a\": 2}]", 1000, false, null);

        assertThat(split.chunk().format()).isEqualTo(RecordSplitter.JSON_ARRAY);
        assertThat(split.detected()).isNull();
    }

    @Test
    void aPartTooShortToProfileIsReadAsAnEarlierPartsHeaderlessCells() {
        // 2026-12-04: a NUL-separated part of two records, its separators read, profiled as ',' (its messages'
        // commas) and not as the earlier parts' format: the census counted its records as of no source type.
        final String two = NulDelimitedFixtures.part(0, 2, true);
        final String earlier = NulDelimitedFixtures.part(1, 200, false);

        final RecordSplitter.Split split = StroomInput.together(List.of(two, earlier), () -> RecordSplitter.splitFor(
                two, 1000, false, RecordSplitter.splitFor(earlier, 1000, false, null).detected()));

        assertThat(split.chunk().parsed()).hasSize(2).allSatisfy(record -> assertThat(record).hasSize(15));
        assertThat(split.chunk().parsed().getFirst()).containsEntry("col10", "Logon")
                .containsEntry("col15", NulDelimitedFixtures.ODD_MESSAGE);
        // Lines of another shape are profiled as their own.
        final RecordSplitter.Split other = StroomInput.together(List.of(two, earlier), () -> RecordSplitter.splitFor(
                "a,b\nc,d\n", 1000, false, RecordSplitter.splitFor(earlier, 1000, false, null).detected()));
        assertThat(other.chunk().records()).hasSize(2);
        assertThat(other.chunk().parsed().getFirst()).hasSize(2);
    }
}
