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

import stroom.ai.api.ElasticDocumentPages;
import stroom.ai.api.ElasticEsql;
import stroom.ai.api.ElasticIndexResolver;
import stroom.ai.api.ElasticKeyStreams;
import stroom.ai.impl.AiAuditLog;
import stroom.ai.impl.AiWorkspaceConfig;
import stroom.ai.impl.FakeTabWorkspace;
import stroom.ai.impl.ReleaseInlineMocks;
import stroom.ai.impl.TabSnapshots;
import stroom.ai.impl.tools.FormAnswers;
import stroom.ai.impl.tools.ModelSideCalls;
import stroom.ai.impl.tools.SessionLimits;
import stroom.ai.impl.tools.ToolCall;
import stroom.ai.impl.tools.ToolCallContext;
import stroom.ai.impl.tools.ToolCaller;
import stroom.ai.impl.tools.ToolCalls;
import stroom.ai.impl.tools.ToolName;
import stroom.ai.impl.tools.ToolResult;
import stroom.ai.impl.tools.ToolSchema;
import stroom.ai.impl.tools.ToolSession;
import stroom.ai.impl.tools.UserQuestions;
import stroom.ai.impl.tools.catalogue.TimelineRole;
import stroom.ai.impl.tools.catalogue.TimelineRoles;
import stroom.ai.impl.tools.documents.DocumentAccess;
import stroom.ai.impl.tools.indexing.FieldPlan;
import stroom.ai.impl.tools.indexing.PlannedField;
import stroom.ai.impl.tools.instructions.AgentInstructions;
import stroom.ai.impl.tools.instructions.InstructionRules;
import stroom.ai.impl.tools.instructions.InstructionRules.FieldRule;
import stroom.ai.impl.tools.instructions.InstructionRules.SourcesRule;
import stroom.ai.impl.tools.instructions.InstructionRules.TypeRoleRule;
import stroom.ai.impl.tools.query.DataSourceAccess;
import stroom.ai.impl.tools.query.DataSourceDocumentation;
import stroom.ai.impl.tools.query.IndexDataChecks;
import stroom.ai.impl.tools.sequence.InMemoryKeyStreams;
import stroom.ai.impl.tools.skills.SkillCatalogue;
import stroom.ai.impl.tools.skills.SkillCatalogue.Listed;
import stroom.ai.impl.tools.skills.SkillDoc;
import stroom.ai.impl.tools.streams.IndexingTrace;
import stroom.ai.impl.tools.streams.StreamProvenance;
import stroom.ai.impl.tools.streams.StreamProvenance.PipelineFacts;
import stroom.ai.impl.tools.streams.StreamProvenance.Provenance;
import stroom.ai.impl.tools.streams.StreamProvenance.StreamSource;
import stroom.ai.impl.tools.workspace.GanttChartTool;
import stroom.ai.impl.workspace.SessionWorkspace;
import stroom.ai.impl.workspace.WorkspacePath;
import stroom.ai.shared.MermaidGantt;
import stroom.ai.shared.MermaidGanttParser;
import stroom.docref.DocRef;
import stroom.documentation.shared.DocumentationDoc;
import stroom.explorer.shared.ExplorerConstants;
import stroom.query.api.datasource.FindFieldCriteria;
import stroom.query.api.datasource.QueryField;
import stroom.query.impl.QueryService;
import stroom.search.elastic.shared.ElasticIndexDoc;
import stroom.util.json.JsonUtil;
import stroom.util.shared.NullSafe;
import stroom.util.shared.ResultPage;
import stroom.util.time.StroomDuration;

import io.modelcontextprotocol.spec.McpSchema.ElicitResult;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.io.TempDir;
import org.mockito.ArgumentCaptor;
import org.mockito.Mockito;

import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.function.IntConsumer;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.tuple;

/// `activity_timeline` from any source (part 2c): sources with no roles have their events classified from their
/// Events XML (the user and time always the index's), else the index's element field, else their own event codes
/// classified once; pairs from the schema and inferred from the user's own events; the views and both tables; the
/// sources asked in a form; the user field found by the AGENTS doc's `## Fields`; and what was learned offered for
/// the skill only to a user who may change it.
@ExtendWith(ReleaseInlineMocks.class)
@SuppressWarnings("unchecked")
class TestActivityTimelineAnySource {

    private static final int CHAT = 1;
    private static final long STREAM = 9;
    private static final DocRef EVENTS = new DocRef(ElasticIndexDoc.TYPE, "events-uuid", "Events");
    private static final DocRef CODES = new DocRef(ElasticIndexDoc.TYPE, "codes-uuid", "Codes");
    // An index Stroom didn't build: flat field names no convention, plan or AGENTS line gives.
    private static final DocRef FLAT = new DocRef(ElasticIndexDoc.TYPE, "flat-uuid", "Flat");
    private static final DocRef SKILLS = new DocRef(DocumentationDoc.TYPE, "skills-uuid", "SKILLS");
    private static final String FOLDER = "/outputs/timelines/pat/";
    // A person's timeline's folder, by their person id.
    private static final String PERSON_FOLDER = "/outputs/timelines/P1/";
    // The form's field asking for the detail view's lanes, and its choices where the person's events are all on one
    // host and a kept url field has two values.
    private static final String LANES = "lanes";
    private static final String URL_RECOMMENDED = "url (2 values, 100% of events) (recommended)";
    private static final List<String> URL_CHOICES = List.of(URL_RECOMMENDED, "combined (one lane, each bar naming "
                                                                             + "its host, source and account)",
            "keep host (1 lane)");
    // The query time limit of a call whose reading is to stop at it.
    private static final Duration QUERY_TIME_LIMIT = Duration.ofMillis(500);
    private static final String EVENTS_HINT = "If logons are written with a domain or as an email in 'Events', and "
                                              + "the user says so, give logon_forms [strip_domain] (slower: a script "
                                              + "runs over every event in the period), or the exact forms in "
                                              + "logon_ids";

    @TempDir
    Path tempDir;

    private final InMemoryKeyStreams streams = new InMemoryKeyStreams();
    // What the tool reads its events through: the in-memory streams, unless a test slows them.
    private ElasticKeyStreams keyStreams = streams;
    private final ElasticEsql elasticEsql = Mockito.mock(ElasticEsql.class);
    private final DataSourceAccess dataSourceAccess = Mockito.mock(DataSourceAccess.class);
    private final QueryService queryService = Mockito.mock(QueryService.class);
    private final TimelineEventXml eventXml = Mockito.mock(TimelineEventXml.class);
    private final AgentInstructions agentInstructions = Mockito.mock(AgentInstructions.class);
    private final SkillCatalogue skillCatalogue = Mockito.mock(SkillCatalogue.class);
    private final DocumentAccess documentAccess = Mockito.mock(DocumentAccess.class);
    private final DataSourceDocumentation plans = Mockito.mock(DataSourceDocumentation.class);
    private final Map<String, String> xml = new LinkedHashMap<>();
    private final StreamProvenance streamProvenance = Mockito.mock(StreamProvenance.class);
    private final IndexingTrace indexingTrace = Mockito.mock(IndexingTrace.class);
    // Each index data check's period, [from, to].
    private final List<List<Instant>> checkedPeriods = new ArrayList<>();
    private FakeTabWorkspace files;
    private ActivityTimelineTool tool;
    private List<Map<String, Object>> events;
    private List<Map<String, Object>> codes;
    private List<Map<String, Object>> flat;
    private int eventId;
    // More fields every event added holds in the index (e.g. a field the lanes are by).
    private final Map<String, Object> docExtras = new LinkedHashMap<>();
    // True to index each event's element and Action besides its XML (the index then holds its type, so its XML isn't
    // read to classify it).
    private boolean elementInIndex;
    // The account and host each event added holds.
    private String eventUser = "pat";
    private String eventHost = "ws-09";
    private int callIds;

    // Every run's tables hold of each other what they must.
    @AfterEach
    void tablesHoldTheirInvariants() {
        LevelsInvariants.checkAll(files);
    }

    @BeforeEach
    void setUp() {
        files = new FakeTabWorkspace(tempDir);
        Mockito.when(files.workspace().readLines(Mockito.anyInt(), Mockito.any(WorkspacePath.class),
                Mockito.anyLong(), Mockito.anyInt())).thenAnswer(invocation -> files.content(
                invocation.<WorkspacePath>getArgument(1).path()).orElse("").lines().toList());
        Mockito.when(dataSourceAccess.find(Mockito.anyString())).thenAnswer(invocation -> {
            final String given = invocation.getArgument(0);
            return List.of(EVENTS, CODES, FLAT).stream()
                    .filter(doc -> doc.getUuid().equals(given) || doc.getName().equals(given))
                    .toList();
        });
        Mockito.when(dataSourceAccess.listUsable()).thenReturn(List.of(EVENTS, CODES));
        // The index holds the user as its pipeline normalised it, lower case without the domain; its element and
        // Action besides the XML; no StreamId in the codes index, which wasn't built from Events.
        // A person id besides, for reading by person id.
        final Map<String, String> eventsMapping = Map.ofEntries(Map.entry("EventTime", "date"),
                Map.entry("UserId", "keyword"), Map.entry("HostName", "keyword"), Map.entry("SchemaAction", "keyword"),
                Map.entry("event.action", "keyword"), Map.entry("StreamId", "long"), Map.entry("EventId", "long"),
                Map.entry("TypeId", "keyword"), Map.entry("host.name", "keyword"), Map.entry("url", "keyword"),
                Map.entry("PersonId", "keyword"));
        final Map<String, String> codesMapping = Map.ofEntries(Map.entry("@timestamp", "date"),
                Map.entry("user", "keyword"), Map.entry("code", "keyword"), Map.entry("client", "keyword"),
                Map.entry("staff", "keyword"), Map.entry("Site", "keyword"), Map.entry("Zone", "keyword"),
                Map.entry("Door", "keyword"), Map.entry("Url", "keyword"), Map.entry("Category", "keyword"),
                Map.entry("process.command_line", "keyword"));
        final Map<String, String> flatMapping = Map.of("EventTime", "date", "UserName", "keyword", "Host",
                "keyword", "EventTypeName", "keyword", "Object", "keyword", "StreamId", "long", "EventId", "long",
                "Element", "keyword");
        Mockito.when(queryService.findFields(Mockito.any())).thenAnswer(invocation -> {
            final DocRef doc = invocation.<FindFieldCriteria>getArgument(0).getDataSourceRef();
            final List<QueryField> fields = new ArrayList<>();
            (EVENTS.equals(doc)
                    ? eventsMapping
                    : FLAT.equals(doc)
                            ? flatMapping
                            : codesMapping).forEach((name, type) -> fields.add("date".equals(type)
                    ? QueryField.createDate(name)
                    : "long".equals(type)
                            ? QueryField.createId(name)
                            : QueryField.createKeyword(name)));
            return new ResultPage<>(fields);
        });
        events = streams.add(EVENTS, "EventTime", eventsMapping);
        codes = streams.add(CODES, "@timestamp", codesMapping);
        flat = streams.add(FLAT, "EventTime", flatMapping);
        Mockito.when(eventXml.read(Mockito.any(), Mockito.any(), Mockito.anyInt(), Mockito.any(), Mockito.any()))
                .thenAnswer(invocation -> {
                    final Map<Long, List<Long>> ids = invocation.getArgument(1);
                    final Map<String, String> read = new LinkedHashMap<>();
                    int missing = 0;
                    for (final Map.Entry<Long, List<Long>> stream : ids.entrySet()) {
                        for (final long id : stream.getValue()) {
                            final String text = xml.get(stream.getKey() + ":" + id);
                            if (text == null) {
                                missing++;
                            } else {
                                read.put(stream.getKey() + ":" + id, text);
                            }
                        }
                    }
                    return new TimelineEventXml.Read(read, missing, 0, 0, true);
                });
        tool = new ActivityTimelineTool(files.workspace(), () -> keyStreams, dataSourceAccess, () -> queryService,
                Mockito.mock(AiAuditLog.class), eventXml, new TimelineFields(agentInstructions, dataSourceAccess,
                Optional.empty(), () -> plans),
                new TimelineSourceChoice(dataSourceAccess, () -> Mockito.mock(TabSnapshots.class),
                        IndexDataChecks.holding(Map.of(), Map.of(), checkedPeriods)),
                () -> skillCatalogue, documentAccess, agentInstructions, () -> elasticEsql,
                () -> plans, () -> streamProvenance, () -> indexingTrace);
    }

    @Test
    void eventsWithNoRolesAreClassifiedFromTheirXmlTheUserAndTimeTheIndexs() {
        week();

        final Map<String, Object> result = json(mcp(), arguments(Map.of()));

        // Found as the index holds the user; the XML's "CORP\PAT" and its year-2001 times are never read as such.
        assertThat(result).containsEntry("session_count", 0L).containsEntry("unattached_actions", 0L);
        final Map<String, Object> source = ((List<Map<String, Object>>) result.get("sources")).getFirst();
        assertThat(source).containsEntry("user_field", "UserId")
                .containsEntry("user_field_from", "the call (or skill)")
                .containsEntry("classified_by", Map.of("Events XML", 11L));
        assertThat((Map<String, Object>) result.get("events_xml")).containsEntry("read", 11L)
                .containsEntry("past_the_cap", 0L);
        final String spans = files.content(FOLDER + ActivityTimelineTool.SPANS_FILE).orElseThrow();
        assertThat(spans.lines().findFirst().orElseThrow()).isEqualTo(String.join(",",
                TimelineTables.SPAN_COLUMNS));
        // No focus session, but spans of other kinds on the host: counted, not said as "0 session(s) on 0 host(s)".
        assertThat(result).containsEntry("span_count", spans.lines().count() - 1)
                .containsEntry("span_hosts", List.of("ws-09"));
        assertThat(spans).doesNotContain("2001")
                // The web views (labelled by their main event and count), then the mail sent: an activity period each.
                .contains("2026-11-10T09:00:00Z,2026-11-10T09:20:00Z,View https://research.example.org/pricing (3 "
                          + "events),View ×3,ws-09,activity")
                // Active until the lock.
                .contains("2026-11-10T09:20:00Z,2026-11-10T09:40:00Z,Send Q3 proposal (1 event),Send ×1,ws-09,"
                          + "activity")
                // The schema's pairs: the lock to the unlock, the process from its start to its end.
                .contains("2026-11-10T09:40:00Z,2026-11-10T10:00:00Z,locked,Authenticate ScreenLock to ScreenUnlock,"
                          + "ws-09,pair")
                // What happened leads the label (not only the span's object): its events' actions.
                .contains("2026-11-10T10:10:00Z,2026-11-10T10:30:00Z,Execute/Terminate notepad.exe (2 events),"
                          + "Process Execute to Terminate,ws-09,pair");
        assertThat(files.content(FOLDER + ActivityTimelineTool.EVENTS_FILE).orElseThrow())
                .contains(",Authenticate/ScreenLock,Events XML").doesNotContain("CORP");
        assertThat((List<Map<String, Object>>) result.get("pairs")).extracting(pair -> pair.get("start"),
                pair -> pair.get("origin")).contains(org.assertj.core.groups.Tuple.tuple("Process/Execute",
                "schema"), org.assertj.core.groups.Tuple.tuple("Authenticate/ScreenLock", "schema"));
        // The XML of the user's events alone was read, by stream and event id.
        Mockito.verify(eventXml).read(Mockito.any(), Mockito.eq(Map.of(STREAM, List.of(1L, 2L, 3L, 4L, 5L, 6L, 7L,
                8L, 9L, 10L, 11L))), Mockito.anyInt(), Mockito.any(), Mockito.any());
    }

    @Test
    void afterTheEventsXmlIsReadEachStepThatFollowsSaysWhatItIsDoing() {
        // Otherwise "Read the Events XML of 40616 of 40616 event(s)" stays on screen for seconds while the steps after
        // it run, as none of them says anything.
        week();
        Mockito.doAnswer(invocation -> {
            final Map<Long, List<Long>> ids = invocation.getArgument(1);
            final IntConsumer counted = invocation.getArgument(4);
            final Map<String, String> read = new LinkedHashMap<>();
            ids.forEach((stream, events) -> events.forEach(id -> NullSafe.consume(xml.get(stream + ":" + id),
                    text -> read.put(stream + ":" + id, text))));
            counted.accept(read.size());
            return new TimelineEventXml.Read(read, 0, 0, 0, true);
        }).when(eventXml).read(Mockito.any(), Mockito.any(), Mockito.anyInt(), Mockito.any(), Mockito.any());
        final List<String> said = new ArrayList<>();
        final ToolCallContext context = ToolCallContext.builder(new ToolSession(ToolSession.Kind.MCP, "mcp-1",
                        new ToolCaller(ToolCaller.Kind.EXTERNAL_CLIENT, "A client")))
                .workspace(new SessionWorkspace(files.workspace(), CHAT))
                .userQuestions(UserQuestions.NONE)
                .limits(SessionLimits.lookedUp(AiWorkspaceConfig::new))
                .progress(said::add)
                .build();

        json(context, arguments(Map.of()));

        final int read = said.indexOf("Read the Events XML of 11 of 11 event(s)");
        assertThat(read).as(String.join("\n", said)).isNotNegative();
        final List<String> after = said.subList(read + 1, said.size());
        assertThat(after).as(String.join("\n", said))
                .startsWith("Classifying the types of 11 event(s)")
                .contains("Building sessions from 11 event(s)", "Working out the spans and periods of 11 event(s)",
                        "Writing the timeline's tables")
                .doesNotContain("Read the Events XML of 11 of 11 event(s)");
    }

    @Test
    void aRerunReadsTheEventsXmlOfTheEventsNotSeenBeforeOnly() {
        // Otherwise every rerun reads every event's Events XML again (e.g. 321 events for a 30-day rerun after a year
        // of 40,616). Each event's classification is kept with the chat, by StreamId and EventId.
        Mockito.when(eventXml.canViewData()).thenReturn(true);
        week();
        final List<Map<Long, List<Long>>> reads = recordReads();

        json(mcp(), arguments(Map.of("time_to", "2026-11-10T09:30:00Z")));
        final List<String> said = new ArrayList<>();
        final Map<String, Object> day = json(saying(said), arguments(Map.of()));

        // The morning's five events read once; the day's run read the other six alone.
        assertThat(reads).containsExactly(Map.of(STREAM, List.of(1L, 2L, 3L, 4L, 5L)),
                Map.of(STREAM, List.of(6L, 7L, 8L, 9L, 10L, 11L)));
        assertThat(said).as(String.join("\n", said)).contains("Reading the Events XML of 6 of 11 event(s); 5 "
                                                              + "reused from an earlier run");
        // Classified as a run reading every event's XML is.
        final Map<String, Object> source = ((List<Map<String, Object>>) day.get("sources")).getFirst();
        assertThat(source).containsEntry("classified_by", Map.of("Events XML", 11L));
        assertThat((Map<String, Object>) day.get("events_xml")).containsEntry("read", 11L);
        final String spans = files.content(FOLDER + ActivityTimelineTool.SPANS_FILE).orElseThrow();
        assertThat(spans).contains("2026-11-10T09:40:00Z,2026-11-10T10:00:00Z,locked,Authenticate ScreenLock to "
                                   + "ScreenUnlock,ws-09,pair")
                .contains("2026-11-10T10:10:00Z,2026-11-10T10:30:00Z,Execute/Terminate notepad.exe (2 events),"
                          + "Process Execute to Terminate,ws-09,pair");
        final String events = files.content(FOLDER + ActivityTimelineTool.EVENTS_FILE).orElseThrow();

        // Run again: nothing read, the same timeline.
        final List<String> again = new ArrayList<>();
        json(saying(again), arguments(Map.of()));
        assertThat(reads).hasSize(2);
        assertThat(again).as(String.join("\n", again)).contains("Reusing what the Events XML of 11 event(s) gave "
                                                                + "on an earlier run");
        assertThat(files.content(FOLDER + ActivityTimelineTool.SPANS_FILE)).contains(spans);
        assertThat(files.content(FOLDER + ActivityTimelineTool.EVENTS_FILE)).contains(events);
    }

    @Test
    void eventsXmlClassifiedByAnotherVersionOfTheClassifierIsReadAgain() {
        Mockito.when(eventXml.canViewData()).thenReturn(true);
        week();
        final List<Map<Long, List<Long>>> reads = recordReads();
        json(mcp(), arguments(Map.of()));
        final String path = FOLDER + "events-xml-cache.jsonl";
        final String cached = files.content(path).orElseThrow();
        // A first line saying what wrote it, then an event a line.
        assertThat(cached.lines()).hasSize(12);
        assertThat(cached.lines().findFirst().orElseThrow()).contains("\"version\":\"");

        new SessionWorkspace(files.workspace(), CHAT).write(WorkspacePath.parse(path), cached.replaceFirst(
                "\"version\":\"[^\"]*\"", "\"version\":\"another\""), null);
        json(mcp(), arguments(Map.of()));

        assertThat(reads).hasSize(2).allSatisfy(ids -> assertThat(ids).isEqualTo(Map.of(STREAM, List.of(1L, 2L,
                3L, 4L, 5L, 6L, 7L, 8L, 9L, 10L, 11L))));
    }

    @Test
    void aUserWhoMayNotViewDataReusesNoEventsXmlClassifications() {
        week();
        final List<Map<Long, List<Long>>> reads = recordReads();

        json(mcp(), arguments(Map.of()));
        json(mcp(), arguments(Map.of()));

        // Each run asks (the real reader then reads none), and nothing is kept.
        assertThat(reads).hasSize(2);
        assertThat(files.content(FOLDER + "events-xml-cache.jsonl")).isEmpty();
    }

    @Test
    void withNoPeriodAndNoneOfTheirEventsInTheLastSevenDaysTheWeekToTheirLatestIsRead() {
        // A person whose events stopped before the default last 7 days would otherwise come back empty, and the agent
        // would have to ask for a period.
        week();
        final List<ElasticEsql.Request> asked = rangeAnswered();
        final Map<String, Object> arguments = arguments(Map.of("time_zone", "UTC"));
        arguments.remove("time_from");
        arguments.remove("time_to");

        final Map<String, Object> result = json(mcp(), arguments);

        assertThat(result).containsEntry("events_read", 11L).doesNotContainKey("none_in_period");
        assertThat((Map<String, Object>) result.get("time")).containsEntry("from", "2026-11-04T00:00:00Z")
                .containsEntry("to", "2026-11-11T00:00:00Z")
                .containsEntry("note", "No events of pat in the last 7 days; their latest are on 10 Nov 2026, so "
                                       + "the 7 days to then were read.");
        // One aggregate of their events at any time found it.
        assertThat(asked).filteredOn(request -> request.timeRange() == null).hasSize(1);
        // A chat's result says it after what was read.
        final String text = tool.execute(ToolCalls.call(ToolName.ACTIVITY_TIMELINE.id(), JsonUtil.writeValueAsString(
                arguments, false)), chat(new Questions(Map.of()), model(new ArrayList<>(), "[]"))).text();
        assertThat(text).startsWith("Activity timeline of pat, 2026-11-04 00:00 to 2026-11-11 00:00: ")
                .contains("minutes.\nNo events of pat in the last 7 days; their latest are on 10 Nov 2026, so the 7 "
                          + "days to then were read.\n");
    }

    @Test
    void withNoPeriodAndTheirEventsInTheLastSevenDaysThoseDaysAreRead() {
        final long now = System.currentTimeMillis();
        web(now - Duration.ofDays(1).toMillis(), "pat", "https://research.example.org/pricing");
        final List<ElasticEsql.Request> asked = rangeAnswered();
        final Map<String, Object> arguments = arguments(Map.of("time_zone", "UTC"));
        arguments.remove("time_from");
        arguments.remove("time_to");

        final Map<String, Object> result = json(mcp(), arguments);

        assertThat(result).containsEntry("events_read", 1L);
        final Map<String, Object> time = (Map<String, Object>) result.get("time");
        assertThat(time).doesNotContainKey("note");
        assertThat(Instant.parse((String) time.get("from"))).isAfter(Instant.ofEpochMilli(now)
                .minus(Duration.ofDays(8)));
        assertThat(asked).filteredOn(request -> request.timeRange() == null).isEmpty();
    }

    // Each read of events' Events XML, the ids asked, answered from their XML.
    private List<Map<Long, List<Long>>> recordReads() {
        final List<Map<Long, List<Long>>> reads = new ArrayList<>();
        Mockito.doAnswer(invocation -> {
            final Map<Long, List<Long>> ids = invocation.getArgument(1);
            reads.add(ids);
            final Map<String, String> read = new LinkedHashMap<>();
            ids.forEach((stream, events) -> events.forEach(id -> NullSafe.consume(xml.get(stream + ":" + id),
                    text -> read.put(stream + ":" + id, text))));
            return new TimelineEventXml.Read(read, 0, 0, 0, true);
        }).when(eventXml).read(Mockito.any(), Mockito.any(), Mockito.anyInt(), Mockito.any(), Mockito.any());
        return reads;
    }

    // Each source's events of the user at any time (and in any period), as the week's: 11, the last at 10:30.
    private List<ElasticEsql.Request> rangeAnswered() {
        final List<ElasticEsql.Request> asked = new ArrayList<>();
        Mockito.when(elasticEsql.query(Mockito.any())).thenAnswer(invocation -> {
            final ElasticEsql.Request request = invocation.getArgument(0);
            asked.add(request);
            return ElasticEsql.Result.builder()
                    .query("FROM x")
                    .indexName("x")
                    .columns(List.of(new ElasticEsql.Column("first", "date"), new ElasticEsql.Column("last", "date"),
                            new ElasticEsql.Column("events", "long")))
                    .rows(List.of(List.of("2026-11-10T08:55:00.000Z", "2026-11-10T10:30:00.000Z", 11L)))
                    .tookMs(1)
                    .limit(1)
                    .version("9.5.3")
                    .build();
        });
        return asked;
    }

    // An MCP call whose progress is kept.
    private ToolCallContext saying(final List<String> said) {
        return ToolCallContext.builder(new ToolSession(ToolSession.Kind.MCP, "mcp-1",
                        new ToolCaller(ToolCaller.Kind.EXTERNAL_CLIENT, "A client")))
                .workspace(new SessionWorkspace(files.workspace(), CHAT))
                .userQuestions(UserQuestions.NONE)
                .limits(SessionLimits.lookedUp(AiWorkspaceConfig::new))
                .progress(said::add)
                .build();
    }

    @Test
    void aConnectAndDisconnectAreARemoteSessionsPeriodImplyingNoActivityAndWrittenAsItsOwnLane() {
        week();
        event("11:00", "Authenticate", "Connect", null, Map.of(), null);
        event("12:30", "Authenticate", "Disconnect", null, Map.of(), null);
        // A second connect with no disconnect: closes at the period's end, its end not seen.
        event("15:00", "Authenticate", "Connect", null, Map.of(), null);

        final Map<String, Object> result = json(mcp(), arguments(Map.of()));

        final Map<String, Object> periods = (Map<String, Object>) result.get("periods");
        assertThat(periods).containsEntry("count", 2L).containsEntry("by_kind", Map.of("remote_session", 2L))
                .containsEntry("end_not_seen", 1L).containsEntry("start_not_seen", 0L);
        final List<Map<String, Object>> listed = (List<Map<String, Object>>) periods.get("list");
        assertThat(listed.getFirst()).containsEntry("kind", "remote_session").containsEntry("key", "ws-09")
                .containsEntry("start", "2026-11-10T11:00:00Z").containsEntry("end", "2026-11-10T12:30:00Z")
                .containsEntry("description", "remote session, ws-09").containsEntry("described_by", "label")
                .containsEntry("evidence", List.of(STREAM + ":12", STREAM + ":13"));
        assertThat(listed.get(1)).containsEntry("end", "2026-11-10T18:00:00Z")
                .containsEntry("end_seen", TimelinePeriods.END_NOT_SEEN);
        // Its own lane in the spans, never a pair, an activity period or a session.
        final String spans = files.content(FOLDER + ActivityTimelineTool.SPANS_FILE).orElseThrow();
        assertThat(spans).contains("pr1,2026-11-10T11:00:00Z,2026-11-10T12:30:00Z,\"remote session, ws-09\","
                                   + "Authenticate Connect to Authenticate Disconnect,remote session,period");
        assertThat((List<Map<String, Object>>) result.get("pairs")).extracting(pair -> pair.get("start"))
                .doesNotContain("Authenticate/Connect");
        assertThat(files.content(FOLDER + ActivityTimelineTool.PERIODS_FILE).orElseThrow().lines().toList())
                .hasSize(3).first().isEqualTo(String.join(",", TimelineTables.PERIOD_COLUMNS));
        assertThat(files.content(FOLDER + ActivityTimelineTool.EVENTS_FILE).orElseThrow())
                .contains(",period_start,remote_session,ws-09,");
    }

