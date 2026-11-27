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

import stroom.ai.api.ElasticEql;
import stroom.ai.api.ElasticKeyStreams;
import stroom.ai.api.ElasticKeyStreams.KeyField;
import stroom.ai.api.ElasticKeyStreams.KeyRange;
import stroom.ai.api.ElasticKeyStreams.Row;
import stroom.ai.api.ElasticKeyStreams.Side;
import stroom.ai.impl.tools.sequence.JoinBudget;
import stroom.ai.impl.tools.sequence.JoinKeys;
import stroom.ai.impl.tools.sequence.KeyGroupSource;
import stroom.ai.impl.tools.sequence.KeyGroupSource.KeyGroup;
import stroom.ai.impl.tools.sequence.StreamFilters;
import stroom.ai.impl.tools.sequence.StreamSequences;
import stroom.ai.impl.tools.timeline.EventChains.Chain;
import stroom.ai.impl.workspace.ToolDeadline;
import stroom.docref.DocRef;
import stroom.query.api.ExpressionItem;
import stroom.query.api.ExpressionOperator;
import stroom.query.api.ExpressionOperator.Op;
import stroom.query.api.ExpressionTerm;
import stroom.query.api.ExpressionTerm.Condition;
import stroom.query.api.TimeRange;
import stroom.util.shared.NullSafe;

import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.SortedMap;
import java.util.SortedSet;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.function.BooleanSupplier;

/// A population screen's staging chain counts (DESIGN item 8, decided by the user 2026-11-27): opt-in, only from the
/// `## Event chains` chain lines of the skill the screen runs under ([Chain]), none otherwise. Each person's
/// completed chains (the steps' event types one after another, all within the chain's window after the first, as
/// `sequence_query` counts a sequence: [StreamSequences]) counted a day (the day of the chain's first event, in the
/// screen's zone), a daily feature `chain:<steps> within <window>` scored as any other volume feature, against the
/// person's own baseline.
///
/// Order needs each event (a day's counts and first and last times by type can rule a chain out, never prove one),
/// so the counts are read in two passes, each bounded:
///
/// 1. **A day pre-filter, from aggregates.** The screen's own aggregate of each person's events a day by event type
///    (count, first and last times: [ScreenRoles#query]), read in pages a person at a time before the screen scores
///    anyone (the pages kept, so the screen's own pass reads them back rather than fetching them again). A day is a
///    candidate only where a chain could start on it: its first step's events that day, each later step's that day
///    or the next, the steps' first and last times allowing them in order, and the window allowing the span. Every
///    other day of every person is exactly no chain.
/// 2. **The events of the candidates.** One scan of the steps' events in person then time order
///    ([ElasticKeyStreams]), pushed down to the candidate people (in chunks of [#CHUNK_PEOPLE]), each person's events
///    held only while theirs are counted; at most [#MAX_EVENTS] events and the screen's time limit. A person whose
///    events weren't all read (the cap, the time limit, more than [KeyGroupSource#MAX_KEY_ROWS] of their own) has no
///    chain feature, said, rather than a count too low.
///
/// An Elastic Index only (the scan is Elasticsearch's), and a source whose event types can be read (its event type
/// field, else its element and Action fields: a step `Element/Action` or `Element`); otherwise not counted, said.
final class ScreenChains {

    /// The most events the scan of the candidates' steps reads, a source.
    static final long MAX_EVENTS = 2_000_000;
    /// The most candidate person-days the pre-filter keeps, a source; past it the rest aren't counted, said.
    static final int MAX_CANDIDATE_DAYS = 200_000;
    /// The most people a chunk of the scan pushes down.
    static final int CHUNK_PEOPLE = 5_000;
    /// The events a page of the scan.
    static final int PAGE_SIZE = ElasticKeyStreams.MAX_PAGE;
    /// The aggregate the pre-filter reads (the screen's own event types a day by person).
    static final String AGGREGATE = ScreenRoles.ROLES;

    private ScreenChains() {
        // Static only.
    }

    /// @param feature A feature's name.
    /// @return True if it is a chain's.
    static boolean isChain(final String feature) {
        return feature != null && feature.startsWith(Chain.FEATURE);
    }

