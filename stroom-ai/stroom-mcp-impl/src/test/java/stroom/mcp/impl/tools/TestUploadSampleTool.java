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

package stroom.mcp.impl.tools;

import stroom.ai.impl.AiConfig;
import stroom.ai.impl.McpEndpointConfig;
import stroom.ai.impl.tools.StroomLinks;
import stroom.ai.impl.tools.ToolCallContext;
import stroom.ai.impl.tools.ToolCaller;
import stroom.ai.impl.tools.ToolName;
import stroom.ai.impl.tools.ToolResult;
import stroom.ai.impl.tools.ToolSession;
import stroom.ai.impl.tools.UserQuestions;
import stroom.ai.impl.workspace.ChatWorkspace;
import stroom.ai.impl.workspace.SessionWorkspace;
import stroom.ai.impl.workspace.WorkspaceException;
import stroom.ai.impl.workspace.WorkspacePath;
import stroom.config.common.UriFactory;
import stroom.docref.DocRef;
import stroom.feed.shared.FeedDoc;
import stroom.security.shared.AppPermission;
import stroom.util.shared.UserRef;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.mockito.ArgumentCaptor;
import org.mockito.Mockito;

import java.io.IOException;
import java.io.InputStream;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyMap;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;

/// upload_sample: sample text sent to a feed, and the commands that post the user's files.
class TestUploadSampleTool {

    private final FeedWorld feeds = new FeedWorld();
    private final FeedUploads feedUploads = Mockito.mock(FeedUploads.class);
    private final AiConfig aiConfig = Mockito.mock(AiConfig.class);
    private final UriFactory uriFactory = Mockito.mock(UriFactory.class);
    private final List<byte[]> sent = new ArrayList<>();
    @TempDir
    private Path tempDir;
    private SampleUploads sampleUploads;
    private UploadSampleTool tool;

    @BeforeEach
    void setUp() throws IOException {
        // Held in the database (MySQL, the test database).
        sampleUploads = SampleUploadsDb.emptied().uploads(() -> aiConfig, "node1", () -> 1_000_000L);
        tool = new UploadSampleTool(feeds.buildFeeds, feeds.world.guard(), feeds.world.records(), feeds.plan,
                feedUploads, sampleUploads, feeds.securityContext, () -> aiConfig, () -> uriFactory);
        Mockito.when(aiConfig.getMcpEndpoint()).thenReturn(new McpEndpointConfig());
        Mockito.when(feeds.securityContext.hasAppPermission(any(AppPermission.class))).thenReturn(true);
        Mockito.when(feeds.securityContext.getUserRef()).thenReturn(UserRef.builder().uuid("alice").build());
        Mockito.when(uriFactory.publicUri(anyString())).thenAnswer(inv ->
                URI.create("https://stroom.example" + inv.getArgument(0)));
        Mockito.when(feedUploads.send(anyString(), anyString(), anyMap(), anyString(), any(InputStream.class),
                anyLong())).thenAnswer(inv -> {
                    final byte[] data = inv.<InputStream>getArgument(4).readAllBytes();
                    sent.add(data);
                    return new FeedUploads.Sent("receipt-1", 77L, data.length);
                });
    }

    @Test
    void pastedTextGoesToTheBuildsFeedAsTheUser() {
        final DocRef feed = feeds.buildFeed("acme", "ACME-EVENTS");

        final Map<String, Object> result = json(call("{\"feed\": \"ACME-EVENTS\", \"sample\": \"a=1 b=2\\n\", "
                                                     + "\"headers\": {\"MyHost\": \"ws01\"}}"));

        assertThat(result).containsEntry("feed", "ACME-EVENTS").containsEntry("receipt_id", "receipt-1")
                .containsEntry("stream_id", 77).containsEntry("bytes", 8).containsKey("next");
        assertThat(String.valueOf(result.get("hint"))).startsWith("One stream per sample file");
        assertThat(new String(sent.getFirst(), StandardCharsets.UTF_8)).isEqualTo("a=1 b=2\n");
        assertThat(receipt()).isEqualTo(Map.of("Type", "Raw Events", "MyHost", "ws01"));
        // Kept as the build's upload: promotion's tidy-up takes it for a sample, and no other uploaded stream.
        assertThat(feeds.world.records().entry("acme", feed.getUuid()).get(BuildRecords.UPLOADED_STREAMS))
                .isEqualTo(List.of(77));
    }

