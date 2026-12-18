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
import stroom.ai.shared.AiMessageType;
import stroom.ai.shared.AiToolAccess;
import stroom.ai.shared.AnswerAiElicitationRequest;
import stroom.ai.shared.AskStroomAiConfig;
import stroom.ai.shared.AskStroomAiRequest;
import stroom.annotation.impl.AnnotationService;
import stroom.annotation.shared.Annotation;
import stroom.annotation.shared.AnnotationEntryType;
import stroom.annotation.shared.FindAnnotationRequest;
import stroom.docref.DocRef;
import stroom.mcp.impl.McpTestClient;
import stroom.openai.shared.OpenAIModelDoc;
import stroom.security.shared.DocumentPermission;
import stroom.test.AbstractAiIntegrationTest;
import stroom.util.json.JsonUtil;
import stroom.util.shared.PageRequest;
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

/// Evidence added to a case from the Ask Stroom AI chat, end to end: the agent proposes an annotation from a table
/// in the chat's workspace, the chat shows the summary itself right above the chat's own form, in the same call (the
/// model never given the summary to retype), and the user approves it there, after which it is written.
class TestAskStroomAiAnnotations extends AbstractAiIntegrationTest {

    private static final String TABLE = "/outputs/skill-findings.csv";
    private static final String FINDINGS = """
            indicator,person,time,end,source,evidence,why,confidence,skill
            staging_chain,jsmith,2026-11-20T22:00:00Z,2026-11-20T22:05:30Z,edr,12:3,archive then upload,high,dm
            """;

    @Inject
    private AskStroomAIService askStroomAIService;
    @Inject
    private AiService aiService;
    @Inject
    private OpenAIModelStore modelStore;
    @Inject
    private AiChatRunManager runManager;
    @Inject
    private AnnotationService annotationService;

    private FakeModelServer model;
    private UserRef user;
    private final List<String> forms = new ArrayList<>();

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
    @SuppressWarnings("unchecked")
    void theChatShowsTheSummaryAndTheUserApprovesItInAFormInOneCall() {
        final String title = "jsmith leaver " + Long.toHexString(System.nanoTime());
        final String proposal = JsonUtil.writeValueAsString(Map.of("title", title,
                "rows", Map.of("path", TABLE, "select", List.of("indicator", "time", "why", "confidence")),
                "comment", "One staging chain, high confidence."), false);
        final DocRef modelRef = asUser(user, this::fakeModel);
        // Called once (decided by the user 2026-12-16): the summary shown in the chat and the form asked in the
        // same call.
        model.callTool("write_file", JsonUtil.writeValueAsString(Map.of("path", TABLE, "content", FINDINGS), false))
                .callTool("activate_annotations", "{}")
                .callTool("propose_annotation", proposal)
                .answer("Added to the case.");

        final AiChat chat = asUser(user, () -> askStroomAIService.createChat());
        ask(chat, modelRef, "Add these findings to a new case for jsmith");

        assertThat(forms).singleElement().asString().startsWith("Create a new annotation '" + title
                                                                + "' with 1 row, 1 event linked and 1 comment, "
                                                                + "as shown in the chat?");
        assertThat(results(chat.getId(), "propose_annotation")).singleElement()
                .satisfies(result -> assertThat(result.text()).contains("\"done\"").doesNotContain("needs_showing"));
        // The chat showed the summary itself, right above the form; the model was never given it to retype.
        final List<AiChatMessage> messages = asUser(user, () -> aiService.getMessages(chat.getId()));
        final List<AiChatMessage> shown = messages.stream()
                .filter(message -> message.getMessageType() == AiMessageType.SHOWN_TABLE
                                   || message.getMessageType() == AiMessageType.ELICITATION)
                .toList();
        assertThat(shown).extracting(AiChatMessage::getMessageType)
                .containsExactly(AiMessageType.SHOWN_TABLE, AiMessageType.ELICITATION);
        assertThat(McpElicitations.readShownTable(shown.getFirst())).hasValueSatisfying(table -> assertThat(
                table.table()).contains("## New annotation: '" + title + "'", "| staging_chain |"));
        assertThat(JsonUtil.writeValueAsString(model.agentRequests(), false)).doesNotContain("| staging_chain |",
                "needs_showing");

        final List<Annotation> found = asUser(user, () -> annotationService.findAnnotations(new FindAnnotationRequest(
                PageRequest.createDefault(), null, title, DocumentPermission.VIEW, null, null)).getValues());
        assertThat(found).singleElement().satisfies(annotation ->
                assertThat(asUser(user, () -> annotationService.getAnnotationEntries(annotation.asDocRef())))
                        .extracting(entry -> entry.getEntryType())
                        .contains(AnnotationEntryType.ADD_TABLE_DATA, AnnotationEntryType.COMMENT));
    }

    // The tool's results in the chat, in order.
    private List<ToolResultRecord> results(final int chatId, final String tool) {
        return asUser(user, () -> aiService.getMessages(chatId)).stream()
                .filter(message -> message.getMessageType() == AiMessageType.TOOL_RESULT)
                .map(message -> JsonUtil.readValue(message.getMessage(), ToolResultRecord.class))
                .filter(record -> tool.equals(record.tool()))
                .toList();
    }

    // Asks the question, answering each form the run stops for as the user would: the suggested answer.
    private void ask(final AiChat chat, final DocRef modelRef, final String question) {
        asUser(user, () -> askStroomAIService.askStroomAi(new AskStroomAiRequest(chat,
                AskStroomAiConfig.builder().modelRef(modelRef).build(), null, question, AiAgentMode.AGENT, null)));
        final Set<Integer> handled = new HashSet<>();
        final Instant until = Instant.now().plus(Duration.ofMinutes(3));
        while (Instant.now().isBefore(until)) {
            final List<AiChatMessage> messages = asUser(user, () -> {
                askStroomAIService.pollMessages(chat.getId(), new AiChatPollRequest(0));
                return aiService.getMessages(chat.getId());
            });
            for (final AiChatMessage message : messages) {
                if (!handled.contains(message.getId()) && message.getMessageType() == AiMessageType.ELICITATION) {
                    final ElicitationRecord form = JsonUtil.readValue(message.getMessage(), ElicitationRecord.class);
                    if (form.status() == ElicitationRecord.Status.PENDING) {
                        handled.add(message.getId());
                        forms.add(String.valueOf(form.message()));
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

    // The user's answer to a form: the suggested answer (Approve).
    private static Map<String, String> suggested(final Map<String, Object> schema) {
        final Map<String, String> answers = new LinkedHashMap<>();
        ((Map<?, ?>) schema.get("properties")).forEach((name, field) -> {
            // Its first option (the last showing a box for the user's own words), else its first example.
            if (McpTestClient.choices((Map<?, ?>) field) instanceof final List<?> options && !options.isEmpty()) {
                answers.put(String.valueOf(name), String.valueOf(options.getFirst()));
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
