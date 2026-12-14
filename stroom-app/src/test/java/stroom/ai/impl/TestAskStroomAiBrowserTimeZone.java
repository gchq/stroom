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
import stroom.ai.impl.tools.time.ChatBrowserZones;
import stroom.ai.shared.AiAgentMode;
import stroom.ai.shared.AiChat;
import stroom.ai.shared.AiChatMessage;
import stroom.ai.shared.AiChatPollRequest;
import stroom.ai.shared.AiMessageType;
import stroom.ai.shared.AiToolAccess;
import stroom.ai.shared.AnswerAiElicitationRequest;
import stroom.ai.shared.AskStroomAiConfig;
import stroom.ai.shared.AskStroomAiRequest;
import stroom.ai.shared.DocumentReference;
import stroom.ai.shared.DocumentReferenceContext;
import stroom.ai.shared.EditAiMessageRequest;
import stroom.config.global.impl.UserPreferencesServiceImpl;
import stroom.docref.DocRef;
import stroom.explorer.api.ExplorerNodeService;
import stroom.explorer.api.ExplorerService;
import stroom.explorer.shared.PermissionInheritance;
import stroom.feed.shared.FeedDoc;
import stroom.mcp.impl.McpTestClient;
import stroom.openai.shared.OpenAIModelDoc;
import stroom.query.api.UserTimeZone;
import stroom.test.AbstractAiIntegrationTest;
import stroom.ui.config.shared.UserPreferences;
import stroom.util.json.JsonUtil;
import stroom.util.shared.UserRef;

import jakarta.inject.Inject;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.time.Duration;
import java.time.Instant;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;

/// The browser's time zone reaching a chat's tools, end to end, through the real chat service and tools with only
/// the chat model replaced by a scripted model server ([FakeModelServer]): the user's Stroom time zone preference is
/// `Local`, the chat's browser sends its zone (Australia/Sydney) with the request, and `get_current_date`, called
/// without `timeZone`, must answer in it.
///
/// Chat 197 (2026-11-29): the user edited and resent the first question of an existing chat, on a node started
/// since the chat was last asked, and `get_current_date` said the user's time zone wasn't known, so UTC.
class TestAskStroomAiBrowserTimeZone extends AbstractAiIntegrationTest {

    private static final String ZONE = "Australia/Sydney";
    private static final String TOOL = "get_current_date";

    @Inject
    private AskStroomAIService askStroomAIService;
    @Inject
    private AiService aiService;
    @Inject
    private OpenAIModelStore modelStore;
    @Inject
    private AiChatRunManager runManager;
    @Inject
    private UserPreferencesServiceImpl userPreferencesService;
    @Inject
    private ExplorerService explorerService;
    @Inject
    private ExplorerNodeService explorerNodeService;
    @Inject
    private ChatBrowserZones chatBrowserZones;

    private FakeModelServer model;
    private UserRef user;
    private UserPreferences before;
    private DocRef modelRef;

    @BeforeEach
    void setUp() throws IOException {
        model = FakeModelServer.start();
        user = administrator();
        toolPolicy("Everything", AiToolAccess.READ_WRITE, user);
        // As the user sets it in their preferences: Local, the browser's zone.
        before = asUser(user, () -> userPreferencesService.fetch());
        asUser(user, () -> {
            userPreferencesService.update(before.copy().timeZone(UserTimeZone.local()).build());
        });
        modelRef = asUser(user, this::fakeModel);
    }

    @AfterEach
    void tearDown() {
        asUser(user, () -> {
            userPreferencesService.update(before);
        });
        model.close();
    }

    @Test
    void theFirstQuestionOfANewChatIsAnsweredInTheBrowsersZone() {
        model.callTool(TOOL, "{}").answer("Today is the date given.");
        final AiChat chat = asUser(user, () -> askStroomAIService.createChat());

        asUser(user, () -> askStroomAIService.askStroomAi(question(chat, "What is today's date?", ZONE)));

        assertInTheBrowsersZone(dateResult(answered(chat)));
    }

