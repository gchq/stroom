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

package stroom.ai.impl.tools.timeline;

import stroom.ai.impl.tools.timeline.TimelineRun.Period;
import stroom.ai.impl.workspace.WorkspaceException;
import stroom.query.api.TimeRange;

import java.time.DayOfWeek;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.time.temporal.TemporalAdjusters;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.function.BooleanSupplier;

/// How long a timeline's period may be, and the periods either side of it (decided by the user 2026-11-29, after
/// chat 199's 30-day timeline drew no chart): at most [#MAX_UNASKED_DAYS] days unless the user agrees to more in the
/// tool's form (where no form can be shown, more is refused), and never more than [#MAX_DAYS]; the levels chart a row
/// a day up to [#MAX_DAY_ROWS] days, past that a row a week. The previous and next periods are the same length either
/// side of it, the next never past now, for the user's "previous period" and "next period".
final class TimelineWindow {

    /// The most days a timeline covers without the user agreeing to more.
    static final int MAX_UNASKED_DAYS = 30;
    /// The most days a timeline ever covers.
    static final int MAX_DAYS = 90;
    /// The most days the levels chart draws a row a day for; past them, a row a week.
    static final int MAX_DAY_ROWS = 7;
    /// The form's id.
    static final String FORM = "timeline-period";
    /// The form's answer that builds the whole period.
    static final String BUILD = "Build it";
    /// The form's answer that cancels the call.
    static final String CANCEL = "Cancel";
    /// What the tool says where the user cancels.
    static final String CANCELLED = "The user cancelled the timeline: the period was too long for them. Ask "
                                    + "which period they want.";

    private static final long HOUR_MS = 3_600_000L;
    private static final long DAY_MS = 24 * HOUR_MS;
    private static final DateTimeFormatter DATE = DateTimeFormatter.ofPattern("yyyy-MM-dd", Locale.ROOT);
    private static final DateTimeFormatter WEEK = DateTimeFormatter.ofPattern("EEE d MMM", Locale.ENGLISH);
    /// What starts the name of a week's row in the levels chart.
    static final String WEEK_PREFIX = "Week of ";

    private TimelineWindow() {
        // Static only.
    }

    /// @param fromMs A period's start.
    /// @param toMs   Its end.
    /// @return How many days it covers, a part day counted whole, an hour's give for a change of the clocks (so a
    /// period of 30 days over one is 30).
    static int days(final long fromMs, final long toMs) {
        final long length = Math.max(0, toMs - fromMs - HOUR_MS);
        return (int) Math.max(1, (length + DAY_MS - 1) / DAY_MS);
    }

    /// @param period A period.
    /// @return How many days it covers ([#days(long, long)]).
    static int days(final Period period) {
        return days(period.fromMs(), period.toMs());
    }

    /// Refuses a period past what the call may build: over [#MAX_DAYS] days always, over [#MAX_UNASKED_DAYS] days
    /// where the user can't be asked; each refusal offering the most recent days that may be built.
    ///
    /// @param period The period asked for.
    /// @param zone   The zone its dates are in.
    /// @param canAsk Whether the user can be asked in a form, asked only of a period past [#MAX_UNASKED_DAYS] days.
    /// @return True if the user must be asked first (over [#MAX_UNASKED_DAYS] days, a form can be shown).
    /// @throws WorkspaceException for a period that can't be built.
    static boolean check(final Period period, final ZoneId zone, final BooleanSupplier canAsk) {
        final int days = days(period);
        if (days > MAX_DAYS) {
            throw new WorkspaceException("The period covers " + days + " days; a timeline covers at most "
                                         + MAX_DAYS + " at a time. The most recent " + MAX_DAYS + ": "
                                         + bounds(last(period, MAX_DAYS, zone), zone) + ".");
        }
        if (days > MAX_UNASKED_DAYS) {
            if (!canAsk.getAsBoolean()) {
                throw new WorkspaceException("The period covers " + days + " days; past " + MAX_UNASKED_DAYS
                                             + " the user is asked in a chat's form, and none can be shown here. "
                                             + "The most recent " + MAX_UNASKED_DAYS + ": "
                                             + bounds(last(period, MAX_UNASKED_DAYS, zone), zone) + ".");
            }
            return true;
        }
        return false;
    }

    /// @param period A period over [#MAX_UNASKED_DAYS] days.
    /// @return What the user is asked of it.
    static String question(final Period period) {
        return "This covers " + days(period) + " days; build it?";
    }

    /// @param period A period over [#MAX_UNASKED_DAYS] days.
    /// @param zone   The zone its dates are in.
    /// @return The form's answers: build it, the [#MAX_UNASKED_DAYS] days ending its last day, or cancel.
    static List<String> options(final Period period, final ZoneId zone) {
        return List.of(BUILD, shorter(period, zone), CANCEL);
    }

