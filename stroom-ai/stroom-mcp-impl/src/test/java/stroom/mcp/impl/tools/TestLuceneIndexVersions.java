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

import stroom.ai.impl.tools.StroomLinks;
import stroom.ai.impl.tools.documents.DocumentAccess;
import stroom.ai.impl.tools.indexing.FieldPlan;
import stroom.ai.impl.tools.processing.MergedPipeline;
import stroom.ai.impl.tools.processing.MergedPipeline.ElementProperty;
import stroom.dashboard.shared.DashboardDoc;
import stroom.docref.DocRef;
import stroom.docstore.api.DocumentActionHandler;
import stroom.docstore.shared.AbstractDoc;
import stroom.index.shared.LuceneIndexDoc;
import stroom.pipeline.shared.PipelineDoc;

import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.mockito.Mockito;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.function.Consumer;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.eq;

/// A new version of a Lucene indexing pipeline writes to a new Index doc of its own: proposed free, made with the old
/// doc's settings and fields and the plan's, and the cut-over to it said as the user's steps.
class TestLuceneIndexVersions {

    private static final String BUILD = "acme-v2";
    private static final DocRef OLD = new DocRef(LuceneIndexDoc.TYPE, "old-ix", "Azure Audit V1.0");
    private static final DocRef NEW = new DocRef(LuceneIndexDoc.TYPE, "new-ix", "Azure Audit V1.1");

    private final WriteGuard guard = Mockito.mock(WriteGuard.class);
    private final BuildRecords records = Mockito.mock(BuildRecords.class);
    private final DocumentAccess documentAccess = Mockito.mock(DocumentAccess.class);
    private final IndexFields indexFields = Mockito.mock(IndexFields.class);
    private final PipelineIndex pipelineIndex = Mockito.mock(PipelineIndex.class);
    private final LuceneIndexVersions versions = new LuceneIndexVersions(guard, records, documentAccess,
            indexFields, pipelineIndex);

    TestLuceneIndexVersions() {
        Mockito.when(guard.buildOf(any())).thenReturn(Optional.empty());
        Mockito.when(pipelineIndex.named(eq(LuceneIndexDoc.TYPE), any(), anyInt())).thenReturn(List.of());
    }

    @Test
    void onlyAnIndexingFilterNamingAnIndexDocOutsideAnyBuildIsAProductionIndex() {
        final MergedPipeline merged = Mockito.mock(MergedPipeline.class);
        final Map<String, String> elements = new LinkedHashMap<>();
        elements.put("xsltFilter", "XSLTFilter");
        elements.put("indexingFilter", "IndexingFilter");
        elements.put("ownFilter", "IndexingFilter");
        Mockito.when(merged.elements()).thenReturn(elements);
        Mockito.when(merged.properties()).thenReturn(Map.of(
                new ElementProperty("indexingFilter", "index"), Map.of("type", LuceneIndexDoc.TYPE, "uuid",
                        OLD.getUuid(), "name", OLD.getName()),
                new ElementProperty("ownFilter", "index"), Map.of("type", LuceneIndexDoc.TYPE, "uuid", "own"),
                new ElementProperty("xsltFilter", "xslt"), Map.of("type", "XSLT", "uuid", "x")));
        Mockito.when(guard.buildOf(new DocRef(LuceneIndexDoc.TYPE, "own"))).thenReturn(Optional.of(BUILD));

        assertThat(versions.productionIndexes(merged)).containsExactly(Map.entry("indexingFilter", OLD));
    }

    @Test
    void theNewDocsNameFollowsThePipelinesVersionAndIsFree() {
        assertThat(versions.proposed("Azure Audit V1.0", "V1.0", "V1.1", List.of())).isEqualTo("Azure Audit V1.1");
        // No version of its own: named as copied documents are.
        assertThat(versions.proposed("Azure Audit", "V1.0", "V1.1", List.of())).isEqualTo("Azure Audit-V1.1");
        // An Index doc has that name already (any case): the next version after it.
        Mockito.when(pipelineIndex.named(LuceneIndexDoc.TYPE, "Azure Audit V1.1", 20)).thenReturn(List.of(
                new DocRef(LuceneIndexDoc.TYPE, "x", "azure audit v1.1")));
        assertThat(versions.proposed("Azure Audit V1.0", "V1.0", "V1.1", List.of())).isEqualTo("Azure Audit V1.2");
        assertThat(versions.taken("Azure Audit V1.1")).map(DocRef::getUuid).contains("x");
        assertThat(versions.taken("Azure Audit V1.3")).isEmpty();
        assertThat(versions.taken(" ")).isEmpty();
    }

