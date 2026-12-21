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
import stroom.docstore.api.SavedQueryCheckStore.RunningCheck;
import stroom.docstore.impl.db.DocStoreDBPersistenceDbModule;
import stroom.docstore.impl.db.DocStoreDbConnProvider;
import stroom.test.common.util.db.DbTestModule;

import com.google.inject.Guice;
import jakarta.inject.Inject;
import org.jooq.impl.DSL;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class TestSavedQueryCheckStoreImpl {

    @Inject
    private SavedQueryCheckStoreImpl store;
    @Inject
    private DocStoreDbConnProvider connProvider;

    /// Makes the store over the test database, with its row as the migration leaves it.
    @BeforeEach
    void setUp() {
        Guice.createInjector(new DocStoreDBPersistenceDbModule(), new DbTestModule()).injectMembers(this);
        // Another test may have written to it, so it starts as the migration leaves it.
        JooqUtil.context(connProvider, context -> context.execute(
                "UPDATE saved_query_check SET result = NULL, running_user = NULL, running_start_ms = NULL, "
                + "running_info = NULL, running_update_ms = NULL"));
    }

    /// Nothing is kept until a result is written, and each result replaces the last.
    @Test
    void testResultReplaced() {
        assertThat(store.readResult()).isEmpty();

        store.writeResult("{\"first\":true}");
        store.writeResult("{\"second\":true}");

        assertThat(store.readResult()).hasValue("{\"second\":true}");
        assertThat(rowCount()).isOne();
    }

    /// What is running is kept apart from the result, and clearing it leaves the result.
    @Test
    void testRunningKeptApartFromResult() {
        store.writeResult("{}");
        assertThat(store.readRunning()).isEmpty();

        store.writeRunning(new RunningCheck("admin", 1_000L, "Checking", 2_000L));
        store.writeRunning(new RunningCheck("admin", 1_000L, "Checking dashboards", 3_000L));

        assertThat(store.readRunning()).hasValue(new RunningCheck("admin", 1_000L, "Checking dashboards", 3_000L));
        store.clearRunning();
        assertThat(store.readRunning()).isEmpty();
        assertThat(store.readResult()).hasValue("{}");
    }

    /// Text too long for its column is cut to fit rather than refused.
    @Test
    void testLongInfoCut() {
        store.writeRunning(new RunningCheck("admin", 1L, "x".repeat(1_500), 1L));

        assertThat(store.readRunning()).hasValueSatisfying(running ->
                assertThat(running.info()).hasSize(1_000));
    }

    /// The row is added again if it has been deleted.
    @Test
    void testRowAddedIfDeleted() {
        JooqUtil.context(connProvider, context -> context.deleteFrom(DSL.table(DSL.name("saved_query_check")))
                .execute());

        store.writeResult("{}");

        assertThat(store.readResult()).hasValue("{}");
        assertThat(rowCount()).isOne();
    }

    private int rowCount() {
        return JooqUtil.contextResult(connProvider, context ->
                context.fetchCount(DSL.table(DSL.name("saved_query_check"))));
    }
}
