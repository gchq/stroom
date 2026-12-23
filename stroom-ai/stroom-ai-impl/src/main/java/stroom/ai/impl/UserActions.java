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

package stroom.ai.impl;

import stroom.ai.api.ElasticIndexPresence;
import stroom.ai.api.ElasticIndexPresence.Presence;
import stroom.ai.api.ElasticIndexPresence.State;
import stroom.ai.impl.UserActionRecord.Status;
import stroom.ai.impl.extraction.ExtractionField;
import stroom.ai.impl.extraction.ExtractionPlan;
import stroom.ai.impl.tools.ChatToolCallContexts;
import stroom.ai.impl.tools.indexing.IndexingHelpers;
import stroom.ai.impl.tools.instructions.AgentInstructions;
import stroom.ai.impl.tools.skills.SkillDoc;
import stroom.ai.impl.tools.time.ToolTimeZone;
import stroom.ai.impl.tools.timeline.TimelineDashboardPlan;
import stroom.ai.impl.vis.VisualisationPlan;
import stroom.dashboard.shared.DashboardDoc;
import stroom.dictionary.shared.DictionaryDoc;
import stroom.docref.DocRef;
import stroom.explorer.shared.ExplorerConstants;
import stroom.pipeline.shared.PipelineDoc;
import stroom.processor.shared.ProcessorFilter;
import stroom.processor.shared.QueryData;
import stroom.query.shared.QueryDoc;
import stroom.search.elastic.shared.ElasticClusterDoc;
import stroom.util.json.JsonUtil;
import stroom.util.logging.LambdaLogger;
import stroom.util.logging.LambdaLoggerFactory;
import stroom.util.logging.LogUtil;
import stroom.util.shared.NullSafe;
import stroom.visualisation.shared.VisualisationDoc;

import jakarta.inject.Inject;

import java.time.Duration;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/// Checks the steps that an MCP tool's result says are the user's (its `structuredContent.user_actions`), or that
/// one of Stroom's own tools offers (e.g. propose_query's create_query), so they can be offered as buttons.
///
/// Tool results carry data from Stroom, so their text may have been written to mislead. So:
///
/// - only the actions named here are kept, each with typed arguments; any other entry is dropped. Those that
///   create documents or change editors (e.g. create_query, create_dashboard, apply_code_change and
///   apply_documentation_change) are only kept when one of Stroom's own tools offers them;
/// - each button's text is written by Stroom, from its own state, never from the server's `summary`;
/// - a filter must exist, be on the pipeline named, and be disabled (to enable it) or enabled (to disable it);
/// - an Elasticsearch request is only shown if it is one of four simple requests (a template committed or removed,
///   one index or data stream dropped), and Stroom never runs it. Another server's must also name an index of the
///   pipelines in the result (the one it gives as its `doc`, or another action's); one of Stroom's own tools is
///   shown with its `summary`, Stroom's text. One that isn't shown is left out, and logged, as the model has the
///   request in the result's text to give the user.
///
/// The model can neither make nor click a button: only the user's click does anything, and it is checked
/// again then.
///
/// A card's actions are kept in the order they are to be taken ([#inStepOrder(List)]): each after the card's
/// actions it says come first. A button is only usable once those are done ([#stepsNotDone(UserActionRecord, List)]);
/// an Elasticsearch request's Done says it was run, a drop's only once the cluster it is for no longer has the name.
public class UserActions {

    private static final LambdaLogger LOGGER = LambdaLoggerFactory.getLogger(UserActions.class);

    public static final String ENABLE_PROCESSOR_FILTER = "enable_processor_filter";
    public static final String DISABLE_PROCESSOR_FILTER = "disable_processor_filter";
    public static final String OPEN_DOCUMENT = "open_document";
    public static final String ELASTICSEARCH_REQUEST = "elasticsearch_request";
    /// The key on one of Stroom's own Elasticsearch requests marking it only to copy: shown with no button.
    public static final String COPY_ONLY = "copy_only";
    /// What the card says of a request only to copy, in place of its button.
    public static final String COPIED_BY_ADMIN = "For the cluster admin to copy.";
    /// What the card says of a step to enable a filter that was enabled by hand in Stroom.
    public static final String ALREADY_ENABLED = "Already enabled in Stroom.";
    /// What the card says of a step to disable a filter that was disabled by hand in Stroom.
    public static final String ALREADY_DISABLED = "Already disabled in Stroom.";
    /// Opens Stroom's New Query dialog with a suggested name; once created, the query is given the StroomQL.
    public static final String CREATE_QUERY = "create_query";
    /// Opens a review of a code change the agent proposed for a stepping element, which the user can apply to the
    /// element's editor (unsaved) and undo.
    public static final String APPLY_CODE_CHANGE = "apply_code_change";
    /// A revised query the agent proposed (only from Stroom's own propose_query_change tool) for the user's open
    /// Query, which the button puts in its editor (unsaved) and can undo.
    public static final String APPLY_QUERY_CHANGE = "apply_query_change";
    /// A change to a dashboard table that the agent proposed (only from Stroom's own propose_dashboard_change tool),
    /// which the button applies to the open dashboard, unsaved.
    public static final String APPLY_DASHBOARD_CHANGE = "apply_dashboard_change";
    /// In an apply_dashboard_change, the charts Stroom AI generated whose Visualisations are given the settings
    /// added to Stroom since they were generated, as the change is applied, by UUID: a list of objects with `uuid`.
    public static final String UPDATE_CHARTS = "update_charts";
    /// Opens a review of a change to a document's Documentation tab that the agent proposed (only from Stroom's own
    /// propose_documentation_change tool), which the user can apply to the tab's editor (unsaved) and undo.
    public static final String APPLY_DOCUMENTATION_CHANGE = "apply_documentation_change";
    /// Opens a review of a standing instructions doc (an AGENTS doc) the agent proposed for a folder that has none
    /// (only from Stroom's own propose_instructions tool), or of a skills doc (a SKILLS doc, from propose_skill,
    /// with `name` SKILLS); applying it creates the doc in the folder and saves it, as the user, who needs Create
    /// there. The record's `name` is the doc's name.
    public static final String CREATE_INSTRUCTIONS = "create_instructions";
    /// Opens Stroom's New Dashboard dialog with a suggested name; once created, the dashboard is given a query, a
    /// table and optionally a data preview, built from the StroomQL (only from Stroom's own propose_dashboard tool).
    public static final String CREATE_DASHBOARD = "create_dashboard";
    /// Opens Stroom's New Visualisation dialog with a suggested name in the dashboard's (or query's) folder; once
    /// created, the Visualisation is given a chart the agent planned, drawn with ECharts, and is added to the
    /// dashboard (or the query's `show` clause), unsaved (only from Stroom's own propose_visualisation tool).
    public static final String CREATE_VISUALISATION = "create_visualisation";
    /// Writes a search extraction the agent proposed for a dashboard table (an XSLT and a pipeline), with the name
    /// and folder the user chooses in Stroom's New dialog, as the button prepared it, and sets the table up to use
    /// it, unsaved (only from Stroom's own propose_extraction_pipeline tool).
    public static final String CREATE_EXTRACTION_PIPELINE = "create_extraction_pipeline";
    /// Shows a change the agent proposed to a dashboard table's extraction pipeline, in place, as a diff of its
    /// XSLT with the other documents that use it, for the user to confirm; only then is it written, and columns
    /// added to the table for new fields, unsaved (only from Stroom's own propose_extraction_pipeline tool).
    public static final String CHANGE_EXTRACTION_PIPELINE = "change_extraction_pipeline";
    /// Creates several planned Visualisations in one folder the user picks, and adds them to a dashboard.
    public static final String CREATE_VISUALISATIONS = "create_visualisations";
    /// Writes a timeline the chat built as a CSV Data Connection, with its timeline chart's Visualisation, in the
    /// folder the user chose, as the user; then opens Stroom's New Dashboard dialog for a dashboard of them (only
    /// from Stroom's own propose_timeline_dashboard tool). The record's `doc` is the folder, `name` the Data
    /// Connection's name, `request` the plan ([TimelineDashboardPlan]) as JSON.
    public static final String CREATE_TIMELINE_DASHBOARD = "create_timeline_dashboard";
    /// Opens Stroom's New Dictionary dialog with a suggested name; once created, the dictionary is given the words
    /// (only from Stroom's own propose_dictionary tool). The words are in `request`, one a line, the name in `name`.
    public static final String CREATE_DICTIONARY = "create_dictionary";
    /// New words the agent proposed (only from Stroom's own propose_dictionary tool) for the user's open Dictionary,
    /// which the button puts in its editor in place of its own words (unsaved) and can undo.
    public static final String APPLY_DICTIONARY_CHANGE = "apply_dictionary_change";
    /// The most Visualisations one create_visualisations button creates.
    static final int MAX_VISUALISATIONS = 12;
    // The most charts a dashboard change gives their current settings: as many as it can add or change.
    static final int MAX_CHARTS_TO_UPDATE = 50;

    /// How long a button works for, as for approvals and forms.
    static final Duration EXPIRY = Duration.ofHours(24);
    /// Pipelines that the build tools make are tagged with this.
    static final String MCP_GENERATED_TAG = "mcp-generated";

