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
import stroom.ai.impl.tools.accounts.AccountLinking.Offer;
import stroom.ai.impl.tools.accounts.AccountLinking.Status;
import stroom.ai.impl.tools.accounts.AccountLinksKept.By;
import stroom.ai.impl.tools.accounts.AccountLinksKept.Entry;
import stroom.ai.impl.tools.accounts.AccountLinksKept.Kept;
import stroom.ai.impl.tools.instructions.AccountRules;
import stroom.ai.impl.tools.instructions.AccountRules.Line;

import org.junit.jupiter.api.Test;

import java.time.LocalDate;
import java.util.List;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.tuple;

/// Whether another account is a person's own: the precedence of the user's word, the exceptions, never, a domain's
/// shapes and any domain's, then the evidence; a name match alone never a link; a rule's link never seen together
/// worth a look; and the lines offered from what the chat confirmed.
class TestAccountLinking {

    private static final List<String> OWN = List.of("jsmith");
    private static final Evidence TOGETHER = new Evidence(12, Set.of(LocalDate.of(2026, 11, 10),
            LocalDate.of(2026, 11, 11)), Set.of("ws-01"), true, 0);
    private static final Evidence APART = new Evidence(3, Set.of(), Set.of(), false, 0);
    private static final Evidence ONE_DAY = new Evidence(3, Set.of(LocalDate.of(2026, 11, 10)), Set.of("ws-01"),
            true, 0);

    @Test
    void aDomainsShapeLinksAnAccountOfThatDomainNamingTheLine() {
        final List<Line> lines = lines("- domain CORP: admin {user}_a, admin adm-{user}");

        final Decision linked = decide("CORP\\jsmith_a", null, TOGETHER, lines, Kept.NONE);
        final Decision prefix = decide("adm-jsmith@corp.example", null, TOGETHER, lines, Kept.NONE);
        final Decision otherDomain = decide("LAB\\jsmith_a", null, TOGETHER, lines, Kept.NONE);
        final Decision noDomain = decide("jsmith_a", null, APART, lines, Kept.NONE);
        final Decision byField = decide("jsmith_a", "CORP", TOGETHER, lines, Kept.NONE);

        assertThat(linked.status()).isEqualTo(Status.LINKED);
        assertThat(linked.basis()).isEqualTo(Basis.DOMAIN_RULE);
        assertThat(linked.to()).isEqualTo("jsmith");
        assertThat(linked.label()).isEqualTo("admin");
        assertThat(linked.by()).isEqualTo("the line '- domain CORP: admin {user}_a, admin adm-{user}' (doc)");
        assertThat(linked.worthALook()).isNull();
        assertThat(prefix.basis()).isEqualTo(Basis.DOMAIN_RULE);
        // Another domain's, and one with no domain written, aren't the rule's: the name alone doesn't link them.
        assertThat(otherDomain.basis()).isEqualTo(Basis.BEHAVIOUR);
        assertThat(noDomain.status()).isEqualTo(Status.NOT_LINKED);
        assertThat(noDomain.basis()).isEqualTo(Basis.NAME_ONLY);
        assertThat(noDomain.askable()).isTrue();
        // A domain field mapped by ## Fields gives the domain where the account is written without one.
        assertThat(byField.basis()).isEqualTo(Basis.DOMAIN_RULE);
    }

    @Test
    void aRulesLinkNeverSeenTogetherIsWorthALookAndStillLinked() {
        final Decision decision = decide("jsmith_a", null, APART, lines("- any domain: {user}_a"), Kept.NONE);

        assertThat(decision.status()).isEqualTo(Status.LINKED);
        assertThat(decision.basis()).isEqualTo(Basis.ANY_DOMAIN_RULE);
        assertThat(decision.worthALook()).isEqualTo("linked by a rule, but never seen with jsmith in the period (no "
                                                    + "host shared, never within 15 minutes): worth a look");
        assertThat(decision.describe()).isEqualTo("jsmith_a: linked to jsmith, by the line '- any domain: {user}_a' "
                                                  + "(doc); " + decision.worthALook());
        // Where its events weren't read (an aggregate's account), nothing is said of being seen together.
        assertThat(AccountLinking.decide(new Candidate("jsmith_a", null, null), OWN, lines("- any domain: {user}_a"),
                Kept.NONE).worthALook()).isNull();
    }

