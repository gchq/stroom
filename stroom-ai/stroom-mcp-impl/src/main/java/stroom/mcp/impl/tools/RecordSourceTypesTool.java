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
import stroom.ai.impl.tools.ToolCall;
import stroom.ai.impl.tools.ToolCallContext;
import stroom.ai.impl.tools.ToolDefinition;
import stroom.ai.impl.tools.ToolName;
import stroom.ai.impl.tools.ToolPermissions;
import stroom.ai.impl.tools.ToolRefusal;
import stroom.ai.impl.tools.ToolResult;
import stroom.ai.impl.tools.ToolSchema.ObjectSchema;
import stroom.ai.impl.tools.ToolText;
import stroom.ai.impl.tools.indexing.FeedIndexes;
import stroom.ai.impl.tools.sample.FeedSampling.SurveyRecord;
import stroom.ai.impl.tools.sample.SampleProfiler;
import stroom.ai.impl.tools.sample.SourceTypeFields;
import stroom.ai.impl.tools.sample.SourceTypeProfiles;
import stroom.ai.impl.tools.sample.SourceTypeReading;
import stroom.ai.impl.tools.sample.SourceTypeRegistry;
import stroom.ai.impl.tools.sample.SourceTypeRows;
import stroom.ai.impl.tools.sample.SourceTypeScope;
import stroom.ai.impl.tools.sample.SurveyDoc;
import stroom.ai.shared.AiToolCategory;
import stroom.security.shared.DocumentPermission;
import stroom.util.shared.NullSafe;

import jakarta.inject.Inject;

import java.time.Instant;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeSet;
import java.util.stream.Collectors;
import java.util.stream.Stream;

/// `record_source_types` - the plan's source types step for an aggregated feed: each source type the build's survey
/// counted is profiled (by the registry's rows, so a pattern's source type is one), the profiles are shown to the
/// user as a table, the user chooses in a form which source types go in the build's one source type group and what it
/// is called (its scope), and the feed's source type registry (`<feed> - Source types`) is written in the build,
/// through [WriteGuard]. An assessment writes
/// the registry without a scope. Rows are a value each, or patterns where the values are many structured ones,
/// confirmed by the user; a registry beside the feed is carried on from (a working copy), its rows and statuses kept
/// and values it lacks added as `new`.
///
/// A build makes at most one source type group, so one pipeline: the scope is that group, any number of source types
/// under one name (the agent suggests it, the user keeps or changes it), and the source types left out are parked for
/// a later build. Naming a group the registry has already adds the chosen source types to it (they join its pipeline
/// and output feed when it is built). The scope and its group are recorded in the registry and in the survey state,
/// with the rows it was chosen by ([SourceTypeScope]), and the build's tools read the feed through it (the survey,
/// samples, classification, the draft, the sample checks and review_coverage). The source types in it stay `parked`
/// until a source type group translates them. A scope that adds source types the survey's streams weren't read for
/// starts its coverage again.
class RecordSourceTypesTool extends AbstractBuiltInTool {

    static final String BUILD_ARG = "build";
    static final String FEED_ARG = "feed";
    static final String REVIEWED_ARG = "reviewed";
    static final String ROWS_ARG = "rows";
    static final String REMOVE_ARG = "remove";
    static final String PATTERNS_ARG = "patterns";
    static final String SCOPE_ARG = "scope";
    /// The result's key saying the registry's rows of another source type field were replaced.
    static final String ROWS_REPLACED = "rows_replaced";
    static final String GROUP_ARG = "group";
    /// The result's field saying what the user chose for the scope, kept in an outline of a large result.
    static final String USER_CHOSE = "user_chose";
    static final String NOT_DROPPED = "not_dropped";
    /// The scope's key for the name of the build's source type group.
    static final String SCOPE_GROUP = "group";
    static final String REASON_ARG = "reason";
    static final String DROPPED_ARG = "dropped";
    static final String DROP_REASON_ARG = "drop_reason";
    // The answers to the proposed patterns.
    static final String USE_PATTERNS = "Use these patterns";
    // The answer using the proposed list items.
    static final String USE_ITEMS = "Use these list items";
    static final String ONE_PER_VALUE = "One source type per value";
    // The answers, in the form or as patterns=, that have a source type per value, each said whole.
    private static final List<String> PER_VALUE_ANSWERS = List.of(ONE_PER_VALUE, "exact", "one per value",
            "per value", "a source type per value");
    // The answers, in the form or as patterns=, that use the proposed patterns or list items, each said whole.
    private static final List<String> USE_ANSWERS = List.of(USE_PATTERNS, USE_ITEMS, "use", "yes", "patterns",
            "items", "use patterns", "use items", "use them", "use the patterns", "use the items");
    // Who decided a status that no one chose: an assessment registers every source type as parked.
    private static final String ASSESSED = "assessment";
    private static final String NEEDS_REVIEW = "needs_review";
    private static final String NEEDS_USER = "needs_user";
    private static final String NEEDS_GROUP = "needs_group";
    // The scope form's free-text field: the group's name.
    private static final String GROUP_QUESTION = "What is the group called?";
    // The scope form's list: the source types to tick.
    static final String SCOPE_QUESTION = "Source types to put in the group";
    // The questions of the patterns' and list items' forms.
    static final String PATTERNS_QUESTION = "Use these patterns, or one source type per value?";
    static final String ITEMS_QUESTION = "Use these list items, or one source type per value?";
    // Envelopes whose records need a parser of their own, not a Data Splitter's line at a time.
    private static final Set<String> MULTI_LINE_STRUCTURED = Set.of(SampleProfiler.JSON_ARRAY,
            SampleProfiler.JSON_OBJECT, SampleProfiler.XML);

    private final SurveyDocuments surveyDocuments;
    private final SourceTypeRegistries registries;
    private final BuildRecords buildRecords;
    private final Consent consent;
    private final BuildPlan plan;

    @Inject
    RecordSourceTypesTool(final SurveyDocuments surveyDocuments,
                          final SourceTypeRegistries registries,
                          final BuildRecords buildRecords,
                          final Consent consent,
                          final BuildPlan plan) {
        super(ToolName.RECORD_SOURCE_TYPES);
        this.surveyDocuments = surveyDocuments;
        this.registries = registries;
        this.buildRecords = buildRecords;
        this.consent = consent;
        this.plan = plan;
    }

    @Override
    public AiToolCategory category() {
        return AiToolCategory.PROCESSING;
    }

    @Override
    public boolean isReadOnly() {
        // It writes the build's registry and survey docs.
        return false;
    }

    @Override
    public boolean changesOnlyItsBuild() {
        // Through WriteGuard, only what is in the build's folder.
        return true;
    }

    @Override
    public boolean confirmsItself() {
        // The user reviews the profiles in the chat, then chooses the scope in a form, before anything is written.
        return true;
    }

    @Override
    public ToolPermissions permissions() {
        return ToolPermissions.builder()
                .checksDocuments(DocumentPermission.VIEW, DocumentPermission.EDIT)
                .note("The registry is made (or changed) in the build's folder as the user, and the build's survey "
                      + "doc is changed as the user; a registry beside the feed is read as the user.")
                .build();
    }

    @Override
    public ToolDefinition definition() {
        return ToolDefinition.builder(toolName())
                .description("The source types step of an aggregated feed (one whose records come from several "
                             + "sources, told apart by one field the survey confirmed with the user). The first "
                             + "call lists every source type the survey's census of the sample found (rare ones "
                             + "flagged), profiled from the build's survey (size, message formats, "
                             + "fields, kinds, levels, signals of an audit trail or operational traffic, a "
                             + "suggested category). Called with group=<a name you suggest>, where forms can be "
                             + "shown it shows that table right above a form in the same call, where the user "
                             + "chooses which source types go in this build's source type group (a build "
                             + "makes one group, one pipeline; any number of source types) and keeps or changes "
                             + "its name; the others are parked for later builds. Without forms it returns the "
                             + "table (needs_review) to show, then is called again with reviewed=<its review_id>. "
                             + "Naming an existing group adds the chosen source types to it, or, none chosen, "
                             + "changes it alone. Then it writes the feed's registry ('<feed> - Source types') in "
                             + "the build. An assessment build writes the registry without a scope. Where the "
                             + "field's values are many paths or names, it proposes anchored patterns, and where "
                             + "they are lists (`DNS, File Server`), a row an item; either confirmed by the user. "
                             + "Rows given again keep every row of the registry they leave out; only remove= drops "
                             + "a row, and "
                             + "removing a translated or placed row, or changing a translated row's value or "
                             + "pattern, is confirmed by the user in a form. Once the build's scope is chosen, a "
                             + "call keeping its rows and source types asks nothing again, and another group name "
                             + "is a rename the user confirms; only changed rows show the table again, and changed "
                             + "source types the scope form.")
                .parameters(ObjectSchema.builder()
                        .addStringProperty(BUILD_ARG, "The build.")
                        .addStringProperty(FEED_ARG, "The surveyed feed.")
                        .addStringProperty(REVIEWED_ARG, "Only without forms: the review_id of the needs_review "
                                                         + "reply, once its table has been shown to the user.")
                        .addProperty(ROWS_ARG, stringArraySchema("The rows a needs_review reply gave back, or "
                                                                 + "only as the user says: the source types in the "
                                                                 + "order tried, each 'name = value' (exactly) or "
                                                                 + "'name ~ ^pattern' (an anchored regular "
                                                                 + "expression on the field's value), e.g. 'mail "
                                                                 + "audit ~ ^/var/log/mail/audit/', or 'name ∈ "
                                                                 + "item' (ASCII: 'name in item'): a value that is "
                                                                 + "a list (its separator read from the values seen) "
                                                                 + "holding the item exactly, e.g. 'Mail ∈ Mail "
                                                                 + "Server'. Where the field is a combination "
                                                                 + "('a + b'): 'name = part + part', each part "
                                                                 + "'value', '~ ^pattern', '∈ item' or '*' (any "
                                                                 + "value), e.g. 'Teams = Teams + *'. Narrower "
                                                                 + "before wider; the first row "
                                                                 + "matching takes a record, so of a list holding "
                                                                 + "several rows' items, the earlier row's. Without "
                                                                 + "it, rows are proposed from the "
                                                                 + "values the survey saw. A registry's translated "
                                                                 + "or placed rows left out are kept (remove= "
                                                                 + "drops one); a translated row's changed value or "
                                                                 + "pattern is confirmed by the user in a form; a "
                                                                 + "translated row can't be renamed (add the new "
                                                                 + "row and remove the old one)."))
                        .addProperty(REMOVE_ARG, stringArraySchema("Only on the user's word: rows of the registry "
                                                                   + "to remove, by name. A translated or placed "
                                                                   + "row's removal is confirmed by the user in a "
                                                                   + "form (refused for a translated row where no "
                                                                   + "form can be shown)."))
                        .addStringProperty(PATTERNS_ARG, "Only when no form can be shown, or the reply says its "
                                                         + "form couldn't be (or isn't shown again): the user's "
                                                         + "answer in the chat to the proposed patterns or list "
                                                         + "items ('use' them, or 'exact': a source type per "
                                                         + "value).")
                        .addProperty(SCOPE_ARG, stringArraySchema("Only when no form can be shown, or the reply "
                                                                  + "says the scope form couldn't be: the "
                                                                  + "source types the user chose for this build's "
                                                                  + "group, by name (with group). [] with an "
                                                                  + "existing group's name changes that group "
                                                                  + "alone (refused for a new group). Where a "
                                                                  + "form can be shown it is ignored: the form "
                                                                  + "asks the user (once the scope is chosen, "
                                                                  + "other source types ask it again)."))
                        .addStringProperty(GROUP_ARG, "The name of this build's source type group, for its source "
                                                      + "types (e.g. 'Messaging'): with forms, your suggestion, "
                                                      + "which the user keeps or changes in the form; without, "
                                                      + "the name the user gave. An existing group's name adds the "
                                                      + "source types to that group. Once the scope is chosen, "
                                                      + "another new name renames its group, as the user confirms.")
                        .addStringProperty(REASON_ARG, "Why the other source types are left for later, in the "
                                                       + "user's words (no forms; default 'left for a later "
                                                       + "build').")
                        .addProperty(DROPPED_ARG, stringArraySchema("Only on the user's word: source types never "
                                                                    + "to be translated, by name."))
                        .addStringProperty(DROP_REASON_ARG, "Why those are never translated, in the user's words.")
                        .required(FEED_ARG)
                        .build())
                .build();
    }

