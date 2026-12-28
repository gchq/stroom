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

import stroom.ai.impl.tools.indexing.FieldPlan;
import stroom.ai.impl.tools.indexing.PlannedValues;
import stroom.ai.impl.tools.query.IndexSearches;
import stroom.ai.impl.tools.query.IndexSearches.Found;
import stroom.ai.impl.tools.query.IndexSearches.Probe;
import stroom.query.api.Column;
import stroom.query.api.ExpressionItem;
import stroom.query.api.ExpressionOperator;
import stroom.query.api.ExpressionTerm;

import org.mockito.Mockito;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.LongPredicate;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;

/// An index held in memory for verify_index's tests: each search's own expression evaluated over its documents
/// (StreamId and EventId ranges, EQUALS, IN, BETWEEN, AND, OR, NOT), so what the checks scope decides what is found;
/// a table grouped as Stroom groups one (count() and sum(if(isNull(...), 0, 1)) per group, the group's key every
/// group column's value) answered too.
final class FakeIndex {

    private static final Pattern PRESENCE = Pattern.compile("sum\\(if\\(isNull\\(\\$\\{(.+)}\\), 0, 1\\)\\)");
    private static final Pattern FIELD = Pattern.compile("\\$\\{(.+)}");
    private static final List<String> IDS = List.of("StreamId", "EventId");

    /// The documents, each its fields' values.
    final List<Map<String, List<String>>> docs = new ArrayList<>();
    /// The expressions searched, in order.
    final List<ExpressionOperator> searched = new ArrayList<>();
    /// True to give each row's StreamId and EventId, so hits are traced.
    boolean ids;

    /// Answers the searches of a mocked [IndexSearches] from this index; its count is the real one.
    ///
    /// @param searches The mock.
    void answer(final IndexSearches searches) {
        Mockito.when(searches.search(any(), any(), anyInt(), any())).thenAnswer(inv -> answer(inv.getArgument(1),
                inv.getArgument(2)));
        Mockito.when(searches.count(any(), any(), any())).thenCallRealMethod();
    }

    /// Indexes the events as a faithful indexing XSLT does: the plan applied, EventIds from 1.
    ///
    /// @param plan     The plan.
    /// @param streamId The stream.
    /// @param records  Its records, an event each.
    /// @param keep     Which EventIds the index holds.
    void indexAsPlanned(final FieldPlan plan, final long streamId, final List<String> records,
                        final LongPredicate keep) {
        final PlannedValues values = PlannedValues.of(plan, records);
        final Map<String, List<List<String>>> byField = new LinkedHashMap<>();
        plan.leafFields().forEach(field -> byField.put(field.name(), values.present(field.name()).perEvent()));
        for (int i = 0; i < values.indexed(); i++) {
            if (!keep.test(i + 1)) {
                continue;
            }
            final Map<String, List<String>> doc = new LinkedHashMap<>();
            doc.put("StreamId", List.of(String.valueOf(streamId)));
            doc.put("EventId", List.of(String.valueOf(i + 1)));
            final int at = i;
            byField.forEach((name, perEvent) -> {
                if (at < perEvent.size()) {
                    final List<String> held = perEvent.get(at).stream().filter(value -> !value.isBlank()).toList();
                    if (!held.isEmpty()) {
                        doc.put(name, held);
                    }
                }
            });
            docs.add(doc);
        }
    }

    private Found answer(final Probe probe, final int length) {
        searched.add(probe.expression());
        final List<Map<String, List<String>>> hit = docs.stream()
                .filter(doc -> matches(probe.expression(), doc))
                .toList();
        if (probe.columns().stream().anyMatch(column -> column.getGroup() != null)) {
            return grouped(probe.columns(), hit);
        }
        final List<Map<String, String>> rows = new ArrayList<>();
        for (final Map<String, List<String>> doc : hit.subList(0, Math.min(length, hit.size()))) {
            final Map<String, String> row = new LinkedHashMap<>();
            doc.forEach((field, values) -> {
                if (ids || !IDS.contains(field)) {
                    row.put(field, String.join(", ", values));
                }
            });
            rows.add(row);
        }
        return new Found(rows, List.of(), true);
    }

