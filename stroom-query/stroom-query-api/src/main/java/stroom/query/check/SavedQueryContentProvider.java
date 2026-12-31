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
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.function.UnaryOperator;

/// Gives the checker of StroomQL the queries, expressions, expression trees and time ranges that the documents or
/// other things of one kind save, and saves them again when the checker fixes them. Each module that saves them
/// binds one, so that the checker reads and fixes them all without knowing where they are kept.
public interface SavedQueryContentProvider {

    /// Gives each query, expression, expression tree and time range that is saved, as it is saved, whether or not it
    /// is enabled, to a rewriter, which gives it back as it is to be saved, and saves again each document or other
    /// thing whose parts it changed. A rewriter that gives back what it is given changes nothing, so nothing is
    /// saved. It is called as the processing user, so may read and save everything. Something that can't be read is
    /// given as [SavedQueryContent#unreadable], and something that can't be saved as
    /// [SavedQueryContent#unsaved], and the rest are still given.
    ///
    /// @param rewriter Takes each part, and gives it as it is to be saved.
    void rewrite(UnaryOperator<SavedQueryContent> rewriter);

    /// Gives each query, expression, expression tree and time range that is saved, as it is saved, whether or not it
    /// is enabled, and changes nothing.
    ///
    /// @param consumer Takes each.
    default void forEach(final Consumer<SavedQueryContent> consumer) {
        rewrite(content -> {
            consumer.accept(content);
            return content;
        });
    }

    /// Reads each document, gives its parts to a rewriter and saves it again if they changed. A document that can't
    /// be read, or whose parts can't be given, as it is broken or was deleted after it was listed, is given as
    /// [SavedQueryContent#unreadable], one that can't be saved as [SavedQueryContent#unsaved], and the rest are
    /// still read. A document that the reader gives as null is left out.
    ///
    /// @param docRefs  The documents.
    /// @param reader   Reads a document.
    /// @param parts    Gives the parts of a document that has been read to the rewriter, and gives the document as
    ///                 it is to be saved, which is the one it was given if no part changed.
    /// @param writer   Saves a document whose parts changed.
    /// @param rewriter Takes each part, and gives it as it is to be saved.
    /// @param <D>      The type of the documents.
    static <D> void rewriteDocs(final List<DocRef> docRefs,
                                final Function<DocRef, D> reader,
                                final DocRewriter<D> parts,
                                final Consumer<D> writer,
                                final UnaryOperator<SavedQueryContent> rewriter) {
        for (final DocRef docRef : docRefs) {
            rewriteOne(docRef, () -> {
                final D doc = reader.apply(docRef);
                if (doc == null) {
                    return null;
                }
                final D rewritten = parts.rewrite(docRef, doc, rewriter);
                return rewritten == doc
                        ? null
                        : () -> writer.accept(rewritten);
            }, rewriter);
        }
    }

    /// Gives the parts of one thing that is saved to a rewriter, and saves it again if they changed. If giving them
    /// fails, as it is broken, it is given as [SavedQueryContent#unreadable], and if saving it fails, as it was
    /// changed by someone else, as [SavedQueryContent#unsaved], so that the rest are still given.
    ///
    /// @param docRef   The thing.
    /// @param parts    Gives its parts to the rewriter, and gives what saves it if they changed, or null if they
    ///                 didn't.
    /// @param rewriter Takes each part, and the unreadable or unsaved content if it fails.
    static void rewriteOne(final DocRef docRef,
                           final PartsRewriter parts,
                           final UnaryOperator<SavedQueryContent> rewriter) {
        final Runnable save;
        try {
            save = parts.rewrite();
        } catch (final RuntimeException e) {
            rewriter.apply(SavedQueryContent.unreadable(docRef, reasonOf(e)));
            return;
        }
        if (save != null) {
            try {
                save.run();
            } catch (final RuntimeException e) {
                rewriter.apply(SavedQueryContent.unsaved(docRef, reasonOf(e)));
            }
        }
    }

    private static String reasonOf(final RuntimeException e) {
        return e.getMessage() != null
                ? e.getMessage()
                : e.getClass().getSimpleName();
    }

    /// Gives the parts of a document to a rewriter.
    ///
    /// @param <D> The type of the document.
    @FunctionalInterface
    interface DocRewriter<D> {

        /// @param docRef   The document.
        /// @param doc      The document, as it was read.
        /// @param rewriter Takes each part, and gives it as it is to be saved.
        /// @return The document as it is to be saved, which is `doc` itself if no part changed.
        D rewrite(DocRef docRef, D doc, UnaryOperator<SavedQueryContent> rewriter);
    }

    /// Gives the parts of one thing to a rewriter.
    @FunctionalInterface
    interface PartsRewriter {

        /// @return What saves the thing, if a part changed, or null if none did.
        Runnable rewrite();
    }
}
