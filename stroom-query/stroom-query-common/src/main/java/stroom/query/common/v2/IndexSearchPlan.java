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
import stroom.query.api.ExpressionCondition;
import stroom.query.api.ExpressionItem;
import stroom.query.api.ExpressionOperator;
import stroom.query.api.ExpressionOperator.Op;
import stroom.query.api.ExpressionTerm;
import stroom.query.api.ExpressionTerm.Condition;
import stroom.query.api.StroomQLLiterals;
import stroom.query.api.StroomQLNames;
import stroom.query.api.datasource.AnalyzerType;
import stroom.query.api.datasource.DenseVectorFieldConfig;
import stroom.query.api.datasource.Field;
import stroom.query.api.datasource.FieldType;
import stroom.query.api.datasource.IndexField;
import stroom.query.api.datasource.QueryField;
import stroom.query.language.functions.HasPattern;
import stroom.query.language.functions.Val;
import stroom.query.language.functions.ValuesConsumer;
import stroom.query.language.functions.ref.LeftOut;

import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.atomic.LongAdder;
import java.util.function.BiFunction;
import java.util.function.BiPredicate;
import java.util.function.Function;
import java.util.function.Predicate;
import java.util.regex.Pattern;

/// What an index, as Lucene's, does with each part of a `where`: searches it exactly, narrows it, finding at least
/// the right rows, which Stroom then checks, or leaves it to Stroom's check alone, searching every row for it.
///
/// Only a typed term, one with a literal, a condition item and `is null` are narrowed or checked. A term without a
/// literal keeps the meaning it has always had in the index, as `=` that finds the words of an analysed field, so is
/// searched as it was and isn't checked.
public final class IndexSearchPlan {

    // Text that an analyser reads as the same words in a row as in a term: ASCII letters and digits, by single spaces.
    private static final Pattern PLAIN_WORDS = Pattern.compile("[A-Za-z0-9]+( [A-Za-z0-9]+)*");
    private static final Pattern WILDCARD_OR_SPACE = Pattern.compile("[*?,\\s]");
    // A datetime written with part of a millisecond, which an index of milliseconds can't search.
    private static final Pattern PART_OF_A_MILLISECOND = Pattern.compile("\\.\\d{4,}");

    private final Function<String, IndexField> fields;
    private final BiPredicate<IndexField, String> analysesToWords;
    private final Function<ExpressionTerm, Kind> ownKinds;
    private final BiFunction<ExpressionTerm, IndexField, Predicate<String>> hasTests;

    private IndexSearchPlan(final Function<String, IndexField> fields,
                            final BiPredicate<IndexField, String> analysesToWords,
                            final Function<ExpressionTerm, Kind> ownKinds,
                            final BiFunction<ExpressionTerm, IndexField, Predicate<String>> hasTests) {
        this.fields = fields;
        this.analysesToWords = analysesToWords;
        this.ownKinds = ownKinds;
        this.hasTests = hasTests;
    }

    /// Makes the plan of an index.
    ///
    /// @param fields          Gives the index's field of a name, or null if it has none.
    /// @param analysesToWords Says whether the analyser of an analysed field makes at least one word of some text,
    ///                        so that a term of it finds the rows whose value is that text.
    /// @return The plan.
    public static IndexSearchPlan create(final Function<String, IndexField> fields,
                                         final BiPredicate<IndexField, String> analysesToWords) {
        return new IndexSearchPlan(fields, analysesToWords, term -> null, null);
    }

    /// Makes the plan of an index whose analysers Stroom can run, as Lucene's, so that Stroom's check of `has` of an
    /// analysed field finds the words of the field's analyser, as the index does, wherever it is in a `where`.
    ///
    /// @param fields          Gives the index's field of a name, or null if it has none.
    /// @param analysesToWords Says whether the analyser of an analysed field makes at least one word of some text,
    ///                        so that a term of it finds the rows whose value is that text.
    /// @param hasTests        Gives the test of a value's text that a term of `has` of an analysed field is, by the
    ///                        field's analyser.
    /// @return The plan.
    public static IndexSearchPlan create(final Function<String, IndexField> fields,
                                         final BiPredicate<IndexField, String> analysesToWords,
                                         final BiFunction<ExpressionTerm, IndexField, Predicate<String>> hasTests) {
        return new IndexSearchPlan(fields, analysesToWords, term -> null, hasTests);
    }

