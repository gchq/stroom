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

import stroom.ai.api.ElasticKeyStreams;
import stroom.ai.api.ElasticKeyStreams.KeyCount;
import stroom.ai.api.ElasticKeyStreams.KeyField;
import stroom.ai.api.ElasticKeyStreams.KeyPage;
import stroom.ai.api.ElasticKeyStreams.KeyRange;
import stroom.ai.api.ElasticKeyStreams.KeyRequest;
import stroom.ai.api.ElasticKeyStreams.Refusal;
import stroom.ai.api.ElasticKeyStreams.Side;
import stroom.ai.api.ElasticKeyStreams.Transform;
import stroom.ai.impl.tools.accounts.AccountEvidence;
import stroom.ai.impl.tools.accounts.AccountEvidence.Evidence;
import stroom.ai.impl.tools.accounts.AccountEvidence.Seen;
import stroom.ai.impl.tools.accounts.AccountLinking;
import stroom.ai.impl.tools.accounts.AccountLinking.Basis;
import stroom.ai.impl.tools.accounts.AccountLinking.Candidate;
import stroom.ai.impl.tools.accounts.AccountLinking.Decision;
import stroom.ai.impl.tools.accounts.AccountLinking.Offer;
import stroom.ai.impl.tools.accounts.AccountLinksKept;
import stroom.ai.impl.tools.accounts.AccountLinksKept.By;
import stroom.ai.impl.tools.accounts.AccountLinksKept.Entry;
import stroom.ai.impl.tools.accounts.AccountLinksKept.Kept;
import stroom.ai.impl.tools.accounts.Identity;
import stroom.ai.impl.tools.accounts.IdentitySources;
import stroom.ai.impl.tools.instructions.AccountRules;
import stroom.ai.impl.tools.instructions.AccountRules.Kind;
import stroom.ai.impl.tools.instructions.AccountRules.Line;
import stroom.ai.impl.tools.sequence.JoinKeys;
import stroom.ai.impl.tools.sequence.StreamFilters;
import stroom.ai.impl.tools.timeline.TimelineReader.Read;
import stroom.ai.impl.tools.timeline.TimelineReader.Source;
import stroom.ai.impl.tools.timeline.TimelineSessions.Event;
import stroom.ai.impl.workspace.SessionWorkspace;
import stroom.ai.impl.workspace.ToolDeadline;
import stroom.query.api.ExpressionItem;
import stroom.query.api.ExpressionOperator;
import stroom.query.api.ExpressionOperator.Op;
import stroom.query.api.ExpressionTerm;
import stroom.query.api.ExpressionTerm.Condition;
import stroom.query.api.TimeRange;
import stroom.task.api.TaskTerminatedException;
import stroom.util.logging.LambdaLogger;
import stroom.util.logging.LambdaLoggerFactory;
import stroom.util.shared.NullSafe;

import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.function.BooleanSupplier;

/// A person's other accounts in a timeline (item 11 of the framework, decided by the user 2026-11-27), only in the
/// sources read by logon id (where an index has a person field, every account carrying the person id is theirs
/// already). Before the read, each such source is asked, by aggregates only, for the accounts holding the person's
/// account (`jsmith` in `jsmith_a`: name candidates) and the accounts the person ran as (an elevation, by the
/// `## Fields` `run as:` field); those, and the accounts an `## Accounts` `linked:` line or the chat names, are read
/// with the person's. After it, each is decided ([AccountLinking]): linked accounts' events kept in lanes of their own,
/// labelled by the account (`ws-01 (jsmith_a)`), the rest left out. A name candidate nothing decides is put to the
/// user in a chat's form; the answers (and the evidence's links) kept for the chat ([AccountLinksKept]).
final class TimelineAccounts {

    /// The argument giving the user's answers: accounts they say are (true) or aren't (false) the person's.
    static final String ACCOUNT_LINKS_ARG = "account_links";
    /// The most other accounts a source's aggregates give.
    static final int MAX_CANDIDATES = 50;
    /// The most other accounts a shared elevation target's note names.
    static final int MAX_LISTED = 5;
    /// The shortest account name looked for inside others: shorter would match too much.
    static final int MIN_NAME = 3;
    /// The most name candidates a form asks about.
    static final int MAX_ASKED = 10;
    /// The form's answers.
    static final String THEIRS = "theirs";
    static final String NOT_THEIRS = "not theirs";
    static final String NOT_SURE = "not sure";

