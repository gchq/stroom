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

package stroom.index.lucene553;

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

import org.apache.lucene553.document.DoubleField;
import org.apache.lucene553.document.Field;
import org.apache.lucene553.document.FloatField;
import org.apache.lucene553.document.IntField;
import org.apache.lucene553.document.LongField;
import org.apache.lucene553.document.StoredField;
import org.apache.lucene553.index.IndexableField;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.List;
import java.util.Objects;

class FieldFactory {

    private static final Logger LOGGER = LoggerFactory.getLogger(FieldFactory.class);

    public static LongField createLong(final LuceneIndexField indexField, final long initialValue) {
        return new LongField(indexField.getFldName(), initialValue, FieldTypeFactory.create(indexField));
    }

    public static DoubleField createDouble(final LuceneIndexField indexField, final double initialValue) {
        return new DoubleField(indexField.getFldName(), initialValue, FieldTypeFactory.create(indexField));
    }

    public static IntField createInt(final LuceneIndexField indexField, final int initialValue) {
        return new IntField(indexField.getFldName(), initialValue, FieldTypeFactory.create(indexField));
    }

    public static FloatField createFloat(final LuceneIndexField indexField, final float initialValue) {
        return new FloatField(indexField.getFldName(), initialValue, FieldTypeFactory.create(indexField));
    }

    public static Field create(final LuceneIndexField indexField, final String initialValue) {
        return new Field(indexField.getFldName(), initialValue, FieldTypeFactory.create(indexField));
    }

    /// Creates the fields of a value for an index of one event in memory, which is not a store. They are those of
    /// [#create(FieldValue)], except that a duration that is longer than an index holds is held at the limit of
    /// the keys, so that the event is still found by a term that it meets.
    ///
    /// @param fieldValue The value, of its field.
    /// @return The fields, which are none if the value can't be held as the type of its field.
    public static List<Field> createForMemoryIndex(final FieldValue fieldValue) {
        if (fieldValue.field().getFldType() == FieldType.DURATION) {
            final Long nanos = TypedFieldKeys.durationOrderKey(fieldValue.value());
            return nanos == null
                    ? List.of()
                    : List.of(createLong(LuceneIndexField.fromIndexField(fieldValue.field()), nanos));
        }
        return create(fieldValue);
    }

    /// Creates the fields that index and store a value.
    ///
    /// @param fieldValue The value, of its field.
    /// @return The fields, which are none if the value can't be held as the type of its field.
    public static List<Field> create(final FieldValue fieldValue) {
        final IndexField indexField = fieldValue.field();
        final LuceneIndexField luceneIndexField = LuceneIndexField
                .fromIndexField(indexField);

        final Val value = fieldValue.value();

        org.apache.lucene553.document.Field field = null;
        switch (indexField.getFldType()) {
            case LONG, ID -> {
                try {
                    field = FieldFactory.createLong(luceneIndexField, value.toLong());
                } catch (final Exception e) {
                    LOGGER.trace(e.getMessage(), e);
                }
            }
            case BOOLEAN -> {
                // TODo : We are indexing boolean as String, not sure this is right.
                field = FieldFactory.create(luceneIndexField, value.toString());
            }
            case INTEGER -> {
                try {
                    field = FieldFactory.createInt(luceneIndexField, value.toInteger());
                } catch (final Exception e) {
                    LOGGER.trace(e.getMessage(), e);
                }
            }
            case FLOAT -> {
                try {
                    field = FieldFactory.createFloat(luceneIndexField, value.toDouble().floatValue());
                } catch (final Exception e) {
                    LOGGER.trace(e.getMessage(), e);
                }
            }
            case DOUBLE -> {
                try {
                    field = FieldFactory.createDouble(luceneIndexField, value.toDouble());
                } catch (final Exception e) {
                    LOGGER.trace(e.getMessage(), e);
                }
            }
            case DATE -> {
                try {
                    field = FieldFactory.createLong(luceneIndexField, Millis.cutOff(value));
                } catch (final RuntimeException e) {
                    LOGGER.trace(e.getMessage(), e);
                }
            }
            case TEXT -> {
                field = FieldFactory.create(luceneIndexField, value.toString());
            }
            case DURATION -> field = NullSafe.get(TypedFieldKeys.durationKey(value),
                    nanos -> FieldFactory.createLong(luceneIndexField, nanos));
            case DAY -> field = NullSafe.get(TypedFieldKeys.dayKey(value),
                    epochDay -> FieldFactory.createInt(luceneIndexField, epochDay));
            case IPV4_ADDRESS -> field = NullSafe.get(TypedFieldKeys.ipKey(value),
                    key -> FieldFactory.create(luceneIndexField, TypedFieldKeys.toHex(key)));
            case DECIMAL -> {
                final Double key = TypedFieldKeys.decimalKey(value);
                if (key != null) {
                    final Field point = FieldFactory.createDouble(luceneIndexField, key);
                    return luceneIndexField.isStored()
                            ? List.of(point, new StoredField(luceneIndexField.getFldName(), value.toString()))
                            : List.of(point);
                }
            }
        }

        return field == null
                ? List.of()
                : List.of(field);
    }

    public static Val convertValue(final IndexField indexField, final IndexableField indexableField) {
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
                return TypedFieldKeys.ipOf(TypedFieldKeys.fromHex(indexableField.stringValue()));
            }
            case DECIMAL -> {
                return Objects.requireNonNullElse(
                        FieldValueReader.read(stroom.query.api.datasource.FieldType.DECIMAL,
                                indexableField.stringValue()),
                        ValNull.INSTANCE);
            }
        }
        return ValString.create(indexableField.stringValue());
    }
}
