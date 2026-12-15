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

package stroom.cache.api;

import stroom.util.shared.PropertyPath;
import stroom.util.shared.cache.CacheInfo;

import java.util.Collection;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.BiConsumer;
import java.util.function.BiFunction;
import java.util.function.BiPredicate;
import java.util.function.Consumer;
import java.util.function.Function;

/**
 * A simple cache that must be manually loaded with {@link StroomCache#put(Object, Object)}
 * or {@link StroomCache#get(Object, Function)} calls.
 */
public interface StroomCache<K, V> {

    /**
     * @return The name of the cache instance.
     */
    String name();

    /**
     * @return The base property path for configuring this cache.
     */
    PropertyPath getBasePropertyPath();

    /**
     * Gets a value from the cache or returns null if it is not present in the cache.
     *
     * @return The cached value or null if not found in the cache.
     */
    V get(K key);

    /**
     * Gets a value from the cache or returns an empty {@link Optional} if it is not present
     * in the cache.
     *
     * @return The cached value or an empty {@link Optional} if not found in the cache.
     */
    Optional<V> getIfPresent(K key);

    /**
     * If key is present in the map, then the cached value for that key will
     * be passed to the valueConsumer.
     * A no-op if valueConsumer
     */
    default void ifPresent(final K key, final Consumer<V> valueConsumer) {
        if (valueConsumer != null) {
            getIfPresent(key)
                    .ifPresent(valueConsumer);
        }
    }

    /**
     * Gets a value from the cache. If key is not found in the cache then valueProvider
     * will be used to provide a value for that key, that if not null, will be
     * entered into the cache. valueProvider must not modify other cache entries.
     */
    V get(K key, Function<K, V> valueProvider);

    /**
     * Puts a new entry into the cache or overwrites an existing one.
     */
    void put(K key, V value);

    /**
     * Equivalent to {@link Map#compute(Object, BiFunction)}.
     * A thread safe way to atomically operate on the value for a key, e.g. to mutate the contents
     * of a cached value.
     *
     * @param key               The key to operate on.
     * @param remappingFunction The key and value for the current entry will be passed to this function.
     *                          If the key is not in the cache, a null value will be passed.
     *                          The function should return the new value, or null to remove it from the cache.
     * @return The new value associated with the specified key, or null if none.
     */
    V compute(K key, BiFunction<K, V, V> remappingFunction);

    /**
     * Atomically removes the entry for {@code key} and returns its previous value, if any. The read and
     * removal happen as a single atomic operation (via {@link #compute(Object, BiFunction)}), so two
     * concurrent callers cannot both retrieve the same value - useful for single-use entries such as
     * authorization codes, nonces or one-time tokens.
     *
     * @param key The key to remove.
     * @return The value that was removed, or empty if there was none.
     */
    default Optional<V> getAndRemove(final K key) {
        final AtomicReference<V> removed = new AtomicReference<>();
        compute(key, (k, existing) -> {
            removed.set(existing);
            return null;
        });
        return Optional.ofNullable(removed.get());
    }

    /**
     * Returns true if key exists in the cache. Any load function present on the cache
     * will NOT be called.
     */
    boolean containsKey(K key);

    /**
     * @return A read-only view of the keys in the cache.
     * Changes to the items in the set will change the values in the cache.
     */
    Set<K> keySet();

    /**
     * @return A read-only view of the values in the cache.
     * Changes to the items in the collection will change the values in the cache.
     */
    Collection<V> values();

    /**
     * @return A read-only view of the entries in the cache.
     * Changes to the items in the map will change the values in the cache.
     */
    Map<K, V> asMap();

    /**
     * Perform work on each item in the cache. The order in which entries are consumed is not
     * defined.
     */
    void forEach(BiConsumer<K, V> entryConsumer);

    /**
     * Invalidates the entry for the passed key
     */
    void invalidate(K key);

    /**
     * Invalidates all entries that match entryPredicate
     */
    void invalidateEntries(BiPredicate<K, V> entryPredicate);

    /**
     * Removes the entry for the passed key
     */
    void remove(K key);

    /// Removes the entry for the key only if it is currently mapped to the value (compared with `equals`).
    /// Unlike {@link #compute(Object, BiFunction)}, a non-matching entry is left untouched, so its expiry
    /// times are not reset.
    ///
    /// @param key   The key to remove.
    /// @param value The value the key must be mapped to for it to be removed.
    /// @return True if the entry was removed.
    boolean remove(K key, V value);

    /**
     * Triggers the removal of entries that are deemed expired by the expiry settings.
     */
    void evictExpiredElements();

    /**
     * @return The number of entries currently held in the cache.
     */
    long size();

    /**
     * Clear the cache of all entries and rebuild from current config. Used when you
     * need to change the expiry or size limit for the cache. The rebuild will happen
     * under a write-lock. All cache stats will be reset.
     */
    void rebuild();

    /**
     * Clear the cache of all entries.
     */
    void clear();

    /**
     * @return The cache configuration settings and usage statistics.
     */
    CacheInfo getCacheInfo();
}
