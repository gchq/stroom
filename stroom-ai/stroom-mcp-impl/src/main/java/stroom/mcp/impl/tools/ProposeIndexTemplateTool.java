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
import stroom.ai.impl.tools.CallProgress;
import stroom.ai.impl.tools.JsonValues;
import stroom.ai.impl.tools.ToolArgs;
import stroom.ai.impl.tools.ToolCall;
import stroom.ai.impl.tools.ToolCallContext;
import stroom.ai.impl.tools.ToolDefinition;
import stroom.ai.impl.tools.ToolName;
import stroom.ai.impl.tools.ToolPermissions;
import stroom.ai.impl.tools.ToolRefusal;
import stroom.ai.impl.tools.ToolResult;
import stroom.ai.impl.tools.ToolSchema.ObjectSchema;
import stroom.ai.impl.tools.ToolText;
import stroom.ai.impl.tools.indexing.EcsSchema;
import stroom.ai.impl.tools.indexing.ExampleTemplates;
import stroom.ai.impl.tools.indexing.FieldPlan;
import stroom.ai.impl.tools.indexing.IndexDestinations;
import stroom.ai.impl.tools.indexing.IndexTemplates;
import stroom.ai.impl.tools.indexing.IndexTemplates.NamedTemplate;
import stroom.ai.impl.tools.indexing.IndexingHelpers;
import stroom.ai.impl.tools.indexing.IndexingHelpers.TemplateTarget;
import stroom.ai.impl.tools.indexing.TemplateCheck;
import stroom.ai.impl.tools.indexing.TemplateMappings;
import stroom.ai.impl.tools.sample.ToolJson;
import stroom.ai.impl.tools.streams.StreamSummaries;
import stroom.ai.impl.workspace.ToolTimeoutException;
import stroom.ai.shared.AiToolCategory;
import stroom.docref.DocRef;
import stroom.pipeline.shared.PipelineDoc;
import stroom.security.shared.AppPermission;
import stroom.security.shared.DocumentPermission;
import stroom.util.shared.NullSafe;

import jakarta.inject.Inject;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/// `propose_index_template` - builds the final Elasticsearch index template for an indexing pipeline's destination
/// index, from the user's example index template (pasted, or kept in the build when the plan was drafted or when it
/// was given here before) and its component templates, checks it against the documents the pipeline writes, and has
/// the user agree it. The agreed template is kept with the pipeline; the user's cluster admin commits it: nothing is
/// written to Elasticsearch. A template already agreed for the index answers whether the user has an example.
class ProposeIndexTemplateTool extends AbstractBuiltInTool {

    static final String PIPELINE_UUID_ARG = "pipeline_uuid";
    static final String PLAN_ARG = "plan";
    static final String EVENTS_STREAM_IDS_ARG = "events_stream_ids";
    static final String EXAMPLE_TEMPLATE_ARG = "example_template";
    static final String COMPONENT_TEMPLATES_ARG = "component_templates";
    static final String WITHOUT_COMPONENTS_ARG = "without_components";
    static final String INCLUDE_COMPONENTS_ARG = "include_components";
    static final String TEMPLATE_NAME_ARG = "template_name";
    static final String PRIORITY_ARG = "priority";
    static final String WITHOUT_EXAMPLE_ARG = "without_example";
    static final String REVIEWED_ARG = "reviewed";
    /// The pipeline's argument, as both template tools describe it.
    static final String PIPELINE_UUID_DESCRIPTION = "The candidate Elasticsearch indexing pipeline.";
    /// The reviewed argument, as both template tools describe it.
    static final String REVIEWED_DESCRIPTION = "Only without forms: the review_id of the needs_review reply, once "
                                               + "the user has been shown its template (dev_tools) in the chat. Not "
                                               + "true: a template that changes gets a new id, to show again. Where "
                                               + "forms can be shown, the template is shown right above its form in "
                                               + "the same call.";
    /// The without_components argument, as both template tools describe it.
    static final String WITHOUT_COMPONENTS_DESCRIPTION = "Only when the user can't give some of the example's "
                                                         + "component templates: their names. The template is then "
                                                         + "built without their fields, which it may repeat or "
                                                         + "contradict.";

    /// The result's key for an index name that already holds documents on the cluster.
    static final String EXISTING_INDEX = "existing_index";
    /// The result's key for the other pipelines writing to the index whose plans the template merges.
    static final String MERGED_PLANS = "merged_plans";

