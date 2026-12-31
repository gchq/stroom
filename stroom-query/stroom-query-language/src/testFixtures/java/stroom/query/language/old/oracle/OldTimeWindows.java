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

package stroom.query.language.old.oracle;

import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.time.zone.ZoneOffsetTransition;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.function.LongConsumer;

/// The test oracle of the old windows: the arithmetic of the time windows of a `window` clause as `TimeWindows`
/// had it at commit `3d7f4ca611`, before the rules of dates, datetimes, durations and periods. The upgrade of saved
/// windows is tested against it: a window that is rewritten must keep the starts, ends and keys that this gives.
///
/// It is on types of the JDK only, so that it does not move when the main code does, and it is never used by main
/// code. It is pinned by the expected values of that commit's own tests, in `TestOldTimeWindows`. It must not be
/// changed to agree with the main code.
///
/// How the old windows were aligned went by the unit of the size:
///
/// * Milliseconds to hours were fixed lengths, counted in whole multiples of the advance from midnight on 1 January
///   1970 in the standard time of the zone, which is its time with no daylight saving.
/// * Days and weeks followed the wall clock of the zone. Windows of days were multiples of the advance from 1
///   January 1970, and windows of weeks from Monday 5 January 1970.
/// * Months and years followed the calendar of the zone, starting on the first of a month, in multiples of the
///   advance from January 1970.
///
/// The offset moved every start, later or earlier. A window was known by a key: its start in epoch milliseconds
/// for fixed lengths, its start in milliseconds of the wall clock for days and weeks, and the number of months from
/// January 1970 for months and years. Times are epoch milliseconds throughout.
public final class OldTimeWindows {

    private static final long MILLIS_PER_SECOND = 1_000L;
    private static final long MILLIS_PER_MINUTE = 60 * MILLIS_PER_SECOND;
    private static final long MILLIS_PER_HOUR = 60 * MILLIS_PER_MINUTE;
    private static final long MILLIS_PER_DAY = 24 * MILLIS_PER_HOUR;
    private static final long MILLIS_PER_WEEK = 7 * MILLIS_PER_DAY;
    // 1 January 1970 was a Thursday, so the first Monday is four days after the epoch.
    private static final long WEEK_ANCHOR_MILLIS = 4 * MILLIS_PER_DAY;
    private static final long MONTHS_PER_YEAR = 12;
    private static final long EPOCH_YEAR = 1970;

    private final Alignment alignment;
    private final ZoneId zoneId;
    // The size and slide, in milliseconds for fixed and local day alignment and in months for month alignment.
    private final long size;
    private final long slide;
    // The start that window starts are counted from, in milliseconds. Not used for month alignment.
    private final long anchorMillis;
    // The offset of month aligned windows, which is applied with calendar arithmetic.
    private final OldSize monthOffset;
    private final boolean monthOffsetEarlier;
    private final int windowsPerTime;
    // The standard offset of a zone that has always had the same one, or null if the zone's has changed.
    private final Long fixedStandardOffsetMillis;

    private OldTimeWindows(final Alignment alignment,
                           final ZoneId zoneId,
                           final long size,
                           final long slide,
                           final long anchorMillis,
                           final OldSize monthOffset,
                           final boolean monthOffsetEarlier) {
        this.alignment = alignment;
        this.zoneId = zoneId;
        this.size = size;
        this.slide = slide;
        this.anchorMillis = anchorMillis;
        this.monthOffset = monthOffset;
        this.monthOffsetEarlier = monthOffsetEarlier;
        this.windowsPerTime = (int) (size / slide);
        this.fixedStandardOffsetMillis = zoneId.getRules().isFixedOffset()
                ? zoneId.getRules().getStandardOffset(Instant.EPOCH).getTotalSeconds() * MILLIS_PER_SECOND
                : null;
    }

