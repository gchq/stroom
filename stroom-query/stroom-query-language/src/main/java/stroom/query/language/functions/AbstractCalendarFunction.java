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

import stroom.query.language.functions.ref.StoredValues;

import java.text.ParseException;
import java.time.DateTimeException;
import java.time.Instant;
import java.time.ZoneId;
import java.util.Arrays;
import java.util.function.Supplier;

/// A function that works out a value from others of the same row, and may have a time zone as its last argument.
/// The time zone can be a field, so that it is different in each row. Without one the time zone is the query's.
///
/// The result is null if any value is null or blank, but a time zone that is given must be one.
abstract class AbstractCalendarFunction extends AbstractManyChildFunction {

    // The position of the time zone of a function that has none.
    static final int NO_ZONE = -1;

    private final QueryZone queryZone;

    /// Creates the function.
    ///
    /// @param expressionContext The context of the expression, which has the time zone of the query.
    /// @param name              The name the function was called by.
    /// @param minParams         The fewest parameters it can have.
    /// @param maxParams         The most parameters it can have.
    AbstractCalendarFunction(final ExpressionContext expressionContext,
                             final String name,
                             final int minParams,
                             final int maxParams) {
        super(name, minParams, maxParams);
        queryZone = new QueryZone(expressionContext);
    }

    @Override
    public void setParams(final Param[] params) throws ParseException {
        super.setParams(params);

        // Report what can be seen to be wrong now, rather than as an error in every row.
        final int zonePos = getZonePos(params);
        try {
            for (int i = 0; i < params.length; i++) {
                if (params[i] instanceof final Val val) {
                    if (i == zonePos) {
                        // A null time zone gives null. One that is written is in one of the three forms.
                        if (val.type().isValue()) {
                            UserTimeZoneUtil.writtenZone(val);
                        }
                    } else if (isDate(i)
                            ? !DateReader.isBlank(val)
                            : val.type().isValue()) {
                        // Blank text is a mistake too, other than for a cast, which reads it as null.
                        checkConstant(i, val);
                    }
                }
            }
            checkZoneApplies(params, zonePos);
            // Text of a date written in the expression is in the time zone of the query, as its author wrote it, so
            // a mistake in it, or in the time zone, is reported now.
            if (zonePos == NO_ZONE || zonePos >= params.length) {
                for (int i = 0; i < params.length; i++) {
                    if (isDate(i) && params[i] instanceof final ValString text && !DateReader.isBlank(text)) {
                        readWritten(text);
                    }
                }
            }
        } catch (final DateTimeException | IllegalArgumentException | ArithmeticException e) {
            throw new ParseException(e.getMessage(), 0);
        }
    }

    /// Finds the time zone of the query now, for a function that is sure to need it, so that one that is not a
    /// known time zone is refused where the function is written and not as an error in every row.
    ///
    /// @throws DateTimeException If it is not a known time zone.
    void needQueryZone() {
        queryZone.get();
    }

    /// Tells whether a parameter is text that a cast reads as a date, so that text of it that is written in the
    /// expression, or given as a query parameter, is read in the time zone of the query, as its author wrote it, and
    /// blank text is null. Other functions don't read text.
    ///
    /// @param pos The position of the parameter.
    /// @return True if it is text that is read as a date.
    boolean isDate(final int pos) {
        return false;
    }

    private Val readParameter(final ValString text) {
        try {
            return readWritten(text);
        } catch (final RuntimeException e) {
            return ValErr.create(e.getMessage());
        }
    }

    private ValDateTime readWritten(final ValString text) {
        return ValDateTime.create(readWritten(text, DateReader.authorZone(queryZone)));
    }

    /// Reads text of a date that the query's author wrote, as a constant or a query parameter.
    ///
    /// @param text The text, which is not blank.
    /// @param zone Gets the time zone of the query, which text with no offset is in.
    /// @return The date.
    /// @throws DateTimeException If it isn't a date. The message is fit to show the query's author.
    Instant readWritten(final ValString text, final Supplier<ZoneId> zone) {
        return DateReader.readInstant(text, zone);
    }

    /// Tells whether a time zone can apply where every value that the function is given is a date. A date has no
    /// time zone, so a zone beside one is refused, unless the function makes an instant of the date, which the zone
    /// picks.
    ///
    /// @return True if the function takes a time zone with a date.
    boolean zoneAppliesToDates() {
        return false;
    }

    // Refuses a time zone beside constants that are dates and no datetime, when the expression is compiled.
    private void checkZoneApplies(final Param[] params, final int zonePos) {
        if (zonePos == NO_ZONE || zonePos >= params.length || zoneAppliesToDates()) {
            return;
        }
        final Val[] vals = new Val[zonePos];
        for (int i = 0; i < zonePos; i++) {
            if (!(params[i] instanceof final Val val)) {
                return;
            }
            vals[i] = val;
        }
        final String refusal = zoneRefusal(vals);
        if (refusal != null) {
            throw new IllegalArgumentException(refusal);
        }
    }

    // Why a time zone can't apply to values: they have a date and nothing that is read on a clock.
    private String zoneRefusal(final Val[] vals) {
        if (zoneAppliesToDates()) {
            return null;
        }
        boolean hasDate = false;
        for (int i = 0; i < vals.length; i++) {
            // A null beside a date gives null, as it does with no time zone.
            if (vals[i] == null || vals[i].type().isNull()) {
                return null;
            }
            // Text that a cast reads as a datetime is read on a clock too.
            if (vals[i] instanceof ValDateTime || isDate(i) && vals[i] instanceof ValString) {
                return null;
            }
            hasDate |= vals[i] instanceof ValDate;
        }
        return hasDate
                ? "A date has no time zone, so '" + name + "' takes none with one. Leave the time zone out"
                : null;
    }

