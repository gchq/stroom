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
import stroom.ai.impl.AiWorkspaceConfig;
import stroom.ai.impl.tools.JsonValues;
import stroom.ai.impl.tools.SessionLimits;
import stroom.ai.impl.tools.ToolCall;
import stroom.ai.impl.tools.ToolCallContext;
import stroom.ai.impl.tools.ToolCaller;
import stroom.ai.impl.tools.ToolName;
import stroom.ai.impl.tools.ToolRefusal;
import stroom.ai.impl.tools.ToolResult;
import stroom.ai.impl.tools.ToolSession;
import stroom.ai.impl.tools.UserQuestions;
import stroom.ai.impl.tools.sample.FeedSampling;
import stroom.ai.impl.tools.sample.RecordStream;
import stroom.ai.impl.tools.sample.SampleProfiler;
import stroom.ai.impl.tools.sample.Shapes;
import stroom.ai.impl.tools.sample.SourceTypeFields;
import stroom.ai.impl.tools.sample.SourceTypeRows;
import stroom.ai.impl.tools.sample.SourceTypeScope;
import stroom.ai.impl.tools.sample.SurveyDoc;
import stroom.ai.impl.tools.streams.StreamReader;
import stroom.ai.impl.workspace.ToolDeadline;
import stroom.ai.impl.workspace.ToolTimeoutException;
import stroom.ai.shared.AiToolCategory;
import stroom.docref.DocRef;
import stroom.documentation.shared.DocumentationDoc;
import stroom.feed.shared.FeedDoc;
import stroom.meta.shared.Meta;
import stroom.meta.shared.MetaRow;
import stroom.meta.shared.Status;
import stroom.security.api.SecurityContext;
import stroom.util.json.JsonUtil;
import stroom.util.shared.ResultPage;
import stroom.util.time.StroomDuration;

import io.modelcontextprotocol.spec.McpSchema.ElicitResult;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;

import java.time.Duration;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.function.Supplier;
import java.util.stream.Collectors;
import java.util.stream.IntStream;
import java.util.stream.LongStream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowable;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;

/// survey_feed, the tool, and the progress it reports.
class TestSurveyFeedTool {

    private static final String JSON_LINES = "{\"a\": 1}\n{\"a\": 2}\n";

    private final BuildWorld world = new BuildWorld();
    private final StreamReader streamReader = Mockito.mock(StreamReader.class);
    private final FeedNames feedNames = Mockito.mock(FeedNames.class);
    private final SecurityContext securityContext = Mockito.mock(SecurityContext.class);
    private final AiAuditLog auditLog = Mockito.mock(AiAuditLog.class);
    private final Consent consent = new Consent(() -> auditLog);
    private static final String PAST_SOURCE_FORM = "Past the source type field form";
    // The source type field tables shown to a client over /mcp before their forms (call), in order.
    private final List<String> tablesShown = new ArrayList<>();
    // The plan's next step isn't what these tests are about: the result as the survey gave it.
    private final BuildPlan plan = Mockito.mock(BuildPlan.class);
    private final SourceTypeRegistries registries = besideFeed();
    private final SurveyFeedTool tool = new SurveyFeedTool(streamReader, feedNames, world.guard(),
            new SurveyDocuments(world.guard(), world.documentAccess, new DocumentWrites(world.documentAccess)), consent,
            new FewerStreams(securityContext),
            world.documentAccess, auditLog, registries, world::records, () -> plan,
            AiConfig::new, Mockito.mock(SecurityContext.class));

    TestSurveyFeedTool() {
        Mockito.when(plan.withNext(any(), any(), any())).thenAnswer(invocation -> invocation.getArgument(2));
        Mockito.when(world.documentAccess.canViewData()).thenReturn(true);
        Mockito.when(feedNames.resolve(anyString(), anyString(), any(), any()))
                .thenAnswer(invocation -> invocation.getArgument(0));
        Mockito.when(streamReader.find(any(), anyInt(), anyBoolean())).thenReturn(ResultPage.empty());
    }

    @Test
    void theValuesNamingTheKindOfEventAreCountedOverEveryShape() {
        // Counted here, so that a 790 KB survey whose shapes are combinations of x-type and x-action needn't be
        // regrouped by them with jq.
        final List<Map<String, Object>> found = List.of(
                Map.of("signature", "row:x-type=nspolicy, x-action=allow", "count", 70L),
                Map.of("signature", "row:x-type=nspolicy, x-action=block", "count", 20L),
                Map.of("signature", "row:x-type=connection, x-action=allow", "count", 10L),
                Map.of("signature", "ts,user,event | event=login", "count", 5L),
                Map.of("signature", "kv:action=login, result=ok", "count", 3L),
                Map.of("signature", "text:sshd|Accepted password for <*>", "count", 9L),
                Map.of("signature", "cef:Acme|Door|1|100", "count", 4L));

        final Map<String, Map<String, Long>> kinds = SurveyFeedTool.kinds(found);

        assertThat(kinds.keySet()).containsExactly("x-type", "x-action", "event", "action", "result");
        assertThat(kinds.get("x-type")).containsExactly(Map.entry("nspolicy", 90L), Map.entry("connection", 10L));
        assertThat(kinds.get("x-action")).containsExactly(Map.entry("allow", 80L), Map.entry("block", 20L));
        assertThat(kinds.get("event")).containsExactly(Map.entry("login", 5L));
    }

    @Test
    void everyValueOfAKindFieldIsCountedNotOnlyTheCommonest() {
        // 25 values of a kind field kept must not drop the rarer ones unsaid.
        assertThat(SurveyFeedTool.kinds(loggers(40)).get("logger")).hasSize(40);
    }

    @Test
    void aMessageSignedAfterAStructuredRecordsNamingPairsIsNotAKindValue() {
        final List<Map<String, Object>> found = List.of(Map.of("signature",
                "event,message | event=login > message: kv:type=LOGIN", "count", 2L));

        assertThat(SurveyFeedTool.kinds(found).get("event")).containsOnlyKeys("login");
    }

    @Test
    void aKindFieldOfMoreValuesThanShownSaysHowManyAndWhereTheRestAre() {
        final Map<String, Object> result = new LinkedHashMap<>();

        SurveyFeedTool.putKinds(result, SurveyFeedTool.kinds(loggers(140)), true);

        final Map<String, Object> logger = kindsMap(kindsMap(result.get("kind_values")).get("logger"));
        assertThat(logger).containsEntry("distinct", 140).containsEntry("left_out", 40);
        assertThat(kindsMap(logger.get("values"))).hasSize(SurveyFeedTool.MAX_KIND_VALUES)
                .containsEntry("com.example.Component0", 200L).doesNotContainKey("com.example.Component100");
        assertThat(result.get("kind_values_full_list")).asString().contains("Kind values");
        assertThat((List<?>) result.get("kind_values_warnings")).singleElement().isEqualTo(
                "logger: 100 of 140 values shown (the rest are in the survey doc). Rare kinds may be among those "
                + "not shown: read the full list before proposing event types.");
    }

    @Test
    void withoutABuildTheRestOfAKindFieldsValuesAreSaidNotKept() {
        final Map<String, Object> result = new LinkedHashMap<>();

        SurveyFeedTool.putKinds(result, SurveyFeedTool.kinds(loggers(101)), false);

        assertThat(result).doesNotContainKey("kind_values_full_list");
        assertThat((List<?>) result.get("kind_values_warnings")).singleElement().asString()
                .startsWith("logger: 100 of 101 values shown (the rest aren't kept: survey with a build");
    }

    @Test
    void aKindFieldOfNoMoreValuesThanShownHasNoWarning() {
        final Map<String, Object> result = new LinkedHashMap<>();

        SurveyFeedTool.putKinds(result, SurveyFeedTool.kinds(loggers(100)), true);

        assertThat(kindsMap(kindsMap(result.get("kind_values")).get("logger"))).containsEntry("left_out", 0);
        assertThat(result).doesNotContainKey("kind_values_warnings");
    }

    @Test
    void moreKindFieldsThanShownAreNamedForTheUserOrKindField() {
        final List<Map<String, Object>> found = List.of(Map.of("signature",
                "a,b,c,d,e,f,g | a=1, b=2, c=3, d=4, e=5, f=6, g=7", "count", 3L));
        final Map<String, Object> result = new LinkedHashMap<>();

        SurveyFeedTool.putKinds(result, SurveyFeedTool.kinds(found), true);

        assertThat(kindsMap(result.get("kind_values")).keySet()).containsExactly("a", "b", "c", "d", "e");
        assertThat((List<?>) result.get("kind_values_warnings")).singleElement().asString()
                .contains("not shown: f, g", "kind_field");
    }

