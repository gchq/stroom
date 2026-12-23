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
import stroom.ai.impl.tools.ToolCall;
import stroom.ai.impl.tools.ToolCallContext;
import stroom.ai.impl.tools.ToolDefinition;
import stroom.ai.impl.tools.ToolName;
import stroom.ai.impl.tools.ToolPermissions;
import stroom.ai.impl.tools.ToolRefusal;
import stroom.ai.impl.tools.ToolResult;
import stroom.ai.impl.tools.ToolSchema.ObjectSchema;
import stroom.ai.impl.tools.documents.DocumentAccess;
import stroom.ai.impl.tools.indexing.EcsSchema;
import stroom.ai.impl.tools.indexing.FieldPlan;
import stroom.ai.impl.tools.indexing.FieldPlans;
import stroom.ai.impl.tools.indexing.IndexingHelpers;
import stroom.ai.impl.tools.instructions.AgentKnowledge;
import stroom.ai.impl.tools.streams.StreamSummaries;
import stroom.ai.shared.AiToolCategory;
import stroom.docref.DocRef;
import stroom.index.shared.LuceneIndexDoc;
import stroom.query.api.datasource.FindFieldCriteria;
import stroom.query.api.datasource.QueryField;
import stroom.query.impl.QueryService;
import stroom.search.elastic.shared.ElasticIndexDoc;
import stroom.security.shared.DocumentPermission;
import stroom.util.logging.LambdaLogger;
import stroom.util.logging.LambdaLoggerFactory;
import stroom.util.shared.NullSafe;
import stroom.util.shared.PageRequest;
import stroom.util.shared.ResultPage;

import jakarta.inject.Inject;
import jakarta.inject.Provider;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

/// `get_field_conventions` - the field naming conventions for indexes: without a name it puts the choice to the user
/// (the backend, then for Elasticsearch their own example first), in a form where the session can show one, and never
/// picks a convention itself; with a name, the profile's field map and the fields of its reference index docs.
class GetFieldConventionsTool extends AbstractBuiltInTool {

    private static final LambdaLogger LOGGER = LambdaLoggerFactory.getLogger(GetFieldConventionsTool.class);

    static final String NAME_ARG = "name";
    static final String BACKEND_ARG = "backend";
    // The indexing choice of how fields are named, as recorded for the build.
    private static final String NAMING = "naming";
    // The aggregated feed whose shared decisions the build's choices were inherited from, as recorded for it.
    private static final String SHARED_FROM = "shared_from";
    static final String ECS_FIELDS_ARG = "ecs_fields";
    /// What each convention profile is shown as.
    static final Map<String, String> PROFILE_LABELS = Map.of("ecs", "ECS (Elastic Common Schema)",
            "stroom-flat", "Stroom flat");
    /// The question asked about the backend.
    static final String BACKEND_QUESTION = "Which backend should the new index use?";
    /// The question asked about the naming.
    static final String NAMING_QUESTION = "How should the new index's fields be named?";

    // How many Elastic Index docs are offered to follow, and how many fields of a reference index are read.
    private static final int EXISTING = 60;
    private static final int REFERENCE_FIELDS = 500;
    private static final String FOLLOW = "follow an existing index in Stroom";
    private static final String EXAMPLE = "example index template";

    private final AgentKnowledge knowledge;
    private final PipelineTemplates pipelineTemplates;
    private final PipelineIndex pipelineIndex;
    private final DocumentAccess documentAccess;
    private final Provider<QueryService> queryServiceProvider;
    private final Consent consent;
    private final IndexingMemory memory;
    private final BuildPlan plan;
    private final PendingDocumentation pendingDocs;
    private final BuildRecords records;
    private Provider<FeedIndexDecisions> feedIndexes;

    @Inject
    GetFieldConventionsTool(final AgentKnowledge knowledge,
                            final PipelineTemplates pipelineTemplates,
                            final PipelineIndex pipelineIndex,
                            final DocumentAccess documentAccess,
                            final Provider<QueryService> queryServiceProvider,
                            final Consent consent,
                            final IndexingMemory memory,
                            final BuildPlan plan,
                            final PendingDocumentation pendingDocs,
                            final BuildRecords records) {
        super(ToolName.GET_FIELD_CONVENTIONS);
        this.knowledge = knowledge;
        this.pipelineTemplates = pipelineTemplates;
        this.pipelineIndex = pipelineIndex;
        this.documentAccess = documentAccess;
        this.queryServiceProvider = queryServiceProvider;
        this.consent = consent;
        this.memory = memory;
        this.plan = plan;
        this.pendingDocs = pendingDocs;
        this.records = records;
    }