    @Override
    public ToolResult execute(final ToolCall call, final ToolCallContext context) {
        try {
            final String build = plan.resolveBuild(context, stringArg(call, BUILD_ARG),
                    ToolName.RECORD_SOURCE_TYPES.id());
            return JsonResults.of(record(call, context, build));
        } catch (final ToolRefusal e) {
            return JsonResults.refused(e);
        }
    }

    private Map<String, Object> record(final ToolCall call, final ToolCallContext context, final String build) {
        final String feed = stringArg(call, FEED_ARG);
        if (feed == null) {
            throw new ToolRefusal("Give feed: the surveyed feed.");
        }
        // One open build per aggregated feed: a registry is made or changed by one build at a time.
        registries.refuseOpenBuild(feed, build, true);
        final Optional<SurveyRecord> surveyDoc = surveyDocuments.load(build, feed);
        final Map<String, Object> survey = surveyDoc.map(doc -> SurveyDoc.readState(doc.text())).orElse(null);
        final Map<String, Object> sources = survey == null
                ? Map.of()
                : JsonValues.mapOrEmpty(survey.get(SourceTypeProfiles.STATE_KEY));
        final SourceTypeRegistries.Found existing = registries.registry(build, feed).orElse(null);
        final Map<String, Object> registered = existing == null
                ? Map.of()
                : existing.state();
        final String field = NullSafe.nonBlankStringElse(JsonValues.text(sources.get(SourceTypeProfiles.FIELD)),
                JsonValues.text(registered.get("field")));
        // Rows and a scope recorded under another source type field are the old field's values, not this one's: the
        // registry is written afresh for the field, and the result says so.
        final String replaced = otherFieldsRows(registered, field);
        final Map<String, Object> before = replaced == null
                ? registered
                : withoutRows(registered);
        if (field.isBlank()) {
            throw new ToolRefusal("No source type field is known for feed '" + feed + "' in build '" + build
                                  + "': survey_feed build='" + build + "' feed='" + feed + "' finds it and asks the "
                                  + "user (or source_type_field= as they said), then call "
                                  + ToolName.RECORD_SOURCE_TYPES.id() + " again.");
        }
        // The source type census of the build's sample: every value it found is listed, so the census is finished
        // first.
        final Map<String, Object> census = SourceTypeCensus.of(survey, field);
        if (!census.isEmpty() && !SourceTypeCensus.complete(census)) {
            throw new ToolRefusal("The source type census of feed '" + feed + "' hasn't read the build's sample yet ("
                                  + SourceTypeCensus.progressSaid(census) + "): call survey_feed build='" + build
                                  + "' feed='" + feed + "' until it has, then " + ToolName.RECORD_SOURCE_TYPES.id()
                                  + " lists every source type "
                                  + "it found. Nothing was written.");
        }
        final Map<String, Long> values = censusValues(census, SourceTypeProfiles.valueCounts(sources));
        final Rows proposed = rows(call, context, feed, field, values, sources, before, noValue(field,
                census.isEmpty()
                        ? SourceTypeProfiles.noValueRecords(sources)
                        : SourceTypeCensus.noValueRecords(census), values));
        if (proposed.early() != null) {
            return withReplaced(proposed.early(), replaced);
        }
        // The registry's translated and placed rows are kept unless removed; changing or removing one is the user's.
        final Edits edits = inRegistryOrder(edits(call, context, proposed.rows(), before), before);
        final Rows rows = new Rows(edits.rows(), null);
        final List<String> problems = SourceTypeRows.problems(rows.rows(), values.keySet(),
                SourceTypeReading.partsOf(field));
        if (!problems.isEmpty()) {
            throw new ToolRefusal("These rows can't be used: " + String.join("; ", problems) + ". Nothing was "
                                  + "written.");
        }
        final Map<String, Map<String, Object>> profiles = census.isEmpty()
                ? profiles(sources, before, rows.rows())
                : SourceTypeCensus.overlay(profiles(sources, before, rows.rows()), census, rows.rows());
        final String table = table(feed, field, rows.rows(), profiles, statuses(before))
                             + notProfiledSaid(census);
        final boolean assessment = buildRecords.kind(build).filter(StartOnboardingTool.ASSESSMENT::equals)
                .isPresent();
        final Map<String, Object> registry = registry(build, feed, field, sources, before, rows.rows(), profiles);
        if (assessment) {
            final String now = SurveyDoc.at(Instant.now());
            JsonValues.maps(registry.get("rows")).stream()
                    .filter(row -> row.get("status") == null)
                    .forEach(row -> decide(row, SourceTypeRegistry.PARKED, ASSESSED, now, "assessed: no build has "
                                                                                          + "taken it on yet"));
            confirm(call, context, feed, edits);
            final SurveyRecord written = registries.writeRegistry(context.session(), build, feed, existing,
                    SourceTypeRegistry.render(registry));
            final Map<String, Object> result = written(feed, field, registry, written, table);
            result.put("hint", "The registry is written: show the user the table (as it is). Then promote_build, the "
                               + "registry going beside the feed (the survey doc stays in this build): until then "
                               + "this build is open on the feed, and no other build can start on it. Once "
                               + "promoted, offer to onboard the source types they pick, one source type group "
                               + "(any number of source types, one pipeline) a build (start_build feeds=['" + feed
                               + "']: it surveys the feed afresh, and " + ToolName.RECORD_SOURCE_TYPES.id()
                               + " offers the registry's parked "
                               + "source types for its group).");
            offerToFind(result, build, feed, unseen(registry, before, List.of()));
            return withReplaced(plan.withNext(context, build, result), replaced);
        }
        // The build's scope chosen already, and the call leaving its rows and source types as they are: neither the
        // table nor the scope form again (otherwise the form is asked again and again in one build, e.g. for a typo in
        // the group's name and for the per-source-type settings).
        final Optional<Map<String, Object>> recorded = recordedScope(build, before, sources);
        if (recorded.isPresent() && edits.rows().equals(SourceTypeRegistry.rows(before))
            && stringListArg(call, REMOVE_ARG).isEmpty() && droppedAlready(call, before)
            && keepsSourceTypes(call, registry, recorded.get())) {
            return withReplaced(kept(call, context, new Recorded(build, feed, field, existing, surveyDoc, survey,
                    sources), registry, recorded.get(), table), replaced);
        }
        final Object reviewed = argsMap(call).get(REVIEWED_ARG);
        // Where the scope form can be asked, the table is shown right above it in this call (in Stroom AI's chat; over
        // /mcp the call stops once to show it), never a review round of its own.
        final boolean formAsks = context.userQuestions().canAsk()
                                 && !consent.takesChatAnswer(context, ToolName.RECORD_SOURCE_TYPES.id(),
                SCOPE_QUESTION);
        if (!formAsks && !Consent.wasReviewed(reviewed, table)) {
            final Map<String, Object> result = new LinkedHashMap<>();
            result.put("status", NEEDS_REVIEW);
            result.put("feed", feed);
            result.put("field", field);
            result.put("table", table);
            result.put("review_id", Consent.reviewId(table));
            final List<String> rare = rare(rows.rows(), profiles);
            if (!rare.isEmpty()) {
                // Rare source types, found in a few records of a large sample, must not go unnoticed.
                result.put("rare_source_types", rare);
            }
            // The rows as confirmed, for the next call to give back, so the user isn't asked about them again.
            result.put(ROWS_ARG, rows.rows().stream().map(SourceTypeReadings::written).toList());
            if (!edits.confirmations().isEmpty()) {
                result.put("to_confirm", edits.confirmations());
            }
            result.put("hint", (context.session().isChat()
                    ? "The chat shows the user this table itself, as it is: don't repeat or restyle it. "
                    : "Show the user this table in your reply, as it is, sorted by suggested category then size, "
                      + "with what each suggestion rests on. ")
                               + "Then call " + ToolName.RECORD_SOURCE_TYPES.id()
                               + " again with the same arguments, rows=<these rows>, "
                               + "reviewed=<review_id> and " + GROUP_ARG + "=<a name you suggest for the group>: "
                               + "the user chooses in a form which source types go in this build's one source type "
                               + "group (one pipeline; any number of them, e.g. those of one kind of system) and "
                               + "keeps or changes its name; the rest are parked for later builds. That form (a "
                               + "checkbox list) is the only ask: don't ask them yourself." + (result.containsKey(
                                       "rare_source_types")
                    ? " Point out the rare source types (" + String.join(", ", JsonValues.strings(result.get(
                    "rare_source_types"))) + "): seen in very few records or streams of the sample, they are easily "
                      + "missed."
                    : "") + groupsSaid(registryGroups(before)));
            return withReplaced(result, replaced);
        }
        if (formAsks && NullSafe.isBlankString(stringArg(call, GROUP_ARG)) && !offered(registry).isEmpty()) {
            return withReplaced(groupNeeded(feed, field, rows.rows(), rare(rows.rows(), profiles), registry, before),
                    replaced);
        }
        final Optional<Scope> scope = scope(call, context, feed, registry, profiles, formAsks
                ? tableShown(table, rare(rows.rows(), profiles))
                : null);
        if (scope.isEmpty()) {
            final Map<String, Object> result = new LinkedHashMap<>();
            result.put("status", NEEDS_USER);
            result.put("feed", feed);
            result.put("offered", offered(registry).stream().map(row -> JsonValues.text(row.get("name"))).toList());
            result.put("groups", registryGroups(registry));
            result.put("hint", consent.whyInChat(context, ToolName.RECORD_SOURCE_TYPES.id(), SCOPE_QUESTION)
                    + ". Ask the user in the chat which "
                               + "of the offered source types go in this build's source "
                               + "type group (a build makes one group, one pipeline; the table shown) and what the "
                               + "group is called (suggest a name; an existing group's name adds them to it); the "
                               + "rest are parked for later builds. Then call " + ToolName.RECORD_SOURCE_TYPES.id()
                               + " again with "
                               + "reviewed=<review_id>, " + SCOPE_ARG + "=[their names], " + GROUP_ARG
                               + "=<the name> and, if they gave one, " + REASON_ARG + " (why the rest wait); "
                               + SCOPE_ARG + "=[] with an existing group's name changes that group alone.");
            return withReplaced(result, replaced);
        }
        // The group's source types: those it translates already (an existing group named), and those chosen now.
        final List<String> groupTypes = new ArrayList<>(groupRows(registry, scope.get().group()));
        scope.get().chosen().stream().filter(name -> !groupTypes.contains(name)).forEach(groupTypes::add);
        // A source type the user ticked in the scope form stays the group's, whatever the same call drops: the form's
        // answer is the user's word, the call's drop the agent's (e.g. the agent dropping CATALINA in the call that put
        // the form, and the user ticking it).
        final List<String> notDropped = keptByForm(scope.get(), stringListArg(call, DROPPED_ARG));
        final List<String> dropped = stringListArg(call, DROPPED_ARG).stream()
                .filter(name -> !notDropped.contains(name))
                .toList();
        // A source type the call drops is no longer the group's (otherwise a dropped source type stays listed in its
        // group's scope).
        final Set<String> dropping = lowerCased(dropped);
        groupTypes.removeIf(name -> dropping.contains(name.toLowerCase(Locale.ROOT)));
        if (groupTypes.isEmpty()) {
            throw new ToolRefusal("No source type was chosen for group '" + scope.get().group() + "': a build makes "
                                  + "one source type group, of one or more source types. Ask the user which go in it, "
                                  + "and call " + ToolName.RECORD_SOURCE_TYPES.id() + " again. Nothing was written.");
        }
        confirm(call, context, feed, edits);
        final String now = SurveyDoc.at(Instant.now());
        applyScope(registry, build, scope.get(), now);
        applyDropped(call, dropped, registry, now);
        registry.put("scope", Entries.of("build", build, SCOPE_GROUP, scope.get().group(), "source_types",
                groupTypes, "by", "user", "at", now));
        final SurveyRecord written = registries.writeRegistry(context.session(), build, feed, existing,
                SourceTypeRegistry.render(registry));
        boolean restarted = false;
        if (surveyDoc.isPresent() && survey != null) {
            // The scope is the survey's too: kept in its state, as the kind fields are, with the rows it was chosen
            // by, so the tools reading through it match records as the registry does.
            final Map<String, Object> kept = new LinkedHashMap<>(sources);
            final Map<String, Object> surveyScope = new LinkedHashMap<>(JsonValues.mapOrEmpty(registry.get("scope")));
            surveyScope.put(SourceTypeScope.ROWS, SourceTypeScope.kept(rows.rows()));
            kept.put(SourceTypeProfiles.SCOPE, surveyScope);
            survey.put(SourceTypeProfiles.STATE_KEY, kept);
            restarted = restartsCoverage(survey, new SourceTypeScope(build, field, rows.rows(), groupTypes));
            surveyDocuments.write(context.session(), surveyDoc.get(), SurveyDoc.render(survey));
        }
        final Map<String, Object> result = written(feed, field, registry, written, table);
        result.put("scope", groupTypes);
        result.put(GROUP_ARG, scope.get().group());
        mixedEnvelopes(groupTypes, profiles).ifPresent(warning -> result.put("warning", warning));
        final Optional<Map<String, Object>> joined = placedRow(registry, scope.get().group());
        if (joined.isPresent()) {
            result.put("joins", "Group '" + scope.get().group() + "' exists: the source types join it, its pipeline"
                                + " and where its Events go, when build_translation_xslt builds it (through a "
                                + "new version of its XSLT where it is promoted).");
        }
        if (restarted) {
            result.put("coverage_restarted", "The scope adds source types some streams the survey read weren't read "
                                             + "for (a narrower scope read them): its coverage starts again, and "
                                             + "survey_feed build='" + build + "' feed='" + feed + "' reads them "
                                             + "again for those source types.");
        }
        // Told only "the scope recorded", with the chosen source types still `parked` until their group is built, the
        // agent can take the user's form answer for a choice made without them, and ask again; told that too, in a
        // result saved to the workspace, it can say it saw no form and ask again: what the user chose comes first, said
        // plainly, with how it differs from the suggestion.
        final String chose = userChose(scope.get(), stringArg(call, GROUP_ARG), stringListArg(call, SCOPE_ARG));
        result.put("chosen_by", "user");
        result.put(USER_CHOSE, chose);
        result.put("hint", chose + " The registry is written: group '" + scope.get().group() + "' holds "
                           + groupTypes + ", parked until the group is built. "
                           + "build_translation_xslt builds it (group and source_types default to these); a build "
                           + "makes one group, so another is a later build's, after this one is promoted. Carry on "
                           + "with the plan (next).");
        if (!notDropped.isEmpty()) {
            final String said = listed(notDropped) + " not dropped: the user ticked them for group '"
                                + scope.get().group() + "' in the form, which stands over " + DROPPED_ARG + ".";
            result.put(NOT_DROPPED, said);
            result.put("hint", said + " " + result.get("hint"));
        }
        if (result.get("warning") instanceof final String warning) {
            result.put("hint", warning + " " + result.get("hint"));
        }
        offerToFind(result, build, feed, unseen(registry, before, groupTypes));
        // First, so a preview of a large result starts with it.
        final Map<String, Object> first = new LinkedHashMap<>();
        first.put(USER_CHOSE, chose);
        first.putAll(result);
        return withReplaced(plan.withNext(context, build, first), replaced);
    }