    @Test
    void noKindFieldsPutsNoKinds() {
        final Map<String, Object> result = new LinkedHashMap<>();

        SurveyFeedTool.putKinds(result, SurveyFeedTool.kinds(List.of(Map.of("signature", "text:x|y", "count", 1L))),
                true);

        assertThat(result).isEmpty();
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> kindsMap(final Object value) {
        return (Map<String, Object>) value;
    }

    // Shapes of one kind field, logger, of `count` values, the first the commonest.
    private static List<Map<String, Object>> loggers(final int count) {
        final List<Map<String, Object>> found = new ArrayList<>();
        for (int i = 0; i < count; i++) {
            found.add(Map.of("signature", "level,logger,message | logger=com.example.Component" + i,
                    "count", 200L - i));
        }
        return found;
    }

    @Test
    void fewerStreamsThanTheDefaultAreTheUsersToConfirmOnce() {
        // An agent may survey a live feed 3 streams at a time until the user asks for a larger sample. A number the
        // user gives is still theirs: fewer is confirmed in a form, then not asked again for that feed.
        feedHoldsMany();
        // Without a form, the user can't confirm it: nothing is read.
        assertThat(call("{\"feed\": \"ACME-VPN\", \"max_streams\": 3}", BuildToolCalls.context()).text())
                .startsWith("Not done: Survey feed 'ACME-VPN' only 3 stream(s) a call (the default is 10).");
        Mockito.verify(streamReader, Mockito.never()).readHead(anyLong(), anyInt(), anyInt());

        final BuildToolCalls.FormUser user = BuildToolCalls.user(Map.of("value", true));
        final ToolResult agreed = call("{\"feed\": \"ACME-VPN\", \"max_streams\": 3}", user.context());
        assertThat(agreed.text()).isEqualTo("No Raw Events streams in feed 'ACME-VPN'");
        assertThat(user.shown()).singleElement().asString()
                .contains("only 3 stream(s) a call (the default is 10)");
        // Agreed: not asked again.
        assertThat(call("{\"feed\": \"ACME-VPN\", \"max_streams\": 3}", user.context()).text())
                .isEqualTo("No Raw Events streams in feed 'ACME-VPN'");
        assertThat(user.shown()).hasSize(1);
        call("{\"feed\": \"ACME-VPN\", \"max_streams\": 2}", user.context());
        assertThat(user.shown()).hasSize(2);
    }

    @Test
    void fewerStreamsAreNotAskedAboutWhenTheFeedHoldsNoMoreThanThoseLeftUndeleted() {
        // A feed of 2 streams surveyed 2 a call is not put to the user ("only 2 stream(s) a call, the default is 10"),
        // its 4 deleted streams not counted as more to read.
        Mockito.when(streamReader.find(any(), anyInt(), anyBoolean())).thenAnswer(find -> {
            final int limit = find.getArgument(1);
            if (limit != 3) {
                // The survey's own reading: nothing more is needed here.
                return ResultPage.empty();
            }
            // Whether the feed holds more than 2: only with its deleted streams counted (the search keeps the
            // streams there to read, Unlocked).
            final int held = String.valueOf((Object) find.getArgument(0)).contains("Unlocked")
                    ? 2
                    : 6;
            return new ResultPage<>(IntStream.range(0, Math.min(held, limit))
                    .mapToObj(n -> new MetaRow(meta(100 + n, "ACME-VPN", 0), null, Map.of()))
                    .toList());
        });

        // Without a form a fewer-streams survey is refused; with 2 left undeleted there is nothing to agree to.
        assertThat(call("{\"feed\": \"ACME-VPN\", \"max_streams\": 2}", BuildToolCalls.context()).text())
                .isEqualTo("No Raw Events streams in feed 'ACME-VPN'");
    }

    @Test
    void theDefaultOrALargerSampleIsNotAskedAbout() {
        for (final int count : List.of(10, 40)) {
            assertThat(call("{\"feed\": \"ACME-VPN\", \"max_streams\": " + count + "}").text())
                    .isEqualTo("No Raw Events streams in feed 'ACME-VPN'");
        }
    }

    @Test
    void aSamplesStreamsGivenByIdAreNotAskedAbout() {
        sampleFeedInABuild();
        stream(7, "ACME-VPN", 0, JSON_LINES, false);

        final Map<String, Object> result = json(call("{\"stream_ids\": [7], \"max_streams\": 1}"));

        assertThat(result.get("streams_read")).isEqualTo(List.of(7));
        assertThat(result.get("coverage")).isEqualTo("all 1 given stream(s) read whole: these are the kinds of event "
                                                     + "the sample holds");
    }

    @Test
    void aSampleReadWholeIsNotSaidToHaveAddedNoNewKinds() {
        // A sample read whole, every kind new: the hint must not say "The last streams read added no new kinds of
        // event".
        sampleFeedInABuild();
        stream(7, "ACME-VPN", 0, JSON_LINES, false);

        final Map<String, Object> result = json(call("{\"stream_ids\": [7], \"max_streams\": 1}"));

        assertThat(result.get("saturated")).isEqualTo(true);
        assertThat((String) result.get("hint")).contains("Every stream of the sample was read")
                .doesNotContain("added no new kinds");
    }

    @Test
    void recordFieldsThatAreOneNameOnceWhiteSpaceIsNormalisedAreNoted() {
        // The survey says which fields clash; the draft asks rename or stop.
        sampleFeedInABuild();
        stream(7, "ACME-VPN", 0, "time,Host Name, Host Name ,User  Id,User Id\n"
                                 + "2026-10-01T10:00:00Z,web01,web02,alice,a1\n"
                                 + "2026-10-01T10:01:00Z,web03,web04,bob,b1\n", false);

        final Map<String, Object> result = json(call("{\"stream_ids\": [7], \"max_streams\": 1}"));

        assertThat(result.get(SurveyFeedTool.NAME_CLASHES)).isEqualTo(
                "Record fields ['Host Name', ' Host Name '] are one name, 'Host Name', once white space is "
                + "normalised; ['User Id', 'User  Id'] are one name, 'User Id'. The draft asks the user to "
                + "rename one of each, or stop.");
    }

    @Test
    void jsonKeysThatAreOneNameOnceWhiteSpaceIsNormalisedAreNoted() {
        sampleFeedInABuild();
        stream(7, "ACME-VPN", 0, "{\"user\": \"alice\", \"user \": \"a1\", \"device info\": {\"host  name\": \"h\", "
                                 + "\"host name\": \"g\"}}\n{\"user\": \"bob\", \"user \": \"b1\"}\n", false);

        final Map<String, Object> result = json(call("{\"stream_ids\": [7], \"max_streams\": 1}"));

        assertThat(result.get(SurveyFeedTool.NAME_CLASHES)).isEqualTo(
                "Record fields ['user', 'user '] are one name, 'user', once white space is normalised; "
                + "['device info.host name', 'device info.host  name'] are one name, 'device info.host name'. The "
                + "draft asks the user to rename one of each, or stop.");
    }

    @Test
    void fieldsSpacedOrPaddedButNotClashingAreNotNoted() {
        sampleFeedInABuild();
        stream(7, "ACME-VPN", 0, "time, Host Name ,User  Id\n2026-10-01T10:00:00Z,web01,alice\n"
                                 + "2026-10-01T10:01:00Z,web03,bob\n", false);

        final Map<String, Object> result = json(call("{\"stream_ids\": [7], \"max_streams\": 1}"));

        assertThat(result).doesNotContainKey(SurveyFeedTool.NAME_CLASHES);
    }

    @Test
    void aPartCutAtItsHeadIsReadInWindowsToItsEndTheirRecordsWhereTheyAre() {
        // Not only the first 5,000,000 characters of a 160 MB part are surveyed: the kinds of event further in would
        // otherwise be found only once the feed was processed, and the coverage would say to survey again at the size
        // just read.
        sampleFeedInABuild();
        final String header = "time,user,action";
        stream(7, "ACME-VPN", 0, header + "\n2026-10-01T10:00:00Z,alice,login\n2026-10-01T10:01:00Z,bob,login\n",
                true);
        Mockito.when(streamReader.readWindows(eq(7L), eq(0), anyLong(), anyInt(), anyInt())).thenReturn(List.of(
                new StreamReader.Window("2026-10-01T12:00:00Z,carol,login\n", 5_001, 4_000_000),
                new StreamReader.Window("2026-10-01T23:00:00Z,dave,login\n2026-10-01T23:01:00Z,erin,useralert\n",
                        9_998, 8_000_000)));

        final Map<String, Object> result = json(call("{\"stream_ids\": [7], \"max_streams\": 1, "
                                                     + "\"max_chars_per_stream\": 5000000}"));

        assertThat(result.get("records_read")).isEqualTo(5);
        assertThat((List<Map<String, Object>>) result.get("per_stream")).singleElement()
                .satisfies(stream -> assertThat(stream).containsEntry("windows", 2).containsEntry("head_only", true));
        // The kind only in the tail, at its own record (line 9,999 of the part, after the header).
        assertThat(String.valueOf(result.get("kinds"))).contains("useralert");
        assertThat((List<Map<String, Object>>) result.get("locations"))
                .anySatisfy(location -> assertThat(((Number) location.get("record")).longValue()).isEqualTo(9_998L));
        // Read in part, and the client shows no forms: the agent asks the user whether to read deeper.
        assertThat((String) result.get("coverage")).startsWith("NOT COVERED: 1 part(s) read only in part")
                .doesNotContain("max_chars_per_stream=5000000");
        assertThat((String) result.get("hint")).contains("ask the user in the chat whether to read these parts "
                                                         + "deeper", "read_deeper=");
    }

    @Test
    void quotedValuesOverSeveralLinesAreSaidToNeedQuotedNewlines() {
        // A Data Splitter built from the first lines alone, which hold none, would have processing split each such
        // record into pieces, the first translated with fields missing.
        sampleFeedInABuild();
        stream(7, "ACME-VPN", 0, "time,user,reason\n2026-10-01T10:00:00Z,alice,ok\n"
                                 + "2026-10-01T10:01:00Z,bob,\"Approved.\nTicket CHG-1\"\n"
                                 + "2026-10-01T10:02:00Z,carol,ok\n", false);
        stream(8, "ACME-VPN", 0, "time,user,reason\n2026-10-01T11:00:00Z,dave,ok\n", false);

        final Map<String, Object> result = json(call("{\"stream_ids\": [7, 8], \"max_streams\": 2}"));

        assertThat(result.get("records_read")).as("the record over two lines read as one").isEqualTo(4);
        assertThat((String) result.get("quoted_newlines")).startsWith("Some quoted values in streams [7] run over "
                                                                     + "several lines.")
                .contains("quoted_newlines=true");
        stream(9, "ACME-VPN", 0, "time,user,reason\n2026-10-01T12:00:00Z,erin,ok\n", false);
        assertThat(json(call("{\"stream_ids\": [9], \"max_streams\": 1}"))).doesNotContainKey("quoted_newlines");
    }

    @Test
    @SuppressWarnings("unchecked")
    void aBuildsSurveyRecordsTheSentinelFirstChosenAndWarnsOfAStreamHoldingIt() {
        // One sentinel per build: stream 7's values hold ␀, so its NULs read as ␁, and stream 8 and every later read of
        // the build's feed read them so too; a later stream whose values hold ␁ is said, not read with another.
        sampleFeedInABuild();
        stream(7, "ACME-VPN", 0, nulFields().replace("floor 2", "floor ␀ 2"), false);
        stream(8, "ACME-VPN", 1, nulFields(), false);
        stream(9, "ACME-VPN", 2, nulFields().replace("floor 2", "floor ␁ 2"), false);

        final Map<String, Object> first = json(call("{\"stream_ids\": [7, 8], \"max_streams\": 2, "
                                                    + "\"build\": \"acme-v1\"}"));
        final Map<String, Object> later = json(call("{\"stream_ids\": [9], \"max_streams\": 1, "
                                                    + "\"build\": \"acme-v1\"}"));

        assertThat(first).doesNotContainKey("sentinel_warnings");
        assertThat(world.records().separatorSentinels("acme-v1")).containsExactly(Map.entry(0x00, 0x2401));
        assertThat((List<String>) later.get("sentinel_warnings")).singleElement().satisfies(warning ->
                assertThat(warning).startsWith("stream 9: its values hold ␁ (U+2401)").contains("ask the user"));
        assertThat(world.records().separatorSentinels("acme-v1")).containsExactly(Map.entry(0x00, 0x2401));
    }

    private static String nulFields() {
        return String.join("\n",
                "2026-11-30 10:00:01\u0000alice smith\u0000LOGIN\u0000Head office, floor 2",
                "2026-11-30 10:05:12\u0000bob jones\u0000PAY RUN\u0000Batch #42 (approved)",
                "2026-11-30 10:07:40\u0000carol white\u0000LOGOUT\u0000Head office, floor 2",
                "2026-11-30 10:09:03\u0000dan brown\u0000EXPORT\u0000Ledger: Q4 draft") + "\n";
    }

    @Test
    void aFewOfAnExistingFeedsStreamsByIdAreTheUsersToConfirm() {
        // An existing feed onboarded from 5 streams, given by id, so not asked about.
        final DocRef existing = new DocRef(FeedDoc.TYPE, "feed-0", "ACME-VPN");
        Mockito.when(feedNames.feedsNamed("ACME-VPN")).thenReturn(List.of(existing));
        for (int id = 1; id <= 5; id++) {
            stream(id, "ACME-VPN", 0, "{\"a\": 1}\n", false);
        }
        feedHoldsMany();
        final BuildToolCalls.FormUser user = BuildToolCalls.declining();
        call("{\"stream_ids\": [1, 2, 3, 4, 5]}", user.context());
        assertThat(user.shown()).singleElement().asString().contains("only 5 stream(s) a call");

        // A sample uploaded to a build's feed is read as it is.
        sampleFeedInABuild();
        assertThat(json(call("{\"stream_ids\": [1, 2, 3, 4, 5]}")).get("streams_read"))
                .isEqualTo(List.of(1, 2, 3, 4, 5));
    }

    @Test
    void aFeedOfNoMoreStreamsThanGivenIsNotAskedAbout() {
        // A feed of one stream: the user isn't asked to agree to survey only that one, which would be no choice at all.
        final DocRef existing = new DocRef(FeedDoc.TYPE, "feed-0", "ACME-VPN");
        Mockito.when(feedNames.feedsNamed("ACME-VPN")).thenReturn(List.of(existing));
        final Meta only = stream(1, "ACME-VPN", 0, "{\"a\": 1}\n", false);
        Mockito.when(streamReader.find(any(), anyInt(), anyBoolean()))
                .thenReturn(new ResultPage<>(List.of(new MetaRow(only, null, Map.of()))));
        final BuildToolCalls.FormUser user = BuildToolCalls.declining();

        assertThat(json(call("{\"stream_ids\": [1]}", user.context())).get("streams_read")).isEqualTo(List.of(1));
        assertThat(user.shown()).isEmpty();
    }

    @Test
    void aStreamNamedByIdIsSurveyedThroughEveryPart() {
        // A feed's five latest streams uploaded again as one stream of five parts must be surveyed through more than
        // three, or the kinds of event only in the last two are never seen.
        final Meta meta = meta(9, "ACME", 1_760_000_000_000L);
        Mockito.when(streamReader.meta(9L)).thenReturn(meta);
        Mockito.when(streamReader.readHead(eq(9L), anyInt(), anyInt())).thenAnswer(invocation ->
                new StreamReader.RawHead("{\"action\": \"a" + invocation.getArgument(1) + "\"}\n", false, 5));

        final Map<String, Object> result = json(call("{\"stream_ids\": [9]}"));

        for (int part = 0; part < 5; part++) {
            Mockito.verify(streamReader).readHead(eq(9L), eq(part), anyInt());
        }
        final Map<?, ?> read = (Map<?, ?>) ((List<?>) result.get("per_stream")).getFirst();
        assertThat(read.get("parts")).isEqualTo(5);
        assertThat(read.get("head_only")).isEqualTo(false);
    }

    @Test
    void aFeedsLastStreamsAreReadWholeAndOneReadOnlyInPartIsNotCovered() {
        // A one-stream feed read to its 334th record of 1,000 must not be "covered: every stream in the feed has been
        // read", saturated, leaving the agent to find the other 666 records only through read_stream.
        final String records = IntStream.range(0, 3)
                .mapToObj(i -> "{\"action\": \"a" + i + "\"}\n")
                .collect(Collectors.joining());
        final Meta meta = stream(15911122, "SecretServer", 1_760_000_000_000L, records, true);
        Mockito.when(streamReader.find(any(), anyInt(), anyBoolean()))
                .thenReturn(new ResultPage<>(List.of(new MetaRow(meta, null, Map.of()))));

        final Map<String, Object> result = json(call("{\"feed\": \"SecretServer\"}"));

        // The feed's last stream: read whole where it can be.
        Mockito.verify(streamReader).readHead(15911122L, 0, AiSamplingConfig.DEFAULT_MAX_CHARS_PER_STREAM);
        assertThat(result.get("saturated")).isEqualTo(false);
        assertThat(((Map<?, ?>) ((List<?>) result.get("per_stream")).getFirst()).get("head_only")).isEqualTo(true);
        assertThat(String.valueOf(result.get("coverage")))
                .startsWith("NOT COVERED: 1 part(s) read only in part: [stream 15911122 part 1");

        stream(15911122, "SecretServer", 1_760_000_000_000L, records, false);
        final Map<String, Object> whole = json(call("{\"feed\": \"SecretServer\"}"));
        assertThat(whole.get("saturated")).isEqualTo(true);
        assertThat(whole.get("coverage")).isEqualTo("covered: every stream in the feed has been read whole");
    }

    @Test
    void inTheChatThePartsReadOnlyInPartAreShownAboveAShortForm() {
        // Form wording short, each part in the chat before the form.
        sampleFeedInABuild();
        stream(7, "ACME-VPN", 0, logins(10), true);
        Mockito.when(streamReader.partSize(7L, 0)).thenReturn(30_000L);
        Mockito.when(streamReader.rawRecords(eq(7L), eq(0), any(), anyBoolean(), eq(8L), anyInt(), anyInt()))
                .thenReturn(new RecordStream.Read(null, List.of(
                        "time=2026-10-01T11:00:00Z action=login user=u4",
                        "time=2026-10-01T23:59:00Z action=csrf_block user=u5"), 10, true, false, false));
        final BuildToolCalls.FormUser user = BuildToolCalls.user(Map.of("answer", "Read to the end"))
                .showingTables();

        final Map<String, Object> result = json(call("{\"stream_ids\": [7], \"max_streams\": 1, "
                                                     + "\"max_records_per_stream\": 10, \"build\": \"acme-v1\"}",
                user.chatContext()));

        assertThat(user.shown()).containsExactly("Survey of feed 'ACME-VPN': 1 part(s) read only in part (shown "
                                                 + "above). Kinds of event further in are only found by reading "
                                                 + "deeper.");
        assertThat(user.chat()).hasSize(2);
        assertThat(user.chat().getFirst()).startsWith("table: Parts of feed 'ACME-VPN' the survey read only in part:")
                .contains("| 7 | 1 | 8 | ");
        assertThat(result.get("saturated")).isEqualTo(true);
    }

    @Test
    void inTheChatTheStreamsTooBigToReadFurtherAreShownAboveAShortForm() {
        // Form wording short, each stream in the chat before the form.
        sampleFeedInABuild();
        final Meta meta = meta(7, "ACME-VPN", 0);
        Mockito.when(streamReader.meta(7L)).thenReturn(meta);
        Mockito.when(streamReader.readHead(eq(7L), anyInt(), anyInt()))
                .thenReturn(new StreamReader.RawHead(logins(3), false, 25));
        final BuildToolCalls.FormUser user = BuildToolCalls.user(Map.of("answer", SurveyFeedTool.STOP_THERE))
                .showingTables();

        final Map<String, Object> stopped = json(call("{\"stream_ids\": [7], \"max_streams\": 1, \"build\": "
                                                      + "\"acme-v1\"}", user.chatContext()));

        assertThat(stopped).containsEntry("saturated", true).containsEntry(SurveyDoc.STOPPED_STREAMS, List.of(7));
        final String question = "The survey read only part of 1 stream(s), too big to read whole in one go (shown "
                                + "above). Kinds of event that only appear later in them haven't been seen.";
        assertThat(user.shown()).containsExactly(question);
        assertThat(user.chat()).containsExactly("table: The survey read only part of these streams, too big to read "
                                                + "whole in one go:\n\n- **Stream 7:** 60 records from parts 0, 1, 2, "
                                                + "3, 5, 6, …, 18, 20, 21, 22 and 24; it has 25 parts, more than a "
                                                + "call "
                                                + "reads (20), so 20 were read, spread through it from its first "
                                                + "to its last.", "form: "
                                                                                                    + question);
    }

    @Test
    void aPartReadOnlyInPartIsReadDeeperAsTheUserSaysFindingKindsFurtherIn() {
        // A 25,000-record stream surveyed to its 10,000th record would leave its two rarest kinds, near its end, never
        // seen nor classified. The user is asked whether to read deeper, and how far.
        sampleFeedInABuild();
        stream(7, "ACME-VPN", 0, logins(10), true);
        Mockito.when(streamReader.partSize(7L, 0)).thenReturn(30_000L);
        // The first 8 read in order (the windows a quarter of the 10); read on from the 9th.
        Mockito.when(streamReader.rawRecords(eq(7L), eq(0), any(), anyBoolean(), eq(8L), anyInt(), anyInt()))
                .thenReturn(new RecordStream.Read(null, List.of(
                        "time=2026-10-01T11:00:00Z action=login user=u4",
                        "time=2026-10-01T23:59:00Z action=csrf_block user=u5"), 10, true, false, false));
        final BuildToolCalls.FormUser user = BuildToolCalls.user(Map.of("answer", "Read to the end"));

        final Map<String, Object> result = json(call("{\"stream_ids\": [7], \"max_streams\": 1, "
                                                     + "\"max_records_per_stream\": 10, \"build\": \"acme-v1\"}",
                user.context()));

        // Asked in a short form, how far each part was read and the choices.
        assertThat(user.shown()).singleElement().asString().startsWith("Survey of feed 'ACME-VPN': 1 part(s) read "
                                                                      + "only in part (shown above).");
        assertThat(user.seen()).singleElement().asString().contains("| 7 | 1 | 8 | 638 |");
        // Read on from where it stopped: the rare kind further in found; the part read whole, so covered.
        assertThat(String.valueOf(result.get("kinds"))).contains("csrf_block");
        assertThat(result.get("records_read")).isEqualTo(10);
        assertThat((List<Map<String, Object>>) result.get(SurveyDepth.DEPTH)).singleElement().satisfies(part ->
                assertThat(part).containsEntry("whole", true).containsEntry("records_read", 10).containsEntry(
                        "choice", "-1"));
        assertThat(result.get("saturated")).isEqualTo(true);
        assertThat(result.get("coverage")).isEqualTo("covered: every part read to its end");
    }

    // A stream read to its 8th record, then (the user choosing to read to the end) deeper to its 10th, is "covered:
    // every part read to its end" with records_read 10, and its per_stream entry must not still say 8 records, read
    // only in part (head_only), nor be among the streams read in part.
    @Test
    @SuppressWarnings("unchecked")
    void aStreamReadDeeperIsCountedAsReadInItsPerStreamEntry() {
        sampleFeedInABuild();
        stream(7, "ACME-VPN", 0, logins(10), true);
        Mockito.when(streamReader.partSize(7L, 0)).thenReturn(30_000L);
        Mockito.when(streamReader.rawRecords(eq(7L), eq(0), any(), anyBoolean(), eq(8L), anyInt(), anyInt()))
                .thenReturn(new RecordStream.Read(null, List.of(
                        "time=2026-10-01T11:00:00Z action=login user=u4",
                        "time=2026-10-01T23:59:00Z action=csrf_block user=u5"), 10, true, false, false));
        final BuildToolCalls.FormUser user = BuildToolCalls.user(Map.of("answer", "Read to the end"));

        final Map<String, Object> result = json(call("{\"stream_ids\": [7], \"max_streams\": 1, "
                                                     + "\"max_records_per_stream\": 10, \"build\": \"acme-v1\"}",
                user.context()));

        assertThat(result.get("coverage")).isEqualTo("covered: every part read to its end");
        assertThat(result.get("records_read")).isEqualTo(10);
        assertThat(result).as("streams said read in part, of a survey covered to every part's end")
                .doesNotContainKey(SurveyDoc.STREAMS_IN_PART);
        final List<Map<String, Object>> perStream = (List<Map<String, Object>>) result.get("per_stream");
        assertThat(perStream).filteredOn(entry -> entry.containsKey("records")).singleElement()
                .satisfies(entry -> {
                    assertThat(entry.get("records")).as("per_stream records vs records_read").isEqualTo(10);
                    assertThat(entry.get("head_only")).as("per_stream head_only of a part read to its end")
                            .isEqualTo(false);
                });
    }

    @Test
    void theUserChoosingToStopSettlesTheCoverageAndIsntAskedAgain() {
        sampleFeedInABuild();
        stream(7, "ACME-VPN", 0, logins(10), true);
        Mockito.when(streamReader.partSize(7L, 0)).thenReturn(40_000L);
        final BuildToolCalls.FormUser user = BuildToolCalls.user(Map.of("answer", SurveyDepth.STOP_HERE));
        final String arguments = "{\"stream_ids\": [7], \"max_streams\": 1, \"max_records_per_stream\": 10, "
                                 + "\"build\": \"acme-v1\"}";

        final Map<String, Object> result = json(call(arguments, user.context()));

        assertThat(result.get("saturated")).isEqualTo(true);
        assertThat((String) result.get("coverage")).startsWith("covered as far as the user chose: [stream 7 part 1 "
                                                               + "read to 8 of about")
                .endsWith("they chose to stop there");
        Mockito.verify(streamReader, Mockito.never()).rawRecords(anyLong(), anyInt(), any(), anyBoolean(),
                anyLong(), anyInt(), anyInt());
        // Kept in the build's survey doc: surveyed again, not asked again.
        json(call(arguments, user.context()));
        assertThat(user.shown()).hasSize(1);
    }

    @Test
    void withoutFormsTheUsersAnswerFromTheChatIsGivenAsReadDeeper() {
        sampleFeedInABuild();
        stream(7, "ACME-VPN", 0, logins(10), true);
        Mockito.when(streamReader.rawRecords(eq(7L), eq(0), any(), anyBoolean(), eq(8L), anyInt(), anyInt()))
                .thenReturn(new RecordStream.Read(null, List.of("time=2026-10-01T11:00:00Z action=purge user=u2"), 9,
                        true, false, false));

        final Map<String, Object> result = json(call("{\"stream_ids\": [7], \"max_streams\": 1, "
                                                     + "\"max_records_per_stream\": 10, \"read_deeper\": \"another "
                                                     + "5,000\"}"));

        assertThat(String.valueOf(result.get("kinds"))).contains("purge");
        assertThat((List<Map<String, Object>>) result.get(SurveyDepth.DEPTH)).singleElement().satisfies(part ->
                assertThat(part).containsEntry("choice", "5008").containsEntry("records_read", 9));
    }

    @Test
    void eachPartOfAStreamHasItsOwnBudget() {
        // A source can write different data to different parts, so a budget shared by the parts could miss kinds of
        // event in the later ones.
        final Meta meta = meta(9, "ACME-VPN", 0);
        Mockito.when(streamReader.meta(9L)).thenReturn(meta);
        Mockito.when(streamReader.readHead(eq(9L), eq(0), anyInt())).thenReturn(new StreamReader.RawHead(
                logins(8), false, 2));
        Mockito.when(streamReader.readHead(eq(9L), eq(1), anyInt())).thenReturn(new StreamReader.RawHead(
                logins(8).replace("action=login", "action=export"), false, 2));

        final Map<String, Object> result = json(call("{\"stream_ids\": [9], \"max_streams\": 1, "
                                                     + "\"max_records_per_stream\": 10}"));

        // Each part's eight records read: shared, the second part would have had only two.
        assertThat(result.get("records_read")).isEqualTo(16);
        assertThat(String.valueOf(result.get("kinds"))).contains("export");
        assertThat(result.get("coverage")).isEqualTo("all 1 given stream(s) read whole: these are the kinds of "
                                                     + "event the sample holds");
    }

    @Test
    void readingTheFeedsStreamsSaysSo() {
        // Stream searches can be most of a survey_feed call (e.g. 28 searches of 2.4 s each in a 35 s call).
        final Meta meta = stream(6, "ACME", 1_700_000_000_000L, JSON_LINES, false);
        Mockito.when(streamReader.find(any(), anyInt(), anyBoolean()))
                .thenReturn(new ResultPage<>(List.of(new MetaRow(meta, null, Map.of()))));
        final List<String> said = new ArrayList<>();
        final ToolCallContext context = ToolCallContext.builder(session())
                .userQuestions(UserQuestions.NONE)
                .progress(said::add)
                .build();

        assertThat(json(call("{\"feed\": \"ACME\"}", context)).get("streams_read")).isEqualTo(List.of(6));

        assertThat(said.getFirst()).isEqualTo("Finding up to 10 streams spread over the feed's time range");
        assertThat(said).contains("Reading the head of 1 stream of ACME");
    }

    @Test
    void aBuildsSurveyHintLeavesTheNextStepToThePlan() {
        // A group's survey, next catalogue_event_types, must not hint "Translate every kind and check it with
        // step_records ... Then run the broad check (step_sample ...)".
        sampleFeedInABuild();
        stream(7, "ACME-VPN", 0, JSON_LINES, false);

        final String planned = String.valueOf(json(call("{\"stream_ids\": [7], \"build\": \"acme-v1\"}"))
                .get("hint"));
        final String unplanned = String.valueOf(json(call("{\"stream_ids\": [7]}")).get("hint"));

        assertThat(planned).contains("Every stream of the sample was read", "next")
                .doesNotContain("Translate", "step_records", "step_sample");
        assertThat(unplanned).startsWith("Translate every kind");
    }

    @Test
    void shapesAndTheirLocationsAreGivenAndKeptInTheBuildsSurveyDoc() {
        sampleFeedInABuild();
        stream(7, "ACME-VPN", 1_700_000_000_000L, "{\"user\": \"a\", \"action\": \"login\"}\n"
                                                  + "{\"user\": \"b\", \"action\": \"login\"}\n"
                                                  + "{\"user\": \"a\", \"action\": \"logout\"}\n", false);

        final Map<String, Object> first = json(call("{\"stream_ids\": [7], \"build\": \"acme-v1\"}"));

        assertThat(first.get("format")).isEqualTo("json lines");
        assertThat(first.get("records_read")).isEqualTo(3);
        final List<?> shapes = (List<?>) first.get("kinds");
        assertThat(shapes).hasSize(2);
        final Map<?, ?> login = (Map<?, ?>) shapes.getFirst();
        assertThat(login.get("count")).isEqualTo(2);
        assertThat(login.get("share_percent")).isEqualTo(66.7);
        assertThat(login.get("new")).isEqualTo(true);
        // The kind's other record too, its values differing.
        assertThat((List<Object>) login.get("more_examples")).hasSize(1).doesNotContain(login.get("example"));
        assertThat((List<?>) first.get("locations")).hasSize(3);
        final Map<?, ?> doc = (Map<?, ?>) first.get("survey_doc");
        assertThat(doc.get("name")).isEqualTo("ACME-VPN - Survey");
        assertThat(doc.get("kinds_of_event")).isEqualTo(2);
        final Map<String, Object> state = SurveyDoc.readState(world.body(String.valueOf(doc.get("uuid"))));
        assertThat(state.get("streams_read")).isEqualTo(List.of(7L));

        // Continued from the doc: its shapes are known, so only new ones are to step.
        final Map<String, Object> again = json(call("{\"stream_ids\": [7], \"build\": \"acme-v1\"}"));
        assertThat(again.get("new_kinds")).isEqualTo(0);
        assertThat((List<?>) again.get("locations")).isEmpty();
        assertThat(((Map<?, ?>) again.get("survey_doc")).get("uuid")).isEqualTo(doc.get("uuid"));
        assertThat(world.created.stream().filter(made -> made.startsWith(DocumentationDoc.TYPE))).hasSize(1);
    }

    @Test
    void shapesSeenOnlyInStreamsDeletedSinceAreSurveyedAgainWithLocationsInTheStreamsThereAreNow() {
        // A feed's streams deleted part-way through a build and its latest uploaded again: a survey taking the shapes
        // it knew as known would leave them with locations only in the deleted streams, which can't be stepped.
        sampleFeedInABuild();
        final String records = "{\"user\": \"a\", \"action\": \"login\"}\n"
                               + "{\"user\": \"b\", \"action\": \"login\"}\n"
                               + "{\"user\": \"a\", \"action\": \"logout\"}\n";
        stream(7, "ACME-VPN", 1_700_000_000_000L, records, false);
        json(call("{\"stream_ids\": [7], \"build\": \"acme-v1\"}"));
        // Stream 7 deleted; the same records uploaded again as stream 8.
        Mockito.when(streamReader.meta(7L)).thenReturn(meta(7, "ACME-VPN", 1_700_000_000_000L).copy()
                .status(Status.DELETED).build());
        stream(8, "ACME-VPN", 1_700_000_100_000L, records, false);

        final Map<String, Object> again = json(call("{\"stream_ids\": [8], \"build\": \"acme-v1\"}"));

        assertThat(again.get("gone_streams")).isEqualTo(List.of(7));
        assertThat(String.valueOf(again.get("gone_note"))).contains("2 shape(s) seen only in them are surveyed again");
        assertThat(again.get("new_kinds")).isEqualTo(2);
        assertThat((List<?>) again.get("locations")).hasSize(3)
                .allSatisfy(location -> assertThat(((Map<?, ?>) location).get("stream")).isEqualTo(8));
        final Map<String, Object> state = SurveyDoc.readState(world.body(String.valueOf(
                ((Map<?, ?>) again.get("survey_doc")).get("uuid"))));
        assertThat(state.get("streams_read")).isEqualTo(List.of(8L));
    }

    @Test
    void everyStreamReadSaysTheSurveyIsComplete() {
        final Map<String, Object> result = json(call("{\"feed\": \"ACME\", \"skip_stream_ids\": [1, 2]}"));

        assertThat(result.get("saturated")).isEqualTo(true);
        assertThat(result.get("hint")).isEqualTo("Every stream in the feed has been read: the survey is complete.");
    }

    @Test
    void aStreamReadOnlyInPartKeepsTheSurveyFromBeingCompleteUntilTheUserSettlesIt() {
        // A stream read to its 10,000th record of many more, then a survey with no streams left to pick, must not say
        // it is complete, or kinds only further in are found at processing.
        sampleFeedInABuild();
        stream(7, "ACME-VPN", 0, logins(10), true);
        json(call("{\"stream_ids\": [7], \"max_streams\": 1, \"max_records_per_stream\": 10, "
                  + "\"build\": \"acme-v1\"}"));

        final Map<String, Object> left = json(call("{\"feed\": \"ACME-VPN\", \"build\": \"acme-v1\"}"));

        assertThat(left.get("saturated")).isEqualTo(false);
        assertThat(left.get("coverage")).isEqualTo("NOT COVERED: stream(s) [7] read only in part");
        assertThat((String) left.get("hint")).contains("[7] only in part", "stream_ids [7]");

        // The user chooses to stop there: settled, so the survey is complete.
        json(call("{\"stream_ids\": [7], \"max_streams\": 1, \"max_records_per_stream\": 10, "
                  + "\"build\": \"acme-v1\"}", BuildToolCalls.user(Map.of("answer", SurveyDepth.STOP_HERE))
                .context()));
        final Map<String, Object> settled = json(call("{\"feed\": \"ACME-VPN\", \"build\": \"acme-v1\"}"));
        assertThat(settled.get("saturated")).isEqualTo(true);
        assertThat(settled.get("hint")).isEqualTo("Every stream in the feed has been read: the survey is "
                                                  + "complete.");
    }

    @Test
    void linesOfMixedFormatsReadOnlyInPartAreOfferedDeeper() {
        // A NetScaler stream of mixed lines read to its 10,000th record is offered deeper.
        sampleFeedInABuild();
        final String mixed = IntStream.range(0, 4).mapToObj(i -> String.join("\n",
                        "<13>Oct 11 22:14:1%d host1 app[42]: user=alice action=login".formatted(i),
                        "user=bob action=logout src=10.0.0.%d".formatted(i),
                        "2026-10-11 22:14:1%d ERROR Something failed".formatted(i)))
                .collect(Collectors.joining("\n")) + "\n";
        stream(7, "ACME-VPN", 0, mixed, true);
        Mockito.when(streamReader.readWindows(eq(7L), eq(0), anyLong(), anyInt(), anyInt())).thenReturn(List.of(
                new StreamReader.Window("2026-10-11 23:00:00 WARN Disk nearly full\n", 5_001, 4_000_000)));

        final Map<String, Object> result = json(call("{\"stream_ids\": [7], \"max_streams\": 1, "
                                                     + "\"max_records_per_stream\": 10}"));

        assertThat(result.get("format")).isEqualTo(SampleProfiler.MIXED_LINES);
        // A window of one format's lines still read, as lines of the part.
        assertThat(String.valueOf(result.get("kinds"))).contains("Disk nearly full");
        assertThat((String) result.get("coverage")).startsWith("NOT COVERED: 1 part(s) read only in part");
        assertThat((String) result.get("hint")).contains("read_deeper=");
    }

    @Test
    void syslogReadOnlyInPartIsOfferedDeeper() {
        // A mail gateway's 30,000-line syslog streams could otherwise only be stopped at, "can't be read further in a
        // call", if syslog weren't read from part-way through.
        sampleFeedInABuild();
        final String syslog = IntStream.range(0, 12).mapToObj(i -> ("Nov  9 00:02:%02d svr01.example.com msw "
                                                                     + "2026-11-09 00:01:%02d.240795 [1080890] "
                                                                     + "[required] [SEGTrap] id=\"q%d\"; "
                                                                     + "subject=\"Test\"").formatted(i, i, i))
                .collect(Collectors.joining("\n")) + "\n";
        stream(7, "ACME-VPN", 0, syslog, true);
        Mockito.when(streamReader.readWindows(eq(7L), eq(0), anyLong(), anyInt(), anyInt())).thenReturn(List.of(
                new StreamReader.Window("Nov  9 09:00:00 svr01.example.com msw 2026-11-09 08:59:00.1 [1] [info] "
                                        + "[SEGTLS] peer=\"mx1\"\n", 5_001, 4_000_000)));

        final Map<String, Object> result = json(call("{\"stream_ids\": [7], \"max_streams\": 1, "
                                                     + "\"max_records_per_stream\": 10}"));

        assertThat(String.valueOf(result.get("format"))).startsWith("syslog");
        assertThat(String.valueOf(result.get("kinds"))).contains("SEGTLS");
        assertThat((String) result.get("coverage")).startsWith("NOT COVERED: 1 part(s) read only in part");
        assertThat((String) result.get("hint")).contains("read_deeper=");
    }

    @Test
    void aStreamStroomCantReadIsSaidAndTheOthersAreStillSurveyed() {
        sampleFeedInABuild();
        stream(7, "ACME-VPN", 0, JSON_LINES, false);
        Mockito.when(streamReader.meta(8)).thenReturn(meta(8, "ACME-VPN", 0));
        Mockito.when(streamReader.readHead(eq(8L), anyInt(), anyInt()))
                .thenThrow(new StreamReader.StreamReadException("Stroom could not read stream 8: volume gone"));

        final Map<String, Object> result = json(call("{\"stream_ids\": [7, 8]}"));

        assertThat(result.get("streams_read")).isEqualTo(List.of(7, 8));
        assertThat(String.valueOf(result.get("per_stream")))
                .contains("Stroom couldn't read it: Stroom could not read stream 8: volume gone");
    }

    @Test
    void jsonLinesWhoseValuesHoldLineSeparatorsAreReadARecordALine() {
        // Azure audit JSON lines whose string values hold \u2028 must not be split there: every part would fail to
        // split, and the survey refuse with nothing readable.
        sampleFeedInABuild();
        stream(7, "ACME-VPN", 0, "{\"a\": \"x\u2028y\", \"b\": 1}\n{\"a\": \"p\u2029q\u0085r\", \"b\": 2}\n"
                                 + "{\"a\": \"z\", \"b\": 3}\r\n", false);

        final Map<String, Object> result = json(call("{\"stream_ids\": [7]}"));

        assertThat(result.get("format")).isEqualTo("json lines");
        assertThat(result.get("records_read")).isEqualTo(3);
    }

    @Test
    void jsonLinesHoldingRawControlCharactersAreReadAsStroomReadsThem() {
        // JSON lines with a raw form feed and NUL inside a string must not be called unreadable by the survey: Stroom's
        // parser takes them out and processes every record.
        sampleFeedInABuild();
        stream(7, "ACME-VPN", 0, "{\"a\": \"x\fy\", \"b\": 1}\n{\"a\": \"p\0q\", \"b\": 2}\n"
                                 + "{\"a\": \"z\", \"b\": 3}\n", false);

        final Map<String, Object> result = json(call("{\"stream_ids\": [7]}"));

        assertThat(result.get("format")).isEqualTo("json lines");
        assertThat(result.get("records_read")).isEqualTo(3);
    }

    @Test
    void nothingReadableSaysWhyEachStreamCouldntBeReadAndIsKeptForTheBuild() {
        sampleFeedInABuild();
        for (long id = 1; id <= 7; id++) {
            Mockito.when(streamReader.meta(id)).thenReturn(meta(id, "ACME-VPN", 0));
            Mockito.when(streamReader.readHead(eq(id), anyInt(), anyInt()))
                    .thenThrow(new StreamReader.StreamReadException("volume " + id + " gone"));
        }

        final String refused = call("{\"stream_ids\": [1, 2, 3, 4, 5, 6, 7], \"build\": \"acme-v1\"}").text();

        assertThat(refused).contains("Nothing readable in the sampled streams of 'ACME-VPN': stream 1 part 0: "
                                     + "Stroom couldn't read it: volume 1 gone; stream 2 part 0:")
                .contains("volume 5 gone; and 2 more")
                .doesNotContain("volume 6 gone");
        // In the build's record, not this node's memory: a restart, or another node, still sees it.
        final BuildRecords restarted = new BuildRecords(world::guard, world.documentAccess,
                new DocumentWrites(world.documentAccess), () -> world.explorerService, world.pipelineShapes);
        assertThat(restarted.unreadableSurveys("acme-v1")).containsOnlyKeys("ACME-VPN");
        assertThat(restarted.unreadableSurveys("acme-v1").get("ACME-VPN")).startsWith("stream 1 part 0: ");
        assertThat(restarted.unreadableSurveys("other")).isEmpty();

        // Surveyed again once readable: the note goes.
        Mockito.reset(streamReader);
        Mockito.when(streamReader.find(any(), anyInt(), anyBoolean())).thenReturn(ResultPage.empty());
        stream(1, "ACME-VPN", 0, "{\"a\": 1, \"b\": \"x\"}\n{\"a\": 2, \"b\": \"y\"}\n", false);
        call("{\"stream_ids\": [1], \"build\": \"acme-v1\"}");
        assertThat(restarted.unreadableSurveys("acme-v1")).isEmpty();
    }

    @Test
    void whyNothingIsReadableIsEachPartsErrorCutShort() {
        assertThat(SurveyFeedTool.whyNothingReadable(List.of())).isEqualTo("no stream gave any records");
        assertThat(SurveyFeedTool.whyNothingReadable(List.of(
                Map.of("stream", 3, "part", 1, "error", "could not split records: " + "x".repeat(300)),
                Map.of("stream", 4, "part", 0, "note", "reads as cef, not json lines; skipped"))))
                .matches("stream 3 part 1: could not split records: x{175}; stream 4 part 0: reads as cef, not json "
                         + "lines; skipped");
    }

    @Test
    void aSurveyCallRunsWithinTheSessionsQueryTimeLimitNotItsToolTimeLimit() {
        // With the 30 s tool time limit a call reads 15 to 20 streams of 3 MB.
        sampleFeedInABuild();
        for (int id = 1; id <= 3; id++) {
            stream(id, "ACME-VPN", 0, JSON_LINES, false);
        }
        Mockito.when(streamReader.readHead(anyLong(), anyInt(), anyInt())).thenAnswer(invocation -> {
            Thread.sleep(80);
            return new StreamReader.RawHead(JSON_LINES, false, 1);
        });
        final AiWorkspaceConfig limits = Mockito.spy(new AiWorkspaceConfig());
        Mockito.when(limits.getToolTimeLimit()).thenReturn(StroomDuration.ofMillis(50));
        Mockito.when(limits.getQueryTimeLimit()).thenReturn(StroomDuration.ofMinutes(2));
        final ToolCallContext context = ToolCallContext.builder(session())
                .userQuestions(UserQuestions.NONE)
                .limits(SessionLimits.of(limits))
                .build();

        final Map<String, Object> result = json(call("{\"stream_ids\": [1, 2, 3]}", context));

        assertThat(result.get("streams_read")).isEqualTo(List.of(1, 2, 3));
        assertThat(result.get("saturated")).isEqualTo(true);
    }

    @Test
    void theCallsTimeLimitStopsTheSurveyWithWhatItHasRead() {
        sampleFeedInABuild();
        for (int id = 1; id <= 3; id++) {
            stream(id, "ACME-VPN", 0, JSON_LINES, false);
        }
        Mockito.when(streamReader.readHead(anyLong(), anyInt(), anyInt())).thenAnswer(invocation -> {
            Thread.sleep(80);
            return new StreamReader.RawHead(JSON_LINES, false, 1);
        });
        final ToolCallContext context = ToolCallContext.builder(session())
                .userQuestions(UserQuestions.NONE)
                .timeLimit(Duration.ofMillis(50))
                .build();

        final Map<String, Object> result = json(call("{\"stream_ids\": [1, 2, 3]}", context));

        assertThat(result.get("streams_read")).isEqualTo(List.of(1));
        assertThat(result.get("saturated")).isEqualTo(false);
        assertThat(String.valueOf(result.get("coverage"))).startsWith("NOT COVERED YET: this session's time limit "
                                                                      + "for a call (50 ms) stopped the survey after "
                                                                      + "1 of the 3 streams picked");
    }

    @Test
    void theSurveyStopsShortOfTheCallsTimeLimit() {
        // The survey's limit isn't the call's own: the call would otherwise be cut as the survey stopped, and its
        // partial results lost.
        sampleFeedInABuild();
        stream(1, "ACME-VPN", 0, JSON_LINES, false);
        final List<Duration> remaining = new ArrayList<>();
        Mockito.when(streamReader.readHead(anyLong(), anyInt(), anyInt())).thenAnswer(invocation -> {
            ToolDeadline.remaining().ifPresent(remaining::add);
            return new StreamReader.RawHead(JSON_LINES, false, 1);
        });
        final ToolCallContext context = ToolCallContext.builder(session())
                .userQuestions(UserQuestions.NONE)
                .timeLimit(Duration.ofSeconds(120))
                .build();

        json(call("{\"stream_ids\": [1]}", context));

        assertThat(remaining).isNotEmpty().allSatisfy(left -> assertThat(left).isLessThanOrEqualTo(
                Duration.ofSeconds(110)));
        assertThat(SurveyFeedTool.surveyLimit(Duration.ofSeconds(120))).isEqualTo(Duration.ofSeconds(110));
        assertThat(SurveyFeedTool.surveyLimit(Duration.ofSeconds(8))).isEqualTo(Duration.ofSeconds(6));
    }

    @Test
    void anInterruptedCallStopsAtOnce() {
        sampleFeedInABuild();
        stream(7, "ACME-VPN", 0, JSON_LINES, false);
        Thread.currentThread().interrupt();
        final ToolResult result;
        try {
            result = call("{\"stream_ids\": [7]}");
        } finally {
            Thread.interrupted();
        }

        assertThat(result.isError()).isTrue();
        assertThat(result.text()).isEqualTo("The survey was stopped: the call was cancelled.");
        Mockito.verify(streamReader, Mockito.never()).readHead(anyLong(), anyInt(), anyInt());
    }

    @Test
    void badArgumentsAreRefusedSayingWhy() {
        assertThat(call("{}").text()).isEqualTo("Give feed, or stream_ids");
        assertThat(call("{\"feed\": \"ACME\", \"max_streams\": 0}").text())
                .isEqualTo("max_streams must be a whole number of 1 or more, not '0'");
        Mockito.when(world.documentAccess.canViewData()).thenReturn(false);
        assertThat(call("{\"feed\": \"ACME\"}").text()).contains("permission to view data");
    }

    @Test
    void itOnlyReadsWithoutABuildAndIsHeavy() {
        assertThat(tool.isReadOnly()).isFalse();
        assertThat(tool.isReadOnly(BuildToolCalls.call(ToolName.SURVEY_FEED.id(), "{\"feed\": \"ACME\"}"))).isTrue();
        assertThat(tool.isReadOnly(BuildToolCalls.call(ToolName.SURVEY_FEED.id(), "{\"feed\": \"ACME\", \"build\": "
                                                                             + "\"b\"}"))).isFalse();
        assertThat(tool.hasReadOnlyCalls()).isTrue();
        assertThat(tool.confirmsItself()).isFalse();
        assertThat(tool.usesRunSlot()).isTrue();
        assertThat(tool.category()).isEqualTo(AiToolCategory.PROCESSING);
    }

    // A feed holding more streams than a call asks for: as many as asked for, but none to pick for a survey (whose
    // first find is of one, the newest).
    @Test
    void anAgreementToFewerStreamsIsKeptWithTheBuildsSurvey() {
        // Kept in node memory alone, the agreement would be lost on a restart (and after four hours), and the user
        // asked again.
        // An existing feed, outside the build, three of its many streams named.
        world.inBuild("acme-v1", FeedDoc.TYPE, "ACME-VPN-TEST", "feed-2");
        feedHoldsMany();
        for (final long id : List.of(7L, 8L, 9L)) {
            stream(id, "ACME-VPN", id, logins(3), false);
        }
        final String args = "{\"stream_ids\": [7, 8, 9], \"build\": \"acme-v1\"}";
        // The survey of an existing feed, covered, asks nothing of where its doc goes: it stays in the build.
        final BuildToolCalls.FormUser user = BuildToolCalls.user(Map.of("value", true));
        final Map<String, Object> first = json(call(args, user.context()));
        assertThat(first).containsEntry(SurveyDoc.FEWER_STREAMS, 3)
                .doesNotContainKeys("promotion", "promotion_question", "carried_on_from");
        assertThat(user.shown()).noneMatch(message -> message.contains("beside the feed")
                                               || message.contains("survey's findings"));

        // A node restarted (its memory empty), with no form to ask in: the build's survey record still says so.
        final SurveyFeedTool restarted = new SurveyFeedTool(streamReader, feedNames, world.guard(),
                new SurveyDocuments(world.guard(), world.documentAccess, new DocumentWrites(world.documentAccess)),
                consent, new FewerStreams(securityContext), world.documentAccess, auditLog, besideFeed(),
                world::records, () -> plan, AiConfig::new, Mockito.mock(SecurityContext.class));
        final ToolResult again = ShownFirst.execute(restarted, BuildToolCalls.call(ToolName.SURVEY_FEED.id(), args),
                BuildToolCalls.context());
        assertThat(again.text()).doesNotContain("Not done: Survey feed 'ACME-VPN' only 3 stream(s)");
        assertThat(json(again)).containsEntry(SurveyDoc.FEWER_STREAMS, 3);
    }

    // Nothing is beside any feed.
    private static SourceTypeRegistries besideFeed() {
        final SourceTypeRegistries registries = Mockito.mock(SourceTypeRegistries.class);
        Mockito.when(registries.registry(any(), anyString())).thenReturn(Optional.empty());
        return registries;
    }

    private void feedHoldsMany() {
        Mockito.when(streamReader.find(any(), anyInt(), anyBoolean())).thenAnswer(find -> {
            final int limit = find.getArgument(1);
            return limit < 2
                    ? ResultPage.empty()
                    : new ResultPage<>(IntStream.range(0, limit)
                            .mapToObj(n -> new MetaRow(meta(100 + n, "ACME-VPN", 0), null, Map.of()))
                            .toList());
        });
    }

    @Test
    void aFieldThatMayTellTheRecordsApartIsAHintForCoverageNeverAskedOfTheUser() {
        // Kind fields are a hint only (stroom-ai/DESIGN.md, Event type catalogue): catalogue_event_types tells event
        // types apart by conditions on any fields. A CSV mail log's msg_act, a name the survey didn't know, was put
        // to the user in a form ("Which field tells the kinds of event apart?"), or blocked the survey without forms.
        sampleFeedInABuild();
        stream(7, "ACME-VPN", 0, msgActCsv(), false);

        // Without forms: surveyed, nothing to ask.
        final Map<String, Object> plain = json(call("{\"stream_ids\": [7], \"max_streams\": 1, "
                                                    + "\"build\": \"acme-v1\"}"));
        assertThat(plain).doesNotContainKey("status").containsKey("streams_read");
        assertThat((Map<String, Object>) plain.get(SurveyDoc.KIND_FIELDS)).containsEntry("by", "tool");

        // With forms: no form either.
        final BuildToolCalls.FormUser user = BuildToolCalls.user(Map.of("answer", "unused"));
        final Map<String, Object> next = json(call("{\"stream_ids\": [7], \"max_streams\": 1, "
                                                   + "\"build\": \"acme-v1\"}", user.context()));
        assertThat(user.shown()).isEmpty();
        assertThat(next).containsKey("streams_read");
    }

    @Test
    void aFeedWithARegistryTakesItsSourceTypeFieldUnasked() {
        // A later build's survey must not choose the field again from the newest stream's head, asking the user, with
        // another field than the registry's first.
        sampleFeedInABuild();
        stream(7, "ACME-VPN", 0, wrappedLines(60), false);
        final SourceTypeRegistries registered = Mockito.mock(SourceTypeRegistries.class);
        Mockito.when(registered.registry(any(), anyString())).thenReturn(Optional.of(
                new SourceTypeRegistries.Found(null, true, Map.of("field", "source"))));
        final SurveyFeedTool withRegistry = new SurveyFeedTool(streamReader, feedNames, world.guard(),
                new SurveyDocuments(world.guard(), world.documentAccess, new DocumentWrites(world.documentAccess)),
                consent, new FewerStreams(securityContext), world.documentAccess, auditLog, registered, world::records,
                () -> plan, AiConfig::new, Mockito.mock(SecurityContext.class));
        final BuildToolCalls.FormUser user = BuildToolCalls.user(Map.of("answer", "unused"));

        final Map<String, Object> surveyed = json(ShownFirst.execute(withRegistry,
                BuildToolCalls.call(ToolName.SURVEY_FEED.id(),
                "{\"stream_ids\": [7], \"max_streams\": 1, \"build\": \"acme-v1\"}"), user.context()));

        assertThat(user.shown()).noneSatisfy(message -> assertThat(message).contains("aggregates several sources"));
        assertThat((Map<String, Object>) surveyed.get("source_types")).containsEntry("field", "source")
                .containsEntry("by", "registry");
    }

    @Test
    void anAggregatedFeedsSourceTypeFieldIsPutToTheUserAndItsSourceTypesCounted() {
        sampleFeedInABuild();
        stream(7, "ACME-VPN", 0, wrappedLines(60), false);

        // Without forms: nothing surveyed, the agent asks the user in the chat.
        final Map<String, Object> asking = json(call("{\"stream_ids\": [7], \"max_streams\": 1, "
                                                     + "\"build\": \"acme-v1\"}"));
        assertThat(asking).containsEntry("status", "needs_source_type_field").doesNotContainKey("streams_read");
        assertThat((List<Map<String, Object>>) asking.get("candidates")).extracting(candidate -> candidate.get("field"))
                .containsExactly("source");
        // What the candidates were read from, so the agent can say how much was surveyed.
        assertThat(asking.get("candidates_read_from")).asString().matches("the first \\d+ records of 1 stream "
                                                                           + "\\(the newest, 7\\)");

        // In a form: the user confirms it; the kinds are told apart within the source types, and each is counted.
        final BuildToolCalls.FormUser user = BuildToolCalls.user(Map.of("answer", "source"));
        final Map<String, Object> chosen = json(call("{\"stream_ids\": [7], \"max_streams\": 1, "
                                                     + "\"build\": \"acme-v1\"}", user.context()));
        assertThat(user.shown()).first().asString().contains("looks like it mixes several sources");
        assertThat(tablesShown.getLast()).contains("| source | ")
                .containsPattern("Read from the first \\d+ records of 1 stream \\(the newest, 7\\) so far\\.");
        final Map<String, Object> sources = (Map<String, Object>) chosen.get("source_types");
        assertThat(sources).containsEntry("field", "source").containsEntry("by", "user");
        assertThat((Map<String, Object>) sources.get("records_read_by_value")).containsEntry("Security", 20)
                .containsEntry("Database", 20).containsEntry("Integration", 20);
        assertThat(String.valueOf(sources.get("registry"))).contains("record_source_types");

        // Kept: the next call asks nothing, and counts on.
        final BuildToolCalls.FormUser again = BuildToolCalls.user(Map.of("answer", "unused"));
        json(call("{\"stream_ids\": [7], \"max_streams\": 1, \"build\": \"acme-v1\"}", again.context()));
        assertThat(again.shown()).isEmpty();
    }

    @Test
    void theUserMaySayTheFeedIsOneSource() {
        askedInChat();
        sampleFeedInABuild();
        stream(7, "ACME-VPN", 0, wrappedLines(60), false);

        final Map<String, Object> said = json(call("{\"stream_ids\": [7], \"max_streams\": 1, "
                                                   + "\"build\": \"acme-v1\", \"source_type_field\": \"none\"}"));
        assertThat((Map<String, Object>) said.get("source_types")).containsEntry("aggregated", false);
        // Kept: never asked.
        final BuildToolCalls.FormUser again = BuildToolCalls.user(Map.of("answer", "unused"));
        json(call("{\"stream_ids\": [7], \"max_streams\": 1, \"build\": \"acme-v1\"}", again.context()));
        assertThat(again.shown()).isEmpty();
        assertThat(call("{\"stream_ids\": [7], \"max_streams\": 1, \"build\": \"acme-v1\", "
                        + "\"source_type_field\": \"verdict\"}").text()).contains("names no field of the records");
    }

    // A model may pass source_type_field 'none' before the user is asked, for a feed of five workloads; the survey must
    // not take it as the user's answer and put no source type to them.

    @Test
    @SuppressWarnings("unchecked")
    void oneSourceGivenBeforeTheUserWasAskedIsOnlySuggestedInTheForm() {
        sampleFeedInABuild();
        stream(7, "ACME-VPN", 0, wrappedLines(60), false);
        final BuildToolCalls.FormUser user = BuildToolCalls.user(Map.of("answer", "source"));

        final Map<String, Object> surveyed = json(call("{\"stream_ids\": [7], \"max_streams\": 1, "
                                                       + "\"build\": \"acme-v1\", \"source_type_field\": \"none\"}",
                user.context()));

        // The form is shown, the agent's answer its first option, after the table saying what tells the values
        // apart.
        assertThat(user.shown()).hasSize(1);
        assertThat(user.shown().getFirst()).contains("looks like it mixes several sources")
                .doesNotContain("Suggested");
        assertThat(tablesShown.getLast()).contains("Told apart by",
                "message>eventType, message>outcome only in Security", "xml Envelope messages only in Integration");
        final Map<String, Object> answer = (Map<String, Object>) ((Map<String, Object>) user.schemas().getFirst()
                .get("properties")).get("answer");
        assertThat(FormFields.offered(answer)).first().isEqualTo(SourceTypeFields.NOT_AGGREGATED);
        assertThat(FormFields.offered(answer)).anySatisfy(option -> assertThat(option)
                .startsWith("source ("));
        // The user's answer is taken, not the agent's.
        assertThat((Map<String, Object>) surveyed.get("source_types")).containsEntry("field", "source")
                .containsEntry("by", "user");
    }

    @Test
    @SuppressWarnings("unchecked")
    void aFieldGivenBeforeTheUserWasAskedIsSuggestedFirst() {
        sampleFeedInABuild();
        stream(7, "ACME-VPN", 0, wrappedLines(60), false);
        final BuildToolCalls.FormUser user = BuildToolCalls.user(Map.of("answer",
                SourceTypeFields.NOT_AGGREGATED));

        final Map<String, Object> surveyed = json(call("{\"stream_ids\": [7], \"max_streams\": 1, "
                                                       + "\"build\": \"acme-v1\", \"source_type_field\": "
                                                       + "\"SOURCE\"}", user.context()));

        final Map<String, Object> answer = (Map<String, Object>) ((Map<String, Object>) user.schemas().getFirst()
                .get("properties")).get("answer");
        assertThat(FormFields.offered(answer)).first().asString().startsWith("source (");
        assertThat(FormFields.offered(answer)).last().isEqualTo(SourceTypeFields.NOT_AGGREGATED);
        assertThat(FormFields.offered(answer)).first().isEqualTo("source (3 values)");
        assertThat(user.shown().getFirst()).doesNotContain("Suggested");
        assertThat((Map<String, Object>) surveyed.get("source_types")).containsEntry("aggregated", false);
    }

    @Test
    @SuppressWarnings("unchecked")
    void withoutFormsOneSourceGivenBeforeTheUserWasAskedIsNotTakenUntilTheyAre() {
        sampleFeedInABuild();
        stream(7, "ACME-VPN", 0, wrappedLines(60), false);
        final String args = "{\"stream_ids\": [7], \"max_streams\": 1, \"build\": \"acme-v1\", "
                            + "\"source_type_field\": \"none\"}";

        // Not taken: the agent is told to ask, and given what tells the candidate's values apart.
        final Map<String, Object> asking = json(call(args));
        assertThat(asking).containsEntry("status", "needs_source_type_field").doesNotContainKey("streams_read");
        assertThat(String.valueOf(asking.get("hint"))).startsWith("source_type_field 'none' wasn't taken: the user "
                                                                  + "hasn't been asked yet.");
        final Map<String, Object> candidate = ((List<Map<String, Object>>) asking.get("candidates")).getFirst();
        assertThat(candidate).containsEntry("field", "source");
        assertThat(String.valueOf(candidate.get("told_apart_by"))).contains("message_formats_only_in", "Security");

        // Asked in the chat: what the agent gives next is the user's answer.
        final Map<String, Object> said = json(call(args));
        assertThat((Map<String, Object>) said.get("source_types")).containsEntry("aggregated", false);
    }

    @Test
    @SuppressWarnings("unchecked")
    void oneSourceGivenWhereNoFieldLooksLikeASourceTypeFieldIsTakenWithNothingAsked() {
        sampleFeedInABuild();
        stream(7, "ACME-VPN", 0, eventLines("host1", 60), false);
        final BuildToolCalls.FormUser user = BuildToolCalls.user(Map.of("answer", "unused"));

        final Map<String, Object> surveyed = json(call("{\"stream_ids\": [7], \"max_streams\": 1, "
                                                       + "\"build\": \"acme-v1\", \"source_type_field\": \"none\"}",
                user.context()));

        assertThat(user.shown()).isEmpty();
        assertThat((Map<String, Object>) surveyed.get("source_types")).containsEntry("aggregated", false);
    }

    @Test
    void aStreamMetaAttributeNamedAsTheSourceTypeFieldIsReadForEachPartAndCountedByItsValue() {
        // Named by the user, asked in the chat: a header the agent gives unasked is only suggested
        // (TestSurveyFeedToolHeaders).
        askedInChat();
        sampleFeedInABuild();
        final Meta meta = meta(9, "ACME-VPN", 0);
        Mockito.when(streamReader.meta(9L)).thenReturn(meta);
        Mockito.when(streamReader.partCount(9L)).thenReturn(3);
        final List<Map<String, String>> parts = List.of(Map.of("Feed", "ACME-VPN", "ServedRoles",
                "DNS Server, Directory Services"), Map.of("Feed", "ACME-VPN", "ServedRoles", "File Server"),
                Map.of("Feed", "ACME-VPN"));
        for (int part = 0; part < parts.size(); part++) {
            Mockito.when(streamReader.readHead(eq(9L), eq(part), anyInt())).thenReturn(new StreamReader.RawHead(
                    eventLines("host" + part, 10 + part), false, 3));
            Mockito.when(streamReader.partAttributes(9L, part)).thenReturn(parts.get(part));
        }

        // Named in any case: spelt as the parts spell it; each part's records counted by its value.
        final Map<String, Object> surveyed = json(call("{\"stream_ids\": [9], \"max_streams\": 1, "
                                                       + "\"build\": \"acme-v1\", "
                                                       + "\"source_type_field\": \"meta:servedroles\"}"));
        final Map<String, Object> sources = (Map<String, Object>) surveyed.get("source_types");
        assertThat(sources).containsEntry("field", "meta:ServedRoles").containsEntry("by", "user");
        assertThat((Map<String, Object>) sources.get("records_read_by_value"))
                .containsEntry("DNS Server, Directory Services", 10).containsEntry("File Server", 11);

        // An attribute no part carries: refused, saying which they do.
        assertThat(call("{\"stream_ids\": [9], \"max_streams\": 1, \"build\": \"acme-v1\", "
                        + "\"source_type_field\": \"meta:Roles\"}").text())
                .contains("'meta:Roles'", "none of the 3 part(s) read", "Feed (3 parts)", "ServedRoles (2 parts)");
    }

    @Test
    void aBuildsScopeIsSurveyedAloneTheOtherSourceTypesOnlyCounted() {
        askedInChat();
        sampleFeedInABuild();
        stream(7, "ACME-VPN", 0, wrappedLines(60), false);
        json(call("{\"stream_ids\": [7], \"max_streams\": 1, \"build\": \"acme-v1\", "
                  + "\"source_type_field\": \"source\"}"));
        scope(List.of("Security"));
        stream(8, "ACME-VPN", 1, wrappedLines(60), false);

        final Map<String, Object> scoped = json(call("{\"stream_ids\": [8], \"max_streams\": 1, "
                                                     + "\"build\": \"acme-v1\"}"));

        // Only the scope's records make shapes and count as read; the others are counted by source type only.
        assertThat(scoped).containsEntry("records_read", 20);
        assertThat(String.valueOf(scoped.get("kinds"))).contains("Security").doesNotContain("Database",
                "Integration");
        final Map<String, Object> scope = (Map<String, Object>) scoped.get("scope");
        assertThat(scope).containsEntry("records_passed_over", 40).containsEntry("source_types",
                List.of("Security"));
        assertThat(((Number) scope.get("share_percent")).doubleValue()).isEqualTo(33.3);
        assertThat((Map<String, Object>) ((Map<String, Object>) scoped.get("source_types"))
                .get("records_read_by_value")).containsEntry("Database", 20).containsEntry("Integration", 20);
        assertThat((String) scoped.get("coverage")).contains("within the scope: build 'acme-v1' covers Security");
        assertThat(SurveyDoc.readFor(surveyState(), 8L)).containsExactly("Security");
        assertThat(SurveyDoc.readFor(surveyState(), 7L)).containsExactly(SourceTypeScope.ALL);
    }

    @Test
    @SuppressWarnings("unchecked")
    void aScopeRecordedBeforeTheBuildsFirstSurveyScopesIt() {
        // A later build on a promoted aggregated feed, record_source_types coming before survey_feed: the survey must
        // not be unscoped, nor the plan's source types step stay to do.
        sampleFeedInABuild();
        final Map<String, Object> registry = new LinkedHashMap<>();
        registry.put("field", "source");
        registry.put("rows", sourceRows());
        registry.put("scope", Map.of("build", "acme-v1", "group", "Security", "source_types", List.of("Security"),
                "by", "user"));
        Mockito.when(registries.registry(eq("acme-v1"), eq("ACME-VPN"))).thenReturn(Optional.of(
                new SourceTypeRegistries.Found(new FeedSampling.SurveyRecord("r", "ACME-VPN source types", ""),
                        false, registry)));
        stream(8, "ACME-VPN", 0, wrappedLines(60), false);

        final Map<String, Object> scoped = json(call("{\"stream_ids\": [8], \"max_streams\": 1, "
                                                     + "\"build\": \"acme-v1\", \"source_type_field\": "
                                                     + "\"source\"}"));

        assertThat(scoped).containsEntry("records_read", 20);
        assertThat(String.valueOf(scoped.get("kinds"))).contains("Security").doesNotContain("Database");
        final Map<String, Object> kept = (Map<String, Object>) ((Map<String, Object>) surveyState()
                .get("source_types")).get("scope");
        assertThat(kept).containsEntry("build", "acme-v1").containsEntry("source_types", List.of("Security"));
        assertThat(SourceTypeScope.rowsOf(kept.get("rows"))).extracting(SourceTypeRows.Row::name)
                .containsExactly("Security", "Database", "Integration");
        assertThat(SurveyDoc.readFor(surveyState(), 8L)).containsExactly("Security");
    }

    @Test
    void anotherBuildsOrAPromotedRegistrysScopeIsNotSeeded() {
        final Map<String, Object> registry = new LinkedHashMap<>();
        registry.put("field", "source");
        registry.put("rows", sourceRows());
        registry.put("scope", Map.of("build", "acme-v0", "source_types", List.of("Security")));
        Mockito.when(registries.registry(eq("acme-v1"), eq("ACME-VPN"))).thenReturn(Optional.of(
                new SourceTypeRegistries.Found(new FeedSampling.SurveyRecord("r", "n", ""), false, registry)));
        assertThat(tool.withRegistryScope("acme-v1", "ACME-VPN", Map.of())).isEmpty();

        final Map<String, Object> own = new LinkedHashMap<>(registry);
        own.put("scope", Map.of("build", "acme-v1", "source_types", List.of("Security")));
        Mockito.when(registries.registry(eq("acme-v1"), eq("ACME-VPN"))).thenReturn(Optional.of(
                new SourceTypeRegistries.Found(new FeedSampling.SurveyRecord("r", "n", ""), true, own)));
        assertThat(tool.withRegistryScope("acme-v1", "ACME-VPN", Map.of())).isEmpty();

        Mockito.when(registries.registry(eq("acme-v1"), eq("ACME-VPN"))).thenReturn(Optional.of(
                new SourceTypeRegistries.Found(new FeedSampling.SurveyRecord("r", "n", ""), false, own)));
        // A survey reading by another field, or one source, keeps what it has.
        assertThat(tool.withRegistryScope("acme-v1", "ACME-VPN", Map.of("field", "other")))
                .isEqualTo(Map.of("field", "other"));
        assertThat(tool.withRegistryScope("acme-v1", "ACME-VPN", Map.of("aggregated", false)))
                .isEqualTo(Map.of("aggregated", false));
        assertThat(tool.withRegistryScope("acme-v1", "ACME-VPN", Map.of())).containsKey("scope")
                .containsEntry("field", "source");
    }

    @Test
    @SuppressWarnings("unchecked")
    void eachShapeAndLocationOfAnAggregatedFeedSaysItsSourceTypes() {
        askedInChat();
        // The survey's examples span every source type, so each kind and location says which source types it is of;
        // otherwise the agent may check its group's translation with a SharePoint record's address.
        sampleFeedInABuild();
        stream(7, "ACME-VPN", 0, wrappedLines(60), false);

        final Map<String, Object> surveyed = json(call("{\"stream_ids\": [7], \"max_streams\": 1, "
                                                       + "\"build\": \"acme-v1\", "
                                                       + "\"source_type_field\": \"source\"}"));

        final List<Map<String, Object>> shapes = (List<Map<String, Object>>) surveyed.get("kinds");
        assertThat(shapes).isNotEmpty().allSatisfy(shape -> assertThat(shape).containsKey("source_types"));
        assertThat(shapes).anySatisfy(shape -> assertThat(shape.get("source_types"))
                .isEqualTo(List.of("Security")));
        assertThat((List<Map<String, Object>>) surveyed.get("locations"))
                .allSatisfy(location -> assertThat(location).containsKey("source_types"));
        assertThat(SurveyFeedTool.sourceTypesOf(Map.of(Shapes.SOURCE_VALUES, List.of("/var/log/mail/a", "x")),
                new SourceTypeScope(null, "path", List.of(new SourceTypeRows.Row("mail", SourceTypeRows.PATTERN,
                        "^/var/log/mail/")), null))).containsExactly("mail", "x");
    }

    @Test
    void aScopeThatAddsSourceTypesReadsTheStreamsAgainForThemAlone() {
        askedInChat();
        sampleFeedInABuild();
        stream(7, "ACME-VPN", 0, wrappedLines(60), false);
        json(call("{\"stream_ids\": [7], \"max_streams\": 1, \"build\": \"acme-v1\", "
                  + "\"source_type_field\": \"source\"}"));
        scope(List.of("Security"));
        stream(8, "ACME-VPN", 1, wrappedLines(60), false);
        json(call("{\"stream_ids\": [8], \"max_streams\": 1, \"build\": \"acme-v1\"}"));
        scope(List.of("Security", "Database"));

        final Map<String, Object> wider = json(call("{\"stream_ids\": [8], \"max_streams\": 1, "
                                                    + "\"build\": \"acme-v1\"}"));

        // Read again for the source type it wasn't read for: its Security records aren't counted twice.
        assertThat(wider).containsEntry("records_read", 20).containsKey("read_again");
        assertThat(String.valueOf(wider.get("kinds"))).contains("Database").doesNotContain("Integration");
        assertThat(SurveyDoc.readFor(surveyState(), 8L)).containsExactly("Database", "Security");
    }

    @Test
    void aScopesBudgetIsOfItsOwnRecords() {
        askedInChat();
        // A scope of a third of the records, read to 10 records a stream: 10 of the scope's, not 10 records of
        // which four are the scope's.
        sampleFeedInABuild();
        stream(7, "ACME-VPN", 0, wrappedLines(60), false);
        json(call("{\"stream_ids\": [7], \"max_streams\": 1, \"build\": \"acme-v1\", "
                  + "\"source_type_field\": \"source\"}"));
        scope(List.of("Security"));
        stream(9, "ACME-VPN", 2, wrappedLines(60), false);

        final Map<String, Object> scoped = json(call("{\"stream_ids\": [9], \"max_streams\": 1, "
                                                     + "\"build\": \"acme-v1\", \"max_records_per_stream\": 10}"));

        assertThat(scoped).containsEntry("records_read", 10).doesNotContainKey("read_again");
        assertThat((Map<String, Object>) scoped.get("scope")).containsEntry("records_passed_over", 18);
    }

    @Test
    void findIsRefusedWithoutABuildARegistryRowOrASourceTypeField() {
        sampleFeedInABuild();
        final SurveyFeedTool finder = withRegistry(registry("source", sourceRows()));
        assertThat(ShownFirst.execute(finder, BuildToolCalls.call(ToolName.SURVEY_FEED.id(), "{\"feed\": \"ACME-VPN\", "
                                                                           + "\"find\": \"Security\"}"),
                BuildToolCalls.context()).text()).contains("find needs build");
        assertThat(ShownFirst.execute(finder, BuildToolCalls.call(ToolName.SURVEY_FEED.id(), "{\"feed\": \"ACME-VPN\", "
                                                                           + "\"build\": \"acme-v1\", "
                                                                           + "\"find\": \"PowerBI\"}"),
                BuildToolCalls.context()).text()).contains("has no row 'PowerBI'", "[Security, Database, "
                                                                                  + "Integration]");
        // No registry at all.
        assertThat(call("{\"feed\": \"ACME-VPN\", \"build\": \"acme-v1\", \"find\": \"Security\"}").text())
                .contains("has no source type registry");
        // A registry with no field, and no survey to say one.
        final ToolResult noField = ShownFirst.execute(withRegistry(registry(null, sourceRows())), BuildToolCalls.call(
                ToolName.SURVEY_FEED.id(), "{\"feed\": \"ACME-VPN\", \"build\": \"acme-v1\", \"find\": \"Security\"}"),
                BuildToolCalls.context());
        assertThat(noField.text()).contains("No source type field is known");
        Mockito.verify(streamReader, Mockito.never()).readHead(anyLong(), anyInt(), anyInt());
    }

    @Test
    void findReadsTheNewestStreamsUntilItHasEnoughOfTheRowsRecordsAndCountsThemIntoTheSurvey() {
        sampleFeedInABuild();
        newestFirst(12, 11, 10);
        stream(12, "ACME-VPN", 3_000, sourceLines(30, "Database", "Integration"), false);
        stream(11, "ACME-VPN", 2_000, sourceLines(30, "Security", "Database"), false);
        stream(10, "ACME-VPN", 1_000, sourceLines(30, "Security"), false);
        final SurveyFeedTool finder = withRegistry(registry("source", sourceRows()));
        final BuildToolCalls.FormUser user = BuildToolCalls.user(Map.of("answer", "unused"));

        final Map<String, Object> result = json(ShownFirst.execute(finder,
                BuildToolCalls.call(ToolName.SURVEY_FEED.id(),
                "{\"feed\": \"ACME-VPN\", \"build\": \"acme-v1\", \"find\": \"Security\"}"), user.context()));

        // Newest first, stopping at the first stream that held enough: the oldest isn't read.
        assertThat(result.get("streams_read")).isEqualTo(List.of(12, 11));
        Mockito.verify(streamReader, Mockito.never()).readHead(eq(10L), anyInt(), anyInt());
        final Map<String, Object> found = (Map<String, Object>) result.get("find");
        assertThat(found).containsEntry("found", true).containsEntry("records_found", 15)
                .containsEntry("streams_read", 2).containsEntry("records_of_other_source_types", 45);
        assertThat((List<Map<String, Object>>) found.get("streams_holding")).singleElement()
                .satisfies(stream -> assertThat(stream).containsEntry("stream", 11).containsEntry("records", 15)
                        .containsKey("created"));
        assertThat((Map<String, Object>) found.get("profile")).containsEntry("records_read", 15);
        assertThat((String) result.get("hint")).startsWith("Found 15 record(s) of source type 'Security' in "
                                                           + "stream(s) [11]");
        // Nothing asked: the kind and source type fields are the survey's, or the registry's.
        assertThat(user.shown()).isEmpty();
        // Counted into the build's survey: the row's shapes, every source type's counts, each stream signed for
        // the row alone so a later survey reads it again for the others.
        final Map<String, Object> state = surveyState();
        assertThat(String.valueOf(state.get("shapes"))).contains("Security").doesNotContain("Database");
        assertThat((Map<String, Object>) ((Map<String, Object>) state.get("source_types")).get("values"))
                .containsKeys("Security", "Database", "Integration");
        assertThat(SurveyDoc.readFor(state, 11L)).containsExactly("Security");
        assertThat(SurveyDoc.readFor(state, 12L)).containsExactly("Security");
    }

    // find= reads outside the build's sample, says so, and changes neither the sample nor its gate.
    @Test
    @SuppressWarnings("unchecked")
    void findReadsOutsideTheBuildsSampleSaysSoAndLeavesTheSampleAndItsGate() {
        sampleFeedInABuild();
        newestFirst(12, 11, 10);
        stream(12, "ACME-VPN", 3_000, sourceLines(30, "Database", "Integration"), false);
        stream(11, "ACME-VPN", 2_000, sourceLines(30, "Security", "Database"), false);
        stream(10, "ACME-VPN", 1_000, sourceLines(30, "Security"), false);
        final Map<String, Object> sample = Map.of(SurveySamples.KIND, SurveySamples.STREAMS, SurveySamples.COUNT,
                2, SurveySamples.SAID, "2 streams spread over the feed's life", SurveySamples.IDS, List.of(10, 11));
        world.records().rememberSurveySample("acme-v1", "ACME-VPN", sample);
        final SurveyFeedTool finder = withRegistry(registry("source", sourceRows()));

        final Map<String, Object> result = json(ShownFirst.execute(finder,
                BuildToolCalls.call(ToolName.SURVEY_FEED.id(),
                "{\"feed\": \"ACME-VPN\", \"build\": \"acme-v1\", \"find\": \"Security\"}"),
                BuildToolCalls.context()));

        assertThat(result.get("streams_read")).isEqualTo(List.of(12, 11));
        assertThat((String) result.get("outside_sample")).startsWith("Stream(s) [12] are outside the build's "
                                                                     + "sample (2 streams spread over the feed's "
                                                                     + "life)");
        final Map<String, Object> keptAfter = new LinkedHashMap<>(world.records().surveySample("acme-v1",
                "ACME-VPN").orElseThrow());
        keptAfter.remove("at");
        assertThat(keptAfter).isEqualTo(sample);
        // Stream 11, in the sample, was read for Security alone: not read as sampled.
        final SampleGate.Progress progress = SampleGate.progress(SurveySamples.Kept.of(sample),
                List.of(surveyState()), List.of(meta(10, "ACME-VPN", 1_000), meta(11, "ACME-VPN", 2_000)));
        assertThat(progress.read()).isEmpty();
        assertThat(progress.open()).isFalse();
    }

    @Test
    void findMatchesAsTheRegistryDoesTheFirstRowWinning() {
        // Database records match both rows: the narrower first row takes them, so they aren't the wider row's.
        sampleFeedInABuild();
        newestFirst(12);
        stream(12, "ACME-VPN", 0, sourceLines(30, "Database", "Integration", "Security"), false);
        final SurveyFeedTool finder = withRegistry(registry("source", List.of(
                row("Database", SourceTypeRows.VALUE, "Database"),
                row("Back end", SourceTypeRows.PATTERN, "^(Database|Integration)$"),
                row("Security", SourceTypeRows.VALUE, "Security"))));

        final Map<String, Object> result = json(ShownFirst.execute(finder,
                BuildToolCalls.call(ToolName.SURVEY_FEED.id(),
                "{\"feed\": \"ACME-VPN\", \"build\": \"acme-v1\", \"find\": \"back END\"}"),
                BuildToolCalls.context()));

        assertThat((Map<String, Object>) result.get("find")).containsEntry("source_type", "Back end")
                .containsEntry("records_found", 10);
        assertThat(String.valueOf(result.get("kinds"))).contains("Integration").doesNotContain("Database",
                "Security");
    }

    @Test
    void findInStreamsGivenThatDontHoldTheRowSaysSoAndWhatTheyHold() {
        sampleFeedInABuild();
        stream(7, "ACME-VPN", 0, sourceLines(30, "Database", "Database", "Integration"), false);
        final SurveyFeedTool finder = withRegistry(registry("source", sourceRows()));

        final Map<String, Object> result = json(ShownFirst.execute(finder,
                BuildToolCalls.call(ToolName.SURVEY_FEED.id(),
                "{\"stream_ids\": [7], \"build\": \"acme-v1\", \"find\": \"Security\"}"),
                BuildToolCalls.context()));

        final Map<String, Object> found = (Map<String, Object>) result.get("find");
        assertThat(found).containsEntry("found", false).containsEntry("records_found", 0)
                .containsEntry("values_held", List.of("Database (20)", "Integration (10)"));
        assertThat((Map<String, Object>) found.get("profile")).containsEntry("records_read", 0);
        assertThat((String) result.get("hint")).startsWith("The stream(s) given hold no record of source type "
                                                           + "'Security' (= Security) in the 30 record(s) read")
                .contains("ask for a stream that holds it", "find='Security'");
    }

    @Test
    void findThatReadsEveryStreamWithoutFindingTheRowSaysItMayNotHaveArrived() {
        sampleFeedInABuild();
        newestFirst(12, 11);
        stream(12, "ACME-VPN", 0, sourceLines(30, "Database"), false);
        stream(11, "ACME-VPN", 0, sourceLines(30, "Integration"), false);
        final SurveyFeedTool finder = withRegistry(registry("source", sourceRows()));
        final String args = "{\"feed\": \"ACME-VPN\", \"build\": \"acme-v1\", \"find\": \"Security\"}";

        final Map<String, Object> result = json(ShownFirst.execute(finder,
                BuildToolCalls.call(ToolName.SURVEY_FEED.id(),
                args),
                BuildToolCalls.context()));

        assertThat((Map<String, Object>) result.get("find")).containsEntry("found", false)
                .containsEntry("streams_read", 2);
        assertThat((String) result.get("hint")).startsWith("Not found: none of the 2 stream(s) read")
                .contains("60 record(s)", "may not have arrived");
        // Asked again: every stream has been read for the build.
        final Map<String, Object> again = json(ShownFirst.execute(finder, BuildToolCalls.call(ToolName.SURVEY_FEED.id(),
                args),
                BuildToolCalls.context()));
        assertThat((String) again.get("hint")).startsWith("No stream of feed 'ACME-VPN' is left to search")
                .contains("may not have arrived");
    }

    @Test
    void findStoppedByTheCallsTimeLimitCarriesOnFromTheStreamsItHadNotRead() {
        sampleFeedInABuild();
        newestFirst(12, 11);
        stream(12, "ACME-VPN", 0, sourceLines(30, "Database"), false);
        stream(11, "ACME-VPN", 0, sourceLines(30, "Security"), false);
        // The first stream's read outlasts the call's time limit. The limit is long enough that the call's work
        // before that read can't use it up on a loaded machine (with 50 ms, no stream is read at all), and the read
        // longer still, so the second stream is never reached.
        Mockito.when(streamReader.readHead(eq(12L), anyInt(), anyInt())).thenAnswer(invocation -> {
            Thread.sleep(1_500);
            return new StreamReader.RawHead(sourceLines(30, "Database"), false, 1);
        });
        final SurveyFeedTool finder = withRegistry(registry("source", sourceRows()));
        final String args = "{\"feed\": \"ACME-VPN\", \"build\": \"acme-v1\", \"find\": \"Security\"}";
        final ToolCallContext limited = ToolCallContext.builder(session())
                .userQuestions(UserQuestions.NONE)
                .timeLimit(Duration.ofSeconds(1))
                .build();

        final Map<String, Object> stopped = json(ShownFirst.execute(finder,
                BuildToolCalls.call(ToolName.SURVEY_FEED.id(),
                args),
                limited));
        assertThat(stopped.get("streams_read")).isEqualTo(List.of(12));
        assertThat((String) stopped.get("hint")).contains("time limit for a call stopped the search",
                "again to carry on");

        final Map<String, Object> resumed = json(ShownFirst.execute(finder,
                BuildToolCalls.call(ToolName.SURVEY_FEED.id(),
                args),
                BuildToolCalls.context()));
        assertThat(resumed.get("streams_read")).isEqualTo(List.of(11));
        assertThat((Map<String, Object>) resumed.get("find")).containsEntry("found", true);
    }

    // The feed's streams, as a search newest first finds them.
    private void newestFirst(final long... ids) {
        Mockito.when(streamReader.find(any(), anyInt(), anyBoolean())).thenReturn(new ResultPage<>(
                Arrays.stream(ids)
                        .mapToObj(id -> new MetaRow(meta(id, "ACME-VPN", id * 1_000), null, Map.of()))
                        .toList()));
    }

    private SurveyFeedTool withRegistry(final Map<String, Object> state) {
        final SourceTypeRegistries registered = Mockito.mock(SourceTypeRegistries.class);
        Mockito.when(registered.registry(any(), anyString())).thenReturn(Optional.of(
                new SourceTypeRegistries.Found(null, false, state)));
        return new SurveyFeedTool(streamReader, feedNames, world.guard(),
                new SurveyDocuments(world.guard(), world.documentAccess, new DocumentWrites(world.documentAccess)),
                consent, new FewerStreams(securityContext), world.documentAccess, auditLog, registered, world::records,
                () -> plan, AiConfig::new, Mockito.mock(SecurityContext.class));
    }

    private static Map<String, Object> registry(final String field, final List<Map<String, Object>> rows) {
        final Map<String, Object> state = new LinkedHashMap<>();
        if (field != null) {
            state.put("field", field);
        }
        state.put("rows", rows);
        return state;
    }

    private static List<Map<String, Object>> sourceRows() {
        return List.of(row("Security", SourceTypeRows.VALUE, "Security"),
                row("Database", SourceTypeRows.VALUE, "Database"),
                row("Integration", SourceTypeRows.VALUE, "Integration"));
    }

    private static Map<String, Object> row(final String name, final String match, final String value) {
        return Map.of("name", name, "match", match, "value", value);
    }

    // JSON lines of an application naming the source that wrote each, the sources taking turns, each source's
    // messages of two shapes of its own.
    private static String sourcedLines(final int count, final String... sources) {
        return IntStream.range(0, count)
                .mapToObj(i -> {
                    final String source = sources[i % sources.length];
                    final String key = source.toLowerCase(Locale.ROOT) + (i / sources.length % 2 == 0
                            ? "Started"
                            : "Stopped");
                    return "{\"app\": \"acme\", \"source\": \"" + source + "\", \"message\": \"{\\\"" + key
                           + "\\\": " + i + "}\"}\n";
                })
                .collect(Collectors.joining());
    }

    // JSON lines with a source field, the sources taking turns.
    private static String sourceLines(final int count, final String... sources) {
        return IntStream.range(0, count)
                .mapToObj(i -> "{\"app\": \"acme\", \"source\": \"" + sources[i % sources.length]
                               + "\", \"action\": \"" + (i % 2 == 0
                        ? "start"
                        : "stop") + "\", \"n\": " + i + "}\n")
                .collect(Collectors.joining());
    }

    // The scope the build's source types step records: these source types, matched by their own names.
    @SuppressWarnings("unchecked")
    private void scope(final List<String> names) {
        final SurveyDocuments docs = new SurveyDocuments(world.guard(), world.documentAccess,
                new DocumentWrites(world.documentAccess));
        final FeedSampling.SurveyRecord record = docs.load("acme-v1", "ACME-VPN").orElseThrow();
        final Map<String, Object> state = SurveyDoc.readState(record.text());
        final Map<String, Object> sources = new LinkedHashMap<>((Map<String, Object>) state.get("source_types"));
        sources.put("scope", Map.of("build", "acme-v1", "source_types", names, "rows", SourceTypeScope.kept(
                List.of("Security", "Database", "Integration").stream()
                        .map(name -> new SourceTypeRows.Row(name, SourceTypeRows.VALUE, name))
                        .toList())));
        state.put("source_types", sources);
        docs.write(session(), record, SurveyDoc.render(state));
    }

    private Map<String, Object> surveyState() {
        return SurveyDoc.readState(new SurveyDocuments(world.guard(), world.documentAccess,
                new DocumentWrites(world.documentAccess)).load("acme-v1", "ACME-VPN").orElseThrow().text());
    }

    // Event lines of one host, of a few kinds.
    private static String eventLines(final String host, final int count) {
        final StringBuilder out = new StringBuilder();
        for (int i = 0; i < count; i++) {
            out.append("{\"host\": \"").append(host).append("\", \"EventID\": ").append(4624 + i % 3)
                    .append(", \"user\": \"u").append(i).append("\"}\n");
        }
        return out.toString();
    }

    // JSON lines wrapped with a source field, each source's messages in a format of its own.
    @Test
    void aSourceTypeHeldInsideAFieldIsOfferedAsAReadingAndOneTheUserGivesIsChecked() {
        sampleFeedInABuild();
        stream(7, "ACME-VPN", 0, heldLines(72), false);

        // Without forms: the reading joining the held field's formats is the first candidate, with the formats it
        // reads and the records it gives no value.
        final Map<String, Object> asking = json(call("{\"stream_ids\": [7], \"max_streams\": 1, "
                                                     + "\"build\": \"acme-v1\"}"));
        assertThat(asking).containsEntry("status", "needs_source_type_field");
        final Map<String, Object> first = ((List<Map<String, Object>>) asking.get("candidates")).getFirst();
        assertThat(first).containsEntry("field", "event>logger_name | event>xml:@logger")
                .containsEntry("no_value", 12);
        assertThat((Map<String, Object>) first.get("formats")).containsOnlyKeys("json", "kv", "xml");
        assertThat(String.valueOf(asking.get("held"))).contains("(no value)", "last resort");

        // Given as the user said it, spelt as the records spell the field, and counted by its values.
        final Map<String, Object> given = json(call("{\"stream_ids\": [7], \"max_streams\": 1, \"build\": "
                                                    + "\"acme-v1\", \"source_type_field\": \"EVENT>logger_name | "
                                                    + "event>xml:@logger\"}"));
        final Map<String, Object> sources = (Map<String, Object>) given.get("source_types");
        assertThat(sources).containsEntry("field", "event>logger_name | event>xml:@logger");
        assertThat((Map<String, Object>) sources.get("records_read_by_value")).containsKeys("com.x.Auth",
                "com.x.Db", "com.x.Xml");
    }

    @Test
    void aReadingWithItsStepWrittenAsAnEntityIsTakenAsTheReadingAndSaidSo() {
        askedInChat();
        // The agent may send event&gt;logger_name, which must not be refused as naming no field.
        sampleFeedInABuild();
        stream(7, "ACME-VPN", 0, heldLines(72), false);

        final Map<String, Object> given = json(call("{\"stream_ids\": [7], \"max_streams\": 1, \"build\": "
                                                    + "\"acme-v1\", \"source_type_field\": \"event&gt;logger_name | "
                                                    + "event&gt;xml:@logger\"}"));

        final Map<String, Object> sources = (Map<String, Object>) given.get("source_types");
        assertThat(sources).containsEntry("field", "event>logger_name | event>xml:@logger");
        assertThat(given).containsEntry(SurveyFeedTool.ESCAPED_STEP_KEY, SurveyFeedTool.ESCAPED_STEP_NOTE);
    }

    @Test
    void anAggregatedFeedReadByAHeldSourceTypeIsAskedNoKindFieldAndKeepsItsKindsWithinSourceTypes() {
        // A held source type reading, `event>logger_name`, must set its records aside, or the kind field is chosen over
        // every source type's records together, and only the outer fields they share are put to the user. Here `tier`
        // repeats across the feed and would be offered.
        sampleFeedInABuild();
        final StringBuilder lines = new StringBuilder();
        for (int i = 0; i < 60; i++) {
            final String event = "{\"logger_name\": \"com.x." + List.of("Auth", "Db").get(i % 2)
                                 + "\", \"user\": \"u" + i + "\"}";
            lines.append("{\"tier\": \"").append(List.of("gold", "silver", "bronze").get(i % 3))
                    .append("\", \"event\": ").append(JsonUtil.writeValueAsString(event, false)).append("}\n");
        }
        stream(7, "ACME-VPN", 0, lines.toString(), false);
        final BuildToolCalls.FormUser user = BuildToolCalls.user(Map.of("answer", "unused"));

        final Map<String, Object> surveyed = json(call("{\"stream_ids\": [7], \"max_streams\": 1, \"build\": "
                                                       + "\"acme-v1\", \"source_type_field\": "
                                                       + "\"event>logger_name\"}", user.context()));

        assertThat(user.shown()).noneSatisfy(message -> assertThat(message).contains("tier"));
        assertThat(surveyed).containsKey("streams_read");
        final Map<String, Object> kinds = (Map<String, Object>) surveyed.get(SurveyDoc.KIND_FIELDS);
        assertThat(kinds).containsEntry("fields", List.of()).containsEntry("by", SurveyDoc.WITHIN_SOURCE_TYPES)
                .containsEntry("within", "event>logger_name");
        assertThat(SurveyDoc.withinSourceTypes((Map<String, Object>) surveyState().get(SurveyDoc.KIND_FIELDS)))
                .isTrue();
        final String doc = new SurveyDocuments(world.guard(), world.documentAccess,
                new DocumentWrites(world.documentAccess)).load("acme-v1", "ACME-VPN").orElseThrow().text();
        assertThat(doc).contains("told apart within each source type, not across the feed");

        // Kept: the next call asks nothing either, and the shapes aren't all signed as one kind.
        final Map<String, Object> again = json(call("{\"stream_ids\": [7], \"max_streams\": 1, \"build\": "
                                                    + "\"acme-v1\"}", user.context()));
        assertThat(user.shown()).noneSatisfy(message -> assertThat(message).contains("tier"));
    }

    @Test
    void aHeldReadingThatIsNoneOrReadsNothingIsRefused() {
        sampleFeedInABuild();
        stream(7, "ACME-VPN", 0, heldLines(36), false);

        assertThat(call("{\"stream_ids\": [7], \"max_streams\": 1, \"build\": \"acme-v1\", "
                        + "\"source_type_field\": \"event>a>b>c>d\"}").text()).contains("isn't a reading", "at most 3");
        assertThat(call("{\"stream_ids\": [7], \"max_streams\": 1, \"build\": \"acme-v1\", "
                        + "\"source_type_field\": \"event>nothing_here\"}").text())
                .contains("reads no value from any of the", "plain text is never read");
        assertThat(call("{\"stream_ids\": [7], \"max_streams\": 1, \"build\": \"acme-v1\", "
                        + "\"source_type_field\": \"nothing>logger_name\"}").text())
                .contains("names no field of the records");
        assertThat(call("{\"stream_ids\": [7], \"max_streams\": 1, \"build\": \"acme-v1\", "
                        + "\"source_type_field\": \"meta:Feed>x\"}").text()).contains("read whole");
    }

    @Test
    void aPairOfReadingsIsOfferedWithItsEvidenceAndAPairTheUserGivesIsCountedByItsKeys() {
        sampleFeedInABuild();
        stream(7, "ACME-VPN", 0, pairLines(8), false);

        // Without forms: the pair first, with what it rests on and the rows proposed for it.
        final Map<String, Object> asking = json(call("{\"stream_ids\": [7], \"max_streams\": 1, "
                                                     + "\"build\": \"acme-v1\"}"));
        assertThat(asking).containsEntry("status", "needs_source_type_field");
        final Map<String, Object> first = ((List<Map<String, Object>>) asking.get("candidates")).getFirst();
        assertThat(first).containsEntry("field", "system + event>logger_name")
                .containsEntry("combination", List.of("system", "event>logger_name"));
        assertThat((List<String>) first.get("evidence")).anySatisfy(line -> assertThat(line)
                .startsWith("within system = "));
        assertThat((List<String>) first.get("rows_proposed")).contains(
                "Teams System = Teams + = System (8 records)");
        assertThat(String.valueOf(asking.get("held"))).contains("combination", "never add a part of your own");

        // Given as the user said it, spelt as the records spell it, and counted by its keys.
        final Map<String, Object> given = json(call("{\"stream_ids\": [7], \"max_streams\": 1, \"build\": "
                                                    + "\"acme-v1\", \"source_type_field\": \"SYSTEM + "
                                                    + "event>logger_name\"}"));
        final Map<String, Object> sources = (Map<String, Object>) given.get("source_types");
        assertThat(sources).containsEntry("field", "system + event>logger_name");
        assertThat((Map<String, Object>) sources.get("records_read_by_value")).containsOnlyKeys(
                "Teams ‖ System", "Teams ‖ Application", "Skype ‖ System", "Skype ‖ Application");
    }

    @Test
    void aCombinationThatIsNoneOrWhosePartReadsNothingIsRefused() {
        sampleFeedInABuild();
        stream(7, "ACME-VPN", 0, pairLines(4), false);

        assertThat(call("{\"stream_ids\": [7], \"max_streams\": 1, \"build\": \"acme-v1\", "
                        + "\"source_type_field\": \"system + event>nothing\"}").text())
                .contains("its part 'event>nothing' reads no value");
        assertThat(call("{\"stream_ids\": [7], \"max_streams\": 1, \"build\": \"acme-v1\", "
                        + "\"source_type_field\": \"system + meta:Feed\"}").text())
                .contains("isn't a reading", "never a part");
        assertThat(call("{\"stream_ids\": [7], \"max_streams\": 1, \"build\": \"acme-v1\", "
                        + "\"source_type_field\": \"system + host + event>a + event>b + event>c\"}").text())
                .contains("at most 4 parts, not 5");
    }

    // A wrapper's `system` (Teams or Skype) and, inside the JSON its `event` holds, `logger_name` (System or
    // Application): each pair's events with keys of their own, two kinds each.
    private static String pairLines(final int perPair) {
        final StringBuilder out = new StringBuilder();
        final String[][][] keys = {{{"cpu", "memory"}, {"call_id", "meeting_id"}},
                {{"disk", "network"}, {"codec", "jitter"}}};
        int n = 0;
        for (int s = 0; s < 2; s++) {
            for (int l = 0; l < 2; l++) {
                for (int i = 0; i < perPair; i++) {
                    final String event = "{\"logger_name\": \"" + List.of("System", "Application").get(l)
                                         + "\", \"" + keys[s][l][i % 2] + "\": \"v" + i + "\", \"" + keys[s][l][0]
                                         + "_" + s + l + "\": " + i + "}";
                    out.append("{\"system\": \"").append(List.of("Teams", "Skype").get(s)).append("\", \"host\": \"h")
                            .append(n++ % 2).append("\", \"event\": ").append(JsonUtil.writeValueAsString(event, false))
                            .append("}\n");
                }
            }
        }
        return out.toString();
    }

    // A wrapper whose `event` holds JSON naming its logger, key=value pairs, XML naming it in an attribute, or text.
    private static String heldLines(final int count) {
        final StringBuilder out = new StringBuilder();
        for (int i = 0; i < count; i++) {
            final boolean even = i / 6 % 2 == 0;
            final String event = switch (i % 6) {
                case 0, 1 -> even
                        ? "{\"logger_name\": \"com.x.Auth\", \"action\": \"login\", \"user\": \"u" + i
                          + "\", \"client\": \"10.0.0." + i % 9 + "\"}"
                        : "{\"logger_name\": \"com.x.Auth\", \"action\": \"logout\", \"user\": \"u" + i
                          + "\", \"session\": \"s" + i + "\"}";
                case 2 -> even
                        ? "{\"logger_name\": \"com.x.Db\", \"query\": \"select " + i + "\", \"rows\": " + i + "}"
                        : "{\"logger_name\": \"com.x.Db\", \"query\": \"update " + i + "\", \"table\": \"t" + i % 4
                          + "\"}";
                case 3 -> even
                        ? "logger_name=com.x.Db query=\"select " + i + "\" rows=" + i
                        : "logger_name=com.x.Mail from=a" + i + "@x.org to=b@x.org size=" + i;
                case 4 -> even
                        ? "<Log logger=\"com.x.Xml\"><Op>read</Op><Path>/data/" + i + "</Path></Log>"
                        : "<Log logger=\"com.x.Xml\"><Op>write</Op><Size>" + i + "</Size></Log>";
                default -> "User u" + i + " logged in from the portal after " + i + " tries";
            };
            out.append("{\"system\": \"Teams\", \"host\": \"h").append(i % 3).append("\", \"event\": ")
                    .append(JsonUtil.writeValueAsString(event, false)).append("}\n");
        }
        return out.toString();
    }

    private static String wrappedLines(final int count) {
        final StringBuilder out = new StringBuilder();
        for (int i = 0; i < count; i++) {
            final String message = switch (i % 3) {
                case 0 -> "{\\\"eventType\\\": \\\"" + (i % 2 == 0
                        ? "login"
                        : "logout") + "\\\", \\\"outcome\\\": \\\"failure\\\"}";
                case 1 -> i % 2 == 0
                        ? "Executing query took " + i + "ms"
                        : "Connection pool grew to " + i;
                default -> "Request: <Envelope><Body>" + i + "</Body></Envelope>";
            };
            final String source = List.of("Security", "Database", "Integration").get(i % 3);
            out.append("{\"app\": \"acme\", \"source\": \"").append(source).append("\", \"message\": \"")
                    .append(message).append("\"}\n");
        }
        return out.toString();
    }

    @Test
    void aKindFieldTheUserGivesIsSpeltAsTheRecordsSpellItOrRefusedWhenTheyLackIt() {
        sampleFeedInABuild();
        stream(7, "ACME-VPN", 0, msgActCsv(), false);

        final Map<String, Object> cased = json(call("{\"stream_ids\": [7], \"max_streams\": 1, "
                                                    + "\"build\": \"acme-v1\", \"kind_field\": \"MSG_ACT\"}"));
        assertThat(cased.get(SurveyDoc.KIND_FIELDS)).isEqualTo(Map.of("fields", List.of("msg_act"), "by", "user"));
        assertThat(call("{\"stream_ids\": [7], \"max_streams\": 1, \"build\": \"acme-v1\", "
                        + "\"kind_field\": \"verdict\"}").text())
                .contains("names no field of the records", "msg_act");
    }

    @Test
    void anotherKindFieldTheUserGivesStartsTheSurveyAfresh() {
        sampleFeedInABuild();
        stream(7, "ACME-VPN", 0, msgActCsv(), false);
        json(call("{\"stream_ids\": [7], \"max_streams\": 1, \"build\": \"acme-v1\", "
                  + "\"kind_field\": \"msg_act\"}"));

        final Map<String, Object> afresh = json(call("{\"stream_ids\": [7], \"max_streams\": 1, "
                                                     + "\"build\": \"acme-v1\", \"kind_field\": \"direction\"}"));

        assertThat(afresh.get(SurveyDoc.KIND_FIELDS)).isEqualTo(Map.of("fields", List.of("direction"), "by",
                "user"));
        assertThat((String) afresh.get("kind_field_changed")).contains("started afresh");
        assertThat(String.valueOf(afresh.get("kinds"))).contains("row:direction=inbound")
                .doesNotContain("msg_act=");
    }

    @Test
    void theUserMayGoAheadWithTheSurveyAsItIs() {
        // A feed's survey that can't be covered, the user asking to go ahead with a limited sample: the go-ahead is
        // recorded, or the agent keeps surveying.
        sampleFeedInABuild();
        stream(7, "ACME-VPN", 0, logins(3), false);
        json(call("{\"stream_ids\": [7], \"max_streams\": 1, \"build\": \"acme-v1\"}"));

        // Without forms, "true" alone isn't the user's word: the agent asks them.
        assertThat(json(call("{\"feed\": \"ACME-VPN\", \"build\": \"acme-v1\", \"accept_as_is\": \"true\"}")))
                .containsEntry("status", "needs_user");
        // The user says no: the survey goes on.
        assertThat(json(call("{\"feed\": \"ACME-VPN\", \"build\": \"acme-v1\", \"accept_as_is\": "
                             + "\"no, keep going\"}"))).containsKey("user_says").doesNotContainKey("saturated");

        final BuildToolCalls.FormUser user = BuildToolCalls.user(Map.of("answer", SurveyFeedTool.ACCEPT));
        final Map<String, Object> accepted = json(call("{\"feed\": \"ACME-VPN\", \"build\": \"acme-v1\", "
                                                       + "\"accept_as_is\": \"true\"}", user.context()));

        // No internal tool's name in the form (e.g. review_coverage).
        assertThat(user.shown()).singleElement().asString().contains("1 stream(s) of feed 'ACME-VPN' surveyed",
                "until the coverage review finds them").doesNotContain("review_coverage");
        assertThat(accepted).containsEntry("saturated", true).containsKey(SurveyDoc.ACCEPTED);
        assertThat((String) accepted.get("coverage")).startsWith("covered as far as the user chose");
    }

    @Test
    void aYesTypedInTheGoAheadFormGoesAheadAsEveryFormsYesDoes() {
        sampleFeedInABuild();
        stream(7, "ACME-VPN", 0, logins(3), false);
        json(call("{\"stream_ids\": [7], \"max_streams\": 1, \"build\": \"acme-v1\"}"));
        final BuildToolCalls.FormUser user = BuildToolCalls.user(Map.of("answer", "Confirmed"));

        final Map<String, Object> accepted = json(call("{\"feed\": \"ACME-VPN\", \"build\": \"acme-v1\", "
                                                       + "\"accept_as_is\": \"true\"}", user.context()));

        assertThat(accepted).containsEntry("saturated", true).containsKey(SurveyDoc.ACCEPTED);
    }

    @Test
    void theUsersGoAheadStandsUntilReadingOnFindsANewKindOfEvent() {
        // The go-ahead stands unless reading on finds new shapes.
        sampleFeedInABuild();
        stream(7, "ACME-VPN", 0, logins(3), false);
        json(call("{\"stream_ids\": [7], \"max_streams\": 1, \"build\": \"acme-v1\"}"));
        final BuildToolCalls.FormUser user = BuildToolCalls.user(Map.of("answer", SurveyFeedTool.ACCEPT));
        json(call("{\"feed\": \"ACME-VPN\", \"build\": \"acme-v1\", \"accept_as_is\": \"true\"}",
                user.context()));
        stream(8, "ACME-VPN", 1, logins(2), false);

        final Map<String, Object> same = json(call("{\"stream_ids\": [8], \"build\": \"acme-v1\"}"));

        assertThat(same).containsEntry("new_kinds", 0).containsEntry("saturated", true);
        assertThat((String) same.get("coverage")).startsWith("covered as far as the user chose");
        assertThat(surveyState()).containsKey(SurveyDoc.ACCEPTED);
        stream(9, "ACME-VPN", 2, "time=2026-10-01T11:00:00Z action=logout session=s1\n", false);

        final Map<String, Object> found = json(call("{\"stream_ids\": [9], \"build\": \"acme-v1\"}"));

        assertThat(found).containsEntry("new_kinds", 1).containsKey("go_ahead");
        assertThat(surveyState()).doesNotContainKey(SurveyDoc.ACCEPTED);
    }

    @Test
    void acceptAsIsWithNothingSurveyedYetIsSetAsideAndTheSurveyReads() {
        // Before, refused as "nothing surveyed yet": a call more to survey what the agent could have been surveying.
        sampleFeedInABuild();
        stream(7, "ACME-VPN", 0, logins(3), false);
        final BuildToolCalls.FormUser user = BuildToolCalls.user(Map.of("answer", SurveyFeedTool.ACCEPT));

        final Map<String, Object> result = json(call("{\"stream_ids\": [7], \"build\": \"acme-v1\", "
                                                     + "\"accept_as_is\": \"true\"}", user.context()));

        assertThat(user.shown()).as("no coverage form").isEmpty();
        assertThat(result).as("%s", result).containsKey(SurveyFeedTool.ACCEPT_SET_ASIDE_KEY)
                .doesNotContainKey(SurveyDoc.ACCEPTED);
        assertThat(JsonValues.listOrEmpty(result.get("streams_read"))).hasSize(1);
    }

    @Test
    void theUsersYesInTheChatIsTakenAsAcceptAsIsTrue() {
        // Told to ask the user in the chat and pass their answer, an agent may pass 'true' for their yes; refused, it
        // would be told to ask them again, for ever.
        sampleFeedInABuild();
        stream(7, "ACME-VPN", 0, logins(3), false);
        json(call("{\"stream_ids\": [7], \"max_streams\": 1, \"build\": \"acme-v1\"}"));
        final String args = "{\"feed\": \"ACME-VPN\", \"build\": \"acme-v1\", \"accept_as_is\": \"true\"}";
        assertThat(json(call(args))).containsEntry("status", "needs_user");

        final Map<String, Object> accepted = json(call(args));

        assertThat(accepted).as("%s", accepted).containsEntry("saturated", true).containsKey(SurveyDoc.ACCEPTED);
    }

    @Test
    void aStreamTooBigToReadFurtherIsSettledWhenTheUserStopsThere() {
        // Three 20,000-30,000-record streams that can never be reported read whole: the user choosing to stop and
        // accept them is recorded, rather than the agent being told to raise max_chars_per_stream.
        sampleFeedInABuild();
        final Meta meta = meta(7, "ACME-VPN", 0);
        Mockito.when(streamReader.meta(7L)).thenReturn(meta);
        // More parts than a call reads.
        Mockito.when(streamReader.readHead(eq(7L), anyInt(), anyInt()))
                .thenReturn(new StreamReader.RawHead(logins(3), false, 25));
        final String args = "{\"stream_ids\": [7], \"max_streams\": 1, \"build\": \"acme-v1\"";

        final Map<String, Object> asked = json(call(args + "}"));
        // Said plainly: how much was read, and why no more can be (not "records read: per_stream").
        // The parts read named (not "can't read further into it" of a stream of 787 parts).
        assertThat((String) asked.get("coverage")).startsWith("NOT COVERED: The survey read only part of stream 7, "
                                                             + "too big to read whole in one go. Stream 7: 60 "
                                                             + "records from parts 0, 1, 2, 3, 5, 6, …, 18, 20, 21, "
                                                             + "22 and 24; it has 25 parts, more than a call reads "
                                                             + "(20), so 20 were read, spread through it");
        assertThat((String) asked.get("hint")).contains("stop and accept", "Don't raise max_chars_per_stream");

        final Map<String, Object> stopped = json(call(args + ", \"read_deeper\": \"stop\"}"));
        assertThat(stopped).containsEntry("saturated", true)
                .containsEntry(SurveyDoc.STOPPED_STREAMS, List.of(7));
        assertThat((String) stopped.get("coverage")).startsWith("covered as far as the user chose: stream(s) [7]");
        // Kept: read again, the stream isn't asked about, and the survey stays covered.
        final Map<String, Object> again = json(call(args + "}"));
        assertThat(again).containsEntry("saturated", true);
    }

    // A CSV mail log whose kind is in msg_act, a name nothing knows.
    private static String msgActCsv() {
        final StringBuilder text = new StringBuilder("timestamp,sender,subject,msg_act,direction\n");
        for (int i = 0; i < 30; i++) {
            text.append("2026-11-11T08:%02d:04Z,u%d@example.com,Subject %d,%s,%s\n".formatted(i, i, i,
                    List.of("allow", "quarantine", "reject").get(i % 3), i % 2 == 0
                            ? "inbound"
                            : "outbound"));
        }
        return text.toString();
    }

    // The build's feed, which the sample streams were uploaded to.
    // Key=value login records, one a line.
    private static String logins(final int count) {
        return IntStream.range(0, count)
                .mapToObj(i -> "time=2026-10-01T10:%02d:00Z action=login user=u%d\n".formatted(i, i))
                .collect(Collectors.joining());
    }

    private void sampleFeedInABuild() {
        final DocRef feed = world.inBuild("acme-v1", FeedDoc.TYPE, "ACME-VPN", "feed-1");
        Mockito.when(feedNames.feedsNamed("ACME-VPN")).thenReturn(List.of(feed));
    }

    private Meta stream(final long id, final String feed, final long createMs, final String text,
                        final boolean truncated) {
        final Meta meta = meta(id, feed, createMs);
        Mockito.when(streamReader.meta(id)).thenReturn(meta);
        Mockito.when(streamReader.readHead(eq(id), anyInt(), anyInt()))
                .thenReturn(new StreamReader.RawHead(text, truncated, 1));
        return meta;
    }

    private static Meta meta(final long id, final String feed, final long createMs) {
        return Meta.builder().id(id).feedName(feed).typeName("Raw Events").status(Status.UNLOCKED)
                .createMs(createMs).build();
    }

    private static ToolSession session() {
        return new ToolSession(ToolSession.Kind.MCP, "mcp-session-1",
                new ToolCaller(ToolCaller.Kind.EXTERNAL_CLIENT, "A test client"));
    }

    // The source type field form's detail moved to a table shown before a short form (the form's message would
    // otherwise grow to about 900 characters, every candidate's values, evidence and what was read in it).

    @Test
    @SuppressWarnings("unchecked")
    void inTheChatTheSourceTypeFieldTableIsShownRightAboveAShortFormInTheSameCall() {
        sampleFeedInABuild();
        stream(7, "ACME-VPN", 0, wrappedLines(60), false);
        final ChatTableUser user = ChatTableUser.answering(Map.of("answer", "source (3 values)"));

        final Map<String, Object> surveyed = json(user.run(BuildToolCalls.call(ToolName.SURVEY_FEED.id(),
                "{\"stream_ids\": [7], \"max_streams\": 1, \"build\": \"acme-v1\"}"), tool::execute,
                user::context));

        // The table first, the form straight after it, each once though the call was made again with the answer.
        assertThat(user.chat()).hasSize(2);
        // Headed by its form's title.
        assertThat(user.chat().getFirst()).isEqualTo(ChatTableUser.TABLE + "**" + SourceFieldForm.TITLE + "**");
        assertThat(user.tables().getFirst()).startsWith("**" + SourceFieldForm.TITLE + "**\n\n"
                                                        + "| Field | Values (share of 60 records) | Told apart by |");
        assertThat(user.chat().get(1)).startsWith(ChatTableUser.FORM);
        assertThat(user.tables()).singleElement().asString()
                .contains("| source | Security 33%, Database 33%, Integration 33% | ",
                        "message>eventType, message>outcome only in Security",
                        "xml Envelope messages only in Integration")
                .containsPattern("Read from the first \\d+ records of 1 stream \\(the newest, 7\\) so far\\.")
                .doesNotContain("Suggested", "assistant", "max_records");
        final String form = user.forms().getFirst();
        assertThat(form).contains("Feed 'ACME-VPN' looks like it mixes several sources. Which field in the table "
                                  + "above says which source each record came from?")
                .doesNotContain("Told apart by", "Security", "Read from", "Suggested");
        assertThat(form.length()).isLessThan(200);
        final Map<String, Object> sources = (Map<String, Object>) surveyed.get("source_types");
        assertThat(sources).containsEntry("field", "source").containsEntry("by", "user");
    }

    @Test
    @SuppressWarnings("unchecked")
    void overMcpTheSourceTypeFieldTableComesBackFirstAndTheShortFormFollowsOnTheCallAfter() {
        sampleFeedInABuild();
        stream(7, "ACME-VPN", 0, wrappedLines(60), false);
        // Answered by the field's name, in another case.
        final BuildToolCalls.FormUser user = BuildToolCalls.user(Map.of("answer", "SOURCE"));
        final String args = "{\"stream_ids\": [7], \"max_streams\": 1, \"build\": \"acme-v1\"}";

        final Map<String, Object> shown = json(callOnce(args, user.context()));

        assertThat(shown).containsEntry("status", "needs_showing").doesNotContainKey("streams_read");
        assertThat(String.valueOf(shown.get("table")))
                .startsWith("| Field | Values (share of 60 records) | Told apart by |")
                .contains("| source | Security 33%, Database 33%, Integration 33% | ");
        assertThat(String.valueOf(shown.get("hint"))).startsWith("Show the table to the user in your reply, as it is, "
                                                                 + "whole")
                .contains("call survey_feed again with the same arguments");
        assertThat(user.shown()).isEmpty();

        final Map<String, Object> chosen = json(callOnce(args, user.context()));

        assertThat(user.shown()).singleElement().asString()
                .contains("looks like it mixes several sources", "the table above")
                .doesNotContain("Told apart by", "Read from");
        final Map<String, Object> answer = (Map<String, Object>) ((Map<String, Object>) user.schemas().getFirst()
                .get("properties")).get("answer");
        assertThat(FormFields.offered(answer)).containsExactly("source (3 values)",
                SourceTypeFields.NOT_AGGREGATED);
        assertThat((Map<String, Object>) chosen.get("source_types")).containsEntry("field", "source")
                .containsEntry("by", "user");
    }

    @Test
    @SuppressWarnings("unchecked")
    void anOptionAsTheLongerFormOfferedItBeforeIsStillTakenForItsField() {
        sampleFeedInABuild();
        stream(7, "ACME-VPN", 0, wrappedLines(60), false);
        final ChatTableUser user = ChatTableUser.answering(Map.of("answer",
                "source (3 values in 60 records of 1 stream: Security 33%, Database 33%, Integration 33%)"));

        final Map<String, Object> surveyed = json(user.run(BuildToolCalls.call(ToolName.SURVEY_FEED.id(),
                "{\"stream_ids\": [7], \"max_streams\": 1, \"build\": \"acme-v1\"}"), tool::execute,
                user::context));

        assertThat((Map<String, Object>) surveyed.get("source_types")).containsEntry("field", "source");
    }

    // A call starting more than 90 s after the table was shown to a client over /mcp shows it again, saying why, before
    // the form (as the Data names' table is).
    @Test
    @SuppressWarnings("unchecked")
    void overMcpALateCallShowsTheSourceTypeFieldTableAgainSayingWhy() {
        sampleFeedInABuild();
        stream(7, "ACME-VPN", 0, wrappedLines(60), false);
        final BuildToolCalls.FormUser user = BuildToolCalls.user(Map.of("answer", "source"));
        final String args = "{\"stream_ids\": [7], \"max_streams\": 1, \"build\": \"acme-v1\"}";
        assertThat(json(callOnce(args, user.context()))).containsEntry("status", "needs_showing");
        final Map<String, Object> mark = new LinkedHashMap<>(JsonValues.mapOrEmpty(
                world.records().draftChoice("acme-v1", SourceFieldForm.SHOWN).orElseThrow()));
        mark.put("at", System.currentTimeMillis() - 250_000);
        world.records().rememberDraftChoice("acme-v1", SourceFieldForm.SHOWN, mark);

        final Map<String, Object> late = json(callOnce(args, user.context()));

        assertThat(late).containsEntry("status", "needs_showing");
        assertThat(String.valueOf(late.get("hint"))).startsWith("Shown again: 4 min 10 s passed since it was shown, "
                                                                + "more than 90 s; show it and call survey_feed again "
                                                                + "with the same arguments straight after, in the "
                                                                + "same turn. ");
        assertThat(user.shown()).isEmpty();

        // Made again straight after: the form follows.
        final Map<String, Object> chosen = json(callOnce(args, user.context()));
        assertThat(user.shown()).hasSize(1);
        assertThat((Map<String, Object>) chosen.get("source_types")).containsEntry("field", "source");
    }

    @Test
    void theChatMakingTheCallAgainWithTheAnswerDoesNotShowTheTableAgainThoughItsCountsChanged() {
        // The values counted past the heads change between the call that asked and the call made again with the
        // answer: the table is told apart by the fields it offers, not its counts.
        sampleFeedInABuild();
        stream(7, "ACME-VPN", 0, sourcedLines(40, "Security", "Database"), true);
        final List<StreamReader.Window> asked = List.of(new StreamReader.Window(sourcedLines(20, "Mail",
                "Security"), 5_001, 4_000_000));
        final List<StreamReader.Window> madeAgain = List.of(new StreamReader.Window(sourcedLines(20, "Mail",
                "Audit"), 5_001, 4_000_000));
        Mockito.when(streamReader.readWindows(eq(7L), eq(0), anyLong(), anyInt(), anyInt())).thenReturn(asked)
                .thenReturn(madeAgain);
        final ChatTableUser user = new ChatTableUser((message, form) -> {
            if (message.contains("mixes several sources")) {
                return Map.of("answer", "source");
            }
            throw new IllegalStateException(PAST_SOURCE_FORM);
        });

        // The call goes on to ask how far to read the stream's part, read only in part: not answered here.
        final Throwable past = catchThrowable(() -> user.run(BuildToolCalls.call(ToolName.SURVEY_FEED.id(),
                "{\"stream_ids\": [7], \"max_streams\": 1, \"build\": \"acme-v1\"}"), tool::execute,
                user::context));

        assertThat(past).hasMessage(PAST_SOURCE_FORM);
        final String headed = "**" + SourceFieldForm.TITLE + "**\n\n| Field |";
        assertThat(user.tables()).filteredOn(table -> table.startsWith(headed)).hasSize(1);
        assertThat(world.records().sourceTypeAnswer("acme-v1", "ACME-VPN")).containsEntry("field", "source");
    }

    @Test
    @SuppressWarnings("unchecked")
    void aHeldReadingsRowSaysTheFormatsItReadsAndTheRecordsWithNoValue() {
        sampleFeedInABuild();
        stream(7, "ACME-VPN", 0, heldLines(72), false);
        final ChatTableUser user = ChatTableUser.answering(Map.of("answer", SourceTypeFields.NOT_AGGREGATED));

        json(user.run(BuildToolCalls.call(ToolName.SURVEY_FEED.id(), "{\"stream_ids\": [7], \"max_streams\": 1, "
                                                               + "\"build\": \"acme-v1\"}"), tool::execute,
                user::context));

        assertThat(user.tables().getFirst()).contains("| event>logger_name \\| event>xml:@logger | ",
                "read inside a held field (json ", "12 records with no value");
        assertThat(user.forms().getFirst().length()).isLessThan(200);
    }

    @Test
    @SuppressWarnings("unchecked")
    void aPairOfReadingsRowSaysWhyItIsOfferedAndTheSourceTypesProposedAndIsOfferedByItsLabel() {
        sampleFeedInABuild();
        stream(7, "ACME-VPN", 0, pairLines(8), false);
        final List<List<String>> offered = new ArrayList<>();
        final ChatTableUser user = new ChatTableUser((message, form) -> {
            final Map<String, Object> answer = (Map<String, Object>) ((Map<String, Object>) form.get("properties"))
                    .get("answer");
            offered.add(FormFields.offered(answer));
            return Map.of("answer", offered.getFirst().getFirst());
        });

        final Map<String, Object> surveyed = json(user.run(BuildToolCalls.call(ToolName.SURVEY_FEED.id(),
                "{\"stream_ids\": [7], \"max_streams\": 1, \"build\": \"acme-v1\"}"), tool::execute,
                user::context));

        assertThat(user.tables().getFirst()).contains("| system + event>logger_name | 4 pairs", "within system = ",
                "proposed source types: Skype Application, Skype System, Teams Application, Teams System");
        assertThat(offered.getFirst().getFirst()).startsWith("system + event>logger_name (");
        assertThat((Map<String, Object>) surveyed.get("source_types"))
                .containsEntry("field", "system + event>logger_name");
    }

    private ToolResult call(final String arguments) {
        return call(arguments, BuildToolCalls.context());
    }

    // The agent was told to ask the user which field says each record's source, in this session without forms: the
    // field it gives next is the user's answer.
    private void askedInChat() {
        consent.askInChat(BuildToolCalls.context(), ToolName.SURVEY_FEED.id(), SurveyFeedTool.SOURCE_FIELD_QUESTION);
    }

    // The call as an agent following its hint makes it: where the source type field's table comes back first (a
    // client over /mcp), shown, and the call made again with the same arguments for its form.
    private ToolResult call(final String arguments, final ToolCallContext context) {
        final ToolResult result = callOnce(arguments, context);
        if (result.isError() || !result.text().startsWith("{")) {
            return result;
        }
        final Map<?, ?> read = JsonUtil.readValue(result.text(), Map.class);
        if (!"needs_showing".equals(read.get("status"))) {
            return result;
        }
        tablesShown.add(String.valueOf(read.get("table")));
        return callOnce(arguments, context);
    }

    private ToolResult callOnce(final String arguments, final ToolCallContext context) {
        final ToolCall call = BuildToolCalls.call(ToolName.SURVEY_FEED.id(), arguments);
        return ShownFirst.execute(tool, call, context);
    }

    private static Map<String, Object> json(final ToolResult result) {
        assertThat(result.isError()).as(result.text()).isFalse();
        return new LinkedHashMap<>(JsonUtil.readValue(result.text(), Map.class));
    }

    // The source type field's form, as Stroom AI's chat answers it: the run stops to wait for the answer, and the call
    // is made again once the user has given it (not asked three times, the field's values read again in between).

    @Test
    @SuppressWarnings("unchecked")
    void theSourceTypeFieldsFormIsKeyedByItsFieldsSoAnotherValueSeenAsksNoSecondForm() {
        sampleFeedInABuild();
        stream(7, "ACME-VPN", 0, sourcedLines(40, "Security", "Database"), false);
        final String args = "{\"stream_ids\": [7], \"max_streams\": 1, \"build\": \"acme-v1\"}";
        final WaitingUser user = new WaitingUser("source (");
        assertThat(user.callWaiting(() -> call(args, user.context()))).isTrue();
        assertThat(user.shown()).singleElement().asString().contains("looks like it mixes several sources");
        assertThat(tablesShown).singleElement().asString().contains("| source | Security 50%, Database 50% |");

        // Made again once answered, its head now showing one more value: the answer is the form's, not asked again.
        stream(7, "ACME-VPN", 0, sourcedLines(40, "Security", "Database", "Mail"), false);
        final Map<String, Object> chosen = json(call(args, user.context()));

        assertThat(user.shown()).as("forms shown").hasSize(1);
        assertThat((Map<String, Object>) chosen.get("source_types")).containsEntry("field", "source")
                .containsEntry("by", "user");
    }

    @Test
    void anotherSetOfCandidateFieldsIsStillAsked() {
        sampleFeedInABuild();
        stream(7, "ACME-VPN", 0, sourcedLines(40, "Security", "Database"), false);
        final String args = "{\"stream_ids\": [7], \"max_streams\": 1, \"build\": \"acme-v1\"}";
        final WaitingUser user = new WaitingUser("source (");
        assertThat(user.callWaiting(() -> call(args, user.context()))).isTrue();

        stream(7, "ACME-VPN", 0, sourcedLines(40, "Security", "Database").replace("\"source\"", "\"origin\""),
                false);
        assertThat(user.callWaiting(() -> call(args, user.context()))).isTrue();

        assertThat(user.shown()).as("forms shown").hasSize(2);
        assertThat(tablesShown.getLast()).contains("| origin | Security 50%, Database 50% |");
    }

    @Test
    @SuppressWarnings("unchecked")
    void theSourceTypeFieldAnsweredIsKeptThoughTheCallThenRunsOutOfTime() {
        sampleFeedInABuild();
        stream(7, "ACME-VPN", 0, wrappedLines(60), false);
        final String args = "{\"stream_ids\": [7], \"max_streams\": 1, \"build\": \"acme-v1\"}";
        // Answered, then the call's time runs out as the streams are read.
        Mockito.doThrow(new ToolTimeoutException()).when(auditLog).streamsViewed(any(), any(), anyString());
        final BuildToolCalls.FormUser user = BuildToolCalls.user(Map.of("answer", "source"));
        assertThat(call(args, user.context()).text()).startsWith("The survey ran past");
        assertThat(user.shown()).hasSize(1);

        Mockito.doNothing().when(auditLog).streamsViewed(any(), any(), anyString());
        final BuildToolCalls.FormUser again = BuildToolCalls.user(Map.of("answer", "unused"));
        final Map<String, Object> next = json(call(args, again.context()));

        assertThat(again.shown()).as("forms shown").isEmpty();
        assertThat((Map<String, Object>) next.get("source_types")).containsEntry("field", "source")
                .containsEntry("by", "user");
    }

    @Test
    @SuppressWarnings("unchecked")
    void theSourceTypeFieldAnsweredIsKeptThoughTheCallIsThenRefused() {
        sampleFeedInABuild();
        stream(7, "ACME-VPN", 0, wrappedLines(60), false);
        final String args = "{\"stream_ids\": [7], \"max_streams\": 1, \"build\": \"acme-v1\"}";
        Mockito.doThrow(new ToolRefusal("Nothing readable")).when(auditLog).streamsViewed(any(), any(), anyString());
        final BuildToolCalls.FormUser user = BuildToolCalls.user(Map.of("answer", SourceTypeFields.NOT_AGGREGATED));
        assertThat(call(args, user.context()).text()).isEqualTo("Nothing readable");

        Mockito.doNothing().when(auditLog).streamsViewed(any(), any(), anyString());
        final BuildToolCalls.FormUser again = BuildToolCalls.user(Map.of("answer", "source"));
        final Map<String, Object> next = json(call(args, again.context()));

        assertThat(again.shown()).as("forms shown").isEmpty();
        assertThat((Map<String, Object>) next.get("source_types")).containsEntry("aggregated", false);
    }

    @Test
    @SuppressWarnings("unchecked")
    void aSourceValueOnlyPastEachStreamsHeadIsOfferedWithTheValuesCountsAndTheFormKeptByItsFields() {
        // Streams of large records, each head holding a stream's first minutes: the form must not offer 2, then 3, of a
        // field's 6 values, saying nothing of more.
        sampleFeedInABuild();
        stream(7, "ACME-VPN", 0, sourcedLines(40, "Security", "Database"), true);
        Mockito.when(streamReader.readWindows(eq(7L), eq(0), anyLong(), anyInt(), anyInt())).thenReturn(List.of(
                new StreamReader.Window(sourcedLines(20, "Mail", "Security"), 5_001, 4_000_000)));
        final String args = "{\"stream_ids\": [7], \"max_streams\": 1, \"build\": \"acme-v1\"}";
        final WaitingUser user = new WaitingUser("source (");
        assertThat(user.callWaiting(() -> call(args, user.context()))).isTrue();

        assertThat(user.options().getFirst()).filteredOn(option -> option.startsWith("source ("))
                .containsExactly("source (3 values)");
        assertThat(tablesShown.getLast()).contains("| source | Security 50%, Database 33%, Mail 17% |");

        // Read again with yet another value further in: the counts change, the form (keyed by its fields) doesn't,
        // its answer taken. (The call goes on to ask how far to read the stream's part, read only in part.)
        Mockito.when(streamReader.readWindows(eq(7L), eq(0), anyLong(), anyInt(), anyInt())).thenReturn(List.of(
                new StreamReader.Window(sourcedLines(20, "Mail", "Audit"), 5_001, 4_000_000)));
        user.callWaiting(() -> call(args, user.context()));

        assertThat(user.shown()).as("source type field forms shown")
                .filteredOn(form -> form.contains("mixes several sources")).hasSize(1);
        assertThat(world.records().sourceTypeAnswer("acme-v1", "ACME-VPN"))
                .containsEntry("field", "source");
    }

    // Forms answered with a question: the user types a question in a form's own-words box rather than an answer.

    @Test
    void aQuestionTypedInTheSourceTypeFieldFormIsPutToTheAgentToAnswerNotTakenForAFieldName() {
        // The user may put a question in the own-words ("Other") box of "Which field says which source a record came
        // from?". Taken for a field's name, it would be refused as naming none of the records' fields, and the agent
        // ask the same question again in the chat rather than answering the user's.
        sampleFeedInABuild();
        stream(7, "ACME-VPN", 0, wrappedLines(60), false);
        final String question = "What's the difference between event.app and event.logger_name?";
        final BuildToolCalls.FormUser user = BuildToolCalls.user(Map.of("answer", question));

        final ToolResult result = call("{\"stream_ids\": [7], \"max_streams\": 1, \"build\": \"acme-v1\"}",
                user.context());

        assertThat(user.shown()).first().asString().contains("mixes several sources");
        assertThat(result.text()).as("what the agent is told")
                .doesNotContain("names none of the records' fields")
                .contains(question)
                .containsIgnoringCase("question");
    }

    @Test
    @SuppressWarnings("unchecked")
    void afterAQuestionTypedInTheSourceTypeFieldFormItsAnswerIsTakenFromTheChatNeverTheFormAgain() {
        sampleFeedInABuild();
        stream(7, "ACME-VPN", 0, wrappedLines(60), false);
        final String args = "{\"stream_ids\": [7], \"max_streams\": 1, \"build\": \"acme-v1\"";
        final BuildToolCalls.FormUser user = BuildToolCalls.user(Map.of("answer", "Which one is it, do you think?"));
        assertThat(call(args + "}", user.context()).isError()).isTrue();
        assertThat(user.shown()).hasSize(1);

        // Without the user's answer: not asked in a form again, the agent told to pass what they say.
        final Map<String, Object> without = json(call(args + "}", user.context()));

        assertThat(user.shown()).as("forms shown").hasSize(1);
        assertThat(without).containsEntry("status", "needs_source_type_field");
        assertThat(String.valueOf(without.get("hint"))).contains("put it aside", "source_type_field");

        // With it: taken, not asked.
        final Map<String, Object> given = json(call(args + ", \"source_type_field\": \"source\"}",
                user.context()));

        assertThat(user.shown()).as("forms shown").hasSize(1);
        assertThat((Map<String, Object>) given.get("source_types")).containsEntry("field", "source")
                .containsEntry("by", "user");
    }

    // The source type candidates, read from streams spread over the feed's life: otherwise an aggregated feed's form
    // may offer a field with 2 values, read from its newest stream alone, where the feed holds about 5.

    @Test
    @SuppressWarnings("unchecked")
    void theSourceTypeCandidatesAreReadFromStreamsSpreadOverTheFeedsLife() {
        sampleFeedInABuild();
        newestFirst(3, 2, 1);
        stream(3, "ACME-VPN", 3_000, sourcedLines(40, "Security", "Database"), false);
        stream(2, "ACME-VPN", 2_000, sourcedLines(40, "Integration", "Security"), false);
        stream(1, "ACME-VPN", 1_000, sourcedLines(40, "Audit", "Mail"), false);

        final Map<String, Object> asking = json(call("{\"feed\": \"ACME-VPN\", \"build\": \"acme-v1\"}"));

        assertThat(asking).containsEntry("status", "needs_source_type_field");
        final Map<String, Object> source = ((List<Map<String, Object>>) asking.get("candidates")).stream()
                .filter(candidate -> "source".equals(candidate.get("field")))
                .findFirst()
                .orElseThrow(() -> new AssertionError("No source candidate: " + asking));
        assertThat(String.valueOf(source)).contains("Security", "Database", "Integration", "Audit", "Mail");
        assertThat(asking.get("candidates_read_from")).isEqualTo("the first records of 3 streams spread over the "
                                                                  + "feed's life (120 records)");
        // Every record of every stream read: no more to read, so nothing said of reading more.
        assertThat(String.valueOf(asking.get("hint"))).doesNotContain("To read more");

        // In a form: the reading said.
        final BuildToolCalls.FormUser user = BuildToolCalls.user(Map.of("answer", "source"));
        json(call("{\"feed\": \"ACME-VPN\", \"build\": \"acme-v1\"}", user.context()));
        assertThat(user.shown()).hasSize(1);
        assertThat(tablesShown.getLast()).contains("Read from the first records of 3 streams spread over the feed's "
                                                   + "life (120 records) so far.", "Once confirmed")
                .doesNotContain("You can ask");
    }

    @Test
    void theSourceTypeCandidatesReadAtMostTheirRecordsFromTheFirstStreamsPicked() {
        // A feed of more streams than a call reads: its candidates from the first 5 picked, 800 records each (4,000,
        // as one stream's head was read to before), never more.
        sampleFeedInABuild();
        final long[] ids = LongStream.rangeClosed(1, 12).toArray();
        newestFirst(ids);
        for (final long id : ids) {
            stream(id, "ACME-VPN", id * 1_000, sourcedLines(2_000, "Security", "Database", "Mail"), false);
        }

        final Map<String, Object> asking = json(call("{\"feed\": \"ACME-VPN\", \"build\": \"acme-v1\"}"));

        assertThat(asking.get("candidates_read_from")).isEqualTo("the first records of 5 streams spread over the "
                                                                  + "feed's life (4,000 records)");
        Mockito.verify(streamReader, Mockito.times(5)).readHead(anyLong(), anyInt(), anyInt());
        assertThat(String.valueOf(asking.get("hint"))).contains("call survey_feed again with max_streams of 10 or "
                                                                + "more (streams), or max_records_per_stream over "
                                                                + "800 (records from each stream)");
    }

    @Test
    void theUserMayHaveMoreReadForTheSourceTypeCandidatesAndIsAskedAgainOverTheWiderReading() {
        sampleFeedInABuild();
        final long[] ids = LongStream.rangeClosed(1, 12).toArray();
        newestFirst(ids);
        for (final long id : ids) {
            stream(id, "ACME-VPN", id * 1_000, sourcedLines(2_000, "Security", "Database", "Mail"), false);
        }
        final String args = "{\"feed\": \"ACME-VPN\", \"build\": \"acme-v1\"";
        // The user writes in the form, told they can ask for more to be read: put to the agent, saying how.
        final BuildToolCalls.FormUser asking = BuildToolCalls.user(Map.of("answer", "Read more streams first"));
        final ToolResult wrote = call(args + "}", asking.context());
        assertThat(asking.shown()).hasSize(1);
        assertThat(tablesShown.getFirst()).contains("(4,000 records) so far.", "You can ask for more streams or "
                                                                               + "records to be read before "
                                                                               + "answering.");
        assertThat(wrote.isError()).isTrue();
        assertThat(wrote.text()).contains("Read more streams first", "call survey_feed again with max_streams of "
                                                                     + "10 or more");
        // The same reading again: its form put aside, not shown again.
        assertThat(json(call(args + "}", asking.context()))).containsEntry("status", "needs_source_type_field");
        assertThat(asking.shown()).hasSize(1);

        // Deeper: more streams (the records shared over them), said in the form shown again; or more records from
        // each stream.
        final ToolResult wider = call(args + ", \"max_streams\": 10}", asking.context());
        assertThat(asking.shown()).as("forms shown").hasSize(2);
        assertThat(tablesShown.getLast()).contains("Read from the first records of 10 streams spread over the "
                                                   + "feed's life (4,000 records) so far");
        assertThat(wider.text()).as("asked again, the user wrote in it again").contains("Read more streams first");
        final Map<String, Object> deeper = json(call(args + ", \"max_records_per_stream\": 1500}"));
        assertThat(deeper.get("candidates_read_from")).isEqualTo("the first records of 5 streams spread over the "
                                                                 + "feed's life (7,500 records)");
    }

    @Test
    @SuppressWarnings("unchecked")
    void aFieldOrOptionTypedWholeInTheSourceTypeFieldFormIsTakenWhateverItsCase() {
        sampleFeedInABuild();
        stream(7, "ACME-VPN", 0, wrappedLines(60), false);
        final String args = "{\"stream_ids\": [7], \"max_streams\": 1, \"build\": \"acme-v1\"}";

        final Map<String, Object> field = json(call(args, BuildToolCalls.user(Map.of("answer", " SOURCE "))
                .context()));

        assertThat((Map<String, Object>) field.get("source_types")).containsEntry("field", "source");
    }

    @Test
    void oneSourceTypedWholeInTheSourceTypeFieldFormIsTakenButNotWordsThatStartSo() {
        sampleFeedInABuild();
        stream(7, "ACME-VPN", 0, wrappedLines(60), false);
        final String args = "{\"stream_ids\": [7], \"max_streams\": 1, \"build\": \"acme-v1\"}";

        final ToolResult partly = call(args, BuildToolCalls.user(Map.of("answer", "not aggregated, or is it?"))
                .context());

        assertThat(partly.isError()).isTrue();
        assertThat(partly.text()).contains("If it's a question, answer it first");
    }


    // --------------------------------------------------------------------------------


    /// A user of Stroom AI's chat: a form asked for the first time stops the run (the call throws [Waiting]) and is
    /// answered with its first option that starts so (else its first option); asked again under the same id, the
    /// call is given that answer without the form being shown again, as the chat finds the answered form by its id.
    private static final class WaitingUser implements UserQuestions {

        private final String choose;
        private final List<String> shown = new ArrayList<>();
        private final List<List<String>> options = new ArrayList<>();
        private final Map<String, ElicitResult> answered = new LinkedHashMap<>();

        private WaitingUser(final String choose) {
            this.choose = choose;
        }

        private ToolCallContext context() {
            return ToolCallContext.builder(ToolSession.chat(1))
                    .userQuestions(this)
                    .build();
        }

        private List<String> shown() {
            return shown;
        }

        // The options of each form shown.
        private List<List<String>> options() {
            return options;
        }

        // True if the call stopped to wait for the user.
        private boolean callWaiting(final Supplier<ToolResult> call) {
            try {
                call.get();
                return false;
            } catch (final Waiting e) {
                return true;
            }
        }

        @Override
        public boolean canAsk() {
            return true;
        }

        @Override
        @SuppressWarnings("unchecked")
        public ElicitResult ask(final String toolName,
                                final String callId,
                                final String intro,
                                final Map<String, Object> form) {
            final ElicitResult given = answered.get(callId);
            if (given != null) {
                return given;
            }
            shown.add(intro);
            final Map<String, Object> field = (Map<String, Object>) ((Map<String, Object>) form.get("properties"))
                    .get("answer");
            final List<String> offered = FormFields.offered(field);
            options.add(offered);
            final String option = offered.stream()
                    .filter(example -> example.startsWith(choose))
                    .findFirst()
                    .orElse(offered.getFirst());
            answered.put(callId, new ElicitResult(ElicitResult.Action.ACCEPT, Map.of("answer", option)));
            throw new Waiting();
        }
    }

    // The run stopped to wait for the user's answer.
    private static final class Waiting extends RuntimeException {

    }
}
