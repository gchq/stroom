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

import java.util.function.UnaryOperator;

/// Rewrites a document that is only a query, for the tests of [SavedQueryContentProvider].
final class SavedQueryContentProviderTestUtil {

    private SavedQueryContentProviderTestUtil() {
    }

    /// Gives the query of a document that is only a query to a rewriter.
    ///
    /// @param docRef   The document.
    /// @param query    Its query.
    /// @param rewriter Takes the query.
    /// @return The query as it is to be saved, which is `query` itself if it wasn't changed.
    static String rewriteQuery(final DocRef docRef,
                               final String query,
                               final UnaryOperator<SavedQueryContent> rewriter) {
        final String rewritten = rewriter.apply(SavedQueryContent.query(docRef, null, query)).text();
        return rewritten.equals(query)
                ? query
                : rewritten;
    }
}
