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

package stroom.mcp.impl.e2e;

import stroom.ai.impl.tools.query.LuceneClauseLimit;
import stroom.dictionary.api.DictionaryStore;
import stroom.dictionary.shared.DictionaryDoc;
import stroom.docref.DocRef;
import stroom.mcp.impl.McpTestClient;
import stroom.search.impl.SearchConfig;
import stroom.util.logging.LambdaLogger;
import stroom.util.logging.LambdaLoggerFactory;

import jakarta.inject.Inject;
import jakarta.inject.Provider;
import org.junit.jupiter.api.Test;

import java.util.Map;
import java.util.stream.Collectors;
import java.util.stream.IntStream;

import static org.assertj.core.api.Assertions.assertThat;

/// A StroomQL query whose `in dictionary` condition on a real Lucene index ("Staff activity", eval case 71) names a
/// dictionary with more words than Stroom's maxBooleanClauseCount is refused before it runs, by validate_stroomql and
/// run_stroomql, naming the dictionary, its words, the limit and the ways round; one at the limit runs. Without the
/// check Stroom's own search of it found nothing, without an error (0 rows where the query at the limit found 3).
class TestE2eLuceneClauseLimit extends AbstractEvalTest {

    private static final LambdaLogger LOGGER = LambdaLoggerFactory.getLogger(TestE2eLuceneClauseLimit.class);

    @Inject
    private DictionaryStore dictionaryStore;
    @Inject
    private Provider<SearchConfig> searchConfigProvider;

    @Test
    void aDictionaryOverTheLimitIsRefusedBeforeItRunsAndOneAtTheLimitRuns() {
        final int limit = searchConfigProvider.get().getMaxBooleanClauseCount();
        final QuestionData data = questionData(EvalCases.load("71_stroomql_join_exports_by_department"));
        final DocRef over = dictionary("Clause limit over", limit + 1);
        final DocRef at = dictionary("Clause limit at", limit);
        try {
            // At the limit, Stroom finds the three users the dictionary names.
            final String atQuery = "from \"Staff activity\" where UserId in dictionary \"Clause limit at\" "
                                   + "group by UserId select UserId, count() as N";
            final String ran = McpTestClient.text(client.call("run_stroomql", Map.of("query", atQuery)));
            LOGGER.info(() -> "run_stroomql at the limit: " + ran);
            assertThat(ran).startsWith("Ran the query.").contains(": 3 rows, 2 columns");
            assertThat(McpTestClient.text(client.call("validate_stroomql", Map.of("query", atQuery))))
                    .startsWith("OK.");

            // One word over, Stroom's search finds nothing (seen before the check: 0 rows and no error), so the
            // query is refused.
            final String overQuery = atQuery.replace("Clause limit at", "Clause limit over");
            final String refused = McpTestClient.text(client.call("run_stroomql", Map.of("query", overQuery)));
            LOGGER.info(() -> "run_stroomql over the limit: " + refused);
            assertThat(refused).contains(LuceneClauseLimit.REFUSAL + "UserId in dictionary \"Clause limit "
                                         + "over\": the dictionary has " + (limit + 1) + " words",
                    "over the " + limit + " clauses", "stroom.search.maxBooleanClauseCount", "keep: unmatched");
            assertThat(McpTestClient.text(client.call("validate_stroomql", Map.of("query", overQuery))))
                    .startsWith("The query parses, but is not valid to run. " + LuceneClauseLimit.REFUSAL);
        } finally {
            delete(over);
            delete(at);
            data.remove();
        }
    }

    // A dictionary of so many words, the first few the index's users and the rest made up.
    private DocRef dictionary(final String name, final int words) {
        final DocRef dictionary = create(DictionaryDoc.TYPE, name, templateFolder()).getDocRef();
        final String lines = IntStream.range(0, words)
                .mapToObj(i -> i < 3
                        ? new String[]{"alice", "bob", "carol"}[i]
                        : "user" + i)
                .collect(Collectors.joining("\n"));
        asUser(admin, () -> dictionaryStore.writeDocument(dictionaryStore.readDocument(dictionary).copy()
                .data(lines).build()));
        return dictionary;
    }
}
