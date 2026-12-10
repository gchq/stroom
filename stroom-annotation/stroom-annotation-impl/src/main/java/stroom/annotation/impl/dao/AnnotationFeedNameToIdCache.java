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

package stroom.annotation.impl.dao;

import stroom.annotation.impl.AnnotationConfig;
import stroom.annotation.impl.db.jooq.tables.Annotation;
import stroom.cache.api.CacheManager;
import stroom.cache.api.StroomCache;
import stroom.util.shared.Clearable;
import stroom.util.shared.NullSafe;
import stroom.util.string.PatternUtil;

import jakarta.inject.Inject;
import jakarta.inject.Provider;
import jakarta.inject.Singleton;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

/**
 * Cache for mapping annotation feed names to ids.
 * <p>
 * This cache uses async execution to avoid thread-local connection conflicts
 * when accessed from within existing database transaction contexts.
 */
@Singleton
class AnnotationFeedNameToIdCache implements Clearable {

    private static final String CACHE_NAME = "Annotation Feed Name To Id Cache";

    private final StroomCache<String, Optional<Integer>> cache;
    private final AnnotationFeedDao annotationFeedDao;

    @Inject
    AnnotationFeedNameToIdCache(final AnnotationFeedDao annotationFeedDao,
                                final CacheManager cacheManager,
                                final Provider<AnnotationConfig> annotationConfigProvider) {
        this.annotationFeedDao = annotationFeedDao;
        cache = cacheManager.create(
                CACHE_NAME,
                () -> annotationConfigProvider.get().getAnnotationFeedCache());
    }

    public Integer getOrCreateId(final String name) {
        if (name == null) {
            return null;
        }

        final Optional<Integer> optional = cache.get(name, k -> Optional.of(loadOrCreate(k)));
        if (optional.isPresent()) {
            return optional.get();
        }

        // If the cache gave us an empty optional then the cache must have already been asked for an id without allowing
        // create. Assuming this is the case then invalidate the cache and create.
        final int id = loadOrCreate(name);
        cache.invalidate(name);
        return id;
    }

    /// Finds the feeds of some names, which may have wildcards, each with its id, for a typed term, which keeps only
    /// the names that are exactly its values.
    ///
    /// @param wildCardedNames The names.
    /// @return Each name found, with its id.
    public List<Map.Entry<String, Integer>> findNamed(final List<String> wildCardedNames) {
        return annotationFeedDao.findNamed(wildCardedNames);
    }

    public List<Integer> getIds(final List<String> wildCardedTypeNames) {
        if (NullSafe.isEmptyCollection(wildCardedTypeNames)) {
            return Collections.emptyList();
        }
        return find(wildCardedTypeNames);
    }

    private List<Integer> find(final List<String> wildCardedNames) {
        if (NullSafe.isEmptyCollection(wildCardedNames)) {
            return Collections.emptyList();
        }

        final Set<Integer> ids = new HashSet<>(wildCardedNames.size());
        final List<String> namesNotInCache = new ArrayList<>(wildCardedNames.size());
        for (final String name : wildCardedNames) {
            if (!NullSafe.isBlankString(name)) {
                // We can't cache wildcard names as we don't know what they will match in the DB.
                if (PatternUtil.containsWildCards(name)) {
                    namesNotInCache.add(name);
                } else {
                    final Optional<Integer> optional = getId(name);
                    optional.ifPresent(ids::add);
                }
            }
        }

        ids.addAll(annotationFeedDao.fetchWithWildCards(namesNotInCache));
        return ids.stream().toList();
    }

    public Optional<Integer> getId(final String name) {
        if (name == null) {
            return Optional.empty();
        }
        return cache.get(name, this::load);
    }

    /**
     * Load feed name from database asynchronously to avoid connection conflicts.
     */
    private Optional<Integer> load(final String name) {
        return annotationFeedDao.async(() ->
                annotationFeedDao.fetchByName(name));
    }

    /**
     * Load or create feed name from database asynchronously to avoid connection conflicts.
     */
    private int loadOrCreate(final String name) {
        // Try and get the existing id from the DB or else create one.
        return annotationFeedDao.async(() ->
                annotationFeedDao.fetchByName(name).orElse(annotationFeedDao.create(name)));
    }

    @Override
    public void clear() {
        cache.clear();
    }
}
