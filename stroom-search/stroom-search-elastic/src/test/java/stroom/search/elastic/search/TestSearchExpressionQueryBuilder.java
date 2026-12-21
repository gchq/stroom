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

package stroom.search.elastic.search;

import stroom.ai.api.AiService;
import stroom.dictionary.api.WordListProvider;
import stroom.docref.DocRef;
import stroom.openai.shared.OpenAIModelDoc;
import stroom.query.api.DateTimeSettings;
import stroom.query.api.ExpressionCondition;
import stroom.query.api.ExpressionOperator;
import stroom.query.api.ExpressionOperator.Op;
import stroom.query.api.ExpressionTerm;
import stroom.query.api.ExpressionTerm.Condition;
import stroom.query.api.datasource.DenseVectorFieldConfig;
import stroom.query.api.datasource.DenseVectorFieldConfig.VectorSimilarityFunctionType;
import stroom.query.api.datasource.FieldType;
import stroom.query.api.datasource.IndexField;
import stroom.query.common.v2.IndexSearchPlan;
import stroom.query.common.v2.MockIndexFieldCache;
import stroom.search.elastic.shared.ElasticDenseVectorSettings;
import stroom.search.elastic.shared.ElasticIndexDoc;
import stroom.search.elastic.shared.ElasticIndexField;
import stroom.search.elastic.shared.ElasticIndexFieldSettings;
import stroom.search.elastic.shared.ElasticVirtualFieldGroup;
import stroom.task.api.TaskTerminatedException;

import co.elastic.clients.elasticsearch._types.FieldValue;
import co.elastic.clients.elasticsearch._types.KnnQuery;
import co.elastic.clients.elasticsearch._types.mapping.Property.Kind;
import co.elastic.clients.elasticsearch._types.query_dsl.BoolQuery;
import co.elastic.clients.elasticsearch._types.query_dsl.FuzzyQuery;
import co.elastic.clients.elasticsearch._types.query_dsl.MatchPhraseQuery;
import co.elastic.clients.elasticsearch._types.query_dsl.MatchQuery;
import co.elastic.clients.elasticsearch._types.query_dsl.NestedQuery;
import co.elastic.clients.elasticsearch._types.query_dsl.Operator;
import co.elastic.clients.elasticsearch._types.query_dsl.Query;
import co.elastic.clients.elasticsearch._types.query_dsl.QueryStringQuery;
import co.elastic.clients.elasticsearch._types.query_dsl.ScriptScoreQuery;
import co.elastic.clients.elasticsearch._types.query_dsl.TermQuery;
import co.elastic.clients.elasticsearch._types.query_dsl.UntypedRangeQuery;
import co.elastic.clients.elasticsearch._types.query_dsl.WildcardQuery;
import co.elastic.clients.elasticsearch._types.query_dsl.ZeroTermsQuery;
import co.elastic.clients.json.JsonData;
import dev.langchain4j.data.embedding.Embedding;
import dev.langchain4j.data.segment.TextSegment;
import dev.langchain4j.model.embedding.EmbeddingModel;
import dev.langchain4j.model.output.Response;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.Mockito;
import org.mockito.invocation.InvocationOnMock;

