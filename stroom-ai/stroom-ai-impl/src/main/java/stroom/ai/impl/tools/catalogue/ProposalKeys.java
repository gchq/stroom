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

package stroom.ai.impl.tools.catalogue;

import stroom.ai.impl.tools.generation.Condition;
import stroom.ai.impl.tools.validation.CloseMatches;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/// The keys of a catalogue proposal no reader takes (decided by the user 2026-12-07): an event type's, each way's of
/// `recognised_by`, each condition's of its `when`, and each placement's (a `for_each` group's fields too). The
/// readers are lax, so a key misspelt was dropped unsaid: `recognized_by` left the event type with no ways, refused as
/// "recognised_by is empty". Each one is named with the key it most likely meant.
public final class ProposalKeys {

    /// The key a `change` placement removes those at its path by.
    public static final String REMOVE = "remove";

    // Keys an agent writes for something the catalogue keeps otherwise: what to write instead.
    private static final Map<String, String> MEANT = Map.of(
            "data_name", "a field kept as Data goes in kept_as_data: {field: why}",
            "data", "a field kept as Data goes in kept_as_data: {field: why}",
            "data_parent", "a field kept as Data goes in kept_as_data: {field: why}",
            "conditions", "a way's conditions go in when: [{field, equals|contains|matches...}]");
    private static final String RECOGNISED_BY = "recognised_by";
    private static final String WHEN = "when";

    private ProposalKeys() {
        // Static only.
    }

    /// @param proposal A proposal, as given.
    /// @param ownKeys  The keys the proposal itself may have besides an event type's (`op`, an adopt's
    ///                 `from_group`).
    /// @return Each key no reader takes, where it is, with the key it most likely meant; none when there is none.
    public static List<String> unknown(final Map<?, ?> proposal, final List<String> ownKeys) {
        final List<String> out = new ArrayList<>();
        final List<String> topKeys = new ArrayList<>(EventType.KEYS);
        topKeys.addAll(ownKeys);
        check("", proposal, topKeys, out);
        if (proposal.get(RECOGNISED_BY) instanceof final List<?> ways) {
            for (int w = 0; w < ways.size(); w++) {
                if (!(ways.get(w) instanceof final Map<?, ?> way) || Way.isACondition(way)) {
                    // Not a way: the reading says what it would be.
                    continue;
                }
                final String at = RECOGNISED_BY + "." + w;
                check(at + ".", way, Way.KEYS, out);
                if (way.get(WHEN) instanceof final List<?> conditions) {
                    for (int c = 0; c < conditions.size(); c++) {
                        if (conditions.get(c) instanceof final Map<?, ?> condition) {
                            check(at + "." + WHEN + "." + c + ".", condition, Condition.KEYS, out);
                        }
                    }
                }
            }
        }
        final Object placements = proposal.get(EventType.PLACEMENTS);
        final List<?> entries = placements instanceof final List<?> list
                ? list
                : placements instanceof Map<?, ?>
                        ? List.of(placements)
                        : List.of();
        final List<String> placementKeys = new ArrayList<>(Placement.KEYS);
        placementKeys.add(REMOVE);
        for (int p = 0; p < entries.size(); p++) {
            if (!(entries.get(p) instanceof final Map<?, ?> entry)) {
                continue;
            }
            final String at = EventType.PLACEMENTS + "." + p;
            check(at + ".", entry, placementKeys, out);
            if (entry.get(Placement.FIELDS) instanceof final List<?> fields) {
                for (int f = 0; f < fields.size(); f++) {
                    if (fields.get(f) instanceof final Map<?, ?> field) {
                        check(at + "." + Placement.FIELDS + "." + f + ".", field, Placement.KEYS, out);
                    }
                }
            }
        }
        return out;
    }

    // Each key of one object that isn't among those it may have, said with the one it most likely meant.
    private static void check(final String at,
                              final Map<?, ?> object,
                              final List<String> known,
                              final List<String> out) {
        for (final Object key : object.keySet()) {
            final String name = String.valueOf(key);
            if (known.contains(name)) {
                continue;
            }
            out.add(at + name + ": no such key, " + meant(name, known));
        }
    }

    // What a key no reader takes most likely meant: a key the catalogue keeps it in otherwise, else the closest known
    // key by spelling, else the keys there are.
    private static String meant(final String name, final List<String> known) {
        final String instead = MEANT.get(name);
        if (instead != null) {
            return instead;
        }
        final List<String> close = CloseMatches.closeMatches(name, known, 1, CloseMatches.DEFAULT_CUTOFF);
        return close.isEmpty()
                ? "the keys are " + String.join(", ", known)
                : "did you mean " + close.getFirst() + "?";
    }
}
