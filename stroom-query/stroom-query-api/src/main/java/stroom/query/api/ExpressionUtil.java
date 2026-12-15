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

package stroom.query.api;

import stroom.docref.DocRef;
import stroom.query.api.ExpressionOperator.Op;
import stroom.query.api.ExpressionTerm.Condition;
import stroom.query.api.datasource.QueryField;
import stroom.util.shared.NullSafe;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Predicate;
import java.util.stream.Collectors;

public class ExpressionUtil {

    private ExpressionUtil() {
        // Utility class.
    }

    public static ExpressionOperator equals(final String field, final String value) {
        return ExpressionOperator.builder()
                .addTerm(field, Condition.EQUALS, value)
                .build();
    }

    public static ExpressionOperator equalsCaseSense(final String field, final String value) {
        return ExpressionOperator.builder()
                .addTerm(field, Condition.EQUALS_CASE_SENSITIVE, value)
                .build();
    }

    public static ExpressionOperator equalsBoolean(final QueryField field, final boolean value) {
        return ExpressionOperator.builder()
                .addBooleanTerm(field, Condition.EQUALS, value)
                .build();
    }

    public static ExpressionOperator equalsDate(final QueryField field, final String value) {
        return ExpressionOperator.builder()
                .addDateTerm(field, Condition.EQUALS, value)
                .build();
    }

    public static ExpressionOperator equalsDocRef(final QueryField field, final DocRef value) {
        return ExpressionOperator.builder()
                .addDocRefTerm(field, Condition.IS_DOC_REF, value)
                .build();
    }

    public static ExpressionOperator equalsId(final QueryField field, final long value) {
        return ExpressionOperator.builder()
                .addIdTerm(field, Condition.EQUALS, value)
                .build();
    }

    public static ExpressionOperator equalsInteger(final QueryField field, final int value) {
        return ExpressionOperator.builder()
                .addIntegerTerm(field, Condition.EQUALS, value)
                .build();
    }

    public static ExpressionOperator equalsLong(final QueryField field, final long value) {
        return ExpressionOperator.builder()
                .addLongTerm(field, Condition.EQUALS, value)
                .build();
    }

    public static ExpressionOperator equalsFloat(final QueryField field, final float value) {
        return ExpressionOperator.builder()
                .addFloatTerm(field, Condition.EQUALS, value)
                .build();
    }

    public static ExpressionOperator equalsDouble(final QueryField field, final double value) {
        return ExpressionOperator.builder()
                .addDoubleTerm(field, Condition.EQUALS, value)
                .build();
    }

    public static ExpressionOperator equalsText(final QueryField field, final String value) {
        return ExpressionOperator.builder()
                .addTextTerm(field, Condition.EQUALS, value)
                .build();
    }

    public static ExpressionOperator equalsDocRef(final String field, final DocRef value) {
        return ExpressionOperator.builder()
                .addDocRefTerm(field, Condition.EQUALS, value)
                .build();
    }

    /**
     * @return True if there are at least one enabled term or condition under the expressionOperator
     */
    public static boolean hasTerms(final ExpressionOperator expressionOperator) {
        if (expressionOperator != null) {
            for (final ExpressionItem child : NullSafe.list(expressionOperator.getChildren())) {
                if (child != null && child.enabled()) {
                    if (child instanceof final ExpressionOperator childOperator) {
                        if (hasTerms(childOperator)) {
                            return true;
                        }
                    } else {
                        // Found an enabled term or condition so our work is done
                        return true;
                    }
                }
            }
        }
        return false;
    }

    public static int termCount(final ExpressionOperator expressionOperator) {
        return terms(expressionOperator, null).size();
    }

    public static int termCount(final ExpressionOperator expressionOperator,
                                final String fieldName) {
        return termCount(expressionOperator, Collections.singleton(fieldName));
    }

    public static int termCount(final ExpressionOperator expressionOperator,
                                final Collection<String> fieldNames) {
        return terms(expressionOperator, fieldNames).size();
    }

