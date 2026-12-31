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

import com.fasterxml.jackson.databind.JsonNode;

import java.text.ParseException;
import java.util.ArrayList;
import java.util.List;

/// `jsonValue(doc, '$.user.name')`, which picks a value of JSON by a path, as `doc['user']['name']` does.
@SuppressWarnings("unused") // Used by FunctionFactory
@FunctionDef(
        name = JsonValue.NAME,
        commonCategory = FunctionCategory.JSON,
        commonReturnType = ValJson.class,
        commonReturnDescription = "The value, as JSON, or null if it isn't there or is JSON's null.",
        signatures = @FunctionSignature(
                description = "Picks a value of JSON by a path: $ and then the names and numbers of its values, "
                              + "from 0, as $.user.name, $.groups[0] or $['first name']. It gives the same as "
                              + "doc['user']['name'], and text is read as JSON first, as parseJson() reads it.",
                args = {
                        @FunctionArg(
                                name = "json",
                                description = "The JSON, or its text.",
                                argType = {ValJson.class, ValString.class}),
                        @FunctionArg(
                                name = "path",
                                description = "The path, in quotes, as '$.user.name'.",
                                argType = ValString.class)}))
class JsonValue extends AbstractValuesFunction {

    static final String NAME = "jsonValue";

    /// Creates the function.
    ///
    /// @param name The name the function was called by.
    public JsonValue(final String name) {
        super(name, 2, 2);
    }

    @Override
    void check(final Param[] params) throws ParseException {
        // A path that is written is read once, so that a mistake is said at once.
        if (params[1] instanceof final ValString path) {
            readPath(path.toString());
        }
    }

    @Override
    Val apply(final Val[] vals) {
        final Val notAValue = ArgTypes.notAValue(vals);
        if (notAValue != null) {
            return notAValue;
        }
        final List<Val> path;
        try {
            path = readPath(vals[1].toString());
        } catch (final ParseException e) {
            return ValErr.create(e.getMessage());
        }
        Val value = vals[0] instanceof ValString
                ? Casts.toJson(vals[0])
                : vals[0];
        for (final Val key : path) {
            value = Index.pick(value, key);
        }
        return value;
    }

    /// Reads a path of JSON: `$`, and then `.name`, `['name']` or `[0]` for each step.
    ///
    /// @param path The path.
    /// @return The names, as text, and numbers, as longs, of the steps.
    /// @throws ParseException If it isn't a path.
    static List<Val> readPath(final String path) throws ParseException {
        final List<Val> steps = new ArrayList<>();
        if (!path.startsWith("$")) {
            throw notAPath(path);
        }
        int i = 1;
        while (i < path.length()) {
            final char c = path.charAt(i);
            if (c == '.') {
                int end = i + 1;
                while (end < path.length() && path.charAt(end) != '.' && path.charAt(end) != '[') {
                    end++;
                }
                if (end == i + 1) {
                    throw notAPath(path);
                }
                steps.add(ValString.create(path.substring(i + 1, end)));
                i = end;
            } else if (c == '[') {
                i = readBracket(path, i + 1, steps);
            } else {
                throw notAPath(path);
            }
        }
        return steps;
    }

    // Reads a step in brackets, a number or a name in quotes, from after its [, and gives where the step after it is
    private static int readBracket(final String path, final int start, final List<Val> steps) throws ParseException {
        if (start >= path.length()) {
            throw notAPath(path);
        }
        final char quote = path.charAt(start);
        if (quote == '\'' || quote == '"') {
            final StringBuilder name = new StringBuilder();
            int i = start + 1;
            while (i < path.length() && path.charAt(i) != quote) {
                if (path.charAt(i) == '\\' && i + 1 < path.length()) {
                    i++;
                }
                name.append(path.charAt(i));
                i++;
            }
            if (i + 1 >= path.length() || path.charAt(i + 1) != ']') {
                throw notAPath(path);
            }
            steps.add(ValString.create(name.toString()));
            return i + 2;
        }
        int end = start;
        while (end < path.length() && Character.isDigit(path.charAt(end))) {
            end++;
        }
        if (end == start || end >= path.length() || path.charAt(end) != ']') {
            throw notAPath(path);
        }
        try {
            steps.add(ValLong.create(Long.parseLong(path.substring(start, end))));
        } catch (final NumberFormatException e) {
            throw notAPath(path);
        }
        return end + 1;
    }

    private static ParseException notAPath(final String path) {
        return new ParseException("'" + path + "' isn't a path of JSON, such as $.user.name, $.groups[0] or "
                                  + "$['first name']", 0);
    }
}
