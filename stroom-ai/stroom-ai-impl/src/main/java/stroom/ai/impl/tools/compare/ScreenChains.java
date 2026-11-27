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
import stroom.ai.impl.tools.accounts.Identity;
import stroom.ai.impl.tools.instructions.AccountRules;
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
import java.util.Collection;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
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
import java.util.function.BiConsumer;
import java.util.function.BooleanSupplier;
import java.util.function.UnaryOperator;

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
                    if (matches(chain.stepType(i), types, values)) {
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
        final Set<String> stepTypes = new LinkedHashSet<>();
        chains.forEach(chain -> stepTypes.addAll(chain.stepTypes()));
        final int[] cut = new int[1];
        final Pass pass = scanPeople(stepTypes, read, candidates.people(), streams, (who, group) -> {
            if (group.count() > group.rows().size()) {
                uncounted.add(who);
                cut[0]++;
                return;
            }
            final SortedMap<LocalDate, Map<String, Double>> days = chainsADay(chains, read.types(), group.rows(),
                    read.zone());
            if (!days.isEmpty()) {
                counted.put(who, days);
            }
        });
        if (pass.ended() == null) {
            return new Scanned(pass.events(), cut[0], 0, null);
        }
        // Everyone the scan didn't finish: the person it was on when it ended may be part read.
        final int before = uncounted.size();
        candidates.people().keySet().stream().filter(who -> !pass.reached().contains(who)).forEach(uncounted::add);
        NullSafe.consume(pass.lastReached(), last -> {
            uncounted.add(last);
            counted.remove(last);
        });
        return new Scanned(pass.events(), cut[0], uncounted.size() - before, pass.ended());
    }

    // One scan of an index's events of the step types for the people given (by its person field), a chunk of people
    // at a time in person order, each person's events handed on as they arrive; within the caps and the time limit.
    private static Pass scanPeople(final Collection<String> stepTypes,
                                   final Read read,
                                   final Map<String, SortedSet<LocalDate>> candidates,
                                   final ElasticKeyStreams streams,
                                   final BiConsumer<String, KeyGroup> each) {
        final ElasticKeyStreams.Target target = streams.target(List.of(read.doc()));
        final Map<String, ElasticEql.Field> mapping = target.docs().isEmpty()
                ? Map.of()
                : target.docs().getFirst().fields();
        final ElasticEql.Field personField = mapping.get(read.person());
        final JoinKeys.Kind kind = Objects.requireNonNullElse(JoinKeys.kind(personField == null
                ? null
                : personField.nativeType()), JoinKeys.Kind.TEXT);
        final Comparator<List<Object>> order = JoinKeys.comparator(List.of(kind));
        final List<String> people = new ArrayList<>(candidates.keySet());
        people.sort((a, b) -> order.compare(List.of(a), List.of(b)));
        final ExpressionOperator filter = filterTypes(stepTypes, read.types(), read.where());
        final List<Side> chunks = new ArrayList<>();
        for (int from = 0; from < people.size(); from += CHUNK_PEOPLE) {
            final List<String> chunk = people.subList(from, Math.min(people.size(), from + CHUNK_PEOPLE));
            final LocalDate first = chunk.stream().map(who -> candidates.get(who).first())
                    .min(Comparator.naturalOrder()).orElseThrow();
            final LocalDate last = chunk.stream().map(who -> candidates.get(who).last())
                    .max(Comparator.naturalOrder()).orElseThrow();
            final Instant start = later(read.from(), first.atStartOfDay(read.zone()).toInstant());
            final Instant end = earlier(read.to(), last.plusDays(2).atStartOfDay(read.zone()).toInstant());
            chunks.add(new Side(read.doc(), List.of(new KeyField(read.person(), List.of())), filter,
                    new TimeRange(null, start.toString(), end.toString()), KeyRange.ALL,
                    List.of(new ArrayList<>(chunk))));
        }
        final JoinBudget budget = new JoinBudget(MAX_EVENTS, Long.MAX_VALUE, read.deadline(), read.stopped());
        final Set<String> reached = new LinkedHashSet<>();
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
                if (who == null || !candidates.containsKey(who)) {
                    continue;
                }
                reached.add(who);
                each.accept(who, group);
            }
        }
        if (budget.reached() == JoinBudget.Limit.STOPPED) {
            ToolDeadline.checkStop();
        }
        if (budget.reached() == null) {
            return new Pass(events, reached, null, null);
        }
        final String ended = switch (budget.reached()) {
            case ROWS -> "the scan's cap of " + MAX_EVENTS + " events";
            case TIME -> "the time limit";
            default -> "the scan was stopped";
        };
        return new Pass(events, reached, reached.isEmpty()
                ? null
                : List.copyOf(reached).getLast(), ended);
    }

    /// Counts a chain whose steps are of several indexes (`<index>:<type>`; decided by the user 2026-11-27): each
    /// index's steps pre-filtered by day from that index's own aggregate, and the candidates' events of its steps
    /// scanned from it, as a chain of one index is (the same pre-filter, and the same caps an index), the events
    /// merged by person ([PersonKeys]: the person id where an index holds one, else the person of a linked account)
    /// before the chain is matched in time order. An Elastic Index only, each index typed, and each one the screen
    /// reads; otherwise not counted, said.
    ///
    /// @param chain  The chain.
    /// @param reads  How each index the screen reads is read, by its name in lower case.
    /// @param people Each of those indexes' aggregate ([#AGGREGATE]) a person at a time, by its name in lower case;
    ///               closed here.
    /// @param keys   The person each index's person value is of.
    /// @param streams Reads the candidates' events, or null where there is none (then not counted).
    /// @return The counts, keyed by the person the chain's first step's index gives ([Counts#features]).
    static Counts countAcross(final Chain chain,
                              final Map<String, Read> reads,
                              final Map<String, PopulationScreen.People> people,
                              final PersonKeys keys,
                              final ElasticKeyStreams streams) {
        final List<String> notes = new ArrayList<>();
        final String named = "The skill's chain across indexes (" + chain.line().substring(2) + ")";
        final List<String> indexes = chain.indexes();
        String why = null;
        for (final String index : indexes) {
            final Read read = reads.get(index.toLowerCase(Locale.ROOT));
            if (read == null) {
                why = index + " isn't one of the sources screened";
            } else if (streams == null || !read.elastic()) {
                why = index + " isn't an Elastic Index (counting a chain in order reads each of its events, which "
                      + "only an Elastic Index can be scanned for)";
            } else if (!read.types().usable()) {
                why = index + " has no event type field (nor element and Action fields) to read its steps' types "
                      + "from";
            }
            if (why != null) {
                break;
            }
        }
        if (why != null) {
            NullSafe.map(people).values().forEach(PopulationScreen.People::close);
            notes.add(named + " isn't counted: " + why + ".");
            return Counts.notCounted(notes);
        }

        // 1. The day pre-filter, an index at a time: each person's steps' first and last times a day, by the person
        // their index's value is of.
        final Map<String, List<Map<LocalDate, Instant[]>>> byPerson = new HashMap<>();
        final Map<String, Map<String, String>> personOf = new LinkedHashMap<>();
        final List<String> cutShort = new ArrayList<>();
        for (final String index : indexes) {
            final String lower = index.toLowerCase(Locale.ROOT);
            final Read read = reads.get(lower);
            final List<Integer> own = positions(chain, index);
            final PopulationScreen.People theirs = people.get(lower);
            final Map<String, String> raw = personOf.computeIfAbsent(lower, k -> new HashMap<>());
            if (theirs == null) {
                continue;
            }
            try {
                Optional<ScreenPages.Person> next = theirs.next();
                while (next.isPresent()) {
                    ToolDeadline.checkStop();
                    final String who = next.get().person();
                    final List<Map<String, String>> rows = NullSafe.list(next.get().rows().get(AGGREGATE));
                    next = theirs.next();
                    final String person = keys.of(index, who);
                    if (person == null) {
                        continue;
                    }
                    final List<Map<LocalDate, Instant[]>> steps = byPerson.getOrDefault(person, emptySteps(chain));
                    if (stepDays(chain, own, read.types(), rows, read.zone(), steps)) {
                        byPerson.putIfAbsent(person, steps);
                        raw.put(who, person);
                    }
                }
                if (theirs.cutShort(AGGREGATE)) {
                    cutShort.add(index);
                }
            } finally {
                theirs.close();
            }
        }
        if (!cutShort.isEmpty()) {
            notes.add(named + ": the aggregate of event types reached the row limit in " + String.join(", ",
                    cutShort) + ", so some people's chains may be missed.");
        }
        final Candidates candidates = new Candidates();
        new TreeMap<>(byPerson).forEach((person, steps) -> {
            final SortedSet<LocalDate> days = new TreeSet<>();
            steps.getFirst().forEach((date, opening) -> {
                if (couldStart(chain, steps, date, opening)) {
                    days.add(date);
                }
            });
            if (!days.isEmpty()) {
                candidates.add(person, days);
            }
        });

        // 2. The candidates' events of each index's steps, merged by person.
        final Map<String, List<List<Row>>> stepRows = new HashMap<>();
        final Set<String> uncounted = new LinkedHashSet<>(candidates.leftOut());
        final List<String> ended = new ArrayList<>();
        long events = 0;
        int cut = 0;
        for (final String index : indexes) {
            final String lower = index.toLowerCase(Locale.ROOT);
            final Read read = reads.get(lower);
            final List<Integer> own = positions(chain, index);
            final Map<String, SortedSet<LocalDate>> wanted = new LinkedHashMap<>();
            NullSafe.map(personOf.get(lower)).forEach((who, person) -> {
                if (candidates.people().containsKey(person)) {
                    wanted.put(who, candidates.people().get(person));
                }
            });
            if (wanted.isEmpty()) {
                continue;
            }
            final List<String> stepTypes = own.stream().map(chain::stepType).toList();
            final int[] cutHere = new int[1];
            final Pass pass = scanPeople(stepTypes, read, wanted, streams, (who, group) -> {
                final String person = personOf.get(lower).get(who);
                if (group.count() > group.rows().size()) {
                    uncounted.add(person);
                    cutHere[0]++;
                    return;
                }
                final List<List<Row>> steps = stepRows.computeIfAbsent(person, k -> {
                    final List<List<Row>> empty = new ArrayList<>();
                    chain.steps().forEach(step -> empty.add(new ArrayList<>()));
                    return empty;
                });
                for (final Row row : group.rows()) {
                    if (row.time() == null) {
                        continue;
                    }
                    final List<String> values = values(row, read.types());
                    for (final int step : own) {
                        if (matches(chain.stepType(step), read.types(), values)) {
                            steps.get(step).add(row);
                        }
                    }
                }
            });
            events += pass.events();
            cut += cutHere[0];
            if (pass.ended() != null) {
                ended.add(index + ": " + pass.ended());
                wanted.keySet().stream()
                        .filter(who -> !pass.reached().contains(who))
                        .forEach(who -> uncounted.add(personOf.get(lower).get(who)));
                NullSafe.consume(pass.lastReached(), last -> uncounted.add(personOf.get(lower).get(last)));
            }
        }
        final Map<String, SortedMap<LocalDate, Map<String, Double>>> counted = new HashMap<>();
        final List<StreamSequences.Rule> rules = new ArrayList<>();
        chain.steps().forEach(step -> rules.add(new StreamSequences.Rule(false, 1)));
        stepRows.forEach((person, steps) -> {
            ToolDeadline.checkStop();
            if (uncounted.contains(person) || steps.stream().anyMatch(List::isEmpty)) {
                return;
            }
            final List<List<Row>> ordered = steps.stream()
                    .map(rows -> rows.stream().sorted(Comparator.comparingLong(Row::time)).toList())
                    .toList();
            for (final List<List<Row>> found : StreamSequences.match(rules, ordered, List.of(),
                    chain.within().toMillis())) {
                final LocalDate day = Instant.ofEpochMilli(found.getFirst().getFirst().time())
                        .atZone(reads.get(indexes.getFirst().toLowerCase(Locale.ROOT)).zone()).toLocalDate();
                counted.computeIfAbsent(person, k -> new TreeMap<>()).computeIfAbsent(day,
                        k -> new LinkedHashMap<>()).merge(chain.feature(), 1.0, Double::sum);
            }
        });
        final List<String> because = new ArrayList<>();
        if (!candidates.leftOut().isEmpty()) {
            because.add(candidates.leftOut().size() + " past the cap of " + MAX_CANDIDATE_DAYS + " candidate days");
        }
        if (cut > 0) {
            because.add(cut + " with more than " + KeyGroupSource.MAX_KEY_ROWS + " step events of their own");
        }
        if (!ended.isEmpty()) {
            because.add("not reached (" + String.join("; ", ended) + ")");
        }
        notes.add(named + " counted a day for everyone screened, a daily feature under " + indexes.getFirst()
                  + " (its first step's index), the events of " + String.join(", ", indexes) + " merged by person: "
                  + "a day's event types ruled it out for all but " + (candidates.people().size()
                                                                        + candidates.leftOut().size())
                  + " people, whose steps' events were read in order (" + events + " events)"
                  + (uncounted.isEmpty()
                ? "."
                : "; " + uncounted.size() + " of them have no chain feature, as not all their events were read ("
                  + String.join(", ", because) + "): " + String.join(", ", uncounted.stream()
                        .limit(RareValues.LISTED).toList()) + (uncounted.size() > RareValues.LISTED
                        ? ", ..."
                        : "") + "."));
        final String first = indexes.getFirst();
        return new Counts(List.of(chain), counted, uncounted, notes, true, who -> keys.of(first, who));
    }

    // The positions of the chain's steps of an index.
    private static List<Integer> positions(final Chain chain, final String index) {
        final List<Integer> out = new ArrayList<>();
        for (int i = 0; i < chain.steps().size(); i++) {
            if (chain.stepSource(i).equalsIgnoreCase(index)) {
                out.add(i);
            }
        }
        return out;
    }

    private static List<Map<LocalDate, Instant[]>> emptySteps(final Chain chain) {
        final List<Map<LocalDate, Instant[]>> out = new ArrayList<>();
        chain.steps().forEach(step -> out.add(new HashMap<>()));
        return out;
    }

    // Adds a person's rows of an index's aggregate to their steps' first and last times a day (only the index's own
    // steps); true if any row was of one.
    private static boolean stepDays(final Chain chain,
                                    final List<Integer> own,
                                    final ScreenRoles.TypeFields types,
                                    final List<Map<String, String>> rows,
                                    final ZoneId zone,
                                    final List<Map<LocalDate, Instant[]>> steps) {
        boolean any = false;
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
            for (final int step : own) {
                if (matches(chain.stepType(step), types, values)) {
                    steps.get(step).merge(date, new Instant[]{first, last}, ScreenChains::widest);
                    any = true;
                }
            }
        }
        return any;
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
            for (final String step : chain.stepTypes()) {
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
        chains.forEach(chain -> chain.stepTypes().forEach(steps::add));
        return filterTypes(steps, types, where);
    }

    /// The scan's filter: an event of any of the types (ignoring case), and the call's `where`.
    ///
    /// @param stepTypes The steps' types.
    /// @param types     The fields the types are read from.
    /// @param where     Each field's values an event must hold; empty for all.
    /// @return The filter.
    static ExpressionOperator filterTypes(final Collection<String> stepTypes,
                                          final ScreenRoles.TypeFields types,
                                          final Map<String, List<String>> where) {
        final Set<String> steps = new LinkedHashSet<>();
        stepTypes.forEach(step -> steps.add(step.toLowerCase(Locale.ROOT)));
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
        private final UnaryOperator<String> keyOf;
        private final List<Counts> more;

        private Counts(final List<Chain> chains,
                       final Map<String, SortedMap<LocalDate, Map<String, Double>>> counted,
                       final Set<String> uncounted,
                       final List<String> notes,
                       final boolean read) {
            this(chains, counted, uncounted, notes, read, UnaryOperator.identity(), List.of());
        }

        private Counts(final List<Chain> chains,
                       final Map<String, SortedMap<LocalDate, Map<String, Double>>> counted,
                       final Set<String> uncounted,
                       final List<String> notes,
                       final boolean read,
                       final UnaryOperator<String> keyOf) {
            this(chains, counted, uncounted, notes, read, keyOf, List.of());
        }

        private Counts(final List<Chain> chains,
                       final Map<String, SortedMap<LocalDate, Map<String, Double>>> counted,
                       final Set<String> uncounted,
                       final List<String> notes,
                       final boolean read,
                       final UnaryOperator<String> keyOf,
                       final List<Counts> more) {
            this.chains = List.copyOf(chains);
            this.counted = counted;
            this.uncounted = new HashSet<>(uncounted);
            this.notes = List.copyOf(notes);
            this.read = read;
            this.keyOf = keyOf;
            this.more = List.copyOf(more);
        }

        private static Counts notCounted(final List<String> notes) {
            return new Counts(List.of(), Map.of(), Set.of(), notes, false);
        }

        /// @param others Other counts of the same source (e.g. a chain across indexes), or null.
        /// @return These with theirs: each person's features from both, and both's notes.
        Counts with(final Counts others) {
            if (others == null || others == NONE) {
                return this;
            }
            if (this == NONE) {
                return others;
            }
            final List<Counts> all = new ArrayList<>(more);
            all.add(others);
            return new Counts(chains, counted, uncounted, concat(notes, others.notes), read, keyOf, all);
        }

        private static List<String> concat(final List<String> a, final List<String> b) {
            final List<String> out = new ArrayList<>(a);
            out.addAll(b);
            return out;
        }

        /// @return What the result says of them.
        List<String> notes() {
            return notes;
        }

        /// @param person A person screened.
        /// @return Their chain features: each chain's completed chains a day (a day with none not held, so 0); none
        /// where the chains weren't counted, or not all of the person's events were read.
        Map<String, SortedMap<LocalDate, Double>> features(final String person) {
            final Map<String, SortedMap<LocalDate, Double>> features = new TreeMap<>();
            more.forEach(other -> features.putAll(other.features(person)));
            final String key = keyOf.apply(person);
            if (!read || key == null || uncounted.contains(key)) {
                return Collections.unmodifiableMap(features);
            }
            chains.forEach(chain -> features.put(chain.feature(), new TreeMap<>()));
            NullSafe.map(counted.get(key)).forEach((day, byChain) -> byChain.forEach((feature, count) ->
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


    // --------------------------------------------------------------------------------


    // One index's scan: its events, the people it reached, the last of them (part read where it ended early), and why
    // it ended early (null if it didn't).
    private record Pass(long events, Set<String> reached, String lastReached, String ended) {

    }


    // --------------------------------------------------------------------------------


    /// The person an index's person value is of, so a chain across indexes merges each person's events: the value
    /// itself where the index holds a person id, else the person of a linked account (by the identity source, or an
    /// `## Accounts` line).
    @FunctionalInterface
    interface PersonKeys {

        /// Each value its own person, whatever the case.
        PersonKeys AS_IS = (index, value) -> value == null
                ? null
                : value.strip().toLowerCase(Locale.ROOT);

        /// @param index The index's name.
        /// @param value Its person field's value.
        /// @return The person, in lower case; null for none.
        String of(String index, String value);

        /// @param identity     The identity source in force, or null.
        /// @param linesByIndex Each index's `## Accounts` lines (by its name in lower case), for one read by logon id.
        /// @return The person each value is of: the identity source's person holding the account (or whose id it
        /// is), else the account a `linked:` line names it to, else the account a naming rule's shape is of, else
        /// the value itself.
        static PersonKeys of(final Identity identity, final Map<String, List<AccountRules.Line>> linesByIndex) {
            return (index, value) -> {
                if (value == null) {
                    return null;
                }
                if (identity != null) {
                    final Set<String> held = new TreeSet<>(String.CASE_INSENSITIVE_ORDER);
                    identity.holders(value).forEach(holding -> held.add(holding.person().id()));
                    if (held.size() == 1) {
                        return held.iterator().next().toLowerCase(Locale.ROOT);
                    }
                    final Optional<Identity.Person> person = identity.person(value);
                    if (held.isEmpty() && person.isPresent()) {
                        return person.get().id().toLowerCase(Locale.ROOT);
                    }
                }
                final List<AccountRules.Line> lines = NullSafe.list(NullSafe.map(linesByIndex)
                        .get(NullSafe.string(index).toLowerCase(Locale.ROOT)));
                for (final AccountRules.Line line : lines) {
                    for (final AccountRules.Link link : line.links()) {
                        if (AccountRules.sameAccount(link.account(), value)) {
                            return AS_IS.of(index, link.to());
                        }
                    }
                }
                final String domain = AccountRules.domainOf(value);
                for (final AccountRules.Line line : lines) {
                    if (line.kind() == AccountRules.Kind.ANY_DOMAIN || (line.kind() == AccountRules.Kind.DOMAIN
                                                                       && AccountRules.sameDomain(line.domain(),
                            domain))) {
                        for (final AccountRules.Shape shape : line.shapes()) {
                            final Optional<String> base = shape.baseOf(AccountRules.bareOf(value));
                            if (base.isPresent()) {
                                return AS_IS.of(index, base.get());
                            }
                        }
                    }
                }
                return AS_IS.of(index, AccountRules.bareOf(value));
            };
        }
    }
}
