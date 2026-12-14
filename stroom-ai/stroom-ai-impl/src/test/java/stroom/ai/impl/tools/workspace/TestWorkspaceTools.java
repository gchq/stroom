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

package stroom.ai.impl.tools.workspace;

import stroom.ai.api.AiService;
import stroom.ai.api.TableSummariser;
import stroom.ai.impl.AiAuditLog;
import stroom.ai.impl.AiConfig;
import stroom.ai.impl.AiDao;
import stroom.ai.impl.AiWorkspaceConfig;
import stroom.ai.impl.dao.AiDaoModule;
import stroom.ai.impl.db.AiDbConnProvider;
import stroom.ai.impl.db.AiDbModule;
import stroom.ai.impl.tools.BuiltInTools;
import stroom.ai.impl.tools.StroomTool;
import stroom.ai.impl.tools.ToolCall;
import stroom.ai.impl.tools.ToolCallContext;
import stroom.ai.impl.tools.ToolCaller;
import stroom.ai.impl.tools.ToolCalls;
import stroom.ai.impl.tools.ToolResource;
import stroom.ai.impl.tools.ToolResult;
import stroom.ai.impl.tools.ToolSession;
import stroom.ai.impl.tools.UserQuestions;
import stroom.ai.impl.tools.query.FetchEventsTool;
import stroom.ai.impl.tools.query.IndexEvents;
import stroom.ai.impl.tools.query.SearchEventsTool;
import stroom.ai.impl.tools.streams.StreamReader;
import stroom.ai.impl.workspace.ChatWorkspace;
import stroom.ai.impl.workspace.MockSourceDocModule;
import stroom.ai.impl.workspace.SessionWorkspace;
import stroom.ai.impl.workspace.WorkspacePath;
import stroom.ai.impl.workspace.WorkspaceStore;
import stroom.ai.shared.AiAttachmentType;
import stroom.ai.shared.AiChat;
import stroom.collection.api.CollectionService;
import stroom.data.store.api.Store;
import stroom.dictionary.api.WordListProvider;
import stroom.docstore.api.DocFinder;
import stroom.security.api.SecurityContext;
import stroom.security.shared.AppPermission;
import stroom.test.common.util.db.DbTestModule;
import stroom.test.common.util.db.DbTestUtil;
import stroom.util.io.TempDirProvider;
import stroom.util.json.JsonUtil;
import stroom.util.shared.UserRef;
import stroom.util.time.StroomDuration;

import com.google.inject.AbstractModule;
import com.google.inject.Guice;
import com.google.inject.Injector;
import jakarta.inject.Inject;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.Mockito;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;

class TestWorkspaceTools {

    private static final List<String> TABLES = List.of(
            "ai_chat_file_chunk",
            "ai_chat_run",
            "ai_memory",
            "ai_tool_approval",
            "ai_chat_message",
            "ai_chat_attachment",
            "ai_chat");

    @TempDir
    Path tempDir;

    @Inject
    private AiDao aiDao;
    @Inject
    private WorkspaceStore workspaceStore;
    @Inject
    private AiDbConnProvider aiDbConnProvider;
    @Inject
    private ChatWorkspace workspace;

    private final AiService aiService = Mockito.mock(AiService.class);
    private final SecurityContext injectorSecurityContext = Mockito.mock(SecurityContext.class);
    private AiConfig aiConfig = new AiConfig();
    private int chatId;
    private int otherChatId;

    @BeforeEach
    void setUp() throws SQLException {
        final Injector injector = Guice.createInjector(
                new DbTestModule(),
                new AiDbModule(),
                new AiDaoModule(),
                new MockSourceDocModule(),
                new AbstractModule() {
                    @Override
                    protected void configure() {
                        bind(WordListProvider.class).toInstance(Mockito.mock(WordListProvider.class));
                        bind(CollectionService.class).toInstance(Mockito.mock(CollectionService.class));
                        bind(DocFinder.class).toInstance(Mockito.mock(DocFinder.class));
                        bind(TempDirProvider.class).toInstance(() -> tempDir);
                        bind(SecurityContext.class).toInstance(injectorSecurityContext);
                        bind(AiService.class).toInstance(aiService);
                        bind(AiConfig.class).toProvider(() -> aiConfig);
                    }
                });
        injector.injectMembers(this);
        try (final Connection connection = aiDbConnProvider.getConnection()) {
            DbTestUtil.clearTables(connection, TABLES);
        }
        final AiChat chat = aiDao.createChat(UserRef.builder().uuid("user1").build());
        final AiChat otherChat = aiDao.createChat(UserRef.builder().uuid("user1").build());
        chatId = chat.getId();
        otherChatId = otherChat.getId();
        Mockito.when(aiService.getChat(chatId)).thenReturn(chat);
        Mockito.when(aiService.getChat(otherChatId)).thenReturn(otherChat);

        final StringBuilder events = new StringBuilder();
        for (int i = 1; i <= 300; i++) {
            events.append(i % 3 == 0
                    ? "ERROR"
                    : "INFO").append(" event ").append(i).append(" host=fw").append(i % 2).append('\n');
        }
        workspace.write(chatId, WorkspacePath.parse("/outputs/events.log"), events.toString(), null);
        workspaceStore.createFile(chatId, AiAttachmentType.WORKSPACE_FILE, "/attachments/7.md", null,
                "| host | n |\n| --- | --- |\n| fw1 | 3 |\n");
    }

