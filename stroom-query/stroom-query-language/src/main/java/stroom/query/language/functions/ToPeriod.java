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
        name = ToPeriod.NAME,
        commonCategory = FunctionCategory.CAST,
        commonReturnType = ValPeriod.class,
        commonReturnDescription = "The value as a period, or null if it can't be read as one.",
        signatures = @FunctionSignature(
                description = "Converts a value to a period of months and days. Text is whole numbers and units, y, " +
                              "M or mon, w and d, such as '1y2M3d', or ISO 8601, such as 'P1Y2M3D', and null if it " +
                              "isn't one.",
                args = @FunctionArg(
                        name = "value",
                        argType = Val.class,
                        description = "Field, the result of another function or a constant.")))
class ToPeriod extends AbstractCast {

    static final String NAME = "toPeriod";
    private static final AbstractCaster CASTER = new TypeCaster(Type.PERIOD, Casts::toPeriod,
            ValPeriodUtil::parsePeriod);

    /// Creates the function.
    ///
    /// @param name The name the function was called by.
    public ToPeriod(final String name) {
        super(name);
    }

    @Override
    AbstractCaster getCaster() {
        return CASTER;
    }
}
