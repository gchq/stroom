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

@SuppressWarnings("unused") //Used by FunctionFactory
@FunctionDef(
        name = IsPeriod.NAME,
        commonCategory = FunctionCategory.TYPE_CHECKING,
        commonReturnType = ValBoolean.class,
        commonReturnDescription = "True if the value is a period.",
        signatures = @FunctionSignature(
                description = "Checks if a value is a period of months and days on the calendar, such as P1M.",
                args = {
                        @FunctionArg(
                                name = "value",
                                description = "Field, the result of another function or a constant.",
                                argType = Val.class)
                }))
class IsPeriod extends AbstractIsFunction {

    static final String NAME = "isPeriod";
    private static final Test TEST = ofTypes(Type.PERIOD);

    /// Creates the function.
    ///
    /// @param name The name the function was called by.
    public IsPeriod(final String name) {
        super(name);
    }

    @Override
    Test getTest() {
        return TEST;
    }
}
