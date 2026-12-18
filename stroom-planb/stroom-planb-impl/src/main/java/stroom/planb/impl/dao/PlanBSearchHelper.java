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

package stroom.planb.impl.dao;

import stroom.entity.shared.ExpressionCriteria;
import stroom.lmdb.LmdbIteration;
import stroom.query.api.Column;
import stroom.query.api.DateTimeSettings;
import stroom.query.api.ExpressionUtil;
import stroom.query.api.Format;
import stroom.query.common.v2.ExpressionPredicateFactory;
import stroom.query.common.v2.ExpressionPredicateFactory.ValueFunctionFactories;
import stroom.query.common.v2.ValuesFunctionFactory;
import stroom.query.language.functions.FieldIndex;
import stroom.query.language.functions.Val;
import stroom.query.language.functions.Values;
import stroom.query.language.functions.ValuesConsumer;

import org.lmdbjava.Dbi;
import org.lmdbjava.KeyRange;
import org.lmdbjava.Txn;

import java.lang.foreign.MemorySegment;
import java.util.List;
import java.util.Optional;
import java.util.function.Function;
import java.util.function.Predicate;

public class PlanBSearchHelper {

    public static void search(final Txn readTxn,
                              final ExpressionCriteria criteria,
                              final FieldIndex fieldIndex,
                              final DateTimeSettings dateTimeSettings,
                              final ExpressionPredicateFactory expressionPredicateFactory,
                              final ValuesConsumer consumer,
                              final ValuesExtractor valuesExtractor,
                              final Dbi dbi) {
        // Ensure we have fields for all expression criteria.
        final List<String> fields = ExpressionUtil.fields(criteria.getExpression());
        fields.forEach(fieldIndex::create);

        final ValueFunctionFactories<Values> valueFunctionFactories = createValueFunctionFactories(fieldIndex);
        final Optional<Predicate<Values>> optionalPredicate = expressionPredicateFactory
                .createOptional(criteria.getExpression(), valueFunctionFactories, dateTimeSettings);
        final Predicate<Values> predicate = optionalPredicate.orElse(vals -> true);

        // TODO : It would be faster if we limit the iteration to keys based on the criteria.
        LmdbIteration.forEach(readTxn, dbi, KeyRange.all(), (key, val) -> {
            final Values vals = valuesExtractor.apply(readTxn, key, val);
            if (predicate.test(vals)) {
                consumer.accept(vals.toArray());
            }
        });
    }

    public static ValueFunctionFactories<Values> createValueFunctionFactories(final FieldIndex fieldIndex) {
        return fieldName -> {
            final Integer index = fieldIndex.getPos(fieldName);
            if (index == null) {
                throw new RuntimeException("Unexpected field: " + fieldName);
            }
            return new ValuesFunctionFactory(Column.builder().format(Format.TEXT).build(), index);
        };
    }

    public record Context(Txn readTxn, MemorySegment key, MemorySegment val) {

    }

    public static class LazyKV<K, V> {

        private final Context context;
        private final Function<Context, K> keyFunction;
        private final Function<Context, V> valFunction;
        private K key;
        private V val;

        public LazyKV(final Context context,
                      final Function<Context, K> keyFunction,
                      final Function<Context, V> valFunction) {
            this.context = context;
            this.keyFunction = keyFunction;
            this.valFunction = valFunction;
        }

        public K getKey() {
            if (key == null) {
                key = keyFunction.apply(context);
            }
            return key;
        }

        public V getValue() {
            if (val == null) {
                val = valFunction.apply(context);
            }
            return val;
        }
    }

    public interface Converter<K, V> {

        Val convert(LazyKV<K, V> lazyKV);
    }

    /// The values of one row, each converted from the key and value only when first asked for, so a
    /// predicate decodes just the fields it tests and rows it rejects cost no more. The converters read
    /// LMDB's memory, so use these only inside the row's callback: call [#toArray()] there to keep them.
    ///
    /// @param <K> The key type.
    /// @param <V> The value type.
    public static final class LazyValues<K, V> implements Values {

        private final LazyKV<K, V> lazyKV;
        private final Converter<K, V>[] converters;
        private final Val[] values;

        /// @param lazyKV     The row.
        /// @param converters One converter for each field, in field index order.
        public LazyValues(final LazyKV<K, V> lazyKV, final Converter<K, V>[] converters) {
            this.lazyKV = lazyKV;
            this.converters = converters;
            this.values = new Val[converters.length];
        }

        @Override
        public Val getValue(final int index) {
            Val val = values[index];
            if (val == null) {
                val = converters[index].convert(lazyKV);
                values[index] = val;
            }
            return val;
        }

        @Override
        public int size() {
            return values.length;
        }

        /// @return Every field's value, converting those not yet asked for. The array is this
        /// object's own.
        @Override
        public Val[] toArray() {
            for (int i = 0; i < values.length; i++) {
                getValue(i);
            }
            return values;
        }
    }

    public interface ValuesExtractor {

        Values apply(Txn readTxn, MemorySegment key, MemorySegment value);
    }
}