    @Test
    void theLinesApplyInTheirPrecedenceEachNamingTheLineThatDecided() {
        final List<Line> lines = lines("""
                - any domain: {user}_a, svc_{user}
                - domain CORP: {user}_ops
                - never: svc_*, *_ops
                - not linked: jsmith_a
                - linked: svc_jsmith to jsmith, ops7 to jsmith, bob_a to bob
                """);

        // not linked beats the shape of any domain.
        assertThat(decide("jsmith_a", null, TOGETHER, lines, Kept.NONE)).extracting(Decision::status,
                Decision::basis, Decision::by).containsExactly(Status.NOT_LINKED, Basis.EXCEPTION,
                "the line '- not linked: jsmith_a' (doc)");
        // linked beats never.
        assertThat(decide("svc_jsmith", null, APART, lines, Kept.NONE)).extracting(Decision::status,
                Decision::basis).containsExactly(Status.LINKED, Basis.EXCEPTION);
        // never beats a domain's shape, and the behaviour.
        assertThat(decide("CORP\\jsmith_ops", null, TOGETHER, lines, Kept.NONE)).extracting(Decision::status,
                Decision::basis, Decision::by).containsExactly(Status.NOT_LINKED, Basis.NEVER,
                "the line '- never: svc_*, *_ops' (doc): never a person's own");
        // A linked line names any account, not only one holding the person's name.
        assertThat(decide("ops7", null, APART, lines, Kept.NONE).linked()).isTrue();
        // A linked line for someone else's account links nothing of theirs.
        assertThat(decide("bob_a", null, APART, lines, Kept.NONE)).extracting(Decision::status, Decision::basis)
                .containsExactly(Status.NOT_LINKED, Basis.NONE);
    }

    @Test
    void theUsersWordInTheChatComesBeforeEveryLine() {
        final List<Line> lines = lines("- not linked: jsmith_a\n- any domain: {user}-x");
        final Kept kept = new Kept(List.of(new Entry("jsmith_a", "jsmith", true, By.USER, null),
                new Entry("jsmith-x", "jsmith", false, By.USER, null)));

        final Decision confirmed = decide("jsmith_a", null, APART, lines, kept);
        final Decision rejected = decide("jsmith-x", null, TOGETHER, lines, kept);

        assertThat(confirmed).extracting(Decision::status, Decision::basis, Decision::by).containsExactly(
                Status.LINKED, Basis.CHAT, "the user's answer in this chat (theirs)");
        assertThat(confirmed.otherwiseLinked()).isFalse();
        assertThat(rejected).extracting(Decision::status, Decision::basis).containsExactly(Status.NOT_LINKED,
                Basis.CHAT);
        assertThat(rejected.otherwiseLinked()).isTrue();
        // Another person's answer is theirs, not this person's.
        assertThat(AccountLinking.decide(new Candidate("jsmith_a", null, APART), List.of("adoe"), lines, kept)
                .basis()).isEqualTo(Basis.EXCEPTION);
    }

    @Test
    void aNameMatchAloneNeverLinksAndTheEvidenceDoes() {
        final Decision alone = decide("jsmith1", null, ONE_DAY, List.of(), Kept.NONE);
        final Decision behaviour = decide("jsmith1", null, TOGETHER, List.of(), Kept.NONE);
        final Decision elevated = decide("root7", null, APART.withElevations(3), List.of(), Kept.NONE);
        final Decision unrelated = decide("bob", null, TOGETHER, List.of(), Kept.NONE);
        final Decision earlier = decide("ops7", null, APART, List.of(), new Kept(List.of(new Entry("ops7", "jsmith",
                true, By.EVIDENCE, "4 event(s) naming both (one ran as the other)"))));

        assertThat(alone).extracting(Decision::status, Decision::basis).containsExactly(Status.NOT_LINKED,
                Basis.NAME_ONLY);
        assertThat(alone.by()).isEqualTo("a name match alone (jsmith in jsmith1): not on the same host as jsmith "
                                         + "within 15 minutes on 2 or more days (on 1)");
        assertThat(behaviour).extracting(Decision::status, Decision::basis, Decision::by).containsExactly(
                Status.LINKED, Basis.BEHAVIOUR, "on the same host as jsmith within 15 minutes on 2 days");
        assertThat(elevated).extracting(Decision::status, Decision::basis, Decision::by).containsExactly(
                Status.LINKED, Basis.ELEVATION, "3 event(s) naming both (one ran as the other)");
        // Behaviour alone, with no name in common, isn't a link: someone else at the same desk.
        assertThat(unrelated).extracting(Decision::status, Decision::basis).containsExactly(Status.NOT_LINKED,
                Basis.NONE);
        assertThat(unrelated.askable()).isFalse();
        assertThat(earlier).extracting(Decision::status, Decision::basis, Decision::by).containsExactly(
                Status.LINKED, Basis.EARLIER, "4 event(s) naming both (one ran as the other), earlier in this chat");
    }

