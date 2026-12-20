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

package stroom.mcp.impl.tools;

import stroom.ai.impl.tools.documents.DocumentAccess;
import stroom.ai.impl.tools.documents.KeptMapping;
import stroom.ai.impl.tools.processing.MergedPipeline;
import stroom.ai.impl.tools.processing.MergedPipeline.ElementProperty;
import stroom.ai.impl.tools.processing.XsltStages;
import stroom.ai.impl.tools.query.IndexSearches;
import stroom.ai.impl.tools.query.IndexSearches.Found;
import stroom.ai.impl.tools.query.IndexSearches.Probe;
import stroom.ai.impl.tools.streams.SteppingWalks;
import stroom.ai.impl.tools.streams.StreamReader;
import stroom.ai.impl.tools.validation.HeldSchemas;
import stroom.docref.DocRef;
import stroom.index.shared.LuceneIndexDoc;
import stroom.pipeline.shared.PipelineDoc;
import stroom.pipeline.shared.XsltDoc;
import stroom.pipeline.shared.data.PipelineDataBuilder;
import stroom.pipeline.shared.data.PipelineElement;
import stroom.pipeline.shared.data.PipelineLayer;
import stroom.pipeline.shared.data.PipelineLink;
import stroom.pipeline.shared.data.PipelineProperty;
import stroom.pipeline.shared.data.PipelinePropertyValue;
import stroom.query.api.Column;
import stroom.query.api.ExpressionItem;
import stroom.query.api.ExpressionOperator;
import stroom.query.api.ExpressionTerm;
import stroom.search.elastic.shared.ElasticClusterDoc;
import stroom.search.elastic.shared.ElasticIndexDoc;

import org.junit.jupiter.api.Test;
import org.mockito.Mockito;

import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.function.Function;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;

/// What an existing index holds, surveyed through Stroom, and which pipelines write to it.
class TestIndexSurveys {

    private static final DocRef WIDE = new DocRef(ElasticIndexDoc.TYPE, "i", "wide");

    private final IndexSearches indexSearches = Mockito.mock(IndexSearches.class);
    private final IndexFields indexFields = Mockito.mock(IndexFields.class);
    private final DocumentAccess documentAccess = Mockito.mock(DocumentAccess.class);
    private final PipelineIndex pipelineIndex = Mockito.mock(PipelineIndex.class);
    private final PipelineShapes pipelineShapes = Mockito.mock(PipelineShapes.class);
    private final IndexSurveys surveys = new IndexSurveys(indexSearches, indexFields, documentAccess,
            Mockito.mock(StreamReader.class), pipelineIndex, pipelineShapes,
            Mockito.mock(KeptMappings.class), Mockito.mock(FeedNames.class), new XsltStages(documentAccess,
            Mockito.mock(HeldSchemas.class), Mockito.mock(SteppingWalks.class)));
    private final List<Probe> searched = new ArrayList<>();
    private final List<Duration> waits = new ArrayList<>();

    @Test
    void anIndexPlanKeptWithAnIndexingXsltInheritedFromTheTemplateIsRead() {
        final DocRef template = new DocRef(PipelineDoc.TYPE, "t", "Indexing template");
        final DocRef child = new DocRef(PipelineDoc.TYPE, "c", "Acme indexing");
        final DocRef xslt = new DocRef(XsltDoc.TYPE, "x", "Acme indexing XSLT");
        final Map<String, Object> plan = Map.of("backend", "elasticsearch", "index_name", "acme",
                "time_field", "@timestamp", "fields", List.of(Map.of("name", "user.name", "type", "keyword",
                        "source", "EventSource/User/Id")));
        Mockito.when(documentAccess.read(xslt, XsltDoc.class)).thenReturn(Optional.of(XsltDoc.builder()
                .uuid("x").name(xslt.getName())
                .data("<xsl:stylesheet xmlns:xsl=\"http://www.w3.org/1999/XSL/Transform\" version=\"3.0\" "
                      + "xpath-default-namespace=\"event-logging:3\"><xsl:template match=\"/Events\">"
                      + "<records xmlns=\"records:2\"/></xsl:template></xsl:stylesheet>")
                .description(KeptMapping.withMapping("", "index", plan))
                .build()));
        final MergedPipeline merged = MergedPipeline.of(List.of(
                new PipelineLayer(template, new PipelineDataBuilder()
                        .addElement(new PipelineElement("indexingFilter", "XSLTFilter"))
                        .addElement(new PipelineElement("elasticIndexingFilter", "ElasticIndexingFilter"))
                        .addLink(new PipelineLink("indexingFilter", "elasticIndexingFilter"))
                        .addProperty(new PipelineProperty("indexingFilter", "xslt", new PipelinePropertyValue(xslt)))
                        .build()),
                new PipelineLayer(child, new PipelineDataBuilder().build())));

        // The child sets nothing itself: the plan is its template's indexing XSLT's.
        assertThat(surveys.indexPlan(merged, "c")).hasValueSatisfying(found ->
                assertThat(found).containsEntry("index_name", "acme"));
    }

