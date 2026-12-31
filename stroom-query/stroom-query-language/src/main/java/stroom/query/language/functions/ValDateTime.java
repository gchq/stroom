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

import stroom.query.language.types.TextReader;
import stroom.util.concurrent.LazyValue;

import com.fasterxml.jackson.annotation.JsonCreator;
import com.fasterxml.jackson.annotation.JsonIgnore;
import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.annotation.JsonProperty;

import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.Comparator;
import java.util.Objects;

/// An instant, in no time zone, to the nanosecond, from the start of year 1 to the end of year 9999.
///
/// It is held as the milliseconds since 1970 that it is in, counted towards the earlier time, and the nanoseconds
/// after that millisecond, so that a value of milliseconds is as it always was.
///
/// It is not a number, so has no numeric value: [#getEpochMs()] gives its milliseconds where they are what a store
/// holds, and a query makes it a number with `toEpoch()`.
@JsonInclude(JsonInclude.Include.NON_NULL)
public final class ValDateTime implements Val {

    private static final Comparator<Val> COMPARATOR = ValComparators.asGenericComparator(
            ValDateTime.class, ValComparators.AS_DATETIME_COMPARATOR);
    private static final DateTimeFormatter TO_SECONDS = DateTimeFormatter.ofPattern("uuuu-MM-dd'T'HH:mm:ss")
            .withZone(ZoneOffset.UTC);
    private static final DateTimeFormatter LOCAL_TO_SECONDS = DateTimeFormatter.ofPattern("uuuu-MM-dd'T'HH:mm:ss");
    private static final int NANOS_PER_MILLI = 1_000_000;
    private static final int NANOS_PER_MICRO = 1_000;

    public static final Type TYPE = Type.DATETIME;

    @JsonProperty
    private final long epochMs;
    // Zero for most values, so is left out of their JSON, which is then as it always was.
    @JsonProperty
    @JsonInclude(JsonInclude.Include.NON_DEFAULT)
    private final int nanoOfMilli;
    @JsonIgnore
    private final transient LazyValue<String> lazyStringValue;

    @JsonCreator
    private ValDateTime(@JsonProperty("epochMs") final Long epochMs,
                        @JsonProperty("nanoOfMilli") final Integer nanoOfMilli) {
        this.epochMs = Objects.requireNonNullElse(epochMs, 0L);
        this.nanoOfMilli = Objects.requireNonNullElse(nanoOfMilli, 0);
        if (this.nanoOfMilli < 0 || this.nanoOfMilli >= NANOS_PER_MILLI) {
            throw new IllegalArgumentException("The nanoseconds of a millisecond can't be " + this.nanoOfMilli);
        }
        // The range isn't checked here for a value of milliseconds, so that what was stored or sent before the range
        // was set can be read. One with a part of a millisecond was made since then, so is in range, and its stored
        // form can only hold one that is.
        if (this.nanoOfMilli != 0) {
            inRange(toInstant());
        }
        this.lazyStringValue = LazyValue.initialisedBy(this::deriveStringValue);
    }

    /// Creates a datetime of milliseconds.
    ///
    /// @param epochMs The milliseconds since 1970-01-01T00:00:00Z, which are negative before it.
    /// @return The datetime.
    /// @throws ArithmeticException If it is outside the years 1 to 9999.
    public static ValDateTime create(final long epochMs) {
        inRange(Instant.ofEpochMilli(epochMs));
        return new ValDateTime(epochMs, 0);
    }

    /// Reads a stored datetime of milliseconds, which may have been stored before datetimes were from the year 1 to
    /// 9999.
    ///
    /// @param epochMs The milliseconds since 1970-01-01T00:00:00Z.
    /// @return The datetime, or an error for that value if it is outside the years 1 to 9999.
    public static Val ofStored(final long epochMs) {
        return ofStored(epochMs, 0);
    }

    /// Reads a stored datetime, which may have been stored before datetimes were from the year 1 to 9999.
    ///
    /// @param instant The instant.
    /// @return The datetime, or an error for that value if it is outside the years 1 to 9999.
    public static Val ofStored(final Instant instant) {
        try {
            return create(instant);
        } catch (final ArithmeticException e) {
            return ValErr.create(e.getMessage());
        }
    }

    /// Reads a stored datetime, which may have been stored before datetimes were from the year 1 to 9999.
    ///
    /// @param epochMs     The milliseconds since 1970-01-01T00:00:00Z, counted towards the earlier time.
    /// @param nanoOfMilli The nanoseconds after that millisecond, from 0 to 999,999.
    /// @return The datetime, or an error for that value if it is outside the years 1 to 9999.
    public static Val ofStored(final long epochMs, final int nanoOfMilli) {
        try {
            final ValDateTime dateTime = new ValDateTime(epochMs, nanoOfMilli);
            inRange(dateTime.toInstant());
            return dateTime;
        } catch (final ArithmeticException e) {
            return ValErr.create(e.getMessage());
        }
    }

