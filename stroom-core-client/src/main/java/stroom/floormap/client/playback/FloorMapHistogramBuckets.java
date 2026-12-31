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

package stroom.floormap.client.playback;


/// Chooses the bucket width for the timeline's density histogram.
///
/// The histogram used to be counted on the client from every event the store held, which is the
/// one read that grows without bound. Counting it server-side with a `group by` makes the
/// answer one row per bucket instead, so the width has to be decided before the query is built —
/// which is what this does.
///
/// **Widths are round numbers rather than a fixed bucket count.** A bar that spans ten minutes
/// is something a reader can reason about; one that spans eleven minutes and thirty-six seconds,
/// because the range happened to divide that way, is not. The cost is that bucket count varies with
/// the range — between roughly twelve and four hundred — which the timeline already copes with,
/// because `setHistogramData` takes the array's length as its bin count.
///
/// **Every width is a uniform duration**, including the largest. A calendar month would be the
/// natural top of the ladder, but `floor` is given a duration, which has no
/// month — and a variable-width bucket cannot be indexed by division, which is how counts are placed.
/// Thirty days reads as "about a month" at a range where the distinction does not signify.
///
/// GWT-free and free of `java.time` so it is usable on the client and testable on the JVM.
public final class FloorMapHistogramBuckets {

    private static final long SECOND = 1_000L;
    private static final long MINUTE = 60L * SECOND;
    private static final long HOUR = 60L * MINUTE;
    private static final long DAY = 24L * HOUR;

    /// The ladder, coarsest first: a range at or above `fromRange` gets `width`.
    private static final long[][] LADDER = {
            {365L * DAY, 30L * DAY},
            {3L * DAY, DAY},
            {DAY, HOUR},
            {3L * HOUR, 10L * MINUTE},
    };

    /// Monday 1970-01-05T00:00Z, which the server's `floor` counts the multiples of a duration from.
    private static final long TIMELINE_ORIGIN = 4L * DAY;

    /// The width used below every rung of the ladder.
    private static final long FINEST = 5L * MINUTE;

    private FloorMapHistogramBuckets() {
        // Utility class.
    }

    /// The bucket width for a visible range of `rangeMs`.
    ///
    /// @param rangeMs the visible duration in milliseconds; zero or negative yields the finest width
    /// @return the width in milliseconds, always positive
    public static long widthFor(final long rangeMs) {
        for (final long[] rung : LADDER) {
            if (rangeMs >= rung[0]) {
                return rung[1];
            }
        }
        return FINEST;
    }

    /// The same width as the text of a duration in StroomQL's short form, as `30d`, `1h` or `10m`,
    /// which `parseDuration` reads for the size of `floor`. A day of a duration is 24 hours.
    ///
    /// A width that is neither a whole number of days, of hours nor of minutes cannot arise from
    /// [#widthFor], so it falls back to minutes rather than failing.
    public static String durationFor(final long rangeMs) {
        final long width = widthFor(rangeMs);
        if (width % DAY == 0) {
            return (width / DAY) + "d";
        }
        if (width % HOUR == 0) {
            return (width / HOUR) + "h";
        }
        return (width / MINUTE) + "m";
    }

    /// How many buckets span the range from `start` to `end` at the width that range implies.
    ///
    /// Inclusive of the bucket the end falls in, so a range that ends mid-bucket still has a bar
    /// for it. Always at least one.
    public static int bucketCount(final long start, final long end) {
        final long range = end - start;
        if (range <= 0) {
            return 1;
        }
        final long width = widthFor(range);
        // Both edges are floored to their bucket, so the count is the number of bucket starts
        // between them, plus the one the start sits in.
        final long first = floorTo(start, width);
        final long last = floorTo(end, width);
        final long count = ((last - first) / width) + 1L;
        return count > Integer.MAX_VALUE
                ? Integer.MAX_VALUE
                : (int) count;
    }

    // For tests
    /// The index of the bucket `time` falls in, counting from the bucket containing
    /// `start`, or `-1` where it falls outside the range from `start` to `end`.
    static int bucketIndex(final long start, final long end, final long time) {
        if (time < start || time > end) {
            return -1;
        }
        final long range = end - start;
        if (range <= 0) {
            return 0;
        }
        final long width = widthFor(range);
        return (int) ((floorTo(time, width) - floorTo(start, width)) / width);
    }

    /// Floors `time` to a multiple of `width`, matching `floor` by a duration, which counts
    /// multiples from Monday 1970-01-05T00:00Z rather than from the start of the range — so buckets
    /// land on round clock times in UTC.
    private static long floorTo(final long time, final long width) {
        final long remainder = (time - TIMELINE_ORIGIN) % width;
        return remainder >= 0
                ? time - remainder
                : time - remainder - width;
    }
}
