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

import stroom.ai.api.ElasticEsql;
import stroom.ai.impl.tools.timeline.TimelinePeriods.Period;
import stroom.docref.DocRef;
import stroom.query.api.ExpressionOperator;
import stroom.query.api.TimeRange;
import stroom.task.api.TaskTerminatedException;
import stroom.util.logging.LambdaLogger;
import stroom.util.logging.LambdaLoggerFactory;
import stroom.util.logging.LogUtil;
import stroom.util.shared.NullSafe;
import stroom.util.shared.PermissionException;

import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.BooleanSupplier;
import java.util.function.IntFunction;
import java.util.stream.Collectors;

/// Which of a source's fields would key a kind's periods that were paired by kind alone (decided by the user
/// 2026-12-06: eval case 113 on Haiku, its on-site periods unkeyed, its badge index flat, and nothing said so).
///
/// A kind is looked at where its periods all have an empty key, or all share one key value (e.g. a kind of its own
/// keyed by its constant host). Per source, its start and end events' keyword fields are read with one capped ES|QL
/// query of the user's events of that kind's codes over the period; the rows are paired as the periods were (each
/// end with the open start before it), and a field is a candidate where:
///
/// - it has a value on both ends of every pair seen at both ends;
/// - it is equal within at least [#SAME_SHARE] of those pairs (as pair inference's clear share);
/// - it has more than one value across the periods.
///
/// The candidates come from the values alone: no names, no product knowledge. Nothing is said where ES|QL can't be
/// used, or the source can't be read so.
final class PeriodKeyHints {

    /// The most rows read of a source.
    static final int MAX_ROWS = 1_000;
    /// The share of pairs a field must be equal within.
    static final double SAME_SHARE = PairInference.CLEAR_SHARE;
    /// The most fields suggested, as a key's parts at most.
    static final int MAX_FIELDS = 3;

    private static final LambdaLogger LOGGER = LambdaLoggerFactory.getLogger(PeriodKeyHints.class);

    private PeriodKeyHints() {
        // Static only.
    }

    /// The kinds whose periods were paired by kind alone, each with the fields that would key them.
    ///
    /// @param periods  The timeline's periods.
    /// @param ends     The periods' start and end events of a source with an event-type field, by event id.
    /// @param indexes  The index of a source (by its place) as it can be read so, or null where it can't.
    /// @param esql     ES|QL, on each source's index; null where it isn't there (nothing is said then).
    /// @param range    The period read.
    /// @param deadline When the timeline must be done by.
    /// @param stopped  True once the caller wants the timeline stopped; null for never.
    /// @return The hints, by kind then source; empty for none.
    static List<Hint> find(final List<Period> periods,
                           final Map<String, End> ends,
                           final IntFunction<SourceIndex> indexes,
                           final ElasticEsql esql,
                           final TimeRange range,
                           final Instant deadline,
                           final BooleanSupplier stopped) {
        if (esql == null || NullSafe.isEmptyCollection(periods) || NullSafe.isEmptyMap(ends)) {
            return List.of();
        }
        final Map<String, List<Period>> byKind = new LinkedHashMap<>();
        periods.forEach(period -> byKind.computeIfAbsent(period.kind(), k -> new ArrayList<>()).add(period));
        final List<Hint> hints = new ArrayList<>();
        byKind.forEach((kind, ofKind) -> {
            final Set<String> keyTexts = ofKind.stream().map(Period::keyText).collect(Collectors.toSet());
            if (kind == null || keyTexts.size() != 1) {
                return;
            }
            final String keyValue = NullSafe.isBlankString(keyTexts.iterator().next())
                    ? null
                    : keyTexts.iterator().next();
            sourceEnds(ofKind, ends).forEach((source, codes) -> {
                final SourceIndex index = indexes.apply(source);
                if (index == null) {
                    return;
                }
                final List<String> fields = candidates(read(esql, index, codes, range, deadline, stopped),
                        index.fields());
                if (!fields.isEmpty()) {
                    hints.add(new Hint(index.name(), kind, keyValue, fields));
                }
            });
        });
        return hints;
    }