    /// Gives the fields of the enabled terms and conditions of an expression, as what reads the values of each row
    /// needs those of every field that the expression tests.
    ///
    /// @param expressionOperator The expression, or null.
    /// @return The fields, in the order of the terms and conditions, with any that more than one tests repeated.
    public static List<String> fields(final ExpressionOperator expressionOperator) {
        final List<String> fields = new ArrayList<>();
        addFields(expressionOperator, fields);
        return fields;
    }

    private static void addFields(final ExpressionOperator expressionOperator, final List<String> fields) {
        if (ExpressionItem.isEnabled(expressionOperator) && expressionOperator.hasChildren()) {
            for (final ExpressionItem item : expressionOperator.getChildren()) {
                if (item.enabled()) {
                    if (item instanceof final ExpressionTerm term) {
                        fields.add(term.getField());
                    } else if (item instanceof final ExpressionCondition condition) {
                        fields.addAll(NullSafe.list(condition.getFields()));
                    } else if (item instanceof final ExpressionOperator operator) {
                        addFields(operator, fields);
                    }
                }
            }
        }
    }

    public static List<String> values(final ExpressionOperator expressionOperator) {
        return terms(expressionOperator,
                null).stream().map(ExpressionTerm::getValue).collect(Collectors.toList());
    }

    public static List<String> values(final ExpressionOperator expressionOperator, final String fieldName) {
        return terms(expressionOperator,
                Collections.singleton(fieldName)).stream().map(ExpressionTerm::getValue).collect(
                Collectors.toList());
    }

    public static List<ExpressionTerm> terms(final ExpressionOperator expressionOperator,
                                             final Collection<String> fieldNames) {
        final List<ExpressionTerm> terms = new ArrayList<>();
        addTerms(expressionOperator, fieldNames, terms);
        return terms;
    }

    private static void addTerms(final ExpressionOperator expressionOperator,
                                 final Collection<String> fieldNames,
                                 final List<ExpressionTerm> terms) {
        // This if condition used to include
        // !Op.NOT.equals(expressionOperator.op()
        // but we have no idea why. If you remember why, then add it back in with a comment
        // explaining why
        if (ExpressionItem.isEnabled(expressionOperator) && expressionOperator.hasChildren()) {
            for (final ExpressionItem item : expressionOperator.getChildren()) {
                if (item.enabled()) {
                    if (item instanceof final ExpressionTerm expressionTerm) {
                        if (fieldNames == null || fieldNames.stream()
                                .anyMatch(fieldName ->
                                        fieldName.equals(expressionTerm.getField()) &&
                                        (Condition.IS_DOC_REF.equals(expressionTerm.getCondition()) &&
                                         expressionTerm.getDocRef() != null &&
                                         expressionTerm.getDocRef().getUuid() != null) ||
                                        (expressionTerm.getValue() != null &&
                                         !expressionTerm.getValue().isEmpty()))) {
                            terms.add(expressionTerm);
                        }
                    } else if (item instanceof ExpressionOperator) {
                        addTerms((ExpressionOperator) item, fieldNames, terms);
                    }
                }
            }
        }
    }

    public static ExpressionOperator copyOperator(final ExpressionOperator operator) {
        return copyOperator(operator, null);
    }

    /**
     * Return a deep copy of operator where items are only included in the copy if filter
     * returns true. If an operator is excluded by the filter, then any of its children are
     * also excluded.
     */
    public static ExpressionOperator copyOperator(final ExpressionOperator operator,
                                                  final Predicate<ExpressionItem> filter) {
        if (operator == null) {
            return null;
        }

        final Predicate<ExpressionItem> effectiveFilter = NullSafe.predicate(filter, true);

        if (effectiveFilter.test(operator)) {
            final ExpressionOperator.Builder builder = ExpressionOperator
                    .builder()
                    .enabled(operator.getEnabled())
                    .op(operator.getOp());
            if (operator.getChildren() != null) {
                operator.getChildren()
                        .stream()
                        .filter(effectiveFilter)
                        .forEach(item -> {
                            ExpressionItem childCopy = null;
                            if (item instanceof ExpressionOperator) {
                                childCopy = copyOperator((ExpressionOperator) item, effectiveFilter);

                            } else if (item instanceof ExpressionTerm) {
                                childCopy = copyTerm((ExpressionTerm) item, effectiveFilter);
                            } else if (item instanceof final ExpressionCondition condition) {
                                // A condition can't be changed, so is its own copy.
                                childCopy = condition;
                            }
                            NullSafe.consume(childCopy, builder::addItem);
                        });
            }
            return builder.build();
        } else {
            return null;
        }
    }