    @Test
    void aZoneSentWithAnAttachmentIsKeptForTheQuestionAfterIt() {
        // The presenter's other request: a context-only request (message null) attaching a document.
        final DocRef feed = asUser(user, () -> explorerService.create(FeedDoc.TYPE, "TZ-ATTACHED",
                explorerNodeService.getRoot(), PermissionInheritance.DESTINATION).getDocRef());
        model.callTool(TOOL, "{}").answer("Today is the date given.");
        final AiChat chat = asUser(user, () -> askStroomAIService.createChat());

        asUser(user, () -> askStroomAIService.askStroomAi(new AskStroomAiRequest(chat, config(),
                new DocumentReferenceContext(List.of(new DocumentReference(feed, null))), null, null, null, ZONE)));
        // A question that sends no zone of its own.
        asUser(user, () -> askStroomAIService.askStroomAi(question(chat, "What is today's date?", null)));

        assertInTheBrowsersZone(dateResult(answered(chat)));
    }

    @Test
    void aRunCarriedOnAfterAFormIsAnsweredIsInTheBrowsersZone() {
        final String questions = JsonUtil.writeValueAsString(Map.of("questions", List.of(Map.of(
                "question", "Which environment is it?", "options", List.of("Production", "Test")))), false);
        model.callTool("ask_user", questions)
                .callTool(TOOL, "{}")
                .answer("Today is the date given.");
        final AiChat chat = asUser(user, () -> askStroomAIService.createChat());

        asUser(user, () -> askStroomAIService.askStroomAi(question(chat, "What is today's date?", ZONE)));

        assertInTheBrowsersZone(dateResult(answered(chat)));
    }

    @Test
    void aRunCarriedOnFromAFormAfterARestartIsInTheBrowsersZone() {
        // The node restarts while the form waits for its answer, so the zones it held in memory are lost, and the
        // answer sends no zone: the run must read the one saved with the chat.
        final String questions = JsonUtil.writeValueAsString(Map.of("questions", List.of(Map.of(
                "question", "Which environment is it?", "options", List.of("Production", "Test")))), false);
        model.callTool("ask_user", questions)
                .callTool(TOOL, "{}")
                .answer("Today is the date given.");
        final AiChat chat = asUser(user, () -> askStroomAIService.createChat());

        asUser(user, () -> askStroomAIService.askStroomAi(question(chat, "What is today's date?", ZONE)));

        assertInTheBrowsersZone(dateResult(answered(chat, chatBrowserZones::clearCache)));
    }

    @Test
    void anEditedAndResentFirstQuestionIsAnsweredInTheBrowsersZone() {
        // Chat 197: the chat's first question was asked before this node started (here: with no zone recorded for
        // the chat on this node), and the user edited and resent it, from a browser whose zone is Sydney.
        model.answer("Hello.")
                .callTool(TOOL, "{}")
                .answer("Today is the date given.");
        final AiChat chat = asUser(user, () -> askStroomAIService.createChat());
        asUser(user, () -> askStroomAIService.askStroomAi(question(chat, "Hello", null)));
        final List<AiChatMessage> first = answered(chat);
        final int questionId = first.stream()
                .filter(message -> message.getMessageType() == AiMessageType.USER_MESSAGE)
                .findFirst()
                .orElseThrow()
                .getId();

        asUser(user, () -> askStroomAIService.editMessage(new EditAiMessageRequest(chat, config(), questionId,
                "What is today's date?", null, ZONE)));

        assertInTheBrowsersZone(dateResult(answered(chat)));
    }

    @Test
    void aQuestionAskedAgainUnchangedIsAnsweredInTheBrowsersZone() {
        // Ask again: an edit with no new text.
        model.answer("Hello.")
                .callTool(TOOL, "{}")
                .answer("Today is the date given.");
        final AiChat chat = asUser(user, () -> askStroomAIService.createChat());
        asUser(user, () -> askStroomAIService.askStroomAi(question(chat, "What is today's date?", null)));
        final int questionId = answered(chat).stream()
                .filter(message -> message.getMessageType() == AiMessageType.USER_MESSAGE)
                .findFirst()
                .orElseThrow()
                .getId();

        asUser(user, () -> askStroomAIService.editMessage(new EditAiMessageRequest(chat, config(), questionId,
                null, null, ZONE)));

        assertInTheBrowsersZone(dateResult(answered(chat)));
    }

    private static void assertInTheBrowsersZone(final ToolResultRecord result) {
        assertThat(result.error()).as(result.text()).isFalse();
        assertThat(result.text()).as("get_current_date without time_zone, the preference Local")
                .contains("(" + ZONE + ")")
                .doesNotContain("isn't known");
    }