    /// Makes the old windows of a `window` clause from its text, as a saved clause had it.
    ///
    /// @param size    The size of each window, as in `by 1d`.
    /// @param advance The advance, as in `advance 1h`, or null if the windows don't overlap.
    /// @param offset  The offset, as in `offset 6h`, or `-6h` to move the starts earlier, or null for none.
    /// @param zoneId  The time zone that the windows followed.
    /// @return The windows.
    /// @throws IllegalArgumentException If the old code refused the clause, with its message.
    public static OldTimeWindows create(final String size,
                                        final String advance,
                                        final String offset,
                                        final ZoneId zoneId) {
        final boolean offsetEarlier = offset != null && offset.startsWith("-");
        final String unsignedOffset = offsetEarlier
                ? offset.substring(1)
                : offset;
        return create(
                parse(size, "window size"),
                advance == null
                        ? null
                        : parse(advance, "advance"),
                unsignedOffset == null
                        ? null
                        : parse(unsignedOffset, "offset"),
                offsetEarlier,
                zoneId);
    }

    private static OldSize parse(final String text, final String name) {
        try {
            return OldSize.parse(text);
        } catch (final RuntimeException e) {
            throw new IllegalArgumentException("The " + name + " '" + text + "' is not a duration, such as 1d", e);
        }
    }

    /// Makes the old windows of a `window` clause.
    ///
    /// @param size          The size of each window.
    /// @param advance       The advance, or null if the windows don't overlap.
    /// @param offset        How far every start was moved, or null for none.
    /// @param offsetEarlier Whether the offset moved the starts earlier, and not later.
    /// @param zoneId        The time zone that the windows followed.
    /// @return The windows.
    /// @throws IllegalArgumentException If the old code refused the size, advance and offset, with its message.
    public static OldTimeWindows create(final OldSize size,
                                        final OldSize advance,
                                        final OldSize offset,
                                        final boolean offsetEarlier,
                                        final ZoneId zoneId) {
        Objects.requireNonNull(size, "Window size is null");
        Objects.requireNonNull(zoneId, "Time zone is null");
        final OldSize slide = Objects.requireNonNullElse(advance, size);
        checkPositive(size, "window size");
        checkPositive(slide, "advance");

        final Alignment alignment = Alignment.of(size.unit());
        try {
            return switch (alignment) {
                case FIXED -> createFixed(size, slide, offset, offsetEarlier, zoneId);
                case LOCAL_DAY -> createLocalDay(size, slide, offset, offsetEarlier, zoneId);
                case MONTH -> createMonth(size, slide, offset, offsetEarlier, zoneId);
            };
        } catch (final ArithmeticException e) {
            throw new IllegalArgumentException("The window size, advance or offset is too large", e);
        }
    }

    private static OldTimeWindows createFixed(final OldSize size,
                                              final OldSize slide,
                                              final OldSize offset,
                                              final boolean offsetEarlier,
                                              final ZoneId zoneId) {
        if (Alignment.of(slide.unit()) != Alignment.FIXED) {
            throw new IllegalArgumentException("The advance of a window of " + size
                                               + " must be in hours or a smaller unit, but is " + slide);
        }
        if (offset != null && Alignment.of(offset.unit()) != Alignment.FIXED) {
            throw new IllegalArgumentException("The offset of a window of " + size
                                               + " must be in hours or a smaller unit, but is " + offset);
        }
        final long sizeMillis = toFixedMillis(size);
        final long slideMillis = toFixedMillis(slide);
        checkWholeMultiple(size, slide, sizeMillis, slideMillis);
        final long offsetMillis = toOffsetMillis(offset, offsetEarlier);
        return new OldTimeWindows(Alignment.FIXED, zoneId, sizeMillis, slideMillis, offsetMillis, null, false);
    }

    private static OldTimeWindows createLocalDay(final OldSize size,
                                                 final OldSize slide,
                                                 final OldSize offset,
                                                 final boolean offsetEarlier,
                                                 final ZoneId zoneId) {
        // A week window could advance by days or less. A day window couldn't advance by weeks, which were counted
        // from a different day.
        final boolean weeks = size.unit() == OldUnit.WEEKS;
        final OldUnit slideUnit = slide.unit();
        final boolean slideAllowed = Alignment.of(slideUnit) == Alignment.FIXED
                                     || slideUnit == OldUnit.DAYS
                                     || (weeks && slideUnit == OldUnit.WEEKS);
        if (!slideAllowed) {
            throw new IllegalArgumentException("The advance of a window of " + size + " must be in "
                                               + (weeks
                                                       ? "weeks"
                                                       : "days")
                                               + " or a smaller unit, but is " + slide);
        }
        if (offset != null && Alignment.of(offset.unit()) == Alignment.MONTH) {
            throw new IllegalArgumentException("The offset of a window of " + size
                                               + " must be in weeks or a smaller unit, but is " + offset);
        }
        final long sizeMillis = toFixedMillis(size);
        final long slideMillis = toFixedMillis(slide);
        checkWholeMultiple(size, slide, sizeMillis, slideMillis);
        final long offsetMillis = toOffsetMillis(offset, offsetEarlier);
        final long anchorMillis = weeks
                ? WEEK_ANCHOR_MILLIS
                : 0;
        return new OldTimeWindows(
                Alignment.LOCAL_DAY, zoneId, sizeMillis, slideMillis, anchorMillis + offsetMillis, null, false);
    }