    public static ExpressionTerm copyTerm(final ExpressionTerm term) {
        return copyTerm(term, null);
    }

    /**
     * Return a copy of term if filter returns true.
     */
    public static ExpressionTerm copyTerm(final ExpressionTerm term,
                                          final Predicate<ExpressionItem> filter) {
        if (term == null) {
            return null;
        }
        final Predicate<ExpressionItem> effectiveFilter = NullSafe.predicate(filter, true);
        if (effectiveFilter.test(term)) {
            // A copy keeps a literal value as a literal.
            return term.copy().build();
        } else {
            return null;
        }
    }

    public static SearchRequest replaceExpressionParameters(final SearchRequest searchRequest) {
        SearchRequest result = searchRequest;
        if (searchRequest != null && searchRequest.getQuery() != null) {
            final Query query = replaceExpressionParameters(searchRequest.getQuery());
            result = searchRequest.copy().query(query).build();
        }
        return result;
    }

    public static Query replaceExpressionParameters(final Query query) {
        Query result = query;
        if (query != null) {
            ExpressionOperator expression = query.getExpression();
            if (query.getParams() != null && expression != null) {
                final ParamValues paramValues = ParamUtil.createParamValueFunction(query.getParams());
                expression = replaceExpressionParameters(expression, paramValues, false);
            }
            result = query.copy().expression(expression).build();
        }
        return result;
    }

    public static ExpressionOperator replaceExpressionParameters(final ExpressionOperator operator,
                                                                 final List<Param> params) {
        final ExpressionOperator result;
        if (operator != null) {
            final ParamValues paramValues = ParamUtil.createParamValueFunction(params);
            result = replaceExpressionParameters(operator, paramValues, false);
        } else {
            result = null;
        }
        return result;
    }

    public static ExpressionOperator replaceExpressionParameters(final ExpressionOperator operator,
                                                                 final ParamValues paramValues,
                                                                 final boolean keepUnmatched) {
        return replaceExpressionParameters(operator, paramValues, keepUnmatched, ParamLiterals.TEXT);
    }

    /// Gives a search request with the parameters in the values of its expression's terms replaced, each value of
    /// a typed term that is a parameter alone written as a literal of its field's type.
    ///
    /// @param searchRequest The search request, which may be null.
    /// @param literals      How a parameter's value is written as a literal of a field's type.
    /// @return The search request with its parameters replaced.
    /// @throws IllegalArgumentException If a parameter's value can't be read as its field's type.
    public static SearchRequest replaceExpressionParameters(final SearchRequest searchRequest,
                                                            final ParamLiterals literals) {
        if (searchRequest == null
            || searchRequest.getQuery() == null
            || searchRequest.getQuery().getParams() == null
            || searchRequest.getQuery().getExpression() == null) {
            return searchRequest;
        }
        final Query query = searchRequest.getQuery();
        final ParamValues paramValues = ParamUtil.createParamValueFunction(query.getParams());
        return searchRequest.copy()
                .query(query.copy()
                        .expression(replaceExpressionParameters(query.getExpression(), paramValues, false, literals))
                        .build())
                .build();
    }

