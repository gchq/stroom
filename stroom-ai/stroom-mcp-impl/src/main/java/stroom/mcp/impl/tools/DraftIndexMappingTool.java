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
import stroom.ai.impl.tools.FormPlaceholders;
import stroom.ai.impl.tools.JsonValues;
import stroom.ai.impl.tools.LargeResults;
import stroom.ai.impl.tools.ToolArgs;
import stroom.ai.impl.tools.ToolCall;
import stroom.ai.impl.tools.ToolCallContext;
import stroom.ai.impl.tools.ToolDefinition;
import stroom.ai.impl.tools.ToolName;
import stroom.ai.impl.tools.ToolPermissions;
import stroom.ai.impl.tools.ToolRefusal;
import stroom.ai.impl.tools.ToolResult;
import stroom.ai.impl.tools.ToolSchema.ArraySchema;
import stroom.ai.impl.tools.ToolSchema.ObjectSchema;
import stroom.ai.impl.tools.ToolText;
import stroom.ai.impl.tools.documents.DocumentAccess;
import stroom.ai.impl.tools.generation.MappingChanges;
import stroom.ai.impl.tools.generation.SharedTemplate;
import stroom.ai.impl.tools.generation.XsltStyle;
import stroom.ai.impl.tools.indexing.Discovery;
import stroom.ai.impl.tools.indexing.EcsSchema;
import stroom.ai.impl.tools.indexing.ExampleNames;
import stroom.ai.impl.tools.indexing.ExampleTemplates;
import stroom.ai.impl.tools.indexing.FieldPlan;
import stroom.ai.impl.tools.indexing.FieldPlans;
import stroom.ai.impl.tools.indexing.GroupedFields;
import stroom.ai.impl.tools.indexing.IndexTemplates;
import stroom.ai.impl.tools.indexing.IndexingHelpers;
import stroom.ai.impl.tools.indexing.NestedData;
import stroom.ai.impl.tools.indexing.PlanSources;
import stroom.ai.impl.tools.indexing.PlannedField;
import stroom.ai.impl.tools.indexing.PlannedValues;
import stroom.ai.impl.tools.indexing.TemplateMappings;
import stroom.ai.impl.tools.indexing.UnreadValues;
import stroom.ai.impl.tools.instructions.AgentKnowledge;
import stroom.ai.impl.tools.instructions.InstructionRules;
import stroom.ai.impl.tools.processing.MergedPipeline.TranslationDoc;
import stroom.ai.impl.tools.sample.Placeholders;
import stroom.ai.impl.tools.sample.SampleProfiler;
import stroom.ai.impl.tools.sample.ToolJson;
import stroom.ai.impl.tools.streams.StreamReader;
import stroom.ai.impl.tools.streams.StreamSummaries;
import stroom.ai.impl.tools.validation.XmlTrees;
import stroom.ai.shared.AiToolCategory;
import stroom.docref.DocRef;
import stroom.pipeline.shared.XsltDoc;
import stroom.security.shared.AppPermission;
import stroom.security.shared.DocumentPermission;
import stroom.util.logging.LambdaLogger;
import stroom.util.logging.LambdaLoggerFactory;
import stroom.util.logging.LogUtil;
import stroom.util.shared.NullSafe;

import jakarta.inject.Inject;
import jakarta.inject.Provider;
import org.w3c.dom.Element;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.function.Predicate;
import java.util.regex.Pattern;
import java.util.stream.IntStream;

/// `draft_index_mapping` - drafts the index for a build: a field plan from the chosen convention, limited to the paths
/// the sample Events populate, named after the user's example index template where there is one, or a discovery index.
/// Nothing is saved but the example the user gave, kept in the build so the index template follows it.
class DraftIndexMappingTool extends AbstractBuiltInTool {

    private static final LambdaLogger LOGGER = LambdaLoggerFactory.getLogger(DraftIndexMappingTool.class);

    static final String BACKEND_ARG = "backend";
    static final String INDEX_NAME_ARG = "index_name";
    static final String INDEX_VARIABLES_ARG = "index_variables";
    static final String FUNCTIONS_ARG = "functions";
    static final String CONVENTION_ARG = "convention";
    static final String EVENTS_STREAM_IDS_ARG = "events_stream_ids";
    static final String EXTRA_FIELDS_ARG = "extra_fields";
    static final String DROP_WHEN_ARG = "drop_when";
    static final String LIKE_INDEX_ARG = "like_index";
    static final String EXAMPLE_TEMPLATE_ARG = "example_template";
    static final String COMPONENT_TEMPLATES_ARG = "component_templates";
    static final String WITHOUT_COMPONENTS_ARG = "without_components";
    static final String SHARED_ARG = "shared";
    static final String DISCOVERY_ARG = "discovery";
    static final String WITHOUT_EXAMPLE_ARG = "without_example";
    static final String REPLACES_ARG = "replaces";
    static final String CUSTOM_NAMESPACES_ARG = "custom_namespaces";
    static final String CHANGES_ARG = "changes";
    static final String PIPELINE_UUID_ARG = "pipeline_uuid";
    static final String CONFIRM_ARG = "confirm";
    static final String USER_ANSWER_ARG = "user_answer";
    /// The confirmation form's question (its key where the agent asks in the chat).
    static final String CONFIRM_QUESTION = "Accept the index plan, or say what to change";
    // The confirmation form's field for the user's answer: the acceptance, or their amendments.
    private static final String AMENDMENTS = "amendments";
    // What the amendments box is for, after its example ([stroom.ai.impl.tools.FormPlaceholders]).
    private static final String CHANGES_PURPOSE = "your changes";
    // The inputs that shape a draft beyond its Events, backend and convention: given, a new index name is drafted
    // afresh, not carried over from the plan of another.
    private static final List<String> DRAFT_INPUTS = List.of(EXTRA_FIELDS_ARG, DROP_WHEN_ARG, INDEX_VARIABLES_ARG,
            FUNCTIONS_ARG, LIKE_INDEX_ARG, EXAMPLE_TEMPLATE_ARG, COMPONENT_TEMPLATES_ARG, WITHOUT_COMPONENTS_ARG,
            SHARED_ARG, REPLACES_ARG, CUSTOM_NAMESPACES_ARG);

    // At most this many fields of an action's own are planned by default.
    private static final int ACTION_FIELDS = 20;
    // The raw streams read for a discovery index's times, and how much of each.
    private static final int DISCOVERY_STREAMS = 3;
    private static final int DISCOVERY_CHARS = 100_000;
    private static final Pattern XML_START = Pattern.compile("(?=<\\?xml)");
    private static final String RECORDS = "records:2";
    // A convention path's spec: the path read where the event has none at the path itself.
    private static final String FALLBACK = "fallback";
    private static final String STATUS = "status";

    private final AgentKnowledge knowledge;
    private final GetFieldConventionsTool conventions;
    private final IndexingInputs inputs;
    private final IndexPlans plans;
    private final IndexExamples examples;
    private final IndexingMemory memory;
    private final Consent consent;
    private final StreamReader streamReader;
    private final PipelineIndex pipelineIndex;
    private final PipelineShapes pipelineShapes;
    private final DocumentAccess documentAccess;
    private final SiblingSharedCalls siblingSharedCalls;
    private Provider<FeedIndexDecisions> feedIndexes;

    @Inject
    DraftIndexMappingTool(final AgentKnowledge knowledge,
                          final GetFieldConventionsTool conventions,
                          final IndexingInputs inputs,
                          final IndexPlans plans,
                          final IndexExamples examples,
                          final IndexingMemory memory,
                          final Consent consent,
                          final StreamReader streamReader,
                          final PipelineIndex pipelineIndex,
                          final PipelineShapes pipelineShapes,
                          final DocumentAccess documentAccess,
                          final SiblingSharedCalls siblingSharedCalls) {
        super(ToolName.DRAFT_INDEX_MAPPING);
        this.knowledge = knowledge;
        this.conventions = conventions;
        this.inputs = inputs;
        this.plans = plans;
        this.examples = examples;
        this.memory = memory;
        this.consent = consent;
        this.streamReader = streamReader;
        this.pipelineIndex = pipelineIndex;
        this.pipelineShapes = pipelineShapes;
        this.documentAccess = documentAccess;
        this.siblingSharedCalls = siblingSharedCalls;
    }

    /// An aggregated feed's indexes: one per source type group by default, shared only where the user asks (set by
    /// injection; none in tests that make the tool themselves).
    ///
    /// @param feedIndexes The feed's indexes.
    @Inject
    void setFeedIndexes(final Provider<FeedIndexDecisions> feedIndexes) {
        this.feedIndexes = feedIndexes;
    }

    @Override
    public AiToolCategory category() {
        return AiToolCategory.INDEXING;
    }

    @Override
    public boolean isReadOnly() {
        // It keeps the user's example index template in the build (a Documentation doc); nothing else is saved.
        return false;
    }

    @Override
    public boolean confirmsItself() {
        // The user confirms a draft without an example, or following an existing index, in a form; keeping the
        // example they gave in the build is the tools' own bookkeeping.
        return true;
    }

    @Override
    public ToolPermissions permissions() {
        return ToolPermissions.builder()
                .unlockedBy(AppPermission.VIEW_DATA_PERMISSION)
                .checksDocuments(DocumentPermission.VIEW, DocumentPermission.EDIT)
                .note("Reads the Events streams (and a discovery index's raw streams) as the user. The example index "
                      + "template is kept in the build folder, and an existing index to follow is read through "
                      + "Stroom with the index doc's cluster connection; nothing is written to Elasticsearch.")
                .build();
    }

