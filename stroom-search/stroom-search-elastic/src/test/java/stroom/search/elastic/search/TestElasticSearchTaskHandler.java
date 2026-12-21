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

import stroom.ai.api.OpenAIModelStore;
import stroom.docref.DocRef;
import stroom.openai.shared.OpenAIModelDoc;
import stroom.query.api.DateTimeSettings;
import stroom.query.api.ExpressionCondition;
import stroom.query.api.ExpressionOperator;
import stroom.query.api.ExpressionOperator.Op;
import stroom.query.api.ExpressionTerm;
import stroom.query.api.ExpressionTerm.Condition;
import stroom.query.api.datasource.DenseVectorFieldConfig;
import stroom.query.api.datasource.FieldType;
import stroom.query.api.datasource.QueryField;
import stroom.query.common.v2.ConditionErrors;
import stroom.query.common.v2.Coprocessors;
import stroom.query.common.v2.ExpressionPredicateFactory;
import stroom.query.common.v2.IndexSearchPlan;
import stroom.query.common.v2.ResultStore;
import stroom.query.common.v2.WhereCheck;
import stroom.query.language.functions.ExpressionContext;
import stroom.query.language.functions.FieldIndex;
import stroom.query.language.functions.Val;
import stroom.query.language.functions.ValBoolean;
import stroom.query.language.functions.ValDateTime;
import stroom.query.language.functions.ValDouble;
import stroom.query.language.functions.ValErr;
import stroom.query.language.functions.ValIp;
import stroom.query.language.functions.ValList;
import stroom.query.language.functions.ValLong;
import stroom.query.language.functions.ValNull;
import stroom.query.language.functions.ValString;
import stroom.query.language.functions.ValuesConsumer;
import stroom.query.language.functions.ref.ErrorConsumer;
import stroom.query.language.functions.ref.LeftOut;
import stroom.search.elastic.search.ElasticSearchTaskHandler.FieldScores;
import stroom.search.elastic.search.ElasticSearchTaskHandler.RerankTarget;
import stroom.search.elastic.search.ElasticSearchTaskHandler.ScoringOutcome;
import stroom.search.elastic.shared.ElasticDenseVectorSettings;
import stroom.search.elastic.shared.ElasticIndexDoc;
import stroom.search.elastic.shared.ElasticIndexField;
import stroom.search.elastic.shared.ElasticIndexFieldSettings;
import stroom.task.api.TaskTerminatedException;
import stroom.util.shared.Severity;
import stroom.util.time.StroomDuration;

import co.elastic.clients.elasticsearch.ElasticsearchClient;
import co.elastic.clients.elasticsearch.core.search.Hit;
import co.elastic.clients.json.JsonData;
import dev.langchain4j.data.document.Metadata;
import dev.langchain4j.data.segment.TextSegment;
import dev.langchain4j.model.output.Response;
import dev.langchain4j.model.scoring.ScoringModel;
import dev.langchain4j.rag.content.Content;
import dev.langchain4j.rag.content.aggregator.ContentAggregator;
import dev.langchain4j.rag.content.aggregator.ReRankingContentAggregator;
import jakarta.json.Json;
import jakarta.json.JsonReader;
import jakarta.json.JsonValue;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.invocation.InvocationOnMock;
import org.mockito.junit.jupiter.MockitoExtension;
import tools.jackson.databind.node.ObjectNode;

import java.io.IOException;
import java.io.StringReader;
import java.math.BigInteger;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Function;
import java.util.function.Supplier;
import java.util.stream.IntStream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.entry;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/// Unit tests for the pure field resolution and value conversion helpers in [ElasticSearchTaskHandler].
/// No Elasticsearch cluster is involved; hit `fields` maps are built by hand in the shapes that
/// Elasticsearch returns them.
@ExtendWith(MockitoExtension.class)
class TestElasticSearchTaskHandler {

    private static final String VECTOR_FIELD = "vec";
    private static final String OTHER_VECTOR_FIELD = "other_vec";

    @Mock
    private ValuesConsumer valuesConsumer;
    @Mock
    private ErrorConsumer errorConsumer;
    @Mock
    private ResultStore resultStore;
    @Mock
    private OpenAIModelStore openAIModelStore;

    // --------------------------------------------------------------------------------
    // getFieldValue
    // --------------------------------------------------------------------------------

    @Test
    void testGetFieldValue_plainSingleValue() {
        final Map<String, JsonData> fields = fields("""
                {"user.name": ["Alice"]}""");

        assertThat(ElasticSearchTaskHandler.getFieldValue(fields, "user.name"))
                .isEqualTo("Alice");
    }

    @Test
    void testGetFieldValue_plainMultiValued() {
        final Map<String, JsonData> fields = fields("""
                {"tags": ["a", "b", "c"]}""");

        assertThat(ElasticSearchTaskHandler.getFieldValue(fields, "tags"))
                .isEqualTo(List.of("a", "b", "c"));
    }

    @Test
    void testGetFieldValue_plainBareScalar() {
        // Elasticsearch always returns arrays, but a bare scalar is tolerated
        final Map<String, JsonData> fields = fields("""
                {"count": 5}""");

        assertThat(ElasticSearchTaskHandler.getFieldValue(fields, "count"))
                .isEqualTo(5L);
    }

    @Test
    void testGetFieldValue_plainFieldAlongsideOthers() {
        final Map<String, JsonData> fields = fields("""
                {"user.name": ["Alice"], "user.age": [42], "host": ["web01"]}""");

        assertThat(ElasticSearchTaskHandler.getFieldValue(fields, "user.age"))
                .isEqualTo(42L);
        assertThat(ElasticSearchTaskHandler.getFieldValue(fields, "host"))
                .isEqualTo("web01");
    }

    @Test
    void testGetFieldValue_nestedSingleValue() {
        final Map<String, JsonData> fields = fields("""
                {"user": [{"name": ["Alice"]}]}""");

        assertThat(ElasticSearchTaskHandler.getFieldValue(fields, "user.name"))
                .isEqualTo("Alice");
    }

    @Test
    void testGetFieldValue_nestedAcrossSiblings() {
        // Values for the same field gathered across sibling nested objects
        final Map<String, JsonData> fields = fields("""
                {"user": [
                  {"name": ["Alice"], "age": [30]},
                  {"name": ["Bob"]},
                  {"name": ["Carol", "Caz"], "age": [25]}
                ]}""");

        assertThat(ElasticSearchTaskHandler.getFieldValue(fields, "user.name"))
                .isEqualTo(List.of("Alice", "Bob", "Carol", "Caz"));
        assertThat(ElasticSearchTaskHandler.getFieldValue(fields, "user.age"))
                .isEqualTo(List.of(30L, 25L));
    }

    @Test
    void testGetFieldValue_nestedOnlyOneSiblingHasField() {
        final Map<String, JsonData> fields = fields("""
                {"user": [{"name": ["Alice"]}, {"age": [3]}]}""");

        // Only one value collected, so a single value rather than a list is returned
        assertThat(ElasticSearchTaskHandler.getFieldValue(fields, "user.age"))
                .isEqualTo(3L);
    }

    @Test
    void testGetFieldValue_doublyNested() {
        final Map<String, JsonData> fields = fields("""
                {"a": [{"b": [{"c": [1]}, {"c": [2]}]}, {"b": [{"c": [3]}]}]}""");

        assertThat(ElasticSearchTaskHandler.getFieldValue(fields, "a.b.c"))
                .isEqualTo(List.of(1L, 2L, 3L));
    }

    @Test
    void testGetFieldValue_doublyNestedSingleValue() {
        final Map<String, JsonData> fields = fields("""
                {"a": [{"b": [{"c": [1]}]}]}""");

        assertThat(ElasticSearchTaskHandler.getFieldValue(fields, "a.b.c"))
                .isEqualTo(1L);
    }

    @Test
    void testGetFieldValue_nestedContainerWithObjectPathSegment() {
        // `a` is nested and `a.b.c` is nested, with `b` a plain object, so the inner container is keyed
        // `b.c` relative to `a`
        final Map<String, JsonData> fields = fields("""
                {"a": [{"b.c": [{"d": ["x"]}, {"d": ["y"]}]}]}""");

        assertThat(ElasticSearchTaskHandler.getFieldValue(fields, "a.b.c.d"))
                .isEqualTo(List.of("x", "y"));
    }

    @Test
    void testGetFieldValue_multiFieldInsideNested() {
        final Map<String, JsonData> fields = fields("""
                {"user": [{"name.keyword": ["x"]}, {"name.keyword": ["y"]}]}""");

        assertThat(ElasticSearchTaskHandler.getFieldValue(fields, "user.name.keyword"))
                .isEqualTo(List.of("x", "y"));
        // The text field itself was not requested, so is not present
        assertThat(ElasticSearchTaskHandler.getFieldValue(fields, "user.name"))
                .isNull();
    }

