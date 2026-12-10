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

package stroom.ai.impl.tools.query;

import stroom.config.global.api.GlobalConfigReader;
import stroom.config.global.shared.ConfigProperty;
import stroom.security.api.SecurityContext;
import stroom.util.logging.LambdaLogger;
import stroom.util.logging.LambdaLoggerFactory;
import stroom.util.logging.LogUtil;
import stroom.util.shared.PropertyPath;

import jakarta.inject.Inject;
import jakarta.inject.Provider;

import java.util.Optional;
import java.util.OptionalInt;

/// Stroom's own search settings that bound what a StroomQL query can give, read as Stroom has them (this node's
/// YAML, then the database's override, then the default), so the tools state Stroom's real limits.
public class StroomSearchSettings {

    private static final LambdaLogger LOGGER = LambdaLoggerFactory.getLogger(StroomSearchSettings.class);

    /// The most clauses a search of a Lucene index may have.
    static final PropertyPath MAX_BOOLEAN_CLAUSE_COUNT =
            PropertyPath.fromPathString("stroom.search.maxBooleanClauseCount");
    /// The most rows Stroom gives of a sorted result (each level of grouping).
    static final PropertyPath MAX_SORTED_ITEMS =
            PropertyPath.fromPathString("stroom.search.resultStore.maxSortedItems");

    private final Provider<GlobalConfigReader> globalConfigReaderProvider;
    private final SecurityContext securityContext;

    @Inject
    StroomSearchSettings(final Provider<GlobalConfigReader> globalConfigReaderProvider,
                         final SecurityContext securityContext) {
        this.globalConfigReaderProvider = globalConfigReaderProvider;
        this.securityContext = securityContext;
    }

    /// @return `stroom.search.maxBooleanClauseCount`, or empty if it can't be read.
    public OptionalInt maxBooleanClauseCount() {
        return intValue(MAX_BOOLEAN_CLAUSE_COUNT);
    }

    /// @return `stroom.search.resultStore.maxSortedItems`, or empty if it can't be read.
    public OptionalInt maxSortedItems() {
        return intValue(MAX_SORTED_ITEMS);
    }

    // A whole-number property, or empty if it can't be read. Reading properties needs Manage Properties, but these
    // say only how large a search may be.
    private OptionalInt intValue(final PropertyPath path) {
        try {
            final Optional<String> value = securityContext.asProcessingUserResult(() ->
                    globalConfigReaderProvider.get().fetch(path).flatMap(ConfigProperty::getEffectiveValue));
            return value.isPresent()
                    ? OptionalInt.of(Integer.parseInt(value.get().strip()))
                    : OptionalInt.empty();
        } catch (final RuntimeException e) {
            LOGGER.debug(() -> LogUtil.message("Unable to read {}: {}", path, e.getMessage()), e);
            return OptionalInt.empty();
        }
    }
}
