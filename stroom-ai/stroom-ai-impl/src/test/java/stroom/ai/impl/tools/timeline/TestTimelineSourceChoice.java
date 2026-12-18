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

package stroom.ai.impl.tools.timeline;

import stroom.ai.api.AiService;
import stroom.ai.impl.McpElicitations;
import stroom.ai.impl.TabSnapshots;
import stroom.ai.impl.TabSnapshots.StoredTabSnapshot;
import stroom.ai.impl.tools.FormAnswers;
import stroom.ai.impl.tools.ToolCallContext;
import stroom.ai.impl.tools.ToolCalls;
import stroom.ai.impl.tools.ToolRefusal;
import stroom.ai.impl.tools.ToolSession;
import stroom.ai.impl.tools.UserQuestions;
import stroom.ai.impl.tools.query.AttachedFixture;
import stroom.ai.impl.tools.query.AttachedSources;
import stroom.ai.impl.tools.query.DataSourceAccess;
import stroom.ai.impl.tools.query.IndexDataCheck;
import stroom.ai.impl.tools.query.IndexDataChecks;
import stroom.ai.impl.tools.timeline.TimelineSourceChoice.Answer;
import stroom.ai.impl.tools.timeline.TimelineSourceChoice.Chosen;
import stroom.ai.impl.tools.timeline.TimelineSourceChoice.Matched;
import stroom.ai.impl.workspace.WorkspaceException;
import stroom.ai.shared.AiAttachmentStatus;
import stroom.ai.shared.AiAttachmentType;
import stroom.ai.shared.AiChatAttachment;
import stroom.ai.shared.AiTabSearch;
import stroom.ai.shared.DashboardTableContext;
import stroom.dashboard.shared.DashboardDoc;
import stroom.dashboard.shared.DashboardSearchRequest;
import stroom.dashboard.shared.Search;
import stroom.docref.DocRef;
import stroom.index.shared.LuceneIndexDoc;
import stroom.query.api.ExpressionOperator;
import stroom.query.api.ExpressionTerm;
import stroom.query.api.ExpressionTerm.Condition;
import stroom.search.elastic.shared.ElasticIndexDoc;
import stroom.util.json.JsonUtil;

import io.modelcontextprotocol.spec.McpSchema.ElicitResult;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;

import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/// Which sources a timeline reads when neither the call nor a skill says: a form's choices, with a dashboard
/// attached and without; the user's own words matched to indexes and confirmed; all of them where no form can ask.
@SuppressWarnings("unchecked")
class TestTimelineSourceChoice {

    private static final DocRef PROXY = new DocRef(ElasticIndexDoc.TYPE, "proxy-uuid", "Web proxy");
    private static final DocRef WINDOWS = new DocRef(ElasticIndexDoc.TYPE, "windows-uuid", "Windows events");
    private static final DocRef ENDPOINT = new DocRef(ElasticIndexDoc.TYPE, "endpoint-uuid", "Endpoint events");
    private static final DocRef LUCENE = new DocRef(LuceneIndexDoc.TYPE, "lucene-uuid", "Old events");
    private static final DocRef DASHBOARD = new DocRef(DashboardDoc.TYPE, "dashboard-uuid", "Proxy dashboard");
    private static final Instant FROM = Instant.parse("2026-11-01T00:00:00Z");
    private static final Instant TO = Instant.parse("2026-11-08T00:00:00Z");
    private static final ExpressionOperator LOGONS = ExpressionOperator.builder()
            .addTerm(ExpressionTerm.builder().field("event.action").condition(Condition.EQUALS).value("logon")
                    .build())
            .build();

    private final DataSourceAccess dataSourceAccess = Mockito.mock(DataSourceAccess.class);
    private final TabSnapshots tabSnapshots = Mockito.mock(TabSnapshots.class);
    private final Map<DocRef, String> empty = new LinkedHashMap<>();
    private final Map<DocRef, String> unknown = new LinkedHashMap<>();
    private final List<List<Instant>> periods = new ArrayList<>();
    private final TimelineSourceChoice choice = new TimelineSourceChoice(dataSourceAccess, () -> tabSnapshots,
            IndexDataChecks.holding(empty, unknown, periods));

