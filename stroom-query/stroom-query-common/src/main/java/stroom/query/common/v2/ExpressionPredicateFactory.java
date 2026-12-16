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

package stroom.query.common.v2;

import stroom.dictionary.api.WordListProvider;
import stroom.docref.DocRef;
import stroom.query.api.DateTimeSettings;
import stroom.query.api.ExpressionCondition;
import stroom.query.api.ExpressionItem;
import stroom.query.api.ExpressionOperator;
import stroom.query.api.ExpressionTerm;
import stroom.query.api.ExpressionTerm.Condition;
import stroom.query.api.datasource.FieldType;
import stroom.query.api.datasource.QueryField;
import stroom.query.api.token.TokenException;
import stroom.query.common.v2.TypedFieldKeys.KeyType;
import stroom.query.common.v2.TypedFieldKeys.TermKeys;
import stroom.query.language.filter.FilterReader;
import stroom.query.language.filter.SimpleStringExpressionParser.FieldProvider;
import stroom.query.language.filter.SingleFieldProvider;
import stroom.query.language.functions.HasPattern;
import stroom.query.language.functions.Val;
import stroom.query.language.functions.ValBoolean;
import stroom.query.language.functions.ValDateTime;
import stroom.query.language.functions.ValDouble;
import stroom.query.language.functions.ValDuration;
import stroom.query.language.functions.ValDurationUtil;
import stroom.query.language.functions.ValErr;
import stroom.query.language.functions.ValLong;
import stroom.query.language.functions.ValNull;
import stroom.query.language.functions.ValString;
import stroom.query.language.types.FieldValueReader;
import stroom.query.language.types.TextReader;
import stroom.util.logging.LambdaLogger;
import stroom.util.logging.LambdaLoggerFactory;
import stroom.util.shared.CompareUtil;
import stroom.util.shared.NullSafe;

import jakarta.inject.Inject;

import java.math.BigDecimal;
import java.time.DateTimeException;
import java.time.ZonedDateTime;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.function.BiPredicate;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.function.LongPredicate;
import java.util.function.Predicate;
import java.util.function.Supplier;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import java.util.stream.Stream;

public class ExpressionPredicateFactory {

    private static final LambdaLogger LOGGER = LambdaLoggerFactory.getLogger(ExpressionPredicateFactory.class);
    private static final String DELIMITER = ",";
    private static final Val TRUE = ValBoolean.create(true);
    private static final Val FALSE = ValBoolean.create(false);
    private static final int NANOS_PER_MILLI = 1_000_000;
    private static final Pattern IN_DELIMITERS = Pattern.compile("[,\\s]+");
    private static final Comparator<Score> SCORE_COMPARATOR = Comparator
            .comparingInt(Score::length)
            .thenComparing(Score::index);

    private final WordListProvider wordListProvider;
    private final Function<ExpressionTerm, Predicate<String>> hasTests;

    public ExpressionPredicateFactory() {
        this(null, null);
    }

    @Inject
    ExpressionPredicateFactory(final WordListProvider wordListProvider) {
        this(wordListProvider, null);
    }

    private ExpressionPredicateFactory(final WordListProvider wordListProvider,
                                       final Function<ExpressionTerm, Predicate<String>> hasTests) {
        this.wordListProvider = wordListProvider;
        this.hasTests = hasTests;
    }

    /// Gives a factory that works out a term of `has` by a source's own test of a value's text, where it has one, as
    /// the analyser of an index's field finds words, so that Stroom's check finds what the index does.
    ///
    /// @param hasTests Gives the test of a term of `has`, or null for one that has's own words decide.
    /// @return The factory.
    public ExpressionPredicateFactory withHasTests(final Function<ExpressionTerm, Predicate<String>> hasTests) {
        return new ExpressionPredicateFactory(wordListProvider, hasTests);
    }

    public Stream<String> filterAndSortStream(final Stream<String> stream,
                                              final String filter,
                                              final Optional<Comparator<String>> optionalSecondComparator) {
        final QueryField field = QueryField.createUiText("name");
        final FieldProvider fieldProvider = new SingleFieldProvider(field);
        final ValueFunctionFactories<String> valueFunctionFactory =
                StringValueFunctionFactory.create(field);
        return filterAndSortStream(
                stream,
                filter,
                fieldProvider,
                valueFunctionFactory,
                DateTimeSettings.builder().build(),
                optionalSecondComparator);
    }

    public <T> Stream<T> filterAndSortStream(final Stream<T> stream,
                                             final String filter,
                                             final FieldProvider fieldProvider,
                                             final ValueFunctionFactories<T> valueFunctionFactories,
                                             final Optional<Comparator<T>> optionalSecondComparator) {
        return filterAndSortStream(
                stream,
                filter,
                fieldProvider,
                valueFunctionFactories,
                DateTimeSettings.builder().build(),
                optionalSecondComparator);
    }

    public <T> Stream<T> filterAndSortStream(final Stream<T> stream,
                                             final String filter,
                                             final FieldProvider fieldProvider,
                                             final ValueFunctionFactories<T> valueFunctionFactories,
                                             final DateTimeSettings dateTimeSettings,
                                             final Optional<Comparator<T>> optionalSecondComparator) {
        return filterAndSortStream(stream, filter, fieldProvider, valueFunctionFactories, dateTimeSettings,
                optionalSecondComparator, null);
    }

    /**
     * @param errorConsumer see
     *                      {@link #createOptionalScoringPredicate(String, FieldProvider,
     *                      ValueFunctionFactories, DateTimeSettings, Consumer)}
     */
    public <T> Stream<T> filterAndSortStream(final Stream<T> stream,
                                             final String filter,
                                             final FieldProvider fieldProvider,
                                             final ValueFunctionFactories<T> valueFunctionFactories,
                                             final DateTimeSettings dateTimeSettings,
                                             final Optional<Comparator<T>> optionalSecondComparator,
                                             final Consumer<TokenException> errorConsumer) {
        final Optional<ScoringPredicate<T>> optionalScoringPredicate = createOptionalScoringPredicate(
                filter, fieldProvider, valueFunctionFactories, dateTimeSettings, errorConsumer);

        // If we have no predicate then just sort and return.
        if (optionalScoringPredicate.isEmpty()) {
            return optionalSecondComparator
                    .map(comparator -> stream.sorted(comparator))
                    .orElse(stream);
        }

        // Create combined comparator.
        final ScoringPredicate<T> scoringPredicate = optionalScoringPredicate.get();
        final Comparator<ScoredObject<T>> scoreComparator = Comparator
                .comparing(ScoredObject::score, SCORE_COMPARATOR);
        final Comparator<ScoredObject<T>> comparator = optionalSecondComparator
                .map(secondComparator -> scoreComparator.thenComparing(scoredObject -> scoredObject.t,
                        secondComparator))
                .orElse(scoreComparator);

        return stream
                .map(t -> new ScoredObject<>(t, scoringPredicate.score(t))) // Wrap and score
                .filter(scoredObject -> scoredObject.score.matches) // Filter scored
                .sorted(comparator) // Sort by score.
                .map(scoredObject -> scoredObject.t); // Unwrap
    }

    public Predicate<String> create(final String filter) {
        return create(filter, Function.identity());
    }

    public <T> Predicate<T> create(final String filter,
                                   final Function<T, String> function) {
        return createOptional(filter, function).orElse(matchAll());
    }

    public <T> Optional<Predicate<T>> createOptional(final String filter,
                                                     final Function<T, String> function) {
        try {
            final QueryField field = QueryField.createUiText("name");
            final FieldProvider fieldProvider = new SingleFieldProvider(field);
            final Optional<ExpressionOperator> optionalExpressionOperator = FilterReader
                    .readQuickFilter(filter, fieldProvider)
                    .map(ExpressionPredicateFactory::asQuickFilter);
            if (optionalExpressionOperator.isPresent()) {
                final ValueFunctionFactories<String> valueFunctionFactory =
                        textAsText(StringValueFunctionFactory.create(field));
                final Optional<Predicate<String>> predicateOptional = createOptional(
                        optionalExpressionOperator.get(),
                        valueFunctionFactory);
                return predicateOptional
                        .map(predicate -> queryField -> predicate.test(function.apply(queryField)));
            }
            return Optional.empty();
        } catch (final RuntimeException e) {
            LOGGER.debug(e::getMessage, e);
            return Optional.of(matchNone());
        }
    }

    public <T> Predicate<T> create(final String filter,
                                   final FieldProvider fieldProvider,
                                   final ValueFunctionFactories<T> valueFunctionFactories,
                                   final DateTimeSettings dateTimeSettings) {
        return create(filter, fieldProvider, valueFunctionFactories, dateTimeSettings, null);
    }

    /**
     * @param errorConsumer see
     *                      {@link #createOptionalScoringPredicate(String, FieldProvider,
     *                      ValueFunctionFactories, DateTimeSettings, Consumer)}
     */
    public <T> Predicate<T> create(final String filter,
                                   final FieldProvider fieldProvider,
                                   final ValueFunctionFactories<T> valueFunctionFactories,
                                   final DateTimeSettings dateTimeSettings,
                                   final Consumer<TokenException> errorConsumer) {
        return createOptionalScoringPredicate(
                filter,
                fieldProvider,
                valueFunctionFactories,
                dateTimeSettings,
                errorConsumer).orElse(matchAll());
    }

    @SuppressWarnings("checkstyle:linelength")
    private <T> Optional<ScoringPredicate<T>> createOptionalScoringPredicate(
            final String filter,
            final FieldProvider fieldProvider,
            final ValueFunctionFactories<T> valueFunctionFactories,
            final DateTimeSettings dateTimeSettings) {
        return createOptionalScoringPredicate(
                filter, fieldProvider, valueFunctionFactories, dateTimeSettings, null);
    }

    /**
     * @param errorConsumer notified when the filter could not be parsed or names a condition the
     *                      field cannot honour. Optional: pass null to keep the historic behaviour
     *                      of matching nothing and saying nothing.
     *                      <p>
     *                      Matching nothing is the right result either way - these filters query
     *                      on a debounce as the user types, so a half-typed term must not become
     *                      an error - but a caller that can show the reason should be able to get
     *                      at it, rather than the reason being swallowed here.
     */
    private <T> Optional<ScoringPredicate<T>> createOptionalScoringPredicate(
            final String filter,
            final FieldProvider fieldProvider,
            final ValueFunctionFactories<T> valueFunctionFactories,
            final DateTimeSettings dateTimeSettings,
            final Consumer<TokenException> errorConsumer) {

        try {
            final Optional<ExpressionOperator> optionalExpressionOperator = FilterReader
                    .readQuickFilter(filter, fieldProvider)
                    .map(ExpressionPredicateFactory::asQuickFilter);
            return optionalExpressionOperator.flatMap(expressionOperator -> {
                return createOptionalScoringPredicate(expressionOperator,
                        textAsText(valueFunctionFactories),
                        dateTimeSettings);
            });
        } catch (final RuntimeException e) {
            LOGGER.debug(e::getMessage, e);
            if (errorConsumer != null && e instanceof final TokenException tokenException) {
                errorConsumer.accept(tokenException);
            }
            return Optional.of(matchNone());
        }
    }

    /**
     * Create a Predicate for operator using valueFunctionFactories to provide the values to test against.
     * If operator is null or has no enabled terms it returns a match all predicate.
     */
    public <T> Predicate<T> create(final ExpressionOperator operator,
                                   final ValueFunctionFactories<T> valueFunctionFactories) {
        return create(operator, valueFunctionFactories, DateTimeSettings.builder().build());
    }

    private <T> Optional<Predicate<T>> createOptional(final ExpressionOperator operator,
                                                      final ValueFunctionFactories<T> valueFunctionFactories) {
        return createOptional(operator, valueFunctionFactories, DateTimeSettings.builder().build());
    }

    private <T> Predicate<T> create(final ExpressionOperator operator,
                                    final ValueFunctionFactories<T> valueFunctionFactories,
                                    final DateTimeSettings dateTimeSettings) {
        return createOptionalScoringPredicate(operator, valueFunctionFactories, dateTimeSettings)
                .orElse(matchAll());
    }

    @SuppressWarnings("checkstyle:linelength")
    private <T> Optional<ScoringPredicate<T>> createOptionalScoringPredicate(
            final ExpressionOperator operator,
            final ValueFunctionFactories<T> valueFunctionFactories,
            final DateTimeSettings dateTimeSettings) {

        if (operator == null) {
            return Optional.empty();
        }

        return createScoringPredicate(operator, valueFunctionFactories, dateTimeSettings, wordListProvider);
    }

