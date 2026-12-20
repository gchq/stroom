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

import stroom.ai.impl.AiAuditLog;
import stroom.ai.impl.AiConfig;
import stroom.ai.impl.AiSamplingConfig;
import stroom.ai.impl.tools.ToolCall;
import stroom.ai.impl.tools.ToolCaller;
import stroom.ai.impl.tools.ToolName;
import stroom.ai.impl.tools.ToolResult;
import stroom.ai.impl.tools.ToolSession;
import stroom.ai.impl.tools.sample.FeedSampling;
import stroom.ai.impl.tools.sample.PartSampler;
import stroom.ai.impl.tools.sample.SourceTypeRows;
import stroom.ai.impl.tools.sample.SourceTypeScope;
import stroom.ai.impl.tools.sample.SurveyDoc;
import stroom.ai.impl.tools.streams.StreamReader;
import stroom.docref.DocRef;
import stroom.feed.shared.FeedDoc;
import stroom.meta.shared.Meta;
import stroom.meta.shared.Status;
import stroom.security.api.SecurityContext;
import stroom.util.json.JsonUtil;
import stroom.util.shared.ResultPage;

import org.junit.jupiter.api.Test;
import org.mockito.Mockito;

import java.io.StringReader;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.stream.Collectors;
import java.util.stream.IntStream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;

/// survey_feed on a feed whose parts are of different envelope formats: a source writing JSON arrays and another
/// writing delimited lines with a header (an SAP-like audit export) into one feed, each part a source's (a format per
/// source type). One format for the whole feed would skip every part of another ("reads as delimited, not json array;
/// skipped"), so one source type would never be seen.
class TestSurveyFeedToolEnvelopes {

    private static final String FEED = "MIXED-AUDIT";
    private static final String BUILD = "mixed-v1";
    private static final String FIELD = "sourcetype | LogType";

    private final BuildWorld world = new BuildWorld();
    private final StreamReader streamReader = Mockito.mock(StreamReader.class);
    private final FeedNames feedNames = Mockito.mock(FeedNames.class);
    private final AiAuditLog auditLog = Mockito.mock(AiAuditLog.class);
    private final BuildPlan plan = Mockito.mock(BuildPlan.class);
    private final SourceTypeRegistries registries = Mockito.mock(SourceTypeRegistries.class);

    TestSurveyFeedToolEnvelopes() {
        Mockito.when(plan.withNext(any(), any(), any())).thenAnswer(invocation -> invocation.getArgument(2));
        Mockito.when(world.documentAccess.canViewData()).thenReturn(true);
        Mockito.when(feedNames.resolve(anyString(), anyString(), any(), any()))
                .thenAnswer(invocation -> invocation.getArgument(0));
        Mockito.when(streamReader.find(any(), anyInt(), anyBoolean())).thenReturn(ResultPage.empty());
        Mockito.when(registries.registry(any(), anyString())).thenReturn(Optional.empty());
        final DocRef feed = world.inBuild(BUILD, FeedDoc.TYPE, FEED, "feed-1");
        Mockito.when(feedNames.feedsNamed(FEED)).thenReturn(List.of(feed));
    }

    @Test
    void aStreamWhosePartsAlternateJsonArraysAndDelimitedLinesIsReadInEachPartsOwnFormat() {
        partsOf(9L, List.of(jsonArray(0, 12), delimited(0, 15), jsonArray(12, 12), delimited(15, 15)));

        final Map<String, Object> result = json(call("{\"stream_ids\": [9]}", 1));

        assertThat(String.valueOf(result.get("per_stream"))).doesNotContain("skipped");
        assertThat(result.get("records_read")).isEqualTo(54);
        // The JSON source's kinds and the delimited source's, each signed in its own format.
        assertThat(String.valueOf(result.get("kinds"))).contains("action=logout").contains("Event=AU5");
        assertThat(result.get("formats")).isEqualTo(Map.of("json array", 24, "delimited", 30));
    }

    @Test
    void aFeedOfJsonArrayStreamsAndDelimitedStreamsReadsThemAll() {
        partsOf(1L, List.of(delimited(0, 15)));
        partsOf(2L, List.of(jsonArray(0, 12)));
        partsOf(3L, List.of(delimited(15, 15)));
        partsOf(4L, List.of(jsonArray(12, 12)));

        final Map<String, Object> oneWorker = json(call("{\"stream_ids\": [1, 2, 3, 4]}", 1));
        final Map<String, Object> fourWorkers = json(call("{\"stream_ids\": [1, 2, 3, 4]}", 4));

        assertThat(oneWorker.get("records_read")).isEqualTo(54);
        assertThat(oneWorker.get("format")).isEqualTo("delimited");
        assertThat(String.valueOf(oneWorker.get("kinds"))).contains("action=logout").contains("Event=AU5");
        assertThat(fourWorkers).isEqualTo(oneWorker);
    }