    @Test
    void withADashboardAttachedItsDataSourceIsTheFirstChoice() {
        supported();
        Mockito.when(dataSourceAccess.canUse(PROXY)).thenReturn(true);
        final AiTabSearch search = new AiTabSearch("Requests", "table-1", new DashboardTableContext("d", null,
                DashboardSearchRequest.builder().search(Search.builder().dataSourceRef(PROXY).build()).build()),
                null, List.of(), null, false);
        Mockito.when(tabSnapshots.forLatestQuestion(1)).thenReturn(Optional.of(new StoredTabSnapshot(1, 1,
                DASHBOARD, "/", "Proxy dashboard", null, false, null, null, 0L, List.of(), List.of(search), null)));
        final Answers answers = new Answers(Map.of("sources", TimelineSourceChoice.DASHBOARD + " (Web proxy)"));

        final Chosen chosen = choice.choose(ToolCalls.call("activity_timeline", "{}"), chat(answers), "t", FROM, TO);

        assertThat(enumOf(answers.forms.getFirst(), "sources")).containsExactly(TimelineSourceChoice.DASHBOARD
                                                                                + " (Web proxy)",
                TimelineSourceChoice.ALL, TimelineSourceChoice.OWN_WORDS);
        assertThat(chosen.indexes()).containsExactly(PROXY);
        assertThat(chosen.all()).isFalse();
        // The box for the user's own words: an example, then what it is for (decided by the user 2026-12-18).
        assertThat((Map<String, Object>) ((Map<String, Object>) answers.forms.getFirst().get("properties"))
                .get("other")).containsEntry("x-stroom-placeholder", "The data sources, in your words")
                // Shown only by the last option (decided by the user 2026-12-18: never a box standing alone under
                // the options).
                .containsEntry("x-stroom-typed-for", Map.of("field", "sources", "options",
                        List.of(TimelineSourceChoice.OWN_WORDS)));
        assertThat(TimelineSourceChoice.OWN_WORDS).isEqualTo("Other data sources");
    }

    @Test
    void withoutADashboardAllSupportedIsTheDefault() {
        supported();
        final Answers answers = new Answers(Map.of("sources", TimelineSourceChoice.ALL));

        final Chosen chosen = choice.choose(ToolCalls.call("activity_timeline", "{}"), chat(answers), "t", FROM, TO);

        final Map<String, Object> sources = (Map<String, Object>) ((Map<String, Object>) answers.forms.getFirst()
                .get("properties")).get("sources");
        assertThat((List<String>) sources.get("enum")).containsExactly(TimelineSourceChoice.ALL,
                TimelineSourceChoice.OWN_WORDS);
        assertThat(sources).containsEntry("default", TimelineSourceChoice.ALL);
        // Elastic Indexes only.
        assertThat(chosen.indexes()).containsExactly(PROXY, WINDOWS, ENDPOINT);
        assertThat(chosen.all()).isTrue();
    }

    @Test
    void theUsersWordsAreMatchedAWordMostIndexesHaveChoosingNothingAlone() {
        final List<DocRef> indexes = List.of(PROXY, WINDOWS, ENDPOINT, new DocRef(ElasticIndexDoc.TYPE, "x",
                "Mail events"));

        final Matched matched = TimelineSourceChoice.match("web proxy logs and Windows events", indexes,
                doc -> PROXY.equals(doc)
                        ? "The web proxy's logs."
                        : "");

        // "events" names three of the four: they're listed, but only those another word names are chosen.
        assertThat(matched.listed()).containsExactlyElementsOf(indexes);
        assertThat(matched.preselected()).containsExactly(PROXY, WINDOWS);
    }

    @Test
    void theUsersWordsAreShownToConfirmAndOnlyWhatTheyPickIsRead() {
        supported();
        final Answers answers = new Answers(Map.of("sources", TimelineSourceChoice.OWN_WORDS, "other",
                "windows", "indexes", List.of("Windows events")));

        final Chosen chosen = choice.choose(ToolCalls.call("activity_timeline", "{}"), chat(answers), "t", FROM, TO);

        assertThat(enumOf(answers.forms.get(1), "indexes")).containsExactly("Windows events");
        assertThat(chosen.indexes()).containsExactly(WINDOWS);
        assertThat(chosen.how()).contains("'windows'");
    }

