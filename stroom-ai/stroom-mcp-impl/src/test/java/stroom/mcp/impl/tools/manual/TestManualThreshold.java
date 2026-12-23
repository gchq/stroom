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

package stroom.mcp.impl.tools.manual;

import stroom.ai.impl.AiCompactionConfig;
import stroom.ai.impl.ContextBudget;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class TestManualThreshold {

    @Test
    void aManualMayTakeTwelvePercentOfTheModelsBudgetToBeReadWhole() {
        // 131,072 less the 4,096 reply reserve: 126,976 tokens; 12% of them is 15,237 tokens, 60,948 characters.
        assertThat(ManualThreshold.longManualChars(131_072, new AiCompactionConfig())).isEqualTo(60_948);
        assertThat(ManualThreshold.longManualChars(new ContextBudget(100_000, 80))).isEqualTo(48_000);
    }

    @Test
    void aWindowNotKnownIsTakenAsTheDefaultModels() {
        final int byDefault = ManualThreshold.longManualChars(ManualThreshold.DEFAULT_WINDOW_TOKENS,
                new AiCompactionConfig());

        assertThat(ManualThreshold.longManualChars(0, new AiCompactionConfig())).isEqualTo(byDefault);
        assertThat(ManualThreshold.longManualChars(ContextBudget.UNKNOWN)).isEqualTo(byDefault);
        assertThat(ManualThreshold.longManualChars(null)).isEqualTo(byDefault);
    }

    @Test
    void aLargerReplyReserveLeavesLessToReadWhole() {
        final AiCompactionConfig reserved = new AiCompactionConfig(null, null, null, 29_562, null, null);

        // The 131,262-token model with a reserve leaving 101,700 tokens: 48,816 characters.
        assertThat(ManualThreshold.longManualChars(131_262, reserved)).isEqualTo(48_816);
    }

    @Test
    void aManualPastTheThresholdIsLong() {
        assertThat(ManualThreshold.isLong(48_001, 48_000)).isTrue();
        assertThat(ManualThreshold.isLong(48_000, 48_000)).isFalse();
    }
}
