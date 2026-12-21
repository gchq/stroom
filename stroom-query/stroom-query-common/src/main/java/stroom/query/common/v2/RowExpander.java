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

package stroom.query.common.v2;

import stroom.query.api.Expansion;
import stroom.query.api.TableSettings;
import stroom.query.language.functions.Expression;
import stroom.query.language.functions.ExpressionContext;
import stroom.query.language.functions.ExpressionParser;
import stroom.query.language.functions.FieldIndex;
import stroom.query.language.functions.Generator;
import stroom.query.language.functions.ParamFactory;
import stroom.query.language.functions.Val;
import stroom.query.language.functions.ValJson;
import stroom.query.language.functions.ValList;
import stroom.query.language.functions.ValLong;
import stroom.query.language.functions.ValNull;
import stroom.query.language.functions.ref.ErrorConsumer;
import stroom.query.language.functions.ref.StoredValues;
import stroom.query.language.functions.ref.ValueReferenceIndex;
import stroom.util.shared.NullSafe;
import stroom.util.shared.Severity;

import java.text.ParseException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Consumer;

/// Makes the rows of a table's `expand` clauses: a row for each value of a list, as in `expand Groups`.
///
/// The table reads its rows by fields of its own, which are those of the source and the fields that hold the value
/// and position of each row made. The source is never asked for the latter, as it would not know them, so the table
/// compiles its columns with [#getFieldIndex] and each row of the source is copied into a row of those fields.
///
/// A list that is empty or null gives one row with null, so that no event is lost from the counts, and a value that
/// isn't a list, or JSON that isn't one, gives one row of itself, as a list of one would. An event gives at most a
/// set number of rows, counting each copy that a window clause makes, and the search warns once where one had
/// more. One expander can be used by many threads.
public final class RowExpander {

    /// The most rows that one event gives where the config doesn't say.
    public static final int DEFAULT_MAX_ROWS_PER_EVENT = 1000;

    private final FieldIndex sourceFieldIndex;
    private final FieldIndex fieldIndex;
    private final Step[] steps;
    // The most rows that the config allows of one event, counting each copy that a window clause makes.
    private final int maxRowsPerEvent;
    // The copies of each row that a window clause makes, which share the most rows of an event.
    private volatile long copiesPerRow = 1;
    private final ErrorConsumer errorConsumer;
    private final AtomicBoolean warned = new AtomicBoolean();
    // The position in a row of the source of each field of the table's rows, or -1 for one that only the table has.
    private volatile int[] sourcePositions = new int[0];

    private RowExpander(final FieldIndex sourceFieldIndex,
                        final FieldIndex fieldIndex,
                        final Step[] steps,
                        final int maxRowsPerEvent,
                        final ErrorConsumer errorConsumer) {
        this.sourceFieldIndex = sourceFieldIndex;
        this.fieldIndex = fieldIndex;
        this.steps = steps;
        this.maxRowsPerEvent = maxRowsPerEvent;
        this.errorConsumer = errorConsumer;
    }

    /// Creates the expander of a table, if it has expand clauses.
    ///
    /// @param tableSettings     The table.
    /// @param expressionContext The context to compile the lists' expressions in.
    /// @param sourceFieldIndex  The fields of the rows that the source gives.
    /// @param paramMap          The values of the query's parameters.
    /// @param maxRowsPerEvent   The most rows that one event gives.
    /// @param errorConsumer     Takes the warning that an event had more.
    /// @return The expander, or `null` if the table has no expand clauses.
    public static RowExpander create(final TableSettings tableSettings,
                                     final ExpressionContext expressionContext,
                                     final FieldIndex sourceFieldIndex,
                                     final Map<String, String> paramMap,
                                     final int maxRowsPerEvent,
                                     final ErrorConsumer errorConsumer) {
        final List<Expansion> expansions = tableSettings.getExpansions();
        if (NullSafe.isEmptyCollection(expansions)) {
            return null;
        }
        final FieldIndex fieldIndex = sourceFieldIndex.withTypesOnly();
        final ExpressionParser expressionParser = new ExpressionParser(new ParamFactory(new HashMap<>()));
        final Step[] steps = new Step[expansions.size()];
        for (int i = 0; i < steps.length; i++) {
            final Expansion expansion = expansions.get(i);
            try {
                final Expression expression = expressionParser.parse(
                        expressionContext, fieldIndex, expansion.getExpression());
                expression.setStaticMappedValues(paramMap);
                final ValueReferenceIndex valueReferenceIndex = new ValueReferenceIndex();
                expression.addValueReferences(valueReferenceIndex);
                final int valuePos = fieldIndex.create(expansion.getValueField());
                final int indexPos = expansion.getIndexField() == null
                        ? -1
                        : fieldIndex.create(expansion.getIndexField());
                steps[i] = new Step(expression, valueReferenceIndex, valuePos, indexPos);
            } catch (final ParseException e) {
                throw new RuntimeException(e.getMessage(), e);
            }
        }
        return new RowExpander(sourceFieldIndex, fieldIndex, steps, maxRowsPerEvent, errorConsumer);
    }

    /// Gets the fields of the rows that the table is given, which its columns are compiled with.
    ///
    /// @return The fields.
    public FieldIndex getFieldIndex() {
        return fieldIndex;
    }

