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

import stroom.ai.impl.tools.JsonValues;
import stroom.ai.impl.tools.catalogue.Catalogue;
import stroom.ai.impl.tools.catalogue.CatalogueCheckResult;
import stroom.ai.impl.tools.catalogue.EventType;
import stroom.ai.impl.tools.catalogue.Placement;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/// The Data fields the agent neither placed nor kept as Data with why, as the latest check of each event type found
/// them (kept in the confirmation's marks as `data_unaccounted`, by TypeId): not put to the user in the chat, but
/// listed in the Events documentation under their event types as kept as Data with no reason given. Those placed or
/// kept as Data with why by the time the documentation is written are left out, as are those listed as suggested, not
/// applied ([DoubtedPlacements]).
final class UnaccountedData {

    /// The key of the confirmation's marks holding them.
    static final String KEY = "data_unaccounted";

    private UnaccountedData() {
        // Static only.
    }

    /// @param confirming The confirmation's marks.
    /// @param check      The catalogue's check, or null.
    /// @return The marks with each event type the check typed holding the fields it left to account for (by name, the
    ///         fill and example cut); an event type with none taken out, those the check didn't type kept as they were.
    static Map<String, Object> withChecked(final Map<String, Object> confirming, final CatalogueCheckResult check) {
        if (check == null || check.typing() == null || check.typing().isEmpty()) {
            return confirming;
        }
        final Map<String, Object> byType = new LinkedHashMap<>(JsonValues.mapOrEmpty(confirming.get(KEY)));
        check.typing().forEach((typeId, typing) -> {
            final List<String> fields = typing == null || typing.toAccount() == null
                    ? List.of()
                    : typing.toAccount().data().stream().map(UnaccountedData::fieldOfLine).toList();
            if (fields.isEmpty()) {
                byType.remove(typeId);
            } else {
                byType.put(typeId, fields);
            }
        });
        final Map<String, Object> out = new LinkedHashMap<>(confirming);
        if (byType.isEmpty()) {
            out.remove(KEY);
        } else {
            out.put(KEY, byType);
        }
        return out;
    }

    /// @param confirming The confirmation's marks.
    /// @param catalogue  The catalogue as it stands.
    /// @return By TypeId, the fields the documentation lists under the event type as kept as Data with no reason
    ///         given: those of event types in the catalogue (a drop rule aside) that neither place them nor keep them
    ///         as Data with why, and that aren't listed as suggested, not applied.
    static Map<String, List<String>> byType(final Map<String, Object> confirming, final Catalogue catalogue) {
        if (catalogue == null) {
            return Map.of();
        }
        final Map<String, Set<String>> suggested = DoubtedPlacements.notAppliedFieldsByType(confirming, catalogue);
        final Map<String, List<String>> out = new LinkedHashMap<>();
        JsonValues.mapOrEmpty(confirming.get(KEY)).forEach((typeId, fields) -> {
            final EventType type = catalogue.eventType(typeId);
            if (type == null || type.drop()) {
                return;
            }
            final List<String> open = new ArrayList<>();
            for (final String field : JsonValues.strings(fields)) {
                if (!accountedFor(type, field)
                    && !suggested.getOrDefault(typeId, Set.of()).contains(field)
                    && !open.contains(field)) {
                    open.add(field);
                }
            }
            if (!open.isEmpty()) {
                out.put(typeId, List.copyOf(open));
            }
        });
        return out;
    }

    /// @param line A to-account line, e.g. `event.Members (37/37, e.g. '...')`.
    /// @return Its field, e.g. `event.Members`.
    static String fieldOfLine(final String line) {
        final int open = line.indexOf(" (");
        return open < 0
                ? line
                : line.substring(0, open);
    }

    // Whether the event type keeps the field as Data with why, or a placement reads it (as its field, among its
    // inputs, or as the list of its pair or change).
    private static boolean accountedFor(final EventType type, final String field) {
        if (type.keptAsData() != null && type.keptAsData().containsKey(field)) {
            return true;
        }
        for (final Placement placed : type.allPlacements()) {
            if (field.equals(placed.field()) || placed.inputs().contains(field)
                || listOf(placed.pair(), field) || listOf(placed.change(), field)) {
                return true;
            }
        }
        return false;
    }

    // Whether a pair or change reads the list named.
    private static boolean listOf(final Map<String, Object> pairOrChange, final String field) {
        return pairOrChange != null && Objects.equals(pairOrChange.get("list"), field);
    }
}