    @Test
    void testGetFieldValue_nestedAndPlainFieldsTogether() {
        final Map<String, JsonData> fields = fields("""
                {"host": ["web01"], "user": [{"name": ["Alice"]}]}""");

        assertThat(ElasticSearchTaskHandler.getFieldValue(fields, "host"))
                .isEqualTo("web01");
        assertThat(ElasticSearchTaskHandler.getFieldValue(fields, "user.name"))
                .isEqualTo("Alice");
    }

    @Test
    void testGetFieldValue_missingField() {
        final Map<String, JsonData> fields = fields("""
                {"host": ["web01"], "user": [{"name": ["Alice"]}]}""");

        assertThat(ElasticSearchTaskHandler.getFieldValue(fields, "other"))
                .isNull();
        assertThat(ElasticSearchTaskHandler.getFieldValue(fields, "user.age"))
                .isNull();
        assertThat(ElasticSearchTaskHandler.getFieldValue(fields, "host.name"))
                .isNull();
        assertThat(ElasticSearchTaskHandler.getFieldValue(fields, "a.b.c"))
                .isNull();
    }

    @Test
    void testGetFieldValue_emptyArrays() {
        final Map<String, JsonData> fields = fields("""
                {"tags": [], "user": [], "group": [{"name": []}]}""");

        assertThat(ElasticSearchTaskHandler.getFieldValue(fields, "tags"))
                .isNull();
        assertThat(ElasticSearchTaskHandler.getFieldValue(fields, "user.name"))
                .isNull();
        assertThat(ElasticSearchTaskHandler.getFieldValue(fields, "group.name"))
                .isNull();
    }

    @Test
    void testGetFieldValue_nullsSkipped() {
        final Map<String, JsonData> fields = fields("""
                {"tags": [null, "a", null], "empty": [null]}""");

        assertThat(ElasticSearchTaskHandler.getFieldValue(fields, "tags"))
                .isEqualTo("a");
        assertThat(ElasticSearchTaskHandler.getFieldValue(fields, "empty"))
                .isNull();
    }

    @Test
    void testGetFieldValue_nullOrEmptyInput() {
        assertThat(ElasticSearchTaskHandler.getFieldValue(null, "a"))
                .isNull();
        assertThat(ElasticSearchTaskHandler.getFieldValue(Map.of(), "a"))
                .isNull();
        assertThat(ElasticSearchTaskHandler.getFieldValue(fields("""
                {"a": ["x"]}"""), null))
                .isNull();
    }

    @Test
    void testGetFieldValue_jsonDataFromJson() {
        // JsonData parsed by the Elasticsearch client itself, rather than wrapping a jakarta JsonValue
        final Map<String, JsonData> fields = new HashMap<>();
        fields.put("name", JsonData.fromJson("[\"Alice\", \"Bob\"]"));
        fields.put("user", JsonData.fromJson("[{\"age\": [7]}]"));

        assertThat(ElasticSearchTaskHandler.getFieldValue(fields, "name"))
                .isEqualTo(List.of("Alice", "Bob"));
        assertThat(ElasticSearchTaskHandler.getFieldValue(fields, "user.age"))
                .isEqualTo(7L);
    }

    @Test
    void testGetFieldValue_valueTypes() {
        final Map<String, JsonData> fields = fields("""
                {
                  "long": [9007199254740993],
                  "double": [1.5],
                  "doubleWithZeroFraction": [2.0],
                  "true": [true],
                  "false": [false],
                  "string": ["text"],
                  "object": [{"type": "Point", "coordinates": [1, 2]}]
                }""");

        assertThat(ElasticSearchTaskHandler.getFieldValue(fields, "long"))
                .isEqualTo(9007199254740993L);
        assertThat(ElasticSearchTaskHandler.getFieldValue(fields, "double"))
                .isEqualTo(1.5D);
        assertThat(ElasticSearchTaskHandler.getFieldValue(fields, "doubleWithZeroFraction"))
                .isEqualTo(2.0D);
        assertThat(ElasticSearchTaskHandler.getFieldValue(fields, "true"))
                .isEqualTo(true);
        assertThat(ElasticSearchTaskHandler.getFieldValue(fields, "false"))
                .isEqualTo(false);
        assertThat(ElasticSearchTaskHandler.getFieldValue(fields, "string"))
                .isEqualTo("text");
        // Objects returned directly for a field, e.g. a geo_point, are rendered as JSON text
        assertThat(ElasticSearchTaskHandler.getFieldValue(fields, "object"))
                .isEqualTo("{\"type\":\"Point\",\"coordinates\":[1,2]}");
    }

    @Test
    void testGetFieldValue_unsignedLongAboveLongMax() {
        final Map<String, JsonData> fields = fields("""
                {"big": [18446744073709551615]}""");

        assertThatThrownBy(() -> ElasticSearchTaskHandler.getFieldValue(fields, "big"))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("field 'big'")
                .hasMessageContaining("Value 18446744073709551615 is outside the range of a long");
    }

    @Test
    void testGetFieldValue_unsignedLongJsonDataFromJson() {
        // JsonData parsed by the Elasticsearch client itself, as for a real search response
        final Map<String, JsonData> fields = new HashMap<>();
        fields.put("big", JsonData.fromJson("[18446744073709551615]"));

        assertThatThrownBy(() -> ElasticSearchTaskHandler.getFieldValue(fields, "big"))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("field 'big'");
    }

    @Test
    void testGetFieldValue_nestedUnsignedLongAboveLongMax() {
        final Map<String, JsonData> fields = fields("""
                {"user": [{"bytes": [1]}, {"bytes": [18446744073709551615]}]}""");

        assertThatThrownBy(() -> ElasticSearchTaskHandler.getFieldValue(fields, "user.bytes"))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("field 'user.bytes'");
    }

    @Test
    void testJsonValueToNative_longBoundaries() {
        // Values that fit in a long remain a Long
        assertThat(ElasticSearchTaskHandler.jsonValueToNative(Json.createValue(Long.MAX_VALUE)))
                .isEqualTo(Long.MAX_VALUE);
        assertThat(ElasticSearchTaskHandler.jsonValueToNative(Json.createValue(Long.MIN_VALUE)))
                .isEqualTo(Long.MIN_VALUE);

        // Values just outside the range of a long are rejected rather than truncated
        final BigInteger aboveMax = BigInteger.valueOf(Long.MAX_VALUE).add(BigInteger.ONE);
        final BigInteger belowMin = BigInteger.valueOf(Long.MIN_VALUE).subtract(BigInteger.ONE);
        assertThatThrownBy(() -> ElasticSearchTaskHandler.jsonValueToNative(Json.createValue(aboveMax)))
                .isInstanceOf(ArithmeticException.class)
                .hasMessageContaining("Value 9223372036854775808 is outside the range of a long");
        assertThatThrownBy(() -> ElasticSearchTaskHandler.jsonValueToNative(Json.createValue(belowMin)))
                .isInstanceOf(ArithmeticException.class)
                .hasMessageContaining("Value -9223372036854775809 is outside the range of a long");
    }

    // --------------------------------------------------------------------------------
    // collectFieldValues / findNestedSplit
    // --------------------------------------------------------------------------------

    @Test
    void testCollectFieldValues_appendsToExistingList() {
        final Map<String, JsonValue> fields = jsonFields("""
                {"user": [{"name": ["Alice"]}, {"name": ["Bob"]}]}""");
        final List<Object> out = new ArrayList<>(List.of("existing"));

        ElasticSearchTaskHandler.collectFieldValues(fields, "user.name", out);

        assertThat(out)
                .containsExactly("existing", "Alice", "Bob");
    }

    @Test
    void testCollectFieldValues_ignoresNonObjectElements() {
        final Map<String, JsonValue> fields = jsonFields("""
                {"user": ["oops", {"name": ["Alice"]}, 3]}""");
        final List<Object> out = new ArrayList<>();

        ElasticSearchTaskHandler.collectFieldValues(fields, "user.name", out);

        assertThat(out)
                .containsExactly("Alice");
    }

    @Test
    void testCollectFieldValues_nullInput() {
        final List<Object> out = new ArrayList<>();

        ElasticSearchTaskHandler.collectFieldValues(null, "a", out);
        ElasticSearchTaskHandler.collectFieldValues(jsonFields("""
                {"a": ["x"]}"""), null, out);

        assertThat(out)
                .isEmpty();
    }

    @Test
    void testCollectFieldValues_missing() {
        final List<Object> out = new ArrayList<>();

        ElasticSearchTaskHandler.collectFieldValues(jsonFields("""
                {"a": ["x"]}"""), "b.c", out);

        assertThat(out)
                .isEmpty();
    }