    /// Gives an expression with the parameters in the values of its terms replaced.
    ///
    /// @param operator      The expression.
    /// @param paramValues   The values of the parameters.
    /// @param keepUnmatched Whether a parameter with no value is kept as it is, rather than left out.
    /// @param literals      How a parameter's value is written as a literal of a field's type.
    /// @return The expression with its parameters replaced.
    /// @throws IllegalArgumentException If a parameter's value can't be read as its field's type.
    public static ExpressionOperator replaceExpressionParameters(final ExpressionOperator operator,
                                                                 final ParamValues paramValues,
                                                                 final boolean keepUnmatched,
                                                                 final ParamLiterals literals) {
        final ExpressionOperator.Builder builder = ExpressionOperator
                .builder()
                .enabled(operator.getEnabled())
                .op(operator.getOp());
        if (operator.getChildren() != null) {
            for (final ExpressionItem child : operator.getChildren()) {
                if (child instanceof final ExpressionOperator childOperator) {
                    builder.addOperator(replaceExpressionParameters(childOperator, paramValues, keepUnmatched,
                            literals));

                } else if (child instanceof final ExpressionTerm term) {
                    builder.addTerm(replaceTermParameters(term, paramValues, keepUnmatched, literals));
                } else {
                    // A condition is given its parameters by param(), so is kept as it is.
                    builder.addItem(child);
                }
            }
        }
        return builder.build();
    }

    /// Gives a term with the parameters in its value replaced, each value of a literal that is a parameter alone
    /// written as text, as the types of fields aren't known.
    ///
    /// @param term          The term.
    /// @param paramValues   The values of the parameters.
    /// @param keepUnmatched Whether a parameter with no value is kept as it is, rather than left out.
    /// @return The term with its parameters replaced.
    public static ExpressionTerm replaceTermParameters(final ExpressionTerm term,
                                                       final ParamValues paramValues,
                                                       final boolean keepUnmatched) {
        return replaceTermParameters(term, paramValues, keepUnmatched, ParamLiterals.TEXT);
    }

    /// Gives a term with the parameters in its value replaced. In a literal, each value that is a parameter alone,
    /// as `${n}` is, is read as the type of the term's field, and written as a literal of it, so that the value
    /// can't change the literal; for in, a parameter of values separated by commas gives each of them, as it does
    /// in plain text. A parameter in text, as `'host-${n}'`, is joined to the text, for a field of text only. The
    /// pattern of `has` is text whatever its field. A term that takes no parameters, as StroomQL writes one whose
    /// text has `${` in it, is kept as it is.
    ///
    /// @param term          The term.
    /// @param paramValues   The values of the parameters.
    /// @param keepUnmatched Whether a parameter with no value is kept as it is, rather than left out.
    /// @param literals      How a parameter's value is written as a literal of the field's type.
    /// @return The term with its parameters replaced.
    /// @throws IllegalArgumentException If a parameter's value can't be read as the field's type, or a parameter
    ///                                  is in text of a field that isn't of text.
    public static ExpressionTerm replaceTermParameters(final ExpressionTerm term,
                                                       final ParamValues paramValues,
                                                       final boolean keepUnmatched,
                                                       final ParamLiterals literals) {
        if (!term.takesParams()) {
            // Its text is as it is written, as StroomQL's is.
            return term;
        }
        final ExpressionTerm.Builder builder = term.copy().enabled(term.enabled());
        if (!term.hasLiteral()) {
            return builder
                    .value(ParamUtil.replaceTermValueParameters(term.getValue(), paramValues, keepUnmatched))
                    .build();
        }
        final boolean in = Condition.IN.equals(term.getCondition());
        final boolean has = Condition.HAS.equals(term.getCondition())
                            || Condition.HAS_CASE_SENSITIVE.equals(term.getCondition());
        final ParamLiterals typed = has
                ? ParamLiterals.TEXT
                : literals;
        final String field = term.getField();
        return builder.literal(StroomQLLiterals.mapValues(term.getLiteral(), value -> {
            if (StroomQLLiterals.isText(value) && value.contains("${")) {
                return List.of(textWithParameters(term, value, paramValues, keepUnmatched, typed));
            } else if (!isParam(value)) {
                return List.of(value);
            }
            final String replaced = ParamUtil.replaceTermValueParameters(value, paramValues, keepUnmatched);
            if (value.equals(replaced)) {
                return List.of(value);
            } else if (!in) {
                return List.of(typed.literal(field, replaced));
            }
            final List<String> values = new ArrayList<>();
            for (final String one : typed.split(field, replaced)) {
                if (!one.trim().isEmpty()) {
                    values.add(typed.literal(field, one.trim()));
                }
            }
            return values;
        })).build();
    }