    @Test
    void whereNoFormCanAskEverySupportedIndexIsTakenAndADeclineBuildsNothing() {
        supported();

        final Chosen all = choice.choose(ToolCalls.call("activity_timeline", "{}"), chat(UserQuestions.NONE), "t", FROM,
                TO);
        assertThat(all.indexes()).hasSize(3);
        assertThat(all.how()).contains("no form could ask which");

        final UserQuestions declining = new Answers(Map.of()) {
            @Override
            public ElicitResult ask(final String toolName, final String callId, final String intro,
                                    final Map<String, Object> form) {
                return new ElicitResult(ElicitResult.Action.DECLINE, null);
            }
        };
        assertThatThrownBy(() -> choice.choose(ToolCalls.call("activity_timeline", "{}"), chat(declining), "t", FROM,
                TO))
                .isInstanceOf(WorkspaceException.class).hasMessageContaining("didn't choose");
    }

    @Test
    void aMessageSentInsteadOfEitherFormBuildsNothingAndIsReplied() {
        // Seen in chat 197: a tool took a form put aside by the user's message as their answer.
        supported();
        assertThatThrownBy(() -> choice.choose(ToolCalls.call("activity_timeline", "{}"),
                chat(FormAnswers.sendingInstead("Just the proxy")), "t", FROM, TO))
                .isInstanceOf(ToolRefusal.class)
                .hasMessageContaining("The user sent a message instead of answering 'Which data sources should the "
                                      + "timeline read?': \"Just the proxy\". Nothing was done.");

        // Its words chosen, then a message sent instead of confirming the indexes they match.
        final UserQuestions confirmingInstead = new Answers(Map.of("sources", TimelineSourceChoice.OWN_WORDS,
                "other", "windows")) {
            private int asked;

            @Override
            public ElicitResult ask(final String toolName, final String callId, final String intro,
                                    final Map<String, Object> form) {
                return asked++ == 0
                        ? super.ask(toolName, callId, intro, form)
                        : new ElicitResult(ElicitResult.Action.CANCEL, null, Map.of(McpElicitations.SENT_INSTEAD,
                                "And the endpoint"));
            }
        };
        assertThatThrownBy(() -> choice.choose(ToolCalls.call("activity_timeline", "{}"), chat(confirmingInstead),
                "t", FROM, TO))
                .isInstanceOf(ToolRefusal.class)
                .hasMessageContaining("'Read these data sources?': \"And the endpoint\"");
    }

    @Test
    void indexesHoldingNoDocumentsInThePeriodAreNeitherChoicesNorReadNorNamedInTheForm() {
        // Seen in testing: the form offered indexes with no data at all.
        supported();
        empty.put(WINDOWS, IndexDataCheck.NO_DOCUMENTS_IN_PERIOD);
        final List<String> intros = new ArrayList<>();
        final Answers answers = new Answers(Map.of("sources", TimelineSourceChoice.ALL)) {
            @Override
            public ElicitResult ask(final String toolName, final String callId, final String intro,
                                    final Map<String, Object> form) {
                intros.add(intro);
                return super.ask(toolName, callId, intro, form);
            }
        };

        final Chosen chosen = choice.choose(ToolCalls.call("activity_timeline", "{}"), chat(answers), "t", FROM, TO);

        // The form says nothing of the empty ones (the user, 2026-11-28).
        assertThat(intros.getFirst()).endsWith("Supported: the 2 Elastic Index(es) you can use holding documents "
                                               + "in the period.");
        assertThat(intros.getFirst()).doesNotContain("Windows events").doesNotContain("Left out");
        assertThat(chosen.indexes()).containsExactly(PROXY, ENDPOINT);
        assertThat(chosen.how()).contains("left out, holding no data: Windows events (no documents in the period)");
    }

    @Test
    void theConfirmingFormListsOnlyIndexesHoldingDocuments() {
        supported();
        empty.put(WINDOWS, IndexDataCheck.NO_DOCUMENTS_IN_PERIOD);
        // Words matching nothing list every supported index: the empty one isn't among them.
        final Answers answers = new Answers(Map.of("sources", TimelineSourceChoice.OWN_WORDS, "other",
                "mainframe", "indexes", List.of("Web proxy")));

        final Chosen chosen = choice.choose(ToolCalls.call("activity_timeline", "{}"), chat(answers), "t", FROM, TO);

        assertThat(enumOf(answers.forms.get(1), "indexes")).containsExactly("Web proxy", "Endpoint events");
        assertThat(chosen.indexes()).containsExactly(PROXY);
    }

