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
import stroom.ai.impl.tools.JsonValues;
import stroom.ai.impl.tools.ToolArgs;
import stroom.ai.impl.tools.ToolCall;
import stroom.ai.impl.tools.ToolCallContext;
import stroom.ai.impl.tools.ToolDefinition;
import stroom.ai.impl.tools.ToolPermissions;
import stroom.ai.impl.tools.ToolRefusal;
import stroom.ai.impl.tools.ToolResult;
import stroom.ai.impl.tools.ToolSchema.ObjectSchema;
import stroom.ai.impl.tools.ToolText;
import stroom.ai.impl.tools.documents.KeptMapping;
import stroom.ai.impl.tools.generation.MappingValidationException;
import stroom.ai.impl.tools.generation.SharedTemplate;
import stroom.ai.impl.tools.indexing.FieldPlan;
import stroom.ai.impl.tools.indexing.IndexingHelpers;
import stroom.ai.impl.tools.instructions.InstructionRules;
import stroom.ai.impl.tools.instructions.InstructionRules.RequiredImport;
import stroom.ai.impl.tools.validation.EventSchema;
import stroom.ai.shared.AiToolCategory;
import stroom.docref.DocRef;
import stroom.index.shared.LuceneIndexDoc;
import stroom.pipeline.shared.XsltDoc;
import stroom.security.shared.DocumentPermission;
import stroom.util.logging.LambdaLogger;
import stroom.util.logging.LambdaLoggerFactory;
import stroom.util.logging.LogUtil;
import stroom.util.shared.NullSafe;

import jakarta.inject.Inject;
import jakarta.inject.Provider;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

/// `save_xslt` - saves an XSLT written by hand, or an indexing XSLT from its plan: creates it in the build, or replaces
/// the code of one the tools created (on [TranslationDocs]). A translation generated from a mapping is saved by
/// build_translation_xslt.
class SaveXsltTool extends AbstractBuiltInTool {

    private static final LambdaLogger LOGGER = LambdaLoggerFactory.getLogger(SaveXsltTool.class);

    static final String NAME = "save_xslt";
    static final String BUILD_ARG = "build";
    static final String NAME_ARG = "name";
    static final String CODE_ARG = "code";
    static final String INDEX_PLAN_ARG = "index_plan";
    static final String UUID_ARG = "uuid";
    static final String VERSION_ARG = "version";
    static final String CHANGE_ARG = "change";
    static final String DISCARD_HAND_EDIT_ARG = "discard_hand_edit";
    static final String HAND_EDIT_CHOICES_ARG = "hand_edit_choices";
    static final String INDEX_NAME_ARG = "index_name";

    /// What `index_plan` is.
    static final String INDEX_PLAN = "For an indexing XSLT: the field plan draft_index_mapping drafted it from, "
                                     + "kept with the XSLT for the documentation. Omitted with no code: the build's "
                                     + "plan for the index the XSLT's kept plan names, else for index_name, else "
                                     + "for the index the build's index doc was created with, else the latest "
                                     + "drafted.";

    private final TranslationDocs translationDocs;
    private final RequiredImports requiredImports;
    private final IndexingMemory indexingMemory;
    private final EventVersions eventVersions;
    private final WriteGuard guard;
    // Keeps each build's latest index plan; none in tests that make the tool themselves.
    private Provider<IndexPlans> plansProvider;
    // The build's index docs, whose index names say which plan a new indexing XSLT is from; none in tests that
    // make the tool themselves.
    private Provider<BuildIndexes> indexesProvider;
    // An aggregated feed's group's indexing names; none in tests that make the tool themselves.
    private Provider<FeedIndexDecisions> feedIndexesProvider;

    @Inject
    SaveXsltTool(final TranslationDocs translationDocs,
                 final RequiredImports requiredImports,
                 final IndexingMemory indexingMemory,
                 final EventVersions eventVersions,
                 final WriteGuard guard) {
        this.translationDocs = translationDocs;
        this.requiredImports = requiredImports;
        this.indexingMemory = indexingMemory;
        this.eventVersions = eventVersions;
        this.guard = guard;
    }

    /// @param plans Keeps each build's latest index plan (set by injection; none in tests that make the tool
    ///              themselves).
    @Inject
    void setPlans(final Provider<IndexPlans> plans) {
        this.plansProvider = plans;
    }

