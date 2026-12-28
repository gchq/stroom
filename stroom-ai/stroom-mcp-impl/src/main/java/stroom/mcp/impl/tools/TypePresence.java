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

package stroom.mcp.impl.tools;

import stroom.ai.api.ElasticEsql;
import stroom.ai.impl.tools.ToolCallContext;
import stroom.ai.impl.tools.ToolText;
import stroom.ai.impl.tools.indexing.FieldPlan;
import stroom.ai.impl.tools.indexing.PlannedField;
import stroom.ai.impl.tools.indexing.PlannedValues;
import stroom.ai.impl.tools.query.IndexSearches;
import stroom.ai.impl.tools.query.IndexSearches.Found;
import stroom.ai.impl.workspace.ToolTimeoutException;
import stroom.docref.DocRef;
import stroom.query.api.Column;
import stroom.query.api.ExpressionOperator;
import stroom.query.api.ExpressionOperator.Op;
import stroom.query.api.ExpressionTerm.Condition;
import stroom.query.api.Format;
import stroom.util.logging.LambdaLogger;
import stroom.util.logging.LambdaLoggerFactory;
import stroom.util.logging.LogUtil;
import stroom.util.shared.NullSafe;

import java.time.Duration;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.LongSupplier;

/// The planned fields filled in, by event type, as the index holds them: verify_index's presence check, comparing
/// each field's documents with a value, type by type, with the events read that hold one as the Events hold it
/// (through the plan kept with the indexing XSLT, so text and date fields are counted too), and its table of every
/// document of the streams verified, by event type. Counted by Elasticsearch with ES|QL where it can be used, else by
/// one grouped Stroom search.
final class TypePresence {

    private static final LambdaLogger LOGGER = LambdaLoggerFactory.getLogger(TypePresence.class);

    /// The presence check's name.
    static final String CHECK = "each planned field present in the events read as the Events hold it, by event type";
    /// The result's key for the table.
    static final String KEY = "by_type";
    /// The most event types the table shows by their documents; every type not among the events read is shown too.
    static final int TOP_TYPES = 8;
    /// The most event types counted.
    static final int MOST_TYPES = ElasticEsql.MAX_ROWS;
    /// The most mismatches a check lists.
    static final int MOST_LISTED = 10;
    /// An event type that is empty, as the table names it.
    static final String NO_TYPE = "(none)";
    /// The one group when there is no type field.
    static final String ALL = "all";
    /// The plan field's source that holds each event's type.
    static final String TYPE_SOURCE = "EventDetail/TypeId";
    private static final Duration ESQL_TIME_LIMIT = Duration.ofSeconds(60);
    private static final String DOCUMENTS = "docs";
    private static final String TYPE = "type";
    private static final List<String> IDS = List.of("StreamId", "EventId");
    private static final String STREAM = "stream";
    // A search that ran this close to its whole wait was stopped by the wait, not by the call's time.
    private static final Duration WAIT_SLACK = Duration.ofSeconds(1);

    private final IndexSearches searches;
    private final ElasticEsql esql;
    private final LongSupplier nanoClock;

    /// @param searches Stroom's searches of the index.
    /// @param esql     ES|QL on an Elastic Index's index, or null where Stroom has no Elasticsearch module.
    TypePresence(final IndexSearches searches, final ElasticEsql esql) {
        this(searches, esql, System::nanoTime);
    }

    /// As the other, with the clock timing a search given, for tests.
    ///
    /// @param searches  Stroom's searches of the index.
    /// @param esql      ES|QL on an Elastic Index's index, or null.
    /// @param nanoClock The time now, in nanoseconds.
    TypePresence(final IndexSearches searches, final ElasticEsql esql, final LongSupplier nanoClock) {
        this.searches = searches;
        this.esql = esql;
        this.nanoClock = nanoClock;
    }

    /// @param plan The plan kept with the indexing XSLT.
    /// @return The field holding each event's type (read from `EventDetail/TypeId`), or null for none.
    static String typeField(final FieldPlan plan) {
        return plan.leafFields().stream()
                .filter(field -> !field.isConstant())
                .filter(field -> TYPE_SOURCE.equals(NullSafe.string(field.source()).strip()))
                .map(PlannedField::name)
                .findFirst()
                .orElse(null);
    }

