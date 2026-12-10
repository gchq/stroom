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
import stroom.ai.impl.tools.accounts.AccountLinksKept.Entry;
import stroom.ai.impl.tools.accounts.AccountLinksKept.Kept;
import stroom.ai.impl.tools.instructions.AccountRules;
import stroom.ai.impl.tools.instructions.AccountRules.Kind;
import stroom.ai.impl.tools.instructions.AccountRules.Line;
import stroom.ai.impl.tools.instructions.AccountRules.Shape;
import stroom.util.shared.NullSafe;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

/// Whether another account is a person's own, where the person's accounts don't carry their person id (designed with
/// the user 2026-11-27). Applied in this order, the first that decides it winning:
///
/// 1. a link the user confirmed (or rejected) in the chat ([AccountLinksKept]);
/// 2. the `## Accounts` exceptions (`not linked:`, then `linked: a to b`);
/// 3. an identity source ([Identity]), where one is named and holds the account: linked where the person holds it,
///    not linked where another does; where a `never:` line or a naming rule would decide it otherwise, the identity
///    source decides and the disagreement is worth a look;
/// 4. a `never:` line (a shape never a person's own);
/// 5. a domain's shapes (the domain read from the account, or a domain field), then the shapes of any domain;
/// 6. the evidence: an elevation naming both, or behaviour confirming a name candidate (the person's account held
///    in the other, the two on the same host near in time on repeated days); a link the evidence made earlier in the
///    chat.
///
/// A name match alone never links. Every decision names the line, source or evidence that made it; a rule's link the
/// events never show together (no host shared, never near in time) is flagged as worth a look, as the rule is
/// applied as written.
public final class AccountLinking {

    /// The fewest links of one shape (confirmed by the user or the evidence) that offer it as a rule.
    public static final int OFFER_AT = 3;

    private AccountLinking() {
        // Static only.
    }

    /// @param candidates The other accounts found.
    /// @param own        The person's own accounts.
    /// @param lines      The `## Accounts` lines that apply (the AGENTS docs', the skill's).
    /// @param kept       The links kept in the chat.
    /// @return Each candidate's decision, in order.
    public static List<Decision> decide(final Collection<Candidate> candidates,
                                        final Collection<String> own,
                                        final List<Line> lines,
                                        final Kept kept) {
        return decide(candidates, own, lines, kept, null);
    }

    /// @param candidates The other accounts found.
    /// @param own        The person's own accounts.
    /// @param lines      The `## Accounts` lines that apply (the AGENTS docs', the skill's).
    /// @param kept       The links kept in the chat.
    /// @param identity   The identity source read, or null for none.
    /// @return Each candidate's decision, in order.
    public static List<Decision> decide(final Collection<Candidate> candidates,
                                        final Collection<String> own,
                                        final List<Line> lines,
                                        final Kept kept,
                                        final Identity identity) {
        final List<Decision> out = new ArrayList<>();
        for (final Candidate candidate : NullSafe.collection(candidates)) {
            out.add(decide(candidate, own, lines, kept, identity));
        }
        return out;
    }

    /// @param candidate Another account found.
    /// @param own       The person's own accounts.
    /// @param lines     The `## Accounts` lines that apply.
    /// @param kept      The links kept in the chat.
    /// @return Its decision.
    public static Decision decide(final Candidate candidate,
                                  final Collection<String> own,
                                  final List<Line> lines,
                                  final Kept kept) {
        return decide(candidate, own, lines, kept, null);
    }

    /// @param candidate Another account found.
    /// @param own       The person's own accounts.
    /// @param lines     The `## Accounts` lines that apply.
    /// @param kept      The links kept in the chat.
    /// @param identity  The identity source read, or null for none.
    /// @return Its decision.
    public static Decision decide(final Candidate candidate,
                                  final Collection<String> own,
                                  final List<Line> lines,
                                  final Kept kept,
                                  final Identity identity) {
        final Decision ruled = withoutTheUser(candidate, own, NullSafe.list(lines), kept == null
                ? Kept.NONE
                : kept, identity);
        final Optional<Entry> answered = (kept == null
                ? Kept.NONE
                : kept).answered(candidate.account(), own);
        if (answered.isEmpty()) {
            return ruled;
        }
        final Entry entry = answered.get();
        return new Decision(candidate.account(), entry.to(), entry.linked()
                ? Status.LINKED
                : Status.NOT_LINKED, Basis.CHAT, entry.linked()
                ? "the user's answer in this chat (theirs)"
                : "the user's answer in this chat (not theirs)", ruled.label(), null, candidate.evidence(), null,
                ruled.linked());
    }

