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

package stroom.processor.impl;

import stroom.docref.DocRef;
import stroom.entity.shared.ExpressionCriteria;
import stroom.meta.shared.MetaFields;
import stroom.processor.shared.ProcessorFilter;
import stroom.processor.shared.ProcessorFilterFields;
import stroom.processor.shared.QueryData;
import stroom.query.api.ExpressionOperator;
import stroom.query.api.ExpressionTerm.Condition;
import stroom.query.api.TimeRange;
import stroom.query.check.SavedQueryContent;
import stroom.query.check.SavedQueryContentProvider;
import stroom.security.api.SecurityContext;
import stroom.util.shared.NullSafe;

import jakarta.inject.Inject;
import jakarta.inject.Provider;

import java.util.Objects;
import java.util.function.UnaryOperator;

/// Gives the checker of StroomQL the expression and time range of each processor filter that isn't deleted. The
/// expression's terms are of the fields of its data source, which is the stream store if it names none. A filter
/// that the checker fixes is saved with its run-as user as it was, and its dependencies kept.
public class ProcessorFilterContentProvider implements SavedQueryContentProvider {

    private final ProcessorFilterDao processorFilterDao;
    private final SecurityContext securityContext;
    private final Provider<ProcessorFilterDependencies> processorFilterDependenciesProvider;

    /// @param processorFilterDao                  The processor filters, which it saves.
    /// @param securityContext                     Says who saved a filter.
    /// @param processorFilterDependenciesProvider Keeps the dependencies of a saved filter.
    @Inject
    public ProcessorFilterContentProvider(
            final ProcessorFilterDao processorFilterDao,
            final SecurityContext securityContext,
            final Provider<ProcessorFilterDependencies> processorFilterDependenciesProvider) {
        this.processorFilterDao = processorFilterDao;
        this.securityContext = securityContext;
        this.processorFilterDependenciesProvider = processorFilterDependenciesProvider;
    }

    @Override
    public void rewrite(final UnaryOperator<SavedQueryContent> rewriter) {
        final ExpressionOperator notDeleted = ExpressionOperator.builder()
                .addBooleanTerm(ProcessorFilterFields.DELETED, Condition.EQUALS, false)
                .build();
        for (final ProcessorFilter filter : processorFilterDao.find(new ExpressionCriteria(notDeleted)).getValues()) {
            final QueryData queryData = filter.getQueryData();
            if (queryData != null) {
                final DocRef docRef = new DocRef(ProcessorFilter.ENTITY_TYPE, filter.getUuid(),
                        "Filter " + filter.getId() + " of " + NullSafe.getOrElse(filter,
                                ProcessorFilter::getPipelineName, "pipeline " + filter.getPipelineUuid()));
                // One filter that is broken doesn't stop the rest being checked.
                SavedQueryContentProvider.rewriteOne(docRef, () -> {
                    ExpressionOperator expression = queryData.getExpression();
                    if (expression != null) {
                        final DocRef dataSource = queryData.getDataSource() != null
                                ? queryData.getDataSource()
                                : MetaFields.STREAM_STORE_DOC_REF;
                        expression = rewriter.apply(SavedQueryContent.tree(docRef, "expression", expression,
                                dataSource)).tree();
                    }
                    TimeRange timeRange = queryData.getTimeRange();
                    if (timeRange != null) {
                        timeRange = rewriter.apply(SavedQueryContent.timeRange(docRef, "time range", timeRange))
                                .timeRange();
                    }
                    if (Objects.equals(expression, queryData.getExpression())
                        && Objects.equals(timeRange, queryData.getTimeRange())) {
                        return null;
                    }
                    // Saved by the DAO, not the service, as the service would make a filter with no run-as user
                    // run as the processing user, which the checker runs as. A filter that was changed since it was
                    // read isn't saved, as the DAO checks its version.
                    final ProcessorFilter rewritten = filter.copy()
                            .queryData(queryData.copy().expression(expression).timeRange(timeRange).build())
                            .stampAudit(securityContext)
                            .build();
                    return () -> processorFilterDependenciesProvider.get()
                            .update(processorFilterDao.update(rewritten));
                }, rewriter);
            }
        }
    }
}