    /// What the result says of a registry's rows recorded under another source type field, which this call
    /// replaces.
    ///
    /// @param registered The registry's state, or empty.
    /// @param field      The source type field the survey keeps now.
    /// @return What is said; null when the registry's field is this one (or it has none, or no rows).
    static String otherFieldsRows(final Map<String, Object> registered, final String field) {
        final String was = JsonValues.text(registered.get("field"));
        final int rows = JsonValues.maps(registered.get("rows")).size();
        if (was.isBlank() || was.equals(field) || rows == 0 && registered.get(SourceTypeProfiles.SCOPE) == null) {
            return null;
        }
        return "The registry's " + rows + " row(s) recorded under the old source type field '" + was + "' were "
               + "replaced: they and the group chosen from them were the old field's values, so the registry is "
               + "written afresh for '" + field + "'.";
    }

    // A registry's state without what was recorded under its field: its rows, scope and who chose the field. The
    // feed's settings (System Name, Environment, modules, indexing) are kept.
    private static Map<String, Object> withoutRows(final Map<String, Object> registered) {
        final Map<String, Object> out = new LinkedHashMap<>(registered);
        out.remove("rows");
        out.remove(SourceTypeProfiles.SCOPE);
        out.remove("field_by");
        out.remove("field");
        return out;
    }

    // The result, saying where the registry's rows of another field were replaced.
    private static Map<String, Object> withReplaced(final Map<String, Object> result, final String replaced) {
        if (replaced == null) {
            return result;
        }
        final Map<String, Object> out = new LinkedHashMap<>();
        out.put(ROWS_REPLACED, replaced);
        out.putAll(result);
        return out;
    }

    // What the user chose, said plainly: in the form (with how it differs from the group and source types the agent
    // suggested), or as the agent gave it from the chat; and not to ask them again.
    private static String userChose(final Scope scope, final String suggestedGroup, final List<String> suggestedTypes) {
        final String chosen = scope.chosen().isEmpty()
                ? "group '" + scope.group() + "' alone, no source types added"
                : "source types " + listed(scope.chosen()) + " in group '" + scope.group() + "'";
        if (!scope.fromForm()) {
            return "The user chose, as you gave it from the chat: " + chosen + ". Don't ask them again.";
        }
        final List<String> differs = new ArrayList<>();
        final String group = NullSafe.string(suggestedGroup).strip();
        if (!group.isEmpty() && !group.equalsIgnoreCase(scope.group())) {
            differs.add("group '" + group + "'");
        }
        if (!suggestedTypes.isEmpty() && !lowerCased(suggestedTypes).equals(lowerCased(scope.chosen()))) {
            differs.add("source types " + listed(suggestedTypes));
        }
        return "The user chose in the form: " + chosen + (differs.isEmpty()
                ? ""
                : " (you suggested " + String.join(" and ", differs) + ")") + ". Don't ask them again.";
    }

    // The source types the call drops that the user ticked in the scope form (any case): none where the scope came
    // from the chat.
    private static List<String> keptByForm(final Scope scope, final List<String> dropped) {
        if (!scope.fromForm()) {
            return List.of();
        }
        final Set<String> ticked = lowerCased(scope.chosen());
        return dropped.stream()
                .filter(name -> ticked.contains(name.strip().toLowerCase(Locale.ROOT)))
                .toList();
    }

    private static String listed(final List<String> names) {
        return "[" + names.stream().map(String::strip).collect(Collectors.joining(", ")) + "]";
    }

    private static Set<String> lowerCased(final List<String> names) {
        return names.stream()
                .map(name -> name.strip().toLowerCase(Locale.ROOT))
                .collect(Collectors.toCollection(TreeSet::new));
    }

    // The scope this build recorded: the registry's, else the survey state's (written together); empty when this
    // build has none yet (a scope from an earlier build is that build's, and this one's is still to choose).
    private static Optional<Map<String, Object>> recordedScope(final String build,
                                                               final Map<String, Object> before,
                                                               final Map<String, Object> sources) {
        return Stream.of(before.get(SourceTypeProfiles.SCOPE), sources.get(SourceTypeProfiles.SCOPE))
                .map(JsonValues::mapOrEmpty)
                .filter(scope -> build.equals(JsonValues.text(scope.get(SourceTypeScope.BUILD))))
                .filter(scope -> !JsonValues.text(scope.get(SCOPE_GROUP)).isBlank()
                                 && !JsonValues.listOrEmpty(scope.get(SourceTypeScope.SOURCE_TYPES)).isEmpty())
                .findFirst();
    }

    // The group the call names: the recorded one where it names none, or names it in another case (no rename for
    // the user to confirm); an existing group's own name where it names one (any case); else as given.
    private String namedGroup(final ToolCall call,
                              final Map<String, Object> registry,
                              final String recorded) {
        final String given = NullSafe.string(stringArg(call, GROUP_ARG)).strip();
        return given.isEmpty() || given.equalsIgnoreCase(recorded)
                ? recorded
                : groupNamed(registryGroups(registry), given);
    }

    // The rows in the registry's order where they are its own rows in another, each matching a value exactly (or none):
    // the order only says which row a record is where rows overlap (patterns, list items), so a call giving them in
    // another order is no change (otherwise the agent giving back the rows of the user's group is shown the table and
    // the scope form again, answered the same).
    private static Edits inRegistryOrder(final Edits edits, final Map<String, Object> before) {
        final List<SourceTypeRows.Row> registered = SourceTypeRegistry.rows(before);
        final boolean exact = edits.rows().stream()
                .allMatch(row -> SourceTypeRows.VALUE.equals(row.match()) || SourceTypeRows.NONE.equals(row.match()));
        if (!exact || edits.rows().size() != registered.size()
            || !new LinkedHashSet<>(edits.rows()).equals(new LinkedHashSet<>(registered))) {
            return edits;
        }
        return new Edits(registered, edits.confirmations());
    }

    // Whether every source type the call drops is one the registry has dropped already (any case): the user's
    // choice given again, not a change; true when it drops none.
    private static boolean droppedAlready(final ToolCall call, final Map<String, Object> before) {
        final Set<String> dropped = JsonValues.maps(before.get("rows")).stream()
                .filter(row -> SourceTypeRegistry.DROPPED.equals(row.get("status")))
                .map(row -> JsonValues.text(row.get("name")).toLowerCase(Locale.ROOT))
                .collect(Collectors.toSet());
        return stringListArg(call, DROPPED_ARG).stream()
                .allMatch(name -> dropped.contains(name.strip().toLowerCase(Locale.ROOT)));
    }

    // Whether the call leaves the recorded scope's source types as they are: it names no other existing group (that
    // would join it), and gives no scope, or one whose group comes to the same source types.
    private boolean keepsSourceTypes(final ToolCall call,
                                     final Map<String, Object> registry,
                                     final Map<String, Object> recorded) {
        final String was = JsonValues.text(recorded.get(SCOPE_GROUP));
        final String group = namedGroup(call, registry, was);
        if (!group.equals(was) && registryGroups(registry).contains(group)) {
            return false;
        }
        if (argsMap(call).get(SCOPE_ARG) == null) {
            return true;
        }
        final Set<String> would = new LinkedHashSet<>();
        groupRows(registry, group).forEach(name -> would.add(name.toLowerCase(Locale.ROOT)));
        stringListArg(call, SCOPE_ARG).forEach(name -> would.add(name.strip().toLowerCase(Locale.ROOT)));
        final Set<String> had = new LinkedHashSet<>();
        JsonValues.listOrEmpty(recorded.get(SourceTypeScope.SOURCE_TYPES))
                .forEach(name -> had.add(JsonValues.text(name).toLowerCase(Locale.ROOT)));
        return would.equals(had);
    }

