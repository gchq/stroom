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
import stroom.lmdb.segment.Segments;
import stroom.query.api.Column;
import stroom.query.api.DateTimeSettings;
import stroom.query.api.ExpressionItem;
import stroom.query.api.ExpressionOperator;
import stroom.query.api.ExpressionOperator.Op;
import stroom.query.api.ExpressionTerm;
import stroom.query.api.ExpressionUtil;
import stroom.query.api.Format;
import stroom.query.common.v2.ExpressionPredicateFactory;
import stroom.query.common.v2.ExpressionPredicateFactory.ValueFunctionFactories;
import stroom.query.common.v2.ValuesFunctionFactory;
import stroom.query.language.functions.FieldIndex;
import stroom.query.language.functions.Val;
import stroom.query.language.functions.Values;
import stroom.query.language.functions.ValuesConsumer;

import org.lmdbjava.CursorIterable;
import org.lmdbjava.CursorIterable.KeyVal;
import org.lmdbjava.Dbi;
import org.lmdbjava.KeyRange;
import org.lmdbjava.Txn;

import java.lang.foreign.MemorySegment;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;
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
        search(readTxn,
                criteria,
                fieldIndex,
                dateTimeSettings,
                expressionPredicateFactory,
                consumer,
                valuesExtractor,
                dbi,
                null);
    }

    /// Searches a store, looking keys up instead of scanning when the expression allows it.
    ///
    /// @param keyLookup How to make the stored key for a value of the key field, or null to always scan.
    public static void search(final Txn readTxn,
                              final ExpressionCriteria criteria,
                              final FieldIndex fieldIndex,
                              final DateTimeSettings dateTimeSettings,
                              final ExpressionPredicateFactory expressionPredicateFactory,
                              final ValuesConsumer consumer,
                              final ValuesExtractor valuesExtractor,
                              final Dbi dbi,
                              final KeyLookup keyLookup) {
        // Ensure we have fields for all expression criteria.
        final List<String> fields = ExpressionUtil.fields(criteria.getExpression());
        fields.forEach(fieldIndex::create);

        final ValueFunctionFactories<Values> valueFunctionFactories = createValueFunctionFactories(fieldIndex);
        final Optional<Predicate<Values>> optionalPredicate = expressionPredicateFactory
                .createOptional(criteria.getExpression(), valueFunctionFactories, dateTimeSettings);
        final Predicate<Values> predicate = optionalPredicate.orElse(vals -> true);

        final Optional<Set<String>> keyValues = keyLookup == null
                ? Optional.empty()
                : getKeyValues(criteria.getExpression(), keyLookup.keyField(), expressionPredicateFactory,
                        dateTimeSettings);
        if (keyValues.isPresent()) {
            // Every row the expression can match has one of these keys, so get just those rows. The
            // predicate still decides, and the keys are visited in store order, so the results and
            // their order are those of a scan.
            final List<MemorySegment> keys = toSortedKeys(readTxn, keyValues.get(), keyLookup);
            if (keyLookup.isPrefix()) {
                for (final MemorySegment prefix : removeContainedPrefixes(keys)) {
                    searchPrefix(readTxn, dbi, prefix, valuesExtractor, predicate, consumer);
                }
            } else {
                for (final MemorySegment key : keys) {
                    final MemorySegment val = dbi.get(readTxn, key);
                    if (val != null) {
                        final Values vals = valuesExtractor.apply(readTxn, key, val);
                        if (predicate.test(vals)) {
                            consumer.accept(vals.toArray());
                        }
                    }
                }
            }
        } else {
            // TODO : Narrow the scan with ranges for other conditions on the key, e.g. starts with.
            LmdbIteration.forEach(readTxn, dbi, KeyRange.all(), (key, val) -> {
                final Values vals = valuesExtractor.apply(readTxn, key, val);
                if (predicate.test(vals)) {
                    consumer.accept(vals.toArray());
                }
            });
        }
    }

    /// The values the key field must equal for an expression to match, when the expression allows only
    /// those: an `and` with such a term on the key, or an `or` whose every branch has one. A `not` never
    /// narrows.
    ///
    /// @param item                       The expression.
    /// @param keyField                   The name of the key field.
    /// @param expressionPredicateFactory What the expression's predicate is made with.
    /// @param dateTimeSettings           The settings the predicate is made with.
    /// @return The values, which may be none, or empty if the expression can match any key.
    public static Optional<Set<String>> getKeyValues(final ExpressionItem item,
                                                     final String keyField,
                                                     final ExpressionPredicateFactory expressionPredicateFactory,
                                                     final DateTimeSettings dateTimeSettings) {
        if (item == null || !item.enabled()) {
            return Optional.empty();
        }
        if (item instanceof final ExpressionTerm term) {
            if (term.getField() == null || !keyField.equals(term.getField().trim())) {
                return Optional.empty();
            }
            return expressionPredicateFactory.getExactTextValues(term, dateTimeSettings);
        }
        if (item instanceof final ExpressionOperator operator && operator.getChildren() != null) {
            final List<ExpressionItem> children = operator.getChildren().stream()
                    .filter(ExpressionItem::enabled)
                    .toList();
            if (operator.op() == Op.AND) {
                // Any one child that narrows the keys is enough; the rest are left to the predicate.
                for (final ExpressionItem child : children) {
                    final Optional<Set<String>> values = getKeyValues(
                            child, keyField, expressionPredicateFactory, dateTimeSettings);
                    if (values.isPresent()) {
                        return values;
                    }
                }
            } else if (operator.op() == Op.OR && !children.isEmpty()) {
                // Only when every branch narrows the keys.
                final Set<String> union = new HashSet<>();
                for (final ExpressionItem child : children) {
                    final Optional<Set<String>> values = getKeyValues(
                            child, keyField, expressionPredicateFactory, dateTimeSettings);
                    if (values.isEmpty()) {
                        return Optional.empty();
                    }
                    union.addAll(values.get());
                }
                return Optional.of(union);
            }
        }
        return Optional.empty();
    }

    private static void searchPrefix(final Txn readTxn,
                                     final Dbi dbi,
                                     final MemorySegment prefix,
                                     final ValuesExtractor valuesExtractor,
                                     final Predicate<Values> predicate,
                                     final ValuesConsumer consumer) {
        try (final CursorIterable iterable = dbi.iterate(readTxn, KeyRange.prefix(prefix))) {
            for (final KeyVal entry : iterable) {
                final Values vals = valuesExtractor.apply(readTxn, entry.key(), entry.val());
                if (predicate.test(vals)) {
                    consumer.accept(vals.toArray());
                }
            }
        }
    }

    /// Sorted prefixes, without those that start with an earlier one, whose keys that one's range
    /// already holds, so the ranges neither overlap nor visit a row twice.
    private static List<MemorySegment> removeContainedPrefixes(final List<MemorySegment> sortedPrefixes) {
        final List<MemorySegment> prefixes = new ArrayList<>(sortedPrefixes.size());
        for (final MemorySegment prefix : sortedPrefixes) {
            if (prefixes.isEmpty() || !Segments.startsWith(prefix, prefixes.getLast())) {
                prefixes.add(prefix);
            }
        }
        return prefixes;
    }

    private static List<MemorySegment> toSortedKeys(final Txn readTxn,
                                                    final Set<String> keyValues,
                                                    final KeyLookup keyLookup) {
        final List<MemorySegment> keys = new ArrayList<>(keyValues.size());
        for (final String keyValue : keyValues) {
            keyLookup.toKey(readTxn, keyValue).ifPresent(keys::add);
        }
        keys.sort(Segments::compare);
        final List<MemorySegment> distinct = new ArrayList<>(keys.size());
        for (final MemorySegment key : keys) {
            if (distinct.isEmpty() || Segments.compare(distinct.getLast(), key) != 0) {
                distinct.add(key);
            }
        }
        return distinct;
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

    /// Makes the stored key for a value of a store's key field, so a search can look the key up.
    public interface KeyLookup {

        /// @return The name of the key field.
        String keyField();

        /// @param readTxn  The transaction.
        /// @param keyValue A value of the key field.
        /// @return The stored key, or with [#isPrefix()] the start of every stored key, for this
        /// value, valid after the call returns, or empty if no stored key can have this value.
        Optional<MemorySegment> toKey(Txn readTxn, String keyValue);

        /// @return True if [#toKey] gives the start of each stored key for a value, as in a store that
        /// holds a key at many times, and false if it gives the whole key.
        default boolean isPrefix() {
            return false;
        }
    }
}
