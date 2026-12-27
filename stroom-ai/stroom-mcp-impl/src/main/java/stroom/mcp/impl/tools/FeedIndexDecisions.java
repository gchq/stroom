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

import stroom.ai.impl.ElicitationSchema;
import stroom.ai.impl.tools.JsonValues;
import stroom.ai.impl.tools.ToolArgs;
import stroom.ai.impl.tools.ToolCall;
import stroom.ai.impl.tools.ToolCallContext;
import stroom.ai.impl.tools.ToolRefusal;
import stroom.ai.impl.tools.documents.DocumentAccess;
import stroom.ai.impl.tools.documents.KeptMapping;
import stroom.ai.impl.tools.indexing.FeedIndexes;
import stroom.ai.impl.tools.indexing.FeedIndexes.Clash;
import stroom.ai.impl.tools.indexing.FieldPlan;
import stroom.ai.impl.tools.indexing.IndexConsistency;
import stroom.ai.impl.tools.indexing.PlannedField;
import stroom.ai.impl.tools.sample.SourceTypeRegistry;
import stroom.ai.impl.tools.sample.SurveyDoc;
import stroom.ai.impl.tools.streams.StreamReader;
import stroom.docref.DocRef;
import stroom.feed.shared.FeedDoc;
import stroom.index.shared.LuceneIndexDoc;
import stroom.pipeline.shared.PipelineDoc;
import stroom.pipeline.shared.XsltDoc;
import stroom.pipeline.shared.data.PipelinePropertyValue;
import stroom.search.elastic.shared.ElasticIndexDoc;
import stroom.util.logging.LambdaLogger;
import stroom.util.logging.LambdaLoggerFactory;
import stroom.util.logging.LogUtil;
import stroom.util.shared.NullSafe;

import jakarta.inject.Inject;
import jakarta.inject.Provider;

import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.regex.Pattern;

/// An aggregated feed's indexes across its scoped builds ([FeedIndexes]): the indexing backend and field naming the
/// feed's builds share, made once with the user and kept in the registry's machine block; an index of its own for each
/// source type group by default, even where its Events go into the same feed as other groups' (its indexing pipeline's
/// processor filter selects only the Events its group's pipeline wrote); an index shared with other groups only where
/// the user asks ([#SHARE_INDEX_WITH_ARG]), its fields then the union of theirs; a plan checked for clashes with the
/// fields its index has already before a build adds its own; and those fields recorded when the build is promoted.
/// Nothing here applies to a build with no source type registry.
class FeedIndexDecisions {

    private static final LambdaLogger LOGGER = LambdaLoggerFactory.getLogger(FeedIndexDecisions.class);

    /// The build record's indexing choice holding each plan's group, output feed and whether it is shared, by index
    /// name.
    static final String INDEX_GROUPS = "index_groups";
    /// The argument that says the user asked for the group's Events in another group's index.
    static final String SHARE_INDEX_WITH_ARG = "share_index_with";
    /// The argument that says the user asked to change a shared decision.
    static final String CHANGE_SHARED_ARG = "change_shared";
    /// The build record's indexing choice holding the user's answer to each index clash, by index name, then by
    /// field name: the clash as it was ([#clashKey]) and the answer, applied again while the clash stays the same.
    static final String CLASH_ANSWERS = "index_clash_answers";
    private static final String CHOICE = "choice";
    // The key of the question that covers the clashes not asked one by one: no field's name is blank.
    private static final String OTHER_CLASHES = "";
    /// The share a path a source type group writes is planned with, when no Event of the sample has it.
    static final double WRITTEN_SHARE = 0.001;
    private static final String BACKEND = "backend";
    private static final String INDEX = "index";
    private static final String GROUP = "group";
    private static final String OUTPUT_FEED = "output_feed";
    private static final String SHARED = "shared";
    private static final Pattern NOT_A_NAME = Pattern.compile("[^a-z0-9]+");

    private final SourceTypeGroups groups;
    private final SourceTypeRegistries registries;
    private final StreamReader streamReader;
    private final BuildRecords records;
    private final WriteGuard guard;
    private final DocumentAccess documentAccess;
    private final Consent consent;
    private final Provider<BuildPlan> buildPlan;
    // Finds the pipelines writing to an index; none in tests that make this themselves.
    private Provider<IndexSurveys> indexSurveys;

    @Inject
    FeedIndexDecisions(final SourceTypeGroups groups,
                       final SourceTypeRegistries registries,
                       final StreamReader streamReader,
                       final BuildRecords records,
                       final WriteGuard guard,
                       final DocumentAccess documentAccess,
                       final Consent consent,
                       final Provider<BuildPlan> buildPlan) {
        this.groups = groups;
        this.registries = registries;
        this.streamReader = streamReader;
        this.records = records;
        this.guard = guard;
        this.documentAccess = documentAccess;
        this.consent = consent;
        this.buildPlan = buildPlan;
    }

    /// Where the pipelines writing to an index are found (set by injection; none in tests that make this themselves).
    ///
    /// @param indexSurveys Finds them.
    @Inject
    void setIndexSurveys(final Provider<IndexSurveys> indexSurveys) {
        this.indexSurveys = indexSurveys;
    }

    /// @param context A call's context.
    /// @return The session's build, or null.
    String currentBuild(final ToolCallContext context) {
        return buildPlan.get().currentBuild(context).orElse(null);
    }

    /// @param call      The call: its [#SHARE_INDEX_WITH_ARG], if any.
    /// @param build     The build the Events are from, or null.
    /// @param streamIds Events streams of one of its aggregated feed's source type groups.
    /// @return The Events paths the groups whose Events the plan's index holds write, as their mappings say (kept
    /// with each group's XSLT): the group's own, and the groups of an index shared at the user's word; none for a
    /// build of no aggregated feed.
    List<String> writtenByGroups(final ToolCall call, final String build, final List<Long> streamIds) {
        final List<String> descriptions = new ArrayList<>();
        groupXslts(call, build, streamIds).forEach(uuid -> documentAccess.read(new DocRef(XsltDoc.TYPE, uuid),
                        XsltDoc.class)
                .map(XsltDoc::getDescription)
                .ifPresent(descriptions::add));
        final Set<String> paths = new LinkedHashSet<>();
        IndexingInputs.mappingFields(descriptions).forEach(leaf -> {
            final String path = leaf.entry().path();
            if (!NullSafe.isBlankString(path)) {
                paths.add(path);
            }
        });
        return List.copyOf(paths);
    }

    /// The XSLTs of the source type groups whose Events the plan's index holds: the Events' group's own (each group
    /// has an index of its own), and, where the user asked to share another group's index, that index's groups, its
    /// plan then the union of their fields. Found through the registry's rows (each translated row's `group` and
    /// `group_xslt`).
    ///
    /// @param call      The call: its [#SHARE_INDEX_WITH_ARG], if any.
    /// @param build     The build the Events are from, or null.
    /// @param streamIds Events streams of one of its aggregated feed's source type groups.
    /// @return The groups' XSLTs' UUIDs, each once, in the registry's order; none for a build of no aggregated feed.
    List<String> groupXslts(final ToolCall call, final String build, final List<Long> streamIds) {
        final Optional<SourceTypeGroups.Registry> found = registry(build);
        if (found.isEmpty() || NullSafe.isEmptyCollection(streamIds)
            || outputFeedIn(build, found.get(), streamIds.getFirst()) == null) {
            return List.of();
        }
        final Map<String, Object> state = found.get().found().state();
        final String group = groupOf(build, found.get(), streamIds.getFirst());
        if (group == null) {
            return List.of();
        }
        final Set<String> groupsIn = new LinkedHashSet<>(List.of(group.toLowerCase(Locale.ROOT)));
        sharedIndex(call, found.get(), group, false).ifPresent(entry -> FeedIndexes.groupsOf(entry)
                .forEach(each -> groupsIn.add(each.toLowerCase(Locale.ROOT))));
        final Set<String> out = new LinkedHashSet<>();
        for (final Map<String, Object> row : JsonValues.maps(state.get("rows"))) {
            final String uuid = JsonValues.text(JsonValues.mapOrEmpty(row.get("group_xslt")).get("uuid"));
            if (SourceTypeRegistry.TRANSLATED.equals(row.get("status")) && !uuid.isBlank()
                && groupsIn.contains(JsonValues.text(row.get(GROUP)).toLowerCase(Locale.ROOT))) {
                out.add(uuid);
            }
        }
        return List.copyOf(out);
    }

