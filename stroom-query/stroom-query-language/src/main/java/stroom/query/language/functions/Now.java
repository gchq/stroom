/*
 * Copyright 2016 Crown Copyright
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

import stroom.query.api.DateTimeSettings;
import stroom.util.shared.NullSafe;

import java.time.Instant;

@SuppressWarnings("unused") //Used by FunctionFactory
@FunctionDef(
        name = Now.NAME,
        commonCategory = FunctionCategory.DATE,
        commonSubCategories = "Variable",
        commonReturnType = ValDateTime.class,
        commonReturnDescription = "The datetime now.",
        signatures = @FunctionSignature(
                description = "Gives the datetime now. A search works it out once, from the time that it started, " +
                        "so every use of now() in one query is the same instant. The date now is today(), and " +
                        "the start of today is startOfDay().",
                args = {}))
class Now extends AbstractDateTimeFunction {

    static final String NAME = "now";

    private final Generator generator;

    public Now(final ExpressionContext expressionContext, final String name) {
        super(expressionContext, name, 0, 0);
        generator = new StaticValueGen(ValDateTime.create(expressionContext.getDateTimeSettings().getReferenceTime()));
    }

    /// Gets the time now of an expression, which is the time that its search started.
    ///
    /// @param expressionContext The context of the expression.
    /// @return The time now.
    /// @throws IllegalArgumentException If there is no such time. The message is fit to show the query's author.
    static Instant instant(final ExpressionContext expressionContext) {
        final Long now = NullSafe.get(
                expressionContext,
                ExpressionContext::getDateTimeSettings,
                DateTimeSettings::getReferenceTime);
        if (now == null) {
            throw new IllegalArgumentException("There is no time now, as referenceTime is not set in "
                                               + "searchRequest.dateTimeSettings");
        }
        return Instant.ofEpochMilli(now);
    }

    @Override
    public Generator createGenerator() {
        return generator;
    }
}