    @Test
    void aWideIndexIsSurveyedInGroupsOfColumnsJoinedOnTheIds() {
        final List<String> names = new ArrayList<>(List.of("StreamId", "EventId", "@timestamp"));
        for (int n = 0; n < 250; n++) {
            names.add(String.format("f%03d", n));
        }
        final List<Map<String, String>> docs = new ArrayList<>();
        for (final int e : List.of(1, 2)) {
            final Map<String, String> doc = new LinkedHashMap<>();
            doc.put("StreamId", "7");
            doc.put("EventId", String.valueOf(e));
            doc.put("@timestamp", "2026-10-0" + e + "T00:00:00.000Z");
            for (int n = 0; n < 250; n++) {
                doc.put(String.format("f%03d", n), "v" + n + "-" + e);
            }
            docs.add(doc);
        }
        elastic("wide", "wide", "@timestamp");
        fields(names);
        answer(probe -> {
            List<Map<String, String>> held = docs;
            if (probe.expression().toString().contains("day()-30d")) {
                // The recent window: one document, too few to fill the sample.
                held = docs.subList(1, 2);
            } else if (probe.expression().getOp() == ExpressionOperator.Op.OR) {
                final List<Map<String, String>> wanted = new ArrayList<>();
                for (final ExpressionItem pair : probe.expression().getChildren()) {
                    final Map<String, String> ids = new LinkedHashMap<>();
                    ((ExpressionOperator) pair).getChildren().forEach(term -> ids.put(
                            ((ExpressionTerm) term).getField(), ((ExpressionTerm) term).getValue()));
                    wanted.add(ids);
                }
                held = docs.stream().filter(doc -> wanted.contains(Map.of("StreamId", doc.get("StreamId"),
                        "EventId", doc.get("EventId")))).toList();
            }
            final List<String> columns = probe.columns().stream().map(Column::getName).toList();
            final List<Map<String, String>> rows = new ArrayList<>();
            for (final Map<String, String> doc : held.reversed()) {
                final Map<String, String> row = new LinkedHashMap<>();
                columns.forEach(column -> row.put(column, doc.get(column)));
                rows.add(row);
            }
            return new Found(rows, List.of(), true);
        });

        final Map<String, Object> survey = surveys.surveyIndex(BuildToolCalls.context(), WIDE, 100, false);

        assertThat(searched).allSatisfy(probe -> {
            assertThat(probe.columns()).hasSizeLessThanOrEqualTo(100);
            assertThat(probe.columns().subList(0, 3).stream().map(Column::getName))
                    .containsExactly("StreamId", "EventId", "@timestamp");
            // Never sorted: Stroom sorts a table itself, reading every document in the index to do it.
            assertThat(probe.columns()).allSatisfy(column -> assertThat(column.getSort()).isNull());
        });
        // The recent window first; with too few there, any documents; then the other groups, by the first's ids.
        assertThat(searched.subList(0, 2).stream().map(probe -> probe.expression().toString().contains("day()-30d")))
                .containsExactly(true, false);
        assertThat(survey.get("sampled_from")).isEqualTo("any time");
        assertThat(searched).hasSize(4);
        assertThat(searched.subList(2, 4)).allSatisfy(probe -> {
            assertThat(probe.expression().getOp()).isEqualTo(ExpressionOperator.Op.OR);
            assertThat(probe.expression().getChildren()).hasSize(2);
        });
        assertThat((List<?>) survey.get("surveyed_fields")).hasSize(253);
        assertThat(((Map<?, ?>) survey.get("populated")).get("f249")).isEqualTo(100.0);
        assertThat(((Map<?, ?>) survey.get("values")).get("f249")).isEqualTo(List.of("v249-2", "v249-1"));
        assertThat(survey.get("documents_sampled")).isEqualTo(2);

        // A recent window that fills the sample is the sample, and the survey asks for no more.
        searched.clear();
        final Map<String, Object> recent = surveys.surveyIndex(BuildToolCalls.context(), WIDE, 1, false);
        assertThat(recent.get("sampled_from")).isEqualTo("the last 30 days");
        assertThat(recent).doesNotContainKey("profile");
        // The first group, then two by id.
        assertThat(searched.stream().map(probe -> probe.expression().toString().contains("day()-30d")))
                .containsExactly(true, false, false);
    }