    // A table grouped on its group columns: count() and the presence sums per group.
    private static Found grouped(final List<Column> columns, final List<Map<String, List<String>>> hit) {
        final List<Column> group = columns.stream().filter(column -> column.getGroup() != null).toList();
        final Map<List<String>, List<Map<String, List<String>>>> groups = new LinkedHashMap<>();
        for (final Map<String, List<String>> doc : hit) {
            final List<String> key = group.stream().map(column -> {
                final Matcher byField = FIELD.matcher(column.getExpression());
                return byField.matches()
                        ? String.join(", ", doc.getOrDefault(byField.group(1), List.of()))
                        : column.getExpression().replace("\"", "");
            }).toList();
            groups.computeIfAbsent(key, k -> new ArrayList<>()).add(doc);
        }
        final List<Map<String, String>> rows = new ArrayList<>();
        groups.forEach((key, members) -> {
            final Map<String, String> row = new LinkedHashMap<>();
            for (final Column column : columns) {
                final Matcher presence = PRESENCE.matcher(column.getExpression());
                if (group.contains(column)) {
                    row.put(column.getName(), key.get(group.indexOf(column)));
                } else if ("count()".equals(column.getExpression())) {
                    row.put(column.getName(), String.valueOf(members.size()));
                } else if (presence.matches()) {
                    row.put(column.getName(), String.valueOf(members.stream()
                            .filter(doc -> doc.containsKey(presence.group(1)))
                            .count()));
                }
            }
            rows.add(row);
        });
        return new Found(rows, List.of(), true);
    }

    private static boolean matches(final ExpressionItem item, final Map<String, List<String>> doc) {
        if (item == null || !item.enabled()) {
            return true;
        }
        if (item instanceof final ExpressionOperator operator) {
            final List<ExpressionItem> children = operator.getChildren() == null
                    ? List.of()
                    : operator.getChildren();
            return switch (operator.op()) {
                case AND -> children.stream().allMatch(child -> matches(child, doc));
                case OR -> children.isEmpty() || children.stream().anyMatch(child -> matches(child, doc));
                case NOT -> children.stream().noneMatch(child -> matches(child, doc));
            };
        }
        final ExpressionTerm term = (ExpressionTerm) item;
        final List<String> values = doc.getOrDefault(term.getField(), List.of());
        final String value = term.getValue();
        final boolean number = IDS.contains(term.getField());
        if (value != null && value.contains("()")) {
            // A relative time (a dashboard's window) isn't evaluated.
            return true;
        }
        return switch (term.getCondition()) {
            case EQUALS -> "*".equals(value)
                    ? !values.isEmpty()
                    : values.stream().anyMatch(held -> compare(held, value, number) == 0);
            case NOT_EQUALS -> values.stream().noneMatch(held -> compare(held, value, number) == 0);
            case IN -> values.stream().anyMatch(held -> List.of(value.split(",")).stream()
                    .anyMatch(one -> compare(held, one.strip(), number) == 0));
            case GREATER_THAN -> values.stream().anyMatch(held -> compare(held, value, number) > 0);
            case GREATER_THAN_OR_EQUAL_TO -> values.stream().anyMatch(held -> compare(held, value, number) >= 0);
            case LESS_THAN -> values.stream().anyMatch(held -> compare(held, value, number) < 0);
            case LESS_THAN_OR_EQUAL_TO -> values.stream().anyMatch(held -> compare(held, value, number) <= 0);
            case BETWEEN -> values.stream().anyMatch(held -> compare(held, value.split(",")[0], number) >= 0
                                                             && compare(held, value.split(",")[1], number) <= 0);
            case IS_NULL -> values.isEmpty();
            case IS_NOT_NULL -> !values.isEmpty();
            default -> true;
        };
    }

    private static int compare(final String held, final String given, final boolean number) {
        return number
                ? Long.compare(Long.parseLong(held.strip()), Long.parseLong(given.strip()))
                : held.compareTo(given.strip());
    }
}