    /// @param feature A chain's feature.
    /// @return How the result names it.
    static String label(final String feature) {
        return "Chains completed (" + feature.substring(Chain.FEATURE.length()) + ")";
    }

    /// @param chains     Every chain of the skill.
    /// @param sourceName A source's name.
    /// @return Those for that source, each once.
    static List<Chain> forSource(final List<Chain> chains, final String sourceName) {
        final Map<String, Chain> out = new LinkedHashMap<>();
        NullSafe.list(chains).stream()
                .filter(chain -> chain.appliesTo(sourceName))
                .forEach(chain -> out.putIfAbsent(chain.feature(), chain));
        return List.copyOf(out.values());
    }

    /// Counts a source's chains for everyone: the pre-filter from the aggregate's rows, then the candidates' events.
    ///
    /// @param chains  The source's chains (at least one).
    /// @param read    How the source is read.
    /// @param people  The aggregate ([#AGGREGATE]) a person at a time, rows without the person (as the screen
    ///                gives them); closed here.
    /// @param streams Reads the candidates' events, or null where there is none (then not counted).
    /// @return The counts, with what the result says of them.
    static Counts count(final List<Chain> chains,
                        final Read read,
                        final PopulationScreen.People people,
                        final ElasticKeyStreams streams) {
        final List<String> notes = new ArrayList<>();
        final String named = read.sourceName() + ": the skill's chains (" + String.join("; ", chains.stream()
                .map(chain -> chain.line().substring(2)).toList()) + ")";
        if (streams == null || !read.elastic()) {
            people.close();
            notes.add(named + " aren't counted: counting a chain in order reads each of its events, which only an "
                      + "Elastic Index can be scanned for.");
            return Counts.notCounted(notes);
        }
        if (!read.types().usable()) {
            people.close();
            notes.add(named + " aren't counted: the source has no event type field (nor element and Action fields) "
                      + "to read the steps' types from.");
            return Counts.notCounted(notes);
        }

        // 1. The day pre-filter.
        final Candidates candidates = new Candidates();
        try {
            Optional<ScreenPages.Person> next = people.next();
            while (next.isPresent()) {
                ToolDeadline.checkStop();
                final String who = next.get().person();
                final List<Map<String, String>> rows = NullSafe.list(next.get().rows().get(AGGREGATE));
                next = people.next();
                final SortedSet<LocalDate> days = candidateDays(chains, read.types(), rows, read.zone());
                if (!days.isEmpty()) {
                    candidates.add(who, days);
                }
            }
            if (people.cutShort(AGGREGATE)) {
                notes.add(named + ": the aggregate of event types reached the row limit, so some people's chains "
                          + "may be missed.");
            }
        } finally {
            people.close();
        }

        // 2. The candidates' events, in order.
        final Map<String, SortedMap<LocalDate, Map<String, Double>>> counted = new HashMap<>();
        final Set<String> uncounted = new LinkedHashSet<>(candidates.leftOut());
        final Scanned scanned = scan(chains, read, candidates, streams, counted, uncounted);
        final List<String> why = new ArrayList<>();
        if (!candidates.leftOut().isEmpty()) {
            why.add(candidates.leftOut().size() + " past the cap of " + MAX_CANDIDATE_DAYS + " candidate days");
        }
        if (scanned.cut() > 0) {
            why.add(scanned.cut() + " with more than " + KeyGroupSource.MAX_KEY_ROWS + " step events of their own");
        }
        if (scanned.unreached() > 0) {
            why.add(scanned.unreached() + " not reached (" + scanned.ended() + ")");
        }
        final int candidatePeople = candidates.people().size() + candidates.leftOut().size();
        notes.add(named + " counted a day for everyone screened, a daily feature each: a day's event types ruled "
                  + "them out for all but " + candidatePeople + " people, whose steps' events were read in order ("
                  + scanned.events() + " events)" + (uncounted.isEmpty()
                ? "."
                : "; " + uncounted.size() + " of them have no chain feature, as not all their events were read ("
                  + String.join(", ", why) + "): " + String.join(", ", uncounted.stream()
                        .limit(RareValues.LISTED).toList()) + (uncounted.size() > RareValues.LISTED
                        ? ", ..."
                        : "") + "."));
        return new Counts(chains, counted, uncounted, notes, true);
    }