    /// Makes the plan of an index whose analysers Stroom can run, and that searches some terms its own way, as an
    /// index of one event in memory leaves a term to Stroom's check that its keys can't decide.
    ///
    /// @param fields          Gives the index's field of a name, or null if it has none.
    /// @param analysesToWords Says whether the analyser of an analysed field makes at least one word of some text,
    ///                        so that a term of it finds the rows whose value is that text.
    /// @param ownKinds        Says what the index does with a term that it searches its own way, or null for one it
    ///                        searches as Lucene does.
    /// @param hasTests        Gives the test of a value's text that a term of `has` of an analysed field is, by the
    ///                        field's analyser.
    /// @return The plan.
    public static IndexSearchPlan create(final Function<String, IndexField> fields,
                                         final BiPredicate<IndexField, String> analysesToWords,
                                         final Function<ExpressionTerm, Kind> ownKinds,
                                         final BiFunction<ExpressionTerm, IndexField, Predicate<String>> hasTests) {
        return new IndexSearchPlan(fields, analysesToWords, ownKinds, hasTests);
    }

    /// Makes the plan of an index that searches some terms its own way, as Elasticsearch finds a row with no value
    /// of a field, and reads the rest as Lucene does.
    ///
    /// @param fields          Gives the index's field of a name, or null if it has none.
    /// @param analysesToWords Says whether the analyser of an analysed field makes at least one word of some text,
    ///                        so that a term of it finds the rows whose value is that text.
    /// @param ownKinds        Says what the index does with a term that it searches its own way, or null for one it
    ///                        searches as Lucene does.
    /// @return The plan.
    public static IndexSearchPlan create(final Function<String, IndexField> fields,
                                         final BiPredicate<IndexField, String> analysesToWords,
                                         final Function<ExpressionTerm, Kind> ownKinds) {
        return new IndexSearchPlan(fields, analysesToWords, ownKinds, null);
    }

    /// Makes the plan of a source that searches each term it can exactly, as a database does, and leaves to Stroom's
    /// check a condition item, a condition that a field doesn't offer, and a typed term whose values aren't of the
    /// field's type, which is an error for each row. A term of a field that the source hasn't got is searched as
    /// before, which the source may refuse.
    ///
    /// @param fields The fields of the source.
    /// @return The plan.
    public static IndexSearchPlan exactTerms(final Collection<QueryField> fields) {
        return exactTerms(fields, term -> null);
    }

    /// Makes the plan of a source that searches each term it can exactly, as a database does, other than some that
    /// it searches its own way, as SQL Statistics finds the tags of a row by a regular expression.
    ///
    /// @param fields   The fields of the source.
    /// @param ownKinds Says what the source does with a term that it searches its own way, or null for one that it
    ///                 searches exactly if it can.
    /// @return The plan.
    public static IndexSearchPlan exactTerms(final Collection<QueryField> fields,
                                             final Function<ExpressionTerm, Kind> ownKinds) {
        final Map<String, QueryField> byName = new HashMap<>();
        for (final QueryField field : fields) {
            byName.put(field.getFldName(), field);
        }
        return new IndexSearchPlan(
                name -> {
                    final QueryField field = byName.get(name);
                    return field == null
                            ? null
                            : new StoredField(field);
                },
                (field, text) -> true,
                term -> {
                    final Kind own = ownKinds.apply(term);
                    return own != null
                            ? own
                            : exactTermKind(term, byName);
                },
                null);
    }

    // What a source that searches each term exactly does with a term.
    private static Kind exactTermKind(final ExpressionTerm term, final Map<String, QueryField> fields) {
        final QueryField field = term.getField() == null
                ? null
                : fields.get(term.getField().trim());
        if (field == null) {
            return Kind.EXACT;
        }
        if (term.getCondition() == null || !field.supportsCondition(term.getCondition())) {
            return Kind.CHECKED;
        }
        if (term.getLiteral() != null && !isNullTerm(term)) {
            final List<String> values = StroomQLLiterals.values(term.getLiteral());
            final boolean text = isTextOrName(field.getFldType());
            final boolean typesMatch = text
                    ? values.stream().allMatch(StroomQLLiterals::isText)
                    : values.stream().noneMatch(StroomQLLiterals::isText);
            if (!typesMatch) {
                return Kind.CHECKED;
            }
            // A store reads a datetime to the millisecond, so Stroom checks one with part of a millisecond.
            if (field.getFldType() == FieldType.DATE &&
                values.stream().anyMatch(value -> PART_OF_A_MILLISECOND.matcher(value).find())) {
                return Kind.CHECKED;
            }
            return exactTypedKind(term.getCondition(), field.getFldType());
        }
        return Kind.EXACT;
    }