    /// The question put to the user when no example was given.
    static final String EXAMPLE_QUESTION = "Do you have an example index template for this index?";
    /// The answer that builds the template from the field plan alone.
    static final String NO_EXAMPLE = "No example: build it from the field plan";
    /// The answer that has the user paste their example in the chat.
    static final String PASTE = "I'll paste one in the chat";

    // The records stepped for the documents the template is checked against.
    private static final int RECORDS = 50;

    private final IndexPlans plans;
    private final IndexExamples examples;
    private final IndexingInputs inputs;
    private final BuildIndexes buildIndexes;
    private final TemplatePipelines pipelines;
    private final TemplateReviews reviews;
    private final ExistingIndexes existingIndexes;
    private final ProductionIndexes productionIndexes;
    private final FeedingPlanMerges planMerges;
    // Asks the user whether they have an example; none in tests that make the tool themselves.
    private Consent consent;

    @Inject
    ProposeIndexTemplateTool(final IndexPlans plans,
                             final IndexExamples examples,
                             final IndexingInputs inputs,
                             final BuildIndexes buildIndexes,
                             final TemplatePipelines pipelines,
                             final TemplateReviews reviews,
                             final ExistingIndexes existingIndexes,
                             final ProductionIndexes productionIndexes,
                             final FeedingPlanMerges planMerges) {
        super(ToolName.PROPOSE_INDEX_TEMPLATE);
        this.plans = plans;
        this.examples = examples;
        this.inputs = inputs;
        this.buildIndexes = buildIndexes;
        this.pipelines = pipelines;
        this.reviews = reviews;
        this.existingIndexes = existingIndexes;
        this.productionIndexes = productionIndexes;
        this.planMerges = planMerges;
    }

    /// @param consent Asks the user, in a form, whether they have an example index template (set by injection;
    ///                none in tests that make the tool themselves).
    @Inject
    void setConsent(final Consent consent) {
        this.consent = consent;
    }

    @Override
    public AiToolCategory category() {
        return AiToolCategory.INDEXING;
    }

    @Override
    public boolean isReadOnly() {
        // The agreed template is kept in the pipeline's description.
        return false;
    }

    @Override
    public boolean confirmsItself() {
        // The user reviews the template in the chat and confirms it in a form before it is kept.
        return true;
    }

    @Override
    public boolean usesRunSlot() {
        // It steps up to 50 records of the pipeline.
        return true;
    }

    @Override
    public ToolPermissions permissions() {
        return permissionsOf();
    }

    /// @return What both template tools need: Stepping, View on the pipeline (and what it uses), Edit to keep the
    /// agreed template with it.
    static ToolPermissions permissionsOf() {
        return ToolPermissions.builder()
                .requires(AppPermission.STEPPING_PERMISSION)
                .checksDocuments(DocumentPermission.VIEW, DocumentPermission.EDIT)
                .note("The pipeline is stepped as the user, and the agreed template is kept in its description "
                      + "(the build's own pipeline only). Nothing is written to Elasticsearch: the user's cluster "
                      + "admin commits the template.")
                .build();
    }