    /// The `## Accounts` lines to offer from what was decided in the chat: a `not linked:` line for each link the
    /// user rejected that a rule or the evidence made, and a domain's rule for a shape [#OFFER_AT] or more links
    /// follow (confirmed by the user or the evidence, not already a rule's).
    ///
    /// @param decisions This call's decisions.
    /// @param kept      The links kept in the chat (after this call's).
    /// @param lines     The `## Accounts` lines that apply.
    /// @return The lines to offer, each with why.
    public static List<Offer> offers(final List<Decision> decisions, final Kept kept, final List<Line> lines) {
        final List<Offer> out = new ArrayList<>();
        for (final Decision decision : NullSafe.list(decisions)) {
            if (decision.basis() == Basis.CHAT && !decision.linked() && decision.otherwiseLinked()) {
                out.add(new Offer("- " + AccountRules.NOT_LINKED + ": " + decision.account(), "the user said "
                        + decision.account() + " isn't " + decision.to() + "'s, which "
                        + "a rule or the evidence would link"));
            }
        }
        // Each shape's accounts, by domain (lower case; empty for none written).
        final Map<String, Map<String, Set<String>>> byShape = new LinkedHashMap<>();
        final Map<String, String> domains = new LinkedHashMap<>();
        final List<String[]> links = new ArrayList<>();
        for (final Entry entry : (kept == null
                ? Kept.NONE
                : kept).entries()) {
            if (entry.linked()) {
                links.add(new String[]{entry.account(), entry.to()});
            }
        }
        for (final Decision decision : NullSafe.list(decisions)) {
            if (decision.linked() && decision.basis().confirms()) {
                links.add(new String[]{decision.account(), decision.to()});
            }
        }
        for (final String[] link : links) {
            final Optional<Shape> shape = Shape.of(AccountRules.bareOf(link[0]), AccountRules.bareOf(link[1]));
            if (shape.isEmpty()) {
                continue;
            }
            final String domain = NullSafe.string(AccountRules.domainOf(link[0]));
            final String key = domain.toLowerCase(Locale.ROOT);
            domains.putIfAbsent(key, domain);
            byShape.computeIfAbsent(key, k -> new LinkedHashMap<>())
                    .computeIfAbsent(shape.get().pattern(), k -> new LinkedHashSet<>())
                    .add(link[0].toLowerCase(Locale.ROOT));
        }
        byShape.forEach((key, shapes) -> shapes.forEach((pattern, accounts) -> {
            final String domain = domains.get(key);
            if (accounts.size() >= OFFER_AT && !ruled(pattern, domain, NullSafe.list(lines))) {
                final String line = domain.isEmpty()
                        ? "- " + AccountRules.ANY_DOMAIN + ": " + pattern
                        : "- domain " + domain + ": " + pattern;
                out.add(new Offer(line, accounts.size() + " accounts confirmed in this chat follow " + pattern
                                        + (domain.isEmpty()
                        ? ""
                        : " in " + domain) + " (" + String.join(", ", accounts.stream().sorted().limit(5).toList())
                                        + (accounts.size() > 5
                        ? ", ..."
                        : "") + ")"));
            }
        }));
        return out;
    }

    /// The logon ids given in a call that an `## Accounts` line or the identity source links to the first given (the
    /// person): each is still one of their other accounts, reported and labelled as linked, not one of their own
    /// (decided by the user 2026-11-29). Ids nothing would link stay their own, as does one the user said in the chat
    /// isn't theirs.
    ///
    /// @param given    The logon ids given, the person's first.
    /// @param lines    The `## Accounts` lines that apply.
    /// @param kept     The links kept in the chat.
    /// @param identity The identity source read, or null for none.
    /// @return The ids given that are linked accounts, in the order given; none where fewer than two are given.
    public static List<String> givenLinked(final List<String> given,
                                           final List<Line> lines,
                                           final Kept kept,
                                           final Identity identity) {
        final List<String> ids = NullSafe.list(given);
        if (ids.size() < 2) {
            return List.of();
        }
        final Kept chat = kept == null
                ? Kept.NONE
                : kept;
        final List<String> person = List.of(ids.getFirst());
        final List<String> linked = new ArrayList<>();
        for (final String id : ids.subList(1, ids.size())) {
            final Decision decision = withoutTheUser(new Candidate(id, null, null), person, NullSafe.list(lines),
                    Kept.NONE, identity);
            final boolean rejected = chat.answered(id, ids).map(entry -> !entry.linked()).orElse(false);
            if (decision.linked() && (decision.basis().rule() || decision.basis() == Basis.IDENTITY) && !rejected) {
                linked.add(id);
            }
        }
        // Each still linked against the ids that stay their own, as the later decision is made.
        final List<String> own = ids.stream().filter(id -> !linked.contains(id)).toList();
        return linked.stream()
                .filter(id -> decide(new Candidate(id, null, null), own, lines, chat, identity).linked())
                .toList();
    }

