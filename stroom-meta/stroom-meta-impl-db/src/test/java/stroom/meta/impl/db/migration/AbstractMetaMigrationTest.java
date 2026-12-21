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

package stroom.meta.impl.db.migration;

import stroom.db.util.AbstractFlyWayDbModule;
import stroom.meta.impl.db.MetaDbConnProvider;
import stroom.meta.impl.db.MetaDbModule;
import stroom.meta.impl.db.MetaServiceDbConfig;
import stroom.test.common.util.db.AbstractSingleFlywayMigrationTest;

import org.flywaydb.core.api.MigrationVersion;

import java.util.List;
import java.util.Optional;

/// Base for tests of a single `stroom-meta` migration script.
public abstract class AbstractMetaMigrationTest
        extends AbstractSingleFlywayMigrationTest<MetaServiceDbConfig, MetaDbConnProvider> {

    @Override
    protected AbstractFlyWayDbModule<MetaServiceDbConfig, MetaDbConnProvider> getDatasourceModule() {

        return new MetaDbModule() {

            @Override
            protected List<String> getFlyWayLocations() {
                return mergeLocations(super.getFlyWayLocations(), getTestDataMigrationLocation());
            }

            // Only run the migrations up to the one under test.
            @Override
            protected Optional<MigrationVersion> getMigrationTarget() {
                return Optional.ofNullable(getTargetVersion());
            }
        };
    }

    @Override
    protected Class<MetaDbConnProvider> getConnectionProviderType() {
        return MetaDbConnProvider.class;
    }
}
