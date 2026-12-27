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
import stroom.ai.impl.tools.ToolRefusal;
import stroom.ai.impl.tools.documents.KeptMapping;
import stroom.ai.impl.tools.fielddoc.FieldDocs;
import stroom.ai.impl.tools.fielddoc.IndexFieldDocs;
import stroom.ai.impl.tools.indexing.EcsSchema;
import stroom.ai.impl.tools.indexing.FieldPlan;
import stroom.ai.impl.tools.indexing.FieldPlans;
import stroom.ai.impl.tools.indexing.IndexingHelpers;
import stroom.ai.impl.tools.indexing.PlannedField;
import stroom.ai.impl.tools.instructions.AgentKnowledge;
import stroom.ai.impl.tools.sample.ToolJson;
import stroom.ai.impl.tools.validation.EventSchema;
import stroom.ai.impl.tools.validation.HeldSchemas;
import stroom.ai.impl.tools.validation.XsltVersionHistory;
import stroom.docref.DocRef;
import stroom.pipeline.shared.PipelineDoc;
import stroom.pipeline.shared.XsltDoc;
import stroom.util.logging.LambdaLogger;
import stroom.util.logging.LambdaLoggerFactory;
import stroom.util.logging.LogUtil;
import stroom.util.shared.NullSafe;
import stroom.xmlschema.shared.XmlSchemaDoc;

import jakarta.inject.Inject;
import jakarta.inject.Provider;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.function.Predicate;

/// The index plans the indexing tools share: the plan a tool was given, else the build's latest for the index (kept
/// in its record), else the one kept with the pipeline's indexing XSLT, else the one drafted in the session; a plan's
/// repeatable fields marked from the event-logging schema; and what a drafted or amended plan comes back as.
/// save_xslt takes the plans drafted in the session from here.
class IndexPlans {

    private static final LambdaLogger LOGGER = LambdaLoggerFactory.getLogger(IndexPlans.class);
    private static final String STATUS = "status";
    private static final String NEEDS_SHOWING = "needs_showing";
    private static final String TABLE = "table";
    /// How long a plan shown stays in view for its confirmation form: past it, the whole table is shown again right
    /// before the form, as catalogue_event_types does a set (otherwise a form can ask about a table far up the chat).
    static final long SHOWN_FRESH_MS = ShownAgain.SHOWN_FRESH_MS;
    /// What a drafted plan's result says for the agent to act on before the plan is put to the user: the plan's
    /// problems, fields no Events read have, a mixed or unknown convention, core fields mostly empty, sources that miss
    /// the Events' Data, fields the schema has no place for, the old index's fields the draft leaves out, a draft from
    /// Events their translation no longer writes, and warnings.
    static final List<String> AGENT_FIRST = List.of("problems", "fields_not_in_sample", "ecs_check",
            "core_fields_mostly_empty", "data_sources", "fields_not_in_schema", "replaced", "old_events", "warnings");

    private final IndexingMemory memory;
    private final KeptMappings keptMappings;
    private final HeldSchemas heldSchemas;
    private final AgentKnowledge knowledge;
    // The builds' records, where each build's latest plan for an index is kept; none in tests that make this
    // themselves (the session's plans only).
    private Provider<BuildRecords> recordsProvider;
    private Provider<WriteGuard> guardProvider;
    // Keeps the translation mappings each plan was made over; none in tests that make this themselves.
    private Provider<InputDigests> inputDigests;

    /// @param memory       Keeps the plans drafted in the session.
    /// @param keptMappings Reads the plan kept with a pipeline's indexing XSLT.
    /// @param heldSchemas  Gives the event-logging schema, for the fields that hold several values.
    /// @param knowledge    Bundles the ECS schema.
    @Inject
    IndexPlans(final IndexingMemory memory,
               final KeptMappings keptMappings,
               final HeldSchemas heldSchemas,
               final AgentKnowledge knowledge) {
        this.memory = memory;
        this.keptMappings = keptMappings;
        this.heldSchemas = heldSchemas;
        this.knowledge = knowledge;
    }

    /// Where each build's latest plan for an index is kept (set by injection).
    ///
    /// @param records The builds' records.
    /// @param guard   Finds the build a pipeline is in.
    @Inject
    void setBuilds(final Provider<BuildRecords> records, final Provider<WriteGuard> guard) {
        this.recordsProvider = records;
        this.guardProvider = guard;
    }

    /// Where the translation mappings each plan was made over are kept (set by injection), so a plan made before
    /// the translation changed is said to be out of date ([InputDigests]).
    ///
    /// @param inputDigests Keeps the inputs' digests.
    @Inject
    void setInputDigests(final Provider<InputDigests> inputDigests) {
        this.inputDigests = inputDigests;
    }

    /// Keeps the plan as the build's latest for its index, with the translation mappings it was made over, so an
    /// amendment outlives the session and the node. A convenience: a plan that can't be kept is still in the
    /// reply.
    ///
    /// @param build The build, or null (nothing kept).
    /// @param plan  The plan, as drafted, amended or saved.
    void keepForBuild(final String build, final FieldPlan plan) {
        if (recordsProvider == null || NullSafe.isBlankString(build) || plan == null
            || NullSafe.isBlankString(plan.indexName())) {
            return;
        }
        try {
            recordsProvider.get().rememberIndexPlan(build, plan.indexName(), plan.toJson());
            if (inputDigests != null) {
                inputDigests.get().record(build, InputDigests.indexPlan(plan.indexName()), null,
                        List.of(InputDigests.MAPPING));
            }
        } catch (final RuntimeException e) {
            LOGGER.debug(() -> LogUtil.message("Plan for {} not kept in build {}: {}", plan.indexName(), build,
                    e.getMessage()), e);
        }
    }