    // Text with parameters in it, which are joined to it as text, for a field of text only.
    private static String textWithParameters(final ExpressionTerm term,
                                             final String value,
                                             final ParamValues paramValues,
                                             final boolean keepUnmatched,
                                             final ParamLiterals literals) {
        final String text = StroomQLLiterals.text(value);
        final String replaced = ParamUtil.replaceTermValueParameters(text, paramValues, keepUnmatched);
        if (text.equals(replaced)) {
            return value;
        } else if (!literals.isText(term.getField())) {
            throw new IllegalArgumentException("The term '" + term + "' has a parameter in text, which is joined to "
                                               + "it as text, so is only for a field of text. A value that is a "
                                               + "parameter alone, as ${x}, is read as the field's type");
        }
        return StroomQLLiterals.quote(replaced);
    }

    /// Tells whether a value of a literal is a parameter alone, as `${feed}`, which is a parameter, where one in
    /// quotes, as `'${feed}'`, is text.
    ///
    /// @param value A value of a literal.
    /// @return Whether it is a parameter alone.
    public static boolean isParam(final String value) {
        return value.startsWith("${") && value.endsWith("}") && value.indexOf('}') == value.length() - 1;
    }

    public static boolean validateExpressionTerms(final ExpressionItem expressionItem,
                                                  final Predicate<ExpressionTerm> predicate) {
        final AtomicBoolean isValid = new AtomicBoolean(false);
        walkExpressionTree(expressionItem, expressionItem2 -> {
            if (expressionItem2 instanceof ExpressionTerm) {
                isValid.set(predicate.test((ExpressionTerm) expressionItem2));
                return isValid.get();
            } else {
                return true;
            }
        });
        return isValid.get();
    }

    public static boolean walkExpressionTree(final ExpressionItem expressionItem,
                                             final ExpressionItemVisitor itemVisitor) {

        boolean continueWalking = true;
        if (expressionItem != null) {
            if (itemVisitor != null) {
                continueWalking = itemVisitor.visit(expressionItem);
            }
            if (continueWalking) {
                if (expressionItem instanceof final ExpressionOperator expressionOperator) {
                    final List<ExpressionItem> children = expressionOperator.getChildren();
                    if (children != null && !children.isEmpty()) {
                        for (final ExpressionItem child : children) {
                            continueWalking = walkExpressionTree(child, itemVisitor);
                            if (!continueWalking) {
                                break;
                            }
                        }
                    }
                }
            }
        }
        return continueWalking;
    }

    /**
     * Simplify an expression to improve comprehension and make processing faster.
     *
     * @param item The expression to simplify.
     * @return The simplified expression.
     */
    public static ExpressionOperator simplify(final ExpressionOperator item) {
        final ExpressionItem expressionItem = simplifyExpressionItem(item);
        if (expressionItem == null) {
            return null;
        }
        if (expressionItem instanceof ExpressionOperator) {
            return (ExpressionOperator) expressionItem;
        }
        return ExpressionOperator.builder()
                .op(Op.AND)
                .children(Collections.singletonList(expressionItem))
                .build();
    }

