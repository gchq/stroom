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

import stroom.ai.impl.tools.accounts.Identity;
import stroom.ai.impl.tools.compare.ActivityScoring.Finding;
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
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;

/// A population screen with an identity source (item 11 of the framework, decided by the user 2026-11-27):
///
/// - **a person's accounts grouped**: each account scored against its own baseline as before, its findings put under
///   the person the source says holds it, each finding's source naming the account (`Proxy (jsmith_a)`), so one
///   person is ranked once, with a baseline an account;
/// - **orphan privileged accounts by the source** (in place of the rule-shape definition, which applies without
///   one): an account of a privileged shape (an `## Accounts` domain's shape) that the source doesn't hold, or a
///   privileged account (by the source or a shape) held only by people who have left (their status, or not in the
///   latest dump); never one a `never:` line names (a service or machine account). Each finding says whether its
///   owner was seen in the baseline, and when the account was last used.
final class ScreenIdentity {

    /// The most accounts a note of the grouped people lists.
    static final int LISTED = 5;

    private ScreenIdentity() {
        // Static only.
    }

    /// Puts each account's findings under the person holding it.
    ///
    /// @param findings Each account's (or person's) findings, by who was scored.
    /// @param hours    Each one's hours in each source's baseline, as [PopulationScreen#ranked] reads them.
    /// @param identity The identity source.
    /// @return The findings and hours by person, and what was grouped.
    static Grouped group(final Map<String, List<Finding>> findings,
                         final Map<String, Map<String, PopulationScreen.Hours>> hours,
                         final Identity identity) {
        // Each person's accounts scored, by the person's id.
        final Map<String, List<String>> byPerson = new TreeMap<>(String.CASE_INSENSITIVE_ORDER);
        final Map<String, String> personOf = new LinkedHashMap<>();
        for (final String who : findings.keySet()) {
            final String person = person(who, identity);
            if (person != null) {
                personOf.put(who, person);
                byPerson.computeIfAbsent(person, k -> new ArrayList<>()).add(who);
            }
        }
        final Map<String, List<Finding>> out = new LinkedHashMap<>();
        final Map<String, Map<String, PopulationScreen.Hours>> outHours = new LinkedHashMap<>();
        final List<String> grouped = new ArrayList<>();
        for (final Map.Entry<String, List<Finding>> entry : findings.entrySet()) {
            ToolDeadline.checkStop();
            final String who = entry.getKey();
            final String person = personOf.get(who);
            final List<String> accounts = person == null
                    ? List.of()
                    : byPerson.get(person);
            if (accounts.size() < 2) {
                out.computeIfAbsent(who, k -> new ArrayList<>()).addAll(entry.getValue());
                NullSafe.consume(hours.get(who), theirs -> outHours.computeIfAbsent(who, k -> new LinkedHashMap<>())
                        .putAll(theirs));
                continue;
            }
            // Several accounts of one person: each finding's source names the account, so each keeps its own
            // baseline, under the person.
            final String key = identity.person(person).map(Identity.Person::id).orElse(person);
            for (final Finding finding : entry.getValue()) {
                out.computeIfAbsent(key, k -> new ArrayList<>()).add(named(finding, who));
            }
            NullSafe.map(hours.get(who)).forEach((source, theirs) -> outHours.computeIfAbsent(key,
                    k -> new LinkedHashMap<>()).put(source + " (" + who + ")", theirs));
            if (accounts.getFirst().equals(who)) {
                grouped.add(key + " (" + String.join(", ", accounts.subList(0, Math.min(LISTED,
                        accounts.size()))) + (accounts.size() > LISTED
                        ? ", ..."
                        : "") + ")");
            }
        }
        return new Grouped(out, outHours, grouped);
    }