    /// @param build     The build, or null.
    /// @param indexName The index.
    /// @return The build's latest plan for the index; empty when none is kept (or it no longer reads).
    Optional<FieldPlan> latest(final String build, final String indexName) {
        if (recordsProvider == null) {
            return Optional.empty();
        }
        try {
            return recordsProvider.get().indexPlan(build, indexName).map(FieldPlan::fromJson);
        } catch (final RuntimeException e) {
            LOGGER.debug(() -> LogUtil.message("Build {}'s plan for {} not read: {}", build, indexName,
                    e.getMessage()), e);
            return Optional.empty();
        }
    }

    /// Records that the user confirmed the plan as it is: in the build's record (so another node or session knows),
    /// and this user's memory.
    ///
    /// @param build The build, or null (the user's memory only).
    /// @param plan  The plan confirmed.
    void confirm(final String build, final FieldPlan plan) {
        final String digest = planDigest(plan);
        memory.confirmPlan(plan.indexName(), digest);
        if (recordsProvider == null || NullSafe.isBlankString(build)) {
            return;
        }
        try {
            recordsProvider.get().confirmIndexPlan(build, plan.indexName(), digest);
        } catch (final RuntimeException e) {
            LOGGER.debug(() -> LogUtil.message("Confirmation of {} not kept in build {}: {}", plan.indexName(), build,
                    e.getMessage()), e);
        }
    }

    /// @param build The build, or null.
    /// @param plan  A plan.
    /// @return True if the user confirmed the plan as it is now (its fields as they were shown them).
    boolean confirmed(final String build, final FieldPlan plan) {
        final String digest = planDigest(plan);
        if (memory.planConfirmed(plan.indexName()).filter(digest::equals).isPresent()) {
            return true;
        }
        if (recordsProvider == null || NullSafe.isBlankString(build)) {
            return false;
        }
        try {
            return recordsProvider.get().indexPlanConfirmed(build, plan.indexName()).filter(digest::equals)
                    .isPresent();
        } catch (final RuntimeException e) {
            LOGGER.debug(() -> LogUtil.message("Confirmation of {} not read in build {}: {}", plan.indexName(), build,
                    e.getMessage()), e);
            return false;
        }
    }

    /// @param build The build, or null.
    /// @return The index the build planned last ([BuildRecords#indexPlannedLast]); empty when it keeps no plan.
    Optional<String> latestIndexName(final String build) {
        if (recordsProvider == null) {
            return Optional.empty();
        }
        try {
            return recordsProvider.get().indexPlannedLast(build);
        } catch (final RuntimeException e) {
            LOGGER.debug(() -> LogUtil.message("Build {}'s plans not read: {}", build, e.getMessage()), e);
            return Optional.empty();
        }
    }

    /// The build's latest plan for the index, where it was made before the build's translation mapping last
    /// changed: a draft starts from it ([IndexPlanRedraft]).
    ///
    /// @param build     The build, or null.
    /// @param indexName The index.
    /// @return The plan; empty when none is kept, or it is current (or isn't kept with what it was made over).
    Optional<FieldPlan> latestBehindMapping(final String build, final String indexName) {
        if (inputDigests == null) {
            return Optional.empty();
        }
        try {
            return inputDigests.get().changed(build, InputDigests.indexPlan(indexName), null)
                    .filter(changed -> InputDigests.MAPPING.equals(changed.input()))
                    .flatMap(changed -> latest(build, indexName));
        } catch (final RuntimeException e) {
            LOGGER.debug(() -> LogUtil.message("Build {}'s plan for {} not judged: {}", build, indexName,
                    e.getMessage()), e);
            return Optional.empty();
        }
    }

    /// @param build     The build, or null.
    /// @param indexName The index.
    /// @return The sources the index's latest draft proposed; null when none are kept.
    Set<String> proposedBefore(final String build, final String indexName) {
        if (recordsProvider == null) {
            return null;
        }
        try {
            return recordsProvider.get().indexPlanProposal(build, indexName).orElse(null);
        } catch (final RuntimeException e) {
            LOGGER.debug(() -> LogUtil.message("Build {}'s proposal for {} not read: {}", build, indexName,
                    e.getMessage()), e);
            return null;
        }
    }

    /// The sources a draft proposed for the plan's index that the plan no longer has: the fields the user took out
    /// of the plan (in its form, or by changes=), so the values they read are left out on purpose.
    ///
    /// @param build The build, or null.
    /// @param plan  The plan, or null.
    /// @return The sources, empty when no proposal is kept.
    Set<String> removedSources(final String build, final FieldPlan plan) {
        if (plan == null || NullSafe.isBlankString(build)) {
            return Set.of();
        }
        final Set<String> proposed = proposedBefore(build, plan.indexName());
        if (proposed == null) {
            return Set.of();
        }
        final Set<String> removed = new LinkedHashSet<>(proposed);
        IndexPlanRedraft.sources(plan).forEach(removed::remove);
        return removed;
    }

    /// Keeps the sources a draft proposed for the index, so a plan drafted again knows the fields the user left
    /// out. A convenience: nothing kept is no failure.
    ///
    /// @param build The build, or null (nothing kept).
    /// @param fresh The plan as the tool drafted it, before any earlier plan's choices.
    void keepProposal(final String build, final FieldPlan fresh) {
        if (recordsProvider == null || NullSafe.isBlankString(build) || fresh == null
            || NullSafe.isBlankString(fresh.indexName())) {
            return;
        }
        try {
            recordsProvider.get().rememberIndexPlanProposal(build, fresh.indexName(),
                    IndexPlanRedraft.sources(fresh));
        } catch (final RuntimeException e) {
            LOGGER.debug(() -> LogUtil.message("Proposal for {} not kept in build {}: {}", fresh.indexName(), build,
                    e.getMessage()), e);
        }
    }

