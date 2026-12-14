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

package stroom.ai.impl.tools.sample;

import stroom.ai.impl.tools.JsonValues;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;

/// What a survey keeps of a kind of event's fields (decided by the user, 2026-12-14): how many of its records have
/// each field block ([FieldBlocks]), examples chosen to cover every block between them, and, for a block no example
/// has, where one record of it is. Shared by the survey's call ([Shapes]) and its document ([SurveyDoc]), which keep
/// a kind as the same JSON:
///
/// - [#BLOCKS]: block number (as text) to the records of the kind that have it;
/// - `examples`: each `text`, `location` and [#BLOCKS] (the blocks its record has);
/// - [#UNCOVERED]: block number to the location of a record that has it, for blocks no example has.
public final class KindEntries {

    /// A kind's, and an example's, key for its field blocks.
    public static final String BLOCKS = "blocks";
    /// A kind's key for the blocks no example has, each with where a record of it is.
    public static final String UNCOVERED = "uncovered";
    /// The most blocks a kind keeps a location for that no example has.
    public static final int MOST_UNCOVERED = 20;

    private KindEntries() {
        // Static only.
    }

    /// Counts a record's blocks in a kind.
    ///
    /// @param kind   The kind, changed in place.
    /// @param blocks The record's blocks.
    @SuppressWarnings("unchecked")
    public static void count(final Map<String, Object> kind, final Set<Integer> blocks) {
        final Map<String, Object> counts = (Map<String, Object>) kind.computeIfAbsent(BLOCKS,
                k -> new LinkedHashMap<String, Object>());
        blocks.forEach(block -> counts.merge(String.valueOf(block), 1L,
                (a, b) -> ((Number) a).longValue() + ((Number) b).longValue()));
    }

    /// Adds the counts of another kind's blocks to a kind's.
    ///
    /// @param kind  The kind, changed in place.
    /// @param other The other kind.
    @SuppressWarnings("unchecked")
    public static void addCounts(final Map<String, Object> kind, final Map<?, ?> other) {
        final Map<String, Object> counts = (Map<String, Object>) kind.computeIfAbsent(BLOCKS,
                k -> new LinkedHashMap<String, Object>());
        JsonValues.mapOrEmpty(other.get(BLOCKS)).forEach((block, records) -> counts.merge(block,
                ((Number) records).longValue(), (a, b) -> ((Number) a).longValue() + ((Number) b).longValue()));
    }

    /// Splits a kind's blocks as the survey's blocks split ([FieldBlocks.Placed#splits()]): the new block's records,
    /// examples and location are its parent's, whose fields were present alike until it split.
    ///
    /// @param kind   The kind, changed in place.
    /// @param splits New block to the block it split from, in the order made.
    @SuppressWarnings("unchecked")
    public static void split(final Map<String, Object> kind, final Map<Integer, Integer> splits) {
        if (splits.isEmpty()) {
            return;
        }
        final Map<String, Object> counts = kind.get(BLOCKS) instanceof final Map<?, ?> map
                ? (Map<String, Object>) map
                : null;
        final Map<String, Object> uncovered = kind.get(UNCOVERED) instanceof final Map<?, ?> map
                ? (Map<String, Object>) map
                : null;
        final List<Map<String, Object>> examples = JsonValues.maps(kind.get("examples"));
        splits.forEach((made, from) -> {
            final String fromKey = String.valueOf(from);
            if (counts != null && counts.containsKey(fromKey)) {
                counts.put(String.valueOf(made), counts.get(fromKey));
            }
            if (uncovered != null && uncovered.containsKey(fromKey)) {
                uncovered.put(String.valueOf(made), uncovered.get(fromKey));
            }
            for (final Map<String, Object> example : examples) {
                final Set<Integer> held = blocksOf(example);
                if (held.contains(from)) {
                    held.add(made);
                    example.put(BLOCKS, new ArrayList<>(held));
                }
            }
        });
    }

