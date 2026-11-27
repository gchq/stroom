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

import stroom.query.language.functions.ref.StoredValues;

import java.text.ParseException;
import java.util.function.Supplier;

abstract class AbstractCast extends AbstractFunction {

    private Generator gen;
    private Function function;
    private boolean hasAggregate;

    AbstractCast(final String name) {
        super(name, 1, 1);
    }

    @Override
    public void setParams(final Param[] params) throws ParseException {
        super.setParams(params);

        final Param param = params[0];
        if (param instanceof Function) {
            function = (Function) param;
            hasAggregate = function.hasAggregate();
        } else {
            // Optimise replacement of static input in case user does something stupid.
            gen = new StaticValueGen(getCaster().cast((Val) param));
        }
    }

    @Override
    public Generator createGenerator() {
        if (gen != null) {
            return gen;
        }

        final Generator childGenerator = function.createGenerator();
        return new Gen(childGenerator, getCaster());
    }

    @Override
    public boolean hasAggregate() {
        return hasAggregate;
    }

    @Override
    public boolean requiresChildData() {
        if (function != null) {
            return function.requiresChildData();
        }
        return super.requiresChildData();
    }

    abstract AbstractCaster getCaster();

    abstract static class AbstractCaster {

        abstract Val cast(Val val);

        /// Gets the error for a cast of a datetime, a duration or a period to a number, which says how to make one.
        ///
        /// @param val The value.
        /// @return The error, or `null` if the value is none of these.
        static ValErr notANumber(final Val val) {
            return switch (val) {
                case final ValDateTime ignored -> ValErr.create(
                        "A datetime is not a number. Use toEpoch(x, 'ms'), or another unit, for its time since 1970");
                case final ValDuration ignored -> ValErr.create(
                        "A duration is not a number. Divide it by a unit, as in x / 1ms");
                case final ValPeriod period when period.hasOnlyDays() -> ValErr.create(
                        "A period is not a number. Make a period of days a duration with toDuration(x), and divide "
                        + "that by a unit, as in toDuration(x) / 24h");
                case final ValPeriod ignored -> ValErr.create(
                        "A period is not a number, and one of months or years has no fixed length. Add it to a "
                        + "date, or count the time between two dates with periodBetween()");
                default -> null;
            };
        }
    }

    private static final class Gen extends AbstractSingleChildGenerator {

        private final AbstractCaster caster;

        Gen(final Generator childGenerator, final AbstractCaster caster) {
            super(childGenerator);
            this.caster = caster;
        }

        @Override
        public void set(final Val[] values, final StoredValues storedValues) {
            childGenerator.set(values, storedValues);
        }

        @Override
        public Val eval(final StoredValues storedValues, final Supplier<ChildData> childDataSupplier) {
            return caster.cast(childGenerator.eval(storedValues, childDataSupplier));
        }
    }
}
