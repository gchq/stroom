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

import java.text.ParseException;
import java.time.DateTimeException;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.function.Supplier;

@SuppressWarnings("unused") //Used by FunctionFactory
@FunctionDef(
        name = ToDateTime.NAME,
        commonCategory = FunctionCategory.CAST,
        commonReturnType = ValDateTime.class,
        commonReturnDescription = "The value as a datetime, or null if it can't be read as one.",
        signatures = @FunctionSignature(
                description = "Converts a value to a datetime. Text is ISO 8601, a date with an optional time and " +
                              "offset, such as '2024-07-01T09:30:00Z', and null if it isn't one. " +
                              DateReader.TEXT_HELP + " Data that doesn't say its time zone is in UTC, as a cast in " +
                              "Kusto is, so that it doesn't depend on who reads it. A date is its midnight. A " +
                              "number is refused: use fromEpoch(x, 'ms') for milliseconds since 1970.",
                args = {
                        @FunctionArg(
                                name = "value",
                                argType = Val.class,
                                description = "Field, the result of another function or a constant."),
                        @FunctionArg(
                                name = "timezone",
                                argType = ValString.class,
                                isOptional = true,
                                description = "The time zone, e.g. 'Europe/London', which can be a field. The time " +
                                              "zone of the query if it is not given. Text with no offset, " +
                                              "and a date, are in it.")}))
class ToDateTime extends AbstractCalendarFunction {

    static final String NAME = "toDateTime";

    /// Creates the function.
    ///
    /// @param expressionContext The context of the expression, such as the time zone of the query.
    /// @param name              The name the function was called by.
    public ToDateTime(final ExpressionContext expressionContext, final String name) {
        super(expressionContext, name, 1, 2);
    }

    @Override
    public void setParams(final Param[] params) throws ParseException {
        super.setParams(params);
        refuseBlank(params[0], Type.DATETIME);
    }

    @Override
    boolean zoneAppliesToDates() {
        // The zone picks the instant that the day starts at.
        return true;
    }

    @Override
    int getZonePos(final Param[] params) {
        return 1;
    }

    @Override
    boolean isDate(final int pos) {
        return pos == 0;
    }

    @Override
    void checkConstant(final int pos, final Val val) {
        if (pos == 0) {
            check(Casts.toDateTime(val, () -> ZoneOffset.UTC, () -> ZoneOffset.UTC), val, Type.DATETIME);
        }
    }

    @Override
    Instant readWritten(final ValString text, final Supplier<ZoneId> zone) {
        final Instant instant = TextReader.readDateTime(text.toString(), zone);
        if (instant == null) {
            // One that is only out of range in the time zone of the query, such as the first hour of the year 1 an
            // hour east of UTC.
            throw new DateTimeException(TextReader.readDateTime(text.toString(), ZoneOffset.UTC) != null
                    ? "'" + text + "' is not in the years 1 to 9999"
                    : "'" + text + "' can't be read as a datetime");
        }
        return instant;
    }

    @Override
    Val evaluate(final Val[] vals, final Supplier<ZoneId> zone) {
        return Casts.toDateTime(vals[0], zone, DateReader.textZone(zone));
    }

    /// Reports blank text written as a constant, which the function would make null in every row.
    ///
    /// @param param The parameter.
    /// @param to    The type it is cast to.
    /// @throws ParseException If it is blank text.
    static void refuseBlank(final Param param, final Type to) throws ParseException {
        if (param instanceof final ValString text && text.toString().isBlank()) {
            throw new ParseException("'" + text + "' can't be read as " + Casts.lowerArticle(to), 0);
        }
    }

    /// Reports a constant that can't be cast, as one that would be null or an error in every row.
    ///
    /// @param cast The cast of the constant.
    /// @param val  The constant.
    /// @param to   The type it was cast to.
    /// @throws IllegalArgumentException If it can't be cast.
    static void check(final Val cast, final Val val, final Type to) {
        if (cast instanceof final ValErr err) {
            throw new IllegalArgumentException(err.getMessage());
        } else if (cast.type().isNull()) {
            throw new IllegalArgumentException(Casts.cantCast(val, to));
        }
    }
}
