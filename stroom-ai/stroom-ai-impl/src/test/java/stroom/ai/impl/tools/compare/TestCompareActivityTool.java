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

package stroom.ai.impl.tools.compare;

import stroom.ai.api.ElasticIndexResolver;
import stroom.ai.api.ElasticKeyStreams.Transform;
import stroom.ai.impl.AiAuditLog;
import stroom.ai.impl.AiWorkspaceConfig;
import stroom.ai.impl.FakeTabWorkspace;
import stroom.ai.impl.ReleaseInlineMocks;
import stroom.ai.impl.tools.FormAnswers;
import stroom.ai.impl.tools.ModelSideCalls;
import stroom.ai.impl.tools.SessionLimits;
import stroom.ai.impl.tools.ToolCall;
import stroom.ai.impl.tools.ToolCallContext;
import stroom.ai.impl.tools.ToolCaller;
import stroom.ai.impl.tools.ToolCalls;
import stroom.ai.impl.tools.ToolName;
import stroom.ai.impl.tools.ToolResult;
import stroom.ai.impl.tools.ToolSession;
import stroom.ai.impl.tools.UserQuestions;
import stroom.ai.impl.tools.instructions.AccountRules;
import stroom.ai.impl.tools.instructions.AgentInstructions;
import stroom.ai.impl.tools.instructions.InstructionRules;
import stroom.ai.impl.tools.instructions.InstructionRules.FieldRule;
import stroom.ai.impl.tools.query.AttachedFixture;
import stroom.ai.impl.tools.query.DataSourceAccess;
import stroom.ai.impl.tools.query.DataSourceDocumentation;
import stroom.ai.impl.tools.query.IndexDataCheck;
import stroom.ai.impl.tools.query.IndexDataChecks;
import stroom.ai.impl.tools.streams.StreamProvenance;
import stroom.ai.impl.tools.time.ToolTimeZone;
import stroom.ai.impl.tools.timeline.PersonScope;
import stroom.ai.impl.tools.timeline.TimelineEventXml;
import stroom.ai.impl.tools.timeline.TimelineFields;
import stroom.ai.impl.workspace.SessionWorkspace;
import stroom.docref.DocRef;
import stroom.index.shared.LuceneIndexDoc;
import stroom.query.api.ExpressionOperator;
import stroom.query.api.ExpressionTerm;
import stroom.query.api.ExpressionTerm.Condition;
import stroom.query.api.datasource.FindFieldCriteria;
import stroom.query.api.datasource.QueryField;
import stroom.query.impl.QueryService;
import stroom.search.elastic.shared.ElasticIndexDoc;
import stroom.util.json.JsonUtil;
import stroom.util.shared.ResultPage;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.io.TempDir;
import org.mockito.Mockito;

import java.nio.file.Path;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.stream.IntStream;

import static org.assertj.core.api.Assertions.assertThat;

@ExtendWith(ReleaseInlineMocks.class)
class TestCompareActivityTool {

    private static final int CHAT = 7;
    private static final ZoneId ZONE = ZoneId.of("Australia/Sydney");
    private static final LocalDate FROM = LocalDate.of(2026, 1, 5);
    private static final LocalDate WINDOW_FROM = LocalDate.of(2026, 5, 4);
    private static final LocalDate WINDOW_TO = LocalDate.of(2026, 6, 1);
    private static final LocalDate STEP = LocalDate.of(2026, 5, 11);
    private static final String FOLDER = "/outputs/compare/p1/";

    @TempDir
    Path tempDir;

    private final DataSourceAccess dataSourceAccess = Mockito.mock(DataSourceAccess.class);
    private final QueryService queryService = Mockito.mock(QueryService.class);
    private final AiAuditLog auditLog = Mockito.mock(AiAuditLog.class);
    private final AgentInstructions agentInstructions = Mockito.mock(AgentInstructions.class);
    private final TimelineEventXml eventXml = Mockito.mock(TimelineEventXml.class);
    private final List<QueryField> fields = new ArrayList<>(List.of(QueryField.createDate("@timestamp"),
            QueryField.createKeyword("user.id"), QueryField.createKeyword("user.name"),
            QueryField.createKeyword("host.name"), QueryField.createKeyword("destination.domain"),
            QueryField.createKeyword("url.category"),
            QueryField.createId("StreamId"), QueryField.createId("EventId")));
    private FakeTabWorkspace files;
    private CompareFixtures fixtures;
    private final StreamProvenance streamProvenance = Mockito.mock(StreamProvenance.class);
    private final Map<DocRef, String> emptyIndexes = new LinkedHashMap<>();
    private final Map<DocRef, String> uncheckedIndexes = new LinkedHashMap<>();
    private CompareActivityTool tool;

    @BeforeEach
    void setUp() {
        files = new FakeTabWorkspace(tempDir);
        fixtures = new CompareFixtures(ZONE);
        final DocRef proxy = CompareFixtures.PROXY;
        Mockito.when(dataSourceAccess.listUsable()).thenReturn(List.of(proxy));
        Mockito.when(dataSourceAccess.find(Mockito.anyString())).thenAnswer(invocation ->
                proxy.getName().equals(invocation.getArgument(0)) || proxy.getUuid().equals(invocation.getArgument(0))
                        ? List.of(proxy)
                        : List.of());
        Mockito.when(dataSourceAccess.timeField(proxy)).thenReturn(Optional.of(QueryField.createDate("@timestamp")));
        Mockito.when(queryService.findFields(Mockito.any(FindFieldCriteria.class))).thenAnswer(invocation ->
                new ResultPage<>(fields));
        Mockito.when(agentInstructions.fieldsRuled(Mockito.any(), Mockito.any())).thenReturn(Map.of(
                InstructionRules.PERSON_FIELD, new FieldRule(List.of("user.id"), "/Security"),
                InstructionRules.USER_FIELD, new FieldRule(List.of("user.name"), "/Security"),
                InstructionRules.HOST_FIELD, new FieldRule(List.of("host.name"), "/Security")));
        Mockito.when(eventXml.read(Mockito.any(), Mockito.any(), Mockito.anyInt(), Mockito.any(), Mockito.any(),
                Mockito.anyString())).thenReturn(new TimelineEventXml.Read(Map.of(), 0, 0, 0, true));
        tool = new CompareActivityTool(files.workspace(), dataSourceAccess, () -> queryService,
                fixtures.aggregates(), new TimelineFields(agentInstructions, dataSourceAccess, Optional.empty(),
                    () -> Mockito.mock(DataSourceDocumentation.class)),
                new PeerGroups(eventXml), auditLog, streamProvenance, IndexDataChecks.holding(emptyIndexes,
                uncheckedIndexes, null));

        for (int i = 0; i < 10; i++) {
            fixtures.workdays("other" + i, FROM, WINDOW_TO, 9, 17, date -> 5, date -> Map.of("host.name", "h"));
        }
        for (LocalDate date = FROM; date.isBefore(WINDOW_TO); date = date.plusDays(1)) {
            fixtures.hours("svc", date, 0, 24, 1, Map.of());
        }
        fixtures.workdays("p1", FROM, WINDOW_TO, 9, 17, date -> date.isBefore(STEP)
                ? 5
                : 20, date -> Map.of("host.name", "ws-1"));
    }

    @Test
    void comparesOverMcp() {
        final Map<String, Object> json = json(mcp(), arguments());

        assertThat(json.get("note")).isEqualTo(CompareResult.INDICATORS);
        assertThat(sources(json).getFirst()).containsEntry("index", "Proxy")
                .containsEntry("breadth_fields", List.of("host.name"));
        assertThat(String.valueOf(sources(json).getFirst().get("by")))
                .isEqualTo("by person id (user.id from the AGENTS doc's ## Fields (/Security))");
        final List<Map<String, Object>> findings = list(json, "findings");
        assertThat(findings).isNotEmpty().hasSizeLessThanOrEqualTo(CompareActivityTool.MAX_FINDINGS);
        assertThat(findings).anySatisfy(finding -> {
            assertThat(finding).containsEntry("kind", "change").containsEntry("feature", "events");
            assertThat(finding.get("alternative")).isNotNull();
        });
        assertThat(String.valueOf(json.get("months"))).contains("2026-05 Proxy (window)");
        assertThat(json.get("files")).isEqualTo(List.of(FOLDER + "daily-profile.csv", FOLDER + "monthly-totals.csv",
                FOLDER + "baseline-departures.csv", FOLDER + "feature-values.csv"));
        assertThat(files.content(FOLDER + "daily-profile.csv").orElseThrow().lines().findFirst().orElseThrow())
                .isEqualTo("date,source,status,events,active_hours,first_activity,last_activity,"
                           + "distinct:host.name,new:host.name");
        assertThat(files.content(FOLDER + "daily-profile.csv").orElseThrow())
                .contains("2026-05-12,Proxy,scored,160,8,09:05,16:52,1,0");
        Mockito.verify(auditLog).searched(Mockito.any(), Mockito.eq(CompareFixtures.PROXY), Mockito.contains(
                "more aggregates"), Mockito.anyLong(), Mockito.contains("by the compare_activity tool"));
    }