    /// The days a person's chain could start, from their event types a day: for some chain, its first step's events
    /// that day and each later step's that day or the next, in an order the steps' first and last times allow and
    /// within the window. Necessary for a chain, never enough.
    ///
    /// @param chains The chains.
    /// @param types  The fields the types are read from.
    /// @param rows   The person's rows of the aggregate (the day, then the type's fields as `g0`...).
    /// @param zone   The zone the days are in.
    /// @return The days, in order.
    static SortedSet<LocalDate> candidateDays(final List<Chain> chains,
                                              final ScreenRoles.TypeFields types,
                                              final List<Map<String, String>> rows,
                                              final ZoneId zone) {
        // Each step's first and last times a day, by chain and step.
        final Map<Chain, List<Map<LocalDate, Instant[]>>> byStep = new LinkedHashMap<>();
        chains.forEach(chain -> {
            final List<Map<LocalDate, Instant[]>> steps = new ArrayList<>();
            chain.steps().forEach(step -> steps.add(new HashMap<>()));
            byStep.put(chain, steps);
        });
        for (final Map<String, String> row : NullSafe.list(rows)) {
            final LocalDate date = date(row.get(AggregateQuery.BUCKET_COLUMN));
            final Instant first = ActivityProfiles.instant(row.get(ActivityProfiles.FIRST));
            final Instant last = ActivityProfiles.instant(row.get(ActivityProfiles.LAST));
            if (date == null || first == null || last == null) {
                continue;
            }
            final List<String> values = new ArrayList<>();
            for (int i = 0; i < types.groups().size(); i++) {
                values.add(NullSafe.trim(row.get(AggregateQuery.groupColumn(i))));
            }
            byStep.forEach((chain, steps) -> {
                for (int i = 0; i < chain.steps().size(); i++) {
                    if (matches(chain.steps().get(i), types, values)) {
                        steps.get(i).merge(date, new Instant[]{first, last}, ScreenChains::widest);
                    }
                }
            });
        }
        final SortedSet<LocalDate> days = new TreeSet<>();
        byStep.forEach((chain, steps) -> steps.getFirst().forEach((date, opening) -> {
            if (couldStart(chain, steps, date, opening)) {
                days.add(date);
            }
        }));
        return days;
    }

    // Whether a chain could start on a day: each later step's events that day or the next (a window is at most a
    // day), each step's last at or after the latest first time of the steps before it, and the span the window
    // allows (the earliest the last step can be, less the latest the first step is).
    private static boolean couldStart(final Chain chain,
                                      final List<Map<LocalDate, Instant[]>> steps,
                                      final LocalDate date,
                                      final Instant[] opening) {
        Instant lowest = opening[0];
        for (int i = 1; i < steps.size(); i++) {
            final Instant[] range = widest(steps.get(i).get(date), steps.get(i).get(date.plusDays(1)));
            if (range == null || range[1].isBefore(lowest)) {
                return false;
            }
            if (range[0].isAfter(lowest)) {
                lowest = range[0];
            }
        }
        return Duration.between(opening[1], lowest).compareTo(chain.within()) <= 0;
    }

    private static Instant[] widest(final Instant[] a, final Instant[] b) {
        if (a == null || b == null) {
            return a == null
                    ? b
                    : a;
        }
        return new Instant[]{a[0].isBefore(b[0])
                ? a[0]
                : b[0], a[1].isAfter(b[1])
                ? a[1]
                : b[1]};
    }

    /// @param step   A chain's step: a type, or `Element/Action` (or `Element`) for a source typed by the schema.
    /// @param types  The fields the types are read from.
    /// @param values A type's values of those fields, in order.
    /// @return True if the type is the step's, ignoring case.
    static boolean matches(final String step, final ScreenRoles.TypeFields types, final List<String> values) {
        if (types.typeField() != null) {
            return !values.isEmpty() && step.equalsIgnoreCase(values.getFirst());
        }
        final String[] parts = step.split("/", 2);
        if (values.isEmpty() || !parts[0].strip().equalsIgnoreCase(values.getFirst())) {
            return false;
        }
        return parts.length == 1 || (values.size() > 1 && parts[1].strip().equalsIgnoreCase(values.get(1)));
    }

