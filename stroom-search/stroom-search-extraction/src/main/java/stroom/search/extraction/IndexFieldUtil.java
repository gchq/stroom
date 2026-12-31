/*
 * Copyright 2024 Crown Copyright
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

package stroom.search.extraction;

import stroom.query.api.datasource.IndexField;
import stroom.query.common.v2.TypedFieldKeys;
import stroom.query.language.functions.Val;
import stroom.query.language.functions.ValBoolean;
import stroom.query.language.functions.ValDateTime;
import stroom.query.language.functions.ValDouble;
import stroom.query.language.functions.ValDuration;
import stroom.query.language.functions.ValFloat;
import stroom.query.language.functions.ValInteger;
import stroom.query.language.functions.ValLong;
import stroom.query.language.functions.ValString;
import stroom.query.language.types.FieldValueReader;
import stroom.util.date.DateUtil;

public class IndexFieldUtil {

    public static Val convertValue(final IndexField indexField, final String value) {
        switch (indexField.getFldType()) {
            case LONG, ID -> {
                final long val = Long.parseLong(value);
                return ValLong.create(val);
            }
            case BOOLEAN -> {
                final boolean val = Boolean.parseBoolean(value);
                return ValBoolean.create(val);
            }
            case INTEGER -> {
                final int val = Integer.parseInt(value);
                return ValInteger.create(val);
            }
            case FLOAT -> {
                final float val = Float.parseFloat(value);
                return ValFloat.create(val);
            }
            case DOUBLE -> {
                final double val = Double.parseDouble(value);
                return ValDouble.create(val);
            }
            case DATE -> {
                final long val = DateUtil.parseNormalDateTimeString(value);
                return ValDateTime.ofStored(val);
            }
            case TEXT, DENSE_VECTOR -> {
                return ValString.create(value);
            }
            case IPV4_ADDRESS, DURATION, DECIMAL, DAY -> {
                // Text that can't be read is an error, as it is for the other types, so a pipeline reports it.
                final Val val = FieldValueReader.read(indexField.getFldType(), value);
                if (val == null && value != null) {
                    throw new IllegalArgumentException("'" + value + "' can't be read as a value of type "
                                                       + indexField.getFldType().getDisplayValue()
                                                       + " for the field '" + indexField.getFldName() + "'");
                }
                // An index holds a duration as nanoseconds in 64 bits, so a longer one is not stored, and is reported.
                if (val instanceof final ValDuration duration
                    && !TypedFieldKeys.holdsDuration(duration.toDuration())) {
                    throw new IllegalArgumentException("The duration '" + value + "' is more than an index holds, "
                                                       + "which is about 292 years either way, so is not stored "
                                                       + "for the field '" + indexField.getFldName() + "'");
                }
                return val;
            }
            default -> {
                // A type that holds no value that can be read from text.
            }
        }
        return null;
    }
}
