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
import stroom.ai.impl.tools.ToolName;
import stroom.ai.impl.tools.ToolResult;
import stroom.ai.impl.tools.sample.SourceTypeFields;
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

import java.util.ArrayList;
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

/// survey_feed's source type field candidates read from the parts' headers (a feed may take several kinds of log, each
/// in its own format, told apart only by a part's header): a header is offered beside the records' own fields only
/// where format-backed, each of its values' parts in one record format and the formats differing between values. A
/// collector's header, each of whose values carries every format, is not; nor is one constant over the parts, or each a
/// part's own. A `meta:` field the agent gives before the user was asked is only suggested in the form, never taken as
/// theirs.
class TestSurveyFeedToolHeaders {

    private static final long STREAM = 9L;
    private static final String FEED = "ACME-MIXED";
    private static final String BUILD = "acme-v1";
    private static final String ARGS = "{\"stream_ids\": [9], \"max_streams\": 1, \"build\": \"acme-v1\"";
    // The kinds of log, each in a format of its own, and the collectors, each of which sends every kind.
    private static final List<String> KINDS = List.of("firewall", "dns", "proxy");
    private static final List<String> COLLECTORS = List.of("col-a", "col-b");

    private final BuildWorld world = new BuildWorld();
    private final StreamReader streamReader = Mockito.mock(StreamReader.class);
    private final FeedNames feedNames = Mockito.mock(FeedNames.class);
    private final AiAuditLog auditLog = Mockito.mock(AiAuditLog.class);
    private final Consent consent = new Consent(() -> auditLog);
    // The plan's next step isn't what these tests are about: the result as the survey gave it.
    private final BuildPlan plan = Mockito.mock(BuildPlan.class);
    private final SourceTypeRegistries registries = Mockito.mock(SourceTypeRegistries.class);
    // The source type field tables shown to a client over /mcp before their forms (call), in order.
    private final List<String> tablesShown = new ArrayList<>();
    private final SurveyFeedTool tool = new SurveyFeedTool(streamReader, feedNames, world.guard(),
            new SurveyDocuments(world.guard(), world.documentAccess, new DocumentWrites(world.documentAccess)), consent,
            new FewerStreams(Mockito.mock(SecurityContext.class)), world.documentAccess, auditLog, registries,
            world::records, () -> plan, AiConfig::new, Mockito.mock(SecurityContext.class));

    TestSurveyFeedToolHeaders() {
        Mockito.when(plan.withNext(any(), any(), any())).thenAnswer(invocation -> invocation.getArgument(2));
        Mockito.when(world.documentAccess.canViewData()).thenReturn(true);
        Mockito.when(feedNames.resolve(anyString(), anyString(), any(), any()))
                .thenAnswer(invocation -> invocation.getArgument(0));
        Mockito.when(streamReader.find(any(), anyInt(), anyBoolean())).thenReturn(ResultPage.empty());
        Mockito.when(registries.registry(any(), anyString())).thenReturn(Optional.empty());
        final DocRef feed = world.inBuild(BUILD, FeedDoc.TYPE, FEED, "feed-1");
        Mockito.when(feedNames.feedsNamed(FEED)).thenReturn(List.of(feed));
        Mockito.when(streamReader.meta(STREAM)).thenReturn(Meta.builder().id(STREAM).feedName(FEED)
                .typeName("Raw Events").status(Status.UNLOCKED).createMs(1_763_000_000_000L).build());
    }

    @Test
    @SuppressWarnings("unchecked")
    void aFormatBackedHeaderIsOfferedWithItsEvidenceAndTheUsersPickRecordedAsTheirs() {
        parts(true);
        final BuildToolCalls.FormUser user = BuildToolCalls.user(Map.of("answer", "meta:LogType (3 values)"));

        final Map<String, Object> surveyed = json(call(ARGS + "}", user.context()));

        // The table shown first: the header, the parts holding each value and what they hold; not the collectors'.
        assertThat(tablesShown).singleElement().asString()
                .contains("| meta:LogType | firewall 2 parts, dns 2 parts, proxy 2 parts | ",
                        "Parts with LogType = firewall: all cef; = dns: all key=value; = proxy: all json lines")
                .doesNotContain("Collector", "ReceivedTime", "Feed");
        assertThat(options(user)).contains("meta:LogType (3 values)", SourceTypeFields.NOT_AGGREGATED)
                .noneMatch(option -> option.contains("Collector") || option.contains("ReceivedTime"));
        // The user's answer, a part's header: their own, each part's records counted by its value.
        final Map<String, Object> sources = (Map<String, Object>) surveyed.get("source_types");
        assertThat(sources).containsEntry("field", "meta:LogType").containsEntry("by", "user");
        assertThat((Map<String, Object>) sources.get("records_read_by_value")).containsOnlyKeys(KINDS);
    }

    @Test
    void aHeaderOverPartsOfOneFormatIsNeverOffered() {
        parts(false);
        final BuildToolCalls.FormUser user = BuildToolCalls.user(Map.of("answer", SourceTypeFields.NOT_AGGREGATED));

        final Map<String, Object> surveyed = json(call(ARGS + "}", user.context()));

        // Every part JSON lines: the kinds' header tells no format apart, so nothing is put to the user.
        assertThat(user.shown()).isEmpty();
        assertThat(tablesShown).isEmpty();
        assertThat(surveyed).doesNotContainKey("source_types");
    }