    // --------------------------------------------------------------------------------
    // The feed's shared backend and naming.
    // --------------------------------------------------------------------------------

    /// @param build A build, or null.
    /// @return The shared indexing decisions of the aggregated feed the build works on (`backend`, `naming`,
    /// `decided`, and `feed`), as its registry keeps them; empty for a build of no aggregated feed, or before the
    /// first scoped build made them.
    Optional<Map<String, Object>> sharedIndexing(final String build) {
        return registry(build).flatMap(registry -> {
            final Map<String, Object> indexing = FeedIndexes.indexing(registry.found().state());
            if (indexing.get(BACKEND) == null) {
                return Optional.empty();
            }
            final Map<String, Object> out = new LinkedHashMap<>(indexing);
            out.put("feed", registry.feed());
            return Optional.of(out);
        });
    }

    /// Records a choice the user made in a form as the feed's shared decision, in the build's registry, where the
    /// build works on an aggregated feed whose registry it holds.
    ///
    /// @param context The call's context.
    /// @param build   The build, or null.
    /// @param backend The backend chosen, or null.
    /// @param naming  How fields are named, or null.
    void settle(final ToolCallContext context,
                final String build,
                final String backend,
                final Map<String, Object> naming) {
        registry(build).filter(registry -> !registry.found().promoted()).ifPresent(registry -> {
            final Map<String, Object> state = JsonValues.deepCopy(registry.found().state());
            FeedIndexes.settleIndexing(state, backend, naming, decided(build));
            write(context, build, registry, state);
        });
    }

    /// Refuses a backend the feed's shared decision doesn't have, unless the user asked to change it: then they
    /// confirm it in a form, and it is recorded in its place.
    ///
    /// @param call    The call.
    /// @param context Its context.
    /// @param build   The build, or null.
    /// @param backend The backend given.
    /// @param tool    The tool asking.
    /// @return True when the backend was changed at the user's word.
    /// @throws ToolRefusal for another backend the user hasn't asked for.
    boolean checkBackend(final ToolCall call,
                         final ToolCallContext context,
                         final String build,
                         final String backend,
                         final String tool) {
        final Optional<Map<String, Object>> shared = sharedIndexing(build);
        if (backend == null || shared.isEmpty() || backend.equals(shared.get().get(BACKEND))) {
            return false;
        }
        final String feed = JsonValues.text(shared.get().get("feed"));
        if (!changeAsked(call)) {
            throw new ToolRefusal("Feed '" + feed + "' indexes into " + shared.get().get(BACKEND) + ": a decision "
                                  + "its scoped builds share, made with the user by an earlier build and kept in "
                                  + kept(feed) + ". Use " + shared.get().get(BACKEND) + ". Only if the user asks to "
                                  + "change it, call again with " + CHANGE_SHARED_ARG + "=true: they confirm it in "
                                  + "a form, and every later build of the feed follows the new choice.");
        }
        final Map<String, Object> details = new LinkedHashMap<>();
        details.put("now", String.valueOf(shared.get().get(BACKEND)));
        details.put("kept in", kept(feed));
        details.put("applies to", "every later build of the feed; indexes already made keep their backend");
        consent.require(call, context.formTitled("Index backend"), Consent.Request.confirmation(tool,
                "Change feed '" + feed + "' to index into "
                                                                          + backend, details));
        settle(context, build, backend, null);
        return true;
    }

    // --------------------------------------------------------------------------------
    // A plan for an output feed's index.
    // --------------------------------------------------------------------------------

    /// A drafted or amended plan as its group's index has it. Each source type group has an index of its own: a
    /// name another group's index has is refused, unless the user asked to share it ([#SHARE_INDEX_WITH_ARG]); the
    /// group's index once recorded keeps its name (refused otherwise unless the user asked for a new one); its fields
    /// are those recorded with the plan's (the union of the groups' where it is shared), and each field of this
    /// build's the index has otherwise is put to the user in one form (another type: a field of another name, or a
    /// new version of the index; another meaning: one field read from both, or a field of another name).
    ///
    /// @param call      The call.
    /// @param context   Its context.
    /// @param build     The build the Events are from, or null.
    /// @param streamIds The Events streams the plan is for.
    /// @param plan      The plan.
    /// @param tool      The tool asking.
    /// @return The plan as the index has it, and what was done, said; the plan as given for a build of no
    /// aggregated feed.
    /// @throws ToolRefusal for an index name another group's index has (unless shared at the user's word), or not
    ///                     the group's own unless the user asked for a new one.
    ForPlan forPlan(final ToolCall call,
                    final ToolCallContext context,
                    final String build,
                    final List<Long> streamIds,
                    final FieldPlan plan,
                    final String tool) {
        return forPlan(call, context, build, streamIds, plan, tool, false);
    }

