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

import java.nio.ByteBuffer;
import java.time.Duration;

/// The stored forms of a duration, which every store of values shares, so that each duration has one form wherever
/// it is stored.
///
/// A duration of whole milliseconds that fit 64 bits is stored as it always was: the id of its type, 10, and 8 bytes
/// of milliseconds, which each store writes in its own byte order, as it always did. Its bytes are also the keys of
/// Plan B's lookups and of stored groups, and the input of the hashes of distinct counts, so they never change.
///
/// Any other duration, one with a part of a millisecond or one longer than about 292 million years, is in the long
/// form: the byte [#LONG_FORM_ID], which is not the id of a type, then [#LONG_FORM_LENGTH] bytes that are the same in
/// every store, 8 of whole seconds with a sign, counted towards the lesser length and with the most significant byte
/// first, and 4 of the nanoseconds after them, from 0 to 999,999,999. The long form is never written for a duration
/// that fits the short one.
public final class DurationBytes {

    /// The byte before a duration in the long form, which is not the id of a type.
    public static final byte LONG_FORM_ID = 65;
    /// The number of bytes of the long form, after its first byte.
    public static final int LONG_FORM_LENGTH = Long.BYTES + Integer.BYTES;

    private static final long MILLIS_PER_SECOND = 1_000L;
    private static final int NANOS_PER_MILLI = 1_000_000;
    private static final int NANOS_PER_SECOND = 1_000_000_000;
    private static final long MIN_MILLI_SECONDS = Long.MIN_VALUE / MILLIS_PER_SECOND;
    private static final long MAX_MILLI_SECONDS = Long.MAX_VALUE / MILLIS_PER_SECOND;

    private DurationBytes() {
        // Static methods only.
    }

    /// Tells whether a duration is stored in the short form, as 8 bytes of milliseconds.
    ///
    /// @param duration The duration.
    /// @return True if it has no part of a millisecond and its milliseconds fit 64 bits.
    public static boolean isWholeMillis(final Duration duration) {
        return duration.getNano() % NANOS_PER_MILLI == 0 && wholeMillis(duration) != null;
    }

    /// Gets the milliseconds of a duration that is stored in the short form.
    ///
    /// @param duration A duration for which [#isWholeMillis(Duration)] is true.
    /// @return Its milliseconds.
    /// @throws IllegalArgumentException If the duration is not stored in the short form.
    public static long toMillis(final Duration duration) {
        final Long millis = duration.getNano() % NANOS_PER_MILLI == 0
                ? wholeMillis(duration)
                : null;
        if (millis == null) {
            throw new IllegalArgumentException("The duration " + duration + " is not whole milliseconds of 64 bits");
        }
        return millis;
    }

    /// Gets the whole milliseconds of a duration, with any part of a millisecond cut off towards zero.
    ///
    /// @param duration The duration.
    /// @return The milliseconds, or `null` if they don't fit 64 bits.
    public static Long wholeMillis(final Duration duration) {
        long seconds = duration.getSeconds();
        long nanos = duration.getNano();
        if (seconds < 0 && nanos > 0) {
            // Counted from zero, so that the seconds and the part of one have the same sign.
            seconds++;
            nanos -= NANOS_PER_SECOND;
        }
        if (seconds < MIN_MILLI_SECONDS || seconds > MAX_MILLI_SECONDS) {
            return null;
        }
        try {
            return Math.addExact(seconds * MILLIS_PER_SECOND, nanos / NANOS_PER_MILLI);
        } catch (final ArithmeticException e) {
            return null;
        }
    }

    /// Writes the bytes of the long form that follow [#LONG_FORM_ID].
    ///
    /// @param duration A duration for which [#isWholeMillis(Duration)] is false.
    /// @return The [#LONG_FORM_LENGTH] bytes.
    /// @throws IllegalArgumentException If the duration fits the short form, so that no duration has two forms.
    public static byte[] toLongForm(final Duration duration) {
        if (isWholeMillis(duration)) {
            throw new IllegalArgumentException("The duration " + duration + " is stored as its milliseconds");
        }
        return ByteBuffer.allocate(LONG_FORM_LENGTH)
                .putLong(duration.getSeconds())
                .putInt(duration.getNano())
                .array();
    }

    /// Reads the bytes of the long form that follow [#LONG_FORM_ID].
    ///
    /// @param bytes The [#LONG_FORM_LENGTH] bytes.
    /// @return The duration.
    /// @throws IllegalArgumentException If there are too few bytes, or the nanoseconds are not from 0 to 999,999,999.
    public static Duration readLongForm(final byte[] bytes) {
        if (bytes.length < LONG_FORM_LENGTH) {
            throw new IllegalArgumentException("A stored duration has " + LONG_FORM_LENGTH + " bytes, not "
                                               + bytes.length);
        }
        return readLongForm(ByteBuffer.wrap(bytes));
    }

    /// Reads the bytes of the long form that follow [#LONG_FORM_ID], from where a buffer is.
    ///
    /// @param byteBuffer The buffer, which is moved on by [#LONG_FORM_LENGTH] bytes. Its byte order is not used.
    /// @return The duration.
    /// @throws IllegalArgumentException If the nanoseconds are not from 0 to 999,999,999.
    public static Duration readLongForm(final ByteBuffer byteBuffer) {
        // Bytes of a duration that fits the short form are read as that duration. Stroom never writes them, and
        // what reads them makes the one value that the short form makes, so they are not refused.
        long seconds = 0;
        for (int i = 0; i < Long.BYTES; i++) {
            seconds = (seconds << Byte.SIZE) | (byteBuffer.get() & 0xFF);
        }
        int nanos = 0;
        for (int i = 0; i < Integer.BYTES; i++) {
            nanos = (nanos << Byte.SIZE) | (byteBuffer.get() & 0xFF);
        }
        if (nanos < 0 || nanos >= NANOS_PER_SECOND) {
            throw new IllegalArgumentException("The nanoseconds of a stored duration can't be " + nanos);
        }
        return Duration.ofSeconds(seconds, nanos);
    }
}
