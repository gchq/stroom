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
import stroom.ai.impl.AiAuditLog;
import stroom.ai.impl.AiWorkspaceConfig;
import stroom.ai.impl.FakeTabWorkspace;
import stroom.ai.impl.tools.FormAnswers;
import stroom.ai.impl.tools.ModelSideCalls;
import stroom.ai.impl.tools.SessionLimits;
import stroom.ai.impl.tools.ToolCall;
import stroom.ai.impl.tools.ToolCallContext;
import stroom.ai.impl.tools.ToolCaller;
import stroom.ai.impl.tools.ToolCalls;
import stroom.ai.impl.tools.ToolResult;
import stroom.ai.impl.tools.ToolRunContext;
import stroom.ai.impl.tools.ToolSession;
import stroom.ai.impl.tools.ToolStoppedException;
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
import stroom.ai.impl.tools.sequence.InMemoryKeyStreams;
import stroom.ai.impl.tools.streams.StreamProvenance;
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

import io.modelcontextprotocol.spec.McpSchema.ElicitResult;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.mockito.Mockito;

import java.nio.file.Path;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.BooleanSupplier;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/// compare_activity's population screen (`scope: population`) over events held in memory: everyone scored from
/// aggregates with the person a group of each, ranked; `where`, `rare` (the threshold, new values, CDN noise, the
/// fields offered without it), per-person exceptions, re-baselining and peers.
@SuppressWarnings("unchecked")
class TestCompareActivityScreen {

    private static final int CHAT = 7;
    private static final ZoneId ZONE = ZoneId.of("Australia/Sydney");
    private static final LocalDate FROM = LocalDate.of(2026, 1, 5);
    private static final LocalDate WINDOW_FROM = LocalDate.of(2026, 5, 4);
    private static final LocalDate WINDOW_TO = LocalDate.of(2026, 6, 1);
    private static final LocalDate STEP = LocalDate.of(2026, 5, 11);
    private static final List<LocalDate> NIGHTS = List.of(LocalDate.of(2026, 5, 13), LocalDate.of(2026, 5, 20),
            LocalDate.of(2026, 5, 27));
    private static final String DOMAIN = "destination.domain";

    @TempDir
    Path tempDir;

    private final DataSourceAccess dataSourceAccess = Mockito.mock(DataSourceAccess.class);
    private final QueryService queryService = Mockito.mock(QueryService.class);
    private final AgentInstructions agentInstructions = Mockito.mock(AgentInstructions.class);
    private final TimelineEventXml eventXml = Mockito.mock(TimelineEventXml.class);
    private final List<QueryField> fields = new ArrayList<>(List.of(QueryField.createDate("@timestamp"),
            QueryField.createKeyword("user.id"), QueryField.createKeyword("host.name"),
            QueryField.createKeyword(DOMAIN), QueryField.createKeyword("process.name"),
            QueryField.createId("StreamId"), QueryField.createId("EventId")));
    private FakeTabWorkspace files;
    private CompareFixtures fixtures;
    private final Map<DocRef, String> emptyIndexes = new LinkedHashMap<>();
    private CompareActivityTool tool;

    @BeforeEach
    void setUp() {
        files = new FakeTabWorkspace(tempDir);
        fixtures = new CompareFixtures(ZONE);
        final DocRef proxy = CompareFixtures.PROXY;
        Mockito.when(dataSourceAccess.listUsable()).thenReturn(List.of(proxy));
        Mockito.when(dataSourceAccess.find(Mockito.anyString())).thenReturn(List.of(proxy));
        Mockito.when(dataSourceAccess.timeField(proxy)).thenReturn(Optional.of(QueryField.createDate("@timestamp")));
        Mockito.when(queryService.findFields(Mockito.any(FindFieldCriteria.class))).thenAnswer(invocation ->
                new ResultPage<>(fields));
        Mockito.when(agentInstructions.fieldsRuled(Mockito.any(), Mockito.any())).thenReturn(Map.of(
                InstructionRules.PERSON_FIELD, new FieldRule(List.of("user.id"), "/Security"),
                InstructionRules.HOST_FIELD, new FieldRule(List.of("host.name"), "/Security")));
        final TimelineFields timelineFields = new TimelineFields(agentInstructions, dataSourceAccess,
                Optional.empty(), () -> Mockito.mock(DataSourceDocumentation.class));
        tool = new CompareActivityTool(files.workspace(), dataSourceAccess, () -> queryService,
                fixtures.aggregates(), timelineFields, new PeerGroups(eventXml), Mockito.mock(AiAuditLog.class),
                Mockito.mock(StreamProvenance.class), IndexDataChecks.holding(emptyIndexes));

        for (int i = 0; i < 10; i++) {
            fixtures.workdays("other" + i, FROM, WINDOW_TO, 9, 17, date -> 5, date -> Map.of("host.name", "h",
                    DOMAIN, "intranet.corp.example"));
        }
        // Four times their events from STEP, in the window.
        fixtures.workdays("riser", FROM, WINDOW_TO, 9, 17, date -> date.isBefore(STEP)
                ? 5
                : 20, date -> Map.of("host.name", "ws-1", DOMAIN, date.isBefore(STEP)
                ? "intranet.corp.example"
                : "mydrive.personal-cloud.example"));
        // Late at night on three days in the window.
        fixtures.workdays("nightowl", FROM, WINDOW_TO, 9, 17, date -> 5, date -> Map.of("host.name", "h",
                DOMAIN, "intranet.corp.example"));
        NIGHTS.forEach(night -> fixtures.hours("nightowl", night, 23, 24, 3, Map.of("host.name", "h")));
    }

    // Each test's events let go once it ends: Mockito's inline mocks otherwise keep each test's mocks, and through
    // their answers the test's tens of thousands of events, to the end of the class, filling the heap.
    @AfterEach
    void releaseTheEvents() {
        Mockito.framework().clearInlineMocks();
    }

    @Test
    void everyoneIsScoredFromAggregatesOfEveryoneAndRanked() {
        final Map<String, Object> json = json(mcp(), arguments());

        assertThat(json).containsEntry("scope", "population").containsEntry("population", 12)
                .containsEntry("note", ScreenResult.INDICATORS);
        assertThat(people(json)).containsExactlyInAnyOrder("riser", "nightowl");
        assertThat(json.get("others_scored")).isEqualTo(10);
        assertThat((List<Map<String, Object>>) ranked(json).getFirst().get("findings")).isNotEmpty()
                .allSatisfy(finding -> assertThat(finding).containsKeys("evidence", "alternative"));
        assertThat(ranked(json)).filteredOn(person -> "nightowl".equals(person.get("person")))
                .singleElement().satisfies(person -> assertThat(String.valueOf(person.get("findings")))
                        .contains("Last activity of the day 23:"));
        // Never a query a person: the person field is a group, never a filter; everyone's aggregates by person
        // read in pages, in person order.
        assertThat(read()).isNotEmpty().allSatisfy(query ->
                assertThat(query.filters()).doesNotContainKey("user.id"));
        assertThat(fixtures.aggregates().paged()).filteredOn(query -> query.bucket() == AggregateQuery.Bucket.DAY
                                                                      && query.groups().equals(List.of("user.id")))
                .isNotEmpty();
        assertThat(fixtures.aggregates().paged()).allSatisfy(query ->
                assertThat(query.groups().getFirst()).isEqualTo("user.id"));
        assertThat((List<String>) json.get("files")).contains("/outputs/compare/population/people-ranked.csv",
                "/outputs/compare/population/baseline-departures.csv");
        assertThat(files.content("/outputs/compare/population/people-ranked.csv").orElseThrow())
                .startsWith("rank,person,score,findings,sources,top_finding")
                .contains(",other0,0,0,");
        assertThat(files.content("/outputs/compare/population/baseline-departures.csv").orElseThrow().lines()
                .findFirst().orElseThrow()).isEqualTo("person,rank,source,kind,feature,window,baseline,value,score,"
                                                      + "ranked,source_wide,evidence,alternative,workings");
        // Each ranked person's score is the sum of the features making it, which the result names; each finding's
        // workings (its baseline, median, MAD, threshold and guards) in its row and the JSON, not the chat's text.
        assertThat(ranked(json)).allSatisfy(person -> {
            final List<Map<String, Object>> from = (List<Map<String, Object>>) person.get("score_from");
            assertThat(from).isNotEmpty().hasSizeLessThanOrEqualTo(PopulationScreen.RANKED_FINDINGS);
            assertThat(from.stream().mapToDouble(one -> ((Number) one.get("score")).doubleValue()).sum())
                    .isCloseTo(((Number) person.get("score")).doubleValue(), org.assertj.core.data.Offset.offset(
                            0.05));
        });
        assertThat(ranked(json)).filteredOn(person -> "nightowl".equals(person.get("person"))).singleElement()
                .satisfies(person -> assertThat((List<Map<String, Object>>) person.get("findings"))
                        .filteredOn(finding -> "last_activity".equals(finding.get("feature"))).first()
                        .satisfies(finding -> {
                            final Map<String, Object> workings = (Map<String, Object>) finding.get("workings");
                            assertThat(workings).containsKeys("baseline", "baseline_values", "median", "mad",
                                    "spread", "robust_z").containsEntry("threshold", ActivityScoring.Z_THRESHOLD);
                            assertThat((List<Map<String, Object>>) workings.get("guards")).extracting(guard ->
                                    guard.get("guard")).contains("days scored", "least time change",
                                    ActivityScoring.SOURCE_WIDE);
                        }));
        assertThat(files.content("/outputs/compare/population/people-ranked.csv").orElseThrow().lines().findFirst()
                .orElseThrow()).endsWith(",top_finding,score_from");
        assertThat(String.valueOf(json.get("next_step"))).startsWith("Next: compare_activity with person ");
        assertThat(String.valueOf(json.get("notes"))).contains("Screened 12 people in 1 source(s)")
                .contains("never a query a person")
                .doesNotContain("row limit");
        // No rare field: the fields that could be screened for one (none here has many values).
        assertThat(json).doesNotContainKey("rare");
    }