    /// @param indexes The builds' index docs (set by injection; none in tests that make the tool themselves).
    @Inject
    void setIndexes(final Provider<BuildIndexes> indexes) {
        this.indexesProvider = indexes;
    }

    /// @param feedIndexes An aggregated feed's indexes, whose group's indexing XSLT is named as its pipeline (set by
    ///                    injection; none in tests that make the tool themselves).
    @Inject
    void setFeedIndexes(final Provider<FeedIndexDecisions> feedIndexes) {
        this.feedIndexesProvider = feedIndexes;
    }

    @Override
    public AiToolCategory category() {
        return AiToolCategory.CONTENT;
    }

    @Override
    public boolean isReadOnly() {
        // It creates or changes an XSLT in the build.
        return false;
    }

    @Override
    public boolean changesOnlyItsBuild() {
        // Through WriteGuard, only what is in the build's folder.
        return true;
    }

    @Override
    public ToolPermissions permissions() {
        return ToolPermissions.builder()
                .checksDocuments(DocumentPermission.VIEW, DocumentPermission.EDIT)
                .note("The XSLT is created in the build folder, or changed, as the user, who needs Create there and "
                      + "Edit on it; the XSLTs it imports are read as the user.")
                .build();
    }

    @Override
    public boolean asksConsent() {
        // Its calls may ask the user's consent (Consent), so its definition offers shown_id.
        return true;
    }

    @Override
    public ToolDefinition definition() {
        return ToolDefinition.builder()
                .name(NAME)
                .description(BuildPlan.onboardingLabel(NAME)
                             + "Save an XSLT written by hand, or an indexing XSLT from its plan (index_plan, no "
                             + "code): create it in the build, or with uuid replace the code of one the agent "
                             + "created (including working copies of production XSLTs; prove a hand edit with "
                             + "step_sample and draft_code first). It is checked with check_xslt and not saved if "
                             + "that fails. A translation generated from a mapping is saved by "
                             + "build_translation_xslt (build and name, or uuid), which keeps the mapping with it "
                             + "for the documentation; code saved here over one keeps the mapping, which then no "
                             + "longer says what it writes, and write_documentation won't generate the Field "
                             + "mapping from it: make the change with build_translation_xslt changes= instead "
                             + "(repeat: true for one element per value, data_parent for Data in a named Data). "
                             + "An edit the user made by hand since is kept: code that "
                             + "undoes it is refused, saying what it changed, to carry into the plan; where the "
                             + "plan changes a field the edit changed too, the user is asked whether to keep their "
                             + "edit or use the proposed field.")
                .parameters(ObjectSchema.builder()
                        .addStringProperty(BUILD_ARG, TranslationArgs.BUILD)
                        .addStringProperty(NAME_ARG, TranslationArgs.NAME)
                        .addStringProperty(CODE_ARG, "The complete XSLT, for one written by hand. Omit it to save "
                                                     + "the indexing XSLT generated from the plan (index_plan, or "
                                                     + "the one kept for the session), without it passing through "
                                                     + "you.")
                        .addProperty(INDEX_PLAN_ARG, TranslationArgs.object(INDEX_PLAN))
                        .addStringProperty(INDEX_NAME_ARG, "For a new indexing XSLT from its plan, with no code and "
                                                           + "no index_plan: the index whose plan to save, when "
                                                           + "several were drafted.")
                        .addStringProperty(UUID_ARG, TranslationArgs.UUID)
                        .addStringProperty(VERSION_ARG, TranslationArgs.VERSION)
                        .addStringProperty(CHANGE_ARG, TranslationArgs.CHANGE)
                        .addBooleanProperty(DISCARD_HAND_EDIT_ARG, TranslationArgs.DISCARD_HAND_EDIT)
                        .addProperty(HAND_EDIT_CHOICES_ARG, TranslationArgs.object(TranslationArgs.HAND_EDIT_CHOICES))
                        .build())
                .build();
    }

    @Override
    public ToolResult execute(final ToolCall call, final ToolCallContext context) {
        try {
            return JsonResults.of(save(call, context));
        } catch (final ToolRefusal e) {
            return JsonResults.refused(e);
        }
    }