    @Test
    void testFindNestedSplit_singleLevel() {
        final Map<String, JsonValue> fields = jsonFields("""
                {"user": [{"name": ["Alice"]}]}""");

        assertThat(ElasticSearchTaskHandler.findNestedSplit(fields, "user.name"))
                .isEqualTo("user".length());
    }

    @Test
    void testFindNestedSplit_prefersLongestPrefix() {
        // Both `a` and `a.b` look like nested containers, so the longer one should win
        final Map<String, JsonValue> fields = jsonFields("""
                {"a": [{"x": [1]}], "a.b": [{"c": [2]}]}""");

        assertThat(ElasticSearchTaskHandler.findNestedSplit(fields, "a.b.c"))
                .isEqualTo("a.b".length());
    }

    @Test
    void testFindNestedSplit_skipsShorterWhenLongerAbsent() {
        final Map<String, JsonValue> fields = jsonFields("""
                {"a": [{"b.c": [{"d": [1]}]}]}""");

        assertThat(ElasticSearchTaskHandler.findNestedSplit(fields, "a.b.c.d"))
                .isEqualTo("a".length());
    }

    @Test
    void testFindNestedSplit_notFound() {
        final Map<String, JsonValue> fields = jsonFields("""
                {"a": ["x"], "b": [], "c": [{"d": [1]}]}""");

        // `a` is an array of scalars and `b` is empty, so neither is a nested container
        assertThat(ElasticSearchTaskHandler.findNestedSplit(fields, "a.x"))
                .isEqualTo(-1);
        assertThat(ElasticSearchTaskHandler.findNestedSplit(fields, "b.x"))
                .isEqualTo(-1);
        // No dot in the path
        assertThat(ElasticSearchTaskHandler.findNestedSplit(fields, "c"))
                .isEqualTo(-1);
        // A leading dot is not treated as a split point
        assertThat(ElasticSearchTaskHandler.findNestedSplit(fields, ".c"))
                .isEqualTo(-1);
        assertThat(ElasticSearchTaskHandler.findNestedSplit(fields, "z.y"))
                .isEqualTo(-1);
    }

    @Test
    void testFindNestedSplit_mixedArrayCountsAsContainer() {
        final Map<String, JsonValue> fields = jsonFields("""
                {"a": ["x", {"b": [1]}]}""");

        assertThat(ElasticSearchTaskHandler.findNestedSplit(fields, "a.b"))
                .isEqualTo(1);
    }

    // --------------------------------------------------------------------------------
    // Field availability and reranking
    // --------------------------------------------------------------------------------

    @Test
    void testGetUnavailableFieldNames() {
        final ElasticIndexDoc doc = elasticIndexDoc().copy()
                .fields(List.of(
                        field("host", FieldType.KEYWORD, null),
                        field("title", FieldType.TEXT, null),
                        field("title.keyword", FieldType.KEYWORD, "title"),
                        field("port", FieldType.LONG, null)))
                .fieldSettings(List.of(
                        ElasticIndexFieldSettings.builder("title").enabled(false).build(),
                        ElasticIndexFieldSettings.builder("port").enabled(false).build(),
                        ElasticIndexFieldSettings.builder("role").virtualGroups(List.of()).build()))
                .build();

        // A disabled parent disables its multi-field, and a virtual field has no values
        assertThat(ElasticSearchTaskHandler.getUnavailableFieldNames(
                doc, Set.of("host", "title.keyword", "port", "role", "unknown")))
                .containsExactlyInAnyOrder("title.keyword", "port", "role");
    }

    @Test
    void testGetUnavailableFieldNames_noSettings() {
        final ElasticIndexDoc doc = elasticIndexDoc().copy()
                .fields(List.of(field("host", FieldType.KEYWORD, null)))
                .build();

        assertThat(ElasticSearchTaskHandler.getUnavailableFieldNames(doc, Set.of("host", "unknown")))
                .isEmpty();
    }

    @Test
    void testCreateRerankTargets() {
        final OpenAIModelDoc model = OpenAIModelDoc.builder().uuid("model-uuid").name("model").build();
        when(openAIModelStore.readDocument(model.asDocRef())).thenReturn(model);
        final ElasticIndexDoc doc = vectorDoc(model.asDocRef(), "content.text", "content.score");

        final List<RerankTarget> targets = rerankHandler().createRerankTargets(doc, knnQuery("content.vector"));

        assertThat(targets).containsExactly(new RerankTarget(
                "content.vector", "content.text", "content.score", model, 0.5F, 50));
    }

    @Test
    void testCreateRerankTargets_noRerankModel() {
        final ElasticIndexDoc doc = vectorDoc(null, "content.text", "content.score");

        assertThat(rerankHandler().createRerankTargets(doc, knnQuery("content.vector")))
                .isEmpty();
        verifyNoInteractions(openAIModelStore);
    }

    @Test
    void testCreateRerankTargets_fieldNotQueried() {
        final OpenAIModelDoc model = OpenAIModelDoc.builder().uuid("model-uuid").name("model").build();
        final ElasticIndexDoc doc = vectorDoc(model.asDocRef(), "content.text", "content.score");

        assertThat(rerankHandler().createRerankTargets(doc, new ElasticQueryParams()))
                .isEmpty();
    }

    @Test
    void testCreateRerankTargets_missingTextField() {
        final OpenAIModelDoc model = OpenAIModelDoc.builder().uuid("model-uuid").name("model").build();
        final ElasticIndexDoc doc = vectorDoc(model.asDocRef(), "body.text", "content.score");

        assertThatThrownBy(() -> rerankHandler().createRerankTargets(doc, knnQuery("content.vector")))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("body.text");
    }

    @Test
    void testCreateRerankTargets_textFieldNotSet() {
        final OpenAIModelDoc model = OpenAIModelDoc.builder().uuid("model-uuid").name("model").build();
        final ElasticIndexDoc doc = vectorDoc(model.asDocRef(), null, "content.score");

        assertThatThrownBy(() -> rerankHandler().createRerankTargets(doc, knnQuery("content.vector")))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("Rerank text field is not set");
    }

    @Test
    void testCreateRerankTargets_modelNotFound() {
        final OpenAIModelDoc model = OpenAIModelDoc.builder().uuid("model-uuid").name("model").build();
        final ElasticIndexDoc doc = vectorDoc(model.asDocRef(), "content.text", "content.score");

        assertThatThrownBy(() -> rerankHandler().createRerankTargets(doc, knnQuery("content.vector")))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("Rerank model");
    }

    @Test
    void testTargetWithTooManyTextsIsLeftOutWithAWarning() {
        final OpenAIModelDoc model = OpenAIModelDoc.builder().uuid("model-uuid").name("model").build();
        final RerankTarget few = new RerankTarget("few.vector", "few.text", "few.score", model, 0.5F, 50);
        final RerankTarget atLimit = new RerankTarget("limit.vector", "limit.text", "limit.score", model, 0.5F, 50);
        final RerankTarget tooMany = new RerankTarget("many.vector", "many.text", "many.score", model, 0.5F, 50);
        final ElasticQueryParams queryParams = new ElasticQueryParams();
        queryParams.addKnnFieldQuery("few.vector", "text");
        for (int i = 0; i < ElasticSearchTaskHandler.MAX_RERANK_TEXTS; i++) {
            queryParams.addKnnFieldQuery("limit.vector", "text " + i);
        }
        for (int i = 0; i <= ElasticSearchTaskHandler.MAX_RERANK_TEXTS; i++) {
            queryParams.addKnnFieldQuery("many.vector", "text " + i);
        }

        final List<RerankTarget> targets = ElasticSearchTaskHandler.leaveOutTargetsWithTooManyTexts(
                List.of(few, atLimit, tooMany), queryParams, errorConsumer);

        assertThat(targets)
                .containsExactly(few, atLimit);
        final ArgumentCaptor<Supplier<String>> messageCaptor = ArgumentCaptor.captor();
        verify(errorConsumer).add(eq(Severity.WARNING), messageCaptor.capture());
        assertThat(messageCaptor.getValue().get())
                .contains("'many.score' will not be scored")
                .contains("has " + (ElasticSearchTaskHandler.MAX_RERANK_TEXTS + 1) + " texts")
                .contains("'many.vector'");
    }