    @Test
    void byLogonIdASharedAccountAndAnOrphanPrivilegedAccountAreFindingsOfTheirOwn() {
        byLogonId();
        fixtures.workdays("alpha", FROM, WINDOW_TO, 9, 17, date -> 5, date -> Map.of("host.name", "ws-a"));
        fixtures.workdays("beta", FROM, WINDOW_TO, 9, 17, date -> 5, date -> Map.of("host.name", "ws-b"));
        // A duty account used from both their hosts the same days in the window.
        fixtures.workdays("duty", WINDOW_FROM, WINDOW_TO, 12, 13, date -> 1, date -> Map.of("host.name", "ws-a"));
        fixtures.workdays("duty", WINDOW_FROM, WINDOW_TO, 14, 15, date -> 1, date -> Map.of("host.name", "ws-b"));
        // An admin account of no one screened, and their own admin account.
        fixtures.workdays("gone_a", FROM, WINDOW_TO, 22, 23, date -> 1, date -> Map.of("host.name", "srv-9"));
        fixtures.workdays("alpha_a", FROM, WINDOW_TO, 10, 11, date -> 1, date -> Map.of("host.name", "srv-9"));
        fixtures.aggregates().source(CompareFixtures.PROXY.getUuid()).forEach(event ->
                event.put("user.name", event.get("user.id")));

        json(mcp(), arguments());

        final String findings = files.content("/outputs/compare/population/" + CompareActivityTool.FINDINGS_FILE)
                .orElseThrow();
        assertThat(findings.lines().filter(line -> line.contains(ScreenAccounts.SHARED)).toList()).singleElement()
                .asString().startsWith("duty,").contains("Used on the same day from the hosts of 2 people (alpha, "
                                                         + "beta)");
        assertThat(findings.lines().filter(line -> line.contains(ScreenAccounts.ORPHAN)).toList()).singleElement()
                .asString().startsWith("gone_a,").contains("its owner gone wasn't seen in the screen's period")
                .contains("last used on 2026-05-29");
        // The accounts were read by one aggregate of the window, by host and day.
        assertThat(fixtures.aggregates().ran()).anySatisfy(query -> assertThat(query.groups())
                .containsExactly("user.name", "host.name"));
    }

    @Test
    void anAccountANeverLineNamesIsLeftOutOfThePeopleRankedCountedAndStillFoundShared() {
        byLogonId();
        fixtures.workdays("alpha", FROM, WINDOW_TO, 9, 17, date -> 5, date -> Map.of("host.name", "ws-a"));
        fixtures.workdays("beta", FROM, WINDOW_TO, 9, 17, date -> 5, date -> Map.of("host.name", "ws-b"));
        // A sync service's account on both their hosts the same days, its volume rising in the window; a web
        // service's on a server of its own: never a person, so neither ranked, nor an orphan.
        fixtures.workdays("svc_sync", FROM, WINDOW_TO, 12, 13, date -> date.isBefore(STEP)
                ? 2
                : 20, date -> Map.of("host.name", "ws-a"));
        fixtures.workdays("svc_sync", WINDOW_FROM, WINDOW_TO, 14, 15, date -> 1, date -> Map.of("host.name",
                "ws-b"));
        fixtures.workdays("svc_web", FROM, WINDOW_TO, 0, 23, date -> 3, date -> Map.of("host.name", "srv-7"));
        fixtures.aggregates().source(CompareFixtures.PROXY.getUuid()).forEach(event ->
                event.put("user.name", event.get("user.id")));

        final Map<String, Object> json = json(mcp(), arguments());

        assertThat(people(json)).doesNotContain("svc_sync", "svc_web").contains("riser");
        assertThat(json).containsEntry("population", 14);
        // Its shared use is a finding of its own, ranked with the other accounts, apart from the people.
        assertThat((List<Map<String, Object>>) json.get("accounts_ranked")).singleElement()
                .satisfies(account -> assertThat(account).containsEntry("account", "svc_sync"));
        assertThat(String.valueOf(json.get("notes"))).contains("Proxy: 2 account(s) a never: line names (a "
                                                               + "service's, shared, scanner or machine account) "
                                                               + "left out of the people ranked: svc_sync, svc_web. "
                                                               + "Still checked for shared use; screen_accounts: "
                                                               + "true screens them");
        final String findings = files.content("/outputs/compare/population/" + CompareActivityTool.FINDINGS_FILE)
                .orElseThrow();
        assertThat(findings.lines().filter(line -> line.contains(ScreenAccounts.SHARED)).toList()).singleElement()
                .asString().startsWith("svc_sync,");
        assertThat(findings).doesNotContain(ScreenAccounts.ORPHAN).doesNotContain("svc_web");
        assertThat(files.content("/outputs/compare/population/" + ScreenResult.PEOPLE_FILE).orElseThrow())
                .doesNotContain("svc_");
    }

    @Test
    void accountsAskedForAreScreenedAgainstTheirOwnBaselinesRankedApartAndMoreShapesOfferANeverLine() {
        byLogonId();
        // A build bot whose volume rises in the window as the riser's does.
        fixtures.workdays("bot-7", FROM, WINDOW_TO, 0, 23, date -> date.isBefore(STEP)
                ? 5
                : 20, date -> Map.of("host.name", "build-1"));
        fixtures.workdays("svc_web", FROM, WINDOW_TO, 0, 23, date -> 3, date -> Map.of("host.name", "srv-7"));
        fixtures.aggregates().source(CompareFixtures.PROXY.getUuid()).forEach(event ->
                event.put("user.name", event.get("user.id")));
        final Map<String, Object> arguments = arguments();
        arguments.put(CompareActivityTool.LEAVE_OUT_ACCOUNTS_ARG, List.of("bot-*"));
        arguments.put(CompareActivityTool.SCREEN_ACCOUNTS_ARG, true);

        final Map<String, Object> json = json(mcp(), arguments);

        // Ranked apart: never among the people, whose population they aren't.
        assertThat(people(json)).doesNotContain("bot-7", "svc_web").contains("riser");
        assertThat(json).containsEntry("population", 12)
                .containsEntry("account_lines_to_offer", List.of("- never: bot-*"));
        assertThat((List<Map<String, Object>>) json.get("accounts_ranked")).singleElement().satisfies(account -> {
            assertThat(account).containsEntry("rank", 1).containsEntry("account", "bot-7");
            assertThat((List<?>) account.get("findings")).isNotEmpty();
        });
        assertThat(String.valueOf(json.get("notes"))).contains("Proxy: 2 account(s) a never: line names screened "
                                                               + "apart from the people, each against its own "
                                                               + "baseline (screen_accounts).");
        assertThat(files.content("/outputs/compare/population/" + CompareActivityTool.FINDINGS_FILE).orElseThrow()
                .lines().filter(line -> line.startsWith("bot-7,")).toList()).isNotEmpty()
                .allSatisfy(line -> assertThat(line).startsWith("bot-7," + ScreenResult.ACCOUNT_RANK + "1,"));
        final String markdown = tool.execute(call(arguments), chat()).text();
        assertThat(markdown).contains("**Service and machine accounts** (a never: line's, ranked apart from the "
                                      + "people: 1 of 2 with any finding)")
                .contains("1. bot-7 (score ").contains("- `- never: bot-*`");
    }