    private Map<String, Object> save(final ToolCall call, final ToolCallContext context) {
        final String build = stringArg(call, BUILD_ARG);
        final String uuid = stringArg(call, UUID_ARG);
        String code = NullSafe.isBlankString(rawArg(call, CODE_ARG))
                ? null
                : rawArg(call, CODE_ARG);
        FieldPlan indexPlan = TranslationArgs.indexPlan(call);
        if (code == null && indexPlan == null) {
            indexPlan = planToSave(context, uuid, build, stringArg(call, INDEX_NAME_ARG));
        }
        final String said = NullSafe.nonBlankStringElse(stringArg(call, CHANGE_ARG), (uuid != null
                ? "Saved again"
                : "Created") + (indexPlan != null && code == null
                ? " from its index plan"
                : code != null
                        ? " by hand"
                        : ""));
        if (code == null && indexPlan != null) {
            indexPlan = withEventsNamespace(context, indexPlan);
            indexPlan = withCardinality(context, withRequiredImports(context, indexPlan, build, uuid), build);
        }
        if (code == null) {
            code = generated(indexPlan);
        }
        final TranslationDocs.Source source = TranslationDocs.Source.of(indexPlan);
        final Map<String, Object> result;
        if (uuid != null) {
            translationDocs.refuseByStart(build, uuid);
            result = translationDocs.updateXslt(call, context, uuid, code, stringArg(call, VERSION_ARG), source,
                    said, ToolArgs.flag(call, DISCARD_HAND_EDIT_ARG), TranslationArgs.handEditChoices(call));
        } else {
            // An aggregated feed's group's indexing XSLT is named as its indexing pipeline, `<feed> <group> Indexing
            // V1.0` (decided by the user, 2026-12-05), as its events XSLT is named as its events pipeline.
            final String name = indexPlan != null && feedIndexesProvider != null && build != null
                    ? feedIndexesProvider.get().groupIndexingNames(build)
                            .map(FeedIndexDecisions.GroupIndexingNames::pipeline)
                            .orElse(stringArg(call, NAME_ARG))
                    : stringArg(call, NAME_ARG);
            if (build == null || name == null) {
                throw new ToolRefusal("Give build and name for a new XSLT (or uuid to change one the agent "
                                      + "created).");
            }
            result = translationDocs.createXslt(call, context, build, name, code, source, said);
        }
        if (result.containsKey("uuid")) {
            sharedWarnings(context, code, build, uuid, indexPlan, result);
            if (indexPlan != null && plansProvider != null) {
                // The plan saved with the XSLT is the build's latest for its index.
                plansProvider.get().keepForBuild(NullSafe.nonBlankStringElse(build, guard.buildOf(new DocRef(
                        XsltDoc.TYPE, String.valueOf(result.get("uuid")))).orElse(null)), indexPlan);
            }
        }
        return result;
    }

    // The environment's common elements written as its pipelines write them, with their shared templates: said
    // once the XSLT is saved (a question about a hand edit saves nothing, and is returned as it is).
    private void sharedWarnings(final ToolCallContext context,
                                final String code,
                                final String build,
                                final String uuid,
                                final FieldPlan indexPlan,
                                final Map<String, Object> result) {
        final String where = build != null
                ? build
                : guard.buildOf(new DocRef(XsltDoc.TYPE, uuid)).orElse(null);
        final List<String> warnings = translationDocs.sharedWarnings(context.session(), code, where, indexPlan != null
                ? "Indexing"
                : null, indexPlan == null
                ? null
                : at -> indexPlan.fields().stream()
                        .filter(field -> indexPlan.writtenBy(field.name()) == null)
                        .anyMatch(field -> field.name().equals(at) || field.name().startsWith(at + ".")));
        if (!warnings.isEmpty()) {
            final List<Object> all = new ArrayList<>(JsonValues.listOrEmpty(result.get("warnings")));
            all.addAll(warnings);
            result.put("warnings", all);
        }
    }

    /// The indexing XSLT an index plan generates, for a save given no code.
    ///
    /// @param indexPlan The plan, or null.
    /// @return Its XSLT.
    /// @throws ToolRefusal if there is no plan.
    static String generated(final FieldPlan indexPlan) {
        if (indexPlan == null) {
            throw new ToolRefusal("Give code (an XSLT written by hand), or index_plan to save the indexing XSLT "
                                  + "generated from it (no plan is kept to take: draft_index_mapping drafted none in "
                                  + "this session or the build). A translation from a mapping is saved by "
                                  + "build_translation_xslt (build and name, or uuid).");
        }
        return indexPlan.xslt();
    }

