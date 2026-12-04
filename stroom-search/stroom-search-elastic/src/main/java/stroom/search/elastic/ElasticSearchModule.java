/*
 * Copyright 2020 Crown Copyright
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

package stroom.search.elastic;

import stroom.ai.api.ElasticAggregatePages;
import stroom.ai.api.ElasticClusterTests;
import stroom.ai.api.ElasticDocumentPages;
import stroom.ai.api.ElasticEql;
import stroom.ai.api.ElasticEsql;
import stroom.ai.api.ElasticIgnoredFields;
import stroom.ai.api.ElasticIndexPresence;
import stroom.ai.api.ElasticIndexResolver;
import stroom.ai.api.ElasticIndexTemplates;
import stroom.ai.api.ElasticKeyStreams;
import stroom.docstore.api.DocumentStoreBinder;
import stroom.query.api.datasource.DataSourceProvider;
import stroom.query.common.v2.IndexFieldProvider;
import stroom.query.common.v2.SearchProvider;
import stroom.search.elastic.esql.ElasticAggregatePagesService;
import stroom.search.elastic.esql.ElasticDocumentPagesService;
import stroom.search.elastic.esql.ElasticEqlService;
import stroom.search.elastic.esql.ElasticEsqlService;
import stroom.search.elastic.esql.ElasticIgnoredFieldsService;
import stroom.search.elastic.esql.ElasticKeyStreamsService;
import stroom.search.elastic.indexing.ElasticIndexingElementModule;
import stroom.search.elastic.search.ElasticIndexQueryResourceImpl;
import stroom.search.elastic.search.ElasticSearchProvider;
import stroom.search.elastic.shared.ElasticClusterDoc;
import stroom.search.elastic.shared.ElasticIndexDoc;
import stroom.search.elastic.suggest.ElasticSuggestionsQueryHandler;
import stroom.search.elastic.suggest.ElasticSuggestionsQueryHandlerImpl;
import stroom.search.elastic.template.AiElasticIndexPresence;
import stroom.search.elastic.template.AiElasticIndexResolver;
import stroom.search.elastic.template.AiElasticIndexTemplates;
import stroom.search.elastic.template.ElasticIndexTemplatesResourceImpl;
import stroom.suggestions.api.SuggestionsServiceBinder;
import stroom.util.entityevent.EntityEvent;
import stroom.util.guice.GuiceUtil;
import stroom.util.guice.RestResourcesBinder;
import stroom.util.shared.Clearable;

import com.google.inject.AbstractModule;

public class ElasticSearchModule extends AbstractModule {

    @Override
    protected void configure() {
        install(new ElasticIndexingElementModule());

        // Services

        bind(ElasticIndexService.class).to(ElasticSearchProvider.class);
        bind(ElasticSuggestionsQueryHandler.class).to(ElasticSuggestionsQueryHandlerImpl.class);

        bind(ElasticIndexTemplates.class).to(AiElasticIndexTemplates.class);
        bind(ElasticClusterTests.class).to(AiElasticClusterTests.class);
        bind(ElasticIndexPresence.class).to(AiElasticIndexPresence.class);
        bind(ElasticIndexResolver.class).to(AiElasticIndexResolver.class);
        bind(ElasticEsql.class).to(ElasticEsqlService.class);
        bind(ElasticEql.class).to(ElasticEqlService.class);
        bind(ElasticKeyStreams.class).to(ElasticKeyStreamsService.class);
        bind(ElasticAggregatePages.class).to(ElasticAggregatePagesService.class);
        bind(ElasticDocumentPages.class).to(ElasticDocumentPagesService.class);
        bind(ElasticIgnoredFields.class).to(ElasticIgnoredFieldsService.class);

        SuggestionsServiceBinder.create(binder())
                .bind(ElasticIndexDoc.TYPE, ElasticSuggestionsQueryHandler.class);

        // Caches

        bind(ElasticIndexCache.class).to(ElasticIndexCacheImpl.class);
        bind(ElasticClientCache.class).to(ElasticClientCacheImpl.class);

        GuiceUtil.buildMultiBinder(binder(), EntityEvent.Handler.class)
                .addBinding(ElasticIndexCacheImpl.class);

        GuiceUtil.buildMultiBinder(binder(), Clearable.class)
                .addBinding(ElasticIndexCacheImpl.class)
                .addBinding(ElasticClientCacheImpl.class);

        // Elastic cluster + Elastic index

        DocumentStoreBinder.create(binder())
                .bind(ElasticClusterDoc.TYPE, ElasticClusterStore.class, ElasticClusterStoreImpl.class)
                .bind(ElasticIndexDoc.TYPE, ElasticIndexStore.class, ElasticIndexStoreImpl.class);

        RestResourcesBinder.create(binder())
                .bind(ElasticClusterResourceImpl.class);

        RestResourcesBinder.create(binder())
                .bind(ElasticIndexResourceImpl.class)
                .bind(ElasticIndexQueryResourceImpl.class)
                .bind(ElasticIndexTemplatesResourceImpl.class);

        GuiceUtil.buildMultiBinder(binder(), DataSourceProvider.class)
                .addBinding(ElasticSearchProvider.class);
        GuiceUtil.buildMultiBinder(binder(), SearchProvider.class)
                .addBinding(ElasticSearchProvider.class);
        GuiceUtil.buildMultiBinder(binder(), IndexFieldProvider.class)
                .addBinding(ElasticSearchProvider.class);
    }
}