    @Test
    void anAgentsDocsExcludedPatternKeepsItsOwnDaysAndItsBurstIsAFindingOfItsOwn() {
        fields.add(QueryField.createKeyword("event.code"));
        fields.add(QueryField.createKeyword("url.full"));
        Mockito.when(agentInstructions.fieldsRuled(Mockito.any(), Mockito.any())).thenReturn(Map.of(
                InstructionRules.PERSON_FIELD, new FieldRule(List.of("user.id"), "/Security"),
                InstructionRules.USER_FIELD, new FieldRule(List.of("user.name"), "/Security"),
                InstructionRules.HOST_FIELD, new FieldRule(List.of("host.name"), "/Security"),
                InstructionRules.EVENT_TYPE_FIELD, new FieldRule(List.of("event.code"), "/Security"),
                InstructionRules.OBJECT_FIELD, new FieldRule(List.of("url.full"), "/Security")));
        Mockito.when(agentInstructions.exclusionsRuled(Mockito.any(), Mockito.eq(CompareFixtures.PROXY)))
                .thenReturn(List.of(new InstructionRules.ExclusionRule("beacon", "https://telemetry.example.net/*",
                        "/Security")));
        // The person's beacon, which their timelines leave out: two an hour until the step, then twenty.
        fixtures.workdays("p1", FROM, WINDOW_TO, 9, 17, date -> date.isBefore(STEP)
                ? 2
                : 20, date -> Map.of("event.code", "Beacon", "url.full", "https://telemetry.example.net/ping"));

        final Map<String, Object> json = json(mcp(), arguments());

        final String feature = ExcludedPatterns.EVENTS + "beacon: https://telemetry.example.net/*";
        assertThat(list(json, "findings")).anySatisfy(finding -> assertThat(finding)
                .containsEntry("feature", feature));
        assertThat(files.content(FOLDER + "daily-profile.csv").orElseThrow().lines().findFirst().orElseThrow())
                .contains(feature, ExcludedPatterns.OBJECTS + "beacon: https://telemetry.example.net/*");
        // The pattern's aggregate audited as the others are.
        Mockito.verify(auditLog, Mockito.times(2)).searched(Mockito.any(), Mockito.eq(CompareFixtures.PROXY),
                Mockito.anyString(), Mockito.anyLong(), Mockito.contains("by the compare_activity tool"));
    }

    @Test
    void theDefaultIndexesHoldingNoDocumentsInThePeriodAreLeftOutWithWhy() {
        final DocRef emptyElastic = new DocRef(ElasticIndexDoc.TYPE, "empty-uuid", "Empty");
        final DocRef emptyLucene = new DocRef(LuceneIndexDoc.TYPE, "lucene-uuid", "Old events");
        Mockito.when(dataSourceAccess.listUsable()).thenReturn(List.of(emptyElastic, emptyLucene,
                CompareFixtures.PROXY));
        emptyIndexes.put(emptyElastic, IndexDataCheck.NO_DOCUMENTS_IN_PERIOD);
        emptyIndexes.put(emptyLucene, IndexDataCheck.NO_SHARDS);

        final Map<String, Object> json = json(mcp(), arguments());

        // Left out before their fields are read, each saying why; the one holding documents compared.
        assertThat(sources(json)).extracting(source -> source.get("index"))
                .containsExactly("Empty", "Old events", "Proxy");
        assertThat(sources(json).get(0)).containsEntry("left_out", IndexDataCheck.NO_DOCUMENTS_IN_PERIOD);
        assertThat(sources(json).get(1)).containsEntry("left_out", IndexDataCheck.NO_SHARDS);
        assertThat(sources(json).get(2)).doesNotContainKey("left_out");
        Mockito.verify(queryService, Mockito.never()).findFields(Mockito.argThat(criteria ->
                emptyElastic.equals(criteria.getDataSourceRef()) || emptyLucene.equals(criteria.getDataSourceRef())));
    }

    @Test
    void ofIndexesOverTheSameIndicesOnlyTheWiderIsComparedTheOtherSaying() {
        // e.g. an Exchange Online doc and a combined Email doc whose pattern covers Exchange's index.
        final DocRef narrower = new DocRef(ElasticIndexDoc.TYPE, "narrower-uuid", "Proxy part");
        Mockito.when(dataSourceAccess.listUsable()).thenReturn(List.of(narrower, CompareFixtures.PROXY));
        final ElasticIndexResolver resolver = Mockito.mock(ElasticIndexResolver.class);
        Mockito.when(resolver.resolve(narrower)).thenReturn(ElasticIndexResolver.Resolved.of("c1",
                List.of("proxy-1")));
        Mockito.when(resolver.resolve(CompareFixtures.PROXY)).thenReturn(ElasticIndexResolver.Resolved.of("c1",
                List.of("proxy-1", "proxy-2")));
        tool.setIndexResolver(() -> resolver);

        final Map<String, Object> json = json(mcp(), arguments());

        assertThat(sources(json)).extracting(source -> source.get("index")).containsExactly("Proxy part", "Proxy");
        assertThat(sources(json).get(0)).containsEntry("left_out", "its indices are all among those of Proxy, read "
                                                                   + "once there");
        assertThat(sources(json).get(1)).doesNotContainKey("left_out");
        Mockito.verify(queryService, Mockito.never()).findFields(Mockito.argThat(criteria ->
                narrower.equals(criteria.getDataSourceRef())));
    }

    @Test
    void whenNoDefaultIndexHoldsDocumentsInThePeriodNothingIsComparedAndItSaysWhy() {
        emptyIndexes.put(CompareFixtures.PROXY, IndexDataCheck.NO_DOCUMENTS_IN_PERIOD);

        assertThat(error(arguments())).contains("None of the 1 Elastic and Lucene index(es) you can use holds "
                                                + "documents in the period")
                .contains("Proxy (no documents in the period)");
    }

    @Test
    void namedSourcesAreNotChecked() {
        emptyIndexes.put(CompareFixtures.PROXY, IndexDataCheck.NO_DOCUMENTS_IN_PERIOD);
        final Map<String, Object> arguments = arguments();
        arguments.put(CompareActivityTool.SOURCES_ARG, List.of("Proxy"));

        final Map<String, Object> json = json(mcp(), arguments);

        assertThat(sources(json).getFirst()).containsEntry("index", "Proxy").doesNotContainKey("left_out");
    }

    @Test
    void aSourcesFeedsAreListedByEachStreamsFeedInOneLookup() {
        final List<Collection<Long>> looked = new ArrayList<>();
        Mockito.when(streamProvenance.of(Mockito.any())).thenAnswer(invocation -> {
            final Collection<Long> ids = invocation.getArgument(0);
            looked.add(ids);
            final Map<Long, StreamProvenance.StreamSource> streams = new LinkedHashMap<>();
            ids.forEach(id -> streams.put(id, new StreamProvenance.StreamSource(id, id % 2 == 0
                    ? "PROXY-EU"
                    : "PROXY-US", "Events", null, null, null)));
            return new StreamProvenance.Provenance(streams, 0, Map.of());
        });

        final Map<String, Object> json = json(mcp(), arguments());

        assertThat(looked).singleElement().satisfies(ids -> assertThat(ids).isNotEmpty());
        assertThat(String.valueOf(json.get("notes"))).contains("Proxy's feeds (by StreamId, each stream's feed from "
                                                               + "its meta): PROXY-")
                .contains("PROXY-EU ").contains("PROXY-US ")
                .contains("a day with no event from any is a gap, not quiet");
    }

    @Test
    void eachFindingsWorkingsAreInItsRowAndTheJsonNotTheChatsText() {
        final Map<String, Object> json = json(mcp(), arguments());

        // The step to 20 an hour from Monday 11 May against the baseline's weeks: a constant baseline.
        assertThat(list(json, "findings")).filteredOn(finding -> "week".equals(finding.get("kind"))
                                                                 && "events".equals(finding.get("feature")))
                .first().satisfies(finding -> {
                    final Map<String, Object> workings = (Map<String, Object>) finding.get("workings");
                    assertThat(workings).containsEntry("baseline_values", 17).containsEntry("median", "28.57")
                            .containsEntry("threshold", ActivityScoring.Z_THRESHOLD);
                    assertThat(String.valueOf(workings.get("baseline"))).startsWith("the baseline's weeks");
                    assertThat(String.valueOf(workings.get("spread"))).startsWith("none: the baseline is constant");
                    assertThat((List<Map<String, Object>>) workings.get("guards")).extracting(guard ->
                                    guard.get("guard"), guard -> guard.get("passed"))
                            .containsExactly(org.assertj.core.groups.Tuple.tuple("days scored", true),
                                    org.assertj.core.groups.Tuple.tuple("least change", true),
                                    org.assertj.core.groups.Tuple.tuple("least relative change (0.5 of the median)",
                                            true),
                                    org.assertj.core.groups.Tuple.tuple(ActivityScoring.SOURCE_WIDE, true));
                });
        // The change point's: the weeks before it and its size in the sides' pooled spread.
        assertThat(list(json, "findings")).filteredOn(finding -> "change".equals(finding.get("kind")))
                .first().satisfies(finding -> assertThat(String.valueOf(((Map<String, Object>) finding
                        .get("workings")).get("spread"))).startsWith("the two sides' pooled MAD"));
        final List<String> rows = files.content(FOLDER + CompareActivityTool.FINDINGS_FILE).orElseThrow().lines()
                .toList();
        assertThat(rows.getFirst()).isEqualTo(String.join(",", CompareResult.FINDING_COLUMNS)).endsWith(",workings");
        assertThat(rows).anySatisfy(row -> assertThat(row).contains("baseline: the baseline's weeks")
                .contains("guards: days scored: "));
        // By day: against the previous same weekdays.
        json(mcp(), byDay());
        assertThat(files.content(FOLDER + CompareActivityTool.FINDINGS_FILE).orElseThrow())
                .contains("baseline: the 8 previous Mondays scored (of 8)");
        // Never in the chat's text.
        assertThat(tool.execute(call(arguments()), chat()).text()).doesNotContain("baseline: the baseline's")
                .doesNotContain("guards:");
    }

    @Test
    void explainGivesAFlaggedFeaturesArithmeticFromTheLastComparisonWithNoNewQuery() {
        json(mcp(), arguments());
        final int ran = fixtures.aggregates().ran().size();
        final Map<String, Object> asked = new LinkedHashMap<>();
        asked.put(CompareActivityTool.PERSON_ARG, "p1");
        asked.put(CompareActivityTool.EXPLAIN_ARG, Map.of("feature", "events"));

        final Map<String, Object> json = json(mcp(), asked);

        assertThat(fixtures.aggregates().ran()).hasSize(ran);
        assertThat(json).containsEntry("source", "Proxy").containsEntry("feature", "events")
                .containsEntry("flagged", true).containsEntry("window", "2026-05-11 to 2026-05-17");
        assertThat((List<String>) json.get("steps"))
                .anySatisfy(step -> assertThat(step).startsWith("Events in the week 2026-05-11 to 2026-05-17: "
                                                                + "114.29"))
                .anySatisfy(step -> assertThat(step).startsWith("Baseline: the baseline's weeks: 2026-01-05 to "
                                                                + "2026-01-11 28.57"))
                .anySatisfy(step -> assertThat(step).startsWith("The baseline is constant, so the value scores 10"))
                .last().asString().isEqualTo("Flagged: a finding scored 10 (|z|, at most 50).");
        assertThat((List<String>) json.get("other_findings")).anySatisfy(line -> assertThat(line)
                .startsWith("change ").contains("weekly means"));

        // In the chat, the same as numbered steps.
        final String text = tool.execute(call(asked), chat()).text();
        assertThat(text).startsWith("How events in Proxy was scored").contains("\n1. ")
                .contains(CompareResult.INDICATORS);
    }

