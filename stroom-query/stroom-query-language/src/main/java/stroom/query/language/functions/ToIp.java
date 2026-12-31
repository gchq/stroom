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
        name = ToIp.NAME,
        commonCategory = FunctionCategory.CAST,
        commonReturnType = ValIp.class,
        commonReturnDescription = "The value as an IP address, or null if it can't be read as one.",
        signatures = @FunctionSignature(
                description = "Converts text to an IP address, IPv4 or IPv6 in any of its usual forms, such as " +
                              "'10.0.0.1' or '::1', and null if it isn't one. An IPv4 address in an IPv6 form is " +
                              "IPv4. No name is ever looked up.",
                args = {
                        @FunctionArg(
                                name = "value",
                                argType = Val.class,
                                description = "Field, the result of another function or a constant.")}))
class ToIp extends AbstractCast {

    static final String NAME = "toIp";
    private static final AbstractCaster CASTER = new TypeCaster(Type.IP, Casts::toIp);

    /// Creates the function.
    ///
    /// @param name The name the function was called by.
    public ToIp(final String name) {
        super(name);
    }

    @Override
    AbstractCaster getCaster() {
        return CASTER;
    }
}
