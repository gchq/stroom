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

/// Tests `V08_00_00_015__index_shard_corrupt_reason.sql`, which adds the column that says why a shard was
/// marked as corrupt.
class TestV08_00_00_015 extends AbstractSingleFlywayMigrationTest<IndexDbConfig, IndexDbConnProvider> {

    private static final int CLOSED = 0;
    private static final int CORRUPT = 100;

    @Override
    protected String getTestDataScript() {
        return scriptBuilder()
                // The shards' volume plays no part.
                .append("SET FOREIGN_KEY_CHECKS = 0;")
                .append(insertShard(1, CLOSED))
                // Marked as corrupt by hand before there was a reason to give.
                .append(insertShard(2, CORRUPT))
                .append("SET FOREIGN_KEY_CHECKS = 1;")
                .build();
    }

    @Test
    void test() {
        final List<String> reasons = getRows(
                "select corrupt_reason from index_shard order by id",
                rec -> rec.get("corrupt_reason", String.class));

        // No reason is made up for shards that already exist.
        assertThat(reasons).containsExactly(null, null);
        assertThat(getRows("select status from index_shard order by id", rec -> rec.get("status", Integer.class)))
                .containsExactly(CLOSED, CORRUPT);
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

    private static String insertShard(final long id, final int status) {
        return """
                INSERT INTO index_shard (
                    id,
                    node_name,
                    fk_volume_id,
                    index_uuid,
                    document_count,
                    status,
                    partition_name)
                VALUES (%s, 'node1', 1, 'index', 5, %s, 'all');
                """.formatted(id, status);
    }
}
