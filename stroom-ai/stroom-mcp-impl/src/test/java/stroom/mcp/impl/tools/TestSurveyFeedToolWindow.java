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
import stroom.ai.impl.tools.ToolCall;
import stroom.ai.impl.tools.ToolCallContext;
import stroom.ai.impl.tools.ToolResult;
import stroom.ai.impl.tools.sample.SurveyDoc;
import stroom.ai.impl.tools.streams.StreamReader;
import stroom.ai.impl.workspace.ToolDeadline;
import stroom.ai.impl.workspace.ToolTimeoutException;
import stroom.docref.DocRef;
import stroom.feed.shared.FeedDoc;
import stroom.meta.shared.Meta;
import stroom.meta.shared.MetaFields;
import stroom.meta.shared.MetaRow;
import stroom.meta.shared.Status;
import stroom.query.api.ExpressionItem;
import stroom.query.api.ExpressionOperator;
import stroom.query.api.ExpressionOperator.Op;
import stroom.query.api.ExpressionTerm;
import stroom.security.api.SecurityContext;
import stroom.util.json.JsonUtil;
import stroom.util.shared.ResultPage;

import org.assertj.core.api.InstanceOfAssertFactories;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeSet;
import java.util.concurrent.atomic.AtomicBoolean;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;

/// survey_feed over a window of time: every stream created in it read, call by call, and what they cover.
class TestSurveyFeedToolWindow {

    private static final String FEED = "ACME-VPN";
    private static final String BUILD = "acme-v1";
    // Well before now: a window measured from now would hold none of the feed's streams.
    private static final long NEWEST = Instant.parse("2020-03-04T12:00:00Z").toEpochMilli();
    // A call's time limit, for a call whose time runs out as it reads a stream (timeRunsOutReading).
    private static final Duration TIME_LIMIT = Duration.ofSeconds(3);

    private final BuildWorld world = new BuildWorld();
    private final StreamReader streamReader = Mockito.mock(StreamReader.class);
    private final FeedNames feedNames = Mockito.mock(FeedNames.class);
    private final AiAuditLog auditLog = Mockito.mock(AiAuditLog.class);
    private final Consent consent = new Consent(() -> auditLog);
    private final BuildPlan plan = Mockito.mock(BuildPlan.class);
    private final SurveyFeedTool tool = new SurveyFeedTool(streamReader, feedNames, world.guard(),
            new SurveyDocuments(world.guard(), world.documentAccess, new DocumentWrites(world.documentAccess)), consent,
            new FewerStreams(Mockito.mock(SecurityContext.class)), world.documentAccess, auditLog,
            besideFeed(), world::records, () -> plan, AiConfig::new, Mockito.mock(SecurityContext.class));
    private final List<Meta> metas = new ArrayList<>();

    TestSurveyFeedToolWindow() {
        Mockito.when(plan.withNext(any(), any(), any())).thenAnswer(invocation -> invocation.getArgument(2));
        Mockito.when(world.documentAccess.canViewData()).thenReturn(true);
        Mockito.when(feedNames.resolve(anyString(), anyString(), any(), any()))
                .thenAnswer(invocation -> invocation.getArgument(0));
        Mockito.when(streamReader.find(any(), anyInt(), anyBoolean())).thenAnswer(find -> {
            final ExpressionOperator terms = find.getArgument(0);
            final int limit = find.getArgument(1);
            final boolean newestFirst = find.getArgument(2);
            final Comparator<Meta> byTime = Comparator.comparingLong(Meta::getCreateMs);
            return new ResultPage<>(metas.stream()
                    .filter(meta -> matches(terms, meta))
                    .sorted(newestFirst
                            ? byTime.reversed()
                            : byTime)
                    .limit(limit)
                    .map(meta -> new MetaRow(meta, null, Map.of()))
                    .toList());
        });
    }

    @Test
    void theLatestHoursAreTheStreamsBeforeTheNewestNotBeforeNow() {
        // Seen in eval case 142: "the latest 48 hours" measured from now held fewer streams than the user meant.
        // A stream an hour for five hours, the newest well in the past.
        for (int i = 0; i < 5; i++) {
            stream(10 + i, NEWEST - Duration.ofHours(4 - i).toMillis(), logins(2));
        }

        final Map<String, Object> result = json(call("{\"feed\": \"ACME-VPN\", \"latest_hours\": 2}"));

        // Created after 10:00 up to 12:00: the streams of 11:00 and 12:00 (10:00 is two hours before, outside).
        assertThat(result.get("streams_read")).isEqualTo(List.of(13, 14));
        assertThat(result).containsEntry("saturated", true);
        assertThat((String) result.get("coverage")).isEqualTo("covered: every one of the 2 stream(s) created in the "
                                                              + "2 hours to the newest stream "
                                                              + "(2020-03-04T12:00:00.000Z) read");
        assertThat(map(result.get("window"))).containsEntry("streams", 2).containsEntry("left", 0);
        // When they were made, and their records.
        assertThat(map(result.get(StreamCoverage.KEY))).containsEntry("hours_of_day_utc", List.of(11, 12));
    }

