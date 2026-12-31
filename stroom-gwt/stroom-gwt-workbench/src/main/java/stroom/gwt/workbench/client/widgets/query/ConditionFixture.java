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

package stroom.gwt.workbench.client.widgets.query;

import stroom.gwt.workbench.client.app.rest.JsonValues;
import stroom.gwt.workbench.client.app.rest.RestReply;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/// Answers Stroom's read of a condition written in StroomQL (`POST /expression/v1/readCondition`), as the server
/// does for the stories: the names of the fields that it uses, in order, which must be among the data source's, or
/// why it can't be read. A condition whose brackets don't match can't be read. A field is a word that starts with
/// a capital letter, outside quotes, that isn't a function's name (followed by a bracket). The fields named in the
/// request (`fieldNames`), as a receipt rule's, are the ones it may use; else a fixture with no fields, as for a
/// data source whose fields aren't known, takes any.
public final class ConditionFixture {

    /// The path of the read.
    public static final String READ_CONDITION = "/expression/v1/readCondition";

    private final Set<String> fields;

    /// @param fields The names of the data source's fields, or none if they aren't known.
    public ConditionFixture(final Set<String> fields) {
        this.fields = fields;
    }

    /// @param requestJson The read's request.
    /// @return The reply, as the server gives it.
    public RestReply read(final String requestJson) {
        final Object request = JsonValues.parse(requestJson);
        final Object expression = request instanceof Map
                ? ((Map<?, ?>) request).get("expression")
                : null;
        final Object fieldNames = request instanceof Map
                ? ((Map<?, ?>) request).get("fieldNames")
                : null;
        final Map<String, Object> result = new LinkedHashMap<>();
        final String error = errorOf(expression == null
                ? ""
                : expression.toString(), fieldNames instanceof final List<?> names
                ? names
                : null);
        if (error == null) {
            result.put("fields", fieldsOf(expression.toString()));
        } else {
            result.put("error", error);
        }
        return RestReply.json(JsonValues.toJson(result));
    }

    private String errorOf(final String expression, final List<?> fieldNames) {
        if (expression.trim().isEmpty()) {
            return "Must have a condition, written in StroomQL, as lowerCase(Feed) = 'x'";
        }
        int depth = 0;
        boolean quoted = false;
        for (int i = 0; i < expression.length(); i++) {
            final char c = expression.charAt(i);
            if (c == '\'') {
                quoted = !quoted;
            } else if (!quoted && c == '(') {
                depth++;
            } else if (!quoted && c == ')') {
                depth--;
            }
        }
        if (depth != 0 || quoted) {
            return "The condition '" + expression + "' can't be read: a bracket or quote isn't closed";
        }
        for (final String field : fieldsOf(expression)) {
            if (fieldNames != null && !fieldNames.contains(field)) {
                return "The condition uses the field '" + field + "', which isn't one of the fields here";
            } else if (fieldNames == null && !fields.isEmpty() && !fields.contains(field)) {
                return "The condition uses the field '" + field + "', which the data source hasn't";
            }
        }
        return null;
    }

    private static List<String> fieldsOf(final String expression) {
        final List<String> found = new ArrayList<>();
        boolean quoted = false;
        int i = 0;
        while (i < expression.length()) {
            final char c = expression.charAt(i);
            if (c == '\'') {
                quoted = !quoted;
                i++;
            } else if (!quoted && Character.isLetter(c)) {
                final int start = i;
                while (i < expression.length() && Character.isLetterOrDigit(expression.charAt(i))) {
                    i++;
                }
                final String word = expression.substring(start, i);
                final boolean function = i < expression.length() && expression.charAt(i) == '(';
                if (!function && Character.isUpperCase(c) && !found.contains(word)) {
                    found.add(word);
                }
            } else {
                i++;
            }
        }
        return found;
    }
}
