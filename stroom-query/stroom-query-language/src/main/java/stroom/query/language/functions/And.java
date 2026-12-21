/*
 * Copyright 2023 Crown Copyright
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

@SuppressWarnings("unused") //Used by FunctionFactory
@FunctionDef(
        name = And.NAME,
        commonCategory = FunctionCategory.LOGIC,
        commonReturnType = ValBoolean.class,
        commonReturnDescription = "True if all are true, false if any is false, and otherwise null.",
        signatures = @FunctionSignature(
                description = "Logical 'and' operator. Every argument is worked out, and an error in any is the " +
                        "result, even after one that is false, so 'isNumber(x) and toLong(x) > 5' is an error for " +
                        "text. Use if() to work out a value only when it can be, as in " +
                        "'if(isNumber(x), toLong(x) > 5, false())'. Can be expressed as 'a and b'.",
                args = {
                        @FunctionArg(
                                name = "boolean1",
                                description = "First boolean argument.",
                                argType = ValBoolean.class),
                        @FunctionArg(
                                name = "booleanN",
                                description = "Additional boolean arguments.",
                                argType = ValBoolean.class,
                                isVarargs = true,
                                minVarargsCount = 1)}))
class And extends AbstractManyChildFunction {

    static final String NAME = "and";

    public And(final String name) {
        super(name, 1, Integer.MAX_VALUE);
    }

    @Override
    public void setParams(final Param[] params) throws ParseException {
        super.setParams(params);
    }

    @Override
    protected Generator createGenerator(final Generator[] childGenerators) {
        return new Gen(childGenerators);
    }

    private static final class Gen extends AbstractManyChildGenerator {

        Gen(final Generator[] childGenerators) {
            super(childGenerators);
        }

        // Every condition is worked out, so that an error in any is the result, even after one that is false, as a
        // mistake is always reported. Then false if any is false, null if any is null, and true if all are true.
        @Override
        public Val eval(final StoredValues storedValues, final Supplier<ChildData> childDataSupplier) {
            return Logic.combine(NAME, childGenerators, storedValues, childDataSupplier, false);
        }
    }
}
