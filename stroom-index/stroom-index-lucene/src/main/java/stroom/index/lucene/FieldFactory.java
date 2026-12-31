/*
 * Copyright 2016 Crown Copyright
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

package stroom.index.lucene;

import stroom.index.shared.LuceneIndexField;
import stroom.query.api.datasource.FieldType;
import stroom.query.api.datasource.IndexField;
import stroom.query.common.v2.TypedFieldKeys;
import stroom.query.language.functions.Millis;
import stroom.query.language.functions.Val;
import stroom.query.language.functions.ValBoolean;
import stroom.query.language.functions.ValDateTime;
import stroom.query.language.functions.ValDouble;
import stroom.query.language.functions.ValFloat;
import stroom.query.language.functions.ValInteger;
import stroom.query.language.functions.ValLong;
import stroom.query.language.functions.ValNull;
import stroom.query.language.functions.ValString;
import stroom.query.language.types.FieldValueReader;
import stroom.search.extraction.FieldValue;
import stroom.util.shared.NullSafe;

import org.apache.lucene.document.DoubleField;
import org.apache.lucene.document.Field;
import org.apache.lucene.document.Field.Store;
import org.apache.lucene.document.FloatField;
import org.apache.lucene.document.InetAddressPoint;
import org.apache.lucene.document.IntField;
import org.apache.lucene.document.LongField;
import org.apache.lucene.document.StoredField;
import org.apache.lucene.index.IndexableField;
import org.apache.lucene.util.BytesRef;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.net.InetAddress;
import java.net.UnknownHostException;
import java.util.Arrays;
import java.util.Collection;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.ConcurrentHashMap;

public class FieldFactory {

    private static final Logger LOGGER = LoggerFactory.getLogger(FieldFactory.class);

    private final DenseVectorFieldCreatorFactory denseVectorFieldCreatorFactory;
    private final Map<IndexField, DenseVectorFieldCreator> denseVectorFieldCreatorMap = new ConcurrentHashMap<>();

    public FieldFactory() {
        this.denseVectorFieldCreatorFactory = null;
    }

    public FieldFactory(final DenseVectorFieldCreatorFactory denseVectorFieldCreatorFactory) {
        this.denseVectorFieldCreatorFactory = denseVectorFieldCreatorFactory;
    }

    private Collection<Field> createLong(final LuceneIndexField indexField, final long value) {
        return Collections.singleton(new LongField(indexField.getFldName(),
                value,
                indexField.isStored()
                        ? Store.YES
                        : Store.NO));
    }

    private Collection<Field> createDouble(final LuceneIndexField indexField, final double value) {
        return Collections.singleton(new DoubleField(indexField.getFldName(),
                value,
                indexField.isStored()
                        ? Store.YES
                        : Store.NO));
    }

    private Collection<Field> createInt(final LuceneIndexField indexField, final int value) {
        return Collections.singleton(new IntField(indexField.getFldName(),
                value,
                indexField.isStored()
                        ? Store.YES
                        : Store.NO));
    }

    private Collection<Field> createFloat(final LuceneIndexField indexField, final float value) {
        return Collections.singleton(new FloatField(indexField.getFldName(),
                value,
                indexField.isStored()
                        ? Store.YES
                        : Store.NO));
    }

    // An address is found by its point, and stored as its bytes.
    private Collection<Field> createIp(final LuceneIndexField indexField, final byte[] key) {
        final InetAddressPoint point = new InetAddressPoint(indexField.getFldName(), toAddress(key));
        return indexField.isStored()
                ? List.of(point, new StoredField(indexField.getFldName(), key))
                : List.of(point);
    }

    // A decimal is found by its nearest double, and stored as its exact text.
    private Collection<Field> createDecimal(final LuceneIndexField indexField,
                                            final double key,
                                            final String text) {
        final DoubleField point = new DoubleField(indexField.getFldName(), key, Store.NO);
        return indexField.isStored()
                ? List.of(point, new StoredField(indexField.getFldName(), text))
                : List.of(point);
    }

    private static InetAddress toAddress(final byte[] key) {
        try {
            return InetAddress.getByAddress(key);
        } catch (final UnknownHostException e) {
            throw new IllegalArgumentException(e.getMessage(), e);
        }
    }

    private Collection<Field> create(final LuceneIndexField indexField, final String value) {
        return Collections.singleton(new Field(indexField.getFldName(), value, FieldTypeFactory.create(indexField)));
    }

    /// Creates the fields of a value for an index of one event in memory, which only narrows what Stroom then
    /// checks, and is not a store. They are those of [#create(FieldValue)], except that a duration that is longer
    /// than an index holds is held at the limit of the keys, so that the event is still found by a term that it
    /// meets.
    ///
    /// @param fieldValue The value, of its field.
    /// @return The fields, which are none if the value can't be held as the type of its field.
    public Collection<Field> createForMemoryIndex(final FieldValue fieldValue) {
        if (fieldValue.field().getFldType() == FieldType.DURATION) {
            return NullSafe.getOrElse(TypedFieldKeys.durationOrderKey(fieldValue.value()),
                    nanos -> createLong(LuceneIndexField.fromIndexField(fieldValue.field()), nanos),
                    Collections.emptyList());
        }
        return create(fieldValue);
    }

    public Collection<Field> create(final FieldValue fieldValue) {
        final IndexField indexField = fieldValue.field();
        final LuceneIndexField luceneIndexField = LuceneIndexField
                .fromIndexField(indexField);

        final Val value = fieldValue.value();

        Collection<org.apache.lucene.document.Field> fields = Collections.emptyList();
        switch (indexField.getFldType()) {
            case LONG, ID, DATE -> {
                try {
                    fields = createLong(luceneIndexField, Millis.cutOff(value));
                } catch (final Exception e) {
                    LOGGER.trace(e.getMessage(), e);
                }
            }
            // TODO : We are indexing boolean as String, not sure this is right.
            case BOOLEAN -> { // Brace to keep CheckStyle happy
                fields = create(luceneIndexField, value.toString());
            }
            case INTEGER -> {
                try {
                    fields = createInt(luceneIndexField, value.toInteger());
                } catch (final Exception e) {
                    LOGGER.trace(e.getMessage(), e);
                }
            }
            case FLOAT -> {
                try {
                    fields = createFloat(luceneIndexField, value.toDouble().floatValue());
                } catch (final Exception e) {
                    LOGGER.trace(e.getMessage(), e);
                }
            }
            case DOUBLE -> {
                try {
                    fields = createDouble(luceneIndexField, value.toDouble());
                } catch (final Exception e) {
                    LOGGER.trace(e.getMessage(), e);
                }
            }
            case TEXT -> fields = create(luceneIndexField, value.toString());
            case DURATION -> fields = NullSafe.getOrElse(TypedFieldKeys.durationKey(value),
                    nanos -> createLong(luceneIndexField, nanos),
                    Collections.emptyList());
            case DAY -> fields = NullSafe.getOrElse(TypedFieldKeys.dayKey(value),
                    epochDay -> createInt(luceneIndexField, epochDay),
                    Collections.emptyList());
            case IPV4_ADDRESS -> fields = NullSafe.getOrElse(TypedFieldKeys.ipKey(value),
                    key -> createIp(luceneIndexField, key),
                    Collections.emptyList());
            case DECIMAL -> fields = NullSafe.getOrElse(TypedFieldKeys.decimalKey(value),
                    key -> createDecimal(luceneIndexField, key, value.toString()),
                    Collections.emptyList());
            case DENSE_VECTOR -> {
                if (denseVectorFieldCreatorFactory != null) {
                    final DenseVectorFieldCreator denseVectorFieldCreator =
                            denseVectorFieldCreatorMap.computeIfAbsent(indexField,
                                    denseVectorFieldCreatorFactory::create);
                    fields = denseVectorFieldCreator.getFields(fieldValue.value().toString());
                }
            }
        }

        return fields;
    }

    public Val convertValue(final IndexField indexField, final IndexableField indexableField) {
        switch (indexField.getFldType()) {
            case LONG, ID -> {
                final long val = indexableField.numericValue().longValue();
                return ValLong.create(val);
            }
            case BOOLEAN -> {
                // TODO : We are indexing boolean as String, not sure this is right.
                final boolean val = Boolean.parseBoolean(indexableField.stringValue());
                return ValBoolean.create(val);
            }
            case INTEGER -> {
                final int val = indexableField.numericValue().intValue();
                return ValInteger.create(val);
            }
            case FLOAT -> {
                final float val = indexableField.numericValue().floatValue();
                return ValFloat.create(val);
            }
            case DOUBLE -> {
                final double val = indexableField.numericValue().doubleValue();
                return ValDouble.create(val);
            }
            case DATE -> {
                final long val = indexableField.numericValue().longValue();
                return ValDateTime.ofStored(val);
            }
            case TEXT -> {
                return ValString.create(indexableField.stringValue());
            }
            case DURATION -> {
                return TypedFieldKeys.durationOf(indexableField.numericValue().longValue());
            }
            case DAY -> {
                return TypedFieldKeys.dayOf(indexableField.numericValue().intValue());
            }
            case IPV4_ADDRESS -> {
                final BytesRef bytes = indexableField.binaryValue();
                return TypedFieldKeys.ipOf(Arrays.copyOfRange(bytes.bytes, bytes.offset, bytes.offset + bytes.length));
            }
            case DECIMAL -> {
                return Objects.requireNonNullElse(
                        FieldValueReader.read(FieldType.DECIMAL, indexableField.stringValue()),
                        ValNull.INSTANCE);
            }
        }
        return ValString.create(indexableField.stringValue());
    }
}
