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

import stroom.ai.impl.tools.compare.ActivityScoring.PeerData;
import stroom.ai.impl.tools.compare.AggregateQuery.Bucket;
import stroom.ai.impl.tools.compare.AggregateQuery.Kind;
import stroom.ai.impl.tools.compare.AggregateQuery.Metric;
import stroom.ai.impl.tools.compare.AggregateQuery.Source;
import stroom.ai.impl.tools.compare.AggregateRunner.Context;
import stroom.ai.impl.tools.compare.AggregateRunner.Page;
import stroom.ai.impl.workspace.ToolDeadline;
import stroom.util.shared.NullSafe;

import java.time.Instant;
import java.time.LocalDate;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.SortedMap;
import java.util.TreeMap;

/// A population screen's peers, from an indexed group field only (decided with the user 2026-11-27): each person's
/// group is the value of the field on most of their events; a group's peers are a sample of its members (at most
/// [#SAMPLE], chosen by a hash of their ids, so the same each run), whose events a day are read once for everyone,
/// so the memory held is a sample a group, never everyone's days. Each person is compared with their group's sample,
/// themselves left out, as one person's comparison compares them with their peers.
final class ScreenPeers {

    /// The most members of a group whose days are read as its peers.
    static final int SAMPLE = 50;
    /// The most people whose days are read as peers, across the groups (a terms condition's own cap).
    static final int MAX_SAMPLED = 65_536;
    private static final String GROUP_EVENTS = "events";

    private final String field;
    private final Map<String, String> groupOf;
    private final Map<String, List<String>> sampled;
    private final Map<String, SortedMap<LocalDate, Double>> days;
    private final int queries;

    private ScreenPeers(final String field,
                        final Map<String, String> groupOf,
                        final Map<String, List<String>> sampled,
                        final Map<String, SortedMap<LocalDate, Double>> days,
                        final int queries) {
        this.field = field;
        this.groupOf = groupOf;
        this.sampled = sampled;
        this.days = days;
        this.queries = queries;
    }

    /// Reads everyone's group and their groups' samples' events a day, a page at a time.
    ///
    /// @param runner  Reads the aggregates.
    /// @param source  The index.
    /// @param person  The person field.
    /// @param field   The group field.
    /// @param where   Each field's values an event must hold; empty for all.
    /// @param from    The period's start.
    /// @param to      The period's end.
    /// @param context The call's zone, limits and stop.
    /// @return The peers.
    static ScreenPeers read(final AggregateRunner runner,
                            final Source source,
                            final String person,
                            final String field,
                            final Map<String, List<String>> where,
                            final Instant from,
                            final Instant to,
                            final Context context) {
        // Each person's group: the value on most of their events.
        final AggregateQuery groups = new AggregateQuery(source, where, from, to, Bucket.NONE, List.of(person, field),
                List.of(new Metric(Kind.COUNT, null, GROUP_EVENTS)), ActivityProfiles.MAX_ROWS);
        final Map<String, String> groupOf = new HashMap<>();
        final Map<String, Double> most = new HashMap<>();
        int queries = 0;
        Map<String, Object> after = null;
        do {
            final Page page = runner.page(groups, after, ScreenPages.PAGE_SIZE, context);
            queries += page.queries();
            for (final Map<String, String> row : page.rows()) {
                ToolDeadline.checkStop();
                final String who = NullSafe.trim(row.get(AggregateQuery.groupColumn(0)));
                final String group = NullSafe.trim(row.get(AggregateQuery.groupColumn(1)));
                final double events = ActivityProfiles.number(row.get(GROUP_EVENTS));
                if (!who.isEmpty() && !group.isEmpty() && events > most.getOrDefault(who, -1.0)) {
                    most.put(who, events);
                    groupOf.put(who, group);
                }
            }
            after = page.rows().isEmpty()
                    ? null
                    : page.after();
        } while (after != null);
        final Map<String, List<String>> sampled = sample(groupOf, SAMPLE + 1);
        final List<String> sample = new ArrayList<>();
        sampled.values().forEach(sample::addAll);
        final Map<String, SortedMap<LocalDate, Double>> days = new HashMap<>();
        if (!sample.isEmpty()) {
            final Map<String, List<String>> filters = new LinkedHashMap<>(where);
            filters.put(person, sample.size() > MAX_SAMPLED
                    ? sample.subList(0, MAX_SAMPLED)
                    : sample);
            final AggregateQuery daily = new AggregateQuery(source, filters, from, to, Bucket.DAY, List.of(person),
                    List.of(new Metric(Kind.COUNT, null, GROUP_EVENTS)), ActivityProfiles.MAX_ROWS);
            after = null;
            do {
                final Page page = runner.page(daily, after, ScreenPages.PAGE_SIZE, context);
                queries += page.queries();
                for (final Map<String, String> row : page.rows()) {
                    ToolDeadline.checkStop();
                    final String who = NullSafe.trim(row.get(AggregateQuery.groupColumn(0)));
                    final LocalDate date = date(row.get(AggregateQuery.BUCKET_COLUMN));
                    if (!who.isEmpty() && date != null) {
                        days.computeIfAbsent(who, k -> new TreeMap<>()).merge(date,
                                ActivityProfiles.number(row.get(GROUP_EVENTS)), Double::sum);
                    }
                }
                after = page.rows().isEmpty()
                        ? null
                        : page.after();
            } while (after != null);
        }
        return new ScreenPeers(field, groupOf, sampled, days, queries);
    }

