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

package stroom.search.solr.search;

import stroom.annotation.shared.AnnotationDecorationFields;
import stroom.dictionary.api.WordListProvider;
import stroom.docref.DocRef;
import stroom.docstore.api.DocFinder;
import stroom.query.api.DateTimeSettings;
import stroom.query.api.ExpressionOperator;
import stroom.query.api.Query;
import stroom.query.api.SearchRequest;
import stroom.query.api.datasource.FindFieldCriteria;
import stroom.query.api.datasource.IndexField;
import stroom.query.api.datasource.QueryField;
import stroom.query.common.v2.CoprocessorSettings;
import stroom.query.common.v2.CoprocessorsFactory;
import stroom.query.common.v2.CoprocessorsImpl;
import stroom.query.common.v2.DataStoreSettings;
import stroom.query.common.v2.FieldInfoResultPageFactory;
import stroom.query.common.v2.IndexFieldCache;
import stroom.query.common.v2.IndexFieldProvider;
import stroom.query.common.v2.ResultStore;
import stroom.query.common.v2.ResultStoreFactory;
import stroom.query.common.v2.SearchProvider;
import stroom.query.common.v2.TableCoprocessorSettings;
import stroom.search.extraction.ExpressionFilter;
import stroom.search.solr.SolrIndexStore;
import stroom.search.solr.search.SearchExpressionQueryBuilder.SearchExpressionQuery;
import stroom.search.solr.shared.SolrIndexDataSourceFieldUtil;
import stroom.search.solr.shared.SolrIndexDoc;
import stroom.search.solr.shared.SolrIndexField;
import stroom.security.api.SecurityContext;
import stroom.util.shared.NullSafe;
import stroom.util.shared.ResultPage;

import jakarta.inject.Inject;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.Collections;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;

// used by DI
@SuppressWarnings("unused")
public class SolrSearchProvider implements SearchProvider, IndexFieldProvider {

    public static final String ENTITY_TYPE = SolrIndexDoc.TYPE;
    private static final Logger LOGGER = LoggerFactory.getLogger(SolrSearchProvider.class);
    private static final int SEND_INTERACTIVE_SEARCH_RESULT_FREQUENCY = 500;
    private static final int DEFAULT_MAX_BOOLEAN_CLAUSE_COUNT = 1024;

    private final WordListProvider wordListProvider;
    private final SolrSearchConfig searchConfig;
    private final SecurityContext securityContext;
    private final CoprocessorsFactory coprocessorsFactory;
    private final ResultStoreFactory resultStoreFactory;
    private final SolrIndexStore solrIndexStore;
    private final SolrSearchExecutor solrSearchExecutor;
    private final IndexFieldCache indexFieldCache;
    private final FieldInfoResultPageFactory fieldInfoResultPageFactory;
    private final DocFinder docFinder;

    @Inject
    public SolrSearchProvider(final WordListProvider wordListProvider,
                              final SolrSearchConfig searchConfig,
                              final CoprocessorsFactory coprocessorsFactory,
                              final ResultStoreFactory resultStoreFactory,
                              final SolrIndexStore solrIndexStore,
                              final SecurityContext securityContext,
                              final SolrSearchExecutor solrSearchExecutor,
                              final IndexFieldCache indexFieldCache,
                              final FieldInfoResultPageFactory fieldInfoResultPageFactory,
                              final DocFinder docFinder) {
        this.wordListProvider = wordListProvider;
        this.searchConfig = searchConfig;
        this.coprocessorsFactory = coprocessorsFactory;
        this.resultStoreFactory = resultStoreFactory;
        this.solrIndexStore = solrIndexStore;
        this.securityContext = securityContext;
        this.solrSearchExecutor = solrSearchExecutor;
        this.indexFieldCache = indexFieldCache;
        this.fieldInfoResultPageFactory = fieldInfoResultPageFactory;
        this.docFinder = docFinder;
    }

    @Override
    public ResultPage<QueryField> getFieldInfo(final FindFieldCriteria criteria) {
        return securityContext.useAsReadResult(() -> {
            final SolrIndexDoc index = solrIndexStore.readDocument(criteria.getDataSourceRef());
            if (index == null) {
                return ResultPage.empty();
            }

            final List<QueryField> fields = SolrIndexDataSourceFieldUtil.getDataSourceFields(index);
            return fieldInfoResultPageFactory.create(criteria, fields);
        });
    }

    @Override
    public int getFieldCount(final DocRef docRef) {
        return securityContext.useAsReadResult(() -> {
            final SolrIndexDoc index = solrIndexStore.readDocument(docRef);
            return NullSafe.getOrElse(
                    index,
                    d -> SolrIndexDataSourceFieldUtil.getDataSourceFields(index),
                    List::size,
                    0);
        });
    }

    @Override
    public IndexField getIndexField(final DocRef docRef, final String fieldName) {
        final SolrIndexDoc index = solrIndexStore.readDocument(docRef);
        if (index != null && index.getFields() != null) {
            final Optional<SolrIndexField> optionalSolrIndexField = index
                    .getFields()
                    .stream()
                    .filter(field -> Objects.equals(fieldName, field.getFldName()))
                    .findFirst();
            return optionalSolrIndexField.orElse(null);
        }
        return null;
    }

