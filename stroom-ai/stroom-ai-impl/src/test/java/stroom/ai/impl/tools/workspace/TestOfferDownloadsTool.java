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
import stroom.ai.impl.FakeTabWorkspace;
import stroom.ai.impl.downloads.AiDownloads;
import stroom.ai.impl.downloads.DownloadFile;
import stroom.ai.impl.downloads.DownloadKind;
import stroom.ai.impl.downloads.DownloadOffer;
import stroom.ai.impl.tools.ToolCallContext;
import stroom.ai.impl.tools.ToolCaller;
import stroom.ai.impl.tools.ToolCalls;
import stroom.ai.impl.tools.ToolDefinition;
import stroom.ai.impl.tools.ToolDescription;
import stroom.ai.impl.tools.ToolName;
import stroom.ai.impl.tools.ToolResult;
import stroom.ai.impl.tools.ToolSession;
import stroom.ai.impl.workspace.SessionWorkspace;
import stroom.ai.impl.workspace.SourceDocAccess;
import stroom.ai.impl.workspace.WorkspacePath;
import stroom.ai.shared.AiDownloadMarkers;
import stroom.config.common.UriFactory;
import stroom.resource.api.ResourceStore;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.mockito.Mockito;

import java.net.URI;
import java.nio.file.Path;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/// offer_downloads: the marker to place in the reply (the offer kept with the result, for the chat to show as
/// cards), what each file downloads as, and its arguments' guards.
class TestOfferDownloadsTool {

    private static final int CHAT = 1;

    @TempDir
    Path tempDir;

    private FakeTabWorkspace files;
    private OfferDownloadsTool tool;

    @BeforeEach
    void setUp() {
        files = new FakeTabWorkspace(tempDir);
        files.workspace().write(CHAT, WorkspacePath.parse("/outputs/queries/q.md"),
                "| host | count |\n| --- | --- |\n| fw1 | 42 |\n", null);
        files.workspace().write(CHAT, WorkspacePath.parse("/outputs/findings.md"), "# Findings\n\nAll quiet.\n",
                null);
        final AiService aiService = Mockito.mock(AiService.class);
        Mockito.when(aiService.getMessages(CHAT)).thenReturn(List.of());
        final UriFactory uriFactory = Mockito.mock(UriFactory.class);
        Mockito.when(uriFactory.uiUri("")).thenReturn(URI.create("https://stroom.example.com/"));
        tool = new OfferDownloadsTool(files.workspace(), new AiDownloads(files.workspace(), aiService,
                Mockito.mock(SourceDocAccess.class), () -> uriFactory, () -> Mockito.mock(ResourceStore.class)));
    }

    @Test
    void theFilesAreOfferedAsAMarkerForTheReplyTheOfferKeptWithTheResult() {
        final ToolResult result = call("{\"files\": [{\"path\": \"/outputs/queries/q.md\", \"name\": \"Event "
                                       + "counts\"}, {\"path\": \"/outputs/findings.md\", \"name\": \"Findings\"}],"
                                       + " \"bundle_name\": \"Review\"}");

        final DownloadOffer offer = result.downloads();
        assertThat(offer).isNotNull();
        assertThat(offer.chatId()).isEqualTo(CHAT);
        assertThat(offer.names()).containsExactly("Event counts.csv", "Findings.md");
        assertThat(result.text())
                .isEqualTo("Put " + AiDownloadMarkers.marker(offer.id()) + OfferDownloadsTool.PLACE_MARKER
                           + "\n\nOffered:"
                           + "\n- Event counts.csv: table, 1 row(s), 20B (from /outputs/queries/q.md)"
                           + "\n- Findings.md: document, 1 section(s), 23B (from /outputs/findings.md)"
                           + "\nDownload all gives them as Review.zip.");
        assertThat(result.isError()).isFalse();
    }

