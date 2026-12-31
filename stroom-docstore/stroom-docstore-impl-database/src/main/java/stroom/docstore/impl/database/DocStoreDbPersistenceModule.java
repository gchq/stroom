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

import stroom.docstore.api.DocDependencyProviderBinder;
import stroom.docstore.api.DocDependencyService;
import stroom.docstore.api.SavedQueryCheckStore;
import stroom.docstore.api.UpgradeTasks;
import stroom.docstore.impl.Persistence;
import stroom.job.api.ScheduledJobsBinder;
import stroom.lifecycle.api.LifecycleBinder;
import stroom.util.RunnableWrapper;
import stroom.util.shared.scheduler.CronExpressions;

import com.google.inject.AbstractModule;
import com.google.inject.multibindings.OptionalBinder;
import jakarta.inject.Inject;
import jakarta.inject.Provider;

public class DocStoreDbPersistenceModule extends AbstractModule {

    @Override
    protected void configure() {
        super.configure();

        bind(Persistence.class).to(DBPersistence.class);
        bind(DocDependencyDao.class);
        bind(DocDependencyService.class).to(DocDependencyServiceImpl.class);
        OptionalBinder.newOptionalBinder(binder(), UpgradeTasks.class)
                .setBinding()
                .to(UpgradeTasksImpl.class);
        OptionalBinder.newOptionalBinder(binder(), SavedQueryCheckStore.class)
                .setBinding()
                .to(SavedQueryCheckStoreImpl.class);

        // Make sure the provider set exists even if nothing registers a provider
        DocDependencyProviderBinder.create(binder());
        // Default priority, so this runs after content packs are imported
        LifecycleBinder.create(binder())
                .bindStartupTaskTo(DocDependencyRebuildStartup.class);

        ScheduledJobsBinder.create(binder())
                .bindJobTo(PhysicalDeleteOldDocs.class, builder -> builder
                        .name("Doc Store - Physical Delete")
                        .description("Physically deletes documents that have been soft-deleted " +
                                     "for longer than the configured retention period. " +
                                     "Removes all associated data, audit, and snapshot rows.")
                        .cronSchedule(CronExpressions.EVERY_DAY_AT_MIDNIGHT.getExpression()));
    }


    // --------------------------------------------------------------------------------


    private static class PhysicalDeleteOldDocs extends RunnableWrapper {

        @Inject
        PhysicalDeleteOldDocs(final DBPersistence dbPersistence,
                              final Provider<DocStoreConfig> docStoreConfigProvider) {
            super(() -> dbPersistence.physicalDelete(
                    docStoreConfigProvider.get().getPhysicalDeleteAge().getDuration()));
        }
    }
}
