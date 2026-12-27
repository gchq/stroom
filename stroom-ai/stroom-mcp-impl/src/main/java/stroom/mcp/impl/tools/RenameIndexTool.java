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

import stroom.ai.impl.tools.AbstractBuiltInTool;
import stroom.ai.impl.tools.ToolCall;
import stroom.ai.impl.tools.ToolCallContext;
import stroom.ai.impl.tools.ToolDefinition;
import stroom.ai.impl.tools.ToolName;
import stroom.ai.impl.tools.ToolPermissions;
import stroom.ai.impl.tools.ToolRefusal;
import stroom.ai.impl.tools.ToolResult;
import stroom.ai.impl.tools.ToolSchema.ObjectSchema;
import stroom.ai.impl.tools.documents.DocumentAccess;
import stroom.ai.impl.tools.documents.KeptMapping;
import stroom.ai.impl.tools.indexing.FieldPlan;
import stroom.ai.impl.tools.indexing.IndexingHelpers;
import stroom.ai.impl.tools.indexing.IndexingHelpers.Destination;
import stroom.ai.impl.tools.processing.ProcessorFilterAccess;
import stroom.ai.shared.AiToolCategory;
import stroom.docref.DocRef;
import stroom.docstore.api.DocumentActionHandler;
import stroom.pipeline.shared.PipelineDoc;
import stroom.search.elastic.shared.ElasticIndexDoc;
import stroom.security.shared.DocumentPermission;
import stroom.util.shared.NullSafe;

import jakarta.inject.Inject;
import jakarta.inject.Provider;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.regex.Pattern;

/// `rename_index` - another Elasticsearch index name wherever the build uses one, when the user asks for it: the
/// build's Elastic Index doc and each of the build's indexing pipelines writing to it, together, once the user confirms
/// in a form. The reply gives what the cluster admin removes for the old name; nothing is written to Elasticsearch.
class RenameIndexTool extends AbstractBuiltInTool {

    static final String INDEX_UUID_ARG = "index_uuid";
    static final String INDEX_NAME_ARG = "index_name";

    private static final Pattern INDEX_NAME = Pattern.compile("^[a-z0-9][a-z0-9._-]*$");

    private final DocumentAccess documentAccess;
    private final WriteGuard guard;
    private final BuildIndexes buildIndexes;
    private final PipelineDocs pipelineDocs;
    private final ProcessorFilterAccess processorFilterAccess;
    private final Consent consent;
    private final BuildPlan plan;
    // Each build's index plans, carried to the new name; none in tests that make the tool themselves.
    private Provider<IndexPlans> plansProvider;
    // Each build's index examples, carried to the new name; none in tests that make the tool themselves.
    private Provider<IndexExamples> examplesProvider;

    @Inject
    RenameIndexTool(final DocumentAccess documentAccess,
                    final WriteGuard guard,
                    final BuildIndexes buildIndexes,
                    final PipelineDocs pipelineDocs,
                    final ProcessorFilterAccess processorFilterAccess,
                    final Consent consent,
                    final BuildPlan plan) {
        super(ToolName.RENAME_INDEX);
        this.documentAccess = documentAccess;
        this.guard = guard;
        this.buildIndexes = buildIndexes;
        this.pipelineDocs = pipelineDocs;
        this.processorFilterAccess = processorFilterAccess;
        this.consent = consent;
        this.plan = plan;
    }

    /// The builds' index plans and examples, carried over to the new index name with the rename (set by
    /// injection; none in tests that make the tool themselves).
    ///
    /// @param plans    Keeps each build's index plans.
    /// @param examples Keeps each build's index examples.
    @Inject
    void setPlans(final Provider<IndexPlans> plans, final Provider<IndexExamples> examples) {
        this.plansProvider = plans;
        this.examplesProvider = examples;
    }

    @Override
    public AiToolCategory category() {
        return AiToolCategory.INDEXING;
    }

    @Override
    public boolean isReadOnly() {
        // It changes the index doc and the build's indexing pipelines.
        return false;
    }

    @Override
    public boolean confirmsItself() {
        // The user confirms the new name, and what changes with it, in a form.
        return true;
    }

    @Override
    public ToolPermissions permissions() {
        return ToolPermissions.builder()
                .checksDocuments(DocumentPermission.VIEW, DocumentPermission.EDIT)
                .note("Only the build's own Elastic Index doc and indexing pipelines are changed, as the user, who "
                      + "needs Edit on each. Nothing is written to Elasticsearch: what the old name left there is "
                      + "for the cluster admin.")
                .build();
    }

