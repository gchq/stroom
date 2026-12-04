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

package stroom.ai.impl.tools.workspace;

import stroom.util.shared.NullSafe;

import java.util.ArrayList;
import java.util.Collection;
import java.util.List;

/// A cell holding several values (decided by the user 2026-11-27): each value's backslashes written `\\` and its
/// commas `\,`, then the values joined with `, `, so a value holding a comma is told apart from two values and
/// [#split] gives them back. The activity timeline writes a multi-valued field's cells so; `table`'s split step
/// reads them.
public final class JoinedValues {

    /// What joins the values.
    public static final String SEPARATOR = ", ";
    /// What a cell's form is called in what the tools say.
    public static final String SAID = "joined with ', ' (a comma in a value written \\, and a backslash \\\\)";

    private JoinedValues() {
        // Static only.
    }

    /// Joins values into one cell.
    ///
    /// @param values The values, in order (null taken as empty).
    /// @return The cell: each value escaped, joined with [#SEPARATOR].
    public static String join(final Collection<String> values) {
        final StringBuilder sb = new StringBuilder();
        for (final String value : NullSafe.collection(values)) {
            if (!sb.isEmpty()) {
                sb.append(SEPARATOR);
            }
            final String text = NullSafe.string(value);
            for (int i = 0; i < text.length(); i++) {
                final char c = text.charAt(i);
                if (c == '\\' || c == ',') {
                    sb.append('\\');
                }
                sb.append(c);
            }
        }
        return sb.toString();
    }

    /// Splits a cell [#join] made back into its values. An unescaped comma ends a value, one space after it
    /// skipped; a backslash keeps the character after it (a lone one at the end is kept).
    ///
    /// @param cell The cell.
    /// @return Its values, or empty for an empty or null cell.
    public static List<String> split(final String cell) {
        final List<String> out = new ArrayList<>();
        if (NullSafe.isEmptyString(cell)) {
            return out;
        }
        final StringBuilder value = new StringBuilder();
        int i = 0;
        while (i < cell.length()) {
            final char c = cell.charAt(i);
            if (c == '\\' && i + 1 < cell.length()) {
                value.append(cell.charAt(i + 1));
                i += 2;
            } else if (c == ',') {
                out.add(value.toString());
                value.setLength(0);
                i++;
                if (i < cell.length() && cell.charAt(i) == ' ') {
                    i++;
                }
            } else {
                value.append(c);
                i++;
            }
        }
        out.add(value.toString());
        return out;
    }
}
