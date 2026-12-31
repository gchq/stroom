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

package stroom.index.impl.db.migration;

import stroom.db.util.AbstractFlyWayDbModule;
import stroom.index.impl.db.IndexDbConfig;
import stroom.index.impl.db.IndexDbConnProvider;
import stroom.index.impl.db.IndexDbModule;
import stroom.test.common.util.db.AbstractSingleFlywayMigrationTest;

import org.flywaydb.core.api.MigrationVersion;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;

/// Tests `V08_00_00_030__index_shard_prune_index.sql`, which adds the index that the search for shards whose
/// replaced commits are due to be pruned uses.
class TestV08_00_00_030 extends AbstractSingleFlywayMigrationTest<IndexDbConfig, IndexDbConnProvider> {

    @Override
    protected String getTestDataScript() {
        return scriptBuilder()
                // The shards' volume plays no part.
                .append("SET FOREIGN_KEY_CHECKS = 0;")
                .append(insertShard(1, "2026-01-01"))
                .append(insertShard(2, "2026-01-02"))
                .append("SET FOREIGN_KEY_CHECKS = 1;")
                .build();
    }

    @Test
    void test() {
        final List<String> columns = getRows("""
                        select column_name
                        from information_schema.statistics
                        where table_schema = database()
                        and table_name = 'index_shard'
                        and index_name = 'index_shard_prune_commits_after_ms'
                        order by seq_in_index""",
                rec -> rec.get(0, String.class));

        assertThat(columns).containsExactly("prune_commits_after_ms");
        // The shards are untouched.
        assertThat(getRows("select partition_name from index_shard order by id",
                rec -> rec.get("partition_name", String.class)))
                .containsExactly("2026-01-01", "2026-01-02");
    }

    @Override
    protected AbstractFlyWayDbModule<IndexDbConfig, IndexDbConnProvider> getDatasourceModule() {
        return new IndexDbModule() {
            @Override
            protected List<String> getFlyWayLocations() {
                return mergeLocations(super.getFlyWayLocations(), getTestDataMigrationLocation());
            }

            // Override this, so we target a specific version and don't run all migrations
            @Override
            protected Optional<MigrationVersion> getMigrationTarget() {
                return Optional.ofNullable(getTargetVersion());
            }
        };
    }

    @Override
    protected Class<IndexDbConnProvider> getConnectionProviderType() {
        return IndexDbConnProvider.class;
    }

    private static String insertShard(final long id, final String partition) {
        return """
                INSERT INTO index_shard (
                    id,
                    node_name,
                    fk_volume_id,
                    index_uuid,
                    document_count,
                    status,
                    partition_name)
                VALUES (%s, 'node1', 1, 'index', 5, 0, '%s');
                """.formatted(id, partition);
    }
}