    /// Every workspace tool, given each path or output argument an attacker might try, refuses it: nothing
    /// outside the chat's workspace is read, written or deleted, whatever the model asks for.
    @ParameterizedTest
    @ValueSource(strings = {
            "SECRET",
            "file://SECRET",
            "/outputs/../../../../../../SECRET",
            "/outputs/%2e%2e/%2e%2e/etc/passwd",
            "/outputs/..\\..\\etc\\passwd",
            "../outputs/x",
            "/etc/passwd",
            "~/.ssh/id_rsa",
            "/outputs/./x",
            "/outputs/x\u0000.txt",
            "/proc/self/environ"})
    void noToolReachesOutsideTheWorkspace(final String attempt) throws IOException {
        final Path secret = tempDir.resolve("secret.txt");
        Files.writeString(secret, "TOP-SECRET-7f3a");
        final String path = JsonUtil.writeValueAsString(attempt.replace("SECRET", secret.toAbsolutePath().toString()),
                false);
        final TableTool tableTool = tableTool();
        Mockito.when(injectorSecurityContext.hasAppPermission(AppPermission.VIEW_DATA_PERMISSION)).thenReturn(true);
        final Store store = Mockito.mock(Store.class);
        final FetchEventsTool fetchEvents = new FetchEventsTool(workspace, () -> store, () -> injectorSecurityContext,
                Mockito.mock(AiAuditLog.class), Mockito.mock(StreamReader.class));
        final List<String> calls = List.of(
                run(new LsTool(workspace), "{\"path\":" + path + "}"),
                run(new ReadFileTool(workspace), "{\"path\":" + path + "}"),
                run(new WcTool(workspace), "{\"path\":" + path + "}"),
                run(new GrepTool(workspace), "{\"path\":" + path + ",\"pattern\":\"SECRET\"}"),
                run(new GrepTool(workspace), "{\"path\":\"/outputs/events.log\",\"pattern\":\"ERROR\","
                                             + "\"out\":" + path + "}"),
                run(new JqTool(workspace), "{\"path\":" + path + ",\"query\":\".\"}"),
                run(new XPathTool(workspace), "{\"path\":" + path + ",\"expression\":\"/\"}"),
                run(tableTool, "{\"path\":" + path + "}"),
                run(tableTool, "{\"path\":\"/attachments/7.md\",\"out\":" + path + "}"),
                run(new WriteFileTool(workspace), "{\"path\":" + path + ",\"content\":\"planted\"}"),
                run(new StrReplaceTool(workspace), "{\"path\":" + path + ",\"old_text\":\"TOP\","
                                                   + "\"new_text\":\"X\"}"),
                run(new DeleteFileTool(workspace), "{\"path\":" + path + "}"),
                run(fetchEvents, "{\"path\":" + path + "}"),
                run(fetchEvents, "{\"path\":\"/attachments/7.md\",\"out\":" + path + "}"),
                run(searchEventsTool(), "{\"path\":" + path + ",\"text\":\"SECRET\"}"),
                run(searchEventsTool(), "{\"path\":\"/outputs/events.log\",\"text\":\"x\","
                                                     + "\"out\":" + path + "}"),
                run(searchEventsTool(), "{\"path\":\"/outputs/events.log\",\"text\":\"x\","
                                                     + "\"join\":" + path + "}"));

        assertThat(calls).allSatisfy(result -> assertThat(result)
                .startsWith("Error")
                .doesNotContain("TOP-SECRET-7f3a"));
        // Nothing was changed outside the workspace.
        assertThat(Files.readString(secret)).isEqualTo("TOP-SECRET-7f3a");
        Mockito.verifyNoInteractions(store);
        assertThat(tempDir.resolve("x")).doesNotExist();
    }

    @Test
    void testLs() {
        assertThat(run(new LsTool(workspace), "{}"))
                .contains("/attachments/7.md")
                .contains("/outputs/events.log");
        assertThat(run(new LsTool(workspace), "{\"path\":\"/attachments\"}"))
                .contains("/attachments/7.md")
                .doesNotContain("events.log");
        assertThat(new LsTool(workspace).execute(request("{}"), ToolCalls.inChat(otherChatId,
                workspace)).text()).startsWith("There are no files");
    }

    @Test
    void testReadFile() {
        final ReadFileTool tool = new ReadFileTool(workspace);

        assertThat(run(tool, "{\"path\":\"/outputs/events.log\",\"line_count\":2}"))
                .startsWith("/outputs/events.log (lines 1-2 of 300):")
                .contains("     1\tINFO event 1 host=fw1")
                .contains("     2\tINFO event 2 host=fw0")
                .contains("(298 more lines; read on from line 3)");
        assertThat(run(tool, "{\"path\":\"/outputs/events.log\",\"start_line\":299}"))
                .contains("lines 299-300 of 300")
                .doesNotContain("more lines");
        // Tail.
        assertThat(run(tool, "{\"path\":\"/outputs/events.log\",\"start_line\":-1}"))
                .contains("   300\tERROR event 300");
        assertThat(run(tool, "{\"path\":\"/outputs/events.log\",\"start_line\":500}"))
                .contains("nothing from line 500");
        assertThat(run(tool, "{\"path\":\"/attachments/7.md\"}")).contains("| fw1 | 3 |");
    }