    static final int MAX_ACTIONS = 20;
    static final int MAX_AFTER = 10;
    static final int MAX_AFTER_CHARS = 200;
    static final int MAX_DETAILS_CHARS = 500;
    static final int MAX_REQUEST_CHARS = 100_000;
    static final int MAX_NAME_CHARS = 200;
    /// The most characters of code a proposed code change may have, on either side.
    public static final int MAX_CODE_CHARS = 500_000;
    // The most of a request Stroom will not show that is logged.
    private static final int MAX_LOGGED_CHARS = 200;

    private static final Pattern ID_PATTERN = Pattern.compile("[A-Za-z0-9_.:-]{1,64}");
    // A pipeline element's id, as the pipeline editor allows.
    private static final Pattern ELEMENT_ID_PATTERN = Pattern.compile("[^\\p{Cntrl}]{1,200}");
    // A SHA-256, as hex.
    private static final Pattern HASH_PATTERN = Pattern.compile("[0-9a-fA-F]{64}");
    // The SHA-256 of no text: what a new document's proposal is made against.
    private static final String EMPTY_HASH = UserActionService.sha256("");
    // The hash of a dashboard's settings, as the browser and server work it out.
    private static final Pattern SNAPSHOT_HASH_PATTERN = Pattern.compile("[0-9a-fA-F]{1,16}");
    private static final Pattern DOC_TYPE_PATTERN = Pattern.compile("[A-Za-z][A-Za-z0-9]{0,63}");
    private static final Pattern UUID_PATTERN = Pattern.compile(
            "[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}");
    // An Elasticsearch index or template name: lower case, and no wildcards, commas or leading '_', '-' or '+'.
    private static final String ES_NAME = "([a-z0-9][a-z0-9._-]{0,254})";
    private static final Pattern PUT_TEMPLATE = Pattern.compile("PUT _index_template/" + ES_NAME);
    private static final Pattern DELETE_TEMPLATE = Pattern.compile("DELETE _index_template/" + ES_NAME);
    private static final Pattern DELETE_DATA_STREAM = Pattern.compile("DELETE _data_stream/" + ES_NAME);
    private static final Pattern DELETE_INDEX = Pattern.compile("DELETE " + ES_NAME);
    // What a variable in an index name may be filled in with: the characters of an index name, no wildcards or
    // lists.
    private static final String VARIABLE_VALUE = "[a-z0-9._-]+";

    private final UserActionLookup lookup;
    private ChatToolCallContexts chatToolCallContexts;
    private ElasticIndexPresence indexPresence;

    @Inject
    public UserActions(final UserActionLookup lookup) {
        this.lookup = lookup;
    }

    /// @param indexPresence Says whether an index name stands for anything on its cluster, as the user; none where
    ///                      Stroom has no Elasticsearch module, when a drop can't be checked.
    @com.google.inject.Inject(optional = true)
    void setIndexPresence(final ElasticIndexPresence indexPresence) {
        this.indexPresence = indexPresence;
    }

    /// Checks the user actions a tool result gave.
    ///
    /// @param userActions The result's `user_actions`, as the server sent them, or null.
    /// @param nowMs       The time now.
    /// @return The actions that may be offered, in the order given, each with Stroom's own text. Empty if there
    /// are none.
    public List<UserActionRecord> check(final Object userActions, final long nowMs) {
        return check(userActions, List.of(), nowMs);
    }

    /// Checks the user actions a tool result gave: those an MCP server sent, and those one of Stroom's own tools
    /// offered.
    ///
    /// @param userActions    The result's `user_actions`, as an MCP server sent them, or null.
    /// @param builtInActions The actions one of Stroom's own tools offered, as maps of the same form.
    /// @param nowMs          The time now.
    /// @return The actions that may be offered, in the order given (an MCP server's first), each with Stroom's own
    /// text, its times in UTC. Empty if there are none.
    public List<UserActionRecord> check(final Object userActions,
                                        final List<? extends Map<?, ?>> builtInActions,
                                        final long nowMs) {
        return check(userActions, builtInActions, nowMs, ToolTimeZone.UTC);
    }

    /// @param chatToolCallContexts Gives the zone a chat shows times in. Optional: a module of the chat alone (e.g.
    ///                             in a test) may not have it, so its buttons' times are in UTC.
    @com.google.inject.Inject(optional = true)
    void setChatToolCallContexts(final ChatToolCallContexts chatToolCallContexts) {
        this.chatToolCallContexts = chatToolCallContexts;
    }

    /// Checks the user actions a tool result gave in a chat, a button's times in the zone the chat shows times in
    /// (the user's Stroom time zone preference).
    ///
    /// @param userActions    The result's `user_actions`, as an MCP server sent them, or null.
    /// @param builtInActions The actions one of Stroom's own tools offered, as maps of the same form.
    /// @param nowMs          The time now.
    /// @param chatId         The chat.
    /// @return The actions that may be offered, as [#check(Object, List, long, ToolTimeZone)] gives them.
    public List<UserActionRecord> check(final Object userActions,
                                        final List<? extends Map<?, ?>> builtInActions,
                                        final long nowMs,
                                        final int chatId) {
        return check(userActions, builtInActions, nowMs, chatToolCallContexts == null
                ? ToolTimeZone.UTC
                : chatToolCallContexts.timeZone(chatId));
    }

    /// Checks the user actions a tool result gave: those an MCP server sent, and those one of Stroom's own tools
    /// offered.
    ///
    /// @param userActions    The result's `user_actions`, as an MCP server sent them, or null.
    /// @param builtInActions The actions one of Stroom's own tools offered, as maps of the same form.
    /// @param nowMs          The time now.
    /// @param zone           The zone a button's details show times in (the user's), saying so.
    /// @return The actions that may be offered, in the order given (an MCP server's first), each with Stroom's own
    /// text. Empty if there are none.
    public List<UserActionRecord> check(final Object userActions,
                                        final List<? extends Map<?, ?>> builtInActions,
                                        final long nowMs,
                                        final ToolTimeZone zone) {
        final List<Map<?, ?>> maps = new ArrayList<>();
        if (userActions instanceof final List<?> entries) {
            for (final Object entry : entries.subList(0, Math.min(entries.size(), MAX_ACTIONS))) {
                if (entry instanceof final Map<?, ?> map) {
                    maps.add(map);
                }
            }
        }
        // Only Stroom's own tools may offer actions that create documents. Kept by identity, so an MCP server
        // can't claim to be one.
        final Set<Map<?, ?>> builtIn = Collections.newSetFromMap(new IdentityHashMap<>());
        for (final Map<?, ?> map : NullSafe.list(builtInActions)) {
            if (map != null && maps.size() < MAX_ACTIONS) {
                maps.add(map);
                builtIn.add(map);
            }
        }
        if (maps.isEmpty()) {
            return List.of();
        }

        // The pipelines named in the result, whose indexes an Elasticsearch request may name.
        final Set<DocRef> pipelines = new HashSet<>();
        for (final Map<?, ?> map : maps) {
            final DocRef doc = docRef(map.get("doc"));
            if (doc != null && PipelineDoc.TYPE.equals(doc.getType())) {
                pipelines.add(doc);
            }
        }

        final Map<String, UserActionRecord> checked = new LinkedHashMap<>();
        final Map<String, List<?>> afters = new LinkedHashMap<>();
        // Requests only to copy (an index template's commit, whose tool asks in its own form whether it is committed):
        // shown with no button, as no step waits on them.
        final Set<String> copyOnly = new HashSet<>();
        // What Stroom's own tools say of the actions not shown, by id, for an action that must come after one.
        final Map<String, String> notShown = new LinkedHashMap<>();
        for (final Map<?, ?> map : maps) {
            final String id = string(map.get("id"));
            if (id == null || !ID_PATTERN.matcher(id).matches() || checked.containsKey(id)) {
                LOGGER.debug(() -> "Dropping a user action with a missing, bad or repeated id: " + map.get("id"));
                continue;
            }
            final String action = string(map.get("action"));
            final long expiresMs = nowMs + EXPIRY.toMillis();
            final Optional<UserActionRecord> record = switch (NullSafe.string(action)) {
                case ENABLE_PROCESSOR_FILTER -> filterAction(id, map, true, expiresMs, zone);
                case DISABLE_PROCESSOR_FILTER -> filterAction(id, map, false, expiresMs, zone);
                case OPEN_DOCUMENT -> openDocument(id, map, expiresMs);
                case ELASTICSEARCH_REQUEST -> elasticsearchRequest(id, map, pipelines, builtIn.contains(map),
                        expiresMs);
                case CREATE_QUERY -> builtIn.contains(map)
                        ? createQuery(id, map, expiresMs)
                        : Optional.empty();
                case APPLY_CODE_CHANGE -> builtIn.contains(map)
                        ? codeChange(id, map, expiresMs)
                        : Optional.empty();
                case APPLY_QUERY_CHANGE -> builtIn.contains(map)
                        ? queryChange(id, map, expiresMs)
                        : Optional.empty();
                case CREATE_DICTIONARY -> builtIn.contains(map)
                        ? createDictionary(id, map, expiresMs)
                        : Optional.empty();
                case APPLY_DICTIONARY_CHANGE -> builtIn.contains(map)
                        ? dictionaryChange(id, map, expiresMs)
                        : Optional.empty();
                case APPLY_DASHBOARD_CHANGE -> builtIn.contains(map)
                        ? dashboardChange(id, map, expiresMs)
                        : Optional.empty();
                case APPLY_DOCUMENTATION_CHANGE -> builtIn.contains(map)
                        ? documentationChange(id, map, expiresMs)
                        : Optional.empty();
                case CREATE_DASHBOARD -> builtIn.contains(map)
                        ? createDashboard(id, map, expiresMs)
                        : Optional.empty();
                case CREATE_INSTRUCTIONS -> builtIn.contains(map)
                        ? createInstructions(id, map, expiresMs)
                        : Optional.empty();
                case CREATE_VISUALISATIONS -> builtIn.contains(map)
                        ? createVisualisations(id, map, expiresMs)
                        : Optional.empty();
                case CREATE_VISUALISATION -> builtIn.contains(map)
                        ? createVisualisation(id, map, expiresMs)
                        : Optional.empty();
                case CREATE_TIMELINE_DASHBOARD -> builtIn.contains(map)
                        ? timelineDashboard(id, map, expiresMs)
                        : Optional.empty();
                case CREATE_EXTRACTION_PIPELINE, CHANGE_EXTRACTION_PIPELINE -> builtIn.contains(map)
                        ? extraction(id, action, map, expiresMs)
                        : Optional.empty();
                default -> Optional.empty();
            };
            if (record.isPresent()) {
                checked.put(id, record.get());
                // Any server may mark its own request only to copy: it only takes away the request's button.
                if (ELASTICSEARCH_REQUEST.equals(action) && Boolean.TRUE.equals(map.get(COPY_ONLY))) {
                    copyOnly.add(id);
                }
                if (map.get("after") instanceof final List<?> after) {
                    afters.put(id, after);
                }
            } else if (builtIn.contains(map)) {
                // Stroom's own tools check what they offer, and have told the model it is shown, so this is a fault.
                LOGGER.warn("Dropping user action '{}' ({}) offered by one of Stroom's own tools, as it cannot be "
                            + "offered", id, action);
                NullSafe.consume(NullSafe.get(string(map.get("summary")), String::strip), summary -> {
                    if (!summary.isEmpty()) {
                        notShown.put(id, truncate(summary, MAX_AFTER_CHARS));
                    }
                });
            } else {
                LOGGER.debug(() -> "Dropping user action '" + id + "' (" + action + "), as it cannot be offered");
            }
        }

        // What must come first: another action (shown by its label) or a condition (shown as plain text).
        final List<UserActionRecord> result = new ArrayList<>();
        for (final UserActionRecord record : checked.values()) {
            final List<String> after = new ArrayList<>();
            for (final Object item : NullSafe.list(afters.get(record.id()))) {
                final String text = string(item);
                if (text == null || after.size() >= MAX_AFTER) {
                    continue;
                }
                final UserActionRecord other = checked.get(text);
                if (other != null && other != record) {
                    after.add(other.label());
                } else if (notShown.containsKey(text)) {
                    // Not its bare id, which says nothing to the user.
                    after.add(notShown.get(text));
                } else if (other == null && !text.isBlank()) {
                    after.add(truncate(text.strip(), MAX_AFTER_CHARS));
                }
            }
            final UserActionRecord pending = record.copy()
                    .after(List.copyOf(after))
                    .status(Status.PENDING)
                    .outcome(null)
                    .build();
            if (copyOnly.contains(record.id())) {
                result.add(pending.withStatus(Status.DONE, COPIED_BY_ADMIN));
                continue;
            }
            // A drop of a name its cluster doesn't have is not a step for the user.
            result.add(notNeeded(pending)
                    .map(outcome -> pending.withStatus(Status.DONE, outcome))
                    .orElse(pending));
        }
        return inStepOrder(result);
    }