    /// The planned fields to count: every field of the plan but its constants (in every document) and StreamId and
    /// EventId.
    ///
    /// @param plan     The plan kept with the indexing XSLT.
    /// @param listed   The fields the index lists, or null (or empty) when they aren't known.
    /// @param unstored The fields a search can't read back (a Lucene field that isn't stored).
    /// @return Those the index lists, those it doesn't (no document gave them a value, on Elasticsearch), and those
    ///         a search can't read.
    static Fields fields(final FieldPlan plan, final Collection<String> listed, final Collection<String> unstored) {
        final List<String> queried = new ArrayList<>();
        final List<String> unlisted = new ArrayList<>();
        final List<String> unreadable = new ArrayList<>();
        for (final PlannedField field : plan.leafFields()) {
            if (field.isConstant() || IDS.contains(field.name())) {
                continue;
            }
            if (NullSafe.collection(unstored).contains(field.name())) {
                unreadable.add(field.name());
            } else if (!NullSafe.isEmptyCollection(listed) && !listed.contains(field.name())) {
                unlisted.add(field.name());
            } else {
                queried.add(field.name());
            }
        }
        return new Fields(queried, unlisted, unreadable);
    }

    /// The presence check: each event type's documents, and each field's documents with a value, in the events read
    /// (`Sample#scope`), against the events read that hold a value for it.
    ///
    /// @param context   The call.
    /// @param dashboard The dashboard searched through.
    /// @param elastic   The Elastic Index doc, or null for a Lucene index.
    /// @param events    The events read.
    /// @param typeField The field holding each event's type, or null to count all together.
    /// @param fields    The fields to count.
    /// @param dropped   The fields Elasticsearch dropped from some documents (a mismatch on one is noted, not
    ///                  failed).
    /// @return The check: `check`, `pass`, `counted`, `types`, `fields`, `mismatches`, `noted`,
    ///         `not_counted`, `unproven`; empty when no events were read, or their types can't be read.
    Map<String, Object> check(final ToolCallContext context,
                              final IndexChecks.Dashboard dashboard,
                              final DocRef elastic,
                              final EventsExpectations.Sample events,
                              final String typeField,
                              final Fields fields,
                              final Set<String> dropped) {
        if (events == null || !events.any()) {
            return null;
        }
        final Expected expected = expected(events, typeField, fields.queried(), elastic != null);
        if (expected == null) {
            return null;
        }
        final Grouped found = count(context, dashboard, elastic, events.scope(), typeField, expected.counted(), null,
                "Counting each event type's fields in the events read");
        final Map<String, Object> check = new LinkedHashMap<>();
        check.put("check", CHECK);
        check.put("counted", found.by());
        check.put("types", expected.rows().size());
        check.put("fields", expected.counted().size());
        if (found.unproven() != null) {
            check.put("pass", false);
            check.put("unproven", found.unproven());
            return check;
        }
        final List<String> mismatches = new ArrayList<>();
        final List<String> noted = new ArrayList<>();
        final Set<String> types = new LinkedHashSet<>(expected.rows().keySet());
        types.addAll(found.rows().keySet());
        for (final String type : types) {
            final Row want = expected.rows().getOrDefault(type, Row.EMPTY);
            final Row held = found.rows().getOrDefault(type, Row.EMPTY);
            final String named = typeField == null
                    ? "every event"
                    : typeField + " " + type;
            if (want.documents() != held.documents()) {
                mismatches.add(named + ": " + ToolText.thousands(held.documents()) + " documents, the Events give "
                               + ToolText.thousands(want.documents()));
            }
            for (final String field : expected.counted()) {
                final long wanted = want.present(field);
                final long got = held.present(field);
                if (wanted != got) {
                    (NullSafe.collection(dropped).contains(field)
                            ? noted
                            : mismatches).add(named + ", " + field + ": " + ToolText.thousands(got) + " documents "
                                              + "hold it, " + ToolText.thousands(wanted) + " events read do");
                }
            }
        }
        check.put("pass", mismatches.isEmpty());
        if (!mismatches.isEmpty()) {
            check.put("mismatches", listed(mismatches));
            check.put("why", "The index doesn't hold the planned fields as the Events give them: check the indexing "
                             + "XSLT writes each from the path the plan reads.");
        }
        if (!noted.isEmpty()) {
            check.put("noted", listed(noted));
            check.put("noted_why", "Fields Elasticsearch dropped from some documents (dropped_fields): not failed.");
        }
        if (!expected.notCounted().isEmpty()) {
            check.put("not_counted", expected.notCounted());
        }
        return check;
    }

