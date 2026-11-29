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

import stroom.ai.impl.tools.accounts.AccountLinking.Decision;
import stroom.ai.impl.tools.instructions.AccountRules;
import stroom.ai.impl.tools.timeline.TimelineReader.Source;
import stroom.ai.impl.tools.timeline.TimelineSessions.Event;
import stroom.ai.impl.tools.timeline.TimelineSpans.Span;
import stroom.ai.impl.workspace.WorkspaceException;
import stroom.util.shared.NullSafe;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.function.IntFunction;

/// The lanes of a timeline's actions view, as the user chooses them (decided by the user 2026-11-27): by `host` (the
/// default) or `source` as before; by `account` (the logon account: the person's own and each linked one, across
/// hosts; a source read by person id by its account field, [#logonAccounts]); `combined`
/// (one lane, each bar's label naming its host, source and account); a pair of those or of fields (e.g.
/// `host+account`); or any field: an indexed field (fetched in the one scan, as kept fields are) or an Events XML
/// value by its path below `Event` (e.g. `EventSource/Device/IPAddress`, read from each event's XML within the cap,
/// and only once the user agrees). The levels view keeps `day` and `theme` only (`activity` read as `theme`, as an
/// older Stroom named it).
///
/// The spans are worked out as before (by host); the lanes are what each span is drawn in, from its own events: one
/// value where its events share it, else its values joined (` + `, the most frequent first), so a span is never
/// split or moved; by a field some event holds several values of, the span is drawn in each value's lane
/// ([#lanes]). The candidates ([#candidates]) are what a recommendation is made from: each choice's count of
/// values in the period and the share of events that have one.
final class TimelineLanes {

    /// The levels view's lanes by day (its default).
    static final String DAY = "day";
    /// The levels view's lanes by theme (a lane per level-1 row).
    static final String THEME = "theme";
    /// What an older Stroom called [#THEME], read as it.
    static final String OLD_THEME = "activity";
    /// The actions view's lanes by host (its default).
    static final String HOST = "host";
    /// The actions view's lanes by source.
    static final String SOURCE = "source";
    /// The actions view's lanes by account.
    static final String ACCOUNT = "account";
    /// The actions view in one lane.
    static final String COMBINED = "combined";
    /// What joins a pair's two parts in a call.
    static final String PAIR = "+";
    /// What joins a pair's two values in a lane.
    static final String PAIR_JOIN = " / ";
    /// What joins a span's several values of one part in a lane.
    static final String MIXED = " + ";
    /// What separates a combined bar's label from its host, source and account.
    static final String SEPARATOR = " · ";
    /// The most values a choice has and still fits one chart (as `gantt_chart` draws at most).
    static final int MAX_FITTING_VALUES = TimelineResult.MAX_LANES;
    /// The candidates a chat's result names.
    static final int CANDIDATES_SHOWN = 3;
    /// What the call's lanes argument may be, as its description and errors say.
    static final String CHOICES = "day or theme (the levels view); host (default), source, account, "
                                  + "combined, a pair such as host+account, an indexed field, or an Events XML "
                                  + "path below Event such as EventSource/Device/IPAddress (the actions view)";

    private TimelineLanes() {
        // Static only.
    }

