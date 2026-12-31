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

package stroom.search.elastic.search;

import stroom.docref.DocRef;
import stroom.docstore.api.DocFinder;
import stroom.query.api.Query;
import stroom.query.api.SearchRequest;
import stroom.query.api.datasource.ConditionSet;
import stroom.query.api.datasource.DenseVectorFieldConfig;
import stroom.query.api.datasource.DenseVectorFieldConfig.VectorSimilarityFunctionType;
import stroom.query.api.datasource.FieldType;
import stroom.query.api.datasource.FindFieldCriteria;
import stroom.query.api.datasource.IndexField;
import stroom.query.api.datasource.QueryField;
import stroom.query.common.v2.CoprocessorSettings;
import stroom.query.common.v2.CoprocessorsFactory;
import stroom.query.common.v2.CoprocessorsImpl;
import stroom.query.common.v2.DataStoreSettings;
import stroom.query.common.v2.FieldInfoResultPageFactory;
import stroom.query.common.v2.IndexFieldProvider;
import stroom.query.common.v2.ResultStore;
import stroom.query.common.v2.ResultStoreFactory;
import stroom.query.common.v2.SearchProvider;
import stroom.search.elastic.ElasticClientCache;
import stroom.search.elastic.ElasticClusterStore;
import stroom.search.elastic.ElasticIndexCache;
import stroom.search.elastic.ElasticIndexService;
import stroom.search.elastic.ElasticIndexStore;
import stroom.search.elastic.shared.ElasticClusterDoc;
import stroom.search.elastic.shared.ElasticIndexDoc;
import stroom.search.elastic.shared.ElasticIndexField;
import stroom.search.elastic.shared.ElasticIndexFieldSettings;
import stroom.search.elastic.shared.ElasticNativeTypes;
import stroom.search.elastic.shared.UnsupportedTypeException;
import stroom.search.elastic.suggest.ElasticSuggestConfig;
import stroom.security.api.SecurityContext;
import stroom.task.api.TaskContextFactory;
import stroom.util.logging.LambdaLogger;
import stroom.util.logging.LambdaLoggerFactory;
import stroom.util.shared.NullSafe;
import stroom.util.shared.ResultPage;

import co.elastic.clients.elasticsearch.ElasticsearchClient;
import co.elastic.clients.elasticsearch._types.ExpandWildcard;
import co.elastic.clients.elasticsearch._types.mapping.BooleanProperty;
import co.elastic.clients.elasticsearch._types.mapping.DateNanosProperty;
import co.elastic.clients.elasticsearch._types.mapping.DateProperty;
import co.elastic.clients.elasticsearch._types.mapping.DenseVectorElementType;
import co.elastic.clients.elasticsearch._types.mapping.DenseVectorProperty;
import co.elastic.clients.elasticsearch._types.mapping.DenseVectorSimilarity;
import co.elastic.clients.elasticsearch._types.mapping.FieldAliasProperty;
import co.elastic.clients.elasticsearch._types.mapping.FieldMapping;
import co.elastic.clients.elasticsearch._types.mapping.IpProperty;
import co.elastic.clients.elasticsearch._types.mapping.KeywordProperty;
import co.elastic.clients.elasticsearch._types.mapping.NumberPropertyBase;
import co.elastic.clients.elasticsearch._types.mapping.Property;
import co.elastic.clients.elasticsearch._types.mapping.Property.Kind;
import co.elastic.clients.elasticsearch._types.mapping.PropertyBase;
import co.elastic.clients.elasticsearch._types.mapping.TextProperty;
import co.elastic.clients.elasticsearch._types.mapping.TypeMapping;
import co.elastic.clients.elasticsearch.indices.GetMappingRequest;
import co.elastic.clients.elasticsearch.indices.GetMappingResponse;
import co.elastic.clients.json.JsonpMapper;
import co.elastic.clients.json.jackson.Jackson3JsonpMapper;
import jakarta.inject.Inject;
import jakarta.inject.Provider;
import jakarta.json.stream.JsonGenerator;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import java.io.IOException;
import java.io.StringWriter;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.NavigableMap;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.TreeMap;
import java.util.concurrent.Executor;

@SuppressWarnings("unused")
public class ElasticSearchProvider implements SearchProvider, ElasticIndexService, IndexFieldProvider {

    public static final String ENTITY_TYPE = ElasticIndexDoc.TYPE;
    private static final LambdaLogger LOGGER = LambdaLoggerFactory.getLogger(ElasticSearchProvider.class);
    private static final String FIELD_PATH_SEPARATOR = ".";
    private static final JsonpMapper JSONP_MAPPER = new Jackson3JsonpMapper();
    private static final ObjectMapper OBJECT_MAPPER = new ObjectMapper();
    // Mapping parameters not shown as a field's parameters: its type, and its child and multi-fields, which are
    // fields in their own right
    private static final Set<String> EXCLUDED_MAPPING_PARAMETERS = Set.of("type", "properties", "fields");
    // Numeric types are queried alike, so a field mapped to different numeric types doesn't conflict
    private static final Set<FieldType> NUMERIC_FIELD_TYPES = Set.of(
            FieldType.ID, FieldType.INTEGER, FieldType.LONG, FieldType.FLOAT, FieldType.DOUBLE);