    // The recorded scope kept: the registry written again, and the group renamed where the call names it otherwise
    // (confirmed by the user in a short form; without forms the name given is the user's, as the scope's is). A group
    // built or promoted already keeps its name.
    private Map<String, Object> kept(final ToolCall call,
                                     final ToolCallContext context,
                                     final Recorded at,
                                     final Map<String, Object> registry,
                                     final Map<String, Object> recorded,
                                     final String table) {
        final String was = JsonValues.text(recorded.get(SCOPE_GROUP));
        final String group = namedGroup(call, registry, was);
        final List<String> types = JsonValues.listOrEmpty(recorded.get(SourceTypeScope.SOURCE_TYPES)).stream()
                .map(JsonValues::text)
                .toList();
        final boolean renamed = !group.equals(was);
        final String now = SurveyDoc.at(Instant.now());
        final Map<String, Object> scope = new LinkedHashMap<>(recorded);
        scope.remove(SourceTypeScope.ROWS);
        if (renamed) {
            if (placedRow(registry, was).isPresent()) {
                throw new ToolRefusal("Group '" + was + "' is built or promoted already (its XSLT, pipeline and "
                                      + "where its Events go carry its name), so it keeps its name: it isn't renamed "
                                      + "to '" + group + "'. Call " + ToolName.RECORD_SOURCE_TYPES.id() + " without "
                                      + GROUP_ARG + " (or with '"
                                      + was + "'). Nothing was written.");
            }
            if (context.userQuestions().canAsk()) {
                final Map<String, Object> details = new LinkedHashMap<>();
                details.put("feed", at.feed());
                details.put("source_types", types);
                consent.require(call, context.formTitled("Rename the group"),
                        Consent.Request.confirmation(ToolName.RECORD_SOURCE_TYPES.id(),
                        "Rename group '" + was + "' to '"
                                                                                  + group + "'?", details));
            }
            scope.put(SCOPE_GROUP, group);
            scope.put("at", now);
            final Set<String> chosen = new LinkedHashSet<>(types);
            offered(registry).stream()
                    .filter(row -> chosen.contains(JsonValues.text(row.get("name"))))
                    .forEach(row -> decide(row, SourceTypeRegistry.PARKED, "user", now, inScope(at.build(), group)));
        }
        registry.put(SourceTypeProfiles.SCOPE, scope);
        final SurveyRecord written = registries.writeRegistry(context.session(), at.build(), at.feed(), at.existing(),
                SourceTypeRegistry.render(registry));
        if (renamed && at.surveyDoc().isPresent() && at.survey() != null
            && at.sources().get(SourceTypeProfiles.SCOPE) != null) {
            final Map<String, Object> sources = new LinkedHashMap<>(at.sources());
            final Map<String, Object> surveyScope = new LinkedHashMap<>(JsonValues.mapOrEmpty(sources.get(
                    SourceTypeProfiles.SCOPE)));
            surveyScope.put(SCOPE_GROUP, group);
            surveyScope.put("at", now);
            sources.put(SourceTypeProfiles.SCOPE, surveyScope);
            at.survey().put(SourceTypeProfiles.STATE_KEY, sources);
            surveyDocuments.write(context.session(), at.surveyDoc().get(), SurveyDoc.render(at.survey()));
        }
        final Map<String, Object> result = written(at.feed(), at.field(), registry, written, table);
        result.put("scope", types);
        result.put(GROUP_ARG, group);
        if (renamed) {
            result.put("renamed_from", was);
        }
        result.put("hint", "The registry is written" + (renamed
                ? ", group '" + was + "' renamed '" + group + "'"
                : " again") + ". The build's scope stands as the user chose it: source type group '"
                           + group + "', " + types + "; it isn't asked again. Don't show the table again. Carry on "
                           + "with the plan (next).");
        return plan.withNext(context, at.build(), result);
    }

    // A source type's reason in the scope of a build.
    private static String inScope(final String build, final String group) {
        return "in the scope of build '" + build + "': translated once its source type group '" + group
               + "' is built";
    }

    /// Whether a scope adds source types some stream the survey read wasn't read for: if so the survey is no longer
    /// covered (changed in place: not saturated, nor accepted as it is), and survey_feed reads those streams again
    /// for them.
    ///
    /// @param survey The build's survey state, changed in place.
    /// @param scope  The scope chosen.
    /// @return True if the survey's coverage starts again.
    static boolean restartsCoverage(final Map<String, Object> survey, final SourceTypeScope scope) {
        final boolean uncovered = JsonValues.listOrEmpty(survey.get("streams_read")).stream()
                .filter(Number.class::isInstance)
                .map(id -> ((Number) id).longValue())
                .anyMatch(stream -> !scope.covers(SurveyDoc.readFor(survey, stream)));
        if (uncovered) {
            survey.put("saturated", false);
            survey.remove(SurveyDoc.ACCEPTED);
        }
        return uncovered;
    }

    /// The rows of a registry written that the survey has read no record of, and that the user would want found: those
    /// new to the registry (nominated by the user), and those in the build's group; never a dropped one.
    ///
    /// @param registry The registry written.
    /// @param before   The registry before (empty when there was none).
    /// @param group    The source types of the build's group, or none.
    /// @return Their names, in the registry's order.
    static List<String> unseen(final Map<String, Object> registry,
                               final Map<String, Object> before,
                               final Collection<String> group) {
        final Set<String> known = new LinkedHashSet<>();
        JsonValues.maps(before.get("rows")).forEach(row -> known.add(JsonValues.text(row.get("name"))));
        return JsonValues.maps(registry.get("rows")).stream()
                .filter(row -> !SourceTypeRegistry.DROPPED.equals(row.get("status")))
                .filter(row -> JsonValues.mapOrEmpty(row.get("profile")).get("records_read")
                                       instanceof final Number read && read.longValue() == 0)
                .map(row -> JsonValues.text(row.get("name")))
                .filter(name -> !known.contains(name) || group.contains(name))
                .toList();
    }

    // Rows the survey hasn't met: the agent offers the user two ways to find their records, in plain words.
    private static void offerToFind(final Map<String, Object> result,
                                    final String build,
                                    final String feed,
                                    final List<String> unseen) {
        if (unseen.isEmpty()) {
            return;
        }
        result.put("unseen_source_types", unseen);
        result.put("hint", result.get("hint") + " The survey has read no record of " + unseen + " yet. Offer the "
                           + "user two ways to find one: they give the ID of a stream that holds it (survey_feed "
                           + "feed='" + feed + "' build='" + build + "' stream_ids=[<id>] find='<name>'), or a "
                           + "search of the feed's streams, newest first (survey_feed feed='" + feed + "' build='"
                           + build + "' find='<name>'). One source type a call.");
    }

    // The registry's rows: as the user gave them, those of the registry beside the feed (values it lacks added),
    // or proposed from the values the survey saw (patterns confirmed by the user); the (no value) row last where
    // the survey read records with no value (a held value of plain text, the field missing), unless the user gave
    // the rows.
    private Rows rows(final ToolCall call,
                      final ToolCallContext context,
                      final String feed,
                      final String field,
                      final Map<String, Long> values,
                      final Map<String, Object> sources,
                      final Map<String, Object> before,
                      final long noValue) {
        final Rows rows = rowsOf(call, context, feed, field, values, sources, before);
        if (rows.early() != null || !stringListArg(call, ROWS_ARG).isEmpty() || noValue == 0
            || rows.rows().stream().anyMatch(row -> SourceTypeRows.NONE.equals(row.match()))) {
            return rows;
        }
        final List<SourceTypeRows.Row> withNone = new ArrayList<>(rows.rows());
        withNone.add(SourceTypeRows.noValue());
        return new Rows(withNone, null);
    }

    private Rows rowsOf(final ToolCall call,
                        final ToolCallContext context,
                        final String feed,
                        final String field,
                        final Map<String, Long> values,
                        final Map<String, Object> sources,
                        final Map<String, Object> before) {
        final List<String> given = stringListArg(call, ROWS_ARG);
        final int parts = SourceTypeReading.partsOf(field);
        if (!given.isEmpty()) {
            // A list's item is matched on the separator the values seen are lists by.
            return new Rows(SourceTypeRows.withSeparator(given.stream().map(row -> parseRow(row, parts))
                    .toList(), SourceTypeRows.separator(values.keySet())), null);
        }
        // A registry's rows, unless they were another field's (left out of it, [#withoutRows]).
        if (!JsonValues.maps(before.get("rows")).isEmpty()) {
            return new Rows(withValuesSeen(SourceTypeRegistry.rows(before), values, field), null);
        }
        if (values.isEmpty()) {
            throw new ToolRefusal("The survey of feed '" + feed + "' has counted no records by '" + field + "' yet: "
                                  + "survey_feed with the build first.");
        }
        if (parts > 1) {
            return new Rows(combinationRows(values, sources, field), null);
        }
        final SourceTypeRows.Proposal proposal = SourceTypeRows.propose(values);
        final List<SourceTypeRows.Row> proposed = proposal.rows().stream().map(SourceTypeRows.Proposed::row)
                .toList();
        if (!proposal.patterns() && !proposal.lists()) {
            return new Rows(proposed, null);
        }
        final String given2 = stringArg(call, PATTERNS_ARG);
        final Optional<String> answer = given2 != null
                ? Optional.of(given2)
                : proposal.lists()
                        ? consent.answer(call, context.formTitled("Source types"), ToolName.RECORD_SOURCE_TYPES.id(),
                        rowsShownFirst(call, context,
                                feed, field, proposal, "The values of '" + field + "' in feed '" + feed + "' are "
                                                       + "lists: " + proposal.rows().size() + " source types are "
                                                       + "proposed (listed above), one an item, tried in order; a "
                                                       + "record holding several items is of the first row's."),
                                ITEMS_QUESTION, List.of(USE_ITEMS, ONE_PER_VALUE))
                        : consent.answer(call, context.formTitled("Source types"), ToolName.RECORD_SOURCE_TYPES.id(),
                        rowsShownFirst(call, context,
                                feed, field, proposal, "The values of '" + field + "' in feed '" + feed + "' are "
                                                       + "paths or names: " + proposal.rows().size() + " source "
                                                       + "types are proposed (listed above), tried in order, the "
                                                       + "first match winning."),
                                PATTERNS_QUESTION, List.of(USE_PATTERNS, ONE_PER_VALUE));
        if (answer.isEmpty()) {
            final Map<String, Object> result = new LinkedHashMap<>();
            result.put("status", NEEDS_USER);
            result.put("feed", feed);
            result.put("proposed_rows", proposal.rows().stream()
                    .map(row -> Entries.of("name", row.row().name(), "match", row.row().said(), "values",
                            row.values(), "records", row.records()))
                    .toList());
            result.put("hint", consent.whyInChat(context, ToolName.RECORD_SOURCE_TYPES.id(), proposal.lists()
                    ? ITEMS_QUESTION
                    : PATTERNS_QUESTION) + ". " + (proposal.lists()
                    ? "The values of '" + field + "' are lists: a source type an item is proposed, rarest first "
                      + "(a record whose list holds several is the first row's), each covering the values shown. "
                    : "The values of '" + field + "' are many paths or names: these patterns are proposed, "
                      + "each covering the values shown, tried in order (narrower first). ")
                               + "Show the user proposed_rows as a table, and ask them in the chat whether to use "
                               + "them, or have a source type per value; then call " + ToolName.RECORD_SOURCE_TYPES.id()
                               + " again with "
                               + PATTERNS_ARG + "='use' or 'exact' (their answer), or " + ROWS_ARG + " as they "
                               + "say.");
            return new Rows(List.of(), result);
        }
        final String said = answer.get().strip();
        // Matched whole, never by a word it holds (otherwise a question in the form's own-words box is taken for using
        // the patterns, as it says "pattern").
        final boolean perValue = Consent.exactly(said, PER_VALUE_ANSWERS).isPresent();
        if (!perValue && Consent.exactly(said, USE_ANSWERS).isEmpty()) {
            final String how = proposal.lists()
                    ? "list items"
                    : "patterns";
            if (given2 == null) {
                throw consent.wroteInstead(context, ToolName.RECORD_SOURCE_TYPES.id(), proposal.lists()
                        ? ITEMS_QUESTION
                        : PATTERNS_QUESTION, said, "ask them in the chat whether to use the proposed " + how
                                                   + " or have one source type per value, and call "
                                                   + ToolName.RECORD_SOURCE_TYPES.id()
                                                   + " again with " + PATTERNS_ARG + "='use' or 'exact' as they "
                                                   + "say (or " + ROWS_ARG + " as they say).");
            }
            throw new ToolRefusal(PATTERNS_ARG + " '" + said + "' is neither 'use' (the proposed " + how + ") nor "
                                  + "'exact' (one source type per value): ask the user in the chat how to match the "
                                  + "source types, and call " + ToolName.RECORD_SOURCE_TYPES.id() + " again with "
                                  + PATTERNS_ARG + " or "
                                  + ROWS_ARG + " as they say ('name = value', 'name ~ ^pattern' or 'name ∈ item', "
                                  + "in order).");
        }
        if (perValue) {
            final List<SourceTypeRows.Row> exact = new ArrayList<>();
            values.entrySet().stream()
                    .sorted(Map.Entry.<String, Long>comparingByValue().reversed())
                    .forEach(entry -> exact.add(new SourceTypeRows.Row(entry.getKey(), SourceTypeRows.VALUE,
                            entry.getKey())));
            return new Rows(exact, null);
        }
        return new Rows(proposed, null);
    }

