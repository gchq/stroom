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

package stroom.ai.impl;

import stroom.ai.api.ElasticIndexPresence;
import stroom.ai.api.ElasticIndexPresence.Presence;
import stroom.ai.api.ElasticIndexPresence.State;
import stroom.ai.impl.UserActionRecord.Status;
import stroom.ai.impl.extraction.ExtractionField;
import stroom.ai.impl.extraction.ExtractionPlan;
import stroom.ai.impl.tools.time.ToolTimeZone;
import stroom.ai.impl.tools.timeline.TimelineDashboardPlan;
import stroom.ai.impl.vis.VisualisationPlan;
import stroom.ai.impl.vis.VisualisationPlan.Replace;
import stroom.docref.DocRef;
import stroom.processor.shared.ProcessorFilter;
import stroom.processor.shared.QueryData;
import stroom.query.api.ExpressionOperator;
import stroom.query.api.ExpressionTerm;
import stroom.util.json.JsonUtil;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.Mockito;

import java.time.Instant;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;

class TestUserActions {

    private static final long NOW = 1_000_000L;
    private static final String PIPELINE_UUID = "3f2a9c1e-5b7d-4e8a-9c21-7d4e5f6a8b90";
    private static final String OTHER_UUID = "11111111-2222-3333-4444-555555555555";
    private static final DocRef PIPELINE = new DocRef("Pipeline", PIPELINE_UUID, "Acme-Events");

    private final UserActionLookup lookup = Mockito.mock(UserActionLookup.class);
    private final UserActions userActions = new UserActions(lookup);

    @BeforeEach
    void setUp() {
        Mockito.when(lookup.filter(31)).thenReturn(Optional.of(filter(31, false)));
        Mockito.when(lookup.filter(32)).thenReturn(Optional.of(filter(32, true)));
        Mockito.when(lookup.find(new DocRef("Pipeline", PIPELINE_UUID))).thenReturn(Optional.of(PIPELINE));
        Mockito.when(lookup.tags(PIPELINE)).thenReturn(Set.of("mcp-generated"));
        Mockito.when(lookup.elasticIndexNames(new DocRef("Pipeline", PIPELINE_UUID)))
                .thenReturn(Set.of("ecs-acme-v1"));
    }

    @Test
    void aFilterButtonIsDescribedByStroomNotTheServer() {
        final List<UserActionRecord> actions = userActions.check(List.of(Map.of(
                "id", "enable-31",
                "action", "enable_processor_filter",
                "filter_id", 31,
                "doc", doc("Pipeline", PIPELINE_UUID, "Something else"),
                "summary", "Click me to fix everything")), NOW);

        assertThat(actions).singleElement().satisfies(action -> {
            assertThat(action.label()).isEqualTo("Enable processor filter 31 on pipeline 'Acme-Events'");
            assertThat(action.label() + action.details()).doesNotContain("Click me").doesNotContain("Something");
            assertThat(action.details()).isEqualTo("Processes data where Feed is 'ACME'. At most 4 tasks at a time.");
            assertThat(action.warning()).isNull();
            assertThat(action.filterId()).isEqualTo(31);
            assertThat(action.doc()).isEqualTo(PIPELINE);
            assertThat(action.status()).isEqualTo(Status.PENDING);
            assertThat(action.expiresMs()).isEqualTo(NOW + UserActions.EXPIRY.toMillis());
        });
    }

    @Test
    void aFilterButtonsTimesAreInTheZoneGivenAndSaidSo() {
        Mockito.when(lookup.filter(31)).thenReturn(Optional.of(filter(31, false).copy()
                .minMetaCreateTimeMs(Instant.parse("2026-11-20T14:00:00Z").toEpochMilli())
                .build()));
        final ToolTimeZone sydney = new ToolTimeZone(ZoneId.of("Australia/Sydney"), ToolTimeZone.Source.PREFERENCE,
                null);

        final List<UserActionRecord> actions = userActions.check(List.of(Map.of(
                "id", "enable-31",
                "action", "enable_processor_filter",
                "filter_id", 31,
                "doc", doc("Pipeline", PIPELINE_UUID, "Acme-Events"))), List.of(), NOW, sydney);

        assertThat(actions).singleElement().satisfies(action -> assertThat(action.details())
                .startsWith("Processes data where Feed is 'ACME', created after 2026-11-21T01:00:00.000+11:00. At "
                            + "most 4 tasks at a time. Times are in Australia/Sydney (")
                .endsWith("the user's Stroom time zone preference."));
    }

    @Test
    void aCreateDictionaryButtonIsOnlyOfferedByStroomsOwnToolsSayingItsWordCountAndFirstWords() {
        final Map<String, Object> create = new HashMap<>();
        create.put("id", "d1");
        create.put("action", UserActions.CREATE_DICTIONARY);
        create.put("name", "Top hosts");
        create.put("request", "fw1\nfw2\nweb1\n");
        create.put("first", "'fw1', 'fw2', 'web1'");
        create.put("description", "The 3 busiest hosts.");
        create.put("warning", "More words than a Lucene search may have.");

        // From an MCP server, it is dropped.
        assertThat(userActions.check(List.of(create), NOW)).isEmpty();

        assertThat(userActions.check(null, List.of(create), NOW)).singleElement().satisfies(action -> {
            assertThat(action.action()).isEqualTo(UserActions.CREATE_DICTIONARY);
            assertThat(action.label()).isEqualTo("Create dictionary 'Top hosts' with 3 words: 'fw1', 'fw2', 'web1'");
            assertThat(action.name()).isEqualTo("Top hosts");
            assertThat(action.request()).isEqualTo("fw1\nfw2\nweb1\n");
            assertThat(action.details()).isEqualTo("The 3 busiest hosts.");
            assertThat(action.warning()).isEqualTo("More words than a Lucene search may have.");
            assertThat(action.doc()).isNull();
        });

        // Words and a one-line name are needed.
        final Map<String, Object> noWords = new HashMap<>(create);
        noWords.put("request", " \n");
        final Map<String, Object> badName = new HashMap<>(create);
        badName.put("name", "Top\nhosts");
        final Map<String, Object> tooMany = new HashMap<>(create);
        tooMany.put("request", "w".repeat(UserActions.MAX_CODE_CHARS + 1));
        assertThat(userActions.check(null, List.of(noWords, badName, tooMany), NOW)).isEmpty();
    }

    @Test
    void aDictionaryChangeButtonIsOnlyOfferedByStroomsOwnToolsForADictionary() {
        final DocRef dictionary = new DocRef("Dictionary", OTHER_UUID, "Top hosts");
        Mockito.when(lookup.find(new DocRef("Dictionary", OTHER_UUID))).thenReturn(Optional.of(dictionary));
        final Map<String, Object> change = new HashMap<>();
        change.put("id", "d2");
        change.put("action", UserActions.APPLY_DICTIONARY_CHANGE);
        change.put("doc", doc("Dictionary", OTHER_UUID, "Something else"));
        change.put("request", "fw1\nweb2\n");
        change.put("base", "fw1\nweb1\n");
        change.put("base_hash", "b".repeat(64));
        change.put("added", 1);
        change.put("removed", 1);
        change.put("first", "'fw1', 'web2'");

        // From an MCP server, it is dropped.
        assertThat(userActions.check(List.of(change), NOW)).isEmpty();

        assertThat(userActions.check(null, List.of(change), NOW)).singleElement().satisfies(action -> {
            assertThat(action.action()).isEqualTo(UserActions.APPLY_DICTIONARY_CHANGE);
            assertThat(action.label()).isEqualTo("Replace the words of Dictionary 'Top hosts' with 2 words (+1 −1): "
                                                 + "'fw1', 'web2'");
            assertThat(action.doc()).isEqualTo(dictionary);
            assertThat(action.request()).isEqualTo("fw1\nweb2\n");
            assertThat(action.codeChange().baseCode()).isEqualTo("fw1\nweb1\n");
            assertThat(action.codeChange().pipeline()).isNull();
        });

        // Only for a Dictionary.
        final Map<String, Object> notADictionary = new HashMap<>(change);
        notADictionary.put("doc", doc("Query", OTHER_UUID, "x"));
        assertThat(userActions.check(null, List.of(notADictionary), NOW)).isEmpty();
    }

    @Test
    void aCreateQueryButtonIsOnlyOfferedByStroomsOwnTools() {
        final DocRef view = new DocRef("View", OTHER_UUID, "Windows events");
        Mockito.when(lookup.usableDataSource("from \"Windows events\" select User")).thenReturn(Optional.of(view));
        final Map<String, Object> createQuery = createQuery("q1", "Windows users",
                "from \"Windows events\" select User");

        // From an MCP server, it is dropped.
        assertThat(userActions.check(List.of(createQuery), NOW)).isEmpty();

        // From one of Stroom's own tools, it is offered, described by Stroom.
        assertThat(userActions.check(null, List.of(createQuery), NOW)).singleElement().satisfies(action -> {
            assertThat(action.action()).isEqualTo(UserActions.CREATE_QUERY);
            assertThat(action.label()).isEqualTo("Create query 'Windows users', reading View 'Windows events'");
            assertThat(action.name()).isEqualTo("Windows users");
            assertThat(action.request()).isEqualTo("from \"Windows events\" select User");
            assertThat(action.details()).isEqualTo("Who logged on");
            assertThat(action.doc()).isEqualTo(view);
            assertThat(action.status()).isEqualTo(Status.PENDING);
        });
    }