    @Test
    void theScreensDefaultIndexesHoldingNoDocumentsInThePeriodAreLeftOutWithWhy() {
        final DocRef emptyElastic = new DocRef(ElasticIndexDoc.TYPE, "empty-uuid", "Empty");
        final DocRef emptyLucene = new DocRef(LuceneIndexDoc.TYPE, "lucene-uuid", "Old events");
        Mockito.when(dataSourceAccess.listUsable()).thenReturn(List.of(CompareFixtures.PROXY, emptyElastic,
                emptyLucene));
        emptyIndexes.put(emptyElastic, IndexDataCheck.NO_DOCUMENTS_IN_PERIOD);
        emptyIndexes.put(emptyLucene, IndexDataCheck.NO_SHARDS);

        final Map<String, Object> json = json(mcp(), arguments());

        assertThat(people(json)).containsExactlyInAnyOrder("riser", "nightowl");
        final List<Map<String, Object>> sources = (List<Map<String, Object>>) json.get("sources");
        assertThat(sources).extracting(source -> source.get("left_out"))
                .containsExactly(null, IndexDataCheck.NO_DOCUMENTS_IN_PERIOD, IndexDataCheck.NO_SHARDS);
    }

    @Test
    void theScreenReadsIndexesOverTheSameIndicesOnce() {
        final DocRef same = new DocRef(ElasticIndexDoc.TYPE, "same-uuid", "Proxy again");
        Mockito.when(dataSourceAccess.listUsable()).thenReturn(List.of(CompareFixtures.PROXY, same));
        final ElasticIndexResolver resolver = Mockito.mock(ElasticIndexResolver.class);
        Mockito.when(resolver.resolve(Mockito.any())).thenReturn(ElasticIndexResolver.Resolved.of("c1",
                List.of("proxy-1")));
        tool.setIndexResolver(() -> resolver);

        final Map<String, Object> json = json(mcp(), arguments());

        assertThat(people(json)).containsExactlyInAnyOrder("riser", "nightowl");
        final List<Map<String, Object>> sources = (List<Map<String, Object>>) json.get("sources");
        assertThat(sources).extracting(source -> source.get("left_out"))
                .containsExactly(null, "the same indices as Proxy, read once there");
    }

    @Test
    void inAChatTheScreenIsMarkdown() {
        final ToolResult result = tool.execute(call(arguments()), chat());

        assertThat(result.isError()).as(result.text()).isFalse();
        assertThat(result.text()).contains("(population screen): 12 people")
                .contains(ScreenResult.INDICATORS)
                .contains("**Ranked** (2 of 12 with any finding)")
                .contains("Alternatively: ")
                .contains("10 others scored.")
                .contains("Next: compare_activity with person ");
    }

    @Test
    void whereLimitsTheEventsScreened() {
        final Map<String, Object> arguments = arguments();
        arguments.put(CompareActivityTool.WHERE_ARG, List.of(Map.of("field", "host.name", "value", "ws-1")));

        final Map<String, Object> json = json(mcp(), arguments);

        assertThat(json.get("population")).isEqualTo(1);
        assertThat(json.get("where")).isEqualTo(List.of("host.name = ws-1"));
        // Everyone's volume a day stays unfiltered (coverage); the rest are filtered.
        assertThat(read()).filteredOn(query -> query.groups().contains("user.id"))
                .isNotEmpty()
                .allSatisfy(query -> assertThat(query.filters()).containsEntry("host.name", List.of("ws-1")));
        assertThat((List<String>) json.get("files")).first().asString().startsWith(
                "/outputs/compare/population/host.name_ws-1/");

        final Map<String, Object> in = arguments();
        in.put(CompareActivityTool.WHERE_ARG, List.of(Map.of("field", "host.name", "condition", "in", "value",
                "ws-1, h")));
        assertThat(json(mcp(), in).get("population")).isEqualTo(12);
    }

    @Test
    void whereIsCheckedAndASourceWithoutItsFieldLeftOut() {
        final Map<String, Object> missing = arguments();
        missing.put(CompareActivityTool.WHERE_ARG, List.of(Map.of("field", "process.command_line", "value", "x")));
        assertThat(error(missing)).contains("No source can be screened")
                .contains("it has no field process.command_line (where)");

        final Map<String, Object> contains = arguments();
        contains.put(CompareActivityTool.WHERE_ARG, List.of(Map.of("field", "host.name", "condition", "CONTAINS",
                "value", "ws")));
        assertThat(error(contains)).contains("takes EQUALS (an exact value) or IN");

        final Map<String, Object> noValue = arguments();
        noValue.put(CompareActivityTool.WHERE_ARG, List.of(Map.of("field", "host.name")));
        assertThat(error(noValue)).contains("give host.name a value");

        final Map<String, Object> shape = arguments();
        shape.put(CompareActivityTool.WHERE_ARG, "host.name = ws-1");
        assertThat(error(shape)).contains("must be a list of");

        assertThat(CompareActivityTool.conditions(List.of(Map.of("field", "a", "value", "1"),
                Map.of("field", "b", "condition", "IN", "value", "x, y,,x")))).extracting(
                CompareActivityTool.Condition::text).containsExactly("a = 1", "b in (x, y)");
        assertThat(CompareActivityTool.conditions(null)).isEmpty();
        assertThat(CompareActivityTool.conditions("[{\"field\": \"a\", \"value\": \"1\"}]")).hasSize(1);
    }

    @Test
    void aWindowOverAllTheDataLeavesNoBaselineAndIsRefused() {
        // Eval case 111 (Haiku, 2026-11-26): the window was every month the data covers, so everyone was ranked
        // against an empty baseline.
        final Map<String, Object> whole = arguments();
        whole.put(CompareActivityTool.WINDOW_FROM_ARG, FROM.toString());
        whole.remove(CompareActivityTool.BASELINE_FROM_ARG);

        assertThat(error(whole)).contains("The baseline")
                .contains("holds no events in any source")
                .contains("the first is on " + FROM)
                .contains("baseline_from=" + FROM)
                .contains("Nothing was ranked");
    }

    @Test
    void aScreenIsOfEveryoneAndWhereAndRareAreForAScreen() {
        final Map<String, Object> withPerson = arguments();
        withPerson.put(CompareActivityTool.PERSON_ARG, "riser");
        assertThat(error(withPerson)).contains("screens everyone in the sources: give no person");

        final Map<String, Object> oneWithWhere = arguments();
        oneWithWhere.remove(CompareActivityTool.SCOPE_ARG);
        oneWithWhere.put(CompareActivityTool.PERSON_ARG, "riser");
        oneWithWhere.put(CompareActivityTool.RARE_ARG, DOMAIN);
        assertThat(error(oneWithWhere)).contains("where and rare are for scope: population");

        final Map<String, Object> unknown = arguments();
        unknown.put(CompareActivityTool.SCOPE_ARG, "team");
        assertThat(error(unknown)).contains("scope must be person or population, not 'team'");
    }

    @Test
    void rareValuesAreThoseFewHoldAndNewForThePersonRankedFirst() {
        // Three people hold one domain all along (rare: 3 of 12), four another (not rare).
        for (int i = 0; i < 4; i++) {
            final String domain = i < 3
                    ? "three.partner.example"
                    : "four.partner.example";
            fixtures.workdays("other" + i, FROM, WINDOW_TO, 12, 13, date -> 1, date -> Map.of("host.name", "h",
                    DOMAIN, domain));
        }
        for (int i = 4; i < 7; i++) {
            fixtures.workdays("other" + i, FROM, WINDOW_TO, 12, 13, date -> 1, date -> Map.of("host.name", "h",
                    DOMAIN, "four.partner.example"));
        }
        final Map<String, Object> arguments = arguments();
        arguments.put(CompareActivityTool.RARE_ARG, DOMAIN);

        final Map<String, Object> json = json(mcp(), arguments);

        final Map<String, Object> rare = ((List<Map<String, Object>>) json.get("rare")).getFirst();
        assertThat(rare).containsEntry("field", DOMAIN).containsEntry("threshold", 3).containsEntry("population", 12);
        final List<Map<String, Object>> values = (List<Map<String, Object>>) rare.get("values");
        assertThat(values).extracting(value -> value.get("value"))
                .containsExactly("mydrive.personal-cloud.example", "three.partner.example");
        assertThat(values.getFirst()).containsEntry("people", 1).containsEntry("new_for", List.of("riser"));
        assertThat(values.get(1)).containsEntry("people", 3).containsEntry("new_for", List.of());
        assertThat(ranked(json)).filteredOn(person -> "riser".equals(person.get("person"))).singleElement()
                .satisfies(person -> assertThat(files.content("/outputs/compare/population/baseline-departures.csv")
                        .orElseThrow()).contains("riser,").contains(",rare,rare:destination.domain,"));
        assertThat(files.content("/outputs/compare/population/rare-values.csv").orElseThrow())
                .startsWith("source,field,value,people,events,first,last,holders,new_for")
                .contains("mydrive.personal-cloud.example,1,");
    }