    /// An aggregated feed's shared indexing decisions, kept in its registry (set by injection; none in tests that
    /// make the tool themselves).
    ///
    /// @param feedIndexes The feed's shared decisions.
    @Inject
    void setFeedIndexes(final Provider<FeedIndexDecisions> feedIndexes) {
        this.feedIndexes = feedIndexes;
    }

    @Override
    public AiToolCategory category() {
        return AiToolCategory.INDEXING;
    }

    @Override
    public ToolPermissions permissions() {
        return ToolPermissions.builder()
                .checksDocuments(DocumentPermission.VIEW)
                .note("Lists the indexing templates and Elastic Index docs the user can view, and the fields of a "
                      + "profile's reference index docs as Stroom lists them for the user.")
                .build();
    }

    @Override
    public ToolDefinition definition() {
        return ToolDefinition.builder(toolName())
                .description(BuildPlan.onboardingLabel(ToolName.GET_FIELD_CONVENTIONS.id())
                             + "Field naming conventions for indexes. Without a name this lists the profiles and "
                             + "returns needs_guidance: the agent must ask the user which convention to follow, point "
                             + "at reference index docs, or describe one. It never picks a convention itself. With a "
                             + "name it returns the profile's field map plus the fields and types of its reference "
                             + "index docs (Lucene Index or Elastic Index docs, read through Stroom).")
                .parameters(ObjectSchema.builder()
                        .addStringProperty(NAME_ARG, "Convention profile to use; omit to list them.")
                        .addEnumProperty(BACKEND_ARG, FieldPlans.BACKENDS, "The index's backend, only as the user "
                                                                          + "said (omit it: where both can be used, "
                                                                          + "the user is asked in a form): for "
                                                                          + "Elasticsearch, the user's example comes "
                                                                          + "first (an index template, or an existing "
                                                                          + "index in Stroom), a convention profile "
                                                                          + "only without one.")
                        .addBooleanProperty(FeedIndexDecisions.CHANGE_SHARED_ARG, "Only when the user asks to "
                                                                                  + "change an aggregated feed's "
                                                                                  + "indexing backend, which its "
                                                                                  + "scoped builds share (kept in "
                                                                                  + "its registry): they confirm "
                                                                                  + "it in a form.")
                        .addStringProperty(ECS_FIELDS_ARG, "With name=ecs: the ECS fields under a field set or prefix "
                                                           + "(e.g. 'process', 'user.target'), each with its type and "
                                                           + "what it holds, to name a field ECS's way.")
                        .build())
                .build();
    }

    @Override
    public ToolResult execute(final ToolCall call, final ToolCallContext context) {
        // Indexing waits for the translation's documentation (not the backend asked for while the doc is unwritten).
        final Optional<String> undocumented = pendingDocs.warning(context.session());
        if (undocumented.isPresent()) {
            return JsonResults.refused(undocumented.get());
        }
        try {
            final String backend = stringArg(call, BACKEND_ARG);
            if (backend != null && !FieldPlans.BACKENDS.contains(backend)) {
                return JsonResults.refused("backend is 'lucene' or 'elasticsearch', not '" + backend + "'");
            }
            if (backend != null && feedIndexes != null) {
                final Optional<String> build = plan.currentBuild(context);
                if (feedIndexes.get().checkBackend(call, context, build.orElse(null), backend,
                        ToolName.GET_FIELD_CONVENTIONS.id())) {
                    // The user changed the feed's backend: the naming follows from it, so it is asked again.
                    remember(context, BACKEND_ARG, backend);
                    remember(context, NAMING, null);
                }
            }
            final String name = stringArg(call, NAME_ARG);
            if (name == null && backend == null) {
                final Optional<Map<String, Object>> notYet = notYet(context);
                if (notYet.isPresent()) {
                    return JsonResults.of(notYet.get());
                }
            }
            return JsonResults.of(conventions(call, context, name, backend,
                    stringArg(call, ECS_FIELDS_ARG)));
        } catch (final ToolRefusal e) {
            return JsonResults.refused(e);
        } catch (final RuntimeException e) {
            return JsonResults.refused(StreamSummaries.reason(e));
        }
    }

