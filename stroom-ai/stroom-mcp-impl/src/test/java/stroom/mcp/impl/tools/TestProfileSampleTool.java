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
import stroom.ai.impl.tools.ToolRefusal;
import stroom.ai.impl.tools.ToolResult;
import stroom.ai.impl.tools.documents.DocumentAccess;
import stroom.ai.impl.tools.sample.JsonStringValues;
import stroom.ai.impl.tools.sample.SampleProfiler;
import stroom.ai.impl.tools.streams.StreamReader;
import stroom.ai.shared.AiToolCategory;
import stroom.meta.shared.Meta;
import stroom.util.json.JsonUtil;

import org.junit.jupiter.api.Test;
import org.mockito.Mockito;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/// profile_sample, the tool.
class TestProfileSampleTool {

    static final String PATHS = "c:\\Users\\pkimb\\Documents\\stroom-mcp\\sample-data\\fortios\\001_1.json, "
                                + "c:\\Users\\pkimb\\Documents\\stroom-mcp\\sample-data\\fortios\\001_2.json";
    static final String FORTIOS = "date=2026-10-01 time=10:00:00 devname=\"fw01\" srcip=10.0.0.1 dstip=203.0.113.5 "
                                  + "dstport=443 action=\"accept\"\n"
                                  + "date=2026-10-01 time=10:00:05 devname=\"fw01\" srcip=10.0.0.2 dstip=203.0.113.6 "
                                  + "dstport=80 action=\"deny\"\n";

    private static final String BUILD = "acme-v1";
    // Fields NUL-delimited (an ERP feed's, 2026-12-02), values holding spaces.
    private static final String NUL_FIELDS = String.join("\n",
            "2026-11-30 10:00:01\u0000alice smith\u0000LOGIN\u0000Head office, floor 2",
            "2026-11-30 10:05:12\u0000bob jones\u0000PAY RUN\u0000Batch #42 (approved)",
            "2026-11-30 10:07:40\u0000carol white\u0000LOGOUT\u0000Head office, floor 2",
            "2026-11-30 10:09:03\u0000dan brown\u0000EXPORT\u0000Ledger: Q4 draft") + "\n";

    private final SampleStreamTexts streamTexts = Mockito.mock(SampleStreamTexts.class);
    private final BuildWorld builds = new BuildWorld();
    private final BuildMemory memory = new BuildMemory();
    private final ProfileSampleTool tool = new ProfileSampleTool(new SampleProfiling.Profiled(), streamTexts, memory,
            builds::records);

    @Test
    void theToolRefusesPathsWithTheInstructionToPassTheText() {
        final Map<String, Object> samples = Map.of("fortios", PATHS);

        final ToolResult result = call(Map.of("samples", samples));

        assertThat(result.isError()).isTrue();
        assertThat(result.text()).contains("read the file and pass its text");
    }

    @Test
    void samplesCutUpByTheToolCallAreExplained() {
        // Gemma 4 on vLLM, onboarding a CSV: the file's text cut at ':' and ',' into an object, inside a list.
        final Map<String, Object> broken = new LinkedHashMap<>();
        broken.put("\"sample_firewall_logs_20.csv\"", "\"timestamp");
        broken.put("device,event_type,severity,src_ip\\n2026-10-01T09", "00:12+10:00");
        broken.put("FW-EDGE-01,TRAFFIC,INFO,192.0.2.10\\n2026-10-01T09", "01:05+10:00");

        final ToolResult result = call(Map.of("samples", List.of(broken)));

        assertThat(result.isError()).isTrue();
        assertThat(result.text()).contains("samples arrived broken").contains("list of strings");
    }

    @Test
    void theToolReadsTheSampleFromItsStreamsInsteadOfItsText() {
        // The text goes through the model once, to upload_sample; the tools after it take stream_ids.
        final String csv = "time,user,action\n2026-10-01T10:00:00Z,alice,login\n2026-10-01T10:05:00Z,bob,logout\n";
        Mockito.when(streamTexts.read(List.of(7L))).thenReturn(new SampleStreamTexts.Texts(Map.of("stream 7", csv),
                List.of("stream 7 is read up to its first 80 characters (the most a sample is read to)")));

        final Map<String, Object> result = json(call(Map.of("stream_ids", List.of(7))));

        assertThat(String.valueOf(result.get("format"))).startsWith("delimited");
        assertThat(result.get("read")).isEqualTo(List.of("stream 7 is read up to its first 80 characters (the most "
                                                         + "a sample is read to)"));
        // Read from the stream: no note on how much text was sent.
        assertThat(result).doesNotContainKey("sample_note");
    }

