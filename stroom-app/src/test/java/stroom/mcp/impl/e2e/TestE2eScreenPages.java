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
import stroom.ai.impl.AiWorkspaceDao;
import stroom.ai.impl.AiWorkspaceDao.FileInfo;
import stroom.ai.impl.tools.BuiltInTools;
import stroom.ai.impl.tools.SessionLimits;
import stroom.ai.impl.tools.StroomTool;
import stroom.ai.impl.tools.ToolCall;
import stroom.ai.impl.tools.ToolCallContext;
import stroom.ai.impl.tools.ToolCaller;
import stroom.ai.impl.tools.ToolResult;
import stroom.ai.impl.tools.ToolSession;
import stroom.ai.impl.tools.UserQuestions;
import stroom.ai.impl.workspace.ChatWorkspace;
import stroom.ai.impl.workspace.SessionWorkspace;
import stroom.ai.impl.workspace.WorkspacePath;
import stroom.ai.shared.AiAttachmentType;
import stroom.docref.DocRef;
import stroom.explorer.shared.ExplorerNode;
import stroom.search.elastic.ElasticIndexStore;
import stroom.search.elastic.ElasticTestNode;
import stroom.search.elastic.shared.ElasticIndexDoc;
import stroom.util.json.JsonUtil;

import io.modelcontextprotocol.spec.McpSchema.ElicitResult;
import jakarta.inject.Inject;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

import java.time.DayOfWeek;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static org.assertj.core.api.Assertions.assertThat;

/// `compare_activity`'s population screen at a scale past what one ES|QL aggregate holds: a synthetic Elastic Index of
/// [#PEOPLE] people's working days (each a few events in working hours, a person a day a few rows), so every
/// aggregate by person is read as a paged composite aggregation over several pages. Past `screenAskPeople` it is put to
/// the user first (refused with the estimate where it can't ask, as over MCP, until `runAnyway`; asked in a form in the
/// chat); every person is scored and the planted one ranked; a re-screen reads the pages kept and fetches only the last
/// day again.
@SuppressWarnings("unchecked")
class TestE2eScreenPages extends AbstractE2eTest {

    /// The people: past the ask setting (300), and enough rows for several pages of each aggregate by person.
    static final int PEOPLE = 800;
    private static final ZoneId ZONE = ZoneId.of("Australia/Canberra");
    private static final LocalDate FROM = LocalDate.of(2026, 2, 2);
    private static final LocalDate WINDOW_FROM = LocalDate.of(2026, 3, 16);
    private static final LocalDate TO = LocalDate.of(2026, 3, 30);
    private static final String PLANT = "S0400";
    private static final Pattern PAGES_READ = Pattern.compile("(\\d+) page\\(s\\) read");

    @Inject
    private BuiltInTools builtInTools;
    @Inject
    private ChatWorkspace chatWorkspace;
    @Inject
    private AiDao aiDao;
    @Inject
    private AiWorkspaceDao workspaceDao;
    @Inject
    private ElasticIndexStore elasticIndexStore;

    private ElasticTestNode node;
    private final List<String> indexNames = new ArrayList<>();

    @AfterEach
    void removeTheIndex() {
        if (node != null) {
            indexNames.forEach(node::deleteIndices);
        }
        indexNames.clear();
    }

    @Test
    void aLargeScreenIsAskedFirstThenReadInPagesAndEveryoneScored() {
        final DocRef index = load();
        final int chatId = chatId();

        // Where it can't ask: refused with the estimate, nothing read.
        final ToolResult refused = screen(index, chatId, null, false);
        assertThat(refused.isError()).as(refused.text()).isTrue();
        assertThat(refused.text()).contains("Not run: the screen is large: about " + PEOPLE + " people in 1 "
                                            + "source(s)")
                .contains("run_anyway=true");

        // runAnyway: every person scored from pages, the plant ranked.
        final ToolResult screened = screen(index, chatId, null, true);
        assertThat(screened.isError()).as(screened.text()).isFalse();
        final Map<String, Object> json = JsonUtil.readValue(screened.text(), Map.class);
        assertThat(json.get("population")).isEqualTo(PEOPLE);
        assertThat(((List<Map<String, Object>>) json.get("ranked")).stream().map(person -> person.get("person")))
                .contains(PLANT);
        final String notes = String.valueOf(json.get("notes"));
        assertThat(notes).contains("Screened as run_anyway asked").contains("read in pages in person order")
                .doesNotContain("row limit");
        // The daily and hourly aggregates of 800 people over two months: several pages each.
        assertThat(pagesRead(notes)).isGreaterThan(10);

        // A re-screen in the chat, the user agreeing in the form: the pages kept read back, only the last day
        // fetched again.
        final List<String> asked = new ArrayList<>();
        final ToolResult again = screen(index, chatId, agreeing(asked), false);
        assertThat(again.isError()).as(again.text()).isFalse();
        assertThat(asked).singleElement().asString().startsWith("This screen reads about " + PEOPLE + " people")
                .contains("(a re-screen: only the days from " + TO.minusDays(1) + " are fetched");
        assertThat(again.text()).containsPattern("\\d+ page\\(s\\) read and \\d+ from those kept");

        // The pages kept are held apart from the chat's and the user's caps: each a kept page, none counted in the
        // chat's total; every other file counted.
        final List<FileInfo> files = workspaceDao.listFiles(chatId);
        final List<FileInfo> kept = files.stream()
                .filter(file -> ChatWorkspace.isKeptPagesPath(WorkspacePath.parse(file.path())))
                .toList();
        assertThat(kept).isNotEmpty().allSatisfy(file -> assertThat(workspaceDao.getType(file.id()))
                .as(file.path()).contains(AiAttachmentType.KEPT_PAGES));
        final long others = files.stream()
                .filter(file -> !kept.contains(file))
                .mapToLong(FileInfo::sizeBytes)
                .sum();
        assertThat(workspaceDao.getTotalSize(chatId)).isEqualTo(others);
    }