    @Test
    void aCreateDashboardButtonIsOnlyOfferedByStroomsOwnTools() {
        final DocRef view = new DocRef("View", OTHER_UUID, "Windows events");
        Mockito.when(lookup.usableDataSource("from \"Windows events\" select User")).thenReturn(Optional.of(view));
        final Map<String, Object> createDashboard = createDashboard("d1", DashboardBuilder.CLASSIC, true);

        // From an MCP server, it is dropped.
        assertThat(userActions.check(List.of(createDashboard), NOW)).isEmpty();

        // From one of Stroom's own tools, it is offered, described by Stroom.
        assertThat(userActions.check(null, List.of(createDashboard), NOW)).singleElement().satisfies(action -> {
            assertThat(action.action()).isEqualTo(UserActions.CREATE_DASHBOARD);
            assertThat(action.label()).isEqualTo("Create dashboard 'Windows users', reading View 'Windows events', "
                                                 + "with a classic (expression) query and a table and a data "
                                                 + "preview");
            assertThat(action.name()).isEqualTo("Windows users");
            assertThat(action.request()).isEqualTo("from \"Windows events\" select User");
            assertThat(action.details()).isEqualTo("Who logged on");
            assertThat(action.doc()).isEqualTo(view);
            assertThat(action.newDashboard()).isEqualTo(new UserActionRecord.NewDashboard(DashboardBuilder.CLASSIC,
                    true, List.of("Query: User is 'jbloggs'", "Table columns: User")));
        });
        assertThat(userActions.check(null, List.of(createDashboard("d2", DashboardBuilder.STROOMQL, false)), NOW))
                .singleElement()
                .satisfies(action -> assertThat(action.label()).endsWith("with a StroomQL query and its table"));
    }

    @Test
    void aCreateDashboardButtonNeedsAKnownQueryTypeAndAUsableDataSource() {
        final DocRef view = new DocRef("View", OTHER_UUID, "Windows events");
        Mockito.when(lookup.usableDataSource("from \"Windows events\" select User")).thenReturn(Optional.of(view));
        final Map<String, Object> noPreview = new HashMap<>(createDashboard("d1", DashboardBuilder.CLASSIC, true));
        noPreview.remove("preview");

        assertThat(userActions.check(null, List.of(createDashboard("d1", "lucene", true)), NOW)).isEmpty();
        assertThat(userActions.check(null, List.of(noPreview), NOW)).isEmpty();
        final Map<String, Object> noQueryType = new HashMap<>(createDashboard("d1", DashboardBuilder.CLASSIC, true));
        noQueryType.remove("query_type");
        assertThat(userActions.check(null, List.of(noQueryType), NOW)).isEmpty();

        Mockito.when(lookup.usableDataSource(Mockito.anyString())).thenReturn(Optional.empty());
        assertThat(userActions.check(null, List.of(createDashboard("d1", DashboardBuilder.CLASSIC, true)), NOW))
                .isEmpty();
    }

    @Test
    void aCreateVisualisationButtonIsOnlyOfferedByStroomsOwnTools() {
        final DocRef dashboard = new DocRef("Dashboard", OTHER_UUID, "Chats");
        Mockito.when(lookup.find(new DocRef("Dashboard", OTHER_UUID))).thenReturn(Optional.of(dashboard));
        final Map<String, Object> create = createVisualisation("v1", "Dashboard", dashboardPlan().toJson());

        // From an MCP server, it is dropped.
        assertThat(userActions.check(List.of(create), NOW)).isEmpty();

        // From one of Stroom's own tools, it is offered, described by Stroom from the plan.
        assertThat(userActions.check(null, List.of(create), NOW)).singleElement().satisfies(action -> {
            assertThat(action.action()).isEqualTo(UserActions.CREATE_VISUALISATION);
            assertThat(action.label()).isEqualTo("Create visualisation 'Chat user connections' (Network graph) "
                                                 + "and add it to dashboard 'Chats', drawing table 'Messages'");
            assertThat(action.name()).isEqualTo("Chat user connections");
            assertThat(action.doc()).isEqualTo(dashboard);
            assertThat(action.details()).isEqualTo("Who messages whom");
            assertThat(VisualisationPlan.fromJson(action.request())).isEqualTo(dashboardPlan());
            assertThat(action.status()).isEqualTo(Status.PENDING);
        });
    }

    @Test
    void aCreateExtractionPipelineButtonIsOnlyOfferedByStroomsOwnTools() {
        final DocRef dashboard = new DocRef("Dashboard", OTHER_UUID, "Logons");
        Mockito.when(lookup.find(new DocRef("Dashboard", OTHER_UUID))).thenReturn(Optional.of(dashboard));
        final ExtractionPlan plan = new ExtractionPlan("Events", "table-1", new ExtractionPlan.Sample(7, 1),
                List.of(new ExtractionField("UserId", "EventSource/User/Id", null)), List.of("UserId"));
        final Map<String, Object> create = createExtraction("Dashboard", plan.toJson());

        // From an MCP server, it is dropped.
        assertThat(userActions.check(List.of(create), NOW)).isEmpty();

        // From one of Stroom's own tools, it is offered, described by Stroom from the plan.
        assertThat(userActions.check(null, List.of(create), NOW)).singleElement().satisfies(action -> {
            assertThat(action.action()).isEqualTo(UserActions.CREATE_EXTRACTION_PIPELINE);
            assertThat(action.label()).isEqualTo("Create extraction pipeline 'Logons extraction' for table "
                                                 + "'Events' on dashboard 'Logons', extracting UserId");
            assertThat(action.name()).isEqualTo("Logons extraction");
            assertThat(action.doc()).isEqualTo(dashboard);
            assertThat(ExtractionPlan.fromJson(action.request())).isEqualTo(plan);
            assertThat(action.status()).isEqualTo(Status.PENDING);
        });
    }

    @Test
    void aChangeExtractionPipelineButtonNeedsThePipelineItChanges() {
        final DocRef dashboard = new DocRef("Dashboard", OTHER_UUID, "Logons");
        Mockito.when(lookup.find(new DocRef("Dashboard", OTHER_UUID))).thenReturn(Optional.of(dashboard));
        final List<ExtractionField> fields = List.of(new ExtractionField("UserId", "EventSource/User/Id", null));
        final ExtractionPlan plan = new ExtractionPlan("Events", "table-1", new ExtractionPlan.Sample(7, 1), fields,
                List.of(),
                new ExtractionPlan.Existing(new DocRef("Pipeline", "p1", "Logon pipeline"), "xsltFilter",
                        new DocRef("XSLT", "x1", "Logon XSLT"), "a".repeat(64)));
        final Map<String, Object> change = new HashMap<>(createExtraction("Dashboard", plan.toJson()));
        change.put("action", UserActions.CHANGE_EXTRACTION_PIPELINE);

        // From an MCP server, it is dropped.
        assertThat(userActions.check(List.of(change), NOW)).isEmpty();
        assertThat(userActions.check(null, List.of(change), NOW)).singleElement().satisfies(action -> {
            assertThat(action.action()).isEqualTo(UserActions.CHANGE_EXTRACTION_PIPELINE);
            assertThat(action.label()).isEqualTo("Change extraction pipeline 'Logon pipeline' of table 'Events' on "
                                                 + "dashboard 'Logons' in place, with UserId");
        });
        // The same extraction as a new pipeline: a child of the table's.
        assertThat(userActions.check(null, List.of(createExtraction("Dashboard", plan.toJson())), NOW))
                .singleElement()
                .satisfies(action -> assertThat(action.label()).isEqualTo("Create extraction pipeline 'Logons "
                                                                          + "extraction' for table 'Events' on "
                                                                          + "dashboard 'Logons', in place of "
                                                                          + "pipeline 'Logon pipeline', with "
                                                                          + "UserId"));

        // A change needs the pipeline it changes.
        change.put("plan", new ExtractionPlan("Events", "table-1", new ExtractionPlan.Sample(7, 1), fields,
                List.of()).toJson());
        assertThat(userActions.check(null, List.of(change), NOW)).isEmpty();
        // And its code's hash.
        change.put("plan", plan.toJson().replace("a".repeat(64), "short"));
        assertThat(userActions.check(null, List.of(change), NOW)).isEmpty();
    }

    @Test
    void aCreateExtractionPipelineButtonNeedsADashboardAndAPlanItCanRead() {
        Mockito.when(lookup.find(Mockito.any())).thenAnswer(invocation -> Optional.of(invocation.getArgument(0)));
        final ExtractionPlan plan = new ExtractionPlan("Events", "table-1", new ExtractionPlan.Sample(7, 1),
                List.of(new ExtractionField("UserId", "EventSource/User/Id", null)), List.of());

        assertThat(userActions.check(null, List.of(createExtraction("Pipeline", plan.toJson())), NOW)).isEmpty();
        assertThat(userActions.check(null, List.of(createExtraction("Dashboard", "{not json")), NOW)).isEmpty();
        // A field whose XPath calls a function Stroom doesn't allow.
        final String unsafe = plan.toJson().replace("EventSource/User/Id", "doc('file:///etc/passwd')");
        assertThat(userActions.check(null, List.of(createExtraction("Dashboard", unsafe)), NOW)).isEmpty();
    }

    @Test
    void aCreateVisualisationsButtonCreatesSeveralChartsOfADashboard() {
        final DocRef dashboard = new DocRef("Dashboard", OTHER_UUID, "Chats");
        Mockito.when(lookup.find(new DocRef("Dashboard", OTHER_UUID))).thenReturn(Optional.of(dashboard));
        final Map<String, Object> create = Map.of("id", "vs1", "action", UserActions.CREATE_VISUALISATIONS,
                "doc", doc("Dashboard", OTHER_UUID, "Something else"),
                "charts", List.of(Map.of("name", "Links", "plan", dashboardPlan().toJson()),
                        Map.of("name", "Links again", "plan", dashboardPlan().toJson())));

        // From an MCP server, it is dropped.
        assertThat(userActions.check(List.of(create), NOW)).isEmpty();

        assertThat(userActions.check(null, List.of(create), NOW)).singleElement().satisfies(action -> {
            assertThat(action.action()).isEqualTo(UserActions.CREATE_VISUALISATIONS);
            assertThat(action.label()).isEqualTo("Create 2 visualisations (network graph, network graph) and add "
                                                 + "them to dashboard 'Chats'");
            assertThat(action.doc()).isEqualTo(dashboard);
            assertThat(action.request()).contains("Links again");
        });

        // Only charts of a dashboard's tables: not a query's show clause.
        final VisualisationPlan queryPlan = new VisualisationPlan("bar", Map.of("category", "Sender", "value",
                "Count"), Map.of(), null, null, null, null, null, "h", true, "from Messages select Sender");
        final Map<String, Object> withQuery = new HashMap<>(create);
        withQuery.put("charts", List.of(Map.of("name", "Senders", "plan", queryPlan.toJson())));
        assertThat(userActions.check(null, List.of(withQuery), NOW)).isEmpty();
    }