    @Test
    void testEachHitKeepsItsHighestScoreOverEveryText() {
        // Scores for each hit, by text.
        final Map<String, Map<String, Double>> scores = Map.of(
                "cats", Map.of("cat pic", 0.9, "dog pic", 0.6, "fish pic", 0.1),
                "dogs", Map.of("cat pic", 0.2, "dog pic", 0.95, "fish pic", 0.3));
        final ScoringModel scoringModel = mock(ScoringModel.class);
        when(scoringModel.scoreAll(anyList(), anyString())).thenAnswer((final InvocationOnMock invocation) -> {
            final List<TextSegment> segments = invocation.getArgument(0);
            final Map<String, Double> textScores = scores.get(invocation.<String>getArgument(1));
            return Response.from(segments.stream()
                    .map(segment -> textScores.get(segment.text()))
                    .toList());
        });
        final ReRankingContentAggregator aggregator = ReRankingContentAggregator.builder()
                .scoringModel(scoringModel)
                .minScore(0.5)
                .build();
        final List<Content> hits = List.of(
                content("1", "cat pic"),
                content("2", "dog pic"),
                content("3", "fish pic"));

        final Map<String, Double> docIdToScoreMap = new HashMap<>();
        ElasticSearchTaskHandler.scoreAgainstEveryText(aggregator,
                new LinkedHashSet<>(List.of("cats", "dogs")),
                hits,
                docIdToScoreMap);

        // The fish hit is under the minimum for every text, so it has no score.
        assertThat(docIdToScoreMap)
                .containsOnly(entry("1", 0.9), entry("2", 0.95));
        verify(scoringModel, times(1)).scoreAll(anyList(), eq("cats"));
        verify(scoringModel, times(1)).scoreAll(anyList(), eq("dogs"));
    }

    // --------------------------------------------------------------------------------
    // Field name helpers
    // --------------------------------------------------------------------------------

    @Test
    void testFirstStringValue() {
        assertThat(ElasticSearchTaskHandler.firstStringValue(null))
                .isNull();
        assertThat(ElasticSearchTaskHandler.firstStringValue("a"))
                .isEqualTo("a");
        assertThat(ElasticSearchTaskHandler.firstStringValue(12L))
                .isEqualTo("12");
        assertThat(ElasticSearchTaskHandler.firstStringValue(List.of("a", "b")))
                .isEqualTo("a");
        assertThat(ElasticSearchTaskHandler.firstStringValue(List.of()))
                .isNull();
    }

    @Test
    void testJsonValueToNative() {
        assertThat(ElasticSearchTaskHandler.jsonValueToNative(null))
                .isNull();
        assertThat(ElasticSearchTaskHandler.jsonValueToNative(JsonValue.NULL))
                .isNull();
        assertThat(ElasticSearchTaskHandler.jsonValueToNative(JsonValue.TRUE))
                .isEqualTo(true);
        assertThat(ElasticSearchTaskHandler.jsonValueToNative(Json.createValue(3)))
                .isEqualTo(3L);
        assertThat(ElasticSearchTaskHandler.jsonValueToNative(Json.createValue(3.25D)))
                .isEqualTo(3.25D);
        assertThat(ElasticSearchTaskHandler.jsonValueToNative(Json.createValue("s")))
                .isEqualTo("s");
        assertThat(ElasticSearchTaskHandler.jsonValueToNative(JsonValue.EMPTY_JSON_ARRAY))
                .isEqualTo("[]");
    }

    // --------------------------------------------------------------------------------
    // processResultBatch (conversion to Val)
    // --------------------------------------------------------------------------------

    @Test
    void testProcessResultBatch_valuesInFieldIndexPositions() {
        final FieldIndex fieldIndex = fieldIndex("host", "user.name", "count", "ratio", "flag");
        final List<Hit<ObjectNode>> hits = List.of(
                hit("1", """
                        {
                          "host": ["web01"],
                          "user": [{"name": ["Alice"]}],
                          "count": [7],
                          "ratio": [0.5],
                          "flag": [true]
                        }"""));
        final AtomicLong hitCount = new AtomicLong();

        processResultBatch(fieldIndex, hits, hitCount);

        final List<Val[]> rows = captureRows(1);
        assertThat(rows.getFirst())
                .containsExactly(
                        ValString.create("web01"),
                        ValString.create("Alice"),
                        ValLong.create(7),
                        ValDouble.create(0.5),
                        ValBoolean.create(true));
        assertThat(hitCount)
                .hasValue(1);
        verifyNoInteractions(errorConsumer);
        verifyNoInteractions(resultStore);
    }

    // Before, the values were joined as text. A field that can have many gives a list, including the values of
    // nested objects, and any other its first.
    @Test
    void testProcessResultBatch_manyValuesAreListsAndOthersTheirFirst() {
        final FieldIndex fieldIndex = fieldIndex("tags", "user.name", "ids");
        final List<Hit<ObjectNode>> hits = List.of(
                hit("1", """
                        {
                          "tags": ["a", "b"],
                          "user": [{"name": ["Alice"]}, {"name": ["Bob"]}],
                          "ids": [1, 2, 3]
                        }"""));

        processResultBatch(fieldIndex, Set.of(), Set.of(), Set.of("tags", "user.name"), hits, new AtomicLong());

        final List<Val[]> rows = captureRows(1);
        assertThat(rows.getFirst())
                .containsExactly(
                        ValList.ofAny(List.of(ValString.create("a"), ValString.create("b"))),
                        ValList.ofAny(List.of(ValString.create("Alice"), ValString.create("Bob"))),
                        ValLong.create(1));
        verify(errorConsumer).add(eq(Severity.WARNING), any());
    }

    @Test
    void testProcessResultBatch_missingFieldsLeftNull() {
        final FieldIndex fieldIndex = fieldIndex("a", "b", "c");
        final List<Hit<ObjectNode>> hits = List.of(
                hit("1", """
                        {"b": ["x"]}"""));

        processResultBatch(fieldIndex, hits, new AtomicLong());

        final List<Val[]> rows = captureRows(1);
        assertThat(rows.getFirst())
                .containsExactly(null, ValString.create("x"), null);
    }

    @Test
    void testProcessResultBatch_hitWithNoValuesNotConsumed() {
        final FieldIndex fieldIndex = fieldIndex("a");
        final List<Hit<ObjectNode>> hits = List.of(
                hit("1", """
                        {"other": ["x"]}"""),
                hit("2", """
                        {"a": []}"""),
                hit("3", """
                        {"a": ["y"]}"""));
        final AtomicLong hitCount = new AtomicLong();

        processResultBatch(fieldIndex, hits, hitCount);

        final List<Val[]> rows = captureRows(1);
        assertThat(rows.getFirst())
                .containsExactly(ValString.create("y"));
        // Every hit is counted, even if it contributes no values
        assertThat(hitCount)
                .hasValue(3);
    }

    @Test
    void testProcessResultBatch_emptyBatch() {
        final AtomicLong hitCount = new AtomicLong();

        processResultBatch(fieldIndex("a"), List.of(), hitCount);

        verify(valuesConsumer, never()).accept(any());
        assertThat(hitCount)
                .hasValue(0);
    }

    @Test
    void testProcessResultBatch_highlights() {
        final ElasticSearchTaskHandler handler = handler(true);
        final Hit<ObjectNode> hit = Hit.of(h -> h
                .index("test-index")
                .id("1")
                .fields(fields("""
                        {"a": ["x"]}"""))
                .highlight("a", List.of("<em>x</em>", "<em>x</em>")));

        handler.processResultBatch(fieldIndex("a"),
                hitValues(fieldIndex("a"), Set.of(), Set.of(), Set.of()), List.of(), Set.of(),
                new ElasticQueryParams(), resultStore, valuesConsumer, errorConsumer, new AtomicLong(), List.of(hit),
                new HashSet<>());

        verify(resultStore).addHighlights(Set.of("<em>x</em>"));
        captureRows(1);
    }

    @Test
    void testProcessResultBatch_consumerErrorRoutedToErrorConsumer() {
        final RuntimeException exception = new RuntimeException("consumer failed");
        final ValuesConsumer failingConsumer = values -> {
            throw exception;
        };

        handler(false).processResultBatch(fieldIndex("a"),
                hitValues(fieldIndex("a"), Set.of(), Set.of(), Set.of()), List.of(), Set.of(), new ElasticQueryParams(),
                resultStore, failingConsumer, errorConsumer, new AtomicLong(),
                List.of(hit("1", """
                        {"a": ["x"]}""")), new HashSet<>());

        verify(errorConsumer).add(exception);
    }

    @Test
    void testProcessResultBatch_unsignedLongAboveLongMax() {
        final FieldIndex fieldIndex = fieldIndex("big", "small", "bigs");
        final List<Hit<ObjectNode>> hits = List.of(
                hit("1", """
                        {
                          "big": [18446744073709551615],
                          "small": [42],
                          "bigs": [1, 18446744073709551615]
                        }"""));

        processResultBatch(fieldIndex, hits, new AtomicLong());

        // No Val type can hold the value, so it is an error rather than a value; before, the whole batch was lost
        final Val[] row = captureRows(1).getFirst();
        assertThat(row[0]).isInstanceOf(ValErr.class);
        assertThat(row[0].toString())
                .contains("field 'big'")
                .contains("Value 18446744073709551615 is outside the range of a long");
        assertThat(row[1]).isEqualTo(ValLong.create(42));
        assertThat(row[2]).isInstanceOf(ValErr.class);
        verify(errorConsumer, never()).add(any(Throwable.class));
    }