    /// The fields that would key the periods of the rows, paired as the periods were: an end with the open start
    /// before it; a start with another start after it unpaired.
    ///
    /// @param rows   A kind's start and end events of one source, in time order.
    /// @param fields The fields read, in the order they are said.
    /// @return The candidates, at most [#MAX_FIELDS], in the order given; empty for none.
    static List<String> candidates(final List<Row> rows, final List<String> fields) {
        final List<Row[]> pairs = new ArrayList<>();
        Row open = null;
        for (final Row row : NullSafe.list(rows)) {
            if (row.start()) {
                open = row;
            } else if (open != null) {
                pairs.add(new Row[]{open, row});
                open = null;
            }
        }
        final List<String> out = new ArrayList<>();
        if (pairs.size() < 2) {
            return out;
        }
        for (final String field : NullSafe.list(fields)) {
            if (pairs.stream().anyMatch(pair -> pair[0].value(field) == null || pair[1].value(field) == null)) {
                continue;
            }
            final List<Row[]> same = pairs.stream()
                    .filter(pair -> pair[0].value(field).equals(pair[1].value(field)))
                    .toList();
            if (same.size() < SAME_SHARE * pairs.size()) {
                continue;
            }
            if (same.stream().map(pair -> pair[0].value(field)).distinct().count() < 2) {
                continue;
            }
            out.add(field);
            if (out.size() == MAX_FIELDS) {
                break;
            }
        }
        return out;
    }

    /// The query of a kind's events of a source: its codes' events, in time order, their type and the fields read.
    ///
    /// @param index The source's index.
    /// @param codes The kind's codes.
    /// @param read  The fields read.
    /// @return The ES|QL commands after `FROM`.
    static String pipeline(final SourceIndex index, final Set<String> codes, final List<String> read) {
        return "| WHERE TO_STRING(" + name(index.typeField()) + ") IN (" + codes.stream()
                .map(PeriodKeyHints::string).collect(Collectors.joining(", ")) + ")"
               + " | SORT " + name(index.timeField()) + " ASC"
               + " | KEEP " + name(index.typeField()) + ", " + read.stream().map(PeriodKeyHints::name)
                       .collect(Collectors.joining(", "));
    }

    // Each source's codes of the kind's starts and ends, with the fields its key already names; a source whose code
    // is both a start and an end left out.
    private static Map<Integer, Codes> sourceEnds(final List<Period> ofKind, final Map<String, End> ends) {
        final Map<Integer, Codes> out = new LinkedHashMap<>();
        for (final Period period : ofKind) {
            for (final String id : period.eventIds()) {
                final End end = ends.get(id);
                if (end == null || NullSafe.isBlankString(end.code())) {
                    continue;
                }
                final Codes codes = out.computeIfAbsent(end.source(), k -> new Codes());
                (end.start()
                        ? codes.starts
                        : codes.ends).add(end.code());
                codes.keyFields.addAll(NullSafe.set(end.keyFields()));
            }
        }
        out.values().removeIf(codes -> codes.starts.isEmpty() || codes.ends.isEmpty()
                                       || codes.starts.stream().anyMatch(codes.ends::contains));
        return out;
    }

    // The source's events of the codes, as rows; none where it can't be read.
    private static List<Row> read(final ElasticEsql esql,
                                  final SourceIndex index,
                                  final Codes codes,
                                  final TimeRange range,
                                  final Instant deadline,
                                  final BooleanSupplier stopped) {
        final List<String> read = NullSafe.list(index.fields()).stream()
                .filter(field -> !NullSafe.set(index.leftOut()).contains(field) && !codes.keyFields.contains(field)
                                 && !field.equals(index.typeField()) && !field.equals(index.timeField()))
                .toList();
        if (read.isEmpty()) {
            return List.of();
        }
        final Set<String> all = new LinkedHashSet<>(codes.starts);
        all.addAll(codes.ends);
        try {
            final ElasticEsql.Result result = esql.query(ElasticEsql.Request.builder()
                    .index(index.doc())
                    .pipeline(pipeline(index, all, read))
                    .filter(index.filter())
                    .timeRange(range)
                    .limit(MAX_ROWS)
                    .countTotal(false)
                    .timeLimit(deadline == null
                            ? null
                            : TimelineOverview.atLeastASecond(deadline))
                    .stopped(stopped)
                    .build());
            return rows(result, index.typeField(), codes.starts, all, read);
        } catch (final ElasticEsql.Refusal refusal) {
            if (refusal.reason() == ElasticEsql.Reason.STOPPED) {
                throw new TaskTerminatedException();
            }
            LOGGER.debug(() -> LogUtil.message("Period keys of {} not read: {}", index.name(),
                    refusal.getMessage()));
            return List.of();
        } catch (final PermissionException e) {
            return List.of();
        }
    }

    // The rows of the result: each of a code given, a start or an end, with the fields' single values.
    private static List<Row> rows(final ElasticEsql.Result result,
                                  final String typeField,
                                  final Set<String> starts,
                                  final Set<String> codes,
                                  final List<String> read) {
        final List<Row> out = new ArrayList<>();
        if (result == null) {
            return out;
        }
        final List<String> columns = result.columns().stream().map(ElasticEsql.Column::name).toList();
        final int typeAt = columns.indexOf(typeField);
        if (typeAt < 0) {
            return out;
        }
        for (final List<Object> row : result.rows()) {
            final String code = single(row, typeAt);
            if (code == null || !codes.contains(code)) {
                continue;
            }
            final Map<String, String> values = new LinkedHashMap<>();
            for (final String field : read) {
                NullSafe.consume(single(row, columns.indexOf(field)), value -> values.put(field, value));
            }
            out.add(new Row(starts.contains(code), values));
        }
        return out;
    }