    @Override
    public ToolDefinition definition() {
        return ToolDefinition.builder(toolName())
                .description(BuildPlan.onboardingLabel(ToolName.RENAME_INDEX.id())
                             + "Use another Elasticsearch index name wherever the build uses one, when the user asks "
                             + "for it: the Elastic Index doc's index name and that of each of the build's indexing "
                             + "pipelines writing to it, together. Only in a build. The template agreed for the old "
                             + "name doesn't apply to the new one: propose_index_template again (its name and index "
                             + "pattern follow the new name). The build's index plan goes with the name. The user "
                             + "confirms in a form; the reply gives what the cluster admin removes for the old name "
                             + "(its index template, and an index this build wrote to).")
                .parameters(ObjectSchema.builder()
                        .addStringProperty(INDEX_UUID_ARG, "The build's Elastic Index doc.")
                        .addStringProperty(INDEX_NAME_ARG, "The index or data stream name the user wants instead.")
                        .required(INDEX_UUID_ARG, INDEX_NAME_ARG)
                        .build())
                .build();
    }

    @Override
    public ToolResult execute(final ToolCall call, final ToolCallContext context) {
        try {
            final Map<String, Object> result = rename(call, context);
            return UserActionEntries.withActions(JsonResults.of(result), result);
        } catch (final ToolRefusal e) {
            return JsonResults.refused(e);
        }
    }

    private Map<String, Object> rename(final ToolCall call, final ToolCallContext context) {
        final String indexUuid = required(call, INDEX_UUID_ARG);
        final String wanted = NullSafe.string(rawArg(call, INDEX_NAME_ARG));
        final ElasticIndexDoc doc = documentAccess.read(new DocRef(ElasticIndexDoc.TYPE, indexUuid),
                        ElasticIndexDoc.class)
                .orElseThrow(() -> new ToolRefusal(indexUuid + " is not an Elastic Index doc: give the build's "
                                                   + "(folder_contents name='*' types=['ElasticIndex']). A Lucene "
                                                   + "index is named by its doc: nothing to rename."));
        final String build = guard.checkInBuild(context.session(), new DocRef(ElasticIndexDoc.TYPE, indexUuid,
                doc.getName()));
        final String newName = wanted.strip();
        final String old = NullSafe.string(doc.getIndexName());
        if (!INDEX_NAME.matcher(newName).matches() || ".".equals(newName) || "..".equals(newName)) {
            throw new ToolRefusal("'" + newName + "' is not an Elasticsearch index name: lowercase letters, digits, "
                                  + "'-', '_' and '.', not starting with '-', '_' or '+'; no wildcard, space or comma");
        }
        if (newName.equals(old)) {
            final Map<String, Object> result = new LinkedHashMap<>();
            result.put("type", ElasticIndexDoc.TYPE);
            result.put("uuid", indexUuid);
            result.put("name", doc.getName());
            result.put("index name", newName);
            result.put("hint", "The doc already names '" + newName + "': nothing changed.");
            return result;
        }
        final List<Destination> pipelines = buildIndexes.destinations(build).stream()
                .filter(p -> !old.isEmpty() && IndexingHelpers.writesToIndex(p.indexName(), old))
                .toList();
        BuildIndexes.refuseBuiltNames(pipelines);
        final Map<String, DocRef> removals = removals(pipelines, old);
        final Map<String, Object> details = new LinkedHashMap<>();
        details.put("build", build);
        details.put("index doc", doc.getName());
        details.put("index name", "'" + old + "', to be '" + newName + "'");
        details.put("indexing pipelines changed with it", pipelines.isEmpty()
                ? "none in the build yet"
                : pipelines.stream().map(Destination::name).toList());
        details.put("index template", "proposed again for '" + newName + "': the one agreed was for '" + old + "'");
        if (!removals.isEmpty()) {
            details.put("for the cluster admin, once they no longer want them", List.copyOf(removals.keySet()));
        }
        consent.require(call, context.formTitled("Rename the index"),
                Consent.Request.confirmation(ToolName.RENAME_INDEX.id(),
                "Use index name '" + newName + "' instead of '" + old + "'", details));
        final ElasticIndexDoc saved = write(doc.copy().indexName(newName).build());
        for (final Destination pipeline : pipelines) {
            buildIndexes.renameIndex(context.session(), pipeline, old, newName);
        }
        final Optional<String> planCarried = carryPlan(build, old, newName);
        // Each names the pipeline that wrote to the old name, which keeps it, so a client checking an MCP server's
        // requests against Stroom (as the eval scorer, or Stroom AI's chat reading another Stroom) shows it too.
        final List<Map<String, Object>> buttons = new ArrayList<>();
        int n = 0;
        for (final Map.Entry<String, DocRef> removal : removals.entrySet()) {
            n++;
            buttons.add(UserActionEntries.esRequest("remove-old-" + n, removal.getKey(),
                    "No longer used: the build now writes to '" + newName + "'", removal.getValue()));
        }
        final Map<String, Object> result = new LinkedHashMap<>();
        result.put("type", ElasticIndexDoc.TYPE);
        result.put("uuid", saved.getUuid());
        result.put("name", saved.getName());
        result.put("index name", newName);
        result.put("was", old);
        result.put("pipelines", pipelines.stream().map(Destination::name).toList());
        if (!removals.isEmpty()) {
            result.put("for_the_cluster_admin", List.copyOf(removals.keySet()));
        }
        planCarried.ifPresent(said -> result.put("plan", said));
        UserActionEntries.withEntries(result, buttons);
        result.put("hint", "The build now uses '" + newName + "'. " + ToolName.PROPOSE_INDEX_TEMPLATE.id()
                           + " again for it (its name and index pattern follow the new name), with the user's "
                           + "example, and have them confirm it; then index into it: "
                           + ToolName.CREATE_PROCESSOR_FILTER.id() + " for streams the pipeline hasn't processed, "
                           + ToolName.REPROCESS_STREAMS.id() + " for those it has. This build hasn't indexed into '"
                           + newName + "', so no drop is asked for unless the cluster shows it holds documents."
                           + (removals.isEmpty()
                ? ""
                : " Give the user for_the_cluster_admin: what the old name left on the cluster."));
        return plan.withNext(context, build, result);
    }

