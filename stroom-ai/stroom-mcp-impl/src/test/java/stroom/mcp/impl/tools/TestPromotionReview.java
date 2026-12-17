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
import stroom.ai.impl.tools.time.UserTimeZones;

import org.junit.jupiter.api.Test;
import org.mockito.Mockito;

import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/// The form asking which streams a new version's filter reads at promotion ([PromotionReview#backfill]).
class TestPromotionReview {

    private final PromotionReview review = new PromotionReview(new Consent(() -> Mockito.mock(AiAuditLog.class)));

    @Test
    void inTheChatWhatABackfillDoesIsShownAboveAShortQuestion() {
        // Decided by the user 2026-12-17: form wording short, the detail in the chat before the form (the 2026-12-17
        // audit: a 306-character question).
        final BuildToolCalls.FormUser user = BuildToolCalls.user(Map.of("choice",
                "Everything (backfill): existing streams too")).showingTables();
        final ToolCallContext context = user.chatContext();

        final PromotionReview.Backfill backfill = review.backfill(BuildToolCalls.call(PromoteBuildTool.NAME, "{}"),
                context, "acme", UserTimeZones.preference(context));

        assertThat(backfill.everything()).isTrue();
        final String question = "Build 'acme' promotes a new version of a promoted pipeline. Which streams does the "
                                + "new version's filter read?";
        assertThat(user.seen()).containsExactly(question);
        assertThat(user.chat()).containsExactly("table: Enabled, a filter reading everything reprocesses the whole "
                                                + "feed, so both versions' Events exist for its old data. A feed no "
                                                + "earlier filter selects is read whole, its history too, whatever is "
                                                + "chosen.", "form: " + question);
    }

    @Test
    void aClientOverMcpIsShownTheDetailFirstThenAskedTheShortQuestion() {
        final BuildToolCalls.FormUser user = BuildToolCalls.user(Map.of("choice",
                "From now on (recommended): streams arriving after promotion"));
        final ToolCallContext context = user.context();

        ShownFirst.again(() -> review.backfill(BuildToolCalls.call(PromoteBuildTool.NAME, "{}"), context, "acme",
                UserTimeZones.preference(context)));

        // The detail shown first, over /mcp too (decided by the user 2026-12-17), the question short.
        assertThat(user.shown()).singleElement().asString().contains("Which streams does the new version's "
                                                                        + "filter read?")
                .doesNotContain("reprocesses the whole feed");
        assertThat(user.seen()).singleElement().asString().contains("reprocesses the whole feed");
    }
}
