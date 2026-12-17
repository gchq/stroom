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

import stroom.ai.impl.AiAuditLog;
import stroom.ai.impl.tools.ToolCallContext;
import stroom.ai.impl.tools.ToolResult;
import stroom.ai.impl.tools.sample.RecordSplitter;
import stroom.ai.impl.tools.sample.Shapes;
import stroom.ai.impl.tools.sample.SurveyDoc;
import stroom.documentation.shared.DocumentationDoc;
import stroom.util.json.JsonUtil;

import org.junit.jupiter.api.Test;
import org.mockito.Mockito;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/// set_shape_handling: kinds of record dropped or translated again, confirmed and kept in the survey doc.
class TestSetShapeHandlingTool {

    private static final String RECORDS = """
            {"loggerName": "org.jgroups.protocols", "message": "view changed"}
            {"loggerName": "org.jgroups.protocols", "message": "view changed again"}
            {"loggerName": "com.acme.auth", "message": "login"}
            """;

    private final BuildWorld world = new BuildWorld();
    private final AiAuditLog auditLog = Mockito.mock(AiAuditLog.class);
    private final Consent consent = new Consent(() -> auditLog);
    private final BuildPlan plan = new BuildPlan(new FakeBuildFacts(), world.guard(), consent, new BuildMemory());
    private final SetShapeHandlingTool tool = new SetShapeHandlingTool(
            new SurveyDocuments(world.guard(), world.documentAccess, new DocumentWrites(world.documentAccess)), consent,
            plan);

    @Test
    void droppingKindsIsConfirmedThenKeptInTheSurveyDoc() {
        final String uuid = survey();
        final String shown = "{\"build\": \"acme-v1\", \"feed\": \"ACME\", \"kinds\": [\"org.jgroups\"], "
                             + "\"handling\": \"drop\", \"reason\": \"cluster housekeeping, no security value\"";

        // First the kinds as a table for the chat (asked for by the user: seen, the kinds run together in the
        // form's message and cut short); nothing written, no form.
        final BuildToolCalls.FormUser viewer = BuildToolCalls.user(Map.of("value", true));
        final Map<String, Object> table = json(call(shown + "}", viewer.chatContext()));
        assertThat(table).containsEntry("status", "needs_showing");
        assertThat(String.valueOf(table.get("table")))
                .startsWith("## Leave untranslated (no Events): kinds of event in 'ACME'\n\n"
                            + "| # | Kind of event | Records | Share |")
                .contains("org.jgroups", "| 2 | 66.7% |");
        assertThat(String.valueOf(table.get("hint"))).startsWith("The chat shows the user this table itself")
                .contains("confirm=true");
        assertThat(viewer.forms()).isEmpty();
        assertThat(SurveyDoc.dropped(SurveyDoc.readState(world.body(uuid)))).isEmpty();

        // Nothing written until the user agrees, which they can't without a form.
        final String arguments = shown + ", \"confirm\": true}";
        assertThat(call(arguments, BuildToolCalls.context()).text())
                .startsWith("Not done: Leave untranslated (no Events): 1 kind(s) of event in feed 'ACME'.");
        assertThat(SurveyDoc.dropped(SurveyDoc.readState(world.body(uuid)))).isEmpty();

        final BuildToolCalls.FormUser user = BuildToolCalls.user(Map.of("value", true));
        final Map<String, Object> done = json(call(arguments, user.context()));

        assertThat(user.forms()).singleElement().satisfies(asked -> {
            // The kinds table shown first above the details, read as the summary's other lines.
            assertThat(String.valueOf(asked.get("summary"))).startsWith("Leave untranslated (no Events): 1 kind(s) of "
                                                                        + "event in feed 'ACME'");
            // Short and plain: the kinds are in the table shown; the details shown first (decided by the user
            // 2026-12-17).
            assertThat(String.valueOf(((Map<?, ?>) asked.get("details")).get("kinds")))
                    .isEqualTo("1, in the table shown");
        });

        assertThat(done.get("handling")).isEqualTo("drop");
        final String signature = String.valueOf(((List<?>) done.get("kinds")).getFirst());
        assertThat(signature).contains("org.jgroups");
        assertThat(done.get("left_untranslated")).isEqualTo(List.of(Map.of("kind", signature, "reason",
                "cluster housekeeping, no security value")));
        final List<?> locations = (List<?>) done.get("locations");
        assertThat(locations).hasSize(2).allMatch(location -> "none".equals(((Map<?, ?>) location).get("expect")));
        // Decided by the user (2026-12-15): the drop goes in the catalogue; the mapping only without one.
        assertThat(String.valueOf(done.get("hint"))).startsWith("Add a drop rule for these kinds to the catalogue")
                .contains("catalogue_event_types", "op: add", "drop: true",
                        "Where the build has no catalogue, add it to the mapping");
        assertThat(done).containsKey("next");
        assertThat(SurveyDoc.dropped(SurveyDoc.readState(world.body(uuid))))
                .containsEntry(signature, "cluster housekeeping, no security value");
    }