    // Whether a field's values are text, or the names of things, as a feed's, whose terms are text.
    private static boolean isTextOrName(final FieldType type) {
        return type == FieldType.TEXT ||
               type == FieldType.KEYWORD ||
               type == FieldType.DOC_REF ||
               type == FieldType.USER_REF;
    }

    // What a source that searches each term exactly does with a typed term of a condition: one that compares a
    // value whole is exact; text that contains, starts or ends with one is narrowed, as a collation may ignore case
    // and accents; and anything else, as a regular expression, whose syntax the source's may not share, is checked.
    private static Kind exactTypedKind(final Condition condition, final FieldType type) {
        return switch (condition) {
            case EQUALS, NOT_EQUALS, IN, GREATER_THAN, GREATER_THAN_OR_EQUAL_TO, LESS_THAN,
                 LESS_THAN_OR_EQUAL_TO, BETWEEN, IN_DICTIONARY, IN_FOLDER, IS_DOC_REF, IS_NOT_DOC_REF,
                 IS_USER_REF, IS_NOT_USER_REF -> Kind.EXACT;
            case CONTAINS, CONTAINS_CASE_SENSITIVE, STARTS_WITH, STARTS_WITH_CASE_SENSITIVE, ENDS_WITH,
                 ENDS_WITH_CASE_SENSITIVE -> type == FieldType.TEXT || type == FieldType.KEYWORD
                    ? Kind.NARROWED
                    : Kind.CHECKED;
            default -> Kind.CHECKED;
        };
    }

    /// Gives what the index searches for a `where`: the parts that it searches exactly or narrows, with each part
    /// that it leaves to Stroom's check alone taken out, as it finds every row for that part.
    ///
    /// @param where The `where`, or null for none.
    /// @return What is searched, or empty if every row is.
    public Optional<ExpressionOperator> searched(final ExpressionOperator where) {
        if (where == null) {
            return Optional.empty();
        }
        return searchedItem(where).map(item -> item instanceof final ExpressionOperator operator
                ? operator
                : ExpressionOperator.builder().addItem(item).build());
    }

    /// Gives what a source that is given a `where` searches of one, every row if it searches none of it.
    ///
    /// @param where The `where`, or null for none.
    /// @return What it searches, or null if there is no `where`.
    public ExpressionOperator searchedOrEvery(final ExpressionOperator where) {
        if (where == null) {
            return null;
        }
        return searched(where).orElse(ExpressionOperator.builder().build());
    }

    /// Gives what takes the rows that a source finds, which checks each for the parts of the `where` that the source
    /// doesn't search exactly, whose fields are added to the field index, so that the source gives their values.
    ///
    /// @param where            The `where`, or null for none.
    /// @param coprocessors     What takes the rows that pass.
    /// @param dateTimeSettings The time zone of the query, which a condition is read in.
    /// @return What takes the rows.
    public ValuesConsumer checking(final ExpressionOperator where,
                                   final Coprocessors coprocessors,
                                   final DateTimeSettings dateTimeSettings) {
        return checking(where, coprocessors, dateTimeSettings, new LongAdder());
    }