    // The scan of the candidates' steps' events, a chunk of people at a time, each person's chains counted as their
    // events arrive.
    private static Scanned scan(final List<Chain> chains,
                                final Read read,
                                final Candidates candidates,
                                final ElasticKeyStreams streams,
                                final Map<String, SortedMap<LocalDate, Map<String, Double>>> counted,
                                final Set<String> uncounted) {
        if (candidates.people().isEmpty()) {
            return new Scanned(0, 0, 0, null);
        }
        final ElasticKeyStreams.Target target = streams.target(List.of(read.doc()));
        final Map<String, ElasticEql.Field> mapping = target.docs().isEmpty()
                ? Map.of()
                : target.docs().getFirst().fields();
        final ElasticEql.Field personField = mapping.get(read.person());
        final JoinKeys.Kind kind = Objects.requireNonNullElse(JoinKeys.kind(personField == null
                ? null
                : personField.nativeType()), JoinKeys.Kind.TEXT);
        final Comparator<List<Object>> order = JoinKeys.comparator(List.of(kind));
        final List<String> people = new ArrayList<>(candidates.people().keySet());
        people.sort((a, b) -> order.compare(List.of(a), List.of(b)));
        final ExpressionOperator filter = filter(chains, read.types(), read.where());
        final List<Side> chunks = new ArrayList<>();
        for (int from = 0; from < people.size(); from += CHUNK_PEOPLE) {
            final List<String> chunk = people.subList(from, Math.min(people.size(), from + CHUNK_PEOPLE));
            final LocalDate first = chunk.stream().map(who -> candidates.people().get(who).first())
                    .min(Comparator.naturalOrder()).orElseThrow();
            final LocalDate last = chunk.stream().map(who -> candidates.people().get(who).last())
                    .max(Comparator.naturalOrder()).orElseThrow();
            final Instant start = later(read.from(), first.atStartOfDay(read.zone()).toInstant());
            final Instant end = earlier(read.to(), last.plusDays(2).atStartOfDay(read.zone()).toInstant());
            chunks.add(new Side(read.doc(), List.of(new KeyField(read.person(), List.of())), filter,
                    new TimeRange(null, start.toString(), end.toString()), KeyRange.ALL,
                    List.of(new ArrayList<>(chunk))));
        }
        final JoinBudget budget = new JoinBudget(MAX_EVENTS, Long.MAX_VALUE, read.deadline(), read.stopped());
        final Set<String> reached = new LinkedHashSet<>();
        int cut = 0;
        long events = 0;
        try (final KeyGroupSource source = KeyGroupSource.scan(streams, chunks, read.types().groups(), PAGE_SIZE,
                order, budget)) {
            KeyGroup group;
            while ((group = source.next()) != null) {
                ToolDeadline.checkStop();
                final String who = text(group.key().isEmpty()
                        ? null
                        : group.key().getFirst());
                events += group.rows().size();
                if (who == null || !candidates.people().containsKey(who)) {
                    continue;
                }
                reached.add(who);
                if (group.count() > group.rows().size()) {
                    uncounted.add(who);
                    cut++;
                    continue;
                }
                final SortedMap<LocalDate, Map<String, Double>> days = chainsADay(chains, read.types(),
                        group.rows(), read.zone());
                if (!days.isEmpty()) {
                    counted.put(who, days);
                }
            }
        }
        if (budget.reached() == JoinBudget.Limit.STOPPED) {
            ToolDeadline.checkStop();
        }
        if (budget.reached() == null) {
            return new Scanned(events, cut, 0, null);
        }
        // Everyone the scan didn't finish: the person it was on when it ended may be part read.
        final int before = uncounted.size();
        people.stream().filter(who -> !reached.contains(who)).forEach(uncounted::add);
        if (!reached.isEmpty()) {
            final String lastReached = List.copyOf(reached).getLast();
            uncounted.add(lastReached);
            counted.remove(lastReached);
        }
        final String ended = switch (budget.reached()) {
            case ROWS -> "the scan's cap of " + MAX_EVENTS + " events";
            case TIME -> "the time limit";
            default -> "the scan was stopped";
        };
        return new Scanned(events, cut, uncounted.size() - before, ended);
    }