    @Override
    public ToolDefinition definition() {
        return ToolDefinition.builder(toolName())
                .description(BuildPlan.onboardingLabel(ToolName.DRAFT_INDEX_MAPPING.id())
                             + "Draft the index for the build: a field plan (name, type and source path per field) "
                             + "from the chosen convention, limited to paths the sample events actually populate, "
                             + "plus StreamId and EventId. With the user's example Elasticsearch index template, "
                             + "fields take the example's names for the same data (User.Id, TypeId...), others are "
                             + "named in its style, and sample paths the example maps are added. Returns the plan "
                             + "rendered for the backend (Lucene field list or Elasticsearch index template); "
                             + "save_xslt index_plan= generates the indexing XSLT from it, leaving out events "
                             + "drop_when names. With discovery, a discovery index instead: nothing is "
                             + "read; raw JSON records are copied as they are and Elasticsearch maps their fields "
                             + "dynamically. Nothing is saved. The plan is kept for the session: amend it with "
                             + "changes= (only what changes), and save_xslt, create_index_doc and "
                             + "propose_index_template take it from there when not given.")
                .parameters(ObjectSchema.builder()
                        .addEnumProperty(BACKEND_ARG, FieldPlans.BACKENDS, "From the chosen indexing template "
                                                                          + "(find_pipeline_templates).")
                        .addStringProperty(INDEX_NAME_ARG, IndexPlanArgs.INDEX_NAME)
                        .addProperty(INDEX_VARIABLES_ARG, objects(IndexPlanArgs.VARIABLES))
                        .addProperty(FUNCTIONS_ARG, objects(IndexPlanArgs.FUNCTIONS))
                        .addStringProperty(CONVENTION_ARG, "Convention profile the user chose "
                                                           + "(get_field_conventions); none for a discovery index.")
                        .addProperty(EVENTS_STREAM_IDS_ARG, streamIdsSchema("Events streams from stage 1, to see "
                                                                              + "which event-logging paths are "
                                                                              + "actually populated. For a discovery "
                                                                              + "index: its raw streams, to find the "
                                                                              + "fields holding times."))
                        .addProperty(EXTRA_FIELDS_ARG, objects("Fields the user asked for beyond the convention's map "
                                                               + "(ECS: one of the source's own under its custom "
                                                               + "namespace). To add one to a plan already drafted: "
                                                               + "changes=, not a new draft. "
                                                               + IndexPlanArgs.CONSTANT_FIELD + " "
                                                               + IndexPlanArgs.VALUE_FIELD))
                        .addProperty(DROP_WHEN_ARG, stringArraySchema("XPath tests on an Event for events the user "
                                                                      + "wants kept out of the index, e.g. "
                                                                      + "\"EventDetail/TypeId = 'Heartbeat'\"; any "
                                                                      + "that holds drops the event."))
                        .addStringProperty(LIKE_INDEX_ARG, "Elasticsearch: an existing Elastic Index doc (uuid or "
                                                           + "exact name) to follow, when the user has no index "
                                                           + "template to paste. Stroom reads the index template its "
                                                           + "indices take and its component templates (else its "
                                                           + "field names and types), and they serve as the "
                                                           + "example.")
                        .addStringProperty(EXAMPLE_TEMPLATE_ARG, "Elasticsearch: the user's example index template "
                                                                 + "or index mapping (as for "
                                                                 + "propose_index_template); field names then follow "
                                                                 + "it.")
                        .addProperty(COMPONENT_TEMPLATES_ARG, stringArraySchema("Only if the example lists any in "
                                                                                + "composed_of: those component "
                                                                                + "templates, as the user gave them. "
                                                                                + "Kept for the session once given: "
                                                                                + "leave out those given before, "
                                                                                + "never send them again."))
                        .addProperty(WITHOUT_COMPONENTS_ARG, stringArraySchema("Only when the user can't give some "
                                                                               + "of the example's component "
                                                                               + "templates: their names. The "
                                                                               + "template is then built without "
                                                                               + "their fields, which it may repeat "
                                                                               + "or contradict."))
                        .addProperty(SHARED_ARG, objects("Named templates from shared XSLTs that sibling indexing "
                                                         + "XSLTs call (describe_template's shared_xslt): each writes "
                                                         + "a field (at, e.g. 'guid'), which the XSLT then does not "
                                                         + "write. Left out, those the environment's indexing "
                                                         + "pipelines call are used (shared_from_pipelines says "
                                                         + "which); [] for none."))
                        .addProperty(DISCOVERY_ARG, ObjectSchema.builder()
                                .description("A discovery index instead: raw data (JSON, delimited text or XML) "
                                             + "indexed as it is into Elasticsearch, with no convention and no "
                                             + "Events. Give what the user confirmed: the input, the timestamp field "
                                             + "(and XML's record element), any stream meta to add, fields to drop.")
                                .build())
                        .addBooleanProperty(WITHOUT_EXAMPLE_ARG, "Elasticsearch: only when the user has no example "
                                                                 + "index template and no existing index to follow; "
                                                                 + "they confirm it in a form, and the convention "
                                                                 + "alone names the fields.")
                        .addStringProperty(REPLACES_ARG, "When this index replaces an existing one (e.g. its fields "
                                                         + "renamed to ECS): the old indexing XSLT's uuid, or its "
                                                         + "pipeline's. The reply lists the fields the old index "
                                                         + "wrote that this draft doesn't (replaced: with their "
                                                         + "sources and how often the sample populates them), to "
                                                         + "ask the user about; no need to read the old XSLT.")
                        .addProperty(CUSTOM_NAMESPACES_ARG, stringArraySchema("ECS: the namespace(s) for the "
                                                                              + "source's own fields, those ECS has "
                                                                              + "no field for, named after the "
                                                                              + "source or organisation, e.g. "
                                                                              + "'secretserver'. Fields of an "
                                                                              + "event's action element "
                                                                              + "(Authenticate/User/Id) are drafted "
                                                                              + "under the first; defaults to one "
                                                                              + "named after the index. Other "
                                                                              + "top-level names that aren't ECS's "
                                                                              + "are reported (ecs_check)."))
                        .addProperty(CHANGES_ARG, ObjectSchema.builder()
                                .description("Instead of drafting again, to amend the plan already drafted for "
                                             + "index_name in this session (or, with pipeline_uuid, the one kept "
                                             + "with that pipeline's indexing XSLT): only what changes. fields: each "
                                             + "replaces the field of that name whole, or is added; {\"name\": ..., "
                                             + "\"remove\": true} removes one; any other key (drop_when, "
                                             + "index_variables, custom_namespaces...) replaces it. "
                                             + "events_stream_ids, if given, re-checks unmapped paths. "
                                             + IndexPlanArgs.CONSTANT_FIELD + " " + IndexPlanArgs.VALUE_FIELD
                                             + " " + IndexPlanArgs.FUNCTION_CHANGES)
                                .build())
                        .addStringProperty(PIPELINE_UUID_ARG, "With changes: the indexing pipeline whose kept plan to "
                                                              + "amend, when it wasn't drafted in this session.")
                        .addBooleanProperty(CONFIRM_ARG, "Once the plan for index_name is as the agent proposes it: "
                                                         + "puts it to the user to accept or amend, in a form "
                                                         + "(create_index_doc waits for it). Never ask them yourself.")
                        .addStringProperty(USER_ANSWER_ARG, "With confirm, only where the reply said to ask in the "
                                                            + "chat: the user's answer as they gave it ('true' for "
                                                            + "accepting the plan as it is).")
                        .addBooleanProperty(FeedIndexDecisions.CHANGE_SHARED_ARG, "Only when the user asks for it: "
                                                                                  + "an aggregated feed's source "
                                                                                  + "type group indexed into "
                                                                                  + "another index (a new version) "
                                                                                  + "than its own, or another "
                                                                                  + "backend than the feed's. They "
                                                                                  + "confirm it in a form.")
                        .addStringProperty(FeedIndexDecisions.SHARE_INDEX_WITH_ARG, "Only when the user asks for "
                                                                                    + "one index with another "
                                                                                    + "source type group of the "
                                                                                    + "aggregated feed: that group's "
                                                                                    + "name, or its index's. Left "
                                                                                    + "out, each group has an index "
                                                                                    + "of its own. Shared, the plan "
                                                                                    + "is the union of the groups' "
                                                                                    + "fields, clashes put to the "
                                                                                    + "user.")
                        .required(BACKEND_ARG, INDEX_NAME_ARG)
                        .build())
                .build();
    }

    @Override
    public ToolResult execute(final ToolCall call, final ToolCallContext context) {
        try {
            // The plan's fields shown to the user before anything is built from them.
            final boolean shownByChat = context.session() != null && context.session().isChat();
            final Map<String, Object> drafted = draft(call, context);
            final Map<String, Object> result = asksAtOnce(call, context, drafted)
                    ? confirmedAtOnce(call, context, drafted)
                    : plans.shown(drafted, shownByChat);
            // A client outside Stroom takes only so much of a result; Stroom AI's chat keeps a large result itself,
            // and gives its model the outline in the result's stub.
            final String key = LargeResults.keyOf(stringArg(call, INDEX_NAME_ARG), stringArg(call, PIPELINE_UUID_ARG),
                    ToolName.DRAFT_INDEX_MAPPING.id());
            final Map<String, Object> chatOutline = LargeResults.forCaller(context.caller(), result,
                    (caller, said, limit) -> IndexMappingOutline.outlineIfLarge(caller, context.workspace(), key,
                            said, limit));
            return JsonResults.of(result).withChatOutline(chatOutline);
        } catch (final ToolRefusal e) {
            return JsonResults.refused(e);
        } catch (final IllegalArgumentException e) {
            return JsonResults.refused(e.getMessage());
        }
    }

    // In Stroom AI's chat, a plan drafted with nothing in its result for the agent to act on first (IndexPlans
    // .AGENT_FIRST) is put to the user at once: its table shown and its form asked in this call. Not a discovery plan,
    // which has no form, nor a call with changes or confirm.
    private boolean asksAtOnce(final ToolCall call,
                               final ToolCallContext context,
                               final Map<String, Object> drafted) {
        return context.userQuestions().canShow()
               && !ToolArgs.flag(call, CONFIRM_ARG)
               && ToolArgs.raw(call, CHANGES_ARG) == null
               && !drafted.containsKey(STATUS)
               // What the plan's expressions give over the sample is shown with its table before its form.
               && !drafted.containsKey(IndexPlans.SHOWN_WITH_TABLE)
               && drafted.get("plan") instanceof final Map<?, ?> plan
               && plan.get("discovery") == null
               && IndexPlans.agentFirst(drafted).isEmpty();
    }

    // The draft put to the user at once: what confirm=true gives (the plan shown whole right above its form, and the
    // user's answer), over the draft's own result.
    private Map<String, Object> confirmedAtOnce(final ToolCall call,
                                                final ToolCallContext context,
                                                final Map<String, Object> drafted) {
        final Map<String, Object> out = new LinkedHashMap<>(confirm(call, context, required(call, INDEX_NAME_ARG),
                StartOnboardingTool.streamIds(call, EVENTS_STREAM_IDS_ARG)));
        drafted.forEach(out::putIfAbsent);
        return out;
    }

    // --------------------------------------------------------------------------------
    // The draft.
    // --------------------------------------------------------------------------------

    private Map<String, Object> draft(final ToolCall call, final ToolCallContext context) {
        final String backend = required(call, BACKEND_ARG);
        if (!FieldPlans.BACKENDS.contains(backend)) {
            throw new ToolRefusal("backend is 'lucene' or 'elasticsearch', not '" + backend + "'");
        }
        final String indexName = required(call, INDEX_NAME_ARG);
        final List<Long> streamIds = StartOnboardingTool.streamIds(call, EVENTS_STREAM_IDS_ARG);
        if (ToolArgs.flag(call, CONFIRM_ARG) && ToolArgs.raw(call, CHANGES_ARG) == null) {
            return confirm(call, context, indexName, streamIds);
        }
        if (ToolArgs.raw(call, CHANGES_ARG) != null) {
            return withOldEvents(amend(call, context, indexName, streamIds), streamIds);
        }
        if (feedIndexes != null && IndexingArgs.discovery(call, DISCOVERY_ARG) == null) {
            // An aggregated feed's builds share one backend, kept in its registry.
            feedIndexes.get().checkBackend(call, context, buildOf(context, streamIds), backend,
                    ToolName.DRAFT_INDEX_MAPPING.id());
        }
        final Discovery discovery = IndexingArgs.discovery(call, DISCOVERY_ARG);
        if (discovery != null) {
            final Object timed = discoveryTime(call, context, indexName, discovery, streamIds);
            if (timed instanceof final Discovery chosen) {
                final List<String> warnings = new ArrayList<>();
                final Discovery settled = discoveryStandIns(call, context, indexName, chosen, streamIds, warnings);
                return draftDiscovery(backend, indexName, settled, warnings);
            }
            return castMap(timed);
        }
        if (!streamIds.isEmpty()) {
            // First, whatever else is asked: the streams must be Events (a Records stream, or a source's own data,
            // is refused with how to index it).
            inputs.requireEvents(streamIds);
        }
        final Draft draft = new Draft(call);
        final Optional<Map<String, Object>> carried = carriedOver(call, context, backend, indexName, streamIds,
                draft.convention);
        if (carried.isPresent()) {
            return withOldEvents(carried.get(), streamIds);
        }
        final Optional<Map<String, Object>> asked = askNaming(call, context, backend, indexName, draft, streamIds);
        if (asked.isPresent()) {
            return asked.get();
        }
        if (streamIds.isEmpty()) {
            throw new ToolRefusal("Give events_stream_ids: the Events streams the index will hold, to see which paths "
                                  + "they populate");
        }
        inputs.requireEvents(streamIds);
        if ((draft.exampleTemplate != null || draft.likeIndex != null) && FieldPlan.ELASTICSEARCH.equals(backend)) {
            // The example is kept in the build, in a doc named for its feed: a build with none yet is refused before
            // anything is drafted or kept.
            requireFeedForExample(streamIds);
        }
        final Map<String, Map<String, Object>> profiles = IndexingHelpers.conventions(knowledge);
        final String pasted = draft.exampleTemplate;
        if (draft.likeIndex != null && draft.exampleTemplate == null) {
            follow(call, context, indexName, draft);
        }
        if (draft.convention == null && draft.exampleTemplate != null) {
            // The example names the fields; a profile only says which event paths are worth indexing.
            draft.convention = profiles.containsKey("ecs")
                    ? "ecs"
                    : profiles.keySet().stream().findFirst().orElse(null);
            draft.profileOnly = true;
        }
        if (!profiles.containsKey(draft.convention)) {
            throw new ToolRefusal("No convention profile '" + (draft.convention == null
                    ? "None"
                    : draft.convention) + "'; ask the user for an example index template (or an existing index to "
                                  + "follow), or a convention: get_field_conventions backend=elasticsearch");
        }
        return withOldEvents(planned(call, context, backend, indexName, streamIds, profiles, draft, pasted),
                streamIds);
    }