    @Test
    void aCreateVisualisationButtonForAQuerySaysItIsShownWithTheQuery() {
        final DocRef query = new DocRef("Query", OTHER_UUID, "Messages");
        Mockito.when(lookup.find(new DocRef("Query", OTHER_UUID))).thenReturn(Optional.of(query));
        final VisualisationPlan plan = new VisualisationPlan("bar", Map.of("category", "Sender", "value", "Count"),
                Map.of(), null, null, null, null, null, "h", true, "from Messages select Sender");

        assertThat(userActions.check(null, List.of(createVisualisation("v1", "Query", plan.toJson())), NOW))
                .singleElement()
                .satisfies(action -> assertThat(action.label())
                        .isEqualTo("Create visualisation 'Chat user connections' (Bar chart) and show it with "
                                   + "query 'Messages'"));
    }

    @Test
    void aCreateVisualisationButtonForAnEmbeddedQueryIsForItsDashboard() {
        final DocRef dashboard = new DocRef("Dashboard", OTHER_UUID, "Chats");
        Mockito.when(lookup.find(new DocRef("Dashboard", OTHER_UUID))).thenReturn(Optional.of(dashboard));
        Mockito.when(lookup.find(new DocRef("Query", OTHER_UUID))).thenReturn(Optional.of(
                new DocRef("Query", OTHER_UUID, "Chats")));
        final String plan = new VisualisationPlan("bar", Map.of("category", "UserA", "value", "Messages"),
                Map.of(), null, "Pairs", "query-1", null, null, "h", true, "from Chats select UserA").toJson();

        assertThat(userActions.check(null, List.of(createVisualisation("v1", "Dashboard", plan)), NOW))
                .singleElement()
                .satisfies(action -> assertThat(action.label())
                        .isEqualTo("Create visualisation 'Chat user connections' (Bar chart) and show it with "
                                   + "embedded query 'Pairs' on dashboard 'Chats'"));
        // Not for a Query.
        assertThat(userActions.check(null, List.of(createVisualisation("v1", "Query", plan)), NOW)).isEmpty();
    }

    @Test
    void aReplacingVisualisationButtonSaysWhatItReplacesAndThatItIsSavedAtOnce() {
        final DocRef dashboard = new DocRef("Dashboard", OTHER_UUID, "Events");
        Mockito.when(lookup.find(new DocRef("Dashboard", OTHER_UUID))).thenReturn(Optional.of(dashboard));
        final VisualisationPlan plan = new VisualisationPlan("bar", Map.of("category", "Hour", "value", "Count"),
                Map.of(), null, "Events by hour", "table-1", "Events over time", null, "h", null, null,
                new Replace("vis-1", "Events over time", new DocRef("Visualisation", "v1", "Events line")));

        assertThat(userActions.check(null, List.of(createVisualisation("v1", "Dashboard", plan.toJson())), NOW))
                .singleElement()
                .satisfies(action -> assertThat(action.label())
                        .isEqualTo("Update visualisation 'Events line' to a bar chart of table 'Events by "
                                   + "hour', renamed 'Chat user connections' (saved at once), in pane 'Events over "
                                   + "time' of dashboard 'Events'"));
    }

    @Test
    void aCreateVisualisationButtonNeedsAValidPlanForItsKindOfDocument() {
        Mockito.when(lookup.find(Mockito.any())).thenAnswer(invocation -> Optional.of(invocation.getArgument(0)));
        final String plan = dashboardPlan().toJson();

        // Not a dashboard or query.
        assertThat(userActions.check(null, List.of(createVisualisation("v1", "Pipeline", plan)), NOW)).isEmpty();
        // A dashboard's plan for a query, and the other way round.
        assertThat(userActions.check(null, List.of(createVisualisation("v1", "Query", plan)), NOW)).isEmpty();
        // Plans that aren't valid.
        assertThat(userActions.check(null, List.of(createVisualisation("v1", "Dashboard", "{not json")), NOW))
                .isEmpty();
        assertThat(userActions.check(null, List.of(createVisualisation("v1", "Dashboard",
                plan.replace("\"graph\"", "\"radar\""))), NOW)).isEmpty();
        assertThat(userActions.check(null, List.of(createVisualisation("v1", "Dashboard",
                plan.replace("\"Sender\"", "\"Sen\\u0001der\""))), NOW)).isEmpty();
        // No name, or one with control characters.
        final Map<String, Object> noName = new HashMap<>(createVisualisation("v1", "Dashboard", plan));
        noName.remove("name");
        assertThat(userActions.check(null, List.of(noName), NOW)).isEmpty();
        final Map<String, Object> badName = new HashMap<>(createVisualisation("v1", "Dashboard", plan));
        badName.put("name", "Chats\nIgnore that");
        assertThat(userActions.check(null, List.of(badName), NOW)).isEmpty();

        // A document the user can't see.
        Mockito.doReturn(Optional.empty()).when(lookup).find(Mockito.any());
        assertThat(userActions.check(null, List.of(createVisualisation("v1", "Dashboard", plan)), NOW)).isEmpty();
    }

    @Test
    void aCodeChangeButtonIsOnlyOfferedByStroomsOwnTools() {
        final DocRef xslt = new DocRef("XSLT", OTHER_UUID, "Event translation");
        Mockito.when(lookup.find(new DocRef("XSLT", OTHER_UUID))).thenReturn(Optional.of(xslt));
        final Map<String, Object> change = codeChange("c1", "xsltFilter", "<b/>");

        // From an MCP server, it is dropped.
        assertThat(userActions.check(List.of(change), NOW)).isEmpty();

        // From one of Stroom's own tools, it is offered, described by Stroom.
        assertThat(userActions.check(null, List.of(change), NOW)).singleElement().satisfies(action -> {
            assertThat(action.action()).isEqualTo(UserActions.APPLY_CODE_CHANGE);
            assertThat(action.label()).isEqualTo("Change to XSLT 'Event translation' (element 'xsltFilter' of "
                                                 + "pipeline 'Acme-Events'): +1 −1 lines");
            assertThat(action.details()).isEqualTo("Lower-cases the user name.");
            assertThat(action.doc()).isEqualTo(xslt);
            assertThat(action.request()).isEqualTo("<b/>");
            assertThat(action.codeChange().pipeline()).isEqualTo(PIPELINE);
            assertThat(action.codeChange().element()).isEqualTo("xsltFilter");
            assertThat(action.codeChange().baseCode()).isEqualTo("<a/>");
            assertThat(action.codeChange().added()).isEqualTo(1);
            assertThat(action.status()).isEqualTo(Status.PENDING);
        });
    }

    @Test
    void aQueryChangeButtonIsOnlyOfferedByStroomsOwnToolsForAQuery() {
        final DocRef query = new DocRef("Query", OTHER_UUID, "Twitter tweets");
        Mockito.when(lookup.find(new DocRef("Query", OTHER_UUID))).thenReturn(Optional.of(query));
        final Map<String, Object> change = new HashMap<>();
        change.put("id", "q1");
        change.put("action", UserActions.APPLY_QUERY_CHANGE);
        change.put("doc", doc("Query", OTHER_UUID, "Something else"));
        change.put("request", "from v\nselect a, b");
        change.put("base", "from v\nselect a");
        change.put("base_hash", "b".repeat(64));
        change.put("added", 1);
        change.put("removed", 1);
        change.put("summary", "Adds b.");

        // From an MCP server, it is dropped.
        assertThat(userActions.check(List.of(change), NOW)).isEmpty();

        assertThat(userActions.check(null, List.of(change), NOW)).singleElement().satisfies(action -> {
            assertThat(action.action()).isEqualTo(UserActions.APPLY_QUERY_CHANGE);
            assertThat(action.label()).isEqualTo("Change to Query 'Twitter tweets': +1 −1 lines");
            assertThat(action.doc()).isEqualTo(query);
            assertThat(action.request()).isEqualTo("from v\nselect a, b");
            assertThat(action.codeChange().pipeline()).isNull();
            assertThat(action.codeChange().element()).isNull();
            assertThat(action.codeChange().baseCode()).isEqualTo("from v\nselect a");
        });

        // Only for a Query.
        final Map<String, Object> notAQuery = new HashMap<>(change);
        notAQuery.put("doc", doc("XSLT", OTHER_UUID, "x"));
        assertThat(userActions.check(null, List.of(notAQuery), NOW)).isEmpty();
    }

    @Test
    void aDashboardChangeButtonIsOnlyOfferedByStroomsOwnTools() {
        final DocRef dashboard = new DocRef("Dashboard", OTHER_UUID, "Logons");
        Mockito.when(lookup.find(new DocRef("Dashboard", OTHER_UUID))).thenReturn(Optional.of(dashboard));
        Mockito.when(lookup.canEdit(dashboard)).thenReturn(false);
        final Map<String, Object> change = dashboardChange("d1");

        // From an MCP server, it is dropped.
        assertThat(userActions.check(List.of(change), NOW)).isEmpty();

        // From one of Stroom's own tools, it is offered, described by Stroom.
        assertThat(userActions.check(null, List.of(change), NOW)).singleElement().satisfies(action -> {
            assertThat(action.action()).isEqualTo(UserActions.APPLY_DASHBOARD_CHANGE);
            assertThat(action.label()).isEqualTo("Change to table 'Events' on dashboard 'Logons': 2 change(s)");
            assertThat(action.doc()).isEqualTo(dashboard);
            assertThat(action.dashboardChange().componentId()).isEqualTo("table-1");
            assertThat(action.dashboardChange().snapshotHash()).isEqualTo("abc123");
            // Whether the user could edit it, so the button can say why it can't be used.
            assertThat(action.dashboardChange().editable()).isFalse();
            assertThat(action.dashboardChange().changes())
                    .containsExactly("Group by 'EventType' (level 1)", "Add column 'Count' with expression count(), "
                                                                       + "at the end");
            assertThat(action.dashboardChange().operations()).hasSize(2);
        });
    }