    @Override
    public Optional<String> fetchDocumentation(final DocRef docRef) {
        return Optional.ofNullable(solrIndexStore.readDocument(docRef)).map(SolrIndexDoc::getDescription);
    }

    @Override
    public Optional<DocRef> fetchDefaultExtractionPipeline(final DocRef dataSourceRef) {
        return securityContext.useAsReadResult(() -> {
            final SolrIndexDoc index = solrIndexStore.readDocument(dataSourceRef);
            return Optional.ofNullable(index).map(SolrIndexDoc::getDefaultExtractionPipeline);
        });
    }

    @Override
    public Optional<QueryField> getTimeField(final DocRef docRef) {
        return securityContext.useAsReadResult(() -> {
            final SolrIndexDoc index = solrIndexStore.readDocument(docRef);
            final QueryField timeField = null;
            if (index.getTimeField() != null && !index.getTimeField().isBlank()) {
                return Optional.of(QueryField.createDate(index.getTimeField()));
            }

            return Optional.empty();
        });
    }

    @Override
    public ResultStore createResultStore(final SearchRequest searchRequest) {
        // ResultStoreManager has written the parameters into the expression, once, as a value with ${ in it
        // would change if they were written in again.
        final SearchRequest modifiedSearchRequest = searchRequest;

        // Get the search.
        final Query query = modifiedSearchRequest.getQuery();

        // Extract highlights.
        final Set<String> highlights = getHighlights(
                query.getDataSource(),
                indexFieldCache,
                query.getExpression(),
                modifiedSearchRequest.getDateTimeSettings());

        // Create a coprocessor settings list.
        final SolrIndexDoc index = securityContext.useAsReadResult(() ->
                solrIndexStore.readDocument(query.getDataSource()));
        final List<CoprocessorSettings> coprocessorSettingsList = coprocessorsFactory
                .createSettings(modifiedSearchRequest, index == null
                        ? null
                        : index.getDefaultExtractionPipeline());
        refuseUnfetchable(query, coprocessorSettingsList, modifiedSearchRequest.getDateTimeSettings());

        // Create a handler for search results.
        final CoprocessorsImpl coprocessors = coprocessorsFactory.create(
                modifiedSearchRequest.getSearchRequestSource(),
                modifiedSearchRequest.getDateTimeSettings(),
                modifiedSearchRequest.getKey(),
                coprocessorSettingsList,
                modifiedSearchRequest.getQuery(),
                DataStoreSettings.createBasicSearchResultStoreSettings());

        // Create an asynchronous search task.
        final String searchName = "Search '" + modifiedSearchRequest.getKey().toString() + "'";
        final SolrAsyncSearchTask asyncSearchTask = new SolrAsyncSearchTask(
                modifiedSearchRequest.getKey(),
                searchName,
                query,
                coprocessorSettingsList,
                modifiedSearchRequest.getDateTimeSettings());

        // Create the search result store.
        final ResultStore resultStore = resultStoreFactory.create(
                searchRequest.getSearchRequestSource(),
                coprocessors);
        resultStore.addHighlights(highlights);

        // Start asynchronous search execution.
        solrSearchExecutor.start(asyncSearchTask, resultStore);

        return resultStore;
    }

    // Refuses a search that Stroom must check a field of, that Solr doesn't store and that isn't extracted, as Stroom
    // has no value of it to check.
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
        final List<String> unfetchable = new SearchExpressionQueryBuilder(
                query.getDataSource(),
                indexFieldCache,
                wordListProvider,
                searchConfig.getMaxBooleanClauseCount(),
                dateTimeSettings)
                .plan()
                .unfetchable(where, extracted, dateTimeSettings);
        if (!unfetchable.isEmpty()) {
            throw new SearchException("Solr can only narrow the conditions on " +
                                      String.join(", ", unfetchable.stream().map(field -> "'" + field + "'").toList()) +
                                      ", so Stroom checks each row, but Solr doesn't store their values and the " +
                                      "rows aren't extracted. Store the fields in Solr, or give the index an " +
                                      "extraction pipeline.");
        }
    }

    /**
     * Compiles the query, extracts terms and then returns them for use in hit
     * highlighting.
     */
    private Set<String> getHighlights(final DocRef indexDocRef,
                                      final IndexFieldCache indexFieldCache,
                                      final ExpressionOperator expression,
                                      final DateTimeSettings dateTimeSettings) {
        Set<String> highlights = Collections.emptySet();

        try {
            // Parse the query.
            final SearchExpressionQueryBuilder searchExpressionQueryBuilder = new SearchExpressionQueryBuilder(
                    indexDocRef,
                    indexFieldCache,
                    wordListProvider,
                    searchConfig.getMaxBooleanClauseCount(),
                    dateTimeSettings);
            final SearchExpressionQuery query = searchExpressionQueryBuilder
                    .buildQuery(expression);

            highlights = query.getTerms();
        } catch (final RuntimeException e) {
            LOGGER.debug(e.getMessage(), e);
        }

        return highlights;
    }

    @Override
    public List<DocRef> getDataSourceDocRefs() {
        return solrIndexStore.list();
    }

    @Override
    public List<DocRef> findDataSourceByName(final String name) {
        return docFinder.findByName(getDataSourceType(), name);
    }

    @Override
    public String getDataSourceType() {
        return SolrIndexDoc.TYPE;
    }
}