    // The backend is stage 2's question: until the session's build has Events (its events pipeline processed the
    // sample), it isn't asked (otherwise, onboarding a CSV source, the agent's first question is the indexing backend).
    private Optional<Map<String, Object>> notYet(final ToolCallContext context) {
        final Optional<Map<String, Object>> next = plan.currentBuild(context).flatMap(plan::nextBeforeEvents);
        return next.map(step -> {
            final Map<String, Object> result = new LinkedHashMap<>();
            result.put("status", "not_yet");
            result.put("next", step);
            result.put("hint", "The indexing backend, cluster and field naming are stage 2's decisions, and the "
                               + "build has no Events yet (its events pipeline is at step '" + step.get("step")
                               + "'). Don't ask the user about indexing now: carry on with next, and call "
                               + "get_field_conventions when next reaches the index step. Only if the user has "
                               + "already chosen the backend, call again with backend= their answer.");
            return result;
        });
    }

    /// The conventions, as get_field_conventions gives them; draft_index_mapping puts the same choice to the user.
    ///
    /// @param call    The call asking (its id tells its forms apart).
    /// @param context The call's context.
    /// @param name    The profile asked for, or null.
    /// @param backend The index's backend, or null.
    /// @param prefix  With name=ecs, the ECS field set or prefix to list, or null.
    /// @return The result: `needs_guidance` with the choices, `chosen` with what the user picked in a form, or the
    /// profile.
    /// @throws ToolRefusal for a profile that doesn't exist.
    Map<String, Object> conventions(final ToolCall call,
                                    final ToolCallContext context,
                                    final String name,
                                    final String backend,
                                    final String prefix) {
        final Map<String, Map<String, Object>> profiles = IndexingHelpers.conventions(knowledge);
        String chosenBackend = backend;
        List<Map<String, Object>> templates = null;
        boolean asked = false;
        final Map<String, Object> recorded = recordedChoices(context);
        if (name == null && backend == null && recorded.get(BACKEND_ARG) instanceof final String kind) {
            // Chosen in a form earlier in the build (so it isn't asked again once the agent's context is compacted,
            // which loses the answer).
            chosenBackend = kind;
            asked = true;
            if (recorded.get(NAMING) instanceof final Map<?, ?> naming) {
                return settledEarlier(context, kind, BuildRecords.asMap(naming));
            }
        }
        // A backend the agent gives is the user's only where no form can ask them, or as a change to the one they chose
        // (otherwise an agent calling with backend=lucene unasked leaves the user never asked, and the reply says they
        // chose it).
        final boolean backendTheUsers = backend == null || recorded.get(BACKEND_ARG) != null
                                        || consent.takesChatAnswer(context, ToolName.GET_FIELD_CONVENTIONS.id(),
                                                BACKEND_QUESTION);
        if (name == null && (backend == null || !backendTheUsers)) {
            // An agent asking without the backend would otherwise get the profiles, then look the backend up and ask
            // again. When every indexing template has the same backend, that's the index's backend.
            final Set<String> backends = new LinkedHashSet<>();
            final List<Map<String, Object>> found = indexingTemplates();
            found.forEach(candidate -> {
                if (candidate.get("backend") instanceof final String kind && !kind.isEmpty()) {
                    backends.add(kind);
                }
            });
            if (backends.size() == 1 && backend == null) {
                chosenBackend = backends.iterator().next();
                templates = found.stream().map(GetFieldConventionsTool::template).toList();
            }
            if ((chosenBackend == null || !backendTheUsers) && backends.containsAll(FieldPlans.BACKENDS)) {
                // Asked here, in a form, and the naming after it: otherwise the agent, given the profiles before the
                // backend, asks the user both in the chat, and draft_index_mapping asks the naming again in its own
                // form (the agent's word isn't the user's).
                final Map<String, String> labels = new LinkedHashMap<>();
                labels.put("Elasticsearch", FieldPlan.ELASTICSEARCH);
                labels.put("Lucene (kept inside Stroom, no cluster)", FieldPlan.LUCENE);
                final Optional<String> picked = consent.choose(call, context.formTitled("Index backend"),
                        ToolName.GET_FIELD_CONVENTIONS.id(),
                        BACKEND_QUESTION,
                        List.copyOf(labels.keySet()), null);
                if (picked.isEmpty()) {
                    final Map<String, Object> result = new LinkedHashMap<>();
                    result.put("status", "needs_guidance");
                    result.put("question", BACKEND_QUESTION);
                    result.put("options", List.copyOf(labels.keySet()));
                    result.put("hint", consent.whyInChat(context, ToolName.GET_FIELD_CONVENTIONS.id(), BACKEND_QUESTION)
                            + ". Ask the user only "
                                       + "which backend, Elasticsearch or Lucene, and call again with "
                                       + "backend= their answer. Don't ask how fields are named yet: the choices for "
                                       + "that follow from the backend (for Elasticsearch, the user's own index "
                                       + "template first), and the server asks them.");
                    return result;
                }
                chosenBackend = labels.get(picked.get());
                asked = true;
                remember(context, BACKEND_ARG, chosenBackend);
                settleShared(context, chosenBackend, null);
                // The chosen backend's templates come back with the naming, so they needn't be looked up.
                final String kind = chosenBackend;
                templates = found.stream()
                        .filter(candidate -> kind.equals(candidate.get("backend")))
                        .map(GetFieldConventionsTool::template)
                        .toList();
            }
        }
        if (name == null && FieldPlan.ELASTICSEARCH.equals(chosenBackend)) {
            return elasticsearchNaming(call, context, profiles, templates);
        }
        if (name == null) {
            return noProfile(call, context, profiles, chosenBackend, templates, asked);
        }
        if (!profiles.containsKey(name)) {
            throw new ToolRefusal("No convention profile '" + name + "'. Profiles: " + (profiles.isEmpty()
                    ? "none"
                    : String.join(", ", profiles.keySet())));
        }
        return profile(name, profiles.get(name), prefix);
    }

