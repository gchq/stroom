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

import stroom.query.language.functions.TimeRounder.Mode;

import java.text.ParseException;
import java.time.Duration;
import java.time.ZoneId;
import java.util.function.Supplier;

/// The shared part of `floorClock()` and `ceilingClock()`, which move a datetime onto a boundary that is counted
/// by readings of the local clock, as "Buckets on the local clock" in
/// `stroom-query-language/docs/types-and-comparisons.md` has it. The start and the time zone are each optional,
/// and are told apart by type: the start is a duration, and the time zone is text.
abstract class AbstractClockFunction extends AbstractCalendarFunction {

    static final String VALUE_HELP = "The datetime. A date is refused, as it has no time of day.";
    static final String SIZE_HELP = "The size of a bucket: a positive duration that divides 24 hours, e.g. 15m, "
                                    + "90m or 8h.";
    static final String START_HELP = "The first boundary of each day: a duration from 0s up to, and not "
                                     + "including, 24h. It is 0s if it is not given.";
    static final String ZONE_HELP = "The time zone of the clock: 'UTC', an offset such as '+01:00', or a place such "
                                    + "as 'Europe/London'. The time zone of the query if it is not given.";
    private static final int SIZE_POS = 1;
    private static final int START_POS = 2;
    private static final int ZONE_POS = 3;

    /// Creates the function.
    ///
    /// @param expressionContext The context of the expression, which has the context zone.
    /// @param name              The name the function was called by.
    AbstractClockFunction(final ExpressionContext expressionContext, final String name) {
        super(expressionContext, name, 2, 4);
    }

    /// Gets which boundary a datetime is moved to.
    ///
    /// @return [Mode#FLOOR] or [Mode#CEILING].
    abstract Mode getMode();

    @Override
    public void setParams(final Param[] params) throws ParseException {
        // A date is refused with what to write, and not only with the type that is taken.
        if (params.length > 0 && StaticTypes.valueOf(params[0]) == Type.DATE) {
            throw new ParseException(notADateTime(StaticTypes.sample(Type.DATE)), 0);
        }
        super.setParams(params);
    }

    // With three arguments the third is a time zone if it is text, and else the start.
    @Override
    int getZonePos(final Param[] params) {
        if (params.length > ZONE_POS) {
            return ZONE_POS;
        }
        return params.length > START_POS
               && (params[START_POS] instanceof ValString || StaticTypes.valueOf(params[START_POS]) == Type.STRING)
                ? START_POS
                : NO_ZONE;
    }

    @Override
    void checkConstant(final int pos, final Val val) {
        if (pos == SIZE_POS) {
            TimeRounder.checkClock(name, toDuration(val, "size"), Duration.ZERO);
        } else if (pos == START_POS) {
            TimeRounder.checkClock(name, Duration.ofHours(1), toDuration(val, "start"));
        } else if (pos == 0 && !(val instanceof ValDateTime)) {
            throw new IllegalArgumentException(notADateTime(val));
        }
    }

    private Duration toDuration(final Val val, final String what) {
        if (val instanceof final ValDuration duration) {
            return duration.toDuration();
        }
        throw new IllegalArgumentException("The " + what + " of '" + name + "' is a duration, and not "
                                           + Casts.lowerArticle(val.type())
                                           + (val instanceof ValString
                ? ". Read text, as in parseDuration(x)"
                : ""));
    }

    private String notADateTime(final Val val) {
        return val instanceof ValDate
                ? "A date has no time of day, so '" + name + "' takes a datetime. The start of its day is "
                  + "startOfDay(Day)"
                : ArgTypes.notTaken(name, val, "a datetime", null);
    }

    @Override
    Val evaluate(final Val[] vals, final Supplier<ZoneId> zone) {
        if (!(vals[0] instanceof final ValDateTime dateTime)) {
            throw new IllegalArgumentException(notADateTime(vals[0]));
        }
        final Duration size = toDuration(vals[SIZE_POS], "size");
        // A third and last value of a row whose type was not known is a time zone if it is text. Before a time
        // zone it is the start, which text is not.
        if (params.length == START_POS + 1 && vals.length > START_POS && vals[START_POS] instanceof ValString) {
            final ZoneId zoneId = UserTimeZoneUtil.dataZone(vals[START_POS]);
            return zoneId == null
                    ? ValNull.INSTANCE
                    : ValDateTime.create(TimeRounder.onClock(
                            getMode(), name, dateTime.toInstant(), size, Duration.ZERO, zoneId));
        }
        final Duration start = vals.length > START_POS
                ? toDuration(vals[START_POS], "start")
                : Duration.ZERO;
        return ValDateTime.create(TimeRounder.onClock(getMode(), name, dateTime.toInstant(), size, start, zone.get()));
    }
}
