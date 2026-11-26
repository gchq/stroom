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

import java.time.Duration;
import java.time.Instant;
import java.util.Arrays;
import java.util.function.IntSupplier;

/// The compact stored form of a datetime or a duration that has a part of a millisecond.
///
/// A datetime is 39 bits of the seconds since the start of year 1, a bit that says whether there is more, 10 bits of
/// milliseconds, another such bit, 10 bits of microseconds, another, and 10 bits of nanoseconds, filled with zeros to
/// a whole byte. It ends as soon as the rest is zero, so it is 5 bytes for whole seconds, 7 for milliseconds, 8 for
/// microseconds and 9 for nanoseconds. A duration is the same with 40 bits of seconds, offset so that it can be
/// negative, so it is 6, 7, 8 or 10 bytes. Each value has one form, which marks its own end.
///
/// A value of whole milliseconds is not stored in this form, but as it always was, so that its bytes are the same
/// as those that were stored before, as Plan B's keys and the hashes of distinct counts rely on.
public final class CompactTime {

    private static final int DATETIME_SECOND_BITS = 39;
    private static final int DURATION_SECOND_BITS = 40;
    private static final long DURATION_SECOND_OFFSET = 1L << (DURATION_SECOND_BITS - 1);
    private static final long FIRST_SECOND = TextReader.MIN_DATE_TIME.getEpochSecond();
    private static final int PART_BITS = 10;
    private static final int PARTS = 3;
    private static final int THOUSAND = 1_000;
    private static final int MAX_BYTES = 10;

    private CompactTime() {
        // Static methods only.
    }

    /// Writes a datetime.
    ///
    /// @param instant The datetime, from the year 1 to 9999.
    /// @return Its bytes.
    /// @throws IllegalArgumentException If it is outside the years 1 to 9999.
    public static byte[] writeDateTime(final Instant instant) {
        if (instant.isBefore(TextReader.MIN_DATE_TIME) || instant.isAfter(TextReader.MAX_DATE_TIME)) {
            throw new IllegalArgumentException("The datetime " + instant + " is not in the years 1 to 9999");
        }
        return write(instant.getEpochSecond() - FIRST_SECOND, DATETIME_SECOND_BITS, instant.getNano());
    }

    /// Reads a datetime written by [#writeDateTime(Instant)].
    ///
    /// @param nextByte Gives each byte in turn, which is only asked for when it is needed.
    /// @return The datetime.
    public static Instant readDateTime(final IntSupplier nextByte) {
        final BitReader reader = new BitReader(nextByte);
        final long seconds = reader.read(DATETIME_SECOND_BITS);
        return Instant.ofEpochSecond(seconds + FIRST_SECOND, readNano(reader));
    }

    /// Writes a duration.
    ///
    /// @param duration The duration, which is no longer than the difference of any two datetimes.
    /// @return Its bytes.
    /// @throws IllegalArgumentException If it is longer.
    public static byte[] writeDuration(final Duration duration) {
        if (duration.abs().compareTo(TextReader.MAX_DURATION) > 0) {
            throw new IllegalArgumentException("The duration " + duration
                                               + " is longer than any two datetimes are apart");
        }
        // The seconds are counted towards the lesser length, so the nanoseconds after them are never negative.
        return write(duration.getSeconds() + DURATION_SECOND_OFFSET, DURATION_SECOND_BITS, duration.getNano());
    }

    /// Reads a duration written by [#writeDuration(Duration)].
    ///
    /// @param nextByte Gives each byte in turn, which is only asked for when it is needed.
    /// @return The duration.
    public static Duration readDuration(final IntSupplier nextByte) {
        final BitReader reader = new BitReader(nextByte);
        final long seconds = reader.read(DURATION_SECOND_BITS) - DURATION_SECOND_OFFSET;
        return Duration.ofSeconds(seconds, readNano(reader));
    }

    private static byte[] write(final long seconds, final int secondBits, final int nano) {
        final int[] parts = {nano / (THOUSAND * THOUSAND), nano / THOUSAND % THOUSAND, nano % THOUSAND};
        int count = PARTS;
        while (count > 0 && parts[count - 1] == 0) {
            count--;
        }
        final BitWriter writer = new BitWriter();
        writer.write(seconds, secondBits);
        for (int i = 0; i < count; i++) {
            writer.write(1, 1);
            writer.write(parts[i], PART_BITS);
        }
        // The last part has no bit after it, as there can't be more.
        if (count < PARTS) {
            writer.write(0, 1);
        }
        return writer.toBytes();
    }

    private static int readNano(final BitReader reader) {
        int nano = 0;
        int scale = THOUSAND * THOUSAND;
        for (int i = 0; i < PARTS && reader.read(1) == 1; i++) {
            nano += (int) reader.read(PART_BITS) * scale;
            scale /= THOUSAND;
        }
        return nano;
    }


    // --------------------------------------------------------------------------------


    // Writes bits from the most significant, filling each byte from its top bit.
    private static final class BitWriter {

        private final byte[] bytes = new byte[MAX_BYTES];
        private int bit;

        private void write(final long value, final int count) {
            for (int i = count - 1; i >= 0; i--) {
                if (((value >>> i) & 1) != 0) {
                    bytes[bit >> 3] |= (byte) (0x80 >>> (bit & 7));
                }
                bit++;
            }
        }

        private byte[] toBytes() {
            return Arrays.copyOf(bytes, (bit + 7) >> 3);
        }
    }


    // --------------------------------------------------------------------------------


    // Reads bits as BitWriter wrote them, asking for a byte only when its first bit is needed.
    private static final class BitReader {

        private final IntSupplier nextByte;
        private int current;
        private int bit;

        BitReader(final IntSupplier nextByte) {
            this.nextByte = nextByte;
        }

        private long read(final int count) {
            long value = 0;
            for (int i = 0; i < count; i++) {
                if ((bit & 7) == 0) {
                    current = nextByte.getAsInt() & 0xFF;
                }
                value = (value << 1) | ((current >>> (7 - (bit & 7))) & 1);
                bit++;
            }
            return value;
        }
    }
}