    @Test
    void withoutRareTheFieldsWithManyValuesAreOffered() {
        for (int i = 0; i < 25; i++) {
            final String site = "site" + i + ".example";
            fixtures.hours("other0", WINDOW_FROM.plusDays(1), 10, 11, 1, Map.of("host.name", "h", DOMAIN, site));
        }

        final Map<String, Object> json = json(mcp(), arguments());

        assertThat((List<Map<String, Object>>) json.get("rare_fields")).singleElement().satisfies(field ->
                assertThat(field).containsEntry("field", DOMAIN).containsEntry("index", "Proxy"));
    }

    @Test
    void aServicesRareSubdomainsAreCdnNoiseWithTheFieldThatGroupsThem() {
        fields.add(QueryField.createKeyword("destination.registered_domain"));
        for (int i = 0; i < 6; i++) {
            fixtures.hours("other" + i, WINDOW_FROM.plusDays(2), 10, 11, 1, Map.of("host.name", "h", DOMAIN,
                    "e" + i + "x.cdn-edge.example"));
        }
        final Map<String, Object> arguments = arguments();
        arguments.put(CompareActivityTool.RARE_ARG, DOMAIN);

        final Map<String, Object> json = json(mcp(), arguments);

        final Map<String, Object> rare = ((List<Map<String, Object>>) json.get("rare")).getFirst();
        assertThat(String.valueOf(rare.get("values"))).doesNotContain("cdn-edge")
                .contains("mydrive.personal-cloud.example");
        assertThat(String.valueOf(rare.get("note"))).contains("CDN noise").contains("cdn-edge.example (6)")
                .contains("rare=destination.registered_domain");
    }

    @Test
    void aPersonsOwnExceptionIsntScoredAndOthersArent() {
        final Map<String, Object> arguments = arguments();
        arguments.put(CompareActivityTool.EXCEPTIONS_ARG, List.of("riser 2026-05-04..2026-05-31: an approved "
                                                                  + "migration"));

        final Map<String, Object> json = json(mcp(), arguments);

        assertThat(people(json)).contains("nightowl").doesNotContain("riser");
        assertThat(CompareActivityTool.PersonDates.read(List.of("2026-04-06..2026-04-10", "p1: 2026-05-01"),
                List.of("p2 2026-05-11..2026-05-15: reason")).leaveOf()).containsOnlyKeys("p1");
    }

    @Test
    void aLastingChangeMonthsBeforeTheWindowIsTheirNewNormal() {
        fixtures.workdays("mover", FROM, WINDOW_TO, 9, 17, date -> date.isBefore(LocalDate.of(2026, 2, 16))
                ? 5
                : 15, date -> Map.of("host.name", "h"));

        final Map<String, Object> json = json(mcp(), arguments());

        assertThat(people(json)).doesNotContain("mover");
        assertThat(String.valueOf(json.get("notes"))).contains("re-baselined").contains("mover from 2026-02-");
    }

    @Test
    void peersComeFromAnIndexedGroupFieldAndAreCompared() {
        fields.add(QueryField.createKeyword("org"));
        fixtures.aggregates().source(CompareFixtures.PROXY.getUuid()).forEach(event -> event.put("org", "Finance"));
        final Map<String, Object> arguments = arguments();
        arguments.put(CompareActivityTool.PEER_FIELD_ARG, "org");

        final Map<String, Object> json = json(mcp(), arguments);

        // Never the Events XML: the group is the indexed field's.
        Mockito.verifyNoInteractions(eventXml);
        assertThat(files.content("/outputs/compare/population/baseline-departures.csv").orElseThrow())
                .contains("riser,").contains(",peers,events_vs_peers,");
        assertThat(String.valueOf(json.get("notes"))).contains("peers from org: 12 people in 1 group(s)")
                .contains("a sample of their org group");
    }

    @Test
    void peersWithoutAGroupFieldAreSaidAndLeftOut() {
        final Map<String, Object> arguments = arguments();
        arguments.put(CompareActivityTool.PEERS_ARG, true);

        final Map<String, Object> json = json(mcp(), arguments);

        Mockito.verifyNoInteractions(eventXml);
        assertThat(String.valueOf(json.get("notes"))).contains("A screen's peers come only from an indexed group "
                                                               + "field: give peer_field");
        assertThat(files.content("/outputs/compare/population/baseline-departures.csv").orElseThrow())
                .doesNotContain(",peers,");
    }

    @Test
    void whatAScreenDoesntReadIsSaid() {
        final Map<String, Object> arguments = arguments();
        arguments.put(CompareActivityTool.INCLUDE_TARGETS_ARG, true);
        arguments.put(CompareActivityTool.ACCESS_FIELD_ARG, "host.name");

        final String notes = String.valueOf(json(mcp(), arguments).get("notes"));

        assertThat(notes).contains("include_targets isn't read in a screen")
                .contains("access_field isn't read in a screen");
    }

    @Test
    void aStopFromTheChatWhileThePeopleAreScoredSaysHowFarItGotAndRanksNoOne() {
        // The run's Stop, set part way through scoring the people (seen inside a person's scoring).
        final AtomicInteger inScoring = new AtomicInteger();
        final BooleanSupplier stop = () -> scoring() && inScoring.incrementAndGet() > 50;

        assertThatThrownBy(() -> tool.execute(call(arguments()), chatStopping(stop)))
                .isInstanceOf(ToolStoppedException.class)
                .hasMessageMatching("The population screen stopped after scoring \\d+ of 12 people in Proxy, as "
                                    + "their pages were read: nothing was ranked, as a ranking of some of the people "
                                    + "isn't the screen's\\. The pages already read are kept \\(/outputs/compare/"
                                    + "population/pages/, with the aggregates of everyone in /outputs/compare/"
                                    + "population/aggregates-cache\\.json\\), so a re-run resumes from them\\.");
        // It stopped inside the scoring, promptly: once seen, the stop isn't asked again.
        assertThat(inScoring.get()).isEqualTo(51);
        // Nothing ranked or written as the screen's; the aggregates kept for a re-run.
        assertThat(files.content("/outputs/compare/population/people-ranked.csv")).isEmpty();
        assertThat(files.content("/outputs/compare/population/baseline-departures.csv")).isEmpty();
        assertThat(files.content("/outputs/compare/population/aggregates-cache.json")).isPresent();
        assertThat(files.content("/outputs/compare/population/pages/index.json")).isPresent();
    }

    @Test
    void anMcpCancelWhileThePeopleAreScoredEndsTheScreenAsStoppedToo() {
        // The serving thread interrupted part way through scoring, as an MCP client's cancel interrupts it.
        final AtomicInteger inScoring = new AtomicInteger();
        final BooleanSupplier interrupting = () -> {
            if (scoring() && inScoring.incrementAndGet() == 50) {
                Thread.currentThread().interrupt();
            }
            return false;
        };
        try {
            assertThatThrownBy(() -> tool.execute(call(arguments()), chatStopping(interrupting)))
                    .isInstanceOf(ToolStoppedException.class)
                    .hasMessageContaining("The population screen stopped after scoring ")
                    .hasMessageContaining(" of 12 people in Proxy, as their pages were read: nothing was ranked");
        } finally {
            Thread.interrupted();
        }
        assertThat(inScoring.get()).isEqualTo(50);
        assertThat(files.content("/outputs/compare/population/people-ranked.csv")).isEmpty();
    }

    @Test
    void aStopWhileTheAggregatesAreReadSaysNoOneWasScored() {
        // Stopped before the first aggregate ran: the runner sees the call's stop.
        assertThatThrownBy(() -> tool.execute(call(arguments()), chatStopping(() -> true)))
                .isInstanceOf(ToolStoppedException.class)
                .hasMessageStartingWith("The population screen stopped ")
                .hasMessageContaining("no one was scored or ranked");
        assertThat(files.content("/outputs/compare/population/people-ranked.csv")).isEmpty();
    }

    @Test
    void aScreenReadInSmallPagesRanksAsOneReadWhole() {
        fixtures.aggregates().pageSize(5);

        final Map<String, Object> json = json(mcp(), arguments());

        assertThat(people(json)).containsExactlyInAnyOrder("riser", "nightowl");
        assertThat(json.get("others_scored")).isEqualTo(10);
        // Many pages of each aggregate by person, each in person order.
        assertThat(fixtures.aggregates().paged()).hasSizeGreaterThan(100);
        assertThat(String.valueOf(json.get("notes"))).containsPattern("\\d+ page\\(s\\) read");
    }

    @Test
    void aLargeScreenOverMcpIsRefusedWithItsEstimateUnlessRunAnyway() {
        final String refused = errorIn(mcp(askingPast(5)), arguments());

        assertThat(refused).contains("Not run: the screen is large: about 12 people in 1 source(s) (Proxy 12)")
                .containsPattern("about \\d+ page\\(s\\) of aggregates to read")
                .contains("fewer sources, a shorter window, or a where filter")
                .contains("run_anyway=true");
        // Counted, nothing read.
        assertThat(fixtures.aggregates().paged()).isEmpty();
        assertThat(fixtures.aggregates().ran()).isEmpty();

        final Map<String, Object> arguments = arguments();
        arguments.put(CompareActivityTool.RUN_ANYWAY_ARG, true);
        final Map<String, Object> json = json(mcp(askingPast(5)), arguments);
        assertThat(people(json)).containsExactlyInAnyOrder("riser", "nightowl");
        assertThat(String.valueOf(json.get("notes"))).contains("Screened as run_anyway asked: about 12 people");
    }