    /// Orders a card's actions so that each comes after the card's actions it says come first (those whose labels
    /// are in its `after`), as the user takes them, otherwise in the order given. Actions that each say, directly or
    /// through others, that the other comes first can't be ordered so, and stay in the order given.
    ///
    /// @param actions A card's actions, in the order given.
    /// @return The same actions, in the order they are to be taken.
    public static List<UserActionRecord> inStepOrder(final List<UserActionRecord> actions) {
        final List<UserActionRecord> remaining = new ArrayList<>(NullSafe.list(actions));
        final List<UserActionRecord> ordered = new ArrayList<>();
        while (!remaining.isEmpty()) {
            UserActionRecord next = remaining.getFirst();
            for (final UserActionRecord candidate : remaining) {
                if (isReady(candidate, ordered, actions)) {
                    next = candidate;
                    break;
                }
            }
            remaining.remove(next);
            ordered.add(next);
        }
        return List.copyOf(ordered);
    }

    /// The steps that must be done before an action's button can be used: the card's other actions whose labels
    /// are in its `after`, and which are not done yet. A condition in words (not another action's label) is only
    /// shown, as Stroom can't tell whether it holds, so it never holds a button back.
    ///
    /// @param action The action.
    /// @param card   All the actions on its card, itself included.
    /// @return The labels of the steps not done yet, in the order its `after` gives them; empty if there are none.
    public static List<String> stepsNotDone(final UserActionRecord action, final List<UserActionRecord> card) {
        final List<String> notDone = new ArrayList<>();
        for (final UserActionRecord other : firstSteps(action, card)) {
            if (other.status() != Status.DONE && !notDone.contains(other.label())) {
                notDone.add(other.label());
            }
        }
        final List<String> inOrder = new ArrayList<>();
        for (final String step : NullSafe.list(action.after())) {
            if (notDone.contains(step) && !inOrder.contains(step)) {
                inOrder.add(step);
            }
        }
        return inOrder;
    }

    // True if each action an action says comes first is ordered already, or says (directly or through others) that
    // it comes after the action, so the two can't be ordered.
    private static boolean isReady(final UserActionRecord action,
                                   final List<UserActionRecord> ordered,
                                   final List<UserActionRecord> card) {
        for (final UserActionRecord first : firstSteps(action, card)) {
            if (!ordered.contains(first) && !comesAfter(first, action, card, new ArrayList<>())) {
                return false;
            }
        }
        return true;
    }

    // True if an action says, directly or through others, that another comes first.
    private static boolean comesAfter(final UserActionRecord action,
                                      final UserActionRecord other,
                                      final List<UserActionRecord> card,
                                      final List<UserActionRecord> seen) {
        if (seen.contains(action)) {
            return false;
        }
        seen.add(action);
        for (final UserActionRecord first : firstSteps(action, card)) {
            if (first.equals(other) || comesAfter(first, other, card, seen)) {
                return true;
            }
        }
        return false;
    }

    // The card's other actions that an action says come first: those whose labels are in its after.
    private static List<UserActionRecord> firstSteps(final UserActionRecord action,
                                                     final List<UserActionRecord> card) {
        final List<String> after = NullSafe.list(action.after());
        final List<UserActionRecord> first = new ArrayList<>();
        for (final UserActionRecord other : NullSafe.list(card)) {
            if (!Objects.equals(other.id(), action.id()) && after.contains(other.label())) {
                first.add(other);
            }
        }
        return first;
    }

    /// Says whether an Elasticsearch drop request (`DELETE <index>` or `DELETE _data_stream/<name>`) is not needed, as
    /// the cluster it is for has nothing of that name, looked up as the user. Only a drop whose cluster Stroom knows
    /// (its `doc`) is looked up; a name that exists, or can't be looked up, is needed.
    ///
    /// @param record The action.
    /// @return What its card says of it once marked done, e.g. `Not needed: 'x' doesn't exist on cluster 'c'.`;
    /// empty if it is needed, or isn't such a drop.
    public Optional<String> notNeeded(final UserActionRecord record) {
        if (!ELASTICSEARCH_REQUEST.equals(record.action())) {
            return Optional.empty();
        }
        final String name = droppedName(record.request()).orElse(null);
        final DocRef cluster = record.doc();
        if (name == null || cluster == null || !ElasticClusterDoc.TYPE.equals(cluster.getType())) {
            return Optional.empty();
        }
        return presence(cluster, name).state() == State.ABSENT
                ? Optional.of("Not needed: '" + name + "' doesn't exist on cluster '" + clusterName(cluster) + "'.")
                : Optional.empty();
    }

    /// Looks an index name up on a cluster, as the user.
    ///
    /// @param cluster The Elastic Cluster document.
    /// @param name    The index or data stream name.
    /// @return What the name stands for on the cluster; unknown, with why, if it can't be looked up.
    public Presence presence(final DocRef cluster, final String name) {
        if (indexPresence == null) {
            return Presence.unknown("this Stroom has no Elasticsearch module");
        }
        try {
            return indexPresence.check(cluster, name);
        } catch (final RuntimeException e) {
            LOGGER.debug(() -> "Unable to look up '" + name + "' on " + cluster, e);
            return Presence.unknown(e.getMessage());
        }
    }

    /// @param cluster An Elastic Cluster document.
    /// @return Its name as Stroom has it, or its uuid when it has none.
    public static String clusterName(final DocRef cluster) {
        return NullSafe.nonBlankStringElse(cluster.getName(), cluster.getUuid());
    }

