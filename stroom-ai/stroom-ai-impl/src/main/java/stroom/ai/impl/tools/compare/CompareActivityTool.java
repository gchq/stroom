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

package stroom.ai.impl.tools.compare;

import stroom.ai.api.ElasticIndexResolver;
import stroom.ai.api.ElasticKeyStreams;
import stroom.ai.api.ElasticKeyStreams.Transform;
import stroom.ai.impl.AiAuditLog;
import stroom.ai.impl.AiWorkspaceConfig;
import stroom.ai.impl.McpElicitations;
import stroom.ai.impl.tools.AbstractWorkspaceTool;
import stroom.ai.impl.tools.CallProgress;
import stroom.ai.impl.tools.ToolCall;
import stroom.ai.impl.tools.ToolCallContext;
import stroom.ai.impl.tools.ToolDefinition;
import stroom.ai.impl.tools.ToolDescription;
import stroom.ai.impl.tools.ToolName;
import stroom.ai.impl.tools.ToolPermissions;
import stroom.ai.impl.tools.ToolResult;
import stroom.ai.impl.tools.ToolSchema;
import stroom.ai.impl.tools.ToolSchema.ArraySchema;
import stroom.ai.impl.tools.ToolSchema.ObjectSchema;
import stroom.ai.impl.tools.ToolSchema.StringSchema;
import stroom.ai.impl.tools.ToolStoppedException;
import stroom.ai.impl.tools.ToolTables;
import stroom.ai.impl.tools.UserQuestions;
import stroom.ai.impl.tools.accounts.AccountLinking;
import stroom.ai.impl.tools.accounts.AccountLinksKept;
import stroom.ai.impl.tools.accounts.AccountLinksKept.Kept;
import stroom.ai.impl.tools.accounts.Identity;
import stroom.ai.impl.tools.accounts.IdentitySources;
import stroom.ai.impl.tools.catalogue.TimelinePeriod;
import stroom.ai.impl.tools.catalogue.TimelineRoles;
import stroom.ai.impl.tools.compare.ActivityProfiles.Fields;
import stroom.ai.impl.tools.compare.ActivityProfiles.Scope;
import stroom.ai.impl.tools.compare.ActivityScoring.FeedSpan;
import stroom.ai.impl.tools.compare.ActivityScoring.PeerData;
import stroom.ai.impl.tools.compare.ActivityScoring.Scored;
import stroom.ai.impl.tools.compare.ActivityScoring.SourceData;
import stroom.ai.impl.tools.compare.ActivityScoring.Spec;
import stroom.ai.impl.tools.compare.ActivityScoring.Unit;
import stroom.ai.impl.tools.compare.AggregateQuery.Source;
import stroom.ai.impl.tools.compare.AggregateRunner.Context;
import stroom.ai.impl.tools.compare.AggregateRunner.Table;
import stroom.ai.impl.tools.instructions.AccountRules;
import stroom.ai.impl.tools.instructions.IdentityLine;
import stroom.ai.impl.tools.instructions.InstructionRules;
import stroom.ai.impl.tools.instructions.ScoringPolicy;
import stroom.ai.impl.tools.query.AttachedSources;
import stroom.ai.impl.tools.query.AttachedSources.Attached;
import stroom.ai.impl.tools.query.DataSourceAccess;
import stroom.ai.impl.tools.query.EsqlQueryTool;
import stroom.ai.impl.tools.query.IndexDataCheck;
import stroom.ai.impl.tools.query.OverlappingIndexes;
import stroom.ai.impl.tools.query.SourceFilters;
import stroom.ai.impl.tools.query.StroomQlDatePoints;
import stroom.ai.impl.tools.sequence.EqlSequenceResults;
import stroom.ai.impl.tools.skills.SkillCatalogue;
import stroom.ai.impl.tools.streams.StreamProvenance;
import stroom.ai.impl.tools.time.ToolTimeZone;
import stroom.ai.impl.tools.time.UserTimeZones;
import stroom.ai.impl.tools.timeline.EventChains;
import stroom.ai.impl.tools.timeline.PersonScope;
import stroom.ai.impl.tools.timeline.TimelineFields;
import stroom.ai.impl.workspace.ChatWorkspace;
import stroom.ai.impl.workspace.SessionWorkspace;
import stroom.ai.impl.workspace.ToolDeadline;
import stroom.ai.impl.workspace.WorkspaceException;
import stroom.ai.impl.workspace.WorkspacePath;
import stroom.ai.shared.AiToolCategory;
import stroom.docref.DocRef;
import stroom.index.shared.LuceneIndexDoc;
import stroom.query.api.ExpressionOperator;
import stroom.query.api.datasource.FieldType;
import stroom.query.api.datasource.QueryField;
import stroom.query.impl.QueryService;
import stroom.search.elastic.shared.ElasticIndexDoc;
import stroom.security.shared.DocumentPermission;
import stroom.task.api.TaskTerminatedException;
import stroom.util.json.JsonUtil;
import stroom.util.logging.LambdaLogger;
import stroom.util.logging.LambdaLoggerFactory;
import stroom.util.shared.NullSafe;

import io.modelcontextprotocol.spec.McpSchema.ElicitResult;
import jakarta.inject.Inject;
import jakarta.inject.Provider;

import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.SortedMap;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.function.Predicate;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;

/// `compare_activity` - compares one person's activity in a window with their own baseline (and, when asked, with
/// their peers'), from
/// index aggregates only (ES|QL on Elastic Indexes, StroomQL on others, in monthly slices in parallel), never the
/// events themselves: 12 months is a few thousand numbers. The features, checks and scoring are
/// [ActivityProfiles] and [ActivityScoring]; the peers' groups are read from one event each ([PeerGroups]). The
/// model gets at most [#MAX_FINDINGS] ranked findings, worded as indicators with an alternative explanation, and a
/// line a month; the daily profile, the monthly rollup and every finding are workspace files. A re-run asks only for
/// the days since ([CachedAggregates]).
public class CompareActivityTool extends AbstractWorkspaceTool {

    private static final LambdaLogger LOGGER = LambdaLoggerFactory.getLogger(CompareActivityTool.class);

    static final String PERSON_ARG = "person";
    static final String LOGON_IDS_ARG = "logon_ids";
    static final String LOGON_FORMS_ARG = PersonScope.LOGON_FORMS_ARG;
    static final String PERSON_FIELD_ARG = "person_field";
    static final String USER_FIELD_ARG = "user_field";
    static final String WINDOW_FROM_ARG = "window_from";
    static final String WINDOW_TO_ARG = "window_to";
    static final String BASELINE_FROM_ARG = "baseline_from";
    static final String BASELINE_TO_ARG = "baseline_to";
    static final String UNIT_ARG = "unit";
    static final String SOURCES_ARG = "sources";
    static final String SUM_FIELDS_ARG = "sum_fields";
    static final String BREADTH_FIELDS_ARG = "breadth_fields";
    static final String LEAVE_ARG = "leave";
    static final String EXCEPTIONS_ARG = "exceptions";
    static final String PEERS_ARG = "peers";
    static final String CATEGORIES_ARG = "categories";
    static final String CATEGORY_FIELD_ARG = "category_field";
    static final String CATEGORY_LIST_ARG = "category_list";
    static final String CATEGORY_CORRECTIONS_ARG = "category_corrections";
    static final String CATEGORIES_FILE = "activity-categories.csv";
    static final String ACCESS_FIELD_ARG = "access_field";
    static final String COUNTRY_FIELD_ARG = "country_field";
    static final String LOCATION_ARG = "location";
    /// The end of a field holding a country code, as the ECS geo fields are named (`source.geo.country_iso_code`).
    static final String COUNTRY_SUFFIX = ".geo.country_iso_code";
    /// The end of a geo point field, as the ECS geo fields are named (`source.geo.location`).
    static final String POINT_SUFFIX = ".geo.location";
    /// The flat profile's country field (a country code, e.g. where a sign-in came from).
    static final String FLAT_COUNTRY = "Country";
    /// The flat profile's category field (the source's own category of what an event reached).
    static final String FLAT_CATEGORY = "Category";
    /// The end of an ECS-style category field (`url.category`).
    static final String CATEGORY_SUFFIX = ".category";
    /// ECS's category of the event itself (authentication, network...), not of what it reached: never a category
    /// field here.
    static final String EVENT_CATEGORY = "event.category";
    static final String PEER_ELEMENT_ARG = "peer_element";
    static final String SCOPE_ARG = "scope";
    /// The scope of one person's comparison (the default).
    static final String PERSON_SCOPE = "person";
    /// The scope of a population screen: everyone in the sources, each against their own baseline, ranked.
    static final String POPULATION = "population";
    static final String WHERE_ARG = "where";
    static final String RARE_ARG = "rare";
    static final String PEER_FIELD_ARG = "peer_field";
    static final String TYPE_ROLES_ARG = "type_roles";
    static final String RUN_ANYWAY_ARG = "run_anyway";
    static final String LEAVE_OUT_ACCOUNTS_ARG = "leave_out_accounts";
    static final String SCREEN_ACCOUNTS_ARG = "screen_accounts";
    static final String SKILL_ARG = "skill";
    /// One feature of the person's last comparison explained, step by step ([CompareExplain]).
    static final String EXPLAIN_ARG = "explain";
    /// The folder a population screen's pages are kept in, under its own.
    static final String PAGES_FOLDER = ScreenPages.PAGES_DIR + "/";
    static final String EQUALS = "EQUALS";
    static final String IN = "IN";
    private static final Pattern PERSON_DATES = Pattern.compile("\\s*([^\\s:]+):?\\s+(\\d{4}-\\d{2}-\\d{2}.*)",
            Pattern.DOTALL);
    /// The days a population screen's window is by default.
    static final int SCREEN_WINDOW_DAYS = 182;
    /// The days a population screen's baseline and window are together by default (long enough for a drift).
    static final int SCREEN_DAYS = 365;
    // The offset of a source's feeds aggregate.
    private static final String FEEDS = "feeds";
    // A screen's aggregate of each keyword field's distinct values, to offer for rare.
    private static final String FIELDS = "fields";
    // A screen's aggregate of the rare field's values.
    private static final String RARE_TABLE = "rare";
    static final String INCLUDE_TARGETS_ARG = "include_targets";
    static final String TARGET_PERSON_FIELD_ARG = "target_person_field";
    static final String TARGET_USER_FIELD_ARG = "target_user_field";
    /// The most findings the result gives; the rest are in the findings file.
    static final int MAX_FINDINGS = 20;
    /// The most people whose group is read from their events in a call.
    static final int MAX_PEOPLE = 200;
    /// The days a window is by default.
    static final int DEFAULT_WINDOW_DAYS = 30;
    /// The days a baseline is by default.
    static final int DEFAULT_BASELINE_DAYS = 180;
    /// The longest period, in days.
    static final int MAX_DAYS = 3 * 366;
    static final String FOLDER = "/outputs/compare/";
    static final String PROFILE_FILE = "daily-profile.csv";
    static final String MONTHLY_FILE = "monthly-totals.csv";
    static final String FINDINGS_FILE = "baseline-departures.csv";
    static final String VALUES_FILE = "feature-values.csv";
    static final String CACHE_FILE = "aggregates-cache.json";
    static final String PEERS_FORM = "compare-peers";
    private static final Pattern DATE = Pattern.compile("\\d{4}-\\d{2}-\\d{2}");
    private static final Pattern RANGE = Pattern.compile("\\s*(\\d{4}-\\d{2}-\\d{2})\\s*(?:(?:\\.\\.|/|\\s+to\\s+|"
                                                         + "\\s+-\\s+)\\s*(\\d{4}-\\d{2}-\\d{2}))?\\s*");
    private static final Pattern UNSAFE = Pattern.compile("[^A-Za-z0-9._-]+");
    private static final String READ_FIRST = "Read the groups of the first " + MAX_PEOPLE;
    private static final String NO_PEERS = "Compare without peers";

    private final DataSourceAccess dataSourceAccess;
    private final Provider<QueryService> queryServiceProvider;
    private final Provider<? extends AggregateRunner> runnerProvider;
    private final TimelineFields timelineFields;
    private final PeerGroups peerGroups;
    // Reads an identity source; unbound in a test's wiring (none read).
    private IdentitySources identitySources;
    private final AiAuditLog auditLog;
    private final Provider<StreamProvenance> streamProvenanceProvider;
    private final IndexDataCheck indexDataCheck;
    private ScoringProfile.Skills skills = ScoringProfile.Skills.NONE;
    // Reads an Elastic Index's events for a skill's chain counts; unbound in a test's wiring (none counted).
    private Provider<ElasticKeyStreams> keyStreams;
    // Resolves each index's name, to read docs over the same indices once; unbound in a test's wiring.
    private Provider<ElasticIndexResolver> indexResolverProvider;
    // Gives the table or dashboard attached to the chat; unbound in a test's wiring (none attached).
    private AttachedSources attachedSources;

    /// @param workspace            The chats' workspaces.
    /// @param dataSourceAccess     Finds the indexes the user can use.
    /// @param queryServiceProvider Gives each index's fields.
    /// @param runnerProvider       Runs the aggregates.
    /// @param timelineFields       Finds each index's person, user and breadth fields.
    /// @param peerGroups           Reads the peers' groups.
    /// @param auditLog             Audits what each index was searched for.
    /// @param streamProvenanceProvider Gives each stream's feed, to tell a source's feeds apart.
    /// @param indexDataCheck       Leaves the default indexes holding no documents in the period out.
    /// @param skillCatalogueProvider Finds the skill being run, for its `## Scoring` policy.
    @Inject
    CompareActivityTool(final ChatWorkspace workspace,
                        final DataSourceAccess dataSourceAccess,
                        final Provider<QueryService> queryServiceProvider,
                        final Provider<IndexAggregates> runnerProvider,
                        final TimelineFields timelineFields,
                        final PeerGroups peerGroups,
                        final AiAuditLog auditLog,
                        final Provider<StreamProvenance> streamProvenanceProvider,
                        final IndexDataCheck indexDataCheck,
                        final Provider<SkillCatalogue> skillCatalogueProvider) {
        super(ToolName.COMPARE_ACTIVITY, workspace);
        this.skills = ScoringProfile.Skills.of(skillCatalogueProvider);
        this.indexDataCheck = indexDataCheck;
        this.streamProvenanceProvider = streamProvenanceProvider;
        this.dataSourceAccess = dataSourceAccess;
        this.queryServiceProvider = queryServiceProvider;
        this.runnerProvider = runnerProvider;
        this.timelineFields = timelineFields;
        this.peerGroups = peerGroups;
        this.auditLog = auditLog;
    }

    /// For tests: the aggregates run by the runner given (e.g. over events held in memory).
    ///
    /// @param workspace            The chats' workspaces.
    /// @param dataSourceAccess     Finds the indexes the user can use.
    /// @param queryServiceProvider Gives each index's fields.
    /// @param runner               Runs the aggregates.
    /// @param timelineFields       Finds each index's person, user and breadth fields.
    /// @param peerGroups           Reads the peers' groups.
    /// @param auditLog             Audits what each index was searched for.
    /// @param streamProvenance     Gives each stream's feed.
    /// @param indexDataCheck       Leaves the default indexes holding no documents in the period out.
    CompareActivityTool(final ChatWorkspace workspace,
                        final DataSourceAccess dataSourceAccess,
                        final Provider<QueryService> queryServiceProvider,
                        final AggregateRunner runner,
                        final TimelineFields timelineFields,
                        final PeerGroups peerGroups,
                        final AiAuditLog auditLog,
                        final StreamProvenance streamProvenance,
                        final IndexDataCheck indexDataCheck) {
        super(ToolName.COMPARE_ACTIVITY, workspace);
        this.indexDataCheck = indexDataCheck;
        this.streamProvenanceProvider = () -> streamProvenance;
        this.dataSourceAccess = dataSourceAccess;
        this.queryServiceProvider = queryServiceProvider;
        this.runnerProvider = () -> runner;
        this.timelineFields = timelineFields;
        this.peerGroups = peerGroups;
        this.auditLog = auditLog;
    }

    /// @param identitySources Reads the identity source a call uses, where one is named.
    @com.google.inject.Inject(optional = true)
    void setIdentitySources(final IdentitySources identitySources) {
        this.identitySources = identitySources;
    }

    /// @param indexResolverProvider Resolves each Elastic Index's name to its concrete indices, so a doc whose
    ///                              indices are all within another's is read once.
    @com.google.inject.Inject(optional = true)
    void setIndexResolver(final Provider<ElasticIndexResolver> indexResolverProvider) {
        this.indexResolverProvider = indexResolverProvider;
    }

    /// @param attachedSources Gives the table or dashboard attached to the chat: the default sources where the call
    ///                        names none.
    @com.google.inject.Inject(optional = true)
    void setAttachedSources(final AttachedSources attachedSources) {
        this.attachedSources = attachedSources;
    }

    /// @param keyStreams Reads an Elastic Index's events in person order, for a skill's chain counts in a screen.
    @com.google.inject.Inject(optional = true)
    void setKeyStreams(final Provider<ElasticKeyStreams> keyStreams) {
        this.keyStreams = keyStreams;
    }

    /// For tests: an Elastic Index's events read from the key streams given, for a skill's chain counts.
    ///
    /// @param keyStreams Reads the events in person order.
    /// @return This tool.
    CompareActivityTool withKeyStreams(final ElasticKeyStreams keyStreams) {
        this.keyStreams = () -> keyStreams;
        return this;
    }

    /// For tests: the skills a call's `skill` names are found in.
    ///
    /// @param skills Finds a skill's `## Scoring` section by name.
    /// @return This tool.
    CompareActivityTool withSkills(final ScoringProfile.Skills skills) {
        this.skills = skills;
        return this;
    }

    @Override
    public ToolPermissions permissions() {
        return ToolPermissions.builder()
                .checksDocuments(DocumentPermission.USE)
                .note("Use on every index is checked, as for any search, again by Stroom as each aggregate runs. "
                      + "The peers' groups are read from one event each as the data viewer reads it (View Data, "
                      + "and the stream store's check on each stream's feed); without View Data there are no "
                      + "peers. No permission of its own: the tool policies decide who may compare a person's "
                      + "activity.")
                .build();
    }

    /// Offered to a user who can use an Elastic or Lucene index.
    ///
    /// @return True if the user can use one.
    @Override
    public boolean isUsable() {
        return dataSourceAccess.canUseAny(ElasticIndexDoc.TYPE) || dataSourceAccess.canUseAny(LuceneIndexDoc.TYPE);
    }

    @Override
    public boolean usesRunSlot() {
        // It runs searches.
        return true;
    }

    @Override
    public AiToolCategory category() {
        return AiToolCategory.SEARCH;
    }

