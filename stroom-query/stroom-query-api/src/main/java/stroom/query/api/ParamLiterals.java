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

package stroom.query.api;

import java.util.Arrays;
import java.util.List;

/// How the value of a parameter is written into a typed term, by the type of the term's field. A value that is a
/// parameter alone, as `${n}`, is read as the field's type, and a parameter in text, as `'host-${n}'`, is joined to
/// it as text, for a field of text only.
public interface ParamLiterals {

    /// Writes every value as text, for where the types of fields aren't known, as in the browser.
    ParamLiterals TEXT = new ParamLiterals() {
        @Override
        public String literal(final String field, final String text) {
            return StroomQLLiterals.quote(text);
        }

        @Override
        public boolean isText(final String field) {
            return true;
        }
    };

    /// Writes the text of a parameter's value as a literal of the type of a field.
    ///
    /// @param field The name of the field.
    /// @param text  The value of the parameter.
    /// @return The literal.
    /// @throws IllegalArgumentException If the text can't be read as the field's type.
    String literal(String field, String text);

    /// Splits the value of a parameter of `in` into its values, at each comma, as plain text is split.
    ///
    /// @param field The name of the field.
    /// @param text  The value of the parameter.
    /// @return The values, which may have spaces around them.
    default List<String> split(final String field, final String text) {
        return Arrays.asList(text.split(","));
    }

    /// Tells whether a field holds text, or its type isn't known, so that a parameter in text can be joined to it.
    ///
    /// @param field The name of the field.
    /// @return True if it does.
    boolean isText(String field);
}
