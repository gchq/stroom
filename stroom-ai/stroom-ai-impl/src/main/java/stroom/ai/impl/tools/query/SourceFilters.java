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
import stroom.docref.DocRef;
import stroom.query.api.ExpressionOperator;
import stroom.query.api.ExpressionOperator.Op;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/// A Stroom expression each data source's documents must match, whatever reads them: e.g. an attached table's query,
/// read by a person tool as its filter on the table's data source. Applied to the key streams and ES|QL a tool reads
/// an Elastic Index with, each side or request on a filtered index getting the filter beside its own (both must
/// hold), so no read of the index can leave it out.
public final class SourceFilters {

    /// No filters.
    public static final SourceFilters NONE = new SourceFilters(Map.of());

    private final Map<String, ExpressionOperator> byUuid;

    private SourceFilters(final Map<String, ExpressionOperator> byUuid) {
        this.byUuid = Map.copyOf(byUuid);
    }

    /// @param filters Each data source's filter, by its uuid; a null filter is left out.
    /// @return The filters.
    public static SourceFilters of(final Map<String, ExpressionOperator> filters) {
        final Map<String, ExpressionOperator> kept = new LinkedHashMap<>();
        if (filters != null) {
            filters.forEach((uuid, filter) -> {
                if (uuid != null && filter != null) {
                    kept.put(uuid, filter);
                }
            });
        }
        return kept.isEmpty()
                ? NONE
                : new SourceFilters(kept);
    }

    /// @param doc A data source.
    /// @return Its filter, or null for none.
    public ExpressionOperator of(final DocRef doc) {
        return doc == null
                ? null
                : byUuid.get(doc.getUuid());
    }

    /// @return True if no data source is filtered.
    public boolean isEmpty() {
        return byUuid.isEmpty();
    }

    /// @return Each data source's filter, by its uuid.
    public Map<String, ExpressionOperator> asMap() {
        return byUuid;
    }

    /// Both expressions, each of which must hold.
    ///
    /// @param first  One, or null for none.
    /// @param second The other, or null for none.
    /// @return Both, as an AND; one alone if the other is null; null if both are.
    public static ExpressionOperator and(final ExpressionOperator first, final ExpressionOperator second) {
        if (first == null) {
            return second;
        }
        if (second == null) {
            return first;
        }
        return ExpressionOperator.builder().op(Op.AND).children(List.of(first, second)).build();
    }

    /// @param side A side of a key stream read.
    /// @return It with its index's filter beside its own, or as it is if its index has none.
    public ElasticKeyStreams.Side apply(final ElasticKeyStreams.Side side) {
        final ExpressionOperator filter = side == null
                ? null
                : of(side.index());
        if (filter == null) {
            return side;
        }
        return new ElasticKeyStreams.Side(side.index(), side.keys(), and(side.filter(), filter), side.timeRange(),
                side.range(), side.terms());
    }

    /// @param request An ES|QL request.
    /// @return It with its index's filter beside its own, or as it is if its index has none.
    public ElasticEsql.Request apply(final ElasticEsql.Request request) {
        final ExpressionOperator filter = request == null
                ? null
                : of(request.index());
        if (filter == null) {
            return request;
        }
        return request.copy().filter(and(request.filter(), filter)).build();
    }

    /// @param streams Key streams.
    /// @return Them, each side on a filtered index given its filter; themselves if none is filtered.
    public ElasticKeyStreams keyStreams(final ElasticKeyStreams streams) {
        if (isEmpty() || streams == null) {
            return streams;
        }
        return new FilteredKeyStreams(streams, this);
    }

    /// @param esql ES|QL.
    /// @return It, each request on a filtered index given its filter; itself if none is filtered.
    public ElasticEsql esql(final ElasticEsql esql) {
        if (isEmpty() || esql == null) {
            return esql;
        }
        return new FilteredEsql(esql, this);
    }

    @Override
    public String toString() {
        return byUuid.toString();
    }


    // --------------------------------------------------------------------------------


    // Key streams whose sides take their index's filter.
    private record FilteredKeyStreams(ElasticKeyStreams streams, SourceFilters filters) implements ElasticKeyStreams {

        @Override
        public Target target(final List<DocRef> indexes) {
            return streams.target(indexes);
        }

        @Override
        public KeyPage keyPage(final KeyRequest request) {
            return streams.keyPage(new KeyRequest(filters.apply(request.side()), request.after(), request.size(),
                    request.timeLimit(), request.stopped()));
        }

        @Override
        public Scan openScan(final ScanRequest request) {
            return streams.openScan(new ScanRequest(filters.apply(request.side()), request.fields(),
                    request.size(), request.timeLimit(), request.stopped()));
        }

        @Override
        public ScanPage scanPage(final NextPage request) {
            return streams.scanPage(request);
        }

        @Override
        public void close(final Scan scan) {
            streams.close(scan);
        }

        @Override
        public Sample sampleKeys(final SampleRequest request) {
            return streams.sampleKeys(new SampleRequest(filters.apply(request.side()), request.everyRows(),
                    request.most(), request.timeLimit(), request.stopped()));
        }
    }


    // --------------------------------------------------------------------------------


    // ES|QL whose requests take their index's filter.
    private record FilteredEsql(ElasticEsql esql, SourceFilters filters) implements ElasticEsql {

        @Override
        public Result query(final Request request) {
            return esql.query(filters.apply(request));
        }

        @Override
        public Optional<String> esqlVersion(final DocRef index) {
            return esql.esqlVersion(index);
        }
    }
}
