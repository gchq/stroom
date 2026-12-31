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

import java.text.ParseException;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.function.Supplier;

/// The shared part of `startOfHour()`, `startOfDay()`, `startOfWeek()`, `startOfMonth()`, `startOfQuarter()` and
/// `startOfYear()`, as "The time now" in `stroom-query-language/docs/types-and-comparisons.md` has it. Each takes
/// a datetime or a date, which is `now()` when it is left out, and a time zone, which is the context zone when it
/// is left out. The two are told apart by type: an argument of text is always read as a time zone.
abstract class AbstractStartOf extends AbstractCalendarFunction {

    static final String SUB_CATEGORY = "Variable";
    static final String VALUE_HELP = "The datetime or the date. It is now() if it is left out.";
    static final String ZONE_HELP = "The time zone of the clock: 'UTC', an offset such as '+01:00', or a place such "
                                    + "as 'Europe/London'. The time zone of the query if it is not given. An "
                                    + "argument of text is always read as a time zone.";

    private final ExpressionContext expressionContext;

    /// Creates the function.
    ///
    /// @param expressionContext The context of the expression, which has the time now and the context zone.
    /// @param name              The name the function was called by.
    AbstractStartOf(final ExpressionContext expressionContext, final String name) {
        super(expressionContext, name, 0, 2);
        this.expressionContext = expressionContext;
    }

    @Override
    public void setParams(final Param[] params) throws ParseException {
        // What has a better message than that of the types of the arguments is refused first.
        if (params.length > 0) {
            final Type type = StaticTypes.valueOf(params[0]);
            final Val sample = StaticTypes.sample(type);
            if (type == Type.DATE && typeOfDate() == null) {
                throw new ParseException(refuseDate(), 0);
            } else if (sample != null && sample.type().isValue() && type != Type.STRING && type != Type.DATE
                       && type != Type.DATETIME) {
                throw new ParseException(notTaken(sample), 0);
            }
        }
        super.setParams(params);
        if (params.length == 0) {
            // The start for the time now is on the clock of the query.
            needQueryZone();
        }
        // Text is always a time zone, so the text of a field as the only argument was probably meant as a value.
        if (params.length == 1 && isText(params[0]) && ConstantParam.isPerRow(params[0])
            && expressionContext != null) {
            expressionContext.getHints().add(
                    "The only argument of '" + name + "' is text, so is read as a time zone, and '" + name
                    + "' gives the start for the time now. If its value was meant, read the text, as in " + name
                    + "(parseDatetime(x))");
        }
    }

    @Override
    int getZonePos(final Param[] params) {
        if (params.length == 2) {
            return 1;
        }
        return params.length == 1 && isText(params[0])
                ? 0
                : NO_ZONE;
    }

    private static boolean isText(final Param param) {
        return param instanceof ValString || StaticTypes.valueOf(param) == Type.STRING;
    }

    @Override
    void checkConstant(final int pos, final Val val) {
        if (!(val instanceof ValDate) && !(val instanceof ValDateTime)) {
            throw new IllegalArgumentException(notTaken(val));
        }
    }

    @Override
    Val evaluate(final Val[] vals, final Supplier<ZoneId> zone) {
        if (vals.length == 0) {
            return ofDateTime(Now.instant(expressionContext), zone.get());
        }
        // Text is always a time zone, so an only value of a row whose type was not known is one if it is text,
        // and the start is that of the time now. A blank one gives null.
        if (params.length == 1 && vals.length == 1 && vals[0] instanceof ValString) {
            final ZoneId zoneId = UserTimeZoneUtil.dataZone(vals[0]);
            return zoneId == null
                    ? ValNull.INSTANCE
                    : ofDateTime(Now.instant(expressionContext), zoneId);
        }
        return switch (vals[0]) {
            case final ValDateTime dateTime -> ofDateTime(dateTime.toInstant(), zone.get());
            case final ValDate date -> ofDate(date.getDate(), zone);
            default -> throw new IllegalArgumentException(notTaken(vals[0]));
        };
    }

    private String notTaken(final Val val) {
        return ArgTypes.notTaken(name, val, "a date or a datetime", null)
               + (val instanceof ValString
                ? ". Read text, as in " + name + "(parseDatetime(x))"
                : "");
    }

    /// Gives the start for a datetime.
    ///
    /// @param instant The datetime.
    /// @param zone    The time zone of the clock.
    /// @return The start, which is a datetime.
    abstract Val ofDateTime(Instant instant, ZoneId zone);

    /// Gives the start for a date.
    ///
    /// @param date The date.
    /// @param zone Gets the time zone of the clock, which only the start of a day uses.
    /// @return The start.
    /// @throws IllegalArgumentException If the function takes no date.
    abstract Val ofDate(LocalDate date, Supplier<ZoneId> zone);

    /// Tells why a date is not taken, by a function that gives nothing for one.
    ///
    /// @return The message, which is fit to show the query's author.
    String refuseDate() {
        return ArgTypes.notTaken(name, StaticTypes.sample(Type.DATE), "a datetime", null);
    }

    /// Tells the type that the function gives for a date: a date, but for the start of a day, which is a
    /// datetime, and `null` where a date is not taken.
    ///
    /// @return The type.
    Type typeOfDate() {
        return Type.DATE;
    }

    @Override
    Type resultType() {
        if (params.length == 0 || getZonePos(params) == 0) {
            return Type.DATETIME;
        }
        final Type type = StaticTypes.valueOf(params[0]);
        if (type == Type.DATETIME) {
            return Type.DATETIME;
        }
        return type == Type.DATE
                ? typeOfDate()
                : null;
    }
}