    /// Says how many copies of each row a window clause makes, one for each window it is in, which share the most
    /// rows of an event, so that an event gives at most the most rows however they are made.
    ///
    /// @param copiesPerRow The copies of each row.
    public void shareWithWindowCopies(final long copiesPerRow) {
        this.copiesPerRow = Math.max(1, copiesPerRow);
    }

    /// Asks the source for every field of the table's rows that it has, so that the rows it gives have them. This is
    /// done once the table's columns are compiled, which adds the fields that they use, and before the search starts.
    public synchronized void link() {
        final Map<String, Integer> made = new HashMap<>();
        for (final Step step : steps) {
            made.put(fieldIndex.getField(step.valuePos), step.valuePos);
            if (step.indexPos >= 0) {
                made.put(fieldIndex.getField(step.indexPos), step.indexPos);
            }
        }
        final String[] fields = fieldIndex.getFields();
        final int[] positions = new int[fields.length];
        for (int pos = 0; pos < fields.length; pos++) {
            positions[pos] = made.containsKey(fields[pos])
                    ? -1
                    : sourceFieldIndex.create(fields[pos]);
        }
        sourcePositions = positions;
    }

    /// Makes the rows of a row of the source, and gives each to the table.
    ///
    /// @param sourceValues The values of the row, by the source's fields.
    /// @param consumer     Takes each row made, by the table's fields.
    public void expand(final Val[] sourceValues, final Consumer<Val[]> consumer) {
        if (sourcePositions.length != fieldIndex.size()) {
            // A field was added after the columns were compiled, which the source may not give.
            link();
        }
        final int[] positions = sourcePositions;
        final Val[] row = new Val[positions.length];
        for (int pos = 0; pos < positions.length; pos++) {
            final int sourcePos = positions[pos];
            row[pos] = sourcePos >= 0 && sourcePos < sourceValues.length
                    ? sourceValues[sourcePos]
                    : ValNull.INSTANCE;
        }

        final long copies = copiesPerRow;
        final int maxRows = (int) Math.max(1, maxRowsPerEvent / copies);
        List<Val[]> rows = Collections.singletonList(row);
        boolean tooMany = false;
        for (final Step step : steps) {
            final List<Val[]> made = new ArrayList<>();
            for (final Val[] before : rows) {
                final Val value = step.evaluate(before);
                final List<Val> values = valuesOf(value);
                if (values == null || values.isEmpty()) {
                    // One row of a value that isn't a list, as a list of one, or of null for a list with none.
                    if (made.size() >= maxRows) {
                        tooMany = true;
                        break;
                    }
                    final boolean single = values == null && !value.type().isNull();
                    made.add(single
                            ? step.row(before, value, 0)
                            : step.row(before, ValNull.INSTANCE, -1));
                } else {
                    for (int i = 0; i < values.size(); i++) {
                        if (made.size() >= maxRows) {
                            tooMany = true;
                            break;
                        }
                        made.add(step.row(before, values.get(i), i));
                    }
                }
                if (tooMany) {
                    break;
                }
            }
            rows = made;
        }
        if (tooMany && warned.compareAndSet(false, true)) {
            errorConsumer.add(Severity.WARNING, () -> tooManyMessage(maxRows, copies));
        }
        rows.forEach(consumer);
    }

    // Says that an event had more values than it may give rows, once.
    private String tooManyMessage(final int maxRows, final long copies) {
        final String kept = "An event had more than " + maxRows + " values to expand, so only its first "
                            + maxRows + " rows are kept";
        return copies == 1
                ? kept + ". The most is set by maxExpandedRowsPerEvent"
                : kept + ", as each is added to " + copies + " windows and the most rows of an event, "
                  + maxRowsPerEvent + ", counts each. The most is set by maxExpandedRowsPerEvent";
    }

    // The values of a list, or of JSON that is a list, each as JSON, or null for any other value.
    private static List<Val> valuesOf(final Val value) {
        if (value instanceof final ValList list) {
            return list.getValues();
        } else if (value instanceof final ValJson json) {
            return json.listValues();
        }
        return null;
    }


    // --------------------------------------------------------------------------------


    // One expand clause: the list of each row, and where the value and position of each row made go.
    private record Step(Expression expression, ValueReferenceIndex valueReferenceIndex, int valuePos, int indexPos) {

        // Works out the list of a row, with a new generator, so that a step can be used by many threads.
        Val evaluate(final Val[] row) {
            final Generator generator = expression.createGenerator();
            final StoredValues storedValues = valueReferenceIndex.createStoredValues();
            generator.set(row, storedValues);
            final Val value = generator.eval(storedValues, null);
            return value == null
                    ? ValNull.INSTANCE
                    : value;
        }

        // A copy of a row, with a value and its position, or null for none.
        Val[] row(final Val[] before, final Val value, final int index) {
            final Val[] row = before.clone();
            row[valuePos] = value == null
                    ? ValNull.INSTANCE
                    : value;
            if (indexPos >= 0) {
                row[indexPos] = index < 0
                        ? ValNull.INSTANCE
                        : ValLong.create(index);
            }
            return row;
        }
    }
}