    /// As [#forPlan(ToolCall, ToolCallContext, String, List, FieldPlan, String)], a drafted plan offered the names
    /// the other groups' indexes give its Events paths.
    ///
    /// @param call      The call.
    /// @param context   Its context.
    /// @param build     The build the Events are from, or null.
    /// @param streamIds The Events streams the plan is for.
    /// @param plan      The plan.
    /// @param tool      The tool asking.
    /// @param drafted   True where the plan is drafted (a field takes the name another group's index gives its
    ///                  Events path, [IndexConsistency]); false where it is amended, the names given kept.
    /// @return The plan as the index has it, and what was done, said.
    ForPlan forPlan(final ToolCall call,
                    final ToolCallContext context,
                    final String build,
                    final List<Long> streamIds,
                    final FieldPlan plan,
                    final String tool,
                    final boolean drafted) {
        if (plan.discovery() != null || NullSafe.isEmptyCollection(streamIds)) {
            return new ForPlan(plan, Map.of());
        }
        final Optional<SourceTypeGroups.Registry> found = registry(build);
        final String outputFeed = found.map(registry -> outputFeedIn(build, registry, streamIds.getFirst()))
                .orElse(null);
        final String group = outputFeed == null
                ? null
                : groupOf(build, found.get(), streamIds.getFirst());
        if (group == null) {
            return new ForPlan(plan, Map.of());
        }
        final Map<String, Object> state = found.get().found().state();
        final String feed = found.get().feed();
        final Optional<Map<String, Object>> shared = sharedIndex(call, found.get(), group, true);
        final Map<String, Object> own = FeedIndexes.indexOfGroup(state, group);
        final Map<String, Object> entry = shared.orElse(own);
        refuseOtherGroupsIndex(build, state, group, plan.indexName(), entry, feed);
        final Map<String, Object> said = new LinkedHashMap<>();
        said.put(OUTPUT_FEED, outputFeed);
        said.put(GROUP, group);
        final Set<String> groupsIn = new LinkedHashSet<>(FeedIndexes.groupsOf(entry));
        if (groupsIn.stream().noneMatch(group::equalsIgnoreCase)) {
            groupsIn.add(group);
        }
        said.put("groups", List.copyOf(groupsIn));
        if (shared.isPresent()) {
            said.put("shared_with", FeedIndexes.groupsOf(shared.get()).stream()
                    .filter(each -> !each.equalsIgnoreCase(group))
                    .toList());
            if (!own.isEmpty() && !FeedIndexes.sameIndex(plan, own)) {
                said.put("moves_from", JsonValues.text(own.get(INDEX)));
            }
        }
        FieldPlan out = plan;
        final Map<String, Object> remembered = JsonValues.mapOrEmpty(indexGroups(build).get(plan.indexName()));
        final boolean versionChosen = group.equalsIgnoreCase(JsonValues.text(remembered.get(GROUP)));
        if (!entry.isEmpty() && !FeedIndexes.sameIndex(plan, entry) && versionChosen) {
            // A new version the user chose earlier in the build (for a clash): the index's fields, nothing asked.
            said.put("new_version_of", JsonValues.text(entry.get(INDEX)));
        } else if (!entry.isEmpty() && !FeedIndexes.sameIndex(plan, entry)) {
            final String index = JsonValues.text(entry.get(INDEX));
            if (!changeAsked(call)) {
                throw new ToolRefusal((shared.isPresent()
                        ? "Shared at the user's word (" + SHARE_INDEX_WITH_ARG + "), the index is '" + index + "'"
                        : "Group '" + group + "' has index '" + index + "'") + " (kept in " + kept(feed) + "): "
                                      + "draft with index_name='" + index + "'. A new index version only where "
                                      + "the user chooses one for a clash (this tool asks them), or asks for one: "
                                      + "then call again with " + CHANGE_SHARED_ARG + "=true and they confirm it.");
            }
            final Map<String, Object> details = new LinkedHashMap<>();
            details.put("now", index);
            details.put("kept in", kept(feed));
            details.put("history", "documents already in " + index + " stay there: forward only");
            consent.require(call, context.formTitled("New index"), Consent.Request.confirmation(tool,
                    "Index group '" + group
                                                                              + "' into a new index '"
                                                                              + plan.indexName() + "'", details));
            said.put("new_version_of", index);
        }
        // The other groups' indexes: one name and type across the feed's groups is worth a look (as notes, never
        // refusals).
        final IndexConsistency.Compared across = IndexConsistency.compare(out, state, group, drafted);
        out = across.plan();
        if (!across.notes().isEmpty()) {
            said.put("across_groups", across.notes());
        }
        out = FeedIndexes.withInherited(out, entry);
        if (!entry.isEmpty()) {
            final List<String> inherited = out.fields().stream()
                    .map(PlannedField::name)
                    .filter(name -> plan.fields().stream().noneMatch(field -> field.name().equals(name)))
                    .toList();
            said.put("inherited_fields", inherited);
        }
        final List<String> constantChanges = FeedIndexes.constantChanges(out, entry);
        if (!constantChanges.isEmpty()) {
            said.put("constant_changes", constantChanges);
        }
        final List<Clash> clashes = FeedIndexes.clashes(out, entry);
        if (!clashes.isEmpty()) {
            out = resolve(call, context, build, out, entry, clashes, suffixOf(group), tool, said);
        }
        said.putIfAbsent(INDEX, out.indexName());
        rememberIndexGroup(build, out.indexName(), group, outputFeed, shared.isPresent());
        said.put("kept", "The feed's shared indexing decisions and each group's index are kept in " + kept(feed)
                         + (shared.isPresent()
                ? ": the user chose to share this index, so its fields are the union of its groups'"
                : ": each source type group has an index of its own, its indexing pipeline's processor filter "
                  + "selecting only the Events its group's pipeline wrote (create_processor_filter "
                  + "source_pipeline_uuid=)") + "; promotion adds this build's new fields to it (forward only: "
                         + "documents indexed before don't get them).");
        return new ForPlan(out, said);
    }

    // The clashes put to the user in one form, each answer applied; without a form, said for the agent to ask. More
    // than a form can hold: the first asked one by one, and one more question for the others, all the same way (as
    // PlaceholderChoices asks stand-ins). A clash the user answered earlier in the build, and that is still the same
    // clash, takes that answer again without asking, said as kept; each answer given in the form is kept for that.
    private FieldPlan resolve(final ToolCall call,
                              final ToolCallContext context,
                              final String build,
                              final FieldPlan plan,
                              final Map<String, Object> entry,
                              final List<Clash> clashes,
                              final String suffix,
                              final String tool,
                              final Map<String, Object> said) {
        final Map<String, Object> answered = clashAnswers(build, JsonValues.text(entry.get(INDEX)));
        final Map<Clash, String> keptChoices = new LinkedHashMap<>();
        final List<Clash> toAsk = new ArrayList<>();
        for (final Clash clash : clashes) {
            final String earlier = earlierChoice(answered, clash);
            if (earlier != null) {
                keptChoices.put(clash, earlier);
            } else {
                toAsk.add(clash);
            }
        }
        if (!keptChoices.isEmpty()) {
            said.put("clashes_kept", keptChoices.entrySet().stream()
                    .map(kept -> kept.getKey().ours().name() + ": " + label(kept.getKey(), kept.getValue(), suffix)
                                 + " (the user's answer earlier in this build, the clash unchanged)")
                    .toList());
        }
        if (toAsk.isEmpty()) {
            return applied(plan, entry, keptChoices, suffix, said);
        }
        final int oneByOne = toAsk.size() <= ElicitationSchema.MAX_FIELDS
                ? toAsk.size()
                : ElicitationSchema.MAX_FIELDS - 1;
        final List<Clash> others = toAsk.subList(oneByOne, toAsk.size());
        final Map<String, Consent.Question> questions = new LinkedHashMap<>();
        toAsk.subList(0, oneByOne).forEach(clash -> questions.put(clash.ours().name(),
                new Consent.Question(clash.question(), List.copyOf(clash.options(suffix).keySet()),
                        clash.detail())));
        if (!others.isEmpty()) {
            questions.put(OTHER_CLASHES, new Consent.Question(othersQuestion(others),
                    List.copyOf(othersOptions(others).keySet())));
        }
        final List<String> lines = toAsk.stream().map(Clash::said).toList();
        final String clashing = "Fields of this build clash with index " + JsonValues.text(entry.get(INDEX))
                                + ", which holds the Events of group(s) " + String.join(", ",
                FeedIndexes.groupsOf(entry)) + ".";
        // The clashes listed before the form, its message short (one short form text everywhere, its detail always
        // shown first; over /mcp the mark kept in the session).
        final String intro = ShownAgain.message(call, context, consent, clashing + "\n\n- " + String.join("\n- ",
                lines), "a short form asks the user how to settle each field clash with the index.",
                clashesShortIntro(JsonValues.text(entry.get(INDEX)), toAsk.size()));
        if (lines.size() > Consent.LINES_SHOWN) {
            said.put("index_clashes", lines);
        }
        final Optional<Map<String, String>> answers = consent.chooseEach(call, context.formTitled("Index clashes"),
                tool, intro, questions);
        if (answers.isEmpty()) {
            said.put("index_clashes", lines);
            said.put("clash_hint", consent.whyInChat(context, tool, intro) + ". Ask the user about each of "
                                   + "index_clashes (shown in the chat): for another type, a field of another name or "
                                   + "a new version of the index; for another meaning, one field read from both or a "
                                   + "field of another name; for a constant's new value, a new version of the index "
                                   + "or the index's value kept. Apply them with changes= (a field renamed: remove it "
                                   + "and add it under the new name; one field read from both: the field with both "
                                   + "sources, a | b; the index's value kept: the field with that value). A new "
                                   + "version: draft again with index_name='"
                                   + FeedIndexes.nextVersion(JsonValues.text(entry.get(INDEX))) + "' and "
                                   + CHANGE_SHARED_ARG + "=true (they confirm it in a form). Promotion is held until "
                                   + "none is left.");
            return keptChoices.isEmpty()
                    ? plan
                    : applied(plan, entry, keptChoices, suffix, new LinkedHashMap<>());
        }
        final Map<Clash, String> choices = new LinkedHashMap<>();
        for (final Clash clash : clashes) {
            if (keptChoices.containsKey(clash)) {
                choices.put(clash, keptChoices.get(clash));
                continue;
            }
            final boolean asked = !others.contains(clash);
            final String label = answers.get().get(asked
                    ? clash.ours().name()
                    : OTHER_CLASHES);
            final String choice = asked
                    ? clash.options(suffix).get(label)
                    : otherChoice(othersOptions(others).get(label), clash);
            if (choice != null) {
                choices.put(clash, choice);
            }
        }
        rememberClashAnswers(build, JsonValues.text(entry.get(INDEX)), answered, choices);
        return applied(plan, entry, choices, suffix, said);
    }

