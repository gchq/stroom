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


package stroom.ai.impl.downloads;

import stroom.ai.api.AiService;
import stroom.ai.impl.ToolResultRecord;
import stroom.ai.impl.downloads.AiDownloads.Download;
import stroom.ai.impl.downloads.AiDownloads.Requested;
import stroom.ai.impl.workspace.ChatWorkspace;
import stroom.ai.impl.workspace.SourceDocAccess;
import stroom.ai.impl.workspace.SourceDocAccess.Access;
import stroom.ai.impl.workspace.WorkspaceException;
import stroom.ai.impl.workspace.WorkspacePath;
import stroom.ai.shared.AiChatMessage;
import stroom.ai.shared.AiMessageType;
import stroom.ai.shared.DownloadAiFilesRequest;
import stroom.config.common.UriFactory;
import stroom.docref.DocRef;
import stroom.resource.api.ResourceStore;
import stroom.util.json.JsonUtil;
import stroom.util.shared.ResourceKey;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.ArgumentMatchers;
import org.mockito.Mockito;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class TestAiDownloads {

    private static final int CHAT = 7;
    private static final int OTHER_CHAT = 8;
    private static final String QUERY = "/outputs/queries/query-1.md";
    private static final String FINDINGS = "/outputs/findings.md";
    private static final String SOURCE_UUID = "11111111-2222-3333-4444-555555555555";

    @TempDir
    Path tempDir;

    private final ChatWorkspace workspace = Mockito.mock(ChatWorkspace.class);
    private final AiService aiService = Mockito.mock(AiService.class);
    private final SourceDocAccess sourceDocAccess = Mockito.mock(SourceDocAccess.class);
    private final UriFactory uriFactory = Mockito.mock(UriFactory.class);
    private final Map<String, Path> files = new HashMap<>();
    private final Map<String, String> sources = new HashMap<>();
    private final Map<Integer, List<AiChatMessage>> messages = new HashMap<>();
    private TempResourceStore resourceStore;
    private AiDownloads downloads;

    @BeforeEach
    void setUp() throws IOException {
        resourceStore = new TempResourceStore(Files.createDirectories(tempDir.resolve("resources")));
        downloads = new AiDownloads(workspace, aiService, sourceDocAccess, () -> uriFactory, () -> resourceStore);
        Mockito.when(uriFactory.uiUri("")).thenReturn(URI.create("https://stroom.example.com"));
        Mockito.when(aiService.getMessages(ArgumentMatchers.anyInt())).thenAnswer(invocation ->
                messages.getOrDefault(invocation.<Integer>getArgument(0), List.of()));
        Mockito.when(workspace.localFile(ArgumentMatchers.anyInt(), ArgumentMatchers.any(WorkspacePath.class)))
                .thenAnswer(invocation -> {
                    final WorkspacePath path = invocation.getArgument(1);
                    final Path file = files.get(path.path());
                    if (file == null) {
                        throw new WorkspaceException("There is no file " + path + ".");
                    }
                    return file;
                });
        Mockito.when(workspace.find(ArgumentMatchers.anyInt(), ArgumentMatchers.any(WorkspacePath.class)))
                .thenAnswer(invocation -> {
                    final WorkspacePath path = invocation.getArgument(1);
                    return files.containsKey(path.path())
                            ? Optional.of(1)
                            : Optional.empty();
                });
        Mockito.when(workspace.sourceDocUuid(ArgumentMatchers.anyInt(), ArgumentMatchers.any(WorkspacePath.class)))
                .thenAnswer(invocation -> sources.get(invocation.<WorkspacePath>getArgument(1).path()));
        Mockito.when(sourceDocAccess.access(ArgumentMatchers.anyString())).thenReturn(Access.ALLOWED);
        Mockito.when(sourceDocAccess.find(SOURCE_UUID)).thenReturn(Optional.of(
                new DocRef("Index", SOURCE_UUID, "ACME-EVENTS")));

        file(QUERY, """
                | host | count |
                | --- | --- |
                | fw1, east | 42 |
                | fw2 | 7 |
                """);
        sources.put(QUERY, SOURCE_UUID);
        file(FINDINGS, """
                # Findings

                The counts by host are in /outputs/queries/query-1.md.

                ## Next
                """);
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "/attachments/a.csv",
            "/tabs/results/a.md",
            "/documents/xslt.md",
            "/memories/notes.md",
            "/outputs/../attachments/a.csv",
            "/outputs/./a.csv",
            "/outputs/%2e%2e/a.csv",
            "/outputs\\..\\a.csv",
            "/outputs/",
            "/outputs",
            "/",
            "/etc/passwd",
            "/outputs/a․csv"})
    void onlyAFileInOutputsMayBeOffered(final String path) {
        assertThatThrownBy(() -> downloads.offer(CHAT, List.of(new Requested(path, "x", null)), null))
                .isInstanceOf(WorkspaceException.class);
    }

    @Test
    void aFileThatIsntThereIsntOffered() {
        assertThatThrownBy(() -> downloads.offer(CHAT, List.of(new Requested("/outputs/none.md", "x", null)),
                null))
                .isInstanceOf(WorkspaceException.class)
                .hasMessageContaining("There is no file /outputs/none.md");
    }

    @Test
    void anOfferHoldsOneToTwentyFilesEachOnce() {
        assertThatThrownBy(() -> downloads.offer(CHAT, List.of(), null))
                .hasMessageContaining("1 to 20");
        assertThatThrownBy(() -> downloads.offer(CHAT, Collections.nCopies(21,
                new Requested(QUERY, "x", null)), null))
                .hasMessageContaining("1 to 20");
        assertThatThrownBy(() -> downloads.offer(CHAT, List.of(new Requested(QUERY, "a", null),
                new Requested("outputs/queries/query-1.md", "b", null)), null))
                .hasMessageContaining("listed twice");
    }

    @Test
    void anOfferRecordsWhatEachFileDownloadsAs() {
        final DownloadOffer offer = offer();

        assertThat(offer.id()).matches("[0-9a-f]{12}");
        assertThat(offer.chatId()).isEqualTo(CHAT);
        assertThat(offer.bundleName()).isEqualTo(DownloadOffer.DEFAULT_BUNDLE_NAME);
        final DownloadFile table = offer.files().get(0);
        assertThat(table.path()).isEqualTo(QUERY);
        assertThat(table.name()).isEqualTo("Event counts by host.csv");
        assertThat(table.kind()).isEqualTo(DownloadKind.TABLE);
        assertThat(table.rows()).isEqualTo(2);
        assertThat(table.sections()).isNull();
        assertThat(table.sizeBytes()).isEqualTo("host,count\r\n\"fw1, east\",42\r\nfw2,7\r\n".length());
        assertThat(table.hash()).isEqualTo(DownloadConversion.hash(files.get(QUERY)));
        assertThat(table.sources()).containsExactly(new DownloadSource(SOURCE_UUID, "Index", "ACME-EVENTS"));
        final DownloadFile findings = offer.files().get(1);
        assertThat(findings.name()).isEqualTo("Findings.md");
        assertThat(findings.kind()).isEqualTo(DownloadKind.DOCUMENT);
        assertThat(findings.sections()).isEqualTo(2);
        assertThat(findings.rows()).isNull();
        // Its size is of the document as it downloads: its reference to the table a link to the table's name.
        assertThat(findings.sizeBytes()).isEqualTo(converted(FINDINGS, offer).length);
        assertThat(findings.sources()).isEmpty();
    }

    @Test
    void namesAreSanitisedGivenExtensionsAndMadeUnique() throws IOException {
        file("/outputs/a.json", "{}\n");
        file("/outputs/b.md", "text\n");
        final DownloadOffer offer = downloads.offer(CHAT, List.of(
                new Requested("/outputs/a.json", "../Results", null),
                new Requested("/outputs/b.md", "Results.json", "document"),
                new Requested(QUERY, null, null)), "My/bundle");

        assertThat(offer.names()).containsExactly("Results.json", "Results.json.md", "query-1.csv");
        assertThat(offer.bundleName()).isEqualTo("My bundle");
        final DownloadOffer twice = downloads.offer(CHAT, List.of(
                new Requested("/outputs/b.md", "Notes", null),
                new Requested(FINDINGS, "notes", null)), null);
        assertThat(twice.names()).containsExactly("Notes.md", "notes (2).md");
    }

    @Test
    void eachFileOfAnOfferDownloadsConverted() throws IOException {
        final DownloadOffer offer = offer();

        final Download table = downloads.download(new DownloadAiFilesRequest(CHAT, offer.id(), 0));
        assertThat(table.refusal()).isNull();
        assertThat(table.files()).extracting(DownloadFile::name).containsExactly("Event counts by host.csv");
        assertThat(resourceStore.read(table)).isEqualTo("host,count\r\n\"fw1, east\",42\r\nfw2,7\r\n");
        assertThat(resourceStore.names.get(table.generation().getResourceKey().getKey()))
                .isEqualTo("Event counts by host.csv");

        final Download findings = downloads.download(new DownloadAiFilesRequest(CHAT, offer.id(), 1));
        assertThat(resourceStore.read(findings)).isEqualTo("""
                # Findings

                The counts by host are in [Event counts by host.csv](Event%20counts%20by%20host.csv).

                ## Next
                """);
    }

    @Test
    void allTheFilesDownloadAsAZipNamedByTheBundle() throws IOException {
        final DownloadOffer offer = downloads.offer(CHAT, List.of(
                new Requested(QUERY, "Event counts by host", null),
                new Requested(FINDINGS, "Findings", null)), "Host review");
        keep(CHAT, offer);

        final Download all = downloads.download(new DownloadAiFilesRequest(CHAT, offer.id(), null));
        assertThat(all.refusal()).isNull();
        assertThat(all.files()).hasSize(2);
        assertThat(resourceStore.names.get(all.generation().getResourceKey().getKey())).isEqualTo(
                "Host review.zip");
        final Map<String, String> entries = new LinkedHashMap<>();
        try (final ZipInputStream zip = new ZipInputStream(Files.newInputStream(resourceStore.file(all)))) {
            ZipEntry entry;
            while ((entry = zip.getNextEntry()) != null) {
                entries.put(entry.getName(), new String(zip.readAllBytes(), StandardCharsets.UTF_8));
            }
        }
        assertThat(entries).containsOnlyKeys("Event counts by host.csv", "Findings.md");
        assertThat(entries.get("Event counts by host.csv")).isEqualTo(
                "host,count\r\n\"fw1, east\",42\r\nfw2,7\r\n");
        assertThat(entries.get("Findings.md")).contains("[Event counts by host.csv](Event%20counts%20by%20host.csv)");
        // Each entry is as big as the offer said.
        assertThat(offer.files()).allSatisfy(file -> assertThat((long) entries.get(file.name())
                .getBytes(StandardCharsets.UTF_8).length).isEqualTo(file.sizeBytes()));
    }

    @Test
    void anotherChatsOfferIsntFound() {
        final DownloadOffer offer = offer();
        // Asked for in another chat the user owns: it isn't in that chat's messages.
        final Download refused = downloads.download(new DownloadAiFilesRequest(OTHER_CHAT, offer.id(), 0));
        assertThat(refused.refusal()).startsWith(AiDownloads.NO_LONGER_AVAILABLE);
        assertThat(refused.generation().getResourceKey()).isNull();
        assertThat(refused.generation().getMessageList()).hasSize(1);
        // An offer made in another chat, its record copied into this one's messages, isn't served either.
        keep(OTHER_CHAT, new DownloadOffer("aaaaaaaaaaaa", CHAT, null, offer.files()));
        assertThat(downloads.download(new DownloadAiFilesRequest(OTHER_CHAT, "aaaaaaaaaaaa", 0)).refusal())
                .startsWith(AiDownloads.NO_LONGER_AVAILABLE);
        assertThat(downloads.download(new DownloadAiFilesRequest(CHAT, "nonesuch", 0)).refusal())
                .startsWith(AiDownloads.NO_LONGER_AVAILABLE);
        assertThat(resourceStore.names).isEmpty();
    }

    @Test
    void onlyTheChatsOwnerMayDownload() {
        final DownloadOffer offer = offer();
        Mockito.doThrow(new RuntimeException("Access denied: chat 7 does not belong to the current user"))
                .when(aiService).verifyOwnership(CHAT);

        final Download refused = downloads.download(new DownloadAiFilesRequest(CHAT, offer.id(), null));
        assertThat(refused.refusal()).isEqualTo("Only the chat's owner can download its files.");
        assertThat(refused.files()).isEmpty();
        assertThat(resourceStore.names).isEmpty();
    }

    @Test
    void aFileChangedSinceItWasOfferedIsRefusedNotServedAsItWas() throws IOException {
        final DownloadOffer offer = offer();
        file(QUERY, "| host | count |\n| --- | --- |\n| fw9 | 1 |\n");

        final Download refused = downloads.download(new DownloadAiFilesRequest(CHAT, offer.id(), 0));
        assertThat(refused.refusal()).isEqualTo("Event counts by host.csv: " + AiDownloads.NO_LONGER_AVAILABLE
                                                + " (it has changed since it was offered).");
        // The zip is refused too, not served without it.
        assertThat(downloads.download(new DownloadAiFilesRequest(CHAT, offer.id(), null)).refusal())
                .contains(AiDownloads.NO_LONGER_AVAILABLE);
        // The other file is still served.
        assertThat(downloads.download(new DownloadAiFilesRequest(CHAT, offer.id(), 1)).refusal()).isNull();
    }

    @Test
    void aFileRemovedSinceItWasOfferedIsRefused() {
        final DownloadOffer offer = offer();
        files.remove(QUERY);

        assertThat(downloads.download(new DownloadAiFilesRequest(CHAT, offer.id(), 0)).refusal())
                .isEqualTo("Event counts by host.csv: " + AiDownloads.NO_LONGER_AVAILABLE
                           + " (it has been removed since it was offered).");
    }

    @Test
    void aFileWhoseSourceTheUserCanNoLongerUseIsRefusedNamingIt() {
        final DownloadOffer offer = offer();
        Mockito.when(sourceDocAccess.access(SOURCE_UUID)).thenReturn(Access.DENIED);

        final Download refused = downloads.download(new DownloadAiFilesRequest(CHAT, offer.id(), 0));
        assertThat(refused.refusal()).isEqualTo("Event counts by host.csv: you no longer have access to "
                                                + "'ACME-EVENTS', which it came from.");
        assertThat(resourceStore.names).isEmpty();
        // A file the agent wrote, with no source, needs only the owner's access.
        assertThat(downloads.download(new DownloadAiFilesRequest(CHAT, offer.id(), 1)).refusal()).isNull();

        Mockito.when(sourceDocAccess.access(SOURCE_UUID)).thenReturn(Access.UNKNOWN);
        assertThat(downloads.download(new DownloadAiFilesRequest(CHAT, offer.id(), 0)).refusal())
                .contains("couldn't be checked just now; try again");
    }

    @Test
    void aSourceTheFileHasNowIsCheckedToo() {
        final DownloadOffer offer = offer();
        final String other = UUID.randomUUID().toString();
        sources.put(FINDINGS, other);
        Mockito.when(sourceDocAccess.access(other)).thenReturn(Access.DENIED);

        assertThat(downloads.download(new DownloadAiFilesRequest(CHAT, offer.id(), 1)).refusal())
                .isEqualTo("Findings.md: you no longer have access to '" + other + "', which it came from.");
    }

    @Test
    void aFileTheOfferDoesntHaveIsRefused() {
        final DownloadOffer offer = offer();
        assertThat(downloads.download(new DownloadAiFilesRequest(CHAT, offer.id(), 2)).refusal())
                .isEqualTo("The offer has no file 2.");
        assertThat(downloads.download(new DownloadAiFilesRequest(CHAT, offer.id(), -1)).refusal())
                .isEqualTo("The offer has no file -1.");
    }

    @Test
    void eachFileOfAnOfferReadsWholeExactlyAsItDownloads() throws IOException {
        // As an MCP client reads it: the offer found where the session kept it, not in the chat's messages.
        final DownloadOffer offer = downloads.offer(CHAT, List.of(
                new Requested(QUERY, "Event counts by host", null),
                new Requested(FINDINGS, "Findings", null)), null);
        keep(CHAT, offer);

        for (int index = 0; index < offer.files().size(); index++) {
            final AiDownloads.Read read = downloads.read(offer, index);
            assertThat(read.refusal()).isNull();
            assertThat(read.file()).isEqualTo(offer.files().get(index));
            assertThat(read.text()).isEqualTo(resourceStore.read(downloads.download(
                    new DownloadAiFilesRequest(CHAT, offer.id(), index))));
            assertThat((long) read.text().getBytes(StandardCharsets.UTF_8).length)
                    .isEqualTo(offer.files().get(index).sizeBytes());
        }
        assertThat(downloads.read(offer, 1).text())
                .contains("[Event counts by host.csv](Event%20counts%20by%20host.csv)");
    }

    @Test
    void aReadIsRefusedAsADownloadIs() throws IOException {
        final DownloadOffer offer = offer();
        Mockito.when(sourceDocAccess.access(SOURCE_UUID)).thenReturn(Access.DENIED);
        assertThat(downloads.read(offer, 0).refusal()).isEqualTo(downloads.download(
                new DownloadAiFilesRequest(CHAT, offer.id(), 0)).refusal());
        assertThat(downloads.read(offer, 0).text()).isNull();

        Mockito.when(sourceDocAccess.access(SOURCE_UUID)).thenReturn(Access.ALLOWED);
        file(FINDINGS, "# Changed\n");
        assertThat(downloads.read(offer, 1).refusal()).isEqualTo("Findings.md: " + AiDownloads.NO_LONGER_AVAILABLE
                                                                 + " (it has changed since it was offered).");
        files.remove(QUERY);
        assertThat(downloads.read(offer, 0).refusal()).contains("it has been removed since it was offered");
        assertThat(downloads.read(offer, 2).refusal()).isEqualTo("The offer has no file 2.");
        assertThat(downloads.read(offer, -1).refusal()).isEqualTo("The offer has no file -1.");
        assertThat(downloads.read(offer, 2).isRefused()).isTrue();
    }

    @Test
    void onlyTheChatsOwnerMayRead() {
        final DownloadOffer offer = offer();
        Mockito.doThrow(new RuntimeException("Access denied")).when(aiService).verifyOwnership(CHAT);

        final AiDownloads.Read refused = downloads.read(offer, 0);
        assertThat(refused.refusal()).isEqualTo("Only the chat's owner can download its files.");
        assertThat(refused.text()).isNull();
    }

    @Test
    void aFileTooLargeToReadWholeIsRefusedSayingHowLarge() {
        final DownloadOffer offer = offer();
        final DownloadFile table = offer.files().getFirst();
        final DownloadFile large = new DownloadFile(table.path(), table.name(), table.kind(),
                25L * 1024 * 1024, table.rows(), table.sections(), table.hash(), table.sources());
        final DownloadOffer big = new DownloadOffer(offer.id(), CHAT, null, List.of(large));

        assertThat(AiDownloads.isTooLargeToRead(large)).isTrue();
        assertThat(AiDownloads.isTooLargeToRead(table)).isFalse();
        assertThat(AiDownloads.isTooLargeToRead(fileOf("a.csv", AiDownloads.MAX_READ_BYTES))).isFalse();
        assertThat(AiDownloads.isTooLargeToRead(fileOf("a.csv", AiDownloads.MAX_READ_BYTES + 1))).isTrue();
        assertThat(downloads.read(big, 0).refusal()).isEqualTo("Event counts by host.csv is too large to be read "
                                                               + "whole (25M as it downloads; at most 20M).");
    }

    @Test
    void eachFileHasTheMediaTypeOfWhatItDownloadsAs() {
        assertThat(AiDownloads.mediaType(fileOf("a.csv", DownloadKind.TABLE))).isEqualTo("text/csv");
        assertThat(AiDownloads.mediaType(fileOf("a.md", DownloadKind.DOCUMENT))).isEqualTo("text/markdown");
        assertThat(AiDownloads.mediaType(fileOf("a.json", DownloadKind.FILE))).isEqualTo("application/json");
        assertThat(AiDownloads.mediaType(fileOf("a.jsonl", DownloadKind.FILE))).isEqualTo("application/jsonl");
        assertThat(AiDownloads.mediaType(fileOf("a.XML", DownloadKind.FILE))).isEqualTo("application/xml");
        assertThat(AiDownloads.mediaType(fileOf("a.xslt", DownloadKind.FILE))).isEqualTo("application/xslt+xml");
        assertThat(AiDownloads.mediaType(fileOf("a.txt", DownloadKind.FILE))).isEqualTo("text/plain");
        assertThat(AiDownloads.mediaType(fileOf("a", DownloadKind.FILE))).isEqualTo("text/plain");
    }

    private static DownloadFile fileOf(final String name, final DownloadKind kind) {
        return new DownloadFile("/outputs/" + name, name, kind, 1, null, null, "h", null);
    }

    private static DownloadFile fileOf(final String name, final long sizeBytes) {
        return new DownloadFile("/outputs/" + name, name, DownloadKind.TABLE, sizeBytes, 1L, null, "h", null);
    }

    // The table and the findings offered in the chat, kept with a result in its messages.
    private DownloadOffer offer() {
        final DownloadOffer offer = downloads.offer(CHAT, List.of(
                new Requested(QUERY, "Event counts by host", null),
                new Requested(FINDINGS, "Findings", null)), null);
        keep(CHAT, offer);
        return offer;
    }

    private void keep(final int chatId, final DownloadOffer offer) {
        final String json = JsonUtil.writeValueAsString(new ToolResultRecord("c" + offer.id(), "offer_downloads",
                false, "Put [downloads:" + offer.id() + "]", null, 10, 1, null, null, offer), false);
        final List<AiChatMessage> kept = new ArrayList<>(messages.getOrDefault(chatId, List.of()));
        kept.add(new AiChatMessage(kept.size() + 1, chatId, 0L, AiMessageType.TOOL_RESULT, null, json, 1, 0));
        messages.put(chatId, kept);
    }

    private byte[] converted(final String path, final DownloadOffer offer) {
        final Map<String, String> names = new LinkedHashMap<>();
        offer.files().forEach(file -> names.put(file.path(), file.name()));
        final ByteArrayOutputStream out = new ByteArrayOutputStream();
        DownloadConversion.convert(DownloadKind.DOCUMENT, path, files.get(path),
                new DownloadConversion.DocumentLinks(null, "https://stroom.example.com/", names), out);
        return out.toByteArray();
    }

    private void file(final String path, final String content) throws IOException {
        final Path file = tempDir.resolve(UUID.randomUUID().toString());
        Files.writeString(file, content, StandardCharsets.UTF_8);
        files.put(path, file);
    }

    // A resource store of files in a folder, keeping each file's name.
    private static final class TempResourceStore implements ResourceStore {

        private final Path dir;
        private final Map<String, String> names = new HashMap<>();

        private TempResourceStore(final Path dir) {
            this.dir = dir;
        }

        @Override
        public ResourceKey createTempFile(final String name) {
            final String key = UUID.randomUUID().toString();
            names.put(key, name);
            return new ResourceKey(key, name);
        }

        @Override
        public Path getTempFile(final ResourceKey key) {
            return dir.resolve(key.getKey());
        }

        @Override
        public void deleteTempFile(final ResourceKey key) {
            names.remove(key.getKey());
        }

        private Path file(final Download download) {
            return getTempFile(download.generation().getResourceKey());
        }

        private String read(final Download download) throws IOException {
            try (final InputStream in = Files.newInputStream(file(download))) {
                return new String(in.readAllBytes(), StandardCharsets.UTF_8);
            }
        }
    }
}