    /// The plan a draft under a new index name carries over (otherwise a plan amended and confirmed, then drafted under
    /// the index name the user chose, would come back fresh without the fields added). The same plan is one drafted or
    /// amended in this session from the same Events streams (as a set), for the same backend and under the same
    /// convention (none given counts as the same); of several, the one drafted or amended last. None where the index
    /// has a plan of its own (in the session or the build), nor where the build's translation mapping changed under the
    /// plan (drafted again from it, as before).
    ///
    /// @param build      The build, or null.
    /// @param backend    The backend asked for.
    /// @param convention The convention asked for, or null for none given.
    /// @param indexName  The new index name.
    /// @param streamIds  The Events streams asked for.
    /// @return The plan to carry over, under its old index name; empty for a fresh draft.
    Optional<FieldPlan> toCarryOver(final String build,
                                    final String backend,
                                    final String convention,
                                    final String indexName,
                                    final List<Long> streamIds) {
        if (NullSafe.isBlankString(indexName) || NullSafe.isEmptyCollection(streamIds)) {
            return Optional.empty();
        }
        final Map<String, FieldPlan> drafted = drafted();
        if (drafted.containsKey(indexName) || latest(build, indexName).isPresent()) {
            return Optional.empty();
        }
        final Set<Long> streams = Set.copyOf(streamIds);
        FieldPlan found = null;
        for (final Map.Entry<String, FieldPlan> entry : drafted.entrySet()) {
            final FieldPlan plan = entry.getValue();
            if (plan.discovery() == null
                && plan.backend().equals(backend)
                && (convention == null || convention.equals(plan.convention()))
                && streams.equals(Set.copyOf(memory.planStreams(entry.getKey())))) {
                // The plans are in the order last drafted or amended: the last one stands.
                found = plan;
            }
        }
        return Optional.ofNullable(found)
                .filter(plan -> latestBehindMapping(build, plan.indexName()).isEmpty());
    }

    /// Carries a plan over to its new index name ([#toCarryOver]): what the session knows of it (its Events, the
    /// user's choices, the rows they were shown), the sources its draft proposed, and the user's confirmation. A
    /// confirmation stands under the new name where nothing in the plan but its name changed: the confirmation is
    /// of its fields, and the index name is put to the user in create_index_doc's own form. The plan itself is kept
    /// by the caller, as a draft's is.
    ///
    /// @param build The build, or null.
    /// @param from  The plan under its old index name.
    /// @param to    The plan under its new index name.
    /// @return True if the user had confirmed the plan, and it stands confirmed under the new name (its fields as
    /// they were).
    boolean carryOver(final String build, final FieldPlan from, final FieldPlan to) {
        memory.carryPlan(from.indexName(), to.indexName());
        final Set<String> proposed = proposedBefore(build, from.indexName());
        if (proposed != null && !NullSafe.isBlankString(build)) {
            try {
                recordsProvider.get().rememberIndexPlanProposal(build, to.indexName(), List.copyOf(proposed));
            } catch (final RuntimeException e) {
                LOGGER.debug(() -> LogUtil.message("Proposal for {} not carried to {} in build {}: {}",
                        from.indexName(), to.indexName(), build, e.getMessage()), e);
            }
        }
        final boolean confirmedBefore = confirmed(build, from) && rows(from).equals(rows(to));
        if (confirmedBefore) {
            confirm(build, to);
        }
        return confirmedBefore;
    }

    /// Keeps a plan as this user's latest for its index name in the session's memory, as a draft is kept, for the
    /// tools that take a plan (a plan carried to a new index name by rename_index, which drafts nothing).
    ///
    /// @param plan The plan.
    void keepInSession(final FieldPlan plan) {
        memory.keepPlan(plan);
    }

    /// Where the pipeline's saved indexing XSLT was made from an earlier plan than the build's latest for its index
    /// (amended since by draft_index_mapping changes=, or drafted again).
    ///
    /// @param pipelineUuid An indexing pipeline.
    /// @return What to do: save the XSLT again from the build's plan; empty when it is the build's latest (or either
    /// is missing).
    Optional<String> behind(final String pipelineUuid) {
        if (NullSafe.isBlankString(pipelineUuid) || guardProvider == null) {
            return Optional.empty();
        }
        try {
            final Optional<KeptMappings.KeptXslt> kept = keptMappings.keptXslt(pipelineUuid)
                    .filter(found -> "index".equals(found.kept().kind()));
            if (kept.isEmpty()) {
                return Optional.empty();
            }
            final FieldPlan saved = FieldPlan.fromJson(kept.get().kept().payload());
            final String build = guardProvider.get().buildOf(new DocRef(PipelineDoc.TYPE, pipelineUuid))
                    .orElse(null);
            return latest(build, saved.indexName())
                    .filter(latest -> !same(latest, saved))
                    .map(latest -> "its indexing XSLT '" + kept.get().xslt().getName() + "' was saved from an "
                                   + "earlier plan than the build's latest for index '" + saved.indexName()
                                   + "' (amended or drafted again since): save_xslt uuid="
                                   + kept.get().xslt().getUuid() + " with no code next, which saves it from the "
                                   + "build's plan");
        } catch (final RuntimeException e) {
            LOGGER.debug(() -> LogUtil.message("Plan drift of pipeline {} not checked: {}", pipelineUuid,
                    e.getMessage()), e);
            return Optional.empty();
        }
    }