    @Test
    void explainGivesADaysArithmeticAgainstItsSameWeekdays() {
        json(mcp(), byDay());
        final Map<String, Object> asked = new LinkedHashMap<>();
        asked.put(CompareActivityTool.PERSON_ARG, "p1");
        asked.put(CompareActivityTool.EXPLAIN_ARG, Map.of("feature", "events"));

        final Map<String, Object> json = json(mcp(), asked);

        assertThat(json).containsEntry("flagged", true).containsEntry("day", STEP.toString());
        assertThat((List<String>) json.get("steps"))
                .anySatisfy(step -> assertThat(step).startsWith("Events on Monday " + STEP + ": 160."))
                .anySatisfy(step -> assertThat(step).startsWith("Baseline: the 8 previous Mondays: "
                                                                + STEP.minusWeeks(1) + " 40"))
                .anySatisfy(step -> assertThat(step).startsWith("Median of the 8 values"))
                .anySatisfy(step -> assertThat(step).isEqualTo("Guard, least change: a change of 120, at least 10."));
    }

    @Test
    void explainSaysWhyAFeatureWasntFlagged() {
        json(mcp(), byDay());
        final Map<String, Object> asked = new LinkedHashMap<>();
        asked.put(CompareActivityTool.PERSON_ARG, "p1");
        asked.put(CompareActivityTool.EXPLAIN_ARG, Map.of("feature", "active_hours", "day", "2026-05-12"));

        final Map<String, Object> json = json(mcp(), asked);

        assertThat(json).containsEntry("flagged", false).containsEntry("day", "2026-05-12");
        assertThat((List<String>) json.get("steps")).anySatisfy(step -> assertThat(step)
                        .startsWith("|z| 0 is under the threshold of 3.5"))
                .last().asString().isEqualTo("Not flagged: |z| under the threshold.");
    }

    @Test
    void explainNeedsAComparisonAndAFeatureItScored() {
        final Map<String, Object> asked = new LinkedHashMap<>();
        asked.put(CompareActivityTool.PERSON_ARG, "p1");
        asked.put(CompareActivityTool.EXPLAIN_ARG, Map.of("feature", "events"));
        assertThat(error(asked)).contains("No comparison of this person in the chat to explain");

        json(mcp(), arguments());
        asked.put(CompareActivityTool.EXPLAIN_ARG, Map.of("feature", "bytes"));
        assertThat(error(asked)).contains("No source compared has the feature 'bytes'").contains("events");
        asked.put(CompareActivityTool.EXPLAIN_ARG, Map.of("feature", "events", "day", "2026-01-05"));
        assertThat(error(asked)).contains("isn't in the window compared (2026-05-04 to 2026-05-31)");
        asked.put(CompareActivityTool.EXPLAIN_ARG, "events");
        assertThat(error(asked)).contains("explain is {feature, source?, day?}");
    }

    @Test
    void explainRefusesAFeatureTheSourceNamedHasntAndTakesAFeaturesShownLabel() {
        json(mcp(), arguments());
        final Map<String, Object> asked = new LinkedHashMap<>();
        asked.put(CompareActivityTool.PERSON_ARG, "p1");
        // A source named, a feature it hasn't: refused with its features, not explained as a feature with no
        // findings.
        asked.put(CompareActivityTool.EXPLAIN_ARG, Map.of("feature", "Job Search", "source", "Proxy"));
        assertThat(error(asked)).contains("The source 'Proxy' has no feature 'Job Search': its features are ")
                .contains("events");
        // The label the result shows a feature by names it too, in any case.
        asked.put(CompareActivityTool.EXPLAIN_ARG, Map.of("feature", "EVENTS", "source", "Proxy"));
        assertThat(json(mcp(), asked)).containsEntry("feature", "events").containsEntry("flagged", true);
        asked.put(CompareActivityTool.EXPLAIN_ARG, Map.of("feature", "Active hours"));
        assertThat(json(mcp(), asked)).containsEntry("feature", "active_hours");
    }

    @Test
    @SuppressWarnings("unchecked")
    void explainsArgumentDeclaresItsFeatureRequiredAndItsSourceAndDay() {
        final Map<String, Object> schema = JsonUtil.readValue(JsonUtil.writeValueAsString(tool.definition()
                .parameters(), false), Map.class);
        final Map<String, Object> explain = (Map<String, Object>) ((Map<String, Object>) schema.get("properties"))
                .get(CompareActivityTool.EXPLAIN_ARG);

        assertThat((Map<String, Object>) explain.get("properties")).containsOnlyKeys("feature", "source", "day");
        assertThat((List<String>) explain.get("required")).containsExactly("feature");
    }

    @Test
    void comparesInAChat() {
        final String text = tool.execute(call(arguments()), chat()).text();

        assertThat(text).contains(CompareResult.INDICATORS)
                .contains("**Findings**")
                .contains("Alternatively: ")
                .contains("**By month**")
                .contains("To see what happened on the flagged days: activity_timeline on ")
                // Where a follow-up asking how a finding was scored finds it, reading the turn again.
                .containsPattern("\nIf the user asks how a finding was scored: explain \\{\"feature\": \"[^\"]+\"} "
                                 + "\\(each finding's feature is in /outputs/compare/p1/[^)]+\\.csv\\), with no new "
                                 + "query\\.$");
    }

    @Test
    void aReRunAsksOnlyForTheDaysSince() {
        json(mcp(), arguments());
        final int first = fixtures.aggregates().ran().size();
        final Map<String, Object> later = arguments();
        later.put(CompareActivityTool.WINDOW_TO_ARG, "2026-06-07");
        later.put(CompareActivityTool.BASELINE_FROM_ARG, FROM.toString());
        final Map<String, Object> json = json(mcp(), later);

        final List<AggregateQuery> again = fixtures.aggregates().ran().subList(first,
                fixtures.aggregates().ran().size());
        // The bucketed aggregates start at the last day held (31 May), not 5 January; the rest run whole.
        assertThat(again).filteredOn(query -> query.bucket() != AggregateQuery.Bucket.NONE)
                .isNotEmpty()
                .allSatisfy(query -> assertThat(query.from())
                        .isAfterOrEqualTo(LocalDate.of(2026, 5, 31).atStartOfDay(ZONE).toInstant()))
                .anySatisfy(query -> assertThat(query.from())
                        .isEqualTo(LocalDate.of(2026, 5, 31).atStartOfDay(ZONE).toInstant()));
        assertThat(String.valueOf(json.get("months"))).contains("2026-01 Proxy");
    }

    @Test
    void fallsBackToTheLogonIds() {
        fields.removeIf(field -> field.getFldName().equals("user.id"));
        fixtures.aggregates().source(CompareFixtures.PROXY.getUuid()).forEach(event ->
                event.put("user.name", event.get("user.id")));
        final Map<String, Object> arguments = arguments();
        arguments.put(CompareActivityTool.LOGON_IDS_ARG, List.of("p1"));
        final String text = tool.execute(call(arguments), chat()).text();

        assertThat(text).contains("by logon id (user.name from the AGENTS doc's ## Fields (/Security))")
                .contains(PersonScope.OTHER_ACCOUNTS_LINKED);
    }

    @Test
    void aLinkedAccountIsComparedAgainstItsOwnBaselineItsFindingsUnderThePersonNamingTheAccount() {
        fields.removeIf(field -> field.getFldName().equals("user.id"));
        // Their admin account: a little each workday, then far more from the step.
        fixtures.workdays("p1_a", FROM, WINDOW_TO, 10, 12, date -> date.isBefore(STEP)
                ? 1
                : 30, date -> Map.of("host.name", "srv-1"));
        // Someone else's admin account, of the shape, but of no one compared here.
        fixtures.workdays("other1_a", FROM, WINDOW_TO, 10, 11, date -> 1, date -> Map.of("host.name", "srv-1"));
        fixtures.aggregates().source(CompareFixtures.PROXY.getUuid()).forEach(event ->
                event.put("user.name", event.get("user.id")));
        Mockito.when(agentInstructions.accountsRuled(Mockito.any(), Mockito.any())).thenReturn(AccountRules.parse(
                "- any domain: admin {user}_a\n", "the AGENTS doc in /Security"));
        final Map<String, Object> arguments = arguments();
        arguments.remove(CompareActivityTool.PERSON_ARG);
        arguments.put(CompareActivityTool.LOGON_IDS_ARG, List.of("p1"));

        final Map<String, Object> json = json(mcp(), arguments);

        assertThat(sources(json)).extracting(source -> source.get("values")).containsExactly(List.of("p1"),
                List.of("p1_a"));
        assertThat(String.valueOf(sources(json).get(1).get("by"))).endsWith("; linked account p1_a");
        assertThat(list(json, "findings")).anySatisfy(finding -> assertThat(finding)
                .containsEntry("source", "Proxy (p1_a)").containsEntry("kind", "change"));
        assertThat(String.valueOf(json.get("notes"))).contains("Proxy: p1_a: linked to p1 (admin), by the line '- "
                                                               + "any domain: admin {user}_a' (the AGENTS doc in "
                                                               + "/Security) (", " events); compared against its "
                                                                                 + "own baseline, its findings "
                                                                                 + "under 'Proxy (p1_a)'.")
                .doesNotContain("other1_a");
        // The accounts looked for were counted by one aggregate, filtered to the rule's shape of theirs.
        assertThat(fixtures.aggregates().ran()).anySatisfy(query -> assertThat(query.filters())
                .containsEntry("user.name", List.of("p1_a")));
    }

