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
import stroom.ai.impl.tools.NulDelimitedFixtures;
import stroom.ai.impl.tools.ToolCall;
import stroom.ai.impl.tools.ToolResult;
import stroom.ai.impl.tools.sample.PartSampler;
import stroom.ai.impl.tools.streams.StreamReader;
import stroom.meta.shared.Meta;
import stroom.meta.shared.Status;
import stroom.security.api.SecurityContext;
import stroom.util.json.JsonUtil;
import stroom.util.shared.ResultPage;

import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.mockito.Mockito;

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
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;

/// survey_feed on a stream of more parts than a call reads. Seen in user testing: an OpenWebUI audit stream of 787
/// parts was surveyed through its first 20 only, and the survey said it "read only the start of stream N, too big to
/// read whole in one go, and can't read further into it": the kinds of event only in its later parts could never be
/// seen.
class TestSurveyFeedToolParts {

    private static final long STREAM = 9L;
    private static final int PARTS = 40;
    // From this part on, each part holds a kind of event of its own.
    private static final int LATE_FROM = 25;

    private final BuildWorld world = new BuildWorld();
    private final StreamReader streamReader = Mockito.mock(StreamReader.class);
    private final FeedNames feedNames = Mockito.mock(FeedNames.class);
    private final SecurityContext securityContext = Mockito.mock(SecurityContext.class);
    private final AiAuditLog auditLog = Mockito.mock(AiAuditLog.class);
    private final Consent consent = new Consent(() -> auditLog);
    // The plan's next step isn't what these tests are about: the result as the survey gave it.
    private final BuildPlan plan = Mockito.mock(BuildPlan.class);
    private final SourceTypeRegistries registries = Mockito.mock(SourceTypeRegistries.class);
    private final SurveyFeedTool tool = new SurveyFeedTool(streamReader, feedNames, world.guard(),
            new SurveyDocuments(world.guard(), world.documentAccess, new DocumentWrites(world.documentAccess)), consent,
            new FewerStreams(securityContext),
            world.documentAccess, auditLog, registries, world::records, () -> plan,
            AiConfig::new, Mockito.mock(SecurityContext.class));

    TestSurveyFeedToolParts() {
        Mockito.when(plan.withNext(any(), any(), any())).thenAnswer(invocation -> invocation.getArgument(2));
        Mockito.when(world.documentAccess.canViewData()).thenReturn(true);
        Mockito.when(feedNames.resolve(anyString(), anyString(), any(), any()))
                .thenAnswer(invocation -> invocation.getArgument(0));
        Mockito.when(streamReader.find(any(), anyInt(), anyBoolean())).thenReturn(ResultPage.empty());
        // Nothing is beside any feed.
        Mockito.when(registries.registry(any(), anyString())).thenReturn(Optional.empty());
        final Meta meta = Meta.builder().id(STREAM).feedName("OPENWEBUI-AUDIT").typeName("Raw Events")
                .status(Status.UNLOCKED).createMs(1_763_000_000_000L).build();
        Mockito.when(streamReader.meta(STREAM)).thenReturn(meta);
        Mockito.when(streamReader.partCount(STREAM)).thenReturn(PARTS);
        Mockito.when(streamReader.readHead(eq(STREAM), anyInt(), anyInt())).thenAnswer(invocation ->
                new StreamReader.RawHead(events(invocation.getArgument(1)), false, PARTS));
    }

    @Test
    void theKindsOfEventOnlyInPartsPastTheFirstTwentyAreSeen() {
        final Map<String, Object> result = json(call("{\"stream_ids\": [9]}"));

        final ArgumentCaptor<Integer> parts = ArgumentCaptor.forClass(Integer.class);
        Mockito.verify(streamReader, Mockito.atLeastOnce()).readHead(eq(STREAM), parts.capture(), anyInt());
        assertThat(parts.getAllValues()).as("the parts read, some from part %s on", LATE_FROM)
                .anyMatch(part -> part >= LATE_FROM);
        assertThat(String.valueOf(result.get("kinds"))).as("the kinds of event seen").contains("late");
    }