    @Test
    void typeRolesReplacingTheSchemasPeriodRolesRunAsGivenAndTheResultSaysSoInOneLine() {
        // A call giving the schema's Connect and Disconnect as open and close would otherwise make no remote session
        // periods, and nothing would say so.
        week();
        event("11:00", "Authenticate", "Connect", null, Map.of(), null);
        event("12:30", "Authenticate", "Disconnect", null, Map.of(), null);
        event("13:00", "Authenticate", "Logon", null, Map.of(), null);
        final Map<String, Object> arguments = arguments(Map.of("sources", List.of(Map.of("index", "Events",
                "type_roles", Map.of("Authenticate/Connect", "open", "Authenticate/Disconnect", "close",
                        "Authenticate/Logon", "active")))));
        final String said = "Your type_roles replaced the schema's period roles for Authenticate/Connect and "
                            + "Authenticate/Disconnect (start and end of remote_session): no remote_session "
                            + "periods were made. Leave them out of type_roles to keep the periods.";

        final Map<String, Object> result = json(mcp(), arguments);

        assertThat(result).doesNotContainKey("periods").containsEntry("period_roles_replaced", said);
        final String text = tool.execute(ToolCalls.call(ToolName.ACTIVITY_TIMELINE.id(), JsonUtil.writeValueAsString(
                arguments, false)), chat(new Questions(Map.of()), model(new ArrayList<>(), "[]"))).text();
        // Apart from the Sources list, so it isn't read as part of its last bullet.
        assertThat(text).contains("\n\n" + said + "\n");
        assertThat(text.substring(text.indexOf("\nSources: "), text.indexOf(said)))
                .endsWith("\n\n").contains("\n- Events: ");
    }

    @Test
    void typeRolesReplacingNoPeriodRoleSayNothing() {
        week();
        event("11:00", "Authenticate", "Connect", null, Map.of(), null);
        event("12:30", "Authenticate", "Disconnect", null, Map.of(), null);
        event("13:00", "Authenticate", "Logon", null, Map.of(), null);
        // The logon's role replaced, the periods' given as the schema gives them.
        final Map<String, Object> arguments = arguments(Map.of("sources", List.of(Map.of("index", "Events",
                "type_roles", Map.of("Authenticate/Connect", "period_start remote_session", "Authenticate/Logon",
                        "action")))));

        final Map<String, Object> result = json(mcp(), arguments);

        assertThat(result).doesNotContainKey("period_roles_replaced");
        assertThat((Map<String, Object>) result.get("periods")).containsEntry("by_kind",
                Map.of("remote_session", 1L));
    }

    @Test
    void aPeriodKeyOfIndexFieldsPairsAFlatIndexsEntersAndLeavesByThemWhateverTheDoor() {
        // Badge events of an index not built from Events, logged separately, at two sites at once: each site's leave
        // by another door than its enter.
        badge("08:00", "badge.enter", "HQ", "L2", "north");
        badge("09:00", "badge.enter", "Depot", "Yard", "gate-1");
        badge("10:00", "badge.leave", "HQ", "L2", "south");
        badge("11:00", "badge.leave", "Depot", "Yard", "gate-2");
        final Map<String, Object> source = Map.of("index", "Codes", "user", "user", "event_type_field", "code",
                "type_roles", Map.of("badge.enter", "period_start on_site by Site, Zone", "badge.leave",
                        "period_end on_site by Site, Zone"));

        final Map<String, Object> result = json(mcp(), arguments(Map.of("sources", List.of(source))));

        // The key's fields fetched from the index: each site's enter paired with its own leave, both seen.
        final Map<String, Object> periods = (Map<String, Object>) result.get("periods");
        assertThat(periods).containsEntry("by_kind", Map.of("on_site", 2L)).containsEntry("start_not_seen", 0L)
                .containsEntry("end_not_seen", 0L);
        assertThat((List<Map<String, Object>>) periods.get("list"))
                .extracting(period -> period.get("key"), period -> period.get("start"), period -> period.get("end"))
                .containsExactly(org.assertj.core.groups.Tuple.tuple("HQ, L2", "2026-11-10T08:00:00Z",
                                "2026-11-10T10:00:00Z"),
                        org.assertj.core.groups.Tuple.tuple("Depot, Yard", "2026-11-10T09:00:00Z",
                                "2026-11-10T11:00:00Z"));
    }

    @Test
    void periodsOfAFlatIndexPairedByKindAloneSayWhichFieldsWouldKeyThemAndKeyedOnesSayNothing() {
        // typeRoles copied from the refusal with no key, the on-site kind's default key naming no field of the flat
        // index, so its periods are paired by kind alone.
        badge("08:00", "badge.enter", "HQ", "L2", "north");
        badge("09:00", "badge.leave", "HQ", "L2", "south");
        badge("10:00", "badge.enter", "Depot", "Yard", "gate-1");
        badge("11:00", "badge.leave", "Depot", "Yard", "gate-2");
        badge("12:00", "badge.enter", "HQ", "L1", "north");
        badge("13:00", "badge.leave", "HQ", "L1", "east");
        final List<ElasticEsql.Request> asked = keptRowsAnswered();
        final Map<String, Object> unkeyed = Map.of("index", "Codes", "user", "user", "event_type_field", "code",
                "type_roles", Map.of("badge.enter", "period_start on_site", "badge.leave", "period_end on_site"));

        final Map<String, Object> result = json(mcp(), arguments(Map.of("sources", List.of(unkeyed))));

        final Map<String, Object> periods = (Map<String, Object>) result.get("periods");
        assertThat(periods).containsEntry("by_kind", Map.of("on_site", 3L));
        assertThat((List<String>) periods.get("unkeyed")).containsExactly("on_site periods are paired by kind alone "
                                                                          + "(no key value found); Site, Zone hold "
                                                                          + "one value through each of their "
                                                                          + "periods and differ between them, so "
                                                                          + "\"period_start on_site by Site, Zone\" "
                                                                          + "would key them.");
        // One capped read of the user's enters and leaves, never their user, time or code as a candidate.
        assertThat(asked).singleElement().satisfies(request -> {
            assertThat(request.pipeline()).startsWith("| WHERE TO_STRING(`code`) IN (")
                    .contains("\"badge.enter\"", "\"badge.leave\"").doesNotContain("`user`", "`@timestamp`, ");
            assertThat(request.limit()).isEqualTo(PeriodKeyHints.MAX_ROWS);
        });
        // In the chat, the line after the periods' kinds.
        final String text = tool.execute(ToolCalls.call(ToolName.ACTIVITY_TIMELINE.id(), JsonUtil.writeValueAsString(
                arguments(Map.of("sources", List.of(unkeyed))), false)), chat(new Questions(Map.of()),
                model(new ArrayList<>(), "[]"))).text();
        assertThat(text).containsPattern("\nPeriods \\([^\n]*: on_site 3; in [^\n]*\\.\non_site periods are "
                                         + "paired by kind alone \\(no key value found\\); Site, Zone hold");

        // The same call keyed by them: nothing said, nothing read.
        asked.clear();
        final Map<String, Object> keyed = Map.of("index", "Codes", "user", "user", "event_type_field", "code",
                "type_roles", Map.of("badge.enter", "period_start on_site by Site, Zone", "badge.leave",
                        "period_end on_site by Site, Zone"));
        final Map<String, Object> again = json(mcp(), arguments(Map.of("sources", List.of(keyed))));
        assertThat((Map<String, Object>) again.get("periods")).doesNotContainKey("unkeyed");
        assertThat(asked).isEmpty();
    }

    @Test
    void aPeriodKeyTheCodesClassificationGivesHasItsFieldsReadAgainSoTheRunsPeriodsAreKeyed() {
        // No typeRoles, the codes classified by the model as on-site periods; the key it gives (Site, Zone) names
        // fields the first read didn't fetch, so they are read again for those codes.
        badge("08:00", "badge.enter", "HQ", "L2", "north");
        badge("09:00", "badge.enter", "Depot", "Yard", "gate-1");
        badge("10:00", "badge.leave", "HQ", "L2", "south");
        badge("11:00", "badge.leave", "Depot", "Yard", "gate-2");
        final List<String> asked = new ArrayList<>();
        final ModelSideCalls model = model(asked, "{\"badge.enter\": {\"role\": \"period_start on_site by Site, "
                                                  + "Zone\"}, \"badge.leave\": {\"role\": \"period_end on_site by "
                                                  + "Site, Zone\"}}");
        final Map<String, Object> source = Map.of("index", "Codes", "user", "user", "event_type_field", "code");

        final Map<String, Object> result = json(mcpWith(model), arguments(Map.of("sources", List.of(source))));

        assertThat(asked).singleElement().asString().contains("Its fields:", "\"Site\"", "\"Zone\"");
        final Map<String, Object> periods = (Map<String, Object>) result.get("periods");
        assertThat(periods).containsEntry("by_kind", Map.of("on_site", 2L)).containsEntry("start_not_seen", 0L)
                .containsEntry("end_not_seen", 0L);
        assertThat((List<Map<String, Object>>) periods.get("list"))
                .extracting(period -> period.get("key"))
                .containsExactly("HQ, L2", "Depot, Yard");

        // In the chat, the user confirming the classification in its form: the key kept with it (otherwise it is
        // dropped on confirming, the periods unkeyed).
        final Questions questions = new Questions(Map.of("use", ActivityTimelineTool.USE_CODES));
        final String text = tool.execute(ToolCalls.call(ToolName.ACTIVITY_TIMELINE.id(), JsonUtil.writeValueAsString(
                arguments(Map.of("sources", List.of(Map.of("index", "Codes", "user", "user", "event_type_field",
                        "code")))), false)), chat(questions, model(new ArrayList<>(), "{\"badge.enter\": {\"role\": "
                                                                                   + "\"period_start on_site by Site, "
                                                                                   + "Zone\"}, \"badge.leave\": "
                                                                                   + "{\"role\": \"period_end on_site "
                                                                                   + "by Site, Zone\"}}"))).text();
        assertThat(questions.forms).isNotEmpty();
        assertThat(files.content(FOLDER + ActivityTimelineTool.PERIODS_FILE).orElseThrow())
                .contains("HQ, L2").contains("Depot, Yard");
        assertThat(text).isNotBlank();
    }

    @SuppressWarnings("unchecked")
    @Test
    void codesTheModelsClassificationLeavesOutAreSaidInTheResult() {
        badge("08:00", "badge.enter", "HQ", "L2", "north");
        badge("10:00", "badge.leave", "HQ", "L2", "south");
        final ModelSideCalls model = model(new ArrayList<>(), "{\"badge.enter\": {\"role\": \"active\"}}");
        final Map<String, Object> source = Map.of("index", "Codes", "user", "user", "event_type_field", "code");

        final Map<String, Object> result = json(mcpWith(model), arguments(Map.of("sources", List.of(source))));

        assertThat((List<String>) result.get("event_code_notes")).containsExactly("Source 'Codes': the model's "
                + "answer left out 1 of its event codes (badge.leave), so their events are actions named by their "
                + "code.");
    }

    @Test
    void aFlatIndexsCategoryFieldIsFetchedSoItsSitesVisitsMergeByCategoryInCode() {
        // Three listing sites visited by turns, each request of the proxy's category, in an index not built from
        // Events.
        final List<String> sites = List.of("https://homes.example.com.au/l/", "https://finder.example.net/b/",
                "https://rentals.example.org/p/");
        for (int i = 0; i < 9; i++) {
            codes.add(new LinkedHashMap<>(Map.of("@timestamp", at("13:00") + i * 3 * 60_000L, "user", "pat",
                    "code", "web.get", "Url", sites.get(i % 3) + i, "Category", "Real Estate")));
        }
        final Map<String, Object> source = Map.of("index", "Codes", "user", "user", "object", "Url",
                "event_type_field", "code", "type_roles", Map.of("web.get", "action"));

        json(mcp(), arguments(Map.of("sources", List.of(source), "view", "levels")));

        // The three sites' visits merged in code by their category; each site a theme of its own here (code alone
        // characterising), so the task is cut where its spans' themes are, a task a theme holding its site's visits
        // (otherwise a task over several themes runs outside the one it is placed in).
        final List<Map<String, String>> levels = csv(files.content(FOLDER + ActivityTimelineTool.LEVELS_FILE)
                .orElseThrow());
        assertThat(levels).filteredOn(row -> "2".equals(row.get("level")))
                .extracting(row -> row.get("how"), row -> row.get("events"))
                .containsOnly(tuple("code: sharing category real estate", "3"))
                .hasSize(3);
        assertThat(levels).filteredOn(row -> "2".equals(row.get("level"))).extracting(row -> row.get("theme"))
                .doesNotHaveDuplicates();
    }

    @Test
    void aTaskOfSeveralThemesIsCutIntoATaskATheirPieceEachWithinIt() {
        // Otherwise a task grouped in code by what its spans share (here the sites' category) holds spans of several
        // themes, is placed in the theme most are in and under that theme's piece covering its start: it overruns the
        // piece, or (where none covers its start) names one days before.
        final String finder = "https://finder.example.net/";
        final String homes = "https://homes.example.com.au/";
        final String[][] visits = {
                // The day before: the finder site alone, a piece of its theme.
                {"2026-11-09T10:00", finder + "x"}, {"2026-11-09T10:05", finder + "y"},
                // A task mostly the finder site's, starting on the homes site's visit (in a theme of its own).
                {"2026-11-10T09:00", homes + "a"}, {"2026-11-10T09:10", finder + "a"},
                {"2026-11-10T09:15", finder + "b"}, {"2026-11-10T09:20", "https://rentals.example.org/a"},
                {"2026-11-10T09:30", finder + "c"}, {"2026-11-10T09:35", finder + "d"},
                // A task of the sites by turns, in the afternoon.
                {"2026-11-10T13:00", homes + "b"}, {"2026-11-10T13:05", homes + "c"},
                {"2026-11-10T13:15", finder + "e"}, {"2026-11-10T13:30", finder + "f"},
                {"2026-11-10T13:45", finder + "g"}, {"2026-11-10T13:55", homes + "d"},
                {"2026-11-10T14:00", homes + "e"}};
        for (final String[] visit : visits) {
            codes.add(new LinkedHashMap<>(Map.of("@timestamp", Instant.parse(visit[0] + ":00Z").toEpochMilli(),
                    "user", "pat", "code", "web.get", "Url", visit[1], "Category", "Real Estate")));
        }
        final Map<String, Object> source = Map.of("index", "Codes", "user", "user", "object", "Url",
                "event_type_field", "code", "type_roles", Map.of("web.get", "action"));

        json(mcpWith(siteThemesModel()), arguments(Map.of("sources", List.of(source), "view", "levels",
                ActivityTimelineTool.EFFORT_ARG, "thorough", "time_from", "2026-11-09", "time_to",
                "2026-11-10T18:00:00Z", "time_zone", "UTC")));

        final List<Map<String, String>> levels = csv(files.content(FOLDER + ActivityTimelineTool.LEVELS_FILE)
                .orElseThrow());
        final Map<String, Map<String, String>> byId = new LinkedHashMap<>();
        levels.forEach(row -> byId.put(row.get("id"), row));
        final List<Map<String, String>> tasks = levels.stream()
                .filter(row -> "2".equals(row.get("level")))
                .toList();
        assertThat(tasks).as("the tasks").isNotEmpty().allSatisfy(task -> assertThat(task.get("parent"))
                .as("the parent of %s", task.get("id")).isNotEmpty());
        // Every child within its parent, and of its parent's theme; a task's spans each of its theme.
        for (final Map<String, String> row : levels) {
            if ("1".equals(row.get("level")) || row.get("parent").isEmpty()) {
                continue;
            }
            final Map<String, String> parent = byId.get(row.get("parent"));
            assertThat(parent).as("the parent of %s", row.get("id")).isNotNull();
            assertThat(Instant.parse(parent.get("start"))).as("%s starts within its parent %s", row.get("id"),
                    parent.get("id")).isBeforeOrEqualTo(Instant.parse(row.get("start")));
            assertThat(Instant.parse(parent.get("end"))).as("%s ends within its parent %s", row.get("id"),
                    parent.get("id")).isAfterOrEqualTo(Instant.parse(row.get("end")));
            assertThat(row.get("theme")).as("the theme of %s", row.get("id")).isEqualTo(parent.get("theme"));
        }
    }

    @Test
    void aSpanCrossingMidnightIsCutAtItInDayRowsItsPiecesListingItsEvents() {
        // With a row a day, a span crossing midnight would run past its day's bar; it is cut at midnight, as its theme
        // is, a piece each day (its events one span in the tables). Otherwise each piece of the theme counts the whole
        // span's events, which its events dialog doesn't list, and an event at midnight is listed in both pieces.
        final String finder = "https://finder.example.net/";
        final String homes = "https://homes.example.com.au/";
        final String[][] visits = {
                // The finder site's visits over midnight.
                {"2026-11-09T23:40", finder + "x"}, {"2026-11-09T23:50", finder + "y"},
                {"2026-11-10T00:00", finder + "z"}, {"2026-11-10T00:10", finder + "w"},
                {"2026-11-10T00:20", finder + "v"},
                // The sites by turns, in the afternoon.
                {"2026-11-10T13:00", homes + "b"}, {"2026-11-10T13:05", homes + "c"},
                {"2026-11-10T13:15", finder + "e"}, {"2026-11-10T13:30", finder + "f"},
                {"2026-11-10T13:45", finder + "g"}, {"2026-11-10T13:55", homes + "d"},
                {"2026-11-10T14:00", homes + "e"}};
        for (final String[] visit : visits) {
            codes.add(new LinkedHashMap<>(Map.of("@timestamp", Instant.parse(visit[0] + ":00Z").toEpochMilli(),
                    "user", "pat", "code", "web.get", "Url", visit[1], "Category", "Real Estate")));
        }
        final Map<String, Object> source = Map.of("index", "Codes", "user", "user", "object", "Url",
                "event_type_field", "code", "type_roles", Map.of("web.get", "action"));

        json(mcpWith(siteThemesModel()), arguments(Map.of("sources", List.of(source), "view", "levels",
                ActivityTimelineTool.EFFORT_ARG, "thorough", "time_from", "2026-11-09", "time_to",
                "2026-11-10T18:00:00Z", "time_zone", "UTC")));

        final List<Map<String, String>> levels = csv(files.content(FOLDER + ActivityTimelineTool.LEVELS_FILE)
                .orElseThrow());
        assertThat(levels).as("%s", levels).anySatisfy(row -> assertThat(row.get("theme")).isNotEmpty());
        final List<Map<String, String>> spans = csv(files.content(FOLDER + ActivityTimelineTool.SPANS_FILE)
                .orElseThrow());
        // Every row within its day; a span's pieces, the second numbered after it.
        assertThat(levels).as("%s", levels).allSatisfy(row -> assertThat(Instant.parse(row.get("end")))
                .as("the end of %s", row.get("id"))
                .isBeforeOrEqualTo(LocalDate.parse(row.get("day")).plusDays(1).atStartOfDay(ZoneOffset.UTC)
                        .toInstant()));
        final Map<String, String> crossing = spans.stream()
                .filter(span -> span.get("start").startsWith("2026-11-09")
                                && span.get("end").startsWith("2026-11-10"))
                .findFirst()
                .orElseThrow(() -> new AssertionError("No span crosses midnight: " + spans));
        assertThat(levels).filteredOn(row -> "3".equals(row.get("level")))
                .extracting(row -> row.get("id"), row -> row.get("start"), row -> row.get("end"))
                .contains(tuple(crossing.get("span"), crossing.get("start"), "2026-11-10T00:00:00Z"),
                        tuple(crossing.get("span") + "_2", "2026-11-10T00:00:00Z", crossing.get("end")));
    }

    // A model placing each session it is asked about in a theme of its site, and naming nothing.
    private static ModelSideCalls siteThemesModel() {
        return new ModelSideCalls() {
            @Override
            public boolean available() {
                return true;
            }

            @Override
            public String via() {
                return "a stub";
            }

            @Override
            public Answer ask(final Question question) {
                final java.util.regex.Matcher items = java.util.regex.Pattern.compile(
                                "\"item\":\\s*\"([^\"]+)\"[^}]*?\"application\":\\s*\"([^\"]+)\"")
                        .matcher(question.user());
                final List<String> placed = new ArrayList<>();
                while (items.find()) {
                    placed.add("{\"item\": \"" + items.group(1) + "\", \"activity\": \"new\", \"name\": "
                               + "\"Browse " + items.group(2) + "\", \"confidence\": \"high\", \"reason\": "
                               + "\"the site\"}");
                }
                return new Answer("[" + String.join(", ", placed) + "]", 1, 1);
            }
        };
    }

    @Test
    void commandsOfAnOpenRoleAreCharacterisedSoTheirRunHasAnActivity() {
        // Otherwise process.start is classified 'open', as a process's start is, so the commands aren't actions, are
        // never sent to be characterised, and their run has no activity.
        final List<String> commands = List.of("Get-ADUser -Filter *", "Export-Csv C:\\Temp\\users.csv",
                "Compress-Archive -Path C:\\Temp\\users.csv", "Copy-Item C:\\Temp\\users.zip");
        for (int i = 0; i < commands.size(); i++) {
            codes.add(new LinkedHashMap<>(Map.of("@timestamp", at("14:00") + i * 2 * 60_000L, "user", "pat",
                    "code", "process.start", "process.command_line", commands.get(i))));
        }
        final Map<String, Object> source = Map.of("index", "Codes", "user", "user", "event_type_field", "code",
                "type_roles", Map.of("process.start", "open"));
        final List<String> asked = new ArrayList<>();
        final ModelSideCalls model = new ModelSideCalls() {
            @Override
            public boolean available() {
                return true;
            }

            @Override
            public String via() {
                return "a stub";
            }

            @Override
            public Answer ask(final Question question) {
                asked.add(question.user());
                // Every item asked about one new activity.
                final java.util.regex.Matcher items = java.util.regex.Pattern.compile("\"item\":\\s*\"([^\"]+)\"")
                        .matcher(question.user());
                final List<String> placed = new ArrayList<>();
                while (items.find()) {
                    placed.add("{\"item\": \"" + items.group(1) + "\", \"activity\": \"new\", \"name\": "
                               + "\"AD user export\", \"confidence\": \"high\", \"reason\": \"exports users\"}");
                }
                return new Answer("[" + String.join(", ", placed) + "]", 1, 1);
            }
        };

        json(mcpWith(model), arguments(Map.of("sources", List.of(source), "view", "levels",
                ActivityTimelineTool.EFFORT_ARG, "thorough")));

        final List<Map<String, String>> levels = csv(files.content(FOLDER + ActivityTimelineTool.LEVELS_FILE)
                .orElseThrow());
        final Map<String, String> run = levels.stream()
                .filter(row -> "2".equals(row.get("level")) && row.get("how").startsWith("code: a run"))
                .findFirst()
                .orElseThrow(() -> new AssertionError("No run: " + levels));
        assertThat(asked).anySatisfy(question -> assertThat(question).contains("Get-ADUser"));
        assertThat(run.get("parent")).as("the run's activity").isNotBlank();
        assertThat(levels).anySatisfy(row -> assertThat(row).containsEntry("level", "1")
                .containsEntry("id", run.get("parent")));
    }

    @Test
    void eachPieceOfAnActivityHasAnIdOfItsOwnAndEachChildNamesThePieceCoveringIt() {
        // Otherwise an activity split into pieces (at midnight, and by the idle cap) gives each piece the activity's
        // id, so each child names the first piece and the chat's links run across the chart.
        final List<String> commands = List.of("Get-ADUser -Filter *", "Export-Csv C:\\Temp\\users.csv",
                "Compress-Archive -Path C:\\Temp\\users.csv");
        // Three before midnight, three the next day after more than the idle cap.
        for (final long first : new long[]{at("23:50"), at("23:50") + 50 * 60_000L}) {
            for (int i = 0; i < commands.size(); i++) {
                codes.add(new LinkedHashMap<>(Map.of("@timestamp", first + i * 2 * 60_000L, "user", "pat", "code",
                        "process.start", "process.command_line", commands.get(i))));
            }
        }
        final Map<String, Object> source = Map.of("index", "Codes", "user", "user", "event_type_field", "code",
                "type_roles", Map.of("process.start", "open"));
        final ModelSideCalls model = new ModelSideCalls() {
            @Override
            public boolean available() {
                return true;
            }

            @Override
            public String via() {
                return "a stub";
            }

            @Override
            public Answer ask(final Question question) {
                final java.util.regex.Matcher items = java.util.regex.Pattern.compile("\"item\":\\s*\"([^\"]+)\"")
                        .matcher(question.user());
                final List<String> placed = new ArrayList<>();
                while (items.find()) {
                    placed.add("{\"item\": \"" + items.group(1) + "\", \"activity\": \"new\", \"name\": "
                               + "\"AD user export\", \"confidence\": \"high\", \"reason\": \"exports users\"}");
                }
                return new Answer("[" + String.join(", ", placed) + "]", 1, 1);
            }
        };

        json(mcpWith(model), arguments(Map.of("sources", List.of(source), "view", "levels",
                ActivityTimelineTool.EFFORT_ARG, "thorough", "time_to", "2026-11-11T06:00:00Z")));

        final List<Map<String, String>> levels = csv(files.content(FOLDER + ActivityTimelineTool.LEVELS_FILE)
                .orElseThrow());
        final List<Map<String, String>> pieces = levels.stream()
                .filter(row -> "1".equals(row.get("level")) && row.get("theme").startsWith("a"))
                .toList();
        // The one activity in two pieces, each with an id of its own (the first the activity's).
        assertThat(pieces).hasSize(2);
        assertThat(pieces).extracting(row -> row.get("theme")).containsOnly(pieces.getFirst().get("id"));
        assertThat(pieces).extracting(row -> row.get("id")).doesNotHaveDuplicates();
        // Each run names the piece whose time covers its start.
        final List<Map<String, String>> runs = levels.stream()
                .filter(row -> "2".equals(row.get("level")) && row.get("how").startsWith("code: a run"))
                .toList();
        assertThat(runs).hasSize(2);
        for (final Map<String, String> run : runs) {
            final Map<String, String> piece = levels.stream()
                    .filter(row -> row.get("id").equals(run.get("parent")))
                    .findFirst()
                    .orElseThrow(() -> new AssertionError("No parent row of " + run));
            assertThat(piece.get("level")).isEqualTo("1");
            assertThat(Instant.parse(piece.get("start"))).isBeforeOrEqualTo(Instant.parse(run.get("start")));
            assertThat(Instant.parse(piece.get("end"))).isAfterOrEqualTo(Instant.parse(run.get("start")));
        }
        assertThat(runs).extracting(row -> row.get("parent")).doesNotHaveDuplicates();
        // Each piece and run names the labels of the events it starts and ends at, and each run's event its own, for
        // their tooltips (not only the events' kinds).
        final List<String> labels = csv(files.content(FOLDER + ActivityTimelineTool.EVENTS_FILE).orElseThrow())
                .stream().map(TestActivityTimelineAnySource::detail).toList();
        assertThat(Stream.concat(pieces.stream(), runs.stream()).toList()).allSatisfy(row -> {
            assertThat(row.get("start_detail")).isNotEmpty().isIn(labels);
            assertThat(row.get("end_detail")).isNotEmpty().isIn(labels);
        });
        assertThat(levels).filteredOn(row -> "event".equals(row.get("kind"))).isNotEmpty().allSatisfy(row -> {
            assertThat(row.get("start_detail")).isEqualTo(row.get("bar_label"));
            assertThat(row.get("start_event")).isEqualTo("process.start");
        });
    }

