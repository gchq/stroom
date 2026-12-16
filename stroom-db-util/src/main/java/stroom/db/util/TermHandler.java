/*
 * Copyright 2021 Crown Copyright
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

package stroom.db.util;

import stroom.collection.api.CollectionService;
import stroom.dictionary.api.WordListProvider;
import stroom.docref.DocRef;
import stroom.docstore.api.DocFinder;
import stroom.query.api.ExpressionTerm;
import stroom.query.api.datasource.FieldType;
import stroom.query.api.datasource.QueryField;
import stroom.util.logging.LambdaLogger;
import stroom.util.logging.LambdaLoggerFactory;
import stroom.util.logging.LogUtil;
import stroom.util.shared.NullSafe;

import com.google.inject.Provider;
import org.jooq.Condition;
import org.jooq.Field;
import org.jooq.impl.DSL;

import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.Set;
import java.util.function.Function;
import java.util.regex.Pattern;

public final class TermHandler<T> implements QuickFilterTermHandler {

    private static final LambdaLogger LOGGER = LambdaLoggerFactory.getLogger(TermHandler.class);

    private static final String LIST_DELIMITER = ",";
    private static final String ASTERISK = "*";
    private static final String PERCENT = "%";
    private static final Pattern ASTERISK_PATTERN = Pattern.compile("\\*");
    // The collation that a quick filter's text is compared in as well: one that ignores case and not accents, as
    // the columns' own may ignore both
    private static final String ACCENTS_COLLATION = "utf8mb4_0900_as_ci";
    // The escape of a quick filter's `like` pattern
    private static final char LIKE_ESCAPE = '!';

    private final QueryField dataSourceField;
    private final Field<T> field;
    private final ExpressionMapper.MultiConverter<T> converter;
    private final Provider<WordListProvider> wordListProvider;
    private final Provider<CollectionService> collectionServiceProvider;
    private final Provider<DocFinder> docFinderProvider;
    private final boolean useName;
    private final boolean fieldIsCaseSensitive;

    TermHandler(final QueryField dataSourceField,
                final Field<T> field,
                final ExpressionMapper.MultiConverter<T> converter,
                final Provider<WordListProvider> wordListProvider,
                final Provider<CollectionService> collectionServiceProvider,
                final Provider<DocFinder> docFinderProvider,
                final boolean useName,
                final boolean fieldIsCaseSensitive) {
        this.dataSourceField = dataSourceField;
        this.field = field;
        this.converter = converter;
        this.wordListProvider = wordListProvider;
        this.collectionServiceProvider = collectionServiceProvider;
        this.docFinderProvider = docFinderProvider;
        this.useName = useName;
        this.fieldIsCaseSensitive = fieldIsCaseSensitive;
    }

    /// Maps a term of a quick filter. Text that is contained, starts, ends or is equal is compared as well in a
    /// collation that has accents, beside the comparison that the column's own collation and index give, as the
    /// column's may ignore accents and a quick filter doesn't. Equals has `*` and `?` as wildcards, which `\` makes
    /// themselves, as Stroom has them.
    ///
    /// @param term The term.
    /// @return The condition.
    @Override
    public Condition applyQuickFilter(final ExpressionTerm term) {
        if (term.hasLiteral() || !String.class.equals(field.getType())) {
            return apply(term);
        }
        return switch (term.getCondition()) {
            case CONTAINS, STARTS_WITH, ENDS_WITH, EQUALS -> {
                final Field<T> withAccents = DSL.field(
                        "convert({0} using utf8mb4) collate " + ACCENTS_COLLATION, field.getType(), field);
                final TermHandler<T> accents = new TermHandler<>(
                        dataSourceField,
                        withAccents,
                        converter,
                        wordListProvider,
                        collectionServiceProvider,
                        docFinderProvider,
                        useName,
                        fieldIsCaseSensitive);
                if (term.getCondition() == ExpressionTerm.Condition.EQUALS) {
                    yield DSL.and(quickFilterEquals(term), accents.quickFilterEquals(term));
                }
                yield DSL.and(apply(term), accents.apply(term));
            }
            default -> apply(term);
        };
    }

    // Equals of a quick filter, with `*` and `?` as wildcards and `\` before one of them or another `\` making it
    // itself, where the column's value is the term's text, and otherwise as any term's
    private Condition quickFilterEquals(final ExpressionTerm term) {
        final Optional<T> single = term.getValue() == null
                ? Optional.empty()
                : getSingleValue(term.getValue());
        if (single.isEmpty() || !(single.get() instanceof final String value) || !value.equals(term.getValue())) {
            return eq(term);
        }
        final StringBuilder like = new StringBuilder();
        final StringBuilder exact = new StringBuilder();
        boolean wildcards = false;
        for (int i = 0; i < value.length(); i++) {
            final char c = value.charAt(i);
            if (c == '\\' && i + 1 < value.length() && "*?\\".indexOf(value.charAt(i + 1)) >= 0) {
                final char next = value.charAt(++i);
                like.append(likeLiteral(next));
                exact.append(next);
            } else if (c == '*') {
                like.append('%');
                wildcards = true;
            } else if (c == '?') {
                like.append('_');
                wildcards = true;
            } else {
                like.append(likeLiteral(c));
                exact.append(c);
            }
        }
        @SuppressWarnings("unchecked") final Field<String> text = (Field<String>) field;
        if (fieldIsCaseSensitive) {
            // The column's collation has case, which a quick filter doesn't
            return wildcards
                    ? DSL.lower(text).like(like.toString().toLowerCase(Locale.ROOT)).escape(LIKE_ESCAPE)
                    : DSL.lower(text).equal(exact.toString().toLowerCase(Locale.ROOT));
        }
        return wildcards
                ? text.like(like.toString()).escape(LIKE_ESCAPE)
                : text.equal(exact.toString());
    }

    // A character of a `like` pattern that is itself
    private static String likeLiteral(final char c) {
        return c == '%' || c == '_' || c == LIKE_ESCAPE
                ? String.valueOf(LIKE_ESCAPE) + c
                : String.valueOf(c);
    }

    @Override
    public Condition apply(final ExpressionTerm term) {
        // A typed term compares its values exactly, as Stroom does: text with case and accents, and a `*` as itself.
        if (term.hasLiteral()) {
            final Condition typed = typedCondition(term);
            if (typed != null) {
                return typed;
            }
        }
        switch (term.getCondition()) {
            case EQUALS -> {
                // TODO : Currently equality is used for wild carding with `*` but should probably use the
                //  `MATCHES_REGEX` condition.
                //  Also `is null` is being assumed if the value is null when we probably want to change this to
                //  use the `IS_NULL` condition. Keeping this the same for now to reduce the change of breaking
                //  backward compatibility.
                return eq(term);

//                if (fieldIsCaseSensitive) {
//                    if (term.getValue() != null) {
//                        return field.equalIgnoreCase(term.getValue());
//                    }
//                } else {
//                    return getCondition(term, field::eq);
//                }
            }
            case NOT_EQUALS -> {
                return neq(term);
            }
            case EQUALS_CASE_SENSITIVE -> {
                return getCondition(term, field::eq);
            }
            case NOT_EQUALS_CASE_SENSITIVE -> {
                return getCondition(term, field::ne);
            }
            case CONTAINS -> {
                if (fieldIsCaseSensitive) {
                    return getCondition(term, field::containsIgnoreCase);
                } else {
                    return getCondition(term, field::contains);
                }
            }
            case CONTAINS_CASE_SENSITIVE -> {
                return getCondition(term, field::contains);
            }
            case STARTS_WITH -> {
                if (fieldIsCaseSensitive) {
                    return getCondition(term, field::startsWithIgnoreCase);
                } else {
                    return getCondition(term, field::startsWith);
                }
            }
            case STARTS_WITH_CASE_SENSITIVE -> {
                return getCondition(term, field::startsWith);
            }
            case ENDS_WITH -> {
                if (fieldIsCaseSensitive) {
                    return getCondition(term, field::endsWithIgnoreCase);
                } else {
                    return getCondition(term, field::endsWith);
                }
            }
            case ENDS_WITH_CASE_SENSITIVE -> {
                return getCondition(term, field::endsWith);
            }
            case BETWEEN -> {
                final String[] parts = term.getValue().split(LIST_DELIMITER);
                if (parts.length == 2) {
                    final List<T> value1 = getValues(parts[0]);
                    final List<T> value2 = getValues(parts[1]);
                    if (value1.size() == 1 && value2.size() == 1) {
                        return field.between(value1.getFirst(), value2.getFirst());
                    }
                }
            }
            case GREATER_THAN -> {
                return getSingleValue(term.getValue()).map(field::greaterThan).orElse(DSL.falseCondition());
            }
            case GREATER_THAN_OR_EQUAL_TO -> {
                return getSingleValue(term.getValue()).map(field::greaterOrEqual).orElse(DSL.falseCondition());
            }
            case LESS_THAN -> {
                return getSingleValue(term.getValue()).map(field::lessThan).orElse(DSL.falseCondition());
            }
            case LESS_THAN_OR_EQUAL_TO -> {
                return getSingleValue(term.getValue()).map(field::lessOrEqual).orElse(DSL.falseCondition());
            }
            case IN -> {
                final String value = NullSafe.get(term.getValue(), String::trim);
                if (value != null && !value.isEmpty()) {
                    final String[] parts = value.split(LIST_DELIMITER);
                    final List<String> partsList = Arrays.stream(parts)
                            .map(String::trim)
                            .filter(part -> !part.isEmpty())
                            .toList();
                    final List<T> values = getValues(partsList);
                    return field.in(values);
                } else {
                    // Empty in list so same as 1==0
                    return DSL.falseCondition();
                }
            }
            case IN_DICTIONARY -> {
                return isInDictionary(term.getDocRef());
            }
            case IN_FOLDER -> {
                return isInFolder(term, term.getDocRef());
            }
            case IS_DOC_REF -> {
                if (term.getDocRef() == null || term.getDocRef().getUuid() == null) {
                    return field.isNull();
                } else {
                    final String docValue = getDocValue(term, term.getDocRef());
                    final List<T> value = getValues(docValue);
                    // IS_DOC_REF does not support wild carding so should only get one thing back
                    // else fall through and match nothing
                    if (value.size() == 1) {
                        return field.equal(value.getFirst());
                    }
                }
            }
            case IS_NOT_DOC_REF -> {
                if (term.getDocRef() == null || term.getDocRef().getUuid() == null) {
                    return field.isNull();
                } else {
                    final String docValue = getDocValue(term, term.getDocRef());
                    final List<T> value = getValues(docValue);
                    // IS_DOC_REF does not support wild carding so should only get one thing back
                    // else fall through and match nothing
                    if (value.size() == 1) {
                        return field.notEqual(value.getFirst());
                    }
                }
            }
            case IS_USER_REF -> {
                if (term.getDocRef() == null || term.getDocRef().getUuid() == null) {
                    return field.isNull();
                } else {
                    final String docValue = getDocValue(term, term.getDocRef());
                    final List<T> value = getValues(docValue);
                    // IS_DOC_REF does not support wild carding so should only get one thing back
                    // else fall through and match nothing
                    if (value.size() == 1) {
                        return field.equal(value.getFirst());
                    }
                }
            }
            case IS_NOT_USER_REF -> {
                if (term.getDocRef() == null || term.getDocRef().getUuid() == null) {
                    return field.isNull();
                } else {
                    final String docValue = getDocValue(term, term.getDocRef());
                    final List<T> value = getValues(docValue);
                    // IS_NOT_DOC_REF does not support wild carding so should only get one thing back
                    // else fall through and match nothing
                    if (value.size() == 1) {
                        return field.notEqual(value.getFirst());
                    }
                }
            }
            case IS_NULL -> {
                return field.isNull();
            }
            case IS_NOT_NULL -> {
                return field.isNotNull();
            }
            case MATCHES_REGEX -> {
                return field.likeRegex(term.getValue());
            }
            default -> throw new RuntimeException("Unexpected condition '" +
                                                  term.getCondition() +
                                                  "' for term: " +
                                                  term);
        }

        return DSL.falseCondition();
    }

    // The condition of a typed term, or null for a condition that has no typed form, which is read as before. Text is
    // compared as its bytes, which compares it exactly and in the order of its code points, beside a comparison that
    // the column's index can be used for, whose collation may ignore case and accents.
    private Condition typedCondition(final ExpressionTerm term) {
        final ExpressionTerm.Condition condition = term.getCondition();
        return switch (condition) {
            case EQUALS, IN -> equalToAny(getExactValues(term.getValues()));
            case NOT_EQUALS -> {
                final List<T> values = getExactValues(term.getValues());
                // != is true only for a value, and one that is none of them.
                yield values.isEmpty()
                        ? field.isNotNull()
                        : field.isNotNull().and(DSL.not(equalToAny(values)));
            }
            case GREATER_THAN, GREATER_THAN_OR_EQUAL_TO, LESS_THAN, LESS_THAN_OR_EQUAL_TO -> {
                final List<T> values = getExactValues(term.getValues());
                yield values.isEmpty()
                        ? DSL.falseCondition()
                        : compare(condition, values.getFirst());
            }
            case BETWEEN -> {
                final List<T> values = getExactValues(term.getValues());
                yield values.size() == 2
                        ? compare(ExpressionTerm.Condition.GREATER_THAN_OR_EQUAL_TO, values.get(0))
                                .and(compare(ExpressionTerm.Condition.LESS_THAN_OR_EQUAL_TO, values.get(1)))
                        : DSL.falseCondition();
            }
            default -> null;
        };
    }

    // Whether the column holds text, which its collation may compare ignoring case and accents.
    private boolean isText() {
        return String.class.equals(field.getType());
    }

    // The column equals any of the values exactly.
    private Condition equalToAny(final List<T> values) {
        if (values.isEmpty()) {
            return DSL.falseCondition();
        }
        final Condition indexed = values.size() == 1
                ? field.eq(values.getFirst())
                : field.in(values);
        if (!isText()) {
            return indexed;
        }
        return indexed.and(DSL.or(values.stream()
                .map(value -> DSL.condition("cast({0} as binary) = cast({1} as binary)", field, DSL.val(value)))
                .toList()));
    }

    // The column compared with a value, text by its bytes.
    private Condition compare(final ExpressionTerm.Condition condition, final T value) {
        if (isText()) {
            final String operator = switch (condition) {
                case GREATER_THAN -> ">";
                case GREATER_THAN_OR_EQUAL_TO -> ">=";
                case LESS_THAN -> "<";
                default -> "<=";
            };
            return DSL.condition("cast({0} as binary) " + operator + " cast({1} as binary)", field, DSL.val(value));
        }
        return switch (condition) {
            case GREATER_THAN -> field.greaterThan(value);
            case GREATER_THAN_OR_EQUAL_TO -> field.greaterOrEqual(value);
            case LESS_THAN -> field.lessThan(value);
            default -> field.lessOrEqual(value);
        };
    }

    private List<T> getExactValues(final List<String> values) {
        try {
            return converter.applyExactly(values);
        } catch (final NumberFormatException e) {
            throw new IllegalArgumentException("Cannot convert values '" + values + "' to a number", e);
        }
    }

    /**
     * Get an identifier for the passed docRef. term is only used for logging.
     * docRef may be the same as term.getDocRef() or a descendant of it, as in 'in folder'.
     *
     * @return The name of the doc or its uuid depending on how the {@link TermHandler} is
     * configured.
     */
    private String getDocValue(final ExpressionTerm term, final DocRef docRef) {
        if (useName) {
            if (docFinderProvider != null) {
                final Optional<String> resolvedName = docFinderProvider.get().getName(docRef);
                if (resolvedName.isEmpty()) {
                    throw new RuntimeException("Unable to find doc with reference '" +
                                               docRef +
                                               "' for term: " +
                                               term.toString());
                }
                return resolvedName.get();
            }
            return docRef.getName();
        } else {
            return docRef.getUuid();
        }
    }

    private Condition eq(final ExpressionTerm term) {
        final List<T> list = getValues(term.getValue());
        if (NullSafe.isEmptyCollection(list)) {
            return field.isNull();
        } else if (list.size() > 1) {
            return field.in(list);
        } else {
            final T t = list.getFirst();
            if (t instanceof final String string) {
                if (string.contains(ASTERISK)) {
                    final String like = ASTERISK_PATTERN.matcher(string).replaceAll(PERCENT);
                    return field.like(like);
                }
            }
            return field.equal(t);
        }
    }

    private Condition neq(final ExpressionTerm term) {
        final List<T> list = getValues(term.getValue());
        if (NullSafe.isEmptyCollection(list)) {
            return field.isNotNull();
        } else if (list.size() > 1) {
            return field.notIn(list);
        } else {
            final T t = list.getFirst();
            if (t instanceof final String string) {
                if (string.contains(ASTERISK)) {
                    final String like = ASTERISK_PATTERN.matcher(string).replaceAll(PERCENT);
                    return field.notLike(like);
                }
            }
            return field.notEqual(t);
        }
    }

    private Condition getCondition(final ExpressionTerm term,
                                   final Function<T, Condition> function) {
        return getSingleValue(term.getValue()).map(function).orElse(DSL.falseCondition());
    }

    private Optional<T> getSingleValue(final String value) {
        try {
            final List<T> values = converter.apply(NullSafe.singletonList(value));
            if (values.size() == 1) {
                return Optional.of(values.getFirst());
            }
            return Optional.empty();
        } catch (final NumberFormatException e) {
            throw new IllegalArgumentException("Cannot convert value '" + value + "' to a number", e);
        }
    }

    private List<T> getValues(final String value) {
        try {
            return converter.apply(NullSafe.singletonList(value));
        } catch (final NumberFormatException e) {
            throw new IllegalArgumentException("Cannot convert value '" + value + "' to a number", e);
        }
    }

    private List<T> getValues(final List<String> values) {
        try {
            return converter.apply(values);
        } catch (final NumberFormatException e) {
            throw new IllegalArgumentException("Cannot convert values '" + values + "' to a number", e);
        }
    }

    private Condition isInDictionary(final DocRef docRef) {
        final String[] lines = loadWords(docRef);
        if (lines != null) {
            final List<T> values = converter.apply(List.of(lines));
            LOGGER.debug(() -> LogUtil.message("Converted {} lines into {} values",
                    lines.length, values.size()));
            return field.in(values);
        }
        return field.in(Collections.emptyList());
    }

    private Condition isInFolder(final ExpressionTerm term, final DocRef docRef) {
        Condition condition = field.in(Collections.emptyList());

        if (FieldType.DOC_REF.equals(dataSourceField.getFldType())) {
            final String type = dataSourceField.getDocRefType();
            if (type != null && collectionServiceProvider != null) {
                final Set<DocRef> descendants = collectionServiceProvider.get().getDescendants(docRef, type);
                if (descendants != null && !descendants.isEmpty()) {
                    final List<String> values = descendants.stream()
                            .map(descendant ->
                                    getDocValue(term, descendant))
                            .toList();
                    final Set<T> set = new HashSet<>(converter.apply(values));
                    condition = field.in(set);
                }
            }
        }

        return condition;
    }

    private String[] loadWords(final DocRef docRef) {
        if (wordListProvider == null) {
            return null;
        }
        return wordListProvider.get().getWords(docRef);
    }
}