    /// Where the build's latest plan for the pipeline's index was made before the build's translation mapping last
    /// changed: the Events it indexes may hold fields it doesn't place.
    ///
    /// @param pipelineUuid An indexing pipeline.
    /// @return What to do: draft the plan again over the current Events, and save the XSLT from it; empty when the
    /// plan is current (or isn't kept with what it was made over).
    Optional<String> staleInputs(final String pipelineUuid) {
        if (NullSafe.isBlankString(pipelineUuid) || inputDigests == null) {
            return Optional.empty();
        }
        try {
            final Optional<KeptMappings.KeptXslt> kept = keptMappings.keptXslt(pipelineUuid)
                    .filter(found -> "index".equals(found.kept().kind()));
            if (kept.isEmpty()) {
                return Optional.empty();
            }
            final String indexName = FieldPlan.fromJson(kept.get().kept().payload()).indexName();
            final String build = inputDigests.get().buildOf(pipelineUuid).orElse(null);
            return inputDigests.get().changed(build, InputDigests.indexPlan(indexName), null)
                    .map(changed -> "the index plan for '" + indexName + "' predates " + changed.said()
                                    + ", so the Events may hold fields it doesn't place: draft_index_mapping again "
                                    + "over the current Events (it starts from this plan, the user's choices kept), "
                                    + "then save_xslt uuid=" + kept.get().xslt().getUuid()
                                    + " index_plan=<that plan>");
        } catch (final RuntimeException e) {
            LOGGER.debug(() -> LogUtil.message("Plan inputs of pipeline {} not checked: {}", pipelineUuid,
                    e.getMessage()), e);
            return Optional.empty();
        }
    }

    // Whether two plans are the same plan, as their JSON reads.
    private static boolean same(final FieldPlan one, final FieldPlan other) {
        return ToolJson.dumpsSortedKeys(one.toJson()).equals(ToolJson.dumpsSortedKeys(other.toJson()));
    }

    /// The plan a tool was given, else the build's latest for the pipeline's index ([#keepForBuild]), else the one
    /// kept with the pipeline's indexing XSLT (what it writes), else the one drafted in this session for one of the
    /// index names (or the only one drafted, with no name to go by).
    ///
    /// @param plan         The plan given, or null.
    /// @param indexNames   The index names to go by (nulls ignored).
    /// @param pipelineUuid The indexing pipeline, or null.
    /// @return The plan, or null if there is none to go by.
    FieldPlan given(final FieldPlan plan, final List<String> indexNames, final String pipelineUuid) {
        if (plan != null) {
            return plan;
        }
        final FieldPlan kept = kept(pipelineUuid).orElse(null);
        return IndexingHelpers.planGiven(null, latestFor(pipelineUuid, kept, indexNames), kept, drafted(),
                indexNames);
    }

    // The build's latest plan for the pipeline's index: the one its kept plan names, else the first name given.
    private FieldPlan latestFor(final String pipelineUuid, final FieldPlan kept, final List<String> indexNames) {
        if (NullSafe.isBlankString(pipelineUuid) || guardProvider == null) {
            return null;
        }
        final String index = kept != null
                ? kept.indexName()
                : indexNames.stream().filter(NullSafe::isNonBlankString).findFirst().orElse(null);
        if (index == null) {
            return null;
        }
        try {
            final String build = guardProvider.get().buildOf(new DocRef(PipelineDoc.TYPE, pipelineUuid))
                    .orElse(null);
            return latest(build, index).orElse(null);
        } catch (final RuntimeException e) {
            LOGGER.debug(() -> LogUtil.message("Build of pipeline {} not found: {}", pipelineUuid, e.getMessage()));
            return null;
        }
    }

    /// Where the pipeline's indexing XSLT was edited by hand since it was saved from the plan kept with it (in Stroom,
    /// or saved as written by hand with save_xslt), and differs from what that plan generates: the plan no longer
    /// says what the XSLT writes, so it is stale for counting what the index must hold.
    ///
    /// @param pipelineUuid An indexing pipeline, or null.
    /// @return Why the kept plan is stale; empty when the XSLT is what its plan generates, or that isn't known.
    Optional<String> handEdited(final String pipelineUuid) {
        if (NullSafe.isBlankString(pipelineUuid)) {
            return Optional.empty();
        }
        try {
            return keptMappings.keptXslt(pipelineUuid)
                    .filter(found -> "index".equals(found.kept().kind()))
                    .flatMap(IndexPlans::handEdited);
        } catch (final RuntimeException e) {
            LOGGER.debug(() -> LogUtil.message("Hand edits of pipeline {} not checked: {}", pipelineUuid,
                    e.getMessage()), e);
            return Optional.empty();
        }
    }

    /// As [#handEdited(String)], for an index plan kept with its XSLT.
    ///
    /// @param kept The index plan, with the XSLT it is kept with.
    /// @return Why the plan is stale; empty when the XSLT is what its plan generates, or that isn't known (no
    ///         record of how the XSLT was saved).
    static Optional<String> handEdited(final KeptMappings.KeptXslt kept) {
        final XsltDoc xslt = kept.xslt();
        final String code = NullSafe.string(xslt.getData());
        if (!Optional.of(false).equals(XsltVersionHistory.asGenerated(xslt.getDescription(), code))) {
            return Optional.empty();
        }
        final String generated = FieldPlan.fromJson(kept.kept().payload()).xslt();
        if (XsltCode.normalise(generated).equals(XsltCode.normalise(code))) {
            return Optional.empty();
        }
        return Optional.of("its indexing XSLT '" + xslt.getName() + "' was edited by hand since it was saved from "
                           + "the plan kept with it, and differs from what that plan generates");
    }