    /// Gives what takes the rows that a source finds, as [#checking(ExpressionOperator, Coprocessors,
    /// DateTimeSettings)] does, counting the rows that pass the check, so that a source that stops at a number of
    /// rows can stop once that many have passed it.
    ///
    /// @param where            The `where`, or null for none.
    /// @param coprocessors     What takes the rows that pass.
    /// @param dateTimeSettings The time zone of the query, which a condition is read in.
    /// @param passed           Counts the rows that pass the check, when there is one.
    /// @return What takes the rows, which is `coprocessors` itself if no row is checked.
    public ValuesConsumer checking(final ExpressionOperator where,
                                   final Coprocessors coprocessors,
                                   final DateTimeSettings dateTimeSettings,
                                   final LongAdder passed) {
        if (where == null) {
            return coprocessors;
        }
        return WhereCheck.create(
                        forCheck(where),
                        this::isChecked,
                        coprocessors.getFieldIndex(),
                        this::fieldType,
                        dateTimeSettings,
                        new ExpressionPredicateFactory().withHasTests(this::hasTest),
                        ConditionErrors.where(coprocessors, where))
                .map(check -> (ValuesConsumer) new ValuesConsumer() {
                    @Override
                    public void accept(final Val[] values) {
                        if (check.test(values)) {
                            passed.increment();
                            coprocessors.accept(values);
                        }
                    }

                    @Override
                    public LeftOut getLeftOut() {
                        return coprocessors.getLeftOut();
                    }
                })
                .orElse(coprocessors);
    }

    /// Says whether Stroom must check an item, as the index only narrows it or leaves it to the check, for
    /// [WhereCheck].
    ///
    /// @param item The item of a `where`.
    /// @return True if it must be checked.
    public boolean isChecked(final ExpressionItem item) {
        return kind(item) != Kind.EXACT;
    }

    /// Gives a warning for each field of vectors whose nearest matches are found beside a part of the `where` that
    /// Stroom checks. The index finds the nearest matches among the rows that it finds for the rest of the `where`,
    /// and Stroom's check then leaves out those that fail what it checks, so fewer than the field's number of nearest
    /// matches may be shown.
    ///
    /// @param where The `where`, or null for none.
    /// @return The warnings, one for each such field, empty if there are none.
    public List<String> nearestMatchesWarnings(final ExpressionOperator where) {
        if (where == null || !isChecked(where)) {
            return List.of();
        }
        final Set<String> vectorFields = new LinkedHashSet<>();
        addNearestMatchFields(where, vectorFields);
        return vectorFields.stream()
                .map(field -> "The nearest matches of " + StroomQLNames.format(field) + " are found before Stroom "
                              + "checks the conditions that the index can't search exactly, so fewer than the "
                              + "field's number of nearest matches may be shown")
                .toList();
    }

    // Adds the fields of vectors that an item finds the nearest matches of, through its ands: one in an or or a not
    // isn't beside the rest of the where in the same way.
    private void addNearestMatchFields(final ExpressionItem item, final Set<String> vectorFields) {
        if (!item.enabled()) {
            return;
        }
        if (item instanceof final ExpressionOperator operator && Op.AND.equals(operator.op())) {
            operator.getEnabledChildren().forEach(child -> addNearestMatchFields(child, vectorFields));
        } else if (item instanceof final ExpressionTerm term
                   && term.getField() != null
                   && (Condition.EQUALS.equals(term.getCondition())
                       || Condition.IN_DICTIONARY.equals(term.getCondition()))
                   && !"*".equals(term.getValue() == null ? null : term.getValue().trim())) {
            final IndexField field = fields.apply(term.getField().trim());
            if (field != null && field.getFldType() == FieldType.DENSE_VECTOR) {
                vectorFields.add(field.getFldName());
            }
        }
    }

    /// Gives the type of a field of the index, which Stroom's check reads its values as.
    ///
    /// @param field The name of the field.
    /// @return The type, or null if the index has no such field.
    public FieldType fieldType(final String field) {
        final IndexField indexField = field == null
                ? null
                : fields.apply(field);
        return indexField == null
                ? null
                : indexField.getFldType();
    }

    /// Says whether the index stores the values of a field, so that a row can give them without extraction.
    ///
    /// @param field The name of the field.
    /// @return True if it stores them.
    public boolean isStored(final String field) {
        final IndexField indexField = field == null
                ? null
                : fields.apply(field);
        return indexField != null && indexField.isStored();
    }