    @Override
    public ToolDefinition definition() {
        return ToolDefinition.builder(toolName())
                .description(BuildPlan.onboardingLabel(ToolName.PROPOSE_INDEX_TEMPLATE.id())
                             + "Build the final Elasticsearch index template (not a Stroom pipeline template) for the "
                             + "indexing pipeline's destination index, for the cluster admin to apply: from the "
                             + "user's example index template or mapping and any component templates it is composed "
                             + "of, following their conventions: their settings and composed_of, the new index's own "
                             + "pattern, fields they map left as they map them, new fields mapped in their style for "
                             + "the type (keyword ignore_above, text sub-fields, date formats), and names unlike "
                             + "theirs reported to rename in the field plan. Without an example, the user is asked "
                             + "in a form whether they have one (to paste in the chat) or none (built from the field "
                             + "plan alone; without_example where no form can be shown). Checked against the "
                             + "documents the pipeline writes; when it fits, its request for the cluster admin is "
                             + "shown right above a form in the same call where the user approves it, saying whether "
                             + "it is committed yet, or says what to change (or corrects it: check_index_template), "
                             + "and the agreed template is kept with the pipeline. Once it is on the cluster, "
                             + "create_processor_filter starts indexing. existing_index in "
                             + "the reply: the index name already holds documents on the cluster; tell the user, "
                             + "so it is dropped or renamed before indexing.")
                .parameters(ObjectSchema.builder()
                        .addStringProperty(PIPELINE_UUID_ARG, PIPELINE_UUID_DESCRIPTION)
                        .addProperty(PLAN_ARG, ObjectSchema.builder()
                                .description("The field plan from draft_index_mapping (backend elasticsearch). "
                                             + "Omitted: the one kept with the pipeline's indexing XSLT (what it "
                                             + "writes), else the one drafted in this session.")
                                .build())
                        .addProperty(EVENTS_STREAM_IDS_ARG, streamIdsSchema("Events streams to check the template "
                                                                              + "against (required)."))
                        .addStringProperty(EXAMPLE_TEMPLATE_ARG, "The user's example: the Elasticsearch index "
                                                                 + "template a sibling source's index uses (GET "
                                                                 + "_index_template/<name>, or a Dev Tools request), "
                                                                 + "or an existing index's mapping (GET "
                                                                 + "<index>/_mapping). Ask the user for it: the final "
                                                                 + "template follows it. Kept in the build once "
                                                                 + "given: leave it out after.")
                        .addProperty(COMPONENT_TEMPLATES_ARG, stringArraySchema("Only if the example lists any in "
                                                                                + "composed_of: those component "
                                                                                + "templates, as the user gave them "
                                                                                + "(GET _component_template/<name>, "
                                                                                + "or PUT _component_template/<name> "
                                                                                + "{...}). Kept for the session once "
                                                                                + "given: leave out those given "
                                                                                + "before, never send them again."))
                        .addProperty(WITHOUT_COMPONENTS_ARG, stringArraySchema(WITHOUT_COMPONENTS_DESCRIPTION))
                        .addProperty(INCLUDE_COMPONENTS_ARG, stringArraySchema("Component templates the user wants "
                                                                               + "the new template to compose besides "
                                                                               + "the example's (or without one), by "
                                                                               + "name: referenced whatever they map, "
                                                                               + "their fields left to them. Give "
                                                                               + "their content in "
                                                                               + "component_templates too (but "
                                                                               + "ecs@mappings, known here)."))
                        .addStringProperty(TEMPLATE_NAME_ARG, "Template name; defaults to the index name.")
                        .addIntegerProperty(PRIORITY_ARG, "Only when the user asks for one. None by default: with an "
                                                          + "example, the example's; without one, none "
                                                          + "(Elasticsearch's 0).")
                        .addBooleanProperty(WITHOUT_EXAMPLE_ARG, "Only when the user has said they have no example: "
                                                                 + "the template is built from the field plan alone, "
                                                                 + "and they confirm it as shown.")
                        .addStringProperty(REVIEWED_ARG, REVIEWED_DESCRIPTION)
                        .required(PIPELINE_UUID_ARG)
                        .build())
                .build();
    }

    @Override
    public ToolResult execute(final ToolCall call, final ToolCallContext context) {
        try {
            final Map<String, Object> result = propose(call, context);
            return UserActionEntries.withActions(JsonResults.of(result), result);
        } catch (final ToolRefusal e) {
            return JsonResults.refused(e);
        } catch (final ToolTimeoutException e) {
            return JsonResults.refused(PipelineStepping.CANCELLED);
        } catch (final RuntimeException e) {
            return JsonResults.refused(StreamSummaries.reason(e));
        }
    }