    // The plan with each clash's answer applied, said as resolved: once a new version is chosen, the index is fresh,
    // so the clashes after it are in the new version.
    private static FieldPlan applied(final FieldPlan plan,
                                     final Map<String, Object> entry,
                                     final Map<Clash, String> choices,
                                     final String suffix,
                                     final Map<String, Object> said) {
        FieldPlan out = plan;
        final List<String> resolved = new ArrayList<>();
        for (final Map.Entry<Clash, String> each : choices.entrySet()) {
            final Clash clash = each.getKey();
            final String choice = each.getValue();
            if (!out.indexName().equals(plan.indexName()) && !FeedIndexes.SAME_MEANING.equals(choice)) {
                // A new version already chosen: the index is fresh, so nothing else in it clashes.
                resolved.add(clash.ours().name() + ": in the new version " + out.indexName());
                continue;
            }
            out = FeedIndexes.resolved(out, entry, clash, choice, suffix);
            resolved.add(clash.ours().name() + ": " + label(clash, choice, suffix));
        }
        said.put("clashes_resolved", resolved);
        if (!out.indexName().equals(plan.indexName())) {
            said.put("new_version_of", plan.indexName());
            said.put(INDEX, out.indexName());
            said.put("new_version_hint", "The user chose a new index version, " + out.indexName() + ", with the "
                                         + "index's fields: make it (create_index_doc, and a new version of the "
                                         + "indexing pipeline: copy_pipeline) and index from now on. Documents "
                                         + "already in " + plan.indexName() + " stay there: forward only.");
        }
        return out;
    }

    // An answer as the user is offered it: its label in the clash's own question, else the answer itself (one of
    // the others' answered together).
    private static String label(final Clash clash, final String choice, final String suffix) {
        return clash.options(suffix).entrySet().stream()
                .filter(option -> option.getValue().equals(choice))
                .map(Map.Entry::getKey)
                .findFirst()
                .orElse(choice);
    }

    // The answers the user gave in this build to the clashes of an index's fields, by field name; empty for none.
    private Map<String, Object> clashAnswers(final String build, final String index) {
        if (NullSafe.isBlankString(build)) {
            return Map.of();
        }
        try {
            return JsonValues.mapOrEmpty(JsonValues.mapOrEmpty(records.indexingChoices(build).get(CLASH_ANSWERS))
                    .get(index));
        } catch (final RuntimeException e) {
            LOGGER.debug(() -> LogUtil.message("No clash answers read for build {}: {}", build, e.getMessage()));
            return Map.of();
        }
    }

    // The user's earlier answer to a clash, where the clash is the same as when they answered it; null otherwise.
    private static String earlierChoice(final Map<String, Object> answered, final Clash clash) {
        final Map<String, Object> earlier = JsonValues.mapOrEmpty(answered.get(clash.ours().name()));
        if (earlier.isEmpty()) {
            return null;
        }
        final Map<String, Object> asItWas = new LinkedHashMap<>(earlier);
        final String choice = JsonValues.text(asItWas.remove(CHOICE));
        return clashKey(clash).equals(asItWas) && clash.choices().contains(choice)
                ? choice
                : null;
    }

    // Keeps the answers given, beside those kept already for the index's other fields.
    private void rememberClashAnswers(final String build,
                                      final String index,
                                      final Map<String, Object> answered,
                                      final Map<Clash, String> choices) {
        if (NullSafe.isBlankString(build) || choices.isEmpty()) {
            return;
        }
        final Map<String, Object> forIndex = new LinkedHashMap<>(answered);
        choices.forEach((clash, choice) -> {
            final Map<String, Object> kept = new LinkedHashMap<>(clashKey(clash));
            kept.put(CHOICE, choice);
            forIndex.put(clash.ours().name(), kept);
        });
        try {
            final Map<String, Object> all = new LinkedHashMap<>(JsonValues.mapOrEmpty(
                    records.indexingChoices(build).get(CLASH_ANSWERS)));
            all.put(index, forIndex);
            records.rememberIndexingChoice(build, CLASH_ANSWERS, all);
        } catch (final RuntimeException e) {
            LOGGER.debug(() -> LogUtil.message("Clash answers not kept for build {}: {}", build, e.getMessage()));
        }
    }

    /// What makes a clash the same clash again: its kind, the index and its backend, and each side's field as it
    /// is planned (type, the path it reads, its description and a constant's value). A field's name is the key it
    /// is kept under. Any of these changed, and the clash is asked about again.
    ///
    /// @param clash A clash.
    /// @return The clash, as kept with its answer.
    static Map<String, Object> clashKey(final Clash clash) {
        final Map<String, Object> out = new LinkedHashMap<>();
        out.put("kind", clash.kind());
        out.put(INDEX, NullSafe.string(clash.where().index()));
        out.put(BACKEND, NullSafe.string(clash.where().backend()));
        out.put("ours", side(clash.ours()));
        out.put("theirs", side(clash.theirs()));
        return out;
    }

    private static Map<String, Object> side(final PlannedField field) {
        final Map<String, Object> out = new LinkedHashMap<>();
        out.put("type", NullSafe.string(field.type()));
        out.put("source", NullSafe.string(field.source()));
        out.put("description", NullSafe.string(field.description()));
        out.put("constant", NullSafe.string(field.constant()));
        return out;
    }

    // The question that covers the clashes not asked about one by one.
    /// @param index   The index the fields clash with.
    /// @param clashes How many clash.
    /// @return The clashes form's short message, the clashes listed in the chat before it.
    static String clashesShortIntro(final String index, final int clashes) {
        return clashes + " field(s) of this build clash with index " + index + " (listed above). Choose for each.";
    }

    private static String othersQuestion(final List<Clash> others) {
        return "The other " + others.size() + " clashes (" + String.join(", ", others.stream()
                .limit(3)
                .map(clash -> clash.ours().name())
                .toList()) + (others.size() > 3
                ? ", ..."
                : "") + "), all the same way";
    }

    // The answers to the others' question, by label: each a way of answering every one of them.
    private static Map<String, String> othersOptions(final List<Clash> others) {
        final Map<String, String> out = new LinkedHashMap<>();
        out.put("Rename: each of this build's fields gets a name of its own", FeedIndexes.RENAME);
        if (others.stream().anyMatch(clash -> FeedIndexes.MEANING_CLASH.equals(clash.kind()))) {
            out.put("Same meaning where only the meaning differs; rename the others", FeedIndexes.SAME_MEANING);
        }
        if (others.stream().anyMatch(clash -> !FeedIndexes.MEANING_CLASH.equals(clash.kind()))) {
            out.put("New index version, from now on", FeedIndexes.NEW_VERSION);
        }
        return out;
    }