    /// The table of every document of the streams verified: each event type's documents, and how many hold each
    /// planned field. The type list is fetched first, then the table for the commonest types and every type not
    /// among the events read (a rare type is never dropped).
    ///
    /// @param context    The call.
    /// @param dashboard  The dashboard searched through.
    /// @param elastic    The Elastic Index doc, or null for a Lucene index.
    /// @param streamIds  The streams verified.
    /// @param typeField  The field holding each event's type, or null to count all together.
    /// @param fields     The fields to count.
    /// @param eventTypes The event types among the events read, or null when none were read.
    /// @return The table and its flags: `type_field`, `counted`, `table`, `filled_in_every_type`,
    ///         `types_not_shown`, `flags`, `unproven`, `next`.
    Map<String, Object> table(final ToolCallContext context,
                              final IndexChecks.Dashboard dashboard,
                              final DocRef elastic,
                              final List<Long> streamIds,
                              final String typeField,
                              final Fields fields,
                              final Set<String> eventTypes) {
        return table(context, dashboard, elastic, streamIds, typeField, fields, eventTypes, null);
    }

    /// As the other, from the documents already counted by stream and event type ([#byStream]) where they were
    /// counted: no search of its own.
    ///
    /// @param context    The call.
    /// @param dashboard  The dashboard searched through.
    /// @param elastic    The Elastic Index doc, or null for a Lucene index.
    /// @param streamIds  The streams verified.
    /// @param typeField  The field holding each event's type, or null to count all together.
    /// @param fields     The fields to count.
    /// @param eventTypes The event types among the events read, or null when none were read.
    /// @param counted    The documents counted by stream and event type, or null to count them here.
    /// @return As the other gives, and `too_long` where Stroom couldn't count them within a search's wait.
    Map<String, Object> table(final ToolCallContext context,
                              final IndexChecks.Dashboard dashboard,
                              final DocRef elastic,
                              final List<Long> streamIds,
                              final String typeField,
                              final Fields fields,
                              final Set<String> eventTypes,
                              final StreamCounts counted) {
        final ExpressionOperator streams = IndexChecks.byStream(streamIds);
        final String doing = "Counting each event type's fields in streams " + ToolText.repr(streamIds);
        final Map<String, Object> out = new LinkedHashMap<>();
        if (typeField != null) {
            out.put("type_field", typeField);
        }
        if (counted != null) {
            return fromStreamCounts(out, counted, streamIds, typeField, fields, eventTypes);
        }
        final List<String> shown;
        final Grouped presence;
        final Row totals;
        final int notShown;
        if (typeField == null) {
            presence = count(context, dashboard, elastic, streams, null, fields.queried(), null, doing);
            shown = List.of(ALL);
            totals = presence.rows().getOrDefault(ALL, Row.EMPTY);
            notShown = 0;
        } else {
            final Grouped types = count(context, dashboard, elastic, streams, typeField, List.of(), null, doing);
            if (types.unproven() != null) {
                out.put("counted", types.by() + ", every document of streams " + ToolText.repr(streamIds));
                out.put("unproven", types.unproven());
                return out;
            }
            shown = shown(types.rows(), eventTypes);
            notShown = types.rows().size() - shown.size();
            presence = count(context, dashboard, elastic, streams, typeField, fields.queried(), notShown > 0
                    ? shown
                    : null, doing);
            totals = notShown > 0
                    ? count(context, dashboard, elastic, streams, null, fields.queried(), null, doing).rows()
                            .getOrDefault(ALL, Row.EMPTY)
                    : Row.sum(presence.rows().values());
        }
        out.put("counted", presence.by() + ", every document of streams " + ToolText.repr(streamIds));
        if (presence.unproven() != null) {
            out.put("unproven", presence.unproven());
            return out;
        }
        return tabled(out, fields, shown, presence.rows(), totals, notShown, eventTypes, typeField);
    }

    // The table from the documents counted by stream and event type: every type's row, those shown picked from them.
    private static Map<String, Object> fromStreamCounts(final Map<String, Object> out,
                                                        final StreamCounts counted,
                                                        final List<Long> streamIds,
                                                        final String typeField,
                                                        final Fields fields,
                                                        final Set<String> eventTypes) {
        out.put("counted", "by Stroom, every document of streams " + ToolText.repr(streamIds));
        if (counted.tooLong() != null) {
            out.put("too_long", counted.tooLong());
            return out;
        }
        if (counted.unproven() != null) {
            out.put("unproven", counted.unproven());
            return out;
        }
        final List<String> shown = typeField == null
                ? List.of(ALL)
                : shown(counted.types(), eventTypes);
        final Map<String, Row> rows = new LinkedHashMap<>();
        shown.forEach(type -> rows.put(type, counted.types().getOrDefault(type, Row.EMPTY)));
        final int notShown = typeField == null
                ? 0
                : counted.types().size() - shown.size();
        return tabled(out, fields, shown, rows, Row.sum(counted.types().values()), notShown, eventTypes, typeField);
    }