    // The decision without the user's answer in the chat: the exceptions, the identity source, never, the shapes,
    // then the evidence.
    private static Decision withoutTheUser(final Candidate candidate,
                                           final Collection<String> own,
                                           final List<Line> lines,
                                           final Kept kept,
                                           final Identity identity) {
        final String account = candidate.account();
        final Evidence evidence = candidate.evidence() == null
                ? Evidence.NONE
                : candidate.evidence();
        final String closest = closest(account, own);
        for (final Line line : lines) {
            if (line.kind() == Kind.NOT_LINKED && line.names().stream()
                    .anyMatch(name -> AccountRules.sameAccount(name, account))) {
                return decision(candidate, closest, Status.NOT_LINKED, Basis.EXCEPTION, line, null);
            }
        }
        for (final Line line : lines) {
            if (line.kind() != Kind.LINKED) {
                continue;
            }
            for (final AccountRules.Link link : line.links()) {
                if (AccountRules.sameAccount(link.account(), account)) {
                    final String to = NullSafe.collection(own).stream()
                            .filter(one -> AccountRules.sameAccount(one, link.to()))
                            .findFirst()
                            .orElse(null);
                    if (to != null) {
                        return decision(candidate, to, Status.LINKED, Basis.EXCEPTION, line, null);
                    }
                }
            }
        }
        if (identity != null) {
            final Optional<Decision> byIdentity = byIdentity(candidate, own, lines, identity, closest);
            if (byIdentity.isPresent()) {
                return byIdentity.get();
            }
        }
        final Decision ruled = byRule(candidate, own, lines, closest);
        if (ruled != null) {
            return ruled;
        }
        if (evidence.elevations() > 0) {
            return decision(candidate, closest, Status.LINKED, Basis.ELEVATION, null, null);
        }
        final boolean byName = byName(account, own);
        if (byName && evidence.behaviour()) {
            return decision(candidate, closest, Status.LINKED, Basis.BEHAVIOUR, null, null);
        }
        final Optional<Entry> earlier = kept.evidenced(account, own);
        if (earlier.isPresent()) {
            return new Decision(account, earlier.get().to(), Status.LINKED, Basis.EARLIER, NullSafe.nonBlankStringElse(
                    earlier.get().why(), "the evidence") + ", earlier in this chat", null, null, evidence, null,
                    true);
        }
        return decision(candidate, closest, Status.NOT_LINKED, byName
                ? Basis.NAME_ONLY
                : Basis.NONE, null, null);
    }

    // The identity source's decision, where it holds the account: linked where the person holds it, not linked where
    // another does; a never line's or a naming rule's other decision said as worth a look. Empty where it doesn't hold
    // the account (the rules and the evidence decide it).
    private static Optional<Decision> byIdentity(final Candidate candidate,
                                                 final Collection<String> own,
                                                 final List<Line> lines,
                                                 final Identity identity,
                                                 final String closest) {
        final String account = candidate.account();
        final List<Identity.Holding> holders = identity.holders(account);
        if (holders.isEmpty()) {
            return Optional.empty();
        }
        final Evidence evidence = candidate.evidence() == null
                ? Evidence.NONE
                : candidate.evidence();
        final Optional<Identity.Person> person = identity.personOf(own);
        final Decision ruled = byRule(candidate, own, lines, closest);
        final Optional<Identity.Holding> theirs = person.flatMap(one -> holders.stream()
                .filter(holding -> holding.person().id().equalsIgnoreCase(one.id()))
                .findFirst());
        if (theirs.isPresent()) {
            final Identity.Held held = theirs.get().held();
            final String to = NullSafe.collection(own).stream()
                    .filter(one -> theirs.get().person().held(one).isPresent())
                    .findFirst()
                    .orElse(closest);
            final String label = held.privileged()
                    ? "privileged"
                    : ruled != null && ruled.linked()
                            ? ruled.label()
                            : null;
            final String worth = ruled != null && !ruled.linked()
                    ? "the identity source holds it as " + theirs.get().person().id() + "'s, but the line "
                      + ruled.line().cited() + " says it isn't a person's own: worth a look"
                    : null;
            final Identity.Person holder = theirs.get().person();
            final String by = identity.describe() + ": held by person " + holder.id() + identity.seen(holder);
            return Optional.of(new Decision(account, to, Status.LINKED, Basis.IDENTITY, by, label, worth, evidence,
                    null, true));
        }
        final Identity.Person other = holders.getFirst().person();
        final String worth = ruled != null && ruled.linked()
                ? "the line " + ruled.line().cited() + " would link it to " + ruled.to() + ", but the identity source "
                  + "holds it as " + other.id() + "'s: worth a look"
                : null;
        final String by = identity.describe() + ": held by person " + other.id() + identity.seen(other)
                          + person.map(one -> ", not " + one.id()).orElse("");
        return Optional.of(new Decision(account, closest, Status.NOT_LINKED, Basis.IDENTITY, by, null, worth,
                evidence, null, false));
    }