    @Test
    void inAChatALargeScreenIsAskedFirstAndTheUserMayNarrowIt() {
        final ScreenForms narrow = new ScreenForms(ScreenEstimate.NARROW);
        final ToolResult narrowed = tool.execute(call(arguments()), chatAsking(narrow, askingPast(5)));

        assertThat(narrowed.isError()).isTrue();
        assertThat(narrowed.text()).contains("The user chose to narrow the screen (about 12 people");
        assertThat(narrow.asked).singleElement().asString().startsWith("This screen reads about 12 people")
                .endsWith("Screen them all, or narrow it first (fewer sources, a shorter window, or a filter)?");
        assertThat(fixtures.aggregates().paged()).isEmpty();

        final ScreenForms screen = new ScreenForms(ScreenEstimate.SCREEN);
        final ToolResult screened = tool.execute(call(arguments()), chatAsking(screen, askingPast(5)));
        assertThat(screened.isError()).as(screened.text()).isFalse();
        assertThat(screened.text()).contains("**Ranked** (2 of 12 with any finding)");
        assertThat(screen.asked).as("every form asked").hasSize(1);
    }

    @Test
    void aSmallScreenIsntAsked() {
        final FormAnswers user = FormAnswers.answering(Map.of(ScreenEstimate.FORM, ScreenEstimate.NARROW));

        final ToolResult result = tool.execute(call(arguments()), chatAsking(user, askingPast(300)));

        assertThat(result.isError()).as(result.text()).isFalse();
        assertThat(user.asked()).isEmpty();
    }

    @Test
    void aStoppedScreenResumesFromThePagesItRead() {
        fixtures.aggregates().pageSize(5);
        final AtomicInteger read = new AtomicInteger();
        final AtomicBoolean stopped = new AtomicBoolean();
        fixtures.aggregates().onPage(() -> {
            if (read.incrementAndGet() == 60) {
                stopped.set(true);
            }
        });
        assertThatThrownBy(() -> tool.execute(call(arguments()), chatStopping(stopped::get)))
                .isInstanceOf(ToolStoppedException.class)
                .hasMessageContaining("as their pages were read: nothing was ranked")
                .hasMessageContaining("so a re-run resumes from them");
        final int firstRun = fixtures.aggregates().paged().size();
        fixtures.aggregates().onPage(() -> {
        });
        fixtures.aggregates().paged().clear();

        final Map<String, Object> json = json(mcp(), arguments());

        assertThat(people(json)).containsExactlyInAnyOrder("riser", "nightowl");
        assertThat(String.valueOf(json.get("notes"))).containsPattern("\\d+ page\\(s\\) read and \\d+ from "
                                                                      + "those kept in /outputs/compare/"
                                                                      + "population/pages/");
        // The pages read before the stop weren't fetched again.
        assertThat(firstRun).isGreaterThanOrEqualTo(59);
        final ToolResult again = tool.execute(call(arguments()), mcp(askingPast(5)));
        assertThat(again.text()).contains("(a re-screen: only the days from " + WINDOW_TO.minusDays(1)
                                          + " are fetched");
    }

    @Test
    void aStopWhileThePeopleAreCountedSaysNothingWasRead() {
        assertThatThrownBy(() -> tool.execute(call(arguments()), chatStopping(() -> calledFrom(
                ScreenEstimate.class.getName()))))
                .isInstanceOf(ToolStoppedException.class)
                .hasMessage("The population screen stopped while it counted the people: nothing was read, and no "
                            + "one was scored or ranked.");
        assertThat(fixtures.aggregates().paged()).isEmpty();
    }

    @Test
    void aStopWhileTheAggregatesOfEveryoneAreReadSaysNoOneWasScored() {
        assertThatThrownBy(() -> tool.execute(call(arguments()), chatStopping(() -> calledFrom(
                CachedAggregates.class.getName()))))
                .isInstanceOf(ToolStoppedException.class)
                .hasMessage("The population screen stopped while its aggregates were read: no one was scored or "
                            + "ranked.");
    }

    @Test
    void aStopWhileThePeopleAreRankedSaysEveryoneWasScoredAndRanksNoOne() {
        assertThatThrownBy(() -> tool.execute(call(arguments()), chatStopping(() -> calledFromMethod("ranked"))))
                .isInstanceOf(ToolStoppedException.class)
                .hasMessageStartingWith("The population screen stopped after scoring everyone (12 people in all)")
                .hasMessageContaining("nothing was ranked");
        assertThat(files.content("/outputs/compare/population/people-ranked.csv")).isEmpty();
    }

    @Test
    void periodsAndConsistencyAreScoredFromEachPersonsEventTypesADay() {
        fields.add(QueryField.createKeyword("event.action"));
        Mockito.when(agentInstructions.fieldsRuled(Mockito.any(), Mockito.any())).thenReturn(Map.of(
                InstructionRules.PERSON_FIELD, new FieldRule(List.of("user.id"), "/Security"),
                InstructionRules.HOST_FIELD, new FieldRule(List.of("host.name"), "/Security"),
                InstructionRules.EVENT_TYPE_FIELD, new FieldRule(List.of("event.action"), "/Security")));
        // On site every working day; a remote session after hours in the baseline, during the day from STEP.
        fixtures.workdays("remote", FROM, WINDOW_TO, 9, 17, date -> 5, date -> Map.of("host.name", "h",
                "event.action", "work"));
        for (LocalDate date = FROM; date.isBefore(WINDOW_TO); date = date.plusDays(1)) {
            if (date.getDayOfWeek().getValue() > 5) {
                continue;
            }
            fixtures.add("remote", at(date, 8, 30), Map.of("host.name", "door", "event.action", "badge_in"));
            fixtures.add("remote", at(date, 17, 30), Map.of("host.name", "door", "event.action", "badge_out"));
            final boolean during = !date.isBefore(STEP);
            fixtures.add("remote", at(date, during ? 10 : 18, 0), Map.of("host.name", "vpn", "event.action",
                    "vpn_connect"));
            fixtures.add("remote", at(date, during ? 15 : 19, 0), Map.of("host.name", "vpn", "event.action",
                    "vpn_disconnect"));
        }
        final Map<String, Object> arguments = arguments();
        arguments.put(CompareActivityTool.TYPE_ROLES_ARG, List.of("work: action", "badge_in: period_start on_site",
                "badge_out: period_end on_site", "vpn_connect: period_start remote_session",
                "vpn_disconnect: period_end remote_session"));

        final Map<String, Object> json = json(mcp(), arguments);

        assertThat(files.content("/outputs/compare/population/baseline-departures.csv").orElseThrow())
                .contains("remote,").contains(",consistency:remote during on site,");
        assertThat(people(json)).contains("remote");
    }

    @Test
    void anEventTypeWithNoRoleIsSaid() {
        fields.add(QueryField.createKeyword("event.action"));
        Mockito.when(agentInstructions.fieldsRuled(Mockito.any(), Mockito.any())).thenReturn(Map.of(
                InstructionRules.PERSON_FIELD, new FieldRule(List.of("user.id"), "/Security"),
                InstructionRules.EVENT_TYPE_FIELD, new FieldRule(List.of("event.action"), "/Security")));
        fixtures.add("other0", at(WINDOW_FROM, 10, 0), Map.of("host.name", "h", "event.action", "mystery"));

        final Map<String, Object> json = json(mcp(), arguments());

        assertThat(String.valueOf(json.get("notes"))).contains("1 event type(s) of the event type field "
                                                               + "event.action have no timeline role")
                .contains(": mystery.");
    }

    @Test
    void aTypeRoleThatCantBeReadIsRefused() {
        final Map<String, Object> arguments = arguments();
        arguments.put(CompareActivityTool.TYPE_ROLES_ARG, List.of("badge_in on_site"));

        assertThat(error(arguments)).contains("type_roles: 'badge_in on_site' isn't 'type: role'");
    }

    // A user answering the screen's form one way, and declining any other form.
    private static final class ScreenForms implements UserQuestions {

        private final String choice;
        private final List<String> asked = new ArrayList<>();

        private ScreenForms(final String choice) {
            this.choice = choice;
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
            asked.add(intro);
            if (asked.size() > 20) {
                throw new IllegalStateException("Asked again and again: " + asked.subList(0, 3));
            }
            return callId.endsWith(ScreenEstimate.FORM)
                    ? new ElicitResult(ElicitResult.Action.ACCEPT, Map.of(ScreenEstimate.FORM, choice))
                    : new ElicitResult(ElicitResult.Action.DECLINE, null);
        }
    }