    /// @param pipelineUuid An indexing pipeline, or null.
    /// @return The plan kept with its own XSLT, if it has one (none for a pipeline that can't be read).
    Optional<FieldPlan> kept(final String pipelineUuid) {
        if (NullSafe.isBlankString(pipelineUuid)) {
            return Optional.empty();
        }
        try {
            final Optional<KeptMapping.Kept> kept = keptMappings.keptMapping(pipelineUuid);
            return kept.filter(mapping -> "index".equals(mapping.kind()))
                    .map(mapping -> FieldPlan.fromJson(mapping.payload()));
        } catch (final RuntimeException e) {
            LOGGER.debug(() -> LogUtil.message("No plan read from pipeline {}: {}", pipelineUuid, e.getMessage()));
            return Optional.empty();
        }
    }

    /// @return The plans draft_index_mapping drafted or amended in this session, by index name (one that no
    /// longer reads as a plan is left out).
    Map<String, FieldPlan> drafted() {
        final Map<String, FieldPlan> out = new LinkedHashMap<>();
        memory.plans().forEach((index, json) -> {
            try {
                out.put(index, FieldPlan.fromJson(json));
            } catch (final RuntimeException e) {
                LOGGER.debug(() -> LogUtil.message("Drafted plan for {} not read: {}", index, e.getMessage()));
            }
        });
        return out;
    }

    /// The plan with each field whose source can hold several values in one event (a repeatable element on its
    /// path, by the event-logging schema: Data, say) marked multiple, so the indexing XSLT writes them all. Written
    /// with value-of, two ports would be indexed as the one number "80 443", two tags as "a b". Unmarked when the
    /// schema can't be read: the fields are then written as single values, as before.
    ///
    /// @param plan A plan.
    /// @return It, its repeatable fields marked.
    FieldPlan withCardinality(final FieldPlan plan) {
        if (plan.discovery() != null) {
            return plan;
        }
        final EventSchema schema = eventSchema(plan);
        return schema == null
                ? plan
                : IndexingHelpers.withCardinality(plan, schema);
    }

    // The schema of the Events a plan reads: for a fork's namespace, the fork's own (it may add elements, e.g. an
    // activity of its own); else the newest event-logging version held, not yet the build's chosen one (which the
    // translation tools keep). Null for a Stroom without it.
    private EventSchema eventSchema(final FieldPlan plan) {
        try {
            if (plan.eventsNamespace() != null) {
                final List<XmlSchemaDoc> forks = heldSchemas.forksIn(plan.eventsNamespace());
                return forks.isEmpty()
                        ? null
                        : heldSchemas.eventSchema(forks.getFirst());
            }
            return heldSchemas.eventSchema(heldSchemas.chosenOrLatest(null));
        } catch (final RuntimeException e) {
            LOGGER.info(() -> LogUtil.message("Plan's fields not checked against the schema: {}", e.getMessage()));
            return null;
        }
    }

    /// The plan with the convention it was drafted under, when the agent's copy left it out (it decides whether the
    /// template composes ecs@mappings): taken from the plan kept with the pipeline, or drafted this session for the
    /// index.
    ///
    /// @param plan         The plan given.
    /// @param pipelineUuid The indexing pipeline.
    /// @return The plan, with the convention it was drafted under.
    FieldPlan withConvention(final FieldPlan plan, final String pipelineUuid) {
        if (NullSafe.isNonBlankString(plan.convention())) {
            return plan;
        }
        final FieldPlan kept;
        try {
            kept = given(null, List.of(plan.indexName()), pipelineUuid);
        } catch (final RuntimeException e) {
            // Nothing kept to go by: the plan as given.
            return plan;
        }
        return IndexingHelpers.withConvention(plan, kept);
    }

    /// What a drafted or amended plan comes back as; the plan is kept for the session, for changes= and the tools that
    /// take a plan, so that an agent past the client's step cap need not recover its earlier extra_fields over many
    /// calls, nor paste a large plan inline over and over.
    ///
    /// @param plan      The plan.
    /// @param populated How often the sample populates each event path (%), or null when no streams were read.
    /// @return `plan`, `problems`, `rendered`, with the sample `populated_paths_not_mapped`, `fields_not_in_sample`
    /// (if any), `data_sources` (a source missing the Data the Events hold, if any) and `field_mapping`, `ecs_check`
    /// when it departs from ECS, and `hint`.
    /// @throws ToolRefusal if a name is a value and also an object, which no template can map; the plan kept before
    /// stays.
    Map<String, Object> reply(final FieldPlan plan, final Map<String, Double> populated) {
        return reply(plan, populated, source -> false);
    }