    /// Gives the fields whose values Stroom's check needs that a row can't give, as the index doesn't store them and
    /// they aren't extracted, so that a search is refused before it starts.
    ///
    /// A term of `is null` without a literal doesn't refuse a search, as one saved in a dashboard was searched by
    /// the index before Stroom checked it, so its row is kept unchecked if its value can't be had.
    ///
    /// @param where            The `where`.
    /// @param extracted        Whether the values of each row are extracted by a pipeline, which gives any field.
    /// @param dateTimeSettings The time zone of the query, which a condition is read in.
    /// @return The fields, empty if none.
    public List<String> unfetchable(final ExpressionOperator where,
                                    final boolean extracted,
                                    final DateTimeSettings dateTimeSettings) {
        if (extracted || where == null) {
            return List.of();
        }
        final ExpressionOperator withoutIsNull = withoutIsNull(forCheck(where));
        return WhereCheck.checkedParts(withoutIsNull, this::isChecked)
                .map(checked -> WhereCheck.fields(checked, dateTimeSettings))
                .orElse(List.of())
                .stream()
                .distinct()
                .filter(field -> {
                    final IndexField indexField = fields.apply(field);
                    return indexField != null && !indexField.isStored();
                })
                .toList();
    }

    /// Says what the index does with an item.
    ///
    /// @param item The item.
    /// @return Whether it searches it exactly, narrows it, or leaves it to the check.
    public Kind kind(final ExpressionItem item) {
        if (item == null || !item.enabled()) {
            return Kind.EXACT;
        }
        return switch (item) {
            case final ExpressionTerm term -> termKind(term);
            case final ExpressionCondition condition -> Kind.CHECKED;
            case final ExpressionOperator operator -> operatorKind(operator);
            default -> Kind.EXACT;
        };
    }

    private Optional<ExpressionItem> searchedItem(final ExpressionItem item) {
        if (!item.enabled()) {
            return Optional.empty();
        }
        if (item instanceof final ExpressionOperator operator) {
            if (Op.AND.equals(operator.op())) {
                // An and of what is left; a part that every row passes is no part.
                final ExpressionOperator.Builder builder = ExpressionOperator.builder().op(Op.AND);
                boolean any = false;
                for (final ExpressionItem child : operator.getEnabledChildren()) {
                    final Optional<ExpressionItem> searched = searchedItem(child);
                    if (searched.isPresent()) {
                        builder.addItem(searched.get());
                        any = true;
                    }
                }
                return any
                        ? Optional.of(builder.build())
                        : Optional.empty();
            }
            // An or with a part left to the check, or a not of anything not searched exactly, finds every row.
            return kind(operator) == Kind.CHECKED
                    ? Optional.empty()
                    : Optional.of(operator);
        }
        return kind(item) == Kind.CHECKED
                ? Optional.empty()
                : Optional.of(item);
    }

    private Kind operatorKind(final ExpressionOperator operator) {
        final List<ExpressionItem> children = operator.getEnabledChildren();
        Kind kind = Kind.EXACT;
        for (final ExpressionItem child : children) {
            kind = kind.or(kind(child));
        }
        if (Op.NOT.equals(operator.op())) {
            if (kind != Kind.EXACT) {
                // Not of more rows is fewer, so a narrowed part under not can't be searched.
                return Kind.CHECKED;
            }
            // Not of a typed part finds the rows with no value too, which Stroom leaves out.
            return children.stream().anyMatch(IndexSearchPlan::hasTyped)
                    ? Kind.NARROWED
                    : Kind.EXACT;
        }
        // And and or are as their least exact part.
        return kind;
    }

