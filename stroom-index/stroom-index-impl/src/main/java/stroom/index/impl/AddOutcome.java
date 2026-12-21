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

/// How adding a document to one shard went. The slot decides which from its writer and the failure, so that
/// whoever chose the shard acts on the outcome alone and never looks at writer flags or exceptions.
public enum AddOutcome {

    /// The shard took the document.
    ADDED,

    /// Nothing is wrong with the shard, but it can't take the document now, e.g. it is opening or closing, or
    /// its lease is held elsewhere. The shard stays chosen and is waited for.
    BUSY,

    /// The shard can take nothing more, e.g. it is full, broken, deleted or another node's. It leaves the
    /// chosen shards, and another takes its place.
    LEAVES,

    /// The document can't be indexed because of what is in it, e.g. a bad field value, so no other shard
    /// would take it either.
    REFUSED,

    /// The type of one of the document's fields has changed since the shard was made, so another shard may
    /// take it.
    FIELD_TYPE_CLASH,

    /// The document broke the writer it was added to. It would break every other writer it was tried in.
    BROKE_WRITER,

    /// A failure of this node rather than of the shard or the document, e.g. a volume that can't be read or a
    /// database that can't be reached, which every shard would meet. The task fails, to be run again.
    NODE_ERROR
}