    /// As [#reply(FieldPlan, Map)], with what the translation writes: a field whose source no event of the sample has,
    /// but the translation that wrote the Events writes, is `fields_rare` (kept: indexed whenever an event has it), not
    /// `fields_not_in_sample`. A byte count the Events hold early in their stream, missed by the events read spread
    /// over it, would otherwise be said to be one the index would never get, and to leave out.
    ///
    /// @param plan      The plan.
    /// @param populated How often the sample populates each event path (%), or null when no streams were read.
    /// @param written   Whether the translation writes a source path.
    /// @return As [#reply(FieldPlan, Map)], with `fields_rare` where there are any.
    Map<String, Object> reply(final FieldPlan plan,
                              final Map<String, Double> populated,
                              final Predicate<String> written) {
        // Refused before it is kept: kept, every later change= would fail to render it.
        final List<String> clashes = plan.valueAndObjectClashes();
        if (!clashes.isEmpty()) {
            throw new ToolRefusal(String.join("; ", clashes) + ". Nothing was kept: call again with one of each "
                                  + "renamed (e.g. acme.ssl.bypass_reason beside acme.ssl.bypass), or without it.");
        }
        final EcsSchema ecs = ecs();
        final Map<String, Object> reply = new LinkedHashMap<>();
        reply.put("plan", plan.toJson());
        // A plan following the user's example is a data stream only if the example is (or maps @timestamp).
        final Map<String, Object> example = plan.isElasticsearch()
                ? memory.planExample(plan.indexName())
                : null;
        reply.put("problems", plan.required(example == null || ExamplePlans.timestamped(example)));
        reply.put("rendered", FieldPlan.LUCENE.equals(plan.backend())
                ? plan.luceneFields()
                : plan.elasticTemplate(plan.indexName(), ecs));
        // Kept once it renders, so a plan that can't be shown never replaces the last good one.
        try {
            memory.keepPlan(plan);
        } catch (final RuntimeException e) {
            // Kept for convenience; the plan is in the reply all the same.
            LOGGER.debug(() -> LogUtil.message("Plan not kept: {}", e.getMessage()));
        }
        if (populated != null) {
            // Network paths once, whichever action: one field for a source address, not one per Permit and Deny.
            reply.put("populated_paths_not_mapped", IndexingHelpers.populatedNotMapped(plan, populated));
            final List<String> empty = IndexingHelpers.plannedNotPopulated(plan, populated);
            final List<String> rare = empty.stream()
                    .filter(field -> written.test(field.substring(field.indexOf(" <- ") + " <- ".length())))
                    .toList();
            final List<String> missing = empty.stream().filter(field -> !rare.contains(field)).toList();
            if (!missing.isEmpty()) {
                reply.put("fields_not_in_sample", missing);
            }
            if (!rare.isEmpty()) {
                reply.put("fields_rare", rare);
            }
            reply.put("field_mapping", IndexFieldDocs.indexFieldMappingMarkdown(plan, populated, null, null,
                    FieldDocs.BY_EVENT_TYPE, null));
            final List<String> dataSources = IndexingHelpers.dataSourceProblems(plan, populated);
            if (!dataSources.isEmpty()) {
                reply.put("data_sources", dataSources);
            }
            final List<String> sparse = mostlyEmptyCore(plan, populated, ecs);
            if (!sparse.isEmpty()) {
                reply.put("core_fields_mostly_empty", sparse);
            }
        }
        if (plan.discovery() == null) {
            final List<String> unknown = IndexingHelpers.plannedNotInSchema(plan, eventSchema(plan));
            if (!unknown.isEmpty()) {
                reply.put("fields_not_in_schema", unknown);
            }
        }
        final List<String> departures = conventionProblems(plan, ecs);
        if (!departures.isEmpty()) {
            reply.put("ecs_check", departures);
        }
        reply.put("hint", IndexingHelpers.PLAN_HINT + (reply.containsKey("fields_not_in_sample")
                ? " fields_not_in_sample: no event read has their source, and the translation doesn't write it (the "
                  + "tools read part of each stream, so this is no proof the data never has it): they stay in the "
                  + "plan, indexed whenever an event has it. Don't ask the user about each: the Index plan form lets "
                  + "them drop any (changes= with remove)."
                : "") + (reply.containsKey("fields_rare")
                ? " fields_rare: the translation writes their source, though no event read has it (a rare one): "
                  + "they stay in the plan, indexed whenever an event has it; nothing to change."
                : "") + (reply.containsKey("ecs_check")
                ? " ecs_check: the plan mixes names ECS has no place for with ECS's own: they keep their names "
                  + "(custom_namespaces). Don't ask the user about each: the Index plan form lets them rename any "
                  + "(its ECS name, or under the source's own namespace). A pasted template can mix flat and ECS "
                  + "names."
                : "") + (reply.containsKey("core_fields_mostly_empty")
                ? " core_fields_mostly_empty: core fields of the convention (and the time field) that most events "
                  + "read leave empty (or all of them): they stay as they are. Don't ask the user about each: the "
                  + "Index plan form lets them name another path (one the events of that kind have)."
                : "") + (reply.containsKey("data_sources")
                ? " data_sources: these fields' sources miss the Data the Events hold (a Data element read for "
                  + "its value, or a Data entry the Events also hold elsewhere): correct each (changes=), or tell the "
                  + "user why it stays."
                : "") + (reply.containsKey("fields_not_in_schema")
                ? " fields_not_in_schema: the Events schema has no element at their source, so no Event can "
                  + "hold it: correct the source to a path the Events have (summarise_streams' path_population), or "
                  + "leave the field out."
                : ""));
        return reply;
    }

    /// The key of a draft's result holding Markdown shown below the plan's table (what its expressions give over the
    /// sample), not given to the agent on its own.
    static final String SHOWN_WITH_TABLE = "shown_with_table";

    /// A drafted or amended plan's result as the user is to see it: `status: needs_showing` and a `table` of its fields
    /// (name, type and source path), which Stroom AI's chat shows the user itself, before the agent asks them to agree
    /// to anything built from it (otherwise the agent can ask the user to approve an index of fields it has never shown
    /// them).
    ///
    /// @param result      The result: one holding a `plan` and no `status` of its own (anything else is left as
    ///                    it is).
    /// @param shownByChat Whether Stroom AI's chat shows the table itself; else the agent is told to show it.
    /// @return The result, with the whole table first and the hint saying who shows it.
    static Map<String, Object> withShownPlan(final Map<String, Object> result, final boolean shownByChat) {
        final FieldPlan plan = planOf(result);
        return plan == null
                ? result
                : withTable(result, fieldTable(plan), shownByChat, true);
    }

