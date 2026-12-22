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

package stroom.ai.impl.tools.fielddoc;

import stroom.ai.impl.tools.generation.FieldMapping;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.function.Predicate;

/// What the build records of why fields are mapped as they are, for the Mapping reason column of the Events
/// documentation's field tables ([EventFieldDocs]). Only what the build already records: a row nothing here speaks for
/// has an empty cell.
///
/// @param keptAsData   By TypeId, the source fields the event type keeps as Data, each with why (the catalogue's
///                     `kept_as_data`).
/// @param placed       By TypeId, the paths below the action element (or from `EventSource/`) of placements applied
///                     for the agent, each with the reason said of them (where the placement came from).
/// @param descriptions By TypeId, the description of each event type confirmed with the event types.
/// @param chosen       What the user chose of the translation, each said in the rows it applies to.
/// @param shown        Whether the field tables have the Mapping reason column at all: not in a result the agent
///                     reads, which says nothing it needs.
public record MappingReasons(Map<String, Map<String, String>> keptAsData,
                             Map<String, Map<String, String>> placed,
                             Map<String, String> descriptions,
                             List<Chosen> chosen,
                             boolean shown) {

    /// No reasons recorded: every Mapping reason cell empty.
    public static final MappingReasons NONE = new MappingReasons(Map.of(), Map.of(), Map.of(), List.of());
    /// No Mapping reason column: the field tables as the agent reads them.
    public static final MappingReasons OMITTED = new MappingReasons(Map.of(), Map.of(), Map.of(), List.of(), false);

    /// Copies each, null read as none.
    public MappingReasons {
        keptAsData = copied(keptAsData);
        placed = copied(placed);
        descriptions = Collections.unmodifiableMap(new LinkedHashMap<>(Objects.requireNonNullElse(descriptions,
                Map.of())));
        chosen = List.copyOf(Objects.requireNonNullElse(chosen, List.of()));
    }

    /// Reasons shown in the Mapping reason column.
    ///
    /// @param keptAsData   By TypeId, the source fields the event type keeps as Data, each with why.
    /// @param placed       By TypeId, the paths of placements applied for the agent, each with where it came from.
    /// @param descriptions By TypeId, the description of each event type confirmed with the event types.
    /// @param chosen       What the user chose of the translation.
    public MappingReasons(final Map<String, Map<String, String>> keptAsData,
                          final Map<String, Map<String, String>> placed,
                          final Map<String, String> descriptions,
                          final List<Chosen> chosen) {
        this(keptAsData, placed, descriptions, chosen, true);
    }

    // A map of maps copied, unmodifiable, in order.
    private static Map<String, Map<String, String>> copied(final Map<String, Map<String, String>> given) {
        final Map<String, Map<String, String>> out = new LinkedHashMap<>();
        Objects.requireNonNullElse(given, Map.<String, Map<String, String>>of()).forEach((key, value) ->
                out.put(key, Collections.unmodifiableMap(new LinkedHashMap<>(Objects.requireNonNullElse(value,
                        Map.of())))));
        return Collections.unmodifiableMap(out);
    }


    // --------------------------------------------------------------------------------


    /// A choice of the user's, said in the rows of the entries it applies to.
    ///
    /// @param path    The path below Event of the rows it applies to (e.g. `EventTime/TimeCreated`), or null for any.
    /// @param applies Whether it applies to an entry at that path (e.g. one read in the zone the user chose).
    /// @param reason  What the row says, a plain sentence.
    public record Chosen(String path, Predicate<FieldMapping> applies, String reason) {

        /// @param path  A row's path below Event, without a Data's Name.
        /// @param entry The row's entry, or null.
        /// @return True if it applies to the row.
        public boolean appliesTo(final String path, final FieldMapping entry) {
            return entry != null && (this.path == null || this.path.equals(path)) && applies.test(entry);
        }
    }
}