    @Override
    public ToolDefinition definition() {
        return ToolDefinition.builder(toolName())
                .description(ToolDescription.builder()
                        .general("Compares one person's activity in a window with their own baseline, from "
                                 + "index aggregates only, never the events: volume (events, active hours, sums), "
                                 + "rhythm (first and last of the day, hour of the week), breadth (distinct "
                                 + "values) and novelty (values first seen). Scored in code: robust z-scores, "
                                 + "change points with their date, drifts, values started and stopped; coverage "
                                 + "gaps (by day across every feed of the source: a day with none from any is a "
                                 + "gap, not quiet), leave, source-wide shifts, feeds joining or leaving (each "
                                 + "feed's first and last day listed) and fields starting or stopping being held "
                                 + "(e.g. a person id only from a reprocessed range) are checked first. Also "
                                 + "scored: each AGENTS ## Exclusions pattern's own days, and the share of their "
                                 + "active days each usual source reports them. Gives at most "
                                 + MAX_FINDINGS + " ranked findings, each an indicator with its evidence and an "
                                 + "alternative explanation (never a conclusion about the person: say so), a line "
                                 + "a month, and CSV files of the daily profile and monthly rollup. Give person "
                                 + "(the person id) or logon_ids where there is none. include_targets scores what was "
                                 + "done to the person apart (a group granted, a reset, MFA changed, failed "
                                 + "logons against them; about 2 more queries a month per source). Categories and "
                                 + "location are on by default where a source has a category or country field "
                                 + "(about 1 more query a month each per source). peers (only when the question "
                                 + "compares them with their team or organisation) also compares them with the "
                                 + "others of their UserDetails Organisation, read from one event each (about 1 "
                                 + "more query a month per source); access_field is asked for too. A date alone is "
                                 + "a whole day in time_zone: window_from 2026-06-01 "
                                 + "and window_to 2026-06-30 are all of June. scope: population (no person) screens "
                                 + "everyone in the sources instead, each against their own baseline by the same "
                                 + "aggregates and scoring (12 months by default), ranked: the top "
                                 + PopulationScreen.TOP + " with their findings, how many others were scored, "
                                 + "where to limit the events screened, rare for a keyword field's values few "
                                 + "people hold.")
                        .chatOnly(" Drill into flagged days with activity_timeline.")
                        .build())
                .parameters(ObjectSchema.builder()
                        .addEnumProperty(SCOPE_ARG, List.of(PERSON_SCOPE, POPULATION), "person (default): one "
                                + "person's comparison. population: a screen of everyone in the sources (no person "
                                + "or logon_ids), each against their own baseline, ranked; the window by default the "
                                + "last " + SCREEN_WINDOW_DAYS + " days of " + SCREEN_DAYS + "; leave and "
                                + "exceptions may start with a person id (P10001 2026-05-11..2026-05-15: reason).")
                        .addProperty(WHERE_ARG, ArraySchema.builder()
                                .items(ObjectSchema.builder()
                                        .description("One condition on an index field.")
                                        .addStringProperty("field", "The index's field.")
                                        .addEnumProperty("condition", List.of(EQUALS, IN), "EQUALS (default, "
                                                                                          + "exact) or IN.")
                                        .addStringProperty("value", "The value; IN: values separated by commas.")
                                        .required("field")
                                        .build())
                                .description("scope population only: conditions every event screened meets, "
                                             + "all of them, e.g. [{\"field\": \"process.name\", \"value\": "
                                             + "\"powershell.exe\"}]; a source without the field is left out.")
                                .build())
                        .addStringProperty(RARE_ARG, "scope population only: a keyword field (a domain, process, "
                                                     + "host) whose values held by very few people (at most "
                                                     + RareValues.MIN_PEOPLE + " or 1% of those screened) are "
                                                     + "listed, ranked by rarity and by how new they are for the "
                                                     + "person (one more aggregate a source). Off unless given: "
                                                     + "the result then lists the fields with many values.")
                        .addStringProperty(PEER_FIELD_ARG, "scope population only: the indexed field holding each "
                                                           + "person's group (e.g. user.department): a screen's "
                                                           + "peers come from it alone, a sample of each group.")
                        .addProperty(TYPE_ROLES_ARG, stringArraySchema("scope population only: a list of event "
                                                                       + "types' timeline roles, each 'type: role' "
                                                                       + "(badge_in: period_start on_site), for "
                                                                       + "the periods and consistency features; "
                                                                       + "else AGENTS ## Event types, or the "
                                                                       + "element and Action fields."))
                        .addBooleanProperty(RUN_ANYWAY_ARG, "scope population only: true once the user agreed to "
                                                            + "a large screen whose estimate was returned.")
                        .addProperty(LEAVE_OUT_ACCOUNTS_ARG, stringArraySchema("scope population only: more "
                                                                               + "account shapes (globs, svc_*) "
                                                                               + "left out of the people ranked, "
                                                                               + "as ## Accounts never: lines "
                                                                               + "are; offered as one."))
                        .addBooleanProperty(SCREEN_ACCOUNTS_ARG, "scope population only: true to screen the "
                                                                 + "accounts never: lines name too, each against "
                                                                 + "its own baseline, ranked apart from people.")
                        .addProperty(EXPLAIN_ARG, ObjectSchema.builder()
                                .description("Only when the user asks how a finding was scored or why someone "
                                             + "wasn't flagged: {feature, source?, day?} of the person's last "
                                             + "comparison in this chat, explained step by step with no new "
                                             + "query.")
                                .addStringProperty(CompareExplain.FEATURE_KEY, "The feature, as a finding names "
                                                                               + "it, e.g. events.")
                                .addStringProperty(CompareExplain.SOURCE_KEY, "Optional: the source, as a "
                                                                              + "finding names it.")
                                .addStringProperty(CompareExplain.DAY_KEY, "Optional: a day, yyyy-MM-dd.")
                                .required(CompareExplain.FEATURE_KEY)
                                .build())
                        .addStringProperty(SKILL_ARG, "Optional: the name of the skill being run, whose ## Scoring "
                                                      + "policy (features, weights, threshold, window, rank, "
                                                      + "peers) it scores under; the guards always apply. Every "
                                                      + "result names its scoring profile. A screen under it also "
                                                      + "counts its Event chains' chain lines a day.")
                        .addStringProperty(PERSON_ARG, "The person id, as the indexes' person field holds it.")
                        .addStringProperty(IdentitySources.IDENTITY_ARG, "Optional: an identity source for this "
                                                                         + "call only, as an ## Accounts identity "
                                                                         + "line is written: <type> <name> {<uuid>}, "
                                                                         + "person <field>, accounts <field>; only "
                                                                         + "when the user says. Or \"find\", "
                                                                         + "only when the user asks for one, to "
                                                                         + "look for an index holding a person id "
                                                                         + "and accounts to offer (none is looked "
                                                                         + "for otherwise).")
                        .addProperty(LOGON_IDS_ARG, stringArraySchema("Logon ids (accounts) to use where an index "
                                                                      + "has no person field, each kept visible; "
                                                                      + "other accounts aren't included; matched "
                                                                      + "exactly, so give each written form (jsmith, "
                                                                      + "CORP\\jsmith)."))
                        .addProperty(LOGON_FORMS_ARG, ArraySchema.builder()
                                .items(new ToolSchema.EnumSchema(null, PersonScope.LOGON_FORMS))
                                .description("Optional: only when the user (or a skill) says logons are written "
                                             + "with a domain (CORP\\jsmith) or as an email: strip_domain (both "
                                             + "forms), lowercase; applied to the user field of every Elastic "
                                             + "source read by logon_ids. Slower: a scripted field over every event "
                                             + "in the period. Exact by default.")
                                .build())
                        .addStringProperty(PERSON_FIELD_ARG, "Optional: the person field, where the AGENTS doc's "
                                                             + "## Fields or the convention don't give it.")
                        .addStringProperty(USER_FIELD_ARG, "Optional: the user (logon id) field, likewise.")
                        .addStringProperty(WINDOW_FROM_ARG, "The window's first day: a date (yyyy-MM-dd, from "
                                                            + "the start of that day), an ISO 8601 time or "
                                                            + "Stroom's now()-30d (default " + DEFAULT_WINDOW_DAYS
                                                            + " days before window_to).")
                        .addStringProperty(WINDOW_TO_ARG, "The window's last day: a date (yyyy-MM-dd) is "
                                                          + "included, to the end of that day; a time or "
                                                          + "expression is the exclusive end (default now()).")
                        .addStringProperty(BASELINE_FROM_ARG, "The baseline's first day, likewise (default "
                                                              + DEFAULT_BASELINE_DAYS + " days before "
                                                              + "baseline_to).")
                        .addStringProperty(BASELINE_TO_ARG, "The baseline's last day, as window_to (default the "
                                                            + "day before window_from; window_from's own date is "
                                                            + "read as ending there).")
                        .addEnumProperty(UNIT_ARG, List.of("day", "week", "month"), "What the window is compared "
                                                                                   + "in (default week).")
                        .addProperty(SOURCES_ARG, ArraySchema.builder()
                                .items(StringSchema.builder().build())
                                .description(ToolDescription.builder()
                                        .general("The indexes by name or uuid (default: ")
                                        .chatOnly("an attached table's query or dashboard's sources, else ")
                                        .general("every Elastic and Lucene index you can use with a person or user "
                                                 + "field).")
                                        .build())
                                .build())
                        .addProperty(SUM_FIELDS_ARG, stringArraySchema("Numeric fields to sum a day, e.g. bytes "
                                                                       + "sent."))
                        .addProperty(BREADTH_FIELDS_ARG, stringArraySchema("Fields whose distinct and new values "
                                                                           + "to count a day (default: the host, "
                                                                           + "application and object fields "
                                                                           + "found)."))
                        .addProperty(LEAVE_ARG, stringArraySchema("The person's leave, each yyyy-MM-dd..yyyy-MM-dd, "
                                                                  + "from the question, skill or AGENTS doc: not "
                                                                  + "scored."))
                        .addProperty(EXCEPTIONS_ARG, stringArraySchema("Approved exceptions, each "
                                                                       + "yyyy-MM-dd..yyyy-MM-dd: reason (e.g. an "
                                                                       + "approved migration), from the question, "
                                                                       + "skill or AGENTS doc: not scored."))
                        .addBooleanProperty(PEERS_ARG, "Also compare with peers, the others of their Organisation "
                                + "(default false).")
                        .addBooleanProperty(CATEGORIES_ARG, "Add events a day by category (personal cloud "
                                                            + "storage, webmail, job search...): from the index's "
                                                            + "category field (category_field, AGENTS 'category:', "
                                                            + "Category or *.category), on by default where it has "
                                                            + "one. true with no such field: the first breadth "
                                                            + "field's values classified by the model (marked "
                                                            + "inferred; model calls). false: off.")
                        .addStringProperty(CATEGORY_FIELD_ARG, "Optional: the index's own category field, e.g. a "
                                                               + "proxy's URL category, where it isn't found.")
                        .addProperty(CATEGORY_LIST_ARG, stringArraySchema("The site's own categories, each "
                                                                          + "value=category (from the AGENTS doc "
                                                                          + "or skill): override the rest."))
                        .addStringProperty(ACCESS_FIELD_ARG, "Optional: a field of the resources people reach "
                                                             + "(shares, repositories, sites, record types): the "
                                                             + "baseline's people and resources are clustered, and "
                                                             + "the window's access outside the person's cluster "
                                                             + "found.")
                        .addBooleanProperty(LOCATION_ARG, "Look for new countries, impossible travel and activity "
                                                          + "abroad on leave, from the index's country field "
                                                          + "(country_field, AGENTS 'country:', "
                                                          + "*.geo.country_iso_code or Country): on by default "
                                                          + "where it has one; false: off.")
                        .addStringProperty(COUNTRY_FIELD_ARG, "Optional: the country field, where it isn't found.")
                        .addProperty(CATEGORY_CORRECTIONS_ARG, stringArraySchema("Corrections of categories "
                                                                                 + "inferred, each "
                                                                                 + "value=category: kept for "
                                                                                 + "re-runs."))
                        .addBooleanProperty(INCLUDE_TARGETS_ARG, "Also score what was done to the person (their "
                                                                 + "target fields), as its own findings group, "
                                                                 + "never in their volume, rhythm, breadth or peers "
                                                                 + "(default false).")
                        .addStringProperty(TARGET_PERSON_FIELD_ARG, "Optional: the field holding the person an "
                                                                    + "event was done to (AGENTS 'target person:', "
                                                                    + "ECS user.target.id).")
                        .addStringProperty(TARGET_USER_FIELD_ARG, "Optional: the field holding the account an "
                                                                  + "event was done to (AGENTS 'target user:', ECS "
                                                                  + "user.target.name).")
                        .addEnumProperty(PEER_ELEMENT_ARG, PeerGroups.ELEMENTS.stream().sorted().toList(),
                                "The UserDetails element peers share (default Organisation).")
                        .addStringProperty(UserTimeZones.ARG, UserTimeZones.DESCRIPTION
                                                              + " The person's days and hours are in it.")
                        .build())
                .build();
    }

    @Override
    protected Duration timeLimit(final ToolCallContext context) {
        // Many aggregates, each within the query time limit.
        return limits(context).getQueryTimeLimit().getDuration().multipliedBy(4);
    }

    /// A population screen may run as long as the screen time limit (`screenTimeLimit`): it reads every person's
    /// daily profile in pages, showing its progress, until it ends or the user stops it; one person's comparison
    /// keeps [#timeLimit(ToolCallContext)].
    ///
    /// @param request The model's call.
    /// @param context The call's context.
    /// @return The time limit.
    @Override
    protected Duration timeLimit(final ToolCall request, final ToolCallContext context) {
        final Duration person = timeLimit(context);
        final String scope = NullSafe.trim(stringArg(request, SCOPE_ARG)).toLowerCase(Locale.ROOT);
        if (!POPULATION.equals(scope)) {
            return person;
        }
        final Duration screen = NullSafe.getOrElse(limits(context).getScreenTimeLimit(),
                duration -> duration.getDuration(), person);
        return screen.compareTo(person) > 0
                ? screen
                : person;
    }

    @Override
    protected ToolResult run(final ToolCall call, final ToolCallContext context) {
        // Where the call names no sources, the table or dashboard attached to the chat gives them: a table its time
        // range too, as the window where the call gives none, only where its query is what is read. A table's data
        // source holding no documents in its time range is passed over, and the comparison made again with the usual
        // sources and window.
        final Attached attached = attached(call, context);
        try {
            return compare(call, context, attached);
        } catch (final TablePassedOver e) {
            return compare(call, context, e.instead());
        }
    }

    // The comparison or screen, with what is attached.
    private ToolResult compare(final ToolCall call, final ToolCallContext context, final Attached attached) {
        final ToolCall request = readsTablePeriod(call, attached)
                ? attached.withPeriod(call, WINDOW_FROM_ARG, WINDOW_TO_ARG)
                : call;
        // True where the table's time range is the window (the call giving none).
        final boolean tablePeriod = request != call;
        if (population(request)) {
            final ScreenStop stop = new ScreenStop();
            try {
                return screen(request, context, stop, attached, tablePeriod);
            } catch (final TaskTerminatedException e) {
                // Stopped part way: said as how far it got, never a ranking of some of the people as the screen's.
                throw stop.stopped(e);
            }
        }
        if (!NullSafe.isBlankString(stringArg(request, RARE_ARG)) || argsMap(request).get(WHERE_ARG) != null) {
            throw new WorkspaceException(WHERE_ARG + " and " + RARE_ARG + " are for " + SCOPE_ARG + ": " + POPULATION
                                         + " (a screen of everyone); one person's comparison reads all their "
                                         + "events.");
        }
        final SessionWorkspace workspace = sessionWorkspace(context);
        final AiWorkspaceConfig config = limits(context);
        final String person = stringArg(request, PERSON_ARG);
        final List<String> logonIds = NullSafe.list(stringListArg(request, LOGON_IDS_ARG));
        if (NullSafe.isBlankString(person) && logonIds.isEmpty()) {
            throw new WorkspaceException("Give " + PERSON_ARG + " (the person id) or " + LOGON_IDS_ARG + " (their "
                                         + "accounts, where an index has no person field).");
        }
        final String folder = FOLDER + safe(NullSafe.isBlankString(person)
                ? String.join("_", logonIds)
                : person) + "/";
        final Object explain = argsMap(request).get(EXPLAIN_ARG);
        if (explain != null) {
            // Explained from what the person's last comparison scored, with no new query.
            if (!(explain instanceof final Map<?, ?> asked)) {
                throw new WorkspaceException(EXPLAIN_ARG + " is {feature, source?, day?}.");
            }
            final CompareExplain.Explained explained = CompareExplain.explain(workspace, folder, asked);
            return context.session().isChat()
                    ? ToolResult.text(explained.text()).withStructuredContent(explained.structured())
                    : ToolResult.text(JsonUtil.writeValueAsString(explained.structured(), false))
                            .withStructuredContent(explained.structured());
        }
        final ToolTimeZone zone = timeZone(request, context);
        final long now = System.currentTimeMillis();
        // The skill's ## Scoring policy, if the call names a skill: what is scored and how it ranks.
        final ScoringPolicy policy = scoringPolicy(request, context);
        final ScoringProfile profile = profile(request, policy, DEFAULT_WINDOW_DAYS,
                DEFAULT_WINDOW_DAYS + DEFAULT_BASELINE_DAYS, false);
        final Periods periods = periods(request, zone, now, policy.window() == null
                ? DEFAULT_WINDOW_DAYS
                : policy.window().days(), policy.window() == null
                ? DEFAULT_BASELINE_DAYS
                : policy.window().baselineDays());
        final Unit unit = unit(stringArg(request, UNIT_ARG));
        final List<LocalDate[]> leave = leave(stringListArg(request, LEAVE_ARG));
        final Spec spec = new Spec(periods.baselineFrom(), periods.baselineTo(), periods.windowFrom(),
                periods.windowTo(), unit, leave, zone.zone(), exceptions(withPolicyExceptions(
                stringListArg(request, EXCEPTIONS_ARG), policy)), profile.threshold());
        final String element = peerElement(stringArg(request, PEER_ELEMENT_ARG));
        final boolean peers = booleanArg(request, PEERS_ARG, false);
        // Categories and location: as asked, else on where the source has the field (said in the notes); the model
        // classifies values only when categories are asked for.
        final Boolean categoriesAsked = optionalBooleanArg(request, CATEGORIES_ARG);
        final Boolean locationAsked = optionalBooleanArg(request, LOCATION_ARG);
        final boolean targets = booleanArg(request, INCLUDE_TARGETS_ARG, false);
        final Map<String, String> siteList = pairs(stringListArg(request, CATEGORY_LIST_ARG), CATEGORY_LIST_ARG);
        final Map<String, String> corrections = pairs(stringListArg(request, CATEGORY_CORRECTIONS_ARG),
                CATEGORY_CORRECTIONS_ARG);

        final List<String> notes = new ArrayList<>(periods.notes());
        notes.addAll(profile.notes());
        if (!peers) {
            notes.add("Peers not compared: peers: true compares them with the others of their " + element + ".");
        }
        final List<Planned> asPlanned = plan(request, context, person, logonIds, targets, categoriesAsked,
                locationAsked, new Sources(periods.baselineFrom().atStartOfDay(zone.zone()).toInstant(),
                        periods.windowTo().atStartOfDay(zone.zone()).toInstant(), notes, attached, tablePeriod));
        asPlanned.stream().filter(Planned::usable).forEach(source -> notes.addAll(source.defaults()));
        final AggregateRunner runner = new CachedAggregates(runnerProvider.get(), workspace,
                WorkspacePath.parse(folder + CACHE_FILE));
        final Context runContext = new Context(zone.zone(), limits(context).getQueryTimeLimit().getDuration(),
                config.getJoinWorkers(), context.stopped());
        final Instant from = periods.baselineFrom().atStartOfDay(zone.zone()).toInstant();
        final Instant to = periods.windowTo().atStartOfDay(zone.zone()).toInstant();
        // The person's other accounts where a source is read by logon id (an ## Accounts rule's, a linked line's,
        // the chat's): each linked one compared against its own baseline, named by the account.
        final Map<Planned, String> linkedNames = new IdentityHashMap<>();
        final int[] accountQueries = new int[1];
        final List<Planned> planned = withLinkedAccounts(request, context, logonIds, asPlanned, runner, runContext,
                from, to, notes, linkedNames, accountQueries);

        context.progress().report("Aggregating " + planned.size() + " source(s) for " + periods.describe());
        final List<AggregateQuery> queries = new ArrayList<>();
        final List<int[]> at = new ArrayList<>();
        final List<Map<String, Integer>> offsetsBySource = new ArrayList<>();
        for (final Planned source : planned.stream().filter(Planned::usable).toList()) {
            final int start = queries.size();
            queries.add(ActivityProfiles.daily(source.source(), source.scope(), source.fields(), from, to));
            queries.add(ActivityProfiles.hourly(source.source(), source.scope(), from, to));
            queries.add(ActivityProfiles.population(source.source(), source.scope().field(), source.fields(), from,
                    to));
            for (final String field : source.fields().breadth()) {
                queries.add(ActivityProfiles.seen(source.source(), source.scope(), field, from, to));
            }
            final Map<String, Integer> offsets = new LinkedHashMap<>();
            if (source.categories() && (source.categoryField() != null || !source.fields().breadth().isEmpty())) {
                offsets.put(CATEGORIES_ARG, queries.size() - start);
                queries.add(categoryQuery(source, from, to));
            }
            if (source.accessField() != null) {
                offsets.put(ACCESS_FIELD_ARG, queries.size() - start);
                queries.add(ActivityAccess.graph(source.source(), source.scope().field(), source.accessField(), from,
                        periods.baselineTo().atStartOfDay(zone.zone()).toInstant()));
                queries.add(ActivityAccess.window(source.source(), source.scope(), source.accessField(),
                        periods.windowFrom().atStartOfDay(zone.zone()).toInstant(), to));
            }
            if (source.location() && source.countryField() != null) {
                offsets.put(LOCATION_ARG, queries.size() - start);
                queries.add(ActivityLocation.hourly(source.source(), source.scope(), source.countryField(),
                        source.pointField(), from, to));
            }
            if (source.targeted() != null && source.targeted().usable()) {
                // What was done to the person: by day (and type), the accounts acting on them, and everyone's
                // (Elastic only), kept apart from every feature of their own.
                final Targeted targeted = source.targeted();
                offsets.put(INCLUDE_TARGETS_ARG, queries.size() - start);
                queries.add(ActivityProfiles.targetDaily(source.source(), targeted.scope(), targeted.typeField(),
                        from, to));
                if (targeted.actorField() != null) {
                    offsets.put(INCLUDE_TARGETS_ARG + ":actors", queries.size() - start);
                    queries.add(ActivityProfiles.targetActors(source.source(), targeted.scope(),
                            targeted.actorField(), from, to));
                }
                if (source.source().elastic()) {
                    offsets.put(INCLUDE_TARGETS_ARG + ":population", queries.size() - start);
                    queries.add(ActivityProfiles.targetPopulation(source.source(), targeted.scope().field(),
                            targeted.sameKind()
                                    ? targeted.scope().actorField()
                                    : null, from, to));
                }
            }
            if (source.feedBy() != null) {
                offsets.put(FEEDS, queries.size() - start);
                queries.add(ActivityProfiles.feeds(source.source(), source.feedBy(), from, to));
            }
            // The scoring profile's extra features: the events a day holding each value, one aggregate a field.
            if (!policy.extras().isEmpty()) {
                final Set<String> indexFields = new LinkedHashSet<>();
                EsqlQueryTool.analysedFields(queryServiceProvider.get(), source.doc()).forEach(field -> indexFields.add(
                        field.getFldName()));
                profile.extrasMissing(source.source().name(), indexFields).ifPresent(notes::add);
                profile.extrasIn(indexFields).forEach((field, values) -> {
                    offsets.put(ActivityScoring.EXTRA + field, queries.size() - start);
                    queries.add(ScoringProfile.extraQuery(source.source(), source.scope().filter(), null, field,
                            values, from, to));
                });
            }
            // The scoring profile's working hours: the events outside them within the hourly aggregate's hours an
            // edge of them falls within (or, off the zone's hours, that span midnight), an aggregate for each part of
            // the period with its own alignment.
            final List<AggregateQuery> outside = profile.outsideHoursQueries(source.source(),
                    source.scope().filter(), null, from, to, zone.zone());
            for (int part = 0; part < outside.size(); part++) {
                offsets.put(ScoringProfile.outsideHoursKey(part), queries.size() - start);
                queries.add(outside.get(part));
            }
            offsetsBySource.add(offsets);
            final boolean peersHere = peers && source.hasEventIds() && !linkedNames.containsKey(source);
            if (peersHere) {
                queries.add(ActivityProfiles.active(source.source(), source.scope().field(), from, to,
                        ActivityProfiles.MAX_ROWS));
            }
            // The person's logon ids in other written forms, as logon_forms ask: their field transformed in every
            // query filtering on it (a scripted field: slower).
            for (int i = start; i < queries.size(); i++) {
                queries.set(i, queries.get(i).withTransformed(source.scope().field(), source.scope().transforms()));
            }
            at.add(new int[]{start, queries.size() - start});
        }
        final List<Table> tables = runner.run(queries, runContext);
        final List<SourceData> data = new ArrayList<>();
        final Map<Integer, List<String>> peerMembers = new LinkedHashMap<>();
        final Map<Integer, String> peerGroupNames = new LinkedHashMap<>();
        int peopleRead = 0;
        boolean peersDeclined = false;
        int index = 0;
        int queriesRun = accountQueries[0];
        for (final Planned source : planned.stream().filter(Planned::usable).toList()) {
            final int start = at.get(index)[0];
            final List<Table> own = tables.subList(start, start + at.get(index)[1]);
            own.forEach(table -> notes.addAll(table.notes()));
            final int ownQueries = own.stream().mapToInt(Table::queries).sum();
            queriesRun += ownQueries;
            audit(context, source, own, ownQueries);
            final Map<String, List<ActivityProfiles.Seen>> seen = new LinkedHashMap<>();
            final Set<String> seenCutShort = new LinkedHashSet<>();
            for (int i = 0; i < source.fields().breadth().size(); i++) {
                final Table table = own.get(3 + i);
                seen.put(source.fields().breadth().get(i), ActivityProfiles.seen(table));
                if (table.cutShort()) {
                    seenCutShort.add(source.fields().breadth().get(i));
                }
            }
            if (linkedNames.containsKey(source)) {
                // A linked account is compared with its own baseline only: its peers are the person's.
                LOGGER.debug("No peers for the linked account {}", linkedNames.get(source));
            } else if (peers && source.hasEventIds() && !peersDeclined) {
                final Table active = own.getLast();
                final int cap = MAX_PEOPLE - peopleRead;
                if (active.rows().size() > cap && !askedToReadFirst(request, context, source, active.rows().size(),
                        cap, notes)) {
                    peersDeclined = true;
                } else {
                    context.progress().report("Reading the " + element + " of up to " + Math.min(cap,
                            active.rows().size()) + " active people in " + source.source().name()
                                              + " for the peer groups");
                    final PeerGroups.Found found = peerGroups.find(context.session(), workspace, element,
                            source.scope().field(), source.scope().values(), active, Math.max(0, cap),
                            context.stopped());
                    peopleRead += found.read();
                    if (!found.canViewData()) {
                        notes.add("You may not view data, so the peers' " + element + " couldn't be read from "
                                  + "their events: no peers.");
                    } else if (found.groups().isEmpty()) {
                        notes.add(source.source().name() + ": no " + element + " was found in "
                                  + source.scope().values() + "'s Event XML (EventSource/User/UserDetails/" + element
                                  + "): no peers.");
                    } else {
                        peerMembers.put(index, found.members().stream().limit(MAX_PEOPLE).toList());
                        peerGroupNames.put(index, element + " " + String.join(" or ", found.groups().stream()
                                .map(group -> "'" + group + "'")
                                .toList()));
                        if (found.unknown() > 0) {
                            notes.add(source.source().name() + ": the " + element + " of " + found.unknown()
                                      + " active people wasn't read (the cap of " + MAX_PEOPLE + " a call, or no "
                                      + "event readable): the peer group may be missing members.");
                        }
                    }
                }
            } else if (peers && !source.hasEventIds()) {
                notes.add(source.source().name() + " has no StreamId and EventId fields, so the peers' groups "
                          + "can't be read from their events: compared without peers.");
            }
            Map<String, SortedMap<LocalDate, Double>> extra = Map.of();
            if (source.categories()) {
                if (source.categoryField() == null && source.fields().breadth().isEmpty()) {
                    notes.add(source.source().name() + ": no breadth field whose values to put in categories.");
                } else {
                    extra = categorised(context, workspace, source,
                            own.get(offsetsBySource.get(index).get(CATEGORIES_ARG)), siteList, corrections, folder,
                            notes);
                }
            }
            final Map<String, SortedMap<LocalDate, Double>> extras = new LinkedHashMap<>(extra);
            for (final Map.Entry<String, Integer> offset : offsetsBySource.get(index).entrySet()) {
                if (offset.getKey().startsWith(ActivityScoring.EXTRA)) {
                    extras.putAll(ScoringProfile.extraDays(own.get(offset.getValue()), offset.getKey().substring(
                            ActivityScoring.EXTRA.length())));
                }
            }
            // The scoring profile's working hours: the events a day outside them, from the hourly aggregate and, for
            // its hours not counted wholly in or out, the events outside them within those hours.
            final List<Table> within = new ArrayList<>();
            offsetsBySource.get(index).forEach((key, offset) -> {
                if (ScoringProfile.isOutsideHoursKey(key)) {
                    within.add(own.get(offset));
                }
            });
            extras.putAll(profile.outsideHours(own.get(1), within, zone.zone()));
            extra = extras;
            final List<FeedSpan> feeds = offsetsBySource.get(index).containsKey(FEEDS)
                    ? feeds(source, own.get(offsetsBySource.get(index).get(FEEDS)), zone, notes)
                    : List.of();
            data.add(new SourceData(linkedNames.getOrDefault(source, source.source().name()), source.label(),
                    source.fields(),
                    ActivityProfiles.days(own.get(0), own.get(1), source.fields(), zone.zone()),
                    ActivityProfiles.hourOfWeek(own.get(1), zone.zone()), seen, seenCutShort,
                    ActivityProfiles.population(own.get(2)), null, extra).withFeeds(feeds)
                    .withFieldSpans(ActivityProfiles.fieldSpans(source.scope().field(), source.fields(),
                            own.get(2))));
            index++;
        }
        // The peers' days, in a second round.
        final List<AggregateQuery> peerQueries = new ArrayList<>();
        final List<Integer> peerAt = new ArrayList<>();
        final List<Planned> usable = planned.stream().filter(Planned::usable).toList();
        for (final Map.Entry<Integer, List<String>> members : peerMembers.entrySet()) {
            if (!members.getValue().isEmpty()) {
                final Planned source = usable.get(members.getKey());
                peerQueries.add(ActivityProfiles.peersDaily(source.source(), source.scope().field(),
                        members.getValue(), from, to));
                peerAt.add(members.getKey());
            }
        }
        if (!peerQueries.isEmpty()) {
            context.progress().report("Aggregating the peers' days");
            final List<Table> peerTables = runner.run(peerQueries, runContext);
            for (int i = 0; i < peerTables.size(); i++) {
                final int sourceIndex = peerAt.get(i);
                queriesRun += peerTables.get(i).queries();
                final SourceData old = data.get(sourceIndex);
                data.set(sourceIndex, old.withPeers(new PeerData(peerGroupNames.get(sourceIndex),
                        ActivityProfiles.peersDaily(peerTables.get(i)))));
            }
        }
        // The guards' own features, scored as any other: each excluded pattern's days ("Exclusions watched") and
        // the share of the person's active days each usual source reports them (a silenced sensor).
        final ExcludedPatterns.Plan excluded = ExcludedPatterns.plan(watchTargets(context, usable), from, to);
        notes.addAll(excluded.notes());
        List<SourceData> guarded = data;
        if (!excluded.watched().isEmpty()) {
            context.progress().report("Aggregating the excluded patterns' days");
            final List<Table> excludedTables = runner.run(excluded.queries(), runContext);
            for (int i = 0; i < usable.size(); i++) {
                final int sourceAt = i;
                final List<Table> own = new ArrayList<>();
                for (int j = 0; j < excluded.watched().size(); j++) {
                    if (excluded.watched().get(j).source() == sourceAt) {
                        own.add(excludedTables.get(j));
                    }
                }
                final int ownQueries = own.stream().mapToInt(Table::queries).sum();
                if (ownQueries > 0) {
                    queriesRun += ownQueries;
                    audit(context, usable.get(i), own, ownQueries);
                }
            }
            guarded = ExcludedPatterns.apply(excluded, excludedTables, data, zone.zone(), notes);
        }
        guarded = SourceCoverage.apply(spec, guarded);
        for (int i = 0; i < guarded.size(); i++) {
            data.set(i, guarded.get(i));
        }
        final List<Scored> scored = new ArrayList<>();
        final List<TargetScoring.Scored> doneToThem = new ArrayList<>();
        for (int i = 0; i < data.size(); i++) {
            final Scored one = ActivityScoring.score(spec, data.get(i));
            final List<ActivityScoring.Finding> more = new ArrayList<>(one.findings());
            final Planned source = usable.get(i);
            final Map<String, Integer> offsets = offsetsBySource.get(i);
            final List<Table> own = tables.subList(at.get(i)[0], at.get(i)[0] + at.get(i)[1]);
            if (offsets.containsKey(ACCESS_FIELD_ARG)) {
                final ActivityAccess.Compared access = ActivityAccess.compare(source.source().name(),
                        source.accessField(), source.scope().values(), own.get(offsets.get(ACCESS_FIELD_ARG)),
                        own.get(offsets.get(ACCESS_FIELD_ARG) + 1), periods.windowFrom() + " to "
                                                                    + periods.windowTo().minusDays(1));
                access.finding().ifPresent(more::add);
                notes.addAll(access.notes());
            }
            if (offsets.containsKey(LOCATION_ARG)) {
                final ActivityLocation.Located located = ActivityLocation.locate(source.source().name(), spec,
                        own.get(offsets.get(LOCATION_ARG)), source.pointField() != null);
                more.addAll(located.findings());
                notes.addAll(located.notes());
            } else if (Boolean.TRUE.equals(locationAsked)) {
                notes.add(source.source().name() + ": location isn't available: it has no country field "
                          + "(country_field, or a ## Fields 'country:' line, names one).");
            }
            final List<ActivityScoring.Finding> kept = new ArrayList<>(profile.kept(more));
            kept.sort(Comparator.comparingDouble(profile::weighted).reversed());
            scored.add(new Scored(one.source(), kept, one.status(), one.features(), one.months(), one.notes(),
                    one.values()));
            if (offsets.containsKey(INCLUDE_TARGETS_ARG)) {
                final Table daily = own.get(offsets.get(INCLUDE_TARGETS_ARG));
                final Integer actorsAt = offsets.get(INCLUDE_TARGETS_ARG + ":actors");
                final Integer populationAt = offsets.get(INCLUDE_TARGETS_ARG + ":population");
                if (daily.cutShort()) {
                    notes.add(source.source().name() + ": what was done to them was cut short at "
                              + ActivityProfiles.MAX_ROWS + " rows a month: approximate.");
                }
                doneToThem.add(TargetScoring.score(spec, new TargetScoring.TargetData(source.source().name(),
                        source.targeted().label(), ActivityProfiles.targetDays(daily,
                        source.targeted().typeField() != null), actorsAt == null
                        ? null
                        : ActivityProfiles.seen(own.get(actorsAt)), populationAt == null
                        ? new TreeMap<>()
                        : ActivityProfiles.population(own.get(populationAt)), data.get(i).population())));
            }
        }
        if (targets) {
            planned.stream()
                    .filter(p -> p.usable() && p.targeted() != null && !p.targeted().usable())
                    .forEach(p -> notes.add(p.doc().getName() + ": what was done to them isn't read: "
                                            + p.targeted().leftOut() + "."));
        }
        // What was scored kept for explain, which reads it with no new query.
        CompareExplain.write(workspace, folder, spec, data, scored, profile);
        final CompareResult.Run run = new CompareResult.Run(person, logonIds, periods, unit, zone, planned, scored,
                notes, queriesRun, folder, element, targets
                        ? doneToThem.stream().map(profile::kept).toList()
                        : null, profile);
        final CompareResult.Files files = CompareResult.write(workspace, run);
        final Map<String, Object> structured = CompareResult.structured(run, files);
        return context.session().isChat()
                ? ToolResult.text(CompareResult.markdown(run, files)).withStructuredContent(structured)
                : ToolResult.text(JsonUtil.writeValueAsString(structured, false)).withStructuredContent(structured);
    }