    // Each form a window's ends are given in gives the same window under the arguments' names (#5848: from and to
    // renamed to time_from and time_to), and latest_hours is the window too.
    @Test
    void eachFormOfAWindowsEndsGivesTheWindow() {
        // A stream an hour, from 08:00 to 12:00.
        for (int i = 0; i < 5; i++) {
            stream(10 + i, NEWEST - Duration.ofHours(4 - i).toMillis(), logins(2));
        }

        assertThat(window(Map.of(SurveyWindow.TIME_FROM_ARG, "2020-03-04T10:30:00Z", SurveyWindow.TIME_TO_ARG,
                "2020-03-04T12:00:00.000Z"))).containsExactly(List.of(13, 14), "2020-03-04T10:30:00.000Z",
                "2020-03-04T12:00:00.000Z");
        // A time without an offset, or a date, is UTC.
        assertThat(window(Map.of(SurveyWindow.TIME_FROM_ARG, "2020-03-04T10:30:00", SurveyWindow.TIME_TO_ARG,
                "2020-03-04T11:00:00"))).containsExactly(List.of(13), "2020-03-04T10:30:00.000Z",
                "2020-03-04T11:00:00.000Z");
        assertThat(window(Map.of(SurveyWindow.TIME_FROM_ARG, "2020-03-04", SurveyWindow.TIME_TO_ARG, "2020-03-05")))
                .containsExactly(List.of(10, 11, 12, 13, 14), "2020-03-04T00:00:00.000Z", "2020-03-05T00:00:00.000Z");
        assertThat(window(Map.of(SurveyWindow.TIME_FROM_ARG, "2020-03-04T09:30:00Z")))
                .containsExactly(List.of(12, 13, 14), "2020-03-04T09:30:00.000Z", null);
        assertThat(window(Map.of(SurveyWindow.LATEST_HOURS_ARG, 2)))
                .containsExactly(List.of(13, 14), "2020-03-04T10:00:00.000Z", "2020-03-04T12:00:00.000Z");
    }

    @Test
    void theLatestHoursOfAFeedOfOneStreamReadIt() {
        stream(10, NEWEST, logins(3));

        final Map<String, Object> result = json(call("{\"feed\": \"ACME-VPN\", \"latest_hours\": 48}"));

        assertThat(result.get("streams_read")).isEqualTo(List.of(10));
        assertThat(result).containsEntry("saturated", true);
    }

    @Test
    void aWindowHoldingNoStreamsIsRefused() {
        stream(10, NEWEST, logins(3));

        final ToolResult result = call("{\"feed\": \"ACME-VPN\", \"time_from\": \"2019-01-01T00:00:00Z\", "
                                       + "\"time_to\": \"2019-01-02T00:00:00Z\"}");

        assertThat(result.isError()).isTrue();
        assertThat(result.text()).contains("No Raw Events streams of feed 'ACME-VPN' were created in "
                                           + "2019-01-01T00:00:00.000Z to 2019-01-02T00:00:00.000Z");
    }

    @Test
    void aWindowOfAFeedWithNoStreamsIsRefused() {
        final ToolResult result = call("{\"feed\": \"ACME-VPN\", \"latest_hours\": 48}");

        assertThat(result.isError()).isTrue();
        assertThat(result.text()).contains("No Raw Events streams of feed 'ACME-VPN' were created in the latest 48 "
                                           + "hours");
    }

    @Test
    void aWindowEndingBeforeItStartsOrGivenWithOtherPicksIsRefused() {
        stream(10, NEWEST, logins(3));

        assertThat(call("{\"feed\": \"ACME-VPN\", \"time_from\": \"2020-03-04T00:00:00Z\", "
                        + "\"time_to\": \"2020-03-03T00:00:00Z\"}").text()).contains("is after time_to");
        assertThat(call("{\"feed\": \"ACME-VPN\", \"time_from\": \"2020-03-04T00:00:00Z\", "
                        + "\"time_to\": \"2020-03-04T00:00:00Z\"}").text()).contains("is empty");
        assertThat(call("{\"feed\": \"ACME-VPN\", \"latest_hours\": 48, \"max_streams\": 20}").text())
                .contains("reads every stream created in it");
        assertThat(call("{\"feed\": \"ACME-VPN\", \"latest_hours\": 0}").text())
                .contains("latest_hours must be a whole number from 1");
        Mockito.verify(streamReader, Mockito.never()).readHead(Mockito.anyLong(), anyInt(), anyInt());
    }