    private final ElasticIndexCache elasticIndexCache;
    private final SecurityContext securityContext;
    private final CoprocessorsFactory coprocessorsFactory;
    private final ResultStoreFactory resultStoreFactory;
    private final ElasticClientCache elasticClientCache;
    private final ElasticClusterStore elasticClusterStore;
    private final ElasticIndexStore elasticIndexStore;
    private final ElasticSearchExecutor elasticSearchExecutor;
    private final FieldInfoResultPageFactory fieldInfoResultPageFactory;
    private final DocFinder docFinder;
    private final Provider<ElasticSuggestConfig> elasticSuggestConfigProvider;

    @Inject
    public ElasticSearchProvider(
            final ElasticIndexCache elasticIndexCache,
            final Executor executor,
            final TaskContextFactory taskContextFactory,
            final Provider<ElasticAsyncSearchTaskHandler> elasticAsyncSearchTaskHandlerProvider,
            final CoprocessorsFactory coprocessorsFactory,
            final ResultStoreFactory resultStoreFactory,
            final ElasticClientCache elasticClientCache,
            final ElasticClusterStore elasticClusterStore,
            final ElasticIndexStore elasticIndexStore,
            final SecurityContext securityContext,
            final ElasticSearchExecutor elasticSearchExecutor,
            final FieldInfoResultPageFactory fieldInfoResultPageFactory,
            final DocFinder docFinder,
            final Provider<ElasticSuggestConfig> elasticSuggestConfigProvider) {
        this.elasticIndexCache = elasticIndexCache;
        this.securityContext = securityContext;
        this.coprocessorsFactory = coprocessorsFactory;
        this.resultStoreFactory = resultStoreFactory;
        this.elasticClientCache = elasticClientCache;
        this.elasticClusterStore = elasticClusterStore;
        this.elasticIndexStore = elasticIndexStore;
        this.elasticSearchExecutor = elasticSearchExecutor;
        this.fieldInfoResultPageFactory = fieldInfoResultPageFactory;
        this.docFinder = docFinder;
        this.elasticSuggestConfigProvider = elasticSuggestConfigProvider;
    }

    @Override
    public ResultStore createResultStore(final SearchRequest searchRequest) {
        // ResultStoreManager has written the parameters into the expression, once, as a value with ${ in it
        // would change if they were written in again.
        final SearchRequest modifiedSearchRequest = searchRequest;

        // Get the search.
        final Query query = modifiedSearchRequest.getQuery();

        // Load the index.
        final ElasticIndexDoc index = securityContext.useAsReadResult(() ->
                elasticIndexCache.get(query.getDataSource()));

        // Create a coprocessor settings list.
        final List<CoprocessorSettings> coprocessorSettingsList = coprocessorsFactory
                .createSettings(modifiedSearchRequest);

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
        final ElasticAsyncSearchTask asyncSearchTask = new ElasticAsyncSearchTask(
                modifiedSearchRequest.getKey(),
                searchName,
                query,
                coprocessorSettingsList,
                modifiedSearchRequest.getDateTimeSettings());

        // Create the search result collector.
        final ResultStore resultStore = resultStoreFactory.create(
                searchRequest.getSearchRequestSource(),
                coprocessors);
        elasticSearchExecutor.start(asyncSearchTask, resultStore);
        return resultStore;
    }

    @Override
    public ResultPage<QueryField> getFieldInfo(final FindFieldCriteria criteria) {
        return securityContext.useAsReadResult(() -> {
            final ElasticIndexDoc index = elasticIndexStore.readDocument(criteria.getDataSourceRef());
            if (index == null) {
                return ResultPage.empty();
            }
            final List<QueryField> fields = getDataSourceFields(index);
            return fieldInfoResultPageFactory.create(criteria, fields);
        });
    }

    @Override
    public int getFieldCount(final DocRef docRef) {
        return securityContext.useAsReadResult(() -> {
            final ElasticIndexDoc index = elasticIndexStore.readDocument(docRef);
            return NullSafe.getOrElse(
                    index,
                    this::getDataSourceFields,
                    List::size,
                    0);
        });
    }

    /// Returns the named field, whether or not it is enabled, so query building can say why a field can't be used.
    /// A mapped field takes precedence over a virtual field of the same name.
    @Override
    public IndexField getIndexField(final DocRef docRef, final String fieldName) {
        final ElasticIndexDoc index = elasticIndexStore.readDocument(docRef);
        if (index != null) {
            // Reading the doc from the store has already read its fields from the index mapping
            final List<ElasticIndexField> fields = NullSafe.isEmptyCollection(index.getFields())
                    ? getFields(index)
                    : index.getFields();
            final ElasticIndexField mappedField = fields
                    .stream()
                    .filter(field -> field.getFldName().equals(fieldName))
                    .findFirst()
                    .orElse(null);
            if (mappedField != null) {
                // The field's settings, which aren't in the mapping, say whether a search gives it as a list
                return isManyValues(index, mappedField)
                        ? mappedField.copy().manyValues(true).build()
                        : mappedField;
            }
            final ElasticIndexFieldSettings settings = index.findFieldSettings(fieldName);
            if (settings != null && settings.isVirtual()) {
                return createVirtualField(fieldName);
            }
        }
        return null;
    }

    /// @param fieldName the name of a virtual field
    /// @return a field representing the virtual field, whose values are the names of its groups
    public static ElasticIndexField createVirtualField(final String fieldName) {
        return ElasticIndexField.builder()
                .fldName(fieldName)
                .fldType(FieldType.KEYWORD)
                .indexed(true)
                .virtual(true)
                .build();
    }