    /// Reads the call's lanes.
    ///
    /// @param given The call's lanes argument, or null.
    /// @return The choice, or null for the views' defaults.
    /// @throws WorkspaceException If it isn't one ([#CHOICES]).
    static Choice parse(final String given) {
        if (NullSafe.isBlankString(given)) {
            return null;
        }
        final String text = given.strip();
        final String word = text.toLowerCase(Locale.ROOT);
        if (OLD_THEME.equals(word)) {
            return new Choice(THEME, List.of(), false);
        }
        if (DAY.equals(word) || THEME.equals(word) || COMBINED.equals(word)) {
            return new Choice(word, List.of(), COMBINED.equals(word));
        }
        if (text.contains(PAIR)) {
            final String[] halves = text.split("\\+", -1);
            if (halves.length != 2 || halves[0].isBlank() || halves[1].isBlank()) {
                throw new WorkspaceException(ActivityTimelineTool.LANES_ARG + " '" + text + "' isn't a pair: give "
                                             + "two parts, e.g. host+account.");
            }
            final Part first = part(halves[0]);
            final Part second = part(halves[1]);
            if (first.equals(second)) {
                throw new WorkspaceException(ActivityTimelineTool.LANES_ARG + " '" + text + "' names "
                                             + first.name() + " twice: give two different parts.");
            }
            return new Choice(first.name() + PAIR + second.name(), List.of(first, second), false);
        }
        final Part part = part(text);
        return new Choice(part.name(), List.of(part), false);
    }

    // One part of a choice: host, source, account, an Events XML path (holding a /), else an indexed field.
    private static Part part(final String given) {
        final String text = given.strip();
        final String word = text.toLowerCase(Locale.ROOT);
        switch (word) {
            case HOST -> {
                return new Part(Kind.HOST, HOST);
            }
            case SOURCE -> {
                return new Part(Kind.SOURCE, SOURCE);
            }
            case ACCOUNT -> {
                return new Part(Kind.ACCOUNT, ACCOUNT);
            }
            case DAY, THEME, OLD_THEME, COMBINED -> throw new WorkspaceException(ActivityTimelineTool.LANES_ARG
                                                                                    + ": " + word
                                                                                    + " can't be part of a pair.");
            default -> {
                // Nothing to do.
            }
        }
        if (text.contains("/")) {
            final String path = text.startsWith("Event/")
                    ? text.substring("Event/".length())
                    : text;
            if (path.isBlank() || path.startsWith("/") || path.endsWith("/") || path.contains("//")) {
                throw new WorkspaceException(ActivityTimelineTool.LANES_ARG + " '" + text + "' isn't an Events XML "
                                             + "path: give one below Event, e.g. EventSource/Device/IPAddress.");
            }
            return new Part(Kind.XML, path);
        }
        if (text.chars().anyMatch(Character::isWhitespace)) {
            throw new WorkspaceException(ActivityTimelineTool.LANES_ARG + " '" + text + "' isn't one of " + CHOICES
                                         + ".");
        }
        return new Part(Kind.FIELD, text);
    }

    /// Each event's values of the choice's parts.
    ///
    /// @param entity    Whom the timeline is of: an event read by their own account with none recorded is theirs.
    /// @param events    The timeline's events.
    /// @param accountOf Each event's account, by event id: the value its user (or person) field was matched on.
    /// @param linked    The linked accounts' decisions: their events' lanes name the account and its label.
    /// @param extras    Each event's more fields, by event id (the fields kept, a field lane's among them).
    /// @param xml       Each event's values of the choice's Events XML paths, by path then event id.
    /// @return The values.
    static Values values(final String entity,
                         final List<Event> events,
                         final Map<String, String> accountOf,
                         final List<Decision> linked,
                         final Map<String, Map<String, String>> extras,
                         final Map<String, Map<String, String>> xml) {
        final Map<String, String> accounts = new LinkedHashMap<>();
        final Map<String, String> hosts = new LinkedHashMap<>();
        for (final Event event : events) {
            final String account = NullSafe.map(accountOf).get(event.id());
            final Decision decision = account == null
                    ? null
                    : NullSafe.list(linked).stream()
                            .filter(one -> AccountRules.sameAccount(one.account(), account))
                            .findFirst()
                            .orElse(null);
            if (decision == null) {
                accounts.put(event.id(), NullSafe.nonBlankStringElse(account, entity));
                NullSafe.consume(event.host(), host -> hosts.put(event.id(), host));
            } else {
                // A linked account's events have its host with the account as their host (TimelineAccounts#lane).
                final String label = TimelineAccounts.accountLabel(decision);
                accounts.put(event.id(), label);
                final String host = NullSafe.string(event.host());
                final String suffix = " (" + label + ")";
                if (host.endsWith(suffix)) {
                    hosts.put(event.id(), host.substring(0, host.length() - suffix.length()));
                } else if (!host.isEmpty() && !host.equals(label)) {
                    hosts.put(event.id(), host);
                }
            }
        }
        return new Values(entity, accounts, hosts, NullSafe.map(extras), NullSafe.map(xml));
    }

