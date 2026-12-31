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

import java.util.Comparator;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.BooleanSupplier;

/// The calls made to a shard's files that have not yet returned, from which its slot sees that its work has hung
/// (D2). One is kept by each slot and given to every writer the slot makes, whose directory records each read,
/// write and sync in it while the call is in flight. A searcher reading through the writer is counted too, as
/// it reads through the same directory.
public final class FileCalls {

    /// Records no calls, for files nothing watches for hung calls, e.g. a closed shard's that a search reads,
    /// so that each read costs nothing more. Its lease is always held.
    public static final FileCalls UNTRACKED = new FileCalls(false);

    private final Set<InFlight> inFlight = ConcurrentHashMap.newKeySet();
    private final boolean tracked;
    private final InFlight untrackedCall = new InFlight(this, null);
    // The volume of the shard whose files these are, once known, so that a hung call names its volume (D7).
    private volatile Integer volumeId;
    // Says whether the lease on the shard is still held, for a shard on a shared volume, so that no file of it
    // is changed once it has gone, from the start of the writer's open (D8).
    private volatile BooleanSupplier leaseHeld = () -> true;

    /// Makes an empty record of the calls to a shard's files.
    public FileCalls() {
        this(true);
    }

    private FileCalls(final boolean tracked) {
        this.tracked = tracked;
    }

    /// Says which volume the shard's files are on, before the first call to them, so that a call that hangs
    /// makes its volume suspect. A shard never moves, so it is the same every time.
    ///
    /// @param volumeId The volume, or null if not known.
    public void setVolumeId(final Integer volumeId) {
        if (tracked) {
            this.volumeId = volumeId;
        }
    }

    /// @return The volume of the shard's files, or null if not yet known.
    public Integer getVolumeId() {
        return volumeId;
    }

    /// Says how to tell whether the lease on the shard is still held, before its writer is made, so that the
    /// files Lucene changes as it opens are changed only while it is (D8).
    ///
    /// @param leaseHeld Says whether the lease is still held.
    public void setLeaseHeld(final BooleanSupplier leaseHeld) {
        Objects.requireNonNull(leaseHeld);
        if (tracked) {
            this.leaseHeld = leaseHeld;
        }
    }

    /// @return Says whether the lease on the shard is still held. Always true for a shard with no lease.
    public BooleanSupplier getLeaseHeld() {
        return leaseHeld;
    }

    /// Records that a call to the shard's files is starting. Close what is returned once the call returns.
    ///
    /// @param sync True for a sync, false for a read, a write or any other call.
    /// @return The call in flight, to close once it returns. One with no call if calls are [#UNTRACKED].
    public InFlight begin(final boolean sync) {
        if (!tracked) {
            return untrackedCall;
        }
        final InFlight call = new InFlight(this, new FileCall(sync, System.nanoTime()));
        inFlight.add(call);
        return call;
    }

    /// @return The call that has been in flight the longest, or null if none is in flight.
    public FileCall getOldest() {
        return inFlight.stream()
                .map(InFlight::call)
                .min(Comparator.comparingLong(FileCall::startNanos))
                .orElse(null);
    }


    // --------------------------------------------------------------------------------


    /// A call in flight, which ends when it is closed. Compared by identity, so that two calls that began at
    /// the same moment are both kept.
    public static final class InFlight implements AutoCloseable {

        private final FileCalls fileCalls;
        private final FileCall call;

        private InFlight(final FileCalls fileCalls, final FileCall call) {
            this.fileCalls = fileCalls;
            this.call = call;
        }

        /// @return The call, or null if calls are [#UNTRACKED].
        public FileCall call() {
            return call;
        }

        /// Records that the call has returned.
        @Override
        public void close() {
            if (call != null) {
                fileCalls.inFlight.remove(this);
            }
        }
    }
}