    @Test
    void aStreamOfMorePartsThanACallReadsNamesThePartsRead() {
        final Map<String, Object> result = json(call("{\"stream_ids\": [9]}"));

        assertThat(String.valueOf(result.get("coverage"))).doesNotContain("can't read further into it")
                .contains("Stream 9: 160 records from parts 0, 2, 4, 6, 8, 10, …, 30, 32, 34, 36 and 39")
                .contains("it has 40 parts, more than a call reads (20), so 20 were read, spread through it from "
                          + "its first to its last");
        assertThat((List<?>) result.get("per_stream")).anySatisfy(entry -> assertThat(((Map<?, ?>) entry)
                .get(SurveyFeedTool.PARTS_READ)).isEqualTo(PartSampler.spread(PARTS, 20)));
    }

    @Test
    void everyChosenPartOfATwentyPartStreamIsReadToItsOwnDepth() {
        // The survey's budget is each part's own (decided 2026-11-08: different parts can carry different
        // sources): a small max_chars_per_stream reads each part to it, never sharing it across the parts.
        Mockito.when(streamReader.partCount(STREAM)).thenReturn(20);
        Mockito.when(streamReader.readHead(eq(STREAM), anyInt(), anyInt())).thenAnswer(invocation ->
                new StreamReader.RawHead(events(invocation.getArgument(1)), true, 20));

        final Map<String, Object> result = json(call("{\"stream_ids\": [9], \"max_chars_per_stream\": 1000}"));

        final ArgumentCaptor<Integer> parts = ArgumentCaptor.forClass(Integer.class);
        final ArgumentCaptor<Integer> chars = ArgumentCaptor.forClass(Integer.class);
        Mockito.verify(streamReader, Mockito.atLeastOnce()).readHead(eq(STREAM), parts.capture(), chars.capture());
        assertThat(parts.getAllValues()).containsAll(IntStream.range(0, 20).boxed().toList());
        assertThat(chars.getAllValues()).containsOnly(1000);
        assertThat(String.valueOf(result.get("per_stream"))).contains("parts_read=" + IntStream.range(0, 20)
                .boxed().toList());
    }

    @Test
    void aSurveyOfTwoLinePartsFollowedByOneLinePartsReadsEveryPart() {
        // Seen in eval case 142 (2026-12-03): a first part of two lines, each with " - " as often, read as
        // delimited; every later part of one line read as unknown text, "not delimited; skipped", so the rarer kinds
        // of event in them were never seen. The survey's format is decided over its lines together.
        final List<String> parts = List.of(
                netScaler("SSLVPN LOGIN", "Context a@192.0.2.1 - User a - Client_ip 192.0.2.1 - Nat_ip 10.0.0.1")
                + netScaler("SSLVPN LOGIN", "Context b@192.0.2.2 - User b - Client_ip 192.0.2.2 - Nat_ip 10.0.0.2"),
                netScaler("SSLVPN TCPCONNSTAT", "Context c@192.0.2.3 - Source 10.0.0.3:5000 - Destination "
                                                + "10.0.0.9:443 - Start_time 1 - End_time 2 - Total_bytes_send 9"),
                netScaler("SSLVPN UDPFLOWSTAT", "Context d@192.0.2.4 - Source 10.0.0.4:5000 - Access Denied"),
                netScaler("AAA LOGIN_FAILED", "User e - Client_ip 192.0.2.5 - Failure_reason \"No such user\""),
                netScaler("SSLVPN LOGOUT", "Context f@192.0.2.6 - User f - Duration 00:01:00 - Total_bytes_recv 7 "
                                           + "- LogoutMethod \"Explicit\""),
                netScaler("SSLVPN LOGIN", "Context g@192.0.2.7 - User g - Client_ip 192.0.2.7 - Nat_ip 10.0.0.7"));
        Mockito.when(streamReader.partCount(STREAM)).thenReturn(parts.size());
        Mockito.when(streamReader.readHead(eq(STREAM), anyInt(), anyInt())).thenAnswer(invocation ->
                new StreamReader.RawHead(parts.get(invocation.getArgument(1)), false, parts.size()));

        final Map<String, Object> result = json(call("{\"stream_ids\": [9]}"));

        assertThat(String.valueOf(result.get("per_stream"))).doesNotContain("skipped");
        assertThat(result.get("records_read")).isEqualTo(7);
        assertThat(result.get("format")).isEqualTo("unknown text");
        assertThat(String.valueOf(result.get("kinds"))).contains("LOGIN_FAILED").contains("UDPFLOWSTAT")
                .contains("TCPCONNSTAT").contains("LOGOUT");
    }

