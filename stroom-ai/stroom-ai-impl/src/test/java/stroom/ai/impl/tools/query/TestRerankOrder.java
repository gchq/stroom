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

import stroom.query.language.token.Tokeniser;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/// A semantic search's hits are sorted by their rerank score, highest first, where the searched dense vector field
/// has a rerank model (the user, 2026-11-27): Stroom gives them in no order of similarity, so a limit would keep any.
class TestRerankOrder {

    private static final VectorFields.VectorField RANKED = new VectorFields.VectorField("message", 3, "cosine",
            "Embed", 5, "message_score", List.of("message_score"));
    private static final VectorFields.VectorField OTHER = new VectorFields.VectorField("summary", 3, "cosine",
            "Embed", 5, "summary_score", List.of("summary_score"));
    private static final VectorFields.VectorField UNRANKED = new VectorFields.VectorField("message", 3, "cosine",
            "Embed", 5, null);
    // Lucene's: the score is filled only with the value field (the text the model scores) in the query too.
    private static final VectorFields.VectorField LUCENE = new VectorFields.VectorField("message", null, "cosine",
            "Embed", 5, "message__rerank_score", List.of("message__rerank_score", "message__rerank_value"));

    @Test
    void aSearchOfAFieldWithARerankModelIsSortedByItsScoreWithTheScoreSelected() {
        final RerankOrder.Ordered ordered = RerankOrder.apply("""
                from web
                where message = "door left open"
                limit 10
                select title""", List.of(RANKED));

        assertThat(ordered.outcome()).isEqualTo(RerankOrder.Outcome.SORTED);
        assertThat(ordered.query()).isEqualTo("""
                from web
                where message = "door left open"
                sort by message_score desc
                limit 10
                select title, message_score""");
        assertThat(ordered.note()).isEqualTo(" 'sort by message_score desc' was added to the query, so its limit "
                                             + "keeps the highest scored.");
        // Stroom reads it.
        assertThat(Tokeniser.parse(ordered.query())).isNotEmpty();
    }

    @Test
    void aSelectThatHasTheScoreAlreadyIsNotGivenItTwice() {
        final RerankOrder.Ordered ordered = RerankOrder.apply("from web where message = \"door\" select title, "
                                                              + "message_score as Score // the score\n",
                List.of(RANKED));

        assertThat(ordered.query()).isEqualTo("from web where message = \"door\" sort by message_score desc\n"
                                              + "select title, message_score as Score // the score\n");
    }

    @Test
    void lucenesValueFieldIsSelectedTooAndANameThatIsNotOneWordIsQuoted() {
        assertThat(RerankOrder.apply("from events where message = \"door\" select *", List.of(LUCENE)).query())
                .isEqualTo("from events where message = \"door\" sort by message__rerank_score desc\n"
                           + "select *, message__rerank_score, message__rerank_value");
        final VectorFields.VectorField spaced = new VectorFields.VectorField("message", 3, "cosine", "Embed", 5,
                "Rerank score", List.of("Rerank score"));
        assertThat(RerankOrder.apply("from web where message = \"door\" select title", List.of(spaced)).query())
                .isEqualTo("from web where message = \"door\" sort by ${Rerank score} desc\n"
                           + "select title, ${Rerank score}");
    }

    @Test
    void theQuerysOwnSortIsKeptAndTheResultSaysTheRerankOrderWasNotApplied() {
        final String query = "from web where message = \"door\" sort by EventTime desc select title";

        final RerankOrder.Ordered ordered = RerankOrder.apply(query, List.of(RANKED));

        assertThat(ordered.outcome()).isEqualTo(RerankOrder.Outcome.OWN_SORT);
        assertThat(ordered.query()).isEqualTo(query);
        assertThat(ordered.changed()).isFalse();
        assertThat(ordered.note()).isEqualTo(" The query's own sort was kept, so the rerank order wasn't applied "
                                             + "('sort by message_score desc' gives the highest rerank score "
                                             + "first).");
    }

    @Test
    void aFieldWithNoRerankModelLeavesTheQueryAsGiven() {
        final String query = "from web where message = \"door\" select title";

        final RerankOrder.Ordered ordered = RerankOrder.apply(query, List.of(UNRANKED));

        assertThat(ordered.outcome()).isEqualTo(RerankOrder.Outcome.NONE);
        assertThat(ordered.query()).isEqualTo(query);
        assertThat(ordered.note()).isEmpty();
        assertThat(RerankOrder.apply(query, List.of()).query()).isEqualTo(query);
        // A Lucene field whose index has no value field to score: no score to sort by.
        assertThat(new VectorFields.VectorField("message", null, "cosine", "Embed", 5, "message__rerank_score")
                .ranked()).isFalse();
    }

    @Test
    void severalFieldsWithARerankModelAreSortedByTheFirstsScoreAndTheResultSaysSo() {
        final RerankOrder.Ordered ordered = RerankOrder.apply("from web where message = \"door\" and summary = "
                                                              + "\"forced\" select title",
                List.of(UNRANKED, RANKED, OTHER));

        assertThat(ordered.by()).isEqualTo(RANKED);
        assertThat(ordered.query()).contains("sort by message_score desc").endsWith("select title, message_score");
        assertThat(ordered.note()).endsWith("summary also has a rerank model, but its score doesn't order the hits "
                                            + "(one score orders them).");
        assertThat(RerankOrder.orderedBy(RANKED, List.of(OTHER))).startsWith("The hits are ordered by the rerank "
                                                                             + "score of message (message_score), "
                                                                             + "highest first. summary also has");
    }

    @Test
    void aGroupedQueryOrABracketedQuerysSortIsNotTheHitsOrder() {
        final String grouped = "from web where message = \"door\" group by title select title, count()";
        assertThat(RerankOrder.apply(grouped, List.of(RANKED)))
                .satisfies(ordered -> assertThat(ordered.outcome()).isEqualTo(RerankOrder.Outcome.GROUPED))
                .satisfies(ordered -> assertThat(ordered.query()).isEqualTo(grouped));

        // A joined query's sort is its own: the query's hits are still sorted.
        assertThat(RerankOrder.apply("from web where message = \"door\" join (from hr sort by name select name) on "
                                     + "user = name select title", List.of(RANKED)).outcome())
                .isEqualTo(RerankOrder.Outcome.SORTED);
        // No select: no column to sort.
        assertThat(RerankOrder.apply("from web where message = \"door\"", List.of(RANKED)).outcome())
                .isEqualTo(RerankOrder.Outcome.NONE);
    }
}