    @Test
    void testReadFileLimits() {
        aiConfig = new AiConfig(null, null, null, null, null, null, null, null, null,
                new AiWorkspaceConfig(null, null, null, 10, 300, null, null, null, null, null, null, null, null),
                null, null, null, null, null, null, null, null);
        workspace.write(chatId, WorkspacePath.parse("/outputs/long.txt"), "x".repeat(5_000) + "\n", null);

        assertThat(run(new ReadFileTool(workspace), "{\"path\":\"/outputs/events.log\",\"line_count\":100}"))
                .contains("lines 1-")
                .hasSizeLessThan(500);
        assertThat(run(new ReadFileTool(workspace), "{\"path\":\"/outputs/events.log\",\"line_count\":100}")
                .lines()
                .filter(line -> line.matches("\\s*\\d+\\t.*"))
                .count()).isLessThanOrEqualTo(10);
        aiConfig = new AiConfig();
        // A long line is shown in full, so it can be copied exactly; grep cuts it short and says so.
        assertThat(run(new ReadFileTool(workspace), "{\"path\":\"/outputs/long.txt\"}"))
                .contains("x".repeat(5_000))
                .doesNotContain("more characters");
        assertThat(run(new GrepTool(workspace), "{\"pattern\":\"x\",\"path\":\"/outputs/long.txt\"}"))
                .contains("… (3000 more characters) (read_file shows the whole line)");
        // Only a line too long for a whole read is cut short.
        workspace.write(chatId, WorkspacePath.parse("/outputs/huge.txt"), "y".repeat(30_000) + "\nz\n", null);
        assertThat(run(new ReadFileTool(workspace), "{\"path\":\"/outputs/huge.txt\"}"))
                .contains("… (10100 more characters)")
                .contains("     2\tz")
                .hasSizeLessThan(20_200);
    }

    @Test
    void testPathsAreConfined() {
        final ReadFileTool tool = new ReadFileTool(workspace);

        assertThat(run(tool, "{\"path\":\"/outputs/../attachments/7.md\"}")).startsWith("Error:");
        assertThat(run(tool, "{\"path\":\"/etc/passwd\"}")).startsWith("Error:");
        assertThat(run(tool, "{\"path\":\"../../../../etc/passwd\"}")).startsWith("Error:");
        assertThat(run(tool, "{\"path\":\"/outputs/%2e%2e/x\"}")).startsWith("Error:");
        assertThat(run(tool, "{}")).startsWith("Error:");
        // Another chat's files cannot be reached.
        assertThat(tool.execute(request("{\"path\":\"/outputs/events.log\"}"), ToolCalls.inChat(otherChatId,
                workspace)).text())
                .startsWith("Error: There is no file");
        assertThat(tool.execute(request("{\"path\":\"/outputs/events.log\"}"),
                ToolCalls.outsideChat()).text()).startsWith("Error:");
    }

    @Test
    void aFileMissingOverMcpSaysEarlierSessionsFilesAreGoneAndWhichToolToCallAgain() {
        // Seen in eval case 56: in a new MCP session, jq on a result an earlier session had saved said only "There
        // is no file", and the agent listed /outputs before calling the tool again.
        final String path = "\"/outputs/draft_index_mapping/EVAL_Messaging.json\"";
        final List<String> calls = List.of(
                runOverMcp(new JqTool(workspace), "{\"path\":" + path + ",\"query\":\".plan\"}"),
                runOverMcp(new ReadFileTool(workspace), "{\"path\":" + path + "}"),
                runOverMcp(new GrepTool(workspace), "{\"path\":" + path + ",\"pattern\":\"x\"}"),
                runOverMcp(new WcTool(workspace), "{\"path\":" + path + "}"));

        assertThat(calls).allSatisfy(result -> assertThat(result)
                .startsWith("Error: There is no file /outputs/draft_index_mapping/EVAL_Messaging.json.")
                .contains("Files from an earlier session are gone")
                .contains("call draft_index_mapping again"));
        // table reads tables, not JSON; /outputs/tables/ is no tool's folder.
        assertThat(runOverMcp(tableTool(), "{\"path\":\"/outputs/tables/counts.csv\"}"))
                .startsWith("Error: There is no file /outputs/tables/counts.csv.")
                .contains("Files from an earlier session are gone")
                .doesNotContain("again");
    }

    @Test
    void aFileMissingOverMcpInAFolderNoToolIsNamedForNamesNoTool() {
        final String result = runOverMcp(new ReadFileTool(workspace), "{\"path\":\"/outputs/mappings/x.json\"}");

        assertThat(result)
                .startsWith("Error: There is no file /outputs/mappings/x.json.")
                .contains("Files from an earlier session are gone")
                .doesNotContain("again");
    }

    @Test
    void aFileMissingOverMcpOutsideOutputsOrInAChatSaysNothingOfEarlierSessions() {
        // Only /outputs/ holds what tools saved; a chat's workspace is its own, and lasts.
        assertThat(runOverMcp(new ReadFileTool(workspace), "{\"path\":\"/attachments/9.md\"}"))
                .startsWith("Error: There is no file /attachments/9.md.")
                .doesNotContain("earlier session");
        assertThat(run(new JqTool(workspace), "{\"path\":\"/outputs/draft_index_mapping/x.json\","
                                              + "\"query\":\".\"}"))
                .startsWith("Error: There is no file /outputs/draft_index_mapping/x.json.")
                .doesNotContain("earlier session");
        // A directory with files below it is still said to be one.
        assertThat(runOverMcp(new ReadFileTool(workspace), "{\"path\":\"/outputs\"}"))
                .doesNotContain("earlier session");
    }

    @Test
    void anEmptyFolderListedOverMcpSaysEarlierSessionsFilesAreGone() {
        assertThat(runOverMcp(new LsTool(workspace), "{\"path\":\"/outputs/draft_index_mapping\"}"))
                .startsWith("There are no files in /outputs/draft_index_mapping.")
                .contains("Files from an earlier session are gone")
                .contains("call draft_index_mapping again");
        assertThat(new LsTool(workspace).execute(request("{\"path\":\"/outputs/draft_index_mapping\"}"),
                ToolCalls.inChat(otherChatId, workspace)).text())
                .isEqualTo("There are no files in /outputs/draft_index_mapping.");
    }

