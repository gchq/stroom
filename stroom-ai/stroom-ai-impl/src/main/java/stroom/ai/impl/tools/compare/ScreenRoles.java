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

import stroom.ai.impl.tools.catalogue.TimelinePeriod;
import stroom.ai.impl.tools.catalogue.TimelineRole;
import stroom.ai.impl.tools.catalogue.TimelineRoles;
import stroom.ai.impl.tools.compare.AggregateQuery.Bucket;
import stroom.ai.impl.tools.compare.AggregateQuery.Kind;
import stroom.ai.impl.tools.compare.AggregateQuery.Metric;
import stroom.ai.impl.tools.compare.AggregateQuery.Source;
import stroom.ai.impl.tools.instructions.InstructionRules.TypeRoleRule;
import stroom.ai.impl.workspace.ToolDeadline;
import stroom.util.shared.NullSafe;

import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.SortedMap;
import java.util.TreeMap;

/// A population screen's timeline features (decided with the user 2026-11-27): from each person's events a day by
/// event type (their count and first and last times), each type given its timeline role as a timeline gives it,
/// daily features scored as any other volume feature:
///
/// - **Periods by kind and hour.** For each period kind (`remote_session`, `on_site`, ...): the periods started that
///   day (`period:<kind>`), the hours from the day's first start to its last end (`period:<kind> hours`), and the
///   time of day of its first start (`period:<kind> start`, minutes since midnight, a time as the day's first
///   activity is).
/// - **Consistency proxies.** The minutes of activity before the day's first period start or after its last period
///   end, on a day with a period (`consistency:active outside periods`); the minutes a remote session's span and an
///   on-site span overlap (`consistency:remote during on site`). Proxies: a day's first and last times, not each
///   event against each period, which is a timeline's (`table`'s `join.during`).
///
/// A type's role is, in order: the call's `type_roles` (a type and its role text, e.g. `badge_in: period_start
/// on_site`); an AGENTS doc's `## Event types` line; else, where the index holds the event-logging element and
/// Action, the schema's table ([TimelineRoles#bySchema]). The catalogue's roles, kept with each stream's
/// translation, aren't read: an aggregate carries no stream. A type no rule settles isn't counted, and is said.
final class ScreenRoles {

    /// The prefix of a period kind's features.
    static final String PERIOD = "period:";
    /// The suffix of a period kind's hours a day.
    static final String HOURS = " hours";
    /// The suffix of a period kind's first start a day (a time of day).
    static final String START = " start";
    /// The prefix of the consistency proxies.
    static final String CONSISTENCY = "consistency:";
    /// Activity before the first period start or after the last period end, minutes a day.
    static final String OUTSIDE_PERIODS = CONSISTENCY + "active outside periods";
    /// A remote session's span overlapping an on-site span, minutes a day.
    static final String REMOTE_ON_SITE = CONSISTENCY + "remote during on site";
    /// The aggregate's name.
    static final String ROLES = "roles";
    private static final String FIRST = ActivityProfiles.FIRST;
    private static final String LAST = ActivityProfiles.LAST;

    private ScreenRoles() {
        // Static only.
    }

    /// @param feature A feature's name.
    /// @return True if it is one of these features.
    static boolean isRoleFeature(final String feature) {
        return feature != null && (feature.startsWith(PERIOD) || feature.startsWith(CONSISTENCY));
    }

    /// @param feature A feature's name.
    /// @return True if it is a time of day (a period's first start).
    static boolean isTime(final String feature) {
        return feature != null && feature.startsWith(PERIOD) && feature.endsWith(START);
    }

    /// @param feature One of these features.
    /// @return How the result names it.
    static String label(final String feature) {
        if (feature.equals(OUTSIDE_PERIODS)) {
            return "Minutes active outside the day's periods";
        } else if (feature.equals(REMOTE_ON_SITE)) {
            return "Minutes of a remote session during an on-site period";
        }
        final String rest = feature.substring(PERIOD.length());
        if (rest.endsWith(HOURS)) {
            return "Hours in " + words(rest.substring(0, rest.length() - HOURS.length())) + " periods";
        } else if (rest.endsWith(START)) {
            return "First " + words(rest.substring(0, rest.length() - START.length())) + " start of the day";
        }
        return words(rest).substring(0, 1).toUpperCase(Locale.ROOT) + words(rest).substring(1) + " periods started";
    }

