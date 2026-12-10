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
import stroom.ai.shared.AiAgentMode;
import stroom.ai.shared.AiChat;
import stroom.ai.shared.AiChatMessage;
import stroom.ai.shared.AiMessageType;
import stroom.ai.shared.AiTabSnapshot;
import stroom.ai.shared.AiTabSnapshotPart;
import stroom.ai.shared.AiToolAccess;
import stroom.ai.shared.AiUserActionResult;
import stroom.ai.shared.AskStroomAiConfig;
import stroom.ai.shared.AskStroomAiRequest;
import stroom.dictionary.api.DictionaryStore;
import stroom.dictionary.api.WordListProvider;
import stroom.dictionary.shared.DictionaryDoc;
import stroom.docref.DocRef;
import stroom.explorer.api.ExplorerNodeService;
import stroom.explorer.api.ExplorerService;
import stroom.explorer.shared.PermissionInheritance;
import stroom.openai.shared.OpenAIModelDoc;
import stroom.test.AbstractAiIntegrationTest;
import stroom.util.json.JsonUtil;
import stroom.util.shared.UserRef;

import jakarta.inject.Inject;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.time.Duration;
import java.time.Instant;
import java.util.Arrays;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/// propose_dictionary on a real Stroom with only the chat model replaced (a scripted [FakeModelServer]): the words
/// of a workspace table's column are offered as a new Dictionary; the user's click gives the browser the name and
/// the words, which it saves in the Dictionary the user creates in the New dialog; with that Dictionary's tab
/// attached, new words are offered in place of its own and applied to its editor, unsaved, as the user's Edit
/// allows.
class TestAskStroomAiDictionaries extends AbstractAiIntegrationTest {