    private Kind termKind(final ExpressionTerm term) {
        if (TypedTerms.isSimilar(term) && term.getField() != null) {
            final IndexField field = fields.apply(term.getField().trim());
            if (field != null && field.getFldType() != FieldType.DENSE_VECTOR) {
                throw new IllegalArgumentException(TypedTerms.similarRefusal(term.getField().trim()));
            }
        }
        final Kind own = ownKinds.apply(term);
        if (own != null) {
            return own;
        }
        final Condition condition = term.getCondition();
        if (isNullTerm(term)) {
            // An index can't find what a row hasn't got.
            return Kind.CHECKED;
        }
        final IndexField field = term.getField() == null
                ? null
                : fields.apply(term.getField().trim());
        if (TypedTerms.isHas(condition)) {
            return hasKind(term, field);
        }
        if (field != null && field.getFldType() == FieldType.DENSE_VECTOR) {
            // A field of vectors is the index's own search, which refuses a typed term, as similar() is its search.
            return Kind.EXACT;
        }
        if (!TypedTerms.isTyped(term)) {
            return Kind.EXACT;
        }
        if (field == null) {
            // A field the index hasn't got finds nothing, as Stroom does, but its != finds every row, which Stroom
            // leaves out as null.
            return exactUnlessNotEqual(condition);
        }
        final List<String> values = StroomQLLiterals.values(term.getLiteral());
        final boolean allText = values.stream().allMatch(StroomQLLiterals::isText);
        final boolean anyText = values.stream().anyMatch(StroomQLLiterals::isText);
        final FieldType type = field.getFldType();
        if (type == FieldType.TEXT || type == FieldType.KEYWORD) {
            return allText
                    ? textKind(field, condition, values)
                    : Kind.CHECKED;
        } else if (anyText) {
            // Text compared with another type is an error for each row, which Stroom reports.
            return Kind.CHECKED;
        }
        return switch (type) {
            case ID, INTEGER, LONG, DOUBLE, BOOLEAN, DURATION, DAY, IPV4_ADDRESS -> exactUnlessNotEqual(condition);
            case DATE -> values.stream().anyMatch(value -> PART_OF_A_MILLISECOND.matcher(value).find())
                    ? Kind.CHECKED
                    : exactUnlessNotEqual(condition);
            // A float or a decimal is searched by the nearest float or double, so only = and in narrow.
            case FLOAT, DECIMAL -> Condition.EQUALS.equals(condition) || Condition.IN.equals(condition)
                    ? Kind.NARROWED
                    : Kind.CHECKED;
            default -> Kind.CHECKED;
        };
    }

    /// Says what an index does with a term of `has` or `has_cs`, typed or not. On an analysed field it is the
    /// index's own search, of the words that the field's analyser makes of the pattern, with the analyser's case, so
    /// `has_cs` is narrowed where the analyser lowers case, as is a phrase where the field has no positions of words.
    /// On any other field, as a keyword one, Stroom checks it, with the words of `has`.
    ///
    /// @param term  The term.
    /// @param field The field of the term, or null if the index hasn't got it, when it finds nothing, as Stroom does.
    /// @return The kind.
    public static Kind hasKind(final ExpressionTerm term, final IndexField field) {
        if (field == null) {
            return Kind.EXACT;
        }
        final boolean text = term.getLiteral() == null
                             || StroomQLLiterals.values(term.getLiteral()).stream().allMatch(StroomQLLiterals::isText);
        final FieldType type = field.getFldType();
        if (!text
            || (type != FieldType.TEXT && type != FieldType.KEYWORD)
            || field.getAnalyzerType() == null
            || AnalyzerType.KEYWORD.equals(field.getAnalyzerType())) {
            return Kind.CHECKED;
        }
        if (!field.isTermPositions() && hasPhrase(term.getValue())) {
            return Kind.NARROWED;
        }
        return Condition.HAS_CASE_SENSITIVE.equals(term.getCondition()) && lowersCase(field)
                ? Kind.NARROWED
                : Kind.EXACT;
    }

    // Whether the analyser of a field lowers the case of its words, as the standard and English ones always do,
    // whatever the field says.
    private static boolean lowersCase(final IndexField field) {
        return switch (field.getAnalyzerType()) {
            case STANDARD, STOP -> true;
            case ALPHA, ALPHA_NUMERIC, KEYWORD -> !field.isCaseSensitive();
            default -> false;
        };
    }

    /// Says why a field of vectors refuses a typed term, as `Vector = 'text'` or `Vector != 'text'`, which are
    /// searched by `similar()` and `not similar()`.
    ///
    /// @param field The name of the field.
    /// @return The message.
    public static String similarMessage(final String field) {
        final String name = StroomQLNames.format(field);
        return "Field \"" + field + "\" is of vectors, which aren't compared with a value but found by similar(), "
               + "as in where similar(" + name + ", 'text'). Rows similar to the text are removed by not similar("
               + name + ", 'text'), which needs a similarity threshold on the field";
    }