    @Test
    @SuppressWarnings("unchecked")
    void aScreenUnderASkillsScoringScoresOnlyItsFeaturesWeighsThemAndNamesTheProfile() {
        tool.withSkills((name, context) -> Optional.of(new ScoringProfile.Named("Out of hours", """
                - features: rhythm
                - weight rhythm: 2
                """)));
        final Map<String, Object> arguments = arguments();
        arguments.put(CompareActivityTool.SKILL_ARG, "Out of hours");

        final Map<String, Object> json = json(mcp(), arguments);

        // The riser's rise is volume, breadth and novelty: not scored, so not ranked; the night owl's nights are.
        assertThat(people(json)).containsExactly("nightowl");
        final Map<String, Object> nightowl = ranked(json).getFirst();
        final List<Map<String, Object>> from = (List<Map<String, Object>>) nightowl.get("score_from");
        assertThat(from).isNotEmpty();
        assertThat(from.stream().mapToDouble(one -> ((Number) one.get("score")).doubleValue()).sum())
                .isCloseTo(((Number) nightowl.get("score")).doubleValue(), org.assertj.core.data.Offset.offset(0.05));
        assertThat((List<Map<String, Object>>) nightowl.get("findings")).allSatisfy(finding ->
                assertThat(ScoringProfile.group(String.valueOf(finding.get("feature")))).isEqualTo("rhythm"));
        final Map<String, Object> scoring = (Map<String, Object>) json.get(ScoringProfile.KEY);
        assertThat(scoring).containsEntry("profile", "the skill 'Out of hours'");
        assertThat((List<String>) scoring.get("differs")).contains("weight rhythm 2, not 1");
        assertThat(files.content("/outputs/compare/population/baseline-departures.csv").orElseThrow())
                .doesNotContain(",events,");
    }

    @Test
    @SuppressWarnings("unchecked")
    void aScreenCountsWorkingHoursNotOnTheHourToTheMinuteFromAnAggregateReadInPages() {
        // From the step, the late leaver also works on past 16:30, within 16:00-17:00: by the hour alone inside
        // hours of 09:00-16:30, as the hour starts before 16:30.
        fixtures.workdays("lateleaver", FROM, WINDOW_TO, 9, 17, date -> 5, date -> Map.of("host.name", "h",
                DOMAIN, "intranet.corp.example"));
        for (LocalDate date = STEP; date.isBefore(WINDOW_TO); date = date.plusDays(1)) {
            if (date.getDayOfWeek().getValue() <= 5) {
                fixtures.minutes("lateleaver", date, 16 * 60 + 31, 16 * 60 + 59, 15);
            }
        }
        fixtures.aggregates().pageSize(3);
        tool.withSkills((name, context) -> Optional.of(new ScoringProfile.Named("Late work", """
                - features: rhythm
                - working hours: Mon-Fri 09:00-16:30
                """)));
        final Map<String, Object> arguments = arguments();
        arguments.put(CompareActivityTool.SKILL_ARG, "Late work");

        final Map<String, Object> json = json(mcp(), arguments);

        assertThat(people(json)).contains("lateleaver");
        assertThat(ranked(json)).filteredOn(person -> "lateleaver".equals(person.get("person"))).singleElement()
                .satisfies(person -> assertThat((List<Map<String, Object>>) person.get("findings"))
                        .anySatisfy(finding -> assertThat(finding).containsEntry("feature",
                                ActivityScoring.OUTSIDE_HOURS)));
        // Read in pages by person, as the screen's other aggregates by person are, the times in each request.
        final List<AggregateQuery> within = fixtures.aggregates().paged().stream()
                .filter(query -> query.times() != null)
                .toList();
        assertThat(within).hasSizeGreaterThan(1).allSatisfy(query -> {
            assertThat(query.groups()).containsExactly(CompareFixtures.PERSON_FIELD);
            assertThat(query.bucket()).isEqualTo(AggregateQuery.Bucket.DAY);
        });
        assertThat((List<String>) ((Map<String, Object>) json.get(ScoringProfile.KEY)).get("differs")).contains(
                "events outside working hours Mon-Fri 09:00-16:30 scored as rhythm, the hours of 16:30 counted to "
                + "the minute");
    }

    @Test
    @SuppressWarnings("unchecked")
    void aScreenCountsWorkingHoursToTheMinuteEitherSideOfAPartHourOffsetChange() {
        // Lord Howe Island leaves daylight saving (UTC+11:00, Sydney's time, to +10:30, half an hour ahead of
        // Sydney) on 5 April 2026, within the baseline. From the step, the late leaver also works on past 17:00
        // there, within 16:30-17:30: by the hour alone inside hours of 08:15-17:00, as the hour starts before 17:00;
        // 16:31-16:54 in Sydney is 17:01-17:24 there, before their usual last event. With 08:15, both sides of the
        // change have an aggregate.
        fixtures.workdays("lateleaver", FROM, WINDOW_TO, 9, 17, date -> 5, date -> Map.of("host.name", "h",
                DOMAIN, "intranet.corp.example"));
        for (LocalDate date = STEP; date.isBefore(WINDOW_TO); date = date.plusDays(1)) {
            if (date.getDayOfWeek().getValue() <= 5) {
                fixtures.minutes("lateleaver", date, 16 * 60 + 31, 16 * 60 + 54, 15);
            }
        }
        fixtures.aggregates().pageSize(3);
        tool.withSkills((name, context) -> Optional.of(new ScoringProfile.Named("Late work", """
                - features: rhythm
                - working hours: Mon-Fri 08:15-17:00
                """)));
        final Map<String, Object> arguments = arguments();
        arguments.put(CompareActivityTool.SKILL_ARG, "Late work");
        arguments.put("time_zone", "Australia/Lord_Howe");

        final Map<String, Object> json = json(mcp(), arguments);

        assertThat(people(json)).contains("lateleaver");
        assertThat(ranked(json)).filteredOn(person -> "lateleaver".equals(person.get("person"))).singleElement()
                .satisfies(person -> assertThat((List<Map<String, Object>>) person.get("findings"))
                        .anySatisfy(finding -> assertThat(finding).containsEntry("feature",
                                ActivityScoring.OUTSIDE_HOURS)));
        assertThat(String.valueOf(json.get("notes"))).doesNotContain("offset from UTC");
        // Read in pages by person, each part's times its own: 08:00-08:15 before the change, 07:30-08:15 and
        // 17:00-17:30 after it.
        final List<AggregateQuery> within = fixtures.aggregates().paged().stream()
                .filter(query -> query.times() != null)
                .toList();
        final Instant change = Instant.parse("2026-04-04T15:00:00Z");
        assertThat(within).allSatisfy(query -> assertThat(query.groups())
                .containsExactly(CompareFixtures.PERSON_FIELD));
        assertThat(within).filteredOn(query -> query.to().isAfter(change)).isNotEmpty()
                .allSatisfy(query -> assertThat(query.times().parts()).extracting(AggregateQuery.TimesOfDay.Part::text)
                        .contains("[MONDAY, TUESDAY, WEDNESDAY, THURSDAY, FRIDAY] 07:30-08:15",
                                "[MONDAY, TUESDAY, WEDNESDAY, THURSDAY, FRIDAY] 17:00-17:30"));
        assertThat(within).filteredOn(query -> !query.to().isAfter(change)).isNotEmpty()
                .allSatisfy(query -> assertThat(query.times().parts()).extracting(AggregateQuery.TimesOfDay.Part::text)
                        .containsExactly("[MONDAY, TUESDAY, WEDNESDAY, THURSDAY, FRIDAY] 08:00-08:15"));
    }

