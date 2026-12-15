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

package stroom.index.lucene;

import dev.langchain4j.rag.content.Content;

import java.util.List;

/// Thrown by a reranker that could score only some of the texts it was given, because the model
/// failed or gave a reply that could not be read in full. It carries the texts that were scored, so
/// their scores are not lost, and the texts the failure left unscored.
public class PartialRerankException extends RuntimeException {

    private final List<Content> scoredContents;
    private final List<Content> unscoredContents;

    /// @param message          What went wrong, for the user.
    /// @param scoredContents   The texts that were scored at or above the minimum score, each with
    ///                         its score in its metadata.
    /// @param unscoredContents The texts the failure left unscored. A text scored below the minimum
    ///                         is in neither list.
    public PartialRerankException(final String message,
                                  final List<Content> scoredContents,
                                  final List<Content> unscoredContents) {
        super(message);
        this.scoredContents = List.copyOf(scoredContents);
        this.unscoredContents = List.copyOf(unscoredContents);
    }

    /// @return The texts that were scored at or above the minimum score, each with its score in its
    /// metadata. Empty if none were.
    public List<Content> getScoredContents() {
        return scoredContents;
    }

    /// @return The texts the failure left unscored.
    public List<Content> getUnscoredContents() {
        return unscoredContents;
    }
}
