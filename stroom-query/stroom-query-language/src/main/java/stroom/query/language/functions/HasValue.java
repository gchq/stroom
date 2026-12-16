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

import java.text.ParseException;
import java.time.ZoneId;
import java.util.function.Supplier;

/// `hasValue(Groups, 'admin')`, which is `'admin' in Groups`.
@SuppressWarnings("unused") // Used by FunctionFactory
@FunctionDef(
        name = HasValue.NAME,
        commonCategory = FunctionCategory.LIST,
        commonReturnType = ValBoolean.class,
        commonReturnDescription = "True if the list has the value.",
        signatures = @FunctionSignature(
                description = "Tests whether a list has a value, as = compares them, as value in list does. It is "
                              + "null if the value or the list is null, or if the list has a null and not the value.",
                args = {
                        @FunctionArg(
                                name = "list",
                                description = "The list to look in.",
                                argType = ValList.class),
                        @FunctionArg(
                                name = "value",
                                description = "The value to look for.",
                                argType = Val.class)}))
class HasValue extends AbstractValuesFunction {

    static final String NAME = "hasValue";

    private final Supplier<ZoneId> zone;

    /// Creates the function.
    ///
    /// @param expressionContext The context, whose time zone values are compared in.
    /// @param name              The name the function was called by.
    public HasValue(final ExpressionContext expressionContext, final String name) {
        super(name, 2, 2);
        zone = new QueryZone(expressionContext);
    }

    @Override
    void check(final Param[] params) throws ParseException {
        In.checkList(params[1], params[0]);
    }

    @Override
    Val apply(final Val[] vals) {
        return In.inList(vals[1], vals[0], false, zone);
    }
}
