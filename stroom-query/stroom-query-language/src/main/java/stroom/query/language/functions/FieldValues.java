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

package stroom.query.language.functions;

import java.util.List;

/// Makes the one value of a row's field from the values that a source has of it. A field that a source says can have
/// many values gives a list of them all; any other field gives its first value, so the source should warn, with
/// [#tooManyMessage], where it had more.
public final class FieldValues {

    private FieldValues() {
    }

    /// Makes the one value of a row's field from its values.
    ///
    /// @param values     The values, in the order the source has them, none of which is a Java null.
    /// @param manyValues True if the field can have many values, which then give a list.
    /// @return A list of the values for a field that can have many, with null for none, or else the first value, or
    ///         null for none. An error among the values of a list is given instead of the list.
    public static Val of(final List<Val> values, final boolean manyValues) {
        if (values == null || values.isEmpty()) {
            return ValNull.INSTANCE;
        } else if (!manyValues) {
            return values.getFirst();
        }
        for (final Val value : values) {
            if (value.type().isError()) {
                return value;
            }
        }
        return ValList.ofAny(values);
    }

    /// Says whether a field gives a list of its values. The field index's types are those that the query's
    /// expressions were checked against, so where it has a type for the field, that decides, else the field's own
    /// setting does. A source's own idea of the field can be older than the query's, as when it is kept for longer.
    ///
    /// @param fieldIndex The field index of the query, or null for none.
    /// @param fieldName  The name of the field.
    /// @param manyValues True if the source has the field as having many values.
    /// @return True if the field gives a list.
    public static boolean isManyValues(final FieldIndex fieldIndex,
                                       final String fieldName,
                                       final boolean manyValues) {
        final Type type = fieldIndex == null
                ? null
                : fieldIndex.getType(fieldName);
        return type == null
                ? manyValues
                : type == Type.LIST;
    }

    /// Says that a field that can't have many values had more than one, so that only its first was used.
    ///
    /// @param fieldName The name of the field.
    /// @return The message.
    public static String tooManyMessage(final String fieldName) {
        return tooManyMessage(fieldName, false);
    }

    /// Says that a field that the query can't have many values of had more than one, so that only its first was
    /// used. A field that its source has as having many, where the query's types, read before it was set, don't,
    /// needs only the query to be run again.
    ///
    /// @param fieldName The name of the field.
    /// @param set       True if the source has the field as having many values.
    /// @return The message.
    public static String tooManyMessage(final String fieldName, final boolean set) {
        return "The field '" + fieldName + "' had more than one value, but only its first is used. " + (set
                ? "The field was set as having many values after the query's field types were read, so run the "
                  + "query again to have them all as a list"
                : "Set the field as having many values to have them all as a list");
    }
}