    /// Each event's values of the choice's parts, a field's several values kept where an event holds several.
    ///
    /// @param entity    Whom the timeline is of.
    /// @param events    The timeline's events.
    /// @param accountOf Each event's account, by event id.
    /// @param linked    The linked accounts' decisions.
    /// @param extras    Each event's more fields, by event id (the first value of a multi-valued one).
    /// @param xml       Each event's values of the choice's Events XML paths, by path then event id.
    /// @param multi     Each event's more fields it holds several values of, by event id.
    /// @return The values.
    static Values values(final String entity,
                         final List<Event> events,
                         final Map<String, String> accountOf,
                         final List<Decision> linked,
                         final Map<String, Map<String, String>> extras,
                         final Map<String, Map<String, String>> xml,
                         final Map<String, Map<String, List<String>>> multi) {
        final Values values = values(entity, events, accountOf, linked, extras, xml);
        return new Values(values.entity(), values.accounts(), values.hosts(), values.extras(), values.xml(),
                NullSafe.map(multi));
    }

    /// Each event's account as lanes by account show it (decided by the user 2026-11-28): the logon account. An event
    /// of a source read by logon id has the account it was matched on (as `accountOf` gives it); one of a source read
    /// by person id has its value of the source's account field ([Source#accountField], e.g. `user.name`), so the
    /// person's own and each other account carrying the person id is a lane of its own; the person id where the
    /// source has no account field or the event no value of it.
    ///
    /// @param events    The timeline's events.
    /// @param accountOf Each event's account, by event id: the value its user (or person) field was matched on.
    /// @param sources   The sources, by the events' places.
    /// @param extras    Each event's more fields, by event id (a person source's account field among them).
    /// @return Each event's account, by event id.
    static Map<String, String> logonAccounts(final List<Event> events,
                                             final Map<String, String> accountOf,
                                             final List<Source> sources,
                                             final Map<String, Map<String, String>> extras) {
        final Map<String, String> out = new LinkedHashMap<>(NullSafe.map(accountOf));
        for (final Event event : NullSafe.list(events)) {
            final Source source = event.source() >= 0 && event.source() < NullSafe.size(sources)
                    ? sources.get(event.source())
                    : null;
            if (source == null || source.by() != PersonScope.By.PERSON || source.accountField() == null) {
                continue;
            }
            final String account = NullSafe.map(extras).getOrDefault(event.id(), Map.of())
                    .get(source.accountField());
            if (!NullSafe.isBlankString(account)) {
                out.put(event.id(), account);
            }
        }
        return out;
    }

    /// Says where lanes by account show the person id, not the logon account: a source read by person id whose index
    /// has no account field known (one the call's `userField` or an AGENTS doc's `## Fields` `user:` line names).
    ///
    /// @param choice  The lanes drawn, or null.
    /// @param sources The sources.
    /// @param person  The person id.
    /// @return The note, or empty where the lanes aren't by account or every source shows the account.
    static Optional<String> personIdNote(final Choice choice, final List<Source> sources, final String person) {
        if (choice == null || (!choice.combined()
                               && choice.parts().stream().noneMatch(part -> part.kind() == Kind.ACCOUNT))) {
            return Optional.empty();
        }
        final List<String> named = NullSafe.list(sources).stream()
                .filter(source -> source.by() == PersonScope.By.PERSON && source.accountField() == null)
                .map(Source::name)
                .distinct()
                .toList();
        if (named.isEmpty()) {
            return Optional.empty();
        }
        return Optional.of("Lanes by account show the person id (" + person + ") for " + String.join(", ", named)
                           + ": it is read by person id and no field holding the logon account was found (name it "
                           + "with userField, or a ## Fields 'user:' line in the AGENTS doc), so its accounts "
                           + "aren't told apart.");
    }