    @Test
    void aFlatIndexsCommandLineFieldIsFetchedAsItsEventsTextSoTheyRunAsCommands() {
        // A shell session's commands, their command lines in a field of their own, no text field.
        final List<String> commands = List.of("Get-ADUser -Filter *", "Export-Csv C:\\Temp\\users.csv",
                "Compress-Archive -Path C:\\Temp\\users.csv", "Copy-Item C:\\Temp\\users.zip");
        for (int i = 0; i < commands.size(); i++) {
            codes.add(new LinkedHashMap<>(Map.of("@timestamp", at("14:00") + i * 2 * 60_000L, "user", "pat",
                    "code", "process.start", "process.command_line", commands.get(i))));
        }
        final Map<String, Object> source = Map.of("index", "Codes", "user", "user", "event_type_field", "code",
                "type_roles", Map.of("process.start", "action"));

        json(mcp(), arguments(Map.of("sources", List.of(source), "view", "levels")));

        // One run of the four commands, each a level-3 row labelled by its command line.
        final List<Map<String, String>> levels = csv(files.content(FOLDER + ActivityTimelineTool.LEVELS_FILE)
                .orElseThrow());
        final Map<String, String> run = levels.stream()
                .filter(row -> "2".equals(row.get("level")) && row.get("how").startsWith("code: a run"))
                .findFirst()
                .orElseThrow(() -> new AssertionError("No run: " + levels));
        assertThat(run.get("events")).isEqualTo("4");
        assertThat(levels).filteredOn(row -> run.get("id").equals(row.get("parent")))
                .extracting(row -> row.get("bar_label"))
                // Each event in the imperative: its kind and its command.
                .containsExactly("Process.start Get-ADUser -Filter *",
                        "Process.start Export-Csv C:\\Temp\\users.csv",
                        "Process.start Compress-Archive -Path C:\\Temp\\users.csv",
                        "Process.start Copy-Item C:\\Temp\\users.zip");
    }

    @Test
    void noiseIsProposedOverMcpLeftOutOnTheUsersYesBeforeAnyModelCallAndKeptForTheNextRun() {
        week();
        // A beacon every 30 seconds for two hours, to one URL with no page: noise.
        for (int i = 0; i < 240; i++) {
            web(at("12:00") + i * 30_000L, "pat", "https://telemetry.example.net/ping");
        }
        final List<String> asked = new ArrayList<>();
        final ModelSideCalls model = model(asked, "[]");

        // Over MCP with no form: proposed, never left out.
        final Map<String, Object> listed = json(mcpWith(model), arguments(Map.of("view", "levels",
                ActivityTimelineTool.EFFORT_ARG, "thorough")));
        assertThat((Map<String, Object>) listed.get("noise_proposed")).satisfies(proposed -> assertThat(
                (List<Map<String, Object>>) proposed.get("patterns")).singleElement().satisfies(pattern ->
                assertThat(String.valueOf(pattern.get("pattern"))).startsWith("Events: View at "
                                                                              + "https://telemetry.example.net/ping "
                                                                              + "(240 events")));
        assertThat(listed).doesNotContainKey("excluded");
        final long itemsBefore = items(asked);
        assertThat(itemsBefore).isPositive();

        // In the chat, the user's yes (everything ticked, the default) leaves them out before the model is asked.
        asked.clear();
        final Questions questions = new Questions(Map.of(ActivityTimelineTool.EXCLUDE, List.of("noise-1"),
                ActivityTimelineTool.BEYOND_FORM, ActivityTimelineTool.LEVEL_STANDARD));
        final String text = tool.execute(ToolCalls.call(ToolName.ACTIVITY_TIMELINE.id(), JsonUtil.writeValueAsString(
                arguments(Map.of("view", "levels")), false)), chat(questions, model)).text();
        final Map<String, Object> noiseForm = questions.forms.stream()
                .filter(form -> ((Map<String, Object>) form.get("properties"))
                        .containsKey(ActivityTimelineTool.EXCLUDE))
                .findFirst().orElseThrow();
        assertThat((List<String>) ((Map<String, Object>) ((Map<String, Object>) noiseForm.get("properties"))
                .get(ActivityTimelineTool.EXCLUDE)).get("default")).containsExactly("noise-1");
        assertThat(text).contains("Left out as noise (the user's choices kept for this chat in " + TimelineNoise.FILE
                                  + "; an ## Exclusions line names its AGENTS doc or skill): 240 "
                                  + "event(s): Events: View at https://telemetry.example.net/ping 240.");
        assertThat(items(asked)).isLessThan(itemsBefore);
        assertThat(files.content(FOLDER + ActivityTimelineTool.EVENTS_FILE).orElseThrow())
                .doesNotContain("telemetry.example.net");

        // The next run, either view, starts without them and asks nothing.
        final int forms = questions.forms.size();
        final Map<String, Object> again = json(mcp(), arguments(Map.of()));
        assertThat((Map<String, Object>) again.get("excluded")).containsEntry("events", 240L);
        assertThat(again).doesNotContainKey("noise_proposed");
        assertThat(questions.forms).hasSize(forms);
    }

    @Test
    void anAgentsDocsExclusionsAreLeftOutWithNoFormSayingWhereAndAreNeverProposed() {
        week();
        for (int i = 0; i < 240; i++) {
            web(at("12:00") + i * 30_000L, "pat", "https://telemetry.example.net/ping?n=" + (i % 3));
        }
        web(at("13:00"), "pat", "https://supplier.example.com/catalogue");
        Mockito.when(agentInstructions.exclusionsRuled(Mockito.any(), Mockito.eq(EVENTS))).thenReturn(List.of(
                new InstructionRules.ExclusionRule("view", "https://telemetry.example.net/*", "/Indexes")));
        final Questions questions = new Questions(Map.of(ActivityTimelineTool.BEYOND_FORM,
                ActivityTimelineTool.LEVEL_STANDARD));

        final String text = tool.execute(ToolCalls.call(ToolName.ACTIVITY_TIMELINE.id(), JsonUtil.writeValueAsString(
                arguments(Map.of("view", "levels")), false)), chat(questions, model(new ArrayList<>(), "[]")))
                .text();

        // Applied first, with no noise form, said with the doc it is written in; the person's own visit kept.
        assertThat(questions.forms).noneMatch(form -> ((Map<String, Object>) form.get("properties"))
                .containsKey(ActivityTimelineTool.EXCLUDE));
        assertThat(text).contains("Events: view at https://telemetry.example.net/* (the AGENTS doc in /Indexes) 240")
                .doesNotContain("Looks like noise");
        final String eventsCsv = files.content(FOLDER + ActivityTimelineTool.EVENTS_FILE).orElseThrow();
        assertThat(eventsCsv).doesNotContain("telemetry.example.net").contains("supplier.example.com");
    }

    @Test
    void aWrittenPrefixExclusionIsSaidWithItsDistinctObjectsAndWhoLastEditedItsDoc() {
        week();
        for (int i = 0; i < 240; i++) {
            web(at("12:00") + i * 30_000L, "pat", "https://telemetry.example.net/ping?n=" + (i % 3));
        }
        final DocRef agents = new DocRef(DocumentationDoc.TYPE, "agents-uuid", "AGENTS");
        Mockito.when(agentInstructions.exclusionsRuled(Mockito.any(), Mockito.eq(EVENTS))).thenReturn(List.of(
                new InstructionRules.ExclusionRule("view", "https://telemetry.example.net/*", "/Indexes", agents)));
        Mockito.when(documentAccess.read(agents, DocumentationDoc.class)).thenReturn(Optional.of(
                new DocumentationDoc("agents-uuid", "AGENTS", null, null, Instant.parse("2026-11-20T09:00:00Z")
                        .toEpochMilli(), null, "jdoe", null, "## Exclusions")));

        final Map<String, Object> result = json(mcp(), arguments(Map.of()));

        assertThat((List<Map<String, Object>>) ((Map<String, Object>) result.get("excluded")).get("patterns"))
                .singleElement().satisfies(pattern -> assertThat(pattern)
                        .containsEntry("pattern", "Events: view at https://telemetry.example.net/* (the AGENTS doc in "
                                                  + "/Indexes, last edited by jdoe on 2026-11-20)")
                        .containsEntry("events", 240L)
                        .containsEntry("distinct_objects", 3L));
        final String text = tool.execute(ToolCalls.call(ToolName.ACTIVITY_TIMELINE.id(), JsonUtil.writeValueAsString(
                arguments(Map.of()), false)), chat(new Questions(Map.of()), model(new ArrayList<>(), "[]"))).text();
        assertThat(text).contains("(the AGENTS doc in /Indexes, last edited by jdoe on 2026-11-20) 240 (3 distinct "
                                  + "objects)");
    }

    @Test
    void aTimelineWithAQuarterOfItsEventsUnclassifiedLeadsIncompleteAndItsChartsAndSnapshotSaySo() {
        week();
        // Six events whose XML is gone (retention), so nothing classifies them.
        for (int i = 0; i < 6; i++) {
            events.add(new LinkedHashMap<>(Map.of("EventTime", at("11:0" + i), "UserId", "pat", "HostName", "ws-09",
                    "StreamId", STREAM, "EventId", 500L + i)));
        }

        final Map<String, Object> result = json(mcp(), arguments(Map.of()));

        assertThat(result.keySet().iterator().next()).isEqualTo("incomplete");
        assertThat(String.valueOf(((Map<String, Object>) result.get("incomplete")).get("lead")))
                .startsWith("Incomplete: 6 of 17 events (35%) weren't classified (Events 6)");
        assertThat((List<Map<String, Object>>) ((Map<String, Object>) result.get("view")).get("gantt_charts"))
                .isNotEmpty().allSatisfy(chart -> assertThat(String.valueOf(chart.get("title")))
                        .endsWith(" (incomplete)"));
        assertThat(JsonUtil.readValue(files.content(FOLDER + TimelineSnapshot.FILE).orElseThrow(),
                TimelineSnapshot.class).incomplete()).singleElement().asString().startsWith("6 of 17 events");
        final String text = tool.execute(ToolCalls.call(ToolName.ACTIVITY_TIMELINE.id(), JsonUtil.writeValueAsString(
                arguments(Map.of()), false)), chat(new Questions(Map.of()), model(new ArrayList<>(), "[]"))).text();
        assertThat(text).startsWith("Incomplete: 6 of 17 events");
    }

    @Test
    void aWholeTimelineHasNoIncompleteLead() {
        week();

        final Map<String, Object> result = json(mcp(), arguments(Map.of()));

        assertThat(result).doesNotContainKey("incomplete");
        assertThat(JsonUtil.readValue(files.content(FOLDER + TimelineSnapshot.FILE).orElseThrow(),
                TimelineSnapshot.class).incomplete()).isEmpty();
    }

    @Test
    void aTimelineWhoseReadingStoppedAtTheTimeLimitLeadsIncomplete() {
        week();
        // Each page of events takes longer than the call's whole time limit, so reading stops after the first.
        keyStreams = new SlowKeyStreams(streams, QUERY_TIME_LIMIT.toMillis() * 2);

        final Map<String, Object> result = json(withQueryTimeLimit(), arguments(Map.of()));

        assertThat(result.keySet().iterator().next()).isEqualTo("incomplete");
        assertThat(String.valueOf(((Map<String, Object>) result.get("incomplete")).get("lead")))
                .startsWith("Incomplete: ")
                .contains("not every event of the period was read (reading stopped at the time limit: narrow the "
                          + "period, or the sources' roles)");
        assertThat((List<Map<String, Object>>) ((Map<String, Object>) result.get("view")).get("gantt_charts"))
                .allSatisfy(chart -> assertThat(String.valueOf(chart.get("title"))).endsWith(" (incomplete)"));
        assertThat(JsonUtil.readValue(files.content(FOLDER + TimelineSnapshot.FILE).orElseThrow(),
                TimelineSnapshot.class).incomplete()).anySatisfy(reason -> assertThat(reason)
                .contains("reading stopped at the time limit"));
    }

    @Test
    void aSkillsExclusionsApplyToEverySource() {
        week();
        for (int i = 0; i < 240; i++) {
            web(at("12:00") + i * 30_000L, "pat", "https://telemetry.example.net/ping");
        }
        skill("""
                # User activity timeline

                Builds a timeline.

                ## Exclusions

                - View: https://telemetry.example.net/ping

                ## Steps

                1. Build it.
                """);

        final Map<String, Object> result = json(mcp(), arguments(Map.of("skill", "User activity timeline")));

        assertThat((Map<String, Object>) result.get("excluded")).containsEntry("events", 240L);
        assertThat(result).doesNotContainKey("noise_proposed");
        assertThat(String.valueOf(((Map<String, Object>) result.get("excluded")).get("patterns")))
                .contains("View at https://telemetry.example.net/ping (the skill 'User activity timeline')");
    }

    @Test
    void theCallsKeepFieldsAreReadWithTheEventsAndWrittenAsColumnsOfEventsCsv() {
        week();
        web(at("12:00"), "pat", "https://supplier.example.com/catalogue");
        events.getLast().put("url", "https://supplier.example.com/catalogue");

        final Map<String, Object> result = json(mcp(), arguments(Map.of("keep_fields", List.of("url"))));

        assertThat((Map<String, Object>) result.get("kept_fields")).containsEntry("columns", List.of("url"))
                .containsEntry("by_source", Map.of("Events", List.of("url")))
                .doesNotContainKey("not_kept");
        // Fetched in the source's one scan.
        assertThat(streams.scanned()).allSatisfy(side -> assertThat(side.index()).isEqualTo(EVENTS));
        final List<Map<String, String>> rows = csv(files.content(FOLDER + ActivityTimelineTool.EVENTS_FILE)
                .orElseThrow());
        assertThat(rows.getFirst()).containsKey("url");
        assertThat(rows).extracting(row -> row.get("url")).contains("https://supplier.example.com/catalogue", "");
    }

    @Test
    void aMultiValuedKeptFieldKeepsEveryValueJoinedInItsCellAndCounted() {
        week();
        web(at("12:00"), "pat", "https://supplier.example.com/catalogue");
        events.getLast().put("url", List.of("https://a.example.org/", "https://b.example.org/"));
        web(at("12:10"), "pat", "https://supplier.example.com/one");
        events.getLast().put("url", "https://supplier.example.com/one");
        // Values holding the separator's comma, a backslash and a bar: escaped, so table split gives them back.
        web(at("12:20"), "pat", "https://supplier.example.com/two");
        events.getLast().put("url", List.of("https://c.example.org/?q=a,b", "C:\\temp", "x | y"));

        final Map<String, Object> result = json(mcp(), arguments(Map.of("keep_fields", List.of("url"))));

        assertThat(((Map<String, Object>) result.get("kept_fields")).get("multi_valued")).asString()
                .contains("url is multi-valued: an event's values are joined with ', ' in its cell (a comma in a "
                          + "value written \\, and a backslash \\\\; table split gives a row a value), counted "
                          + "in url_count (in the order the index gives them; Elasticsearch gives a document's "
                          + "own order, a repeated value kept)")
                .doesNotContain("unordered");
        final List<Map<String, String>> rows = csv(files.content(FOLDER + ActivityTimelineTool.EVENTS_FILE)
                .orElseThrow());
        assertThat(rows.getFirst()).containsKeys("url", "url_count");
        assertThat(rows).extracting(row -> row.get("url"), row -> row.get("url_count"))
                .contains(tuple("https://a.example.org/, https://b.example.org/", "2"),
                        tuple("https://supplier.example.com/one", "1"), tuple("", "0"),
                        tuple("https://c.example.org/?q=a\\,b, C:\\\\temp, x | y", "3"));
    }

    @Test
    void anObjectNamedInKeepFieldsIsWrittenWholeToEventsJsonlByTheEventsIdsAndOnlyThen() {
        week();
        final ElasticDocumentPages documents = Mockito.mock(ElasticDocumentPages.class);
        Mockito.when(documents.page(Mockito.any())).thenAnswer(invocation -> new ElasticDocumentPages.Page(
                invocation.<ElasticDocumentPages.PageRequest>getArgument(0).ids().stream()
                        .map(id -> new ElasticDocumentPages.Hit(id, Map.of("host", Map.of("name", "ws-" + id)),
                                null))
                        .toList(), null, "{}", 1));
        tool.setDocumentPages(() -> documents);

        // host is an object of the index (host.name): kept whole, not a column.
        final Map<String, Object> result = json(mcp(), arguments(Map.of("keep_fields", List.of("host"))));

        final Map<String, Object> keptFields = (Map<String, Object>) result.get("kept_fields");
        final Map<String, Object> whole = (Map<String, Object>) keptFields.get("whole");
        assertThat(whole).containsEntry("fields", List.of("host")).containsEntry("file", TimelineWholeFields.FILE);
        assertThat(String.valueOf(whole.get("said"))).contains("host kept whole, as the source holds it, in "
                                                               + "events.jsonl");
        assertThat(keptFields).doesNotContainKey("not_kept");
        final List<String> lines = files.content(FOLDER + TimelineWholeFields.FILE).orElseThrow().lines().toList();
        assertThat(lines).isNotEmpty().allSatisfy(line -> assertThat(line).startsWith("{\"StreamId\":\"" + STREAM
                                                                                       + "\",\"EventId\":")
                .contains("\"host\":{\"name\":\"ws-"));
        assertThat(csv(files.content(FOLDER + ActivityTimelineTool.EVENTS_FILE).orElseThrow()).getFirst().keySet())
                .containsExactlyInAnyOrderElementsOf(TimelineTables.EVENT_COLUMNS);

        // Nothing named whole: nothing read, and the last run's file removed.
        Mockito.clearInvocations(documents);
        json(mcp(), arguments(Map.of()));
        assertThat(files.content(FOLDER + TimelineWholeFields.FILE)).isEmpty();
        Mockito.verifyNoInteractions(documents);
    }

    @Test
    void aCallsKeepFieldNoSourceHasIsRefusedBeforeTheEventsAreRead() {
        week();

        final String text = tool.execute(ToolCalls.call(ToolName.ACTIVITY_TIMELINE.id(), JsonUtil.writeValueAsString(
                arguments(Map.of("keep_fields", List.of("url", "bytes_out"))), false)), mcp()).text();

        assertThat(text).contains("keep_fields names bytes_out, which no source has");
        assertThat(files.content(FOLDER + ActivityTimelineTool.EVENTS_FILE)).isEmpty();
    }

    @Test
    void aSkillsAndAnAgentsDocsFieldsToKeepAreAppliedAndAFieldTheIndexLacksIsSaid() {
        week();
        web(at("12:00"), "pat", "https://supplier.example.com/catalogue");
        events.getLast().put("url", "https://supplier.example.com/catalogue");
        events.getLast().put("host.name", "ws-09.corp");
        skill("""
                # User activity timeline

                Builds a timeline.

                ## Fields to keep

                - Events: url, bytes_out

                ## Steps

                1. Build it.
                """);
        Mockito.when(agentInstructions.keptFieldsRuled(Mockito.any(), Mockito.eq(EVENTS))).thenReturn(List.of(
                new InstructionRules.KeepFieldsRule(InstructionRules.ANY_SOURCE, List.of("host.name"), "/Indexes")));

        final Map<String, Object> result = json(mcp(), arguments(Map.of("skill", "User activity timeline")));

        final Map<String, Object> kept = (Map<String, Object>) result.get("kept_fields");
        assertThat(kept).containsEntry("columns", List.of("host.name", "url"));
        assertThat((List<String>) kept.get("not_kept")).containsExactly("bytes_out (the skill 'User activity "
                                                                       + "timeline'): Events has no such field, so "
                                                                       + "it isn't kept.");
        final List<Map<String, String>> rows = csv(files.content(FOLDER + ActivityTimelineTool.EVENTS_FILE)
                .orElseThrow());
        assertThat(rows).anySatisfy(row -> assertThat(row).containsEntry("host.name", "ws-09.corp")
                .containsEntry("url", "https://supplier.example.com/catalogue"));
    }

    @Test
    void aFlatIndexsUnmappedFieldsAreNamedThenAskedForInALaterCallAndOfferedAsFieldsLines() {
        for (int i = 0; i < 6; i++) {
            final Map<String, Object> doc = new LinkedHashMap<>();
            doc.put("EventTime", at("09:0" + i));
            doc.put("UserName", "pat");
            doc.put("Host", "ws-09");
            doc.put("EventTypeName", i % 2 == 0
                    ? "logon"
                    : "logoff");
            doc.put("Object", "app");
            // Its schema element, so the probe reads it, not the codes, as the events' element.
            doc.put("Element", "Authenticate");
            doc.put("StreamId", STREAM);
            doc.put("EventId", (long) ++eventId);
            flat.add(doc);
        }
        final Map<String, Object> sources = Map.of("sources", List.of(Map.of("index", "Flat")), "user_field",
                "nobody");

        // In the chat, with the user given: the rest named for the calling model, nothing asked yet.
        final Questions questions = new Questions(Map.of("index_1_event_type", "EventTypeName",
                ActivityTimelineTool.BEYOND_FORM, ActivityTimelineTool.LEVEL_STANDARD));
        final Map<String, Object> given = Map.of("sources", List.of(Map.of("index", "Flat", "user", "UserName")));
        final String first = tool.execute(ToolCalls.call(ToolName.ACTIVITY_TIMELINE.id(), JsonUtil.writeValueAsString(
                arguments(given), false)), chat(questions, model(new ArrayList<>(), "{}"))).text();
        assertThat(first).contains("Flat: not mapped: event type (maybe EventTypeName), host (maybe Host), object "
                                   + "(maybe Object); give them in the call's sources ({index, event_type_field, host, "
                                   + "object})");
        assertThat(questions.forms).noneMatch(form -> ((Map<String, Object>) form.get("properties"))
                .containsKey("index_1_event_type"));

        // A later call still leaving the event type unmapped: the likely field put to the user, used, and offered.
        final String second = tool.execute(ToolCalls.call(ToolName.ACTIVITY_TIMELINE.id(), JsonUtil.writeValueAsString(
                arguments(given), false)), chat(questions, model(new ArrayList<>(), "{}"))).text();
        final Map<String, Object> asked = questions.forms.stream()
                .filter(form -> ((Map<String, Object>) form.get("properties")).containsKey("index_1_event_type"))
                .findFirst().orElseThrow();
        assertThat((Map<String, Object>) ((Map<String, Object>) asked.get("properties")).get("index_1_event_type"))
                .containsEntry("default", "EventTypeName");
        assertThat(second).contains("`- event type: EventTypeName`").doesNotContain("event type (maybe EventTypeName)");

        // Kept for the chat: the next call uses it and asks nothing.
        final int forms = questions.forms.size();
        tool.execute(ToolCalls.call(ToolName.ACTIVITY_TIMELINE.id(), JsonUtil.writeValueAsString(arguments(given),
                false)), chat(questions, model(new ArrayList<>(), "{}")));
        assertThat(questions.forms.stream().filter(form -> ((Map<String, Object>) form.get("properties"))
                .containsKey("index_1_event_type"))).hasSize(1);
        assertThat(questions.forms.size()).isGreaterThanOrEqualTo(forms);

        // Over MCP, no user field: refused, naming the likely one and the other things not mapped, so one more call
        // can give them all.
        assertThat(tool.execute(ToolCalls.call(ToolName.ACTIVITY_TIMELINE.id(), JsonUtil.writeValueAsString(
                arguments(sources), false)), mcp()).text()).contains("no field holding the user was found (maybe "
                                                                      + "UserName); also not mapped: host (maybe "
                                                                      + "Host), object (maybe Object)",
                "Call again with sources=[{index:'Flat', user:'UserName', host:'Host', object:'Object'}] once the "
                + "roles are right");
    }

    @Test
    void aSourceWithNoUserBesideOneReadSaysHowToAddItAndTheTimelineIsDrawnWithoutIt() {
        badge("08:00", "badge.enter", "HQ", "L2", "north");
        badge("10:00", "badge.leave", "HQ", "L2", "south");
        for (int i = 0; i < 2; i++) {
            final Map<String, Object> doc = new LinkedHashMap<>();
            doc.put("EventTime", at("09:0" + i));
            doc.put("UserName", "pat");
            doc.put("Host", "ws-09");
            doc.put("StreamId", STREAM);
            doc.put("EventId", (long) ++eventId);
            flat.add(doc);
        }
        final Map<String, Object> arguments = arguments(Map.of("sources", List.of(Map.of("index", "Codes", "user",
                "user", "event_type_field", "code", "type_roles", Map.of("badge.enter", "period_start on_site by Site, "
                + "Zone", "badge.leave", "period_end on_site by Site, Zone")), Map.of("index", "Flat")), "user_field",
                "nobody"));

        final String text = tool.execute(ToolCalls.call(ToolName.ACTIVITY_TIMELINE.id(), JsonUtil.writeValueAsString(
                arguments, false)), mcp()).text();

        // The guesses not used: Flat left out, with the source to add once its roles are right.
        assertThat(text).contains("\"events\":2", "no field holding the user was found (maybe UserName); also "
                                  + "not mapped: event type (maybe EventTypeName), host (maybe Host), object (maybe "
                                  + "Object); once the roles are right, add {index:'Flat', user:'UserName', "
                                  + "event_type_field:'EventTypeName', host:'Host', object:'Object'} to the call's "
                                  + "sources").doesNotContain("Call again with sources=");
    }

    @Test
    void anUnmappedEventTypeSaysHowManyEventsAreUnclassifiedWithoutIt() {
        // Otherwise, with the user, host and object given as the hint says and the event type passed over, most events
        // are unclassified with no periods and nothing says why.
        for (int i = 0; i < 4; i++) {
            final Map<String, Object> doc = new LinkedHashMap<>();
            doc.put("EventTime", at("09:0" + i));
            doc.put("UserName", "pat");
            doc.put("EventTypeName", "badge.enter");
            doc.put("StreamId", STREAM);
            doc.put("EventId", (long) ++eventId);
            flat.add(doc);
        }

        final String text = tool.execute(ToolCalls.call(ToolName.ACTIVITY_TIMELINE.id(), JsonUtil.writeValueAsString(
                arguments(Map.of("sources", List.of(Map.of("index", "Flat", "user", "UserName", "host", "Host",
                        "object", "Object")))), false)), mcp()).text();

        assertThat(text).contains("event type (maybe EventTypeName)", "(without the event type, 4 of 4 event(s) are "
                                                                       + "unclassified: no role, so no session or "
                                                                       + "period of them)");
    }

    @Test
    void aSourceWithNoObjectOrTitleFieldSaysSoWithItsLikelyFieldsWhenCharacterising() {
        // Otherwise, with only the user's field given, no thematic span or theme is formed of the sites visited, and
        // the result doesn't say why.
        for (int i = 0; i < 4; i++) {
            final Map<String, Object> doc = new LinkedHashMap<>();
            doc.put("EventTime", at("09:0" + i));
            doc.put("UserName", "pat");
            doc.put("EventTypeName", "web.get");
            doc.put("Object", "homes.example.com.au");
            doc.put("StreamId", STREAM);
            doc.put("EventId", (long) ++eventId);
            flat.add(doc);
        }
        final Map<String, Object> userOnly = Map.of("index", "Flat", "user", "UserName", "event_type_field",
                "EventTypeName", "type_roles", Map.of("web.get", "action"));
        final Map<String, Object> withObject = new LinkedHashMap<>(userOnly);
        withObject.put("object", "Object");

        final String characterised = tool.execute(ToolCalls.call(ToolName.ACTIVITY_TIMELINE.id(),
                JsonUtil.writeValueAsString(arguments(Map.of("sources", List.of(userOnly), "characterise", true)),
                        false)), mcp()).text();
        final String detail = tool.execute(ToolCalls.call(ToolName.ACTIVITY_TIMELINE.id(), JsonUtil.writeValueAsString(
                arguments(Map.of("sources", List.of(userOnly))), false)), mcp()).text();
        final String given = tool.execute(ToolCalls.call(ToolName.ACTIVITY_TIMELINE.id(), JsonUtil.writeValueAsString(
                arguments(Map.of("sources", List.of(withObject), "characterise", true)), false)), mcp()).text();
        final String inChat = tool.execute(ToolCalls.call(ToolName.ACTIVITY_TIMELINE.id(), JsonUtil.writeValueAsString(
                arguments(Map.of("sources", List.of(userOnly), "characterise", true)), false)), chat(new Questions(
                Map.of(ActivityTimelineTool.BEYOND_FORM, ActivityTimelineTool.LEVEL_STANDARD)),
                model(new ArrayList<>(), "{}"))).text();

        // Said once, its likely fields named, and the object not named again among the things not mapped.
        assertThat(characterised).contains("this call mapped no object or title field, so its events have nothing "
                                           + "to group into tasks or themes (maybe Object",
                "give one in the call's sources ({index, object} or {index, title})")
                .contains("not mapped: host (maybe Host)")
                .doesNotContain("object (maybe Object)");
        // Not characterising: nothing to group, so only the things not mapped, as before.
        assertThat(detail).doesNotContain("no object or title field").contains("object (maybe Object)");
        assertThat(given).doesNotContain("no object or title field");
        // In a chat's result, a line of the source's.
        assertThat(inChat).contains("- Flat: this call mapped no object or title field, so its events have "
                                    + "nothing to group into tasks or themes (maybe Object");
    }

