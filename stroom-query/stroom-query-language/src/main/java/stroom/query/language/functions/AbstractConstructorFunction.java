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
import java.time.ZoneId;
import java.util.function.Supplier;

/// A function that makes a value of a date, a datetime, a duration or a period from constant text or from numbers,
/// as `date('2024-07-01')` and `duration(1, 30)` do, as "Writing values" in
/// `stroom-query-language/docs/types-and-comparisons.md` has them.
///
/// One whose arguments are all constants is worked out when the expression is compiled, as a literal is, and a
/// mistake in it is refused then. A null argument gives null. A constructor never reads the text of a field, as
/// that can fail for a row.
abstract class AbstractConstructorFunction extends AbstractManyChildFunction {

    private Val constant;
    private boolean[] constants;

    /// Creates the function.
    ///
    /// @param name      The name the function was called by.
    /// @param minParams The fewest parameters it can have.
    /// @param maxParams The most parameters it can have.
    AbstractConstructorFunction(final String name, final int minParams, final int maxParams) {
        super(name, minParams, maxParams);
    }

    @Override
    public void setParams(final Param[] params) throws ParseException {
        super.setParams(params);
        constants = new boolean[params.length];
        boolean allConstant = true;
        final Val[] vals = new Val[params.length];
        for (int i = 0; i < params.length; i++) {
            constants[i] = params[i] instanceof Val;
            allConstant &= constants[i];
            if (params[i] instanceof final Val val) {
                vals[i] = val;
            }
        }
        check(params);
        if (allConstant) {
            try {
                constant = evaluate(vals);
            } catch (final RuntimeException e) {
                throw new ParseException(e.getMessage(), 0);
            }
            if (constant instanceof final ValErr err) {
                throw new ParseException(err.getMessage(), 0);
            }
        }
    }

    /// Refuses what can be seen to be wrong with the parameters when the expression is compiled, whether or not
    /// they are constants.
    ///
    /// @param params The parameters.
    /// @throws ParseException If they are refused. The message is fit to show the query's author.
    void check(final Param[] params) throws ParseException {
        // Override to check.
    }

    /// Gets the value of the function, if all its arguments are constants.
    ///
    /// @return The value, or `null` if an argument is not a constant.
    Val constant() {
        return constant;
    }

    /// Tells whether an argument is a constant, which is written by the author of the query, and is not the value of
    /// a field.
    ///
    /// @param pos The position of the argument.
    /// @return True if it is a constant.
    boolean isConstant(final int pos) {
        return constants[pos];
    }

    /// Refuses a time zone that is a constant and is not one that an author writes, when the expression is compiled,
    /// whether or not the other arguments are constants.
    ///
    /// @param params The parameters.
    /// @param pos    The position of the time zone, which may be past the last parameter.
    /// @throws ParseException If the zone is refused. The message says what to write.
    static void checkConstantZone(final Param[] params, final int pos) throws ParseException {
        if (params.length > pos && params[pos] instanceof final Val val && val.type().isValue()) {
            try {
                UserTimeZoneUtil.writtenZone(val);
            } catch (final DateTimeException e) {
                throw new ParseException(e.getMessage(), 0);
            }
        }
    }

    /// Reads the time zone that is given at a position. A constant is one that the author wrote, in one of the
    /// three forms of a zone. One from a field is data, which is read more widely.
    ///
    /// @param pos The position of the time zone.
    /// @param val Its value, which is not null or an error.
    /// @return The zone, or `null` if it is from a field and is blank, which gives null.
    /// @throws DateTimeException If it is not a zone.
    ZoneId zone(final int pos, final Val val) {
        return isConstant(pos)
                ? UserTimeZoneUtil.writtenZone(val)
                : UserTimeZoneUtil.dataZone(val);
    }

    private Val evaluate(final Val[] vals) {
        for (final Val val : vals) {
            if (val.type().isError()) {
                return val;
            }
        }
        for (final Val val : vals) {
            if (!val.type().isValue()) {
                return ValNull.INSTANCE;
            }
        }
        return make(vals);
    }

    /// Makes the value.
    ///
    /// @param vals The values of the arguments, none of which is null or an error.
    /// @return The value.
    /// @throws RuntimeException If there is no such value. The message is fit to show the query's author.
    abstract Val make(Val[] vals);

    /// Says that the text of a field is not read by a constructor.
    ///
    /// @param parse The function that reads the text of a field, such as `parseDate()`.
    /// @return The exception to throw.
    IllegalArgumentException textOfField(final String parse) {
        return new IllegalArgumentException("'" + name + "' reads constant text only, and not the text of a field, "
                                            + "as that can fail for a row. Use " + parse);
    }

    @Override
    protected Generator createGenerator(final Generator[] childGenerators) {
        return constant != null
                ? new StaticValueGen(constant)
                : new Gen(this, childGenerators);
    }


    // --------------------------------------------------------------------------------


    private static final class Gen extends AbstractManyChildGenerator {

        private final AbstractConstructorFunction function;

        Gen(final AbstractConstructorFunction function, final Generator[] childGenerators) {
            super(childGenerators);
            this.function = function;
        }

        @Override
        public Val eval(final StoredValues storedValues, final Supplier<ChildData> childDataSupplier) {
            final Val[] vals = new Val[childGenerators.length];
            for (int i = 0; i < vals.length; i++) {
                vals[i] = childGenerators[i].eval(storedValues, childDataSupplier);
            }
            try {
                return function.evaluate(vals);
            } catch (final RuntimeException e) {
                return ValErr.create(e.getMessage());
            }
        }
    }
}
