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

/// An exact length of time, to the nanosecond, of up to about 292 billion years either way.
///
/// It is held as its JSON is: its milliseconds if it is a whole number of them that fits 64 bits, and otherwise its
/// whole seconds in 64 bits, counted towards the lesser length, and the nanoseconds after them.
///
/// It is not a number, so has no numeric value: [#toWholeMillis()] gives its milliseconds where they are what a store
/// holds, and a query makes it a number by dividing it by a unit, as in `Elapsed / 1s`.
///
/// Its JSON is `{milliseconds}`, as it always was, for a duration of whole milliseconds that fit 64 bits, and
/// `{seconds, nanos}` for any other.
@JsonInclude(JsonInclude.Include.NON_NULL)
public final class ValDuration implements Val {

    private static final Comparator<Val> COMPARATOR = ValComparators.asGenericComparator(
            ValDuration.class, ValComparators.AS_DURATION_COMPARATOR);
    private static final int NANOS_PER_SECOND = 1_000_000_000;

    public static final Type TYPE = Type.DURATION;
    /// What an error says of a duration that is out of range.
    public static final String OUT_OF_RANGE = "The duration is out of range, as " + TextReader.DURATION_RANGE;

    // The fields are the JSON of a duration. One of whole milliseconds that fit 64 bits has only its milliseconds,
    // as it always had. Any other has its whole seconds, counted towards the lesser length, and the nanoseconds
    // after them.
    @JsonProperty
    private final Long milliseconds;
    @JsonProperty
    private final Long seconds;
    @JsonProperty
    private final Integer nanos;

    @JsonCreator
    private ValDuration(@JsonProperty("milliseconds") final Long milliseconds,
                        @JsonProperty("seconds") final Long seconds,
                        @JsonProperty("nanos") final Integer nanos) {
        this(read(milliseconds, seconds, nanos));
    }

    private ValDuration(final Duration duration) {
        Objects.requireNonNull(duration, "Duration is null");
        if (!TextReader.isDurationInRange(duration)) {
            throw new ArithmeticException(OUT_OF_RANGE);
        }
        final boolean isWholeMillis = DurationBytes.isWholeMillis(duration);
        this.milliseconds = isWholeMillis
                ? DurationBytes.wholeMillis(duration)
                : null;
        this.seconds = isWholeMillis
                ? null
                : Long.valueOf(duration.getSeconds());
        this.nanos = isWholeMillis
                ? null
                : Integer.valueOf(duration.getNano());
    }

    private static Duration read(final Long milliseconds, final Long seconds, final Integer nanos) {
        // Stroom writes one form or the other. Seconds and nanoseconds are the duration if both are given.
        if (seconds != null || nanos != null) {
            final int nanoOfSecond = Objects.requireNonNullElse(nanos, 0);
            if (nanoOfSecond < 0 || nanoOfSecond >= NANOS_PER_SECOND) {
                throw new IllegalArgumentException("The nanoseconds of a second can't be " + nanoOfSecond);
            }
            return Duration.ofSeconds(Objects.requireNonNullElse(seconds, 0L), nanoOfSecond);
        }
        return Duration.ofMillis(Objects.requireNonNullElse(milliseconds, 0L));
    }

    /// Creates a duration of milliseconds, each of which is a duration.
    ///
    /// @param milliseconds The milliseconds.
    /// @return The duration.
    public static ValDuration create(final long milliseconds) {
        return create(Duration.ofMillis(milliseconds));
    }

    /// Creates a duration.
    ///
    /// @param duration The duration, to the nanosecond.
    /// @return The duration.
    /// @throws ArithmeticException If it is the one duration of `java.time` that is out of range, a nanosecond
    ///                             longer than the longest negated, which can't be negated.
    public static ValDuration create(final Duration duration) {
        return new ValDuration(duration);
    }

    /// Gets the duration.
    ///
    /// @return The duration, to the nanosecond.
    public Duration toDuration() {
        return milliseconds != null
                ? Duration.ofMillis(milliseconds)
                : Duration.ofSeconds(seconds, nanos);
    }

    /// Tells whether the duration is stored as its milliseconds, as a duration always was.
    ///
    /// @return True if it has no part of a millisecond and its milliseconds fit 64 bits.
    @JsonIgnore
    public boolean isWholeMillis() {
        return milliseconds != null;
    }

    /// Gets the whole milliseconds of the duration, for a store that holds milliseconds, so any part of a millisecond
    /// is cut off towards zero, as `-1500us` is `-1`.
    ///
    /// @return The milliseconds, or `null` for a duration of more than about 292 million years, whose milliseconds
    ///         don't fit 64 bits.
    public Long toWholeMillis() {
        return milliseconds != null
                ? milliseconds
                : DurationBytes.wholeMillis(toDuration());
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
        return Objects.equals(milliseconds, valDuration.milliseconds)
               && Objects.equals(seconds, valDuration.seconds)
               && Objects.equals(nanos, valDuration.nanos);
    }

    @Override
    public int hashCode() {
        return Objects.hash(milliseconds, seconds, nanos);
    }

    @Override
    public Comparator<Val> getDefaultComparator(final boolean isCaseSensitive) {
        return COMPARATOR;
    }

    // The whole milliseconds, or null if they don't fit 64 bits.
    @Override
    public Object unwrap() {
        return toWholeMillis();
    }

    /// Compares two durations to the nanosecond.
    ///
    /// @param other The other duration.
    /// @return Less than zero if this is shorter, zero if they are the same, and more than zero if longer.
    int compareLength(final ValDuration other) {
        return milliseconds != null && other.milliseconds != null
                ? Long.compare(milliseconds, other.milliseconds)
                : toDuration().compareTo(other.toDuration());
    }
}
