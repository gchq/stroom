/*
 * Copyright 2025 Crown Copyright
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

import stroom.query.api.datasource.FieldType;
import stroom.query.common.v2.ExpressionPredicateFactory.ValueFunctionFactories;
import stroom.query.common.v2.ExpressionPredicateFactory.ValueFunctionFactory;
import stroom.util.date.DateUtil;
import stroom.util.shared.NullSafe;
import stroom.util.shared.filter.FilterFieldDefinition;

import java.math.BigDecimal;
import java.util.Collection;
import java.util.HashMap;
import java.util.Map;
import java.util.Objects;
import java.util.function.Function;

public class ValueFunctionFactoriesImpl<T> implements ValueFunctionFactories<T> {

    private final Map<String, ValueFunctionFactory<T>> map = new HashMap<>();

    @Override
    public ValueFunctionFactory<T> get(final String fieldName) {
        return map.get(fieldName);
    }

    public ValueFunctionFactoriesImpl<T> put(final String name,
                                             final ValueFunctionFactory<T> valueFunctionFactory) {
        map.put(name, valueFunctionFactory);
        return this;
    }

    /// Puts a field whose value is text.
    ///
    /// @param name     The name of the field.
    /// @param function Gives the text of a thing, or null where it has none.
    /// @return This.
    public ValueFunctionFactoriesImpl<T> putText(final String name,
                                                 final Function<T, String> function) {
        map.put(name, new TextValueFunctionFactory<>(function));
        return this;
    }

    /// Puts a field that has several texts, such as the tags of a document, which a term matches where it matches
    /// any of them.
    ///
    /// @param name     The name of the field.
    /// @param function Gives the texts of a thing, which may be none.
    /// @return This.
    public ValueFunctionFactoriesImpl<T> putTexts(final String name,
                                                  final Function<T, Collection<String>> function) {
        map.put(name, new TextsValueFunctionFactory<>(function));
        return this;
    }

    public ValueFunctionFactoriesImpl<T> put(final FilterFieldDefinition fieldDefinition,
                                             final ValueFunctionFactory<T> valueFunctionFactory) {
        map.put(fieldDefinition.getFilterQualifier(), valueFunctionFactory);
        return this;
    }

    public ValueFunctionFactoriesImpl<T> put(final FilterFieldDefinition fieldDefinition,
                                             final Function<T, String> function) {
        map.put(fieldDefinition.getFilterQualifier(), new TextValueFunctionFactory<>(function));
        return this;
    }

    private static class TextValueFunctionFactory<T> implements ValueFunctionFactory<T> {

        private final Function<T, String> fieldExtractor;

        public TextValueFunctionFactory(final Function<T, String> fieldExtractor) {
            this.fieldExtractor = fieldExtractor;
        }

        @Override
        public Function<T, Boolean> createNullCheck() {
            return t -> Objects.isNull(fieldExtractor.apply(t));
        }

        @Override
        public Function<T, String> createStringExtractor() {
            return t -> fieldExtractor.apply(t);
        }

        @Override
        public Function<T, Long> createDateExtractor() {
            return t -> {
                final String string = fieldExtractor.apply(t);
                if (string == null) {
                    return null;
                }
                return DateUtil.parseNormalDateTimeString(string);
            };
        }

        @Override
        public Function<T, Double> createNumberExtractor() {
            return t -> {
                final String string = fieldExtractor.apply(t);
                if (string == null) {
                    return null;
                }
                try {
                    return new BigDecimal(string).doubleValue();
                } catch (final RuntimeException e) {
                    return null;
                }
            };
        }

        @Override
        public FieldType getFieldType() {
            return FieldType.TEXT;
        }
    }


    // A field of several texts, whose text, where a term doesn't match each, is them all with a space between them
    private static final class TextsValueFunctionFactory<T>
            extends TextValueFunctionFactory<T>
            implements ExpressionPredicateFactory.MultiValueFunctionFactory<T> {

        private final Function<T, Collection<String>> valuesExtractor;

        private TextsValueFunctionFactory(final Function<T, Collection<String>> valuesExtractor) {
            super(t -> {
                final Collection<String> values = valuesExtractor.apply(t);
                return NullSafe.isEmptyCollection(values)
                        ? null
                        : String.join(" ", values);
            });
            this.valuesExtractor = valuesExtractor;
        }

        @Override
        public Function<T, Collection<String>> createValuesExtractor() {
            return t -> NullSafe.collection(valuesExtractor.apply(t));
        }
    }
}