    @Inject
    private AskStroomAIService askStroomAIService;
    @Inject
    private AiService aiService;
    @Inject
    private OpenAIModelStore modelStore;
    @Inject
    private ExplorerService explorerService;
    @Inject
    private ExplorerNodeService explorerNodeService;
    @Inject
    private DictionaryStore dictionaryStore;
    @Inject
    private WordListProvider wordListProvider;
    @Inject
    private UserActionService userActionService;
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
    void aColumnsWordsAreOfferedAsADictionarySavedWhenCreatedThenReplacedInItsEditorWhenAttached() {
        final DocRef modelRef = asUser(user, this::fakeModel);
        model.callTool("write_file", JsonUtil.writeValueAsString(Map.of("path", "/outputs/hosts.csv",
                        "content", "host,events\nfw1,90\n fw2 ,80\n,5\nfw1,3\n"), false))
                .callTool("propose_dictionary", JsonUtil.writeValueAsString(Map.of("path", "/outputs/hosts.csv",
                        "column", "host", "name", "Top hosts", "description", "The busiest hosts."), false))
                .answer("I've offered a button to create the dictionary.");

        final AiChat chat = asUser(user, () -> askStroomAIService.createChat());
        asUser(user, () -> askStroomAIService.askStroomAi(new AskStroomAiRequest(chat,
                AskStroomAiConfig.builder().modelRef(modelRef).build(), null, "Put the top hosts in a dictionary",
                AiAgentMode.AGENT)));
        final List<AiChatMessage> messages = asUser(user, () -> answered(chat.getId(), 0));

        final AiChatMessage proposed = resultMessage(messages, "propose_dictionary", 0);
        final ToolResultRecord proposal = JsonUtil.readValue(proposed.getMessage(), ToolResultRecord.class);
        assertThat(proposal.error()).as(proposal.text()).isFalse();
        assertThat(proposal.text()).startsWith("Read 2 words from column 'host' (4 rows; 1 blank value, 1 repeat "
                                               + "dropped): 'fw1', 'fw2'.");
        final UserActionRecord create = proposal.userActions().getFirst();
        assertThat(create.action()).isEqualTo(UserActions.CREATE_DICTIONARY);
        assertThat(create.label()).isEqualTo("Create dictionary 'Top hosts' with 2 words: 'fw1', 'fw2'");

        // The click gives the browser the name and words for Stroom's New Dictionary dialog; nothing is created.
        final AiUserActionResult clicked = asUser(user, () -> userActionService.doUserAction(chat.getId(),
                proposed.getId(), create.id()));
        assertThat(clicked.isDone()).as(clicked.getMessage()).isTrue();
        assertThat(clicked.getCreateDictionaryName()).isEqualTo("Top hosts");
        assertThat(clicked.getCreateDictionaryWords()).isEqualTo("fw1\nfw2\n");

        // As the browser does once the user creates it in the dialog: the words saved in it, as the user.
        final DocRef dictionary = asUser(user, () -> explorerService.create(DictionaryDoc.TYPE,
                clicked.getCreateDictionaryName(), explorerNodeService.getRoot(), PermissionInheritance.DESTINATION)
                .getDocRef());
        asUser(user, () -> dictionaryStore.writeDocument(dictionaryStore.readDocument(dictionary).copy()
                .data(clicked.getCreateDictionaryWords())
                .build()));
        assertThat(asUser(user, () -> Arrays.asList(wordListProvider.getCombinedWordList(dictionary)
                .asWordArray()))).containsExactly("fw1", "fw2");

        // Opened, it is the attached tab; new words are put in its editor in place of its own words, unsaved.
        model.callTool("write_file", JsonUtil.writeValueAsString(Map.of("path", "/outputs/hosts-today.csv",
                        "content", "host\nfw2\nweb1\n"), false))
                .callTool("propose_dictionary", JsonUtil.writeValueAsString(Map.of("path",
                        "/outputs/hosts-today.csv", "column", "host", "replace", true), false))
                .answer("I've offered the new words.");
        final AiTabSnapshot tab = new AiTabSnapshot(dictionary, "Top hosts", "Words", false, List.of(
                new AiTabSnapshotPart(AiTabSnapshotPart.DATA, "text/plain", "fw1\nfw2\n"),
                new AiTabSnapshotPart(AiTabSnapshotPart.IMPORTS, "text/plain", "")), List.of(), null, "tab-hash");
        asUser(user, () -> askStroomAIService.askStroomAi(new AskStroomAiRequest(chat,
                AskStroomAiConfig.builder().modelRef(modelRef).build(), null, "Use today's hosts instead",
                AiAgentMode.AGENT, tab)));
        final List<AiChatMessage> later = asUser(user, () -> answered(chat.getId(), 1));

        final AiChatMessage change = resultMessage(later, "propose_dictionary", 1);
        final ToolResultRecord changeResult = JsonUtil.readValue(change.getMessage(), ToolResultRecord.class);
        assertThat(changeResult.text()).contains("2 words in place of its 2 own words (1 added, 1 removed)");
        final UserActionRecord apply = changeResult.userActions().getFirst();
        assertThat(apply.action()).isEqualTo(UserActions.APPLY_DICTIONARY_CHANGE);
        assertThat(apply.doc()).isEqualTo(dictionary);
        assertThat(apply.request()).isEqualTo("fw2\nweb1\n");
        assertThat(apply.codeChange().baseCode()).isEqualTo("fw1\nfw2\n");

        final AiUserActionResult applied = asUser(user, () -> userActionService.doUserAction(chat.getId(),
                change.getId(), apply.id()));
        assertThat(applied.isDone()).as(applied.getMessage()).isTrue();
        assertThat(applied.getMessage()).isEqualTo("Applied, not saved");
        assertThat(asUser(user, () -> dictionaryStore.readDocument(dictionary).getData()))
                .as("saved only by the user")
                .isEqualTo("fw1\nfw2\n");
    }

    // The nth result of a tool among the messages, from 0.
    private static AiChatMessage resultMessage(final List<AiChatMessage> messages, final String tool, final int nth) {
        return messages.stream()
                .filter(message -> message.getMessageType() == AiMessageType.TOOL_RESULT
                                   && tool.equals(JsonUtil.readValue(message.getMessage(),
                        ToolResultRecord.class).tool()))
                .skip(nth)
                .findFirst()
                .orElseThrow(() -> new AssertionError("No result " + nth + " of " + tool));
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

    // The chat's messages once the run has given its answer after the earlier ones (or failed), as the user's
    // client would poll for them, and has ended.
    private List<AiChatMessage> answered(final int chatId, final int answers) {
        final Instant until = Instant.now().plus(Duration.ofMinutes(2));
        while (Instant.now().isBefore(until)) {
            final List<AiChatMessage> messages = aiService.getMessages(chatId);
            final long done = messages.stream()
                    .filter(message -> message.getMessageType() == AiMessageType.AI_RESPONSE
                                       || message.getMessageType() == AiMessageType.ERROR)
                    .count();
            if (done > answers && !runManager.isRunningHere(chatId)) {
                assertThat(messages)
                        .as("The run failed")
                        .noneMatch(message -> message.getMessageType() == AiMessageType.ERROR);
                return messages;
            }
            try {
                Thread.sleep(100);
            } catch (final InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new AssertionError("Interrupted", e);
            }
        }
        throw new AssertionError("No answer within 2 minutes");
    }
}