    @Test
    void aStreamNotVisibleYetIsSaidSo() {
        feeds.buildFeed("acme", "ACME-EVENTS");
        Mockito.when(feedUploads.send(anyString(), anyString(), anyMap(), anyString(), any(InputStream.class),
                anyLong())).thenReturn(new FeedUploads.Sent("receipt-1", null, 3));

        final Map<String, Object> result = json(call("{\"feed\": \"ACME-EVENTS\", \"sample\": \"a=1\"}"));

        // A null stream_id is left out, as every build tool's JSON leaves nulls out.
        assertThat(result).containsEntry("receipt_id", "receipt-1").doesNotContainKey("stream_id")
                .doesNotContainKey("bytes");
        assertThat(String.valueOf(result.get("hint"))).contains("check stream_meta feeds=['ACME-EVENTS'] shortly");
    }

    @Test
    void onceAFeedHasHadCommandsTextSamplesAreRefused() {
        // Where the terminal command fails, the agent may otherwise upload a few records of each file as text.
        feeds.buildFeed("fortios", "FORTIOS-FIREWALL-V1.0");
        json(call("{\"feed\": \"FORTIOS-FIREWALL-V1.0\", \"files\": [\"001_1.json\"]}"));

        final ToolResult refused = call("{\"feed\": \"FORTIOS-FIREWALL-V1.0\", \"sample\": \"[{\\\"a\\\": 1}]\"}");

        assertThat(refused.text()).contains("samples are files on the user's disk").contains("exactly as given");
        assertThat(sent).isEmpty();
    }

    @Test
    void aReferenceSampleAppliesFromLongAgoUnlessToldOtherwise() {
        // A directory uploaded without an effective time would take effect when it arrived, after the event samples,
        // whose lookups would then find nothing.
        feeds.buildFeed("acme", "ACME-USERS");
        feeds.buildFeed("acme", "ACME");

        call("{\"feed\": \"ACME-USERS\", \"sample\": \"user,name\\nalice,Alice\\n\", \"stream_type\": "
             + "\"Raw Reference\"}");
        assertThat(receipt()).containsEntry("EffectiveTime", "2000-01-01T00:00:00.000Z");
        call("{\"feed\": \"ACME-USERS\", \"sample\": \"user,name\\nalice,Alice\\n\", \"stream_type\": "
             + "\"Raw Reference\", \"effective_time\": \"2026-01-01T00:00:00.000Z\"}");
        assertThat(receipt()).containsEntry("EffectiveTime", "2026-01-01T00:00:00.000Z");
        call("{\"feed\": \"ACME\", \"sample\": \"a,b\\n1,2\\n\"}");
        assertThat(receipt()).doesNotContainKey("EffectiveTime");

        final Map<String, Object> files = json(call("{\"feed\": \"ACME-USERS\", \"files\": [\"users.csv\"], "
                                                    + "\"stream_type\": \"Raw Reference\"}"));
        final SampleUploads.Pending pending = waitingFor(files, "users.csv");
        assertThat(pending.headers()).isEqualTo(Map.of("EffectiveTime", "2000-01-01T00:00:00.000Z"));
        assertThat(pending.streamType()).isEqualTo("Raw Reference");
    }

    @Test
    void eachFileGetsACommandForTheUsersTerminalAndWaitsForIt() {
        final DocRef feed = feeds.buildFeed("fortios", "FORTIOS-EVENTS-V1.0");

        final Map<String, Object> result = json(call("{\"feed\": \"FORTIOS-EVENTS-V1.0\", \"files\": "
                                                     + "[\"sample-data/fortios/001_1.json\", \"002.json\"]}"));

        assertThat(result).containsEntry("feed", "FORTIOS-EVENTS-V1.0").containsEntry("expires_in_minutes", 15)
                .containsEntry("max_mb", 100);
        @SuppressWarnings("unchecked") final List<Map<String, String>> commands =
                (List<Map<String, String>>) result.get("commands");
        assertThat(commands).extracting(command -> command.get("file"))
                .containsExactly("sample-data/fortios/001_1.json", "002.json");
        assertThat(commands.getFirst().get("bash")).matches("curl -sS --fail-with-body -H \"Authorization: Bearer "
                                                            + "\\$STROOM_API_KEY\" -H 'Content-Type: "
                                                            + "application/octet-stream' --data-binary "
                                                            + "'@sample-data/fortios/001_1.json' "
                                                            + "'https://stroom.example/mcp/upload/[A-Za-z0-9_-]{12}"
                                                            + "\\?file=sample-data%2Ffortios%2F001_1.json'");
        final String hint = String.valueOf(result.get("hint"));
        assertThat(hint).contains("STROOM_API_KEY").contains("never ask for the key in the chat")
                .contains("build_status build=fortios").contains("The commands last 15 minute(s), each file once");
        // Nothing is sent now; the files wait for the user's terminal, as this user, for this feed.
        assertThat(sent).isEmpty();
        final SampleUploads.Pending pending = waitingFor(result, "002.json");
        assertThat(pending.feed()).isEqualTo("FORTIOS-EVENTS-V1.0");
        assertThat(pending.feedUuid()).isEqualTo(feed.getUuid());
        assertThat(pending.build()).isEqualTo("fortios");
        // Kept in the build's record: text isn't taken for the feed from now on.
        assertThat(feeds.world.records().entry("fortios", feed.getUuid()).get(BuildFeeds.SAMPLE_FILES))
                .isEqualTo(true);
    }