    // --------------------------------------------------------------------------------
    // The scoring profile

    // The ## Scoring policy of the skill the call names; the default where it names none. A skill no one can read
    // by that name is refused, so a screen never runs unweighted by mistake.
    private ScoringPolicy scoringPolicy(final ToolCall request, final ToolCallContext context) {
        final String name = NullSafe.trim(stringArg(request, SKILL_ARG));
        if (name.isEmpty()) {
            return ScoringPolicy.DEFAULT;
        }
        final ScoringProfile.Named found = skills.find(name, context).orElseThrow(() -> new WorkspaceException(
                SKILL_ARG + " names '" + name + "', which is no skill you can read: give the skill's name as its "
                + "doc writes it, or leave " + SKILL_ARG + " out to score under the default."));
        return ScoringPolicy.parse(found.lines(), "the skill '" + found.name() + "'");
    }

    // The chain lines of the Event chains of the skill the call names (none where it names none, or the skill has
    // none): a screen under the skill counts them.
    private List<EventChains.Chain> skillChains(final ToolCall request, final ToolCallContext context) {
        final String name = NullSafe.trim(stringArg(request, SKILL_ARG));
        if (name.isEmpty()) {
            return List.of();
        }
        return skills.find(name, context)
                .map(found -> EventChains.parse(found.chains()).chains())
                .orElse(List.of());
    }

    // The profile a call scores under: how the policy differs from the default where it applies (one person's or a
    // screen's), with its lines left out and the call's own arguments taken over the skill's.
    private ScoringProfile profile(final ToolCall request,
                                   final ScoringPolicy policy,
                                   final int windowDays,
                                   final int totalDays,
                                   final boolean screen) {
        final List<String> notes = new ArrayList<>();
        policy.problems().forEach(why -> notes.add("Scoring line left out: " + why + "."));
        final List<String> periodArgs = List.of(WINDOW_FROM_ARG, WINDOW_TO_ARG, BASELINE_FROM_ARG, BASELINE_TO_ARG)
                .stream()
                .filter(arg -> !NullSafe.isBlankString(stringArg(request, arg)))
                .toList();
        if (policy.window() != null && !periodArgs.isEmpty()) {
            notes.add("The call's " + String.join(", ", periodArgs) + " taken over the window of " + policy.from()
                      + " (the last " + policy.window().days() + " days of " + policy.window().total() + ").");
        }
        final String peerField = NullSafe.trim(stringArg(request, PEER_FIELD_ARG));
        if (policy.peers() != null && screen && !peerField.isEmpty() && !peerField.equals(policy.peers())) {
            notes.add("The call's " + PEER_FIELD_ARG + " " + peerField + " taken over the peers of " + policy.from()
                      + " (" + policy.peers() + ").");
        } else if (policy.peers() != null && !screen) {
            notes.add("The peers of " + policy.from() + " (" + policy.peers() + ") are a screen's peer group; one "
                      + "person's peers are their UserDetails group (" + PEERS_ARG + ": true).");
        }
        if (policy.rank() != null && !screen) {
            notes.add("The rank rule of " + policy.from() + " ranks a screen's people; one person's findings are "
                      + "listed by their weighted score.");
        }
        return ScoringProfile.of(policy, windowDays, totalDays, notes);
    }

    // The call's exceptions with the policy's (for everyone), each as the call writes one.
    private static List<String> withPolicyExceptions(final List<String> called, final ScoringPolicy policy) {
        final List<String> all = new ArrayList<>(NullSafe.list(called));
        all.addAll(policy.exceptions());
        return all;
    }

    // --------------------------------------------------------------------------------
    // The population screen

    // True for scope population; a person or logon ids with it refused, as a screen is of everyone.
    private boolean population(final ToolCall request) {
        final String scope = NullSafe.trim(stringArg(request, SCOPE_ARG)).toLowerCase(Locale.ROOT);
        if (scope.isEmpty() || PERSON_SCOPE.equals(scope)) {
            return false;
        }
        if (!POPULATION.equals(scope)) {
            throw new WorkspaceException(SCOPE_ARG + " must be " + PERSON_SCOPE + " or " + POPULATION + ", not '"
                                         + scope + "'.");
        }
        if (!NullSafe.isBlankString(stringArg(request, PERSON_ARG))
            || !NullSafe.list(stringListArg(request, LOGON_IDS_ARG)).isEmpty()) {
            throw new WorkspaceException(SCOPE_ARG + ": " + POPULATION + " screens everyone in the sources: give no "
                                         + PERSON_ARG + " or " + LOGON_IDS_ARG + " (or drop " + SCOPE_ARG
                                         + " to compare one person).");
        }
        return true;
    }

