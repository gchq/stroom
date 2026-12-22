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

import stroom.ai.impl.tools.JsonValues;
import stroom.ai.impl.tools.ToolName;
import stroom.ai.impl.tools.ToolText;
import stroom.ai.impl.tools.documents.DocumentAccess;
import stroom.ai.impl.tools.documents.KeptMapping;
import stroom.ai.impl.tools.indexing.IndexTemplates;
import stroom.ai.impl.tools.indexing.IndexTemplates.NamedTemplate;
import stroom.ai.impl.tools.processing.MergedPipeline;
import stroom.ai.impl.tools.processing.MergedPipeline.TranslationDoc;
import stroom.ai.impl.tools.sample.ToolJson;
import stroom.docref.DocRef;
import stroom.pipeline.shared.PipelineDoc;
import stroom.pipeline.shared.XsltDoc;
import stroom.util.shared.NullSafe;

import jakarta.inject.Inject;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.stream.Collectors;

/// The Elasticsearch index template agreed with the user for an indexing pipeline: kept in the pipeline's description,
/// for the index and cluster and the indexing XSLT it was agreed against, so the plan and promotion know whether one is
/// agreed for the documents the pipeline's current code writes.
class IndexTemplateAgreements {

    /// The description block an agreed template is kept in.
    // The tools that take going on with the user's own committed template, and how: this text reaches other tools'
    // results too (evaluate_pipeline's), so "call again" would name a tool that doesn't take it.
    private static final String GOING_ON_WITH_THEIRS = ToolName.CREATE_PROCESSOR_FILTER.id() + " or "
                                                       + ToolName.REPROCESS_STREAMS.id() + " with "
                                                       + CreateProcessorFilterTool.TEMPLATE_COMMITTED_BY_USER_ARG
                                                       + "=true";
    static final String AGREED_TEMPLATE = "agreed index template";
    /// The destination's key for its Elastic Cluster doc's UUID.
    static final String CLUSTER_UUID = "cluster uuid";
    /// The agreed template's key for the digest of the indexing XSLT code it was last agreed for.
    static final String XSLT = "xslt";
    /// The agreed template's key for the digests of the earlier code it was agreed for, oldest first: code
    /// reverted to any of these needs no new agreement.
    static final String EARLIER_XSLTS = "earlier_xslts";
    /// How many digests of agreed code are kept with a template, the last one included: enough for a few
    /// reverts, while the description stays small.
    static final int KEPT_DIGESTS = 10;

    private final PipelineShapes pipelineShapes;
    private final DocumentAccess documentAccess;

    /// @param pipelineShapes Reads a pipeline as Stroom runs it.
    /// @param documentAccess Reads its XSLTs and its description, as the user.
    @Inject
    IndexTemplateAgreements(final PipelineShapes pipelineShapes, final DocumentAccess documentAccess) {
        this.pipelineShapes = pipelineShapes;
        this.documentAccess = documentAccess;
    }

    /// @param pipelineUuid A pipeline.
    /// @return The cluster and index name an Elasticsearch indexing pipeline writes to (`index name`, `cluster`,
    /// and the cluster doc's UUID as [#CLUSTER_UUID]); empty for other pipelines.
    /// @throws PipelineUnreadableException if Stroom can't load the pipeline.
    Optional<Map<String, Object>> elasticDestination(final String pipelineUuid) {
        final MergedPipeline merged = pipelineShapes.merged(pipelineUuid);
        final Set<String> elements = merged.elements().entrySet().stream()
                .filter(entry -> "ElasticIndexingFilter".equals(entry.getValue()))
                .map(Map.Entry::getKey)
                .collect(Collectors.toSet());
        if (elements.isEmpty()) {
            return Optional.empty();
        }
        final Map<String, Object> properties = new LinkedHashMap<>();
        merged.properties().forEach((key, value) -> {
            if (elements.contains(key.element())) {
                properties.put(key.name(), value);
            }
        });
        final Map<String, Object> destination = new LinkedHashMap<>();
        destination.put("index name", properties.get("indexName") == null
                ? null
                : String.valueOf(properties.get("indexName")));
        destination.put("cluster", properties.get("cluster") instanceof final Map<?, ?> cluster
                ? NullSafe.get(cluster.get("name"), String::valueOf)
                : null);
        destination.put(CLUSTER_UUID, properties.get("cluster") instanceof final Map<?, ?> cluster
                ? NullSafe.get(cluster.get("uuid"), String::valueOf)
                : null);
        return Optional.of(destination);
    }

