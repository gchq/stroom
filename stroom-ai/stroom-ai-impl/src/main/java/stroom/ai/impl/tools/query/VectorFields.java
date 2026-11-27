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

package stroom.ai.impl.tools.query;

import stroom.ai.impl.tools.documents.DocumentAccess;
import stroom.docref.DocRef;
import stroom.index.shared.IndexFieldImpl;
import stroom.index.shared.IndexResource;
import stroom.query.api.ExpressionTerm.Condition;
import stroom.query.api.datasource.DenseVectorFieldConfig;
import stroom.query.api.datasource.FieldType;
import stroom.query.api.datasource.FindFieldCriteria;
import stroom.query.api.datasource.QueryField;
import stroom.search.elastic.shared.ElasticDenseVectorSettings;
import stroom.search.elastic.shared.ElasticIndexDoc;
import stroom.search.elastic.shared.ElasticIndexField;
import stroom.search.elastic.shared.ElasticIndexFieldSettings;
import stroom.util.logging.LambdaLogger;
import stroom.util.logging.LambdaLoggerFactory;
import stroom.util.logging.LogUtil;
import stroom.util.shared.NullSafe;
import stroom.util.shared.PageRequest;
import stroom.util.shared.ResultPage;

import jakarta.inject.Inject;
import jakarta.inject.Provider;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.stream.Collectors;

/// A Lucene or Elastic index's dense vector fields, as Stroom searches them: a condition on one (`message = "door
/// left open"`) is a semantic search, not a filter. Stroom embeds the text with the field's embedding model and
/// finds the documents nearest it (kNN). Stroom gives them in no order of similarity, and with no score but a rerank
/// model's. The tools don't build vector fields (a site's own
/// indexing XSLT writes them), but describe and search them.
public class VectorFields {

    /// The start of a refusal of searches of vector fields that can't be run as asked.
    public static final String REFUSAL = "These searches can't be run as asked: ";

    private static final LambdaLogger LOGGER = LambdaLoggerFactory.getLogger(VectorFields.class);
    private static final int MAX_FIELDS = 2_000;
    // Lucene's rerank score field for a vector field: its name with this suffix.
    private static final String LUCENE_RERANK_SCORE_SUFFIX = "__rerank_score";
    // Lucene's rerank value field for a vector field (the text its rerank model scores): its name with this suffix.
    // Stroom fills the score only when a query has both.
    private static final String LUCENE_RERANK_VALUE_SUFFIX = "__rerank_value";
    // Elasticsearch's type for a dense vector field.
    private static final String DENSE_VECTOR = "dense_vector";

    private final Provider<IndexResource> indexResourceProvider;
    private final DocumentAccess documentAccess;

    /// @param indexResourceProvider Lists a Lucene index's fields, as the user.
    /// @param documentAccess        Reads an Elastic Index doc, as the user.
    @Inject
    VectorFields(final Provider<IndexResource> indexResourceProvider, final DocumentAccess documentAccess) {
        this.indexResourceProvider = indexResourceProvider;
        this.documentAccess = documentAccess;
    }

    /// @param dataSource A data source.
    /// @return Its dense vector fields by name, if it is a Lucene or Elastic index; none for another data source, or
    /// when they can't be read.
    public Map<String, VectorField> of(final DocRef dataSource) {
        final String backend = MisleadingSearches.backendOf(dataSource).orElse(null);
        try {
            if (MisleadingSearches.ELASTICSEARCH.equals(backend)) {
                return elastic(dataSource);
            } else if (MisleadingSearches.LUCENE.equals(backend)) {
                return lucene(dataSource);
            }
        } catch (final RuntimeException e) {
            // A description of the fields, not a reason for a search not to run.
            LOGGER.debug(() -> LogUtil.message("Vector fields of {} not read: {}", dataSource, e.getMessage()), e);
        }
        return Map.of();
    }

    /// @param fields A data source's fields, as Stroom lists them.
    /// @return The names of its dense vector fields.
    public static Set<String> names(final List<QueryField> fields) {
        return NullSafe.list(fields).stream()
                .filter(field -> field.getFldType() == FieldType.DENSE_VECTOR)
                .map(QueryField::getFldName)
                .collect(Collectors.toCollection(LinkedHashSet::new));
    }

