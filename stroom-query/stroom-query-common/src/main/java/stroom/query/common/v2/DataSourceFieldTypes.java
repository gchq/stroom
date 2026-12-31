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

package stroom.query.common.v2;

import stroom.docref.DocRef;
import stroom.query.api.datasource.FindFieldCriteria;
import stroom.query.api.datasource.QueryField;
import stroom.query.language.functions.FieldIndex;
import stroom.util.logging.LambdaLogger;
import stroom.util.logging.LambdaLoggerFactory;
import stroom.util.logging.LogUtil;
import stroom.util.shared.NullSafe;
import stroom.util.shared.PageRequest;
import stroom.util.shared.ResultPage;

import jakarta.inject.Inject;
import jakarta.inject.Provider;
import jakarta.inject.Singleton;

import java.time.Duration;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.LongSupplier;

/// Gives the fields that a data source declares, with their types, so that the expressions of a search are checked
/// against them when they are compiled. The fields of each data source are kept for a short time, so that a search
/// that is run often, as by a dashboard that refreshes, doesn't ask a source such as Elasticsearch each time, and a
/// change to a source's fields is seen within that time.
@Singleton
public class DataSourceFieldTypes {

    private static final LambdaLogger LOGGER = LambdaLoggerFactory.getLogger(DataSourceFieldTypes.class);

    /// How long the fields of a data source are kept.
    static final Duration KEEP_FOR = Duration.ofMinutes(1);

    private final Provider<DataSourceProviderRegistry> dataSourceProviderRegistryProvider;
    private final LongSupplier nanoClock;
    private final Map<DocRef, Kept> kept = new ConcurrentHashMap<>();

    @Inject
    public DataSourceFieldTypes(final Provider<DataSourceProviderRegistry> dataSourceProviderRegistryProvider) {
        this(dataSourceProviderRegistryProvider, System::nanoTime);
    }

    DataSourceFieldTypes(final Provider<DataSourceProviderRegistry> dataSourceProviderRegistryProvider,
                         final LongSupplier nanoClock) {
        this.dataSourceProviderRegistryProvider = dataSourceProviderRegistryProvider;
        this.nanoClock = nanoClock;
    }

    /// Gives the fields that a data source declares.
    ///
    /// @param dataSourceRef The data source, or `null`.
    /// @return The fields, or none if there is no data source or its fields can't be found, as for a data source
    ///         whose fields depend on its query, so that its expressions are checked only when the query runs.
    public List<QueryField> fieldsOf(final DocRef dataSourceRef) {
        if (dataSourceRef == null) {
            return List.of();
        }
        final long now = nanoClock.getAsLong();
        final Kept current = kept.get(dataSourceRef);
        if (current != null && now - current.foundAtNanos() < KEEP_FOR.toNanos()) {
            return current.fields();
        }
        final List<QueryField> fields = find(dataSourceRef);
        // Those kept too long are dropped as others are found, so that deleted data sources aren't kept.
        kept.values().removeIf(old -> now - old.foundAtNanos() >= KEEP_FOR.toNanos());
        kept.put(dataSourceRef, new Kept(fields, now));
        return fields;
    }

    /// Gives a field index that knows the types of the fields that a data source declares.
    ///
    /// @param dataSourceRef The data source, or `null` for one that knows no types.
    /// @return The field index.
    public FieldIndex fieldIndexOf(final DocRef dataSourceRef) {
        final FieldIndex fieldIndex = new FieldIndex();
        fieldIndex.setFieldTypes(fieldsOf(dataSourceRef));
        return fieldIndex;
    }

    private List<QueryField> find(final DocRef dataSourceRef) {
        try {
            final ResultPage<QueryField> fields = dataSourceProviderRegistryProvider.get().getFieldInfo(
                    new FindFieldCriteria(PageRequest.unlimited(), null, dataSourceRef));
            return Collections.unmodifiableList(new ArrayList<>(
                    NullSafe.getOrElse(fields, ResultPage::getValues, List.of())));
        } catch (final RuntimeException e) {
            LOGGER.debug(() -> LogUtil.message("Can't find the fields of {}: {}", dataSourceRef, e.getMessage()), e);
            return List.of();
        }
    }

    private record Kept(List<QueryField> fields, long foundAtNanos) {

    }
}