    @Test
    void moreStreamsThanACallReadsAreConfirmedByTheUserThenReadCallByCall() {
        sampleFeedInABuild();
        for (int i = 0; i < 130; i++) {
            stream(1000 + i, NEWEST - Duration.ofMinutes(10L * (129 - i)).toMillis(), logins(1));
        }
        final String args = "{\"feed\": \"ACME-VPN\", \"build\": \"acme-v1\", \"latest_hours\": 48}";

        // Without a form, the user can't confirm it: nothing is read.
        assertThat(call(args, BuildToolCalls.context()).text()).startsWith("Not done: Survey every one of the 130 "
                                                                          + "streams of feed 'ACME-VPN' created in "
                                                                          + "the 48 hours");
        Mockito.verify(streamReader, Mockito.never()).readHead(Mockito.anyLong(), anyInt(), anyInt());

        // The call's time runs out as it reads the 100th.
        timeRunsOutReading(1099);
        final BuildToolCalls.FormUser user = BuildToolCalls.user(Map.of("value", true));
        final Map<String, Object> first = json(call(args, user.context(TIME_LIMIT)));

        assertThat(user.seen()).singleElement().asString().contains("over as many calls as it takes");
        assertThat((List<?>) first.get("streams_read")).hasSize(100);
        assertThat(first).containsEntry("saturated", false);
        assertThat((String) first.get("coverage")).startsWith("NOT COVERED: 100 of the 130 streams created in");
        assertThat((String) first.get("hint")).contains("again with the same window", "the 30 left");

        // Read on: not asked again, and the rest are read.
        final Map<String, Object> second = json(call(args, BuildToolCalls.context()));

        assertThat((List<?>) second.get("streams_read")).hasSize(30);
        assertThat(second).containsEntry("saturated", true);
        assertThat(map(second.get("window"))).containsEntry("read", 130).containsEntry("left", 0);

        final Map<String, Object> after = json(call(args, BuildToolCalls.context()));

        assertThat(after.get("streams_read")).isEqualTo(List.of());
        assertThat((String) after.get("coverage")).startsWith("covered: every one of the 130 stream(s)");
    }

    // The build's survey keeps the window it read, for create_processor_filter to refuse a feed scope starting
    // before it (decided by the user, 2026-12-03; eval case 142); a later window reaching further back widens it.
    @Test
    void theSurveyKeepsTheWindowItReadAndAnEarlierOneWidensIt() {
        sampleFeedInABuild();
        for (int i = 0; i < 6; i++) {
            stream(10 + i, NEWEST - Duration.ofHours(5 - i).toMillis(), logins(2));
        }

        final Map<String, Object> latest = json(call("{\"feed\": \"ACME-VPN\", \"build\": \"acme-v1\", "
                                                     + "\"latest_hours\": 2}"));

        assertThat(map(surveyState(latest).get(SurveyDoc.WINDOW)))
                .containsEntry("from", "2020-03-04T10:00:00Z")
                .containsEntry("to", "2020-03-04T12:00:00Z");

        final Map<String, Object> earlier = json(call("{\"feed\": \"ACME-VPN\", \"build\": \"acme-v1\", "
                                                      + "\"time_from\": \"2020-03-04T07:00:00Z\", "
                                                      + "\"time_to\": \"2020-03-04T09:30:00Z\"}"));

        assertThat(map(surveyState(earlier).get(SurveyDoc.WINDOW)))
                .containsEntry("from", "2020-03-04T07:00:00Z")
                .containsEntry("to", "2020-03-04T12:00:00Z");
    }

    @Test
    void aStreamOfTheWindowThatCantBeReadIsSaidUnreadableAndNotLeftToReadAgain() {
        // Seen in lane 5b's review: a stream that couldn't be read stayed left, so the window's last call read only
        // it, and ended in "Nothing readable".
        sampleFeedInABuild();
        for (int i = 0; i < 130; i++) {
            stream(1000 + i, NEWEST - Duration.ofMinutes(10L * (129 - i)).toMillis(), logins(1));
        }
        Mockito.when(streamReader.readHead(eq(1005L), anyInt(), anyInt()))
                .thenThrow(new StreamReader.StreamReadException("its volume is gone"));
        final String args = "{\"feed\": \"ACME-VPN\", \"build\": \"acme-v1\", \"latest_hours\": 48}";

        timeRunsOutReading(1099);
        final Map<String, Object> first = json(call(args, BuildToolCalls.user(Map.of("value", true))
                .context(TIME_LIMIT)));

        // Tried, as a spread's are, so not read again; said apart, and not taken as a quiet stream.
        assertThat((List<?>) first.get("streams_read")).hasSize(100);
        assertThat(first.get("unreadable")).isEqualTo(List.of(1005));
        assertThat(map(first.get(StreamCoverage.KEY)).get("said")).asString().startsWith("99 stream(s) read");
        assertThat(map(first.get("window"))).containsEntry("read", 99).containsEntry("unreadable", 1)
                .containsEntry("left", 30);
        assertThat((String) first.get("coverage")).startsWith("NOT COVERED: 99 of the 130 streams created in")
                .endsWith("read, 1 unreadable; 30 left");
        assertThat((String) first.get("hint")).contains("the 30 left");

        final Map<String, Object> second = json(call(args, BuildToolCalls.context()));

        assertThat((List<?>) second.get("streams_read")).hasSize(30);
        assertThat(second).containsEntry("saturated", true);
        assertThat(second.get("unreadable")).isEqualTo(List.of(1005));
        assertThat(map(second.get("window"))).containsEntry("read", 129).containsEntry("left", 0);
        assertThat((String) second.get("coverage")).startsWith("covered: every one of the 130 stream(s)")
                .contains("but the 1 unreadable");

        // Nothing left: the unreadable stream isn't read again, and the window stays covered.
        final Map<String, Object> after = json(call(args, BuildToolCalls.context()));

        assertThat(after.get("streams_read")).isEqualTo(List.of());
        assertThat(after.get("unreadable")).isEqualTo(List.of(1005));
        assertThat((String) after.get("coverage")).startsWith("covered: every one of the 130 stream(s)");
    }