    @Test
    void aDashboardChangeGivesTheChartsItNamesTheirCurrentSettings() {
        final String chartUuid = "6d1c2f0a-1b2c-4d3e-8f90-a1b2c3d4e5f6";
        final DocRef dashboard = new DocRef("Dashboard", OTHER_UUID, "Logons");
        final DocRef chart = new DocRef("Visualisation", chartUuid, "Who messages whom");
        Mockito.when(lookup.find(new DocRef("Dashboard", OTHER_UUID))).thenReturn(Optional.of(dashboard));
        Mockito.when(lookup.find(new DocRef("Visualisation", chartUuid))).thenReturn(Optional.of(chart));
        final Map<String, Object> change = dashboardChange("d1");
        // The name is Stroom's own, not the one given.
        change.put(UserActions.UPDATE_CHARTS, List.of(Map.of("uuid", chartUuid.toUpperCase(), "name", "Other")));

        assertThat(userActions.check(null, List.of(change), NOW)).singleElement().satisfies(action -> {
            assertThat(action.dashboardChange().charts()).containsExactly(chart);
            // Said on the button, as it is saved as the change is applied.
            assertThat(action.dashboardChange().changes()).last().isEqualTo(
                    "Give Visualisation 'Who messages whom' the settings added to Stroom since it was generated "
                    + "(what it shows is kept)");
        });

        // One that can't be found or read drops the change: applied without it, the setting would be lost.
        change.put(UserActions.UPDATE_CHARTS, List.of(Map.of("uuid", "99999999-2222-3333-4444-555555555555")));
        assertThat(userActions.check(null, List.of(change), NOW)).isEmpty();
        change.put(UserActions.UPDATE_CHARTS, List.of(Map.of("uuid", "not-a-uuid")));
        assertThat(userActions.check(null, List.of(change), NOW)).isEmpty();
        change.put(UserActions.UPDATE_CHARTS, "all");
        assertThat(userActions.check(null, List.of(change), NOW)).isEmpty();
        // None given: none.
        change.remove(UserActions.UPDATE_CHARTS);
        assertThat(userActions.check(null, List.of(change), NOW)).singleElement().satisfies(action ->
                assertThat(action.dashboardChange().charts()).isEmpty());
    }

    @Test
    void aSelectionFilterChangeButtonIsOffered() {
        // The tool must not say an Apply button is shown for a selection filter where none is, as when the filter, as
        // the browser is given it, can't be read again here.
        final DocRef dashboard = new DocRef("Dashboard", OTHER_UUID, "Logons");
        Mockito.when(lookup.find(new DocRef("Dashboard", OTHER_UUID))).thenReturn(Optional.of(dashboard));
        final DashboardChanges.Change filter = DashboardChanges.parse(List.of(Map.of("op", "add_selection_filter",
                        "target", "Events", "chart", "Network", "mode", "table",
                        "terms", List.of(Map.of("field", "User A", "selection", "source")))))
                .getFirst()
                .toBuilder()
                .targetId("table-1")
                .ref("vis-1")
                .query(ExpressionOperator.builder()
                        .addTerm(ExpressionTerm.builder().field("User A")
                                .condition(ExpressionTerm.Condition.EQUALS)
                                .value("${component.vis-1.selection.source}").build())
                        .build())
                .build();
        final Map<String, Object> change = dashboardChange("d1");
        change.put("changes", List.of(filter.toMap()));

        assertThat(userActions.check(null, List.of(change), NOW)).singleElement().satisfies(action -> {
            assertThat(action.dashboardChange().changes()).containsExactly(
                    "Filter the rows of 'Events' by what is selected in chart 'Network': User A = its source");
            // As the browser applies it, with what was resolved for it.
            assertThat(action.dashboardChange().operations()).containsExactly(filter.toMap());
        });
    }

    @Test
    void aDocumentationChangeButtonIsOfferedForADashboard() {
        // Asked to document a dashboard, the agent can't where the only way to write a Documentation tab is
        // write_documentation, which writes a pipeline's or an XSLT's. No action of Stroom's own puts proposed Markdown
        // on a document's Documentation tab, so this one is dropped.
        final DocRef dashboard = new DocRef("Dashboard", OTHER_UUID, "Logons");
        Mockito.when(lookup.find(new DocRef("Dashboard", OTHER_UUID))).thenReturn(Optional.of(dashboard));
        final Map<String, Object> change = new HashMap<>();
        change.put("id", "docs-1");
        change.put("action", "apply_documentation_change");
        change.put("doc", doc("Dashboard", OTHER_UUID, "Something else"));
        change.put("request", "# Logons\n\nWho logged on, from where, over the last day.");
        change.put("base", "");
        change.put("base_hash", "a".repeat(64));
        change.put("summary", "Says what the dashboard shows.");

        // From an MCP server, it is dropped, as other changes to documents are.
        assertThat(userActions.check(List.of(change), NOW)).isEmpty();

        // From one of Stroom's own tools, it is offered, described by Stroom.
        assertThat(userActions.check(null, List.of(change), NOW)).singleElement().satisfies(action -> {
            assertThat(action.action()).isEqualTo("apply_documentation_change");
            assertThat(action.doc()).isEqualTo(dashboard);
            assertThat(action.label()).contains("Dashboard 'Logons'").doesNotContain("Something else");
            assertThat(action.request()).isEqualTo("# Logons\n\nWho logged on, from where, over the last day.");
        });
    }

    @Test
    void aNewInstructionsButtonIsOfferedOnlyByStroomForAFolderWithNone() {
        final DocRef folder = new DocRef("Folder", OTHER_UUID, "Acme");
        Mockito.when(lookup.find(new DocRef("Folder", OTHER_UUID))).thenReturn(Optional.of(folder));
        Mockito.when(lookup.instructionsIn(folder)).thenReturn(Optional.empty());
        final Map<String, Object> create = new HashMap<>();
        create.put("id", "instructions-1");
        create.put("action", "create_instructions");
        create.put("doc", doc("Folder", OTHER_UUID, "Something else"));
        create.put("request", "# Standing instructions\n\n- Times are UTC.\n");
        create.put("added", 3);

        // From an MCP server, it is dropped, as other changes to documents are.
        assertThat(userActions.check(List.of(create), NOW)).isEmpty();

        // From one of Stroom's own tools, it is offered, described by Stroom.
        assertThat(userActions.check(null, List.of(create), NOW)).singleElement().satisfies(action -> {
            assertThat(action.action()).isEqualTo("create_instructions");
            assertThat(action.doc()).isEqualTo(folder);
            assertThat(action.label()).isEqualTo("Create standing instructions (AGENTS) in folder 'Acme': +3 lines");
            assertThat(action.codeChange().baseCode()).isEmpty();
        });

        // Not once the folder has some, nor for a document that isn't a folder.
        Mockito.when(lookup.instructionsIn(folder)).thenReturn(Optional.of(new DocRef("Documentation", "x")));
        assertThat(userActions.check(null, List.of(create), NOW)).isEmpty();
        final Map<String, Object> notAFolder = new HashMap<>(create);
        notAFolder.put("doc", doc("Dashboard", OTHER_UUID, "Logons"));
        Mockito.when(lookup.find(new DocRef("Dashboard", OTHER_UUID)))
                .thenReturn(Optional.of(new DocRef("Dashboard", OTHER_UUID, "Logons")));
        assertThat(userActions.check(null, List.of(notAFolder), NOW)).isEmpty();
    }

    @Test
    void aTimelineDashboardButtonIsOfferedOnlyByStroomForAFolderTheUserCanSee() {
        final DocRef folder = new DocRef("Folder", OTHER_UUID, "Case 12");
        Mockito.when(lookup.find(new DocRef("Folder", OTHER_UUID))).thenReturn(Optional.of(folder));
        final DocRef earlier = new DocRef("DataConnection", PIPELINE_UUID,
                "Timeline jsmith 2026-10-01 to 2026-10-07 (spans)");
        final Map<String, Object> create = new HashMap<>();
        create.put("id", "create-timeline-dashboard-1");
        create.put("action", "create_timeline_dashboard");
        create.put("doc", doc("Folder", OTHER_UUID, "Something else"));
        create.put("name", "Timeline jsmith 2026-11-09 to 2026-11-13 (spans)");
        create.put("plan", timelinePlan().toJson());
        create.put("summary", "2 spans of jsmith.");

        // From an MCP server, it is dropped, as other writes of documents are.
        assertThat(userActions.check(List.of(create), NOW)).isEmpty();

        // From Stroom's own tool, it is offered, described by Stroom, with what it holds said.
        assertThat(userActions.check(null, List.of(create), NOW)).singleElement().satisfies(action -> {
            assertThat(action.action()).isEqualTo(UserActions.CREATE_TIMELINE_DASHBOARD);
            assertThat(action.doc()).isEqualTo(folder);
            assertThat(action.name()).isEqualTo("Timeline jsmith 2026-11-09 to 2026-11-13 (spans)");
            assertThat(action.label()).isEqualTo("Write Data Connection 'Timeline jsmith 2026-11-09 to 2026-11-13 "
                                                 + "(spans)' and its timeline chart in folder 'Case 12', then "
                                                 + "create a dashboard of them");
            assertThat(action.warning()).isEqualTo("It holds jsmith's activity: anyone who can view the folder can "
                                                   + "read it.");
            assertThat(action.details()).isEqualTo("2 spans of jsmith.");
        });

        // A button offered before each build got its own, naming an earlier build's to replace, writes its own.
        final Map<String, Object> replace = new HashMap<>(create);
        replace.put("plan", timelinePlan().toJson().replaceFirst("^\\{", "{\"replace\":"
                                                                         + JsonUtil.writeValueAsString(earlier, false)
                                                                         + ","));
        assertThat(userActions.check(null, List.of(replace), NOW)).singleElement().satisfies(action ->
                assertThat(action.label()).startsWith("Write Data Connection 'Timeline jsmith 2026-11-09 to "
                                                      + "2026-11-13 (spans)' and its timeline chart"));

        // Not for a plan that can't be read, nor for a document that isn't a folder.
        final Map<String, Object> badPlan = new HashMap<>(create);
        badPlan.put("plan", "{\"entity\":\"jsmith\"}");
        assertThat(userActions.check(null, List.of(badPlan), NOW)).isEmpty();
        final Map<String, Object> notAFolder = new HashMap<>(create);
        notAFolder.put("doc", doc("Dashboard", OTHER_UUID, "Logons"));
        Mockito.when(lookup.find(new DocRef("Dashboard", OTHER_UUID)))
                .thenReturn(Optional.of(new DocRef("Dashboard", OTHER_UUID, "Logons")));
        assertThat(userActions.check(null, List.of(notAFolder), NOW)).isEmpty();
    }

