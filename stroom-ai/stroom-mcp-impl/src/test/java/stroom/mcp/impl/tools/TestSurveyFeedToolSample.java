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
import stroom.ai.impl.tools.JsonValues;
import stroom.ai.impl.tools.ToolCall;
import stroom.ai.impl.tools.ToolCallContext;
import stroom.ai.impl.tools.ToolName;
import stroom.ai.impl.tools.ToolResult;
import stroom.ai.impl.tools.sample.SourceTypeProfiles;
import stroom.ai.impl.tools.sample.SurveyDoc;
import stroom.ai.impl.tools.streams.StreamReader;
import stroom.ai.impl.workspace.ToolDeadline;
import stroom.feed.shared.FeedDoc;
import stroom.meta.api.MetaService;
import stroom.meta.shared.FindMetaCriteria;
import stroom.meta.shared.Meta;
import stroom.meta.shared.MetaFields;
import stroom.meta.shared.MetaRow;
import stroom.meta.shared.SelectionSummary;
import stroom.meta.shared.Status;
import stroom.query.api.ExpressionItem;
import stroom.query.api.ExpressionOperator;
import stroom.query.api.ExpressionOperator.Op;
import stroom.query.api.ExpressionTerm;
import stroom.security.api.SecurityContext;
import stroom.util.json.JsonUtil;
import stroom.util.shared.ResultPage;

import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.mockito.Mockito;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.atomic.AtomicBoolean;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;

/// survey_feed's sample for a build: asked on the build's first call (a number of streams spread over the feed's life,
/// or the latest 24 hours, each with a recommended cap), named by the call instead, or cut to the most a sample reads;
/// then kept in the build's record and read call by call.
class TestSurveyFeedToolSample {

    private static final String FEED = "ACME-VPN";
    private static final String BUILD = "acme-v1";
    private static final long NEWEST = Instant.parse("2020-03-04T12:00:00Z").toEpochMilli();
    // Each stream's Raw Size: with a 5 MB budget, 25 streams are recommended.
    private static final String RAW_SIZE = "200000";
    // A record of a source seen once, its own fields.
    private static final String RARE = "{\"src\":\"rare\",\"rare_only\":\"y\",\"stream\":4}\n";

    private final BuildWorld world = new BuildWorld();
    private final StreamReader streamReader = Mockito.mock(StreamReader.class);
    private final MetaService metaService = Mockito.mock(MetaService.class);
    private final FeedNames feedNames = Mockito.mock(FeedNames.class);
    private final AiAuditLog auditLog = Mockito.mock(AiAuditLog.class);
    private final AiConfig aiConfig = Mockito.mock(AiConfig.class);
    private final BuildPlan plan = Mockito.mock(BuildPlan.class);
    // The source type field tables shown to a client over /mcp before their forms (call), in order.
    private final List<String> tablesShown = new ArrayList<>();
    private final SurveyFeedTool tool = new SurveyFeedTool(streamReader, feedNames, world.guard(),
            new SurveyDocuments(world.guard(), world.documentAccess, new DocumentWrites(world.documentAccess)),
            new Consent(() -> auditLog), new FewerStreams(Mockito.mock(SecurityContext.class)), world.documentAccess,
            auditLog, besideFeed(), world::records, () -> plan, () -> aiConfig, Mockito.mock(SecurityContext.class));
    private final List<Meta> metas = new ArrayList<>();
    private final Map<Long, String> rawSizes = new LinkedHashMap<>();