    @Test
    void aCallOfTheWindowWhoseStreamsAllFailToReadSaysSoAndTheNextReadsOn() {
        sampleFeedInABuild();
        for (int i = 0; i < 130; i++) {
            stream(1000 + i, NEWEST - Duration.ofMinutes(10L * (129 - i)).toMillis(), logins(1));
            if (i < 100) {
                Mockito.when(streamReader.readHead(eq(1000L + i), anyInt(), anyInt()))
                        .thenThrow(new StreamReader.StreamReadException("its volume is gone"));
            }
        }
        // The call's time runs out as it tries the 100th, which can't be read either.
        Mockito.when(streamReader.readHead(eq(1099L), anyInt(), anyInt())).thenAnswer(invocation -> {
            waitForTheCallsTimeToRunOut();
            throw new StreamReader.StreamReadException("its volume is gone");
        });
        final String args = "{\"feed\": \"ACME-VPN\", \"build\": \"acme-v1\", \"latest_hours\": 48}";

        // Not refused as nothing readable: the rest of the window is still to read.
        final Map<String, Object> first = json(call(args, BuildToolCalls.user(Map.of("value", true))
                .context(TIME_LIMIT)));

        assertThat((List<?>) first.get("unreadable")).hasSize(100);
        assertThat((String) first.get("coverage")).endsWith("0 of the 130 streams created in the 48 hours to the "
                                                            + "newest stream (2020-03-04T12:00:00.000Z) read, 100 "
                                                            + "unreadable; 30 left");
        assertThat(first).containsEntry("saturated", false);
        assertThat(map(first.get("window"))).containsEntry("read", 0).containsEntry("left", 30);

        final Map<String, Object> second = json(call(args, BuildToolCalls.context()));

        assertThat((List<?>) second.get("streams_read")).hasSize(30);
        assertThat(map(second.get("window"))).containsEntry("left", 0);
    }

    @Test
    void aWindowWhoseStreamsAllFailToReadIsStillRefusedAsNothingReadable() {
        stream(10, NEWEST, logins(1));
        stream(11, NEWEST - 1000, logins(1));
        Mockito.when(streamReader.readHead(Mockito.anyLong(), anyInt(), anyInt()))
                .thenThrow(new StreamReader.StreamReadException("its volume is gone"));

        final ToolResult result = call("{\"feed\": \"ACME-VPN\", \"latest_hours\": 48}");

        assertThat(result.isError()).isTrue();
        assertThat(result.text()).contains("Nothing readable", "its volume is gone");
    }

    @Test
    void aWindowOfSeveralCallsKeepsItsEndsThoughStreamsArriveBetweenCalls() {
        // Seen in the live-data review (2026-12-02): measured from the newest stream at each call, the window slid
        // on as streams arrived; the oldest it hadn't read fell out of it, and it was still said covered.
        sampleFeedInABuild();
        // 150 streams, one every 24 s: the feed's last hour.
        final Set<Long> agreed = new TreeSet<>();
        for (int i = 0; i < 150; i++) {
            stream(1000 + i, NEWEST - Duration.ofSeconds(24L * (149 - i)).toMillis(), logins(1));
            agreed.add(1000L + i);
        }
        final String args = "{\"feed\": \"ACME-VPN\", \"build\": \"acme-v1\", \"latest_hours\": 1}";
        final BuildToolCalls.FormUser user = BuildToolCalls.user(Map.of("value", true));
        timeRunsOutReading(1099);

        final Map<String, Object> first = json(call(args, user.context(TIME_LIMIT)));

        assertThat(user.shown()).singleElement().asString().contains("150 streams");
        final Set<Long> read = new TreeSet<>(ids(first.get("streams_read")));
        assertThat(read).hasSize(100);

        // 120 more streams arrive before the next call.
        for (int j = 0; j < 120; j++) {
            stream(2000 + j, NEWEST + Duration.ofSeconds(24L * (j + 1)).toMillis(), logins(1));
        }
        final Map<String, Object> second = json(call(args, BuildToolCalls.context()));
        read.addAll(ids(second.get("streams_read")));

        // The rest of the 150 agreed to, none of those arriving since, and said over the window's own span.
        assertThat(read).isEqualTo(agreed);
        assertThat(map(second.get("window"))).containsEntry("streams", 150).containsEntry("left", 0)
                .containsEntry(SurveyWindow.TIME_TO_ARG, "2020-03-04T12:00:00.000Z");
        assertThat((String) second.get("coverage")).isEqualTo("covered: every one of the 150 stream(s) created in "
                                                              + "the 1 hours to the newest stream "
                                                              + "(2020-03-04T12:00:00.000Z) read");

        // Read: the window is measured afresh, and its 120 new streams are more than a call reads, so asked again.
        assertThat(call(args, BuildToolCalls.context()).text()).startsWith("Not done: Survey every one of the 150 "
                                                                         + "streams of feed 'ACME-VPN' created in "
                                                                         + "the 1 hours to the newest stream "
                                                                         + "(2020-03-04T12:48:00.000Z)");
    }

