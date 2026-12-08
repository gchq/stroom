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
import stroom.query.check.SavedQueryContent;
import stroom.query.check.SavedQueryContentProvider;
import stroom.query.shared.QueryTablePreferences;
import stroom.util.shared.NullSafe;

import jakarta.inject.Inject;

import java.util.List;
import java.util.function.Consumer;
import java.util.function.Function;

/// Gives the checker of StroomQL the query, time range and table rules of each analytic rule and report. A rule
/// written in Sigma isn't StroomQL, so is left out.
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
    public void forEach(final Consumer<SavedQueryContent> consumer) {
        forEach(analyticRuleStore.list(), analyticRuleStore::readDocument, consumer);
        forEach(reportStore.list(), reportStore::readDocument, consumer);
    }

    private static void forEach(final List<DocRef> docRefs,
                                final Function<DocRef, ? extends AbstractAnalyticRuleDoc> reader,
                                final Consumer<SavedQueryContent> consumer) {
        SavedQueryContentProvider.forEachDoc(docRefs, reader, (docRef, doc) -> {
            if (!QueryLanguageVersion.SIGMA.equals(doc.getLanguageVersion())) {
                final QueryTablePreferences preferences = doc.getQueryTablePreferences();
                SavedQueryContent.queryParts(docRef, null, doc.getQuery(), doc.getTimeRange(),
                        NullSafe.get(preferences, QueryTablePreferences::getColumns),
                        NullSafe.get(preferences, QueryTablePreferences::getConditionalFormattingRules),
                        NullSafe.get(preferences, QueryTablePreferences::getSelectionFilter),
                        consumer);
            }
        }, consumer);
    }
}