    // One NetScaler syslog line (not RFC 3164), its body "Key value" parts separated by " - ".
    private static String netScaler(final String moduleAndEvent, final String body) {
        return "<134> 11/22/2026:07:37:20 GMT ns01 0-PPE-2 : default " + moduleAndEvent + " 58735 0 : " + body
               + "\n";
    }

    // A part's records: key=value logins, one a line; each part from LATE_FROM on of its own kind.
    @Test
    void aStreamWhoseFirstPartHoldsOneRecordIsReadWhole() {
        // 2026-12-04: NUL-separated lines, a stream's first part of one record (or two): the survey counted 800 of
        // 801, the lone line read as a header, and alone its NULs couldn't be told to separate fields.
        final Map<Long, List<Integer>> counts = Map.of(11L, List.of(1, 200, 200, 200, 200), 12L,
                List.of(200, 200, 200, 200, 200), 13L, List.of(2, 200, 200, 200, 200));
        counts.forEach((id, parts) -> {
            Mockito.when(streamReader.meta(id)).thenReturn(Meta.builder().id(id).feedName("ERP-AUDIT")
                    .typeName("Raw Events").status(Status.UNLOCKED).createMs(1_763_000_000_000L + id).build());
            Mockito.when(streamReader.partCount(id)).thenReturn(parts.size());
            Mockito.when(streamReader.readHead(eq(id), anyInt(), anyInt())).thenAnswer(invocation -> {
                final int part = invocation.getArgument(1);
                return new StreamReader.RawHead(NulDelimitedFixtures.part(part, parts.get(part),
                        id != 12L && part == 0), false, parts.size());
            });
        });

        final Map<String, Object> result = json(call("{\"stream_ids\": [11, 12, 13]}"));

        assertThat(((List<?>) result.get("per_stream")).stream()
                .<Object>map(entry -> ((Map<?, ?>) entry).get("records"))
                .toList()).containsExactly(801, 1000, 802);
        assertThat(result.get("records_read")).isEqualTo(2603);
        // Its fields kept apart: no record read with them run together.
        assertThat(String.valueOf(result.get("kinds"))).doesNotContain("20261201000000sapprd");
        // Read first, a stream whose first part holds two records: that part read as its other parts are.
        final Map<String, Object> reversed = json(call("{\"stream_ids\": [13, 12, 11]}"));
        assertThat(reversed.get("records_read")).isEqualTo(2603);
        assertThat(String.valueOf(reversed.get("kinds"))).doesNotContain("20261201000000sapprd")
                .doesNotContain("=terminal WS-9");
    }

    private static String events(final int part) {
        final String kind = part >= LATE_FROM
                ? "late" + part
                : "login";
        return IntStream.range(0, 8)
                .mapToObj(i -> "time=2026-11-18T10:%02d:00Z action=%s user=u%d\n".formatted(i, kind, i))
                .collect(Collectors.joining());
    }

    private ToolResult call(final String arguments) {
        final ToolCall call = BuildToolCalls.call(SurveyFeedTool.NAME, arguments);
        return ShownFirst.execute(tool, call, BuildToolCalls.context());
    }

    private static Map<String, Object> json(final ToolResult result) {
        assertThat(result.isError()).as(result.text()).isFalse();
        return new LinkedHashMap<>(JsonUtil.readValue(result.text(), Map.class));
    }
}