    // --------------------------------------------------------------------------------
    // The plan confirmed.
    // --------------------------------------------------------------------------------

    // The plan put to the user to accept as it is or amend, in its own form (in place of the agent's own questions),
    // its table shown whole again first where it was shown long ago; without forms, the agent asks in the chat and
    // passes their answer. create_index_doc waits for it.
    private Map<String, Object> confirm(final ToolCall call,
                                        final ToolCallContext context,
                                        final String indexName,
                                        final List<Long> streamIds) {
        final String build = buildOf(context, streamIds);
        final FieldPlan plan = Optional.ofNullable(plans.drafted().get(indexName))
                .or(() -> plans.latest(build, indexName))
                .orElseThrow(() -> new ToolRefusal("No plan for index '" + indexName + "' to confirm: "
                                                   + "draft_index_mapping it first (without confirm)."));
        if (plan.discovery() != null) {
            throw new ToolRefusal("A discovery index's fields are its records' own: there is no plan to confirm. "
                                  + "Go on with save_xslt and create_index_doc.");
        }
        if (plans.confirmed(build, plan)) {
            return confirmed(plan, build, "The user confirmed this plan as it is already.");
        }
        final String accept = "Accept the " + plan.leafFields().size() + " fields as they are";
        final String table = IndexPlans.fieldTable(plan);
        if (consent.takesChatAnswer(context, ToolName.DRAFT_INDEX_MAPPING.id(), CONFIRM_QUESTION)) {
            final String given = NullSafe.trim(stringArg(call, USER_ANSWER_ARG));
            if (NullSafe.isBlankString(given)
                || ("true".equalsIgnoreCase(given) && !consent.wasAskedInChat(context,
                        ToolName.DRAFT_INDEX_MAPPING.id(), CONFIRM_QUESTION))) {
                // 'true' before the agent was told to ask is its own wish to go on, not the user's yes.
                consent.askInChat(context, ToolName.DRAFT_INDEX_MAPPING.id(), CONFIRM_QUESTION);
                final Map<String, Object> result = new LinkedHashMap<>();
                result.put(STATUS, "needs_user");
                if (!plans.inViewForForm(plan, null)) {
                    result.put("table", plans.showWhole(plan));
                }
                result.put("hint", consent.whyInChat(context, ToolName.DRAFT_INDEX_MAPPING.id(), CONFIRM_QUESTION)
                        + ". Ask the user in the chat "
                                   + "whether to accept the index plan for '" + indexName + "' as it is"
                                   + (result.containsKey("table")
                        ? " (show them the table first, as it is)"
                        : " (the table shown)") + ", or what to change; then call " + ToolName.DRAFT_INDEX_MAPPING.id()
                        + " index_name="
                                   + indexName + " " + CONFIRM_ARG + "=true " + USER_ANSWER_ARG
                                   + "=<their answer as they gave it, 'true' for accepting it as it is>.");
                return result;
            }
            return answered(plan, build, given, accept);
        }
        if (NullSafe.isNonBlankString(stringArg(call, USER_ANSWER_ARG))) {
            // Ignored here, it would only make each call differ from the one whose plan was shown, the form never
            // following.
            throw new ToolRefusal("Not confirmed: " + USER_ANSWER_ARG + " is only for a reply that said to ask in the "
                                  + "chat. Here a form asks the user: call " + ToolName.DRAFT_INDEX_MAPPING.id()
                                  + " index_name=" + indexName + " " + CONFIRM_ARG + "=true without "
                                  + USER_ANSWER_ARG + " (and don't ask the user yourself).");
        }
        if (context.userQuestions().canShow()) {
            // Stroom AI's chat: the plan's fields shown whole right above its form, both in this call (an agent given a
            // table to show would otherwise end its turn before its form). The form's details under the plan, one
            // message.
            ShownAgain.shownInChat(call, context.formTitled("Index plan"), consent.withDetails(call, context,
                    plans.showWhole(plan),
                    planRequest(indexName, plan, context, table, accept)));
        } else if (!plans.inViewForForm(plan, call.id())) {
            // Shown long ago, or changed since: shown whole again, right before its form.
            final String confirm = ToolName.DRAFT_INDEX_MAPPING.id() + " index_name=" + indexName + " " + CONFIRM_ARG
                    + "=true";
            final String why = plans.shownAgo(plan)
                    .map(elapsed -> ShownAgain.why(elapsed, IndexPlans.SHOWN_FRESH_MS, confirm))
                    .orElse("");
            final Map<String, Object> result = new LinkedHashMap<>();
            result.put(STATUS, "needs_showing");
            // The form's details shown with the plan: the call made again asks the form at once (one stop).
            result.put("table", consent.withDetails(call, context, plans.showWhole(plan),
                    planRequest(indexName, plan, context, table, accept)));
            result.put("hint", why + "Show the user the plan's fields (table) in your reply, as it is, whole. Then, "
                               + "straight away, call " + confirm + " again: the form putting it to them follows "
                               + "the table.");
            return result;
        }
        plans.formAskedBy(plan, call.id());
        consent.require(call, context.formTitled("Index plan"), planRequest(indexName, plan, context, table, accept));
        final Consent.Change amended = consent.changes(context).get(AMENDMENTS);
        final String answer = amended == null || NullSafe.isBlankString(amended.theirs())
                ? accept
                : amended.theirs().strip();
        return answered(plan, build, answer, accept);
    }

    // The form putting the plan to the user, bound to its table as shown.
    private static Consent.Request planRequest(final String indexName,
                                               final FieldPlan plan,
                                               final ToolCallContext context,
                                               final String table,
                                               final String accept) {
        final Map<String, Object> details = new LinkedHashMap<>();
        details.put("index", indexName);
        details.put("fields", CreateIndexDocTool.planShown(plan, context));
        return Consent.Request.confirmation(ToolName.DRAFT_INDEX_MAPPING.id(), "Index plan for '" + indexName + "'",
                details)
                // The acceptance a button, the user's amendments typed under it, as the catalogue's set form.
                .withSuggested(AMENDMENTS, "Your answer", accept)
                .withPlaceholder(AMENDMENTS, changesPlaceholder(plan))
                .boundTo(table);
    }

    // The amendments box's placeholder: its example names a field of this plan, not its time field (an example names
    // the form's own data, never an invented one), else what it is for alone.
    private static String changesPlaceholder(final FieldPlan plan) {
        return FormPlaceholders.of(plan.fields().stream()
                .map(PlannedField::name)
                .filter(name -> name != null && !name.equals(plan.timeField()))
                .findFirst()
                .map(name -> "Drop '" + name + "'")
                .orElse(null), CHANGES_PURPOSE);
    }

    // The user's answer: the plan accepted (recorded with the build), or their amendments for the agent to make.
    private Map<String, Object> answered(final FieldPlan plan,
                                         final String build,
                                         final String answer,
                                         final String accept) {
        if (answer.equalsIgnoreCase(accept) || Consent.exactly(answer, Consent.YES_ANSWERS).isPresent()) {
            plans.confirm(build, plan);
            return confirmed(plan, build, "The user accepted the plan as it is.");
        }
        final Map<String, Object> result = new LinkedHashMap<>();
        result.put(STATUS, "amended");
        result.put(AMENDMENTS, answer);
        result.put("hint", "The user answered the index plan's form: \"" + answer + "\". Nothing is confirmed. If it "
                           + "asks for changes, make them with " + ToolName.DRAFT_INDEX_MAPPING.id() + " index_name="
                           + plan.indexName() + " "
                           + CHANGES_ARG + "= (only what changes: the chat shows the rows it changes), then "
                           + CONFIRM_ARG + "=true puts the plan to them again. If it is a question, answer it in "
                           + "the chat, then " + CONFIRM_ARG + "=true again.");
        return result;
    }

    // The plan confirmed: create_index_doc next.
    private static Map<String, Object> confirmed(final FieldPlan plan, final String build, final String said) {
        final Map<String, Object> arguments = new LinkedHashMap<>();
        arguments.put("build", NullSafe.nonBlankStringElse(build, "<the build>"));
        arguments.put("backend", plan.backend());
        arguments.put("name", "<the index doc name>");
        if (plan.isElasticsearch()) {
            arguments.put("index_name", plan.indexName());
        }
        arguments.put("time_field", plan.timeField());
        final Map<String, Object> next = new LinkedHashMap<>();
        next.put("tool", ToolName.CREATE_INDEX_DOC.id());
        next.put("arguments", arguments);
        final Map<String, Object> result = new LinkedHashMap<>();
        result.put(STATUS, "confirmed");
        result.put("index_name", plan.indexName());
        result.put("hint", said + " Don't ask them about it again: create_index_doc (next) takes it from here.");
        result.put("next", next);
        return result;
    }

    // A plan drafted from Events their translation's code no longer writes is said, not refused: it is only read
    // (refuse where a verdict is recorded, warn where Events are only read).
    private Map<String, Object> withOldEvents(final Map<String, Object> result, final List<Long> streamIds) {
        final Optional<String> old = inputs.oldEvents(streamIds, "draft_index_mapping again over the new Events "
                                                                 + "streams, as their paths may differ");
        if (old.isEmpty()) {
            return result;
        }
        final Map<String, Object> said = new LinkedHashMap<>(result);
        said.put("old_events", old.get());
        return said;
    }

    // A draft under a new index name: the plan drafted for the same Events, backend and convention carried over, with
    // every change made to it, and its confirmation where its fields are as confirmed (otherwise, drafted again under
    // the index name the user chose, the plan comes back fresh without fields added earlier, which must be added and
    // confirmed again). Drafted afresh where the call gives an input that shapes a draft (an example, fields of the
    // agent's own, ...), or there is no such plan (IndexPlans#toCarryOver). Empty to draft.
    private Optional<Map<String, Object>> carriedOver(final ToolCall call,
                                                      final ToolCallContext context,
                                                      final String backend,
                                                      final String indexName,
                                                      final List<Long> streamIds,
                                                      final String convention) {
        if (streamIds.isEmpty() || DRAFT_INPUTS.stream().anyMatch(arg -> ToolArgs.raw(call, arg) != null)) {
            return Optional.empty();
        }
        final String build = buildOf(context, streamIds);
        final Optional<FieldPlan> from = plans.toCarryOver(build, backend, convention, indexName, streamIds);
        if (from.isEmpty()) {
            return Optional.empty();
        }
        final String before = from.get().indexName();
        FieldPlan plan = from.get().withIndexName(indexName);
        // An aggregated feed's source type group: checked against its index, as a draft is.
        Map<String, Object> feedIndex = Map.of();
        if (feedIndexes != null) {
            final FeedIndexDecisions.ForPlan forFeed = feedIndexes.get().forPlan(call, context, build, streamIds,
                    plan, ToolName.DRAFT_INDEX_MAPPING.id());
            plan = forFeed.plan();
            feedIndex = forFeed.said();
        }
        final boolean confirmed = plans.carryOver(build, from.get(), plan);
        examples.carryExample(build, before, indexName);
        final Map<String, Object> reply = plans.reply(plan, memory.planPopulation(indexName),
                inputs.translationWrites(streamIds));
        plans.keepForBuild(build, plan);
        final Map<String, Object> result = new LinkedHashMap<>();
        final Map<String, Object> renamedFrom = new LinkedHashMap<>();
        renamedFrom.put("index", before);
        renamedFrom.put("note", "The plan for '" + before + "' (drafted from these Events, for this backend and "
                                + "convention), with every change made to it, under this index name: nothing "
                                + "else changed.");
        result.put("renamed_from", renamedFrom);
        result.putAll(reply);
        if (confirmed) {
            result.put("hint", "The user confirmed this plan's fields for '" + before + "': it stands confirmed "
                               + "under this name, as only the name changed. Don't put it to them again: "
                               + ToolName.CREATE_INDEX_DOC.id() + " (next) takes it from here.");
            result.put("next", confirmed(plan, build, "").get("next"));
        }
        if (!feedIndex.isEmpty()) {
            result.put("feed_index", feedIndex);
        }
        return Optional.of(result);
    }

    // The build of the Events refused where it has no feed yet: an example is kept in a doc named for its feed
    // (IndexExamples#requireFeed). Nothing where no stream is given, or its build isn't known.
    private void requireFeedForExample(final List<Long> streamIds) {
        if (!streamIds.isEmpty()) {
            inputs.buildOfStream(streamIds.getFirst()).ifPresent(examples::requireFeed);
        }
    }