    @Test
    void anIndexsDenseVectorFieldIsNeitherSampledNorProfiled() {
        // A site's vector field holds embeddings (numbers) its own XSLT writes: no values to sample or profile.
        elastic("web", "web", "@timestamp");
        Mockito.when(indexFields.indexFields(any())).thenReturn(List.of(
                new LinkedHashMap<>(Map.of("name", "StreamId", "type", "id")),
                new LinkedHashMap<>(Map.of("name", "EventId", "type", "id")),
                new LinkedHashMap<>(Map.of("name", "@timestamp", "type", "date")),
                new LinkedHashMap<>(Map.of("name", "user", "type", "keyword")),
                new LinkedHashMap<>(Map.of("name", "message", "type", "dense_vector"))));
        answer(probe -> new Found(List.of(), List.of(), true));

        final Map<String, Object> survey = surveys.surveyIndex(BuildToolCalls.context(), WIDE, 10, true);

        assertThat(searched).isNotEmpty().allSatisfy(probe -> assertThat(probe.columns()).extracting(Column::getName)
                .doesNotContain("message"));
        assertThat(survey.get("surveyed_fields")).asString().doesNotContain("message").contains("user");
        assertThat(survey.get("vector_fields")).asString().startsWith("not sampled (embeddings").endsWith(": message");
    }

    @Test
    void aCountCutShortSaysSo() {
        answer(probe -> new Found(List.of(Map.of("documents", "1200")), List.of(), false));

        final Map<String, Object> profile = surveys.indexProfile(BuildToolCalls.context(), new DocRef(
                ElasticIndexDoc.TYPE, "i", "x"), null, List.of("f"), 20, null);

        assertThat(profile.get("documents")).isEqualTo(1200L);
        assertThat((String) profile.get("partial")).contains("not the whole index");
    }

    @Test
    void aSampleStroomIsStillLookingForIsCutShortAndSaysSo() {
        // e.g. 38 s for any 100 documents of an index written mostly from outside Stroom, whose hits Stroom drops.
        elastic("debug", "debug*", "@timestamp");
        fields(List.of("StreamId", "EventId", "@timestamp"));
        answer(probe -> new Found(List.of(Map.of("StreamId", "7", "EventId", "1", "@timestamp",
                "2026-10-01T00:00:00.000Z")), List.of(), false));

        final Map<String, Object> survey = surveys.surveyIndex(BuildToolCalls.context(), WIDE, 100, false);

        assertThat(waits).hasSize(2).allSatisfy(wait -> assertThat(wait).isLessThanOrEqualTo(
                IndexSurveys.SAMPLE_WAIT));
        assertThat(survey.get("documents_sampled")).isEqualTo(1);
        assertThat((String) survey.get("note")).contains("what Stroom had found after 10 s");

        // None it can show: the streams were deleted, the index kept. No last try with a term once Stroom was cut
        // short.
        waits.clear();
        answer(probe -> new Found(List.of(), List.of(), probe.expression().toString().contains("day()-30d")));
        final Map<String, Object> none = surveys.surveyIndex(BuildToolCalls.context(), WIDE, 100, false);
        assertThat(waits).hasSize(2);
        assertThat(none.get("documents_sampled")).isEqualTo(0);
        assertThat((String) none.get("note")).startsWith("Stroom found no document it could show within 10 s");
    }

