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

import java.util.Objects;

/// What came of adding a document to one shard.
///
/// @param outcome      How it went.
/// @param failure      Why it was not added, to throw or log, or null if it was added. For [AddOutcome#REFUSED],
///                     [AddOutcome#BROKE_WRITER] and [AddOutcome#NODE_ERROR] it is the exception the document
///                     fails with.
/// @param shardAtFault For [AddOutcome#LEAVES], whether the shard itself is at fault, e.g. broken, rather than
///                     full, deleted or another node's. False for every other outcome.
/// @param awaitingPermit For [AddOutcome#BUSY], whether the shard is busy as its open or close waits for a
///                       permit, so that the document waits up to `flushTimeout` for it rather than
///                       `busyShardWait` (D6). False for every other outcome.
public record ShardAddResult(AddOutcome outcome,
                             RuntimeException failure,
                             boolean shardAtFault,
                             boolean awaitingPermit) {

    private static final ShardAddResult ADDED = new ShardAddResult(AddOutcome.ADDED, null, false, false);

    /// Checks that the result is whole: a document that was added has no failure, one that was not has one,
    /// and only a shard that leaves can be at fault. [#added()], [#of] and [#leaves] are the usual way to make
    /// one.
    ///
    /// @throws NullPointerException     If the outcome is null, or the failure is null for a document that was
    ///                                  not added.
    /// @throws IllegalArgumentException If a document that was added has a failure, a shard is at fault for
    ///                                  any outcome other than [AddOutcome#LEAVES], or awaits a permit for any
    ///                                  outcome other than [AddOutcome#BUSY].
    public ShardAddResult {
        Objects.requireNonNull(outcome);
        if (outcome == AddOutcome.ADDED) {
            if (failure != null) {
                throw new IllegalArgumentException("A document that was added has no failure");
            }
        } else {
            Objects.requireNonNull(failure, "A document that was not added has a failure");
        }
        if (shardAtFault && outcome != AddOutcome.LEAVES) {
            throw new IllegalArgumentException("Only a shard that leaves can be at fault");
        }
        if (awaitingPermit && outcome != AddOutcome.BUSY) {
            throw new IllegalArgumentException("Only a busy shard can await a permit");
        }
    }

    /// @return The result of a document that was added.
    public static ShardAddResult added() {
        return ADDED;
    }

    /// @param outcome How it went, other than [AddOutcome#ADDED] or [AddOutcome#LEAVES].
    /// @param failure Why the document was not added.
    /// @return The result.
    public static ShardAddResult of(final AddOutcome outcome, final RuntimeException failure) {
        if (outcome == AddOutcome.ADDED || outcome == AddOutcome.LEAVES) {
            throw new IllegalArgumentException("Use added() or leaves() for " + outcome);
        }
        return new ShardAddResult(outcome, failure, false, false);
    }

    /// @param failure        Why the shard is busy.
    /// @param awaitingPermit Whether it is busy as its open or close waits for a permit.
    /// @return The result of a busy shard.
    public static ShardAddResult busy(final RuntimeException failure, final boolean awaitingPermit) {
        return new ShardAddResult(AddOutcome.BUSY, failure, false, awaitingPermit);
    }

    /// @param failure      Why the shard can take nothing more.
    /// @param shardAtFault Whether the shard itself is at fault, e.g. broken, rather than full, deleted or
    ///                     another node's.
    /// @return The result of a shard that leaves the chosen shards.
    public static ShardAddResult leaves(final RuntimeException failure, final boolean shardAtFault) {
        return new ShardAddResult(AddOutcome.LEAVES, failure, shardAtFault, false);
    }
}
