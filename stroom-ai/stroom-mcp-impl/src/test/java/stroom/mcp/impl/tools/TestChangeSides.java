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
import stroom.ai.impl.tools.draft.DraftMapping;

import org.junit.jupiter.api.Test;
import org.mockito.Mockito;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/// The form asking which key of an old/new list holds a property's value before the change ([ChangeSides]).
class TestChangeSides {

    private static final String ANSWER = "OldValue holds the value before, NewValue the value after";

    private final Consent consent = new Consent(() -> Mockito.mock(AiAuditLog.class));
    private final BuildRecords records = Mockito.mock(BuildRecords.class);

    @Test
    void inTheChatTheExampleItemIsShownAboveAShortQuestion() {
        // Decided by the user 2026-12-17: form wording short, the detail in the chat before the form (the 2026-12-17
        // audit: an item's JSON in the form's message).
        final BuildToolCalls.FormUser user = BuildToolCalls.user(Map.of("choice", ANSWER)).showingTables();

        final Map<String, String> answered = ChangeSides.ask(BuildToolCalls.call("draft_translation_mapping", "{}"),
                user.chatContext(), consent, "draft_translation_mapping", records, "acme-v1", result());

        assertThat(answered).containsExactly(Map.entry("event.ModifiedProperties", "OldValue"));
        final String question = ChangeSides.QUESTION + " event.ModifiedProperties: OldValue or NewValue? An item is "
                                + "shown above.";
        assertThat(user.shown()).containsExactly(question);
        assertThat(user.chat()).hasSize(2);
        assertThat(user.chat().getFirst()).startsWith("table: An item of event.ModifiedProperties (its Name names the "
                                                      + "property):").contains("\"OldValue\": \"Sam T\"");
        assertThat(user.chat().getLast()).isEqualTo("form: " + question);
    }

    @Test
    void aClientOverMcpIsAskedWithTheExampleInTheQuestion() {
        final BuildToolCalls.FormUser user = BuildToolCalls.user(Map.of("choice", ANSWER));

        ChangeSides.ask(BuildToolCalls.call("draft_translation_mapping", "{}"), user.context(), consent,
                "draft_translation_mapping", records, "acme-v1", result());

        assertThat(user.shown()).singleElement().asString().startsWith(ChangeSides.QUESTION)
                .contains("\"OldValue\": \"Sam T\"");
    }

    // A draft's result with one list taken by its keys' order.
    private static Map<String, Object> result() {
        final Map<String, Object> list = new LinkedHashMap<>();
        list.put("list", "event.ModifiedProperties");
        list.put("name_key", "Name");
        list.put("old_key", "OldValue");
        list.put("new_key", "NewValue");
        list.put("by", "order");
        list.put("example", Map.of("Name", "DisplayName", "OldValue", "Sam T", "NewValue", "Sam Taylor"));
        final Map<String, Object> result = new LinkedHashMap<>();
        result.put(DraftMapping.CHANGE_LISTS, List.of(list));
        return result;
    }
}
