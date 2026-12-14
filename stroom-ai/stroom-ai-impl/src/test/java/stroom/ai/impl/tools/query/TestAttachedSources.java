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

package stroom.ai.impl.tools.query;

import stroom.ai.api.AiService;
import stroom.ai.impl.TabSnapshots;
import stroom.ai.impl.TabSnapshots.StoredTabSnapshot;
import stroom.ai.impl.tools.AbstractBuiltInTool;
import stroom.ai.impl.tools.ToolCall;
import stroom.ai.impl.tools.ToolCallContext;
import stroom.ai.impl.tools.ToolCaller;
import stroom.ai.impl.tools.ToolCalls;
import stroom.ai.impl.tools.ToolSession;
import stroom.ai.impl.tools.query.AttachedSources.Attached;
import stroom.ai.impl.tools.query.AttachedSources.Kind;
import stroom.ai.shared.AiAttachmentStatus;
import stroom.ai.shared.AiAttachmentType;
import stroom.ai.shared.AiChatAttachment;
import stroom.ai.shared.AiChatMessage;
import stroom.ai.shared.AiMessageType;
import stroom.ai.shared.AiTabSearch;
import stroom.ai.shared.AskStroomAiContext;
import stroom.ai.shared.DashboardTableContext;
import stroom.ai.shared.QueryTableContext;
import stroom.dashboard.shared.DashboardDoc;
import stroom.dashboard.shared.DashboardSearchRequest;
import stroom.dashboard.shared.Search;
import stroom.docref.DocRef;
import stroom.index.shared.LuceneIndexDoc;
import stroom.query.api.ExpressionOperator;
import stroom.query.api.ExpressionTerm;
import stroom.query.api.ExpressionTerm.Condition;
import stroom.query.api.Param;
import stroom.query.api.TimeRange;
import stroom.query.shared.QueryContext;
import stroom.query.shared.QuerySearchRequest;
import stroom.search.elastic.shared.ElasticIndexDoc;
import stroom.util.json.JsonUtil;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;

import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;

/// The default sources the chat's attachments give a person tool: an attached table's query (its data source,
/// conditions and time range), an attached dashboard's sources, the table where both are attached, and why a table
/// isn't used.
@SuppressWarnings("unchecked")
class TestAttachedSources {

    private static final DocRef PROXY = new DocRef(ElasticIndexDoc.TYPE, "proxy-uuid", "Web proxy");
    private static final DocRef WINDOWS = new DocRef(ElasticIndexDoc.TYPE, "windows-uuid", "Windows events");
    private static final DocRef LUCENE = new DocRef(LuceneIndexDoc.TYPE, "lucene-uuid", "Old events");
    private static final DocRef DASHBOARD = new DocRef(DashboardDoc.TYPE, "dashboard-uuid", "Proxy dashboard");
    private static final Set<String> ELASTIC = Set.of(ElasticIndexDoc.TYPE);
    private static final Set<String> BOTH = Set.of(ElasticIndexDoc.TYPE, LuceneIndexDoc.TYPE);
    private static final ExpressionOperator DENIED = ExpressionOperator.builder()
            .addTerm(ExpressionTerm.builder().field("event.outcome").condition(Condition.EQUALS).value("${outcome}")
                    .build())
            .build();

    private final DataSourceAccess dataSourceAccess = Mockito.mock(DataSourceAccess.class);
    private final TabSnapshots tabSnapshots = Mockito.mock(TabSnapshots.class);
    private final AiService aiService = Mockito.mock(AiService.class);
    private final StroomQlSources stroomQlSources = Mockito.mock(StroomQlSources.class);
    private final AttachedSources attachedSources = new AttachedSources(() -> tabSnapshots, () -> aiService,
            dataSourceAccess, () -> stroomQlSources);

    @BeforeEach
    void canUseAll() {
        Mockito.when(dataSourceAccess.canUse(Mockito.any())).thenReturn(true);
    }

