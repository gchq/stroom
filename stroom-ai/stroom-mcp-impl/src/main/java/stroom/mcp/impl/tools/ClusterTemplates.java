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

import stroom.ai.api.ElasticIndexTemplates;
import stroom.ai.api.ElasticIndexTemplates.IndexTemplate;
import stroom.ai.api.ElasticIndexTemplates.IndexTemplates;
import stroom.ai.api.ElasticIndexTemplates.OverlappingTemplate;
import stroom.ai.api.ElasticIndexTemplates.ReadException;
import stroom.ai.api.ElasticIndexTemplates.Status;
import stroom.ai.impl.tools.JsonValues;
import stroom.ai.impl.tools.ToolRefusal;
import stroom.ai.impl.tools.documents.DocumentAccess;
import stroom.ai.impl.tools.documents.KeptMapping;
import stroom.ai.impl.tools.indexing.IndexingHelpers;
import stroom.docref.DocRef;
import stroom.pipeline.shared.PipelineDoc;
import stroom.search.elastic.shared.ElasticIndexDoc;
import stroom.util.logging.LambdaLogger;
import stroom.util.logging.LambdaLoggerFactory;
import stroom.util.logging.LogUtil;
import stroom.util.shared.NullSafe;

import jakarta.inject.Inject;
import jakarta.inject.Provider;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/// Which index template applies, on the cluster, to the index an Elasticsearch indexing pipeline writes to: read by
/// Stroom through the Elastic Index docs naming that index on the pipeline's cluster, as the user, as a search reads
/// them. Before indexing starts, so a template not yet committed is found then rather than by the dynamic mapping the
/// index is made with (otherwise an approval "only once the template is committed" can be accepted early, and
/// documents indexed with a dynamic mapping the template can no longer change).
class ClusterTemplates {

    private static final LambdaLogger LOGGER = LambdaLoggerFactory.getLogger(ClusterTemplates.class);

    private final PipelineIndex pipelineIndex;
    private final DocumentAccess documentAccess;
    private final Provider<ElasticIndexTemplates> elasticIndexTemplatesProvider;

    /// @param pipelineIndex                 Lists the Elastic Index docs.
    /// @param documentAccess                Reads each, checking View.
    /// @param elasticIndexTemplatesProvider Reads the templates that apply to an Elastic Index doc's index.
    @Inject
    ClusterTemplates(final PipelineIndex pipelineIndex,
                     final DocumentAccess documentAccess,
                     final Provider<ElasticIndexTemplates> elasticIndexTemplatesProvider) {
        this.pipelineIndex = pipelineIndex;
        this.documentAccess = documentAccess;
        this.elasticIndexTemplatesProvider = elasticIndexTemplatesProvider;
    }

    /// Reads which index template applies to the pipeline's index on its cluster.
    ///
    /// @param destination Where the pipeline writes ([IndexTemplateAgreements#elasticDestination]).
    /// @return What was read: a template applies (with those that also match), none matches, or it isn't known
    /// (no Elastic Index doc names the index on that cluster, or none could be read), with why.
    OnCluster read(final Map<String, Object> destination) {
        final String index = NullSafe.get(destination.get("index name"), String::valueOf);
        final String cluster = NullSafe.get(destination.get(IndexTemplateAgreements.CLUSTER_UUID), String::valueOf);
        if (NullSafe.isBlankString(index)) {
            return OnCluster.unknown("the pipeline has no indexName");
        }
        final List<ElasticIndexDoc> docs = docsFor(index, cluster);
        if (docs.isEmpty()) {
            return OnCluster.unknown("no Elastic Index doc names '" + index + "' on the pipeline's cluster, so "
                                     + "Stroom can't read the cluster's templates for it");
        }
        final List<String> unknown = new ArrayList<>();
        boolean notFound = false;
        for (final ElasticIndexDoc doc : docs) {
            final IndexTemplate template;
            try {
                final IndexTemplates read = elasticIndexTemplatesProvider.get().read(doc.asDocRef());
                template = read == null
                        ? null
                        : read.indexTemplate();
            } catch (final ReadException e) {
                unknown.add(e.getMessage());
                continue;
            } catch (final RuntimeException e) {
                LOGGER.debug(() -> LogUtil.message("Templates of Elastic Index {} not read: {}", doc.getName(),
                        e.getMessage()));
                unknown.add(NullSafe.nonBlankStringElse(e.getMessage(), e.getClass().getSimpleName()));
                continue;
            }
            if (template == null) {
                unknown.add("no index template was read");
            } else if (template.status() == Status.OK && NullSafe.isNonBlankString(template.name())) {
                return new OnCluster(State.APPLIES, template.name(), template.overlapping().stream()
                        .map(OverlappingTemplate::name)
                        .toList(), doc.getName(), null, template.body());
            } else if (template.status() == Status.NOT_FOUND) {
                notFound = true;
            } else {
                unknown.add(NullSafe.nonBlankStringElse(template.message(), template.status().name()));
            }
        }
        if (notFound) {
            return new OnCluster(State.NONE, null, List.of(), docs.getFirst().getName(), null, null);
        }
        return OnCluster.unknown("Stroom couldn't read the cluster's index templates: " + String.join("; ",
                unknown.stream().distinct().toList()));
    }

