/*
 * Copyright 2025 Crown Copyright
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

package stroom.credentials.impl.dao;

import stroom.cluster.lock.mock.MockClusterLockModule;
import stroom.collection.mock.MockCollectionModule;
import stroom.credentials.impl.CredentialsModule;
import stroom.credentials.impl.db.CredentialsDbModule;
import stroom.dictionary.mock.MockWordListProviderModule;
import stroom.docstore.mock.MockDocFinderModule;
import stroom.event.logging.mock.MockStroomEventLoggingModule;
import stroom.resource.impl.MockResourceModule;
import stroom.security.api.DocumentPermissionService;
import stroom.security.api.SecurityContext;
import stroom.security.api.UserGroupsService;
import stroom.security.api.UserService;
import stroom.security.mock.MockSecurityContext;
import stroom.test.common.util.db.DbTestModule;
import stroom.util.entityevent.EntityEventBus;
import stroom.util.io.HomeDirProvider;
import stroom.util.io.TempDirProvider;

import com.google.inject.AbstractModule;
import org.mockito.Mockito;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;

public class TestModule extends AbstractModule {

    @Override
    protected void configure() {
        super.configure();
        install(new CredentialsDaoModule());
        install(new MockClusterLockModule());
        install(new CredentialsDbModule());
        install(new CredentialsModule());
        install(new DbTestModule());
        install(new MockCollectionModule());
        install(new MockWordListProviderModule());
        install(new MockResourceModule());
        install(new MockDocFinderModule());
        install(new MockStroomEventLoggingModule());

        bind(SecurityContext.class).to(MockSecurityContext.class);
        bind(DocumentPermissionService.class).to(MockDocumentPermissionService.class);
        bind(UserGroupsService.class).to(MockUserGroupsService.class);
        // Only needed by KeyStoreFileCredentialsBootstrap, which these tests don't run
        bind(UserService.class).toInstance(Mockito.mock(UserService.class));
        bind(EntityEventBus.class).toInstance(EntityEventBus.NO_OP_EVENT_BUS);

        try {
            final Path path = Files.createTempDirectory("stroom");
            bind(HomeDirProvider.class).toInstance(() -> path);
            bind(TempDirProvider.class).toInstance(() -> path);
        } catch (final IOException e) {
            throw new UncheckedIOException(e);
        }
    }
}
