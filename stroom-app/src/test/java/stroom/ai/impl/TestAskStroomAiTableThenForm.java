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

/// A tool that shows a table and then asks a form, in Stroom AI's own chat: the table and the form come in the same
/// call, so the model can't end its turn between them (otherwise a model given catalogue_event_types'
/// `needs_showing` table can tell the user "the form is up" and end its turn, and no form is ever shown). The
/// catalogue is proposed through the real tools over /mcp; the chat then runs `catalogue_event_types confirm=true`
/// through the real chat service, a scripted model calling it once and then answering.
class TestAskStroomAiTableThenForm extends AbstractAiIntegrationTest {

    private static final String CATALOGUE = "catalogue_event_types";
    private static final String NEEDS_SHOWING = "needs_showing";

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
    void theCatalogueSetsTablesAndFormsComeInTheOneCallTheModelMakes() {
        final String build = proposedCatalogue();
        final DocRef modelRef = asUser(user, this::fakeModel);
        final AiChat chat = asUser(user, () -> askStroomAIService.createChat());
        final String confirm = JsonUtil.writeValueAsString(Map.of("build", build, "confirm", true), false);
        // The build tools turned on, as a model does, then called once, then the model ends its turn, as a model
        // may, whatever the result said.
        model.callTool("activate_build", "{}")
                .callTool(CATALOGUE, confirm)
                .answer("The form is up: accept the event types there.");

        ask(chat, modelRef, "Confirm the catalogue.");

        // Each set put to the user in its form (the high-confidence pair, then the medium and the low one), each
        // right below its table, though the model called once.
        final List<AiChatMessage> messages = asUser(user, () -> aiService.getMessages(chat.getId()));
        assertThat(forms).as("the forms asked in the chat: %s", messages).hasSize(3)
                .allSatisfy(form -> assertThat(form.message()).startsWith("Accept "));
        final List<AiChatMessage> shown = messages.stream()
                .filter(message -> message.getMessageType() == AiMessageType.SHOWN_TABLE
                                   || message.getMessageType() == AiMessageType.ELICITATION)
                .toList();
        assertThat(shown).extracting(AiChatMessage::getMessageType).containsExactly(
                AiMessageType.SHOWN_TABLE, AiMessageType.ELICITATION,
                AiMessageType.SHOWN_TABLE, AiMessageType.ELICITATION,
                AiMessageType.SHOWN_TABLE, AiMessageType.ELICITATION);
        assertThat(McpElicitations.readShownTable(shown.getFirst())).hasValueSatisfying(table -> {
            assertThat(table.tool()).isEqualTo(CATALOGUE);
            assertThat(table.table()).contains("#### High-confidence event types",
                    "| Authenticate | `Authenticate-Logoff` Authenticate Logoff | 8 |");
        });

        // The model was given one result, once the user had answered: never a table to show, nor needs_showing.
        assertThat(results(messages)).singleElement().satisfies(result -> assertThat(result.text())
                .contains("\"confirmed\"")
                .doesNotContain(NEEDS_SHOWING));
        assertThat(JsonUtil.writeValueAsString(model.agentRequests(), false)).doesNotContain(NEEDS_SHOWING);
    }

    // A build whose catalogue is proposed, not yet confirmed: three sets to put to the user (two high-confidence
    // event types, a medium and a low one), every record recognised, so no catch-all form.
    private String proposedCatalogue() {
        final Map<String, Object> started = client.json("start_onboarding", Map.of("source_name", "Records app",
                "samples", List.of(sample())));
        final String build = (String) started.get("build");
        final String feed = "TABLE-THEN-FORM";
        client.json("create_feed", Map.of("build", build, "name", feed));
        final long streamId = ((Number) client.json("upload_sample", Map.of("feed", feed, "sample", sample()))
                .get("stream_id")).longValue();
        client.json("survey_feed", Map.of("feed", feed, "build", build, "stream_ids", List.of(streamId)));
        client.json(CATALOGUE, Map.of("build", build, "stream_ids", List.of(streamId)));
        final Map<String, Object> checked = client.json(CATALOGUE, Map.of("build", build, "stream_ids",
                List.of(streamId), "proposals", List.of(
                        eventType("Authenticate-Logon", "Authenticate", "high", "login", "Logon"),
                        eventType("Authenticate-Logoff", "Authenticate", "high", "logout", "Logoff"),
                        eventType("Export-Report", "Export", "medium", "export", null),
                        withPlacement(eventType("Delete-Records", "Delete", "low", "purge", null)))));
        assertThat(checked).as("the catalogue proposed: %s", checked).containsEntry("status", "checked");
        return build;
    }

    private static Map<String, Object> eventType(final String typeId,
                                                 final String eventDetail,
                                                 final String confidence,
                                                 final String value,
                                                 final String action) {
        final Map<String, Object> type = new LinkedHashMap<>();
        type.put("op", "add");
        type.put("type_id", typeId);
        type.put("title", typeId.replace('-', ' '));
        type.put("description", "Table then form: " + typeId);
        type.put("event_detail", eventDetail);
        type.put("recognised_by", List.of(Map.of("when", List.of(Map.of("field", "action", "equals", value)),
                "names", List.of())));
        type.put("basis", "agent_knowledge");
        type.put("confidence", confidence);
        if (!"high".equals(confidence)) {
            type.put("doubt", "Unsure of " + typeId);
        }
        if (action != null) {
            type.put("action", action);
            type.put("actor", "user");
        }
        return type;
    }

    // What was deleted placed: a set isn't put to the user while an element the schema requires is left empty.
    private static Map<String, Object> withPlacement(final Map<String, Object> type) {
        final Map<String, Object> out = new LinkedHashMap<>(type);
        out.put("placements", List.of(Map.of("path", "Document/Id", "field", "object")));
        return out;
    }

    // 25 records: login, logout and export eight each, purge once.
    private static String sample() {
        final List<String> lines = new ArrayList<>();
        final List<String> actions = List.of("login", "logout", "export");
        for (int i = 0; i < 24; i++) {
            lines.add("time=2026-11-06T09:%02d:00Z action=%s user=user%d host=web%d object=rec-%d"
                    .formatted(i, actions.get(i % actions.size()), i % 5, i % 3, i));
        }
        lines.add("time=2026-11-06T09:30:00Z action=purge user=user0 host=web1 object=rec-99");
        return String.join("\n", lines) + "\n";
    }

    // The catalogue tool's results in the chat, in order.
    private static List<ToolResultRecord> results(final List<AiChatMessage> messages) {
        return messages.stream()
                .filter(message -> message.getMessageType() == AiMessageType.TOOL_RESULT)
                .map(message -> JsonUtil.readValue(message.getMessage(), ToolResultRecord.class))
                .filter(result -> CATALOGUE.equals(result.tool()))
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