    /// The lanes a span is drawn in: its one lane ([#lane]); or, where the lanes are by a field some event holds
    /// several values of (decided by the user 2026-11-27), one lane per value its events hold (the most frequent
    /// first), so an email to two recipients is drawn in each recipient's lane.
    ///
    /// @param choice     The lanes chosen, or null for by host.
    /// @param span       A span of the person's own activity.
    /// @param byId       Every event of the timeline, by id.
    /// @param values     The events' values.
    /// @param sourceName Gives a source's name by its place.
    /// @return The lanes, at least one.
    static List<String> lanes(final Choice choice,
                              final Span span,
                              final Map<String, Event> byId,
                              final Values values,
                              final IntFunction<String> sourceName) {
        final String one = lane(choice, span, byId, values, sourceName);
        if (choice == null || choice.isDefault() || choice.combined() || values == null
            || choice.parts().stream().noneMatch(part -> values.multiValued(part))) {
            return List.of(one);
        }
        final List<Event> events = events(span, byId);
        if (events.isEmpty()) {
            return List.of(one);
        }
        List<String> lanes = List.of("");
        for (final Part part : choice.parts()) {
            final List<String> alternatives = values.multiValued(part)
                    ? each(part, events, values, sourceName)
                    : List.of(joined(part, events, values, sourceName));
            final List<String> crossed = new ArrayList<>();
            for (final String before : lanes) {
                for (final String alternative : alternatives) {
                    crossed.add(before.isEmpty()
                            ? alternative
                            : before + PAIR_JOIN + alternative);
                }
            }
            lanes = crossed;
        }
        return List.copyOf(lanes);
    }

    // A multi-valued part's distinct values over a span's events, the most frequent first; "(no <part>)" where none
    // has one.
    private static List<String> each(final Part part,
                                     final List<Event> events,
                                     final Values values,
                                     final IntFunction<String> sourceName) {
        final Map<String, Integer> counts = new LinkedHashMap<>();
        for (final Event event : events) {
            values.all(part, event, sourceName).forEach(value -> counts.merge(value, 1, Integer::sum));
        }
        if (counts.isEmpty()) {
            return List.of(none(part));
        }
        return counts.entrySet().stream()
                .sorted(Map.Entry.<String, Integer>comparingByValue().reversed()
                        .thenComparing(Map.Entry.comparingByKey()))
                .map(Map.Entry::getKey)
                .toList();
    }

    /// @param choice     The lanes chosen, or null for by host.
    /// @param span       A span of the person's own activity (not a period's or a target's).
    /// @param byId       Every event of the timeline, by id.
    /// @param values     The events' values.
    /// @param sourceName Gives a source's name by its place.
    /// @return The lane the span is drawn in.
    static String lane(final Choice choice,
                       final Span span,
                       final Map<String, Event> byId,
                       final Values values,
                       final IntFunction<String> sourceName) {
        if (choice == null || choice.isDefault() || values == null) {
            return span.lane();
        }
        if (choice.combined()) {
            return values.entity();
        }
        if (choice.parts().size() == 1 && choice.parts().getFirst().kind() == Kind.SOURCE) {
            return span.sources();
        }
        final List<Event> events = events(span, byId);
        if (events.isEmpty()) {
            return span.lane();
        }
        final List<String> parts = new ArrayList<>();
        for (final Part part : choice.parts()) {
            parts.add(joined(part, events, values, sourceName));
        }
        return String.join(PAIR_JOIN, parts);
    }