    /// A field is enabled unless it, or the field it is a multi-field of, has been disabled.
    ///
    /// @param index the index doc holding the field settings
    /// @param field a field of the index
    /// @return `true` if the field is enabled
    public static boolean isFieldEnabled(final ElasticIndexDoc index, final ElasticIndexField field) {
        if (!index.isFieldEnabled(field.getFldName())) {
            return false;
        }
        final String parent = field.getMultiFieldParent();
        return parent == null || index.isFieldEnabled(parent);
    }

    @Override
    public Optional<DocRef> fetchDefaultExtractionPipeline(final DocRef dataSourceRef) {
        return securityContext.useAsReadResult(() -> {
            final ElasticIndexDoc index = elasticIndexStore.readDocument(dataSourceRef);
            return Optional.ofNullable(index).map(ElasticIndexDoc::getDefaultExtractionPipeline);
        });
    }

    @Override
    public Optional<String> fetchDocumentation(final DocRef docRef) {
        return Optional.ofNullable(elasticIndexStore.readDocument(docRef)).map(ElasticIndexDoc::getDescription);
    }

    @Override
    public Optional<QueryField> getTimeField(final DocRef docRef) {
        return securityContext.useAsReadResult(() -> {
            final ElasticIndexDoc index = elasticIndexStore.readDocument(docRef);
            QueryField timeField = null;
            if (index != null && index.getTimeField() != null && !index.getTimeField().isBlank()) {
                timeField = QueryField.createDate(index.getTimeField());
            }
            return Optional.ofNullable(timeField);
        });
    }

    /// Returns the fields users can see and query: mapped fields that are enabled and have one type across all
    /// source indices, plus enabled virtual fields whose names don't clash with a mapped field.
    @Override
    public List<QueryField> getDataSourceFields(final ElasticIndexDoc index) {
        final Map<String, ElasticIndexField> fieldsMap = getFieldsMap(index);
        // The value picker is only offered when it is enabled
        final boolean valuePickerEnabled = Boolean.TRUE.equals(elasticSuggestConfigProvider.get().getEnabled());
        final List<QueryField> fields = new ArrayList<>();
        for (final ElasticIndexField field : fieldsMap.values()) {
            if (!field.hasTypeConflict() && isFieldEnabled(index, field)) {
                try {
                    fields.add(toDataSourceField(
                            field.getFldType(),
                            field.getNativeType(),
                            field.getFldName(),
                            field.isIndexed(),
                            Boolean.TRUE.equals(field.getSupportsTopValues()),
                            isManyValues(index, field)));
                } catch (final IllegalArgumentException e) {
                    LOGGER.warn(e::getMessage, e);
                }
            }
        }
        for (final ElasticIndexFieldSettings settings : index.getFieldSettings()) {
            final String fieldName = settings.getFieldName();
            if (settings.isVirtual() && settings.isEnabled() && !fieldsMap.containsKey(fieldName)) {
                // The value picker lists a virtual field's groups
                fields.add(QueryField
                        .builder()
                        .fldName(fieldName)
                        .fldType(FieldType.KEYWORD)
                        .conditionSet(ConditionSet.ELASTIC_VIRTUAL)
                        .queryable(true)
                        .supportsTopValues(valuePickerEnabled
                                ? Boolean.TRUE
                                : null)
                        .build());
            }
        }
        fields.sort(Comparator.comparing(QueryField::getFldName, String.CASE_INSENSITIVE_ORDER));
        return fields;
    }

    /**
     * Returns an `AbstractField` instance, based on the field's data type
     */
    private QueryField toDataSourceField(final FieldType elasticIndexFieldType,
                                         final String nativeType,
                                         final String fieldName,
                                         final Boolean isIndexed,
                                         final boolean supportsTopValues,
                                         final boolean manyValues)
            throws IllegalArgumentException {
        final ConditionSet conditionSet = getConditionSet(elasticIndexFieldType, nativeType);
        return QueryField
                .builder()
                .fldName(fieldName)
                .fldType(elasticIndexFieldType)
                .conditionSet(conditionSet)
                // JSON is picked from in a filter, as the index can't search it
                .queryable(isIndexed
                           && !FieldType.NESTED.equals(elasticIndexFieldType)
                           && !FieldType.JSON.equals(elasticIndexFieldType))
                .queryOptionSet(ElasticQueryOptionSets.get(nativeType))
                .supportsTopValues(supportsTopValues
                        ? Boolean.TRUE
                        : null)
                .manyValues(manyValues
                        ? Boolean.TRUE
                        : null)
                .build();
    }

    /// A field gives a list of its values if its settings say a hit can have many, and a `dense_vector` field,
    /// whose value is an array of numbers, always does. A multi-field has the values of the field it belongs to,
    /// so has its setting. A JSON field gives its JSON whole, so never does.
    ///
    /// @param index the index doc holding the field settings
    /// @param field a field of the index
    /// @return `true` if a search gives the field's values as a list
    public static boolean isManyValues(final ElasticIndexDoc index, final ElasticIndexField field) {
        if (FieldType.DENSE_VECTOR.equals(field.getFldType())) {
            return true;
        } else if (FieldType.JSON.equals(field.getFldType())) {
            return false;
        }
        final String parent = field.getMultiFieldParent();
        return hasManyValuesSetting(index, parent == null
                ? field.getFldName()
                : parent);
    }

