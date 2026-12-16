/*
 * Copyright 2016-2025 Crown Copyright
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

import stroom.ai.api.AiService;
import stroom.dictionary.api.WordListProvider;
import stroom.docref.DocRef;
import stroom.query.api.DateTimeSettings;
import stroom.query.api.ExpressionOperator;
import stroom.query.api.ExpressionOperator.Op;
import stroom.query.api.ExpressionTerm;
import stroom.query.api.ExpressionTerm.Condition;
import stroom.query.api.datasource.DenseVectorFieldConfig;
import stroom.query.api.datasource.DenseVectorFieldConfig.VectorSimilarityFunctionType;
import stroom.query.api.datasource.FieldType;
import stroom.query.common.v2.DateExpressionParser;
import stroom.query.common.v2.MockIndexFieldCache;
import stroom.search.elastic.search.ElasticQueryParams;
import stroom.search.elastic.search.SearchException;
import stroom.search.elastic.search.SearchExpressionQueryBuilder;
import stroom.search.elastic.shared.ElasticIndexDoc;
import stroom.search.elastic.shared.ElasticIndexField;
import stroom.task.api.TaskTerminatedException;

import co.elastic.clients.elasticsearch._types.KnnQuery;
import co.elastic.clients.elasticsearch._types.mapping.Property.Kind;
import co.elastic.clients.elasticsearch._types.query_dsl.BoolQuery;
import co.elastic.clients.elasticsearch._types.query_dsl.Query;
import co.elastic.clients.elasticsearch._types.query_dsl.RangeQuery;
import co.elastic.clients.elasticsearch._types.query_dsl.ScriptScoreQuery;
import co.elastic.clients.elasticsearch._types.query_dsl.TermQuery;
import dev.langchain4j.data.embedding.Embedding;
import dev.langchain4j.data.segment.TextSegment;
import dev.langchain4j.model.embedding.EmbeddingModel;
import dev.langchain4j.model.output.Response;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;
import org.mockito.invocation.InvocationOnMock;

import java.io.IOException;
import java.io.InterruptedIOException;
import java.io.UncheckedIOException;
import java.net.SocketTimeoutException;
import java.time.ZonedDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.stream.IntStream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.entry;
import static org.assertj.core.api.Assertions.tuple;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.when;

public class TestSearchExpressionQueryBuilder {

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
                                                  + "threshold. Set one on the index to exclude rows similar "
                                                  + "to the text.";
    private static final String NOT_NARROWED_MESSAGE = "Vector field 'vec' cannot be negated in a search that "
                                                       + "nothing else narrows, as the similarity of every row "
                                                       + "would be checked. AND it with another condition, such "
                                                       + "as a feed, or set a time range if the index has a "
                                                       + "time field.";

    private final EmbeddingModel embeddingModel = Mockito.mock(EmbeddingModel.class);
    private final WordListProvider wordListProvider = Mockito.mock(WordListProvider.class);

    @Test
    public void testBuildQuery() {
        final MockIndexFieldCache indexFieldCache = new MockIndexFieldCache();
        final ExpressionOperator.Builder expressionBuilder = ExpressionOperator.builder().op(Op.AND);
        final SearchExpressionQueryBuilder builder = new SearchExpressionQueryBuilder(
                null,
                ElasticIndexDoc.builder().uuid(UUID.randomUUID().toString()).build(),
                indexFieldCache,
                null,
                DateTimeSettings.builder().build()
        );

        final ElasticIndexField answerField = ElasticIndexField
                .builder()
                .fldName("answer")
                .nativeType("long")
                .fldType(FieldType.LONG)
                .build();

        indexFieldCache.put(answerField.getFldName(), answerField);
        final Long answerFieldValue = 42L;

        // Single numeric EQUALS condition contained within the default AND clause

        expressionBuilder.addTerm(answerField.getFldName(), Condition.EQUALS, answerFieldValue.toString());
        ElasticQueryParams queryBuilder = builder.buildQuery(expressionBuilder.build());

        Assertions.assertTrue(queryBuilder.getQuery().isBool(), "Is a `bool` query");
        BoolQuery boolQuery = queryBuilder.getQuery().bool();
        Assertions.assertEquals(1, boolQuery.must().size(), "Bool query contains exactly one item");

        final TermQuery termQuery = boolQuery.must().getFirst().term();
        Assertions.assertEquals(answerField.getFldName(), termQuery.field(), "Field name is correct");
        Assertions.assertEquals(answerFieldValue, termQuery.value().longValue(), "Query value is correct");

        // Add a second text EQUALS condition
        final ElasticIndexField nameField = ElasticIndexField
                .builder()
                .fldName("name")
                .nativeType(Kind.Text.jsonValue())
                .fldType(FieldType.TEXT)
                .build();
        indexFieldCache.put(nameField.getFldName(), nameField);

        // Add a nested NOT GREATER THAN date condition
        final ElasticIndexField dateField = ElasticIndexField
                .builder()
                .fldName("date")
                .nativeType(Kind.Date.jsonValue())
                .fldType(FieldType.DATE)
                .build();
        indexFieldCache.put(dateField.getFldName(), dateField);
        final String nowStr = "2021-02-17T01:23:34.000";
        final long expectedParsedDateFieldValue = 1613525014000L;

        // Parse the date/time. Must specify UTC for `timeZoneId`, otherwise the local system timezone will be used
        final Optional<ZonedDateTime> expectedDate = DateExpressionParser.parse(nowStr);
        Assertions.assertTrue(expectedDate.isPresent(), "Date was parsed");
        final long dateFieldValue = expectedDate.get().toInstant().toEpochMilli();
        Assertions.assertEquals(expectedParsedDateFieldValue, dateFieldValue, "Parsed date value is correct");

        final ExpressionOperator notOperator = ExpressionOperator.builder()
                .op(Op.NOT)
                .addTerm(dateField.getFldName(), Condition.GREATER_THAN, nowStr)
                .build();

        expressionBuilder.addOperator(notOperator);
        queryBuilder = builder.buildQuery(expressionBuilder.build());

        boolQuery = queryBuilder.getQuery().bool();
        Assertions.assertEquals(2, boolQuery.must().size(), "Bool query contains exactly two items");
        final BoolQuery innerBoolQuery = boolQuery.must().get(1).bool();
        Assertions.assertEquals(1, innerBoolQuery.mustNot().size(),
                "Inner bool query contains one item");

        final RangeQuery firstRangeQuery = innerBoolQuery.mustNot().getFirst().range();
        Assertions.assertEquals(dateField.getFldName(), firstRangeQuery.untyped().field(),
                "Field name of first range query is correct");
    }

    @Test
    void testVectorTermAloneHasNoFilter() {
        final ElasticQueryParams params = buildQuery(ExpressionOperator.builder()
                .addTerm(VECTOR_FIELD, Condition.EQUALS, "a")
                .build());

        assertThat(getKnnQueries(params.getQuery()))
                .singleElement()
                .satisfies(knn -> assertThat(knn.filter()).isEmpty());
    }

    @Test
    void testVectorTermAndOtherTermIsFiltered() {
        final ElasticQueryParams params = buildQuery(ExpressionOperator.builder()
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
        final ElasticQueryParams params = buildQuery(ExpressionOperator.builder()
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
    void testVectorInNestedObjectAloneGivesNoWarning() {
        final ElasticQueryParams params = buildQuery(ExpressionOperator.builder()
                .addTerm(NESTED_VECTOR_FIELD, Condition.EQUALS, "a")
                .build());

        assertThat(params.getWarnings())
                .isEmpty();
    }

    @Test
    void testFilterIsPassedIntoOrAndNestedAnd() {
        // feed = x AND NOT status = y AND (v = a OR (v = b AND type = z))
        final ElasticQueryParams params = buildQuery(ExpressionOperator.builder()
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
        assertThatThrownBy(() -> buildQuery(ExpressionOperator.builder()
                .addTerm(FEED_FIELD, Condition.EQUALS, "x")
                .addOperator(not(VECTOR_FIELD, "a"))
                .build()))
                .isInstanceOf(SearchException.class)
                .hasMessage(NEGATED_MESSAGE);
    }

    @Test
    void testNotEqualsOnVectorTermWithoutAThresholdIsRefused() {
        assertThatThrownBy(() -> buildQuery(ExpressionOperator.builder()
                .addTerm(FEED_FIELD, Condition.EQUALS, "x")
                .addTerm(VECTOR_FIELD, Condition.NOT_EQUALS, "a")
                .build()))
                .isInstanceOf(SearchException.class)
                .hasMessage(NEGATED_MESSAGE);
    }

    @Test
    void testNotOnVectorTermRemovesSimilarDocuments() {
        final ElasticQueryParams params = buildQuery(ExpressionOperator.builder()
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
        final ElasticQueryParams params = buildQuery(ExpressionOperator.builder()
                .addTerm(FEED_FIELD, Condition.EQUALS, "x")
                .addTerm(VECTOR_FIELD, Condition.NOT_EQUALS, "a")
                .build(), THRESHOLD);

        assertThat(params.getQuery().bool().must())
                .extracting(this::describe)
                .containsExactly("term:feed=x", "bool:must_not[similar:vec>=0.8]");
    }

    @Test
    void testNotOnDictionaryRemovesDocumentsSimilarToAnyLine() {
        final ElasticQueryParams params = buildQuery(ExpressionOperator.builder()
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
        final ElasticQueryParams params = buildQuery(ExpressionOperator.builder()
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
        assertThatThrownBy(() -> buildQuery(ExpressionOperator.builder()
                .addOperator(not(VECTOR_FIELD, "a"))
                .build(), THRESHOLD))
                .isInstanceOf(SearchException.class)
                .hasMessage(NOT_NARROWED_MESSAGE);
        assertThatThrownBy(() -> buildQuery(ExpressionOperator.builder()
                .addTerm(VECTOR_FIELD, Condition.NOT_EQUALS, "a")
                .build(), THRESHOLD))
                .isInstanceOf(SearchException.class)
                .hasMessage(NOT_NARROWED_MESSAGE);
    }

    @Test
    void testOtherNegatedConditionsDoNotNarrow() {
        assertThatThrownBy(() -> buildQuery(ExpressionOperator.builder()
                .addTerm(FEED_FIELD, Condition.NOT_EQUALS, "x")
                .addOperator(not(STATUS_FIELD, "y"))
                .addOperator(not(VECTOR_FIELD, "a"))
                .build(), THRESHOLD))
                .isInstanceOf(SearchException.class)
                .hasMessage(NOT_NARROWED_MESSAGE);
    }

    @Test
    void testConditionMatchingEveryDocumentDoesNotNarrow() {
        assertThatThrownBy(() -> buildQuery(ExpressionOperator.builder()
                .addTerm(FEED_FIELD, Condition.EQUALS, "*")
                .addOperator(not(VECTOR_FIELD, "a"))
                .build(), THRESHOLD))
                .isInstanceOf(SearchException.class)
                .hasMessage(NOT_NARROWED_MESSAGE);
        assertThatThrownBy(() -> buildQuery(ExpressionOperator.builder()
                .addTerm(VECTOR_FIELD, Condition.EQUALS, "*")
                .addOperator(not(VECTOR_FIELD, "a"))
                .build(), THRESHOLD))
                .isInstanceOf(SearchException.class)
                .hasMessage(NOT_NARROWED_MESSAGE);
    }

    @Test
    void testOrNarrowsOnlyIfEveryBranchDoes() {
        assertThatThrownBy(() -> buildQuery(ExpressionOperator.builder()
                .addOperator(ExpressionOperator.builder()
                        .op(Op.OR)
                        .addTerm(FEED_FIELD, Condition.EQUALS, "x")
                        .addOperator(not(STATUS_FIELD, "y"))
                        .build())
                .addOperator(not(VECTOR_FIELD, "a"))
                .build(), THRESHOLD))
                .isInstanceOf(SearchException.class)
                .hasMessage(NOT_NARROWED_MESSAGE);

        final ElasticQueryParams params = buildQuery(ExpressionOperator.builder()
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
        final ElasticQueryParams params = buildQuery(ExpressionOperator.builder()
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
        final ElasticQueryParams params = buildQuery(ExpressionOperator.builder()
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
        final ElasticQueryParams params = buildQuery(ExpressionOperator.builder()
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
        final ElasticQueryParams params = buildQuery(ExpressionOperator.builder()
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
        final ElasticQueryParams params = buildQuery(ExpressionOperator.builder()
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
        final ElasticQueryParams params = buildQuery(ExpressionOperator.builder()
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
        final ElasticQueryParams params = buildQuery(ExpressionOperator.builder()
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
        final ElasticQueryParams params = buildQuery(ExpressionOperator.builder()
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
            assertThatThrownBy(() -> buildQuery(ExpressionOperator.builder()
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
        assertThatThrownBy(() -> buildQuery(ExpressionOperator.builder()
                .addTerm(VECTOR_FIELD, Condition.EQUALS, "a")
                .build(), 1.5F))
                .isInstanceOf(SearchException.class)
                .hasMessage("The index's similarity threshold cannot be used with vector field 'vec'. "
                            + "The similarity threshold must be a number from 0 to 1, or blank for none.");
    }

    @Test
    void testThresholdIsNotUsedOnMaximumInnerProductField() {
        // The threshold is set once for the index, so it does not stop this field being searched.
        final ElasticQueryParams params = buildQuery(ExpressionOperator.builder()
                .addTerm(MIP_VECTOR_FIELD, Condition.EQUALS, "a")
                .build(), THRESHOLD);

        assertThat(getKnnQueries(params.getQuery()))
                .hasSize(1);
        assertThat(getSimilarityChecks(params.getQuery()))
                .isEmpty();
        assertThat(params.getWarnings())
                .containsExactly("The index's similarity threshold is not used on vector field 'mvec', as it "
                                 + "uses maximum inner product, whose scores are not limited to 0 to 1. Its "
                                 + "nearest matches are not cut.");
    }

    @Test
    void testThresholdIsNotUsedOnFieldWithoutFloatVectors() {
        final ElasticQueryParams params = buildQuery(ExpressionOperator.builder()
                .addTerm(BYTE_VECTOR_FIELD, Condition.EQUALS, "a")
                .build(), THRESHOLD);

        assertThat(getKnnQueries(params.getQuery()))
                .hasSize(1);
        assertThat(getSimilarityChecks(params.getQuery()))
                .isEmpty();
        assertThat(params.getWarnings())
                .containsExactly("The index's similarity threshold is not used on vector field 'bvec', as it "
                                 + "does not hold float vectors, its similarity function could not be read, "
                                 + "or the indices the index name matches score it differently. Its nearest "
                                 + "matches are not cut.");
    }

    @Test
    void testNegatedTermOnMaximumInnerProductFieldIsRefused() {
        assertThatThrownBy(() -> buildQuery(ExpressionOperator.builder()
                .addTerm(FEED_FIELD, Condition.EQUALS, "x")
                .addOperator(not(MIP_VECTOR_FIELD, "a"))
                .build(), THRESHOLD))
                .isInstanceOf(SearchException.class)
                .hasMessage("Vector field 'mvec' cannot be negated, as it uses maximum inner product, whose "
                            + "scores are not limited to 0 to 1, so the index's similarity threshold cannot "
                            + "be used with it.");
    }

    @Test
    void testNegatedTermOnFieldWithoutFloatVectorsIsRefused() {
        assertThatThrownBy(() -> buildQuery(ExpressionOperator.builder()
                .addTerm(FEED_FIELD, Condition.EQUALS, "x")
                .addTerm(BYTE_VECTOR_FIELD, Condition.NOT_EQUALS, "a")
                .build(), THRESHOLD))
                .isInstanceOf(SearchException.class)
                .hasMessage("Vector field 'bvec' cannot be negated, as it does not hold float vectors, its "
                            + "similarity function could not be read, or the indices the index name matches "
                            + "score it differently, so the index's similarity threshold cannot be used with "
                            + "it.");
    }

    @Test
    void testInWithNoValuesDoesNotNarrow() {
        // It is left out of the query, so it limits nothing.
        assertThatThrownBy(() -> buildQuery(ExpressionOperator.builder()
                .addTerm(FEED_FIELD, Condition.IN, " , ,")
                .addOperator(not(VECTOR_FIELD, "a"))
                .build(), THRESHOLD))
                .isInstanceOf(SearchException.class)
                .hasMessage(NOT_NARROWED_MESSAGE);

        final ElasticQueryParams params = buildQuery(ExpressionOperator.builder()
                .addTerm(FEED_FIELD, Condition.IN, ",x")
                .addOperator(not(VECTOR_FIELD, "a"))
                .build(), THRESHOLD);
        assertThat(getSimilarityChecks(params.getQuery()))
                .hasSize(1);
    }

    @Test
    void testFieldsWithoutFloatVectorsAreSearchedWithoutAThreshold() {
        final ElasticQueryParams params = buildQuery(ExpressionOperator.builder()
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
        assertThatThrownBy(() -> buildQuery(ExpressionOperator.builder()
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
        assertThatThrownBy(() -> buildQuery(ExpressionOperator.builder()
                .addTerm(VECTOR_FIELD, Condition.IN, "a,b")
                .build()))
                .isInstanceOf(SearchException.class)
                .hasMessage("Condition 'in' cannot be used on vector field 'vec'. "
                            + "Use '=', or 'in dictionary' to search for several texts.");
    }

    @Test
    void testExistsTestOnVectorFieldIsNotAVectorTerm() {
        final ElasticQueryParams params = buildQuery(ExpressionOperator.builder()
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
        final ElasticQueryParams params = buildQuery(ExpressionOperator.builder()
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

        final ElasticQueryParams params = buildQuery(ExpressionOperator.builder()
                .addTerm(FEED_FIELD, Condition.EQUALS, "x")
                .addDocRefTerm(VECTOR_FIELD, Condition.IN_DICTIONARY, DICTIONARY)
                .build());

        assertThat(params.getQuery().bool().must())
                .extracting(this::describe)
                .containsExactly("term:feed=x", "match_none");
    }

    @Test
    void testBlankVectorTermInsideNotIsIgnored() {
        final ElasticQueryParams params = buildQuery(ExpressionOperator.builder()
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

        final ElasticQueryParams params = buildQuery(ExpressionOperator.builder()
                .addDocRefTerm(VECTOR_FIELD, Condition.IN_DICTIONARY, DICTIONARY)
                .build());

        assertThat(getKnnQueries(params.getQuery()))
                .hasSize(SearchExpressionQueryBuilder.MAX_VECTOR_TEXTS);
    }

    @Test
    void testDictionaryLongerThanTheLimitIsRefusedBeforeEmbedding() {
        final String[] lines = lines("line ", SearchExpressionQueryBuilder.MAX_VECTOR_TEXTS + 1);
        when(wordListProvider.getWords(DICTIONARY)).thenReturn(lines);

        assertThatThrownBy(() -> buildQuery(ExpressionOperator.builder()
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

        assertThatThrownBy(() -> buildQuery(ExpressionOperator.builder()
                .op(Op.OR)
                .addDocRefTerm(VECTOR_FIELD, Condition.IN_DICTIONARY, DICTIONARY)
                .addDocRefTerm(VECTOR_FIELD, Condition.IN_DICTIONARY, otherDictionary)
                .build()))
                .isInstanceOf(SearchException.class)
                .hasMessage("The query searches for " + (half * 2) + " vector texts. A vector search can use at most "
                            + SearchExpressionQueryBuilder.MAX_VECTOR_TEXTS + ".");
    }

    @Test
    void testTooFewEmbeddingsAreRefused() {
        when(embeddingModel.embedAll(Mockito.anyList()))
                .thenReturn(Response.from(List.of(Embedding.from(new float[]{1F, 0F}))));

        assertThatThrownBy(() -> buildQuery(ExpressionOperator.builder()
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
            assertThatThrownBy(() -> buildQuery(ExpressionOperator.builder()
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
            assertThatThrownBy(() -> buildQuery(ExpressionOperator.builder()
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

        assertThatThrownBy(() -> buildQuery(ExpressionOperator.builder()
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

        assertThatThrownBy(() -> buildQuery(ExpressionOperator.builder()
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
        final ElasticQueryParams params = buildQuery(ExpressionOperator.builder()
                .op(Op.OR)
                .addTerm(VECTOR_FIELD, Condition.EQUALS, "a")
                .addTerm(VECTOR_FIELD, Condition.EQUALS, "b")
                .build());

        assertThat(params.getKnnFieldQueries().get(VECTOR_FIELD))
                .containsExactly("a", "b");
    }

    @Test
    void testVectorGroupedWithItsNestedObjectIsNotFiltered() {
        // chunks.vec = a AND chunks.lang = en AND feed = x
        // From 7.14, adapted: 7.13 makes each chunks term its own nested query. The knn query
        // searches the chunks, so it gets no filter, and the user is told.
        final ElasticQueryParams params = buildQuery(ExpressionOperator.builder()
                .addTerm(NESTED_VECTOR_FIELD, Condition.EQUALS, "a")
                .addTerm(NESTED_LANG_FIELD, Condition.EQUALS, "en")
                .addTerm(FEED_FIELD, Condition.EQUALS, "x")
                .build());

        assertThat(params.getQuery().bool().must())
                .extracting(this::describe)
                .containsExactly(
                        "nested:chunks[term:chunks.lang=en]",
                        "term:feed=x",
                        "nested:chunks[knn:chunks.vec]");
        assertThat(getKnnQueries(params.getQuery()))
                .singleElement()
                .satisfies(knn -> assertThat(knn.filter()).isEmpty());
        assertThat(params.getWarnings())
                .singleElement()
                .asString()
                .contains("Vector field '" + NESTED_VECTOR_FIELD + "' is inside a nested object");
    }

    @Test
    void testNestedTermsFilterAVectorOutsideThem() {
        // vec = a AND chunks.lang = en AND chunks.part = p
        // From 7.14, adapted: 7.13 makes each chunks term its own nested query. Both filter the knn
        // query, which comes after them in the AND.
        final ElasticQueryParams params = buildQuery(ExpressionOperator.builder()
                .addTerm(VECTOR_FIELD, Condition.EQUALS, "a")
                .addTerm(NESTED_LANG_FIELD, Condition.EQUALS, "en")
                .addTerm(NESTED_PART_FIELD, Condition.EQUALS, "p")
                .build());

        final List<String> nestedTerms = List.of(
                "nested:chunks[term:chunks.lang=en]",
                "nested:chunks[term:chunks.part=p]");
        assertThat(params.getQuery().bool().must())
                .extracting(this::describe)
                .containsExactly(nestedTerms.get(0), nestedTerms.get(1), "knn:vec");
        assertThat(getKnnQueries(params.getQuery()))
                .singleElement()
                .extracting(knn -> knn.filter().stream().map(this::describe).toList())
                .isEqualTo(nestedTerms);
        assertThat(params.getWarnings())
                .isEmpty();
    }

    @Test
    void testEachVectorQueryIsNamedForItsField() {
        final ElasticQueryParams params = buildQuery(ExpressionOperator.builder()
                .addDocRefTerm(VECTOR_FIELD, Condition.IN_DICTIONARY, DICTIONARY)
                .build());

        assertThat(getKnnQueries(params.getQuery()))
                .hasSize(2)
                .extracting(KnnQuery::queryName)
                .containsOnly(SearchExpressionQueryBuilder.getKnnQueryName(VECTOR_FIELD));
    }

    @Test
    void testNestedVectorQueryIsNamedOnTheOuterNestedQuery() {
        final ElasticQueryParams params = buildQuery(ExpressionOperator.builder()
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
    void testOtherNestedQueriesAreNotNamed() {
        final ElasticQueryParams params = buildQuery(ExpressionOperator.builder()
                .addTerm(NESTED_LANG_FIELD, Condition.EQUALS, "en")
                .build());

        assertThat(params.getQuery().bool().must())
                .singleElement()
                .satisfies(query -> assertThat(query.nested().queryName()).isNull());
    }

    @Test
    void testReusedBuilderCarriesNothingIntoTheNextQuery() {
        final SearchExpressionQueryBuilder builder = createBuilder();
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

    private ElasticQueryParams buildQuery(final ExpressionOperator expression) {
        return createBuilder().buildQuery(expression);
    }

    private ElasticQueryParams buildQuery(final ExpressionOperator expression,
                                          final Float threshold) {
        return createBuilder(threshold).buildQuery(expression);
    }

    private SearchExpressionQueryBuilder createBuilder() {
        return createBuilder(null);
    }

    private SearchExpressionQueryBuilder createBuilder(final Float threshold) {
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
                        .vectorGenerationModelRef(new DocRef("OpenAIModel", "model"))
                        .vectorSimilarityThreshold(threshold)
                        .build(),
                indexFieldCache,
                wordListProvider,
                DateTimeSettings.builder().build());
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

    @BeforeEach
    void setUp() {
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
            return "similar:" + query.scriptScore().query().exists().field() + ">=" + query.scriptScore().minScore();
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