    // Every person in the sources scored against their own baseline from aggregates with the person field the first
    // group (never a query a person), an Elastic Index's read in pages in person order, each person scored as their
    // rows arrive; then ranked. A large screen is put to the user first; the rare values of a field where asked.
    private ToolResult screen(final ToolCall request,
                              final ToolCallContext context,
                              final ScreenStop stop,
                              final Attached attached,
                              final boolean tablePeriod) {
        final SessionWorkspace workspace = sessionWorkspace(context);
        final AiWorkspaceConfig config = limits(context);
        final ToolTimeZone zone = timeZone(request, context);
        final long now = System.currentTimeMillis();
        final ScoringPolicy policy = scoringPolicy(request, context);
        final List<EventChains.Chain> chains = skillChains(request, context);
        final ScoringProfile profile = profile(request, policy, SCREEN_WINDOW_DAYS, SCREEN_DAYS, true);
        final Periods periods = periods(request, zone, now, policy.window() == null
                ? SCREEN_WINDOW_DAYS
                : policy.window().days(), policy.window() == null
                ? SCREEN_DAYS - SCREEN_WINDOW_DAYS
                : policy.window().baselineDays());
        // Every unit unless one is asked for: a night, a month and the weeks between each show other plants.
        final List<Unit> units = NullSafe.isBlankString(stringArg(request, UNIT_ARG))
                ? List.of(Unit.DAY, Unit.WEEK, Unit.MONTH)
                : List.of(unit(stringArg(request, UNIT_ARG)));
        final PersonDates dates = PersonDates.read(stringListArg(request, LEAVE_ARG),
                withPolicyExceptions(stringListArg(request, EXCEPTIONS_ARG), policy));
        final List<Condition> conditions = conditions(argsMap(request).get(WHERE_ARG));
        final Map<String, List<String>> where = new LinkedHashMap<>();
        conditions.forEach(condition -> where.merge(condition.field(), condition.values(), (a, b) -> a.stream()
                .filter(b::contains)
                .toList()));
        final String rare = NullSafe.isBlankString(stringArg(request, RARE_ARG))
                ? null
                : stringArg(request, RARE_ARG).strip();
        final String peerField = NullSafe.isBlankString(stringArg(request, PEER_FIELD_ARG))
                ? policy.peers()
                : stringArg(request, PEER_FIELD_ARG).strip();
        final Map<String, TimelinePeriod.RoleText> typeRoles = typeRoles(stringListArg(request, TYPE_ROLES_ARG));
        final List<String> notes = new ArrayList<>(periods.notes());
        notes.addAll(profile.notes());
        unscreened(request, notes);
        if (booleanArg(request, PEERS_ARG, false) && peerField == null) {
            notes.add("A screen's peers come only from an indexed group field: give " + PEER_FIELD_ARG + " (e.g. the "
                      + "department field) to compare each person with a sample of their group. Screened without "
                      + "peers.");
        }
        final List<Planned> planned = planScreen(request, context, where.keySet(), rare,
                optionalBooleanArg(request, CATEGORIES_ARG), optionalBooleanArg(request, LOCATION_ARG), notes,
                new Sources(periods.baselineFrom().atStartOfDay(zone.zone()).toInstant(),
                        periods.windowTo().atStartOfDay(zone.zone()).toInstant(), notes, attached, tablePeriod));
        final List<Planned> usable = planned.stream().filter(Planned::usable).toList();
        usable.forEach(source -> notes.addAll(source.defaults()));
        final String folder = FOLDER + POPULATION + "/" + (conditions.isEmpty()
                ? ""
                : safe(String.join("_", conditions.stream().map(Condition::text).toList())) + "/");
        final AggregateRunner index = runnerProvider.get();
        final AggregateRunner runner = new CachedAggregates(index, workspace,
                WorkspacePath.parse(folder + CACHE_FILE));
        final Context runContext = new Context(zone.zone(), config.getQueryTimeLimit().getDuration(),
                config.getJoinWorkers(), context.stopped());
        final ScreenPages pages = new ScreenPages(index, workspace, folder + PAGES_FOLDER, runContext,
                ScreenPages.PAGE_SIZE, FOLDER, config.getMaxKeptPagesBytes());
        final Instant from = periods.baselineFrom().atStartOfDay(zone.zone()).toInstant();
        final Instant to = periods.windowTo().atStartOfDay(zone.zone()).toInstant();
        final Instant windowStart = periods.windowFrom().atStartOfDay(zone.zone()).toInstant();
        final CallProgress progress = CallProgress.of(context);

        // Each source's aggregates by person (an Elastic Index's read in pages, any other's in slices in the
        // batch), and those of everyone (the population's volume, the feeds, the rare values) in the batch.
        final PopulationScreen.Batch batch = new PopulationScreen.Batch();
        final List<Map<String, AggregateQuery>> paged = new ArrayList<>();
        final List<Map<String, AggregateQuery>> byPerson = new ArrayList<>();
        final List<ScreenRoles.TypeFields> typeFields = new ArrayList<>();
        for (int i = 0; i < usable.size(); i++) {
            final Planned source = usable.get(i);
            final String prefix = i + ":";
            final ScreenRoles.TypeFields types = typeFields(context, source);
            typeFields.add(types);
            final Map<String, AggregateQuery> queries = new LinkedHashMap<>(PopulationScreen.byPersonQueries(source,
                    where, from, to, types));
            // The scoring profile's extra features: each person's events a day holding each value.
            profile.extrasMissing(source.source().name(), source.allFields()).ifPresent(notes::add);
            profile.extrasIn(source.allFields()).forEach((field, values) -> queries.put(ActivityScoring.EXTRA
                                                                                        + field,
                    ScoringProfile.extraQuery(source.source(), where, source.scope().field(), field, values, from,
                            to)));
            final List<AggregateQuery> outside = profile.outsideHoursQueries(source.source(), where,
                    source.scope().field(), from, to, zone.zone());
            for (int part = 0; part < outside.size(); part++) {
                queries.put(ScoringProfile.outsideHoursKey(part), outside.get(part));
            }
            byPerson.add(queries);
            if (source.source().elastic()) {
                paged.add(queries);
            } else {
                paged.add(Map.of());
                PopulationScreen.addSliced(batch, prefix, queries, zone.zone());
            }
            PopulationScreen.addEveryone(batch, prefix, source, from, to);
            if (rare != null && source.rareField() != null) {
                batch.add(prefix + RARE_TABLE, List.of(RareValues.byValue(source.source(), where,
                        source.scope().field(), rare, from, to)));
            } else if (rare == null && !source.keywordFields().isEmpty()) {
                batch.add(prefix + FIELDS, List.of(RareValues.cardinality(source.source(), where,
                        source.keywordFields(), from, to)));
            }
        }

        // The accounts of no one person (shared, or privileged with no person), where a source is read by logon id.
        final Map<Integer, List<AccountRules.Line>> accountLines = screenAccounts(context, usable, where, windowStart,
                to, batch);
        // With an identity source, the person behind any account: their accounts grouped, and its orphans in place
        // of the rule-shape ones (and a chain across indexes merged by it).
        final Identity identity = identity(request, context, accountLines.keySet().stream()
                .map(i -> usable.get(i).doc())
                .toList(), null, to, notes);
        final Map<String, List<AccountRules.Line>> linesByIndex = new LinkedHashMap<>();
        accountLines.forEach((i, lines) -> linesByIndex.put(usable.get(i).source().name().toLowerCase(Locale.ROOT),
                lines));
        final ScreenChains.PersonKeys personKeys = ScreenChains.PersonKeys.of(identity, linesByIndex);

        // Asked first: the people, the pages and the time, before anything else is read.
        stop.counting();
        progress.say("Counting the people in " + usable.size() + " source(s) for " + periods.describe());
        final ScreenEstimate estimate = ScreenEstimate.count(usable.stream().map(source -> source.source().name())
                .toList(), paged, pages, index, runContext);
        NullSafe.consume(estimate.confirm(context, request.id(), ToolName.COMPARE_ACTIVITY.id(), booleanArg(request,
                RUN_ANYWAY_ARG, false),
                config.getScreenAskPeople(), config.getScreenTimeLimit().getDuration(), zone.zone()), notes::add);

        stop.reading(folder);
        progress.say("Aggregating everyone in " + usable.size() + " source(s) for " + periods.describe());
        final List<Table> ran = runner.run(batch.queries(), runContext);
        final Map<String, Table> tables = batch.read(ran);

        final Map<String, List<ActivityScoring.Finding>> findings = new LinkedHashMap<>();
        final Map<String, Integer> people = new LinkedHashMap<>();
        final Map<String, Set<String>> sourceWide = new LinkedHashMap<>();
        final List<ScreenResult.Rare> rareFound = new ArrayList<>();
        final Map<String, List<RareValues.FieldValues>> rareFields = new LinkedHashMap<>();
        final List<RareValues.Picked> picked = new ArrayList<>();
        final List<Map<String, Instant>> firstActive = new ArrayList<>();
        final Set<String> rebaselined = new LinkedHashSet<>();
        final Map<String, Map<String, PopulationScreen.Hours>> hoursOf = new LinkedHashMap<>();
        // Everyone scored, in any source: an account none of them is, and no link names, has no person.
        final Map<String, LocalDate> screened = new LinkedHashMap<>();
        // The accounts a never: line names (a service's, shared, scanner or machine account) are left out of the
        // people ranked, counted, unless asked for: then each is scored against its own baseline, ranked apart.
        final AccountRules.Line leaveOut = leaveOutLine(request);
        final boolean screenAccounts = booleanArg(request, SCREEN_ACCOUNTS_ARG, false);
        final Map<String, List<ActivityScoring.Finding>> accountFindings = new LinkedHashMap<>();
        final Map<Integer, List<AccountRules.Line>> neverAt = new LinkedHashMap<>();
        int queriesRun = ran.stream().mapToInt(Table::queries).sum();
        for (int i = 0; i < usable.size(); i++) {
            final Planned source = usable.get(i);
            final String name = source.source().name();
            final String prefix = i + ":";
            tables.entrySet().stream()
                    .filter(entry -> entry.getKey().startsWith(prefix))
                    .forEach(entry -> {
                        notes.addAll(entry.getValue().notes());
                        if (entry.getValue().cutShort() && !entry.getKey().equals(prefix + FIELDS)) {
                            notes.add(name + ": the aggregate of " + entry.getKey().substring(prefix.length())
                                      + " reached the row limit (" + ActivityProfiles.MAX_ROWS + ") in a slice: "
                                      + "some people's values are approximate; where narrows the screen.");
                        }
                    });
            final Table populationTable = tables.get(prefix + PopulationScreen.POPULATION);
            final List<FeedSpan> feeds = tables.containsKey(prefix + PopulationScreen.FEEDS)
                    ? feeds(source, tables.get(prefix + PopulationScreen.FEEDS), zone, notes)
                    : List.of();
            final ScreenPeers peerData = peerField == null
                    ? null
                    : screenPeers(index, source, peerField, where, from, to, runContext, notes);
            if (peerData != null) {
                queriesRun += peerData.queries();
            }
            final ScreenRoles.TypeFields types = typeFields.get(i);
            final ScreenRoles.Roles roles = types.usable()
                    ? new ScreenRoles.Roles(types, typeRoles, types.typeField() == null
                            ? Map.of()
                            : timelineFields.eventTypes(context.session(), source.doc()))
                    : null;
            final Set<String> unsettled = new LinkedHashSet<>();
            final long counted = estimate.people(i);
            // The skill's chains, counted before anyone is scored so each is a daily feature of its own.
            final ScreenChains.Counts chainCounts = screenChains(chains, source, types, where, from, to, zone,
                    pages, paged.get(i), runContext, config, progress, notes)
                    .with(chainsAcross(chains, usable, typeFields, paged, source, where, from, to, zone, pages,
                            runContext, config, progress, personKeys, notes));
            stop.scoring(name, i, usable.size(), counted);
            final int pagesBefore = pages.pagesRead();
            final int queriesBefore = pages.queries();
            final PopulationScreen.People persons = source.source().elastic()
                    ? ScreenPages.merged(openCursors(pages, paged.get(i)))
                    : PopulationScreen.people(personTables(tables, prefix, byPerson.get(i).keySet()));
            final Table empty = new Table(List.of(), false, 0, List.of(), null);
            final Map<String, Instant> first = new LinkedHashMap<>();
            final PopulationScreen.Everyone everyone = new PopulationScreen.Everyone();
            final Map<String, PopulationScreen.PersonScore> scores = new LinkedHashMap<>();
            final Map<String, PopulationScreen.PersonScore> accountScores = new LinkedHashMap<>();
            final List<AccountRules.Line> never = neverLines(context, source, leaveOut);
            neverAt.put(i, never);
            final Set<String> leftOut = new TreeSet<>();
            final Map<String, List<ActivityScoring.Finding>> locations = new LinkedHashMap<>();
            final Set<String> valuesCutShort = new LinkedHashSet<>();
            try {
                Optional<ScreenPages.Person> next = persons.next();
                while (next.isPresent()) {
                    ToolDeadline.checkStop();
                    final String who = next.get().person();
                    final Map<String, List<Map<String, String>>> rows = next.get().rows();
                    final Table daily = table(rows.get(PopulationScreen.DAILY));
                    next = persons.next();
                    if (daily.rows().isEmpty()) {
                        continue;
                    }
                    final boolean account = never.stream().anyMatch(line -> line.never(who));
                    if (account && !screenAccounts) {
                        leftOut.add(who);
                        continue;
                    }
                    final Table hours = table(rows.get(PopulationScreen.HOURLY));
                    final Map<String, List<ActivityProfiles.Seen>> values = new LinkedHashMap<>();
                    for (final String field : source.fields().breadth()) {
                        values.put(field, PopulationScreen.seen(table(rows.get(PopulationScreen.SEEN + field))));
                        if (persons.cutShort(PopulationScreen.SEEN + field)) {
                            valuesCutShort.add(field);
                        }
                    }
                    final Map<String, SortedMap<LocalDate, Double>> extra = new TreeMap<>(
                            PopulationScreen.categories(table(rows.get(PopulationScreen.CATEGORIES))));
                    if (roles != null) {
                        extra.putAll(ScreenRoles.features(rows.get(ScreenRoles.ROLES), types, roles, zone.zone(),
                                unsettled));
                    }
                    extra.putAll(chainCounts.features(who));
                    for (final String aggregate : rows.keySet()) {
                        if (aggregate.startsWith(ActivityScoring.EXTRA)) {
                            extra.putAll(ScoringProfile.extraDays(table(rows.get(aggregate)), aggregate.substring(
                                    ActivityScoring.EXTRA.length())));
                        }
                    }
                    extra.putAll(profile.outsideHours(hours, byPerson.get(i).keySet().stream()
                            .filter(ScoringProfile::isOutsideHoursKey)
                            .map(key -> table(rows.get(key)))
                            .toList(), zone.zone()));
                    final Spec given = dates.spec(who, periods, Unit.WEEK, zone.zone())
                            .withThreshold(profile.threshold());
                    final SourceData data = new SourceData(name, source.label() + " " + who, source.fields(),
                            ActivityProfiles.days(daily, hours, source.fields(), zone.zone()),
                            ActivityProfiles.hourOfWeek(hours, zone.zone()), values, valuesCutShort,
                            ActivityProfiles.population(populationTable), peerData == null
                            ? null
                            : peerData.of(who), extra).withFeeds(feeds)
                            .withFieldSpans(ActivityProfiles.fieldSpans(source.scope().field(), source.fields(),
                                    populationTable));
                    // A lasting change months before the window (a new role) re-baselines them from it: their new
                    // normal.
                    final PopulationScreen.PersonScore score = PopulationScreen.person(given, data, units);
                    NullSafe.consume(score.rebased(), day -> rebaselined.add(who + " from " + day));
                    if (!account) {
                        everyone.add(score.features());
                        NullSafe.consume(PopulationScreen.hours(score.features(), periods.windowFrom()), own ->
                                hoursOf.computeIfAbsent(who, k -> new LinkedHashMap<>()).put(name, own));
                        lastDay(daily, zone.zone()).ifPresent(day -> screened.merge(who, day, (a, b) -> a.isAfter(b)
                                ? a
                                : b));
                    }
                    if (rows.containsKey(PopulationScreen.LOCATION)) {
                        locations.put(who, ActivityLocation.locate(name, score.spec(),
                                table(rows.get(PopulationScreen.LOCATION)), source.pointField() != null)
                                .findings());
                    }
                    // Only what the checks after everyone is scored read is kept: the findings and their features.
                    (account
                            ? accountScores
                            : scores).put(who, score.kept());
                    firstEvent(daily).ifPresent(time -> first.put(who, time));
                    stop.scored();
                    progress.nowAndThen(screening(name, stop.scoredSoFar(), counted, pages));
                }
            } finally {
                persons.close();
            }
            for (final String aggregate : byPerson.get(i).keySet()) {
                if (source.source().elastic() && persons.cutShort(aggregate)) {
                    notes.add(name + ": the aggregate of " + aggregate + " reached the row limit: some people's "
                              + "values are approximate.");
                }
            }
            queriesRun += pages.queries() - queriesBefore;
            screenAudit(context, source, tables, prefix, pages.text(), pages.queries() - queriesBefore);
            if (source.source().elastic()) {
                LOGGER.debug("{}: {} page(s) read", name, pages.pagesRead() - pagesBefore);
            }
            if (!unsettled.isEmpty()) {
                notes.add(name + ": " + unsettled.size() + " event type(s) of " + types.describe() + " have no "
                          + "timeline role (type_roles, or an AGENTS doc's ## Event types, gives one), so aren't in "
                          + "the periods and consistency features: " + String.join(", ", unsettled.stream()
                        .limit(RareValues.LISTED).toList()) + (unsettled.size() > RareValues.LISTED
                        ? ", ..."
                        : "") + ".");
            }
            people.put(name, scores.size());
            notes.addAll(neverNotes(name, leftOut, accountScores.keySet()));
            // A screened account's findings, against everyone's in the source as a person's are, ranked apart.
            accountScores.forEach((who, score) -> {
                ToolDeadline.checkStop();
                final List<ActivityScoring.Finding> own = new ArrayList<>();
                score.findings().forEach(finding -> own.add(everyone.checked(finding, score.features(),
                        score.spec())));
                own.addAll(locations.getOrDefault(who, List.of()));
                accountFindings.computeIfAbsent(who, k -> new ArrayList<>()).addAll(own);
            });
            firstActive.add(first);
            // Each finding against everyone else's in the source: a shift the population shares is listed apart.
            scores.forEach((who, score) -> {
                ToolDeadline.checkStop();
                final List<ActivityScoring.Finding> own = new ArrayList<>();
                score.findings().forEach(finding -> own.add(everyone.checked(finding, score.features(),
                        score.spec())));
                own.addAll(locations.getOrDefault(who, List.of()));
                own.stream()
                        .filter(ActivityScoring.Finding::sourceWide)
                        .forEach(finding -> sourceWide.computeIfAbsent("[" + name + "] " + ActivityScoring.label(
                                finding.feature()) + " from " + finding.window().split(" to ")[0],
                                k -> new LinkedHashSet<>()).add(who));
                findings.computeIfAbsent(who, k -> new ArrayList<>()).addAll(own);
            });
            if (rare != null && tables.containsKey(prefix + RARE_TABLE)) {
                picked.add(RareValues.pick(rare, scores.size(), tables.get(prefix + RARE_TABLE)));
            } else {
                picked.add(null);
                if (tables.containsKey(prefix + FIELDS)) {
                    final List<RareValues.FieldValues> offered = RareValues.usable(source.keywordFields(),
                            tables.get(prefix + FIELDS));
                    if (!offered.isEmpty()) {
                        rareFields.put(name, offered.stream().limit(RareValues.LISTED).toList());
                    }
                }
            }
        }
        notes.addAll(pages.notes());
        refuseEmptyBaseline(firstActive, windowStart, periods, zone.zone());
        final String accountsWindow = periods.windowFrom() + " to " + periods.windowTo().minusDays(1);
        final Kept keptLinks = AccountLinksKept.read(workspace);
        final ScreenAccounts.Window window = new ScreenAccounts.Window(periods.windowFrom(), accountsWindow);
        final Map<String, Instant> firstOfAll = new LinkedHashMap<>();
        firstActive.forEach(first -> first.forEach((who, time) -> firstOfAll.merge(who, time,
                (a, b) -> a.isBefore(b)
                        ? a
                        : b)));
        accountLines.forEach((i, lines) -> {
            final String sourceName = usable.get(i).source().name();
            final Table accountsTable = tables.get(i + ":" + ScreenAccounts.TABLE);
            final Map<String, ActivityScoring.Finding> found = new LinkedHashMap<>(ScreenAccounts.find(sourceName,
                    accountsTable, screened, lines, keptLinks, window, ScreenAccounts.Identity.NONE));
            if (identity != null) {
                found.values().removeIf(finding -> ScreenAccounts.ORPHAN.equals(finding.feature()));
                found.putAll(ScreenIdentity.orphans(sourceName, accountsTable, lines, identity, firstOfAll,
                        windowStart, accountsWindow));
            }
            // A shared account a never: line names is ranked with the other accounts, apart from the people.
            found.forEach((who, finding) -> (neverAt.getOrDefault(i, List.of()).stream()
                    .anyMatch(line -> line.never(who))
                    ? accountFindings
                    : findings).computeIfAbsent(who, k -> new ArrayList<>()).add(finding));
        });
        if (identity != null) {
            final ScreenIdentity.Grouped grouped = ScreenIdentity.group(findings, hoursOf, identity);
            findings.clear();
            findings.putAll(grouped.findings());
            hoursOf.clear();
            hoursOf.putAll(grouped.hours());
            if (!grouped.grouped().isEmpty()) {
                notes.add("Each person's accounts grouped by " + identity.describe() + ", each against its own "
                          + "baseline, its findings naming the account: " + String.join("; ", grouped.grouped()
                        .stream().limit(ScreenIdentity.LISTED).toList()) + (grouped.grouped().size()
                                                                            > ScreenIdentity.LISTED
                        ? "; ..."
                        : "") + ".");
            }
        }
        stop.ranking();
        // The rare values' holders, in a second round: one aggregate a source, filtered to its rare values.
        final List<AggregateQuery> holderQueries = new ArrayList<>();
        final List<Integer> holderAt = new ArrayList<>();
        for (int i = 0; i < usable.size(); i++) {
            if (picked.get(i) != null && !picked.get(i).values().isEmpty()) {
                holderQueries.add(RareValues.holders(usable.get(i).source(), where, usable.get(i).scope().field(),
                        rare, picked.get(i).values().stream().map(RareValues.Value::value).toList(), from, to));
                holderAt.add(i);
            }
        }
        final List<Table> holderTables = holderQueries.isEmpty()
                ? List.of()
                : runner.run(holderQueries, runContext);
        for (int i = 0; i < usable.size(); i++) {
            final RareValues.Picked one = picked.get(i);
            if (one == null) {
                continue;
            }
            final Planned source = usable.get(i);
            final int at = holderAt.indexOf(i);
            final List<RareValues.Held> held = at < 0
                    ? List.of()
                    : RareValues.held(one, holderTables.get(at), windowStart, firstActive.get(i), (who, time) -> {
                        final Spec theirs = dates.spec(who, periods, Unit.WEEK, zone.zone());
                        final LocalDate day = time.atZone(zone.zone()).toLocalDate();
                        return theirs.onLeave(day) || theirs.exception(day).isPresent();
                    });
            if (at >= 0) {
                queriesRun += holderTables.get(at).queries();
            }
            if (one.cutShort()) {
                notes.add(source.source().name() + ": " + rare + "'s values were cut short at "
                          + ActivityProfiles.MAX_ROWS + ": rare values may be missing; where narrows the screen.");
            }
            final String note = RareValues.hostnameNote(one, source.allFields(), source.categoryField()).orElse(null);
            rareFound.add(new ScreenResult.Rare(source.source().name(), one, held, note));
            RareValues.findings(source.source().name(), one, held, periods.windowFrom() + " to "
                                                                   + periods.windowTo().minusDays(1), zone.zone())
                    .forEach((who, finding) -> findings.computeIfAbsent(who, k -> new ArrayList<>()).add(finding));
        }
        if (rare != null && rareFound.isEmpty()) {
            notes.add("No source has the field " + rare + " (rare): no rare values.");
        }
        // The scoring profile's features and threshold: what isn't scored left out of the ranking and the files.
        final Map<String, List<ActivityScoring.Finding>> keptFindings = profile.kept(findings);
        findings.clear();
        findings.putAll(keptFindings);
        final Map<String, List<ActivityScoring.Finding>> keptAccounts = profile.kept(accountFindings);
        accountFindings.clear();
        accountFindings.putAll(keptAccounts);
        final PopulationScreen.Ranking ranking = PopulationScreen.ranked(findings, periods.windowFrom(), hoursOf,
                profile);
        final List<PopulationScreen.Ranked> accountsRanked = PopulationScreen.ranked(accountFindings,
                periods.windowFrom(), Map.of(), profile).ranked();
        final List<PopulationScreen.Ranked> ranked = ranking.ranked();
        notes.addAll(rankingNotes(ranking, rebaselined));
        final Set<String> rankedPeople = new LinkedHashSet<>();
        ranked.forEach(one -> rankedPeople.add(one.person()));
        final List<String> unflagged = findings.keySet().stream().filter(who -> !rankedPeople.contains(who))
                .sorted().toList();
        notes.add("Screened " + findings.size() + " people in " + usable.size() + " source(s) from "
                  + queriesRun + " aggregate queries (every person in each, an Elastic Index's read in pages in "
                  + "person order: " + pages.pagesRead() + " page(s) read" + (pages.pagesHeld() > 0
                ? " and " + pages.pagesHeld() + " from those kept in " + pages.folder()
                : "") + "; never a query a person). Scored as one person's comparison would score them, each "
                  + "against their own baseline" + (peerField != null
                ? " and a sample of their " + peerField + " group"
                : ": " + PEER_FIELD_ARG + " adds their group's") + ".");
        final List<String> shared = new ArrayList<>();
        sourceWide.forEach((line, who) -> shared.add(line + ": " + who.size() + " people's own shift matched "
                                                     + "everyone else's (a change in the source, not theirs)"));
        ToolDeadline.checkStop();
        final ScreenResult.Run run = new ScreenResult.Run(periods, units, zone,
                conditions.stream().map(Condition::text).toList(), planned, people, findings.size(), ranked, unflagged,
                sortedFindings(findings), rareFound, rareFields,
                shared.stream().limit(CompareResult.SOURCE_WIDE_SHOWN).toList(), notes,
                queriesRun, folder).withAccounts(accountsRanked, sortedFindings(accountFindings),
                leaveOut == null
                        ? List.of()
                        : List.of(leaveOut.text())).withScoring(profile);
        final List<WorkspacePath> files = ScreenResult.write(workspace, run);
        final Map<String, Object> structured = ScreenResult.structured(run, files);
        return context.session().isChat()
                ? ToolResult.text(ScreenResult.markdown(run, files)).withStructuredContent(structured)
                : ToolResult.text(JsonUtil.writeValueAsString(structured, false)).withStructuredContent(structured);
    }

    // For each source a screen reads by logon id with a host field, its accounts by host and day in the window
    // (ScreenAccounts), added to the batch; the ## Accounts lines that apply to each, by its place.
    private Map<Integer, List<AccountRules.Line>> screenAccounts(final ToolCallContext context,
                                                                 final List<Planned> usable,
                                                                 final Map<String, List<String>> where,
                                                                 final Instant from,
                                                                 final Instant to,
                                                                 final PopulationScreen.Batch batch) {
        final Map<Integer, List<AccountRules.Line>> out = new LinkedHashMap<>();
        for (int i = 0; i < usable.size(); i++) {
            final Planned source = usable.get(i);
            if (!source.label().startsWith(PersonScope.By.LOGON.label())) {
                continue;
            }
            final Optional<TimelineFields.Found> host = timelineFields.find(context.session(), source.doc(),
                    InstructionRules.HOST_FIELD, List.of(), source.allFields()::contains);
            if (host.isPresent()) {
                batch.add(i + ":" + ScreenAccounts.TABLE, List.of(ScreenAccounts.query(source.source(), where,
                        source.scope().field(), host.get().field(), from, to)));
                out.put(i, timelineFields.accounts(context.session(), source.doc()));
            }
        }
        return out;
    }

    // A screen ranks each person against their own baseline: with no event before the window in any source (a window
    // over all the data) there is nothing to rank against, so it's refused with the first event's day.
    private static void refuseEmptyBaseline(final List<Map<String, Instant>> firstActive, final Instant windowStart,
                                            final Periods periods, final ZoneId zone) {
        final Optional<Instant> first = firstActive.stream()
                .flatMap(people -> people.values().stream())
                .min(Comparator.naturalOrder());
        if (first.isEmpty() || first.get().isBefore(windowStart)) {
            return;
        }
        final LocalDate firstDay = first.get().atZone(zone).toLocalDate();
        throw new WorkspaceException("The baseline (" + periods.baselineFrom() + " to "
                                     + periods.baselineTo().minusDays(1) + ") holds no events in any source: the "
                                     + "first is on " + firstDay + ", in the window (" + periods.windowFrom()
                                     + " to " + periods.windowTo().minusDays(1) + "). A screen ranks each person "
                                     + "against their own baseline, so give a later " + WINDOW_FROM_ARG
                                     + " with " + BASELINE_FROM_ARG + "=" + firstDay + ", or leave "
                                     + WINDOW_FROM_ARG + " out (the last " + SCREEN_WINDOW_DAYS + " days of "
                                     + SCREEN_DAYS + "). Nothing was ranked.");
    }