    @Test
    void testProcessResultBatch_multiValuedUnsignedLongAboveLongMax() {
        final List<Hit<ObjectNode>> hits = List.of(
                hit("1", """
                        {"bigs": [1, 18446744073709551615]}"""));

        processResultBatch(fieldIndex("bigs"), hits, new AtomicLong());

        final Val[] row = captureRows(1).getFirst();
        assertThat(row[0]).isInstanceOf(ValErr.class);
        assertThat(row[0].toString()).contains("field 'bigs'");
    }

    // A hit with a value no type can hold doesn't lose the hits after it.
    @Test
    void testProcessResultBatch_aBadValueKeepsTheOtherHits() {
        final List<Hit<ObjectNode>> hits = List.of(
                hit("1", """
                        {"big": [18446744073709551615]}"""),
                hit("2", """
                        {"big": [7]}"""));

        processResultBatch(fieldIndex("big"), hits, new AtomicLong());

        final List<Val[]> rows = captureRows(2);
        assertThat(rows.get(0)[0]).isInstanceOf(ValErr.class);
        assertThat(rows.get(1)[0]).isEqualTo(ValLong.create(7));
    }

    private void processResultBatch(final FieldIndex fieldIndex,
                                    final List<Hit<ObjectNode>> hits,
                                    final AtomicLong hitCount) {
        processResultBatch(fieldIndex, Set.of(), hits, hitCount);
    }

    private void processResultBatch(final FieldIndex fieldIndex,
                                    final Set<String> dateFieldNames,
                                    final List<Hit<ObjectNode>> hits,
                                    final AtomicLong hitCount) {
        processResultBatch(fieldIndex, dateFieldNames, Set.of(), hits, hitCount);
    }

    private void processResultBatch(final FieldIndex fieldIndex,
                                    final Set<String> dateFieldNames,
                                    final Set<String> ipFieldNames,
                                    final List<Hit<ObjectNode>> hits,
                                    final AtomicLong hitCount) {
        processResultBatch(fieldIndex, dateFieldNames, ipFieldNames, Set.of(), hits, hitCount);
    }

    private void processResultBatch(final FieldIndex fieldIndex,
                                    final Set<String> dateFieldNames,
                                    final Set<String> ipFieldNames,
                                    final Set<String> manyValuesFieldNames,
                                    final List<Hit<ObjectNode>> hits,
                                    final AtomicLong hitCount) {
        handler(false).processResultBatch(fieldIndex,
                hitValues(fieldIndex, dateFieldNames, ipFieldNames, manyValuesFieldNames), List.of(), Set.of(),
                new ElasticQueryParams(), resultStore, valuesConsumer, errorConsumer, hitCount, hits, new HashSet<>());
    }

    private ElasticHitValues hitValues(final FieldIndex fieldIndex,
                                       final Set<String> dateFieldNames,
                                       final Set<String> ipFieldNames,
                                       final Set<String> manyValuesFieldNames) {
        return new ElasticHitValues(fieldIndex, dateFieldNames, ipFieldNames, manyValuesFieldNames, Set.of(),
                new ElasticQueryParams()::firstWarningOf, errorConsumer);
    }

    @Test
    void testProcessResultBatch_datesAreDatetimes() {
        // Dates are asked for as milliseconds since the epoch, which the fields API gives as text
        final FieldIndex fieldIndex = fieldIndex("time", "nanos", "times", "bad", "count");
        final List<Hit<ObjectNode>> hits = List.of(
                hit("1", """
                        {
                          "time": ["1704067200000"],
                          "nanos": ["1704067200000.123456"],
                          "times": ["1704067200000", "1704153600000"],
                          "bad": ["2024-01-01"],
                          "count": [1704067200000]
                        }"""));

        processResultBatch(fieldIndex, Set.of("time", "nanos", "times", "bad"), hits, new AtomicLong());

        final Val[] row = captureRows(1).getFirst();
        assertThat(row[0])
                .isEqualTo(ValDateTime.create(Instant.parse("2024-01-01T00:00:00Z")));
        assertThat(row[1])
                .isEqualTo(ValDateTime.create(Instant.parse("2024-01-01T00:00:00.000123456Z")));
        // Before, the values were joined as text; a field without many values gives its first, with a warning
        assertThat(row[2])
                .isEqualTo(ValDateTime.create(Instant.parse("2024-01-01T00:00:00Z")));
        verify(errorConsumer).add(eq(Severity.WARNING), any());
        assertThat(row[3])
                .isInstanceOf(ValErr.class);
        assertThat(row[3].toString())
                .contains("'2024-01-01' of date field 'bad'");
        // Not a date field, so still a number
        assertThat(row[4])
                .isEqualTo(ValLong.create(1704067200000L));
    }

    @Test
    void testProcessResultBatch_ipAddressesAreAddresses() {
        final FieldIndex fieldIndex = fieldIndex("v4", "v6", "mapped", "bad", "host");
        final List<Hit<ObjectNode>> hits = List.of(
                hit("1", """
                        {
                          "v4": ["192.168.0.1"],
                          "v6": ["2001:DB8::1"],
                          "mapped": ["::ffff:10.0.0.1"],
                          "bad": ["not an address"],
                          "host": ["10.0.0.2"]
                        }"""));

        processResultBatch(fieldIndex, Set.of(), Set.of("v4", "v6", "mapped", "bad"), hits, new AtomicLong());

        final Val[] row = captureRows(1).getFirst();
        assertThat(row[0])
                .isInstanceOf(ValIp.class)
                .hasToString("192.168.0.1");
        assertThat(row[1])
                .isInstanceOf(ValIp.class)
                .hasToString("2001:db8::1");
        // An IPv4 address mapped into IPv6 is the IPv4 address
        assertThat(row[2])
                .isInstanceOf(ValIp.class)
                .hasToString("10.0.0.1");
        // Text that isn't an address is no value, as search extraction gives it
        assertThat(row[3])
                .isEqualTo(ValNull.INSTANCE);
        // Not an address field, so still text
        assertThat(row[4])
                .isEqualTo(ValString.create("10.0.0.2"));
    }

    @Test
    void testGetIpFieldNames() {
        final ElasticIndexDoc index = ElasticIndexDoc.builder()
                .uuid("uuid")
                .name("index")
                .fields(List.of(field("source", FieldType.IPV4_ADDRESS, null),
                        field("host", FieldType.TEXT, null)))
                .build();

        assertThat(ElasticSearchTaskHandler.getIpFieldNames(index))
                .containsExactly("source");
    }

    @Test
    void testProcessResultBatch_aFieldWithManyValuesGivesAList() {
        final FieldIndex fieldIndex = fieldIndex("tags", "one", "times", "host");
        final List<Hit<ObjectNode>> hits = List.of(
                hit("1", """
                        {
                          "tags": ["a", "b"],
                          "one": ["x"],
                          "times": ["1704067200000", "1704153600000"],
                          "host": ["h1"]
                        }"""));

        processResultBatch(fieldIndex, Set.of("times"), Set.of(), Set.of("tags", "one", "times"), hits,
                new AtomicLong());

        final Val[] row = captureRows(1).getFirst();
        assertThat(row[0])
                .isEqualTo(ValList.ofAny(List.of(ValString.create("a"), ValString.create("b"))));
        // A list even of one, so that the field's type is the same in every row
        assertThat(row[1])
                .isEqualTo(ValList.ofAny(List.of(ValString.create("x"))));
        assertThat(row[2])
                .isEqualTo(ValList.ofAny(List.of(
                        ValDateTime.create(Instant.parse("2024-01-01T00:00:00Z")),
                        ValDateTime.create(Instant.parse("2024-01-02T00:00:00Z")))));
        assertThat(row[3])
                .isEqualTo(ValString.create("h1"));
        verify(errorConsumer, never()).add(eq(Severity.WARNING), any());
    }

    // The query's types, which its expressions were checked against, decide where they have the field.
    @Test
    void testProcessResultBatch_theQuerysTypesDecideWhetherAFieldGivesAList() {
        final FieldIndex fieldIndex = fieldIndex("tags", "host");
        fieldIndex.setFieldTypes(List.of(
                QueryField.createText("tags").copy().manyValues(true).build(),
                QueryField.createText("host")));
        final List<Hit<ObjectNode>> hits = List.of(
                hit("1", """
                        {"tags": ["a", "b"], "host": ["h1", "h2"]}"""));

        processResultBatch(fieldIndex, Set.of(), Set.of(), Set.of("host"), hits, new AtomicLong());

        final Val[] row = captureRows(1).getFirst();
        assertThat(row[0])
                .isEqualTo(ValList.ofAny(List.of(ValString.create("a"), ValString.create("b"))));
        assertThat(row[1])
                .isEqualTo(ValString.create("h1"));
    }