    @Test
    void badArgumentsAreRefusedAsErrorsTheAgentCanActOn() {
        assertThat(call("{}").text()).startsWith("Error: files lists the files to offer");
        assertThat(call("{\"files\": [42]}").text()).startsWith("Error: Each of files is");
        assertThat(call("{\"files\": [{\"path\": \"/attachments/a.csv\", \"name\": \"x\"}]}").text())
                .isEqualTo("Error: /attachments/a.csv is not a file in /outputs/: only files in /outputs/ can be "
                           + "offered for download.");
        assertThat(call("{\"files\": [{\"path\": \"/outputs/../tabs/a.csv\", \"name\": \"x\"}]}").text())
                .startsWith("Error: '/outputs/../tabs/a.csv' is not a valid workspace path.");
        assertThat(call("{\"files\": [{\"path\": \"/outputs/findings.md\", \"name\": \"x\", \"as\": \"table\"}]}")
                .text()).startsWith("Error: /outputs/findings.md is not a table");
        assertThat(call("{\"files\": [{\"path\": \"/outputs/findings.md\", \"name\": \"x\"}]}").downloads())
                .isNotNull();
    }

    @Test
    void itIsOfferedOverMcpTooButNeedsAWorkspace() {
        assertThat(tool.isChatOnly()).isFalse();
        assertThat(tool.isReadOnly()).isTrue();
        assertThat(tool.readsUntrustedContent()).isFalse();
        assertThat(tool.execute(ToolCalls.call(ToolName.OFFER_DOWNLOADS.id(), "{\"files\": []}"),
                ToolCalls.outsideChat()).text()).contains("only");
    }

    @Test
    void overMcpTheOfferIsMadeInTheSessionsWorkspaceAndTheFilesAreSaidToBeAttached() {
        final ToolCallContext mcp = ToolCallContext.builder(new ToolSession(ToolSession.Kind.MCP, "mcp-session-1",
                        new ToolCaller(ToolCaller.Kind.EXTERNAL_CLIENT, "A test client")))
                .workspace(new SessionWorkspace(files.workspace(), CHAT))
                .build();
        final ToolResult result = tool.execute(ToolCalls.call(ToolName.OFFER_DOWNLOADS.id(), "{\"files\": [{\"path\": "
                                                              + "\"/outputs/queries/q.md\", \"name\": \"Event "
                                                              + "counts\"}, {\"path\": \"/outputs/findings.md\", "
                                                              + "\"name\": \"Findings\"}]}"), mcp);

        final DownloadOffer offer = result.downloads();
        assertThat(offer).isNotNull();
        // The hidden chat holding the session's workspace.
        assertThat(offer.chatId()).isEqualTo(CHAT);
        assertThat(result.text())
                .isEqualTo("Offered: each file is attached to this result as a resource link, which the client "
                           + "reads whole (resources/read), as it downloads. Don't repeat their content in your "
                           + "reply."
                           + "\n- Event counts.csv: table, 1 row(s), 20B (from /outputs/queries/q.md)"
                           + "\n- Findings.md: document, 1 section(s), 23B (from /outputs/findings.md)")
                .doesNotContain("[downloads:", "zip");
    }

    @Test
    void aFileTooLargeToReadWholeIsSaidNotToBeAttached() {
        final DownloadFile large = new DownloadFile("/outputs/all.csv", "All.csv", DownloadKind.TABLE,
                25L * 1024 * 1024, 3L, null, "h", null);
        assertThat(OfferDownloadsTool.resultForClient(new DownloadOffer("0123456789ab", CHAT, null, List.of(large))))
                .endsWith("\n- All.csv: table, 3 row(s), 25M (from /outputs/all.csv): not attached, All.csv is too "
                          + "large to be read whole (25M as it downloads; at most 20M).");
    }

    @Test
    void theChatSeesTheMarkerAndTheZipAnMcpClientNeither() {
        final ToolDefinition definition = tool.definition();
        assertThat(definition.description()).isEqualTo(ToolDescription.forChat(definition.about()));
        assertThat(definition.description())
                .startsWith("Offers files in /outputs/ to the user to download: gives a [downloads:<id>] line to "
                            + "put in your reply, where the chat shows a card per file with a download button (and "
                            + "Download all, a zip, for two or more). A table (a .csv or .tsv file");
        final ToolDefinition general = definition.general();
        assertThat(general.description())
                .startsWith("Offers files to the user to download. A table (a .csv or .tsv file")
                .doesNotContain("[downloads:", "zip", "card");
        assertThat(general.parameters().properties()).containsOnlyKeys("files");
        assertThat(definition.parameters().properties()).containsOnlyKeys("files", "bundle_name");
    }

    private ToolResult call(final String arguments) {
        return tool.execute(ToolCalls.call(ToolName.OFFER_DOWNLOADS.id(), arguments), ToolCalls.inChat(CHAT,
                files.workspace()));
    }
}