    @Test
    void inStroomsChatTheFirstCallShowsTheTableAndAsksTheFormAtOnce() {
        // Decided by the user 2026-12-16 (seen in chats 220 and 223: the agent given a table to show ended its turn
        // before calling again for its form): the table shown in the chat, the form right after, in one call.
        final String uuid = survey();
        final ChatTableUser user = ChatTableUser.answering(Map.of("value", true));

        final Map<String, Object> done = json(user.run(BuildToolCalls.call(SetShapeHandlingTool.NAME,
                "{\"build\": \"acme-v1\", \"feed\": \"ACME\", \"kinds\": [\"org.jgroups\"], \"handling\": "
                + "\"drop\", \"reason\": \"cluster housekeeping\"}"), tool::execute, user::context));

        assertThat(done).doesNotContainEntry("status", "needs_showing").containsEntry("handling", "drop");
        // The table once, its form's details under it (one message, decided by the user 2026-12-17), right above
        // its form, though the call was made again with the answer.
        assertThat(user.chat()).hasSize(2);
        assertThat(user.chat().get(0)).isEqualTo(
                ChatTableUser.TABLE + "## Leave untranslated (no Events): kinds of event in 'ACME'");
        assertThat(user.tables().getFirst()).contains("- **Feed:** ACME");
        assertThat(user.chat().get(1)).isEqualTo(ChatTableUser.FORM + user.forms().getFirst());
        assertThat(user.forms().getFirst()).startsWith("Leave untranslated (no Events): 1 kind(s) of event in "
                                                       + "feed 'ACME'");
        assertThat(user.tables().getFirst()).contains("| # | Kind of event | Records | Share |", "org.jgroups");
        assertThat(SurveyDoc.dropped(SurveyDoc.readState(world.body(uuid)))).hasSize(1);
    }

    @Test
    void translatingKindsAgainUndoesTheDrop() {
        survey();
        final BuildToolCalls.FormUser user = BuildToolCalls.user(Map.of("value", true));
        call("{\"build\": \"acme-v1\", \"feed\": \"ACME\", \"kinds\": \"org.jgroups\", \"handling\": \"drop\", "
             + "\"reason\": \"noise\", \"confirm\": true}", user.context());
        final String translate = "{\"build\": \"acme-v1\", \"feed\": \"ACME\", \"kinds\": \"org.jgroups\", "
                                 + "\"handling\": \"translate\", \"confirm\": true}";

        final Map<String, Object> done = json(call(translate, user.context()));

        assertThat(user.shown()).hasSize(2).last().asString().startsWith("Translate again: 1 kind(s)");

        assertThat(done.get("left_untranslated")).isEqualTo(List.of());
        assertThat((List<?>) done.get("locations")).noneMatch(location -> ((Map<?, ?>) location).containsKey(
                "expect"));
    }

    @Test
    void whatCantBeDoneIsRefusedSayingWhy() {
        assertThat(call("{\"build\": \"acme-v1\", \"feed\": \"ACME\", \"kinds\": [\"x\"], \"handling\": "
                        + "\"drop\", \"reason\": \"r\"}", BuildToolCalls.context()).text())
                .isEqualTo("No survey of 'ACME' in build 'acme-v1': run survey_feed with build first");
        survey();
        assertThat(call("{\"build\": \"acme-v1\", \"feed\": \"ACME\", \"kinds\": [\"loggerName\"], "
                        + "\"handling\": \"drop\", \"reason\": \"r\"}", BuildToolCalls.context()).text())
                .startsWith("'loggerName' matches 2 kinds of event in the survey (loggerName=org.jgroups.protocols; "
                            + "loggerName=com.acme.auth)")
                .endsWith("give a kind as survey_feed's kinds give it, or its pairs (Operation=Send)");
        assertThat(call("{\"build\": \"acme-v1\", \"feed\": \"ACME\", \"kinds\": [\"org.jgroups\"], "
                        + "\"handling\": \"drop\"}", BuildToolCalls.context()).text())
                .isEqualTo("Give the reason for leaving these records untranslated (the user's words)");
        assertThat(call("{\"build\": \"acme-v1\", \"feed\": \"ACME\", \"kinds\": [\"org.jgroups\"], "
                        + "\"handling\": \"ignore\"}", BuildToolCalls.context()).text())
                .isEqualTo("handling must be 'drop' or 'translate'");
    }

    @Test
    void aKindIsNamedByItsPair() {
        // Decided by the user 2026-12-15: an agent names a kind by its pair, as survey_feed's kinds give it.
        survey();

        final Map<String, Object> table = json(call("{\"build\": \"acme-v1\", \"feed\": \"ACME\", \"kinds\": "
                                                    + "[\"loggerName=com.acme.auth\"], \"handling\": \"drop\", "
                                                    + "\"reason\": \"r\"}", BuildToolCalls.user(Map.of("value", true))
                .chatContext()));

        assertThat(String.valueOf(table.get("table"))).contains("loggerName=com.acme.auth")
                .doesNotContain("org.jgroups");
    }