    private static final LambdaLogger LOGGER = LambdaLoggerFactory.getLogger(TimelineAccounts.class);

    private final ElasticKeyStreams streams;

    /// @param streams The key streams, for the aggregates.
    TimelineAccounts(final ElasticKeyStreams streams) {
        this.streams = streams;
    }

    /// Finds each logon source's other accounts, by aggregates, and adds them to what it reads.
    ///
    /// @param called    What the call, the docs and the chat give.
    /// @param sources   The sources, as planned.
    /// @param timeRange The period.
    /// @param deadline  When the call must end.
    /// @param stopped   True once the user stops the call.
    /// @return The sources with the other accounts to read, and what was found.
    Prepared prepare(final Asked called,
                     final List<Source> sources,
                     final TimeRange timeRange,
                     final Instant deadline,
                     final BooleanSupplier stopped) {
        final List<Source> out = new ArrayList<>();
        final Map<Integer, Found> found = new LinkedHashMap<>();
        final List<String> notes = new ArrayList<>(called.identityNotes());
        // The user's answers given in the call, kept for the chat first: they come before every rule.
        final List<Entry> answered = new ArrayList<>();
        called.given().forEach((account, linked) -> answered.add(new Entry(account, closestOwn(account,
                called.own()), linked, By.USER, null)));
        AccountLinksKept.keep(called.workspace(), answered);
        final Kept kept = AccountLinksKept.read(called.workspace());
        // A logon id given that a rule or the identity source links to the person is one of their other accounts,
        // decided and labelled as one, not their own.
        final List<String> givenLinked = AccountLinking.givenLinked(called.own(), called.lines(), kept,
                called.identity());
        final Asked asked = called.withOwn(called.own().stream()
                .filter(account -> !givenLinked.contains(account))
                .toList());
        final List<String> own = asked.own();
        // Every account the identity source says the person holds is read with theirs.
        final List<String> held = identityAccounts(asked.identity(), own);
        for (int i = 0; i < sources.size(); i++) {
            final Source source = sources.get(i);
            if (source.by() != PersonScope.By.LOGON || own.isEmpty()) {
                out.add(source);
                continue;
            }
            final String runAs = asked.runAsFields().get(i);
            final String domain = asked.domainFields().get(i);
            final Map<String, Long> named = named(source, own, timeRange, deadline, stopped, notes);
            final Set<String> shared = new TreeSet<>();
            final Map<String, Long> elevated = runAs == null
                    ? Map.of()
                    : elevated(source, own, runAs, timeRange, deadline, stopped, notes, shared);
            final Set<String> read = new LinkedHashSet<>(source.values());
            final Set<String> extra = new LinkedHashSet<>();
            extra.addAll(named.keySet());
            extra.addAll(elevated.keySet());
            extra.addAll(kept.linkedTo(own));
            extra.addAll(held);
            asked.lines().stream()
                    .filter(line -> line.kind() == Kind.LINKED)
                    .flatMap(line -> line.links().stream())
                    .filter(link -> AccountEvidence.isOwn(own, link.to()))
                    .forEach(link -> extra.add(link.account()));
            asked.given().forEach((account, linked) -> {
                if (linked) {
                    extra.add(account);
                }
            });
            for (final String account : extra) {
                // An account the user said before isn't theirs isn't read again; one they say so now is, for what
                // else would link it (a not linked line to offer).
                final boolean rejected = kept.answered(account, own).map(entry -> !entry.linked()).orElse(false)
                                         && asked.given().keySet().stream()
                                                 .noneMatch(given -> AccountRules.sameAccount(given, account));
                if (!rejected && !AccountEvidence.isOwn(own, account)
                    && read.stream().noneMatch(value -> AccountRules.sameAccount(value, account))) {
                    read.add(account);
                }
            }
            final List<String> more = new ArrayList<>();
            NullSafe.consume(runAs, more::add);
            NullSafe.consume(domain, more::add);
            out.add(source.withValues(List.copyOf(read)).withMoreFields(more));
            found.put(i, new Found(runAs, domain, elevated, source.values().stream()
                    .filter(value -> givenLinked.stream().noneMatch(one -> AccountRules.sameAccount(one, value)))
                    .toList(), shared));
        }
        return new Prepared(out, found, asked, notes);
    }