    /// @param answer The user's answer, or null where they gave none.
    /// @param period The period asked for.
    /// @param zone   The zone its dates are in.
    /// @return The period to build: it, or its last [#MAX_UNASKED_DAYS] days; empty where the user cancelled.
    static Optional<Period> chosen(final String answer, final Period period, final ZoneId zone) {
        if (BUILD.equals(answer)) {
            return Optional.of(period);
        } else if (shorter(period, zone).equals(answer)) {
            return Optional.of(last(period, MAX_UNASKED_DAYS, zone));
        }
        return Optional.empty();
    }

    /// @param period A period.
    /// @param days   How many days to keep.
    /// @param zone   The zone its dates are in.
    /// @return Its last `days` days: ending as it does, starting that many days before (on the zone's clock).
    static Period last(final Period period, final int days, final ZoneId zone) {
        final long from = Instant.ofEpochMilli(period.toMs()).atZone(zone).minusDays(days).toInstant()
                .toEpochMilli();
        return of(Math.max(from, period.fromMs()), period.toMs());
    }

    /// @param period The period built.
    /// @param zone   The zone its dates are in.
    /// @param nowMs  Now.
    /// @return The previous and next periods, the same length either side of it (the next ending at now at the
    /// latest), as the call's arguments, for the user's "previous period" and "next period"; the next left out
    /// where the period reaches now.
    static String around(final Period period, final ZoneId zone, final long nowMs) {
        final ZonedDateTime from = Instant.ofEpochMilli(period.fromMs()).atZone(zone);
        final ZonedDateTime to = Instant.ofEpochMilli(period.toMs()).atZone(zone);
        final long length = period.toMs() - period.fromMs();
        // Whole days moved on the zone's clock where the period is of whole days, so a change of the clocks doesn't
        // shift it off midnight.
        final boolean wholeDays = isMidnight(from) && isMidnight(to);
        final int days = days(period);
        final long previousFrom = wholeDays
                ? from.minusDays(days).toInstant().toEpochMilli()
                : period.fromMs() - length;
        final StringBuilder sb = new StringBuilder("Previous period: ").append(bounds(of(previousFrom,
                period.fromMs()), zone));
        if (period.toMs() < nowMs) {
            final long nextTo = Math.min(nowMs, wholeDays
                    ? to.plusDays(days).toInstant().toEpochMilli()
                    : period.toMs() + length);
            sb.append("; next period: ").append(bounds(of(period.toMs(), nextTo), zone));
        }
        return sb.append(" (the same length; for \"previous period\" or \"next period\").").toString();
    }

    /// @param dayMs A time in the levels chart.
    /// @param zone  The zone its rows are in.
    /// @return The name of its week's row: the week's Monday, e.g. `Week of 2026-10-05` (the chat's chart shows
    /// it as "Week of Mon 5 Oct").
    static String week(final long dayMs, final ZoneId zone) {
        final LocalDate monday = Instant.ofEpochMilli(dayMs).atZone(zone).toLocalDate()
                .with(TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY));
        return WEEK_PREFIX + DATE.format(monday);
    }

    /// @param period A period.
    /// @return True if the levels chart draws it a row a week (over [#MAX_DAY_ROWS] days).
    static boolean byWeek(final Period period) {
        return days(period) > MAX_DAY_ROWS;
    }

    // The form's answer for the shorter period: the 30 days ending the period's last day.
    private static String shorter(final Period period, final ZoneId zone) {
        return MAX_UNASKED_DAYS + " days ending " + WEEK.format(lastDay(period, zone)) + " "
               + lastDay(period, zone).getYear();
    }

    // The last day a period covers (its end's day, or the day before where it ends at midnight).
    private static LocalDate lastDay(final Period period, final ZoneId zone) {
        return Instant.ofEpochMilli(period.toMs() - 1).atZone(zone).toLocalDate();
    }

    // A period as the call's arguments: dates (the end's day included) where it is of whole days in the zone,
    // else times with their offset.
    private static String bounds(final Period period, final ZoneId zone) {
        final ZonedDateTime from = Instant.ofEpochMilli(period.fromMs()).atZone(zone);
        final ZonedDateTime to = Instant.ofEpochMilli(period.toMs()).atZone(zone);
        if (isMidnight(from) && isMidnight(to)) {
            return "timeFrom " + DATE.format(from) + ", timeTo " + DATE.format(lastDay(period, zone));
        }
        return "timeFrom " + from.toOffsetDateTime() + ", timeTo " + to.toOffsetDateTime();
    }

    private static boolean isMidnight(final ZonedDateTime time) {
        return time.toLocalTime().toNanoOfDay() == 0;
    }

    private static Period of(final long fromMs, final long toMs) {
        return new Period(fromMs, toMs, new TimeRange(null, Instant.ofEpochMilli(fromMs).toString(),
                Instant.ofEpochMilli(toMs).toString()));
    }
}