    /// What is wrong with each search of a vector field: Stroom searches one only by EQUALS with text (the documents
    /// nearest it), and only with an embedding model set.
    ///
    /// @param searches The searches.
    /// @param vectors  The data source's vector fields by name.
    /// @return A problem per search that can't be run as asked, saying why.
    public static List<String> problems(final List<MisleadingSearches.Search> searches,
                                        final Map<String, VectorField> vectors) {
        final List<String> problems = new ArrayList<>();
        for (final MisleadingSearches.Search search : NullSafe.list(searches)) {
            final VectorField vector = NullSafe.map(vectors).get(search.field());
            if (vector == null) {
                continue;
            }
            final String value = NullSafe.string(search.value()).strip();
            if (!vector.searchable()) {
                problems.add(search.field() + ": a dense vector field with no embedding model set in its index's "
                             + "field settings, so Stroom can't search it (the user can set one)");
            } else if (search.condition() != Condition.EQUALS) {
                problems.add(search.field() + " " + search.condition().name() + ": a dense vector field is searched "
                             + "by meaning only, with EQUALS and text (" + search.field() + " = \"what to find\": "
                             + "the documents nearest it); no other condition");
            } else if (value.replace("*", "").replace("?", "").isBlank()) {
                problems.add(search.field() + " = '" + value + "': a dense vector field takes text to find the "
                             + "documents nearest it, not a wildcard (it is not a filter)");
            }
        }
        return problems;
    }

    private Map<String, VectorField> elastic(final DocRef dataSource) {
        final ElasticIndexDoc doc = documentAccess.read(dataSource, ElasticIndexDoc.class).orElse(null);
        final Map<String, VectorField> vectors = new LinkedHashMap<>();
        if (doc == null) {
            return vectors;
        }
        for (final ElasticIndexField field : NullSafe.list(doc.getFields())) {
            if (field.getFldType() != FieldType.DENSE_VECTOR
                && !DENSE_VECTOR.equals(field.getNativeType())) {
                continue;
            }
            final Map<String, String> mapping = NullSafe.map(field.getMappingParameters());
            final ElasticDenseVectorSettings settings = NullSafe.get(doc.findFieldSettings(field.getFldName()),
                    ElasticIndexFieldSettings::getDenseVector);
            final DenseVectorFieldConfig config = NullSafe.get(settings, ElasticDenseVectorSettings::getConfig);
            final String rerankScore = NullSafe.get(config, DenseVectorFieldConfig::getRerankModelRef) != null
                    ? NullSafe.get(settings, ElasticDenseVectorSettings::getRerankScoreField)
                    : null;
            vectors.put(field.getFldName(), new VectorField(field.getFldName(), dims(mapping.get("dims")),
                    mapping.get("similarity"), modelName(config), nearest(config), rerankScore,
                    NullSafe.isNonBlankString(rerankScore)
                            ? List.of(rerankScore)
                            : List.of()));
        }
        return vectors;
    }

    private Map<String, VectorField> lucene(final DocRef dataSource) {
        final ResultPage<IndexFieldImpl> found = indexResourceProvider.get().findFields(new FindFieldCriteria(
                new PageRequest(0, MAX_FIELDS), FindFieldCriteria.DEFAULT_SORT_LIST, dataSource, null, null));
        final Map<String, VectorField> vectors = new LinkedHashMap<>();
        final List<IndexFieldImpl> fields = NullSafe.list(NullSafe.get(found, ResultPage::getValues));
        final Set<String> names = fields.stream()
                .map(IndexFieldImpl::getFldName)
                .filter(Objects::nonNull)
                .collect(Collectors.toSet());
        for (final IndexFieldImpl field : fields) {
            if (field.getFldType() != FieldType.DENSE_VECTOR || NullSafe.isEmptyString(field.getFldName())) {
                continue;
            }
            final DenseVectorFieldConfig config = field.getDenseVectorFieldConfig();
            // Lucene's default, as its index writer has it.
            final String similarity = NullSafe.getOrElse(config, DenseVectorFieldConfig::getVectorSimilarityFunction,
                    Enum::name, DenseVectorFieldConfig.VectorSimilarityFunctionType.EUCLIDEAN.name());
            final String rerankScore = NullSafe.get(config, DenseVectorFieldConfig::getRerankModelRef) != null
                    ? field.getFldName() + LUCENE_RERANK_SCORE_SUFFIX
                    : null;
            // The rerank model scores the text of the value field, which the index must hold for Stroom to give a
            // score to sort by.
            final String rerankValue = field.getFldName() + LUCENE_RERANK_VALUE_SUFFIX;
            vectors.put(field.getFldName(), new VectorField(field.getFldName(), null,
                    similarity.toLowerCase(Locale.ROOT), modelName(config), nearest(config), rerankScore,
                    rerankScore != null && names.contains(rerankValue)
                            ? List.of(rerankScore, rerankValue)
                            : List.of()));
        }
        return vectors;
    }

