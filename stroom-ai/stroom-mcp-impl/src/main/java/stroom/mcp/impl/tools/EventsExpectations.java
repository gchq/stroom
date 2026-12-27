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

import stroom.ai.impl.tools.ToolText;
import stroom.ai.impl.tools.fielddoc.FieldDocs;
import stroom.ai.impl.tools.indexing.FieldPlan;
import stroom.ai.impl.tools.indexing.PlannedField;
import stroom.ai.impl.tools.indexing.PlannedValues;
import stroom.ai.impl.tools.indexing.UnreadValues;
import stroom.ai.impl.tools.streams.StreamReader;
import stroom.ai.impl.tools.streams.StreamSummaries;
import stroom.ai.impl.tools.validation.XsltExpressions;
import stroom.query.api.ExpressionOperator;
import stroom.query.api.ExpressionOperator.Op;
import stroom.query.api.ExpressionTerm.Condition;
import stroom.util.logging.LambdaLogger;
import stroom.util.logging.LambdaLoggerFactory;
import stroom.util.logging.LogUtil;
import stroom.util.shared.NullSafe;

import jakarta.inject.Inject;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.TreeMap;
import java.util.regex.Pattern;

/// What verify_index's searches must find, counted from the Events streams verified rather than taken from the agent or
/// the index (the agent's asserted counts can be wrong, and taking "every expected count from the index itself" makes
/// every check pass whatever the index holds). Each field is read from the Events by the source path the plan kept with
/// the indexing XSLT gives it ([PlannedValues]), so a check passes only when the index holds what the Events do.
///
/// A stream is read from its start, at most [#PER_STREAM] events and [#MOST] in all, and the searches are of the same
/// events: a whole stream by its StreamId, a longer one by its first events' EventIds.
class EventsExpectations {

    private static final LambdaLogger LOGGER = LambdaLoggerFactory.getLogger(EventsExpectations.class);

    /// The most events read of a stream.
    static final int PER_STREAM = 1_000;
    /// The most events read in all.
    static final int MOST = 2_000;
    /// The most event types drop_when's report lists, besides those it leaves out some of.
    static final int DROP_TYPES = 10;
    /// A share of events (%) above which the time field's being empty fails verification.
    static final double MOSTLY_EMPTY = 50.0;
    // Characters of the records read of one stream.
    private static final int BUDGET = 20_000_000;
    // The conditions counted on any field, and those counted only on a number.
    private static final Set<String> ANY_FIELD = Set.of("EQUALS", "NOT_EQUALS", "IN");
    private static final Set<String> RANGES = Set.of("GREATER_THAN", "GREATER_THAN_OR_EQUAL_TO", "LESS_THAN",
            "LESS_THAN_OR_EQUAL_TO", "BETWEEN");
    private static final Set<String> NUMBERS = Set.of("long", "double", "id");
    // The most values, and the characters of each, shown of those the Events hold.
    private static final int VALUES_HELD = 5;
    private static final int HELD_LENGTH = 40;

    private final StreamReader streamReader;

    /// @param streamReader Reads the Events streams' records.
    @Inject
    EventsExpectations(final StreamReader streamReader) {
        this.streamReader = streamReader;
    }

