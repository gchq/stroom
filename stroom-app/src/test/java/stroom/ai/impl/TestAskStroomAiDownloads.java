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


package stroom.ai.impl;

import stroom.ai.api.AiService;
import stroom.ai.api.OpenAIModelStore;
import stroom.ai.impl.FakeModelServer.Reply;
import stroom.ai.impl.downloads.AiDownloads;
import stroom.ai.impl.downloads.DownloadKind;
import stroom.ai.impl.downloads.DownloadOffer;
import stroom.ai.impl.downloads.DownloadOffers;
import stroom.ai.impl.tools.ToolName;
import stroom.ai.impl.tools.workspace.OfferDownloadsTool;
import stroom.ai.impl.workspace.ChatWorkspace;
import stroom.ai.impl.workspace.WorkspacePath;
import stroom.ai.shared.AiAgentMode;
import stroom.ai.shared.AiChat;
import stroom.ai.shared.AiChatMessage;
import stroom.ai.shared.AiDownloadMarkers;
import stroom.ai.shared.AiMessageType;
import stroom.ai.shared.AiToolAccess;
import stroom.ai.shared.AskStroomAiConfig;
import stroom.ai.shared.AskStroomAiRequest;
import stroom.ai.shared.DownloadAiFilesRequest;
import stroom.data.shared.StreamTypeNames;
import stroom.data.store.api.Store;
import stroom.data.store.api.Target;
import stroom.data.store.api.TargetUtil;
import stroom.docref.DocRef;
import stroom.explorer.api.ExplorerNodeService;
import stroom.explorer.api.ExplorerService;
import stroom.explorer.shared.PermissionInheritance;
import stroom.feed.shared.FeedDoc;
import stroom.meta.api.MetaProperties;
import stroom.openai.shared.OpenAIModelDoc;
import stroom.resource.api.ResourceStore;
import stroom.test.AbstractAiIntegrationTest;
import stroom.util.json.JsonUtil;
import stroom.util.shared.ResourceGeneration;
import stroom.util.shared.UserRef;

import jakarta.inject.Inject;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;

import static org.assertj.core.api.Assertions.assertThat;

/// offer_downloads end to end in Ask Stroom AI's chat (decided by the user 2026-12-04): a real query's results
/// and a findings document the agent wrote, offered for download, the agent given a marker of the offer to put in
/// its answer, and each file, and both as a zip, downloaded through the chat's endpoint as the chat's cards do,
/// with only the chat model replaced by a scripted model server ([FakeModelServer]).
class TestAskStroomAiDownloads extends AbstractAiIntegrationTest {

    private static final String FEED = "ACME-DOWNLOADS";
    private static final String QUERY_OUT = "/outputs/queries/acme.md";
    private static final String FINDINGS = "/outputs/findings.md";

    @Inject
    private AskStroomAIService askStroomAIService;
    @Inject
    private AskStroomAiResourceImpl resource;
    @Inject
    private ChatWorkspace chatWorkspace;
    @Inject
    private AiService aiService;
    @Inject
    private OpenAIModelStore modelStore;
    @Inject
    private ExplorerService explorerService;
    @Inject
    private ExplorerNodeService explorerNodeService;
    @Inject
    private Store store;
    @Inject
    private ResourceStore resourceStore;
    @Inject
    private AiChatRunManager runManager;

    private FakeModelServer model;
    private UserRef user;

    @BeforeEach
    void setUp() throws IOException {
        model = FakeModelServer.start();
        user = administrator();
        toolPolicy("Everything", AiToolAccess.READ_WRITE, user);
    }

    @AfterEach
    void tearDown() {
        model.close();
    }

