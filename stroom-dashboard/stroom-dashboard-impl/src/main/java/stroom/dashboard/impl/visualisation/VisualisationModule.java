/*
 * Copyright 2016-2025 Crown Copyright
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

package stroom.dashboard.impl.visualisation;

import stroom.docstore.api.DocumentStoreBinder;
import stroom.query.language.VisualisationTokenConsumer;
import stroom.util.entityevent.EntityEvent;
import stroom.util.guice.GuiceUtil;
import stroom.util.guice.RestResourcesBinder;
import stroom.util.guice.ServletBinder;
import stroom.util.shared.Clearable;
import stroom.visualisation.shared.VisualisationDoc;

import com.google.inject.AbstractModule;

public class VisualisationModule extends AbstractModule {

    @Override
    protected void configure() {
        DocumentStoreBinder.create(binder())
                .bind(VisualisationDoc.TYPE, VisualisationStore.class, VisualisationStoreImpl.class);

        bind(VisualisationTokenConsumer.class).to(VisualisationTokenConsumerImpl.class);
        bind(VisualisationDocCache.class).to(VisualisationDocCacheImpl.class);

        RestResourcesBinder.create(binder())
                .bind(VisualisationResourceImpl.class);
        RestResourcesBinder.create(binder())
                .bind(VisualisationAssetResourceImpl.class);

        GuiceUtil.buildMultiBinder(binder(), Clearable.class)
                .addBinding(VisualisationDocCacheImpl.class);

        GuiceUtil.buildMultiBinder(binder(), EntityEvent.Handler.class)
                .addBinding(VisualisationDocCacheImpl.class)
                .addBinding(VisualisationAssetServlet.class);

        ServletBinder.create(binder()).bind(VisualisationAssetServlet.class);
    }
}