    @Test
    void noiseTheUserDeclinedSaysACallAgainAsksAgain() {
        week();
        for (int i = 0; i < 240; i++) {
            web(at("12:00") + i * 30_000L, "pat", "https://telemetry.example.net/ping");
        }
        final Questions questions = new Questions(Map.of(ActivityTimelineTool.BEYOND_FORM,
                ActivityTimelineTool.LEVEL_STANDARD), ActivityTimelineTool.EXCLUDE);

        final String text = tool.execute(ToolCalls.call(ToolName.ACTIVITY_TIMELINE.id(), JsonUtil.writeValueAsString(
                arguments(Map.of("view", "levels")), false)), chat(questions, model(new ArrayList<>(), "[]")))
                .text();

        // The model told the noise is still in has the way to leave it out.
        assertThat(text).contains("Looks like noise, not left out (" + TimelineResult.DECLINED_NOISE + "):")
                .doesNotContain("Left out as noise");
        assertThat(files.content(FOLDER + ActivityTimelineTool.EVENTS_FILE).orElseThrow())
                .contains("telemetry.example.net");
    }

    /// A task in no theme crossing midnight in day rows would otherwise stay one row and hold both days' pieces of its
    /// activities. It is cut there as a theme's piece is, each part holding its events in its time and the activities'
    /// pieces of its day; one continuous lane cuts nowhere.
    @Test
    void aTaskInNoThemeOverMidnightInDayRowsIsAPartADayEachHoldingItsDaysActivities() {
        final long midnight = Instant.parse("2026-11-11T00:00:00Z").toEpochMilli();
        // Interleaved visits to two sites either side of midnight: an activity period each, merged in code by their
        // domains, in no theme.
        web(midnight - 6 * 60_000, "pat", "https://a.example.com/x");
        web(midnight - 3 * 60_000, "pat", "https://b.example.org/");
        web(midnight + 3 * 60_000, "pat", "https://www.a.example.com/y");
        web(midnight + 6 * 60_000, "pat", "https://b.example.org/2");

        json(mcp(), arguments(Map.of("view", "levels", "time_to", "2026-11-11T18:00:00Z")));

        final List<Map<String, String>> levels = csv(files.content(FOLDER + ActivityTimelineTool.LEVELS_FILE)
                .orElseThrow());
        final List<Map<String, String>> tasks = levels.stream()
                .filter(row -> "2".equals(row.get("level")) && row.get("bar_label").startsWith("View example.com"))
                .toList();
        assertThat(tasks).allSatisfy(row -> assertThat(row.get("theme")).isEmpty());
        assertThat(tasks).extracting(row -> row.get("id"), row -> row.get("day"), row -> row.get("start"),
                        row -> row.get("end"), row -> row.get("events"))
                .containsExactly(org.assertj.core.groups.Tuple.tuple("m1", "2026-11-10", "2026-11-10T23:54:00Z",
                                "2026-11-11T00:00:00Z", "1"),
                        org.assertj.core.groups.Tuple.tuple("m1_2", "2026-11-11", "2026-11-11T00:00:00Z",
                                "2026-11-11T00:06:00Z", "1"));
        // Each activity's piece under its day's part.
        assertThat(levels).filteredOn(row -> "3".equals(row.get("level")) && row.get("parent").startsWith("m1"))
                .allSatisfy(row -> assertThat(row.get("parent")).isEqualTo(row.get("day").equals("2026-11-10")
                        ? "m1"
                        : "m1_2"))
                .extracting(row -> row.get("id"))
                .containsExactlyInAnyOrder("s1", "s3");
        assertThat(LevelsInvariants.checkAll(files)).isPositive();

        // One continuous lane cuts nowhere.
        json(mcp(), arguments(Map.of("view", "levels", "time_to", "2026-11-11T18:00:00Z", "lanes", "theme")));
        assertThat(csv(files.content(FOLDER + ActivityTimelineTool.LEVELS_FILE).orElseThrow()))
                .filteredOn(row -> "2".equals(row.get("level")) && row.get("bar_label").startsWith("View example.com"))
                .extracting(row -> row.get("id"), row -> row.get("events"))
                .containsExactly(org.assertj.core.groups.Tuple.tuple("m1", "2"));
        assertThat(LevelsInvariants.checkAll(files)).isPositive();
    }

    @Test
    void theActivitiesViewHasThreeLevelsEachSpanNamingItsParentAndEveryEventItsSpans() {
        week();
        // Interleaved visits to two sites: an activity period each, merged in code by their domains.
        web(at("13:00"), "pat", "https://a.example.com/x");
        web(at("13:03"), "pat", "https://b.example.org/");
        web(at("13:06"), "pat", "https://www.a.example.com/y");
        web(at("13:09"), "pat", "https://b.example.org/2");

        final Map<String, Object> result = json(mcp(), arguments(Map.of("view", "levels")));

        final List<Map<String, String>> levels = csv(files.content(FOLDER + ActivityTimelineTool.LEVELS_FILE)
                .orElseThrow());
        assertThat(levels).extracting(row -> row.get("level")).contains("2", "3");
        final List<Map<String, String>> merged = levels.stream()
                .filter(row -> "2".equals(row.get("level")))
                .toList();
        // Labelled by what was done and what they share, as a span is (not the shared value alone).
        assertThat(merged).extracting(row -> row.get("bar_label")).contains("View example.com (2 events)",
                "View example.org (2 events)");
        // Their activity, which the model didn't name, labelled by them: the most events first.
        assertThat(levels).filteredOn(row -> "1".equals(row.get("level")) && merged.stream()
                        .anyMatch(child -> row.get("id").equals(child.get("parent"))))
                .extracting(row -> row.get("bar_label"))
                .allSatisfy(label -> assertThat(label).contains("View example.com").doesNotContain("https://"));
        assertThat(merged).allSatisfy(row -> assertThat(row.get("how")).startsWith("code: sharing "));
        // What was done in each row of every level, as its events' labels lead with it, for the chart's "By action"
        // colours.
        assertThat(merged).extracting(row -> row.get(TimelineTables.ACTION)).containsOnly("View");
        assertThat(levels).extracting(row -> row.get(TimelineTables.ACTION)).contains("View", "Send", "Execute")
                .doesNotContainNull().allSatisfy(action -> assertThat(action).isNotBlank());
        // Each finer row names its parent; each merged span's events are the events naming it, by count.
        final List<Map<String, String>> events = csv(files.content(FOLDER + ActivityTimelineTool.EVENTS_FILE)
                .orElseThrow());
        for (final Map<String, String> row : merged) {
            assertThat(levels).filteredOn(child -> row.get("id").equals(child.get("parent")))
                    .hasSizeGreaterThanOrEqualTo(2)
                    .allSatisfy(child -> assertThat(child.get("level")).isEqualTo("3"));
            assertThat(events).filteredOn(event -> row.get("id").equals(event.get("task")))
                    .hasSize(Integer.parseInt(row.get("events")))
                    .allSatisfy(event -> assertThat(event.get("StreamId")).isNotEmpty());
        }
        // Every finest span's event count is its member events'.
        levels.stream().filter(row -> "3".equals(row.get("level")) && row.get("id").startsWith("s"))
                .forEach(row -> assertThat(events).filteredOn(event -> List.of(event.get("span").split(" "))
                        .contains(row.get("id"))).hasSize(Integer.parseInt(row.get("events"))));
        // What each was made of, in its row: a merged span's spans (its children), a finest span's events; code's
        // rows have no reason of the model's.
        for (final Map<String, String> row : merged) {
            assertThat(List.of(row.get("made_of").split("; "))).containsExactlyInAnyOrderElementsOf(levels.stream()
                    .filter(child -> row.get("id").equals(child.get("parent")))
                    .map(child -> child.get("id"))
                    .toList());
            assertThat(row.get("reason")).isEmpty();
        }
        levels.stream().filter(row -> "3".equals(row.get("level")) && row.get("id").startsWith("s"))
                .forEach(row -> assertThat(row.get("made_of").split("; "))
                        .hasSize(Integer.parseInt(row.get("events")))
                        .allSatisfy(ref -> assertThat(ref).startsWith(STREAM + ":")));
        // A finest span's start and end details: what its first and last events were of (their object, else their
        // title), for its bar's tooltip in the chat; the broader rows have none.
        final List<Map<String, String>> finest = levels.stream()
                .filter(row -> "3".equals(row.get("level")) && row.get("id").startsWith("s"))
                .toList();
        assertThat(finest).isNotEmpty();
        for (final Map<String, String> row : finest) {
            final List<Map<String, String>> members = events.stream()
                    .filter(event -> List.of(event.get("span").split(" ")).contains(row.get("id")))
                    .toList();
            final String first = members.stream().map(event -> event.get("time")).min(String::compareTo)
                    .orElseThrow();
            final String last = members.stream().map(event -> event.get("time")).max(String::compareTo)
                    .orElseThrow();
            // The event each starts and ends at, its ref's (an activity span ends at the event after its own, e.g. a
            // lock, not at its own last event), else its own first and last.
            assertThat(row.get("start_detail")).isIn(edgeLabels(events, members, row.get("start_ref"), first));
            assertThat(row.get("end_detail")).isIn(edgeLabels(events, members, row.get("end_ref"), last));
        }
        assertThat(finest).anySatisfy(row -> assertThat(events).noneMatch(event -> row.get("end_ref").equals(
                event.get("StreamId") + ":" + event.get("EventId")) && List.of(event.get("span").split(" "))
                .contains(row.get("id"))));
        // The site visits' are their addresses.
        assertThat(finest).extracting(row -> row.get("start_detail")).anySatisfy(detail -> assertThat(detail)
                .contains("example."));
        // A merged span's are its first and last events' labels too, and an activity's those of the events it starts
        // and ends at (not only the events' kinds).
        for (final Map<String, String> row : merged) {
            final List<Map<String, String>> members = events.stream()
                    .filter(event -> row.get("id").equals(event.get("task")))
                    .toList();
            final String first = members.stream().map(event -> event.get("time")).min(String::compareTo)
                    .orElseThrow();
            assertThat(row.get("start_detail")).isNotEmpty().isIn(members.stream()
                    .filter(event -> first.equals(event.get("time"))).map(TestActivityTimelineAnySource::detail)
                    .toList());
            // Its end is its last span's: the event that span ends at.
            assertThat(row.get("end_detail")).isNotEmpty().isIn(finest.stream()
                    .filter(span -> row.get("id").equals(span.get("parent")) && row.get("end").equals(span.get("end")))
                    .map(span -> span.get("end_detail"))
                    .toList());
        }
        final List<String> labels = events.stream().map(TestActivityTimelineAnySource::detail).toList();
        // And the detail spans' rows, for a chart of spans.csv.
        final List<Map<String, String>> spans = csv(files.content(FOLDER + ActivityTimelineTool.SPANS_FILE)
                .orElseThrow()).stream().filter(row -> "actor".equals(row.get("role"))
                                                       && !"period".equals(row.get("kind"))).toList();
        assertThat(spans).isNotEmpty().allSatisfy(row -> {
            assertThat(row.get("start_detail")).isNotEmpty().isIn(labels);
            assertThat(row.get("end_detail")).isNotEmpty().isIn(labels);
        });
        assertThat(((Map<String, Object>) result.get("levels")).get("made_of"))
                .isEqualTo(TimelineResult.WORKINGS_SAID);
        assertThat(((Map<String, Object>) result.get("files")).get("membership"))
                .isEqualTo(TimelineResult.MEMBERSHIP);
    }

    // What an event of events.csv was of: its object, else its title.
    // An event's label in the imperative, as events.csv gives it.
    private static String detail(final Map<String, String> event) {
        return event.get("label");
    }

    // The labels a span's start (or end) may name: the event its ref names, where events.csv holds it, else those of
    // its own events at its first (or last) time.
    private static List<String> edgeLabels(final List<Map<String, String>> events,
                                           final List<Map<String, String>> members,
                                           final String ref,
                                           final String time) {
        final List<String> atRef = events.stream()
                .filter(event -> NullSafe.isNonBlankString(ref)
                                 && ref.equals(event.get("StreamId") + ":" + event.get("EventId")))
                .map(TestActivityTimelineAnySource::detail)
                .toList();
        return atRef.isEmpty()
                ? members.stream().filter(event -> time.equals(event.get("time")))
                        .map(TestActivityTimelineAnySource::detail).toList()
                : atRef;
    }

    @Test
    void theDetailViewsLanesAreAsChosenAndTheCandidatesCounted() {
        docExtras.put("url", "zone-a");
        week();
        docExtras.put("url", "zone-b");
        event("11:00", "View", null, null, Map.of("Resource/URL", "https://b.example.org/"),
                "https://b.example.org/");
        event("11:05", "View", null, null, Map.of("Resource/URL", "https://b.example.org/x"),
                "https://b.example.org/x");

        // By an indexed field, fetched in the one scan.
        final Map<String, Object> byField = json(mcp(), arguments(Map.of("lanes", "url")));
        final Map<String, Object> view = (Map<String, Object>) byField.get("view");
        assertThat((List<Map<String, Object>>) view.get("gantt_charts")).singleElement().satisfies(chart ->
                assertThat(chart).containsEntry("lane", "lane").containsEntry("title", "pat: spans by url"));
        final Map<String, Object> lanes = (Map<String, Object>) view.get("lanes");
        assertThat(lanes).containsEntry("by", "url").containsEntry("title", "url");
        assertThat((List<Map<String, Object>>) lanes.get("lane_candidates")).extracting(one -> one.get("lanes"),
                        one -> one.get("values"), one -> one.get("events_covered_percent"))
                .contains(tuple("url", 2L, 100L), tuple("host", 1L, 100L), tuple("account", 1L, 100L));
        final List<Map<String, String>> spans = csv(files.content(FOLDER + ActivityTimelineTool.SPANS_FILE)
                .orElseThrow()).stream().filter(row -> "actor".equals(row.get("role"))
                                                       && !"period".equals(row.get("kind"))).toList();
        assertThat(spans).isNotEmpty().allSatisfy(row -> {
            assertThat(row.get("lane")).isIn("zone-a", "zone-b", "zone-a + zone-b", "zone-b + zone-a");
            assertThat(row.get("account")).isEqualTo("pat");
        });
        assertThat(spans).extracting(row -> row.get("lane")).contains("zone-b");

        // By account, a pair and combined.
        json(mcp(), arguments(Map.of("lanes", "account")));
        assertThat(actorLanes()).containsOnly("pat");
        json(mcp(), arguments(Map.of("lanes", "host+account")));
        assertThat(actorLanes()).containsOnly("ws-09 / pat");
        final Map<String, Object> combined = json(mcp(), arguments(Map.of("lanes", "combined")));
        assertThat(actorLanes()).containsOnly("pat");
        assertThat(csv(files.content(FOLDER + ActivityTimelineTool.SPANS_FILE).orElseThrow()))
                .filteredOn(row -> "actor".equals(row.get("role")) && !"period".equals(row.get("kind")))
                .allSatisfy(row -> assertThat(row.get("label")).endsWith(" · ws-09 · Events · pat"));
        assertThat((Map<String, Object>) ((Map<String, Object>) combined.get("view")).get("lanes"))
                .containsEntry("by", "combined").containsEntry("title", TimelineLaneTitles.COMBINED);
    }

    @Test
    void lanesByAMultiValuedFieldDrawASpanInEachValuesLaneAndSaySo() {
        docExtras.put("url", List.of("zone-a", "zone-b"));
        week();

        final Map<String, Object> result = json(mcp(), arguments(Map.of("lanes", "url")));

        assertThat(String.valueOf(((Map<String, Object>) result.get("view")).get("lanes")))
                .contains("Lanes by url, which some events hold several values of: a span is drawn in each of "
                          + "its values' lanes");
        final List<Map<String, String>> spans = csv(files.content(FOLDER + ActivityTimelineTool.SPANS_FILE)
                .orElseThrow()).stream().filter(row -> "actor".equals(row.get("role"))
                                                       && !"period".equals(row.get("kind"))).toList();
        assertThat(spans).isNotEmpty().extracting(row -> row.get("lane")).containsOnly("zone-a", "zone-b");
        // Each span once a lane: in both.
        final Map<String, List<String>> lanesBySpan = new LinkedHashMap<>();
        spans.forEach(row -> lanesBySpan.computeIfAbsent(row.get("span"), k -> new ArrayList<>())
                .add(row.get("lane")));
        assertThat(lanesBySpan.values()).allSatisfy(lanes -> assertThat(lanes)
                .containsExactlyInAnyOrder("zone-a", "zone-b"));
        assertThat((List<Map<String, Object>>) ((Map<String, Object>) ((Map<String, Object>) result.get("view"))
                .get("lanes")).get("lane_candidates")).extracting(one -> one.get("lanes"), one -> one.get("values"))
                .contains(tuple("url", 2L));
    }

    // The week on one host, every event with a url in one of two zones.
    private void oneHostTwoZones() {
        docExtras.put("url", "zone-a");
        week();
        docExtras.put("url", "zone-b");
        event("11:00", "View", null, null, Map.of("Resource/URL", "https://b.example.org/"),
                "https://b.example.org/");
        event("11:05", "View", null, null, Map.of("Resource/URL", "https://b.example.org/x"),
                "https://b.example.org/x");
    }

    // The forms asked holding the lanes' field.
    private static List<Map<String, Object>> lanesForms(final Questions questions) {
        return questions.forms.stream()
                .filter(form -> ((Map<String, Object>) form.get("properties")).containsKey(LANES))
                .toList();
    }

    @Test
    void oneHostsLanesAreAskedForInTheChatTheRecommendationFirstWithItsCounts() {
        oneHostTwoZones();
        final Questions questions = new Questions(Map.of(LANES, URL_RECOMMENDED));

        final String text = tool.execute(ToolCalls.call(ToolName.ACTIVITY_TIMELINE.id(), JsonUtil.writeValueAsString(
                arguments(Map.of("keep_fields", List.of("url"))), false)), chat(questions, ModelSideCalls.NONE))
                .text();

        assertThat(lanesForms(questions)).singleElement().satisfies(form -> {
            final Map<String, Object> field = (Map<String, Object>) ((Map<String, Object>) form.get("properties"))
                    .get(LANES);
            assertThat((List<String>) field.get("enum")).containsExactlyElementsOf(URL_CHOICES);
            assertThat(field).containsEntry("default", URL_RECOMMENDED);
            assertThat(questions.intros.get(questions.forms.indexOf(form))).startsWith("All ")
                    .endsWith(" span(s) are on one host (ws-09), so the spans view would be one lane. How should "
                              + "its lanes be laid out?");
        });
        assertThat(text).contains("Lanes by url (2 lanes), as the user chose in the form");
        assertThat(actorLanes()).isNotEmpty().allSatisfy(lane -> assertThat(lane).isIn("zone-a", "zone-b",
                "zone-a + zone-b", "zone-b + zone-a")).contains("zone-b");
    }

    @Test
    void oneHostsLanesStayByHostWhereTheUserDeclinesTheFormAndTheResultNamesTheRecommendation() {
        oneHostTwoZones();
        final Questions questions = new Questions(Map.of(), LANES);

        final String text = tool.execute(ToolCalls.call(ToolName.ACTIVITY_TIMELINE.id(), JsonUtil.writeValueAsString(
                arguments(Map.of("keep_fields", List.of("url"))), false)), chat(questions, ModelSideCalls.NONE))
                .text();

        assertThat(lanesForms(questions)).hasSize(1);
        assertThat(text).contains("Lanes by host (1 lane). Recommended: url (2 values, 100% of events).");
        assertThat(actorLanes()).containsOnly("ws-09");
    }

    @Test
    void withNoFormTheLanesStayByHostAndTheResultNamesTheRecommendation() {
        oneHostTwoZones();

        final Map<String, Object> result = json(mcp(), arguments(Map.of("keep_fields", List.of("url"))));

        final Map<String, Object> lanes = (Map<String, Object>) ((Map<String, Object>) result.get("view"))
                .get("lanes");
        assertThat(lanes).containsEntry("by", "host").containsEntry("lanes_drawn", 1L)
                .containsEntry("recommended", List.of("url"));
        assertThat(String.valueOf(lanes.get("said"))).isEqualTo("Lanes by host (1 lane). Recommended: url (2 "
                                                                + "values, 100% of events).");
        assertThat(actorLanes()).containsOnly("ws-09");
    }

    @Test
    void theCallsLanesAreNeverAskedOver() {
        oneHostTwoZones();
        final Questions questions = new Questions(Map.of(LANES, URL_RECOMMENDED));

        final String text = tool.execute(ToolCalls.call(ToolName.ACTIVITY_TIMELINE.id(), JsonUtil.writeValueAsString(
                arguments(Map.of("keep_fields", List.of("url"), "lanes", "host")), false)),
                chat(questions, ModelSideCalls.NONE)).text();

        assertThat(lanesForms(questions)).isEmpty();
        assertThat(text).contains("Lanes by host (1 lane). Recommended: url (2 values, 100% of events).");
        assertThat(actorLanes()).containsOnly("ws-09");
    }

    @Test
    void severalHostsAreNotAskedAbout() {
        docExtras.put("url", "zone-a");
        week();
        // A second host, its spans well over a tenth of the person's.
        docExtras.put("HostName", "ws-10");
        docExtras.put("url", "zone-b");
        for (final String hour : List.of("11", "13", "15", "16")) {
            event(hour + ":00", "Process", "Execute", null, Map.of("Command", "C:\\Windows\\calc.exe",
                    "ProcessId", hour), null);
            event(hour + ":10", "Process", "Terminate", null, Map.of("Command", "C:\\Windows\\calc.exe",
                    "ProcessId", hour), null);
        }
        final Questions questions = new Questions(Map.of(LANES, URL_RECOMMENDED));

        final String text = tool.execute(ToolCalls.call(ToolName.ACTIVITY_TIMELINE.id(), JsonUtil.writeValueAsString(
                arguments(Map.of("keep_fields", List.of("url"))), false)), chat(questions, ModelSideCalls.NONE))
                .text();

        assertThat(lanesForms(questions)).isEmpty();
        assertThat(actorLanes()).containsExactlyInAnyOrder("ws-09", "ws-10");
        assertThat(text).contains("Lanes by host (2 lanes); also possible: url (2 values, 100% of events).");
    }

    @Test
    void whereTheModelEffortIsAskedTheLanesAreAskedInTheSameForm() {
        oneHostTwoZones();
        final Questions questions = new Questions(Map.of(ActivityTimelineTool.BEYOND_FORM,
                ActivityTimelineTool.LEVEL_QUICK, LANES, URL_RECOMMENDED));

        final String text = tool.execute(ToolCalls.call(ToolName.ACTIVITY_TIMELINE.id(), JsonUtil.writeValueAsString(
                arguments(Map.of("keep_fields", List.of("url"), "view", "both")), false)), chat(questions,
                model(new ArrayList<>(), "[]"))).text();

        assertThat(lanesForms(questions)).singleElement().satisfies(form -> assertThat((Map<String, Object>) form
                .get("properties")).containsOnlyKeys(ActivityTimelineTool.BEYOND_FORM, LANES));
        assertThat(questions.intros.get(questions.forms.indexOf(lanesForms(questions).getFirst())))
                .contains("How much effort?").endsWith("How should its lanes be laid out?");
        assertThat(text).contains("Lanes by url (2 lanes), as the user chose in the form");
    }

    @Test
    void lanesByAFieldNoSourceHasAreRefusedBeforeAnythingIsRead() {
        week();
        // The levels view keeps day, theme and host only.
        assertThat(tool.execute(ToolCalls.call(ToolName.ACTIVITY_TIMELINE.id(), JsonUtil.writeValueAsString(
                arguments(Map.of("lanes", "account", "view", "levels")), false)), mcp()).text())
                .startsWith("Error: lanes account is the spans view's: the levels view's lanes are day, theme, host "
                            + "or combined");

        final String text = tool.execute(ToolCalls.call(ToolName.ACTIVITY_TIMELINE.id(), JsonUtil.writeValueAsString(
                arguments(Map.of("lanes", "no.such.field")), false)), mcp()).text();

        assertThat(text).startsWith("Error: lanes names no.such.field, which no source has");
        // No timeline built, no XML read.
        assertThat(files.content(FOLDER + ActivityTimelineTool.SPANS_FILE)).isEmpty();
        Mockito.verify(eventXml, Mockito.never()).read(Mockito.any(), Mockito.any(), Mockito.anyInt(),
                Mockito.any(), Mockito.any(), Mockito.any());
    }

    @Test
    void lanesByAnEventsXmlValueAreAskedFirstOverMcpAndReadWithRunAnyway() {
        Mockito.when(eventXml.canViewData()).thenReturn(true);
        week();
        final Map<String, Object> lanes = Map.of("lanes", "Event/EventSource/Device/HostName");

        final String asked = tool.execute(ToolCalls.call(ToolName.ACTIVITY_TIMELINE.id(), JsonUtil.writeValueAsString(
                arguments(lanes), false)), mcp()).text();
        assertThat(asked).startsWith("Lanes by EventSource/Device/HostName mean reading each event's Events XML")
                .contains("call again with run_anyway: true");
        // No timeline built, no XML read.
        assertThat(files.content(FOLDER + ActivityTimelineTool.SPANS_FILE)).isEmpty();
        Mockito.verify(eventXml, Mockito.never()).read(Mockito.any(), Mockito.any(), Mockito.anyInt(),
                Mockito.any(), Mockito.any(), Mockito.any());

        final Map<String, Object> agreed = new LinkedHashMap<>(lanes);
        agreed.put("run_anyway", true);
        final Map<String, Object> result = json(mcp(), arguments(agreed));
        assertThat(actorLanes()).containsOnly("WS-09.CORP");
        assertThat((List<String>) ((Map<String, Object>) ((Map<String, Object>) result.get("view")).get("lanes"))
                .get("notes")).singleElement().asString()
                .startsWith("Lanes by EventSource/Device/HostName: the Events XML of 11 of 11 event(s) read");
    }

    @Test
    void lanesByAnEventsXmlValueTheUserDeclinesInTheChatAreByHost() {
        Mockito.when(eventXml.canViewData()).thenReturn(true);
        week();
        final Questions questions = new Questions(Map.of(ActivityTimelineTool.XML_LANES_FORM,
                ActivityTimelineTool.XML_LANES_HOST));

        final String text = tool.execute(ToolCalls.call(ToolName.ACTIVITY_TIMELINE.id(), JsonUtil.writeValueAsString(
                arguments(Map.of("lanes", "EventSource/Device/HostName")), false)), chat(questions,
                ModelSideCalls.NONE)).text();

        assertThat(questions.intros).anySatisfy(intro -> assertThat(intro).startsWith(
                "Lanes by EventSource/Device/HostName mean reading each event's Events XML"));
        assertThat(text).contains("need each event's Events XML read, which the user declined: lanes by host "
                                  + "instead.");
        assertThat(actorLanes()).containsOnly("ws-09");
    }

    @Test
    void lanesByAnEventsXmlValueAreRefusedToAUserWhoMayNotViewData() {
        week();

        final String text = tool.execute(ToolCalls.call(ToolName.ACTIVITY_TIMELINE.id(), JsonUtil.writeValueAsString(
                arguments(Map.of("lanes", "EventSource/Device/HostName", "run_anyway", true)), false)), mcp())
                .text();

        assertThat(text).startsWith("Error: lanes EventSource/Device/HostName needs each event's Events XML, and "
                                    + "you may not view data");
        // No timeline built, no XML read.
        assertThat(files.content(FOLDER + ActivityTimelineTool.SPANS_FILE)).isEmpty();
        Mockito.verify(eventXml, Mockito.never()).read(Mockito.any(), Mockito.any(), Mockito.anyInt(),
                Mockito.any(), Mockito.any(), Mockito.any());
    }

