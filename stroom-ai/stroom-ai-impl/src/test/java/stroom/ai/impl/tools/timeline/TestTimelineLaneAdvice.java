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

package stroom.ai.impl.tools.timeline;

import stroom.ai.impl.tools.accounts.AccountLinking;
import stroom.ai.impl.tools.accounts.AccountLinking.Decision;
import stroom.ai.impl.tools.timeline.TimelineLaneAdvice.Advice;
import stroom.ai.impl.tools.timeline.TimelineLaneAdvice.Option;
import stroom.ai.impl.tools.timeline.TimelineLanes.Candidate;
import stroom.ai.impl.tools.timeline.TimelineLanes.Values;
import stroom.ai.impl.tools.timeline.TimelineSpans.Span;

import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/// What the detail view's lanes are recommended to be: asked where the default (by host) collapses, account first
/// where the person has several accounts (linked ones, or a person-read source's logon accounts), else the candidate
/// with few values covering most events.
class TestTimelineLaneAdvice {

    private static final Values ONE_ACCOUNT = new Values("pat", Map.of("e1", "pat", "e2", "pat"), Map.of(),
            Map.of(), Map.of());
    private static final List<Candidate> CANDIDATES = List.of(new Candidate("application", 4, 0.98),
            new Candidate("url", 3, 0.6), new Candidate("host", 1, 1.0), new Candidate("account", 1, 1.0));

    @Test
    void oneHostCollapsesAndAsksTheBestCandidateFirstThenCombinedAndKeepingHost() {
        final Advice advice = TimelineLaneAdvice.advise(spans("ws-09", 12), ONE_ACCOUNT, CANDIDATES, List.of(),
                false);

        assertThat(advice.collapsed()).isTrue();
        assertThat(advice.asks()).isTrue();
        assertThat(advice.why()).isEqualTo("all 12 span(s) are on one host (ws-09), so the actions view would be "
                                           + "one lane");
        assertThat(advice.recommended()).extracting(Option::lanes).containsExactly("application");
        assertThat(advice.choices()).extracting(Option::said).containsExactly(
                "application (4 values, 98% of events) (recommended)",
                "url (3 values, 60% of events)",
                "combined (one lane, each bar naming its host, source and account)",
                "keep host (1 lane)");
    }

    @Test
    void oneHostHoldingNinetyPercentOfTheSpansCollapsesAndLessDoesNot() {
        final List<Span> nearly = new ArrayList<>(spans("ws-09", 9));
        nearly.addAll(spans("ws-10", 1));
        final Advice ninety = TimelineLaneAdvice.advise(nearly, ONE_ACCOUNT, CANDIDATES, List.of(), false);
        assertThat(ninety.asks()).isTrue();
        assertThat(ninety.why()).isEqualTo("90% of the 10 spans are on one host (ws-09), so the actions view would "
                                           + "be nearly one lane");
        assertThat(ninety.choices()).last().extracting(Option::said).isEqualTo("keep host (2 lanes)");

        final List<Span> several = new ArrayList<>(spans("ws-09", 8));
        several.addAll(spans("ws-10", 2));
        final Advice eighty = TimelineLaneAdvice.advise(several, ONE_ACCOUNT, CANDIDATES, List.of(), false);
        assertThat(eighty.collapsed()).isFalse();
        assertThat(eighty.asks()).isFalse();
        // Still recommended, for the result to name.
        assertThat(eighty.recommended()).extracting(Option::lanes).containsExactly("application");
    }

    @Test
    void linkedAccountsAreRecommendedFirst() {
        final Decision admin = new Decision("adm-pat", "pat", AccountLinking.Status.LINKED,
                AccountLinking.Basis.EXCEPTION, "a line", null, null, null, null, false);
        final Values accounts = new Values("pat", Map.of("e1", "pat", "e2", "pat", "e3", "adm-pat"), Map.of(),
                Map.of(), Map.of());
        final List<Candidate> candidates = List.of(new Candidate("application", 4, 0.98),
                new Candidate("account", 2, 1.0), new Candidate("host", 1, 1.0));

        final Advice advice = TimelineLaneAdvice.advise(spans("ws-09", 5), accounts, candidates, List.of(admin),
                false);

        assertThat(advice.recommended()).extracting(Option::said).containsExactly(
                "account (2 accounts: pat, adm-pat)", "application (4 values, 98% of events)");
        assertThat(advice.choices()).extracting(Option::lanes).containsExactly("account", "application",
                "combined", "host");
    }

    @Test
    void theLogonAccountsOfASourceReadByPersonIdAreRecommendedFirstAsLinkedOnesAre() {
        final Values accounts = new Values("P1", Map.of("e1", "pat", "e2", "pat", "e3", "adm-pat"), Map.of(),
                Map.of(), Map.of());
        final List<Candidate> candidates = List.of(new Candidate("application", 4, 0.98),
                new Candidate("account", 2, 1.0), new Candidate("host", 1, 1.0));

        final Advice advice = TimelineLaneAdvice.advise(spans("ws-09", 5), accounts, candidates, List.of(), true);

        assertThat(advice.recommended()).extracting(Option::said).containsExactly(
                "account (2 accounts: pat, adm-pat)", "application (4 values, 98% of events)");

        // Without the account field (the person id alone) or linked accounts: account isn't recommended.
        final Advice byPersonId = TimelineLaneAdvice.advise(spans("ws-09", 5), accounts, candidates, List.of(),
                false);
        assertThat(byPersonId.recommended()).extracting(Option::lanes).containsExactly("application");

        // One account only: nothing to tell apart.
        assertThat(TimelineLaneAdvice.advise(spans("ws-09", 5), ONE_ACCOUNT, candidates, List.of(), true)
                .recommended()).extracting(Option::lanes).containsExactly("application");
    }

    @Test
    void nothingIsAskedWhereNoCandidateFitsOrCoversMostEvents() {
        final Advice none = TimelineLaneAdvice.advise(spans("ws-09", 5), ONE_ACCOUNT, List.of(
                new Candidate("host", 1, 1.0), new Candidate("account", 1, 1.0), new Candidate("ip", 400, 1.0)),
                List.of(), false);
        assertThat(none.collapsed()).isTrue();
        assertThat(none.asks()).isFalse();
        assertThat(none.recommended()).isEmpty();

        // A field few events have is offered, not recommended.
        final Advice rare = TimelineLaneAdvice.advise(spans("ws-09", 5), ONE_ACCOUNT, List.of(
                new Candidate("vpn.zone", 2, 0.1)), List.of(), false);
        assertThat(rare.asks()).isFalse();
        assertThat(rare.others()).extracting(Option::lanes).containsExactly("vpn.zone");

        // No spans: nothing collapsed.
        assertThat(TimelineLaneAdvice.advise(List.of(), ONE_ACCOUNT, CANDIDATES, List.of(), false).collapsed())
                .isFalse();
    }

    private static List<Span> spans(final String lane, final int count) {
        final List<Span> spans = new ArrayList<>();
        for (int i = 0; i < count; i++) {
            spans.add(new Span(i + 1, TimelineSpans.Kind.ACTIVITY, 1_000L, 2_000L, "WINWORD.EXE", lane, lane,
                    "Endpoint", List.of("e1"), "time", "", false, Map.of(), "", null, null, null));
        }
        return spans;
    }
}
