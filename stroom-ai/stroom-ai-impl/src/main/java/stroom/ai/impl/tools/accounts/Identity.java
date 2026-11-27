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

import stroom.ai.impl.tools.instructions.AccountRules;
import stroom.ai.impl.tools.instructions.IdentityLine;
import stroom.util.shared.NullSafe;

import java.time.Instant;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.TreeSet;

/// What an identity source ([IdentityLine]) says of people and their accounts (decided by the user 2026-11-27): each
/// person by their id, with the accounts they hold (each privileged or not) and whether they have left.
///
/// Read from rows (a person id, an account, and where the line has them its privileged and status values and a
/// dump's time). Without dumps every row is current. With dumps, the latest dump (its rows at the latest time) is the
/// one in force; the earlier dumps say when each person and account first and last appeared, and a person in an
/// earlier dump but not the latest has left (their accounts those of their last dump). A person whose status says so
/// has left too.
public final class Identity {

    private final IdentityLine line;
    private final String index;
    private final Instant asOf;
    private final List<Person> people;
    private final Map<String, List<Holding>> byBare;
    private final List<String> notes;

    private Identity(final IdentityLine line,
                     final String index,
                     final Instant asOf,
                     final List<Person> people,
                     final List<String> notes) {
        this.line = line;
        this.index = index;
        this.asOf = asOf;
        this.people = List.copyOf(people);
        this.notes = List.copyOf(notes);
        final Map<String, List<Holding>> holdings = new LinkedHashMap<>();
        for (final Person person : people) {
            for (final Held held : person.accounts()) {
                holdings.computeIfAbsent(bare(held.account()), k -> new ArrayList<>()).add(new Holding(person,
                        held));
            }
        }
        this.byBare = holdings;
    }

    /// @param line  The line read.
    /// @param index The index as a result names it, e.g. "Elastic Index People {uuid}".
    /// @param rows  Its rows, as read.
    /// @param notes What the read said (cut short, a dump's earlier dumps capped).
    /// @return What the rows say.
    public static Identity of(final IdentityLine line,
                              final String index,
                              final Collection<Row> rows,
                              final List<String> notes) {
        final List<Row> all = NullSafe.collection(rows).stream()
                .filter(row -> NullSafe.isNonBlankString(row.person()))
                .toList();
        final Instant asOf = all.stream()
                .map(Row::time)
                .filter(Objects::nonNull)
                .max(Comparator.naturalOrder())
                .orElse(null);
        // Each person's rows, by their id (as written), in the order first read.
        final Map<String, List<Row>> byPerson = new LinkedHashMap<>();
        for (final Row row : all) {
            byPerson.computeIfAbsent(row.person().strip(), k -> new ArrayList<>()).add(row);
        }
        final List<Person> people = new ArrayList<>();
        byPerson.forEach((id, theirs) -> people.add(person(line, id, theirs, asOf)));
        return new Identity(line, index, asOf, people, NullSafe.list(notes));
    }

    /// @return The line read.
    public IdentityLine line() {
        return line;
    }

    /// @return The index as a result names it.
    public String index() {
        return index;
    }

    /// @return The latest dump's time, or null without dumps.
    public Instant asOf() {
        return asOf;
    }

    /// @return Every person, those who have left among them.
    public List<Person> people() {
        return people;
    }

    /// @return What the read said.
    public List<String> notes() {
        return notes;
    }

    /// @param id A person id.
    /// @return The person, whatever the case of the id.
    public Optional<Person> person(final String id) {
        if (id == null) {
            return Optional.empty();
        }
        return people.stream().filter(person -> person.id().equalsIgnoreCase(id.strip())).findFirst();
    }

    /// @param account An account, with or without its domain.
    /// @return The people holding it ([AccountRules#sameAccount]), each with the account as they hold it.
    public List<Holding> holders(final String account) {
        if (account == null) {
            return List.of();
        }
        return byBare.getOrDefault(bare(account), List.of()).stream()
                .filter(holding -> AccountRules.sameAccount(holding.held().account(), account))
                .toList();
    }

    /// @param accounts Accounts of one person, e.g. their logon ids.
    /// @return The one person holding any of them, if one does (where several do, none: said by [#holders]).
    public Optional<Person> personOf(final Collection<String> accounts) {
        final Map<String, Person> found = new LinkedHashMap<>();
        for (final String account : NullSafe.collection(accounts)) {
            holders(account).forEach(holding -> found.putIfAbsent(holding.person().id().toLowerCase(Locale.ROOT),
                    holding.person()));
        }
        return found.size() == 1
                ? Optional.of(found.values().iterator().next())
                : Optional.empty();
    }

    /// @param own The person's accounts, e.g. their logon ids.
    /// @return The other accounts the person holding them holds (each as held, and without its domain where it has
    /// one), each once; none where no one person holds them.
    public List<String> otherAccounts(final Collection<String> own) {
        final List<String> out = new ArrayList<>();
        personOf(own).ifPresent(person -> person.accountNames().forEach(account -> {
            final List<String> forms = AccountRules.domainOf(account) == null
                    ? List.of(account)
                    : List.of(account, AccountRules.bareOf(account));
            for (final String form : forms) {
                if (NullSafe.collection(own).stream().noneMatch(one -> AccountRules.sameAccount(one, form))
                    && out.stream().noneMatch(one -> one.equalsIgnoreCase(form))) {
                    out.add(form);
                }
            }
        }));
        return out;
    }