    /// Reads the streams' first events, as the plan's indexing XSLT reads them.
    ///
    /// @param plan      The plan kept with the indexing XSLT.
    /// @param streamIds The Events streams verified.
    /// @return What they hold.
    Sample read(final FieldPlan plan, final List<Long> streamIds) {
        final List<Part> parts = new ArrayList<>();
        final List<String> unread = new ArrayList<>();
        int remaining = MOST;
        for (final long streamId : streamIds) {
            final int want = Math.min(PER_STREAM, remaining);
            if (want <= 0) {
                unread.add(streamId + " (past the " + ToolText.thousands(MOST) + " events read)");
                continue;
            }
            final StreamReader.Records records;
            try {
                records = streamReader.readRecords(streamId, 0, want, null, BUDGET);
            } catch (final RuntimeException e) {
                LOGGER.debug(() -> LogUtil.message("Events of stream {} not read: {}", streamId, e.getMessage()));
                unread.add(streamId + " (" + StreamSummaries.reason(e) + ")");
                continue;
            }
            if (records == null) {
                unread.add(streamId + " (no records)");
                continue;
            }
            final Long total = NullSafe.get(records.first(), StreamReader.Fetched::totalItems);
            final int read = records.records().size();
            final Part part = new Part(streamId, read, total != null && read >= total,
                    PlannedValues.of(plan, records.records()));
            if (!part.whole() && part.values().eventsPerRecord().stream().anyMatch(n -> n != 1)) {
                // EventId numbers events, not records: a part of a stream holding several events a record can't be
                // searched by its EventIds.
                unread.add(streamId + " (records of several events, and longer than " + read + " read)");
                continue;
            }
            parts.add(part);
            remaining -= read;
        }
        return new Sample(plan, parts, unread);
    }

    /// @param condition     A search's condition, as a dashboard names it.
    /// @param value         Its value (BETWEEN: `from,to`; IN: values separated by commas; EQUALS takes `*` and
    ///                      `?` wildcards).
    /// @param values        A document's values of the field.
    /// @param type          The plan's logical type of the field.
    /// @param caseSensitive Whether the index compares text by case (Elasticsearch's keyword does; the Lucene
    ///                      fields the tools make don't).
    /// @return Whether a search finds the document, or null for a search not counted from the Events.
    static Boolean matches(final String condition,
                           final String value,
                           final List<String> values,
                           final String type,
                           final boolean caseSensitive) {
        final boolean number = NUMBERS.contains(type);
        final String given = NullSafe.string(value);
        if ("EQUALS".equals(condition) || "NOT_EQUALS".equals(condition)) {
            final boolean wild = given.contains("*") || given.contains("?");
            if (wild && (number || "ip".equals(type))) {
                return null;
            }
            final boolean found = values.stream().anyMatch(held -> wild
                    ? glob(given, caseSensitive).matcher(held).matches()
                    : same(held, given, number, caseSensitive));
            return "EQUALS".equals(condition) == found;
        }
        if ("IN".equals(condition)) {
            final List<String> any = List.of(given.split(",", -1)).stream().map(String::strip)
                    .filter(item -> !item.isEmpty()).toList();
            return values.stream().anyMatch(held -> any.stream().anyMatch(item -> same(held, item, number,
                    caseSensitive)));
        }
        if (RANGES.contains(condition) && number) {
            return values.stream().anyMatch(held -> inRange(condition, given, held));
        }
        return null;
    }

    private static boolean same(final String held, final String given, final boolean number,
                                final boolean caseSensitive) {
        if (number) {
            final BigDecimal a = decimal(held);
            final BigDecimal b = decimal(given);
            return a != null && b != null && a.compareTo(b) == 0;
        }
        return caseSensitive
                ? held.equals(given)
                : held.equalsIgnoreCase(given);
    }

    private static boolean inRange(final String condition, final String given, final String held) {
        final BigDecimal at = decimal(held);
        if (at == null) {
            return false;
        }
        if ("BETWEEN".equals(condition)) {
            final String[] ends = given.split(",", -1);
            final BigDecimal from = ends.length == 2
                    ? decimal(ends[0])
                    : null;
            final BigDecimal to = ends.length == 2
                    ? decimal(ends[1])
                    : null;
            return from != null && to != null && at.compareTo(from) >= 0 && at.compareTo(to) <= 0;
        }
        final BigDecimal bound = decimal(given);
        if (bound == null) {
            return false;
        }
        final int compared = at.compareTo(bound);
        return switch (condition) {
            case "GREATER_THAN" -> compared > 0;
            case "GREATER_THAN_OR_EQUAL_TO" -> compared >= 0;
            case "LESS_THAN" -> compared < 0;
            default -> compared <= 0;
        };
    }

