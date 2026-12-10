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

package stroom.ai.api;

import stroom.docref.DocRef;

import java.util.List;

/// Resolves an Elastic Index doc's index name (an index, a data stream, an alias, a pattern or a list of them) to the
/// concrete indices it stands for on its cluster, as the user, so a tool reading several docs can tell when one
/// doc's indices are all within another's and read them once. It only reads: nothing in Elasticsearch is changed.
/// Implemented by Stroom's Elasticsearch module with Elasticsearch's resolve index API, reading the doc with the
/// user's READ checked and its cluster with the doc's connection, as a search does.
public interface ElasticIndexResolver {

    /// Resolves an Elastic Index doc's index name on its cluster. Never fails for Elasticsearch's sake: a doc that
    /// can't be read, a cluster that can't be reached, a refusal or an answer that can't be read is a
    /// [Resolved#failed] resolution, with why.
    ///
    /// @param index The Elastic Index doc, one the user can use.
    /// @return Its cluster and the concrete indices its index name stands for there, or why they aren't known.
    Resolved resolve(DocRef index);


    // --------------------------------------------------------------------------------


    /// What an Elastic Index doc's index name stands for on its cluster.
    ///
    /// @param cluster The uuid of the doc's Elastic Cluster doc; null where the resolution failed.
    /// @param indices The concrete indices (a data stream by its backing indices), sorted; empty where the name
    ///                stands for none, or the resolution failed.
    /// @param failure Why the indices aren't known; null where they are.
    record Resolved(String cluster, List<String> indices, String failure) {

        /// @param cluster The cluster doc's uuid, or null.
        /// @param indices The concrete indices; null is taken as none.
        /// @param failure Why they aren't known, or null.
        public Resolved {
            indices = indices == null
                    ? List.of()
                    : indices.stream().sorted().distinct().toList();
        }

        /// @param cluster The cluster doc's uuid.
        /// @param indices The concrete indices.
        /// @return The indices resolved on the cluster.
        public static Resolved of(final String cluster, final List<String> indices) {
            return new Resolved(cluster, indices, null);
        }

        /// @param failure Why the indices aren't known.
        /// @return A resolution that failed, with why.
        public static Resolved failed(final String failure) {
            return new Resolved(null, List.of(), failure == null
                    ? "unknown"
                    : failure);
        }

        /// @return True where the indices are known.
        public boolean resolved() {
            return failure == null;
        }
    }
}