    /// @return It as a result names it: the line and the index, with the dump read.
    public String describe() {
        return "the identity source " + line.cited() + (asOf == null
                ? ""
                : ", as of its dump of " + asOf);
    }

    private static Person person(final IdentityLine line,
                                 final String id,
                                 final List<Row> rows,
                                 final Instant asOf) {
        final Instant first = rows.stream().map(Row::time).filter(Objects::nonNull).min(Comparator.naturalOrder())
                .orElse(null);
        final Instant last = rows.stream().map(Row::time).filter(Objects::nonNull).max(Comparator.naturalOrder())
                .orElse(null);
        // The rows in force: the latest dump's, or (for a person no longer in it) their last dump's.
        final Instant inForce = last;
        final List<Row> current = rows.stream()
                .filter(row -> inForce == null || inForce.equals(row.time()))
                .toList();
        String status = null;
        for (final Row row : current) {
            if (status == null && NullSafe.isNonBlankString(row.status())) {
                status = row.status().strip();
            }
        }
        String leftWhy = null;
        if (asOf != null && last != null && last.isBefore(asOf)) {
            leftWhy = "in the dump of " + last + " but not the latest (" + asOf + ")";
        } else if (status != null && line.left(status)) {
            leftWhy = "their status is '" + status + "'";
        }
        final Map<String, Held> held = new LinkedHashMap<>();
        for (final Row row : current) {
            if (NullSafe.isBlankString(row.account())) {
                continue;
            }
            final String account = row.account().strip();
            final Instant accountFirst = rows.stream()
                    .filter(one -> account.equalsIgnoreCase(NullSafe.trim(one.account())))
                    .map(Row::time)
                    .filter(Objects::nonNull)
                    .min(Comparator.naturalOrder())
                    .orElse(null);
            final boolean privileged = line.privileged(row.privileged());
            held.merge(account.toLowerCase(Locale.ROOT), new Held(account, privileged, accountFirst, last),
                    (a, b) -> new Held(a.account(), a.privileged() || b.privileged(), a.firstSeen(),
                            a.lastSeen()));
        }
        return new Person(id, status, leftWhy != null, leftWhy, first, last, new ArrayList<>(held.values()));
    }

    private static String bare(final String account) {
        return AccountRules.bareOf(account).toLowerCase(Locale.ROOT);
    }

    /// @param values Values, each of which may be a list.
    /// @return Their text, each once, in order, blanks left out.
    static List<String> texts(final Object values) {
        final Set<String> seen = new TreeSet<>(String.CASE_INSENSITIVE_ORDER);
        final List<String> out = new ArrayList<>();
        final List<Object> all = new ArrayList<>();
        if (values instanceof final Collection<?> list) {
            all.addAll(list);
        } else if (values != null) {
            all.add(values);
        }
        for (final Object value : all) {
            final String text = value == null
                    ? ""
                    : String.valueOf(value).strip();
            if (!text.isEmpty() && seen.add(text)) {
                out.add(text);
            }
        }
        return out;
    }


    // --------------------------------------------------------------------------------


    /// One row of an identity source: a person and an account they hold.
    ///
    /// @param person     The person id.
    /// @param account    The account, or null for a person without one in the row.
    /// @param privileged The privileged field's value, or null.
    /// @param status     The status field's value, or null.
    /// @param time       The dump's time, or null without dumps.
    public record Row(String person, String account, Object privileged, String status, Instant time) {

    }


    // --------------------------------------------------------------------------------


    /// An account a person holds.
    ///
    /// @param account    The account, as the source holds it.
    /// @param privileged True if the source says it is privileged.
    /// @param firstSeen  The first dump it was in, or null without dumps.
    /// @param lastSeen   The last dump it was in, or null without dumps.
    public record Held(String account, boolean privileged, Instant firstSeen, Instant lastSeen) {

    }


    // --------------------------------------------------------------------------------


    /// A person.
    ///
    /// @param id        Their id.
    /// @param status    Their status, where the source holds one; else null.
    /// @param left      True if they have left (their status says so, or they are not in the latest dump).
    /// @param leftWhy   Why they have left, in words; null if they haven't.
    /// @param firstSeen The first dump they were in, or null without dumps.
    /// @param lastSeen  The last dump they were in, or null without dumps.
    /// @param accounts  The accounts they hold (a leaver's those of their last dump).
    public record Person(String id,
                         String status,
                         boolean left,
                         String leftWhy,
                         Instant firstSeen,
                         Instant lastSeen,
                         List<Held> accounts) {

        /// Copies the list.
        public Person {
            accounts = List.copyOf(NullSafe.list(accounts));
        }

        /// @return Their accounts' names.
        public List<String> accountNames() {
            return accounts.stream().map(Held::account).toList();
        }

        /// @param account An account.
        /// @return How they hold it, if they do.
        public Optional<Held> held(final String account) {
            return accounts.stream().filter(one -> AccountRules.sameAccount(one.account(), account)).findFirst();
        }
    }


    // --------------------------------------------------------------------------------


    /// A person holding an account.
    ///
    /// @param person The person.
    /// @param held   The account, as they hold it.
    public record Holding(Person person, Held held) {

    }
}
