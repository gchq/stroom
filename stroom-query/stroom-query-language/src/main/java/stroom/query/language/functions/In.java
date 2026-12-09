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
import java.time.ZoneId;
import java.util.function.Supplier;

/// `a in (b, c)`, which is true if the value is one of the others, as `=` compares them, and `a in~ (b, c)`, which
/// ignores the case of text. As in SQL, a null value is null, and so is one that is none of the others if one of
/// them is null.
@SuppressWarnings("unused") // Used by FunctionFactory
@FunctionDef(
        name = In.NAME,
        operator = true,
        aliases = In.TILDE,
        commonCategory = FunctionCategory.LOGIC,
        commonReturnType = ValBoolean.class,
        commonReturnDescription = "True if the value is one of the others.",
        signatures = @FunctionSignature(
                description = "Written a in (b, c). Tests whether a value is one of the others, as = compares "
                              + "them. a in~ (b, c) ignores the case of text.",
                args = {
                        @FunctionArg(
                                name = "value",
                                description = "The value to look for.",
                                argType = Val.class),
                        @FunctionArg(
                                name = "values",
                                description = "The values to look in.",
                                argType = Val.class,
                                isVarargs = true,
                                minVarargsCount = 1)}))
class In extends AbstractManyChildFunction {

    static final String NAME = "in";
    static final String TILDE = "in~";

    private final boolean ignoreCase;
    private final Supplier<ZoneId> zone;
    private Val constantResult;

    public In(final ExpressionContext expressionContext, final String name) {
        super(name, 2, Integer.MAX_VALUE);
        ignoreCase = name.endsWith("~");
        zone = new QueryZone(expressionContext);
    }

    @Override
    public void setParams(final Param[] params) throws ParseException {
        super.setParams(params);
        // Each value is compared with the first by '=', so is of its kind, and isn't a written null.
        StaticTypes.checkNotComparedWithNull(params);
        StaticTypes.checkComparable(params, false);
        final Val[] vals = new Val[params.length];
        for (int i = 0; i < params.length; i++) {
            if (!(params[i] instanceof final Val val)) {
                return;
            }
            vals[i] = val;
        }
        constantResult = test(vals, ignoreCase, zone);
    }

    @Override
    public Generator createGenerator() {
        return constantResult != null
                ? new StaticValueFunction(constantResult).createGenerator()
                : super.createGenerator();
    }

    @Override
    protected Generator createGenerator(final Generator[] childGenerators) {
        return new Gen(childGenerators, ignoreCase, zone);
    }

    @Override
    public boolean hasAggregate() {
        return constantResult == null && super.hasAggregate();
    }

    @Override
    public void appendString(final StringBuilder sb) {
        appendParam(sb, params[0]);
        sb.append(' ').append(name).append(" (");
        for (int i = 1; i < params.length; i++) {
            if (i > 1) {
                sb.append(", ");
            }
            appendParam(sb, params[i]);
        }
        sb.append(')');
    }

    // `=` with each value: the first error of any of them is the result, so that a mistake is always reported, then
    // null if the value is null, true if it equals one of them, null if one of them is null, and false otherwise.
    private static Val test(final Val[] vals, final boolean ignoreCase, final Supplier<ZoneId> zone) {
        for (final Val val : vals) {
            if (val.type().isError()) {
                return val;
            }
        }
        final Val value = vals[0];
        if (value.type().isNull()) {
            return ValNull.INSTANCE;
        }
        boolean hadNull = false;
        for (int i = 1; i < vals.length; i++) {
            final Val equal = equal(value, vals[i], ignoreCase, zone);
            if (equal.type().isError() || ValBoolean.TRUE.equals(equal)) {
                return equal;
            } else if (equal.type().isNull()) {
                hadNull = true;
            }
        }
        return hadNull
                ? ValNull.INSTANCE
                : ValBoolean.FALSE;
    }

    private static Val equal(final Val value,
                             final Val other,
                             final boolean ignoreCase,
                             final Supplier<ZoneId> zone) {
        if (ignoreCase && value instanceof ValString && other instanceof ValString) {
            return ValBoolean.create(value.toString().equalsIgnoreCase(other.toString()));
        }
        return Compare.equal(value, other, zone);
    }


    // --------------------------------------------------------------------------------


    private static final class Gen extends AbstractManyChildGenerator {

        private final boolean ignoreCase;
        private final Supplier<ZoneId> zone;

        Gen(final Generator[] childGenerators, final boolean ignoreCase, final Supplier<ZoneId> zone) {
            super(childGenerators);
            this.ignoreCase = ignoreCase;
            this.zone = zone;
        }

        @Override
        public Val eval(final StoredValues storedValues, final Supplier<ChildData> childDataSupplier) {
            final Val[] vals = new Val[childGenerators.length];
            for (int i = 0; i < childGenerators.length; i++) {
                try {
                    vals[i] = childGenerators[i].eval(storedValues, childDataSupplier);
                } catch (final RuntimeException e) {
                    return ValErr.create(e.getMessage());
                }
            }
            return test(vals, ignoreCase, zone);
        }
    }
}
