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

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

class TestUsageLimits {

    private static final String LIMITED = "{\"error\":{\"code\":\"invalid_request_error\",\"message\":\"You have "
                                          + "reached your specified API usage limits. You will regain access on "
                                          + "2027-01-01 at 00:00 UTC.\",\"type\":\"invalid_request_error\"}}";

    @Test
    void aUsageLimitIsToldFromTheErrorsMessage() {
        assertThat(UsageLimits.reached(LIMITED)).isTrue();
        assertThat(UsageLimits.reached("insufficient_quota")).isTrue();
        assertThat(UsageLimits.reached("Your monthly quota has been exceeded")).isTrue();
        assertThat(UsageLimits.reached(new RuntimeException("wrapped", new IllegalStateException(LIMITED))))
                .isTrue();
        // Not a refusal of the request as asked, a timeout, or a token limit of the answer.
        assertThat(UsageLimits.reached("temperature is not supported with this model")).isFalse();
        assertThat(UsageLimits.reached("Read timed out")).isFalse();
        assertThat(UsageLimits.reached("max_tokens: 64000 > 32000, the maximum allowed")).isFalse();
        assertThat(UsageLimits.reached((String) null)).isFalse();
    }

    @Test
    void theChecksSkippedBecauseOfTheLimitAreSaidOnceInPlainWords() {
        // The turn ended on the limit, the review and vetting skipped said only in the agent's own prose.
        final String result = "{\"side_calls_unanswered\": [\"The review couldn't be had for 1 event type(s): "
                              + "Send-Message (" + LIMITED + "). Nothing of it is applied\", \"The vetting couldn't "
                              + "be had for 14 placement(s) (" + LIMITED + "): held back\", \"The focused look "
                              + "couldn't be had for 2 event type(s): A (no answer within 60 s)\"]}";

        final List<String> skipped = UsageLimits.skippedChecks(List.of(result, result));

        assertThat(skipped).containsExactly("the review (1 event type(s))", "the vetting (14 placement(s))");
        assertThat(UsageLimits.said(LIMITED, skipped)).isEqualTo(
                "The AI model's API usage limit has been reached, so this answer stopped here, and these checks "
                + "were skipped: the review (1 event type(s)); the vetting (14 placement(s)). Once access is back, "
                + "ask me to retry them.\n\n" + LIMITED);
        assertThat(UsageLimits.said(LIMITED, List.of())).startsWith("The AI model's API usage limit has been "
                                                                    + "reached, so this answer stopped here. Once "
                                                                    + "access is back, ask me to carry on.");
    }
}
