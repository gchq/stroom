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

package stroom.ai.impl.tools.query;

import stroom.ai.api.ElasticIndexResolver;
import stroom.ai.api.ElasticIndexResolver.Resolved;
import stroom.ai.impl.tools.query.OverlappingIndexes.Reduced;
import stroom.docref.DocRef;
import stroom.index.shared.LuceneIndexDoc;
import stroom.search.elastic.shared.ElasticIndexDoc;

import org.junit.jupiter.api.Test;
import org.mockito.Mockito;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/// Elastic Index docs over the same indices read once: contained, the same, partly overlapping, on different
/// clusters, and those that can't be resolved.
class TestOverlappingIndexes {

    private static final DocRef EXCHANGE = new DocRef(ElasticIndexDoc.TYPE, "exchange-uuid", "Exchange Online");
    private static final DocRef EMAIL = new DocRef(ElasticIndexDoc.TYPE, "email-uuid", "Email");
    private static final DocRef PROXY = new DocRef(ElasticIndexDoc.TYPE, "proxy-uuid", "Proxy");
    private static final DocRef LUCENE = new DocRef(LuceneIndexDoc.TYPE, "lucene-uuid", "Old events");

    private final ElasticIndexResolver resolver = Mockito.mock(ElasticIndexResolver.class);

    @Test
    void aDocWhoseIndicesAreAllWithinAnothersIsLeftOutForTheWiderOne() {
        given(EXCHANGE, "c1", "x-exchange");
        given(EMAIL, "c1", "x-exchange", "x-mail");

        final Reduced reduced = OverlappingIndexes.reduce(() -> resolver, List.of(EXCHANGE, EMAIL, LUCENE));

        assertThat(reduced.read()).containsExactly(EMAIL, LUCENE);
        assertThat(reduced.skipped()).singleElement().satisfies(skipped -> {
            assertThat(skipped.doc()).isEqualTo(EXCHANGE);
            assertThat(skipped.readIn()).isEqualTo(EMAIL);
            assertThat(skipped.why()).isEqualTo("its indices are all among those of Email, read once there");
        });
    }

    @Test
    void ofDocsOverTheSameIndicesTheFirstIsRead() {
        given(EXCHANGE, "c1", "x-exchange");
        given(EMAIL, "c1", "x-exchange");

        final Reduced reduced = OverlappingIndexes.reduce(() -> resolver, List.of(EXCHANGE, EMAIL));

        assertThat(reduced.read()).containsExactly(EXCHANGE);
        assertThat(reduced.skipped()).singleElement().satisfies(skipped -> {
            assertThat(skipped.doc()).isEqualTo(EMAIL);
            assertThat(skipped.same()).isTrue();
            assertThat(skipped.why()).isEqualTo("the same indices as Exchange Online, read once there");
        });
    }

    @Test
    void aDocWithinSeveralIsReadInTheWidest() {
        given(EXCHANGE, "c1", "x-exchange");
        given(PROXY, "c1", "x-exchange", "x-mail");
        given(EMAIL, "c1", "x-exchange", "x-mail", "x-proxy");

        final Reduced reduced = OverlappingIndexes.reduce(() -> resolver, List.of(EXCHANGE, PROXY, EMAIL));

        assertThat(reduced.read()).containsExactly(EMAIL);
        assertThat(reduced.skipped()).extracting(OverlappingIndexes.Skipped::readIn).containsOnly(EMAIL);
    }

    @Test
    void docsThatOnlyPartlyOverlapAreBothRead() {
        given(EXCHANGE, "c1", "x-exchange", "x-shared");
        given(EMAIL, "c1", "x-mail", "x-shared");

        final Reduced reduced = OverlappingIndexes.reduce(() -> resolver, List.of(EXCHANGE, EMAIL));

        assertThat(reduced.read()).containsExactly(EXCHANGE, EMAIL);
        assertThat(reduced.skipped()).isEmpty();
    }

    @Test
    void docsOnDifferentClustersNeverOverlap() {
        given(EXCHANGE, "c1", "x-exchange");
        given(EMAIL, "c2", "x-exchange", "x-mail");

        final Reduced reduced = OverlappingIndexes.reduce(() -> resolver, List.of(EXCHANGE, EMAIL));

        assertThat(reduced.read()).containsExactly(EXCHANGE, EMAIL);
        assertThat(reduced.skipped()).isEmpty();
    }

    @Test
    void aDocThatCantBeResolvedIsReadAsItIs() {
        Mockito.when(resolver.resolve(EXCHANGE)).thenReturn(Resolved.failed("Connection refused"));
        given(EMAIL, "c1", "x-exchange", "x-mail");
        Mockito.when(resolver.resolve(PROXY)).thenThrow(new IllegalStateException("odd"));

        final Reduced reduced = OverlappingIndexes.reduce(() -> resolver, List.of(EXCHANGE, EMAIL, PROXY));

        assertThat(reduced.read()).containsExactly(EXCHANGE, EMAIL, PROXY);
        assertThat(reduced.skipped()).isEmpty();
    }

    @Test
    void aDocResolvingToNothingIsReadAsItIs() {
        given(EXCHANGE, "c1");
        given(EMAIL, "c1", "x-mail");

        assertThat(OverlappingIndexes.reduce(() -> resolver, List.of(EXCHANGE, EMAIL)).read())
                .containsExactly(EXCHANGE, EMAIL);
    }

    @Test
    void withoutAResolverOrASecondDocEveryDocIsRead() {
        assertThat(OverlappingIndexes.reduce(null, List.of(EXCHANGE, EMAIL)).read()).containsExactly(EXCHANGE,
                EMAIL);
        assertThat(OverlappingIndexes.reduce(() -> {
            throw new IllegalStateException("not bound");
        }, List.of(EXCHANGE, EMAIL)).read()).containsExactly(EXCHANGE, EMAIL);
        assertThat(OverlappingIndexes.reduce(() -> resolver, List.of(EXCHANGE, LUCENE)).read())
                .containsExactly(EXCHANGE, LUCENE);
        Mockito.verifyNoInteractions(resolver);
    }

    private void given(final DocRef doc, final String cluster, final String... indices) {
        Mockito.when(resolver.resolve(doc)).thenReturn(Resolved.of(cluster, List.of(indices)));
    }
}