    /// Says whether the pattern of `has` has a phrase, which an index without the positions of words can only
    /// narrow, by finding each of its words, as its analyser may make several words of even one of has's.
    ///
    /// @param pattern The pattern, or null.
    /// @return True if it has one, and false if not or if it isn't a pattern.
    public static boolean hasPhrase(final String pattern) {
        if (pattern == null) {
            return false;
        }
        try {
            return HasPattern.of(pattern).getParts()
                    .stream()
                    .anyMatch(HasPattern.Part::phrase);
        } catch (final IllegalArgumentException e) {
            return false;
        }
    }

    // The where as Stroom checks it. A not of a term of has that the index searches exactly, as a part of the where
    // by itself, needs only that the row has a value of the field, as Stroom leaves out a row without one. Any other
    // has that is the index's own search, by its analyser, is worked out by the analyser if Stroom can run it, and
    // is refused if not, as Stroom's own words would change what it finds; so is has() with options, which only the
    // index can use.
    private ExpressionOperator forCheck(final ExpressionOperator where) {
        final List<ExpressionItem> parts = new ArrayList<>();
        WhereCheck.addParts(where, parts);
        final ExpressionOperator.Builder builder = ExpressionOperator.builder().op(Op.AND);
        for (final ExpressionItem part : parts) {
            final ExpressionItem checked = notOfExactHas(part)
                    .<ExpressionItem>map(term -> ExpressionTerm.builder()
                            .field(term.getField())
                            .condition(Condition.IS_NOT_NULL)
                            .build())
                    .orElse(part);
            if (isChecked(checked)) {
                refuseUncheckableHas(checked, checked);
            }
            builder.addItem(checked);
        }
        return builder.build();
    }

    // The term of a not of just a term of has that the index searches exactly.
    private Optional<ExpressionTerm> notOfExactHas(final ExpressionItem part) {
        if (part instanceof final ExpressionOperator operator && Op.NOT.equals(operator.op())) {
            final List<ExpressionItem> children = operator.getEnabledChildren();
            if (children.size() == 1
                && children.getFirst() instanceof final ExpressionTerm term
                && TypedTerms.isHas(term.getCondition())
                && termKind(term) == Kind.EXACT) {
                return Optional.of(term);
            }
        }
        return Optional.empty();
    }

    // Refuses a term of has in a part that Stroom checks, if Stroom can't find what the index does.
    private void refuseUncheckableHas(final ExpressionItem item, final ExpressionItem part) {
        if (!item.enabled()) {
            return;
        }
        if (item instanceof final ExpressionOperator operator) {
            operator.getEnabledChildren().forEach(child -> refuseUncheckableHas(child, part));
        } else if (item instanceof final ExpressionTerm term && TypedTerms.isHas(term.getCondition())) {
            final String field = term.getField() == null
                    ? ""
                    : term.getField().trim();
            final boolean own = termKind(term) != Kind.CHECKED && fields.apply(field) != null;
            if (term.getOptions() != null && !term.getOptions().isEmpty()) {
                throw new IllegalArgumentException(own
                        ? "The options of has() of field \"" + field + "\" are of the source's own search, so it "
                          + "can only have them where the source finds just the right rows itself: not as has_cs, "
                          + "with a phrase that it can't find exactly, or in an or or a not with a part that Stroom "
                          + "checks"
                        : "The source doesn't search field \"" + field + "\" by has itself, so has() of it has no "
                          + "options");
            }
            if (own && hasTests == null && item != part) {
                throw new IllegalArgumentException("has of field \"" + field + "\" is the source's own search, by "
                                                   + "the words of its analyser, which Stroom can't find, so it "
                                                   + "can't be in an or or a not with a part that Stroom checks, nor "
                                                   + "in a not of more than it");
            }
        }
    }

    // The test of a term of has that the index searches by its analyser, for Stroom's check, or null for one that
    // has's own words decide.
    private Predicate<String> hasTest(final ExpressionTerm term) {
        if (hasTests == null || term.getField() == null || termKind(term) == Kind.CHECKED) {
            return null;
        }
        final IndexField field = fields.apply(term.getField().trim());
        return field == null
                ? null
                : hasTests.apply(term, field);
    }

