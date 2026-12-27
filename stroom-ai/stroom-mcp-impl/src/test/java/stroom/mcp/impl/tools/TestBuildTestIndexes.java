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
import stroom.docref.DocRef;
import stroom.docstore.api.DocumentActionHandler;
import stroom.index.shared.LuceneIndexDoc;
import stroom.pipeline.shared.PipelineDoc;
import stroom.pipeline.shared.data.PipelineData;
import stroom.pipeline.shared.data.PipelineProperties;
import stroom.pipeline.shared.data.PipelineProperty;
import stroom.pipeline.shared.data.PipelinePropertyValue;
import stroom.search.elastic.shared.ElasticIndexDoc;

import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.mockito.Mockito;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;

/// A build's indexing pipeline never writes into a production index: a Lucene index doc outside the build is stood
/// in for by the build's test index (a production Elasticsearch index is refused by the processing tools, see
/// [TestProductionIndexes]); promotion points a promoted pipeline back at the production index.
class TestBuildTestIndexes {

    private static final String BUILD = "acme-v2";
    private static final String PRODUCTION = "prod-index";
    private static final String TEST = "test-index";
    private static final String NEW_VERSION = "new-version-index";

    private final PipelineShapes shapes = Mockito.mock(PipelineShapes.class);
    private final PipelineDocs pipelineDocs = Mockito.mock(PipelineDocs.class);
    private final WriteGuard guard = Mockito.mock(WriteGuard.class);
    private final BuildRecords records = Mockito.mock(BuildRecords.class);
    private final DocumentAccess documentAccess = Mockito.mock(DocumentAccess.class);
    private final MergedPipeline merged = Mockito.mock(MergedPipeline.class);
    private final Map<String, Object> state = new LinkedHashMap<>();
    private final IndexFields indexFields = Mockito.mock(IndexFields.class);
    private final KeptMappings keptMappings = Mockito.mock(KeptMappings.class);
    private final BuildTestIndexes testIndexes = new BuildTestIndexes(shapes, pipelineDocs, guard, records,
            documentAccess, indexFields, keptMappings);

    TestBuildTestIndexes() {
        Mockito.when(guard.buildOf(any())).thenReturn(Optional.empty());
        Mockito.when(records.load(BUILD)).thenReturn(state);
        Mockito.when(records.entry(any(), any())).thenReturn(new LinkedHashMap<>());
        Mockito.when(shapes.merged(any())).thenReturn(merged);
    }

    @Test
    void onlyAnIndexingFilterNamingAnIndexOutsideTheBuildIsAProductionIndex() {
        final Map<String, String> elements = new LinkedHashMap<>();
        elements.put("xsltFilter", "XSLTFilter");
        elements.put("indexingFilter", "IndexingFilter");
        elements.put("ownFilter", "IndexingFilter");
        Mockito.when(merged.elements()).thenReturn(elements);
        Mockito.when(merged.properties()).thenReturn(Map.of(
                new ElementProperty("indexingFilter", "index"), doc(PRODUCTION),
                new ElementProperty("ownFilter", "index"), doc("own-index"),
                new ElementProperty("xsltFilter", "xslt"), Map.of("type", "XSLT", "uuid", "x")));
        Mockito.when(guard.buildOf(new DocRef(LuceneIndexDoc.TYPE, "own-index"))).thenReturn(Optional.of(BUILD));

        assertThat(testIndexes.productionIndexes(BUILD, merged)).containsExactly(Map.entry("indexingFilter",
                PRODUCTION));
    }

    @Test
    void aPipelineOutsideAnyBuildIsLeftAsItIs() {
        assertThat(testIndexes.redirect(new DocRef(PipelineDoc.TYPE, "p", "P"))).isEmpty();
        Mockito.verifyNoInteractions(pipelineDocs);
    }

