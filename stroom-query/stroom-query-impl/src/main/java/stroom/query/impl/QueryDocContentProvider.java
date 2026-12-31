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

package stroom.query.impl;

import stroom.docref.DocRef;
import stroom.query.api.TimeRange;
import stroom.query.check.SavedQueryContent;
import stroom.query.check.SavedQueryContent.QueryParts;
import stroom.query.check.SavedQueryContentProvider;
import stroom.query.shared.QueryDoc;
import stroom.query.shared.QueryTablePreferences;
import stroom.util.shared.NullSafe;

import jakarta.inject.Inject;

import java.util.function.UnaryOperator;

/// Gives the checker of StroomQL the query, time range and table rules of each query document, and saves them
/// again when the checker fixes them.
public class QueryDocContentProvider implements SavedQueryContentProvider {

    private final QueryStore queryStore;

    /// @param queryStore The query documents.
    @Inject
    public QueryDocContentProvider(final QueryStore queryStore) {
        this.queryStore = queryStore;
    }

    @Override
    public void rewrite(final UnaryOperator<SavedQueryContent> rewriter) {
        SavedQueryContentProvider.rewriteDocs(queryStore.list(), queryStore::readDocument,
                QueryDocContentProvider::rewrite, queryStore::writeDocument, rewriter);
    }

    /// Gives the parts of a query document to a rewriter.
    ///
    /// @param docRef   The document.
    /// @param doc      The document, as it was read.
    /// @param rewriter Takes each part, and gives it as it is to be saved.
    /// @return The document as it is to be saved, which is `doc` itself if no part changed.
    static QueryDoc rewrite(final DocRef docRef,
                            final QueryDoc doc,
                            final UnaryOperator<SavedQueryContent> rewriter) {
        final QueryParts parts = partsOf(doc.getQuery(), doc.getTimeRange(), doc.getQueryTablePreferences());
        final QueryParts rewritten = SavedQueryContent.rewriteQueryParts(docRef, null, parts, rewriter);
        if (rewritten == parts) {
            return doc;
        }
        return doc.copy()
                .query(rewritten.query())
                .timeRange(rewritten.timeRange())
                .queryTablePreferences(withParts(doc.getQueryTablePreferences(), rewritten))
                .build();
    }

    // The parts of a saved query of StroomQL and its table.
    private static QueryParts partsOf(final String query,
                                      final TimeRange timeRange,
                                      final QueryTablePreferences preferences) {
        return new QueryParts(query, timeRange,
                NullSafe.get(preferences, QueryTablePreferences::getColumns),
                NullSafe.get(preferences, QueryTablePreferences::getConditionalFormattingRules),
                NullSafe.get(preferences, QueryTablePreferences::getSelectionFilter));
    }

    // A table's preferences with the rules and selection filter of rewritten parts, or null if there were none.
    private static QueryTablePreferences withParts(final QueryTablePreferences preferences,
                                                   final QueryParts parts) {
        if (preferences == null) {
            return null;
        }
        return preferences.copy()
                .conditionalFormattingRules(parts.rules())
                .selectionFilter(parts.selectionFilter())
                .build();
    }
}