    private static BigDecimal decimal(final String text) {
        try {
            return new BigDecimal(NullSafe.string(text).strip());
        } catch (final NumberFormatException e) {
            return null;
        }
    }

    // A wildcard value as a pattern: * any characters, ? one.
    private static Pattern glob(final String value, final boolean caseSensitive) {
        final StringBuilder regex = new StringBuilder();
        for (final char c : value.toCharArray()) {
            if (c == '*') {
                regex.append(".*");
            } else if (c == '?') {
                regex.append('.');
            } else {
                regex.append(Pattern.quote(String.valueOf(c)));
            }
        }
        return Pattern.compile(regex.toString(), Pattern.DOTALL | (caseSensitive
                ? 0
                : Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE));
    }


    // --------------------------------------------------------------------------------


    /// The events read of one stream.
    ///
    /// @param streamId The stream.
    /// @param read     How many of its records were read, from its first.
    /// @param whole    True if they are all of it.
    /// @param values   What the plan's XSLT indexes of them.
    record Part(long streamId, int read, boolean whole, PlannedValues values) {

    }

    /// The documents the index must hold for the streams verified, counted from the Events.
    ///
    /// @param total   The documents of the streams counted whole (the streams in `partial` left out), or null when
    ///                they can't be counted.
    /// @param said    Where the count came from, or why there is none, for the user.
    /// @param partial The streams counted over their first events only: a stream longer than the events read under
    ///                drop_when, whose events past those read can't be counted without reading them.
    record ExpectedDocuments(Long total, String said, List<ReadPart> partial) {

        /// @param total The documents, or null when they can't be counted.
        /// @param said  Where the count came from, or why there is none, for the user.
        ExpectedDocuments(final Long total, final String said) {
            this(total, said, List.of());
        }

        /// Copies the list, so the record can't be changed.
        ExpectedDocuments {
            partial = partial == null
                    ? List.of()
                    : List.copyOf(partial);
        }
    }

    /// A stream counted over its first events only: the documents with an EventId of at most `read` must be the
    /// events drop_when keeps of them.
    ///
    /// @param streamId The stream.
    /// @param read     The events read, from its first (each record one event, so EventId numbers them).
    /// @param kept     Those of them drop_when keeps.
    /// @param size     The stream's events, as Stroom's data viewer counts them, or null when not known.
    record ReadPart(long streamId, int read, long kept, Long size) {

    }

    /// The documents each index an index name with variables writes to must hold for the streams verified, counted
    /// from the Events.
    ///
    /// @param counts Each index's documents, by index name, or null when they can't be counted.
    /// @param said   Where the counts came from, or why there are none, for the user.
    record ExpectedPerIndex(Map<String, Long> counts, String said) {

    }

    /// A count of what a search must find, from the Events.
    ///
    /// @param count  The documents it must find, or null when it can't be counted from the Events.
    /// @param source The Events path the field is read from, or null.
    /// @param why    Why it can't be counted, or null.
    record Expectation(Long count, String source, String why) {

    }

    /// The Events read for verification, and what the index's searches of the same events must find.
    ///
    /// @param plan   The plan kept with the indexing XSLT.
    /// @param parts  The streams read.
    /// @param unread The streams not read, each with why.
    record Sample(FieldPlan plan, List<Part> parts, List<String> unread) {

        /// @return True if any events were read.
        boolean any() {
            return parts.stream().anyMatch(part -> part.values().indexed() > 0);
        }

        /// @return The events read that the index holds (drop_when's left out).
        int indexed() {
            return parts.stream().mapToInt(part -> part.values().indexed()).sum();
        }

