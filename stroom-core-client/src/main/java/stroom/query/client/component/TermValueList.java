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

package stroom.query.client.component;

import stroom.query.api.TermLiterals;

import java.util.ArrayList;
import java.util.List;

/// The values of an `in` term, as its value box holds them: separated by the commas that aren't in quotes, with any
/// space around each ignored, and a value with a comma in it in quotes ([TermLiterals#split]). Used by [TermEditor]
/// to put values picked from the value picker in the box, and to tick the values it holds.
public final class TermValueList {

    private TermValueList() {
        // Static utility
    }

    /// @param text The value box's text, or null.
    /// @return The text of each value in it, without its quotes, in order, without blank ones.
    public static List<String> parse(final String text) {
        final List<String> values = new ArrayList<>();
        for (final String value : TermLiterals.split(text)) {
            values.add(TermLiterals.textOf(value));
        }
        return values;
    }

    /// Adds a value to the list, or removes it if the list holds it, the values being compared by their text,
    /// whether or not they are in quotes. The other values are kept as they were typed.
    ///
    /// @param text  The value box's text, or null.
    /// @param value The value picked.
    /// @return The box's new text: the values separated by a comma and a space.
    public static String toggle(final String text, final String value) {
        final List<String> values = new ArrayList<>(TermLiterals.split(text));
        final String picked = TermLiterals.textOf(value);
        boolean removed = false;
        for (int i = 0; i < values.size() && !removed; i++) {
            if (TermLiterals.textOf(values.get(i)).equals(picked)) {
                values.remove(i);
                removed = true;
            }
        }
        if (!removed) {
            // A value the data source quoted is kept in its quotes
            values.add(value.equals(picked)
                    ? TermLiterals.shownInList(picked)
                    : value);
        }
        return String.join(", ", values);
    }
}