    @Test
    void aWindowOpenAtItsEndIsFixedToItsNewestStreamWhenTheUserAgrees() {
        sampleFeedInABuild();
        for (int i = 0; i < 150; i++) {
            stream(1000 + i, NEWEST - Duration.ofSeconds(24L * (149 - i)).toMillis(), logins(1));
        }
        final String args = "{\"feed\": \"ACME-VPN\", \"build\": \"acme-v1\", "
                            + "\"time_from\": \"2020-03-04T10:00:00Z\"}";
        timeRunsOutReading(1099);

        json(call(args, BuildToolCalls.user(Map.of("value", true)).context(TIME_LIMIT)));
        for (int j = 0; j < 30; j++) {
            stream(2000 + j, NEWEST + Duration.ofMinutes(j + 1).toMillis(), logins(1));
        }
        final Map<String, Object> second = json(call(args, BuildToolCalls.context()));

        assertThat(ids(second.get("streams_read"))).hasSize(50).allMatch(id -> id < 2000);
        assertThat(map(second.get("window"))).containsEntry("said", "2020-03-04T10:00:00.000Z to "
                                                                    + "2020-03-04T12:00:00.000Z")
                .containsEntry("streams", 150).containsEntry("left", 0);
    }

    @Test
    void aWindowReadInOneCallIsMeasuredAfreshEachTime() {
        // No go-ahead to keep: a window a call reads is measured from the newest stream at each call.
        sampleFeedInABuild();
        stream(10, NEWEST - Duration.ofHours(3).toMillis(), logins(1));
        stream(11, NEWEST, logins(1));
        final String args = "{\"feed\": \"ACME-VPN\", \"build\": \"acme-v1\", \"latest_hours\": 2}";

        assertThat(json(call(args, BuildToolCalls.context())).get("streams_read")).isEqualTo(List.of(11));
        stream(12, NEWEST + Duration.ofHours(1).toMillis(), logins(1));

        final Map<String, Object> again = json(call(args, BuildToolCalls.context()));

        assertThat(again.get("streams_read")).isEqualTo(List.of(12));
        assertThat(map(again.get("window"))).containsEntry(SurveyWindow.TIME_TO_ARG, "2020-03-04T13:00:00.000Z");
    }

    @Test
    void aStreamStillBeingWrittenInAWindowIsLeftOutAndReadOnceWritten() {
        // Seen in the live-data review (2026-12-02): a stream still being written was found by the window's search,
        // failed to read, and was kept unreadable for good: once written it was never read.
        sampleFeedInABuild();
        for (int i = 0; i < 4; i++) {
            stream(10 + i, NEWEST - Duration.ofMinutes(10L * (4 - i)).toMillis(), logins(2));
        }
        beingWritten(14, NEWEST);
        final String args = "{\"feed\": \"ACME-VPN\", \"build\": \"acme-v1\", \"latest_hours\": 2}";

        final Map<String, Object> first = json(call(args, BuildToolCalls.context()));

        assertThat(first.get("streams_read")).isEqualTo(List.of(10, 11, 12, 13));
        assertThat(first).doesNotContainKey(SurveyDoc.UNREADABLE).containsEntry(SurveyFeedTool.BEING_WRITTEN, 1);
        assertThat(map(first.get("window"))).containsEntry("streams", 4).containsEntry("left", 0)
                .containsEntry(SurveyFeedTool.BEING_WRITTEN, 1);
        assertThat((String) first.get("coverage")).startsWith("covered: every one of the 4 stream(s) created in")
                .endsWith("; 1 stream(s) still being written left out (not read until written: survey again later "
                          + "to read them)");

        written(14, logins(2));
        final Map<String, Object> again = json(call(args, BuildToolCalls.context()));

        assertThat(again.get("streams_read")).isEqualTo(List.of(14));
        assertThat(again).doesNotContainKey(SurveyFeedTool.BEING_WRITTEN);
        assertThat((String) again.get("coverage")).startsWith("covered: every one of the 5 stream(s) created in");
    }

    @Test
    void aWindowWhoseEveryStreamIsStillBeingWrittenIsRefusedSayingSo() {
        beingWritten(10, NEWEST);

        final ToolResult result = call("{\"feed\": \"ACME-VPN\", \"latest_hours\": 2}");

        assertThat(result.isError()).isTrue();
        assertThat(result.text()).contains("are still being written: survey the window once they are written");
    }