    // With no code and no index_plan: the plan draft_index_mapping drafted or amended in this session, for the
    // index the XSLT's kept plan names (else that kept plan, regenerated), or with no XSLT yet, as newPlan finds it.
    private FieldPlan planToSave(final ToolCallContext context,
                                 final String uuid,
                                 final String build,
                                 final String givenIndex) {
        final Map<String, FieldPlan> drafted = indexingMemory.drafted(context.session());
        if (uuid == null) {
            return newPlan(drafted, build, givenIndex);
        }
        final XsltDoc xslt = translationDocs.readXslt(uuid);
        final Optional<KeptMapping.Kept> kept = KeptMapping.readMapping(xslt.getDescription());
        if (kept.isEmpty() || !"index".equals(kept.get().kind())) {
            return null;
        }
        final String indexName = NullSafe.get(kept.get().payload().get("index_name"), String::valueOf);
        final FieldPlan named = drafted.get(indexName);
        if (named != null) {
            return named;
        }
        // The build's latest plan for the index (an amendment made in another session, or before a restart).
        if (plansProvider != null) {
            final Optional<FieldPlan> latest = plansProvider.get().latest(guard.buildOf(new DocRef(XsltDoc.TYPE,
                    uuid)).orElse(null), indexName);
            if (latest.isPresent()) {
                return latest.get();
            }
        }
        try {
            return FieldPlan.fromJson(kept.get().payload());
        } catch (final MappingValidationException e) {
            throw new ToolRefusal("The index plan kept with XSLT '" + xslt.getName() + "' no longer reads: "
                                  + MappingProblems.plainly(e));
        }
    }

    // A new indexing XSLT's plan, given neither code nor plan (seen in chat 211: two drafts in the session, the
    // agent's first index name and the user's, and some 45 calls lost to "drafted several, or none"). The index is
    // the one named, else the one the build's index doc was created with, else the one the build planned last; its
    // plan the build's latest for it, else the session's draft; with no index to go by, the latest drafted.
    private FieldPlan newPlan(final Map<String, FieldPlan> drafted, final String build, final String indexName) {
        final IndexPlans plans = plansProvider == null
                ? null
                : plansProvider.get();
        final List<String> names = new ArrayList<>();
        if (NullSafe.isNonBlankString(indexName)) {
            names.add(indexName.strip());
        } else if (build != null) {
            names.addAll(indexDocNames(build));
            if (plans != null) {
                plans.latestIndexName(build).ifPresent(names::add);
            }
        }
        for (final String name : names) {
            final Optional<FieldPlan> latest = plans == null
                    ? Optional.empty()
                    : plans.latest(build, name);
            if (latest.isPresent()) {
                return latest.get();
            }
            if (drafted.containsKey(name)) {
                return drafted.get(name);
            }
        }
        if (NullSafe.isNonBlankString(indexName)) {
            throw new ToolRefusal("No plan for index '" + indexName.strip() + "' in build " + build
                                  + (drafted.isEmpty()
                    ? ""
                    : " (drafted in this session: " + ToolText.list(List.copyOf(drafted.keySet())) + ")")
                                  + formerNames(build, indexName.strip(), plans));
        }
        // The latest drafted: the session's drafts are kept in the order last drafted or amended.
        final List<FieldPlan> all = List.copyOf(drafted.values());
        return all.isEmpty()
                ? null
                : all.getLast();
    }