    @Test
    void aLogonIdGivenThatARuleWouldLinkIsStillComparedAsALinkedAccount() {
        fields.removeIf(field -> field.getFldName().equals("user.id"));
        fixtures.workdays("p1_a", FROM, WINDOW_TO, 10, 12, date -> date.isBefore(STEP)
                ? 1
                : 30, date -> Map.of("host.name", "srv-1"));
        fixtures.aggregates().source(CompareFixtures.PROXY.getUuid()).forEach(event ->
                event.put("user.name", event.get("user.id")));
        Mockito.when(agentInstructions.accountsRuled(Mockito.any(), Mockito.any())).thenReturn(AccountRules.parse(
                "- any domain: admin {user}_a\n", "the AGENTS doc in /Security"));
        final Map<String, Object> arguments = arguments();
        arguments.remove(CompareActivityTool.PERSON_ARG);
        // The admin account given in the call itself, as a weak model does.
        arguments.put(CompareActivityTool.LOGON_IDS_ARG, List.of("p1", "p1_a"));

        final Map<String, Object> json = json(mcp(), arguments);

        assertThat(sources(json)).extracting(source -> source.get("values")).containsExactly(List.of("p1"),
                List.of("p1_a"));
        assertThat(String.valueOf(sources(json).get(1).get("by"))).endsWith("; linked account p1_a");
        assertThat(String.valueOf(json.get("notes"))).contains("Proxy: p1_a: linked to p1 (admin), by the line '- "
                                                               + "any domain: admin {user}_a' (the AGENTS doc in "
                                                               + "/Security) (");
    }

    @Test
    void logonIdsAreMatchedExactlyUnlessLogonFormsAskForOtherWrittenForms() {
        fields.removeIf(field -> field.getFldName().equals("user.id"));
        // The index writes the account with its domain, in capitals.
        fixtures.aggregates().source(CompareFixtures.PROXY.getUuid()).forEach(event ->
                event.put("user.name", "CORP\\" + String.valueOf(event.get("user.id")).toUpperCase(Locale.ROOT)));
        final Map<String, Object> exact = arguments();
        exact.remove(CompareActivityTool.PERSON_ARG);
        exact.put(CompareActivityTool.LOGON_IDS_ARG, List.of("p1"));

        // Exact by default: nothing matches.
        assertThat(String.valueOf(json(mcp(), exact).get("notes"))).contains("Nothing matched");

        final Map<String, Object> forms = new LinkedHashMap<>(exact);
        forms.put(CompareActivityTool.LOGON_FORMS_ARG, List.of("strip_domain", "lowercase"));
        final Map<String, Object> json = json(mcp(), forms);

        assertThat(String.valueOf(sources(json).getFirst().get("by"))).contains(
                "matched with strip_domain, lowercase: " + PersonScope.SCRIPTED);
        assertThat(list(json, "findings")).as(String.valueOf(json)).anySatisfy(finding -> assertThat(finding)
                .containsEntry("kind", "change").containsEntry("feature", "events"));
        assertThat(fixtures.aggregates().ran()).anySatisfy(query -> assertThat(query.transformed())
                .containsEntry("user.name", List.of(Transform.STRIP_DOMAIN, Transform.LOWERCASE)));
        // Only the logon forms.
        forms.put(CompareActivityTool.LOGON_FORMS_ARG, List.of("file_name"));
        assertThat(error(forms)).contains("logon_forms takes strip_domain, lowercase: 'file_name' isn't one");
    }

    @Test
    void anIndexWithNoPersonFieldAndNoLogonIdsIsLeftOut() {
        fields.removeIf(field -> field.getFldName().equals("user.id"));
        final ToolResult result = tool.execute(call(arguments()), mcp());

        assertThat(result.isError()).isTrue();
        assertThat(result.text()).contains("No source can be compared: Proxy: no field holding the person id");
    }

    @Test
    void eventsByCategoryFromTheIndexsCategoryField() {
        for (LocalDate date = FROM; date.isBefore(WINDOW_TO); date = date.plusDays(1)) {
            if (date.getDayOfWeek().getValue() <= 5) {
                fixtures.hours("p1", date, 10, 11, 1, Map.of("destination.domain", "intranet.example",
                        "url.category", "Business"));
                if (!date.isBefore(STEP)) {
                    fixtures.hours("p1", date, 14, 15, 6, Map.of("destination.domain", "drive.example",
                            "url.category", "Personal Cloud Storage"));
                }
            }
        }
        final Map<String, Object> arguments = arguments();
        arguments.put(CompareActivityTool.BREADTH_FIELDS_ARG, List.of("destination.domain"));
        arguments.put(CompareActivityTool.CATEGORIES_ARG, true);
        arguments.put(CompareActivityTool.CATEGORY_FIELD_ARG, "url.category");
        arguments.put(CompareActivityTool.CATEGORY_LIST_ARG, List.of("intranet.example=work"));
        final Map<String, Object> json = json(mcp(), arguments);

        assertThat(list(json, "findings")).anySatisfy(finding -> assertThat(finding)
                .containsEntry("feature", "category:Personal Cloud Storage"));
        assertThat(String.valueOf(json.get("notes"))).contains("categories from its field url.category, the site's "
                                                               + "list and corrections over it");
        assertThat(files.content(FOLDER + "Proxy-activity-categories.csv").orElseThrow())
                .contains("destination.domain,drive.example,Personal Cloud Storage,field,")
                .contains("destination.domain,intranet.example,work,site,");
    }

    @Test
    void categoriesAndLocationAreOnByDefaultWhereTheIndexHasTheirFields() {
        fields.add(QueryField.createKeyword("source.geo.country_iso_code"));
        for (LocalDate date = FROM; date.isBefore(WINDOW_TO); date = date.plusDays(1)) {
            if (date.getDayOfWeek().getValue() <= 5) {
                fixtures.hours("p1", date, 10, 11, 1, Map.of("url.category", "Business",
                        "source.geo.country_iso_code", "AU", "host.name", "ws-1"));
                if (!date.isBefore(STEP)) {
                    fixtures.hours("p1", date, 14, 15, 6, Map.of("url.category", "Job Search",
                            "source.geo.country_iso_code", "AU", "host.name", "ws-1"));
                }
            }
        }
        final ModelSideCalls model = Mockito.mock(ModelSideCalls.class);
        final Map<String, Object> json = json(mcp(model), arguments());

        // Neither asked for: on, as the index has a category field and a country field, and said so.
        assertThat(String.valueOf(json.get("notes")))
                .contains("Proxy: categories on by default, as it has a category field (url.category from the field "
                          + "convention (*.category)); categories: false turns it off.")
                .contains("Proxy: location on by default, as it has a country field (source.geo.country_iso_code "
                          + "from the field convention (ECS *.geo.country_iso_code)); location: false turns it off.")
                .contains("categories from its field url.category.");
        assertThat(list(json, "findings")).anySatisfy(finding -> assertThat(finding)
                .containsEntry("feature", "category:Job Search"));
        // Counted row by row from the field: the model isn't asked.
        assertThat(files.content(FOLDER + "Proxy-activity-categories.csv").orElseThrow())
                .contains("host.name,ws-1,Business,field,")
                .contains("host.name,ws-1,Job Search,field,");
        Mockito.verifyNoInteractions(model);

        // Turned off.
        final Map<String, Object> off = arguments();
        off.put(CompareActivityTool.CATEGORIES_ARG, false);
        off.put(CompareActivityTool.LOCATION_ARG, false);
        final Map<String, Object> offJson = json(mcp(model), off);
        assertThat(String.valueOf(offJson.get("notes"))).doesNotContain("on by default")
                .doesNotContain("categories from its field");
        assertThat(list(offJson, "findings")).noneSatisfy(finding -> assertThat(String.valueOf(
                finding.get("feature"))).startsWith("category:"));
    }

    @Test
    void theFlatProfilesCategoryAndCountryFieldsAndTheAgentsDocsAreFound() {
        fields.removeIf(field -> field.getFldName().equals("url.category"));
        fields.add(QueryField.createKeyword("Category"));
        fields.add(QueryField.createKeyword("Country"));
        fields.add(QueryField.createKeyword("SiteCategory"));
        fields.add(QueryField.createKeyword("event.category"));
        final Map<String, Object> flat = json(mcp(), arguments());
        assertThat(String.valueOf(flat.get("notes")))
                .contains("categories on by default, as it has a category field (Category from the field convention "
                          + "(flat))")
                .contains("location on by default, as it has a country field (Country from the field convention "
                          + "(flat))");

        // The AGENTS doc's ## Fields names them where no convention would.
        fields.removeIf(field -> field.getFldName().equals("Category") || field.getFldName().equals("Country"));
        fields.add(QueryField.createKeyword("SignInCountry"));
        Mockito.when(agentInstructions.fieldsRuled(Mockito.any(), Mockito.any())).thenReturn(Map.of(
                InstructionRules.PERSON_FIELD, new FieldRule(List.of("user.id"), "/Security"),
                InstructionRules.HOST_FIELD, new FieldRule(List.of("host.name"), "/Security"),
                InstructionRules.CATEGORY_FIELD, new FieldRule(List.of("SiteCategory"), "/Security"),
                InstructionRules.COUNTRY_FIELD, new FieldRule(List.of("SignInCountry"), "/Security")));
        final Map<String, Object> ruled = json(mcp(), arguments());
        assertThat(String.valueOf(ruled.get("notes")))
                .contains("categories on by default, as it has a category field (SiteCategory from the AGENTS doc's "
                          + "## Fields (/Security))")
                .contains("location on by default, as it has a country field (SignInCountry from the AGENTS doc's "
                          + "## Fields (/Security))");

        // ECS's event.category is the event's own kind, never a category of what it reached: no default.
        fields.removeIf(field -> field.getFldName().equals("SiteCategory")
                                 || field.getFldName().equals("SignInCountry"));
        final Map<String, Object> none = json(mcp(), arguments());
        assertThat(String.valueOf(none.get("notes"))).doesNotContain("on by default")
                .doesNotContain("location isn't available");
    }