    // The lanes of the person's own spans in spans.csv (not the periods' or targets').
    private List<String> actorLanes() {
        return csv(files.content(FOLDER + ActivityTimelineTool.SPANS_FILE).orElseThrow()).stream()
                .filter(row -> "actor".equals(row.get("role")) && !"period".equals(row.get("kind")))
                .map(row -> row.get("lane"))
                .distinct()
                .toList();
    }

    // The distinct values of a column of the person P1's own spans (not periods) in spans.csv.
    private List<String> personColumn(final String column) {
        return csv(files.content(PERSON_FOLDER + ActivityTimelineTool.SPANS_FILE).orElseThrow()).stream()
                .filter(row -> "actor".equals(row.get("role")) && !"period".equals(row.get("kind")))
                .map(row -> row.get(column))
                .distinct()
                .toList();
    }

    // The week's events of pat (person P1), and their admin account's (carrying the same person id) on a server.
    private void personWithAdminAccount() {
        docExtras.put("PersonId", "P1");
        week();
        eventUser = "adm-pat";
        eventHost = "ws-01";
        event("11:00", "View", null, null, Map.of("Resource/URL", "https://admin.example.org/users"),
                "https://admin.example.org/users");
        event("11:05", "View", null, null, Map.of("Resource/URL", "https://admin.example.org/groups"),
                "https://admin.example.org/groups");
        eventUser = "pat";
        eventHost = "ws-09";
    }

    // A CSV table's rows by its header's names (no quoted commas in these tables' tested columns).
    private static List<Map<String, String>> csv(final String text) {
        final List<String> lines = text.lines().toList();
        final List<String> header = splitCsv(lines.getFirst());
        final List<Map<String, String>> rows = new ArrayList<>();
        for (final String line : lines.subList(1, lines.size())) {
            final List<String> cells = splitCsv(line);
            final Map<String, String> row = new LinkedHashMap<>();
            for (int i = 0; i < header.size(); i++) {
                row.put(header.get(i), i < cells.size()
                        ? cells.get(i)
                        : "");
            }
            rows.add(row);
        }
        return rows;
    }

    private static List<String> splitCsv(final String line) {
        final List<String> cells = new ArrayList<>();
        final StringBuilder cell = new StringBuilder();
        boolean quoted = false;
        for (int i = 0; i < line.length(); i++) {
            final char c = line.charAt(i);
            if (c == '"') {
                if (quoted && i + 1 < line.length() && line.charAt(i + 1) == '"') {
                    cell.append('"');
                    i++;
                } else {
                    quoted = !quoted;
                }
            } else if (c == ',' && !quoted) {
                cells.add(cell.toString());
                cell.setLength(0);
            } else {
                cell.append(c);
            }
        }
        cells.add(cell.toString());
        return cells;
    }

    // The items sent to the model in the characterisation's batches.
    private static long items(final List<String> asked) {
        return asked.stream()
                .filter(question -> question.contains("Items:"))
                .mapToLong(question -> question.split("\"item\":", -1).length - 1)
                .sum();
    }

    @Test
    void theSchemaTakesASourceAsAnIndexsNameOrAnObject() {
        final ToolSchema sources = tool.definition().parameters().properties().get("sources");

        assertThat(sources).isInstanceOfSatisfying(ToolSchema.ArraySchema.class, array -> assertThat(array.items())
                .isInstanceOfSatisfying(ToolSchema.AnyOfSchema.class, anyOf -> {
                    assertThat(anyOf.anyOf().getFirst()).isInstanceOf(ToolSchema.StringSchema.class);
                    assertThat(anyOf.anyOf().get(1)).isInstanceOfSatisfying(ToolSchema.ObjectSchema.class,
                            object -> assertThat(object.properties()).containsKeys("index", "user", "roles"));
                }));
    }

    @Test
    void aUserFieldFromTheIndexPlanOfAFeedingPipelineIsSaidSoWithNothingToOffer() {
        week();
        final DocRef pipeline = new DocRef("Pipeline", "pipe-uuid", "Events indexing");
        Mockito.when(plans.feedingPlans(EVENTS)).thenReturn(new DataSourceDocumentation.FeedingPlans(
                List.of(pipeline), Map.of(pipeline, List.of(FieldPlan.of(FieldPlan.ELASTICSEARCH, "events",
                        "@timestamp", List.of(PlannedField.of("UserId", "keyword", "EventSource/User/Id")))))));
        final Map<String, Object> arguments = arguments(Map.of());
        arguments.remove("user_field");

        final Map<String, Object> result = json(mcp(), arguments);

        assertThat(((List<Map<String, Object>>) result.get("sources")).getFirst())
                .containsEntry("user_field", "UserId")
                .containsEntry("user_field_from", "the index plan of 'Events indexing'");
        assertThat(result).doesNotContainKey("fields_lines_to_offer");
    }

    @Test
    void aUserFieldFoundByTheIndexsDocumentationComesWithTheFieldsLineToOffer() {
        week();
        Mockito.when(dataSourceAccess.documentation(EVENTS)).thenReturn(Optional.of("The user is in `UserId`."));
        Mockito.when(agentInstructions.folderOf(EVENTS)).thenReturn("/Indexes");
        final Map<String, Object> arguments = arguments(Map.of());
        arguments.remove("user_field");

        final Map<String, Object> result = json(mcp(), arguments);

        assertThat(((List<Map<String, Object>>) result.get("sources")).getFirst())
                .containsEntry("user_field_from", "the index's documentation");
        assertThat(result).containsEntry("fields_lines_to_offer", List.of("To make UserId the user field here, add "
                                                                          + "`- user: UserId` under `## Fields` in "
                                                                          + "an AGENTS doc in /Indexes (with "
                                                                          + "propose_instructions)."));
    }

    @Test
    void whereTheXmlIsGoneTheIndexsElementFieldClassifiesWithTheActionTheAgentsDocNames() {
        elementInIndex = true;
        week();
        xml.clear();
        Mockito.when(agentInstructions.fieldsRuled(Mockito.any(), Mockito.eq(EVENTS))).thenReturn(Map.of(
                InstructionRules.USER_FIELD, new FieldRule(List.of("Initiator.Id", "UserId"), "/Indexes"),
                InstructionRules.ACTION_FIELD, new FieldRule(List.of("event.action"), "/Indexes")));
        final Map<String, Object> arguments = arguments(Map.of());
        arguments.remove("user_field");

        final Map<String, Object> result = json(mcp(), arguments);

        final Map<String, Object> source = ((List<Map<String, Object>>) result.get("sources")).getFirst();
        // The site standard's first field isn't in this index: its second is.
        assertThat(source).containsEntry("user_field", "UserId")
                .containsEntry("user_field_from", "the AGENTS doc's ## Fields (/Indexes)")
                .containsEntry("classified_by", Map.of("index fields", 11L));
        // The index holds each event's type, so no XML is read for it (XML only where unmapped).
        assertThat((Map<String, Object>) result.get("events_xml")).containsEntry("with_ids", 0L)
                .containsEntry("read", 0L).doesNotContainKey("paths_read");
        Mockito.verifyNoInteractions(eventXml);
        assertThat(files.content(FOLDER + ActivityTimelineTool.SPANS_FILE).orElseThrow())
                .contains("2026-11-10T09:40:00Z,2026-11-10T10:00:00Z,locked,Authenticate ScreenLock to ScreenUnlock,"
                          + "ws-09,pair")
                // An activity period whose events name nothing they acted on: their action and count.
                .contains(",View (3 events),View ×3,ws-09,activity");
    }

    @Test
    void anIndexNotBuiltFromEventsHasItsOwnCodesClassifiedOnceAndConfirmed() {
        code("09:00", "pat", "A-101");
        code("09:05", "pat", "A-101");
        code("09:30", "pat", "Z-900");
        code("09:50", "pat", "A-102");
        Mockito.when(agentInstructions.fieldsRuled(Mockito.any(), Mockito.eq(CODES))).thenReturn(Map.of(
                InstructionRules.EVENT_TYPE_FIELD, new FieldRule(List.of("code"), "/")));
        final List<String> asked = new ArrayList<>();
        final ModelSideCalls model = new ModelSideCalls() {
            @Override
            public boolean available() {
                return true;
            }

            @Override
            public String via() {
                return "a stub";
            }

            @Override
            public Answer ask(final Question question) {
                asked.add(question.user());
                return new Answer("{\"A-101\": {\"role\": \"action\", \"kind\": \"file read\"}, \"Z-900\": "
                                  + "{\"role\": \"ignore\"}, \"A-102\": {\"role\": \"idle\"}}", 1, 1);
            }
        };
        final Questions questions = new Questions(Map.of("use", ActivityTimelineTool.USE_CODES));
        final Map<String, Object> arguments = arguments(Map.of("sources", List.of(Map.of("index", "Codes", "user",
                "user"))));

        // A message sent instead of confirming the codes ends the call, nothing kept (as for the timeline's classify
        // form).
        assertThat(tool.execute(ToolCalls.call(ToolName.ACTIVITY_TIMELINE.id(), JsonUtil.writeValueAsString(arguments,
                false)), chat(FormAnswers.sendingInstead("A-102 is a logoff"), model)).text())
                .contains("The user sent a message instead of answering 'Use this classification of the event "
                          + "codes?': \"A-102 is a logoff\". Nothing was done.");
        assertThat(files.content(EventCodes.FOLDER + "codes-uuid.json")).isEmpty();
        // Nor is a user field taken from a form put aside: the source names none here.
        assertThat(tool.execute(ToolCalls.call(ToolName.ACTIVITY_TIMELINE.id(), JsonUtil.writeValueAsString(
                arguments(Map.of("sources", List.of(Map.of("index", "Codes")))), false)),
                chat(FormAnswers.sendingInstead("It's the user column"), model)).text())
                .contains("The user sent a message instead of answering 'Which field holds the user': \"It's the "
                          + "user column\"");
        asked.clear();

        final String text = tool.execute(ToolCalls.call(ToolName.ACTIVITY_TIMELINE.id(), JsonUtil.writeValueAsString(
                arguments, false)), chat(questions, model)).text();

        assertThat(asked).singleElement().asString().contains("A-101").contains("Z-900");
        assertThat(questions.intros).singleElement().asString().contains("A-101: action (file read)")
                .contains("Z-900: ignore");
        assertThat(text).contains("events classified 4 by event code");
        // The ignored code's event is left out; the idle code ends the period.
        assertThat(files.content(FOLDER + ActivityTimelineTool.SPANS_FILE).orElseThrow())
                .contains("2026-11-10T09:00:00Z,2026-11-10T09:05:00Z,File read (2 events),A-101 ×2,Codes,activity");
        // Kept for the index, so a re-run asks nothing.
        assertThat(files.content(EventCodes.FOLDER + "codes-uuid.json")).isPresent();
        asked.clear();
        tool.execute(ToolCalls.call(ToolName.ACTIVITY_TIMELINE.id(), JsonUtil.writeValueAsString(arguments, false)),
                chat(questions, model));
        assertThat(asked).isEmpty();
    }

    @Test
    void aCodeClassifiedAsAFocusMakesFocusSessionsAndIsNeverPartOfAnInferredPair() {
        // With no roles: a window's focus and its loss alternate by the window, but the focus is the focus sessions',
        // so no pair is inferred from it and the sessions are by the application.
        final String[][] windows = {{"09:00", "09:20", "WINWORD.EXE"}, {"09:30", "09:50", "chrome.exe"},
                {"10:00", "10:20", "WINWORD.EXE"}, {"10:30", "10:50", "EXCEL.EXE"}};
        for (final String[] window : windows) {
            codes.add(new LinkedHashMap<>(Map.of("@timestamp", at(window[0]), "user", "pat", "code", "win-focus",
                    "client", window[2])));
            codes.add(new LinkedHashMap<>(Map.of("@timestamp", at(window[1]), "user", "pat", "code", "win-blur",
                    "client", window[2])));
        }
        Mockito.when(agentInstructions.fieldsRuled(Mockito.any(), Mockito.eq(CODES))).thenReturn(Map.of(
                InstructionRules.EVENT_TYPE_FIELD, new FieldRule(List.of("code"), "/")));
        final List<String> instructions = new ArrayList<>();
        final ModelSideCalls model = new ModelSideCalls() {
            @Override
            public boolean available() {
                return true;
            }

            @Override
            public String via() {
                return "a stub";
            }

            @Override
            public Answer ask(final Question question) {
                instructions.add(question.system());
                return new Answer("{\"win-focus\": {\"role\": \"focus\"}, \"win-blur\": {\"role\": \"action\", "
                                  + "\"kind\": \"focus lost\"}}", 1, 1);
            }
        };
        final Questions questions = new Questions(Map.of("use", ActivityTimelineTool.USE_CODES));
        final Map<String, Object> arguments = arguments(Map.of("sources", List.of(Map.of("index", "Codes", "user",
                "user", "process", "client"))));

        tool.execute(ToolCalls.call(ToolName.ACTIVITY_TIMELINE.id(), JsonUtil.writeValueAsString(arguments, false)),
                chat(questions, model));
        final Map<String, Object> result = json(mcp(), arguments);

        assertThat(instructions).singleElement().asString().contains("\"focus\" (the user's attention moved to "
                                                                    + "something");
        assertThat(questions.intros).singleElement().asString().contains("win-focus: focus");
        assertThat(result).containsEntry("session_count", 4L);
        assertThat((List<Map<String, Object>>) result.get("pairs"))
                .noneSatisfy(pair -> assertThat(pair.get("start")).isEqualTo("win-focus"));
        assertThat((List<List<Object>>) result.get("rows")).extracting(row -> row.get(1))
                .contains("WINWORD.EXE", "chrome.exe", "EXCEL.EXE");
        assertThat(files.content(FOLDER + ActivityTimelineTool.SPANS_FILE).orElseThrow())
                .contains(",Win-focus WINWORD.EXE (1 event),focus: focus lost ×1,");
    }

    @Test
    void aSourceWritingTheUserWithADomainIsNotSearchedForItUnasked() {
        code("09:00", "CORP\\PAT", "A-101");
        code("09:05", "CORP\\PAT", "A-101");
        final Map<String, Object> arguments = arguments(Map.of("sources", List.of(Map.of("index", "Codes", "user",
                "user"))));

        final Map<String, Object> result = json(mcp(), arguments);

        // Exact by default: nothing as given, a hint, and no script over the period's events.
        final Map<String, Object> source = ((List<Map<String, Object>>) result.get("sources")).getFirst();
        assertThat(source).containsEntry("events", 0L).doesNotContainKey("user_transform");
        assertThat((String) source.get("hint")).contains("logon_forms [strip_domain]", "slower");
        assertThat(scripted()).isEmpty();
    }

    @Test
    void logonFormsMatchTheUserWithADomainAndInCapitalsScripted() {
        code("09:00", "CORP\\PAT", "A-101");
        code("09:05", "CORP\\PAT", "A-101");
        final Map<String, Object> arguments = arguments(Map.of("logon_forms", List.of("strip_domain", "lowercase"),
                "sources", List.of(Map.of("index", "Codes", "user", "user"))));

        final Map<String, Object> result = json(mcp(), arguments);

        final Map<String, Object> source = ((List<Map<String, Object>>) result.get("sources")).getFirst();
        assertThat(source).containsEntry("events", 2L)
                .containsEntry("user_transform", "matched with strip_domain, lowercase: scripted, slower")
                .doesNotContainKey("hint");
        // No model over this client: the codes are left as they are, actions of their own kind.
        assertThat(source).containsEntry("classified_by", Map.of("not classified", 2L));
        assertThat(scripted()).isNotEmpty();
        // Only the transforms of logon forms.
        assertThat(tool.execute(ToolCalls.call(ToolName.ACTIVITY_TIMELINE.id(), JsonUtil.writeValueAsString(arguments(
                Map.of("logon_forms", List.of("file_name"), "sources", List.of(Map.of("index", "Codes", "user",
                        "user")))), false)), mcp()).text())
                .isEqualTo("Error: logon_forms takes strip_domain, lowercase: 'file_name' isn't one.");
    }

    @Test
    void aLoneUserFoundAsGivenIsReadOnlyAsGivenWithNoScript() {
        // OTHERDOM\pat may be someone else, and a script over every event is slow: the user is matched exactly.
        code("09:00", "pat", "A-101");
        code("09:05", "pat", "A-101");
        code("09:10", "OTHERDOM\\pat", "A-101");
        final Map<String, Object> arguments = arguments(Map.of("sources", List.of(Map.of("index", "Codes", "user",
                "user"))));

        final Map<String, Object> result = json(mcp(), arguments);

        final Map<String, Object> source = ((List<Map<String, Object>>) result.get("sources")).getFirst();
        assertThat(source).containsEntry("events", 2L).doesNotContainKey("user_transform")
                .doesNotContainKey("hint");
        assertThat(scripted()).isEmpty();
    }

    @Test
    void anotherWrittenFormGivenInLogonIdsIsRead() {
        code("09:00", "pat", "A-101");
        code("09:05", "pat", "A-101");
        code("09:10", "OTHERDOM\\pat", "A-101");
        final Map<String, Object> arguments = arguments(Map.of("logon_ids", List.of("OTHERDOM\\pat"), "sources",
                List.of(Map.of("index", "Codes", "user", "user"))));

        final Map<String, Object> result = json(mcp(), arguments);

        final Map<String, Object> source = ((List<Map<String, Object>>) result.get("sources")).getFirst();
        assertThat(source).containsEntry("events", 3L)
                .containsEntry("accounts", Map.of("pat", 2L, "OTHERDOM\\pat", 1L));
        // Still the timeline of the entity given, its other form one of its accounts.
        assertThat(result).containsEntry("entity", "pat");
        assertThat(scripted()).isEmpty();
    }

    @Test
    void aSourceWithNothingAsGivenHintsAtLogonFormsInTheChat() {
        week();
        code("09:00", "CORP\\pat", "A-101");
        final Map<String, Object> arguments = arguments(Map.of("sources", List.of(Map.of("index", "Events", "host",
                "HostName"), Map.of("index", "Codes", "user", "user"))));

        final String text = tool.execute(ToolCalls.call(ToolName.ACTIVITY_TIMELINE.id(), JsonUtil.writeValueAsString(
                arguments, false)), chat(new Questions(Map.of()), ModelSideCalls.NONE)).text();

        assertThat(text).contains("- left out: Codes (no events of pat in the period. If logons are written with a "
                                  + "domain or as an email in 'Codes', and the user says so, give logon_forms "
                                  + "[strip_domain]");
        assertThat(scripted()).isEmpty();
        // Saved as left out, so a redraw naming the call's two sources is of this run.
        final TimelineSnapshot saved = JsonUtil.readValue(files.content(FOLDER + TimelineSnapshot.FILE)
                .orElseThrow(), TimelineSnapshot.class);
        assertThat(saved.sources()).containsExactly("Events");
        assertThat(saved.leftOut()).containsExactly("Codes");
    }

    @Test
    void aVendorPairIsInferredAndOfferedForTheSkillOnlyToAUserWhoMayEditIt() {
        tunnels();
        skill("""
                # User activity timeline

                Builds a timeline.

                ## Steps

                1. Build it.
                """);
        Mockito.when(documentAccess.canEdit(SKILLS)).thenReturn(true);

        final Map<String, Object> result = json(mcp(), arguments(Map.of("skill", "User activity timeline")));

        assertThat((List<Map<String, Object>>) result.get("pairs")).anySatisfy(pair -> assertThat(pair)
                .containsEntry("start", "Tun-Ascend").containsEntry("end", "Tun-Recede")
                .containsEntry("by", "Tunnel/Id").containsEntry("origin", "inferred")
                .containsEntry("alternating_percent", 100L));
        final Map<String, Object> learned = (Map<String, Object>) result.get("learned");
        assertThat((List<String>) learned.get("event_chains")).containsExactly(
                "- Events: pair Tun-Ascend -> Tun-Recede by Tunnel/Id");
        assertThat(learned).containsEntry("can_record", true);
        assertThat((String) learned.get("offer")).contains("propose_skill action=propose doc=skills-uuid draft="
                                                           + FOLDER + TimelineLearning.SKILL_FILE);
        assertThat(files.content(FOLDER + TimelineLearning.SKILL_FILE).orElseThrow())
                .contains("## Event chains\n\n- Events: pair Tun-Ascend -> Tun-Recede by Tunnel/Id");
    }

    @Test
    void aUserWhoMayNotEditTheSkillIsntOfferedToRecordItButToldWhoCould() {
        tunnels();
        skill("# User activity timeline\n\nBuilds a timeline.\n\n## Steps\n\n1. Build it.\n");
        Mockito.when(documentAccess.canEdit(SKILLS)).thenReturn(false);

        final Map<String, Object> result = json(mcp(), arguments(Map.of("skill", "User activity timeline")));

        final Map<String, Object> learned = (Map<String, Object>) result.get("learned");
        assertThat(learned).containsEntry("can_record", false);
        assertThat((String) learned.get("offer")).doesNotContain("propose_skill")
                .contains("kept for this chat").contains("someone with Edit on the skills doc 'SKILLS'");
        assertThat(files.content(FOLDER + TimelineLearning.CHAINS_FILE).orElseThrow())
                .isEqualTo("- Events: pair Tun-Ascend -> Tun-Recede by Tunnel/Id\n");
        assertThat(files.content(FOLDER + TimelineLearning.SKILL_FILE)).isEmpty();
    }

    @Test
    void aPairTheSkillHoldsIsAppliedAndNothingIsLearnedAgain() {
        tunnels();
        skill("# User activity timeline\n\nBuilds a timeline.\n\n## Event chains\n\n- Events: pair Tun-Ascend -> "
              + "Tun-Recede by Tunnel/Id\n");
        Mockito.when(documentAccess.canEdit(SKILLS)).thenReturn(true);

        final Map<String, Object> result = json(mcp(), arguments(Map.of("skill", "User activity timeline")));

        assertThat((List<Map<String, Object>>) result.get("pairs")).anySatisfy(pair -> assertThat(pair)
                .containsEntry("start", "Tun-Ascend").containsEntry("origin", "skill"));
        assertThat(result).doesNotContainKey("learned");
    }

    @Test
    void theLevelsViewCharacterisesAndBothTablesAreWritten() {
        week();

        final Map<String, Object> result = json(mcp(), arguments(Map.of("view", "both")));

        final Map<String, Object> view = (Map<String, Object>) result.get("view");
        assertThat((List<Map<String, Object>>) view.get("gantt_charts")).extracting(chart -> chart.get("path"),
                chart -> chart.get("label"), chart -> chart.get("lane")).containsExactly(
                org.assertj.core.groups.Tuple.tuple(FOLDER + "levels.csv", "bar_label", "day"),
                org.assertj.core.groups.Tuple.tuple(FOLDER + "spans.csv", "label", "lane"));
        assertThat(result).containsKey("characterisation");
        assertThat(files.content(FOLDER + ActivityTimelineTool.THEMES_FILE).orElseThrow().lines().findFirst()
                .orElseThrow()).isEqualTo(String.join(",", TimelineTables.ACTIVITY_COLUMNS));

        // The spans view alone: the themes table is still written, empty, and the spans have no theme.
        final Map<String, Object> detail = json(mcp(), arguments(Map.of("lanes", "source")));
        assertThat((List<Map<String, Object>>) ((Map<String, Object>) detail.get("view")).get("gantt_charts"))
                .singleElement().satisfies(chart -> assertThat(chart).containsEntry("lane", "lane")
                        .containsEntry("title", "pat: spans by source"));
        assertThat(detail).doesNotContainKey("characterisation");
        assertThat(files.content(FOLDER + ActivityTimelineTool.THEMES_FILE).orElseThrow().lines()).hasSize(1);
    }

    @Test
    void pastAWeekTheLevelsChartHasARowAWeekNamedByItsMonday() {
        // A row a day up to 7 days, past that a row a week: otherwise 30 days draws no chart, a row a day past the most
        // rows a chart has.
        week();

        final Map<String, Object> result = json(mcp(), arguments(Map.of("view", "both", "time_from", "2026-11-01",
                "time_to", "2026-11-10", "time_zone", "UTC")));

        final Map<String, Object> view = (Map<String, Object>) result.get("view");
        assertThat((List<Map<String, Object>>) view.get("gantt_charts")).first().satisfies(chart ->
                assertThat(chart).containsEntry("path", FOLDER + "levels.csv").containsEntry("lane", "week")
                        .containsEntry("title", "pat: themes by week"));
        assertThat(view).doesNotContainKey("too_dense");
        final String levels = files.content(FOLDER + ActivityTimelineTool.LEVELS_FILE).orElseThrow();
        assertThat(csv(levels)).as(levels).isNotEmpty().allSatisfy(row -> assertThat(row)
                .containsEntry("week", "Week of 2026-11-09").containsEntry("day", "2026-11-10"));
        assertThat(files.content(FOLDER + ActivityTimelineTool.THEMES_FILE).orElseThrow().lines().findFirst()
                .orElseThrow()).endsWith(",week");

        // A week or less: a row a day.
        final Map<String, Object> days = json(mcp(), arguments(Map.of("view", "both", "time_from", "2026-11-04",
                "time_to", "2026-11-10", "time_zone", "UTC")));
        assertThat((List<Map<String, Object>>) ((Map<String, Object>) days.get("view")).get("gantt_charts"))
                .first().satisfies(chart -> assertThat(chart).containsEntry("lane", "day")
                        .containsEntry("title", "pat: themes by day"));
    }

    @Test
    void theResultNamesThePreviousAndNextPeriodsOfTheSameLength() {
        week();

        final Map<String, Object> result = json(mcp(), arguments(Map.of("time_from", "2026-11-04", "time_to",
                "2026-11-10", "time_zone", "UTC")));

        assertThat((Map<String, Object>) result.get("time")).containsEntry("around", "Previous period: time_from "
                + "2026-10-28, time_to 2026-11-03; next period: time_from 2026-11-11, time_to 2026-11-17 (the same "
                + "length; for \"previous period\" or \"next period\").");
        final String chat = tool.execute(ToolCalls.call(ToolName.ACTIVITY_TIMELINE.id(), JsonUtil.writeValueAsString(
                arguments(Map.of("time_from", "2026-11-04", "time_to", "2026-11-10", "time_zone", "UTC")), false)),
                chat(new Questions(Map.of()), ModelSideCalls.NONE)).text();
        assertThat(chat).contains("Previous period: time_from 2026-10-28, time_to 2026-11-03; next period");
    }

    @Test
    void aPeriodPast30DaysIsBuiltAsTheUserChoosesInTheForm() {
        week();
        final Map<String, Object> arguments = arguments(Map.of("time_from", "2026-10-01", "time_to", "2026-11-10",
                "time_zone", "UTC"));
        final String call = JsonUtil.writeValueAsString(arguments, false);

        final Questions build = new Questions(Map.of(TimelineWindow.FORM, "All 41 days (1 Oct – 10 Nov)"));
        final String built = tool.execute(ToolCalls.call(ToolName.ACTIVITY_TIMELINE.id(), call),
                chat(build, ModelSideCalls.NONE)).text();
        assertThat(build.intros).first().isEqualTo("This timeline would cover 41 days, more than the 30 a timeline "
                                                   + "covers unless you ask for more. Which period?");
        final Map<String, Object> field = (Map<String, Object>) ((Map<String, Object>) build.forms.getFirst()
                .get("properties")).get(TimelineWindow.FORM);
        assertThat((List<String>) field.get("enum"))
                .containsExactly("All 41 days (1 Oct – 10 Nov)", "The 30 days ending Tue 10 Nov", "Cancel");
        assertThat(field).containsEntry("title", "Period").containsEntry("default", "All 41 days (1 Oct – 10 Nov)");
        assertThat(built).startsWith("Activity timeline of pat, 2026-10-01 00:00 to 2026-11-11 00:00:");

        final String shorter = tool.execute(ToolCalls.call(ToolName.ACTIVITY_TIMELINE.id(), call), chat(new Questions(
                Map.of(TimelineWindow.FORM, "The 30 days ending Tue 10 Nov")), ModelSideCalls.NONE)).text();
        assertThat(shorter).startsWith("Activity timeline of pat, 2026-10-12 00:00 to 2026-11-11 00:00:");

        final String cancelled = tool.execute(ToolCalls.call(ToolName.ACTIVITY_TIMELINE.id(), call), chat(new Questions(
                Map.of(TimelineWindow.FORM, TimelineWindow.CANCEL)), ModelSideCalls.NONE)).text();
        assertThat(cancelled).isEqualTo(TimelineWindow.CANCELLED);
        final String declined = tool.execute(ToolCalls.call(ToolName.ACTIVITY_TIMELINE.id(), call), chat(new Questions(
                Map.of(), TimelineWindow.FORM), ModelSideCalls.NONE)).text();
        assertThat(declined).isEqualTo(TimelineWindow.CANCELLED);
    }

