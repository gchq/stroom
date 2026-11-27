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

package stroom.ai.impl.tools.compare;

import stroom.ai.impl.tools.accounts.AccountLinksKept.Kept;
import stroom.ai.impl.tools.compare.ActivityScoring.Finding;
import stroom.ai.impl.tools.compare.AggregateQuery.Bucket;
import stroom.ai.impl.tools.compare.AggregateQuery.Kind;
import stroom.ai.impl.tools.compare.AggregateQuery.Metric;
import stroom.ai.impl.tools.compare.AggregateQuery.Source;
import stroom.ai.impl.tools.compare.AggregateRunner.Table;
import stroom.ai.impl.tools.instructions.AccountRules;
import stroom.ai.impl.tools.instructions.AccountRules.Line;
import stroom.ai.impl.tools.instructions.AccountRules.Shape;
import stroom.ai.impl.workspace.ToolDeadline;
import stroom.util.shared.NullSafe;

import java.time.Instant;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;

/// The accounts a population screen finds of no one person (item 11 of the framework, decided by the user
/// 2026-11-27), in a source read by logon id, from one aggregate of its accounts by host and day in the window:
///
/// - a **shared account**: one owning no host of its own, used on the same day from the hosts of several people (a
///   host's person the account with most of its days, at least [#MIN_OWNER_DAYS] and [#OWNER_SHARE] of them), on
///   [#MIN_SHARED_DAYS] or more days: flagged, never linked to one person;
/// - an **orphan privileged account**: of a privileged shape (an `## Accounts` domain's shape, or a `never:` line)
///   with no person (no account it is the shape of in the screen) and no link (no `linked:` line naming it, nor a
///   link kept in the chat).
///
/// Each is a finding of the account's, an indicator for an analyst to weigh, never a conclusion.
final class ScreenAccounts {

    /// The aggregate's name in a screen's batch.
    static final String TABLE = "accounts";
    /// The feature of a shared account's finding.
    static final String SHARED = "account:shared";
    /// The feature of an orphan privileged account's finding.
    static final String ORPHAN = "account:orphan";
    /// The fewest days an account is on a host for the host to be its person's.
    static final int MIN_OWNER_DAYS = 3;
    /// The least share of a host's days its person's account has.
    static final double OWNER_SHARE = 0.5;
    /// The fewest days an account is used from several people's hosts for it to be shared.
    static final int MIN_SHARED_DAYS = 2;
    /// The most people and hosts a finding lists.
    static final int LISTED = 5;

    private static final String EVENTS = "events";

    private ScreenAccounts() {
        // Static only.
    }

    /// @param source    The index.
    /// @param where     The screen's conditions.
    /// @param userField Its user field.
    /// @param hostField Its host field.
    /// @param from      The window's start.
    /// @param to        The window's end.
    /// @return Each account's events by host and day in the window.
    static AggregateQuery query(final Source source,
                                final Map<String, List<String>> where,
                                final String userField,
                                final String hostField,
                                final Instant from,
                                final Instant to) {
        return new AggregateQuery(source, where, from, to, Bucket.DAY, List.of(userField, hostField),
                List.of(new Metric(Kind.COUNT, null, EVENTS)), ActivityProfiles.MAX_ROWS);
    }

    /// @param source   The source's name.
    /// @param table    The aggregate's rows ([#query]).
    /// @param screened Every account screened (in any source), for whether a shaped account has a person.
    /// @param lines    The `## Accounts` lines that apply.
    /// @param kept     The links kept in the chat (the user's word, a timeline's evidence): a link as a line's is.
    /// @param window   The window, as a finding names it.
    /// @return Each shared or orphan account's finding, by the account.
    static Map<String, Finding> find(final String source,
                                     final Table table,
                                     final Collection<String> screened,
                                     final List<Line> lines,
                                     final Kept kept,
                                     final String window) {
        // Each account's days on each host.
        final Map<String, Map<String, Set<String>>> used = new TreeMap<>();
        for (final Map<String, String> row : table == null
                ? List.<Map<String, String>>of()
                : table.rows()) {
            final String account = row.get(AggregateQuery.groupColumn(0));
            final String host = row.get(AggregateQuery.groupColumn(1));
            final String day = row.get(AggregateQuery.BUCKET_COLUMN);
            if (NullSafe.isBlankString(account) || NullSafe.isBlankString(host) || NullSafe.isBlankString(day)) {
                continue;
            }
            used.computeIfAbsent(account, k -> new TreeMap<>()).computeIfAbsent(host.toLowerCase(Locale.ROOT),
                    k -> new TreeSet<>()).add(day);
        }
        final Map<String, String> owners = owners(used, lines);
        final Map<String, Finding> out = new LinkedHashMap<>();
        for (final Map.Entry<String, Map<String, Set<String>>> entry : used.entrySet()) {
            ToolDeadline.checkStop();
            final String account = entry.getKey();
            shared(source, account, entry.getValue(), owners, window).ifPresent(finding -> out.put(account, finding));
        }
        for (final String account : used.keySet()) {
            if (!out.containsKey(account)) {
                orphan(source, account, used.get(account), screened, lines, kept, window).ifPresent(finding ->
                        out.put(account, finding));
            }
        }
        return out;
    }