    @Test
    @SuppressWarnings("unchecked")
    void aScreenCountsWorkingHoursOnTheHourToTheMinuteInAHalfHourZone() {
        // In Adelaide (half an hour behind Sydney, UTC+09:30) the hourly aggregate's hours start at half past. From
        // the step, the late leaver also works on past 16:00 there, within 15:30-16:30: by the hour alone inside
        // hours of 08:00-16:00, as the hour starts before 16:00; 16:31-16:54 in Sydney is 16:01-16:24 there, before
        // their usual last event.
        fixtures.workdays("lateleaver", FROM, WINDOW_TO, 9, 17, date -> 5, date -> Map.of("host.name", "h",
                DOMAIN, "intranet.corp.example"));
        for (LocalDate date = STEP; date.isBefore(WINDOW_TO); date = date.plusDays(1)) {
            if (date.getDayOfWeek().getValue() <= 5) {
                fixtures.minutes("lateleaver", date, 16 * 60 + 31, 16 * 60 + 54, 15);
            }
        }
        fixtures.aggregates().pageSize(3);
        tool.withSkills((name, context) -> Optional.of(new ScoringProfile.Named("Late work", """
                - features: rhythm
                - working hours: Mon-Fri 08:00-16:00
                """)));
        final Map<String, Object> arguments = arguments();
        arguments.put(CompareActivityTool.SKILL_ARG, "Late work");
        arguments.put("time_zone", "Australia/Adelaide");

        final Map<String, Object> json = json(mcp(), arguments);

        assertThat(people(json)).contains("lateleaver");
        assertThat(ranked(json)).filteredOn(person -> "lateleaver".equals(person.get("person"))).singleElement()
                .satisfies(person -> assertThat((List<Map<String, Object>>) person.get("findings"))
                        .anySatisfy(finding -> assertThat(finding).containsEntry("feature",
                                ActivityScoring.OUTSIDE_HOURS)));
        assertThat(String.valueOf(json.get("notes"))).doesNotContain("offset from UTC");
        // Read in pages by person, the times in each request those within the hourly aggregate's own hours there.
        final List<AggregateQuery> within = fixtures.aggregates().paged().stream()
                .filter(query -> query.times() != null)
                .toList();
        assertThat(within).hasSizeGreaterThan(1).allSatisfy(query -> {
            assertThat(query.groups()).containsExactly(CompareFixtures.PERSON_FIELD);
            assertThat(query.times().parts()).extracting(AggregateQuery.TimesOfDay.Part::text)
                    .contains("[MONDAY, TUESDAY, WEDNESDAY, THURSDAY, FRIDAY] 16:00-16:30");
        });
    }

    @Test
    void aScreensWorkingHoursOnTheHourAddNoAggregate() {
        tool.withSkills((name, context) -> Optional.of(new ScoringProfile.Named("Late work",
                "- working hours: Mon-Fri 09:00-16:00")));
        final Map<String, Object> arguments = arguments();
        arguments.put(CompareActivityTool.SKILL_ARG, "Late work");

        json(mcp(), arguments);

        assertThat(fixtures.aggregates().paged()).isNotEmpty().noneMatch(query -> query.times() != null);
        assertThat(fixtures.aggregates().ran()).noneMatch(query -> query.times() != null);
    }

    @Test
    @SuppressWarnings("unchecked")
    void aScreensExtraFeaturesAndPeersComeFromTheSkill() {
        tool.withSkills((name, context) -> Optional.of(new ScoringProfile.Named("Cloud uploads", """
                - extra: destination.domain:mydrive.personal-cloud.example
                - features: volume
                """)));
        final Map<String, Object> arguments = arguments();
        arguments.put(CompareActivityTool.SKILL_ARG, "Cloud uploads");

        final Map<String, Object> json = json(mcp(), arguments);

        assertThat(people(json)).first().isEqualTo("riser");
        assertThat((List<Map<String, Object>>) ranked(json).getFirst().get("findings")).anySatisfy(finding ->
                assertThat(finding).containsEntry("feature", ActivityScoring.EXTRA + DOMAIN
                                                             + ":mydrive.personal-cloud.example"));
        assertThat(fixtures.aggregates().paged()).anySatisfy(query -> assertThat(query.filters())
                .containsEntry(DOMAIN, List.of("mydrive.personal-cloud.example")));
        assertThat((Map<String, Object>) json.get(ScoringProfile.KEY)).containsEntry("rank", "top 3 features");
    }

    @Test
    @SuppressWarnings("unchecked")
    void aScreenUnderASkillWithChainsCountsEachPersonsChainsADayAsAFeature() {
        fields.add(QueryField.createKeyword("event.action"));
        Mockito.when(agentInstructions.fieldsRuled(Mockito.any(), Mockito.any())).thenReturn(Map.of(
                InstructionRules.PERSON_FIELD, new FieldRule(List.of("user.id"), "/Security"),
                InstructionRules.HOST_FIELD, new FieldRule(List.of("host.name"), "/Security"),
                InstructionRules.EVENT_TYPE_FIELD, new FieldRule(List.of("event.action"), "/Security")));
        // The stager collects, packages and uploads within the hour on every window weekday from STEP; in the
        // baseline they only ever collect. The mixer has every step on those days too, but in the wrong order.
        for (LocalDate date = FROM; date.isBefore(WINDOW_TO); date = date.plusDays(1)) {
            if (date.getDayOfWeek().getValue() > 5) {
                continue;
            }
            fixtures.add("stager", at(date, 10, 0), Map.of("host.name", "ws", "event.action", "collect"));
            fixtures.add("mixer", at(date, 10, 0), Map.of("host.name", "ws", "event.action", "collect"));
            if (!date.isBefore(STEP)) {
                fixtures.add("stager", at(date, 10, 20), Map.of("host.name", "ws", "event.action", "package"));
                fixtures.add("stager", at(date, 10, 40), Map.of("host.name", "ws", "event.action", "upload"));
                fixtures.add("mixer", at(date, 9, 0), Map.of("host.name", "ws", "event.action", "upload"));
                fixtures.add("mixer", at(date, 9, 30), Map.of("host.name", "ws", "event.action", "package"));
            }
        }
        final InMemoryKeyStreams keyStreams = new InMemoryKeyStreams();
        final List<Map<String, Object>> held = keyStreams.add(CompareFixtures.PROXY, CompareFixtures.TIME_FIELD,
                Map.of(CompareFixtures.TIME_FIELD, "date", "user.id", "keyword", "event.action", "keyword"));
        fixtures.aggregates().source(CompareFixtures.PROXY.getUuid()).forEach(event -> {
            final Map<String, Object> copy = new LinkedHashMap<>(event);
            copy.put(CompareFixtures.TIME_FIELD, ((Instant) event.get(CompareFixtures.TIME_FIELD)).toEpochMilli());
            held.add(copy);
        });
        tool.withKeyStreams(keyStreams).withSkills((name, context) -> Optional.of(new ScoringProfile.Named(
                "Staging", null, "- Proxy: chain collect -> package -> upload within 1h\n")));
        final Map<String, Object> arguments = arguments();
        arguments.put(CompareActivityTool.SKILL_ARG, "Staging");
        arguments.put(CompareActivityTool.TYPE_ROLES_ARG, List.of("collect: action", "package: action",
                "upload: action"));
        final String feature = "chain:collect -> package -> upload within 1h";

        final Map<String, Object> json = json(mcp(), arguments);

        assertThat(people(json)).contains("stager");
        assertThat((List<Map<String, Object>>) ranked(json).stream()
                .filter(person -> "stager".equals(person.get("person")))
                .findFirst().orElseThrow().get("findings"))
                .anySatisfy(finding -> assertThat(finding).containsEntry("feature", feature));
        final String departures = files.content("/outputs/compare/population/baseline-departures.csv")
                .orElseThrow();
        assertThat(departures.lines().filter(line -> line.contains(feature)))
                .isNotEmpty()
                .allSatisfy(line -> assertThat(line).startsWith("stager,"));
        // Only the two people past the day pre-filter were read in order (the mixer's day counts allow a chain
        // into the next day), and the mixer's steps, out of order, are no chain.
        assertThat(keyStreams.scanned()).singleElement().satisfies(side -> assertThat(side.terms().getFirst())
                .containsExactly("mixer", "stager"));
        assertThat(departures.lines().filter(line -> line.startsWith("mixer,"))).noneMatch(line ->
                line.contains(feature));
        assertThat(String.valueOf(json.get("notes"))).contains("Proxy: the skill's chains (Proxy: chain collect -> "
                                                               + "package -> upload within 1h) counted a day for "
                                                               + "everyone screened");
    }

    @Test
    void aScreenUnderASkillWithoutChainsCountsNone() {
        final InMemoryKeyStreams keyStreams = new InMemoryKeyStreams();
        tool.withKeyStreams(keyStreams).withSkills((name, context) -> Optional.of(new ScoringProfile.Named(
                "No chains", null, "- Proxy: pair a -> b by Id\n")));
        final Map<String, Object> arguments = arguments();
        arguments.put(CompareActivityTool.SKILL_ARG, "No chains");

        final Map<String, Object> json = json(mcp(), arguments);

        assertThat(String.valueOf(json.get("notes"))).doesNotContain("chain");
        assertThat(files.content("/outputs/compare/population/baseline-departures.csv").orElseThrow())
                .doesNotContain("chain:");
        assertThat(keyStreams.scanned()).isEmpty();
    }

    private static Instant at(final LocalDate date, final int hour, final int minute) {
        return date.atTime(hour, minute).atZone(ZONE).toInstant();
    }

    // The defaults, but a screen asked about past some people.
    private static AiWorkspaceConfig askingPast(final int people) {
        return new AiWorkspaceConfig(null, null, null, null, null, null, null, null, null, null, null, null, null,
                null, null, null, null, null, null, null, null, null, null, null, null, null, people, null);
    }

