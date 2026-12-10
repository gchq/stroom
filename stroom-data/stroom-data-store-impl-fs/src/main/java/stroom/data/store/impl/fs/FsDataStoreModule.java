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

package stroom.data.store.impl.fs;

import stroom.aws.s3.client.S3ClientKeyService;
import stroom.data.store.api.AttributeMapFactory;
import stroom.data.store.api.FsVolumeGroupService;
import stroom.data.store.api.FsVolumeStates;
import stroom.data.store.api.S3VolumeService;
import stroom.data.store.api.Store;
import stroom.data.store.impl.DataVolumeService;
import stroom.data.store.impl.fs.s3v1.S3ReadOnlyStreamStore;
import stroom.data.store.impl.fs.s3v1.S3StreamStore;
import stroom.data.store.impl.fs.s3v2.S3ZstdStreamStore;
import stroom.data.store.impl.fs.shared.FsVolume;
import stroom.data.store.impl.fs.shared.FsVolumeType;
import stroom.data.store.impl.fs.standard.EchoServlet;
import stroom.event.logging.api.ObjectInfoProviderBinder;
import stroom.lifecycle.api.LifecycleBinder;
import stroom.util.RunnableWrapper;
import stroom.util.guice.GuiceUtil;
import stroom.util.guice.HasSystemInfoBinder;
import stroom.util.guice.RestResourcesBinder;
import stroom.util.guice.ServletBinder;
import stroom.util.shared.Clearable;

import com.google.inject.AbstractModule;
import jakarta.inject.Inject;

public class FsDataStoreModule extends AbstractModule {

    @Override
    protected void configure() {
        bind(Store.class).to(StoreImpl.class);
        bind(AttributeMapFactory.class).to(StoreImpl.class);
        bind(FsVolumeGroupService.class).to(FsVolumeGroupServiceImpl.class);
        bind(FsVolumeService.class).to(FsVolumeServiceImpl.class);
        bind(FsVolumeStates.class).to(FsVolumeStatesImpl.class);
        bind(S3VolumeService.class).to(FsVolumeServiceImpl.class);
        bind(S3ClientKeyService.class).to(FsVolumeServiceImpl.class);
        bind(DataVolumeService.class).to(DataVolumeServiceImpl.class);

        GuiceUtil.buildMapBinder(binder(), FsVolumeType.class, StreamStore.class)
                .addBinding(FsVolumeType.STANDARD, FsStreamStore.class)
                .addBinding(FsVolumeType.S3_V1, S3StreamStore.class)
                .addBinding(FsVolumeType.S3_V1_READ_ONLY, S3ReadOnlyStreamStore.class)
                .addBinding(FsVolumeType.S3_V2, S3ZstdStreamStore.class);

        GuiceUtil.buildMultiBinder(binder(), Clearable.class)
                .addBinding(FsVolumeServiceImpl.class)
                .addBinding(FsVolumeGroupServiceImpl.class);

        RestResourcesBinder.create(binder())
                .bind(FsVolumeResourceImpl.class)
                .bind(FsVolumeGroupResourceImpl.class);

        ObjectInfoProviderBinder.create(binder())
                .bind(FsVolume.class, FsVolumeObjectInfoProvider.class);

        ServletBinder.create(binder())
                .bind(EchoServlet.class);

        HasSystemInfoBinder.create(binder())
                .bind(FsVolumeServiceImpl.class);

        LifecycleBinder.create(binder())
                .bindStartupTaskTo(S3VolumeStartupCheck.class);

        // Low priority so we don't remove any temp files while other tasks are still using them.
        LifecycleBinder.create(binder())
                .bindShutdownTaskTo(S3StreamStoreShutdown.class, 1)
                .bindShutdownTaskTo(FsStreamStoreShutdown.class, 1);
    }

    @Override
    public boolean equals(final Object o) {
        if (this == o) {
            return true;
        }
        return o != null && getClass() == o.getClass();
    }

    @Override
    public int hashCode() {
        return 0;
    }


    // --------------------------------------------------------------------------------


    private static class S3StreamStoreShutdown extends RunnableWrapper {

        @Inject
        public S3StreamStoreShutdown(final S3StreamStore s3StreamStore) {
            super(s3StreamStore::shutdown);
        }
    }


    // --------------------------------------------------------------------------------


    private static class FsStreamStoreShutdown extends RunnableWrapper {

        @Inject
        public FsStreamStoreShutdown(final FsStreamStore fsStreamStore) {
            super(fsStreamStore::shutdown);
        }
    }

}