    /// @param choice     The lanes chosen, or null.
    /// @param span       A span of the person's own activity.
    /// @param byId       Every event of the timeline, by id.
    /// @param values     The events' values.
    /// @param sourceName Gives a source's name by its place.
    /// @return The span's label as drawn: combined, its label with its host, source and account (all in one lane, so
    /// the label says where it was); else its label as shown.
    static String label(final Choice choice,
                        final Span span,
                        final Map<String, Event> byId,
                        final Values values,
                        final IntFunction<String> sourceName) {
        if (choice == null || !choice.combined() || values == null) {
            return span.shownLabel();
        }
        final List<Event> events = events(span, byId);
        if (events.isEmpty()) {
            return span.shownLabel() + SEPARATOR + span.lane();
        }
        return span.shownLabel() + SEPARATOR + joined(new Part(Kind.HOST, HOST), events, values, sourceName)
               + SEPARATOR + span.sources() + SEPARATOR + joined(new Part(Kind.ACCOUNT, ACCOUNT), events, values,
                sourceName);
    }

    /// @param span The span.
    /// @param byId Every event, by id.
    /// @param values The events' values.
    /// @return The span's accounts (the most frequent first, joined), or empty where it has no event.
    static String account(final Span span, final Map<String, Event> byId, final Values values) {
        final List<Event> events = events(span, byId);
        return events.isEmpty() || values == null
                ? ""
                : joined(new Part(Kind.ACCOUNT, ACCOUNT), events, values, source -> "");
    }

    /// @param event  An event.
    /// @param values The events' values.
    /// @return The account it was by, or empty where it names none.
    static String account(final Event event, final Values values) {
        if (event == null || values == null) {
            return "";
        }
        return NullSafe.string(values.of(new Part(Kind.ACCOUNT, ACCOUNT), event, source -> ""));
    }

    private static List<Event> events(final Span span, final Map<String, Event> byId) {
        return span.eventIds().stream().map(byId::get).filter(event -> event != null).toList();
    }

    // A part's values over a span's events: one where they share it, else each (the most frequent first) joined;
    // "(no <part>)" where none has one.
    private static String joined(final Part part,
                                 final List<Event> events,
                                 final Values values,
                                 final IntFunction<String> sourceName) {
        final Map<String, Integer> counts = new LinkedHashMap<>();
        for (final Event event : events) {
            final String value = values.of(part, event, sourceName);
            if (!NullSafe.isBlankString(value)) {
                counts.merge(value, 1, Integer::sum);
            }
        }
        if (counts.isEmpty()) {
            return none(part);
        }
        return String.join(MIXED, counts.entrySet().stream()
                .sorted(Map.Entry.<String, Integer>comparingByValue().reversed()
                        .thenComparing(Map.Entry.comparingByKey()))
                .map(Map.Entry::getKey)
                .toList());
    }

    /// @param part A part.
    /// @return The lane of events with no value of it, e.g. `(no user.domain)`.
    static String none(final Part part) {
        return "(no " + part.name() + ")";
    }