    @Test
    void anAttachedDashboardsEmptyIndexIsNotOffered() {
        supported();
        empty.put(PROXY, IndexDataCheck.NO_INDEX);
        Mockito.when(dataSourceAccess.canUse(PROXY)).thenReturn(true);
        final AiTabSearch search = new AiTabSearch("Requests", "table-1", new DashboardTableContext("d", null,
                DashboardSearchRequest.builder().search(Search.builder().dataSourceRef(PROXY).build()).build()),
                null, List.of(), null, false);
        Mockito.when(tabSnapshots.forLatestQuestion(1)).thenReturn(Optional.of(new StoredTabSnapshot(1, 1,
                DASHBOARD, "/", "Proxy dashboard", null, false, null, null, 0L, List.of(), List.of(search), null)));
        final Answers answers = new Answers(Map.of("sources", TimelineSourceChoice.ALL));

        choice.choose(ToolCalls.call("activity_timeline", "{}"), chat(answers), "t", FROM, TO);

        assertThat(enumOf(answers.forms.getFirst(), "sources")).containsExactly(TimelineSourceChoice.ALL,
                TimelineSourceChoice.OWN_WORDS);
    }

    @Test
    void whenNoIndexHoldsDocumentsInThePeriodNoFormIsShownAndItSaysWhy() {
        supported();
        empty.put(PROXY, IndexDataCheck.NO_DOCUMENTS_IN_PERIOD);
        empty.put(WINDOWS, IndexDataCheck.NO_INDEX);
        empty.put(ENDPOINT, IndexDataCheck.NO_DOCUMENTS_IN_PERIOD);
        final Answers answers = new Answers(Map.of("sources", TimelineSourceChoice.ALL));

        assertThatThrownBy(() -> choice.choose(ToolCalls.call("activity_timeline", "{}"), chat(answers), "t", FROM,
                TO))
                .isInstanceOf(WorkspaceException.class)
                .hasMessageContaining("None of the 3 Elastic Index(es) you can use holds documents in the period")
                .hasMessageContaining("Windows events (" + IndexDataCheck.NO_INDEX + ")");
        assertThat(answers.forms).isEmpty();
    }

    @Test
    void whereNoFormCanAskOnlyIndexesHoldingDocumentsAreTakenSaidInTheResult() {
        supported();
        empty.put(ENDPOINT, IndexDataCheck.NO_DOCUMENTS_IN_PERIOD);

        final Chosen all = choice.choose(ToolCalls.call("activity_timeline", "{}"), chat(UserQuestions.NONE), "t",
                FROM, TO);

        assertThat(all.indexes()).containsExactly(PROXY, WINDOWS);
        assertThat(all.how()).contains("Endpoint events (no documents in the period)");
    }

    @Test
    void indexesThatCouldntBeCheckedAreLeftOutAndNotNamed() {
        // Seen in chat 197: three indexes on a cluster refusing authentication were kept as supported, and the
        // timeline then failed on each.
        supported();
        unknown.put(WINDOWS, "security_exception: unable to authenticate user");
        final List<String> intros = new ArrayList<>();
        final Answers answers = new Answers(Map.of("sources", TimelineSourceChoice.ALL)) {
            @Override
            public ElicitResult ask(final String toolName, final String callId, final String intro,
                                    final Map<String, Object> form) {
                intros.add(intro);
                return super.ask(toolName, callId, intro, form);
            }
        };

        final Chosen chosen = choice.choose(ToolCalls.call("activity_timeline", "{}"), chat(answers), "t", FROM, TO);

        assertThat(chosen.indexes()).containsExactly(PROXY, ENDPOINT);
        assertThat(intros.getFirst()).contains("Supported: the 2 Elastic Index(es)").doesNotContain("Windows");
        assertThat(chosen.how()).doesNotContain("Windows").doesNotContain("authenticate");
    }

    @Test
    void whereNoFormCanAskIndexesThatCouldntBeCheckedAreNeitherTakenNorNamed() {
        supported();
        unknown.put(WINDOWS, "Connection refused");

        final Chosen all = choice.choose(ToolCalls.call("activity_timeline", "{}"), chat(UserQuestions.NONE), "t",
                FROM, TO);

        assertThat(all.indexes()).containsExactly(PROXY, ENDPOINT);
        assertThat(all.how()).doesNotContain("Windows").doesNotContain("refused").doesNotContain("couldn't check");
    }

