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

import stroom.ai.api.ElasticEsql;
import stroom.ai.api.ElasticKeyStreams;
import stroom.ai.api.ElasticKeyStreams.KeyField;
import stroom.ai.api.ElasticKeyStreams.KeyRange;
import stroom.ai.api.ElasticKeyStreams.ScanRequest;
import stroom.ai.api.ElasticKeyStreams.Side;
import stroom.docref.DocRef;
import stroom.query.api.ExpressionOperator;
import stroom.query.api.ExpressionOperator.Op;
import stroom.query.api.ExpressionTerm;
import stroom.query.api.ExpressionTerm.Condition;
import stroom.search.elastic.shared.ElasticIndexDoc;

import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.mockito.Mockito;

import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/// A filter on some data sources, applied to every key stream side and ES|QL request on them beside their own.
class TestSourceFilters {

    private static final DocRef PROXY = new DocRef(ElasticIndexDoc.TYPE, "proxy-uuid", "Proxy");
    private static final DocRef OTHER = new DocRef(ElasticIndexDoc.TYPE, "other-uuid", "Other");
    private static final ExpressionOperator MAIL = expression("destination.domain", "mail.example");
    private static final ExpressionOperator P1 = expression("user.id", "p1");

    @Test
    void bothMustHoldAndEitherAloneIsItself() {
        assertThat(SourceFilters.and(null, null)).isNull();
        assertThat(SourceFilters.and(MAIL, null)).isSameAs(MAIL);
        assertThat(SourceFilters.and(null, P1)).isSameAs(P1);
        final ExpressionOperator both = SourceFilters.and(P1, MAIL);
        assertThat(both.op()).isEqualTo(Op.AND);
        assertThat(both.getChildren()).containsExactly(P1, MAIL);
    }

    @Test
    void aFilteredSourcesSidesAndRequestsTakeItBesideTheirOwn() {
        final SourceFilters filters = SourceFilters.of(Map.of(PROXY.getUuid(), MAIL));

        final Side side = filters.apply(side(PROXY, P1));
        assertThat(side.filter().getChildren()).containsExactly(P1, MAIL);
        final Side other = side(OTHER, P1);
        assertThat(filters.apply(other)).isSameAs(other);

        final ElasticEsql.Request request = filters.apply(ElasticEsql.Request.builder().index(PROXY).pipeline("| x")
                .build());
        assertThat(request.filter()).isEqualTo(MAIL);
        assertThat(request.pipeline()).isEqualTo("| x");
    }

    @Test
    void theKeyStreamsAndEsqlGiveEveryReadOfAFilteredSourceItsFilter() {
        final ElasticKeyStreams streams = Mockito.mock(ElasticKeyStreams.class);
        final ElasticEsql esql = Mockito.mock(ElasticEsql.class);
        final SourceFilters filters = SourceFilters.of(Map.of(PROXY.getUuid(), MAIL));

        filters.keyStreams(streams).openScan(new ScanRequest(side(PROXY, null), List.of("a"), 10, null, null));
        filters.esql(esql).query(ElasticEsql.Request.builder().index(PROXY).pipeline("| x").build());

        final ArgumentCaptor<ScanRequest> scan = ArgumentCaptor.forClass(ScanRequest.class);
        Mockito.verify(streams).openScan(scan.capture());
        assertThat(scan.getValue().side().filter()).isEqualTo(MAIL);
        assertThat(scan.getValue().fields()).containsExactly("a");
        final ArgumentCaptor<ElasticEsql.Request> query = ArgumentCaptor.forClass(ElasticEsql.Request.class);
        Mockito.verify(esql).query(query.capture());
        assertThat(query.getValue().filter()).isEqualTo(MAIL);
    }

    @Test
    void noFiltersLeaveTheReadersAsTheyAre() {
        final ElasticKeyStreams streams = Mockito.mock(ElasticKeyStreams.class);
        final Map<String, ExpressionOperator> nulls = new HashMap<>();
        nulls.put(PROXY.getUuid(), null);

        assertThat(SourceFilters.of(nulls)).isSameAs(SourceFilters.NONE);
        assertThat(SourceFilters.NONE.keyStreams(streams)).isSameAs(streams);
        assertThat(SourceFilters.NONE.esql(null)).isNull();
    }

    private static Side side(final DocRef doc, final ExpressionOperator filter) {
        return new Side(doc, List.of(new KeyField("user.id")), filter, null, KeyRange.ALL, List.of());
    }

    private static ExpressionOperator expression(final String field, final String value) {
        return ExpressionOperator.builder()
                .addTerm(ExpressionTerm.builder().field(field).condition(Condition.EQUALS).value(value).build())
                .build();
    }
}