    // An others' answer for one clash: what it takes of it (a choice it doesn't take is a rename, or for a
    // constant's new value, which can't be renamed away, the index's value kept).
    private static String otherChoice(final String answer, final Clash clash) {
        if (answer == null) {
            return null;
        }
        if (clash.choices().contains(answer)) {
            return answer;
        }
        return FeedIndexes.VALUE_CLASH.equals(clash.kind())
                ? FeedIndexes.KEEP_VALUE
                : FeedIndexes.RENAME;
    }

    /// Refuses a second index doc for an index of the feed's an earlier build made: promotion adds a later build's
    /// fields to it. The refusal names the steps in their order: the indexing pipeline writing to it copied as its new
    /// version first, then the plan saved into the copy's XSLT (told "save_xslt ... copy_pipeline", an agent saves the
    /// plan under the new version's name first, and copy_pipeline then refuses the name).
    ///
    /// @param build The build.
    /// @param index The index's name (a Lucene Index doc's, or an Elasticsearch index's).
    /// @throws ToolRefusal for an index recorded with its document beside the feed.
    void refuseIndexMade(final String build, final String index) {
        groupIndexing(build, index).ifPresent(made -> {
            throw new ToolRefusal("Index '" + index + "' is the index of group(s) " + String.join(", ",
                    made.groups()) + ", made by an earlier build (" + made.indexDoc().getType() + " '"
                                  + made.indexDoc().getName() + "', kept in " + kept(made.feed()) + "): don't make "
                                  + "another. Promotion adds this build's new fields to it. Its indexing pipeline "
                                  + "changes by a new version: first " + made.copyCall(build) + ", then save_xslt "
                                  + "uuid=<the copy's XSLT, from copied_documents> index_plan=<the plan> (a plan "
                                  + "already saved under the copy's XSLT name is taken as the copy's XSLT).");
        });
    }

    /// The index of a source type group of the build's aggregated feed that an earlier build made (its document
    /// outside any build), named by a build's plan: a build joining the group indexes into it through a new version of
    /// the indexing pipeline writing to it.
    ///
    /// @param build The build.
    /// @param index The index's name (a Lucene Index doc's, or an Elasticsearch index's).
    /// @return The index, its groups and the indexing pipeline writing to it (the newest version outside any build,
    /// or null where none is found); empty for any other index.
    Optional<GroupIndexing> groupIndexing(final String build, final String index) {
        if (NullSafe.isBlankString(index)) {
            return Optional.empty();
        }
        return registry(build).flatMap(registry -> {
            final Map<String, Object> entry = FeedIndexes.indexNamed(registry.found().state(), index);
            final Map<String, Object> doc = JsonValues.mapOrEmpty(entry.get("index_doc"));
            if (doc.isEmpty()) {
                return Optional.empty();
            }
            final DocRef indexDoc = new DocRef(JsonValues.text(doc.get("type")), JsonValues.text(doc.get("uuid")),
                    JsonValues.text(doc.get("name")));
            if (guard.buildOf(indexDoc).isPresent()) {
                return Optional.empty();
            }
            return Optional.of(new GroupIndexing(index, FeedIndexes.groupsOf(entry), indexDoc,
                    writingPipeline(indexDoc, index, registry.feed()), registry.feed()));
        });
    }

    // The newest version, outside any build, of the pipelines writing to an index; null where none is found.
    private DocRef writingPipeline(final DocRef indexDoc, final String index, final String feed) {
        if (indexSurveys == null) {
            return null;
        }
        try {
            return indexSurveys.get().feedingPipelines(indexDoc, index).stream()
                    .map(found -> new DocRef(PipelineDoc.TYPE, JsonValues.text(found.get("uuid")),
                            JsonValues.text(found.get("name"))))
                    .filter(pipeline -> guard.buildOf(pipeline).isEmpty())
                    .max((left, right) -> VersionNames.compareVersions(left.getName(), right.getName(),
                            List.of(feed)))
                    .orElse(null);
        } catch (final RuntimeException e) {
            LOGGER.debug(() -> LogUtil.message("No pipeline found writing to {}: {}", index, e.getMessage()));
            return null;
        }
    }

    /// @param build A build, or null.
    /// @return The name suggested for the index of the build's source type group, named like the feed's first index
    /// with the group in it; empty for a build of no aggregated feed, one whose group has an index already, or before
    /// any index of the feed is recorded.
    Optional<String> suggestedIndexName(final String build) {
        return registry(build).flatMap(registry -> {
            final Map<String, Object> state = registry.found().state();
            final Optional<String> group = scopedGroup(build, registry);
            final List<Map<String, Object>> recorded = FeedIndexes.indexes(state);
            if (group.isEmpty() || recorded.isEmpty() || !FeedIndexes.indexOfGroup(state, group.get()).isEmpty()) {
                return Optional.empty();
            }
            final Map<String, Object> first = recorded.getFirst();
            return Optional.of(FeedIndexes.groupIndexName(JsonValues.text(first.get(INDEX)),
                    FeedIndexes.groupsOf(first), group.get()));
        });
    }

    /// The names an aggregated feed's source type group's indexing documents are given: its index doc `<feed> <group>
    /// V1.0`, its indexing pipeline and XSLT `<feed> <group> Indexing V1.0` ([SourceTypeGroups#indexDocName],
    /// [SourceTypeGroups#indexingPipelineName]).
    ///
    /// @param build A build, or null.
    /// @return The names, for a build of an aggregated feed's source type group whose index isn't recorded yet (its
    /// first indexing); empty for any other build, and for a later build of the group, whose indexing pipeline is a
    /// new version of the recorded one (copy_pipeline names it).
    Optional<GroupIndexingNames> groupIndexingNames(final String build) {
        return registry(build).flatMap(registry -> scopedGroup(build, registry)
                .filter(group -> FeedIndexes.indexOfGroup(registry.found().state(), group).isEmpty())
                .map(group -> new GroupIndexingNames(SourceTypeGroups.indexDocName(registry.feed(), group),
                        SourceTypeGroups.indexingPipelineName(registry.feed(), group))));
    }

    // Each source type group has an index of its own: a name another group's index has (recorded, or chosen in this
    // build for another group) is refused, unless the user asked to share it.
    private void refuseOtherGroupsIndex(final String build,
                                        final Map<String, Object> state,
                                        final String group,
                                        final String index,
                                        final Map<String, Object> target,
                                        final String feed) {
        final Map<String, Object> named = FeedIndexes.indexNamed(state, index);
        final List<String> others = new ArrayList<>(FeedIndexes.groupsOf(named));
        final String inBuild = JsonValues.text(JsonValues.mapOrEmpty(indexGroups(build).get(index)).get(GROUP));
        if (!inBuild.isBlank() && others.stream().noneMatch(inBuild::equalsIgnoreCase)) {
            others.add(inBuild);
        }
        if (others.isEmpty() || others.stream().anyMatch(group::equalsIgnoreCase)
            || index.equals(JsonValues.text(target.get(INDEX)))) {
            return;
        }
        throw new ToolRefusal("Index '" + index + "' is the index of group(s) " + String.join(", ", others) + " (kept "
                              + "in " + kept(feed) + "): each source type group has an index of its own, even where "
                              + "its Events go into the same feed (its indexing pipeline's processor filter selects "
                              + "only its group's pipeline's Events). Give group '" + group + "' an index_name of "
                              + "its own, named like the feed's others with the group in it ('"
                              + FeedIndexes.groupIndexName(index, others, group) + "', say). Only if the user asks "
                              + "for one index with " + String.join(", ", others) + ", call again with "
                              + SHARE_INDEX_WITH_ARG + "='" + others.getFirst() + "': its fields are then the union of "
                              + "the groups', checked for clashes.");
    }