    @Test
    void anAttachedDashboardTableGivesItsDataSourceConditionsAndTimeRange() {
        attachTable(new DashboardTableContext("Denied requests", null, DashboardSearchRequest.builder()
                .search(Search.builder()
                        .dataSourceRef(PROXY)
                        .expression(DENIED)
                        .params(List.of(new Param("outcome", "denied")))
                        .timeRange(new TimeRange("Last week", "now()-7d", "now()"))
                        .build())
                .build()));

        final Attached attached = attachedSources.find(chat(), ELASTIC, ELASTIC);

        assertThat(attached.kind()).isEqualTo(Kind.TABLE);
        assertThat(attached.sources()).containsExactly(PROXY);
        // Its parameters' values put in.
        assertThat(attached.filter().toString()).contains("event.outcome = denied");
        assertThat(attached.filters().of(PROXY)).isEqualTo(attached.filter());
        assertThat(attached.filters().of(WINDOWS)).isNull();
        assertThat(attached.timeFrom()).isEqualTo("now()-7d");
        assertThat(attached.timeTo()).isEqualTo("now()");
        assertThat(attached.how()).isEqualTo("the attached table's query (Web proxy)");
        assertThat(attached.tableNote()).startsWith("The attached table's query was used: its conditions (")
                .contains("its time range (now()-7d to now())")
                .endsWith("not its column filters or conditional formatting.");
    }

    @Test
    void anAttachedQueryTableGivesItsStroomQlsDataSourceAndConditions() {
        final ExpressionOperator where = ExpressionOperator.builder()
                .addTerm(ExpressionTerm.builder().field("user.id").condition(Condition.EQUALS).value("p1").build())
                .build();
        Mockito.when(stroomQlSources.of("from proxy where user.id = p1"))
                .thenReturn(List.of(new StroomQlSources.Source(PROXY, where, false)));
        attachTable(new QueryTableContext("Query", null, QuerySearchRequest.builder()
                .query("from proxy where user.id = p1")
                .queryContext(QueryContext.builder().timeRange(new TimeRange("Since", "2026-11-01T00:00:00Z",
                        null)).build())
                .build()));

        final Attached attached = attachedSources.find(chat(), ELASTIC, ELASTIC);

        assertThat(attached.kind()).isEqualTo(Kind.TABLE);
        assertThat(attached.sources()).containsExactly(PROXY);
        assertThat(attached.filter()).isEqualTo(where);
        assertThat(attached.timeFrom()).isEqualTo("2026-11-01T00:00:00Z");
        assertThat(attached.timeTo()).isNull();
    }

    @Test
    void aQueryJoiningSeveralDataSourcesIsNotUsed() {
        Mockito.when(stroomQlSources.of("q")).thenReturn(List.of(new StroomQlSources.Source(PROXY, null, false),
                new StroomQlSources.Source(WINDOWS, null, true)));
        attachTable(new QueryTableContext("Query", null, QuerySearchRequest.builder().query("q").build()));

        final Attached attached = attachedSources.find(chat(), ELASTIC, ELASTIC);

        assertThat(attached.present()).isFalse();
        assertThat(attached.problem()).contains("joins 2 data sources");
    }

    @Test
    void withATableAndADashboardAttachedTheTableWins() {
        attachTable(dashboardTable(WINDOWS));
        attachDashboard(PROXY);

        final Attached attached = attachedSources.find(chat(), ELASTIC, ELASTIC);

        assertThat(attached.kind()).isEqualTo(Kind.TABLE);
        assertThat(attached.sources()).containsExactly(WINDOWS);
    }

    @Test
    void aTableOfADataSourceTheToolCantFilterFallsBackToTheDashboardSayingSo() {
        attachTable(dashboardTable(LUCENE));
        attachDashboard(PROXY);

        final Attached attached = attachedSources.find(chat(), BOTH, ELASTIC);

        assertThat(attached.kind()).isEqualTo(Kind.DASHBOARD);
        assertThat(attached.sources()).containsExactly(PROXY);
        assertThat(attached.problem()).isEqualTo("The attached table's data source, Old events (Index), isn't one "
                                                 + "this tool can read under the table's query, so its usual sources "
                                                 + "were used.");
        assertThat(attached.how()).isEqualTo("the attached dashboard's sources (Web proxy)");
        assertThat(attached.filters().isEmpty()).isTrue();
    }

