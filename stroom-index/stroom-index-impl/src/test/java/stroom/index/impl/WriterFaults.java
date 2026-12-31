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

import java.util.EnumMap;
import java.util.Map;

/// The faults of the file work of one shard, or of every shard on one volume, one per kind of work, e.g. so
/// that every commit on a volume hangs while its adds go on.
final class WriterFaults {

    private final Map<Op, Fault> faults = new EnumMap<>(Op.class);

    WriterFaults() {
        for (final Op op : Op.values()) {
            faults.put(op, new Fault());
        }
    }

    /// @param op The kind of work.
    /// @return Its fault.
    Fault get(final Op op) {
        return faults.get(op);
    }

    /// Lets all work through, and lets hung work go on.
    void clear() {
        faults.values().forEach(Fault::clear);
    }


    // --------------------------------------------------------------------------------


    /// The kinds of file work a writer does.
    enum Op {
        /// Opening the writer, i.e. reading the shard's files.
        OPEN,
        /// Adding a document, or deleting a task's documents.
        ADD,
        /// Committing, by a flush.
        FLUSH,
        /// Closing, which commits unless the writer has lost its lease.
        CLOSE,
        /// Removing replaced commits.
        PRUNE
    }
}