    private AskStroomAiRequest question(final AiChat chat, final String question, final String zone) {
        return new AskStroomAiRequest(chat, config(), null, question, AiAgentMode.AGENT, null, zone);
    }

    private AskStroomAiConfig config() {
        return AskStroomAiConfig.builder().modelRef(modelRef).build();
    }

    // The only get_current_date result in the chat.
    private static ToolResultRecord dateResult(final List<AiChatMessage> messages) {
        return messages.stream()
                .filter(message -> message.getMessageType() == AiMessageType.TOOL_RESULT)
                .map(message -> JsonUtil.readValue(message.getMessage(), ToolResultRecord.class))
                .filter(result -> TOOL.equals(result.tool()))
                .reduce((first, second) -> {
                    throw new AssertionError("More than one " + TOOL + " result: " + messages);
                })
                .orElseThrow(() -> new AssertionError("No " + TOOL + " result: " + messages));
    }

    // The chat's messages once its run has answered the question the script has reached and ended, answering any
    // form it shows as the user would (the first option), and polling as the user's client does, so the run knows
    // the user is watching.
    private List<AiChatMessage> answered(final AiChat chat) {
        return answered(chat, () -> {
        });
    }

    // As above, doing beforeEachForm before answering each form.
    private List<AiChatMessage> answered(final AiChat chat, final Runnable beforeEachForm) {
        final int chatId = chat.getId();
        final Set<Integer> handled = new HashSet<>();
        final Instant until = Instant.now().plus(Duration.ofMinutes(2));
        while (Instant.now().isBefore(until)) {
            final List<AiChatMessage> messages = asUser(user, () -> {
                askStroomAIService.pollMessages(chatId, new AiChatPollRequest(0));
                return aiService.getMessages(chatId);
            });
            for (final AiChatMessage message : messages) {
                if (message.getMessageType() == AiMessageType.ELICITATION && handled.add(message.getId())) {
                    final ElicitationRecord form = JsonUtil.readValue(message.getMessage(), ElicitationRecord.class);
                    if (form.status() == ElicitationRecord.Status.PENDING) {
                        beforeEachForm.run();
                        asUser(user, () -> askStroomAIService.answerElicitation(new AnswerAiElicitationRequest(
                                chat, message.getId(), "ACCEPT", firstOptions(form.schema()))));
                    }
                }
            }
            // The answer comes after the question: an edit's run removes the earlier answer first.
            final int questionId = messages.stream()
                    .filter(message -> message.getMessageType() == AiMessageType.USER_MESSAGE)
                    .mapToInt(AiChatMessage::getId)
                    .max()
                    .orElse(Integer.MAX_VALUE);
            final boolean answered = messages.stream()
                    .anyMatch(message -> message.getId() > questionId
                                         && (message.getMessageType() == AiMessageType.AI_RESPONSE
                                             || message.getMessageType() == AiMessageType.ERROR));
            if (answered && !runManager.isRunningHere(chatId)) {
                assertThat(messages)
                        .filteredOn(message -> message.getMessageType() == AiMessageType.ERROR)
                        .as("the run's errors")
                        .isEmpty();
                return messages;
            }
            sleep();
        }
        throw new AssertionError("The chat was not answered: " + aiService.getMessages(chatId));
    }

    // A form's answers: the first option of each field, else its first suggestion, else 'yes'.
    private static Map<String, String> firstOptions(final Map<String, Object> schema) {
        final Map<String, String> answers = new LinkedHashMap<>();
        ((Map<?, ?>) schema.get("properties")).forEach((name, field) -> {
            final Map<?, ?> definition = (Map<?, ?>) field;
            if (McpTestClient.choices(definition) instanceof final List<?> options && !options.isEmpty()) {
                answers.put(String.valueOf(name), String.valueOf(options.getFirst()));
            } else if (definition.get("examples") instanceof final List<?> suggested && !suggested.isEmpty()) {
                answers.put(String.valueOf(name), String.valueOf(suggested.getFirst()));
            } else {
                answers.put(String.valueOf(name), "yes");
            }
        });
        return answers;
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

    private static void sleep() {
        try {
            Thread.sleep(200);
        } catch (final InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException(e);
        }
    }
}
