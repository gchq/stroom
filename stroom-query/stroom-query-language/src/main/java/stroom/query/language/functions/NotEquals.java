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

import java.time.ZoneId;
import java.util.function.Supplier;

@SuppressWarnings("unused") //Used by FunctionFactory
@FunctionDef(
        name = NotEquals.NAME,
        aliases = {NotEquals.ALIAS, NotEquals.SHORT_ALIAS},
        commonCategory = FunctionCategory.LOGIC,
        commonReturnType = ValBoolean.class,
        commonReturnDescription = "True if the two values are not equal.",
        signatures = @FunctionSignature(
                description = "Tests whether two values are not equal, exactly, as '=' compares them. Values of " +
                        "different kinds, as text and a number, are not compared: cast one, as in toLong(x). It " +
                        "is null if either is null. Can be expressed as 'a != b'.",
                args = {
                        @FunctionArg(
                                name = "arg1",
                                description = "Field, the result of another function or a constant.",
                                argType = Val.class),
                        @FunctionArg(
                                name = "arg2",
                                description = "Field, the result of another function or a constant.",
                                argType = Val.class)}))
class NotEquals extends AbstractEqualityFunction {

    static final String NAME = "!=";
    static final String ALIAS = "notEquals";
    static final String SHORT_ALIAS = "ne";

    public NotEquals(final ExpressionContext expressionContext, final String name) {
        super(expressionContext, name, NAME);
    }

    // They are not equal.
    @Override
    boolean test(final Val a, final Val b, final Supplier<ZoneId> zone) {
        return !Compare.isEqual(a, b, zone);
    }

    @Override
    boolean isOrdering() {
        return false;
    }
}
