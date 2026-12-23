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

package stroom.ai.client;

import stroom.ai.client.AiElicitationForm.Answers;
import stroom.ai.client.AiElicitationForm.Tick;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/// Which forms are answered by two buttons the form words, rather than a tick to agree and Submit.
class TestAiElicitationForm {

    private static final Tick AGREE = new Tick("value", true, true, "Promote", "Don't promote");
    private static final Tick TIDY_UP = new Tick("tidy_up", true, false, null, null);

    @Test
    void aWordedTickToAgreeWithOptionalTicksBesideItIsAnsweredByTwoButtons() {
        assertThat(AiElicitationForm.answers(List.of(AGREE, TIDY_UP)))
                .isEqualTo(new Answers("value", "Promote", "Don't promote"));
        assertThat(AiElicitationForm.answers(List.of(AGREE)))
                .isEqualTo(new Answers("value", "Promote", "Don't promote"));
        // The tick to agree need not come first.
        assertThat(AiElicitationForm.answers(List.of(TIDY_UP, AGREE))).isNotNull();
    }

    @Test
    void aFormWithoutBothWordsOrWithMoreToAnswerKeepsItsUsualForm() {
        // No words for the buttons: the usual tick to agree.
        assertThat(AiElicitationForm.answers(List.of(new Tick("value", true, true, null, null), TIDY_UP))).isNull();
        assertThat(AiElicitationForm.answers(List.of(new Tick("value", true, true, "Promote", null)))).isNull();
        // Worded but not required: not the tick to agree.
        assertThat(AiElicitationForm.answers(List.of(new Tick("value", true, false, "Promote", "Don't promote"))))
                .isNull();
        // Another field to fill in, or a second tick the user must set.
        assertThat(AiElicitationForm.answers(List.of(AGREE, new Tick("name", false, false, null, null)))).isNull();
        assertThat(AiElicitationForm.answers(List.of(AGREE, new Tick("sure", true, true, null, null)))).isNull();
        assertThat(AiElicitationForm.answers(List.of(AGREE, AGREE))).isNull();
        assertThat(AiElicitationForm.answers(List.of())).isNull();
    }
}