    @Test
    void oneSampleOrSeveralAreProfiled() {
        assertThat(json(call(Map.of("sample", FORTIOS))).get("format")).isEqualTo("key=value");
        final Map<String, Object> several = json(call(Map.of("samples", List.of(FORTIOS, FORTIOS))));
        assertThat(((Map<?, ?>) several.get("files")).keySet()).isEqualTo(Set.of("sample 1", "sample 2"));
        // A sample given on its own as well joins the samples.
        final Map<String, Object> both = json(call(Map.of("sample", FORTIOS, "samples", Map.of("fw.log", FORTIOS))));
        assertThat(((Map<?, ?>) both.get("files")).keySet()).isEqualTo(Set.of("fw.log", "sample"));
    }

    @Test
    void moreSampleTextThanProfilingNeedsIsNotedForNextTime() {
        final Map<String, Object> result = json(call(Map.of("sample", FORTIOS.repeat(120))));

        assertThat(String.valueOf(result.get("sample_note"))).startsWith("More sample text than profiling needs: "
                                                                        + "sample (");
    }

    @Test
    void noSampleIsRefusedSayingWhatToGive() {
        assertThat(call(Map.of()).text())
                .isEqualTo("Give sample (the file's text), samples (several files' texts), or stream_ids");
    }

    @Test
    void xmlFragmentsComeWithTheirWrapper() {
        final String fragments = "<Event><System><EventID>4624</EventID></System></Event>\n"
                                 + "<Event><System><EventID>4625</EventID></System></Event>\n";

        final Map<String, Object> result = json(call(Map.of("sample", fragments)));

        assertThat(result.get("format")).isEqualTo("xml fragments");
        assertThat(((Map<?, ?>) result.get("text_converter")).get("code"))
                .isEqualTo(SampleProfiler.XML_FRAGMENT_WRAPPER);
    }

    @Test
    void sampleStreamsAreReadOnlyByAUserWhoMayViewData() {
        final DocumentAccess documentAccess = Mockito.mock(DocumentAccess.class);
        final SampleStreamTexts texts = new SampleStreamTexts(Mockito.mock(StreamReader.class), documentAccess,
                AiConfig::new);

        assertThatThrownBy(() -> texts.read(List.of(7L))).isInstanceOf(ToolRefusal.class)
                .hasMessage(SampleStreamTexts.NO_VIEW_DATA);
    }

    @Test
    void aStreamFromBeforeItsFeedWasMadeIsRead() {
        // Seen in testing: a feed deleted and made again; its streams from before, shown in its Data tab, were
        // refused as an earlier feed's. Stroom files streams by feed name, so they are the feed's own.
        final DocumentAccess documentAccess = Mockito.mock(DocumentAccess.class);
        Mockito.when(documentAccess.canViewData()).thenReturn(true);
        final StreamReader streamReader = Mockito.mock(StreamReader.class);
        Mockito.when(streamReader.meta(7L)).thenReturn(Meta.builder().id(7L).feedName("ACME").typeName("Raw Events")
                .createMs(1_000L).build());
        Mockito.when(streamReader.partCount(7L)).thenReturn(1);
        SampledParts.stub(streamReader, 7L, part -> "a=1\n");
        Mockito.when(streamReader.charsetReport(7L)).thenReturn(null);
        final SampleStreamTexts texts = new SampleStreamTexts(streamReader, documentAccess, AiConfig::new);

        assertThat(texts.read(List.of(7L)).texts()).containsEntry("stream 7", "a=1\n");
    }