    // The table, the fields filled in every type, the types not shown and the flags, put in the table's result.
    private static Map<String, Object> tabled(final Map<String, Object> out,
                                              final Fields fields,
                                              final List<String> shown,
                                              final Map<String, Row> presence,
                                              final Row totals,
                                              final int notShown,
                                              final Set<String> eventTypes,
                                              final String typeField) {
        final List<String> filled = new ArrayList<>();
        final List<String> rows = new ArrayList<>();
        for (final String field : fields.queried()) {
            final boolean everyType = totals.documents() > 0 && totals.present(field) == totals.documents()
                                      && shown.stream().allMatch(type -> filledIn(presence, type, field));
            if (everyType) {
                filled.add(field);
            } else {
                rows.add(field);
            }
        }
        out.put("table", markdown(shown, presence, rows));
        if (!filled.isEmpty()) {
            out.put("filled_in_every_type", filled);
        }
        if (notShown > 0) {
            out.put("types_not_shown", notShown);
        }
        final List<String> flags = flags(fields, totals, shown, presence, eventTypes, typeField);
        if (!flags.isEmpty()) {
            out.put("flags", flags);
        }
        out.put("next", "Show the user this table under a heading naming it (the planned fields filled in, by event "
                        + "type: all, how many, or - for none)" + (flags.isEmpty()
                ? "."
                : ", with the flags: where one needs the user, ask one question covering them."));
        return out;
    }

    private static boolean filledIn(final Map<String, Row> rows, final String type, final String field) {
        final Row row = rows.getOrDefault(type, Row.EMPTY);
        return row.present(field) == row.documents();
    }

    // The commonest types by their documents, and every type not among the events read.
    static List<String> shown(final Map<String, Row> types, final Set<String> eventTypes) {
        final List<String> byDocuments = types.entrySet().stream()
                .sorted(Comparator.comparing((Map.Entry<String, Row> entry) -> entry.getValue().documents())
                        .reversed()
                        .thenComparing(Map.Entry::getKey))
                .map(Map.Entry::getKey)
                .toList();
        final List<String> shown = new ArrayList<>(byDocuments.subList(0, Math.min(TOP_TYPES, byDocuments.size())));
        if (eventTypes != null) {
            byDocuments.stream()
                    .filter(type -> !eventTypes.contains(type) && !shown.contains(type))
                    .forEach(shown::add);
        }
        return shown;
    }

    // Only a field empty in every document, and a type not among the events read.
    private static List<String> flags(final Fields fields,
                                      final Row totals,
                                      final List<String> shown,
                                      final Map<String, Row> rows,
                                      final Set<String> eventTypes,
                                      final String typeField) {
        final List<String> flags = new ArrayList<>();
        final List<String> empty = new ArrayList<>(fields.queried().stream()
                .filter(field -> totals.documents() > 0 && totals.present(field) == 0)
                .toList());
        empty.addAll(fields.unlisted());
        if (!empty.isEmpty()) {
            flags.add("Empty in every document: " + String.join(", ", empty) + (fields.unlisted().isEmpty()
                    ? ""
                    : " (" + String.join(", ", fields.unlisted()) + " not listed by the index: no document gave a "
                      + "value)"));
        }
        if (typeField != null && eventTypes != null) {
            final List<String> unread = shown.stream()
                    .filter(type -> !eventTypes.contains(type))
                    .map(type -> type + " (" + ToolText.thousands(rows.getOrDefault(type, Row.EMPTY).documents())
                                 + ")")
                    .toList();
            if (!unread.isEmpty()) {
                flags.add("Event types not among the events read, so their fields weren't checked against the "
                          + "Events: " + String.join(", ", unread));
            }
        }
        return flags;
    }

    // Rows are fields, columns event types: all, a count, or - for none.
    static String markdown(final List<String> shown, final Map<String, Row> rows, final List<String> fields) {
        final StringBuilder table = new StringBuilder("| field");
        shown.forEach(type -> table.append(" | ").append(cell(type)));
        table.append(" |\n|---");
        shown.forEach(type -> table.append("|---"));
        table.append("|\n| (documents)");
        shown.forEach(type -> table.append(" | ").append(ToolText.thousands(rows.getOrDefault(type, Row.EMPTY)
                .documents())));
        table.append(" |");
        for (final String field : fields) {
            table.append("\n| ").append(cell(field));
            for (final String type : shown) {
                final Row row = rows.getOrDefault(type, Row.EMPTY);
                final long n = row.present(field);
                table.append(" | ").append(n == 0
                        ? "-"
                        : n == row.documents()
                                ? ALL
                                : ToolText.thousands(n));
            }
            table.append(" |");
        }
        return table.toString();
    }

