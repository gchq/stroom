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
import stroom.ai.impl.tools.timeline.PairInference.Verdict;
import stroom.ai.impl.tools.timeline.TimelineReader.Source;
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
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.function.BiFunction;
import java.util.function.BooleanSupplier;
import java.util.stream.Collectors;

/// Whether a pair's key path tells people apart, from the source's index ([PairInference.KeyCheck]): one ES|QL
/// aggregation over the timeline's period, of how many people (by the user field the timeline reads the source by:
/// the person id where it is read by person, else the logon id) used each of the person's values of the key's field.
/// E.g. a client IP all 8 users of an index came from would otherwise be taken for a pair's key.
public final class PairKeyCheck implements PairInference.KeyCheck {

    private static final LambdaLogger LOGGER = LambdaLoggerFactory.getLogger(PairKeyCheck.class);
    // The column the key's values are compared as, text whatever the field's type (a keyword, an IP, a number).
    private static final String KEY_COLUMN = "stroom_pair_key";
    private static final String PEOPLE_COLUMN = "stroom_people";

    private final ElasticEsql esql;
    private final List<Source> sources;
    private final BiFunction<Integer, String, String> keyFields;
    private final TimeRange period;
    private final Instant deadline;
    private final BooleanSupplier stopped;

    /// @param esql      ES|QL, on each source's index; null where it isn't there (nothing is checked then).
    /// @param sources   The timeline's sources, by their places.
    /// @param keyFields The index field holding a key path of a source (by its place), or null where none is known.
    /// @param period    The timeline's period.
    /// @param deadline  When the timeline must be done by.
    /// @param stopped   True once the caller wants the timeline stopped; null for never.
    PairKeyCheck(final ElasticEsql esql,
                 final List<Source> sources,
                 final BiFunction<Integer, String, String> keyFields,
                 final TimeRange period,
                 final Instant deadline,
                 final BooleanSupplier stopped) {
        this.esql = esql;
        this.sources = List.copyOf(sources);
        this.keyFields = keyFields;
        this.period = period;
        this.deadline = deadline;
        this.stopped = stopped;
    }

    @Override
    public Verdict check(final int source, final String path, final List<String> values) {
        if (esql == null) {
            return Verdict.unchecked("ES|QL can't be used here");
        }
        if (source < 0 || source >= sources.size() || NullSafe.isEmptyCollection(values)) {
            return Verdict.unchecked("no values to check");
        }
        final Source read = sources.get(source);
        final String person = read.userField();
        if (NullSafe.isBlankString(person)) {
            return Verdict.unchecked("its source has no user field");
        }
        final String field = keyFields.apply(source, path);
        if (NullSafe.isBlankString(field)) {
            return Verdict.unchecked("the index of " + read.name() + " has no field known to hold " + path);
        }
        try {
            final ElasticEsql.Result result = esql.query(ElasticEsql.Request.builder()
                    .index(read.doc())
                    .pipeline(pipeline(field, person, values))
                    .timeRange(period)
                    .limit(values.size())
                    .countTotal(false)
                    .timeLimit(TimelineOverview.atLeastASecond(deadline))
                    .stopped(stopped)
                    .build());
            final Map<String, Long> people = people(result);
            if (people.isEmpty()) {
                return Verdict.unchecked("none of its values was found in " + field);
            }
            final Verdict verdict = Verdict.of(people.values());
            LOGGER.debug(() -> LogUtil.message("Pair key {} ({}) of {}: {} -> {}", path, field, read.name(), people,
                    verdict.shared()
                            ? "shared"
                            : "separate"));
            return verdict;
        } catch (final ElasticEsql.Refusal refusal) {
            if (refusal.reason() == ElasticEsql.Reason.STOPPED) {
                throw new TaskTerminatedException();
            }
            LOGGER.debug(() -> LogUtil.message("Pair key {} of {} not checked: {}", path, read.name(),
                    refusal.getMessage()));
            return Verdict.unchecked("Elasticsearch refused the check: " + refusal.reason().name()
                    .toLowerCase(Locale.ROOT).replace('_', ' '));
        } catch (final PermissionException e) {
            return Verdict.unchecked("its index can't be read");
        }
    }

    /// The aggregation: how many people used each of the values, by the key's field as text: rows of the people
    /// (`stroom_people`) and the value (`stroom_pair_key`).
    ///
    /// @param field  The key's field.
    /// @param person The field holding the person.
    /// @param values The person's values of the key.
    /// @return The ES|QL commands after `FROM`.
    public static String pipeline(final String field, final String person, final List<String> values) {
        return "| EVAL " + KEY_COLUMN + " = TO_STRING(" + name(field) + ")"
               + " | WHERE " + KEY_COLUMN + " IN (" + values.stream().map(PairKeyCheck::string)
                       .collect(Collectors.joining(", ")) + ")"
               + " | STATS " + PEOPLE_COLUMN + " = COUNT_DISTINCT(" + name(person) + ") BY " + KEY_COLUMN;
    }

    // Each value's people, from the rows (people, value).
    private static Map<String, Long> people(final ElasticEsql.Result result) {
        final Map<String, Long> out = new LinkedHashMap<>();
        if (result == null) {
            return out;
        }
        final List<String> columns = new ArrayList<>();
        result.columns().forEach(column -> columns.add(column.name()));
        final int peopleAt = columns.indexOf(PEOPLE_COLUMN);
        final int keyAt = columns.indexOf(KEY_COLUMN);
        if (peopleAt < 0 || keyAt < 0) {
            return out;
        }
        for (final List<Object> row : result.rows()) {
            if (row.size() > Math.max(peopleAt, keyAt) && row.get(peopleAt) instanceof final Number count
                && row.get(keyAt) != null) {
                out.put(String.valueOf(row.get(keyAt)), count.longValue());
            }
        }
        return out;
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
}