    @Test
    void aQueryTableAndFindingsAreOfferedAndEachAndTheZipDownload() throws IOException {
        final DocRef feed = asUser(user, () -> explorerService.create(FeedDoc.TYPE, FEED,
                explorerNodeService.getRoot(), PermissionInheritance.DESTINATION).getDocRef());
        asUser(user, () -> rawStream("user=alice action=logon\n"));
        final DocRef modelRef = asUser(user, this::fakeModel);
        final String findings = "# Findings\n\n" + FEED + " has one stream: see " + QUERY_OUT + ".\n\n"
                                + "## The feed\n\n[" + FEED + "](?action=open-doc&docUuid=" + feed.getUuid()
                                + ")\n";
        final List<Reply> script = List.of(
                Reply.called("run_stroomql", JsonUtil.writeValueAsString(Map.of("query",
                        "from \"Stream Store\" where Feed = \"" + FEED + "\" select Feed, Type",
                        "out", QUERY_OUT), false)),
                Reply.called("write_file", JsonUtil.writeValueAsString(Map.of("path", FINDINGS,
                        "content", findings), false)),
                Reply.called(ToolName.OFFER_DOWNLOADS.id(), JsonUtil.writeValueAsString(Map.of(
                        "files", List.of(
                                Map.of("path", QUERY_OUT, "name", FEED + " streams"),
                                Map.of("path", FINDINGS, "name", "Findings")),
                        "bundle_name", "ACME review"), false)));
        final AtomicInteger turn = new AtomicInteger();
        model.answeringAgentTurns(request -> {
            final int at = turn.getAndIncrement();
            return at < script.size()
                    ? script.get(at)
                    : Reply.answered("Here are the results.\n\n" + markerIn(request) + "\n\nOne stream.");
        });

        final AiChat chat = asUser(user, () -> askStroomAIService.createChat());
        asUser(user, () -> askStroomAIService.askStroomAi(new AskStroomAiRequest(chat,
                AskStroomAiConfig.builder().modelRef(modelRef).build(), null,
                "List ACME-DOWNLOADS's streams so I can keep them", AiAgentMode.AGENT)));
        final List<AiChatMessage> messages = asUser(user, () -> answered(chat.getId()));

        assertThat(result(messages, "run_stroomql").error()).as(result(messages, "run_stroomql").text()).isFalse();
        final ToolResultRecord offered = result(messages, ToolName.OFFER_DOWNLOADS.id());
        assertThat(offered.error()).as(offered.text()).isFalse();
        final DownloadOffer offer = offered.downloads();
        assertThat(offer).isNotNull();
        assertThat(offer.chatId()).isEqualTo(chat.getId());
        assertThat(offer.names()).containsExactly(FEED + " streams.csv", "Findings.md");
        assertThat(offer.files()).extracting(file -> file.kind())
                .containsExactly(DownloadKind.TABLE, DownloadKind.DOCUMENT);
        assertThat(offer.files().getFirst().rows()).isEqualTo(1);
        // The query's results came from the stream store, which is checked again at each download.
        assertThat(offer.files().getFirst().sources()).hasSize(1);
        assertThat(offer.files().get(1).sections()).isEqualTo(2);

        // The model was given the marker, which its answer holds; the chat's history lists the files by name.
        final String marker = AiDownloadMarkers.marker(offer.id());
        assertThat(offered.text()).startsWith("Put " + marker + OfferDownloadsTool.PLACE_MARKER);
        final String answer = messages.stream()
                .filter(message -> message.getMessageType() == AiMessageType.AI_RESPONSE)
                .findFirst().orElseThrow().getMessage();
        assertThat(answer).contains(marker);
        assertThat(AiActivityExport.answer(answer, Map.of(), DownloadOffers.namesById(messages)))
                .contains("Files offered for download:\n\n- " + FEED + " streams.csv\n- Findings.md")
                .doesNotContain(marker);

        // Each file, through the chat's endpoint, as the cards download them.
        final String csv = text(asUser(user, () -> resource.downloadFiles(
                new DownloadAiFilesRequest(chat.getId(), offer.id(), 0))));
        assertThat(csv).contains("Feed,Type\r\n", FEED + ",Raw Events\r\n");
        assertThat((long) csv.getBytes(StandardCharsets.UTF_8).length).isEqualTo(offer.files().getFirst()
                .sizeBytes());
        final String md = text(asUser(user, () -> resource.downloadFiles(
                new DownloadAiFilesRequest(chat.getId(), offer.id(), 1))));
        assertThat(md).contains("# Findings", "see [" + FEED + " streams.csv](" + FEED + "%20streams.csv).")
                .contains("](http")
                .doesNotContain("](?action=", QUERY_OUT);

        // And both as a zip named by the bundle.
        final ResourceGeneration all = asUser(user, () -> resource.downloadFiles(
                new DownloadAiFilesRequest(chat.getId(), offer.id(), null)));
        assertThat(all.getResourceKey().getName()).isEqualTo("ACME review.zip");
        final Map<String, String> entries = zipEntries(asUser(user, () ->
                resourceStore.getTempFile(all.getResourceKey())));
        assertThat(entries).containsOnlyKeys(FEED + " streams.csv", "Findings.md");
        assertThat(entries.get(FEED + " streams.csv")).isEqualTo(csv);
        assertThat(entries.get("Findings.md")).isEqualTo(md);

        // Another user can't download them, even knowing the chat and the offer.
        final UserRef other = user("downloads-other", Set.of());
        final ResourceGeneration refused = asUser(other, () -> resource.downloadFiles(
                new DownloadAiFilesRequest(chat.getId(), offer.id(), 0)));
        assertThat(refused.getResourceKey()).isNull();
        assertThat(refused.getMessageList()).singleElement()
                .satisfies(message -> assertThat(message.getMessage())
                        .isEqualTo("Only the chat's owner can download its files."));

        // A file changed since it was offered is refused, not served as it was.
        asUser(user, () -> chatWorkspace.write(chat.getId(), WorkspacePath.parse(FINDINGS),
                "# Findings\n\nChanged.\n", null));
        final ResourceGeneration stale = asUser(user, () -> resource.downloadFiles(
                new DownloadAiFilesRequest(chat.getId(), offer.id(), 1)));
        assertThat(stale.getResourceKey()).isNull();
        assertThat(stale.getMessageList()).singleElement()
                .satisfies(message -> assertThat(message.getMessage())
                        .isEqualTo("Findings.md: " + AiDownloads.NO_LONGER_AVAILABLE
                                   + " (it has changed since it was offered)."));
    }