    private Map<String, Object> propose(final ToolCall call, final ToolCallContext context) {
        final String pipelineUuid = required(call, PIPELINE_UUID_ARG);
        final List<Long> streamIds = StartOnboardingTool.streamIds(call, EVENTS_STREAM_IDS_ARG);
        if (streamIds.isEmpty()) {
            throw new ToolRefusal("Give events_stream_ids: the Events streams to check the template against");
        }
        final Long priority = priority(call);
        final boolean withoutExample = ToolArgs.flag(call, WITHOUT_EXAMPLE_ARG);
        final String templateName = stringArg(call, TEMPLATE_NAME_ARG);
        final List<String> without = ToolArgs.strings(call, WITHOUT_COMPONENTS_ARG);
        final List<String> nominated = ToolArgs.strings(call, INCLUDE_COMPONENTS_ARG);
        final Object reviewed = argsMap(call).get(REVIEWED_ARG);
        final CallProgress progress = CallProgress.of(context);

        // The template is built from the build's latest plan: an indexing XSLT saved from an earlier one writes other
        // fields, so it is saved again first.
        final Optional<String> behind = plans.behind(pipelineUuid);
        if (behind.isPresent()) {
            throw new ToolRefusal("Nothing proposed: " + behind.get() + "; then propose_index_template again.");
        }
        FieldPlan plan = plans.given(IndexingArgs.plan(call, PLAN_ARG), List.of(), pipelineUuid);
        if (plan == null) {
            throw new ToolRefusal("Give plan= the field plan: the pipeline's indexing XSLT keeps none, and "
                                  + "draft_index_mapping drafted none (or several) in this session");
        }
        if (!FieldPlan.ELASTICSEARCH.equals(plan.backend())) {
            throw new ToolRefusal("Index templates are for Elasticsearch; Lucene fields are set with create_index_doc "
                                  + "(plan=...)");
        }
        plan = plans.withConvention(plan, pipelineUuid);
        final Map<String, Object> destination = pipelines.destination(pipelineUuid);
        final String index = String.valueOf(destination.get("index name"));
        buildIndexes.requireSameIndex(pipelineUuid, index);
        // An index fed by several pipelines: one template for every one's fields (a type conflict is refused).
        final FeedingPlanMerges.Merged merged = planMerges.forIndex(pipelineUuid, plan, index);
        plan = merged.plan();
        // An index name already holding documents on the cluster, said now so the user can choose another before
        // anything is indexed (the first processing run stops until it is dropped or renamed). A production index is
        // said to be one, never to be dropped (told the cluster admin drops it, a user may delete the production index
        // a build's copy of its pipeline wrote to).
        final Optional<String> production = productionIndexes.productionWarning(pipelineUuid, destination);
        final Optional<String> existing = production.isPresent()
                ? production
                : ExistingIndexes.warning(existingIndexes.check(destination), destination);
        final EcsSchema ecs = plans.ecs();
        final String given = rawArg(call, EXAMPLE_TEMPLATE_ARG);
        final boolean givenTemplate = !withoutExample && !NullSafe.isBlankString(given)
                                      && IndexExamples.isTemplate(given);
        if (givenTemplate) {
            // Kept in a doc named for the build's feed, as draft_index_mapping keeps one: with no feed yet, refused
            // first.
            examples.requireFeedOf(pipelineUuid);
        }
        // A template agreed from the plan alone is built again from the current plan: the same one stays agreed, and
        // one the plan changed is put to the user again.
        TemplateReviews.Agreed rebuilding = null;
        if (!givenTemplate && !withoutExample && NullSafe.isBlankString(given)
                   && examples.keptExample(pipelineUuid, List.of(index, NullSafe.string(plan.indexName()))).isEmpty()) {
            // A template agreed for this index answers whether the user has an example: they aren't asked again.
            final Optional<TemplateReviews.Agreed> agreed = reviews.agreedFor(pipelineUuid, destination);
            if (agreed.isPresent() && agreed.get().fromPlan()) {
                rebuilding = agreed.get();
            } else if (agreed.isPresent()) {
                return alreadyAgreed(agreed.get(), index, destination, existing, streamIds,
                        context.links().documentTarget(new DocRef(PipelineDoc.TYPE, pipelineUuid)),
                        IndexTemplateAgreements.fieldDrift(plan, agreed.get().body(),
                                agreed.get().componentRequests(), ecs));
            } else {
                // The user would be asked for an example to paste, which is kept in a doc named for the build's feed:
                // with no feed yet, refused first, before any form.
                examples.requireFeedOf(pipelineUuid);
            }
        }
        final TemplateTarget target = IndexingHelpers.templateTarget(index);
        final String name = NullSafe.nonBlankStringElse(templateName, rebuilding != null
                ? rebuilding.name()
                : target.name());
        final FieldPlan forIndex = plan.withIndexName(target.indexName());
        Map<String, Object> body = body(forIndex.elasticTemplate(name, priority != null || rebuilding == null
                ? priority
                : agreedPriority(rebuilding), true, ecs));
        List<String> notes = new ArrayList<>();
        Map<String, Map<String, Object>> components = new LinkedHashMap<>();
        final TemplatePipelines.ComponentChoices choices = pipelines.componentChoices(context, pipelineUuid,
                nominated);
        final List<String> include = choices.include();
        final List<String> exclude = choices.exclude();

        String example = NullSafe.isBlankString(given)
                ? null
                : given;
        final Object givenComponents = ToolArgs.raw(call, COMPONENT_TEMPLATES_ARG);
        Object componentTemplates = givenComponents;
        String keptNote = null;
        IndexExamples.Kept keptExample = null;
        if (!withoutExample && !givenTemplate) {
            final Optional<IndexExamples.Kept> kept = examples.keptExample(pipelineUuid,
                    List.of(index, NullSafe.string(plan.indexName())));
            if (kept.isPresent()) {
                keptExample = kept.get();
                keptNote = "the example index template " + kept.get().how() + ", kept in the build"
                           + (kept.get().how().endsWith(IndexExamples.FIELDS_ONLY)
                        ? ": its settings, component templates, keyword sub-fields and ignore_above aren't readable "
                          + "through Stroom, so Elasticsearch's defaults; the user may paste its index template for "
                          + "them"
                        : "")
                           + (example != null
                        ? "; what was given as example_template is not an index template"
                        : "");
                example = kept.get().example();
                // Those given now as well (after the kept ones, so a name given again is the new one's).
                final List<Object> both = new ArrayList<>(kept.get().components());
                if (givenComponents != null) {
                    both.add(givenComponents);
                }
                componentTemplates = both;
            }
        }
        if (example != null) {
            final NamedTemplate parsed = parse(example);
            final Map<String, Object> exampleBody = parsed.body();
            final List<String> composition = ExampleTemplates.composition(
                    JsonValues.strings(exampleBody.get("composed_of")), include, exclude);
            final IndexExamples.Filled filled = components(componentTemplates, composition, example, pipelineUuid,
                    index, without);
            components = filled.components();
            // Kept in the build before anything is asked or checked, so a later call that leaves it out still follows
            // it.
            final Optional<String> keptIn = keep(pipelineUuid, index, example, keptExample, givenTemplate,
                    givenComponents, components, composition);
            final Map<String, Object> wanted = IndexingHelpers.componentsWanted(Map.of("composed_of", composition),
                    components, without);
            if (wanted != null) {
                return wanted;
            }
            final List<String> named = new ArrayList<>(components.keySet());
            named.addAll(JsonValues.strings(exampleBody.get("composed_of")));
            TemplateReviews.refuseTheirName(name, templateName, parsed.name(), named);
            // Every planned field: the example says what it is composed of, and so which fields are left to that.
            final Map<String, Object> full = body(forIndex.elasticTemplate(name, priority, false, ecs));
            final ExampleTemplates.Built built = ExampleTemplates.fromExample(full, exampleBody, components,
                    plan.discovery() != null, include, exclude, IndexingHelpers.ecsBase(exampleBody), ecs);
            body = built.body();
            notes = new ArrayList<>(choices.notes());
            notes.addAll(built.notes());
            if (keptNote != null) {
                notes.addFirst(keptNote);
            }
            if (keptIn.isPresent()) {
                notes.add("the example is kept in " + keptIn.get() + ": later calls follow it even when it isn't "
                          + "given again");
            }
            filled.note().ifPresent(notes::add);
        }
        final String link = context.links().documentTarget(new DocRef(PipelineDoc.TYPE, pipelineUuid));
        // A template shown for review with no example was built from the plan (one to paste builds none), so the call
        // after the review isn't asked again whether the user has one.
        final boolean reviewedFromPlan = example == null && reviewed != null;
        final Optional<String> exampleAnswer = example == null && !withoutExample && !reviewedFromPlan
                                             && rebuilding == null
                ? askForExample(call, context)
                : Optional.empty();
        // The user has none (said in the form): built from the plan, and they confirm it as shown.
        final boolean fromPlan = withoutExample || reviewedFromPlan || rebuilding != null
                                 || exampleAnswer.filter(NO_EXAMPLE::equals).isPresent();
        if (example == null && !fromPlan) {
            // No template to commit yet: one handed out now would be applied to the cluster without the user's
            // conventions, and without being agreed here, so indexing would still be refused.
            final Map<String, Object> result = new LinkedHashMap<>();
            result.put("agreed", false);
            result.put("needs", EXAMPLE_TEMPLATE_ARG);
            result.put("index", index);
            result.put("cluster", destination.get("cluster"));
            existing.ifPresent(warning -> result.put(EXISTING_INDEX, warning));
            result.put("pipeline_link", link);
            final String sibling = "a sibling " + (plan.discovery() != null
                    ? "discovery index"
                    : "source's index");
            if (exampleAnswer.isPresent()) {
                // The user chose to paste it: the paste stays in the chat, which a form can't carry.
                result.put("hint", "The user will paste their example in the chat: the index template (or an index's "
                                   + "mapping) " + sibling + " uses, with any component templates it composes. Tell "
                                   + "them to, end your turn, and once they have, call again with example_template= "
                                   + "it, exactly as they pasted it.");
            } else {
                result.put("hint", "No example was given, so no template is built: call again with example_template= "
                                   + "the index template (or an index's mapping) " + sibling + " uses, exactly as the "
                                   + "user pasted it, and its component templates. If it is not in this conversation, "
                                   + "ask the user to paste it and end your turn. Only if they say they have none: "
                                   + "without_example=true, and they confirm the template built from the plan.");
            }
            return result;
        }
        List<String> planNotes = new ArrayList<>();
        if (example == null && (!include.isEmpty() || !exclude.isEmpty())) {
            final IndexExamples.Filled filled = components(componentTemplates, include, null, pipelineUuid, index,
                    without);
            components = filled.components();
            final Map<String, Object> wanted = IndexingHelpers.componentsWanted(Map.of("composed_of", include),
                    components, without);
            if (wanted != null) {
                return wanted;
            }
            final ExampleTemplates.Built built = ExampleTemplates.withComponents(body, components, include, exclude,
                    ecs);
            body = built.body();
            planNotes = new ArrayList<>(choices.notes());
            planNotes.addAll(built.notes());
            filled.note().ifPresent(planNotes::add);
        }
        if (rebuilding != null && plan.discovery() == null && sameAsAgreed(rebuilding, name, body, components)) {
            return alreadyAgreed(rebuilding, index, destination, existing, streamIds, link,
                    IndexTemplateAgreements.FieldDrift.NONE);
        }
        inputs.requireInput(pipelineUuid, streamIds, plan);
        progress.say("Stepping up to " + RECORDS + " records of the indexing pipeline for the documents it writes");
        final TemplatePipelines.Documents documents = pipelines.documents(context, pipelineUuid, streamIds, RECORDS,
                ToolName.PROPOSE_INDEX_TEMPLATE.id());
        String timeNote = null;
        if (plan.discovery() != null && example == null) {
            // A discovery index is a data stream when the source's time field gives every record its time.
            final ExampleTemplates.DataStream stream = ExampleTemplates.discoveryDataStream(body, documents.docs(),
                    plan.discovery().timestampField());
            body = stream.body();
            timeNote = stream.note();
            if (rebuilding != null && sameAsAgreed(rebuilding, name, body, components)) {
                return alreadyAgreed(rebuilding, index, destination, existing, streamIds, link,
                        IndexTemplateAgreements.FieldDrift.NONE);
            }
        }
        final Map<String, Object> composed = TemplateMappings.compose(body, components).body();
        // An index name with variables: the template is checked to cover each index the plan says it writes to.
        final Map<String, Object> check = TemplateCheck.compare(composed, documents.docs(), index,
                IndexDestinations.of(index, plan.indexVariables()), ecs);
        if (example == null) {
            notes = new ArrayList<>();
            notes.add("built from the field plan alone: the user has no example index template");
            if (rebuilding != null) {
                notes.add(rebuilt(rebuilding, plan, ecs));
            }
            if (timeNote != null) {
                notes.add(timeNote);
            }
            notes.addAll(planNotes);
        }
        final String devTools = IndexTemplates.devTools(name, body);
        final Map<String, Object> result = new LinkedHashMap<>();
        result.put("template_name", name);
        result.put("index", index);
        if (!merged.mergedFrom().isEmpty()) {
            result.put(MERGED_PLANS, "the template holds the fields of every pipeline writing to the index: its "
                                     + "plan merged with the plans of " + ToolText.list(merged.mergedFrom()));
        }
        result.put("cluster", destination.get("cluster"));
        existing.ifPresent(warning -> result.put(EXISTING_INDEX, warning));
        result.put("template", body);
        result.put("dev_tools", devTools);
        result.put("self_check", check);
        result.put(example != null
                ? "from_example"
                : "notes", notes);
        if (timeNote != null) {
            result.put("data_stream", timeNote);
        }
        result.put("pipeline_link", link);
        stoppedEarly(context, documents, result);
        if (!Boolean.TRUE.equals(check.get("compatible"))) {
            result.put("hint", "It does not fit the documents the pipeline writes (self_check): show the user and ask "
                               + "whether to change the indexing XSLT or the template. Not yet shown for "
                               + "confirmation.");
            return result;
        }
        final TemplateReviews.Agreement gate = reviews.agree(call, context, ToolName.PROPOSE_INDEX_TEMPLATE.id(),
                pipelineUuid, destination, name,
                body, components, TemplateReviews.notesOf(result), reviewed, example == null);
        if (gate.round().isPresent()) {
            return TemplateReviews.asking(gate.round().get(), result);
        }
        result.put("agreed", true);
        return reviews.afterAgreement(call, context, ToolName.PROPOSE_INDEX_TEMPLATE.id(), result, pipelineUuid, name,
                destination, streamIds, gate.answered());
    }