    @Test
    void anElasticsearchPipelineTheBuildMadeForItsOwnIndexProcesses() {
        final DocRef pipeline = new DocRef(PipelineDoc.TYPE, "p", "ACME - Indexing");
        Mockito.when(guard.buildOf(new DocRef(PipelineDoc.TYPE, "p"))).thenReturn(Optional.of(BUILD));
        Mockito.when(merged.elements()).thenReturn(Map.of("elasticIndexingFilter", "ElasticIndexingFilter"));
        Mockito.when(merged.properties()).thenReturn(Map.of(new ElementProperty("elasticIndexingFilter",
                "indexName"), "acme-events"));

        assertThat(testIndexes.redirect(pipeline)).isEmpty();
        // A copy writing to an index of the build's own Elastic Index doc is left as it is too.
        Mockito.when(records.entry(BUILD, "p")).thenReturn(new LinkedHashMap<>(Map.of("copy_of", "original")));
        final DocRef own = new DocRef(ElasticIndexDoc.TYPE, "e", "ACME index");
        Mockito.when(guard.folderContents(BUILD)).thenReturn(List.of(new WriteGuard.BuildDoc(ElasticIndexDoc.TYPE,
                "e", "ACME index", List.of(), null, null)));
        Mockito.when(documentAccess.read(own, ElasticIndexDoc.class)).thenReturn(Optional.of(ElasticIndexDoc.builder()
                .uuid("e").name("ACME index").indexName("acme-events").build()));
        assertThat(testIndexes.redirect(pipeline)).isEmpty();
    }

    @Test
    void theBuildsTestIndexesAreTheRecordedOnesAndSearchedForTheirProductionIndex() {
        state.put(BuildRecords.DOCS, Map.of(TEST, Map.of(BuildTestIndexes.TEST_INDEX_FOR, PRODUCTION),
                "other", Map.of("copy_of", "x")));
        Mockito.when(guard.folderContents(BUILD)).thenReturn(List.of(new WriteGuard.BuildDoc(LuceneIndexDoc.TYPE,
                TEST, "ACME-MCP-TEST", List.of(), null, null)));

        assertThat(testIndexes.testIndexes(BUILD)).containsExactly(Map.entry(TEST, PRODUCTION));
        assertThat(testIndexes.testIndexOf(BUILD, PRODUCTION)).map(DocRef::getUuid).contains(TEST);
        assertThat(testIndexes.searchedFor(BUILD, PRODUCTION)).map(DocRef::getUuid).contains(TEST);
        assertThat(testIndexes.searchedFor(BUILD, TEST)).map(DocRef::getUuid).contains(TEST);
        assertThat(testIndexes.searchedFor(BUILD, "another")).isEmpty();
        assertThat(testIndexes.testIndexOf(null, PRODUCTION)).isEmpty();
    }

    @Test
    void promotionPointsAPromotedPipelineBackAtTheProductionIndex() {
        final List<PipelineProperty> added = new ArrayList<>(List.of(
                new PipelineProperty("indexingFilter", "index", new PipelinePropertyValue(
                        new DocRef(LuceneIndexDoc.TYPE, TEST, "ACME-MCP-TEST"))),
                new PipelineProperty("xsltFilter", "xslt", new PipelinePropertyValue(new DocRef("XSLT", "x")))));
        final PipelineDoc doc = PipelineDoc.builder().uuid("p").name("P").pipelineData(new PipelineData(null,
                new PipelineProperties(added, List.of()), null, null)).build();
        Mockito.when(pipelineDocs.read("p")).thenReturn(doc);
        Mockito.when(documentAccess.read(new DocRef(LuceneIndexDoc.TYPE, PRODUCTION), LuceneIndexDoc.class))
                .thenReturn(Optional.of(LuceneIndexDoc.builder().uuid(PRODUCTION).name("ACME").build()));

        assertThat(testIndexes.restoreIndex("p", Map.of(TEST, PRODUCTION))).isTrue();

        final ArgumentCaptor<PipelineDoc> written = ArgumentCaptor.forClass(PipelineDoc.class);
        Mockito.verify(pipelineDocs).write(written.capture());
        final List<PipelineProperty> now = PipelineDocs.addedProperties(written.getValue());
        assertThat(now).hasSize(2);
        assertThat(now.getFirst().getValue().getEntity()).isEqualTo(new DocRef(LuceneIndexDoc.TYPE, PRODUCTION,
                "ACME"));
        assertThat(now.getLast().getValue().getEntity().getUuid()).isEqualTo("x");
        // Nothing of the build's: unchanged.
        assertThat(testIndexes.restoreIndex("p", Map.of())).isFalse();
        assertThat(testIndexes.restoreIndex("p", Map.of("another", PRODUCTION))).isFalse();
    }