    private static OldTimeWindows createMonth(final OldSize size,
                                              final OldSize slide,
                                              final OldSize offset,
                                              final boolean offsetEarlier,
                                              final ZoneId zoneId) {
        // A year window could advance by months. Neither could advance by days or less.
        if (Alignment.of(slide.unit()) != Alignment.MONTH) {
            throw new IllegalArgumentException("The advance of a window of " + size
                                               + " must be in months or years, but is " + slide);
        }
        if (offset != null) {
            // Checks the unit is one that windows supported.
            Alignment.of(offset.unit());
        }
        final long sizeMonths = toMonths(size);
        final long slideMonths = toMonths(slide);
        checkWholeMultiple(size, slide, sizeMonths, slideMonths);
        return new OldTimeWindows(Alignment.MONTH, zoneId, sizeMonths, slideMonths, 0, offset, offsetEarlier);
    }

    private static void checkPositive(final OldSize duration, final String name) {
        if (duration.time() <= 0) {
            throw new IllegalArgumentException("The " + name + " must be more than zero, but is " + duration);
        }
    }

    private static void checkWholeMultiple(final OldSize size,
                                           final OldSize slide,
                                           final long sizeLength,
                                           final long slideLength) {
        if (slideLength > sizeLength) {
            throw new IllegalArgumentException("The advance of a window can't be more than its size, but "
                                               + slide + " is more than " + size);
        }
        if (sizeLength / slideLength > Integer.MAX_VALUE) {
            throw new IllegalArgumentException("The advance of a window is too small for its size: " + size
                                               + " is more than " + Integer.MAX_VALUE + " times " + slide);
        }
        if (sizeLength % slideLength != 0) {
            throw new IllegalArgumentException("The size of a window must be a whole multiple of its "
                                               + "advance, but " + size + " is not a multiple of " + slide);
        }
    }

    private static long toFixedMillis(final OldSize duration) {
        final long unitMillis = switch (duration.unit()) {
            case MILLISECONDS -> 1;
            case SECONDS -> MILLIS_PER_SECOND;
            case MINUTES -> MILLIS_PER_MINUTE;
            case HOURS -> MILLIS_PER_HOUR;
            case DAYS -> MILLIS_PER_DAY;
            case WEEKS -> MILLIS_PER_WEEK;
            default -> throw new IllegalArgumentException("Unexpected unit of " + duration);
        };
        return Math.multiplyExact(duration.time(), unitMillis);
    }

    private static long toOffsetMillis(final OldSize offset, final boolean offsetEarlier) {
        if (offset == null) {
            return 0;
        }
        final long millis = toFixedMillis(offset);
        return offsetEarlier
                ? -millis
                : millis;
    }

    private static long toMonths(final OldSize duration) {
        return duration.unit() == OldUnit.YEARS
                ? Math.multiplyExact(duration.time(), MONTHS_PER_YEAR)
                : duration.time();
    }

    /// Gets how many windows each time was in, which is one where the windows don't overlap and the size divided by
    /// the advance where they do.
    ///
    /// @return The number of windows that cover any one time.
    public int getWindowsPerTime() {
        return windowsPerTime;
    }

    /// Gives the key of every window that covered a time, earliest window first. There are always
    /// [#getWindowsPerTime()] of them.
    ///
    /// @param timeMs   The time, in epoch milliseconds.
    /// @param consumer Receives the key of each window.
    public void forEachWindow(final long timeMs, final LongConsumer consumer) {
        final long latest = getLatestWindow(timeMs);
        for (int i = windowsPerTime - 1; i >= 0; i--) {
            consumer.accept(latest - i * slide);
        }
    }