    /// Checks that an action on a filter can still be done, as it may have changed since the button was shown.
    ///
    /// @param record The action.
    /// @return Why it cannot be done, or empty if it can.
    public Optional<String> recheck(final UserActionRecord record) {
        final boolean enable = ENABLE_PROCESSOR_FILTER.equals(record.action());
        final ProcessorFilter filter = record.filterId() == null
                ? null
                : lookup.filter(record.filterId()).orElse(null);
        if (filter == null) {
            return Optional.of("Processor filter " + record.filterId() + " no longer exists, or you cannot see it.");
        }
        if (record.doc() == null || !record.doc().getUuid().equals(filter.getPipelineUuid())) {
            return Optional.of("Processor filter " + record.filterId() + " is no longer on the pipeline named.");
        }
        if (filter.isEnabled() == enable) {
            return Optional.of("Processor filter " + record.filterId() + " is already "
                               + (enable
                    ? "enabled."
                    : "disabled."));
        }
        return Optional.empty();
    }

    /// Says whether an action on a filter has been done already, by hand in Stroom: the filter still exists, on the
    /// pipeline named, and is already enabled (to enable it) or disabled (to disable it). A filter that is gone or
    /// on another pipeline is not done: [#recheck(UserActionRecord)] says why it can't be.
    ///
    /// @param record The action.
    /// @return What its card says of it once marked done, e.g. [#ALREADY_ENABLED]; empty if it isn't done, or isn't
    /// an action on a filter.
    public Optional<String> alreadyDone(final UserActionRecord record) {
        if (!ENABLE_PROCESSOR_FILTER.equals(record.action()) && !DISABLE_PROCESSOR_FILTER.equals(record.action())) {
            return Optional.empty();
        }
        final boolean enable = ENABLE_PROCESSOR_FILTER.equals(record.action());
        final ProcessorFilter filter = record.filterId() == null
                ? null
                : lookup.filter(record.filterId()).orElse(null);
        if (filter == null
            || record.doc() == null
            || !record.doc().getUuid().equals(filter.getPipelineUuid())
            || filter.isEnabled() != enable) {
            return Optional.empty();
        }
        return Optional.of(enable
                ? ALREADY_ENABLED
                : ALREADY_DISABLED);
    }

    private Optional<UserActionRecord> filterAction(final String id,
                                                    final Map<?, ?> map,
                                                    final boolean enable,
                                                    final long expiresMs,
                                                    final ToolTimeZone zone) {
        final Integer filterId = integer(map.get("filter_id"));
        final DocRef named = docRef(map.get("doc"));
        if (filterId == null || named == null || !PipelineDoc.TYPE.equals(named.getType())) {
            return Optional.empty();
        }
        final ProcessorFilter filter = lookup.filter(filterId).orElse(null);
        // The filter must be on the pipeline named, and there must be something to do.
        if (filter == null
            || filter.getPipeline() == null
            || !PipelineDoc.TYPE.equals(filter.getPipeline().getType())
            || !named.getUuid().equals(filter.getPipelineUuid())
            || filter.isEnabled() == enable) {
            return Optional.empty();
        }
        final DocRef pipeline = lookup.find(named).orElse(null);
        if (pipeline == null) {
            return Optional.empty();
        }
        final String label = (enable
                ? "Enable"
                : "Disable")
                             + " processor filter " + filterId + " on pipeline '" + pipeline.getName() + "'";
        final String warning = lookup.tags(pipeline).contains(MCP_GENERATED_TAG)
                ? null
                : "This pipeline is not tagged '" + MCP_GENERATED_TAG
                  + "', so it was not made by Stroom AI's build tools.";
        return Optional.of(UserActionRecord.builder()
                .id(id)
                .action(enable
                        ? ENABLE_PROCESSOR_FILTER
                        : DISABLE_PROCESSOR_FILTER)
                .label(label)
                .details(describe(filter, zone))
                .warning(warning)
                .filterId(filterId)
                .doc(pipeline)
                .expiresMs(expiresMs)
                .build());
    }

    private Optional<UserActionRecord> openDocument(final String id, final Map<?, ?> map, final long expiresMs) {
        final DocRef named = docRef(map.get("doc"));
        if (named == null) {
            return Optional.empty();
        }
        return lookup.find(named).map(doc -> UserActionRecord.builder()
                .id(id)
                .action(OPEN_DOCUMENT)
                .label("Open " + doc.getType() + " '" + doc.getName() + "'")
                .doc(doc)
                .expiresMs(expiresMs)
                .build());
    }

    /// A button that opens Stroom's New Query dialog with the suggested name, for a query the user may run: its
    /// data source must exist and the user must have Use on it.
    private Optional<UserActionRecord> createQuery(final String id, final Map<?, ?> map, final long expiresMs) {
        final String name = NullSafe.get(string(map.get("name")), String::strip);
        final String query = NullSafe.get(string(map.get("query")), String::strip);
        if (name == null || name.isEmpty() || name.length() > MAX_NAME_CHARS || hasControlCharacters(name)
            || query == null || query.isEmpty() || query.length() > MAX_REQUEST_CHARS) {
            return Optional.empty();
        }
        final DocRef dataSource = lookup.usableDataSource(query).orElse(null);
        if (dataSource == null) {
            return Optional.empty();
        }
        final String description = NullSafe.get(string(map.get("description")), String::strip);
        return Optional.of(UserActionRecord.builder()
                .id(id)
                .action(CREATE_QUERY)
                .label("Create query '" + name + "', reading " + dataSource.getType() + " '"
                       + dataSource.getName() + "'")
                .details(NullSafe.isBlankString(description)
                        ? null
                        : truncate(description, MAX_DETAILS_CHARS))
                .doc(dataSource)
                .request(query)
                .expiresMs(expiresMs)
                .name(name)
                .build());
    }

    /// A button that opens Stroom's New Dictionary dialog with the suggested name, for a dictionary of the words
    /// propose_dictionary read from a table. The button says how many words there are and the first few.
    private Optional<UserActionRecord> createDictionary(final String id, final Map<?, ?> map, final long expiresMs) {
        final String name = NullSafe.get(string(map.get("name")), String::strip);
        final String words = string(map.get("request"));
        if (name == null || name.isEmpty() || name.length() > MAX_NAME_CHARS || hasControlCharacters(name)
            || words == null || words.isBlank() || words.length() > MAX_CODE_CHARS) {
            return Optional.empty();
        }
        final String description = NullSafe.get(string(map.get("description")), String::strip);
        final String warning = NullSafe.get(string(map.get("warning")), String::strip);
        return Optional.of(UserActionRecord.builder()
                .id(id)
                .action(CREATE_DICTIONARY)
                .label(truncate("Create dictionary '" + name + "' with " + wordCount(words) + " words: "
                                + NullSafe.string(string(map.get("first"))), MAX_DETAILS_CHARS))
                .details(NullSafe.isBlankString(description)
                        ? null
                        : truncate(description, MAX_DETAILS_CHARS))
                .warning(NullSafe.isBlankString(warning)
                        ? null
                        : truncate(warning, MAX_DETAILS_CHARS))
                .request(words)
                .expiresMs(expiresMs)
                .name(name)
                .build());
    }

    /// A button that puts new words in the editor of the user's open Dictionary in place of its own words, for a
    /// Dictionary that exists and the user may view. Applying it needs Edit, which is checked when the user clicks
    /// it. The code change it holds has no pipeline or element; its counts are of words added and removed.
    private Optional<UserActionRecord> dictionaryChange(final String id, final Map<?, ?> map, final long expiresMs) {
        final DocRef named = docRef(map.get("doc"));
        final String proposed = string(map.get("request"));
        final String base = string(map.get("base"));
        final String baseHash = string(map.get("base_hash"));
        if (named == null || !DictionaryDoc.TYPE.equals(named.getType())
            || proposed == null || proposed.isBlank() || proposed.length() > MAX_CODE_CHARS
            || base == null || base.length() > MAX_CODE_CHARS
            || baseHash == null || !HASH_PATTERN.matcher(baseHash).matches()) {
            return Optional.empty();
        }
        final DocRef doc = lookup.find(named).orElse(null);
        if (doc == null) {
            return Optional.empty();
        }
        final int added = Objects.requireNonNullElse(count(map.get("added")), 0);
        final int removed = Objects.requireNonNullElse(count(map.get("removed")), 0);
        final String summary = NullSafe.get(string(map.get("summary")), String::strip);
        final String warning = NullSafe.get(string(map.get("warning")), String::strip);
        final String label = "Replace the words of Dictionary '" + doc.getName() + "' with " + wordCount(proposed)
                             + " words (+" + added + " −" + removed + "): "
                             + NullSafe.string(string(map.get("first")));
        return Optional.of(UserActionRecord.builder()
                .id(id)
                .action(APPLY_DICTIONARY_CHANGE)
                .label(truncate(label, MAX_DETAILS_CHARS))
                .details(NullSafe.isBlankString(summary)
                        ? null
                        : truncate(summary, MAX_DETAILS_CHARS))
                .warning(NullSafe.isBlankString(warning)
                        ? null
                        : truncate(warning, MAX_DETAILS_CHARS))
                .doc(doc)
                .request(proposed)
                .expiresMs(expiresMs)
                .codeChange(new UserActionRecord.CodeChange(null, null, base, baseHash.toLowerCase(Locale.ROOT),
                        string(map.get("snapshot_hash")), added, removed))
                .build());
    }