    /// Decides each other account read, and keeps only the person's own events and their linked accounts' (in lanes
    /// of their own).
    ///
    /// @param prepared What [#prepare] found.
    /// @param read     What was read.
    /// @param zone     The zone the days are in.
    /// @param asker    Puts the name candidates nothing decided to the user, or gives none.
    /// @return The events kept, and each account's decision.
    Outcome apply(final Prepared prepared, final Read read, final ZoneId zone, final Asker asker) {
        if (prepared.found().isEmpty()) {
            return new Outcome(read, prepared.sources(), List.of(), prepared.asked().identityOffers(), List.of(),
                    prepared.notes());
        }
        final Asked asked = prepared.asked();
        final List<String> own = ownForms(asked.own(), prepared.sources());
        final List<Seen> seen = new ArrayList<>();
        final Map<String, String> domainOf = new LinkedHashMap<>();
        final Map<String, Long> elevated = new LinkedHashMap<>();
        for (final Event event : read.events()) {
            ToolDeadline.checkStop();
            final Found found = prepared.found().get(event.source());
            if (found == null) {
                continue;
            }
            final String account = read.accountOf().get(event.id());
            final Map<String, String> extras = NullSafe.map(read.extras().get(event.id()));
            seen.add(new Seen(event.time(), event.host(), account, found.runAsField() == null
                    ? null
                    : extras.get(found.runAsField())));
            if (account != null && found.domainField() != null && extras.get(found.domainField()) != null) {
                domainOf.putIfAbsent(account, extras.get(found.domainField()));
            }
        }
        prepared.found().values().forEach(found -> found.elevated().forEach((account, count) ->
                elevated.merge(account, count, Long::sum)));
        final Map<String, Evidence> evidence = AccountEvidence.of(own, seen, zone);
        final Set<String> accounts = new LinkedHashSet<>();
        evidence.keySet().stream().filter(account -> !AccountEvidence.isOwn(own, account)).forEach(accounts::add);
        prepared.sources().forEach(source -> source.values().stream()
                .filter(value -> !AccountEvidence.isOwn(own, value))
                .forEach(value -> {
                    if (accounts.stream().noneMatch(one -> AccountRules.sameAccount(one, value))) {
                        accounts.add(value);
                    }
                }));
        final Set<String> shared = new LinkedHashSet<>();
        prepared.found().values().forEach(found -> shared.addAll(found.shared()));
        final List<Candidate> candidates = new ArrayList<>();
        for (final String account : accounts) {
            // A target others also ran as: shared, its elevations never a link to this person.
            if (shared.stream().anyMatch(one -> AccountRules.sameAccount(one, account))) {
                continue;
            }
            final Evidence its = evidence.getOrDefault(account, Evidence.NONE).withElevations(elevated.entrySet()
                    .stream()
                    .filter(entry -> AccountRules.sameAccount(entry.getKey(), account))
                    .mapToLong(Map.Entry::getValue)
                    .sum());
            candidates.add(new Candidate(account, domainOf.get(account), its));
        }
        Kept kept = AccountLinksKept.read(asked.workspace());
        final List<String> notes = new ArrayList<>(prepared.notes());
        final Identity identity = deciding(asked, own, candidates, notes);
        List<Decision> decisions = AccountLinking.decide(candidates, own, asked.lines(), kept, identity);
        // The name candidates nothing decided, put to the user in a chat's form; their answers kept for the chat.
        final List<Decision> askable = decisions.stream().filter(Decision::askable).limit(MAX_ASKED).toList();
        final Set<String> answeredNow = new LinkedHashSet<>(asked.given().keySet());
        if (!askable.isEmpty()) {
            final Map<String, Boolean> answers = asker.ask(askable);
            if (!answers.isEmpty()) {
                final List<Entry> entries = new ArrayList<>();
                answers.forEach((account, linked) -> entries.add(new Entry(account, askable.stream()
                        .filter(decision -> decision.account().equals(account))
                        .map(Decision::to)
                        .findFirst()
                        .orElse(closestOwn(account, own)), linked, By.USER, null)));
                AccountLinksKept.keep(asked.workspace(), entries);
                answeredNow.addAll(answers.keySet());
                kept = AccountLinksKept.read(asked.workspace());
                decisions = AccountLinking.decide(candidates, own, asked.lines(), kept, identity);
            }
        }
        // The evidence's links kept for the chat's later calls (another period, compare_activity).
        final List<Entry> evidenced = new ArrayList<>();
        decisions.stream()
                .filter(decision -> decision.linked() && (decision.basis() == Basis.ELEVATION
                                                          || decision.basis() == Basis.BEHAVIOUR))
                .forEach(decision -> evidenced.add(new Entry(decision.account(), decision.to(), true, By.EVIDENCE,
                        decision.by())));
        AccountLinksKept.keep(asked.workspace(), evidenced);
        kept = AccountLinksKept.read(asked.workspace());
        final List<Offer> offers = new ArrayList<>(AccountLinking.offers(decisions.stream()
                .filter(decision -> decision.basis() != Basis.CHAT || answeredNow.stream()
                        .anyMatch(account -> AccountRules.sameAccount(account, decision.account())))
                .toList(), kept, asked.lines()));
        offers.addAll(asked.identityOffers());
        final Read kept2 = keptEvents(read, prepared, decisions, own);
        final List<Source> sources = new ArrayList<>();
        for (int i = 0; i < prepared.sources().size(); i++) {
            final Source source = prepared.sources().get(i);
            final Found found = prepared.found().get(i);
            if (found == null) {
                sources.add(source);
                continue;
            }
            final List<String> values = new ArrayList<>(found.ownValues());
            decisions.stream()
                    .filter(Decision::linked)
                    .map(Decision::account)
                    .filter(account -> source.values().stream().anyMatch(value -> AccountRules.sameAccount(value,
                            account)))
                    .filter(account -> values.stream().noneMatch(value -> AccountRules.sameAccount(value, account)))
                    .forEach(values::add);
            sources.add(source.withValues(values));
        }
        final List<Decision> undecided = decisions.stream().filter(Decision::askable).toList();
        return new Outcome(kept2, sources, decisions, offers, undecided, notes);
    }