        /// The documents the streams' events make in the index, counted from the Events rather than asserted: a
        /// stream read whole gives the events its plan's XSLT indexes (drop_when's left out); a longer one, without
        /// drop_when, its events as Stroom's data viewer counts them. A longer one with drop_when can't be counted
        /// whole without reading every event, so it is counted over the events read: its documents with an EventId of
        /// at most the events read must be those drop_when keeps of them ([ExpectedDocuments#partial()]).
        ///
        /// @param streamIds The Events streams verified.
        /// @param sizes     Each stream's events ([IndexChecks#streamEvents]), null for one not known.
        /// @return The count, or why it isn't known.
        ExpectedDocuments expectedDocuments(final List<Long> streamIds, final Map<Long, Long> sizes) {
            final Map<Long, Part> byStream = new LinkedHashMap<>();
            parts.forEach(part -> byStream.put(part.streamId(), part));
            final boolean drops = !plan.dropWhen().isEmpty();
            final List<String> each = new ArrayList<>();
            final List<String> unknown = new ArrayList<>();
            final List<ReadPart> partial = new ArrayList<>();
            long total = 0;
            for (final long streamId : streamIds) {
                final Part part = byStream.get(streamId);
                final Long size = sizes.get(streamId);
                if (part != null && part.values().unreadable() != null) {
                    unknown.add("stream " + streamId + " (the plan's " + part.values().unreadable() + ")");
                } else if (part != null && part.whole()) {
                    total += part.values().indexed();
                    each.add("stream " + streamId + " " + ToolText.thousands(part.values().indexed()));
                } else if (drops && part != null) {
                    // Each record one event (a longer part of several events a record isn't read): its documents of
                    // the events read are counted by their EventIds.
                    partial.add(new ReadPart(streamId, part.read(), part.values().indexed(), size));
                    each.add("stream " + streamId + " " + ToolText.thousands(part.values().indexed()) + " of its first "
                             + ToolText.thousands(part.read()) + " events (the rest unread, so not counted whole)");
                } else if (drops) {
                    unknown.add("stream " + streamId + " (not read, and drop_when can't be applied to events "
                                + "unread)");
                } else if (part == null && unreadWhy(streamId) != null) {
                    // Not read for a reason that leaves its records' events unknown (several events a record, or a
                    // read that failed), unlike one past the events read in all.
                    unknown.add(unreadWhy(streamId));
                } else if (size == null) {
                    unknown.add("stream " + streamId + " (its count of events isn't known)");
                } else {
                    total += size;
                    each.add("stream " + streamId + " " + ToolText.thousands(size));
                }
            }
            if (!unknown.isEmpty()) {
                return new ExpectedDocuments(null, "not counted from the Events: " + String.join("; ", unknown)
                                                   + ". The documents are counted, but the count doesn't count "
                                                   + "towards passing.");
            }
            return new ExpectedDocuments(total, "counted from the Events: " + String.join(", ", each) + " ("
                                                + ToolText.thousands(total) + (partial.isEmpty()
                    ? " in all"
                    : " in the streams counted whole")
                                                + (drops
                    ? ", the events drop_when leaves out not counted"
                    : "") + ")", partial);
        }

        /// The documents each index gets, for an index name with variables (each document's index completed from
        /// its values): each event's index evaluated as the indexing XSLT evaluates it ([PlannedValues#indexNames()]),
        /// counted over the indexed events of the streams verified. Only a stream read whole can be counted so: the
        /// variables of the events unread aren't known, so a longer stream leaves the counts unproven, never a
        /// failure.
        ///
        /// @param streamIds The Events streams verified.
        /// @return Each index's documents, or why they aren't known.
        ExpectedPerIndex expectedPerIndex(final List<Long> streamIds) {
            final Map<Long, Part> byStream = new LinkedHashMap<>();
            parts.forEach(part -> byStream.put(part.streamId(), part));
            final List<String> unknown = new ArrayList<>();
            final Map<String, Long> counts = new TreeMap<>();
            for (final long streamId : streamIds) {
                final Part part = byStream.get(streamId);
                if (part == null) {
                    unknown.add(Objects.requireNonNullElse(unreadWhy(streamId), "stream " + streamId
                                                                                 + " (not read)"));
                } else if (part.values().unreadable() != null) {
                    unknown.add("stream " + streamId + " (the plan's " + part.values().unreadable() + ")");
                } else if (!part.whole()) {
                    unknown.add("stream " + streamId + " (longer than the events read, and the index name's "
                                + "variables can't be evaluated over the rest unread)");
                } else {
                    try {
                        part.values().indexNames().forEach((name, events) -> counts.merge(name, (long) events,
                                Long::sum));
                    } catch (final XsltExpressions.Failure e) {
                        unknown.add("stream " + streamId + " (an index variable fails on its events: "
                                    + e.getMessage() + ")");
                    }
                }
            }
            if (!unknown.isEmpty()) {
                return new ExpectedPerIndex(null, "not counted from the Events: " + String.join("; ", unknown)
                                                  + ". Each index's documents are counted, but don't count towards "
                                                  + "passing.");
            }
            return new ExpectedPerIndex(counts, "counted from the Events, each event's index evaluated as the "
                                                + "indexing XSLT evaluates its index name's variables");
        }