    // What the ranking left out, and who was re-baselined, as the notes say it.
    private static List<String> rankingNotes(final PopulationScreen.Ranking ranking, final Set<String> rebaselined) {
        final List<String> notes = new ArrayList<>();
        if (!rebaselined.isEmpty()) {
            notes.add(rebaselined.size() + " people re-baselined from a lasting change of their own months before "
                      + "the window (a new role or team?: their new normal by the window): " + String.join(", ",
                    rebaselined.stream().limit(RareValues.LISTED).toList()) + (rebaselined.size() > RareValues.LISTED
                    ? ", ..."
                    : "") + ".");
        }
        if (!ranking.common().isEmpty()) {
            notes.add("Not ranked, as many of the people screened share them (the population's, not a person's): "
                      + String.join("; ", ranking.common().entrySet().stream()
                    .limit(RareValues.LISTED)
                    .map(entry -> {
                        final String[] parts = entry.getKey().split("\\|", 3);
                        return parts[1] + " " + ActivityScoring.label(parts[2]) + " in " + parts[0] + " ("
                               + entry.getValue() + " people)";
                    })
                    .toList()) + ". They are in the findings file.");
        }
        if (ranking.absent() > 0) {
            notes.add(ranking.absent() + " window(s) with no activity at all where the baseline had some (an absence, "
                      + "e.g. leave not given) not ranked: in the findings file.");
        }
        if (ranking.earlier() > 0) {
            notes.add(ranking.earlier() + " lasting change(s) dated before the window (and drifts that are the same "
                      + "step) not ranked: in the findings file.");
        }
        return notes;
    }

    // Each person's findings, largest first.
    private static Map<String, List<ActivityScoring.Finding>> sortedFindings(
            final Map<String, List<ActivityScoring.Finding>> findings) {
        final Map<String, List<ActivityScoring.Finding>> sorted = new LinkedHashMap<>();
        findings.forEach((who, own) -> sorted.put(who, own.stream()
                .sorted(Comparator.comparingDouble(ActivityScoring.Finding::score).reversed())
                .toList()));
        return sorted;
    }

    // What one person's comparison offers that a screen doesn't, said where it was asked for.
    private void unscreened(final ToolCall request, final List<String> notes) {
        if (booleanArg(request, INCLUDE_TARGETS_ARG, false)) {
            notes.add(INCLUDE_TARGETS_ARG + " isn't read in a screen: compare_activity on one person reads what was "
                      + "done to them.");
        }
        if (!NullSafe.isBlankString(stringArg(request, ACCESS_FIELD_ARG))) {
            notes.add(ACCESS_FIELD_ARG + " isn't read in a screen: compare_activity on one person clusters their "
                      + "access.");
        }
        if (argsMap(request).get(LOGON_FORMS_ARG) != null) {
            notes.add(LOGON_FORMS_ARG + " aren't applied in a screen: each written form of a logon is screened as "
                      + "its own person.");
        }
        if (!NullSafe.list(stringListArg(request, CATEGORY_LIST_ARG)).isEmpty()
            || !NullSafe.list(stringListArg(request, CATEGORY_CORRECTIONS_ARG)).isEmpty()) {
            notes.add(CATEGORY_LIST_ARG + " and " + CATEGORY_CORRECTIONS_ARG + " aren't applied in a screen: its "
                      + "categories are the index's category field's.");
        }
    }

    // The call's leave_out_accounts as a never line ("- never: svc_*, *$"), or null where it gives none.
    private static AccountRules.Line leaveOutLine(final ToolCall request) {
        final List<String> globs = NullSafe.list(stringListArg(request, LEAVE_OUT_ACCOUNTS_ARG)).stream()
                .filter(NullSafe::isNonBlankString)
                .map(String::strip)
                .filter(glob -> !glob.contains(AccountRules.USER) && !glob.contains(","))
                .distinct()
                .toList();
        return globs.isEmpty()
                ? null
                : AccountRules.parse("- " + AccountRules.NEVER + ": " + String.join(", ", globs),
                        "the call's " + LEAVE_OUT_ACCOUNTS_ARG).stream().findFirst().orElse(null);
    }

    // The never lines that apply to a source read by logon id (its AGENTS doc's or skill's, and the call's); none for
    // a source read by person id, whose people aren't accounts.
    private List<AccountRules.Line> neverLines(final ToolCallContext context,
                                               final Planned source,
                                               final AccountRules.Line leaveOut) {
        if (!source.label().startsWith(PersonScope.By.LOGON.label())) {
            return List.of();
        }
        final List<AccountRules.Line> out = new ArrayList<>(timelineFields.accounts(context.session(), source.doc())
                .stream()
                .filter(line -> line.kind() == AccountRules.Kind.NEVER)
                .toList());
        NullSafe.consume(leaveOut, out::add);
        return out;
    }

    // What a source's never-line accounts came to: left out (counted, named), or screened apart.
    private static List<String> neverNotes(final String source,
                                           final Set<String> leftOut,
                                           final Set<String> screenedApart) {
        final List<String> notes = new ArrayList<>();
        if (!leftOut.isEmpty()) {
            notes.add(source + ": " + leftOut.size() + " account(s) a never: line names (a service's, shared, "
                      + "scanner or machine account) left out of the people ranked: " + String.join(", ",
                    leftOut.stream().limit(RareValues.LISTED).toList()) + (leftOut.size() > RareValues.LISTED
                    ? ", ..."
                    : "") + ". Still checked for shared use; " + SCREEN_ACCOUNTS_ARG + ": true screens them, each "
                      + "against its own baseline, ranked apart.");
        }
        if (!screenedApart.isEmpty()) {
            notes.add(source + ": " + screenedApart.size() + " account(s) a never: line names screened apart from "
                      + "the people, each against its own baseline (" + SCREEN_ACCOUNTS_ARG + ").");
        }
        return notes;
    }

    // The latest day of a person's daily rows with events, in the zone.
    private static Optional<LocalDate> lastDay(final Table daily, final ZoneId zone) {
        return daily.rows().stream()
                .map(row -> ActivityProfiles.instant(row.get(ActivityProfiles.LAST)))
                .filter(Objects::nonNull)
                .max(Comparator.naturalOrder())
                .map(time -> time.atZone(zone).toLocalDate());
    }

    // The earliest first time in a person's daily rows.
    private static Optional<Instant> firstEvent(final Table daily) {
        return daily.rows().stream()
                .map(row -> ActivityProfiles.instant(row.get(ActivityProfiles.FIRST)))
                .filter(Objects::nonNull)
                .min(Comparator.naturalOrder());
    }

    private void screenAudit(final ToolCallContext context,
                             final Planned source,
                             final Map<String, Table> tables,
                             final String prefix,
                             final String pagedText,
                             final int pagedQueries) {
        final List<Table> own = new ArrayList<>(tables.entrySet().stream()
                .filter(entry -> entry.getKey().startsWith(prefix))
                .map(Map.Entry::getValue)
                .toList());
        if (pagedQueries > 0) {
            own.addFirst(new Table(List.of(), false, pagedQueries, List.of(), pagedText));
        }
        audit(context, source, own, own.stream().mapToInt(Table::queries).sum());
    }

    // Where a source's screening has got to, for the call's progress.
    private static String screening(final String name, final int scored, final long counted, final ScreenPages pages) {
        final String of = counted < 0
                ? "the"
                : counted <= 3_000
                        ? String.valueOf(counted)
                        : "about " + counted;
        return "Screening " + name + ": " + scored + " of " + of + " people scored, " + pages.pagesRead()
               + " page(s) read" + (pages.pagesHeld() > 0
                ? " and " + pages.pagesHeld() + " from those kept"
                : "");
    }

    // The cursors of a source's aggregates by person, read in pages.
    private static Map<String, ScreenPages.Cursor> openCursors(final ScreenPages pages,
                                                               final Map<String, AggregateQuery> queries) {
        final Map<String, ScreenPages.Cursor> cursors = new LinkedHashMap<>();
        queries.forEach((name, query) -> cursors.put(name, pages.open(name, query)));
        return cursors;
    }

    // A source's aggregates by person from the batch (an index read whole), by name.
    private static Map<String, Table> personTables(final Map<String, Table> tables,
                                                   final String prefix,
                                                   final Set<String> names) {
        final Map<String, Table> own = new LinkedHashMap<>();
        names.forEach(name -> NullSafe.consume(tables.get(prefix + name), table -> own.put(name, table)));
        return own;
    }

    // A person's rows as a table.
    private static Table table(final List<Map<String, String>> rows) {
        return new Table(NullSafe.list(rows), false, 0, List.of(), null);
    }

    // A source's chain counts from the skill's chains (none where it has none for the source), what is said of them
    // added to the notes.
    private ScreenChains.Counts screenChains(final List<EventChains.Chain> chains,
                                             final Planned source,
                                             final ScreenRoles.TypeFields types,
                                             final Map<String, List<String>> where,
                                             final Instant from,
                                             final Instant to,
                                             final ToolTimeZone zone,
                                             final ScreenPages pages,
                                             final Map<String, AggregateQuery> paged,
                                             final Context runContext,
                                             final AiWorkspaceConfig config,
                                             final CallProgress progress,
                                             final List<String> notes) {
        final String name = source.source().name();
        final List<EventChains.Chain> own = ScreenChains.forSource(chains, name);
        if (own.isEmpty()) {
            return ScreenChains.Counts.NONE;
        }
        progress.say("Counting the skill's chains in " + name);
        final AggregateQuery roles = paged.get(ScreenRoles.ROLES);
        final PopulationScreen.People people = roles == null
                ? PopulationScreen.people(Map.of())
                : ScreenPages.merged(openCursors(pages, Map.of(ScreenChains.AGGREGATE, roles)));
        final ScreenChains.Read read = new ScreenChains.Read(name, source.doc(), source.source().elastic(),
                source.scope().field(), types, where, from, to, zone.zone(),
                Instant.now().plus(config.getQueryTimeLimit().getDuration()), runContext.stopped());
        final ScreenChains.Counts counts = ScreenChains.count(own, read, people, chainStreams(List.of(source)));
        notes.addAll(counts.notes());
        return counts;
    }

    // The key streams a skill's chains are counted from, each source read under its filter (an attached table's
    // query); null where there are none.
    private ElasticKeyStreams chainStreams(final List<Planned> sources) {
        if (keyStreams == null) {
            return null;
        }
        final Map<String, ExpressionOperator> filters = new LinkedHashMap<>();
        sources.forEach(source -> filters.put(source.doc().getUuid(), source.source().filter()));
        return SourceFilters.of(filters).keyStreams(keyStreams.get());
    }

    // The counts of the skill's chains across indexes whose first step is of this source (their feature is its), each
    // read from every index it names; what is said of them added to the notes.
    private ScreenChains.Counts chainsAcross(final List<EventChains.Chain> chains,
                                             final List<Planned> usable,
                                             final List<ScreenRoles.TypeFields> typeFields,
                                             final List<Map<String, AggregateQuery>> paged,
                                             final Planned source,
                                             final Map<String, List<String>> where,
                                             final Instant from,
                                             final Instant to,
                                             final ToolTimeZone zone,
                                             final ScreenPages pages,
                                             final Context runContext,
                                             final AiWorkspaceConfig config,
                                             final CallProgress progress,
                                             final ScreenChains.PersonKeys keys,
                                             final List<String> notes) {
        final String name = source.source().name();
        ScreenChains.Counts out = ScreenChains.Counts.NONE;
        for (final EventChains.Chain chain : chains) {
            if (!chain.acrossIndexes() || !chain.stepSource(0).equalsIgnoreCase(name)) {
                continue;
            }
            progress.say("Counting the skill's chain across " + String.join(", ", chain.indexes()));
            final Map<String, ScreenChains.Read> reads = new LinkedHashMap<>();
            final Map<String, PopulationScreen.People> people = new LinkedHashMap<>();
            for (int j = 0; j < usable.size(); j++) {
                final Planned one = usable.get(j);
                final String lower = one.source().name().toLowerCase(Locale.ROOT);
                if (chain.indexes().stream().noneMatch(index -> index.equalsIgnoreCase(lower))) {
                    continue;
                }
                reads.put(lower, new ScreenChains.Read(one.source().name(), one.doc(), one.source().elastic(),
                        one.scope().field(), typeFields.get(j), where, from, to, zone.zone(),
                        Instant.now().plus(config.getQueryTimeLimit().getDuration()), runContext.stopped()));
                final AggregateQuery roles = paged.get(j).get(ScreenRoles.ROLES);
                if (roles != null) {
                    people.put(lower, ScreenPages.merged(openCursors(pages, Map.of(ScreenChains.AGGREGATE,
                            roles))));
                }
            }
            final ScreenChains.Counts counts = ScreenChains.countAcross(chain, reads, people, keys,
                    chainStreams(usable));
            notes.addAll(counts.notes());
            out = out.with(counts);
        }
        return out;
    }

    // The fields a source's event types are read from: its event type field, else its element and Action fields.
    private ScreenRoles.TypeFields typeFields(final ToolCallContext context, final Planned source) {
        final Set<String> has = new LinkedHashSet<>(source.allFields());
        final String type = timelineFields.find(context.session(), source.doc(), InstructionRules.EVENT_TYPE_FIELD,
                List.of(), has::contains).map(TimelineFields.Found::field).orElse(null);
        final String element = type != null
                ? null
                : timelineFields.find(context.session(), source.doc(), InstructionRules.ELEMENT_FIELD, List.of(),
                        has::contains).map(TimelineFields.Found::field).orElse(null);
        final String action = element == null
                ? null
                : timelineFields.find(context.session(), source.doc(), InstructionRules.ACTION_FIELD, List.of(),
                        has::contains).map(TimelineFields.Found::field).orElse(null);
        return new ScreenRoles.TypeFields(type, element, action);
    }

    // A source's peers from the group field, where it has it; else said.
    private static ScreenPeers screenPeers(final AggregateRunner runner,
                                           final Planned source,
                                           final String peerField,
                                           final Map<String, List<String>> where,
                                           final Instant from,
                                           final Instant to,
                                           final Context context,
                                           final List<String> notes) {
        if (!source.allFields().contains(peerField)) {
            notes.add(source.source().name() + " has no field " + peerField + " (" + PEER_FIELD_ARG + "): screened "
                      + "without peers.");
            return null;
        }
        final ScreenPeers peers = ScreenPeers.read(runner, source.source(), source.scope().field(), peerField, where,
                from, to, context);
        notes.add(source.source().name() + ": peers from " + peerField + ": " + peers.people() + " people in "
                  + peers.groups() + " group(s), each compared with a sample of at most " + ScreenPeers.SAMPLE
                  + " of their group (chosen by a hash of their ids, the same each run).");
        return peers;
    }

    /// Reads a screen's `type_roles`: each `type: role`, the role as a timeline role's text (`period_start on_site`).
    ///
    /// @param values The values given, or null.
    /// @return Each type's role, by the type in lower case.
    /// @throws WorkspaceException for a value that can't be read.
    static Map<String, TimelinePeriod.RoleText> typeRoles(final List<String> values) {
        final Map<String, TimelinePeriod.RoleText> roles = new LinkedHashMap<>();
        for (final String value : NullSafe.list(values)) {
            final int colon = NullSafe.string(value).lastIndexOf(':');
            final Optional<TimelinePeriod.RoleText> role = colon <= 0
                    ? Optional.empty()
                    : TimelinePeriod.role(value.substring(colon + 1).strip());
            if (role.isEmpty()) {
                throw new WorkspaceException(TYPE_ROLES_ARG + ": '" + value + "' isn't 'type: role', the role one "
                                             + "of " + String.join(", ", TimelineRoles.ASKED_ROLES) + ".");
            }
            roles.put(value.substring(0, colon).strip().toLowerCase(Locale.ROOT), role.get());
        }
        return roles;
    }

    // Every source to screen, each with its person (else user) field and its fields; those that can't be read
    // kept, with why.
    private List<Planned> planScreen(final ToolCall request,
                                     final ToolCallContext context,
                                     final Set<String> whereFields,
                                     final String rare,
                                     final Boolean categoriesAsked,
                                     final Boolean locationAsked,
                                     final List<String> notes,
                                     final Sources period) {
        final Defaults sources = sourceDocs(request, context, period);
        final List<DocRef> docs = sources.docs();
        final List<String> personFields = optionalList(stringArg(request, PERSON_FIELD_ARG));
        final List<String> userFields = optionalList(stringArg(request, USER_FIELD_ARG));
        final List<String> sums = NullSafe.list(stringListArg(request, SUM_FIELDS_ARG));
        final List<String> breadth = NullSafe.list(stringListArg(request, BREADTH_FIELDS_ARG));
        final List<String> categoryFields = optionalList(stringArg(request, CATEGORY_FIELD_ARG));
        final List<String> countryFields = optionalList(stringArg(request, COUNTRY_FIELD_ARG));
        final List<Planned> planned = new ArrayList<>();
        for (final DocRef doc : docs) {
            if (sources.empty().containsKey(doc)) {
                planned.add(Planned.leftOut(doc, sources.empty().get(doc)));
                continue;
            }
            final Optional<QueryField> time = dataSourceAccess.timeField(doc);
            final boolean elastic = ElasticIndexDoc.TYPE.equals(doc.getType());
            final Map<String, QueryField> fields = new LinkedHashMap<>();
            EsqlQueryTool.analysedFields(queryServiceProvider.get(), doc)
                    .forEach(field -> fields.put(field.getFldName(), field));
            if (time.isEmpty()) {
                planned.add(Planned.leftOut(doc, "it has no time field"));
                continue;
            }
            final List<String> missing = whereFields.stream().filter(field -> !fields.containsKey(field)).toList();
            if (!missing.isEmpty()) {
                planned.add(Planned.leftOut(doc, "it has no field " + String.join(", ", missing) + " (" + WHERE_ARG
                                                 + ")"));
                continue;
            }
            final Optional<TimelineFields.Found> person = timelineFields.find(context.session(), doc,
                    InstructionRules.PERSON_FIELD, personFields, fields::containsKey);
            final Optional<TimelineFields.Found> user = person.isPresent()
                    ? Optional.empty()
                    : timelineFields.find(context.session(), doc, InstructionRules.USER_FIELD, userFields,
                            fields::containsKey);
            final Optional<TimelineFields.Found> who = person.or(() -> user);
            if (who.isEmpty()) {
                planned.add(Planned.leftOut(doc, "no field holding the person id or the user was found (a ## Fields "
                                                 + "'person:' or 'user:' line in the AGENTS doc names one)"));
                continue;
            }
            final String personField = who.get().field();
            final List<String> breadthFields = breadth.isEmpty()
                    ? defaultBreadth(context, doc, fields, elastic, personField)
                    : breadth.stream().filter(fields::containsKey).toList();
            final Optional<TimelineFields.Found> category = categoryField(context, doc, categoryFields, fields,
                    elastic);
            final Optional<TimelineFields.Found> country = countryField(context, doc, countryFields, fields);
            final List<String> defaults = new ArrayList<>();
            final boolean categories = onByDefault(categoriesAsked, category, doc.getName(), "categories",
                    "category", CATEGORIES_ARG, defaults);
            if (categories && category.isEmpty()) {
                defaults.add(doc.getName() + ": a screen counts categories from the index's category field only "
                             + "(category_field names it), never values classified by the model: none here.");
            }
            final boolean location = onByDefault(locationAsked, country, doc.getName(), "location", "country",
                    LOCATION_ARG, defaults);
            NullSafe.consume(who.get().suggestion(), line -> defaults.add(doc.getName() + ": " + line));
            final boolean hasIds = fields.containsKey(EqlSequenceResults.STREAM_ID)
                                   && fields.containsKey(EqlSequenceResults.EVENT_ID);
            final String feedBy = timelineFields.find(context.session(), doc, InstructionRules.FEED_FIELD,
                    List.of(), fields::containsKey).map(TimelineFields.Found::field).orElse(hasIds && elastic
                    ? EqlSequenceResults.STREAM_ID
                    : null);
            final String rareField = rare != null && countable(fields.get(rare), elastic)
                    ? rare
                    : null;
            if (rare != null && rareField == null) {
                notes.add(doc.getName() + ": " + (fields.containsKey(rare)
                        ? rare + " can't be grouped by (analysed text or a date): no rare values"
                        : "it has no field " + rare + ": no rare values") + ".");
            }
            final List<String> keywordFields = fields.values().stream()
                    .filter(field -> field.getFldType() == FieldType.KEYWORD
                                     || (!elastic && field.getFldType() == FieldType.TEXT))
                    .map(QueryField::getFldName)
                    .filter(name -> !name.equals(personField) && !name.equals(time.get().getFldName()))
                    .sorted()
                    .toList();
            planned.add(new Planned(doc, new Source(doc, time.get().getFldName(), elastic, sources.filters().of(doc)),
                    new Scope(personField, List.of()), new Fields(sums.stream().filter(fields::containsKey).toList(),
                    breadthFields), (person.isPresent()
                            ? PersonScope.By.PERSON
                            : PersonScope.By.LOGON).label() + " (" + personField + " from " + who.get().from() + ")",
                    hasIds, null, category.map(TimelineFields.Found::field).orElse(null), null,
                    country.map(TimelineFields.Found::field).orElse(null), elastic
                            ? fields.keySet().stream().filter(name -> name.endsWith(POINT_SUFFIX)).sorted()
                                    .findFirst().orElse(null)
                            : null, null, categories && category.isPresent(), location, defaults, feedBy)
                    .forScreen(rareField, keywordFields, List.copyOf(fields.keySet())));
        }
        if (planned.stream().noneMatch(Planned::usable)) {
            throw new WorkspaceException("No source can be screened: " + String.join("; ", planned.stream()
                    .map(p -> p.doc().getName() + ": " + p.leftOut())
                    .toList()) + ".");
        }
        return planned;
    }

