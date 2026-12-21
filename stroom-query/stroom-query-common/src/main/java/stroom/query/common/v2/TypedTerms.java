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

package stroom.query.common.v2;

import stroom.query.api.ExpressionCondition;
import stroom.query.api.ExpressionTerm;
import stroom.query.api.ExpressionTerm.Condition;
import stroom.query.api.StroomQLLiterals;
import stroom.query.api.StroomQLNames;

import java.util.List;
import java.util.Optional;

/// Writes a term whose value is a literal of StroomQL, as `Name = 'apple'`, as the condition that StroomQL wrote it
/// from, so that a source that tests each row itself works it out by the rules of expressions: `=` exact, with
/// nulls and errors. A term whose value is plain text, as all that was saved before literals is, has no type, so
/// keeps its own meaning and isn't written.
public final class TypedTerms {

    /// The option that `similar()` gives its term, which marks it as the search of a field of vectors by the meaning
    /// of text, so that a source refuses it of any other field rather than comparing the field with the text.
    public static final String SIMILAR_OPTION = "similar";

    private TypedTerms() {
        // Utility class.
    }

    /// Writes a term as a condition, if it is typed and its condition is one that StroomQL writes as a term with a
    /// literal: a comparison, `between`, `in` or `has`.
    ///
    /// @param term The term.
    /// @return The condition, or empty if the term has no literal or another condition, so keeps its own meaning.
    /// @throws IllegalArgumentException If the term is typed but has no field, or one whose name can't be written,
    ///                                  or a `between` hasn't two values, or a `has` has options, which only a
    ///                                  source's own search can use.
    public static Optional<ExpressionCondition> condition(final ExpressionTerm term) {
        if (!isTyped(term)) {
            return Optional.empty();
        } else if (term.getField() == null || term.getField().isBlank()) {
            throw new IllegalArgumentException("Field not set");
        } else if (isHas(term.getCondition()) && term.getOptions() != null && !term.getOptions().isEmpty()) {
            // Options, as fuzziness, are the source's own search, which Stroom can't do.
            throw new IllegalArgumentException("The term '" + term + "' has options of the source's own search, "
                                               + "which only a source that searches the field itself can use");
        }
        final String literal = term.getLiteral();
        final String operator = operator(term.getCondition());
        final String field = StroomQLNames.format(term.getField().trim());
        final String expression = switch (term.getCondition()) {
            case BETWEEN -> {
                final List<String> values = StroomQLLiterals.values(literal);
                if (values.size() != 2) {
                    throw new IllegalArgumentException("The term '" + term + "' needs two values for between");
                }
                yield field + " between " + values.get(0) + " and " + values.get(1);
            }
            case IN -> field + " in " + StroomQLLiterals.list(StroomQLLiterals.values(literal));
            default -> field + " " + operator + " " + literal.trim();
        };
        return Optional.of(ExpressionCondition.builder()
                .expression(expression)
                .enabled(term.enabled())
                .build());
    }

    /// Tells whether a condition is `has` or `has_cs`, which find words.
    ///
    /// @param condition The condition.
    /// @return True if it is.
    public static boolean isHas(final Condition condition) {
        return Condition.HAS.equals(condition) || Condition.HAS_CASE_SENSITIVE.equals(condition);
    }

    /// Tells whether a term is `similar()`'s search of a field of vectors, which only a source with such a field
    /// can do.
    ///
    /// @param term The term.
    /// @return True if it is.
    public static boolean isSimilar(final ExpressionTerm term) {
        return term.getOptions() != null && term.getOptions().containsKey(SIMILAR_OPTION);
    }

    /// Says why a term of `similar()` is refused of a field that isn't of vectors.
    ///
    /// @param field The name of the field.
    /// @return The message.
    public static String similarRefusal(final String field) {
        return "similar() finds the rows of a field of vectors nearest in meaning to text, and field \"" + field
               + "\" isn't of vectors";
    }

    /// Tells whether a term is typed, so is worked out as its condition, which can be null or an error for a row.
    ///
    /// @param term The term.
    /// @return True if it has a literal and a condition that [#condition] writes.
    public static boolean isTyped(final ExpressionTerm term) {
        return term.getLiteral() != null && operator(term.getCondition()) != null;
    }

    // The operator of a condition that StroomQL writes as a term with a literal, or null for any other.
    private static String operator(final Condition condition) {
        return switch (condition) {
            case EQUALS -> "=";
            case NOT_EQUALS -> "!=";
            case LESS_THAN -> "<";
            case LESS_THAN_OR_EQUAL_TO -> "<=";
            case GREATER_THAN -> ">";
            case GREATER_THAN_OR_EQUAL_TO -> ">=";
            case BETWEEN -> "between";
            case IN -> "in";
            case HAS -> "has";
            case HAS_CASE_SENSITIVE -> "has_cs";
            case null, default -> null;
        };
    }
}
