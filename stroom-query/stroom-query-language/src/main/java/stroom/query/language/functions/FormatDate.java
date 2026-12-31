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
        name = FormatDate.NAME,
        commonCategory = FunctionCategory.DATE,
        commonReturnType = ValString.class,
        signatures = {
                @FunctionSignature(
                        args = @FunctionArg(
                                name = "date",
                                argType = {ValDate.class, ValDateTime.class},
                                description = "The date or datetime. " + DateReader.DAY_HELP),
                        returnDescription = "A date string in the default date format pattern.",
                        description = "Convert the date to a string using the default date format pattern (" +
                                DateUtil.DEFAULT_PATTERN + ") and the time zone of the query."),
                @FunctionSignature(
                        args = {
                                @FunctionArg(
                                        name = "date",
                                        argType = {ValDate.class, ValDateTime.class},
                                        description = "The date or datetime. " + DateReader.DAY_HELP),
                                @FunctionArg(
                                        name = "pattern",
                                        argType = ValString.class,
                                        description = "The format pattern, e.g. 'yyyy MM dd'")},
                        returnDescription = "A date string in the supplied date format pattern.",
                        description = "Convert the date to a string using the supplied date format pattern and " +
                                "the time zone of the query, or UTC if the pattern ends with a quoted 'Z', 'UTC' or " +
                                "'GMT'. " + DateReader.DAY_HELP),
                @FunctionSignature(
                        args = {
                                @FunctionArg(
                                        name = "date",
                                        argType = {ValDate.class, ValDateTime.class},
                                        description = "The date or datetime. " + DateReader.DAY_HELP),
                                @FunctionArg(
                                        name = "pattern",
                                        argType = ValString.class,
                                        description = "The format pattern, e.g. 'yyyy MM dd'"),

                                @FunctionArg(
                                        name = "timezone",
                                        argType = ValString.class,
                                        description = "The time zone: 'UTC', an offset such as '+04:00', or a " +
                                                "place such as 'Europe/London', spelled exactly. Short names " +
                                                "such as 'BST' and 'EST' are refused, as they mean different " +
                                                "things to different people. It can be a field, which is read " +
                                                "more widely, as data is: any id of the tz database, 'Z', or an " +
                                                "offset such as '+0400'. A blank or null one gives null.")},
                        returnDescription = "A date string in the supplied date format pattern.",
                        description = "Convert the date to a string using the supplied date format pattern and "
                                      + "timezone. A date is midnight in that time zone.")})
class FormatDate extends AbstractFunction {

    static final String NAME = "formatDate";

    private final ExpressionContext expressionContext;
    private DateTimeFormatter formatter = DateUtil.DEFAULT_FORMATTER;
    private ZoneId zoneId;
    private Function zoneFunction;

    private Generator gen;
    private Function function;
    private boolean hasAggregate;

    public FormatDate(final ExpressionContext expressionContext, final String name) {
        super(name, 1, 3);
        this.expressionContext = expressionContext;
    }

    @Override
    public void setParams(final Param[] params) throws ParseException {
        super.setParams(params);

        try {
            if (params.length >= 2) {
                final String pattern = ParamParseUtil.parseStringParam(params, 1, name);
                formatter = FormatterCache.getFormatter(pattern, Mode.FORMAT);
            }
            if (params.length >= 3 && params[2] instanceof final Function func) {
                zoneFunction = func;
            } else if (params.length >= 3 && !((Val) params[2]).type().isValue()) {
                // A null time zone gives null, and an error that error, for each row.
                zoneFunction = new StaticValueFunction((Val) params[2]);
            } else if (params.length >= 3) {
                zoneId = FormatterCache.getZoneId(ParamParseUtil.parseStringParam(params, 2, name));
            } else if (params.length == 2 && FormatterCache.isMarkedUtc(params[1].toString())) {
                // The text says that it is in UTC, so the time must be.
                zoneId = ZoneOffset.UTC;
            } else {
                zoneId = UserTimeZoneUtil.getZoneId(expressionContext);
            }

            final Param param = params[0];
            if (param instanceof Function) {
                function = (Function) param;
                hasAggregate = function.hasAggregate();
            } else {
                // Report a mistake now, rather than as an error in every row.
                if (zoneFunction == null) {
                    gen = new StaticValueFunction(format((Val) param, formatter, zoneId)).createGenerator();
                } else {
                    format((Val) param, formatter, ZoneOffset.UTC);
                    // The time zone may be different in each row.
                    function = new StaticValueFunction((Val) param);
                }
            }
        } catch (final DateTimeException | IllegalArgumentException | ArithmeticException e) {
            throw new ParseException(e.getMessage(), 0);
        }
    }

    // A date or a datetime: text is only read as one by a cast.
    private static Val format(final Val val,
                              final DateTimeFormatter formatter,
                              final ZoneId zoneId) {
        return !val.type().isValue()
                ? ValNull.INSTANCE
                // A day is its midnight in the time zone that it is shown in.
                : ValString.create(DateUtil.format(DateReader.readInstant(val, () -> zoneId), formatter, zoneId));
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
                ? new Gen(new Generator[]{childGenerator}, formatter, zoneId)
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


    // --------------------------------------------------------------------------------


    private static class Gen extends AbstractManyChildGenerator {


        private final DateTimeFormatter formatter;
        private final ZoneId zoneId;

        Gen(final Generator[] childGenerators,
            final DateTimeFormatter formatter,
            final ZoneId zoneId) {
            super(childGenerators);
            this.formatter = formatter;
            this.zoneId = zoneId;
        }

        @Override
        public Val eval(final StoredValues storedValues, final Supplier<ChildData> childDataSupplier) {
            final Val val = childGenerators[0].eval(storedValues, childDataSupplier);
            final Val zone = childGenerators.length > 1
                    ? childGenerators[1].eval(storedValues, childDataSupplier)
                    : ValString.create("UTC");
            final Val notAValue = ArgTypes.notAValue(val, zone);
            if (notAValue != null) {
                return notAValue;
            }

            try {
                if (childGenerators.length == 1) {
                    return format(val, formatter, zoneId);
                }
                // A zone from a field is data, and a blank one gives null.
                final ZoneId rowZoneId = UserTimeZoneUtil.dataZone(zone);
                return rowZoneId == null
                        ? ValNull.INSTANCE
                        : format(val, formatter, rowZoneId);
            } catch (final RuntimeException e) {
                return ValErr.create(e.getMessage());
            }
        }
    }
}