    /// @param pipeline    An Elasticsearch indexing pipeline.
    /// @param destination Where it writes, from [#elasticDestination].
    /// @return Why it has no index template agreed with the user for the documents its current code writes, or
    /// empty when it has one.
    Optional<String> agreementProblem(final PipelineDoc pipeline, final Map<String, Object> destination) {
        final Object index = destination.get("index name");
        final Object cluster = destination.get("cluster");
        if (index == null || "".equals(index)) {
            return Optional.of("This Elasticsearch indexing pipeline has no indexName set");
        }
        final Map<String, Object> agreed = KeptMapping.readBlock(pipeline.getDescription(), AGREED_TEMPLATE)
                .orElse(null);
        if (agreed == null || !Objects.equals(agreed.get("index"), index)
            || !Objects.equals(agreed.get("cluster"), cluster)) {
            return Optional.of("No Elasticsearch index template has been agreed with the user for index '" + index
                               + "' (cluster " + cluster + "). Agreeing it is a step of its own, before any "
                               + "indexing: propose_index_template pipeline_uuid=" + pipeline.getUuid() + " with "
                               + "the field plan, the Events streams and example_template= the example index "
                               + "template (or index mapping) the user gave, exactly as they pasted it, with any "
                               + "component templates it is composed of; the user sees it right above a form and "
                               + "confirms it there, in that call. Without forms, if you showed them a template for "
                               + "review (needs_review) and they've replied, that is the same call with "
                               + "reviewed=<its review_id>, nothing left out. Without an example, ask the user for "
                               + "one first. If the user says "
                               + "they've committed a template of their own and want to go on without agreeing one "
                               + "here, call " + GOING_ON_WITH_THEIRS + ": they confirm that in a form (your word "
                               + "for it isn't theirs). Until a template is agreed (or so "
                               + "confirmed), committed and the sample indexed and verified, the build is not "
                               + "ready for promotion.");
        }
        if (!agreedDigests(agreed).contains(indexingXsltDigest(pipeline.getUuid()))) {
            final String devTools = NullSafe.string(NullSafe.get(agreed.get("dev_tools"), String::valueOf));
            return Optional.of("The indexing XSLT changed since index template '" + agreed.get("name") + "' was "
                               + "agreed: check_index_template with it (and its component templates "
                               + ToolText.list(JsonValues.strings(agreed.get("component_templates")))
                               + ") over the Events streams, so "
                               + "the user confirms it again for the documents the pipeline now writes (or, if the "
                               + "user says the template on the cluster is theirs and fits, call "
                               + GOING_ON_WITH_THEIRS + ", which they confirm in a form). The agreed "
                               + "template:\n" + devTools.substring(0, Math.min(4000, devTools.length())));
        }
        return Optional.empty();
    }

    /// @param agreed The agreed template as kept in a pipeline's description (empty for none).
    /// @return The digests of every indexing XSLT code it was agreed for, oldest first and the last agreed last.
    static List<String> agreedDigests(final Map<String, Object> agreed) {
        final List<String> digests = new ArrayList<>(JsonValues.strings(agreed.get(EARLIER_XSLTS)));
        final Object last = agreed.get(XSLT);
        if (last != null) {
            digests.add(String.valueOf(last));
        }
        return digests;
    }