    // The indexes given, else those the table or dashboard attached to the chat gives (a table's under its query), else
    // every Elastic and Lucene index the user can use; of the defaults, those holding no documents in the period left
    // out, with why, and those that couldn't be checked (a cluster that can't be reached or refuses) left out unnamed;
    // of Elastic Indexes over the same indices, only the widest read, the others left out saying so.
    private Defaults sourceDocs(final ToolCall request, final ToolCallContext context, final Sources period) {
        final List<String> given = NullSafe.list(stringListArg(request, SOURCES_ARG));
        final List<DocRef> docs = new ArrayList<>();
        final Map<DocRef, String> empty = new LinkedHashMap<>();
        SourceFilters filters = SourceFilters.NONE;
        if (given.isEmpty()) {
            final Attached attached = Objects.requireNonNullElse(period.attached(), Attached.NONE);
            NullSafe.consume(attached.problem(), period.notes()::add);
            if (attached.present()) {
                checked(attached.sources(), context, period, docs, empty);
            }
            if (attached.present() && docs.stream().anyMatch(doc -> !empty.containsKey(doc))) {
                period.notes().add(attachedNote(request, attached));
                filters = argsMap(request).get(WHERE_ARG) == null
                        ? attached.filters()
                        : SourceFilters.NONE;
            } else {
                if (period.tablePeriod()) {
                    // Its time range was the window as its query was to be read: with it passed over, the window is
                    // the usual one, so the comparison is made again.
                    throw new TablePassedOver(new Attached(AttachedSources.Kind.NONE, List.of(), null, null, null,
                            capitalised(attached.how()) + " hold no documents in the period its time range gives, "
                            + "so every index you can use was read, over the usual window."));
                }
                if (attached.present()) {
                    period.notes().add(capitalised(attached.how()) + " hold no documents in the period, so every "
                                       + "index you can use was read.");
                }
                docs.clear();
                empty.clear();
                final List<DocRef> usable = dataSourceAccess.listUsable().stream()
                        .filter(doc -> ElasticIndexDoc.TYPE.equals(doc.getType())
                                       || LuceneIndexDoc.TYPE.equals(doc.getType()))
                        .toList();
                final IndexDataCheck.Checked checked = checked(usable, context, period, docs, empty);
                if (docs.isEmpty() && !usable.isEmpty()) {
                    throw new WorkspaceException("None of the " + usable.size() + " Elastic and Lucene index(es) "
                                                 + "you can use could be checked for documents in the period, so "
                                                 + "there is nothing to compare: "
                                                 + checked.unchecked().getFirst().why() + ".");
                }
            }
        } else {
            for (final String name : given) {
                final List<DocRef> found = dataSourceAccess.find(name);
                if (found.isEmpty()) {
                    throw new WorkspaceException("No index you can use is called '" + name + "': list_data_sources "
                                                 + "gives them.");
                }
                docs.add(found.getFirst());
            }
        }
        if (docs.isEmpty()) {
            throw new WorkspaceException("You can't use any Elastic or Lucene index, so there is nothing to compare.");
        }
        if (empty.size() == docs.size()) {
            throw new WorkspaceException("None of the " + docs.size() + " Elastic and Lucene index(es) you can use "
                                         + "holds documents in the period, so there is nothing to compare: "
                                         + String.join("; ", empty.entrySet().stream()
                    .map(entry -> entry.getKey().getName() + " (" + entry.getValue() + ")")
                    .toList()) + ".");
        }
        OverlappingIndexes.reduce(indexResolverProvider, docs.stream().filter(doc -> !empty.containsKey(doc))
                .toList()).skipped().forEach(skipped -> empty.put(skipped.doc(), skipped.why()));
        return new Defaults(docs, empty, filters);
    }

    // Checks default indexes for documents in the period: those that couldn't be checked aren't kept; those holding
    // none kept, with why, to be left out.
    private IndexDataCheck.Checked checked(final List<DocRef> candidates,
                                           final ToolCallContext context,
                                           final Sources period,
                                           final List<DocRef> docs,
                                           final Map<DocRef, String> empty) {
        if (candidates.isEmpty()) {
            return new IndexDataCheck.Checked(List.of(), List.of(), List.of());
        }
        context.progress().report("Checking " + candidates.size() + " index(es) for documents in the period");
        final IndexDataCheck.Checked checked = indexDataCheck.checkAll(candidates, period.from(), period.to(),
                context.stopped());
        final Set<DocRef> unchecked = new HashSet<>();
        checked.unchecked().forEach(holding -> unchecked.add(holding.doc()));
        candidates.stream().filter(doc -> !unchecked.contains(doc)).forEach(docs::add);
        checked.empty().stream()
                .filter(holding -> !unchecked.contains(holding.doc()))
                .forEach(holding -> empty.put(holding.doc(), holding.why()));
        return checked;
    }


    // What the result says of the attached sources read: where they came from, and of a table's query, what of it
    // was used (the call's where in place of its conditions, where it gives one).
    private static String attachedNote(final ToolCall request, final Attached attached) {
        final String read = "Read " + attached.how() + ", as the call named no sources.";
        if (!attached.table()) {
            return read;
        }
        return argsMap(request).get(WHERE_ARG) == null
                ? read + " " + attached.tableNote()
                : read + " The call's " + WHERE_ARG + " was used in place of the table's conditions" + (
                        attached.timeFrom() != null || attached.timeTo() != null
                                ? ", and the usual window in place of its time range."
                                : ".");
    }

    // Whether an attached table's time range is the window, where the call gives none: only where its query is what is
    // read, i.e. a table is attached and a screen's where doesn't replace its conditions.
    private boolean readsTablePeriod(final ToolCall call, final Attached attached) {
        return attached.table() && !(population(call) && argsMap(call).get(WHERE_ARG) != null);
    }

    private static String capitalised(final String text) {
        return text.isEmpty()
                ? text
                : Character.toUpperCase(text.charAt(0)) + text.substring(1);
    }

    // The table or dashboard attached to the chat, where the call names no sources.
    private Attached attached(final ToolCall request, final ToolCallContext context) {
        if (attachedSources == null || !NullSafe.list(stringListArg(request, SOURCES_ARG)).isEmpty()) {
            return Attached.NONE;
        }
        return attachedSources.find(context, Set.of(ElasticIndexDoc.TYPE, LuceneIndexDoc.TYPE),
                Set.of(ElasticIndexDoc.TYPE));
    }

    /// Reads a screen's `where`: a list of `{field, condition, value}` (or one), each EQUALS (exact) or IN (values
    /// separated by commas).
    ///
    /// @param given The argument as given, or null.
    /// @return Each condition.
    static List<Condition> conditions(final Object given) {
        final List<?> items;
        if (given == null) {
            items = List.of();
        } else if (given instanceof final List<?> list) {
            items = list;
        } else if (given instanceof final Map<?, ?> one) {
            items = List.of(one);
        } else if (NullSafe.isBlankString(String.valueOf(given))) {
            items = List.of();
        } else {
            items = parsedConditions(String.valueOf(given));
        }
        final List<Condition> conditions = new ArrayList<>();
        for (final Object item : items) {
            if (!(item instanceof final Map<?, ?> map) || map.get("field") == null
                || String.valueOf(map.get("field")).isBlank()) {
                throw new WorkspaceException(WHERE_ARG + " must be a list of {\"field\": ..., \"value\": ...}, each "
                                             + "with a field.");
            }
            final String field = String.valueOf(map.get("field")).strip();
            final String condition = map.get("condition") == null || String.valueOf(map.get("condition")).isBlank()
                    ? EQUALS
                    : String.valueOf(map.get("condition")).strip().toUpperCase(Locale.ROOT);
            final String value = map.get("value") == null
                    ? ""
                    : String.valueOf(map.get("value"));
            final List<String> values = switch (condition) {
                case EQUALS -> List.of(value.strip());
                case IN -> List.of(value.split(",")).stream().map(String::strip).filter(v -> !v.isEmpty())
                        .distinct().toList();
                default -> throw new WorkspaceException(WHERE_ARG + " takes EQUALS (an exact value) or IN (values "
                                                        + "separated by commas), not " + condition + ": the "
                                                        + "aggregates filter on exact values.");
            };
            if (values.isEmpty() || values.getFirst().isEmpty()) {
                throw new WorkspaceException(WHERE_ARG + ": give " + field + " a value.");
            }
            conditions.add(new Condition(field, values));
        }
        return conditions;
    }

    private static List<?> parsedConditions(final String text) {
        try {
            final Object parsed = JsonUtil.readValue(text, Object.class);
            if (parsed instanceof final List<?> list) {
                return list;
            } else if (parsed instanceof final Map<?, ?> one) {
                return List.of(one);
            }
        } catch (final RuntimeException e) {
            LOGGER.debug(() -> "where isn't JSON: " + text, e);
        }
        throw new WorkspaceException(WHERE_ARG + " must be a list of {\"field\": ..., \"value\": ...}.");
    }

    // --------------------------------------------------------------------------------
    // The feeds

    // A source's feeds, each with its first and last day, from everyone's events by its feed field or StreamId (each
    // stream's feed looked up in one batch), said in the notes: the person's baseline is their activity across
    // every feed, and coverage is judged by day across them.
    private List<FeedSpan> feeds(final Planned source,
                                 final Table table,
                                 final ToolTimeZone zone,
                                 final List<String> notes) {
        final boolean byStream = EqlSequenceResults.STREAM_ID.equals(source.feedBy());
        final Map<String, String> feedOf = new LinkedHashMap<>();
        if (byStream) {
            final List<Long> ids = new ArrayList<>();
            for (final Map<String, String> row : table.rows()) {
                NullSafe.consume(number(row.get(AggregateQuery.groupColumn(0))), ids::add);
            }
            try {
                final StreamProvenance.Provenance provenance = streamProvenanceProvider.get().of(ids);
                NullSafe.consume(provenance, found -> found.streams().forEach((id, stream) ->
                        feedOf.put(String.valueOf(id), stream.feed())));
            } catch (final RuntimeException e) {
                LOGGER.debug(() -> "The streams' feeds weren't looked up: " + e.getMessage(), e);
            }
        }
        final Map<String, LocalDate[]> spans = new LinkedHashMap<>();
        for (final Map<String, String> row : table.rows()) {
            final String value = row.get(AggregateQuery.groupColumn(0));
            final String feed = byStream
                    ? feedOf.get(numberText(value))
                    : value;
            final LocalDate first = day(row.get(ActivityProfiles.FIRST), zone);
            final LocalDate last = day(row.get(ActivityProfiles.LAST), zone);
            if (NullSafe.isBlankString(feed) || first == null || last == null) {
                continue;
            }
            spans.merge(feed, new LocalDate[]{first, last}, CompareActivityTool::widest);
        }
        final List<FeedSpan> out = new ArrayList<>();
        spans.forEach((feed, days) -> out.add(new FeedSpan(feed, days[0], days[1])));
        out.sort(Comparator.comparing(FeedSpan::first).thenComparing(FeedSpan::feed));
        if (!out.isEmpty()) {
            notes.add(source.source().name() + "'s feeds (by " + (byStream
                    ? "StreamId, each stream's feed from its meta"
                    : "its feed field " + source.feedBy()) + "): " + String.join(", ", out.stream()
                    .map(feed -> feed.feed() + " " + feed.first() + " to " + feed.last())
                    .toList()) + ". The baseline is the person's activity across them all, and coverage is "
                      + "judged by day across them: a day with no event from any is a gap, not quiet." + (table
                    .cutShort()
                    ? " (Read from the first " + table.rows().size() + " rows: there may be more.)"
                    : ""));
        }
        return out;
    }

    // The days from the earlier first to the later last.
    private static LocalDate[] widest(final LocalDate[] a, final LocalDate[] b) {
        final LocalDate first = a[0].isBefore(b[0])
                ? a[0]
                : b[0];
        final LocalDate last = a[1].isAfter(b[1])
                ? a[1]
                : b[1];
        return new LocalDate[]{first, last};
    }

    private static LocalDate day(final String instant, final ToolTimeZone zone) {
        if (NullSafe.isBlankString(instant)) {
            return null;
        }
        try {
            return Instant.parse(instant.strip()).atZone(zone.zone()).toLocalDate();
        } catch (final DateTimeParseException e) {
            return null;
        }
    }

    private static Long number(final String text) {
        try {
            return text == null
                    ? null
                    : (long) Double.parseDouble(text.strip());
        } catch (final NumberFormatException e) {
            return null;
        }
    }

    private static String numberText(final String text) {
        final Long number = number(text);
        return number == null
                ? text
                : String.valueOf(number);
    }

    // --------------------------------------------------------------------------------
    // The sources

    // Every source to read, each with whose events it is filtered to and its fields; those that can't be read kept,
    // with why, for the result to say.
    private List<Planned> plan(final ToolCall request,
                               final ToolCallContext context,
                               final String person,
                               final List<String> logonIds,
                               final boolean targets,
                               final Boolean categoriesAsked,
                               final Boolean locationAsked,
                               final Sources period) {
        final Defaults sources = sourceDocs(request, context, period);
        final List<DocRef> docs = sources.docs();
        final List<String> personFields = optionalList(stringArg(request, PERSON_FIELD_ARG));
        final List<String> userFields = optionalList(stringArg(request, USER_FIELD_ARG));
        final List<Transform> logonForms = PersonScope.logonForms(argsMap(request).get(LOGON_FORMS_ARG));
        final List<String> sums = NullSafe.list(stringListArg(request, SUM_FIELDS_ARG));
        final List<String> breadth = NullSafe.list(stringListArg(request, BREADTH_FIELDS_ARG));
        final List<String> categoryFields = optionalList(stringArg(request, CATEGORY_FIELD_ARG));
        final String accessField = stringArg(request, ACCESS_FIELD_ARG);
        final List<String> countryFields = optionalList(stringArg(request, COUNTRY_FIELD_ARG));
        final List<Planned> planned = new ArrayList<>();
        for (final DocRef doc : docs) {
            if (sources.empty().containsKey(doc)) {
                planned.add(Planned.leftOut(doc, sources.empty().get(doc)));
                continue;
            }
            final Optional<QueryField> time = dataSourceAccess.timeField(doc);
            final boolean elastic = ElasticIndexDoc.TYPE.equals(doc.getType());
            final Map<String, QueryField> fields = new LinkedHashMap<>();
            EsqlQueryTool.analysedFields(queryServiceProvider.get(), doc)
                    .forEach(field -> fields.put(field.getFldName(), field));
            if (time.isEmpty()) {
                planned.add(Planned.leftOut(doc, "it has no time field"));
                continue;
            }
            final Source source = new Source(doc, time.get().getFldName(), elastic, sources.filters().of(doc));
            final PersonScope.Scope scope = PersonScope.resolve(timelineFields, context.session(), doc, person,
                    logonIds, personFields, userFields, fields::containsKey);
            if (!scope.usable()) {
                planned.add(Planned.leftOut(doc, scope.leftOut()));
                continue;
            }
            final List<String> sumFields = sums.stream().filter(fields::containsKey).toList();
            final List<String> breadthFields = breadth.isEmpty()
                    ? defaultBreadth(context, doc, fields, elastic, scope.field().field())
                    : breadth.stream().filter(fields::containsKey).toList();
            final boolean hasIds = fields.containsKey(EqlSequenceResults.STREAM_ID)
                                   && fields.containsKey(EqlSequenceResults.EVENT_ID);
            final Targeted targeted = targets
                    ? targeted(request, context, doc, person, logonIds, scope, fields, userFields, personFields)
                    : null;
            final Optional<TimelineFields.Found> category = categoryField(context, doc, categoryFields, fields,
                    elastic);
            final Optional<TimelineFields.Found> country = countryField(context, doc, countryFields, fields);
            final List<String> defaults = new ArrayList<>();
            final boolean categories = onByDefault(categoriesAsked, category, doc.getName(), "categories",
                    "category", CATEGORIES_ARG, defaults);
            final boolean location = onByDefault(locationAsked, country, doc.getName(), "location", "country",
                    LOCATION_ARG, defaults);
            // A user (or person) field found by a guess: the ## Fields line that would make it the site's, to offer.
            NullSafe.consume(scope.field().suggestion(), line -> defaults.add(doc.getName() + ": " + line));
            // The feeds are told apart by the index's feed field (the call's, the AGENTS doc's ## Fields 'feed:'),
            // else by StreamId, each stream's feed from its meta.
            final String feedBy = timelineFields.find(context.session(), doc, InstructionRules.FEED_FIELD,
                    List.of(), fields::containsKey).map(TimelineFields.Found::field).orElse(hasIds && elastic
                    ? EqlSequenceResults.STREAM_ID
                    : null);
            final List<Transform> forms = scope.by() == PersonScope.By.LOGON
                    ? logonForms
                    : List.of();
            if (!forms.isEmpty() && !elastic) {
                defaults.add(doc.getName() + ": " + LOGON_FORMS_ARG + " need an Elastic Index (a scripted field in "
                             + "ES|QL), so its logon ids were matched exactly.");
            }
            final List<Transform> applied = elastic
                    ? forms
                    : List.of();
            final List<String> values = applied.isEmpty()
                    ? scope.values()
                    : scope.values().stream().map(value -> Transform.applyAll(applied, value)).distinct().toList();
            planned.add(new Planned(doc, source, new Scope(scope.field().field(), values, applied),
                    new Fields(sumFields, breadthFields), scope.by().label() + " (" + scope.field().field() + " from "
                                                          + scope.field().from() + ")" + (applied.isEmpty()
                            ? ""
                            : ", matched with " + PersonScope.describe(applied) + ": " + PersonScope.SCRIPTED),
                    hasIds, null,
                    category.map(TimelineFields.Found::field).orElse(null),
                    accessField != null && fields.containsKey(accessField)
                            ? accessField
                            : null, country.map(TimelineFields.Found::field).orElse(null), elastic
                            ? fields.keySet().stream().filter(name -> name.endsWith(POINT_SUFFIX)).sorted()
                                    .findFirst().orElse(null)
                            : null, targeted, categories, location, defaults, feedBy));
        }
        if (planned.stream().noneMatch(Planned::usable)) {
            throw new WorkspaceException("No source can be compared: " + String.join("; ", planned.stream()
                    .map(p -> p.doc().getName() + ": " + p.leftOut())
                    .toList()) + ".");
        }
        return planned;
    }

    // The planned sources with, after each read by logon id, one more for each of the person's other accounts linked
    // there (CompareAccounts: an ## Accounts rule's shape, a linked line, the chat's links), at most
    // CompareAccounts.MAX_LINKED a source: its own scope, so its own baseline, named by the account. Each account
    // found is said in the notes with the line or link that decided it.
    private List<Planned> withLinkedAccounts(final ToolCall request,
                                             final ToolCallContext context,
                                             final List<String> logonIds,
                                             final List<Planned> planned,
                                             final AggregateRunner runner,
                                             final Context runContext,
                                             final Instant from,
                                             final Instant to,
                                             final List<String> notes,
                                             final Map<Planned, String> linkedNames,
                                             final int[] queries) {
        if (NullSafe.isEmptyCollection(logonIds)) {
            return planned;
        }
        final Kept kept = AccountLinksKept.read(sessionWorkspace(context));
        // Every account an identity source says the person holds is looked for too (the call's line, else the
        // AGENTS docs' where the sources are).
        final Identity identity = identity(request, context, planned.stream()
                .filter(source -> source.usable() && source.label().startsWith(PersonScope.By.LOGON.label()))
                .map(Planned::doc)
                .toList(), logonIds, to, notes);
        final List<AggregateQuery> asked = new ArrayList<>();
        final Map<Integer, List<AccountRules.Line>> linesAt = new LinkedHashMap<>();
        final Map<Integer, List<String>> ownAt = new LinkedHashMap<>();
        final Set<String> looked = new LinkedHashSet<>(logonIds);
        for (int i = 0; i < planned.size(); i++) {
            final Planned source = planned.get(i);
            if (!source.usable() || !source.label().startsWith(PersonScope.By.LOGON.label())) {
                continue;
            }
            final List<AccountRules.Line> lines = timelineFields.accounts(context.session(), source.doc());
            // A logon id given that a rule or the identity source links to the person is one of their other
            // accounts, compared as one, not their own.
            final List<String> givenLinked = AccountLinking.givenLinked(logonIds, lines, kept, identity);
            final List<String> own = logonIds.stream().filter(account -> !givenLinked.contains(account)).toList();
            final List<String> candidates = new ArrayList<>(CompareAccounts.candidates(own, lines, kept));
            final List<String> held = identity == null
                    ? List.of()
                    : identity.otherAccounts(own);
            Stream.concat(givenLinked.stream(), held.stream())
                    .filter(account -> candidates.stream().noneMatch(one -> AccountRules.sameAccount(one, account)))
                    .forEach(candidates::add);
            if (candidates.isEmpty()) {
                continue;
            }
            looked.addAll(candidates);
            final Set<String> fields = new LinkedHashSet<>();
            EsqlQueryTool.analysedFields(queryServiceProvider.get(), source.doc()).forEach(field ->
                    fields.add(field.getFldName()));
            final String domainField = timelineFields.find(context.session(), source.doc(),
                    InstructionRules.DOMAIN_FIELD, List.of(), fields::contains).map(TimelineFields.Found::field)
                    .orElse(null);
            final List<Transform> transforms = source.scope().transforms();
            asked.add(CompareAccounts.query(source.source(), source.scope().field(), domainField,
                    candidates.stream().map(account -> Transform.applyAll(transforms, account)).distinct().toList(),
                    from, to).withTransformed(source.scope().field(), transforms));
            linesAt.put(i, lines);
            ownAt.put(i, own);
        }
        if (asked.isEmpty()) {
            return planned;
        }
        // Read again with every account looked for, so one another person holds is known to be theirs.
        final Identity reread = identity == null || identitySources == null
                ? null
                : identitySources.read(context, identity.line(), looked, to).identity();
        final Identity deciding = reread == null
                ? identity
                : reread;
        context.progress().report("Looking for the person's other accounts in " + asked.size() + " source(s)");
        final List<Table> tables = runner.run(asked, runContext);
        queries[0] += tables.stream().mapToInt(Table::queries).sum();
        final List<Planned> out = new ArrayList<>();
        int at = 0;
        for (int i = 0; i < planned.size(); i++) {
            final Planned source = planned.get(i);
            if (!linesAt.containsKey(i)) {
                out.add(source);
                continue;
            }
            final List<String> own = ownAt.get(i);
            // The ids given that are linked accounts are read in scopes of their own, not with the person's.
            final List<String> linkedValues = logonIds.stream()
                    .filter(account -> !own.contains(account))
                    .map(account -> Transform.applyAll(source.scope().transforms(), account))
                    .toList();
            out.add(linkedValues.isEmpty()
                    ? source
                    : source.withScope(new Scope(source.scope().field(), source.scope().values().stream()
                            .filter(value -> !linkedValues.contains(value))
                            .toList(), source.scope().transforms())));
            final Table table = tables.get(at++);
            notes.addAll(table.notes());
            int linked = 0;
            for (final CompareAccounts.Found found : CompareAccounts.decide(table, own, linesAt.get(i), kept,
                    deciding)) {
                final AccountLinking.Decision decision = found.decision();
                final String name = source.source().name() + " (" + decision.account() + ")";
                if (!decision.linked()) {
                    notes.add(source.source().name() + ": " + decision.describe() + ".");
                } else if (linked >= CompareAccounts.MAX_LINKED) {
                    notes.add(source.source().name() + ": " + decision.describe() + "; not compared: at most "
                              + CompareAccounts.MAX_LINKED + " linked accounts are compared a source.");
                } else {
                    linked++;
                    final Planned copy = new Planned(source.doc(), source.source(), new Scope(source.scope().field(),
                            List.of(Transform.applyAll(source.scope().transforms(), decision.account())),
                            source.scope().transforms()), source.fields(), source.label() + "; linked account "
                                                                           + decision.account(),
                            source.hasEventIds(), null, source.categoryField(), source.accessField(),
                            source.countryField(), source.pointField(), null, source.categories(), source.location(),
                            List.of(), source.feedBy());
                    linkedNames.put(copy, name);
                    out.add(copy);
                    notes.add(source.source().name() + ": " + decision.describe() + " (" + found.events()
                              + " events); compared against its own baseline, its findings under '" + name + "'.");
                }
            }
        }
        return out;
    }