    /// @param decision A linked account's decision.
    /// @param host     An event's host, or null.
    /// @return The lane the account's event is drawn in: its host with the account (after its label, e.g.
    /// `ws-01 (admin jsmith_a)`), or the account alone.
    static String lane(final Decision decision, final String host) {
        final String account = accountLabel(decision);
        return NullSafe.isBlankString(host)
                ? account
                : host + " (" + account + ")";
    }

    /// @param decision A linked account's decision.
    /// @return The account as its lanes name it: after its label (e.g. `admin jsmith_a`), else alone.
    static String accountLabel(final Decision decision) {
        // No comma, so the lane is one plain value of a CSV.
        return decision.label() == null
                ? decision.account()
                : decision.label() + " " + decision.account();
    }

    // The events kept: the person's own as they are, their linked accounts' in lanes of their own, the rest left out;
    // each source's counts of them.
    private static Read keptEvents(final Read read,
                                   final Prepared prepared,
                                   final List<Decision> decisions,
                                   final List<String> own) {
        final Map<String, Decision> linked = new LinkedHashMap<>();
        decisions.stream().filter(Decision::linked).forEach(decision -> linked.put(decision.account(), decision));
        final List<Event> events = new ArrayList<>();
        final List<Long> counts = new ArrayList<>();
        final List<Map<String, Long>> byAccount = new ArrayList<>();
        for (int i = 0; i < prepared.sources().size(); i++) {
            counts.add(0L);
            byAccount.add(new LinkedHashMap<>());
        }
        for (final Event event : read.events()) {
            final String account = read.accountOf().get(event.id());
            final boolean logon = prepared.found().containsKey(event.source());
            Event keptEvent = event;
            if (logon && account != null && !AccountEvidence.isOwn(own, account)) {
                final Decision decision = linked.entrySet().stream()
                        .filter(entry -> AccountRules.sameAccount(entry.getKey(), account))
                        .map(Map.Entry::getValue)
                        .findFirst()
                        .orElse(null);
                if (decision == null) {
                    continue;
                }
                keptEvent = new Event(event.time(), event.source(), event.id(), event.role(), event.kind(),
                        lane(decision, event.host()), event.process(), event.title(), event.window(), event.object(),
                        event.text(), event.streamId(), event.eventId());
            }
            events.add(keptEvent);
            if (event.source() >= 0 && event.source() < counts.size()) {
                counts.set(event.source(), counts.get(event.source()) + 1);
                if (account != null) {
                    byAccount.get(event.source()).merge(account, 1L, Long::sum);
                }
            }
        }
        // A source's counts as the read gave them, where none of its accounts was left out.
        for (int i = 0; i < counts.size(); i++) {
            if (!prepared.found().containsKey(i) && i < read.counts().size()) {
                counts.set(i, read.counts().get(i));
                byAccount.set(i, i < read.accounts().size()
                        ? read.accounts().get(i)
                        : Map.of());
            }
        }
        return read.withAccounts(events, counts, byAccount);
    }