    @Test
    void aSpreadLeavesOutAStreamStillBeingWrittenAndSaysSo() {
        // Seen in the live-data review (2026-12-02): a spread picked a stream still being written, put it in
        // streams_read, and said every stream was read whole.
        sampleFeedInABuild();
        for (int i = 0; i < 3; i++) {
            stream(10 + i, NEWEST - Duration.ofMinutes(10L * (3 - i)).toMillis(), logins(2));
        }
        beingWritten(13, NEWEST);

        final Map<String, Object> result = json(call("{\"feed\": \"ACME-VPN\", \"build\": \"acme-v1\"}",
                BuildToolCalls.context()));

        assertThat(result.get("streams_read")).asInstanceOf(InstanceOfAssertFactories.LIST)
                .containsExactlyInAnyOrder(10, 11, 12);
        assertThat(result).containsEntry(SurveyFeedTool.BEING_WRITTEN, 1);
        assertThat((String) result.get("coverage")).isEqualTo("covered: every stream in the feed has been read "
                                                              + "whole; 1 stream(s) still being written left out "
                                                              + "(not read until written: survey again later to read "
                                                              + "them)");
        Mockito.verify(streamReader, Mockito.never()).readHead(eq(13L), anyInt(), anyInt());
    }

    @Test
    void aStreamASpreadCouldntReadIsNotCountedAsReadWhole() {
        sampleFeedInABuild();
        for (int i = 0; i < 4; i++) {
            stream(10 + i, NEWEST - Duration.ofMinutes(10L * (4 - i)).toMillis(), logins(2));
        }
        Mockito.when(streamReader.readHead(eq(13L), anyInt(), anyInt()))
                .thenThrow(new StreamReader.StreamReadException("its volume is gone"));

        final Map<String, Object> result = json(call("{\"feed\": \"ACME-VPN\", \"build\": \"acme-v1\"}",
                BuildToolCalls.context()));

        assertThat((String) result.get("coverage")).isEqualTo("covered: every stream in the feed has been read whole "
                                                              + "but the 1 unreadable (Stroom couldn't read them)");
        assertThat(result.get(SurveyDoc.UNREADABLE)).isEqualTo(List.of(13));
        assertThat(surveyState(result)).containsEntry(SurveyDoc.UNREADABLE, List.of(13L))
                .containsEntry(SurveyDoc.UNREADABLE_STATUS, Map.of("13", "Unlocked"));
    }

    @Test
    void anUnreadableStreamIsTriedAgainOnceItsStatusChanges() {
        // A stream named while still being written fails to read, and is kept unreadable as Locked; written since,
        // the window's call reads it.
        sampleFeedInABuild();
        stream(10, NEWEST - Duration.ofMinutes(10).toMillis(), logins(2));
        beingWritten(11, NEWEST);
        final Map<String, Object> named = json(call("{\"feed\": \"ACME-VPN\", \"build\": \"acme-v1\", "
                                                    + "\"stream_ids\": [10, 11]}", BuildToolCalls.context()));
        assertThat(surveyState(named)).containsEntry(SurveyDoc.UNREADABLE, List.of(11L))
                .containsEntry(SurveyDoc.UNREADABLE_STATUS, Map.of("11", "Locked"));

        written(11, logins(2));
        final Map<String, Object> window = json(call("{\"feed\": \"ACME-VPN\", \"build\": \"acme-v1\", "
                                                     + "\"latest_hours\": 2}", BuildToolCalls.context()));

        assertThat(window.get("streams_read")).isEqualTo(List.of(11));
        assertThat(window).doesNotContainKey(SurveyDoc.UNREADABLE);
        assertThat(surveyState(window)).doesNotContainKeys(SurveyDoc.UNREADABLE, SurveyDoc.UNREADABLE_STATUS);
    }

    @Test
    void aRoutineStreamOfKnownTextShapesLeavesTheSurveyDigestAsItWas() {
        // Seen in the live-data review (2026-12-02): a routine stream whose lines differ from a known text template
        // in one word widened it under a new signature. survey_feed said no new kind of event, but the survey
        // digest changed, which reopened the catalogue and blocked promotion.
        sampleFeedInABuild();
        stream(10, NEWEST - Duration.ofHours(1).toMillis(), cron("root", 5));
        final String args = "{\"feed\": \"ACME-VPN\", \"build\": \"acme-v1\"}";
        final Map<String, Object> first = json(call(args, BuildToolCalls.context()));
        final String before = InputDigests.surveyDigest(List.of(surveyState(first)));

        stream(11, NEWEST - Duration.ofMinutes(30).toMillis(), cron("alice", 5));
        final Map<String, Object> second = json(call(args, BuildToolCalls.context()));

        assertThat(second).containsEntry("new_kinds", 0);
        assertThat(InputDigests.surveyDigest(List.of(surveyState(second)))).isEqualTo(before);

        // A kind of line not seen before changes it.
        stream(12, NEWEST, "<86>Mar  4 10:30:00 host1 CRON[4100]: (root) CMD (run-parts /etc/cron.hourly)\n");
        final Map<String, Object> third = json(call(args, BuildToolCalls.context()));

        assertThat(third).containsEntry("new_kinds", 1);
        assertThat(InputDigests.surveyDigest(List.of(surveyState(third)))).isNotEqualTo(before);
    }