    // The build's plan for the old index name, under the new one (otherwise, after the rename, save_xslt refuses "No
    // plan for index" for the new name, as plans are kept by index name), with every change made to it, its
    // confirmation where only the name changed, and its example (IndexPlans#carryOver, as draft_index_mapping carries a
    // plan to a new name). What is said of it; empty when the build has no plan for the old name.
    private Optional<String> carryPlan(final String build, final String old, final String newName) {
        if (plansProvider == null || old.isEmpty()) {
            return Optional.empty();
        }
        final IndexPlans plans = plansProvider.get();
        final Optional<FieldPlan> from = plans.latest(build, old)
                .or(() -> Optional.ofNullable(plans.drafted().get(old)));
        if (from.isEmpty()) {
            return Optional.empty();
        }
        final FieldPlan to = from.get().withIndexName(newName);
        final boolean confirmed = plans.carryOver(build, from.get(), to);
        plans.keepInSession(to);
        plans.keepForBuild(build, to);
        if (examplesProvider != null) {
            examplesProvider.get().carryExample(build, old, newName);
        }
        return Optional.of("The plan for '" + old + "', with every change made to it, is now the plan for '"
                           + newName + "'" + (confirmed
                ? ", confirmed as before (only the name changed)"
                : "") + ".");
    }

    // What the old name left on the cluster: the template agreed for it (one the tools proposed), and an index this
    // build's pipelines wrote to; each with the first pipeline it is for.
    private Map<String, DocRef> removals(final List<Destination> pipelines, final String old) {
        final Map<String, DocRef> removals = new LinkedHashMap<>();
        for (final Destination pipeline : pipelines) {
            final PipelineDoc held = pipelineDocs.read(pipeline.uuid());
            final DocRef ref = new DocRef(PipelineDoc.TYPE, pipeline.uuid(), pipeline.name());
            final Map<String, Object> agreed = KeptMapping.readAgreedTemplate(held.getDescription()).orElse(Map.of());
            if (agreed.get("name") != null && !"".equals(agreed.get("name"))
                && !Boolean.TRUE.equals(agreed.get("by_user"))) {
                removals.putIfAbsent("DELETE _index_template/" + agreed.get("name"), ref);
            }
            final ProcessorFilterAccess.Filters filters = processorFilterAccess.filtersOf(ref);
            if (filters != null && !NullSafe.list(filters.filters()).isEmpty()) {
                // Each one request of its own, so each is shown for the cluster admin to copy.
                IndexingRuns.dropRequests(held, old).forEach(drop -> removals.putIfAbsent(drop.request(), ref));
            }
        }
        return removals;
    }

    @SuppressWarnings("unchecked")
    private ElasticIndexDoc write(final ElasticIndexDoc doc) {
        final DocumentActionHandler<ElasticIndexDoc> handler = documentAccess.handler(ElasticIndexDoc.TYPE)
                .orElseThrow(() -> new ToolRefusal("Stroom has no Elastic Index store"));
        return handler.writeDocument(doc);
    }

    private String required(final ToolCall call, final String name) {
        final String value = stringArg(call, name);
        if (value == null) {
            throw new ToolRefusal("Give " + name);
        }
        return value;
    }
}
