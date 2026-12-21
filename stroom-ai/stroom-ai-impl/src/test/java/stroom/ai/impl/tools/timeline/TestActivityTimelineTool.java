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

import stroom.ai.api.ElasticEsql;
import stroom.ai.api.ElasticKeyStreams.Transform;
import stroom.ai.impl.AiAuditLog;
import stroom.ai.impl.AiWorkspaceConfig;
import stroom.ai.impl.FakeTabWorkspace;
import stroom.ai.impl.ReleaseInlineMocks;
import stroom.ai.impl.TabSnapshots;
import stroom.ai.impl.tools.FormAnswers;
import stroom.ai.impl.tools.ModelSideCalls;
import stroom.ai.impl.tools.SessionLimits;
import stroom.ai.impl.tools.ToolCallContext;
import stroom.ai.impl.tools.ToolCaller;
import stroom.ai.impl.tools.ToolCalls;
import stroom.ai.impl.tools.ToolName;
import stroom.ai.impl.tools.ToolResult;
import stroom.ai.impl.tools.ToolRunContext;
import stroom.ai.impl.tools.ToolSession;
import stroom.ai.impl.tools.UserQuestions;
import stroom.ai.impl.tools.documents.DocumentAccess;
import stroom.ai.impl.tools.instructions.AgentInstructions;
import stroom.ai.impl.tools.instructions.CharacterisePolicy;
import stroom.ai.impl.tools.query.DataSourceAccess;
import stroom.ai.impl.tools.query.DataSourceDocumentation;
import stroom.ai.impl.tools.query.IndexDataChecks;
import stroom.ai.impl.tools.sequence.InMemoryKeyStreams;
import stroom.ai.impl.tools.skills.SkillCatalogue;
import stroom.ai.impl.tools.skills.SkillCatalogue.Listed;
import stroom.ai.impl.tools.skills.SkillDoc;
import stroom.ai.impl.tools.streams.IndexingTrace;
import stroom.ai.impl.tools.streams.StreamProvenance;
import stroom.ai.impl.tools.time.ToolTimeZone;
import stroom.ai.impl.tools.workspace.GanttChartTool;
import stroom.ai.impl.workspace.SessionWorkspace;
import stroom.ai.impl.workspace.WorkspacePath;
import stroom.ai.shared.AiChartMarkers;
import stroom.ai.shared.MermaidGantt;
import stroom.ai.shared.MermaidGanttParser;
import stroom.docref.DocRef;
import stroom.documentation.shared.DocumentationDoc;
import stroom.explorer.shared.ExplorerConstants;
import stroom.index.shared.LuceneIndexDoc;
import stroom.query.api.datasource.FindFieldCriteria;
import stroom.query.api.datasource.QueryField;
import stroom.query.impl.QueryService;
import stroom.search.elastic.shared.ElasticIndexDoc;
import stroom.task.api.TaskTerminatedException;
import stroom.util.json.JsonUtil;
import stroom.util.shared.ResultPage;

import org.apache.commons.csv.CSVFormat;
import org.apache.commons.csv.CSVParser;
import org.apache.commons.csv.CSVRecord;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.io.TempDir;
import org.mockito.Mockito;

import java.io.IOException;
import java.io.StringReader;
import java.nio.file.Path;
import java.time.Instant;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.BooleanSupplier;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/// `activity_timeline` through the tool over [InMemoryKeyStreams]: one user's events of three sources read as the
/// streaming join reads a side (a terms condition for the user, a transform where a source writes them with a
/// domain), the sessions, attachments and flags in the result and the tables, the sessions table drawn by
/// gantt_chart as it is, characterisation over MCP with no sampling and in a chat with a stubbed model, the
/// analyst's corrections kept for a re-run, and the refusals.
@ExtendWith(ReleaseInlineMocks.class)
@SuppressWarnings("unchecked")
class TestActivityTimelineTool {

    private static final int CHAT = 1;
    private static final DocRef ENDPOINT = new DocRef(ElasticIndexDoc.TYPE, "endpoint-uuid", "Endpoint");
    private static final DocRef WINDOWS = new DocRef(ElasticIndexDoc.TYPE, "windows-uuid", "Windows");
    private static final DocRef PROXY = new DocRef(ElasticIndexDoc.TYPE, "proxy-uuid", "Proxy");
    private static final DocRef LUCENE = new DocRef(LuceneIndexDoc.TYPE, "lucene-uuid", "Lucene events");
    private static final String FOLDER = "/outputs/timelines/jsmith/";

    @TempDir
    Path tempDir;

