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
import stroom.docstore.api.UpgradeTasks;
import stroom.docstore.impl.db.DocStoreDbConnProvider;

import jakarta.inject.Inject;
import jakarta.inject.Singleton;
import org.jooq.Field;
import org.jooq.Record;
import org.jooq.Table;
import org.jooq.impl.DSL;

/// The tasks that are due to run once after an upgrade, as rows of the table `upgrade_task`, which a migration adds
/// and the task deletes when it has run. The table has only the name, so is named here rather than generated.
@Singleton
public class UpgradeTasksImpl implements UpgradeTasks {

    private static final Table<Record> UPGRADE_TASK = DSL.table(DSL.name("upgrade_task"));
    private static final Field<String> NAME = DSL.field(DSL.name("name"), String.class);

    private final DocStoreDbConnProvider docStoreDbConnProvider;

    /// @param docStoreDbConnProvider The database of the document store, which holds the table.
    @Inject
    UpgradeTasksImpl(final DocStoreDbConnProvider docStoreDbConnProvider) {
        this.docStoreDbConnProvider = docStoreDbConnProvider;
    }

    @Override
    public boolean isDue(final String name) {
        return JooqUtil.contextResult(docStoreDbConnProvider, context ->
                context.fetchExists(UPGRADE_TASK, NAME.eq(name)));
    }

    @Override
    public void done(final String name) {
        JooqUtil.context(docStoreDbConnProvider, context ->
                context.deleteFrom(UPGRADE_TASK).where(NAME.eq(name)).execute());
    }
}