    // Keeps the example given in this call, or the kept one with component templates given now, in the build.
    private Optional<String> keep(final String pipelineUuid,
                                  final String index,
                                  final String example,
                                  final IndexExamples.Kept keptExample,
                                  final boolean givenTemplate,
                                  final Object givenComponents,
                                  final Map<String, Map<String, Object>> components,
                                  final List<String> composition) {
        if (!givenTemplate && (keptExample == null || givenComponents == null)) {
            return Optional.empty();
        }
        final Map<String, Map<String, Object>> composed = new LinkedHashMap<>();
        components.forEach((componentName, componentBody) -> {
            if (composition.contains(componentName)) {
                composed.put(componentName, componentBody);
            }
        });
        final String how = givenTemplate
                ? IndexExamples.PASTED
                : keptExample.how();
        return examples.keepExampleOf(pipelineUuid, index, example, IndexExamples.asRequests(composed), how);
    }

    // A template already agreed for the index, and no example given or kept: not asked for one again. The agent is
    // pointed at check_index_template, which checks the agreed template against what the pipeline writes now (and,
    // where the indexing XSLT changed, has the user confirm it again), as the review and agreement go. Where the
    // current field plan has fields it doesn't map, or it maps fields the plan no longer has, it is to be built
    // again instead: checked against what the pipeline writes, the old template would still pass under dynamic
    // mapping.
    private static Map<String, Object> alreadyAgreed(final TemplateReviews.Agreed agreed,
                                                     final String index,
                                                     final Map<String, Object> destination,
                                                     final Optional<String> existing,
                                                     final List<Long> streamIds,
                                                     final String link,
                                                     final IndexTemplateAgreements.FieldDrift drift) {
        final Map<String, Object> result = new LinkedHashMap<>();
        result.put("status", "already_agreed");
        result.put("template_name", agreed.name());
        result.put("index", index);
        result.put("cluster", destination.get("cluster"));
        existing.ifPresent(warning -> result.put(EXISTING_INDEX, warning));
        if (agreed.agreedAt() != null) {
            result.put("agreed_at", agreed.agreedAt());
        }
        result.put("review_id", agreed.reviewId());
        result.put("pipeline_link", link);
        if (!drift.isEmpty()) {
            result.put("hint", "Index template '" + agreed.name() + "' is agreed for this index, but the field plan "
                               + "changed since: " + drift.describe() + ". Build it again from the current plan: "
                               + ToolName.PROPOSE_INDEX_TEMPLATE.id() + " with without_example=true, or "
                               + "example_template= the user's example if it came from one; the user agrees the new "
                               + "one.");
            return result;
        }
        final String check = ToolName.CHECK_INDEX_TEMPLATE.id() + " with reviewed='" + agreed.reviewId()
                             + "' and events_stream_ids=" + streamIds;
        result.put("hint", "Index template '" + agreed.name() + "' is already agreed for this index and kept with "
                           + "the pipeline, so no example is needed and none is asked for. "
                           + (agreed.xsltChanged()
                ? "The indexing XSLT changed since it was agreed: " + check + ", which checks it against the "
                  + "documents the pipeline now writes, so the user confirms it again."
                : "To check it against what the pipeline writes (or once the user says it is committed): " + check
                  + ".")
                           + " Build a new one only if the user asks: " + ToolName.PROPOSE_INDEX_TEMPLATE.id()
                           + " with example_template= their "
                           + "example, or without_example=true if they have none.");
        return result;
    }

