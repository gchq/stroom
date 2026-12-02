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

import stroom.ai.impl.tools.documents.KeptMapping;
import stroom.docref.DocRef;
import stroom.pipeline.shared.PipelineDoc;
import stroom.pipeline.shared.XsltDoc;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/// The code an indexing pipeline last indexed with: what makes a further run add to its index or start it fresh.
class TestIndexingCode {

    private static final DocRef P1 = ProcessingWorld.P1;
    private static final DocRef XSLT = new DocRef(XsltDoc.TYPE, "x", "Acme Indexing");

    private ProcessingWorld w;

    @BeforeEach
    void setUp() {
        w = new ProcessingWorld();
        w.pipeline(P1, true, ProcessingWorld.withAgreed(ProcessingWorld.agreed("PUT _index_template/x\n{}")));
        w.layers("p1", w.layer("p1", "xsltFilter", "XSLTFilter", "elasticIndexingFilter", "ElasticIndexingFilter")
                .property("xsltFilter", "xslt", XSLT)
                .property("elasticIndexingFilter", "indexName", "ecs-acme-v2")
                .property("elasticIndexingFilter", "cluster", ProcessingWorld.CLUSTER));
        xslt("<xsl:stylesheet/>", plan("keyword"));
    }

    @Test
    void codeNeverRecordedIsTakenAsChanged() {
        assertThat(w.indexingCode.changedSince(pipeline())).hasValueSatisfying(said ->
                assertThat(said).contains("isn't known"));
    }

    @Test
    void codeRecordedAndUnchangedIsNoChange() {
        w.indexingCode.record(pipeline());

        assertThat(w.indexingCode.changedSince(pipeline())).isEmpty();
        assertThat(w.world.records().entry(ProcessingWorld.BUILD, "p1")).containsKey(IndexingCode.INDEXED_WITH);
    }

    @Test
    void aChangeOfTheIndexingXsltIsAChange() {
        w.indexingCode.record(pipeline());
        xslt("<xsl:stylesheet><!-- changed --><xsl:template match=\"/\"/></xsl:stylesheet>", plan("keyword"));

        assertThat(w.indexingCode.changedSince(pipeline())).hasValueSatisfying(said ->
                assertThat(said).contains("changed since this pipeline last indexed"));
    }

    @Test
    void aChangeOfTheIndexPlanKeptWithTheXsltIsAChange() {
        w.indexingCode.record(pipeline());
        xslt("<xsl:stylesheet/>", plan("text"));

        assertThat(w.indexingCode.changedSince(pipeline())).isPresent();
    }

    @Test
    void aSaveOfTheXsltThatChangesNoCodeIsNoChange() {
        // Its version history comment, written at every save, isn't code.
        w.indexingCode.record(pipeline());
        xslt("<!-- stroom-mcp version history\n| v2 |\nend of version history -->\n<xsl:stylesheet/>",
                plan("keyword"));

        assertThat(w.indexingCode.changedSince(pipeline())).isEmpty();
    }

    @Test
    void aChangeOfTheAgreedTemplatesBodyIsAChangeButAgreeingItAgainIsNot() {
        w.indexingCode.record(pipeline());
        final Map<String, Object> again = ProcessingWorld.agreed("PUT _index_template/x\n{}");
        again.put("agreed", "2026-12-02T01:00:00Z");
        describe(ProcessingWorld.withAgreed(again));

        assertThat(w.indexingCode.changedSince(pipeline())).isEmpty();

        describe(ProcessingWorld.withAgreed(ProcessingWorld.agreed("PUT _index_template/x\n{\"priority\":9}")));
        assertThat(w.indexingCode.changedSince(pipeline())).isPresent();
    }

    @Test
    void aPipelineOutsideABuildRecordsNothing() {
        final DocRef other = new DocRef(PipelineDoc.TYPE, "p9", "Elsewhere");
        w.pipeline(other, false, "Indexes elsewhere.");
        final PipelineDoc doc = w.pipelineDoc("p9");

        w.indexingCode.record(doc);

        assertThat(w.indexingCode.changedSince(doc)).isPresent();
    }

    private PipelineDoc pipeline() {
        return w.pipelineDoc("p1");
    }

    private void describe(final String description) {
        w.world.docs.put("p1", pipeline().copy().description(description).build());
    }

    private void xslt(final String code, final Map<String, Object> plan) {
        w.world.docs.put("x", XsltDoc.builder().uuid("x").name(XSLT.getName()).data(code)
                .description(KeptMapping.withMapping("Indexes Acme.", "index", plan)).build());
    }

    private static Map<String, Object> plan(final String type) {
        return Map.of("backend", "elasticsearch", "fields", List.of(Map.of("name", "host", "type", type)));
    }
}