    // How many words there are, one a line, as Stroom reads a dictionary's words: blank lines aren't words.
    private static long wordCount(final String words) {
        return words.lines().filter(line -> !line.isBlank()).count();
    }

    /// A button that opens Stroom's New Dashboard dialog with the suggested name, for a dashboard built from a query
    /// the user may run: its data source must exist and the user must have Use on it.
    private Optional<UserActionRecord> createDashboard(final String id, final Map<?, ?> map, final long expiresMs) {
        final String name = NullSafe.get(string(map.get("name")), String::strip);
        final String query = NullSafe.get(string(map.get("query")), String::strip);
        final String queryType = string(map.get("query_type"));
        if (name == null || name.isEmpty() || name.length() > MAX_NAME_CHARS || hasControlCharacters(name)
            || query == null || query.isEmpty() || query.length() > MAX_REQUEST_CHARS
            || queryType == null || !DashboardBuilder.QUERY_TYPES.contains(queryType)
            || !(map.get("preview") instanceof final Boolean preview)) {
            return Optional.empty();
        }
        final DocRef dataSource = lookup.usableDataSource(query).orElse(null);
        if (dataSource == null) {
            return Optional.empty();
        }
        final List<String> outline = new ArrayList<>();
        if (map.get("outline") instanceof final List<?> lines) {
            for (final Object line : lines.subList(0, Math.min(lines.size(), MAX_AFTER))) {
                final String text = string(line);
                if (text != null && !text.isBlank()) {
                    outline.add(truncate(text.strip(), MAX_DETAILS_CHARS));
                }
            }
        }
        final String description = NullSafe.get(string(map.get("description")), String::strip);
        final String label = "Create dashboard '" + name + "', reading " + dataSource.getType() + " '"
                             + dataSource.getName() + "', with "
                             + (DashboardBuilder.CLASSIC.equals(queryType)
                ? "a classic (expression) query and a table"
                : "a StroomQL query and its table")
                             + (preview
                ? " and a data preview"
                : "");
        return Optional.of(UserActionRecord.builder()
                .id(id)
                .action(CREATE_DASHBOARD)
                .label(label)
                .details(NullSafe.isBlankString(description)
                        ? null
                        : truncate(description, MAX_DETAILS_CHARS))
                .doc(dataSource)
                .request(query)
                .expiresMs(expiresMs)
                .name(name)
                .newDashboard(new UserActionRecord.NewDashboard(queryType, preview, List.copyOf(outline)))
                .build());
    }

    /// A button that opens Stroom's New Visualisation dialog with the suggested name, for a chart planned for a
    /// dashboard or StroomQL query the user may see. The plan is kept as JSON in `request`, the dashboard or query
    /// in `doc` and the suggested name in `name`; it is read and checked again when the button is clicked.
    private Optional<UserActionRecord> createVisualisation(final String id,
                                                           final Map<?, ?> map,
                                                           final long expiresMs) {
        final DocRef named = docRef(map.get("doc"));
        final String name = NullSafe.get(string(map.get("name")), String::strip);
        final String planJson = string(map.get("plan"));
        if (named == null
            || !(DashboardDoc.TYPE.equals(named.getType()) || QueryDoc.TYPE.equals(named.getType()))
            || name == null || name.isEmpty() || name.length() > MAX_NAME_CHARS || hasControlCharacters(name)
            || planJson == null || planJson.length() > MAX_REQUEST_CHARS) {
            return Optional.empty();
        }
        final VisualisationPlan plan;
        try {
            plan = VisualisationPlan.fromJson(planJson);
        } catch (final IllegalArgumentException e) {
            LOGGER.debug(() -> "Dropping a visualisation that can't be read: " + e.getMessage());
            return Optional.empty();
        }
        // A Query's show clause is planned for the Query; an embedded query's, and a table's chart, for a dashboard.
        final boolean forQueryDoc = plan.isQuery() && !plan.isEmbeddedQuery();
        if (forQueryDoc != QueryDoc.TYPE.equals(named.getType())) {
            return Optional.empty();
        }
        final DocRef target = lookup.find(named).orElse(null);
        if (target == null) {
            return Optional.empty();
        }
        final String summary = NullSafe.get(string(map.get("summary")), String::strip);
        final String label = plan.isReplacement()
                ? "Update visualisation '" + plan.replace().visualisation().getName() + "' to a "
                  + plan.chartKind().displayName().toLowerCase(Locale.ROOT) + " of table '" + plan.table()
                  + "', renamed '" + name + "' (saved at once), in pane '" + plan.replace().componentName()
                  + "' of dashboard '" + target.getName() + "'"
                : "Create visualisation '" + name + "' (" + plan.chartKind().displayName() + ") "
                  + (plan.isEmbeddedQuery()
                        ? "and show it with embedded query '" + plan.table() + "' on dashboard '"
                          + target.getName() + "'"
                        : plan.isQuery()
                        ? "and show it with query '" + target.getName() + "'"
                        : "and add it to dashboard '" + target.getName() + "', drawing table '" + plan.table()
                          + "'");
        return Optional.of(UserActionRecord.builder()
                .id(id)
                .action(CREATE_VISUALISATION)
                .label(label)
                .details(NullSafe.isBlankString(summary)
                        ? null
                        : truncate(summary, MAX_DETAILS_CHARS))
                .doc(target)
                .request(plan.toJson())
                .expiresMs(expiresMs)
                .name(name)
                .build());
    }

    /// A button that shows what a search extraction proposed for a dashboard table the user may see would write, for
    /// them to confirm: a new pipeline (create_extraction_pipeline), or a change to the table's pipeline in place
    /// (change_extraction_pipeline, for a table with one). The extraction is kept as JSON in `request`
    /// ([ExtractionPlan]), the dashboard in `doc` and the suggested name in `name`; it is read and checked again when
    /// the button is clicked.
    private Optional<UserActionRecord> extraction(final String id,
                                                  final String action,
                                                  final Map<?, ?> map,
                                                  final long expiresMs) {
        final DocRef named = docRef(map.get("doc"));
        final String name = NullSafe.get(string(map.get("name")), String::strip);
        final String planJson = string(map.get("plan"));
        if (named == null || !DashboardDoc.TYPE.equals(named.getType())
            || name == null || name.isEmpty() || name.length() > MAX_NAME_CHARS || hasControlCharacters(name)
            || planJson == null || planJson.length() > MAX_REQUEST_CHARS) {
            return Optional.empty();
        }
        final ExtractionPlan plan;
        try {
            plan = ExtractionPlan.fromJson(planJson);
        } catch (final IllegalArgumentException e) {
            LOGGER.debug(() -> "Dropping an extraction that can't be read: " + e.getMessage());
            return Optional.empty();
        }
        final DocRef dashboard = lookup.find(named).orElse(null);
        final boolean change = CHANGE_EXTRACTION_PIPELINE.equals(action);
        if (dashboard == null || hasControlCharacters(plan.component())
            || !ID_PATTERN.matcher(plan.componentId()).matches()
            || (change && plan.existing() == null)) {
            return Optional.empty();
        }
        final String summary = NullSafe.get(string(map.get("summary")), String::strip);
        final String fields = String.join(", ", plan.fields().stream().map(ExtractionField::name).toList());
        final String existing = plan.existing() == null
                ? null
                : NullSafe.nonBlankStringElse(plan.existing().pipeline().getName(),
                        plan.existing().pipeline().getUuid());
        final String label = change
                ? "Change extraction pipeline '" + existing + "' of table '" + plan.component() + "' on dashboard '"
                  + dashboard.getName() + "' in place, with " + fields
                : "Create extraction pipeline '" + name + "' for table '" + plan.component() + "' on dashboard '"
                  + dashboard.getName() + "', " + (existing == null
                        ? "extracting "
                        : "in place of pipeline '" + existing + "', with ") + fields;
        return Optional.of(UserActionRecord.builder()
                .id(id)
                .action(action)
                .label(truncate(label, MAX_DETAILS_CHARS))
                .details(NullSafe.isBlankString(summary)
                        ? null
                        : truncate(summary, MAX_DETAILS_CHARS))
                .doc(dashboard)
                .request(plan.toJson())
                .expiresMs(expiresMs)
                .name(name)
                .build());
    }

