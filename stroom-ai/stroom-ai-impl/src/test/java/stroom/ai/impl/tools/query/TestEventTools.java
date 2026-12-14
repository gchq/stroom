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
import stroom.ai.impl.AiAuditLog;
import stroom.ai.impl.AiConfig;
import stroom.ai.impl.AiDao;
import stroom.ai.impl.AiWorkspaceConfig;
import stroom.ai.impl.dao.AiDaoModule;
import stroom.ai.impl.db.AiDbConnProvider;
import stroom.ai.impl.db.AiDbModule;
import stroom.ai.impl.tools.PipelineTool;
import stroom.ai.impl.tools.StroomTool;
import stroom.ai.impl.tools.ToolCall;
import stroom.ai.impl.tools.ToolCalls;
import stroom.ai.impl.tools.streams.StreamReader;
import stroom.ai.impl.tools.workspace.ColumnSummariser;
import stroom.ai.impl.tools.workspace.GrepTool;
import stroom.ai.impl.tools.workspace.JqTool;
import stroom.ai.impl.tools.workspace.TableTool;
import stroom.ai.impl.tools.workspace.XPathTool;
import stroom.ai.impl.workspace.ChatWorkspace;
import stroom.ai.impl.workspace.MockSourceDocModule;
import stroom.ai.impl.workspace.WorkspacePath;
import stroom.ai.impl.workspace.WorkspaceStore;
import stroom.ai.shared.AiAttachmentType;
import stroom.ai.shared.AiChat;
import stroom.collection.api.CollectionService;
import stroom.data.store.api.DataException;
import stroom.data.store.api.InputStreamProvider;
import stroom.data.store.api.SegmentInputStream;
import stroom.data.store.api.Source;
import stroom.data.store.api.Store;
import stroom.dictionary.api.WordListProvider;
import stroom.docstore.api.DocFinder;
import stroom.event.logging.api.StroomEventLoggingService;
import stroom.security.api.SecurityContext;
import stroom.security.shared.AppPermission;
import stroom.test.common.util.db.DbTestModule;
import stroom.test.common.util.db.DbTestUtil;
import stroom.util.io.TempDirProvider;
import stroom.util.shared.UserRef;

import com.google.inject.AbstractModule;
import com.google.inject.Guice;
import com.google.inject.Injector;
import event.logging.OtherObject;
import event.logging.ViewEventAction;
import jakarta.inject.Inject;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.mockito.ArgumentCaptor;
import org.mockito.Mockito;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;

import static org.assertj.core.api.Assertions.assertThat;

class TestEventTools {

