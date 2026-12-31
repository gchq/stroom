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

package stroom.query.client;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

class TestConditionItem {

    private static final String TEXT = "lowerCase(Feed) = 'x'";

    @Test
    void conditionCantBeKeptUntilItIsRead() {
        final ConditionItem condition = new ConditionItem("", null);
        assertThat(condition.write(TEXT)).isTrue();
        assertThat(condition.getInvalidReason()).isEqualTo("The condition is still being read; try again");
        assertThat(condition.write(TEXT)).isFalse();

        condition.checked(TEXT, List.of("Feed"), null);
        assertThat(condition.getInvalidReason()).isNull();
        assertThat(condition.getFields()).containsExactly("Feed");
    }

    // A copy made while the condition is being read is read itself, as the answer goes to the condition
    @Test
    void copyOfAConditionBeingReadIsToBeRead() {
        final ConditionItem condition = new ConditionItem("", null);
        condition.write(TEXT);
        final ConditionItem copy = condition.copy();
        condition.checked(TEXT, List.of("Feed"), null);

        assertThat(copy.needsRead()).isTrue();
        copy.checked(TEXT, List.of("Feed"), null);
        assertThat(copy.getInvalidReason()).isNull();
    }

    @Test
    void copyOfAConditionReadKeepsWhatWasRead() {
        final ConditionItem condition = new ConditionItem("", null);
        condition.write(TEXT);
        condition.checked(TEXT, null, "The condition uses the field 'Fed', which the data source hasn't");
        final ConditionItem copy = condition.copy();

        assertThat(copy.needsRead()).isFalse();
        assertThat(copy.getInvalidReason()).isEqualTo(condition.getInvalidReason());
    }

    // A condition the server couldn't be asked to read, as when it can't be reached, is read again on asking
    @Test
    void conditionThatCouldntBeReadIsReadAgain() {
        final ConditionItem condition = new ConditionItem("", null);
        condition.write(TEXT);
        condition.readFailed(TEXT, "The condition can't be read now (down); press Enter in it to try again");

        assertThat(condition.getInvalidReason()).startsWith("The condition can't be read now");
        assertThat(condition.needsRead()).isTrue();
        assertThat(condition.copy().needsRead()).isTrue();
        // Writing the same text doesn't read it again; only asking again does
        assertThat(condition.write(TEXT)).isFalse();
        assertThat(condition.retryRead()).isTrue();
        assertThat(condition.getInvalidReason()).isEqualTo("The condition is still being read; try again");
        assertThat(condition.retryRead()).isFalse();
    }

    // An answer for text that has since changed is dropped
    @Test
    void answerForOtherTextIsDropped() {
        final ConditionItem condition = new ConditionItem("", null);
        condition.write(TEXT);
        condition.write("Feed = 'y'");
        condition.checked(TEXT, List.of("Feed"), null);
        condition.readFailed(TEXT, "down");

        assertThat(condition.isUnchecked()).isTrue();
    }
}