    private static String cell(final String text) {
        return text.replace("|", "\\|");
    }

    private static List<String> listed(final List<String> all) {
        if (all.size() <= MOST_LISTED) {
            return all;
        }
        final List<String> out = new ArrayList<>(all.subList(0, MOST_LISTED));
        out.add("and " + ToolText.thousands(all.size() - MOST_LISTED) + " more");
        return out;
    }

    /// Each type's events read, and those holding each field, as the index holds them: Stroom's Lucene indexing
    /// trims each value and leaves out one left empty, so a value of spaces only is held by none; Elasticsearch's
    /// leaves out only an empty value, so a value of spaces is held (and found by `IS NOT NULL`).
    ///
    /// @param events        The events read.
    /// @param typeField     The field holding each event's type, or null to count all together.
    /// @param fields        The fields to count.
    /// @param keepsSpaces   True for Elasticsearch, where a value of spaces only is held.
    /// @return The rows, or null when the types can't be read from the Events.
    static Expected expected(final EventsExpectations.Sample events,
                             final String typeField,
                             final List<String> fields,
                             final boolean keepsSpaces) {
        final List<String> counted = new ArrayList<>();
        final List<String> notCounted = new ArrayList<>();
        for (final String field : fields) {
            if (events.parts().stream().allMatch(part -> part.values().present(field).known())) {
                counted.add(field);
            } else {
                notCounted.add(field);
            }
        }
        final Map<String, Row> rows = new LinkedHashMap<>();
        for (final EventsExpectations.Part part : events.parts()) {
            final PlannedValues values = part.values();
            final List<List<String>> types;
            if (typeField == null) {
                types = null;
            } else {
                final PlannedValues.Written written = values.written(typeField);
                if (!written.known()) {
                    return null;
                }
                types = written.perEvent();
            }
            final Map<String, List<List<String>>> present = new LinkedHashMap<>();
            counted.forEach(field -> present.put(field, values.present(field).perEvent()));
            for (int i = 0; i < values.indexed(); i++) {
                final String type = types == null
                        ? ALL
                        : typeOf(i < types.size()
                                ? types.get(i)
                                : List.of());
                final int at = i;
                final List<String> holding = counted.stream()
                        .filter(field -> {
                            final List<List<String>> perEvent = present.get(field);
                            return at < perEvent.size() && perEvent.get(at).stream().anyMatch(value -> keepsSpaces
                                    ? !value.isEmpty()
                                    : !value.isBlank());
                        })
                        .toList();
                rows.merge(type, Row.of(1, holding), Row::plus);
            }
        }
        return new Expected(rows, counted, notCounted);
    }

    private static String typeOf(final List<String> values) {
        final List<String> held = values.stream().filter(value -> !value.isBlank()).toList();
        return held.isEmpty()
                ? NO_TYPE
                : String.join(", ", held);
    }

