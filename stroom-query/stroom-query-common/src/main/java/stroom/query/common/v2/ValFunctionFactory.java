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

package stroom.query.common.v2;

import stroom.query.api.Column;
import stroom.query.api.Format;
import stroom.query.api.datasource.FieldType;
import stroom.query.common.v2.ExpressionPredicateFactory.ValueFunctionFactory;
import stroom.query.language.functions.Millis;
import stroom.query.language.functions.Type;
import stroom.query.language.functions.Val;
import stroom.query.language.functions.ValDate;
import stroom.query.language.functions.ValDurationUtil;
import stroom.util.date.DateUtil;
import stroom.util.shared.NullSafe;

import java.util.Optional;
import java.util.function.Function;

public class ValFunctionFactory implements ValueFunctionFactory<Val> {

    private static final long MILLIS_PER_DAY = 86_400_000L;

    private final Column column;

    public ValFunctionFactory(final Column column) {
        this.column = column;
    }

    @Override
    public Function<Val, Boolean> createNullCheck() {
        return values -> Type.NULL.equals(values.type());
    }

    @Override
    public Function<Val, String> createStringExtractor() {
        return Val::toString;
    }

    @Override
    public Function<Val, Long> createDateExtractor() {
        return values -> {
            if (Type.LONG.equals(values.type()) || Type.DATETIME.equals(values.type())) {
                return Millis.cutOff(values);
            } else if (values instanceof final ValDate day) {
                // A day is its midnight in UTC.
                return day.getEpochDay() * MILLIS_PER_DAY;
            } else {
                final String string = values.toString();
                if (string != null) {
                    try {
                        return DateUtil.parseNormalDateTimeString(string);
                    } catch (final IllegalArgumentException e) {
                        return null;
                    }
                }
            }
            return null;
        };
    }

    @Override
    public Function<Val, Double> createNumberExtractor() {
        return values -> {
            try {
                return Millis.cutOffAsDouble(values);
            } catch (final RuntimeException e) {
                return null;
            }
        };
    }

    @Override
    public Optional<Function<Val, Long>> createDurationExtractor() {
        return Format.Type.DURATION.equals(NullSafe.get(column.getFormat(), Format::getType))
                ? Optional.of(ValDurationUtil::toMillis)
                : Optional.empty();
    }

    @Override
    public Function<Val, Val> createValExtractor() {
        return Function.identity();
    }

    @Override
    public FieldType getFieldType() {
        FieldType fieldType = FieldType.TEXT;
        if (column.getFormat() != null) {
            // The number of a duration is its milliseconds.
            if (Format.Type.NUMBER.equals(column.getFormat().getType())
                || Format.Type.DURATION.equals(column.getFormat().getType())) {
                fieldType = FieldType.LONG;
            } else if (Format.Type.DATE_TIME.equals(column.getFormat().getType())) {
                fieldType = FieldType.DATE;
            }
        }
        return fieldType;
    }
}
