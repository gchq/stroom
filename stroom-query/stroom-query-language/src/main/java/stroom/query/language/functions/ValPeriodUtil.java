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

package stroom.query.language.functions;

import stroom.query.language.types.TextReader;
import stroom.query.language.types.TextReading;
import stroom.util.shared.NullSafe;

import java.time.Period;

/// Reads and writes periods as text.
final class ValPeriodUtil {

    private ValPeriodUtil() {
        // Static methods only.
    }

    /// Gets a period from a value.
    ///
    /// @param val The value.
    /// @return A period, or an error if the value is not a period or the text of one. A null or an error is
    /// returned as it is and blank text gives null.
    static Val parsePeriod(final Val val) {
        return switch (val) {
            case final ValPeriod valPeriod -> valPeriod;
            case final ValString valString -> parsePeriod(valString.toString());
            default -> val.type().isValue()
                    ? ValErr.create(Casts.article(val.type()) + " can't be read as a period")
                    : val;
        };
    }

    private static Val parsePeriod(final String text) {
        if (NullSafe.isBlankString(text)) {
            return ValNull.INSTANCE;
        }
        // The one reader of the text of a period, which says why text is bad.
        final TextReading<Period> reading = TextReader.period(text);
        return reading.isBad()
                ? ValErr.create(reading.reason())
                : ValPeriod.create(reading.value());
    }

    /// Formats a period as ISO 8601 text.
    ///
    /// @param val A period, or the text of one.
    /// @return The text, such as `P1Y2M`, or an error if the value is not a period or the text of one. A null
    /// or an error is returned as it is and blank text gives null.
    static Val formatPeriod(final Val val) {
        if (val instanceof final ValPeriod period) {
            return ValString.create(period.toString());
        }
        // Text is only read as a period by a cast, such as toPeriod(x).
        return val.type().isValue()
                ? ValErr.create(ArgTypes.notTaken(FormatPeriod.NAME, val, "a period", "toPeriod"))
                : val;
    }
}