    private static boolean hasManyValuesSetting(final ElasticIndexDoc index, final String fieldName) {
        final ElasticIndexFieldSettings settings = index.findFieldSettings(fieldName);
        return settings != null && !settings.isVirtual() && settings.isManyValues();
    }

    /**
     * Returns the conditions a field can be queried with. A `version` field holds text, but Elasticsearch orders
     * versions by their precedence, so it can be compared like a number.
     */
    private static ConditionSet getConditionSet(final FieldType elasticIndexFieldType, final String nativeType) {
        if (Kind.Version.jsonValue().equals(nativeType)) {
            return ConditionSet.ELASTIC_NUMERIC;
        }
        return ConditionSet.getElastic(elasticIndexFieldType);
    }

    private String getFieldTypeFromMapping(final String fieldName, final FieldMapping fieldMeta) {
        final Optional<Property> firstFieldMapping = fieldMeta.mapping().values().stream().findFirst();

        if (firstFieldMapping.isPresent()) {
            return firstFieldMapping.get()._kind().jsonValue();
        } else {
            LOGGER.debug(() -> "Mapping properties for field '" + fieldName +
                               "' were in an unrecognised format. Field ignored.");
        }

        return null;
    }

    /// Resolves the mapping that determines a field's type and whether it is indexed.
    /// For an alias field this is the mapping of the field the alias refers to; for any other field it is
    /// the field's own mapping.
    ///
    /// @param fieldName     the full name of the field
    /// @param fieldMeta     the field's own mapping
    /// @param fieldMappings all field mappings for the index, keyed by full field name
    /// @return the effective mapping, or `null` if the field is an alias whose target cannot be found
    private FieldMapping resolveEffectiveFieldMapping(final String fieldName,
                                                      final FieldMapping fieldMeta,
                                                      final Map<String, FieldMapping> fieldMappings) {
        final String nativeType = getFieldTypeFromMapping(fieldName, fieldMeta);
        if (!Kind.Alias.jsonValue().equals(nativeType)) {
            return fieldMeta;
        }

        final String aliasPath = getAliasPathFromMapping(fieldName, fieldMeta);
        final FieldMapping targetFieldMeta = aliasPath != null
                ? fieldMappings.get(aliasPath)
                : null;
        if (targetFieldMeta == null) {
            LOGGER.error("Could not determine mapping type for alias field '{}'", fieldName);
        }
        return targetFieldMeta;
    }

    private String getAliasPathFromMapping(final String fieldName, final FieldMapping fieldMeta) {
        final Optional<Property> firstFieldMapping = fieldMeta.mapping().values().stream().findFirst();

        if (firstFieldMapping.isPresent()) {
            final Object fieldMappingInstance = firstFieldMapping.get()._get();
            if (fieldMappingInstance instanceof FieldAliasProperty) {
                return ((FieldAliasProperty) fieldMappingInstance).path();
            }
        } else {
            LOGGER.debug(() -> "Mapping properties for field '" + fieldName +
                               "' were in an unrecognised format. Field ignored.");
        }

        return null;
    }

    @Override
    public List<ElasticIndexField> getFields(final ElasticIndexDoc index) {
        return new ArrayList<>(getFieldsMap(index).values());
    }

    @Override
    public Map<String, ElasticIndexField> getFieldsMap(final ElasticIndexDoc index) {
        final MappingDetails details = getMappingDetails(index);
        final NavigableMap<String, FieldMapping> fieldMappings = details.mappings();
        final Map<String, ElasticIndexField> fieldsMap = new HashMap<>();

        fieldMappings.forEach((key, fieldMeta) -> {
            try {
                final String fieldName = fieldMeta.fullName();
                final FieldMapping effectiveFieldMeta = resolveEffectiveFieldMapping(
                        fieldName, fieldMeta, fieldMappings);
                if (effectiveFieldMeta == null) {
                    // Alias whose target field could not be found, so ignore
                    return;
                }

                final String nativeType = getFieldTypeFromMapping(key, effectiveFieldMeta);
                if (nativeType == null) {
                    return;
                }
                final boolean indexed = fieldIsIndexed(effectiveFieldMeta);

                final FieldType type = ElasticNativeTypes.fromNativeType(fieldName, nativeType);
                final ElasticIndexField field = ElasticIndexField
                        .builder()
                        .fldName(fieldName)
                        .fldType(type)
                        .nativeType(nativeType)
                        .indexed(indexed)
                        .multiFieldParent(details.multiFieldParents().get(fieldName))
                        .sourceIndices(details.getSourceIndices(fieldName))
                        .conflictingTypes(getConflictingTypes(fieldName, details))
                        .mappingParameters(getMappingParameters(fieldMeta))
                        .denseVectorFieldConfig(getDenseVectorFieldConfig(fieldName, effectiveFieldMeta, details))
                        .build();
                fieldsMap.put(fieldName, field);
            } catch (final UnsupportedTypeException e) {
                LOGGER.debug(e::getMessage, e);
            } catch (final Exception e) {
                LOGGER.error(e::getMessage, e);
            }
        });
        removeJsonHiddenByVirtualFields(index, fieldsMap);

        return withValuePickerAndOptions(fieldsMap);
    }

