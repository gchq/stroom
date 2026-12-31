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
import java.time.Instant;
import java.time.ZoneId;

@SuppressWarnings("unused") //Used by FunctionFactory
@FunctionDef(
        name = DatetimeFunction.NAME,
        commonCategory = FunctionCategory.DATE,
        commonSubCategories = "Calendar",
        commonReturnType = ValDateTime.class,
        commonReturnDescription = "The datetime, an instant.",
        signatures = @FunctionSignature(
                description = "Makes a datetime from constant text in ISO 8601, as in "
                              + "datetime('2024-07-01T09:30:00Z'). The text is a date, a T or one space, hours and "
                              + "minutes, and after them, if it has them, seconds, a fraction of 1 to 9 digits, an "
                              + "offset and a zone in brackets. Text with an offset is that instant. Text with none "
                              + "is the reading of a clock, in the time zone that is given or else that of the "
                              + "query. It is checked when the query is compiled. There is no literal of a "
                              + "datetime, so a bare 2024-07-01T09:30:00Z is refused. Date-only text is refused: "
                              + "write startOfDay(date('2024-07-01')). The text of a field is read by "
                              + "parseDatetime().",
                args = {
                        @FunctionArg(
                                name = "text",
                                argType = ValString.class,
                                description = "Constant text of a datetime, such as '2024-07-01T09:30:00Z'."),
                        @FunctionArg(
                                name = "timezone",
                                argType = ValString.class,
                                isOptional = true,
                                description = "The time zone of text that has no offset, e.g. 'Europe/Paris'. It "
                                              + "is refused beside text that has an offset or a zone of its "
                                              + "own.")}))
class DatetimeFunction extends AbstractConstructorFunction {

    static final String NAME = "datetime";

    private final ExpressionContext expressionContext;
    private final QueryZone queryZone;

    /// Creates the function.
    ///
    /// @param expressionContext The context of the expression, such as the time zone of the query.
    /// @param name              The name the function was called by.
    public DatetimeFunction(final ExpressionContext expressionContext, final String name) {
        super(name, 1, 2);
        this.expressionContext = expressionContext;
        queryZone = new QueryZone(expressionContext);
    }

    @Override
    void check(final Param[] params) throws ParseException {
        checkConstantZone(params, 1);
    }

    @Override
    Val make(final Val[] vals) {
        return switch (vals[0]) {
            case final ValDateTime dateTime when vals.length == 1 -> dateTime;
            case final ValDateTime ignored -> throw new IllegalArgumentException(
                    "A datetime has no time zone, so '" + name + "' takes none beside one. Its text in a time zone "
                    + "is formatDatetime(x, 'iso', zone)");
            case final ValDate ignored -> throw new IllegalArgumentException(
                    "'" + name + "' doesn't take a date, as the instant that is chosen from a day must be seen. "
                    + "Write startOfDay(x), or atTime(x, …) for a time of that day");
            case final ValString text when isConstant(0) -> fromText(text.toString(), vals);
            case final ValString ignored -> throw textOfField("parseDatetime()");
            default -> throw new IllegalArgumentException(
                    "'" + name + "' takes constant text of a datetime, and not "
                    + Casts.lowerArticle(vals[0].type()) + ". A number becomes a datetime by fromEpoch(n * 1ms)");
        };
    }

    private Val fromText(final String text, final Val[] vals) {
        final ZoneId given = vals.length == 2
                ? zone(1, vals[1])
                : null;
        if (vals.length == 2 && given == null) {
            // A blank zone from a field gives null.
            return ValNull.INSTANCE;
        }
        final boolean[] zoneUsed = new boolean[1];
        final TextReading<Instant> reading = TextReader.dateTime(text, () -> {
            zoneUsed[0] = true;
            return given != null
                    ? given
                    : queryZone.get();
        });
        if (reading.isBad()) {
            throw new IllegalArgumentException(reading.reason());
        } else if (reading.value() == null) {
            return ValNull.INSTANCE;
        } else if (vals.length == 2 && !zoneUsed[0]) {
            throw new IllegalArgumentException("'" + text.strip() + "' has an offset or a zone of its own, so the "
                                               + "time zone " + vals[1] + " could never apply. Leave it out");
        }
        if (reading.note() != null && expressionContext != null) {
            expressionContext.getHints().add(reading.note());
        }
        return ValDateTime.create(reading.value());
    }
}