    @Test
    void aPeriodPast30DaysIsRefusedWhereNoFormCanBeShownAndPast90Always() {
        week();

        final String overMcp = tool.execute(ToolCalls.call(ToolName.ACTIVITY_TIMELINE.id(), JsonUtil.writeValueAsString(
                arguments(Map.of("time_from", "2026-10-01", "time_to", "2026-11-10", "time_zone", "UTC")), false)),
                mcp()).text();
        assertThat(overMcp).isEqualTo("Error: The period covers 41 days; past 30 the user is asked in a chat's "
                                      + "form, and none can be shown here. The most recent 30: time_from 2026-10-12, "
                                      + "time_to 2026-11-10.");
        Mockito.verifyNoInteractions(elasticEsql);

        final Questions questions = new Questions(Map.of(TimelineWindow.FORM, "All 133 days (1 Jul – 9 Nov)"));
        final String tooLong = tool.execute(ToolCalls.call(ToolName.ACTIVITY_TIMELINE.id(), JsonUtil.writeValueAsString(
                arguments(Map.of("time_from", "2026-07-01", "time_to", "2026-11-10", "time_zone", "UTC")), false)),
                chat(questions, ModelSideCalls.NONE)).text();
        assertThat(tooLong).isEqualTo("Error: The period covers 133 days; a timeline covers at most 90 at a time. "
                                      + "The most recent 90: time_from 2026-08-13, time_to 2026-11-10.");
        assertThat(questions.forms).isEmpty();
    }

    @Test
    void theOldViewAndLanesNamesGiveWhatTheNewOnesDo() {
        // Renamed (the tiers are themes, tasks, activities and events): a skill or chat still naming the old values
        // gets the same timeline, and no value changed what it names (activities is still the levels view; actions and
        // detail the spans view).
        week();

        final Map<String, Object> renamed = json(mcp(), arguments(Map.of("view", "levels", "lanes", "theme")));
        final String levels = files.content(FOLDER + ActivityTimelineTool.LEVELS_FILE).orElseThrow();
        final Map<String, Object> old = json(mcp(), arguments(Map.of("view", "activities", "lanes", "activity")));

        assertThat(files.content(FOLDER + ActivityTimelineTool.LEVELS_FILE).orElseThrow()).isEqualTo(levels);
        assertThat(old.get("view")).isEqualTo(renamed.get("view"));
        assertThat((Map<String, Object>) renamed.get("view")).containsEntry("view", "levels");
        assertThat((List<Map<String, Object>>) ((Map<String, Object>) renamed.get("view")).get("gantt_charts"))
                .singleElement().satisfies(chart -> assertThat(chart).containsEntry("lane", "theme_label")
                        .containsEntry("title", "pat: themes by theme"));

        final Map<String, Object> spanView = json(mcp(), arguments(Map.of("view", "spans")));
        final String spans = files.content(FOLDER + ActivityTimelineTool.SPANS_FILE).orElseThrow();
        final Map<String, Object> actions = json(mcp(), arguments(Map.of("view", "actions")));
        final Map<String, Object> detail = json(mcp(), arguments(Map.of("view", "detail")));

        assertThat(files.content(FOLDER + ActivityTimelineTool.SPANS_FILE).orElseThrow()).isEqualTo(spans);
        assertThat(actions.get("view")).isEqualTo(spanView.get("view"));
        assertThat(detail.get("view")).isEqualTo(spanView.get("view"));
        assertThat((Map<String, Object>) spanView.get("view")).containsEntry("view", "spans");
        assertThat(tool.execute(ToolCalls.call(ToolName.ACTIVITY_TIMELINE.id(), JsonUtil.writeValueAsString(
                arguments(Map.of("view", "summary")), false)), mcp()).text())
                .startsWith("Error: view is one of levels, spans or both.");
    }

    @Test
    void aRunRemovesTheTablesAnOlderStroomWroteByOtherNames() {
        week();
        for (final String old : ActivityTimelineTool.OLD_FILES) {
            new SessionWorkspace(files.workspace(), CHAT).write(WorkspacePath.parse(FOLDER + old),
                    "activity,activity_label\r\n", null);
        }

        json(mcp(), arguments(Map.of("view", "levels")));

        assertThat(ActivityTimelineTool.OLD_FILES).allSatisfy(old -> assertThat(files.content(FOLDER + old))
                .isEmpty());
        assertThat(files.content(FOLDER + ActivityTimelineTool.THEMES_FILE)).isPresent();
        assertThat(files.content(FOLDER + ActivityTimelineTool.LEVELS_FILE)).isPresent();
        assertThat(files.content(FOLDER + ActivityTimelineTool.THEME_ITEMS_FILE)).isPresent();
    }

    @Test
    void lanesCombinedDrawTheActivitiesInOneContinuousLaneToo() {
        // Otherwise "a continuous timeline with a single lane" gives lanes combined, which the activities' chart
        // ignores, drawing it by day still.
        week();

        final Map<String, Object> json = json(mcp(), arguments(Map.of("view", "both", "lanes", "combined")));
        final Map<String, Object> view = (Map<String, Object>) json.get("view");
        assertThat((List<Map<String, Object>>) view.get("gantt_charts")).first().satisfies(chart -> assertThat(chart)
                .containsEntry("path", FOLDER + "levels.csv")
                .containsEntry("lane", GanttChartTool.ONE_LANE)
                .containsEntry("title", "pat: themes"));
        // The levels view alone takes it too.
        assertThat(tool.execute(ToolCalls.call(ToolName.ACTIVITY_TIMELINE.id(), JsonUtil.writeValueAsString(
                arguments(Map.of("view", "levels", "lanes", "combined")), false)), mcp()).text())
                .doesNotStartWith("Error:");
    }

    @Test
    void aThemeCrossingMidnightIsOneBarWhereTheLanesAreOneContinuousLane() {
        // Cut at midnight in day lanes, a theme crossing it would be two bars side by side in one continuous lane
        // (lanes combined are uncut; week rows are cut at Monday's midnight only).
        final List<String> commands = List.of("Get-ADUser -Filter *", "Export-Csv C:\\Temp\\users.csv",
                "Compress-Archive -Path C:\\Temp\\users.csv", "Copy-Item C:\\Temp\\users.zip");
        // Two before midnight (UTC, a Tuesday's), two after it.
        for (int i = 0; i < commands.size(); i++) {
            codes.add(new LinkedHashMap<>(Map.of("@timestamp", at("23:56") + i * 2 * 60_000L, "user", "pat",
                    "code", "process.start", "process.command_line", commands.get(i))));
        }
        final Map<String, Object> source = Map.of("index", "Codes", "user", "user", "event_type_field", "code",
                "type_roles", Map.of("process.start", "open"));
        final String midnight = "2026-11-11T00:00:00Z";

        // By day: the theme is two rows, cut at midnight.
        json(mcpWith(oneThemeModel()), arguments(Map.of("sources", List.of(source), "view", "levels",
                ActivityTimelineTool.EFFORT_ARG, "thorough", "time_to", "2026-11-11T06:00:00Z", "time_zone", "UTC")));
        assertThat(themeRows()).as("day lanes").hasSize(2).anySatisfy(row -> assertThat(row)
                .containsEntry("end", midnight));

        // Lanes combined: one row, from the first command to the last.
        json(mcpWith(oneThemeModel()), arguments(Map.of("sources", List.of(source), "view", "levels",
                ActivityTimelineTool.EFFORT_ARG, "thorough", "time_to", "2026-11-11T06:00:00Z", "time_zone", "UTC",
                "lanes", "combined")));
        assertThat(themeRows()).as("lanes combined").singleElement().satisfies(row -> assertThat(row)
                .containsEntry("start", "2026-11-10T23:56:00Z").doesNotContainEntry("end", midnight));

        // A row a week (past 7 days): cut at Monday's midnight only, so not at Wednesday's.
        json(mcpWith(oneThemeModel()), arguments(Map.of("sources", List.of(source), "view", "levels",
                ActivityTimelineTool.EFFORT_ARG, "thorough", "time_from", "2026-11-03", "time_to", "2026-11-11",
                "time_zone", "UTC")));
        assertThat(themeRows()).as("week lanes").singleElement().satisfies(row -> assertThat(row)
                .containsEntry("start", "2026-11-10T23:56:00Z").containsEntry("week", "Week of 2026-11-09"));
    }

    @Test
    void aTimelineWithNoTasksHasTwoLevelsThemesAndActivities() {
        // The week's spans in one theme, none merged into a task nor any run: levels 1 and 3 only in levels.csv,
        // which the chat draws as two levels, Themes and Activities.
        week();

        final Map<String, Object> result = json(mcpWith(oneThemeModel()), arguments(Map.of("view", "levels",
                ActivityTimelineTool.EFFORT_ARG, "thorough", "time_zone", "UTC")));

        assertThat((Map<String, Object>) result.get("levels")).containsEntry("tasks", 0L);
        final List<Map<String, String>> levels = csv(files.content(FOLDER + ActivityTimelineTool.LEVELS_FILE)
                .orElseThrow());
        assertThat(levels).extracting(row -> row.get("level")).containsOnly("1", "3").contains("1", "3");
        final Map<String, Object> chart = ((List<Map<String, Object>>) ((Map<String, Object>) result.get("view"))
                .get("gantt_charts")).getFirst();
        final ToolResult drawn = new GanttChartTool(files.workspace()).execute(ToolCalls.call(ToolName.GANTT_CHART.id(),
                JsonUtil.writeValueAsString(chart, false)), ToolCalls.inChat(CHAT, files.workspace()));
        assertThat(drawn.charts()).as(drawn.text()).hasSize(1);
        final MermaidGantt gantt = MermaidGanttParser.parse(drawn.charts().values().iterator().next());
        assertThat(gantt.maxLevel()).isEqualTo(2);
        assertThat(gantt.getSections()).flatExtracting(MermaidGantt.Section::tasks)
                .filteredOn(task -> task.level() == 2).isNotEmpty()
                .allSatisfy(task -> assertThat(task.parent()).isEqualTo("a1"));
    }

    // The level-1 rows of the last run's levels table of its themes (`a1`...), not the periods' bands.
    private List<Map<String, String>> themeRows() {
        final String levels = files.content(FOLDER + ActivityTimelineTool.LEVELS_FILE).orElseThrow();
        return csv(levels).stream()
                .filter(row -> "1".equals(row.get("level")) && row.get("theme").startsWith("a"))
                .toList();
    }

    // A model placing every item it is asked about in one new theme.
    private static ModelSideCalls oneThemeModel() {
        return new ModelSideCalls() {
            @Override
            public boolean available() {
                return true;
            }

            @Override
            public String via() {
                return "a stub";
            }

            @Override
            public Answer ask(final Question question) {
                final java.util.regex.Matcher items = java.util.regex.Pattern.compile("\"item\":\\s*\"([^\"]+)\"")
                        .matcher(question.user());
                final List<String> placed = new ArrayList<>();
                while (items.find()) {
                    placed.add("{\"item\": \"" + items.group(1) + "\", \"activity\": \"new\", \"name\": "
                               + "\"AD user export\", \"confidence\": \"high\", \"reason\": \"exports users\"}");
                }
                return new Answer("[" + String.join(", ", placed) + "]", 1, 1);
            }
        };
    }

    @Test
    void aViewTooDenseForOneChartIsSaid() {
        for (int i = 0; i < 260; i++) {
            // A different site every 10 minutes: a period each.
            web(Instant.parse("2026-11-10T00:00:00Z").toEpochMilli() + i * 600_000L, "pat",
                    "https://site" + i + ".example.org/");
        }

        final Map<String, Object> result = json(mcp(), arguments(Map.of("time_to", "2026-11-12T12:00:00Z")));

        assertThat((List<String>) ((Map<String, Object>) result.get("view")).get("too_dense")).singleElement()
                .asString().startsWith("the spans view has 260 bars in 1 lanes, too many for one chart");
    }

    @Test
    void withNoSourcesTheChatAsksAndTheUsersWordsAreMatchedAndConfirmed() {
        week();
        code("09:00", "pat", "A-101");
        final Questions questions = new Questions(Map.of("sources", TimelineSourceChoice.OWN_WORDS, "other",
                "the events index", "indexes", List.of("Events")));
        final Map<String, Object> arguments = arguments(Map.of());
        arguments.remove("sources");

        final String text = tool.execute(ToolCalls.call(ToolName.ACTIVITY_TIMELINE.id(), JsonUtil.writeValueAsString(
                arguments, false)), chat(questions, ModelSideCalls.NONE)).text();

        assertThat(questions.forms).extracting(form -> ((Map<String, Object>) form.get("properties")).keySet())
                .containsExactly(java.util.Set.of("sources", "other"), java.util.Set.of("indexes"));
        // Offered: all supported (the default) or their own words; no dashboard is attached.
        assertThat((List<String>) ((Map<String, Object>) ((Map<String, Object>) questions.forms.getFirst()
                .get("properties")).get("sources")).get("enum")).containsExactly(TimelineSourceChoice.ALL,
                TimelineSourceChoice.OWN_WORDS);
        assertThat(text).contains("Sources: the data sources matching the user's words 'the events index', as they "
                                  + "confirmed.").contains("- Events: user field UserId");
    }

    @Test
    void theUsersSourcesAnswerIsReusedForTheSamePersonsLaterCallInTheChatWithNoFormAsked() {
        // Otherwise the first call (nothing of the person's in its period) asks which sources, the user chooses all,
        // and the second, with a period, asks the same form again.
        week();
        final Questions questions = new Questions(Map.of("sources", TimelineSourceChoice.ALL));
        final ToolCallContext chat = chat(questions, ModelSideCalls.NONE);
        final Map<String, Object> first = arguments(Map.of("time_from", "2026-11-01T00:00:00Z", "time_to",
                "2026-11-01T18:00:00Z"));
        first.remove("sources");
        tool.execute(nextCall(first), chat);
        assertThat(sourceForms(questions)).isEqualTo(1);
        final Map<String, Object> second = arguments(Map.of());
        second.remove("sources");

        final String text = tool.execute(nextCall(second), chat).text();

        assertThat(sourceForms(questions)).isEqualTo(1);
        assertThat(text).contains("Sources: as the user chose earlier in this chat (all supported data sources)")
                .contains("- Events: user field UserId");
    }

    @Test
    void aCallNamingSourcesReadsThemAndLeavesTheUsersEarlierAnswerForTheNextCallNamingNone() {
        week();
        final Questions questions = new Questions(Map.of("sources", TimelineSourceChoice.ALL));
        final ToolCallContext chat = chat(questions, ModelSideCalls.NONE);
        final Map<String, Object> asking = arguments(Map.of());
        asking.remove("sources");
        tool.execute(nextCall(asking), chat);

        final String named = tool.execute(nextCall(arguments(Map.of())), chat).text();
        final String again = tool.execute(nextCall(asking), chat).text();

        assertThat(named).contains("Sources: the call's.");
        assertThat(again).contains("Sources: as the user chose earlier in this chat (all supported data sources)");
        assertThat(sourceForms(questions)).isEqualTo(1);
    }

    @Test
    void theCallThatAskedMadeAgainOnceItsFormsAreAnsweredSaysTheUserChoseThemNotEarlier() {
        // A chat makes the call again after each of its forms is answered (e.g. its effort form after the sources
        // forms), giving it its own answers: its result says how they were chosen as before.
        week();
        final Questions questions = new Questions(Map.of("sources", TimelineSourceChoice.ALL));
        final ToolCallContext chat = chat(questions, ModelSideCalls.NONE);
        final Map<String, Object> asking = arguments(Map.of());
        asking.remove("sources");
        final ToolCall call = nextCall(asking);
        tool.execute(call, chat);

        final String again = tool.execute(call, chat).text();

        assertThat(again).contains("Sources: all supported data sources, as the user chose");
        assertThat(sourceForms(questions)).isEqualTo(2);
    }

    @Test
    void anotherPersonsCallIsAskedAfreshAndTheSamePersonInAnotherCaseIsNot() {
        week();
        final Questions questions = new Questions(Map.of("sources", TimelineSourceChoice.ALL));
        final ToolCallContext chat = chat(questions, ModelSideCalls.NONE);
        final Map<String, Object> asking = arguments(Map.of());
        asking.remove("sources");
        tool.execute(nextCall(asking), chat);

        final Map<String, Object> upper = new LinkedHashMap<>(asking);
        upper.put("entity", "PAT");
        tool.execute(nextCall(upper), chat);
        assertThat(sourceForms(questions)).isEqualTo(1);
        final Map<String, Object> other = new LinkedHashMap<>(asking);
        other.put("entity", "bob");
        tool.execute(nextCall(other), chat);

        assertThat(sourceForms(questions)).isEqualTo(2);
    }

    @Test
    void theSourcesTheUsersWordsNamedAreReusedAsConfirmedWithNoFormAsked() {
        week();
        code("09:00", "pat", "A-101");
        final Questions questions = new Questions(Map.of("sources", TimelineSourceChoice.OWN_WORDS, "other",
                "the events index", "indexes", List.of("Events")));
        final ToolCallContext chat = chat(questions, ModelSideCalls.NONE);
        final Map<String, Object> asking = arguments(Map.of());
        asking.remove("sources");
        tool.execute(nextCall(asking), chat);
        assertThat(questions.forms).hasSize(2);

        final String text = tool.execute(nextCall(asking), chat).text();

        assertThat(questions.forms).hasSize(2);
        assertThat(text).contains("Sources: as the user chose earlier in this chat (the data sources matching their "
                                  + "words 'the events index': Events).");
    }

    @Test
    void overMcpWithNoSourcesEverySupportedIndexIsReadThoseWithoutTheUserListedAndLeftOut() {
        week();
        Mockito.when(agentInstructions.fieldsRuled(Mockito.any(), Mockito.eq(CODES))).thenReturn(Map.of(
                InstructionRules.USER_FIELD, new FieldRule(List.of("user"), "/")));
        final Map<String, Object> arguments = arguments(Map.of());
        arguments.remove("sources");

        final Map<String, Object> result = json(mcp(), arguments);

        assertThat((String) result.get("sources_chosen")).startsWith("all supported data sources (2 Elastic "
                                                                     + "Index(es) you can use holding documents in "
                                                                     + "the period)");
        assertThat((List<Map<String, Object>>) result.get("sources")).extracting(source -> source.get("index"))
                .containsExactly("Events");
        assertThat((List<Map<String, Object>>) result.get("left_out")).singleElement().satisfies(left ->
                assertThat(left).containsEntry("index", "Codes").containsEntry("why", "no events of pat in the "
                                                                                      + "period"));
    }

    @Test
    void withAPeriodGivenTheSupportedIndexesAreCheckedForDocumentsInIt() {
        week();
        final Map<String, Object> arguments = arguments(Map.of());
        arguments.remove("sources");

        tool.execute(ToolCalls.call(ToolName.ACTIVITY_TIMELINE.id(), JsonUtil.writeValueAsString(arguments, false)),
                mcp());

        assertThat(checkedPeriods).hasSize(2).allSatisfy(period -> assertThat(period).containsExactly(
                Instant.parse("2026-11-10T00:00:00Z"), Instant.parse("2026-11-10T18:00:00Z")));
    }

    @Test
    void withNoPeriodGivenTheSupportedIndexesAreCheckedForDocumentsAtAnyTime() {
        // Otherwise, with the default 7 days, the indexes holding the person's older events are left out as empty
        // before any period is chosen.
        week();
        final Map<String, Object> arguments = arguments(Map.of());
        arguments.remove("sources");
        arguments.remove("time_from");
        arguments.remove("time_to");

        tool.execute(ToolCalls.call(ToolName.ACTIVITY_TIMELINE.id(), JsonUtil.writeValueAsString(arguments, false)),
                mcp());

        assertThat(checkedPeriods).hasSize(2).allSatisfy(period -> assertThat(period).containsOnlyNulls());
    }

    @Test
    void aSupportedIndexWhoseIndicesAreAllWithinAnothersIsReadOnceInTheWiderOne() {
        // e.g. an Exchange Online doc and a combined Email doc whose pattern covers Exchange's index.
        week();
        final ElasticIndexResolver resolver = Mockito.mock(ElasticIndexResolver.class);
        Mockito.when(resolver.resolve(EVENTS)).thenReturn(ElasticIndexResolver.Resolved.of("c1",
                List.of("x-codes", "x-events")));
        Mockito.when(resolver.resolve(CODES)).thenReturn(ElasticIndexResolver.Resolved.of("c1",
                List.of("x-codes")));
        tool.setIndexResolver(() -> resolver);
        final Map<String, Object> arguments = arguments(Map.of());
        arguments.remove("sources");

        final Map<String, Object> result = json(mcp(), arguments);

        assertThat((List<Map<String, Object>>) result.get("sources")).extracting(source -> source.get("index"))
                .containsExactly("Events");
        assertThat((List<Map<String, Object>>) result.get("left_out")).singleElement().satisfies(left ->
                assertThat(left).containsEntry("index", "Codes").containsEntry("why", "its indices are all among "
                                                                                      + "those of Events, read once "
                                                                                      + "there"));
    }

    @Test
    void aSourceGivenWithMoreThanItsIndexIsReadWhateverItsIndicesOverlap() {
        week();
        final ElasticIndexResolver resolver = Mockito.mock(ElasticIndexResolver.class);
        Mockito.when(resolver.resolve(Mockito.any())).thenReturn(ElasticIndexResolver.Resolved.of("c1",
                List.of("x-events")));
        tool.setIndexResolver(() -> resolver);
        final Map<String, Object> arguments = arguments(Map.of());
        arguments.put("sources", List.of(Map.of("index", "Events", "host", "HostName"), Map.of("index", "Codes",
                "user", "user")));

        json(mcp(), arguments);

        Mockito.verifyNoInteractions(resolver);
    }

    @Test
    void aSourceThatCantBeReadIsLeftOutWithItsReasonAndTheOthersAreRead() {
        // One cluster without its credentials must not fail the whole timeline.
        week();
        streams.refuse(CODES, "missing authentication credentials for REST request [/]");
        final Map<String, Object> arguments = arguments(Map.of());
        arguments.put("sources", List.of(Map.of("index", "Events", "host", "HostName"), Map.of("index", "Codes",
                "user", "user")));

        final Map<String, Object> result = json(mcp(), arguments);

        assertThat((List<Map<String, Object>>) result.get("sources")).extracting(source -> source.get("index"))
                .containsExactly("Events");
        assertThat((List<Map<String, Object>>) result.get("left_out")).singleElement().satisfies(left ->
                assertThat(left).containsEntry("index", "Codes").containsEntry("why", "it can't be read: The "
                                                                                      + "cluster refused to give its "
                                                                                      + "version: missing "
                                                                                      + "authentication credentials "
                                                                                      + "for REST request [/]"));
        assertThat((Long) result.get("events_read")).isPositive();
    }

    @Test
    void whenNoSourceCanBeReadTheCallFailsSayingWhyForEach() {
        week();
        streams.refuse(EVENTS, "missing authentication credentials");
        streams.refuse(CODES, "connection refused");
        final Map<String, Object> arguments = arguments(Map.of());
        arguments.put("sources", List.of(Map.of("index", "Events", "host", "HostName"), Map.of("index", "Codes",
                "user", "user")));

        final String text = tool.execute(ToolCalls.call(ToolName.ACTIVITY_TIMELINE.id(), JsonUtil.writeValueAsString(
                arguments, false)), mcp()).text();

        assertThat(text).startsWith("Error: No source could be read:")
                .contains("- Events: it can't be read: The cluster refused to give its version: missing "
                          + "authentication credentials")
                .contains("- Codes: it can't be read: The cluster refused to give its version: connection refused");
        // One source alone fails as it did.
        arguments.put("sources", List.of(Map.of("index", "Codes", "user", "user")));
        assertThat(tool.execute(ToolCalls.call(ToolName.ACTIVITY_TIMELINE.id(), JsonUtil.writeValueAsString(arguments,
                false)), mcp()).text()).isEqualTo("Error: Source 1: The cluster refused to give its version: "
                                                  + "connection refused.");
    }

    @Test
    void overMcpWithNoSourcesAnAgentsDocsDefaultSourcesAreRead() {
        week();
        Mockito.when(agentInstructions.sourcesRuled(Mockito.any(), Mockito.eq(InstructionRules.TIMELINE_SOURCES)))
                .thenReturn(Optional.of(new SourcesRule(List.of("Events", "No such index"), "/")));
        final Map<String, Object> arguments = arguments(Map.of());
        arguments.remove("sources");

        final Map<String, Object> result = json(mcp(), arguments);

        assertThat((String) result.get("sources_chosen")).isEqualTo("the AGENTS doc's ## Sources (/); not one "
                                                                     + "Elastic Index you can use: No such index");
        assertThat((List<Map<String, Object>>) result.get("sources")).extracting(source -> source.get("index"))
                .containsExactly("Events");
        // Codes, which the doc doesn't name, isn't even probed.
        assertThat(streams.scanned()).allSatisfy(side -> assertThat(side.index()).isEqualTo(EVENTS));
    }

    @Test
    void overMcpPastTenIndexesHoldingTheUsersEventsTheCallingModelChooses() {
        final List<DocRef> many = new ArrayList<>();
        final Map<String, String> mapping = Map.of("@timestamp", "date", "user", "keyword");
        for (int i = 0; i < ActivityTimelineTool.MAX_AUTOMATIC_SOURCES + 1; i++) {
            final DocRef doc = new DocRef(ElasticIndexDoc.TYPE, "many-" + i, "Many " + i);
            many.add(doc);
            streams.add(doc, "@timestamp", mapping).add(new LinkedHashMap<>(Map.of("@timestamp", at("09:00"),
                    "user", "pat")));
        }
        Mockito.when(dataSourceAccess.listUsable()).thenReturn(many);
        Mockito.when(dataSourceAccess.find(Mockito.anyString())).thenAnswer(invocation -> many.stream()
                .filter(doc -> doc.getUuid().equals(invocation.getArgument(0)))
                .toList());
        final Map<String, Object> arguments = arguments(Map.of("user_field", "user"));
        arguments.remove("sources");

        final String text = tool.execute(ToolCalls.call(ToolName.ACTIVITY_TIMELINE.id(), JsonUtil.writeValueAsString(
                arguments, false)), mcp()).text();

        assertThat(text).contains("11 Elastic Indexes hold pat's events in the period, more than the 10 a timeline "
                                  + "reads unasked").contains("- Many 0 (many-0): ").contains("user field user");
        // Probed, never read.
        assertThat(streams.scanned()).hasSize(ActivityTimelineTool.MAX_AUTOMATIC_SOURCES + 1);
    }