    public <T> Optional<Predicate<T>> createOptional(final ExpressionOperator operator,
                                                     final ValueFunctionFactories<T> valueFunctionFactories,
                                                     final DateTimeSettings dateTimeSettings) {
        if (operator == null) {
            return Optional.empty();
        }
        return createOptional(operator, valueFunctionFactories, dateTimeSettings,
                ConditionErrors.logged(operator.toString()));
    }

    /// Makes what tests each row against an expression tree. A row is kept only if the tree is true for it, so
    /// not if it is false, null or an error, as a `where` of SQL keeps rows. A term with a literal is worked out as
    /// the condition that StroomQL wrote it from, by the rules of expressions, and one without keeps its own
    /// meaning.
    ///
    /// @param operator               The tree, or null for none.
    /// @param valueFunctionFactories What gives the value of each field of a row.
    /// @param dateTimeSettings       The time zone of the query, and the time that `now()` is.
    /// @param errors                 Is told of each row that is left out because the tree was an error for it.
    /// @param <T>                    The type of a row.
    /// @return What tests each row, or empty if the tree has nothing enabled in it, when every row is kept.
    public <T> Optional<Predicate<T>> createOptional(final ExpressionOperator operator,
                                                     final ValueFunctionFactories<T> valueFunctionFactories,
                                                     final DateTimeSettings dateTimeSettings,
                                                     final ConditionErrors errors) {
        if (operator == null) {
            return Optional.empty();
        }

        return createScoringPredicate(operator, valueFunctionFactories, dateTimeSettings, wordListProvider)
                .map(predicate -> new ReportingPredicate<>(predicate, errors));
    }

    @SuppressWarnings("checkstyle:linelength")
    private <T> Optional<ScoringPredicate<T>> createScoringPredicate(
            final ExpressionItem item,
            final ValueFunctionFactories<T> valueFunctionFactories,
            final DateTimeSettings dateTimeSettings,
            final WordListProvider wordListProvider) {

        if (!item.enabled()) {
            return Optional.empty();
        }

        if (item instanceof final ExpressionOperator expressionOperator) {
            return createOperatorPredicate(
                    expressionOperator,
                    valueFunctionFactories,
                    dateTimeSettings,
                    wordListProvider);
        } else if (item instanceof final ExpressionTerm expressionTerm) {
            return createTermPredicate(
                    expressionTerm,
                    valueFunctionFactories,
                    dateTimeSettings,
                    wordListProvider);
        } else if (item instanceof final ExpressionCondition condition) {
            return ConditionPredicate.create(condition, valueFunctionFactories, dateTimeSettings);
        } else {
            throw new MatchException("Unexpected item type");
        }
    }

    private <T> Optional<ScoringPredicate<T>> createOperatorPredicate(
            final ExpressionOperator operator,
            final ValueFunctionFactories<T> valueFunctionFactories,
            final DateTimeSettings dateTimeSettings,
            final WordListProvider wordListProvider) {

        // If the operator is not enabled then ignore this branch.
        if (!operator.enabled()) {
            return Optional.empty();
        }

        // Create child predicates.
        final List<ScoringPredicate<T>> predicates;
        if (operator.getChildren() != null && !operator.getChildren().isEmpty()) {
            predicates = new ArrayList<>(operator.getChildren().size());
            for (final ExpressionItem child : operator.getChildren()) {
                final Optional<ScoringPredicate<T>> optional = createScoringPredicate(
                        child,
                        valueFunctionFactories,
                        dateTimeSettings,
                        wordListProvider);
                optional.ifPresent(predicates::add);
            }
        } else {
            predicates = Collections.emptyList();
        }

        return switch (operator.op()) {
            case AND -> {
                if (predicates.isEmpty()) {
                    yield Optional.empty();
                }
                if (predicates.size() == 1) {
                    yield Optional.of(predicates.getFirst());
                }
                yield AndPredicate.create(predicates);
            }
            case OR -> {
                if (predicates.isEmpty()) {
                    yield Optional.empty();
                }
                if (predicates.size() == 1) {
                    yield Optional.of(predicates.getFirst());
                }
                yield OrPredicate.create(predicates);
            }
            case NOT -> {
                if (predicates.isEmpty()) {
                    yield Optional.of(matchNone());
                }
                // Not of several children is none of them, as an index reads it.
                yield predicates.size() == 1
                        ? NotPredicate.create(predicates.getFirst())
                        : NotPredicate.create(OrPredicate.create(predicates));
            }
        };
    }

    @SuppressWarnings("checkstyle:LineLength")
    private <T> Optional<ScoringPredicate<T>> createTermPredicate(
            final ExpressionTerm term,
            final ValueFunctionFactories<T> valueFunctionFactories,
            final DateTimeSettings dateTimeSettings,
            final WordListProvider wordListProvider) {

        if (!term.enabled()) {
            return Optional.empty();
        }
        if (TypedTerms.isSimilar(term)) {
            throw new MatchException(TypedTerms.similarRefusal(term.getField()));
        }
        final Optional<ScoringPredicate<T>> ownHas = ownHasPredicate(term, valueFunctionFactories);
        if (ownHas.isPresent()) {
            return ownHas;
        }

        // A term with a literal is worked out as the condition StroomQL wrote it from, by the rules of expressions.
        final Optional<ExpressionCondition> typed;
        try {
            typed = TypedTerms.condition(term);
        } catch (final IllegalArgumentException e) {
            throw new MatchException(e.getMessage());
        }
        if (typed.isPresent()) {
            return ConditionPredicate.create(typed.get(), valueFunctionFactories, dateTimeSettings);
        }

        // The term field is the column name, NOT the index field name
        final Condition condition = term.getCondition();

        // Try and find the referenced field.
        String termField = term.getField();
        if (NullSafe.isBlankString(termField)) {
            throw new MatchException("Field not set");
        }
        termField = termField.trim();
        final ValueFunctionFactory<T> valueFunctionFactory = valueFunctionFactories.get(termField);
        if (valueFunctionFactory == null) {
            throw new MatchException("Field not found: " + termField);
        }

        if (valueFunctionFactory instanceof final MultiValueFunctionFactory<T> multi
            && !Condition.IS_NULL.equals(condition)
            && !Condition.IS_NOT_NULL.equals(condition)) {
            // A field of several values matches where any of them does, each as a text
            final Optional<ScoringPredicate<String>> each = createTermPredicate(
                    term,
                    textAsText(new ValueFunctionFactoriesImpl<String>().putText(termField, Function.identity())),
                    dateTimeSettings,
                    wordListProvider);
            final Function<T, Collection<String>> values = multi.createValuesExtractor();
            return each.map(predicate -> new AnyValuePredicate<>(values, predicate));
        }

        if (Condition.IS_NULL.equals(condition)) {
            return IsNullPredicate.create(term, valueFunctionFactory.createNullCheck());
        } else if (Condition.IS_NOT_NULL.equals(condition)) {
            return NotPredicate.create(IsNullPredicate.create(term, valueFunctionFactory.createNullCheck()));
        }

        // Has finds the words of a value's text, whatever the field's type.
        if (TypedTerms.isHas(condition)) {
            return createTextTermPredicate(term, valueFunctionFactory, wordListProvider);
        }

        final Optional<Function<T, Long>> durationExtractor = valueFunctionFactory.createDurationExtractor();
        if (durationExtractor.isPresent()) {
            return createDurationTermPredicate(
                    term,
                    valueFunctionFactory,
                    durationExtractor.get(),
                    wordListProvider);
        }

        // Create a query based on the field type and condition.
        final FieldType fieldType = valueFunctionFactory.getFieldType();
        if (FieldType.DURATION.equals(fieldType)) {
            // A duration is found by its nanoseconds, exactly, as a Lucene index finds it, and a whole number in a
            // term is milliseconds, as an untyped value of a term is read by the type of its field as before.
            return createKeyTermPredicate(
                    term,
                    fieldType,
                    valueFunctionFactory,
                    TypedFieldKeys.DURATION,
                    TypedFieldKeys::durationKey,
                    wordListProvider);
        } else if (FieldType.DAY.equals(fieldType)) {
            // A day is found by its midnight in UTC, as a Lucene index finds it, and a term's value that isn't a
            // date is a date term whose instant is compared with that midnight, as before the field had days.
            return createKeyTermPredicate(
                    term,
                    fieldType,
                    valueFunctionFactory,
                    TypedFieldKeys.days(text -> DateExpressionParser.parse(text, dateTimeSettings)
                            .map(dateTime -> dateTime.toInstant().toEpochMilli())
                            .orElseThrow(() -> new IllegalArgumentException(
                                    "'" + text + "' can't be read as a day"))),
                    TypedFieldKeys::dayMillisKey,
                    wordListProvider);
        } else if (FieldType.IPV4_ADDRESS.equals(fieldType)) {
            // An address is found by its bytes, as a Lucene index finds it, IPv4 or IPv6.
            return createKeyTermPredicate(
                    term,
                    fieldType,
                    valueFunctionFactory,
                    TypedFieldKeys.IP_ADDRESS,
                    TypedFieldKeys::ipKey,
                    wordListProvider);
        } else if (FieldType.DATE.equals(fieldType)) {
            return createDateTermPredicate(
                    term,
                    valueFunctionFactory,
                    dateTimeSettings,
                    wordListProvider);
        } else if (fieldType.isNumeric() || FieldType.DECIMAL.equals(fieldType)) {
            return createNumericTermPredicate(
                    term,
                    valueFunctionFactory,
                    wordListProvider);
        } else {
            return createGeneralTermPredicate(
                    term,
                    valueFunctionFactory,
                    dateTimeSettings,
                    wordListProvider);
        }
    }

    @SuppressWarnings("checkstyle:LineLength")
    private <T> Optional<ScoringPredicate<T>> createGeneralTermPredicate(
            final ExpressionTerm term,
            final ValueFunctionFactory<T> valueFunctionFactory,
            final DateTimeSettings dateTimeSettings,
            final WordListProvider wordListProvider) {

        try {
            return createDateTermPredicate(term, valueFunctionFactory, dateTimeSettings, wordListProvider);
        } catch (final RuntimeException e) {
            try {
                return createNumericTermPredicate(term, valueFunctionFactory, wordListProvider);
            } catch (final RuntimeException e2) {
                return createTextTermPredicate(term, valueFunctionFactory, wordListProvider);
            }
        }
    }

    @SuppressWarnings("checkstyle:LineLength")
    private <T> Optional<ScoringPredicate<T>> createDateTermPredicate(
            final ExpressionTerm term,
            final ValueFunctionFactory<T> valueFunctionFactory,
            final DateTimeSettings dateTimeSettings,
            final WordListProvider wordListProvider) {

        final Function<T, Long> dateExtractor = valueFunctionFactory.createDateExtractor();
        return switch (term.getCondition()) {
            case EQUALS -> DateEquals.create(term, dateExtractor, dateTimeSettings);
            case NOT_EQUALS -> NotPredicate.create(DateEquals.create(term, dateExtractor, dateTimeSettings));
            case GREATER_THAN -> DateGreaterThan.create(term, dateExtractor, dateTimeSettings);
            case GREATER_THAN_OR_EQUAL_TO -> DateGreaterThanOrEqualTo.create(term, dateExtractor, dateTimeSettings);
            case LESS_THAN -> DateLessThan.create(term, dateExtractor, dateTimeSettings);
            case LESS_THAN_OR_EQUAL_TO -> DateLessThanOrEqualTo.create(term, dateExtractor, dateTimeSettings);
            case BETWEEN -> DateBetween.create(term, dateExtractor, dateTimeSettings);
            case IN -> DateIn.create(term, dateExtractor, dateTimeSettings);
            case IN_DICTIONARY -> DateInDictionary.create(term, dateExtractor, dateTimeSettings, wordListProvider);
            default -> createTextTermPredicate(term, valueFunctionFactory, wordListProvider);
        };
    }

    @SuppressWarnings("checkstyle:LineLength")
    private <T> Optional<ScoringPredicate<T>> createNumericTermPredicate(
            final ExpressionTerm term,
            final ValueFunctionFactory<T> valueFunctionFactory,
            final WordListProvider wordListProvider) {

        final Function<T, Double> numExtractor = valueFunctionFactory.createNumberExtractor();
        return switch (term.getCondition()) {
            case EQUALS -> NumericEquals.create(term, numExtractor);
            case NOT_EQUALS -> NotPredicate.create(NumericEquals.create(term, numExtractor));
            case GREATER_THAN -> NumericGreaterThan.create(term, numExtractor);
            case GREATER_THAN_OR_EQUAL_TO -> NumericGreaterThanOrEqualTo.create(term, numExtractor);
            case LESS_THAN -> NumericLessThan.create(term, numExtractor);
            case LESS_THAN_OR_EQUAL_TO -> NumericLessThanOrEqualTo.create(term, numExtractor);
            case BETWEEN -> NumericBetween.create(term, numExtractor);
            case IN -> NumericIn.create(term, numExtractor);
            case IN_DICTIONARY -> NumericInDictionary.create(term, numExtractor, wordListProvider);
            default -> createTextTermPredicate(term, valueFunctionFactory, wordListProvider);
        };
    }