    @Test
    void whenNoIndexCouldBeCheckedTheRefusalSaysSoBriefly() {
        supported();
        unknown.put(PROXY, "Connection refused");
        unknown.put(WINDOWS, "Connection refused");
        empty.put(ENDPOINT, IndexDataCheck.NO_DOCUMENTS_IN_PERIOD);
        final Answers answers = new Answers(Map.of("sources", TimelineSourceChoice.ALL));

        assertThatThrownBy(() -> choice.choose(ToolCalls.call("activity_timeline", "{}"), chat(answers), "t", FROM,
                TO))
                .isInstanceOf(WorkspaceException.class)
                .hasMessageContaining("None of the 3 Elastic Index(es) you can use")
                .hasMessageContaining("2 couldn't be checked (Connection refused)");
        assertThat(answers.forms).isEmpty();
    }

    @Test
    void withAPeriodTheIndexesAreCheckedOverIt() {
        supported();

        choice.choose(ToolCalls.call("activity_timeline", "{}"), chat(UserQuestions.NONE), "t", FROM, TO);

        assertThat(periods).isNotEmpty().allSatisfy(period -> assertThat(period).containsExactly(FROM, TO));
    }

    @Test
    void withNoPeriodGivenTheIndexesAreCheckedForDocumentsAtAnyTime() {
        // An index holding the person's older events isn't left out before a period is chosen (the user,
        // 2026-11-28).
        supported();
        empty.put(WINDOWS, IndexDataCheck.NO_DOCUMENTS);
        final List<String> intros = new ArrayList<>();
        final Answers answers = new Answers(Map.of("sources", TimelineSourceChoice.ALL)) {
            @Override
            public ElicitResult ask(final String toolName, final String callId, final String intro,
                                    final Map<String, Object> form) {
                intros.add(intro);
                return super.ask(toolName, callId, intro, form);
            }
        };

        final Chosen chosen = choice.choose(ToolCalls.call("activity_timeline", "{}"), chat(answers), "t", null,
                null);

        assertThat(periods).hasSize(3).allSatisfy(period -> assertThat(period).containsOnlyNulls());
        assertThat(chosen.indexes()).containsExactly(PROXY, ENDPOINT);
        assertThat(intros.getFirst()).endsWith("Supported: the 2 Elastic Index(es) you can use holding documents.");
    }

    @Test
    void whereNoFormCanAskAnAttachedDashboardsSourcesAreTakenWithoutCheckingTheRest() {
        supported();
        attachDashboard(PROXY);

        final Chosen chosen = choice.choose(ToolCalls.call("activity_timeline", "{}"), chat(UserQuestions.NONE), "t",
                FROM, TO);

        assertThat(chosen.indexes()).containsExactly(PROXY);
        assertThat(chosen.all()).isFalse();
        assertThat(chosen.how()).startsWith("the attached dashboard's sources (Web proxy): no form could ask which");
        // Only the dashboard's source was checked for documents.
        assertThat(periods).hasSize(1);
    }

    @Test
    void whereNoFormCanAskAnAttachedDashboardHoldingNothingFallsBackToEverySupportedIndex() {
        supported();
        empty.put(PROXY, IndexDataCheck.NO_DOCUMENTS);
        attachDashboard(PROXY);

        final Chosen chosen = choice.choose(ToolCalls.call("activity_timeline", "{}"), chat(UserQuestions.NONE), "t",
                FROM, TO);

        assertThat(chosen.indexes()).containsExactly(WINDOWS, ENDPOINT);
        assertThat(chosen.all()).isTrue();
        assertThat(chosen.how()).contains("the attached dashboard's sources (Web proxy) hold none in the period");
    }

    @Test
    void anAttachedTablesQueryIsTheFirstChoiceReadUnderItsConditions() {
        supported();
        final TimelineSourceChoice withTable = withTable(WINDOWS);
        final Answers answers = new Answers(Map.of("sources", TimelineSourceChoice.TABLE + " (Windows events)"));

        final Chosen chosen = withTable.choose(ToolCalls.call("activity_timeline", "{}"), chat(answers), "t", FROM,
                TO);

        final Map<String, Object> sources = (Map<String, Object>) ((Map<String, Object>) answers.forms.getFirst()
                .get("properties")).get("sources");
        assertThat((List<String>) sources.get("enum")).containsExactly(TimelineSourceChoice.TABLE
                                                                       + " (Windows events)",
                TimelineSourceChoice.ALL, TimelineSourceChoice.OWN_WORDS);
        assertThat(sources).containsEntry("default", TimelineSourceChoice.TABLE + " (Windows events)");
        assertThat(chosen.indexes()).containsExactly(WINDOWS);
        assertThat(chosen.filters().of(WINDOWS)).isEqualTo(LOGONS);
        assertThat(chosen.filters().of(PROXY)).isNull();
        assertThat(chosen.how()).startsWith("the attached table's query (Windows events), as the user chose. The "
                                            + "attached table's query was used: its conditions (");
    }