    /// The orphan privileged accounts by the identity source.
    ///
    /// @param source      The source's name.
    /// @param table       Its accounts by host and day in the window ([ScreenAccounts#query]).
    /// @param lines       The `## Accounts` lines that apply.
    /// @param identity    The identity source.
    /// @param firstActive Each account's (or person's) first activity in the source.
    /// @param windowStart The window's start: active before it is seen in the baseline.
    /// @param window      The window, as a finding names it.
    /// @return Each orphan's finding, by the account.
    static Map<String, Finding> orphans(final String source,
                                        final Table table,
                                        final List<Line> lines,
                                        final Identity identity,
                                        final Map<String, Instant> firstActive,
                                        final Instant windowStart,
                                        final String window) {
        // Each account's days and hosts in the window.
        final Map<String, Set<String>> days = new TreeMap<>();
        final Map<String, Set<String>> hosts = new TreeMap<>();
        for (final Map<String, String> row : table == null
                ? List.<Map<String, String>>of()
                : table.rows()) {
            final String account = row.get(AggregateQuery.groupColumn(0));
            final String day = row.get(AggregateQuery.BUCKET_COLUMN);
            if (NullSafe.isBlankString(account) || NullSafe.isBlankString(day)) {
                continue;
            }
            days.computeIfAbsent(account, k -> new TreeSet<>()).add(day);
            NullSafe.consume(row.get(AggregateQuery.groupColumn(1)), host -> hosts.computeIfAbsent(account,
                    k -> new TreeSet<>()).add(host));
        }
        final Map<String, Finding> out = new LinkedHashMap<>();
        for (final Map.Entry<String, Set<String>> entry : days.entrySet()) {
            ToolDeadline.checkStop();
            final String account = entry.getKey();
            if (NullSafe.list(lines).stream().anyMatch(line -> line.never(account))) {
                // A service or machine account: never an orphan.
                continue;
            }
            final List<Identity.Holding> holders = identity.holders(account);
            final Optional<Shaped> shaped = shaped(account, lines);
            final String why;
            final List<String> owners = new ArrayList<>();
            if (holders.isEmpty()) {
                if (shaped.isEmpty()) {
                    continue;
                }
                why = "a privileged account by the line " + shaped.get().line().cited() + " that "
                      + identity.describe() + " doesn't hold";
                owners.add(shaped.get().base());
            } else {
                final boolean privileged = shaped.isPresent() || holders.stream()
                        .anyMatch(holding -> holding.held().privileged());
                if (!privileged || holders.stream().anyMatch(holding -> !holding.person().left())) {
                    continue;
                }
                why = "a privileged account " + identity.describe() + " holds only for " + String.join(", ",
                        holders.stream().map(holding -> holding.person().id() + ", who has left ("
                                                        + holding.person().leftWhy() + ")").toList());
                holders.forEach(holding -> holding.person().accountNames().stream()
                        .filter(one -> !AccountRules.sameAccount(one, account))
                        .forEach(owners::add));
                holders.forEach(holding -> owners.add(holding.person().id()));
            }
            final boolean seen = owners.stream().anyMatch(owner -> firstActive.entrySet().stream()
                    .anyMatch(first -> !AccountRules.sameAccount(first.getKey(), account)
                                       && AccountRules.sameAccount(first.getKey(), owner)
                                       && first.getValue().isBefore(windowStart)));
            final List<String> active = new ArrayList<>(entry.getValue());
            out.put(account, new Finding(source, ScreenAccounts.ORPHAN, window, 0, active.size(),
                    ActivityScoring.Z_THRESHOLD, "An orphan privileged account: " + why + ", active on "
                                                 + active.size() + " days in the window" + (hosts.containsKey(account)
                            ? " from " + listed(hosts.get(account))
                            : "") + ", last used on " + active.getLast() + "; its owner ("
                                                 + String.join(", ", owners.stream().distinct().limit(LISTED)
                            .toList()) + ") " + (seen
                            ? "was"
                            : "wasn't") + " seen in the baseline.",
                    "An account the source names otherwise (its own form, another domain), a service's account "
                    + "missing a never: line, or one handed over and not yet recorded.",
                    ActivityScoring.Kind.ACCOUNT));
        }
        return out;
    }

    // The person holding an account (one person, current or not), or the person whose id it is; null for none.
    private static String person(final String who, final Identity identity) {
        final List<Identity.Holding> holders = identity.holders(who);
        final Set<String> people = new TreeSet<>(String.CASE_INSENSITIVE_ORDER);
        holders.forEach(holding -> people.add(holding.person().id()));
        if (people.size() == 1) {
            return people.iterator().next();
        }
        return holders.isEmpty()
                ? identity.person(who).map(Identity.Person::id).orElse(null)
                : null;
    }

    // The finding with its source naming the account.
    private static Finding named(final Finding finding, final String account) {
        return new Finding(finding.source() + " (" + account + ")", finding.feature(), finding.window(),
                finding.baseline(), finding.value(), finding.score(), finding.evidence(), finding.alternative(),
                finding.kind(), finding.sourceWide());
    }

    // The privileged shape (a domain's or any domain's) an account is of, with the person's account it shapes.
    private static Optional<Shaped> shaped(final String account, final List<Line> lines) {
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
                    return Optional.of(new Shaped(line, base.get()));
                }
            }
        }
        return Optional.empty();
    }

    private static String listed(final Collection<String> values) {
        final List<String> all = new ArrayList<>(values);
        return String.join(", ", all.subList(0, Math.min(LISTED, all.size()))) + (all.size() > LISTED
                ? ", ..."
                : "");
    }


    // --------------------------------------------------------------------------------


    /// The findings by person.
    ///
    /// @param findings The findings, by person (or by account, where the source holds none of its person's others).
    /// @param hours    The hours, keyed as the findings' sources are.
    /// @param grouped  The people whose accounts were grouped, each with their accounts.
    record Grouped(Map<String, List<Finding>> findings,
                   Map<String, Map<String, PopulationScreen.Hours>> hours,
                   List<String> grouped) {

    }


    // --------------------------------------------------------------------------------


    // The line an account is privileged by, and the person's account it shapes.
    private record Shaped(Line line, String base) {

    }
}