import java.io.IOException;
import java.io.InterruptedIOException;
import java.io.UncheckedIOException;
import java.net.SocketTimeoutException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.EnumSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;
import java.util.stream.IntStream;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.entry;
import static org.assertj.core.api.Assertions.tuple;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class TestSearchExpressionQueryBuilder {

    private static final String INDEX_NAME = "test-index";

    private static final String ID_FIELD = "id";
    private static final String INTEGER_FIELD = "count";
    private static final String LONG_FIELD = "bytes";
    private static final String UNSIGNED_LONG_FIELD = "packets";
    private static final String VERSION_FIELD = "release";
    private static final String FLOAT_FIELD = "ratio";
    private static final String DOUBLE_FIELD = "score";
    private static final String DATE_FIELD = "timestamp";
    private static final String IP_FIELD = "ip";
    private static final String TEXT_FIELD = "title";
    private static final String KEYWORD_FIELD = "tag";
    private static final String BOOLEAN_FIELD = "flag";
    private static final String WILDCARD_FIELD = "pattern";
    private static final String DENSE_VECTOR_FIELD = "embedding";
    private static final String VIRTUAL_FIELD = "category";

    private static final String DATE_1 = "2021-02-17T01:23:34.000Z";
    private static final long DATE_1_MS = 1613525014000L;
    private static final String DATE_2 = "2021-02-18T01:23:34.000Z";
    private static final long DATE_2_MS = 1613611414000L;

    private static final DocRef DICTIONARY_REF = new DocRef("Dictionary", UUID.randomUUID().toString(), "dict");
    private static final DocRef MODEL_REF = new DocRef("OpenAIModel", UUID.randomUUID().toString(), "model");

    // The conditions the UI offers for each kind of Elastic field (see ConditionSet.getElastic)
    private static final Set<Condition> SCALAR_CONDITIONS = EnumSet.of(
            Condition.EQUALS,
            Condition.NOT_EQUALS,
            Condition.GREATER_THAN,
            Condition.GREATER_THAN_OR_EQUAL_TO,
            Condition.LESS_THAN,
            Condition.LESS_THAN_OR_EQUAL_TO,
            Condition.BETWEEN,
            Condition.IN,
            Condition.IN_DICTIONARY);
    // Each field, but a virtual one, finds whether it has a value by whether it exists.
    private static final Set<Condition> NULL_CONDITIONS = EnumSet.of(Condition.IS_NULL, Condition.IS_NOT_NULL);
    private static final Set<Condition> STRING_CONDITIONS = EnumSet.of(
            Condition.EQUALS,
            Condition.NOT_EQUALS,
            Condition.IN,
            Condition.IN_DICTIONARY,
            Condition.MATCHES_REGEX);
    private static final Set<Condition> BOOLEAN_CONDITIONS = EnumSet.of(
            Condition.EQUALS,
            Condition.NOT_EQUALS);

    private MockIndexFieldCache indexFieldCache;
    private WordListProvider wordListProvider;
    private AiService aiService;
    private ElasticIndexDoc indexDoc;

    @BeforeEach
    void setUp() {
        indexFieldCache = new MockIndexFieldCache();
        wordListProvider = mock(WordListProvider.class);
        aiService = mock(AiService.class);
        indexDoc = ElasticIndexDoc.builder()
                .uuid(UUID.randomUUID().toString())
                .name(INDEX_NAME)
                .build();

        addField(ID_FIELD, FieldType.ID, "long");
        addField(INTEGER_FIELD, FieldType.INTEGER, "integer");
        addField(LONG_FIELD, FieldType.LONG, "long");
        addField(UNSIGNED_LONG_FIELD, FieldType.LONG, "unsigned_long");
        addField(VERSION_FIELD, FieldType.KEYWORD, "version");
        addField(FLOAT_FIELD, FieldType.FLOAT, "float");
        addField(DOUBLE_FIELD, FieldType.DOUBLE, "double");
        addField(DATE_FIELD, FieldType.DATE, "date");
        addField(IP_FIELD, FieldType.IPV4_ADDRESS, "ip");
        addField(TEXT_FIELD, FieldType.TEXT, "text");
        addField(KEYWORD_FIELD, FieldType.KEYWORD, "keyword");
        addField(BOOLEAN_FIELD, FieldType.BOOLEAN, "boolean");
        addField(WILDCARD_FIELD, FieldType.KEYWORD, "wildcard");
        addField(DENSE_VECTOR_FIELD, FieldType.DENSE_VECTOR, "dense_vector");
    }

    // --------------------------------------------------------------------------------
    // Scalar (numeric, date and IP) field types
    // --------------------------------------------------------------------------------

    @ParameterizedTest(name = "{0} {1}")
    @MethodSource("scalarTypeConditionMatrix")
    void testScalarFieldConditions(final ScalarCase scalarCase, final Condition condition) {
        final String field = scalarCase.field();
        final Query query;
        if (Condition.IN_DICTIONARY.equals(condition)) {
            when(wordListProvider.getWords(DICTIONARY_REF))
                    .thenReturn(new String[]{scalarCase.value1(), scalarCase.value2()});
            query = buildSingleTerm(dictionaryTerm(field));
        } else if (Condition.IN.equals(condition) || Condition.BETWEEN.equals(condition)) {
            query = buildSingleTerm(field, condition, scalarCase.value1() + ", " + scalarCase.value2());
        } else {
            query = buildSingleTerm(field, condition, scalarCase.value1());
        }

        switch (condition) {
            case EQUALS -> assertTerm(query, field, scalarCase.expected1());
            case NOT_EQUALS -> assertTerm(assertNegated(query), field, scalarCase.expected1());
            case IN -> {
                assertThat(query.isTerms()).isTrue();
                assertThat(query.terms().field()).isEqualTo(field);
                assertThat(query.terms().terms().value())
                        .extracting(FieldValue::_get)
                        .containsExactly(scalarCase.expected1(), scalarCase.expected2());
            }
            case GREATER_THAN -> {
                final UntypedRangeQuery range = assertRange(query, field);
                assertThat(rangeValue(range.gt())).isEqualTo(scalarCase.expected1());
                assertThat(range.gte()).isNull();
                assertThat(range.lt()).isNull();
                assertThat(range.lte()).isNull();
            }
            case GREATER_THAN_OR_EQUAL_TO -> {
                final UntypedRangeQuery range = assertRange(query, field);
                assertThat(rangeValue(range.gte())).isEqualTo(scalarCase.expected1());
                assertThat(range.gt()).isNull();
                assertThat(range.lt()).isNull();
                assertThat(range.lte()).isNull();
            }
            case LESS_THAN -> {
                final UntypedRangeQuery range = assertRange(query, field);
                assertThat(rangeValue(range.lt())).isEqualTo(scalarCase.expected1());
                assertThat(range.gt()).isNull();
                assertThat(range.gte()).isNull();
                assertThat(range.lte()).isNull();
            }
            case LESS_THAN_OR_EQUAL_TO -> {
                final UntypedRangeQuery range = assertRange(query, field);
                assertThat(rangeValue(range.lte())).isEqualTo(scalarCase.expected1());
                assertThat(range.gt()).isNull();
                assertThat(range.gte()).isNull();
                assertThat(range.lt()).isNull();
            }
            case BETWEEN -> {
                final UntypedRangeQuery range = assertRange(query, field);
                assertThat(rangeValue(range.gte())).isEqualTo(scalarCase.expected1());
                assertThat(rangeValue(range.lte())).isEqualTo(scalarCase.expected2());
                assertThat(range.gt()).isNull();
                assertThat(range.lt()).isNull();
            }
            case IN_DICTIONARY -> {
                final List<Query> lines = assertDictionaryLines(query, 2);
                assertTerm(lines.get(0), field, scalarCase.expected1());
                assertTerm(lines.get(1), field, scalarCase.expected2());
            }
            default -> throw new IllegalStateException("Unexpected condition " + condition);
        }
    }

    @ParameterizedTest(name = "{0} {1}")
    @MethodSource("scalarTypeUnsupportedConditionMatrix")
    void testScalarFieldUnsupportedConditions(final ScalarCase scalarCase, final Condition condition) {
        final FieldType fieldType = ((ElasticIndexField) indexFieldCache.get(null, scalarCase.field())).getFldType();

        assertThatThrownBy(() -> buildSingleTerm(scalarCase.field(), condition, scalarCase.value1()))
                .isInstanceOf(SearchException.class)
                .hasMessage("Unexpected condition '" + condition.getDisplayValue() + "' for " +
                            fieldType.getDisplayValue() + " field type");
    }

    @Test
    void testFloatValueIsWidenedFromFloatPrecision() {
        final Query query = buildSingleTerm(FLOAT_FIELD, Condition.EQUALS, "1.1");

        // The value is parsed as a float and then widened to a double
        assertTerm(query, FLOAT_FIELD, (double) 1.1F);
    }

    @Test
    void testIntegerFieldAcceptsNegativeNumbers() {
        assertTerm(buildSingleTerm(INTEGER_FIELD, Condition.EQUALS, "-5"), INTEGER_FIELD, -5L);
    }

    @Test
    void testUnsignedLongWithinTheRangeOfALongIsANumber() {
        assertTerm(buildSingleTerm(UNSIGNED_LONG_FIELD, Condition.EQUALS, "42"), UNSIGNED_LONG_FIELD, 42L);
    }

    @Test
    void testUnsignedLongBeyondTheRangeOfALongIsItsDecimalString() {
        final Query query = buildSingleTerm(UNSIGNED_LONG_FIELD, Condition.GREATER_THAN, "9223372036854775808");

        final UntypedRangeQuery range = assertRange(query, UNSIGNED_LONG_FIELD);
        assertThat(rangeValue(range.gt())).isEqualTo("9223372036854775808");
    }

    @ParameterizedTest
    @ValueSource(strings = {"-1", "18446744073709551616"})
    void testUnsignedLongOutOfRangeIsRejected(final String value) {
        assertThatThrownBy(() -> buildSingleTerm(UNSIGNED_LONG_FIELD, Condition.EQUALS, value))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage("Value \"" + value + "\" for field \"" + UNSIGNED_LONG_FIELD +
                            "\" is outside the range of an unsigned long (0 to 18446744073709551615)");
    }

    @Test
    void testUnsignedLongOutOfRangeInDictionaryIsRejected() {
        when(wordListProvider.getWords(DICTIONARY_REF)).thenReturn(new String[]{"1", "-1"});

        assertThatThrownBy(() -> buildSingleTerm(dictionaryTerm(UNSIGNED_LONG_FIELD)))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("is outside the range of an unsigned long");
    }

    @Test
    void testUnsignedLongNotANumberIsRejected() {
        assertThatThrownBy(() -> buildSingleTerm(UNSIGNED_LONG_FIELD, Condition.EQUALS, "lots"))
                .isInstanceOf(NumberFormatException.class)
                .hasMessage("Expected a numeric value for field \"" + UNSIGNED_LONG_FIELD +
                            "\" but was given string \"lots\"");
    }

    @ParameterizedTest
    @ValueSource(strings = {"1.*", "1.2.?", "*-beta"})
    void testVersionFieldEqualsWildcard(final String value) {
        assertWildcard(buildSingleTerm(VERSION_FIELD, Condition.EQUALS, value), VERSION_FIELD, value);
    }

    @Test
    void testVersionFieldNotEqualsWildcard() {
        final Query query = buildSingleTerm(VERSION_FIELD, Condition.NOT_EQUALS, "1.*");

        assertWildcard(assertNegated(query), VERSION_FIELD, "1.*");
    }

    @Test
    void testVersionFieldInWithWildcard() {
        final Query query = buildSingleTerm(VERSION_FIELD, Condition.IN, "1.0.0, 2.*");

        assertThat(query.isBool()).isTrue();
        final List<Query> should = query.bool().should();
        assertThat(should).hasSize(2);
        assertTerm(should.get(0), VERSION_FIELD, "1.0.0");
        assertWildcard(should.get(1), VERSION_FIELD, "2.*");
    }

    @Test
    void testVersionFieldInDictionaryWithWildcard() {
        when(wordListProvider.getWords(DICTIONARY_REF)).thenReturn(new String[]{"1.0.0", "2.*"});

        final List<Query> lines = assertDictionaryLines(buildSingleTerm(dictionaryTerm(VERSION_FIELD)), 2);

        assertTerm(lines.get(0), VERSION_FIELD, "1.0.0");
        assertWildcard(lines.get(1), VERSION_FIELD, "2.*");
    }

    @Test
    void testVersionFieldRangeIsNotAWildcard() {
        // Wildcards only apply to the equality conditions, so a range compares the value as a version
        final UntypedRangeQuery range = assertRange(
                buildSingleTerm(VERSION_FIELD, Condition.GREATER_THAN, "1.*"),
                VERSION_FIELD);

        assertThat(rangeValue(range.gt())).isEqualTo("1.*");
    }

    @Test
    void testDateFieldRelativeExpression() {
        final long before = System.currentTimeMillis();
        final Query query = buildSingleTerm(DATE_FIELD, Condition.GREATER_THAN, "now()");
        final long after = System.currentTimeMillis();

        final UntypedRangeQuery range = assertRange(query, DATE_FIELD);
        assertThat((Long) rangeValue(range.gt())).isBetween(before, after);
    }

    @ParameterizedTest
    @EnumSource(value = Condition.class, names = {"EQUALS", "IN"})
    void testIpCidrAllowedForEqualityConditions(final Condition condition) {
        final Query query = buildSingleTerm(IP_FIELD, condition, "10.0.0.0/8");

        if (Condition.EQUALS.equals(condition)) {
            assertTerm(query, IP_FIELD, "10.0.0.0/8");
        } else {
            assertThat(query.isTerms()).isTrue();
            assertThat(query.terms().terms().value())
                    .extracting(FieldValue::_get)
                    .containsExactly("10.0.0.0/8");
        }
    }

    @Test
    void testIpCidrAllowedInDictionary() {
        when(wordListProvider.getWords(DICTIONARY_REF)).thenReturn(new String[]{"10.0.0.0/8"});

        final List<Query> lines = assertDictionaryLines(buildSingleTerm(dictionaryTerm(IP_FIELD)), 1);

        assertTerm(lines.getFirst(), IP_FIELD, "10.0.0.0/8");
    }

    @ParameterizedTest
    @EnumSource(value = Condition.class, names = {
            "NOT_EQUALS",
            "GREATER_THAN",
            "GREATER_THAN_OR_EQUAL_TO",
            "LESS_THAN",
            "LESS_THAN_OR_EQUAL_TO"})
    void testIpCidrRejectedForNonEqualityConditions(final Condition condition) {
        assertThatThrownBy(() -> buildSingleTerm(IP_FIELD, condition, "10.0.0.0/8"))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageStartingWith("CIDR notation is only supported for EQUALS and IN operators")
                .hasMessageContaining("\"10.0.0.0/8\"")
                .hasMessageContaining(condition.getDisplayValue());
    }

    @Test
    void testIpCidrRejectedForBetween() {
        assertThatThrownBy(() -> buildSingleTerm(IP_FIELD, Condition.BETWEEN, "10.0.0.0/8, 10.0.0.255"))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageStartingWith("CIDR notation is only supported");
    }

    // --------------------------------------------------------------------------------
    // String (text, keyword, boolean, etc.) field types
    // --------------------------------------------------------------------------------

    @ParameterizedTest
    @ValueSource(strings = {TEXT_FIELD, BOOLEAN_FIELD})
    void testFullTextFieldEquals(final String field) {
        final Query query = buildSingleTerm(field, Condition.EQUALS, "some value*");

        assertQueryString(query, field, "some value*");
    }

    @ParameterizedTest
    @ValueSource(strings = {TEXT_FIELD, BOOLEAN_FIELD})
    void testFullTextFieldNotEquals(final String field) {
        final Query query = buildSingleTerm(field, Condition.NOT_EQUALS, "true");

        assertQueryString(assertNegated(query), field, "true");
    }

    @Test
    void testFullTextFieldInSingleValue() {
        final Query query = buildSingleTerm(TEXT_FIELD, Condition.IN, "alpha");

        assertQueryString(query, TEXT_FIELD, "alpha");
    }

    @Test
    void testFullTextFieldInMultipleValues() {
        final Query query = buildSingleTerm(TEXT_FIELD, Condition.IN, "alpha, beta ,,gamma");

        assertThat(query.isBool()).isTrue();
        final List<Query> should = query.bool().should();
        assertThat(should).hasSize(3);
        assertQueryString(should.get(0), TEXT_FIELD, "alpha");
        assertQueryString(should.get(1), TEXT_FIELD, "beta");
        assertQueryString(should.get(2), TEXT_FIELD, "gamma");
    }

    @ParameterizedTest
    @ValueSource(strings = {TEXT_FIELD, KEYWORD_FIELD, WILDCARD_FIELD})
    void testStringFieldMatchesRegex(final String field) {
        final Query query = buildSingleTerm(field, Condition.MATCHES_REGEX, "ab+c.*");

        assertThat(query.isRegexp()).isTrue();
        assertThat(query.regexp().field()).isEqualTo(field);
        assertThat(query.regexp().value()).isEqualTo("ab+c.*");
        assertThat(query.regexp().caseInsensitive()).isNull();
    }

    @Test
    void testTextFieldInDictionary() {
        when(wordListProvider.getWords(DICTIONARY_REF)).thenReturn(new String[]{"one", "two words"});

        final List<Query> lines = assertDictionaryLines(buildSingleTerm(dictionaryTerm(TEXT_FIELD)), 2);

        assertQueryString(lines.get(0), TEXT_FIELD, "one");
        assertQueryString(lines.get(1), TEXT_FIELD, "two words");
    }

    // A `wildcard` mapping type is matched with term-level queries, the same as `keyword`
    @ParameterizedTest
    @ValueSource(strings = {KEYWORD_FIELD, WILDCARD_FIELD})
    void testKeywordFieldEqualsExactMatch(final String field) {
        assertTerm(buildSingleTerm(field, Condition.EQUALS, "abc"), field, "abc");
    }

    @ParameterizedTest
    @ValueSource(strings = {KEYWORD_FIELD, WILDCARD_FIELD})
    void testKeywordFieldEqualsQuotedValueStripsQuotes(final String field) {
        // Quoting allows wildcard characters to be matched literally
        assertTerm(buildSingleTerm(field, Condition.EQUALS, "\"a*b\""), field, "a*b");
    }

    @ParameterizedTest
    @ValueSource(strings = {"ab*", "a?c", "*bc"})
    void testKeywordFieldEqualsWildcard(final String value) {
        // Wildcards are case-sensitive unless the case-insensitive option is set
        assertWildcard(buildSingleTerm(KEYWORD_FIELD, Condition.EQUALS, value), KEYWORD_FIELD, value);
        assertWildcard(buildSingleTerm(WILDCARD_FIELD, Condition.EQUALS, value), WILDCARD_FIELD, value);
    }

    @ParameterizedTest
    @ValueSource(strings = {KEYWORD_FIELD, WILDCARD_FIELD})
    void testKeywordFieldNotEquals(final String field) {
        final Query query = buildSingleTerm(field, Condition.NOT_EQUALS, "abc");

        assertTerm(assertNegated(query), field, "abc");
    }

    @ParameterizedTest
    @ValueSource(strings = {KEYWORD_FIELD, WILDCARD_FIELD})
    void testKeywordFieldInSingleValue(final String field) {
        assertTerm(buildSingleTerm(field, Condition.IN, "abc"), field, "abc");
    }

    @ParameterizedTest
    @ValueSource(strings = {KEYWORD_FIELD, WILDCARD_FIELD})
    void testKeywordFieldInMultipleValues(final String field) {
        final Query query = buildSingleTerm(field, Condition.IN, "abc, d*f, \"g?h\"");

        assertThat(query.isBool()).isTrue();
        final List<Query> should = query.bool().should();
        assertThat(should).hasSize(2);
        assertTerms(should.get(0), field, "abc", "g?h");
        assertWildcard(should.get(1), field, "d*f");
    }

    @Test
    void testKeywordFieldInDictionary() {
        when(wordListProvider.getWords(DICTIONARY_REF)).thenReturn(new String[]{"abc", "d*f", "\"g?h\""});

        final Query query = buildSingleTerm(dictionaryTerm(KEYWORD_FIELD));

        // Exact values (including quoted ones) are merged into one `terms` query, beside each wildcard
        final List<Query> should = query.bool().should();
        assertThat(should).hasSize(2);
        assertTerms(should.get(0), KEYWORD_FIELD, "abc", "g?h");
        assertWildcard(should.get(1), KEYWORD_FIELD, "d*f");
    }

    @Test
    void testKeywordFieldInManyValuesSplitIntoTermsChunks() {
        final String values = IntStream.rangeClosed(1, SearchExpressionQueryBuilder.MAX_TERMS_COUNT + 1)
                .mapToObj(String::valueOf)
                .collect(Collectors.joining(","));

        final Query query = buildSingleTerm(KEYWORD_FIELD, Condition.IN, values);

        final List<Query> should = query.bool().should();
        assertThat(should).hasSize(2);
        assertThat(should.get(0).terms().terms().value()).hasSize(SearchExpressionQueryBuilder.MAX_TERMS_COUNT);
        assertTerms(should.get(1), KEYWORD_FIELD, String.valueOf(SearchExpressionQueryBuilder.MAX_TERMS_COUNT + 1));
    }

    @Test
    void testKeywordFieldInExactlyMaxValuesIsOneTermsQuery() {
        final String values = IntStream.rangeClosed(1, SearchExpressionQueryBuilder.MAX_TERMS_COUNT)
                .mapToObj(String::valueOf)
                .collect(Collectors.joining(","));

        final Query query = buildSingleTerm(KEYWORD_FIELD, Condition.IN, values);

        assertThat(query.terms().terms().value()).hasSize(SearchExpressionQueryBuilder.MAX_TERMS_COUNT);
    }

    @Test
    void testVersionFieldInDictionaryNotMerged() {
        when(wordListProvider.getWords(DICTIONARY_REF)).thenReturn(new String[]{"1.0.0", "2.0.0"});

        // Version values are parsed as versions, so stay as separate term queries
        final List<Query> lines = assertDictionaryLines(buildSingleTerm(dictionaryTerm(VERSION_FIELD)), 2);
        assertTerm(lines.get(0), VERSION_FIELD, "1.0.0");
    }

    @Test
    void testDictionaryWithNoWords() {
        when(wordListProvider.getWords(DICTIONARY_REF)).thenReturn(new String[0]);

        assertDictionaryLines(buildSingleTerm(dictionaryTerm(KEYWORD_FIELD)), 0);
    }

    @ParameterizedTest(name = "{0} {1}")
    @MethodSource("stringTypeUnsupportedConditionMatrix")
    void testStringFieldUnsupportedConditions(final String field, final Condition condition) {
        assertThatThrownBy(() -> buildSingleTerm(field, condition, "abc"))
                .isInstanceOf(UnsupportedOperationException.class)
                .hasMessageStartingWith("Unsupported condition '" + condition.getDisplayValue() + "' for ")
                .hasMessageEndingWith(" field type");
    }

    // --------------------------------------------------------------------------------
    // Field-level query options
    // --------------------------------------------------------------------------------

    @ParameterizedTest
    @ValueSource(strings = {KEYWORD_FIELD, WILDCARD_FIELD})
    void testKeywordCaseInsensitive_exactValue(final String field) {
        final Query query = buildSingleTerm(termWithOptions(field, Condition.EQUALS, "Admin",
                Map.of(ElasticQueryOptionSets.CASE_INSENSITIVE, "true")));

        assertTerm(query, field, "Admin");
        assertThat(query.term().caseInsensitive()).isTrue();
    }

    @Test
    void testKeywordCaseInsensitive_wildcard() {
        final Query query = buildSingleTerm(termWithOptions(KEYWORD_FIELD, Condition.EQUALS, "Admin*",
                Map.of(ElasticQueryOptionSets.CASE_INSENSITIVE, "true")));

        assertThat(query.isWildcard()).isTrue();
        assertThat(query.wildcard().value()).isEqualTo("Admin*");
        assertThat(query.wildcard().caseInsensitive()).isTrue();
    }

    @Test
    void testKeywordCaseInsensitive_regex() {
        final Query query = buildSingleTerm(termWithOptions(KEYWORD_FIELD, Condition.MATCHES_REGEX, "Adm.n",
                Map.of(ElasticQueryOptionSets.CASE_INSENSITIVE, "true")));

        assertThat(query.isRegexp()).isTrue();
        assertThat(query.regexp().caseInsensitive()).isTrue();
    }

    @Test
    void testKeywordCaseInsensitive_inAndNotEquals() {
        final Map<String, String> options = Map.of(ElasticQueryOptionSets.CASE_INSENSITIVE, "true");

        final Query in = buildSingleTerm(termWithOptions(KEYWORD_FIELD, Condition.IN, "Alice, B*", options));
        final List<Query> should = in.bool().should();
        assertThat(should.get(0).term().caseInsensitive()).isTrue();
        assertThat(should.get(1).wildcard().caseInsensitive()).isTrue();

        final Query notEquals = assertNegated(buildSingleTerm(
                termWithOptions(KEYWORD_FIELD, Condition.NOT_EQUALS, "Alice", options)));
        assertThat(notEquals.term().caseInsensitive()).isTrue();
    }

    @Test
    void testKeywordCaseInsensitive_dictionary() {
        when(wordListProvider.getWords(DICTIONARY_REF)).thenReturn(new String[]{"Alice", "B*"});

        final List<Query> lines = assertDictionaryLines(buildSingleTerm(dictionaryTerm(KEYWORD_FIELD).copy()
                .options(Map.of(ElasticQueryOptionSets.CASE_INSENSITIVE, "true"))
                .build()), 2);

        assertThat(lines.get(0).term().caseInsensitive()).isTrue();
        assertThat(lines.get(1).wildcard().caseInsensitive()).isTrue();
    }

    @ParameterizedTest
    @ValueSource(strings = {KEYWORD_FIELD, WILDCARD_FIELD})
    void testKeywordFuzzy(final String field) {
        final Query query = buildSingleTerm(termWithOptions(field, Condition.EQUALS, "svchost.exe", Map.of(
                ElasticQueryOptionSets.FUZZINESS, "2",
                ElasticQueryOptionSets.FUZZY_PREFIX_LENGTH, "1",
                ElasticQueryOptionSets.FUZZY_TRANSPOSITIONS, "false")));

        assertThat(query.isFuzzy()).as("Is a fuzzy query").isTrue();
        final FuzzyQuery fuzzy = query.fuzzy();
        assertThat(fuzzy.field()).isEqualTo(field);
        assertThat(fuzzy.value()._get()).isEqualTo("svchost.exe");
        assertThat(fuzzy.fuzziness()).isEqualTo("2");
        assertThat(fuzzy.prefixLength()).isEqualTo(1);
        assertThat(fuzzy.transpositions()).isFalse();
    }

    @Test
    void testKeywordFuzzy_quotedValueIsFuzzy() {
        final Query query = buildSingleTerm(termWithOptions(KEYWORD_FIELD, Condition.EQUALS, "\"a*b\"",
                Map.of(ElasticQueryOptionSets.FUZZINESS, ElasticQueryOptionSets.FUZZINESS_AUTO)));

        assertThat(query.isFuzzy()).isTrue();
        assertThat(query.fuzzy().value()._get()).isEqualTo("a*b");
        assertThat(query.fuzzy().fuzziness()).isEqualTo(ElasticQueryOptionSets.FUZZINESS_AUTO);
    }

    @Test
    void testKeywordFuzzy_notAppliedToWildcardOrRegex() {
        final Map<String, String> options = Map.of(ElasticQueryOptionSets.FUZZINESS, "1");

        assertWildcard(buildSingleTerm(termWithOptions(KEYWORD_FIELD, Condition.EQUALS, "ab*", options)),
                KEYWORD_FIELD, "ab*");
        assertThat(buildSingleTerm(termWithOptions(KEYWORD_FIELD, Condition.MATCHES_REGEX, "ab.", options))
                .isRegexp()).isTrue();
    }

    @Test
    void testKeywordFuzzy_bothStoredFuzzyWins() {
        // The dialog prevents setting both, but if stored they resolve to fuzzy, which is case-sensitive
        final Query query = buildSingleTerm(termWithOptions(KEYWORD_FIELD, Condition.EQUALS, "abc", Map.of(
                ElasticQueryOptionSets.CASE_INSENSITIVE, "true",
                ElasticQueryOptionSets.FUZZINESS, "1")));

        assertThat(query.isFuzzy()).isTrue();
    }

    @Test
    void testTextMatchAllWords() {
        final Query query = buildSingleTerm(termWithOptions(TEXT_FIELD, Condition.EQUALS, "failed login",
                Map.of(ElasticQueryOptionSets.DEFAULT_OPERATOR, ElasticQueryOptionSets.OPERATOR_AND)));

        assertQueryString(query, TEXT_FIELD, "failed login");
        assertThat(query.queryString().defaultOperator()).isEqualTo(Operator.And);
    }

    @Test
    void testTextDefaultOperatorUnsetByDefault() {
        assertThat(buildSingleTerm(TEXT_FIELD, Condition.EQUALS, "failed login").queryString().defaultOperator())
                .isNull();
    }

    @Test
    void testTextPhrase() {
        final Query query = buildSingleTerm(termWithOptions(TEXT_FIELD, Condition.EQUALS, "net user /add", Map.of(
                ElasticQueryOptionSets.MATCH_MODE, ElasticQueryOptionSets.MATCH_MODE_PHRASE,
                ElasticQueryOptionSets.PHRASE_SLOP, "2",
                // Ignored in phrase mode
                ElasticQueryOptionSets.FUZZINESS, "1")));

        assertThat(query.isMatchPhrase()).as("Is a match_phrase query").isTrue();
        final MatchPhraseQuery phrase = query.matchPhrase();
        assertThat(phrase.field()).isEqualTo(TEXT_FIELD);
        assertThat(phrase.query()).isEqualTo("net user /add");
        assertThat(phrase.slop()).isEqualTo(2);
    }

    @Test
    void testTextFuzzy() {
        final Query query = buildSingleTerm(termWithOptions(TEXT_FIELD, Condition.EQUALS, "pasword reset", Map.of(
                ElasticQueryOptionSets.FUZZINESS, ElasticQueryOptionSets.FUZZINESS_AUTO,
                ElasticQueryOptionSets.FUZZY_PREFIX_LENGTH, "2",
                ElasticQueryOptionSets.FUZZY_MAX_EXPANSIONS, "20",
                ElasticQueryOptionSets.DEFAULT_OPERATOR, ElasticQueryOptionSets.OPERATOR_AND)));

        assertThat(query.isMatch()).as("Is a match query").isTrue();
        final MatchQuery match = query.match();
        assertThat(match.field()).isEqualTo(TEXT_FIELD);
        assertThat(match.query()._get()).isEqualTo("pasword reset");
        assertThat(match.fuzziness()).isEqualTo(ElasticQueryOptionSets.FUZZINESS_AUTO);
        assertThat(match.prefixLength()).isEqualTo(2);
        assertThat(match.maxExpansions()).isEqualTo(20);
        assertThat(match.operator()).isEqualTo(Operator.And);
    }

    @Test
    void testTextFuzzy_notAppliedToWildcard() {
        final Query query = buildSingleTerm(termWithOptions(TEXT_FIELD, Condition.EQUALS, "pass*",
                Map.of(ElasticQueryOptionSets.FUZZINESS, "1")));

        assertQueryString(query, TEXT_FIELD, "pass*");
    }

    @Test
    void testTextOptions_dictionary() {
        when(wordListProvider.getWords(DICTIONARY_REF)).thenReturn(new String[]{"failed login"});

        final List<Query> lines = assertDictionaryLines(buildSingleTerm(dictionaryTerm(TEXT_FIELD).copy()
                .options(Map.of(ElasticQueryOptionSets.MATCH_MODE, ElasticQueryOptionSets.MATCH_MODE_PHRASE))
                .build()), 1);

        assertThat(lines.getFirst().isMatchPhrase()).isTrue();
    }

    // Has of a text field is Elasticsearch's own search: all of the words between phrases, and each phrase.
    @Test
    void testHasOfATextFieldMatchesEveryWordAndEachPhrase() {
        final Query query = buildSingleTerm(typed(TEXT_FIELD, Condition.HAS, "'failed \"user login\" now'"));

        assertThat(query.isBool()).as("Is a bool query").isTrue();
        final List<Query> must = query.bool().must();
        assertThat(must).hasSize(3);
        assertThat(must.get(0).match().query()._get()).isEqualTo("failed");
        assertThat(must.get(0).match().operator()).isEqualTo(Operator.And);
        assertThat(must.get(0).match().fuzziness()).isNull();
        assertThat(must.get(1).matchPhrase().query()).isEqualTo("user login");
        assertThat(must.get(1).matchPhrase().slop()).isZero();
        assertThat(must.get(2).match().query()._get()).isEqualTo("now");
        // A part of which the analyser keeps no word, as one of stop words, is left out, not a match of none.
        assertThat(must.get(0).match().zeroTermsQuery()).isEqualTo(ZeroTermsQuery.All);
        assertThat(must.get(1).matchPhrase().zeroTermsQuery()).isEqualTo(ZeroTermsQuery.All);
    }

    // A phrase with no word is no part of has, as it isn't in Stroom's has.
    @Test
    void testHasLeavesOutAPhraseOfNoWord() {
        final Query query = buildSingleTerm(typed(TEXT_FIELD, Condition.HAS, "'login \"-\"'"));

        assertThat(query.isMatch()).as("Is a match query").isTrue();
        assertThat(query.match().query()._get()).isEqualTo("login");
    }

    // The options of has() that keep its meaning are those of Elasticsearch's search.
    @Test
    void testHasOptions() {
        final Query query = buildSingleTerm(typed(TEXT_FIELD, Condition.HAS, "'pasword \"net user\"'").copy()
                .options(Map.of(
                        ElasticQueryOptionSets.FUZZINESS, ElasticQueryOptionSets.FUZZINESS_AUTO,
                        ElasticQueryOptionSets.FUZZY_PREFIX_LENGTH, "2",
                        ElasticQueryOptionSets.PHRASE_SLOP, "1"))
                .build());

        final List<Query> must = query.bool().must();
        assertThat(must.get(0).match().fuzziness()).isEqualTo(ElasticQueryOptionSets.FUZZINESS_AUTO);
        assertThat(must.get(0).match().prefixLength()).isEqualTo(2);
        assertThat(must.get(1).matchPhrase().slop()).isEqualTo(1);
    }

    // Match mode and words to match are has's own, and an option must have one of its values.
    @Test
    void testHasRefusesOtherOptionsAndBadValues() {
        assertThatThrownBy(() -> buildSingleTerm(typed(TEXT_FIELD, Condition.HAS, "'login'").copy()
                .options(Map.of(ElasticQueryOptionSets.DEFAULT_OPERATOR, ElasticQueryOptionSets.OPERATOR_OR))
                .build()))
                .isInstanceOf(SearchException.class)
                .hasMessageContaining("'defaultOperator' isn't an option of has()");
        assertThatThrownBy(() -> buildSingleTerm(typed(TEXT_FIELD, Condition.HAS, "'login'").copy()
                .options(Map.of(ElasticQueryOptionSets.FUZZINESS, "3"))
                .build()))
                .isInstanceOf(SearchException.class)
                .hasMessageContaining("can't be '3'");
    }

    // Has of a keyword field is Stroom's check, so every row is found; has_cs of a text field is narrowed, as its
    // analyser usually lowers case.
    @Test
    void testHasOfAKeywordFieldIsLeftToStroom() {
        assertThat(buildQuery(and(typed(KEYWORD_FIELD, Condition.HAS, "'apple'"))).isMatchAll()).isTrue();
        assertThat(createBuilder().plan().kind(typed(TEXT_FIELD, Condition.HAS_CASE_SENSITIVE, "'Apple'")))
                .isEqualTo(IndexSearchPlan.Kind.NARROWED);
        assertThat(createBuilder().plan().kind(typed(TEXT_FIELD, Condition.HAS, "'apple'")))
                .isEqualTo(IndexSearchPlan.Kind.EXACT);
    }

    @Test
    void testOptionsIgnoredForUnsupportedFieldsAndUnknownIds() {
        // Text options don't apply to keyword fields, and keyword options don't apply to text fields
        assertTerm(buildSingleTerm(termWithOptions(KEYWORD_FIELD, Condition.EQUALS, "abc", Map.of(
                        ElasticQueryOptionSets.MATCH_MODE, ElasticQueryOptionSets.MATCH_MODE_PHRASE,
                        "unknown", "x"))),
                KEYWORD_FIELD, "abc");
        final Query text = buildSingleTerm(termWithOptions(TEXT_FIELD, Condition.MATCHES_REGEX, "ab.",
                Map.of(ElasticQueryOptionSets.CASE_INSENSITIVE, "true")));
        assertThat(text.regexp().caseInsensitive()).isNull();
        assertTerm(buildSingleTerm(termWithOptions(LONG_FIELD, Condition.EQUALS, "5",
                Map.of(ElasticQueryOptionSets.CASE_INSENSITIVE, "true"))), LONG_FIELD, 5L);
    }

    // --------------------------------------------------------------------------------
    // Dense vector fields
    // --------------------------------------------------------------------------------

    @Test
    void testDenseVectorFieldEquals() {
        final SearchExpressionQueryBuilder builder = createBuilderWithVectorModel();
        final ElasticQueryParams params = builder.buildQuery(and(term(DENSE_VECTOR_FIELD, Condition.EQUALS, "cats")));

        final Query query = singleMust(params.getQuery());
        assertThat(query.isKnn()).isTrue();
        assertThat(query.knn().field()).isEqualTo(DENSE_VECTOR_FIELD);
        assertThat(query.knn().queryVector()).containsExactly(0.25F, 0.5F);
        assertThat(params.getKnnFieldQueries()).containsExactlyEntriesOf(Map.of(DENSE_VECTOR_FIELD, Set.of("cats")));
    }

    @Test
    void testDenseVectorFieldNotEquals() {
        // A nearest-neighbour search cannot be negated, so a negated term needs a similarity threshold
        final SearchExpressionQueryBuilder builder = createBuilderWithVectorModel();

        assertThatThrownBy(() -> builder.buildQuery(and(term(DENSE_VECTOR_FIELD, Condition.NOT_EQUALS, "cats"))))
                .isInstanceOf(SearchException.class)
                .hasMessage("Vector field '" + DENSE_VECTOR_FIELD + "' cannot be negated without a similarity "
                            + "threshold. Set one in the field's settings to exclude rows similar to the text.");
    }

    @Test
    void testDenseVectorFieldWithoutModel() {
        assertThatThrownBy(() -> buildSingleTerm(DENSE_VECTOR_FIELD, Condition.EQUALS, "cats"))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage("Vector embedding model is not set for field '" + DENSE_VECTOR_FIELD +
                            "' in data source " + INDEX_NAME);
    }

    /// Regression test: the merge of #6250 looked the model up first, so these reported the missing model.
    @Test
    void testDenseVectorFieldWithoutModelReportsAConditionItCannotUse() {
        assertThatThrownBy(() -> buildSingleTerm(DENSE_VECTOR_FIELD, Condition.IN, "cats, dogs"))
                .isInstanceOf(SearchException.class)
                .hasMessageStartingWith("Condition 'in' cannot be used on vector field '" + DENSE_VECTOR_FIELD + "'");
    }

    /// Regression test: as above, for an empty dictionary, which has nothing to find.
    @Test
    void testDenseVectorFieldWithoutModelAndAnEmptyDictionaryMatchesNothing() {
        when(wordListProvider.getWords(DICTIONARY_REF)).thenReturn(new String[0]);

        assertThat(buildSingleTerm(dictionaryTerm(DENSE_VECTOR_FIELD)).isMatchNone())
                .isTrue();
    }

    @Test
    void testDenseVectorFieldNearestNeighbourCount() {
        final SearchExpressionQueryBuilder builder = createBuilderWithVectorModel(5);
        final ElasticQueryParams params = builder.buildQuery(and(term(DENSE_VECTOR_FIELD, Condition.EQUALS, "cats")));

        assertThat(singleMust(params.getQuery()).knn().k()).isEqualTo(5);
    }

    @Test
    void testDenseVectorFieldNearestNeighbourCountUnset() {
        final SearchExpressionQueryBuilder builder = createBuilderWithVectorModel();
        final ElasticQueryParams params = builder.buildQuery(and(term(DENSE_VECTOR_FIELD, Condition.EQUALS, "cats")));

        assertThat(singleMust(params.getQuery()).knn().k()).isNull();
    }

    @Test
    void testDenseVectorFieldEmbeddingFailure() {
        final EmbeddingModel embeddingModel = mock(EmbeddingModel.class);
        when(embeddingModel.embed(any(String.class))).thenThrow(new IllegalStateException("boom"));
        final SearchExpressionQueryBuilder builder = createBuilderWithVectorModel(embeddingModel);

        assertThatThrownBy(() -> builder.buildQuery(and(term(DENSE_VECTOR_FIELD, Condition.EQUALS, "cats"))))
                .isInstanceOf(RuntimeException.class)
                .hasMessage("Failed to create vector embeddings for field " + DENSE_VECTOR_FIELD + ". boom")
                .hasCauseInstanceOf(IllegalStateException.class);
    }

    // --------------------------------------------------------------------------------
    // Special values (wildcard, empty, whitespace)
    // --------------------------------------------------------------------------------

    @ParameterizedTest
    @ValueSource(strings = {
            ID_FIELD, INTEGER_FIELD, LONG_FIELD, FLOAT_FIELD, DOUBLE_FIELD, DATE_FIELD, IP_FIELD,
            TEXT_FIELD, KEYWORD_FIELD, BOOLEAN_FIELD})
    void testEqualsStarIsExistsQuery(final String field) {
        final Query query = buildSingleTerm(field, Condition.EQUALS, " * ");

        assertThat(query.isExists()).isTrue();
        assertThat(query.exists().field()).isEqualTo(field);
    }

    @ParameterizedTest
    @ValueSource(strings = {
            ID_FIELD, INTEGER_FIELD, LONG_FIELD, FLOAT_FIELD, DOUBLE_FIELD, DATE_FIELD, IP_FIELD,
            TEXT_FIELD, KEYWORD_FIELD, BOOLEAN_FIELD})
    void testNotEqualsStarIsNegatedExistsQuery(final String field) {
        final Query inner = assertNegated(buildSingleTerm(field, Condition.NOT_EQUALS, "*"));

        assertThat(inner.isExists()).isTrue();
        assertThat(inner.exists().field()).isEqualTo(field);
    }

    @Test
    void testInStarOnTextFieldIsNotExistsQuery() {
        // Only EQUALS and NOT_EQUALS treat a lone `*` as an exists query
        assertQueryString(buildSingleTerm(TEXT_FIELD, Condition.IN, "*"), TEXT_FIELD, "*");
    }

    @ParameterizedTest
    @ValueSource(strings = {"", "   "})
    void testEmptyValueIsIgnored(final String value) {
        final Query query = buildQuery(and(term(LONG_FIELD, Condition.EQUALS, value)));

        assertEmptyBool(query);
    }

    @Test
    void testNullValueIsIgnored() {
        final Query query = buildQuery(and(term(TEXT_FIELD, Condition.EQUALS, null)));

        assertEmptyBool(query);
    }

    @Test
    void testDelimiterOnlyStringValueIsIgnored() {
        final Query query = buildQuery(and(term(TEXT_FIELD, Condition.EQUALS, " , , ")));

        assertEmptyBool(query);
    }

    @Test
    void testFieldAndValueAreTrimmed() {
        assertTerm(buildSingleTerm("  " + LONG_FIELD + " ", Condition.EQUALS, "  42 "), LONG_FIELD, 42L);
    }

    @Test
    void testInIgnoresEmptyTokens() {
        final Query query = buildSingleTerm(LONG_FIELD, Condition.IN, "1,, 2 ,");

        assertThat(query.terms().terms().value())
                .extracting(FieldValue::_get)
                .containsExactly(1L, 2L);
    }

    // --------------------------------------------------------------------------------
    // Operators
    // --------------------------------------------------------------------------------

    @Test
    void testNullExpressionIsMatchAll() {
        assertThat(buildQuery(null).isMatchAll()).isTrue();
    }

    @ParameterizedTest
    @EnumSource(Op.class)
    void testEmptyOperatorIsMatchAll(final Op op) {
        assertThat(buildQuery(ExpressionOperator.builder().op(op).build()).isMatchAll()).isTrue();
    }

    @Test
    void testDisabledRootOperatorIsMatchAll() {
        final ExpressionOperator expression = ExpressionOperator.builder()
                .enabled(false)
                .addTerm(term(LONG_FIELD, Condition.EQUALS, "1"))
                .build();

        assertThat(buildQuery(expression).isMatchAll()).isTrue();
    }

    @Test
    void testOperatorWithOnlyDisabledTermsIsMatchAll() {
        final ExpressionOperator expression = ExpressionOperator.builder()
                .addTerm(disabled(term(LONG_FIELD, Condition.EQUALS, "1")))
                .addTerm(disabled(term(TEXT_FIELD, Condition.EQUALS, "abc")))
                .build();

        assertThat(buildQuery(expression).isMatchAll()).isTrue();
    }

    @Test
    void testOperatorWithOnlyEmptyChildOperatorsIsMatchAll() {
        final ExpressionOperator expression = ExpressionOperator.builder()
                .addOperator(ExpressionOperator.builder().op(Op.OR).build())
                .addOperator(ExpressionOperator.builder()
                        .op(Op.NOT)
                        .addOperator(ExpressionOperator.builder().build())
                        .build())
                .build();

        assertThat(buildQuery(expression).isMatchAll()).isTrue();
    }

    @Test
    void testDisabledTermsAreSkipped() {
        final ExpressionOperator expression = ExpressionOperator.builder()
                .addTerm(term(LONG_FIELD, Condition.EQUALS, "1"))
                .addTerm(disabled(term(LONG_FIELD, Condition.EQUALS, "2")))
                .addTerm(term(LONG_FIELD, Condition.EQUALS, "3"))
                .build();

        final List<Query> must = buildQuery(expression).bool().must();
        assertThat(must).hasSize(2);
        assertTerm(must.get(0), LONG_FIELD, 1L);
        assertTerm(must.get(1), LONG_FIELD, 3L);
    }

    @Test
    void testDisabledChildOperatorIsSkipped() {
        final ExpressionOperator expression = ExpressionOperator.builder()
                .addTerm(term(LONG_FIELD, Condition.EQUALS, "1"))
                .addOperator(ExpressionOperator.builder()
                        .enabled(false)
                        .op(Op.OR)
                        .addTerm(term(LONG_FIELD, Condition.EQUALS, "2"))
                        .build())
                .build();

        final List<Query> must = buildQuery(expression).bool().must();
        assertThat(must).hasSize(1);
        assertTerm(must.getFirst(), LONG_FIELD, 1L);
    }

    @Test
    void testEmptyChildOperatorIsSkipped() {
        final ExpressionOperator expression = ExpressionOperator.builder()
                .addTerm(term(LONG_FIELD, Condition.EQUALS, "1"))
                .addOperator(ExpressionOperator.builder().op(Op.OR).build())
                .build();

        final List<Query> must = buildQuery(expression).bool().must();
        assertThat(must).hasSize(1);
        assertTerm(must.getFirst(), LONG_FIELD, 1L);
    }

    @Test
    void testAndOperator() {
        final BoolQuery bool = buildQuery(ExpressionOperator.builder()
                .op(Op.AND)
                .addTerm(term(LONG_FIELD, Condition.EQUALS, "1"))
                .addTerm(term(KEYWORD_FIELD, Condition.EQUALS, "abc"))
                .build()).bool();

        assertThat(bool.should()).isEmpty();
        assertThat(bool.mustNot()).isEmpty();
        assertThat(bool.must()).hasSize(2);
        assertTerm(bool.must().get(0), LONG_FIELD, 1L);
        assertTerm(bool.must().get(1), KEYWORD_FIELD, "abc");
    }

    @Test
    void testOrOperator() {
        final BoolQuery bool = buildQuery(ExpressionOperator.builder()
                .op(Op.OR)
                .addTerm(term(LONG_FIELD, Condition.EQUALS, "1"))
                .addTerm(term(KEYWORD_FIELD, Condition.EQUALS, "abc"))
                .build()).bool();

        assertThat(bool.must()).isEmpty();
        assertThat(bool.mustNot()).isEmpty();
        assertThat(bool.should()).hasSize(2);
        assertTerm(bool.should().get(0), LONG_FIELD, 1L);
        assertTerm(bool.should().get(1), KEYWORD_FIELD, "abc");
    }

    @Test
    void testNotOperator() {
        final BoolQuery bool = buildQuery(ExpressionOperator.builder()
                .op(Op.NOT)
                .addTerm(term(LONG_FIELD, Condition.EQUALS, "1"))
                .addTerm(term(KEYWORD_FIELD, Condition.EQUALS, "abc"))
                .build()).bool();

        // NOT(a, b) matches what matches neither a nor b
        assertThat(bool.must()).isEmpty();
        assertThat(bool.should()).isEmpty();
        assertThat(bool.mustNot()).hasSize(2);
        assertTerm(bool.mustNot().get(0), LONG_FIELD, 1L);
        assertTerm(bool.mustNot().get(1), KEYWORD_FIELD, "abc");
    }

    @Test
    void testNotOperatorWithOneChild() {
        final BoolQuery bool = buildQuery(ExpressionOperator.builder()
                .op(Op.NOT)
                .addTerm(term(LONG_FIELD, Condition.EQUALS, "1"))
                .build()).bool();

        assertThat(bool.mustNot()).hasSize(1);
        assertTerm(bool.mustNot().getFirst(), LONG_FIELD, 1L);
    }

    @Test
    void testNestedOperators() {
        // AND(id = 1, OR(tag = a, NOT(count > 5)), timestamp < DATE_1)
        final ExpressionOperator expression = ExpressionOperator.builder()
                .op(Op.AND)
                .addTerm(term(ID_FIELD, Condition.EQUALS, "1"))
                .addOperator(ExpressionOperator.builder()
                        .op(Op.OR)
                        .addTerm(term(KEYWORD_FIELD, Condition.EQUALS, "a"))
                        .addOperator(ExpressionOperator.builder()
                                .op(Op.NOT)
                                .addTerm(term(INTEGER_FIELD, Condition.GREATER_THAN, "5"))
                                .build())
                        .build())
                .addTerm(term(DATE_FIELD, Condition.LESS_THAN, DATE_1))
                .build();

        final List<Query> must = buildQuery(expression).bool().must();
        assertThat(must).hasSize(3);
        assertTerm(must.get(0), ID_FIELD, 1L);
        assertThat(rangeValue(assertRange(must.get(2), DATE_FIELD).lt())).isEqualTo(DATE_1_MS);

        final List<Query> should = must.get(1).bool().should();
        assertThat(should).hasSize(2);
        assertTerm(should.get(0), KEYWORD_FIELD, "a");

        final List<Query> mustNot = should.get(1).bool().mustNot();
        assertThat(mustNot).hasSize(1);
        assertThat(rangeValue(assertRange(mustNot.getFirst(), INTEGER_FIELD).gt())).isEqualTo(5L);
    }

    // --------------------------------------------------------------------------------
    // Nested fields
    // --------------------------------------------------------------------------------

    @Test
    void testNestedFieldOneLevel() {
        addField("user", FieldType.NESTED, "nested");
        addField("user.name", FieldType.TEXT, "text");

        final Query query = buildSingleTerm("user.name", Condition.EQUALS, "bob");

        final Query leaf = assertNestedPaths(query, "user");
        assertQueryString(leaf, "user.name", "bob");
    }

    @Test
    void testNestedFieldSeveralLevels() {
        addField("a", FieldType.NESTED, "nested");
        addField("a.b", FieldType.NESTED, "nested");
        addField("a.b.c", FieldType.NESTED, "nested");
        addField("a.b.c.d", FieldType.LONG, "long");

        final Query query = buildSingleTerm("a.b.c.d", Condition.EQUALS, "7");

        final Query leaf = assertNestedPaths(query, "a", "a.b", "a.b.c");
        assertTerm(leaf, "a.b.c.d", 7L);
    }

    @Test
    void testNestedFieldSkipsObjectAncestors() {
        addField("a", FieldType.NESTED, "nested");
        addField("a.b", FieldType.TEXT, "object");
        addField("a.b.c", FieldType.NESTED, "nested");
        addField("a.b.c.d", FieldType.KEYWORD, "keyword");

        final Query query = buildSingleTerm("a.b.c.d", Condition.EQUALS, "x");

        final Query leaf = assertNestedPaths(query, "a", "a.b.c");
        assertTerm(leaf, "a.b.c.d", "x");
    }

    @Test
    void testNestedFieldSkipsUnknownAncestors() {
        // `a` is not in the field cache at all
        addField("a.b", FieldType.NESTED, "nested");
        addField("a.b.c", FieldType.KEYWORD, "keyword");

        final Query query = buildSingleTerm("a.b.c", Condition.EQUALS, "x");

        final Query leaf = assertNestedPaths(query, "a.b");
        assertTerm(leaf, "a.b.c", "x");
    }

    @Test
    void testObjectFieldIsNotNested() {
        addField("obj", FieldType.TEXT, "object");
        addField("obj.value", FieldType.LONG, "long");

        assertTerm(buildSingleTerm("obj.value", Condition.EQUALS, "3"), "obj.value", 3L);
    }

    @Test
    void testMultiFieldUnderNestedField() {
        addField("user", FieldType.NESTED, "nested");
        addField("user.name", FieldType.TEXT, "text");
        addField("user.name.keyword", FieldType.KEYWORD, "keyword");

        final Query query = buildSingleTerm("user.name.keyword", Condition.EQUALS, "bob");

        final Query leaf = assertNestedPaths(query, "user");
        assertTerm(leaf, "user.name.keyword", "bob");
    }

    @Test
    void testNestedFieldNotEqualsNegatesOutsideNested() {
        addNestedUserFields();

        final Query inner = assertNegated(buildSingleTerm("user.age", Condition.NOT_EQUALS, "30"));

        assertTerm(assertNestedPaths(inner, "user"), "user.age", 30L);
    }

    @Test
    void testNestedFieldExists() {
        addNestedUserFields();

        final Query query = buildSingleTerm("user.age", Condition.EQUALS, "*");

        final Query leaf = assertNestedPaths(query, "user");
        assertThat(leaf.isExists()).isTrue();
        assertThat(leaf.exists().field()).isEqualTo("user.age");
    }

    @Test
    void testNestedFieldNotExists() {
        addNestedUserFields();

        final Query inner = assertNegated(buildSingleTerm("user.age", Condition.NOT_EQUALS, "*"));

        final Query leaf = assertNestedPaths(inner, "user");
        assertThat(leaf.isExists()).isTrue();
    }

    @Test
    void testNestedFieldScalarIn() {
        addNestedUserFields();

        final Query leaf = assertNestedPaths(buildSingleTerm("user.age", Condition.IN, "1,2"), "user");

        assertThat(leaf.isTerms()).isTrue();
        assertThat(leaf.terms().terms().value()).extracting(FieldValue::_get).containsExactly(1L, 2L);
    }

    @Test
    void testNestedFieldRange() {
        addNestedUserFields();

        final Query leaf = assertNestedPaths(buildSingleTerm("user.age", Condition.BETWEEN, "1,2"), "user");

        final UntypedRangeQuery range = assertRange(leaf, "user.age");
        assertThat(rangeValue(range.gte())).isEqualTo(1L);
        assertThat(rangeValue(range.lte())).isEqualTo(2L);
    }

    @Test
    void testNestedFieldStringIn() {
        addNestedUserFields();

        final Query leaf = assertNestedPaths(buildSingleTerm("user.role", Condition.IN, "a,b"), "user");

        // The whole match is wrapped once, rather than each value individually
        assertTerms(leaf, "user.role", "a", "b");
    }

    @Test
    void testNestedFieldRegex() {
        addNestedUserFields();

        final Query leaf = assertNestedPaths(buildSingleTerm("user.role", Condition.MATCHES_REGEX, "a.*"), "user");

        assertThat(leaf.isRegexp()).isTrue();
        assertThat(leaf.regexp().field()).isEqualTo("user.role");
    }

    @Test
    void testNestedFieldInDictionary() {
        addNestedUserFields();
        when(wordListProvider.getWords(DICTIONARY_REF)).thenReturn(new String[]{"a", "b"});

        final Query query = buildSingleTerm(dictionaryTerm("user.role"));

        // The combined dictionary query is wrapped once
        final Query leaf = assertNestedPaths(query, "user");
        assertTerms(leaf, "user.role", "a", "b");
    }

    @Test
    void testNestedTermsOfTheSameObjectAreGrouped() {
        addNestedUserFields();

        // Both terms must match the same user
        final Query query = buildQuery(ExpressionOperator.builder()
                .addTerm(term("user.age", Condition.EQUALS, "30"))
                .addTerm(term("user.role", Condition.EQUALS, "admin"))
                .build());

        final List<Query> groupMust = assertGroup(singleMust(query), "user", 2);
        assertTerm(groupMust.get(0), "user.age", 30L);
        assertTerm(groupMust.get(1), "user.role", "admin");
    }

    @Test
    void testNestedNotEqualsTermIsGroupedWithOtherTermsOfTheSameObject() {
        addNestedUserFields();

        // A user aged 30 who isn't an admin
        final Query query = buildQuery(ExpressionOperator.builder()
                .addTerm(term("user.age", Condition.EQUALS, "30"))
                .addTerm(term("user.role", Condition.NOT_EQUALS, "admin"))
                .build());

        final List<Query> groupMust = assertGroup(singleMust(query), "user", 2);
        assertTerm(groupMust.get(0), "user.age", 30L);
        assertTerm(assertNegated(groupMust.get(1)), "user.role", "admin");
    }

    @Test
    void testNestedTermsAreGroupedApartFromOtherTerms() {
        addNestedUserFields();

        final BoolQuery bool = buildQuery(ExpressionOperator.builder()
                .addTerm(term(ID_FIELD, Condition.EQUALS, "1"))
                .addTerm(term("user.age", Condition.EQUALS, "30"))
                .addTerm(term("user.role", Condition.EQUALS, "admin"))
                .build()).bool();

        assertThat(bool.must()).hasSize(2);
        assertTerm(bool.must().get(0), ID_FIELD, 1L);
        assertGroup(bool.must().get(1), "user", 2);
    }

    @Test
    void testOperatorOfTermsOfTheSameObjectIsGroupedWithThem() {
        addNestedUserFields();

        // A user aged 30 who is an admin or an owner
        final Query query = buildQuery(ExpressionOperator.builder()
                .addTerm(term("user.age", Condition.EQUALS, "30"))
                .addOperator(ExpressionOperator.builder()
                        .op(Op.OR)
                        .addTerm(term("user.role", Condition.EQUALS, "admin"))
                        .addTerm(term("user.role", Condition.EQUALS, "owner"))
                        .build())
                .build());

        final List<Query> groupMust = assertGroup(singleMust(query), "user", 2);
        assertTerm(groupMust.get(0), "user.age", 30L);
        final List<Query> or = groupMust.get(1).bool().should();
        assertThat(or).hasSize(2);
        // Already inside the nested query, so not wrapped again
        assertTerm(or.get(0), "user.role", "admin");
        assertTerm(or.get(1), "user.role", "owner");
    }

    @Test
    void testOperatorMixingObjectsIsNotGrouped() {
        addNestedUserFields();

        final BoolQuery bool = buildQuery(ExpressionOperator.builder()
                .addTerm(term("user.age", Condition.EQUALS, "30"))
                .addOperator(ExpressionOperator.builder()
                        .op(Op.OR)
                        .addTerm(term("user.role", Condition.EQUALS, "admin"))
                        .addTerm(term(ID_FIELD, Condition.EQUALS, "1"))
                        .build())
                .build()).bool();

        // Each user term is wrapped on its own (the order of `must` clauses doesn't matter)
        assertThat(bool.must()).hasSize(2);
        final Query orQuery = bool.must().stream().filter(Query::isBool).findFirst().orElseThrow();
        final Query ageQuery = bool.must().stream().filter(Query::isNested).findFirst().orElseThrow();
        final List<Query> or = orQuery.bool().should();
        assertTerm(assertNestedPaths(or.get(0), "user"), "user.role", "admin");
        assertTerm(or.get(1), ID_FIELD, 1L);
        assertTerm(assertNestedPaths(ageQuery, "user"), "user.age", 30L);
    }

    @Test
    void testObjectsNestedWithinAGroupedObjectAreGrouped() {
        addNestedUserFields();
        addField("user.sessions", FieldType.NESTED, "nested");
        addField("user.sessions.device", FieldType.KEYWORD, "keyword");
        addField("user.sessions.ip", FieldType.IPV4_ADDRESS, "ip");

        // An admin with a session on a phone from 10.0.0.1
        final Query query = buildQuery(ExpressionOperator.builder()
                .addTerm(term("user.role", Condition.EQUALS, "admin"))
                .addTerm(term("user.sessions.device", Condition.EQUALS, "phone"))
                .addTerm(term("user.sessions.ip", Condition.EQUALS, "10.0.0.1"))
                .build());

        final List<Query> userMust = assertGroup(singleMust(query), "user", 2);
        assertTerm(userMust.get(0), "user.role", "admin");
        final List<Query> sessionMust = assertGroup(userMust.get(1), "user.sessions", 2);
        assertTerm(sessionMust.get(0), "user.sessions.device", "phone");
        assertTerm(sessionMust.get(1), "user.sessions.ip", "10.0.0.1");
    }

    @Test
    void testSingleObjectWithinAGroupedObjectWrapsOnlyItsOwnLevel() {
        addNestedUserFields();
        addField("user.sessions", FieldType.NESTED, "nested");
        addField("user.sessions.device", FieldType.KEYWORD, "keyword");

        // An admin with a session on a phone
        final Query query = buildQuery(ExpressionOperator.builder()
                .addTerm(term("user.role", Condition.EQUALS, "admin"))
                .addTerm(term("user.sessions.device", Condition.EQUALS, "phone"))
                .build());

        final List<Query> userMust = assertGroup(singleMust(query), "user", 2);
        assertTerm(userMust.get(0), "user.role", "admin");
        assertTerm(assertNestedPaths(userMust.get(1), "user.sessions"), "user.sessions.device", "phone");
    }

    @Test
    void testNotOperatorDoesNotGroupTermsOfTheSameObject() {
        addNestedUserFields();

        // No user aged 30, and no admin user
        final BoolQuery bool = buildQuery(ExpressionOperator.builder()
                .op(Op.NOT)
                .addTerm(term("user.age", Condition.EQUALS, "30"))
                .addTerm(term("user.role", Condition.EQUALS, "admin"))
                .build()).bool();

        assertThat(bool.mustNot()).hasSize(2);
        assertTerm(assertNestedPaths(bool.mustNot().get(0), "user"), "user.age", 30L);
        assertTerm(assertNestedPaths(bool.mustNot().get(1), "user"), "user.role", "admin");
    }

    @Test
    void testNotOperatorOfAGroupedAndOperator() {
        addNestedUserFields();

        // No user who is both aged 30 and an admin
        final BoolQuery bool = buildQuery(ExpressionOperator.builder()
                .op(Op.NOT)
                .addOperator(ExpressionOperator.builder()
                        .addTerm(term("user.age", Condition.EQUALS, "30"))
                        .addTerm(term("user.role", Condition.EQUALS, "admin"))
                        .build())
                .build()).bool();

        assertThat(bool.mustNot()).hasSize(1);
        assertGroup(singleMust(bool.mustNot().getFirst()), "user", 2);
    }

    @Test
    void testOrOperatorDoesNotGroupTermsOfTheSameObject() {
        addNestedUserFields();

        // Grouping would make no difference to the result
        final BoolQuery bool = buildQuery(ExpressionOperator.builder()
                .op(Op.OR)
                .addTerm(term("user.age", Condition.EQUALS, "30"))
                .addTerm(term("user.role", Condition.EQUALS, "admin"))
                .build()).bool();

        assertThat(bool.should()).hasSize(2);
        assertTerm(assertNestedPaths(bool.should().get(0), "user"), "user.age", 30L);
        assertTerm(assertNestedPaths(bool.should().get(1), "user"), "user.role", "admin");
    }

    @Test
    void testDisabledTermIsNotGrouped() {
        addNestedUserFields();

        final Query query = buildQuery(ExpressionOperator.builder()
                .addTerm(term("user.age", Condition.EQUALS, "30"))
                .addTerm(ExpressionTerm.builder()
                        .field("user.role")
                        .condition(Condition.EQUALS)
                        .value("admin")
                        .enabled(false)
                        .build())
                .build());

        assertTerm(assertNestedPaths(singleMust(query), "user"), "user.age", 30L);
    }

    // --------------------------------------------------------------------------------
    // Invalid input
    // --------------------------------------------------------------------------------

    @ParameterizedTest
    @ValueSource(strings = {ID_FIELD, INTEGER_FIELD, LONG_FIELD})
    void testUnparseableWholeNumber(final String field) {
        for (final String value : List.of("abc", "1.5", "1e3", "12abc")) {
            assertThatThrownBy(() -> buildSingleTerm(field, Condition.EQUALS, value))
                    .isInstanceOf(NumberFormatException.class)
                    .hasMessage("Expected a numeric value for field \"" + field +
                                "\" but was given string \"" + value + "\"");
        }
    }

    @Test
    void testUnparseableFloat() {
        assertThatThrownBy(() -> buildSingleTerm(FLOAT_FIELD, Condition.EQUALS, "abc"))
                .isInstanceOf(NumberFormatException.class)
                .hasMessage("Expected a decimal (float) value for field \"" + FLOAT_FIELD +
                            "\" but was given string \"abc\"");
    }

    @Test
    void testUnparseableDouble() {
        assertThatThrownBy(() -> buildSingleTerm(DOUBLE_FIELD, Condition.GREATER_THAN, "1.2.3"))
                .isInstanceOf(NumberFormatException.class)
                .hasMessage("Expected a decimal (double) value for field \"" + DOUBLE_FIELD +
                            "\" but was given string \"1.2.3\"");
    }

    // The reason says what is wrong with the value.
    @ParameterizedTest
    @CsvSource(delimiter = '|', quoteCharacter = '"', value = {
            "not a date|'date' is not expected here",
            "2021-13-45T00:00:00.000Z|'2021-13-45T00:00:00.000Z' is not a date and time that there is, from the year 1 "
            + "to 9999",
            "yesterday|A date is worked out once, so can't name a field, as 'yesterday' does"})
    void testUnparseableDate(final String value, final String reason) {
        assertThatThrownBy(() -> buildSingleTerm(DATE_FIELD, Condition.EQUALS, value))
                .isInstanceOf(RuntimeException.class)
                .hasMessage("Expected a standard date value for field \"" + DATE_FIELD +
                            "\" but was given string \"" + value + "\": " + reason);
    }

    @ParameterizedTest
    @ValueSource(strings = {"abc", "1.2.3", "1.2.3.4.5", "1234.1.1.1", "1.2.3.a", "::1"})
    void testUnparseableIpAddress(final String value) {
        assertThatThrownBy(() -> buildSingleTerm(IP_FIELD, Condition.EQUALS, value))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage("Invalid IPv4 address format: " + value + " for field \"" + IP_FIELD + "\"");
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "256.1.1.1", "1.256.1.1", "1.1.256.1", "1.1.1.256", "1.2.3.999", "999.999.999.999",
            "10.0.0.0/33", "10.0.0.0/99", "256.0.0.0/8",
            "+1.2.3.4", "-1.2.3.4", "1.2.3.-4", "1.2.3.4/-1", "1.2.3.4/", "1.2.3.4/100",
            "01.2.3.4", "1.2.3.010", "1.2.3.4/08", "1.2.3.4/00"})
    void testOutOfRangeIpAddress(final String value) {
        assertThatThrownBy(() -> buildSingleTerm(IP_FIELD, Condition.EQUALS, value))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage("Invalid IPv4 address format: " + value + " for field \"" + IP_FIELD + "\"");
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "0.0.0.0", "255.255.255.255", "0.255.0.255", "10.0.0.0/0", "10.0.0.0/8", "10.0.0.0/32",
            "192.168.1.1/24"})
    void testBoundaryIpAddress(final String value) {
        assertTerm(buildSingleTerm(IP_FIELD, Condition.EQUALS, value), IP_FIELD, value);
    }

    @Test
    void testOutOfRangeIpAddressInDictionary() {
        when(wordListProvider.getWords(DICTIONARY_REF)).thenReturn(new String[]{"10.0.0.1", "10.0.0.256"});

        assertThatThrownBy(() -> buildSingleTerm(dictionaryTerm(IP_FIELD)))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage("Invalid IPv4 address format: 10.0.0.256 for field \"" + IP_FIELD + "\"");
    }

    @Test
    void testUnparseableValueInList() {
        assertThatThrownBy(() -> buildSingleTerm(LONG_FIELD, Condition.IN, "1, two, 3"))
                .isInstanceOf(NumberFormatException.class)
                .hasMessageContaining("\"two\"");
    }

    @Test
    void testUnparseableDictionaryWord() {
        when(wordListProvider.getWords(DICTIONARY_REF)).thenReturn(new String[]{"1", "two"});

        assertThatThrownBy(() -> buildSingleTerm(dictionaryTerm(LONG_FIELD)))
                .isInstanceOf(NumberFormatException.class)
                .hasMessageContaining("\"two\"");
    }

    @ParameterizedTest
    @ValueSource(strings = {"1", "1,2,3", "1,,"})
    void testBetweenWithWrongNumberOfValues(final String value) {
        final int count = (int) Arrays.stream(value.split(",")).filter(s -> !s.isBlank()).count();

        assertThatThrownBy(() -> buildSingleTerm(LONG_FIELD, Condition.BETWEEN, value))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage("Two values needed for between query. Only " + count + " provided");
    }

    @Test
    void testUnknownField() {
        assertThatThrownBy(() -> buildSingleTerm("nope", Condition.EQUALS, "x"))
                .isInstanceOf(SearchException.class)
                .hasMessage("Field not found in index: nope");
    }

    @Test
    void testNonElasticField() {
        indexFieldCache.put("other", mock(IndexField.class));

        assertThatThrownBy(() -> buildSingleTerm("other", Condition.EQUALS, "x"))
                .isInstanceOf(SearchException.class)
                .hasMessage("Field not found in index: other");
    }

    @ParameterizedTest
    @ValueSource(strings = {"", "   "})
    void testFieldNotSet(final String field) {
        assertThatThrownBy(() -> buildSingleTerm(field, Condition.EQUALS, "x"))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage("Field not set");
    }

    @Test
    void testNullField() {
        assertThatThrownBy(() -> buildSingleTerm(null, Condition.EQUALS, "x"))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage("Field not set");
    }

    @Test
    void testDictionaryNotSet() {
        final ExpressionTerm term = ExpressionTerm.builder()
                .field(KEYWORD_FIELD)
                .condition(Condition.IN_DICTIONARY)
                .value("dict")
                .build();

        assertThatThrownBy(() -> buildSingleTerm(term))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage("Dictionary not set for field: " + KEYWORD_FIELD);
    }

    @Test
    void testDictionaryNotSetWithoutValue() {
        final ExpressionTerm term = ExpressionTerm.builder()
                .field(KEYWORD_FIELD)
                .condition(Condition.IN_DICTIONARY)
                .build();

        assertThatThrownBy(() -> buildSingleTerm(term))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage("Dictionary not set for field: " + KEYWORD_FIELD);
    }

    @Test
    void testDictionaryWithoutValue() {
        when(wordListProvider.getWords(DICTIONARY_REF)).thenReturn(new String[]{"a"});
        final ExpressionTerm term = ExpressionTerm.builder()
                .field(KEYWORD_FIELD)
                .condition(Condition.IN_DICTIONARY)
                .docRef(DICTIONARY_REF)
                .build();

        // The Lucene builder only requires the dictionary reference, not a value
        assertTerms(buildSingleTerm(term), KEYWORD_FIELD, "a");
    }

    // --------------------------------------------------------------------------------
    // Parameter sources
    // --------------------------------------------------------------------------------

    static Stream<ScalarCase> scalarCases() {
        return Stream.of(
                new ScalarCase(ID_FIELD, "1", "2", 1L, 2L),
                new ScalarCase(INTEGER_FIELD, "10", "20", 10L, 20L),
                new ScalarCase(LONG_FIELD, "9000000000", "9000000001", 9000000000L, 9000000001L),
                // The second value is beyond the range of a long, so is passed on as its decimal string
                new ScalarCase(UNSIGNED_LONG_FIELD, "9223372036854775807", "18446744073709551615",
                        9223372036854775807L, "18446744073709551615"),
                // Versions are passed on as they are, for Elasticsearch to compare by precedence
                new ScalarCase(VERSION_FIELD, "1.2.0", "10.0.0", "1.2.0", "10.0.0"),
                new ScalarCase(FLOAT_FIELD, "1.5", "2.25", 1.5D, 2.25D),
                new ScalarCase(DOUBLE_FIELD, "1.1", "2.2", 1.1D, 2.2D),
                new ScalarCase(DATE_FIELD, DATE_1, DATE_2, DATE_1_MS, DATE_2_MS),
                new ScalarCase(IP_FIELD, "192.168.1.1", "192.168.1.20", "192.168.1.1", "192.168.1.20"));
    }

    static Stream<Arguments> scalarTypeConditionMatrix() {
        return scalarCases().flatMap(scalarCase -> SCALAR_CONDITIONS.stream()
                .map(condition -> Arguments.of(scalarCase, condition)));
    }

    static Stream<Arguments> scalarTypeUnsupportedConditionMatrix() {
        return scalarCases().flatMap(scalarCase -> EnumSet.complementOf(supported(SCALAR_CONDITIONS))
                .stream()
                .map(condition -> Arguments.of(scalarCase, condition)));
    }

    // The conditions of a kind of field, with is null and is not null, and has, which is Elasticsearch's own search
    // of a text field and Stroom's check of any other.
    private static EnumSet<Condition> supported(final Set<Condition> conditions) {
        final EnumSet<Condition> supported = EnumSet.copyOf(conditions);
        supported.addAll(NULL_CONDITIONS);
        supported.add(Condition.HAS);
        supported.add(Condition.HAS_CASE_SENSITIVE);
        return supported;
    }

    static Stream<Arguments> stringTypeUnsupportedConditionMatrix() {
        final Stream<Arguments> stringFields = Stream.of(TEXT_FIELD, KEYWORD_FIELD, WILDCARD_FIELD)
                .flatMap(field -> EnumSet.complementOf(supported(STRING_CONDITIONS))
                        .stream()
                        .map(condition -> Arguments.of(field, condition)));
        // A boolean field is only compared with one of its two values, so IN, IN_DICTIONARY and MATCHES_REGEX
        // aren't supported
        final Stream<Arguments> booleanField = EnumSet.complementOf(supported(BOOLEAN_CONDITIONS))
                .stream()
                .map(condition -> Arguments.of(BOOLEAN_FIELD, condition));
        return Stream.concat(stringFields, booleanField);
    }

    // --------------------------------------------------------------------------------
    // Field settings and virtual fields
    // --------------------------------------------------------------------------------

    @Test
    void testVirtualFieldEquals() {
        givenVirtualField();

        final Query groupQuery = buildSingleTerm(VIRTUAL_FIELD, Condition.EQUALS, "db");

        // The group's expression replaces the term
        assertTerm(singleMust(groupQuery), KEYWORD_FIELD, "db1");
    }

    @Test
    void testVirtualFieldEqualsQuotedGroupName() {
        givenVirtualField();

        assertTerm(singleMust(buildSingleTerm(VIRTUAL_FIELD, Condition.EQUALS, "\"db\"")), KEYWORD_FIELD, "db1");
    }

    @Test
    void testVirtualFieldNotEquals() {
        givenVirtualField();

        final Query inner = assertNegated(buildSingleTerm(VIRTUAL_FIELD, Condition.NOT_EQUALS, "db"));

        assertTerm(singleMust(inner), KEYWORD_FIELD, "db1");
    }

    @Test
    void testVirtualFieldIn() {
        givenVirtualField();

        final Query query = buildSingleTerm(VIRTUAL_FIELD, Condition.IN, "db, web");

        // The groups' expressions are ORed
        final List<Query> should = query.bool().should();
        assertThat(should).hasSize(2);
        assertTerm(singleMust(should.get(0)), KEYWORD_FIELD, "db1");
        final List<Query> webShould = should.get(1).bool().should();
        assertTerm(webShould.get(0), KEYWORD_FIELD, "web1");
        assertTerms(webShould.get(1), KEYWORD_FIELD, "web2", "web3");
    }

    @Test
    void testVirtualFieldInDictionary() {
        givenVirtualField();
        when(wordListProvider.getWords(DICTIONARY_REF)).thenReturn(new String[]{" db ", ""});

        assertTerm(singleMust(buildSingleTerm(dictionaryTerm(VIRTUAL_FIELD))), KEYWORD_FIELD, "db1");
    }

    @Test
    void testVirtualFieldUnknownGroup() {
        givenVirtualField();

        assertThatThrownBy(() -> buildSingleTerm(VIRTUAL_FIELD, Condition.EQUALS, "mail"))
                .isInstanceOf(SearchException.class)
                .hasMessage("Unknown group 'mail' for virtual field '" + VIRTUAL_FIELD + "'");
    }

    @Test
    void testVirtualFieldUnsupportedCondition() {
        givenVirtualField();

        assertThatThrownBy(() -> buildSingleTerm(VIRTUAL_FIELD, Condition.MATCHES_REGEX, "d.*"))
                .isInstanceOf(UnsupportedOperationException.class);
    }

    @Test
    void testVirtualFieldGroupUsingNonKeywordField() {
        givenVirtualField(new ElasticVirtualFieldGroup("text", and(term(TEXT_FIELD, Condition.EQUALS, "x"))));

        assertThatThrownBy(() -> buildSingleTerm(VIRTUAL_FIELD, Condition.EQUALS, "text"))
                .isInstanceOf(SearchException.class)
                .hasMessageContaining("uses field '" + TEXT_FIELD + "', which is not a keyword field");
    }

    @Test
    void testVirtualFieldGroupUsingVirtualField() {
        givenVirtualField(new ElasticVirtualFieldGroup("self", and(term(VIRTUAL_FIELD, Condition.EQUALS, "db"))));

        assertThatThrownBy(() -> buildSingleTerm(VIRTUAL_FIELD, Condition.EQUALS, "self"))
                .isInstanceOf(SearchException.class)
                .hasMessageContaining("which is not a keyword field");
    }

    @Test
    void testVirtualFieldGroupWithNoConditions() {
        givenVirtualField(new ElasticVirtualFieldGroup("empty", ExpressionOperator.builder()
                .addTerm(ExpressionTerm.builder()
                        .field(KEYWORD_FIELD)
                        .condition(Condition.EQUALS)
                        .value("x")
                        .enabled(false)
                        .build())
                .build()));

        assertThatThrownBy(() -> buildSingleTerm(VIRTUAL_FIELD, Condition.EQUALS, "empty"))
                .isInstanceOf(SearchException.class)
                .hasMessage("Group 'empty' of virtual field '" + VIRTUAL_FIELD + "' has no conditions");
    }

    @Test
    void testVirtualFieldGroupMayUseDisabledField() {
        givenVirtualField();
        indexDoc = indexDoc.copy()
                .fieldSettings(List.of(
                        indexDoc.findFieldSettings(VIRTUAL_FIELD),
                        ElasticIndexFieldSettings.builder(KEYWORD_FIELD).enabled(false).build()))
                .build();

        // Users see only the virtual field, but its groups still use the disabled field
        assertTerm(singleMust(buildSingleTerm(VIRTUAL_FIELD, Condition.EQUALS, "db")), KEYWORD_FIELD, "db1");
        assertThatThrownBy(() -> buildSingleTerm(KEYWORD_FIELD, Condition.EQUALS, "db1"))
                .isInstanceOf(SearchException.class)
                .hasMessageContaining("is disabled");
    }

    @Test
    void testFieldsOfTheDocTakePrecedenceOverTheCache() {
        // The cache still holds a virtual field, but the mapping now has a field of the same name
        givenVirtualField();
        final ElasticIndexField mapped = ElasticIndexField.builder()
                .fldName(VIRTUAL_FIELD)
                .fldType(FieldType.KEYWORD)
                .nativeType("keyword")
                .build();
        indexDoc = indexDoc.copy().fields(List.of(mapped)).build();

        assertTerm(buildSingleTerm(VIRTUAL_FIELD, Condition.EQUALS, "db"), VIRTUAL_FIELD, "db");
    }

    @Test
    void testVirtualFieldFoundFromSettingsWhenNotCached() {
        givenVirtualField();
        indexFieldCache.put(VIRTUAL_FIELD, null);
        indexDoc = indexDoc.copy()
                .fields(List.of((ElasticIndexField) indexFieldCache.get(null, KEYWORD_FIELD)))
                .build();

        assertTerm(singleMust(buildSingleTerm(VIRTUAL_FIELD, Condition.EQUALS, "db")), KEYWORD_FIELD, "db1");
    }

    @Test
    void testDisabledVirtualField() {
        givenVirtualField();
        indexDoc = indexDoc.copy()
                .fieldSettings(List.of(indexDoc.findFieldSettings(VIRTUAL_FIELD).copy().enabled(false).build()))
                .build();

        assertThatThrownBy(() -> buildSingleTerm(VIRTUAL_FIELD, Condition.EQUALS, "db"))
                .isInstanceOf(SearchException.class)
                .hasMessage("Field '" + VIRTUAL_FIELD + "' is disabled in " + INDEX_NAME);
    }

    @Test
    void testDisabledField() {
        indexDoc = indexDoc.copy()
                .fieldSettings(List.of(ElasticIndexFieldSettings.builder(KEYWORD_FIELD).enabled(false).build()))
                .build();

        assertThatThrownBy(() -> buildSingleTerm(KEYWORD_FIELD, Condition.EQUALS, "abc"))
                .isInstanceOf(SearchException.class)
                .hasMessage("Field '" + KEYWORD_FIELD + "' is disabled in " + INDEX_NAME);
    }

    @Test
    void testMultiFieldOfDisabledField() {
        indexFieldCache.put("title.keyword", ElasticIndexField.builder()
                .fldName("title.keyword")
                .fldType(FieldType.KEYWORD)
                .nativeType("keyword")
                .multiFieldParent(TEXT_FIELD)
                .build());
        indexDoc = indexDoc.copy()
                .fieldSettings(List.of(ElasticIndexFieldSettings.builder(TEXT_FIELD).enabled(false).build()))
                .build();

        assertThatThrownBy(() -> buildSingleTerm("title.keyword", Condition.EQUALS, "abc"))
                .isInstanceOf(SearchException.class)
                .hasMessage("Field 'title.keyword' is disabled in " + INDEX_NAME);
    }

    @Test
    void testFieldWithConflictingTypes() {
        indexFieldCache.put("port", ElasticIndexField.builder()
                .fldName("port")
                .fldType(FieldType.LONG)
                .nativeType("long")
                .conflictingTypes(Map.of("a", "long", "b", "keyword"))
                .build());

        assertThatThrownBy(() -> buildSingleTerm("port", Condition.EQUALS, "80"))
                .isInstanceOf(SearchException.class)
                .hasMessageContaining("Field 'port' has conflicting types");
    }

    // JSON can't be searched by the index, so a where on it is refused, saying to pick from it in a filter.
    @Test
    void testJsonFieldIsRefusedInAWhere() {
        indexFieldCache.put("user", ElasticIndexField.builder()
                .fldName("user")
                .fldType(FieldType.JSON)
                .nativeType("object")
                .build());

        assertThatThrownBy(() -> buildSingleTerm("user", Condition.EQUALS, "bob"))
                .isInstanceOf(SearchException.class)
                .hasMessage("Field 'user' holds JSON, which the index can't search, so it can't be used in a "
                            + "where or a query's expression. Pick a value out of it in a filter or a column "
                            + "instead, as in: filter user['name'] = 'value'");
        assertThatThrownBy(() -> buildSingleTerm(typed("user", Condition.EQUALS, "'bob'")))
                .isInstanceOf(SearchException.class)
                .hasMessageContaining("holds JSON");

        // A name StroomQL can't write as it is gets no example to copy
        indexFieldCache.put("event data", ElasticIndexField.builder()
                .fldName("event data")
                .fldType(FieldType.JSON)
                .nativeType("object")
                .build());
        assertThatThrownBy(() -> buildSingleTerm("event data", Condition.EQUALS, "bob"))
                .isInstanceOf(SearchException.class)
                .hasMessageEndingWith("Pick a value out of it in a filter or a column instead");
    }

    // --------------------------------------------------------------------------------
    // Typed terms, as StroomQL writes, and Stroom's check
    // --------------------------------------------------------------------------------

    // A typed term on a keyword field compares its exact value, so a * or a quote is itself, and the index finds just
    // the right rows.
    @Test
    void typedKeywordEqualsIsItsExactValue() {
        final ExpressionTerm term = typed(KEYWORD_FIELD, Condition.EQUALS, "'a*'");

        assertTerm(buildSingleTerm(term), KEYWORD_FIELD, "a*");
        assertThat(createBuilder().plan().kind(term)).isEqualTo(IndexSearchPlan.Kind.EXACT);
    }

    @Test
    void typedKeywordInIsItsExactValues() {
        final ExpressionTerm term = typed(KEYWORD_FIELD, Condition.IN, "('a, b', '\"c\"')");

        assertTerms(buildSingleTerm(term), KEYWORD_FIELD, "a, b", "\"c\"");
        assertThat(createBuilder().plan().kind(term)).isEqualTo(IndexSearchPlan.Kind.EXACT);
    }

    // != finds the rows with no value too, so Stroom checks it.
    @Test
    void typedKeywordNotEqualsIsNarrowed() {
        final ExpressionTerm term = typed(KEYWORD_FIELD, Condition.NOT_EQUALS, "'a'");

        assertTerm(assertNegated(buildSingleTerm(term)), KEYWORD_FIELD, "a");
        assertThat(createBuilder().plan().kind(term)).isEqualTo(IndexSearchPlan.Kind.NARROWED);
    }

    // An option that ignores case finds more rows, which Stroom checks.
    @Test
    void typedKeywordThatIgnoresCaseIsNarrowed() {
        final ExpressionTerm term = ExpressionTerm.builder()
                .field(KEYWORD_FIELD)
                .condition(Condition.EQUALS)
                .literal("'a'")
                .options(Map.of(ElasticQueryOptionSets.CASE_INSENSITIVE, "true"))
                .build();

        assertThat(createBuilder().plan().kind(term)).isEqualTo(IndexSearchPlan.Kind.NARROWED);
    }

    // A text field finds the rows with the words of the text, which Stroom checks for the whole value.
    @Test
    void typedTextEqualsIsNarrowedByItsWords() {
        final ExpressionTerm term = typed(TEXT_FIELD, Condition.EQUALS, "'Login failed: bob'");

        final Query query = buildSingleTerm(term);
        assertThat(query.isMatch()).isTrue();
        assertThat(query.match().query().stringValue()).isEqualTo("Login failed: bob");
        assertThat(createBuilder().plan().kind(term)).isEqualTo(IndexSearchPlan.Kind.NARROWED);
    }

    // Text of which the analyser makes no word, as a stop word, finds every row, which Stroom checks.
    @Test
    void typedTextWithNoWordsFindsEveryRow() {
        final ExpressionTerm noWords = typed(TEXT_FIELD, Condition.EQUALS, "'::'");

        assertThat(buildSingleTerm(noWords).match().zeroTermsQuery()).isEqualTo(ZeroTermsQuery.All);
        assertThat(createBuilder().plan().kind(noWords)).isEqualTo(IndexSearchPlan.Kind.NARROWED);
    }

    // != on a text field finds fewer than the right rows, so is left to Stroom's check, and the index finds every
    // row for it.
    @Test
    void typedTextNotEqualsIsLeftToTheCheck() {
        final ExpressionTerm notEqual = typed(TEXT_FIELD, Condition.NOT_EQUALS, "'bob'");

        assertThat(createBuilder().plan().kind(notEqual)).isEqualTo(IndexSearchPlan.Kind.CHECKED);
        assertThat(buildQuery(and(notEqual)).isMatchAll()).isTrue();
    }

    // An empty value is a value, which only an empty keyword has.
    @Test
    void typedEmptyKeywordIsItsExactValue() {
        assertTerm(buildSingleTerm(typed(KEYWORD_FIELD, Condition.EQUALS, "''")), KEYWORD_FIELD, "");
    }

    // A normalizer changes the indexed values, so a term finds more rows than its exact value.
    @Test
    void typedKeywordWithANormalizerIsNarrowed() {
        addField("user", FieldType.KEYWORD, "keyword", Map.of("normalizer", "lowercase"));

        assertThat(createBuilder().plan().kind(typed("user", Condition.EQUALS, "'Bob'")))
                .isEqualTo(IndexSearchPlan.Kind.NARROWED);
        assertThat(createBuilder().plan().kind(typed("user", Condition.NOT_EQUALS, "'Bob'")))
                .isEqualTo(IndexSearchPlan.Kind.CHECKED);
    }

    // A value longer than ignore_above isn't indexed, so a term of it is left to the check, as is is not null.
    @Test
    void typedKeywordLongerThanIgnoreAboveIsLeftToTheCheck() {
        addField("path", FieldType.KEYWORD, "keyword", Map.of("ignore_above", "5"));
        final IndexSearchPlan plan = createBuilder().plan();

        assertThat(plan.kind(typed("path", Condition.EQUALS, "'abcde'"))).isEqualTo(IndexSearchPlan.Kind.EXACT);
        assertThat(plan.kind(typed("path", Condition.EQUALS, "'abcdef'"))).isEqualTo(IndexSearchPlan.Kind.CHECKED);
        assertThat(plan.kind(ExpressionTerm.builder().field("path").condition(Condition.IS_NULL).build()))
                .isEqualTo(IndexSearchPlan.Kind.NARROWED);
        assertThat(plan.kind(ExpressionTerm.builder().field("path").condition(Condition.IS_NOT_NULL).build()))
                .isEqualTo(IndexSearchPlan.Kind.CHECKED);
    }

    // A constant keyword is searched by its exact values, and a version by them too, but narrowed, as Elasticsearch
    // compares versions by their precedence.
    @Test
    void typedConstantKeywordAndVersionAreTermQueries() {
        addField("kind", FieldType.KEYWORD, "constant_keyword");
        final ExpressionTerm constant = typed("kind", Condition.IN, "('a, b', 'NOT x')");
        final ExpressionTerm version = typed(VERSION_FIELD, Condition.EQUALS, "'abc'");

        assertTerms(buildSingleTerm(constant), "kind", "a, b", "NOT x");
        assertThat(createBuilder().plan().kind(constant)).isEqualTo(IndexSearchPlan.Kind.EXACT);
        assertTerm(buildSingleTerm(version), VERSION_FIELD, "abc");
        assertThat(createBuilder().plan().kind(version)).isEqualTo(IndexSearchPlan.Kind.NARROWED);
    }

    // Is null has no meaning for a virtual field, which has only groups.
    @Test
    void isNullOnAVirtualFieldIsRefused() {
        givenVirtualField();

        assertThatThrownBy(() -> buildSingleTerm(ExpressionTerm.builder()
                .field(VIRTUAL_FIELD)
                .condition(Condition.IS_NULL)
                .build()))
                .isInstanceOf(SearchException.class)
                .hasMessageContaining("can't be compared with null");
    }

    // Is null finds the rows where the field doesn't exist, exactly.
    @Test
    void isNullIsWhetherTheFieldExists() {
        final ExpressionTerm isNull = ExpressionTerm.builder()
                .field(KEYWORD_FIELD)
                .condition(Condition.IS_NULL)
                .build();
        final ExpressionTerm isNotNull = ExpressionTerm.builder()
                .field(LONG_FIELD)
                .condition(Condition.IS_NOT_NULL)
                .build();

        assertThat(assertNegated(buildSingleTerm(isNull)).exists().field()).isEqualTo(KEYWORD_FIELD);
        assertThat(buildSingleTerm(isNotNull).exists().field()).isEqualTo(LONG_FIELD);
        assertThat(createBuilder().plan().kind(isNull)).isEqualTo(IndexSearchPlan.Kind.EXACT);
    }

    // A condition item is left to Stroom's check, not refused.
    @Test
    void conditionItemIsLeftToTheCheck() {
        final ExpressionOperator where = ExpressionOperator.builder()
                .addItem(ExpressionCondition.builder().expression("lowerCase(tag) = 'a'").build())
                .addTerm(typed(LONG_FIELD, Condition.EQUALS, "5"))
                .build();

        assertTerm(singleMust(buildQuery(where)), LONG_FIELD, 5L);
    }

    private static ExpressionTerm typed(final String field, final Condition condition, final String literal) {
        return ExpressionTerm.builder().field(field).condition(condition).literal(literal).build();
    }

    private void givenVirtualField() {
        givenVirtualField(
                new ElasticVirtualFieldGroup("web", ExpressionOperator.builder()
                        .op(Op.OR)
                        .addTerm(term(KEYWORD_FIELD, Condition.EQUALS, "web1"))
                        .addTerm(term(KEYWORD_FIELD, Condition.IN, "web2,web3"))
                        .build()),
                new ElasticVirtualFieldGroup("db", and(term(KEYWORD_FIELD, Condition.EQUALS, "db1"))));
    }

    private void givenVirtualField(final ElasticVirtualFieldGroup... groups) {
        indexFieldCache.put(VIRTUAL_FIELD, ElasticSearchProvider.createVirtualField(VIRTUAL_FIELD));
        indexDoc = indexDoc.copy()
                .fieldSettings(List.of(ElasticIndexFieldSettings.builder(VIRTUAL_FIELD)
                        .virtualGroups(List.of(groups))
                        .build()))
                .build();
    }

    // --------------------------------------------------------------------------------
    // Helpers
    // --------------------------------------------------------------------------------

    private void addField(final String name, final FieldType fieldType, final String nativeType) {
        addField(name, fieldType, nativeType, null);
    }

    private void addField(final String name,
                          final FieldType fieldType,
                          final String nativeType,
                          final Map<String, String> mappingParameters) {
        indexFieldCache.put(name, ElasticIndexField.builder()
                .fldName(name)
                .fldType(fieldType)
                .nativeType(nativeType)
                .mappingParameters(mappingParameters)
                .build());
    }

    private void addNestedUserFields() {
        addField("user", FieldType.NESTED, "nested");
        addField("user.age", FieldType.LONG, "long");
        addField("user.role", FieldType.KEYWORD, "keyword");
    }

    private SearchExpressionQueryBuilder createBuilder() {
        return new SearchExpressionQueryBuilder(
                () -> aiService,
                indexDoc,
                indexFieldCache,
                wordListProvider,
                DateTimeSettings.builder().build());
    }

    private SearchExpressionQueryBuilder createBuilderWithVectorModel() {
        return createBuilderWithVectorModel(0);
    }

    private SearchExpressionQueryBuilder createBuilderWithVectorModel(final int nearestNeighbourCount) {
        final EmbeddingModel embeddingModel = mock(EmbeddingModel.class);
        when(embeddingModel.embed(any(String.class)))
                .thenReturn(Response.from(Embedding.from(new float[]{0.25F, 0.5F})));
        return createBuilderWithVectorModel(embeddingModel, nearestNeighbourCount);
    }

    private SearchExpressionQueryBuilder createBuilderWithVectorModel(final EmbeddingModel embeddingModel) {
        return createBuilderWithVectorModel(embeddingModel, 0);
    }

    private SearchExpressionQueryBuilder createBuilderWithVectorModel(final EmbeddingModel embeddingModel,
                                                                      final int nearestNeighbourCount) {
        indexDoc = indexDoc.copy()
                .fieldSettings(List.of(ElasticIndexFieldSettings.builder(DENSE_VECTOR_FIELD)
                        .denseVector(new ElasticDenseVectorSettings(
                                DenseVectorFieldConfig.builder()
                                        .embeddingModelRef(MODEL_REF)
                                        .nearestNeighbourCount(nearestNeighbourCount)
                                        .build(),
                                null,
                                null))
                        .build()))
                .build();
        final OpenAIModelDoc modelDoc = mock(OpenAIModelDoc.class);
        when(aiService.getOpenAIModelDoc(MODEL_REF)).thenReturn(modelDoc);
        when(aiService.getEmbeddingModel(modelDoc)).thenReturn(embeddingModel);
        return createBuilder();
    }

    private Query buildQuery(final ExpressionOperator expression) {
        return createBuilder().buildQuery(expression).getQuery();
    }

    /// Builds a query from an `AND` operator containing a single term and returns the term's query.
    private Query buildSingleTerm(final String field, final Condition condition, final String value) {
        return buildSingleTerm(term(field, condition, value));
    }

    private Query buildSingleTerm(final ExpressionTerm term) {
        return singleMust(buildQuery(and(term)));
    }

    private static ExpressionOperator and(final ExpressionTerm term) {
        return ExpressionOperator.builder().op(Op.AND).addTerm(term).build();
    }

    private static ExpressionTerm term(final String field, final Condition condition, final String value) {
        return ExpressionTerm.builder().field(field).condition(condition).value(value).build();
    }

    private static ExpressionTerm termWithOptions(final String field,
                                                  final Condition condition,
                                                  final String value,
                                                  final Map<String, String> options) {
        return ExpressionTerm.builder().field(field).condition(condition).value(value).options(options).build();
    }

    private static ExpressionTerm dictionaryTerm(final String field) {
        return ExpressionTerm.builder()
                .field(field)
                .condition(Condition.IN_DICTIONARY)
                .value(DICTIONARY_REF.getName())
                .docRef(DICTIONARY_REF)
                .build();
    }

    private static ExpressionTerm disabled(final ExpressionTerm term) {
        return term.copy().enabled(false).build();
    }

    private static Query singleMust(final Query query) {
        assertThat(query.isBool()).as("Root query is a bool query").isTrue();
        final BoolQuery bool = query.bool();
        assertThat(bool.should()).isEmpty();
        assertThat(bool.mustNot()).isEmpty();
        assertThat(bool.must()).hasSize(1);
        return bool.must().getFirst();
    }

    private static void assertEmptyBool(final Query query) {
        assertThat(query.isBool()).isTrue();
        assertThat(query.bool().must()).isEmpty();
        assertThat(query.bool().should()).isEmpty();
        assertThat(query.bool().mustNot()).isEmpty();
    }

    private static void assertTerm(final Query query, final String field, final Object expectedValue) {
        assertThat(query.isTerm()).as("Is a term query").isTrue();
        final TermQuery termQuery = query.term();
        assertThat(termQuery.field()).isEqualTo(field);
        assertThat(termQuery.value()._get()).isEqualTo(expectedValue);
    }

    private static void assertTerms(final Query query, final String field, final String... expectedValues) {
        assertThat(query.isTerms()).as("Is a terms query").isTrue();
        assertThat(query.terms().field()).isEqualTo(field);
        assertThat(query.terms().terms().value())
                .extracting(FieldValue::stringValue)
                .containsExactly(expectedValues);
    }

    private static void assertWildcard(final Query query, final String field, final String expectedValue) {
        assertThat(query.isWildcard()).as("Is a wildcard query").isTrue();
        final WildcardQuery wildcard = query.wildcard();
        assertThat(wildcard.field()).isEqualTo(field);
        assertThat(wildcard.value()).isEqualTo(expectedValue);
        assertThat(wildcard.caseInsensitive()).as("Wildcards are case-sensitive by default").isNull();
    }

    private static void assertQueryString(final Query query, final String field, final String expectedValue) {
        assertThat(query.isQueryString()).as("Is a query_string query").isTrue();
        final QueryStringQuery queryString = query.queryString();
        assertThat(queryString.fields()).containsExactly(field);
        assertThat(queryString.query()).isEqualTo(expectedValue);
        assertThat(queryString.analyzeWildcard()).isTrue();
    }

    private static UntypedRangeQuery assertRange(final Query query, final String field) {
        assertThat(query.isRange()).as("Is a range query").isTrue();
        final UntypedRangeQuery range = query.range().untyped();
        assertThat(range.field()).isEqualTo(field);
        return range;
    }

    private static Object rangeValue(final JsonData jsonData) {
        assertThat(jsonData).isNotNull();
        return jsonData.to(FieldValue.class)._get();
    }

    /// Asserts the query is the `match_all AND NOT x` form produced for negated conditions and
    /// returns the negated query `x`.
    private static Query assertNegated(final Query query) {
        assertThat(query.isBool()).as("Is a negated bool query").isTrue();
        final BoolQuery bool = query.bool();
        assertThat(bool.must()).isEmpty();
        assertThat(bool.should()).hasSize(1);
        assertThat(bool.should().getFirst().isMatchAll()).isTrue();
        assertThat(bool.mustNot()).hasSize(1);
        return bool.mustNot().getFirst();
    }

    /// Asserts a dictionary query (one `should` clause per line, each a `bool` with a single `must`)
    /// and returns the per-line queries.
    private static List<Query> assertDictionaryLines(final Query query, final int expectedLines) {
        assertThat(query.isBool()).as("Is a dictionary bool query").isTrue();
        final BoolQuery bool = query.bool();
        assertThat(bool.must()).isEmpty();
        assertThat(bool.mustNot()).isEmpty();
        assertThat(bool.should()).hasSize(expectedLines);
        return bool.should().stream()
                .map(line -> {
                    assertThat(line.isBool()).isTrue();
                    assertThat(line.bool().must()).hasSize(1);
                    return line.bool().must().getFirst();
                })
                .toList();
    }

    /// Asserts the query is a chain of `nested` queries with the given paths (outermost first) and
    /// returns the innermost (leaf) query.
    /// Asserts a single `nested` query for the path, grouping the expected number of queries that must all
    /// match the same object, and returns them.
    private static List<Query> assertGroup(final Query query, final String expectedPath, final int expectedSize) {
        assertThat(query.isNested()).as("Is a nested query for path " + expectedPath).isTrue();
        final NestedQuery nested = query.nested();
        assertThat(nested.path()).isEqualTo(expectedPath);
        assertThat(nested.query().isBool()).as("Is a group of queries").isTrue();
        final List<Query> must = nested.query().bool().must();
        assertThat(must).hasSize(expectedSize);
        return must;
    }

    private static Query assertNestedPaths(final Query query, final String... expectedPaths) {
        Query current = query;
        for (final String expectedPath : expectedPaths) {
            assertThat(current.isNested()).as("Is a nested query for path " + expectedPath).isTrue();
            final NestedQuery nested = current.nested();
            assertThat(nested.path()).isEqualTo(expectedPath);
            current = nested.query();
        }
        assertThat(current.isNested()).as("No further nesting").isFalse();
        return current;
    }

    // --------------------------------------------------------------------------------

    /// A scalar field with two sample raw values and the values they are expected to be parsed into.
    record ScalarCase(String field,
                      String value1,
                      String value2,
                      Object expected1,
                      Object expected2) {

        @Override
        public String toString() {
            return field;
        }
    }

    /// The rules for vector terms: where the other conditions of an AND filter a knn query, and what
    /// is refused.
    @Nested
    class VectorRules {

        private static final String VECTOR_FIELD = "vec";
        private static final String NESTED_PATH = "chunks";
        private static final String NESTED_VECTOR_FIELD = NESTED_PATH + ".vec";
        private static final String NESTED_LANG_FIELD = NESTED_PATH + ".lang";
        private static final String NESTED_PART_FIELD = NESTED_PATH + ".part";
        private static final String FEED_FIELD = "feed";
        private static final String STATUS_FIELD = "status";
        private static final String TYPE_FIELD = "type";
        private static final DocRef DICTIONARY = new DocRef("Dictionary", "dictionary", "dictionary");
        private static final String MIP_VECTOR_FIELD = "mvec";
        private static final String BYTE_VECTOR_FIELD = "bvec";
        private static final String TIME_FIELD = "EventTime";
        private static final float THRESHOLD = 0.8F;
        private static final String DOT_PRODUCT_SCRIPT =
                "Math.max((1.0f + (float) dotProduct(params.query_vector, params.field)) / 2.0f, 0.0f)";
        private static final String NEGATED_MESSAGE = "Vector field 'vec' cannot be negated without a similarity "
                                                      + "threshold. Set one in the field's settings to exclude "
                                                      + "rows similar to the text.";
        private static final String NOT_NARROWED_MESSAGE = "Vector field 'vec' cannot be negated in a search that "
                                                           + "nothing else narrows, as the similarity of every row "
                                                           + "would be checked. AND it with another condition, "
                                                           + "such as a feed, or set a time range if the index has "
                                                           + "a time field.";

        private final EmbeddingModel embeddingModel = Mockito.mock(EmbeddingModel.class);
        private final WordListProvider wordListProvider = Mockito.mock(WordListProvider.class);

        @Test
        void testVectorTermAloneHasNoFilter() {
            final ElasticQueryParams params = buildParams(ExpressionOperator.builder()
                    .addTerm(VECTOR_FIELD, Condition.EQUALS, "a")
                    .build());

            assertThat(getKnnQueries(params.getQuery()))
                    .singleElement()
                    .satisfies(knn -> assertThat(knn.filter()).isEmpty());
        }

        @Test
        void testVectorTermAndOtherTermIsFiltered() {
            final ElasticQueryParams params = buildParams(ExpressionOperator.builder()
                    .addTerm(VECTOR_FIELD, Condition.EQUALS, "a")
                    .addTerm(FEED_FIELD, Condition.EQUALS, "x")
                    .build());

            final List<KnnQuery> knnQueries = getKnnQueries(params.getQuery());
            assertThat(knnQueries)
                    .singleElement()
                    .extracting(knn -> knn.filter().stream().map(this::describe).toList())
                    .isEqualTo(List.of("term:feed=x"));
            // The AND keeps the other term as well.
            assertThat(params.getQuery().bool().must())
                    .extracting(this::describe)
                    .contains("term:feed=x");
        }

        @Test
        void testVectorInNestedObjectIsNotFilteredButTheAndKeepsItsOtherTerms() {
            // The knn query searches the nested documents, where the filter's fields may not be.
            final ElasticQueryParams params = buildParams(ExpressionOperator.builder()
                    .addTerm(NESTED_VECTOR_FIELD, Condition.EQUALS, "a")
                    .addTerm(FEED_FIELD, Condition.EQUALS, "x")
                    .build());

            assertThat(params.getQuery().bool().must())
                    .extracting(this::describe)
                    .contains("term:feed=x");
            final Query nested = params.getQuery().bool().must().stream()
                    .filter(Query::isNested)
                    .findFirst()
                    .orElseThrow();
            assertThat(nested.nested().path())
                    .isEqualTo(NESTED_PATH);
            assertThat(getKnnQueries(nested))
                    .singleElement()
                    .satisfies(knn -> assertThat(knn.filter()).isEmpty());
            // The user is told, as the AND does not narrow the search as it does elsewhere.
            assertThat(params.getWarnings())
                    .singleElement()
                    .asString()
                    .contains("Vector field '" + NESTED_VECTOR_FIELD + "' is inside a nested object");
        }

        @Test
        void testVectorGroupedWithItsNestedObjectIsNotFiltered() {
            // chunks.vec = a AND chunks.lang = en AND feed = x
            // The two chunks terms must match the same chunk, so they are grouped in one nested query. The
            // knn query searches the chunks, so it gets no filter, and the user is told.
            final ElasticQueryParams params = buildParams(ExpressionOperator.builder()
                    .addTerm(NESTED_VECTOR_FIELD, Condition.EQUALS, "a")
                    .addTerm(NESTED_LANG_FIELD, Condition.EQUALS, "en")
                    .addTerm(FEED_FIELD, Condition.EQUALS, "x")
                    .build());

            assertThat(params.getQuery().bool().must())
                    .extracting(this::describe)
                    .containsExactly(
                            "term:feed=x",
                            "nested:chunks[bool:must[term:chunks.lang=en,knn:chunks.vec]]");
            assertThat(getKnnQueries(params.getQuery()))
                    .singleElement()
                    .satisfies(knn -> assertThat(knn.filter()).isEmpty());
            assertThat(params.getWarnings())
                    .singleElement()
                    .asString()
                    .contains("Vector field '" + NESTED_VECTOR_FIELD + "' is inside a nested object");
        }

        @Test
        void testNestedGroupFiltersAVectorOutsideIt() {
            // vec = a AND chunks.lang = en AND chunks.part = p
            // The chunks terms are grouped so they match the same chunk, and the group filters the knn
            // query, which comes after it in the AND.
            final ElasticQueryParams params = buildParams(ExpressionOperator.builder()
                    .addTerm(VECTOR_FIELD, Condition.EQUALS, "a")
                    .addTerm(NESTED_LANG_FIELD, Condition.EQUALS, "en")
                    .addTerm(NESTED_PART_FIELD, Condition.EQUALS, "p")
                    .build());

            final String group = "nested:chunks[bool:must[term:chunks.lang=en,term:chunks.part=p]]";
            assertThat(params.getQuery().bool().must())
                    .extracting(this::describe)
                    .containsExactly(group, "knn:vec");
            assertThat(getKnnQueries(params.getQuery()))
                    .singleElement()
                    .extracting(knn -> knn.filter().stream().map(this::describe).toList())
                    .isEqualTo(List.of(group));
            assertThat(params.getWarnings())
                    .isEmpty();
        }

        @Test
        void testVectorInNestedObjectAloneGivesNoWarning() {
            final ElasticQueryParams params = buildParams(ExpressionOperator.builder()
                    .addTerm(NESTED_VECTOR_FIELD, Condition.EQUALS, "a")
                    .build());

            assertThat(params.getWarnings())
                    .isEmpty();
        }

        @Test
        void testFilterIsPassedIntoOrAndNestedAnd() {
            // feed = x AND NOT status = y AND (v = a OR (v = b AND type = z))
            final ElasticQueryParams params = buildParams(ExpressionOperator.builder()
                    .addTerm(FEED_FIELD, Condition.EQUALS, "x")
                    .addOperator(ExpressionOperator.builder()
                            .op(Op.NOT)
                            .addTerm(STATUS_FIELD, Condition.EQUALS, "y")
                            .build())
                    .addOperator(ExpressionOperator.builder()
                            .op(Op.OR)
                            .addTerm(VECTOR_FIELD, Condition.EQUALS, "a")
                            .addOperator(ExpressionOperator.builder()
                                    .addTerm(VECTOR_FIELD, Condition.EQUALS, "b")
                                    .addTerm(TYPE_FIELD, Condition.EQUALS, "z")
                                    .build())
                            .build())
                    .build());

            assertThat(getKnnQueries(params.getQuery()))
                    .extracting(knn -> knn.filter().stream().map(this::describe).toList())
                    .containsExactly(
                            List.of("term:feed=x", "bool:must_not[term:status=y]"),
                            List.of("term:feed=x", "bool:must_not[term:status=y]", "term:type=z"));
        }

        @Test
        void testNotOnVectorTermWithoutAThresholdIsRefused() {
            assertThatThrownBy(() -> buildParams(ExpressionOperator.builder()
                    .addTerm(FEED_FIELD, Condition.EQUALS, "x")
                    .addOperator(not(VECTOR_FIELD, "a"))
                    .build()))
                    .isInstanceOf(SearchException.class)
                    .hasMessage(NEGATED_MESSAGE);
        }

        @Test
        void testNotEqualsOnVectorTermWithoutAThresholdIsRefused() {
            assertThatThrownBy(() -> buildParams(ExpressionOperator.builder()
                    .addTerm(FEED_FIELD, Condition.EQUALS, "x")
                    .addTerm(VECTOR_FIELD, Condition.NOT_EQUALS, "a")
                    .build()))
                    .isInstanceOf(SearchException.class)
                    .hasMessage(NEGATED_MESSAGE);
        }

        @Test
        void testNotOnVectorTermRemovesSimilarDocuments() {
            final ElasticQueryParams params = buildParams(ExpressionOperator.builder()
                    .addTerm(FEED_FIELD, Condition.EQUALS, "x")
                    .addOperator(not(VECTOR_FIELD, "a"))
                    .build(), THRESHOLD);

            assertThat(params.getQuery().bool().must())
                    .extracting(this::describe)
                    .containsExactly("term:feed=x", "bool:must_not[similar:vec>=0.8]");
            final ScriptScoreQuery check = getSimilarityChecks(params.getQuery()).getFirst();
            assertThat(check.script().source().scriptString())
                    .isEqualTo(DOT_PRODUCT_SCRIPT);
            assertThat(check.script().params().get("query_vector").to(List.class))
                    .containsExactly(1.0F, 0.0F);
            assertThat(check.script().params().get("field").to(String.class))
                    .isEqualTo(VECTOR_FIELD);
            // An exact check, not a nearest-neighbour search, so nothing is named or reranked.
            assertThat(getKnnQueries(params.getQuery()))
                    .isEmpty();
            assertThat(params.getKnnFieldQueries())
                    .isEmpty();
        }

        @Test
        void testNotEqualsOnVectorTermRemovesSimilarDocuments() {
            final ElasticQueryParams params = buildParams(ExpressionOperator.builder()
                    .addTerm(FEED_FIELD, Condition.EQUALS, "x")
                    .addTerm(VECTOR_FIELD, Condition.NOT_EQUALS, "a")
                    .build(), THRESHOLD);

            assertThat(params.getQuery().bool().must())
                    .extracting(this::describe)
                    .containsExactly("term:feed=x", "bool:must_not[similar:vec>=0.8]");
        }

        @Test
        void testNotOnDictionaryRemovesDocumentsSimilarToAnyLine() {
            final ElasticQueryParams params = buildParams(ExpressionOperator.builder()
                    .addTerm(FEED_FIELD, Condition.EQUALS, "x")
                    .addOperator(ExpressionOperator.builder()
                            .op(Op.NOT)
                            .addDocRefTerm(VECTOR_FIELD, Condition.IN_DICTIONARY, DICTIONARY)
                            .build())
                    .build(), THRESHOLD);

            assertThat(getSimilarityChecks(params.getQuery()))
                    .extracting(check -> check.script().params().get("query_vector").to(List.class))
                    .containsExactly(List.of(1.0F, 0.0F), List.of(0.0F, 1.0F));
        }

        @Test
        void testNotOnNestedVectorRemovesDocumentsWithAnySimilarVector() {
            final ElasticQueryParams params = buildParams(ExpressionOperator.builder()
                    .addTerm(FEED_FIELD, Condition.EQUALS, "x")
                    .addOperator(not(NESTED_VECTOR_FIELD, "a"))
                    .build(), THRESHOLD);

            final Query notQuery = params.getQuery().bool().must().get(1);
            assertThat(describe(notQuery))
                    .isEqualTo("bool:must_not[nested:chunks[similar:chunks.vec>=0.8]]");
            // Only nearest-neighbour searches are named.
            assertThat(notQuery.bool().mustNot().getFirst().nested().queryName())
                    .isNull();
            assertThat(params.getWarnings())
                    .isEmpty();
        }

        @Test
        void testNegatedVectorTermThatNothingNarrowsIsRefused() {
            assertThatThrownBy(() -> buildParams(ExpressionOperator.builder()
                    .addOperator(not(VECTOR_FIELD, "a"))
                    .build(), THRESHOLD))
                    .isInstanceOf(SearchException.class)
                    .hasMessage(NOT_NARROWED_MESSAGE);
            assertThatThrownBy(() -> buildParams(ExpressionOperator.builder()
                    .addTerm(VECTOR_FIELD, Condition.NOT_EQUALS, "a")
                    .build(), THRESHOLD))
                    .isInstanceOf(SearchException.class)
                    .hasMessage(NOT_NARROWED_MESSAGE);
        }

        @Test
        void testOtherNegatedConditionsDoNotNarrow() {
            assertThatThrownBy(() -> buildParams(ExpressionOperator.builder()
                    .addTerm(FEED_FIELD, Condition.NOT_EQUALS, "x")
                    .addOperator(not(STATUS_FIELD, "y"))
                    .addOperator(not(VECTOR_FIELD, "a"))
                    .build(), THRESHOLD))
                    .isInstanceOf(SearchException.class)
                    .hasMessage(NOT_NARROWED_MESSAGE);
        }

        @Test
        void testConditionMatchingEveryDocumentDoesNotNarrow() {
            assertThatThrownBy(() -> buildParams(ExpressionOperator.builder()
                    .addTerm(FEED_FIELD, Condition.EQUALS, "*")
                    .addOperator(not(VECTOR_FIELD, "a"))
                    .build(), THRESHOLD))
                    .isInstanceOf(SearchException.class)
                    .hasMessage(NOT_NARROWED_MESSAGE);
            assertThatThrownBy(() -> buildParams(ExpressionOperator.builder()
                    .addTerm(VECTOR_FIELD, Condition.EQUALS, "*")
                    .addOperator(not(VECTOR_FIELD, "a"))
                    .build(), THRESHOLD))
                    .isInstanceOf(SearchException.class)
                    .hasMessage(NOT_NARROWED_MESSAGE);
        }

        @Test
        void testOrNarrowsOnlyIfEveryBranchDoes() {
            assertThatThrownBy(() -> buildParams(ExpressionOperator.builder()
                    .addOperator(ExpressionOperator.builder()
                            .op(Op.OR)
                            .addTerm(FEED_FIELD, Condition.EQUALS, "x")
                            .addOperator(not(STATUS_FIELD, "y"))
                            .build())
                    .addOperator(not(VECTOR_FIELD, "a"))
                    .build(), THRESHOLD))
                    .isInstanceOf(SearchException.class)
                    .hasMessage(NOT_NARROWED_MESSAGE);

            final ElasticQueryParams params = buildParams(ExpressionOperator.builder()
                    .addOperator(ExpressionOperator.builder()
                            .op(Op.OR)
                            .addTerm(FEED_FIELD, Condition.EQUALS, "x")
                            .addTerm(STATUS_FIELD, Condition.EQUALS, "y")
                            .build())
                    .addOperator(not(VECTOR_FIELD, "a"))
                    .build(), THRESHOLD);
            assertThat(getSimilarityChecks(params.getQuery()))
                    .hasSize(1);
        }

        @Test
        void testTimeRangeAroundTheExpressionNarrows() {
            // The dashboard time range is ANDed around the whole expression as date conditions, as
            // ResultStoreManager.addTimeRangeExpression builds it.
            final ElasticQueryParams params = buildParams(ExpressionOperator.builder()
                    .addTerm(TIME_FIELD, Condition.GREATER_THAN_OR_EQUAL_TO, "2026-12-01T00:00:00.000Z")
                    .addTerm(TIME_FIELD, Condition.LESS_THAN, "2026-12-02T00:00:00.000Z")
                    .addOperator(ExpressionOperator.builder()
                            .addOperator(not(VECTOR_FIELD, "a"))
                            .build())
                    .build(), THRESHOLD);

            assertThat(getSimilarityChecks(params.getQuery()))
                    .hasSize(1);
        }

        @Test
        void testNestedAndHoldingAVectorTermStillNarrows() {
            final ElasticQueryParams params = buildParams(ExpressionOperator.builder()
                    .addOperator(ExpressionOperator.builder()
                            .addTerm(FEED_FIELD, Condition.EQUALS, "x")
                            .addTerm(VECTOR_FIELD, Condition.EQUALS, "b")
                            .build())
                    .addOperator(not(VECTOR_FIELD, "a"))
                    .build(), THRESHOLD);

            // The NOT, the same NOT in the knn filter, and the threshold cut on the nearest neighbours.
            assertThat(getSimilarityChecks(params.getQuery()))
                    .hasSize(3);
        }

        @Test
        void testNegatedVectorTermBesideAVectorSearchFiltersIt() {
            // The negated term is a check, not a second nearest-neighbour search, so the AND is allowed, and
            // the nearest neighbours are found among the documents it keeps.
            final ElasticQueryParams params = buildParams(ExpressionOperator.builder()
                    .addTerm(FEED_FIELD, Condition.EQUALS, "x")
                    .addTerm(VECTOR_FIELD, Condition.EQUALS, "b")
                    .addOperator(not(VECTOR_FIELD, "a"))
                    .build(), THRESHOLD);

            assertThat(getKnnQueries(params.getQuery()))
                    .singleElement()
                    .extracting(knn -> knn.filter().stream().map(this::describe).toList())
                    .isEqualTo(List.of("term:feed=x", "bool:must_not[similar:vec>=0.8]"));
            assertThat(params.getKnnFieldQueries())
                    .containsOnlyKeys(VECTOR_FIELD);
        }

        @Test
        void testThresholdCutsTheNearestNeighbours() {
            final ElasticQueryParams params = buildParams(ExpressionOperator.builder()
                    .addTerm(VECTOR_FIELD, Condition.EQUALS, "a")
                    .build(), THRESHOLD);

            final Query query = params.getQuery().bool().must().getFirst();
            assertThat(query.bool().must())
                    .extracting(this::describe)
                    .containsExactly("knn:vec");
            assertThat(query.bool().filter())
                    .extracting(this::describe)
                    .containsExactly("similar:vec>=0.8");
            // Still named, so the documents it finds are reranked.
            assertThat(query.bool().must().getFirst().knn().queryName())
                    .isEqualTo(SearchExpressionQueryBuilder.getKnnQueryName(VECTOR_FIELD));
        }

        @Test
        void testThresholdCutsTheNearestNestedNeighboursInsideTheNestedQuery() {
            final ElasticQueryParams params = buildParams(ExpressionOperator.builder()
                    .addTerm(NESTED_VECTOR_FIELD, Condition.EQUALS, "a")
                    .build(), THRESHOLD);

            final Query nested = params.getQuery().bool().must().getFirst();
            assertThat(nested.nested().queryName())
                    .isEqualTo(SearchExpressionQueryBuilder.getKnnQueryName(NESTED_VECTOR_FIELD));
            assertThat(nested.nested().query().bool().filter())
                    .extracting(this::describe)
                    .containsExactly("similar:chunks.vec>=0.8");
        }

        @Test
        void testDoubleNotOnVectorTermIsANearestNeighbourSearch() {
            // The two NOTs cancel, so it needs no threshold and nothing to narrow it.
            final ElasticQueryParams params = buildParams(ExpressionOperator.builder()
                    .addOperator(ExpressionOperator.builder()
                            .op(Op.NOT)
                            .addOperator(not(VECTOR_FIELD, "a"))
                            .build())
                    .build());

            // The search is a scoring clause, so its hits keep their scores and matched queries.
            assertThat(getScoringKnnQueries(params.getQuery()))
                    .hasSize(1);
            assertThat(params.getKnnFieldQueries())
                    .containsOnlyKeys(VECTOR_FIELD);
        }

        @Test
        void testNotOfSeveralItemsIsKeptAsANegation() {
            final ElasticQueryParams params = buildParams(ExpressionOperator.builder()
                    .op(Op.NOT)
                    .addOperator(ExpressionOperator.builder()
                            .op(Op.NOT)
                            .addTerm(FEED_FIELD, Condition.EQUALS, "x")
                            .addTerm(FEED_FIELD, Condition.EQUALS, "y")
                            .build())
                    .build());

            assertThat(describe(params.getQuery()))
                    .isEqualTo("bool:must_not[bool:must_not[term:feed=x,term:feed=y]]");
        }

        @Test
        void testNotEqualsInsideNotIsANearestNeighbourSearch() {
            final ElasticQueryParams params = buildParams(ExpressionOperator.builder()
                    .addTerm(FEED_FIELD, Condition.EQUALS, "x")
                    .addOperator(ExpressionOperator.builder()
                            .op(Op.NOT)
                            .addTerm(VECTOR_FIELD, Condition.NOT_EQUALS, "a")
                            .build())
                    .build());

            // Negated by `!=` and again by the NOT, so it finds the nearest neighbours, in a scoring clause
            // so that Elasticsearch names it in each hit's matched queries for reranking.
            assertThat(describe(params.getQuery().bool().must().get(1)))
                    .isEqualTo("bool:must[knn:vec]");
            assertThat(getScoringKnnQueries(params.getQuery()))
                    .hasSize(1);
            assertThat(getKnnQueries(params.getQuery()))
                    .singleElement()
                    .extracting(knn -> knn.filter().stream().map(this::describe).toList())
                    .isEqualTo(List.of("term:feed=x"));
            assertThat(params.getKnnFieldQueries())
                    .containsOnlyKeys(VECTOR_FIELD);
        }

        @Test
        void testConditionWrittenToMatchEveryValueDoesNotNarrow() {
            for (final ExpressionTerm narrowsNothing : List.of(
                    ExpressionTerm.builder().field(FEED_FIELD).condition(Condition.EQUALS).value("**").build(),
                    ExpressionTerm.builder().field(FEED_FIELD).condition(Condition.MATCHES_REGEX).value(".*").build(),
                    ExpressionTerm.builder().field(FEED_FIELD).condition(Condition.MATCHES_REGEX).value("^.*$")
                            .build())) {
                assertThatThrownBy(() -> buildParams(ExpressionOperator.builder()
                        .addTerm(narrowsNothing)
                        .addOperator(not(VECTOR_FIELD, "a"))
                        .build(), THRESHOLD))
                        .as(narrowsNothing.toString())
                        .isInstanceOf(SearchException.class)
                        .hasMessage(NOT_NARROWED_MESSAGE);
            }
        }

        @Test
        void testThresholdOutOfRangeIsRefused() {
            assertThatThrownBy(() -> buildParams(ExpressionOperator.builder()
                    .addTerm(VECTOR_FIELD, Condition.EQUALS, "a")
                    .build(), 1.5F))
                    .isInstanceOf(SearchException.class)
                    .hasMessage("The similarity threshold of vector field 'vec' cannot be used. "
                                + "The similarity threshold must be a number from 0 to 1, or blank for none.");
        }

        @Test
        void testThresholdIsNotUsedOnMaximumInnerProductField() {
            // The field's mapping does not let the threshold be used, which does not stop it being searched.
            final ElasticQueryParams params = buildParams(ExpressionOperator.builder()
                    .addTerm(MIP_VECTOR_FIELD, Condition.EQUALS, "a")
                    .build(), THRESHOLD);

            assertThat(getKnnQueries(params.getQuery()))
                    .hasSize(1);
            assertThat(getSimilarityChecks(params.getQuery()))
                    .isEmpty();
            assertThat(params.getWarnings())
                    .containsExactly("The similarity threshold is not used on vector field 'mvec', as it "
                                     + "uses maximum inner product, whose scores are not limited to 0 to 1. Its "
                                     + "nearest matches are not cut.");
        }

        @Test
        void testThresholdIsNotUsedOnFieldWithoutFloatVectors() {
            final ElasticQueryParams params = buildParams(ExpressionOperator.builder()
                    .addTerm(BYTE_VECTOR_FIELD, Condition.EQUALS, "a")
                    .build(), THRESHOLD);

            assertThat(getKnnQueries(params.getQuery()))
                    .hasSize(1);
            assertThat(getSimilarityChecks(params.getQuery()))
                    .isEmpty();
            assertThat(params.getWarnings())
                    .containsExactly("The similarity threshold is not used on vector field 'bvec', as it "
                                     + "does not hold float vectors, its similarity function could not be read, "
                                     + "or the indices the index name matches score it differently. Its nearest "
                                     + "matches are not cut.");
        }

        @Test
        void testNegatedTermOnMaximumInnerProductFieldIsRefused() {
            assertThatThrownBy(() -> buildParams(ExpressionOperator.builder()
                    .addTerm(FEED_FIELD, Condition.EQUALS, "x")
                    .addOperator(not(MIP_VECTOR_FIELD, "a"))
                    .build(), THRESHOLD))
                    .isInstanceOf(SearchException.class)
                    .hasMessage("Vector field 'mvec' cannot be negated, as it uses maximum inner product, whose "
                                + "scores are not limited to 0 to 1, so its similarity threshold cannot be "
                                + "used.");
        }

        @Test
        void testNegatedTermOnFieldWithoutFloatVectorsIsRefused() {
            assertThatThrownBy(() -> buildParams(ExpressionOperator.builder()
                    .addTerm(FEED_FIELD, Condition.EQUALS, "x")
                    .addTerm(BYTE_VECTOR_FIELD, Condition.NOT_EQUALS, "a")
                    .build(), THRESHOLD))
                    .isInstanceOf(SearchException.class)
                    .hasMessage("Vector field 'bvec' cannot be negated, as it does not hold float vectors, its "
                                + "similarity function could not be read, or the indices the index name matches "
                                + "score it differently, so its similarity threshold cannot be used.");
        }

        @Test
        void testInWithNoValuesDoesNotNarrow() {
            // It is left out of the query, so it limits nothing.
            assertThatThrownBy(() -> buildParams(ExpressionOperator.builder()
                    .addTerm(FEED_FIELD, Condition.IN, " , ,")
                    .addOperator(not(VECTOR_FIELD, "a"))
                    .build(), THRESHOLD))
                    .isInstanceOf(SearchException.class)
                    .hasMessage(NOT_NARROWED_MESSAGE);

            final ElasticQueryParams params = buildParams(ExpressionOperator.builder()
                    .addTerm(FEED_FIELD, Condition.IN, ",x")
                    .addOperator(not(VECTOR_FIELD, "a"))
                    .build(), THRESHOLD);
            assertThat(getSimilarityChecks(params.getQuery()))
                    .hasSize(1);
        }

        @Test
        void testFieldsWithoutFloatVectorsAreSearchedWithoutAThreshold() {
            final ElasticQueryParams params = buildParams(ExpressionOperator.builder()
                    .addTerm(BYTE_VECTOR_FIELD, Condition.EQUALS, "a")
                    .addTerm(FEED_FIELD, Condition.EQUALS, "x")
                    .build());

            assertThat(getKnnQueries(params.getQuery()))
                    .hasSize(1);
            assertThat(getSimilarityChecks(params.getQuery()))
                    .isEmpty();
        }

        @Test
        void testTwoVectorTermsInAndAreRefused() {
            assertThatThrownBy(() -> buildParams(ExpressionOperator.builder()
                    .addTerm(VECTOR_FIELD, Condition.EQUALS, "a")
                    .addOperator(ExpressionOperator.builder()
                            .addTerm(FEED_FIELD, Condition.EQUALS, "x")
                            .addTerm(VECTOR_FIELD, Condition.EQUALS, "b")
                            .build())
                    .build()))
                    .isInstanceOf(SearchException.class)
                    .hasMessageStartingWith("Two vector terms cannot be ANDed together.");
        }

        @Test
        void testInOnVectorFieldIsRefused() {
            assertThatThrownBy(() -> buildParams(ExpressionOperator.builder()
                    .addTerm(VECTOR_FIELD, Condition.IN, "a,b")
                    .build()))
                    .isInstanceOf(SearchException.class)
                    .hasMessage("Condition 'in' cannot be used on vector field 'vec'. "
                                + "Use '=', or 'in dictionary' to search for several texts.");
        }

        @Test
        void testExistsTestOnVectorFieldIsNotAVectorTerm() {
            final ElasticQueryParams params = buildParams(ExpressionOperator.builder()
                    .addTerm(VECTOR_FIELD, Condition.EQUALS, "a")
                    .addTerm(VECTOR_FIELD, Condition.EQUALS, "*")
                    .build());

            assertThat(getKnnQueries(params.getQuery()))
                    .singleElement()
                    .extracting(knn -> knn.filter().stream().map(this::describe).toList())
                    .isEqualTo(List.of("exists:vec"));
        }

        @Test
        void testInDictionaryOnVectorFieldIsOrOfEachLine() {
            final ElasticQueryParams params = buildParams(ExpressionOperator.builder()
                    .addTerm(FEED_FIELD, Condition.EQUALS, "x")
                    .addDocRefTerm(VECTOR_FIELD, Condition.IN_DICTIONARY, DICTIONARY)
                    .build());

            // The blank and repeated lines are skipped.
            assertThat(getKnnQueries(params.getQuery()))
                    .extracting(KnnQuery::queryVector, knn -> knn.filter().stream().map(this::describe).toList())
                    .containsExactly(
                            tuple(List.of(1F, 0F), List.of("term:feed=x")),
                            tuple(List.of(0F, 1F), List.of("term:feed=x")));
            assertThat(params.getKnnFieldQueries())
                    .containsExactly(entry(VECTOR_FIELD, Set.of("a", "b")));
        }

        @Test
        void testEmptyDictionaryOnVectorFieldMatchesNothing() {
            when(wordListProvider.getWords(DICTIONARY)).thenReturn(new String[]{" ", ""});

            final ElasticQueryParams params = buildParams(ExpressionOperator.builder()
                    .addTerm(FEED_FIELD, Condition.EQUALS, "x")
                    .addDocRefTerm(VECTOR_FIELD, Condition.IN_DICTIONARY, DICTIONARY)
                    .build());

            assertThat(params.getQuery().bool().must())
                    .extracting(this::describe)
                    .containsExactly("term:feed=x", "match_none");
        }

        @Test
        void testBlankVectorTermInsideNotIsIgnored() {
            final ElasticQueryParams params = buildParams(ExpressionOperator.builder()
                    .addTerm(FEED_FIELD, Condition.EQUALS, "x")
                    .addOperator(ExpressionOperator.builder()
                            .op(Op.NOT)
                            .addTerm(VECTOR_FIELD, Condition.EQUALS, " ")
                            .build())
                    .addTerm(VECTOR_FIELD, Condition.NOT_EQUALS, "")
                    .build());

            assertThat(getKnnQueries(params.getQuery()))
                    .isEmpty();
        }

        @Test
        void testDictionaryAtTheLimitIsSearched() {
            when(wordListProvider.getWords(DICTIONARY))
                    .thenReturn(lines("line ", SearchExpressionQueryBuilder.MAX_VECTOR_TEXTS));

            final ElasticQueryParams params = buildParams(ExpressionOperator.builder()
                    .addDocRefTerm(VECTOR_FIELD, Condition.IN_DICTIONARY, DICTIONARY)
                    .build());

            assertThat(getKnnQueries(params.getQuery()))
                    .hasSize(SearchExpressionQueryBuilder.MAX_VECTOR_TEXTS);
        }

        @Test
        void testDictionaryLongerThanTheLimitIsRefusedBeforeEmbedding() {
            final String[] lines = lines("line ", SearchExpressionQueryBuilder.MAX_VECTOR_TEXTS + 1);
            when(wordListProvider.getWords(DICTIONARY)).thenReturn(lines);

            assertThatThrownBy(() -> buildParams(ExpressionOperator.builder()
                    .addDocRefTerm(VECTOR_FIELD, Condition.IN_DICTIONARY, DICTIONARY)
                    .build()))
                    .isInstanceOf(SearchException.class)
                    .hasMessageContaining("has " + lines.length + " lines");
            Mockito.verify(embeddingModel, Mockito.never()).embedAll(Mockito.anyList());
        }

        @Test
        void testVectorTextsOverTheLimitAcrossTheQueryAreRefused() {
            // Each dictionary is under the limit, but together they are over it.
            final DocRef otherDictionary = new DocRef("Dictionary", "other", "other");
            final int half = SearchExpressionQueryBuilder.MAX_VECTOR_TEXTS / 2 + 1;
            when(wordListProvider.getWords(DICTIONARY)).thenReturn(lines("a", half));
            when(wordListProvider.getWords(otherDictionary)).thenReturn(lines("b", half));

            assertThatThrownBy(() -> buildParams(ExpressionOperator.builder()
                    .op(Op.OR)
                    .addDocRefTerm(VECTOR_FIELD, Condition.IN_DICTIONARY, DICTIONARY)
                    .addDocRefTerm(VECTOR_FIELD, Condition.IN_DICTIONARY, otherDictionary)
                    .build()))
                    .isInstanceOf(SearchException.class)
                    .hasMessage("The query searches for " + (half * 2) + " vector texts. "
                                + "A vector search can use at most "
                                + SearchExpressionQueryBuilder.MAX_VECTOR_TEXTS + ".");
        }

        @Test
        void testTooFewEmbeddingsAreRefused() {
            when(embeddingModel.embedAll(Mockito.anyList()))
                    .thenReturn(Response.from(List.of(Embedding.from(new float[]{1F, 0F}))));

            assertThatThrownBy(() -> buildParams(ExpressionOperator.builder()
                    .addDocRefTerm(VECTOR_FIELD, Condition.IN_DICTIONARY, DICTIONARY)
                    .build()))
                    .isInstanceOf(SearchException.class)
                    .hasMessage("The embedding model returned 1 vectors for 2 texts");
        }

        @Test
        void testInterruptedEmbeddingCallIsAStop() {
            // A stopped search interrupts the thread; the HTTP client then fails with an IO exception.
            when(embeddingModel.embed("stop")).thenAnswer((final InvocationOnMock invocation) -> {
                Thread.currentThread().interrupt();
                throw new UncheckedIOException(new InterruptedIOException());
            });

            try {
                assertThatThrownBy(() -> buildParams(ExpressionOperator.builder()
                        .addTerm(VECTOR_FIELD, Condition.EQUALS, "stop")
                        .build()))
                        .isInstanceOf(TaskTerminatedException.class);
            } finally {
                // Clear the flag so it does not reach other tests.
                Thread.interrupted();
            }
        }

        @Test
        void testWrappedInterruptionKeepsTheThreadInterrupted() {
            // The interruption was caught and wrapped, which cleared the thread's flag.
            when(embeddingModel.embed("stop"))
                    .thenThrow(new UncheckedIOException(new IOException(new InterruptedException())));

            try {
                assertThatThrownBy(() -> buildParams(ExpressionOperator.builder()
                        .addTerm(VECTOR_FIELD, Condition.EQUALS, "stop")
                        .build()))
                        .isInstanceOf(TaskTerminatedException.class);
                assertThat(Thread.currentThread().isInterrupted())
                        .isTrue();
            } finally {
                // Clear the flag so it does not reach other tests.
                Thread.interrupted();
            }
        }

        @Test
        void testConnectionPoolTimeoutIsReportedNotAStop() {
            // The HTTP client's wait for a pooled connection times out with a plain InterruptedIOException,
            // with no interruption.
            when(embeddingModel.embed("busy"))
                    .thenThrow(new UncheckedIOException(new InterruptedIOException("Timeout deadline")));

            assertThatThrownBy(() -> buildParams(ExpressionOperator.builder()
                    .addTerm(VECTOR_FIELD, Condition.EQUALS, "busy")
                    .build()))
                    .isNotInstanceOf(TaskTerminatedException.class)
                    .hasMessageStartingWith("Failed to create vector embeddings for field vec.");
        }

        @Test
        void testEmbeddingTimeoutIsReportedNotAStop() {
            // A timeout is an InterruptedIOException, but nobody stopped the search.
            when(embeddingModel.embed("slow"))
                    .thenThrow(new UncheckedIOException(new SocketTimeoutException("Read timed out")));

            assertThatThrownBy(() -> buildParams(ExpressionOperator.builder()
                    .addTerm(VECTOR_FIELD, Condition.EQUALS, "slow")
                    .build()))
                    .isNotInstanceOf(TaskTerminatedException.class)
                    .hasMessageStartingWith("Failed to create vector embeddings for field vec.");
        }

        private static String[] lines(final String prefix, final int count) {
            return IntStream.range(0, count)
                    .mapToObj(i -> prefix + i)
                    .toArray(String[]::new);
        }

        @Test
        void testEveryVectorTextIsKeptForReranking() {
            final ElasticQueryParams params = buildParams(ExpressionOperator.builder()
                    .op(Op.OR)
                    .addTerm(VECTOR_FIELD, Condition.EQUALS, "a")
                    .addTerm(VECTOR_FIELD, Condition.EQUALS, "b")
                    .build());

            assertThat(params.getKnnFieldQueries().get(VECTOR_FIELD))
                    .containsExactly("a", "b");
        }

        @Test
        void testEachVectorQueryIsNamedForItsField() {
            final ElasticQueryParams params = buildParams(ExpressionOperator.builder()
                    .addDocRefTerm(VECTOR_FIELD, Condition.IN_DICTIONARY, DICTIONARY)
                    .build());

            assertThat(getKnnQueries(params.getQuery()))
                    .hasSize(2)
                    .extracting(KnnQuery::queryName)
                    .containsOnly(SearchExpressionQueryBuilder.getKnnQueryName(VECTOR_FIELD));
        }

        @Test
        void testNestedVectorQueryIsNamedOnTheOuterNestedQuery() {
            final ElasticQueryParams params = buildParams(ExpressionOperator.builder()
                    .addTerm(NESTED_VECTOR_FIELD, Condition.EQUALS, "a")
                    .build());

            final Query nested = params.getQuery().bool().must().stream()
                    .filter(Query::isNested)
                    .findFirst()
                    .orElseThrow();
            assertThat(nested.nested().queryName())
                    .isEqualTo(SearchExpressionQueryBuilder.getKnnQueryName(NESTED_VECTOR_FIELD));
            assertThat(getKnnQueries(nested))
                    .singleElement()
                    .extracting(KnnQuery::queryName)
                    .isNull();
        }

        @Test
        void testVectorGroupedWithItsNestedObjectIsNotNamed() {
            // Elasticsearch would report a name inside the group's nested query only on inner hits,
            // so no name is given, and the rerank score minimum keeps the hits.
            final ElasticQueryParams params = buildParams(ExpressionOperator.builder()
                    .addTerm(NESTED_VECTOR_FIELD, Condition.EQUALS, "a")
                    .addTerm(NESTED_LANG_FIELD, Condition.EQUALS, "en")
                    .build());

            final Query nested = params.getQuery().bool().must().stream()
                    .filter(Query::isNested)
                    .findFirst()
                    .orElseThrow();
            assertThat(nested.nested().queryName())
                    .isNull();
            assertThat(getKnnQueries(nested))
                    .singleElement()
                    .extracting(KnnQuery::queryName)
                    .isNull();
        }

        @Test
        void testOtherNestedQueriesAreNotNamed() {
            final ElasticQueryParams params = buildParams(ExpressionOperator.builder()
                    .addTerm(NESTED_LANG_FIELD, Condition.EQUALS, "en")
                    .build());

            assertThat(params.getQuery().bool().must())
                    .singleElement()
                    .satisfies(query -> assertThat(query.nested().queryName()).isNull());
        }

        @Test
        void testReusedBuilderCarriesNothingIntoTheNextQuery() {
            final SearchExpressionQueryBuilder builder = createVectorRulesBuilder();
            final ElasticQueryParams first = builder.buildQuery(ExpressionOperator.builder()
                    .addTerm(NESTED_VECTOR_FIELD, Condition.EQUALS, "a")
                    .addTerm(FEED_FIELD, Condition.EQUALS, "x")
                    .build());
            assertThat(first.getWarnings())
                    .hasSize(1);

            final ElasticQueryParams second = builder.buildQuery(ExpressionOperator.builder()
                    .addTerm(VECTOR_FIELD, Condition.EQUALS, "b")
                    .build());

            assertThat(second.getWarnings())
                    .isEmpty();
            assertThat(second.getKnnFieldQueries())
                    .containsOnlyKeys(VECTOR_FIELD);
            // The first query's parameters are left as they were.
            assertThat(first.getKnnFieldQueries())
                    .containsOnlyKeys(NESTED_VECTOR_FIELD);
        }

        private ElasticQueryParams buildParams(final ExpressionOperator expression) {
            return createVectorRulesBuilder().buildQuery(expression);
        }

        private ElasticQueryParams buildParams(final ExpressionOperator expression,
                                               final Float threshold) {
            return createVectorRulesBuilder(threshold).buildQuery(expression);
        }

        private SearchExpressionQueryBuilder createVectorRulesBuilder() {
            return createVectorRulesBuilder(null);
        }

        private SearchExpressionQueryBuilder createVectorRulesBuilder(final Float threshold) {
            final MockIndexFieldCache indexFieldCache = new MockIndexFieldCache();
            for (final String field : List.of(FEED_FIELD, STATUS_FIELD, TYPE_FIELD, NESTED_LANG_FIELD,
                    NESTED_PART_FIELD)) {
                indexFieldCache.put(field, ElasticIndexField.builder()
                        .fldName(field)
                        .nativeType(Kind.Keyword.jsonValue())
                        .fldType(FieldType.KEYWORD)
                        .build());
            }
            indexFieldCache.put(TIME_FIELD, ElasticIndexField.builder()
                    .fldName(TIME_FIELD)
                    .nativeType(Kind.Date.jsonValue())
                    .fldType(FieldType.DATE)
                    .build());
            indexFieldCache.put(VECTOR_FIELD, vectorField(VECTOR_FIELD, VectorSimilarityFunctionType.DOT_PRODUCT));
            indexFieldCache.put(MIP_VECTOR_FIELD,
                    vectorField(MIP_VECTOR_FIELD, VectorSimilarityFunctionType.MAXIMUM_INNER_PRODUCT));
            // As the mapping is read for a field of byte vectors, which has no 0 to 1 score.
            indexFieldCache.put(BYTE_VECTOR_FIELD, vectorField(BYTE_VECTOR_FIELD, null));
            indexFieldCache.put(NESTED_PATH, ElasticIndexField.builder()
                    .fldName(NESTED_PATH)
                    .nativeType(Kind.Nested.jsonValue())
                    .build());
            indexFieldCache.put(NESTED_VECTOR_FIELD,
                    vectorField(NESTED_VECTOR_FIELD, VectorSimilarityFunctionType.DOT_PRODUCT));

            final AiService aiService = Mockito.mock(AiService.class);
            when(aiService.getEmbeddingModel(any())).thenReturn(embeddingModel);

            return new SearchExpressionQueryBuilder(
                    () -> aiService,
                    ElasticIndexDoc.builder()
                            .uuid(UUID.randomUUID().toString())
                            .fieldSettings(List.of(
                                    vectorFieldSettings(VECTOR_FIELD, threshold),
                                    vectorFieldSettings(MIP_VECTOR_FIELD, threshold),
                                    vectorFieldSettings(BYTE_VECTOR_FIELD, threshold),
                                    vectorFieldSettings(NESTED_VECTOR_FIELD, threshold)))
                            .build(),
                    indexFieldCache,
                    wordListProvider,
                    DateTimeSettings.builder().build());
        }

        @BeforeEach
        void setUpVectorRules() {
            when(embeddingModel.embed(Mockito.anyString())).thenAnswer((final InvocationOnMock invocation) ->
                    Response.from(embed(invocation.getArgument(0))));
            when(embeddingModel.embedAll(Mockito.anyList())).thenAnswer((final InvocationOnMock invocation) -> {
                final List<TextSegment> segments = invocation.getArgument(0);
                return Response.from(segments.stream()
                        .map(segment -> embed(segment.text()))
                        .toList());
            });
            when(wordListProvider.getWords(DICTIONARY)).thenReturn(new String[]{"a", " ", "b", "a"});
        }

        private static Embedding embed(final String text) {
            return switch (text) {
                case "a" -> Embedding.from(new float[]{1F, 0F});
                case "b" -> Embedding.from(new float[]{0F, 1F});
                default -> Embedding.from(new float[]{0.5F, 0.5F});
            };
        }

        private static ElasticIndexFieldSettings vectorFieldSettings(final String fieldName,
                                                                     final Float threshold) {
            return ElasticIndexFieldSettings.builder(fieldName)
                    .denseVector(new ElasticDenseVectorSettings(
                            DenseVectorFieldConfig.builder()
                                    .embeddingModelRef(MODEL_REF)
                                    .similarityThreshold(threshold)
                                    .build(),
                            null,
                            null))
                    .build();
        }

        /// @return Every knn query in the query, in order.
        private List<KnnQuery> getKnnQueries(final Query query) {
            final List<KnnQuery> knnQueries = new ArrayList<>();
            if (query.isKnn()) {
                knnQueries.add(query.knn());
            } else if (query.isNested()) {
                knnQueries.addAll(getKnnQueries(query.nested().query()));
            } else if (query.isBool()) {
                final BoolQuery bool = query.bool();
                for (final List<Query> clauses : List.of(bool.must(), bool.should(), bool.mustNot(), bool.filter())) {
                    clauses.forEach(clause -> knnQueries.addAll(getKnnQueries(clause)));
                }
            }
            return knnQueries;
        }

        private static ElasticIndexField vectorField(final String fieldName,
                                                     final VectorSimilarityFunctionType similarityFunction) {
            return ElasticIndexField.builder()
                    .fldName(fieldName)
                    .nativeType(Kind.DenseVector.jsonValue())
                    .fldType(FieldType.DENSE_VECTOR)
                    .denseVectorFieldConfig(DenseVectorFieldConfig.builder()
                            .vectorSimilarityFunction(similarityFunction)
                            .build())
                    .build();
        }

        private static ExpressionOperator not(final String field, final String value) {
            return ExpressionOperator.builder()
                    .op(Op.NOT)
                    .addTerm(field, Condition.EQUALS, value)
                    .build();
        }

        /// @return Every similarity check in the query, in order.
        private List<ScriptScoreQuery> getSimilarityChecks(final Query query) {
            final List<ScriptScoreQuery> checks = new ArrayList<>();
            if (query.isScriptScore()) {
                checks.add(query.scriptScore());
            } else if (query.isNested()) {
                checks.addAll(getSimilarityChecks(query.nested().query()));
            } else if (query.isKnn()) {
                query.knn().filter().forEach(clause -> checks.addAll(getSimilarityChecks(clause)));
            } else if (query.isBool()) {
                final BoolQuery bool = query.bool();
                for (final List<Query> clauses : List.of(bool.must(), bool.should(), bool.mustNot(), bool.filter())) {
                    clauses.forEach(clause -> checks.addAll(getSimilarityChecks(clause)));
                }
            }
            return checks;
        }

        /// @return The vector searches in the clauses that score, so not those a NOT removes or a filter.
        private List<KnnQuery> getScoringKnnQueries(final Query query) {
            final List<KnnQuery> knnQueries = new ArrayList<>();
            if (query.isKnn()) {
                knnQueries.add(query.knn());
            } else if (query.isNested()) {
                knnQueries.addAll(getScoringKnnQueries(query.nested().query()));
            } else if (query.isBool()) {
                final BoolQuery bool = query.bool();
                for (final List<Query> clauses : List.of(bool.must(), bool.should())) {
                    clauses.forEach(clause -> knnQueries.addAll(getScoringKnnQueries(clause)));
                }
            }
            return knnQueries;
        }

        /// @return A short description of a query, for comparing filters.
        private String describe(final Query query) {
            if (query.isTerm()) {
                return "term:" + query.term().field() + "=" + query.term().value().stringValue();
            } else if (query.isExists()) {
                return "exists:" + query.exists().field();
            } else if (query.isMatchNone()) {
                return "match_none";
            } else if (query.isKnn()) {
                return "knn:" + query.knn().field();
            } else if (query.isNested()) {
                return "nested:" + query.nested().path() + "[" + describe(query.nested().query()) + "]";
            } else if (query.isScriptScore()) {
                return "similar:" + query.scriptScore().query().exists().field() + ">="
                       + query.scriptScore().minScore();
            } else if (query.isBool() && !query.bool().must().isEmpty()) {
                return "bool:must" + query.bool().must().stream().map(this::describe).toList()
                        .toString().replace(", ", ",");
            } else if (query.isBool()) {
                return "bool:must_not" + query.bool().mustNot().stream().map(this::describe).toList()
                        .toString().replace(", ", ",");
            }
            return query.toString();
        }
    }
}
