/*
 * Copyright 2024 Crown Copyright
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

package stroom.query.api.datasource;

import stroom.query.api.ExpressionTerm.Condition;

import java.util.Arrays;
import java.util.EnumSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.stream.Collectors;

public enum ConditionSet {
    DEFAULT_NUMERIC(
            Condition.EQUALS,
            Condition.NOT_EQUALS,
            Condition.BETWEEN,
            Condition.GREATER_THAN,
            Condition.GREATER_THAN_OR_EQUAL_TO,
            Condition.LESS_THAN,
            Condition.LESS_THAN_OR_EQUAL_TO),
    DEFAULT_ID(
            Condition.EQUALS,
            Condition.NOT_EQUALS,
            Condition.IN,
            Condition.IN_DICTIONARY,
            Condition.BETWEEN,
            Condition.GREATER_THAN,
            Condition.GREATER_THAN_OR_EQUAL_TO,
            Condition.LESS_THAN,
            Condition.LESS_THAN_OR_EQUAL_TO),
    DEFAULT_BOOLEAN(
            Condition.EQUALS,
            Condition.NOT_EQUALS),
    DEFAULT_DATE(
            Condition.EQUALS,
            Condition.NOT_EQUALS,
            Condition.BETWEEN,
            Condition.GREATER_THAN,
            Condition.GREATER_THAN_OR_EQUAL_TO,
            Condition.LESS_THAN,
            Condition.LESS_THAN_OR_EQUAL_TO),
    DEFAULT_KEYWORD(
            Condition.EQUALS,
            Condition.NOT_EQUALS,
            Condition.IN,
            Condition.IN_DICTIONARY),
    // A keyword of a Lucene index, which also finds words (has), as the index analyses it
    LUCENE_KEYWORD(
            Condition.EQUALS,
            Condition.NOT_EQUALS,
            Condition.IN,
            Condition.IN_DICTIONARY,
            Condition.HAS,
            Condition.HAS_CASE_SENSITIVE),
    // A vector field's terms find the rows similar to the text, and != removes them, which needs a similarity
    // threshold on the field. StroomQL writes them as similar(field, 'text') and not similar(field, 'text'),
    // and similar(field, '*') finds the rows that have a vector.
    DEFAULT_DENSE_VECTOR(
            Condition.EQUALS,
            Condition.NOT_EQUALS,
            Condition.IN_DICTIONARY),
    DOC_REF_UUID(
            Condition.IS_DOC_REF,
            Condition.IN_FOLDER),
    DOC_REF_NAME(
            Condition.EQUALS,
            Condition.NOT_EQUALS,
            Condition.IN,
            Condition.IN_DICTIONARY),
    DOC_REF_ALL(
            Condition.IS_DOC_REF,
            Condition.IS_NOT_DOC_REF,
            Condition.IN_FOLDER,
            Condition.EQUALS,
            Condition.NOT_EQUALS,
            Condition.IN,
            Condition.IN_DICTIONARY),
    // Declared by fields that SQL searches too, which can't find words, so it has no has
    DEFAULT_TEXT(
            Condition.EQUALS,
            Condition.NOT_EQUALS,
            Condition.IN,
            Condition.IN_DICTIONARY),
    // Text of a Lucene index, which also finds words (has), as the index analyses it
    LUCENE_TEXT(
            Condition.EQUALS,
            Condition.NOT_EQUALS,
            Condition.IN,
            Condition.IN_DICTIONARY,
            Condition.HAS,
            Condition.HAS_CASE_SENSITIVE),
    CASE_SENSITIVE_TEXT(
            Condition.EQUALS,
            Condition.NOT_EQUALS,
            Condition.EQUALS_CASE_SENSITIVE,
            Condition.NOT_EQUALS_CASE_SENSITIVE,
            Condition.IN,
            Condition.IN_DICTIONARY),

    // Receipt Policy Rules
    /**
     * Conditions that support obfuscation/hashing of the values in receipt policy
     * rule expression terms.
     */
    OBFUSCATABLE_CONDITIONS(
            Condition.EQUALS_CASE_SENSITIVE,
            Condition.NOT_EQUALS_CASE_SENSITIVE,
            Condition.BETWEEN,
            Condition.IN,
            Condition.IN_DICTIONARY),

    // Must include all the values from OBFUSCATABLE_CONDITIONS
    RECEIPT_POLICY_CONDITIONS(
            Condition.EQUALS_CASE_SENSITIVE,
            Condition.NOT_EQUALS_CASE_SENSITIVE,
            Condition.IN,
            Condition.IN_DICTIONARY,
            Condition.EQUALS,
            Condition.NOT_EQUALS,
            Condition.BETWEEN,
            Condition.CONTAINS,
            Condition.CONTAINS_CASE_SENSITIVE,
            Condition.GREATER_THAN,
            Condition.GREATER_THAN_OR_EQUAL_TO,
            Condition.LESS_THAN,
            Condition.LESS_THAN_OR_EQUAL_TO,
            Condition.IS_NULL,
            Condition.IS_NOT_NULL,
            Condition.MATCHES_REGEX,
            Condition.MATCHES_REGEX_CASE_SENSITIVE,
            Condition.STARTS_WITH,
            Condition.STARTS_WITH_CASE_SENSITIVE,
            Condition.ENDS_WITH,
            Condition.ENDS_WITH_CASE_SENSITIVE),

    // Elastic Conditions.
    ELASTIC_NUMERIC(
            Condition.EQUALS,
            Condition.NOT_EQUALS,
            Condition.GREATER_THAN,
            Condition.GREATER_THAN_OR_EQUAL_TO,
            Condition.LESS_THAN,
            Condition.LESS_THAN_OR_EQUAL_TO,
            Condition.BETWEEN,
            Condition.IN,
            Condition.IN_DICTIONARY,
            Condition.IS_NULL,
            Condition.IS_NOT_NULL),
    ELASTIC_TEXT(
            Condition.EQUALS,
            Condition.NOT_EQUALS,
            Condition.IN,
            Condition.IN_DICTIONARY,
            Condition.MATCHES_REGEX,
            Condition.IS_NULL,
            Condition.IS_NOT_NULL,
            Condition.HAS,
            Condition.HAS_CASE_SENSITIVE),
    // A boolean field has only two values, so is only compared with one of them
    ELASTIC_BOOLEAN(
            Condition.EQUALS,
            Condition.NOT_EQUALS,
            Condition.IS_NULL,
            Condition.IS_NOT_NULL),
    // A virtual field's values are the names of its groups, so it is only matched against group names
    ELASTIC_VIRTUAL(
            Condition.EQUALS,
            Condition.NOT_EQUALS,
            Condition.IN,
            Condition.IN_DICTIONARY),

    // Solr Conditions.
    SOLR_ID(
            Condition.EQUALS,
            Condition.NOT_EQUALS,
            Condition.IN,
            Condition.IN_DICTIONARY,
            Condition.IS_NULL,
            Condition.IS_NOT_NULL),
    SOLR_TEXT(
            Condition.EQUALS,
            Condition.NOT_EQUALS,
            Condition.IN,
            Condition.IN_DICTIONARY,
            Condition.IS_NULL,
            Condition.IS_NOT_NULL,
            Condition.HAS,
            Condition.HAS_CASE_SENSITIVE),
    SOLR_DATE(
            Condition.EQUALS,
            Condition.NOT_EQUALS,
            Condition.GREATER_THAN,
            Condition.GREATER_THAN_OR_EQUAL_TO,
            Condition.LESS_THAN,
            Condition.LESS_THAN_OR_EQUAL_TO,
            Condition.BETWEEN,
            Condition.IN,
            Condition.IN_DICTIONARY,
            Condition.IS_NULL,
            Condition.IS_NOT_NULL),
    SOLR_BOOLEAN(
            Condition.EQUALS,
            Condition.NOT_EQUALS,
            Condition.IS_NULL,
            Condition.IS_NOT_NULL),
    SOLR_NUMERIC(
            Condition.EQUALS,
            Condition.NOT_EQUALS,
            Condition.GREATER_THAN,
            Condition.GREATER_THAN_OR_EQUAL_TO,
            Condition.LESS_THAN,
            Condition.LESS_THAN_OR_EQUAL_TO,
            Condition.BETWEEN,
            Condition.IN,
            Condition.IN_DICTIONARY,
            Condition.IS_NULL,
            Condition.IS_NOT_NULL),

    // Reference Data Conditions.
    REF_DATA_TEXT(
            Condition.EQUALS,
            Condition.NOT_EQUALS,
            Condition.IN,
            Condition.IN_DICTIONARY),
    REF_DATA_DOC_REF(
            Condition.IS_DOC_REF,
            Condition.EQUALS,
            Condition.NOT_EQUALS),

    // Statistic Conditions.
    STAT_DATE(
            Condition.BETWEEN),
    STAT_TEXT(
            Condition.EQUALS,
            Condition.NOT_EQUALS,
            Condition.IN),

    // Basic.
    BASIC_TEXT(
            Condition.CONTAINS,
            Condition.EQUALS,
            Condition.NOT_EQUALS,
            Condition.MATCHES_REGEX,
            Condition.IN),

    /**
     * Text fields backed by a jOOQ DAO, i.e. anything whose terms are turned into SQL by
     * {@code ExpressionMapper} / {@code TermHandler}.
     * <p>
     * This is {@link #ALL_UI_TEXT} minus the conditions the SQL evaluator cannot honour
     * faithfully:
     * <ul>
     *     <li>The case sensitive variants - {@code TermHandlerFactory} always builds handlers
     *     with {@code fieldIsCaseSensitive = false}, and the columns use a case insensitive
     *     collation, so declaring them would promise case sensitivity that is not delivered.</li>
     *     <li>{@code WORD_BOUNDARY} - {@code TermHandler} has no case for it and would throw.</li>
     *     <li>{@code CHARS_ANYWHERE} - SQL can reproduce the matching but not the ranking.</li>
     * </ul>
     * {@code BETWEEN}, {@code IS_NULL} and {@code IS_NOT_NULL} are omitted as meaningless on a
     * text column rather than because SQL cannot express them.
     * <p>
     * The four ordering conditions are included: {@code TermHandler:149-160} implements them, and
     * the quick filter can spell all four ({@code >}, {@code >=}, {@code <}, {@code <=}). Note the
     * comparison is lexicographic on a text column, so {@code >10} does not order numerically.
     */
    SQL_TEXT(
            Condition.CONTAINS,
            Condition.EQUALS,
            Condition.NOT_EQUALS,
            Condition.STARTS_WITH,
            Condition.ENDS_WITH,
            Condition.MATCHES_REGEX,
            Condition.GREATER_THAN,
            Condition.GREATER_THAN_OR_EQUAL_TO,
            Condition.LESS_THAN,
            Condition.LESS_THAN_OR_EQUAL_TO,
            Condition.IN,
            Condition.IN_DICTIONARY),

    /**
     * A SQL backed text field whose value is one of a small fixed set of literals (e.g. "OK" /
     * "Missing"). Only exact matching is meaningful, so substring and ordering conditions are
     * omitted rather than offered and left to surprise the user.
     */
    SQL_ENUM_TEXT(
            Condition.EQUALS,
            Condition.NOT_EQUALS),

    /**
     * Text fields evaluated in memory by {@code ExpressionMatcher} - the explorer's document
     * permission screens.
     * <p>
     * A third evaluator alongside {@code TermHandler} and {@code ExpressionPredicateFactory}, and
     * the most limited: its string branch handles only these five conditions and throws on
     * anything else. In particular it has no {@code STARTS_WITH}, {@code ENDS_WITH} or
     * {@code MATCHES_REGEX}, so those must not be declared here.
     * <p>
     * {@code CONTAINS} matters: without it a bare quick filter term falls back to {@code EQUALS}
     * and matches exactly, which is not what a quick filter means. Note {@code ExpressionMatcher}
     * currently routes {@code EQUALS} and {@code CONTAINS} to the same wildcard match, so the two
     * are indistinguishable there - a separate wart, tracked in the conformance plan.
     */
    MATCHER_TEXT(
            Condition.CONTAINS,
            Condition.EQUALS,
            Condition.NOT_EQUALS,
            Condition.IN,
            Condition.IN_DICTIONARY),

    // UI Defaults.
    /**
     * Text fields evaluated in memory by {@code ExpressionPredicateFactory}.
     * <p>
     * {@code WORD_BOUNDARY} is included because the evaluator implements it
     * ({@code ExpressionPredicateFactory:470}, via {@code StringWordBoundary}), the quick filter
     * can spell it with {@code ?}, and the quick filter help tooltip documents it. Omitting it
     * would mean this set under-declares the evaluator, and arming the
     * {@code CommonExpressionMapper} capability check would start rejecting {@code ?foo} on
     * surfaces where it works today.
     * <p>
     * {@code CHARS_ANYWHERE} is deliberately absent: the parser currently rewrites {@code ~foo}
     * to {@code MATCHES_REGEX} at parse time, so no term ever carries it. That changes when spec
     * §5.2 makes it a real condition, at which point it must be added here.
     * <p>
     * The four ordering conditions are included: {@code createTextTermPredicate} implements them
     * with {@code StringGreaterThan} and friends, and the quick filter can spell all four
     * ({@code >}, {@code >=}, {@code <}, {@code <=}). Note the comparison is lexicographic, so
     * {@code >10} does not order numerically - a numeric field should declare
     * {@link #ALL_UI_NUMERIC}.
     * <p>
     * Contrast {@link #SQL_TEXT}, which omits {@code WORD_BOUNDARY} because {@code TermHandler}
     * has no case for it and would throw, and omits the case-sensitive variants by the decision
     * in the syntax spec §8.2 - the columns use a case-insensitive collation, so declaring them
     * would promise case sensitivity that is not delivered.
     */
    ALL_UI_TEXT(
            Condition.CONTAINS,
            Condition.CONTAINS_CASE_SENSITIVE,
            Condition.EQUALS,
            Condition.EQUALS_CASE_SENSITIVE,
            Condition.NOT_EQUALS,
            Condition.NOT_EQUALS_CASE_SENSITIVE,
            Condition.STARTS_WITH,
            Condition.STARTS_WITH_CASE_SENSITIVE,
            Condition.ENDS_WITH,
            Condition.ENDS_WITH_CASE_SENSITIVE,
            Condition.MATCHES_REGEX,
            Condition.MATCHES_REGEX_CASE_SENSITIVE,
            Condition.WORD_BOUNDARY,
            Condition.GREATER_THAN,
            Condition.GREATER_THAN_OR_EQUAL_TO,
            Condition.LESS_THAN,
            Condition.LESS_THAN_OR_EQUAL_TO,
            Condition.IN,
            Condition.IN_DICTIONARY,
            Condition.HAS,
            Condition.HAS_CASE_SENSITIVE),
    UI_TEXT(
            Condition.EQUALS,
            Condition.NOT_EQUALS,
            Condition.IN,
            Condition.IN_DICTIONARY,
            Condition.HAS,
            Condition.HAS_CASE_SENSITIVE),
    UI_DOC_REF(
            Condition.EQUALS,
            Condition.NOT_EQUALS,
            Condition.IN,
            Condition.IN_DICTIONARY,
            Condition.IS_DOC_REF),
    ALL_UI_NUMERIC(
            Condition.CONTAINS,
            Condition.CONTAINS_CASE_SENSITIVE,
            Condition.EQUALS,
            Condition.EQUALS_CASE_SENSITIVE,
            Condition.NOT_EQUALS,
            Condition.NOT_EQUALS_CASE_SENSITIVE,
            Condition.STARTS_WITH,
            Condition.STARTS_WITH_CASE_SENSITIVE,
            Condition.ENDS_WITH,
            Condition.ENDS_WITH_CASE_SENSITIVE,
            Condition.MATCHES_REGEX,
            Condition.MATCHES_REGEX_CASE_SENSITIVE,
            Condition.GREATER_THAN,
            Condition.GREATER_THAN_OR_EQUAL_TO,
            Condition.LESS_THAN,
            Condition.LESS_THAN_OR_EQUAL_TO,
            Condition.BETWEEN,
            Condition.IN,
            Condition.IN_DICTIONARY),
    UI_NUMERIC(
            Condition.EQUALS,
            Condition.NOT_EQUALS,
            Condition.GREATER_THAN,
            Condition.GREATER_THAN_OR_EQUAL_TO,
            Condition.LESS_THAN,
            Condition.LESS_THAN_OR_EQUAL_TO,
            Condition.BETWEEN,
            Condition.IN,
            Condition.IN_DICTIONARY),
    ALL_UI_DATE(
            Condition.CONTAINS,
            Condition.CONTAINS_CASE_SENSITIVE,
            Condition.EQUALS,
            Condition.EQUALS_CASE_SENSITIVE,
            Condition.NOT_EQUALS,
            Condition.NOT_EQUALS_CASE_SENSITIVE,
            Condition.STARTS_WITH,
            Condition.STARTS_WITH_CASE_SENSITIVE,
            Condition.ENDS_WITH,
            Condition.ENDS_WITH_CASE_SENSITIVE,
            Condition.MATCHES_REGEX,
            Condition.MATCHES_REGEX_CASE_SENSITIVE,
            Condition.GREATER_THAN,
            Condition.GREATER_THAN_OR_EQUAL_TO,
            Condition.LESS_THAN,
            Condition.LESS_THAN_OR_EQUAL_TO,
            Condition.BETWEEN,
            Condition.IN,
            Condition.IN_DICTIONARY),
    UI_DATE(
            Condition.EQUALS,
            Condition.NOT_EQUALS,
            Condition.GREATER_THAN,
            Condition.GREATER_THAN_OR_EQUAL_TO,
            Condition.LESS_THAN,
            Condition.LESS_THAN_OR_EQUAL_TO,
            Condition.BETWEEN,
            Condition.IN,
            Condition.IN_DICTIONARY),
    // JSON, which no index can search, so that a value is picked out of it in a filter instead.
    JSON(),
    DOC_DOC_IS(Condition.IS_DOC_REF),
    DOC_DOC_OF(Condition.OF_DOC_REF),
    DOC_USER_IS(
            Condition.USER_HAS_PERM,
            Condition.USER_HAS_OWNER,
            Condition.USER_HAS_DELETE,
            Condition.USER_HAS_EDIT,
            Condition.USER_HAS_VIEW,
            Condition.USER_HAS_USE),
    RUN_AS_USER(
            Condition.IS_USER_REF,
            Condition.IS_NOT_USER_REF);

    private final List<Condition> conditionList;
    private final Set<Condition> conditionSet;

    public static ConditionSet getDefault(final FieldType fieldType) {
        switch (fieldType) {
            case ID: {
                return ConditionSet.DEFAULT_ID;
            }
            case BOOLEAN: {
                return ConditionSet.DEFAULT_BOOLEAN;
            }
            case INTEGER: {
                return ConditionSet.DEFAULT_NUMERIC;
            }
            case LONG: {
                return ConditionSet.DEFAULT_NUMERIC;
            }
            case FLOAT: {
                return ConditionSet.DEFAULT_NUMERIC;
            }
            case DOUBLE: {
                return ConditionSet.DEFAULT_NUMERIC;
            }
            case DATE: {
                return ConditionSet.DEFAULT_DATE;
            }
            case TEXT: {
                return ConditionSet.DEFAULT_TEXT;
            }
            case KEYWORD: {
                return ConditionSet.DEFAULT_KEYWORD;
            }
            case IPV4_ADDRESS: {
                return ConditionSet.DEFAULT_NUMERIC;
            }
            case DURATION: {
                return ConditionSet.DEFAULT_NUMERIC;
            }
            case DECIMAL: {
                return ConditionSet.DEFAULT_NUMERIC;
            }
            case DAY: {
                return ConditionSet.DEFAULT_DATE;
            }
            case ANY: {
                return ConditionSet.DEFAULT_TEXT;
            }
            case JSON: {
                return ConditionSet.JSON;
            }
            case DENSE_VECTOR: {
                return ConditionSet.DEFAULT_DENSE_VECTOR;
            }
            case DOC_REF: {
                return ConditionSet.DOC_REF_ALL;
            }
        }
        throw new RuntimeException("Unknown field type");
    }

    public static ConditionSet getSolr(final FieldType fieldType) {
        switch (fieldType) {
            case ID: {
                return ConditionSet.SOLR_ID;
            }
            case BOOLEAN: {
                return ConditionSet.SOLR_BOOLEAN;
            }
            case INTEGER: {
                return ConditionSet.SOLR_NUMERIC;
            }
            case LONG: {
                return ConditionSet.SOLR_NUMERIC;
            }
            case FLOAT: {
                return ConditionSet.SOLR_NUMERIC;
            }
            case DOUBLE: {
                return ConditionSet.SOLR_NUMERIC;
            }
            case DATE: {
                return ConditionSet.SOLR_DATE;
            }
            case TEXT: {
                return ConditionSet.SOLR_TEXT;
            }
            case KEYWORD: {
                return ConditionSet.DEFAULT_KEYWORD;
            }
            case IPV4_ADDRESS: {
                return ConditionSet.SOLR_NUMERIC;
            }
            case DURATION: {
                return ConditionSet.SOLR_NUMERIC;
            }
            case DECIMAL: {
                return ConditionSet.SOLR_NUMERIC;
            }
            case DAY: {
                return ConditionSet.SOLR_DATE;
            }
            case ANY: {
                return ConditionSet.SOLR_TEXT;
            }
            case JSON: {
                return ConditionSet.JSON;
            }
            case DOC_REF: {
                return ConditionSet.DOC_REF_ALL;
            }
        }
        throw new RuntimeException("Unknown field type");
    }

    public static ConditionSet getElastic(final FieldType elasticIndexFieldType) {
        if (FieldType.DATE.equals(elasticIndexFieldType) ||
            FieldType.DAY.equals(elasticIndexFieldType) ||
            FieldType.DURATION.equals(elasticIndexFieldType) ||
            FieldType.DECIMAL.equals(elasticIndexFieldType) ||
            FieldType.IPV4_ADDRESS.equals(elasticIndexFieldType) ||
            FieldType.ID.equals(elasticIndexFieldType) ||
            FieldType.LONG.equals(elasticIndexFieldType) ||
            FieldType.INTEGER.equals(elasticIndexFieldType) ||
            FieldType.FLOAT.equals(elasticIndexFieldType) ||
            FieldType.DOUBLE.equals(elasticIndexFieldType)) {
            return ConditionSet.ELASTIC_NUMERIC;
        } else if (FieldType.DENSE_VECTOR.equals(elasticIndexFieldType)) {
            return ConditionSet.DEFAULT_DENSE_VECTOR;
        } else if (FieldType.JSON.equals(elasticIndexFieldType)) {
            return ConditionSet.JSON;
        } else if (FieldType.BOOLEAN.equals(elasticIndexFieldType)) {
            return ConditionSet.ELASTIC_BOOLEAN;
        } else {
            return ConditionSet.ELASTIC_TEXT;
        }
    }

    /// Gives the conditions of a field of a Lucene index: those of [#getDefault(FieldType)], and has for text and
    /// keywords, which the index searches by its analyser.
    ///
    /// @param fieldType The type of the field.
    /// @return The conditions.
    public static ConditionSet getLucene(final FieldType fieldType) {
        if (FieldType.TEXT.equals(fieldType)) {
            return LUCENE_TEXT;
        } else if (FieldType.KEYWORD.equals(fieldType)) {
            return LUCENE_KEYWORD;
        }
        return getDefault(fieldType);
    }

    public static ConditionSet getUiDefaultConditions(final FieldType fieldType) {
        if (fieldType != null) {
            if (FieldType.DOC_REF.equals(fieldType)) {
                return UI_DOC_REF;
            } else if (fieldType.isNumeric()
                       || FieldType.DURATION.equals(fieldType)
                       || FieldType.DECIMAL.equals(fieldType)) {
                return UI_NUMERIC;

            } else if (FieldType.DATE.equals(fieldType) || FieldType.DAY.equals(fieldType)) {
                return UI_DATE;
            }
        }
        return UI_TEXT;
    }

    ConditionSet(final Condition... arr) {
        conditionList = Arrays.asList(arr);
        conditionSet = conditionList.isEmpty()
                ? EnumSet.noneOf(Condition.class)
                : EnumSet.copyOf(conditionList);
    }

    public boolean supportsCondition(final Condition condition) {
        Objects.requireNonNull(condition);
        return conditionSet.contains(condition);
    }

    public List<Condition> getConditionList() {
        return conditionList;
    }

    public String toString() {
        return conditionList.stream()
                .map(Condition::getDisplayValue)
                .map(str -> "'" + str + "'")
                .collect(Collectors.joining(", "));
    }
}