    private ToolCallContext mcp(final AiWorkspaceConfig config) {
        return ToolCallContext.builder(new ToolSession(ToolSession.Kind.MCP, "mcp-1",
                        new ToolCaller(ToolCaller.Kind.EXTERNAL_CLIENT, "A client")))
                .workspace(new SessionWorkspace(files.workspace(), CHAT))
                .userQuestions(UserQuestions.NONE)
                .limits(SessionLimits.lookedUp(() -> config))
                .sideCalls(ModelSideCalls.NONE)
                .build();
    }

    private ToolCallContext chatAsking(final UserQuestions questions, final AiWorkspaceConfig config) {
        return ToolCallContext.builder(ToolSession.chat(CHAT))
                .workspace(new SessionWorkspace(files.workspace(), CHAT))
                .userQuestions(questions)
                .limits(SessionLimits.lookedUp(() -> config))
                .build();
    }

    private String errorIn(final ToolCallContext context, final Map<String, Object> arguments) {
        final ToolResult result = tool.execute(call(arguments), context);
        assertThat(result.isError()).as(result.text()).isTrue();
        return result.text();
    }

    // True if the stop is asked from within a class's code.
    private static boolean calledFrom(final String className) {
        return StackWalker.getInstance().walk(frames -> frames.anyMatch(frame ->
                frame.getClassName().equals(className)));
    }

    // True if the stop is asked from within a method of the population screen's.
    private static boolean calledFromMethod(final String method) {
        return StackWalker.getInstance().walk(frames -> frames.anyMatch(frame ->
                frame.getClassName().equals(PopulationScreen.class.getName())
                && frame.getMethodName().equals(method)));
    }

    // Every aggregate run, whole or a page.
    private List<AggregateQuery> read() {
        final List<AggregateQuery> read = new ArrayList<>(fixtures.aggregates().ran());
        read.addAll(fixtures.aggregates().paged());
        return read;
    }

    // True if the stop is asked while a person is scored.
    private static boolean scoring() {
        return StackWalker.getInstance().walk(frames -> frames.anyMatch(frame ->
                frame.getClassName().equals(ActivityScoring.class.getName())));
    }

    private ToolCallContext chatStopping(final BooleanSupplier stopped) {
        return ToolCallContext.builder(ToolSession.chat(CHAT))
                .workspace(new SessionWorkspace(files.workspace(), CHAT))
                .userQuestions(UserQuestions.NONE)
                .limits(SessionLimits.lookedUp(AiWorkspaceConfig::new))
                .runContext(new ToolRunContext(null, null, stopped))
                .build();
    }

    private static List<Map<String, Object>> ranked(final Map<String, Object> json) {
        return (List<Map<String, Object>>) json.get("ranked");
    }

    private static List<Object> people(final Map<String, Object> json) {
        return ranked(json).stream().map(person -> person.get("person")).toList();
    }

    // The index holds no person id: everyone by their logon id, the site's ## Accounts naming the shapes.
    private void byLogonId() {
        fields.removeIf(field -> field.getFldName().equals("user.id"));
        fields.add(QueryField.createKeyword("user.name"));
        Mockito.when(agentInstructions.fieldsRuled(Mockito.any(), Mockito.any())).thenReturn(Map.of(
                InstructionRules.USER_FIELD, new FieldRule(List.of("user.name"), "/Security"),
                InstructionRules.HOST_FIELD, new FieldRule(List.of("host.name"), "/Security")));
        Mockito.when(agentInstructions.accountsRuled(Mockito.any(), Mockito.any())).thenReturn(AccountRules.parse(
                "- any domain: admin {user}_a\n- never: svc_*\n", "the AGENTS doc in /Security"));
    }

    @Test
    void theScreenReadsAnAttachedTablesQueryUnderItsConditionsUnlessTheCallGivesWhere() {
        final ExpressionOperator intranet = ExpressionOperator.builder()
                .addTerm(ExpressionTerm.builder().field(DOMAIN).condition(Condition.EQUALS)
                        .value("intranet.corp.example").build())
                .build();
        tool.setAttachedSources(new AttachedFixture(CHAT, dataSourceAccess)
                .table(CompareFixtures.PROXY, intranet, null, null).sources());

        final Map<String, Object> json = tool.execute(call(arguments()), chat()).structuredContent();

        assertThat(fixtures.aggregates().paged()).isNotEmpty().allSatisfy(query ->
                assertThat(query.source().filter()).isEqualTo(intranet));
        assertThat(String.valueOf(json.get("notes"))).contains("Read the attached table's query (Proxy), as the "
                                                               + "call named no sources. The attached table's query "
                                                               + "was used: its conditions (");

        fixtures.aggregates().paged().clear();
        fixtures.aggregates().ran().clear();
        final Map<String, Object> arguments = arguments();
        arguments.put(CompareActivityTool.WHERE_ARG, List.of(Map.of("field", "host.name", "value", "h")));
        final Map<String, Object> where = tool.execute(call(arguments), chat()).structuredContent();

        assertThat(fixtures.aggregates().paged()).isNotEmpty().allSatisfy(query ->
                assertThat(query.source().filter()).isNull());
        assertThat(String.valueOf(where.get("notes"))).contains("The call's where was used in place of the "
                                                                + "table's conditions.");
    }

    @Test
    void aScreensWhereTakesTheUsualWindowNotAnAttachedTablesTimeRange() {
        final ExpressionOperator intranet = ExpressionOperator.builder()
                .addTerm(ExpressionTerm.builder().field(DOMAIN).condition(Condition.EQUALS)
                        .value("intranet.corp.example").build())
                .build();
        tool.setAttachedSources(new AttachedFixture(CHAT, dataSourceAccess)
                .table(CompareFixtures.PROXY, intranet, WINDOW_FROM.toString(), WINDOW_TO.minusDays(1).toString())
                .sources());
        final Map<String, Object> arguments = arguments();
        arguments.remove(CompareActivityTool.WINDOW_FROM_ARG);
        arguments.remove(CompareActivityTool.WINDOW_TO_ARG);
        arguments.remove(CompareActivityTool.BASELINE_FROM_ARG);
        final Map<String, Object> tableWindow = Map.of("from", WINDOW_FROM.toString(), "to",
                WINDOW_TO.minusDays(1).toString());

        final Map<String, Object> read = tool.execute(call(arguments), chat()).structuredContent();

        assertThat(read.get("window")).isEqualTo(tableWindow);

        arguments.put(CompareActivityTool.WHERE_ARG, List.of(Map.of("field", "host.name", "value", "h")));
        final Map<String, Object> where = tool.execute(call(arguments), chat()).structuredContent();

        assertThat(where.get("window")).isNotNull().isNotEqualTo(tableWindow);
        assertThat(String.valueOf(where.get("notes"))).contains("The call's where was used in place of the "
                                                                + "table's conditions, and the usual window in "
                                                                + "place of its time range.");
    }

    private Map<String, Object> arguments() {
        final Map<String, Object> arguments = new LinkedHashMap<>();
        arguments.put(CompareActivityTool.SCOPE_ARG, CompareActivityTool.POPULATION);
        arguments.put(CompareActivityTool.WINDOW_FROM_ARG, WINDOW_FROM.toString());
        arguments.put(CompareActivityTool.WINDOW_TO_ARG, WINDOW_TO.minusDays(1).toString());
        arguments.put(CompareActivityTool.BASELINE_FROM_ARG, FROM.toString());
        arguments.put("time_zone", ZONE.getId());
        return arguments;
    }

    private String error(final Map<String, Object> arguments) {
        final ToolResult result = tool.execute(call(arguments), mcp());
        assertThat(result.isError()).as(result.text()).isTrue();
        return result.text();
    }

    private Map<String, Object> json(final ToolCallContext context, final Map<String, Object> arguments) {
        final ToolResult result = tool.execute(call(arguments), context);
        assertThat(result.isError()).as(result.text()).isFalse();
        return JsonUtil.readValue(result.text(), Map.class);
    }

    private static ToolCall call(final Map<String, Object> arguments) {
        return ToolCalls.call(CompareActivityTool.NAME, JsonUtil.writeValueAsString(arguments, false));
    }

    private ToolCallContext mcp() {
        return ToolCallContext.builder(new ToolSession(ToolSession.Kind.MCP, "mcp-1",
                        new ToolCaller(ToolCaller.Kind.EXTERNAL_CLIENT, "A client")))
                .workspace(new SessionWorkspace(files.workspace(), CHAT))
                .userQuestions(UserQuestions.NONE)
                .limits(SessionLimits.lookedUp(AiWorkspaceConfig::new))
                .sideCalls(ModelSideCalls.NONE)
                .build();
    }

    private ToolCallContext chat() {
        return ToolCallContext.builder(ToolSession.chat(CHAT))
                .workspace(new SessionWorkspace(files.workspace(), CHAT))
                .userQuestions(UserQuestions.NONE)
                .limits(SessionLimits.lookedUp(AiWorkspaceConfig::new))
                .build();
    }
}