    /// Gets the position of the time zone parameter.
    ///
    /// @param params The parameters of the function.
    /// @return The position, which can be past the last parameter, or [#NO_ZONE].
    abstract int getZonePos(Param[] params);

    /// Checks a constant parameter when the expression is parsed.
    ///
    /// @param pos The position of the parameter.
    /// @param val Its value, which is not null, blank or an error.
    /// @throws DateTimeException        If the value can't be used.
    /// @throws IllegalArgumentException If the value can't be used.
    /// @throws ArithmeticException      If the value can't be used.
    void checkConstant(final int pos, final Val val) {
        // Override to check.
    }

    /// Works out the value of the function.
    ///
    /// @param vals The values of the parameters, without the time zone. None is null or an error.
    /// @param zone Gets the time zone.
    /// @return The value.
    /// @throws DateTimeException        If there is no value. The message is fit to show the query's author.
    /// @throws IllegalArgumentException If there is no value. The message is fit to show the query's author.
    /// @throws ArithmeticException      If there is no value. The message is fit to show the query's author.
    abstract Val evaluate(Val[] vals, Supplier<ZoneId> zone);

    @Override
    protected Generator createGenerator(final Generator[] childGenerators) {
        // The value of a query parameter is known by now.
        final Param[] resolved = Arrays.copyOf(params, params.length);
        final int last = params.length - 1;
        final Val val = last < 0
                ? null
                : ConstantParam.getValue(params[last]);
        if (val != null) {
            resolved[last] = val;
        }
        final int zonePos = getZonePos(resolved);
        // Text of a date written in the expression, given as a query parameter or in a column whose expression is a
        // constant, is written by the query's author, so is read in the time zone of the query. Data is read when the
        // function is worked out. One that a time zone is given for is read in that time zone.
        final Generator[] generators = Arrays.copyOf(childGenerators, childGenerators.length);
        if (zonePos == NO_ZONE || zonePos >= params.length) {
            for (int i = 0; i < params.length; i++) {
                if (isDate(i)
                    && ConstantParam.getValue(params[i]) instanceof final ValString text
                    && !DateReader.isBlank(text)) {
                    generators[i] = new StaticValueGen(readParameter(text));
                }
            }
        }
        // A time zone that is a constant, or a query parameter, is written by the query's author, so is in one of the
        // three forms of a zone. One from a field is data, and is read more widely for each row.
        if (zonePos >= 0 && zonePos < params.length) {
            final String refusal = UserTimeZoneUtil.writtenZoneRefusal(params[zonePos]);
            if (refusal != null) {
                return new StaticValueGen(ValErr.create(refusal));
            }
        }
        final Gen gen = new Gen(this, generators, zonePos);
        // What is worked out from constants, such as toDateTime(param('from')), is a constant, so it can be given
        // where one must be, as an origin must.
        return Arrays.stream(generators).allMatch(StaticValueGen.class::isInstance)
                ? new StaticValueGen(gen.eval(null, null))
                : gen;
    }

    /// Reads a value as a whole number.
    ///
    /// @param val  The value.
    /// @param what What the value is, for an error.
    /// @return The number.
    /// @throws IllegalArgumentException If it isn't one.
    static int toInt(final Val val, final String what) {
        final Double number = switch (val) {
            case final ValDateTime ignored -> null;
            case final ValDuration ignored -> null;
            case final ValNumber valNumber -> valNumber.toDouble();
            case final ValString ignored -> throw new IllegalArgumentException(
                    "The " + what + " is text, not a whole number. Cast it, as in toLong(x)");
            default -> null;
        };
        if (number == null || number != Math.rint(number) || Math.abs(number) > Integer.MAX_VALUE) {
            throw new IllegalArgumentException("The " + what + " '" + val + "' is not a whole number");
        }
        return number.intValue();
    }


    // --------------------------------------------------------------------------------


    private static final class Gen extends AbstractManyChildGenerator {

        private final AbstractCalendarFunction function;
        private final int zonePos;

        Gen(final AbstractCalendarFunction function, final Generator[] childGenerators, final int zonePos) {
            super(childGenerators);
            this.function = function;
            this.zonePos = zonePos;
        }

        @Override
        public Val eval(final StoredValues storedValues, final Supplier<ChildData> childDataSupplier) {
            final boolean hasZone = zonePos >= 0 && zonePos < childGenerators.length;
            final Val[] vals = new Val[childGenerators.length];
            boolean hasNull = false;
            for (int i = 0; i < vals.length; i++) {
                final Val val = childGenerators[i].eval(storedValues, childDataSupplier);
                if (val.type().isError()) {
                    return val;
                }
                hasNull |= i == zonePos
                        ? !val.type().isValue()
                        : function.isDate(i)
                                ? DateReader.isBlank(val)
                                : !val.type().isValue();
                vals[i] = val;
            }
            if (hasNull) {
                return ValNull.INSTANCE;
            }
            try {
                if (!hasZone) {
                    return function.evaluate(vals, function.queryZone);
                }
                // The time zone is always the last parameter. One that is blank gives null.
                final ZoneId zoneId = UserTimeZoneUtil.dataZone(vals[zonePos]);
                if (zoneId == null) {
                    return ValNull.INSTANCE;
                }
                final Val[] rest = Arrays.copyOf(vals, zonePos);
                final String refusal = function.zoneRefusal(rest);
                if (refusal != null) {
                    return ValErr.create(refusal);
                }
                return function.evaluate(rest, () -> zoneId);
            } catch (final RuntimeException e) {
                return ValErr.create(e.getMessage());
            }
        }
    }
}