    /// Takes out each JSON field whose name a virtual field of the index holds. Objects were once not fields, so a
    /// virtual field may have been given an object's name, and it keeps it.
    ///
    /// @param index     The index.
    /// @param fieldsMap The fields of its mapping, by name.
    static void removeJsonHiddenByVirtualFields(final ElasticIndexDoc index,
                                                final Map<String, ElasticIndexField> fieldsMap) {
        for (final ElasticIndexFieldSettings settings : NullSafe.list(index.getFieldSettings())) {
            if (settings.isVirtual()) {
                final ElasticIndexField field = fieldsMap.get(settings.getFieldName());
                if (field != null && FieldType.JSON.equals(field.getFldType())) {
                    fieldsMap.remove(settings.getFieldName());
                }
            }
        }
    }

    /// Adds to each field the query options its terms may set, and whether the value picker can list its values,
    /// which can depend on another field, e.g. the `keyword` multi-field of a `text` field.
    private Map<String, ElasticIndexField> withValuePickerAndOptions(final Map<String, ElasticIndexField> fieldsMap) {
        final boolean valuePickerEnabled = Boolean.TRUE.equals(elasticSuggestConfigProvider.get().getEnabled());
        final Map<String, ElasticIndexField> result = new HashMap<>();
        fieldsMap.forEach((fieldName, field) -> {
            final boolean supportsTopValues = valuePickerEnabled && ElasticTopValues.getAggregationField(
                    fieldName,
                    field.getNativeType(),
                    name -> NullSafe.get(fieldsMap.get(name), ElasticIndexField::getNativeType)) != null;
            result.put(fieldName, field.copy()
                    .queryOptionSet(ElasticQueryOptionSets.get(field.getNativeType()))
                    .supportsTopValues(supportsTopValues)
                    .build());
        });
        return result;
    }

    /// Reads what a vector similarity threshold needs to know about a vector field from its mapping.
    ///
    /// @param fieldMeta The field's mapping, or `null`.
    /// @return The vector field's settings, holding its similarity function, or `null` if the field is
    /// not a vector field. The similarity function is `null` if the vectors are not floats, as the
    /// threshold's scores are worked out for float vectors only.
    static DenseVectorFieldConfig getDenseVectorFieldConfig(final FieldMapping fieldMeta) {
        return getDenseVectorFieldConfig(fieldMeta, false);
    }

    /// Reads what a vector similarity threshold needs to know about a vector field from its mapping,
    /// as [#getDenseVectorFieldConfig(FieldMapping)] does.
    ///
    /// @param fieldMeta         The field's mapping, or `null`.
    /// @param scoredDifferently `true` if the indices the index name matches map the field with
    ///                          different similarity functions or element types, so no one function
    ///                          scores it. The similarity function is then `null`.
    /// @return The vector field's settings, or `null` if the field is not a vector field.
    static DenseVectorFieldConfig getDenseVectorFieldConfig(final FieldMapping fieldMeta,
                                                            final boolean scoredDifferently) {
        final DenseVectorProperty property = getDenseVectorProperty(fieldMeta);
        if (property == null) {
            return null;
        }
        return DenseVectorFieldConfig.builder()
                .vectorSimilarityFunction(scoredDifferently
                        ? null
                        : getVectorSimilarityFunction(property))
                .build();
    }

    /// As [#getDenseVectorFieldConfig(FieldMapping, boolean)], working out whether the indices score the
    /// field differently only for a vector field, as it reads the field's mapping in every index.
    private DenseVectorFieldConfig getDenseVectorFieldConfig(final String fieldName,
                                                             final FieldMapping effectiveFieldMeta,
                                                             final MappingDetails details) {
        if (getDenseVectorProperty(effectiveFieldMeta) == null) {
            return null;
        }
        return getDenseVectorFieldConfig(effectiveFieldMeta, isScoredDifferently(fieldName, details));
    }

    /// Whether the indices behind an index name score a vector field differently: one maps it as a
    /// vector and another does not, such as an alias or a float, or they map it with different
    /// similarity functions or element types. Aliases are followed to their targets in each index.
    ///
    /// @param fieldName The full name of the field.
    /// @param details   The mappings of the indices.
    /// @return `true` if no one similarity function scores the field in every index that holds it.
    private boolean isScoredDifferently(final String fieldName, final MappingDetails details) {
        boolean anyVector = false;
        boolean anyNonVector = false;
        final Set<VectorSimilarityFunctionType> functions = new HashSet<>();
        for (final NavigableMap<String, FieldMapping> indexMappings : details.mappingsByIndex().values()) {
            final FieldMapping fieldMeta = indexMappings.get(fieldName);
            if (fieldMeta != null) {
                final DenseVectorProperty property = getDenseVectorProperty(
                        resolveEffectiveFieldMapping(fieldName, fieldMeta, indexMappings));
                if (property == null) {
                    anyNonVector = true;
                } else {
                    anyVector = true;
                    // A null function, from byte or bit vectors, counts as a function of its own
                    functions.add(getVectorSimilarityFunction(property));
                }
            }
        }
        return anyVector && (anyNonVector || functions.size() > 1);
    }

    private static DenseVectorProperty getDenseVectorProperty(final FieldMapping fieldMeta) {
        return NullSafe.get(fieldMeta, meta -> meta.mapping()
                .values()
                .stream()
                .filter(Property::isDenseVector)
                .map(Property::denseVector)
                .findFirst()
                .orElse(null));
    }