    // The accounts holding one of the person's names (each one's events counted), by one aggregate of the source's
    // user field, as the source holds them (not transformed); the person's own left out.
    private Map<String, Long> named(final Source source,
                                    final List<String> own,
                                    final TimeRange timeRange,
                                    final Instant deadline,
                                    final BooleanSupplier stopped,
                                    final List<String> notes) {
        if (source.kind() == JoinKeys.Kind.NUMBER) {
            return Map.of();
        }
        final List<ExpressionItem> terms = new ArrayList<>();
        final Set<String> names = new LinkedHashSet<>();
        for (final String account : own) {
            final String bare = AccountRules.bareOf(account);
            if (bare.length() >= MIN_NAME && !bare.contains("*") && !bare.contains("?") && names.add(bare)) {
                terms.add(ExpressionTerm.builder()
                        .field(source.userField())
                        .condition(Condition.EQUALS)
                        .value("*" + bare + "*")
                        .options(Map.of(StreamFilters.CASE_INSENSITIVE, "true"))
                        .build());
            }
        }
        if (terms.isEmpty()) {
            return Map.of();
        }
        final ExpressionOperator filter = ExpressionOperator.builder().op(Op.OR).children(terms).build();
        final Side side = new Side(source.doc(), List.of(new KeyField(source.userField(), List.of())), filter,
                timeRange, KeyRange.ALL, List.of());
        final Map<String, Long> out = new LinkedHashMap<>();
        for (final KeyCount key : keys(side, deadline, stopped, source.name(), notes)) {
            final String account = text(key.key(), 0);
            if (account != null && !AccountEvidence.isOwn(own, Transform.applyAll(source.transforms(), account))
                && !AccountEvidence.isOwn(own, account)) {
                out.put(account, key.count());
            }
        }
        return out;
    }

