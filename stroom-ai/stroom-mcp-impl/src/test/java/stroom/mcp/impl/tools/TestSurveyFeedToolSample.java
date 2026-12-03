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
import stroom.ai.impl.tools.ToolCallContext;
import stroom.ai.impl.tools.ToolResult;
import stroom.ai.impl.tools.sample.SurveyDoc;
import stroom.ai.impl.tools.streams.StreamReader;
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

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;

/// survey_feed's sample for a build (decided by the user, 2026-12-03): asked on the build's first call (a number of
/// streams spread over the feed's life, or the latest 24 hours, each with a recommended cap), named by the call
/// instead, or cut to the most a sample reads; then kept in the build's record and read call by call.
class TestSurveyFeedToolSample {

    private static final String FEED = "ACME-VPN";
    private static final String BUILD = "acme-v1";
    private static final long NEWEST = Instant.parse("2020-03-04T12:00:00Z").toEpochMilli();
    // Each stream's Raw Size: with a 5 MB budget, 25 streams are recommended.
    private static final String RAW_SIZE = "200000";

    private final BuildWorld world = new BuildWorld();
    private final StreamReader streamReader = Mockito.mock(StreamReader.class);
    private final MetaService metaService = Mockito.mock(MetaService.class);
    private final FeedNames feedNames = Mockito.mock(FeedNames.class);
    private final AiAuditLog auditLog = Mockito.mock(AiAuditLog.class);
    private final AiConfig aiConfig = Mockito.mock(AiConfig.class);
    private final BuildPlan plan = Mockito.mock(BuildPlan.class);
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
        assertThat(user.shown()).singleElement().asString()
                .contains("(1) Streams spread over the feed's life (recommended): 25 of its 50 streams averaging "
                          + "200 KB, about 5 MB",
                        "(2) The latest 24 hours: its 24 streams, about 5 MB",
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
        assertThat((String) result.get("coverage")).isEqualTo("covered: every one of the 25 stream(s) of the "
                                                              + "build's sample (25 streams spread over the feed's "
                                                              + "life) read");
        // Kept in the build's record, with the streams picked; and in the survey's state, without them.
        final Map<String, Object> kept = world.records().surveySample(BUILD, FEED).orElseThrow();
        assertThat(ids(kept.get(SurveySamples.IDS))).containsExactlyElementsOf(read);
        assertThat(map(surveyState(result).get(SurveyDoc.SAMPLE))).containsEntry("reading", 25L)
                .doesNotContainKey(SurveySamples.IDS);

        // A later call reads on through the same sample, unasked.
        final Map<String, Object> again = json(call(build(""), user.context()));

        assertThat(user.shown()).hasSize(1);
        assertThat((String) again.get("coverage")).startsWith("covered: every one of the 25 stream(s) of the "
                                                              + "build's sample");
    }

    @Test
    void theLatestHoursChosenAreReadAndKeptWithTheirEnds() {
        hourly(50);
        final BuildToolCalls.FormUser user = BuildToolCalls.user(Map.of("a1", SurveySamples.PERIOD_OPTION));

        final Map<String, Object> result = json(call(build(""), user.context()));

        assertThat(ids(result.get("streams_read"))).hasSize(24).contains(50L, 27L).doesNotContain(26L);
        assertThat(map(result.get("window"))).containsEntry("streams", 24).containsEntry("left", 0);
        assertThat(map(result.get(SurveyFeedTool.SAMPLE)))
                .containsEntry("chosen", "the 24 hours to the newest stream (2020-03-04T12:00:00.000Z)")
                .containsEntry("to", "2020-03-04T12:00:00.000Z")
                .containsEntry("reading", 24);
        final Map<String, Object> kept = world.records().surveySample(BUILD, FEED).orElseThrow();
        assertThat(kept).containsEntry(SurveySamples.KIND, SurveySamples.PERIOD)
                .containsEntry(SurveySamples.HOURS, 24)
                .doesNotContainKey(SurveySamples.IDS);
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
        assertThat(map(result.get("window"))).containsEntry("streams", 20).containsEntry("streams_in_window", 48);
        assertThat(map(result.get(SurveyFeedTool.SAMPLE)))
                .containsEntry("how", SurveySamples.NAMED)
                .containsEntry("note", "48 streams in the period; 20 read, spread over them");
        assertThat((String) result.get("coverage")).isEqualTo("covered: every one of the 20 stream(s) spread over "
                                                              + "the 48 created in the 48 hours to the newest stream "
                                                              + "(2020-03-04T12:00:00.000Z) read");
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
        assertThat(user.shown()).singleElement().asString()
                .contains("20 of its 50 streams averaging 500 KB (measured: no Raw Size kept), about 10 MB");
        assertThat(ids(result.get("streams_read"))).hasSize(20);
    }

    @Test
    void aFeedOfFewStreamsIsSurveyedAsBeforeWithNoSampleChosen() {
        hourly(15);
        final BuildToolCalls.FormUser user = BuildToolCalls.user(Map.of("a1", SurveySamples.STREAMS_OPTION));

        final Map<String, Object> result = json(call(build(""), user.context()));

        assertThat(user.shown()).isEmpty();
        assertThat(ids(result.get("streams_read"))).hasSize(10);
        assertThat(result).doesNotContainKey(SurveyFeedTool.SAMPLE);
        assertThat(world.records().surveySample(BUILD, FEED)).isEmpty();
    }

    @Test
    void theBuildsOwnFeedIsReadAsItIsButAnotherBuildsFeedHasItsSampleChosen() {
        hourly(50);
        final BuildToolCalls.FormUser user = BuildToolCalls.user(Map.of("a1", SurveySamples.STREAMS_OPTION));
        Mockito.when(feedNames.feedsNamed(FEED)).thenReturn(List.of(world.inBuild(BUILD, FeedDoc.TYPE, FEED,
                "feed-1")));

        final Map<String, Object> own = json(call(build(""), user.context()));

        assertThat(user.shown()).isEmpty();
        assertThat(own).doesNotContainKey(SurveyFeedTool.SAMPLE);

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

    private ToolResult call(final String arguments, final ToolCallContext context) {
        final ToolCall call = BuildToolCalls.call(SurveyFeedTool.NAME, arguments);
        return tool.execute(call, context);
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
