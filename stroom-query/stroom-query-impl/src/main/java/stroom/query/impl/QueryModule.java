/*
 * Copyright 2018 Crown Copyright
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

package stroom.query.impl;

import stroom.docstore.api.DocumentStoreBinder;
import stroom.docstore.api.SavedQueryCheckStore;
import stroom.docstore.api.UpgradeTasks;
import stroom.event.logging.api.ObjectInfoProviderBinder;
import stroom.importexport.api.ImportListener;
import stroom.lifecycle.api.LifecycleBinder;
import stroom.query.api.datasource.QueryFieldProvider;
import stroom.query.check.SavedQueryContentProvider;
import stroom.query.shared.QueryDoc;
import stroom.util.guice.GuiceUtil;
import stroom.util.guice.HasSystemInfoBinder;
import stroom.util.guice.RestResourcesBinder;

import com.google.inject.AbstractModule;
import com.google.inject.multibindings.OptionalBinder;

public class QueryModule extends AbstractModule {

    @Override
    protected void configure() {
        bind(QueryService.class).to(QueryServiceImpl.class);
        bind(QueryFieldProvider.class).to(QueryServiceImpl.class);

        DocumentStoreBinder.create(binder())
                .bind(QueryDoc.TYPE, QueryStore.class, QueryStoreImpl.class);

        // Provide object info to the logging service.
        ObjectInfoProviderBinder.create(binder())
                .bind(QueryDoc.class, QueryDocObjectInfoProvider.class);

        // The checker of StroomQL, which every module that saves queries, expressions, expression trees or time
        // ranges gives them to.
        GuiceUtil.buildMultiBinder(binder(), SavedQueryContentProvider.class)
                .addBinding(QueryDocContentProvider.class);
        HasSystemInfoBinder.create(binder())
                .bind(StroomQLCheckerSystemInfo.class);
        // The fixes of the checker, made once after an upgrade by the first node to start, where a database keeps
        // the tasks that are due. Below the default priority, so this runs after content packs are imported and the
        // entity event bus and cluster are started, so that other nodes hear of what is saved, and above that of
        // the scheduled jobs, so that no job runs what is still to be fixed.
        OptionalBinder.newOptionalBinder(binder(), UpgradeTasks.class);
        // What the Saved Query Problems screen shows, kept where a database keeps it, and checked again for what
        // is imported.
        OptionalBinder.newOptionalBinder(binder(), SavedQueryCheckStore.class);
        GuiceUtil.buildMultiBinder(binder(), ImportListener.class)
                .addBinding(SavedQueryProblemsImportListener.class);
        LifecycleBinder.create(binder())
                .bindStartupTaskTo(StroomQLFixStartup.class, StroomQLFixStartup.PRIORITY);

        RestResourcesBinder.create(binder())
                .bind(QueryResourceImpl.class)
                .bind(QueryCsvResourceImpl.class)
                .bind(ExpressionResourceImpl.class)
                .bind(ResultStoreResourceImpl.class)
                .bind(QuickFilterResourceImpl.class)
                .bind(SavedQueryProblemsResourceImpl.class);
    }
}