    @Test
    void aPersonIsReadByThePersonFieldWhereAnIndexHasOneElseByEachOfTheLogonIds() {
        week();
        // The same person's admin account, on the index with no person field.
        final Map<String, Object> admin = new LinkedHashMap<>(Map.of("EventTime", at("11:00"), "UserId", "adm-pat",
                "HostName", "srv-01", "SchemaAction", "View", "StreamId", STREAM, "EventId", 500L));
        events.add(admin);
        codes.add(new LinkedHashMap<>(Map.of("@timestamp", at("09:00"), "user", "PAT01", "staff", "P1", "code",
                "A-1")));
        codes.add(new LinkedHashMap<>(Map.of("@timestamp", at("09:10"), "user", "PAT01", "staff", "P1", "code",
                "A-1")));
        // Another person's, never read.
        codes.add(new LinkedHashMap<>(Map.of("@timestamp", at("09:20"), "user", "BOB01", "staff", "P2", "code",
                "A-1")));
        final Map<String, Object> arguments = arguments(Map.of("person", "P1", "person_field", "staff", "logon_ids",
                List.of("adm-pat"), "sources", List.of("Events", "Codes")));

        final Map<String, Object> result = json(mcp(), arguments);

        final List<Map<String, Object>> sources = (List<Map<String, Object>>) result.get("sources");
        assertThat(sources).extracting(source -> source.get("index"), source -> source.get("by"),
                source -> source.get("user_field"), source -> source.get("events")).containsExactly(
                org.assertj.core.groups.Tuple.tuple("Events", "by logon id", "UserId", 12L),
                org.assertj.core.groups.Tuple.tuple("Codes", "by person id", "staff", 2L));
        // Each account kept visible, and the others said not to be included.
        assertThat(sources.getFirst()).containsEntry("accounts", Map.of("pat", 11L, "adm-pat", 1L));
        assertThat(sources.get(1)).doesNotContainKey("accounts");
        assertThat(result).containsEntry("entity", "P1")
                .containsEntry("other_accounts", PersonScope.OTHER_ACCOUNTS_LINKED);
    }

    @Test
    void lanesByAccountOfASourceReadByPersonIdAreItsLogonAccountsNotThePersonId() {
        personWithAdminAccount();
        final Map<String, Object> arguments = arguments(Map.of("person", "P1", "person_field", "PersonId", "lanes",
                "account"));

        final Map<String, Object> result = json(mcp(), arguments);

        assertThat((List<Map<String, Object>>) result.get("sources")).singleElement().satisfies(source ->
                assertThat(source).containsEntry("by", "by person id").containsEntry("user_field", "PersonId"));
        // One lane per account carrying the person id, the account column likewise.
        assertThat(personColumn("lane")).containsExactlyInAnyOrder("pat", "adm-pat");
        assertThat(personColumn("account")).containsExactlyInAnyOrder("pat", "adm-pat");
        assertThat(String.valueOf(((Map<String, Object>) result.get("view")).get("lanes")))
                .doesNotContain("show the person id");

        json(mcp(), arguments(Map.of("person", "P1", "person_field", "PersonId", "lanes", "host+account")));
        assertThat(personColumn("lane")).containsExactlyInAnyOrder("ws-09 / pat", "ws-01 / adm-pat");
    }

    @Test
    void theLogonAccountsOfASourceReadByPersonIdAreRecommendedAsLanes() {
        personWithAdminAccount();

        final Map<String, Object> result = json(mcp(), arguments(Map.of("person", "P1", "person_field",
                "PersonId")));

        final Map<String, Object> lanes = (Map<String, Object>) ((Map<String, Object>) result.get("view"))
                .get("lanes");
        assertThat(lanes).containsEntry("by", "host");
        assertThat((List<String>) lanes.get("recommended")).first().isEqualTo("account");
        assertThat(String.valueOf(lanes.get("said"))).contains("Recommended: account (2 accounts: pat, adm-pat)");
    }

    @Test
    void lanesByAccountOfASourceReadByPersonIdWithNoAccountFieldShowThePersonIdAndSaySo() {
        personWithAdminAccount();
        final Map<String, Object> arguments = arguments(Map.of("person", "P1", "person_field", "PersonId", "lanes",
                "account"));
        // No user field given, and none an AGENTS doc, plan or convention gives.
        arguments.remove("user_field");

        final Map<String, Object> result = json(mcp(), arguments);

        assertThat(personColumn("lane")).containsOnly("P1");
        assertThat((List<String>) ((Map<String, Object>) ((Map<String, Object>) result.get("view")).get("lanes"))
                .get("notes")).contains("Lanes by account show the person id (P1) for Events: it is read by person "
                                        + "id and no field holding the logon account was found (name it with "
                                        + "user_field, or a ## Fields 'user:' line in the AGENTS doc), so its "
                                        + "accounts aren't told apart.");
    }

    @Test
    void aSourceWhereNoLogonIdMatchesIsLeftOutWithAHintAndNoSearchForOtherForms() {
        week();
        Mockito.when(agentInstructions.fieldsRuled(Mockito.any(), Mockito.eq(CODES))).thenReturn(Map.of(
                InstructionRules.USER_FIELD, new FieldRule(List.of("user"), "/")));
        code("09:00", "CORP\\pat", "A-101");
        final Map<String, Object> arguments = arguments(Map.of("logon_ids", List.of("CORP\\pat", "adm-pat"),
                "sources", List.of("Events", "Codes")));
        arguments.remove("entity");

        final Map<String, Object> result = json(mcp(), arguments);

        assertThat((List<Map<String, Object>>) result.get("sources")).singleElement().satisfies(source ->
                assertThat(source).containsEntry("index", "Codes").containsEntry("accounts",
                        Map.of("CORP\\pat", 1L)));
        // The index holds the user without the domain: not searched for, a hint how to ask.
        assertThat((List<Map<String, Object>>) result.get("left_out")).singleElement().satisfies(left ->
                assertThat(left).containsEntry("index", "Events").containsEntry("why", "no events by logon id "
                                                                                       + "(CORP\\pat, adm-pat) in "
                                                                                       + "the period. "
                                                                                       + EVENTS_HINT));
        assertThat(scripted()).isEmpty();
    }

    @Test
    void aPersonOnAnIndexWithNoPersonFieldAndNoLogonIdsIsLeftOutSayingWhy() {
        week();
        codes.add(new LinkedHashMap<>(Map.of("@timestamp", at("09:00"), "user", "PAT01", "staff", "P1", "code",
                "A-1")));
        final Map<String, Object> arguments = arguments(Map.of("person", "P1", "person_field", "staff", "sources",
                List.of("Events", "Codes")));
        arguments.remove("entity");

        final Map<String, Object> result = json(mcp(), arguments);

        assertThat((List<Map<String, Object>>) result.get("sources")).extracting(source -> source.get("index"))
                .containsExactly("Codes");
        assertThat((List<Map<String, Object>>) result.get("left_out")).singleElement().satisfies(left ->
                assertThat((String) left.get("why")).contains("no field holding the person id"));
        assertThat(result).doesNotContainKey("other_accounts");
    }

    @Test
    void aPeriodWithMoreEventsThanATimelineReadsIsGivenADayAtATimeAndNoneIsRead() {
        final List<ElasticEsql.Request> asked = new ArrayList<>();
        Mockito.when(agentInstructions.fieldsRuled(Mockito.any(), Mockito.eq(EVENTS))).thenReturn(Map.of(
                InstructionRules.EVENT_TYPE_FIELD, new FieldRule(List.of("TypeId"), "/")));
        typed("09:00", 9, "vpn-up", null);
        typed("09:10", 9, "vpn-up", null);
        typed("09:20", 9, "vpn-up", null);
        Mockito.when(elasticEsql.query(Mockito.any())).thenAnswer(invocation -> {
            final ElasticEsql.Request request = invocation.getArgument(0);
            asked.add(request);
            final List<List<Object>> rows = request.pipeline().contains("first_seen")
                    ? List.of(List.of("2026-09-01T08:00:00.000Z", "2026-11-09T17:00:00.000Z", 2_000_000L))
                    : request.pipeline().contains("BY day, ")
                            ? List.of(List.of(1_200_000L, "2026-10-02", "doc-read"), List.of(800_000L, "2026-10-03",
                            "vpn-up"))
                            : List.of(List.of(1_200_000L, "2026-10-02"), List.of(800_000L, "2026-10-03"));
            return ElasticEsql.Result.builder()
                    .query("FROM x")
                    .indexName("x")
                    .rows(rows)
                    .tookMs(1)
                    .limit(1)
                    .grouped(true)
                    .version("9.5.3")
                    .build();
        });

        // Within the 30 days built without asking.
        final Map<String, Object> result = json(mcp(), arguments(Map.of("time_from", "2026-10-12T00:00:00Z")));

        assertThat(result).containsEntry("overview", true).containsEntry("active_days", 2L);
        assertThat((String) result.get("why")).startsWith("2000000 events in the period, more than the");
        assertThat((List<Map<String, Object>>) result.get("days")).extracting(day -> day.get("day"))
                .containsExactly("2026-10-02", "2026-10-03");
        assertThat((String) result.get("next")).startsWith("Pick the days to read in detail");
        // No raw read: only the probe of the first events (which finds the element field), nor their XML.
        assertThat(streams.scanned()).hasSize(1);
        assertThat(result).doesNotContainKey("events_read");
        Mockito.verifyNoInteractions(eventXml);
        // The count, the days, and the days by the index's type field, in the user's zone.
        assertThat(asked).hasSize(3);
        assertThat(asked.get(2).pipeline()).contains("BY day, `TypeId`");
        assertThat(asked.get(2).timeZone()).isEqualTo("Z");
        assertThat(files.content(FOLDER + ActivityTimelineTool.OVERVIEW_FILE).orElseThrow())
                .contains("2026-10-02,Events,doc-read,1200000");
    }

    @Test
    void aPeriodWithNoneOfTheUsersEventsGivesEachSourcesFirstAndLastAtAnyTime() {
        week();
        final List<ElasticEsql.Request> asked = new ArrayList<>();
        Mockito.when(elasticEsql.query(Mockito.any())).thenAnswer(invocation -> {
            final ElasticEsql.Request request = invocation.getArgument(0);
            asked.add(request);
            return ElasticEsql.Result.builder()
                    .query("FROM x")
                    .indexName("x")
                    .columns(List.of(new ElasticEsql.Column("first", "date"), new ElasticEsql.Column("last", "date"),
                            new ElasticEsql.Column("events", "long")))
                    .rows(List.of(List.of("2026-11-10T08:55:00.000Z", "2026-11-10T10:30:00.000Z", 11L)))
                    .tookMs(1)
                    .limit(1)
                    .version("9.5.3")
                    .build();
        });
        final Map<String, Object> arguments = arguments(Map.of("time_from", "2026-11-20T00:00:00Z", "time_to",
                "2026-11-21T00:00:00Z"));

        final Map<String, Object> result = json(mcp(), arguments);

        assertThat(result).containsEntry("events_read", 0L);
        // A period the call names is never moved.
        assertThat((Map<String, Object>) result.get("time")).containsEntry("from", "2026-11-20T00:00:00Z")
                .doesNotContainKey("note");
        assertThat((List<Map<String, Object>>) result.get("none_in_period")).singleElement().satisfies(range ->
                assertThat(range).containsEntry("source", "Events").containsEntry("events", 11L)
                        .containsEntry("first", "2026-11-10T08:55:00.000Z")
                        .containsEntry("last", "2026-11-10T10:30:00.000Z"));
        // The windows of their activity up to their last event, in the call's zone, each exactly its days.
        assertThat((List<Map<String, Object>>) result.get("up_to_last_event")).containsExactly(
                Map.of("days", 7L, "time_from", "2026-11-04", "time_to", "2026-11-10"),
                Map.of("days", 30L, "time_from", "2026-10-12", "time_to", "2026-11-10"),
                Map.of("days", 90L, "time_from", "2026-08-13", "time_to", "2026-11-10"));
        // The period's events counted first, then one aggregate on the user's events at any time.
        assertThat(asked).hasSize(2);
        assertThat(asked.getFirst().timeRange()).isNotNull();
        assertThat(asked.getLast()).satisfies(request -> {
            // Not "first" or "last", which ES|QL keeps for itself.
            assertThat(request.pipeline()).isEqualTo("| STATS first_seen = MIN(`EventTime`), last_seen = "
                                                     + "MAX(`EventTime`), events = COUNT(*)");
            assertThat(request.timeRange()).isNull();
            assertThat(request.filter().toString()).contains("UserId").contains("pat");
        });
        // Where every source is left out, the refusal says it too.
        final Map<String, Object> two = new LinkedHashMap<>(arguments);
        two.put("sources", List.of("Events", "Codes"));
        Mockito.when(agentInstructions.fieldsRuled(Mockito.any(), Mockito.eq(CODES))).thenReturn(Map.of(
                InstructionRules.USER_FIELD, new FieldRule(List.of("user"), "/")));
        assertThat(tool.execute(ToolCalls.call(ToolName.ACTIVITY_TIMELINE.id(), JsonUtil.writeValueAsString(two,
                false)),
                mcp()).text()).contains("None in the period. Their events at any time, per source:\n- Events: 11 "
                                        + "event(s), first 2026-11-10T08:55:00.000Z, last "
                                        + "2026-11-10T10:30:00.000Z")
                .contains("\n- The 7 days of their activity up to their last event: time_from 2026-11-04, time_to "
                          + "2026-11-10\n- The 30 days of their activity up to their last event: time_from "
                          + "2026-10-12, time_to 2026-11-10\n- The 90 days of their activity up to their last event: "
                          + "time_from 2026-08-13, time_to 2026-11-10");
    }

    // ------------------------------------------------------------------------------------------------

    // A morning: a logon, web views, a mail sent, a lock and an unlock, a process run; the XML holds the user as
    // the source wrote it and its own (wrong) times.
    // ------------------------------------------------------------------------------------------------
    // Reading: roles by type, each event's own pipeline's fields, XML only where unmapped

    @Test
    void aTypeTheCatalogueOfItsStreamsTranslationGivesARoleNeedsNoClassifyingAndNoXml() {
        typed("09:00", 9, "vpn-up", null);
        typed("09:10", 9, "doc-read", "https://intranet.example.org/a");
        typed("09:20", 9, "doc-read", "https://intranet.example.org/b");
        typed("09:30", 9, "noise", null);
        typed("09:40", 9, "vpn-down", null);
        Mockito.when(agentInstructions.fieldsRuled(Mockito.any(), Mockito.eq(EVENTS))).thenReturn(Map.of(
                InstructionRules.EVENT_TYPE_FIELD, new FieldRule(List.of("TypeId"), "/"),
                InstructionRules.OBJECT_FIELD, new FieldRule(List.of("url"), "/")));
        final DocRef translation = new DocRef("Pipeline", "vpn-uuid", "VPN translation");
        final PipelineFacts facts = new PipelineFacts(translation, true, List.of(), null,
                new DocRef(DocumentationDoc.TYPE, "notes-uuid", "VPN source notes"), null);
        Mockito.when(streamProvenance.of(Mockito.any())).thenReturn(new Provenance(Map.of(9L, new StreamSource(9L,
                "VPN-EU", "Events", translation, null, 8L)), 0, Map.of(translation.getUuid(), facts)));
        Mockito.when(streamProvenance.timelineRoles(facts)).thenReturn(Map.of(
                "vpn-up", new TimelineRoles.Role("vpn-up", TimelineRole.ACTIVE, "authenticate", "given"),
                "vpn-down", new TimelineRoles.Role("vpn-down", TimelineRole.IDLE, "authenticate", "given"),
                "doc-read", new TimelineRoles.Role("doc-read", TimelineRole.ACTION, "view", "schema"),
                "noise", new TimelineRoles.Role("noise", TimelineRole.IGNORE, "event", "given")));

        // Over MCP with no model: no codes left to classify, so no refusal.
        final Map<String, Object> result = json(mcp(), arguments(Map.of()));

        final Map<String, Object> source = ((List<Map<String, Object>>) result.get("sources")).getFirst();
        // The type read from the index's event type field; its role the catalogue's.
        assertThat(source).containsEntry("classified_by", Map.of("event type field", 5L));
        assertThat((Map<String, Object>) source.get("roles_from")).containsOnlyKeys(TypeRoleLookup.FROM_CATALOGUE);
        assertThat(result).containsEntry("events_ignored", 1L).doesNotContainKey("event_types_lines_to_offer");
        // The object mapped for the index labels the period, which the catalogue's idle type ends.
        assertThat(files.content(FOLDER + ActivityTimelineTool.SPANS_FILE).orElseThrow())
                .contains("2026-11-10T09:10:00Z,2026-11-10T09:40:00Z,View https://intranet.example.org/a (2 events),"
                          + "doc-read ×2,");
        // Its kind the catalogue's.
        assertThat(files.content(FOLDER + ActivityTimelineTool.ACTIONS_FILE).orElseThrow()).contains(",view,");
        // One batched lookup of the streams read; their roles read once for the translation; no XML.
        Mockito.verify(streamProvenance, Mockito.times(1)).of(Set.of(9L));
        Mockito.verify(streamProvenance, Mockito.times(1)).timelineRoles(facts);
        Mockito.verifyNoInteractions(eventXml);
    }

    @Test
    void anEventCodeNothingSettlesHasItsElementAndActionReadFromTheXmlBeforeAnyModelIsAsked() {
        typed("09:00", 9, "proc-start", null);
        xml.put("9:" + eventId, "<Event><EventDetail><TypeId>proc-start</TypeId><Process><Action>Execute</Action>"
                                + "<Command>C:\\Windows\\notepad.exe</Command><ProcessId>42</ProcessId></Process>"
                                + "</EventDetail></Event>");
        typed("09:30", 9, "proc-end", null);
        xml.put("9:" + eventId, "<Event><EventDetail><TypeId>proc-end</TypeId><Process><Action>Terminate</Action>"
                                + "<Command>C:\\Windows\\notepad.exe</Command><ProcessId>42</ProcessId></Process>"
                                + "</EventDetail></Event>");
        Mockito.when(agentInstructions.fieldsRuled(Mockito.any(), Mockito.eq(EVENTS))).thenReturn(Map.of(
                InstructionRules.EVENT_TYPE_FIELD, new FieldRule(List.of("TypeId"), "/")));

        // Over MCP with no model: the XML settles the codes, so no refusal.
        final Map<String, Object> result = json(mcp(), arguments(Map.of()));

        final Map<String, Object> source = ((List<Map<String, Object>>) result.get("sources")).getFirst();
        assertThat(source).containsEntry("classified_by", Map.of("Events XML", 2L));
        assertThat((Map<String, Object>) source.get("roles_from")).containsOnlyKeys(TypeRoleLookup.FROM_SCHEMA);
        assertThat((List<Map<String, Object>>) ((Map<String, Object>) result.get("events_xml")).get("paths_read"))
                .singleElement().satisfies(paths -> assertThat(paths).containsEntry("paths",
                        // Not TypeId: the AGENTS doc's TypeId field holds it (named though indexed).
                        List.of("EventDetail/* (the element)", "EventDetail/*/Action")).containsEntry("events", 2L));
        assertThat(files.content(FOLDER + ActivityTimelineTool.SPANS_FILE).orElseThrow())
                .contains(",Execute/Terminate notepad.exe (2 events),proc-start to proc-end,");
    }

    @Test
    void anUnsettledCodeIsClassifiedOnceFromAFewOfItsEventsReadFirstAndTheRestReadForKeysWithinTheCap() {
        for (int i = 0; i < 10; i++) {
            typed("09:" + (10 + 4 * i), 9, "proc-start", null);
            xml.put("9:" + eventId, "<Event><EventDetail><TypeId>proc-start</TypeId><Process><Action>Execute"
                                    + "</Action><Command>C:\\Windows\\notepad.exe</Command><ProcessId>" + i
                                    + "</ProcessId></Process></EventDetail></Event>");
            typed("09:" + (12 + 4 * i), 9, "proc-end", null);
            xml.put("9:" + eventId, "<Event><EventDetail><TypeId>proc-end</TypeId><Process><Action>Terminate"
                                    + "</Action><Command>C:\\Windows\\notepad.exe</Command><ProcessId>" + i
                                    + "</ProcessId></Process></EventDetail></Event>");
        }
        Mockito.when(agentInstructions.fieldsRuled(Mockito.any(), Mockito.eq(EVENTS))).thenReturn(Map.of(
                InstructionRules.EVENT_TYPE_FIELD, new FieldRule(List.of("TypeId"), "/")));

        // An XML cap of a few events per code: each code's few read first, classified once, applied to all.
        final int perCode = ActivityTimelineTool.XML_EVENTS_PER_CODE;
        final Map<String, Object> result = json(mcpWithXmlCap(2 * perCode), arguments(Map.of()));

        final ArgumentCaptor<Map<Long, List<Long>>> ids = ArgumentCaptor.forClass(Map.class);
        Mockito.verify(eventXml, Mockito.times(1)).read(Mockito.any(), ids.capture(), Mockito.anyInt(),
                Mockito.any(), Mockito.any());
        assertThat(ids.getValue().values().stream().mapToInt(List::size).sum()).isEqualTo(2 * perCode);
        final Map<String, Object> source = ((List<Map<String, Object>>) result.get("sources")).getFirst();
        assertThat(source).containsEntry("classified_by", Map.of("Events XML", 2L * perCode,
                "Events XML of its code", 20L - 2L * perCode));
        // Every code classified within the cap: none past it.
        assertThat((Map<String, Object>) result.get("events_xml")).containsEntry("read", 2L * perCode)
                .containsEntry("past_the_cap", 0L);
        assertThat((Map<String, Object>) source.get("roles_from")).containsOnlyKeys(TypeRoleLookup.FROM_SCHEMA);
        assertThat(files.content(FOLDER + ActivityTimelineTool.SPANS_FILE).orElseThrow())
                .contains("proc-start to proc-end");

        // Within a larger cap the rest of the codes' events are read too, for the keys only their XML holds (each
        // process's id): every process paired.
        final Map<String, Object> whole = json(mcp(), arguments(Map.of()));
        assertThat(((List<Map<String, Object>>) whole.get("sources")).getFirst()).containsEntry("classified_by",
                Map.of("Events XML", 20L));
        assertThat(files.content(FOLDER + ActivityTimelineTool.SPANS_FILE).orElseThrow().lines()
                .filter(line -> line.contains("proc-start to proc-end")).count()).isEqualTo(10);
    }

    private ToolCallContext mcpWithXmlCap(final int cap) {
        return ToolCallContext.builder(new ToolSession(ToolSession.Kind.MCP, "mcp-1",
                        new ToolCaller(ToolCaller.Kind.EXTERNAL_CLIENT, "A client")))
                .workspace(new SessionWorkspace(files.workspace(), CHAT))
                .userQuestions(UserQuestions.NONE)
                .limits(SessionLimits.lookedUp(() -> new AiWorkspaceConfig(null, null, null, null, null, null, null,
                        null, null, null, null, null, null, null, null, null, null, null, null, null, null, null,
                        null, null, cap, null)))
                .build();
    }

    @Test
    void byDefaultASettledCodesEventsXmlIsNotReadAndTheResultSaysTheMode() {
        settledCodeOfMixedTypes(10);

        final Map<String, Object> result = json(mcp(), arguments(Map.of()));

        // The AGENTS doc settles the code: no Events XML read, every event classified by its code.
        Mockito.verify(eventXml, Mockito.never()).read(Mockito.any(), Mockito.any(), Mockito.anyInt(),
                Mockito.any(), Mockito.any());
        final Map<String, Object> source = ((List<Map<String, Object>>) result.get("sources")).getFirst();
        assertThat(source).containsEntry("classified_by", Map.of("event type field", 10L));
        assertThat((Map<String, Object>) result.get("events_xml")).containsEntry("mode",
                        ActivityTimelineTool.EVENTS_XML_AS_NEEDED).containsEntry("read", 0L)
                .containsEntry("past_the_cap", 0L);
    }

    @Test
    void eventsXmlEachReadsEveryEventsXmlAndClassifiesEachFromItsOwn() {
        settledCodeOfMixedTypes(10);

        final Map<String, Object> result = json(mcp(), arguments(Map.of(ActivityTimelineTool.READ_EVENTS_XML_ARG,
                ActivityTimelineTool.EVENTS_XML_EACH)));

        final ArgumentCaptor<Map<Long, List<Long>>> ids = ArgumentCaptor.forClass(Map.class);
        Mockito.verify(eventXml, Mockito.times(1)).read(Mockito.any(), ids.capture(), Mockito.anyInt(),
                Mockito.any(), Mockito.any());
        assertThat(ids.getValue().values().stream().mapToInt(List::size).sum()).isEqualTo(10);
        final Map<String, Object> source = ((List<Map<String, Object>>) result.get("sources")).getFirst();
        assertThat(source).containsEntry("classified_by", Map.of("Events XML", 10L));
        // The AGENTS doc's role still applies to the code.
        assertThat((Map<String, Object>) source.get("roles_from")).containsOnlyKeys(TypeRoleLookup.FROM_AGENTS);
        assertThat((Map<String, Object>) result.get("events_xml")).containsEntry("mode",
                        ActivityTimelineTool.EVENTS_XML_EACH).containsEntry("read", 10L)
                .containsEntry("past_the_cap", 0L).doesNotContainKey("narrow_the_period");
        // Each event its own type, from its own XML: the code's two event types both seen.
        assertThat(files.content(FOLDER + ActivityTimelineTool.EVENTS_FILE).orElseThrow())
                // Each with its account (for the table of a bar's events).
                .contains(",action,process execute,ws-09,pat,notepad.exe,,,Execute notepad.exe,9,1,audit,Events XML")
                .contains(",action,view,ws-09,pat,,,doc1.txt,View doc1.txt,9,2,audit,Events XML");
    }

    @Test
    void eventsXmlEachReadsWithinTheCapAndSaysWhereTheCapCutIt() {
        settledCodeOfMixedTypes(10);

        final Map<String, Object> result = json(mcpWithXmlCap(4), arguments(Map.of(
                ActivityTimelineTool.READ_EVENTS_XML_ARG, ActivityTimelineTool.EVENTS_XML_EACH)));

        final ArgumentCaptor<Map<Long, List<Long>>> ids = ArgumentCaptor.forClass(Map.class);
        Mockito.verify(eventXml, Mockito.times(1)).read(Mockito.any(), ids.capture(), Mockito.anyInt(),
                Mockito.any(), Mockito.any());
        assertThat(ids.getValue().values().stream().mapToInt(List::size).sum()).isEqualTo(4);
        final Map<String, Object> source = ((List<Map<String, Object>>) result.get("sources")).getFirst();
        // The rest classified by their code, from its events read.
        assertThat(source).containsEntry("classified_by", Map.of("Events XML", 4L, "Events XML of its code", 6L));
        final Map<String, Object> xmlRead = (Map<String, Object>) result.get("events_xml");
        assertThat(xmlRead).containsEntry("mode", ActivityTimelineTool.EVENTS_XML_EACH).containsEntry("read", 4L)
                .containsEntry("with_ids", 10L).containsEntry("past_the_cap", 6L);
        assertThat((String) xmlRead.get("narrow_the_period")).contains("More than 4 events",
                ActivityTimelineTool.READ_EVENTS_XML_ARG);
    }

    @Test
    void anInvalidEventsXmlIsRefused() {
        settledCodeOfMixedTypes(2);

        final String text = tool.execute(ToolCalls.call(ToolName.ACTIVITY_TIMELINE.id(), JsonUtil.writeValueAsString(
                arguments(Map.of(ActivityTimelineTool.READ_EVENTS_XML_ARG, "all")), false)), mcp()).text();

        assertThat(text).startsWith("Error: ").contains(ActivityTimelineTool.READ_EVENTS_XML_ARG, "as_needed", "each");
        Mockito.verify(eventXml, Mockito.never()).read(Mockito.any(), Mockito.any(), Mockito.anyInt(),
                Mockito.any(), Mockito.any());
    }

    @Test
    void theSchemaOffersEventsXmlsModes() {
        assertThat(tool.definition().parameters().properties().get(ActivityTimelineTool.READ_EVENTS_XML_ARG))
                .isInstanceOfSatisfying(ToolSchema.EnumSchema.class, values -> assertThat(values.values())
                        .containsExactly(ActivityTimelineTool.EVENTS_XML_AS_NEEDED,
                                ActivityTimelineTool.EVENTS_XML_EACH));
    }

    // Events of one code an AGENTS doc settles, whose XML holds two event types (alternately a process started and
    // a document viewed): the code doesn't settle an event's type.
    private void settledCodeOfMixedTypes(final int count) {
        for (int i = 0; i < count; i++) {
            typed("09:" + (10 + 2 * i), 9, "audit", null);
            xml.put("9:" + eventId, i % 2 == 0
                    ? "<Event><EventDetail><TypeId>audit</TypeId><Process><Action>Execute</Action><Command>"
                      + "C:\\Windows\\notepad.exe</Command></Process></EventDetail></Event>"
                    : "<Event><EventDetail><TypeId>audit</TypeId><View><Document><Title>doc" + i
                      + ".txt</Title></Document></View></EventDetail></Event>");
        }
        Mockito.when(agentInstructions.fieldsRuled(Mockito.any(), Mockito.eq(EVENTS))).thenReturn(Map.of(
                InstructionRules.EVENT_TYPE_FIELD, new FieldRule(List.of("TypeId"), "/")));
        Mockito.when(agentInstructions.eventTypesRuled(Mockito.any(), Mockito.eq(EVENTS))).thenReturn(Map.of(
                "audit", new TypeRoleRule(TimelineRole.ACTION, "/Indexes")));
    }