    // Elasticsearch without an example: the user is asked how fields are named, or confirms drafting from a
    // convention alone. Empty to go on.
    private Optional<Map<String, Object>> askNaming(final ToolCall call,
                                                    final ToolCallContext context,
                                                    final String backend,
                                                    final String indexName,
                                                    final Draft draft,
                                                    final List<Long> streamIds) {
        if (!FieldPlan.ELASTICSEARCH.equals(backend) || draft.exampleTemplate != null || draft.likeIndex != null) {
            return Optional.empty();
        }
        if (draft.convention != null && draft.convention.equals(draft.chosen.get("convention"))) {
            // The user chose this convention in get_field_conventions' form: asked once, not again.
            return Optional.empty();
        }
        // Names, types and structure come from what the environment already indexes: the agent asks the user, and
        // indexing from a convention alone is the user's call, made in a form, not the agent's.
        Map<String, Object> picked = Map.of();
        if (!ToolArgs.flag(call, WITHOUT_EXAMPLE_ARG)) {
            // The form leads to a paste, kept in a doc named for the build's feed: with no feed yet, refused first; a
            // convention with no example (without_example) is still drafted.
            requireFeedForExample(streamIds);
            final Map<String, Object> options = conventions.conventions(call, context, null,
                    FieldPlan.ELASTICSEARCH, null);
            // Answered in the form just now: drafted as the user chose (not asked again in the chat).
            picked = "chosen".equals(options.get("status"))
                    ? conventions.namingChosen(context)
                    : Map.of();
            if (!picked.isEmpty()) {
                draft.chosen = picked;
            }
            if (picked.get("like_index") != null) {
                draft.likeIndex = String.valueOf(picked.get("like_index"));
            } else if (picked.get("convention") != null) {
                draft.convention = String.valueOf(picked.get("convention"));
            } else {
                final Map<String, Object> result = new LinkedHashMap<>(options);
                result.put("drafted", false);
                result.put("hint", "Not drafted: ask the user for their example first, offering these options. Then "
                                   + "draft_index_mapping with example_template=... (pasted) or like_index=<uuid>; "
                                   + "only if they have neither, with convention=... and without_example=true, which "
                                   + "they confirm.");
                return Optional.of(result);
            }
        }
        if (!picked.isEmpty()) {
            return Optional.empty();
        }
        final Map<String, Object> details = new LinkedHashMap<>();
        details.put("field names and types from", draft.convention != null
                ? "the '" + draft.convention + "' convention"
                : "no convention given");
        details.put("index template", "built from Elasticsearch defaults, not from an index you already have");
        details.put("instead", "paste an example index template, or name an existing index in Stroom to follow");
        consent.require(call, context.formTitled("No example template"),
                Consent.Request.confirmation(ToolName.DRAFT_INDEX_MAPPING.id(),
                "Index '" + indexName
                                                                          + "' into Elasticsearch without an "
                                                                          + "example index template", details));
        return Optional.empty();
    }

    // Following another source's index is the user's choice, as the example is. Its index template and component
    // templates, read by Stroom where it can (pasting them is cumbersome); else its fields, read through Stroom. Either
    // way the user confirms what they'd get first. Returns to go on.
    private void follow(final ToolCall call,
                        final ToolCallContext context,
                        final String indexName,
                        final Draft draft) {
        final Optional<IndexExamples.FromIndex> fetched = examples.templateFromIndex(draft.likeIndex);
        final Map<String, Object> details = new LinkedHashMap<>();
        if (fetched.isPresent() && fetched.get().template() != null) {
            final IndexExamples.FromIndex read = fetched.get();
            draft.followed = read;
            draft.exampleTemplate = read.template();
            final List<Object> given = new ArrayList<>(read.components());
            given.addAll(draft.componentTemplates);
            draft.componentTemplates = given;
            final List<String> without = new ArrayList<>(draft.withoutComponents);
            without.addAll(read.missing());
            draft.withoutComponents = without;
            final List<String> parts = read.composedOf().stream().filter(n -> !read.missing().contains(n)).toList();
            details.put("follow", "Elastic Index doc '" + read.doc() + "'" + (NullSafe.isNonEmptyString(read.index())
                    ? " (index " + read.index() + ")"
                    : ""));
            details.put("read through Stroom", "its index template " + read.name() + (parts.isEmpty()
                    ? ""
                    : ", composed of " + String.join(", ", parts)));
            if (!read.unread().isEmpty()) {
                details.put("not readable through Stroom", "component templates "
                                                           + String.join(", ", new TreeSet<>(read.unread().keySet()))
                                                           + ": you'll be asked to paste them");
            }
            final List<String> readParts = new ArrayList<>(new TreeSet<>(parts.stream()
                    .filter(n -> !read.unread().containsKey(n))
                    .toList()));
            draft.likeNote = "followed Elastic Index doc '" + read.doc() + "': its index template " + read.name()
                             + (parts.isEmpty()
                    ? ""
                    : " and component templates " + ToolText.list(readParts)) + ", read through Stroom";
            draft.readDoc = read.doc();
        } else {
            final IndexExamples.FromFields read = examples.exampleFromIndex(draft.likeIndex);
            draft.exampleTemplate = read.template();
            draft.likeNote = read.note();
            draft.readDoc = read.doc();
            details.put("follow", "Elastic Index doc '" + read.doc() + "'" + (NullSafe.isNonEmptyString(read.index())
                    ? " (index " + read.index() + ")"
                    : ""));
            details.put("read through Stroom", read.fields() + " fields and their types, e.g. "
                                               + String.join(", ", read.examples().subList(0,
                    Math.min(3, read.examples().size()))));
            details.put("not readable through Stroom", "its settings, component templates, sub-fields and "
                                                       + "ignore_above: Elasticsearch defaults, unless you paste its "
                                                       + "index template");
            if (fetched.isPresent() && fetched.get().why() != null) {
                details.put("its index template", fetched.get().why());
                draft.likeNote += ". " + fetched.get().why();
            }
        }
        // Picked in get_field_conventions' form: the user isn't asked again (what can't be read through Stroom is
        // said in the result, for the agent to tell them).
        if (!draft.likeIndex.equals(draft.chosen.get("like_index"))) {
            consent.require(call, context.formTitled("Field names"),
                    Consent.Request.confirmation(ToolName.DRAFT_INDEX_MAPPING.id(), "Name the fields of index '"
                            + indexName + "' after an "
                                                       + "existing index in Stroom", details));
        }
        if (draft.followed != null) {
            // Agreed: not asked again when the draft is called again with a component Stroom couldn't read.
            memory.chooseNaming(Map.of("like_index", draft.likeIndex));
            draft.chosen = conventions.namingChosen(context);
        }
        if (draft.likeIndex.equals(draft.chosen.get("like_index")) && draft.followed == null) {
            draft.likeNote = (draft.likeNote == null
                    ? ""
                    : draft.likeNote + " ")
                             + "Not readable through Stroom, so tell the user: its index template itself (settings, "
                             + "component templates, keyword sub-fields, ignore_above), Elasticsearch defaults for "
                             + "those unless they paste it.";
        }
    }