    // Durations are compared by their length, and other values as text.
    private <T> Optional<ScoringPredicate<T>> createDurationTermPredicate(
            final ExpressionTerm term,
            final ValueFunctionFactory<T> valueFunctionFactory,
            final Function<T, Long> durationExtractor,
            final WordListProvider wordListProvider) {

        // A dictionary may be given as a document instead.
        if (term.getValue() == null && !Condition.IN_DICTIONARY.equals(term.getCondition())) {
            return Optional.empty();
        }

        return switch (term.getCondition()) {
            case EQUALS, NOT_EQUALS -> {
                final Long duration = readTermDuration(term, term.getValue());
                if (duration == null) {
                    yield createTextTermPredicate(term, valueFunctionFactory, wordListProvider);
                }
                final ScoringPredicate<T> equals = new DurationPredicate<>(
                        term, durationExtractor, val -> val == duration);
                yield Condition.EQUALS.equals(term.getCondition())
                        ? Optional.of(equals)
                        : NotPredicate.create(equals);
            }
            case GREATER_THAN -> DurationPredicate.create(term, durationExtractor, (val, other) -> val > other);
            case GREATER_THAN_OR_EQUAL_TO -> DurationPredicate.create(
                    term, durationExtractor, (val, other) -> val >= other);
            case LESS_THAN -> DurationPredicate.create(term, durationExtractor, (val, other) -> val < other);
            case LESS_THAN_OR_EQUAL_TO -> DurationPredicate.create(
                    term, durationExtractor, (val, other) -> val <= other);
            case BETWEEN -> DurationPredicate.createBetween(term, durationExtractor);
            // Not split at spaces, as a duration can have them.
            case IN -> DurationIn.create(term, valueFunctionFactory, durationExtractor,
                    Arrays.stream(term.getValue().split(DELIMITER))
                            .map(String::trim)
                            .filter(value -> !value.isEmpty())
                            .toArray(String[]::new));
            case IN_DICTIONARY -> DurationIn.create(term, valueFunctionFactory, durationExtractor,
                    term.getDocRef() != null
                            ? wordListProvider.getWords(term.getDocRef())
                            : loadDictionary(wordListProvider, term.getValue()));
            default -> createTextTermPredicate(term, valueFunctionFactory, wordListProvider);
        };
    }

    // A term of a field whose values are found by their keys, which are ordered as the values are.
    // A condition that doesn't find by keys, as contains, matches the text of a value, as before the field had its
    // type.
    private <T, K> Optional<ScoringPredicate<T>> createKeyTermPredicate(
            final ExpressionTerm term,
            final FieldType fieldType,
            final ValueFunctionFactory<T> valueFunctionFactory,
            final KeyType<K> keyType,
            final Function<Val, K> keyOf,
            final WordListProvider wordListProvider) {

        final Condition condition = term.getCondition();
        if (!TypedFieldKeys.findsByKeys(condition)) {
            return createTextTermPredicate(term, valueFunctionFactory, wordListProvider);
        }
        final List<String> values;
        if (Condition.IN_DICTIONARY.equals(condition)) {
            values = List.of(term.getDocRef() != null
                    ? wordListProvider.getWords(term.getDocRef())
                    : loadDictionary(wordListProvider, term.getValue()));
        } else if (term.getValue() == null) {
            return Optional.empty();
        } else {
            values = TypedFieldKeys.termValues(fieldType, condition, term.getValue());
        }

        final TermKeys<K> termKeys;
        try {
            termKeys = TypedFieldKeys.termKeys(keyType, condition, values);
        } catch (final IllegalArgumentException e) {
            throw new MatchException("Field \"" + term.getField() + "\": " + e.getMessage());
        }
        final Function<T, Val> valExtractor = valueFunctionFactory.createValExtractor();
        return Optional.of(new KeyTermPredicate<>(
                term,
                termKeys,
                keyType.comparator(),
                t -> keyOf.apply(valExtractor.apply(t))));
    }

    @SuppressWarnings("checkstyle:LineLength")
    private <T> Optional<ScoringPredicate<T>> createTextTermPredicate(
            final ExpressionTerm term,
            final ValueFunctionFactory<T> valueFunctionFactory,
            final WordListProvider wordListProvider) {

        final Function<T, String> stringExtractor = valueFunctionFactory.createStringExtractor();
        return switch (term.getCondition()) {
            case EQUALS -> StringEquals.create(term, stringExtractor);
            case EQUALS_CASE_SENSITIVE -> StringEqualsCaseSensitive.create(term, stringExtractor);
            case NOT_EQUALS -> NotPredicate.create(StringEquals.create(term, stringExtractor));
            case NOT_EQUALS_CASE_SENSITIVE -> NotPredicate.create(
                    StringEqualsCaseSensitive.create(term, stringExtractor));
            case CONTAINS -> StringContains.create(term, stringExtractor);
            case CONTAINS_CASE_SENSITIVE -> StringContainsCaseSensitive.create(term, stringExtractor);
            case GREATER_THAN -> StringGreaterThan.create(term, stringExtractor);
            case GREATER_THAN_OR_EQUAL_TO -> StringGreaterThanOrEqual.create(term, stringExtractor);
            case LESS_THAN -> StringLessThan.create(term, stringExtractor);
            case LESS_THAN_OR_EQUAL_TO -> StringLessThanOrEqual.create(term, stringExtractor);
            case STARTS_WITH -> StringStartsWith.create(term, stringExtractor);
            case STARTS_WITH_CASE_SENSITIVE -> StringStartsWithCaseSensitive.create(term, stringExtractor);
            case ENDS_WITH -> StringEndsWith.create(term, stringExtractor);
            case ENDS_WITH_CASE_SENSITIVE -> StringEndsWithCaseSensitive.create(term, stringExtractor);
            case MATCHES_REGEX -> StringRegex.create(term, stringExtractor);
            case MATCHES_REGEX_CASE_SENSITIVE -> StringRegexCaseSensitive.create(term, stringExtractor);
            case WORD_BOUNDARY -> StringWordBoundary.create(term, stringExtractor);
            case HAS -> StringHas.create(term, stringExtractor, true);
            case HAS_CASE_SENSITIVE -> StringHas.create(term, stringExtractor, false);
            case IN -> StringIn.create(term, stringExtractor);
            case IN_DICTIONARY -> StringInDictionary.create(term, stringExtractor, wordListProvider);
            default -> throw new MatchException("Unexpected condition '" +
                                                term.getCondition().getDisplayValue() +
                                                "' for " +
                                                valueFunctionFactory.getFieldType() +
                                                " field type");
        };
    }

    private static Double getTermNumber(final ExpressionTerm term,
                                        final String value) {
        try {
            return new BigDecimal(value).doubleValue();
        } catch (final NumberFormatException e) {
            throw new MatchException(
                    "Expected a numeric value for field \"" + term.getField() +
                    "\" but was given string \"" + value + "\"");
        }
    }

    private static long getTermDuration(final ExpressionTerm term, final String value) {
        final Long duration = readTermDuration(term, value);
        if (duration == null) {
            try {
                ValDurationUtil.parseMilliseconds(value);
            } catch (final DateTimeParseException e) {
                throw new MatchException(
                        "Expected a duration for field \"" + term.getField() +
                        "\" but was given string \"" + value + "\": " + e.getMessage());
            }
            throw new MatchException(
                    "Expected a duration for field \"" + term.getField() + "\" but was given string \"" + value + "\"");
        }
        return duration;
    }

    // Text of a duration in whole milliseconds, or null if it is not a duration. Values are compared in
    // milliseconds, so a part of one would be lost, and is refused.
    private static Long readTermDuration(final ExpressionTerm term, final String value) {
        try {
            return ValDurationUtil.toWholeMillis(value);
        } catch (final DateTimeException e) {
            throw new MatchException(
                    "Expected a duration for field \"" + term.getField() +
                    "\" but was given string \"" + value + "\": " + e.getMessage());
        }
    }

    private static long getTermDate(final ExpressionTerm term,
                                    final Object value,
                                    final DateTimeSettings dateTimeSettings) {
        if (value instanceof final String valueStr) {
            try {
                final Optional<ZonedDateTime> optionalZonedDateTime =
                        DateExpressionParser.parse(valueStr, dateTimeSettings);
                final ZonedDateTime zonedDateTime = optionalZonedDateTime.orElseThrow(() ->
                        new NumberFormatException("Unexpected: " + valueStr));
                // Values are compared in milliseconds, so a part of one would be lost, and is refused.
                if (zonedDateTime.getNano() % NANOS_PER_MILLI != 0) {
                    throw new DateTimeException("It has a part of a millisecond, which can't be compared");
                }
                return zonedDateTime.toInstant().toEpochMilli();
            } catch (final NumberFormatException | DateTimeException | ArithmeticException e) {
                throw new MatchException(
                        "Unable to parse a date/time from value for field \"" +
                        term.getField() +
                        "\" but was given string \"" +
                        value +
                        "\": " +
                        e.getMessage());
            }
        } else {
            throw new MatchException(
                    "Expected a string value for field \"" +
                    term.getField() +
                    "\" but was given \"" +
                    value +
                    "\" of type " +
                    value.getClass().getName());
        }
    }

    private static Double[] getTermNumbers(final ExpressionTerm term,
                                           final Object value) {
        final String[] values = value.toString().split(DELIMITER);
        final Double[] numbers = new Double[values.length];
        for (int i = 0; i < values.length; i++) {
            numbers[i] = getTermNumber(term, values[i].trim());
        }

        return numbers;
    }

    private static long[] getTermDates(final ExpressionTerm term,
                                       final Object value,
                                       final DateTimeSettings dateTimeSettings) {
        final String[] values = DateExpressionParser.splitValues(value.toString());
        final long[] dates = new long[values.length];
        for (int i = 0; i < values.length; i++) {
            dates[i] = getTermDate(term, values[i].trim(), dateTimeSettings);
        }

        return dates;
    }


    private static Score regexScore(final Matcher matcher) {
        int bestMatchLen = -1;
        int bestMatchIdx = -1;

        while (matcher.find()) {
            final int matchLen = matcher.end() - matcher.start();
            final int matchIdx = matcher.start();
            if (bestMatchLen == -1 || matchLen < bestMatchLen) {
                bestMatchLen = matchLen;
                bestMatchIdx = matchIdx;
            }
        }

        if (bestMatchLen == -1) {
            return Score.NONE;
        } else {
            return new Score(true, bestMatchLen, bestMatchIdx);
        }
    }


    /// A quick filter's expression as the terms that Stroom works out, so that a list gives the same result whether the
    /// database or Stroom filters it: `contains` reads `*` and `?` as themselves, as the database does, equals reads
    /// `\` before `*`, `?` or another `\` as making it itself, as the database does, and a regular expression ignores
    /// the case of any letter, as the database's collation does, not only of ASCII ones. Saved terms, which aren't
    /// quick filters, keep their meaning.
    ///
    /// @param operator The expression that a quick filter is read as.
    /// @return The expression as Stroom works it out.
    // A quick filter, and a field of several texts, compare a field of text as text, whatever its values look like,
    // so `>2024` is in the order of text, and a value that isn't a date isn't a mistake.
    private static <T> ValueFunctionFactories<T> textAsText(final ValueFunctionFactories<T> factories) {
        return fieldName -> {
            final ValueFunctionFactory<T> factory = factories.get(fieldName);
            return factory != null
                   && FieldType.TEXT.equals(factory.getFieldType())
                   && !(factory instanceof MultiValueFunctionFactory)
                    ? new TextOnlyFunctionFactory<>(factory)
                    : factory;
        };
    }

    static ExpressionOperator asQuickFilter(final ExpressionOperator operator) {
        final List<ExpressionItem> children = new ArrayList<>();
        for (final ExpressionItem child : NullSafe.list(operator.getChildren())) {
            if (child instanceof final ExpressionOperator childOperator) {
                children.add(asQuickFilter(childOperator));
            } else if (child instanceof final ExpressionTerm term && term.getValue() != null) {
                children.add(switch (term.getCondition()) {
                    case CONTAINS, CONTAINS_CASE_SENSITIVE -> term.copy()
                            .value(term.getValue().replace("*", "\\*").replace("?", "\\?"))
                            .build();
                    case MATCHES_REGEX -> term.copy().value("(?u)" + term.getValue()).build();
                    case EQUALS, EQUALS_CASE_SENSITIVE -> quickFilterEquals(term);
                    default -> term;
                });
            } else {
                children.add(child);
            }
        }
        return operator.copy().children(children).build();
    }