    @Test
    void testGetDateFieldNames() {
        final ElasticIndexDoc index = ElasticIndexDoc.builder()
                .uuid("uuid")
                .name("index")
                .fields(List.of(field("time", FieldType.DATE, null),
                        field("host", FieldType.TEXT, null),
                        field("count", FieldType.LONG, null)))
                .build();

        assertThat(ElasticSearchTaskHandler.getDateFieldNames(index))
                .containsExactly("time");
    }

    // --------------------------------------------------------------------------------
    // Stroom's check of each hit
    // --------------------------------------------------------------------------------

    // A hit is kept if the check passes for any value of a field it has more than once, as Elasticsearch finds a hit
    // if any of them matches; the row shows them all, for a field that can have many.
    @Test
    void testProcessResultBatch_checkPassesForAnyValueOfAField() {
        final ElasticQueryParams queryParams = new ElasticQueryParams();
        queryParams.setCheck(check("lowerCase(tags) = 'b'"), null);
        final List<Hit<ObjectNode>> hits = List.of(
                hit("1", """
                        {"tags": ["A", "B"]}"""),
                hit("2", """
                        {"tags": ["a", "c"]}"""),
                hit("3", """
                        {"other": ["b"]}"""));
        final AtomicLong hitCount = new AtomicLong();

        final FieldIndex fieldIndex = fieldIndex("tags");
        handler(false).processResultBatch(fieldIndex, hitValues(fieldIndex, Set.of(), Set.of(), Set.of("tags")),
                List.of(), Set.of(), queryParams, resultStore, valuesConsumer, errorConsumer, hitCount, hits,
                new HashSet<>());

        assertThat(captureRows(1).getFirst())
                .containsExactly(ValList.ofAny(List.of(ValString.create("A"), ValString.create("B"))));
        assertThat(hitCount).hasValue(3);
    }

    // The check reads each value as its field's type, as the row does.
    @Test
    void testValuesOf_eachValueAsItsType() {
        final Map<String, JsonData> fields = fields("""
                {"time": ["1704067200000", "1704067200001"], "ip": ["10.0.0.1"], "n": [7], "none": []}""");

        assertThat(ElasticSearchTaskHandler.valuesOf(fields, "time", Set.of("time"), Set.of()))
                .containsExactly(ValDateTime.ofStored(1704067200000L, 0), ValDateTime.ofStored(1704067200001L, 0));
        assertThat(ElasticSearchTaskHandler.valuesOf(fields, "ip", Set.of(), Set.of("ip")))
                .containsExactly(ElasticSearchTaskHandler.toIp("10.0.0.1"));
        assertThat(ElasticSearchTaskHandler.valuesOf(fields, "n", Set.of(), Set.of()))
                .containsExactly(ValLong.create(7));
        assertThat(ElasticSearchTaskHandler.valuesOf(fields, "missing", Set.of(), Set.of())).isEmpty();
    }

    // A field that the check needs and that has no values, as it is disabled, refuses the search.
    @Test
    void testCreateCheck_refusedForAFieldWithNoValues() {
        final ElasticIndexDoc doc = elasticIndexDoc().copy()
                .fields(List.of(field("port", FieldType.LONG, null)))
                .fieldSettings(List.of(ElasticIndexFieldSettings.builder("port").enabled(false).build()))
                .build();
        final ElasticQueryParams queryParams = new ElasticQueryParams();
        final ExpressionOperator where = ExpressionOperator.builder()
                .addItem(ExpressionCondition.builder().expression("port * 2 = 4").build())
                .build();
        queryParams.setPlan(IndexSearchPlan.create(name -> null, (field, text) -> true), where);
        final Coprocessors coprocessors = mock(Coprocessors.class);
        when(coprocessors.getExpressionContext()).thenReturn(ExpressionContext.builder()
                .dateTimeSettings(DateTimeSettings.builder().build())
                .build());

        assertThatThrownBy(() -> ElasticSearchTaskHandler.createCheck(doc, queryParams, coprocessors))
                .isInstanceOf(SearchException.class)
                .hasMessageContaining("'port'");
    }

    // A hit whose fields have too many values to check is kept and counted.
    @Test
    void testProcessResultBatch_hitWithTooManyValuesIsKeptAndCounted() {
        final ElasticQueryParams queryParams = new ElasticQueryParams();
        final List<String> reasons = new ArrayList<>();
        queryParams.setCheck(check("tags = 'z' and ids = 0"), new LeftOut((reason, example) -> reasons.add(reason)));
        final StringBuilder json = new StringBuilder("{\"tags\": [");
        for (int i = 0; i < 40; i++) {
            json.append(i == 0 ? "" : ", ").append("\"t").append(i).append("\"");
        }
        json.append("], \"ids\": [");
        for (int i = 0; i < 40; i++) {
            json.append(i == 0 ? "" : ", ").append(i + 1);
        }
        json.append("]}");

        handler(false).processResultBatch(fieldIndex("tags"),
                hitValues(fieldIndex("tags"), Set.of(), Set.of(), Set.of()), List.of(), Set.of(), queryParams,
                resultStore, valuesConsumer, errorConsumer, new AtomicLong(), List.of(hit("1", json.toString())),
                new HashSet<>());

        assertThat(captureRows(1)).hasSize(1);
        assertThat(reasons).containsExactly(WhereCheck.TOO_MANY_VALUES);
    }

    // A nearest neighbour search that Stroom would have to check refuses the search.
    @Test
    void testCreateCheck_refusedForADenseVector() {
        final ElasticQueryParams queryParams = new ElasticQueryParams();
        final ExpressionOperator where = ExpressionOperator.builder()
                .op(Op.OR)
                .addTerm(ExpressionTerm.builder().field("vec").condition(Condition.EQUALS).value("cats").build())
                .addItem(ExpressionCondition.builder().expression("lowerCase(tag) = 'a'").build())
                .build();
        queryParams.setPlan(IndexSearchPlan.create(
                name -> "vec".equals(name)
                        ? field("vec", FieldType.DENSE_VECTOR, null)
                        : null,
                (field, text) -> true), where);
        final Coprocessors coprocessors = mock(Coprocessors.class);
        when(coprocessors.getExpressionContext()).thenReturn(ExpressionContext.builder()
                .dateTimeSettings(DateTimeSettings.builder().build())
                .build());

        assertThatThrownBy(() -> ElasticSearchTaskHandler.createCheck(elasticIndexDoc(), queryParams, coprocessors))
                .isInstanceOf(SearchException.class)
                .hasMessageContaining("'vec'");
    }

    // Without a plan, as for a query built by another means, every hit is kept.
    @Test
    void testCreateCheck_noneWithoutAPlan() {
        assertThat(ElasticSearchTaskHandler.createCheck(elasticIndexDoc(), new ElasticQueryParams(), null)).isNull();
    }

    private static WhereCheck check(final String condition) {
        final ExpressionOperator where = ExpressionOperator.builder()
                .addItem(ExpressionCondition.builder().expression(condition).build())
                .build();
        final IndexSearchPlan plan = IndexSearchPlan.create(name -> null, (field, text) -> true);
        return WhereCheck.create(
                        where,
                        plan::isChecked,
                        new FieldIndex(),
                        plan::fieldType,
                        DateTimeSettings.builder().build(),
                        new ExpressionPredicateFactory(),
                        ConditionErrors.logged(condition))
                .orElseThrow();
    }

    private List<Val[]> captureRows(final int expectedCount) {
        final ArgumentCaptor<Val[]> captor = ArgumentCaptor.forClass(Val[].class);
        verify(valuesConsumer, times(expectedCount)).accept(captor.capture());
        return captor.getAllValues();
    }

    private static ElasticSearchTaskHandler handler(final boolean highlight) {
        final ElasticSearchConfig config = new ElasticSearchConfig(
                highlight, StroomDuration.ofMinutes(1), null, null, null, null);
        return new ElasticSearchTaskHandler(
                () -> config, null, null, null, null, null, null);
    }

    private ElasticSearchTaskHandler rerankHandler() {
        return new ElasticSearchTaskHandler(null, null, null, null, openAIModelStore, null, null);
    }

    private static ElasticQueryParams knnQuery(final String vectorFieldName) {
        final ElasticQueryParams queryParams = new ElasticQueryParams();
        queryParams.addKnnFieldQuery(vectorFieldName, "some text");
        return queryParams;
    }