    @Test
    void everyPartOfASampleStreamIsReadAsItsOwnText() {
        // Seen in testing: a feed's five latest streams uploaded again as one stream of five parts; only the first
        // part was read, so the checks saw almost none of its kinds of event.
        final DocumentAccess documentAccess = Mockito.mock(DocumentAccess.class);
        Mockito.when(documentAccess.canViewData()).thenReturn(true);
        final StreamReader streamReader = Mockito.mock(StreamReader.class);
        Mockito.when(streamReader.meta(7L)).thenReturn(Meta.builder().id(7L).feedName("ACME").typeName("Raw Events")
                .createMs(1_000L).build());
        Mockito.when(streamReader.partCount(7L)).thenReturn(3);
        SampledParts.stub(streamReader, 7L, part -> "part=" + part + "\n");
        Mockito.when(streamReader.charsetReport(7L)).thenReturn(null);
        final SampleStreamTexts texts = new SampleStreamTexts(streamReader, documentAccess, AiConfig::new);

        assertThat(texts.read(List.of(7L)).texts()).containsExactly(
                Map.entry("stream 7 part 0", "part=0\n"),
                Map.entry("stream 7 part 1", "part=1\n"),
                Map.entry("stream 7 part 2", "part=2\n"));
    }

    @Test
    void aLongValueInAnEventTooLongToSampleIsStillReported() {
        // Seen in user testing: OpenWebUI events too long to sample, left out; the JSONParser would still cut their
        // message, which the profile says.
        final DocumentAccess documentAccess = Mockito.mock(DocumentAccess.class);
        Mockito.when(documentAccess.canViewData()).thenReturn(true);
        final StreamReader streamReader = Mockito.mock(StreamReader.class);
        Mockito.when(streamReader.meta(7L)).thenReturn(Meta.builder().id(7L).feedName("ACME").typeName("Raw Events")
                .createMs(1_000L).build());
        Mockito.when(streamReader.partCount(7L)).thenReturn(1);
        SampledParts.stub(streamReader, 7L, part -> "[{\"a\":\"short\"},{\"message\":\"" + "m".repeat(150_000)
                                                    + "\"},{\"a\":\"also short\"}]");
        Mockito.when(streamReader.charsetReport(7L)).thenReturn(null);
        final ProfileSampleTool withStreams = new ProfileSampleTool(new SampleProfiling.Profiled(),
                new SampleStreamTexts(streamReader, documentAccess, AiConfig::new), memory, builds::records);

        final Map<String, Object> result = BuildToolCalls.json(ShownFirst.execute(withStreams, BuildToolCalls.call(
                ProfileSampleTool.NAME, "{\"stream_ids\": [7]}"), BuildToolCalls.context()).text());

        assertThat(result).containsEntry("format", SampleProfiler.JSON_ARRAY).containsEntry("records", 2);
        assertThat(String.valueOf(result.get(JsonStringValues.LONG_STRINGS))).contains("message")
                .contains("150000").contains("an event left out of the sample (stream 7)");
        assertThat(String.valueOf(result.get("read"))).contains("1 event over 100,000 characters left out");
    }

    @Test
    void withinTheSessionsBuildTheFirstSentinelChosenIsRecordedAndReadAfter() {
        // Stream 7's values hold NUL's own picture: its NULs read as ␁, recorded for the feed. Stream 8's don't,
        // and alone would read as ␀: in the build, ␁, as the pipeline's one reader writes it for both.
        memory.remember(BuildToolCalls.context().session(), BUILD);
        stream(7L, NUL_FIELDS.replace("floor 2", "floor ␀ 2"));
        stream(8L, NUL_FIELDS);

        final Map<String, Object> first = json(call(Map.of("stream_ids", List.of(7))));
        final Map<String, Object> later = json(call(Map.of("stream_ids", List.of(8))));

        assertThat(replacements(first)).containsExactly("\\u2401");
        assertThat(replacements(later)).containsExactly("\\u2401");
        assertThat(later).containsEntry("delimiter", "␁").doesNotContainKey("sentinel_warnings");
        assertThat(builds.records().separatorSentinels(BUILD)).containsExactly(Map.entry(0x00, 0x2401));
        assertThat(String.valueOf(builds.records().load(BUILD).get(BuildRecords.SEPARATOR_SENTINELS)))
                .contains("ACME-ERP");
    }

