/*
 * Copyright 2019 Crown Copyright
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

package stroom.db.util;

import stroom.query.api.ExpressionItem;
import stroom.query.api.ExpressionTerm;
import stroom.query.api.datasource.QueryField;
import stroom.util.shared.NullSafe;

import org.jooq.Condition;
import org.jooq.Field;

import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.function.Function;
import java.util.stream.Collectors;

public class ExpressionMapper implements Function<ExpressionItem, Condition> {

    private final CommonExpressionMapper expressionMapper;
    private final TermHandlerFactory termHandlerFactory;

    ExpressionMapper(final TermHandlerFactory termHandlerFactory,
                     final Function<ExpressionItem, Condition> delegateItemHandler) {
        expressionMapper = new CommonExpressionMapper(delegateItemHandler);
        this.termHandlerFactory = termHandlerFactory;
    }

    public void addHandler(final QueryField dataSourceField,
                           final Function<ExpressionTerm, Condition> handler) {
        expressionMapper.addHandler(dataSourceField, handler);
    }

    /**
     * Uses UUID for any {@link stroom.query.api.datasource.DocRefField}s
     */
    public <T> ExpressionMapper map(final QueryField dataSourceField,
                                    final Field<T> field,
                                    final Converter<T> converter) {
        addHandler(dataSourceField, termHandlerFactory.create(
                dataSourceField,
                field,
                MultiConverter.wrapConverter(converter)));
        return this;
    }

    /// Maps a field to a column, by a converter that may not be exact, as one that ignores case, and one that is
    /// exact, for the values of a typed term.
    ///
    /// @param dataSourceField The field.
    /// @param field           The column.
    /// @param converter       What gives the value of the column for a value of an untyped term.
    /// @param exactConverter  What gives the value of the column for exactly the value of a typed term, giving
    ///                        null for a value that has none.
    /// @param <T>             The type of the column.
    /// @return This mapper.
    public <T> ExpressionMapper map(final QueryField dataSourceField,
                                    final Field<T> field,
                                    final Converter<T> converter,
                                    final Converter<T> exactConverter) {
        addHandler(dataSourceField, termHandlerFactory.create(
                dataSourceField,
                field,
                MultiConverter.wrapConverter(converter, exactConverter)));
        return this;
    }

    /**
     * Uses UUID or name for any {@link stroom.query.api.datasource.DocRefField}s depending on useName
     */
    public <T> ExpressionMapper map(final QueryField dataSourceField,
                                    final Field<T> field,
                                    final Converter<T> converter,
                                    final boolean useName) {
        addHandler(dataSourceField, termHandlerFactory.create(
                dataSourceField,
                field,
                MultiConverter.wrapConverter(converter),
                useName));
        return this;
    }

    /**
     * Uses UUID for any {@link stroom.query.api.datasource.DocRefField}s
     */
    public <T> ExpressionMapper multiMap(final QueryField dataSourceField,
                                         final Field<T> field,
                                         final MultiConverter<T> converter) {
        addHandler(dataSourceField, termHandlerFactory.create(
                dataSourceField,
                field,
                converter));
        return this;
    }

    /**
     * Uses UUID or name for any {@link stroom.query.api.datasource.DocRefField}s depending on useName
     */
    public <T> ExpressionMapper multiMap(final QueryField dataSourceField,
                                         final Field<T> field,
                                         final MultiConverter<T> converter,
                                         final boolean useName) {
        addHandler(dataSourceField, termHandlerFactory.create(
                dataSourceField,
                field,
                converter,
                useName));
        return this;
    }

    public void ignoreField(final QueryField dataSourceField) {
        expressionMapper.ignoreField(dataSourceField);
    }

    @Override
    public Condition apply(final ExpressionItem expressionItem) {
        return expressionMapper.apply(expressionItem);
    }

    /// Converts a quick filter's expression into a condition, comparing text as a quick filter does: ignoring case
    /// and not accents, as Stroom does where it filters a list, whatever the column's collation.
    ///
    /// @param expressionItem The expression that the quick filter is read as, with any of the screen's own terms.
    /// @return The condition.
    public Condition applyQuickFilter(final ExpressionItem expressionItem) {
        return expressionMapper.applyQuickFilter(expressionItem);
    }


    // ~~~~~~~~~~~~~~~~~~~~~~~~~~~~~~~~~~~~~~~~~~~~~~~~~~~~~~~~~~~~~~~~~~~~~~~~~~~~~~~~


    public interface Converter<T> {

        T apply(String value);
    }


    // ~~~~~~~~~~~~~~~~~~~~~~~~~~~~~~~~~~~~~~~~~~~~~~~~~~~~~~~~~~~~~~~~~~~~~~~~~~~~~~~~


    public interface MultiConverter<T> {

        /**
         * Converts each input value into 0-many output values, combining all the output lists
         * into a single list.
         */
        List<T> apply(final List<String> values);

        /// Converts the values of a typed term, which are compared exactly: with case and accents, and with a `*` as
        /// itself. By default, the values that [#apply(List)] gives, as they are exact for a number, or are text that
        /// the database compares exactly. A converter that ignores case or reads wildcards gives its own.
        ///
        /// @param values The values of the term.
        /// @return The values of the column.
        default List<T> applyExactly(final List<String> values) {
            return apply(values);
        }

        /// Makes a converter that looks names up, as a feed's by its name, giving each name it finds with its value.
        /// The lookup may ignore case or read wildcards for an untyped term; a typed term keeps only the names that
        /// are exactly its values.
        ///
        /// @param lookup What gives the names that it finds for some names, each with its value.
        /// @param <T>    The type of the column.
        /// @return The converter.
        static <T> MultiConverter<T> byName(final Function<List<String>, List<Map.Entry<String, T>>> lookup) {
            return byName(values -> lookup.apply(values).stream().map(Map.Entry::getValue).toList(), lookup);
        }

        /// Makes a converter that gives the values of an untyped term as it did, as from a cache, and looks the
        /// names of a typed term up by what gives the names as they are stored, keeping only those that are exactly
        /// its values.
        ///
        /// @param converter   What gives the values of the column for the values of an untyped term.
        /// @param exactLookup What gives the names, as they are stored, that it finds for some names, each with its
        ///                    value.
        /// @param <T>         The type of the column.
        /// @return The converter.
        static <T> MultiConverter<T> byName(final Function<List<String>, List<T>> converter,
                                            final Function<List<String>, List<Map.Entry<String, T>>> exactLookup) {
            return new MultiConverter<>() {
                @Override
                public List<T> apply(final List<String> values) {
                    if (NullSafe.isEmptyCollection(values)) {
                        return Collections.emptyList();
                    }
                    return converter.apply(values);
                }

                @Override
                public List<T> applyExactly(final List<String> values) {
                    if (NullSafe.isEmptyCollection(values)) {
                        return Collections.emptyList();
                    }
                    final Set<String> names = values.stream().filter(Objects::nonNull).collect(Collectors.toSet());
                    return exactLookup.apply(values)
                            .stream()
                            .filter(entry -> names.contains(entry.getKey()))
                            .map(Map.Entry::getValue)
                            .toList();
                }
            };
        }

        /**
         * Wraps a one to many function inside a {@link MultiConverter}. converter will be called once for each
         * value passed to {@link MultiConverter} so don't use this if converter is backed by SQL calls, instead
         * implement {@link MultiConverter} yourself.
         */
        static <T> MultiConverter<T> wrapSingleInputConverter(final Function<String, List<T>> converter) {
            return values -> {
                if (NullSafe.isEmptyCollection(values)) {
                    return Collections.emptyList();
                } else {
                    // Call the converter for each
                    return values.stream()
                            .filter(val -> !NullSafe.isBlankString(val))
                            .flatMap(val -> converter.apply(val).stream())
                            .toList();
                }
            };
        }

        /**
         * Wraps a one to one {@link Converter} function inside a {@link MultiConverter}.
         */
        static <T> MultiConverter<T> wrapConverter(final Converter<T> converter) {
            return wrapConverter(converter, converter);
        }

        /// Wraps a one to one [Converter] inside a [MultiConverter], with another for the values of a typed term,
        /// which are exact, so an empty one is kept.
        ///
        /// @param converter      What gives the value of the column for a value of an untyped term.
        /// @param exactConverter What gives it for exactly the value of a typed term, giving null for a value that
        ///                       has none.
        /// @param <T>            The type of the column.
        /// @return The converter.
        static <T> MultiConverter<T> wrapConverter(final Converter<T> converter, final Converter<T> exactConverter) {
            return new MultiConverter<>() {
                @Override
                public List<T> apply(final List<String> values) {
                    if (NullSafe.isEmptyCollection(values)) {
                        return Collections.emptyList();
                    }
                    return values.stream()
                            .filter(val -> !NullSafe.isBlankString(val))
                            .map(converter::apply)
                            .filter(Objects::nonNull) // Null items would NPE on Collectors.toList
                            .toList();
                }

                @Override
                public List<T> applyExactly(final List<String> values) {
                    if (NullSafe.isEmptyCollection(values)) {
                        return Collections.emptyList();
                    }
                    return values.stream()
                            .filter(Objects::nonNull)
                            .map(exactConverter::apply)
                            .filter(Objects::nonNull)
                            .toList();
                }
            };
        }
    }
}
