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

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class TestShownAgain {

    @Test
    void theReasonGivesTheTimePassedAndTheCallToMake() {
        assertThat(ShownAgain.why(250_000L, 90_000L, "tool confirm=true", false))
                .isEqualTo("Shown again: 4 min 10 s passed since it was shown, more than 90 s; show it and call tool "
                           + "confirm=true straight after, in the same turn. ");
    }

    @Test
    void inTheChatTheReasonLeavesTheShowingToTheChat() {
        assertThat(ShownAgain.why(250_000L, 90_000L, "tool confirm=true", true))
                .isEqualTo("Shown again: 4 min 10 s passed since it was shown, more than 90 s. ");
    }

    // The rule every table shown before its form keeps: in view up to 90 s after it was shown, and late after.
    @Test
    void aTableIsFreshUpTo90SecondsAndLateAfter() {
        assertThat(ShownAgain.fresh(1_000L, 91_000L)).isTrue();
        assertThat(ShownAgain.late(1_000L, 91_000L)).isEmpty();
        assertThat(ShownAgain.fresh(1_000L, 91_001L)).isFalse();
        assertThat(ShownAgain.late(1_000L, 251_000L)).contains(250_000L);
    }

    @Test
    void durationsAreReadable() {
        assertThat(ShownAgain.duration(0L)).isEqualTo("0 s");
        assertThat(ShownAgain.duration(45_400L)).isEqualTo("45 s");
        assertThat(ShownAgain.duration(90_001L)).isEqualTo("1 min 30 s");
        assertThat(ShownAgain.duration(300_000L)).isEqualTo("5 min");
        assertThat(ShownAgain.duration(3_900_000L)).isEqualTo("1 h 5 min");
        assertThat(ShownAgain.duration(7_319_000L)).isEqualTo("2 h 1 min");
        assertThat(ShownAgain.duration(-5L)).isEqualTo("0 s");
    }
}