    @Test
    void promotionGivesAProductionIndexThePlansFieldsItLacksWhereTheBuildsPipelineIsNoNewVersion() {
        // A pipeline of the build (a group joining another group's index, say), its plan adding a field, must not be
        // promoted with the production index lacking it, or production indexing drops the field's values.
        productionPlanAddingAField();
        final List<Map<String, Object>> docs = List.of(Map.of("type", PipelineDoc.TYPE, "uuid", "p"),
                Map.of("type", "XSLT", "uuid", "x"));
        Mockito.when(indexFields.addPromotedLuceneFields(any(), any())).thenReturn(Map.of("added",
                List.of("NewField")));

        final List<BuildTestIndexes.FieldAddition> additions = testIndexes.promotionAdditions(BUILD, docs,
                Set.of());

        assertThat(additions).singleElement().satisfies(addition -> {
            assertThat(addition.indexUuid()).isEqualTo(PRODUCTION);
            assertThat(addition.fields()).containsExactly("NewField");
            assertThat(addition.target()).isEqualTo(BuildTestIndexes.Target.PRODUCTION);
            assertThat(addition.given()).isTrue();
            assertThat(addition.said()).isEqualTo("index ACME: adds NewField (forward only: documents indexed "
                                                  + "before don't have them)");
        });
        assertThat(testIndexes.apply(additions)).containsExactly("index doc ACME gained fields NewField");
        final ArgumentCaptor<DocRef> given = ArgumentCaptor.forClass(DocRef.class);
        Mockito.verify(indexFields).addPromotedLuceneFields(given.capture(), any());
        assertThat(given.getValue().getUuid()).isEqualTo(PRODUCTION);
        // An aggregated feed's group index is given its fields otherwise.
        assertThat(testIndexes.promotionAdditions(BUILD, docs, Set.of(PRODUCTION))).isEmpty();
        // Every field there already: nothing.
        Mockito.when(indexFields.indexFields(any())).thenReturn(List.of(Map.of("name", "EventTime"),
                Map.of("name", "NewField")));
        assertThat(testIndexes.promotionAdditions(BUILD, docs, Set.of())).isEmpty();
    }

    @Test
    void promotionNeverGivesAProductionIndexTheFieldsOfANewVersionOfItsIndexingPipeline() {
        // A new version of the indexing pipeline writes to a new Index doc of its own: pointed back at the production
        // index, its plan's field the index lacks holds the promotion (said, never applied), even for a group's index
        // whose fields promotion adds otherwise.
        productionPlanAddingAField();
        state.put(BuildRecords.DOCS, Map.of(TEST, Map.of(BuildTestIndexes.TEST_INDEX_FOR, PRODUCTION),
                "p", Map.of(LuceneIndexVersions.VERSION_OF, "p-1.0")));
        final List<Map<String, Object>> docs = List.of(Map.of("type", PipelineDoc.TYPE, "uuid", "p"));

        final List<BuildTestIndexes.FieldAddition> additions = testIndexes.promotionAdditions(BUILD, docs,
                Set.of(PRODUCTION));

        assertThat(additions).singleElement().satisfies(addition -> {
            assertThat(addition.target()).isEqualTo(BuildTestIndexes.Target.PRODUCTION_FROM_NEW_VERSION);
            assertThat(addition.given()).isFalse();
            assertThat(addition.said()).isEqualTo("production index ACME lacks NewField, which the index plan of a "
                                                  + "new version of its indexing pipeline writes");
        });
        assertThat(testIndexes.apply(additions)).isEmpty();
        Mockito.verify(indexFields, Mockito.never()).addPromotedLuceneFields(any(), any());
    }

