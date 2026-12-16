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

package stroom.ai.impl.tools;

import stroom.ai.impl.AiChatRunManager;
import stroom.ai.impl.McpElicitations;

import org.junit.jupiter.api.Test;
import org.mockito.Mockito;

import static org.assertj.core.api.Assertions.assertThat;

class TestChatUserQuestions {

    private static final int CHAT = 4;

    private final McpElicitations elicitations = Mockito.mock(McpElicitations.class);
    private final AiChatRunManager runManager = Mockito.mock(AiChatRunManager.class);
    private final ChatUserQuestions questions = new ChatUserQuestions(CHAT, () -> elicitations, () -> runManager);

    @Test
    void aTableIsShownInTheChatByItsCallAndKey() {
        assertThat(questions.canShow()).isTrue();
        assertThat(questions.show("tool", "call-1", "table-1a", "| a |")).isTrue();

        Mockito.verify(elicitations).showTable(CHAT, "tool", "call-1" + UserQuestions.FORM_SEPARATOR + "table-1a",
                "| a |");
    }

    @Test
    void nothingIsShownWhileTheUserIsAway() {
        Mockito.when(runManager.isUnattended(CHAT)).thenReturn(true);

        assertThat(questions.canShow()).isFalse();
        assertThat(questions.show("tool", "call-1", "table-1a", "| a |")).isFalse();
        Mockito.verifyNoInteractions(elicitations);
    }

    @Test
    void aCallWithNoIdShowsATableOnce() {
        assertThat(questions.show("tool", null, "table-1a", "| a |")).isTrue();
        // Asking its form again after a refused answer.
        assertThat(questions.show("tool", null, "table-1a", "| a |")).isTrue();
        assertThat(questions.show("tool", null, "table-2b", "| b |")).isTrue();

        Mockito.verify(elicitations).showTable(CHAT, "tool", null, "| a |");
        Mockito.verify(elicitations).showTable(CHAT, "tool", null, "| b |");
        Mockito.verifyNoMoreInteractions(elicitations);
    }

    @Test
    void noSessionToShowInShowsNothing() {
        assertThat(UserQuestions.NONE.canShow()).isFalse();
        assertThat(UserQuestions.NONE.show("tool", "call-1", "table-1a", "| a |")).isFalse();
    }
}