    @Test
    @SuppressWarnings("unchecked")
    void theNewDocHasTheOldDocsSettingsAndFieldsAndThePlansAndRecordsWhichItIsAVersionOf() {
        Mockito.when(documentAccess.read(OLD, LuceneIndexDoc.class)).thenReturn(Optional.of(LuceneIndexDoc.builder()
                .uuid(OLD.getUuid()).name(OLD.getName()).description("Azure audit events.").volumeGroupName("Fast")
                .timeField("EventTime").maxDocsPerShard(1000).shardsPerPartition(2).retentionDayAge(90).build()));
        final DocRef created = new DocRef(LuceneIndexDoc.TYPE, NEW.getUuid(), NEW.getName());
        Mockito.when(guard.create(LuceneIndexDoc.TYPE, NEW.getName(), BUILD, null, false, IndexExamples.ROLE))
                .thenReturn(created);
        Mockito.when(documentAccess.read(created, LuceneIndexDoc.class)).thenReturn(Optional.of(
                LuceneIndexDoc.builder().uuid(NEW.getUuid()).name(NEW.getName()).build()));
        final DocumentActionHandler<AbstractDoc> handler = Mockito.mock(DocumentActionHandler.class);
        Mockito.when(documentAccess.handler(LuceneIndexDoc.TYPE)).thenReturn(Optional.of(handler));
        final Map<String, Object> entry = new LinkedHashMap<>();
        Mockito.doAnswer(inv -> {
            ((Consumer<Map<String, Object>>) inv.getArgument(2)).accept(entry);
            return null;
        }).when(records).update(eq(BUILD), eq(created), any());
        final FieldPlan plan = FieldPlan.fromJson(Map.of("backend", "lucene", "index_name", NEW.getName(),
                "time_field", "EventTime", "fields", List.of(Map.of("name", "FileName", "type", "keyword",
                        "source", "EventDetail/View/File/Name"))));

        final DocRef made = versions.make(BUILD, OLD, NEW.getName(), plan);

        assertThat(made).isEqualTo(NEW);
        assertThat(entry).containsEntry(LuceneIndexVersions.VERSION_OF, OLD.getUuid());
        final ArgumentCaptor<AbstractDoc> written = ArgumentCaptor.forClass(AbstractDoc.class);
        Mockito.verify(handler).writeDocument(written.capture());
        final LuceneIndexDoc doc = (LuceneIndexDoc) written.getValue();
        assertThat(doc.getVolumeGroupName()).isEqualTo("Fast");
        assertThat(doc.getTimeField()).isEqualTo("EventTime");
        assertThat(doc.getMaxDocsPerShard()).isEqualTo(1000);
        assertThat(doc.getShardsPerPartition()).isEqualTo(2);
        assertThat(doc.getRetentionDayAge()).isEqualTo(90);
        assertThat(doc.getDescription()).isEqualTo("Azure audit events.");
        Mockito.verify(indexFields).copyLuceneFields(OLD, created);
        Mockito.verify(indexFields).addPromotedLuceneFields(created, plan);
        // The old doc is never written or given fields.
        Mockito.verify(indexFields, Mockito.never()).addPromotedLuceneFields(eq(OLD), any());
    }