    @Test
    void categoriesAskedForWithNoCategoryFieldAreTheModels() {
        fields.removeIf(field -> field.getFldName().equals("url.category"));
        final ModelSideCalls model = Mockito.mock(ModelSideCalls.class);
        Mockito.when(model.available()).thenReturn(true);
        Mockito.when(model.via()).thenReturn("a test model");
        Mockito.when(model.ask(Mockito.any())).thenReturn(new ModelSideCalls.Answer("{\"ws-1\": \"other\"}", 10,
                5));
        Mockito.when(model.askReadable(Mockito.any(), Mockito.any())).thenCallRealMethod();

        // Not asked for: no field, so no categories and no model call.
        json(mcp(model), arguments());
        Mockito.verify(model, Mockito.never()).ask(Mockito.any());

        // Asked for: the values are the model's.
        final Map<String, Object> asked = arguments();
        asked.put(CompareActivityTool.CATEGORIES_ARG, true);
        json(mcp(model), asked);
        Mockito.verify(model, Mockito.atLeastOnce()).ask(Mockito.any());
        assertThat(files.content(FOLDER + "Proxy-activity-categories.csv").orElseThrow())
                .contains("host.name,ws-1,other,inferred,");
    }

    @Test
    void aDateAloneAsAPeriodsBoundIsItsDaysStartOrForAnEndTheNextDaysStart() {
        final ToolTimeZone zone = new ToolTimeZone(ZONE, ToolTimeZone.Source.GIVEN, null);
        assertThat(CompareActivityTool.dateBound("2026-06-01", zone, false))
                .contains(LocalDate.of(2026, 6, 1).atStartOfDay(ZONE).toInstant());
        assertThat(CompareActivityTool.dateBound(" 2026-06-30 ", zone, true))
                .contains(LocalDate.of(2026, 7, 1).atStartOfDay(ZONE).toInstant());
        // Anything else isn't a date alone: a time, a date expression, nothing.
        assertThat(CompareActivityTool.dateBound("2026-06-01T00:00:00Z", zone, false)).isEmpty();
        assertThat(CompareActivityTool.dateBound("now()-7d", zone, true)).isEmpty();
        assertThat(CompareActivityTool.dateBound(null, zone, true)).isEmpty();
        assertThat(CompareActivityTool.dateBound("2026-6-1", zone, false)).isEmpty();
    }

    @Test
    void aDateAloneIsAWholeDayInTheTimeZone() {
        final ToolTimeZone zone = new ToolTimeZone(ZONE, ToolTimeZone.Source.GIVEN, null);
        final long now = WINDOW_TO.atStartOfDay(ZONE).toInstant().toEpochMilli();
        // A start date is from the start of that day; an end date is included, to the start of the next day.
        assertThat(CompareActivityTool.startDate("2026-06-01", zone, now, null)).isEqualTo(LocalDate.of(2026, 6, 1));
        assertThat(CompareActivityTool.endDate("2026-06-30", zone, now, null)).isEqualTo(LocalDate.of(2026, 7, 1));
        assertThat(CompareActivityTool.endDate(" 2026-06-30 ", zone, now, null)).isEqualTo(LocalDate.of(2026, 7, 1));
        // A time is the exclusive end: its own day at midnight, else the day after.
        assertThat(CompareActivityTool.endDate("2026-07-01T00:00:00+10:00", zone, now, null))
                .isEqualTo(LocalDate.of(2026, 7, 1));
        assertThat(CompareActivityTool.endDate("2026-06-30T09:00:00+10:00", zone, now, null))
                .isEqualTo(LocalDate.of(2026, 7, 1));
        // A time in UTC is read in the zone: 14:00 UTC on 31 May is midnight on 1 June in Sydney.
        assertThat(CompareActivityTool.startDate("2026-05-31T14:00:00Z", zone, now, null))
                .isEqualTo(LocalDate.of(2026, 6, 1));

        // A one-day window given as two equal dates, and a baseline ending on the window's first day.
        final Map<String, Object> oneDay = arguments();
        oneDay.put(CompareActivityTool.WINDOW_FROM_ARG, "2026-05-12");
        oneDay.put(CompareActivityTool.WINDOW_TO_ARG, "2026-05-12");
        oneDay.put(CompareActivityTool.BASELINE_TO_ARG, "2026-05-12");
        oneDay.put(CompareActivityTool.UNIT_ARG, "day");
        final Map<String, Object> json = json(mcp(), oneDay);
        assertThat(json.get("window")).isEqualTo(Map.of("from", "2026-05-12", "to", "2026-05-12"));
        assertThat(json.get("baseline")).isEqualTo(Map.of("from", FROM.toString(), "to", "2026-05-11"));
        assertThat(String.valueOf(json.get("notes"))).contains("baseline_to 2026-05-12 is the window's first day, so "
                                                               + "the baseline ends the day before.");

        // Leave and exceptions take dates alone and ranges written with a dash.
        assertThat(CompareActivityTool.leave(List.of("2026-04-06 - 2026-04-17", "2026-04-20", "2026-04-21 to "
                                                                                            + "2026-04-22")))
                .extracting(range -> range[0] + ".." + range[1])
                .containsExactly("2026-04-06..2026-04-17", "2026-04-20..2026-04-20", "2026-04-21..2026-04-22");
        assertThat(CompareActivityTool.exceptions(List.of("2026-05-11 - 2026-05-15: approved migration")))
                .singleElement().satisfies(excepted -> assertThat(excepted.from() + ".." + excepted.to())
                        .isEqualTo("2026-05-11..2026-05-15"));
    }

    // Each form a window or baseline bound is given in gives the same days under the arguments' names (#5848:
    // windowFrom, windowTo, baselineFrom and baselineTo renamed to window_from, window_to, baseline_from and
    // baseline_to): a date alone the whole day in time_zone (an end date included), a time the day it falls on there
    // (an end the exclusive end), a date expression likewise, and by default the window's days to today with the
    // baseline's before them.
    @Test
    void eachFormOfAPeriodsBoundGivesTheSameDays() {
        final String windowFrom = WINDOW_FROM.toString();
        final String windowLast = WINDOW_TO.minusDays(1).toString();
        final String baselineLast = WINDOW_FROM.minusDays(1).toString();
        assertThat(periods(Map.of(
                CompareActivityTool.WINDOW_FROM_ARG, windowFrom,
                CompareActivityTool.WINDOW_TO_ARG, windowLast,
                CompareActivityTool.BASELINE_FROM_ARG, FROM.toString(),
                CompareActivityTool.BASELINE_TO_ARG, baselineLast)))
                .containsExactly(FROM.toString(), baselineLast, windowFrom, windowLast);
        // Midnight in Sydney given in UTC and with Sydney's offset (+11:00 in January, +10:00 from April).
        assertThat(periods(Map.of(
                CompareActivityTool.WINDOW_FROM_ARG, "2026-05-03T14:00:00Z",
                CompareActivityTool.WINDOW_TO_ARG, "2026-06-01T00:00:00+10:00",
                CompareActivityTool.BASELINE_FROM_ARG, "2026-01-04T13:00:00Z",
                CompareActivityTool.BASELINE_TO_ARG, "2026-05-04T00:00:00+10:00")))
                .containsExactly(FROM.toString(), baselineLast, windowFrom, windowLast);

        final LocalDate today = LocalDate.now(ZONE);
        assertThat(periods(Map.of(
                CompareActivityTool.WINDOW_FROM_ARG, "now()-7d",
                CompareActivityTool.WINDOW_TO_ARG, "now()",
                CompareActivityTool.BASELINE_FROM_ARG, "now()-37d")))
                .containsExactly(today.minusDays(37).toString(), today.minusDays(8).toString(),
                        today.minusDays(7).toString(), today.toString());
        final LocalDate defaultFrom = today.plusDays(1).minusDays(CompareActivityTool.DEFAULT_WINDOW_DAYS);
        assertThat(periods(Map.of()))
                .containsExactly(defaultFrom.minusDays(CompareActivityTool.DEFAULT_BASELINE_DAYS).toString(),
                        defaultFrom.minusDays(1).toString(), defaultFrom.toString(), today.toString());
    }

    @Test
    void refusals() {
        assertThat(error(Map.of())).contains("Give person (the person id) or logon_ids");
        final Map<String, Object> nationality = arguments();
        nationality.put(CompareActivityTool.PEER_ELEMENT_ARG, "Nationality");
        assertThat(error(nationality)).contains("never by a personal characteristic such as Nationality");
        final Map<String, Object> overlapping = arguments();
        overlapping.put(CompareActivityTool.BASELINE_TO_ARG, "2026-05-20");
        assertThat(error(overlapping)).contains("The baseline must end by the window's start");
        final Map<String, Object> unit = arguments();
        unit.put(CompareActivityTool.UNIT_ARG, "fortnight");
        assertThat(error(unit)).contains("unit must be day, week or month");
        final Map<String, Object> leave = arguments();
        leave.put(CompareActivityTool.LEAVE_ARG, List.of("next week"));
        assertThat(error(leave)).contains("Leave 'next week' can't be read");
        final Map<String, Object> unknown = arguments();
        unknown.put(CompareActivityTool.SOURCES_ARG, List.of("Nope"));
        assertThat(error(unknown)).contains("No index you can use is called 'Nope'");
    }

    @Test
    void aMessageSentInsteadOfThePeersFormComparesNothingAndIsReplied() {
        // More active than the peer groups read in a call: the user is asked, not told "Compared without peers, as the
        // user chose", which they didn't.
        IntStream.range(0, CompareActivityTool.MAX_PEOPLE).forEach(i -> fixtures.workdays("many" + i, WINDOW_FROM,
                WINDOW_TO, 9, 10, date -> 1, date -> Map.of()));
        final Map<String, Object> arguments = arguments();
        arguments.put(CompareActivityTool.PEERS_ARG, true);

        final String text = tool.execute(ToolCalls.call(ToolName.COMPARE_ACTIVITY.id(), JsonUtil.writeValueAsString(
                arguments, false)), chat(FormAnswers.sendingInstead("Only Finance"))).text();

        assertThat(text).contains("The user sent a message instead of answering 'Read the peers' groups?': \"Only "
                                  + "Finance\". Nothing was done.")
                .doesNotContain("as the user chose");
    }