    // The accounts the person's own ran as (each one's events counted), by one aggregate of the source's user and run
    // as fields, the person's accounts as the source reads them.
    private Map<String, Long> elevated(final Source source,
                                       final List<String> own,
                                       final String runAs,
                                       final TimeRange timeRange,
                                       final Instant deadline,
                                       final BooleanSupplier stopped,
                                       final List<String> notes,
                                       final Set<String> shared) {
        final Side side = new Side(source.doc(), List.of(new KeyField(source.userField(), source.transforms()),
                new KeyField(runAs, List.of())), null, timeRange, KeyRange.ALL, List.of(source.terms(), List.of()));
        final Map<String, Long> out = new LinkedHashMap<>();
        for (final KeyCount key : keys(side, deadline, stopped, source.name(), notes)) {
            final String user = text(key.key(), 0);
            final String target = text(key.key(), 1);
            if (target != null && !AccountRules.sameAccount(user, target) && !AccountEvidence.isOwn(own, target)) {
                out.merge(target, key.count(), Long::sum);
            }
        }
        // A target others also ran as in the period (a built-in administrator account) is shared: never linked to
        // one person by the elevation (decided by the user 2026-11-27).
        final Map<String, Set<String>> others = othersRunningAs(source, own, runAs, out.keySet(), timeRange,
                deadline, stopped, notes);
        others.forEach((target, users) -> {
            out.remove(target);
            shared.add(target);
            notes.add(source.name() + ": " + target + " was also run as by " + users.size() + " other account(s) in "
                      + "the period (" + String.join(", ", users.stream().limit(MAX_LISTED).toList())
                      + (users.size() > MAX_LISTED
                    ? ", ..."
                    : "") + "): a shared account, linked to no one person.");
        });
        return out;
    }

    // The targets others (not the person's accounts, nor the target itself) also ran as in the period, each with
    // those others, by one aggregate of the source's run as and user fields, the targets as terms.
    private Map<String, Set<String>> othersRunningAs(final Source source,
                                                     final List<String> own,
                                                     final String runAs,
                                                     final Set<String> targets,
                                                     final TimeRange timeRange,
                                                     final Instant deadline,
                                                     final BooleanSupplier stopped,
                                                     final List<String> notes) {
        if (targets.isEmpty()) {
            return Map.of();
        }
        final Side side = new Side(source.doc(), List.of(new KeyField(runAs, List.of()),
                new KeyField(source.userField(), source.transforms())), null, timeRange, KeyRange.ALL,
                List.of(List.copyOf(targets), List.of()));
        final Map<String, Set<String>> out = new TreeMap<>();
        for (final KeyCount key : keys(side, deadline, stopped, source.name(), notes)) {
            final String target = text(key.key(), 0);
            final String user = text(key.key(), 1);
            if (target != null && user != null && !AccountRules.sameAccount(user, target)
                && !AccountEvidence.isOwn(own, user)) {
                targets.stream()
                        .filter(one -> AccountRules.sameAccount(one, target))
                        .findFirst()
                        .ifPresent(one -> out.computeIfAbsent(one, k -> new TreeSet<>()).add(user));
            }
        }
        return out;
    }

    // The side's keys, at most MAX_CANDIDATES (said where there are more); none where it can't be read (said).
    private List<KeyCount> keys(final Side side,
                                final Instant deadline,
                                final BooleanSupplier stopped,
                                final String name,
                                final List<String> notes) {
        final List<KeyCount> out = new ArrayList<>();
        List<Object> after = null;
        try {
            do {
                final Duration left = Duration.between(Instant.now(), deadline);
                if (left.isNegative() || left.isZero()) {
                    notes.add(name + ": the time limit came before its other accounts were all found.");
                    break;
                }
                final KeyPage page = streams.keyPage(new KeyRequest(side, after, MAX_CANDIDATES + 1 - out.size(),
                        left, stopped));
                out.addAll(page.keys());
                after = page.after();
            } while (after != null && out.size() <= MAX_CANDIDATES);
        } catch (final Refusal refusal) {
            if (refusal.reason() == ElasticKeyStreams.Reason.STOPPED) {
                throw new TaskTerminatedException();
            }
            LOGGER.debug("Unable to find the other accounts in {}: {}", name, refusal.getMessage());
            notes.add(name + ": its other accounts couldn't be looked for (" + refusal.getMessage() + ").");
            return List.of();
        }
        if (out.size() > MAX_CANDIDATES) {
            notes.add(name + ": more than " + MAX_CANDIDATES + " other accounts were found; the first "
                      + MAX_CANDIDATES + " were read.");
            return out.subList(0, MAX_CANDIDATES);
        }
        return out;
    }

    private static String text(final List<Object> key, final int at) {
        if (key.size() <= at || key.get(at) == null) {
            return null;
        }
        final String text = String.valueOf(key.get(at));
        return text.isBlank()
                ? null
                : text;
    }