    private static VectorSimilarityFunctionType getVectorSimilarityFunction(final DenseVectorProperty property) {
        final DenseVectorElementType elementType = property.elementType();
        if (elementType != null
            && elementType != DenseVectorElementType.Float
            && elementType != DenseVectorElementType.Bfloat16) {
            return null;
        }
        final DenseVectorSimilarity similarity = property.similarity();
        if (similarity == null) {
            // Elasticsearch's default for float vectors.
            return VectorSimilarityFunctionType.COSINE;
        }
        return switch (similarity) {
            case Cosine -> VectorSimilarityFunctionType.COSINE;
            case DotProduct -> VectorSimilarityFunctionType.DOT_PRODUCT;
            case L2Norm -> VectorSimilarityFunctionType.EUCLIDEAN;
            case MaxInnerProduct -> VectorSimilarityFunctionType.MAXIMUM_INNER_PRODUCT;
        };
    }

    /// @return the native type of the field in each index that holds it, keyed by index name, if the indices
    /// disagree on its type; otherwise `null`
    private Map<String, String> getConflictingTypes(final String fieldName, final MappingDetails details) {
        final Map<String, String> typesByIndex = new TreeMap<>();
        details.mappingsByIndex().forEach((indexName, indexMappings) -> {
            final FieldMapping fieldMeta = indexMappings.get(fieldName);
            if (fieldMeta != null) {
                final FieldMapping effectiveFieldMeta = resolveEffectiveFieldMapping(
                        fieldName, fieldMeta, indexMappings);
                final String nativeType = effectiveFieldMeta == null
                        ? null
                        : getFieldTypeFromMapping(fieldName, effectiveFieldMeta);
                if (nativeType != null) {
                    typesByIndex.put(indexName, nativeType);
                }
            }
        });
        // Native types Stroom queries the same way, such as `integer` and `long` or `keyword` and `wildcard`,
        // don't conflict
        final long distinctTypes = typesByIndex.values()
                .stream()
                .map(nativeType -> getStroomFieldTypeName(fieldName, nativeType))
                .distinct()
                .count();
        return distinctTypes > 1
                ? typesByIndex
                : null;
    }

    /// @return the name of the Stroom field type a native type is queried as, with all numeric types counted as one,
    /// or the native type itself if Stroom doesn't support it
    private static String getStroomFieldTypeName(final String fieldName, final String nativeType) {
        try {
            final FieldType fieldType = ElasticNativeTypes.fromNativeType(fieldName, nativeType);
            return NUMERIC_FIELD_TYPES.contains(fieldType)
                    ? "NUMBER"
                    : fieldType.name();
        } catch (final UnsupportedTypeException | IllegalArgumentException e) {
            return nativeType;
        }
    }

    /// Returns the parameters set in a field's mapping, other than its type and its child and multi-fields, which
    /// are shown separately. The get-mapping API only returns parameters that were set, so these are the
    /// parameters that differ from the defaults.
    ///
    /// @param fieldMeta the field's mapping
    /// @return the parameter values keyed by parameter name, or `null` if they can't be read. A parameter whose
    /// value is an object is listed as one entry per nested value, keyed by its dotted path, e.g.
    /// `index_options.type`. See [#flattenMappingParameter(String, JsonNode, Map)].
    static Map<String, String> getMappingParameters(final FieldMapping fieldMeta) {
        final Optional<Property> property = fieldMeta.mapping().values().stream().findFirst();
        if (property.isEmpty()) {
            return null;
        }
        try {
            return readMappingParameters(property.get());
        } catch (final RuntimeException e) {
            // The parameters are only informative, so a failure to read them must not lose the field
            LOGGER.debug(() -> "Unable to read the mapping parameters of field " + fieldMeta.fullName(), e);
            return null;
        }
    }

    private static Map<String, String> readMappingParameters(final Property property) {
        final StringWriter writer = new StringWriter();
        try (final JsonGenerator generator = JSONP_MAPPER.jsonProvider().createGenerator(writer)) {
            property.serialize(generator, JSONP_MAPPER);
        }
        final Map<String, String> parameters = new TreeMap<>();
        for (final Map.Entry<String, JsonNode> entry : OBJECT_MAPPER.readTree(writer.toString()).properties()) {
            final String name = entry.getKey();
            final JsonNode value = entry.getValue();
            if (!EXCLUDED_MAPPING_PARAMETERS.contains(name)) {
                flattenMappingParameter(name, value, parameters);
            }
        }
        return parameters;
    }

    /// Adds a mapping parameter to a map of key/value line items, so nested settings such as `index_options`
    /// can be listed one option per line:
    ///
    /// - an object adds an entry per member, keyed `key.member`, recursively; an empty object adds `{}`
    /// - an array adds an entry per element, keyed `key[index]`, recursively; an empty array adds `[]`
    /// - a scalar adds its text, without quotes for a string
    ///
    /// @param key        the parameter's name or dotted path
    /// @param value      the parameter's value
    /// @param parameters the map to add the entries to
    static void flattenMappingParameter(final String key,
                                        final JsonNode value,
                                        final Map<String, String> parameters) {
        if (value.isObject()) {
            if (value.isEmpty()) {
                parameters.put(key, "{}");
            } else {
                for (final Map.Entry<String, JsonNode> member : value.properties()) {
                    flattenMappingParameter(key + "." + member.getKey(), member.getValue(), parameters);
                }
            }
        } else if (value.isArray()) {
            if (value.isEmpty()) {
                parameters.put(key, "[]");
            } else {
                for (int i = 0; i < value.size(); i++) {
                    flattenMappingParameter(key + "[" + i + "]", value.get(i), parameters);
                }
            }
        } else {
            parameters.put(key, value.isString()
                    ? value.stringValue()
                    : value.toString());
        }
    }