    // Equals of a quick filter: `*` and `?` are wildcards, and `\` before one of them or another `\` makes it itself.
    // Without wildcards it is equals of the value, with any `*` and `?` in it escaped as equals reads them, and with
    // them it is the regular expression of the whole value.
    private static ExpressionTerm quickFilterEquals(final ExpressionTerm term) {
        final String value = term.getValue();
        final StringBuilder regex = new StringBuilder();
        final StringBuilder literal = new StringBuilder();
        boolean wildcards = false;
        for (int i = 0; i < value.length(); i++) {
            final char c = value.charAt(i);
            if (c == '\\' && i + 1 < value.length() && "*?\\".indexOf(value.charAt(i + 1)) >= 0) {
                final char next = value.charAt(++i);
                regex.append(Pattern.quote(String.valueOf(next)));
                literal.append(equalsLiteral(next));
            } else if (c == '*') {
                regex.append(".*");
                wildcards = true;
            } else if (c == '?') {
                regex.append('.');
                wildcards = true;
            } else {
                regex.append(Pattern.quote(String.valueOf(c)));
                literal.append(equalsLiteral(c));
            }
        }
        if (!wildcards) {
            return term.copy().value(literal.toString()).build();
        }
        final boolean caseSensitive = term.getCondition() == Condition.EQUALS_CASE_SENSITIVE;
        return term.copy()
                .condition(caseSensitive
                        ? Condition.MATCHES_REGEX_CASE_SENSITIVE
                        : Condition.MATCHES_REGEX)
                .value((caseSensitive
                        ? ""
                        : "(?u)") + "(?s)\\A(?:" + regex + ")\\z")
                .build();
    }

    // A character of a value of equals that is itself, as equals reads `\` before `*` and `?`
    private static String equalsLiteral(final char c) {
        return c == '*' || c == '?'
                ? "\\" + c
                : String.valueOf(c);
    }

    public static String replaceWildcards(final String value) {
        boolean escaped = false;

        final char[] chars = value.toCharArray();
        final StringBuilder sb = new StringBuilder();
        for (int i = 0; i < chars.length; i++) {
            final char c = chars[i];
            if (escaped) {
                if (Character.isLetterOrDigit(c)) {
                    sb.append(c);
                } else {
                    // Might be a special char so escape it
                    sb.append(Pattern.quote(String.valueOf(c)));
                }
                escaped = false;
            } else if (c == '\\' && chars.length > i + 1 && (chars[i + 1] == '*' || chars[i + 1] == '?')) {
                escaped = true;
            } else if (c == '*') {
                sb.append('.');
                sb.append(c);
            } else if (c == '?') {
                sb.append('.');
            } else if (Character.isLetterOrDigit(c)) {
                sb.append(c);
            } else {
                // Might be a special char so escape it
                sb.append(Pattern.quote(String.valueOf(c)));
            }
        }
        return sb.toString();
    }

    public static boolean containsWildcard(final String value) {
        boolean escaped = false;
        final char[] chars = value.toCharArray();
        for (int i = 0; i < chars.length; i++) {
            final char c = chars[i];
            if (escaped) {
                escaped = false;
            } else if (c == '\\' && chars.length > i + 1 && (chars[i + 1] == '*' || chars[i + 1] == '?')) {
                escaped = true;
            } else if (c == '*') {
                return true;
            } else if (c == '?') {
                return true;
            }
        }
        return false;
    }

    public static String unescape(final String value) {
        boolean escaped = false;
        final char[] chars = value.toCharArray();
        final StringBuilder sb = new StringBuilder(chars.length);
        for (int i = 0; i < chars.length; i++) {
            final char c = chars[i];
            if (escaped) {
                sb.append(c);
                escaped = false;
            } else if (c == '\\' && chars.length > i + 1 && (chars[i + 1] == '*' || chars[i + 1] == '?')) {
                escaped = true;
            } else {
                sb.append(c);
            }
        }
        return sb.toString();
    }

    private static String[] loadDictionary(final WordListProvider wordListProvider,
                                           final String name) {
        // Try by UUID
        final Optional<DocRef> optionalDocRef = wordListProvider.findByUuid(name);
        final DocRef docRef;
        if (optionalDocRef.isEmpty()) {
            LOGGER.debug(() -> "Unable to load dictionary by UUID '" + name + "'");

            // Try and load a dictionary with the supplied name.
            final List<DocRef> list = wordListProvider.findByName(name);

            if (list == null || list.isEmpty()) {
                final String message = "Dictionary not found with name '" + name
                                       + "'. You might not have permission to access this dictionary";
                LOGGER.debug(() -> message);
                throw new MatchException(message);

            } else {
                if (list.size() > 1) {
                    LOGGER.debug(() -> "Multiple dictionaries found with name '" + name
                                       + "' - using the first one that was created");
                }

                docRef = list.getFirst();
            }
        } else {
            docRef = optionalDocRef.get();
        }

        if (docRef == null) {
            throw new MatchException("Unable to find dictionary " + name);

        } else {
            return wordListProvider.getWords(docRef);
        }
    }

    // A value of a condition as true, false, null or an error: anything else is an error, as a condition is a
    // boolean.
    // A term of has that the source finds by its own test, or empty for one that has's own words decide.
    private <T> Optional<ScoringPredicate<T>> ownHasPredicate(final ExpressionTerm term,
                                                              final ValueFunctionFactories<T> valueFunctionFactories) {
        if (hasTests == null || !TypedTerms.isHas(term.getCondition())) {
            return Optional.empty();
        }
        final Predicate<String> test = hasTests.apply(term);
        if (test == null) {
            return Optional.empty();
        }
        final ValueFunctionFactory<T> valueFunctionFactory = valueFunctionFactories.get(term.getField().trim());
        if (valueFunctionFactory == null) {
            throw new MatchException("Field not found: " + term.getField().trim());
        }
        return Optional.of(new OwnHas<>(term, valueFunctionFactory.createStringExtractor(), test));
    }

    private static Val truth(final Val value) {
        if (value instanceof ValBoolean || value.type().isNull() || value.type().isError()) {
            return value;
        }
        return ValErr.create("A condition must be true or false, not " + value.type());
    }

    private static boolean isTrue(final Val value) {
        return value instanceof ValBoolean && Boolean.TRUE.equals(value.toBoolean());
    }

    private static <T> ScoringPredicate<T> matchAll() {
        return ScoringPredicate.matchAll();
    }

    private static <T> ScoringPredicate<T> matchNone() {
        return ScoringPredicate.matchNone();
    }

    private static <T> Optional<ScoringPredicate<T>> ifValue(final ExpressionTerm term,
                                                             final Supplier<ScoringPredicate<T>> supplier) {
        if (term.getValue() == null) {
            return Optional.empty();
        }
        return Optional.of(supplier.get());
    }


    // --------------------------------------------------------------------------------


    private static class MatchException extends RuntimeException {

        MatchException(final String message) {
            super(message);
        }
    }


    // --------------------------------------------------------------------------------


    public interface ValueFunctionFactories<T> {

        ValueFunctionFactory<T> get(String fieldName);
    }


    // --------------------------------------------------------------------------------


    /// Gives the values of a field that has several, such as the tags of a document, which a term matches where it
    /// matches any of them.
    ///
    /// @param <T> The type of the things that have the field.
    public interface MultiValueFunctionFactory<T> extends ValueFunctionFactory<T> {

        /// Gets what gives the values of a thing.
        ///
        /// @return Gives the values, which are none rather than null.
        Function<T, Collection<String>> createValuesExtractor();
    }


    // --------------------------------------------------------------------------------


    public interface ValueFunctionFactory<T> {

        Function<T, Boolean> createNullCheck();

        Function<T, String> createStringExtractor();

        Function<T, Long> createDateExtractor();

        Function<T, Double> createNumberExtractor();

        /// Gets what reads values as durations, if that is how they are shown.
        ///
        /// @return Gives the milliseconds of a value, or null if it is not a duration. Empty if the values are not
        ///         shown as durations.
        default Optional<Function<T, Long>> createDurationExtractor() {
            return Optional.empty();
        }

        FieldType getFieldType();

        /// Gets what reads the value of a row as the expressions of StroomQL have it, for a condition that is
        /// worked out for each row. By default it is read by the type of the field, as the other extractors read it.
        ///
        /// @return Gives the value, which is [ValNull] if there is none.
        default Function<T, Val> createValExtractor() {
            final Function<T, Boolean> nullCheck = createNullCheck();
            final Optional<Function<T, Long>> durationExtractor = createDurationExtractor();
            final FieldType fieldType = getFieldType();
            final Function<T, Val> extractor;
            if (durationExtractor.isPresent()) {
                final Function<T, Long> durations = durationExtractor.get();
                extractor = t -> NullSafe.getOrElse(durations.apply(t), ValDuration::create, ValNull.INSTANCE);
            } else if (FieldType.DATE.equals(fieldType)) {
                final Function<T, Long> dates = createDateExtractor();
                extractor = t -> NullSafe.getOrElse(dates.apply(t), ValDateTime::create, ValNull.INSTANCE);
            } else if (FieldType.ID.equals(fieldType)
                       || FieldType.INTEGER.equals(fieldType)
                       || FieldType.LONG.equals(fieldType)) {
                final Function<T, String> strings = createStringExtractor();
                final Function<T, Double> numbers = createNumberExtractor();
                extractor = t -> {
                    // Read as written, as a double can't hold every long.
                    final String text = strings.apply(t);
                    try {
                        return text == null
                                ? ValNull.INSTANCE
                                : ValLong.create(Long.parseLong(text.trim()));
                    } catch (final NumberFormatException e) {
                        return NullSafe.getOrElse(numbers.apply(t), ValDouble::create, ValNull.INSTANCE);
                    }
                };
            } else if (FieldValueReader.reads(fieldType)) {
                // The types that fields were given in stage 4 are read by the one reader of each.
                final Function<T, String> strings = createStringExtractor();
                extractor = t -> Objects.requireNonNullElse(FieldValueReader.read(fieldType, strings.apply(t)),
                        ValNull.INSTANCE);
            } else if (fieldType != null && fieldType.isNumeric()) {
                final Function<T, Double> numbers = createNumberExtractor();
                extractor = t -> NullSafe.getOrElse(numbers.apply(t), ValDouble::create, ValNull.INSTANCE);
            } else if (FieldType.BOOLEAN.equals(fieldType)) {
                // Text that can't be read as a boolean is null, and not false.
                final Function<T, String> strings = createStringExtractor();
                extractor = t -> NullSafe.getOrElse(TextReader.readBoolean(strings.apply(t)),
                        ValBoolean::create, ValNull.INSTANCE);
            } else {
                final Function<T, String> strings = createStringExtractor();
                extractor = t -> NullSafe.getOrElse(strings.apply(t), ValString::create, ValNull.INSTANCE);
            }
            return t -> Boolean.TRUE.equals(nullCheck.apply(t))
                    ? ValNull.INSTANCE
                    : extractor.apply(t);
        }
    }


    // --------------------------------------------------------------------------------


    private static class AndPredicate<T> implements ScoringPredicate<T> {

        private final List<ScoringPredicate<T>> subPredicates;

        public AndPredicate(final List<ScoringPredicate<T>> subPredicates) {
            this.subPredicates = subPredicates;
        }

        private static <T> Optional<ScoringPredicate<T>> create(final List<ScoringPredicate<T>> subPredicates) {
            return Optional.of(new AndPredicate<>(subPredicates));
        }

        @Override
        public boolean test(final T values) {
            return isTrue(evaluate(values));
        }

        // Once a part is false the result is decided, but a later part that can be an error is still worked out,
        // so that the error is reported. An error comes first, then false, then null.
        @Override
        public Val evaluate(final T t) {
            Val error = null;
            boolean anyFalse = false;
            boolean anyNull = false;
            for (final ScoringPredicate<T> predicate : subPredicates) {
                if (anyFalse && !predicate.canBeNullOrError()) {
                    continue;
                }
                final Val value = truth(predicate.evaluate(t));
                if (value.type().isError()) {
                    if (error == null) {
                        error = value;
                    }
                } else if (value.type().isNull()) {
                    anyNull = true;
                } else if (!isTrue(value)) {
                    anyFalse = true;
                }
            }
            if (error != null) {
                return error;
            } else if (anyFalse) {
                return FALSE;
            }
            return anyNull
                    ? ValNull.INSTANCE
                    : TRUE;
        }

