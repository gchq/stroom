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

import stroom.query.api.DateTimeSettings;
import stroom.query.api.ExpressionItem;
import stroom.query.api.ExpressionOperator;
import stroom.query.api.ExpressionTerm;
import stroom.query.api.StroomQLLiterals;
import stroom.query.api.datasource.FieldType;
import stroom.query.api.datasource.QueryField;
import stroom.query.language.functions.ValDateTime;
import stroom.util.shared.NullSafe;

import java.time.DateTimeException;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;

/// Turns the values of an expression's date terms, such as `startOfDay() - P1D`, into absolute UTC dates.
///
/// This is for data sources whose queries are built by code that isn't given the date time settings of the
/// search. It lets them follow the time zone and reference time of the search as every other data source
/// does. The words of a dictionary are not resolved, as the term only names the dictionary.
public final class DateTermResolver {

    private static final String DELIMITER = ",";

    private DateTermResolver() {
        // Static methods only.
    }

    /// Resolves the date terms of an expression.
    ///
    /// @param expression       The expression, or `null`.
    /// @param fields           The fields of the data source.
    /// @param dateTimeSettings The date time settings of the search, or `null`.
    /// @return A copy of the expression with its date terms resolved. A value that can't be read is left as
    /// it is, for whatever reads it next to report, and so are disabled terms, as nothing reads them.
    /// @throws DateTimeException If the time zone of the search is unknown and there is a date with no offset or one
    ///                           that is relative, such as `startOfDay()`. What reads it next would take it to be
    ///                           UTC. This
    ///                           includes `now()`, as it does in the searches of other data sources.
    public static ExpressionOperator resolve(final ExpressionOperator expression,
                                             final Collection<QueryField> fields,
                                             final DateTimeSettings dateTimeSettings) {
        if (expression == null || !expression.enabled() || dateTimeSettings == null) {
            return expression;
        }
        final Set<String> dateFields = fields.stream()
                .filter(field -> FieldType.DATE.equals(field.getFldType()))
                .map(QueryField::getFldName)
                .collect(Collectors.toSet());
        return resolveOperator(expression, dateFields, dateTimeSettings);
    }

    private static ExpressionOperator resolveOperator(final ExpressionOperator operator,
                                                      final Set<String> dateFields,
                                                      final DateTimeSettings dateTimeSettings) {
        final List<ExpressionItem> children = new ArrayList<>();
        for (final ExpressionItem child : NullSafe.list(operator.getChildren())) {
            if (child == null || !child.enabled()) {
                children.add(child);
            } else if (child instanceof final ExpressionOperator childOperator) {
                children.add(resolveOperator(childOperator, dateFields, dateTimeSettings));
            } else if (child instanceof final ExpressionTerm term
                       && dateFields.contains(term.getField())
                       && term.hasLiteral()) {
                // Each date term of a literal is resolved on its own. Text that is a date term is too, as plain
                // values were, so that what the query's author wrote is in the time zone of the query, and other
                // text is left as it is.
                children.add(term.copy()
                        .literal(StroomQLLiterals.mapValues(term.getLiteral(), value ->
                                List.of(StroomQLLiterals.isText(value)
                                        ? resolveText(value, dateTimeSettings)
                                        : resolveValue(value, dateTimeSettings, true))))
                        .build());
            } else if (child instanceof final ExpressionTerm term
                       && dateFields.contains(term.getField())
                       && !NullSafe.isBlankString(term.getValue())) {
                children.add(term.copy()
                        .value(resolveValue(term.getValue(), dateTimeSettings, false))
                        .build());
            } else {
                children.add(child);
            }
        }
        return operator.copy().children(children).build();
    }

    // Text that is a date term, as its datetime, or else the text as it is. The text is one value, as a literal lists
    // its values apart, so it isn't split at its commas.
    private static String resolveText(final String literal, final DateTimeSettings dateTimeSettings) {
        final String text = StroomQLLiterals.text(literal).trim();
        try {
            return DateExpressionParser.parse(text, dateTimeSettings)
                    .map(date -> written(date.toInstant(), true))
                    .orElse(literal);
        } catch (final DateTimeException | ArithmeticException e) {
            if (DateExpressionParser.isDateInUtc(text, dateTimeSettings)) {
                // So it is the time zone that can't be read.
                throw e;
            }
            return literal;
        }
    }

    // A datetime, with 6 or 9 digits of a second if it needs them, so that no part of one is lost. In a literal it
    // is written as StroomQL makes it, as datetime('2024-07-01T09:30:00Z'), as there is no literal of a datetime, and
    // as a plain value it is its text.
    private static String written(final Instant instant, final boolean literal) {
        final ValDateTime dateTime = ValDateTime.create(instant);
        if (!literal) {
            return dateTime.toString();
        }
        final StringBuilder sb = new StringBuilder();
        dateTime.appendString(sb);
        return sb.toString();
    }

    // A value is one date or, for conditions such as between and in, a list of them.
    private static String resolveValue(final String value,
                                       final DateTimeSettings dateTimeSettings,
                                       final boolean literal) {
        final List<String> dates = new ArrayList<>();
        for (final String part : DateExpressionParser.splitValues(value)) {
            final String trimmed = part.trim();
            try {
                dates.add(DateExpressionParser.parse(trimmed, dateTimeSettings)
                        .map(date -> written(date.toInstant(), literal))
                        .orElse(part));
            } catch (final DateTimeException | ArithmeticException e) {
                if (DateExpressionParser.isDateInUtc(trimmed, dateTimeSettings)) {
                    // So it is the time zone that can't be read.
                    throw e;
                }
                return value;
            }
        }
        return String.join(DELIMITER, dates);
    }
}
