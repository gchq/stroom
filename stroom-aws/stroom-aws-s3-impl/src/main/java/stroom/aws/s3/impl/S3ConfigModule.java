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

package stroom.aws.s3.impl;

import stroom.aws.s3.shared.S3ConfigDoc;
import stroom.docstore.api.DocumentStoreBinder;
import stroom.lifecycle.api.LifecycleBinder;
import stroom.util.entityevent.EntityEvent;
import stroom.util.guice.GuiceUtil;
import stroom.util.shared.Clearable;

import com.google.inject.AbstractModule;

public class S3ConfigModule extends AbstractModule {

    @Override
    protected void configure() {
        super.configure();

        DocumentStoreBinder.create(binder())
                .bind(S3ConfigDoc.TYPE, S3ConfigStore.class, S3ConfigStoreImpl.class);

        GuiceUtil.buildMultiBinder(binder(), Clearable.class)
                .addBinding(S3ClientConfigCache.class);

        GuiceUtil.buildMultiBinder(binder(), EntityEvent.Handler.class)
                .addBinding(S3ClientConfigCache.class)
                .addBinding(S3ClientCredentialEventHandler.class);

        LifecycleBinder.create(binder())
                .bindStartupTaskTo(S3ConfigStartupCheck.class);
    }
}