    private static ExpressionItem simplifyExpressionItem(final ExpressionItem item) {
        // Remove null or disabled.
        if (item == null || !item.enabled()) {
            return null;
        }

        if (item instanceof final ExpressionOperator operator) {

            // Remove empty children.
            final List<ExpressionItem> children = operator.getChildren();
            if (children == null || children.isEmpty()) {
                return null;
            }

            final List<ExpressionItem> simplifiedChildren = new ArrayList<>(children.size());
            for (final ExpressionItem child : children) {
                final ExpressionItem simplifiedChild = simplifyExpressionItem(child);
                if (simplifiedChild != null) {
                    if (simplifiedChild instanceof final ExpressionOperator childOperator) {
                        if (childOperator.getChildren() != null && !childOperator.getChildren().isEmpty()) {
                            if (childOperator.getChildren().size() == 1) {
                                if (!Op.NOT.equals(operator.op()) && !Op.NOT.equals(childOperator.op())) {
                                    // Simplify AND(AND()) or AND(OR()) or OR(AND()) or OR(OR())
                                    simplifiedChildren.add(childOperator.getChildren().get(0));
                                } else {
                                    simplifiedChildren.add(childOperator);
                                }
                            } else {
                                simplifiedChildren.add(childOperator);
                            }
                        }
                    } else {
                        simplifiedChildren.add(simplifiedChild);
                    }
                }
            }

            if (simplifiedChildren.isEmpty()) {
                return null;
            }

            // Simplify NOT(NOT(x)) to x, as the two cancel out.
            if (Op.NOT.equals(operator.op())
                && simplifiedChildren.size() == 1
                && simplifiedChildren.get(0) instanceof final ExpressionOperator childOperator
                && Op.NOT.equals(childOperator.op())
                && childOperator.getChildren().size() == 1) {
                return childOperator.getChildren().get(0);
            }

            return ExpressionOperator.builder().op(operator.op()).children(simplifiedChildren).build();
        }

        return item;
    }

    public static ExpressionOperator combine(final ExpressionOperator in,
                                             final ExpressionOperator decoration) {
        if (in == null) {
            return decoration;
        } else if (decoration == null) {
            return in;
        }

        return ExpressionOperator
                .builder()
                .addOperator(in)
                .addOperator(decoration)
                .build();
    }

    /**
     * There are various places in the code where we do parameter substitution etc and we want to filter out empty
     * terms. This method is used to identify terms that we should ignore in those circumstances.
     * <p>
     * Note that it filters empty string values which is only applicable if we have performed parameter substitution.
     */
    public static boolean isValidTerm(final ExpressionTerm term,
                                      final boolean allowBlankValues) {
        if (term == null || !term.enabled() || term.getField() == null || term.getCondition() == null) {
            return false;
        }

        return switch (term.getCondition()) {
            case CONTAINS,
                 CONTAINS_CASE_SENSITIVE,
                 EQUALS,
                 EQUALS_CASE_SENSITIVE,
                 STARTS_WITH,
                 STARTS_WITH_CASE_SENSITIVE,
                 ENDS_WITH,
                 ENDS_WITH_CASE_SENSITIVE,
                 NOT_EQUALS,
                 NOT_EQUALS_CASE_SENSITIVE,
                 GREATER_THAN,
                 GREATER_THAN_OR_EQUAL_TO,
                 LESS_THAN,
                 LESS_THAN_OR_EQUAL_TO,
                 BETWEEN, MATCHES_REGEX,
                 MATCHES_REGEX_CASE_SENSITIVE,
                 WORD_BOUNDARY,
                 HAS,
                 HAS_CASE_SENSITIVE -> {
                if (allowBlankValues) {
                    yield term.getValue() != null;
                }
                yield NullSafe.isNonBlankString(term.getValue());
            }
            case IN -> term.getValue() != null;
            case IN_DICTIONARY, IN_FOLDER, IS_USER_REF, OF_DOC_REF -> term.getDocRef() != null;
            default -> true;
        };
    }


    // --------------------------------------------------------------------------------


    public interface ExpressionItemVisitor {

        /**
         * @return False to stop walking the tree
         */
        boolean visit(final ExpressionItem expressionItem);
    }
}