    // The index the user asked to share (share_index_with: a group of the feed whose index is recorded, or a
    // recorded index's name); empty when not asked, or when it is the group's own already.
    private Optional<Map<String, Object>> sharedIndex(final ToolCall call,
                                                      final SourceTypeGroups.Registry registry,
                                                      final String group,
                                                      final boolean refuseUnknown) {
        final String named = call == null
                ? null
                : NullSafe.get(ToolArgs.raw(call, SHARE_INDEX_WITH_ARG), Object::toString);
        if (NullSafe.isBlankString(named)) {
            return Optional.empty();
        }
        final Map<String, Object> state = registry.found().state();
        Map<String, Object> entry = FeedIndexes.indexOfGroup(state, named.strip());
        if (entry.isEmpty()) {
            entry = FeedIndexes.indexNamed(state, named.strip());
        }
        if (entry.isEmpty()) {
            if (!refuseUnknown) {
                return Optional.empty();
            }
            final List<String> known = FeedIndexes.indexes(state).stream()
                    .map(each -> JsonValues.text(each.get(INDEX)) + " (group(s) " + String.join(", ",
                            FeedIndexes.groupsOf(each)) + ")")
                    .toList();
            throw new ToolRefusal(SHARE_INDEX_WITH_ARG + "='" + named + "' names no index of feed '" + registry.feed()
                                  + "' recorded in " + kept(registry.feed()) + (known.isEmpty()
                    ? ": it has none yet (a group's index is recorded when its build is promoted)"
                    : ": it has " + String.join("; ", known)) + ". Name a group whose index is recorded, or one of "
                                  + "those indexes; or leave it out: the group gets an index of its own.");
        }
        return FeedIndexes.groupsOf(entry).stream().anyMatch(group::equalsIgnoreCase)
                ? Optional.empty()
                : Optional.of(entry);
    }

    // --------------------------------------------------------------------------------
    // Promotion.
    // --------------------------------------------------------------------------------

    /// What promoting a build changes in its aggregated feed's indexes: each indexing plan the build keeps (with its
    /// indexing XSLT), the group and output feed it is for, and the fields it adds.
    ///
    /// @param build A build.
    /// @param docs  Its documents, as the plan lists them.
    /// @return The changes; none for a build of no aggregated feed, or one whose registry isn't in it.
    /// @throws ToolRefusal while a plan has a field the index has otherwise (promotion is held until the user
    ///                     chooses), names another group's index the user didn't ask to share, or adds fields to a
    ///                     production Lucene index (never changed: a new version of its indexing pipeline writes to
    ///                     a new Index doc instead).
    List<IndexChange> changes(final String build, final List<Map<String, Object>> docs) {
        final Optional<SourceTypeGroups.Registry> found = registry(build).filter(r -> !r.found().promoted());
        if (found.isEmpty()) {
            return List.of();
        }
        final Map<String, Object> state = found.get().found().state();
        final Map<String, Object> recorded = indexGroups(build);
        final String scoped = scopedGroup(build, found.get()).orElse(null);
        final Map<String, IndexChange> byIndex = new LinkedHashMap<>();
        final List<String> held = new ArrayList<>();
        final List<String> notShared = new ArrayList<>();
        final List<String> lacking = new ArrayList<>();
        for (final FieldPlan plan : keptPlans(docs)) {
            final Map<String, Object> remembered = JsonValues.mapOrEmpty(recorded.get(plan.indexName()));
            final String group = NullSafe.nonBlankStringElse(JsonValues.text(remembered.get(GROUP)), scoped);
            if (NullSafe.isBlankString(group)) {
                continue;
            }
            final String outputFeed = NullSafe.nonBlankStringElse(JsonValues.text(remembered.get(OUTPUT_FEED)),
                    FeedIndexes.outputFeedOfGroup(state, group));
            final Map<String, Object> named = FeedIndexes.indexNamed(state, plan.indexName());
            if (!named.isEmpty() && FeedIndexes.groupsOf(named).stream().noneMatch(group::equalsIgnoreCase)
                && !JsonValues.truthy(remembered.get(SHARED))) {
                notShared.add("index " + plan.indexName() + " is the index of group(s) " + String.join(", ",
                        FeedIndexes.groupsOf(named)) + ", not of group '" + group + "'");
                continue;
            }
            final Map<String, Object> entry = named.isEmpty()
                    ? FeedIndexes.indexOfGroup(state, group)
                    : named;
            FeedIndexes.clashes(plan, entry).forEach(clash -> held.add(clash.said()));
            final List<String> added = FeedIndexes.newFields(plan, entry).stream().map(PlannedField::name).toList();
            final DocRef indexDoc = indexDoc(build, plan, entry);
            // A new version's own Index doc is a new index, whatever name the plan gives.
            final boolean newVersion = indexDoc != null && newVersionOf(build, JsonValues.text(JsonValues.mapOrEmpty(
                    entry.get("index_doc")).get("uuid"))).filter(indexDoc::equals).isPresent();
            if (!added.isEmpty() && indexDoc != null && LuceneIndexDoc.TYPE.equals(indexDoc.getType())
                && guard.buildOf(indexDoc).isEmpty()) {
                lacking.add("production index " + plan.indexName() + " lacks " + String.join(", ", added)
                            + ", which group '" + group + "''s index plan writes");
            }
            byIndex.put(plan.indexName(), new IndexChange(found.get().feed(), group, outputFeed, plan, added,
                    indexDoc, newVersion || !FeedIndexes.sameIndex(plan, entry), JsonValues.text(entry.get(INDEX))));
        }
        if (!notShared.isEmpty()) {
            throw new ToolRefusal("Not promoted: " + String.join("; ", notShared) + ". Each source type group has an "
                                  + "index of its own: draft_index_mapping for this build's Events with an "
                                  + "index_name of the group's own (or, only if the user asked for one index with "
                                  + "that group, " + SHARE_INDEX_WITH_ARG + "=), save_xslt index_plan= the plan it "
                                  + "gives, then promote_build.");
        }
        if (!held.isEmpty()) {
            throw new ToolRefusal("Not promoted: held until the user chooses for each field this build's index plan "
                                  + "has that its index has otherwise. " + String.join(" ", held)
                                  + " Call draft_index_mapping for that index again (with the Events streams): it "
                                  + "asks the user in a form (for another type, a field of another name or a new "
                                  + "index version; for another meaning, one field read from both or a field of "
                                  + "another name), then save_xslt index_plan= the plan it gives, then promote_build.");
        }
        if (!lacking.isEmpty()) {
            throw new ToolRefusal("Not promoted: " + String.join("; ", lacking) + ". Promotion never changes a "
                                  + "production Lucene index: make a new version of the production indexing "
                                  + "pipeline writing to it (copy_pipeline), which writes to a new Index doc made "
                                  + "with the plan's fields, then promote_build again.");
        }
        return List.copyOf(byIndex.values());
    }