    @Test
    void aKnownKindWithAnOptionalFieldIsANewFieldNotANewKindOfEvent() {
        // Decided by the user 2026-12-14 and 2026-12-15 (superseding 2026-12-02, when a record's shape was the set of
        // its fields): records are grouped by kind, so a login with a field the survey hadn't seen is a field new to
        // the login kind, said, and not a new kind; the survey digest covers kinds alone, so it stays as it was.
        sampleFeedInABuild();
        stream(10, NEWEST - Duration.ofHours(1).toMillis(), logins(3));
        final String args = "{\"feed\": \"ACME-VPN\", \"build\": \"acme-v1\"}";
        final Map<String, Object> first = json(call(args, BuildToolCalls.context()));
        final String before = InputDigests.surveyDigest(List.of(surveyState(first)));

        stream(11, NEWEST, "time=2020-03-04T11:00:00Z action=login user=u7 reason=mfa\n");
        final Map<String, Object> second = json(call(args, BuildToolCalls.context()));

        assertThat(second).containsEntry("new_kinds", 0)
                .containsEntry("new_fields", Map.of("action=login", "reason"))
                .containsEntry("saturated", true);
        assertThat(InputDigests.surveyDigest(List.of(surveyState(second)))).isEqualTo(before);
    }

    @Test
    void theGoAheadForAWindowIsKeptForItsLaterCallsButNotForAnotherWindow() {
        // Seen in lane 5b's review: the go-ahead was asked while none of the window had been read, so a first call
        // that kept nothing (stopped before a stream was read) had the user asked again.
        sampleFeedInABuild();
        for (int i = 0; i < 330; i++) {
            stream(1000 + i, NEWEST - Duration.ofMinutes(10L * (329 - i)).toMillis(), logins(1));
        }
        // The first call is stopped as it reads the latest 22 hours' first stream.
        final AtomicBoolean stopping = new AtomicBoolean(true);
        Mockito.when(streamReader.readHead(eq(1198L), anyInt(), anyInt())).thenAnswer(invocation -> {
            if (stopping.get()) {
                throw new ToolTimeoutException();
            }
            return new StreamReader.RawHead(logins(1), false, 1);
        });
        final String args = "{\"feed\": \"ACME-VPN\", \"build\": \"acme-v1\", \"latest_hours\": 22}";
        final BuildToolCalls.FormUser user = BuildToolCalls.user(Map.of("value", true));

        assertThat(call(args, user.context()).text()).contains("before it had read a stream");
        assertThat(user.seen()).singleElement().asString().contains("132 streams", "over as many calls as it takes");
        stopping.set(false);
        // The call's time runs out as it reads the window's 100th stream.
        timeRunsOutReading(1297);

        // Carried on without asking (this client can't show the form): the user agreed to this window.
        final Map<String, Object> first = json(call(args, BuildToolCalls.context(TIME_LIMIT)));

        assertThat((List<?>) first.get("streams_read")).hasSize(100);

        // Another window, of more streams than a call reads: asked again, though some of it has been read.
        final String wider = "{\"feed\": \"ACME-VPN\", \"build\": \"acme-v1\", "
                             + "\"time_from\": \"2020-03-01T00:00:00Z\", \"time_to\": \"2020-03-05T00:00:00Z\"}";

        assertThat(call(wider, BuildToolCalls.context()).text()).startsWith("Not done: Survey every one of the 330 "
                                                                           + "streams of feed 'ACME-VPN' created in "
                                                                           + "2020-03-01");
        final BuildToolCalls.FormUser again = BuildToolCalls.user(Map.of("value", true));
        assertThat((List<?>) json(call(wider, again.context())).get("streams_read")).hasSize(330 - 100);
        assertThat(again.shown()).singleElement();
    }

    // Whether a stream's meta matches the find's terms: its create time and status, the others taken as matched (the
    // feed, its type, not deleted).
    private static boolean matches(final ExpressionItem item, final Meta meta) {
        if (item instanceof final ExpressionOperator operator) {
            if (operator.getOp() == Op.NOT) {
                return true;
            }
            final List<ExpressionItem> children = operator.getChildren() == null
                    ? List.of()
                    : operator.getChildren();
            return operator.getOp() == Op.OR
                    ? children.stream().anyMatch(child -> matches(child, meta))
                    : children.stream().allMatch(child -> matches(child, meta));
        }
        final ExpressionTerm term = (ExpressionTerm) item;
        if (MetaFields.STATUS.getFldName().equals(term.getField())) {
            return term.getCondition() != ExpressionTerm.Condition.EQUALS
                   || meta.getStatus().getDisplayValue().equals(term.getValue());
        }
        if (!MetaFields.CREATE_TIME.getFldName().equals(term.getField())) {
            return true;
        }
        final long created = meta.getCreateMs();
        return switch (term.getCondition()) {
            case GREATER_THAN -> created > Instant.parse(term.getValue()).toEpochMilli();
            case GREATER_THAN_OR_EQUAL_TO -> created >= Instant.parse(term.getValue()).toEpochMilli();
            case LESS_THAN_OR_EQUAL_TO -> created <= Instant.parse(term.getValue()).toEpochMilli();
            case BETWEEN -> {
                final String[] ends = term.getValue().split(",");
                yield created >= Instant.parse(ends[0]).toEpochMilli()
                      && created <= Instant.parse(ends[1]).toEpochMilli();
            }
            default -> true;
        };
    }

