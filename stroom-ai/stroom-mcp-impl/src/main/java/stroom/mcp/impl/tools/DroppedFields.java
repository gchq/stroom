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

package stroom.mcp.impl.tools;

import stroom.ai.api.ElasticIgnoredFields;
import stroom.ai.api.ElasticIgnoredFields.Field;
import stroom.ai.api.ElasticIgnoredFields.Result;
import stroom.ai.impl.tools.JsonValues;
import stroom.ai.impl.tools.ToolText;
import stroom.ai.impl.tools.indexing.FieldPlan;
import stroom.ai.impl.tools.indexing.PlannedField;
import stroom.docref.DocRef;
import stroom.util.logging.LambdaLogger;
import stroom.util.logging.LambdaLoggerFactory;
import stroom.util.logging.LogUtil;
import stroom.util.shared.NullSafe;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeSet;
import java.util.stream.Collectors;

/// The fields Elasticsearch left unindexed in an index's documents (its `_ignored` metadata field, read by
/// [ElasticIgnoredFields]), as verify_index and evaluate_pipeline's `index` section report them: each with how many
/// documents dropped it, why, and what to do. A dropped value stays in the document's `_source` but isn't searchable;
/// the document and its other fields are kept.
///
/// Blocking only where a field the plan names was dropped in every document read: the field is then never searchable
/// in them, as if it weren't indexed. A field dropped in some documents only (a value of another type now and then,
/// or a varying name below an object mapped dynamically) is a finding for the user, not a failure: the rest of the
/// documents hold it, and the guards that dropped it are what kept the documents.
final class DroppedFields {

    private static final LambdaLogger LOGGER = LambdaLoggerFactory.getLogger(DroppedFields.class);

    /// The section's key in a tool's result.
    static final String KEY = "dropped_fields";

    private DroppedFields() {
        // Static only.
    }

    /// Reads the dropped fields of an Elastic Index doc's documents and says them.
    ///
    /// @param reader    The reader, or null where Stroom has none (nothing is said).
    /// @param index     The Elastic Index doc.
    /// @param streamIds The streams whose documents are read; empty for every document.
    /// @param plan      The plan the index's fields come from, or null where none is known.
    /// @return The section, or empty where the reader is missing or no document dropped a field.
    static Optional<Map<String, Object>> read(final ElasticIgnoredFields reader,
                                              final DocRef index,
                                              final List<Long> streamIds,
                                              final FieldPlan plan) {
        if (reader == null || index == null) {
            return Optional.empty();
        }
        final Result result;
        try {
            result = reader.read(ElasticIgnoredFields.Request.ofStreams(index, streamIds));
        } catch (final RuntimeException e) {
            LOGGER.debug(() -> LogUtil.message("The dropped fields of {} can't be read: {}", index,
                    e.getMessage()), e);
            final Map<String, Object> unread = new LinkedHashMap<>();
            unread.put("read", false);
            unread.put("why", "The fields Elasticsearch left unindexed (_ignored) can't be read: "
                              + NullSafe.nonBlankStringElse(e.getMessage(), e.getClass().getSimpleName()));
            return Optional.of(unread);
        }
        return said(result, plan);
    }

    /// The section for what was read.
    ///
    /// @param result What was read.
    /// @param plan   The plan the index's fields come from, or null where none is known.
    /// @return `documents`, `documents_dropping`, `fields` (each `field`, `documents`, `why`, `fix`), any `more`,
    /// `blocking` (the plan's fields dropped in every document) and `next`; empty where no document dropped a field.
    static Optional<Map<String, Object>> said(final Result result, final FieldPlan plan) {
        if (result == null || result.ignoredDocuments() == 0 || result.fields().isEmpty()) {
            return Optional.empty();
        }
        final Set<String> named = plan == null
                ? Set.of()
                : plan.leafFields().stream()
                        .filter(field -> !field.isDynamic())
                        .map(PlannedField::name)
                        .collect(Collectors.toSet());
        final List<String> dynamic = plan == null
                ? List.of()
                : plan.leafFields().stream()
                        .filter(PlannedField::isDynamic)
                        .map(PlannedField::name)
                        .toList();
        final List<Map<String, Object>> fields = new ArrayList<>();
        final List<String> blocking = new ArrayList<>();
        for (final Field field : result.fields()) {
            final String under = dynamic.stream()
                    .filter(object -> field.name().startsWith(object + "."))
                    .findFirst()
                    .orElse(null);
            final Map<String, Object> said = new LinkedHashMap<>();
            said.put("field", field.name());
            said.put("documents", field.documents());
            said.put("why", why(field, under));
            said.put("fix", fix(field, under));
            fields.add(said);
            if (field.documents() >= result.documents() && named.contains(field.name())) {
                blocking.add(field.name());
            }
        }
        final Map<String, Object> section = new LinkedHashMap<>();
        section.put("documents", result.documents());
        section.put("documents_dropping", result.ignoredDocuments());
        section.put("fields", fields);
        if (result.more()) {
            section.put("more", "More fields were dropped than the " + ElasticIgnoredFields.MAX_FIELDS
                                + " listed, the commonest first.");
        }
        if (!blocking.isEmpty()) {
            section.put("blocking", blocking);
        }
        section.put("next", "Tell the user which fields Elasticsearch dropped, in how many of the "
                            + result.documents() + " documents, why, and the fix: a dropped value stays in the "
                            + "document's _source but isn't searchable; the document and its other fields are "
                            + "indexed. "
                            + (blocking.isEmpty()
                ? "Not a failure: no field the plan names was dropped in every document."
                : "A failure: " + ToolText.list(blocking) + " (fields the plan names) were dropped in every "
                  + "document, so they are never searchable. Change the plan's type (draft_index_mapping) or the "
                  + "translation, then reindex."));
        return Optional.of(section);
    }