    private final InMemoryKeyStreams streams = new InMemoryKeyStreams();
    private final DataSourceAccess dataSourceAccess = Mockito.mock(DataSourceAccess.class);
    private final DataSourceDocumentation documentation = Mockito.mock(DataSourceDocumentation.class);
    private final QueryService queryService = Mockito.mock(QueryService.class);
    private final AiAuditLog auditLog = Mockito.mock(AiAuditLog.class);
    private final TimelineEventXml eventXml = Mockito.mock(TimelineEventXml.class);
    private final AgentInstructions agentInstructions = Mockito.mock(AgentInstructions.class);
    private final TabSnapshots tabSnapshots = Mockito.mock(TabSnapshots.class);
    private final SkillCatalogue skillCatalogue = Mockito.mock(SkillCatalogue.class);
    private final DocumentAccess documentAccess = Mockito.mock(DocumentAccess.class);
    private final StreamProvenance streamProvenance = Mockito.mock(StreamProvenance.class);
    private final ElasticEsql elasticEsql = Mockito.mock(ElasticEsql.class);
    private FakeTabWorkspace files;
    private ActivityTimelineTool tool;
    private List<Map<String, Object>> endpoint;
    private List<Map<String, Object>> windows;
    private List<Map<String, Object>> proxy;
    private int eventId;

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
            return List.of(ENDPOINT, WINDOWS, PROXY, LUCENE).stream()
                    .filter(doc -> doc.getUuid().equals(given) || doc.getName().equals(given))
                    .toList();
        });
        final Map<String, String> endpointMapping = Map.ofEntries(Map.entry("EventTime", "date"),
                Map.entry("UserName", "keyword"), Map.entry("Computer", "keyword"), Map.entry("Process", "keyword"),
                Map.entry("WindowTitle", "keyword"), Map.entry("WindowId", "keyword"), Map.entry("Action", "keyword"),
                Map.entry("Target", "keyword"), Map.entry("Text", "keyword"), Map.entry("Subject", "keyword"),
                Map.entry("StreamId", "long"),
                Map.entry("EventId", "long"));
        final Map<String, String> windowsMapping = Map.of("@timestamp", "date", "TargetUserName", "keyword",
                "Computer", "keyword", "EventID", "keyword");
        final Map<String, String> proxyMapping = Map.of("@timestamp", "date", "user", "keyword", "client_host",
                "keyword", "url", "keyword");
        Mockito.when(queryService.findFields(Mockito.any())).thenAnswer(invocation -> {
            final DocRef doc = invocation.<FindFieldCriteria>getArgument(0).getDataSourceRef();
            final Map<String, String> mapping = ENDPOINT.equals(doc)
                    ? endpointMapping
                    : WINDOWS.equals(doc)
                            ? windowsMapping
                            : proxyMapping;
            final List<QueryField> fields = new ArrayList<>();
            mapping.forEach((name, type) -> fields.add("date".equals(type)
                    ? QueryField.createDate(name)
                    : "long".equals(type)
                            ? QueryField.createId(name)
                            : QueryField.createKeyword(name)));
            return new ResultPage<>(fields);
        });
        endpoint = streams.add(ENDPOINT, "EventTime", endpointMapping);
        windows = streams.add(WINDOWS, "@timestamp", windowsMapping);
        proxy = streams.add(PROXY, "@timestamp", proxyMapping);
        tool = new ActivityTimelineTool(files.workspace(), () -> streams, dataSourceAccess, () -> queryService,
                auditLog, eventXml, new TimelineFields(agentInstructions, dataSourceAccess, Optional.empty(),
                    () -> Mockito.mock(DataSourceDocumentation.class)),
                new TimelineSourceChoice(dataSourceAccess, () -> tabSnapshots, IndexDataChecks.allHoldData()),
                () -> skillCatalogue, documentAccess,
                agentInstructions, () -> elasticEsql, () -> documentation, () -> streamProvenance,
                () -> Mockito.mock(IndexingTrace.class));

        windows("08:30", "4800");
        windows("08:58", "4801");
        endpoint("jsmith", "08:59", "open", "WINWORD.EXE", null, "w1", null);
        endpoint("jsmith", "09:00", "focus", "WINWORD.EXE", "Q3 Proposal.docx - Word", null, null);
        endpoint("jsmith", "09:05", "clipboard", "WINWORD.EXE", null, null, null);
        endpoint("bob", "09:10", "focus", "EXCEL.EXE", "Budget.xlsx - Excel", null, null);
        endpoint("jsmith", "09:20", "focus", "chrome.exe", "Pricing - Google Chrome", null, null);
        proxy("09:25", "ws-01", "https://research.example.org/pricing");
        proxy("09:27", null, "https://research.example.org/pricing/saas");
        endpoint("jsmith", "09:40", "focus", "WINWORD.EXE", "Q3 Proposal.docx - Word", null, null);
        endpoint("jsmith", "09:50", "copy", "explorer.exe", null, null, "E:\\Q3 Proposal.docx");
        endpoint("jsmith", "10:00", "close", "WINWORD.EXE", null, "w1", null);
        // Locked at 10:05; the unlock was dropped, so the next focus comes while the host is locked.
        windows("10:05", "4800");
        endpoint("jsmith", "11:00", "focus", "chrome.exe", "News - Google Chrome", null, null);
        windows("11:10", "4800");
    }

    @Test
    void aChartThatFailsItsReadBackForAnyReasonIsDroppedNotTheCall() {
        // Not only a WorkspaceException is caught: any other failure (as GanttCharts.check's IllegalStateException for
        // a bar it couldn't read back) would otherwise take the whole activity_timeline call down.
        final SessionWorkspace failing = Mockito.mock(SessionWorkspace.class, invocation -> {
            throw new IllegalStateException("Line 6: the task ends before it starts");
        });
        final Map<String, Object> args = new LinkedHashMap<>();
        args.put("path", "/outputs/timelines/pat/levels.csv");
        args.put("start", "start");
        args.put("end", "end");
        args.put("label", "label");

        assertThat(ActivityTimelineTool.readyChart(failing, args, ToolTimeZone.UTC,
                new TimelineRun.Period(at("09:00"), at("17:00"), null, null))).isNull();
    }

    @Test
    void withNoViewGivenTheLevelsAreDrawn() {
        // A call giving no view would otherwise draw the spans alone, with no effort form and no level drop-down, and a
        // default of both a second chart of the spans with no levels: the default is levels.
        assertThat(ActivityTimelineTool.view(ToolCalls.call(ToolName.ACTIVITY_TIMELINE.id(), "{}")))
                .isEqualTo(TimelineRun.View.LEVELS);
        assertThat(ActivityTimelineTool.view(ToolCalls.call(ToolName.ACTIVITY_TIMELINE.id(), "{\"view\": \" \"}")))
                .isEqualTo(TimelineRun.View.LEVELS);
        assertThat(ActivityTimelineTool.view(ToolCalls.call(ToolName.ACTIVITY_TIMELINE.id(), "{\"view\": \"spans\"}")))
                .isEqualTo(TimelineRun.View.SPANS);
        assertThat(ActivityTimelineTool.view(ToolCalls.call(ToolName.ACTIVITY_TIMELINE.id(), "{\"view\": \"both\"}")))
                .isEqualTo(TimelineRun.View.BOTH);
        // Lanes only the spans view draws, with no view, draw the spans, as they did before.
        assertThat(ActivityTimelineTool.view(ToolCalls.call(ToolName.ACTIVITY_TIMELINE.id(), "{}"),
                TimelineLanes.parse("account"))).isEqualTo(TimelineRun.View.SPANS);
        assertThat(ActivityTimelineTool.view(ToolCalls.call(ToolName.ACTIVITY_TIMELINE.id(), "{}"),
                TimelineLanes.parse("theme"))).isEqualTo(TimelineRun.View.LEVELS);
        assertThat(ActivityTimelineTool.view(ToolCalls.call(ToolName.ACTIVITY_TIMELINE.id(), "{\"view\": \"levels\"}"),
                TimelineLanes.parse("account"))).isEqualTo(TimelineRun.View.LEVELS);
    }

    // Each form a time is given in gives the same period under the arguments' names (#5848: timeFrom and timeTo
    // renamed to time_from and time_to): a date alone the whole day in time_zone (an end date included), a time with
    // an offset as given, one without it in time_zone, a date expression worked out in time_zone, and by default the
    // week to now.
    @Test
    void eachFormOfTimeGivesTheSamePeriod() {
        final ToolTimeZone sydney = new ToolTimeZone(ZoneId.of("Australia/Sydney"), ToolTimeZone.Source.GIVEN, null);
        final long now = Instant.parse("2026-11-10T12:00:00Z").toEpochMilli();

        assertThat(period("2026-11-09", "2026-11-13", sydney, now))
                .containsExactly("2026-11-08T13:00:00Z", "2026-11-13T13:00:00Z");
        assertThat(period("2026-11-10T00:00:00Z", "2026-11-10T12:00:00.000Z", sydney, now))
                .containsExactly("2026-11-10T00:00:00Z", "2026-11-10T12:00:00Z");
        assertThat(period("2026-11-10T09:00:00", "2026-11-10T17:30:00", sydney, now))
                .containsExactly("2026-11-09T22:00:00Z", "2026-11-10T06:30:00Z");
        assertThat(period("now()-1d", "now()", sydney, now))
                .containsExactly("2026-11-09T12:00:00Z", "2026-11-10T12:00:00Z");
        // 23:00 on the 10th in Sydney: today started at 13:00 UTC on the 9th.
        assertThat(period("day()-1d", "day()", sydney, now))
                .containsExactly("2026-11-08T13:00:00Z", "2026-11-09T13:00:00Z");
        assertThat(period(null, null, sydney, now))
                .containsExactly("2026-11-03T12:00:00Z", "2026-11-10T12:00:00Z");
        assertThat(period(null, "2026-11-10T12:00:00Z", ToolTimeZone.UTC, now))
                .containsExactly("2026-11-03T12:00:00Z", "2026-11-10T12:00:00Z");
    }

    @Test
    void aSessionAcrossTheAutumnChangeOfClocksWhoseEndReadsEarlierThanItsStartIsDrawn() {
        // Sydney's clocks went back at 03:00 +11:00 on 2026-04-05 (16:00 UTC the day before): a session from 02:45
        // +11:00 to 02:30 +10:00 is 45 minutes long, though its end reads earlier on the clock than its start.
        endpoint.clear();
        windows.clear();
        proxy.clear();
        endpointAt("2026-04-04T15:45:00Z", "focus", "WINWORD.EXE", "Q3 Proposal.docx - Word");
        endpointAt("2026-04-04T16:30:00Z", "focus", "chrome.exe", "Pricing - Google Chrome");
        endpointAt("2026-04-04T16:50:00Z", "focus", "WINWORD.EXE", "Q3 Proposal.docx - Word");
        final Map<String, Object> call = arguments(Map.of("time_zone", "Australia/Sydney",
                "time_from", "2026-04-04T15:00:00Z", "time_to", "2026-04-04T18:00:00Z"));

        final ToolResult result = tool.execute(ToolCalls.call(ToolName.ACTIVITY_TIMELINE.id(),
                JsonUtil.writeValueAsString(call, false)), chat(ModelSideCalls.NONE));

        // Its span (30 minutes, to 02:15 +10:00) is drawn, its end reading earlier than its start, and reads back as
        // the bar it is.
        final String chart = onlyChart(result);
        assertThat(chart).contains("""
                    Focus Q3 Proposal.docx - Word (1 event) :2026-04-05 02:45:00, 2026-04-05 02:15:00
                """).contains("%% offset +11:00 +10:00\n");
        final MermaidGantt.Task first = MermaidGanttParser.parse(chart).getSections().getFirst().tasks().getFirst();
        assertThat(first.isMarker()).isFalse();
        assertThat(first.length()).isEqualTo(30 * 60_000L);
    }

    @Test
    void aCallGivingNoViewDrawsOnlyTheLevelsChart() {
        final Map<String, Object> call = characterising(Map.of());
        call.remove("view");

        final ToolResult result = tool.execute(ToolCalls.call(ToolName.ACTIVITY_TIMELINE.id(),
                JsonUtil.writeValueAsString(call, false)), standard(naming(new ArrayList<>(), "Close")));

        assertThat(onlyChart(result)).contains("%% level 1", "%% table " + FOLDER + ActivityTimelineTool.LEVELS_FILE);
        // No spans chart to draw beside it.
        assertThat(result.text()).doesNotContain("draw the other in the chat with gantt_chart");
    }

    @Test
    void aUsersSessionsActionsAndFlagsComeFromEachSourceReadForThatUserAlone() {
        final Map<String, Object> result = json(mcp(), arguments(Map.of()));

        assertThat(result).containsEntry("entity", "jsmith").containsEntry("session_count", 4L)
                .containsEntry("hosts", List.of("ws-01")).containsEntry("unattached_actions", 0L)
                .containsEntry("actions", 4L).containsEntry("events_read", 14L);
        assertThat((List<Object>) result.get("rows")).containsExactly(
                List.of("ws-01", "WINWORD.EXE", 2L, 45.0),
                List.of("ws-01", "chrome.exe", 2L, 30.0));
        final Map<String, Object> quality = (Map<String, Object>) result.get("data_quality");
        assertThat(quality).containsOnlyKeys("idle_start_without_end", "focus_without_open");
        assertThat((Map<String, Object>) quality.get("idle_start_without_end")).containsEntry("count", 1L);
        // Each source was read once (one scan, its roles told in memory: 8 roles of 3 sources were 8 scans), for
        // jsmith alone, with no role's conditions in the scan; Windows's users compared without the domain.
        assertThat(streams.scanned()).hasSize(3).allSatisfy(side -> assertThat(side.filter()).isNull());
        assertThat(streams.scanned()).allSatisfy(side -> assertThat(side.terms())
                .isEqualTo(List.of(List.of("jsmith"))));
        assertThat(streams.scanned().stream().filter(side -> side.index().equals(WINDOWS)))
                .allSatisfy(side -> assertThat(side.keys().getFirst().transforms())
                        .containsExactly(Transform.STRIP_DOMAIN));
        assertThat(streams.open()).isZero();
        Mockito.verify(auditLog, Mockito.times(3)).searched(Mockito.any(), Mockito.any(), Mockito.anyString(),
                Mockito.anyLong(), Mockito.contains("Activity timeline"));

        final List<String> sessions = files.content(FOLDER + ActivityTimelineTool.SESSIONS_FILE).orElseThrow()
                .lines().toList();
        assertThat(sessions.getFirst()).isEqualTo("session,host,process,start,end,active_minutes,titles,actions,"
                                                  + "start_mark,end_mark,ended_by,theme,theme_label");
        assertThat(sessions).hasSize(5);
        assertThat(sessions.get(1)).startsWith("s1,ws-01,WINWORD.EXE,2026-11-10T09:00:00Z,2026-11-10T09:20:00Z,"
                                               + "20.0,Q3 Proposal.docx - Word,clipboard copy: 1");
        final String actions = files.content(FOLDER + ActivityTimelineTool.ACTIONS_FILE).orElseThrow();
        // Each action labelled in the imperative: its kind and what it acted on (its application where nothing else).
        assertThat(actions).contains("2026-11-10T09:05:00Z,ws-01,WINWORD.EXE,clipboard copy,,Clipboard copy "
                                     + "WINWORD.EXE,s1,process,Endpoint")
                .contains("2026-11-10T09:27:00Z,,,web access,https://research.example.org/pricing/saas,Web access "
                          + "https://research.example.org/pricing/saas,s2,time,Proxy")
                .contains("2026-11-10T09:50:00Z,ws-01,explorer.exe,file copy,E:\\Q3 Proposal.docx,File copy E:\\Q3 "
                          + "Proposal.docx,s3,time");
        assertThat(files.content(FOLDER + ActivityTimelineTool.EVENTS_FILE).orElseThrow()).contains(",7,");
        assertThat(files.content(FOLDER + ActivityTimelineTool.WINDOWS_FILE).orElseThrow())
                .contains("ws-01,WINWORD.EXE,w1,2026-11-10T08:59:00Z,2026-11-10T10:00:00Z");
        assertThat(files.content(FOLDER + ActivityTimelineTool.QUALITY_FILE).orElseThrow())
                .contains("idle_start_without_end,1,");
        assertThat((Map<String, Object>) result.get("gantt")).containsEntry("path",
                FOLDER + ActivityTimelineTool.SESSIONS_FILE).containsEntry("lane", "host");
    }

    @Test
    void aSourceSilentOnTheUsersHostWhileItReportsFromOthersIsAFindingAndOneSilentEverywhereAnOutage() {
        // Unlocked at 11:55; the endpoint reports every two minutes to 12:20, then nothing until 14:00 while the
        // proxy shows the user browsing from ws-01.
        windows("11:55", "4801");
        for (int minute = 0; minute <= 20; minute += 2) {
            endpoint("jsmith", String.format("12:%02d", minute), "focus", "chrome.exe", "Page " + minute, null,
                    null);
        }
        for (int minute = 25; minute < 120; minute += 5) {
            proxy(String.format("%02d:%02d", 12 + minute / 60, minute % 60), "ws-01", "https://example.org/" + minute);
        }
        endpoint("jsmith", "14:00", "focus", "WINWORD.EXE", "Q3 Proposal.docx - Word", null, null);
        final List<ElasticEsql.Request> counts = new ArrayList<>();
        Mockito.when(elasticEsql.query(Mockito.argThat(request -> request != null
                                                                && request.pipeline().contains("COUNT_DISTINCT"))))
                .thenAnswer(invocation -> {
                    counts.add(invocation.getArgument(0));
                    return ElasticEsql.Result.builder()
                            .query("FROM x")
                            .indexName("x")
                            .columns(List.of(new ElasticEsql.Column("events", "long"),
                                    new ElasticEsql.Column("hosts", "long")))
                            .rows(List.of(List.of(340L, 3L)))
                            .tookMs(1)
                            .limit(1)
                            .version("9.5.3")
                            .build();
                });

        final Map<String, Object> result = json(mcp(), arguments(Map.of("time_to", "2026-11-10T15:00:00Z")));

        // One count a silence, of the source's own events (its roles' conditions) from other hosts over it: the
        // endpoint's here, and the proxy's (every five minutes from 12:25, so silent from 09:25 to then outside the
        // lock, past ten of its usual gaps).
        assertThat(counts).extracting(ElasticEsql.Request::index).containsExactlyInAnyOrder(ENDPOINT, PROXY);
        assertThat(counts).filteredOn(request -> request.index().equals(ENDPOINT)).singleElement()
                .satisfies(request -> {
                    assertThat(request.pipeline()).contains("TO_LOWER(`Computer`) != \"ws-01\"");
                    assertThat(String.valueOf(request.filter())).contains("Action = focus")
                            .doesNotContain("url");
                    assertThat(request.timeRange().getFrom()).isEqualTo("2026-11-10T12:20:00Z");
                });
        assertThat((List<String>) result.get("silences")).anySatisfy(silence -> assertThat(silence)
                .startsWith("Endpoint on ws-01 from 2026-11-10T12:20 to ")
                .contains("silent on this host only (it reported 340 events from 3 other host(s) then)"));
        assertThat((Map<String, Object>) result.get("files")).containsEntry("findings",
                FOLDER + "timeline-findings.csv");
        final List<String> findings = files.content(FOLDER + "timeline-findings.csv").orElseThrow().lines().toList();
        assertThat(findings.getFirst()).isEqualTo("indicator,person,time,end,source,evidence,why,confidence,skill");
        assertThat(findings).hasSize(3).anySatisfy(row -> assertThat(row)
                .startsWith("targeted_silence,jsmith,2026-11-10T12:20:00Z,").contains(",Endpoint,").contains(",high,"));

        // Silent on every host: an outage, a note in the data quality, no finding.
        Mockito.reset(elasticEsql);
        Mockito.when(elasticEsql.query(Mockito.argThat(request -> request != null
                                                                && request.pipeline().contains("COUNT_DISTINCT"))))
                .thenReturn(ElasticEsql.Result.builder()
                        .query("FROM x")
                        .indexName("x")
                        .rows(List.of(List.of(0L, 0L)))
                        .tookMs(1)
                        .limit(1)
                        .version("9.5.3")
                        .build());
        final Map<String, Object> outage = json(mcp(), arguments(Map.of("time_to", "2026-11-10T15:00:00Z")));

        assertThat((List<String>) outage.get("silences")).hasSize(2).allSatisfy(silence -> assertThat(silence)
                .endsWith(": silent on every host, an outage of the source, not the person"));
        // Its findings table the columns alone, so the earlier run's finding is gone.
        assertThat(files.content(FOLDER + "timeline-findings.csv").orElseThrow().lines()).hasSize(1);
        assertThat(files.content(FOLDER + ActivityTimelineTool.QUALITY_FILE).orElseThrow())
                .contains("source_outage,1,\"a source silent on every host");
    }

    @Test
    void theSessionsTableIsDrawnByGanttChartAsItIs() {
        json(mcp(), arguments(Map.of()));

        final ToolResult chart = new GanttChartTool(files.workspace()).execute(ToolCalls.call(ToolName.GANTT_CHART.id(),
                        JsonUtil.writeValueAsString(Map.of("path", FOLDER + ActivityTimelineTool.SESSIONS_FILE,
                                "start", "start", "end", "end", "label", "process", "lane", "host",
                                "merge_seconds", 0, "min_seconds", 0, "time_zone", "UTC"), false)),
                ToolCalls.inChat(CHAT, files.workspace()));

        final String block = onlyChart(chart);
        final MermaidGantt gantt = MermaidGanttParser.parse(block);
        assertThat(gantt.taskCount()).isEqualTo(4);
        assertThat(block).contains("section ws-01", "WINWORD.EXE :2026-11-10 09:00:00, 2026-11-10 09:20:00",
                "chrome.exe :2026-11-10 11:00:00, 2026-11-10 11:10:00");
    }

    @Test
    void theSpansNameTheEventsInStroomTheyStartAndEndAtAndTheirChartOpensThem() {
        json(mcp(), arguments(Map.of()));

        final String spans = files.content(FOLDER + ActivityTimelineTool.SPANS_FILE).orElseThrow();
        assertThat(spans.lines().findFirst().orElseThrow())
                .endsWith(",start_ref,end_ref,start_detail,end_detail,events_during");
        final ToolResult chart = new GanttChartTool(files.workspace()).execute(ToolCalls.call(ToolName.GANTT_CHART.id(),
                        JsonUtil.writeValueAsString(Map.of("path", FOLDER + ActivityTimelineTool.SPANS_FILE,
                                "start", "start", "end", "end", "label", "label", "lane", "lane",
                                "merge_seconds", 0, "min_seconds", 0, "time_zone", "UTC"), false)),
                ToolCalls.inChat(CHAT, files.workspace()));
        final List<MermaidGantt.Task> tasks = MermaidGanttParser.parse(onlyChart(chart)).getSections().stream()
                .flatMap(section -> section.tasks().stream())
                .toList();

        // The first focus in Word (the endpoint's second event, stream 7) starts its focus session.
        assertThat(tasks).extracting(MermaidGantt.Task::startRef).contains(new MermaidGantt.Ref(7, 2));
        // Only the endpoint's events are in Stroom by StreamId and EventId.
        assertThat(tasks.stream().flatMap(task -> Stream.of(task.startRef(), task.endRef()))
                .filter(Objects::nonNull)
                .map(MermaidGantt.Ref::streamId)
                .distinct()
                .toList()).containsExactly(7L);
        // Each bar's ends name its first and last events' labels, for its tooltip (a chart of spans.csv would otherwise
        // have none).
        assertThat(tasks).filteredOn(task -> !task.isMarker()).isNotEmpty().allSatisfy(task -> {
            assertThat(task.about()).isNotNull();
            assertThat(task.about().startDetail()).isNotBlank();
            assertThat(task.about().endDetail()).isNotBlank();
        });
    }

    @Test
    void aChatsResultSaysWhatWasFoundAndHowToDrawIt() {
        // The index documents a host field: the lanes are titled by its description.
        Mockito.when(documentation.find(Mockito.any(), Mockito.any(), Mockito.any())).thenReturn(List.of(
                new DataSourceDocumentation.Documented(null, null, "its Documentation tab",
                        "| Field | Description |\n| --- | --- |\n| `client_host` | Device host name |\n")));

        final ToolResult result = tool.execute(ToolCalls.call(ToolName.ACTIVITY_TIMELINE.id(),
                JsonUtil.writeValueAsString(
                arguments(Map.of("time_zone", "UTC", "lanes", "host")), false)), ToolCalls.inChat(CHAT,
                files.workspace()));
        final String text = result.text();
        final String block = onlyChart(result);

        // Spans of every kind and their hosts, focus sessions a part of them.
        assertThat(text).startsWith("Activity timeline of jsmith, 2026-11-10 00:00 to 2026-11-10 12:00: 4 span(s) "
                                    + "on 1 host(s) (4 focus session(s), 0 pair span(s), 0 activity period(s)), "
                                    + "4 action(s) (0 in no session or span), from 14 event(s): Endpoint 8, "
                                    + "Windows 4, Proxy 2.")
                .contains("| ws-01 | WINWORD.EXE | 2 | 45.0 |")
                .contains("- idle_start_without_end: 1 idle starts")
                // The view's chart comes ready for the reply, as gantt_chart gives it: a marker for the reply, the
                // chart kept with the result, not a block for the model to retype.
                .contains("View 'spans': the chart of " + FOLDER + "spans.csv is drawn ready for your reply, its "
                          + "marker at the end of this result. On a dashboard instead")
                .doesNotContain("draw it in the chat with gantt_chart")
                .contains(ActivityTimelineTool.CAVEAT)
                .contains("The chart of " + FOLDER + "spans.csv:\nPut " + AiChartMarkers.marker(
                        result.charts().keySet().iterator().next()) + GanttChartTool.PLACE_MARKER)
                .doesNotContain("```", "Q3 Proposal.docx -… :2026-11-10")
                .endsWith(GanttChartTool.CHAT_DRAWS);
        assertThat(block).startsWith("""
                        gantt
                            title jsmith spans by host (2026-11-10 00:00 – 2026-11-10 12:00 (UTC))
                        """)
                // A span labelled by its events (its commonest actions and thing) and their count, cut from the
                // middle by the chart, its count kept whole.
                .contains("    Clipboard copy…al.docx - Word (2 events) :2026-11-10 09:00:00, "
                          + "2026-11-10 09:20:00\n");
        // The chart's title names what its lanes are in a word, not by the host field's description (cut short, with
        // the zone given twice).
        assertThat(block).doesNotContain("spans by Computer");
        assertThat(MermaidGanttParser.parse(block).taskCount()).isEqualTo(4);
        assertThat(files.content(FOLDER + TimelineSnapshot.FILE).orElseThrow())
                .contains("Computer / Device host name (client_host)", "Day (UTC)");
    }

    @Test
    void focusEventsWithNoApplicationAreSaidOnceForTheirSourceWithHowToAddIt() {
        // Window focus events whose application nothing placed; the Windows and Proxy sources have none.
        endpoint.clear();
        endpoint("jsmith", "09:00", "focus", null, "Q3 Proposal.docx - Word", null, null);
        endpoint("jsmith", "09:20", "focus", null, "Pricing - Google Chrome", null, null);
        endpoint("jsmith", "09:40", "focus", null, "Q3 Proposal.docx - Word", null, null);
        endpoint("jsmith", "09:45", "clipboard", null, null, null, null);

        final Map<String, Object> result = json(mcp(), arguments(Map.of()));

        final List<Map<String, Object>> sources = (List<Map<String, Object>>) result.get("sources");
        assertThat(sources.getFirst()).containsEntry("name", "Endpoint");
        assertThat((String) sources.getFirst().get("no_application"))
                .startsWith("3 of its 3 window focus, open or close event(s) have no application (its application "
                            + "field Process empty), so its focus sessions are keyed on window titles meanwhile")
                .contains("place the application in the source's catalogue, or map it to a field in the index "
                          + "plan, and name that field as the application (`- application: <field>` under "
                          + "`## Fields`)");
        assertThat(sources.subList(1, 3)).allSatisfy(source -> assertThat(source).doesNotContainKey(
                "no_application"));

        final String text = text(chat(ModelSideCalls.NONE), arguments(Map.of("time_zone", "UTC")));
        assertThat(text).contains("\n- Endpoint: 3 of its 3 window focus, open or close event(s) have no "
                                  + "application (its application field Process empty), so its focus sessions are "
                                  + "keyed on window titles meanwhile");
        assertThat(text.split("have no application", -1)).hasSize(2);
    }

    @Test
    void focusEventsWithTheirApplicationOrASourceWithNoneSayNothingOfIt() {
        final Map<String, Object> result = json(mcp(), arguments(Map.of()));

        assertThat((List<Map<String, Object>>) result.get("sources")).hasSize(3).allSatisfy(source ->
                assertThat(source).doesNotContainKey("no_application"));
        assertThat(text(chat(ModelSideCalls.NONE), arguments(Map.of("time_zone", "UTC"))))
                .doesNotContain("have no application");
    }

    @Test
    void overMcpNoChartIsDrawnAndBothViewsDrawTheLevelsReadyAndSayHowToDrawTheSpans() {
        final Map<String, Object> result = json(mcp(), arguments(Map.of()));
        assertThat(JsonUtil.writeValueAsString(result, false)).doesNotContain("```mermaid", AiChartMarkers.PREFIX);
        assertThat(tool.execute(ToolCalls.call(ToolName.ACTIVITY_TIMELINE.id(), JsonUtil.writeValueAsString(
                arguments(Map.of()), false)), mcp()).charts()).isEmpty();

        final ToolResult chat = tool.execute(ToolCalls.call(ToolName.ACTIVITY_TIMELINE.id(),
                JsonUtil.writeValueAsString(
                arguments(Map.of("time_zone", "UTC", "view", "both", "lanes", "host")), false)),
                ToolCalls.inChat(CHAT,
                files.workspace()));
        final String text = chat.text();

        assertThat(text).contains("the chart of " + FOLDER + "levels.csv is drawn ready for your reply, its "
                                  + "marker at the end of this result; draw the other in the chat with gantt_chart: "
                                  + "path " + FOLDER + "spans.csv, start start, end end, label label, lane lane, "
                                  + "start_event start_event, end_event end_event, title")
                .contains("The chart of " + FOLDER + "levels.csv:\n");
        assertThat(onlyChart(chat)).startsWith("gantt\n");
        assertThat(text).containsOnlyOnce(AiChartMarkers.PREFIX).doesNotContain("```mermaid");
    }

    @Test
    void aUserSeenOnlyInProxyEventsGetsActivityPeriodsNotNothing() {
        // A user seen only in web proxy logs would get 0 sessions if sessions began only at a focus event, every action
        // in no session, and nothing to chart: their actions close in time make activity periods.
        proxyOf("pat", "09:00", "ws-09", "https://research.example.org/pricing");
        proxyOf("pat", "09:05", "ws-09", "https://research.example.org/pricing/saas");
        proxyOf("pat", "09:12", "ws-09", "https://research.example.org/benchmarks");
        proxyOf("pat", "09:20", "ws-09", "https://news.example.com/local");
        proxyOf("pat", "11:00", "ws-09", "https://research.example.org/pricing");
        final Map<String, Object> arguments = arguments(Map.of());
        arguments.put("entity", "pat");
        arguments.put("sources", List.of(Map.of("index", "Proxy", "user", "user", "host", "client_host", "object",
                "url", "roles", Map.of("actions", List.of(Map.of("kind", "web access", "where", List.of(Map.of(
                        "field", "url", "condition", "IS_NOT_NULL"))))))));

        final Map<String, Object> result = json(mcp(), arguments);

        assertThat(result).containsEntry("session_count", 0L).containsEntry("actions", 5L);
        assertThat((Map<String, Object>) result.get("spans")).containsEntry("activity", 3L);
        final String spans = files.content("/outputs/timelines/pat/spans.csv").orElseThrow();
        // Each labelled by its events: their action, their commonest thing and their count.
        assertThat(spans).contains("2026-11-10T09:00:00Z,2026-11-10T09:20:00Z,Web access "
                                   + "https://research.example.org/pricing (3 events),web access ×3,ws-09,activity")
                .contains("2026-11-10T09:20:00Z,2026-11-10T09:20:00Z,Web access https://news.example.com/local (1 "
                          + "event),web access ×1,ws-09,activity")
                .contains("2026-11-10T11:00:00Z,2026-11-10T11:00:00Z,Web access https://research.example.org/pricing "
                          + "(1 event),web access ×1,ws-09,activity");
    }

    @Test
    void anotherIdleCapEndsTheSessionsSooner() {
        endpoint("jsmith", "11:01", "focus", "notepad.exe", "notes.txt - Notepad", null, null);
        // Nothing after the focus at 11:01 but the lock at 11:10: a 5-minute cap ends notepad at 11:06.
        final Map<String, Object> result = json(mcp(), arguments(Map.of("idle_cap", "5m")));

        assertThat(result).containsEntry("idle_cap_minutes", 5L);
        assertThat(files.content(FOLDER + ActivityTimelineTool.SESSIONS_FILE).orElseThrow())
                .contains("notepad.exe,2026-11-10T11:01:00Z,2026-11-10T11:06:00Z");
    }

    @Test
    void characterisedOverMcpWithNoSamplingOnlyTheStrongLinksAreMadeSayingSo() {
        final Map<String, Object> result = json(mcp(), arguments(Map.of("characterise", true)));

        final Map<String, Object> characterisation = (Map<String, Object>) result.get("characterisation");
        assertThat(characterisation).containsEntry("model_calls", 0L);
        final List<Map<String, Object>> activities = (List<Map<String, Object>>) characterisation.get("themes");
        assertThat(activities).isNotEmpty();
        assertThat(activities.getFirst()).containsEntry("label_is", "inferred")
                .containsEntry("found_by", "the sessions' graph (Leiden clusters)");
        assertThat((List<String>) characterisation.get("notes")).anyMatch(note -> note.startsWith(
                "Strong links only") && note.contains("no model"));
        assertThat(files.content(FOLDER + ActivityTimelineTool.THEMES_FILE)).isPresent();
    }

    @Test
    void characterisedInAChatTheModelIsCalledOutsideTheConversationAndCorrectionsAreKeptForAReRun() {
        endpoint("jsmith", "11:05", "message", "Teams.exe", null, null, null);
        endpoint.getLast().put("Text", "lunch at one?");
        final AtomicInteger calls = new AtomicInteger();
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
                calls.incrementAndGet();
                // The naming call names the themes code grouped too.
                if (question.system().startsWith(ActivityCharacterisation.NAMING)) {
                    return new Answer(everyOneNamed(question, "Q3 proposal"), 1, 1);
                }
                if (question.user().startsWith("Questions:\n")) {
                    return new Answer(everyTaskAnswered(question), 1, 1);
                }
                final String items = question.user().substring(question.user().indexOf("Items:\n") + 7);
                final List<Map<String, Object>> answers = new ArrayList<>();
                for (final Object item : JsonUtil.readValue(items, List.class)) {
                    answers.add(Map.of("item", ((Map<?, ?>) item).get("item"), "activity", "not_work",
                            "confidence", "high", "reason", "personal"));
                }
                return new Answer(JsonUtil.writeValueAsString(answers, false), 1, 1);
            }
        };
        final Map<String, Object> withText = new LinkedHashMap<>(arguments(Map.of("characterise", true,
                "corrections", List.of(Map.of("rename", "a1", "label", "The Q3 proposal")))));
        ((List<Map<String, Object>>) withText.get("sources")).set(0, endpointSource(true));

        // The user agrees first (always asked before any item goes to the model).
        final FormAnswers agreeing = FormAnswers.answering(Map.of(ActivityTimelineTool.BEYOND_FORM,
                ActivityTimelineTool.LEVEL_STANDARD));
        final String first = tool.execute(ToolCalls.call(ToolName.ACTIVITY_TIMELINE.id(), JsonUtil.writeValueAsString(
                withText, false)), chat(model, agreeing)).text();
        assertThat(agreeing.asked()).singleElement().asString()
                .isEqualTo("Characterising asks the model, outside this conversation, about 2 loose item(s) (2 "
                           + "distinct text(s)) and 1 task question(s), and names the themes. Quick: code alone, "
                           + "no model calls. Standard (recommended): about 3 model call(s), about 1 min. Thorough: "
                           + "about 3 model call(s), about 1 min. How much effort? All 4 span(s) are on one host "
                           + "(ws-01), so the spans view would be one lane. How should its lanes be laid out?");

        assertThat(first).contains("\"The Q3 proposal\"").contains("sent to the model in 1 call(s) outside this "
                                                                    + "conversation: 2 classified;");
        assertThat(first).doesNotContain("lunch at one?");
        assertThat(calls.get()).isGreaterThanOrEqualTo(1);
        assertThat(files.content(FOLDER + ActivityTimelineTool.CORRECTIONS_FILE).orElseThrow())
                .contains("The Q3 proposal");
        assertThat(files.content(FOLDER + ActivityTimelineTool.THEME_ITEMS_FILE).orElseThrow()).contains("not_work");

        // A re-run with no corrections keeps them, and asks the model nothing new.
        calls.set(0);
        withText.remove("corrections");
        final String second = tool.execute(ToolCalls.call(ToolName.ACTIVITY_TIMELINE.id(), JsonUtil.writeValueAsString(
                withText, false)), chat(model, agreeing)).text();
        assertThat(second).contains("\"The Q3 proposal\"");
        assertThat(calls.get()).isZero();

        // Quick: nothing goes to the model. With no form to ask in, the effort the call names, else Quick (the model
        // isn't spent unasked). A message sent instead ends the call.
        new SessionWorkspace(files.workspace(), CHAT).write(WorkspacePath.parse(FOLDER
                                                                + ActivityTimelineTool.CACHE_FILE), "{}", null);
        calls.set(0);
        final String declined = tool.execute(ToolCalls.call(ToolName.ACTIVITY_TIMELINE.id(),
                JsonUtil.writeValueAsString(
                withText, false)), chat(model, FormAnswers.answering(Map.of(ActivityTimelineTool.BEYOND_FORM,
                ActivityTimelineTool.LEVEL_QUICK)))).text();
        assertThat(declined).contains("Quick effort ran, as the user chose: code alone, no model calls; 2 loose "
                                      + "item(s) (2 distinct text(s)) and 0 task question(s) were left to code.");
        assertThat(calls.get()).isZero();
        assertThat(tool.execute(ToolCalls.call(ToolName.ACTIVITY_TIMELINE.id(), JsonUtil.writeValueAsString(withText,
                false)), chat(model)).text()).contains("Quick effort ran: code alone, no model calls")
                .contains("call again with effort=standard (within the budget) or effort=thorough");
        assertThat(calls.get()).isZero();
        final Map<String, Object> standard = new LinkedHashMap<>(withText);
        standard.put(ActivityTimelineTool.EFFORT_ARG, "standard");
        assertThat(tool.execute(ToolCalls.call(ToolName.ACTIVITY_TIMELINE.id(), JsonUtil.writeValueAsString(standard,
                false)), chat(model)).text()).contains("Standard effort ran within the budget of 100 model call(s)")
                .contains("nothing was left to code");
        assertThat(calls.get()).isPositive();
        new SessionWorkspace(files.workspace(), CHAT).write(WorkspacePath.parse(FOLDER
                                                                + ActivityTimelineTool.CACHE_FILE), "{}", null);
        calls.set(0);
        assertThat(tool.execute(ToolCalls.call(ToolName.ACTIVITY_TIMELINE.id(), JsonUtil.writeValueAsString(withText,
                false)), chat(model, FormAnswers.sendingInstead("Only the last week, please"))).text())
                .contains("The user sent a message instead of answering 'Model effort': \"Only "
                          + "the last week, please\". Nothing was done.");
        assertThat(calls.get()).isZero();
    }

    @Test
    void characterisingSaysWhatItIsDoingAndEachModelCallAsItEnds() {
        // "Characterising 3301 session(s)" must not stay on screen through about 189 model calls.
        endpoint("jsmith", "11:05", "message", "Teams.exe", null, null, null);
        endpoint.getLast().put("Text", "lunch at one?");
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
                if (question.system().startsWith(ActivityCharacterisation.NAMING)) {
                    return new Answer(everyOneNamed(question, "Q3 proposal"), 1, 1);
                }
                if (!question.user().contains("Items:\n")) {
                    return new Answer(everyTaskAnswered(question), 1, 1);
                }
                final String items = question.user().substring(question.user().indexOf("Items:\n") + 7);
                final List<Map<String, Object>> answers = new ArrayList<>();
                for (final Object item : JsonUtil.readValue(items, List.class)) {
                    answers.add(Map.of("item", ((Map<?, ?>) item).get("item"), "activity", "not_work",
                            "confidence", "high", "reason", "personal"));
                }
                return new Answer(JsonUtil.writeValueAsString(answers, false), 1, 1);
            }
        };
        final Map<String, Object> withText = new LinkedHashMap<>(arguments(Map.of("characterise", true)));
        ((List<Map<String, Object>>) withText.get("sources")).set(0, endpointSource(true));
        final List<String> said = new ArrayList<>();
        final ToolCallContext context = ToolCallContext.builder(ToolSession.chat(CHAT))
                .workspace(new SessionWorkspace(files.workspace(), CHAT))
                .userQuestions(FormAnswers.answering(Map.of(ActivityTimelineTool.BEYOND_FORM,
                        ActivityTimelineTool.LEVEL_STANDARD)))
                .limits(SessionLimits.lookedUp(AiWorkspaceConfig::new))
                .sideCalls(model)
                .progress(said::add)
                .build();

        tool.execute(ToolCalls.call(ToolName.ACTIVITY_TIMELINE.id(), JsonUtil.writeValueAsString(withText, false)),
                context);

        final int characterising = said.indexOf("Characterising 4 session(s)");
        assertThat(characterising).as(String.join("\n", said)).isNotNegative();
        assertThat(said.subList(characterising, said.size())).as(String.join("\n", said))
                .containsSubsequence("Characterising: linking 4 session(s) by their words",
                        "Characterising: classifying 2 loose item(s) (2 distinct text(s)) in 1 model call(s)",
                        "Characterising: 1 of 1 model call(s) done",
                        "Writing the timeline's tables");
        assertThat(said).anyMatch(line -> line.startsWith("Grouping ") && line.endsWith(" into tasks"));
        assertThat(said).anyMatch(line -> line.startsWith("Grouping into tasks: 1 question(s) for the model"));

        // The activities' answers as an older Stroom cached them (themes-cache.json) are read where this Stroom's
        // cache is absent, so they aren't asked again; and written back by the new name.
        final SessionWorkspace workspace = new SessionWorkspace(files.workspace(), CHAT);
        final WorkspacePath merged = WorkspacePath.parse(FOLDER + ActivityTimelineTool.MERGED_CACHE_FILE);
        final String cached = files.content(merged.toString()).orElseThrow();
        workspace.delete(merged);
        workspace.write(WorkspacePath.parse(FOLDER + ActivityTimelineTool.OLD_MERGED_CACHE_FILE), cached, null);
        said.clear();

        tool.execute(ToolCalls.call(ToolName.ACTIVITY_TIMELINE.id(), JsonUtil.writeValueAsString(withText, false)),
                context);

        assertThat(said).as(String.join("\n", said))
                .noneMatch(line -> line.startsWith("Grouping into tasks: ") && line.contains("for the model"));
    }

    @Test
    void anAgentsDocsCharacteriseLinesShapeWhatTheModelSeesButNeverTheTables() {
        endpoint("jsmith", "11:05", "message", "Teams.exe", null, null, null);
        endpoint.getLast().put("Text", "LUNCH at one? key Ab12Cd34Ef56Gh78");
        proxy("09:30", "ws-01", "https://research.example.org/pricing?token=s3cr3tvalue&user=jsmith");
        Mockito.when(agentInstructions.characteriseRuled(Mockito.any(), Mockito.eq(ENDPOINT))).thenReturn(
                CharacterisePolicy.parse("- ignore: WindowTitle\n- transform Text: mask tokens 8; lowercase\n",
                        "the AGENTS doc in /Endpoint"));
        Mockito.when(agentInstructions.characteriseRuled(Mockito.any(), Mockito.eq(PROXY))).thenReturn(
                CharacterisePolicy.parse("- transform url: query names only\n", "the AGENTS doc in /Proxy"));
        final List<ModelSideCalls.Question> asked = new ArrayList<>();

        final String text = characterised(Map.of(), asked);

        assertThat(asked).isNotEmpty();
        assertThat(asked).anySatisfy(question -> assertThat(question.user()).contains("lunch at one? key <token>"));
        assertThat(asked).allSatisfy(question -> assertThat(question.user()).doesNotContain("Ab12Cd34Ef56Gh78",
                "s3cr3tvalue", "Q3 Proposal.docx - Word", "Pricing - Google Chrome"));
        assertThat(text).contains("- Characterising shaped by the AGENTS doc in /Endpoint: ignore WindowTitle; "
                                  + "transform Text: mask tokens 8; lowercase (Endpoint).",
                "- Characterising shaped by the AGENTS doc in /Proxy: transform url: query names only (Proxy).");
        // The tables and evidence are the events as read.
        assertThat(files.content(FOLDER + ActivityTimelineTool.ACTIONS_FILE).orElseThrow())
                .contains("https://research.example.org/pricing?token=s3cr3tvalue&user=jsmith");
        assertThat(files.content(FOLDER + ActivityTimelineTool.SESSIONS_FILE).orElseThrow())
                .contains("Q3 Proposal.docx - Word");
    }

    @Test
    void withNoCharacteriseLinesTheModelSeesTheValuesAsRead() {
        endpoint("jsmith", "11:05", "message", "Teams.exe", null, null, null);
        endpoint.getLast().put("Text", "LUNCH at one? key Ab12Cd34Ef56Gh78");
        final List<ModelSideCalls.Question> asked = new ArrayList<>();

        final String text = characterised(Map.of(), asked);

        assertThat(asked).anySatisfy(question -> assertThat(question.user())
                .contains("LUNCH at one? key Ab12Cd34Ef56Gh78"));
        assertThat(text).doesNotContain("Characterising shaped by");
    }

    @Test
    void aSkillsCharacteriseLinesOverrideTheAgentsDocsAKindOfLineAtATime() {
        endpoint("jsmith", "11:05", "message", "Teams.exe", null, null, null);
        endpoint.getLast().put("Text", "LUNCH at one? key Ab12Cd34Ef56Gh78");
        Mockito.when(agentInstructions.characteriseRuled(Mockito.any(), Mockito.eq(ENDPOINT))).thenReturn(
                CharacterisePolicy.parse("- ignore: WindowTitle\n- transform Text: mask tokens 8; lowercase\n",
                        "the AGENTS doc in /Endpoint"));
        final SkillDoc.Skill skill = SkillDoc.parse("""
                # User activity timeline

                Builds a timeline.

                ## Steps

                1. Build it.

                ## Characterise

                - transform Text: cut middle 12
                """).skills().getFirst();
        Mockito.when(skillCatalogue.readable(Mockito.any())).thenReturn(List.of(new Listed(new DocRef(
                DocumentationDoc.TYPE, "skills-uuid", "SKILLS"), ExplorerConstants.SYSTEM_DOC_REF, "/", skill, -1)));
        final List<ModelSideCalls.Question> asked = new ArrayList<>();

        final String text = characterised(Map.of("skill", "User activity timeline"), asked);

        // The skill's transform of Text over the doc's; the doc's ignore kept, the skill having none.
        assertThat(asked).anySatisfy(question -> assertThat(question.user()).contains("LUNCH …6Gh78"));
        assertThat(asked).allSatisfy(question -> assertThat(question.user()).doesNotContain("<token>",
                "Q3 Proposal.docx - Word"));
        assertThat(text).contains("- Characterising shaped by the skill 'User activity timeline' and the AGENTS doc "
                                  + "in /Endpoint: ignore WindowTitle; transform Text: cut middle 12 (Endpoint).");
    }

    @Test
    void aByEventTypeLinesFieldIsReadWithTheEventsAndGivesItsTypeTheRole() {
        endpoint("jsmith", "11:05", "message", "Teams.exe", null, null, null);
        endpoint.getLast().put("Subject", "Quarterly budget review");
        Mockito.when(agentInstructions.characteriseRuled(Mockito.any(), Mockito.eq(ENDPOINT))).thenReturn(
                CharacterisePolicy.parse("- by event type message: text Subject\n", "the AGENTS doc in /Endpoint"));
        final List<ModelSideCalls.Question> asked = new ArrayList<>();

        characterised(Map.of(), asked);

        assertThat(asked).anySatisfy(question -> assertThat(question.user()).contains(
                "\"text\":\"Quarterly budget review\""));
    }

    /// Every theme would otherwise be coloured View "By action", though the model named them "Edit PaymentService java
    /// code" and the like, as reads and window focus outnumber writes in every theme. The model picks a named theme's
    /// action, and a task's, from its events' actions (most first, with counts), and every piece or part of it takes
    /// that action; a pick not offered falls back to the commonest.
    @Test
    void aNamedThemesEveryPieceTakesTheActionTheModelPickedFromItsEventsActions() throws IOException {
        // Many reads (clipboard copies) and a few writes (file copies) in the proposal's sessions, on two days, so
        // its theme is drawn in a piece a day.
        for (int minute = 1; minute <= 3; minute++) {
            endpoint("jsmith", "09:0" + minute, "clipboard", "WINWORD.EXE", null, null, null);
            endpoint("jsmith", "09:4" + minute, "clipboard", "WINWORD.EXE", null, null, null);
        }
        nextDay("08:00", "focus", "Q3 Proposal.docx - Word", null);
        for (int minute = 1; minute <= 3; minute++) {
            nextDay("08:0" + minute, "clipboard", null, null);
        }
        nextDay("08:05", "copy", null, "E:\\Q3 Proposal.docx");
        windows("09:00", "4800");
        windows.getLast().put("@timestamp", Instant.parse("2026-11-11T08:20:00Z").toEpochMilli());
        final List<ModelSideCalls.Question> asked = new ArrayList<>();
        final Map<String, Object> call = characterising(Map.of("view", "levels", "time_to",
                "2026-11-11T12:00:00Z"));

        // Picked ignoring case, as offered spelt.
        final ToolResult result = tool.execute(ToolCalls.call(ToolName.ACTIVITY_TIMELINE.id(),
                JsonUtil.writeValueAsString(call, false)), standard(naming(asked, "file COPY")));

        // Each named entry is offered its events' actions, the most first, with how many events did each.
        final ModelSideCalls.Question naming = asked.stream()
                .filter(question -> question.system().startsWith(ActivityCharacterisation.NAMING))
                .findFirst()
                .orElseThrow();
        assertThat(naming.system()).contains("[\"<activity id>\", \"<name>\", \"<reason>\", \"<action>\"]");
        assertThat(naming.user()).contains("\"id\":\"a1\"").contains(
                "\"actions\":{\"Clipboard copy\":10,\"File copy\":2,\"Web access\":1,\"Close\":1}")
                .contains("\"id\":\"theme m1\"");
        final List<CSVRecord> levels = csv(FOLDER + ActivityTimelineTool.LEVELS_FILE);
        final List<CSVRecord> pieces = levels.stream()
                .filter(row -> row.get("level").equals("1") && row.get("theme").equals("a1"))
                .toList();
        // Every piece of the theme (a piece a day) and of its task the action picked, though the clipboard copies
        // outnumber the file copies in each.
        assertThat(pieces).extracting(row -> row.get("id")).containsExactly("a1", "a1_2");
        assertThat(pieces).extracting(row -> row.get(TimelineTables.ACTION)).containsOnly("File copy");
        assertThat(levels).filteredOn(row -> row.get("level").equals("2") && row.get("theme").equals("a1"))
                .isNotEmpty()
                .extracting(row -> row.get(TimelineTables.ACTION))
                .containsOnly("File copy");
        // The activities, labelled in code, keep their events' commonest.
        assertThat(levels).filteredOn(row -> row.get("level").equals("3") && row.get("theme").equals("a1"))
                .extracting(row -> row.get("id"), row -> row.get(TimelineTables.ACTION))
                .contains(org.assertj.core.groups.Tuple.tuple("s1", "Clipboard copy"),
                        org.assertj.core.groups.Tuple.tuple("s2", "Web access"));
        // The chart's bars say it for its "By action" colours.
        assertThat(MermaidGanttParser.parse(onlyChart(result)).getSections())
                .flatExtracting(MermaidGantt.Section::tasks)
                .filteredOn(task -> "Edit the Q3 proposal".equals(task.name()))
                .hasSizeGreaterThanOrEqualTo(3)
                .extracting(MermaidGantt.Task::action)
                .containsOnly("File copy");

        // A pick not among those offered keeps the commonest (the cached names cleared, so asked again).
        new SessionWorkspace(files.workspace(), CHAT).write(WorkspacePath.parse(FOLDER
                                                                + ActivityTimelineTool.CACHE_FILE), "{}", null);
        tool.execute(ToolCalls.call(ToolName.ACTIVITY_TIMELINE.id(), JsonUtil.writeValueAsString(call, false)),
                standard(naming(new ArrayList<>(), "Delete")));
        assertThat(csv(FOLDER + ActivityTimelineTool.LEVELS_FILE)).filteredOn(row -> List.of("1", "2")
                        .contains(row.get("level")) && row.get("theme").equals("a1"))
                .extracting(row -> row.get(TimelineTables.ACTION))
                .containsOnly("Clipboard copy");
    }

    /// "by host" gives more than the spans chart with no levels (no Detail, Colours or pinned tooltips). The levels
    /// chart has a lane a host, continuous in time, each theme a piece a host its members were on, holding only that
    /// host's, its tasks and activities under it in that host's lane.
    @Test
    void theLevelsByHostHaveALaneAHostEachThemeAPieceAHost() throws IOException {
        // The proposal worked on at a second desk too.
        endpoint("jsmith", "10:30", "focus", "WINWORD.EXE", "Q3 Proposal.docx - Word", null, null);
        endpoint.getLast().put("Computer", "ws-02");
        endpoint("jsmith", "10:32", "clipboard", "WINWORD.EXE", null, null, null);
        endpoint.getLast().put("Computer", "ws-02");
        endpoint("jsmith", "10:35", "copy", "explorer.exe", null, null, "E:\\Q3 Proposal.docx");
        endpoint.getLast().put("Computer", "ws-02");
        endpoint("jsmith", "10:50", "focus", "chrome.exe", "News - Google Chrome", null, null);
        endpoint.getLast().put("Computer", "ws-02");

        final ToolResult result = tool.execute(ToolCalls.call(ToolName.ACTIVITY_TIMELINE.id(),
                JsonUtil.writeValueAsString(characterising(Map.of("view", "levels", "lanes", "host")), false)),
                standard(naming(new ArrayList<>(), "Close")));

        final List<CSVRecord> levels = csv(FOLDER + ActivityTimelineTool.LEVELS_FILE);
        // The proposal's theme a piece a host, each holding only its host's spans and events.
        assertThat(levels).filteredOn(row -> row.get("level").equals("1") && row.get("theme").equals("a1"))
                .extracting(row -> row.get("id"), row -> row.get("lane"), row -> row.get("how"),
                        row -> row.get("made_of"), row -> row.get("events"))
                .containsExactly(org.assertj.core.groups.Tuple.tuple("a1", "ws-01", TimelineTables.BY_HOST_HOW,
                                "s1; s2; s3", "7"),
                        org.assertj.core.groups.Tuple.tuple("a1_2", "ws-02", TimelineTables.BY_HOST_HOW, "s4",
                                "3"));
        // Its task and activities in their host's lane, under that host's piece.
        assertThat(levels).filteredOn(row -> !row.get("level").equals("1") && row.get("theme").equals("a1"))
                .allSatisfy(row -> assertThat(row.get("lane")).isEqualTo(row.get("id").equals("s4")
                        ? "ws-02"
                        : "ws-01"))
                .filteredOn(row -> row.get("id").equals("s4"))
                .singleElement()
                .satisfies(row -> assertThat(row.get("parent")).isEqualTo("a1_2"));
        // Every row's parent, counts and events dialogs as the invariants have them.
        LevelsInvariants.checkAll(files);
        // A lane a host, continuous in time, the theme's pieces one series.
        final String chart = onlyChart(result);
        assertThat(chart).contains("themes by host", "section ws-01", "section ws-02");
        assertThat(MermaidGanttParser.parse(chart).getSections()).flatExtracting(MermaidGantt.Section::tasks)
                .filteredOn(task -> task.id() != null && task.id().startsWith("a1"))
                .extracting(MermaidGantt.Task::series)
                .containsOnly("Edit the Q3 proposal");
    }

    private void nextDay(final String time, final String action, final String title, final String target) {
        endpoint("jsmith", time, action, "WINWORD.EXE", title, null, target);
        endpoint.getLast().put("EventTime", Instant.parse("2026-11-11T" + time + ":00Z").toEpochMilli());
    }

    /// An answer giving the themes the per-application minutes would disagree with a later sum over themes.csv. Each
    /// theme's line gives its own figures, the ones its rows of themes.csv and its events in events.csv give, the most
    /// active first; the per-application table says it isn't by theme.
    @Test
    void theThemesAreListedMostActiveFirstWithTheFiguresTheirRowsOfTheTablesGive() throws IOException {
        final String text = characterised(Map.of(), new ArrayList<>());

        final List<CSVRecord> themes = csv(FOLDER + ActivityTimelineTool.THEMES_FILE);
        final List<CSVRecord> events = csv(FOLDER + ActivityTimelineTool.EVENTS_FILE);
        final Map<String, Long> tenths = new LinkedHashMap<>();
        final Map<String, Set<String>> spans = new LinkedHashMap<>();
        final Map<String, String> labels = new LinkedHashMap<>();
        for (final CSVRecord row : themes) {
            if (row.get("theme").startsWith("a")) {
                labels.put(row.get("theme"), row.get("theme_label"));
                tenths.merge(row.get("theme"), row.get("active_minutes").isEmpty()
                        ? 0L
                        : Math.round(Double.parseDouble(row.get("active_minutes")) * 10), Long::sum);
                spans.computeIfAbsent(row.get("theme"), theme -> new HashSet<>()).addAll(Stream.of(row.get("spans")
                        .split(" ")).filter(span -> !span.isBlank()).toList());
            }
        }
        assertThat(labels).as(text).isNotEmpty();
        final List<Integer> at = new ArrayList<>();
        for (final String theme : labels.keySet()) {
            final long held = events.stream().filter(row -> row.get("theme").equals(theme)).count();
            final String line = "- " + theme + " \"" + labels.get(theme) + "\": " + tenths.get(theme) / 10.0
                                + " active minutes, " + spans.get(theme).size() + " span(s), " + held + " event(s), "
                                + "first ";
            assertThat(text).as(text).contains(line);
            at.add(text.indexOf(line));
        }
        // The most active first.
        final List<String> byText = labels.keySet().stream()
                .sorted(Comparator.comparingInt(theme -> text.indexOf("- " + theme + " \"")))
                .toList();
        assertThat(byText).isSortedAccordingTo(Comparator.comparingLong((String theme) -> tenths.get(theme))
                .reversed());
        assertThat(at).doesNotContain(-1);
        assertThat(text).contains("Active time by host (or source) and application (or place), not by theme");
    }

    /// "make that software development" drawn with gantt_chart over themes.csv would lose the levels, the week rows,
    /// the colours and the events' links. themes redraws the last run's chart for them from its saved tables: nothing
    /// is read again and the model isn't asked.
    @Test
    void aThemeOfTheLastRunIsRedrawnFromItsSavedTablesWithNoScanAndNoModelCall() throws IOException {
        characterised(Map.of(), new ArrayList<>());
        final CSVRecord first = csv(FOLDER + ActivityTimelineTool.THEMES_FILE).stream()
                .filter(row -> row.get("theme").startsWith("a"))
                .findFirst()
                .orElseThrow();
        final String theme = first.get("theme");
        final String label = first.get("theme_label");
        final int scans = streams.scanned().size();
        final ModelSideCalls refusing = new ModelSideCalls() {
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
                throw new AssertionError("The model was asked: " + question.user());
            }
        };
        final Map<String, Object> redraw = new LinkedHashMap<>(arguments(Map.of("view", "both")));
        // Matched ignoring case, where nothing matches exactly.
        redraw.put("themes", List.of(label.toUpperCase(Locale.ROOT)));

        final ToolResult result = tool.execute(ToolCalls.call(ToolName.ACTIVITY_TIMELINE.id(),
                JsonUtil.writeValueAsString(redraw, false)), chat(refusing));

        assertThat(streams.scanned()).hasSize(scans);
        assertThat(result.text()).as(result.text())
                .contains("redrawn for theme(s) " + theme + " \"" + label + "\" only", "no new scan and no model "
                                                                                      + "calls")
                .contains("- " + theme + " \"" + label + "\": ");
        final String levels = FOLDER + TimelineRedraw.LEVELS_PREFIX + theme + ".csv";
        final List<CSVRecord> rows = csv(levels);
        assertThat(rows).isNotEmpty().allSatisfy(row -> assertThat(row.get("theme")).isEqualTo(theme));
        assertThat(rows).anySatisfy(row -> assertThat(row.get("level")).isEqualTo("1"));
        assertThat(files.content(levels).orElseThrow().lines().findFirst())
                .isEqualTo(files.content(FOLDER + ActivityTimelineTool.LEVELS_FILE).orElseThrow().lines()
                        .findFirst());
        assertThat(csv(FOLDER + TimelineRedraw.SPANS_PREFIX + theme + ".csv"))
                .allSatisfy(row -> assertThat(row.get("theme")).isEqualTo(theme));
        // The timeline's own chart of them: its levels, the table it was drawn from (whose events.csv lists a
        // bar's events) and its series' colours.
        assertThat(onlyChart(result)).contains("%% table " + levels, "%% level 1", "%% series " + label);
    }

    @Test
    void aRedrawIsRefusedWhereTheSavedTablesArentOfTheRunAskedForOrTheThemeIsntOneOfThem() {
        final Map<String, Object> noRun = new LinkedHashMap<>(arguments(Map.of("themes", List.of("Anything"))));
        assertThat(text(chat(ModelSideCalls.NONE), noRun)).startsWith("Error: No timeline of jsmith is saved in "
                                                                      + "this chat.");

        characterised(Map.of(), new ArrayList<>());

        final Map<String, Object> unknown = new LinkedHashMap<>(arguments(Map.of("themes", List.of("Nothing like "
                                                                                                    + "it"))));
        assertThat(text(chat(ModelSideCalls.NONE), unknown))
                .startsWith("Error: No theme of the saved timeline is 'Nothing like it' (matched by id or label, "
                            + "exactly, else ignoring case). Its themes: a1 \"");
        final Map<String, Object> otherPeriod = new LinkedHashMap<>(arguments(Map.of("themes", List.of("a1"),
                "time_to", "2026-11-10T13:00:00Z")));
        assertThat(text(chat(ModelSideCalls.NONE), otherPeriod))
                .startsWith("Error: The saved timeline of jsmith is of 2026-11-10T00:00:00Z to 2026-11-10T12:00:00Z, "
                            + "not the period asked for");
        final Map<String, Object> otherSources = new LinkedHashMap<>(arguments(Map.of("themes", List.of("a1"),
                "sources", List.of("Endpoint"))));
        assertThat(text(chat(ModelSideCalls.NONE), otherSources)).startsWith("Error: The saved timeline of jsmith "
                                                                              + "read ");
        final Map<String, Object> corrected = new LinkedHashMap<>(arguments(Map.of("themes", List.of("a1"),
                "corrections", List.of(Map.of("rename", "a1", "label", "X")))));
        assertThat(text(chat(ModelSideCalls.NONE), corrected)).startsWith("Error: corrections need a new run");

        // No period or sources given: the saved run's. A new run removes what was redrawn from the last.
        assertThat(text(mcp(), Map.of("entity", "jsmith", "themes", List.of("a1"))))
                .contains("\"new_scan\":false", "\"model_calls\":0", TimelineRedraw.LEVELS_PREFIX + "a1.csv");
        assertThat(files.content(FOLDER + TimelineRedraw.LEVELS_PREFIX + "a1.csv")).isPresent();
        characterised(Map.of(), new ArrayList<>());
        assertThat(files.content(FOLDER + TimelineRedraw.LEVELS_PREFIX + "a1.csv")).isEmpty();
    }

    @Test
    void aSourceThatIsntAnElasticIndexOrNamesAFieldOrRoleItHasntIsRefused() {
        final Map<String, Object> lucene = new LinkedHashMap<>(endpointSource(false));
        lucene.put("index", LUCENE.getName());
        assertThat(text(mcp(), Map.of("entity", "jsmith", "sources", List.of(lucene))))
                .isEqualTo("Error: Source 1: Index 'Lucene events' (uuid lucene-uuid) isn't an Elastic Index: a "
                           + "timeline reads Elastic Indexes only.");

        final Map<String, Object> badField = new LinkedHashMap<>(endpointSource(false));
        badField.put("host", "Hostname");
        assertThat(text(mcp(), Map.of("entity", "jsmith", "sources", List.of(badField))))
                .isEqualTo("Error: Source 1: Elastic Index 'Endpoint' has no field 'Hostname'. describe_data_source "
                           + "gives its fields.");

        final Map<String, Object> badRole = new LinkedHashMap<>(endpointSource(false));
        badRole.put("roles", Map.of("hover", Map.of("where", List.of(Map.of("field", "Action", "value", "x")))));
        assertThat(text(mcp(), Map.of("entity", "jsmith", "sources", List.of(badRole))))
                .startsWith("Error: Source 1: 'hover' isn't a role: give focus, open, close, idle_start, idle_end "
                            + "or actions.");

        assertThat(text(mcp(), Map.of("sources", List.of(endpointSource(false)))))
                .startsWith("Error: Give entity");
        assertThat(text(mcp(), Map.of("entity", "jsmith", "sources", List.of(endpointSource(false)),
                "time_from", "2026-11-10T12:00:00Z", "time_to", "2026-11-10T00:00:00Z")))
                .isEqualTo("Error: time_to must be after time_from.");
        // Dates alone are whole days (as compare_activity reads them): the 10th to the 9th ends before it starts,
        // where the 10th alone is the whole day.
        assertThat(text(mcp(), Map.of("entity", "jsmith", "sources", List.of(endpointSource(false)),
                "time_from", "2026-11-10", "time_to", "2026-11-09")))
                .isEqualTo("Error: time_to must be after time_from.");
        assertThat(text(mcp(), Map.of("entity", "jsmith", "sources", List.of(endpointSource(false)),
                "time_from", "2026-11-10", "time_to", "2026-11-10")))
                .doesNotContain("time_to must be after time_from", "isn't a time");
    }

    @Test
    void aStopFromTheChatWhileTheSessionsAreWorkedOutEndsTheTimelineAsStoppedWithNothingWritten() {
        final AtomicInteger inSessions = new AtomicInteger();
        final BooleanSupplier stop = () -> calledFrom(TimelineSessions.class) && inSessions.incrementAndGet() > 3;

        assertThatThrownBy(() -> text(chatStopping(stop), arguments(Map.of())))
                .isInstanceOf(TaskTerminatedException.class);
        // Stopped at the check after the Stop, never a timeline of some of the events.
        assertThat(inSessions.get()).isEqualTo(4);
        assertThat(files.content(FOLDER + ActivityTimelineTool.SESSIONS_FILE)).isEmpty();
    }

    @Test
    void aStopFromTheChatOrAnMcpCancelWhileTheTablesAreMadeWritesNoneOfThem() {
        // The run's Stop, part way through the tables' rows.
        final AtomicInteger inTables = new AtomicInteger();
        final BooleanSupplier stop = () -> calledFrom(TimelineTables.class) && inTables.incrementAndGet() > 3;

        assertThatThrownBy(() -> text(chatStopping(stop), arguments(Map.of())))
                .isInstanceOf(TaskTerminatedException.class);
        assertThat(inTables.get()).isEqualTo(4);
        assertNoTables();

        // The serving thread interrupted part way through them, as an MCP client's cancel interrupts it.
        final AtomicInteger counted = new AtomicInteger();
        final BooleanSupplier interrupting = () -> {
            if (calledFrom(TimelineTables.class) && counted.incrementAndGet() == 3) {
                Thread.currentThread().interrupt();
            }
            return false;
        };
        try {
            assertThatThrownBy(() -> text(chatStopping(interrupting), arguments(Map.of())))
                    .isInstanceOf(TaskTerminatedException.class);
        } finally {
            Thread.interrupted();
        }
        assertThat(counted.get()).isEqualTo(3);
        assertNoTables();

        // Not stopped, every table is written.
        text(chatStopping(() -> false), arguments(Map.of()));
        assertThat(files.content(FOLDER + ActivityTimelineTool.SESSIONS_FILE)).isPresent();
        assertThat(files.content(FOLDER + ActivityTimelineTool.SPANS_FILE)).isPresent();
    }

    private void assertNoTables() {
        for (final String file : List.of(ActivityTimelineTool.SESSIONS_FILE, ActivityTimelineTool.ACTIONS_FILE,
                ActivityTimelineTool.EVENTS_FILE, ActivityTimelineTool.SPANS_FILE,
                ActivityTimelineTool.PERIODS_FILE)) {
            assertThat(files.content(FOLDER + file)).as(file).isEmpty();
        }
    }

    // True if the stop is asked from within a class's code.
    private static boolean calledFrom(final Class<?> type) {
        return StackWalker.getInstance().walk(frames -> frames.anyMatch(frame ->
                frame.getClassName().equals(type.getName())));
    }

    private ToolCallContext chatStopping(final BooleanSupplier stopped) {
        return ToolCallContext.builder(ToolSession.chat(CHAT))
                .workspace(new SessionWorkspace(files.workspace(), CHAT))
                .userQuestions(UserQuestions.NONE)
                .limits(SessionLimits.lookedUp(AiWorkspaceConfig::new))
                .sideCalls(ModelSideCalls.NONE)
                .runContext(new ToolRunContext(null, null, stopped))
                .build();
    }

    // ------------------------------------------------------------------------------------------------

    // The timeline characterised in a chat at Standard, the endpoint's messages read, the model's questions kept;
    // the result's text.
    private String characterised(final Map<String, Object> more, final List<ModelSideCalls.Question> asked) {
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
                synchronized (asked) {
                    asked.add(question);
                }
                if (!question.user().contains("Items:\n")) {
                    return new Answer("{}", 1, 1);
                }
                final String items = question.user().substring(question.user().indexOf("Items:\n") + 7);
                final List<Map<String, Object>> answers = new ArrayList<>();
                for (final Object item : JsonUtil.readValue(items, List.class)) {
                    answers.add(Map.of("item", ((Map<?, ?>) item).get("item"), "activity", "not_work",
                            "confidence", "high", "reason", "personal"));
                }
                return new Answer(JsonUtil.writeValueAsString(answers, false), 1, 1);
            }
        };
        final Map<String, Object> call = new LinkedHashMap<>(arguments(Map.of("characterise", true)));
        call.putAll(more);
        ((List<Map<String, Object>>) call.get("sources")).set(0, endpointSource(true));
        final ToolCallContext context = ToolCallContext.builder(ToolSession.chat(CHAT))
                .workspace(new SessionWorkspace(files.workspace(), CHAT))
                .userQuestions(FormAnswers.answering(Map.of(ActivityTimelineTool.BEYOND_FORM,
                        ActivityTimelineTool.LEVEL_STANDARD)))
                .limits(SessionLimits.lookedUp(AiWorkspaceConfig::new))
                .sideCalls(model)
                .build();
        return tool.execute(ToolCalls.call(ToolName.ACTIVITY_TIMELINE.id(), JsonUtil.writeValueAsString(call, false)),
                context).text();
    }

    // A model naming every theme and task it is asked to "Edit the Q3 proposal", picking the action given, and
    // placing every loose item as not work.
    private static ModelSideCalls naming(final List<ModelSideCalls.Question> asked, final String action) {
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
                synchronized (asked) {
                    asked.add(question);
                }
                if (question.system().startsWith(ActivityCharacterisation.NAMING)) {
                    final Map<String, Object> names = new LinkedHashMap<>();
                    for (final Object entry : JsonUtil.readValue(question.user(), List.class)) {
                        names.put(String.valueOf(((Map<?, ?>) entry).get("id")), List.of("Edit the Q3 proposal",
                                "updates to the proposal", action));
                    }
                    return new Answer(JsonUtil.writeValueAsString(names, false), 1, 1);
                }
                if (!question.user().contains("Items:\n")) {
                    return new Answer("{}", 1, 1);
                }
                final String items = question.user().substring(question.user().indexOf("Items:\n") + 7);
                final List<Map<String, Object>> answers = new ArrayList<>();
                for (final Object item : JsonUtil.readValue(items, List.class)) {
                    answers.add(Map.of("item", ((Map<?, ?>) item).get("item"), "activity", "not_work",
                            "confidence", "high", "reason", "personal"));
                }
                return new Answer(JsonUtil.writeValueAsString(answers, false), 1, 1);
            }
        };
    }

    // A characterising call's arguments, with the endpoint's text read.
    private Map<String, Object> characterising(final Map<String, Object> more) {
        final Map<String, Object> call = new LinkedHashMap<>(arguments(Map.of("characterise", true)));
        call.putAll(more);
        ((List<Map<String, Object>>) call.get("sources")).set(0, endpointSource(true));
        return call;
    }

    // A chat whose user agrees to Standard effort.
    private ToolCallContext standard(final ModelSideCalls model) {
        return ToolCallContext.builder(ToolSession.chat(CHAT))
                .workspace(new SessionWorkspace(files.workspace(), CHAT))
                .userQuestions(FormAnswers.answering(Map.of(ActivityTimelineTool.BEYOND_FORM,
                        ActivityTimelineTool.LEVEL_STANDARD)))
                .limits(SessionLimits.lookedUp(AiWorkspaceConfig::new))
                .sideCalls(model)
                .build();
    }

    // A table of the workspace, its rows by its header.
    private List<CSVRecord> csv(final String path) throws IOException {
        try (CSVParser parser = CSVFormat.DEFAULT.builder().setHeader().setSkipHeaderRecord(true).get()
                .parse(new StringReader(files.content(path).orElseThrow()))) {
            return parser.getRecords();
        }
    }

    private Map<String, Object> arguments(final Map<String, Object> more) {
        final Map<String, Object> arguments = new LinkedHashMap<>();
        arguments.put("entity", "jsmith");
        arguments.put("time_from", "2026-11-10T00:00:00Z");
        arguments.put("time_to", "2026-11-10T12:00:00Z");
        arguments.put("sources", new ArrayList<>(List.of(endpointSource(false), Map.of(
                "index", "Windows", "user", "TargetUserName", "transform", List.of("strip_domain"),
                "host", "Computer", "roles", Map.of(
                        "idle_start", Map.of("where", List.of(Map.of("field", "EventID", "value", "4800"))),
                        "idle_end", Map.of("where", List.of(Map.of("field", "EventID", "value", "4801"))))),
                Map.of("index", "Proxy", "user", "user", "host", "client_host", "object", "url", "roles", Map.of(
                        "actions", List.of(Map.of("kind", "web access", "where", List.of(Map.of(
                                "field", "url", "condition", "IS_NOT_NULL")))))))));
        // The spans view these tests were written for, where they give none (the tool's default is both).
        arguments.put("view", "spans");
        arguments.putAll(more);
        return arguments;
    }

    private static Map<String, Object> endpointSource(final boolean withText) {
        final Map<String, Object> source = new LinkedHashMap<>();
        source.put("index", "Endpoint");
        source.put("user", "UserName");
        source.put("host", "Computer");
        source.put("process", "Process");
        source.put("title", "WindowTitle");
        source.put("window", "WindowId");
        source.put("object", "Target");
        if (withText) {
            source.put("text", "Text");
        }
        final List<Map<String, Object>> actions = new ArrayList<>(List.of(
                Map.of("kind", "clipboard copy", "where", List.of(Map.of("field", "Action", "value", "clipboard"))),
                Map.of("kind", "file copy", "where", List.of(Map.of("field", "Action", "value", "copy")))));
        if (withText) {
            actions.add(Map.of("kind", "message", "where", List.of(Map.of("field", "Action", "value", "message"))));
        }
        source.put("roles", Map.of(
                "focus", Map.of("where", List.of(Map.of("field", "Action", "value", "focus"))),
                "open", Map.of("where", List.of(Map.of("field", "Action", "value", "open"))),
                "close", Map.of("where", List.of(Map.of("field", "Action", "value", "close"))),
                "actions", actions));
        return source;
    }

    private void endpoint(final String user, final String time, final String action, final String process,
                          final String title, final String window, final String target) {
        final Map<String, Object> event = new LinkedHashMap<>();
        event.put("EventTime", at(time));
        event.put("UserName", user);
        event.put("Computer", "ws-01");
        event.put("Action", action);
        event.put("Process", process);
        if (title != null) {
            event.put("WindowTitle", title);
        }
        if (window != null) {
            event.put("WindowId", window);
        }
        if (target != null) {
            event.put("Target", target);
        }
        event.put("StreamId", 7L);
        event.put("EventId", (long) ++eventId);
        endpoint.add(event);
    }

    // An endpoint event of jsmith on ws-01 at an instant (ISO-8601, UTC).
    private void endpointAt(final String instant, final String action, final String process, final String title) {
        final Map<String, Object> event = new LinkedHashMap<>();
        event.put("EventTime", Instant.parse(instant).toEpochMilli());
        event.put("UserName", "jsmith");
        event.put("Computer", "ws-01");
        event.put("Action", action);
        event.put("Process", process);
        event.put("WindowTitle", title);
        event.put("StreamId", 7L);
        event.put("EventId", (long) ++eventId);
        endpoint.add(event);
    }

    private void windows(final String time, final String eventIdValue) {
        windows.add(new LinkedHashMap<>(Map.of("@timestamp", at(time), "TargetUserName", "CORP\\jsmith",
                "Computer", "ws-01", "EventID", eventIdValue)));
    }

    private void proxy(final String time, final String host, final String url) {
        final Map<String, Object> event = new LinkedHashMap<>(Map.of("@timestamp", at(time), "user", "jsmith",
                "url", url));
        if (host != null) {
            event.put("client_host", host);
        }
        proxy.add(event);
    }

    private void proxyOf(final String user, final String time, final String host, final String url) {
        proxy.add(new LinkedHashMap<>(Map.of("@timestamp", at(time), "user", user, "client_host", host, "url",
                url)));
    }

    // The period of a call given these times (null for none), as instants.
    private List<String> period(final String from, final String to, final ToolTimeZone zone, final long now) {
        final Map<String, Object> arguments = new LinkedHashMap<>();
        if (from != null) {
            arguments.put(ActivityTimelineTool.TIME_FROM_ARG, from);
        }
        if (to != null) {
            arguments.put(ActivityTimelineTool.TIME_TO_ARG, to);
        }
        final TimelineRun.Period period = tool.period(ToolCalls.call(ToolName.ACTIVITY_TIMELINE.id(),
                JsonUtil.writeValueAsString(arguments, false)), zone, now);
        return List.of(Instant.ofEpochMilli(period.fromMs()).toString(),
                Instant.ofEpochMilli(period.toMs()).toString());
    }

    private ToolCallContext mcp() {
        return ToolCallContext.builder(new ToolSession(ToolSession.Kind.MCP, "mcp-1",
                        new ToolCaller(ToolCaller.Kind.EXTERNAL_CLIENT, "A client")))
                .workspace(new SessionWorkspace(files.workspace(), CHAT))
                .userQuestions(UserQuestions.NONE)
                .limits(SessionLimits.lookedUp(AiWorkspaceConfig::new))
                .build();
    }

    private ToolCallContext chat(final ModelSideCalls sideCalls) {
        return chat(sideCalls, UserQuestions.NONE);
    }

    private ToolCallContext chat(final ModelSideCalls sideCalls, final UserQuestions questions) {
        return ToolCallContext.builder(ToolSession.chat(CHAT))
                .workspace(new SessionWorkspace(files.workspace(), CHAT))
                .userQuestions(questions)
                .limits(SessionLimits.lookedUp(AiWorkspaceConfig::new))
                .sideCalls(sideCalls)
                .build();
    }

    private String text(final ToolCallContext context, final Map<String, Object> arguments) {
        return tool.execute(ToolCalls.call(ToolName.ACTIVITY_TIMELINE.id(), JsonUtil.writeValueAsString(arguments,
                false)),
                context).text();
    }

    private Map<String, Object> json(final ToolCallContext context, final Map<String, Object> arguments) {
        final String text = text(context, arguments);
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
            return list.stream().map(TestActivityTimelineTool::longs).toList();
        }
        return value;
    }

    // The one chart a result keeps for the chat, its marker in the result's text.
    private static String onlyChart(final ToolResult result) {
        assertThat(result.charts()).as(result.text()).hasSize(1);
        final Map.Entry<String, String> chart = result.charts().entrySet().iterator().next();
        assertThat(result.text()).containsOnlyOnce(AiChartMarkers.marker(chart.getKey()));
        return chart.getValue();
    }

    private static long at(final String time) {
        return Instant.parse("2026-11-10T" + time + ":00Z").toEpochMilli();
    }

    // Every task question answered (each chain separate, each run with no description), so none is left out and
    // asked again on a re-run.
    private static String everyTaskAnswered(final ModelSideCalls.Question question) {
        final List<?> given = JsonUtil.readValue(question.user().substring(question.user().indexOf('[')),
                List.class);
        final List<List<Object>> answers = new ArrayList<>();
        for (final Object one : given) {
            answers.add(List.of(String.valueOf(((Map<?, ?>) one).get("id")), "separate", "", "high", "", List.of(),
                    List.of()));
        }
        return JsonUtil.writeValueAsString(Map.of("answers", answers), false);
    }

    // Every activity and theme a naming call gives named: a1 by the name given, the rest as other work, so none is
    // left out and asked again on a re-run.
    private static String everyOneNamed(final ModelSideCalls.Question question, final String a1) {
        final Map<String, Object> names = new LinkedHashMap<>();
        for (final Object profile : JsonUtil.readValue(question.user(), List.class)) {
            final String id = String.valueOf(((Map<?, ?>) profile).get("id"));
            names.put(id, "a1".equals(id)
                    ? a1
                    : "Other work");
        }
        return JsonUtil.writeValueAsString(names, false);
    }
}