    // Each group's documents and those holding each field: by ES|QL on an Elastic Index where it can be used, else
    // by one grouped Stroom search.
    /// Every document of the streams counted by Stroom in one search grouped by stream and event type: the by-type
    /// table's counts ([#table] takes them), and each stream's documents, which the documents check takes rather than
    /// counting each long stream in a search of its own. Each search reads every document (about 3 s for each 100,000
    /// on Lucene), so one search does the work of a dozen.
    ///
    /// @param context   The call.
    /// @param dashboard The dashboard searched through.
    /// @param streamIds The streams verified.
    /// @param typeField The field holding each event's type, or null to count all together.
    /// @param fields    The fields to count.
    /// @param expected  The documents the streams should hold, said where they can't be counted in time, or null.
    /// @return The counts; or, as Stroom hadn't finished, why (`too_long` where it ran its whole wait, so a call
    ///         made again won't finish it either); null where the groups are too many for one search's rows (then
    ///         counted as before).
    StreamCounts byStream(final ToolCallContext context,
                          final IndexChecks.Dashboard dashboard,
                          final List<Long> streamIds,
                          final String typeField,
                          final List<String> fields,
                          final Long expected) {
        final List<Column> columns = new ArrayList<>(stroomColumns(typeField, fields));
        columns.add(Column.builder().id("mcp-stream").name(STREAM).expression("${StreamId}").group(0)
                .visible(true).build());
        final long started = nanoClock.getAsLong();
        final Found found = searches.search(context, dashboard.unsorted().probe(IndexChecks.byStream(streamIds))
                .withColumns(columns, MOST_TYPES), MOST_TYPES, "Counting the documents of streams "
                                                              + ToolText.repr(streamIds) + " by event type");
        final Duration took = Duration.ofNanos(nanoClock.getAsLong() - started);
        if (!found.complete()) {
            if (took.compareTo(IndexSearches.SEARCH_WAIT.minus(WAIT_SLACK)) >= 0) {
                return new StreamCounts(Map.of(), Map.of(), null, "Stroom couldn't count every document of streams "
                        + ToolText.repr(streamIds) + (expected == null
                        ? ""
                        : " (" + ToolText.thousands(expected) + " expected)")
                        + " by event type within a search's " + IndexSearches.SEARCH_WAIT.toSeconds()
                        + " s, so the table is left out: calling again "
                        + "won't finish it either. The checks don't depend on it.");
            }
            return new StreamCounts(Map.of(), Map.of(), "Stroom hadn't finished counting in time: call again", null);
        }
        final List<Object> errors = IndexChecks.failing(found.errors());
        if (!errors.isEmpty()) {
            return new StreamCounts(Map.of(), Map.of(), "Stroom's errors: " + String.join("; ", errors.stream()
                    .map(String::valueOf)
                    .toList()), null);
        }
        if (found.rows().size() >= MOST_TYPES) {
            return null;
        }
        final Map<String, Row> types = new LinkedHashMap<>();
        final Map<Long, Long> documents = new LinkedHashMap<>();
        for (final Map<String, String> row : found.rows()) {
            final Long stream = streamId(row.get(STREAM));
            if (stream == null) {
                // A count of the documents of no stream known: the streams' counts can't be taken from it.
                return null;
            }
            final String type = typeField == null
                    ? ALL
                    : typeOf(NullSafe.isBlankString(row.get(TYPE))
                            ? List.of()
                            : List.of(row.get(TYPE)));
            final Map<String, Long> present = new LinkedHashMap<>();
            for (int i = 0; i < fields.size(); i++) {
                present.put(fields.get(i), number(row.get("c" + i)));
            }
            final long docs = number(row.get(DOCUMENTS));
            types.merge(type, new Row(docs, present), Row::plus);
            documents.merge(stream, docs, Long::sum);
        }
        return new StreamCounts(types, documents, null, null);
    }

    private static Long streamId(final String value) {
        if (NullSafe.isBlankString(value)) {
            return null;
        }
        try {
            return Long.parseLong(value.strip().replace(",", ""));
        } catch (final NumberFormatException e) {
            return null;
        }
    }

    private Grouped count(final ToolCallContext context,
                          final IndexChecks.Dashboard dashboard,
                          final DocRef elastic,
                          final ExpressionOperator filter,
                          final String typeField,
                          final List<String> fields,
                          final List<String> onlyTypes,
                          final String doing) {
        if (esql != null && elastic != null) {
            try {
                return esql(elastic, filter, typeField, fields, onlyTypes);
            } catch (final ToolTimeoutException e) {
                throw e;
            } catch (final RuntimeException e) {
                // ES|QL can't be used here (an older cluster, a text type field): counted by Stroom instead.
                LOGGER.debug(() -> LogUtil.message("ES|QL presence count on {} not run: {}", elastic,
                        e.getMessage()), e);
            }
        }
        return stroom(context, dashboard, filter, typeField, fields, onlyTypes, doing);
    }

    private Grouped esql(final DocRef elastic,
                         final ExpressionOperator filter,
                         final String typeField,
                         final List<String> fields,
                         final List<String> onlyTypes) {
        final String pipeline = esqlPipeline(typeField, fields, onlyTypes);
        final ElasticEsql.Result result = esql.query(ElasticEsql.Request.builder()
                .index(elastic)
                .pipeline(pipeline)
                .filter(filter)
                .limit(MOST_TYPES)
                .timeLimit(ESQL_TIME_LIMIT)
                .build());
        final List<String> names = result.columns().stream().map(ElasticEsql.Column::name).toList();
        final Map<String, Row> rows = new LinkedHashMap<>();
        for (final List<Object> row : result.rows()) {
            final String type = typeField == null
                    ? ALL
                    : typeOf(values(row.get(names.indexOf(TYPE))));
            final Map<String, Long> present = new LinkedHashMap<>();
            for (int i = 0; i < fields.size(); i++) {
                present.put(fields.get(i), number(row.get(names.indexOf("c" + i))));
            }
            rows.put(type, new Row(number(row.get(names.indexOf(DOCUMENTS))), present));
        }
        return new Grouped(rows, "by Elasticsearch (ES|QL)", result.truncated()
                ? "more than " + ToolText.thousands(MOST_TYPES) + " event types"
                : null);
    }