    @Test
    void overMcpConfirmingFirstShowsTheKindsTableBeforeItsFormStoppingOnce() {
        // Found in review (2026-12-17): confirm=true with no call without it first, the form said "1, in the table
        // shown" of a table never shown over /mcp. The table and the form's details shown in one stop, the call made
        // again asks the form (one stop, decided by the user 2026-12-17).
        final String uuid = survey();
        final BuildToolCalls.FormUser user = BuildToolCalls.user(Map.of("value", true));
        final ToolCallContext context = user.context();
        final String arguments = "{\"build\": \"acme-v1\", \"feed\": \"ACME\", \"kinds\": [\"org.jgroups\"], "
                                 + "\"handling\": \"drop\", \"reason\": \"cluster housekeeping\", \"confirm\": true}";

        final Map<String, Object> first = ShownFirst.once(tool, BuildToolCalls.mcpCall(SetShapeHandlingTool.NAME,
                arguments), context);
        final Map<String, Object> again = ShownFirst.once(tool, BuildToolCalls.mcpCall(SetShapeHandlingTool.NAME,
                arguments), context);

        assertThat(first).containsEntry("status", "needs_showing");
        assertThat(String.valueOf(first.get("table"))).as("the kinds table shown before its form")
                .startsWith("## Leave untranslated (no Events): kinds of event in 'ACME'")
                .contains("| # | Kind of event | Records | Share |", "org.jgroups",
                        "- **Kinds:** 1, in the table shown");
        assertThat(again).as("asked at once, not stopped again").doesNotContainEntry("status", "needs_showing")
                .containsEntry("handling", "drop");
        assertThat(user.shown()).singleElement().asString().startsWith("Leave untranslated (no Events): 1 kind(s)");
        assertThat(SurveyDoc.dropped(SurveyDoc.readState(world.body(uuid))))
                .containsKey("loggerName=org.jgroups.protocols");
    }

    @Test
    void inStroomsChatConfirmingFirstShowsTheKindsTableRightAboveItsForm() {
        // As over /mcp: the table shown though no call without confirm came first.
        survey();
        final ChatTableUser user = ChatTableUser.answering(Map.of("value", true));

        final Map<String, Object> done = json(user.run(BuildToolCalls.call(SetShapeHandlingTool.NAME,
                "{\"build\": \"acme-v1\", \"feed\": \"ACME\", \"kinds\": [\"org.jgroups\"], \"handling\": "
                + "\"drop\", \"reason\": \"cluster housekeeping\", \"confirm\": true}"), tool::execute,
                user::context));

        assertThat(done).containsEntry("handling", "drop");
        assertThat(user.chat().getFirst()).startsWith(ChatTableUser.TABLE
                                                      + "## Leave untranslated (no Events): kinds of event in 'ACME'");
        assertThat(user.chat().getLast()).startsWith(ChatTableUser.FORM);
    }

    @Test
    void itConfirmsItsOwnChange() {
        assertThat(tool.isReadOnly()).isFalse();
        assertThat(tool.hasReadOnlyCalls()).isFalse();
        assertThat(tool.confirmsItself()).isTrue();
    }

    // A survey of ACME in build acme-v1, as survey_feed keeps it.
    private String survey() {
        final RecordSplitter.Chunk chunk = RecordSplitter.split(RECORDS);
        final Shapes shapes = new Shapes();
        for (int i = 0; i < chunk.records().size(); i++) {
            shapes.add(chunk, i, 7);
        }
        final Map<String, Object> result = new LinkedHashMap<>();
        result.put("feed", "ACME");
        result.put("format", chunk.format());
        result.put("streams_read", List.of(7L));
        result.put("records_read", 3);
        result.put("new_kinds", 2);
        final Map<String, Object> state = SurveyDoc.merge(null, result, shapes.shapes(), 2);
        final String uuid = world.inBuild("acme-v1", DocumentationDoc.TYPE, SurveyDoc.docName("ACME"), null)
                .getUuid();
        world.docs.put(uuid, ((DocumentationDoc) world.docs.get(uuid)).copy().data(SurveyDoc.render(state))
                .build());
        return uuid;
    }

    private ToolResult call(final String arguments, final ToolCallContext context) {
        return ShownFirst.execute(tool, BuildToolCalls.call(SetShapeHandlingTool.NAME, arguments), context);
    }

    private static Map<String, Object> json(final ToolResult result) {
        assertThat(result.isError()).as(result.text()).isFalse();
        return new LinkedHashMap<>(JsonUtil.readValue(result.text(), Map.class));
    }
}
