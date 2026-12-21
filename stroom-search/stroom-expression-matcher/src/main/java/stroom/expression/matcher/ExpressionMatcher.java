/*
 * Copyright 2017 Crown Copyright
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

package stroom.expression.matcher;

import stroom.collection.api.CollectionService;
import stroom.dictionary.api.WordListProvider;
import stroom.docref.DocRef;
import stroom.query.api.DateTimeSettings;
import stroom.query.api.ExpressionCondition;
import stroom.query.api.ExpressionItem;
import stroom.query.api.ExpressionOperator;
import stroom.query.api.ExpressionOperator.Op;
import stroom.query.api.ExpressionTerm;
import stroom.query.api.ExpressionTerm.Condition;
import stroom.query.api.datasource.FieldType;
import stroom.query.api.datasource.QueryField;
import stroom.query.common.v2.ConditionErrors;
import stroom.query.common.v2.ConditionEvaluator;
import stroom.query.common.v2.DateExpressionParser;
import stroom.query.common.v2.TypedFieldKeys;
import stroom.query.common.v2.TypedFieldKeys.TermKeys;
import stroom.query.common.v2.TypedTerms;
import stroom.query.language.functions.Val;
import stroom.query.language.functions.ValBoolean;
import stroom.query.language.functions.ValDateTime;
import stroom.query.language.functions.ValDecimal;
import stroom.query.language.functions.ValDouble;
import stroom.query.language.functions.ValDuration;
import stroom.query.language.functions.ValErr;
import stroom.query.language.functions.ValFloat;
import stroom.query.language.functions.ValInteger;
import stroom.query.language.functions.ValLong;
import stroom.query.language.functions.ValNull;
import stroom.query.language.functions.ValString;
import stroom.query.language.types.FieldValueReader;
import stroom.query.language.types.TextReader;
import stroom.util.shared.NullSafe;

import java.math.BigDecimal;
import java.time.Duration;
import java.util.Arrays;
import java.util.Collection;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.regex.Pattern;

public class ExpressionMatcher {

    private static final String DELIMITER = ",";
    private static final Val TRUE = ValBoolean.create(true);
    private static final Val FALSE = ValBoolean.create(false);
    // How long the datetime of a date term, or a condition item, is kept, so that `now()` in it is never more than
    // this old, if the matcher follows the clock.
    private static final long TERM_DATE_LIFE_MS = 1000;
    // The most date terms kept, so that the datetimes of terms that are no longer matched are let go.
    private static final int MAX_TERM_DATES = 1000;
    // The most typed terms whose conditions are kept, past which they are written again.
    private static final int MAX_TYPED_TERMS = 1000;

    private final Map<String, QueryField> fieldMap;
    private final WordListProvider wordListProvider;
    private final CollectionService collectionService;
    // TODO Ideally we should be holding a map of Set<S
    private final Map<DocRef, String[]> wordMap = new ConcurrentHashMap<>();
    private final Map<String, Pattern> patternMap = new ConcurrentHashMap<>();
    // With no reference time if the matcher follows the clock, as one that lives long must, so that now() moves.
    private final DateTimeSettings dateTimeSettings;
    // The datetimes of date terms, such as `now() - 30d`, so that one is not worked out again for every row.
    private final Map<String, TermDate> termDates = new ConcurrentHashMap<>();
    // The condition of each typed term, written once.
    private final Map<ExpressionTerm, ExpressionCondition> typedConditions = new ConcurrentHashMap<>();
    // Each condition item, read once, by its text, and again each second if the matcher follows the clock.
    private final Map<String, Evaluator> conditionEvaluators = new ConcurrentHashMap<>();

    public ExpressionMatcher(final Map<String, QueryField> fieldMap) {
        this.fieldMap = fieldMap;
        this.wordListProvider = null;
        this.collectionService = null;
        this.dateTimeSettings = DateTimeSettings.builder().build().withoutReferenceTime();
    }

    public ExpressionMatcher(final Map<String, QueryField> fieldMap,
                             final WordListProvider wordListProvider,
                             final CollectionService collectionService,
                             final DateTimeSettings dateTimeSettings) {
        this.fieldMap = fieldMap;
        this.wordListProvider = wordListProvider;
        this.collectionService = collectionService;
        this.dateTimeSettings = Objects.requireNonNullElseGet(dateTimeSettings,
                () -> DateTimeSettings.builder().build().withoutReferenceTime());
    }

    /// Tells whether the attributes of an item, as of a stream, match an expression. They match only if the
    /// expression is true for them, so not if it is false, null or an error. An error has nowhere to be reported,
    /// so the first of each expression is logged as a warning, and then a count once every ten minutes.
    ///
    /// @param attributeMap The attributes, by the names of their fields.
    /// @param item         The expression, or null for none, which every item matches.
    /// @return True if they match.
    public boolean match(final Map<String, Object> attributeMap, final ExpressionItem item) {
        // If the initial item is null or not enabled then don't match.
        if (item == null || !item.enabled()) {
            return true;
        }
        final Val value = matchItem(attributeMap, item);
        if (value instanceof final ValErr error) {
            ConditionErrors.logged(item.toString()).add(error.getMessage());
            return false;
        }
        return isTrue(value);
    }

    // Works out an item as true, false, null or an error. Only a typed term or a condition item can be null or an
    // error; any other term is true or false.
    private Val matchItem(final Map<String, Object> attributeMap, final ExpressionItem item) {
        if (!item.enabled()) {
            // If the child item is not enabled then return and keep trying to match with other parts of the expression.
            return TRUE;
        }

        if (item instanceof ExpressionOperator) {
            return matchOperator(attributeMap, (ExpressionOperator) item);
        } else if (item instanceof final ExpressionTerm term) {
            // A term with a literal is worked out as the condition StroomQL wrote it from, by the rules of
            // expressions, and one without keeps its own meaning.
            if (TypedTerms.isTyped(term)) {
                return matchCondition(attributeMap, typedCondition(term));
            }
            return ValBoolean.create(matchTerm(attributeMap, term));
        } else if (item instanceof final ExpressionCondition condition) {
            return matchCondition(attributeMap, condition);
        } else {
            throw new MatchException("Unexpected item type");
        }
    }

    // Every part of and and or is worked out, so that an error is reported even where another part decides the
    // result. An error comes first, then what decides the result, then null.
    private Val matchOperator(final Map<String, Object> attributeMap,
                              final ExpressionOperator operator) {
        if (!operator.hasEnabledChildren()) {
            return TRUE;
        }
        final List<ExpressionItem> enabledChildren = operator.getEnabledChildren();
        if (Op.NOT.equals(operator.op())) {
            // Not of several children is none of them, as an index reads it.
            final Val value = enabledChildren.size() == 1
                    ? truth(matchItem(attributeMap, enabledChildren.getFirst()))
                    : matchOperator(attributeMap, operator.copy().op(Op.OR).build());
            if (!(value instanceof ValBoolean)) {
                return value;
            }
            return isTrue(value)
                    ? FALSE
                    : TRUE;
        }
        // And is decided by a false part, and or by a true one. Once it is decided, only a later part that can be an
        // error is worked out, so that the error is reported, and the rest aren't, as before.
        final boolean decider = Op.OR.equals(operator.op());
        Val error = null;
        boolean decided = false;
        boolean anyNull = false;
        for (final ExpressionItem child : enabledChildren) {
            if (decided && !canBeNullOrError(child)) {
                continue;
            }
            final Val value = decided
                    ? matchForItsError(attributeMap, child)
                    : truth(matchItem(attributeMap, child));
            if (value.type().isError()) {
                if (error == null) {
                    error = value;
                }
            } else if (value.type().isNull()) {
                anyNull = true;
            } else if (isTrue(value) == decider) {
                decided = true;
            }
        }
        if (error != null) {
            return error;
        } else if (decided) {
            return ValBoolean.create(decider);
        }
        return anyNull
                ? ValNull.INSTANCE
                : ValBoolean.create(!decider);
    }

    // Works out a part after an and or an or is decided, only for its error, so a part that can't be worked out at
    // all, as of a field the matcher doesn't know, is that error rather than thrown, where it wasn't worked out.
    private Val matchForItsError(final Map<String, Object> attributeMap, final ExpressionItem item) {
        try {
            return truth(matchItem(attributeMap, item));
        } catch (final MatchException e) {
            return ValErr.create(e.getMessage());
        }
    }

    // The condition that a typed term is worked out as, which is written once for each term.
    private ExpressionCondition typedCondition(final ExpressionTerm term) {
        if (typedConditions.size() >= MAX_TYPED_TERMS) {
            typedConditions.clear();
        }
        try {
            return typedConditions.computeIfAbsent(term, k -> TypedTerms.condition(k).orElseThrow());
        } catch (final IllegalArgumentException e) {
            throw new MatchException(e.getMessage());
        }
    }

    // Whether an item can be null or an error, as only a typed term or a condition item, or logic over one, can.
    private static boolean canBeNullOrError(final ExpressionItem item) {
        if (item instanceof final ExpressionTerm term) {
            return TypedTerms.isTyped(term);
        } else if (item instanceof final ExpressionOperator operator) {
            return operator.getEnabledChildren()
                    .stream()
                    .anyMatch(ExpressionMatcher::canBeNullOrError);
        }
        return item instanceof ExpressionCondition;
    }

    // A value of a condition as true, false, null or an error: anything else is an error, as a condition is a
    // boolean.
    private static Val truth(final Val value) {
        if (value instanceof ValBoolean || value.type().isNull() || value.type().isError()) {
            return value;
        }
        return ValErr.create("A condition must be true or false, not " + value.type());
    }

    private static boolean isTrue(final Val value) {
        return value instanceof ValBoolean && Boolean.TRUE.equals(value.toBoolean());
    }

    // Works out a condition from the values of the fields that it uses.
    private Val matchCondition(final Map<String, Object> attributeMap, final ExpressionCondition condition) {
        // The evaluators are kept by their text, which a map of them can't have as null.
        if (condition.getExpression() == null) {
            throw new MatchException("A condition has nothing written in it");
        }
        final long now = System.currentTimeMillis();
        final ConditionEvaluator evaluator = conditionEvaluators.compute(condition.getExpression(), (k, existing) -> {
            if (existing != null
                && (dateTimeSettings.getReferenceTime() != null || now - existing.madeMs() < TERM_DATE_LIFE_MS)) {
                return existing;
            }
            try {
                return new Evaluator(now, ConditionEvaluator.create(condition, currentDateTimeSettings(now)));
            } catch (final IllegalArgumentException e) {
                throw new MatchException(e.getMessage());
            }
        }).evaluator();
        final List<String> fields = evaluator.getFields();
        final Val[] values = new Val[fields.size()];
        for (int i = 0; i < values.length; i++) {
            final String fieldName = fields.get(i);
            final QueryField field = fieldMap.get(fieldName);
            if (field == null) {
                throw new MatchException("Field not found in index: " + fieldName);
            }
            values[i] = toVal(field, attributeMap.get(fieldName));
        }
        return evaluator.evaluate(values);
    }

    // The value of an attribute as the expressions of StroomQL have it, by the type of its field.
    private Val toVal(final QueryField field, final Object value) {
        final FieldType type = field.getFldType();
        return switch (value) {
            case null -> ValNull.INSTANCE;
            case final Boolean bool -> ValBoolean.create(bool);
            case final Long number when FieldType.DATE.equals(type) -> ValDateTime.create(number);
            // A store of data holds a duration as its milliseconds.
            case final Long number when FieldType.DURATION.equals(type) -> ValDuration.create(number);
            case final BigDecimal number -> ValDecimal.create(number);
            case final Long number -> ValLong.create(number);
            case final Integer number -> ValInteger.create(number);
            case final Double number -> ValDouble.create(number);
            case final Float number -> ValFloat.create(number);
            // Data is read strictly, in UTC if it has no offset, and not as a date term that a query's author
            // writes, so text such as now() in data is not a date.
            case final String text when FieldType.DATE.equals(type) -> NullSafe.getOrElse(
                    TextReader.readDateTime(text.trim()), ValDateTime::create, ValNull.INSTANCE);
            // Text that can't be read as the type of its field is null, as the other sources that work out
            // conditions read it.
            case final String text when FieldType.ID.equals(type)
                                        || FieldType.INTEGER.equals(type)
                                        || FieldType.LONG.equals(type) -> {
                final Long number = TextReader.readLong(text);
                yield number != null
                        ? ValLong.create(number)
                        : NullSafe.getOrElse(TextReader.readDouble(text), ValDouble::create, ValNull.INSTANCE);
            }
            // The types that fields were given in stage 4 are read by the one reader of each.
            case final String text when FieldValueReader.reads(type) -> Objects.requireNonNullElse(
                    FieldValueReader.read(type, text), ValNull.INSTANCE);
            case final String text when type != null && type.isNumeric() -> NullSafe.getOrElse(
                    TextReader.readDouble(text), ValDouble::create, ValNull.INSTANCE);
            case final String text when FieldType.BOOLEAN.equals(type) -> NullSafe.getOrElse(
                    TextReader.readBoolean(text), ValBoolean::create, ValNull.INSTANCE);
            default -> ValString.create(value.toString());
        };
    }

    private boolean matchTerm(final Map<String, Object> attributeMap, final ExpressionTerm term) {
        String termField = term.getField();
        final Condition condition = term.getCondition();
        String termValue = term.getValue();
        final DocRef docRef = term.getDocRef();

        // Clean strings to remove unwanted whitespace that the user may have
        // added accidentally.
        if (termField != null) {
            termField = termField.trim();
        }
        if (termValue != null) {
            termValue = termValue.trim();
        }

        // Try and find the referenced field.
        if (termField == null || termField.isEmpty()) {
            throw new MatchException("Field not set");
        }
        final QueryField field = fieldMap.get(termField);
        if (field == null) {
            throw new MatchException("Field not found in index: " + termField);
        }
        final String fieldName = field.getFldName();

        // Ensure an appropriate termValue has been provided for the condition type.
        if (Condition.IN_DICTIONARY.equals(condition) ||
            Condition.IN_FOLDER.equals(condition) ||
            Condition.IS_DOC_REF.equals(condition) ||
            Condition.OF_DOC_REF.equals(condition)) {
            if (docRef == null || docRef.getUuid() == null) {
                throw new MatchException("DocRef not set for field: " + termField);
            }
        } else if (!Condition.IS_NULL.equals(condition) && !Condition.IS_NOT_NULL.equals(condition)) {
            if (termValue == null || termValue.isEmpty()) {
                throw new MatchException("Value not set");
            }
        }

        final Object attribute = attributeMap.get(term.getField());

        if (Condition.IS_NULL.equals(condition)) {
            // Perform null/not null equality if required.
            return attribute == null;
        } else if (Condition.IS_NOT_NULL.equals(condition)) {
            return attribute != null;
        }

        if (attribute == null) {
            throw new MatchException("Attribute '" + term.getField() + "' not found");
        }

        // An IP address is matched by its bytes, as every other source finds it, IPv4 or IPv6.
        if (FieldType.IPV4_ADDRESS.equals(field.getFldType()) && TypedFieldKeys.findsByKeys(condition)) {
            return isIpMatch(field, condition, termValue, docRef, attribute);
        }

        // Create a query based on the field type and condition. A field of durations is matched by its milliseconds,
        // as a number of them or a duration in a term is read.
        if (field.isNumeric() || FieldType.DURATION.equals(field.getFldType())) {
            switch (condition) {
                case EQUALS, CONTAINS: {
                    final long num1 = getNumber(fieldName, attribute);
                    final long num2 = getNumber(fieldName, termValue);
                    return num1 == num2;
                }
                case NOT_EQUALS: {
                    final long num1 = getNumber(fieldName, attribute);
                    final long num2 = getNumber(fieldName, termValue);
                    return num1 != num2;
                }
                case GREATER_THAN: {
                    final long num1 = getNumber(fieldName, attribute);
                    final long num2 = getNumber(fieldName, termValue);
                    return num1 > num2;
                }
                case GREATER_THAN_OR_EQUAL_TO: {
                    final long num1 = getNumber(fieldName, attribute);
                    final long num2 = getNumber(fieldName, termValue);
                    return num1 >= num2;
                }
                case LESS_THAN: {
                    final long num1 = getNumber(fieldName, attribute);
                    final long num2 = getNumber(fieldName, termValue);
                    return num1 < num2;
                }
                case LESS_THAN_OR_EQUAL_TO: {
                    final long num1 = getNumber(fieldName, attribute);
                    final long num2 = getNumber(fieldName, termValue);
                    return num1 <= num2;
                }
                case BETWEEN: {
                    final long[] between = getNumbers(fieldName, termValue);
                    if (between.length != 2) {
                        throw new MatchException("2 numbers needed for between query");
                    }
                    if (between[0] >= between[1]) {
                        throw new MatchException("From number must lower than to number");
                    }
                    final long num = getNumber(fieldName, attribute);
                    return num >= between[0] && num <= between[1];
                }
                case IN:
                    return isNumericIn(fieldName, termValue, attribute);
                case IN_DICTIONARY:
                    return isInDictionary(fieldName, docRef, field, attribute);
                case IN_FOLDER:
                    return isInFolder(fieldName, docRef, field, attribute);
                default:
                    throw new MatchException("Unexpected condition '" + condition.getDisplayValue() + "' for "
                                             + field.getFldType() + " field type");
            }
        } else if (FieldType.DATE.equals(field.getFldType())) {
            switch (condition) {
                case EQUALS, CONTAINS: {
                    final long date1 = getDate(fieldName, attribute);
                    final long date2 = getTermDate(fieldName, termValue);
                    return date1 == date2;
                }
                case NOT_EQUALS: {
                    final long date1 = getDate(fieldName, attribute);
                    final long date2 = getTermDate(fieldName, termValue);
                    return date1 != date2;
                }
                case GREATER_THAN: {
                    final long date1 = getDate(fieldName, attribute);
                    final long date2 = getTermDate(fieldName, termValue);
                    return date1 > date2;
                }
                case GREATER_THAN_OR_EQUAL_TO: {
                    final long date1 = getDate(fieldName, attribute);
                    final long date2 = getTermDate(fieldName, termValue);
                    return date1 >= date2;
                }
                case LESS_THAN: {
                    final long date1 = getDate(fieldName, attribute);
                    final long date2 = getTermDate(fieldName, termValue);
                    return date1 < date2;
                }
                case LESS_THAN_OR_EQUAL_TO: {
                    final long date1 = getDate(fieldName, attribute);
                    final long date2 = getTermDate(fieldName, termValue);
                    return date1 <= date2;
                }
                case BETWEEN: {
                    final long[] between = getDates(fieldName, termValue);
                    if (between.length != 2) {
                        throw new MatchException("2 dates needed for between query");
                    }
                    if (between[0] >= between[1]) {
                        throw new MatchException("From date must occur before to date");
                    }
                    final long num = getDate(fieldName, attribute);
                    return num >= between[0] && num <= between[1];
                }
                case IN:
                    return isDateIn(fieldName, termValue, attribute);
                case IN_DICTIONARY:
                    return isInDictionary(fieldName, docRef, field, attribute);
                case IN_FOLDER:
                    return isInFolder(fieldName, docRef, field, attribute);
                default:
                    throw new MatchException("Unexpected condition '" + condition.getDisplayValue() + "' for "
                                             + field.getFldType() + " field type");
            }
        } else {
            switch (condition) {
                case EQUALS:
                    return isStringMatch(termValue, attribute);
                case CONTAINS:
                    return isStringContains(termValue, attribute);
                case NOT_EQUALS:
                    return !isStringMatch(termValue, attribute);
                case IN:
                    return isIn(fieldName, termValue, attribute);
                case IN_DICTIONARY:
                    return isInDictionary(fieldName, docRef, field, attribute);
                case IN_FOLDER:
                    return isInFolder(fieldName, docRef, field, attribute);
                case IS_DOC_REF:
                    return isDocRef(fieldName, docRef, field, attribute);
                default: {
                    if (attribute instanceof final TermMatcher termMatcher) {
                        return termMatcher.match(field, condition, termValue, docRef);
                    }
                    throw new MatchException("Unexpected condition '" + condition.getDisplayValue() + "' for "
                                             + field.getFldType() + " field type");
                }
            }
        }
    }

    private boolean isNumericIn(final String fieldName, final Object termValue, final Object attribute) {
        final long num = getNumber(fieldName, attribute);
        final long[] in = getNumbers(fieldName, termValue);
        if (in != null) {
            for (final long n : in) {
                if (n == num) {
                    return true;
                }
            }
        }

        return false;
    }

    private boolean isDateIn(final String fieldName, final Object termValue, final Object attribute) {
        final long num = getDate(fieldName, attribute);
        final long[] in = getDates(fieldName, termValue);
        if (in != null) {
            for (final long n : in) {
                if (n == num) {
                    return true;
                }
            }
        }

        return false;
    }

    private boolean isIn(final String fieldName, final Object termValue, final Object attribute) {
        // TODO: 07/03/2023 Should we be splitting lines when this is used for IN_DICTIONARY?
        //  I think it shouldn't.
        final String[] termValues = termValue.toString().split(" ");
        for (final String tv : termValues) {
            if (isStringMatch(tv, attribute)) {
                return true;
            }
        }
        return false;
    }

    /**
     * A genuine substring match, unlike {@link #isStringMatch} which anchors.
     * <p>
     * These shared a branch until 2026-08-21, which made {@code CONTAINS} mean the same as
     * {@code EQUALS} here. That was invisible while no field reaching this matcher declared
     * {@code CONTAINS} - the expression editor could not offer it - but it silently narrowed the
     * explorer's document permission quick filters to exact matching when they moved from a
     * client-side parser that wrapped values in wildcards to the shared server-side grammar.
     * <p>
     * Matches what {@code TermHandler} does for {@code CONTAINS} in SQL: a plain substring, no
     * wildcard interpretation.
     */
    private boolean isStringContains(final String termValue, final Object attribute) {
        if (attribute instanceof final DocRef docRef) {
            return containsIgnoreCase(docRef.getUuid(), termValue)
                   || containsIgnoreCase(docRef.getName(), termValue);
        } else if (attribute instanceof final Collection<?> collection) {
            for (final Object o : collection) {
                if (isStringContains(termValue, o)) {
                    return true;
                }
            }
            return false;
        }
        return containsIgnoreCase(attribute.toString(), termValue);
    }

    private static boolean containsIgnoreCase(final String haystack, final String needle) {
        return haystack != null
               && needle != null
               && haystack.toLowerCase(Locale.ROOT).contains(needle.toLowerCase(Locale.ROOT));
    }

    private boolean isStringMatch(final String termValue, final Object attribute) {
        final Pattern pattern = patternMap.computeIfAbsent(termValue, t ->
                Pattern.compile(t.replaceAll("\\*", ".*"), Pattern.CASE_INSENSITIVE));

        if (attribute instanceof final DocRef docRef) {
            if (pattern.matcher(docRef.getUuid()).matches()) {
                return true;
            }
            return pattern.matcher(docRef.getName()).matches();
        } else if (attribute instanceof final Collection<?> collection) {
            for (final Object o : collection) {
                if (isStringMatch(termValue, o)) {
                    return true;
                }
            }
        }
        return pattern.matcher(attribute.toString()).matches();
    }

    private boolean isInDictionary(final String fieldName, final DocRef docRef,
                                   final QueryField field, final Object attribute) {
        final String[] lines = loadWords(docRef);
        if (lines != null) {
            for (final String line : lines) {
                if (field.isNumeric() || FieldType.DURATION.equals(field.getFldType())) {
                    if (isNumericIn(fieldName, line, attribute)) {
                        return true;
                    }
                } else if (FieldType.DATE.equals(field.getFldType())) {
                    if (isDateIn(fieldName, line, attribute)) {
                        return true;
                    }
                } else {
                    if (isIn(fieldName, line, attribute)) {
                        return true;
                    }
                }
            }
        }

        return false;
    }

    private boolean isInFolder(final String fieldName,
                               final DocRef folderDocRef,
                               final QueryField field,
                               final Object attribute) {
        if (FieldType.DOC_REF.equals(field.getFldType())) {
            final String fieldDocRefType = field.getDocRefType();
            if (fieldDocRefType != null && collectionService != null) {
                final Set<DocRef> descendants = collectionService.getDescendants(folderDocRef, fieldDocRefType);
                if (NullSafe.hasItems(descendants)) {
                    if (attribute instanceof final DocRef attrAsDocRef) {
                        final String uuid = attrAsDocRef.getUuid();
                        if (uuid != null) {
                            return descendants.stream()
                                    .map(DocRef::getUuid)
                                    .anyMatch(descendantUuid ->
                                            Objects.equals(uuid, descendantUuid));
                        }
                    }
                }
            }
        }
        return false;
    }

    private boolean isDocRef(final String fieldName,
                             final DocRef docRef,
                             final QueryField field,
                             final Object attribute) {
        if (attribute instanceof DocRef) {
            final String uuid = ((DocRef) attribute).getUuid();
            return (null != uuid && uuid.equals(docRef.getUuid()));
        } else if (attribute instanceof String) {
            // Trying to compare a string to a docRef so assume the string is EITHER the uuid or the name
            // In theory a 'uuid' could match a name but as we use proper uuids it will be fine.
            return Objects.equals(docRef.getName(), attribute)
                   || Objects.equals(docRef.getUuid(), attribute);
        }

        return false;
    }

    private boolean isIpMatch(final QueryField field,
                              final Condition condition,
                              final String termValue,
                              final DocRef docRef,
                              final Object attribute) {
        final String fieldName = field.getFldName();
        final List<String> values;
        if (Condition.IN_DICTIONARY.equals(condition)) {
            final String[] words = loadWords(docRef);
            if (words == null) {
                throw new MatchException("Dictionary not found for field \"" + fieldName + "\"");
            }
            values = List.of(words);
        } else {
            values = TypedFieldKeys.termValues(FieldType.IPV4_ADDRESS, condition, termValue);
        }
        final TermKeys<byte[]> termKeys;
        try {
            termKeys = TypedFieldKeys.termKeys(TypedFieldKeys.IP_ADDRESS, condition, values);
        } catch (final IllegalArgumentException e) {
            throw new MatchException("Field \"" + fieldName + "\": " + e.getMessage());
        }
        final byte[] key = TypedFieldKeys.ipKey(toVal(field, attribute));
        if (key == null) {
            // An attribute that isn't an IP address meets no condition of one.
            return false;
        }
        final boolean inRanges = termKeys.ranges()
                .stream()
                .anyMatch(range -> (range.lower() == null || Arrays.compareUnsigned(key, range.lower()) >= 0)
                                   && (range.upper() == null || Arrays.compareUnsigned(key, range.upper()) <= 0));
        return inRanges != termKeys.negated();
    }

    private String[] loadWords(final DocRef docRef) {
        if (wordListProvider == null) {
            return null;
        }

        return wordMap.computeIfAbsent(docRef, k -> {
            final String[] words = wordListProvider.getWords(docRef);
            return words;
        });
    }

    private long getDate(final String fieldName, final Object value) {
        try {
            if (value instanceof Long) {
                return (Long) value;
            }

            //empty optional will be caught below
            return DateExpressionParser.getMs(
                    fieldName,
                    value.toString(),
                    currentDateTimeSettings(System.currentTimeMillis()));
        } catch (final Exception e) {
            throw new MatchException(e.getMessage());
        }
    }

    // The settings to work out a date term or condition item by: those the matcher was given, or, if it follows the
    // clock, with now as the reference time.
    private DateTimeSettings currentDateTimeSettings(final long now) {
        return dateTimeSettings.getReferenceTime() != null
                ? dateTimeSettings
                : dateTimeSettings.copy().referenceTime(now).build();
    }

    // The datetime of a date term, worked out once a second at most, rather than once a row.
    private long getTermDate(final String fieldName, final Object value) {
        if (value instanceof final Long ms) {
            return ms;
        }
        final String text = value.toString();
        final long now = System.currentTimeMillis();
        final TermDate termDate = termDates.get(text);
        if (termDate != null && now - termDate.workedOutMs() < TERM_DATE_LIFE_MS) {
            return termDate.ms();
        }
        final long ms = getDate(fieldName, text);
        if (termDates.size() >= MAX_TERM_DATES) {
            termDates.clear();
        }
        termDates.put(text, new TermDate(now, ms));
        return ms;
    }

    private long[] getDates(final String fieldName, final Object value) {
        final String[] values = DateExpressionParser.splitValues(value.toString());
        final long[] dates = new long[values.length];
        for (int i = 0; i < values.length; i++) {
            dates[i] = getTermDate(fieldName, values[i]);
        }

        return dates;
    }

    private long getNumber(final String fieldName, final Object value) {
        try {
            if (value instanceof Long) {
                return (Long) value;
            }
            final String text = value.toString();
            final Long number = TextReader.readLong(text);
            if (number != null) {
                return number;
            }
            // Only a field of durations reads a duration, as its milliseconds, and one with part of a millisecond
            // is refused, as a field held in milliseconds can't compare it exactly.
            final QueryField field = fieldMap.get(fieldName);
            if (field != null && FieldType.DURATION.equals(field.getFldType())) {
                final Duration duration = TextReader.readDuration(text);
                if (duration != null) {
                    if (duration.getNano() % 1_000_000 != 0) {
                        throw new MatchException("The duration '" + text.trim() + "' has part of a millisecond, "
                                                 + "but field \"" + fieldName + "\" is held to the millisecond");
                    }
                    return duration.toMillis();
                }
            }
            return Long.parseLong(text);
        } catch (final NumberFormatException | ArithmeticException e) {
            throw new MatchException(
                    "Expected a numeric value for field \"" + fieldName + "\" but was given string \"" + value + "\"");
        }
    }

    private long[] getNumbers(final String fieldName, final Object value) {
        final String[] values = value.toString().split(DELIMITER);
        final long[] numbers = new long[values.length];
        for (int i = 0; i < values.length; i++) {
            numbers[i] = getNumber(fieldName, values[i].trim());
        }

        return numbers;
    }


    // --------------------------------------------------------------------------------


    private static class MatchException extends RuntimeException {

        MatchException(final String message) {
            super(message);
        }
    }

    // A condition item read, and when.
    private record Evaluator(long madeMs, ConditionEvaluator evaluator) {

    }

    // The datetime of a date term, and when it was worked out.
    private record TermDate(long workedOutMs, long ms) {

    }
}