    // Reading the stream takes until the call's time has run out: the call reads it, and stops there.
    private void timeRunsOutReading(final long id) {
        Mockito.when(streamReader.readHead(eq(id), anyInt(), anyInt())).thenAnswer(invocation -> {
            waitForTheCallsTimeToRunOut();
            return new StreamReader.RawHead(logins(1), false, 1);
        });
    }

    private static void waitForTheCallsTimeToRunOut() throws InterruptedException {
        while (ToolDeadline.remaining().filter(left -> !left.isZero()).isPresent()) {
            Thread.sleep(10);
        }
    }

    private void stream(final long id, final long createMs, final String text) {
        final Meta meta = Meta.builder().id(id).feedName(FEED).typeName("Raw Events").status(Status.UNLOCKED)
                .createMs(createMs).build();
        metas.add(meta);
        Mockito.when(streamReader.meta(id)).thenReturn(meta);
        Mockito.when(streamReader.readHead(eq(id), anyInt(), anyInt()))
                .thenReturn(new StreamReader.RawHead(text, false, 1));
    }

    // A stream still being received: Locked, and Stroom refuses to read it, as its store does.
    private void beingWritten(final long id, final long createMs) {
        stream(id, createMs, "");
        status(id, Status.LOCKED);
        Mockito.when(streamReader.readHead(eq(id), anyInt(), anyInt()))
                .thenThrow(new StreamReader.StreamReadException("Stroom could not read stream " + id + ": Unable to "
                                                                + "find meta data for id=" + id + " with valid "
                                                                + "status"));
    }

    // The stream written now: Unlocked, and read.
    private void written(final long id, final String text) {
        status(id, Status.UNLOCKED);
        Mockito.when(streamReader.readHead(eq(id), anyInt(), anyInt()))
                .thenReturn(new StreamReader.RawHead(text, false, 1));
    }

    private void status(final long id, final Status status) {
        final Meta before = metas.stream().filter(meta -> meta.getId() == id).findFirst().orElseThrow();
        final Meta after = Meta.builder().id(id).feedName(FEED).typeName(before.getTypeName()).status(status)
                .createMs(before.getCreateMs()).build();
        metas.set(metas.indexOf(before), after);
        Mockito.when(streamReader.meta(id)).thenReturn(after);
    }

    private static List<Long> ids(final Object value) {
        final List<Long> out = new ArrayList<>();
        if (value instanceof final List<?> list) {
            list.forEach(id -> out.add(((Number) id).longValue()));
        }
        return out;
    }

    private Map<String, Object> surveyState(final Map<String, Object> result) {
        return SurveyDoc.readState(world.body(String.valueOf(map(result.get("survey_doc")).get("uuid"))));
    }

    private static SourceTypeRegistries besideFeed() {
        final SourceTypeRegistries registries = Mockito.mock(SourceTypeRegistries.class);
        Mockito.when(registries.registry(any(), anyString())).thenReturn(Optional.empty());
        return registries;
    }

    private void sampleFeedInABuild() {
        final DocRef feed = world.inBuild(BUILD, FeedDoc.TYPE, FEED, "feed-1");
        Mockito.when(feedNames.feedsNamed(FEED)).thenReturn(List.of(feed));
    }

    // Syslog lines of cron sessions opened for one user.
    private static String cron(final String user, final int count) {
        final StringBuilder out = new StringBuilder();
        for (int i = 0; i < count; i++) {
            out.append("<86>Mar  4 10:%02d:00 host1 CRON[%d]: pam_unix(cron:session): session opened for user %s by "
                    .formatted(i, 4000 + i, user)).append("(uid=0)\n");
        }
        return out.toString();
    }

    private static String logins(final int count) {
        final StringBuilder out = new StringBuilder();
        for (int i = 0; i < count; i++) {
            out.append("time=2020-03-04T10:%02d:00Z action=login user=u%d\n".formatted(i, i));
        }
        return out.toString();
    }

    // The streams a survey of the feed in a window reads, and the window's ends as the result says them.
    private List<Object> window(final Map<String, Object> window) {
        final Map<String, Object> arguments = new LinkedHashMap<>();
        arguments.put("feed", "ACME-VPN");
        arguments.putAll(window);
        final Map<String, Object> result = json(call(JsonUtil.writeValueAsString(arguments)));
        final Map<String, Object> said = map(result.get("window"));
        return Arrays.asList(result.get("streams_read"), said.get(SurveyWindow.TIME_FROM_ARG),
                said.get(SurveyWindow.TIME_TO_ARG));
    }

    private ToolResult call(final String arguments) {
        return call(arguments, BuildToolCalls.context());
    }

    private ToolResult call(final String arguments, final ToolCallContext context) {
        final ToolCall call = BuildToolCalls.call(SurveyFeedTool.NAME, arguments);
        return ShownFirst.execute(tool, call, context);
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> map(final Object value) {
        return (Map<String, Object>) value;
    }

    private static Map<String, Object> json(final ToolResult result) {
        assertThat(result.isError()).as(result.text()).isFalse();
        return new LinkedHashMap<>(JsonUtil.readValue(result.text(), Map.class));
    }
}