    @Test
    void peersFromTheirOrganisationInTheEventXml() {
        final List<String> peers = IntStream.range(0, 6).mapToObj(i -> "peer" + i).toList();
        peers.forEach(peer -> fixtures.workdays(peer, FROM, WINDOW_TO, 9, 17, date -> 5, date -> Map.of()));
        Mockito.when(eventXml.read(Mockito.any(), Mockito.any(), Mockito.anyInt(), Mockito.any(), Mockito.any(),
                Mockito.anyString())).thenAnswer(invocation -> read(invocation.getArgument(1)));
        final Map<String, Object> arguments = arguments();
        arguments.put(CompareActivityTool.PEERS_ARG, true);
        final Map<String, Object> json = json(mcp(), arguments);

        assertThat(list(json, "findings")).anySatisfy(finding -> assertThat(finding)
                .containsEntry("kind", "peers"));
        assertThat(String.valueOf(json.get("months"))).contains("peers' median");
        assertThat(files.content(PeerGroups.CACHE).orElseThrow()).contains("\"p1\" : \"Finance\"")
                .contains("\"other0\" : \"Sales\"");
        // A second call reads no XML: the groups are kept.
        json(mcp(), arguments);
        Mockito.verify(eventXml, Mockito.times(1)).read(Mockito.any(), Mockito.any(), Mockito.anyInt(),
                Mockito.any(), Mockito.any(), Mockito.anyString());
    }

    @Test
    void peersWithoutViewData() {
        Mockito.when(eventXml.read(Mockito.any(), Mockito.any(), Mockito.anyInt(), Mockito.any(), Mockito.any(),
                Mockito.anyString())).thenReturn(new TimelineEventXml.Read(Map.of(), 0, 0, 12, false));
        final Map<String, Object> arguments = arguments();
        arguments.put(CompareActivityTool.PEERS_ARG, true);
        final Map<String, Object> json = json(mcp(), arguments);

        assertThat(String.valueOf(json.get("notes"))).contains("You may not view data");
        assertThat(list(json, "findings")).noneSatisfy(finding -> assertThat(finding)
                .containsEntry("kind", "peers"));
    }

    @Test
    @SuppressWarnings("unchecked")
    void withNoSkillTheResultNamesTheDefaultProfile() {
        final Map<String, Object> json = json(mcp(), arguments());

        final Map<String, Object> scoring = (Map<String, Object>) json.get(ScoringProfile.KEY);
        assertThat(scoring).containsEntry("profile", "default").containsEntry("differs", List.of())
                .containsEntry("threshold", ActivityScoring.Z_THRESHOLD);
        assertThat(tool.execute(call(arguments()), chat()).text()).contains("Scoring profile: the default.");
    }

    @Test
    @SuppressWarnings("unchecked")
    void aSkillsScoringLeavesOutWhatItDoesntScoreAndIsNamedInTheResult() {
        tool.withSkills(skill("Leaver review", """
                - features: rhythm, breadth, novelty
                - threshold: 4
                - leave: off
                """));
        final Map<String, Object> arguments = arguments();
        arguments.put(CompareActivityTool.SKILL_ARG, "leaver review");

        final Map<String, Object> json = json(mcp(), arguments);

        // Volume isn't scored: the step in events is no finding; everything else at the skill's threshold.
        assertThat(list(json, "findings")).noneSatisfy(finding -> assertThat(finding.get("feature"))
                .isIn(ActivityScoring.EVENTS, ActivityScoring.ACTIVE_HOURS));
        assertThat(list(json, "findings")).allSatisfy(finding -> assertThat(((Number) finding.get("score"))
                .doubleValue()).isGreaterThanOrEqualTo(4));
        final Map<String, Object> scoring = (Map<String, Object>) json.get(ScoringProfile.KEY);
        assertThat(scoring).containsEntry("profile", "the skill 'Leaver review'").containsEntry("threshold", 4.0);
        assertThat((List<String>) scoring.get("differs")).contains("threshold 4, not 3.5")
                .anySatisfy(part -> assertThat(part).startsWith("volume, peers").endsWith(" not scored"));
        // The line turning a guard off is left out, and said.
        assertThat(String.valueOf(json.get("notes"))).contains("Scoring line left out: '- leave: off' would "
                                                               + "change a guard");
        assertThat(tool.execute(call(arguments), chat()).text()).contains("Scoring profile: the skill 'Leaver "
                                                                         + "review' (threshold 4, not 3.5;");
        // Explained on request, the feature the profile leaves out isn't flagged, and says why.
        final Map<String, Object> asked = new LinkedHashMap<>();
        asked.put(CompareActivityTool.PERSON_ARG, "p1");
        asked.put(CompareActivityTool.EXPLAIN_ARG, Map.of("feature", "events"));
        final Map<String, Object> explained = json(mcp(), asked);
        assertThat(explained).containsEntry("flagged", false);
        assertThat((List<String>) explained.get("steps")).last().asString()
                .isEqualTo("Not flagged: Events isn't scored under this profile, so its findings are left out.");
    }

    @Test
    @SuppressWarnings("unchecked")
    void aLowerThresholdFindsMoreAndExplainUsesIt() {
        final int byDefault = list(json(mcp(), arguments()), "findings").size();
        tool.withSkills(skill("Sensitive review", "- threshold: 2.5"));
        final Map<String, Object> arguments = arguments();
        arguments.put(CompareActivityTool.SKILL_ARG, "Sensitive review");

        final Map<String, Object> json = json(mcp(), arguments);

        assertThat(list(json, "findings").size()).isGreaterThanOrEqualTo(byDefault);
        assertThat(list(json, "findings")).filteredOn(finding -> finding.get("workings") != null).isNotEmpty()
                .allSatisfy(finding -> assertThat((Map<String, Object>) finding.get("workings"))
                        .containsEntry("threshold", 2.5));
        final Map<String, Object> asked = new LinkedHashMap<>();
        asked.put(CompareActivityTool.PERSON_ARG, "p1");
        asked.put(CompareActivityTool.EXPLAIN_ARG, Map.of("feature", "active_hours"));
        final Map<String, Object> explained = json(mcp(), asked);
        assertThat((Map<String, Object>) explained.get(ScoringProfile.KEY)).containsEntry("profile",
                "the skill 'Sensitive review'");
        assertThat((List<String>) explained.get("steps"))
                .anySatisfy(step -> assertThat(step).startsWith("Scoring profile: the skill 'Sensitive review'"))
                .anySatisfy(step -> assertThat(step).contains("the threshold of 2.5"));
    }

    @Test
    void aSkillsWindowAndExtraFeaturesAreApplied() {
        // Webmail from the step: an extra feature the skill scores as volume.
        fixtures.workdays("p1", STEP, WINDOW_TO, 9, 17, date -> 3, date -> Map.of("url.category", "webmail"));
        tool.withSkills(skill("Leaver review", """
                - window: 28 days against 140
                - extra: url.category:webmail, dlp.rule:upload
                """));
        final Map<String, Object> arguments = new LinkedHashMap<>();
        arguments.put(CompareActivityTool.PERSON_ARG, "p1");
        arguments.put(CompareActivityTool.WINDOW_TO_ARG, WINDOW_TO.minusDays(1).toString());
        arguments.put(CompareActivityTool.CATEGORIES_ARG, false);
        arguments.put(CompareActivityTool.SKILL_ARG, "Leaver review");
        arguments.put("time_zone", ZONE.getId());

        final Map<String, Object> json = json(mcp(), arguments);

        assertThat(json.get("window")).isEqualTo(Map.of("from", WINDOW_TO.minusDays(28).toString(), "to",
                WINDOW_TO.minusDays(1).toString()));
        assertThat(json.get("baseline")).isEqualTo(Map.of("from", WINDOW_TO.minusDays(140).toString(), "to",
                WINDOW_TO.minusDays(29).toString()));
        assertThat(files.content(FOLDER + "daily-profile.csv").orElseThrow().lines().findFirst().orElseThrow())
                .contains(ActivityScoring.EXTRA + "url.category:webmail");
        assertThat(list(json, "findings")).anySatisfy(finding -> assertThat(finding)
                .containsEntry("feature", ActivityScoring.EXTRA + "url.category:webmail"));
        assertThat(String.valueOf(json.get("notes"))).contains("Proxy has no field for the scoring profile's extra "
                                                               + "dlp.rule:upload");
    }

    @Test
    @SuppressWarnings("unchecked")
    void aSkillsWorkingHoursNotOnTheHourAreCountedToTheMinute() {
        // From the step, p1 also works on past 16:30 on weekdays, within 16:00-17:00, which by the hour alone is
        // inside hours of 09:00-16:30 (it starts before 16:30).
        for (LocalDate date = STEP; date.isBefore(WINDOW_TO); date = date.plusDays(1)) {
            if (date.getDayOfWeek().getValue() <= 5) {
                fixtures.minutes("p1", date, 16 * 60 + 31, 16 * 60 + 59, 15);
            }
        }
        tool.withSkills(skill("Hours review", """
                - features: rhythm
                - working hours: Mon-Fri 09:00-16:30
                """));
        final Map<String, Object> arguments = arguments();
        arguments.put(CompareActivityTool.SKILL_ARG, "Hours review");
        arguments.put(CompareActivityTool.CATEGORIES_ARG, false);

        final Map<String, Object> json = json(mcp(), arguments);

        assertThat(list(json, "findings")).anySatisfy(finding -> assertThat(finding)
                .containsEntry("feature", ActivityScoring.OUTSIDE_HOURS));
        assertThat((List<String>) ((Map<String, Object>) json.get(ScoringProfile.KEY)).get("differs")).contains(
                "events outside working hours Mon-Fri 09:00-16:30 scored as rhythm, the hours of 16:30 counted to "
                + "the minute");
        // One aggregate more for the source: the events outside the hours within 16:00-17:00, a day.
        assertThat(fixtures.aggregates().ran()).filteredOn(query -> query.times() != null).isNotEmpty()
                .allSatisfy(query -> assertThat(query.times().parts()).extracting(AggregateQuery.TimesOfDay.Part::text)
                        .containsExactly("[MONDAY, TUESDAY, WEDNESDAY, THURSDAY, FRIDAY] 16:30-17:00"));
        final Map<String, Object> asked = new LinkedHashMap<>();
        asked.put(CompareActivityTool.PERSON_ARG, "p1");
        asked.put(CompareActivityTool.EXPLAIN_ARG, Map.of("feature", ActivityScoring.OUTSIDE_HOURS));
        final Map<String, Object> explained = json(mcp(), asked);
        assertThat(explained).containsEntry("flagged", true);
        // Before the step, the two of their five events an hour past 16:30 each weekday: 10 a week, 1.43 a day.
        assertThat((List<String>) explained.get("steps")).anySatisfy(step -> assertThat(step)
                .startsWith("Baseline: ").contains("2026-04-27 to 2026-05-03 1.43."))
                .anySatisfy(step -> assertThat(step).contains("the hours of 16:30 counted to the minute"));
    }