    /// Each group's sample: its members ordered by a hash of their ids (then the ids), the first `size` of them.
    ///
    /// @param groupOf Each person's group.
    /// @param size    The most members a group.
    /// @return Each group's sample, by group.
    static Map<String, List<String>> sample(final Map<String, String> groupOf, final int size) {
        final Map<String, List<String>> members = new TreeMap<>();
        groupOf.forEach((who, group) -> members.computeIfAbsent(group, k -> new ArrayList<>()).add(who));
        final Map<String, List<String>> sampled = new TreeMap<>();
        members.forEach((group, all) -> sampled.put(group, all.stream()
                .sorted(Comparator.comparingInt(ScreenPeers::hash).thenComparing(Comparator.naturalOrder()))
                .limit(size)
                .toList()));
        return sampled;
    }

    // A stable hash of an id, the same in every run.
    private static int hash(final String who) {
        int hash = 0x811c9dc5;
        for (int i = 0; i < who.length(); i++) {
            hash ^= who.charAt(i);
            hash *= 0x01000193;
        }
        return hash;
    }

    /// @param who A person.
    /// @return Their peers' events a day (their group's sample, themselves left out), or null where their group
    /// isn't known.
    PeerData of(final String who) {
        final String group = groupOf.get(who);
        if (group == null) {
            return null;
        }
        final SortedMap<LocalDate, Map<String, Double>> byDay = new TreeMap<>();
        for (final String peer : sampled.getOrDefault(group, List.of())) {
            if (peer.equals(who)) {
                continue;
            }
            days.getOrDefault(peer, new TreeMap<>()).forEach((date, events) -> byDay.computeIfAbsent(date,
                    k -> new LinkedHashMap<>()).put(peer, events));
        }
        return byDay.isEmpty()
                ? null
                : new PeerData(field + " '" + group + "'", byDay);
    }

    /// @return How many people's group was read.
    int people() {
        return groupOf.size();
    }

    /// @return How many groups.
    int groups() {
        return sampled.size();
    }

    /// @return The queries run.
    int queries() {
        return queries;
    }

    private static LocalDate date(final String value) {
        if (NullSafe.isBlankString(value)) {
            return null;
        }
        try {
            return LocalDate.parse(value.strip());
        } catch (final DateTimeParseException e) {
            return null;
        }
    }
}
