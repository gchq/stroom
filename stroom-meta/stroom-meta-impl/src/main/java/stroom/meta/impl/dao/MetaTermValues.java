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

package stroom.meta.impl.dao;

import stroom.query.api.datasource.FieldType;
import stroom.query.api.datasource.QueryField;
import stroom.query.language.types.TextReader;

import java.time.Duration;

/// Reads the values of terms of the stream attribute fields, each held in a column of numbers.
final class MetaTermValues {

    private static final int NANOS_PER_MILLI = 1_000_000;

    private MetaTermValues() {
        // Static methods only.
    }

    /// Reads the number that a term's value is held as. A value of a field of durations is held as its milliseconds,
    /// and can be written as a duration, as `1h`, or as a number of them. A duration with part of a millisecond is
    /// refused, as a field held in milliseconds can't compare it exactly.
    ///
    /// @param dataSourceField The field of the term.
    /// @param value           The term's value.
    /// @return The number.
    /// @throws NumberFormatException If the value can't be read.
    static long toLong(final QueryField dataSourceField, final String value) {
        final Long number = TextReader.readLong(value);
        if (number != null) {
            return number;
        }
        if (FieldType.DURATION.equals(dataSourceField.getFldType())) {
            final Duration duration = TextReader.readDuration(value);
            if (duration != null) {
                if (duration.getNano() % NANOS_PER_MILLI != 0) {
                    throw new NumberFormatException("The duration '" + value.trim() + "' has part of a millisecond, "
                                                    + "but " + dataSourceField.getFldName()
                                                    + " is held to the millisecond");
                }
                return duration.toMillis();
            }
        }
        return Long.parseLong(value.trim());
    }
}