    // Field names, types and structure come from what the environment already indexes: the user's example.
    private Map<String, Object> elasticsearchNaming(final ToolCall call,
                                                    final ToolCallContext context,
                                                    final Map<String, Map<String, Object>> profiles,
                                                    final List<Map<String, Object>> templates) {
        final List<Map<String, Object>> existing = new ArrayList<>();
        final List<DocRef> indexes = pipelineIndex.list(ElasticIndexDoc.TYPE);
        for (final DocRef ref : indexes.subList(0, Math.min(EXISTING, indexes.size()))) {
            final Map<String, Object> entry = new LinkedHashMap<>();
            entry.put("name", ref.getName());
            entry.put("uuid", ref.getUuid());
            entry.put("path", PipelineIndex.path(documentAccess, ref));
            existing.add(entry);
        }
        // One option per choice the user is offered, in order, each with the label to show: an agent offered
        // "follow an existing index", ECS and Stroom flat, and dropped the template the user had.
        final List<Map<String, Object>> options = new ArrayList<>();
        options.add(option("From an index template", EXAMPLE, "The user pastes the Elasticsearch index template a "
                                                              + "similar source's index uses (Kibana Dev Tools: GET "
                                                              + "_index_template/<name>, or GET <index>/_mapping), "
                                                              + "with any component templates, into the chat: ask for "
                                                              + "it there and end your turn, as a choice form cannot "
                                                              + "carry it. Once pasted: draft_index_mapping "
                                                              + "example_template= it, exactly as given, and keep it "
                                                              + "for propose_index_template. The only choice that "
                                                              + "follows the template's settings and components."));
        final Map<String, Object> follow = option("Follow an existing index in Stroom", FOLLOW, "The user picks one "
                + "of existing_indexes (a similar source's): draft_index_mapping like_index=<its uuid>, with nothing "
                + "to paste. Stroom reads the index template its indices take and its component templates where the "
                + "cluster's credentials allow, else its field names and Elasticsearch types only (then the "
                + "template's settings and components are pasted, the first choice, if wanted). The user confirms "
                + "what was read in a form.");
        follow.put("existing_indexes", existing);
        options.add(follow);
        profiles.forEach((profileName, profile) -> {
            final Map<String, Object> option = new LinkedHashMap<>();
            option.put("choice", PROFILE_LABELS.getOrDefault(profileName, profileName) + " convention");
            option.put("option", "convention profile " + profileName);
            option.put("description", profile.get("description"));
            option.put("how", "Only when the user has no example: draft_index_mapping convention=" + profileName
                              + " without_example=true, which the user confirms in a form.");
            options.add(option);
        });
        final List<String> choices = options.stream().map(o -> String.valueOf(o.get("choice"))).toList();
        final Optional<String> chosen = consent.choose(call, context.formTitled("Field naming"),
                ToolName.GET_FIELD_CONVENTIONS.id(), NAMING_QUESTION,
                choices, null);
        if (chosen.isPresent()) {
            return chosenNaming(call, context, options, existing, templates, chosen.get());
        }
        final Map<String, Object> result = new LinkedHashMap<>();
        result.put("status", "needs_guidance");
        result.put("options", options);
        if (templates != null) {
            result.put("backend", "elasticsearch (every indexing template is an Elasticsearch one)");
            result.put("indexing_templates", templates);
        }
        result.put("hint", "Ask the user which, with exactly these " + options.size() + " choices, in this order and "
                           + "with these labels (" + String.join("; ", choices) + "), and recommend none: it is "
                           + "their call, not yours. Draft nothing until they answer; if they choose the index "
                           + "template, wait for them to paste it. like_index and without_example are confirmed by "
                           + "the user in a form.");
        return result;
    }