    @Test
    void aSkillsWorkingHoursOnTheHourAddNoAggregate() {
        tool.withSkills(skill("Hours review", "- working hours: Mon-Fri 09:00-16:00"));
        final Map<String, Object> arguments = arguments();
        arguments.put(CompareActivityTool.SKILL_ARG, "Hours review");

        final Map<String, Object> json = json(mcp(), arguments);

        assertThat(list(json, "findings")).anySatisfy(finding -> assertThat(finding)
                .containsEntry("feature", ActivityScoring.OUTSIDE_HOURS));
        assertThat(fixtures.aggregates().ran()).noneMatch(query -> query.times() != null);
    }

    @Test
    @SuppressWarnings("unchecked")
    void aSkillsWorkingHoursOnTheHourAreCountedToTheMinuteInAHalfHourZone() {
        // In Adelaide (half an hour behind Sydney, UTC+09:30) the hourly aggregate's hours start at half past. From
        // the step, p1 also works on past 17:00 there on weekdays, within 16:30-17:30, which by the hour alone is
        // inside hours of 08:00-17:00 (it starts before 17:00); 17:31-17:59 in Sydney is 17:01-17:29 there.
        for (LocalDate date = STEP; date.isBefore(WINDOW_TO); date = date.plusDays(1)) {
            if (date.getDayOfWeek().getValue() <= 5) {
                fixtures.minutes("p1", date, 17 * 60 + 31, 17 * 60 + 59, 15);
            }
        }
        tool.withSkills(skill("Hours review", """
                - features: rhythm
                - working hours: Mon-Fri 08:00-17:00
                """));
        final Map<String, Object> arguments = arguments();
        arguments.put(CompareActivityTool.SKILL_ARG, "Hours review");
        arguments.put(CompareActivityTool.CATEGORIES_ARG, false);
        arguments.put("time_zone", "Australia/Adelaide");

        final Map<String, Object> json = json(mcp(), arguments);

        assertThat(list(json, "findings")).anySatisfy(finding -> assertThat(finding)
                .containsEntry("feature", ActivityScoring.OUTSIDE_HOURS));
        assertThat(String.valueOf(json.get("notes"))).doesNotContain("offset from UTC");
        // One aggregate more for the source: the events outside the hours within the hours an edge falls within
        // there, and within those spanning midnight, a day.
        assertThat(fixtures.aggregates().ran()).filteredOn(query -> query.times() != null).isNotEmpty()
                .allSatisfy(query -> assertThat(query.times().parts()).extracting(AggregateQuery.TimesOfDay.Part::text)
                        .containsExactly(
                                "[MONDAY, TUESDAY, WEDNESDAY, THURSDAY, FRIDAY, SATURDAY, SUNDAY] 00:00-00:30",
                                "[MONDAY, TUESDAY, WEDNESDAY, THURSDAY, FRIDAY] 07:30-08:00",
                                "[MONDAY, TUESDAY, WEDNESDAY, THURSDAY, FRIDAY] 17:00-17:30",
                                "[MONDAY, TUESDAY, WEDNESDAY, THURSDAY, FRIDAY, SATURDAY, SUNDAY] 23:30-24:00"));
    }

    @Test
    void aSkillsWorkingHoursAreCountedToTheMinuteEitherSideOfAPartHourOffsetChange() {
        // Lord Howe Island leaves daylight saving (UTC+11:00, Sydney's time, to +10:30, half an hour ahead of
        // Sydney) on 5 April 2026, within the baseline: from then the hourly aggregate's hours start at half past
        // there. From the step, p1 also works on past 18:00 there on weekdays, within 17:30-18:30, which by the hour
        // alone is inside hours of 08:00-18:00 (it starts before 18:00); 17:31-17:59 in Sydney is 18:01-18:29 there.
        for (LocalDate date = STEP; date.isBefore(WINDOW_TO); date = date.plusDays(1)) {
            if (date.getDayOfWeek().getValue() <= 5) {
                fixtures.minutes("p1", date, 17 * 60 + 31, 17 * 60 + 59, 15);
            }
        }
        tool.withSkills(skill("Hours review", """
                - features: rhythm
                - working hours: Mon-Fri 08:00-18:00
                """));
        final Map<String, Object> arguments = arguments();
        arguments.put(CompareActivityTool.SKILL_ARG, "Hours review");
        arguments.put(CompareActivityTool.CATEGORIES_ARG, false);
        arguments.put("time_zone", "Australia/Lord_Howe");

        final Map<String, Object> json = json(mcp(), arguments);

        assertThat(list(json, "findings")).anySatisfy(finding -> assertThat(finding)
                .containsEntry("feature", ActivityScoring.OUTSIDE_HOURS));
        assertThat(String.valueOf(json.get("notes"))).doesNotContain("offset from UTC")
                .doesNotContain("counted by the hour");
        // The aggregate for the part of the period after the change only: before it every hour of 08:00-18:00 is
        // on the hourly aggregate's hours there.
        assertThat(fixtures.aggregates().ran()).filteredOn(query -> query.times() != null).isNotEmpty()
                .allSatisfy(query -> {
                    assertThat(query.from()).isAfterOrEqualTo(Instant.parse("2026-04-04T15:00:00Z"));
                    assertThat(query.times().parts()).extracting(AggregateQuery.TimesOfDay.Part::text)
                            .contains("[MONDAY, TUESDAY, WEDNESDAY, THURSDAY, FRIDAY] 18:00-18:30");
                });
    }

    @Test
    void theCallsOwnPeriodIsTakenOverTheSkillsWindowAndSaid() {
        tool.withSkills(skill("Leaver review", "- window: 28 days against 140\n- peers: user.department"));
        final Map<String, Object> arguments = arguments();
        arguments.put(CompareActivityTool.SKILL_ARG, "Leaver review");

        final Map<String, Object> json = json(mcp(), arguments);

        assertThat(json.get("window")).isEqualTo(Map.of("from", WINDOW_FROM.toString(), "to",
                WINDOW_TO.minusDays(1).toString()));
        assertThat(String.valueOf(json.get("notes"))).contains("The call's window_from, window_to, baseline_from taken "
                                                               + "over the window of the skill 'Leaver review'")
                .contains("are a screen's peer group");
    }

    @Test
    void aSkillNoOneCanReadIsRefused() {
        final Map<String, Object> arguments = arguments();
        arguments.put(CompareActivityTool.SKILL_ARG, "Nonesuch");

        assertThat(error(arguments)).contains("skill names 'Nonesuch', which is no skill you can read");
    }

    private TimelineEventXml.Read read(final Map<Long, List<Long>> ids) {
        final Map<String, String> xml = new LinkedHashMap<>();
        ids.forEach((stream, events) -> events.forEach(event -> xml.put(stream + ":" + event,
                eventXml(organisationOf(stream, event)))));
        return new TimelineEventXml.Read(xml, 0, 0, 0, true);
    }

    // The people's organisations: p1 and the peers in Finance, the others in Sales, by the event's person.
    private String organisationOf(final long stream, final long event) {
        final Object who = fixtures.aggregates().source(CompareFixtures.PROXY.getUuid()).stream()
                .filter(e -> e.get("StreamId").equals(stream) && e.get("EventId").equals(event))
                .map(e -> e.get("user.id"))
                .findFirst()
                .orElse("");
        final String person = String.valueOf(who);
        return person.equals("p1") || person.startsWith("peer")
                ? "Finance"
                : "Sales";
    }

    private static String eventXml(final String organisation) {
        return "<?xml version=\"1.1\" encoding=\"UTF-8\"?><Events xmlns=\"event-logging:3\"><Event><EventSource>"
               + "<User><Id>x</Id><UserDetails><Organisation>" + organisation + "</Organisation>"
               + "<Nationality>X</Nationality></UserDetails></User></EventSource></Event></Events>";
    }

    private static ScoringProfile.Skills skill(final String name, final String lines) {
        return (asked, context) -> name.equalsIgnoreCase(asked)
                ? Optional.of(new ScoringProfile.Named(name, lines))
                : Optional.empty();
    }

    @Test
    void aDefaultIndexThatCouldntBeCheckedIsLeftOutUnnamed() {
        // As the timeline does, not read with a note naming it.
        final DocRef unreachable = new DocRef(ElasticIndexDoc.TYPE, "far-uuid", "Far away");
        Mockito.when(dataSourceAccess.listUsable()).thenReturn(List.of(CompareFixtures.PROXY, unreachable));
        uncheckedIndexes.put(unreachable, "its cluster can't be reached");

        final Map<String, Object> json = json(mcp(), arguments());

        assertThat(sources(json)).extracting(source -> source.get("index")).containsExactly("Proxy");
        assertThat(String.valueOf(json.get("notes"))).doesNotContain("Far away").doesNotContain("Couldn't check");
    }