    @Test
    void aLuceneIndexWithNothingToShowSaysItsStreamsMayBeGone() {
        // Stroom checks every hit's stream for Lucene as for Elasticsearch: a dev Stroom's streams were deleted in a
        // migration, its indices kept.
        final DocRef lucene = new DocRef(LuceneIndexDoc.TYPE, "i", "LUCENE-IDX");
        Mockito.when(documentAccess.read(any(DocRef.class), Mockito.eq(LuceneIndexDoc.class))).thenReturn(
                Optional.of(LuceneIndexDoc.builder().uuid("i").name("LUCENE-IDX").build()));
        fields(List.of("StreamId", "EventId"));
        answer(probe -> new Found(List.of(), List.of(), true));

        final Map<String, Object> survey = surveys.surveyIndex(BuildToolCalls.context(), lucene, 100, false);

        assertThat(survey.get("documents_sampled")).isEqualTo(0);
        assertThat((String) survey.get("note")).contains("or that have been deleted");
    }

    @Test
    void aPipelineWritesToAnIndexByItsEffectivePropertiesNotAMention() {
        final Map<ElementProperty, Object> lucene = Map.of(new ElementProperty("indexingFilter", "index"),
                Map.of("type", "Index", "uuid", "u1"));
        assertThat(IndexDocs.writesTo(lucene, "Index", "u1", null)).isTrue();
        assertThat(IndexDocs.writesTo(lucene, "Index", "u2", null)).isFalse();
        final Function<String, Map<ElementProperty, Object>> named = value -> Map.of(
                new ElementProperty("elasticIndexingFilter", "indexName"), value);
        assertThat(IndexDocs.writesTo(named.apply("foo-v1"), "ElasticIndex", "x", "foo-v1")).isTrue();
        assertThat(IndexDocs.writesTo(named.apply("foo-v10"), "ElasticIndex", "x", "foo-v1")).isFalse();
        // Built from values, and a pattern or alias.
        assertThat(IndexDocs.writesTo(named.apply("ecs-windows{_suffix}v1"), "ElasticIndex", "x",
                "ecs-windows-dc-v1")).isTrue();
        assertThat(IndexDocs.writesTo(named.apply("ecs-windows-v1"), "ElasticIndex", "x", "ecs-windows*")).isTrue();
        assertThat(IndexDocs.writesTo(Map.of(new ElementProperty("xsltFilter", "xslt"), "foo-v1"), "ElasticIndex",
                "x", "foo-v1")).isFalse();
    }

    @Test
    void aPipelineSavedJustBeforeIsFoundFeedingALuceneIndexThoughTheContentIndexHasNotTakenItIn() {
        final DocRef index = new DocRef(LuceneIndexDoc.TYPE, "u1", "TWOPLANS-INDEX");
        final DocRef first = new DocRef(PipelineDoc.TYPE, "pa", "TWOPLANS-A - Indexing");
        final DocRef second = new DocRef(PipelineDoc.TYPE, "pb", "TWOPLANS-B - Indexing");
        final DocRef other = new DocRef(PipelineDoc.TYPE, "po", "OTHER - Indexing");
        // The content index has only the first so far (e.g. one saved two seconds before can be missing).
        Mockito.when(pipelineIndex.containing(PipelineDoc.TYPE, "u1")).thenReturn(List.of(first));
        Mockito.when(pipelineIndex.dependants(PipelineDoc.TYPE, index)).thenReturn(List.of(first, second, other));
        writing(first, luceneLayer(first, "u1"));
        writing(second, luceneLayer(second, "u1"));
        // Named by a dependency (e.g. its template's), but its effective properties write elsewhere.
        writing(other, luceneLayer(other, "u2"));

        final List<Map<String, Object>> fed = surveys.feedingPipelines(index, null);

        assertThat(fed).extracting(entry -> entry.get("name"))
                .containsExactly("TWOPLANS-A - Indexing", "TWOPLANS-B - Indexing");
    }

