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


@SuppressWarnings("unused") //Used by FunctionFactory
@FunctionDef(
        name = IsNumber.NAME,
        commonCategory = FunctionCategory.TYPE_CHECKING,
        commonReturnType = ValBoolean.class,
        commonReturnDescription = "True if value is a number.",
        signatures = @FunctionSignature(
                description = "Checks if a value is a number: a long, a double or a decimal. A datetime, a " +
                              "duration and a period are not numbers.",
                args = {
                        @FunctionArg(
                                name = "value",
                                description = "Field, the result of another function or a constant.",
                                argType = Val.class)
                }))
class IsNumber extends AbstractIsFunction {

    static final String NAME = "isNumber";
    private static final NumberTest TEST = new NumberTest();

    public IsNumber(final String name) {
        super(name);
    }

    @Override
    Test getTest() {
        return TEST;
    }

    private static class NumberTest implements Test {

        @Override
        public Val test(final Val val) {
            return ValBoolean.create(val.type().isNumber());
        }
    }
}