    // The plan, from the convention's paths the sample populates, named after the example where there is one.
    private Map<String, Object> planned(final ToolCall call,
                                        final ToolCallContext context,
                                        final String backend,
                                        final String indexName,
                                        final List<Long> streamIds,
                                        final Map<String, Map<String, Object>> profiles,
                                        final Draft draft,
                                        final String pasted) {
        final Map<String, Object> profile = profiles.get(draft.convention);
        final Map<String, Object> events = inputs.summariseEvents(streamIds);
        final Map<String, Double> populated = IndexingInputs.population(events);
        // An aggregated feed's source type group: what its translation writes (and, for an index shared at the
        // user's word, what the other groups' translations write) is planned, whether or not the sample's Events
        // have it.
        final String build = buildOf(context, streamIds);
        final List<String> groupPaths = feedIndexes == null
                ? List.of()
                : feedIndexes.get().writtenByGroups(call, build, streamIds);
        groupPaths.forEach(path -> populated.putIfAbsent(path, FeedIndexDecisions.WRITTEN_SHARE));
        final List<PlannedField> fields = new ArrayList<>(List.of(PlannedField.of("StreamId", "id", "@StreamId"),
                PlannedField.of("EventId", "id", "@EventId")));
        final List<String> unused = new ArrayList<>();
        final List<String> mapped = new ArrayList<>();
        fieldMap(profile).forEach((path, spec) -> {
            if (draft.exampleTemplate != null && path.startsWith("EventDetail/*/")) {
                // Any action's Action or Outcome as one field (ECS's event.action): ECS's way, not the example's,
                // which names each action's own (Authenticate.Action).
                return;
            }
            // A name is planned once, from the first of its paths the sample populates (the client's address, else the
            // source address of whichever Network action the event records). A path with a fallback reads the fallback
            // where the event has none (ECS's event.action: an action's Action, else the event's TypeId, as most
            // actions have no Action: per event, its own Action where it has one).
            final String name = String.valueOf(spec.get("name"));
            final String fallback = spec.get(FALLBACK) == null
                    ? null
                    : String.valueOf(spec.get(FALLBACK));
            final boolean held = holds(path, populated) || (fallback != null && holds(fallback, populated));
            if (held && fields.stream().noneMatch(f -> f.name().equals(name))) {
                fields.add(PlannedField.builder()
                        .name(name)
                        .type(String.valueOf(spec.get("type")))
                        .source(fallback == null
                                ? path
                                : FieldPlans.orElse(path, fallback))
                        .expression(spec.get("value") == null
                                ? null
                                : String.valueOf(spec.get("value")))
                        .build());
                mapped.add(path);
            } else if (held) {
                mapped.add(path);
            } else {
                unused.add(path);
            }
        });
        final EcsSchema ecs = plans.ecs();
        final List<String> namespaces = new ArrayList<>(ToolArgs.strings(call, CUSTOM_NAMESPACES_ARG));
        final String own = actionNamespace(draft, indexName, ecs, namespaces);
        final List<PlannedField> extras = IndexingArgs.fields(call, EXTRA_FIELDS_ARG);
        final List<String> draftNotes = new ArrayList<>();
        if (draft.exampleTemplate == null) {
            // The agent's own fields first: one of a path's own takes the path, so the tool plans no field of its own
            // for it, and one named as a convention field replaces it. Otherwise, added last, an extra field of a name
            // already planned is ignored, and one reading an action's path can't stop the tool's own field for it,
            // which then clashes with the agent's names.
            withExtras(fields, extras, draftNotes);
        }
        final Set<String> planned = new LinkedHashSet<>();
        fields.forEach(field -> planned.add(field.name()));
        actionFields(populated, fields, mapped, "nested".equals(profile.get("structure")), own, unionNames(extras));
        final List<String> ecsData = ecsDataFields(draft, events, fields, ecs);
        // The fields the tool planned of its own accord (an action's elements, ECS-named Data): renamed where they
        // clash with one given or the convention's.
        final Set<String> tools = new LinkedHashSet<>();
        fields.stream().map(PlannedField::name).filter(name -> !planned.contains(name)).forEach(tools::add);
        final List<String> exampleNotes = new ArrayList<>();
        boolean subobjects = true;
        if (draft.exampleTemplate != null) {
            final Object named = fromExample(draft, profiles, populated, fields, exampleNotes);
            if (named instanceof final Map<?, ?> wanted) {
                return castMap(wanted);
            }
            subobjects = !Boolean.FALSE.equals(named);
        }
        if (draft.exampleTemplate != null) {
            withExtras(fields, extras, draftNotes);
            // Named after the example first, so a path one is given for may already be read by a field the tool
            // named: the given one takes the path over, so no path is indexed twice.
            ExamplePlans.takeOverPaths(fields, extras.stream().map(PlannedField::name).toList(), draftNotes);
            tools.removeAll(extras.stream().map(PlannedField::name).toList());
        }
        // Nested Data (a structured old/new value), named as the plan names its fields: after the example, so its names
        // are the example's style.
        final NestedData.Planned nested = nestedData(events, backend, subobjects, fields, profile, own);
        fields.addAll(nested.fields());
        nested.fields().forEach(field -> tools.add(field.name()));
        String timeField = fields.stream()
                .filter(f -> "EventTime/TimeCreated".equals(f.source()))
                .map(PlannedField::name)
                .findFirst()
                .orElse("EventTime");
        // A data stream's documents need @timestamp; an example with neither names the time its own way (EventTime).
        if (FieldPlan.ELASTICSEARCH.equals(backend) && fields.stream().noneMatch(f -> "@timestamp".equals(f.name()))
            && (draft.composedExample == null || ExamplePlans.timestamped(draft.composedExample))) {
            fields.add(PlannedField.of("@timestamp", "date", "EventTime/TimeCreated"));
            timeField = "@timestamp";
        }
        // Not given: the shared templates the environment's indexing pipelines call, called here too (shared=[]
        // says this index differs).
        final List<String> sharedNotes = new ArrayList<>();
        final List<SharedTemplate> shared = ToolArgs.raw(call, SHARED_ARG) == null
                ? SiblingSharedCalls.forPlan(siblingSharedCalls.forStage(InstructionRules.INDEXING), sharedNotes)
                : IndexingArgs.shared(call, SHARED_ARG);
        sharedFields(shared, fields, exampleNotes);
        if (FieldPlan.ELASTICSEARCH.equals(backend) && subobjects) {
            IndexFieldClashes.renameTools(fields, tools, draftNotes);
            IndexFieldClashes.refuseOthers(fields, tools, extras, draftNotes);
        }
        IndexFieldClashes.alsoFrom(fields, tools, draftNotes);
        // A Data entry read under several action elements is read under any (e.g. organization.id a union of five
        // actions' Data).
        final PlanSources.Collapsed anyAction = PlanSources.anyActionData(fields);
        fields.clear();
        fields.addAll(anyAction.fields());
        draftNotes.addAll(anyAction.notes());
        if ("ecs".equals(draft.convention) && draft.exampleTemplate != null && ecs != null) {
            // The user's example names the fields: its top-level names are theirs, declared, not reported as un-ECS.
            final Set<String> theirs = new TreeSet<>();
            fields.forEach(f -> theirs.add(f.name().split("\\.", -1)[0]));
            theirs.removeAll(ecs.topLevel());
            theirs.removeAll(namespaces);
            theirs.removeAll(Set.of("StreamId", "EventId"));
            namespaces.addAll(theirs);
        }
        final String convention = ExamplePlans.planConvention(draft.convention, draft.profileOnly,
                draft.composedExample);
        FieldPlan plan = new FieldPlan(backend, indexName, timeField, fields,
                ToolArgs.strings(call, DROP_WHEN_ARG), null, List.of(), shared, subobjects, convention,
                "ecs".equals(convention) ? namespaces : List.of(), XsltStyle.DEFAULT, Map.of(),
                eventsNamespace(events));
        plan = IndexPlanArgs.withGiven(plan, call);
        if ((pasted != null || draft.likeIndex != null) && FieldPlan.ELASTICSEARCH.equals(backend)) {
            keepExample(draft, indexName, streamIds.getFirst(), pasted, exampleNotes);
        }
        plan = plans.withCardinality(plan);
        final GroupedFields.Grouped grouped = grouped(call, plan, build, streamIds);
        plan = grouped.plan();
        draftNotes.addAll(grouped.notes());
        if (draft.exampleTemplate == null) {
            // The fields named of the tool's own accord typed by what the Events hold (free text, measures); the
            // convention's and the agent's keep their types.
            final Set<String> typed = new HashSet<>(Set.of("StreamId", "EventId", "@timestamp"));
            fieldMap(profile).values().forEach(spec -> typed.add(String.valueOf(spec.get("name"))));
            extras.forEach(extra -> typed.add(extra.name()));
            plan = plan.withFields(PlanSources.typedByValues(plan.fields(), valuesByPath(events),
                    name -> !typed.contains(name)));
        }
        final List<String> standInWarnings = new ArrayList<>();
        plan = eventStandIns(call, context, indexName, plan, events, standInWarnings);
        // An aggregated feed's source type group has an index of its own, unless the user asked to share one.
        final Map<String, Object> feedIndex;
        if (feedIndexes != null) {
            final FeedIndexDecisions.ForPlan forFeed = feedIndexes.get().forPlan(call, context, build, streamIds,
                    plan, ToolName.DRAFT_INDEX_MAPPING.id(), true);
            plan = forFeed.plan();
            feedIndex = forFeed.said();
        } else {
            feedIndex = Map.of();
        }
        final Map<String, Double> withNames = IndexingInputs.populationWithDataNames(events);
        final Predicate<String> written = inputs.translationWrites(streamIds);
        // The translation mapping changed under the build's plan: drafted again from it, the user's choices kept.
        final FieldPlan fresh = plan;
        final Optional<IndexPlanRedraft.Redrafted> redrafted = plans.latestBehindMapping(build, indexName)
                .map(latest -> IndexPlanRedraft.redraft(latest, fresh, plans.proposedBefore(build, indexName),
                        source -> written.test(source) || NullSafe.getOrElse(FieldPlans.populationOf(source,
                                withNames), share -> share > 0, false),
                        ToolArgs.strings(call, CUSTOM_NAMESPACES_ARG)));
        if (redrafted.isPresent()) {
            // The kept plan's variables and functions stand unless others are given now.
            plan = IndexPlanArgs.withGiven(plans.withCardinality(redrafted.get().plan()), call);
        }
        PlanSources.refuseRecipientsAsActor(plan, populated.keySet());
        final PlanSampleValues.Read read = PlanSampleValues.records(streamReader, streamIds);
        final PlanSampleValues.Sampled sampled = PlanSampleValues.of(plan, read);
        draftNotes.addAll(leftOutNotes(plan, read, profiles, plans.removedSources(build, plan)));
        plans.keepProposal(build, fresh);
        final String replaces = stringArg(call, REPLACES_ARG);
        final Map<String, Object> replaced = replaces == null
                ? null
                : replaced(replaces, plan, populated);
        memory.keepPlanPopulation(plan.indexName(), withNames);
        memory.keepPlanStreams(plan.indexName(), streamIds);
        memory.keepPlanExample(plan.indexName(), FieldPlan.ELASTICSEARCH.equals(backend)
                ? draft.composedExample
                : null);
        final Map<String, Object> reply = new LinkedHashMap<>(plans.reply(plan, withNames, written));
        plans.keepForBuild(buildOf(context, streamIds), plan);
        // No XSLT here: save_xslt index_plan= generates it, and half the reply was code the agent never reads.
        final Map<String, Object> result = new LinkedHashMap<>();
        if (replaced != null) {
            result.put("replaced", replaced);
        }
        redrafted.ifPresent(again -> result.put("redrafted", again.said()));
        for (final String key : List.of("plan", "problems", "rendered")) {
            result.put(key, reply.remove(key));
        }
        if (FieldPlan.ELASTICSEARCH.equals(backend) && draft.composedExample != null) {
            result.put("rendered", exampleRendered(plan, draft.composedExample));
        }
        result.put("convention_paths_not_in_sample", unused);
        result.putAll(reply);
        if (draft.exampleTemplate != null || !shared.isEmpty()) {
            result.put("from_example", exampleNotes);
        }
        if (!sharedNotes.isEmpty()) {
            result.put("shared_from_pipelines", sharedNotes);
        }
        if (!ecsData.isEmpty()) {
            result.put("ecs_data_elements", ecsData);
        }
        if (!nested.notes().isEmpty()) {
            result.put("nested_data", nested.notes());
        }
        if (!draftNotes.isEmpty()) {
            result.put("draft_notes", draftNotes);
        }
        if (!feedIndex.isEmpty()) {
            result.put("feed_index", feedIndex);
        }
        if (!groupPaths.isEmpty()) {
            result.put("group_paths", "The paths the source type group's translation writes are planned (with "
                                      + "those of the other groups of an index shared at the user's word): a "
                                      + "field none of the sample's Events have is one its mapping writes.");
        }
        if (!standInWarnings.isEmpty()) {
            final List<Object> warnings = result.get("warnings") instanceof final List<?> given
                    ? new ArrayList<>(given)
                    : new ArrayList<>();
            warnings.addAll(standInWarnings);
            result.put("warnings", warnings);
        }
        sampled.addTo(result);
        return result;
    }

    /// Values the Events hold for none in the planned fields (`-`, `N/A`, ...; [Placeholders]), put to the user in one
    /// form: each indexed as missing (left out), as null, or as written (e.g. W3C logs' `-` for a missing address, kept
    /// in the Events, is refused by an Elasticsearch ip field). Elasticsearch only: a Lucene field takes any text. The
    /// answers are kept for the session; without forms the agent is told to ask.
    ///
    /// @return The plan with what the user chose.
    @SuppressWarnings("unchecked")
    private FieldPlan eventStandIns(final ToolCall call,
                                    final ToolCallContext context,
                                    final String indexName,
                                    final FieldPlan plan,
                                    final Map<String, Object> events,
                                    final List<String> warnings) {
        final Map<String, String> remembered = memory.standInsChosen(indexName);
        final Map<String, List<String>> rememberedFields = memory.standInFieldsChosen(indexName);
        if (!plan.isElasticsearch()
            || !(events.get(StreamSummaries.VALUES_BY_PATH) instanceof final Map<?, ?> valuesByPath)) {
            return plan.withStandIns(remembered, rememberedFields);
        }
        final Map<String, List<String>> byField = new LinkedHashMap<>();
        // A keyword or text field indexes any text: there only the usual stand-ins are asked, not misfits.
        final Set<String> textFields = new HashSet<>();
        for (final PlannedField field : plan.leafFields()) {
            if (!JsonValues.truthy(field.source())) {
                continue;
            }
            if (FieldPlans.takesText(field.type())) {
                textFields.add(field.name());
            }
            final List<String> values = new ArrayList<>();
            valuesByPath.forEach((path, held) -> {
                if (FieldPlans.sourceMatches(field.source(), String.valueOf(path))) {
                    values.addAll((List<String>) held);
                }
            });
            if (!values.isEmpty()) {
                byField.put(field.name(), values);
            }
        }
        final Set<String> decided = new HashSet<>(plan.standIns().keySet());
        decided.addAll(remembered.keySet());
        final List<Placeholders.Found> found = Placeholders.find(byField, decided, textFields);
        if (found.isEmpty()) {
            return plan.withStandIns(remembered, rememberedFields);
        }
        final Optional<Map<String, String>> answers = consent.chooseEach(call, context.formTitled("Stand-in values"),
                ToolName.DRAFT_INDEX_MAPPING.id(),
                PlaceholderChoices.EVENTS_INTRO,
                PlaceholderChoices.questions(found, List.copyOf(PlaceholderChoices.EVENTS_OPTIONS.keySet())));
        if (answers.isEmpty()) {
            found.forEach(each -> warnings.add("placeholder " + PlaceholderChoices.question(each) + " looks like a "
                                               + "stand-in for none: ask the user whether to index it as missing, "
                                               + "null or as written, and give the plan you save (save_xslt "
                                               + "index_plan=) stand_ins={'" + each.value() + "': 'leave_out', "
                                               + "'null' or 'keep'}"));
            return plan.withStandIns(remembered, rememberedFields);
        }
        final Map<String, String> chosen = new LinkedHashMap<>();
        PlaceholderChoices.byValue(found, answers.get())
                .forEach((value, label) -> chosen.put(value, PlaceholderChoices.EVENTS_OPTIONS.get(label)));
        memory.chooseStandIns(indexName, chosen);
        // Each answer applies to the fields the value was found in and asked about, not every field holding it
        // (`Unknown` left out of service.environment is still an event.code).
        final Map<String, List<String>> scopes = new LinkedHashMap<>();
        found.stream()
                .filter(each -> chosen.containsKey(each.value()))
                .forEach(each -> scopes.put(each.value(), each.fields()));
        memory.chooseStandInFields(indexName, scopes);
        final Map<String, String> all = new LinkedHashMap<>(remembered);
        all.putAll(chosen);
        final Map<String, List<String>> allFields = new LinkedHashMap<>(rememberedFields);
        allFields.putAll(scopes);
        return plan.withStandIns(all, allFields);
    }