    @Test
    void promotionGivesANewVersionsIndexDocThePlansFieldsItLacks() {
        // The test index stands in for the build's new version of the production Index doc: that doc, not the
        // production one, is given the plan's fields.
        Mockito.when(merged.elements()).thenReturn(Map.of("indexingFilter", "IndexingFilter"));
        Mockito.when(merged.properties()).thenReturn(Map.of(new ElementProperty("indexingFilter", "index"),
                doc(TEST)));
        state.put(BuildRecords.DOCS, Map.of(TEST, Map.of(BuildTestIndexes.TEST_INDEX_FOR, NEW_VERSION),
                NEW_VERSION, Map.of(LuceneIndexVersions.VERSION_OF, PRODUCTION)));
        Mockito.when(guard.buildOf(new DocRef(LuceneIndexDoc.TYPE, TEST))).thenReturn(Optional.of(BUILD));
        Mockito.when(guard.buildOf(new DocRef(LuceneIndexDoc.TYPE, NEW_VERSION))).thenReturn(Optional.of(BUILD));
        Mockito.when(keptMappings.keptMapping("p")).thenReturn(Optional.of(new KeptMapping.Kept("index", Map.of(
                "backend", "lucene", "index_name", "ACME V1.1", "time_field", "EventTime", "fields", List.of(
                        Map.of("name", "EventTime", "type", "date", "source", "EventTime/TimeCreated"),
                        Map.of("name", "NewField", "type", "keyword", "source", "EventSource/Generator"))))));
        Mockito.when(documentAccess.read(new DocRef(LuceneIndexDoc.TYPE, NEW_VERSION), LuceneIndexDoc.class))
                .thenReturn(Optional.of(LuceneIndexDoc.builder().uuid(NEW_VERSION).name("ACME V1.1").build()));
        Mockito.when(indexFields.indexFields(any())).thenReturn(List.of(Map.of("name", "EventTime")));
        Mockito.when(indexFields.addPromotedLuceneFields(any(), any())).thenReturn(Map.of("added",
                List.of("NewField")));

        final List<BuildTestIndexes.FieldAddition> additions = testIndexes.promotionAdditions(BUILD,
                List.of(Map.of("type", PipelineDoc.TYPE, "uuid", "p")), Set.of());

        assertThat(additions).singleElement().satisfies(addition -> {
            assertThat(addition.indexUuid()).isEqualTo(NEW_VERSION);
            assertThat(addition.target()).isEqualTo(BuildTestIndexes.Target.NEW_INDEX_DOC);
            assertThat(addition.said()).isEqualTo("index ACME V1.1 (the new version's own Index doc): adds "
                                                  + "NewField");
        });
        assertThat(testIndexes.apply(additions)).containsExactly("index doc ACME V1.1 gained fields NewField");
        final ArgumentCaptor<DocRef> given = ArgumentCaptor.forClass(DocRef.class);
        Mockito.verify(indexFields).addPromotedLuceneFields(given.capture(), any());
        assertThat(given.getAllValues()).extracting(DocRef::getUuid).containsExactly(NEW_VERSION);
        // The double-indexing check takes both the test index and the new doc as the production index.
        Mockito.when(guard.folderContents(BUILD)).thenReturn(List.of(
                new WriteGuard.BuildDoc(LuceneIndexDoc.TYPE, TEST, "ACME V1.1-MCP-TEST", List.of(), null, null),
                new WriteGuard.BuildDoc(LuceneIndexDoc.TYPE, NEW_VERSION, "ACME V1.1", List.of(), null, null)));
        assertThat(testIndexes.sameIndexes(BUILD)).containsExactlyInAnyOrderEntriesOf(Map.of(TEST, PRODUCTION,
                NEW_VERSION, PRODUCTION));
    }