    @Test
    @SuppressWarnings("unchecked")
    void eachSourceTypeIsReadAndKeptWithItsOwnFormat() {
        partsOf(9L, List.of(jsonArray(0, 12), delimited(0, 15)));

        final Map<String, Object> result = json(call("{\"stream_ids\": [9], \"build\": \"" + BUILD + "\", "
                                                     + "\"source_type_field\": \"" + FIELD + "\"}", 1));

        final Map<String, Object> sources = (Map<String, Object>) result.get("source_types");
        assertThat((Map<String, Object>) sources.get("records_read_by_value")).containsEntry("app:json", 12)
                .containsEntry("sap:audit", 15);
        assertThat((Map<String, Object>) sources.get("formats_by_value")).containsEntry("app:json", "json array")
                .containsEntry("sap:audit", "delimited");
        // Kept in the survey: a format per source type, from its records' envelopes.
        final Map<String, Object> kept = (Map<String, Object>) surveyState().get("source_types");
        final Map<String, Object> values = (Map<String, Object>) kept.get("values");
        assertThat((Map<String, Object>) ((Map<String, Object>) values.get("app:json")).get("envelopes"))
                .containsOnlyKeys("json array");
        assertThat((Map<String, Object>) ((Map<String, Object>) values.get("sap:audit")).get("envelopes"))
                .containsOnlyKeys("delimited");
    }

    @Test
    @SuppressWarnings("unchecked")
    void aGroupsBuildReadsItsOwnPartsInItsFormatAndCountsTheOthersUnderTheirSourceTypes() {
        // The delimited source type's build: its first part read is the other source's, yet the survey's format is
        // its group's.
        partsOf(9L, List.of(jsonArray(0, 12), delimited(0, 15), jsonArray(12, 12), delimited(15, 15)));
        json(call("{\"stream_ids\": [9], \"build\": \"" + BUILD + "\", \"source_type_field\": \"" + FIELD + "\"}",
                1));
        scope(List.of("sap:audit"));
        partsOf(10L, List.of(jsonArray(0, 12), delimited(0, 15)));

        final Map<String, Object> scoped = json(call("{\"stream_ids\": [10], \"build\": \"" + BUILD + "\"}", 1));

        assertThat(String.valueOf(scoped.get("per_stream"))).doesNotContain("skipped");
        assertThat(scoped).containsEntry("records_read", 15).containsEntry("format", "delimited");
        assertThat(String.valueOf(scoped.get("kinds"))).contains("Event=AU").doesNotContain("action=");
        assertThat((Map<String, Object>) scoped.get("scope")).containsEntry("records_passed_over", 12);
        assertThat(surveyState().get("format")).isEqualTo("delimited");
    }

    @Test
    void aJsonArrayCutByTheReadIsReadOnceAsItsWholeEventsNotItsHeadFirst() {
        // Otherwise a large array (e.g. a 3 MB Splunk HEC array) is read to its cut, then read again as its whole
        // events.
        final String array = jsonArray(0, 400);
        for (long id = 1; id <= 8; id++) {
            partsOf(id, List.of(array));
        }
        Mockito.when(streamReader.readHead(anyLong(), anyInt(), anyInt())).thenAnswer(invocation -> {
            final int max = invocation.getArgument(2);
            return array.length() <= max
                    ? new StreamReader.RawHead(array, false, 1)
                    : new StreamReader.RawHead(array.substring(0, max), true, 1);
        });
        Mockito.when(streamReader.samplePart(anyLong(), anyInt(), any())).thenAnswer(invocation ->
                PartSampler.sample(() -> new StringReader(array), invocation.getArgument(2), () -> false));

        final Map<String, Object> result = json(call("{\"stream_ids\": [1, 2, 3, 4, 5, 6, 7, 8], "
                                                     + "\"max_chars_per_stream\": 5000}", 4));

        assertThat(result.get("format")).isEqualTo("json array");
        assertThat(String.valueOf(result.get("per_stream"))).doesNotContain("error");
        // The first stream's head is read (it tells the rest are arrays); the last's never: only its start, then
        // its whole events.
        Mockito.verify(streamReader).readHead(eq(1L), eq(0), eq(5000));
        Mockito.verify(streamReader, Mockito.never()).readHead(eq(8L), eq(0), eq(5000));
        Mockito.verify(streamReader).samplePart(eq(8L), eq(0), any());
    }