    /// The choices a recommendation is made from: host, source and account, and each field kept with the events
    /// (the call's keepFields, a `## Fields to keep` line's), each with its count of values over the person's events
    /// and the share of their events that have one. Ordered as recommended: those that fit one chart (more than
    /// one value, at most [#MAX_FITTING_VALUES]) first, the most events covered first, then the fewest values.
    ///
    /// @param events     The person's events.
    /// @param values     Their values.
    /// @param fields     The fields kept with them (`events.csv`'s columns for them).
    /// @param sourceName Gives a source's name by its place.
    /// @return The candidates, in the order recommended.
    static List<Candidate> candidates(final List<Event> events,
                                      final Values values,
                                      final List<String> fields,
                                      final IntFunction<String> sourceName) {
        final List<Part> parts = new ArrayList<>(List.of(new Part(Kind.HOST, HOST), new Part(Kind.SOURCE, SOURCE),
                new Part(Kind.ACCOUNT, ACCOUNT)));
        NullSafe.list(fields).forEach(field -> parts.add(new Part(Kind.FIELD, field)));
        values.xml().keySet().forEach(path -> parts.add(new Part(Kind.XML, path)));
        final List<Candidate> out = new ArrayList<>();
        for (final Part part : parts) {
            final Set<String> seen = new LinkedHashSet<>();
            int covered = 0;
            for (final Event event : events) {
                final List<String> all = values.all(part, event, sourceName);
                if (!all.isEmpty()) {
                    seen.addAll(all);
                    covered++;
                }
            }
            if (events.isEmpty()) {
                continue;
            }
            out.add(new Candidate(part.name(), seen.size(), (double) covered / events.size()));
        }
        out.sort(Comparator.comparing((Candidate candidate) -> !candidate.fits())
                .thenComparing(Comparator.comparingDouble(Candidate::coverage).reversed())
                .thenComparingInt(Candidate::values));
        return out;
    }


    // --------------------------------------------------------------------------------


    /// What a part of a choice is by.
    enum Kind {
        /// The host (a linked account's without the account).
        HOST,
        /// The source's name.
        SOURCE,
        /// The logon account: the person's own, or a linked one with its label ([TimelineLanes#logonAccounts]).
        ACCOUNT,
        /// An indexed field, fetched in the one scan.
        FIELD,
        /// An Events XML value, by its path below `Event`.
        XML
    }


    // --------------------------------------------------------------------------------


    /// One part of a choice.
    ///
    /// @param kind What it is by.
    /// @param name Its name: `host`, `source`, `account`, the field's or the path's.
    record Part(Kind kind, String name) {

    }


    // --------------------------------------------------------------------------------


    /// The lanes chosen.
    ///
    /// @param text     As a call and the result give it, e.g. `host+account`.
    /// @param parts    The actions view's parts (one, or a pair); none for combined, day or theme.
    /// @param combined True for one lane.
    record Choice(String text, List<Part> parts, boolean combined) {

        /// Copies the parts.
        Choice {
            parts = List.copyOf(parts);
        }

        /// @return True for by host, the actions view's default (or a choice of the levels view alone).
        boolean isDefault() {
            return !combined && (parts.isEmpty() || (parts.size() == 1 && parts.getFirst().kind() == Kind.HOST));
        }

        /// @return The indexed fields it needs fetched.
        List<String> fields() {
            return parts.stream().filter(part -> part.kind() == Kind.FIELD).map(Part::name).toList();
        }

        /// @return The Events XML paths it needs read.
        List<String> xmlPaths() {
            return parts.stream().filter(part -> part.kind() == Kind.XML).map(Part::name).toList();
        }

        /// @return True if it needs each event's Events XML read.
        boolean readsXml() {
            return !xmlPaths().isEmpty();
        }
    }


    // --------------------------------------------------------------------------------


