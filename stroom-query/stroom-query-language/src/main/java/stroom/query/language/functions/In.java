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
/// them is null. `a in Groups`, with no brackets, looks in a list in the same way.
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
                              + "them. a in~ (b, c) ignores the case of text. a in Groups, with no brackets, looks "
                              + "in a list.",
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

    private static final String NOT_A_LIST = "'in' with no brackets looks in a list, as in x in Groups, and values "
                                             + "are written in brackets, as in x in ('a', 'b'), but this is ";

    private final boolean ignoreCase;
    private final boolean inList;
    private final Supplier<ZoneId> zone;
    private Val constantResult;

    public In(final ExpressionContext expressionContext, final String name) {
        this(expressionContext, name, false);
    }

    /// Creates the test.
    ///
    /// @param expressionContext The context, whose time zone the values are compared in.
    /// @param name              The name, which ends in `~` to ignore the case of text.
    /// @param inList            True if it looks in a list, as in `a in Groups`, which is written with no brackets,
    ///                          and false if it looks among values in brackets.
    In(final ExpressionContext expressionContext, final String name, final boolean inList) {
        super(name, 2, inList
                ? 2
                : Integer.MAX_VALUE);
        ignoreCase = name.endsWith("~");
        this.inList = inList;
        zone = new QueryZone(expressionContext);
    }

    @Override
    public void setParams(final Param[] params) throws ParseException {
        super.setParams(params);
        if (inList) {
            checkList(params[0], params[1]);
        } else {
            final Type first = StaticTypes.valueOf(params[0]);
            if (params.length == 2 && first != null && first != Type.LIST
                && StaticTypes.valueOf(params[1]) == Type.LIST) {
                throw new ParseException("x in (Groups) looks for x among one value, which is a list. Leave out the "
                                         + "brackets to look in the list, as in x in Groups", 0);
            }
            // Each value is compared with the first by '=', so is of its kind, and isn't a written null.
            StaticTypes.checkNotComparedWithNull(params);
            StaticTypes.checkComparable(params, false);
        }
        final Val[] vals = new Val[params.length];
        for (int i = 0; i < params.length; i++) {
            if (!(params[i] instanceof final Val val)) {
                return;
            }
            vals[i] = val;
        }
        constantResult = inList
                ? inList(vals[0], vals[1], ignoreCase, zone)
                : test(vals, ignoreCase, zone);
        if (inList && constantResult instanceof final ValErr error) {
            throw new ParseException(error.getMessage(), 0);
        }
    }

    /// Checks a value and a list that it is looked for in, when their types are known.
    ///
    /// @param value The value.
    /// @param list  The list.
    /// @throws ParseException If the list isn't one, or is written with values of another kind than the value, or
    ///                        the value is a written null.
    static void checkList(final Param value, final Param list) throws ParseException {
        final Type listType = StaticTypes.valueOf(list);
        if (listType != null && listType != Type.LIST) {
            throw new ParseException(NOT_A_LIST + Casts.lowerArticle(listType), 0);
        }
        StaticTypes.checkNotComparedWithNull(new Param[]{value});
        if (list instanceof final ValList constant && constant.getElementType() != null) {
            final Type valueType = StaticTypes.valueOf(value);
            final String refusal = valueType == null
                    ? null
                    : StaticTypes.comparisonRefusal(valueType, constant.getElementType(), false);
            if (refusal != null) {
                throw new ParseException(refusal, 0);
            }
        } else if (list instanceof final ListOf literal) {
            final Param[] values = literal.values();
            final Param[] compared = new Param[values.length + 1];
            compared[0] = value;
            System.arraycopy(values, 0, compared, 1, values.length);
            StaticTypes.checkComparable(compared, false);
        }
    }

    @Override
    public Generator createGenerator() {
        return constantResult != null
                ? new StaticValueFunction(constantResult).createGenerator()
                : super.createGenerator();
    }

    @Override
    protected Generator createGenerator(final Generator[] childGenerators) {
        return new Gen(childGenerators, ignoreCase, inList, zone);
    }

    @Override
    public boolean hasAggregate() {
        return constantResult == null && super.hasAggregate();
    }

    @Override
    public void appendString(final StringBuilder sb) {
        if (inList) {
            appendParam(sb, params[0]);
            sb.append(' ').append(name).append(' ');
            appendParam(sb, params[1]);
            return;
        }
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

    /// Looks for a value in a list, as `=` compares them: the first error of either is the result, then null if
    /// either is null, true if it equals one of the values, null if one of them is null, and false otherwise. A
    /// value of another kind in a list of `any` isn't equal, and one of a list of another kind is an error.
    ///
    /// @param value      The value.
    /// @param list       The list.
    /// @param ignoreCase True to ignore the case of text.
    /// @param zone       The time zone of the query.
    /// @return True, false, null or an error.
    static Val inList(final Val value, final Val list, final boolean ignoreCase, final Supplier<ZoneId> zone) {
        if (value.type().isError()) {
            return value;
        } else if (list.type().isError()) {
            return list;
        } else if (!value.type().isValue() || !list.type().isValue()) {
            return ValNull.INSTANCE;
        }
        if (!(list instanceof final ValList values)) {
            return ValErr.create(NOT_A_LIST + Casts.lowerArticle(list.type()));
        }
        if (values.getElementType() != null) {
            final String refusal = StaticTypes.comparisonRefusal(value.type(), values.getElementType(), false);
            if (refusal != null) {
                return ValErr.create(refusal);
            }
        }
        boolean hadNull = false;
        for (final Val other : values.getValues()) {
            if (other.type().isNull()) {
                hadNull = true;
            } else if (StaticTypes.comparisonRefusal(value.type(), other.type(), false) == null) {
                final Val equal = equal(value, other, ignoreCase, zone);
                if (equal.type().isError() || ValBoolean.TRUE.equals(equal)) {
                    return equal;
                }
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
        private final boolean inList;
        private final Supplier<ZoneId> zone;

        Gen(final Generator[] childGenerators,
            final boolean ignoreCase,
            final boolean inList,
            final Supplier<ZoneId> zone) {
            super(childGenerators);
            this.ignoreCase = ignoreCase;
            this.inList = inList;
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
            return inList
                    ? inList(vals[0], vals[1], ignoreCase, zone)
                    : test(vals, ignoreCase, zone);
        }
    }
}