    TestSurveyFeedToolSample() {
        tool.setSurveySamples(new SurveySamples(() -> metaService, streamReader));
        sampling(5, 1_000);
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
                    .map(meta -> new MetaRow(meta, null, rawSizes.containsKey(meta.getId())
                            ? Map.of(MetaFields.RAW_SIZE.getFldName(), rawSizes.get(meta.getId()))
                            : Map.of()))
                    .toList());
        });
        Mockito.when(metaService.getSelectionSummary(any())).thenAnswer(summary -> {
            final FindMetaCriteria criteria = summary.getArgument(0);
            final long count = metas.stream().filter(meta -> matches(criteria.getExpression(), meta)).count();
            return new SelectionSummary(count, 1, Set.of(FEED), 1, Set.of("Raw Events"), 0, 0, 1, Set.of(), null);
        });
    }

    @Test
    void theFirstCallOfABuildAsksWhichSampleAndReadsTheStreamsChosenSpreadOverTheFeedsLife() {
        hourly(50);
        final BuildToolCalls.FormUser user = BuildToolCalls.user(Map.of("a1", SurveySamples.STREAMS_OPTION));

        final Map<String, Object> result = json(call(build(""), user.context()));

        // Both options, with their streams, size and cap: 25 streams of 200 KB fill the 5 MB budget.
        assertThat(user.seen()).singleElement().asString()
                .contains("| Streams spread over the feed's life (recommended) | 25 of its 50 averaging 200 KB | "
                          + "about 5 MB |",
                        "| The latest 24 hours | its 24 | about 5 MB |",
                        "as many streams as 5 MB of text holds", "up to 1,000 streams",
                        "No time is estimated yet");
        final List<Long> read = ids(result.get("streams_read"));
        assertThat(read).hasSize(25).contains(1L, 50L);
        assertThat(map(result.get(SurveyFeedTool.SAMPLE)))
                .containsEntry("chosen", "25 streams spread over the feed's life")
                .containsEntry("how", SurveySamples.CHOSEN)
                .containsEntry("streams_in_scope", 50)
                .containsEntry("recommended", 25)
                .containsEntry("reading", 25)
                .containsEntry("note", "25 of the feed's 50 streams read, spread over its life")
                .containsEntry("left", 0);
        assertThat(result).containsEntry("saturated", true).doesNotContainKey("window");
        assertThat((String) result.get("coverage")).isEqualTo("covered: 25 of the 25 stream(s) of the build's "
                                                              + "sample (25 streams spread over the feed's life) "
                                                              + "read as sampled");
        // Kept in the build's record, with the streams picked; and in the survey's state, without them.
        final Map<String, Object> kept = world.records().surveySample(BUILD, FEED).orElseThrow();
        assertThat(ids(kept.get(SurveySamples.IDS))).containsExactlyElementsOf(read);
        assertThat(map(surveyState(result).get(SurveyDoc.SAMPLE))).containsEntry("reading", 25L)
                .doesNotContainKey(SurveySamples.IDS);

        // A later call reads on through the same sample, unasked.
        final Map<String, Object> again = json(call(build(""), user.context()));

        assertThat(user.seen()).hasSize(1);
        assertThat((String) again.get("coverage")).startsWith("covered: 25 of the 25 stream(s) of the build's "
                                                              + "sample");
    }

    @Test
    void inTheChatEachOptionsSizeAndTimeAreShownAboveAShortForm() {
        // Form wording short, the detail in the chat before the form (otherwise some 550 characters of costs and rules
        // end up in the form).
        hourly(50);
        final BuildToolCalls.FormUser user = BuildToolCalls.user(Map.of("a1", SurveySamples.STREAMS_OPTION))
                .showingTables();

        final Map<String, Object> result = json(call(build(""), user.chatContext()));

        assertThat(ids(result.get("streams_read"))).hasSize(25);
        final String question = "Which streams of feed '" + FEED + "' should the build's survey read? Each option's "
                                + "size and time are shown above.";
        assertThat(user.shown()).containsExactly(question);
        assertThat(user.chat()).hasSize(2);
        assertThat(user.chat().getFirst()).startsWith("table: | Option | Streams | Size and time |")
                .contains("| Streams spread over the feed's life (recommended) | 25 of its 50 averaging 200 KB | "
                          + "about 5 MB",
                        "| The latest 24 hours | its 24 | about 5 MB", "as many streams as 5 MB of text holds",
                        "up to 1,000 streams", "No time is estimated yet");
        assertThat(user.chat().getLast()).isEqualTo("form: " + question);
    }

    @Test
    void theLatestHoursChosenAreReadAndKeptWithTheirEnds() {
        hourly(50);
        final BuildToolCalls.FormUser user = BuildToolCalls.user(Map.of("a1", SurveySamples.PERIOD_OPTION));

        final Map<String, Object> result = json(call(build(""), user.context()));

        final List<Long> read = ids(result.get("streams_read"));
        assertThat(read).hasSize(24).contains(50L, 27L).doesNotContain(26L);
        // The sample's ends are kept in the build's record alone (review #19): the reply's are a copy of them.
        assertThat(result).doesNotContainKey("window");
        assertThat(map(result.get(SurveyFeedTool.SAMPLE)))
                .containsEntry("chosen", "the 24 hours to the newest stream (2020-03-04T12:00:00.000Z)")
                .containsEntry("time_to", "2020-03-04T12:00:00.000Z")
                .containsEntry("reading", 24)
                .containsEntry("left", 0);
        final Map<String, Object> kept = world.records().surveySample(BUILD, FEED).orElseThrow();
        assertThat(kept).containsEntry(SurveySamples.KIND, SurveySamples.PERIOD)
                .containsEntry(SurveySamples.HOURS, 24);
        assertThat(ids(kept.get(SurveySamples.IDS))).containsExactlyInAnyOrderElementsOf(read);
        assertThat(map(kept.get(SurveySamples.ENDS))).containsEntry("to", "2020-03-04T12:00:00.000Z");
    }

    @Test
    void theUsersOwnNumberOfStreamsIsReadEvenAboveTheRecommendation() {
        hourly(50);
        final BuildToolCalls.FormUser user = BuildToolCalls.user(Map.of("a1", SurveySamples.OTHER,
                "a1" + Consent.TYPED_SUFFIX, "40 streams"));

        final Map<String, Object> result = json(call(build(""), user.context()));

        assertThat(ids(result.get("streams_read"))).hasSize(40);
        assertThat(map(result.get(SurveyFeedTool.SAMPLE))).containsEntry("recommended", 25)
                .containsEntry("reading", 40)
                .containsEntry("cost", "about 8 MB");
    }

    @Test
    void anAnswerNamingNoNumberIsRefusedNothingRead() {
        hourly(50);
        final BuildToolCalls.FormUser user = BuildToolCalls.user(Map.of("a1", SurveySamples.OTHER,
                "a1" + Consent.TYPED_SUFFIX, "lots"));

        final ToolResult result = call(build(""), user.context());

        assertThat(result.isError()).isTrue();
        assertThat(result.text()).contains("('lots') names no number of streams or hours");
        Mockito.verify(streamReader, Mockito.never()).readHead(anyLong(), anyInt(), anyInt());
        assertThat(world.records().surveySample(BUILD, FEED)).isEmpty();
    }

    @Test
    void aNumberNamedByTheCallSkipsTheFormAndIsSaid() {
        hourly(50);
        final BuildToolCalls.FormUser user = BuildToolCalls.user(Map.of("value", true));

        final Map<String, Object> result = json(call(build(", \"max_streams\": 30"), user.context()));

        assertThat(user.shown()).isEmpty();
        assertThat(ids(result.get("streams_read"))).hasSize(30);
        assertThat(map(result.get(SurveyFeedTool.SAMPLE))).containsEntry("how", SurveySamples.NAMED)
                .containsEntry("recommended", 25)
                .containsEntry("reading", 30);
    }

    @Test
    void aNumberAboveTheMostASampleReadsIsCutToItAndSaid() {
        hourly(50);
        sampling(5, 20);

        final Map<String, Object> result = json(call(build(", \"max_streams\": 45"), BuildToolCalls.context()));

        assertThat(ids(result.get("streams_read"))).hasSize(20);
        assertThat(map(result.get(SurveyFeedTool.SAMPLE))).containsEntry("reading", 20)
                .containsEntry("cut", "45 asked for: cut to the most a sample reads (20, "
                                      + "ai.sampling.surveyMaxStreams)");
    }

    @Test
    void aPeriodHoldingMoreThanTheMostASampleReadsHasThatManyReadSpreadOverIt() {
        hourly(50);
        sampling(5, 20);

        final Map<String, Object> result = json(call(build(", \"latest_hours\": 48"), BuildToolCalls.context()));

        final List<Long> read = ids(result.get("streams_read"));
        // Spread over the 48 hours: the oldest and the newest of them among the 20.
        assertThat(read).hasSize(20).contains(3L, 50L);
        assertThat(map(result.get(SurveyFeedTool.SAMPLE)))
                .containsEntry("how", SurveySamples.NAMED)
                .containsEntry("streams", 20)
                .containsEntry("note", "48 streams in the period; 20 read, spread over them");
        assertThat((String) result.get("coverage")).isEqualTo("covered: 20 of the 20 stream(s) of the build's "
                                                              + "sample (the 48 hours to the newest stream "
                                                              + "(2020-03-04T12:00:00.000Z)) read as sampled");
        assertThat(world.records().surveySample(BUILD, FEED).orElseThrow())
                .containsEntry(SurveySamples.KIND, SurveySamples.PERIOD)
                .containsEntry(SurveySamples.COUNT, 20);
    }

    @Test
    void aClientWithNoFormsIsToldToAskTheUserAndNameTheirChoice() {
        hourly(50);

        final ToolResult result = call(build(""), BuildToolCalls.context());

        assertThat(result.isError()).isTrue();
        assertThat(result.text()).contains("Ask them in the chat", "max_streams=<streams> or latest_hours=<hours>",
                "(1) Streams spread over the feed's life (recommended): 25 of its 50 streams");
        Mockito.verify(streamReader, Mockito.never()).readHead(anyLong(), anyInt(), anyInt());
    }

    @Test
    void streamsWithNoRawSizeAreMeasured() {
        hourly(50);
        rawSizes.clear();
        Mockito.when(streamReader.partCount(anyLong())).thenReturn(2);
        Mockito.when(streamReader.partSize(anyLong(), anyInt())).thenReturn(250_000L);
        final BuildToolCalls.FormUser user = BuildToolCalls.user(Map.of("a1", SurveySamples.STREAMS_OPTION));

        final Map<String, Object> result = json(call(build(""), user.context()));

        // 500 KB a stream (two parts of 250 KB): the 5 MB budget holds 10, so the floor of 20 is recommended.
        assertThat(user.seen()).singleElement().asString()
                .contains("| 20 of its 50 averaging 500 KB (measured: no Raw Size kept) | about 10 MB |");
        assertThat(ids(result.get("streams_read"))).hasSize(20);
    }

    @Test
    void aFeedOfFewStreamsHasEveryOneOfThemPinnedAsItsSampleUnasked() {
        hourly(15);
        final BuildToolCalls.FormUser user = BuildToolCalls.user(Map.of("a1", SurveySamples.STREAMS_OPTION));

        final Map<String, Object> result = json(call(build(""), user.context()));

        assertThat(user.shown()).isEmpty();
        assertThat(ids(result.get("streams_read"))).hasSize(15);
        assertThat(map(result.get(SurveyFeedTool.SAMPLE))).containsEntry("chosen", SurveySamples.ALL_SAID)
                .containsEntry("how", SurveySamples.PINNED);
        assertThat(world.records().surveySample(BUILD, FEED).orElseThrow())
                .containsEntry(SurveySamples.KIND, SurveySamples.ALL);

        // Pinned as they were: a stream arriving later is the feed's later data, not the sample's.
        hourly(16);
        final Map<String, Object> later = json(call(build(""), user.context()));

        assertThat(ids(later.get("streams_read"))).isEmpty();
        assertThat(later).containsEntry("saturated", true);
    }

    @Test
    void theBuildsOwnFeedHasEveryStreamPinnedButAnotherBuildsFeedHasItsSampleChosen() {
        hourly(50);
        final BuildToolCalls.FormUser user = BuildToolCalls.user(Map.of("a1", SurveySamples.STREAMS_OPTION));
        Mockito.when(feedNames.feedsNamed(FEED)).thenReturn(List.of(world.inBuild(BUILD, FeedDoc.TYPE, FEED,
                "feed-1")));

        final Map<String, Object> own = json(call(build(""), user.context()));

        // Every one of its streams, pinned as its sample unasked.
        assertThat(user.shown()).isEmpty();
        assertThat(ids(own.get("streams_read"))).hasSize(50);
        assertThat(map(own.get(SurveyFeedTool.SAMPLE))).containsEntry("chosen", SurveySamples.ALL_SAID);

        // The same feed made by an earlier build, surveyed by a later one: an existing feed to it.
        final Map<String, Object> later = json(call("{\"feed\": \"ACME-VPN\", \"build\": \"acme-v2\"}",
                user.context()));

        assertThat(user.shown()).hasSize(1);
        assertThat(map(later.get(SurveyFeedTool.SAMPLE))).containsEntry("reading", 25);
    }

    @Test
    void aSurveyWithNoBuildChoosesNoSample() {
        hourly(50);
        final BuildToolCalls.FormUser user = BuildToolCalls.user(Map.of("a1", SurveySamples.STREAMS_OPTION));

        final Map<String, Object> result = json(call("{\"feed\": \"ACME-VPN\"}", user.context()));

        assertThat(user.shown()).isEmpty();
        assertThat(ids(result.get("streams_read"))).hasSize(10);
        assertThat(result).doesNotContainKey(SurveyFeedTool.SAMPLE);
    }

    // Otherwise a call naming latest_hours=24 over 2,258 streams of 3 MB reads toward the ceiling (1,000), not the
    // recommended cap, after a form the named period needn't have asked.
    @Test
    void aPeriodNamedByTheCallReadsItsRecommendedCapUnasked() {
        day(2_258, "3000000", "time=2020-03-04T10:00:00Z action=login user=u#\n");
        sampling(1_000, 1_000);
        final BuildToolCalls.FormUser user = BuildToolCalls.user(Map.of("value", true));

        final Map<String, Object> result = json(call(build(", \"latest_hours\": 24"), user.context()));

        // 1,000 MB at 2 MB read a stream (each of 3 MB) holds 500.
        assertThat(user.shown()).isEmpty();
        assertThat(map(result.get(SurveyFeedTool.SAMPLE))).containsEntry("how", SurveySamples.NAMED)
                .containsEntry("recommended", 500)
                .containsEntry("reading", 500)
                .containsEntry("streams_in_scope", 2_258);
        assertThat(ids(result.get("streams_read"))).hasSize(500);
    }

    // "100 streams over the last 24 hours": otherwise refused, a window taking no count.
    @Test
    void aPeriodWithAStreamCountReadsThatManySpreadOverIt() {
        day(2_258, "3000000", "time=2020-03-04T10:00:00Z action=login user=u#\n");
        sampling(1_000, 1_000);

        final Map<String, Object> result = json(call(build(", \"latest_hours\": 24, \"max_streams\": 100"),
                BuildToolCalls.context()));

        final List<Long> read = ids(result.get("streams_read"));
        assertThat(read).hasSize(100).contains(1L, 2_258L);
        assertThat(map(result.get(SurveyFeedTool.SAMPLE))).containsEntry("reading", 100)
                .containsEntry("note", "2,258 streams in the period; 100 read, spread over them");
        assertThat(world.records().surveySample(BUILD, FEED).orElseThrow())
                .containsEntry(SurveySamples.KIND, SurveySamples.PERIOD)
                .containsEntry(SurveySamples.ASKED, 100);
    }

    @Test
    void aWindowWithAStreamCountIsStillRefusedOutsideABuild() {
        hourly(50);

        final ToolResult result = call("{\"feed\": \"ACME-VPN\", \"latest_hours\": 24, \"max_streams\": 10}",
                BuildToolCalls.context());

        assertThat(result.isError()).isTrue();
        assertThat(result.text()).contains("without max_streams outside a build");
    }

    // Otherwise a later max_streams silently takes the place of the window's sample.
    @Test
    void aLaterCallKeepsTheSampleAndAnotherNamedOneTakesItsPlaceSaid() {
        hourly(50);
        final ToolCallContext context = BuildToolCalls.context();
        final Map<String, Object> first = json(call(build(", \"latest_hours\": 24"), context));
        assertThat(map(first.get(SurveyFeedTool.SAMPLE))).containsEntry("reading", 24);

        // No arguments, or the same window: the sample kept, nothing said of a change.
        final Map<String, Object> again = json(call(build(""), context));
        final Map<String, Object> same = json(call(build(", \"latest_hours\": 24"), context));

        assertThat(again).doesNotContainKey("sample_replaced");
        assertThat(same).doesNotContainKey("sample_replaced");
        assertThat(world.records().surveySample(BUILD, FEED).orElseThrow())
                .containsEntry(SurveySamples.KIND, SurveySamples.PERIOD);

        final Map<String, Object> other = json(call(build(", \"max_streams\": 30"), context));

        assertThat((String) other.get("sample_replaced")).contains("was the 24 hours to the newest stream",
                "now 30 streams spread over the feed's life");
        assertThat(world.records().surveySample(BUILD, FEED).orElseThrow())
                .containsEntry(SurveySamples.KIND, SurveySamples.STREAMS)
                .containsEntry(SurveySamples.COUNT, 30);
    }

    // Otherwise the source type candidates of a 24-hour sample are read from its 5 oldest streams, said "spread over
    // the feed's life".
    @Test
    void theSourceCandidatesOfAPeriodAreReadSpreadOverIt() {
        hourly(50);
        metas.forEach(meta -> Mockito.when(streamReader.readHead(eq(meta.getId()), anyInt(), anyInt()))
                .thenReturn(new StreamReader.RawHead(aggregated(meta.getId()), false, 1)));
        // As many streams as 5% of the sample's budget holds (1 MB of 20 MB, at 100 KB a head: 10), not a fixed 5; the
        // form says its values are an indication only.
        sampling(20, 1_000);
        Mockito.when(streamReader.partSize(anyLong(), eq(0))).thenReturn(100_000L);
        final BuildToolCalls.FormUser user = BuildToolCalls.user(Map.of("answer", "none"));

        call(build(", \"latest_hours\": 24, \"aggregated\": true"), user.context());

        assertThat(user.shown()).isNotEmpty();
        assertThat(tablesShown.getFirst()).contains("10 streams spread over the build's sample (the 24 hours to the "
                                                    + "newest stream", "An indication only",
                        "put to you before the source types are recorded")
                .doesNotContain("feed's life", "You can ask for more streams");
        // The first heads read are the candidates': the period's oldest (27) and newest (50) among them.
        final ArgumentCaptor<Long> read = ArgumentCaptor.forClass(Long.class);
        Mockito.verify(streamReader, Mockito.atLeastOnce()).readHead(read.capture(), anyInt(), anyInt());
        final List<Long> first = read.getAllValues().stream().distinct().limit(10).toList();
        assertThat(first).contains(27L, 50L);
    }

    @Test
    void streamIdsOutsideTheBuildsSampleAreRefusedAndThoseInItRead() {
        hourly(50);
        json(call(build(", \"max_streams\": 20"), BuildToolCalls.context()));
        final List<Long> sample = ids(world.records().surveySample(BUILD, FEED).orElseThrow()
                .get(SurveySamples.IDS));
        final long outside = metas.stream().map(Meta::getId).filter(id -> !sample.contains(id)).findFirst()
                .orElseThrow();

        final ToolResult refused = call(build(", \"stream_ids\": [" + outside + "]"), BuildToolCalls.context());

        assertThat(refused.isError()).isTrue();
        assertThat(refused.text()).contains("Stream(s) [" + outside + "] are outside build 'acme-v1''s sample",
                "max_streams=<streams>, latest_hours=<hours>, or both, which replaces it");
        assertThat(json(call(build(", \"stream_ids\": [" + sample.getFirst() + "]"), BuildToolCalls.context())))
                .containsKey("streams_read");
    }

    @Test
    void aBuildsSampleOfFewStreamsIsNotConfirmedAsFewerStreams() {
        hourly(50);
        final BuildToolCalls.FormUser user = BuildToolCalls.user(Map.of("value", true));

        final Map<String, Object> result = json(call(build(", \"max_streams\": 5"), user.context()));

        assertThat(user.shown()).isEmpty();
        assertThat(ids(result.get("streams_read"))).hasSize(5);
    }

    // The sample isn't covered while a stream of it is left (here, one still being written), until the user stops it
    // early: kept with the sample, it stands whatever is read after (otherwise reading on, or a stream deleted, drops
    // the go-ahead).
    @Test
    void aSampleWithAStreamLeftIsNotCoveredUntilTheUserStopsItEarly() {
        hourly(15);
        final Meta writing = Meta.builder().id(16L).feedName(FEED).typeName("Raw Events").status(Status.LOCKED)
                .createMs(NEWEST + 1).build();
        metas.add(writing);
        Mockito.when(streamReader.meta(16L)).thenReturn(writing);

        final Map<String, Object> result = json(call(build(""), BuildToolCalls.context()));

        assertThat(ids(result.get("streams_read"))).hasSize(15);
        assertThat(result).containsEntry("saturated", false);
        assertThat((String) result.get("coverage")).startsWith("NOT COVERED: 15 of the 16 stream(s)")
                .contains("stream(s) [16] still being written");

        final BuildToolCalls.FormUser user = BuildToolCalls.user(Map.of("answer", SurveyFeedTool.ACCEPT));
        final Map<String, Object> accepted = json(call(build(", \"accept_as_is\": \"true\""), user.context()));

        assertThat((String) accepted.get("coverage")).startsWith("covered as far as the user chose: they stopped "
                                                                 + "the build's sample early");
        final SurveySamples.Kept kept = SurveySamples.Kept.of(world.records().surveySample(BUILD, FEED)
                .orElseThrow());
        assertThat(kept.stoppedEarly()).isTrue();
        assertThat(map(kept.kept().get(SurveySamples.STOPPED_EARLY))).containsEntry("read", 15)
                .containsEntry("of", 16);

        // Read on after: still covered as far as the user chose.
        final Map<String, Object> later = json(call(build(""), BuildToolCalls.context()));
        assertThat(later).containsEntry("saturated", true);
    }

    // A sample stream a call's time cut short stays to read for the gate, and the next call reads it again; read to the
    // survey's depth, it counts.
    @Test
    void aStreamCutShortByTheCallsTimeIsReadAgainAndCountsOnceReadToTheDepth() {
        hourly(3);
        final AtomicBoolean slow = new AtomicBoolean(true);
        twoParts(3, slow);

        final Map<String, Object> cut = json(call(build(""), BuildToolCalls.context(Duration.ofMillis(500))));

        assertThat(ids(cut.get("streams_read"))).contains(3L);
        assertThat(map(cut.get(SurveyDoc.CUT_SHORT))).containsOnlyKeys("3");
        assertThat(cut).containsEntry("saturated", false);
        assertThat((String) cut.get("coverage")).startsWith("NOT COVERED: 2 of the 3 stream(s)")
                .contains("stream(s) [3] cut short by a call's time");

        slow.set(false);
        final Map<String, Object> again = json(call(build(""), BuildToolCalls.context()));

        assertThat(ids(again.get("streams_read"))).containsExactly(3L);
        assertThat(again).doesNotContainKey(SurveyDoc.CUT_SHORT).containsEntry("saturated", true);
        assertThat(surveyState(again)).doesNotContainKey(SurveyDoc.CUT_SHORT);
    }

    // A cut stream stays to read only while calls make progress on it; after two calls with none it is read as far as a
    // call can, said, and no longer holds the gate shut.
    @Test
    void aStreamNoCallReadsFurtherOfIsReadAsFarAsACallCanAndOpensTheGate() {
        hourly(3);
        twoParts(3, new AtomicBoolean(true));

        json(call(build(""), BuildToolCalls.context(Duration.ofMillis(500))));
        final Map<String, Object> second = json(call(build(""), BuildToolCalls.context(Duration.ofMillis(500))));

        assertThat(ids(second.get("streams_read"))).containsExactly(3L);
        assertThat(map(map(second.get(SurveyDoc.CUT_SHORT)).get("3"))).containsEntry(CutShort.STALLS, 1);
        assertThat(second).containsEntry("saturated", false);

        final Map<String, Object> third = json(call(build(""), BuildToolCalls.context(Duration.ofMillis(500))));

        assertThat(third).doesNotContainKey(SurveyDoc.CUT_SHORT).containsEntry("saturated", true);
        assertThat(map(third.get(SurveyDoc.AS_FAR_AS_A_CALL_CAN))).containsOnlyKeys("3");
        assertThat((String) third.get("coverage")).startsWith("covered: 2 of the 3 stream(s)")
                .contains("stream(s) 3 (1 part(s), 1 record(s), 0 window(s)) read as far as a call can");
        final Map<String, Object> state = surveyState(third);
        assertThat(state).doesNotContainKey(SurveyDoc.CUT_SHORT);
        assertThat(map(state.get(SurveyDoc.AS_FAR_AS_A_CALL_CAN))).containsOnlyKeys("3");
    }

    // A stream of two parts whose first takes, while `slow`, until the call's time has run out: its second is left.
    private void twoParts(final long id, final AtomicBoolean slow) {
        Mockito.when(streamReader.partCount(id)).thenReturn(2);
        Mockito.when(streamReader.readHead(eq(id), anyInt(), anyInt())).thenAnswer(invocation -> {
            if (slow.get() && (int) invocation.getArgument(1) == 0) {
                while (ToolDeadline.remaining().filter(left -> !left.isZero()).isPresent()) {
                    Thread.sleep(10);
                }
            }
            return new StreamReader.RawHead("time=2020-03-04T10:00:00Z action=login user=u" + id + " part="
                                            + invocation.getArgument(1) + "\n", false, 2);
        });
    }

    // Once the user confirms the source type field, the census reads the field of every record of the whole sample (no
    // shapes, kinds or profiles), counting each value's records and streams; a value in one stream's records only
    // (here, its last) is found and flagged rare. The source types step comes next.
    @Test
    void theSourceTypeCensusReadsTheFieldOfTheWholeSampleBeforeAnythingElse() {
        hourly(6);
        metas.forEach(meta -> Mockito.when(streamReader.readHead(eq(meta.getId()), anyInt(), anyInt()))
                .thenReturn(new StreamReader.RawHead(aggregated(meta.getId()) + (meta.getId() == 4
                        ? RARE
                        : ""), false, 1)));
        // Stream 4 isn't among the first form's 3 candidate streams (1, 3 and 6): its rare value's record is read
        // again where the census located it, to profile it.
        final SampleStreamTexts texts = Mockito.mock(SampleStreamTexts.class);
        Mockito.when(texts.readRecords(any())).thenReturn(new SampleStreamTexts.Texts(Map.of("stream 4", RARE),
                List.of()));
        tool.setSampleStreamTexts(() -> texts);
        final BuildToolCalls.FormUser user = BuildToolCalls.user(Map.of("answer", "src"));

        final Map<String, Object> result = json(call(build(", \"aggregated\": true"), user.context()));

        assertThat(user.shown()).isNotEmpty();
        assertThat(tablesShown.getFirst()).contains("An indication only");
        assertThat(ids(result.get("streams_read"))).isEmpty();
        assertThat(result).doesNotContainKey("kinds").containsEntry("saturated", false);
        final Map<String, Object> census = map(result.get(SurveyDoc.CENSUS));
        assertThat(census).containsEntry("field", "src").containsEntry("complete", true)
                .containsEntry("values_found", 3);
        assertThat(JsonValues.maps(census.get("values"))).contains(
                Map.of("value", "vpn", "records", 120, "streams", 6, "rare", false),
                Map.of("value", "rare", "records", 1, "streams", 1, "rare", true));
        assertThat((String) result.get("hint")).contains("call record_source_types build='acme-v1' "
                                                         + "feed='ACME-VPN'");
        final Map<String, Object> state = surveyState(result);
        assertThat(JsonValues.listOrEmpty(state.get("streams_read"))).isEmpty();
        assertThat(map(state.get(SurveyDoc.CENSUS))).containsEntry("complete", true)
                .containsEntry(SourceTypeCensus.LOCATED_PROFILED, true)
                .containsEntry(SourceTypeCensus.NOT_PROFILED, 0L);
        assertThat(JsonValues.maps(map(map(map(state.get(SurveyDoc.CENSUS)).get("values")).get("rare"))
                .get("locations"))).containsExactly(Map.of("stream", 4L, "part", 0L, "record", 40L));
        // Profiled before the group is chosen: the candidates' values from their heads, the rare one from its located
        // record; marked so the group's survey replaces them.
        final Map<String, Object> sources = map(state.get("source_types"));
        assertThat(sources).containsEntry("field", "src").containsEntry(SourceTypeProfiles.BEFORE_GROUP, true);
        assertThat(map(sources.get("values"))).containsKeys("vpn", "proxy", "rare");
        assertThat(((Number) map(map(sources.get("values")).get("rare")).get("records")).longValue()).isEqualTo(1);
        Mockito.verify(texts).readRecords(Map.of(4L, Map.of(0, Set.of(40L))));

        // Called again before the group is chosen: nothing more is read, and the source types step is next.
        Mockito.clearInvocations(streamReader);
        final Map<String, Object> again = json(call(build(""), BuildToolCalls.context()));

        assertThat(map(again.get(SurveyDoc.CENSUS))).containsEntry("complete", true);
        Mockito.verify(streamReader, Mockito.never()).readHead(anyLong(), anyInt(), anyInt());
    }

    // An agent passing accept_as_is before anything of the sample is read (the census reads no records for kinds) is
    // set aside and the survey reads on: going ahead with a survey of nothing is no choice to put to the user.
    @Test
    void acceptAsIsBeforeAnythingIsReadIsSetAsideAndTheSurveyReadsOn() {
        hourly(3);
        metas.forEach(meta -> Mockito.when(streamReader.readHead(eq(meta.getId()), anyInt(), anyInt()))
                .thenReturn(new StreamReader.RawHead(aggregated(meta.getId()), false, 1)));
        json(call(build(", \"aggregated\": true"), BuildToolCalls.user(Map.of("answer", "src")).context()));
        final BuildToolCalls.FormUser user = BuildToolCalls.user(Map.of("answer", SurveyFeedTool.ACCEPT));

        final Map<String, Object> result = json(call(build(", \"source_type_field\": \"src\", \"whole_feed\": true, "
                                                           + "\"accept_as_is\": \"true\""), user.context()));

        assertThat(user.shown()).as("no coverage form").isEmpty();
        assertThat(result).doesNotContainKey(SurveyDoc.ACCEPTED);
        assertThat((String) result.get(SurveyFeedTool.ACCEPT_SET_ASIDE_KEY)).startsWith("accept_as_is was set aside: "
                                                                                       + "nothing of the survey had "
                                                                                       + "been read yet");
        assertThat(ids(result.get("streams_read"))).containsExactly(1L, 2L, 3L);
        assertThat(surveyState(result)).doesNotContainKey(SurveyDoc.ACCEPTED);
    }

    // An aggregated feed the user chooses to translate whole is surveyed with no source type scope once the census is
    // done (in the same call), every record of the sample read; values never seen go to the catch-all in processing.
    @Test
    void aFeedChosenWholeIsSurveyedWithNoScopeOnceTheCensusIsDone() {
        hourly(3);
        metas.forEach(meta -> Mockito.when(streamReader.readHead(eq(meta.getId()), anyInt(), anyInt()))
                .thenReturn(new StreamReader.RawHead(aggregated(meta.getId()), false, 1)));

        final Map<String, Object> result = json(call(build(", \"source_type_field\": \"src\", "
                                                           + "\"whole_feed\": true"), BuildToolCalls.context()));

        assertThat(map(result.get(SurveyDoc.CENSUS))).containsEntry("complete", true);
        assertThat(ids(result.get("streams_read"))).containsExactly(1L, 2L, 3L);
        assertThat(((Number) result.get("records_read")).intValue()).isEqualTo(120);
        assertThat(String.valueOf(result.get("kinds"))).contains("vpn_only", "proxy_only");
        assertThat(result).doesNotContainKey("scope");
        final Map<String, Object> state = surveyState(result);
        assertThat(map(state.get("source_types"))).containsKey("whole_feed").doesNotContainKey("scope");
        assertThat(SourceTypeCensus.holdsSurveyBack(state)).isFalse();
    }

    // Another source type field given once every stream of the sample was read surveys the sample again under it, its
    // census first, and says so; the same field given again (in another spelling) changes nothing.
    @Test
    void anotherSourceTypeFieldAfterTheSampleIsAllReadSurveysTheSampleAgainUnderIt() {
        hourly(3);
        metas.forEach(meta -> Mockito.when(streamReader.readHead(eq(meta.getId()), anyInt(), anyInt()))
                .thenReturn(new StreamReader.RawHead(aggregated(meta.getId()), false, 1)));
        json(call(build(", \"source_type_field\": \"src\", \"whole_feed\": true"), BuildToolCalls.context()));

        final Map<String, Object> same = json(call(build(", \"source_type_field\": \"SRC\""),
                BuildToolCalls.context()));
        assertThat(same).doesNotContainKey(SurveyFeedTool.FIELD_CHANGED_KEY);
        assertThat(ids(same.get("streams_read"))).isEmpty();

        final Map<String, Object> switched = json(call(build(", \"source_type_field\": \"stream\""),
                BuildToolCalls.context()));

        assertThat((String) switched.get(SurveyFeedTool.FIELD_CHANGED_KEY))
                .isEqualTo("The source type field changed from 'src' to 'stream': the build's sample is surveyed "
                           + "again under it from the start (the source type census first). The source types "
                           + "counted by the old field, and the group chosen from them, no longer apply: "
                           + "record_source_types lists the new field's source types and the user chooses the "
                           + "build's group again.");
        assertThat(map(switched.get(SurveyDoc.CENSUS))).containsEntry("field", "stream")
                .containsEntry("complete", true);
        final Map<String, Object> sources = map(surveyState(switched).get("source_types"));
        assertThat(sources).containsEntry("field", "stream").doesNotContainKey("whole_feed")
                .doesNotContainKey("scope");
    }

    @Test
    void aSourceTypeFieldIsChangedOnlyByAnotherFieldOrAnswer() {
        final Map<String, Object> held = Map.of("field", "event>appender_ref");
        assertThat(SurveyFeedTool.sourceTypeFieldChanged(null, held)).isFalse();
        assertThat(SurveyFeedTool.sourceTypeFieldChanged(" ", held)).isFalse();
        assertThat(SurveyFeedTool.sourceTypeFieldChanged("event>appender_ref", held)).isFalse();
        assertThat(SurveyFeedTool.sourceTypeFieldChanged("event.appender_ref", held)).isFalse();
        assertThat(SurveyFeedTool.sourceTypeFieldChanged("appender_ref", held)).isFalse();
        assertThat(SurveyFeedTool.sourceTypeFieldChanged("event>logger_name", held)).isTrue();
        assertThat(SurveyFeedTool.sourceTypeFieldChanged("none", held)).isTrue();
        assertThat(SurveyFeedTool.sourceTypeFieldChanged("src", Map.of())).isFalse();
        assertThat(SurveyFeedTool.sourceTypeFieldChanged("src", Map.of("aggregated", false))).isTrue();
        assertThat(SurveyFeedTool.sourceTypeFieldChanged("none", Map.of("aggregated", false))).isFalse();
    }

    // The census carries on across calls: a stream a call's time cut short is read again by the next.
    @Test
    void theCensusCarriesOnAcrossCallsReadingAgainAStreamCutShort() {
        hourly(3);
        metas.forEach(meta -> Mockito.when(streamReader.readHead(eq(meta.getId()), anyInt(), anyInt()))
                .thenReturn(new StreamReader.RawHead(aggregated(meta.getId()), false, 1)));
        final AtomicBoolean slow = new AtomicBoolean(true);
        Mockito.when(streamReader.partCount(3L)).thenReturn(2);
        Mockito.when(streamReader.readHead(eq(3L), anyInt(), anyInt())).thenAnswer(invocation -> {
            if (slow.get() && (int) invocation.getArgument(1) == 0) {
                while (ToolDeadline.remaining().filter(left -> !left.isZero()).isPresent()) {
                    Thread.sleep(10);
                }
            }
            return new StreamReader.RawHead(aggregated(3L), false, 2);
        });
        json(call(build(", \"source_type_field\": \"src\""), BuildToolCalls.context(Duration.ofMillis(500))));
        final Map<String, Object> cut = json(call(build(""), BuildToolCalls.context(Duration.ofMillis(500))));

        assertThat(map(cut.get(SurveyDoc.CENSUS))).containsEntry("complete", false);
        assertThat((String) map(cut.get(SurveyDoc.CENSUS)).get("read")).contains("stream(s) [3] cut short");
        assertThat((String) cut.get("hint")).contains("again to read on");

        slow.set(false);
        final Map<String, Object> read = json(call(build(""), BuildToolCalls.context()));

        assertThat(map(read.get(SurveyDoc.CENSUS))).containsEntry("complete", true);
        assertThat(JsonValues.maps(map(read.get(SurveyDoc.CENSUS)).get("values")))
                .contains(Map.of("value", "vpn", "records", 80, "streams", 3, "rare", false));
    }

    // An aggregated feed's record: its source in "src", each source with fields of its own.
    private static String aggregated(final long stream) {
        final StringBuilder sb = new StringBuilder();
        for (int i = 0; i < 40; i++) {
            final String src = i % 2 == 0
                    ? "vpn"
                    : "proxy";
            sb.append("{\"src\":\"").append(src).append("\",\"").append(src).append("_only\":\"x").append(i)
                    .append("\",\"stream\":").append(stream).append("}\n");
        }
        return sb.toString();
    }

    // `count` streams over 24 hours, each of `rawSize` bytes, their head the given text ('#' the stream's id).
    private void day(final int count, final String rawSize, final String text) {
        final long span = Duration.ofHours(24).toMillis() - 1;
        for (int i = 1; i <= count; i++) {
            final long id = i;
            final Meta meta = Meta.builder().id(id).feedName(FEED).typeName("Raw Events").status(Status.UNLOCKED)
                    .createMs(NEWEST - span + span * (i - 1) / (count - 1)).build();
            metas.add(meta);
            rawSizes.put(id, rawSize);
            Mockito.when(streamReader.meta(id)).thenReturn(meta);
            Mockito.when(streamReader.readHead(eq(id), anyInt(), anyInt()))
                    .thenReturn(new StreamReader.RawHead(text.replace("#", String.valueOf(i)), false, 1));
        }
    }

    // A stream an hour, numbered from the oldest (1) to the newest (count), each of RAW_SIZE bytes.
    private void hourly(final int count) {
        for (int i = 1; i <= count; i++) {
            final long id = i;
            final Meta meta = Meta.builder().id(id).feedName(FEED).typeName("Raw Events").status(Status.UNLOCKED)
                    .createMs(NEWEST - Duration.ofHours(count - i).toMillis()).build();
            metas.add(meta);
            rawSizes.put(id, RAW_SIZE);
            Mockito.when(streamReader.meta(id)).thenReturn(meta);
            Mockito.when(streamReader.readHead(eq(id), anyInt(), anyInt()))
                    .thenReturn(new StreamReader.RawHead("time=2020-03-04T10:00:00Z action=login user=u" + i + "\n",
                            false, 1));
        }
    }

    private void sampling(final int budgetMb, final int maxStreams) {
        Mockito.when(aiConfig.getSampling()).thenReturn(new AiSamplingConfig(null, null, null, budgetMb,
                maxStreams));
    }

    // Whether a stream matches a search: its id and create time terms, and its status; others pass.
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
        if (MetaFields.ID.getFldName().equals(term.getField())) {
            return String.valueOf(meta.getId()).equals(term.getValue());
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

    private static String build(final String more) {
        return "{\"feed\": \"ACME-VPN\", \"build\": \"acme-v1\"" + more + "}";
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

    // The call as an agent following its hint makes it: where the source type field's table comes back first (a
    // client over /mcp), shown, and the call made again with the same arguments for its form.
    private ToolResult call(final String arguments, final ToolCallContext context) {
        final ToolResult result = ShownFirst.execute(tool, BuildToolCalls.call(ToolName.SURVEY_FEED.id(), arguments),
                context);
        if (result.isError() || !result.text().startsWith("{")) {
            return result;
        }
        final Map<?, ?> read = JsonUtil.readValue(result.text(), Map.class);
        if (!"needs_showing".equals(read.get("status"))) {
            return result;
        }
        tablesShown.add(String.valueOf(read.get("table")));
        return ShownFirst.execute(tool, BuildToolCalls.call(ToolName.SURVEY_FEED.id(), arguments), context);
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
