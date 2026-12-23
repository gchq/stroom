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
import stroom.ai.shared.AiChatPollRequest;
import stroom.ai.shared.AiChatRunStatus;
import stroom.ai.shared.AiMessageType;
import stroom.ai.shared.AiToolAccess;
import stroom.ai.shared.AnswerAiElicitationRequest;
import stroom.ai.shared.AskStroomAiConfig;
import stroom.ai.shared.AskStroomAiRequest;
import stroom.docref.DocRef;
import stroom.mcp.impl.McpTestClient;
import stroom.mcp.impl.McpTestClients;
import stroom.openai.shared.OpenAIModelDoc;
import stroom.test.AbstractAiIntegrationTest;
import stroom.test.CommonTestControl;
import stroom.util.json.JsonUtil;
import stroom.util.shared.UserRef;

import jakarta.inject.Inject;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;

/// promote_build in Stroom AI's own chat: the layout and every detail of the approval (the tree, the tidy-up's items)
/// are shown right above the approval form, asked in the same call, so the model has no layout to retype and no
/// turn to end on a question of its own. The build is made through the real tools over /mcp; the chat then runs
/// promote_build through the real chat service, a scripted model calling it once and then answering.
class TestAskStroomAiPromotionInOneCall extends AbstractAiIntegrationTest {

    private static final String PROMOTE = "promote_build";
    private static final String FEED = "ONE-CALL";
    private static final String TEST_FEED = FEED + "-MCP-TEST";

    @Inject
    private AskStroomAIService askStroomAIService;
    @Inject
    private AiService aiService;
    @Inject
    private OpenAIModelStore modelStore;
    @Inject
    private McpTestClients mcpTestClients;
    @Inject
    private CommonTestControl commonTestControl;
    @Inject
    private AiChatRunManager runManager;
    @Inject
    private AiChatRunDao runDao;

    private FakeModelServer model;
    private UserRef user;
    private McpTestClient client;
    // The forms the user was shown, in order.
    private final List<ElicitationRecord> forms = new ArrayList<>();

    @BeforeEach
    void setUp() throws IOException {
        model = FakeModelServer.start();
        user = administrator();
        asUser(user, () -> commonTestControl.createRequiredXMLSchemas());
        toolPolicy("Everything", AiToolAccess.READ_WRITE, user);
        client = mcpTestClients.client(user, true);
    }

    @AfterEach
    void tearDown() {
        model.close();
    }

    @Test
    void theLayoutAndTidyUpAreShownRightAboveTheApprovalAskedInTheOneCallTheModelMakes() {
        final String build = buildWithATestFeed();
        final String folder = "System/One Call " + Long.toHexString(System.nanoTime());
        final DocRef modelRef = asUser(user, this::fakeModel);
        final AiChat chat = asUser(user, () -> askStroomAIService.createChat());
        final String promote = JsonUtil.writeValueAsString(Map.of("build", build, "destinations",
                Map.of("Feed", folder)), false);
        // The build tools turned on, as a model does, then promote_build called once, then the model ends its turn.
        model.callTool("activate_build", "{}")
                .callTool(PROMOTE, promote)
                .answer("The build is promoted.");

        ask(chat, modelRef, "Promote the build.");

        final List<AiChatMessage> messages = asUser(user, () -> aiService.getMessages(chat.getId()));
        // One form, the approval, its message one line, with nothing said of a chat it is "as shown in".
        assertThat(forms).as("the forms asked in the chat: %s", messages).singleElement()
                .satisfies(form -> assertThat(form.message()).startsWith("Promote build '" + build + "'")
                        .doesNotContain("as shown in the chat", "as listed in the chat"));
        // Right above it, in the chat: the layout's tree in a code block and each tidy-up item.
        final List<AiChatMessage> shown = messages.stream()
                .filter(message -> message.getMessageType() == AiMessageType.SHOWN_TABLE
                                   || message.getMessageType() == AiMessageType.ELICITATION)
                .toList();
        assertThat(shown).extracting(AiChatMessage::getMessageType).containsExactly(AiMessageType.SHOWN_TABLE,
                AiMessageType.ELICITATION);
        assertThat(McpElicitations.readShownTable(shown.getFirst())).hasValueSatisfying(table -> {
            assertThat(table.tool()).isEqualTo(PROMOTE);
            assertThat(table.table()).contains("Where build '" + build + "''s documents go:", "```\n" + folder + "/",
                    FEED + "  (Feed)", "- test feed '" + TEST_FEED + "'");
        });

        // The model was given one result, once the user had answered: promoted, never a review to show and call
        // again with reviewed=.
        assertThat(results(messages)).singleElement().satisfies(result -> assertThat(result.text())
                .contains("\"promoted\"")
                .doesNotContain("needs_review", "review_id"));
    }

