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

import stroom.ai.impl.tools.accounts.AccountLinking;
import stroom.ai.impl.tools.accounts.AccountLinking.Candidate;
import stroom.ai.impl.tools.accounts.AccountLinking.Decision;
import stroom.ai.impl.tools.accounts.AccountLinksKept.Kept;
import stroom.ai.impl.tools.accounts.Identity;
import stroom.ai.impl.tools.compare.AggregateQuery.Bucket;
import stroom.ai.impl.tools.compare.AggregateQuery.Kind;
import stroom.ai.impl.tools.compare.AggregateQuery.Metric;
import stroom.ai.impl.tools.compare.AggregateQuery.Source;
import stroom.ai.impl.tools.compare.AggregateRunner.Table;
import stroom.ai.impl.tools.instructions.AccountRules;
import stroom.ai.impl.tools.instructions.AccountRules.Line;
import stroom.ai.impl.tools.instructions.AccountRules.Shape;
import stroom.util.shared.NullSafe;

import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/// A person's other accounts in `compare_activity` (item 11 of the framework, decided by the user 2026-11-27), where
/// a source is read by logon id: from aggregates only, never the events, so the accounts looked for are those an
/// `## Accounts` rule shapes from the person's own (`{user}` the account without its domain, in its written form),
/// those a `linked:` line names, and those linked in the chat (the user's word, or a timeline's evidence:
/// [stroom.ai.impl.tools.accounts.AccountLinksKept]). One aggregate a source counts each one's events; each is
/// decided as a timeline decides it ([AccountLinking]), and each linked one is compared against its own baseline, its
/// findings under the person naming the account. A name match alone is never looked for here: a timeline confirms one
/// by its behaviour.
final class CompareAccounts {

    /// The most linked accounts compared a source.
    static final int MAX_LINKED = 5;
    /// The count's column.
    static final String EVENTS = "events";

    private CompareAccounts() {
        // Static only.
    }

    /// @param own   The person's accounts (the logon ids).
    /// @param lines The `## Accounts` lines that apply.
    /// @param kept  The links kept in the chat.
    /// @return The accounts to look for: each rule's shapes of each of the person's accounts (in its written form, a
    /// domain's only for an account of that domain or written without one), each `linked:` line's naming one of
    /// theirs, and those linked in the chat; each once, never one of theirs.
    static List<String> candidates(final List<String> own, final List<Line> lines, final Kept kept) {
        final Set<String> out = new LinkedHashSet<>();
        for (final String account : NullSafe.list(own)) {
            final String domain = AccountRules.domainOf(account);
            final String bare = AccountRules.bareOf(account);
            for (final Line line : NullSafe.list(lines)) {
                final boolean shapes = line.kind() == AccountRules.Kind.ANY_DOMAIN
                                       || (line.kind() == AccountRules.Kind.DOMAIN && (domain == null
                                                                                       || AccountRules.sameDomain(
                        line.domain(), domain)));
                if (!shapes) {
                    continue;
                }
                for (final Shape shape : line.shapes()) {
                    out.add(written(account, shape.apply(bare)));
                }
            }
        }
        for (final Line line : NullSafe.list(lines)) {
            line.links().stream()
                    .filter(link -> own.stream().anyMatch(one -> AccountRules.sameAccount(one, link.to())))
                    .forEach(link -> out.add(link.account()));
        }
        out.addAll(kept == null
                ? List.of()
                : kept.linkedTo(own));
        out.removeIf(account -> own.stream().anyMatch(one -> AccountRules.sameAccount(one, account)));
        return List.copyOf(out);
    }

    /// @param source      The index.
    /// @param userField   Its user field.
    /// @param domainField Its domain field (the `## Fields` `domain:`), or null.
    /// @param candidates  The accounts to look for.
    /// @param from        The period's start.
    /// @param to          The period's end.
    /// @return The aggregate counting each one's events, by account (and domain).
    static AggregateQuery query(final Source source,
                                final String userField,
                                final String domainField,
                                final List<String> candidates,
                                final Instant from,
                                final Instant to) {
        final List<String> groups = new ArrayList<>();
        groups.add(userField);
        NullSafe.consume(domainField, groups::add);
        return new AggregateQuery(source, Map.of(userField, candidates), from, to, Bucket.NONE, groups,
                List.of(new Metric(Kind.COUNT, null, EVENTS)), ActivityProfiles.MAX_ROWS);
    }

    /// @param table The aggregate's rows ([#query]).
    /// @param own   The person's accounts.
    /// @param lines The `## Accounts` lines that apply.
    /// @param kept  The links kept in the chat.
    /// @return Each account found with events, decided, with its events.
    static List<Found> decide(final Table table, final List<String> own, final List<Line> lines, final Kept kept) {
        return decide(table, own, lines, kept, null);
    }

    /// @param table    The aggregate's rows ([#query]).
    /// @param own      The person's accounts.
    /// @param lines    The `## Accounts` lines that apply.
    /// @param kept     The links kept in the chat.
    /// @param identity The identity source read, or null for none.
    /// @return Each account found with events, decided, with its events.
    static List<Found> decide(final Table table,
                              final List<String> own,
                              final List<Line> lines,
                              final Kept kept,
                              final Identity identity) {
        final Map<String, Long> events = new LinkedHashMap<>();
        final Map<String, String> domains = new LinkedHashMap<>();
        for (final Map<String, String> row : table == null
                ? List.<Map<String, String>>of()
                : table.rows()) {
            final String account = row.get(AggregateQuery.groupColumn(0));
            if (NullSafe.isBlankString(account)) {
                continue;
            }
            events.merge(account, count(row.get(EVENTS)), Long::sum);
            NullSafe.consume(row.get(AggregateQuery.groupColumn(1)), domain -> domains.putIfAbsent(account, domain));
        }
        final List<Found> out = new ArrayList<>();
        events.forEach((account, count) -> out.add(new Found(AccountLinking.decide(new Candidate(account,
                domains.get(account), null), own, lines, kept, identity), count)));
        return out;
    }

    // The account in the written form of the person's: with its domain where theirs has one.
    private static String written(final String account, final String shaped) {
        final String text = NullSafe.trim(account);
        final int slash = text.indexOf('\\');
        if (slash > 0) {
            return text.substring(0, slash + 1) + shaped;
        }
        final int at = text.lastIndexOf('@');
        return at > 0
                ? shaped + text.substring(at)
                : shaped;
    }

    private static long count(final String value) {
        try {
            return value == null
                    ? 0
                    : (long) Double.parseDouble(value);
        } catch (final NumberFormatException e) {
            return 0;
        }
    }


    // --------------------------------------------------------------------------------


    /// Another account of the person's, decided.
    ///
    /// @param decision Whether it is theirs, and why.
    /// @param events   Its events in the period.
    record Found(Decision decision, long events) {

    }
}
