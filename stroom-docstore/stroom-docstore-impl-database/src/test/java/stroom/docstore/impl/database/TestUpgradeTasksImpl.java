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

package stroom.docstore.impl.database;

import stroom.db.util.JooqUtil;
import stroom.docstore.impl.db.DocStoreDBPersistenceDbModule;
import stroom.docstore.impl.db.DocStoreDbConnProvider;
import stroom.test.common.util.db.DbTestModule;

import com.google.inject.Guice;
import jakarta.inject.Inject;
import org.jooq.impl.DSL;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class TestUpgradeTasksImpl {

    @Inject
    private UpgradeTasksImpl upgradeTasks;
    @Inject
    private DocStoreDbConnProvider connProvider;

    @BeforeEach
    void setUp() {
        Guice.createInjector(new DocStoreDBPersistenceDbModule(), new DbTestModule()).injectMembers(this);
    }

    /// The migration notes that the StroomQL fixes are due, and a task is no longer due once it is done.
    @Test
    void testDueUntilDone() {
        // Another test may have run it already, so it is noted as due again, as the migration does.
        JooqUtil.context(connProvider, context -> context.execute(
                "INSERT IGNORE INTO upgrade_task (name) VALUES ('stroomql-fix')"));

        assertThat(upgradeTasks.isDue("stroomql-fix")).isTrue();
        assertThat(upgradeTasks.isDue("never-noted")).isFalse();

        upgradeTasks.done("stroomql-fix");

        assertThat(upgradeTasks.isDue("stroomql-fix")).isFalse();
        // Done twice is the same as once.
        upgradeTasks.done("stroomql-fix");
        final int rows = JooqUtil.contextResult(connProvider, context ->
                context.fetchCount(DSL.table(DSL.name("upgrade_task"))));
        assertThat(rows).isZero();
    }
}