    @Test
    void aPipelineWritingToTheBuildsNewVersionOfAnIndexDocWritesToATestIndexStandingInForIt() {
        // copy_pipeline points the new version at its own new Index doc: the build indexes its sample into a test
        // index standing in for it, so the doc promoted is empty, and the doc is given the plan's fields too.
        Mockito.when(guard.buildOf(new DocRef(PipelineDoc.TYPE, "p"))).thenReturn(Optional.of(BUILD));
        Mockito.when(guard.buildOf(new DocRef(LuceneIndexDoc.TYPE, NEW_VERSION))).thenReturn(Optional.of(BUILD));
        Mockito.when(merged.elements()).thenReturn(Map.of("indexingFilter", "IndexingFilter"));
        Mockito.when(merged.properties()).thenReturn(Map.of(new ElementProperty("indexingFilter", "index"),
                doc(NEW_VERSION)));
        state.put(BuildRecords.DOCS, new LinkedHashMap<>(Map.of(NEW_VERSION, Map.of(LuceneIndexVersions.VERSION_OF,
                PRODUCTION))));
        Mockito.when(guard.folderContents(BUILD)).thenReturn(List.of(new WriteGuard.BuildDoc(LuceneIndexDoc.TYPE,
                NEW_VERSION, "ACME V1.1", List.of(), null, null)));
        Mockito.when(documentAccess.read(new DocRef(LuceneIndexDoc.TYPE, NEW_VERSION), LuceneIndexDoc.class))
                .thenReturn(Optional.of(LuceneIndexDoc.builder().uuid(NEW_VERSION).name("ACME V1.1").build()));
        final DocRef made = new DocRef(LuceneIndexDoc.TYPE, TEST, "ACME V1.1-MCP-TEST");
        Mockito.when(guard.create(any(), any(), any(), any(), Mockito.anyBoolean(), any())).thenReturn(made);
        Mockito.when(documentAccess.read(made, LuceneIndexDoc.class)).thenReturn(Optional.of(LuceneIndexDoc.builder()
                .uuid(TEST).name("ACME V1.1-MCP-TEST").build()));
        Mockito.when(documentAccess.handler(LuceneIndexDoc.TYPE)).thenReturn(Optional.of(Mockito.mock(
                DocumentActionHandler.class)));
        Mockito.when(keptMappings.keptMapping("p")).thenReturn(Optional.of(new KeptMapping.Kept("index", Map.of(
                "backend", "lucene", "index_name", "ACME V1.1", "time_field", "EventTime", "fields", List.of(
                        Map.of("name", "NewField", "type", "keyword", "source", "EventSource/Generator"))))));
        Mockito.when(indexFields.addPromotedLuceneFields(any(), any())).thenReturn(Map.of("added",
                List.of("NewField")));
        Mockito.when(pipelineDocs.read("p")).thenReturn(PipelineDoc.builder().uuid("p").name("P").build());

        final List<BuildTestIndexes.TestIndex> tests = testIndexes.redirect(new DocRef(PipelineDoc.TYPE, "p",
                "ACME - Indexing V1.1"));

        assertThat(tests).singleElement().satisfies(test -> {
            assertThat(test.name()).isEqualTo("ACME V1.1-MCP-TEST");
            assertThat(test.made()).isTrue();
            assertThat(test.productionUuid()).isEqualTo(NEW_VERSION);
            assertThat(test.newVersion()).isTrue();
            assertThat(test.said()).contains("a mirror of ACME V1.1, the new version's own Index doc, which stays "
                                             + "empty until promoted", "Promotion moves ACME V1.1 to production "
                                                                       + "beside the old Index doc")
                    .doesNotContain("adds the new fields");
        });
        Mockito.verify(pipelineDocs).write(any());
        final ArgumentCaptor<DocRef> given = ArgumentCaptor.forClass(DocRef.class);
        Mockito.verify(indexFields, Mockito.times(2)).addPromotedLuceneFields(given.capture(), any());
        assertThat(given.getAllValues()).extracting(DocRef::getUuid).containsExactly(TEST, NEW_VERSION);
    }