    @Test
    void whereNoFormCanAskAnAttachedTablesQueryIsTaken() {
        supported();

        final Chosen chosen = withTable(WINDOWS).choose(ToolCalls.call("activity_timeline", "{}"),
                chat(UserQuestions.NONE), "t", FROM, TO);

        assertThat(chosen.indexes()).containsExactly(WINDOWS);
        assertThat(chosen.filters().of(WINDOWS)).isEqualTo(LOGONS);
        assertThat(chosen.how()).startsWith("the attached table's query (Windows events): no form could ask which")
                .contains("not its column filters or conditional formatting");
    }

    @Test
    void withATableAndADashboardAttachedTheTableIsTheFirstChoice() {
        supported();
        attachDashboard(PROXY);
        final Answers answers = new Answers(Map.of("sources", TimelineSourceChoice.ALL));

        final Chosen chosen = withTable(WINDOWS).choose(ToolCalls.call("activity_timeline", "{}"), chat(answers),
                "t", FROM, TO);

        assertThat(enumOf(answers.forms.getFirst(), "sources")).containsExactly(TimelineSourceChoice.TABLE
                                                                                + " (Windows events)",
                TimelineSourceChoice.ALL, TimelineSourceChoice.OWN_WORDS);
        // The user chose otherwise: no filter.
        assertThat(chosen.all()).isTrue();
        assertThat(chosen.filters().isEmpty()).isTrue();
    }

    @Test
    void anAttachedTableOfAnotherTypeIsSaidAndTheUsualChoiceMade() {
        supported();

        final Chosen chosen = withTable(LUCENE).choose(ToolCalls.call("activity_timeline", "{}"),
                chat(UserQuestions.NONE), "t", FROM, TO);

        assertThat(chosen.all()).isTrue();
        assertThat(chosen.indexes()).containsExactly(PROXY, WINDOWS, ENDPOINT);
        assertThat(chosen.how()).contains("The attached table's data source, Old events (Index), isn't one this "
                                          + "tool can read under the table's query");
    }

    @Test
    void theFormsOtherChoicesDontTakeTheTablesPeriodAndAreCheckedOverTheCalls() {
        supported();
        final Answers answers = new Answers(Map.of("sources", TimelineSourceChoice.ALL));
        final TimelineSourceChoice withTable = withTable(WINDOWS);

        final Chosen chosen = withTable.choose(ToolCalls.call("activity_timeline", "{}"), chat(answers), "t", null,
                null, withTable.attached(chat(answers)), FROM, TO);

        assertThat(chosen.all()).isTrue();
        assertThat(chosen.readsTable()).isFalse();
        assertThat(chosen.filters().isEmpty()).isTrue();
        // The supported indexes checked at any time, as the call gives no period: not over the table's.
        assertThat(periods).isNotEmpty().allSatisfy(period -> assertThat(period).containsOnlyNulls());
    }

    @Test
    void theFormsTableChoiceReadsTheTablesQueryInItsPeriod() {
        supported();
        final Answers answers = new Answers(Map.of("sources", TimelineSourceChoice.TABLE + " (Windows events)"));
        final TimelineSourceChoice withTable = withTable(WINDOWS);

        final Chosen chosen = withTable.choose(ToolCalls.call("activity_timeline", "{}"), chat(answers), "t", null,
                null, withTable.attached(chat(answers)), FROM, TO);

        assertThat(chosen.indexes()).containsExactly(WINDOWS);
        assertThat(chosen.readsTable()).isTrue();
    }

    @Test
    void whereNoFormCanAskTheTableIsCheckedOverItsPeriodAndItsQueryRead() {
        supported();
        final TimelineSourceChoice withTable = withTable(WINDOWS);

        final Chosen chosen = withTable.choose(ToolCalls.call("activity_timeline", "{}"), chat(UserQuestions.NONE),
                "t", null, null, withTable.attached(chat(UserQuestions.NONE)), FROM, TO);

        assertThat(chosen.indexes()).containsExactly(WINDOWS);
        assertThat(chosen.readsTable()).isTrue();
        assertThat(periods).containsExactly(List.of(FROM, TO));
    }

