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
import java.util.Arrays;
import java.util.List;

// Works out expressions of lists and JSON on a row with one field, named 'field', of any type.
final class ListJsonTestUtil {

    private ListJsonTestUtil() {
        // Static methods only.
    }

    // The type and text of the result of an expression, as describe() gives it.
    static String eval(final String expression) throws ParseException {
        return eval(expression, ValNull.INSTANCE);
    }

    // The type and text of the result of an expression with a field.
    static String eval(final String expression, final Val field) throws ParseException {
        return describe(DateFunctionTestUtil.eval(DateFunctionTestUtil.LONDON, expression, field));
    }

    // The type and text of a value, `null` or `error` and its message.
    static String describe(final Val val) {
        if (val.type().isNull()) {
            return "null";
        } else if (val instanceof final ValErr err) {
            return "error " + err.getMessage();
        }
        return val.type().getName() + " " + val;
    }

    // A list of text, for a field.
    static Val strings(final String... values) {
        return ValList.ofAny(List.of(Arrays.stream(values).map(ValString::create).toArray(Val[]::new)));
    }
}