    // Whether the template built again from the plan is the one agreed: the same name, body and component templates.
    private static boolean sameAsAgreed(final TemplateReviews.Agreed agreed,
                                        final String name,
                                        final Map<String, Object> body,
                                        final Map<String, Map<String, Object>> components) {
        return agreed.name().equals(name)
               && ToolJson.dumpsSortedKeys(agreed.body()).equals(ToolJson.dumpsSortedKeys(body))
               && agreed.components().stream().sorted().toList()
                       .equals(components.keySet().stream().sorted().toList());
    }

    // The priority the agreed template was given (none given now keeps it), or null for none.
    private static Long agreedPriority(final TemplateReviews.Agreed agreed) {
        return agreed.body().get("priority") instanceof final Number number
                ? number.longValue()
                : null;
    }

    // The note on a template agreed from the plan and built again because the plan changed: what changed.
    private static String rebuilt(final TemplateReviews.Agreed agreed, final FieldPlan plan, final EcsSchema ecs) {
        final IndexTemplateAgreements.FieldDrift drift = IndexTemplateAgreements.fieldDrift(plan, agreed.body(),
                agreed.componentRequests(), ecs);
        return drift.isEmpty()
                ? "built again from the current plan: it differs from index template '" + agreed.name()
                  + "' as agreed"
                : "built again: the field plan changed since index template '" + agreed.name() + "' was agreed ("
                  + drift.describe() + ")";
    }