    /// As [#withShownPlan], the table shown once per plan (not the whole table for each draft and amendment): whole the
    /// first time, then only the rows a change added or changed (and the fields it removed), and nothing when the plan
    /// is as the user was shown it. The whole table is shown again before its confirmation form ([#inViewForForm])
    /// where it was shown long ago.
    ///
    /// @param result      The result, as for [#withShownPlan].
    /// @param shownByChat Whether Stroom AI's chat shows the table itself.
    /// @return The result, with what the user is to see of the plan.
    Map<String, Object> shown(final Map<String, Object> result, final boolean shownByChat) {
        final FieldPlan plan = planOf(result);
        if (plan == null) {
            return result;
        }
        final Map<String, String> rows = rows(plan);
        final Optional<IndexingMemory.ShownPlan> before = memory.shownPlan(plan.indexName());
        if (before.isEmpty()) {
            memory.showPlan(plan.indexName(), rows, true);
            return withTable(result, fieldTable(plan), shownByChat, true);
        }
        final String changed = changedTable(plan, before.get().rows());
        if (changed == null) {
            final Map<String, Object> out = new LinkedHashMap<>(result);
            out.put("hint", "The plan's fields are as the user was shown them: don't show them again. "
                            + NullSafe.string(NullSafe.get(result.get("hint"), String::valueOf)));
            return out;
        }
        memory.showPlan(plan.indexName(), rows, false);
        return withTable(result, changed, shownByChat, false);
    }

    /// @param result A drafted plan's result.
    /// @return What of [#AGENT_FIRST] it says (each present and not empty), in that order.
    static List<String> agentFirst(final Map<String, Object> result) {
        return AGENT_FIRST.stream()
                .filter(key -> {
                    final Object value = result.get(key);
                    return value != null && !(value instanceof final List<?> list && list.isEmpty())
                           && !(value instanceof final Map<?, ?> map && map.isEmpty());
                })
                .toList();
    }

    /// Whether the plan is in view for its confirmation form: the user was shown it as it is now, lately (within
    /// [#SHOWN_FRESH_MS]), or this call asked its form already (the chat making the call again with the answer,
    /// however long the user took), as catalogue_event_types' sets are.
    ///
    /// @param plan   The plan.
    /// @param callId The call asking, or null.
    /// @return True if the form may follow now; else the whole table is to be shown again first.
    boolean inViewForForm(final FieldPlan plan, final String callId) {
        final Optional<IndexingMemory.ShownPlan> shown = memory.shownPlan(plan.indexName());
        if (shown.isEmpty() || !shown.get().rows().equals(rows(plan))) {
            return false;
        }
        return (callId != null && callId.equals(shown.get().askedBy()))
               || ShownAgain.fresh(shown.get().atMs(), memory.nowMs());
    }

    /// @param plan The plan.
    /// @return How long ago the user was shown the plan as it is now, in milliseconds, where that was longer ago
    /// than [#SHOWN_FRESH_MS] (the whole table is then shown again before its form); else empty (never shown,
    /// changed since, or shown lately).
    Optional<Long> shownAgo(final FieldPlan plan) {
        final Optional<IndexingMemory.ShownPlan> shown = memory.shownPlan(plan.indexName());
        if (shown.isEmpty() || !shown.get().rows().equals(rows(plan))) {
            return Optional.empty();
        }
        return ShownAgain.late(shown.get().atMs(), memory.nowMs());
    }

    /// The whole table shown again (before the confirmation form), remembered as shown now.
    ///
    /// @param plan The plan.
    /// @return Its table.
    String showWhole(final FieldPlan plan) {
        memory.showPlan(plan.indexName(), rows(plan), true);
        return fieldTable(plan);
    }

    /// Notes the call asking the plan's confirmation form ([#inViewForForm]).
    ///
    /// @param plan   The plan.
    /// @param callId The call.
    void formAskedBy(final FieldPlan plan, final String callId) {
        memory.planAskedBy(plan.indexName(), callId);
    }

    // The plan in a result to show: one holding a plan and no status of its own; else null.
    private static FieldPlan planOf(final Map<String, Object> result) {
        if (result == null || result.containsKey(STATUS) || !(result.get("plan") instanceof final Map<?, ?> json)) {
            return null;
        }
        try {
            return FieldPlan.fromJson(BuildRecords.asMap(json));
        } catch (final RuntimeException e) {
            // Shown as it was: the plan in the result is still the agent's to show.
            LOGGER.debug(() -> LogUtil.message("Plan not shown as a table: {}", e.getMessage()));
            return null;
        }
    }

    private static Map<String, Object> withTable(final Map<String, Object> result,
                                                 final String table,
                                                 final boolean shownByChat,
                                                 final boolean whole) {
        final Map<String, Object> shown = new LinkedHashMap<>();
        shown.put(STATUS, NEEDS_SHOWING);
        // What the plan's expressions give over the sample, shown below its fields.
        final Object below = result.get(SHOWN_WITH_TABLE);
        shown.put(TABLE, below instanceof final String text && !text.isEmpty()
                ? table + "\n\n" + text
                : table);
        shown.putAll(result);
        shown.remove(SHOWN_WITH_TABLE);
        final String what = whole
                ? "the plan's fields (table)"
                : "what the change did to the plan's fields (table: the rows it added or changed, and those it "
                  + "removed; the rest are as shown before)";
        final String said = shownByChat
                ? "The chat shows the user " + what + " itself, as it is: don't repeat or restyle it; refer to it "
                  + "when you ask them about it. "
                : "Show the user " + what + " in your reply, as it is, whole (Markdown your client renders), before "
                  + "asking them about it or creating the index. ";
        shown.put("hint", said + NullSafe.string(NullSafe.get(result.get("hint"), String::valueOf)));
        return shown;
    }