    /// Puts the code a template is now agreed for in what is to be kept for it, with the code the same template
    /// was agreed for before, so an indexing XSLT reverted to code the user had agreed doesn't ask them to
    /// agree it again. Only the last [#KEPT_DIGESTS] are kept. A different template (its name,
    /// request, component templates, index or cluster, or whether it is the user's own) starts afresh: it was never
    /// agreed for the earlier code.
    ///
    /// @param kept   The agreed template kept until now (empty for none).
    /// @param agreed What is to be kept from now on, without the digests; they are put in it.
    /// @param digest The digest of the code it is agreed for now.
    static void putDigests(final Map<String, Object> kept, final Map<String, Object> agreed, final String digest) {
        final List<String> digests = new ArrayList<>();
        if (sameTemplate(kept, agreed)) {
            agreedDigests(kept).stream()
                    .filter(earlier -> !earlier.equals(digest))
                    .forEach(digests::add);
        }
        final List<String> earlier = digests.subList(Math.max(0, digests.size() - (KEPT_DIGESTS - 1)),
                digests.size());
        agreed.put(XSLT, digest);
        if (earlier.isEmpty()) {
            agreed.remove(EARLIER_XSLTS);
        } else {
            agreed.put(EARLIER_XSLTS, new ArrayList<>(earlier));
        }
    }

    // Whether two agreements are of the same template, for the same index and cluster.
    private static boolean sameTemplate(final Map<String, Object> kept, final Map<String, Object> agreed) {
        return !kept.isEmpty()
               && List.of("name", "index", "cluster").stream()
                       .allMatch(key -> JsonValues.text(kept.get(key)).equals(JsonValues.text(agreed.get(key))))
               && request(kept).equals(request(agreed))
               && JsonValues.strings(kept.get("component_templates")).stream().sorted().toList()
                       .equals(JsonValues.strings(agreed.get("component_templates")).stream().sorted().toList())
               && JsonValues.truthy(kept.get("by_user")) == JsonValues.truthy(agreed.get("by_user"));
    }

    // The template's request, however it was laid out: its name and body with sorted keys (as kept, for one that
    // won't parse, or none for the user's own).
    private static String request(final Map<String, Object> agreed) {
        final String devTools = JsonValues.text(agreed.get("dev_tools"));
        try {
            final NamedTemplate parsed = IndexTemplates.parseTemplate(devTools);
            return parsed.name() + "\n" + ToolJson.dumpsSortedKeys(parsed.body());
        } catch (final IllegalArgumentException e) {
            return devTools;
        }
    }

    /// @param pipelineUuid An indexing pipeline.
    /// @return The XSLT code it runs, digested: an index template is agreed for the documents this code writes.
    /// @throws PipelineUnreadableException if Stroom can't load the pipeline.
    String indexingXsltDigest(final String pipelineUuid) {
        return XsltCode.digest(indexingXslts(pipelineUuid).stream()
                .map(XsltCode::normalise)
                .toArray(String[]::new));
    }

    /// @param pipelineUuid An indexing pipeline.
    /// @return The code of each XSLT it runs, in order (empty for one the user can't read).
    /// @throws PipelineUnreadableException if Stroom can't load the pipeline.
    List<String> indexingXslts(final String pipelineUuid) {
        final List<String> parts = new ArrayList<>();
        for (final TranslationDoc entry : pipelineShapes.merged(pipelineUuid).translationDocs(pipelineUuid)) {
            if (XsltDoc.TYPE.equals(entry.doc().getType())) {
                parts.add(documentAccess.read(entry.doc(), XsltDoc.class)
                        .map(XsltDoc::getData)
                        .orElse(""));
            }
        }
        return parts;
    }

    /// @param pipelineUuid A pipeline.
    /// @return It, if the user can read it.
    Optional<PipelineDoc> pipeline(final String pipelineUuid) {
        return documentAccess.read(new DocRef(PipelineDoc.TYPE, pipelineUuid), PipelineDoc.class);
    }
}