    /// Refuses an Elasticsearch indexing run (create_processor_filter, reprocess_streams) while no index template
    /// matching the index is on the cluster, naming the one to commit. An approval saying "only once the template is
    /// committed" can be accepted before it is, leaving the documents indexed with a dynamic mapping the template can
    /// no longer change. Where the cluster's templates can't be
    /// read, nothing is refused: the approval still asks the user.
    ///
    /// @param pipeline    The indexing pipeline, its agreed template in its description.
    /// @param destination Where it writes ([IndexTemplateAgreements#elasticDestination]).
    /// @param tool        The tool to call again once the template is committed.
    /// @throws ToolRefusal when no template matching the index is on the cluster.
    void refuseWithoutTemplate(final PipelineDoc pipeline, final Map<String, Object> destination, final String tool) {
        final OnCluster onCluster = read(destination);
        if (onCluster.state() != State.NONE) {
            return;
        }
        final Map<String, Object> agreed = KeptMapping.readAgreedTemplate(pipeline.getDescription())
                .orElse(Map.of());
        final String devTools = NullSafe.string(NullSafe.get(agreed.get("dev_tools"), String::valueOf));
        final String toCommit = JsonValues.truthy(agreed.get("by_user"))
                ? "the user's own index template (they said it was committed)"
                : "the agreed index template '" + agreed.get("name") + "'" + (devTools.isEmpty()
                        ? ""
                        : " (" + devTools.lines().findFirst().orElse("") + ", the request propose_index_template "
                          + "or check_index_template showed for the cluster admin to copy)");
        throw new ToolRefusal("No index template matching Elasticsearch index '" + destination.get("index name")
                              + "' is on cluster " + destination.get("cluster") + " (read through Elastic Index '"
                              + onCluster.readThrough() + "'): indexing now would make the index with a dynamic "
                              + "mapping that the template can't change later. The cluster admin commits "
                              + toCommit + " first; then " + tool + " again. Nothing was processed.");
    }

    // The Elastic Index docs on the cluster that name the index the pipeline writes to.
    private List<ElasticIndexDoc> docsFor(final String index, final String cluster) {
        final List<ElasticIndexDoc> docs = new ArrayList<>();
        try {
            final List<DocRef> refs = pipelineIndex.list(ElasticIndexDoc.TYPE);
            for (final DocRef ref : refs.subList(0, Math.min(IndexDocs.MAX_ELASTIC_INDEXES,
                    refs.size()))) {
                final Optional<ElasticIndexDoc> doc = read(ref);
                if (doc.isPresent()
                    && NullSafe.isNonBlankString(doc.get().getIndexName())
                    && IndexingHelpers.writesToIndex(index, doc.get().getIndexName())
                    && (cluster == null
                        || doc.get().getClusterRef() == null
                        || cluster.equals(doc.get().getClusterRef().getUuid()))) {
                    docs.add(doc.get());
                }
            }
        } catch (final RuntimeException e) {
            LOGGER.debug(() -> LogUtil.message("Unable to list the Elastic Index docs: {}", e.getMessage()));
        }
        return docs;
    }

    private Optional<ElasticIndexDoc> read(final DocRef ref) {
        try {
            return documentAccess.read(ref, ElasticIndexDoc.class);
        } catch (final RuntimeException e) {
            // One doc gone or unreadable: the others are still read.
            LOGGER.debug(() -> LogUtil.message("Elastic Index doc {} not read: {}", ref.getUuid(), e.getMessage()));
            return Optional.empty();
        }
    }


    // --------------------------------------------------------------------------------


    /// What is known of the index templates on the cluster for the pipeline's index.
    enum State {
        /// An index template applies.
        APPLIES,
        /// No index template matches the index.
        NONE,
        /// Not known.
        UNKNOWN
    }


    // --------------------------------------------------------------------------------


    /// What was read of the cluster's index templates for a pipeline's index.
    ///
    /// @param state       What is known.
    /// @param applies     The template that applies, for [State#APPLIES], else null.
    /// @param overlapping The other templates that match but don't apply, highest priority first.
    /// @param readThrough The Elastic Index doc the templates were read through, or null.
    /// @param why         Why it isn't known, for [State#UNKNOWN], else null.
    /// @param body        The applying template as Elasticsearch returns it (JSON), for [State#APPLIES], else null.
    record OnCluster(State state,
                     String applies,
                     List<String> overlapping,
                     String readThrough,
                     String why,
                     String body) {

        static OnCluster unknown(final String why) {
            return new OnCluster(State.UNKNOWN, null, List.of(), null, why, null);
        }

        /// @param name A template's name.
        /// @return True if the template is on the cluster and matches the index, whether or not it applies.
        boolean matches(final String name) {
            return name != null && (name.equals(applies) || overlapping.contains(name));
        }
    }
}