    // The rows as they will be: those given (or proposed), with the registry's translated and placed rows they leave
    // out kept in their place, and the rows remove= names taken out. A translated row renamed is refused; removing a
    // translated or placed row, or changing a translated row's value or pattern, is for the user to confirm (refused
    // for a translated row where no form can be shown).
    private Edits edits(final ToolCall call,
                        final ToolCallContext context,
                        final List<SourceTypeRows.Row> given,
                        final Map<String, Object> before) {
        final List<String> remove = stringListArg(call, REMOVE_ARG).stream().map(String::strip).toList();
        final List<Map<String, Object>> previous = JsonValues.maps(before.get("rows"));
        final Map<String, Map<String, Object>> byName = new LinkedHashMap<>();
        previous.forEach(row -> byName.put(JsonValues.text(row.get("name")), row));
        final Set<String> givenNames = new LinkedHashSet<>();
        given.forEach(row -> givenNames.add(row.name()));
        for (final String name : remove) {
            if (!byName.containsKey(name)) {
                throw new ToolRefusal("remove names '" + name + "', which is no row of the registry: it has "
                                      + ToolText.list(List.copyOf(byName.keySet())) + ". Nothing was written.");
            }
            if (givenNames.contains(name) && !stringListArg(call, ROWS_ARG).isEmpty()) {
                throw new ToolRefusal("'" + name + "' is both in rows and in remove: give it in one. Nothing was "
                                      + "written.");
            }
        }
        // A translated row renamed: its records would leave its group unsaid.
        for (final SourceTypeRows.Row row : given) {
            if (byName.containsKey(row.name())) {
                continue;
            }
            previous.stream()
                    .filter(was -> translated(was) && !givenNames.contains(JsonValues.text(was.get("name")))
                                   && !remove.contains(JsonValues.text(was.get("name")))
                                   && row.match().equals(JsonValues.text(was.get("match")))
                                   && row.value().equals(JsonValues.text(was.get("value"))))
                    .findFirst()
                    .ifPresent(was -> {
                        throw new ToolRefusal("Row '" + row.name() + "' would rename translated row '"
                                              + was.get("name") + "' (group '" + was.get("group") + "'): a translated "
                                              + "row isn't renamed. Add the new row and remove the old one (remove=['"
                                              + was.get("name") + "']), as the user confirms. Nothing was written.");
                    });
        }
        final List<String> confirmations = new ArrayList<>();
        final List<String> needForms = new ArrayList<>();
        for (final SourceTypeRows.Row row : given) {
            final Map<String, Object> was = byName.get(row.name());
            if (was != null && translated(was) && (!row.match().equals(JsonValues.text(was.get("match")))
                                                   || !row.value().equals(JsonValues.text(was.get("value"))))) {
                confirmations.add("Change translated row '" + row.name() + "' (group '" + was.get("group") + "') from "
                                  + said(was) + " to " + row.said());
                needForms.add(row.name());
            }
        }
        for (final String name : remove) {
            final Map<String, Object> was = byName.get(name);
            if (translated(was) || placed(was)) {
                confirmations.add("Remove row '" + name + "'" + (translated(was)
                        ? " (translated by group '" + was.get("group") + "': its records are passed over once its "
                          + "group is built again)"
                        : " (placed in a pipeline)"));
                if (translated(was)) {
                    needForms.add(name);
                }
            }
        }
        if (!needForms.isEmpty() && !context.userQuestions().canAsk()) {
            throw new ToolRefusal("Changing or removing translated row(s) " + ToolText.list(needForms) + " is for "
                                  + "the user to confirm in a form, and this client can't show one. Leave them as "
                                  + "they are. Nothing was written.");
        }
        // Every row the call leaves out is kept, in its place (each after the row it followed, else first): only
        // remove= drops one (otherwise rows=[the group's two rows], given to record their System Names, would drop the
        // feed's other parked source types from the registry).
        final List<SourceTypeRows.Row> out = new ArrayList<>(given.stream()
                .filter(row -> !remove.contains(row.name()))
                .toList());
        String after = null;
        for (final Map<String, Object> was : previous) {
            final String name = JsonValues.text(was.get("name"));
            final boolean present = out.stream().anyMatch(row -> row.name().equals(name));
            if (!present && !remove.contains(name)) {
                final String follows = after;
                final int at = follows == null
                        ? 0
                        : out.stream().map(SourceTypeRows.Row::name).toList().indexOf(follows) + 1;
                out.add(at, SourceTypeRows.Row.of(was));
            }
            if (out.stream().anyMatch(row -> row.name().equals(name))) {
                after = name;
            }
        }
        return new Edits(out, confirmations);
    }

    // The user confirms the changes to translated or placed rows in a form (plain text), before anything is written.
    // Where no form can be shown, only a placed row not translated is removed (on the user's word, as remove= is
    // given): a translated row's change was refused before.
    private void confirm(final ToolCall call, final ToolCallContext context, final String feed, final Edits edits) {
        if (edits.confirmations().isEmpty() || !context.userQuestions().canAsk()) {
            return;
        }
        final Map<String, Object> details = new LinkedHashMap<>();
        details.put("feed", feed);
        details.put("changes", edits.confirmations());
        consent.require(call, context.formTitled("Source type registry"),
                Consent.Request.confirmation(ToolName.RECORD_SOURCE_TYPES.id(),
                "Change the source type registry of '"
                                                                          + feed + "'", details));
    }

    private static boolean translated(final Map<String, Object> row) {
        return row != null && SourceTypeRegistry.TRANSLATED.equals(row.get("status"));
    }

    private static boolean placed(final Map<String, Object> row) {
        return row != null && (row.get("group") != null || row.get("pipeline") != null);
    }

    // A registry row's match, as the user gives one: `= value`, `~ pattern` or `∈ item`.
    private static String said(final Map<String, Object> row) {
        return SourceTypeRows.Row.of(row).said();
    }

    /// The registry's rows with a row added for each value the survey saw that none matches, as
    /// [#withValuesSeen(List, Map)] adds them; for a combination, a row matching each part of the key exactly (named by
    /// its parts' values), never for a key with a part of no value (the (no value) row's).
    ///
    /// @param rows   The registry's rows, in order.
    /// @param values The records the survey saw with each value (a combination's keys).
    /// @param field  The source type field.
    /// @return The rows, those added after the registry's.
    static List<SourceTypeRows.Row> withValuesSeen(final List<SourceTypeRows.Row> rows,
                                                   final Map<String, Long> values,
                                                   final String field) {
        if (!SourceTypeReading.isCombination(field)) {
            return withValuesSeen(rows, values);
        }
        final List<SourceTypeRows.Row> out = new ArrayList<>(rows);
        final Set<String> names = new LinkedHashSet<>();
        rows.forEach(row -> names.add(row.name()));
        values.entrySet().stream()
                .sorted(Map.Entry.<String, Long>comparingByValue().reversed())
                .filter(entry -> SourceTypeRows.first(out, entry.getKey()).isEmpty())
                .forEach(entry -> SourceTypeRows.exactParts(entry.getKey()).ifPresent(parts -> out.add(
                        new SourceTypeRows.Row(SourceTypeRows.uniqueName(String.join(" ",
                                SourceTypeReading.keyParts(entry.getKey())), names), SourceTypeRows.TUPLE,
                                parts))));
        return out;
    }

    /// The registry's rows with a row added for each value the survey saw that none matches, commonest first: a value
    /// a row, or, where the registry's rows are a list's items, a row for the value's rarest item (over the values
    /// seen) that no row has, so the value is matched and no row added is one no value reaches.
    ///
    /// @param rows   The registry's rows, in order.
    /// @param values The records the survey saw with each value.
    /// @return The rows, those added after the registry's.
    static List<SourceTypeRows.Row> withValuesSeen(final List<SourceTypeRows.Row> rows,
                                                   final Map<String, Long> values) {
        final List<SourceTypeRows.Row> out = new ArrayList<>(rows);
        final Optional<SourceTypeRows.Row> listed = rows.stream()
                .filter(row -> SourceTypeRows.MEMBER.equals(row.match()))
                .findFirst();
        final Map<String, Long> itemRecords = new LinkedHashMap<>();
        listed.ifPresent(row -> values.forEach((value, records) -> SourceTypeRows.items(value,
                row.separatorOrDefault()).forEach(item -> itemRecords.merge(item, records, Long::sum))));
        values.entrySet().stream()
                .sorted(Map.Entry.<String, Long>comparingByValue().reversed())
                .forEach(entry -> {
                    if (SourceTypeRows.first(out, entry.getKey()).isPresent()) {
                        return;
                    }
                    final Optional<String> item = listed.flatMap(row -> SourceTypeRows.items(entry.getKey(),
                                    row.separatorOrDefault()).stream()
                            .filter(candidate -> out.stream().noneMatch(had -> had.name().equals(candidate)))
                            .min(Comparator.comparing((String candidate) -> itemRecords.getOrDefault(candidate, 0L))
                                    .thenComparing(Comparator.naturalOrder())));
                    out.add(item.isPresent()
                            ? new SourceTypeRows.Row(item.get(), SourceTypeRows.MEMBER, item.get(),
                            listed.get().separatorOrDefault())
                            : new SourceTypeRows.Row(entry.getKey(), SourceTypeRows.VALUE, entry.getKey()));
                });
        return out;
    }

    // The form's one short message, the rows proposed shown before it as a table (one short form text everywhere, its
    // detail always shown first).
    private String rowsShownFirst(final ToolCall call,
                                  final ToolCallContext context,
                                  final String feed,
                                  final String field,
                                  final SourceTypeRows.Proposal proposal,
                                  final String intro) {
        return ShownAgain.message(call, context, consent, rowsTable(feed, field, proposal), "a short form asks the "
                                                                                            + "user to confirm the "
                                                                                            + "source types proposed.",
                intro);
    }

    /// @param feed     The feed.
    /// @param field    The field whose values tell the source types apart.
    /// @param proposal The rows proposed.
    /// @return The rows proposed as a Markdown table, in the order they are tried: each source type, what it matches,
    /// its records and values.
    static String rowsTable(final String feed, final String field, final SourceTypeRows.Proposal proposal) {
        final StringBuilder sb = new StringBuilder("### Source types proposed for '" + field + "' in feed '" + feed
                                                   + "', in the order tried\n\n| # | Source type | Matches | "
                                                   + "Records | Values |\n|---|---|---|---|---|\n");
        int n = 1;
        for (final SourceTypeRows.Proposed row : proposal.rows()) {
            sb.append("| ").append(n++).append(" | ").append(cell(row.row().name())).append(" | ")
                    .append(cell(row.row().said())).append(" | ").append(row.records()).append(" | ")
                    .append(cell(String.join(", ", row.values().subList(0, Math.min(4, row.values().size())))
                                 + (row.values().size() > 4
                            ? ", +" + (row.values().size() - 4) + " more"
                            : ""))).append(" |\n");
        }
        return sb.toString().stripTrailing();
    }

    // A row as the user gave it: `name = value`, `name ~ ^pattern`, or `name ∈ item` (`name in item`); for a
    // combination, `name = part + part`, each part `value`, `~ ^pattern`, `∈ item` or `*`.
    private static SourceTypeRows.Row parseRow(final String given, final int parts) {
        return SourceTypeRows.parse(given, parts).orElseThrow(() -> new ToolRefusal("Row '" + given + "' is none "
                                                                                    + "of " + (parts > 1
                ? "'name = part + part' (a part each of the combination's " + parts + ", each 'value', '~ ^pattern', "
                  + "'" + SourceTypeRows.MEMBER_SIGN + " item' or '*')"
                : "'name = value', 'name ~ ^pattern' and 'name ∈ item' ('name in item')") + ", nor '"
                                                                                    + SourceTypeRows.NO_VALUE + "'."));
    }