    /// @param typeField The field to group by, or null for one row of totals.
    /// @param fields    The fields to count the documents holding.
    /// @param onlyTypes The types to count, or null for every type.
    /// @return The ES|QL commands after `FROM`: `docs`, `c0`, `c1`... by `type`.
    static String esqlPipeline(final String typeField, final List<String> fields, final List<String> onlyTypes) {
        final StringBuilder pipeline = new StringBuilder();
        if (typeField != null) {
            pipeline.append("| EVAL ").append(TYPE).append(" = ").append(quoted(typeField)).append(' ');
            if (onlyTypes != null) {
                final List<String> named = onlyTypes.stream().filter(type -> !NO_TYPE.equals(type)).toList();
                final List<String> each = new ArrayList<>();
                if (!named.isEmpty()) {
                    each.add(TYPE + " IN (" + String.join(", ", named.stream().map(TypePresence::string).toList())
                             + ")");
                }
                if (onlyTypes.contains(NO_TYPE)) {
                    each.add(TYPE + " IS NULL");
                }
                pipeline.append("| WHERE ").append(String.join(" OR ", each)).append(' ');
            }
        }
        pipeline.append("| STATS ").append(DOCUMENTS).append(" = COUNT(*)");
        for (int i = 0; i < fields.size(); i++) {
            pipeline.append(", c").append(i).append(" = COUNT(*) WHERE ").append(quoted(fields.get(i)))
                    .append(" IS NOT NULL");
        }
        if (typeField != null) {
            pipeline.append(" BY ").append(TYPE);
        }
        return pipeline.toString();
    }

    private static String quoted(final String field) {
        return "`" + field.replace("`", "``") + "`";
    }

    private static String string(final String value) {
        return "\"" + value.replace("\\", "\\\\").replace("\"", "\\\"") + "\"";
    }

    private Grouped stroom(final ToolCallContext context,
                           final IndexChecks.Dashboard dashboard,
                           final ExpressionOperator filter,
                           final String typeField,
                           final List<String> fields,
                           final List<String> onlyTypes,
                           final String doing) {
        final List<Column> columns = stroomColumns(typeField, fields);
        final ExpressionOperator expression = onlyTypes == null || typeField == null
                                              || onlyTypes.stream().anyMatch(TypePresence::unsafeTerm)
                ? filter
                : ExpressionOperator.builder()
                        .addOperator(filter)
                        .addOperator(anyOf(typeField, onlyTypes))
                        .build();
        final Found found = searches.search(context, dashboard.unsorted().probe(expression)
                .withColumns(columns, MOST_TYPES), MOST_TYPES, doing);
        if (!found.complete()) {
            return new Grouped(Map.of(), "by Stroom", "Stroom hadn't finished counting in time: call again");
        }
        // Stroom cutting a long string in its results is how a value is shown, not an error of the count.
        final List<Object> errors = IndexChecks.failing(found.errors());
        if (!errors.isEmpty()) {
            return new Grouped(Map.of(), "by Stroom", "Stroom's errors: " + String.join("; ", errors.stream()
                    .map(String::valueOf)
                    .toList()));
        }
        final Map<String, Row> rows = new LinkedHashMap<>();
        for (final Map<String, String> row : found.rows()) {
            final String type = typeField == null
                    ? ALL
                    : typeOf(NullSafe.isBlankString(row.get(TYPE))
                            ? List.of()
                            : List.of(row.get(TYPE)));
            if (onlyTypes != null && !onlyTypes.contains(type)) {
                continue;
            }
            final Map<String, Long> present = new LinkedHashMap<>();
            for (int i = 0; i < fields.size(); i++) {
                present.put(fields.get(i), number(row.get("c" + i)));
            }
            rows.merge(type, new Row(number(row.get(DOCUMENTS)), present), Row::plus);
        }
        return new Grouped(rows, "by Stroom", null);
    }