    /// Each event's values of the parts.
    ///
    /// @param entity   Whom the timeline is of.
    /// @param accounts Each event's account, by event id.
    /// @param hosts    Each event's host (a linked account's without the account), by event id.
    /// @param extras   Each event's more fields, by event id.
    /// @param xml      Each event's Events XML values, by path then event id.
    /// @param multi    Each event's more fields it holds several values of, by event id.
    record Values(String entity,
                  Map<String, String> accounts,
                  Map<String, String> hosts,
                  Map<String, Map<String, String>> extras,
                  Map<String, Map<String, String>> xml,
                  Map<String, Map<String, List<String>>> multi) {

        /// Copies the multi-valued fields.
        Values {
            multi = Map.copyOf(NullSafe.map(multi));
        }

        /// Values with no field holding several.
        ///
        /// @param entity   Whom the timeline is of.
        /// @param accounts Each event's account, by event id.
        /// @param hosts    Each event's host, by event id.
        /// @param extras   Each event's more fields, by event id.
        /// @param xml      Each event's Events XML values, by path then event id.
        Values(final String entity,
               final Map<String, String> accounts,
               final Map<String, String> hosts,
               final Map<String, Map<String, String>> extras,
               final Map<String, Map<String, String>> xml) {
            this(entity, accounts, hosts, extras, xml, Map.of());
        }

        /// @param part A part.
        /// @return True if it is by a field some event holds several values of.
        boolean multiValued(final Part part) {
            return part.kind() == Kind.FIELD && multi.values().stream()
                    .anyMatch(fields -> fields.containsKey(part.name()));
        }

        /// @param part       A part.
        /// @param event      An event.
        /// @param sourceName Gives a source's name by its place.
        /// @return Every value the event holds of the part: several of a multi-valued field; empty for none.
        List<String> all(final Part part, final Event event, final IntFunction<String> sourceName) {
            if (part.kind() == Kind.FIELD) {
                final List<String> several = multi.getOrDefault(event.id(), Map.of()).get(part.name());
                if (several != null) {
                    return several;
                }
            }
            final String one = of(part, event, sourceName);
            return NullSafe.isBlankString(one)
                    ? List.of()
                    : List.of(one);
        }

        /// @param part       A part.
        /// @param event      An event.
        /// @param sourceName Gives a source's name by its place.
        /// @return The event's value of the part, or null if it has none.
        String of(final Part part, final Event event, final IntFunction<String> sourceName) {
            return switch (part.kind()) {
                case HOST -> hosts.get(event.id());
                case SOURCE -> sourceName.apply(event.source());
                case ACCOUNT -> accounts.get(event.id());
                case FIELD -> extras.getOrDefault(event.id(), Map.of()).get(part.name());
                case XML -> xml.getOrDefault(part.name(), Map.of()).get(event.id());
            };
        }
    }


    // --------------------------------------------------------------------------------


    /// The lanes a run drew.
    ///
    /// @param choice     The lanes chosen, or null for the views' defaults.
    /// @param values     Each event's values of the parts.
    /// @param candidates The choices a recommendation is made from ([#candidates]).
    /// @param notes      What the result says of them (an Events XML value not read, a choice declined).
    /// @param advice     What the default lanes are and what is recommended ([TimelineLaneAdvice]).
    /// @param inForm     True if the choice is the user's answer to the timeline's form.
    record Applied(Choice choice,
                   Values values,
                   List<Candidate> candidates,
                   List<String> notes,
                   TimelineLaneAdvice.Advice advice,
                   boolean inForm) {

        /// None: the defaults, nothing counted.
        static final Applied NONE = new Applied(null, null, List.of(), List.of(), TimelineLaneAdvice.NONE, false);

        /// Copies the lists.
        Applied {
            candidates = List.copyOf(NullSafe.list(candidates));
            notes = List.copyOf(NullSafe.list(notes));
            advice = Objects.requireNonNullElse(advice, TimelineLaneAdvice.NONE);
        }
    }


    // --------------------------------------------------------------------------------


    /// A choice a recommendation is made from.
    ///
    /// @param lanes    The choice, as the call gives it.
    /// @param values   Its count of values over the person's events in the period.
    /// @param coverage The share of their events that have one (0 to 1).
    record Candidate(String lanes, int values, double coverage) {

        /// @return True if it makes more than one lane and no more than one chart draws.
        boolean fits() {
            return values > 1 && values <= MAX_FITTING_VALUES;
        }

        /// @return It as a result says it, e.g. `account (2 values, 100% of events)`.
        String said() {
            return lanes + " (" + values + " value" + (values == 1
                    ? ""
                    : "s") + ", " + Math.round(coverage * 100) + "% of events)";
        }
    }
}
