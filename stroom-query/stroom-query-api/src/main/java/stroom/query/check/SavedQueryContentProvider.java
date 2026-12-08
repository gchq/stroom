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

package stroom.query.check;

import stroom.docref.DocRef;

import java.util.List;
import java.util.function.BiConsumer;
import java.util.function.Consumer;
import java.util.function.Function;

/// Gives the checker of StroomQL the queries, expressions, expression trees and time ranges that the documents or
/// other things of one kind save. Each module that saves them binds one, so that the checker reads them all without
/// knowing where they are kept.
public interface SavedQueryContentProvider {

    /// Gives each query, expression, expression tree and time range that is saved, as it is saved, whether or not it
    /// is enabled. It is called as the processing user, so may read everything.
    ///
    /// @param consumer Takes each.
    void forEach(Consumer<SavedQueryContent> consumer);

    /// Reads each document and gives its parts. A document that can't be read, or whose parts can't be given, as it
    /// is broken or was deleted after it was listed, is given as [SavedQueryContent#unreadable], and the rest are
    /// still read. A document that the reader gives as null is left out.
    ///
    /// @param docRefs  The documents.
    /// @param reader   Reads a document.
    /// @param parts    Gives the parts of a document that has been read.
    /// @param consumer Takes each part.
    /// @param <D>      The type of the documents.
    static <D> void forEachDoc(final List<DocRef> docRefs,
                               final Function<DocRef, D> reader,
                               final BiConsumer<DocRef, D> parts,
                               final Consumer<SavedQueryContent> consumer) {
        for (final DocRef docRef : docRefs) {
            forOne(docRef, () -> {
                final D doc = reader.apply(docRef);
                if (doc != null) {
                    parts.accept(docRef, doc);
                }
            }, consumer);
        }
    }

    /// Gives the parts of one thing that is saved. If that fails, as it is broken, what it gave before is kept, and
    /// it is given as [SavedQueryContent#unreadable], so that the rest are still given.
    ///
    /// @param docRef   The thing.
    /// @param parts    Gives its parts.
    /// @param consumer Takes the unreadable content, if it fails.
    static void forOne(final DocRef docRef,
                       final Runnable parts,
                       final Consumer<SavedQueryContent> consumer) {
        try {
            parts.run();
        } catch (final RuntimeException e) {
            consumer.accept(SavedQueryContent.unreadable(docRef, e.getMessage() != null
                    ? e.getMessage()
                    : e.getClass().getSimpleName()));
        }
    }
}