    /// How the user chose in a form to name the index's fields: this session's choice, else the one recorded for its
    /// build (so a restarted node, or a compacted context, doesn't ask again).
    ///
    /// @param context The call's context.
    /// @return The choice (`convention` or `like_index`), or empty if none.
    Map<String, Object> namingChosen(final ToolCallContext context) {
        final Map<String, Object> chosen = memory.namingChosen();
        if (!chosen.isEmpty()) {
            return chosen;
        }
        if (recordedChoices(context).get(NAMING) instanceof final Map<?, ?> naming) {
            final Map<String, Object> recorded = BuildRecords.asMap(naming);
            memory.chooseNaming(recorded);
            return recorded;
        }
        return Map.of();
    }

    // Remembered for the session's drafts, and recorded for the build.
    private void chooseNaming(final ToolCallContext context, final Map<String, Object> naming) {
        memory.chooseNaming(naming);
        remember(context, NAMING, naming);
        settleShared(context, null, naming);
    }

    // An aggregated feed's builds share the backend and naming: the first scoped build's choice is kept in the
    // feed's registry for the builds after it.
    private void settleShared(final ToolCallContext context, final String backend, final Map<String, Object> naming) {
        if (feedIndexes == null) {
            return;
        }
        plan.currentBuild(context).ifPresent(build -> {
            try {
                feedIndexes.get().settle(context, build, backend, naming);
            } catch (final RuntimeException e) {
                LOGGER.debug("Shared indexing choice not recorded for build {}", build, e);
            }
        });
    }

    // A choice recorded for the session's build, if it has one. A convenience: without it, the user is asked again.
    private void remember(final ToolCallContext context, final String key, final Object chosen) {
        plan.currentBuild(context).ifPresent(build -> {
            try {
                records.rememberIndexingChoice(build, key, chosen);
            } catch (final RuntimeException e) {
                LOGGER.debug("Indexing choice not recorded for build {}", build, e);
            }
        });
    }

    // The choices recorded for the session's build, or none. An aggregated feed's later build inherits the backend
    // and naming its first scoped build made with the user, kept in the feed's registry: copied into the build's
    // record, with where they are kept.
    private Map<String, Object> recordedChoices(final ToolCallContext context) {
        return plan.currentBuild(context).map(build -> {
            try {
                final Map<String, Object> recorded = records.indexingChoices(build);
                if (recorded.get(BACKEND_ARG) != null || feedIndexes == null) {
                    return recorded;
                }
                final Optional<Map<String, Object>> shared = feedIndexes.get().sharedIndexing(build);
                if (shared.isEmpty()) {
                    return recorded;
                }
                records.rememberIndexingChoice(build, BACKEND_ARG, shared.get().get(BACKEND_ARG));
                records.rememberIndexingChoice(build, SHARED_FROM, shared.get().get("feed"));
                if (shared.get().get(NAMING) instanceof final Map<?, ?> naming) {
                    records.rememberIndexingChoice(build, NAMING, BuildRecords.asMap(naming));
                }
                return records.indexingChoices(build);
            } catch (final RuntimeException e) {
                LOGGER.debug("Indexing choices not read for build {}", build, e);
                return Map.<String, Object>of();
            }
        }).orElse(Map.of());
    }