    /// Gets the key of every window that covered a time, earliest window first.
    ///
    /// @param timeMs The time, in epoch milliseconds.
    /// @return The keys, of which there are [#getWindowsPerTime()].
    public List<Long> keys(final long timeMs) {
        final List<Long> keys = new ArrayList<>(windowsPerTime);
        forEachWindow(timeMs, keys::add);
        return keys;
    }

    /// Gets the key of the latest window that had ended by a time, which is the window before the earliest of the
    /// windows that covered the time.
    ///
    /// @param timeMs The time, in epoch milliseconds.
    /// @return The key of the latest window that ended at or before the time.
    public long getLatestEndedWindow(final long timeMs) {
        return getLatestWindow(timeMs) - windowsPerTime * slide;
    }

    /// Gets the key of the window that started next after another window.
    ///
    /// @param windowKey The key of a window.
    /// @return The key of the window one advance later.
    public long getNextWindow(final long windowKey) {
        return windowKey + slide;
    }

    // The key of the latest of the windows that cover a time.
    private long getLatestWindow(final long timeMs) {
        return switch (alignment) {
            case FIXED -> {
                final long standardOffsetMillis = getStandardOffsetMillis(timeMs);
                yield floorToSlide(timeMs + standardOffsetMillis) - standardOffsetMillis;
            }
            case LOCAL_DAY -> floorToSlide(toLocalMillis(timeMs));
            case MONTH -> floorToSlideMonth(timeMs);
        };
    }

    /// Gets the key of the window that was a number of sizes after, or before, another window, which is the window
    /// that `lag` or `lead` read.
    ///
    /// @param windowKey The key of a window.
    /// @param windows   How many sizes to move, later if positive and earlier if negative.
    /// @return The key of that window.
    public long shift(final long windowKey, final int windows) {
        return windowKey + windows * size;
    }

    /// Gets the time that a window started.
    ///
    /// @param windowKey The key of the window.
    /// @return The start of the window, in epoch milliseconds.
    public long getWindowStart(final long windowKey) {
        return switch (alignment) {
            case FIXED -> windowKey;
            case LOCAL_DAY -> toEpochMillis(windowKey);
            case MONTH -> monthWindowStart(windowKey);
        };
    }

    /// Gets the time that a window ended, which is the time that the window one size later started.
    ///
    /// @param windowKey The key of the window.
    /// @return The end of the window, in epoch milliseconds.
    public long getWindowEnd(final long windowKey) {
        return getWindowStart(shift(windowKey, 1));
    }

    // The latest window start that is at or before a time, both on the same line of milliseconds.
    private long floorToSlide(final long millis) {
        return millis - Math.floorMod(millis - anchorMillis, slide);
    }

    // The key of the latest month window that starts at or before a time, which is the number of months from
    // January 1970 to the month that its start is counted from.
    private long floorToSlideMonth(final long timeMs) {
        final LocalDateTime local = LocalDateTime.ofInstant(Instant.ofEpochMilli(timeMs), zoneId);
        final LocalDateTime unmoved = monthOffsetEarlier
                ? plus(local, monthOffset)
                : minus(local, monthOffset);
        final long month = (unmoved.getYear() - EPOCH_YEAR) * MONTHS_PER_YEAR + unmoved.getMonthValue() - 1;
        return Math.floorDiv(month, slide) * slide;
    }

    private long monthWindowStart(final long month) {
        final LocalDateTime firstOfMonth = LocalDateTime.of(
                Math.toIntExact(Math.floorDiv(month, MONTHS_PER_YEAR) + EPOCH_YEAR),
                (int) Math.floorMod(month, MONTHS_PER_YEAR) + 1,
                1,
                0,
                0);
        final LocalDateTime moved = monthOffsetEarlier
                ? minus(firstOfMonth, monthOffset)
                : plus(firstOfMonth, monthOffset);
        return moved.atZone(zoneId).toInstant().toEpochMilli();
    }