    private static String words(final String kind) {
        return kind.replace('_', ' ');
    }

    /// The aggregate of each person's events a day by event type: their count and first and last times.
    ///
    /// @param source The index.
    /// @param person The person field.
    /// @param fields The fields the types are read from.
    /// @param where  Each field's values an event must hold; empty for all.
    /// @param from   The period's start.
    /// @param to     The period's end.
    /// @return The aggregate, grouped by the person, then the type's fields.
    static AggregateQuery query(final Source source,
                                final String person,
                                final TypeFields fields,
                                final Map<String, List<String>> where,
                                final Instant from,
                                final Instant to) {
        final List<String> groups = new ArrayList<>();
        groups.add(person);
        groups.addAll(fields.groups());
        return new AggregateQuery(source, where, from, to, Bucket.DAY, groups, List.of(
                new Metric(Kind.COUNT, null, ActivityProfiles.EVENTS),
                new Metric(Kind.MIN_TIME, null, FIRST),
                new Metric(Kind.MAX_TIME, null, LAST)), ActivityProfiles.MAX_ROWS);
    }

    /// Each person's daily timeline features, from their rows of the [#query] aggregate (the person taken out: the
    /// day, then the type's fields as `g0`...).
    ///
    /// @param rows      Their rows.
    /// @param fields    The fields the types are read from.
    /// @param roles     Each type's role.
    /// @param zone      The zone the days are in.
    /// @param unsettled Gathers the types no rule settles.
    /// @return Each feature's value a day; empty where no type has a role.
    static Map<String, SortedMap<LocalDate, Double>> features(final List<Map<String, String>> rows,
                                                             final TypeFields fields,
                                                             final Roles roles,
                                                             final ZoneId zone,
                                                             final java.util.Set<String> unsettled) {
        final Map<LocalDate, DayRoles> days = new TreeMap<>();
        for (final Map<String, String> row : NullSafe.list(rows)) {
            ToolDeadline.checkStop();
            final LocalDate date = date(row.get(AggregateQuery.BUCKET_COLUMN));
            final Instant first = ActivityProfiles.instant(row.get(FIRST));
            final Instant last = ActivityProfiles.instant(row.get(LAST));
            if (date == null || first == null || last == null) {
                continue;
            }
            final List<String> values = new ArrayList<>();
            for (int i = 0; i < fields.groups().size(); i++) {
                values.add(NullSafe.trim(row.get(AggregateQuery.groupColumn(i))));
            }
            final Optional<Typed> typed = roles.of(values);
            if (typed.isEmpty()) {
                unsettled.add(String.join(" ", values.stream().filter(value -> !value.isEmpty()).toList()));
                continue;
            }
            days.computeIfAbsent(date, k -> new DayRoles()).add(typed.get(), ActivityProfiles.number(
                    row.get(ActivityProfiles.EVENTS)), first, last);
        }
        final Map<String, SortedMap<LocalDate, Double>> features = new TreeMap<>();
        days.forEach((date, day) -> day.features(date, zone).forEach((feature, value) ->
                features.computeIfAbsent(feature, k -> new TreeMap<>()).put(date, value)));
        return features;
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


    // --------------------------------------------------------------------------------


    /// The fields a source's event types are read from: its event type field, else its element and Action fields.
    ///
    /// @param typeField    The event type field, or null.
    /// @param elementField The event-logging element field, or null.
    /// @param actionField  The Action field, or null.
    record TypeFields(String typeField, String elementField, String actionField) {

        /// @return True if the types can be read: a type field, or an element field.
        boolean usable() {
            return typeField != null || elementField != null;
        }

        /// @return The fields grouped by, in order.
        List<String> groups() {
            if (typeField != null) {
                return List.of(typeField);
            }
            final List<String> groups = new ArrayList<>();
            NullSafe.consume(elementField, groups::add);
            NullSafe.consume(actionField, groups::add);
            return groups;
        }

        /// @return How the result names them.
        String describe() {
            return typeField != null
                    ? "the event type field " + typeField
                    : "the element field " + elementField + (actionField == null
                            ? ""
                            : " and the Action field " + actionField);
        }
    }


    // --------------------------------------------------------------------------------


    /// A type's role, a period's with its kind.
    ///
    /// @param role The role.
    /// @param kind The period's kind, for a period role; else null.
    record Typed(TimelineRole role, String kind) {

    }


    // --------------------------------------------------------------------------------


    /// Each type's role, decided once a type.
    static final class Roles {

        private final TypeFields fields;
        private final Map<String, TimelinePeriod.RoleText> call;
        private final Map<String, TypeRoleRule> agents;
        private final Map<String, Optional<Typed>> decided = new LinkedHashMap<>();
        private final Map<String, Integer> origins = new TreeMap<>();

        /// @param fields The fields the types are read from.
        /// @param call   The call's roles, by type (lower case).
        /// @param agents The AGENTS docs' roles, by type as written.
        Roles(final TypeFields fields,
              final Map<String, TimelinePeriod.RoleText> call,
              final Map<String, TypeRoleRule> agents) {
            this.fields = fields;
            this.call = new LinkedHashMap<>(NullSafe.map(call));
            this.agents = new LinkedHashMap<>(NullSafe.map(agents));
        }

        /// @param values A type's values of the fields, in order.
        /// @return Its role, if a rule settles it (an ignored type has none).
        Optional<Typed> of(final List<String> values) {
            final String key = String.join("\u0000", values);
            return decided.computeIfAbsent(key, k -> decide(values));
        }

        /// @return How many types each origin settled, by origin.
        Map<String, Integer> origins() {
            return new TreeMap<>(origins);
        }

        private Optional<Typed> decide(final List<String> values) {
            if (fields.typeField() != null) {
                final String type = values.isEmpty()
                        ? ""
                        : values.getFirst();
                final TimelinePeriod.RoleText given = call.get(type.toLowerCase(Locale.ROOT));
                if (given != null) {
                    return counted("the call's type_roles", typed(given.role(), given.period()));
                }
                for (final Map.Entry<String, TypeRoleRule> rule : agents.entrySet()) {
                    if (rule.getKey().equalsIgnoreCase(type)) {
                        return counted("an AGENTS doc", typed(rule.getValue().role(), rule.getValue().period()));
                    }
                }
                return Optional.empty();
            }
            final String element = values.isEmpty()
                    ? null
                    : values.getFirst();
            final String action = values.size() > 1
                    ? values.get(1)
                    : null;
            final Optional<TimelineRole> role = TimelineRoles.bySchema(element, action);
            if (role.isEmpty()) {
                return Optional.empty();
            }
            return counted("the schema's table", typed(role.get(), TimelineRoles.periodBySchema(element, action)));
        }

        private Optional<Typed> counted(final String origin, final Optional<Typed> typed) {
            typed.ifPresent(found -> origins.merge(origin, 1, Integer::sum));
            return typed;
        }

        private static Optional<Typed> typed(final TimelineRole role, final TimelinePeriod period) {
            if (role == null || role == TimelineRole.IGNORE) {
                return Optional.empty();
            }
            if (role.isPeriod()) {
                return period == null || period.kind() == null
                        ? Optional.empty()
                        : Optional.of(new Typed(role, period.kind()));
            }
            return Optional.of(new Typed(role, null));
        }
    }


    // --------------------------------------------------------------------------------


    // One day's events by role: the activity's first and last times, and each period kind's starts and ends.
    private static final class DayRoles {

        private Instant activeFirst;
        private Instant activeLast;
        private final Map<String, Kinded> kinds = new TreeMap<>();

        void add(final Typed typed, final double events, final Instant first, final Instant last) {
            if (typed.role().isPeriod()) {
                kinds.computeIfAbsent(typed.kind(), k -> new Kinded()).add(typed.role(), events, first, last);
            } else if (typed.role().impliesActivity() || typed.role() == TimelineRole.ACTIVE) {
                activeFirst = earlier(activeFirst, first);
                activeLast = later(activeLast, last);
            }
        }

        Map<String, Double> features(final LocalDate date, final ZoneId zone) {
            final Map<String, Double> features = new LinkedHashMap<>();
            Instant spanFrom = null;
            Instant spanTo = null;
            final Map<String, Instant[]> spans = new LinkedHashMap<>();
            for (final Map.Entry<String, Kinded> kind : kinds.entrySet()) {
                final Kinded k = kind.getValue();
                final String name = PERIOD + kind.getKey();
                features.put(name, k.starts);
                if (k.startFirst != null) {
                    features.put(name + START, (double) minutes(k.startFirst, date, zone));
                    if (k.endLast != null && k.endLast.isAfter(k.startFirst)) {
                        features.put(name + HOURS, (k.endLast.toEpochMilli() - k.startFirst.toEpochMilli())
                                                   / 3_600_000.0);
                    }
                }
                final Instant[] span = k.span();
                if (span != null) {
                    spans.put(kind.getKey(), span);
                    spanFrom = earlier(spanFrom, span[0]);
                    spanTo = later(spanTo, span[1]);
                }
            }
            if (spanFrom != null && activeFirst != null) {
                final long before = Math.max(0, spanFrom.toEpochMilli() - activeFirst.toEpochMilli());
                final long after = Math.max(0, activeLast.toEpochMilli() - spanTo.toEpochMilli());
                features.put(OUTSIDE_PERIODS, (before + after) / 60_000.0);
            }
            final Instant[] remote = spans.get(TimelinePeriod.REMOTE_SESSION);
            final Instant[] onSite = spans.get(TimelinePeriod.ON_SITE);
            if (remote != null && onSite != null) {
                final long overlap = Math.min(remote[1].toEpochMilli(), onSite[1].toEpochMilli())
                                     - Math.max(remote[0].toEpochMilli(), onSite[0].toEpochMilli());
                features.put(REMOTE_ON_SITE, Math.max(0, overlap) / 60_000.0);
            }
            return features;
        }

        private static long minutes(final Instant time, final LocalDate date, final ZoneId zone) {
            final ZonedDateTime local = time.atZone(zone);
            return local.toLocalDate().equals(date)
                    ? local.getHour() * 60L + local.getMinute()
                    : 0;
        }
    }


    // --------------------------------------------------------------------------------


    // One period kind's starts and ends in a day.
    private static final class Kinded {

        private double starts;
        private Instant startFirst;
        private Instant startLast;
        private Instant endFirst;
        private Instant endLast;

        void add(final TimelineRole role, final double events, final Instant first, final Instant last) {
            if (role == TimelineRole.PERIOD_START) {
                starts += events;
                startFirst = earlier(startFirst, first);
                startLast = later(startLast, last);
            } else {
                endFirst = earlier(endFirst, first);
                endLast = later(endLast, last);
            }
        }

        // The day's span of the kind: its first start (else first end) to its last end (or last start, if later).
        Instant[] span() {
            final Instant from = startFirst != null
                    ? startFirst
                    : endFirst;
            final Instant to = later(endLast, startLast);
            return from == null || to == null || to.isBefore(from)
                    ? null
                    : new Instant[]{from, to};
        }
    }

    private static Instant earlier(final Instant a, final Instant b) {
        return a == null || (b != null && b.isBefore(a))
                ? b
                : a;
    }

    private static Instant later(final Instant a, final Instant b) {
        return a == null || (b != null && b.isAfter(a))
                ? b
                : a;
    }
}