    @Test
    void theCutOverNamesEachDashboardUsingTheOldDocAndChangesNothing() {
        final DocRef using = new DocRef(DashboardDoc.TYPE, "d1", "Azure Audit Overview");
        final DocRef other = new DocRef(DashboardDoc.TYPE, "d2", "Firewall Overview");
        final DocRef oldIndexing = new DocRef(PipelineDoc.TYPE, "p1", "Azure Audit V1.0 Indexing");
        Mockito.when(documentAccess.findDocRef(OLD.getUuid())).thenReturn(Optional.of(OLD));
        // Stroom's dependencies: the overview uses the old doc; the firewall dashboard uses another index.
        Mockito.when(pipelineIndex.dependants(any(), any())).thenReturn(List.of());
        Mockito.when(pipelineIndex.dependants(DashboardDoc.TYPE, OLD)).thenReturn(List.of(using));
        Mockito.when(pipelineIndex.dependants(PipelineDoc.TYPE, OLD)).thenReturn(List.of(oldIndexing));
        Mockito.when(pipelineIndex.dependants(DashboardDoc.TYPE, new DocRef(LuceneIndexDoc.TYPE, "fw-ix")))
                .thenReturn(List.of(other));
        final List<PromotionLayout.Step> plan = List.of(
                new PromotionLayout.Step(Map.of("type", LuceneIndexDoc.TYPE, "uuid", NEW.getUuid(), "name",
                        NEW.getName(), LuceneIndexVersions.VERSION_OF, OLD.getUuid()), PromotionLayout.MOVE,
                        "Feeds/Azure/Index", "Index"),
                // A Lucene doc of the build's own, no new version of any: no cut-over.
                new PromotionLayout.Step(Map.of("type", LuceneIndexDoc.TYPE, "uuid", "own", "name", "Own"),
                        PromotionLayout.MOVE, "Feeds/Azure/Index", "Index"));

        final List<String> steps = versions.cutOver(StroomLinks.CHAT, plan);

        assertThat(steps).hasSize(2);
        assertThat(steps.getFirst()).startsWith("Once the indexing filter has processed every stream into the "
                                                + "[Lucene index Azure Audit V1.1](")
                .contains("beside the [Lucene index Azure Audit V1.0](", "which is unchanged",
                        "update each dashboard that uses 'Azure Audit V1.0' to use 'Azure Audit V1.1' instead: "
                        + "[dashboard Azure Audit Overview](" + StroomLinks.CHAT.documentTarget(using) + ")")
                .doesNotContain("Firewall Overview");
        assertThat(steps.getLast()).isEqualTo("When you are satisfied with 'Azure Audit V1.1', disable the processor "
                                              + "filters indexing into 'Azure Audit V1.0' (on the Processors tab of "
                                              + "the [pipeline Azure Audit V1.0 Indexing]("
                                              + StroomLinks.CHAT.documentTarget(oldIndexing) + ")), then delete "
                                              + "'Azure Audit V1.0' and its shards.");
        // Said only: no document is written.
        Mockito.verify(documentAccess, Mockito.never()).handler(any());
        Mockito.verifyNoInteractions(indexFields);
    }

    @Test
    void theCutOverSaysWhenNoDashboardUsesTheOldDoc() {
        Mockito.when(documentAccess.findDocRef(OLD.getUuid())).thenReturn(Optional.of(OLD));
        Mockito.when(pipelineIndex.dependants(any(), any())).thenReturn(List.of());
        final List<PromotionLayout.Step> plan = List.of(new PromotionLayout.Step(Map.of("type",
                LuceneIndexDoc.TYPE, "uuid", NEW.getUuid(), "name", NEW.getName(), LuceneIndexVersions.VERSION_OF,
                OLD.getUuid()), PromotionLayout.MOVE, "Feeds/Azure/Index", "Index"));

        assertThat(versions.cutOver(StroomLinks.CHAT, plan)).first().asString()
                .endsWith("no dashboard needs updating: none uses 'Azure Audit V1.0'.");
        assertThat(LuceneIndexVersions.newVersions(plan)).containsExactly(Map.entry(NEW.getUuid(), OLD.getUuid()));
        // Kept in the workspace, not moved: no new version promoted.
        assertThat(LuceneIndexVersions.newVersions(List.of(new PromotionLayout.Step(plan.getFirst().doc(),
                PromotionLayout.KEEP, null, "Index")))).isEmpty();
        assertThat(versions.cutOver(StroomLinks.CHAT, List.of())).isEmpty();
    }

    @Test
    void theReviewSaysBrieflyThatANewDocGoesBesideTheOldAndTheDashboardsAreTheUsers() {
        Mockito.when(documentAccess.findDocRef(OLD.getUuid())).thenReturn(Optional.of(OLD));
        Mockito.when(documentAccess.findDocRef(NEW.getUuid())).thenReturn(Optional.of(NEW));
        final List<PromotionLayout.Step> plan = List.of(new PromotionLayout.Step(Map.of("type",
                LuceneIndexDoc.TYPE, "uuid", NEW.getUuid(), "name", NEW.getName(), LuceneIndexVersions.VERSION_OF,
                OLD.getUuid()), PromotionLayout.MOVE, "Feeds/Azure/Index", "Index"));

        assertThat(versions.reviewSaid(plan)).containsExactly("A new Index doc '" + NEW.getName() + "' goes to "
                                                              + "production beside 'Azure Audit V1.0', which is "
                                                              + "unchanged: once its indexing has processed every "
                                                              + "stream, you update the dashboards that use 'Azure "
                                                              + "Audit V1.0' to use it (named in the next steps once "
                                                              + "promoted).");
        assertThat(versions.reviewSaid(List.of())).isEmpty();
    }
}