    // The values the sample's Events hold that the plan leaves out (UnreadValues): one note, for the user to decide on
    // before anything is indexed, as a change after indexing means indexing again. The paths of fields the user took
    // out of the plan are left out of it.
    private static List<String> leftOutNotes(final FieldPlan plan,
                                             final PlanSampleValues.Read read,
                                             final Map<String, Map<String, Object>> profiles,
                                             final Set<String> removed) {
        final PlannedValues values = PlannedValues.of(plan, read.records());
        if (values.unreadable() != null || values.indexed() == 0) {
            return List.of();
        }
        final List<String> lost = UnreadValues.check(plan, List.of(values), profiles, removed).lostSaid();
        if (lost.isEmpty()) {
            return List.of();
        }
        return List.of("Values no field holds: " + String.join(" ", lost) + " Tell the user before indexing: each "
                       + "path can also feed its field where an event has nothing at the field's own path, be a field "
                       + "of its own, or stay out (changes=).");
    }

    // The build the Events are from: the one whose pipeline wrote them, else the session's.
    private String buildOf(final ToolCallContext context, final List<Long> streamIds) {
        if (feedIndexes == null) {
            return null;
        }
        return streamIds.isEmpty()
                ? feedIndexes.get().currentBuild(context)
                : inputs.buildOfStream(streamIds.getFirst()).orElseGet(() -> feedIndexes.get().currentBuild(context));
    }

    // The namespace the sample Events are written in where it is not event-logging:3 (an environment's fork of the
    // schema), else null: the indexing XSLT reads them in it.
    static String eventsNamespace(final Map<String, Object> events) {
        return events.get(StreamSummaries.EVENTS_NAMESPACE) instanceof final String namespace
                ? namespace
                : null;
    }

    // ECS has no place for an action's own elements (Authenticate/User/Id): they go under the source's namespace,
    // as ECS asks, not a top-level group per action (e.g. not authenticate.*, authorise.*, copy.* in an ECS plan).
    private static String actionNamespace(final Draft draft,
                                          final String indexName,
                                          final EcsSchema ecs,
                                          final List<String> namespaces) {
        if (!"ecs".equals(draft.convention) || draft.exampleTemplate != null || ecs == null) {
            return null;
        }
        final List<String> clash = namespaces.stream().filter(n -> ecs.topLevel().contains(n)).toList();
        if (!clash.isEmpty()) {
            throw new ToolRefusal("custom_namespaces " + ToolText.list(clash) + ": ECS's own top-level names, so "
                                  + "not a namespace of the source's: name it after the source or organisation (e.g. "
                                  + ecs.sourceNamespace(indexName) + ")");
        }
        if (namespaces.isEmpty()) {
            namespaces.add(ecs.sourceNamespace(indexName));
        }
        return namespaces.getFirst();
    }

    // What happened, from the event's action element (Alert's Type and Severity, Authenticate's Action and Outcome,
    // Process, Update), planned by default: a user asked for these each time. Network's are the profile's. A path a
    // field of the agent's reads as one of a union (all the users an event names) isn't taken by it: the path keeps a
    // field of its own too (e.g. user.id of every user beside sender.id and recipient.id).
    private static void actionFields(final Map<String, Double> populated,
                                     final List<PlannedField> fields,
                                     final List<String> mapped,
                                     final boolean nested,
                                     final String own,
                                     final Set<String> unions) {
        int added = 0;
        for (final String path : new TreeMap<>(populated).keySet()) {
            if (added >= ACTION_FIELDS || !holds(path, populated) || !path.startsWith("EventDetail/")
                || List.of(path.split("/", -1)).contains("Data") || path.startsWith("EventDetail/Network/")
                || ExampleNames.fieldGroup(path) == null
                || fields.stream().anyMatch(f -> !unions.contains(f.name())
                                                 && FieldPlans.sourceMatches(f.source(), path))
                || mapped.stream().anyMatch(m -> FieldPlans.sourceMatches(m, path))) {
                continue;
            }
            final Set<String> taken = new LinkedHashSet<>();
            fields.forEach(f -> taken.add(f.name()));
            String name = nested
                    ? ExampleNames.nestedName(path, "ecs")
                    : ExampleNames.derive(path, "pascal", false, taken);
            name = name != null && own != null
                    ? own + "." + name
                    : name;
            if (name == null || name.isEmpty() || taken.contains(name)) {
                continue;
            }
            final String type = path.endsWith("/Success")
                    ? "boolean"
                    : path.endsWith("/Port")
                            ? "long"
                            : "keyword";
            fields.add(PlannedField.of(name, type, path));
            added++;
        }
    }

    // The sample's nested Data planned by its shape (NestedData): named as the plan's fields are (their style, else the
    // convention's structure), under the source's own namespace for ECS; one a field reads already is left to it.
    private static NestedData.Planned nestedData(final Map<String, Object> events,
                                                 final String backend,
                                                 final boolean subobjects,
                                                 final List<PlannedField> fields,
                                                 final Map<String, Object> profile,
                                                 final String own) {
        final List<String> names = fields.stream().map(PlannedField::name).toList();
        final boolean nested = "nested".equals(profile.get("structure"));
        final String style = Objects.requireNonNullElse(ExampleNames.exampleNaming(names), nested
                ? "ecs"
                : "pascal");
        final boolean dotted = ExampleNames.exampleNaming(names) == null
                ? nested
                : ExampleNames.exampleDotted(names);
        return NestedData.plan(NestedData.held(events), backend, new NestedData.Naming(style, dotted, own),
                subobjects, new LinkedHashSet<>(names),
                path -> fields.stream().anyMatch(field -> FieldPlans.readsWithin(field.source(), path)));
    }

    // The agent's extra fields in the plan: one named as a field already planned replaces it, said in the notes.
    private static void withExtras(final List<PlannedField> fields,
                                   final List<PlannedField> extras,
                                   final List<String> notes) {
        for (final PlannedField extra : extras) {
            final int at = IntStream.range(0, fields.size())
                    .filter(i -> fields.get(i).name().equals(extra.name()))
                    .findFirst()
                    .orElse(-1);
            if (at < 0) {
                fields.add(extra);
            } else {
                if (!fields.get(at).source().equals(extra.source())) {
                    notes.add("'" + extra.name() + "' from extra_fields (" + extra.source() + ") replaces the "
                              + "one planned (" + fields.get(at).source() + ")");
                }
                fields.set(at, extra);
            }
        }
    }

    // The names of the extra fields whose sources are unions of paths.
    private static Set<String> unionNames(final List<PlannedField> extras) {
        final Set<String> out = new LinkedHashSet<>();
        extras.stream()
                .filter(extra -> JsonValues.truthy(extra.source()) && FieldPlans.branches(extra.source()).size() > 1)
                .forEach(extra -> out.add(extra.name()));
        return out;
    }

    // ECS: a Data element whose name is an ECS field's, written another way (source_ip, SourceIp as source.ip),
    // under that name and ECS's type. A draft for the user to review: abbreviations (src_ip) are not guessed.
    private static List<String> ecsDataFields(final Draft draft,
                                              final Map<String, Object> events,
                                              final List<PlannedField> fields,
                                              final EcsSchema ecs) {
        final List<String> ecsData = new ArrayList<>();
        if (!"ecs".equals(draft.convention) || ecs == null
            || !(events.get("data_names") instanceof final Map<?, ?> dataNames)) {
            return ecsData;
        }
        // Each ECS name with every path its Data is read at: one field, a union where it is under several (read under
        // any action where those are actions: PlanSources.anyActionData).
        final Map<String, List<String>> sources = new LinkedHashMap<>();
        final Map<String, String> said = new LinkedHashMap<>();
        dataNames.forEach((path, names) -> {
            if (!(names instanceof final Map<?, ?> byName)) {
                return;
            }
            for (final Object item : byName.keySet()) {
                final String dataName = String.valueOf(item);
                final String ecsName = ecs.forDataName(dataName);
                if (ecsName != null && !dataName.contains("'")
                    && fields.stream().noneMatch(f -> f.name().equals(ecsName))) {
                    sources.computeIfAbsent(ecsName, name -> new ArrayList<>())
                            .add(path + "[@Name='" + dataName + "']/@Value");
                    said.merge(ecsName, "Data '" + dataName + "' (" + path, (a, b) -> a + ", " + path);
                }
            }
        });
        sources.forEach((ecsName, paths) -> {
            fields.add(PlannedField.of(ecsName, ecs.planType(ecsName), String.join(" | ", paths)));
            ecsData.add(said.get(ecsName) + ") as ECS's " + ecsName);
        });
        return ecsData;
    }

    // The fields named after the example: a needs_components reply while its components aren't given, else
    // whether the index takes subobjects (false only when the example says so).
    private Object fromExample(final Draft draft,
                               final Map<String, Map<String, Object>> profiles,
                               final Map<String, Double> populated,
                               final List<PlannedField> fields,
                               final List<String> exampleNotes) {
        final Map<String, Object> example = IndexTemplates.parseTemplate(draft.exampleTemplate).body();
        final Map<String, Map<String, Object>> components = examples.givenComponents(draft.componentTemplates,
                JsonValues.strings(example.get("composed_of")), draft.exampleTemplate);
        final Map<String, Object> wanted = IndexingHelpers.componentsWanted(example, components,
                draft.withoutComponents);
        if (wanted != null) {
            if (draft.followed != null && !draft.followed.unread().isEmpty()) {
                wanted.put("hint", "Stroom read the index template of '" + draft.followed.doc() + "' but not the "
                                   + "component templates " + ToolText.list(new TreeSet<>(
                        draft.followed.unread().keySet())) + " (Elasticsearch: "
                                   + draft.followed.unread().values().iterator().next() + "). " + wanted.get("hint"));
            }
            return wanted;
        }
        final Map<String, Object> composed = TemplateMappings.compose(example, components).body();
        draft.composedExample = composed;
        final Map<String, Set<String>> known = new LinkedHashMap<>();
        profiles.values().forEach(other -> fieldMap(other).forEach((path, spec) ->
                known.computeIfAbsent(path, k -> new LinkedHashSet<>()).add(String.valueOf(spec.get("name")))));
        final List<String> sample = new ArrayList<>(new TreeSet<>(populated.keySet().stream()
                .filter(path -> holds(path, populated))
                .toList()));
        final ExampleNames.Named named = ExampleNames.namesFromExample(fields.stream().map(PlannedField::toJson)
                .toList(), TemplateMappings.readMappingFields(composed), known, sample);
        fields.clear();
        named.fields().forEach(field -> fields.add(PlannedField.fromJson(field)));
        exampleNotes.addAll(named.notes());
        if (draft.likeNote != null) {
            exampleNotes.addFirst(draft.likeNote);
        }
        // Documents are written nested whatever the example; subobjects: false changes how the index maps them.
        if (composed.get("template") instanceof final Map<?, ?> template
            && template.get("mappings") instanceof final Map<?, ?> mappings
            && Boolean.FALSE.equals(mappings.get("subobjects"))) {
            exampleNotes.add("the example sets subobjects: false: the index maps each dotted name (user.id) as a "
                             + "field of its own; documents are still written nested");
            return false;
        }
        return true;
    }

    // The shared template writes the fields: they stay in the plan (the index maps them) but the XSLT calls the
    // template instead of writing them, so each is written once. Which fields, read from the shared XSLT itself,
    // found by name as Stroom resolves the import.
    private void sharedFields(final List<SharedTemplate> shared,
                              final List<PlannedField> fields,
                              final List<String> exampleNotes) {
        for (final SharedTemplate use : shared) {
            final Optional<XsltDoc> found = pipelineIndex.list(XsltDoc.TYPE).stream()
                    .filter(ref -> use.href().equals(ref.getName()))
                    .findFirst()
                    // Listed, but gone or unreadable: as if not found.
                    .flatMap(ref -> documentAccess.read(ref, XsltDoc.class));
            final Map<String, String> values = new LinkedHashMap<>();
            found.map(doc -> SharedXslt.jsonValues(NullSafe.string(doc.getData()), use.template()))
                    .orElse(Map.of())
                    .forEach((key, element) -> {
                        if (key.equals(use.at()) || key.startsWith(use.at() + ".")) {
                            values.put(key, element);
                        }
                    });
            if (values.isEmpty()) {
                values.put(use.at(), "string");
            }
            values.forEach((name, element) -> {
                if (fields.stream().noneMatch(f -> f.name().equals(name))) {
                    fields.add(PlannedField.of(name, "number".equals(element)
                            ? "long"
                            : "boolean".equals(element)
                                    ? "boolean"
                                    : "keyword", "shared:" + use.template()));
                }
            });
            exampleNotes.add(ToolText.list(new TreeSet<>(values.keySet())) + ": written by the shared template "
                             + use.template() + " (" + use.href() + ")" + (found.isPresent()
                    ? ""
                    : "; not found as an XSLT document, so typed as a keyword"));
        }
    }

