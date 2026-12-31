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
import java.util.function.UnaryOperator;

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
            final Val val = (Val) param;
            final AbstractCaster caster = getCaster();
            final Val cast = caster.cast(val);
            // A constant that can't be cast is reported now, rather than as an error or a null in every row.
            if (caster.type() != null && val.type().isValue()) {
                if (cast instanceof final ValErr err) {
                    throw new ParseException(err.getMessage(), 0);
                } else if (cast.type().isNull() && !caster.isReadAsNull(val)) {
                    final String why = caster.whyNot(val);
                    throw new ParseException(why != null
                            ? why
                            : Casts.cantCast(val, caster.type()), 0);
                }
            }
            gen = new StaticValueGen(cast);
        }
    }

    @Override
    public Generator createGenerator() {
        if (gen != null) {
            return gen;
        }

        final Generator childGenerator = function.createGenerator();
        // A cast of a constant, such as of a query parameter, is a constant, so it can be given where one must be,
        // as in floor(x, toDuration(param('by'))).
        if (childGenerator instanceof final StaticValueGen constant) {
            return new StaticValueGen(getCaster().cast(constant.eval(null, null)));
        }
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

        /// Gets the type that this casts to, if it is a cast of [Casts], whose constants are checked.
        ///
        /// @return The type, or `null` if it isn't one.
        Type type() {
            return null;
        }

        /// Says why text can't be read, for a constant that is reported when the expression is parsed.
        ///
        /// @param val The text.
        /// @return Why, or `null` to say only that it can't be read.
        String whyNot(final Val val) {
            return null;
        }

        /// Says whether a constant is read as null, as JSON's null is, so is not a mistake.
        ///
        /// @param val The constant.
        /// @return True if null is what it is read as.
        boolean isReadAsNull(final Val val) {
            return false;
        }
    }

    /// A cast of [Casts] to a type. A constant that it would make null or an error is reported when the expression is
    /// parsed, other than `null` itself.
    static final class TypeCaster extends AbstractCaster {

        private final Type type;
        private final UnaryOperator<Val> cast;
        private final UnaryOperator<Val> explain;

        /// Creates the caster.
        ///
        /// @param type The type that it casts to.
        /// @param cast The cast.
        TypeCaster(final Type type, final UnaryOperator<Val> cast) {
            this(type, cast, null);
        }

        /// Creates the caster, with a reader whose errors say why text can't be read.
        ///
        /// @param type    The type that it casts to.
        /// @param cast    The cast.
        /// @param explain A reader that gives an error that says why text can't be read, or `null` if there is none.
        TypeCaster(final Type type, final UnaryOperator<Val> cast, final UnaryOperator<Val> explain) {
            this.type = type;
            this.cast = cast;
            this.explain = explain;
        }

        @Override
        Val cast(final Val val) {
            return cast.apply(val);
        }

        @Override
        Type type() {
            return type;
        }

        @Override
        String whyNot(final Val val) {
            if (explain == null) {
                return null;
            }
            try {
                return explain.apply(val) instanceof final ValErr err
                        ? err.getMessage()
                        : null;
            } catch (final RuntimeException e) {
                return null;
            }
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