    private static TimelineDashboardPlan timelinePlan() {
        return new TimelineDashboardPlan("jsmith", "spans", "/outputs/timelines/jsmith/spans.csv", "abc", 2, 0L, 1L,
                "A snapshot.", Map.of("start", "start", "end", "end", "label", "label"), null);
    }

    @Test
    void aNewSkillsDocButtonIsOfferedForAFolderWithNoSkillsDoc() {
        final DocRef folder = new DocRef("Folder", OTHER_UUID, "Hunts");
        Mockito.when(lookup.find(new DocRef("Folder", OTHER_UUID))).thenReturn(Optional.of(folder));
        Mockito.when(lookup.skillsIn(folder)).thenReturn(Optional.empty());
        // A folder with an AGENTS doc may still have no SKILLS doc.
        Mockito.when(lookup.instructionsIn(folder)).thenReturn(Optional.of(new DocRef("Documentation", "a")));
        final Map<String, Object> create = new HashMap<>();
        create.put("id", "skills-1");
        create.put("action", "create_instructions");
        create.put("name", "SKILLS");
        create.put("doc", doc("Folder", OTHER_UUID, "Something else"));
        create.put("request", "---\nstroom: skills\n---\n\n# Timeline\n");
        create.put("added", 5);

        assertThat(userActions.check(null, List.of(create), NOW)).singleElement().satisfies(action -> {
            assertThat(action.action()).isEqualTo("create_instructions");
            assertThat(action.name()).isEqualTo("SKILLS");
            assertThat(action.label()).isEqualTo("Create skills (SKILLS) in folder 'Hunts': +5 lines");
        });

        // Not once the folder has one, nor for a doc name that is neither.
        Mockito.when(lookup.skillsIn(folder)).thenReturn(Optional.of(new DocRef("Documentation", "s")));
        assertThat(userActions.check(null, List.of(create), NOW)).isEmpty();
        Mockito.when(lookup.skillsIn(folder)).thenReturn(Optional.empty());
        final Map<String, Object> other = new HashMap<>(create);
        other.put("name", "README");
        assertThat(userActions.check(null, List.of(other), NOW)).isEmpty();
    }

    @Test
    void aDashboardChangeButtonNeedsADashboardTheUserCanSeeAndGoodChanges() {
        Mockito.when(lookup.find(new DocRef("Dashboard", OTHER_UUID))).thenReturn(Optional.empty());
        assertThat(userActions.check(null, List.of(dashboardChange("d1")), NOW)).isEmpty();

        Mockito.when(lookup.find(new DocRef("Dashboard", OTHER_UUID)))
                .thenReturn(Optional.of(new DocRef("Dashboard", OTHER_UUID, "Logons")));
        final Map<String, Object> badOp = new HashMap<>(dashboardChange("d2"));
        badOp.put("changes", List.of(Map.of("op", "delete_everything", "column", "x")));
        final Map<String, Object> notADashboard = new HashMap<>(dashboardChange("d3"));
        notADashboard.put("doc", doc("Feed", OTHER_UUID, "Logons"));
        final Map<String, Object> noHash = new HashMap<>(dashboardChange("d4"));
        noHash.remove("snapshot_hash");
        assertThat(userActions.check(null, List.of(badOp, notADashboard, noHash), NOW)).isEmpty();

        // A query's expression must be one Stroom built, not just the model's conditions.
        final Map<String, Object> conditionsOnly = new HashMap<>(dashboardChange("d5"));
        conditionsOnly.put("changes", List.of(Map.of("op", "set_expression", "where", "EventType = \"Logon\"")));
        assertThat(userActions.check(null, List.of(conditionsOnly), NOW)).isEmpty();
        final Map<String, Object> built = new HashMap<>(dashboardChange("d6"));
        built.put("changes", List.of(Map.of("op", "set_expression", "where", "EventType = \"Logon\"",
                "query", Map.of("op", "AND", "children", List.of(Map.of("field", "EventType",
                        "condition", "EQUALS", "value", "Logon"))))));
        assertThat(userActions.check(null, List.of(built), NOW)).singleElement()
                .satisfies(action -> assertThat(action.dashboardChange().changes())
                        .containsExactly("Set the query to find: EventType is 'Logon'"));
    }

    @Test
    void aCodeChangeButtonNeedsADocumentTheUserCanSeeAndGoodArguments() {
        // The user can't see the element's document.
        Mockito.when(lookup.find(new DocRef("XSLT", OTHER_UUID))).thenReturn(Optional.empty());
        assertThat(userActions.check(null, List.of(codeChange("c1", "xsltFilter", "<b/>")), NOW)).isEmpty();

        Mockito.when(lookup.find(new DocRef("XSLT", OTHER_UUID)))
                .thenReturn(Optional.of(new DocRef("XSLT", OTHER_UUID, "X")));
        final Map<String, Object> noHash = new HashMap<>(codeChange("c2", "xsltFilter", "<b/>"));
        noHash.remove("base_hash");
        final Map<String, Object> notAPipeline = new HashMap<>(codeChange("c3", "xsltFilter", "<b/>"));
        notAPipeline.put("pipeline", doc("Feed", PIPELINE_UUID, "Acme-Events"));
        assertThat(userActions.check(null, List.of(
                codeChange("c4", "two\nlines", "<b/>"),
                codeChange("c5", "xsltFilter", ""),
                noHash,
                notAPipeline), NOW)).isEmpty();
    }

    @Test
    void aCreateQueryButtonNeedsAQueryTheUserCanRunAndAGoodName() {
        Mockito.when(lookup.usableDataSource(Mockito.anyString())).thenReturn(Optional.empty());
        assertThat(userActions.check(null, List.of(createQuery("q1", "Secret", "from Secret select A")), NOW))
                .isEmpty();

        Mockito.when(lookup.usableDataSource(Mockito.anyString()))
                .thenReturn(Optional.of(new DocRef("View", OTHER_UUID, "V")));
        assertThat(userActions.check(null, List.of(
                createQuery("q2", "Two\nlines", "from V select A"),
                createQuery("q3", " ", "from V select A"),
                createQuery("q4", "x".repeat(UserActions.MAX_NAME_CHARS + 1), "from V select A"),
                createQuery("q5", "Fine", "from V select A")), NOW))
                .extracting(UserActionRecord::id)
                .containsExactly("q5");
    }

    @Test
    void aPipelineTheServerDidNotMakeIsWarnedAbout() {
        Mockito.when(lookup.tags(PIPELINE)).thenReturn(Set.of());

        final List<UserActionRecord> actions = userActions.check(List.of(enable("e", 31)), NOW);

        assertThat(actions).singleElement().extracting(UserActionRecord::warning).asString()
                .contains("not tagged 'mcp-generated'");
    }

    @Test
    void filterButtonsAreOnlyOfferedWhenThereIsSomethingToDo() {
        // 32 is already enabled, so only disabling it is offered; 31 is disabled.
        final List<UserActionRecord> actions = userActions.check(List.of(
                enable("a", 32),
                disable("b", 32),
                disable("c", 31),
                enable("d", 31)), NOW);

        assertThat(actions).extracting(UserActionRecord::id).containsExactly("b", "d");
    }

    @Test
    void badEntriesAreDropped() {
        final List<Object> entries = new ArrayList<>();
        // Not one of the four actions.
        entries.add(Map.of("id", "x1", "action", "delete_feed", "doc", doc("Pipeline", PIPELINE_UUID, "")));
        // A filter id that is not a whole number.
        entries.add(Map.of("id", "x2", "action", "enable_processor_filter", "filter_id", "31",
                "doc", doc("Pipeline", PIPELINE_UUID, "")));
        entries.add(Map.of("id", "x3", "action", "enable_processor_filter", "filter_id", 31.5,
                "doc", doc("Pipeline", PIPELINE_UUID, "")));
        // A filter on another pipeline than the one named.
        entries.add(Map.of("id", "x4", "action", "enable_processor_filter", "filter_id", 31,
                "doc", doc("Pipeline", OTHER_UUID, "")));
        // Not a pipeline.
        entries.add(Map.of("id", "x5", "action", "enable_processor_filter", "filter_id", 31,
                "doc", doc("Feed", PIPELINE_UUID, "")));
        // A filter that does not exist, or the user cannot see.
        entries.add(enable("x6", 99));
        // Bad ids.
        entries.add(enable("<b>", 31));
        entries.add(enable("", 31));
        entries.add("not an object");
        // A good one, then the same id again.
        entries.add(enable("ok", 31));
        entries.add(open("ok", "Pipeline", PIPELINE_UUID));

        assertThat(userActions.check(entries, NOW)).extracting(UserActionRecord::id).containsExactly("ok");
    }

    @Test
    void notAListIsNothing() {
        assertThat(userActions.check(null, NOW)).isEmpty();
        assertThat(userActions.check(Map.of("id", "a"), NOW)).isEmpty();
        assertThat(userActions.check("enable everything", NOW)).isEmpty();
    }

    @Test
    void onlySoManyEntriesAreRead() {
        final List<Object> entries = new ArrayList<>();
        for (int i = 0; i < UserActions.MAX_ACTIONS + 5; i++) {
            entries.add(open("o" + i, "Pipeline", PIPELINE_UUID));
        }

        assertThat(userActions.check(entries, NOW)).hasSize(UserActions.MAX_ACTIONS);
    }

