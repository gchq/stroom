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

package stroom.search.elastic.search;

import co.elastic.clients.elasticsearch._types.query_dsl.Query;

import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Set;

public class ElasticQueryParams {

    private Query query;
    private final Map<String, Set<String>> knnFieldQueries;
    private final Set<String> warnings;

    public ElasticQueryParams() {
        this.knnFieldQueries = new LinkedHashMap<>();
        this.warnings = new LinkedHashSet<>();
    }

    public Query getQuery() {
        return query;
    }

    public void setQuery(final Query query) {
        this.query = query;
    }

    /// @return The text of each knn query, by vector field, in query order and without repeats.
    public Map<String, Set<String>> getKnnFieldQueries() {
        return knnFieldQueries;
    }

    /// Adds the text of a knn query on a vector field. A field keeps every text it is searched for,
    /// so results can be reranked against each of them.
    ///
    /// @param fieldName The vector field.
    /// @param query     The text that was embedded for the knn query.
    public void addKnnFieldQuery(final String fieldName, final String query) {
        this.knnFieldQueries.computeIfAbsent(fieldName, k -> new LinkedHashSet<>()).add(query);
    }

    /// @return The warnings for the user about how the query was built, in the order found and
    /// without repeats.
    public Set<String> getWarnings() {
        return warnings;
    }

    /// Adds a warning for the user about how the query was built, such as part of it that could not
    /// be applied as the user might expect.
    ///
    /// @param warning The warning to show the user.
    public void addWarning(final String warning) {
        this.warnings.add(warning);
    }
}