    /**
     * Tests whether a field has the mapping property `index` set to `true`.
     * This determines whether it is searchable.
     */
    private boolean fieldIsIndexed(final FieldMapping field) {
        try {
            final Map<String, Property> fieldMap = field.mapping();
            final Optional<Property> firstFieldMapping = fieldMap.values().stream().findFirst();
            if (firstFieldMapping.isPresent()) {
                final Object mappingInstance = firstFieldMapping.get()._get();

                // Detect non-indexed fields for common data types. For all others, assume the field is indexed
                if (mappingInstance instanceof KeywordProperty) {
                    return !Boolean.FALSE.equals(((KeywordProperty) mappingInstance).index());
                } else if (mappingInstance instanceof TextProperty) {
                    return !Boolean.FALSE.equals(((TextProperty) mappingInstance).index());
                } else if (mappingInstance instanceof BooleanProperty) {
                    return !Boolean.FALSE.equals(((BooleanProperty) mappingInstance).index());
                } else if (mappingInstance instanceof DateProperty) {
                    return !Boolean.FALSE.equals(((DateProperty) mappingInstance).index());
                } else if (mappingInstance instanceof DateNanosProperty) {
                    return !Boolean.FALSE.equals(((DateNanosProperty) mappingInstance).index());
                } else if (mappingInstance instanceof NumberPropertyBase) {
                    return !Boolean.FALSE.equals(((NumberPropertyBase) mappingInstance).index());
                } else if (mappingInstance instanceof IpProperty) {
                    return !Boolean.FALSE.equals(((IpProperty) mappingInstance).index());
                } else {
                    return true;
                }
            }
        } catch (final Exception e) {
            return false;
        }

        return false;
    }

    private MappingDetails getMappingDetails(final ElasticIndexDoc elasticIndex) {
        MappingDetails result = MappingDetails.empty();

        if (elasticIndex.getClusterRef() != null) {
            try {
                final ElasticClusterDoc elasticCluster = elasticClusterStore.readDocument(elasticIndex.getClusterRef());
                result = elasticClientCache.contextResult(elasticCluster.getConnection(), elasticClient ->
                        getFlattenedFieldMappings(elasticIndex, elasticClient));
            } catch (final RuntimeException e) {
                LOGGER.error(e::getMessage, e);
            }
        }
        return result;
    }

    /**
     * Reads the full, hierarchical mapping for the index and flattens it into a de-duplicated map keyed by
     * full field name.
     * <p>
     * This uses the get-mapping API ({@code _mapping}) rather than the get-field-mapping API
     * ({@code _mapping/field/*}). The latter flattens its response and does not reliably surface
     * {@code nested} (or {@code object}) container fields, which means the nesting structure of the index is
     * lost. The get-mapping API instead returns the complete property tree, from which the container fields
     * and their descendants can be recovered at every level of nesting - a prerequisite for building multi
     * level nested queries and for reading the grouped values back out of nested search hits.
     */
    private static MappingDetails getFlattenedFieldMappings(
            final ElasticIndexDoc elasticIndex,
            final ElasticsearchClient elasticClient) {
        // De-duplicated map keyed by full field name, ordered case-insensitively.
        final NavigableMap<String, FieldMapping> mappings = createFieldMappingMap();
        final Map<String, NavigableMap<String, FieldMapping>> mappingsByIndex = new TreeMap<>();
        final Map<String, String> multiFieldParents = new HashMap<>();

        final String indexName = elasticIndex.getIndexName();
        final GetMappingRequest request = GetMappingRequest.of(r -> r
                .expandWildcards(ExpandWildcard.Open)
                .index(indexName));

        try {
            final GetMappingResponse response = elasticClient.indices().getMapping(request);

            // The response is keyed by concrete index name (a wildcard or alias may resolve to several).
            // Flatten across all matched indices, keeping the first definition seen for any given field name.
            // Each index's own definitions are also kept, to find which indices hold a field and whether they
            // disagree on its type.
            response.mappings().forEach((concreteIndexName, indexMapping) -> {
                final NavigableMap<String, FieldMapping> indexMappings = createFieldMappingMap();
                final TypeMapping typeMapping = indexMapping.mappings();
                if (typeMapping != null && typeMapping.properties() != null) {
                    typeMapping.properties().forEach((fieldName, property) ->
                            registerField(fieldName, property, indexMappings, multiFieldParents));
                }
                mappingsByIndex.put(concreteIndexName, indexMappings);
                indexMappings.forEach(mappings::putIfAbsent);
            });
        } catch (final IOException e) {
            LOGGER.error(e::getMessage, e);
        }

        return new MappingDetails(mappings, mappingsByIndex, multiFieldParents);
    }

    private static NavigableMap<String, FieldMapping> createFieldMappingMap() {
        return new TreeMap<>((o1, o2) -> {
            if (Objects.equals(o1, o2)) {
                return 0;
            }
            if (o2 == null) {
                return 1;
            }

            return o1.compareToIgnoreCase(o2);
        });
    }

