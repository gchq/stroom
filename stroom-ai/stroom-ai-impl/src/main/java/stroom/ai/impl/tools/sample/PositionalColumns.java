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

package stroom.ai.impl.tools.sample;

import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.OptionalInt;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/// Data a Data Splitter writes with no name, read by position: a positional spec's columns (decided by the user
/// 2026-12-02, for records of more than 100 columns, which one named data element a column can't write: the Data
/// Splitter schema allows at most 100 children in an element), and a cell past a header line's names.
///
/// The tools key such a data element by its place among its record's data elements, `#1`, `#2`... (as `data[1]`,
/// `data[2]` read it in an XSLT), in the dry run's and Stroom's own parser's records alike. A translation mapping
/// names them by position (its `columns`), and its records are read with those names ([#named]): a position it
/// doesn't name isn't read.
public final class PositionalColumns {

    /// What a data element's key starts with when it has no name: then its position, from 1.
    public static final String PREFIX = "#";
    /// What the tools call a column whose name no one has given: then its position (`col1`, `col2`...), as the
    /// columns of headerless delimited text have always been named.
    public static final String DEFAULT_PREFIX = "col";

    private static final Pattern KEY = Pattern.compile("#([1-9][0-9]*)");

    private PositionalColumns() {
        // Static only.
    }

    /// @param position A data element's place among its record's data elements, from 1.
    /// @return The key the tools keep it under: `#` and the position.
    public static String key(final int position) {
        if (position < 1) {
            throw new IllegalArgumentException("A position counts from 1, not " + position);
        }
        return PREFIX + position;
    }

    /// @param key A record's key.
    /// @return The position it names, when it is one of [#key(int)]'s; else empty.
    public static OptionalInt position(final String key) {
        if (key == null) {
            return OptionalInt.empty();
        }
        final Matcher matcher = KEY.matcher(key);
        return matcher.matches()
                ? OptionalInt.of(Integer.parseInt(matcher.group(1)))
                : OptionalInt.empty();
    }

    /// @param records Records, each its fields by name.
    /// @return Whether they are read by position: at least one has fields, and every field of every one is a
    /// position ([#key(int)]). A record of named fields with a cell past its names is not.
    public static boolean positional(final Collection<? extends Map<String, ?>> records) {
        boolean any = false;
        for (final Map<String, ?> record : records) {
            for (final String name : record.keySet()) {
                if (position(name).isEmpty()) {
                    return false;
                }
                any = true;
            }
        }
        return any;
    }

    /// @param records Records, each its fields by name.
    /// @return The highest position any of them holds; 0 for none.
    public static int width(final Collection<? extends Map<String, ?>> records) {
        int widest = 0;
        for (final Map<String, ?> record : records) {
            for (final String name : record.keySet()) {
                widest = Math.max(widest, position(name).orElse(0));
            }
        }
        return widest;
    }

    /// The names a mapping's `columns` gives the positions: those given, the others [#DEFAULT_PREFIX] and their
    /// position, never a name guessed.
    ///
    /// @param given The names known, by position from 1 (the user's or vendor's column list), or empty.
    /// @param width How many columns.
    /// @return A name for each position, in order.
    public static List<String> names(final Map<Integer, String> given, final int width) {
        final List<String> names = new ArrayList<>();
        for (int n = 1; n <= width; n++) {
            final String name = given == null
                    ? null
                    : given.get(n);
            names.add(name == null || name.isBlank()
                    ? DEFAULT_PREFIX + n
                    : name);
        }
        return names;
    }

    /// A record read as a mapping with `columns` reads it: each position the columns name under that name, a
    /// position they don't name left out (the XSLT can't read it), and any named field as it is.
    ///
    /// @param record  A record, positions keyed by [#key(int)].
    /// @param columns The names, in position order; "" for a position not read.
    /// @param <V>     The values' type.
    /// @return The record with its positions named.
    public static <V> Map<String, V> named(final Map<String, V> record, final List<String> columns) {
        if (columns == null || columns.isEmpty()) {
            return record;
        }
        final Map<String, V> out = new LinkedHashMap<>();
        record.forEach((key, value) -> {
            final OptionalInt position = position(key);
            if (position.isEmpty()) {
                out.putIfAbsent(key, value);
            } else if (position.getAsInt() <= columns.size() && !columns.get(position.getAsInt() - 1).isEmpty()) {
                out.put(columns.get(position.getAsInt() - 1), value);
            }
        });
        return out;
    }

    /// @param name A name given for a column.
    /// @return Why it can't name one, or null: it must not be empty of all but white space, start with
    /// [#PREFIX] (a position's own key) or hold `/` (a path of nested data).
    public static String nameProblem(final String name) {
        if (name == null) {
            return "a column's name is text";
        }
        if (name.isEmpty()) {
            return null;
        }
        if (name.isBlank() || name.startsWith(PREFIX) || name.contains("/")) {
            return "'" + name + "' can't name a column: a name is not blank, doesn't start with '" + PREFIX
                   + "' and holds no '/'";
        }
        return null;
    }
}