    /// @param typeField The field to group by, or null for one row of totals.
    /// @param fields    The fields to count the documents holding.
    /// @return A grouped Stroom table: `type` grouped, `docs` counted, and `c0`, `c1`... each the documents
    ///         holding a field.
    static List<Column> stroomColumns(final String typeField, final List<String> fields) {
        final List<Column> columns = new ArrayList<>();
        columns.add(Column.builder().id("mcp-type").name(TYPE).expression(typeField == null
                        ? "\"" + ALL + "\""
                        : "${" + typeField + "}")
                .group(0).visible(true).build());
        columns.add(Column.builder().id("mcp-docs").name(DOCUMENTS).expression("count()").format(Format.NUMBER)
                .visible(true).build());
        for (int i = 0; i < fields.size(); i++) {
            columns.add(Column.builder().id("mcp-c" + i).name("c" + i)
                    .expression("sum(if(isNull(${" + fields.get(i) + "}), 0, 1))").format(Format.NUMBER)
                    .visible(true).build());
        }
        return columns;
    }

    private static ExpressionOperator anyOf(final String field, final List<String> types) {
        final ExpressionOperator.Builder or = ExpressionOperator.builder().op(Op.OR);
        types.forEach(type -> or.addTerm(IndexChecks.term(field, Condition.EQUALS, type)));
        return or.build();
    }

    // A type a term can't search as it is: none, or one holding a wildcard or a list's separator.
    private static boolean unsafeTerm(final String type) {
        return NO_TYPE.equals(type) || type.contains("*") || type.contains("?") || type.contains(",");
    }

    private static List<String> values(final Object value) {
        if (value == null) {
            return List.of();
        }
        if (value instanceof final List<?> list) {
            return list.stream().map(String::valueOf).toList();
        }
        return List.of(String.valueOf(value));
    }

    private static long number(final Object value) {
        if (value instanceof final Number number) {
            return number.longValue();
        }
        if (value == null || String.valueOf(value).isBlank()) {
            return 0L;
        }
        try {
            return (long) Double.parseDouble(String.valueOf(value).replace(",", ""));
        } catch (final NumberFormatException e) {
            return 0L;
        }
    }


    // --------------------------------------------------------------------------------


    /// The planned fields counted.
    ///
    /// @param queried    Those the index lists.
    /// @param unlisted   Those it doesn't: no document gave them a value (Elasticsearch maps a field with its first).
    /// @param unreadable Those a search can't read back (a Lucene field that isn't stored).
    record Fields(List<String> queried, List<String> unlisted, List<String> unreadable) {

    }


    // --------------------------------------------------------------------------------


    /// One group's documents, and how many hold each field.
    ///
    /// @param documents The documents.
    /// @param present   By field, the documents holding it.
    record Row(long documents, Map<String, Long> present) {

        static final Row EMPTY = new Row(0, Map.of());

        static Row of(final long documents, final List<String> holding) {
            final Map<String, Long> present = new LinkedHashMap<>();
            holding.forEach(field -> present.put(field, 1L));
            return new Row(documents, present);
        }

        static Row sum(final Collection<Row> rows) {
            return rows.stream().reduce(EMPTY, Row::plus);
        }

        long present(final String field) {
            return present.getOrDefault(field, 0L);
        }

        Row plus(final Row other) {
            final Map<String, Long> both = new LinkedHashMap<>(present);
            other.present.forEach((field, n) -> both.merge(field, n, Long::sum));
            return new Row(documents + other.documents, both);
        }
    }


    // --------------------------------------------------------------------------------


    /// Each group's row, as counted.
    ///
    /// @param rows     By event type (or [#ALL]).
    /// @param by       What counted them, as the result says it.
    /// @param unproven Why they aren't all counted, or null when they are.
    record Grouped(Map<String, Row> rows, String by, String unproven) {

    }


    // --------------------------------------------------------------------------------


    /// The documents of the streams counted by stream and event type ([#byStream]).
    ///
    /// @param types     By event type (or [#ALL]), every type's row.
    /// @param documents By stream, its documents (a stream with none left out); empty when not counted.
    /// @param unproven  Why they aren't counted (a call made again may), or null.
    /// @param tooLong   Why they can't be counted: Stroom ran a search's whole wait (a call made again won't
    ///                  either), or null.
    record StreamCounts(Map<String, Row> types, Map<Long, Long> documents, String unproven, String tooLong) {

        /// @return True when Stroom counted them all.
        boolean counted() {
            return unproven == null && tooLong == null;
        }
    }


    // --------------------------------------------------------------------------------


    /// The events read, by type.
    ///
    /// @param rows       By event type (or [#ALL]).
    /// @param counted    The fields the Events can count.
    /// @param notCounted Those they can't (computed, or written by Stroom).
    record Expected(Map<String, Row> rows, List<String> counted, List<String> notCounted) {

    }
}