    // Followed from an existing index too: where the user chose to follow one (nothing to paste),
    // propose_index_template, given no example, must not ask them to paste one.
    private void keepExample(final Draft draft,
                             final String indexName,
                             final long firstStream,
                             final String pasted,
                             final List<String> exampleNotes) {
        final Optional<String> build = inputs.buildOfStream(firstStream);
        if (build.isEmpty()) {
            return;
        }
        try {
            final List<String> components = pasted == null && draft.followed == null
                    ? List.of()
                    : draft.componentTemplates.stream()
                            .map(c -> c instanceof final String text
                                    ? text
                                    : ToolJson.dumps(c))
                            .toList();
            final String how;
            if (pasted != null) {
                how = IndexExamples.PASTED;
            } else if (draft.followed != null) {
                how = "read through Stroom from Elastic Index doc '" + draft.readDoc + "', which the user chose to "
                      + "follow: its index template and component templates";
            } else {
                how = "read through Stroom from Elastic Index doc '" + draft.readDoc + "', which the user chose to "
                      + "follow: " + IndexExamples.FIELDS_ONLY;
            }
            final String kept = examples.keepExample(build.get(), indexName, pasted != null
                    ? pasted
                    : draft.exampleTemplate, components, how);
            exampleNotes.add("the example is kept in build " + build.get() + " ('" + kept + "'): "
                             + "propose_index_template follows it even if it isn't given again");
        } catch (final ToolRefusal e) {
            throw e;
        } catch (final RuntimeException e) {
            // Keeping it is a convenience; the plan stands without it.
            LOGGER.warn(() -> LogUtil.message(
                    "Couldn't keep the example index template in build {}: {}",
                    build.get(),
                    e.getMessage()));
        }
    }

    // --------------------------------------------------------------------------------
    // A discovery index.
    // --------------------------------------------------------------------------------

    /// The discovery index's time field, confirmed by the user when the records hold more than one field of times (it
    /// becomes @timestamp, and with it whether the index is a data stream), or when the one proposed holds no times.
    /// The answer is kept for the session, so the user isn't asked again.
    ///
    /// @return The discovery to draft, or the reply asking which field.
    private Object discoveryTime(final ToolCall call,
                                 final ToolCallContext context,
                                 final String indexName,
                                 final Discovery discovery,
                                 final List<Long> streamIds) {
        if (streamIds.isEmpty()) {
            return discovery;
        }
        final String text = discoveryText(discovery, streamIds);
        final Optional<String> remembered = memory.timeChosen(indexName);
        if (remembered.isPresent()) {
            return withTimestamp(discovery, remembered.get());
        }
        if (discovery.timestampChosenByUser()) {
            return discovery;
        }
        final List<String> candidates = new ArrayList<>();
        try {
            if (!text.isBlank() && SampleProfiler.profile(text).get("fields") instanceof final List<?> fields) {
                for (final Object item : fields) {
                    if (item instanceof final Map<?, ?> field && field.get("field") != null
                        && String.valueOf(field.get("type")).startsWith("timestamp")) {
                        candidates.add(String.valueOf(field.get("field")));
                    }
                }
            }
        } catch (final RuntimeException e) {
            return discovery;
        }
        final String proposed = discovery.timestampField();
        if (candidates.isEmpty() || candidates.equals(List.of(proposed))) {
            return discovery;
        }
        final List<String> ordered = new ArrayList<>();
        if (candidates.contains(proposed)) {
            ordered.add(proposed);
        }
        candidates.stream().filter(c -> !c.equals(proposed)).forEach(ordered::add);
        final Map<String, String> labels = new LinkedHashMap<>();
        ordered.forEach(c -> labels.put(c.equals(proposed)
                ? c + " (proposed)"
                : c, c));
        final Optional<String> chosen = consent.choose(call, context.formTitled("Record time"),
                ToolName.DRAFT_INDEX_MAPPING.id(),
                "Which field holds each record's time? It "
                                                                            + "is indexed as @timestamp.",
                List.copyOf(labels.keySet()), null);
        if (chosen.isPresent()) {
            final String field = labels.get(chosen.get());
            memory.chooseTime(indexName, field);
            return withTimestamp(discovery, field);
        }
        final Map<String, Object> result = new LinkedHashMap<>();
        result.put("status", "needs_guidance");
        result.put("timestamp_candidates", ordered);
        result.put("hint", "The records hold times in " + ordered.size() + " fields (" + String.join(", ", ordered)
                           + ")" + (candidates.contains(proposed)
                ? ""
                : ", and '" + proposed + "' isn't one of them")
                           + ": ask the user which one is each record's time (it becomes @timestamp), in that order, "
                           + "recommending none. Then draft_index_mapping again with discovery.timestamp_field= their "
                           + "choice and discovery.timestamp_chosen_by_user=true.");
        return result;
    }

    // The start of the raw streams, as text; records:2 records (a Records stream) as JSON lines.
    private String discoveryText(final Discovery discovery, final List<Long> streamIds) {
        final StringBuilder read = new StringBuilder();
        for (final long streamId : streamIds.subList(0, Math.min(DISCOVERY_STREAMS, streamIds.size()))) {
            try {
                read.append(stripTrailingNewlines(streamReader.readHead(streamId, 0, DISCOVERY_CHARS).text()))
                        .append('\n');
            } catch (final RuntimeException e) {
                // A stream that can't be read: the others serve.
                LOGGER.debug(() -> LogUtil.message("Stream {} not read: {}", streamId, e.getMessage()));
            }
        }
        final String text = read.toString();
        final String rows = recordsRows(text);
        if (rows == null) {
            return text;
        }
        // records:2 (a Records stream): each data element is a field by its name, as the delimited input reads them
        // (a Records stream profiled as XML offers only 'data@value', and the agent would index name/value lists).
        if (!"delimited".equals(discovery.input())) {
            throw new ToolRefusal("These streams hold records:2 records (a Data Splitter's output, a Records "
                                  + "stream): draft with discovery={'input': 'delimited', 'timestamp_field': <a "
                                  + "data name>}, which indexes each data element as a field by its name, on an "
                                  + "indexing template with an XMLParser.");
        }
        return rows;
    }

    /// Values the raw records write for none (`-`, `N/A`, ...; [Placeholders]), put to the user in one form: each
    /// indexed as missing (left out), null, an empty string, or as written (e.g. W3C logs' `-` for a missing address is
    /// refused by an Elasticsearch ip field). The answers are kept for the session, so the user isn't asked again;
    /// without forms the agent is told to ask. Only JSON and records:2 records are read for them.
    ///
    /// @return The discovery with what the user chose.
    private Discovery discoveryStandIns(final ToolCall call,
                                        final ToolCallContext context,
                                        final String indexName,
                                        final Discovery discovery,
                                        final List<Long> streamIds,
                                        final List<String> warnings) {
        final Map<String, String> remembered = memory.standInsChosen(indexName);
        if (streamIds.isEmpty() || "xml".equals(discovery.input())) {
            return discovery.withStandIns(remembered);
        }
        final Set<String> decided = new HashSet<>(discovery.standIns().keySet());
        decided.addAll(remembered.keySet());
        final List<Placeholders.Found> found = Placeholders.find(jsonValues(discoveryText(discovery, streamIds)),
                decided);
        if (found.isEmpty()) {
            return discovery.withStandIns(remembered);
        }
        final Optional<Map<String, String>> answers = consent.chooseEach(call, context.formTitled("Stand-in values"),
                ToolName.DRAFT_INDEX_MAPPING.id(),
                PlaceholderChoices.JSON_INTRO,
                PlaceholderChoices.questions(found, List.copyOf(PlaceholderChoices.JSON_OPTIONS.keySet())));
        if (answers.isEmpty()) {
            found.forEach(each -> warnings.add("placeholder " + PlaceholderChoices.question(each) + " looks like a "
                                               + "stand-in for none: ask the user whether to index it as missing, "
                                               + "null, an empty string or as written, and draft again with "
                                               + "discovery.stand_ins={'" + each.value() + "': one of "
                                               + Discovery.STAND_IN_TREATMENTS + "}"));
            return discovery.withStandIns(remembered);
        }
        final Map<String, String> chosen = new LinkedHashMap<>();
        PlaceholderChoices.byValue(found, answers.get())
                .forEach((value, label) -> chosen.put(value, PlaceholderChoices.JSON_OPTIONS.get(label)));
        memory.chooseStandIns(indexName, chosen);
        final Map<String, String> all = new LinkedHashMap<>(remembered);
        all.putAll(chosen);
        return discovery.withStandIns(all);
    }

    // Each field's string values in JSON records (one a line, or an array), nested objects as dotted names.
    static Map<String, List<String>> jsonValues(final String text) {
        final List<Object> records = new ArrayList<>();
        final String stripped = text.strip();
        try {
            if (stripped.startsWith("[")) {
                if (ToolJson.loads(stripped) instanceof final List<?> items) {
                    records.addAll(items);
                }
            } else {
                for (final String line : stripped.split("\n")) {
                    if (line.strip().startsWith("{")) {
                        records.add(ToolJson.loads(line.strip()));
                    }
                }
            }
        } catch (final RuntimeException e) {
            // A line cut off at the end of what was read: the records before it serve.
            LOGGER.debug(() -> LogUtil.message("Raw records not all read as JSON: {}", e.getMessage()));
        }
        final Map<String, List<String>> values = new LinkedHashMap<>();
        for (final Object record : records) {
            SampleProfiler.flatten(record).forEach((field, value) -> {
                if (value instanceof final String string) {
                    values.computeIfAbsent(field, key -> new ArrayList<>()).add(string);
                }
            });
        }
        return values;
    }

    /// records:2 records as JSON lines, one object of data name to value per record.
    ///
    /// @param text Streams' text.
    /// @return The rows, or null for any other text.
    static String recordsRows(final String text) {
        if (!text.substring(0, Math.min(2000, text.length())).contains(RECORDS)) {
            return null;
        }
        final List<String> rows = new ArrayList<>();
        for (final String chunk : XML_START.split(text)) {
            if (chunk.isBlank()) {
                continue;
            }
            XmlTrees.tryParse(chunk.strip()).ifPresent(root -> {
                for (final Element record : XmlTrees.descendantsAndSelf(root)) {
                    if (!XmlTrees.is(record, RECORDS, "record")) {
                        continue;
                    }
                    final Map<String, Object> row = new LinkedHashMap<>();
                    for (final Element data : XmlTrees.descendantsAndSelf(record)) {
                        if (XmlTrees.is(data, RECORDS, "data")
                            && NullSafe.isNonEmptyString(data.getAttribute("name"))) {
                            row.put(data.getAttribute("name"), data.hasAttribute("value")
                                    ? data.getAttribute("value")
                                    : null);
                        }
                    }
                    if (!row.isEmpty()) {
                        rows.add(ToolJson.dumps(row));
                    }
                }
            });
        }
        return rows.isEmpty()
                ? null
                : String.join("\n", rows) + "\n";
    }

    // Nothing is read: Elasticsearch maps the source's fields as documents arrive. The fields Stroom needs are the
    // only explicit ones.
    private Map<String, Object> draftDiscovery(final String backend,
                                               final String indexName,
                                               final Discovery discovery,
                                               final List<String> warnings) {
        if (!FieldPlan.ELASTICSEARCH.equals(backend)) {
            throw new ToolRefusal("A discovery index is Elasticsearch: its fields are mapped dynamically as documents "
                                  + "arrive");
        }
        final FieldPlan plan = FieldPlan.forDiscovery(indexName, discovery);
        final String xslt;
        try {
            xslt = plan.xslt();
        } catch (final IllegalArgumentException e) {
            throw new ToolRefusal(e.getMessage());
        }
        final Map<String, Object> result = new LinkedHashMap<>();
        result.put("plan", plan.toJson());
        result.put("xslt", xslt);
        result.put("rendered", plan.elasticTemplate(indexName, plans.ecs()));
        if (!warnings.isEmpty()) {
            result.put("warnings", warnings);
        }
        result.put("hint", "Save the XSLT with save_xslt index_plan=plan and no code, create_indexing_pipeline from "
                           + "the discovery template, step_sample on the raw streams (the documents show the source's "
                           + "fields), then propose_index_template with the plan and the user's example template for "
                           + "its settings.");
        return result;
    }