        // Why a stream wasn't read, where it says its records' events aren't known; null when it was read, or wasn't
        // only for being past the events read in all.
        private String unreadWhy(final long streamId) {
            return unread.stream()
                    .filter(why -> why.startsWith(streamId + " (") && !why.contains("events read)"))
                    .findFirst()
                    .map(why -> "stream " + why)
                    .orElse(null);
        }

        /// @return The searches' scope: each whole stream by its StreamId, a longer one by its first EventIds.
        ExpressionOperator scope() {
            final ExpressionOperator.Builder or = ExpressionOperator.builder().op(Op.OR);
            for (final Part part : parts) {
                if (part.whole()) {
                    or.addTerm(IndexChecks.term("StreamId", Condition.EQUALS, String.valueOf(part.streamId())));
                } else {
                    or.addOperator(ExpressionOperator.builder()
                            .addTerm(IndexChecks.term("StreamId", Condition.EQUALS, String.valueOf(part.streamId())))
                            .addTerm(IndexChecks.term("EventId", Condition.LESS_THAN_OR_EQUAL_TO,
                                    String.valueOf(part.read())))
                            .build());
                }
            }
            return or.build();
        }

        /// @return The events counted, as the user reads it.
        String said() {
            final List<String> each = parts.stream()
                    .map(part -> part.whole()
                            ? "stream " + part.streamId()
                            : "stream " + part.streamId() + "'s events 1 to " + ToolText.thousands(part.read()))
                    .toList();
            final String streams = each.size() <= 1
                    ? String.join("", each)
                    : String.join(", ", each.subList(0, each.size() - 1)) + " and " + each.getLast();
            return streams + " (" + ToolText.thousands(indexed()) + " events read)";
        }

        /// @param field     The index's field.
        /// @param condition The search's condition.
        /// @param value     Its value.
        /// @return The documents the search must find in [#scope], from the Events.
        Expectation expect(final String field, final String condition, final String value) {
            if (!ANY_FIELD.contains(condition) && !RANGES.contains(condition)) {
                return new Expectation(null, null, condition + " isn't counted from the Events (only EQUALS, "
                                                   + "NOT_EQUALS, IN and number ranges)");
            }
            final PlannedField planned = plan.leafFields().stream()
                    .filter(leaf -> leaf.name().equals(field))
                    .findFirst()
                    .orElse(null);
            final String type = planned == null
                    ? null
                    : planned.type();
            long count = 0;
            String source = null;
            for (final Part part : parts) {
                final PlannedValues.Written written = part.values().written(field);
                if (!written.known()) {
                    return new Expectation(null, null, written.unknown());
                }
                source = written.source();
                for (final List<String> values : written.perEvent()) {
                    final Boolean found = matches(condition, value, values, type, plan.isElasticsearch());
                    if (found == null) {
                        return new Expectation(null, source, condition + " '" + value + "' on a " + type
                                                             + " field isn't counted from the Events");
                    }
                    if (found) {
                        count++;
                    }
                }
            }
            return new Expectation(count, source, null);
        }