        @Override
        public boolean canBeNullOrError() {
            return subPredicates.stream().anyMatch(ScoringPredicate::canBeNullOrError);
        }

        @Override
        public Score score(final T t) {
            // Get the best score.
            Score currentScore = null;
            for (final ScoringPredicate<T> valuesPredicate : subPredicates) {
                final Score score = valuesPredicate.score(t);
                // If we get no match then return early.
                if (!score.matches) {
                    return score;
                }
                if (currentScore != null) {
                    if (SCORE_COMPARATOR.compare(currentScore, score) < 0) {
                        currentScore = score;
                    }
                } else {
                    currentScore = score;
                }
            }
            return currentScore;
        }
    }


    // --------------------------------------------------------------------------------


    private static class OrPredicate<T> implements ScoringPredicate<T> {

        private final List<ScoringPredicate<T>> subPredicates;

        public OrPredicate(final List<ScoringPredicate<T>> subPredicates) {
            this.subPredicates = subPredicates;
        }

        private static <T> Optional<ScoringPredicate<T>> create(final List<ScoringPredicate<T>> subPredicates) {
            return Optional.of(new OrPredicate<>(subPredicates));
        }

        @Override
        public boolean test(final T t) {
            return isTrue(evaluate(t));
        }

        // Once a part is true the result is decided, but a later part that can be an error is still worked out,
        // so that the error is reported. An error comes first, then true, then null.
        @Override
        public Val evaluate(final T t) {
            Val error = null;
            boolean anyTrue = false;
            boolean anyNull = false;
            for (final ScoringPredicate<T> predicate : subPredicates) {
                if (anyTrue && !predicate.canBeNullOrError()) {
                    continue;
                }
                final Val value = truth(predicate.evaluate(t));
                if (value.type().isError()) {
                    if (error == null) {
                        error = value;
                    }
                } else if (value.type().isNull()) {
                    anyNull = true;
                } else if (isTrue(value)) {
                    anyTrue = true;
                }
            }
            if (error != null) {
                return error;
            } else if (anyTrue) {
                return TRUE;
            }
            return anyNull
                    ? ValNull.INSTANCE
                    : FALSE;
        }

        @Override
        public boolean canBeNullOrError() {
            return subPredicates.stream().anyMatch(ScoringPredicate::canBeNullOrError);
        }

        @Override
        public Score score(final T t) {
            // Get the best score.
            Score currentScore = null;
            for (final ScoringPredicate<T> valuesPredicate : subPredicates) {
                final Score score = valuesPredicate.score(t);
                if (score.matches) {
                    if (currentScore != null) {
                        if (SCORE_COMPARATOR.compare(currentScore, score) < 0) {
                            currentScore = score;
                        }
                    } else {
                        currentScore = score;
                    }
                }
            }
            return currentScore == null
                    ? Score.NONE
                    : currentScore;
        }
    }


    // --------------------------------------------------------------------------------


    private static class NotPredicate<T> implements ScoringPredicate<T> {

        private final ScoringPredicate<T> subPredicate;

        public NotPredicate(final ScoringPredicate<T> subPredicate) {
            this.subPredicate = subPredicate;
        }

        private static <T> Optional<ScoringPredicate<T>> create(final ScoringPredicate<T> subPredicate) {
            return Optional.of(new NotPredicate<>(subPredicate));
        }

        private static <T> Optional<ScoringPredicate<T>> create(final Optional<ScoringPredicate<T>> subPredicate) {
            return subPredicate.map(NotPredicate::new);
        }

        @Override
        public boolean test(final T values) {
            return isTrue(evaluate(values));
        }

        // Not of null is null, and of an error the error, so neither keeps a row.
        @Override
        public Val evaluate(final T t) {
            final Val value = truth(subPredicate.evaluate(t));
            if (!(value instanceof ValBoolean)) {
                return value;
            }
            return isTrue(value)
                    ? FALSE
                    : TRUE;
        }

        @Override
        public boolean canBeNullOrError() {
            return subPredicate.canBeNullOrError();
        }

        @Override
        public Score score(final T t) {
            // Invert the score.
            final Score score = subPredicate.score(t);
            return new Score(
                    !score.matches,
                    Integer.MAX_VALUE - score.length,
                    Integer.MAX_VALUE - score.index);
        }
    }


    // --------------------------------------------------------------------------------


    /// A condition item, worked out for each row from the values of the fields that it uses.
    private static class ConditionPredicate<T> implements ScoringPredicate<T> {

        private final ConditionEvaluator evaluator;
        private final List<Function<T, Val>> extractors;

        private ConditionPredicate(final ConditionEvaluator evaluator, final List<Function<T, Val>> extractors) {
            this.evaluator = evaluator;
            this.extractors = extractors;
        }

        private static <T> Optional<ScoringPredicate<T>> create(
                final ExpressionCondition condition,
                final ValueFunctionFactories<T> valueFunctionFactories,
                final DateTimeSettings dateTimeSettings) {
            final ConditionEvaluator evaluator;
            try {
                evaluator = ConditionEvaluator.create(condition, dateTimeSettings);
            } catch (final IllegalArgumentException e) {
                throw new MatchException(e.getMessage());
            }
            final List<Function<T, Val>> extractors = new ArrayList<>(evaluator.getFields().size());
            for (final String field : evaluator.getFields()) {
                final ValueFunctionFactory<T> valueFunctionFactory = valueFunctionFactories.get(field);
                if (valueFunctionFactory == null) {
                    throw new MatchException("Field not found: " + field);
                }
                extractors.add(valueFunctionFactory.createValExtractor());
            }
            return Optional.of(new ConditionPredicate<>(evaluator, extractors));
        }

        @Override
        public boolean test(final T t) {
            return isTrue(evaluate(t));
        }

        @Override
        public boolean canBeNullOrError() {
            return true;
        }

        @Override
        public Val evaluate(final T t) {
            final Val[] values = new Val[extractors.size()];
            for (int i = 0; i < values.length; i++) {
                values[i] = extractors.get(i).apply(t);
            }
            return evaluator.evaluate(values);
        }

        @Override
        public Score score(final T t) {
            return test(t)
                    ? Score.MATCH
                    : Score.NONE;
        }

        @Override
        public String toString() {
            return evaluator.toString();
        }
    }


    // --------------------------------------------------------------------------------


    /// The whole tree, which tells of each row that it leaves out because the tree was an error for it.
    private static class ReportingPredicate<T> implements Predicate<T> {

        private final ScoringPredicate<T> predicate;
        private final ConditionErrors errors;

        private ReportingPredicate(final ScoringPredicate<T> predicate, final ConditionErrors errors) {
            this.predicate = predicate;
            this.errors = errors;
        }

        @Override
        public boolean test(final T t) {
            final Val value = truth(predicate.evaluate(t));
            if (value instanceof final ValErr error) {
                errors.add(error.getMessage());
                return false;
            }
            return isTrue(value);
        }

        @Override
        public String toString() {
            return predicate.toString();
        }
    }


    // --------------------------------------------------------------------------------


    private abstract static class ExpressionTermPredicate<T> implements ScoringPredicate<T> {

        final ExpressionTerm term;

        private ExpressionTermPredicate(final ExpressionTerm term) {
            this.term = term;
        }

        @Override
        public String toString() {
            return term.toString();
        }

        @Override
        public Score score(final T t) {
            return test(t)
                    ? Score.MATCH
                    : Score.NONE;
        }
    }


    // --------------------------------------------------------------------------------


    private static class IsNullPredicate<T> extends ExpressionTermPredicate<T> {

        private final Function<T, Boolean> nullCheckFunction;

        private IsNullPredicate(final ExpressionTerm term,
                                final Function<T, Boolean> nullCheckFunction) {
            super(term);
            this.nullCheckFunction = nullCheckFunction;
        }

        private static <T> Optional<ScoringPredicate<T>> create(final ExpressionTerm term,
                                                                final Function<T, Boolean> nullCheckFunction) {
            return Optional.of(new IsNullPredicate<>(term, nullCheckFunction));
        }

        @Override
        public boolean test(final T values) {
            return nullCheckFunction.apply(values);
        }
    }


    // --------------------------------------------------------------------------------


    private static class DurationPredicate<T> extends ExpressionTermPredicate<T> {

        private final Function<T, Long> extractionFunction;
        private final LongPredicate predicate;

        private DurationPredicate(final ExpressionTerm term,
                                  final Function<T, Long> extractionFunction,
                                  final LongPredicate predicate) {
            super(term);
            this.extractionFunction = extractionFunction;
            this.predicate = predicate;
        }

        private static <T> Optional<ScoringPredicate<T>> create(final ExpressionTerm term,
                                                                final Function<T, Long> extractionFunction,
                                                                final BiPredicate<Long, Long> comparison) {
            return ifValue(term, () -> {
                final long duration = getTermDuration(term, term.getValue());
                return new DurationPredicate<>(term, extractionFunction, val -> comparison.test(val, duration));
            });
        }

        private static <T> Optional<ScoringPredicate<T>> createBetween(final ExpressionTerm term,
                                                                       final Function<T, Long> extractionFunction) {
            return ifValue(term, () -> {
                final String[] values = term.getValue().split(DELIMITER);
                if (values.length != 2) {
                    throw new MatchException("2 durations needed for between query");
                }
                final long from = getTermDuration(term, values[0].trim());
                final long to = getTermDuration(term, values[1].trim());
                if (from >= to) {
                    throw new MatchException("From duration must be lower than to duration");
                }
                return new DurationPredicate<>(term, extractionFunction, val -> val >= from && val <= to);
            });
        }

        @Override
        public boolean test(final T values) {
            final Long val = extractionFunction.apply(values);
            return val != null && predicate.test(val);
        }
    }


    // --------------------------------------------------------------------------------


    // Matches any of some durations and text. A value is only read as a duration once, as that is slow for text.
    private static class DurationIn<T> extends ExpressionTermPredicate<T> {

        private final Function<T, Long> durationExtractor;
        private final Function<T, String> stringExtractor;
        private final Set<Long> durations = new HashSet<>();
        private final Set<String> texts = new HashSet<>();

        private DurationIn(final ExpressionTerm term,
                           final Function<T, Long> durationExtractor,
                           final Function<T, String> stringExtractor,
                           final String[] values) {
            super(term);
            this.durationExtractor = durationExtractor;
            this.stringExtractor = stringExtractor;
            for (final String value : values) {
                final Long duration = readTermDuration(term, value);
                if (duration != null) {
                    durations.add(duration);
                } else {
                    texts.add(value);
                }
            }
        }

        private static <T> Optional<ScoringPredicate<T>> create(final ExpressionTerm term,
                                                                final ValueFunctionFactory<T> valueFunctionFactory,
                                                                final Function<T, Long> durationExtractor,
                                                                final String[] values) {
            return Optional.of(new DurationIn<>(
                    term, durationExtractor, valueFunctionFactory.createStringExtractor(), values));
        }

        @Override
        public boolean test(final T values) {
            final Long duration = durationExtractor.apply(values);
            return duration != null
                    ? durations.contains(duration)
                    : texts.contains(stringExtractor.apply(values));
        }
    }


    // --------------------------------------------------------------------------------


    private abstract static class NumericExpressionTermPredicate<T> extends ExpressionTermPredicate<T> {

        final Double termNum;
        final Function<T, Double> extractionFunction;

        private NumericExpressionTermPredicate(final ExpressionTerm term,
                                               final Function<T, Double> extractionFunction) {
            super(term);
            termNum = getTermNumber(term, term.getValue());
            this.extractionFunction = extractionFunction;
        }
    }


    // --------------------------------------------------------------------------------


    private static class NumericEquals<T> extends NumericExpressionTermPredicate<T> {

        private NumericEquals(final ExpressionTerm term,
                              final Function<T, Double> extractionFunction) {
            super(term, extractionFunction);
        }

        private static <T> Optional<ScoringPredicate<T>> create(final ExpressionTerm term,
                                                                final Function<T, Double> extractionFunction) {
            return ifValue(term, () -> new NumericEquals<>(term, extractionFunction));
        }

        @Override
        public boolean test(final T values) {
            try {
                final Double val = extractionFunction.apply(values);
                return Objects.equals(val, termNum);
            } catch (final RuntimeException e) {
                return false;
            }
        }
    }


    // --------------------------------------------------------------------------------


    private static class NumericGreaterThan<T> extends NumericExpressionTermPredicate<T> {