    // --------------------------------------------------------------------------------
    // Amending a plan, and the index it replaces.
    // --------------------------------------------------------------------------------

    // draft_index_mapping changes=: the kept plan with only what changes merged in.
    private Map<String, Object> amend(final ToolCall call,
                                      final ToolCallContext context,
                                      final String indexName,
                                      final List<Long> streamIds) {
        final Object changes;
        changes = ToolArgs.object(call, CHANGES_ARG);
        final String pipelineUuid = stringArg(call, PIPELINE_UUID_ARG);
        final Map<String, FieldPlan> drafted = plans.drafted();
        FieldPlan base = drafted.get(indexName);
        if (base == null && pipelineUuid != null) {
            base = plans.given(null, List.of(), pipelineUuid);
        }
        if (base == null) {
            final List<String> names = new ArrayList<>(new TreeSet<>(drafted.keySet()));
            throw new ToolRefusal("No plan for '" + indexName + "' to amend: none was drafted for it in this session"
                                  + (pipelineUuid != null
                    ? ""
                    : " (give pipeline_uuid= the indexing pipeline whose saved XSLT keeps one)")
                                  + ". Drafted in this session: " + (names.isEmpty()
                    ? "none"
                    : ToolText.list(names)) + ". Else draft it whole.");
        }
        final MappingChanges.Applied applied;
        applied = MappingChanges.applyPlanChanges(base.toJson(), changes);
        FieldPlan plan;
        try {
            plan = FieldPlan.fromJson(applied.merged());
        } catch (final IllegalArgumentException e) {
            throw new ToolRefusal("The amended plan isn't valid: " + e.getMessage());
        }
        final PlanSources.Collapsed anyAction = PlanSources.anyActionData(plan.fields());
        plan = plan.withFields(anyAction.fields());
        final Map<String, Object> example = plan.isElasticsearch()
                ? memory.planExample(indexName)
                : null;
        final List<String> exampleNotes = new ArrayList<>();
        if (example != null) {
            plan = ExamplePlans.pairedWithExample(plan, ExamplePlans.changedNames(changes), example,
                    exampleNotes);
        }
        PlanSources.refuseRecipientsAsActor(plan, NullSafe.map(memory.planPopulation(indexName)).keySet());
        // The streams given, else those the plan was drafted from.
        final List<Long> planStreams = streamIds.isEmpty()
                ? memory.planStreams(indexName)
                : streamIds;
        // A field a change adds from a translation's repeated group is planned as the draft plans one (else a
        // group's field added by changes= stays a flat field beside the group's field of objects).
        final GroupedFields.Grouped grouped = grouped(call, plan, buildOf(context, planStreams), planStreams);
        plan = grouped.plan();
        // An aggregated feed's source type group: checked against its index again, as a change may clash.
        Map<String, Object> feedIndex = Map.of();
        if (feedIndexes != null) {
            final FeedIndexDecisions.ForPlan forFeed = feedIndexes.get().forPlan(call, context,
                    buildOf(context, planStreams), planStreams, plan, ToolName.DRAFT_INDEX_MAPPING.id());
            plan = forFeed.plan();
            feedIndex = forFeed.said();
        }
        // The streams given, else what the plan was last checked against (not read again).
        Map<String, Double> populated = memory.planPopulation(indexName);
        if (!streamIds.isEmpty()) {
            inputs.requireEvents(streamIds);
            populated = IndexingInputs.populationWithDataNames(inputs.summariseEvents(streamIds));
            memory.keepPlanPopulation(indexName, populated);
            memory.keepPlanStreams(indexName, streamIds);
        }
        final FieldPlan amended = plans.withCardinality(plan);
        final PlanSampleValues.Read read = PlanSampleValues.records(streamReader, planStreams);
        final PlanSampleValues.Sampled sampled = PlanSampleValues.of(amended, read);
        final Map<String, Object> result = new LinkedHashMap<>();
        result.put("changed", applied.done());
        result.putAll(plans.reply(amended, populated,
                inputs.translationWrites(streamIds.isEmpty()
                        ? memory.planStreams(indexName)
                        : streamIds)));
        if (example != null) {
            result.put("rendered", exampleRendered(amended, example));
        }
        // The build's latest plan for the index, kept in its record: the saved indexing XSLT is behind it until saved
        // again (otherwise an amended namespace is lost behind the plan kept with the XSLT).
        final String build = pipelineUuid != null
                ? inputs.buildOfPipeline(pipelineUuid).orElseGet(() -> buildOf(context, planStreams))
                : buildOf(context, planStreams);
        plans.keepForBuild(build, amended);
        if (pipelineUuid != null) {
            plans.behind(pipelineUuid).ifPresent(behind -> result.put("indexing_xslt", behind));
        }
        final List<String> amendNotes = new ArrayList<>(anyAction.notes());
        amendNotes.addAll(exampleNotes);
        amendNotes.addAll(grouped.notes());
        amendNotes.addAll(leftOutNotes(amended, read, IndexingHelpers.conventions(knowledge),
                plans.removedSources(build, amended)));
        if (!amendNotes.isEmpty()) {
            result.put("draft_notes", amendNotes);
        }
        if (!feedIndex.isEmpty()) {
            result.put("feed_index", feedIndex);
        }
        sampled.addTo(result);
        return result;
    }

    // The plan's index template as propose_index_template builds it from the example: the example's settings,
    // components and mapping style, and no convention's (ecs@mappings) the example doesn't compose.
    private Map<String, Object> exampleRendered(final FieldPlan plan, final Map<String, Object> composed) {
        final Map<String, Object> full = castMap(plan.elasticTemplate(plan.indexName(), null, false, plans.ecs())
                .get("body"));
        final ExampleTemplates.Built built = ExampleTemplates.fromExample(full, composed, Map.of(), false,
                List.of(), List.of(), IndexingHelpers.ecsBase(composed), plans.ecs());
        final Map<String, Object> rendered = new LinkedHashMap<>();
        rendered.put("name", plan.indexName());
        rendered.put("body", built.body());
        return rendered;
    }

    // The fields a translation's repeated group writes (each recipient one User with its Id and Domain): one field
    // of objects in Elasticsearch, so an item's values stay together; fields of values in Lucene. An aggregated
    // feed's source type group: its own fields, with those of the groups of an index shared at the user's word.
    private GroupedFields.Grouped grouped(final ToolCall call,
                                          final FieldPlan plan,
                                          final String build,
                                          final List<Long> streamIds) {
        return GroupedFields.apply(plan, inputs.translationFields(streamIds, feedIndexes == null
                ? List.of()
                : feedIndexes.get().groupXslts(call, build, streamIds)));
    }

    /// What the index being replaced wrote that the draft doesn't, so the agent needn't compare its draft with the old
    /// XSLT by reading it from a file its client spilled it to, where its model can fall into a loop.
    ///
    /// @param replaces  The old indexing XSLT's uuid, or its pipeline's.
    /// @param plan      The draft.
    /// @param populated How often the sample populates each path.
    /// @return What the old index wrote that the draft doesn't.
    /// @throws ToolRefusal if neither an XSLT nor a pipeline running one can be read.
    Map<String, Object> replaced(final String replaces, final FieldPlan plan, final Map<String, Double> populated) {
        Optional<XsltDoc> doc = documentAccess.read(new DocRef(XsltDoc.TYPE, replaces), XsltDoc.class)
                .filter(xslt -> NullSafe.isNonEmptyString(xslt.getData()));
        if (doc.isEmpty()) {
            // A pipeline's uuid: its indexing XSLT.
            final List<TranslationDoc> entries;
            try {
                entries = pipelineShapes.merged(replaces).translationDocs(replaces).stream()
                        .filter(entry -> XsltDoc.TYPE.equals(entry.doc().getType()))
                        .toList();
            } catch (final RuntimeException e) {
                throw new ToolRefusal("replaces=" + replaces + ": neither an XSLT nor a pipeline Stroom can read ("
                                      + e.getMessage() + ")");
            }
            if (entries.isEmpty()) {
                throw new ToolRefusal("replaces=" + replaces + ": the pipeline runs no XSLT");
            }
            doc = documentAccess.read(entries.getLast().doc(), XsltDoc.class);
        }
        final XsltDoc xslt = doc.orElseThrow(() -> new ToolRefusal("replaces=" + replaces + ": its XSLT can't be "
                                                                   + "read"));
        return IndexingHelpers.replaced(xslt.getName(), xslt.getDescription(), xslt.getData(), plan, populated);
    }

    // --------------------------------------------------------------------------------
    // Helpers.
    // --------------------------------------------------------------------------------

    // The values read of each Events path, from the Events' summary.
    private static Map<String, List<String>> valuesByPath(final Map<String, Object> events) {
        final Map<String, List<String>> out = new HashMap<>();
        if (events.get(StreamSummaries.VALUES_BY_PATH) instanceof final Map<?, ?> byPath) {
            byPath.forEach((path, values) -> out.put(String.valueOf(path), JsonValues.strings(values)));
        }
        return out;
    }

    private static boolean holds(final String path, final Map<String, Double> populated) {
        final Double share = FieldPlans.populationOf(path, populated);
        return share != null && share != 0;
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Map<String, Object>> fieldMap(final Map<String, Object> profile) {
        final Map<String, Map<String, Object>> map = new LinkedHashMap<>();
        if (profile.get("field_map") instanceof final Map<?, ?> fields) {
            fields.forEach((path, spec) -> {
                if (spec instanceof final Map<?, ?> given) {
                    map.put(String.valueOf(path), (Map<String, Object>) given);
                }
            });
        }
        return map;
    }

    private static Discovery withTimestamp(final Discovery discovery, final String field) {
        return new Discovery(discovery.input(), discovery.record(), field, discovery.timestampChosenByUser(),
                discovery.timestampFormat(), discovery.meta(), discovery.drop(), discovery.unpackJson(),
                discovery.ignoreAbove(), discovery.totalFieldsLimit(), discovery.standIns());
    }

    private static String stripTrailingNewlines(final String text) {
        int end = text.length();
        while (end > 0 && text.charAt(end - 1) == '\n') {
            end--;
        }
        return text.substring(0, end);
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> castMap(final Object value) {
        return (Map<String, Object>) value;
    }

    private static ArraySchema objects(final String description) {
        return ArraySchema.builder()
                .description(description)
                .items(ObjectSchema.builder().build())
                .build();
    }

    private String required(final ToolCall call, final String name) {
        final String value = stringArg(call, name);
        if (value == null) {
            throw new ToolRefusal("Give " + name);
        }
        return value;
    }


    // --------------------------------------------------------------------------------


    // What a draft goes by, as the user's choices and the example settle it.
    private final class Draft {

        private String convention;
        private String likeIndex;
        private String exampleTemplate;
        private List<Object> componentTemplates;
        private List<String> withoutComponents;
        private Map<String, Object> chosen;
        private IndexExamples.FromIndex followed;
        private String likeNote;
        private String readDoc;
        // The example's template composed with its components, once read: what the plan's preview follows.
        private Map<String, Object> composedExample;
        // Whether the convention only says which paths to index, an example naming the fields (ExamplePlans).
        private boolean profileOnly;

        private Draft(final ToolCall call) {
            convention = stringArg(call, CONVENTION_ARG);
            likeIndex = stringArg(call, LIKE_INDEX_ARG);
            final String example = rawArg(call, EXAMPLE_TEMPLATE_ARG);
            exampleTemplate = example == null || example.isBlank() ? null : example;
            final Object given = ToolArgs.raw(call, COMPONENT_TEMPLATES_ARG);
            componentTemplates = given instanceof final List<?> list
                    ? new ArrayList<>(list)
                    : given == null
                            ? new ArrayList<>()
                            : new ArrayList<>(List.of(given));
            withoutComponents = ToolArgs.strings(call, WITHOUT_COMPONENTS_ARG);
            chosen = memory.namingChosen();
        }
    }
}