    private Kind textKind(final IndexField field, final Condition condition, final List<String> literals) {
        final boolean equality = Condition.EQUALS.equals(condition) || Condition.IN.equals(condition);
        final boolean notEqual = Condition.NOT_EQUALS.equals(condition);
        if (!equality && !notEqual) {
            // The order of text in an index isn't that of its code points, nor kept by an analyser.
            return Kind.CHECKED;
        }
        final List<String> texts = literals.stream().map(StroomQLLiterals::text).toList();
        if (field.getAnalyzerType() == null || AnalyzerType.KEYWORD.equals(field.getAnalyzerType())) {
            // The index trims text and splits in at commas and spaces, and reads * and ? as wildcards.
            final boolean plain = texts.stream()
                    .allMatch(text -> !text.isEmpty() && !WILDCARD_OR_SPACE.matcher(text).find());
            if (field.isCaseSensitive() && plain) {
                return equality
                        ? Kind.EXACT
                        : Kind.NARROWED;
            }
            // Text that ignores case is lowered, so finds more; a wildcard finds more too.
            return equality && texts.stream().allMatch(text -> !text.isBlank() && !text.contains(","))
                    ? Kind.NARROWED
                    : Kind.CHECKED;
        }
        // An analysed field finds the rows with the words of the text, which those whose value is the text have, if
        // the words of the term are read as the row's are. Not of that is fewer rows than the right ones.
        if (equality && texts.stream().allMatch(text -> PLAIN_WORDS.matcher(text).matches()
                                                         && analysesToWords.test(field, text))) {
            return Kind.NARROWED;
        }
        return Kind.CHECKED;
    }

    // A where without its terms of is null and is not null, which are checked if their values can be had.
    private static ExpressionOperator withoutIsNull(final ExpressionOperator operator) {
        final ExpressionOperator.Builder builder = operator.copy().children(List.of());
        for (final ExpressionItem child : operator.getChildren()) {
            if (child instanceof final ExpressionOperator childOperator) {
                builder.addOperator(withoutIsNull(childOperator));
            } else if (!(child instanceof final ExpressionTerm term && isNullTerm(term))) {
                builder.addItem(child);
            }
        }
        return builder.build();
    }

    /// Says whether a term is `is null` or `is not null`.
    ///
    /// @param term The term.
    /// @return True if it is.
    public static boolean isNullTerm(final ExpressionTerm term) {
        return Condition.IS_NULL.equals(term.getCondition()) || Condition.IS_NOT_NULL.equals(term.getCondition());
    }

    /// Gives the kind of a condition that an index searches exactly, other than `!=`, which finds the rows with
    /// no value too, so narrows.
    ///
    /// @param condition The condition.
    /// @return The kind.
    public static Kind exactUnlessNotEqual(final Condition condition) {
        // != finds the rows with no value too, which Stroom leaves out.
        return Condition.NOT_EQUALS.equals(condition)
                ? Kind.NARROWED
                : Kind.EXACT;
    }

    private static boolean hasTyped(final ExpressionItem item) {
        if (item == null || !item.enabled()) {
            return false;
        }
        return switch (item) {
            case final ExpressionTerm term -> TypedTerms.isTyped(term);
            case final ExpressionCondition condition -> true;
            case final ExpressionOperator operator -> operator.getEnabledChildren()
                    .stream()
                    .anyMatch(IndexSearchPlan::hasTyped);
            default -> false;
        };
    }

    // A field of a source that gives each value of its rows, as a database does.
    private record StoredField(QueryField field) implements IndexField {

        @Override
        public String getFldName() {
            return field.getFldName();
        }

        @Override
        public FieldType getFldType() {
            return field.getFldType();
        }

        @Override
        public boolean isStored() {
            return true;
        }

        @Override
        public String getDisplayValue() {
            return field.getDisplayValue();
        }

        @Override
        public int compareTo(final Field other) {
            return field.compareTo(other);
        }

        @Override
        public DenseVectorFieldConfig getDenseVectorFieldConfig() {
            return null;
        }
    }

    /// What an index does with a part of a `where`.

    public enum Kind {
        /// It finds just the right rows.
        EXACT,
        /// It finds at least the right rows, which Stroom checks.
        NARROWED,
        /// It finds every row, which Stroom checks.
        CHECKED;

        /// Gives the less exact of two kinds, which a part of both of them is.
        ///
        /// @param other The other kind.
        /// @return The less exact.
        Kind or(final Kind other) {
            return this.ordinal() >= other.ordinal()
                    ? this
                    : other;
        }
    }
}
