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

import java.math.BigDecimal;
import java.math.BigInteger;
import java.math.RoundingMode;
import java.time.DateTimeException;
import java.time.Instant;

/// A unit that the time since the epoch is counted in.
enum EpochUnit {
    SECOND("s", 9),
    MILLISECOND("ms", 6),
    MICROSECOND("us", 3),
    NANOSECOND("ns", 0);

    private static final BigInteger NANOS_PER_SECOND = BigInteger.valueOf(1_000_000_000L);

    private final String name;
    // The power of ten that turns this unit into nanoseconds.
    private final int scale;

    EpochUnit(final String name, final int scale) {
        this.name = name;
        this.scale = scale;
    }

    /// Finds a unit by its name.
    ///
    /// @param name The name, such as `ms`.
    /// @return The unit.
    /// @throws DateTimeException If there is no unit with that name.
    static EpochUnit fromName(final String name) {
        for (final EpochUnit unit : values()) {
            if (unit.name.equals(name)) {
                return unit;
            }
        }
        throw new DateTimeException("Unknown unit '" + name + "'. Use one of s, ms, us, ns");
    }

    /// Turns an amount of this unit since the epoch into an instant. Any part of a nanosecond is cut off towards the
    /// earlier time.
    ///
    /// @param amount The amount.
    /// @return The instant.
    /// @throws ArithmeticException If there are too many.
    Instant toInstant(final BigDecimal amount) {
        final BigInteger[] secondsAndNanos = amount.scaleByPowerOfTen(scale).setScale(0, RoundingMode.FLOOR)
                .toBigIntegerExact()
                .divideAndRemainder(NANOS_PER_SECOND);
        try {
            // The nanoseconds can be negative, which ofEpochSecond allows for.
            return Instant.ofEpochSecond(secondsAndNanos[0].longValueExact(), secondsAndNanos[1].longValue());
        } catch (final ArithmeticException | DateTimeException e) {
            throw new ArithmeticException("'" + amount.toPlainString() + "' " + name
                                          + " is too large to be a date");
        }
    }

    /// Turns an instant into an amount of this unit since the epoch. Any part of a unit is cut off towards the
    /// earlier time.
    ///
    /// @param instant The instant.
    /// @return The amount of this unit.
    /// @throws ArithmeticException If there are too many.
    long fromInstant(final Instant instant) {
        final BigDecimal nanos = new BigDecimal(BigInteger.valueOf(instant.getEpochSecond()).multiply(NANOS_PER_SECOND)
                .add(BigInteger.valueOf(instant.getNano())));
        return nanos.scaleByPowerOfTen(-scale).setScale(0, RoundingMode.FLOOR).longValueExact();
    }
}
