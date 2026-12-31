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

package stroom.query.impl;

import stroom.query.api.ExpressionTerm.Condition;

import java.util.EnumSet;
import java.util.Set;

/// What the checker of StroomQL and its fixes share: the conditions that read a term's value as dates, how a value
/// in quotes and one with a parameter are told, and the [FixListener] that a fix tells what it changes. The fix that
/// took the quotes off date terms is gone, as a date term is now constant text, which is written in quotes.
final class StroomQLFixes {

    // The conditions of a term of a date field whose value is read as dates, as in
    // ExpressionPredicateFactory.createDateTermPredicate; the others, as contains and matches regex, read it as text.
    static final Set<Condition> DATE_CONDITIONS = EnumSet.of(
            Condition.EQUALS,
            Condition.NOT_EQUALS,
            Condition.GREATER_THAN,
            Condition.GREATER_THAN_OR_EQUAL_TO,
            Condition.LESS_THAN,
            Condition.LESS_THAN_OR_EQUAL_TO,
            Condition.BETWEEN,
            Condition.IN);

    private StroomQLFixes() {
    }

    /// The text inside the quotes, if it is all in one pair of single or double quotes, or else null.
    ///
    /// @param text The text.
    /// @return The text inside the quotes, or null.
    static String unquote(final String text) {
        if (text.length() >= 2) {
            final char first = text.charAt(0);
            if ((first == '\'' || first == '"')
                && text.charAt(text.length() - 1) == first
                && text.indexOf(first, 1) == text.length() - 1) {
                return text.substring(1, text.length() - 1);
            }
        }
        return null;
    }

    /// Whether a value has a parameter, as `${from}`, whose value is only known when it is used.
    ///
    /// @param value The value.
    /// @return Whether it has one.
    static boolean hasParam(final String value) {
        return value.contains("${");
    }

    /// Takes the fixes that are made to one part.
    @FunctionalInterface
    interface FixListener {

        /// @param was What was saved, in words.
        /// @param now What is to be saved, in words.
        void fixed(String was, String now);
    }
}