    /// A person's completed chains a day, from their steps' events in time order.
    ///
    /// @param chains The chains.
    /// @param types  The fields the types are read from.
    /// @param rows   The person's events, in time order, each with its type's fields.
    /// @param zone   The zone the days are in.
    /// @return Each day's count of each chain (by its feature); a day with none left out.
    static SortedMap<LocalDate, Map<String, Double>> chainsADay(final List<Chain> chains,
                                                               final ScreenRoles.TypeFields types,
                                                               final List<Row> rows,
                                                               final ZoneId zone) {
        final SortedMap<LocalDate, Map<String, Double>> days = new TreeMap<>();
        for (final Chain chain : chains) {
            final List<List<Row>> steps = new ArrayList<>();
            final List<StreamSequences.Rule> rules = new ArrayList<>();
            for (final String step : chain.steps()) {
                steps.add(rows.stream()
                        .filter(row -> row.time() != null && matches(step, types, values(row, types)))
                        .toList());
                rules.add(new StreamSequences.Rule(false, 1));
            }
            for (final List<List<Row>> found : StreamSequences.match(rules, steps, List.of(),
                    chain.within().toMillis())) {
                final LocalDate day = Instant.ofEpochMilli(found.getFirst().getFirst().time()).atZone(zone)
                        .toLocalDate();
                days.computeIfAbsent(day, k -> new LinkedHashMap<>()).merge(chain.feature(), 1.0, Double::sum);
            }
        }
        return days;
    }

    private static List<String> values(final Row row, final ScreenRoles.TypeFields types) {
        final List<String> values = new ArrayList<>();
        for (final String field : types.groups()) {
            final List<Object> held = row.fields().get(field);
            values.add(held == null || held.isEmpty()
                    ? ""
                    : NullSafe.trim(text(held.getFirst())));
        }
        return values;
    }

    /// The scan's filter: an event of any chain's step (its type, ignoring case), and the call's `where`.
    ///
    /// @param chains The chains.
    /// @param types  The fields the types are read from.
    /// @param where  Each field's values an event must hold; empty for all.
    /// @return The filter.
    static ExpressionOperator filter(final List<Chain> chains,
                                     final ScreenRoles.TypeFields types,
                                     final Map<String, List<String>> where) {
        final Set<String> steps = new LinkedHashSet<>();
        chains.forEach(chain -> chain.steps().forEach(step -> steps.add(step.toLowerCase(Locale.ROOT))));
        final List<ExpressionItem> anyStep = new ArrayList<>();
        for (final String step : steps) {
            if (types.typeField() != null) {
                anyStep.add(equalsIgnoringCase(types.typeField(), step));
                continue;
            }
            final String[] parts = step.split("/", 2);
            final List<ExpressionItem> both = new ArrayList<>();
            both.add(equalsIgnoringCase(types.elementField(), parts[0].strip()));
            if (parts.length > 1 && types.actionField() != null) {
                both.add(equalsIgnoringCase(types.actionField(), parts[1].strip()));
            }
            anyStep.add(ExpressionOperator.builder().op(Op.AND).children(both).build());
        }
        final List<ExpressionItem> all = new ArrayList<>();
        all.add(ExpressionOperator.builder().op(Op.OR).children(anyStep).build());
        NullSafe.map(where).forEach((field, values) -> all.add(ExpressionOperator.builder().op(Op.OR)
                .children(NullSafe.list(values).stream()
                        .map(value -> (ExpressionItem) ExpressionTerm.builder().field(field)
                                .condition(Condition.EQUALS).value(value).build())
                        .toList())
                .build()));
        return ExpressionOperator.builder().op(Op.AND).children(all).build();
    }

    private static ExpressionItem equalsIgnoringCase(final String field, final String value) {
        return ExpressionTerm.builder()
                .field(field)
                .condition(Condition.EQUALS)
                .value(value)
                .options(Map.of(StreamFilters.CASE_INSENSITIVE, "true"))
                .build();
    }

    private static String text(final Object value) {
        if (value == null) {
            return null;
        }
        if (value instanceof final Double number && number == Math.rint(number) && !number.isInfinite()) {
            return String.valueOf(number.longValue());
        }
        return String.valueOf(value);
    }