    /// The check verify_index adds when a field the plan names was dropped in every document.
    ///
    /// @param section The section ([#said(Result, FieldPlan)]).
    /// @return The failed check, or empty where nothing blocks.
    /// @param section The fields Elasticsearch dropped, as [#read] gives them, or null.
    /// @return The names of those fields; none where they weren't read.
    static Set<String> named(final Object section) {
        final Set<String> named = new TreeSet<>();
        if (section instanceof final Map<?, ?> map) {
            JsonValues.maps(map.get("fields")).forEach(field -> {
                if (field.get("field") instanceof final String name) {
                    named.add(name);
                }
            });
        }
        return named;
    }

    static Optional<Map<String, Object>> failedCheck(final Map<String, Object> section) {
        if (section == null || !(section.get("blocking") instanceof final List<?> blocking) || blocking.isEmpty()) {
            return Optional.empty();
        }
        final Map<String, Object> check = new LinkedHashMap<>();
        check.put("check", "no field the plan names is dropped by Elasticsearch in every document");
        check.put("dropped", blocking);
        check.put("pass", false);
        check.put("next", "See " + KEY + ": each field's why and fix.");
        return Optional.of(check);
    }

    private static String why(final Field field, final String under) {
        final String below = under == null
                ? ""
                : " It is a name below " + under + ", mapped dynamically by the first value that arrived.";
        return switch (field.cause()) {
            case MALFORMED -> "A type clash: the index maps it as " + field.type() + ", and these documents' values "
                              + "aren't one (dropped by index.mapping.ignore_malformed)." + below;
            case TOO_LONG -> "Too long: the index maps it as " + field.type() + " with ignore_above (its own, or "
                             + "the index's index.mapping.ignore_above), and these documents' values are longer.";
            case PAST_FIELD_LIMIT -> "Past the field limit: the index doesn't map it, as it arrived after the "
                                     + "index's index.mapping.total_fields.limit (1,000 by default) was reached "
                                     + "(dropped by index.mapping.total_fields.ignore_dynamic_beyond_limit)." + below;
            case UNKNOWN -> "Its mapping couldn't be read, so why isn't known." + below;
        };
    }

    private static String fix(final Field field, final String under) {
        return switch (field.cause()) {
            case MALFORMED -> under == null
                    ? "Map the field's type explicitly in the plan as one every value fits (e.g. keyword), or "
                      + "correct the translation where the value is wrong; then reindex."
                    : "Name it in the plan as a field of its own with an explicit type every value fits (e.g. "
                      + "keyword), or correct the translation where the value is wrong; then reindex.";
            case TOO_LONG -> "Raise the field's ignore_above in the index template (or index.mapping.ignore_above, "
                             + "which every keyword and wildcard field without its own takes), or map it as text; "
                             + "then reindex into a new index (the setting is read when an index is made).";
            case PAST_FIELD_LIMIT -> "Raise index.mapping.total_fields.limit in the index template, or write fewer "
                                     + "names (map the varying names' Data more narrowly); then reindex.";
            case UNKNOWN -> "Read the field's mapping (GET <index>/_mapping/field/" + field.name() + ") to see "
                            + "why.";
        };
    }
}