    private static final List<String> TABLES = List.of(
            "ai_chat_file_chunk",
            "ai_chat_run",
            "ai_memory",
            "ai_tool_approval",
            "ai_chat_message",
            "ai_chat_attachment",
            "ai_chat");
    private static final String HEADER = "<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n"
                                         + "<Events xmlns=\"event-logging:3\">\n";
    private static final String FOOTER = "</Events>\n";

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
    private final SecurityContext securityContext = Mockito.mock(SecurityContext.class);
    private final Store store = Mockito.mock(Store.class);
    private final StroomEventLoggingService eventLoggingService = Mockito.mock(StroomEventLoggingService.class);
    // The segments of each stream the user may see: header, events, footer.
    private final Map<Long, List<String>> streams = new HashMap<>();
    private AiConfig aiConfig = new AiConfig();
    private int chatId;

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
                        bind(SecurityContext.class).toInstance(securityContext);
                        bind(AiService.class).toInstance(aiService);
                        bind(AiConfig.class).toProvider(() -> aiConfig);
                    }
                });
        injector.injectMembers(this);
        try (final Connection connection = aiDbConnProvider.getConnection()) {
            DbTestUtil.clearTables(connection, TABLES);
        }
        final AiChat chat = aiDao.createChat(UserRef.builder().uuid("user1").build());
        chatId = chat.getId();
        Mockito.when(aiService.getChat(chatId)).thenReturn(chat);
        Mockito.when(securityContext.hasAppPermission(AppPermission.VIEW_DATA_PERMISSION)).thenReturn(true);
        Mockito.when(store.openSource(Mockito.anyLong())).thenAnswer(invocation -> source(invocation.getArgument(0)));

        streams.put(11L, List.of(HEADER,
                event("fw1", "Logon", "Success", null),
                event("fw2", "Logon", "Failure", "Bad password"),
                event("fw1", "Logoff", "Success", null),
                FOOTER));
        streams.put(12L, List.of(HEADER, event("fw3", "Logon", "Failure", "Account locked"), FOOTER));
        // A dashboard table with a hidden row of another feed (stream 99), which the user may not see.
        attach("/attachments/5.md", """
                | User | StreamId | EventId |
                | --- | --- | --- |
                | alice | 11 | 1 |
                | bob | 11 | 2 |
                | bob | 11 | 2 |
                | carol | 12 | 1 |
                | dave | 99 | 1 |
                | erin | 11 | 3 |
                """);
    }

    @Test
    void fetchEventsWritesEachEventWithWhereItCameFrom() {
        final String result = run(fetchTool(), "{\"path\":\"/attachments/5.md\"}");

        assertThat(result)
                .contains("Wrote 4 event(s) from 2 stream(s) to /outputs/events.xml")
                // Stream 99 can't be read by this user.
                .contains("1 event(s) couldn't be read");
        final String file = read("/outputs/events.xml");
        assertThat(file)
                .startsWith("<?xml version=\"1.1\" encoding=\"UTF-8\"?>\n<stroom-events>")
                .contains("<stroom-event streamId=\"11\" eventId=\"2\"><Events xmlns=\"event-logging:3\">")
                .contains("<stroom-event streamId=\"12\" eventId=\"1\">")
                .doesNotContain("streamId=\"99\"")
                // The repeated row is fetched once.
                .containsOnlyOnce("eventId=\"2\"");
        // Each stream is opened once.
        Mockito.verify(store).openSource(11L);
    }

    @Test
    void fetchEventsReadsEachStreamInOrder() {
        attach("/attachments/8.md", """
                | StreamId | EventId |
                | --- | --- |
                | 11 | 3 |
                | 12 | 1 |
                | 11 | 1 |
                | 11 | 2 |
                """);

        run(fetchTool(), "{\"path\":\"/attachments/8.md\"}");

        // Stream 11 first, as it came first, with its events in the order they are stored.
        assertThat(read("/outputs/events.xml").lines()
                .filter(line -> line.contains("<stroom-event "))
                .map(line -> line.substring(0, line.indexOf('>') + 1).strip())
                .toList())
                .containsExactly(
                        "<stroom-event streamId=\"11\" eventId=\"1\">",
                        "<stroom-event streamId=\"11\" eventId=\"2\">",
                        "<stroom-event streamId=\"11\" eventId=\"3\">",
                        "<stroom-event streamId=\"12\" eventId=\"1\">");
    }

    @Test
    void fetchEventsNeedsPermissionToViewData() {
        Mockito.when(securityContext.hasAppPermission(AppPermission.VIEW_DATA_PERMISSION)).thenReturn(false);

        assertThat(run(fetchTool(), "{\"path\":\"/attachments/5.md\"}"))
                .startsWith("Error")
                .contains("permission to view data");
        Mockito.verifyNoInteractions(store);
    }

    @Test
    void aViewDataCheckThatFailsIsFailedClosed() {
        Mockito.when(securityContext.hasAppPermission(AppPermission.VIEW_DATA_PERMISSION))
                .thenThrow(new RuntimeException("no"));

        assertThat(run(fetchTool(), "{\"path\":\"/attachments/5.md\"}"))
                .startsWith("Error")
                .contains("permission to view data");
        Mockito.verifyNoInteractions(store);
    }

    @Test
    void fetchEventsNeedsStreamAndEventIds() {
        attach("/attachments/6.md", "| User | Count |\n| --- | --- |\n| alice | 3 |\n");

        assertThat(run(fetchTool(), "{\"path\":\"/attachments/6.md\"}"))
                .startsWith("Error")
                .contains("no StreamId and EventId columns");
    }

    @Test
    void fetchEventsKeepsToTheLimits() {
        assertThat(run(fetchTool(), "{\"path\":\"/attachments/5.md\",\"limit\":2}"))
                .contains("Wrote 2 event(s)")
                .contains("3 more row(s) were left out");

        // An event over the size limit is left out.
        aiConfig = new AiConfig(null, null, null, null, null, null, null, null, null,
                new AiWorkspaceConfig(null, null, null, null, null, null, null, null, null, 120, null, null, null),
                null, null, null, null, null, null, null, null);
        assertThat(run(fetchTool(), "{\"path\":\"/attachments/5.md\",\"out\":\"/outputs/small.xml\"}"))
                .contains("too large to fetch");
    }

    @Test
    void fetchEventsKeepsAnythingButWellFormedXmlAsText() {
        streams.put(11L, List.of(HEADER, "<Event><unclosed></Event>", "<!DOCTYPE x [<!ENTITY e SYSTEM "
                                                                       + "\"file:///etc/passwd\">]><x>&e;</x>",
                "<Event/>", FOOTER));

        run(fetchTool(), "{\"path\":\"/attachments/5.md\"}");

        final String file = read("/outputs/events.xml");
        assertThat(file)
                .contains("eventId=\"1\" format=\"text\">")
                .contains("&lt;Event&gt;&lt;unclosed&gt;")
                .contains("eventId=\"2\" format=\"text\">")
                .doesNotContain("root:");
        // The file as a whole is still XML the tools can read.
        assertThat(run(searchEventsTool(), "{\"path\":\"/outputs/events.xml\",\"text\":\"ENTITY\"}"))
                .contains("1 of 4 event(s) matched");
    }

    @Test
    void searchEventsGetsAValueFromEachEventAlone() {
        run(fetchTool(), "{\"path\":\"/attachments/5.md\"}");

        final String result = run(searchEventsTool(), """
                {"path":"/outputs/events.xml","xpath":"//d:Outcome/d:Reason","column":"reason"}""");

        assertThat(result).contains("Searched 4 event(s)").contains("Wrote 4 row(s)");
        // Each event's own value only, even with //; grouped by stream, as they were read.
        assertThat(read("/outputs/search_events.csv")).isEqualTo("""
                StreamId,EventId,reason\r
                11,1,\r
                11,2,Bad password\r
                11,3,\r
                12,1,Account locked\r
                """);
    }

    @Test
    void searchEventsFindsText() {
        run(fetchTool(), "{\"path\":\"/attachments/5.md\"}");

        assertThat(run(searchEventsTool(), """
                {"path":"/outputs/events.xml","text":"failure"}"""))
                .contains("2 of 4 event(s) matched");
        assertThat(read("/outputs/search_events.csv"))
                .startsWith("StreamId,EventId,match")
                .contains("11,2,")
                .contains("12,1,")
                .doesNotContain("11,1,");
        // Text in the xpath's value, with the value as the result.
        run(searchEventsTool(), """
                {"path":"/outputs/events.xml","xpath":"//d:HostName","text":"^fw1$","regex":true,
                 "out":"/outputs/fw1.csv"}""");
        assertThat(read("/outputs/fw1.csv")).isEqualTo("StreamId,EventId,value\r\n11,1,fw1\r\n11,3,fw1\r\n");
    }

    @Test
    void searchEventsJoinsTheResultToTheTable() {
        run(fetchTool(), "{\"path\":\"/attachments/5.md\"}");

        run(searchEventsTool(), """
                {"path":"/outputs/events.xml","xpath":"//d:Outcome/d:Success","column":"success",
                 "join":"/attachments/5.md"}""");

        assertThat(read("/outputs/search_events.csv")).isEqualTo("""
                User,StreamId,EventId,success\r
                alice,11,1,Success\r
                bob,11,2,Failure\r
                bob,11,2,Failure\r
                carol,12,1,Failure\r
                dave,99,1,\r
                erin,11,3,Success\r
                """);
        // So the table tool can count it.
        assertThat(run(new TableTool(workspace, Mockito.mock(ColumnSummariser.class)),
                "{\"path\":\"/outputs/search_events.csv\",\"group_by\":[\"success\"]}"))
                .contains("| Failure | 3 |");
    }

    @Test
    void searchEventsNeedsSomethingToLookFor() {
        run(fetchTool(), "{\"path\":\"/attachments/5.md\"}");

        assertThat(run(searchEventsTool(), "{\"path\":\"/outputs/events.xml\"}"))
                .startsWith("Error").contains("Give xpath, text, or both");
        assertThat(run(searchEventsTool(), "{\"path\":\"/attachments/5.md\",\"text\":\"x\"}"))
                .startsWith("Error");
        // Functions that read outside the event are refused.
        assertThat(run(searchEventsTool(), """
                {"path":"/outputs/events.xml","xpath":"doc('file:///etc/passwd')"}"""))
                .startsWith("Error");
    }

    @Test
    void fetchEventsLogsAViewEventNamingTheStreamsRead() {
        run(fetchTool(), "{\"path\":\"/attachments/5.md\"}");

        final ArgumentCaptor<ViewEventAction> action = ArgumentCaptor.forClass(ViewEventAction.class);
        Mockito.verify(eventLoggingService).log(Mockito.eq("AskStroomAi.viewData"), Mockito.contains("2 stream(s)"),
                action.capture());
        assertThat(action.getValue().getOutcome().getDescription()).contains("4 event(s)");
        assertThat(action.getValue().getObjects())
                .map(object -> ((OtherObject) object).getType() + " " + ((OtherObject) object).getId())
                .containsExactly("Stream 11", "Stream 12");
    }

    @Test
    void searchEventsAppliesJqToEachXPathValueParsedAsJson() {
        streams.put(13L, List.of(HEADER,
                "<Event><Data Name=\"message\" Value='{\"user\":{\"username\":\"alice\"},"
                + "\"to\":[{\"username\":\"bob\"}]}'/></Event>\n",
                "<Event><Data Name=\"message\" Value=\"not JSON at all\"/></Event>\n",
                "<Event><Data Name=\"message\" Value='{\"user\":{\"username\":\"carol\"}}'/></Event>\n",
                FOOTER));
        attach("/attachments/9.md", """
                | StreamId | EventId |
                | --- | --- |
                | 13 | 1 |
                | 13 | 2 |
                | 13 | 3 |
                """);
        run(fetchTool(), "{\"path\":\"/attachments/9.md\"}");

        final String result = run(searchEventsTool(), """
                {"path":"/outputs/events.xml","xpath":"//d:Data[@Name='message']/@Value",
                 "jq":".. | .username? // empty","column":"username"}""");

        assertThat(result)
                .contains("2 of 3 event(s) gave a jq result (1 XPath value(s) weren't JSON, so were left out)")
                .contains("Wrote 3 row(s)");
        assertThat(read("/outputs/search_events.csv")).isEqualTo("""
                StreamId,EventId,username\r
                13,1,alice\r
                13,1,bob\r
                13,3,carol\r
                """);
        // jq needs an XPath value to work on.
        assertThat(run(searchEventsTool(), """
                {"path":"/outputs/events.xml","jq":".","text":"alice"}"""))
                .startsWith("Error")
                .contains("Give xpath with jq");
        assertThat(run(searchEventsTool(), """
                {"path":"/outputs/events.xml","xpath":"//d:Data/@Value","jq":"env"}"""))
                .contains("the jq filter failed on 2 value(s)");
    }

    @Test
    void aPipelineFetchesAndSearchesEventsInOneCall() {
        final PipelineTool pipeline = new PipelineTool(workspace, new GrepTool(workspace), new JqTool(workspace),
                new XPathTool(workspace), new TableTool(workspace, Mockito.mock(ColumnSummariser.class)), fetchTool(),
                searchEventsTool(), Mockito.mock(CurrentResultsTool.class));

        final String result = run(pipeline, """
                {"steps":[
                  {"tool":"fetch_events","args":{"path":"/attachments/5.md"}},
                  {"tool":"search_events","args":{"xpath":"//d:Outcome/d:Success","column":"success"}},
                  {"tool":"table","args":{"group_by":["success"]}}]}""");

        assertThat(result)
                .contains("Step 1 (fetch_events): Wrote 4 event(s) from 2 stream(s)")
                .contains("Step 2 (search_events): Searched 4 event(s)")
                .contains("| Failure | 2 |")
                .contains("| Success | 2 |");
        // The intermediate files are gone.
        assertThat(workspace.list(chatId, WorkspacePath.parse("/outputs/")))
                .noneMatch(entry -> entry.path().path().contains("/pipeline/"));
    }

    @Test
    void fetchEventsWritesAStreamsRecordsToOutInsteadOfReturningThem() {
        // Seen: an agent asked five times for 100 records of a stream in a file, to count keys with grep; each time
        // they came back in the result, which the chat moved out of its context, and no file was written.
        final StreamReader streamReader = Mockito.mock(StreamReader.class);
        Mockito.when(streamReader.readRecords(73145L, 0, 2, null, FetchEventsTool.MAX_CHARS_TO_FILE))
                .thenReturn(new StreamReader.Records(List.of("<Event>1</Event>", "<Event>2</Event>"),
                        new StreamReader.Fetched("ACME", "Raw Events", null, true, 1000L, List.of(), List.of())));
        final FetchEventsTool tool = new FetchEventsTool(workspace, () -> store, () -> securityContext,
                new AiAuditLog(() -> eventLoggingService), streamReader);

        final String result = run(tool, "{\"stream_id\":73145,\"record_count\":2,\"out\":\"/outputs/sample.xml\"}");

        assertThat(read("/outputs/sample.xml")).isEqualTo("<Event>1</Event>\n<Event>2</Event>\n");
        assertThat(result)
                .contains("\"records_read\":2")
                .contains("\"out\":\"/outputs/sample.xml\"")
                .contains("\"total_records\":1000")
                .doesNotContain("<Event>1</Event>");
        // Without out, they come back as before, and nothing is written.
        Mockito.when(streamReader.readRecords(73145L, 0, 2, null, FetchEventsTool.DEFAULT_MAX_CHARS))
                .thenReturn(new StreamReader.Records(List.of("<Event>1</Event>"),
                        new StreamReader.Fetched("ACME", "Raw Events", null, true, 1000L, List.of(), List.of())));
        assertThat(run(tool, "{\"stream_id\":73145,\"record_count\":2}")).contains("<Event>1</Event>");
    }

    @Test
    void fetchEventsWritesAnEventsStreamsRecordsAsAnEventsFileSearchEventsReads() {
        // Seen in a UniFi OS chat: the streamId form joined Events records, each a document with its own XML
        // declaration, so search_events on the file failed with a raw SAX error.
        final StreamReader streamReader = Mockito.mock(StreamReader.class);
        final List<String> segments = streams.get(11L);
        final List<String> records = List.of(segments.get(0) + segments.get(2) + segments.get(4),
                segments.get(0) + segments.get(3) + segments.get(4));
        Mockito.when(streamReader.readRecords(11L, 1, 2, null, FetchEventsTool.MAX_CHARS_TO_FILE))
                .thenReturn(new StreamReader.Records(records,
                        new StreamReader.Fetched("ACME", "Events", null, true, 3L, List.of(), List.of())));
        final FetchEventsTool tool = new FetchEventsTool(workspace, () -> store, () -> securityContext,
                new AiAuditLog(() -> eventLoggingService), streamReader);

        final String result = run(tool, """
                {"stream_id":11,"first_record":1,"record_count":2,"out":"/outputs/stream.xml"}""");

        assertThat(result).contains("\"records_read\":2").contains("search_events");
        final String file = read("/outputs/stream.xml");
        // One declaration, the events file's own; record index 1 is EventId 2, as the table form numbers it.
        assertThat(file).startsWith("<?xml version=\"1.1\" encoding=\"UTF-8\"?>\n<stroom-events>\n")
                .contains("<stroom-event streamId=\"11\" eventId=\"2\"><Events xmlns=\"event-logging:3\">")
                .contains("<stroom-event streamId=\"11\" eventId=\"3\">")
                .doesNotContain("eventId=\"1\"")
                .endsWith("</stroom-events>\n");
        assertThat(file.split("<\\?xml", -1)).hasSize(2);
        assertThat(run(searchEventsTool(), """
                {"path":"/outputs/stream.xml","xpath":"//d:HostName","column":"host"}"""))
                .contains("Searched 2 event(s)");
        final String fromStream = read("/outputs/search_events.csv");
        assertThat(fromStream).isEqualTo("StreamId,EventId,host\r\n11,2,fw2\r\n11,3,fw1\r\n");
        // The same events fetched from a table have the same ids and values.
        run(fetchTool(), "{\"path\":\"/attachments/5.md\"}");
        run(searchEventsTool(), """
                {"path":"/outputs/events.xml","xpath":"//d:HostName","column":"host"}""");
        assertThat(read("/outputs/search_events.csv")).contains("11,2,fw2\r\n11,3,fw1\r\n");
    }

    @Test
    void searchEventsOnAFileThatIsNotAnEventsFileSaysSoPlainly() {
        // Records joined one after another, each with its own XML declaration, as fetch_events wrote an Events
        // stream's before: the parser's "processing instruction target matching [xX][mM][lL]" isn't shown.
        attach("/outputs/joined.xml", HEADER + event("fw1", "Logon", "Success", null) + FOOTER
                                      + HEADER + event("fw2", "Logon", "Success", null) + FOOTER);
        // One well-formed document, but not an events file.
        attach("/outputs/one.xml", HEADER + event("fw1", "Logon", "Success", null) + FOOTER);

        for (final String path : List.of("/outputs/joined.xml", "/outputs/one.xml", "/attachments/5.md")) {
            assertThat(run(searchEventsTool(), "{\"path\":\"" + path + "\",\"text\":\"fw1\"}"))
                    .startsWith("Error: This isn't a file fetch_events wrote for events")
                    .contains("Write the events with fetch_events")
                    .doesNotContain("processing instruction");
        }
    }

    @Test
    void fetchEventsWritesRawAndChildRecordsAsTheyAre() {
        final StreamReader streamReader = Mockito.mock(StreamReader.class);
        Mockito.when(streamReader.readRecords(11L, 0, 1, "Context", FetchEventsTool.MAX_CHARS_TO_FILE))
                .thenReturn(new StreamReader.Records(List.of("<?xml version=\"1.0\"?><Context/>"),
                        new StreamReader.Fetched("ACME", "Events", null, true, 1L, List.of(), List.of())));
        Mockito.when(streamReader.readRecords(11L, 0, 1, null, FetchEventsTool.MAX_CHARS_TO_FILE))
                .thenReturn(new StreamReader.Records(List.of("a,line,of,text"),
                        new StreamReader.Fetched("ACME", "Events", null, true, 1L, List.of(), List.of())));
        final FetchEventsTool tool = new FetchEventsTool(workspace, () -> store, () -> securityContext,
                new AiAuditLog(() -> eventLoggingService), streamReader);

        run(tool, """
                {"stream_id":11,"record_count":1,"child_type":"Context","out":"/outputs/context.xml"}""");
        run(tool, """
                {"stream_id":11,"record_count":1,"out":"/outputs/text.txt"}""");

        assertThat(read("/outputs/context.xml")).isEqualTo("<?xml version=\"1.0\"?><Context/>\n");
        assertThat(read("/outputs/text.txt")).isEqualTo("a,line,of,text\n");
    }

    private FetchEventsTool fetchTool() {
        return new FetchEventsTool(workspace, () -> store, () -> securityContext,
                new AiAuditLog(() -> eventLoggingService), Mockito.mock(StreamReader.class));
    }

    private Source source(final long streamId) throws IOException {
        final List<String> segments = streams.get(streamId);
        if (segments == null) {
            throw new DataException("Unable to find meta data");
        }
        final InputStreamProvider provider = Mockito.mock(InputStreamProvider.class);
        Mockito.when(provider.get()).thenAnswer(invocation -> new FakeSegmentInputStream(segments));
        final Source source = Mockito.mock(Source.class);
        Mockito.when(source.get(0)).thenReturn(provider);
        return source;
    }

    private static String event(final String host, final String action, final String outcome, final String reason) {
        return "<Event><EventSource><Device><HostName>" + host + "</HostName></Device></EventSource>"
               + "<EventDetail><Authenticate><Action>" + action + "</Action><Outcome><Success>" + outcome
               + "</Success>" + (reason == null
                ? ""
                : "<Reason>" + reason + "</Reason>")
               + "</Outcome></Authenticate></EventDetail></Event>\n";
    }

    private void attach(final String path, final String content) {
        workspaceStore.createFile(chatId, AiAttachmentType.WORKSPACE_FILE, path, null, content);
    }

    private String read(final String path) {
        try {
            return Files.readString(workspace.localFile(chatId, WorkspacePath.parse(path)));
        } catch (final IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    private String run(final StroomTool tool, final String json) {
        return tool.execute(new ToolCall("x", "t", json), ToolCalls.inChat(chatId, workspace)).text();
    }

    // search_events over files: its search of an index isn't used here.
    private SearchEventsTool searchEventsTool() {
        return new SearchEventsTool(workspace, Mockito.mock(IndexEvents.class));
    }

    /// A segmented stream held in memory: reads the included segments, or all of them if none are.
    private static class FakeSegmentInputStream extends SegmentInputStream {

        private final List<String> segments;
        private final Set<Long> included = new TreeSet<>();
        private byte[] bytes;
        private int position;

        FakeSegmentInputStream(final List<String> segments) {
            this.segments = segments;
        }

        @Override
        public long count() {
            return segments.size();
        }

        @Override
        public void include(final long segment) {
            included.add(segment);
        }

        @Override
        public void includeAll() {
            included.clear();
        }

        @Override
        public void exclude(final long segment) {
            included.remove(segment);
        }

        @Override
        public void excludeAll() {
            included.clear();
        }

        @Override
        public long size() {
            return bytes().length;
        }

        @Override
        public int read() {
            final byte[] all = bytes();
            return position < all.length
                    ? all[position++] & 0xFF
                    : -1;
        }

        private byte[] bytes() {
            if (bytes == null) {
                final List<String> parts = new ArrayList<>();
                for (int i = 0; i < segments.size(); i++) {
                    if (included.isEmpty() || included.contains((long) i)) {
                        parts.add(segments.get(i));
                    }
                }
                bytes = String.join("", parts).getBytes(StandardCharsets.UTF_8);
            }
            return bytes;
        }
    }
}
