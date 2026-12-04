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

import stroom.util.shared.NullSafe;

import java.time.Duration;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.function.BooleanSupplier;
import java.util.regex.Pattern;

/// Runs the aggregates `compare_activity` asks ([AggregateQuery]), as the user: by ES|QL on an Elastic Index, by
/// StroomQL on any other. An interface so the tool's tests run on events held in memory.
interface AggregateRunner {

    /// How a key's values sort, as Elasticsearch sorts a composite aggregation's terms: whole numbers by value, else
    /// by Unicode code point (the order of their UTF-8 bytes).
    Comparator<String> KEY_ORDER = AggregateRunner::compareKeys;

    /// Runs aggregates, a query's time range cut into slices (months) run in parallel where it is bucketed by time.
    ///
    /// @param queries The aggregates.
    /// @param context The call's zone, limits and stop.
    /// @return Each query's table, in the order given.
    List<Table> run(List<AggregateQuery> queries, Context context);

    /// Reads a page of an aggregate's rows in key order: its first group (the person) first, then its time bucket,
    /// then its other groups, each by [#KEY_ORDER], so one key's rows are together and a caller holds a page at a
    /// time. Unless a runner reads it in pages (an Elastic Index's composite aggregation), the whole aggregate is run
    /// once ([#run]) and given as one page, sorted.
    ///
    /// @param query   The aggregate, its first group the key read in order.
    /// @param after   The key to read after, as the last page gave it; null for the first page.
    /// @param size    The most rows a page.
    /// @param context The call's zone, limits and stop.
    /// @return The page.
    default Page page(final AggregateQuery query,
                      final Map<String, Object> after,
                      final int size,
                      final Context context) {
        if (after != null) {
            return new Page(List.of(), null, 0, List.of(), null, false);
        }
        final Table table = run(List.of(query), context).getFirst();
        final List<Map<String, String>> rows = new ArrayList<>(table.rows());
        rows.sort(rowOrder(query));
        return new Page(rows, null, table.queries(), table.notes(), table.text(), table.cutShort());
    }

    /// Counts the distinct values of an aggregate's first group (the people) over its range and filters, with its
    /// events, to say how large a read is before it starts; empty where the runner can't count them cheaply.
    ///
    /// @param query   The aggregate.
    /// @param context The call's zone, limits and stop.
    /// @return The count, if known.
    default Optional<Distinct> distinct(final AggregateQuery query, final Context context) {
        return Optional.empty();
    }

    /// @param query An aggregate.
    /// @return The order [#page] gives its rows in: the first group, the bucket, then the other groups.
    static Comparator<Map<String, String>> rowOrder(final AggregateQuery query) {
        Comparator<Map<String, String>> order = Comparator.comparing(
                row -> NullSafe.string(row.get(AggregateQuery.groupColumn(0))), KEY_ORDER);
        if (query.bucket() != AggregateQuery.Bucket.NONE) {
            order = order.thenComparing(row -> NullSafe.string(row.get(AggregateQuery.BUCKET_COLUMN)));
        }
        for (int i = 1; i < query.groups().size(); i++) {
            final String column = AggregateQuery.groupColumn(i);
            order = order.thenComparing(row -> NullSafe.string(row.get(column)), KEY_ORDER);
        }
        return order;
    }

    // Whole numbers by value, else by code point.
    private static int compareKeys(final String a, final String b) {
        if (Holder.WHOLE.matcher(a).matches() && Holder.WHOLE.matcher(b).matches()) {
            try {
                return Long.compare(Long.parseLong(a), Long.parseLong(b));
            } catch (final NumberFormatException e) {
                // Past a long: by code point below.
            }
        }
        int i = 0;
        int j = 0;
        while (i < a.length() && j < b.length()) {
            final int ca = a.codePointAt(i);
            final int cb = b.codePointAt(j);
            if (ca != cb) {
                return Integer.compare(ca, cb);
            }
            i += Character.charCount(ca);
            j += Character.charCount(cb);
        }
        return Integer.compare(a.length() - i, b.length() - j);
    }


    // --------------------------------------------------------------------------------


    /// What a run is under.
    ///
    /// @param zone      The person's zone: a day bucket is a day in it.
    /// @param timeLimit How long each query may take.
    /// @param workers   The most queries run at once.
    /// @param stopped   True once the user has stopped the call.
    record Context(ZoneId zone, Duration timeLimit, int workers, BooleanSupplier stopped) {

    }


    // --------------------------------------------------------------------------------


    /// An aggregate's rows, each a value by column (`b` for the bucket, `g0`... for the group fields, then the
    /// metrics' names). An hour bucket and times are ISO instants in UTC, a day bucket `yyyy-MM-dd`, numbers as
    /// written; a missing value is empty.
    ///
    /// @param rows     The rows.
    /// @param cutShort True if the rows reached the query's limit, so there may be more.
    /// @param queries  How many queries were run for it (one per slice).
    /// @param notes    What the result should say of it (e.g. a cluster not applying the zone); empty for none.
    /// @param text     The first slice's query as run, for the audit log.
    record Table(List<Map<String, String>> rows, boolean cutShort, int queries, List<String> notes, String text) {

        /// Copies the lists.
        public Table {
            rows = List.copyOf(NullSafe.list(rows));
            notes = List.copyOf(NullSafe.list(notes));
        }
    }


    // --------------------------------------------------------------------------------


    /// A page of an aggregate's rows ([#page]).
    ///
    /// @param rows     The rows, in key order, as a [Table]'s are.
    /// @param after    The key to read the next page after, or null at the end.
    /// @param queries  How many queries were run for it.
    /// @param notes    What the result should say of it; empty for none.
    /// @param text     The query as run, for the audit log, or null.
    /// @param cutShort True if the rows were cut short (a runner that isn't paged reached its row limit).
    record Page(List<Map<String, String>> rows,
                Map<String, Object> after,
                int queries,
                List<String> notes,
                String text,
                boolean cutShort) {

        /// Copies the lists.
        public Page {
            rows = List.copyOf(NullSafe.list(rows));
            notes = List.copyOf(NullSafe.list(notes));
        }
    }


    // --------------------------------------------------------------------------------


    /// A count of an aggregate's people ([#distinct]).
    ///
    /// @param people Their distinct values (approximate past a few thousand).
    /// @param events The events counted.
    /// @param text   The count as run, for the audit log, or null.
    record Distinct(long people, long events, String text) {

    }


    // --------------------------------------------------------------------------------


    // The pattern of a whole number, held apart as an interface can't hold a private constant.
    final class Holder {

        private static final Pattern WHOLE = Pattern.compile("-?\\d{1,19}");

        private Holder() {
            // Constants only.
        }
    }
}
