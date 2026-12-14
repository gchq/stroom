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

package stroom.mcp.impl.e2e;

import stroom.ai.impl.AiDao;
import stroom.ai.impl.AiWorkspaceConfig;
import stroom.ai.impl.TabSnapshots;
import stroom.ai.impl.tools.BuiltInTools;
import stroom.ai.impl.tools.SessionLimits;
import stroom.ai.impl.tools.StroomTool;
import stroom.ai.impl.tools.ToolCall;
import stroom.ai.impl.tools.ToolCallContext;
import stroom.ai.impl.tools.ToolResult;
import stroom.ai.impl.tools.ToolSession;
import stroom.ai.impl.tools.UserQuestions;
import stroom.ai.impl.workspace.ChatWorkspace;
import stroom.ai.impl.workspace.SessionWorkspace;
import stroom.ai.shared.AiAttachmentType;
import stroom.ai.shared.AiChatAttachment;
import stroom.ai.shared.AiMessageType;
import stroom.ai.shared.AiTabSearch;
import stroom.ai.shared.AiTabSnapshot;
import stroom.ai.shared.DashboardTableContext;
import stroom.dashboard.shared.DashboardDoc;
import stroom.dashboard.shared.DashboardSearchRequest;
import stroom.dashboard.shared.Search;
import stroom.docref.DocRef;
import stroom.explorer.shared.ExplorerNode;
import stroom.query.api.ExpressionOperator;
import stroom.query.api.ExpressionTerm;
import stroom.query.api.ExpressionTerm.Condition;
import stroom.query.api.TimeRange;
import stroom.search.elastic.ElasticIndexStore;
import stroom.search.elastic.ElasticTestNode;
import stroom.search.elastic.shared.ElasticIndexDoc;
import stroom.util.json.JsonUtil;
import stroom.util.logging.LambdaLogger;
import stroom.util.logging.LambdaLoggerFactory;

import io.modelcontextprotocol.spec.McpSchema.ElicitResult;
import jakarta.inject.Inject;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

import java.time.DayOfWeek;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/// The person tools' default sources from what is attached to the chat (decided by the user 2026-11-28), with two
/// Elastic Index docs holding the people's events: an attached dashboard's source read alone; an attached table's
/// query read alone, under its conditions (as the filter) and in its time range (as the period), the result saying
/// so; only a table attached with the latest question. Run in a chat with no form to ask, so the attachment's sources
/// are taken, and with the timeline's form, where only the table's choice takes its time range as the period.
@SuppressWarnings("unchecked")
class TestE2eAttachedSources extends AbstractE2eTest {

    private static final LambdaLogger LOGGER = LambdaLoggerFactory.getLogger(TestE2eAttachedSources.class);
    private static final LocalDate FROM = LocalDate.of(2026, 1, 5);
    private static final LocalDate WINDOW_TO = LocalDate.of(2026, 6, 1);
    private static final List<String> PEOPLE = List.of("p1", "p2", "p3", "p4");
    // The mail half of the proxy's events: its even hours.
    private static final String MAIL = "mail.example";
    private static final ExpressionOperator MAIL_ONLY = ExpressionOperator.builder()
            .addTerm(ExpressionTerm.builder().field("destination.domain").condition(Condition.EQUALS).value(MAIL)
                    .build())
            .build();

    @Inject
    private ElasticIndexStore elasticIndexStore;
    @Inject
    private BuiltInTools builtInTools;
    @Inject
    private ChatWorkspace chatWorkspace;
    @Inject
    private AiDao aiDao;
    @Inject
    private TabSnapshots tabSnapshots;

    private ElasticTestNode node;
    private String prefix;
    private DocRef proxy;
    private DocRef other;

    @BeforeEach
    void seed() {
        node = ElasticTestNode.getOrSkip();
        prefix = ElasticTestNode.createIndexName("attached");
        index(prefix + "-proxy", true);
        index(prefix + "-other", false);
        final DocRef cluster = liveElasticCluster(node, "E2E attached cluster " + prefix);
        proxy = doc("E2E attached proxy " + prefix, prefix + "-proxy", cluster);
        other = doc("E2E attached other " + prefix, prefix + "-other", cluster);
    }