    @Test
    void anAttachedTablesQueryIsReadUnderItsConditionsInItsTimeRange() {
        final ExpressionOperator onWs1 = ExpressionOperator.builder()
                .addTerm(ExpressionTerm.builder().field("host.name").condition(Condition.EQUALS).value("ws-1").build())
                .build();
        tool.setAttachedSources(new AttachedFixture(CHAT, dataSourceAccess)
                .table(CompareFixtures.PROXY, onWs1, WINDOW_FROM.toString(), WINDOW_TO.minusDays(1).toString())
                .sources());
        final Map<String, Object> arguments = arguments();
        arguments.remove(CompareActivityTool.WINDOW_FROM_ARG);
        arguments.remove(CompareActivityTool.WINDOW_TO_ARG);

        final Map<String, Object> json = tool.execute(call(arguments), chat()).structuredContent();

        assertThat(json.get("window")).isEqualTo(Map.of("from", WINDOW_FROM.toString(), "to",
                WINDOW_TO.minusDays(1).toString()));
        assertThat(fixtures.aggregates().ran()).isNotEmpty().allSatisfy(query ->
                assertThat(query.source().filter()).isEqualTo(onWs1));
        assertThat(String.valueOf(json.get("notes"))).contains("Read the attached table's query (Proxy), as the "
                                                               + "call named no sources. The attached table's query "
                                                               + "was used: its conditions (")
                .contains("not its column filters or conditional formatting");
    }

    @Test
    void theCallsSourcesAndPeriodWinOverAnAttachedTable() {
        final ExpressionOperator onWs1 = ExpressionOperator.builder()
                .addTerm(ExpressionTerm.builder().field("host.name").condition(Condition.EQUALS).value("ws-1").build())
                .build();
        tool.setAttachedSources(new AttachedFixture(CHAT, dataSourceAccess)
                .table(CompareFixtures.PROXY, onWs1, "2026-02-01", "2026-02-28").sources());
        final Map<String, Object> arguments = arguments();
        arguments.put(CompareActivityTool.SOURCES_ARG, List.of("Proxy"));

        final Map<String, Object> json = tool.execute(call(arguments), chat()).structuredContent();

        assertThat(json.get("window")).isEqualTo(Map.of("from", WINDOW_FROM.toString(), "to",
                WINDOW_TO.minusDays(1).toString()));
        assertThat(fixtures.aggregates().ran()).allSatisfy(query -> assertThat(query.source().filter()).isNull());
        assertThat(String.valueOf(json.get("notes"))).doesNotContain("attached");
    }

    @Test
    @SuppressWarnings("unchecked")
    void anAttachedTableHoldingNothingInItsTimeRangeIsPassedOverForTheUsualSourcesAndWindow() {
        final DocRef tabled = new DocRef(ElasticIndexDoc.TYPE, "tabled-uuid", "Tabled");
        emptyIndexes.put(tabled, IndexDataCheck.NO_DOCUMENTS_IN_PERIOD);
        Mockito.when(dataSourceAccess.listUsable()).thenReturn(List.of(CompareFixtures.PROXY));
        tool.setAttachedSources(new AttachedFixture(CHAT, dataSourceAccess)
                .table(tabled, null, "2026-02-01", "2026-02-28").sources());
        final Map<String, Object> arguments = arguments();
        arguments.remove(CompareActivityTool.WINDOW_FROM_ARG);
        arguments.remove(CompareActivityTool.WINDOW_TO_ARG);
        arguments.remove(CompareActivityTool.BASELINE_FROM_ARG);
        arguments.remove(CompareActivityTool.BASELINE_TO_ARG);

        final ToolResult result = tool.execute(call(arguments), chat());

        assertThat(result.isError()).as(result.text()).isFalse();
        final Map<String, Object> json = result.structuredContent();
        assertThat(((Map<String, Object>) json.get("window")).get("to")).isNotEqualTo("2026-02-28");
        assertThat(sources(json)).extracting(source -> source.get("index")).containsExactly("Proxy");
        assertThat(String.valueOf(json.get("notes"))).contains("The attached table's query (Tabled) hold no "
                                                               + "documents in the period its time range gives, so "
                                                               + "every index you can use was read, over the usual "
                                                               + "window.");
    }

    @Test
    void anAttachedDashboardsSourcesAreTheDefault() {
        final DocRef other = new DocRef(ElasticIndexDoc.TYPE, "other-uuid", "Other");
        Mockito.when(dataSourceAccess.listUsable()).thenReturn(List.of(CompareFixtures.PROXY, other));
        tool.setAttachedSources(new AttachedFixture(CHAT, dataSourceAccess).dashboard(CompareFixtures.PROXY)
                .sources());

        final Map<String, Object> json = tool.execute(call(arguments()), chat()).structuredContent();

        assertThat(sources(json)).extracting(source -> source.get("index")).containsExactly("Proxy");
        assertThat(String.valueOf(json.get("notes"))).contains("Read the attached dashboard's sources (Proxy), as "
                                                               + "the call named no sources.");
        assertThat(fixtures.aggregates().ran()).allSatisfy(query -> assertThat(query.source().filter()).isNull());
    }

    @Test
    void withATableAndADashboardAttachedTheTableIsRead() {
        final DocRef other = new DocRef(ElasticIndexDoc.TYPE, "other-uuid", "Other");
        final ExpressionOperator onWs1 = ExpressionOperator.builder()
                .addTerm(ExpressionTerm.builder().field("host.name").condition(Condition.EQUALS).value("ws-1").build())
                .build();
        tool.setAttachedSources(new AttachedFixture(CHAT, dataSourceAccess).dashboard(other)
                .table(CompareFixtures.PROXY, onWs1, null, null).sources());

        final Map<String, Object> json = tool.execute(call(arguments()), chat()).structuredContent();

        assertThat(sources(json)).extracting(source -> source.get("index")).containsExactly("Proxy");
        assertThat(fixtures.aggregates().ran()).isNotEmpty().allSatisfy(query ->
                assertThat(query.source().filter()).isEqualTo(onWs1));
    }

    @Test
    void anAttachedTableOfALuceneIndexIsSaidAndTheUsualSourcesRead() {
        final DocRef lucene = new DocRef(LuceneIndexDoc.TYPE, "lucene-uuid", "Old events");
        tool.setAttachedSources(new AttachedFixture(CHAT, dataSourceAccess).table(lucene, null, null, null)
                .sources());

        final Map<String, Object> json = tool.execute(call(arguments()), chat()).structuredContent();

        assertThat(sources(json)).extracting(source -> source.get("index")).containsExactly("Proxy");
        assertThat(String.valueOf(json.get("notes"))).contains("The attached table's data source, Old events "
                                                               + "(Index), isn't one this tool can read under the "
                                                               + "table's query, so its usual sources were used.");
    }

    private Map<String, Object> arguments() {
        final Map<String, Object> arguments = new LinkedHashMap<>();
        arguments.put(CompareActivityTool.PERSON_ARG, "p1");
        arguments.put(CompareActivityTool.WINDOW_FROM_ARG, WINDOW_FROM.toString());
        // A date alone is included: the window's last day is the day before WINDOW_TO.
        arguments.put(CompareActivityTool.WINDOW_TO_ARG, WINDOW_TO.minusDays(1).toString());
        arguments.put(CompareActivityTool.BASELINE_FROM_ARG, FROM.toString());
        arguments.put("time_zone", ZONE.getId());
        return arguments;
    }

    private Map<String, Object> byDay() {
        final Map<String, Object> arguments = arguments();
        arguments.put(CompareActivityTool.UNIT_ARG, "day");
        return arguments;
    }

    // The baseline's and window's first and last days for a call given these bounds.
    @SuppressWarnings("unchecked")
    private List<String> periods(final Map<String, Object> bounds) {
        final Map<String, Object> arguments = new LinkedHashMap<>();
        arguments.put(CompareActivityTool.PERSON_ARG, "p1");
        arguments.put("time_zone", ZONE.getId());
        arguments.putAll(bounds);
        final Map<String, Object> json = json(mcp(), arguments);
        final Map<String, Object> baseline = (Map<String, Object>) json.get("baseline");
        final Map<String, Object> window = (Map<String, Object>) json.get("window");
        return List.of(String.valueOf(baseline.get("from")), String.valueOf(baseline.get("to")),
                String.valueOf(window.get("from")), String.valueOf(window.get("to")));
    }

    private String error(final Map<String, Object> arguments) {
        final ToolResult result = tool.execute(call(arguments), mcp());
        assertThat(result.isError()).as(result.text()).isTrue();
        return result.text();
    }

    @SuppressWarnings("unchecked")
    private Map<String, Object> json(final ToolCallContext context, final Map<String, Object> arguments) {
        final ToolResult result = tool.execute(call(arguments), context);
        assertThat(result.isError()).as(result.text()).isFalse();
        return JsonUtil.readValue(result.text(), Map.class);
    }

    @SuppressWarnings("unchecked")
    private static List<Map<String, Object>> list(final Map<String, Object> json, final String key) {
        return (List<Map<String, Object>>) json.get(key);
    }

    private static List<Map<String, Object>> sources(final Map<String, Object> json) {
        return list(json, "sources");
    }

    private static ToolCall call(final Map<String, Object> arguments) {
        return ToolCalls.call(ToolName.COMPARE_ACTIVITY.id(), JsonUtil.writeValueAsString(arguments, false));
    }

    private ToolCallContext mcp() {
        return mcp(ModelSideCalls.NONE);
    }

    private ToolCallContext mcp(final ModelSideCalls sideCalls) {
        return ToolCallContext.builder(new ToolSession(ToolSession.Kind.MCP, "mcp-1",
                        new ToolCaller(ToolCaller.Kind.EXTERNAL_CLIENT, "A client")))
                .workspace(new SessionWorkspace(files.workspace(), CHAT))
                .userQuestions(UserQuestions.NONE)
                .limits(SessionLimits.lookedUp(AiWorkspaceConfig::new))
                .sideCalls(sideCalls)
                .build();
    }

    private ToolCallContext chat() {
        return chat(UserQuestions.NONE);
    }

    private ToolCallContext chat(final UserQuestions questions) {
        return ToolCallContext.builder(ToolSession.chat(CHAT))
                .workspace(new SessionWorkspace(files.workspace(), CHAT))
                .userQuestions(questions)
                .limits(SessionLimits.lookedUp(AiWorkspaceConfig::new))
                .build();
    }
}