    /// @param plan An index plan.
    /// @return Its fields as a Markdown table: a row each (an object field's parts each a row of their own), with
    /// its name, type and source path.
    static String fieldTable(final FieldPlan plan) {
        final List<String> lines = new ArrayList<>(List.of(
                "## Index fields planned for '" + plan.indexName() + "'", "",
                "| # | Field | Type | Source path |", "| --- | --- | --- | --- |"));
        int number = 0;
        for (final String row : rows(plan).values()) {
            number++;
            lines.add("| " + number + " | " + row + " |");
        }
        return String.join("\n", lines);
    }

    /// @param plan An index plan.
    /// @return The digest of its fields as the user is shown them ([#fieldTable]): what their confirmation is bound
    /// to.
    static String planDigest(final FieldPlan plan) {
        return Consent.reviewId(fieldTable(plan));
    }

    // The rows the plan has that the user was shown otherwise (or not at all), numbered as in the whole table, and
    // the fields it no longer has; null when it is as they were shown it.
    private static String changedTable(final FieldPlan plan, final Map<String, String> before) {
        final Map<String, String> rows = rows(plan);
        final List<String> lines = new ArrayList<>(List.of(
                "## Changes to the index fields planned for '" + plan.indexName() + "'", "",
                "| # | Field | Type | Source path |", "| --- | --- | --- | --- |"));
        int number = 0;
        int changed = 0;
        for (final Map.Entry<String, String> row : rows.entrySet()) {
            number++;
            if (!row.getValue().equals(before.get(row.getKey()))) {
                lines.add("| " + number + " | " + row.getValue() + " |");
                changed++;
            }
        }
        final List<String> removed = before.keySet().stream().filter(name -> !rows.containsKey(name)).sorted()
                .map(IndexPlans::cell)
                .toList();
        if (changed == 0 && removed.isEmpty()) {
            return null;
        }
        if (changed == 0) {
            // Only removals: no table of rows.
            lines.subList(2, lines.size()).clear();
        }
        if (!removed.isEmpty()) {
            lines.add("");
            lines.add("Removed: " + String.join(", ", removed) + ".");
        }
        lines.add("");
        lines.add("The other " + (rows.size() - changed) + " field(s) are as shown before.");
        return String.join("\n", lines);
    }

    // The plan's rows, by field name: its name, type and source path (an object field's parts each a row of their
    // own).
    private static Map<String, String> rows(final FieldPlan plan) {
        final Map<String, String> rows = new LinkedHashMap<>();
        for (final PlannedField field : plan.leafFields()) {
            rows.put(field.name(), cell(field.name()) + " | " + NullSafe.string(field.type()) + " | "
                                   + (field.isConstant()
                    ? "constant " + cell(field.constant()) + " (every document)"
                    : JsonValues.truthy(field.source())
                            ? cell(field.source())
                            : "-"));
        }
        return rows;
    }

    // A value in a table cell: as code, its pipes escaped.
    private static String cell(final String value) {
        return "`" + NullSafe.string(value).replace("`", "'").replace("|", "\\|").replace("\n", " ") + "`";
    }

    /// @return The bundled field convention profiles, by name.
    Map<String, Map<String, Object>> conventions() {
        return IndexingHelpers.conventions(knowledge);
    }

    /// @return The bundled ECS schema, or null if none is bundled.
    EcsSchema ecs() {
        return EcsSchema.from(knowledge).orElse(null);
    }

    /// The core fields of the plan's convention (ECS's `level: core`), and its time field, that some events read
    /// populate but most leave empty (e.g. event.action empty in 2,233 of 2,457 documents, which would otherwise go
    /// unsaid), and those the plan carries though no event read populates them (e.g. event.action written by no event,
    /// so Elasticsearch never maps it, and nothing would say so until a search on it failed).
    ///
    /// @param plan      A plan.
    /// @param populated How often the sample populates each event path (%).
    /// @param ecs       The ECS schema, or null.
    /// @return Each as `name <- source: in n% of events read`, or `in no event read`.
    static List<String> mostlyEmptyCore(final FieldPlan plan,
                                        final Map<String, Double> populated,
                                        final EcsSchema ecs) {
        final List<String> out = new ArrayList<>();
        final boolean ecsPlan = ecs != null && "ecs".equalsIgnoreCase(NullSafe.string(plan.convention()));
        for (final PlannedField field : plan.leafFields()) {
            final boolean core = field.name().equals(plan.timeField())
                                 || (ecsPlan && ecs.field(field.name()) != null
                                     && "core".equals(ecs.field(field.name()).get("level")));
            if (!core || field.isConstant() || field.source().startsWith("@")) {
                continue;
            }
            final Double share = FieldPlans.populationOf(field.source(), populated);
            if (share == null || share == 0) {
                out.add(field.name() + " <- " + field.source() + ": in no event read");
            } else if (share < 100.0 - EventsExpectations.MOSTLY_EMPTY) {
                out.add(field.name() + " <- " + field.source() + ": in " + share + "% of events read");
            }
        }
        return out;
    }

    /// @param plan A plan.
    /// @param ecs  The ECS schema, or null.
    /// @return Where the plan departs from its convention (none without the ECS schema).
    static List<String> conventionProblems(final FieldPlan plan, final EcsSchema ecs) {
        return ecs == null
                ? List.of()
                : plan.conventionProblems(ecs);
    }

    // --------------------------------------------------------------------------------


}