    @AfterEach
    void removeTheIndices() {
        if (node != null && prefix != null) {
            node.deleteIndices(prefix + "-*");
        }
    }

    @Test
    void theTimelineReadsAnAttachedDashboardsSourceAlone() {
        final int chatId = chatId();
        attachDashboard(chatId, proxy);

        final Map<String, Object> result = run("activity_timeline", chatId, timelineArguments(true));
        LOGGER.info(() -> "activity_timeline, dashboard attached: " + JsonUtil.writeValueAsString(result, true));

        assertThat((List<Map<String, Object>>) result.get("sources")).extracting(source -> source.get("index"))
                .containsExactly(proxy.getName());
        // Every one of p1's proxy events in the five days: eight an hour from 09:00.
        assertThat(((Number) result.get("events_read")).longValue()).isEqualTo(8L * 5);
    }

    @Test
    void theTimelineReadsAnAttachedTablesQueryUnderItsConditionsInItsTimeRange() {
        final int chatId = chatId();
        attachTable(chatId, proxy);
        attachDashboard(chatId, other);

        final Map<String, Object> result = run("activity_timeline", chatId, timelineArguments(false));
        LOGGER.info(() -> "activity_timeline, table attached: " + JsonUtil.writeValueAsString(result, true));

        assertThat((List<Map<String, Object>>) result.get("sources")).extracting(source -> source.get("index"))
                .containsExactly(proxy.getName());
        // The mail events only (half the hours), in the table's five days.
        assertThat(((Number) result.get("events_read")).longValue()).isEqualTo(4L * 5);
        assertThat(JsonUtil.writeValueAsString(result, false)).contains("the attached table's query")
                .contains("not its column filters or conditional formatting");
    }

    @Test
    void compareActivityReadsAnAttachedDashboardsSourceAlone() {
        final int chatId = chatId();
        attachDashboard(chatId, proxy);

        final Map<String, Object> result = run("compare_activity", chatId, compareArguments(true));
        LOGGER.info(() -> "compare_activity, dashboard attached: " + JsonUtil.writeValueAsString(result, true));

        assertThat((List<Map<String, Object>>) result.get("sources")).extracting(source -> source.get("index"))
                .containsExactly(proxy.getName());
        assertThat(String.valueOf(result.get("notes"))).contains("Read the attached dashboard's sources ("
                                                                 + proxy.getName() + ")");
    }

    @Test
    void compareActivityReadsAnAttachedTablesQueryUnderItsConditionsInItsTimeRange() {
        final int chatId = chatId();
        attachTable(chatId, proxy);
        attachDashboard(chatId, other);

        final Map<String, Object> result = run("compare_activity", chatId, compareArguments(false));
        LOGGER.info(() -> "compare_activity, table attached: " + JsonUtil.writeValueAsString(result, true));

        assertThat((List<Map<String, Object>>) result.get("sources")).extracting(source -> source.get("index"))
                .containsExactly(proxy.getName());
        // The table's time range is the window.
        assertThat(result.get("window")).isEqualTo(Map.of("from", "2026-05-11", "to", "2026-05-15"));
        assertThat(String.valueOf(result.get("notes"))).contains("Read the attached table's query ("
                                                                 + proxy.getName() + ")")
                .contains("not its column filters or conditional formatting");
        // Under its conditions: only the mail destination counted.
        assertThat(JsonUtil.writeValueAsString(result, false)).doesNotContain("intranet.example");
    }

    @Test
    void aTableAttachedWithAnEarlierQuestionIsPassedOverForTheLatestQuestionsDashboard() {
        final int chatId = chatId();
        attachTable(chatId, proxy);
        ask(chatId);
        attachDashboard(chatId, other);

        final Map<String, Object> result = run("compare_activity", chatId, compareArguments(true));
        LOGGER.info(() -> "compare_activity, earlier table: " + JsonUtil.writeValueAsString(result, true));

        assertThat((List<Map<String, Object>>) result.get("sources")).extracting(source -> source.get("index"))
                .containsExactly(other.getName());
        assertThat(String.valueOf(result.get("notes"))).contains("Read the attached dashboard's sources ("
                                                                 + other.getName() + ")")
                .doesNotContain("table");
    }