    /// A button that creates several charts planned for a dashboard's tables, in one folder the user picks, for a
    /// dashboard the user may see. The charts (each a name and a plan) are kept as JSON in `request`; they are read
    /// and checked again when the button is clicked. Each is a new chart of a dashboard table: none replaces one,
    /// nor goes in a query's show clause.
    private Optional<UserActionRecord> createVisualisations(final String id,
                                                            final Map<?, ?> map,
                                                            final long expiresMs) {
        final DocRef named = docRef(map.get("doc"));
        if (named == null || !DashboardDoc.TYPE.equals(named.getType())
            || !(map.get("charts") instanceof final List<?> charts) || charts.isEmpty()
            || charts.size() > MAX_VISUALISATIONS) {
            return Optional.empty();
        }
        final List<Map<String, String>> kept = new ArrayList<>();
        final List<String> kinds = new ArrayList<>();
        for (final Object item : charts) {
            if (!(item instanceof final Map<?, ?> chart)) {
                return Optional.empty();
            }
            final String name = NullSafe.get(string(chart.get("name")), String::strip);
            final String planJson = string(chart.get("plan"));
            if (name == null || name.isEmpty() || name.length() > MAX_NAME_CHARS || hasControlCharacters(name)
                || planJson == null || planJson.length() > MAX_REQUEST_CHARS / MAX_VISUALISATIONS) {
                return Optional.empty();
            }
            final VisualisationPlan plan;
            try {
                plan = VisualisationPlan.fromJson(planJson);
            } catch (final IllegalArgumentException e) {
                LOGGER.debug(() -> "Dropping visualisations that can't be read: " + e.getMessage());
                return Optional.empty();
            }
            if (plan.isQuery() || plan.isReplacement()) {
                return Optional.empty();
            }
            kept.add(Map.of("name", name, "plan", plan.toJson()));
            kinds.add(plan.chartKind().displayName().toLowerCase(Locale.ROOT));
        }
        final DocRef target = lookup.find(named).orElse(null);
        if (target == null) {
            return Optional.empty();
        }
        final String summary = NullSafe.get(string(map.get("summary")), String::strip);
        final String label = "Create " + kept.size() + " visualisations (" + String.join(", ", kinds)
                             + ") and add them to dashboard '" + target.getName() + "'";
        return Optional.of(UserActionRecord.builder()
                .id(id)
                .action(CREATE_VISUALISATIONS)
                .label(label)
                .details(NullSafe.isBlankString(summary)
                        ? null
                        : truncate(summary, MAX_DETAILS_CHARS))
                .doc(target)
                .request(JsonUtil.writeValueAsString(kept, false))
                .expiresMs(expiresMs)
                .build());
    }

    /// A button that opens a review of a change to a stepping element's code, for an element whose document exists
    /// and the user may view. Applying it needs Edit, which is checked when the user applies it.
    private Optional<UserActionRecord> codeChange(final String id, final Map<?, ?> map, final long expiresMs) {
        final DocRef named = docRef(map.get("doc"));
        final DocRef pipelineNamed = docRef(map.get("pipeline"));
        final String element = string(map.get("element"));
        final String proposed = string(map.get("request"));
        final String base = string(map.get("base"));
        final String baseHash = string(map.get("base_hash"));
        if (named == null || pipelineNamed == null || !PipelineDoc.TYPE.equals(pipelineNamed.getType())
            || element == null || !ELEMENT_ID_PATTERN.matcher(element).matches()
            || proposed == null || proposed.isEmpty() || proposed.length() > MAX_CODE_CHARS
            || base == null || base.length() > MAX_CODE_CHARS
            || baseHash == null || !HASH_PATTERN.matcher(baseHash).matches()) {
            return Optional.empty();
        }
        final DocRef doc = lookup.find(named).orElse(null);
        final DocRef pipeline = lookup.find(pipelineNamed).orElse(null);
        if (doc == null || pipeline == null) {
            return Optional.empty();
        }
        final Integer added = count(map.get("added"));
        final Integer removed = count(map.get("removed"));
        final String summary = NullSafe.get(string(map.get("summary")), String::strip);
        final String lines = "+" + Objects.requireNonNullElse(added, 0) + " "
                             + "−" + Objects.requireNonNullElse(removed, 0) + " lines";
        final String label = "Change to " + doc.getType() + " '" + doc.getName() + "' (element '" + element
                             + "' of pipeline '" + pipeline.getName() + "'): " + lines;
        return Optional.of(UserActionRecord.builder()
                .id(id)
                .action(APPLY_CODE_CHANGE)
                .label(label)
                .details(NullSafe.isBlankString(summary)
                        ? null
                        : truncate(summary, MAX_DETAILS_CHARS))
                .doc(doc)
                .request(proposed)
                .expiresMs(expiresMs)
                .codeChange(new UserActionRecord.CodeChange(pipeline, element, base,
                        baseHash.toLowerCase(Locale.ROOT), string(map.get("snapshot_hash")),
                        Objects.requireNonNullElse(added, 0), Objects.requireNonNullElse(removed, 0)))
                .build());
    }

    /// A button that puts a revised query in the editor of the user's open Query, for a Query that exists and the
    /// user may view. Applying it needs Edit, which is checked when the user clicks it. The code change it holds has
    /// no pipeline or element.
    private Optional<UserActionRecord> queryChange(final String id, final Map<?, ?> map, final long expiresMs) {
        final DocRef named = docRef(map.get("doc"));
        final String proposed = string(map.get("request"));
        final String base = string(map.get("base"));
        final String baseHash = string(map.get("base_hash"));
        if (named == null || !QueryDoc.TYPE.equals(named.getType())
            || proposed == null || proposed.isEmpty() || proposed.length() > MAX_CODE_CHARS
            || base == null || base.length() > MAX_CODE_CHARS
            || baseHash == null || !HASH_PATTERN.matcher(baseHash).matches()) {
            return Optional.empty();
        }
        final DocRef doc = lookup.find(named).orElse(null);
        if (doc == null) {
            return Optional.empty();
        }
        final Integer added = count(map.get("added"));
        final Integer removed = count(map.get("removed"));
        final String summary = NullSafe.get(string(map.get("summary")), String::strip);
        final String label = "Change to Query '" + doc.getName() + "': +" + Objects.requireNonNullElse(added, 0)
                             + " −" + Objects.requireNonNullElse(removed, 0) + " lines";
        return Optional.of(UserActionRecord.builder()
                .id(id)
                .action(APPLY_QUERY_CHANGE)
                .label(label)
                .details(NullSafe.isBlankString(summary)
                        ? null
                        : truncate(summary, MAX_DETAILS_CHARS))
                .doc(doc)
                .request(proposed)
                .expiresMs(expiresMs)
                .codeChange(new UserActionRecord.CodeChange(null, null, base, baseHash.toLowerCase(Locale.ROOT),
                        string(map.get("snapshot_hash")), Objects.requireNonNullElse(added, 0),
                        Objects.requireNonNullElse(removed, 0)))
                .build());
    }

    /// A button that opens a review of a change to the Documentation tab of a document that exists and the user may
    /// view. Applying it needs Edit, which is checked when the user applies it. The code change it holds has no
    /// pipeline or element.
    private Optional<UserActionRecord> documentationChange(final String id,
                                                           final Map<?, ?> map,
                                                           final long expiresMs) {
        final DocRef named = docRef(map.get("doc"));
        final String proposed = string(map.get("request"));
        final String base = string(map.get("base"));
        final String baseHash = string(map.get("base_hash"));
        if (named == null
            || proposed == null || proposed.length() > MAX_CODE_CHARS
            || base == null || base.length() > MAX_CODE_CHARS
            || baseHash == null || !HASH_PATTERN.matcher(baseHash).matches()) {
            return Optional.empty();
        }
        final DocRef doc = lookup.find(named).orElse(null);
        if (doc == null) {
            return Optional.empty();
        }
        final Integer added = count(map.get("added"));
        final Integer removed = count(map.get("removed"));
        final String summary = NullSafe.get(string(map.get("summary")), String::strip);
        final String label = "Change the documentation of " + doc.getType() + " '" + doc.getName() + "': +"
                             + Objects.requireNonNullElse(added, 0) + " −" + Objects.requireNonNullElse(removed, 0)
                             + " lines";
        return Optional.of(UserActionRecord.builder()
                .id(id)
                .action(APPLY_DOCUMENTATION_CHANGE)
                .label(label)
                .details(NullSafe.isBlankString(summary)
                        ? null
                        : truncate(summary, MAX_DETAILS_CHARS))
                .doc(doc)
                .request(proposed)
                .expiresMs(expiresMs)
                .codeChange(new UserActionRecord.CodeChange(null, null, base, baseHash.toLowerCase(Locale.ROOT),
                        string(map.get("snapshot_hash")), Objects.requireNonNullElse(added, 0),
                        Objects.requireNonNullElse(removed, 0)))
                .build());
    }

    /// A button that writes a timeline the chat built as a CSV Data Connection, with its chart, in a folder the user
    /// may view, then opens the New Dashboard dialog. The plan is kept as JSON in `request`, the folder in `doc` and
    /// the Data Connection's name in `name`; the table is read and checked again when the button is clicked, and
    /// writing it checks the user's permission to create (or edit) the documents.
    private Optional<UserActionRecord> timelineDashboard(final String id, final Map<?, ?> map, final long expiresMs) {
        final DocRef named = docRef(map.get("doc"));
        final String name = NullSafe.get(string(map.get("name")), String::strip);
        final String planJson = string(map.get("plan"));
        if (named == null || name == null || name.isEmpty() || name.length() > MAX_NAME_CHARS
            || hasControlCharacters(name) || planJson == null || planJson.length() > MAX_REQUEST_CHARS) {
            return Optional.empty();
        }
        final TimelineDashboardPlan plan;
        try {
            plan = TimelineDashboardPlan.fromJson(planJson);
        } catch (final IllegalArgumentException e) {
            LOGGER.debug(() -> "Dropping a timeline dashboard that can't be read: " + e.getMessage());
            return Optional.empty();
        }
        final DocRef folder = lookup.find(named).orElse(null);
        if (folder == null || !ExplorerConstants.FOLDER_TYPE.equals(folder.getType())) {
            return Optional.empty();
        }
        final String label = "Write Data Connection '" + name + "'" + (plan.levelsTable()
                ? " (the levels down to the " + plan.levelDetail() + ")"
                : "") + " and its timeline chart in folder '" + folder.getName() + "', then create a dashboard of "
                             + "them";
        final String summary = NullSafe.get(string(map.get("summary")), String::strip);
        return Optional.of(UserActionRecord.builder()
                .id(id)
                .action(CREATE_TIMELINE_DASHBOARD)
                .label(label)
                .details(NullSafe.isBlankString(summary)
                        ? null
                        : truncate(summary, MAX_DETAILS_CHARS))
                .warning("It holds " + plan.entity() + "'s activity: anyone who can view the folder can read it.")
                .doc(folder)
                .request(plan.toJson())
                .expiresMs(expiresMs)
                .name(name)
                .build());
    }