    private static LocalDate date(final String value) {
        if (NullSafe.isBlankString(value)) {
            return null;
        }
        try {
            return LocalDate.parse(value.strip());
        } catch (final RuntimeException e) {
            return null;
        }
    }

    private static Instant later(final Instant a, final Instant b) {
        return a.isAfter(b)
                ? a
                : b;
    }

    private static Instant earlier(final Instant a, final Instant b) {
        return a.isBefore(b)
                ? a
                : b;
    }


    // --------------------------------------------------------------------------------


    /// How a source's chains are read.
    ///
    /// @param sourceName The source's name, as the result names it.
    /// @param doc        The index.
    /// @param elastic    True if it is an Elastic Index.
    /// @param person     The person field.
    /// @param types      The fields its event types are read from.
    /// @param where      Each field's values an event must hold (the call's `where`); empty for all.
    /// @param from       The screen's start.
    /// @param to         The screen's end.
    /// @param zone       The zone the days are in.
    /// @param deadline   When the scan must end.
    /// @param stopped    True once the user has stopped the call.
    record Read(String sourceName,
                DocRef doc,
                boolean elastic,
                String person,
                ScreenRoles.TypeFields types,
                Map<String, List<String>> where,
                Instant from,
                Instant to,
                ZoneId zone,
                Instant deadline,
                BooleanSupplier stopped) {

    }


    // --------------------------------------------------------------------------------


    /// A source's chain counts.
    static final class Counts {

        /// No chains: nothing counted, nothing said.
        static final Counts NONE = new Counts(List.of(), Map.of(), Set.of(), List.of(), false);

        private final List<Chain> chains;
        private final Map<String, SortedMap<LocalDate, Map<String, Double>>> counted;
        private final Set<String> uncounted;
        private final List<String> notes;
        private final boolean read;

        private Counts(final List<Chain> chains,
                       final Map<String, SortedMap<LocalDate, Map<String, Double>>> counted,
                       final Set<String> uncounted,
                       final List<String> notes,
                       final boolean read) {
            this.chains = List.copyOf(chains);
            this.counted = counted;
            this.uncounted = Set.copyOf(uncounted);
            this.notes = List.copyOf(notes);
            this.read = read;
        }

        private static Counts notCounted(final List<String> notes) {
            return new Counts(List.of(), Map.of(), Set.of(), notes, false);
        }

        /// @return What the result says of them.
        List<String> notes() {
            return notes;
        }

        /// @param person A person screened.
        /// @return Their chain features: each chain's completed chains a day (a day with none not held, so 0); none
        /// where the chains weren't counted, or not all of the person's events were read.
        Map<String, SortedMap<LocalDate, Double>> features(final String person) {
            if (!read || uncounted.contains(person)) {
                return Map.of();
            }
            final Map<String, SortedMap<LocalDate, Double>> features = new TreeMap<>();
            chains.forEach(chain -> features.put(chain.feature(), new TreeMap<>()));
            NullSafe.map(counted.get(person)).forEach((day, byChain) -> byChain.forEach((feature, count) ->
                    features.computeIfAbsent(feature, k -> new TreeMap<>()).put(day, count)));
            return Collections.unmodifiableMap(features);
        }
    }


    // --------------------------------------------------------------------------------


    // The candidate people and their days, capped.
    private static final class Candidates {

        private final Map<String, SortedSet<LocalDate>> people = new LinkedHashMap<>();
        private final List<String> leftOut = new ArrayList<>();
        private int days;

        // A person past the cap is left out (not counted, never taken for none).
        void add(final String person, final SortedSet<LocalDate> candidate) {
            if (!leftOut.isEmpty() || days + candidate.size() > MAX_CANDIDATE_DAYS) {
                leftOut.add(person);
                return;
            }
            days += candidate.size();
            people.put(person, candidate);
        }

        Map<String, SortedSet<LocalDate>> people() {
            return people;
        }

        List<String> leftOut() {
            return leftOut;
        }
    }


    // --------------------------------------------------------------------------------


    // What the scan read: its events, the people with more of their own than are held, the people it didn't finish,
    // and why it ended early (null if it didn't).
    private record Scanned(long events, int cut, int unreached, String ended) {

    }
}