    // A combination's rows: those proposed when the user confirmed it (the pair's, its next part's values collapsed to
    // * where they share their shapes), with a row matching each part exactly for a key seen they don't match;
    // a row a key where none were kept.
    private static List<SourceTypeRows.Row> combinationRows(final Map<String, Long> values,
                                                            final Map<String, Object> sources,
                                                            final String field) {
        final List<SourceTypeRows.Row> kept = JsonValues.maps(sources.get(SourceTypeProfiles.ROWS_PROPOSED))
                .stream()
                .map(SourceTypeRows.Row::of)
                .toList();
        if (kept.isEmpty()) {
            return SourceTypeRows.proposeKeys(values).stream().map(SourceTypeRows.Proposed::row).toList();
        }
        return withValuesSeen(kept, values, field);
    }

    // The records the survey read with no value: none at all, and for a combination, a part of none (the (no value)
    // row's, unless a row with * for that part takes them).
    private static long noValue(final String field, final long noValueRecords, final Map<String, Long> values) {
        long out = noValueRecords;
        if (SourceTypeReading.isCombination(field)) {
            out += values.entrySet().stream()
                    .filter(entry -> SourceTypeReading.keyParts(entry.getKey()).contains(""))
                    .mapToLong(Map.Entry::getValue)
                    .sum();
        }
        return out;
    }

    // Each row's profile: from the survey's counts, else the registry beside the feed's own (carried over).
    private static Map<String, Map<String, Object>> profiles(final Map<String, Object> sources,
                                                             final Map<String, Object> before,
                                                             final List<SourceTypeRows.Row> rows) {
        if (JsonValues.truthy(sources.get(SourceTypeProfiles.VALUES))) {
            return SourceTypeProfiles.summarise(sources, rows);
        }
        final Map<String, Map<String, Object>> out = new LinkedHashMap<>();
        final Map<String, Map<String, Object>> kept = new LinkedHashMap<>();
        JsonValues.maps(before.get("rows")).forEach(row -> kept.put(JsonValues.text(row.get("name")),
                JsonValues.mapOrEmpty(row.get("profile"))));
        rows.forEach(row -> out.put(row.name(), kept.getOrDefault(row.name(), Entries.of("records_read", 0,
                "rests_on", "not seen: no survey records read"))));
        return out;
    }

    // The registry's machine block, rows and statuses carried over from the one before (statuses of new rows are
    // decided below).
    private Map<String, Object> registry(final String build,
                                         final String feed,
                                         final String field,
                                         final Map<String, Object> sources,
                                         final Map<String, Object> before,
                                         final List<SourceTypeRows.Row> rows,
                                         final Map<String, Map<String, Object>> profiles) {
        final Map<String, Map<String, Object>> previous = new LinkedHashMap<>();
        JsonValues.maps(before.get("rows")).forEach(row -> previous.put(JsonValues.text(row.get("name")), row));
        final Map<String, Object> system = buildRecords.system(build).orElse(Map.of());
        final Map<String, Object> registry = new LinkedHashMap<>();
        registry.put("feed", feed);
        registry.put("field", field);
        registry.put("field_by", NullSafe.nonBlankStringElse(JsonValues.text(sources.get(SourceTypeProfiles.BY)),
                JsonValues.text(before.getOrDefault("field_by", "user"))));
        // The feed's Environment and System Name: the EventSource values the user gave this build (asked once, in the
        // draft's form) over an older registry's, which are kept where the build gave none (each source type's own
        // names are the group's, never the feed's).
        registry.put("environment", firstSet(system.get("environment"), before.get("environment"), null));
        registry.put("system_name", firstSet(system.get("system_name") instanceof final String single
                                             && !single.startsWith("{")
                ? single
                : null, before.get("system_name"), null));
        registry.put("updated", SurveyDoc.at(Instant.now()));
        if (before.get("modules") != null) {
            // The feed's helpers and common module, as its source type groups import them.
            registry.put("modules", before.get("modules"));
        }
        // The feed's shared indexing decisions and its groups' indexes, made by earlier builds.
        for (final String key : List.of(FeedIndexes.INDEXING, FeedIndexes.INDEXES)) {
            if (before.get(key) != null) {
                registry.put(key, before.get(key));
            }
        }
        final List<Map<String, Object>> out = new ArrayList<>();
        // The registry's first rows: none before, or only another field's (replaced).
        final boolean first = JsonValues.maps(before.get("rows")).isEmpty();
        final String now = SurveyDoc.at(Instant.now());
        for (final SourceTypeRows.Row row : rows) {
            final Map<String, Object> was = previous.getOrDefault(row.name(), Map.of());
            final Map<String, Object> entry = new LinkedHashMap<>();
            entry.put("name", row.name());
            entry.put("match", row.match());
            entry.put("value", row.value());
            if (SourceTypeRows.MEMBER.equals(row.match())) {
                entry.put("separator", row.separatorOrDefault());
            }
            entry.put("system_name", was.get("system_name"));
            entry.put("status", was.get("status"));
            entry.put("decided", was.get("decided"));
            if (was.isEmpty() && !first) {
                // Seen since the registry was made: for the user to place.
                decide(entry, SourceTypeRegistry.NEW, "survey", now, "seen after the registry was made");
            }
            entry.put("group", was.get("group"));
            // Where its group's XSLT is, the group's pipeline, where its Events go and what it looks up; and the
            // documented event types another group's search found under it (DocumentedTypes).
            for (final String key : List.of("group_xslt", "pipeline", "output_feed",
                    DocumentedTypes.REGISTRY_KEY)) {
                if (was.get(key) != null) {
                    entry.put(key, was.get(key));
                }
            }
            if (was.get("pipeline") instanceof final Map<?, ?> pipeline) {
                // Only what a group's pipeline is: its name, its uuid and whether it is a new version (an earlier
                // routing between pipelines, before each group had a pipeline of its own, is not kept).
                final Map<String, Object> kept = new LinkedHashMap<>(JsonValues.mapOrEmpty(pipeline));
                kept.keySet().retainAll(List.of("name", "uuid", "new_version"));
                entry.put("pipeline", kept);
            }
            if (was.get("references") != null) {
                entry.put("references", was.get("references"));
            }
            entry.put("profile", profiles.getOrDefault(row.name(), Map.of()));
            out.add(entry);
        }
        registry.put("rows", out);
        if (before.get("scope") != null) {
            registry.put("scope", before.get("scope"));
        }
        return registry;
    }

    // The scope the user chooses in a form: a yes for each source type offered (parked, new, or every one of a first
    // registry; none ticked to start) to put in the build's one source type group, and the group's name (the agent's
    // suggestion, kept or changed); the others are parked for a later build. Or as they said in the chat (scope=,
    // group=, reason=). An existing group's name, in any case, is that group's.
    private Optional<Scope> scope(final ToolCall call,
                                  final ToolCallContext context,
                                  final String feed,
                                  final Map<String, Object> registry,
                                  final Map<String, Map<String, Object>> profiles,
                                  final String table) {
        final List<Map<String, Object>> offered = offered(registry);
        final List<String> names = offered.stream().map(row -> JsonValues.text(row.get("name"))).toList();
        final List<String> given = stringListArg(call, SCOPE_ARG);
        final String suggested = NullSafe.string(stringArg(call, GROUP_ARG)).strip();
        final List<String> groups = registryGroups(registry);
        if (names.isEmpty()) {
            return Optional.of(nothingOffered(call, registry, suggested, groups));
        }
        // The user's answer said in the chat: where no form can be shown, or the scope form couldn't be.
        final boolean chatAnswer = consent.takesChatAnswer(context, ToolName.RECORD_SOURCE_TYPES.id(), SCOPE_QUESTION);
        if (given.isEmpty() && emptyScopeGiven(call) && chatAnswer) {
            // Without forms, scope=[] with an existing group's name is the user's "change that group alone", as no
            // source type ticked in the form is.
            if (suggested.isEmpty()) {
                throw new ToolRefusal("Give " + GROUP_ARG + ": an empty " + SCOPE_ARG + " changes an existing source "
                                      + "type group alone, and names it" + groupsSaid(groups)
                                      + ". Nothing was written.");
            }
            final String group = groupNamed(groups, suggested);
            if (!groups.contains(group)) {
                throw new ToolRefusal("An empty " + SCOPE_ARG + " changes an existing source type group alone, and '"
                                      + group + "' is a new one: a new group needs one or more source types. Ask "
                                      + "the user which go in it" + groupsSaid(groups) + ". Nothing was written.");
            }
            return Optional.of(new Scope(List.of(), NullSafe.string(stringArg(call, REASON_ARG)).strip(), group,
                    false));
        }
        // scope is the user's answer said in the chat, only where no form can be shown, or the scope form couldn't
        // be (e.g. 65 source types, the form too large, where the scope given as the user said would otherwise be
        // refused for ever): where one can, the form asks the user, whatever scope the agent gives (otherwise the agent
        // can pass scope=["OneDrive"] with forms available and the user is never asked which source types go in the
        // group).
        if (!given.isEmpty() && chatAnswer) {
            if (suggested.isEmpty()) {
                throw new ToolRefusal("Give " + GROUP_ARG + ": the name the user gave this build's source type group "
                                      + "(a build makes one group, its source types the scope's)"
                                      + groupsSaid(groups) + ". Nothing was written.");
            }
            final List<String> chosen = new ArrayList<>();
            for (final String name : given) {
                chosen.add(names.stream().filter(offer -> offer.equalsIgnoreCase(name.strip())).findFirst()
                        .orElseThrow(() -> new ToolRefusal("'" + name + "' is none of the source types offered: "
                                                           + names)));
            }
            return Optional.of(new Scope(List.copyOf(new LinkedHashSet<>(chosen)), NullSafe.string(stringArg(call,
                    REASON_ARG)).strip(), groupNamed(groups, suggested), false));
        }
        if (context.userQuestions().canAsk() && suggested.isEmpty() && !names.isEmpty()) {
            throw new ToolRefusal("Give " + GROUP_ARG + ": a name you suggest for this build's source type group "
                                  + "(e.g. for the kind of system its source types are), which the user keeps or "
                                  + "changes in the form" + groupsSaid(groups) + ". Nothing was asked.");
        }
        if (table != null) {
            // The source types' table right above the form, in this call (one stop over /mcp).
            final Optional<Map<String, Object>> showing = ShownAgain.showFirst(call,
                    context.formTitled("Source types"), consent, null, null, null, table, context.startedMs(),
                    "a short form asks the user which source types go in this build's source type group.");
            if (showing.isPresent()) {
                throw ShownAgain.stop(context, showing.get());
            }
        }
        // One list to tick, however many source types (a yes/no field each would be too many for a form, 65, say);
        // none ticked to start: the user chooses.
        final Map<String, String> options = new LinkedHashMap<>();
        for (final String name : names) {
            final Map<String, Object> profile = profiles.getOrDefault(name, Map.of());
            options.put(name, "about " + JsonValues.text(profile.getOrDefault("share_percent", 0)) + "% of the "
                              + "records read; " + formatsSaid(profile));
        }
        final Optional<Consent.Picked> answers = consent.pick(call, context.formTitled("Source type group"),
                ToolName.RECORD_SOURCE_TYPES.id(),
                scopeIntro(feed, groups),
                SCOPE_QUESTION, options, GROUP_QUESTION, suggested, FormPlaceholders.of(suggested,
                        "the source type group's name"));
        if (answers.isEmpty()) {
            return Optional.empty();
        }
        final String named = NullSafe.nonBlankStringElse(answers.get().text(), suggested).strip();
        return Optional.of(new Scope(answers.get().chosen(), "", groupNamed(groups, named), true));
    }