    @Test
    void testGrep() {
        final GrepTool tool = new GrepTool(workspace);

        assertThat(run(tool, "{\"path\":\"/outputs/events.log\",\"pattern\":\"event 30 \"}"))
                .isEqualTo("30: ERROR event 30 host=fw0");
        // Literal by default.
        assertThat(run(tool, "{\"path\":\"/outputs/events.log\",\"pattern\":\"event .0 \"}"))
                .isEqualTo("No lines match.");
        // A literal miss that looks like a regular expression is searched for as one, saying so (seen: `a|b` sent
        // again and again without regex, each time matching nothing).
        assertThat(run(tool, "{\"path\":\"/outputs/events.log\",\"pattern\":\"event 10 |event 20 \"}"))
                .startsWith("Nothing matched the pattern as literal text, so it was searched for as a regular "
                            + "expression")
                .contains("10: INFO event 10")
                .contains("20: INFO event 20");
        assertThat(run(tool, "{\"path\":\"/outputs/events.log\",\"pattern\":\"event 10 |event 20 \","
                             + "\"out\":\"/outputs/both.log\"}"))
                .contains("Wrote 2 matching line(s) to /outputs/both.log.");
        // Unless told it is literal; a miss then says how it was searched, so it isn't taken as an answer.
        assertThat(run(tool, "{\"path\":\"/outputs/events.log\",\"pattern\":\"event 10|event 20\","
                             + "\"regex\":false}"))
                .startsWith("No lines match. The pattern was searched for as literal text, but it looks like a "
                            + "regular expression")
                .contains("regex: true");
        // One that matches nothing either way says so once.
        assertThat(run(tool, "{\"path\":\"/outputs/events.log\",\"pattern\":\"nothing|none\"}"))
                .endsWith("No lines match.");
        // One that isn't a valid regular expression stays a literal miss.
        assertThat(run(tool, "{\"path\":\"/outputs/events.log\",\"pattern\":\"[unclosed|x\"}"))
                .startsWith("No lines match. The pattern was searched for as literal text");
        assertThat(run(tool, "{\"path\":\"/outputs/events.log\",\"pattern\":\"no such text\"}"))
                .isEqualTo("No lines match.");
        assertThat(run(tool, "{\"path\":\"/outputs/events.log\",\"pattern\":\"event [12]0 \","
                             + "\"regex\":true}"))
                .contains("10: INFO event 10")
                .contains("20: INFO event 20");
        assertThat(run(tool, "{\"path\":\"/outputs/events.log\",\"pattern\":\"error\",\"ignore_case\":true,"
                             + "\"limit\":3}"))
                .contains("3: ERROR")
                .contains("(100 matching lines in all; 97 not shown.");
        // A directory searches every file in it.
        assertThat(run(tool, "{\"path\":\"/\",\"pattern\":\"fw1 |\"}")).isEqualTo("/attachments/7.md:3: | fw1 | 3 |");
        // Named without its trailing slash too (seen in chat 177: grep on /outputs/turn-49169 said "There is no
        // file", and the agent took the directory for missing).
        workspace.write(chatId, WorkspacePath.parse("/outputs/turn-1/call-2.txt"), "fw9 here\n", null);
        assertThat(run(tool, "{\"path\":\"/outputs/turn-1\",\"pattern\":\"fw9\"}"))
                .isEqualTo("1: fw9 here");
        // read_file says a directory is one, and to list it.
        assertThat(run(new ReadFileTool(workspace), "{\"path\":\"/outputs/turn-1\"}"))
                .startsWith("Error: /outputs/turn-1 is a directory (1 file(s) below it), not a file. List it with "
                            + "ls");
    }

    @Test
    void testGrepToAFile() {
        assertThat(run(new GrepTool(workspace), "{\"path\":\"/outputs/events.log\",\"pattern\":\"ERROR\","
                                               + "\"out\":\"/outputs/errors.log\"}"))
                .isEqualTo("Wrote 100 matching line(s) to /outputs/errors.log.");
        assertThat(workspace.lineCount(chatId, WorkspacePath.parse("/outputs/errors.log"))).isEqualTo(100);
        assertThat(run(new GrepTool(workspace), "{\"path\":\"/outputs/events.log\",\"pattern\":\"ERROR\","
                                               + "\"out\":\"/attachments/x\"}"))
                .contains("read-only");
    }

    @Test
    void testGrepReDoSIsStopped() {
        aiConfig = new AiConfig(null, null, null, null, null, null, null, null, null,
                new AiWorkspaceConfig(null, null, null, null, null, StroomDuration.ofMillis(300), null, null,
                        null, null, null, null, null), null,
                null,
                null,
                null, null, null, null, null);
        workspace.write(chatId, WorkspacePath.parse("/outputs/csv.txt"), "a,".repeat(40) + "\n", null);

        assertThat(run(new GrepTool(workspace), "{\"path\":\"/outputs/csv.txt\",\"pattern\":\"(.*?,){25}x\","
                                               + "\"regex\":true}"))
                .startsWith("Error: This took too long");
    }

    @Test
    void testWc() {
        assertThat(run(new WcTool(workspace), "{\"path\":\"/outputs/events.log\"}"))
                .startsWith("/outputs/events.log: 300 lines, ");
    }