    // The person's accounts as given and as each source reads them (transformed).
    private static List<String> ownForms(final List<String> own, final List<Source> sources) {
        final Set<String> out = new LinkedHashSet<>(own);
        for (final Source source : sources) {
            for (final String account : own) {
                out.add(Transform.applyAll(source.transforms(), account));
            }
        }
        return List.copyOf(out);
    }

    // The identity source the decisions use: read again for the person's and the other accounts found (so one another
    // person holds is known), its new notes added; as first read where it isn't read again.
    private static Identity deciding(final Asked asked,
                                     final List<String> own,
                                     final List<Candidate> candidates,
                                     final List<String> notes) {
        if (asked.lookup() == null || asked.identity() == null || candidates.isEmpty()) {
            return asked.identity();
        }
        final Set<String> accounts = new LinkedHashSet<>(own);
        candidates.forEach(candidate -> accounts.add(candidate.account()));
        final IdentitySources.Found found = asked.lookup().read(accounts);
        found.notes().stream().filter(note -> !notes.contains(note) && !note.contains(" holds none of "))
                .forEach(notes::add);
        return found.identity() == null
                ? asked.identity()
                : found.identity();
    }

    /// @param identity The identity source read, or null.
    /// @param own      The person's accounts.
    /// @return The other accounts it says the person holds ([Identity#otherAccounts]); none without a source.
    static List<String> identityAccounts(final Identity identity, final List<String> own) {
        return identity == null
                ? List.of()
                : identity.otherAccounts(own);
    }

    private static String closestOwn(final String account, final List<String> own) {
        return own.stream()
                .filter(one -> AccountRules.Shape.of(AccountRules.bareOf(account), AccountRules.bareOf(one))
                        .isPresent())
                .findFirst()
                .orElse(own.isEmpty()
                        ? account
                        : own.getFirst());
    }


    // --------------------------------------------------------------------------------


    /// Puts the name candidates nothing decided to the user.
    @FunctionalInterface
    interface Asker {

        /// Asks no one.
        Asker NONE = askable -> Map.of();

        /// @param askable The name candidates nothing decided.
        /// @return The user's answers: true for an account they say is the person's, false for one they say isn't;
        /// the rest left out (not sure, or not asked).
        Map<String, Boolean> ask(List<Decision> askable);
    }


    // --------------------------------------------------------------------------------


    /// What the call, the docs and the chat give.
    ///
    /// @param own          The person's accounts (the logon ids).
    /// @param lines        The `## Accounts` lines that apply: the sources' AGENTS docs', then the skill's.
    /// @param given        The call's `account_links`: true for an account the user says is the person's.
    /// @param runAsFields  Each source's run as field, by its place; absent for none.
    /// @param domainFields Each source's domain field, by its place; absent for none.
    /// @param workspace    The chat's workspace, where links are kept; null for none.
    /// @param identity       The identity source read, or null for none.
    /// @param identityNotes  What to say of it (a stale name, why it couldn't be read).
    /// @param lookup         Reads the identity source again for the person's and the other accounts found, so an
    ///                       account another person holds is known; null for none.
    /// @param identityOffers The `- identity:` lines to offer: a line written in full, or an index found to hold a
    ///                       person id and accounts where no line names one.
    record Asked(List<String> own,
                 List<Line> lines,
                 Map<String, Boolean> given,
                 Map<Integer, String> runAsFields,
                 Map<Integer, String> domainFields,
                 SessionWorkspace workspace,
                 Identity identity,
                 List<String> identityNotes,
                 List<Offer> identityOffers,
                 IdentitySources.Lookup lookup) {

        /// Copies the collections.
        Asked {
            own = List.copyOf(NullSafe.list(own));
            lines = List.copyOf(NullSafe.list(lines));
            given = new LinkedHashMap<>(NullSafe.map(given));
            runAsFields = new LinkedHashMap<>(NullSafe.map(runAsFields));
            domainFields = new LinkedHashMap<>(NullSafe.map(domainFields));
            identityNotes = List.copyOf(NullSafe.list(identityNotes));
            identityOffers = List.copyOf(NullSafe.list(identityOffers));
        }

        /// Without an identity source.
        ///
        /// @param own          The person's accounts.
        /// @param lines        The `## Accounts` lines that apply.
        /// @param given        The call's `account_links`.
        /// @param runAsFields  Each source's run as field, by its place.
        /// @param domainFields Each source's domain field, by its place.
        /// @param workspace    The chat's workspace; null for none.
        Asked(final List<String> own,
              final List<Line> lines,
              final Map<String, Boolean> given,
              final Map<Integer, String> runAsFields,
              final Map<Integer, String> domainFields,
              final SessionWorkspace workspace) {
            this(own, lines, given, runAsFields, domainFields, workspace, null, List.of(), List.of(), null);
        }

        /// @param accounts The person's own accounts.
        /// @return This with those as the person's own.
        Asked withOwn(final List<String> accounts) {
            return new Asked(accounts, lines, given, runAsFields, domainFields, workspace, identity, identityNotes,
                    identityOffers, lookup);
        }
    }