    // The backend and naming the user chose in forms earlier in the build: said, not asked again.
    private Map<String, Object> settledEarlier(final ToolCallContext context,
                                               final String backend,
                                               final Map<String, Object> naming) {
        memory.chooseNaming(naming);
        final Map<String, Object> result = new LinkedHashMap<>();
        result.put("status", "chosen");
        result.put("backend", backend);
        result.putAll(naming);
        final String how = naming.get("like_index") != null
                ? "following the existing index " + naming.get("like_index")
                : "the " + naming.get("convention") + " convention";
        final Object sharedFrom = recordedChoices(context).get(SHARED_FROM);
        result.put("settled", sharedFrom != null
                ? "Feed '" + sharedFrom + "' aggregates source types, and its scoped builds share one indexing "
                  + "backend (" + backend + ") and field naming (" + how + "), chosen with the user by its first "
                  + "build and kept in " + FeedIndexDecisions.kept(String.valueOf(sharedFrom)) + ": don't ask about "
                  + "either. Only if the user asks to change them, call again with backend= their answer and "
                  + FeedIndexDecisions.CHANGE_SHARED_ARG + "=true."
                : "The user chose the backend (" + backend + ") and how fields are named (" + how
                  + ") in forms earlier in this build (recorded with the build): don't ask about either "
                  + "again, in a form, ask_user or the chat. Only if the user says to change them, call "
                  + "again with backend= their answer.");
        result.put("hint", naming.get("like_index") != null
                ? "draft_index_mapping like_index=" + naming.get("like_index") + " (with the events streams)."
                : "draft_index_mapping convention=" + naming.get("convention") + " (with the events streams).");
        final Optional<String> build = plan.currentBuild(context);
        build.ifPresent(name -> result.put("build", name));
        String suggested = null;
        if (sharedFrom != null && feedIndexes != null) {
            // Each source type group has an index of its own: named like the feed's others, with the group in it.
            suggested = build.flatMap(name -> feedIndexes.get().suggestedIndexName(name)).orElse(null);
            if (suggested != null) {
                result.put("index_name", "Each source type group has an index of its own (unless the user asks to "
                                         + "share another group's: draft_index_mapping "
                                         + FeedIndexDecisions.SHARE_INDEX_WITH_ARG + "=): named like the feed's "
                                         + "others, with the group in it, e.g. index_name=" + suggested + ".");
            }
        }
        // The call itself, as build_status gives it (otherwise, with the draft only in a hint, the model calls
        // build_status, which names get_field_conventions again, over and over).
        result.put("next", draftNext(backend, naming, build.orElse(null), suggested));
        return result;
    }

    // draft_index_mapping's call once the backend and naming are settled: the build's Events streams from its
    // plan where it has them.
    private Map<String, Object> draftNext(final String backend,
                                          final Map<String, Object> naming,
                                          final String build,
                                          final String suggestedIndexName) {
        Object events = "<the build's Events streams>";
        if (build != null) {
            try {
                final Map<String, Object> next = JsonValues.mapOrEmpty(plan.status(build, null).get("next"));
                final Map<String, Object> call = JsonValues.mapOrEmpty(next.get("call"));
                final Object given = JsonValues.mapOrEmpty(call.get("arguments")).get("events_stream_ids");
                if (given != null) {
                    events = given;
                }
            } catch (final RuntimeException e) {
                LOGGER.debug("No status for build {}", build, e);
            }
        }
        final Map<String, Object> settled = new LinkedHashMap<>();
        settled.put("backend", backend);
        settled.put("naming", naming);
        final Map<String, Object> arguments = BuildPlan.draftArgs(BuildPlan.settledIndexing(settled), events);
        if (suggestedIndexName != null) {
            arguments.put("index_name", suggestedIndexName);
        }
        final Map<String, Object> next = new LinkedHashMap<>();
        next.put("tool", ToolName.DRAFT_INDEX_MAPPING.id());
        next.put("arguments", arguments);
        return next;
    }

    // What the user settled in the forms, so it isn't asked again (otherwise, with Elasticsearch and ECS chosen in
    // these forms, the agent, told only the naming, asks the backend again with an example template to follow, in its
    // own form).
    private static String settled(final String backend,
                                  final String chosen,
                                  final List<String> others,
                                  final String open) {
        return "The user chose the backend (" + backend + ") and how fields are named (" + chosen + ") in forms: "
               + "don't ask about either again, nor offer the other naming choices (" + String.join("; ", others)
               + "), in ask_user or in the chat. " + open;
    }