    @Test
    void whereNoFormCanAskATableHoldingNothingInItsPeriodFallsBackOverTheCallsPeriod() {
        supported();
        empty.put(WINDOWS, "no documents in the period");
        final TimelineSourceChoice withTable = withTable(WINDOWS);

        final Chosen chosen = withTable.choose(ToolCalls.call("activity_timeline", "{}"), chat(UserQuestions.NONE),
                "t", null, null, withTable.attached(chat(UserQuestions.NONE)), FROM, TO);

        assertThat(chosen.all()).isTrue();
        assertThat(chosen.readsTable()).isFalse();
        assertThat(chosen.indexes()).containsExactly(PROXY, ENDPOINT);
        assertThat(chosen.how()).contains("(the attached table's query (Windows events) hold none in the period)");
        // The table over its period, then every supported index at any time.
        assertThat(periods.getFirst()).containsExactly(FROM, TO);
        assertThat(periods.subList(1, periods.size())).isNotEmpty()
                .allSatisfy(period -> assertThat(period).containsOnlyNulls());
    }

    @Test
    void eachChoiceInTheFormGivesTheAnswerToKeepAndNoFormNone() {
        supported();
        attachDashboard(PROXY);

        final Chosen dashboard = choice.choose(ToolCalls.call("activity_timeline", "{}"), chat(new Answers(Map.of(
                "sources", TimelineSourceChoice.DASHBOARD + " (Web proxy)"))), "t", FROM, TO);
        final Chosen all = choice.choose(ToolCalls.call("activity_timeline", "{}"), chat(new Answers(Map.of(
                "sources", TimelineSourceChoice.ALL))), "t", FROM, TO);
        final Chosen words = choice.choose(ToolCalls.call("activity_timeline", "{}"), chat(new Answers(Map.of(
                "sources", TimelineSourceChoice.OWN_WORDS, "other", "windows", "indexes", List.of("Windows events")))),
                "t", FROM, TO);
        final Chosen unasked = choice.choose(ToolCalls.call("activity_timeline", "{}"), chat(UserQuestions.NONE), "t",
                FROM, TO);

        assertThat(dashboard.answer()).isEqualTo(new Answer(Answer.Kind.ATTACHED, List.of("proxy-uuid"),
                "the attached dashboard's sources (Web proxy)"));
        assertThat(all.answer()).isEqualTo(new Answer(Answer.Kind.ALL, List.of(), "all supported data sources"));
        assertThat(words.answer()).isEqualTo(new Answer(Answer.Kind.CONFIRMED, List.of("windows-uuid"),
                "the data sources matching their words 'windows'"));
        assertThat(unasked.answer()).isNull();
    }

    @Test
    void allSupportedChosenEarlierIsCheckedAgainOverThisCallsPeriodAndSaidAsTheUsers() {
        supported();
        empty.put(WINDOWS, "none");

        final Chosen chosen = choice.reuse(new Answer(Answer.Kind.ALL, List.of(), "all supported data sources"),
                chat(UserQuestions.NONE), FROM, TO, AttachedSources.Attached.NONE);

        assertThat(chosen.indexes()).containsExactly(PROXY, ENDPOINT);
        assertThat(chosen.all()).isTrue();
        assertThat(chosen.how()).startsWith("as the user chose earlier in this chat (all supported data sources); "
                                            + "left out, holding no data: ");
        assertThat(chosen.answer()).isNull();
        assertThat(periods).hasSize(3).allSatisfy(period -> assertThat(period).containsExactly(FROM, TO));
    }

    @Test
    void indexesConfirmedEarlierAreReadWhileUsableAndAskedAfreshWhenNoneIs() {
        supported();
        final Answer earlier = new Answer(Answer.Kind.CONFIRMED, List.of("windows-uuid", "gone-uuid"),
                "the data sources matching their words 'windows'");

        final Chosen chosen = choice.reuse(earlier, chat(UserQuestions.NONE), FROM, TO,
                AttachedSources.Attached.NONE);

        assertThat(chosen.indexes()).containsExactly(WINDOWS);
        assertThat(chosen.all()).isFalse();
        assertThat(chosen.how()).isEqualTo("as the user chose earlier in this chat (the data sources matching their "
                                           + "words 'windows': Windows events)");
        assertThat(choice.reuse(new Answer(Answer.Kind.CONFIRMED, List.of("gone-uuid"), "x"),
                chat(UserQuestions.NONE), FROM, TO, AttachedSources.Attached.NONE)).isNull();
    }