    /// Applies a promotion's index changes, once the user approved it and before the build's documents are moved:
    /// the registry records each group's index and its fields. A production Lucene index doc is never given fields
    /// (a new version of the group's indexing pipeline writes to a new Index doc made with them, [LuceneIndexVersions];
    /// an Elasticsearch index's come from its template, the cluster admin's to commit).
    ///
    /// @param context The call's context.
    /// @param build   The build.
    /// @param changes The changes, as [#changes] gave them.
    /// @return What was done, said.
    List<String> apply(final ToolCallContext context, final String build, final List<IndexChange> changes) {
        if (changes.isEmpty()) {
            return List.of();
        }
        final SourceTypeGroups.Registry registry = registry(build)
                .filter(found -> !found.found().promoted())
                .orElseThrow(() -> new ToolRefusal("The build's source type registry is gone"));
        final Map<String, Object> state = JsonValues.deepCopy(registry.found().state());
        final List<String> done = new ArrayList<>();
        for (final IndexChange change : changes) {
            final DocRef doc = change.indexDoc();
            FeedIndexes.record(state, change.group(), change.outputFeed(), change.plan(), doc == null
                    ? null
                    : Map.of("type", doc.getType(), "uuid", doc.getUuid(), "name", NullSafe.string(doc.getName())),
                    decided(build));
            done.add(change.said());
        }
        write(context, build, registry, state);
        return done;
    }

    // --------------------------------------------------------------------------------
    // Helpers.
    // --------------------------------------------------------------------------------

    /// @param call A call.
    /// @return True when the agent says the user asked to change a shared decision.
    static boolean changeAsked(final ToolCall call) {
        return call != null && ToolArgs.flag(call, CHANGE_SHARED_ARG);
    }

    /// @param feed An aggregated feed's name.
    /// @return Where its shared decisions are kept, said.
    static String kept(final String feed) {
        return "the registry '" + SourceTypeRegistry.docName(feed) + "' (its machine block: the feed's shared "
               + "decisions)";
    }

    /// @param group A source type group's name.
    /// @return What a field of its own is named with: its name in lower case, words joined by `_`.
    static String suffixOf(final String group) {
        final String flat = NOT_A_NAME.matcher(NullSafe.string(group).toLowerCase(Locale.ROOT)).replaceAll("_");
        return flat.replaceAll("^_+|_+$", "");
    }

    // The registry of the aggregated feed the build works on, if it has one.
    private Optional<SourceTypeGroups.Registry> registry(final String build) {
        if (NullSafe.isBlankString(build)) {
            return Optional.empty();
        }
        try {
            return Optional.of(groups.registry(build, List.of()));
        } catch (final ToolRefusal e) {
            return Optional.empty();
        } catch (final RuntimeException e) {
            LOGGER.debug(() -> LogUtil.message("No registry read for build {}: {}", build, e.getMessage()));
            return Optional.empty();
        }
    }

    // The output feed of the registry's an Events stream is for: the feed it is in, or, for the build's test feed
    // (where a build on an existing feed writes its Events), the feed the test feed stands in for. Null for a
    // stream of none of the registry's output feeds.
    private String outputFeedIn(final String build, final SourceTypeGroups.Registry registry, final long streamId) {
        final String feed;
        try {
            feed = streamReader.meta(streamId).getFeedName();
        } catch (final RuntimeException e) {
            LOGGER.debug(() -> LogUtil.message("No feed read for stream {}: {}", streamId, e.getMessage()));
            return null;
        }
        final List<String> outputFeeds = FeedIndexes.outputFeeds(registry.found().state());
        final Optional<String> named = outputFeeds.stream().filter(feed::equalsIgnoreCase).findFirst();
        if (named.isPresent()) {
            return named.get();
        }
        final Map<String, Object> kept = BuildRecords.docs(records.load(build));
        final boolean testFeed = guard.folderContents(build).stream()
                .filter(doc -> FeedDoc.TYPE.equals(doc.type()) && feed.equalsIgnoreCase(doc.name()))
                .map(doc -> JsonValues.mapOrEmpty(kept.get(doc.uuid())).get(BuildFeeds.OUTPUT_FOR))
                .anyMatch(sources -> JsonValues.strings(sources).stream().anyMatch(registry.feed()::equalsIgnoreCase));
        return testFeed
                ? registry.feed()
                : null;
    }

    // The source type group whose Events the stream holds: the group whose pipeline wrote it (the registry's rows
    // name each group's pipeline), else the build's own group (its scope's). Null for neither.
    private String groupOf(final String build, final SourceTypeGroups.Registry registry, final long streamId) {
        String pipeline = null;
        try {
            pipeline = streamReader.meta(streamId).getPipelineUuid();
        } catch (final RuntimeException e) {
            LOGGER.debug(() -> LogUtil.message("No pipeline read for stream {}: {}", streamId, e.getMessage()));
        }
        if (!NullSafe.isBlankString(pipeline)) {
            for (final Map<String, Object> row : JsonValues.maps(registry.found().state().get("rows"))) {
                final String group = JsonValues.text(row.get(GROUP));
                if (!group.isBlank()
                    && pipeline.equals(JsonValues.text(JsonValues.mapOrEmpty(row.get("pipeline")).get("uuid")))) {
                    return group;
                }
            }
        }
        return scopedGroup(build, registry).orElse(null);
    }

    // The build's own source type group, its scope's; empty for none.
    private Optional<String> scopedGroup(final String build, final SourceTypeGroups.Registry registry) {
        try {
            return groups.scopedGroup(build, List.of(registry.feed()));
        } catch (final RuntimeException e) {
            LOGGER.debug(() -> LogUtil.message("No group read for build {}: {}", build, e.getMessage()));
            return Optional.empty();
        }
    }

    private Map<String, Object> indexGroups(final String build) {
        if (NullSafe.isBlankString(build)) {
            return Map.of();
        }
        try {
            return JsonValues.mapOrEmpty(records.indexingChoices(build).get(INDEX_GROUPS));
        } catch (final RuntimeException e) {
            LOGGER.debug(() -> LogUtil.message("No index groups read for build {}: {}", build, e.getMessage()));
            return Map.of();
        }
    }

    private void rememberIndexGroup(final String build,
                                    final String index,
                                    final String group,
                                    final String outputFeed,
                                    final boolean shared) {
        if (NullSafe.isBlankString(build)) {
            return;
        }
        final Map<String, Object> entry = new LinkedHashMap<>();
        entry.put(GROUP, group);
        entry.put(OUTPUT_FEED, outputFeed);
        entry.put(SHARED, shared);
        final Map<String, Object> all = new LinkedHashMap<>(indexGroups(build));
        if (entry.equals(all.get(index))) {
            return;
        }
        all.put(index, entry);
        records.rememberIndexingChoice(build, INDEX_GROUPS, all);
    }

    // The index plans the build's XSLTs keep, one an index: where several XSLTs keep a plan for the same index, the one
    // a build pipeline runs. With the plan saved under the indexing pipeline's new version's name, and the copy's own
    // XSLT (renamed, run by nothing) keeping the earlier version's plan, the unused one's plan, listed after it, would
    // otherwise be taken, so promotion would find no new fields and the production index would never gain the build's.
    private List<FieldPlan> keptPlans(final List<Map<String, Object>> docs) {
        final Set<String> run = runByPipelines(docs);
        final Map<String, FieldPlan> byIndex = new LinkedHashMap<>();
        final Set<String> fromRun = new LinkedHashSet<>();
        for (final Map<String, Object> doc : docs) {
            if (!XsltDoc.TYPE.equals(doc.get("type"))) {
                continue;
            }
            final String uuid = String.valueOf(doc.get("uuid"));
            final Optional<FieldPlan> kept = keptPlan(uuid);
            if (kept.isEmpty()) {
                continue;
            }
            final String index = kept.get().indexName();
            final boolean isRun = run.contains(uuid);
            if (isRun || !fromRun.contains(index)) {
                byIndex.put(index, kept.get());
            }
            if (isRun) {
                fromRun.add(index);
            }
        }
        return List.copyOf(byIndex.values());
    }

