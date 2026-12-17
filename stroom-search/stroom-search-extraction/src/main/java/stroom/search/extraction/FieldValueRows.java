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

package stroom.search.extraction;

import stroom.query.api.datasource.IndexField;
import stroom.query.language.functions.FieldIndex;
import stroom.query.language.functions.FieldValues;
import stroom.query.language.functions.Val;
import stroom.query.language.functions.ref.ErrorConsumer;
import stroom.util.shared.Severity;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Consumer;

/// Lays out the values of an event's fields as a row of a field index. A field that can have many values, as the data
/// source or the value's own field says, gives a list of all that the event has, and any other its first, with a
/// warning once of each field that had more.
public class FieldValueRows {

    private final FieldIndex fieldIndex;
    // The fields as the data source has them.
    private final FieldValueExtractor fieldValueExtractor;
    // Gives a warning of a field, as its text, or null for no warnings.
    private final Consumer<String> warning;
    // The fields that have been warned of, so that each is warned of once.
    private final Set<String> warnedFields;

    /// Makes rows of a field index.
    ///
    /// @param fieldIndex          The fields of the rows.
    /// @param fieldValueExtractor The fields as the data source has them, for the same field index.
    /// @param warning             Given the warning, once for each field, of a field that had more than one value
    ///                            where it can't, or null for no warnings. See [#warningTo].
    /// @param warnedFields        The fields that have been warned of, shared by all the rows of a search so that
    ///                            each field is warned of once in it, or null for a set of this one's own.
    public FieldValueRows(final FieldIndex fieldIndex,
                          final FieldValueExtractor fieldValueExtractor,
                          final Consumer<String> warning,
                          final Set<String> warnedFields) {
        this.fieldIndex = fieldIndex;
        this.fieldValueExtractor = fieldValueExtractor;
        this.warning = warning;
        this.warnedFields = warnedFields == null
                ? ConcurrentHashMap.newKeySet()
                : warnedFields;
    }

    /// Lays out the values of an event's fields as a row.
    ///
    /// @param fieldValues The values, in the order the event has them. A value that is a Java null is no value.
    /// @return The row, with a Java null for each field that the event has no value of.
    public Val[] row(final List<FieldValue> fieldValues) {
        final Val[] values = new Val[fieldIndex.size()];
        // The values of the fields that can have many, made only where there are any.
        List<Val>[] lists = null;
        for (final FieldValue fieldValue : fieldValues) {
            final Integer pos = fieldIndex.getPos(fieldValue.field().getFldName());
            if (pos != null && fieldValue.value() != null) {
                final IndexField field = fieldValue.field();
                final boolean set = field.isManyValues() || fieldValueExtractor.isManyValues(pos);
                if (FieldValues.isManyValues(fieldIndex, field.getFldName(), set)) {
                    if (lists == null) {
                        lists = newLists(values.length);
                    }
                    if (lists[pos] == null) {
                        lists[pos] = new ArrayList<>();
                    }
                    lists[pos].add(fieldValue.value());
                } else if (values[pos] == null) {
                    values[pos] = fieldValue.value();
                } else {
                    warn(field.getFldName(), set);
                }
            }
        }
        if (lists != null) {
            for (int i = 0; i < lists.length; i++) {
                if (lists[i] != null) {
                    values[i] = FieldValues.of(lists[i], true);
                }
            }
        }
        return values;
    }

    private void warn(final String fieldName, final boolean set) {
        if (warning != null && warnedFields.add(fieldName)) {
            warning.accept(FieldValues.tooManyMessage(fieldName, set));
        }
    }

    /// Makes a warning of a field that had more than one value where it can't, that a search gives its user.
    ///
    /// @param errorConsumer Where the search's warnings go, or null for nowhere.
    /// @return The warning, or null for none.
    public static Consumer<String> warningTo(final ErrorConsumer errorConsumer) {
        return errorConsumer == null
                ? null
                : message -> errorConsumer.add(Severity.WARNING, () -> message);
    }

    @SuppressWarnings("unchecked")
    private static List<Val>[] newLists(final int size) {
        return (List<Val>[]) new List<?>[size];
    }
}