    @Test
    void filesWithoutTheMcpEndpointAreTheUsersToUploadInStroom() {
        feeds.buildFeed("fortios", "FORTIOS-EVENTS-V1.0");
        Mockito.when(aiConfig.getMcpEndpoint()).thenReturn(new McpEndpointConfig(false, null, null, null,
                null, null));

        assertThat(call("{\"feed\": \"FORTIOS-EVENTS-V1.0\", \"files\": [\"a.json\"]}").text())
                .contains("(/mcp/upload), which is turned off: the user uploads the files in Stroom instead")
                .contains("its Data tab, Upload");

        Mockito.when(aiConfig.getMcpEndpoint()).thenReturn(new McpEndpointConfig());
        Mockito.when(feeds.securityContext.hasAppPermission(AppPermission.USE_MCP_TOOLS)).thenReturn(false);
        assertThat(call("{\"feed\": \"FORTIOS-EVENTS-V1.0\", \"files\": [\"a.json\"]}").text())
                .contains("needs the 'Use MCP Tools' permission");
    }

    @Test
    void withoutImportDataNothingIsSent() {
        feeds.buildFeed("acme", "ACME");
        Mockito.when(feeds.securityContext.hasAppPermission(AppPermission.IMPORT_DATA_PERMISSION)).thenReturn(false);

        assertThat(call("{\"feed\": \"ACME\", \"sample\": \"a=1\"}").text())
                .isEqualTo("Sending data to feed ACME needs the '"
                           + AppPermission.IMPORT_DATA_PERMISSION.getDisplayValue() + "' permission, which the user "
                           + "doesn't have: ask an administrator for it.");
        assertThat(sent).isEmpty();
    }

    @Test
    void samplesGoOnlyToTheToolsOwnFeeds() {
        feeds.feedAt("System/Feeds", "PROD-FEED", "p1");

        assertThat(call("{\"feed\": \"PROD-FEED\", \"sample\": \"a=1\"}").text())
                .contains("was not created by this server");
        assertThat(call("{\"feed\": \"NO-SUCH-FEED\", \"sample\": \"a=1\"}").text())
                .startsWith("No feed named 'NO-SUCH-FEED' in this Stroom. If the user named it, they may mean a "
                            + "different Stroom cluster");
        assertThat(sent).isEmpty();
    }

    @Test
    void samplesGoToABuildOnAnExistingFeedOnlyThroughAFeedMadeForTheUsersFiles() {
        // The test feed the server makes for the Events (output_for) takes no samples either.
        final DocRef testFeed = feeds.buildFeed("bb", "VPN-GATEWAY-MCP-TEST");
        feeds.world.records().update("bb", testFeed, entry -> entry.put(BuildFeeds.OUTPUT_FOR, List.of("VPN-GATEWAY")));
        feeds.facts.sources = List.of("VPN-GATEWAY");

        assertThat(call("{\"feed\": \"VPN-GATEWAY-MCP-TEST\", \"sample\": \"a=1\"}").text())
                .contains("wasn't made for sample files the user chose instead: upload nothing");

        feeds.world.records().update("bb", testFeed, entry -> entry.put(BuildFeeds.USER_SAMPLES,
                List.of("samples/vpn_1.csv")));
        assertThat(json(call("{\"feed\": \"VPN-GATEWAY-MCP-TEST\", \"sample\": \"a=1\"}"))).containsEntry("stream_id",
                77);
    }

    @Test
    void aPathOrNothingIsRefusedWithWhatToGive() {
        feeds.buildFeed("acme", "FEED");

        assertThat(call("{\"feed\": \"FEED\", \"sample\": \"c:\\\\Users\\\\x\\\\001_1.json\"}").text())
                .contains("read the file and pass its text");
        assertThat(call("{\"feed\": \"FEED\"}").text()).isEqualTo("Give files (the sample files' paths on the "
                                                                  + "user's disk), sample (only text the user "
                                                                  + "pasted into the chat) or workspace_file (a file "
                                                                  + "in this session's workspace)");
        assertThat(sent).isEmpty();
    }