    @Test
    void testWriteReplaceAndDelete() {
        assertThat(run(new WriteFileTool(workspace), "{\"path\":\"/outputs/notes.md\",\"content\":\"# Notes\\n"
                                                    + "fw1 is noisy\\n\"}"))
                .isEqualTo("Wrote /outputs/notes.md (2 lines).");
        assertThat(run(new StrReplaceTool(workspace), "{\"path\":\"/outputs/notes.md\",\"old_text\":\"noisy\","
                                                     + "\"new_text\":\"quiet\"}"))
                .isEqualTo("Replaced the text in /outputs/notes.md.");
        assertThat(workspace.readLines(chatId, WorkspacePath.parse("/outputs/notes.md"), 0, 10))
                .containsExactly("# Notes", "fw1 is quiet");
        assertThat(run(new StrReplaceTool(workspace), "{\"path\":\"/outputs/notes.md\",\"old_text\":\"x\","
                                                     + "\"new_text\":\"y\"}"))
                .contains("is not in");
        assertThat(run(new StrReplaceTool(workspace), "{\"path\":\"/outputs/events.log\",\"old_text\":\"INFO\","
                                                     + "\"new_text\":\"y\"}"))
                .contains("more than once");
        assertThat(run(new DeleteFileTool(workspace), "{\"path\":\"/outputs/notes.md\"}"))
                .isEqualTo("Deleted /outputs/notes.md.");
        assertThat(run(new WcTool(workspace), "{\"path\":\"/outputs/notes.md\"}")).contains("There is no file");
    }

    @Test
    void findingsAreWrittenOnlyInTheirConvention() {
        // write_file: refused, with the convention, unless the columns are the findings' own.
        assertThat(run(new WriteFileTool(workspace), "{\"path\":\"/outputs/run/skill-findings.csv\",\"content\":"
                                                    + "\"indicator,person,score\\nx,jsmith,9\\n\"}"))
                .startsWith("Error: Not written: a skill-findings.csv keeps to the findings convention");
        assertThat(workspace.find(chatId, WorkspacePath.parse("/outputs/run/skill-findings.csv"))).isEmpty();
        assertThat(run(new WriteFileTool(workspace), "{\"path\":\"/outputs/run/skill-findings.csv\",\"content\":"
                                                    + "\"indicator,person,time,end,source,evidence,why,confidence,"
                                                    + "skill\\nlate_logon,jsmith,2026-11-20T23:00:00Z,,auth,7:1,"
                                                    + "at night,low,hours\\n\"}"))
                .isEqualTo("Wrote /outputs/run/skill-findings.csv (2 lines).");

        // table's out: refused as written, not taken for a failed query (no column summary instead).
        final String refused = run(tableTool(), "{\"path\":\"/attachments/7.md\",\"out\":"
                                                + "\"/outputs/skill-findings.csv\"}");
        assertThat(refused).startsWith("Error: Not written: a skill-findings.csv keeps to the findings convention")
                .doesNotContain("summary of column");
        assertThat(run(tableTool(), "{\"path\":\"/outputs/run/skill-findings.csv\",\"out\":"
                                    + "\"/outputs/copy/skill-findings.csv\"}"))
                .startsWith("Wrote the result to /outputs/copy/skill-findings.csv.");
    }

    @Test
    void findingsCitingAnIncompleteTimelineAreWrittenAtMostMediumSayingWhy() {
        workspace.write(chatId, WorkspacePath.parse("/outputs/timelines/jsmith/timeline.json"),
                "{\"entity\":\"jsmith\",\"fromMs\":0,\"toMs\":1,\"incomplete\":[\"not every event was read\"]}",
                null);
        workspace.write(chatId, WorkspacePath.parse("/outputs/timelines/jsmith/events.csv"),
                "time,StreamId,EventId\n2026-11-20T23:00:00Z,7,1\n", null);
        final String header = "indicator,person,time,end,source,evidence,why,confidence,skill\\n";

        // write_file: the row citing the timeline's event capped, the other as written.
        assertThat(run(new WriteFileTool(workspace), "{\"path\":\"/outputs/run/skill-findings.csv\",\"content\":\""
                                                    + header + "late_logon,jsmith,,,auth,7:1,at night,high,hours\\n"
                                                    + "late_logon,jsmith,,,auth,8:1,at night,high,hours\\n\"}"))
                .isEqualTo("Wrote /outputs/run/skill-findings.csv (3 lines). 1 finding(s) cite events of an "
                           + "incomplete timeline (/outputs/timelines/jsmith/), so their confidence is at most "
                           + "medium (1 lowered from high) and their why names what is missing.");
        assertThat(workspace.readLines(chatId, WorkspacePath.parse("/outputs/run/skill-findings.csv"), 1, 2))
                .containsExactly("late_logon,jsmith,,,auth,7:1,at night; the timeline is incomplete (not every "
                                 + "event was read),medium,hours", "late_logon,jsmith,,,auth,8:1,at night,high,hours");

        // table's out: likewise, from a table of the skill's own.
        workspace.write(chatId, WorkspacePath.parse("/outputs/run/spans.csv"), "first,events,bytes\n"
                                                                              + "2026-11-20T23:00:00Z,7:1,900\n",
                null);
        assertThat(run(tableTool(), "{\"path\":\"/outputs/run/spans.csv\",\"eval\":["
                                    + "{\"as\":\"indicator\",\"expression\":\"'upload'\"},"
                                    + "{\"as\":\"person\",\"expression\":\"'jsmith'\"},"
                                    + "{\"as\":\"time\",\"expression\":\"${first}\"},"
                                    + "{\"as\":\"end\",\"expression\":\"''\"},"
                                    + "{\"as\":\"source\",\"expression\":\"'proxy'\"},"
                                    + "{\"as\":\"evidence\",\"expression\":\"${events}\"},"
                                    + "{\"as\":\"why\",\"expression\":\"concat(${bytes}, ' bytes')\"},"
                                    + "{\"as\":\"confidence\",\"expression\":\"'high'\"},"
                                    + "{\"as\":\"skill\",\"expression\":\"'moved'\"}],"
                                    + "\"select\":[\"indicator\",\"person\",\"time\",\"end\",\"source\","
                                    + "\"evidence\",\"why\",\"confidence\",\"skill\"],"
                                    + "\"out\":\"/outputs/run2/skill-findings.csv\"}"))
                .contains("1 finding(s) cite events of an incomplete timeline (/outputs/timelines/jsmith/)");
        assertThat(workspace.readLines(chatId, WorkspacePath.parse("/outputs/run2/skill-findings.csv"), 1, 1))
                .singleElement().asString()
                .endsWith(",7:1,900 bytes; the timeline is incomplete (not every event was read),medium,moved");
    }