    @Test
    void aPipelineNamingItsTestIndexAlreadyGivesItThePlansNewFieldsBeforeProcessing() {
        // copy_pipeline points a copy at the build's test index at once (without it the agent makes test indexes of
        // its own); a field its plan gains later reaches the test index when it processes.
        Mockito.when(guard.buildOf(new DocRef(PipelineDoc.TYPE, "p"))).thenReturn(Optional.of(BUILD));
        Mockito.when(guard.buildOf(new DocRef(LuceneIndexDoc.TYPE, TEST))).thenReturn(Optional.of(BUILD));
        Mockito.when(merged.elements()).thenReturn(Map.of("indexingFilter", "IndexingFilter"));
        Mockito.when(merged.properties()).thenReturn(Map.of(new ElementProperty("indexingFilter", "index"),
                doc(TEST)));
        state.put(BuildRecords.DOCS, Map.of(TEST, Map.of(BuildTestIndexes.TEST_INDEX_FOR, PRODUCTION)));
        Mockito.when(guard.folderContents(BUILD)).thenReturn(List.of(new WriteGuard.BuildDoc(LuceneIndexDoc.TYPE,
                TEST, "ACME-MCP-TEST", List.of(), null, null)));
        Mockito.when(documentAccess.read(new DocRef(LuceneIndexDoc.TYPE, PRODUCTION), LuceneIndexDoc.class))
                .thenReturn(Optional.of(LuceneIndexDoc.builder().uuid(PRODUCTION).name("ACME").build()));
        Mockito.when(keptMappings.keptMapping("p")).thenReturn(Optional.of(new KeptMapping.Kept("index", Map.of(
                "backend", "lucene", "index_name", "ACME", "time_field", "EventTime", "fields", List.of(
                        Map.of("name", "NewField", "type", "keyword", "source", "EventSource/Generator"))))));
        Mockito.when(indexFields.addPromotedLuceneFields(any(), any())).thenReturn(Map.of("added",
                List.of("NewField")));

        final List<BuildTestIndexes.TestIndex> tests = testIndexes.redirect(new DocRef(PipelineDoc.TYPE, "p",
                "ACME - Indexing V1.1"));

        assertThat(tests).singleElement().satisfies(test -> {
            assertThat(test.uuid()).isEqualTo(TEST);
            assertThat(test.made()).isFalse();
            assertThat(test.productionUuid()).isEqualTo(PRODUCTION);
            assertThat(test.fieldsAdded()).containsExactly("NewField");
        });
        // The pipeline names it already: left as it is.
        Mockito.verify(pipelineDocs, Mockito.never()).write(any());
    }

    @Test
    void aPipelineWritingToTheBuildsOwnIndexAddsNothingAtPromotion() {
        Mockito.when(merged.elements()).thenReturn(Map.of("indexingFilter", "IndexingFilter"));
        Mockito.when(merged.properties()).thenReturn(Map.of(new ElementProperty("indexingFilter", "index"),
                doc("own-index")));
        Mockito.when(guard.buildOf(new DocRef(LuceneIndexDoc.TYPE, "own-index"))).thenReturn(Optional.of(BUILD));
        Mockito.when(keptMappings.keptMapping("p")).thenReturn(Optional.of(new KeptMapping.Kept("index", Map.of(
                "backend", "lucene", "index_name", "ACME", "time_field", "EventTime", "fields", List.of(
                        Map.of("name", "EventTime", "type", "date", "source", "EventTime/TimeCreated"))))));

        assertThat(testIndexes.promotionAdditions(BUILD, List.of(Map.of("type", PipelineDoc.TYPE, "uuid", "p")),
                Set.of())).isEmpty();
        Mockito.verifyNoInteractions(indexFields);
    }

    private static Map<String, Object> doc(final String uuid) {
        return Map.of("type", LuceneIndexDoc.TYPE, "uuid", uuid, "name", uuid);
    }

    // A build pipeline writing to its test index of the production index ACME, its kept plan adding NewField, which
    // ACME lacks.
    private void productionPlanAddingAField() {
        Mockito.when(merged.elements()).thenReturn(Map.of("indexingFilter", "IndexingFilter"));
        Mockito.when(merged.properties()).thenReturn(Map.of(new ElementProperty("indexingFilter", "index"),
                doc(TEST)));
        state.put(BuildRecords.DOCS, Map.of(TEST, Map.of(BuildTestIndexes.TEST_INDEX_FOR, PRODUCTION)));
        Mockito.when(guard.buildOf(new DocRef(LuceneIndexDoc.TYPE, TEST))).thenReturn(Optional.of(BUILD));
        Mockito.when(keptMappings.keptMapping("p")).thenReturn(Optional.of(new KeptMapping.Kept("index", Map.of(
                "backend", "lucene", "index_name", "ACME", "time_field", "EventTime", "fields", List.of(
                        Map.of("name", "EventTime", "type", "date", "source", "EventTime/TimeCreated"),
                        Map.of("name", "NewField", "type", "keyword", "source", "EventSource/Generator"))))));
        Mockito.when(documentAccess.read(new DocRef(LuceneIndexDoc.TYPE, PRODUCTION), LuceneIndexDoc.class))
                .thenReturn(Optional.of(LuceneIndexDoc.builder().uuid(PRODUCTION).name("ACME").build()));
        Mockito.when(indexFields.indexFields(any())).thenReturn(List.of(Map.of("name", "EventTime")));
    }

}