    @Test
    void aFileInTheSessionsWorkspaceIsSentReadByTheServer() throws IOException {
        // A sample the agent has in its workspace is sent without its text passing through the model, over /mcp as
        // in a chat.
        feeds.buildFeed("acme", "ACME-EVENTS");
        final ChatWorkspace chats = workspaceHolding("/outputs/acme/sample.log", "a=1 b=2\na=3 b=4\n");

        final Map<String, Object> result = json(call("{\"feed\": \"ACME-EVENTS\", \"workspace_file\": "
                                                     + "\"/outputs/acme/sample.log\"}", chats));

        assertThat(result).containsEntry("stream_id", 77).containsEntry("bytes", 16);
        assertThat(new String(sent.getFirst(), StandardCharsets.UTF_8)).isEqualTo("a=1 b=2\na=3 b=4\n");
        final ArgumentCaptor<String> name = ArgumentCaptor.forClass(String.class);
        final ArgumentCaptor<Long> limit = ArgumentCaptor.forClass(Long.class);
        Mockito.verify(feedUploads).send(eq("ACME-EVENTS"), eq("Raw Events"), anyMap(), name.capture(),
                any(InputStream.class), limit.capture());
        assertThat(name.getValue()).isEqualTo("sample.log");
        assertThat(limit.getValue()).isEqualTo(sampleUploads.maxBytes());
    }

    @Test
    void aWorkspaceFileHasTheSampleTextsChecks() throws IOException {
        feeds.buildFeed("acme", "FEED");
        final ChatWorkspace chats = workspaceHolding("/outputs/escaped.log", "a=1 b=2\\na=3 b=4\\na=5 b=6");

        assertThat(call("{\"feed\": \"FEED\", \"workspace_file\": \"/outputs/escaped.log\"}", chats).text())
                .contains("workspace_file looks escaped twice");
        Mockito.doReturn(sampleUploads.maxBytes() + 1).when(chats).size(eq(1), any());
        assertThat(call("{\"feed\": \"FEED\", \"workspace_file\": \"/outputs/escaped.log\"}", chats).text())
                .contains("over the " + sampleUploads.maxMb() + " MB a sample may be");
        assertThat(sent).isEmpty();
    }

    @Test
    void aWorkspaceFileIsRefusedForAFeedWhoseSamplesAreTheUsersFiles() throws IOException {
        feeds.buildFeed("fortios", "FORTIOS-FIREWALL-V1.0");
        json(call("{\"feed\": \"FORTIOS-FIREWALL-V1.0\", \"files\": [\"001_1.json\"]}"));
        final ChatWorkspace chats = workspaceHolding("/outputs/a.json", "[{\"a\": 1}]");

        assertThat(call("{\"feed\": \"FORTIOS-FIREWALL-V1.0\", \"workspace_file\": \"/outputs/a.json\"}",
                chats).text()).contains("samples are files on the user's disk");
        assertThat(sent).isEmpty();
    }

    @Test
    void aWorkspaceFileOutsideTheSessionsWorkspaceIsRefused() throws IOException {
        feeds.buildFeed("acme", "FEED");
        final ChatWorkspace chats = workspaceHolding("/outputs/a.log", "a=1\n");

        assertThat(call("{\"feed\": \"FEED\", \"workspace_file\": \"/outputs/../../etc/passwd\"}", chats).text())
                .startsWith("workspace_file '/outputs/../../etc/passwd' isn't a path in this session's workspace");
        assertThat(call("{\"feed\": \"FEED\", \"workspace_file\": \"/memories/notes.md\"}", chats).text())
                .startsWith("workspace_file is a file in /outputs/ or /attachments/");
        assertThat(call("{\"feed\": \"FEED\", \"workspace_file\": \"/outputs\"}", chats).text())
                .startsWith("workspace_file is a file in /outputs/ or /attachments/");
        assertThat(call("{\"feed\": \"FEED\", \"workspace_file\": \"/outputs/a.log\", \"sample\": \"a=1\"}",
                chats).text()).startsWith("Give workspace_file alone");
        assertThat(call("{\"feed\": \"FEED\", \"workspace_file\": \"/outputs/a.log\"}").text())
                .as("a session with no workspace").startsWith("workspace_file reads a file in this session's "
                                                              + "workspace, which it has none of");
        Mockito.verify(chats, Mockito.never()).localFile(anyInt(), Mockito.argThat(path ->
                !"/outputs/a.log".equals(path.path())));
        assertThat(sent).isEmpty();
    }