    // Whether the user has an example, asked in a form (otherwise the agent asks in prose "until the user says they
    // have none", and its turn ends on the question). Empty where no form can be shown, or this one couldn't be: the
    // agent then asks in the chat, as before.
    private Optional<String> askForExample(final ToolCall call, final ToolCallContext context) {
        if (consent == null || consent.takesChatAnswer(context, ToolName.PROPOSE_INDEX_TEMPLATE.id(),
                EXAMPLE_QUESTION)) {
            return Optional.empty();
        }
        final Optional<String> chosen = consent.choose(call, context.formTitled("Index template"),
                ToolName.PROPOSE_INDEX_TEMPLATE.id(),
                EXAMPLE_QUESTION,
                List.of(NO_EXAMPLE, PASTE), null);
        if (chosen.isEmpty()) {
            consent.askInChat(context, ToolName.PROPOSE_INDEX_TEMPLATE.id(), EXAMPLE_QUESTION);
        }
        return chosen;
    }

    // The component templates given or remembered, with any still missing filled in from those kept in the build (with
    // the index's example, or with the agreed template): the user is never asked again for those they gave.
    private IndexExamples.Filled components(final Object given,
                                            final List<String> names,
                                            final String example,
                                            final String pipelineUuid,
                                            final String index,
                                            final List<String> without) {
        final Map<String, Map<String, Object>> found;
        try {
            found = examples.givenComponents(given, names, example);
        } catch (final IllegalArgumentException e) {
            throw new ToolRefusal(e.getMessage());
        }
        final List<String> missing = names.stream()
                .filter(name -> !found.containsKey(name) && !without.contains(name))
                .toList();
        if (missing.isEmpty()) {
            return new IndexExamples.Filled(found, List.of());
        }
        return examples.withKeptComponents(found, missing, pipelineUuid, List.of(index),
                reviews.agreedComponents(pipelineUuid));
    }