    // A build of a new feed with a test feed beside it (the agent's, its name marking it so): the feed to promote,
    // the test feed to tidy up after.
    private String buildWithATestFeed() {
        final Map<String, Object> started = client.json("start_onboarding", Map.of("source_name", "One call app",
                "samples", List.of(sample())));
        final String build = (String) started.get("build");
        client.json("create_feed", Map.of("build", build, "name", FEED));
        client.json("create_feed", Map.of("build", build, "name", TEST_FEED));
        client.json("upload_sample", Map.of("feed", FEED, "sample", sample()));
        return build;
    }

    // A few records.
    private static String sample() {
        final List<String> lines = new ArrayList<>();
        for (int i = 0; i < 5; i++) {
            lines.add("time=2026-11-06T09:%02d:00Z action=login user=user%d".formatted(i, i));
        }
        return String.join("\n", lines) + "\n";
    }

    // The promotion's results in the chat, in order.
    private static List<ToolResultRecord> results(final List<AiChatMessage> messages) {
        return messages.stream()
                .filter(message -> message.getMessageType() == AiMessageType.TOOL_RESULT)
                .map(message -> JsonUtil.readValue(message.getMessage(), ToolResultRecord.class))
                .filter(result -> PROMOTE.equals(result.tool()))
                .toList();
    }

    // Asks the question, answering each form the run stops for as the user would: its suggested answer.
    private void ask(final AiChat chat, final DocRef modelRef, final String question) {
        asUser(user, () -> askStroomAIService.askStroomAi(new AskStroomAiRequest(chat,
                AskStroomAiConfig.builder().modelRef(modelRef).build(), null, question, AiAgentMode.AGENT, null)));
        final Set<Integer> handled = new HashSet<>();
        final Instant until = Instant.now().plus(Duration.ofMinutes(3));
        while (Instant.now().isBefore(until)) {
            final List<AiChatMessage> messages = asUser(user, () -> {
                // As the user's browser does, which also says the user is there to be asked.
                askStroomAIService.pollMessages(chat.getId(), new AiChatPollRequest(0));
                return aiService.getMessages(chat.getId());
            });
            for (final AiChatMessage message : messages) {
                if (!handled.contains(message.getId()) && message.getMessageType() == AiMessageType.ELICITATION) {
                    final ElicitationRecord form = JsonUtil.readValue(message.getMessage(), ElicitationRecord.class);
                    // Answered once its run waits for the user: a form answered before is cancelled.
                    if (form.status() == ElicitationRecord.Status.PENDING && waitingForUser(chat.getId())) {
                        handled.add(message.getId());
                        forms.add(form);
                        asUser(user, () -> askStroomAIService.answerElicitation(new AnswerAiElicitationRequest(chat,
                                message.getId(), "ACCEPT", suggested(form.schema()))));
                    }
                }
            }
            final boolean answered = messages.stream().anyMatch(message ->
                    message.getMessageType() == AiMessageType.AI_RESPONSE
                    || message.getMessageType() == AiMessageType.ERROR);
            if (answered && !runManager.isRunningHere(chat.getId())) {
                assertThat(messages).filteredOn(message -> message.getMessageType() == AiMessageType.ERROR)
                        .as("the run's errors").isEmpty();
                return;
            }
            sleep();
        }
        throw new AssertionError("The question was not answered: " + aiService.getMessages(chat.getId()));
    }

    private boolean waitingForUser(final int chatId) {
        return runDao.getActive(chatId)
                .filter(run -> run.getStatus() == AiChatRunStatus.WAITING_FOR_USER)
                .isPresent();
    }

    // The user's answer to a form: each field's suggested answer (the acceptance).
    private static Map<String, String> suggested(final Map<String, Object> schema) {
        final Map<String, String> answers = new LinkedHashMap<>();
        ((Map<?, ?>) schema.get("properties")).forEach((name, field) -> {
            // Its first option (the last showing a box for the user's own words), else its first example.
            if (McpTestClient.choices((Map<?, ?>) field) instanceof final List<?> options && !options.isEmpty()) {
                answers.put(String.valueOf(name), String.valueOf(options.getFirst()));
            } else if ("boolean".equals(((Map<?, ?>) field).get("type"))) {
                // A checkbox (the approval itself, the tidy-up): ticked.
                answers.put(String.valueOf(name), "true");
            } else if (((Map<?, ?>) field).get("examples") instanceof final List<?> examples
                       && !examples.isEmpty()) {
                answers.put(String.valueOf(name), String.valueOf(examples.getFirst()));
            }
        });
        return answers;
    }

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