    @Test
    void anAgentsDocsEventTypesGiveRolesAndTheModelsClassificationIsOfferedAsLines() {
        typed("09:00", 9, "Tun-Ascend", null);
        typed("09:10", 9, "file-open", null);
        typed("09:30", 9, "Tun-Recede", null);
        Mockito.when(agentInstructions.fieldsRuled(Mockito.any(), Mockito.eq(EVENTS))).thenReturn(Map.of(
                InstructionRules.EVENT_TYPE_FIELD, new FieldRule(List.of("TypeId"), "/")));
        Mockito.when(agentInstructions.eventTypesRuled(Mockito.any(), Mockito.eq(EVENTS))).thenReturn(Map.of(
                "tun-ascend", new TypeRoleRule(TimelineRole.ACTIVE, "/Indexes"),
                "Tun-Recede", new TypeRoleRule(TimelineRole.IDLE, "/Indexes")));
        final List<String> asked = new ArrayList<>();
        final ModelSideCalls model = model(asked, "{\"file-open\": {\"role\": \"action\", \"kind\": "
                                                  + "\"file open\"}}");

        final Map<String, Object> result = json(mcpWith(model), arguments(Map.of()));

        // Only the code no AGENTS line gives was asked of the model, once.
        assertThat(asked).singleElement().asString().contains("file-open").doesNotContain("Tun-Ascend");
        final Map<String, Object> source = ((List<Map<String, Object>>) result.get("sources")).getFirst();
        assertThat((Map<String, Object>) source.get("roles_from")).containsOnlyKeys(TypeRoleLookup.FROM_AGENTS,
                TypeRoleLookup.FROM_CODE);
        final Map<String, Object> offer = (Map<String, Object>) result.get("event_types_lines_to_offer");
        assertThat((Map<String, Object>) offer.get("by_index")).containsEntry("Events",
                "## Event types\n\n- file-open: action\n");
        assertThat((String) offer.get("how")).contains("propose_instructions");
    }

    @Test
    void whereThePipelinesFeedingAnIndexDifferEachEventsFieldIsItsOwnPipelines() {
        final DocRef oldIndexing = new DocRef("Pipeline", "old-uuid", "Endpoint indexing V1");
        final DocRef newIndexing = new DocRef("Pipeline", "new-uuid", "Endpoint indexing V2");
        Mockito.when(plans.feedingPlans(EVENTS)).thenReturn(new DataSourceDocumentation.FeedingPlans(
                List.of(oldIndexing, newIndexing), Map.of(
                oldIndexing, List.of(FieldPlan.of(FieldPlan.ELASTICSEARCH, "events", "EventTime", List.of(
                        PlannedField.of("HostName", "keyword", "EventSource/Device/HostName")))),
                newIndexing, List.of(FieldPlan.of(FieldPlan.ELASTICSEARCH, "events", "EventTime", List.of(
                        PlannedField.of("host.name", "keyword", "EventSource/Device/HostName")))))));
        Mockito.when(streamProvenance.of(Mockito.any())).thenReturn(new Provenance(Map.of(
                21L, new StreamSource(21L, "ENDPOINT-A", "Events", oldIndexing, null, null),
                22L, new StreamSource(22L, "ENDPOINT-B", "Events", newIndexing, null, null)), 0, Map.of(
                oldIndexing.getUuid(), new PipelineFacts(oldIndexing, true, List.of(), null, null, null),
                newIndexing.getUuid(), new PipelineFacts(newIndexing, true, List.of(), null, null, null))));
        Mockito.when(documentAccess.canView(Mockito.any())).thenReturn(true);
        hosted("09:00", 21, Map.of("HostName", "ws-a"));
        // The new version's document holds HostName too, meaning something else there.
        hosted("09:05", 22, Map.of("HostName", "relay-01", "host.name", "ws-b"));
        // A stream not looked up: traced to its indexing pipeline by its tasks, once.
        hosted("09:10", 23, Map.of("HostName", "relay-02", "host.name", "ws-c"));
        hosted("09:12", 23, Map.of("HostName", "relay-02", "host.name", "ws-c"));
        Mockito.when(indexingTrace.trace(Mockito.any(), Mockito.any())).thenReturn(new IndexingTrace.Traced(
                Map.of(23L, newIndexing), Map.of(), Set.of()));
        elementInIndex = true;

        final Map<String, Object> result = json(mcp(), arguments(Map.of("sources", List.of("Events"))));

        assertThat((List<String>) result.get("span_hosts")).containsExactlyInAnyOrder("ws-a", "ws-b", "ws-c");
        final Map<String, Object> source = ((List<Map<String, Object>>) result.get("sources")).getFirst();
        assertThat((Map<String, Object>) source.get("fields_by_pipeline")).containsEntry("host", Map.of(
                "HostName (the stream's pipeline)", 1L, "host.name (the stream's pipeline)", 1L,
                "host.name (traced by its tasks)", 2L));
        // Only the stream no producing pipeline settles is traced, once, among the index's feeding pipelines.
        Mockito.verify(indexingTrace, Mockito.times(1)).trace(Set.of(23L), List.of(oldIndexing, newIndexing));
        Mockito.verifyNoInteractions(eventXml);
    }

    @Test
    void whereNoPipelineIsKnownAnEventsDifferingThingIsReadFromItsXmlAtItsPathElseNotRead() {
        final DocRef oldIndexing = new DocRef("Pipeline", "old-uuid", "Endpoint indexing V1");
        final DocRef newIndexing = new DocRef("Pipeline", "new-uuid", "Endpoint indexing V2");
        Mockito.when(plans.feedingPlans(EVENTS)).thenReturn(new DataSourceDocumentation.FeedingPlans(
                List.of(oldIndexing, newIndexing), Map.of(
                oldIndexing, List.of(FieldPlan.of(FieldPlan.ELASTICSEARCH, "events", "EventTime", List.of(
                        PlannedField.of("HostName", "keyword", "EventSource/Device/HostName")))),
                newIndexing, List.of(FieldPlan.of(FieldPlan.ELASTICSEARCH, "events", "EventTime", List.of(
                        PlannedField.of("host.name", "keyword", "EventSource/Device/HostName")))))));
        Mockito.when(documentAccess.canView(Mockito.any())).thenReturn(true);
        Mockito.when(indexingTrace.trace(Mockito.any(), Mockito.any())).thenReturn(IndexingTrace.Traced.NONE);
        // Its XML says the host; the document's own HostName is a relay's, never matched as a value.
        hosted("09:00", 31, Map.of("HostName", "relay-01", "host.name", "ws-a"));
        xml.put("31:" + eventId, "<Event><EventSource><Device><HostName>ws-a</HostName></Device></EventSource>"
                                 + "<EventDetail><View/></EventDetail></Event>");
        // No XML for this one: not read.
        hosted("09:05", 32, Map.of("HostName", "relay-02"));
        elementInIndex = true;

        final Map<String, Object> result = json(mcp(), arguments(Map.of("sources", List.of("Events"))));

        assertThat((List<String>) result.get("span_hosts")).contains("ws-a").doesNotContain("relay-01",
                "relay-02");
        final Map<String, Object> source = ((List<Map<String, Object>>) result.get("sources")).getFirst();
        assertThat((Map<String, Object>) source.get("fields_by_pipeline")).containsEntry("host", Map.of(
                "EventSource/Device/HostName (the Events XML)", 1L, "not read", 1L));
        // Both events' XML asked for, once, for their fields.
        Mockito.verify(eventXml, Mockito.times(1)).read(Mockito.any(), Mockito.eq(Map.of(
                        31L, List.of((long) eventId - 1), 32L, List.of((long) eventId))), Mockito.anyInt(),
                Mockito.any(), Mockito.any());
        final String text = tool.execute(ToolCalls.call(ToolName.ACTIVITY_TIMELINE.id(), JsonUtil.writeValueAsString(
                arguments(Map.of("sources", List.of("Events"))), false)), chat(UserQuestions.NONE, null)).text();
        assertThat(text).contains("its feeding pipelines' plans differ, so each event's own was read: host by "
                                  + "EventSource/Device/HostName (the Events XML) 1, not read 1");
        // As check_skill reads a skill's runs back.
        final TimelineReadNotes.Seen seen = TimelineReadNotes.seen(List.of(text));
        assertThat(seen.fromXml()).isEqualTo(1);
        assertThat(seen.notRead()).isEqualTo(1);
        assertThat(seen.traced()).isZero();
    }

    @Test
    void aReprocessedEventsOldAndNewDocumentsAreCountedOnceByTheirRawStreamAndRecord() {
        // Raw stream 8 translated twice: Events streams 21 (old) and 22 (reprocessed), the same records 1 and 2.
        for (final long stream : new long[]{21, 22}) {
            events.add(new LinkedHashMap<>(Map.of("EventTime", at("09:00"), "UserId", "pat", "HostName",
                    "ws-" + stream, "SchemaAction", "View", "StreamId", stream, "EventId", 1L)));
            events.add(new LinkedHashMap<>(Map.of("EventTime", at("09:05"), "UserId", "pat", "HostName",
                    "ws-" + stream, "SchemaAction", "View", "StreamId", stream, "EventId", 2L)));
        }
        // Another raw stream's record 1 is another event.
        events.add(new LinkedHashMap<>(Map.of("EventTime", at("09:10"), "UserId", "pat", "HostName", "ws-30",
                "SchemaAction", "View", "StreamId", 30L, "EventId", 1L)));
        Mockito.when(streamProvenance.of(Mockito.any())).thenReturn(new Provenance(Map.of(
                21L, new StreamSource(21L, "ENDPOINT", "Events", null, null, 8L),
                22L, new StreamSource(22L, "ENDPOINT", "Events", null, null, 8L),
                30L, new StreamSource(30L, "ENDPOINT", "Events", null, null, 9L)), 0, Map.of()));
        elementInIndex = true;

        final Map<String, Object> result = json(mcp(), arguments(Map.of("sources", List.of("Events"))));

        assertThat(result).containsEntry("events_read", 3L);
        final Map<String, Object> source = ((List<Map<String, Object>>) result.get("sources")).getFirst();
        assertThat(source).containsEntry("duplicates_left_out", 2L).doesNotContainKey("not_deduplicated");
        // The reprocessed (newest) documents kept.
        assertThat(files.content(FOLDER + ActivityTimelineTool.EVENTS_FILE).orElseThrow()).contains(",22,1,",
                ",22,2,", ",30,1,").doesNotContain(",21,");
    }

    @Test
    void anIndexWithoutStreamIdsIsSaidNotDeduplicated() {
        code("09:00", "pat", "login");
        code("09:00", "pat", "login");
        final ModelSideCalls model = model(new ArrayList<>(), "{\"login\": {\"role\": \"active\", \"kind\": "
                                                              + "\"logon\"}}");

        Mockito.when(agentInstructions.fieldsRuled(Mockito.any(), Mockito.eq(CODES))).thenReturn(Map.of(
                InstructionRules.EVENT_TYPE_FIELD, new FieldRule(List.of("code"), "/")));

        final Map<String, Object> result = json(mcpWith(model), arguments(Map.of("sources", List.of(Map.of(
                "index", "Codes", "user", "user")))));

        final Map<String, Object> source = ((List<Map<String, Object>>) result.get("sources")).getFirst();
        assertThat(source).containsKey("not_deduplicated").doesNotContainKey("duplicates_left_out");
        assertThat(result).containsEntry("events_read", 2L);
    }

    @Test
    void theXmlIsReadOnlyForWhatTheIndexDoesntMapAndOnlyForTheEventsCharacterised() {
        elementInIndex = true;
        week();

        // Not characterising: the index holds every event's type, so nothing is read from the XML.
        json(mcp(), arguments(Map.of()));
        Mockito.verifyNoInteractions(eventXml);

        // Characterising: the content the index doesn't map is read for those events alone, the paths named.
        final Map<String, Object> result = json(mcp(), arguments(Map.of("characterise", true)));
        final ArgumentCaptor<Map<Long, List<Long>>> ids = ArgumentCaptor.forClass(Map.class);
        Mockito.verify(eventXml, Mockito.times(1)).read(Mockito.any(), ids.capture(), Mockito.anyInt(),
                Mockito.any(), Mockito.any());
        final int budget = new AiWorkspaceConfig().getCharacteriseMaxItems();
        assertThat(ids.getValue().values().stream().mapToInt(List::size).sum()).isEqualTo(Math.min(11, budget));
        final Map<String, Object> xmlRead = (Map<String, Object>) result.get("events_xml");
        assertThat((List<Map<String, Object>>) xmlRead.get("paths_read")).singleElement().satisfies(paths -> {
            assertThat(paths).containsEntry("index", "Events")
                    .containsEntry("paths", ActivityTimelineTool.CONTENT_PATHS);
            assertThat((String) paths.get("suggestion")).contains("index plan");
        });
        // No object or title field, but the Events XML gives the events theirs: nothing to say of it.
        assertThat(((List<Map<String, Object>>) result.get("sources")).getFirst()).doesNotContainKey(
                "no_object_or_title");
    }

    private void week() {
        event("08:55", "Authenticate", "Logon", null, Map.of(), null);
        event("09:00", "View", null, null, Map.of("Resource/URL", "https://research.example.org/pricing"),
                "https://research.example.org/pricing");
        event("09:05", "View", null, null, Map.of("Resource/URL", "https://research.example.org/saas"),
                "https://research.example.org/saas");
        event("09:12", "View", null, null, Map.of("Resource/URL", "https://research.example.org/bench"),
                "https://research.example.org/bench");
        event("09:20", "Send", null, null, Map.of("Email/Subject", "Q3 proposal"), "Q3 proposal");
        event("09:40", "Authenticate", "ScreenLock", null, Map.of(), null);
        event("10:00", "Authenticate", "ScreenUnlock", null, Map.of(), null);
        event("10:05", "View", null, null, Map.of("Resource/URL", "https://news.example.com/"),
                "https://news.example.com/");
        event("10:10", "Process", "Execute", null, Map.of("Command", "C:\\Windows\\notepad.exe", "ProcessId",
                "77"), null);
        event("10:20", "View", null, null, Map.of("Resource/URL", "https://news.example.com/x"),
                "https://news.example.com/x");
        event("10:30", "Process", "Terminate", null, Map.of("Command", "C:\\Windows\\notepad.exe", "ProcessId",
                "77"), null);
        // Another user's event, never read.
        final Map<String, Object> other = new LinkedHashMap<>(Map.of("EventTime", at("09:00"), "UserId", "bob",
                "HostName", "ws-10", "StreamId", STREAM, "EventId", 999L));
        events.add(other);
    }

    // A vendor's tunnel, up and down by its id, with names the schema doesn't know.
    private void tunnels() {
        for (int tunnel = 1; tunnel <= 4; tunnel++) {
            final String hour = "1" + tunnel;
            event(hour + ":00", "Network", null, "Tun-Ascend", Map.of("Tunnel/Id", "t" + tunnel), null);
            event(hour + ":20", "Network", null, "Tun-Recede", Map.of("Tunnel/Id", "t" + tunnel), null);
        }
    }

    private void event(final String time,
                       final String element,
                       final String action,
                       final String typeId,
                       final Map<String, String> leaves,
                       final String object) {
        final long id = ++eventId;
        final Map<String, Object> doc = new LinkedHashMap<>();
        doc.put("EventTime", at(time));
        doc.put("UserId", eventUser);
        doc.put("HostName", eventHost);
        if (elementInIndex) {
            doc.put("SchemaAction", element);
            if (action != null) {
                doc.put("event.action", action);
            }
        }
        doc.put("StreamId", STREAM);
        doc.put("EventId", id);
        doc.putAll(docExtras);
        events.add(doc);
        final StringBuilder sb = new StringBuilder("<?xml version=\"1.1\" encoding=\"UTF-8\"?>\n<Events "
                                                   + "xmlns=\"event-logging:3\"><Event><EventTime><TimeCreated>"
                                                   + "2001-01-01T00:00:00.000Z</TimeCreated></EventTime>"
                                                   + "<EventSource><Device><HostName>WS-09.CORP</HostName></Device>"
                                                   + "<User><Id>CORP\\PAT</Id></User></EventSource><EventDetail>");
        if (typeId != null) {
            sb.append("<TypeId>").append(typeId).append("</TypeId>");
        }
        sb.append('<').append(element).append('>');
        if (action != null) {
            sb.append("<Action>").append(action).append("</Action>");
        }
        leaves.forEach((path, value) -> {
            final String[] parts = path.split("/");
            for (final String part : parts) {
                sb.append('<').append(part).append('>');
            }
            sb.append(value.replace("&", "&amp;"));
            for (int i = parts.length - 1; i >= 0; i--) {
                sb.append("</").append(parts[i]).append('>');
            }
        });
        sb.append("</").append(element).append("></EventDetail></Event></Events>");
        xml.put(STREAM + ":" + id, sb.toString());
        if (object != null) {
            assertThat(sb.toString()).contains(object.replace("&", "&amp;"));
        }
    }

    private void code(final String time, final String user, final String value) {
        codes.add(new LinkedHashMap<>(Map.of("@timestamp", at(time), "user", user, "code", value)));
    }

    // A badge event of pat's in the codes index: its code, where (site and zone) and by which door.
    // ES|QL answering a KEEP of the codes index's events from its documents: those of the codes its WHERE names, in
    // time order, with the fields it keeps. Any other query is answered with nothing.
    private List<ElasticEsql.Request> keptRowsAnswered() {
        final List<ElasticEsql.Request> asked = new ArrayList<>();
        Mockito.when(elasticEsql.query(Mockito.any())).thenAnswer(invocation -> {
            final ElasticEsql.Request request = invocation.getArgument(0);
            if (request.pipeline() == null || !request.pipeline().contains(" | KEEP ")) {
                return null;
            }
            asked.add(request);
            final String pipeline = request.pipeline();
            final List<String> kept = java.util.Arrays.stream(pipeline.substring(pipeline.indexOf(" | KEEP ") + 8)
                    .split(", ")).map(name -> name.replace("`", "")).toList();
            final String in = pipeline.substring(pipeline.indexOf(" IN (") + 5, pipeline.indexOf(")", pipeline
                    .indexOf(" IN (")));
            final List<List<Object>> rows = new ArrayList<>();
            codes.stream()
                    .filter(doc -> in.contains("\"" + doc.get("code") + "\""))
                    .sorted(java.util.Comparator.comparingLong(doc -> (Long) doc.get("@timestamp")))
                    .forEach(doc -> {
                        final List<Object> row = new ArrayList<>();
                        kept.forEach(field -> row.add(doc.get(field)));
                        rows.add(row);
                    });
            return ElasticEsql.Result.builder()
                    .query("FROM codes")
                    .indexName("codes")
                    .columns(kept.stream().map(field -> new ElasticEsql.Column(field, "keyword")).toList())
                    .rows(rows)
                    .tookMs(1)
                    .limit(PeriodKeyHints.MAX_ROWS)
                    .version("9.5.3")
                    .build();
        });
        return asked;
    }

    private void badge(final String time, final String code, final String site, final String zone,
                       final String door) {
        codes.add(new LinkedHashMap<>(Map.of("@timestamp", at(time), "user", "pat", "code", code, "Site", site,
                "Zone", zone, "Door", door)));
    }

    private void web(final long time, final String user, final String url) {
        final long id = ++eventId;
        final Map<String, Object> doc = new LinkedHashMap<>(Map.of("EventTime", time, "UserId", user, "HostName",
                "ws-09", "StreamId", STREAM, "EventId", id));
        if (elementInIndex) {
            doc.put("SchemaAction", "View");
        }
        events.add(doc);
        xml.put(STREAM + ":" + id, "<Event><EventDetail><View><Resource><URL>" + url
                                   + "</URL></Resource></View></EventDetail></Event>");
    }

    private Listed skill(final String markdown) {
        final SkillDoc.Skill skill = SkillDoc.parse(markdown).skills().getFirst();
        final Listed listed = new Listed(SKILLS, ExplorerConstants.SYSTEM_DOC_REF, "/", skill, -1);
        Mockito.when(skillCatalogue.readable(Mockito.any())).thenReturn(List.of(listed));
        return listed;
    }

    // The sides read with their user field transformed: each a script over every event in the period.
    private List<ElasticKeyStreams.Side> scripted() {
        return streams.scanned().stream()
                .filter(side -> side.keys().stream().anyMatch(key -> !key.transforms().isEmpty()))
                .toList();
    }

    private Map<String, Object> arguments(final Map<String, Object> more) {
        final Map<String, Object> arguments = new LinkedHashMap<>();
        arguments.put("entity", "pat");
        arguments.put("time_from", "2026-11-10T00:00:00Z");
        arguments.put("time_to", "2026-11-10T18:00:00Z");
        arguments.put("sources", List.of(Map.of("index", "Events", "host", "HostName")));
        arguments.put("user_field", "UserId");
        // The spans view these tests were written for, where they give none (the tool's default is both).
        arguments.put("view", "spans");
        arguments.putAll(more);
        return arguments;
    }

    // An event whose index holds its own type (its TypeId), and its object where given.
    private void typed(final String time, final long stream, final String typeId, final String url) {
        final long id = ++eventId;
        final Map<String, Object> doc = new LinkedHashMap<>(Map.of("EventTime", at(time), "UserId", "pat",
                "HostName", "ws-09", "TypeId", typeId, "StreamId", stream, "EventId", id));
        NullSafe.consume(url, value -> doc.put("url", value));
        events.add(doc);
    }

    // A View event of a stream with the host fields given.
    private void hosted(final String time, final long stream, final Map<String, String> hosts) {
        final long id = ++eventId;
        final Map<String, Object> doc = new LinkedHashMap<>(Map.of("EventTime", at(time), "UserId", "pat",
                "SchemaAction", "View", "StreamId", stream, "EventId", id));
        doc.putAll(hosts);
        events.add(doc);
    }

    // A model answering every side call with the text, each question kept.
    private static ModelSideCalls model(final List<String> asked, final String answer) {
        return new ModelSideCalls() {
            @Override
            public boolean available() {
                return true;
            }

            @Override
            public String via() {
                return "a stub";
            }

            @Override
            public Answer ask(final Question question) {
                asked.add(question.user());
                return new Answer(answer, 1, 1);
            }
        };
    }

    private ToolCallContext mcpWith(final ModelSideCalls sideCalls) {
        return ToolCallContext.builder(new ToolSession(ToolSession.Kind.MCP, "mcp-1",
                        new ToolCaller(ToolCaller.Kind.EXTERNAL_CLIENT, "A client")))
                .workspace(new SessionWorkspace(files.workspace(), CHAT))
                .userQuestions(UserQuestions.NONE)
                .limits(SessionLimits.lookedUp(AiWorkspaceConfig::new))
                .sideCalls(sideCalls)
                .build();
    }

    // An MCP call whose queries may take at most QUERY_TIME_LIMIT.
    private ToolCallContext withQueryTimeLimit() {
        return ToolCallContext.builder(new ToolSession(ToolSession.Kind.MCP, "mcp-1",
                        new ToolCaller(ToolCaller.Kind.EXTERNAL_CLIENT, "A client")))
                .workspace(new SessionWorkspace(files.workspace(), CHAT))
                .userQuestions(UserQuestions.NONE)
                .limits(SessionLimits.lookedUp(() -> new AiWorkspaceConfig(null, null, null, null, null, null,
                        StroomDuration.ofMillis(QUERY_TIME_LIMIT.toMillis()), null, null, null, null, null, null)))
                .build();
    }

    private ToolCallContext mcp() {
        return ToolCallContext.builder(new ToolSession(ToolSession.Kind.MCP, "mcp-1",
                        new ToolCaller(ToolCaller.Kind.EXTERNAL_CLIENT, "A client")))
                .workspace(new SessionWorkspace(files.workspace(), CHAT))
                .userQuestions(UserQuestions.NONE)
                .limits(SessionLimits.lookedUp(AiWorkspaceConfig::new))
                .build();
    }

    // A call of the tool with an id of its own, as each of a chat's calls has.
    private ToolCall nextCall(final Map<String, Object> arguments) {
        return new ToolCall("call-" + ++callIds, ToolName.ACTIVITY_TIMELINE.id(), JsonUtil.writeValueAsString(arguments,
                false));
    }

    // How many forms asked which sources.
    private static long sourceForms(final Questions questions) {
        return questions.forms.stream()
                .filter(form -> ((Map<String, Object>) form.get("properties")).containsKey(TimelineSourceChoice.CHOICE))
                .count();
    }

    private ToolCallContext chat(final UserQuestions questions, final ModelSideCalls sideCalls) {
        return ToolCallContext.builder(ToolSession.chat(CHAT))
                .workspace(new SessionWorkspace(files.workspace(), CHAT))
                .userQuestions(questions)
                .limits(SessionLimits.lookedUp(AiWorkspaceConfig::new))
                .sideCalls(sideCalls)
                .build();
    }

    private Map<String, Object> json(final ToolCallContext context, final Map<String, Object> arguments) {
        final String text = tool.execute(ToolCalls.call(ToolName.ACTIVITY_TIMELINE.id(), JsonUtil.writeValueAsString(
                arguments, false)), context).text();
        assertThat(text).as(text).startsWith("{");
        return (Map<String, Object>) longs(JsonUtil.readValue(text, Map.class));
    }

    // The value with every whole number as a Long, as JSON reads small ones as Integers.
    private static Object longs(final Object value) {
        if (value instanceof final Integer number) {
            return number.longValue();
        } else if (value instanceof final Map<?, ?> map) {
            final Map<Object, Object> copy = new LinkedHashMap<>();
            map.forEach((key, item) -> copy.put(key, longs(item)));
            return copy;
        } else if (value instanceof final List<?> list) {
            return list.stream().map(TestActivityTimelineAnySource::longs).toList();
        }
        return value;
    }

    private static long at(final String time) {
        return Instant.parse("2026-11-10T" + time + ":00Z").toEpochMilli();
    }


    // --------------------------------------------------------------------------------


    // A user answering every form from the same answers, each form's own keys.
    private static final class Questions implements UserQuestions {

        private final Map<String, Object> answers;
        private final List<Map<String, Object>> forms = new ArrayList<>();
        private final List<String> intros = new ArrayList<>();

        private final String declined;

        Questions(final Map<String, Object> answers) {
            this(answers, null);
        }

        // Declining any form holding the given key.
        Questions(final Map<String, Object> answers, final String declined) {
            this.answers = answers;
            this.declined = declined;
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
            intros.add(intro);
            if (declined != null && ((Map<String, Object>) form.get("properties")).containsKey(declined)) {
                return new ElicitResult(ElicitResult.Action.DECLINE, null);
            }
            final Map<String, Object> content = new LinkedHashMap<>();
            ((Map<String, Object>) form.get("properties")).keySet().forEach(key -> {
                if (answers.containsKey(key)) {
                    content.put(key, answers.get(key));
                }
            });
            return new ElicitResult(ElicitResult.Action.ACCEPT, content);
        }
    }


    // --------------------------------------------------------------------------------


    // Key streams whose every page of events takes a while to come.
    private record SlowKeyStreams(ElasticKeyStreams delegate, long pageMs) implements ElasticKeyStreams {

        @Override
        public Target target(final List<DocRef> indexes) {
            return delegate.target(indexes);
        }

        @Override
        public KeyPage keyPage(final KeyRequest request) {
            return delegate.keyPage(request);
        }

        @Override
        public Scan openScan(final ScanRequest request) {
            return delegate.openScan(request);
        }

        @Override
        public ScanPage scanPage(final NextPage request) {
            try {
                Thread.sleep(pageMs);
            } catch (final InterruptedException e) {
                Thread.currentThread().interrupt();
            }
            return delegate.scanPage(request);
        }

        @Override
        public void close(final Scan scan) {
            delegate.close(scan);
        }

        @Override
        public Sample sampleKeys(final SampleRequest request) {
            return delegate.sampleKeys(request);
        }
    }
}