    @Test
    void aRejectedLinkOffersANotLinkedLineAndSeveralConfirmedOfOneShapeOfferADomainRule() {
        final List<Line> lines = lines("- never: svc_*");
        final Kept kept = new Kept(List.of(
                new Entry("CORP\\adoe_a", "CORP\\adoe", true, By.USER, null),
                new Entry("CORP\\bkim_a", "bkim", true, By.EVIDENCE, "behaviour"),
                new Entry("CORP\\jsmith-x", "jsmith", false, By.USER, null)));
        final List<Decision> decisions = List.of(
                AccountLinking.decide(new Candidate("CORP\\cli_a", null, TOGETHER), List.of("cli"), lines,
                        Kept.NONE),
                AccountLinking.decide(new Candidate("CORP\\jsmith-x", null, TOGETHER), OWN,
                        lines("- domain CORP: {user}-x"), kept));

        final List<Offer> offers = AccountLinking.offers(decisions, kept, lines);

        assertThat(offers).extracting(Offer::line).containsExactly("- not linked: CORP\\jsmith-x",
                "- domain CORP: {user}_a");
        assertThat(offers.getLast().why()).isEqualTo("3 accounts confirmed in this chat follow {user}_a in CORP "
                                                     + "(corp\\adoe_a, corp\\bkim_a, corp\\cli_a)");
        // A shape a line already gives isn't offered again, nor one too few follow.
        assertThat(AccountLinking.offers(decisions, kept, lines("- domain CORP: {user}_a"))).extracting(Offer::line)
                .containsExactly("- not linked: CORP\\jsmith-x");
        assertThat(AccountLinking.offers(List.of(), new Kept(kept.entries().subList(0, 2)), lines)).isEmpty();
        // With no domain written, the rule offered is for any domain.
        assertThat(AccountLinking.offers(List.of(), new Kept(List.of(
                new Entry("adoe.x", "adoe", true, By.USER, null),
                new Entry("bkim.x", "bkim", true, By.USER, null),
                new Entry("cli.x", "cli", true, By.EVIDENCE, null))), List.of())).extracting(Offer::line)
                .containsExactly("- any domain: {user}.x");
    }

    @Test
    void eachCandidateIsDecidedInOrder() {
        final List<Decision> decisions = AccountLinking.decide(List.of(new Candidate("jsmith_a", null, TOGETHER),
                new Candidate("svc_x", null, TOGETHER)), OWN, lines("- never: svc_*"), null);

        assertThat(decisions).extracting(Decision::account, Decision::basis).containsExactly(
                tuple("jsmith_a", Basis.BEHAVIOUR), tuple("svc_x", Basis.NEVER));
    }

    @Test
    void aLogonIdGivenThatALineLinksToTheFirstIsALinkedAccountAndTheRestStayTheirOwn() {
        final List<Line> lines = lines("""
                - any domain: admin {user}_a
                - linked: ops-js to jsmith
                - never: svc_*""");

        assertThat(AccountLinking.givenLinked(List.of("jsmith", "jsmith_a", "bob", "ops-js", "svc_jsmith"), lines,
                Kept.NONE, null)).containsExactly("jsmith_a", "ops-js");
        // Only the first is the person: one given alone, or the person's admin account given first, links nothing.
        assertThat(AccountLinking.givenLinked(List.of("jsmith_a"), lines, Kept.NONE, null)).isEmpty();
        assertThat(AccountLinking.givenLinked(List.of("jsmith_a", "jsmith"), lines, Kept.NONE, null)).isEmpty();
        assertThat(AccountLinking.givenLinked(null, lines, Kept.NONE, null)).isEmpty();
        // Without a line, nothing links an id given: the evidence isn't read before the call's own ids are.
        assertThat(AccountLinking.givenLinked(List.of("jsmith", "jsmith_a"), List.of(), Kept.NONE, null)).isEmpty();
    }

    @Test
    void aLogonIdGivenThatTheUserSaidInTheChatIsntTheirsStaysTheirOwn() {
        final Kept kept = new Kept(List.of(new Entry("jsmith_a", "jsmith", false, By.USER, null)));

        assertThat(AccountLinking.givenLinked(List.of("jsmith", "jsmith_a"), lines("- any domain: admin {user}_a"),
                kept, null)).isEmpty();
    }

    private static Decision decide(final String account,
                                   final String domain,
                                   final Evidence evidence,
                                   final List<Line> lines,
                                   final Kept kept) {
        return AccountLinking.decide(new Candidate(account, domain, evidence), OWN, lines, kept);
    }

    private static List<Line> lines(final String text) {
        return AccountRules.parse(text.lines().map(line -> line.startsWith("-")
                ? line
                : "- " + line).reduce("", (a, b) -> a + b + "\n"), "doc");
    }
}
