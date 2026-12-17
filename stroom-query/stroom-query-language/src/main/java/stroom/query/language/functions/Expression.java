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

import stroom.query.language.functions.ref.ValueReferenceIndex;

import java.util.Map;
import java.util.regex.Pattern;

@ArchitecturalFunction
public class Expression implements Function {

    // A call of a function that reads the window of its row. Each one is written with the windows that it reads as
    // its last parameter, so it is found by its name in the text of the expression.
    private static final Pattern WINDOW_FUNCTION = Pattern.compile("\\b(?:" + WindowStart.NAME + "|"
                                                                   + WindowEnd.NAME + "|" + WindowKey.NAME + "|"
                                                                   + Lag.NAME + "|" + Lead.NAME + ")\\(");

    private Function function;
    private boolean hasAggregate;

    @Override
    public void setParams(final Param[] params) {
        final Param param = params[0];
        if (param instanceof Function) {
            function = (Function) param;
        } else {
            function = new StaticValueFunction((Val) param);
        }

        this.hasAggregate = function.hasAggregate();
    }

    /// Gets the function that the expression works out.
    ///
    /// @return The function, or `null` if the expression has not been given one.
    Function getFunction() {
        return function;
    }

    @Override
    public Type staticType() {
        return function == null
                ? null
                : function.staticType();
    }

    @Override
    public void setStaticMappedValues(final Map<String, String> staticMappedValues) {
        if (function != null) {
            function.setStaticMappedValues(staticMappedValues);
        }
    }

    @Override
    public void addValueReferences(final ValueReferenceIndex valueReferenceIndex) {
        if (function != null) {
            function.addValueReferences(valueReferenceIndex);
        }
    }

    @Override
    public Generator createGenerator() {
        return function.createGenerator();
    }

    @Override
    public String toString() {
        if (function == null) {
            return "";
        }

        return function.toString();
    }

    @Override
    public boolean isAggregate() {
        return false;
    }

    @Override
    public boolean hasAggregate() {
        return hasAggregate;
    }

    /// Whether the expression reads the window of its row, as `windowStart()` and `lag()` do, which only a row that
    /// has been put into its windows has.
    ///
    /// @return True if it calls a function that reads the window.
    public boolean usesWindow() {
        return WINDOW_FUNCTION.matcher(toString()).find();
    }

    @Override
    public boolean requiresChildData() {
        return function.requiresChildData();
    }
}
