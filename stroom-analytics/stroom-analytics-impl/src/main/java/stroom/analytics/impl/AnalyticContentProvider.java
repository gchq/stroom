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

package stroom.analytics.impl;

import stroom.analytics.shared.AbstractAnalyticRuleDoc;
import stroom.analytics.shared.QueryLanguageVersion;
import stroom.docref.DocRef;
import stroom.query.api.TimeRange;
import stroom.query.check.SavedQueryContent;
import stroom.query.check.SavedQueryContent.QueryParts;
import stroom.query.check.SavedQueryContentProvider;
import stroom.query.shared.QueryTablePreferences;
import stroom.util.shared.NullSafe;

import jakarta.inject.Inject;

import java.util.List;
import java.util.function.BiFunction;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.function.UnaryOperator;

/// Gives the checker of StroomQL the query, time range and table rules of each analytic rule and report, and saves
/// them again when the checker fixes them. A rule written in Sigma isn't StroomQL, so is left out.
public class AnalyticContentProvider implements SavedQueryContentProvider {

    private final AnalyticRuleStore analyticRuleStore;
    private final ReportStore reportStore;

    /// @param analyticRuleStore The analytic rules.
    /// @param reportStore       The reports.
    @Inject
    public AnalyticContentProvider(final AnalyticRuleStore analyticRuleStore,
                                   final ReportStore reportStore) {
        this.analyticRuleStore = analyticRuleStore;
        this.reportStore = reportStore;
    }

    @Override
    public void rewrite(final UnaryOperator<SavedQueryContent> rewriter) {
        rewrite(analyticRuleStore.list(), analyticRuleStore::readDocument, (doc, parts) -> doc.copy()
                .query(parts.query())
                .timeRange(parts.timeRange())
                .queryTablePreferences(withParts(doc.getQueryTablePreferences(), parts))
                .build(), analyticRuleStore::writeDocument, rewriter);
        rewrite(reportStore.list(), reportStore::readDocument, (doc, parts) -> doc.copy()
                .query(parts.query())
                .timeRange(parts.timeRange())
                .queryTablePreferences(withParts(doc.getQueryTablePreferences(), parts))
                .build(), reportStore::writeDocument, rewriter);
    }

    private static <D extends AbstractAnalyticRuleDoc> void rewrite(final List<DocRef> docRefs,
                                                                     final Function<DocRef, D> reader,
                                                                     final BiFunction<D, QueryParts, D> withParts,
                                                                     final Consumer<D> writer,
                                                                     final UnaryOperator<SavedQueryContent> rewriter) {
        SavedQueryContentProvider.rewriteDocs(docRefs, reader, (docRef, doc, r) -> {
            if (QueryLanguageVersion.SIGMA.equals(doc.getLanguageVersion())) {
                return doc;
            }
            final QueryParts parts = partsOf(doc.getQuery(), doc.getTimeRange(),
                    doc.getQueryTablePreferences());
            final QueryParts rewritten = SavedQueryContent.rewriteQueryParts(docRef, null, parts, r);
            return rewritten == parts
                    ? doc
                    : withParts.apply(doc, rewritten);
        }, writer, rewriter);
    }

    // The parts of a rule's query and its table.
    private static QueryParts partsOf(final String query,
                                      final TimeRange timeRange,
                                      final QueryTablePreferences preferences) {
        return new QueryParts(query, timeRange,
                NullSafe.get(preferences, QueryTablePreferences::getColumns),
                NullSafe.get(preferences, QueryTablePreferences::getConditionalFormattingRules),
                NullSafe.get(preferences, QueryTablePreferences::getSelectionFilter));
    }

    // A table's preferences with the rules and selection filter of rewritten parts.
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