    @Test
    void theTimelinesFormChoosingTheTableReadsItsQueryInItsTimeRange() {
        final int chatId = chatId();
        attachTable(chatId, proxy);
        ask(chatId);

        final ToolResult result = execute("activity_timeline", chatId, timelineArguments(false),
                choosing("The attached table's query (" + proxy.getName() + ")"));
        LOGGER.info(() -> "activity_timeline, table chosen: " + result.text());

        assertThat(result.isError()).as(result.text()).isFalse();
        // The mail events only (half the hours), in the table's five days.
        assertThat(((Number) result.structuredContent().get("events_read")).longValue()).isEqualTo(4L * 5);
    }

    @Test
    void theTimelinesFormChoosingAllSupportedReadsTheUsualPeriodNotTheTables() {
        final int chatId = chatId();
        attachTable(chatId, proxy);
        ask(chatId);

        final ToolResult result = execute("activity_timeline", chatId, timelineArguments(false),
                choosing("All supported data sources"));
        LOGGER.info(() -> "activity_timeline, all supported chosen: " + result.text());

        // The usual period, the last seven days, holds none of p1's events (they are from January to May 2026);
        // the table's five days hold 40.
        assertThat(result.isError()).as(result.text()).isTrue();
        assertThat(result.text()).contains("No source holds p1's events in the period");
    }

    // p1's timeline: the period given, or the table's.
    private Map<String, Object> timelineArguments(final boolean period) {
        final Map<String, Object> arguments = new LinkedHashMap<>();
        arguments.put("entity", "p1");
        if (period) {
            arguments.put("time_from", "2026-05-11T00:00:00Z");
            arguments.put("time_to", "2026-05-16T00:00:00Z");
        }
        arguments.put("time_zone", "UTC");
        arguments.put("user_field", "user.id");
        return arguments;
    }

    // p1's comparison: the window given, or the table's.
    private Map<String, Object> compareArguments(final boolean window) {
        final Map<String, Object> arguments = new LinkedHashMap<>(args("person", "p1", "person_field", "user.id",
                "breadth_fields", List.of("destination.domain"), "baseline_from", FROM.toString(), "time_zone", "UTC",
                "peers", false));
        if (window) {
            arguments.put("window_from", "2026-05-04");
            arguments.put("window_to", "2026-05-31");
        }
        return arguments;
    }

    private Map<String, Object> run(final String toolName, final int chatId, final Map<String, Object> arguments) {
        final ToolResult result = execute(toolName, chatId, arguments, UserQuestions.NONE);
        assertThat(result.isError()).as(result.text()).isFalse();
        assertThat(result.structuredContent()).as(result.text()).isNotNull();
        return result.structuredContent();
    }

    private ToolResult execute(final String toolName,
                               final int chatId,
                               final Map<String, Object> arguments,
                               final UserQuestions questions) {
        final StroomTool tool = builtInTools.tool(toolName).orElseThrow();
        final ToolCallContext context = ToolCallContext.builder(ToolSession.chat(chatId))
                .workspace(new SessionWorkspace(chatWorkspace, chatId))
                .userQuestions(questions)
                .limits(SessionLimits.lookedUp(AiWorkspaceConfig::new))
                .build();
        return asUser(admin, () -> tool.execute(new ToolCall("e2e-attached-" + System.nanoTime(), toolName,
                JsonUtil.writeValueAsString(arguments, false)), context));
    }

    // A user who answers the timeline's sources form with the choice.
    private static UserQuestions choosing(final String choice) {
        return new UserQuestions() {
            @Override
            public boolean canAsk() {
                return true;
            }

            @Override
            public ElicitResult ask(final String toolName,
                                    final String callId,
                                    final String intro,
                                    final Map<String, Object> form) {
                return new ElicitResult(ElicitResult.Action.ACCEPT, Map.of("sources", choice));
            }
        };
    }

    // The chat's next question, with no tab attached.
    private void ask(final int chatId) {
        asUser(admin, () -> aiDao.storeMessage(chatId, AiMessageType.USER_MESSAGE, null, "Who is p1?"));
    }

