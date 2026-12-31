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

import java.util.HashMap;
import java.util.Locale;
import java.util.Map;

/// The names that were functions once and are not now, and the names of other languages for what StroomQL writes
/// another way, each with what to write in its place, so that one is refused with that and never as an unknown
/// function. It is the one table of them.
final class RemovedFunctions {

    private static final Map<String, String> HINTS = new HashMap<>();

    static {
        put("makeDate", "A date is made from a year, a month and a day by date(y, m, d)");
        put("makeDateTime", "A datetime is made from numbers by atTime(date(y, m, d), duration(h, m, s)), and "
                            + "from constant text by datetime('2024-07-01T09:30:00Z')");
        put("makePeriod", "A period is made from years, months and days by period(Y, M, D)");
        put("makeDuration", "A duration is made from hours, minutes and seconds by duration(h, m, s)");

        // The time now.
        put("ago", "The time that was a duration or a period before now is now() - x, as in now() - 1h or "
                   + "now() - P1D");
        put("day", "The start of today is startOfDay(), and the date now is today()");
        put("week", "The start of this week is startOfWeek()");
        put("month", "The start of this month is startOfMonth()");
        put("year", "The start of this year is startOfYear()");
        put("hour", "The start of this hour is startOfHour()");
        put("minute", "The start of this minute is floor(now(), 1m)");
        put("second", "The start of this second is floor(now(), 1s)");
        put("startOfMinute", "The start of a minute is floor(x, 1m)");
        put("startOfSecond", "The start of a second is floor(x, 1s)");
        for (final String unit : new String[]{"Hour", "Day", "Week", "Month", "Quarter", "Year"}) {
            put("endOf" + unit, "The end of a unit is the start of the next, which leaves no doubt over its last "
                                + "instant: the end of a day is startOfDay(date(x) + P1D), the end of today is "
                                + "startOfDay(today() + P1D), and before the end of this month is "
                                + "Time < startOfMonth() + P1M");
        }

        // Calendar steps.
        put("datetime_add", calendarStep());
        put("dateAdd", calendarStep());
        put("subtractPeriod", "A period is taken away by adding a negative one, as in "
                              + "addPeriod(now(), -P1M, 'UTC'), or by now() - P1M");

        // Rounding to a unit.
        putRounders("Day", "P1D", true);
        putRounders("Week", "P1W", true);
        putRounders("Month", "P1M", true);
        putRounders("Year", "P1Y", true);
        putRounders("Minute", "1m", false);
        putRounders("Second", "1s", false);
        put("floorHour", "The start of the local hour is startOfHour(x), which is floorClock(x, 1h), and real "
                         + "hours are floor(x, 1h)");
        put("ceilingHour", "The next local hour is ceilingClock(x, 1h), and real hours are ceiling(x, 1h)");
        put("roundHour", "The nearest real hour is round(x, 1h), which goes up at a tie. The local hour is "
                         + "floorClock(x, 1h) or ceilingClock(x, 1h)");

        // Rounding to a size.
        putSized("floor", "floorClock(x, 6h)");
        putSized("ceiling", "ceilingClock(x, 6h)");
        putSized("round", "floorClock(x, 6h) or ceilingClock(x, 6h)");
        // Worded so that it stays true once bin() of a number is built.
        put("bin", "A date, a datetime or a duration is put in buckets by floor(x, size)");
        put("roundClock", "The boundaries of the local clock are floorClock(x, size) and "
                          + "ceilingClock(x, size), and the nearest multiple of real time is round(x, size)");
    }

    private RemovedFunctions() {
    }

    private static void put(final String name, final String hint) {
        HINTS.put(name.toLowerCase(Locale.ROOT), "'" + name + "' is not a function. " + hint);
    }

    private static String calendarStep() {
        return "A step of the calendar is addPeriod(x, period[, zone]), or '+' with a period, as in "
               + "Time + n * P1M, and exact time is '+' with a duration, as in Time + n * 1d";
    }

    private static void putRounders(final String unit, final String size, final boolean calendar) {
        final String counted = calendar
                ? ", which is counted on the local calendar"
                : "";
        put("floor" + unit, "Write floor(x, " + size + ")" + counted);
        put("ceiling" + unit, "Write ceiling(x, " + size + ")" + counted);
        put("round" + unit, "Write round(x, " + size + ")" + (calendar
                ? ", which is counted on the local calendar and goes up at a tie"
                : ", which goes up at a tie"));
    }

    private static void putSized(final String mode, final String clock) {
        put(mode + "Time", "Write " + mode + "(x, size), where the size is a duration, as 15m, for exact time, "
                           + "or a period, as P1D, for the local calendar. Readings of the local clock are "
                           + "counted by " + clock);
    }

    /// Gets what to write in place of a name that was a function once.
    ///
    /// @param name The name, in any case.
    /// @return The message, which is fit to show the query's author, or `null` if the name was never a function
    ///         that has been removed.
    static String hint(final String name) {
        return HINTS.get(name.toLowerCase(Locale.ROOT));
    }
}
