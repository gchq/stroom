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

package stroom.ai.impl.tools.accounts;

import stroom.ai.impl.tools.accounts.AccountEvidence.Evidence;
import stroom.ai.impl.tools.accounts.AccountLinking.Basis;
import stroom.ai.impl.tools.accounts.AccountLinking.Candidate;
import stroom.ai.impl.tools.accounts.AccountLinking.Decision;
import stroom.ai.impl.tools.accounts.AccountLinksKept.By;
import stroom.ai.impl.tools.accounts.AccountLinksKept.Entry;
import stroom.ai.impl.tools.accounts.AccountLinksKept.Kept;
import stroom.ai.impl.tools.accounts.Identity.Row;
import stroom.ai.impl.tools.instructions.AccountRules;
import stroom.ai.impl.tools.instructions.AccountRules.Line;
import stroom.ai.impl.tools.instructions.IdentityLine;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/// The identity source's place in the precedence (decided by the user 2026-11-27): after the user's word in the chat
/// and the exceptions, before `never:` and the naming rules; where it and a rule disagree it decides, and the
/// disagreement is worth a look; where it doesn't hold an account, the rules and the evidence decide as before.
class TestAccountLinkingIdentity {

    private static final List<String> OWN = List.of("jsmith");
    private static final IdentityLine LINE = IdentityLine.parse("- identity: Elastic Index People, person Id, "
                                                                + "accounts Login, privileged Admin",
            "the AGENTS doc in /").orElseThrow();
    private static final Identity IDENTITY = Identity.of(LINE, "Elastic Index People {u}", List.of(
            new Row("P1", "jsmith", null, null),
            new Row("P1", "ops-js", true, null),
            new Row("P1", "svc_js", null, null),
            new Row("P2", "adoe", null, null),
            new Row("P2", "jsmith_a", null, null)), List.of());

    @Test
    void anAccountThePersonHoldsIsLinkedByTheSourceWhateverItsName() {
        final Decision decision = decide("ops-js", List.of(), Kept.NONE);

        assertThat(decision.linked()).isTrue();
        assertThat(decision.basis()).isEqualTo(Basis.IDENTITY);
        assertThat(decision.to()).isEqualTo("jsmith");
        assertThat(decision.label()).isEqualTo("privileged");
        assertThat(decision.by()).isEqualTo("the identity source '- identity: Elastic Index People, person Id, "
                                            + "accounts Login, privileged Admin' (the AGENTS doc in /): held by "
                                            + "person P1");
        assertThat(decision.worthALook()).isNull();
    }

    @Test
    void whereTheSourceAndANamingRuleDisagreeTheSourceDecidesAndItIsWorthALook() {
        final List<Line> lines = AccountRules.parse("- any domain: admin {user}_a\n- never: svc_*", "the doc");

        // The rule would link jsmith_a to jsmith; the source holds it as P2's.
        final Decision another = decide("jsmith_a", lines, Kept.NONE);
        // A never line says svc_js is no one's own; the source holds it as jsmith's.
        final Decision never = decide("svc_js", lines, Kept.NONE);

        assertThat(another.linked()).isFalse();
        assertThat(another.basis()).isEqualTo(Basis.IDENTITY);
        assertThat(another.by()).endsWith("held by person P2, not P1");
        assertThat(another.worthALook()).isEqualTo("the line '- any domain: admin {user}_a' (the doc) would link it "
                                                   + "to jsmith, but the identity source holds it as P2's: worth a "
                                                   + "look");
        assertThat(never.linked()).isTrue();
        assertThat(never.basis()).isEqualTo(Basis.IDENTITY);
        assertThat(never.worthALook()).isEqualTo("the identity source holds it as P1's, but the line '- never: "
                                                 + "svc_*' (the doc) says it isn't a person's own: worth a look");
    }

    @Test
    void theUsersWordAndTheExceptionsComeBeforeTheSource() {
        final List<Line> lines = AccountRules.parse("- not linked: ops-js\n- linked: jsmith_a to jsmith", "the doc");

        final Decision notLinked = decide("ops-js", lines, Kept.NONE);
        final Decision linked = decide("jsmith_a", lines, Kept.NONE);
        final Decision chat = decide("ops-js", List.of(), new Kept(List.of(new Entry("ops-js", "jsmith", false,
                By.USER, null))));

        assertThat(notLinked.basis()).isEqualTo(Basis.EXCEPTION);
        assertThat(notLinked.linked()).isFalse();
        assertThat(linked.basis()).isEqualTo(Basis.EXCEPTION);
        assertThat(linked.linked()).isTrue();
        assertThat(chat.basis()).isEqualTo(Basis.CHAT);
        assertThat(chat.linked()).isFalse();
        // Without the user's word, the source would link it: a not linked line is offered.
        assertThat(chat.otherwiseLinked()).isTrue();
    }

    @Test
    void anAccountTheSourceDoesntHoldIsLeftToTheRulesAndTheEvidence() {
        final List<Line> lines = AccountRules.parse("- any domain: {user}-adm", "the doc");

        final Decision ruled = decide("jsmith-adm", lines, Kept.NONE);
        final Decision nameOnly = decide("jsmith1", List.of(), Kept.NONE);
        final Decision withoutSource = AccountLinking.decide(new Candidate("ops-js", null, Evidence.NONE), OWN,
                List.of(), Kept.NONE, null);

        assertThat(ruled.basis()).isEqualTo(Basis.ANY_DOMAIN_RULE);
        assertThat(ruled.linked()).isTrue();
        assertThat(nameOnly.basis()).isEqualTo(Basis.NAME_ONLY);
        assertThat(withoutSource.basis()).isEqualTo(Basis.NONE);
    }

    @Test
    void anAccountHeldByAnotherWhileThePersonIsInNoOnesIsNotLinked() {
        final Decision decision = AccountLinking.decide(new Candidate("adoe", null, Evidence.NONE),
                List.of("stranger"), List.of(), Kept.NONE, IDENTITY);

        assertThat(decision.linked()).isFalse();
        assertThat(decision.by()).endsWith("held by person P2");
    }

    @Test
    void aLogonIdGivenThatTheSourceHoldsAsThePersonsIsALinkedAccountAndOneAnotherHoldsIsNot() {
        final List<Line> lines = AccountRules.parse("- any domain: admin {user}_a", "the doc");

        assertThat(AccountLinking.givenLinked(List.of("jsmith", "ops-js"), List.of(), Kept.NONE, IDENTITY))
                .containsExactly("ops-js");
        // The rule would link jsmith_a, but the source holds it as P2's: given, it stays as the call gave it.
        assertThat(AccountLinking.givenLinked(List.of("jsmith", "jsmith_a"), lines, Kept.NONE, IDENTITY)).isEmpty();
    }

    private static Decision decide(final String account, final List<Line> lines, final Kept kept) {
        return AccountLinking.decide(new Candidate(account, null, Evidence.NONE), OWN, lines, kept, IDENTITY);
    }
}