    @Test
    void testResultsGiveTheFilesTheCallWrote() {
        final ToolResult grep = new GrepTool(workspace).execute(request("{\"path\":\"/outputs/events.log\","
                                                                        + "\"pattern\":\"ERROR\","
                                                                        + "\"out\":\"/outputs/errors.log\"}"),
                ToolCalls.inChat(chatId, workspace));
        final ToolResult write = new WriteFileTool(workspace).execute(request("{\"path\":\"/outputs/notes.md\","
                                                                              + "\"content\":\"x\"}"),
                ToolCalls.inChat(chatId, workspace));
        final ToolResult read = new ReadFileTool(workspace).execute(request("{\"path\":\"/outputs/notes.md\"}"),
                ToolCalls.inChat(chatId, workspace));
        final ToolResult refused = new WriteFileTool(workspace).execute(request("{\"path\":\"/attachments/7.md\","
                                                                                + "\"content\":\"x\"}"),
                ToolCalls.inChat(chatId, workspace));

        assertThat(grep.resources()).containsExactly(new ToolResource("/outputs/errors.log", "text/plain",
                "Written by the grep tool"));
        assertThat(grep.isError()).isFalse();
        assertThat(write.resources()).containsExactly(new ToolResource("/outputs/notes.md", "text/markdown",
                "Written by the write_file tool"));
        // Reading a file, or failing to write one, gives none.
        assertThat(read.resources()).isEmpty();
        assertThat(refused.resources()).isEmpty();
        assertThat(refused.isError()).isTrue();
    }

    @Test
    void testAttachmentsAndMemoryCannotBeWritten() {
        assertThat(run(new WriteFileTool(workspace), "{\"path\":\"/attachments/7.md\",\"content\":\"x\"}"))
                .contains("read-only");
        assertThat(run(new StrReplaceTool(workspace), "{\"path\":\"/attachments/7.md\",\"old_text\":\"fw1\","
                                                     + "\"new_text\":\"y\"}"))
                .contains("read-only");
        assertThat(run(new DeleteFileTool(workspace), "{\"path\":\"/attachments/7.md\"}")).contains("read-only");
        assertThat(run(new WriteFileTool(workspace), "{\"path\":\"/memories/a\",\"content\":\"x\"}"))
                .contains("memory tool");
    }

    @Test
    void testQuota() {
        aiConfig = new AiConfig(null, null, null, null, null, null, null, null, null,
                new AiWorkspaceConfig(100L, null, null, null, null, null, null, null, null, null, null, null, null),
                        null, null, null, null, null,
                        null, null, null);

        assertThat(run(new WriteFileTool(workspace), "{\"path\":\"/outputs/big\",\"content\":\""
                                                    + "x".repeat(200) + "\"}"))
                .contains("may be at most 100 bytes");
    }

    @Test
    void testJq() {
        workspace.write(chatId, WorkspacePath.parse("/outputs/events.json"),
                "{\"host\":\"fw1\",\"n\":3}\n{\"host\":\"fw2\",\"n\":5}\n", null);

        assertThat(run(new JqTool(workspace), "{\"path\":\"/outputs/events.json\",\"query\":\".host\"}"))
                .isEqualTo("\"fw1\"\n\"fw2\"");
        assertThat(run(new JqTool(workspace), "{\"path\":\"/outputs/events.json\",\"query\":\".host\","
                                             + "\"raw\":true,\"out\":\"/outputs/hosts.txt\"}"))
                .isEqualTo("Wrote 2 result(s) to /outputs/hosts.txt.");
        assertThat(workspace.readLines(chatId, WorkspacePath.parse("/outputs/hosts.txt"), 0, 5))
                .containsExactly("fw1", "fw2");
        assertThat(run(new JqTool(workspace), "{\"path\":\"/outputs/events.json\",\"query\":\"env\"}"))
                .startsWith("Error:");
        assertThat(run(new JqTool(workspace), "{\"path\":\"/outputs/events.log\",\"query\":\".\"}"))
                .startsWith("Error: /outputs/events.log is not JSON");
        // A path that doesn't fit says what the input holds. Seen: `.name` guessed where the key was `field`.
        workspace.write(chatId, WorkspacePath.parse("/outputs/fields.json"),
                "{\"fields\": [{\"field\": \"user\", \"fill_rate\": 100}], \"hint\": \"x\"}", null);
        assertThat(run(new JqTool(workspace), "{\"path\":\"/outputs/fields.json\",\"query\":\".hint[]\"}"))
                .contains("The value iterated is a string")
                .endsWith("The input is a JSON object with the fields fields (1 items, each an object with field, "
                          + "fill_rate), hint.");
    }