    // As SimpleDurationUtil.plus() had it.
    private static LocalDateTime plus(final LocalDateTime dateTime, final OldSize size) {
        if (size == null) {
            return dateTime;
        }
        return switch (size.unit()) {
            case NANOSECONDS -> dateTime.plusNanos(size.time());
            case MILLISECONDS -> dateTime.plusNanos(size.time() * 1_000_000);
            case SECONDS -> dateTime.plusSeconds(size.time());
            case MINUTES -> dateTime.plusMinutes(size.time());
            case HOURS -> dateTime.plusHours(size.time());
            case DAYS -> dateTime.plusDays(size.time());
            case WEEKS -> dateTime.plusWeeks(size.time());
            case MONTHS -> dateTime.plusMonths(size.time());
            case YEARS -> dateTime.plusYears(size.time());
        };
    }

    // As SimpleDurationUtil.minus() had it.
    private static LocalDateTime minus(final LocalDateTime dateTime, final OldSize size) {
        if (size == null) {
            return dateTime;
        }
        return switch (size.unit()) {
            case NANOSECONDS -> dateTime.minusNanos(size.time());
            case MILLISECONDS -> dateTime.minusNanos(size.time() * 1_000_000);
            case SECONDS -> dateTime.minusSeconds(size.time());
            case MINUTES -> dateTime.minusMinutes(size.time());
            case HOURS -> dateTime.minusHours(size.time());
            case DAYS -> dateTime.minusDays(size.time());
            case WEEKS -> dateTime.minusWeeks(size.time());
            case MONTHS -> dateTime.minusMonths(size.time());
            case YEARS -> dateTime.minusYears(size.time());
        };
    }

    // The zone's offset from UTC with no daylight saving, which fixed windows were counted from so that they kept
    // their length when the clocks changed.
    private long getStandardOffsetMillis(final long timeMs) {
        return fixedStandardOffsetMillis != null
                ? fixedStandardOffsetMillis
                : zoneId.getRules().getStandardOffset(Instant.ofEpochMilli(timeMs)).getTotalSeconds()
                  * MILLIS_PER_SECOND;
    }

    // The wall clock time of the zone, as milliseconds since 1 January 1970 on that clock.
    private long toLocalMillis(final long timeMs) {
        final ZoneOffset zoneOffset = zoneId.getRules().getOffset(Instant.ofEpochMilli(timeMs));
        return timeMs + zoneOffset.getTotalSeconds() * MILLIS_PER_SECOND;
    }

    // A wall clock time that the clocks skip is taken as the time that the clocks resume, and one that comes twice
    // is taken as the first of the two.
    private long toEpochMillis(final long localMillis) {
        final LocalDateTime localDateTime = LocalDateTime.ofEpochSecond(
                Math.floorDiv(localMillis, MILLIS_PER_SECOND),
                (int) Math.floorMod(localMillis, MILLIS_PER_SECOND) * 1_000_000,
                ZoneOffset.UTC);
        final ZoneOffsetTransition transition = zoneId.getRules().getTransition(localDateTime);
        if (transition != null && transition.isGap()) {
            return transition.getInstant().toEpochMilli();
        }
        return localDateTime.atZone(zoneId).toInstant().toEpochMilli();
    }

    @Override
    public String toString() {
        return "OldTimeWindows{"
               + "alignment=" + alignment
               + ", zoneId=" + zoneId
               + ", size=" + size
               + ", slide=" + slide
               + ", anchorMillis=" + anchorMillis
               + ", monthOffset=" + monthOffset
               + ", monthOffsetEarlier=" + monthOffsetEarlier
               + '}';
    }


    // --------------------------------------------------------------------------------


    // How windows of a unit were aligned.
    private enum Alignment {
        // Fixed lengths counted from the epoch.
        FIXED,
        // Whole days on the wall clock of the time zone.
        LOCAL_DAY,
        // Whole months of the calendar of the time zone.
        MONTH;

        private static Alignment of(final OldUnit unit) {
            return switch (unit) {
                case NANOSECONDS -> throw new IllegalArgumentException(
                        "Windows can't be given in nanoseconds; the smallest unit is milliseconds");
                case MILLISECONDS, SECONDS, MINUTES, HOURS -> FIXED;
                case DAYS, WEEKS -> LOCAL_DAY;
                case MONTHS, YEARS -> MONTH;
            };
        }
    }
}