    @Test
    void anAttachmentsSourcesChosenEarlierAreReadWhileItGivesThemAndAskedAfreshOnceItDoesnt() {
        supported();
        attachDashboard(PROXY);
        final ToolCallContext context = chat(UserQuestions.NONE);
        final Answer earlier = new Answer(Answer.Kind.ATTACHED, List.of("proxy-uuid"),
                "the attached dashboard's sources (Web proxy)");

        final Chosen chosen = choice.reuse(earlier, context, FROM, TO, choice.attached(context));

        assertThat(chosen.indexes()).containsExactly(PROXY);
        assertThat(chosen.how()).isEqualTo("as the user chose earlier in this chat (the attached dashboard's "
                                           + "sources (Web proxy))");
        assertThat(choice.reuse(earlier, context, FROM, TO, AttachedSources.Attached.NONE)).isNull();
    }

    // A choice with a table of the source attached to the chat, read under LOGONS.
    private TimelineSourceChoice withTable(final DocRef source) {
        Mockito.when(dataSourceAccess.canUse(source)).thenReturn(true);
        final AiService aiService = Mockito.mock(AiService.class);
        Mockito.when(aiService.getAttachmentsByChatId(1)).thenReturn(List.of(new AiChatAttachment(5, 1, 0L, 0L,
                AiAttachmentStatus.READY, AiAttachmentType.DASHBOARD, "Logons", 1, false, null)));
        Mockito.when(aiService.getAttachmentContextJson(5)).thenReturn(Optional.of(JsonUtil.writeValueAsString(
                new DashboardTableContext("Logons", null, DashboardSearchRequest.builder()
                        .search(Search.builder().dataSourceRef(source).expression(LOGONS).build())
                        .build()))));
        AttachedFixture.attachedWithQuestion(aiService, 1, 5);
        return new TimelineSourceChoice(dataSourceAccess, new AttachedSources(() -> tabSnapshots, () -> aiService,
                dataSourceAccess, null), IndexDataChecks.holding(empty, unknown, periods));
    }

    private void attachDashboard(final DocRef source) {
        Mockito.when(dataSourceAccess.canUse(source)).thenReturn(true);
        final AiTabSearch search = new AiTabSearch("Requests", "table-1", new DashboardTableContext("d", null,
                DashboardSearchRequest.builder().search(Search.builder().dataSourceRef(source).build()).build()),
                null, List.of(), null, false);
        Mockito.when(tabSnapshots.forLatestQuestion(1)).thenReturn(Optional.of(new StoredTabSnapshot(1, 1,
                DASHBOARD, "/", "Proxy dashboard", null, false, null, null, 0L, List.of(), List.of(search), null)));
    }

    private void supported() {
        Mockito.when(dataSourceAccess.listUsable()).thenReturn(List.of(PROXY, LUCENE, WINDOWS, ENDPOINT));
    }

    private static List<String> enumOf(final Map<String, Object> form, final String key) {
        final Map<String, Object> field = (Map<String, Object>) ((Map<String, Object>) form.get("properties"))
                .get(key);
        return field.get("enum") != null
                ? (List<String>) field.get("enum")
                : (List<String>) ((Map<String, Object>) field.get("items")).get("enum");
    }

    private static ToolCallContext chat(final UserQuestions questions) {
        return ToolCallContext.builder(ToolSession.chat(1)).userQuestions(questions).build();
    }


    // --------------------------------------------------------------------------------


    // A user answering each form from the same answers.
    private static class Answers implements UserQuestions {

        private final Map<String, Object> answers;
        private final List<Map<String, Object>> forms = new ArrayList<>();

        Answers(final Map<String, Object> answers) {
            this.answers = answers;
        }

        @Override
        public boolean canAsk() {
            return true;
        }

        @Override
        public ElicitResult ask(final String toolName,
                                final String callId,
                                final String intro,
                                final Map<String, Object> form) {
            forms.add(form);
            return new ElicitResult(ElicitResult.Action.ACCEPT, answers);
        }
    }
}