    // An index of PEOPLE people's working days, one with three times the events in the window.
    private DocRef load() {
        node = ElasticTestNode.getOrSkip();
        final String indexName = ElasticTestNode.createIndexName("screen-pages");
        indexNames.add(indexName);
        node.createIndex(indexName, JsonUtil.writeValueAsString(Map.of(
                "settings", Map.of("number_of_shards", 1, "number_of_replicas", 0),
                "mappings", Map.of("properties", Map.of(
                        "@timestamp", Map.of("type", "date"),
                        "user.id", Map.of("type", "keyword"),
                        "host.name", Map.of("type", "keyword"),
                        "StreamId", Map.of("type", "long"),
                        "EventId", Map.of("type", "long")))), false));
        ArrayNode documents = JsonUtil.getMapper().createArrayNode();
        long eventId = 0;
        for (int p = 0; p < PEOPLE; p++) {
            final String person = String.format("S%04d", p);
            for (LocalDate day = FROM; day.isBefore(TO); day = day.plusDays(1)) {
                if (day.getDayOfWeek() == DayOfWeek.SATURDAY || day.getDayOfWeek() == DayOfWeek.SUNDAY) {
                    continue;
                }
                final int events = PLANT.equals(person) && !day.isBefore(WINDOW_FROM)
                        ? 9
                        : 3;
                for (int e = 0; e < events; e++) {
                    final ObjectNode document = documents.addObject();
                    document.put("_id", String.valueOf(eventId + 1));
                    document.put("@timestamp", day.atTime(9 + (p + e) % 8, (7 * e) % 60).atZone(ZONE).toInstant()
                            .toString());
                    document.put("user.id", person);
                    document.put("host.name", "ws-" + p % 50);
                    document.put("StreamId", 1L);
                    document.put("EventId", ++eventId);
                    if (documents.size() == 5_000) {
                        node.bulkIndex(indexName, documents);
                        documents = JsonUtil.getMapper().createArrayNode();
                    }
                }
            }
        }
        if (!documents.isEmpty()) {
            node.bulkIndex(indexName, documents);
        }
        node.refresh(indexName);
        final DocRef cluster = liveElasticCluster(node, "E2E screen pages cluster " + System.nanoTime());
        final ExplorerNode created = create(ElasticIndexDoc.TYPE, "E2E screen pages " + indexName,
                templateFolder());
        asUser(admin, () -> elasticIndexStore.writeDocument(elasticIndexStore.readDocument(created.getDocRef())
                .copy()
                .clusterRef(cluster)
                .indexName(indexName)
                .timeField("@timestamp")
                .build()));
        return created.getDocRef();
    }

    private ToolResult screen(final DocRef index,
                              final int chatId,
                              final UserQuestions questions,
                              final boolean runAnyway) {
        final Map<String, Object> arguments = new LinkedHashMap<>();
        arguments.put("scope", "population");
        arguments.put("baseline_from", FROM.toString());
        arguments.put("window_from", WINDOW_FROM.toString());
        arguments.put("window_to", TO.minusDays(1).toString());
        arguments.put("time_zone", ZONE.getId());
        arguments.put("sources", List.of(index.getUuid()));
        arguments.put("person_field", "user.id");
        if (runAnyway) {
            arguments.put("run_anyway", true);
        }
        final StroomTool tool = builtInTools.tool("compare_activity").orElseThrow();
        // Over MCP (its result JSON) where there is no one to ask; else the chat.
        final ToolSession session = questions == null
                ? new ToolSession(ToolSession.Kind.MCP, "e2e-pages", new ToolCaller(ToolCaller.Kind.EXTERNAL_CLIENT,
                "A client"))
                : ToolSession.chat(chatId);
        final ToolCallContext context = ToolCallContext.builder(session)
                .workspace(new SessionWorkspace(chatWorkspace, chatId))
                .userQuestions(questions == null
                        ? UserQuestions.NONE
                        : questions)
                .limits(SessionLimits.lookedUp(AiWorkspaceConfig::new))
                .build();
        return asUser(admin, () -> tool.execute(new ToolCall("e2e-pages-" + System.nanoTime(), "compare_activity",
                JsonUtil.writeValueAsString(arguments, false)), context));
    }

    // A user who agrees to screen them all, each form's question kept.
    private static UserQuestions agreeing(final List<String> asked) {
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
                asked.add(intro);
                return new ElicitResult(ElicitResult.Action.ACCEPT, Map.of("screen", "Screen them all"));
            }
        };
    }

    private static int pagesRead(final String notes) {
        final Matcher matcher = PAGES_READ.matcher(notes);
        assertThat(matcher.find()).as(notes).isTrue();
        return Integer.parseInt(matcher.group(1));
    }

    private int chatId() {
        return asUser(admin, () -> aiDao.createSessionChat(admin, "e2e-pages-" + System.nanoTime()).getId());
    }
}