    // A workspace holding one file, its other paths missing.
    private ChatWorkspace workspaceHolding(final String path, final String text) throws IOException {
        final Path file = Files.createTempFile(tempDir, "sample", ".txt");
        Files.writeString(file, text, StandardCharsets.UTF_8);
        final ChatWorkspace chats = Mockito.mock(ChatWorkspace.class);
        Mockito.when(chats.size(eq(1), any())).thenThrow(new WorkspaceException("No such file"));
        Mockito.when(chats.localFile(eq(1), any())).thenThrow(new WorkspaceException("No such file"));
        Mockito.doReturn(Files.size(file)).when(chats).size(1, WorkspacePath.parse(path));
        Mockito.doReturn(file).when(chats).localFile(1, WorkspacePath.parse(path));
        return chats;
    }

    @Test
    void aSampleEscapedTwiceIsRefusedAndNotStored() {
        // Stored as given, it would read as one record everywhere but the draft, which repaired it.
        feeds.buildFeed("acme", "FEED");

        assertThat(call("{\"feed\": \"FEED\", \"sample\": \"a=1 b=2\\\\na=3 b=4\\\\na=5 b=6\"}").text())
                .contains("sample looks escaped twice", "Send the text with real line breaks",
                        "upload_sample files=[its path]");
        assertThat(sent).isEmpty();
    }

    @Test
    void theFeedSaysHowTheUserSendsAFileThemselves() {
        final String said = UploadSampleTool.sentByUser(StroomLinks.absolute("https://stroom.example"),
                new DocRef(FeedDoc.TYPE, "f1", "FORTIOS-EVENTS-V1.0"));

        assertThat(said).startsWith("Next: upload_sample feed=FORTIOS-EVENTS-V1.0 files=[their paths]");
        // Otherwise the user's curl, token placeholder and all, may be run from the agent's terminal.
        assertThat(said).doesNotContain("curl").doesNotContain("Bearer")
                .contains("Never send files to Stroom's datafeed yourself")
                .contains("docType=Feed&docUuid=f1").contains("stream_meta feeds=['FORTIOS-EVENTS-V1.0']");
    }

    @Test
    void itIsAWriteApprovedAsAWhole() {
        assertThat(tool.isReadOnly()).isFalse();
        assertThat(tool.confirmsItself()).isFalse();
        assertThat(tool.category().name()).isEqualTo("PROCESSING");
    }

    // The upload waiting for the file, as the servlet takes it with the id in the commands' URL.
    @SuppressWarnings("unchecked")
    private SampleUploads.Pending waitingFor(final Map<String, Object> result, final String file) {
        final String bash = ((List<Map<String, String>>) result.get("commands")).getFirst().get("bash");
        final Matcher id = Pattern.compile("/mcp/upload/([^?]+)\\?").matcher(bash);
        assertThat(id.find()).isTrue();
        return sampleUploads.claim(id.group(1), "alice", file).orElseThrow().pending();
    }

    @SuppressWarnings("unchecked")
    private Map<String, String> receipt() {
        final ArgumentCaptor<Map<String, String>> receipt = ArgumentCaptor.forClass(Map.class);
        Mockito.verify(feedUploads, Mockito.atLeastOnce()).send(anyString(), anyString(), receipt.capture(),
                eq("sample"), any(InputStream.class), anyLong());
        return receipt.getValue();
    }

    private ToolResult call(final String arguments) {
        return ShownFirst.execute(tool, BuildToolCalls.call(ToolName.UPLOAD_SAMPLE.id(), arguments),
                BuildToolCalls.context());
    }

    // A call over /mcp in a session with a workspace.
    private ToolResult call(final String arguments, final ChatWorkspace chats) {
        return ShownFirst.execute(tool, BuildToolCalls.call(ToolName.UPLOAD_SAMPLE.id(), arguments),
                ToolCallContext.builder(new ToolSession(ToolSession.Kind.MCP, "mcp-session-1",
                                new ToolCaller(ToolCaller.Kind.EXTERNAL_CLIENT, "A test client")))
                        .userQuestions(UserQuestions.NONE)
                        .workspace(new SessionWorkspace(chats, 1))
                        .build());
    }

    private static Map<String, Object> json(final ToolResult result) {
        assertThat(result.isError()).as(result.text()).isFalse();
        return BuildToolCalls.json(result.text());
    }
}
