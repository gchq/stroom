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

/// The milliseconds of a value, for code that holds or compares milliseconds, such as an index of them.
///
/// A datetime, a duration or a period is not a number, so has no numeric value, and is only milliseconds here, by a
/// name that says that any part of a millisecond is cut off. Calling this marks a place where a nanosecond can be
/// lost. A period of days is that many 24 hours, and a period with months, which has no fixed length, has none.
public final class Millis {

    private Millis() {
        // Static methods only.
    }

    /// Gets the milliseconds of a value, cutting off any part of one.
    ///
    /// @param val The value.
    /// @return The milliseconds since 1970 of a datetime, counted towards the earlier time, the whole milliseconds of
    ///         a duration, counted towards zero, those of a period of only days, or the whole number of anything
    ///         else, which is `null` if it has none, as a period with months has none.
    public static Long cutOff(final Val val) {
        return switch (val) {
            case final ValDateTime dateTime -> dateTime.getEpochMs();
            case final ValDuration duration -> duration.toWholeMillis();
            case final ValPeriod period -> period.toMillis();
            case null -> null;
            default -> val.toLong();
        };
    }

    /// Gets the milliseconds of a value as a double, cutting off any part of one of a datetime or duration.
    ///
    /// @param val The value.
    /// @return The milliseconds, or the number of anything else, which is `null` if it has none.
    public static Double cutOffAsDouble(final Val val) {
        return switch (val) {
            case final ValDateTime dateTime -> (double) dateTime.getEpochMs();
            case final ValDuration duration -> (double) duration.toWholeMillis();
            case final ValPeriod period -> period.hasOnlyDays()
                    ? Double.valueOf(period.toMillis())
                    : null;
            case null -> null;
            default -> val.toDouble();
        };
    }
}