    // The identity source for the sources read by logon id: the call's line, else the AGENTS docs' where they are;
    // read for the accounts given (null for everyone), as of the end; what was said of it in the notes. Where no line
    // names one, an index found to hold a person id and accounts is only offered (in the notes). Null where none is
    // read.
    private Identity identity(final ToolCall request,
                              final ToolCallContext context,
                              final List<DocRef> sources,
                              final List<String> accounts,
                              final Instant end,
                              final List<String> notes) {
        if (identitySources == null || sources.isEmpty()) {
            return null;
        }
        final String given = stringArg(request, IdentitySources.IDENTITY_ARG);
        final Optional<IdentityLine> line = identitySources.line(context, given, null, null, sources);
        if (line.isEmpty()) {
            if (!IdentitySources.finding(given)) {
                // Indexes are looked at for one to offer only when the user asks.
                return null;
            }
            final List<String> offers = identitySources.offer(context, sources);
            if (offers.isEmpty()) {
                notes.add("No ## Accounts identity line names an identity source, and none of the indexes you "
                          + "can use (at most " + IdentitySources.MAX_SCANNED + " looked at) holds a person id "
                          + "and accounts without a host field.");
            }
            offers.forEach(offered -> notes.add("No ## Accounts identity line "
                                                                                 + "names an identity source; one "
                                                                                 + "found holds a person id and "
                                                                                 + "accounts. Offer the line `"
                                                                                 + offered + "` for the AGENTS "
                                                                                 + "doc, or pass it as "
                                                                                 + IdentitySources.IDENTITY_ARG
                                                                                 + " for one call: it isn't used "
                                                                                 + "unasked."));
            return null;
        }
        final IdentitySources.Found found = identitySources.read(context, line.get(), accounts, end);
        notes.addAll(found.notes());
        NullSafe.consume(found.offered(), offered -> notes.add("Offer the ## Accounts line `" + offered + "` in "
                                                               + "place of " + line.get().cited() + " (written in "
                                                               + "full: shown type, name, uuid)."));
        NullSafe.consume(found.identity(), read -> notes.add("Accounts tied to people by " + read.describe() + "."));
        return found.identity();
    }

    // How what was done to the person is read in one index: its target field (the call's, the AGENTS doc's ## Fields
    // 'target person:' or 'target user:', the convention's), their own acts on themselves left out by the actor's
    // field; the type by the Action, element or event code field; the actor's logon (else person) field for the
    // accounts acting on them.
    private Targeted targeted(final ToolCall request,
                              final ToolCallContext context,
                              final DocRef doc,
                              final String person,
                              final List<String> logonIds,
                              final PersonScope.Scope scope,
                              final Map<String, QueryField> fields,
                              final List<String> userFields,
                              final List<String> personFields) {
        final PersonScope.Target target = PersonScope.target(timelineFields, context.session(), doc, person,
                logonIds, optionalList(stringArg(request, TARGET_PERSON_FIELD_ARG)),
                optionalList(stringArg(request, TARGET_USER_FIELD_ARG)), scope, fields::containsKey);
        if (!target.usable()) {
            return new Targeted(null, null, null, false, null, target.leftOut());
        }
        String type = null;
        for (final String what : List.of(InstructionRules.ACTION_FIELD, InstructionRules.ELEMENT_FIELD,
                InstructionRules.EVENT_TYPE_FIELD)) {
            if (type == null) {
                type = timelineFields.find(context.session(), doc, what, List.of(), fields::containsKey)
                        .map(TimelineFields.Found::field)
                        .orElse(null);
            }
        }
        final String actor = timelineFields.find(context.session(), doc, InstructionRules.USER_FIELD, userFields,
                        fields::containsKey)
                .or(() -> timelineFields.find(context.session(), doc, InstructionRules.PERSON_FIELD, personFields,
                        fields::containsKey))
                .map(TimelineFields.Found::field)
                .orElse(null);
        return new Targeted(new ActivityProfiles.TargetScope(target.field().field(), target.values(),
                target.actorField(), target.actorValues()), type, actor, target.by() == scope.by(),
                target.describe(), null);
    }

    // The person's events by day and value of the first breadth field (and the index's category field, where it
    // has one; by that alone where there is no breadth field).
    private static AggregateQuery categoryQuery(final Planned source, final Instant from, final Instant to) {
        final List<String> groups = new ArrayList<>();
        if (!source.fields().breadth().isEmpty()) {
            groups.add(source.fields().breadth().getFirst());
        }
        if (source.categoryField() != null) {
            groups.add(source.categoryField());
        }
        return new AggregateQuery(source.source(), source.scope().filter(), from, to, AggregateQuery.Bucket.DAY,
                groups, List.of(new AggregateQuery.Metric(AggregateQuery.Kind.COUNT, null, ActivityProfiles.EVENTS)),
                ActivityProfiles.MAX_ROWS);
    }

    // Each category's events a day: from the index's category field, else the values' categories by the model; the
    // site's list and the corrections over both. The categories are written to a file, said in the notes.
    private Map<String, SortedMap<LocalDate, Double>> categorised(final ToolCallContext context,
                                                                           final SessionWorkspace workspace,
                                                                           final Planned source,
                                                                           final Table table,
                                                                           final Map<String, String> siteList,
                                                                           final Map<String, String> corrections,
                                                                           final String folder,
                                                                           final List<String> notes) {
        if (table.cutShort()) {
            notes.add(source.source().name() + ": the events by " + (source.fields().breadth().isEmpty()
                    ? source.categoryField()
                    : source.fields().breadth().getFirst()) + " were cut short at " + ActivityProfiles.MAX_ROWS
                      + " rows a month: the categories' counts are approximate.");
        }
        final List<List<String>> rows = new ArrayList<>();
        final Map<String, SortedMap<LocalDate, Double>> daily = source.categoryField() != null
                ? fromField(source, table, siteList, corrections, rows, notes)
                : classified(context, workspace, source, table, siteList, corrections, rows, notes);
        final WorkspacePath path = WorkspacePath.parse(folder + safe(source.source().name()) + "-" + CATEGORIES_FILE);
        ToolTables.write(workspace, path, List.of("field", "value", "category", "origin", "events"), rows,
                source.doc().getUuid());
        notes.add(source.source().name() + ": each value's category is in " + path.path() + ".");
        final Map<String, SortedMap<LocalDate, Double>> extra = new LinkedHashMap<>();
        daily.forEach((category, days) -> extra.put(ActivityScoring.CATEGORY + category, days));
        return extra;
    }

    // Each category's events a day from the index's category field, row by row (a value may be of more than one
    // category), the site's list and the corrections of a value over its field's category; the categories file's
    // rows added, a value and category a row.
    private static Map<String, SortedMap<LocalDate, Double>> fromField(final Planned source,
                                                                       final Table table,
                                                                       final Map<String, String> siteList,
                                                                       final Map<String, String> corrections,
                                                                       final List<List<String>> rows,
                                                                       final List<String> notes) {
        final boolean byValue = !source.fields().breadth().isEmpty();
        final String field = byValue
                ? source.fields().breadth().getFirst()
                : source.categoryField();
        final Map<String, SortedMap<LocalDate, Double>> daily = new TreeMap<>();
        final Map<List<String>, Long> counts = new TreeMap<>(Comparator.comparing((List<String> key) -> key.get(0))
                .thenComparing(key -> key.get(1)).thenComparing(key -> key.get(2)));
        for (final Map<String, String> row : table.rows()) {
            final String bucket = row.get(AggregateQuery.BUCKET_COLUMN);
            final String value = row.get(AggregateQuery.groupColumn(0));
            final String fieldCategory = byValue
                    ? row.get(AggregateQuery.groupColumn(1))
                    : value;
            if (NullSafe.isBlankString(bucket)) {
                continue;
            }
            // A row with no value but a category (an event without the breadth field) still counts in it.
            final String key = NullSafe.string(value).toLowerCase(Locale.ROOT);
            final ActivityCategories.Category category;
            if (byValue && siteList.containsKey(key)) {
                category = new ActivityCategories.Category(siteList.get(key), ActivityCategories.Origin.SITE);
            } else if (byValue && corrections.containsKey(key)) {
                category = new ActivityCategories.Category(corrections.get(key), ActivityCategories.Origin.CORRECTED);
            } else if (NullSafe.isNonBlankString(fieldCategory)) {
                category = new ActivityCategories.Category(fieldCategory, ActivityCategories.Origin.FIELD);
            } else {
                continue;
            }
            final double events = ActivityProfiles.number(row.get(ActivityProfiles.EVENTS));
            counts.merge(List.of(NullSafe.string(value), category.name(),
                            category.origin().name().toLowerCase(Locale.ROOT)),
                    (long) events, Long::sum);
            if (!ActivityCategories.OTHER.equals(category.name())) {
                daily.computeIfAbsent(category.name(), k -> new TreeMap<>()).merge(LocalDate.parse(bucket), events,
                        Double::sum);
            }
        }
        counts.forEach((key, events) -> rows.add(List.of(field, key.get(0), key.get(1), key.get(2),
                String.valueOf(events))));
        notes.add(source.source().name() + ": categories from its field " + source.categoryField()
                  + (byValue && !(siteList.isEmpty() && corrections.isEmpty())
                ? ", the site's list and corrections over it"
                : "") + ".");
        return daily;
    }

    // Each category's events a day, the first breadth field's values classified by the model (the site's list and
    // corrections over it); the categories file's rows added, a value a row.
    private static Map<String, SortedMap<LocalDate, Double>> classified(final ToolCallContext context,
                                                                        final SessionWorkspace workspace,
                                                                        final Planned source,
                                                                        final Table table,
                                                                        final Map<String, String> siteList,
                                                                        final Map<String, String> corrections,
                                                                        final List<List<String>> rows,
                                                                        final List<String> notes) {
        final String field = source.fields().breadth().getFirst();
        final SortedMap<LocalDate, Map<String, Double>> byDay = new TreeMap<>();
        final Map<String, Long> counts = new LinkedHashMap<>();
        for (final Map<String, String> row : table.rows()) {
            final String value = row.get(AggregateQuery.groupColumn(0));
            final String bucket = row.get(AggregateQuery.BUCKET_COLUMN);
            if (NullSafe.isBlankString(value) || NullSafe.isBlankString(bucket)) {
                continue;
            }
            final double events = ActivityProfiles.number(row.get(ActivityProfiles.EVENTS));
            byDay.computeIfAbsent(LocalDate.parse(bucket), k -> new LinkedHashMap<>()).merge(value, events,
                    Double::sum);
            counts.merge(value, (long) events, Long::sum);
        }
        final ActivityCategories.Classified classified = ActivityCategories.classify(workspace, field, counts,
                siteList, corrections, context.sideCalls(), context.progress());
        final Map<String, ActivityCategories.Category> categories = new TreeMap<>(classified.categories());
        classified.notes().forEach(note -> notes.add(source.source().name() + ": " + note));
        categories.forEach((value, category) -> rows.add(List.of(field, value, category.name(),
                category.origin().name().toLowerCase(Locale.ROOT), String.valueOf(counts.getOrDefault(value, 0L)))));
        return ActivityCategories.daily(byDay, categories);
    }

    // The category field: the call's, the AGENTS doc's ## Fields 'category:', else the flat profile's Category or
    // an ECS-style *.category field (not ECS's event.category, the event's own kind), of a type that can be grouped
    // by.
    private Optional<TimelineFields.Found> categoryField(final ToolCallContext context,
                                                         final DocRef doc,
                                                         final List<String> given,
                                                         final Map<String, QueryField> fields,
                                                         final boolean elastic) {
        final Predicate<String> usable = name -> countable(fields.get(name), elastic);
        return timelineFields.find(context.session(), doc, InstructionRules.CATEGORY_FIELD, given, usable)
                .or(() -> fields.keySet().stream()
                        .filter(usable)
                        .filter(name -> name.equals(FLAT_CATEGORY)
                                        || (name.endsWith(CATEGORY_SUFFIX) && !name.equals(EVENT_CATEGORY)))
                        .min(Comparator.comparing((String name) -> !name.equals(FLAT_CATEGORY))
                                .thenComparing(name -> name))
                        .map(name -> new TimelineFields.Found(name, TimelineFields.Origin.CONVENTION,
                                name.equals(FLAT_CATEGORY)
                                        ? "flat"
                                        : "*" + CATEGORY_SUFFIX)));
    }

    // The country field: the call's, the AGENTS doc's ## Fields 'country:', else a *.geo.country_iso_code field
    // (source.* first, as sign-ins record where they came from there), else the flat profile's Country.
    private Optional<TimelineFields.Found> countryField(final ToolCallContext context,
                                                        final DocRef doc,
                                                        final List<String> given,
                                                        final Map<String, QueryField> fields) {
        return timelineFields.find(context.session(), doc, InstructionRules.COUNTRY_FIELD, given,
                        fields::containsKey)
                .or(() -> fields.keySet().stream()
                        .filter(name -> name.endsWith(COUNTRY_SUFFIX))
                        .min(Comparator.comparing((String name) -> !name.startsWith("source."))
                                .thenComparing(name -> name))
                        .map(name -> new TimelineFields.Found(name, TimelineFields.Origin.CONVENTION,
                                "ECS *" + COUNTRY_SUFFIX)))
                .or(() -> fields.containsKey(FLAT_COUNTRY)
                        ? Optional.of(new TimelineFields.Found(FLAT_COUNTRY, TimelineFields.Origin.CONVENTION,
                        "flat"))
                        : Optional.empty());
    }

    /// Whether a feature that needs a field (categories, location) is on for a source: as asked, else on where the
    /// source has the field. What was on by default, and why, is added to the notes.
    ///
    /// @param asked    The call's true or false, or null where it wasn't given.
    /// @param field    The source's field for it, if it has one.
    /// @param source   The source's name.
    /// @param feature  The feature, as the notes say it (`categories`).
    /// @param what     What the field holds, as the notes say it (`category`).
    /// @param arg      The argument that turns it off.
    /// @param defaults The notes of what was on by default, added to.
    /// @return True if it is on.
    static boolean onByDefault(final Boolean asked,
                               final Optional<TimelineFields.Found> field,
                               final String source,
                               final String feature,
                               final String what,
                               final String arg,
                               final List<String> defaults) {
        if (asked != null) {
            return asked;
        }
        field.ifPresent(found -> defaults.add(source + ": " + feature + " on by default, as it has a " + what
                                              + " field (" + found.field() + " from " + found.from() + "); "
                                              + arg + ": false turns it off."));
        return field.isPresent();
    }

    private static Map<String, String> pairs(final List<String> values, final String arg) {
        try {
            return ActivityCategories.pairs(values);
        } catch (final IllegalArgumentException e) {
            throw new WorkspaceException(arg + ": " + e.getMessage() + ": give value=category.");
        }
    }

    // Each usable source's ## Exclusions lines (the AGENTS docs' where it is) with its event type and object fields,
    // so the patterns they leave out of a timeline are watched here.
    private List<ExcludedPatterns.Target> watchTargets(final ToolCallContext context, final List<Planned> usable) {
        final List<ExcludedPatterns.Target> targets = new ArrayList<>();
        for (final Planned source : usable) {
            final List<InstructionRules.ExclusionRule> lines = timelineFields.exclusions(context.session(),
                    source.doc());
            String typeField = null;
            String objectField = null;
            if (!lines.isEmpty()) {
                final Map<String, QueryField> fields = new LinkedHashMap<>();
                EsqlQueryTool.analysedFields(queryServiceProvider.get(), source.doc()).forEach(field -> fields.put(
                        field.getFldName(), field));
                for (final String what : List.of(InstructionRules.EVENT_TYPE_FIELD, InstructionRules.ELEMENT_FIELD,
                        InstructionRules.ACTION_FIELD)) {
                    if (typeField == null) {
                        typeField = timelineFields.find(context.session(), source.doc(), what, List.of(),
                                fields::containsKey).map(TimelineFields.Found::field).orElse(null);
                    }
                }
                objectField = timelineFields.find(context.session(), source.doc(), InstructionRules.OBJECT_FIELD,
                        List.of(), fields::containsKey).map(TimelineFields.Found::field).orElse(null);
            }
            targets.add(new ExcludedPatterns.Target(source.source(), source.scope(), lines, typeField,
                    objectField));
        }
        return targets;
    }

    // The host, application and object fields the index has (by the call, skill, AGENTS doc or convention), of a
    // type that can be counted distinct.
    private List<String> defaultBreadth(final ToolCallContext context,
                                        final DocRef doc,
                                        final Map<String, QueryField> fields,
                                        final boolean elastic,
                                        final String personField) {
        final List<String> found = new ArrayList<>();
        for (final String what : List.of(InstructionRules.HOST_FIELD, InstructionRules.APPLICATION_FIELD,
                InstructionRules.OBJECT_FIELD)) {
            timelineFields.find(context.session(), doc, what, List.of(), name -> countable(fields.get(name), elastic))
                    .map(TimelineFields.Found::field)
                    .filter(field -> !field.equals(personField) && !found.contains(field))
                    .ifPresent(found::add);
        }
        return found;
    }

    // A field whose values can be counted distinct and grouped by: not analysed text on Elasticsearch, nor a date.
    private static boolean countable(final QueryField field, final boolean elastic) {
        if (field == null) {
            return false;
        }
        final FieldType type = field.getFldType();
        return type != FieldType.DATE && type != FieldType.DENSE_VECTOR && !(elastic && type == FieldType.TEXT);
    }

    private void audit(final ToolCallContext context, final Planned source, final List<Table> tables,
                       final int queries) {
        final String first = tables.stream()
                .map(Table::text)
                .filter(NullSafe::isNonBlankString)
                .findFirst()
                .orElse("");
        final long rows = tables.stream().mapToLong(table -> table.rows().size()).sum();
        auditLog.searched(context.session(), source.doc(), first + (queries > 1
                ? "\n(and " + (queries - 1) + " more aggregates of the same person and period)"
                : ""), rows, "Aggregates of " + source.label() + " by the " + ToolName.COMPARE_ACTIVITY.id() + " tool");
    }

    // Past the cap: asks whether to read the first people's groups; over MCP, or with no form, reads them and says
    // so.
    private boolean askedToReadFirst(final ToolCall request,
                                     final ToolCallContext context,
                                     final Planned source,
                                     final int active,
                                     final int cap,
                                     final List<String> notes) {
        if (!context.session().isChat() || !context.userQuestions().canAsk()) {
            notes.add(source.source().name() + ": " + active + " people were active, more than the " + MAX_PEOPLE
                      + " whose " + "groups are read in a call, and no form could ask: only the first " + cap
                      + " were read, so the peer group may be missing members.");
            return true;
        }
        final Map<String, Object> form = new LinkedHashMap<>();
        form.put("type", "object");
        form.put("properties", Map.of("choice", Map.of("type", "string", "title", "Peers", "enum",
                List.of(READ_FIRST, NO_PEERS), "default", READ_FIRST)));
        form.put("required", List.of("choice"));
        final ElicitResult answer = context.formTitled("Peer comparison").userQuestions()
                .ask(ToolName.COMPARE_ACTIVITY.id(),
                UserQuestions.formCallId(request.id(),
                PEERS_FORM), active + " people were active in " + source.source().name() + ". Finding the "
                             + "person's peers reads one event of each for their group, at most " + MAX_PEOPLE
                             + " a call.", form);
        McpElicitations.unlessSentInstead(answer, "Read the peers' groups?", ToolName.COMPARE_ACTIVITY.id(), "");
        final boolean read = answer.action() == ElicitResult.Action.ACCEPT
                             && READ_FIRST.equals(String.valueOf(NullSafe.map(answer.content()).get("choice")));
        notes.add(read
                ? source.source().name() + ": the groups of the first " + cap + " of " + active + " active people "
                  + "were read, as the user chose: the peer group may be missing members."
                : "Compared without peers, as the user chose.");
        return read;
    }

    // --------------------------------------------------------------------------------
    // Arguments

    // The periods as given, else by default the window's days before window_to and the baseline's before it.
    private Periods periods(final ToolCall request,
                            final ToolTimeZone zone,
                            final long now,
                            final int windowDays,
                            final int baselineDays) {
        final LocalDate windowTo = endDate(stringArg(request, WINDOW_TO_ARG), zone, now, null);
        final LocalDate windowFrom = startDate(stringArg(request, WINDOW_FROM_ARG), zone, now,
                windowTo.minusDays(windowDays));
        final String baselineToArg = stringArg(request, BASELINE_TO_ARG);
        LocalDate baselineTo = endDate(baselineToArg, zone, now, windowFrom);
        final List<String> notes = new ArrayList<>();
        if (isDate(baselineToArg) && baselineTo.equals(windowFrom.plusDays(1))) {
            // The window's own first day given as the baseline's end: read as the end the window starts at.
            baselineTo = windowFrom;
            notes.add("baseline_to " + baselineToArg.strip() + " is the window's first day, so the baseline ends "
                      + "the day before.");
        }
        final LocalDate baselineFrom = startDate(stringArg(request, BASELINE_FROM_ARG), zone, now,
                baselineTo.minusDays(baselineDays));
        if (!windowFrom.isBefore(windowTo)) {
            throw new WorkspaceException("The window must start before it ends (" + windowFrom + " to " + windowTo
                                         + ").");
        }
        if (!baselineFrom.isBefore(baselineTo)) {
            throw new WorkspaceException("The baseline must start before it ends (" + baselineFrom + " to "
                                         + baselineTo + ").");
        }
        if (baselineTo.isAfter(windowFrom)) {
            throw new WorkspaceException("The baseline must end by the window's start (" + baselineTo + " is after "
                                         + windowFrom + ").");
        }
        if (baselineFrom.plusDays(MAX_DAYS).isBefore(windowTo)) {
            throw new WorkspaceException("The baseline and window together may be at most " + MAX_DAYS + " days.");
        }
        return new Periods(baselineFrom, baselineTo, windowFrom, windowTo, notes);
    }

