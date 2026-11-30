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

import stroom.ai.impl.tools.ToolRefusal;

import org.junit.jupiter.api.Test;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class TestSampleTexts {

    private static final String PATHS = "c:\\Users\\pkimb\\Documents\\stroom-mcp\\sample-data\\fortios\\001_1.json, "
                                        + "c:\\Users\\pkimb\\Documents\\stroom-mcp\\sample-data\\fortios\\001_2.json";
    private static final String FORTIOS = "date=2026-10-01 time=10:00:00 devname=\"fw01\" srcip=10.0.0.1 "
                                          + "dstip=203.0.113.5 dstport=443 action=\"accept\"\n"
                                          + "date=2026-10-01 time=10:00:05 devname=\"fw01\" srcip=10.0.0.2 "
                                          + "dstip=203.0.113.6 dstport=80 action=\"deny\"\n";
    // A JSON line whose `event` holds JSON text with an escaped stack trace (two escaped newlines).
    private static final String ESCAPED_STACK = "{\"h\":\"x\",\"event\":\"{\\\"app\\\":\\\"A\\\",\\\"stack\\\":"
                                                + "\\\"a\\\\nb\\\\nc\\\"}\"}";

    private static Map<String, Object> named(final Object... keysAndValues) {
        return SampleProfiler.map(keysAndValues);
    }

    @Test
    void pathsAndReferencesAreNotSamples() {
        assertThat(SampleTexts.whyNotData(PATHS, "sample")).contains("is a file path");
        assertThat(SampleTexts.whyNotData("c:\\logs\\fw.log", "sample")).contains("is a file path");
        assertThat(SampleTexts.whyNotData("/var/log/syslog", "sample")).contains("is a file path");
        assertThat(SampleTexts.whyNotData("#file:fortios", "sample")).contains("is a file path");
        assertThat(SampleTexts.whyNotData("   ", "sample")).contains("is empty");
        assertThat(SampleTexts.whyNotData(FORTIOS, "sample")).isNull();
        // Data with commas is not a path list.
        assertThat(SampleTexts.whyNotData("2026-10-01T10:00:00Z,alice,login\n", "sample")).isNull();
        // JSON mentioning a path is data.
        assertThat(SampleTexts.whyNotData("{\"path\": \"c:\\\\x\\\\y.json\"}", "sample")).isNull();
        assertThatThrownBy(() -> SampleTexts.asNamedSamples(named("fortios", PATHS), null))
                .isInstanceOf(ToolRefusal.class)
                .hasMessageContaining("cannot read the client")
                .hasMessageContaining("read the file and pass its text");
        assertThat(SampleTexts.asNamedSamples(List.of(FORTIOS, FORTIOS), null).keySet())
                .containsExactly("sample 1", "sample 2");
        assertThat(SampleTexts.asNamedSamples(null, FORTIOS)).isEqualTo(Map.of("sample", FORTIOS));
    }

    @Test
    void samplesCutUpByTheToolCallAreExplained() {
        // Gemma 4 on vLLM, onboarding a CSV: the file's text cut at ':' and ',' into an object, inside a list.
        final Map<String, Object> broken = new LinkedHashMap<>();
        broken.put("\"sample_firewall_logs_20.csv\"", "\"timestamp");
        broken.put("device,event_type,severity,src_ip\\n2026-10-01T09", "00:12+10:00");
        broken.put("FW-EDGE-01,TRAFFIC,INFO,192.0.2.10\\n2026-10-01T09", "01:05+10:00");

        assertThatThrownBy(() -> SampleTexts.asNamedSamples(List.of(broken), null))
                .isInstanceOf(ToolRefusal.class)
                .hasMessageContaining("samples arrived broken")
                .hasMessageContaining("list of strings");
    }

    @Test
    void aListOfNameAndTextRecordsIsOneSampleEach() {
        final Map<String, String> expected = new LinkedHashMap<>();
        expected.put("fw.csv", FORTIOS);
        expected.put("sample 2", FORTIOS);

        assertThat(SampleTexts.asNamedSamples(List.of(named("name", "fw.csv", "text", FORTIOS),
                named("content", FORTIOS)), null)).isEqualTo(expected);
        assertThatThrownBy(() -> SampleTexts.asNamedSamples(List.of(named("name", "fw.csv", "text", PATHS)), null))
                .hasMessageContaining("is a file path");
    }

    @Test
    void aListOfNamedTextsIsReadAndADoublyEscapedOneIsRefused() {
        final Map<String, String> expected = new LinkedHashMap<>();
        expected.put("fw.log", FORTIOS);
        expected.put("sample 2", FORTIOS);

        assertThat(SampleTexts.asNamedSamples(List.of(named("fw.log", FORTIOS), FORTIOS), null)).isEqualTo(expected);
        // Decided with the user (2026-11-30): refused with what to send instead, never repaired.
        assertThatThrownBy(() -> SampleTexts.asNamedSamples(List.of("a,b\\n1,2\\n3,4"), null))
                .isInstanceOf(ToolRefusal.class)
                .hasMessage("sample 1 looks escaped twice: it is one line whose 2 literal \\n escapes read as line "
                            + "breaks give 3 records alike, so its line breaks were escaped once more than the data's "
                            + "own. Send the text with real line breaks, or upload the file with upload_sample "
                            + "files=[its path] (it then goes from the user's disk to Stroom whole, not through "
                            + "you).");
        // JSON escapes kept.
        assertThat(SampleTexts.asNamedSamples(named("fw.json", "{\"msg\": \"a\\nb\"}\n{\"msg\": \"c\"}"), null)
                .get("fw.json")).containsOnlyOnce("\\n");
    }

    @Test
    void aFileAReaderCutShortIsNotSampleData() {
        // Seen: VS Code's read_file cut 755 KB one-line JSON files at 2,000 characters; the agent closed each array
        // after three records, completing the cut one with values it made up, and uploaded that as the sample.
        final String cut = "[{\"a\": \"1\"}, {\"b\": \"2 x=1 [... truncated at 2000 characters]";

        assertThat(SampleTexts.whyNotData(cut, "sample")).contains("holds a file reader's cut ('[... truncated')");
        assertThat(SampleTexts.whyNotData(cut, "samples[0]")).contains("upload_sample files=[their paths]");
        // Data that happens to hold [...].
        assertThat(SampleTexts.whyNotData("msg=\"see [...] below\" n=3\n", "sample")).isNull();
    }

    @Test
    void aSampleThatIsNotTextIsRefused() {
        assertThatThrownBy(() -> SampleTexts.asNamedSamples(named("fw.log", 42L), null))
                .hasMessage("fw.log: a sample is the file's text, not int");
    }

    @Test
    void farMoreTextThanProfilingNeedsIsNotedForNextTime() {
        assertThat(SampleTexts.longSamplesNote(Map.of("small.log", FORTIOS))).isNull();

        final String note = SampleTexts.longSamplesNote(Map.of("big.log", "x".repeat(25_000)));

        assertThat(note).isEqualTo("More sample text than profiling needs: big.log (25,000 characters). About 10 "
                                   + "records a file is enough; for files on the user's disk give their paths "
                                   + "(start_onboarding files=), so the text never passes through you.");
        assertThat(SampleTexts.SAMPLE_GUIDE).startsWith("about 10 records and at most 8,000 characters a file");
    }

    @Test
    void aJsonLineHoldingAnEscapedStackTraceIsLeftAsItIs() {
        // Seen in user testing (2026-11-30): a JSON-lines export whose record held JSON text with an escaped stack
        // trace, one record to a part; its quotes were unescaped with its newlines, and the line no longer parsed.
        assertThat(SampleTexts.asNamedSamples(List.of(ESCAPED_STACK), null)).isEqualTo(Map.of("sample 1",
                ESCAPED_STACK));
        // A scope's one-record text ends with its line's newline.
        assertThat(SampleTexts.asNamedSamples(named("stream 7", ESCAPED_STACK + "\n"), null))
                .isEqualTo(Map.of("stream 7", ESCAPED_STACK + "\n"));
        assertThat(SampleProfiler.profile(SampleTexts.asNamedSamples(List.of(ESCAPED_STACK), null).get("sample 1")))
                .containsEntry("format", "json lines");
    }

    @Test
    void aModelsDoublyEscapedTextIsRefusedWhereverASampleIsChecked() {
        // One rule for every model-text sample (the draft's samples, upload_sample, build_translation_xslt sample=,
        // build_data_splitter): checkSample.
        final List<String> escaped = List.of(
                "{\\\"a\\\": \\\"1\\\"}\\n{\\\"a\\\": \\\"2\\\"}\\n{\\\"a\\\": \\\"3\\\"}",
                "a=1 b=2\\na=3 b=4\\na=5 b=6",
                "<E><a>1</a></E>\\n<E><a>2</a></E>\\n<E><a>3</a></E>",
                "2026-10-01T10:00:00Z one\\n2026-10-01T10:01:00Z two\\n2026-10-01T10:02:00Z three",
                "a\\tb\\n1\\t2\\n3\\t4");
        for (final String text : escaped) {
            assertThatThrownBy(() -> SampleTexts.checkSample(text, "sample")).as(text)
                    .isInstanceOf(ToolRefusal.class).hasMessageStartingWith("sample looks escaped twice");
        }
    }

    @Test
    void oneLineDataWhoseEscapesAreItsOwnIsNeverRefused() {
        // A JSON line, a Windows path in a key=value, CSV or XML record, and a quoted message holding \n escapes:
        // their lines, restored, aren't alike.
        final List<String> own = List.of(ESCAPED_STACK,
                "[{\"m\":\"a\\nb\\nc\"},{\"m\":\"d\"}]",
                "{\"path\":\"C:\\\\new\\\\temp\\\\notes\"}",
                "action=login path=C:\\new\\temp\\notes user=bob",
                "a=1 b=C:\\new x=2 c=D:\\new y=3",
                "2026-10-01T10:00:00Z,alice,login,C:\\new\\temp\\notes",
                "<Event><path>C:\\new\\temp\\notes</path></Event>",
                "app=a msg=\"x a\\nb\\nc\" level=1");
        for (final String text : own) {
            assertThat(SampleTexts.whyNotData(text, "sample")).as(text).isNull();
            assertThat(SampleTexts.asNamedSamples(List.of(text), null)).as(text).containsEntry("sample 1", text);
        }
    }

    @Test
    void textsReadFromStreamsAreNeverUnescaped() {
        // Key=value text whose value holds escaped quotes and newlines, as a stream holds it: not the model's
        // escaping, so kept exactly.
        final String text = "app=a msg=\"x \\\"y\\\" a\\nb\\nc\" level=1";
        final Map<String, String> read = Map.of("stream 7 part 2", text);

        assertThat(SampleTexts.asNamedSamples(SampleTexts.asRead(read), null)).isEqualTo(read);
        // Sent by a model, the same text is never changed either.
        assertThat(SampleTexts.asNamedSamples(List.of(text), null).get("sample 1")).isEqualTo(text);
    }
}