    // The names the index had before rename_index, where the build keeps a plan under one (seen in a SAP onboarding
    // test, 2026-12-11: a plan left under the old name read as "No plan for index" for the new one). Else the index
    // the build planned last, where another. Ends with what to do.
    private String formerNames(final String build, final String indexName, final IndexPlans plans) {
        final String toDo = ": draft_index_mapping it first, or give index_name one of those.";
        if (build == null || plans == null) {
            return toDo;
        }
        final List<String> former = new ArrayList<>();
        try {
            if (indexesProvider != null) {
                indexesProvider.get().formerIndexNames(build, indexName).stream()
                        .filter(name -> plans.latest(build, name).isPresent())
                        .forEach(former::add);
            }
        } catch (final RuntimeException e) {
            LOGGER.debug(() -> LogUtil.message("Former names of {} not read: {}", indexName, e.getMessage()), e);
        }
        if (!former.isEmpty()) {
            return ". The index was renamed from '" + String.join("', '", former) + "', whose plan the build "
                   + "keeps: draft_index_mapping with index_name '" + indexName + "' carries it over.";
        }
        return plans.latestIndexName(build)
                .filter(last -> !last.equals(indexName))
                .map(last -> ". The build's latest plan is for '" + last + "'" + toDo)
                .orElse(toDo);
    }

    // The index names the build's index docs were created with: an Elastic Index doc's index name, a Lucene index
    // doc's own name (a Lucene plan's index_name).
    private List<String> indexDocNames(final String build) {
        final List<String> names = new ArrayList<>();
        try {
            if (indexesProvider != null) {
                names.addAll(indexesProvider.get().indexDocs(build).values());
            }
            guard.folderContents(build).stream()
                    .filter(doc -> LuceneIndexDoc.TYPE.equals(doc.type()))
                    .forEach(doc -> names.add(doc.name()));
        } catch (final RuntimeException e) {
            LOGGER.debug(() -> LogUtil.message("Index docs of build {} not read: {}", build, e.getMessage()), e);
        }
        return names;
    }

    // The plan with the namespace of the Events it was drafted from, when the agent's copy left it out: an
    // environment's fork of the event-logging schema has a namespace of its own, and without it the XSLT would read
    // event-logging:3 and match no events.
    private FieldPlan withEventsNamespace(final ToolCallContext context, final FieldPlan plan) {
        if (plan.eventsNamespace() != null || plan.discovery() != null) {
            return plan;
        }
        final FieldPlan drafted = indexingMemory.drafted(context.session()).get(plan.indexName());
        return drafted != null && drafted.eventsNamespace() != null
                ? plan.withEventsNamespace(drafted.eventsNamespace())
                : plan;
    }

    // The imports standing instructions require of indexing XSLTs, added as the generator writes it.
    private FieldPlan withRequiredImports(final ToolCallContext context,
                                          final FieldPlan indexPlan,
                                          final String build,
                                          final String uuid) {
        if (build == null && uuid == null) {
            return indexPlan;
        }
        final String where = build != null
                ? build
                : guard.buildOf(new DocRef(XsltDoc.TYPE, uuid)).orElse(null);
        final Set<String> have = new LinkedHashSet<>(NullSafe.list(indexPlan.imports()));
        NullSafe.list(indexPlan.shared()).stream().map(SharedTemplate::href).forEach(have::add);
        final List<String> required = requiredImports.requiredFor(context.session(), InstructionRules.INDEXING,
                        where, List.of()).stream()
                .map(RequiredImport::href)
                .filter(href -> !have.contains(href))
                .toList();
        if (required.isEmpty()) {
            return indexPlan;
        }
        final List<String> imports = new ArrayList<>(NullSafe.list(indexPlan.imports()));
        imports.addAll(required);
        return withImports(indexPlan, imports);
    }

    // Fields that can hold several values in an event, by the schema: a plan kept before they were marked too.
    private FieldPlan withCardinality(final ToolCallContext context, final FieldPlan indexPlan, final String build) {
        if (indexPlan.discovery() != null) {
            return indexPlan;
        }
        try {
            final EventSchema schema = eventVersions.eventSchema(context, build,
                    eventVersions.chosenOrLatest(context, build));
            return IndexingHelpers.withCardinality(indexPlan, schema);
        } catch (final RuntimeException e) {
            // A Stroom without the schema: nothing marked.
            LOGGER.info(() -> LogUtil.message("Fields not checked for several values: {}", e.getMessage()));
            return indexPlan;
        }
    }

    private static FieldPlan withImports(final FieldPlan plan, final List<String> imports) {
        return new FieldPlan(plan.backend(), plan.indexName(), plan.timeField(), plan.fields(), plan.dropWhen(),
                plan.discovery(), List.copyOf(imports), plan.shared(), plan.subobjects(), plan.convention(),
                plan.customNamespaces(), plan.style(), plan.standIns(), plan.eventsNamespace());
    }
}