    // A stream of these parts.
    private void partsOf(final long id, final List<String> parts) {
        final Meta meta = Meta.builder().id(id).feedName(FEED).typeName("Raw Events").status(Status.UNLOCKED)
                .createMs(1_764_000_000_000L + id).build();
        Mockito.when(streamReader.meta(id)).thenReturn(meta);
        Mockito.when(streamReader.partCount(id)).thenReturn(parts.size());
        for (int part = 0; part < parts.size(); part++) {
            Mockito.when(streamReader.readHead(eq(id), eq(part), anyInt()))
                    .thenReturn(new StreamReader.RawHead(parts.get(part), false, parts.size()));
        }
    }

    // A JSON array of an application's logins and logouts.
    private static String jsonArray(final int from, final int count) {
        return IntStream.range(from, from + count)
                .mapToObj(i -> ("{\"time\": \"2026-12-01T10:%02d:00Z\", \"sourcetype\": \"app:json\", "
                                + "\"action\": \"%s\", ").formatted(i % 60, i % 2 == 0
                                               ? "login"
                                               : "logout")
                               + "\"user\": \"u" + i + "\"}")
                .collect(Collectors.joining(",\n", "[\n", "\n]\n"));
    }

    // Delimited lines with a header, as an SAP-like security audit export writes them, its kinds in Event.
    private static String delimited(final int from, final int count) {
        return IntStream.range(from, from + count)
                .mapToObj(i -> "sap:audit;20261201;10%02d00;100;USER%d;SU01;AU%d".formatted(i % 60, i, i % 8))
                .collect(Collectors.joining("\n", "LogType;Date;Time;Client;User;TCode;Event\n", "\n"));
    }

    @SuppressWarnings("unchecked")
    private void scope(final List<String> names) {
        final SurveyDocuments docs = new SurveyDocuments(world.guard(), world.documentAccess,
                new DocumentWrites(world.documentAccess));
        final FeedSampling.SurveyRecord record = docs.load(BUILD, FEED).orElseThrow();
        final Map<String, Object> state = SurveyDoc.readState(record.text());
        final Map<String, Object> sources = new LinkedHashMap<>((Map<String, Object>) state.get("source_types"));
        sources.put("scope", Map.of("build", BUILD, "source_types", names, "rows", SourceTypeScope.kept(
                List.of("app:json", "sap:audit").stream()
                        .map(name -> new SourceTypeRows.Row(name, SourceTypeRows.VALUE, name))
                        .toList())));
        state.put("source_types", sources);
        docs.write(new ToolSession(ToolSession.Kind.MCP, "mcp-session-1",
                new ToolCaller(ToolCaller.Kind.EXTERNAL_CLIENT, "A test client")), record, SurveyDoc.render(state));
    }

    private Map<String, Object> surveyState() {
        return SurveyDoc.readState(new SurveyDocuments(world.guard(), world.documentAccess,
                new DocumentWrites(world.documentAccess)).load(BUILD, FEED).orElseThrow().text());
    }

    private ToolResult call(final String arguments, final int workers) {
        final AiConfig config = Mockito.mock(AiConfig.class);
        Mockito.when(config.getSampling()).thenReturn(new AiSamplingConfig(null, null, workers));
        final SurveyFeedTool tool = new SurveyFeedTool(streamReader, feedNames, world.guard(),
                new SurveyDocuments(world.guard(), world.documentAccess, new DocumentWrites(world.documentAccess)),
                new Consent(() -> auditLog), new FewerStreams(Mockito.mock(SecurityContext.class)),
                world.documentAccess, auditLog, registries, world::records, () -> plan, () -> config,
                Mockito.mock(SecurityContext.class));
        final ToolCall call = BuildToolCalls.call(ToolName.SURVEY_FEED.id(), arguments);
        return ShownFirst.execute(tool, call, BuildToolCalls.context());
    }

    private static Map<String, Object> json(final ToolResult result) {
        assertThat(result.isError()).as(result.text()).isFalse();
        return new LinkedHashMap<>(JsonUtil.readValue(result.text(), Map.class));
    }
}
