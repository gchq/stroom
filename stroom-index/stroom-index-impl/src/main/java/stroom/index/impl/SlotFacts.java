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

package stroom.index.impl;

import stroom.index.impl.ShardSlot.State;

import java.util.Objects;

/// What this node's slot for a shard says about it, for choosing the shards of a partition to write to (D6).
/// The database says the rest.
///
/// @param state         The state of the slot, CLOSED if there is none.
/// @param documentCount How many documents its writer holds, which may be more than the database says, as
///                      it is only written there at a commit, or null if it has no writer.
/// @param replaceable   Whether the slot's work has hung or its record keeps failing, so that another shard
///                      may take its place.
public record SlotFacts(State state, Integer documentCount, boolean replaceable) {

    /// The facts of a shard with no slot on this node.
    public static final SlotFacts NONE = new SlotFacts(State.CLOSED, null, false);

    /// @throws NullPointerException If the state is null.
    public SlotFacts {
        Objects.requireNonNull(state);
    }
}
