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

package stroom.mcp.impl.tools;

import jakarta.inject.Singleton;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.LongSupplier;
import java.util.function.Supplier;
import java.util.function.ToLongFunction;

/// The scope's records as `catalogue_event_types` derives them from the sample streams ([CatalogueReading]), kept a
/// while for the calls after (decided by the user 2026-12-03; seen in a PEGA chat: each re-send of the same proposals
/// over five 1 MB streams took some 9 seconds, nearly all of it reading the same records again). A reading is kept
/// by everything it is derived from: the build, the texts read (their names and characters, so a stream read again
/// with other limits, or a changed one, is read afresh), the Data Splitter, the source, the column names, the cut
/// length and the reading; a call that reads the same texts so pays only for its check.
///
/// What is kept is bounded by the characters of the texts the readings were derived from ([#MOST_CHARACTERS]), the
/// least recently used dropped first, and each is dropped [#KEPT_MS] after it was last used. A reading whose texts
/// alone are past the bound is never kept.
@Singleton
class CatalogueReadings {

    /// The most characters of sample text whose readings are kept, all builds together: a reading's derived records
    /// take several times its text's memory, so this is well below what the stream reader keeps of the texts.
    static final long MOST_CHARACTERS = 12_000_000L;
    /// How long a reading is kept after it was last used, in milliseconds.
    static final long KEPT_MS = 900_000L;

    private final LongSupplier clock;
    private final long mostCharacters;
    // Least recently used first.
    private final Map<List<Object>, Kept> kept = new LinkedHashMap<>(16, 0.75f, true);

    CatalogueReadings() {
        this(System::currentTimeMillis, MOST_CHARACTERS);
    }

    /// As the injected constructor, with the clock and bound given, for tests.
    ///
    /// @param clock          The time now, in milliseconds.
    /// @param mostCharacters The most characters of sample text whose readings are kept.
    CatalogueReadings(final LongSupplier clock, final long mostCharacters) {
        this.clock = clock;
        this.mostCharacters = mostCharacters;
    }

    /// The reading kept for a key, else the one derived now, kept where it may be.
    ///
    /// @param key        Everything the reading is derived from (the texts among them).
    /// @param characters The characters of the texts it is derived from.
    /// @param derive     Derives the reading.
    /// @param <T>        The reading's type.
    /// @return The reading.
    <T> T reading(final List<Object> key, final long characters, final Supplier<T> derive) {
        return reading(key, derive, derived -> characters);
    }

    /// The reading kept for a key, else the one derived now, kept where it may be: as
    /// [#reading(List, long, Supplier)], where what the reading is derived from (and so its characters) is known
    /// only once it is derived, so a key made before anything is read lets a call that finds its reading kept skip
    /// the reading altogether.
    ///
    /// @param key        Everything that decides the reading.
    /// @param derive     Derives the reading.
    /// @param characters The characters of the texts a reading was derived from; more than the bound for one never
    ///                   to be kept.
    /// @param <T>        The reading's type.
    /// @return The reading.
    @SuppressWarnings("unchecked")
    <T> T reading(final List<Object> key, final Supplier<T> derive, final ToLongFunction<T> characters) {
        final long now = clock.getAsLong();
        synchronized (kept) {
            kept.values().removeIf(one -> now - one.at() > KEPT_MS);
            final Kept found = kept.get(key);
            if (found != null) {
                kept.put(key, new Kept(now, found.value(), found.characters()));
                return (T) found.value();
            }
        }
        final T derived = derive.get();
        final long size = characters.applyAsLong(derived);
        if (size > mostCharacters) {
            return derived;
        }
        synchronized (kept) {
            long held = kept.values().stream().mapToLong(Kept::characters).sum();
            final List<List<Object>> oldest = new ArrayList<>(kept.keySet());
            for (int i = 0; i < oldest.size() && held + size > mostCharacters; i++) {
                held -= kept.remove(oldest.get(i)).characters();
            }
            kept.put(key, new Kept(now, derived, size));
        }
        return derived;
    }

    /// @return How many readings are kept.
    int size() {
        synchronized (kept) {
            return kept.size();
        }
    }


    // --------------------------------------------------------------------------------


    // A reading kept: when it was last used, and the characters of the texts it was derived from.
    private record Kept(long at, Object value, long characters) {

    }
}