    private static ElasticIndexDoc vectorDoc(final DocRef rerankModelRef,
                                             final String rerankTextField,
                                             final String rerankScoreField) {
        final DenseVectorFieldConfig config = DenseVectorFieldConfig.builder()
                .rerankModelRef(rerankModelRef)
                .rerankScoreMinimum(0.5F)
                .rerankBatchSize(50)
                .build();
        return elasticIndexDoc().copy()
                .fields(List.of(
                        field("content.vector", FieldType.DENSE_VECTOR, null),
                        field("content.text", FieldType.TEXT, null)))
                .fieldSettings(List.of(ElasticIndexFieldSettings.builder("content.vector")
                        .denseVector(new ElasticDenseVectorSettings(config, rerankTextField, rerankScoreField))
                        .build()))
                .build();
    }

    private static ElasticIndexField field(final String name, final FieldType type, final String multiFieldParent) {
        return ElasticIndexField.builder()
                .fldName(name)
                .fldType(type)
                .multiFieldParent(multiFieldParent)
                .build();
    }

    private static ElasticIndexDoc elasticIndexDoc() {
        return ElasticIndexDoc.builder()
                .uuid("test-uuid")
                .name("test")
                .indexName("test-index")
                .build();
    }

    private static FieldIndex fieldIndex(final String... fieldNames) {
        final FieldIndex fieldIndex = new FieldIndex();
        for (final String fieldName : fieldNames) {
            fieldIndex.create(fieldName);
        }
        return fieldIndex;
    }

    @Test
    void testFailedCallForOneTextKeepsTheOtherTextsScores() {
        final ScoringModel scoringModel = mock(ScoringModel.class);
        when(scoringModel.scoreAll(anyList(), eq("cats"))).thenAnswer((final InvocationOnMock invocation) -> {
            final List<TextSegment> segments = invocation.getArgument(0);
            return Response.from(segments.stream()
                    .map(segment -> segment.text().equals("cat pic")
                            ? 0.9
                            : 0.1)
                    .toList());
        });
        when(scoringModel.scoreAll(anyList(), eq("dogs"))).thenThrow(new RuntimeException("model unavailable"));
        final ReRankingContentAggregator aggregator = ReRankingContentAggregator.builder()
                .scoringModel(scoringModel)
                .minScore(0.5)
                .build();
        final List<Content> hits = List.of(
                content("1", "cat pic"),
                content("2", "dog pic"));

        final Map<String, Double> docIdToScoreMap = new HashMap<>();
        final ScoringOutcome outcome = ElasticSearchTaskHandler.scoreAgainstEveryText(aggregator,
                new LinkedHashSet<>(List.of("dogs", "cats")),
                hits,
                docIdToScoreMap);

        assertThat(docIdToScoreMap)
                .containsOnly(entry("1", 0.9));
        // The dog hit might have scored for "dogs", so the minimum must not cut it.
        assertThat(outcome.notScoredDocIds())
                .containsOnly("2");
        assertThat(outcome.firstProblem())
                .isEqualTo("model unavailable");
    }

    @Test
    void testNoFailureLeavesNothingUnscored() {
        final ScoringModel scoringModel = mock(ScoringModel.class);
        when(scoringModel.scoreAll(anyList(), anyString())).thenAnswer((final InvocationOnMock invocation) -> {
            final List<TextSegment> segments = invocation.getArgument(0);
            return Response.from(segments.stream().map(segment -> 0.1).toList());
        });
        final ReRankingContentAggregator aggregator = ReRankingContentAggregator.builder()
                .scoringModel(scoringModel)
                .minScore(0.5)
                .build();

        final ScoringOutcome outcome = ElasticSearchTaskHandler.scoreAgainstEveryText(aggregator,
                Set.of("cats"),
                List.of(content("1", "fish pic")),
                new HashMap<>());

        assertThat(outcome.notScoredDocIds())
                .isEmpty();
        assertThat(outcome.firstProblem())
                .isNull();
    }

    @Test
    void testHitsAreSentInCallsOfTheBatchLimit() {
        final int limit = DenseVectorFieldConfig.MAX_RERANK_BATCH_SIZE;
        final ScoringModel scoringModel = mock(ScoringModel.class);
        when(scoringModel.scoreAll(anyList(), anyString())).thenAnswer((final InvocationOnMock invocation) -> {
            final List<TextSegment> segments = invocation.getArgument(0);
            return Response.from(segments.stream().map(segment -> 0.9).toList());
        });
        final ReRankingContentAggregator aggregator = ReRankingContentAggregator.builder()
                .scoringModel(scoringModel)
                .minScore(0.5)
                .build();
        final List<Content> hits = IntStream.range(0, limit + 5)
                .mapToObj(i -> content(String.valueOf(i), "pic " + i))
                .toList();

        final Map<String, Double> docIdToScoreMap = new HashMap<>();
        ElasticSearchTaskHandler.scoreAgainstEveryText(aggregator, Set.of("cats"), hits, docIdToScoreMap);

        assertThat(docIdToScoreMap)
                .hasSize(limit + 5);
        final ArgumentCaptor<List<TextSegment>> captor = ArgumentCaptor.captor();
        verify(scoringModel, times(2)).scoreAll(captor.capture(), eq("cats"));
        assertThat(captor.getAllValues())
                .extracting(List::size)
                .containsExactly(limit, 5);
    }

    @Test
    void testScoreMinimumKeepsItsDecimalValue() {
        // 0.8F widened directly is 0.800000011920929, which would leave out a score of 0.8.
        assertThat(ElasticSearchTaskHandler.toMinScore(0.8F))
                .isEqualTo(0.8);
        assertThat(ElasticSearchTaskHandler.toMinScore(0F))
                .isEqualTo(0.0);
    }

    @Test
    void testSecondVectorFieldForTheSameScoreFieldIsLeftOut() {
        final OpenAIModelDoc model = OpenAIModelDoc.builder().uuid("model-uuid").name("model").build();
        final RerankTarget first = new RerankTarget("doc.vecA", "doc.text", "doc.score", model, 0.5F, 50);
        final RerankTarget second = new RerankTarget("doc.vecB", "doc.text", "doc.score", model, 0.5F, 50);
        final RerankTarget other = new RerankTarget("other.vec", "other.text", "other.score", model, 0.5F, 50);

        final List<RerankTarget> targets = ElasticSearchTaskHandler.leaveOutTargetsSharingScoreField(
                List.of(first, second, other), errorConsumer);

        assertThat(targets)
                .containsExactly(first, other);
        final ArgumentCaptor<Supplier<String>> messageCaptor = ArgumentCaptor.captor();
        verify(errorConsumer).add(eq(Severity.WARNING), messageCaptor.capture());
        assertThat(messageCaptor.getValue().get())
                .contains("'doc.vecB' will not be reranked")
                .contains("'doc.score'")
                .contains("'doc.vecA'");
    }

    @Test
    void testTargetsWithTheirOwnScoreFieldsAreAllKept() {
        final OpenAIModelDoc model = OpenAIModelDoc.builder().uuid("model-uuid").name("model").build();
        final RerankTarget first = new RerankTarget("a.vector", "a.text", "a.score", model, 0.5F, 50);
        final RerankTarget second = new RerankTarget("b.vector", "b.text", "b.score", model, 0.5F, 50);

        final List<RerankTarget> targets = ElasticSearchTaskHandler.leaveOutTargetsSharingScoreField(
                List.of(first, second), errorConsumer);

        assertThat(targets)
                .containsExactly(first, second);
        verifyNoInteractions(errorConsumer);
    }

    @Test
    void testOnlyHitsInAFailedCallAreLeftUnscored() {
        final int limit = DenseVectorFieldConfig.MAX_RERANK_BATCH_SIZE;
        final ScoringModel scoringModel = mock(ScoringModel.class);
        // The first call of 200 works, and every hit in it is below the minimum. The second fails.
        when(scoringModel.scoreAll(anyList(), anyString()))
                .thenAnswer((final InvocationOnMock invocation) -> {
                    final List<TextSegment> segments = invocation.getArgument(0);
                    return Response.from(segments.stream().map(segment -> 0.1).toList());
                })
                .thenThrow(new RuntimeException("model unavailable"));
        final ReRankingContentAggregator aggregator = ReRankingContentAggregator.builder()
                .scoringModel(scoringModel)
                .minScore(0.5)
                .build();
        final List<Content> hits = IntStream.range(0, limit + 5)
                .mapToObj(i -> content(String.valueOf(i), "pic " + i))
                .toList();

        final ScoringOutcome outcome = ElasticSearchTaskHandler.scoreAgainstEveryText(aggregator,
                Set.of("cats"),
                hits,
                new HashMap<>());

        // The hits in the first call were scored, below the minimum, so the minimum still cuts them.
        assertThat(outcome.notScoredDocIds())
                .containsExactlyInAnyOrderElementsOf(IntStream.range(limit, limit + 5)
                        .mapToObj(String::valueOf)
                        .toList());
        assertThat(outcome.firstProblem())
                .isEqualTo("model unavailable");
    }