    /// Creates a datetime of ISO 8601 text in UTC, such as `2024-07-01T09:30:00.000Z`.
    ///
    /// @param date The text, with an offset.
    /// @return The datetime, to the nanosecond.
    /// @throws IllegalArgumentException If the text isn't a datetime.
    /// @throws ArithmeticException      If it is outside the years 1 to 9999.
    public static ValDateTime create(final String date) {
        return create(stroom.util.date.DateUtil.parseNormalDateTimeStringToInstant(date));
    }

    /// Creates a datetime.
    ///
    /// @param instant The instant, to the nanosecond.
    /// @return The datetime.
    /// @throws ArithmeticException If it is outside the years 1 to 9999.
    public static ValDateTime create(final Instant instant) {
        inRange(Objects.requireNonNull(instant, "Instant is null"));
        // The milliseconds are counted towards the earlier time, so the nanoseconds after them are never negative.
        return new ValDateTime(instant.toEpochMilli(), instant.getNano() % NANOS_PER_MILLI);
    }

    private static Instant inRange(final Instant instant) {
        if (instant.isBefore(TextReader.MIN_DATE_TIME) || instant.isAfter(TextReader.MAX_DATE_TIME)) {
            throw new ArithmeticException("The datetime " + instant + " is not in the years 1 to 9999");
        }
        return instant;
    }

    /// Gets the instant.
    ///
    /// @return The instant, to the nanosecond.
    public Instant toInstant() {
        // Instant goes far beyond the range, so this can be read from any value that was ever stored.
        return Instant.ofEpochMilli(epochMs).plusNanos(nanoOfMilli);
    }

    /// Gets the milliseconds since 1970 that the datetime is in, for a store that holds milliseconds, so any part of a
    /// millisecond is cut off towards the earlier time, and a nanosecond before 1970 is in the millisecond `-1`.
    ///
    /// @return The milliseconds.
    @JsonIgnore
    public long getEpochMs() {
        return epochMs;
    }

    /// Gets the nanoseconds after the millisecond that [#getEpochMs()] gives.
    ///
    /// @return From 0 to 999,999.
    @JsonIgnore
    public int getNanoOfMilli() {
        return nanoOfMilli;
    }

    // Not a number: see getEpochMs().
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
        return lazyStringValue.getValueWithoutLocks();
    }

    /// Gives the datetime as [#toString()] does, but in a time zone, with its offset there, as
    /// `2024-07-01T10:00:00.000+01:00`. In UTC, or where the zone's offset is 0 then, it ends in `Z`.
    ///
    /// @param zoneId The time zone, or null for UTC.
    /// @return The datetime.
    public String toString(final ZoneId zoneId) {
        if (zoneId == null) {
            return toString();
        }
        final Instant instant = toInstant();
        final ZoneOffset offset = zoneId.getRules().getOffset(instant);
        if (offset.getTotalSeconds() == 0) {
            return toString();
        }
        return LOCAL_TO_SECONDS.format(instant.atOffset(offset)) + "." + fraction(instant) + offset.getId();
    }

    // In UTC, with 3 digits of a second, or 6 or 9 if it needs them.
    private String deriveStringValue() {
        final Instant instant = toInstant();
        return TO_SECONDS.format(instant) + "." + fraction(instant) + "Z";
    }

    // The fraction of a second: 3 digits, or 6 or 9 if it needs them
    private static String fraction(final Instant instant) {
        final int nano = instant.getNano();
        if (nano % NANOS_PER_MILLI == 0) {
            return String.format("%03d", nano / NANOS_PER_MILLI);
        } else if (nano % NANOS_PER_MICRO == 0) {
            return String.format("%06d", nano / NANOS_PER_MICRO);
        }
        return String.format("%09d", nano);
    }

    @Override
    public void appendString(final StringBuilder sb) {
        // This is read again when an expression is compiled from its text. There is no literal of a datetime, so
        // it is its instant in UTC, with no fraction for a whole second and otherwise 3, 6 or 9 digits.
        final Instant instant = toInstant();
        sb.append(DatetimeFunction.NAME).append("('").append(TO_SECONDS.format(instant));
        if (instant.getNano() != 0) {
            sb.append('.').append(fraction(instant));
        }
        sb.append("Z')");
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
        final ValDateTime valDate = (ValDateTime) o;
        return epochMs == valDate.epochMs && nanoOfMilli == valDate.nanoOfMilli;
    }

    @Override
    public int hashCode() {
        return Objects.hash(epochMs, nanoOfMilli);
    }

    @Override
    public Comparator<Val> getDefaultComparator(final boolean isCaseSensitive) {
        return COMPARATOR;
    }

    @Override
    public Object unwrap() {
        return epochMs;
    }

    /// Compares two datetimes to the nanosecond.
    ///
    /// @param other The other datetime.
    /// @return Less than zero if this is earlier, zero if they are the same instant, and more than zero if later.
    int compareInstant(final ValDateTime other) {
        final int byMilli = Long.compare(epochMs, other.epochMs);
        return byMilli != 0
                ? byMilli
                : Integer.compare(nanoOfMilli, other.nanoOfMilli);
    }
}