    // The decision of a never line or a naming rule (a domain's shapes, then any domain's), or null if none decides.
    private static Decision byRule(final Candidate candidate,
                                   final Collection<String> own,
                                   final List<Line> lines,
                                   final String closest) {
        final String account = candidate.account();
        for (final Line line : lines) {
            if (line.never(account)) {
                return decision(candidate, closest, Status.NOT_LINKED, Basis.NEVER, line, null);
            }
        }
        final String domain = NullSafe.isNonBlankString(candidate.domain())
                ? candidate.domain()
                : AccountRules.domainOf(account);
        for (final Kind kind : List.of(Kind.DOMAIN, Kind.ANY_DOMAIN)) {
            for (final Line line : lines) {
                if (line.kind() != kind || (kind == Kind.DOMAIN && !AccountRules.sameDomain(line.domain(),
                        domain))) {
                    continue;
                }
                for (final Shape shape : line.shapes()) {
                    final Optional<String> base = shape.baseOf(AccountRules.bareOf(account));
                    final Optional<String> to = base.flatMap(found -> NullSafe.collection(own).stream()
                            .filter(one -> AccountRules.bareOf(one).equalsIgnoreCase(found)
                                           && !AccountRules.sameAccount(one, account))
                            .findFirst());
                    if (to.isPresent()) {
                        return decision(candidate, to.get(), Status.LINKED, kind == Kind.DOMAIN
                                ? Basis.DOMAIN_RULE
                                : Basis.ANY_DOMAIN_RULE, line, shape.label());
                    }
                }
            }
        }
        return null;
    }

    private static Decision decision(final Candidate candidate,
                                     final String to,
                                     final Status status,
                                     final Basis basis,
                                     final Line line,
                                     final String label) {
        final Evidence evidence = candidate.evidence() == null
                ? Evidence.NONE
                : candidate.evidence();
        final String by = switch (basis) {
            case EXCEPTION, DOMAIN_RULE, ANY_DOMAIN_RULE -> "the line " + line.cited();
            case NEVER -> "the line " + line.cited() + ": never a person's own";
            case ELEVATION -> evidence.elevations() + " event(s) naming both (one ran as the other)";
            case BEHAVIOUR -> "on the same host as " + to + " within " + (AccountEvidence.NEAR_MS / 60_000)
                              + " minutes on " + evidence.days().size() + " days";
            case NAME_ONLY -> "a name match alone (" + AccountRules.bareOf(to) + " in " + candidate.account()
                              + "): not on the same host as " + to + " within " + (AccountEvidence.NEAR_MS / 60_000)
                              + " minutes on " + AccountEvidence.MIN_DAYS + " or more days" + (evidence.days()
                    .isEmpty()
                    ? ""
                    : " (on " + evidence.days().size() + ")");
            case NONE -> "nothing links it";
            case CHAT, EARLIER, IDENTITY -> "";
        };
        // A rule's link the events never show together is worth a look: the rule is applied as written.
        final String worth = status == Status.LINKED && basis.rule() && candidate.evidence() != null
                             && !evidence.seenTogether()
                ? "linked by a rule, but never seen with " + to + " in the period (no host shared, never within "
                  + (AccountEvidence.NEAR_MS / 60_000) + " minutes): worth a look"
                : null;
        return new Decision(candidate.account(), to, status, basis, by, label, worth, evidence, line,
                status == Status.LINKED);
    }

    private static boolean byName(final String account, final Collection<String> own) {
        return NullSafe.collection(own).stream()
                .anyMatch(one -> Shape.of(AccountRules.bareOf(account), AccountRules.bareOf(one)).isPresent());
    }