    // Each host's person: the ordinary account (no privileged shape) with most of its days, at least MIN_OWNER_DAYS
    // and OWNER_SHARE of them; a host with none (a server many use) has no person.
    private static Map<String, String> owners(final Map<String, Map<String, Set<String>>> used,
                                              final List<Line> lines) {
        final Map<String, Map<String, Integer>> byHost = new TreeMap<>();
        used.forEach((account, hosts) -> {
            if (privileged(account, lines).isEmpty()) {
                hosts.forEach((host, days) -> byHost.computeIfAbsent(host, k -> new TreeMap<>())
                        .put(account, days.size()));
            }
        });
        final Map<String, String> out = new LinkedHashMap<>();
        byHost.forEach((host, accounts) -> {
            final int total = accounts.values().stream().mapToInt(Integer::intValue).sum();
            accounts.entrySet().stream()
                    .max(Map.Entry.comparingByValue())
                    .filter(top -> top.getValue() >= MIN_OWNER_DAYS && top.getValue() >= OWNER_SHARE * total)
                    .ifPresent(top -> out.put(host, top.getKey()));
        });
        return out;
    }

    private static Optional<Finding> shared(final String source,
                                            final String account,
                                            final Map<String, Set<String>> hosts,
                                            final Map<String, String> owners,
                                            final String window) {
        if (owners.containsValue(account)) {
            return Optional.empty();
        }
        // Each day's people whose hosts it was used from.
        final Map<String, Set<String>> byDay = new TreeMap<>();
        hosts.forEach((host, days) -> NullSafe.consume(owners.get(host), owner -> days.forEach(day ->
                byDay.computeIfAbsent(day, k -> new TreeSet<>()).add(owner))));
        final Set<String> people = new TreeSet<>();
        final Set<String> sharedHosts = new TreeSet<>();
        int days = 0;
        for (final Map.Entry<String, Set<String>> day : byDay.entrySet()) {
            if (day.getValue().size() >= 2) {
                days++;
                people.addAll(day.getValue());
            }
        }
        if (days < MIN_SHARED_DAYS) {
            return Optional.empty();
        }
        hosts.keySet().stream().filter(host -> people.contains(owners.get(host))).forEach(sharedHosts::add);
        return Optional.of(new Finding(source, SHARED, window, 0, days, ActivityScoring.Z_THRESHOLD,
                "Used on the same day from the hosts of " + people.size() + " people (" + listed(people) + ") on "
                + days + " days in the window, from " + listed(sharedHosts) + ": a shared account, linked to no one "
                + "person.", "A team's or a service's account several people are meant to use (a duty or "
                             + "break-glass account), or one person working from others' desks.",
                ActivityScoring.Kind.ACCOUNT));
    }

    private static Optional<Finding> orphan(final String source,
                                            final String account,
                                            final Map<String, Set<String>> hosts,
                                            final Collection<String> screened,
                                            final List<Line> lines,
                                            final Kept kept,
                                            final String window) {
        final Optional<Privileged> shaped = privileged(account, lines);
        if (shaped.isEmpty()) {
            return Optional.empty();
        }
        final boolean linked = NullSafe.list(lines).stream()
                .filter(line -> line.kind() == AccountRules.Kind.LINKED)
                .flatMap(line -> line.links().stream())
                .anyMatch(link -> AccountRules.sameAccount(link.account(), account)
                                  && NullSafe.collection(screened).stream()
                                          .anyMatch(one -> AccountRules.sameAccount(one, link.to())))
                               || (kept != null && kept.entries().stream()
                .anyMatch(entry -> entry.linked() && AccountRules.sameAccount(entry.account(), account)));
        final String base = shaped.get().base();
        final boolean person = base != null && NullSafe.collection(screened).stream()
                .anyMatch(one -> !AccountRules.sameAccount(one, account)
                                 && AccountRules.bareOf(one).equalsIgnoreCase(base));
        if (linked || person) {
            return Optional.empty();
        }
        final Set<String> days = new TreeSet<>();
        hosts.values().forEach(days::addAll);
        return Optional.of(new Finding(source, ORPHAN, window, 0, days.size(), ActivityScoring.Z_THRESHOLD,
                "A privileged account by the line " + shaped.get().line().cited() + ", active on " + days.size()
                + " days in the window from " + listed(hosts.keySet()) + ", with no person (" + (base == null
                        ? "a shape never a person's own"
                        : "no account " + base + " in the screen") + ") and no link.",
                "A service's account (its owner a team, not a person), or the account of someone who has left or "
                + "is named otherwise: an ## Accounts linked: line says whose it is.", ActivityScoring.Kind.ACCOUNT));
    }

    // The privileged shape an account is of: a domain's (or any domain's) shape, with the person's account it shapes,
    // else a never line, with none.
    private static Optional<Privileged> privileged(final String account, final List<Line> lines) {
        final String domain = AccountRules.domainOf(account);
        final String bare = AccountRules.bareOf(account);
        for (final Line line : NullSafe.list(lines)) {
            final boolean shapes = line.kind() == AccountRules.Kind.ANY_DOMAIN
                                   || (line.kind() == AccountRules.Kind.DOMAIN
                                       && AccountRules.sameDomain(line.domain(), domain));
            if (!shapes) {
                continue;
            }
            for (final Shape shape : line.shapes()) {
                final Optional<String> base = shape.baseOf(bare);
                if (base.isPresent()) {
                    return Optional.of(new Privileged(line, base.get()));
                }
            }
        }
        return NullSafe.list(lines).stream()
                .filter(line -> line.never(account))
                .findFirst()
                .map(line -> new Privileged(line, null));
    }

    private static String listed(final Collection<String> values) {
        final List<String> all = new ArrayList<>(values);
        return String.join(", ", all.subList(0, Math.min(LISTED, all.size()))) + (all.size() > LISTED
                ? ", ..."
                : "");
    }


    // --------------------------------------------------------------------------------


    // The line an account is privileged by, and the person's account it shapes (null for a never line).
    private record Privileged(Line line, String base) {

    }
}