    @Test
    void aTableTheUserCantUseIsNotUsed() {
        attachTable(dashboardTable(PROXY));
        Mockito.when(dataSourceAccess.canUse(PROXY)).thenReturn(false);

        final Attached attached = attachedSources.find(chat(), ELASTIC, ELASTIC);

        assertThat(attached.present()).isFalse();
        assertThat(attached.problem()).startsWith("You can't use the attached table's data source");
    }

    @Test
    void theLatestTableAttachedIsUsed() {
        Mockito.when(aiService.getAttachmentsByChatId(1)).thenReturn(List.of(attachment(5), attachment(6)));
        Mockito.when(aiService.getAttachmentContextJson(5)).thenReturn(Optional.of(
                JsonUtil.writeValueAsString(dashboardTable(PROXY))));
        Mockito.when(aiService.getAttachmentContextJson(6)).thenReturn(Optional.of(
                JsonUtil.writeValueAsString(dashboardTable(WINDOWS))));
        AttachedFixture.attachedWithQuestion(aiService, 1, 5, 6);

        assertThat(attachedSources.find(chat(), ELASTIC, ELASTIC).sources()).containsExactly(WINDOWS);
    }

    @Test
    void aTableAttachedWithAnEarlierQuestionIsNotUsed() {
        attachTable(dashboardTable(PROXY));
        attachDashboard(WINDOWS);
        messages(message(1, AiMessageType.ATTACHMENT, 5), message(2, AiMessageType.USER_MESSAGE, null),
                message(3, AiMessageType.AI_RESPONSE, null), message(4, AiMessageType.USER_MESSAGE, null));

        final Attached attached = attachedSources.find(chat(), ELASTIC, ELASTIC);

        assertThat(attached.kind()).isEqualTo(Kind.DASHBOARD);
        assertThat(attached.sources()).containsExactly(WINDOWS);
        assertThat(attached.problem()).isNull();
    }

    @Test
    void aTableAttachedWithTheLatestQuestionIsUsedNotOneWithAnEarlierOne() {
        Mockito.when(aiService.getAttachmentsByChatId(1)).thenReturn(List.of(attachment(5), attachment(6)));
        Mockito.when(aiService.getAttachmentContextJson(5)).thenReturn(Optional.of(
                JsonUtil.writeValueAsString(dashboardTable(PROXY))));
        Mockito.when(aiService.getAttachmentContextJson(6)).thenReturn(Optional.of(
                JsonUtil.writeValueAsString(dashboardTable(WINDOWS))));
        messages(message(1, AiMessageType.ATTACHMENT, 5), message(2, AiMessageType.USER_MESSAGE, null),
                message(3, AiMessageType.AI_RESPONSE, null), message(4, AiMessageType.ATTACHMENT, 6),
                message(5, AiMessageType.USER_MESSAGE, null));

        assertThat(attachedSources.find(chat(), ELASTIC, ELASTIC).sources()).containsExactly(WINDOWS);
    }

    @Test
    void aTableAttachedWhileTheLastRunWorkedGoesWithTheNextQuestion() {
        attachTable(dashboardTable(PROXY));
        messages(message(1, AiMessageType.USER_MESSAGE, null), message(2, AiMessageType.ATTACHMENT, 5),
                message(3, AiMessageType.AI_RESPONSE, null), message(4, AiMessageType.USER_MESSAGE, null));

        assertThat(attachedSources.find(chat(), ELASTIC, ELASTIC).sources()).containsExactly(PROXY);
    }

    @Test
    void aTableAttachedSinceTheLatestQuestionIsNotYetUsed() {
        attachTable(dashboardTable(PROXY));
        messages(message(1, AiMessageType.USER_MESSAGE, null), message(2, AiMessageType.ATTACHMENT, 5));

        assertThat(attachedSources.find(chat(), ELASTIC, ELASTIC).present()).isFalse();
    }