    /// Registers a field and, if it is an `object` or `nested` container, recursively registers
    /// each of its descendant fields under their full dotted path. Any multi-fields defined on the field
    /// (e.g. `user.id.keyword`) are also registered.
    ///
    /// Container fields are retained (rather than merely descended into) so that their native type stays
    /// discoverable downstream; this is what allows `nested` containers such as `user` and
    /// `user.address` to be identified when a query targets a deeply nested field like
    /// `user.address.city`. Container types that are not usable as data source fields (e.g. plain
    /// `object`) are filtered out later during native type resolution.
    ///
    /// @param fullName the full (dot-delimited) name of the field
    /// @param property the field's mapping property
    /// @param out      the accumulating map of field name to field mapping
    static void registerField(final String fullName,
                              final Property property,
                              final NavigableMap<String, FieldMapping> out) {
        registerField(fullName, property, out, new HashMap<>());
    }

    /// As [#registerField(String, Property, NavigableMap)], also recording the parent of each multi-field.
    ///
    /// @param fullName          the full (dot-delimited) name of the field
    /// @param property          the field's mapping property
    /// @param out               the accumulating map of field name to field mapping
    /// @param multiFieldParents the accumulating map of multi-field name to the name of the field it belongs to
    static void registerField(final String fullName,
                              final Property property,
                              final NavigableMap<String, FieldMapping> out,
                              final Map<String, String> multiFieldParents) {
        // The synthesised FieldMapping only needs to carry the property; every downstream reader (type
        // resolution, alias lookup, indexed detection) reads the mapping value, not its key.
        out.putIfAbsent(fullName, FieldMapping.of(fm -> fm
                .fullName(fullName)
                .mapping(leafName(fullName), property)));

        // Recurse into the children of object / nested containers, expanding each to its full dotted path.
        getChildProperties(property).forEach((childLeafName, childProperty) ->
                registerField(fullName + FIELD_PATH_SEPARATOR + childLeafName, childProperty, out,
                        multiFieldParents));

        // Register multi-fields (e.g. `title.keyword`). Although they are not part of `_source`, search
        // results are read via the `fields` API, which does return multi-field values, and they are
        // commonly used for exact-match queries against analysed `text` fields.
        getMultiFieldProperties(property).forEach((multiFieldLeafName, multiFieldProperty) -> {
            final String multiFieldName = fullName + FIELD_PATH_SEPARATOR + multiFieldLeafName;
            multiFieldParents.putIfAbsent(multiFieldName, fullName);
            registerField(multiFieldName, multiFieldProperty, out, multiFieldParents);
        });
    }

    /**
     * @return the multi-fields defined on a property (e.g. a `keyword` sub-field of a `text` field), or an
     * empty map if the property has none.
     */
    private static Map<String, Property> getMultiFieldProperties(final Property property) {
        if (property._get() instanceof final PropertyBase propertyBase) {
            return NullSafe.map(propertyBase.fields());
        } else if (property.isMatchOnlyText()) {
            // Not a PropertyBase, though it can have multi-fields, e.g. ECS's `message.keyword`
            return NullSafe.map(property.matchOnlyText().fields());
        }
        return Map.of();
    }

    /**
     * @return the child properties of an {@code object}, {@code nested} or {@code passthrough} container, or an
     * empty map for any other property type (leaf fields, aliases, etc.).
     */
    private static Map<String, Property> getChildProperties(final Property property) {
        if (property.isNested()) {
            return property.nested().properties();
        } else if (property.isObject()) {
            return property.object().properties();
        } else if (property.isPassthrough()) {
            // An object whose fields can also be queried by their leaf names, e.g. OpenTelemetry's
            // `attributes`. We offer them by their full names, like the fields of an object.
            return NullSafe.map(property.passthrough().properties());
        }
        return Map.of();
    }

    private static String leafName(final String fullName) {
        final int idx = fullName.lastIndexOf(FIELD_PATH_SEPARATOR);
        return idx < 0
                ? fullName
                : fullName.substring(idx + FIELD_PATH_SEPARATOR.length());
    }

    @Override
    public List<DocRef> getDataSourceDocRefs() {
        return elasticIndexStore.list();
    }

    @Override
    public List<DocRef> findDataSourceByName(final String name) {
        return docFinder.findByName(getDataSourceType(), name);
    }

    @Override
    public String getDataSourceType() {
        return ElasticIndexDoc.TYPE;
    }

    /// The flattened mappings of every concrete index behind an index doc's index name.
    ///
    /// @param mappings          the first definition seen of each field, keyed by full field name
    /// @param mappingsByIndex   each concrete index's own definitions, keyed by index name then field name
    /// @param multiFieldParents the name of the field each multi-field belongs to, keyed by multi-field name
    private record MappingDetails(NavigableMap<String, FieldMapping> mappings,
                                  Map<String, NavigableMap<String, FieldMapping>> mappingsByIndex,
                                  Map<String, String> multiFieldParents) {

        static MappingDetails empty() {
            return new MappingDetails(new TreeMap<>(), Map.of(), Map.of());
        }

        List<String> getSourceIndices(final String fieldName) {
            return mappingsByIndex.entrySet()
                    .stream()
                    .filter(entry -> entry.getValue().containsKey(fieldName))
                    .map(Map.Entry::getKey)
                    .toList();
        }
    }
}