        private NumericGreaterThan(final ExpressionTerm term,
                                   final Function<T, Double> extractionFunction) {
            super(term, extractionFunction);
        }

        private static <T> Optional<ScoringPredicate<T>> create(final ExpressionTerm term,
                                                                final Function<T, Double> extractionFunction) {
            return ifValue(term, () -> new NumericGreaterThan<>(term, extractionFunction));
        }

        @Override
        public boolean test(final T values) {
            final Double val = extractionFunction.apply(values);
            final int compVal = CompareUtil.compareDouble(val, termNum);
            return compVal > 0;
        }
    }


    // --------------------------------------------------------------------------------


    private static class NumericGreaterThanOrEqualTo<T> extends NumericExpressionTermPredicate<T> {

        private NumericGreaterThanOrEqualTo(final ExpressionTerm term,
                                            final Function<T, Double> extractionFunction) {
            super(term, extractionFunction);
        }

        private static <T> Optional<ScoringPredicate<T>> create(final ExpressionTerm term,
                                                                final Function<T, Double> extractionFunction) {
            return ifValue(term, () -> new NumericGreaterThanOrEqualTo<>(term, extractionFunction));
        }

        @Override
        public boolean test(final T values) {
            final Double val = extractionFunction.apply(values);
            final int compVal = CompareUtil.compareDouble(val, termNum);
            return compVal >= 0;
        }
    }


    // --------------------------------------------------------------------------------


    private static class NumericLessThan<T> extends NumericExpressionTermPredicate<T> {

        private NumericLessThan(final ExpressionTerm term,
                                final Function<T, Double> extractionFunction) {
            super(term, extractionFunction);
        }

        private static <T> Optional<ScoringPredicate<T>> create(final ExpressionTerm term,
                                                                final Function<T, Double> extractionFunction) {
            return ifValue(term, () -> new NumericLessThan<>(term, extractionFunction));
        }

        @Override
        public boolean test(final T values) {
            final Double val = extractionFunction.apply(values);
            final int compVal = CompareUtil.compareDouble(val, termNum);
            return compVal < 0;
        }
    }


    // --------------------------------------------------------------------------------


    private static class NumericLessThanOrEqualTo<T> extends NumericExpressionTermPredicate<T> {

        private NumericLessThanOrEqualTo(final ExpressionTerm term,
                                         final Function<T, Double> extractionFunction) {
            super(term, extractionFunction);
        }

        private static <T> Optional<ScoringPredicate<T>> create(final ExpressionTerm term,
                                                                final Function<T, Double> extractionFunction) {
            return ifValue(term, () -> new NumericLessThanOrEqualTo<>(term, extractionFunction));
        }

        @Override
        public boolean test(final T values) {
            final Double val = extractionFunction.apply(values);
            final int compVal = CompareUtil.compareDouble(val, termNum);
            return compVal <= 0;
        }
    }


    // --------------------------------------------------------------------------------


    private static class NumericBetween<T> extends ExpressionTermPredicate<T> {

        private final Double[] between;
        private final Function<T, Double> extractionFunction;

        private NumericBetween(final ExpressionTerm term,
                               final Function<T, Double> extractionFunction,
                               final Double[] between) {
            super(term);
            this.between = between;
            this.extractionFunction = extractionFunction;
        }

        private static <T> Optional<ScoringPredicate<T>> create(final ExpressionTerm term,
                                                                final Function<T, Double> extractionFunction) {
            return ifValue(term, () -> {
                final Double[] between = getTermNumbers(term, term.getValue());
                if (between.length != 2) {
                    throw new MatchException("2 numbers needed for between query");
                }
                if (CompareUtil.compareDouble(between[0], between[1]) >= 0) {
                    throw new MatchException("From number must be lower than to number");
                }
                return new NumericBetween<>(term, extractionFunction, between);
            });
        }

        @Override
        public boolean test(final T values) {
            final Double val = extractionFunction.apply(values);
            return CompareUtil.compareDouble(val, between[0]) >= 0
                   && CompareUtil.compareDouble(val, between[1]) <= 0;
        }
    }


    // --------------------------------------------------------------------------------


    private static class NumericIn<T> extends ExpressionTermPredicate<T> {

        private final Double[] in;
        private final Function<T, Double> extractionFunction;

        private NumericIn(final ExpressionTerm term,
                          final Function<T, Double> extractionFunction,
                          final Double[] in) {
            super(term);
            this.in = in;
            this.extractionFunction = extractionFunction;
        }

        private static <T> Optional<ScoringPredicate<T>> create(final ExpressionTerm term,
                                                                final Function<T, Double> extractionFunction) {
            final Double[] in = getTermNumbers(term, term.getValue());
            // If there are no terms then always a false match.
            if (in.length == 0) {
                return Optional.of(matchNone());
            }
            return Optional.of(new NumericIn<>(term, extractionFunction, in));
        }

        @Override
        public boolean test(final T values) {
            final Double val = extractionFunction.apply(values);
            for (final Double n : in) {
                if (Objects.equals(n, val)) {
                    return true;
                }
            }
            return false;
        }
    }


    // --------------------------------------------------------------------------------


    private static class NumericInDictionary<T> extends ExpressionTermPredicate<T> {

        private final Function<T, Double> extractionFunction;
        private final Set<Double> in;

        private NumericInDictionary(final ExpressionTerm term,
                                    final Function<T, Double> extractionFunction,
                                    final Set<Double> in) {
            super(term);
            this.extractionFunction = extractionFunction;
            this.in = in;
        }

        private static <T> Optional<ScoringPredicate<T>> create(final ExpressionTerm term,
                                                                final Function<T, Double> extractionFunction,
                                                                final WordListProvider wordListProvider) {
            final String[] words;
            if (term.getDocRef() != null) {
                words = wordListProvider.getWords(term.getDocRef());
            } else {
                words = loadDictionary(wordListProvider, term.getValue());
            }
            if (words.length == 0) {
                return Optional.of(matchNone());
            }

            final Set<Double> in = Arrays.stream(words)
                    .filter(NullSafe::isNonBlankString)
                    .map(word -> getTermNumber(term, word))
                    .collect(Collectors.toSet());
            return Optional.of(new NumericInDictionary<>(term, extractionFunction, in));
        }

        @Override
        public boolean test(final T values) {
            final Double val = extractionFunction.apply(values);
            return in.contains(val);
        }
    }


    // --------------------------------------------------------------------------------


    // Finds a row whose key is in any of the ranges of a term, or, if the term is negated, in none of them, as a row
    // with no value is.
    private static class KeyTermPredicate<T, K> extends ExpressionTermPredicate<T> {

        private final TermKeys<K> termKeys;
        private final Comparator<K> comparator;
        private final Function<T, K> keyExtractor;

        private KeyTermPredicate(final ExpressionTerm term,
                                 final TermKeys<K> termKeys,
                                 final Comparator<K> comparator,
                                 final Function<T, K> keyExtractor) {
            super(term);
            this.termKeys = termKeys;
            this.comparator = comparator;
            this.keyExtractor = keyExtractor;
        }

        @Override
        public boolean test(final T values) {
            final K key = keyExtractor.apply(values);
            final boolean inRanges = key != null && termKeys.ranges()
                    .stream()
                    .anyMatch(range -> (range.lower() == null || comparator.compare(key, range.lower()) >= 0)
                                       && (range.upper() == null || comparator.compare(key, range.upper()) <= 0));
            return termKeys.negated() != inRanges;
        }
    }


    // --------------------------------------------------------------------------------


    private abstract static class DateExpressionTermPredicate<T> extends ExpressionTermPredicate<T> {

        final Long termNum;
        final Function<T, Long> extractionFunction;

        private DateExpressionTermPredicate(final ExpressionTerm term,
                                            final Function<T, Long> extractionFunction,
                                            final DateTimeSettings dateTimeSettings) {
            super(term);
            termNum = getTermDate(term, term.getValue(), dateTimeSettings);
            this.extractionFunction = extractionFunction;
        }
    }

    private static class DateEquals<T> extends DateExpressionTermPredicate<T> {

        private DateEquals(final ExpressionTerm term,
                           final Function<T, Long> extractionFunction,
                           final DateTimeSettings dateTimeSettings) {
            super(term, extractionFunction, dateTimeSettings);
        }

        private static <T> Optional<ScoringPredicate<T>> create(final ExpressionTerm term,
                                                                final Function<T, Long> extractionFunction,
                                                                final DateTimeSettings dateTimeSettings) {
            return ifValue(term, () -> new DateEquals<>(term, extractionFunction, dateTimeSettings));
        }

        @Override
        public boolean test(final T values) {
            final Long val = extractionFunction.apply(values);
            return Objects.equals(val, termNum);
        }
    }

    private static class DateGreaterThan<T> extends DateExpressionTermPredicate<T> {

        private DateGreaterThan(final ExpressionTerm term,
                                final Function<T, Long> extractionFunction,
                                final DateTimeSettings dateTimeSettings) {
            super(term, extractionFunction, dateTimeSettings);
        }

        private static <T> Optional<ScoringPredicate<T>> create(final ExpressionTerm term,
                                                                final Function<T, Long> extractionFunction,
                                                                final DateTimeSettings dateTimeSettings) {
            return ifValue(term, () -> new DateGreaterThan<>(term, extractionFunction, dateTimeSettings));
        }

        @Override
        public boolean test(final T values) {
            final Long val = extractionFunction.apply(values);
            return CompareUtil.compareLong(val, termNum) > 0;
        }
    }


    // --------------------------------------------------------------------------------


    private static class DateGreaterThanOrEqualTo<T> extends DateExpressionTermPredicate<T> {

        private DateGreaterThanOrEqualTo(final ExpressionTerm term,
                                         final Function<T, Long> extractionFunction,
                                         final DateTimeSettings dateTimeSettings) {
            super(term, extractionFunction, dateTimeSettings);
        }

        private static <T> Optional<ScoringPredicate<T>> create(final ExpressionTerm term,
                                                                final Function<T, Long> extractionFunction,
                                                                final DateTimeSettings dateTimeSettings) {
            return ifValue(term, () -> new DateGreaterThanOrEqualTo<>(term, extractionFunction, dateTimeSettings));
        }

        @Override
        public boolean test(final T values) {
            final Long val = extractionFunction.apply(values);
            return CompareUtil.compareLong(val, termNum) >= 0;
        }
    }


    // --------------------------------------------------------------------------------


    private static class DateLessThan<T> extends DateExpressionTermPredicate<T> {

        private DateLessThan(final ExpressionTerm term,
                             final Function<T, Long> extractionFunction,
                             final DateTimeSettings dateTimeSettings) {
            super(term, extractionFunction, dateTimeSettings);
        }

        private static <T> Optional<ScoringPredicate<T>> create(final ExpressionTerm term,
                                                                final Function<T, Long> extractionFunction,
                                                                final DateTimeSettings dateTimeSettings) {
            return ifValue(term, () -> new DateLessThan<>(term, extractionFunction, dateTimeSettings));
        }

        @Override
        public boolean test(final T values) {
            final Long val = extractionFunction.apply(values);
            return CompareUtil.compareLong(val, termNum) < 0;
        }
    }


    // --------------------------------------------------------------------------------


    private static class DateLessThanOrEqualTo<T> extends DateExpressionTermPredicate<T> {

        private DateLessThanOrEqualTo(final ExpressionTerm term,
                                      final Function<T, Long> extractionFunction,
                                      final DateTimeSettings dateTimeSettings) {
            super(term, extractionFunction, dateTimeSettings);
        }

        private static <T> Optional<ScoringPredicate<T>> create(final ExpressionTerm term,
                                                                final Function<T, Long> extractionFunction,
                                                                final DateTimeSettings dateTimeSettings) {
            return ifValue(term, () -> new DateLessThanOrEqualTo<>(term, extractionFunction, dateTimeSettings));
        }

        @Override
        public boolean test(final T values) {
            final Long val = extractionFunction.apply(values);
            return CompareUtil.compareLong(val, termNum) <= 0;
        }
    }


    // --------------------------------------------------------------------------------


    private static class DateBetween<T> extends ExpressionTermPredicate<T> {

        private final Function<T, Long> extractionFunction;
        private final long[] between;

        private DateBetween(final ExpressionTerm term,
                            final Function<T, Long> extractionFunction,
                            final long[] between) {
            super(term);
            this.extractionFunction = extractionFunction;
            this.between = between;
        }

