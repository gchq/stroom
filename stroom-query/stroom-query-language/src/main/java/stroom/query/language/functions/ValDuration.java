/*
 * Copyright 2020 Crown Copyright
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

import stroom.query.language.token.TimeLiteral;
import stroom.query.language.types.TextReader;

import com.fasterxml.jackson.annotation.JsonCreator;
import com.fasterxml.jackson.annotation.JsonIgnore;
import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.annotation.JsonProperty;

import java.time.Duration;
import java.util.Comparator;
import java.util.Objects;

/// An exact length of time, to the nanosecond, up to the difference of any two datetimes.
///
/// It is held as whole milliseconds, counted towards the lesser length, and the nanoseconds after them, so that a
/// value of milliseconds is as it always was.
///
/// It is not a number, so has no numeric value: [#toWholeMillis()] gives its milliseconds where they are what a store
/// holds, and a query makes it a number by dividing it by a unit, as in `Elapsed / 1s`.
@JsonInclude(JsonInclude.Include.NON_NULL)
public final class ValDuration implements Val {

    private static final Comparator<Val> COMPARATOR = ValComparators.asGenericComparator(
            ValDuration.class, ValComparators.AS_DURATION_COMPARATOR);
    private static final int NANOS_PER_MILLI = 1_000_000;

    public static final Type TYPE = Type.DURATION;

    @JsonProperty
    private final long milliseconds;
    // Zero for most values, so is left out of their JSON, which is then as it always was.
    @JsonProperty
    @JsonInclude(JsonInclude.Include.NON_DEFAULT)
    private final int nanoOfMilli;

    @JsonCreator
    private ValDuration(@JsonProperty("milliseconds") final Long milliseconds,
                        @JsonProperty("nanoOfMilli") final Integer nanoOfMilli) {
        this.milliseconds = Objects.requireNonNullElse(milliseconds, 0L);
        this.nanoOfMilli = Objects.requireNonNullElse(nanoOfMilli, 0);
        if (this.nanoOfMilli < 0 || this.nanoOfMilli >= NANOS_PER_MILLI) {
            throw new IllegalArgumentException("The nanoseconds of a millisecond can't be " + this.nanoOfMilli);
        }
        // The range isn't checked here for a value of milliseconds, so that what was stored or sent before the range
        // was set can be read. One with a part of a millisecond was made since then, so is in range, and its stored
        // form can only hold one that is.
        if (this.nanoOfMilli != 0) {
            inRange(toDuration());
        }
    }

    /// Creates a duration of milliseconds.
    ///
    /// @param milliseconds The milliseconds.
    /// @return The duration.
    /// @throws ArithmeticException If it is longer than the difference of any two datetimes.
    public static ValDuration create(final long milliseconds) {
        inRange(Duration.ofMillis(milliseconds));
        return new ValDuration(milliseconds, 0);
    }

    /// Reads a stored duration, which may have been stored before durations were limited to the difference of any
    /// two datetimes.
    ///
    /// @param milliseconds The milliseconds, counted towards the lesser length.
    /// @param nanoOfMilli  The nanoseconds after them, from 0 to 999,999.
    /// @return The duration, or an error for that value if it is too long.
    public static Val ofStored(final long milliseconds, final int nanoOfMilli) {
        try {
            final ValDuration duration = new ValDuration(milliseconds, nanoOfMilli);
            inRange(duration.toDuration());
            return duration;
        } catch (final ArithmeticException e) {
            return ValErr.create(e.getMessage());
        }
    }

    /// Creates a duration.
    ///
    /// @param duration The duration, to the nanosecond.
    /// @return The duration.
    /// @throws ArithmeticException If it is longer than the difference of any two datetimes.
    public static ValDuration create(final Duration duration) {
        inRange(Objects.requireNonNull(duration, "Duration is null"));
        // The milliseconds are counted towards the lesser length, so the nanoseconds after them are never negative.
        // Duration.toMillis() counts towards zero, so isn't used.
        final long milliseconds = duration.getSeconds() * 1_000L + duration.getNano() / NANOS_PER_MILLI;
        return new ValDuration(milliseconds, duration.getNano() % NANOS_PER_MILLI);
    }

    private static Duration inRange(final Duration duration) {
        if (duration.abs().compareTo(TextReader.MAX_DURATION) > 0) {
            throw new ArithmeticException("The duration " + TimeLiteral.formatCompound(duration)
                                          + " is longer than any two datetimes are apart");
        }
        return duration;
    }

    /// Gets the duration.
    ///
    /// @return The duration, to the nanosecond.
    public Duration toDuration() {
        return Duration.ofMillis(milliseconds).plusNanos(nanoOfMilli);
    }

    /// Gets the whole milliseconds that the duration is held in, counted towards the lesser length, so that the
    /// nanoseconds after them are never negative. This differs from [#toWholeMillis()] for a negative duration with a
    /// part of a millisecond.
    ///
    /// @return The milliseconds.
    @JsonIgnore
    public long getMilliseconds() {
        return milliseconds;
    }

    /// Gets the nanoseconds after the whole milliseconds that the duration is held in, which are counted towards
    /// the lesser length, so differ from [#toWholeMillis()] for a negative duration with a part of a millisecond.
    ///
    /// @return From 0 to 999,999.
    @JsonIgnore
    public int getNanoOfMilli() {
        return nanoOfMilli;
    }

    /// Gets the whole milliseconds of the duration, for a store that holds milliseconds, so any part of a millisecond
    /// is cut off towards zero, as `-1500us` is `-1`.
    ///
    /// @return The milliseconds.
    public long toWholeMillis() {
        return towardsZero();
    }

    // Not a number: see toWholeMillis().
    @Override
    public Integer toInteger() {
        return null;
    }

    @Override
    public Long toLong() {
        return null;
    }

    @Override
    public Float toFloat() {
        return null;
    }

    @Override
    public Double toDouble() {
        return null;
    }

    // The milliseconds with any part of one cut off towards zero, as the digits of a duration that do not fit are.
    private long towardsZero() {
        return milliseconds < 0 && nanoOfMilli != 0
                ? milliseconds + 1
                : milliseconds;
    }

    @Override
    public Boolean toBoolean() {
        return null;
    }

    @Override
    public String toString() {
        return TimeLiteral.formatCompound(toDuration());
    }

    @Override
    public void appendString(final StringBuilder sb) {
        // This is read again when an expression is compiled from its text, so is the literal in the short form, from
        // days down, as in 1d2h30m. The sign of a negative one is an operator.
        sb.append(TimeLiteral.formatCompound(toDuration()));
    }

    @Override
    public Type type() {
        return TYPE;
    }

    @Override
    public boolean equals(final Object o) {
        if (this == o) {
            return true;
        }
        if (o == null || getClass() != o.getClass()) {
            return false;
        }
        final ValDuration valDuration = (ValDuration) o;
        return milliseconds == valDuration.milliseconds && nanoOfMilli == valDuration.nanoOfMilli;
    }

    @Override
    public int hashCode() {
        return Objects.hash(milliseconds, nanoOfMilli);
    }

    @Override
    public Comparator<Val> getDefaultComparator(final boolean isCaseSensitive) {
        return COMPARATOR;
    }

    @Override
    public Object unwrap() {
        return towardsZero();
    }

    /// Compares two durations to the nanosecond.
    ///
    /// @param other The other duration.
    /// @return Less than zero if this is shorter, zero if they are the same, and more than zero if longer.
    int compareLength(final ValDuration other) {
        final int byMilli = Long.compare(milliseconds, other.milliseconds);
        return byMilli != 0
                ? byMilli
                : Integer.compare(nanoOfMilli, other.nanoOfMilli);
    }
}