    private Map<String, Object> chosenNaming(final ToolCall call,
                                             final ToolCallContext context,
                                             final List<Map<String, Object>> options,
                                             final List<Map<String, Object>> existing,
                                             final List<Map<String, Object>> templates,
                                             final String chosen) {
        final Map<String, Object> option = options.stream()
                .filter(o -> chosen.equals(o.get("choice")))
                .findFirst()
                .orElseThrow();
        final Map<String, Object> result = new LinkedHashMap<>();
        result.put("status", "chosen");
        result.put("choice", chosen);
        result.put("how", option.get("how"));
        // What is settled, so it isn't asked again (otherwise, with Elasticsearch and ECS chosen in these forms, the
        // agent, told only the naming, asks the backend again with an example template to follow, in its own form).
        result.put("backend", FieldPlan.ELASTICSEARCH);
        if (templates != null) {
            result.put("indexing_templates", templates);
        }
        result.put("settled", settled("Elasticsearch", chosen, options.stream()
                .map(o -> String.valueOf(o.get("choice")))
                .filter(other -> !other.equals(chosen))
                .toList(), "Still open: the cluster and index name, which create_index_doc's form asks."));
        final String kind = String.valueOf(option.get("option"));
        if (FOLLOW.equals(kind) && !existing.isEmpty()) {
            final Map<String, Map<String, Object>> labels = new LinkedHashMap<>();
            existing.forEach(e -> labels.put(e.get("name") + " (" + e.get("path") + ")", e));
            final Map<String, Object> pick = existing.size() == 1
                    ? existing.getFirst()
                    : consent.choose(call, context.formTitled("Index to follow"), ToolName.GET_FIELD_CONVENTIONS.id(),
                            "Which existing index should it follow?",
                            List.copyOf(labels.keySet()), null).map(labels::get).orElse(null);
            if (pick != null) {
                chooseNaming(context, Map.of("like_index", pick.get("uuid")));
                result.put("like_index", pick.get("uuid"));
                result.put("hint", "The user chose to follow '" + pick.get("name") + "': draft_index_mapping "
                                   + "like_index=" + pick.get("uuid") + " (with the events streams); not asked "
                                   + "again.");
            }
        } else if (EXAMPLE.equals(kind)) {
            result.put("hint", "Ask the user to paste the index template (and any component templates) into the chat, "
                               + "and end your turn: a form can't carry it. Then draft_index_mapping "
                               + "example_template= it, exactly as given.");
        } else if (kind.startsWith("convention profile ")) {
            final String profile = kind.substring("convention profile ".length());
            chooseNaming(context, Map.of("convention", profile));
            result.put("hint", "draft_index_mapping convention=" + profile + " (with the events streams): the user "
                               + "chose it in the form, so it isn't asked again.");
        }
        return result;
    }

    // Without the backend, an agent may take this for the whole choice and go for a convention, though the user has
    // their own index template.
    private Map<String, Object> noProfile(final ToolCall call,
                                          final ToolCallContext context,
                                          final Map<String, Map<String, Object>> profiles,
                                          final String backend,
                                          final List<Map<String, Object>> templates,
                                          final boolean asked) {
        final String first;
        if (asked) {
            first = "";
        } else if (templates != null) {
            first = "The backend is " + backend + ": every indexing template is a " + backend + " one. ";
        } else if (backend != null) {
            first = "";
        } else {
            first = "Which backend first (find_pipeline_templates stage=indexing says): for Elasticsearch, call again "
                    + "with backend=elasticsearch, whose choices start with the user's own index template; these "
                    + "profiles are for Lucene, or for Elasticsearch only when the user has no template. ";
        }
        if (FieldPlan.LUCENE.equals(backend) && !profiles.isEmpty()) {
            final Map<String, String> labels = new LinkedHashMap<>();
            profiles.keySet().forEach(n -> labels.put(PROFILE_LABELS.getOrDefault(n, n) + " convention", n));
            final Optional<String> chosen = consent.choose(call, context.formTitled("Field naming"),
                    ToolName.GET_FIELD_CONVENTIONS.id(),
                    NAMING_QUESTION,
                    List.copyOf(labels.keySet()), null);
            if (chosen.isPresent()) {
                final String profile = labels.get(chosen.get());
                // Remembered, as for Elasticsearch: draft_index_mapping convention= doesn't ask it again.
                chooseNaming(context, Map.of("convention", profile));
                final Map<String, Object> result = new LinkedHashMap<>();
                result.put("status", "chosen");
                result.put("choice", chosen.get());
                result.put("convention", profile);
                result.put("backend", FieldPlan.LUCENE);
                if (templates != null) {
                    result.put("indexing_templates", templates);
                }
                result.put("settled", settled("Lucene", chosen.get(), labels.keySet().stream()
                        .filter(other -> !other.equals(chosen.get()))
                        .toList(), "Lucene keeps the index in Stroom, so there is no cluster to choose."));
                result.put("hint", "get_field_conventions name=" + profile + " for its field map, then "
                                   + "draft_index_mapping convention=" + profile + " (with the events streams): the "
                                   + "user chose it in the form, so it isn't asked again.");
                return result;
            }
        }
        final Map<String, Object> described = new LinkedHashMap<>();
        profiles.forEach((n, profile) -> described.put(n, profile.get("description")));
        final Map<String, Object> result = new LinkedHashMap<>();
        result.put("status", "needs_guidance");
        result.put("profiles", described);
        if (templates != null) {
            result.put("indexing_templates", templates);
        }
        result.put("hint", first + "Ask the user which convention to use, which existing index docs to follow, or how "
                           + "fields should be named. Do not assume one.");
        return result;
    }