    // The scope where every source type is translated or dropped already: no form has anything to offer, so a call
    // naming an existing group changes that group as it says (a drop, a reason), with no source type added; scope may
    // name only that group's own source types (otherwise a call dropping a source type of a group translating every row
    // is told, again and again, to ask the user in the chat, though no form is ever to be shown).
    private Scope nothingOffered(final ToolCall call,
                                 final Map<String, Object> registry,
                                 final String suggested,
                                 final List<String> groups) {
        if (suggested.isEmpty()) {
            throw new ToolRefusal("Give " + GROUP_ARG + ": every source type of the registry is translated or "
                                  + "dropped already, so none is left to offer, and a call changes an existing "
                                  + "group" + groupsSaid(groups) + ". Nothing was written.");
        }
        final String group = groupNamed(groups, suggested);
        if (!groups.contains(group)) {
            throw new ToolRefusal("Every source type of the registry is translated or dropped already: none is left "
                                  + "for a new group '" + group + "'. Name an existing group to change it"
                                  + groupsSaid(groups) + ". Nothing was written.");
        }
        final List<String> own = groupRows(registry, group);
        for (final String name : stringListArg(call, SCOPE_ARG)) {
            if (own.stream().noneMatch(type -> type.equalsIgnoreCase(name.strip()))) {
                throw new ToolRefusal("'" + name + "' is none of group '" + group + "''s source types " + own
                                      + ", and every source type of the registry is translated or dropped already: "
                                      + "none is left to add. Nothing was written.");
            }
        }
        return new Scope(List.of(), NullSafe.string(stringArg(call, REASON_ARG)).strip(), group, false);
    }

    // True when the call gives scope as an empty list: an answer (no source type added), not a scope left out.
    private static boolean emptyScopeGiven(final ToolCall call) {
        return argsMap(call).get(SCOPE_ARG) instanceof final List<?> list && list.isEmpty();
    }

    // The scope form's message, in plain text.
    private static String scopeIntro(final String feed, final List<String> groups) {
        return "Which of feed '" + feed + "''s source types go in this build's source type group? A build makes one "
               + "group, translated by one pipeline. Each source type is profiled in the table shown in the chat. "
               + "Those you leave out are parked for a later build." + (groups.isEmpty()
                ? ""
                : " Naming an existing group (" + String.join(", ", groups) + ") adds them to it, or, none "
                  + "ticked, changes it alone.");
    }

    // The registry's source type groups, by name, in the order its rows name them.
    private static List<String> registryGroups(final Map<String, Object> registry) {
        return List.copyOf(JsonValues.maps(registry.get("rows")).stream()
                .map(row -> JsonValues.text(row.get("group")))
                .filter(group -> !group.isBlank())
                .collect(Collectors.toCollection(LinkedHashSet::new)));
    }

    // Where the scope form can be asked but the call gave no group name to suggest in it: nothing asked, the rows as
    // confirmed given back, so that the call made again with a name shows the table right above the form.
    private static Map<String, Object> groupNeeded(final String feed,
                                                   final String field,
                                                   final List<SourceTypeRows.Row> rows,
                                                   final List<String> rare,
                                                   final Map<String, Object> registry,
                                                   final Map<String, Object> before) {
        final Map<String, Object> result = new LinkedHashMap<>();
        result.put("status", NEEDS_GROUP);
        result.put("feed", feed);
        result.put("field", field);
        result.put("offered", offered(registry).stream().map(row -> JsonValues.text(row.get("name"))).toList());
        if (!rare.isEmpty()) {
            result.put("rare_source_types", rare);
        }
        result.put(ROWS_ARG, rows.stream().map(SourceTypeReadings::written).toList());
        result.put("hint", "Nothing was asked. Call " + ToolName.RECORD_SOURCE_TYPES.id() + " again with these "
                           + ROWS_ARG + " and " + GROUP_ARG + "=<a name you suggest for the group> (e.g. for the "
                           + "kind of system its source types are): the source types' table is shown to the user "
                           + "right above a form where they choose which go in this build's one source type group "
                           + "(one pipeline; any number of them) and keep or change its name; the rest are parked "
                           + "for later builds. That form (a checkbox list) is the only ask: don't ask them "
                           + "yourself." + groupsSaid(registryGroups(before)));
        return result;
    }

    // The source types seen in very few records or streams of the sample, easily missed.
    private static List<String> rare(final List<SourceTypeRows.Row> rows,
                                     final Map<String, Map<String, Object>> profiles) {
        return rows.stream()
                .map(SourceTypeRows.Row::name)
                .filter(name -> Boolean.TRUE.equals(profiles.getOrDefault(name, Map.of()).get("rare")))
                .toList();
    }

    // The table shown right above the scope form, the rare source types pointed out under it.
    private static String tableShown(final String table, final List<String> rare) {
        return rare.isEmpty()
                ? table
                : table + "\n\nRare source types (seen in very few records or streams of the sample, easily missed): "
                  + String.join(", ", rare) + ".";
    }

    // The registry's groups, said for a refusal or a hint: empty when it has none.
    private static String groupsSaid(final List<String> groups) {
        return groups.isEmpty()
                ? ""
                : "; the feed's groups are " + ToolText.list(groups) + ", and naming one adds the source types to it";
    }

    // The group's name: an existing group's own where it names one (any case), else as given.
    private static String groupNamed(final List<String> groups, final String name) {
        if (NullSafe.isBlankString(name)) {
            throw new ToolRefusal("The source type group has no name: ask the user what to call it, and call "
                    + ToolName.RECORD_SOURCE_TYPES.id()
                                  + " again with " + GROUP_ARG + ". Nothing was written.");
        }
        SourceTypeGroups.refuseReservedGroup(name);
        return groups.stream().filter(group -> group.equalsIgnoreCase(name.strip())).findFirst()
                .orElse(name.strip());
    }

    // The registry's source types a group translates already, in order: none for a new group.
    private static List<String> groupRows(final Map<String, Object> registry, final String group) {
        return JsonValues.maps(registry.get("rows")).stream()
                .filter(row -> group.equals(JsonValues.text(row.get("group"))) && translated(row))
                .map(row -> JsonValues.text(row.get("name")))
                .toList();
    }

    // A row of the group placed in a pipeline: the group exists, and the source types added to it join it there.
    private static Optional<Map<String, Object>> placedRow(final Map<String, Object> registry, final String group) {
        return JsonValues.maps(registry.get("rows")).stream()
                .filter(row -> group.equals(JsonValues.text(row.get("group"))) && placed(row))
                .findFirst();
    }

    // The rows offered for the scope: those not yet translated or dropped.
    private static List<Map<String, Object>> offered(final Map<String, Object> registry) {
        return JsonValues.maps(registry.get("rows")).stream()
                .filter(row -> !SourceTypeRegistry.TRANSLATED.equals(row.get("status"))
                               && !SourceTypeRegistry.DROPPED.equals(row.get("status")))
                .toList();
    }

    // The scope's statuses: every source type offered is parked (none is translated until its source type group
    // handles it); those in the scope say so, the rest carry the user's reason.
    private static void applyScope(final Map<String, Object> registry,
                                   final String build,
                                   final Scope scope,
                                   final String now) {
        final Set<String> chosen = new LinkedHashSet<>(scope.chosen());
        for (final Map<String, Object> row : offered(registry)) {
            final String name = JsonValues.text(row.get("name"));
            decide(row, SourceTypeRegistry.PARKED, "user", now, chosen.contains(name)
                    ? inScope(build, scope.group())
                    : scope.reason().isBlank()
                            ? "left for a later build"
                            : scope.reason());
        }
    }

    // Source types never to be translated, on the user's word only, with their reason: those the call drops, less
    // any the user ticked in the scope form.
    private void applyDropped(final ToolCall call,
                              final List<String> dropped,
                              final Map<String, Object> registry,
                              final String now) {
        if (dropped.isEmpty()) {
            return;
        }
        final String reason = NullSafe.string(stringArg(call, DROP_REASON_ARG)).strip();
        if (reason.isEmpty()) {
            throw new ToolRefusal("Give " + DROP_REASON_ARG + ": why, in the user's words, " + dropped + " are never "
                                  + "to be translated. Nothing was written.");
        }
        final List<Map<String, Object>> rows = JsonValues.maps(registry.get("rows"));
        for (final String name : dropped) {
            final Map<String, Object> row = rows.stream()
                    .filter(found -> JsonValues.text(found.get("name")).equalsIgnoreCase(name.strip()))
                    .findFirst()
                    .orElseThrow(() -> new ToolRefusal("'" + name + "' is no source type of the registry. Nothing "
                                                       + "was written."));
            decide(row, SourceTypeRegistry.DROPPED, "user", now, reason);
        }
    }

    private static void decide(final Map<String, Object> row,
                               final String status,
                               final String by,
                               final String at,
                               final String reason) {
        row.put("status", status);
        row.put("decided", Entries.of("by", by, "at", at, "reason", reason));
    }

    /// Each source type's earlier decision as the table's Status column says it: in
    /// the group that holds it (its own, else the registry's scope's), parked, dropped with the reason, or new since
    /// the last build.
    ///
    /// @param before The registry as it was before this call.
    /// @return Each source type's status by name; none for a source type with no decision.
    static Map<String, String> statuses(final Map<String, Object> before) {
        final Map<String, Object> scope = JsonValues.mapOrEmpty(before.get(SourceTypeProfiles.SCOPE));
        final String scopeGroup = JsonValues.text(scope.get(SCOPE_GROUP));
        final Set<String> inScope = new HashSet<>(JsonValues.listOrEmpty(scope.get(SourceTypeScope.SOURCE_TYPES))
                .stream().map(String::valueOf).toList());
        final Map<String, String> out = new LinkedHashMap<>();
        for (final Map<String, Object> row : JsonValues.maps(before.get("rows"))) {
            final String name = JsonValues.text(row.get("name"));
            final String status = JsonValues.text(row.get("status"));
            final String group = JsonValues.text(row.get("group"));
            final String said;
            if (!group.isBlank()) {
                said = "in group '" + group + "'";
            } else if (!scopeGroup.isBlank() && inScope.contains(name)
                       && !SourceTypeRegistry.DROPPED.equals(status)) {
                said = "in group '" + scopeGroup + "'";
            } else if (SourceTypeRegistry.DROPPED.equals(status)) {
                final String reason = JsonValues.text(JsonValues.mapOrEmpty(row.get("decided")).get("reason"));
                said = reason.isBlank()
                        ? status
                        : status + ": " + reason;
            } else if (SourceTypeRegistry.NEW.equals(status)) {
                said = "new since the last build";
            } else {
                said = status;
            }
            if (!said.isBlank()) {
                out.put(name, said);
            }
        }
        return out;
    }

