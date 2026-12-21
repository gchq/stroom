/*
 * Copyright 2016 Crown Copyright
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

package stroom.search.impl;

import stroom.annotation.shared.AnnotationDecorationFields;
import stroom.docref.DocRef;
import stroom.docstore.api.DocFinder;
import stroom.index.impl.IndexFieldService;
import stroom.index.impl.IndexStore;
import stroom.index.impl.LuceneIndexDocCache;
import stroom.index.impl.LuceneProviderFactory;
import stroom.index.shared.LuceneIndexDoc;
import stroom.index.shared.LuceneVersionUtil;
import stroom.query.api.DateTimeSettings;
import stroom.query.api.ExpressionOperator;
import stroom.query.api.Query;
import stroom.query.api.SearchRequest;
import stroom.query.api.datasource.ConditionSet;
import stroom.query.api.datasource.FindFieldCriteria;
import stroom.query.api.datasource.IndexField;
import stroom.query.api.datasource.QueryField;
import stroom.query.common.v2.CoprocessorSettings;
import stroom.query.common.v2.CoprocessorsFactory;
import stroom.query.common.v2.CoprocessorsImpl;
import stroom.query.common.v2.DataStoreSettings;
import stroom.query.common.v2.IndexFieldCache;
import stroom.query.common.v2.ResultStore;
import stroom.query.common.v2.ResultStoreFactory;
import stroom.query.common.v2.SearchProvider;
import stroom.query.common.v2.TableCoprocessorSettings;
import stroom.search.extraction.ExpressionFilter;
import stroom.security.api.SecurityContext;
import stroom.security.shared.DocumentPermission;
import stroom.util.shared.ResultPage;

import jakarta.inject.Inject;

import java.util.Collections;
import java.util.List;
import java.util.Optional;
import java.util.Set;

public class LuceneSearchProvider implements SearchProvider {

    private final IndexStore indexStore;
    private final LuceneIndexDocCache luceneIndexDocCache;
    private final SecurityContext securityContext;
    private final CoprocessorsFactory coprocessorsFactory;
    private final ResultStoreFactory resultStoreFactory;
    private final FederatedSearchExecutor federatedSearchExecutor;
    private final NodeSearchTaskCreator nodeSearchTaskCreator;
    private final LuceneProviderFactory luceneProviderFactory;
    private final IndexFieldService indexFieldService;
    private final IndexFieldCache indexFieldCache;
    private final DocFinder docFinder;

    @Inject
    public LuceneSearchProvider(final IndexStore indexStore,
                                final LuceneIndexDocCache luceneIndexDocCache,
                                final SecurityContext securityContext,
                                final CoprocessorsFactory coprocessorsFactory,
                                final ResultStoreFactory resultStoreFactory,
                                final FederatedSearchExecutor federatedSearchExecutor,
                                final NodeSearchTaskCreator nodeSearchTaskCreator,
                                final LuceneProviderFactory luceneProviderFactory,
                                final IndexFieldService indexFieldService,
                                final IndexFieldCache indexFieldCache,
                                final DocFinder docFinder) {
        this.indexStore = indexStore;
        this.luceneIndexDocCache = luceneIndexDocCache;
        this.securityContext = securityContext;
        this.coprocessorsFactory = coprocessorsFactory;
        this.resultStoreFactory = resultStoreFactory;
        this.federatedSearchExecutor = federatedSearchExecutor;
        this.nodeSearchTaskCreator = nodeSearchTaskCreator;
        this.luceneProviderFactory = luceneProviderFactory;
        this.indexFieldService = indexFieldService;
        this.indexFieldCache = indexFieldCache;
        this.docFinder = docFinder;
    }

    @Override
    public ResultPage<QueryField> getFieldInfo(final FindFieldCriteria criteria) {
        return securityContext.useAsReadResult(() -> {
            final DocRef docRef = criteria.getDataSourceRef();

            // Check for read permission.
            if (!securityContext.hasDocumentPermission(docRef, DocumentPermission.VIEW)) {
                // If there is no read permission then return no fields.
                return ResultPage.createCriterialBasedList(Collections.emptyList(), criteria);
            }

            final ResultPage<IndexField> resultPage = indexFieldService.findFields(criteria);
            final List<QueryField> queryFields = resultPage
                    .getValues()
                    .stream()
                    .map(indexField -> QueryField
                            .builder()
                            .fldName(indexField.getFldName())
                            .fldType(indexField.getFldType())
                            .conditionSet(ConditionSet.getLucene(indexField.getFldType()))
                            .queryable(indexField.isIndexed())
                            .manyValues(indexField.isManyValues()
                                    ? Boolean.TRUE
                                    : null)
                            .build())
                    .toList();
            return new ResultPage<>(queryFields, resultPage.getPageResponse());
        });
    }

    @Override
    public int getFieldCount(final DocRef docRef) {
        return securityContext.useAsReadResult(() -> {
            // Check for read permission.
            if (!securityContext.hasDocumentPermission(docRef, DocumentPermission.VIEW)) {
                // If there is no read permission then return no fields.
                return 0;
            } else {
                return indexFieldService.getFieldCount(docRef);
            }
        });
    }

    @Override
    public Optional<String> fetchDocumentation(final DocRef docRef) {
        return Optional.ofNullable(luceneIndexDocCache.get(docRef))
                .map(LuceneIndexDoc::getDescription);
    }

    @Override
    public Optional<DocRef> fetchDefaultExtractionPipeline(final DocRef dataSourceRef) {
        return securityContext.useAsReadResult(() -> {
            final LuceneIndexDoc index = luceneIndexDocCache.get(dataSourceRef);
            return Optional.ofNullable(index).map(LuceneIndexDoc::getDefaultExtractionPipeline);
        });
    }

    @Override
    public Optional<QueryField> getTimeField(final DocRef docRef) {
        return securityContext.useAsReadResult(() -> {
            final LuceneIndexDoc index = luceneIndexDocCache.get(docRef);
            QueryField timeField = null;
            if (index != null && index.getTimeField() != null && !index.getTimeField().isBlank()) {
                timeField = QueryField.createDate(index.getTimeField());
            }
            return Optional.ofNullable(timeField);
        });
    }

    // Refuses a search whose where has a part that Stroom must check, for which a row can't give the value of a
    // field, as the index doesn't store it and the rows aren't extracted.
    private void refuseUnfetchable(final Query query,
                                   final List<CoprocessorSettings> coprocessorSettingsList,
                                   final DateTimeSettings dateTimeSettings) {
        final boolean extracted = !coprocessorSettingsList.isEmpty() && coprocessorSettingsList.stream()
                .allMatch(settings -> settings instanceof final TableCoprocessorSettings table
                                      && table.getTableSettings().extractValues()
                                      && table.getTableSettings().getExtractionPipeline() != null);
        final ExpressionOperator where = ExpressionFilter.builder()
                .addPrefixExcludeFilter(AnnotationDecorationFields.ANNOTATION_FIELD_PREFIX)
                .build()
                .copy(query.getExpression());
        final List<String> unfetchable = luceneProviderFactory
                .get(LuceneVersionUtil.CURRENT_LUCENE_VERSION)
                .createSearchPlan(query.getDataSource(), indexFieldCache)
                .unfetchable(where, extracted, dateTimeSettings);
        if (!unfetchable.isEmpty()) {
            throw new SearchException("The index can only narrow the conditions on " +
                                      String.join(", ", unfetchable.stream().map(field -> "'" + field + "'").toList()) +
                                      ", so Stroom checks each row, but the index doesn't store their values and " +
                                      "the rows aren't extracted. Store the fields in the index, or give it an " +
                                      "extraction pipeline.");
        }
    }

    public ResultStore createResultStore(final SearchRequest searchRequest) {
        // ResultStoreManager has written the parameters into the expression, once, as a value with ${ in it
        // would change if they were written in again.
        final SearchRequest modifiedSearchRequest = searchRequest;

        // Get the search.
        final Query query = modifiedSearchRequest.getQuery();

        // Load the index.
        final LuceneIndexDoc index = securityContext.useAsReadResult(() ->
                luceneIndexDocCache.get(query.getDataSource()));

        // Extract highlights.
        final Set<String> highlights = luceneProviderFactory
                .get(LuceneVersionUtil.CURRENT_LUCENE_VERSION)
                .createHighlightProvider()
                .getHighlights(
                        query.getDataSource(),
                        indexFieldCache,
                        query.getExpression(),
                        modifiedSearchRequest.getDateTimeSettings());

        // Create a coprocessor settings list.
        final List<CoprocessorSettings> coprocessorSettingsList = coprocessorsFactory
                .createSettings(modifiedSearchRequest, index.getDefaultExtractionPipeline());

        // Stroom checks each row for what the index can only narrow, so needs the values of their fields.
        refuseUnfetchable(query, coprocessorSettingsList, modifiedSearchRequest.getDateTimeSettings());

        // Create a handler for search results.
        final DataStoreSettings dataStoreSettings = DataStoreSettings
                .createBasicSearchResultStoreSettings();
        final CoprocessorsImpl coprocessors = coprocessorsFactory.create(
                modifiedSearchRequest.getSearchRequestSource(),
                modifiedSearchRequest.getDateTimeSettings(),
                modifiedSearchRequest.getKey(),
                coprocessorSettingsList,
                query,
                dataStoreSettings);

        // Create an asynchronous search task.
        final String searchName = "Search '" + modifiedSearchRequest.getKey().toString() + "'";
        final FederatedSearchTask federatedSearchTask = new FederatedSearchTask(
                modifiedSearchRequest.getSearchRequestSource(),
                modifiedSearchRequest.getKey(),
                searchName,
                query,
                coprocessorSettingsList,
                modifiedSearchRequest.getDateTimeSettings());

        // Create the search result collector.
        final ResultStore resultStore = resultStoreFactory.create(
                searchRequest.getSearchRequestSource(),
                coprocessors);
        resultStore.addHighlights(highlights);

        federatedSearchExecutor.start(federatedSearchTask, resultStore, nodeSearchTaskCreator);

        return resultStore;
    }

    @Override
    public List<DocRef> getDataSourceDocRefs() {
        return indexStore.list();
    }

    @Override
    public List<DocRef> findDataSourceByName(final String name) {
        return docFinder.findByName(getDataSourceType(), name);
    }

    @Override
    public String getDataSourceType() {
        return LuceneIndexDoc.TYPE;
    }
}