    // The person's account the other is most like: the one whose name it holds (the longest), else the first.
    private static String closest(final String account, final Collection<String> own) {
        final List<String> owned = List.copyOf(NullSafe.collection(own));
        return owned.stream()
                .filter(one -> Shape.of(AccountRules.bareOf(account), AccountRules.bareOf(one)).isPresent())
                .max(Comparator.comparingInt(one -> AccountRules.bareOf(one).length()))
                .orElse(owned.isEmpty()
                        ? null
                        : owned.getFirst());
    }

    private static boolean ruled(final String pattern, final String domain, final List<Line> lines) {
        return lines.stream().anyMatch(line -> (line.kind() == Kind.ANY_DOMAIN
                                                || (line.kind() == Kind.DOMAIN && AccountRules.sameDomain(
                line.domain(), domain)))
                                               && line.shapes().stream()
                                                       .anyMatch(shape -> shape.pattern().equalsIgnoreCase(pattern)));
    }


    // --------------------------------------------------------------------------------


    /// Whether an account is the person's.
    public enum Status {
        /// Linked: the person's own.
        LINKED,
        /// Not linked.
        NOT_LINKED
    }


    // --------------------------------------------------------------------------------


    /// What decided it.
    public enum Basis {
        /// The user, in the chat.
        CHAT,
        /// A `not linked:` or `linked:` line.
        EXCEPTION,
        /// An identity source: the person holds it, or another does.
        IDENTITY,
        /// A `never:` line.
        NEVER,
        /// A domain's shapes.
        DOMAIN_RULE,
        /// The shapes of any domain.
        ANY_DOMAIN_RULE,
        /// An elevation naming both.
        ELEVATION,
        /// The behaviour, confirming a name candidate.
        BEHAVIOUR,
        /// The evidence of an earlier call in the chat.
        EARLIER,
        /// A name match alone: not a link.
        NAME_ONLY,
        /// Nothing.
        NONE;

        /// @return True for a line's link (applied as written, whatever the events show).
        public boolean rule() {
            return this == EXCEPTION || this == DOMAIN_RULE || this == ANY_DOMAIN_RULE;
        }

        /// @return True for a link the user or the evidence confirmed (not a rule's), as a shape to offer counts.
        public boolean confirms() {
            return this == CHAT || this == ELEVATION || this == BEHAVIOUR || this == EARLIER;
        }
    }


    // --------------------------------------------------------------------------------


    /// Another account found beside the person's.
    ///
    /// @param account  The account, as the source holds it.
    /// @param domain   Its domain from a domain field, or null to read it from the account.
    /// @param evidence What its events say; null where they weren't read (an aggregate's account).
    public record Candidate(String account, String domain, Evidence evidence) {

    }


    // --------------------------------------------------------------------------------


    /// Whether another account is the person's, and why.
    ///
    /// @param account         The account.
    /// @param to              The person's account it is (or would be) linked to.
    /// @param status          Linked or not.
    /// @param basis           What decided it.
    /// @param by              The line or evidence that decided it, in words.
    /// @param label           What the account is by the line's shape (e.g. `admin`), or null.
    /// @param worthALook      Why a rule's link is worth a look (never seen together), or null.
    /// @param evidence        What its events say.
    /// @param line            The line that decided it, or null.
    /// @param otherwiseLinked True if, without the user's answer, a rule or the evidence links it.
    public record Decision(String account,
                           String to,
                           Status status,
                           Basis basis,
                           String by,
                           String label,
                           String worthALook,
                           Evidence evidence,
                           Line line,
                           boolean otherwiseLinked) {

        /// @return True if linked.
        public boolean linked() {
            return status == Status.LINKED;
        }

        /// @return True if the user could be asked: a name candidate nothing decided.
        public boolean askable() {
            return basis == Basis.NAME_ONLY;
        }

        /// @return It as a result says it, e.g. "jsmith_a: linked to jsmith (admin) by the line '...'".
        public String describe() {
            return account + ": " + (linked()
                    ? "linked to " + to
                    : "not linked") + (label == null
                    ? ""
                    : " (" + label + ")") + (NullSafe.isBlankString(by)
                    ? ""
                    : ", by " + by) + (worthALook == null
                    ? ""
                    : "; " + worthALook);
        }
    }


    // --------------------------------------------------------------------------------


    /// An `## Accounts` line to offer.
    ///
    /// @param line The line, e.g. `- not linked: jsmith1`.
    /// @param why  Why it is offered.
    public record Offer(String line, String why) {

    }
}
