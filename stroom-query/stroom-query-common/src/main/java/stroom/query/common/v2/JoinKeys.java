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

import stroom.query.api.Column;
import stroom.query.api.JoinKey;
import stroom.query.language.functions.ExpressionContext;
import stroom.query.language.functions.FieldIndex;
import stroom.query.language.functions.Generator;
import stroom.query.language.functions.GroupValues;
import stroom.query.language.functions.Type;
import stroom.query.language.functions.Val;
import stroom.query.language.functions.ref.StoredValues;
import stroom.query.language.functions.ref.ValueReferenceIndex;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/// One side of the keys of a join line, compiled so the key of a row can be worked out.
///
/// The key of a row is the values of its key expressions, matched as grouping says values are the same: long `5`
/// matches double `5.0`, but text `'5'` doesn't match number `5`, nor a date a datetime. Blank text is a value, so
/// matches. A row with a null or an error for any key has no key, so it never matches, as in SQL.
public final class JoinKeys {

    private static final Pattern FIELD_REFERENCE = Pattern.compile("\\$\\{([^}]*)}");

    private final Generator[] generators;
    private final Type[] types;
    private final ValueReferenceIndex valueReferenceIndex;
    // The length a row must have to hold every field the keys name.
    private final int rowLength;

    private JoinKeys(final Generator[] generators,
                     final Type[] types,
                     final ValueReferenceIndex valueReferenceIndex,
                     final int rowLength) {
        this.generators = generators;
        this.types = types;
        this.valueReferenceIndex = valueReferenceIndex;
        this.rowLength = rowLength;
    }

    /// Compiles the key expressions of one side of a join line.
    ///
    /// @param expressionContext The expression context of the query.
    /// @param expressions       The key expressions, e.g. `lowerCase(${UserId})`.
    /// @param fieldIndex        The positions of the fields in the rows the keys are worked out from.
    ///                          Fields the expressions name are added to it.
    /// @param paramMap          The query's parameters.
    /// @return The compiled keys.
    public static JoinKeys compile(final ExpressionContext expressionContext,
                                   final List<String> expressions,
                                   final FieldIndex fieldIndex,
                                   final Map<String, String> paramMap) {
        final List<Column> columns = new ArrayList<>(expressions.size());
        for (int i = 0; i < expressions.size(); i++) {
            columns.add(Column.builder()
                    .id("key" + i)
                    .name("key" + i)
                    .expression(expressions.get(i))
                    .build());
        }
        final CompiledColumns compiledColumns = CompiledColumns.create(
                expressionContext, columns, fieldIndex, paramMap);
        final CompiledColumn[] compiledColumnArray = compiledColumns.getCompiledColumns();
        final Generator[] generators = new Generator[compiledColumnArray.length];
        final Type[] types = new Type[compiledColumnArray.length];
        for (int i = 0; i < compiledColumnArray.length; i++) {
            final CompiledColumn compiledColumn = compiledColumnArray[i];
            if (compiledColumn.hasAggregate()) {
                throw new IllegalArgumentException("A join key can't use an aggregate function such as count(): "
                                                   + expressions.get(i));
            }
            generators[i] = compiledColumn.getGenerator();
            types[i] = compiledColumn.getStaticType();
        }
        return new JoinKeys(generators, types, compiledColumns.getValueReferenceIndex(), fieldIndex.size());
    }

    /// Refuses the keys of a join line whose sides are of different kinds where both types are known, as a number
    /// and text or a date and a datetime, which never match.
    ///
    /// @param left  The first source's side of the keys.
    /// @param right The joined source's side.
    /// @param keys  The keys of the join line, which name the sides in messages.
    /// @throws IllegalArgumentException If a key's sides are of different kinds.
    public static void checkKinds(final JoinKeys left, final JoinKeys right, final List<JoinKey> keys) {
        for (int i = 0; i < left.types.length && i < right.types.length; i++) {
            final String refusal = GroupValues.joinRefusal(left.types[i], right.types[i]);
            if (refusal != null) {
                final JoinKey key = keys.get(i);
                throw new IllegalArgumentException(refusal + ": " + asWritten(key.getLeft()) + " = "
                                                   + asWritten(key.getRight()));
            }
        }
    }

    /// Gives the kinds of the values of a key, one character for each, as [GroupValues#joinKey] marks them, with
    /// every number as [GroupValues#NUMBER_KEY].
    ///
    /// @param key A key, as [#getKey(Val[])] makes it.
    /// @return The kinds, such as `ns` for a number and then text, or `null` if the key isn't of that form.
    public static String kindsOf(final String key) {
        final StringBuilder kinds = new StringBuilder();
        int pos = 0;
        while (pos < key.length()) {
            final char kind = key.charAt(pos);
            final int colon = key.indexOf(':', pos);
            if (colon < pos + 2) {
                return null;
            }
            final int length;
            try {
                length = Integer.parseInt(key, pos + 1, colon, 10);
            } catch (final NumberFormatException e) {
                return null;
            }
            if (length < 0 || colon + 1 + length > key.length()) {
                return null;
            }
            kinds.append(kind == 'f'
                    ? GroupValues.NUMBER_KEY
                    : kind);
            pos = colon + 1 + length;
        }
        return kinds.toString();
    }

    /// Names the kinds of the values of a key, as a message says them.
    ///
    /// @param kinds The kinds, as [#kindsOf(String)] gives them.
    /// @return The names, as `a number and text`.
    public static String describeKinds(final String kinds) {
        final List<String> names = new ArrayList<>(kinds.length());
        for (int i = 0; i < kinds.length(); i++) {
            names.add(switch (kinds.charAt(i)) {
                case 'n' -> "a number";
                case 's' -> "text";
                case 'b' -> "a boolean";
                case 'd' -> "a date";
                case 't' -> "a datetime";
                case 'u' -> "a duration";
                case 'p' -> "a period";
                case 'i' -> "an IP address";
                case 'j' -> "JSON";
                case 'x' -> "XML";
                case 'l' -> "a list";
                default -> "a value";
            });
        }
        if (names.size() <= 1) {
            return String.join("", names);
        }
        return String.join(", ", names.subList(0, names.size() - 1)) + " and " + names.getLast();
    }

    // An expression as a query writes it, with each field by its name rather than as a reference, ${Name}.
    private static String asWritten(final String expression) {
        return FIELD_REFERENCE.matcher(expression).replaceAll(match -> Matcher.quoteReplacement(match.group(1)));
    }

    /// Works out the key of a row.
    ///
    /// @param row The row's values, at the positions of the field index the keys were compiled with.
    /// @return The key, or `null` if any of its values is null or an error.
    public String getKey(final Val[] row) {
        // A row too short to hold a key field has no value for it.
        final Val[] values = row.length < rowLength
                ? Arrays.copyOf(row, rowLength)
                : row;
        final StoredValues storedValues = valueReferenceIndex.createStoredValues();
        final StringBuilder key = new StringBuilder();
        for (final Generator generator : generators) {
            generator.set(values, storedValues);
            final Val val = generator.eval(storedValues, null);
            final String text = GroupValues.joinKey(val);
            if (text == null) {
                return null;
            }
            // Each value says its kind and length, so no two lists of values make the same key.
            key.append(text);
        }
        return key.toString();
    }
}
