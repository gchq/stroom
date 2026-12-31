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
import stroom.query.language.types.TextReading;

import java.text.ParseException;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.ZoneOffset;

@SuppressWarnings("unused") //Used by FunctionFactory
@FunctionDef(
        name = DateFunction.NAME,
        commonCategory = FunctionCategory.DATE,
        commonSubCategories = "Calendar",
        commonReturnType = ValDate.class,
        commonReturnDescription = "The date, a day with no time and no time zone.",
        signatures = {
                @FunctionSignature(
                        description = "Makes a date from constant text, as in date('2024-07-01'). The text is a 4 "
                                      + "digit year, a month and a day, and nothing else, and is checked when the "
                                      + "query is compiled. There is no literal of a date, so a bare 2024-07-01 is "
                                      + "refused. The text of a field is read by parseDate().",
                        args = @FunctionArg(
                                name = "text",
                                argType = ValString.class,
                                description = "Constant text of a date, such as '2024-07-01'.")),
                @FunctionSignature(
                        description = "Makes a date from a year, a month and a day, as in date(2024, 7, 1). A day "
                                      + "that the calendar doesn't have, as date(2024, 2, 30), is refused for "
                                      + "constants and is an error for the row otherwise.",
                        args = {
                                @FunctionArg(
                                        name = "year",
                                        argType = ValLong.class,
                                        description = "The year, from 1 to 9999."),
                                @FunctionArg(
                                        name = "month",
                                        argType = ValLong.class,
                                        description = "The month, from 1 to 12."),
                                @FunctionArg(
                                        name = "day",
                                        argType = ValLong.class,
                                        description = "The day of the month, from 1.")}),
                @FunctionSignature(
                        description = "Gives the day of a datetime in a time zone, as in date(EventTime) and "
                                      + "date(EventTime, 'Europe/London'). A date is given back as it is.",
                        args = {
                                @FunctionArg(
                                        name = "datetime",
                                        argType = ValDateTime.class,
                                        description = "The datetime."),
                                @FunctionArg(
                                        name = "timezone",
                                        argType = ValString.class,
                                        isOptional = true,
                                        description = "The time zone, e.g. 'Europe/London'. The time zone of the "
                                                      + "query if it is not given.")})})
class DateFunction extends AbstractConstructorFunction {

    static final String NAME = "date";
    private static final int PARTS = 3;
    private static final String[] PART_NAMES = {"year", "month", "day"};
    private static final int MIN_YEAR = 1;
    private static final int MAX_YEAR = 9999;

    private static final int MAX_PART = 99;

    private final QueryZone queryZone;

    /// Creates the function.
    ///
    /// @param expressionContext The context of the expression, such as the time zone of the query.
    /// @param name              The name the function was called by.
    public DateFunction(final ExpressionContext expressionContext, final String name) {
        super(name, 1, PARTS);
        queryZone = new QueryZone(expressionContext);
    }

    @Override
    void check(final Param[] params) throws ParseException {
        if (params.length == 2) {
            checkConstantZone(params, 1);
        }
        if (params.length == 2 && params[0] instanceof final ValString text) {
            throw new ParseException("A date takes no time zone, as its text has none to apply. Write " + NAME
                                     + "('" + text + "')", 0);
        }
    }

    @Override
    Val make(final Val[] vals) {
        if (vals.length == PARTS) {
            return fromParts(vals);
        }
        return switch (vals[0]) {
            case final ValDate date when vals.length == 1 -> date;
            case final ValDate ignored -> throw new IllegalArgumentException(
                    "A date takes no time zone, as it is a day with no time. Write " + NAME + "(x)");
            case final ValDateTime dateTime -> {
                final ZoneId zone = vals.length == 2
                        ? zone(1, vals[1])
                        : queryZone.get();
                // A blank zone from a field gives null.
                yield zone == null
                        ? ValNull.INSTANCE
                        : Casts.toDate(dateTime, () -> zone);
            }
            case final ValString text when vals.length == 2 && isConstant(0) -> throw new IllegalArgumentException(
                    "A date takes no time zone, as its text has none to apply. Write " + NAME + "('" + text + "')");
            case final ValString text when isConstant(0) -> fromText(text.toString());
            case final ValString ignored -> throw textOfField("parseDate()");
            default -> throw new IllegalArgumentException(
                    "'" + name + "' takes constant text of a date, a datetime, or a year, a month and a day, and "
                    + "not " + Casts.lowerArticle(vals[0].type()));
        };
    }

    private Val fromText(final String text) {
        final TextReading<LocalDate> reading = TextReader.date(text);
        if (reading.isBad()) {
            // Text of a datetime is told how its day is got.
            if (TextReader.dateTime(text, () -> ZoneOffset.UTC).value() != null) {
                throw new IllegalArgumentException("'" + text.strip() + "' has a time, so is not a date. Its day is "
                                                   + NAME + "(datetime('" + text.strip() + "'))");
            }
            throw new IllegalArgumentException(reading.reason());
        }
        return reading.value() == null
                ? ValNull.INSTANCE
                : ValDate.create(reading.value());
    }

    private Val fromParts(final Val[] vals) {
        final int year = AbstractCalendarFunction.toInt(vals[0], PART_NAMES[0]);
        final int month = AbstractCalendarFunction.toInt(vals[1], PART_NAMES[1]);
        final int day = AbstractCalendarFunction.toInt(vals[2], PART_NAMES[2]);
        if (year < MIN_YEAR || year > MAX_YEAR) {
            throw new IllegalArgumentException("The year " + year + " is not in the years 1 to 9999");
        }
        final String text = String.format("%04d-%02d-%02d", year, month, day);
        // A part of more than two digits would not be read as the part that it is.
        final TextReading<LocalDate> reading = month < 0 || day < 0 || month > MAX_PART || day > MAX_PART
                ? TextReading.bad("'" + NAME + "(" + year + ", " + month + ", " + day + ")' is not a day that the "
                                  + "calendar has")
                : TextReader.date(text);
        if (reading.value() == null) {
            throw new IllegalArgumentException(reading.reason());
        }
        return ValDate.create(reading.value());
    }
}