    // A cell's value as text, null where it has none, several, or is blank.
    private static String single(final List<Object> row, final int at) {
        if (at < 0 || at >= row.size() || row.get(at) == null || row.get(at) instanceof List<?>) {
            return null;
        }
        final String value = String.valueOf(row.get(at)).strip();
        return value.isEmpty()
                ? null
                : value;
    }

    // A field's name in backquotes, as ES|QL quotes a name.
    private static String name(final String field) {
        return "`" + field.replace("`", "``") + "`";
    }

    // A value as an ES|QL string.
    private static String string(final String value) {
        return "\"" + value.replace("\\", "\\\\").replace("\"", "\\\"").replace("\n", "\\n").replace("\r", "\\r")
                       .replace("\t", "\\t") + "\"";
    }


    // --------------------------------------------------------------------------------


    /// A period's start or end event, of a source with an event-type field.
    ///
    /// @param source    The source, by its place.
    /// @param start     True for a start, false for an end.
    /// @param code      Its value of the source's event-type field.
    /// @param keyFields The index fields its period's key names (its host's field for `host`).
    record End(int source, boolean start, String code, Set<String> keyFields) {

        /// Copies the set.
        End {
            keyFields = Set.copyOf(NullSafe.set(keyFields));
        }
    }


    // --------------------------------------------------------------------------------


    /// A source's index as its periods' fields are read from it.
    ///
    /// @param name      The source's name.
    /// @param doc       Its Elastic Index.
    /// @param timeField Its time field.
    /// @param typeField Its event-type field.
    /// @param fields    Its keyword fields.
    /// @param leftOut   The fields never a candidate (its user's, StreamId, EventId).
    /// @param filter    The filter on its user.
    record SourceIndex(String name,
                       DocRef doc,
                       String timeField,
                       String typeField,
                       List<String> fields,
                       Set<String> leftOut,
                       ExpressionOperator filter) {

        /// Copies the collections.
        SourceIndex {
            fields = List.copyOf(NullSafe.list(fields));
            leftOut = Set.copyOf(NullSafe.set(leftOut));
        }
    }


    // --------------------------------------------------------------------------------


    /// A start or end event read.
    ///
    /// @param start  True for a start, false for an end.
    /// @param values Its fields' values, by field.
    record Row(boolean start, Map<String, String> values) {

        /// Copies the map.
        Row {
            values = Map.copyOf(NullSafe.map(values));
        }

        /// @param field A field.
        /// @return Its value, or null for none.
        String value(final String field) {
            return values.get(field);
        }
    }


    // --------------------------------------------------------------------------------


    /// A kind whose periods were paired by kind alone, and the fields that would key them.
    ///
    /// @param source   The source's name.
    /// @param kind     The kind.
    /// @param keyValue The one key value all its periods share, or null for none.
    /// @param fields   The fields, at most [#MAX_FIELDS].
    record Hint(String source, String kind, String keyValue, List<String> fields) {

        /// Copies the list.
        Hint {
            fields = List.copyOf(fields);
        }

        /// @param named True to name its source (a timeline of several).
        /// @return It in one sentence, e.g. `on_site periods are paired by kind alone (no key value found); Site, Zone
        /// hold one value through each of their periods and differ between them, so "period_start on_site by Site,
        /// Zone" would key them.`
        String text(final boolean named) {
            final String fieldsText = String.join(", ", fields);
            final boolean one = fields.size() == 1;
            return (named
                    ? "In " + source + ", "
                    : "") + kind + " periods " + (keyValue == null
                    ? "are paired by kind alone (no key value found)"
                    : "all have one key value (" + keyValue + "), so are paired as if by kind alone")
                   + "; " + fieldsText + (one
                    ? " holds"
                    : " hold") + " one value through each of their periods and " + (one
                    ? "differs"
                    : "differ") + " between them, so \"period_start " + kind + " by " + fieldsText
                   + "\" would key them.";
        }
    }


    // --------------------------------------------------------------------------------


    // A source's codes of a kind's starts and ends, and the fields its key already names.
    private static final class Codes {

        private final Set<String> starts = new LinkedHashSet<>();
        private final Set<String> ends = new LinkedHashSet<>();
        private final Set<String> keyFields = new LinkedHashSet<>();
    }
}
