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

import stroom.ai.impl.tools.ToolCall;
import stroom.ai.impl.tools.ToolCallContext;
import stroom.ai.impl.tools.ToolName;
import stroom.ai.impl.tools.ToolRefusal;
import stroom.ai.impl.tools.draft.DraftMapping;
import stroom.ai.impl.tools.draft.NameClashes;

import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.mockito.Mockito;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyMap;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;

/// Record fields whose names are one name once white space is normalised: the user renames one or stops, in a form or
/// the chat, and a name given is kept for the build.
class TestFieldNameClashes {

    private static final String BUILD = "acme-v1";
    private static final String JSON = "[{\"time\":\"2026-10-01T08:00:00Z\",\" user \":\"padded\",\"user\":\"plain\"}]";
    private static final ToolCall CALL = BuildToolCalls.call(ToolName.DRAFT_TRANSLATION_MAPPING.id(),
            "{\"build\": \"acme-v1\"}");

    private final Consent consent = Mockito.mock(Consent.class);
    private final BuildRecords records = Mockito.mock(BuildRecords.class);
    private final Map<String, Object> kept = new HashMap<>();
    private final ToolCallContext context = BuildToolCalls.answering(Map.of());

    TestFieldNameClashes() {
        Mockito.when(records.draftChoice(eq(BUILD), eq("field_renames"))).thenAnswer(invocation ->
                Optional.ofNullable(kept.get("field_renames")));
        Mockito.when(records.rememberDraftChoice(eq(BUILD), eq("field_renames"), any())).thenAnswer(invocation -> {
            kept.put("field_renames", invocation.getArgument(2));
            return kept;
        });
    }

    @Test
    void theFormAsksToRenameOrStopAndTheProposedNameIsKeptForTheBuild() {
        answering("Rename ' user ' to 'user_2'");

        final Map<String, String> named = FieldNameClashes.ask(CALL, context, consent,
                ToolName.DRAFT_TRANSLATION_MAPPING.id(),
                records, BUILD, drafted(Map.of()));

        assertThat(named).containsExactly(Map.entry(" user ", "user_2"));
        assertThat(kept.get("field_renames")).isEqualTo(Map.of(" user ", "user_2"));
        @SuppressWarnings("unchecked") final ArgumentCaptor<Map<String, Consent.OpenQuestion>> questions =
                ArgumentCaptor.forClass(Map.class);
        Mockito.verify(consent).chooseOrTypeEach(any(), any(), eq(ToolName.DRAFT_TRANSLATION_MAPPING.id()),
                eq("These record fields are one name once spaces are tidied: rename one of each, or stop."),
                questions.capture());
        assertThat(questions.getValue().get(" user ")).satisfies(question -> {
            assertThat(question.text()).isEqualTo("Record fields 'user' and ' user ' are one name, 'user', once "
                                                  + "spaces are tidied. Rename ' user ', or stop?");
            assertThat(question.options()).containsExactly("Rename ' user ' to 'user_2'", FieldNameClashes.STOP);
        });
        // A later draft of the build reads the field under it without asking.
        assertThat(FieldNameClashes.given(CALL, records, BUILD)).containsExactly(Map.entry(" user ", "user_2"));
    }

    @Test
    void aNameTypedIsTheFieldsNameNormalised() {
        answering("  padded   user ");

        assertThat(FieldNameClashes.ask(CALL, context, consent, ToolName.DRAFT_TRANSLATION_MAPPING.id(), records, BUILD,
                drafted(Map.of()))).containsExactly(Map.entry(" user ", "padded user"));
    }

    @Test
    void stoppingDraftsNothing() {
        answering(FieldNameClashes.STOP);

        assertThatThrownBy(() -> FieldNameClashes.ask(CALL, context, consent, ToolName.DRAFT_TRANSLATION_MAPPING.id(),
                records, BUILD, drafted(Map.of()))).isInstanceOf(ToolRefusal.class)
                .hasMessage("The user chose to stop: nothing was drafted, as record fields ['user', ' user '] are "
                            + "one name once spaces are tidied. Tell the user, and do not draft or save this "
                            + "translation unless they choose to rename one.");
        assertThat(kept).isEmpty();
    }

    @Test
    void withNoFormTheDraftIsRefusedWithWhatToAskInTheChat() {
        Mockito.when(consent.chooseOrTypeEach(any(), any(), anyString(), anyString(), anyMap()))
                .thenReturn(Optional.empty());

        assertThatThrownBy(() -> FieldNameClashes.ask(CALL, context, consent, ToolName.DRAFT_TRANSLATION_MAPPING.id(),
                records, BUILD, drafted(Map.of()))).isInstanceOf(ToolRefusal.class)
                .hasMessage("Nothing was drafted. Record fields 'user' and ' user ' are one name, 'user', once "
                            + "spaces are tidied. Rename ' user ', or stop? (proposed: 'user_2') Ask the user in the "
                            + "chat: a new name for each, or to stop. Then draft again with field_renames="
                            + "{\" user \": \"user_2\"} (their names); if they stop, draft nothing.");
    }

    @Test
    void theChatsAnswerIsTheArgumentKeptForTheBuildAndNothingIsAskedOfIt() {
        final ToolCall given = BuildToolCalls.call(ToolName.DRAFT_TRANSLATION_MAPPING.id(), "{\"build\": \"acme-v1\", "
                                                                                     + "\"field_renames\": "
                                                                                     + "{\" user \": \" user  two\"}}");

        final Map<String, String> renames = FieldNameClashes.given(given, records, BUILD);

        assertThat(renames).containsExactly(Map.entry(" user ", "user two"));
        assertThat(kept.get("field_renames")).isEqualTo(Map.of(" user ", "user two"));
        assertThat(FieldNameClashes.ask(CALL, context, consent, ToolName.DRAFT_TRANSLATION_MAPPING.id(), records, BUILD,
                drafted(Map.of(NameClashes.FIELD_RENAMES, renames)))).isEmpty();
        Mockito.verifyNoInteractions(consent);
        assertThatThrownBy(() -> FieldNameClashes.given(BuildToolCalls.call(ToolName.DRAFT_TRANSLATION_MAPPING.id(),
                "{\"field_renames\": {\" user \": \"  \"}}"), records, null)).isInstanceOf(ToolRefusal.class)
                .hasMessageContaining("give each field's new name");
    }

    private void answering(final String answer) {
        Mockito.when(consent.chooseOrTypeEach(any(), any(), anyString(), anyString(), anyMap()))
                .thenReturn(Optional.of(Map.of(" user ", answer)));
    }

    private static Map<String, Object> drafted(final Map<String, Object> notes) {
        return DraftMapping.draft(List.of(JSON), "App", "App", "Test", notes, null, null);
    }
}