    /// The profiles as a table for the chat: a row a source type, sorted by suggested category then size. The Status
    /// column is left out where no source type has an earlier decision (a feed's first build), and the Formats column
    /// where every row's would say the same, said once under the heading instead.
    ///
    /// @param feed     The feed.
    /// @param field    The source type field.
    /// @param rows     The registry's rows.
    /// @param profiles Each source type's profile, by name.
    /// @param statuses Each source type's earlier decision, by name ([#statuses]).
    /// @return The table, in Markdown.
    static String table(final String feed,
                        final String field,
                        final List<SourceTypeRows.Row> rows,
                        final Map<String, Map<String, Object>> profiles,
                        final Map<String, String> statuses) {
        final List<SourceTypeRows.Row> sorted = new ArrayList<>(rows);
        sorted.sort(Comparator.comparing((SourceTypeRows.Row row) -> JsonValues.text(profiles.getOrDefault(row.name(),
                        Map.of()).getOrDefault("suggested_category", "~")))
                .thenComparing(row -> -number(profiles.getOrDefault(row.name(), Map.of()).get("records_read"))));
        final boolean withStatus = sorted.stream().anyMatch(row -> statuses.containsKey(row.name()));
        final Set<String> formats = sorted.stream()
                .map(row -> formatsSaid(profiles.getOrDefault(row.name(), Map.of())))
                .collect(Collectors.toCollection(LinkedHashSet::new));
        final String sameFormat = formats.size() == 1 && !formats.iterator().next().isBlank()
                ? formats.iterator().next()
                : null;
        final List<String> heads = new ArrayList<>(List.of("Source type", "Match", "Records"));
        if (sameFormat == null) {
            heads.add("Formats");
        }
        heads.addAll(List.of("Top kinds", "Signals", "Suggested"));
        if (withStatus) {
            heads.add("Status");
        }
        final List<String> lines = new ArrayList<>(List.of("## Source types of '" + feed + "' (by " + field + ")", ""));
        if (sameFormat != null) {
            lines.addAll(List.of("Records: " + sameFormat + ".", ""));
        }
        lines.add("| " + String.join(" | ", heads) + " |");
        lines.add("|" + " --- |".repeat(heads.size()));
        for (final SourceTypeRows.Row row : sorted) {
            final Map<String, Object> profile = profiles.getOrDefault(row.name(), Map.of());
            final long read = number(profile.get("records_read"));
            final List<String> kinds = JsonValues.maps(profile.get("top_kinds")).stream()
                    .limit(3)
                    .map(kind -> JsonValues.text(kind.get("kind")) + " " + JsonValues.text(kind.get("records")))
                    .toList();
            final List<String> signals = JsonValues.maps(profile.get("signals")).stream()
                    .map(signal -> JsonValues.text(signal.get("signal")) + " " + JsonValues.text(signal.get(
                            "share_percent")) + "%")
                    .toList();
            final List<String> cells = new ArrayList<>(List.of(cell(row.name()), cell(row.said()), cell(read == 0
                    ? JsonValues.text(profile.getOrDefault("rests_on", "not seen"))
                    : Boolean.TRUE.equals(profile.get("census"))
                            ? censusSaid(profile, read)
                            : "about " + JsonValues.text(profile.get("share_percent")) + "% (" + read + " read"
                              + (read < SourceTypeProfiles.FEW_RECORDS
                            ? "; from only " + read + " records"
                            : "") + ")")));
            if (sameFormat == null) {
                cells.add(cell(formatsSaid(profile)));
            }
            cells.addAll(List.of(cell(String.join(", ", kinds)), cell(String.join(", ", signals)),
                    cell(suggestedSaid(profile))));
            if (withStatus) {
                cells.add(cell(statuses.getOrDefault(row.name(), "-")));
            }
            lines.add("| " + String.join(" | ", cells) + " |");
        }
        return String.join("\n", lines);
    }

    // A source type's suggested category as the table says it, with what its profile rests on where the census counted
    // the sample (profiled before the group from a few of its records).
    private static String suggestedSaid(final Map<String, Object> profile) {
        final Object basis = profile.get(SourceTypeCensus.PROFILE_BASIS);
        if (profile.get("suggested_category") == null) {
            return basis == null
                    ? "-"
                    : "- (" + basis + ")";
        }
        return profile.get("suggested_category") + " (" + profile.get("confidence") + (basis == null
                ? ""
                : "; " + basis) + ")";
    }

    // The census's values past the most profiled before the group, said under the table; empty for none.
    private static String notProfiledSaid(final Map<String, Object> census) {
        final long more = census.get(SourceTypeCensus.NOT_PROFILED) instanceof final Number number
                ? number.longValue()
                : 0;
        return more == 0
                ? ""
                : "\n\nNot profiled: " + more + " more value(s), past the most profiled before the group is "
                  + "chosen (ai.sampling.censusProfiledValues); the group's survey profiles its own.";
    }

    // A source type's records as the census of the build's sample counted them, flagged where rare.
    private static String censusSaid(final Map<String, Object> profile, final long records) {
        return "about " + JsonValues.text(profile.get("share_percent")) + "% (" + records + " in "
               + number(profile.get("streams_seen")) + " stream(s) of the sample" + (Boolean.TRUE.equals(
                profile.get("rare"))
                ? "; RARE"
                : "") + ")";
    }

    // The values the census counted, with any the survey's own counts hold that it didn't (a source type found
    // outside the sample, find=); the survey's counts alone where there is no census.
    private static Map<String, Long> censusValues(final Map<String, Object> census, final Map<String, Long> counted) {
        if (census.isEmpty()) {
            return counted;
        }
        final Map<String, Long> out = new LinkedHashMap<>(SourceTypeCensus.valueCounts(census));
        counted.forEach(out::putIfAbsent);
        return out;
    }

    // A source type's formats as the table and the form say them: its records' own format (a format per source type),
    // then its messages' where they have a message field, e.g. `JSON lines; message: syslog` ("no message field" alone
    // says nothing of the records' format).
    private static String formatsSaid(final Map<String, Object> profile) {
        final List<String> held = JsonValues.mapOrEmpty(profile.get("formats")).keySet().stream()
                .map(String::valueOf)
                .filter(format -> !SourceTypeFields.NO_MESSAGE.equals(format))
                .toList();
        final Object recordFormat = profile.get(SourceTypeProfiles.RECORD_FORMAT) != null
                ? profile.get(SourceTypeProfiles.RECORD_FORMAT)
                : profile.get(SourceTypeProfiles.ENVELOPE);
        if (!(recordFormat instanceof final String format) || format.isBlank()) {
            // A profile carried over from an older registry, with no record format: its messages' formats as read.
            return String.join(", ", JsonValues.mapOrEmpty(profile.get("formats")).keySet());
        }
        return formatSaid(format) + (held.isEmpty()
                ? ""
                : "; message: " + String.join(", ", held));
    }

    // A record format as the user reads it, its acronyms in capitals, e.g. `JSON lines`, `syslog RFC5424`.
    private static String formatSaid(final String format) {
        final List<String> words = new ArrayList<>();
        for (final String word : format.split(" ")) {
            words.add(switch (word) {
                case "json", "xml", "cef", "leef", "cri" -> word.toUpperCase(Locale.ROOT);
                default -> word.startsWith("rfc")
                        ? word.toUpperCase(Locale.ROOT)
                        : word;
            });
        }
        final String said = String.join(" ", words);
        return Character.toUpperCase(said.charAt(0)) + said.substring(1);
    }

    /// @param groupTypes The source types of a group.
    /// @param profiles   Each source type's profile.
    /// @return A warning where one pipeline can't parse the group's source types' envelopes together: some written
    /// a record a line (delimited, text, syslog, key=value, one-line JSON or XML), which one Data Splitter reads,
    /// and some in a multi-line structured envelope (a JSON array or wrapping object, an XML document, XML written
    /// over several lines), which needs a parser of its own; or two such structured envelopes. Empty where all are
    /// lines (structured events in a mixed feed are one a line), they share one
    /// envelope, or none is told.
    static Optional<String> mixedEnvelopes(final List<String> groupTypes,
                                           final Map<String, Map<String, Object>> profiles) {
        final Map<String, List<String>> lines = new LinkedHashMap<>();
        final Map<String, List<String>> structured = new LinkedHashMap<>();
        for (final String name : groupTypes) {
            final Map<String, Object> profile = profiles.getOrDefault(name, Map.of());
            if (profile.get(SourceTypeProfiles.ENVELOPE) instanceof final String envelope) {
                final boolean multiLine = Boolean.TRUE.equals(profile.get(SourceTypeProfiles.ENVELOPE_MULTI_LINE));
                if (MULTI_LINE_STRUCTURED.contains(envelope)) {
                    structured.computeIfAbsent(envelope, k -> new ArrayList<>()).add(name);
                } else if (multiLine && SampleProfiler.XML_FRAGMENTS.equals(envelope)) {
                    structured.computeIfAbsent(envelope + " over several lines", k -> new ArrayList<>()).add(name);
                } else {
                    lines.computeIfAbsent(envelope, k -> new ArrayList<>()).add(name);
                }
            }
        }
        if (structured.isEmpty() || (lines.isEmpty() && structured.size() < 2)) {
            return Optional.empty();
        }
        final List<String> said = new ArrayList<>();
        lines.forEach((envelope, names) -> said.add(names + " in " + envelope));
        structured.forEach((envelope, names) -> said.add(names + " in " + envelope));
        return Optional.of("The group's source types are written in envelopes one pipeline can't parse together ("
                           + String.join("; ", said) + "). Records a line of any format (delimited, text, syslog, "
                           + "key=value, one-line JSON or XML) share a group's Data Splitter; a JSON array, "
                           + "pretty-printed JSON or an XML document needs a parser of its own, and a pipeline's "
                           + "parser is fixed. Make them separate groups (call " + ToolName.RECORD_SOURCE_TYPES.id()
                           + " again with " + SCOPE_ARG
                           + " naming those of one kind); where a stream holds both kinds, the feed must be split "
                           + "first: by stream (a processor filter on stream metadata) or upstream into separate "
                           + "feeds.");
    }

    private static Map<String, Object> written(final String feed,
                                               final String field,
                                               final Map<String, Object> registry,
                                               final SurveyRecord written,
                                               final String table) {
        final Map<String, Object> result = new LinkedHashMap<>();
        result.put("feed", feed);
        result.put("field", field);
        result.put("registry", Entries.of("type", "Documentation", "uuid", written.uuid(), "name",
                written.name()));
        result.put("rows", JsonValues.maps(registry.get("rows")).stream()
                // As the table and the registry say it: a list-member row by its item (∈), not as a value (=).
                .map(row -> Entries.of("name", row.get("name"), "match", said(row), "status", row.get("status"),
                        "reason",
                        JsonValues.mapOrEmpty(row.get("decided")).get("reason"), "records_read",
                        JsonValues.mapOrEmpty(row.get("profile")).get("records_read"), "share_percent",
                        JsonValues.mapOrEmpty(row.get("profile")).get("share_percent"), "suggested_category",
                        JsonValues.mapOrEmpty(row.get("profile")).get("suggested_category"), "confidence",
                        JsonValues.mapOrEmpty(row.get("profile")).get("confidence")))
                .toList());
        result.put("table", table);
        return result;
    }

    private static String cell(final Object value) {
        return JsonValues.text(value).replace("|", "\\|").replace("\n", " ");
    }

    private static Object firstSet(final Object... values) {
        for (final Object value : values) {
            if (value != null && !JsonValues.text(value).isBlank()) {
                return JsonValues.text(value);
            }
        }
        return null;
    }

    private static long number(final Object value) {
        return value instanceof final Number n
                ? n.longValue()
                : 0L;
    }


    // --------------------------------------------------------------------------------


    /// The rows, or a result to return at once (the user is to be asked in the chat).
    ///
    /// @param rows  The rows, in order.
    /// @param early The result, or null.
    private record Rows(List<SourceTypeRows.Row> rows, Map<String, Object> early) {

    }

    /// The rows as they will be, and what of the registry's translated or placed rows the user is to confirm.
    ///
    /// @param rows          The rows, in order.
    /// @param confirmations Each change or removal to confirm, said for the user.
    private record Edits(List<SourceTypeRows.Row> rows, List<String> confirmations) {

    }

    /// The scope the user chose.
    ///
    /// @param chosen   The source types of the build's source type group.
    /// @param reason   Why the others wait, in their words.
    /// @param group    The group's name: an existing group's adds the source types to it.
    /// @param fromForm True if the user chose it in the form, false if the agent gave it as they said in the chat.
    private record Scope(List<String> chosen, String reason, String group, boolean fromForm) {

    }

    /// What a call kept to the recorded scope writes to.
    ///
    /// @param build     The build.
    /// @param feed      The surveyed feed.
    /// @param field     The source type field.
    /// @param existing  The registry found, or null.
    /// @param surveyDoc The build's survey doc, if any.
    /// @param survey    Its state, or null.
    /// @param sources   Its source types state (empty when none).
    private record Recorded(String build,
                            String feed,
                            String field,
                            SourceTypeRegistries.Found existing,
                            Optional<SurveyRecord> surveyDoc,
                            Map<String, Object> survey,
                            Map<String, Object> sources) {

    }

    // Maps in the order given, nulls kept (Map.of refuses them).
    private static final class Entries {

        private Entries() {
        }

        private static Map<String, Object> of(final Object... keysAndValues) {
            final Map<String, Object> map = new LinkedHashMap<>();
            for (int i = 0; i < keysAndValues.length; i += 2) {
                map.put((String) keysAndValues[i], keysAndValues[i + 1]);
            }
            return map;
        }
    }
}
