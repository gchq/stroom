/*
 * Copyright 2027 Crown Copyright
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

import stroom.util.json.JsonUtil;

import co.elastic.clients.elasticsearch._types.ShardFailure;
import co.elastic.clients.elasticsearch._types.ShardStatistics;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

class TestShardFailures {

    private static final String NESTED = "[nested] failed to find nested object under path [user.roles]";

    @Test
    void testMessage() {
        assertThat(ShardFailures.message(1, 3, "logs-b", " shard not available "))
                .isEqualTo("Elasticsearch couldn't search 1 of 3 shards, so the results leave out their documents: "
                           + "index 'logs-b': shard not available");
        assertThat(ShardFailures.message(1, 3, null, "shard not available"))
                .isEqualTo("Elasticsearch couldn't search 1 of 3 shards, so the results leave out their documents: "
                           + "shard not available");
        assertThat(ShardFailures.message(1, 3, "logs-b", " "))
                .isEqualTo("Elasticsearch couldn't search 1 of 3 shards, so the results leave out their documents: "
                           + "index 'logs-b'");
        assertThat(ShardFailures.message(2, 2, "", null))
                .isEqualTo("Elasticsearch couldn't search 2 of 2 shards, so the results leave out their documents");
        assertThat(ShardFailures.message(2, 2, "", null))
                .startsWith(ShardFailures.PREFIX);
    }

    @Test
    void testNoneFailed() {
        assertThat(ShardFailures.messages((ShardStatistics) null)).isEmpty();
        assertThat(ShardFailures.messages((JsonNode) null)).isEmpty();
        assertThat(ShardFailures.messages(json("{\"total\": 3, \"successful\": 3, \"failed\": 0}"))).isEmpty();
        assertThat(ShardFailures.messages(json("[]"))).isEmpty();
        assertThat(ShardFailures.messages(ShardStatistics.of(s -> s.total(3).successful(3).failed(0)))).isEmpty();
    }

    @Test
    void testEachIndexAndReasonOnce() {
        // Elasticsearch lists a failure per shard when it doesn't group them: each index and reason is said once.
        final JsonNode shards = json("""
                {"total": 5, "successful": 2, "skipped": 0, "failed": 3, "failures": [
                  {"shard": 0, "index": "logs-b", "reason": {"type": "query_shard_exception", "reason": "%s"}},
                  {"shard": 1, "index": "logs-b", "reason": {"type": "query_shard_exception", "reason": "%s"}},
                  {"shard": 0, "index": "logs-c", "reason": {"type": "no_shard_available_action_exception"}}]}"""
                .formatted(NESTED, NESTED));

        assertThat(ShardFailures.messages(shards)).containsExactly(
                "Elasticsearch couldn't search 3 of 5 shards, so the results leave out their documents: index "
                + "'logs-b': " + NESTED,
                "Elasticsearch couldn't search 3 of 5 shards, so the results leave out their documents: index "
                + "'logs-c': no_shard_available_action_exception");
    }

    @Test
    void testFailedWithNoFailuresListed() {
        assertThat(ShardFailures.messages(json("{\"total\": 2, \"successful\": 1, \"failed\": 1}")))
                .containsExactly("Elasticsearch couldn't search 1 of 2 shards, so the results leave out their "
                                 + "documents");
    }

    @Test
    void testFromTheJavaClientsStatistics() {
        final ShardStatistics shards = ShardStatistics.of(s -> s
                .total(2)
                .successful(1)
                .failed(1)
                .failures(List.of(ShardFailure.of(f -> f
                        .shard(0)
                        .index("logs-b")
                        .reason(r -> r.type("query_shard_exception").reason(NESTED))))));

        assertThat(ShardFailures.messages(shards)).containsExactly(
                "Elasticsearch couldn't search 1 of 2 shards, so the results leave out their documents: index "
                + "'logs-b': " + NESTED);
    }

    private static JsonNode json(final String text) {
        return JsonUtil.getMapper().readTree(text);
    }
}