    /// Offers an example to a kind's, chosen to cover its blocks: kept while there is room; past it, kept in place of
    /// an example whose blocks the others have (never the first) or whose blocks it has all of, when it has a block
    /// none has; else its blocks none has are said where it is ([#UNCOVERED]). The caller has made sure it isn't one
    /// kept already.
    ///
    /// @param kind     The kind, changed in place.
    /// @param example  The example: `text`, `location` and [#BLOCKS].
    /// @param most     The most examples kept.
    /// @return True if it was kept.
    @SuppressWarnings("unchecked")
    public static boolean offer(final Map<String, Object> kind, final Map<String, Object> example, final int most) {
        final List<Map<String, Object>> examples = (List<Map<String, Object>>) kind.computeIfAbsent("examples",
                k -> new ArrayList<Map<String, Object>>());
        final Set<Integer> offered = blocksOf(example);
        final Set<Integer> covered = covered(examples, -1);
        boolean kept = false;
        if (examples.size() < most) {
            examples.add(example);
            kept = true;
        } else if (!covered.containsAll(offered)) {
            final int replaced = replaceable(examples, offered);
            if (replaced >= 0) {
                examples.set(replaced, example);
                kept = true;
            } else {
                final Map<String, Object> uncovered = (Map<String, Object>) kind.computeIfAbsent(UNCOVERED,
                        k -> new LinkedHashMap<String, Object>());
                for (final int block : offered) {
                    if (!covered.contains(block) && uncovered.size() < MOST_UNCOVERED) {
                        uncovered.putIfAbsent(String.valueOf(block), example.get("location"));
                    }
                }
            }
        }
        if (kept && kind.get(UNCOVERED) instanceof final Map<?, ?> uncovered) {
            final Set<Integer> now = covered(examples, -1);
            uncovered.keySet().removeIf(block -> now.contains(Integer.valueOf(String.valueOf(block))));
            if (uncovered.isEmpty()) {
                kind.remove(UNCOVERED);
            }
        }
        return kept;
    }

    /// Drops an uncovered block's location where an example now has it.
    ///
    /// @param kind The kind, changed in place.
    @SuppressWarnings("unchecked")
    public static void dropCovered(final Map<String, Object> kind) {
        if (kind.get(UNCOVERED) instanceof final Map<?, ?> uncovered) {
            final Set<Integer> now = covered(JsonValues.maps(kind.get("examples")), -1);
            uncovered.keySet().removeIf(block -> now.contains(Integer.valueOf(String.valueOf(block))));
            if (uncovered.isEmpty()) {
                kind.remove(UNCOVERED);
            }
        }
    }

    /// Joins another kind's uncovered blocks' locations to a kind's, up to the most.
    ///
    /// @param kind  The kind, changed in place.
    /// @param other The other kind.
    @SuppressWarnings("unchecked")
    public static void addUncovered(final Map<String, Object> kind, final Map<?, ?> other) {
        final Map<String, Object> from = JsonValues.mapOrEmpty(other.get(UNCOVERED));
        if (from.isEmpty()) {
            return;
        }
        final Map<String, Object> uncovered = (Map<String, Object>) kind.computeIfAbsent(UNCOVERED,
                k -> new LinkedHashMap<String, Object>());
        from.forEach((block, location) -> {
            if (uncovered.size() < MOST_UNCOVERED) {
                uncovered.putIfAbsent(block, location);
            }
        });
        dropCovered(kind);
    }

    /// @param example An example, or a kind.
    /// @return The blocks it holds.
    public static Set<Integer> blocksOf(final Map<?, ?> example) {
        final Set<Integer> out = new TreeSet<>();
        final Object blocks = example.get(BLOCKS);
        if (blocks instanceof final Map<?, ?> counted) {
            counted.keySet().forEach(block -> out.add(Integer.valueOf(String.valueOf(block))));
        } else {
            JsonValues.listOrEmpty(blocks).forEach(block -> out.add(((Number) block).intValue()));
        }
        return out;
    }

    /// @param kind A kind.
    /// @return Its blocks every one of its records has, in number order.
    public static List<Integer> always(final Map<?, ?> kind) {
        final long count = kind.get("count") instanceof final Number number
                ? number.longValue()
                : 0L;
        final List<Integer> out = new ArrayList<>();
        JsonValues.mapOrEmpty(kind.get(BLOCKS)).forEach((block, records) -> {
            if (((Number) records).longValue() >= count) {
                out.add(Integer.valueOf(block));
            }
        });
        out.sort(Integer::compare);
        return out;
    }

    // The blocks the examples have, but the one at `skip`.
    private static Set<Integer> covered(final List<Map<String, Object>> examples, final int skip) {
        final Set<Integer> out = new TreeSet<>();
        for (int i = 0; i < examples.size(); i++) {
            if (i != skip) {
                out.addAll(blocksOf(examples.get(i)));
            }
        }
        return out;
    }

    // An example to give way to one offered: one whose blocks the others have (not the first, which the survey shows
    // first), else one whose blocks the offered has all of; -1 for none.
    private static int replaceable(final List<Map<String, Object>> examples, final Set<Integer> offered) {
        for (int i = 1; i < examples.size(); i++) {
            if (covered(examples, i).containsAll(blocksOf(examples.get(i)))) {
                return i;
            }
        }
        for (int i = 0; i < examples.size(); i++) {
            final Set<Integer> held = blocksOf(examples.get(i));
            if (offered.containsAll(held) && offered.size() > held.size()) {
                return i;
            }
        }
        return -1;
    }
}
