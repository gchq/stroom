/*
 * Copyright 2020 Crown Copyright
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

import stroom.query.language.functions.FormatterCache.Mode;
import stroom.query.language.functions.ref.StoredValues;

import java.text.ParseException;
import java.time.DateTimeException;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.function.Supplier;

@SuppressWarnings("unused") //Used by FunctionFactory
@FunctionDef(
        name = ParseDate.NAME,
        commonCategory = FunctionCategory.DATE,
        commonReturnType = ValDateTime.class,
        commonReturnDescription = "The date and time.",
        signatures = {
                @FunctionSignature(
                        args = @FunctionArg(
                                name = "dateString",
                                argType = {ValString.class, ValDate.class},
                                description = "The date string, e.g. '2014-02-22'"),
                        description = "Parse dateString as an ISO 8601 date with an optional time " +
                                "and offset, e.g. '2014-02-22T12:12:12.888Z' or '2014-02-22'. " +
                                DateReader.TEXT_HELP + " A date such as 2014-02-22 is its midnight. A number is " +
                                "refused: give it its unit, as in fromEpoch(x, 'ms')."),
                @FunctionSignature(
                        args = {
                                @FunctionArg(
                                        name = "dateString",
                                        argType = {ValString.class, ValDate.class},
                                        description = "The date string, e.g. '2014 02 22'"),
                                @FunctionArg(
                                        name = "pattern",
                                        argType = ValString.class,
                                        description = "The format pattern, e.g. 'yyyy MM dd'. Parts in square " +
                                                "brackets are optional, e.g. 'yyyy-MM-dd[ HH:mm]'.")},
                        description = "Parse dateString using the supplied date format pattern. If dateString " +
                                      "has no offset then it is as for the first form. Give a time zone to read it " +
                                      "in another."),
                @FunctionSignature(
                        args = {
                                @FunctionArg(
                                        name = "dateString",
                                        argType = {ValString.class, ValDate.class},
                                        description = "The date string, e.g. '2014 02 22'"),
                                @FunctionArg(
                                        name = "pattern",
                                        argType = ValString.class,
                                        description = "The format pattern, e.g. 'yyyy MM dd'. Parts in square " +
                                                "brackets are optional, e.g. 'yyyy-MM-dd[ HH:mm]'."),

                                @FunctionArg(
                                        name = "timezone",
                                        argType = ValString.class,
                                        description = "The time zone: 'UTC', an offset such as '+04:00', or a " +
                                                "place such as 'Europe/London', spelled exactly. Short names " +
                                                "such as 'BST' and 'EST' are refused, as they mean different " +
                                                "things to different people. It can be a field, which is read " +
                                                "more widely, as data is: any id of the tz database, 'Z', or an " +
                                                "offset such as '+0400'. A blank or null one gives null."),
                        },
                        description = "Parse dateString using the supplied date format pattern. If dateString " +
                                      "has no offset then it is in the supplied timezone.")})
class ParseDate extends AbstractFunction {

    static final String NAME = "parseDate";

    private final ExpressionContext expressionContext;
    // Null if there is no pattern.
    private DateTimeFormatter formatter;
    private Supplier<ZoneId> zone;
    private Function zoneFunction;

    private Generator gen;
    private Function function;
    private boolean hasAggregate;

    public ParseDate(final ExpressionContext expressionContext, final String name) {
        super(name, 1, 3);
        this.expressionContext = expressionContext;
    }

    @Override
    public void setParams(final Param[] params) throws ParseException {
        super.setParams(params);

        try {
            if (params.length >= 2) {
                final String pattern = ParamParseUtil.parseStringParam(params, 1, name);
                formatter = FormatterCache.getFormatter(pattern, Mode.PARSE);
            }
            if (params.length >= 3 && params[2] instanceof final Function func) {
                zoneFunction = func;
            } else if (params.length >= 3 && !((Val) params[2]).type().isValue()) {
                // A null time zone gives null, and an error that error, for each row.
                zoneFunction = new StaticValueFunction((Val) params[2]);
            } else if (params.length >= 3) {
                final ZoneId zoneId = FormatterCache.getZoneId(ParamParseUtil.parseStringParam(params, 2, name));
                zone = () -> zoneId;
            } else if (params.length == 2 && FormatterCache.isMarkedUtc(params[1].toString())) {
                // The text says that it is in UTC, so the time must be.
                zone = () -> ZoneOffset.UTC;
            } else {
                // Text in a field is data, so in UTC, and text written in the expression is in the time zone of the
                // query, as DateReader.textZone and authorZone say.
                zone = new QueryZone(expressionContext);
            }

            final Param param = params[0];
            if (param instanceof Function) {
                function = (Function) param;
                hasAggregate = function.hasAggregate();
            } else {
                // Report a mistake now, rather than as an error in every row.
                // Written in the expression, so in the time zone of the query, or the one that is given.
                final Val val = parse((Val) param, formatter, zoneFunction == null
                        ? DateReader.authorZone(zone)
                        : () -> ZoneOffset.UTC);
                if (zoneFunction == null) {
                    gen = new StaticValueFunction(val).createGenerator();
                } else {
                    // The time zone may be different in each row.
                    function = new StaticValueFunction((Val) param);
                }
            }
        } catch (final DateTimeException | IllegalArgumentException | ArithmeticException e) {
            throw new ParseException(e.getMessage(), 0);
        }
    }

    // Reads a value as a date. Without a pattern it can be text or a date, and a number is refused. A pattern is of
    // text.
    private static Val parse(final Val val,
                             final DateTimeFormatter formatter,
                             final Supplier<ZoneId> zone) {
        if (!val.type().isValue()) {
            return val;
        }
        final String text = val.toString();
        if (val instanceof ValDate) {
            // A day is its midnight in the time zone of the query, or one that is given, and not text.
            return ValDateTime.create(DateReader.readInstant(val, zone));
        } else if (!(val instanceof ValString) || text == null) {
            // A number is made a datetime by a function that says its unit, such as fromEpoch(x, 'ms').
            throw new DateTimeException(ArgTypes.notTaken(NAME, val, "text", null));
        } else if (text.isBlank()) {
            return ValNull.INSTANCE;
        } else if (formatter != null) {
            // Not trimmed, as a pattern may have spaces at its start or end.
            return ValDateTime.create(DateUtil.parseInstant(text, formatter, zone));
        }
        return ValDateTime.create(DateReader.parseDate(text.trim(), zone));
    }

    @Override
    public Generator createGenerator() {
        if (gen != null) {
            return gen;
        }

        // A time zone that is a query parameter is written by the query's author, as a constant is, so is in one of
        // the three forms of a zone. One from a field is data, and is read more widely for each row.
        if (zoneFunction != null) {
            final String refusal = UserTimeZoneUtil.writtenZoneRefusal(zoneFunction);
            if (refusal != null) {
                return new StaticValueGen(ValErr.create(refusal));
            }
        }
        final Generator childGenerator = function.createGenerator();
        return zoneFunction == null
                // A query parameter is written by the query's author, as a constant is.
                ? new Gen(new Generator[]{childGenerator}, formatter, DateReader.isWritten(function)
                ? DateReader.authorZone(zone)
                : zone)
                : new Gen(new Generator[]{childGenerator, zoneFunction.createGenerator()}, formatter, null);
    }

    @Override
    public boolean hasAggregate() {
        return hasAggregate || (zoneFunction != null && zoneFunction.hasAggregate());
    }

    @Override
    public boolean requiresChildData() {
        return (function != null && function.requiresChildData())
               || (zoneFunction != null && zoneFunction.requiresChildData());
    }

    private static final class Gen extends AbstractManyChildGenerator {

        private final DateTimeFormatter formatter;
        private final Supplier<ZoneId> zone;

        Gen(final Generator[] childGenerators,
            final DateTimeFormatter formatter,
            final Supplier<ZoneId> zone) {
            super(childGenerators);
            this.formatter = formatter;
            this.zone = zone;
        }

        @Override
        public Val eval(final StoredValues storedValues, final Supplier<ChildData> childDataSupplier) {
            final Val val = childGenerators[0].eval(storedValues, childDataSupplier);
            final Val zoneVal = childGenerators.length > 1
                    ? childGenerators[1].eval(storedValues, childDataSupplier)
                    : null;
            final Val notAValue = zoneVal == null
                    ? ArgTypes.notAValue(val)
                    : ArgTypes.notAValue(val, zoneVal);
            if (notAValue != null) {
                return notAValue;
            } else if (DateReader.isBlank(val)) {
                return ValNull.INSTANCE;
            }

            Supplier<ZoneId> rowZone = zone;
            if (zoneVal != null) {
                try {
                    // A zone from a field is data, and a blank one gives null.
                    final ZoneId rowZoneId = UserTimeZoneUtil.dataZone(zoneVal);
                    if (rowZoneId == null) {
                        return ValNull.INSTANCE;
                    }
                    rowZone = () -> rowZoneId;
                } catch (final DateTimeException e) {
                    return ValErr.create(e.getMessage());
                }
            }

            try {
                return parse(val, formatter, rowZone);
            } catch (final RuntimeException e) {
                return ValErr.create(e.getMessage());
            }
        }
    }
}