    @Test
    @SuppressWarnings("unchecked")
    void aLaterStreamHoldingTheRecordedSentinelIsWarnedOfNotSwitched() {
        // A new sentinel would need the reader and the Data Splitter changed together: the user is asked.
        memory.remember(BuildToolCalls.context().session(), BUILD);
        stream(8L, NUL_FIELDS);
        stream(7L, NUL_FIELDS.replace("floor 2", "floor ␀ 2"));

        json(call(Map.of("stream_ids", List.of(8))));
        final Map<String, Object> later = json(call(Map.of("stream_ids", List.of(7))));

        assertThat(replacements(later)).containsExactly("\\u2400");
        assertThat((List<String>) later.get("sentinel_warnings")).singleElement().satisfies(warning ->
                assertThat(warning).startsWith("stream 7: its values hold ␀ (U+2400)").contains("ask the user"));
        assertThat(builds.records().separatorSentinels(BUILD)).containsExactly(Map.entry(0x00, 0x2400));
    }

    @Test
    void withoutABuildEachSampleChoosesItsOwnAndNothingIsRecorded() {
        stream(7L, NUL_FIELDS.replace("floor 2", "floor ␀ 2"));
        stream(8L, NUL_FIELDS);

        final Map<String, Object> first = json(call(Map.of("stream_ids", List.of(7))));
        final Map<String, Object> later = json(call(Map.of("stream_ids", List.of(8))));

        assertThat(replacements(first)).containsExactly("\\u2401");
        assertThat(replacements(later)).containsExactly("\\u2400");
        assertThat(builds.guard().folderContents(BUILD, true)).isEmpty();
    }

    @Test
    void twoSeparatorsOfOneFeedAreEachRecorded() {
        memory.remember(BuildToolCalls.context().session(), BUILD);
        stream(7L, String.join("\n",
                "2026-11-30 10:00:01\u0000alice smith\u0000LOGIN\u001fHead office\u001ffloor 2\u001fok",
                "2026-11-30 10:05:12\u0000bob jones\u0000PAY RUN\u001fBatch #42\u001fapproved\u001fok",
                "2026-11-30 10:07:40\u0000carol white\u0000LOGOUT\u001fHead office\u001ffloor 2\u001fok",
                "2026-11-30 10:09:03\u0000dan brown\u0000EXPORT\u001fLedger: Q4\u001fdraft\u001fno") + "\n");

        json(call(Map.of("stream_ids", List.of(7))));

        assertThat(builds.records().separatorSentinels(BUILD)).containsExactlyInAnyOrderEntriesOf(Map.of(
                0x00, 0x2400, 0x1f, 0x241F));
    }

    @Test
    void itOnlyReadsAndIsTheOnboardingStart() {
        assertThat(tool.isReadOnly()).isTrue();
        assertThat(tool.confirmsItself()).isFalse();
        assertThat(tool.usesRunSlot()).isFalse();
        assertThat(tool.category()).isEqualTo(AiToolCategory.PROCESSING);
        assertThat(tool.definition().description().toString()).startsWith("Onboarding start: Profile raw data");
    }

    private void stream(final long id, final String text) {
        Mockito.when(streamTexts.read(List.of(id))).thenReturn(new SampleStreamTexts.Texts(
                Map.of("stream " + id, text), List.of(), List.of(), List.of()));
        Mockito.when(streamTexts.feedsOf(List.of(id))).thenReturn(List.of("ACME-ERP"));
    }

    @SuppressWarnings("unchecked")
    private static List<Object> replacements(final Map<String, Object> profile) {
        return ((List<Map<String, Object>>) profile.get("readers")).stream()
                .map(reader -> reader.get("replacement"))
                .toList();
    }

    private ToolResult call(final Map<String, Object> arguments) {
        return ShownFirst.execute(tool, BuildToolCalls.call(ProfileSampleTool.NAME,
                JsonUtil.writeValueAsString(arguments,
                false)), BuildToolCalls.context());
    }

    private static Map<String, Object> json(final ToolResult result) {
        assertThat(result.isError()).as(result.text()).isFalse();
        return BuildToolCalls.json(result.text());
    }
}