    // --------------------------------------------------------------------------------


    /// What was found of one logon source before the read.
    ///
    /// @param runAsField  Its run as field, or null.
    /// @param domainField Its domain field, or null.
    /// @param elevated    The accounts the person ran as, each with its events.
    /// @param ownValues   The values it was to be read for: the person's accounts.
    /// @param shared      The accounts the person ran as that others also ran as in the period: shared, never linked.
    record Found(String runAsField,
                 String domainField,
                 Map<String, Long> elevated,
                 List<String> ownValues,
                 Set<String> shared) {

        /// Copies the collections.
        Found {
            elevated = new LinkedHashMap<>(NullSafe.map(elevated));
            ownValues = List.copyOf(NullSafe.list(ownValues));
            shared = Set.copyOf(NullSafe.set(shared));
        }
    }


    // --------------------------------------------------------------------------------


    /// The sources with the other accounts to read.
    ///
    /// @param sources The sources: a logon source's values with its other accounts, its run as and domain fields
    ///                fetched.
    /// @param found   What was found of each logon source, by its place.
    /// @param asked   What the call, the docs and the chat give.
    /// @param notes   What couldn't be done, for the result.
    record Prepared(List<Source> sources, Map<Integer, Found> found, Asked asked, List<String> notes) {

        /// Copies the collections.
        Prepared {
            sources = List.copyOf(sources);
            found = new LinkedHashMap<>(found);
            notes = List.copyOf(notes);
        }
    }


    // --------------------------------------------------------------------------------


    /// The person's other accounts, decided.
    ///
    /// @param read      The events kept: the person's own, and their linked accounts' in lanes of their own.
    /// @param sources   The sources, each read for the person's accounts and those linked.
    /// @param decisions Each other account's decision.
    /// @param offers    The `## Accounts` lines to offer.
    /// @param undecided The name candidates nothing decided (to put to the user).
    /// @param notes     What couldn't be done.
    record Outcome(Read read,
                   List<Source> sources,
                   List<Decision> decisions,
                   List<Offer> offers,
                   List<Decision> undecided,
                   List<String> notes) {

        /// Nothing looked for.
        static final Outcome NONE = new Outcome(null, List.of(), List.of(), List.of(), List.of(), List.of());

        /// Copies the lists.
        Outcome {
            sources = List.copyOf(sources);
            decisions = List.copyOf(decisions);
            offers = List.copyOf(offers);
            undecided = List.copyOf(undecided);
            notes = List.copyOf(notes);
        }

        /// @return True if there is anything to say.
        boolean any() {
            return !decisions.isEmpty() || !notes.isEmpty() || !offers.isEmpty();
        }

        /// @return The linked accounts' decisions.
        List<Decision> linked() {
            return decisions.stream().filter(Decision::linked).toList();
        }

        /// @param account An account.
        /// @return Its decision, if it was decided.
        Optional<Decision> of(final String account) {
            return decisions.stream().filter(decision -> AccountRules.sameAccount(decision.account(), account))
                    .findFirst();
        }
    }
}
