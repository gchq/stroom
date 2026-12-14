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
import stroom.ai.impl.tools.ToolText;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;

/// The fields a survey's records have, in blocks of identical presence (decided by the user, 2026-12-14): two fields
/// are in one block when every record read so far had both or neither. So a wide record's fields are said a block at
/// a time, and a kind of event says its blocks, not its hundreds of fields.
///
/// Blocks are found by refinement, a record at a time: the fields a record has that no record had before are a new
/// block (they were absent alike from every record before), and a block the record has only some of splits in two,
/// the part it has taking a new number. Blocks only ever split, so a block's number keeps its meaning; when block `n`
/// splits, the new block's records so far are exactly `n`'s (their fields were present alike until now), so a count
/// or an example of `n` is one of the new block too ([Placed#splits()]).
///
/// Blocks are numbered from 1. At most [#MOST_FIELDS] fields are tracked: fields past them are counted, not placed.
public final class FieldBlocks {

    /// The most fields placed in blocks.
    public static final int MOST_FIELDS = 2_000;

    // The most fields past MOST_FIELDS remembered to count them once each.
    private static final int MOST_UNTRACKED_NAMED = 10_000;

    private final List<List<String>> blocks = new ArrayList<>();
    private final Map<String, Integer> blockOf = new HashMap<>();
    private final Set<String> untracked = new LinkedHashSet<>();
    private int fields;
    private int untrackedCount;

    /// No blocks.
    public FieldBlocks() {
        // Nothing read yet.
    }

    /// Blocks as a survey state keeps them ([#toState()]).
    ///
    /// @param state The blocks, the first block first, each its fields; null for none.
    /// @param untrackedSoFar The fields past [#MOST_FIELDS] counted so far.
    /// @return The blocks.
    public static FieldBlocks of(final Object state, final long untrackedSoFar) {
        final FieldBlocks out = new FieldBlocks();
        for (final Object block : JsonValues.listOrEmpty(state)) {
            final List<String> fields = new ArrayList<>(JsonValues.strings(block));
            out.blocks.add(fields);
            final int number = out.blocks.size();
            fields.forEach(field -> out.blockOf.put(field, number));
            out.fields += fields.size();
        }
        out.untrackedCount = (int) Math.min(Integer.MAX_VALUE, untrackedSoFar);
        return out;
    }

    /// Places a record's fields.
    ///
    /// @param recordFields The record's fields.
    /// @return The blocks it has, the blocks split by it and whether it had fields no record had before.
    public Placed place(final Collection<String> recordFields) {
        final Map<Integer, List<String>> hits = new TreeMap<>();
        final List<String> unseen = new ArrayList<>();
        for (final String field : recordFields) {
            final Integer block = blockOf.get(field);
            if (block != null) {
                hits.computeIfAbsent(block, k -> new ArrayList<>()).add(field);
            } else if (!untracked.contains(field)) {
                unseen.add(field);
            }
        }
        final Set<Integer> has = new TreeSet<>();
        final Map<Integer, Integer> splits = new LinkedHashMap<>();
        hits.forEach((block, held) -> {
            final List<String> fieldsOfBlock = blocks.get(block - 1);
            if (held.size() == fieldsOfBlock.size()) {
                has.add(block);
                return;
            }
            // Split: the part the record has takes a new number.
            fieldsOfBlock.removeAll(held);
            final int split = addBlock(held);
            splits.put(split, block);
            has.add(split);
        });
        boolean newFields = false;
        if (!unseen.isEmpty()) {
            final List<String> placed = new ArrayList<>();
            for (final String field : unseen) {
                if (fields + placed.size() < MOST_FIELDS) {
                    placed.add(field);
                } else {
                    untrackedCount++;
                    if (untracked.size() < MOST_UNTRACKED_NAMED) {
                        untracked.add(field);
                    }
                }
            }
            if (!placed.isEmpty()) {
                has.add(addBlock(placed));
                fields += placed.size();
                newFields = true;
            }
        }
        return new Placed(has, splits, newFields);
    }

    private int addBlock(final List<String> fieldsOfBlock) {
        final List<String> sorted = new ArrayList<>(fieldsOfBlock);
        sorted.sort(ToolText::compare);
        blocks.add(sorted);
        final int number = blocks.size();
        sorted.forEach(field -> blockOf.put(field, number));
        return number;
    }

    /// @param block A block's number.
    /// @return Its fields, in name order; none for no such block.
    public List<String> fieldsOf(final int block) {
        return block < 1 || block > blocks.size()
                ? List.of()
                : List.copyOf(blocks.get(block - 1));
    }

    /// @param blockNumbers Blocks.
    /// @return Their fields, in block order.
    public List<String> fieldsOf(final Collection<Integer> blockNumbers) {
        final List<String> out = new ArrayList<>();
        new TreeSet<>(blockNumbers).forEach(block -> out.addAll(fieldsOf(block)));
        return out;
    }

    /// @param field A field.
    /// @return Its block's number, or null for a field not placed.
    public Integer blockOf(final String field) {
        return blockOf.get(field);
    }

    /// @return How many blocks there are.
    public int size() {
        return blocks.size();
    }

    /// @return The fields past [#MOST_FIELDS] counted, not placed.
    public int untracked() {
        return untrackedCount;
    }

    /// @return The blocks as a survey state keeps them: the first block first, each its fields in name order.
    public List<List<String>> toState() {
        final List<List<String>> out = new ArrayList<>();
        blocks.forEach(block -> out.add(List.copyOf(block)));
        return out;
    }


    // --------------------------------------------------------------------------------


    /// Where a record's fields were placed.
    ///
    /// @param blocks    The blocks it has (each wholly), in number order.
    /// @param splits    The blocks its fields split, as new block to the block it split from, the first made first.
    /// @param newFields True if it had fields no record had before.
    public record Placed(Set<Integer> blocks, Map<Integer, Integer> splits, boolean newFields) {

        /// Copies the collections.
        public Placed {
            blocks = Collections.unmodifiableSet(new TreeSet<>(blocks));
            splits = Collections.unmodifiableMap(new LinkedHashMap<>(splits));
        }
    }
}