    @Test
    void testJqOnJsonLines() {
        // Seen in chat 187: group_by run on a JSON lines file of fetched records failed on each record, and the
        // error never said the file held many values.
        workspace.write(chatId, WorkspacePath.parse("/outputs/raw.jsonl"),
                "{\"Operation\":\"Send\",\"Workload\":\"Exchange\"}\n"
                + "{\"Operation\":\"Read\",\"Workload\":\"Exchange\"}\n"
                + "{\"Operation\":\"Send\",\"Workload\":\"Teams\"}\n", null);

        assertThat(run(new JqTool(workspace), "{\"path\":\"/outputs/raw.jsonl\","
                                             + "\"query\":\"group_by(.Operation) | length\"}"))
                .startsWith("Error: The jq query failed:")
                .endsWith("The file holds 3 JSON values (e.g. one per line) and the query ran on each on its own; "
                          + "it failed on value 1. Give slurp: true to run it once on all of them as an array.");
        assertThat(run(new JqTool(workspace), "{\"path\":\"/outputs/raw.jsonl\","
                                             + "\"query\":\"[.[] | select(.Workload == \\\"Exchange\\\")] | length\"}"))
                .contains("The input is a JSON object with the fields Operation, Workload.")
                .contains("The file holds 3 JSON values");

        assertThat(run(new JqTool(workspace), "{\"path\":\"/outputs/raw.jsonl\",\"slurp\":true,"
                                             + "\"query\":\"group_by(.Operation) | map({op: .[0].Operation, "
                                             + "n: length}) | .[]\"}"))
                .isEqualTo("{\"op\":\"Read\",\"n\":1}\n{\"op\":\"Send\",\"n\":2}");
        assertThat(run(new JqTool(workspace), "{\"path\":\"/outputs/raw.jsonl\",\"slurp\":true,"
                                             + "\"query\":\"[.[] | select(.Workload == \\\"Exchange\\\")] | length\"}"))
                .isEqualTo("2");

        // One value: the error is as before, with no count.
        workspace.write(chatId, WorkspacePath.parse("/outputs/one.json"), "{\"Operation\":\"Send\"}", null);
        assertThat(run(new JqTool(workspace), "{\"path\":\"/outputs/one.json\",\"query\":\"group_by(.Operation)\"}"))
                .startsWith("Error: The jq query failed:")
                .doesNotContain("JSON values");
        // Slurp of one value is a one-item array.
        assertThat(run(new JqTool(workspace), "{\"path\":\"/outputs/one.json\",\"slurp\":true,"
                                             + "\"query\":\"length\"}"))
                .isEqualTo("1");
        // A failure on a later value names it.
        workspace.write(chatId, WorkspacePath.parse("/outputs/mixed.jsonl"), "{\"a\":[1]}\n{\"a\":\"x\"}\n", null);
        assertThat(run(new JqTool(workspace), "{\"path\":\"/outputs/mixed.jsonl\",\"query\":\".a[]\"}"))
                .contains("The file holds 2 JSON values")
                .contains("it failed on value 2.");
        // A query stopped for its work isn't one slurp would help.
        assertThat(run(new JqTool(workspace), "{\"path\":\"/outputs/raw.jsonl\",\"query\":\"[range(6000000)] | "
                                             + "length\"}"))
                .contains("did too much work")
                .doesNotContain("JSON values");
    }

    @Test
    void testXPath() {
        workspace.write(chatId, WorkspacePath.parse("/outputs/events.xml"), """
                <Events xmlns="event-logging:3">
                  <Event><EventSource><Device><HostName>fw1</HostName></Device></EventSource></Event>
                </Events>
                """, null);

        // The document's namespace is bound to 'd'.
        assertThat(run(new XPathTool(workspace), "{\"path\":\"/outputs/events.xml\","
                                                + "\"expression\":\"//d:HostName\"}"))
                .isEqualTo("fw1");
        assertThat(run(new XPathTool(workspace), "{\"path\":\"/outputs/events.xml\",\"expression\":\"//e:HostName\","
                                                + "\"namespaces\":{\"e\":\"event-logging:3\"}}"))
                .isEqualTo("fw1");
        assertThat(run(new XPathTool(workspace), "{\"path\":\"/outputs/events.xml\","
                                                + "\"expression\":\"doc('file:///etc/passwd')\"}"))
                .startsWith("Error:");
    }

    @Test
    void testTable() {
        assertThat(run(tableTool(), "{\"path\":\"/attachments/7.md\",\"group_by\":[\"host\"],"
                                                + "\"aggregates\":[{\"function\":\"sum\",\"column\":\"n\"}]}"))
                .startsWith("1 of 1 rows matched; the result has 1 row(s).")
                .contains("| host | sum(n) |")
                .contains("| fw1 | 3 |");
        assertThat(run(tableTool(), "{\"path\":\"/attachments/7.md\",\"where\":[{\"column\":\"x\","
                                                + "\"op\":\"=\",\"value\":\"1\"}]}"))
                .startsWith("Error: There is no column 'x'");
        assertThat(run(tableTool(), "{\"path\":\"/attachments/7.md\",\"where\":\"host = fw1\"}"))
                .isEqualTo("Error: where was text that isn't a JSON list of objects: 'host = fw1'.");
    }

    @Test
    void testTableExpressions() {
        assertThat(run(tableTool(), "{\"path\":\"/attachments/7.md\",\"eval\":[{\"as\":\"twice\","
                                    + "\"expression\":\"${n} * 2\"}],\"select\":[\"host\",\"twice\"]}"))
                .contains("| host | twice |")
                .contains("| fw1 | 6 |");
        assertThat(run(tableTool(), "{\"path\":\"/attachments/7.md\",\"group_by\":[\"host\"],"
                                    + "\"aggregates\":[{\"as\":\"mean\",\"expression\":\"sum(${n}) / count()\"}]}"))
                .contains("| host | mean |")
                .contains("| fw1 | 3 |");
        assertThat(run(tableTool(), "{\"path\":\"/attachments/7.md\",\"aggregates\":[{\"as\":\"x\"}]}"))
                .startsWith("Error: Give each aggregate a function, or an expression.");
        // Help needs no table.
        assertThat(run(tableTool(), "{\"help\":[\"round\"]}"))
                .startsWith("round")
                .contains("round(");
    }