    @Test
    void aPipelineSavedJustBeforeIsFoundFeedingAnElasticsearchIndexByItsCluster() {
        final DocRef cluster = new DocRef(ElasticClusterDoc.TYPE, "c1", "Cluster");
        final DocRef older = new DocRef(PipelineDoc.TYPE, "pa", "ACME-A - Indexing");
        final DocRef newer = new DocRef(PipelineDoc.TYPE, "pb", "ACME-B - Indexing");
        final DocRef elsewhere = new DocRef(PipelineDoc.TYPE, "pc", "OTHER - Indexing");
        Mockito.when(pipelineIndex.containing(PipelineDoc.TYPE, "acme-v1")).thenReturn(List.of(older));
        Mockito.when(pipelineIndex.list(ElasticClusterDoc.TYPE)).thenReturn(List.of(cluster));
        Mockito.when(pipelineIndex.dependants(PipelineDoc.TYPE, cluster)).thenReturn(List.of(elsewhere, newer));
        writing(older, elasticLayer(older, "acme-v1"));
        writing(newer, elasticLayer(newer, "acme-v1"));
        writing(elsewhere, elasticLayer(elsewhere, "other-v1"));

        final List<Map<String, Object>> fed = surveys.feedingPipelines(new DocRef(ElasticIndexDoc.TYPE, "", "acme-v1"),
                "acme-v1");

        assertThat(fed).extracting(entry -> entry.get("uuid")).containsExactly("pa", "pb");
    }

    @Test
    void noPipelineFeedsAnIndexNothingNames() {
        final DocRef index = new DocRef(LuceneIndexDoc.TYPE, "u1", "EMPTY-INDEX");

        assertThat(surveys.feedingPipelines(index, null)).isEmpty();
        assertThat(surveys.feedingPipelines(new DocRef(LuceneIndexDoc.TYPE, "", "No UUID"), null)).isEmpty();
        Mockito.verify(pipelineShapes, Mockito.never()).merged(any());
    }

    private void writing(final DocRef pipeline, final PipelineLayer layer) {
        Mockito.when(pipelineShapes.merged(pipeline.getUuid())).thenReturn(MergedPipeline.of(List.of(layer)));
    }

    private static PipelineLayer luceneLayer(final DocRef pipeline, final String indexUuid) {
        return new PipelineLayer(pipeline, new PipelineDataBuilder()
                .addElement(new PipelineElement("indexingFilter", "IndexingFilter"))
                .addProperty(new PipelineProperty("indexingFilter", "index", new PipelinePropertyValue(
                        new DocRef(LuceneIndexDoc.TYPE, indexUuid, "An index"))))
                .build());
    }

    private static PipelineLayer elasticLayer(final DocRef pipeline, final String indexName) {
        return new PipelineLayer(pipeline, new PipelineDataBuilder()
                .addElement(new PipelineElement("elasticIndexingFilter", "ElasticIndexingFilter"))
                .addProperty(new PipelineProperty("elasticIndexingFilter", "indexName",
                        new PipelinePropertyValue(indexName)))
                .build());
    }

    private void elastic(final String name, final String indexName, final String timeField) {
        Mockito.when(documentAccess.read(any(DocRef.class), Mockito.eq(ElasticIndexDoc.class))).thenReturn(
                Optional.of(ElasticIndexDoc.builder().uuid("i").name(name).indexName(indexName).timeField(timeField)
                        .build()));
    }

    private void fields(final List<String> names) {
        Mockito.when(indexFields.indexFields(any())).thenReturn(names.stream()
                .map(name -> (Map<String, Object>) new LinkedHashMap<String, Object>(Map.of("name", name, "type",
                        "keyword")))
                .toList());
    }

    private void answer(final Function<Probe, Found> answer) {
        Mockito.doAnswer(inv -> {
            searched.add(inv.getArgument(1));
            return answer.apply(inv.getArgument(1));
        }).when(indexSearches).search(any(), any(), anyInt(), any());
        Mockito.doAnswer(inv -> {
            searched.add(inv.getArgument(1));
            waits.add(inv.getArgument(4));
            return answer.apply(inv.getArgument(1));
        }).when(indexSearches).search(any(), any(), anyInt(), any(), any());
    }
}