    @Test
    void testHitInAFailedCallForOneTextButScoredForAnotherIsNotUnscored() {
        final ScoringModel scoringModel = mock(ScoringModel.class);
        when(scoringModel.scoreAll(anyList(), eq("cats"))).thenThrow(new RuntimeException("model unavailable"));
        when(scoringModel.scoreAll(anyList(), eq("dogs"))).thenAnswer((final InvocationOnMock invocation) -> {
            final List<TextSegment> segments = invocation.getArgument(0);
            return Response.from(segments.stream().map(segment -> 0.9).toList());
        });
        final ReRankingContentAggregator aggregator = ReRankingContentAggregator.builder()
                .scoringModel(scoringModel)
                .minScore(0.5)
                .build();

        final Map<String, Double> docIdToScoreMap = new HashMap<>();
        final ScoringOutcome outcome = ElasticSearchTaskHandler.scoreAgainstEveryText(aggregator,
                new LinkedHashSet<>(List.of("cats", "dogs")),
                List.of(content("1", "dog pic")),
                docIdToScoreMap);

        assertThat(docIdToScoreMap)
                .containsOnly(entry("1", 0.9));
        assertThat(outcome.notScoredDocIds())
                .isEmpty();
    }

    @Test
    void testStoppedSearchIsPassedOnNotTreatedAsAFailedCall() {
        final ContentAggregator aggregator = mock(ContentAggregator.class);
        when(aggregator.aggregate(any())).thenThrow(new TaskTerminatedException());

        assertThatThrownBy(() -> ElasticSearchTaskHandler.scoreAgainstEveryText(aggregator,
                new LinkedHashSet<>(List.of("cats", "dogs")),
                List.of(content("1", "cat pic")),
                new HashMap<>()))
                .isInstanceOf(TaskTerminatedException.class);
        verify(aggregator, times(1)).aggregate(any());
    }

    @Test
    void testHitFoundByARerankedVectorAndBelowTheMinimumIsCut() {
        assertThat(isCut("1", Set.of(knnName(VECTOR_FIELD)), Set.of(), Set.of()))
                .isTrue();
    }

    @Test
    void testHitFoundByARerankedVectorAndScoredIsKept() {
        assertThat(isCut("1", Set.of(knnName(VECTOR_FIELD)), Set.of(), Map.of("1", 0.9), Set.of()))
                .isFalse();
    }

    @Test
    void testHitMatchedOnlyByAPlainTermIsKept() {
        // feed = x OR vec = cats, where the hit matched only feed = x.
        assertThat(isCut("1", Set.of(), Set.of(), Set.of()))
                .isFalse();
    }

    @Test
    void testHitFoundByALeftOutVectorIsKept() {
        // The other vector field had too many texts to rerank.
        assertThat(isCut("1", Set.of(knnName(VECTOR_FIELD), knnName(OTHER_VECTOR_FIELD)),
                Set.of(OTHER_VECTOR_FIELD), Set.of()))
                .isFalse();
    }

    @Test
    void testHitNotScoredIsKept() {
        // It had no rerank text, or a failed call left it unscored.
        assertThat(isCut("1", Set.of(knnName(VECTOR_FIELD)), Set.of(), Set.of("1")))
                .isFalse();
    }

    @Test
    void testHitWithNoTextForAnotherFieldIsStillCutByTheFieldThatFoundIt() {
        // vec = x OR other_vec = y. Only vec found the hit, and it scored below the minimum there.
        // It has no text for other_vec, but other_vec did not find it, so that does not save it.
        assertThat(ElasticSearchTaskHandler.isCutByScoreMinimum("1",
                Set.of(knnName(VECTOR_FIELD)),
                Map.of(VECTOR_FIELD, new FieldScores(Map.of(), Set.of()),
                        OTHER_VECTOR_FIELD, new FieldScores(Map.of(), Set.of("1"))),
                Set.of()))
                .isTrue();
    }

    @Test
    void testHitEitherFieldFoundIsKeptIfOneCouldNotScoreIt() {
        assertThat(ElasticSearchTaskHandler.isCutByScoreMinimum("1",
                Set.of(knnName(VECTOR_FIELD), knnName(OTHER_VECTOR_FIELD)),
                Map.of(VECTOR_FIELD, new FieldScores(Map.of(), Set.of()),
                        OTHER_VECTOR_FIELD, new FieldScores(Map.of(), Set.of("1"))),
                Set.of()))
                .isFalse();
    }

    @Test
    void testHitScoredByAnotherFieldIsKept() {
        assertThat(ElasticSearchTaskHandler.isCutByScoreMinimum("1",
                Set.of(knnName(VECTOR_FIELD)),
                Map.of(VECTOR_FIELD, new FieldScores(Map.of(), Set.of()),
                        OTHER_VECTOR_FIELD, new FieldScores(Map.of("1", 0.9), Set.of())),
                Set.of()))
                .isFalse();
    }

    @Test
    void testHitWithNoIdIsKept() {
        assertThat(isCut(null, Set.of(knnName(VECTOR_FIELD)), Set.of(), Set.of()))
                .isFalse();
    }

    @Test
    void testScrollIsClearedWhenTheSearchIsStopped() throws IOException {
        final ElasticsearchClient elasticClient = mock(ElasticsearchClient.class);
        final AtomicBoolean interruptedDuringClear = new AtomicBoolean(true);
        when(elasticClient.clearScroll(any(Function.class))).thenAnswer(invocation -> {
            interruptedDuringClear.set(Thread.currentThread().isInterrupted());
            return null;
        });

        Thread.currentThread().interrupt();
        try {
            ElasticSearchTaskHandler.clearScrollQuietly(elasticClient, "scroll-1");

            // The stop is still seen by the code after the clear.
            assertThat(Thread.currentThread().isInterrupted())
                    .isTrue();
        } finally {
            // Clear the flag so it does not leak into other tests.
            Thread.interrupted();
        }
        verify(elasticClient).clearScroll(any(Function.class));
        // The request is sent without the interrupt, which would make the client give up at once.
        assertThat(interruptedDuringClear.get())
                .isFalse();
    }

    @Test
    void testFailedScrollClearIsNotPassedOn() throws IOException {
        final ElasticsearchClient elasticClient = mock(ElasticsearchClient.class);
        when(elasticClient.clearScroll(any(Function.class))).thenThrow(new IOException("cluster gone"));

        ElasticSearchTaskHandler.clearScrollQuietly(elasticClient, "scroll-1");

        verify(elasticClient).clearScroll(any(Function.class));
        assertThat(Thread.currentThread().isInterrupted())
                .isFalse();
    }

    @Test
    void testNoScrollIsNotCleared() {
        final ElasticsearchClient elasticClient = mock(ElasticsearchClient.class);

        ElasticSearchTaskHandler.clearScrollQuietly(elasticClient, null);

        verifyNoInteractions(elasticClient);
    }

    private static boolean isCut(final String docId,
                                 final Set<String> matchedQueryNames,
                                 final Set<String> leftOutVectorFields,
                                 final Set<String> notScoredDocIds) {
        return isCut(docId, matchedQueryNames, leftOutVectorFields, Map.of(), notScoredDocIds);
    }

    private static boolean isCut(final String docId,
                                 final Set<String> matchedQueryNames,
                                 final Set<String> leftOutVectorFields,
                                 final Map<String, Double> scores,
                                 final Set<String> notScoredDocIds) {
        return ElasticSearchTaskHandler.isCutByScoreMinimum(docId,
                matchedQueryNames,
                Map.of(VECTOR_FIELD, new FieldScores(scores, notScoredDocIds)),
                leftOutVectorFields);
    }

    private static String knnName(final String vectorField) {
        return SearchExpressionQueryBuilder.getKnnQueryName(vectorField);
    }

    /// @return The text of a hit, with its document id in the `id` metadata, as sent to the rerank model.
    private static Content content(final String id, final String text) {
        return Content.from(TextSegment.from(text, Metadata.from("id", id)));
    }

    private static Hit<ObjectNode> hit(final String id, final String fieldsJson) {
        return Hit.of(h -> h
                .index("test-index")
                .id(id)
                .fields(fields(fieldsJson)));
    }

    /// Parses a JSON object into a hit `fields` map, as returned by Elasticsearch.
    private static Map<String, JsonData> fields(final String json) {
        final Map<String, JsonData> fields = new HashMap<>();
        jsonFields(json).forEach((key, value) -> fields.put(key, JsonData.of(value)));
        return fields;
    }

    private static Map<String, JsonValue> jsonFields(final String json) {
        try (final JsonReader reader = Json.createReader(new StringReader(json))) {
            return new HashMap<>(reader.readObject());
        }
    }
}