        /// The events read whose time falls in a range, as a time range search of [#scope] must find them: each
        /// event's time read from the Events by the field's source, both ends of the range taken in.
        ///
        /// @param field The index's time field.
        /// @param from  The range's start.
        /// @param to    The range's end.
        /// @return The documents the search must find, or why they can't be counted from the Events.
        Expectation inTime(final String field, final String from, final String to) {
            final Instant start = IndexChecks.instantOf(from);
            final Instant end = IndexChecks.instantOf(to);
            if (start == null || end == null) {
                return new Expectation(null, null, "the range's ends aren't ISO 8601 times");
            }
            long count = 0;
            String source = null;
            for (final Part part : parts) {
                final PlannedValues.Written present = part.values().present(field);
                if (!present.known()) {
                    return new Expectation(null, null, present.unknown());
                }
                source = present.source();
                for (final List<String> values : present.perEvent()) {
                    final String held = values.stream().filter(value -> !value.isBlank()).findFirst().orElse(null);
                    if (held == null) {
                        continue;
                    }
                    final Instant at = IndexChecks.instantOf(held);
                    if (at == null) {
                        return new Expectation(null, source, "a time the Events hold ("
                                                             + FieldDocs.sampleValue(held, HELD_LENGTH)
                                                             + ") isn't an ISO 8601 time, so the index's may differ");
                    }
                    if (!at.isBefore(start) && !at.isAfter(end)) {
                        count++;
                    }
                }
            }
            return new Expectation(count, source, null);
        }

        /// The commonest values the Events read hold for a field, for a check of a value they don't hold (with only "in
        /// none of the Events read", exact checks of values from before a TypeId rewrite fail and the agent takes
        /// dozens of calls to find the values they do hold).
        ///
        /// @param field The index's field.
        /// @return E.g. `the Events hold: `a` (54), `b` (31)`, each value cut and on one line; that the source is
        /// empty in every event read; or null when the field's values can't be read from the Events.
        String held(final String field) {
            final Map<String, Long> counts = new LinkedHashMap<>();
            String source = null;
            for (final Part part : parts) {
                final PlannedValues.Written written = part.values().written(field);
                if (!written.known()) {
                    return null;
                }
                source = written.source();
                for (final List<String> values : written.perEvent()) {
                    // An event is counted once for each distinct value it holds.
                    values.stream()
                            .filter(value -> !NullSafe.isBlankString(value))
                            .distinct()
                            .forEach(value -> counts.merge(value, 1L, Long::sum));
                }
            }
            if (counts.isEmpty()) {
                return source == null
                        ? null
                        : source + " is empty in every Event read";
            }
            final List<Map.Entry<String, Long>> commonest = counts.entrySet().stream()
                    .sorted(Map.Entry.<String, Long>comparingByValue().reversed()
                            .thenComparing(Map.Entry.comparingByKey()))
                    .toList();
            final List<String> shown = commonest.subList(0, Math.min(VALUES_HELD, commonest.size())).stream()
                    .map(entry -> FieldDocs.sampleValue(entry.getKey(), HELD_LENGTH) + " ("
                                  + ToolText.thousands(entry.getValue()) + ")")
                    .toList();
            final int more = commonest.size() - shown.size();
            return "the Events hold: " + String.join(", ", shown) + (more > 0
                    ? " and " + ToolText.thousands(more) + " other value" + (more == 1
                    ? ""
                    : "s")
                    : "");
        }

        /// The values the Events read hold that the plan leaves out ([UnreadValues]): a field empty where another path
        /// that could feed it holds a value no field holds, and the paths no field reads, counted by events.
        ///
        /// @param profiles The field convention profiles, by name.
        /// @param removed  The sources the user took out of the plan: the paths they read are left out of it.
        /// @return What the plan leaves out of the events read.
        UnreadValues.Result unreadValues(final Map<String, Map<String, Object>> profiles, final Set<String> removed) {
            return UnreadValues.check(plan, parts.stream()
                    .map(Part::values)
                    .filter(values -> values.unreadable() == null)
                    .toList(), profiles, removed);
        }

