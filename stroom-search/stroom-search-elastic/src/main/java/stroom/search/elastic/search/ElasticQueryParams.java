/*
 * Copyright 2025 Crown Copyright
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

import stroom.query.api.ExpressionOperator;
import stroom.query.common.v2.IndexSearchPlan;
import stroom.query.common.v2.LeftOutLog;
import stroom.query.common.v2.WhereCheck;
import stroom.query.language.functions.ref.LeftOut;

import co.elastic.clients.elasticsearch._types.query_dsl.Query;

import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

public class ElasticQueryParams {

    private Query query;
    private final Map<String, Set<String>> knnFieldQueries;
    private final Set<String> warnings;
    private IndexSearchPlan plan;
    private ExpressionOperator where;
    private WhereCheck check;
    private LeftOut leftOut;
    // The fields the search has warned had more than one value where they can't, shared by its slices.
    private final Set<String> fieldsWarnedOfManyValues = ConcurrentHashMap.newKeySet();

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

    /// Sets what the index searches exactly, narrows or leaves to Stroom's check, and the `where` it is of.
    ///
    /// @param plan  The plan.
    /// @param where The `where`, or null for none.
    public void setPlan(final IndexSearchPlan plan, final ExpressionOperator where) {
        this.plan = plan;
        this.where = where;
    }

    /// @return What the index searches exactly, narrows or leaves to Stroom's check, or null if not known.
    public IndexSearchPlan getPlan() {
        return plan;
    }

    /// @return The `where` of the plan, or null for none.
    public ExpressionOperator getWhere() {
        return where;
    }

    /// Sets Stroom's check of each hit, of what the index only narrowed.
    ///
    /// @param check   The check, or null if every hit is kept.
    /// @param leftOut The counts of the search, which a hit kept unchecked is counted in, or null to log it.
    public void setCheck(final WhereCheck check, final LeftOut leftOut) {
        this.check = check;
        this.leftOut = leftOut;
    }

    /// Counts a hit kept without the check, as its fields have too many values to check.
    ///
    /// @param example The hit, as an example of those counted.
    public void countNotChecked(final String example) {
        if (leftOut != null) {
            leftOut.add(WhereCheck.TOO_MANY_VALUES, example);
        } else {
            LeftOutLog.add(WhereCheck.TOO_MANY_VALUES, example);
        }
    }

    /// Says whether the search is yet to warn of a field that had more than one value where it can't, so that it
    /// warns of each once.
    ///
    /// @param fieldName The name of the field.
    /// @return True the first time it is given the field's name.
    public boolean firstWarningOf(final String fieldName) {
        return fieldsWarnedOfManyValues.add(fieldName);
    }

    /// @return Stroom's check of each hit, or null if every hit is kept.
    public WhereCheck getCheck() {
        return check;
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