    /// The examples the tool's description gives the model all work.
    @Test
    void testTheDescriptionsExamplesWork() {
        workspaceStore.createFile(chatId, AiAttachmentType.WORKSPACE_FILE, "/attachments/9.md", null, """
                | host | bytes | seconds | time | status |
                | --- | --- | --- | --- | --- |
                | fw1 | 100 | 3 | 2026-10-18T09:15:00.000Z | ERROR |
                | fw2 | 50 | 2 | 2026-10-18T10:45:00.000Z | OK |
                """);
        final String[] parts = TableTool.EXAMPLES.split("; aggregates ");
        final String evals = "[" + parts[0].substring("eval ".length()) + "]";
        final String aggregates = "[" + parts[1] + "]";

        assertThat(tableTool().definition().description()).contains(TableTool.EXAMPLES).contains("String: ");
        assertThat(run(tableTool(), "{\"path\":\"/attachments/9.md\",\"eval\":" + evals
                                    + ",\"select\":[\"rate\",\"site\",\"hour\"]}"))
                .contains("| rate | site | hour |")
                .contains("| 33.3 | FW1 | 2026-10-18 09:00 |")
                .contains("| 25 | FW2 | 2026-10-18 10:00 |");
        assertThat(run(tableTool(), "{\"path\":\"/attachments/9.md\",\"aggregates\":" + aggregates + "}"))
                .contains("| error % |")
                .contains("| 50 |");
    }

    @Test
    void testResultsKeepTheirSource() {
        final int attachment = workspaceStore.createFile(chatId, AiAttachmentType.WORKSPACE_FILE,
                "/attachments/8.md", null, "| host |\n| --- |\n| fw1 |\n");
        workspaceStore.setRetention(attachment, "index-uuid");
        final SecurityContext securityContext = injectorSecurityContext;
        Mockito.when(securityContext.hasDocumentPermission(Mockito.any(), Mockito.any())).thenReturn(true);

        assertThat(run(tableTool(), "{\"path\":\"/attachments/8.md\",\"distinct\":true,"
                                                + "\"out\":\"/outputs/hosts.csv\"}"))
                .startsWith("Wrote the result to /outputs/hosts.csv.");
        assertThat(workspace.readLines(chatId, WorkspacePath.parse("/outputs/hosts.csv"), 0, 5))
                .containsExactly("host,count", "fw1,1");
        assertThat(workspace.sourceDocUuid(chatId, WorkspacePath.parse("/outputs/hosts.csv")))
                .isEqualTo("index-uuid");

        // If the user loses access to the source, results made from it are refused too.
        Mockito.when(securityContext.hasDocumentPermission(Mockito.any(), Mockito.any())).thenReturn(false);
        assertThat(run(new ReadFileTool(workspace), "{\"path\":\"/outputs/hosts.csv\"}"))
                .contains("no longer have access");
    }

    @Test
    void testRegistration() {
        final BuiltInTools tools = new BuiltInTools(Set.of(new LsTool(workspace), new ReadFileTool(workspace),
                new GrepTool(workspace), new WcTool(workspace), new WriteFileTool(workspace),
                new StrReplaceTool(workspace), new DeleteFileTool(workspace)), ToolCalls.chatContexts(workspace));

        assertThat(tools.toolMap().keySet()).extracting(spec -> spec.name())
                .containsExactlyInAnyOrder("ls", "read_file", "grep", "wc", "write_file", "str_replace",
                        "delete_file");
        assertThat(new JqTool(workspace).boundsItsOutput()).isTrue();
        assertThat(tableTool().readsUntrustedContent()).isTrue();
        // Reading files reads data that may hold planted instructions; writing does not.
        assertThat(tools.readsUntrustedContent("read_file")).isTrue();
        assertThat(tools.readsUntrustedContent("grep")).isTrue();
        assertThat(tools.readsUntrustedContent("write_file")).isFalse();
        // Tools that change the workspace are not offered in Ask and Plan modes.
        assertThat(tools.isReadOnly("write_file")).isFalse();
        assertThat(tools.isReadOnly("str_replace")).isFalse();
        assertThat(tools.isReadOnly("delete_file")).isFalse();
        assertThat(tools.isReadOnly("read_file")).isTrue();
        assertThat(tools.boundsItsOutput("read_file")).isTrue();
    }

    private TableTool tableTool() {
        return new TableTool(workspace, new ColumnSummariser(Mockito.mock(TableSummariser.class),
                () -> null));
    }

    private String run(final StroomTool tool, final String arguments) {
        return tool.execute(request(arguments), ToolCalls.inChat(chatId, workspace)).text();
    }

    // A call in an MCP session whose workspace is the chat's, draft_index_mapping its one known tool.
    private String runOverMcp(final StroomTool tool, final String arguments) {
        final ToolCallContext context = ToolCallContext.builder(new ToolSession(ToolSession.Kind.MCP,
                        "mcp-session-1", new ToolCaller(ToolCaller.Kind.EXTERNAL_CLIENT, "A test client")))
                .workspace(SessionWorkspace.forItsSessionOnly(workspace, chatId,
                        Set.of("draft_index_mapping")::contains))
                .userQuestions(UserQuestions.NONE)
                .build();
        return tool.execute(request(arguments), context).text();
    }

    private static ToolCall request(final String arguments) {
        return new ToolCall("x", "t", arguments);
    }

    // search_events over files: its search of an index isn't used here.
    private SearchEventsTool searchEventsTool() {
        return new SearchEventsTool(workspace, Mockito.mock(IndexEvents.class));
    }
}
