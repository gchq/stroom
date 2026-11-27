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

import stroom.ai.api.ElasticDocumentPages;
import stroom.docref.DocRef;
import stroom.search.elastic.shared.ElasticIndexDoc;
import stroom.util.logging.LambdaLogger;
import stroom.util.logging.LambdaLoggerFactory;
import stroom.util.shared.NullSafe;

import jakarta.inject.Inject;
import jakarta.inject.Provider;

import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

/// The fields of an Elastic Index whose Elasticsearch type Stroom doesn't map to a field type (decided by the user
/// 2026-11-27): Stroom lists none of them, so no StroomQL search (search_events, run_stroomql, a dashboard) can name
/// them, though ES|QL reads many. describe_data_source lists them, with their type and whether esql_query reads them,
/// so the model knows they exist. Read from the index's mapping; nothing is said where it can't be read.
public class UnmappedFields {

    private static final LambdaLogger LOGGER = LambdaLoggerFactory.getLogger(UnmappedFields.class);

    /// What no search of such a field can be made with.
    static final String STROOMQL = "StroomQL (search_events, run_stroomql, dashboards)";
    /// The most fields listed.
    static final int MAX_LISTED = 200;

    // The types ES|QL reads (checked against Elasticsearch 9.5): spatial types, ranges of dates, histograms and
    // metrics as values of their own type, semantic_text as text, token_count as an integer.
    private static final Set<String> ESQL_READS = Set.of("geo_point", "geo_shape", "point", "shape",
            "semantic_text", "token_count", "date_range", "histogram", "exponential_histogram",
            "aggregate_metric_double");
    // Read by ES|QL as one object: its keys aren't columns of their own.
    static final String FLATTENED = "flattened";
    // The types ES|QL gives as unsupported (checked against Elasticsearch 9.5).
    private static final Set<String> ESQL_CANT_READ = Set.of("search_as_you_type", "completion", "integer_range",
            "long_range", "float_range", "double_range", "ip_range", "sparse_vector", "rank_feature",
            "rank_features", "counted_keyword", "binary", "join", "percolator");

    private final Provider<ElasticDocumentPages> documentsProvider;

    /// @param documentsProvider Reads an Elastic Index's mapping.
    @Inject
    public UnmappedFields(final Provider<ElasticDocumentPages> documentsProvider) {
        this.documentsProvider = documentsProvider;
    }

    /// An Elastic Index's fields whose type Stroom doesn't map, leaving out any Stroom lists under the same name
    /// (whatever its case, as Stroom names fields without regard to case).
    ///
    /// @param index  The data source (Use already checked); none for one that isn't an Elastic Index.
    /// @param listed The names of the fields Stroom lists.
    /// @return Each field's name with its Elasticsearch type, in name order; empty for none, or where the mapping
    /// can't be read.
    public Map<String, String> of(final DocRef index, final Collection<String> listed) {
        if (index == null || !ElasticIndexDoc.TYPE.equals(index.getType())) {
            return Map.of();
        }
        final Map<String, String> read;
        try {
            read = NullSafe.map(documentsProvider.get().unmappedFields(index));
        } catch (final RuntimeException e) {
            // Only informative: a mapping that can't be read loses nothing else.
            LOGGER.debug("No unmapped fields read of {}: {}", index, e.getMessage());
            return Map.of();
        }
        final Set<String> known = NullSafe.collection(listed).stream()
                .filter(NullSafe::isNonBlankString)
                .map(name -> name.toLowerCase(Locale.ROOT))
                .collect(Collectors.toSet());
        final Map<String, String> out = new LinkedHashMap<>();
        read.forEach((name, type) -> {
            if (NullSafe.isNonBlankString(name) && NullSafe.isNonBlankString(type)
                && !known.contains(name.toLowerCase(Locale.ROOT))) {
                out.put(name, type);
            }
        });
        return out;
    }

    /// What describe_data_source says of the fields: a group of its own, a line a field with its Elasticsearch type
    /// and whether esql_query reads it.
    ///
    /// @param fields Each field's name with its Elasticsearch type.
    /// @param esql   True where the cluster takes ES|QL, so esql_query can be named.
    /// @return The group, on lines of its own; empty for no fields.
    public static String note(final Map<String, String> fields, final boolean esql) {
        if (NullSafe.isEmptyMap(fields)) {
            return "";
        }
        final StringBuilder sb = new StringBuilder("\nNot searchable by ").append(STROOMQL)
                .append(", as Stroom doesn't map their Elasticsearch type (").append(fields.size()).append("):\n");
        int listed = 0;
        for (final Map.Entry<String, String> entry : fields.entrySet()) {
            if (listed++ == MAX_LISTED) {
                sb.append("(and ").append(fields.size() - MAX_LISTED).append(" more)\n");
                break;
            }
            sb.append("- ").append(entry.getKey()).append(" (").append(entry.getValue()).append(')');
            final String reading = esqlReading(entry.getValue(), esql);
            if (reading != null) {
                sb.append(": ").append(reading);
            }
            sb.append('\n');
        }
        return sb.toString();
    }

    /// What a field= lookup says of one such field.
    ///
    /// @param type The field's Elasticsearch type.
    /// @param esql True where the cluster takes ES|QL.
    /// @return The field's lines, below its heading.
    public static String described(final String type, final boolean esql) {
        final StringBuilder sb = new StringBuilder("- queryable: no: not searchable by ").append(STROOMQL)
                .append(", as Stroom doesn't map its Elasticsearch type (").append(type).append(")\n");
        final String reading = esqlReading(type, esql);
        if (reading != null) {
            sb.append("- ").append(reading).append('\n');
        }
        return sb.toString();
    }

    /// @param type An Elasticsearch type Stroom doesn't map.
    /// @return True if ES|QL reads a field of the type (a flattened one whole, as one object).
    static boolean readByEsql(final String type) {
        return ESQL_READS.contains(type) || FLATTENED.equals(type);
    }

    /// @param type An Elasticsearch type Stroom doesn't map.
    /// @return True if ES|QL gives a field of the type as unsupported.
    static boolean unreadableByEsql(final String type) {
        return ESQL_CANT_READ.contains(type);
    }

    /// Whether esql_query reads a field of the type.
    ///
    /// @param type An Elasticsearch type Stroom doesn't map.
    /// @param esql True where the cluster takes ES|QL.
    /// @return What to say, or null where nothing is known (or ES|QL can't be used, for a type it reads).
    static String esqlReading(final String type, final boolean esql) {
        if (ESQL_CANT_READ.contains(type)) {
            return "not readable by ES|QL either";
        }
        if (!esql) {
            return null;
        }
        if (FLATTENED.equals(type)) {
            return "esql_query's pipeline reads it whole, as one object (not its keys as columns)";
        }
        return ESQL_READS.contains(type)
                ? "esql_query's pipeline reads it"
                : null;
    }
}
