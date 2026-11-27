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

import stroom.ai.impl.tools.query.IndexEvents.Term;
import stroom.ai.impl.workspace.WorkspaceException;
import stroom.query.api.ExpressionTerm.Condition;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class TestUnmappedConditions {

    @ParameterizedTest
    @ValueSource(strings = {"geo_point", "geo_shape", "point", "shape", "flattened", "semantic_text", "token_count",
            "date_range", "histogram", "exponential_histogram", "aggregate_metric_double"})
    void anyTypeEsqlReadsTakesNullChecks(final String type) {
        assertThat(condition("f", Condition.IS_NULL, "", type)).isEqualTo("f IS NULL");
        assertThat(condition("f", Condition.IS_NOT_NULL, "", type)).isEqualTo("f IS NOT NULL");
    }

    @Test
    void semanticTextIsComparedAsText() {
        assertThat(condition("summary", Condition.EQUALS, "door opened", "semantic_text"))
                .isEqualTo("summary == \"door opened\"");
        assertThat(condition("summary", Condition.EQUALS, "door*", "semantic_text"))
                .isEqualTo("summary LIKE \"door*\"");
        assertThat(condition("summary", Condition.NOT_EQUALS, "x", "semantic_text")).isEqualTo("summary != \"x\"");
        // A literal * or ? in CONTAINS is escaped for LIKE.
        assertThat(condition("summary", Condition.CONTAINS, "a*b?", "semantic_text"))
                .isEqualTo("summary LIKE \"*a\\\\*b\\\\?*\"");
        assertThat(condition("summary", Condition.STARTS_WITH, "door", "semantic_text"))
                .isEqualTo("summary LIKE \"door*\"");
        assertThat(condition("summary", Condition.ENDS_WITH, "door", "semantic_text"))
                .isEqualTo("summary LIKE \"*door\"");
        assertThat(condition("summary", Condition.IN, "a, b", "semantic_text"))
                .isEqualTo("summary IN (\"a\", \"b\")");
        assertThatThrownBy(() -> condition("summary", Condition.GREATER_THAN, "a", "semantic_text"))
                .isInstanceOf(WorkspaceException.class)
                .hasMessageContaining("where can't take GREATER_THAN on it; ES|QL reads it as text");
    }

    @Test
    void tokenCountIsComparedAsAWholeNumber() {
        assertThat(condition("words", Condition.EQUALS, "3", "token_count")).isEqualTo("words == 3");
        assertThat(condition("words", Condition.GREATER_THAN_OR_EQUAL_TO, " 3 ", "token_count"))
                .isEqualTo("words >= 3");
        assertThat(condition("words", Condition.LESS_THAN, "10", "token_count")).isEqualTo("words < 10");
        assertThat(condition("words", Condition.BETWEEN, "3,10", "token_count"))
                .isEqualTo("words >= 3 AND words <= 10");
        assertThat(condition("words", Condition.IN, "1,2", "token_count")).isEqualTo("words IN (1, 2)");
        assertThatThrownBy(() -> condition("words", Condition.EQUALS, "many", "token_count"))
                .hasMessageContaining("ES|QL reads it as a whole number, so 'many' can't be compared with it");
        assertThatThrownBy(() -> condition("words", Condition.BETWEEN, "3", "token_count"))
                .hasMessageContaining("BETWEEN takes 'from,to'");
        assertThatThrownBy(() -> condition("words", Condition.CONTAINS, "3", "token_count"))
                .hasMessageContaining("ES|QL reads it as a whole number");
    }

    @Test
    void typesEsqlCantCompareInWhereAreRefusedSayingHowToUseThem() {
        assertThatThrownBy(() -> condition("Location", Condition.EQUALS, "x", "geo_point"))
                .hasMessage("Location (geo_point, a type Stroom doesn't map): where can't take EQUALS on it; only "
                            + "IS_NULL or IS_NOT_NULL: compare a spatial field in the pipeline's WHERE with ES|QL's "
                            + "ST_ functions (e.g. ST_DISTANCE, ST_INTERSECTS, ST_WITHIN).");
        assertThatThrownBy(() -> condition("Area", Condition.EQUALS, "x", "shape"))
                .hasMessageContaining("ST_ functions");
        assertThatThrownBy(() -> condition("Latency", Condition.GREATER_THAN, "1", "histogram"))
                .hasMessageContaining("a pre-aggregated metric is read in the pipeline");
        assertThatThrownBy(() -> condition("Labels", Condition.EQUALS, "x", "flattened"))
                .hasMessageContaining("reads a flattened field whole, as one object");
        assertThatThrownBy(() -> condition("Window", Condition.EQUALS, "x", "date_range"))
                .hasMessageContaining("only IS_NULL or IS_NOT_NULL");
    }

    @Test
    void typesEsqlCantReadAreRefused() {
        assertThatThrownBy(() -> condition("Blob", Condition.IS_NULL, "", "binary"))
                .hasMessage("Blob (binary, a type Stroom doesn't map): not readable by ES|QL, so esql_query can't "
                            + "take a condition on it.");
        assertThatThrownBy(() -> condition("Odd", Condition.IS_NULL, "", "some_new_type"))
                .hasMessageContaining("not known to be readable by ES|QL");
    }

    @Test
    void aNameThatIsntPlainIsQuoted() {
        assertThat(condition("geo.location", Condition.IS_NULL, "", "geo_point")).isEqualTo("geo.location IS NULL");
        assertThat(condition("my field`x", Condition.IS_NULL, "", "geo_point"))
                .isEqualTo("`my field``x` IS NULL");
    }

    private static String condition(final String field,
                                    final Condition condition,
                                    final String value,
                                    final String type) {
        return UnmappedConditions.condition(new Term(field, condition, value), type);
    }
}