    @Test
    void theAttachmentsWithTheLatestQuestionAreThoseSinceTheQuestionBefore() {
        assertThat(AttachedSources.withLatestQuestion(List.of())).isEmpty();
        assertThat(AttachedSources.withLatestQuestion(List.of(message(1, AiMessageType.ATTACHMENT, 5)))).isEmpty();
        assertThat(AttachedSources.withLatestQuestion(List.of(message(1, AiMessageType.ATTACHMENT, 5),
                message(2, AiMessageType.USER_MESSAGE, null), message(3, AiMessageType.ATTACHMENT, 6),
                message(4, AiMessageType.STEER_MESSAGE, 99), message(5, AiMessageType.ATTACHMENT, 7),
                message(6, AiMessageType.USER_MESSAGE, 98), message(7, AiMessageType.ATTACHMENT, 8))))
                .containsExactlyInAnyOrder(6, 7);
    }

    @Test
    void outsideAChatNothingIsAttached() {
        attachTable(dashboardTable(PROXY));
        final ToolCallContext mcp = ToolCallContext.builder(new ToolSession(ToolSession.Kind.MCP, "s",
                new ToolCaller(ToolCaller.Kind.EXTERNAL_CLIENT, "A client"))).build();

        assertThat(attachedSources.find(mcp, ELASTIC, ELASTIC)).isEqualTo(Attached.NONE);
    }

    @Test
    void theTablesTimeRangeIsThePeriodOnlyWhereTheCallGivesNone() {
        final Attached attached = new Attached(Kind.TABLE, List.of(PROXY), null, "now()-7d", "now()", null);

        final ToolCall none = attached.withPeriod(ToolCalls.call("t", "{\"entity\": \"p1\"}"), "time_from",
                "time_to");
        assertThat((Map<String, Object>) AbstractBuiltInTool.argsMap(none)).containsEntry("time_from", "now()-7d")
                .containsEntry("time_to", "now()").containsEntry("entity", "p1");

        final ToolCall given = ToolCalls.call("t", "{\"time_to\": \"2026-11-01\"}");
        assertThat(attached.withPeriod(given, "time_from", "time_to")).isSameAs(given);

        final Attached dashboard = new Attached(Kind.DASHBOARD, List.of(PROXY), null, null, null, null);
        final ToolCall call = ToolCalls.call("t", "{}");
        assertThat(dashboard.withPeriod(call, "time_from", "time_to")).isSameAs(call);
        assertThat(dashboard.tableNote()).isNull();
    }

    private static DashboardTableContext dashboardTable(final DocRef source) {
        return new DashboardTableContext("Table", null, DashboardSearchRequest.builder()
                .search(Search.builder().dataSourceRef(source).build())
                .build());
    }

    private void attachTable(final AskStroomAiContext context) {
        Mockito.when(aiService.getAttachmentsByChatId(1)).thenReturn(List.of(attachment(5)));
        Mockito.when(aiService.getAttachmentContextJson(5)).thenReturn(Optional.of(
                JsonUtil.writeValueAsString(context)));
        AttachedFixture.attachedWithQuestion(aiService, 1, 5);
    }

    private void messages(final AiChatMessage... messages) {
        Mockito.when(aiService.getMessages(1)).thenReturn(List.of(messages));
    }

    private static AiChatMessage message(final int id, final AiMessageType type, final Integer attachmentId) {
        return AttachedFixture.message(id, 1, type, attachmentId);
    }

    private void attachDashboard(final DocRef source) {
        final AiTabSearch search = new AiTabSearch("Requests", "table-1", dashboardTable(source), null, List.of(),
                null, false);
        Mockito.when(tabSnapshots.forLatestQuestion(1)).thenReturn(Optional.of(new StoredTabSnapshot(1, 1,
                DASHBOARD, "/", "Proxy dashboard", null, false, null, null, 0L, List.of(), List.of(search), null)));
    }

    private static AiChatAttachment attachment(final int id) {
        return new AiChatAttachment(id, 1, 0L, 0L, AiAttachmentStatus.READY, AiAttachmentType.DASHBOARD, "Table",
                1, false, null);
    }

    private static ToolCallContext chat() {
        return ToolCallContext.builder(ToolSession.chat(1)).build();
    }
}