        /// What `drop_when` leaves out of the events read, by their TypeId: the events read and those left out of
        /// each, the types it leaves out some of first, then by events read.
        ///
        /// @return `read`, `left_out`, `by_type` (each `type`, `read`, `left_out`), and `types_not_listed`
        ///         for types it keeps whole past [#DROP_TYPES]; empty without `drop_when`.
        Optional<Map<String, Object>> dropReport() {
            if (plan.dropWhen().isEmpty() || parts.isEmpty()) {
                return Optional.empty();
            }
            final Map<String, long[]> byType = new LinkedHashMap<>();
            for (final Part part : parts) {
                part.values().dropsByType().forEach(type -> {
                    final long[] counts = byType.computeIfAbsent(type.typeId(), id -> new long[2]);
                    counts[0] += type.read();
                    counts[1] += type.dropped();
                });
            }
            final List<Map.Entry<String, long[]>> sorted = byType.entrySet().stream()
                    .sorted(Comparator.comparing((Map.Entry<String, long[]> entry) -> entry.getValue()[1] == 0)
                            .thenComparing(entry -> -entry.getValue()[0])
                            .thenComparing(Map.Entry::getKey))
                    .toList();
            final List<Map<String, Object>> types = new ArrayList<>();
            for (final Map.Entry<String, long[]> entry : sorted) {
                if (types.size() >= DROP_TYPES && entry.getValue()[1] == 0) {
                    break;
                }
                final Map<String, Object> type = new LinkedHashMap<>();
                type.put("type", entry.getKey().isEmpty()
                        ? TypePresence.NO_TYPE
                        : entry.getKey());
                type.put("read", entry.getValue()[0]);
                type.put("left_out", entry.getValue()[1]);
                types.add(type);
            }
            final Map<String, Object> report = new LinkedHashMap<>();
            report.put("read", byType.values().stream().mapToLong(counts -> counts[0]).sum());
            report.put("left_out", byType.values().stream().mapToLong(counts -> counts[1]).sum());
            report.put("by_type", types);
            if (types.size() < sorted.size()) {
                report.put("types_not_listed", sorted.size() - types.size());
            }
            return Optional.of(report);
        }

        /// The time field, where most events read hold no value for it: every document needs one, so it fails.
        ///
        /// @return The finding: `field`, `source`, `empty_in`; empty when most events hold a time, or that can't be
        ///         read from the Events.
        Optional<Map<String, Object>> emptyTimeField() {
            final int indexed = indexed();
            final String time = plan.timeField();
            if (indexed == 0 || NullSafe.isBlankString(time)) {
                return Optional.empty();
            }
            long empty = 0;
            String source = null;
            for (final Part part : parts) {
                final PlannedValues.Written present = part.values().present(time);
                if (!present.known()) {
                    return Optional.empty();
                }
                source = present.source();
                empty += present.perEvent().stream()
                        .filter(values -> values.stream().allMatch(String::isBlank))
                        .count();
            }
            if (100.0 * empty / indexed <= MOSTLY_EMPTY) {
                return Optional.empty();
            }
            final Map<String, Object> finding = new LinkedHashMap<>();
            finding.put("field", time);
            finding.put("source", source);
            finding.put("empty_in", ToolText.thousands(empty) + " of " + ToolText.thousands(indexed) + " events read");
            return Optional.of(finding);
        }

        /// @param typeField The field holding each event's type.
        /// @return The event types among the events read, as the index holds them; null when they can't be read.
        Set<String> eventTypes(final String typeField) {
            final TypePresence.Expected expected = TypePresence.expected(this, typeField, List.of(), false);
            return expected == null
                    ? null
                    : expected.rows().keySet();
        }
    }
}