    private int chatId() {
        return asUser(admin, () -> aiDao.createSessionChat(admin, "e2e-attached-" + System.nanoTime()).getId());
    }

    // A dashboard searching the source, as the tab attached to the chat's question.
    private void attachDashboard(final int chatId, final DocRef source) {
        final ExplorerNode dashboard = create(DashboardDoc.TYPE, "E2E attached dashboard " + System.nanoTime(),
                templateFolder());
        final AiTabSearch search = new AiTabSearch("Requests", "table-1", table(source, null, null), null,
                List.of(), null, false);
        asUser(admin, () -> {
            final TabSnapshots.Stored stored = tabSnapshots.store(chatId, new AiTabSnapshot(dashboard.getDocRef(),
                    "E2E dashboard", null, false, List.of(), List.of(search), null, null));
            assertThat(stored.snapshotId()).as("the dashboard snapshot kept").isNotNull();
            aiDao.storeMessage(chatId, AiMessageType.USER_MESSAGE, stored.snapshotId(), "Who is p1?");
            return null;
        });
    }

    // A table of the source's mail events in the five days from 2026-05-11, attached to the chat for its next
    // question, as the chat records it.
    private void attachTable(final int chatId, final DocRef source) {
        asUser(admin, () -> {
            final AiChatAttachment attachment = aiDao.createAttachment(chatId, AiAttachmentType.DASHBOARD,
                    JsonUtil.writeValueAsString(table(source, MAIL_ONLY, new TimeRange("Five days",
                            "2026-05-11T00:00:00Z", "2026-05-16T00:00:00Z"))));
            aiDao.storeMessage(chatId, AiMessageType.ATTACHMENT, attachment.getId(), "Mail requests");
            return null;
        });
    }

    private static DashboardTableContext table(final DocRef source,
                                               final ExpressionOperator conditions,
                                               final TimeRange timeRange) {
        return new DashboardTableContext("Mail requests", null, DashboardSearchRequest.builder()
                .search(Search.builder().dataSourceRef(source).expression(conditions).timeRange(timeRange).build())
                .build());
    }

    // An index of every person's weekday events, hourly from 09:00 to 16:00: to mail in the even hours where split,
    // else to the intranet.
    private void index(final String name, final boolean split) {
        node.createIndex(name, """
                {"settings": {"number_of_shards": 1, "number_of_replicas": 0},
                 "mappings": {"properties": {
                  "@timestamp": {"type": "date"},
                  "user": {"properties": {"id": {"type": "keyword"}}},
                  "destination": {"properties": {"domain": {"type": "keyword"}}},
                  "StreamId": {"type": "long"},
                  "EventId": {"type": "long"}}}}""");
        final ArrayNode batch = JsonUtil.getMapper().createArrayNode();
        long id = 0;
        for (LocalDate date = FROM; date.isBefore(WINDOW_TO); date = date.plusDays(1)) {
            if (date.getDayOfWeek() == DayOfWeek.SATURDAY || date.getDayOfWeek() == DayOfWeek.SUNDAY) {
                continue;
            }
            for (final String person : PEOPLE) {
                for (int hour = 9; hour < 17; hour++) {
                    id++;
                    final ObjectNode doc = batch.addObject();
                    doc.put("_id", String.valueOf(id));
                    doc.put("@timestamp", date.atTime(hour, 15).toInstant(ZoneOffset.UTC).toString());
                    doc.putObject("user").put("id", person);
                    doc.putObject("destination").put("domain", split && hour % 2 == 0
                            ? MAIL
                            : "intranet.example");
                    doc.put("StreamId", split
                            ? 1L
                            : 2L);
                    doc.put("EventId", id);
                }
            }
        }
        node.bulkIndex(name, batch);
    }

    private DocRef doc(final String name, final String indexName, final DocRef cluster) {
        final ExplorerNode created = create(ElasticIndexDoc.TYPE, name, templateFolder());
        asUser(admin, () -> elasticIndexStore.writeDocument(elasticIndexStore.readDocument(created.getDocRef())
                .copy()
                .clusterRef(cluster)
                .indexName(indexName)
                .timeField("@timestamp")
                .build()));
        return created.getDocRef();
    }
}