    private String text(final ResourceGeneration generation) {
        assertThat(generation.getResourceKey()).as("refused: %s", generation.getMessageList()).isNotNull();
        // The download's file is the user's, as the resource store keeps it.
        return asUser(user, () -> {
            try {
                return Files.readString(resourceStore.getTempFile(generation.getResourceKey()),
                        StandardCharsets.UTF_8);
            } catch (final IOException e) {
                throw new UncheckedIOException(e);
            }
        });
    }

    private static Map<String, String> zipEntries(final Path zipFile) throws IOException {
        final Map<String, String> entries = new LinkedHashMap<>();
        try (final ZipInputStream zip = new ZipInputStream(Files.newInputStream(zipFile))) {
            ZipEntry entry;
            while ((entry = zip.getNextEntry()) != null) {
                entries.put(entry.getName(), new String(zip.readAllBytes(), StandardCharsets.UTF_8));
            }
        }
        return entries;
    }

    // The last downloads marker the model was given in a request.
    private static String markerIn(final Map<String, Object> request) {
        final String sent = JsonUtil.writeValueAsString(request.get("messages"), false);
        final int at = sent.lastIndexOf(AiDownloadMarkers.PREFIX);
        assertThat(at).as("no marker in %s", sent).isNotNegative();
        return sent.substring(at, sent.indexOf(AiDownloadMarkers.SUFFIX, at) + 1);
    }

    private static ToolResultRecord result(final List<AiChatMessage> messages, final String tool) {
        return messages.stream()
                .filter(message -> message.getMessageType() == AiMessageType.TOOL_RESULT)
                .map(message -> JsonUtil.readValue(message.getMessage(), ToolResultRecord.class))
                .filter(record -> tool.equals(record.tool()))
                .findFirst()
                .orElseThrow(() -> new AssertionError("No result of " + tool));
    }

    private void rawStream(final String data) {
        final MetaProperties properties = MetaProperties.builder()
                .feedName(FEED)
                .typeName(StreamTypeNames.RAW_EVENTS)
                .build();
        try (final Target target = store.openTarget(properties)) {
            TargetUtil.write(target, data);
        } catch (final IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    // A model doc pointing at the fake model server, with tools turned on.
    private DocRef fakeModel() {
        final DocRef ref = modelStore.createDocument("Fake model");
        final OpenAIModelDoc doc = modelStore.readDocument(ref).copy()
                .baseUrl(model.baseUrl())
                .apiKey("key")
                .modelId("fake")
                .toolsEnabled(true)
                .build();
        modelStore.writeDocument(doc);
        return ref;
    }

    // The chat's messages once the run has answered (or failed) and has ended.
    private List<AiChatMessage> answered(final int chatId) {
        final Instant until = Instant.now().plus(Duration.ofMinutes(2));
        while (Instant.now().isBefore(until)) {
            final List<AiChatMessage> messages = aiService.getMessages(chatId);
            final List<AiChatMessage> ends = messages.stream()
                    .filter(message -> message.getMessageType() == AiMessageType.AI_RESPONSE
                                       || message.getMessageType() == AiMessageType.ERROR)
                    .toList();
            if (!ends.isEmpty() && !runManager.isRunningHere(chatId)) {
                assertThat(ends).as("The run failed: %s", ends).allSatisfy(end ->
                        assertThat(end.getMessageType()).isEqualTo(AiMessageType.AI_RESPONSE));
                return messages;
            }
            try {
                Thread.sleep(100);
            } catch (final InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new IllegalStateException(e);
            }
        }
        throw new AssertionError("The chat wasn't answered in time");
    }
}