        private static <T> Optional<ScoringPredicate<T>> create(final ExpressionTerm term,
                                                                final Function<T, Long> extractionFunction,
                                                                final DateTimeSettings dateTimeSettings) {
            return ifValue(term, () -> {
                final long[] between = getTermDates(term, term.getValue(), dateTimeSettings);
                if (between.length != 2) {
                    throw new MatchException("2 numbers needed for between query");
                }
                if (CompareUtil.compareLong(between[0], between[1]) >= 0) {
                    throw new MatchException("From number must be lower than to number");
                }
                return new DateBetween<>(term, extractionFunction, between);
            });
        }

        @Override
        public boolean test(final T values) {
            final Long val = extractionFunction.apply(values);
            return CompareUtil.compareLong(val, between[0]) >= 0
                   && CompareUtil.compareLong(val, between[1]) <= 0;
        }
    }


    // --------------------------------------------------------------------------------


    private static class DateIn<T> extends ExpressionTermPredicate<T> {

        private final Function<T, Long> extractionFunction;
        private final long[] in;

        private DateIn(final ExpressionTerm term,
                       final Function<T, Long> extractionFunction,
                       final long[] in) {
            super(term);
            this.extractionFunction = extractionFunction;
            this.in = in;
        }

        private static <T> Optional<ScoringPredicate<T>> create(final ExpressionTerm term,
                                                                final Function<T, Long> extractionFunction,
                                                                final DateTimeSettings dateTimeSettings) {
            final long[] in = getTermDates(term, term.getValue(), dateTimeSettings);
            // If there are no terms then always a false match.
            if (in.length == 0) {
                return Optional.of(matchNone());
            }
            return Optional.of(new DateIn<>(term, extractionFunction, in));
        }

        @Override
        public boolean test(final T values) {
            final Long val = extractionFunction.apply(values);
            for (final long n : in) {
                if (Objects.equals(n, val)) {
                    return true;
                }
            }
            return false;
        }
    }


    // --------------------------------------------------------------------------------


    private static class DateInDictionary<T> extends ExpressionTermPredicate<T> {

        private final Function<T, Long> extractionFunction;
        private final Set<Long> in;

        private DateInDictionary(final ExpressionTerm term,
                                 final Function<T, Long> extractionFunction,
                                 final Set<Long> in) {
            super(term);
            this.extractionFunction = extractionFunction;
            this.in = in;
        }

        private static <T> Optional<ScoringPredicate<T>> create(final ExpressionTerm term,
                                                                final Function<T, Long> extractionFunction,
                                                                final DateTimeSettings dateTimeSettings,
                                                                final WordListProvider wordListProvider) {
            final String[] words;
            if (term.getDocRef() != null) {
                words = wordListProvider.getWords(term.getDocRef());
            } else {
                words = loadDictionary(wordListProvider, term.getValue());
            }
            if (words.length == 0) {
                return Optional.of(matchNone());
            }

            final Set<Long> in = Arrays.stream(words)
                    .filter(NullSafe::isNonBlankString)
                    .map(word -> getTermDate(term, word, dateTimeSettings))
                    .collect(Collectors.toSet());
            return Optional.of(new DateInDictionary<>(term, extractionFunction, in));
        }

        @Override
        public boolean test(final T values) {
            final Long val = extractionFunction.apply(values);
            return in.contains(val);
        }
    }


    // --------------------------------------------------------------------------------


    private abstract static class StringExpressionTermPredicate<T> extends ExpressionTermPredicate<T> {

        final String value;
        final Function<T, String> extractionFunction;

        private StringExpressionTermPredicate(final ExpressionTerm term,
                                              final String value,
                                              final Function<T, String> extractionFunction) {
            super(term);
            this.value = value;
            this.extractionFunction = extractionFunction;
        }
    }


    // --------------------------------------------------------------------------------


    private static class StringEquals<T> extends StringExpressionTermPredicate<T> {

        private StringEquals(final ExpressionTerm term,
                             final String value,
                             final Function<T, String> extractionFunction) {
            super(term, value, extractionFunction);
        }

        private static <T> Optional<ScoringPredicate<T>> create(final ExpressionTerm term,
                                                                final Function<T, String> extractionFunction) {
            return ifValue(term, () -> {
                // See if this is a wildcard equals.
                if (containsWildcard(term.getValue())) {
                    final String wildcardPattern = replaceWildcards(term.getValue());
                    return new StringRegex<>(term, extractionFunction,
                            Pattern.compile(wildcardPattern, Pattern.CASE_INSENSITIVE));
                }

                return new StringEquals<T>(term, unescape(term.getValue()), extractionFunction);
            });
        }

        @Override
        public boolean test(final T values) {
            return value.equalsIgnoreCase(extractionFunction.apply(values));
        }
    }


    // --------------------------------------------------------------------------------


    private static class StringEqualsCaseSensitive<T> extends StringExpressionTermPredicate<T> {

        private StringEqualsCaseSensitive(final ExpressionTerm term,
                                          final String value,
                                          final Function<T, String> extractionFunction) {
            super(term, value, extractionFunction);
        }

        private static <T> Optional<ScoringPredicate<T>> create(final ExpressionTerm term,
                                                                final Function<T, String> extractionFunction) {
            return ifValue(term, () -> {
                // See if this is a wildcard equals.
                if (containsWildcard(term.getValue())) {
                    final String wildcardPattern = replaceWildcards(term.getValue());
                    return new StringRegex<>(term, extractionFunction,
                            Pattern.compile(wildcardPattern));
                }

                return new StringEqualsCaseSensitive<T>(term, unescape(term.getValue()), extractionFunction);
            });
        }

        @Override
        public boolean test(final T values) {
            return value.equals(extractionFunction.apply(values));
        }
    }


    // --------------------------------------------------------------------------------


    private static class StringContains<T> extends ExpressionTermPredicate<T> {

        private final Function<T, String> extractionFunction;
        private final String value;

        private StringContains(final ExpressionTerm term,
                               final String value,
                               final Function<T, String> extractionFunction) {
            super(term);
            this.extractionFunction = extractionFunction;
            this.value = value;
        }

        private static <T> Optional<ScoringPredicate<T>> create(final ExpressionTerm term,
                                                                final Function<T, String> extractionFunction) {
            return ifValue(term, () -> {
                // See if this is a wildcard contains.
                if (containsWildcard(term.getValue())) {
                    final String wildcardPattern = replaceWildcards(term.getValue());
                    return new StringRegex<>(term, extractionFunction,
                            Pattern.compile(".*" + wildcardPattern + ".*", Pattern.CASE_INSENSITIVE));
                }

                return new StringContains<>(term, unescape(term.getValue()).toLowerCase(), extractionFunction);
            });
        }

        @Override
        public boolean test(final T values) {
            final String val = extractionFunction.apply(values);
            if (val == null) {
                return false;
            }
            return val.toLowerCase(Locale.ROOT).contains(value);
        }
    }


    // --------------------------------------------------------------------------------


    private static class StringContainsCaseSensitive<T> extends StringExpressionTermPredicate<T> {

        private StringContainsCaseSensitive(final ExpressionTerm term,
                                            final String value,
                                            final Function<T, String> extractionFunction) {
            super(term, value, extractionFunction);
        }

        private static <T> Optional<ScoringPredicate<T>> create(final ExpressionTerm term,
                                                                final Function<T, String> extractionFunction) {
            return ifValue(term, () -> {
                // See if this is a wildcard contains.
                if (containsWildcard(term.getValue())) {
                    final String wildcardPattern = replaceWildcards(term.getValue());
                    return new StringRegex<>(term, extractionFunction,
                            Pattern.compile(".*" + wildcardPattern + ".*"));
                }

                return new StringContainsCaseSensitive<>(term, unescape(term.getValue()), extractionFunction);
            });
        }

        @Override
        public boolean test(final T values) {
            final String val = extractionFunction.apply(values);
            if (val == null) {
                return false;
            }
            return val.contains(value);
        }
    }


    // --------------------------------------------------------------------------------


    private static class StringGreaterThan<T> extends StringExpressionTermPredicate<T> {

        private StringGreaterThan(final ExpressionTerm term,
                                  final String value,
                                  final Function<T, String> extractionFunction) {
            super(term, value, extractionFunction);
        }

        private static <T> Optional<ScoringPredicate<T>> create(final ExpressionTerm term,
                                                                final Function<T, String> extractionFunction) {
            return ifValue(term, () -> new StringGreaterThan<T>(term, term.getValue(), extractionFunction));
        }

        @Override
        public boolean test(final T values) {
            return value.compareTo(extractionFunction.apply(values)) < 0;
        }
    }


    // --------------------------------------------------------------------------------


    private static class StringGreaterThanOrEqual<T> extends StringExpressionTermPredicate<T> {

        private StringGreaterThanOrEqual(final ExpressionTerm term,
                                         final String value,
                                         final Function<T, String> extractionFunction) {
            super(term, value, extractionFunction);
        }

        private static <T> Optional<ScoringPredicate<T>> create(final ExpressionTerm term,
                                                                final Function<T, String> extractionFunction) {
            return ifValue(term, () -> new StringGreaterThanOrEqual<>(term, term.getValue(), extractionFunction));
        }

        @Override
        public boolean test(final T values) {
            return value.compareTo(extractionFunction.apply(values)) <= 0;
        }
    }


    // --------------------------------------------------------------------------------


    private static class StringLessThan<T> extends StringExpressionTermPredicate<T> {

        private StringLessThan(final ExpressionTerm term,
                               final String value,
                               final Function<T, String> extractionFunction) {
            super(term, value, extractionFunction);
        }

        private static <T> Optional<ScoringPredicate<T>> create(final ExpressionTerm term,
                                                                final Function<T, String> extractionFunction) {
            return ifValue(term, () -> new StringLessThan<T>(term, term.getValue(), extractionFunction));
        }

        @Override
        public boolean test(final T values) {
            return value.compareTo(extractionFunction.apply(values)) > 0;
        }
    }


    // --------------------------------------------------------------------------------


    private static class StringLessThanOrEqual<T> extends StringExpressionTermPredicate<T> {

        private StringLessThanOrEqual(final ExpressionTerm term,
                                      final String value,
                                      final Function<T, String> extractionFunction) {
            super(term, value, extractionFunction);
        }

        private static <T> Optional<ScoringPredicate<T>> create(final ExpressionTerm term,
                                                                final Function<T, String> extractionFunction) {
            return ifValue(term, () -> {
                return new StringLessThanOrEqual<T>(term, term.getValue(), extractionFunction);
            });
        }

        @Override
        public boolean test(final T values) {
            return value.compareTo(extractionFunction.apply(values)) >= 0;
        }
    }


    // --------------------------------------------------------------------------------


    private static class StringStartsWith<T> extends ExpressionTermPredicate<T> {

        private final Function<T, String> extractionFunction;
        private final String string;

        private StringStartsWith(final ExpressionTerm term,
                                 final Function<T, String> extractionFunction) {
            super(term);
            this.extractionFunction = extractionFunction;
            string = term.getValue().toLowerCase();
        }

        private static <T> Optional<ScoringPredicate<T>> create(final ExpressionTerm term,
                                                                final Function<T, String> extractionFunction) {
            return ifValue(term, () -> new StringStartsWith<>(term, extractionFunction));
        }

        @Override
        public boolean test(final T values) {
            final String val = extractionFunction.apply(values);
            if (val == null) {
                return false;
            }
            return val.toLowerCase(Locale.ROOT).startsWith(string);
        }
    }


    // --------------------------------------------------------------------------------


    private static class StringStartsWithCaseSensitive<T> extends StringExpressionTermPredicate<T> {

        private StringStartsWithCaseSensitive(final ExpressionTerm term,
                                              final Function<T, String> extractionFunction) {
            super(term, term.getValue(), extractionFunction);
        }

        private static <T> Optional<ScoringPredicate<T>> create(final ExpressionTerm term,
                                                                final Function<T, String> extractionFunction) {
            return ifValue(term, () -> new StringStartsWithCaseSensitive<>(term, extractionFunction));
        }

        @Override
        public boolean test(final T values) {
            final String val = extractionFunction.apply(values);
            if (val == null) {
                return false;
            }
            return val.startsWith(value);
        }
    }


    // --------------------------------------------------------------------------------


    private static class StringEndsWith<T> extends ExpressionTermPredicate<T> {

        private final Function<T, String> extractionFunction;
        private final String string;

        private StringEndsWith(final ExpressionTerm term,
                               final Function<T, String> extractionFunction) {
            super(term);
            this.extractionFunction = extractionFunction;
            string = term.getValue().toLowerCase();
        }

        private static <T> Optional<ScoringPredicate<T>> create(final ExpressionTerm term,
                                                                final Function<T, String> extractionFunction) {
            return ifValue(term, () -> new StringEndsWith<>(term, extractionFunction));
        }