    /// A start: a date as given, or the day a time falls on in the zone.
    ///
    /// @param value  The argument, or null.
    /// @param zone   The person's zone.
    /// @param now    What now is.
    /// @param other  The default.
    /// @return The day.
    static LocalDate startDate(final String value, final ToolTimeZone zone, final long now, final LocalDate other) {
        if (NullSafe.isBlankString(value)) {
            return other;
        }
        return ZonedDateTime.ofInstant(instant(value, zone, now), zone.zone()).toLocalDate();
    }

    /// An exclusive end: the day after a date given alone (the date is included, to its end), or the day after the
    /// one a time falls in (its own day if at midnight: a time is the exclusive end).
    ///
    /// @param value The argument, or null.
    /// @param zone  The person's zone.
    /// @param now   What now is.
    /// @param other The default, or null for the day after today.
    /// @return The day after the last included.
    static LocalDate endDate(final String value, final ToolTimeZone zone, final long now, final LocalDate other) {
        if (NullSafe.isBlankString(value)) {
            return other != null
                    ? other
                    : ZonedDateTime.ofInstant(Instant.ofEpochMilli(now), zone.zone()).toLocalDate().plusDays(1);
        }
        if (isDate(value)) {
            return LocalDate.parse(value.strip()).plusDays(1);
        }
        final ZonedDateTime time = ZonedDateTime.ofInstant(instant(value, zone, now), zone.zone());
        return time.toLocalTime().toSecondOfDay() == 0
                ? time.toLocalDate()
                : time.toLocalDate().plusDays(1);
    }

    /// A period's bound given as a date alone (yyyy-MM-dd), a whole day in the zone: a start is the day's start; an
    /// end includes the date to its end, so is the next day's start (`2026-06-01` to `2026-06-30` is all of June).
    /// compare_activity's dates, and activity_timeline's alike.
    ///
    /// @param value The argument as given, or null.
    /// @param zone  The zone the day is in.
    /// @param end   True for the period's end.
    /// @return The bound, or empty where the value isn't a date alone.
    public static Optional<Instant> dateBound(final String value, final ToolTimeZone zone, final boolean end) {
        if (!isDate(value)) {
            return Optional.empty();
        }
        final LocalDate date = LocalDate.parse(value.strip());
        return Optional.of((end
                ? date.plusDays(1)
                : date).atStartOfDay(zone.zone()).toInstant());
    }

    // True for a date given alone (yyyy-MM-dd).
    private static boolean isDate(final String value) {
        return value != null && DATE.matcher(value.strip()).matches();
    }

    private static Instant instant(final String value, final ToolTimeZone zone, final long now) {
        final String trimmed = value.strip();
        final Optional<Instant> date = dateBound(trimmed, zone, false);
        if (date.isPresent()) {
            return date.get();
        }
        final String time = StroomQlDatePoints.timeInZone(trimmed, zone, now);
        try {
            return OffsetDateTime.parse(time).toInstant();
        } catch (final DateTimeParseException e) {
            try {
                return Instant.parse(time);
            } catch (final DateTimeParseException e2) {
                throw new WorkspaceException("The time '" + value + "' can't be read: give a date (yyyy-MM-dd), an "
                                             + "ISO 8601 time or a date expression such as now()-30d.");
            }
        }
    }

    /// @param value The unit as given, or null.
    /// @return It; a week by default.
    static Unit unit(final String value) {
        if (NullSafe.isBlankString(value)) {
            return Unit.WEEK;
        }
        try {
            return Unit.valueOf(value.strip().toUpperCase(Locale.ROOT));
        } catch (final IllegalArgumentException e) {
            throw new WorkspaceException("unit must be day, week or month, not '" + value + "'.");
        }
    }

    /// @param values The leave as given, each a date or `from..to`.
    /// @return Each range, `{from, to}` with to inclusive.
    static List<LocalDate[]> leave(final List<String> values) {
        final List<LocalDate[]> ranges = new ArrayList<>();
        for (final String value : NullSafe.list(values)) {
            final Matcher matcher = RANGE.matcher(NullSafe.string(value));
            if (!matcher.matches()) {
                throw new WorkspaceException("Leave '" + value + "' can't be read: give yyyy-MM-dd..yyyy-MM-dd or a "
                                             + "date.");
            }
            final LocalDate start = LocalDate.parse(matcher.group(1));
            final LocalDate end = matcher.group(2) == null
                    ? start
                    : LocalDate.parse(matcher.group(2));
            if (end.isBefore(start)) {
                throw new WorkspaceException("Leave '" + value + "' ends before it starts.");
            }
            ranges.add(new LocalDate[]{start, end});
        }
        return ranges;
    }

    /// @param values The approved exceptions as given, each `from..to: reason` (or a date and a reason).
    /// @return Each.
    static List<ActivityScoring.Excepted> exceptions(final List<String> values) {
        final List<ActivityScoring.Excepted> exceptions = new ArrayList<>();
        for (final String value : NullSafe.list(values)) {
            final String text = NullSafe.string(value);
            final int colon = text.indexOf(':');
            final String reason = colon < 0
                    ? ""
                    : text.substring(colon + 1).strip();
            final Matcher matcher = RANGE.matcher(colon < 0
                    ? text
                    : text.substring(0, colon));
            if (!matcher.matches() || reason.isEmpty()) {
                throw new WorkspaceException("Exception '" + value + "' can't be read: give yyyy-MM-dd..yyyy-MM-dd: "
                                             + "the reason.");
            }
            final LocalDate start = LocalDate.parse(matcher.group(1));
            final LocalDate end = matcher.group(2) == null
                    ? start
                    : LocalDate.parse(matcher.group(2));
            exceptions.add(new ActivityScoring.Excepted(start, end, reason));
        }
        return exceptions;
    }

    /// @param value The element as given, or null.
    /// @return It, if it is one peers may be grouped by; Organisation by default.
    static String peerElement(final String value) {
        if (NullSafe.isBlankString(value)) {
            return PeerGroups.DEFAULT_ELEMENT;
        }
        for (final String element : PeerGroups.ELEMENTS) {
            if (element.equalsIgnoreCase(value.strip())) {
                return element;
            }
        }
        throw new WorkspaceException("Peers are grouped only by where people work: " + String.join(", ",
                PeerGroups.ELEMENTS.stream().sorted().toList()) + " (never by a personal characteristic such as "
                                     + "Nationality).");
    }

    // A true/false argument, or null where it wasn't given.
    private Boolean optionalBooleanArg(final ToolCall request, final String name) {
        return NullSafe.isBlankString(stringArg(request, name))
                ? null
                : booleanArg(request, name, false);
    }

    private static List<String> optionalList(final String value) {
        return NullSafe.isBlankString(value)
                ? List.of()
                : List.of(value.strip());
    }

    /// @param value A person id or logon ids.
    /// @return It as a workspace folder's name.
    static String safe(final String value) {
        final String safe = UNSAFE.matcher(NullSafe.string(value)).replaceAll("_");
        final String trimmed = safe.replaceAll("^[._-]+", "");
        final String name = trimmed.isEmpty()
                ? "person"
                : trimmed;
        return name.length() > 100
                ? name.substring(0, 100)
                : name;
    }


    // --------------------------------------------------------------------------------


    /// The days compared.
    ///
    /// @param baselineFrom The baseline's first day.
    /// @param baselineTo   The day after its last.
    /// @param windowFrom   The window's first day.
    /// @param windowTo     The day after its last.
    /// @param notes        What the result says of how the periods were read.
    record Periods(LocalDate baselineFrom,
                   LocalDate baselineTo,
                   LocalDate windowFrom,
                   LocalDate windowTo,
                   List<String> notes) {

        /// Copies the list.
        Periods {
            notes = NullSafe.list(notes).stream().toList();
        }

        /// @return The periods in words.
        String describe() {
            return "the window " + windowFrom + " to " + windowTo.minusDays(1) + " against the baseline "
                   + baselineFrom + " to " + baselineTo.minusDays(1);
        }

        /// @param zone The zone the days are in.
        /// @return The zone as said of the days, with its offsets from the baseline's start to the window's end
        /// ([ToolTimeZone#label(long, long)]), not today's.
        String zoneLabel(final ToolTimeZone zone) {
            return zone.label(baselineFrom.atStartOfDay(zone.zone()).toInstant().toEpochMilli(),
                    windowTo.atStartOfDay(zone.zone()).toInstant().toEpochMilli() - 1);
        }
    }


    // --------------------------------------------------------------------------------


    /// One source planned.
    ///
    /// @param doc         Its index.
    /// @param source      It, for the aggregates; null if left out.
    /// @param scope       Whose events: the field and values; null if left out.
    /// @param fields      The sum and breadth fields; null if left out.
    /// @param label       Whose events, as the result says it.
    /// @param hasEventIds   True if it has StreamId and EventId fields.
    /// @param leftOut       Why it can't be read, or null.
    /// @param categoryField The index's category field, or null.
    /// @param accessField   The field of the resources people reach, or null.
    /// @param countryField  The country field, or null.
    /// @param pointField    The geo point field (Elastic only), or null.
    /// @param targeted      What was done to the person, how it is read (`include_targets`); null if not asked.
    /// @param categories    True if its events are counted by category.
    /// @param location      True if its countries are looked at.
    /// @param defaults      What was on by default, and why, as the notes say it; and the `## Fields` line to offer
    ///                      where its user (or person) field was found by a guess (a convention or the
    ///                      documentation).
    /// @param feedBy        The field its feeds are told apart by (a feed field, or StreamId), or null.
    /// @param rareField     A population screen's rare field, where the index has it; else null.
    /// @param keywordFields A population screen's keyword fields, to offer for rare values.
    /// @param allFields     A population screen's index's fields (for the field that groups hostnames).
    record Planned(DocRef doc,
                   Source source,
                   Scope scope,
                   Fields fields,
                   String label,
                   boolean hasEventIds,
                   String leftOut,
                   String categoryField,
                   String accessField,
                   String countryField,
                   String pointField,
                   Targeted targeted,
                   boolean categories,
                   boolean location,
                   List<String> defaults,
                   String feedBy,
                   String rareField,
                   List<String> keywordFields,
                   List<String> allFields) {

        /// Copies the lists.
        Planned {
            defaults = NullSafe.list(defaults).stream().toList();
            keywordFields = NullSafe.list(keywordFields).stream().toList();
            allFields = NullSafe.list(allFields).stream().toList();
        }

        /// One person's source, with nothing of a screen's.
        ///
        /// @param doc           Its index.
        /// @param source        It, for the aggregates; null if left out.
        /// @param scope         Whose events; null if left out.
        /// @param fields        The sum and breadth fields; null if left out.
        /// @param label         Whose events, as the result says it.
        /// @param hasEventIds   True if it has StreamId and EventId fields.
        /// @param leftOut       Why it can't be read, or null.
        /// @param categoryField The index's category field, or null.
        /// @param accessField   The field of the resources people reach, or null.
        /// @param countryField  The country field, or null.
        /// @param pointField    The geo point field (Elastic only), or null.
        /// @param targeted      What was done to the person, how it is read; null if not asked.
        /// @param categories    True if its events are counted by category.
        /// @param location      True if its countries are looked at.
        /// @param defaults      What was on by default, and why.
        /// @param feedBy        The field its feeds are told apart by, or null.
        Planned(final DocRef doc,
                final Source source,
                final Scope scope,
                final Fields fields,
                final String label,
                final boolean hasEventIds,
                final String leftOut,
                final String categoryField,
                final String accessField,
                final String countryField,
                final String pointField,
                final Targeted targeted,
                final boolean categories,
                final boolean location,
                final List<String> defaults,
                final String feedBy) {
            this(doc, source, scope, fields, label, hasEventIds, leftOut, categoryField, accessField, countryField,
                    pointField, targeted, categories, location, defaults, feedBy, null, List.of(), List.of());
        }

        /// @param rare     The screen's rare field, if the index has it, else null.
        /// @param keywords The keyword fields that could be screened for rare values.
        /// @param all      Every field of the index.
        /// @return It, for a population screen.
        Planned forScreen(final String rare, final List<String> keywords, final List<String> all) {
            return new Planned(doc, source, scope, fields, label, hasEventIds, leftOut, categoryField, accessField,
                    countryField, pointField, targeted, categories, location, defaults, feedBy, rare, keywords, all);
        }

        /// @param other Whose events, in place of its own.
        /// @return It, reading those events.
        Planned withScope(final Scope other) {
            return new Planned(doc, source, other, fields, label, hasEventIds, leftOut, categoryField, accessField,
                    countryField, pointField, targeted, categories, location, defaults, feedBy, rareField,
                    keywordFields, allFields);
        }

        /// @param doc The index.
        /// @param why Why it can't be read.
        /// @return It, left out.
        static Planned leftOut(final DocRef doc, final String why) {
            return new Planned(doc, null, null, null, null, false, why, null, null, null, null, null, false, false,
                    List.of(), null);
        }

        /// @return True if it can be read.
        boolean usable() {
            return leftOut == null;
        }
    }


    // --------------------------------------------------------------------------------


    /// How what was done to the person is read in one index.
    ///
    /// @param scope     The target field and values, the actor's own acts left out; null if it can't be read.
    /// @param typeField The field holding the type (the Action, else the element or event code), or null.
    /// @param actorField The field holding who acted (their logon id, else person id), or null.
    /// @param sameKind  True if the target and actor fields hold the same kind of id (both person ids or both
    ///                  logon ids), so everyone's own acts on themselves can be left out of the source-wide check.
    /// @param label     How the target field was found, as the result says it.
    /// @param leftOut   Why it can't be read, or null.
    record Targeted(ActivityProfiles.TargetScope scope,
                    String typeField,
                    String actorField,
                    boolean sameKind,
                    String label,
                    String leftOut) {

        /// @return True if it can be read.
        boolean usable() {
            return leftOut == null;
        }
    }

    // --------------------------------------------------------------------------------


    /// One condition of a population screen's `where`.
    ///
    /// @param field  The index field.
    /// @param values The values it may hold (one for EQUALS).
    record Condition(String field, List<String> values) {

        /// Copies the values.
        Condition {
            values = List.copyOf(values);
        }

        /// @return It in words, `field = value` or `field in (a, b)`.
        String text() {
            return values.size() == 1
                    ? field + " = " + values.getFirst()
                    : field + " in (" + String.join(", ", values) + ")";
        }
    }


    // --------------------------------------------------------------------------------


    /// A population screen's leave and approved exceptions: each may start with the person it is of
    /// (`P10001 2026-05-11..2026-05-15: reason`); without one it is everyone's (e.g. a site's shutdown).
    ///
    /// @param leave        Everyone's leave.
    /// @param exceptions   Everyone's exceptions.
    /// @param leaveOf      Each person's own leave.
    /// @param exceptionsOf Each person's own exceptions.
    record PersonDates(List<LocalDate[]> leave,
                       List<ActivityScoring.Excepted> exceptions,
                       Map<String, List<LocalDate[]>> leaveOf,
                       Map<String, List<ActivityScoring.Excepted>> exceptionsOf) {

        /// Reads them.
        ///
        /// @param leave      The leave as given.
        /// @param exceptions The exceptions as given.
        /// @return Them.
        static PersonDates read(final List<String> leave, final List<String> exceptions) {
            final List<String> everyonesLeave = new ArrayList<>();
            final Map<String, List<String>> ownLeave = new LinkedHashMap<>();
            split(leave, everyonesLeave, ownLeave);
            final List<String> everyonesExceptions = new ArrayList<>();
            final Map<String, List<String>> ownExceptions = new LinkedHashMap<>();
            split(exceptions, everyonesExceptions, ownExceptions);
            final Map<String, List<LocalDate[]>> leaveOf = new LinkedHashMap<>();
            ownLeave.forEach((who, values) -> leaveOf.put(who, CompareActivityTool.leave(values)));
            final Map<String, List<ActivityScoring.Excepted>> exceptionsOf = new LinkedHashMap<>();
            ownExceptions.forEach((who, values) -> exceptionsOf.put(who, CompareActivityTool.exceptions(values)));
            return new PersonDates(CompareActivityTool.leave(everyonesLeave),
                    CompareActivityTool.exceptions(everyonesExceptions), leaveOf, exceptionsOf);
        }

        // Each value to everyone's, or to its person's where it starts with one.
        private static void split(final List<String> values,
                                  final List<String> everyones,
                                  final Map<String, List<String>> own) {
            for (final String value : NullSafe.list(values)) {
                final Matcher matcher = PERSON_DATES.matcher(NullSafe.string(value));
                if (matcher.matches() && !DATE.matcher(matcher.group(1)).lookingAt()) {
                    own.computeIfAbsent(matcher.group(1), k -> new ArrayList<>()).add(matcher.group(2));
                } else {
                    everyones.add(value);
                }
            }
        }

        /// @param person  A person.
        /// @param periods The periods.
        /// @param unit    The unit.
        /// @param zone    The zone.
        /// @return What their scoring is under: everyone's leave and exceptions and their own.
        Spec spec(final String person, final Periods periods, final Unit unit, final ZoneId zone) {
            final List<LocalDate[]> theirLeave = new ArrayList<>(leave);
            theirLeave.addAll(leaveOf.getOrDefault(person, List.of()));
            final List<ActivityScoring.Excepted> theirExceptions = new ArrayList<>(exceptions);
            theirExceptions.addAll(exceptionsOf.getOrDefault(person, List.of()));
            return new Spec(periods.baselineFrom(), periods.baselineTo(), periods.windowFrom(), periods.windowTo(),
                    unit, theirLeave, zone, theirExceptions);
        }
    }


    // --------------------------------------------------------------------------------


    /// The period the default sources are checked for documents in, and the notes to say any that couldn't be.
    ///
    /// @param from        The period's start.
    /// @param to          The period's end.
    /// @param notes       The result's notes, added to.
    /// @param attached    The table or dashboard attached to the chat, where the call names no sources.
    /// @param tablePeriod True if the attached table's time range is the window, as its query is to be read.
    record Sources(Instant from, Instant to, List<String> notes, Attached attached, boolean tablePeriod) {

    }


    // --------------------------------------------------------------------------------


    /// The sources to read.
    ///
    /// @param docs  The indexes given, else the defaults.
    /// @param empty Those of the defaults holding no documents in the period, and those whose indices another reads,
    ///              each with why, to be left out.
    record Defaults(List<DocRef> docs, Map<DocRef, String> empty, SourceFilters filters) {

    }


    // --------------------------------------------------------------------------------


    /// How far a population screen has got, for what its result says if it is stopped part way: it never offers a
    /// ranking of some of the people as the screen's.
    private static final class ScreenStop {

        // The most people a count gives exactly (Elasticsearch's cardinality is exact to a few thousand).
        private static final long EXACT_COUNT = 3_000;

        private Phase phase = Phase.PLANNING;
        private String folder;
        private String source;
        private int sourceAt;
        private int sources;
        private long people;
        private int scored;
        private int scoredBefore;

        // The people are being counted, before anything else is read.
        private void counting() {
            phase = Phase.COUNTING;
        }

        // The aggregates of everyone (the population's volume, the feeds, the rare values) are being read.
        private void reading(final String folder) {
            this.folder = folder;
            phase = Phase.READING;
        }

        // A source's people are being read in pages and scored as their rows arrive.
        private void scoring(final String source, final int sourceAt, final int sources, final long people) {
            scoredBefore += scored;
            this.source = source;
            this.sourceAt = sourceAt;
            this.sources = sources;
            this.people = people;
            this.scored = 0;
            phase = Phase.SCORING;
        }

        // One more of the source's people scored.
        private void scored() {
            scored++;
        }

        // The source's people scored so far.
        private int scoredSoFar() {
            return scored;
        }

        // Everyone is scored; the rare values' holders are read and the people ranked.
        private void ranking() {
            scoredBefore += scored;
            scored = 0;
            phase = Phase.RANKING;
        }

        // The stop, said as how far the screen got.
        private ToolStoppedException stopped(final TaskTerminatedException e) {
            if (e instanceof final ToolStoppedException stopped) {
                return stopped;
            }
            return new ToolStoppedException(detail());
        }

        private String detail() {
            final String kept = "The pages already read are kept (" + folder + PAGES_FOLDER + ", with the "
                                + "aggregates of everyone in " + folder + CACHE_FILE + "), so a re-run resumes "
                                + "from them.";
            // A count of the people is exact to a few thousand, approximate past it.
            final String of = people < 0
                    ? ""
                    : people <= EXACT_COUNT
                            ? " of " + people
                            : " of about " + people;
            return switch (phase) {
                case PLANNING -> "The population screen stopped before it read anything: no one was scored or "
                                 + "ranked.";
                case COUNTING -> "The population screen stopped while it counted the people: nothing was read, "
                                 + "and no one was scored or ranked.";
                case READING -> "The population screen stopped while its aggregates were read: no one was scored "
                                + "or ranked.";
                case SCORING -> "The population screen stopped after scoring " + scored + of + " people in "
                                + source + (sources > 1
                        ? " (source " + (sourceAt + 1) + " of " + sources + ")"
                        : "") + ", as their pages were read: nothing was ranked, as a ranking of some of the people "
                                + "isn't the screen's. " + kept;
                case RANKING -> "The population screen stopped after scoring everyone (" + scoredBefore
                                + " people in all), while it read the rare values' holders and ranked them: nothing "
                                + "was ranked. " + kept;
            };
        }


        // --------------------------------------------------------------------------------


        // Where a screen has got to.
        private enum Phase {
            PLANNING,
            COUNTING,
            READING,
            SCORING,
            RANKING
        }
    }


    // --------------------------------------------------------------------------------


    // An attached table passed over once its time range had been taken as the window: the comparison is made again
    // with what is attached instead (nothing, saying why) and the usual window.
    private static final class TablePassedOver extends RuntimeException {

        private final transient Attached instead;

        private TablePassedOver(final Attached instead) {
            super(instead.problem(), null, false, false);
            this.instead = instead;
        }

        private Attached instead() {
            return instead;
        }
    }
}