    /// Says when the session's time limit cut the stepping short.
    ///
    /// @param context   The call's context.
    /// @param documents The documents stepped.
    /// @param result    The tool's result.
    static void stoppedEarly(final ToolCallContext context,
                             final TemplatePipelines.Documents documents,
                             final Map<String, Object> result) {
        if (documents.stopped()) {
            result.put("stopped_early", true);
            result.put("stepped", PipelineStepping.outOfTime(context, "stepping after " + documents.records()
                                                                      + " records") + " The check is of the "
                                  + "documents those records gave only. " + PipelineStepping.STARTS_AGAIN);
        }
    }

    /// @param text An index template, as given.
    /// @return It, read.
    /// @throws ToolRefusal if it can't be read, saying why.
    static NamedTemplate parse(final String text) {
        try {
            return IndexTemplates.parseTemplate(text);
        } catch (final IllegalArgumentException e) {
            throw new ToolRefusal(e.getMessage());
        }
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> body(final Map<String, Object> template) {
        return (Map<String, Object>) template.get("body");
    }

    private Long priority(final ToolCall call) {
        final String given = stringArg(call, PRIORITY_ARG);
        if (given == null) {
            return null;
        }
        final Integer priority = intArg(call, PRIORITY_ARG);
        if (priority == null || priority < 0) {
            throw new ToolRefusal("priority must be a whole number of at least 0, not '" + given + "'");
        }
        return priority.longValue();
    }

    private String required(final ToolCall call, final String name) {
        final String value = stringArg(call, name);
        if (value == null) {
            throw new ToolRefusal("Give " + name);
        }
        return value;
    }
}