        @Override
        public boolean test(final T values) {
            final String val = extractionFunction.apply(values);
            if (val == null) {
                return false;
            }
            return val.toLowerCase(Locale.ROOT).endsWith(string);
        }
    }


    // --------------------------------------------------------------------------------


    private static class StringEndsWithCaseSensitive<T> extends StringExpressionTermPredicate<T> {

        private StringEndsWithCaseSensitive(final ExpressionTerm term,
                                            final Function<T, String> extractionFunction) {
            super(term, term.getValue(), extractionFunction);
        }

        private static <T> Optional<ScoringPredicate<T>> create(final ExpressionTerm term,
                                                                final Function<T, String> extractionFunction) {
            return ifValue(term, () -> new StringEndsWithCaseSensitive<>(term, extractionFunction));
        }

        @Override
        public boolean test(final T values) {
            final String val = extractionFunction.apply(values);
            if (val == null) {
                return false;
            }
            return val.endsWith(value);
        }
    }


    // --------------------------------------------------------------------------------


    private static class StringRegex<T> extends ExpressionTermPredicate<T> {

        private final Function<T, String> extractionFunction;
        private final Pattern pattern;

        private StringRegex(final ExpressionTerm term,
                            final Function<T, String> extractionFunction,
                            final Pattern pattern) {
            super(term);
            this.extractionFunction = extractionFunction;
            this.pattern = pattern;
        }

        private static <T> Optional<ScoringPredicate<T>> create(final ExpressionTerm term,
                                                                final Function<T, String> extractionFunction) {
            return ifValue(term, () -> {
                final Pattern pattern = Pattern.compile(term.getValue(), Pattern.CASE_INSENSITIVE);
                return new StringRegex<>(term, extractionFunction, pattern);
            });
        }

        @Override
        public boolean test(final T values) {
            final String val = extractionFunction.apply(values);
            if (val == null) {
                return false;
            }
            return pattern.matcher(val).find();
        }

        @Override
        public Score score(final T t) {
            final String val = extractionFunction.apply(t);
            if (val != null) {
                final Matcher matcher = pattern.matcher(val);
                return regexScore(matcher);
            }
            return Score.NONE;
        }
    }


    // --------------------------------------------------------------------------------


    private static class StringRegexCaseSensitive<T> extends ExpressionTermPredicate<T> {

        private final Function<T, String> extractionFunction;
        private final Pattern pattern;

        private StringRegexCaseSensitive(final ExpressionTerm term,
                                         final Function<T, String> extractionFunction,
                                         final Pattern pattern) {
            super(term);
            this.extractionFunction = extractionFunction;
            this.pattern = pattern;
        }

        private static <T> Optional<ScoringPredicate<T>> create(final ExpressionTerm term,
                                                                final Function<T, String> extractionFunction) {
            return ifValue(term, () -> {
                final Pattern pattern = Pattern.compile(term.getValue());
                return new StringRegexCaseSensitive<>(term, extractionFunction, pattern);
            });
        }

        @Override
        public boolean test(final T values) {
            final String val = extractionFunction.apply(values);
            if (val == null) {
                return false;
            }
            return pattern.matcher(val).find();
        }

        @Override
        public Score score(final T t) {
            final String val = extractionFunction.apply(t);
            if (val != null) {
                final Matcher matcher = pattern.matcher(val);
                return regexScore(matcher);
            }
            return Score.NONE;
        }
    }


    // --------------------------------------------------------------------------------


    private static class StringWordBoundary<T> extends ExpressionTermPredicate<T> {

        private final Function<T, String> extractionFunction;
        private final Predicate<String> predicate;

        private StringWordBoundary(final ExpressionTerm term,
                                   final Function<T, String> extractionFunction,
                                   final Predicate<String> predicate) {
            super(term);
            this.extractionFunction = extractionFunction;
            this.predicate = predicate;
        }

        private static <T> Optional<ScoringPredicate<T>> create(final ExpressionTerm term,
                                                                final Function<T, String> extractionFunction) {
            return ifValue(term, () -> {
                final Predicate<String> predicate = StringPredicateFactory.createWordBoundaryPredicate(term.getValue());
                return new StringWordBoundary<>(term, extractionFunction, predicate);
            });
        }

        @Override
        public boolean test(final T values) {
            final String val = extractionFunction.apply(values);
            if (val == null) {
                return false;
            }
            return predicate.test(val);
        }
    }


    // --------------------------------------------------------------------------------


    // A term of has that a source finds by its own test, as an index's analyser finds words.
    private static class OwnHas<T> extends ExpressionTermPredicate<T> {

        private final Function<T, String> extractionFunction;
        private final Predicate<String> predicate;

        private OwnHas(final ExpressionTerm term,
                       final Function<T, String> extractionFunction,
                       final Predicate<String> predicate) {
            super(term);
            this.extractionFunction = extractionFunction;
            this.predicate = predicate;
        }

        @Override
        public boolean test(final T values) {
            return isTrue(evaluate(values));
        }

        // A typed term of a field with no value is null, as has of null is, so not of it doesn't keep the row.
        @Override
        public Val evaluate(final T values) {
            final String val = extractionFunction.apply(values);
            if (val == null) {
                return TypedTerms.isTyped(term)
                        ? ValNull.INSTANCE
                        : FALSE;
            }
            return ValBoolean.create(predicate.test(val));
        }

        @Override
        public boolean canBeNullOrError() {
            return TypedTerms.isTyped(term);
        }
    }


    // --------------------------------------------------------------------------------


    // The words of a pattern, as has finds them, with no options, as those are a source's own search.
    private static class StringHas<T> extends ExpressionTermPredicate<T> {

        private final Function<T, String> extractionFunction;
        private final Predicate<String> predicate;

        private StringHas(final ExpressionTerm term,
                          final Function<T, String> extractionFunction,
                          final Predicate<String> predicate) {
            super(term);
            this.extractionFunction = extractionFunction;
            this.predicate = predicate;
        }

        private static <T> Optional<ScoringPredicate<T>> create(final ExpressionTerm term,
                                                                final Function<T, String> extractionFunction,
                                                                final boolean ignoreCase) {
            if (term.getOptions() != null && !term.getOptions().isEmpty()) {
                throw new MatchException("The term '" + term + "' has options of the source's own search, which "
                                         + "only a source that searches the field itself can use");
            }
            return ifValue(term, () -> {
                final Predicate<String> predicate;
                try {
                    predicate = HasPattern.of(term.getValue()).test(ignoreCase);
                } catch (final IllegalArgumentException e) {
                    throw new MatchException("Field \"" + term.getField() + "\": " + e.getMessage());
                }
                return new StringHas<>(term, extractionFunction, predicate);
            });
        }

        @Override
        public boolean test(final T values) {
            final String val = extractionFunction.apply(values);
            return val != null && predicate.test(val);
        }
    }


    // --------------------------------------------------------------------------------


    private static class StringIn<T> extends ExpressionTermPredicate<T> {

        private final Function<T, String> extractionFunction;
        private final Set<String> in;

        private StringIn(final ExpressionTerm term,
                         final Function<T, String> extractionFunction,
                         final String[] in) {
            super(term);
            this.extractionFunction = extractionFunction;
            this.in = NullSafe.stream(in)
                    .filter(Objects::nonNull)
                    .collect(Collectors.toSet());
        }

        private static <T> Optional<ScoringPredicate<T>> create(final ExpressionTerm term,
                                                                final Function<T, String> extractionFunction) {
            // Split on commas as well as spaces, as the index data sources do, so StroomQL's
            // 'in (a, b)', held as 'a, b', matches both.
            final String[] in = Arrays.stream(IN_DELIMITERS.split(term.getValue()))
                    .filter(value -> !value.isEmpty())
                    .toArray(String[]::new);
            // If there are no terms then always a false match.
            if (in.length == 0) {
                return Optional.of(matchNone());
            }
            return Optional.of(new StringIn<>(term, extractionFunction, in));
        }

        @Override
        public boolean test(final T values) {
            final String value = extractionFunction.apply(values);
            return in.contains(value);
        }
    }


    // --------------------------------------------------------------------------------


    private static class StringInDictionary<T> extends ExpressionTermPredicate<T> {

        private final Function<T, String> extractionFunction;
        private final String[] in;

        // Not used as far as I can see
        private StringInDictionary(final ExpressionTerm term,
                                   final Function<T, String> extractionFunction,
                                   final String[] in) {
            super(term);
            this.extractionFunction = extractionFunction;
            this.in = in;
        }

        private static <T> Optional<ScoringPredicate<T>> create(final ExpressionTerm term,
                                                                final Function<T, String> extractionFunction,
                                                                final WordListProvider wordListProvider) {
            final String[] words;
            if (term.getDocRef() != null) {
                words = wordListProvider.getWords(term.getDocRef());
            } else {
                words = loadDictionary(wordListProvider, term.getValue());
            }

            // If there are no terms then always a false match.
            if (words.length == 0) {
                return Optional.of(matchNone());
            }
            // Not sure why we are creating a StringIn rather than a StringInDictionary.
            // If we are being consistent then we should probably throw an ex if the line contains
            // a space as that is the delimiter used when handling dicts in lucene searches.
            // Here we are testing against one value, so AND between parts of a line makes no sense.
            return Optional.of(new StringIn<>(term, extractionFunction, words));
        }

        @Override
        public boolean test(final T values) {
            final String value = extractionFunction.apply(values);
            for (final String n : in) {
                if (Objects.equals(n, value)) {
                    return true;
                }
            }
            return false;
        }
    }


    // --------------------------------------------------------------------------------


    private record Score(boolean matches, int length, int index) {

        private static final Score NONE = new Score(false, 0, 0);
        private static final Score MATCH = new Score(true, 0, 0);
    }


    // --------------------------------------------------------------------------------


    private interface ScoringPredicate<T> extends Predicate<T> {

        @SuppressWarnings("rawtypes")
        static final ScoringPredicate MATCH_NONE = new ScoringPredicate<>() {
            @Override
            public Score score(final Object t) {
                return Score.NONE;
            }

            @Override
            public boolean test(final Object t) {
                return false;
            }
        };
        @SuppressWarnings("rawtypes")
        static final ScoringPredicate MATCH_ALL = new ScoringPredicate<>() {
            @Override
            public Score score(final Object t) {
                return Score.MATCH;
            }

            @Override
            public boolean test(final Object t) {
                return true;
            }
        };

        Score score(T t);

        /// Works out the predicate for a row as true, false, null or an error. Only a typed term or a condition
        /// item can be null or an error; any other part is true or false.
        ///
        /// @param t The row.
        /// @return What the predicate is for the row.
        default Val evaluate(final T t) {
            return ValBoolean.create(test(t));
        }

        /// Tells whether the predicate can be null or an error for a row, as only a typed term or a condition item,
        /// or logic over one, can. One that can't needn't be worked out once the result is decided.
        ///
        /// @return True if it can.
        default boolean canBeNullOrError() {
            return false;
        }

        static <T> ScoringPredicate<T> matchAll() {
            return ScoringPredicate.MATCH_ALL;
        }

        static <T> ScoringPredicate<T> matchNone() {
            return ScoringPredicate.MATCH_NONE;
        }
    }


    // --------------------------------------------------------------------------------


    private record ScoredObject<T>(T t, Score score) {

    }


    // --------------------------------------------------------------------------------


    // A field of text that has no dates or numbers, so a term of it is worked out as text.
    private record TextOnlyFunctionFactory<T>(ValueFunctionFactory<T> text) implements ValueFunctionFactory<T> {

        @Override
        public Function<T, Boolean> createNullCheck() {
            return text.createNullCheck();
        }

        @Override
        public Function<T, String> createStringExtractor() {
            return text.createStringExtractor();
        }

        @Override
        public Function<T, Long> createDateExtractor() {
            throw new MatchException("A field of text has no dates");
        }

        @Override
        public Function<T, Double> createNumberExtractor() {
            throw new MatchException("A field of text has no numbers");
        }

        @Override
        public FieldType getFieldType() {
            return FieldType.TEXT;
        }
    }


    // --------------------------------------------------------------------------------


    // Matches a thing where a predicate of one value matches any of its values, scoring as the first that does
    private record AnyValuePredicate<T>(Function<T, Collection<String>> values,
                                        ScoringPredicate<String> predicate) implements ScoringPredicate<T> {

        @Override
        public Score score(final T t) {
            for (final String value : values.apply(t)) {
                final Score score = predicate.score(value);
                if (score.matches()) {
                    return score;
                }
            }
            return Score.NONE;
        }

        @Override
        public boolean test(final T t) {
            for (final String value : values.apply(t)) {
                if (predicate.test(value)) {
                    return true;
                }
            }
            return false;
        }
    }
}
