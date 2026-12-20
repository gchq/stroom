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

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentMatchers;
import org.mockito.Mockito;

import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;

/// The agent's EventSource choices that settle nothing unasked ([EventSourceAnswers#unasked]), on a call and on the
/// same call made again after one of its forms (Stroom AI's chat).
class TestEventSourceAnswers {

    private static final String BUILD = "acme-v1";
    private static final String CALL_ID = "call-3";
    private static final String ENVIRONMENT = "System/Environment";
    private static final List<String> REQUIRED = List.of(EventSourceForm.SYSTEM_NAME, ENVIRONMENT);
    private static final Map<String, EventSourceForm.Answer> CHOSEN = Map.of(ENVIRONMENT,
            new EventSourceForm.Answer(null, "Environment", "Production", List.of(), Map.of()));

    private final Map<String, Object> kept = new HashMap<>();
    private final BuildRecords buildRecords = Mockito.mock(BuildRecords.class);
    private final EventSourceAnswers answers = new EventSourceAnswers(Mockito.mock(Consent.class), () -> buildRecords);
    private final ToolCall call = new ToolCall(CALL_ID, "draft_translation_mapping", "{}");

    @BeforeEach
    void records() {
        Mockito.when(buildRecords.draftChoice(ArgumentMatchers.eq(BUILD), ArgumentMatchers.anyString()))
                .thenAnswer(invocation -> Optional.ofNullable(kept.get(invocation.<String>getArgument(1))));
    }

    @Test
    void aChoiceForAGroupShownInAnEarlierCallSettlesItsElement() {
        kept.put(EventSourceAnswers.ASKED, Map.of(EventSourceForm.group(ENVIRONMENT), "call-2"));

        assertThat(answers.unasked(call, BUILD, CHOSEN, REQUIRED)).isEmpty();
    }

    @Test
    void aChoiceForAGroupShownInAnEarlierCallStillSettlesItsElementWhenTheCallIsMadeAgain() {
        // The System form shown (declined) in an earlier call; this call stopped for a form and is made again.
        kept.put(EventSourceAnswers.ASKED, Map.of(EventSourceForm.group(ENVIRONMENT), "call-2"));
        kept.put(EventSourceAnswers.ASKING_CALL, Map.of("call", CALL_ID));

        assertThat(answers.unasked(call, BUILD, CHOSEN, REQUIRED)).isEmpty();
    }

    @Test
    void aChoiceForAGroupFirstShownInThisCallIsPreselectedWhenTheCallIsMadeAgain() {
        // The agent's choice predates the form this call showed: it doesn't settle the element over the user's answer.
        kept.put(EventSourceAnswers.ASKED, Map.of(EventSourceForm.group(ENVIRONMENT), CALL_ID));
        kept.put(EventSourceAnswers.ASKING_CALL, Map.of("call", CALL_ID));

        assertThat(answers.unasked(call, BUILD, CHOSEN, REQUIRED)).containsOnlyKeys(ENVIRONMENT);
    }

    @Test
    void aChoiceForAGroupNeverShownIsPreselected() {
        assertThat(answers.unasked(call, BUILD, CHOSEN, REQUIRED)).containsOnlyKeys(ENVIRONMENT);
    }

    @Test
    void aGroupFirstShownInAnEarlierCallKeepsThatCallWhenShownAgain() {
        kept.put(EventSourceAnswers.ASKED, new LinkedHashMap<>(Map.of(EventSourceForm.group(ENVIRONMENT), "call-2")));
        Mockito.when(buildRecords.rememberDraftChoice(ArgumentMatchers.eq(BUILD), ArgumentMatchers.anyString(),
                ArgumentMatchers.any())).thenAnswer(invocation -> {
                    kept.put(invocation.getArgument(1), invocation.getArgument(2));
                    return Map.of();
                });

        answers.markAsked(call, BUILD, EventSourceForm.group(ENVIRONMENT));

        assertThat(kept.get(EventSourceAnswers.ASKED)).isEqualTo(Map.of(EventSourceForm.group(ENVIRONMENT),
                "call-2"));
    }
}