    // The embedding model's name (its uuid if the reference has none), or null for none set.
    private static String modelName(final DenseVectorFieldConfig config) {
        final DocRef model = NullSafe.get(config, DenseVectorFieldConfig::getEmbeddingModelRef);
        if (model == null) {
            return null;
        }
        return NullSafe.nonBlankStringElse(model.getName(), model.getUuid());
    }

    private static int nearest(final DenseVectorFieldConfig config) {
        return NullSafe.getOrElse(config, DenseVectorFieldConfig::getNearestNeighbourCount, 0);
    }

    private static Integer dims(final String text) {
        try {
            return NullSafe.isBlankString(text)
                    ? null
                    : Integer.parseInt(text.strip());
        } catch (final NumberFormatException e) {
            return null;
        }
    }


    // --------------------------------------------------------------------------------


    /// A dense vector field.
    ///
    /// @param name         Its name.
    /// @param dims         Its dimensions, where the mapping says (Elasticsearch); else null.
    /// @param similarity   Its similarity function, or null if not known.
    /// @param model        Its embedding model's name, or null if none is set (it can't be searched).
    /// @param nearest      The nearest neighbours a search finds (k); 0 for the search's default.
    /// @param rerankScore  The field holding each hit's rerank score, where a rerank model is set; else null.
    /// @param rerankSelect The fields a query selects for Stroom to fill each hit's rerank score, the score field
    ///                     first (on Lucene, its value field too); none where Stroom gives no score to sort by.
    public record VectorField(String name,
                              Integer dims,
                              String similarity,
                              String model,
                              int nearest,
                              String rerankScore,
                              List<String> rerankSelect) {

        /// A field with no rerank score to sort by.
        ///
        /// @param name        Its name.
        /// @param dims        Its dimensions, or null.
        /// @param similarity  Its similarity function, or null.
        /// @param model       Its embedding model's name, or null.
        /// @param nearest     The nearest neighbours a search finds (k); 0 for the search's default.
        /// @param rerankScore The field holding each hit's rerank score, or null.
        public VectorField(final String name,
                           final Integer dims,
                           final String similarity,
                           final String model,
                           final int nearest,
                           final String rerankScore) {
            this(name, dims, similarity, model, nearest, rerankScore, List.of());
        }

        /// @param rerankSelect As the record's.
        public VectorField {
            rerankSelect = NullSafe.list(rerankSelect);
        }

        /// @return Whether a query can sort the hits by their rerank score ([#rerankSelect] selected).
        public boolean ranked() {
            return !rerankSelect.isEmpty();
        }

        /// @return Whether Stroom can search it: an embedding model is set.
        public boolean searchable() {
            return NullSafe.isNonBlankString(model);
        }

        /// @return What it is and how a condition on it is searched, in a few words.
        public String describe() {
            return describe(false);
        }

        /// @param rerankOrdered Whether the hits are sorted by their rerank score, highest first.
        /// @return What it is and how a condition on it is searched, in a few words.
        public String describe(final boolean rerankOrdered) {
            final List<String> facts = new ArrayList<>();
            if (dims != null) {
                facts.add(dims + " dims");
            }
            if (NullSafe.isNonBlankString(similarity)) {
                facts.add(similarity);
            }
            if (!searchable()) {
                facts.add("no embedding model set, so it can't be searched");
                return "dense vector (" + String.join(", ", facts) + ")";
            }
            facts.add("embedding model '" + model + "'");
            if (nearest > 0) {
                facts.add(nearest + " nearest neighbours");
            }
            return "dense vector (" + String.join(", ", facts) + "): " + name + " = \"text\" is a semantic search, "
                   + "not a filter: it finds the " + (nearest > 0
                    ? nearest + " "
                    : "") + "documents nearest the text by the model's embeddings, " + (rerankOrdered
                    ? "ordered by the rerank score (" + rerankScore + "), highest first"
                    : "in no order of similarity"
                      + (NullSafe.isNonBlankString(rerankScore)
                    ? " (each hit's rerank score is in " + rerankScore + ": sort by it to rank them)"
                    : " (Stroom gives no similarity score)"));
        }
    }
}
