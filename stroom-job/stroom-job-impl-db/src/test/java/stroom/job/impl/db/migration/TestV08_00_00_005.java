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

package stroom.job.impl.db.migration;

import stroom.db.util.AbstractFlyWayDbModule;
import stroom.job.impl.db.JobDbConnProvider;
import stroom.job.impl.db.JobDbModule;
import stroom.job.impl.db.JobSystemDbConfig;
import stroom.test.common.util.db.AbstractSingleFlywayMigrationTest;

import org.flywaydb.core.api.MigrationVersion;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;

/// Tests `V08_00_00_005__index_writer_sweep_schedule.sql`, which moves the Index Writer Cache Sweep from its
/// old default of every ten minutes to every minute, as it now does all index shard flushing.
class TestV08_00_00_005 extends AbstractSingleFlywayMigrationTest<JobSystemDbConfig, JobDbConnProvider> {

    private static final int FREQUENCY = 2;

    @Override
    protected String getTestDataScript() {
        return scriptBuilder()
                .append(insertJob(1, "Index Writer Cache Sweep"))
                .append(insertJob(2, "Some Other Job"))
                // Still the old default.
                .append(insertJobNode(1, 1, "node1", "10m"))
                // Changed by an admin, which is kept.
                .append(insertJobNode(2, 1, "node2", "5m"))
                // Another job with the same schedule, which is not the sweep's.
                .append(insertJobNode(3, 2, "node1", "10m"))
                .build();
    }

    @Test
    void test() {
        final List<String> schedules = getRows(
                "select schedule from job_node order by id",
                rec -> rec.get("schedule", String.class));

        assertThat(schedules).containsExactly("1m", "5m", "10m");
    }

    @Override
    protected AbstractFlyWayDbModule<JobSystemDbConfig, JobDbConnProvider> getDatasourceModule() {
        return new JobDbModule() {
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
    protected Class<JobDbConnProvider> getConnectionProviderType() {
        return JobDbConnProvider.class;
    }

    private static String insertJob(final int id, final String name) {
        return """
                INSERT INTO job (id, version, create_time_ms, create_user, update_time_ms, update_user, name, enabled)
                VALUES (%d, 1, 0, 'test', 0, 'test', '%s', 1);
                """.formatted(id, name);
    }

    private static String insertJobNode(final int id, final int jobId, final String nodeName, final String schedule) {
        return """
                INSERT INTO job_node (
                    id, version, create_time_ms, create_user, update_time_ms, update_user,
                    job_id, job_type, node_name, task_limit, schedule, enabled)
                VALUES (%d, 1, 0, 'test', 0, 'test', %d, %d, '%s', 1, '%s', 1);
                """.formatted(id, jobId, FREQUENCY, nodeName, schedule);
    }
}