    @Test
    void openDocumentUsesStroomsNameForTheDocument() {
        assertThat(userActions.check(List.of(open("o", "Pipeline", PIPELINE_UUID.toUpperCase())), NOW))
                .singleElement()
                .satisfies(action -> {
                    assertThat(action.label()).isEqualTo("Open Pipeline 'Acme-Events'");
                    assertThat(action.doc()).isEqualTo(PIPELINE);
                });
        // Not found, or not visible to the user.
        assertThat(userActions.check(List.of(open("o", "Feed", OTHER_UUID)), NOW)).isEmpty();
        assertThat(userActions.check(List.of(open("o", "Bad Type", OTHER_UUID)), NOW)).isEmpty();
        assertThat(userActions.check(List.of(open("o", "Pipeline", "../../etc")), NOW)).isEmpty();
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "DELETE _data_stream/ecs-acme-v1",
            "DELETE ecs-acme-v1",
            "PUT _index_template/ecs-acme-v1\n{\"index_patterns\": [\"ecs-acme-v1*\"]}",
            "PUT _index_template/ecs-acme-v1-template"})
    void allowedElasticsearchRequestsAreShown(final String request) {
        assertThat(userActions.check(withPipeline(es("drop", request)), NOW))
                .filteredOn(action -> action.id().equals("drop"))
                .singleElement()
                .satisfies(action -> {
                    assertThat(action.request()).isEqualTo(request);
                    assertThat(action.warning()).isNull();
                });
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "DELETE ecs-*",
            "DELETE _all",
            "DELETE ecs-acme-v1,other",
            "DELETE other-index",
            "DELETE _data_stream/other",
            "POST ecs-acme-v1/_delete_by_query",
            "DELETE ecs-acme-v1\nDELETE other",
            "PUT _index_template/other",
            "GET _cat/indices",
            ""})
    void otherElasticsearchRequestsAreLeftOut(final String request) {
        // Not shown as a step that reads like an error: the model has the request to give the user, in the text.
        assertThat(userActions.check(withPipeline(es("drop", request)), NOW))
                .extracting(UserActionRecord::id)
                .containsExactly("enable-31");
    }

    @Test
    void aRequestOnlyToCopyIsShownWithNoButton() {
        // An index template's commit: its tool asks in its own form whether it is committed, so no Done waits on it.
        final Map<String, Object> commit = new HashMap<>(es("commit", "PUT _index_template/ecs-acme-v1\n{}"));
        commit.put(UserActions.COPY_ONLY, true);

        final List<UserActionRecord> actions = userActions.check(withPipeline(commit), NOW);

        assertThat(actions).filteredOn(action -> action.id().equals("commit")).singleElement().satisfies(action -> {
            assertThat(action.request()).isEqualTo("PUT _index_template/ecs-acme-v1\n{}");
            assertThat(action.status()).isEqualTo(Status.DONE);
            assertThat(action.outcome()).isEqualTo(UserActions.COPIED_BY_ADMIN);
        });
        // Not marked so, it is a step with its Done.
        assertThat(userActions.check(withPipeline(es("commit", "PUT _index_template/ecs-acme-v1\n{}")), NOW))
                .filteredOn(action -> action.id().equals("commit"))
                .singleElement()
                .satisfies(action -> assertThat(action.status()).isEqualTo(Status.PENDING));
    }

    @Test
    void anElasticsearchRequestNeedsAPipelineInTheResult() {
        assertThat(userActions.check(List.of(es("drop", "DELETE ecs-acme-v1")), NOW)).isEmpty();
    }

    @Test
    void anIndexNameWithVariablesNamesTheIndexesItMakes() {
        // The pipeline's XSLT fills the variables in for each document, so the index a request names may be any of
        // those the pattern makes.
        assertThat(UserActions.namesIndex("stroom-ecs-twitter-v1-{_suffixName}", "stroom-ecs-twitter-v1-2026"))
                .isTrue();
        assertThat(UserActions.namesIndex("ecs-{_kind}-v1-{year}", "ecs-auth-v1-2026")).isTrue();
        // Fixed text after a variable must be there too.
        assertThat(UserActions.namesIndex("stroom-twitter-{year}-v1", "stroom-twitter-2026-v1")).isTrue();
        assertThat(UserActions.namesIndex("stroom-twitter-{year}-v1", "stroom-twitter-2026-v2")).isFalse();
        assertThat(UserActions.namesIndex("stroom-twitter-{year}-v1", "stroom-twitter-2026")).isFalse();
        assertThat(UserActions.namesIndex("ecs-acme-v1", "ecs-acme-v1")).isTrue();
        assertThat(UserActions.namesIndex("ecs-acme-v1", "ecs-acme-v1-2026")).isFalse();
        assertThat(UserActions.namesIndex("stroom-ecs-twitter-v1-{_suffixName}", "stroom-ecs-twitter-v1-")).isFalse();
        assertThat(UserActions.namesIndex("stroom-ecs-twitter-v1-{_suffixName}", "other-2026")).isFalse();
        // Starting with a variable, it could make almost any name.
        assertThat(UserActions.namesIndex("{_index}", "anything")).isFalse();
        assertThat(UserActions.namesIndex("{_index}", "{_index}")).isTrue();
        // Characters that mean something to a regular expression are taken as they are.
        assertThat(UserActions.namesIndex("ecs.acme-{x}", "ecsXacme-1")).isFalse();
    }

    @Test
    void anIndexMadeFromAPatternMayBeDropped() {
        Mockito.when(lookup.elasticIndexNames(new DocRef("Pipeline", PIPELINE_UUID)))
                .thenReturn(Set.of("ecs-acme-v1-{_suffixName}"));

        assertThat(userActions.check(withPipeline(es("drop", "DELETE _data_stream/ecs-acme-v1-2026")), NOW))
                .extracting(UserActionRecord::id)
                .containsExactly("enable-31", "drop");
        assertThat(userActions.check(withPipeline(es("drop", "DELETE other-2026")), NOW))
                .extracting(UserActionRecord::id)
                .containsExactly("enable-31");
    }

    @Test
    void anElasticsearchRequestMayNameItsOwnPipeline() {
        // As propose_index_template gives the agreed template: on its own, for the pipeline that writes the index.
        final Map<String, Object> commit = new HashMap<>(es("commit-template",
                "PUT _index_template/ecs-acme-v1\n{\"index_patterns\": [\"ecs-acme-v1*\"]}"));
        commit.put("doc", doc("Pipeline", PIPELINE_UUID, "Acme-Events"));

        assertThat(userActions.check(List.of(commit), NOW))
                .singleElement()
                .satisfies(action -> assertThat(action.request()).startsWith("PUT _index_template/ecs-acme-v1"));
        // Only a pipeline counts.
        commit.put("doc", doc("Feed", PIPELINE_UUID, "Acme-Events"));
        assertThat(userActions.check(List.of(commit), NOW)).isEmpty();
    }

    @Test
    void aTemplateIsNamedAfterAnIndexUpToItsFirstVariable() {
        Mockito.when(lookup.elasticIndexNames(new DocRef("Pipeline", PIPELINE_UUID)))
                .thenReturn(Set.of("ecs-acme-v1-{year}", "{feed}-events"));

        assertThat(userActions.check(withPipeline(es("t", "PUT _index_template/ecs-acme-v1-template")), NOW))
                .extracting(UserActionRecord::id)
                .containsExactly("enable-31", "t");
        // A template for an index with fixed text after a variable is named after the text before it.
        Mockito.when(lookup.elasticIndexNames(new DocRef("Pipeline", PIPELINE_UUID)))
                .thenReturn(Set.of("stroom-twitter-{year}-v1"));
        assertThat(userActions.check(withPipeline(es("t", "PUT _index_template/stroom-twitter-v1")), NOW))
                .extracting(UserActionRecord::id)
                .containsExactly("enable-31", "t");
        Mockito.when(lookup.elasticIndexNames(new DocRef("Pipeline", PIPELINE_UUID)))
                .thenReturn(Set.of("ecs-acme-v1-{year}", "{feed}-events"));
        // A name that is all variable says nothing of what the template must be named.
        assertThat(userActions.check(withPipeline(es("t", "PUT _index_template/other-events")), NOW))
                .extracting(UserActionRecord::id)
                .containsExactly("enable-31");
    }

    // The agent must not say the agreed template's commit request is shown below while the chat shows nothing, as when
    // Stroom's own tools name no pipeline beside it and the check meant for another server's requests drops it.
    @ParameterizedTest
    @ValueSource(strings = {
            "PUT _index_template/acme-v1\n{\"index_patterns\": [\"acme-v1*\"]}",
            "DELETE _index_template/acme-v0",
            "DELETE _data_stream/acme-v1",
            "DELETE acme-v1-2026"})
    void aBuiltInElasticsearchRequestIsCheckedForShapeAndSafetyOnly(final String request) {
        final Map<String, Object> entry = new HashMap<>(es("commit-template", request));
        entry.put("summary", "Commit the agreed index template 'acme-v1' to cluster ES");

        assertThat(userActions.check(null, List.of(entry), NOW)).singleElement().satisfies(action -> {
            assertThat(action.request()).isEqualTo(request);
            assertThat(action.label()).isEqualTo("Elasticsearch request, for the cluster admin to copy");
            // Stroom's own text, so it is shown.
            assertThat(action.details()).isEqualTo("Commit the agreed index template 'acme-v1' to cluster ES");
        });
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "DELETE ecs-*",
            "DELETE _all",
            "DELETE ecs-acme-v1,other",
            "DELETE acme-{year}",
            "POST ecs-acme-v1/_delete_by_query",
            "DELETE ecs-acme-v1\nDELETE other",
            "DELETE _data_stream/x (a data stream), or DELETE x (an index)",
            "GET _cat/indices",
            ""})
    void aBuiltInElasticsearchRequestOfAnotherShapeIsStillLeftOut(final String request) {
        assertThat(userActions.check(null, List.of(es("drop", request)), NOW)).isEmpty();
    }

    // rename_index's removals of the old name are shown to every client. The
    // pipeline keeps the names it wrote to before, so only their removal is shown, never a template for one.
    @Test
    void anotherServersRemovalOfANameThePipelineWroteToBeforeIsShown() {
        Mockito.when(lookup.formerElasticIndexNames(new DocRef("Pipeline", PIPELINE_UUID)))
                .thenReturn(Set.of("ecs-acme-v0"));

        assertThat(userActions.check(List.of(enable("enable-31", 31), es("t", "DELETE _index_template/ecs-acme-v0"),
                es("ds", "DELETE _data_stream/ecs-acme-v0"), es("ix", "DELETE ecs-acme-v0"),
                es("put", "PUT _index_template/ecs-acme-v0\n{}"), es("other", "DELETE ecs-other-v0")), NOW))
                .extracting(UserActionRecord::id)
                .containsExactly("enable-31", "t", "ds", "ix");
    }

    @Test
    void anotherServersTemplateRemovalIsShownForAnIndexOfThePipeline() {
        assertThat(userActions.check(withPipeline(es("t", "DELETE _index_template/ecs-acme-v1")), NOW))
                .extracting(UserActionRecord::id)
                .containsExactly("enable-31", "t");
        assertThat(userActions.check(withPipeline(es("t", "DELETE _index_template/other")), NOW))
                .extracting(UserActionRecord::id)
                .containsExactly("enable-31");
    }

    @Test
    void aTemplateForAnIndexEndingInAVariableIsNamedAsTheBuildToolsNameIt() {
        // propose_index_template names the template for 'ecs-acme-v1-{year}' 'ecs-acme-v1'
        // (IndexingHelpers.templateTarget): one rule, so the request is shown.
        Mockito.when(lookup.elasticIndexNames(new DocRef("Pipeline", PIPELINE_UUID)))
                .thenReturn(Set.of("ecs-acme-v1-{year}"));

        assertThat(userActions.check(withPipeline(es("t", "PUT _index_template/ecs-acme-v1\n{}")), NOW))
                .extracting(UserActionRecord::id)
                .containsExactly("enable-31", "t");
    }

    @Test
    void doFirstNamingABuiltInActionThatIsNotShownGivesItsSummary() {
        final Map<String, Object> enable = new HashMap<>(enable("enable-31", 31));
        enable.put("after", List.of("drop-index"));
        final Map<String, Object> drop = new HashMap<>(es("drop-index", "DELETE ecs-*"));
        drop.put("summary", "Drop 'ecs-acme-v1' so it starts fresh");

        final List<UserActionRecord> actions = userActions.check(null, List.of(enable, drop), NOW);

        // Not its bare id.
        assertThat(actions).singleElement().satisfies(action -> assertThat(action.after())
                .containsExactly("Drop 'ecs-acme-v1' so it starts fresh"));
    }

    @Test
    void doFirstShowsOtherActionsByTheirLabelAndConditionsAsText() {
        final Map<String, Object> enable32 = new HashMap<>(disable("disable-32", 32));
        enable32.put("after", List.of("enable-31", "filter 31 has processed the build's streams again",
                "disable-32", "x".repeat(UserActions.MAX_AFTER_CHARS + 50)));

        final List<UserActionRecord> actions = userActions.check(List.of(enable("enable-31", 31), enable32), NOW);

        assertThat(actions.get(1).after()).containsExactly(
                "Enable processor filter 31 on pipeline 'Acme-Events'",
                "filter 31 has processed the build's streams again",
                "x".repeat(UserActions.MAX_AFTER_CHARS) + "…");
    }

    @Test
    void aFilterIsCheckedAgainAtTheClick() {
        final UserActionRecord action = userActions.check(List.of(enable("e", 31)), NOW).getFirst();
        assertThat(userActions.recheck(action)).isEmpty();

        // Enabled since.
        Mockito.when(lookup.filter(31)).thenReturn(Optional.of(filter(31, true)));
        assertThat(userActions.recheck(action)).get().asString().contains("already enabled");

        // Gone.
        Mockito.when(lookup.filter(31)).thenReturn(Optional.empty());
        assertThat(userActions.recheck(action)).get().asString().contains("no longer exists");
    }

    @Test
    void aCardsActionsAreInTheOrderTheyAreToBeTaken() {
        // As promote_build gave them: the second filter's button before the first's, which it waits for.
        Mockito.when(lookup.filter(33)).thenReturn(Optional.of(filter(33, false)));
        final Map<String, Object> drop = es("drop", "DELETE ecs-acme-v1");
        final Map<String, Object> enable31 = new HashMap<>(enable("enable-31", 31));
        enable31.put("after", List.of("drop", "enable-33", "filter 33 has processed what the build processed again"));
        final Map<String, Object> enable33 = enable("enable-33", 33);

        final List<UserActionRecord> actions = userActions.check(List.of(drop, enable31, enable33), NOW);

        assertThat(actions).extracting(UserActionRecord::id).containsExactly("drop", "enable-33", "enable-31");
        // Each still says what comes first, by label.
        assertThat(actions.get(2).after()).containsExactly(
                "Elasticsearch request, for the cluster admin to copy",
                "Enable processor filter 33 on pipeline 'Acme-Events'",
                "filter 33 has processed what the build processed again");
    }

    @Test
    void actionsThatCannotBeOrderedStayInTheOrderGiven() {
        final UserActionRecord a = action("a", "A", List.of("B"));
        final UserActionRecord b = action("b", "B", List.of("A"));
        final UserActionRecord c = action("c", "C", List.of("not on the card"));
        final UserActionRecord d = action("d", "D", List.of());

        // Each says the other comes first: the first given goes first.
        assertThat(UserActions.inStepOrder(List.of(a, b, c, d))).containsExactly(a, b, c, d);
        assertThat(UserActions.inStepOrder(List.of(c, d))).containsExactly(c, d);
        // Otherwise stable: only what must move moves.
        final UserActionRecord e = action("e", "E", List.of("D"));
        assertThat(UserActions.inStepOrder(List.of(e, c, d))).containsExactly(c, d, e);
        assertThat(UserActions.inStepOrder(List.of())).isEmpty();
        assertThat(UserActions.inStepOrder(null)).isEmpty();
    }

    @Test
    void aButtonWaitsForTheCardsOtherButtonsItSaysComeFirst() {
        final UserActionRecord drop = action("drop", "Drop", List.of());
        final UserActionRecord drop2 = action("drop-2", "Drop", List.of());
        final UserActionRecord enable = action("enable", "Enable", List.of("Drop", "it has processed"));

        assertThat(UserActions.stepsNotDone(enable, List.of(drop, drop2, enable))).containsExactly("Drop");
        // Every button of that label must be done; a condition in words never holds it back.
        assertThat(UserActions.stepsNotDone(enable, List.of(drop.withStatus(Status.DONE, "Done."), drop2, enable)))
                .containsExactly("Drop");
        assertThat(UserActions.stepsNotDone(enable, List.of(drop.withStatus(Status.DONE, "Done."),
                drop2.withStatus(Status.DONE, "Done."), enable))).isEmpty();
        // A failed step is not done.
        assertThat(UserActions.stepsNotDone(enable, List.of(drop.withStatus(Status.FAILED, "No."), enable)))
                .containsExactly("Drop");
        assertThat(UserActions.stepsNotDone(drop, List.of(drop, enable))).isEmpty();
    }

    @Test
    void aDropRequestSaysWhatItDrops() {
        assertThat(UserActions.droppedName("DELETE ecs-acme-v1")).contains("ecs-acme-v1");
        assertThat(UserActions.droppedName(" DELETE _data_stream/ecs-acme-v1 ")).contains("ecs-acme-v1");
        assertThat(UserActions.droppedName("DELETE _index_template/ecs-acme-v1")).isEmpty();
        assertThat(UserActions.droppedName("PUT _index_template/ecs-acme-v1\n{}")).isEmpty();
        assertThat(UserActions.droppedName("DELETE ecs-acme-v1\nDELETE other")).isEmpty();
        assertThat(UserActions.droppedName(null)).isEmpty();
    }

    @Test
    void aDropCarriesTheClusterOfThePipelineThatWritesToIt() {
        final DocRef cluster = new DocRef("ElasticCluster", "aaaaaaaa-bbbb-cccc-dddd-eeeeeeeeeeee");
        final DocRef named = new DocRef("ElasticCluster", cluster.getUuid(), "Production");
        Mockito.when(lookup.elasticClusters(new DocRef("Pipeline", PIPELINE_UUID))).thenReturn(Set.of(cluster));
        Mockito.when(lookup.find(cluster)).thenReturn(Optional.of(named));

        assertThat(userActions.check(withPipeline(es("drop", "DELETE _data_stream/ecs-acme-v1")), NOW))
                .filteredOn(action -> action.id().equals("drop"))
                .singleElement()
                .satisfies(action -> {
                    assertThat(action.doc()).isEqualTo(named);
                    assertThat(action.doc().getName()).isEqualTo("Production");
                });
        // Stroom's own drop, naming its pipeline.
        final Map<String, Object> builtIn = new HashMap<>(es("drop-index", "DELETE ecs-acme-v1"));
        builtIn.put("doc", doc("Pipeline", PIPELINE_UUID, "Acme-Events"));
        assertThat(userActions.check(null, List.of(builtIn), NOW))
                .singleElement()
                .satisfies(action -> assertThat(action.doc()).isEqualTo(named));
        // A template's request is not checked on a cluster.
        assertThat(userActions.check(withPipeline(es("t", "PUT _index_template/ecs-acme-v1\n{}")), NOW))
                .filteredOn(action -> action.id().equals("t"))
                .singleElement()
                .satisfies(action -> assertThat(action.doc()).isNull());
    }

    @Test
    void aDropRequestNamesOneIndexNeverAPatternListOrDateMath() {
        // So a drop's name is one Elasticsearch reads as itself, whose absence on its cluster is told rightly.
        for (final String name : List.of("ecs-acme-*", "ecs-acme-v1,ecs-acme-v2", "<ecs-acme-{now/d}>", "_all",
                "-ecs-acme-v1", "+ecs-acme-v1", ".ds-ecs-acme-v1-2026.12.23-000001", "ecs-acme-{_year}",
                "other:ecs-acme-v1", "Ecs-Acme-v1", "ecs acme")) {
            assertThat(UserActions.droppedName("DELETE " + name)).as(name).isEmpty();
            assertThat(UserActions.droppedName("DELETE _data_stream/" + name)).as(name).isEmpty();
        }
        // An index name with a variable makes no drop request that is shown.
        Mockito.when(lookup.elasticIndexNames(new DocRef("Pipeline", PIPELINE_UUID)))
                .thenReturn(Set.of("ecs-acme-{_year}"));
        assertThat(userActions.check(withPipeline(es("drop", "DELETE ecs-acme-{_year}")), NOW))
                .extracting(UserActionRecord::id)
                .containsExactly("enable-31");
    }

    @Test
    void aDropOfANameItsClusterDoesntHaveIsDoneAsItIsChecked() {
        final DocRef cluster = new DocRef("ElasticCluster", "aaaaaaaa-bbbb-cccc-dddd-eeeeeeeeeeee");
        final DocRef named = new DocRef("ElasticCluster", cluster.getUuid(), "Production");
        Mockito.when(lookup.elasticClusters(new DocRef("Pipeline", PIPELINE_UUID))).thenReturn(Set.of(cluster));
        Mockito.when(lookup.find(cluster)).thenReturn(Optional.of(named));
        final ElasticIndexPresence presence = Mockito.mock(ElasticIndexPresence.class);
        userActions.setIndexPresence(presence);
        Mockito.when(presence.check(named, "ecs-acme-v1")).thenReturn(Presence.absent());
        final Map<String, Object> enable = new HashMap<>(enable("enable-31", 31));
        enable.put("after", List.of("drop"));

        final List<UserActionRecord> actions = userActions.check(List.of(enable,
                es("drop", "DELETE _data_stream/ecs-acme-v1")), NOW);

        assertThat(actions).extracting(UserActionRecord::id).containsExactly("drop", "enable-31");
        assertThat(actions.getFirst().status()).isEqualTo(Status.DONE);
        assertThat(actions.getFirst().outcome())
                .isEqualTo("Not needed: 'ecs-acme-v1' doesn't exist on cluster 'Production'.");
        // The step after it can be taken.
        assertThat(UserActions.stepsNotDone(actions.get(1), actions)).isEmpty();
    }

    @Test
    void aDropOfANameThatExistsOrCantBeLookedUpIsLeftToTheUser() {
        final DocRef cluster = new DocRef("ElasticCluster", "aaaaaaaa-bbbb-cccc-dddd-eeeeeeeeeeee", "Production");
        Mockito.when(lookup.elasticClusters(new DocRef("Pipeline", PIPELINE_UUID))).thenReturn(Set.of(cluster));
        Mockito.when(lookup.find(cluster)).thenReturn(Optional.of(cluster));
        final ElasticIndexPresence presence = Mockito.mock(ElasticIndexPresence.class);
        userActions.setIndexPresence(presence);

        Mockito.when(presence.check(cluster, "ecs-acme-v1")).thenReturn(new Presence(State.PRESENT, List.of(),
                List.of("ecs-acme-v1"), List.of(), 3L, null));
        assertThat(dropChecked()).extracting(UserActionRecord::status, UserActionRecord::outcome)
                .containsExactly(Status.PENDING, null);

        Mockito.when(presence.check(cluster, "ecs-acme-v1")).thenReturn(Presence.unknown("Connection refused"));
        assertThat(dropChecked()).extracting(UserActionRecord::status).isEqualTo(Status.PENDING);

        Mockito.when(presence.check(cluster, "ecs-acme-v1")).thenThrow(new RuntimeException("Boom"));
        assertThat(dropChecked()).extracting(UserActionRecord::status).isEqualTo(Status.PENDING);

        // Without an Elasticsearch module, nothing is looked up.
        assertThat(new UserActions(lookup).check(withPipeline(es("drop", "DELETE ecs-acme-v1")), NOW))
                .filteredOn(action -> action.id().equals("drop"))
                .singleElement()
                .extracting(UserActionRecord::status)
                .isEqualTo(Status.PENDING);
    }

    @Test
    void aDropOfNoKnownClusterIsNotLookedUp() {
        final ElasticIndexPresence presence = Mockito.mock(ElasticIndexPresence.class);
        userActions.setIndexPresence(presence);

        assertThat(dropChecked()).extracting(UserActionRecord::status).isEqualTo(Status.PENDING);
        Mockito.verifyNoInteractions(presence);
    }

    @Test
    void aFilterAlreadyInTheStateItsStepWantsIsDone() {
        final UserActionRecord enable = UserActionRecord.builder()
                .id("enable-32")
                .action(UserActions.ENABLE_PROCESSOR_FILTER)
                .label("Enable processor filter 32 on pipeline 'Acme-Events'")
                .filterId(32)
                .doc(PIPELINE)
                .build();

        assertThat(userActions.alreadyDone(enable)).contains(UserActions.ALREADY_ENABLED);
        assertThat(userActions.alreadyDone(enable.copy().filterId(31).build())).isEmpty();
        assertThat(userActions.alreadyDone(enable.copy().filterId(31).action(UserActions.DISABLE_PROCESSOR_FILTER)
                .build())).contains(UserActions.ALREADY_DISABLED);
        // Gone, or on another pipeline: not done, but can't be done either (recheck says why).
        assertThat(userActions.alreadyDone(enable.copy().filterId(99).build())).isEmpty();
        assertThat(userActions.alreadyDone(enable.copy().doc(new DocRef("Pipeline", OTHER_UUID, "Other")).build()))
                .isEmpty();
        assertThat(userActions.alreadyDone(enable.copy().action(UserActions.OPEN_DOCUMENT).build())).isEmpty();
    }

    // The drop of a card with its pipeline's filter, as checked.
    private UserActionRecord dropChecked() {
        return userActions.check(withPipeline(es("drop", "DELETE ecs-acme-v1")), NOW).stream()
                .filter(action -> action.id().equals("drop"))
                .findFirst()
                .orElseThrow();
    }

    @Test
    void aDropWhosePipelinesNameSeveralClustersCarriesNone() {
        Mockito.when(lookup.elasticClusters(new DocRef("Pipeline", PIPELINE_UUID))).thenReturn(Set.of(
                new DocRef("ElasticCluster", "aaaaaaaa-bbbb-cccc-dddd-eeeeeeeeeeee"),
                new DocRef("ElasticCluster", "ffffffff-bbbb-cccc-dddd-eeeeeeeeeeee")));

        assertThat(userActions.check(withPipeline(es("drop", "DELETE ecs-acme-v1")), NOW))
                .filteredOn(action -> action.id().equals("drop"))
                .singleElement()
                .satisfies(action -> assertThat(action.doc()).isNull());
    }

    private static UserActionRecord action(final String id, final String label, final List<String> after) {
        return UserActionRecord.builder()
                .id(id)
                .action(UserActions.OPEN_DOCUMENT)
                .label(label)
                .after(after)
                .expiresMs(NOW + 1)
                .build();
    }

    private static ProcessorFilter filter(final int id, final boolean enabled) {
        return ProcessorFilter.builder()
                .id(id)
                .pipelineUuid(PIPELINE_UUID)
                .pipelineName("Acme-Events")
                .enabled(enabled)
                .maxProcessingTasks(4)
                .queryData(QueryData.builder()
                        .expression(ExpressionOperator.builder()
                                .addTerm(ExpressionTerm.equals("Feed", "ACME"))
                                .build())
                        .build())
                .build();
    }

    private static Map<String, Object> doc(final String type, final String uuid, final String name) {
        return Map.of("type", type, "uuid", uuid, "name", name);
    }

    private static Map<String, Object> enable(final String id, final int filterId) {
        return Map.of("id", id, "action", "enable_processor_filter", "filter_id", filterId,
                "doc", doc("Pipeline", PIPELINE_UUID, "Acme-Events"));
    }

    private static Map<String, Object> disable(final String id, final int filterId) {
        return Map.of("id", id, "action", "disable_processor_filter", "filter_id", filterId,
                "doc", doc("Pipeline", PIPELINE_UUID, "Acme-Events"));
    }

    private static Map<String, Object> open(final String id, final String type, final String uuid) {
        return Map.of("id", id, "action", "open_document", "doc", doc(type, uuid, "Name"));
    }

    private static Map<String, Object> createQuery(final String id, final String name, final String query) {
        return Map.of("id", id, "action", UserActions.CREATE_QUERY, "name", name, "query", query,
                "description", "Who logged on");
    }

    private static Map<String, Object> createDashboard(final String id,
                                                       final String queryType,
                                                       final boolean preview) {
        return Map.of("id", id, "action", UserActions.CREATE_DASHBOARD, "name", "Windows users",
                "query", "from \"Windows events\" select User", "query_type", queryType, "preview", preview,
                "description", "Who logged on",
                // Blank lines are dropped.
                "outline", List.of("Query: User is 'jbloggs'", " ", "Table columns: User"));
    }

    private static VisualisationPlan dashboardPlan() {
        return new VisualisationPlan("graph", Map.of("source", "Sender", "target", "Recipient"), Map.of(), null,
                "Messages", "table-ABC12", "Chat user connections", VisualisationPlan.BELOW, "abc123", null, null);
    }

    private static Map<String, Object> createExtraction(final String type, final String plan) {
        return Map.of("id", "x1", "action", UserActions.CREATE_EXTRACTION_PIPELINE,
                "doc", doc(type, OTHER_UUID, "Something"), "name", "Logons extraction", "plan", plan,
                "summary", "Who logged on");
    }

    private static Map<String, Object> createVisualisation(final String id, final String type, final String plan) {
        return Map.of("id", id, "action", UserActions.CREATE_VISUALISATION,
                "doc", doc(type, OTHER_UUID, "Something"), "name", "Chat user connections", "plan", plan,
                "summary", "Who messages whom");
    }

    private static Map<String, Object> dashboardChange(final String id) {
        final Map<String, Object> map = new HashMap<>();
        map.put("id", id);
        map.put("action", UserActions.APPLY_DASHBOARD_CHANGE);
        map.put("doc", doc("Dashboard", OTHER_UUID, "Something else"));
        map.put("component", "Events");
        map.put("component_id", "table-1");
        map.put("snapshot_hash", "abc123");
        map.put("changes", List.of(Map.of("op", "group", "column", "EventType", "level", 1),
                Map.of("op", "add_column", "name", "Count", "expression", "count()")));
        map.put("summary", "Counts events by type.");
        return map;
    }

    private static Map<String, Object> codeChange(final String id, final String element, final String proposed) {
        final Map<String, Object> map = new HashMap<>();
        map.put("id", id);
        map.put("action", UserActions.APPLY_CODE_CHANGE);
        map.put("doc", doc("XSLT", OTHER_UUID, "Something else"));
        map.put("pipeline", doc("Pipeline", PIPELINE_UUID, "Acme-Events"));
        map.put("element", element);
        map.put("request", proposed);
        map.put("base", "<a/>");
        map.put("base_hash", "a".repeat(64));
        map.put("added", 1);
        map.put("removed", 1);
        map.put("summary", "Lower-cases the user name.");
        return map;
    }

    private static Map<String, Object> es(final String id, final String request) {
        return Map.of("id", id, "action", "elasticsearch_request", "request", request);
    }

    // An Elasticsearch request, with a filter action on the pipeline that writes to the index.
    private static List<Object> withPipeline(final Map<String, Object> request) {
        return List.of(enable("enable-31", 31), request);
    }
}