    // The documents the build's pipelines name in their own layers (the XSLT each runs among them); none for a
    // pipeline that can't be read.
    private Set<String> runByPipelines(final List<Map<String, Object>> docs) {
        final Set<String> named = new LinkedHashSet<>();
        for (final Map<String, Object> doc : docs) {
            if (!PipelineDoc.TYPE.equals(doc.get("type"))) {
                continue;
            }
            try {
                documentAccess.read(new DocRef(PipelineDoc.TYPE, String.valueOf(doc.get("uuid"))), PipelineDoc.class)
                        .ifPresent(pipeline -> PipelineDocs.addedProperties(pipeline).stream()
                                .map(property -> NullSafe.get(property.getValue(),
                                        PipelinePropertyValue::getEntity, DocRef::getUuid))
                                .filter(Objects::nonNull)
                                .forEach(named::add));
            } catch (final RuntimeException e) {
                LOGGER.debug(() -> LogUtil.message("Pipeline {} not read for its XSLT: {}", doc.get("uuid"),
                        e.getMessage()));
            }
        }
        return named;
    }

    private Optional<FieldPlan> keptPlan(final String xsltUuid) {
        try {
            return documentAccess.read(new DocRef(XsltDoc.TYPE, xsltUuid), XsltDoc.class)
                    .flatMap(doc -> KeptMapping.readMapping(doc.getDescription()))
                    .filter(kept -> "index".equals(kept.kind()))
                    .map(kept -> FieldPlan.fromJson(kept.payload()))
                    .filter(plan -> plan.discovery() == null);
        } catch (final RuntimeException e) {
            LOGGER.debug(() -> LogUtil.message("No index plan read from XSLT {}: {}", xsltUuid, e.getMessage()));
            return Optional.empty();
        }
    }

    // The index's document: the build's (a Lucene Index doc of the plan's index name, or an Elastic Index doc
    // naming it), else the one recorded for the same index; null when neither is.
    private DocRef indexDoc(final String build, final FieldPlan plan, final Map<String, Object> entry) {
        for (final WriteGuard.BuildDoc doc : guard.folderContents(build)) {
            if (LuceneIndexDoc.TYPE.equals(doc.type()) && plan.indexName().equals(doc.name())) {
                return doc.docRef();
            }
            if (ElasticIndexDoc.TYPE.equals(doc.type()) && documentAccess.read(doc.docRef(), ElasticIndexDoc.class)
                    .map(ElasticIndexDoc::getIndexName)
                    .filter(plan.indexName()::equals)
                    .isPresent()) {
                return doc.docRef();
            }
        }
        final Map<String, Object> recorded = JsonValues.mapOrEmpty(entry.get("index_doc"));
        final Optional<DocRef> newVersion = newVersionOf(build, JsonValues.text(recorded.get("uuid")));
        if (newVersion.isPresent()) {
            return newVersion.get();
        }
        if (FeedIndexes.sameIndex(plan, entry) && !recorded.isEmpty()) {
            return new DocRef(JsonValues.text(recorded.get("type")), JsonValues.text(recorded.get("uuid")),
                    JsonValues.text(recorded.get("name")));
        }
        return null;
    }

    // The build's new version of a group's Lucene Index doc (LuceneIndexVersions), where it has one: the group's index
    // from now on, whatever name the plan gives.
    private Optional<DocRef> newVersionOf(final String build, final String indexUuid) {
        if (NullSafe.isBlankString(indexUuid)) {
            return Optional.empty();
        }
        final List<WriteGuard.BuildDoc> indexDocs = NullSafe.list(guard.folderContents(build)).stream()
                .filter(doc -> LuceneIndexDoc.TYPE.equals(doc.type()))
                .toList();
        if (indexDocs.isEmpty()) {
            return Optional.empty();
        }
        final Map<String, Object> loaded = records.load(build);
        final Map<String, Object> kept = loaded == null
                ? Map.of()
                : BuildRecords.docs(loaded);
        return indexDocs.stream()
                .filter(doc -> kept.get(doc.uuid()) instanceof final Map<?, ?> entry
                               && indexUuid.equals(String.valueOf(entry.get(LuceneIndexVersions.VERSION_OF))))
                .map(WriteGuard.BuildDoc::docRef)
                .findFirst();
    }

    private void write(final ToolCallContext context,
                       final String build,
                       final SourceTypeGroups.Registry registry,
                       final Map<String, Object> state) {
        state.put("updated", SurveyDoc.at(Instant.now()));
        registries.writeRegistry(context.session(), build, registry.feed(), registry.found(),
                SourceTypeRegistry.render(state));
    }

    private static FeedIndexes.Decided decided(final String build) {
        return new FeedIndexes.Decided("user", SurveyDoc.at(Instant.now()), build);
    }


    // --------------------------------------------------------------------------------


    /// A plan as its group's index has it.
    ///
    /// @param plan The plan.
    /// @param said What was done: `output_feed`, `group`, `index`, `groups`, `shared_with` and `moves_from` (an index
    ///             shared at the user's word), `inherited_fields`, `clashes_resolved`, `clashes_kept` (answered
    ///             earlier in the build, the clash unchanged), `index_clashes` (without a form), `kept`; none for a
    ///             build of no aggregated feed.
    record ForPlan(FieldPlan plan, Map<String, Object> said) {

    }

    /// What promoting a build changes in one group's index.
    ///
    /// @param feed       The aggregated feed.
    /// @param group      The source type group whose Events the index holds.
    /// @param outputFeed The feed those Events are in.
    /// @param plan       The build's plan for its index.
    /// @param added      The fields it adds.
    /// @param indexDoc   The index's document, or null when none is known.
    /// @param newIndex   True for an index not recorded yet, or a new version of the one that is.
    /// @param replaces   The index recorded before, or "".
    record IndexChange(String feed,
                       String group,
                       String outputFeed,
                       FieldPlan plan,
                       List<String> added,
                       DocRef indexDoc,
                       boolean newIndex,
                       String replaces) {

        /// @return The change, said for the approval.
        String said() {
            final String which = "index " + plan.indexName() + " (group " + group + ", feed " + outputFeed + "): ";
            if (newIndex && !replaces.isBlank()) {
                return which + "a new version of " + replaces + ", with " + plan.leafFields().size()
                       + " fields, from now on";
            }
            if (newIndex) {
                return which + "recorded as its index, with " + plan.leafFields().size() + " fields";
            }
            return which + (added.isEmpty()
                    ? "no new fields"
                    : "adds " + String.join(", ", added) + " (forward only: documents indexed before don't have them)");
        }
    }

    /// The names of a source type group's indexing documents.
    ///
    /// @param indexDoc The index doc's name.
    /// @param pipeline The indexing pipeline's name, which its indexing XSLT takes too.
    record GroupIndexingNames(String indexDoc, String pipeline) {

    }

    /// The index of a source type group an earlier build made, which a later build's plan names.
    ///
    /// @param index    The index's name.
    /// @param groups   The groups whose index it is.
    /// @param indexDoc Its document, outside any build.
    /// @param pipeline The newest version of the indexing pipeline writing to it, outside any build, or null.
    /// @param feed     The aggregated feed.
    record GroupIndexing(String index, List<String> groups, DocRef indexDoc, DocRef pipeline, String feed) {

        /// @return The name of the indexing pipeline's next version, or null where none is known.
        String nextName() {
            return pipeline == null
                    ? null
                    : VersionNames.next(pipeline.getName(), List.of(feed));
        }

        /// @param build The build.
        /// @return The copy_pipeline call making the indexing pipeline's new version, said.
        String copyCall(final String build) {
            return pipeline == null
                    ? "copy_pipeline build=" + build + " source_uuid=<the indexing pipeline writing to it>"
                    : "copy_pipeline build=" + build + " source_uuid=" + pipeline.getUuid() + " ('"
                      + pipeline.getName() + "') new_name='" + nextName() + "'";
        }
    }
}