    private Map<String, Object> profile(final String name, final Map<String, Object> profile, final String prefix) {
        final Map<String, Object> reference = new LinkedHashMap<>();
        if (profile.get("reference_index_docs") instanceof final List<?> docs) {
            for (final Object item : docs) {
                referenceFields(String.valueOf(item), reference);
            }
        }
        final Map<String, Object> out = new LinkedHashMap<>();
        out.put("name", name);
        out.put("profile", profile);
        out.put("reference_fields", reference);
        final Optional<EcsSchema> ecs = EcsSchema.from(knowledge);
        if ("ecs".equals(name) && ecs.isPresent()) {
            // The full schema, as Elastic publishes it: plans following ECS are checked against it.
            final Map<String, Object> schema = new LinkedHashMap<>();
            schema.put("version", ecs.get().version());
            schema.put("field_sets", ecs.get().fieldSets());
            schema.put("note", "Names in these field sets must be ECS fields (draft_index_mapping and save_xslt check "
                               + "them); a field of the user's own goes outside them. ecs_fields='<set>' lists a "
                               + "set.");
            out.put("ecs", schema);
            if (NullSafe.isNonBlankString(prefix)) {
                out.put("ecs_fields", ecs.get().fieldsIn(prefix, 200));
            }
        }
        return out;
    }

    // The fields Stroom has for each index doc of the name: one Stroom can't list is said, the profile still given.
    private void referenceFields(final String docName, final Map<String, Object> reference) {
        for (final String type : List.of(LuceneIndexDoc.TYPE, ElasticIndexDoc.TYPE)) {
            for (final DocRef ref : pipelineIndex.list(type)) {
                if (!docName.equals(ref.getName())) {
                    continue;
                }
                final String key = type + " " + docName;
                try {
                    final ResultPage<QueryField> found = queryServiceProvider.get().findFields(new FindFieldCriteria(
                            new PageRequest(0, REFERENCE_FIELDS), FindFieldCriteria.DEFAULT_SORT_LIST, ref, null,
                            null));
                    final Map<String, Object> fields = new LinkedHashMap<>();
                    for (final QueryField field : NullSafe.list(NullSafe.get(found, ResultPage::getValues))) {
                        if (NullSafe.isNonEmptyString(field.getFldName())) {
                            fields.put(field.getFldName(), field.getFldType() == null
                                    ? null
                                    : field.getFldType().name());
                        }
                    }
                    reference.put(key, fields);
                } catch (final RuntimeException e) {
                    reference.put(key, Map.of("(unreadable)", StreamSummaries.reason(e)));
                }
            }
        }
    }

    // The indexing templates (the lookup is a shortcut; without it, the agent is told to find the backend itself).
    @SuppressWarnings("unchecked")
    private List<Map<String, Object>> indexingTemplates() {
        try {
            final Object candidates = pipelineTemplates.find("indexing").get("candidates");
            return candidates instanceof final List<?> list
                    ? (List<Map<String, Object>>) list
                    : List.of();
        } catch (final RuntimeException e) {
            return List.of();
        }
    }

    private static Map<String, Object> template(final Map<String, Object> candidate) {
        final Map<String, Object> entry = new LinkedHashMap<>();
        for (final String key : List.of("uuid", "name", "path", "backend")) {
            entry.put(key, candidate.get(key));
        }
        return entry;
    }

    private static Map<String, Object> option(final String choice, final String option, final String how) {
        final Map<String, Object> entry = new LinkedHashMap<>();
        entry.put("choice", choice);
        entry.put("option", option);
        entry.put("how", how);
        return entry;
    }
}