    /// A button that opens a review of a standing instructions doc proposed for a folder the user may view that has
    /// none. Applying it creates the doc and saves it, which needs Create in the folder, checked when the user
    /// applies it. The code change it holds is from no text, with no pipeline or element.
    private Optional<UserActionRecord> createInstructions(final String id, final Map<?, ?> map, final long expiresMs) {
        final DocRef named = docRef(map.get("doc"));
        final String proposed = string(map.get("request"));
        if (named == null || proposed == null || proposed.isBlank() || proposed.length() > MAX_CODE_CHARS) {
            return Optional.empty();
        }
        final String docName = NullSafe.nonBlankStringElse(string(map.get("name")), AgentInstructions.DOC_NAME);
        final boolean skills = SkillDoc.DOC_NAME.equals(docName);
        if (!skills && !AgentInstructions.DOC_NAME.equals(docName)) {
            return Optional.empty();
        }
        final DocRef folder = lookup.find(named).orElse(null);
        if (folder == null || !ExplorerConstants.FOLDER_TYPE.equals(folder.getType())
            || (skills
                ? lookup.skillsIn(folder)
                : lookup.instructionsIn(folder)).isPresent()) {
            return Optional.empty();
        }
        final Integer added = count(map.get("added"));
        final String summary = NullSafe.get(string(map.get("summary")), String::strip);
        final String label = (skills
                ? "Create skills (" + SkillDoc.DOC_NAME + ")"
                : "Create standing instructions (" + AgentInstructions.DOC_NAME + ")") + " in folder '"
                             + folder.getName() + "': +" + Objects.requireNonNullElse(added, 0) + " lines";
        return Optional.of(UserActionRecord.builder()
                .id(id)
                .action(CREATE_INSTRUCTIONS)
                .label(label)
                .details(NullSafe.isBlankString(summary)
                        ? null
                        : truncate(summary, MAX_DETAILS_CHARS))
                .doc(folder)
                .request(proposed)
                .expiresMs(expiresMs)
                .name(skills
                        ? SkillDoc.DOC_NAME
                        : null)
                .codeChange(new UserActionRecord.CodeChange(null, null, "", EMPTY_HASH, null,
                        Objects.requireNonNullElse(added, 0), 0))
                .build());
    }

    /// A button that applies a change to a table on a dashboard the user may view, while the dashboard still has the
    /// settings it was proposed against. Applying it needs Edit, which is checked when the user clicks it; whether
    /// they could edit it when it was proposed is kept, so the button can say so.
    private Optional<UserActionRecord> dashboardChange(final String id, final Map<?, ?> map, final long expiresMs) {
        final DocRef named = docRef(map.get("doc"));
        final String component = NullSafe.get(string(map.get("component")), String::strip);
        final String componentId = NullSafe.get(string(map.get("component_id")), String::strip);
        final String snapshotHash = string(map.get("snapshot_hash"));
        if (named == null || !DashboardDoc.TYPE.equals(named.getType())
            || component == null || component.isEmpty() || component.length() > MAX_NAME_CHARS
            || hasControlCharacters(component)
            || componentId == null || !ID_PATTERN.matcher(componentId).matches()
            || snapshotHash == null || !SNAPSHOT_HASH_PATTERN.matcher(snapshotHash).matches()) {
            return Optional.empty();
        }
        final List<DashboardChanges.Change> changes;
        try {
            changes = DashboardChanges.parse(map.get("changes"));
        } catch (final IllegalArgumentException e) {
            LOGGER.debug(() -> "Dropping a dashboard change that can't be read: " + e.getMessage());
            return Optional.empty();
        }
        // A query's expression is applied as Stroom built it from the model's conditions, never as given.
        if (changes.stream().anyMatch(change -> DashboardChanges.SET_EXPRESSION.equals(change.op())
                                                && change.query() == null)) {
            LOGGER.debug("Dropping a dashboard change that sets a query's expression without one");
            return Optional.empty();
        }
        final DocRef dashboard = lookup.find(named).orElse(null);
        if (dashboard == null) {
            return Optional.empty();
        }
        final List<DocRef> charts = chartsToUpdate(map.get(UPDATE_CHARTS));
        if (charts == null) {
            LOGGER.debug("Dropping a dashboard change whose charts to update can't be read");
            return Optional.empty();
        }
        final List<String> described = new ArrayList<>(DashboardChanges.describe(changes));
        charts.forEach(chart -> described.add("Give Visualisation '" + chart.getName() + "' the settings added to "
                                              + "Stroom since it was generated (what it shows is kept)"));
        final String summary = NullSafe.get(string(map.get("summary")), String::strip);
        final String label = "Change to table '" + component + "' on dashboard '" + dashboard.getName() + "': "
                             + changes.size() + " change(s)";
        return Optional.of(UserActionRecord.builder()
                .id(id)
                .action(APPLY_DASHBOARD_CHANGE)
                .label(label)
                .details(NullSafe.isBlankString(summary)
                        ? null
                        : truncate(summary, MAX_DETAILS_CHARS))
                .doc(dashboard)
                .expiresMs(expiresMs)
                .dashboardChange(new UserActionRecord.DashboardChange(component, componentId,
                        snapshotHash.toLowerCase(Locale.ROOT),
                        lookup.canEdit(dashboard),
                        changes.stream().map(DashboardChanges.Change::toMap).toList(),
                        described, charts))
                .build());
    }

    // The charts whose Visualisations a dashboard change gives their current settings, as Stroom finds them (the
    // user may view them), by UUID; none if none are given, or null if they can't be read.
    private List<DocRef> chartsToUpdate(final Object value) {
        if (value == null) {
            return List.of();
        }
        if (!(value instanceof final List<?> list) || list.size() > MAX_CHARTS_TO_UPDATE) {
            return null;
        }
        final List<DocRef> charts = new ArrayList<>();
        for (final Object item : list) {
            final String uuid = item instanceof final Map<?, ?> map
                    ? string(map.get("uuid"))
                    : null;
            if (uuid == null || !UUID_PATTERN.matcher(uuid).matches()) {
                return null;
            }
            final DocRef chart = lookup.find(new DocRef(VisualisationDoc.TYPE, uuid.toLowerCase(Locale.ROOT)))
                    .orElse(null);
            if (chart == null) {
                return null;
            }
            charts.add(chart);
        }
        return charts;
    }

    private static Integer count(final Object value) {
        if (value instanceof final Integer i && i >= 0) {
            return i;
        }
        if (value instanceof final Long l && l >= 0 && l <= Integer.MAX_VALUE) {
            return l.intValue();
        }
        return null;
    }

    private static boolean hasControlCharacters(final String text) {
        return text.chars().anyMatch(Character::isISOControl);
    }

    private Optional<UserActionRecord> elasticsearchRequest(final String id,
                                                            final Map<?, ?> map,
                                                            final Set<DocRef> pipelines,
                                                            final boolean builtIn,
                                                            final long expiresMs) {
        final String request = string(map.get("request"));
        // The pipelines the request may be for: the one it gives as its doc, and, for another server's, any another
        // action names.
        final Set<DocRef> candidates = new HashSet<>();
        if (!builtIn) {
            candidates.addAll(pipelines);
        }
        final DocRef doc = docRef(map.get("doc"));
        if (doc != null && PipelineDoc.TYPE.equals(doc.getType())) {
            candidates.add(doc);
        }
        final String problem;
        if (builtIn) {
            // Stroom's own tools write the request from the build's own state, naming no pipeline beside it (e.g.
            // propose_index_template's commit), so only its shape is checked.
            problem = elasticsearchShapeProblem(request);
        } else {
            problem = elasticsearchProblem(request, candidates);
        }
        if (problem != null) {
            // Its first line, cut short: it may be the server's text.
            LOGGER.info(() -> LogUtil.message("Not showing an Elasticsearch request from {}, as {} Request: {}",
                    builtIn
                            ? "one of Stroom's own tools"
                            : "an MCP tool",
                    problem, LogUtil.truncate(NullSafe.string(request).lines().findFirst().orElse(""),
                            MAX_LOGGED_CHARS)));
            return Optional.empty();
        }
        // Stroom's own tools say what the request does, in Stroom's text; another server's words are not shown.
        final String summary = builtIn
                ? NullSafe.get(string(map.get("summary")), String::strip)
                : null;
        return Optional.of(UserActionRecord.builder()
                .id(id)
                .action(ELASTICSEARCH_REQUEST)
                .label("Elasticsearch request, for the cluster admin to copy")
                .details(NullSafe.isBlankString(summary)
                        ? null
                        : truncate(summary, MAX_DETAILS_CHARS))
                .request(request.strip())
                .doc(droppedName(request)
                        .map(name -> dropCluster(name, candidates))
                        .orElse(null))
                .expiresMs(expiresMs)
                .build());
    }