    @Test
    @SuppressWarnings("unchecked")
    void aCollectorsHeaderGivenBeforeTheUserWasAskedIsOnlySuggestedInTheForm() {
        parts(true);
        final BuildToolCalls.FormUser user = BuildToolCalls.user(Map.of("answer", "meta:LogType (3 values)"));

        final Map<String, Object> surveyed = json(call(ARGS + ", \"source_type_field\": \"meta:collector\"}",
                user.context()));

        // Shown first, as the agent's suggestion, with what its values' parts hold: every format in each.
        assertThat(options(user)).first().asString().startsWith("meta:Collector");
        assertThat(options(user)).contains("meta:LogType (3 values)");
        assertThat(tablesShown).singleElement().asString().contains("| meta:Collector | ",
                "Parts with Collector = col-a: cef, key=value, json lines");
        // The user's answer taken, not the agent's.
        assertThat((Map<String, Object>) surveyed.get("source_types")).containsEntry("field", "meta:LogType")
                .containsEntry("by", "user");
    }

    @Test
    @SuppressWarnings("unchecked")
    void aHeaderGivenBeforeTheUserWasAskedIsTheirsOnceTheyPickIt() {
        parts(true);
        final BuildToolCalls.FormUser user = BuildToolCalls.user(Map.of("answer", "meta:Collector (2 values)"));

        final Map<String, Object> surveyed = json(call(ARGS + ", \"source_type_field\": \"meta:Collector\"}",
                user.context()));

        assertThat(user.shown()).hasSize(1);
        assertThat((Map<String, Object>) surveyed.get("source_types")).containsEntry("field", "meta:Collector")
                .containsEntry("by", "user");
    }

    @Test
    @SuppressWarnings("unchecked")
    void withoutFormsAHeaderGivenBeforeTheUserWasAskedIsNotTakenUntilTheyAre() {
        parts(true);
        final String args = ARGS + ", \"source_type_field\": \"meta:LogType\"}";

        final Map<String, Object> asking = json(call(args, BuildToolCalls.context()));

        assertThat(asking).containsEntry("status", "needs_source_type_field");
        assertThat(String.valueOf(asking.get("hint"))).startsWith("source_type_field 'meta:LogType' wasn't taken");
        assertThat((List<Map<String, Object>>) asking.get("candidates")).anySatisfy(candidate -> {
            assertThat(candidate).containsEntry("field", "meta:LogType");
            assertThat(String.valueOf(candidate.get("told_apart_by"))).contains("= dns: all key=value");
        });

        // Asked in the chat: what the agent gives next is the user's answer.
        consent.askInChat(BuildToolCalls.context(), ToolName.SURVEY_FEED.id(), SurveyFeedTool.SOURCE_FIELD_QUESTION);
        final Map<String, Object> said = json(call(args, BuildToolCalls.context()));
        assertThat((Map<String, Object>) said.get("source_types")).containsEntry("field", "meta:LogType")
                .containsEntry("by", "user");
    }

    // --- the data ---

    // A stream of six parts, each a kind of log from a collector: each kind in its own format (CEF, key=value, JSON
    // lines), each collector sending every kind; or (formatsDiffer false) every part JSON lines. Each part carries
    // the feed, its kind, its collector and when it was received.
    private void parts(final boolean formatsDiffer) {
        final int parts = KINDS.size() * COLLECTORS.size();
        Mockito.when(streamReader.partCount(STREAM)).thenReturn(parts);
        for (int part = 0; part < parts; part++) {
            final String kind = KINDS.get(part % KINDS.size());
            final String collector = COLLECTORS.get(part / KINDS.size());
            final String text = formatsDiffer
                    ? lines(kind, part)
                    : lines("proxy", part);
            Mockito.when(streamReader.readHead(eq(STREAM), eq(part), anyInt())).thenReturn(
                    new StreamReader.RawHead(text, false, parts));
            final Map<String, String> attributes = new LinkedHashMap<>();
            attributes.put("Feed", FEED);
            attributes.put("LogType", kind);
            attributes.put("Collector", collector);
            attributes.put("ReceivedTime", "2026-12-18T10:0" + part + ":00.000Z");
            Mockito.when(streamReader.partAttributes(STREAM, part)).thenReturn(attributes);
        }
    }

    // A part's records in its kind's format: no field of them says the kind.
    private static String lines(final String kind, final int part) {
        return IntStream.range(0, 8).mapToObj(i -> switch (kind) {
            case "firewall" -> "CEF:0|Acme|Edge|1.0|100|Connection allowed|3|src=10.0." + part + "." + i
                               + " dst=192.0.2.1 act=allow\n";
            case "dns" -> "time=2026-12-18T10:0" + i + ":00Z client=10.1." + part + "." + i
                          + " query=host" + i + ".example.org qtype=A rcode=NOERROR\n";
            default -> "{\"time\": \"2026-12-18T10:0" + i + ":00Z\", \"user\": \"u" + i
                       + "\", \"url\": \"https://example.org/" + part + "\", \"status\": 200}\n";
        }).collect(Collectors.joining());
    }

    @SuppressWarnings("unchecked")
    private static List<String> options(final BuildToolCalls.FormUser user) {
        final Map<String, Object> answer = (Map<String, Object>) ((Map<String, Object>) user.schemas().getFirst()
                .get("properties")).get("answer");
        return FormFields.offered(answer);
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

    @SuppressWarnings("unchecked")
    private static Map<String, Object> json(final ToolResult result) {
        assertThat(result.isError()).as(result.text()).isFalse();
        return new LinkedHashMap<>(JsonUtil.readValue(result.text(), Map.class));
    }
}
