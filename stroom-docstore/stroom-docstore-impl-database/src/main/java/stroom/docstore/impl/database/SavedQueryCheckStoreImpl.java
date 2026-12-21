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
import stroom.docstore.api.SavedQueryCheckStore;
import stroom.docstore.impl.db.DocStoreDbConnProvider;

import jakarta.inject.Inject;
import jakarta.inject.Singleton;
import org.jooq.DSLContext;
import org.jooq.Field;
import org.jooq.Record;
import org.jooq.Record4;
import org.jooq.Table;
import org.jooq.impl.DSL;

import java.util.Optional;

/// Keeps the last result of the check of what is saved for StroomQL, and what is running, in the one row of the
/// table `saved_query_check`, which its migration adds. The table is small and has no other use, so is named here
/// rather than generated, as `upgrade_task` is.
@Singleton
public class SavedQueryCheckStoreImpl implements SavedQueryCheckStore {

    private static final Table<Record> SAVED_QUERY_CHECK = DSL.table(DSL.name("saved_query_check"));
    private static final Field<Byte> ID = DSL.field(DSL.name("id"), Byte.class);
    private static final Field<String> RESULT = DSL.field(DSL.name("result"), String.class);
    private static final Field<String> RUNNING_USER = DSL.field(DSL.name("running_user"), String.class);
    private static final Field<Long> RUNNING_START_MS = DSL.field(DSL.name("running_start_ms"), Long.class);
    private static final Field<String> RUNNING_INFO = DSL.field(DSL.name("running_info"), String.class);
    private static final Field<Long> RUNNING_UPDATE_MS = DSL.field(DSL.name("running_update_ms"), Long.class);

    // The one row's id.
    private static final byte ROW = 1;
    // The longest that running_info holds.
    private static final int MAX_INFO_LENGTH = 1000;

    private final DocStoreDbConnProvider docStoreDbConnProvider;

    /// @param docStoreDbConnProvider The database of the document store, which holds the table.
    @Inject
    SavedQueryCheckStoreImpl(final DocStoreDbConnProvider docStoreDbConnProvider) {
        this.docStoreDbConnProvider = docStoreDbConnProvider;
    }

    @Override
    public Optional<String> readResult() {
        return JooqUtil.contextResult(docStoreDbConnProvider, context -> context
                .select(RESULT)
                .from(SAVED_QUERY_CHECK)
                .where(ID.eq(ROW))
                .fetchOptional(RESULT));
    }

    @Override
    public void writeResult(final String result) {
        update(RESULT, result);
    }

    @Override
    public Optional<RunningCheck> readRunning() {
        final Optional<Record4<String, Long, String, Long>> optional = JooqUtil.contextResult(
                docStoreDbConnProvider, context -> context
                        .select(RUNNING_USER, RUNNING_START_MS, RUNNING_INFO, RUNNING_UPDATE_MS)
                        .from(SAVED_QUERY_CHECK)
                        .where(ID.eq(ROW))
                        .and(RUNNING_START_MS.isNotNull())
                        .fetchOptional());
        return optional.map(row -> new RunningCheck(
                row.get(RUNNING_USER),
                row.get(RUNNING_START_MS),
                row.get(RUNNING_INFO),
                row.get(RUNNING_UPDATE_MS)));
    }

    @Override
    public void writeRunning(final RunningCheck running) {
        final String info = running.info() != null && running.info().length() > MAX_INFO_LENGTH
                ? running.info().substring(0, MAX_INFO_LENGTH)
                : running.info();
        JooqUtil.context(docStoreDbConnProvider, context -> {
            ensureRow(context);
            context.update(SAVED_QUERY_CHECK)
                    .set(RUNNING_USER, running.user())
                    .set(RUNNING_START_MS, running.startTimeMs())
                    .set(RUNNING_INFO, info)
                    .set(RUNNING_UPDATE_MS, running.updateTimeMs())
                    .where(ID.eq(ROW))
                    .execute();
        });
    }

    @Override
    public void clearRunning() {
        JooqUtil.context(docStoreDbConnProvider, context -> context
                .update(SAVED_QUERY_CHECK)
                .set(RUNNING_USER, (String) null)
                .set(RUNNING_START_MS, (Long) null)
                .set(RUNNING_INFO, (String) null)
                .set(RUNNING_UPDATE_MS, (Long) null)
                .where(ID.eq(ROW))
                .execute());
    }

    private <T> void update(final Field<T> field, final T value) {
        JooqUtil.context(docStoreDbConnProvider, context -> {
            ensureRow(context);
            context.update(SAVED_QUERY_CHECK)
                    .set(field, value)
                    .where(ID.eq(ROW))
                    .execute();
        });
    }

    // The migration adds the row, but it is added again here if it has been deleted.
    private static void ensureRow(final DSLContext context) {
        context.insertInto(SAVED_QUERY_CHECK, ID)
                .values(ROW)
                .onDuplicateKeyIgnore()
                .execute();
    }
}