    /// @param request An Elasticsearch request, as shown for the cluster admin.
    /// @return The index or data stream a drop request (`DELETE <index>` or `DELETE _data_stream/<name>`) drops;
    /// empty for any other request, e.g. an index template's.
    public static Optional<String> droppedName(final String request) {
        final String stripped = NullSafe.string(request).strip();
        if (stripped.lines().count() != 1) {
            return Optional.empty();
        }
        final Matcher dataStream = DELETE_DATA_STREAM.matcher(stripped);
        if (dataStream.matches()) {
            return Optional.of(dataStream.group(1));
        }
        final Matcher index = DELETE_INDEX.matcher(stripped);
        return index.matches()
                ? Optional.of(index.group(1))
                : Optional.empty();
    }

    // The Elastic Cluster a drop is for: that of the pipelines that write (or wrote) to the name it drops, when they
    // name one between them; else null, as Stroom can't tell which.
    private DocRef dropCluster(final String name, final Set<DocRef> pipelines) {
        final Set<DocRef> clusters = new HashSet<>();
        for (final DocRef pipeline : pipelines) {
            final Set<String> names = new HashSet<>(lookup.elasticIndexNames(pipeline));
            names.addAll(lookup.formerElasticIndexNames(pipeline));
            if (names.stream().anyMatch(index -> namesIndex(index, name))) {
                for (final DocRef cluster : NullSafe.set(lookup.elasticClusters(pipeline))) {
                    clusters.add(new DocRef(cluster.getType(), cluster.getUuid()));
                }
            }
        }
        if (clusters.size() != 1) {
            return null;
        }
        final DocRef cluster = clusters.iterator().next();
        // With its name as Stroom has it, to say which cluster in the card and when Done is clicked.
        return lookup.find(cluster).orElse(cluster);
    }

    /// @return Why the request is not one of the shapes Stroom shows, or null if it is one.
    private static String elasticsearchShapeProblem(final String request) {
        if (request == null || request.isBlank() || request.length() > MAX_REQUEST_CHARS) {
            return "it is missing or too long.";
        }
        final String firstLine = request.strip().lines().findFirst().orElse("").strip();
        if (PUT_TEMPLATE.matcher(firstLine).matches()) {
            return null;
        }
        if (request.strip().lines().count() > 1) {
            return "only an index template request may have a body.";
        }
        if (DELETE_TEMPLATE.matcher(firstLine).matches()
            || DELETE_DATA_STREAM.matcher(firstLine).matches()
            || DELETE_INDEX.matcher(firstLine).matches()) {
            return null;
        }
        return "it is not one of the requests Stroom allows (PUT _index_template/<name>, "
               + "DELETE _index_template/<name>, DELETE _data_stream/<index> or DELETE <index>, with no wildcards "
               + "or lists).";
    }

    /// @return Why another server's request cannot be shown, or null if it can: it must be for an index one of the
    /// pipelines here writes to, as Stroom says (so a server can't have the user copy a request for any other index
    /// to the cluster admin), or a removal of what one of them wrote before rename_index renamed it, as Stroom keeps
    /// with the pipeline. A template for an old name is not committed again.
    private String elasticsearchProblem(final String request, final Set<DocRef> pipelines) {
        final String shape = elasticsearchShapeProblem(request);
        if (shape != null) {
            return shape;
        }
        final String firstLine = request.strip().lines().findFirst().orElse("").strip();
        final Set<String> indexes = new HashSet<>();
        final Set<String> removable = new HashSet<>();
        for (final DocRef pipeline : pipelines) {
            indexes.addAll(lookup.elasticIndexNames(pipeline));
            removable.addAll(lookup.formerElasticIndexNames(pipeline));
        }
        removable.addAll(indexes);
        final Matcher put = PUT_TEMPLATE.matcher(firstLine);
        if (put.matches()) {
            final String template = put.group(1);
            return indexes.stream().anyMatch(index -> namedAfter(template, index))
                    ? null
                    : "the template is not named after an index of the pipelines here.";
        }
        final Matcher delete = DELETE_TEMPLATE.matcher(firstLine);
        if (delete.matches()) {
            final String template = delete.group(1);
            return removable.stream().anyMatch(index -> namedAfter(template, index))
                    ? null
                    : "the template is not named after an index of the pipelines here.";
        }
        Matcher matcher = DELETE_DATA_STREAM.matcher(firstLine);
        if (!matcher.matches()) {
            matcher = DELETE_INDEX.matcher(firstLine);
        }
        final String name = matcher.matches()
                ? matcher.group(1)
                : "";
        return removable.stream().anyMatch(index -> namesIndex(index, name))
                ? null
                : "it does not name an index of the pipelines here.";
    }

    /// @param template  A template's name, as a request gives it.
    /// @param indexName An index name a pipeline writes to, which may hold variables.
    /// @return True if the template is named after the index as the build tools name it
    /// ([IndexingHelpers#templateTarget]), or with more after that name. An index name that starts with a variable
    /// says nothing of what the template must be named.
    static boolean namedAfter(final String template, final String indexName) {
        if (fixedPart(indexName).isEmpty()) {
            return false;
        }
        return template.startsWith(IndexingHelpers.templateTarget(indexName).name());
    }

    /// @param indexName An index name a pipeline writes to, which may hold variables the pipeline fills in from
    ///                  each document, e.g. `stroom-ecs-twitter-v1-{_suffixName}`.
    /// @param name      The name of an index, as a request gives it.
    /// @return True if the pipeline may write to the index: the name is the index name, or one it may make, with
    /// each variable filled in. An index name that starts with a variable could make almost any name, so only
    /// matches itself.
    static boolean namesIndex(final String indexName, final String name) {
        if (indexName.equals(name)) {
            return true;
        }
        if (fixedPart(indexName).isEmpty() || indexName.indexOf('{') < 0) {
            return false;
        }
        final StringBuilder regex = new StringBuilder();
        int from = 0;
        while (from < indexName.length()) {
            final int open = indexName.indexOf('{', from);
            final int close = open < 0
                    ? -1
                    : indexName.indexOf('}', open);
            if (open < 0 || close < 0) {
                regex.append(Pattern.quote(indexName.substring(from)));
                break;
            }
            regex.append(Pattern.quote(indexName.substring(from, open))).append(VARIABLE_VALUE);
            from = close + 1;
        }
        return name.matches(regex.toString());
    }

    // The start of an index name, before any variable in it.
    private static String fixedPart(final String indexName) {
        final int variable = indexName.indexOf('{');
        return variable < 0
                ? indexName
                : indexName.substring(0, variable);
    }

    /// @return What a filter selects and how fast it processes, as Stroom has it.
    private static String describe(final ProcessorFilter filter, final ToolTimeZone zone) {
        final String selection = ExpressionDescriber.describe(
                NullSafe.get(filter.getQueryData(), QueryData::getExpression));
        final StringBuilder sb = new StringBuilder(selection == null
                ? "Processes all data"
                : "Processes data where " + selection);
        NullSafe.consume(filter.getMinMetaCreateTimeMs(), ms -> sb.append(", created after ")
                .append(zone.dateTime(ms)));
        NullSafe.consume(filter.getMaxMetaCreateTimeMs(), ms -> sb.append(", created before ")
                .append(zone.dateTime(ms)));
        if (filter.isReprocess()) {
            sb.append(", processing it again");
        }
        sb.append(filter.getMaxProcessingTasks() > 0
                ? ". At most " + filter.getMaxProcessingTasks() + " tasks at a time."
                : ". No limit on tasks at a time.");
        if (filter.getMinMetaCreateTimeMs() != null || filter.getMaxMetaCreateTimeMs() != null) {
            sb.append(' ').append(zone.stated());
        }
        return truncate(sb.toString(), MAX_DETAILS_CHARS);
    }

    private static DocRef docRef(final Object value) {
        if (!(value instanceof final Map<?, ?> map)) {
            return null;
        }
        final String type = string(map.get("type"));
        final String uuid = string(map.get("uuid"));
        if (type == null
            || uuid == null
            || !DOC_TYPE_PATTERN.matcher(type).matches()
            || !UUID_PATTERN.matcher(uuid).matches()) {
            return null;
        }
        // The name is the server's, so it is not used; Stroom looks up its own.
        return new DocRef(type, uuid.toLowerCase(Locale.ROOT));
    }

    private static Integer integer(final Object value) {
        if (value instanceof final Integer i && i > 0) {
            return i;
        }
        if (value instanceof final Long l && l > 0 && l <= Integer.MAX_VALUE) {
            return l.intValue();
        }
        return null;
    }

    private static String string(final Object value) {
        return value instanceof final String s
                ? s
                : null;
    }

    private static String truncate(final String text, final int max) {
        return text.length() > max
                ? text.substring(0, max) + "…"
                : text;
    }
}
