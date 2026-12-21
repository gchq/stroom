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

package stroom.ai.impl.tools.timeline;

import stroom.ai.api.ElasticDocumentPages;
import stroom.ai.api.ElasticEql;
import stroom.ai.api.ElasticEsql;
import stroom.ai.api.ElasticIndexResolver;
import stroom.ai.api.ElasticKeyStreams;
import stroom.ai.api.ElasticKeyStreams.Refusal;
import stroom.ai.api.ElasticKeyStreams.Transform;
import stroom.ai.impl.AiAuditLog;
import stroom.ai.impl.AiWorkspaceConfig;
import stroom.ai.impl.McpElicitations;
import stroom.ai.impl.tools.AbstractWorkspaceTool;
import stroom.ai.impl.tools.ModelSideCalls;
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
import stroom.ai.impl.tools.ToolTables;
import stroom.ai.impl.tools.UserQuestions;
import stroom.ai.impl.tools.accounts.AccountLinking;
import stroom.ai.impl.tools.accounts.IdentitySources;
import stroom.ai.impl.tools.catalogue.TimelinePeriod;
import stroom.ai.impl.tools.catalogue.TimelineRole;
import stroom.ai.impl.tools.catalogue.TimelineRoles;
import stroom.ai.impl.tools.compare.CompareActivityTool;
import stroom.ai.impl.tools.documents.DocumentAccess;
import stroom.ai.impl.tools.instructions.AccountRules;
import stroom.ai.impl.tools.instructions.AgentInstructions;
import stroom.ai.impl.tools.instructions.CharacterisePolicy;
import stroom.ai.impl.tools.instructions.IdentityLine;
import stroom.ai.impl.tools.instructions.InstructionRules;
import stroom.ai.impl.tools.instructions.InstructionRules.TypeRoleRule;
import stroom.ai.impl.tools.query.AttachedSources;
import stroom.ai.impl.tools.query.DataSourceAccess;
import stroom.ai.impl.tools.query.DataSourceDocumentation;
import stroom.ai.impl.tools.query.EsqlQueryTool;
import stroom.ai.impl.tools.query.IndexDataCheck;
import stroom.ai.impl.tools.query.ObjectArrays;
import stroom.ai.impl.tools.query.OverlappingIndexes;
import stroom.ai.impl.tools.query.SourceFilters;
import stroom.ai.impl.tools.query.StroomQlDatePoints;
import stroom.ai.impl.tools.sequence.EqlQueryWriter.Filter;
import stroom.ai.impl.tools.sequence.EqlSequenceResults;
import stroom.ai.impl.tools.sequence.JoinBudget;
import stroom.ai.impl.tools.sequence.JoinKeys;
import stroom.ai.impl.tools.sequence.SequenceQueryTool;
import stroom.ai.impl.tools.sequence.SequenceSteps;
import stroom.ai.impl.tools.sequence.StreamFilters;
import stroom.ai.impl.tools.skills.SkillCatalogue;
import stroom.ai.impl.tools.skills.SkillCatalogue.Listed;
import stroom.ai.impl.tools.skills.SkillDoc;
import stroom.ai.impl.tools.streams.IndexingTrace;
import stroom.ai.impl.tools.streams.StreamProvenance;
import stroom.ai.impl.tools.streams.StreamProvenance.PipelineFacts;
import stroom.ai.impl.tools.streams.StreamProvenance.Provenance;
import stroom.ai.impl.tools.time.ToolTimeZone;
import stroom.ai.impl.tools.time.UserTimeZones;
import stroom.ai.impl.tools.timeline.ActivityCharacterisation.Characterised;
import stroom.ai.impl.tools.timeline.EventChains.Entry;
import stroom.ai.impl.tools.timeline.EventCodes.CodeRole;
import stroom.ai.impl.tools.timeline.EventXmlClassifier.Classified;
import stroom.ai.impl.tools.timeline.KeySpans.KeyRule;
import stroom.ai.impl.tools.timeline.PairInference.Candidate;
import stroom.ai.impl.tools.timeline.PairInference.Inferred;
import stroom.ai.impl.tools.timeline.PairInference.Typed;
import stroom.ai.impl.tools.timeline.PairRule.Origin;
import stroom.ai.impl.tools.timeline.PersonScope.Scope;
import stroom.ai.impl.tools.timeline.StreamFields.Indexed;
import stroom.ai.impl.tools.timeline.TimelineClassification.Fields;
import stroom.ai.impl.tools.timeline.TimelineClassification.RoleOverride;
import stroom.ai.impl.tools.timeline.TimelineFields.Found;
import stroom.ai.impl.tools.timeline.TimelineLearning.CreateIn;
import stroom.ai.impl.tools.timeline.TimelineLearning.Learned;
import stroom.ai.impl.tools.timeline.TimelineLearning.NamedCandidate;
import stroom.ai.impl.tools.timeline.TimelineLearning.SkillInUse;
import stroom.ai.impl.tools.timeline.TimelineReader.Read;
import stroom.ai.impl.tools.timeline.TimelineReader.RoleRead;
import stroom.ai.impl.tools.timeline.TimelineReader.Source;
import stroom.ai.impl.tools.timeline.TimelineReader.Varied;
import stroom.ai.impl.tools.timeline.TimelineReading.XmlPaths;
import stroom.ai.impl.tools.timeline.TimelineRun.EventRange;
import stroom.ai.impl.tools.timeline.TimelineRun.EventsXml;
import stroom.ai.impl.tools.timeline.TimelineRun.Period;
import stroom.ai.impl.tools.timeline.TimelineRun.SourceNote;
import stroom.ai.impl.tools.timeline.TimelineRun.View;
import stroom.ai.impl.tools.timeline.TimelineRun.XmlRead;
import stroom.ai.impl.tools.timeline.TimelineSessions.Event;
import stroom.ai.impl.tools.timeline.TimelineSessions.Options;
import stroom.ai.impl.tools.timeline.TimelineSessions.Role;
import stroom.ai.impl.tools.timeline.TimelineSessions.Timeline;
import stroom.ai.impl.tools.timeline.TimelineSpans.Built;
import stroom.ai.impl.tools.timeline.TimelineTables.Files;
import stroom.ai.impl.tools.workspace.GanttChartTool;
import stroom.ai.impl.workspace.ChatWorkspace;
import stroom.ai.impl.workspace.SessionWorkspace;
import stroom.ai.impl.workspace.WorkspaceException;
import stroom.ai.impl.workspace.WorkspacePath;
import stroom.ai.shared.AiToolCategory;
import stroom.docref.DocRef;
import stroom.documentation.shared.DocumentationDoc;
import stroom.explorer.shared.ExplorerConstants;
import stroom.query.api.ExpressionItem;
import stroom.query.api.ExpressionOperator;
import stroom.query.api.ExpressionOperator.Op;
import stroom.query.api.ExpressionTerm;
import stroom.query.api.ExpressionTerm.Condition;
import stroom.query.api.TimeRange;
import stroom.query.api.datasource.FieldType;
import stroom.query.api.datasource.QueryField;
import stroom.query.common.v2.DateExpressionParser;
import stroom.query.impl.QueryService;
import stroom.search.elastic.shared.ElasticIndexDoc;
import stroom.search.elastic.shared.ElasticNativeTypes;
import stroom.security.shared.DocumentPermission;
import stroom.task.api.TaskTerminatedException;
import stroom.util.json.JsonUtil;
import stroom.util.logging.LambdaLogger;
import stroom.util.logging.LambdaLoggerFactory;
import stroom.util.logging.LogUtil;
import stroom.util.shared.NullSafe;
import stroom.util.shared.PermissionException;
import stroom.util.time.StroomDuration;

import io.modelcontextprotocol.spec.McpSchema.ElicitResult;
import jakarta.inject.Inject;
import jakarta.inject.Provider;

import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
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
import java.util.TreeMap;
import java.util.function.BiFunction;
import java.util.function.Function;
import java.util.function.IntConsumer;
import java.util.stream.Stream;

/// `activity_timeline`: one user's (or entity's) activity over a period from any sources, worked out in code
/// ([TimelineSessions], [TimelineSpans]), never by the model. Four tiers: themes, what the user was working on
/// ([ActivityCharacterisation]); the tasks in them, thematic groups and runs ([ThematicSpans]); the activities, the
/// finest spans, each with a start and end (focus sessions of an application on a host where a source records window
/// focus; pairs, from a start to its end, such as a process's start and end; and activity periods, the actions in
/// neither, close in time); and the events, one per Events XML document. Three views of them (levels, spans, both),
/// each a table `gantt_chart` draws as it is.
///
/// - **Sources**: given by the call (or a skill); else asked in a chat's form ([TimelineSourceChoice]), once a chat
///   per person, the answer reused for their later calls ([TimelineSourceAnswers]); over MCP, every Elastic Index
///   the user can use. A source with roles is read by them, as before (the override, e.g. for a
///   source of window focus); one without has its events classified: from their Events XML, read by StreamId and
///   EventId ([TimelineEventXml], [EventXmlClassifier]; for an event code nothing settles, a few of its events'
///   XML read first, so the cap reaches every code, the code classified once from them and applied to all its
///   events, the rest of its events' XML read within the cap only for the keys it holds), else the index's element
///   field, else the source's own event codes classified once ([EventCodes]) ([TimelineClassification]). The user
///   and the time come from the index.
/// - **The user field** of each index ([TimelineFields]): the call's (or skill's), the AGENTS doc's `## Fields`, a
///   field convention's, the index's documentation, else asked.
/// - **Pairs** ([PairRule]): the skill's Event chains, the call's, the schema's, and those inferred from the user's
///   own events ([PairInference]); borderline ones listed, not used.
/// - **Learning** ([TimelineLearning]): what was inferred, or corrected by the call, is offered for the timeline
///   skill's Event chains, where the user may change it.
///
/// The events are read with the streaming join's machinery ([TimelineReader]: Elastic Indexes, a terms condition
/// for the one user). With `characterise` (or the levels view), the themes: anchors from the spans' graph,
/// loose items classified by the model in side calls ([stroom.ai.impl.tools.ModelSideCalls]), so the chat's model
/// sees only the outcome. The analyst's corrections are kept with the investigation, so a re-run keeps them.
public class ActivityTimelineTool extends AbstractWorkspaceTool {

    private static final LambdaLogger LOGGER = LambdaLoggerFactory.getLogger(ActivityTimelineTool.class);

    static final String ENTITY_ARG = "entity";
    static final String SOURCES_ARG = "sources";
    static final String TIME_FROM_ARG = "time_from";
    static final String TIME_TO_ARG = "time_to";
    static final String IDLE_CAP_ARG = "idle_cap";
    static final String CHARACTERISE_ARG = "characterise";
    static final String CORRECTIONS_ARG = "corrections";
    static final String RUN_ANYWAY_ARG = "run_anyway";
    /// The argument naming the model effort where no form can be shown.
    static final String EFFORT_ARG = "effort";
    /// The efforts it takes.
    static final List<String> EFFORTS = List.of("quick", "standard", "thorough");
    static final String USER_FIELD_ARG = "user_field";
    static final String PERSON_ARG = "person";
    static final String LOGON_IDS_ARG = "logon_ids";
    static final String LOGON_FORMS_ARG = PersonScope.LOGON_FORMS_ARG;
    /// The transforms logon_forms may name.
    static final List<String> LOGON_FORMS = PersonScope.LOGON_FORMS;
    /// What a source's note says where its user field was matched through a transform.
    static final String SCRIPTED = PersonScope.SCRIPTED;
    static final String PERSON_FIELD_ARG = "person_field";
    static final String VIEW_ARG = "view";
    static final String LANES_ARG = "lanes";
    /// The form asking before lanes by an Events XML value read each event's XML.
    static final String XML_LANES_FORM = "timeline-xml-lanes";
    /// Its answers.
    static final String XML_LANES_READ = "Read each event's XML";
    static final String XML_LANES_HOST = "Lanes by host instead";
    /// Which events' Events XML is read: as needed (the default) or every event's.
    static final String READ_EVENTS_XML_ARG = "read_events_xml";
    /// Only what the index doesn't map (the default).
    static final String EVENTS_XML_AS_NEEDED = EventsXml.AS_NEEDED.argName();
    /// Every event's, within the cap, each classified from its own.
    static final String EVENTS_XML_EACH = EventsXml.EACH.argName();
    static final String SKILL_ARG = "skill";
    static final String INCLUDE_TARGETS_ARG = "include_targets";
    static final String KEEP_FIELDS_ARG = "keep_fields";
    static final String TARGET_PERSON_FIELD_ARG = "target_person_field";
    static final String TARGET_USER_FIELD_ARG = "target_user_field";
    static final String INDEX_KEY = "index";
    static final String NAME_KEY = "name";
    static final String USER_KEY = "user";
    static final String HOST_KEY = "host";
    static final String PROCESS_KEY = "process";
    static final String TITLE_KEY = "title";
    static final String WINDOW_KEY = "window";
    static final String OBJECT_KEY = "object";
    static final String TEXT_KEY = "text";
    static final String TRANSFORM_KEY = "transform";
    static final String ROLES_KEY = "roles";
    static final String ACTIONS_KEY = "actions";
    static final String KIND_KEY = "kind";
    static final String PAIRS_KEY = "pairs";
    static final String TYPE_ROLES_KEY = "type_roles";
    static final String SPAN_BY_KEY = "span_by";
    static final String ELEMENT_FIELD_KEY = "element_field";
    static final String ACTION_FIELD_KEY = "action_field";
    static final String EVENT_TYPE_FIELD_KEY = "event_type_field";
    static final String START_KEY = "start";
    static final String END_KEY = "end";
    static final String BY_KEY = "by";
    static final String LABEL_KEY = "label";
    static final String WHERE_KEY = SequenceQueryTool.WHERE_KEY;
    static final String ANY_OF_KEY = SequenceQueryTool.ANY_OF_KEY;
    /// The sources argument for every Elastic Index the user can use.
    static final String ALL_SOURCES = "all";
    /// The sources argument to ask the user which (as none does).
    static final String ASK_SOURCES = "ask";
    /// The period when the call gives none.
    static final String DEFAULT_FROM = "now()-7d";
    static final String DEFAULT_TO = "now()";
    // The days of DEFAULT_FROM.
    static final int DEFAULT_DAYS = 7;
    // A day as the result names the person's latest, e.g. 30 Oct 2026.
    private static final DateTimeFormatter LATEST_DAY = DateTimeFormatter.ofPattern("d MMM yyyy", Locale.ENGLISH);
    /// The folder each user's timeline is written to, beside its corrections.
    static final String FOLDER = "/outputs/timelines/";
    static final String SESSIONS_FILE = "sessions.csv";
    static final String SPANS_FILE = "spans.csv";
    static final String ACTIONS_FILE = "actions.csv";
    static final String EVENTS_FILE = "events.csv";
    static final String DAILY_FILE = "daily-activity.csv";
    static final String WINDOWS_FILE = "focus-windows.csv";
    static final String QUALITY_FILE = "data-quality.csv";
    /// The themes' table (level 1).
    static final String THEMES_FILE = "themes.csv";
    /// Each item's theme (level 1), how it was placed.
    static final String THEME_ITEMS_FILE = "theme-items.csv";
    /// The periods' table.
    static final String PERIODS_FILE = "periods.csv";
    /// The levels view's every level: themes, tasks (thematic spans and runs), activities (the finest spans) and
    /// events.
    static final String LEVELS_FILE = "levels.csv";
    /// The tables an older Stroom wrote by other names ([#THEMES_FILE], [#LEVELS_FILE], [#THEME_ITEMS_FILE]), removed
    /// from the folder by a run, so none is read beside the new ones.
    static final List<String> OLD_FILES = List.of("activities.csv", "activity-levels.csv", "activity-items.csv");
    static final String OVERVIEW_FILE = "period-overview.csv";
    static final String CORRECTIONS_FILE = "corrections.json";
    static final String CACHE_FILE = "characterisation-cache.json";
    /// The cache of the tasks' (thematic spans') model answers, in the timeline's folder.
    static final String MERGED_CACHE_FILE = "merged-cache.json";
    /// What an older Stroom called [#MERGED_CACHE_FILE], read where it is absent.
    static final String OLD_MERGED_CACHE_FILE = "themes-cache.json";
    /// The form's key for characterising with the model, asked before the model is called at all.
    static final String BEYOND_FORM = "classify";
    /// The form's title asking how much effort the model is asked for, and its efforts.
    static final String LEVEL_TITLE = "Model effort";
    static final String LEVEL_QUICK = "Quick (code only)";
    static final String LEVEL_STANDARD = "Standard (recommended)";
    static final String LEVEL_THOROUGH = "Thorough (everything)";
    /// The form's key asking how to lay out the spans view's lanes where the default collapses, and its field's.
    static final String LANES_FORM = "timeline-lanes";
    static final String LANES_FIELD = "lanes";
    static final String LANES_TITLE = "Lanes";
    // The most days of findings asked about first.
    private static final int MAX_FINDING_DAYS = 31;
    /// The form's key for the user fields no way found.
    static final String USER_FIELDS_FORM = "timeline-user-fields";
    /// The form's key for the fields a later call in a chat still couldn't map.
    static final String HINTED_FIELDS_FORM = "timeline-hinted-fields";
    // The most of an index's fields shown to the model classifying its codes, for a period's key.
    private static final int KEY_FIELDS_SHOWN = 40;
    static final String LEAVE_OUT = "Leave it out";
    /// The form's key for confirming an index's event codes' classification.
    static final String CODES_FORM = "timeline-event-codes";
    /// The form's key for the noise to leave out.
    static final String NOISE_FORM = "timeline-noise";
    /// The key of the form asking whose the name candidates nothing decided are.
    static final String ACCOUNTS_FORM = "timeline-accounts";
    /// The noise form's field: the patterns to leave out.
    static final String EXCLUDE = "exclude";
    static final String USE_CODES = "Use it";
    static final String DONT_USE_CODES = "Don't use it";
    /// The events of an automatic source probed first: whether the user has any there, and which of its fields
    /// holds the EventDetail element.
    static final int PROBE_EVENTS = 200;
    /// The most fields fetched by the probe.
    static final int PROBE_FIELDS = 100;
    /// The share of an index field's values in the probe that are EventDetail elements, for it to be taken as the
    /// element field.
    static final double ELEMENT_SHARE = 0.9;
    /// The most event codes listed in the confirming form.
    static final int CODES_SHOWN = 15;
    /// The most sources read when every supported index is taken with no form to ask: past it, the calling model
    /// chooses.
    static final int MAX_AUTOMATIC_SOURCES = 10;
    /// The paths read from the Events XML where an index doesn't hold an event's type.
    /// The events of one unsettled event code whose Events XML is read to classify the code: the code is classified
    /// once from them and applied to all its events.
    static final int XML_EVENTS_PER_CODE = 3;
    static final List<String> TYPE_PATHS = List.of("EventDetail/TypeId", "EventDetail/* (the element)",
            "EventDetail/*/Action");
    /// The paths read from the Events XML where an index doesn't hold an event's content.
    static final List<String> CONTENT_PATHS = List.of("EventDetail/*/**/Subject", "EventDetail/*/**/URL",
            "EventDetail/*/**/Path", "EventDetail/*/**/Title", "EventDetail/Process/Command");
    /// What every result says of the events.
    static final String CAVEAT = "The events come straight from Elasticsearch, as sequence_query's do: they may "
                                 + "include events of streams the user can't see or that have been deleted.";
    /// What every result says the spans are.
    static final String DERIVED = "Spans are worked out in code: a focus session on an application starts at a "
                                  + "focus on it and ends at the next focus, an idle start, or the idle cap (marked "
                                  + "uncertain); a pair's span runs from a start to its end; an activity period "
                                  + "holds actions in neither, close in time. Missing events are flagged, never "
                                  + "smoothed over.";
    private static final List<String> ROLE_NAMES = List.of(Role.FOCUS.argName(), Role.OPEN.argName(),
            Role.CLOSE.argName(), Role.IDLE_START.argName(), Role.IDLE_END.argName());
    // The mapping types holding other fields.
    private static final Set<String> CONTAINER_TYPES = Set.of("nested", "object");

    private final Provider<ElasticKeyStreams> keyStreamsProvider;
    private final Provider<ElasticEsql> elasticEsqlProvider;
    private final DataSourceAccess dataSourceAccess;
    private final Provider<QueryService> queryServiceProvider;
    private final AiAuditLog auditLog;
    private final TimelineEventXml eventXml;
    private final TimelineFields timelineFields;
    private final TimelineSourceChoice sourceChoice;
    private final Provider<SkillCatalogue> skillCatalogueProvider;
    private final DocumentAccess documentAccess;
    private final AgentInstructions agentInstructions;
    private final Provider<DataSourceDocumentation> dataSourceDocumentationProvider;
    private final Provider<StreamProvenance> streamProvenanceProvider;
    private final Provider<IndexingTrace> indexingTraceProvider;
    // Reads an identity source; unbound in a test's wiring (none read).
    private IdentitySources identitySources;
    private Provider<ElasticDocumentPages> documentPagesProvider;
    // Resolves each source's index name, to read docs over the same indices once; unbound in a test's wiring.
    private Provider<ElasticIndexResolver> indexResolverProvider;

    /// @param workspace              The chats' workspaces.
    /// @param keyStreamsProvider     Reads each source's events for the entity, in time order.
    /// @param dataSourceAccess       Finds the sources' indexes the user can use.
    /// @param queryServiceProvider   Gives each index's fields and their types.
    /// @param auditLog               Audits what each index was searched for.
    /// @param eventXml               Reads the events' Events XML.
    /// @param timelineFields         Finds each index's user field (and host, element, Action and code fields).
    /// @param sourceChoice           Asks which sources to read, where neither the call nor a skill says.
    /// @param skillCatalogueProvider Finds the skill in use, for its Event chains.
    /// @param documentAccess         Checks the user may change the skill's doc, or create one.
    /// @param agentInstructions      Gives the folder an index is in.
    /// @param elasticEsqlProvider    Finds each source's first and last events where the period has none.
    /// @param dataSourceDocumentationProvider Describes the field the lanes are by, for the charts' lane axis.
    /// @param streamProvenanceProvider Gives the pipeline that produced each stream read, and its translation's
    ///                               catalogue.
    /// @param indexingTraceProvider  Traces each Events stream to the feeding pipeline that indexed it, where the
    ///                               feeding pipelines' plans differ.
    @Inject
    ActivityTimelineTool(final ChatWorkspace workspace,
                         final Provider<ElasticKeyStreams> keyStreamsProvider,
                         final DataSourceAccess dataSourceAccess,
                         final Provider<QueryService> queryServiceProvider,
                         final AiAuditLog auditLog,
                         final TimelineEventXml eventXml,
                         final TimelineFields timelineFields,
                         final TimelineSourceChoice sourceChoice,
                         final Provider<SkillCatalogue> skillCatalogueProvider,
                         final DocumentAccess documentAccess,
                         final AgentInstructions agentInstructions,
                         final Provider<ElasticEsql> elasticEsqlProvider,
                         final Provider<DataSourceDocumentation> dataSourceDocumentationProvider,
                         final Provider<StreamProvenance> streamProvenanceProvider,
                         final Provider<IndexingTrace> indexingTraceProvider) {
        super(ToolName.ACTIVITY_TIMELINE, workspace);
        this.indexingTraceProvider = indexingTraceProvider;
        this.streamProvenanceProvider = streamProvenanceProvider;
        this.dataSourceDocumentationProvider = dataSourceDocumentationProvider;
        this.keyStreamsProvider = keyStreamsProvider;
        this.elasticEsqlProvider = elasticEsqlProvider;
        this.dataSourceAccess = dataSourceAccess;
        this.queryServiceProvider = queryServiceProvider;
        this.auditLog = auditLog;
        this.eventXml = eventXml;
        this.timelineFields = timelineFields;
        this.sourceChoice = sourceChoice;
        this.skillCatalogueProvider = skillCatalogueProvider;
        this.documentAccess = documentAccess;
        this.agentInstructions = agentInstructions;
    }

    /// @param documentPagesProvider Reads the documents of the events whose objects are kept whole.
    @com.google.inject.Inject(optional = true)
    void setDocumentPages(final Provider<ElasticDocumentPages> documentPagesProvider) {
        this.documentPagesProvider = documentPagesProvider;
    }

    /// @param indexResolverProvider Resolves each source's index name to its concrete indices, so a doc whose
    ///                              indices are all within another's is read once.
    @com.google.inject.Inject(optional = true)
    void setIndexResolver(final Provider<ElasticIndexResolver> indexResolverProvider) {
        this.indexResolverProvider = indexResolverProvider;
    }

    /// @param identitySources Reads the identity source a call uses, where one is named.
    @com.google.inject.Inject(optional = true)
    void setIdentitySources(final IdentitySources identitySources) {
        this.identitySources = identitySources;
    }

    @Override
    public ToolPermissions permissions() {
        return ToolPermissions.builder()
                .checksDocuments(DocumentPermission.USE)
                .note("Use on every source's Elastic Index is checked, as for any search, again by Stroom's "
                      + "Elasticsearch module as each is read. The events' Events XML is read as the data viewer "
                      + "reads it (View Data, and the stream store's check on each stream's feed); without View "
                      + "Data the index's fields classify them. Where an index's feeding pipelines' plans differ, "
                      + "each Events stream is traced to the one that indexed it by its processing tasks or the "
                      + "processor filters, read as the processing user only to make that link: only feeding "
                      + "pipelines whose plans the user can view are candidates, and no filter, feed or other "
                      + "pipeline is named. No permission of its own: the tool policies decide "
                      + "who may build a timeline. Recording what was learned in a skill is offered only to a user "
                      + "with Edit on its skills doc (or Create in a folder, for a new one).")
                .build();
    }

    /// Offered to a user who can use an Elastic Index, the only data sources it reads (as the streaming join).
    ///
    /// @return True if the user can use at least one Elastic Index.
    @Override
    public boolean isUsable() {
        return dataSourceAccess.canUseAny(ElasticIndexDoc.TYPE);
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

    // The definition is full, as it is offered only once the model turns on its group (timelines, see
    // BuiltInToolGroups).
    @Override
    public ToolDefinition definition() {
        final ObjectSchema condition = ObjectSchema.builder()
                .description("One condition, as a sequence's steps take it.")
                .addStringProperty("field", "The index's field.")
                .addEnumProperty("condition", SequenceSteps.conditionNames(), "The condition (default "
                                                                                    + "EQUALS).")
                .addStringProperty("value", "BETWEEN: 'from,to'; IN and NOT_IN: values separated by commas; "
                                            + "EQUALS takes * wildcards.")
                .addBooleanProperty(SequenceQueryTool.IGNORE_CASE_KEY, "True to match text whatever its "
                                                                            + "case.")
                .required("field")
                .build();
        final ObjectSchema conditions = ObjectSchema.builder()
                .description("What the role's events look like in this source: conditions all of which hold "
                             + "(where), and of which at least one holds (any_of).")
                .addProperty(WHERE_KEY, ArraySchema.builder().items(condition).description("All hold.").build())
                .addProperty(ANY_OF_KEY, ArraySchema.builder().items(condition).description("One holds.").build())
                .build();
        final ObjectSchema action = ObjectSchema.builder()
                .description("A kind of action and what its events look like.")
                .addStringProperty(KIND_KEY, "The action's label, e.g. 'clipboard copy', 'file copy', 'web "
                                             + "access'.")
                .addProperty(WHERE_KEY, ArraySchema.builder().items(condition).description("All hold.").build())
                .addProperty(ANY_OF_KEY, ArraySchema.builder().items(condition).description("One holds.").build())
                .required(KIND_KEY)
                .build();
        final ObjectSchema roles = ObjectSchema.builder()
                .description("Optional: the source's roles, which override classifying its events (e.g. for "
                             + "focus: attention moved to a window, tab, application or control until the next "
                             + "focus, which the schema has no element for); each given only where the source "
                             + "holds such events.")
                .addProperty(Role.FOCUS.argName(), conditions)
                .addProperty(Role.OPEN.argName(), conditions)
                .addProperty(Role.CLOSE.argName(), conditions)
                .addProperty(Role.IDLE_START.argName(), conditions)
                .addProperty(Role.IDLE_END.argName(), conditions)
                .addProperty(ACTIONS_KEY, ArraySchema.builder().items(action)
                        .description("The kinds of action it holds.").build())
                .build();
        final ObjectSchema pair = ObjectSchema.builder()
                .description("Two event types bounding spans: an end closes the latest open start of the same key.")
                .addStringProperty(START_KEY, "The start's type: a TypeId, or an element and Action, e.g. "
                                              + "Process/Execute.")
                .addStringProperty(END_KEY, "The end's type.")
                .addStringProperty(BY_KEY, "Optional: the key path under the element both hold, e.g. ProcessId "
                                           + "(default the host alone).")
                .addStringProperty(LABEL_KEY, "Optional: the key path whose value labels the span.")
                .required(START_KEY, END_KEY)
                .build();
        final ObjectSchema source = ObjectSchema.builder()
                .description("One source: an Elastic Index, and optionally the fields that hold each thing and its "
                             + "roles.")
                .addStringProperty(INDEX_KEY, "The Elastic Index doc's uuid or name.")
                .addStringProperty(NAME_KEY, "A short name for it in the result (default the index's).")
                .addStringProperty(USER_KEY, "The field holding the user (default: found, see user_field).")
                .addProperty(TRANSFORM_KEY, ArraySchema.builder()
                        .items(new ToolSchema.EnumSchema(null, SequenceQueryTool.TRANSFORMS))
                        .description("Optional: what is done to this source's user field's values and the entity "
                                     + "before they are compared (strip_domain, lowercase), only where the user says "
                                     + "it writes logons with a domain or as an email: slower, a script runs over "
                                     + "every event in the period; a person id or exact logon_ids is better.")
                        .build())
                .addStringProperty(HOST_KEY, "The field holding the host (optional).")
                .addStringProperty(PROCESS_KEY, "The field holding the application (process).")
                .addStringProperty(TITLE_KEY, "The field holding the window title.")
                .addStringProperty(WINDOW_KEY, "The field holding a window's id, pairing its open and close "
                                               + "(default the application).")
                .addStringProperty(OBJECT_KEY, "The field holding what an event touched: a file, a URL, a "
                                               + "subject.")
                .addStringProperty(TEXT_KEY, "The field holding free text (a message, an AI chat prompt), for "
                                             + "characterise.")
                .addStringProperty(ELEMENT_FIELD_KEY, "Optional: the field holding the EventDetail element, for "
                                                      + "events whose Events XML is gone (default: found).")
                .addStringProperty(ACTION_FIELD_KEY, "Optional: the field holding the element's Action.")
                .addStringProperty(EVENT_TYPE_FIELD_KEY, "Optional: the field holding the source's own event code.")
                .addProperty(ROLES_KEY, roles)
                .addProperty(PAIRS_KEY, ArraySchema.builder().items(pair)
                        .description("Optional: the source's own pairs (e.g. one the user confirmed).").build())
                .addProperty(SPAN_BY_KEY, stringArraySchema("Optional: keys (an index field, or a key path such as "
                                                            + "Data[SessionId]) whose values bound spans, from the "
                                                            + "first to the last event sharing one, e.g. "
                                                            + "destination.domain (session ids are found)."))
                .addProperty(TYPE_ROLES_KEY, ObjectSchema.builder()
                        .description("Optional: an object of the user's corrections, each event type to its "
                                     + "role: {\"<type>\": "
                                     + "\"active|idle|focus|open|close|action|ignore\"}, or \"period_start "
                                     + "<kind>\" / \"period_end <kind>\" (a state such as remote_session or "
                                     + "on_site; no activity), which may end \"by <field>, <field>\" (its key "
                                     + "fields; the joins guide).")
                        .build())
                .required(INDEX_KEY)
                .build();
        return ToolDefinition.builder(toolName())
                .description(ToolDescription.builder()
                        .general("Builds one user's (or entity's) activity timeline for a period from any Elastic "
                                 + "Index sources, in code. Four tiers: themes (what the user was working on), "
                                 + "the tasks in them (thematic groups and runs), the activities: the finest "
                                 + "spans, each with a start and end (focus sessions where "
                                 + "a source records where attention moved, e.g. window focus; pairs from a start "
                                 + "to its end, e.g. a process's start and end, the schema's, a skill's, or "
                                 + "inferred from the user's own events; spans bounded by a key, e.g. a session id; "
                                 + "activity periods, the actions in neither close in time, by host or source), and "
                                 + "the events (one per Events XML document). Each source is "
                                 + "read once, each event counted once (by its raw stream and record, so a "
                                 + "reprocessed event or one in two indexes isn't doubled); its fields (user, "
                                 + "host, type, object...) mapped once per index: "
                                 + "user_field and the call's, the AGENTS doc's ## Fields, the feeding pipelines' "
                                 + "index plans (each event its own pipeline's where they differ), the index's "
                                 + "documentation, a convention, else asked (where plans differ and nothing names "
                                 + "the field: each event's stream traced to its indexing pipeline, else its Events "
                                 + "XML at the thing's path, else not read; said per source). Roles by event type: "
                                 + "type_roles or the "
                                 + "skill's, the catalogue of the stream's translation, the AGENTS doc's ## Event "
                                 + "types, the schema's element and Action, else the codes classified (offered as "
                                 + "## Event types lines). Events XML only for what the index doesn't map (an "
                                 + "unsettled code classified once from a few of its events, read first, the rest "
                                 + "read for their keys within the cap), named to add to its plan; the user and "
                                 + "time always the index's. Past the events cap "
                                 + "a day-by-day overview comes instead, to pick days. Omit sources to ask the user "
                                 + "which (over MCP: the AGENTS doc's ## Sources, else the indexes holding the "
                                 + "user's events, at most 10). Data-quality flags for missing events; a "
                                 + "source silent on one host while reporting from others is a finding "
                                 + "(timeline-findings.csv). A partial timeline leads 'Incomplete:'. "
                                 + "include_targets adds what was done to the person, apart from their activity. "
                                 + "themes or tasks redraw the last run's chart for only those, from its saved "
                                 + "tables (no new scan or model calls).")
                        .chatOnly(" Its tables draw as timelines with gantt_chart (dashboards group) as they are; "
                                  + "the result gives the arguments for the view.")
                        .build())
                .parameters(ObjectSchema.builder()
                        .addStringProperty(ENTITY_ARG, "The user (or entity), as the sources hold it, e.g. "
                                                       + "jsmith. Matched exactly: other written forms "
                                                       + "(CORP\\jsmith, jsmith@corp) only by logon_ids or "
                                                       + "logon_forms.")
                        .addStringProperty(PERSON_ARG, "Optional: a person id, read in each index by its person "
                                                       + "field (person_field, AGENTS ## Fields 'person:', ECS "
                                                       + "user.id); an index without one falls back to entity and "
                                                       + "logon_ids. The result says 'by person id' or 'by logon "
                                                       + "id' per source.")
                        .addProperty(LOGON_IDS_ARG, stringArraySchema("Optional: more logon ids of the person (forms "
                                                                      + "differ by source: alex.chen, CORP\\achen, "
                                                                      + "adm-achen), read together, each account "
                                                                      + "counted; close variants are offered, never "
                                                                      + "merged."))
                        .addProperty(LOGON_FORMS_ARG, ArraySchema.builder()
                                .items(new ToolSchema.EnumSchema(null, LOGON_FORMS))
                                .description("Optional: only when the user says logons are written with a domain "
                                             + "(CORP\\jsmith) or as an email in some sources: strip_domain "
                                             + "(both forms), lowercase; applied to the user field of every source "
                                             + "read by logon id. Slower: a script runs over every event in the "
                                             + "period. A person id or exact logon_ids is better.")
                                .build())
                        .addStringProperty(PERSON_FIELD_ARG, "Optional: the field holding the person id (a "
                                                             + "skill's), before the other ways.")
                        .addProperty(SOURCES_ARG, ArraySchema.builder().items(ToolSchema.AnyOfSchema.of(null,
                                        new ToolSchema.StringSchema(ToolDescription.of("An Elastic Index's name "
                                                                                       + "or uuid.")), source))
                                .description(ToolDescription.builder()
                                        .general("Optional: the sources (index names alone will do), \"all\", or "
                                                 + "\"ask\" (as omitted: the user is asked which")
                                        .chatOnly(", an attached table's query or dashboard's sources first, taken "
                                                  + "where none can be")
                                        .general(").")
                                        .build())
                                .build())
                        .addStringProperty(USER_FIELD_ARG, "Optional: the field holding the user in every source "
                                                           + "that has it (a skill's), before the other ways.")
                        .addStringProperty(TIME_FROM_ARG, "The period's start: a date, ISO 8601 or a date "
                                                          + "expression (default " + DEFAULT_FROM + ", or the "
                                                          + DEFAULT_DAYS + " days to the person's latest events "
                                                          + "where those hold none). A date "
                                                          + "alone is a whole day in time_zone: time_from "
                                                          + "2026-11-09 and time_to 2026-11-13 are those five days; "
                                                          + "past 30 days the user is asked, past 90 refused.")
                        .addStringProperty(TIME_TO_ARG, "The period's end (default " + DEFAULT_TO + "); a date "
                                                        + "alone is included.")
                        .addStringProperty(IDLE_CAP_ARG, "How long with no event on a host ends an interval, "
                                                         + "e.g. 30m (default the setting, 30 minutes).")
                        .addEnumProperty(VIEW_ARG, List.of(View.LEVELS.argName(), View.SPANS.argName(),
                                View.BOTH.argName()), "Which to draw: levels (themes, what the user was working "
                                                      + "on, did or discussed, then the tasks in them, e.g. "
                                                      + "runs of messages and commands, and their activities; turns "
                                                      + "characterise on), spans (the finest spans, the "
                                                      + "activities), or both (default levels).")
                        .addStringProperty(LANES_ARG, "Optional: the lanes: combined (one lane, both views); "
                                                      + "levels by day (default), theme or host; spans by host "
                                                      + "(default), source, account, a pair (host+account), an "
                                                      + "indexed field (read in the one scan) or an Events XML path "
                                                      + "below "
                                                      + "Event (each event's XML read, the user asked first). The "
                                                      + "result names the recommended lanes and lane_candidates "
                                                      + "count each choice's values and events covered (keep_fields "
                                                      + "adds fields); where by host is one lane the chat's form "
                                                      + "asks. Offer the recommendation, the user decides.")
                        .addBooleanProperty(INCLUDE_TARGETS_ARG, "True to also list what was done to the person "
                                                                 + "(their target fields: a group granted, a "
                                                                 + "password reset, MFA changed, failed logons "
                                                                 + "against them), in a lane of its own per source "
                                                                 + "and never in their activity (default false).")
                        .addStringProperty(TARGET_PERSON_FIELD_ARG, "Optional: the field holding the person an "
                                                                    + "event was done to (AGENTS ## Fields 'target "
                                                                    + "person:', ECS user.target.id).")
                        .addStringProperty(TARGET_USER_FIELD_ARG, "Optional: the field holding the account an "
                                                                  + "event was done to (AGENTS 'target user:', ECS "
                                                                  + "user.target.name).")
                        .addStringProperty(SKILL_ARG, "Optional: the name of the skill being run, whose Event "
                                                      + "chains are applied and to which what is learned is "
                                                      + "offered.")
                        .addProperty(KEEP_FIELDS_ARG, stringArraySchema("Optional: fields read with each event of "
                                                                        + "every source that has them (at most 10 "
                                                                        + "a source), as columns of events.csv: a "
                                                                        + "measure per span is then a table step "
                                                                        + "(group_by span, sum bytes). Several "
                                                                        + "values are one cell joined with ', ' "
                                                                        + "(table split gives a row a value). An "
                                                                        + "object or "
                                                                        + "array of objects (not a leaf) is written "
                                                                        + "whole to events.jsonl, keyed by StreamId "
                                                                        + "and EventId, for table's explode."))
                        .addProperty(TimelineAccounts.ACCOUNT_LINKS_ARG, ObjectSchema.builder()
                                .description("Optional: the user's word on the person's other accounts, {<account>: "
                                             + "true (theirs) or false (not theirs)}, kept for the chat; only as "
                                             + "the user says.")
                                .build())
                        .addStringProperty(IdentitySources.IDENTITY_ARG, "Optional: an identity source for this "
                                                                         + "call only, as an ## Accounts identity "
                                                                         + "line is written: <type> <name> {<uuid>}, "
                                                                         + "person <field>, accounts <field>; only "
                                                                         + "when the user says (one offered isn't "
                                                                         + "used unasked). Or \"find\", only when "
                                                                         + "the user asks for one, to look for an "
                                                                         + "index holding a person id and accounts "
                                                                         + "to offer (none is looked for "
                                                                         + "otherwise).")
                        .addBooleanProperty(CHARACTERISE_ARG, "True to find what the user was working on: the "
                                                              + "themes the spans make up.")
                        .addProperty(TimelineRedraw.THEMES_ARG, stringArraySchema("Optional: theme labels or ids "
                                                                                  + "of the last run (same "
                                                                                  + "entity, period, sources) to "
                                                                                  + "redraw its chart for."))
                        .addProperty(TimelineRedraw.TASKS_ARG, stringArraySchema("Optional: task labels or ids "
                                                                                 + "(levels.csv level 2), as "
                                                                                 + "themes."))
                        .addProperty(CORRECTIONS_ARG, ArraySchema.builder().items(ObjectSchema.builder()
                                        .description("{move: <span or item id>, to: <theme id, not_work or "
                                                     + "unclear>}, {merge: [<theme id>, ...]} (into the "
                                                     + "first), or {rename: <theme id>, label: <name>}.")
                                        .build())
                                .description("Optional: the analyst's corrections to the themes, kept with "
                                             + "this investigation so a re-run keeps them.")
                                .build())
                        .addEnumProperty(EFFORT_ARG, EFFORTS, "Optional: the model effort the user chose for "
                                                              + "characterising where no form can be shown "
                                                              + "(quick: code only, the default there; standard: "
                                                              + "within the budget of model calls; thorough: "
                                                              + "everything); in a chat's form, its default.")
                        .addBooleanProperty(RUN_ANYWAY_ARG, "True where the user has agreed to lanes by an "
                                                            + "Events XML value where no form can be shown.")
                        .addEnumProperty(READ_EVENTS_XML_ARG, List.of(EVENTS_XML_AS_NEEDED, EVENTS_XML_EACH),
                                "Optional: each to read every event's Events XML (within the cap) and classify "
                                + "each from its own: slower; for sources whose codes don't settle an event's "
                                + "type (default as_needed).")
                        .addStringProperty(UserTimeZones.ARG, UserTimeZones.DESCRIPTION)
                        .build())
                .build();
    }

    @Override
    protected Duration timeLimit(final ToolCallContext context) {
        return limits(context).getQueryTimeLimit().getDuration();
    }

    @Override
    protected ToolResult run(final ToolCall request, final ToolCallContext context) {
        // Some themes or tasks of the last run: its chart redrawn for them from its saved tables, nothing read.
        final TimelineRedraw.Asked redraw = TimelineRedraw.asked(argsMap(request));
        if (redraw.any()) {
            return redraw(request, context, redraw);
        }
        // Where the call names no sources, the table or dashboard attached to the chat gives them: a table its
        // time range too, as the period where the call gives none, only where its query is what is read, which the
        // sources' choice says.
        final AttachedSources.Attached attached = asksSources(request)
                ? sourceChoice.attached(context)
                : AttachedSources.Attached.NONE;
        final SessionWorkspace workspace = sessionWorkspace(context);
        final AiWorkspaceConfig config = limits(context);
        final Who who = who(request);
        final String entity = who.label();
        final ToolTimeZone zone = timeZone(request, context);
        final long now = System.currentTimeMillis();
        // At most 30 days unless the user agrees to more in the form, never more than 90 (TimelineWindow).
        final Period callPeriod = window(request, context, period(request, zone, now), zone.zone());
        if (callPeriod == null) {
            return ToolResult.text(TimelineWindow.CANCELLED);
        }
        final ToolCall tableRequest = attached.withPeriod(request, TIME_FROM_ARG, TIME_TO_ARG);
        final Period tablePeriod = tableRequest == request
                ? callPeriod
                : period(tableRequest, zone, now);
        final long capMs = idleCap(request, config);
        final TimelineLanes.Choice asked = lanes(request);
        final View view = view(request, asked);
        if (view == View.LEVELS && !levelsLanes(asked)) {
            throw new WorkspaceException(LANES_ARG + " " + asked.text() + " is the spans view's: the levels "
                                         + "view's lanes are day, theme, host or combined (view both draws each).");
        }
        final EventsXml eventsXml = eventsXml(request);
        final Instant deadline = Instant.now().plus(timeLimit(context));
        final SkillInUse skill = skillInUse(request, context);
        final Plan plan = plan(request, context, who, new Periods(callPeriod, tablePeriod), deadline, skill,
                attached);
        // An attached table's period, where it is the one read, is held to the same limits.
        final Period planned = plan.period() == callPeriod
                ? callPeriod
                : window(request, context, plan.period(), zone.zone());
        if (planned == null) {
            return ToolResult.text(TimelineWindow.CANCELLED);
        }
        // Lanes by an Events XML value: said first to mean reading each event's XML, and read only once the user
        // agrees (a form in the chat, run_anyway where none can be shown).
        final List<String> laneNotes = new ArrayList<>();
        final Boolean xmlAgreed = asked == null || !asked.readsXml()
                ? Boolean.TRUE
                : agreeToXmlLanes(request, context, config, asked);
        if (xmlAgreed == null) {
            return ToolResult.text(xmlLanesQuestion(asked, config) + " If the user agrees, call again with "
                                   + RUN_ANYWAY_ARG + ": true; else choose other " + LANES_ARG + ".");
        }
        if (!xmlAgreed) {
            laneNotes.add("Lanes by " + asked.text() + " need each event's Events XML read, which the user "
                          + "declined: lanes by host instead.");
        }
        final TimelineLanes.Choice lanes = xmlAgreed
                ? asked
                : null;
        // The fields kept with the events (an AGENTS doc's or the skill's ## Fields to keep, the call's keep_fields),
        // fetched in the one scan of each source, with a field the lanes are by.
        final TimelineKeptFields.Kept keptFields = keptFields(request, context, plan.sources(), skill);
        // How characterising uses each source's fields (the skill's ## Characterise over the AGENTS docs'), a by
        // event type line's fields fetched in the same scan; read whether or not it characterises, as the events'
        // labels read a by event type line's fields too.
        final boolean characterising = booleanArg(request, CHARACTERISE_ARG, false) || view != View.SPANS;
        final Map<String, CharacterisePolicy> characterisePolicies = characterisePolicies(context, plan.sources(),
                skill);
        final List<Source> withKept = withTypeFields(laneFields(lanes, TimelineKeptFields.applied(plan.sources(),
                keptFields)), characterisePolicies);
        // The person's other accounts where a source is read by logon id: found by aggregates, read with theirs.
        final TimelineAccounts accounts = new TimelineAccounts(keyStreams(plan.filters()));
        Scan scan = scan(request, context, who, withKept, skill, accounts, plan, planned, deadline, config,
                workspace, zone, entity);
        // No period given and none of the person's events in the default's: the week to their latest instead.
        final boolean periodDefaulted = stringArg(request, TIME_FROM_ARG) == null
                                        && stringArg(request, TIME_TO_ARG) == null && planned == callPeriod;
        final LatestWeek latestWeek = scan.overview() == null && periodDefaulted && scan.read().events().isEmpty()
                ? latestWeek(context, scan.accountsFound().sources(), planned, zone, deadline, plan.filters(),
                entity)
                : null;
        if (latestWeek != null && latestWeek.period() != null) {
            scan = scan(request, context, who, withKept, skill, accounts, plan, latestWeek.period(), deadline, config,
                    workspace, zone, entity);
        }
        if (scan.overview() != null) {
            return scan.overview();
        }
        final Period period = scan.period();
        final TimelineAccounts.Prepared accountsFound = scan.accountsFound();
        final List<Source> sources = accountsFound.sources();
        final Read everyAccount = scan.read();
        // Each other account decided: a linked one's events kept in lanes of their own, the rest left out.
        final TimelineAccounts.Outcome accountsDecided = accounts.apply(accountsFound, everyAccount, zone.zone(),
                askable -> askAccounts(request, context, entity, askable));
        final Read scanned = accountsDecided.read();
        final TimelineTargets.Asked targets = booleanArg(request, INCLUDE_TARGETS_ARG, false)
                ? targets(request, context, who, plan, period, deadline, config)
                : null;

        // Where each event came from, by its stream (one batched lookup of the distinct streams read): its own
        // pipeline's fields where the pipelines feeding an index differ, and its translation's catalogue.
        final Provenance provenance = provenance(context, sources, scanned);
        context.progress().report("Removing duplicates among " + scanned.events().size() + " event(s)");
        // Each event once: the same event in two sources, or a reprocessed event's old and new documents, by its raw
        // parent stream and record.
        final EventDedupe.Deduped deduped = EventDedupe.dedupe(scanned.events(), sources,
                streamId -> parentOf(provenance, streamId));
        // Where the feeding pipelines' plans differ: each event's own indexing pipeline, else its XML at the thing's
        // path, else not read.
        final BiFunction<Integer, Long, Indexed> indexedBy = indexedBy(context, sources, deduped.events(),
                provenance);
        final StreamFields.ToRead fieldReads = StreamFields.toRead(deduped.events(), sources, indexedBy,
                Math.max(0, config.getTimelineMaxXmlEvents()));
        // Every read of the Events XML goes through the facts an earlier run kept, and works out each event's values
        // at every path any step reads (its varied things', its lanes'), so a later step or run needn't read it again.
        final XmlReads xmlReads = new XmlReads(eventXml, workspace, WorkspacePath.parse(FOLDER + safe(entity) + "/"
                                                                                       + TimelineXmlCache.FILE),
                Math.min(TimelineXmlCache.MAX_BYTES, config.getMaxFileBytes() / 10 * 9));
        final Set<List<String>> xmlPaths = new LinkedHashSet<>(StreamFields.pathLists(sources));
        if (lanes != null && lanes.readsXml()) {
            lanes.xmlPaths().forEach(path -> xmlPaths.add(List.of(path)));
        }
        final EventXmlFacts fieldXml = fieldReads.ids().isEmpty()
                ? EventXmlFacts.NONE
                : readThrough(context, config, xmlReads, fieldReads.ids(), xmlPaths, " for their fields", null)
                        .facts();
        final StreamFields.Resolved resolved = StreamFields.resolve(deduped.events(), sources, scanned.extras(),
                indexedBy, fieldXml);
        final Read read = scanned.with(resolved.events(), resolved.extras());
        final TypeRoleLookup roles = new TypeRoleLookup(plan.overrides(), catalogue(provenance),
                agentsRoles(context, sources));
        final XmlOutcome xml = readXml(context, config, sources, read, plan.fields(), roles, characterising,
                xmlReads, xmlPaths, eventsXml);
        final Map<Integer, Map<String, CodeRole>> classifiedNow = new LinkedHashMap<>();
        // Said after the XML read, so its last count isn't left on screen while the events are classified.
        final String classifying = "Classifying the types of " + read.events().size() + " event(s)";
        context.progress().report(classifying);
        final List<String> codeNotes = new ArrayList<>();
        final Map<Integer, Map<String, CodeRole>> codes = codes(request, context, sources, read, plan.fields(),
                xml.xml(), roles, classifiedNow, codeNotes);
        final Read keyed = withPeriodKeys(context, sources, read, plan.fields(), codes, period, deadline, config,
                plan.filters());
        context.progress().report(classifying);
        final TimelineClassification.Result classification = TimelineClassification.classify(keyed.events(),
                sources, keyed.extras(), plan.fields(), xml.xml(), codes, roles);
        final TimelineReading reading = new TimelineReading(read.scans(), resolved.read(), xml.paths(),
                offers(sources, classifiedNow), provenance == null
                ? 0
                : provenance.streams().size(), deduped.duplicates(), deduped.notDeduplicated(), codeNotes);

        final Set<Integer> withOpen = new LinkedHashSet<>();
        for (int i = 0; i < sources.size(); i++) {
            if (sources.get(i).opens()) {
                withOpen.add(i);
            }
        }
        final List<String> names = sources.stream().map(Source::name).toList();
        final Options options = new Options(capMs, period.toMs(), now, zone.zone(), names, withOpen);
        // Noise found in code before anything else is worked out, proposed to the user, and the exclusions they
        // agreed to (now or on an earlier run) applied in both views, before any span or model call.
        context.progress().report("Looking for background noise among " + classification.events().size()
                                  + " event(s)");
        final TimelineNoise.Outcome noise = noise(request, context, workspace, classification, names, capMs,
                writtenExclusions(context, sources, skill, zone.zone()));
        final List<Event> kept = noise.applied().kept();
        context.progress().report("Building sessions from " + kept.size() + " event(s)");
        final Timeline timeline = TimelineSessions.build(kept, options);
        // Each silence told apart by one count of its source's events from other hosts: silent there only (a
        // finding), or everywhere (an outage).
        if (!timeline.silences().isEmpty()) {
            context.progress().report("Checking " + timeline.silences().size() + " silence(s) against other hosts' "
                                      + "events");
        }
        final List<TimelineSilences.Checked> silences = TimelineSilences.check(timeline.silences(), sources, options,
                reach(context, deadline, plan.filters()));
        final Map<String, Event> byId = new LinkedHashMap<>();
        kept.forEach(event -> byId.put(event.id(), event));

        context.progress().report("Working out the spans and periods of " + kept.size() + " event(s)");
        final List<PairRule> pairs = new ArrayList<>(plan.pairs());
        pairs.addAll(PairRule.SCHEMA);
        final List<Typed> typed = typed(classification, byId, options);
        // Each key path checked against the index, so a value other people share isn't taken for a key (e.g. a client
        // IP all of an index's users came from).
        final Map<Integer, Set<String>> indexFields = new HashMap<>();
        final Inferred inferred = PairInference.infer(typed, pairs, new PairKeyCheck(esql(plan.filters()), sources,
                (source, path) -> keyField(context, sources.get(source), plan.fields().get(source), path,
                        indexFields.computeIfAbsent(source, s -> indexFieldNames(sources.get(s)))),
                period.timeRange(), deadline, context.stopped()));
        for (final Candidate candidate : inferred.clear()) {
            pairs.add(new PairRule(candidate.source(), candidate.start(), candidate.end(), candidate.by(), null,
                    Origin.INFERRED, candidate.share(), candidate.keyNote()));
        }
        final List<KeyRule> keys = new ArrayList<>(plan.keys());
        for (final KeyRule found : KeySpans.find(typed, pairs, new KeySpans.Idle(kept.stream()
                .map(Event::time).toList(), capMs))) {
            if (keys.stream().noneMatch(key -> key.source() == found.source() && key.path().equals(found.path()))) {
                keys.add(found);
            }
        }
        // Each event labelled in the imperative and each span by its events, in code: only the text shown changes, each
        // part with its field's Characterise transform.
        final List<EventLabels.SourceFields> labelSources = new ArrayList<>();
        for (int i = 0; i < sources.size(); i++) {
            final Source source = sources.get(i);
            labelSources.add(new EventLabels.SourceFields(characterisePolicies.get(source.doc().getUuid()),
                    roleFields(source), plan.fields().get(i)));
        }
        final EventLabels eventLabels = EventLabels.of(classification.byId(), keyed.extras(), labelSources);
        final Built built = eventLabels.labelled(TimelineSpans.build(timeline, kept, classification.byId(), pairs,
                keys, options), byId);
        // The periods, beside the sessions: a state the person was in, implying no activity.
        final List<TimelinePeriods.Period> periods = TimelinePeriods.build(kept, classification.byId(),
                period.fromMs(), period.toMs(), options);
        // A kind's periods paired by kind alone, with the fields that would key them, from their values (otherwise e.g.
        // a flat badge index's on-site periods are unkeyed and nothing says so).
        final List<PeriodKeyHints.Hint> unkeyed = PeriodKeyHints.find(periods, periodEnds(sources, kept,
                        keyed.extras(), classification.byId(), plan.fields()),
                i -> periodIndex(sources.get(i), plan.fields().get(i)), esql(plan.filters()), period.timeRange(),
                deadline, context.stopped());

        // Each event's values of the lanes' parts and the choices a recommendation is made from, worked out before the
        // model effort is asked, so where the default lanes collapse one form asks both.
        context.progress().report("Working out the timeline's lanes");
        final Map<String, Map<String, String>> xmlLanes = lanes == null || !lanes.readsXml()
                ? Map.of()
                : xmlLaneValues(context, config, lanes, kept, xmlReads, xmlPaths, laneNotes);
        // Lanes by account show the logon accounts: a source read by person id gives each event its account field's
        // value.
        final TimelineLanes.Values laneValues = TimelineLanes.values(entity, kept, TimelineLanes.logonAccounts(kept,
                read.accountOf(), sources, read.extras()), accountsDecided.linked(), read.extras(), xmlLanes,
                read.multi());
        final List<String> candidateFields = new ArrayList<>(keptFields.columns());
        NullSafe.list(lanes == null
                ? null
                : lanes.fields()).stream().filter(field -> !candidateFields.contains(field))
                .forEach(candidateFields::add);
        final List<TimelineLanes.Candidate> laneCandidates = TimelineLanes.candidates(kept.stream()
                .filter(event -> !event.role().isPeriod()).toList(), laneValues, candidateFields, i -> i >= 0
                                                                                                 && i < names.size()
                ? names.get(i)
                : "");
        final TimelineLaneAdvice.Advice laneAdvice = TimelineLaneAdvice.advise(built.spans(), laneValues,
                laneCandidates, accountsDecided.linked(), sources.stream()
                        .anyMatch(source -> source.by() == PersonScope.By.PERSON && source.accountField() != null));
        // Asked only where the call names no lanes, the spans view is drawn, and a form can be shown.
        final LaneQuestion laneQuestion = asked == null && view != View.LEVELS && laneAdvice.asks()
                                          && context.session().isChat() && context.userQuestions().canAsk()
                ? new LaneQuestion(laneAdvice)
                : null;

        final String folder = FOLDER + safe(entity) + "/";
        // The levels view's middle level, the tasks, worked out first (thematic spans and runs), so its questions for
        // the model are counted in the one form asking the user and spent from the same budget.
        // What characterising sees of the events: each source's ## Characterise lines applied (never to the tables).
        final CharacteriseView characteriseView = characterising
                ? characteriseView(sources, characterisePolicies, plan.fields(), classification, keyed)
                : CharacteriseView.NONE;
        final Themes themes = characterising
                ? themesPlan(workspace, folder, built, classification, names, capMs, context, characteriseView)
                : null;
        final Characterised characterisedAsIs = characterising
                ? characterise(request, context, workspace, config, built, byId, names, folder, zone, periods,
                themes.plan(), findingDays(silences, zone.zone()), laneQuestion, characteriseView, eventLabels)
                : null;
        // The lanes asked in a form of their own where the model effort wasn't asked with them.
        if (laneQuestion != null && !laneQuestion.asked()) {
            askLanes(request, context, laneQuestion);
        }
        final TimelineLanes.Choice drawn = laneQuestion == null || laneQuestion.chosen() == null
                ? lanes
                : laneQuestion.chosen();
        // The levels' lanes: by host only where the levels are drawn (by host is the spans view's default, so a
        // spans view's lanes by host leave the levels' tables by day).
        final String drawnLanes = drawn == null || (view == View.SPANS && TimelineLanes.HOST.equals(drawn.text()))
                ? null
                : drawn.text();
        // The model asked under the characterisation's choice.
        final Map<String, TimelineSpans.Span> spansById = new LinkedHashMap<>();
        built.spans().forEach(span -> spansById.put(span.id(), span));
        // The tasks and themes the model didn't name labelled by what they hold, as the spans are; each task cut where
        // its members' theme pieces are, so its bar lies within its theme's.
        final ThematicSpans.Levels levels = characterisedAsIs == null
                ? ThematicSpans.Levels.NONE
                : TaskPieces.fitted(CodeLabels.themes(themes(context, workspace, themes, characterisedAsIs, config),
                        characterisedAsIs.themeNames(), eventLabels, spansById, byId),
                        characterisedAsIs.themeNames(), characterisedAsIs, built.spans(), byId, eventLabels, capMs,
                        zone.zone(), TimelineTables.Cut.of(drawnLanes, period));
        final Characterised characterised = CodeLabels.activities(characterisedAsIs, levels, built.spans(), byId,
                eventLabels);
        // The model's descriptions of the periods, where it was asked; their plain labels otherwise.
        final List<TimelinePeriods.Period> described = characterised == null
                ? periods
                : characterised.worded().applied(periods);
        final Learned learned = TimelineLearning.learn(learnedEntries(request, sources, inferred, plan),
                inferred.borderline().stream()
                        .map(candidate -> new NamedCandidate(sources.get(candidate.source()).doc().getName(),
                                candidate))
                        .toList(), skill, skill == null || skill.listed() == null
                        ? createIn(context, sources)
                        : null, workspace, folder);
        if (read.events().isEmpty()) {
            context.progress().report("Finding when the sources' events for " + entity + " start and end");
        }
        final List<EventRange> ranges = read.events().isEmpty() && latestWeek != null
                ? latestWeek.ranges()
                : read.events().isEmpty()
                ? accountsDecided.sources().stream().map(source -> range(context, source.name(), source.doc(),
                source.userField(), source.values(), deadline, plan.filters())).toList()
                : List.of();
        context.progress().report("Working out the timeline's lanes");
        final String hostLanes = TimelineLaneTitles.hosts(sources, (source, field) -> fieldDescription(context,
                source.doc(), field));
        multiLaneNote(drawn, laneValues, built, byId, names).ifPresent(laneNotes::add);
        TimelineLanes.personIdNote(drawn, sources, who.person()).ifPresent(laneNotes::add);
        final TimelineLanes.Applied laneChoice = new TimelineLanes.Applied(drawn, laneValues, laneCandidates,
                laneNotes, laneAdvice, laneQuestion != null && laneQuestion.chosen() != null);
        // The objects kept whole, read by the kept events' ids, for events.jsonl.
        final TimelineWholeFields.Written whole = wholeFields(context, workspace, config, accountsDecided.sources(),
                keptFields, kept, deadline);
        final TimelineKeptFields.Kept keptWithWhole = whole == null
                ? keptFields
                : keptFields.withWholeSaid(wholeNotes(whole));
        final TimelineRun run = new TimelineRun(entity, period, capMs, accountsDecided.sources(), plan.notes(),
                plan.chosen(), read, classification, xml.summary(), timeline, characterised == null
                        ? built
                        : ThematicSpans.named(built, characterised.themeNames()), byId, inferred.borderline(),
                characterised, view, drawnLanes, learned, zone, ranges, targets, hostLanes, reading, described, noise,
                levels, keptWithWhole, silences, skill == null
                        ? null
                        : skill.name(), accountsDecided, laneChoice, eventLabels, unkeyed);
        context.progress().report("Writing the timeline's tables");
        final Files files = TimelineTables.write(workspace, folder, run);
        removeOldFiles(workspace, folder);
        writeWhole(workspace, folder, whole, accountsDecided.sources());
        // So its tables can be written elsewhere later, as they are (propose_timeline_dashboard).
        TimelineSnapshot.of(run, now).write(workspace, folder);
        final Map<String, Object> structured = TimelineResult.structured(run, files);
        if (!context.session().isChat()) {
            return ToolResult.text(JsonUtil.writeValueAsString(structured, false)).withStructuredContent(structured);
        }
        // In the chat, the view's chart drawn ready for the reply (as gantt_chart gives it: a marker for the reply,
        // the chart kept with the result), so it comes with the answer; gantt_chart draws the others.
        context.progress().report("Drawing the timeline's chart");
        final Map<String, Object> ready = TimelineResult.readyChart(run, files);
        final GanttChartTool.Drawn chart = ready == null
                ? null
                : readyChart(workspace, ready, zone, period);
        final ToolResult result = ToolResult.text(TimelineResult.markdown(run, files, ready, chart == null
                ? null
                : chart.text())).withStructuredContent(structured);
        return chart == null
                ? result
                : result.withChart(chart.id(), chart.mermaid());
    }

    // The person's other accounts prepared, and their events in the period read (audited), from each source; or,
    // where they pass the cap, the period's overview to pick days from.
    private Scan scan(final ToolCall request,
                      final ToolCallContext context,
                      final Who who,
                      final List<Source> withKept,
                      final SkillInUse skill,
                      final TimelineAccounts accounts,
                      final Plan plan,
                      final Period period,
                      final Instant deadline,
                      final AiWorkspaceConfig config,
                      final SessionWorkspace workspace,
                      final ToolTimeZone zone,
                      final String entity) {
        final TimelineAccounts.Prepared accountsFound = accounts.prepare(accountsAsked(request, context, who,
                        withKept, skill, Instant.ofEpochMilli(period.toMs())), withKept, period.timeRange(), deadline,
                context.stopped());
        final List<Source> sources = accountsFound.sources();
        // A long period first counted: past the events cap, a day at a time by aggregation, for days to be picked.
        final ToolResult overview = overview(context, workspace, config, plan, period, zone, deadline, entity);
        if (overview != null) {
            return new Scan(period, accountsFound, null, overview);
        }
        final JoinBudget budget = new JoinBudget(config.getTimelineMaxEvents(), Long.MAX_VALUE, deadline,
                context.stopped());
        context.progress().report("Reading " + entity + "'s events from " + sources.size() + " source(s)");
        final Read everyAccount;
        try {
            everyAccount = TimelineReader.read(keyStreams(plan.filters()), sources, period.timeRange(), budget);
        } catch (final PermissionException e) {
            throw new WorkspaceException("You can't use one of the sources' Elastic Indexes: " + e.getMessage());
        }
        audit(context, sources, everyAccount, entity, period);
        return new Scan(period, accountsFound, everyAccount, null);
    }

    // Where the call gives no period and the default's (the last DEFAULT_DAYS days) holds none of the person's
    // events: each source's first and last of theirs at any time (one aggregate each), and the DEFAULT_DAYS whole
    // days in the zone to the latest across them, said so; no period where none has
    // any outside the default's, or when isn't known.
    private LatestWeek latestWeek(final ToolCallContext context,
                                  final List<Source> sources,
                                  final Period period,
                                  final ToolTimeZone zone,
                                  final Instant deadline,
                                  final SourceFilters filters,
                                  final String entity) {
        context.progress().report("Finding when the sources' events for " + entity + " start and end");
        final List<EventRange> ranges = sources.stream().map(source -> range(context, source.name(), source.doc(),
                source.userField(), source.values(), deadline, filters)).toList();
        Instant latest = null;
        for (final EventRange range : ranges) {
            final Instant last = TimelineWindow.instantOf(range.last());
            if (last != null && (latest == null || last.isAfter(latest))) {
                latest = last;
            }
        }
        if (latest == null || (latest.toEpochMilli() >= period.fromMs() && latest.toEpochMilli() < period.toMs())) {
            return new LatestWeek(null, ranges);
        }
        final LocalDate day = latest.atZone(zone.zone()).toLocalDate();
        final long to = day.plusDays(1).atStartOfDay(zone.zone()).toInstant().toEpochMilli();
        final long from = day.plusDays(1).minusDays(DEFAULT_DAYS).atStartOfDay(zone.zone()).toInstant()
                .toEpochMilli();
        final String note = "No events of " + entity + " in the last " + DEFAULT_DAYS + " days; their latest are on "
                            + LATEST_DAY.format(day) + ", so the " + DEFAULT_DAYS + " days to then were read.";
        return new LatestWeek(new Period(from, to, new TimeRange(null, Instant.ofEpochMilli(from).toString(),
                Instant.ofEpochMilli(to).toString()), note), ranges);
    }

    // What the result says of lanes by a field some event holds several values of: each span drawn in each of its
    // values' lanes, with how many were.
    private static Optional<String> multiLaneNote(final TimelineLanes.Choice lanes,
                                                  final TimelineLanes.Values values,
                                                  final Built built,
                                                  final Map<String, Event> byId,
                                                  final List<String> names) {
        if (lanes == null) {
            return Optional.empty();
        }
        final List<String> multi = lanes.parts().stream().filter(values::multiValued)
                .map(TimelineLanes.Part::name).toList();
        if (multi.isEmpty()) {
            return Optional.empty();
        }
        final long drawnMore = built.spans().stream()
                .filter(span -> TimelineLanes.lanes(lanes, span, byId, values, i -> i >= 0 && i < names.size()
                        ? names.get(i)
                        : "").size() > 1)
                .count();
        return Optional.of("Lanes by " + String.join(", ", multi) + ", which some events hold several values of: "
                           + "a span is drawn in each of its values' lanes (" + drawnMore + " span(s) in more than "
                           + "one), so spans.csv holds such a span once a lane.");
    }

    // What the result says of the objects kept whole: where they are and how many events, then what was left out.
    private static List<String> wholeNotes(final TimelineWholeFields.Written whole) {
        final List<String> out = new ArrayList<>();
        out.add(String.join(", ", whole.fields()) + " kept whole, as the source holds it, in "
                + TimelineWholeFields.FILE + " (" + whole.lines() + " event(s), a line each keyed by StreamId and "
                + "EventId): table reads it, explode giving a row an object.");
        out.addAll(whole.notes());
        return out;
    }

    // Writes events.jsonl where objects were kept whole; else removes one an earlier run left, which would no longer
    // match events.csv.
    private static void writeWhole(final SessionWorkspace workspace,
                                   final String folder,
                                   final TimelineWholeFields.Written whole,
                                   final List<Source> sources) {
        try {
            if (whole != null) {
                whole.write(workspace, folder, sources.size() == 1
                        ? sources.getFirst().doc().getUuid()
                        : null);
            } else {
                final WorkspacePath stale = WorkspacePath.parse(folder + TimelineWholeFields.FILE);
                if (workspace.find(stale).isPresent()) {
                    workspace.delete(stale);
                }
            }
        } finally {
            if (whole != null) {
                ChatWorkspace.deleteQuietly(whole.temp());
            }
        }
    }

    // Counts a silent source's events from other hosts over its silence, everyone's, by ES|QL; null where ES|QL
    // isn't there.
    private TimelineSilences.Reach reach(final ToolCallContext context,
                                         final Instant deadline,
                                         final SourceFilters filters) {
        final ElasticEsql esql = esql(filters);
        if (esql == null) {
            return null;
        }
        return (source, host, fromMs, toMs) -> {
            try {
                final ElasticEsql.Result result = esql.query(ElasticEsql.Request.builder()
                        .index(source.doc())
                        .pipeline(TimelineSilences.esql(source.hostField(), host))
                        .filter(TimelineSilences.filter(source))
                        .timeRange(new TimeRange(null, Instant.ofEpochMilli(fromMs).toString(),
                                Instant.ofEpochMilli(toMs + 1).toString()))
                        .limit(1)
                        .timeLimit(TimelineOverview.atLeastASecond(deadline))
                        .stopped(context.stopped())
                        .build());
                if (result == null || result.rows().isEmpty() || result.rows().getFirst().size() < 2) {
                    return null;
                }
                final List<Object> row = result.rows().getFirst();
                return row.get(0) instanceof final Number events && row.get(1) instanceof final Number hosts
                        ? new TimelineSilences.Count(events.longValue(), hosts.longValue())
                        : null;
            } catch (final ElasticEsql.Refusal refusal) {
                if (refusal.reason() == ElasticEsql.Reason.STOPPED) {
                    throw new TaskTerminatedException();
                }
                LOGGER.debug("No count of {} from other hosts: {}", source.name(), refusal.getMessage());
                return null;
            } catch (final PermissionException e) {
                return null;
            }
        };
    }

    // The last run's chart redrawn for some of its themes or tasks, from the tables it saved, where they are of the
    // run the call asks for (TimelineRedraw): no new scan, no model calls.
    private ToolResult redraw(final ToolCall request,
                              final ToolCallContext context,
                              final TimelineRedraw.Asked asked) {
        if (argsMap(request).get(CORRECTIONS_ARG) != null) {
            throw new WorkspaceException(CORRECTIONS_ARG + " need a new run: call without "
                                         + TimelineRedraw.THEMES_ARG + " and " + TimelineRedraw.TASKS_ARG + ".");
        }
        final SessionWorkspace workspace = sessionWorkspace(context);
        final String entity = who(request).label();
        final String folder = FOLDER + safe(entity) + "/";
        final ToolTimeZone zone = timeZone(request, context);
        final Period given = stringArg(request, TIME_FROM_ARG) == null && stringArg(request, TIME_TO_ARG) == null
                ? null
                : period(request, zone, System.currentTimeMillis());
        final TimelineSnapshot saved = TimelineRedraw.sameRun(TimelineSnapshot.read(workspace, folder), entity,
                given == null
                        ? null
                        : given.fromMs(), given == null
                        ? null
                        : given.toMs(), sourceNames(request));
        context.progress().report("Redrawing the timeline's chart from its saved tables");
        final TimelineRedraw.Restricted restricted = TimelineRedraw.restrict(workspace, folder, asked);
        final Period period = new Period(saved.fromMs(), saved.toMs(), new TimeRange(null,
                Instant.ofEpochMilli(saved.fromMs()).toString(), Instant.ofEpochMilli(saved.toMs()).toString()));
        final View view = view(request);
        final List<Map<String, Object>> charts = new ArrayList<>();
        if (view != View.SPANS) {
            charts.add(TimelineResult.levelsChart(restricted.levels().toString(), saved.entity(), saved.lanes(),
                    period, saved.incomplete()));
        }
        if (view != View.LEVELS && restricted.spans() != null) {
            charts.add(TimelineResult.spansChart(restricted.spans().toString(), saved.entity(),
                    TimelineLanes.parse(saved.lanes()), saved.incomplete()));
        }
        final Map<String, Object> structured = TimelineRedraw.structured(saved, restricted, charts, zone);
        if (!context.session().isChat()) {
            return ToolResult.text(JsonUtil.writeValueAsString(structured, false)).withStructuredContent(structured);
        }
        final GanttChartTool.Drawn chart = charts.isEmpty()
                ? null
                : readyChart(workspace, charts.getFirst(), zone, period);
        final ToolResult result = ToolResult.text(TimelineRedraw.markdown(saved, restricted, view, charts,
                chart == null
                        ? null
                        : chart.text(), zone)).withStructuredContent(structured);
        return chart == null
                ? result
                : result.withChart(chart.id(), chart.mermaid());
    }

    // The sources a call names, by the names a run gives them (a source's name, else its index's): an index given by
    // uuid or name read as the index's name where the user can use one of it; empty for none, all or ask.
    private List<String> sourceNames(final ToolCall request) {
        final Object given = argsMap(request).get(SOURCES_ARG);
        final List<Object> items = given instanceof final List<?> list
                ? new ArrayList<>(list)
                : given == null
                        ? List.of()
                        : List.of(given);
        final List<String> names = new ArrayList<>();
        for (final Object item : items) {
            final String index = text(item instanceof final Map<?, ?> map
                    ? map.get(INDEX_KEY)
                    : item);
            final String name = item instanceof final Map<?, ?> map
                    ? text(map.get(NAME_KEY))
                    : null;
            if (ALL_SOURCES.equalsIgnoreCase(index) || ASK_SOURCES.equalsIgnoreCase(index)) {
                return List.of();
            }
            if (name != null) {
                names.add(name);
            } else if (index != null) {
                final List<DocRef> found = dataSourceAccess.find(index);
                names.add(found.size() == 1
                        ? found.getFirst().getName()
                        : index);
            }
        }
        return names;
    }

    /// @param workspace The chat's workspace.
    /// @param args      The gantt_chart arguments of the chart.
    /// @param zone      The zone its times are in.
    /// @param period    The timeline's period, as the call chose it.
    /// @return The chart drawn as gantt_chart draws it, its title naming the period; or null if it can't be, for any
    /// reason (the result then gives the gantt_chart arguments, and gantt_chart says why), so a chart that fails its
    /// read-back doesn't fail the timeline's whole call (e.g. a bar across the autumn change of clocks).
    static GanttChartTool.Drawn readyChart(final SessionWorkspace workspace,
                                                   final Map<String, Object> args,
                                                   final ToolTimeZone zone,
                                                   final Period period) {
        try {
            return GanttChartTool.draw(workspace, WorkspacePath.parse((String) args.get("path")),
                    new GanttChartTool.Spec((String) args.get("start"), (String) args.get("end"),
                            (String) args.get("label"), (String) args.get("lane"), (String) args.get("start_event"),
                            (String) args.get("end_event"), (String) args.get("title"), null, null, null,
                            period.fromMs(), period.toMs()), zone);
        } catch (final WorkspaceException e) {
            LOGGER.debug("No ready chart of {}: {}", args.get("path"), e.getMessage());
            return null;
        } catch (final RuntimeException e) {
            LOGGER.warn(() -> LogUtil.message("No ready chart of {}: {}", args.get("path"), e.getMessage()), e);
            return null;
        }
    }

    // ------------------------------------------------------------------------------------------------
    // A long period

    // Each source's events of the user in the period, counted by one aggregate each before any is read; where they
    // are more than a timeline reads, the period a day at a time (by source, and by type where the index holds it)
    // as the result, with the days to pick; null to read the events.
    private ToolResult overview(final ToolCallContext context,
                                final SessionWorkspace workspace,
                                final AiWorkspaceConfig config,
                                final Plan plan,
                                final Period period,
                                final ToolTimeZone zone,
                                final Instant deadline,
                                final String entity) {
        final List<Source> sources = plan.sources();
        final ElasticEsql esql = esql(plan.filters());
        if (esql == null) {
            return null;
        }
        context.progress().report("Counting " + entity + "'s events in " + sources.size() + " source(s)");
        final List<TimelineOverview.Counted> counts = new ArrayList<>();
        final List<String> timeFields = new ArrayList<>();
        long known = 0;
        for (final Source source : sources) {
            final String timeField = timeField(source.doc());
            timeFields.add(timeField);
            final TimelineOverview.Counted counted = TimelineOverview.count(esql, source, timeField,
                    period.timeRange(), TimelineOverview.atLeastASecond(deadline), context.stopped());
            counts.add(counted);
            known += Math.max(0, counted.events());
        }
        final int cap = config.getTimelineMaxEvents();
        if (known <= cap) {
            return null;
        }
        context.progress().report("Aggregating " + entity + "'s " + known + " events a day at a time");
        final List<TimelineOverview.SourceDays> days = new ArrayList<>();
        for (int i = 0; i < sources.size(); i++) {
            final Fields fields = plan.fields().get(i);
            final String typeField = fields == null
                    ? null
                    : fields.eventType() != null
                            ? fields.eventType()
                            : fields.element();
            days.add(TimelineOverview.days(esql, sources.get(i), timeFields.get(i), typeField, period.timeRange(),
                    zone.zone().getId(), TimelineOverview.atLeastASecond(deadline), context.stopped()));
        }
        final String folder = FOLDER + safe(entity) + "/";
        final List<List<String>> rows = new ArrayList<>();
        for (final TimelineOverview.SourceDays source : days) {
            source.byDay().forEach((day, events) -> {
                final Map<String, Long> types = source.byType().getOrDefault(day, Map.of());
                if (types.isEmpty()) {
                    rows.add(List.of(day, source.source(), "", String.valueOf(events)));
                } else {
                    types.forEach((type, count) -> rows.add(List.of(day, source.source(), type,
                            String.valueOf(count))));
                }
            });
        }
        rows.sort(Comparator.comparing((List<String> row) -> row.getFirst()).thenComparing(row -> row.get(1)));
        final WorkspacePath file = WorkspacePath.parse(folder + OVERVIEW_FILE);
        ToolTables.write(workspace, file, List.of("day", "source", "type", "events"), rows, null);
        final Map<String, Object> structured = TimelineResult.overview(entity, period, cap, known, counts, days,
                file.toString(), context.session().isChat());
        return context.session().isChat()
                ? ToolResult.text(TimelineResult.overviewMarkdown(structured)).withStructuredContent(structured)
                : ToolResult.text(JsonUtil.writeValueAsString(structured, false)).withStructuredContent(structured);
    }

    // An index's time field, or null where it can't be told.
    private String timeField(final DocRef doc) {
        try {
            return keyStreamsProvider.get().target(List.of(doc)).docs().getFirst().timeField();
        } catch (final RuntimeException e) {
            return null;
        }
    }

    // A field's description, as describe_data_source gives it: from the index's documentation (a field table's
    // Description column), else the index plan kept with a pipeline feeding it; null if neither has one, or they
    // can't be read.
    private String fieldDescription(final ToolCallContext context, final DocRef index, final String field) {
        try {
            final DataSourceDocumentation documentation = dataSourceDocumentationProvider.get();
            final Map<String, String> row = DataSourceDocumentation.fieldRows(documentation.find(context.session(),
                    index, "Documentation read by the " + ToolName.ACTIVITY_TIMELINE.id() + " tool")).get(field);
            final String documented = NullSafe.map(row).entrySet().stream()
                    .filter(entry -> entry.getKey().strip().toLowerCase(Locale.ROOT).startsWith("description"))
                    .map(Map.Entry::getValue)
                    .filter(NullSafe::isNonBlankString)
                    .findFirst()
                    .orElse(null);
            if (documented != null) {
                return documented;
            }
            return documentation.planned(documentation.feedingPipelines(index), field)
                    .map(planned -> planned.field().description())
                    .filter(NullSafe::isNonBlankString)
                    .orElse(null);
        } catch (final RuntimeException e) {
            LOGGER.debug(() -> LogUtil.message("Unable to describe field {} of {}", field, index), e);
            return null;
        }
    }

    // ------------------------------------------------------------------------------------------------
    // What was done to the person

    // What was done to the person in each source (and in those left out for holding none of their own events): one
    // more read each, by its target fields, the person's own acts on themselves left out. Kept apart from every
    // computation of their activity.
    private TimelineTargets.Asked targets(final ToolCall request,
                                          final ToolCallContext context,
                                          final Who who,
                                          final Plan plan,
                                          final Period period,
                                          final Instant deadline,
                                          final AiWorkspaceConfig config) {
        final List<String> targetPersonFields = stringListArg(request, TARGET_PERSON_FIELD_ARG);
        final List<String> targetUserFields = stringListArg(request, TARGET_USER_FIELD_ARG);
        final List<TimelineTargets.TargetSource> read = new ArrayList<>();
        final Map<String, String> leftOut = new LinkedHashMap<>();
        final List<Source> sources = plan.sources();
        for (int i = 0; i < sources.size() + plan.noneOfTheirs().size(); i++) {
            final boolean kept = i < sources.size();
            final String name = kept
                    ? sources.get(i).name()
                    : plan.noneOfTheirs().get(i - sources.size()).name();
            final DocRef doc = kept
                    ? sources.get(i).doc()
                    : plan.noneOfTheirs().get(i - sources.size()).doc();
            final Scope actor = kept
                    ? new Scope(sources.get(i).by(), new Found(sources.get(i).userField(),
                    TimelineFields.Origin.CALL, null), sources.get(i).values(), null)
                    : actorScope(plan.noneOfTheirs().get(i - sources.size()));
            final Map<String, ElasticEql.Field> mapping = target(doc, name).fields();
            final PersonScope.Target target = PersonScope.target(timelineFields, context.session(), doc,
                    who.person(), who.logons(), targetPersonFields, targetUserFields, actor,
                    field -> userKey(field, mapping) != null);
            if (!target.usable()) {
                leftOut.put(name, target.leftOut());
                continue;
            }
            final String key = userKey(target.field().field(), mapping);
            final PersonScope.Target keyed = new PersonScope.Target(target.by(), new Found(key,
                    target.field().origin(), target.field().detail()), target.values(), target.actorField(),
                    target.actorValues(), null);
            final Fields fields = kept
                    ? plan.fields().get(i)
                    : null;
            final Map<String, FieldType> none = Map.of();
            read.add(new TimelineTargets.TargetSource(i, name, doc, keyed, JoinKeys.kind(mapping.get(key)
                    .nativeType()), fields != null && fields.action() != null
                    ? fields.action()
                    : found(context, doc, InstructionRules.ACTION_FIELD, null, mapping, none),
                    fields != null && fields.element() != null
                            ? fields.element()
                            : found(context, doc, InstructionRules.ELEMENT_FIELD, null, mapping, none),
                    fields != null && fields.eventType() != null
                            ? fields.eventType()
                            : found(context, doc, InstructionRules.EVENT_TYPE_FIELD, null, mapping, none),
                    found(context, doc, InstructionRules.USER_FIELD, null, mapping, none),
                    found(context, doc, InstructionRules.PERSON_FIELD, null, mapping, none),
                    kept && sources.get(i).hostField() != null
                            ? sources.get(i).hostField()
                            : found(context, doc, InstructionRules.HOST_FIELD, null, mapping, none),
                    kept
                            ? sources.get(i).objectField()
                            : null,
                    mapping.containsKey(EqlSequenceResults.STREAM_ID)
                    && mapping.containsKey(EqlSequenceResults.EVENT_ID)));
        }
        context.progress().report("Reading what was done to " + who.label() + " in " + read.size() + " source(s)");
        final TimelineTargets.Read done;
        try {
            done = TimelineTargets.read(keyStreams(plan.filters()), read, period.timeRange(), new JoinBudget(
                    config.getTimelineMaxEvents(), Long.MAX_VALUE, deadline, context.stopped()));
        } catch (final PermissionException e) {
            throw new WorkspaceException("You can't use one of the sources' Elastic Indexes: " + e.getMessage());
        }
        for (int i = 0; i < read.size(); i++) {
            final TimelineTargets.TargetSource source = read.get(i);
            auditLog.searched(context.session(), source.doc(), "what was done to " + who.label() + " ("
                    + ToolName.ACTIVITY_TIMELINE.id()
                                                               + ")\ntarget field: " + source.target().field()
                                                                       .field() + " in " + source.target().values()
                                                               + "\nleft out: " + TimelineTargets.notTheirOwn(
                    source.target()) + "\ntime: " + period.timeRange().getFrom() + " to "
                                                               + period.timeRange().getTo(), i < done.counts().size()
                    ? done.counts().get(i)
                    : 0L, "What was done to a person, by the " + ToolName.ACTIVITY_TIMELINE.id() + " tool");
        }
        return new TimelineTargets.Asked(read, done, leftOut);
    }

    // The scope an automatic source would have been read by, as the actor's left out of what was done to them.
    private static Scope actorScope(final Automatic automatic) {
        return automatic.user() == null
                ? new Scope(null, null, List.of(), automatic.leftOut())
                : new Scope(automatic.by(), automatic.user(), automatic.values(), null);
    }

    // ------------------------------------------------------------------------------------------------
    // The sources

    // The sources, each checked against its index: given by the call (roles or not), or chosen; each index's user
    // field found; an automatic source probed for the user's events (leaving it out, listed, if it has none where
    // every source was taken) and for an element field.
    private Plan plan(final ToolCall request,
                      final ToolCallContext context,
                      final Who who,
                      final Periods periods,
                      final Instant deadline,
                      final SkillInUse skill,
                      final AttachedSources.Attached attached) {
        final Object given = argsMap(request).get(SOURCES_ARG);
        final List<Map<?, ?>> specs = new ArrayList<>();
        final String chosen;
        boolean all = false;
        SourceFilters chosenFilters = SourceFilters.NONE;
        boolean readsTable = false;
        final boolean ask = asksSources(request);
        // An attachment's sources come before an AGENTS doc's default: the user attached them to this chat.
        final TimelineSourceChoice.Chosen ruled = ask && !attached.present() && !(context.session().isChat()
                                                                                && context.userQuestions().canAsk())
                ? agentsSources(context)
                : null;
        if (ruled != null) {
            ruled.indexes().forEach(doc -> specs.add(Map.of(INDEX_KEY, doc.getUuid())));
            chosen = ruled.how();
        } else if (ask || (given instanceof final String text && ALL_SOURCES.equalsIgnoreCase(text.strip()))) {
            // Where the call gives no period, an index is supported if it holds documents at any time: one holding the
            // person's older events isn't left out before a period is chosen.
            final boolean periodGiven = stringArg(request, TIME_FROM_ARG) != null
                                        || stringArg(request, TIME_TO_ARG) != null;
            final Instant from = periodGiven
                    ? Instant.ofEpochMilli(periods.call().fromMs())
                    : null;
            final Instant to = periodGiven
                    ? Instant.ofEpochMilli(periods.call().toMs())
                    : null;
            // The table's time range, where the call gives no period, is checked only where its query is read.
            final boolean tableGiven = periods.table() != periods.call();
            final TimelineSourceChoice.Chosen choice;
            if (ask) {
                choice = askedOnce(request, context, who, from, to, attached, tableGiven
                        ? Instant.ofEpochMilli(periods.table().fromMs())
                        : from, tableGiven
                        ? Instant.ofEpochMilli(periods.table().toMs())
                        : to);
            } else {
                final IndexDataCheck.Checked checked = sourceChoice.supported(from, to, context);
                choice = new TimelineSourceChoice.Chosen(checked.kept(), true, "all supported data sources, as the "
                                                                               + "call asked" + checked.notes());
            }
            if (choice.indexes().isEmpty()) {
                throw new WorkspaceException("You can't use any Elastic Index, so there is nothing to build a "
                                             + "timeline from.");
            }
            choice.indexes().forEach(doc -> specs.add(Map.of(INDEX_KEY, doc.getUuid())));
            chosen = choice.how();
            all = choice.all();
            chosenFilters = choice.filters();
            readsTable = choice.readsTable();
        } else {
            final List<?> list = given instanceof final List<?> items
                    ? items
                    : given instanceof final String text
                            ? text.strip().startsWith("[")
                                    ? parsedList(text)
                                    : List.of(text.split(","))
                            : List.of();
            if (list.isEmpty()) {
                throw new WorkspaceException("Give " + SOURCES_ARG + ": at least one source (an index's name will "
                                             + "do), \"all\", or none to ask the user.");
            }
            for (int i = 0; i < list.size(); i++) {
                final Object item = list.get(i);
                if (item instanceof final Map<?, ?> map) {
                    specs.add(map);
                } else if (item instanceof final String name && !name.isBlank()) {
                    specs.add(Map.of(INDEX_KEY, name.strip()));
                } else {
                    throw new WorkspaceException("Source " + (i + 1) + " isn't an index's name or an object {index, "
                                                 + "...}.");
                }
            }
            chosen = skill != null && skill.listed() != null
                    ? "the call's, from the skill '" + skill.listed().skill().name() + "'"
                    : "the call's";
        }
        final SourceFilters filters = chosenFilters;
        final Period period = readsTable
                ? periods.table()
                : periods.call();
        final List<String> userFields = stringListArg(request, USER_FIELD_ARG);
        final List<String> personFields = stringListArg(request, PERSON_FIELD_ARG);
        final List<Transform> logonForms = logonForms(request);
        final String entity = who.label();
        final List<Source> sources = new ArrayList<>();
        final List<SourceNote> notes = new ArrayList<>();
        final List<Map<?, ?>> automaticSpecs = new ArrayList<>();
        final List<Prepared> prepared = new ArrayList<>();
        final List<Automatic> noneOfTheirs = new ArrayList<>();
        final Map<Integer, String> sessions = new LinkedHashMap<>();
        readOnce(specs, notes);
        for (int i = 0; i < specs.size(); i++) {
            final Map<?, ?> spec = specs.get(i);
            final String what = "Source " + (i + 1);
            try {
                if (spec.get(ROLES_KEY) != null) {
                    prepared.add(new Prepared(spec, source(spec, what, who), null));
                } else {
                    final Prepared one = prepare(context, spec, what, userFields, personFields, who, logonForms);
                    automaticSpecs.add(spec);
                    prepared.add(one);
                }
            } catch (final UnreadableSource e) {
                // One source that can't be read (its cluster refusing, say) is left out, the others read; alone,
                // it fails the call as it did.
                if (specs.size() == 1) {
                    throw e;
                }
                notes.add(new SourceNote(NullSafe.nonBlankStringElse(text(spec.get(NAME_KEY)), e.index()),
                        e.index(), null, null, null, e.leftOut(), null, null, List.of()));
            }
        }
        askUserFields(request, context, prepared);
        askHintedFields(request, context, prepared);
        // The things the result names as unmapped, kept for the chat: a later call still leaving them asks.
        for (final Prepared one : prepared) {
            if (one.automatic() != null && !one.automatic().hints().isEmpty()) {
                TimelineFieldHints.keep(sessionWorkspace(context), one.automatic().doc().getUuid(),
                        one.automatic().hints().keySet(), Map.of());
            }
        }
        final Map<Integer, Fields> fields = new LinkedHashMap<>();
        final List<Map<?, ?>> kept = new ArrayList<>();
        // The sources with no field holding the user, by their note's place: the call to make next is built from
        // their likely fields, never used here.
        final Map<Integer, Automatic> noUser = new LinkedHashMap<>();
        for (final Prepared one : prepared) {
            if (one.source() != null) {
                sources.add(one.source());
                kept.add(one.spec());
                notes.add(new SourceNote(one.source().name(), one.source().doc().getName(), one.source().userField(),
                        "the call (roles given)", null, null, one.source().by(), null, List.of()));
                continue;
            }
            final Automatic automatic = one.automatic();
            if (automatic.user() == null) {
                if (who.person() == null) {
                    noUser.put(notes.size(), automatic);
                }
                notes.add(new SourceNote(automatic.name(), automatic.doc().getName(), null, null, null,
                        who.person() == null
                                ? TimelineFieldHints.noUser(automatic.hints())
                                : automatic.leftOut(), null, null, List.of()));
                continue;
            }
            final Probed probed = probe(context, automatic, period, deadline, filters);
            if (probed == null) {
                final String none = who.single()
                        ? "no events of " + entity + " in the period"
                        : "no events " + automatic.by().label() + " (" + String.join(", ", automatic.values())
                          + ") in the period";
                // Every supported index read: most hold none of the user's events, so no hint for each.
                final String hint = all
                        ? null
                        : formsHint(automatic);
                if (all || specs.size() > 1) {
                    notes.add(new SourceNote(automatic.name(), automatic.doc().getName(), automatic.user().field(),
                            automatic.user().from(), null, hint == null
                                    ? none
                                    : none + ". " + hint, automatic.by(), null, List.of()));
                    noneOfTheirs.add(automatic);
                    continue;
                }
                sources.add(automatic.source(automatic.transforms(), keyFields(one.spec(), automatic.mapping())));
                kept.add(one.spec());
                notes.add(new SourceNote(automatic.name(), automatic.doc().getName(), automatic.user().field(),
                        automatic.user().from(), transformNote(automatic.transforms()), null, automatic.by(), hint,
                        automatic.suggestions()));
                fields.put(sources.size() - 1, automatic.fields(null));
                continue;
            }
            final Fields found = automatic.fields(probed.element());
            final List<String> extra = new ArrayList<>();
            for (final String field : new String[]{found.element(), found.action(), found.eventType()}) {
                if (field != null && !extra.contains(field)) {
                    extra.add(field);
                }
            }
            keyFields(one.spec(), automatic.mapping()).stream().filter(field -> !extra.contains(field))
                    .forEach(extra::add);
            sources.add(automatic.source(automatic.transforms(), extra));
            kept.add(one.spec());
            fields.put(sources.size() - 1, found);
            NullSafe.consume(fieldOf(automatic.mapped(), InstructionRules.SESSION_FIELD), field ->
                    sessions.put(sources.size() - 1, field));
            // The things still unmapped, without the fields the probe or the command line took after all.
            final List<String> used = new ArrayList<>(extra);
            NullSafe.consume(found.command(), used::add);
            final Map<String, List<String>> hints = TimelineFieldHints.without(automatic.hints(), used);
            notes.add(new SourceNote(automatic.name(), automatic.doc().getName(), automatic.user().field(),
                    automatic.user().from(), transformNote(automatic.transforms()), null, automatic.by(), null,
                    automatic.suggestions(), hints, contentFields(automatic, hints, used)));
        }
        // Every supported index taken with no form to ask: only those holding the user's events are read, and past
        // about ten the calling model chooses.
        if (all && !context.session().isChat() && sources.size() > MAX_AUTOMATIC_SOURCES) {
            final StringBuilder sb = new StringBuilder().append(sources.size()).append(" Elastic Indexes hold ")
                    .append(entity).append("'s events in the period, more than the ").append(MAX_AUTOMATIC_SOURCES)
                    .append(" a timeline reads unasked. Call again with sources naming those to read (an AGENTS doc "
                            + "at the top of the tree may name a default: ## Sources, - timeline: <index>, ...):");
            for (int i = 0; i < sources.size(); i++) {
                final TimelineOverview.Counted counted = TimelineOverview.count(esql(filters),
                        sources.get(i), timeField(sources.get(i).doc()), period.timeRange(),
                        TimelineOverview.atLeastASecond(deadline), context.stopped());
                sb.append("\n- ").append(sources.get(i).doc().getName()).append(" (").append(sources.get(i).doc()
                        .getUuid()).append("): ").append(counted.events() < 0
                        ? "events not counted"
                        : counted.events() + " event(s)").append(", user field ").append(sources.get(i).userField());
            }
            throw new WorkspaceException(sb.toString());
        }
        if (sources.isEmpty()) {
            final boolean noneRead = !notes.isEmpty() && notes.stream()
                    .allMatch(note -> NullSafe.string(note.leftOut()).startsWith(UnreadableSource.LEFT_OUT));
            final StringBuilder sb = noneRead
                    ? new StringBuilder("No source could be read:")
                    : new StringBuilder("No source holds ").append(entity)
                            .append("'s events in the period with a field holding the user:");
            notes.forEach(note -> sb.append("\n- ").append(note.index()).append(": ").append(note.leftOut()));
            final List<EventRange> ranges = prepared.stream()
                    .map(Prepared::automatic)
                    .filter(automatic -> automatic != null && automatic.user() != null)
                    .map(automatic -> range(context, automatic.name(), automatic.doc(), automatic.user().field(),
                            automatic.values(), deadline, filters))
                    .toList();
            sb.append(TimelineResult.rangesText(ranges, timeZone(request, context).zone()));
            if (!noUser.isEmpty()) {
                final Map<String, Map<String, List<String>>> next = new LinkedHashMap<>();
                noUser.values().forEach(automatic -> next.put(automatic.doc().getName(), automatic.hints()));
                sb.append("\n\n").append(TimelineFieldHints.nextCall(next));
            }
            throw new WorkspaceException(sb.toString());
        }
        // Other sources read: each one with no field holding the user says how to add it.
        noUser.forEach((at, automatic) -> {
            final SourceNote note = notes.get(at);
            notes.set(at, new SourceNote(note.name(), note.index(), null, null, null,
                    TimelineFieldHints.noUserNote(note.index(), automatic.hints()), null, null, List.of()));
        });
        final List<KeyRule> keys = new ArrayList<>(keysOf(kept));
        // A session's key mapped for an index (an AGENTS doc's `session:`, an index plan's EventSource/SessionId)
        // bounds its spans, as the call's span_by would.
        sessions.forEach((i, field) -> {
            if (keys.stream().noneMatch(key -> key.source() == i && key.path().equals(field))) {
                keys.add(new KeyRule(i, field, true));
            }
        });
        return new Plan(sources, notes, chosen, fields, pairsOf(kept, sources, skill), overridesOf(kept, sources,
                skill), keys, noneOfTheirs, filters, period);
    }

    // Of the sources given by their index alone, a doc whose indices are all within another's on the same cluster, or
    // the same as an earlier one's, is left out, said in the notes: the same events aren't read twice.
    private void readOnce(final List<Map<?, ?>> specs, final List<SourceNote> notes) {
        final Map<DocRef, Map<?, ?>> plain = new LinkedHashMap<>();
        for (final Map<?, ?> spec : specs) {
            final String index = text(spec.get(INDEX_KEY));
            if (index != null && spec.size() == 1) {
                try {
                    plain.putIfAbsent(dataSource(index), spec);
                } catch (final RuntimeException e) {
                    // Said when the source is prepared.
                }
            }
        }
        if (plain.size() < 2) {
            return;
        }
        for (final OverlappingIndexes.Skipped skipped : OverlappingIndexes.reduce(indexResolverProvider,
                List.copyOf(plain.keySet())).skipped()) {
            specs.remove(plain.get(skipped.doc()));
            notes.add(new SourceNote(skipped.doc().getName(), skipped.doc().getName(), null, null, null,
                    skipped.why(), null, null, List.of()));
        }
    }

    // An automatic source's index, its fields, and its user field found (or not yet).
    private Prepared prepare(final ToolCallContext context,
                             final Map<?, ?> spec,
                             final String what,
                             final List<String> userFields,
                             final List<String> personFields,
                             final Who who,
                             final List<Transform> logonForms) {
        final String index = text(spec.get(INDEX_KEY));
        if (index == null) {
            throw new WorkspaceException(what + " has no " + INDEX_KEY + ": give its Elastic Index's uuid or name.");
        }
        final DocRef doc = dataSource(index);
        if (!ElasticIndexDoc.TYPE.equals(doc.getType())) {
            throw new WorkspaceException(what + ": " + DataSourceAccess.describe(doc) + " isn't an Elastic Index: "
                                         + "a timeline reads Elastic Indexes only.");
        }
        final String name = NullSafe.nonBlankStringElse(text(spec.get(NAME_KEY)), doc.getName());
        final ElasticKeyStreams.Doc target = target(doc, what);
        if (target.timeField() == null) {
            throw new WorkspaceException(what + ": Elastic Index '" + doc.getName() + "' has no time field, so its "
                                         + "events can't be put in time order.");
        }
        final Map<String, ElasticEql.Field> mapping = target.fields();
        final Map<String, FieldType> types = new LinkedHashMap<>();
        for (final QueryField field : EsqlQueryTool.analysedFields(queryServiceProvider.get(), doc)) {
            types.put(field.getFldName(), field.getFldType());
        }
        final List<String> givenUser = new ArrayList<>();
        NullSafe.consume(text(spec.get(USER_KEY)), givenUser::add);
        givenUser.addAll(userFields);
        // By the person field where a person is given and the index has one, else by the logon ids.
        final Scope scope = PersonScope.resolve(timelineFields, context.session(), doc, who.person(), who.logons(),
                personFields, givenUser, field -> userKey(field, mapping) != null);
        final Found user = scope.usable()
                ? scope.field()
                : null;
        // The ## Fields lines that would make the fields found by a guess the site's.
        final List<String> suggestions = new ArrayList<>();
        if (user != null) {
            NullSafe.consume(user.suggestion(), suggestions::add);
        }
        // Every thing the timeline reads, mapped once for the index: the call's, else found ([TimelineFields]),
        // each with the field every feeding pipeline's plan gives it where they differ.
        final Map<String, Found> mapped = new LinkedHashMap<>();
        checked(spec.get(PROCESS_KEY), mapping, types, what, doc);
        checked(spec.get(TITLE_KEY), mapping, types, what, doc);
        checked(spec.get(OBJECT_KEY), mapping, types, what, doc);
        checked(spec.get(TEXT_KEY), mapping, types, what, doc);
        final Map<String, Object> givenBy = new LinkedHashMap<>();
        givenBy.put(InstructionRules.HOST_FIELD, spec.get(HOST_KEY));
        givenBy.put(InstructionRules.ELEMENT_FIELD, spec.get(ELEMENT_FIELD_KEY));
        givenBy.put(InstructionRules.ACTION_FIELD, spec.get(ACTION_FIELD_KEY));
        givenBy.put(InstructionRules.EVENT_TYPE_FIELD, spec.get(EVENT_TYPE_FIELD_KEY));
        givenBy.put(InstructionRules.APPLICATION_FIELD, spec.get(PROCESS_KEY));
        givenBy.put(InstructionRules.TITLE_FIELD, spec.get(TITLE_KEY));
        givenBy.put(InstructionRules.OBJECT_FIELD, spec.get(OBJECT_KEY));
        givenBy.put(InstructionRules.TEXT_FIELD, spec.get(TEXT_KEY));
        givenBy.put(InstructionRules.SESSION_FIELD, null);
        givenBy.put(TimelineFields.PROCESS_ID, null);
        givenBy.forEach((thing, given) -> NullSafe.consume(mapped(context, doc, thing, given, mapping, types,
                suggestions), found -> mapped.put(thing, found)));
        // The fields the user gave earlier in the chat, for things nothing else names.
        final Map<String, String> answered = TimelineFieldHints.answered(sessionWorkspace(context), doc.getUuid());
        Found userNow = user;
        if (userNow == null && answered.containsKey(InstructionRules.USER_FIELD)
            && userKey(answered.get(InstructionRules.USER_FIELD), mapping) != null) {
            userNow = new Found(answered.get(InstructionRules.USER_FIELD), TimelineFields.Origin.ASKED, null);
        }
        answered.forEach((thing, field) -> {
            if (!InstructionRules.USER_FIELD.equals(thing) && !mapped.containsKey(thing)
                && has(field, mapping, types)) {
                mapped.put(thing, new Found(field, TimelineFields.Origin.ASKED, null));
            }
        });
        if (userNow != null) {
            mapped.put(InstructionRules.USER_FIELD, userNow);
        }
        // The things still unmapped, with the fields whose names have their words, for the calling model (and,
        // asked again in a chat, the user) to give.
        final Set<String> skip = new LinkedHashSet<>(List.of(EqlSequenceResults.STREAM_ID,
                EqlSequenceResults.EVENT_ID));
        NullSafe.consume(target.timeField(), skip::add);
        final List<String> names = new ArrayList<>(mapping.isEmpty()
                ? types.keySet()
                : mapping.keySet());
        final Map<String, List<String>> hints = TimelineFieldHints.unmapped(mapped, names, skip);
        final Automatic automatic = new Automatic(name, doc, mapping, types, userNow == null
                ? null
                : new Found(userKey(userNow.field(), mapping), userNow.origin(), userNow.detail(),
                        userNow.suggestion(), userNow.byPipeline()),
                fieldOf(mapped, InstructionRules.HOST_FIELD), fieldOf(mapped, InstructionRules.ELEMENT_FIELD),
                fieldOf(mapped, InstructionRules.ACTION_FIELD), fieldOf(mapped, InstructionRules.EVENT_TYPE_FIELD),
                fieldOf(mapped, InstructionRules.OBJECT_FIELD),
                new Described(fieldOf(mapped, InstructionRules.APPLICATION_FIELD), fieldOf(mapped,
                        InstructionRules.TITLE_FIELD), checked(spec.get(WINDOW_KEY), mapping, types, what, doc),
                        fieldOf(mapped, InstructionRules.TEXT_FIELD)), userTransforms(spec, what, scope,
                logonForms), scope.usable()
                        ? scope.by()
                        : PersonScope.By.LOGON, scope.usable()
                        ? scope.values()
                        : who.logons(), scope.leftOut(), List.copyOf(suggestions), mapped, hints,
                accountField(context, doc, scope, givenUser, mapping), alsoObject(context, doc, mapped, mapping,
                        types));
        return new Prepared(spec, null, automatic);
    }

    // The other fields the index plans put what an event touched in, where the object's field was found in a plan
    // (not given by the call, a skill or an AGENTS doc, which name the one field): each event takes the first it has
    // a value in (e.g. a sent mail's subject and a moved mail's in two fields, a folder's path in a third).
    private List<String> alsoObject(final ToolCallContext context,
                                    final DocRef doc,
                                    final Map<String, Found> mapped,
                                    final Map<String, ElasticEql.Field> mapping,
                                    final Map<String, FieldType> types) {
        final Found object = mapped.get(InstructionRules.OBJECT_FIELD);
        if (object == null || object.origin() != TimelineFields.Origin.PLAN) {
            return List.of();
        }
        return timelineFields.plannedFields(context.session(), doc, InstructionRules.OBJECT_FIELD,
                        field -> has(field, mapping, types)).stream()
                .filter(field -> !field.equals(object.field()))
                .toList();
    }

    // Read by person id, the field holding the person's logon accounts (the call's or skill's user field, else one
    // found as a logon source's is, [TimelineFields]), for lanes by account; null where none is found, it is the
    // person field itself, or the source is read by logon id.
    private String accountField(final ToolCallContext context,
                                final DocRef doc,
                                final Scope scope,
                                final List<String> givenUser,
                                final Map<String, ElasticEql.Field> mapping) {
        if (!scope.usable() || scope.by() != PersonScope.By.PERSON) {
            return null;
        }
        final String person = userKey(scope.field().field(), mapping);
        return timelineFields.find(context.session(), doc, InstructionRules.USER_FIELD, givenUser,
                        field -> userKey(field, mapping) != null)
                .map(Found::field)
                .filter(field -> !Objects.equals(userKey(field, mapping), person))
                .orElse(null);
    }

    // Where a source maps neither an object nor a title field, the likely fields of those, for the result to name
    // ([TimelineFieldHints#contentFields]); null where it maps either.
    private static List<String> contentFields(final Automatic automatic,
                                              final Map<String, List<String>> hints,
                                              final List<String> used) {
        if (automatic.object() != null || automatic.described().title() != null) {
            return null;
        }
        final Set<String> taken = new LinkedHashSet<>(used);
        automatic.mapped().values().forEach(found -> NullSafe.consume(found, one -> taken.add(one.field())));
        NullSafe.consume(automatic.user(), user -> taken.add(user.field()));
        return TimelineFieldHints.contentFields(hints, textFields(automatic.mapping(), automatic.types()), taken);
    }

    // An index's text and keyword fields, in its order: by its mapping (not a multi-field's subfield, nor a nested
    // field's leaf), else by the types Stroom gives its fields.
    private static List<String> textFields(final Map<String, ElasticEql.Field> mapping,
                                           final Map<String, FieldType> types) {
        if (mapping.isEmpty()) {
            return types.entrySet().stream()
                    .filter(entry -> entry.getValue() == FieldType.TEXT || entry.getValue() == FieldType.KEYWORD)
                    .map(Map.Entry::getKey)
                    .toList();
        }
        return mapping.entrySet().stream()
                .filter(entry -> entry.getValue().multiFieldParent() == null && !entry.getValue().nested()
                                 && (keyword(entry.getValue().nativeType())
                                     || analysed(entry.getValue().nativeType())))
                .map(Map.Entry::getKey)
                .toList();
    }

    // Whether a field of this Elasticsearch type is a keyword, as ElasticNativeTypes reads it (a version too).
    private static boolean keyword(final String nativeType) {
        return ElasticNativeTypes.fieldTypeOf(nativeType) == FieldType.KEYWORD;
    }

    // Whether a field of this Elasticsearch type is analysed text, as ElasticNativeTypes reads it.
    private static boolean analysed(final String nativeType) {
        return ElasticNativeTypes.fieldTypeOf(nativeType) == FieldType.TEXT;
    }

    // One thing's field found by TimelineFields, the call's first; one found by a guess adds its ## Fields line to
    // the suggestions.
    private Found mapped(final ToolCallContext context,
                         final DocRef doc,
                         final String what,
                         final Object given,
                         final Map<String, ElasticEql.Field> mapping,
                         final Map<String, FieldType> types,
                         final List<String> suggestions) {
        final List<String> list = new ArrayList<>();
        NullSafe.consume(text(given), list::add);
        final Optional<Found> found = timelineFields.find(context.session(), doc, what, list,
                field -> has(field, mapping, types));
        found.map(Found::suggestion).ifPresent(suggestions::add);
        return found.orElse(null);
    }

    private static String fieldOf(final Map<String, Found> mapped, final String thing) {
        return NullSafe.get(mapped.get(thing), Found::field);
    }

    // The field holding one thing, found by TimelineFields (for what was done to the person, whose fields aren't
    // suggested for the AGENTS doc).
    private String found(final ToolCallContext context,
                         final DocRef doc,
                         final String what,
                         final Object given,
                         final Map<String, ElasticEql.Field> mapping,
                         final Map<String, FieldType> types) {
        return found(context, doc, what, given, mapping, types, new ArrayList<>());
    }

    // The field holding one thing, found by TimelineFields; one found by a guess adds its ## Fields line to the
    // suggestions.
    private String found(final ToolCallContext context,
                         final DocRef doc,
                         final String what,
                         final Object given,
                         final Map<String, ElasticEql.Field> mapping,
                         final Map<String, FieldType> types,
                         final List<String> suggestions) {
        final List<String> list = new ArrayList<>();
        NullSafe.consume(text(given), list::add);
        final Optional<Found> found = timelineFields.find(context.session(), doc, what, list,
                field -> has(field, mapping, types));
        found.map(Found::suggestion).ifPresent(suggestions::add);
        return found.map(Found::field).orElse(null);
    }

    private static String checked(final Object given,
                                  final Map<String, ElasticEql.Field> mapping,
                                  final Map<String, FieldType> types,
                                  final String what,
                                  final DocRef doc) {
        final String field = text(given);
        if (field != null) {
            checkField(field, mapping, types, what, doc);
        }
        return field;
    }

    private static boolean has(final String field,
                               final Map<String, ElasticEql.Field> mapping,
                               final Map<String, FieldType> types) {
        return mapping.isEmpty()
                ? types.containsKey(field)
                : mapping.containsKey(field) || types.containsKey(field);
    }

    // The field as a key the user can be matched on (a text field's keyword subfield), or null if it can't be one.
    private static String userKey(final String field, final Map<String, ElasticEql.Field> mapping) {
        final ElasticEql.Field mapped = mapping.get(field);
        if (mapped == null) {
            return null;
        }
        if (Set.of("text", "match_only_text").contains(mapped.nativeType())) {
            return mapping.values().stream()
                    .filter(other -> field.equals(other.multiFieldParent()) && "keyword".equals(other.nativeType()))
                    .map(ElasticEql.Field::name)
                    .findFirst()
                    .orElse(null);
        }
        return JoinKeys.kind(mapped.nativeType()) == null
                ? null
                : field;
    }

    // Asks, in one form, for the user field of each automatic source none was found for; over MCP they are left out.
    private void askUserFields(final ToolCall request, final ToolCallContext context, final List<Prepared> prepared) {
        final List<Integer> missing = new ArrayList<>();
        for (int i = 0; i < prepared.size(); i++) {
            if (prepared.get(i).automatic() != null && prepared.get(i).automatic().user() == null
                && !prepared.get(i).automatic().values().isEmpty()) {
                missing.add(i);
            }
        }
        if (missing.isEmpty() || !context.session().isChat() || !context.userQuestions().canAsk()) {
            return;
        }
        final Map<String, Object> properties = new LinkedHashMap<>();
        final Map<String, Integer> byKey = new LinkedHashMap<>();
        for (final int i : missing) {
            final Automatic automatic = prepared.get(i).automatic();
            // The fields whose names have the word first (TimelineFieldHints), then the rest.
            final List<String> choices = new ArrayList<>(NullSafe.list(automatic.hints().get(
                    InstructionRules.USER_FIELD)));
            automatic.mapping().values().stream()
                    .filter(field -> keyword(field.nativeType()))
                    .map(ElasticEql.Field::name)
                    .sorted()
                    .filter(name -> !choices.contains(name))
                    .limit(PROBE_FIELDS)
                    .forEach(choices::add);
            choices.add(LEAVE_OUT);
            final String key = "index_" + (i + 1);
            byKey.put(key, i);
            properties.put(key, Map.of("type", "string", "title", automatic.doc().getName() + ": the field holding "
                                                                  + "the user", "enum", choices, "default",
                    LEAVE_OUT));
        }
        final ElicitResult answer = context.formTitled("User fields").userQuestions()
                .ask(ToolName.ACTIVITY_TIMELINE.id(),
                UserQuestions.formCallId(request.id(),
                USER_FIELDS_FORM), "No field holding the user was found in these indexes (from the call, an AGENTS "
                                   + "doc's ## Fields, a field convention or the index's documentation). Which is "
                                   + "it?", Map.of("type", "object", "properties", properties));
        McpElicitations.unlessSentInstead(answer, "Which field holds the user", ToolName.ACTIVITY_TIMELINE.id(), "");
        if (answer.action() != ElicitResult.Action.ACCEPT) {
            return;
        }
        final Map<String, Object> content = NullSafe.map(answer.content());
        byKey.forEach((key, i) -> {
            final String field = content.get(key) == null
                    ? null
                    : String.valueOf(content.get(key));
            final Automatic automatic = prepared.get(i).automatic();
            if (field != null && !LEAVE_OUT.equals(field) && userKey(field, automatic.mapping()) != null) {
                prepared.set(i, new Prepared(prepared.get(i).spec(), null, automatic.withUser(asked(automatic,
                        InstructionRules.USER_FIELD, userKey(field, automatic.mapping()), context))));
            }
        });
    }

    // A field the user gave in a form: kept for the chat's later calls, with the ## Fields line to offer.
    private Found asked(final Automatic automatic,
                        final String thing,
                        final String field,
                        final ToolCallContext context) {
        TimelineFieldHints.keep(sessionWorkspace(context), automatic.doc().getUuid(), List.of(),
                Map.of(thing, field));
        final Found found = new Found(field, TimelineFields.Origin.ASKED, null);
        String folder = null;
        try {
            folder = agentInstructions.folderOf(automatic.doc());
        } catch (final RuntimeException e) {
            LOGGER.debug(() -> "Unable to find the folder of " + automatic.doc(), e);
        }
        return found.withSuggestion(TimelineFields.suggestion(thing, found, folder));
    }

    // A later call in a chat that still leaves an automatic source's user or event type field unmapped, after the
    // result named the likely fields (TimelineFieldHints): those fields put to the user in one form; over MCP, or with
    // no form, the result names them again.
    private void askHintedFields(final ToolCall request,
                                 final ToolCallContext context,
                                 final List<Prepared> prepared) {
        if (!context.session().isChat()) {
            return;
        }
        final SessionWorkspace workspace = sessionWorkspace(context);
        final Map<String, Object> properties = new LinkedHashMap<>();
        final Map<String, int[]> byKey = new LinkedHashMap<>();
        final Map<String, String> thingOf = new LinkedHashMap<>();
        for (int i = 0; i < prepared.size(); i++) {
            final Automatic automatic = prepared.get(i).automatic();
            if (automatic == null) {
                continue;
            }
            final Set<String> hinted = TimelineFieldHints.hinted(workspace, automatic.doc().getUuid());
            for (final String thing : TimelineFieldHints.ASKED) {
                final List<String> likely = NullSafe.list(automatic.hints().get(thing));
                if (likely.isEmpty() || !hinted.contains(thing)
                    || (InstructionRules.USER_FIELD.equals(thing) && automatic.user() != null)) {
                    continue;
                }
                final List<String> choices = new ArrayList<>(likely);
                choices.add(LEAVE_OUT);
                final String key = "index_" + (i + 1) + "_" + thing.replace(' ', '_');
                byKey.put(key, new int[]{i});
                thingOf.put(key, thing);
                properties.put(key, Map.of("type", "string", "title", automatic.doc().getName() + ": the field "
                                                                    + "holding the " + thing, "enum", choices,
                        "default", likely.getFirst()));
            }
        }
        if (properties.isEmpty() || !context.userQuestions().canAsk()) {
            return;
        }
        final ElicitResult answer = context.formTitled("Field meanings").userQuestions()
                .ask(ToolName.ACTIVITY_TIMELINE.id(),
                UserQuestions.formCallId(request.id(),
                HINTED_FIELDS_FORM), "Nothing names these fields (the call, an AGENTS doc's ## Fields, an index "
                                     + "plan, the index's documentation or a convention). Which are they?",
                Map.of("type", "object", "properties", properties));
        McpElicitations.unlessSentInstead(answer, "Which fields hold these", ToolName.ACTIVITY_TIMELINE.id(), "");
        if (answer.action() != ElicitResult.Action.ACCEPT) {
            return;
        }
        final Map<String, Object> content = NullSafe.map(answer.content());
        byKey.forEach((key, at) -> {
            final Object given = content.get(key);
            final String field = given == null
                    ? null
                    : String.valueOf(given);
            final Automatic automatic = prepared.get(at[0]).automatic();
            if (field == null || LEAVE_OUT.equals(field)) {
                return;
            }
            final String thing = thingOf.get(key);
            if (InstructionRules.USER_FIELD.equals(thing)) {
                if (userKey(field, automatic.mapping()) != null) {
                    prepared.set(at[0], new Prepared(prepared.get(at[0]).spec(), null, automatic.withUser(asked(
                            automatic, thing, userKey(field, automatic.mapping()), context))));
                }
            } else if (has(field, automatic.mapping(), automatic.types())) {
                prepared.set(at[0], new Prepared(prepared.get(at[0]).spec(), null, automatic.withEventType(asked(
                        automatic, thing, field, context))));
            }
        });
    }

    // The first of the user's events in an automatic source, with its keyword fields: whether there are any (the
    // user field matched exactly, or with the transforms asked for), and which field holds the EventDetail element
    // where none was named. Null if the user has none there. No other written form is ever tried unasked: a
    // transform is a script over every event in the period, and another domain's account may be someone else's.
    private Probed probe(final ToolCallContext context,
                         final Automatic automatic,
                         final Period period,
                         final Instant deadline,
                         final SourceFilters filters) {
        final String userField = automatic.user().field();
        final List<String> fields = new ArrayList<>(automatic.mapping().values().stream()
                .filter(field -> keyword(field.nativeType()))
                .map(ElasticEql.Field::name)
                .filter(name -> !name.equals(userField))
                .sorted()
                .limit(PROBE_FIELDS)
                .toList());
        final Source source = automatic.source(automatic.transforms(), List.of());
        final List<Map<String, String>> rows;
        try {
            rows = TimelineReader.sample(keyStreams(filters), source, period.timeRange(), fields,
                    PROBE_EVENTS, deadline, context.stopped());
        } catch (final PermissionException e) {
            throw new WorkspaceException("You can't use Elastic Index '" + automatic.doc().getName() + "'.");
        }
        if (rows.isEmpty()) {
            return null;
        }
        return new Probed(automatic.element() != null
                ? automatic.element()
                : elementField(rows, fields));
    }

    // Where a source read by logon id, exactly, has none of them: the hint that logon_forms would match other written
    // forms, at a cost (no search is made for them). Null where that wouldn't help: read by person id, with
    // transforms already, or a user field that isn't text.
    private static String formsHint(final Automatic automatic) {
        if (automatic.by() != PersonScope.By.LOGON || !automatic.transforms().isEmpty()
            || JoinKeys.kind(automatic.mapping().get(automatic.user().field()).nativeType()) != JoinKeys.Kind.TEXT) {
            return null;
        }
        return "If logons are written with a domain or as an email in '" + automatic.doc().getName() + "', and the "
               + "user says so, give " + LOGON_FORMS_ARG + " [strip_domain] (slower: a script runs over every event "
               + "in the period), or the exact forms in " + LOGON_IDS_ARG;
    }

    // What a source's note says of the transforms its user field was matched with, or null for none.
    private static String transformNote(final List<Transform> transforms) {
        return transforms.isEmpty()
                ? null
                : "matched with " + String.join(", ", transforms.stream()
                        .map(transform -> transform.name().toLowerCase(Locale.ROOT))
                        .toList()) + ": " + SCRIPTED;
    }

    // The transforms of an automatic source's user field: the source's own, else, read by logon id, the call's
    // logon_forms; none by default.
    private static List<Transform> userTransforms(final Map<?, ?> spec,
                                                  final String what,
                                                  final Scope scope,
                                                  final List<Transform> logonForms) {
        final List<Transform> own = transforms(spec.get(TRANSFORM_KEY), what);
        if (!own.isEmpty()) {
            return own;
        }
        final boolean byLogon = !scope.usable() || scope.by() == PersonScope.By.LOGON;
        return byLogon
                ? logonForms
                : List.of();
    }

    // The call's logon_forms: strip_domain and lowercase only.
    private static List<Transform> logonForms(final ToolCall request) {
        return PersonScope.logonForms(argsMap(request).get(LOGON_FORMS_ARG));
    }

    // A source's first and last events of the values filtered on, at any time (one aggregate), for a period with
    // none of them, so the agent needn't hunt for the range; nothing known where the source can't be asked.
    private EventRange range(final ToolCallContext context,
                             final String name,
                             final DocRef doc,
                             final String field,
                             final List<String> values,
                             final Instant deadline,
                             final SourceFilters filters) {
        final String timeField;
        try {
            timeField = keyStreamsProvider.get().target(List.of(doc)).docs().getFirst().timeField();
        } catch (final RuntimeException e) {
            return new EventRange(name, null, null, -1, NullSafe.nonBlankStringElse(e.getMessage(), "its index "
                                                                                                   + "can't be read"));
        }
        if (timeField == null || values.isEmpty()) {
            return new EventRange(name, null, null, -1, "it has no time field");
        }
        final String time = "`" + timeField.replace("`", "``") + "`";
        final ExpressionOperator filter = ExpressionOperator.builder()
                .addTerm(ExpressionTerm.builder().field(field).condition(Condition.IN).value(String.join(",", values))
                        .build())
                .build();
        try {
            final Duration left = Duration.between(Instant.now(), deadline);
            final ElasticEsql.Result result = esql(filters).query(ElasticEsql.Request.builder()
                    .index(doc)
                    .pipeline("| STATS first_seen = MIN(" + time + "), last_seen = MAX(" + time + "), "
                              + "events = COUNT(*)")
                    .filter(filter)
                    .limit(1)
                    .timeLimit(left.isNegative()
                            ? Duration.ofSeconds(1)
                            : left)
                    .stopped(context.stopped())
                    .build());
            if (result.rows().isEmpty()) {
                return new EventRange(name, null, null, 0, null);
            }
            final List<Object> row = result.rows().getFirst();
            final long events = row.size() > 2 && row.get(2) instanceof final Number number
                    ? number.longValue()
                    : 0;
            return new EventRange(name, events == 0
                    ? null
                    : text(row.get(0)), events == 0
                    ? null
                    : text(row.get(1)), events, null);
        } catch (final ElasticEsql.Refusal refusal) {
            if (refusal.reason() == ElasticEsql.Reason.STOPPED) {
                throw new TaskTerminatedException();
            }
            return new EventRange(name, null, null, -1, NullSafe.nonBlankStringElse(refusal.getMessage(),
                    refusal.reason().name()));
        } catch (final RuntimeException e) {
            return new EventRange(name, null, null, -1, NullSafe.nonBlankStringElse(e.getMessage(),
                    e.getClass().getSimpleName()));
        }
    }

    // The field whose values are nearly all EventDetail elements, if one is.
    private static String elementField(final List<Map<String, String>> rows, final List<String> fields) {
        for (final String field : fields) {
            int values = 0;
            int elements = 0;
            for (final Map<String, String> row : rows) {
                final String value = row.get(field);
                if (value != null) {
                    values++;
                    if (EventXmlClassifier.isElement(value)) {
                        elements++;
                    }
                }
            }
            if (values >= 3 && elements >= ELEMENT_SHARE * values) {
                return field;
            }
        }
        return null;
    }

    // The index fields a source's span_by names, fetched so they are keys of its events.
    private static List<String> spanFields(final Map<?, ?> spec, final Map<String, ElasticEql.Field> mapping) {
        return spanBy(spec).stream().filter(mapping::containsKey).toList();
    }

    // The index fields fetched so they are keys of a source's events: those its span_by names, those a period's key
    // may name (a part of its type_roles' keys, or of a well-known kind's default key, that is a field of the index),
    // so a flat index's periods pair by them (`by Site, Zone`); its category fields, so its spans merge by category
    // (a thematic span, [ThematicSpans]); and its command-line field, a command's text.
    private static List<String> keyFields(final Map<?, ?> spec, final Map<String, ElasticEql.Field> mapping) {
        final List<String> out = new ArrayList<>(spanFields(spec, mapping));
        categoryFields(mapping).stream().filter(field -> !out.contains(field)).forEach(out::add);
        NullSafe.consume(commandField(mapping), field -> {
            if (!out.contains(field)) {
                out.add(field);
            }
        });
        final List<String> keys = new ArrayList<>();
        TimelinePeriod.KINDS.forEach(kind -> keys.add(TimelinePeriod.defaultKey(kind)));
        if (spec.get(TYPE_ROLES_KEY) instanceof final Map<?, ?> given) {
            given.values().forEach(role -> TimelinePeriod.parse(String.valueOf(role)).ifPresent(named ->
                    keys.add(named.period().effectiveKey())));
        }
        for (final String key : keys) {
            for (final List<String> part : TimelinePeriod.parts(key)) {
                part.stream()
                        .filter(field -> !TimelinePeriod.HOST.equalsIgnoreCase(field) && mapping.containsKey(field)
                                         && !out.contains(field))
                        .forEach(out::add);
            }
        }
        return out;
    }

    /// @param mapping An index's fields.
    /// @return Its fields naming a category (`Category`, `url.category`: their last part, as [ThematicSpans] reads a
    /// key), in the mapping's order; never those under `event.`, the Elastic Common Schema's own kinds of event.
    static List<String> categoryFields(final Map<String, ElasticEql.Field> mapping) {
        return mapping.keySet().stream()
                .filter(field -> !field.toLowerCase(Locale.ROOT).startsWith("event."))
                .filter(field -> "category".equals(lastPart(field)))
                .toList();
    }

    /// @param mapping An index's fields.
    /// @return Its field holding a process's command line (its last part `command` or `command line`, in any case
    /// and separated or not: `Command`, `CommandLine`, `process.command_line`), the first in the mapping's order;
    /// null for none.
    static String commandField(final Map<String, ElasticEql.Field> mapping) {
        return mapping.keySet().stream()
                .filter(field -> {
                    final String last = lastPart(field).replaceAll("[_\\-\\s]", "");
                    return "command".equals(last) || "commandline".equals(last);
                })
                .findFirst()
                .orElse(null);
    }

    // A field's name's last part, lower case: after its last dot or slash.
    private static String lastPart(final String field) {
        return field.toLowerCase(Locale.ROOT).replaceAll(".*[/.]", "");
    }

    private static List<String> spanBy(final Map<?, ?> spec) {
        final Object given = spec.get(SPAN_BY_KEY);
        final List<?> items = given instanceof final List<?> list
                ? list
                : given == null
                        ? List.of()
                        : List.of(String.valueOf(given).split(","));
        final List<String> out = new ArrayList<>();
        for (final Object item : items) {
            final String key = text(item);
            if (key != null && !out.contains(key)) {
                out.add(key);
            }
        }
        return out;
    }

    // The keys each source's call gives spans to be bounded by.
    private static List<KeyRule> keysOf(final List<Map<?, ?>> specs) {
        final List<KeyRule> keys = new ArrayList<>();
        for (int i = 0; i < specs.size(); i++) {
            for (final String key : spanBy(specs.get(i))) {
                keys.add(new KeyRule(i, key, true));
            }
        }
        return keys;
    }

    // Each source's pairs: the skill's Event chains first, then the call's.
    private static List<PairRule> pairsOf(final List<Map<?, ?>> specs,
                                          final List<Source> sources,
                                          final SkillInUse skill) {
        final List<PairRule> pairs = new ArrayList<>();
        if (skill != null) {
            for (final Entry entry : skill.chains().entries()) {
                if (entry.isPair()) {
                    for (int i = 0; i < sources.size(); i++) {
                        if (entry.appliesTo(sources.get(i).name()) || entry.appliesTo(sources.get(i).doc()
                                .getName())) {
                            pairs.add(new PairRule(i, entry.start(), entry.end(), entry.by(), entry.label(),
                                    Origin.SKILL, 1));
                        }
                    }
                }
            }
        }
        for (int i = 0; i < specs.size(); i++) {
            if (specs.get(i).get(PAIRS_KEY) instanceof final List<?> list) {
                for (final Object item : list) {
                    if (!(item instanceof final Map<?, ?> pair) || text(pair.get(START_KEY)) == null
                        || text(pair.get(END_KEY)) == null) {
                        throw new WorkspaceException("Source " + (i + 1) + "'s " + PAIRS_KEY + " is a list of "
                                                     + "{start, end, by, label}.");
                    }
                    pairs.add(new PairRule(i, text(pair.get(START_KEY)), text(pair.get(END_KEY)),
                            text(pair.get(BY_KEY)), text(pair.get(LABEL_KEY)), Origin.CALL, 1));
                }
            }
        }
        return pairs;
    }

    // Each source's types given a role: the skill's Event chains, then the call's type_roles (the user's own).
    private static Map<Integer, Map<String, RoleOverride>> overridesOf(final List<Map<?, ?>> specs,
                                                                       final List<Source> sources,
                                                                       final SkillInUse skill) {
        final Map<Integer, Map<String, RoleOverride>> out = new LinkedHashMap<>();
        if (skill != null) {
            for (final Entry entry : skill.chains().entries()) {
                if (!entry.isPair()) {
                    for (int i = 0; i < sources.size(); i++) {
                        if (entry.appliesTo(sources.get(i).name()) || entry.appliesTo(sources.get(i).doc()
                                .getName())) {
                            out.computeIfAbsent(i, k -> new LinkedHashMap<>()).put(entry.type(),
                                    RoleOverride.of(entry.role(), "skill"));
                        }
                    }
                }
            }
        }
        for (int i = 0; i < specs.size(); i++) {
            for (final Map.Entry<String, String> typeRole : typeRoles(specs.get(i), i).entrySet()) {
                out.computeIfAbsent(i, k -> new LinkedHashMap<>()).put(typeRole.getKey(),
                        RoleOverride.of(typeRole.getValue(), "call"));
            }
        }
        return out;
    }

    private static Map<String, String> typeRoles(final Map<?, ?> spec, final int i) {
        final Object given = spec.get(TYPE_ROLES_KEY);
        final Map<String, String> out = new LinkedHashMap<>();
        if (given == null) {
            return out;
        }
        if (!(given instanceof final Map<?, ?> map)) {
            throw new WorkspaceException("Source " + (i + 1) + "'s " + TYPE_ROLES_KEY + " is {\"<type>\": \"<role>\"}, "
                                         + "each role one of " + String.join(", ", EventChains.ROLES) + ".");
        }
        map.forEach((type, role) -> {
            final TimelinePeriod.RoleText named = TimelinePeriod.role(String.valueOf(role)).orElse(null);
            if (named == null) {
                throw new WorkspaceException("Source " + (i + 1) + ": '" + role + "' isn't a role: give one of "
                                             + String.join(", ", TimelineRoles.ASKED_ROLES) + ".");
            }
            out.put(String.valueOf(type).strip(), named.text());
        });
        return out;
    }

    // ------------------------------------------------------------------------------------------------
    // Classifying

    // The automatic sources' events' Events XML, read by StreamId and EventId, only for what the index doesn't map: an
    // event whose role its index doesn't settle (no element for the schema's
    // table, and no event code the call, a skill, its catalogue or an AGENTS doc gives a role), in time order up to
    // the cap, so the schema's table reads its element and Action from the XML before its code is classified; and,
    // characterising, an event of a typed source with no content mapped (its object, title or text), spread over the
    // period up to characteriseMaxItems. Each path read is named with its index, to add to the index plan.
    // Reading each event's (the call's read_events_xml each), every other event's XML is read too, in time order after
    // those, within the cap, each event classified from its own.
    private XmlOutcome readXml(final ToolCallContext context,
                               final AiWorkspaceConfig config,
                               final List<Source> sources,
                               final Read read,
                               final Map<Integer, Fields> fields,
                               final TypeRoleLookup roles,
                               final boolean characterising,
                               final XmlReads reads,
                               final Collection<List<String>> xmlPaths,
                               final EventsXml mode) {
        final List<Event> forType = new ArrayList<>();
        final Map<Integer, List<Event>> forContent = new LinkedHashMap<>();
        final List<Event> typedToo = new ArrayList<>();
        for (final Event event : read.events()) {
            final Source source = sources.get(event.source());
            if (!source.automatic() || number(event.streamId()) == null || number(event.eventId()) == null) {
                continue;
            }
            final Fields found = fields.getOrDefault(event.source(), Fields.NONE);
            final Map<String, String> extra = read.extras().getOrDefault(event.id(), Map.of());
            if (!typedByIndex(found, extra, roles, event)) {
                forType.add(event);
                continue;
            }
            if (mode == EventsXml.EACH) {
                typedToo.add(event);
            }
            if (characterising && event.object() == null && event.title() == null && event.text() == null) {
                forContent.computeIfAbsent(event.source(), k -> new ArrayList<>()).add(event);
            }
        }
        if (forType.isEmpty() && forContent.isEmpty() && typedToo.isEmpty()) {
            return new XmlOutcome(EventXmlFacts.NONE, XmlRead.none(mode), List.of());
        }
        forType.sort(Comparator.comparingLong(Event::time));
        final List<Event> toRead = sampledByCode(forType, read, fields);
        final int cap = Math.max(0, config.getTimelineMaxXmlEvents());
        final Map<Long, List<Long>> ids = new TreeMap<>();
        final Set<String> seen = new LinkedHashSet<>();
        final Map<Integer, Integer> typeRead = new LinkedHashMap<>();
        final List<Event> inOrder = new ArrayList<>(toRead);
        inOrder.addAll(restOfCodes(forType, toRead, read, fields));
        // Those the index types are read last, not for their type's paths (it holds them).
        final int forTypeCount = inOrder.size();
        typedToo.sort(Comparator.comparingLong(Event::time));
        inOrder.addAll(typedToo);
        for (int i = 0; i < inOrder.size() && seen.size() < cap; i++) {
            final Event event = inOrder.get(i);
            if (seen.add(event.streamId() + ":" + event.eventId())) {
                ids.computeIfAbsent(number(event.streamId()), k -> new ArrayList<>()).add(number(event.eventId()));
                if (i < forTypeCount) {
                    typeRead.merge(event.source(), 1, Integer::sum);
                }
            }
        }
        // Past the cap: only those needed to classify (a code's sample, or an event with no code); the rest of a
        // code's events are classified by it whatever. Reading each event's: every event not read.
        final List<Event> wanted = mode == EventsXml.EACH
                ? inOrder
                : toRead;
        final int pastCap = (int) wanted.stream()
                .map(event -> event.streamId() + ":" + event.eventId())
                .distinct()
                .filter(key -> !seen.contains(key))
                .count();
        final int budget = Math.max(0, config.getCharacteriseMaxItems());
        final Map<Integer, Integer> contentRead = new LinkedHashMap<>();
        for (final Map.Entry<Integer, List<Event>> source : forContent.entrySet()) {
            final List<Event> events = source.getValue().stream().sorted(Comparator.comparingLong(Event::time))
                    .toList();
            // Spread over the period, so the budget doesn't go on its first hours.
            final double step = events.size() <= budget
                    ? 1
                    : (double) events.size() / Math.max(1, budget);
            for (double at = 0; at < events.size() && contentRead.getOrDefault(source.getKey(), 0) < budget;
                 at += step) {
                final Event event = events.get((int) at);
                if (seen.add(event.streamId() + ":" + event.eventId())) {
                    ids.computeIfAbsent(number(event.streamId()), k -> new ArrayList<>())
                            .add(number(event.eventId()));
                    contentRead.merge(source.getKey(), 1, Integer::sum);
                }
            }
        }
        final List<XmlPaths> paths = new ArrayList<>();
        typeRead.forEach((i, count) -> paths.add(new XmlPaths(sources.get(i).name(), sources.get(i).doc().getName(),
                unmappedTypePaths(fields.getOrDefault(i, Fields.NONE)), count)));
        contentRead.forEach((i, count) -> paths.add(new XmlPaths(sources.get(i).name(),
                sources.get(i).doc().getName(), unmappedContentPaths(sources.get(i)), count)));
        // The events whose XML was read for their fields, or an earlier run read, aren't read again.
        final XmlFactsRead xml = readThrough(context, config, reads, ids, xmlPaths, "", null);
        return new XmlOutcome(xml.facts(), new XmlRead(seen.size() + pastCap, xml.facts().size(),
                xml.read().missing(), xml.read().unreadable(), pastCap, xml.read().notAllowed(), cap, mode), paths);
    }

    // The events whose XML is needed for their type, in the order read: of each unsettled event code, a few events
    // spread over the period (the first round of every code first, so the cap reaches every code), as the code is
    // classified once from them and applied to all its events; between the rounds, every event with no code, each
    // read for itself.
    private static List<Event> sampledByCode(final List<Event> forType,
                                             final Read read,
                                             final Map<Integer, Fields> fields) {
        final Map<Integer, Map<String, List<Event>>> byCode = new LinkedHashMap<>();
        final List<Event> uncoded = new ArrayList<>();
        for (final Event event : forType) {
            final Fields found = fields.getOrDefault(event.source(), Fields.NONE);
            final String code = found.eventType() == null
                    ? null
                    : read.extras().getOrDefault(event.id(), Map.of()).get(found.eventType());
            if (NullSafe.isBlankString(code)) {
                uncoded.add(event);
            } else {
                byCode.computeIfAbsent(event.source(), k -> new LinkedHashMap<>())
                        .computeIfAbsent(code, k -> new ArrayList<>()).add(event);
            }
        }
        final List<List<Event>> samples = new ArrayList<>();
        byCode.values().forEach(codes -> codes.values().forEach(events -> samples.add(spread(events,
                XML_EVENTS_PER_CODE))));
        final List<Event> out = new ArrayList<>();
        samples.forEach(sample -> out.add(sample.getFirst()));
        out.addAll(uncoded);
        for (int round = 1; round < XML_EVENTS_PER_CODE; round++) {
            for (final List<Event> sample : samples) {
                if (sample.size() > round) {
                    out.add(sample.get(round));
                }
            }
        }
        return out;
    }

    // The rest of the coded events, in time order: their XML read after every code's sample, while the cap allows,
    // not to classify them (their code is) but for the keys only it holds (e.g. a window's handle in Data, which a
    // pair is inferred by).
    private static List<Event> restOfCodes(final List<Event> forType,
                                           final List<Event> sampled,
                                           final Read read,
                                           final Map<Integer, Fields> fields) {
        final Set<Event> taken = Collections.newSetFromMap(new IdentityHashMap<>());
        taken.addAll(sampled);
        final List<Event> out = new ArrayList<>();
        for (final Event event : forType) {
            final Fields found = fields.getOrDefault(event.source(), Fields.NONE);
            final String code = found.eventType() == null
                    ? null
                    : read.extras().getOrDefault(event.id(), Map.of()).get(found.eventType());
            if (!taken.contains(event) && NullSafe.isNonBlankString(code)) {
                out.add(event);
            }
        }
        return out;
    }

    // At most the given number of the events (in time order), spread from the first to the last.
    private static List<Event> spread(final List<Event> events, final int most) {
        if (events.size() <= most) {
            return events;
        }
        final List<Event> out = new ArrayList<>(most);
        for (int i = 0; i < most; i++) {
            out.add(events.get((int) Math.round((double) i * (events.size() - 1) / Math.max(1, most - 1))));
        }
        return out;
    }

    // True if the index's fields settle the event's role: its element (and Action) for the schema's table, or an
    // event code something gives a role.
    // The paths of an event's type the source's index doesn't map, to add to its plan so the timeline reads them from
    // the index: not TypeId where its index holds it.
    /// The content paths read from the Events XML that the source has no field for: those of what an event
    /// touched where it has no object field, the title's where it has no title field, the command line's where it
    /// has no application field (not every path named as unmapped where the index holds the subject).
    ///
    /// @param source The source.
    /// @return The paths; empty where it has a field for each, and its events simply hold none of them.
    static List<String> unmappedContentPaths(final Source source) {
        final List<String> unmapped = new ArrayList<>();
        for (final String path : CONTENT_PATHS) {
            final boolean mapped = path.endsWith("/Title")
                    ? source.titleField() != null
                    : path.equals("EventDetail/Process/Command")
                            ? source.processField() != null
                            : !source.objectFields().isEmpty();
            if (!mapped) {
                unmapped.add(path);
            }
        }
        return List.copyOf(unmapped);
    }

    static List<String> unmappedTypePaths(final Fields fields) {
        final List<String> unmapped = new ArrayList<>();
        if (fields.eventType() == null) {
            unmapped.add(TYPE_PATHS.get(0));
        }
        if (fields.element() == null) {
            unmapped.add(TYPE_PATHS.get(1));
        }
        if (fields.action() == null) {
            unmapped.add(TYPE_PATHS.get(2));
        }
        return unmapped.isEmpty()
                ? TYPE_PATHS
                : List.copyOf(unmapped);
    }

    private static boolean typedByIndex(final Fields fields,
                                        final Map<String, String> extra,
                                        final TypeRoleLookup roles,
                                        final Event event) {
        if (fields.element() != null && EventXmlClassifier.isElement(extra.get(fields.element()))) {
            return true;
        }
        final String code = fields.eventType() == null
                ? null
                : extra.get(fields.eventType());
        return NullSafe.isNonBlankString(code) && roles.settles(event.source(), event.streamId(), code);
    }

    // Where each event read came from: the streams' meta (their parents, to count each event once) and producing
    // pipelines, one batched lookup; null where no source has StreamIds, or they can't be looked up.
    private Provenance provenance(final ToolCallContext context, final List<Source> sources, final Read read) {
        final Set<Long> streams = new LinkedHashSet<>();
        for (final Event event : read.events()) {
            if (sources.get(event.source()).hasStreamIds()) {
                NullSafe.consume(number(event.streamId()), streams::add);
            }
        }
        if (streams.isEmpty()) {
            return null;
        }
        context.progress().report("Looking up where " + streams.size() + " stream(s) came from");
        try {
            return streamProvenanceProvider.get().of(streams);
        } catch (final RuntimeException e) {
            LOGGER.debug(() -> LogUtil.message("The streams' provenance wasn't looked up: {}", e.getMessage()), e);
            return null;
        }
    }

    // For the sources whose feeding pipelines' plans differ: the pipeline that indexed each Events stream read into
    // each one's index: its producing pipeline where that is one of the index's feeding pipelines, else the one its
    // tasks or the processor filters trace it to (once per stream), among the feeding pipelines whose plans the user
    // can view.
    private BiFunction<Integer, Long, Indexed> indexedBy(final ToolCallContext context,
                                                       final List<Source> sources,
                                                       final List<Event> events,
                                                       final Provenance provenance) {
        final Map<Integer, Map<Long, Indexed>> bySource = new LinkedHashMap<>();
        for (int i = 0; i < sources.size(); i++) {
            final Source source = sources.get(i);
            if (source.varied().isEmpty()) {
                continue;
            }
            final List<DocRef> feeding = feedingPipelines(source.doc());
            final Set<String> feedingUuids = new LinkedHashSet<>();
            feeding.forEach(pipeline -> feedingUuids.add(pipeline.getUuid()));
            final Map<Long, Indexed> indexed = new LinkedHashMap<>();
            final Set<Long> untraced = new LinkedHashSet<>();
            for (final Event event : events) {
                final Long streamId = number(event.streamId());
                if (event.source() != i || streamId == null || indexed.containsKey(streamId)) {
                    continue;
                }
                final DocRef producing = pipelineOf(provenance, streamId);
                if (producing != null && feedingUuids.contains(producing.getUuid())) {
                    indexed.put(streamId, new Indexed(producing, StreamFields.BY_STREAM));
                } else {
                    untraced.add(streamId);
                }
            }
            if (!untraced.isEmpty() && !feeding.isEmpty()) {
                context.progress().report("Tracing " + untraced.size() + " stream(s) to the pipelines indexing "
                                          + source.doc().getName());
                final IndexingTrace.Traced traced = indexingTraceProvider.get().trace(untraced, feeding);
                traced.byTasks().forEach((stream, pipeline) -> indexed.put(stream, new Indexed(pipeline,
                        StreamFields.BY_TASKS)));
                traced.byFilters().forEach((stream, pipeline) -> indexed.put(stream, new Indexed(pipeline,
                        StreamFields.BY_FILTERS)));
            }
            bySource.put(i, indexed);
        }
        return (source, streamId) -> streamId == null
                ? null
                : bySource.getOrDefault(source, Map.of()).get(streamId);
    }

    // The pipelines feeding an index whose plans the user can view.
    private List<DocRef> feedingPipelines(final DocRef index) {
        try {
            final DataSourceDocumentation.FeedingPlans plans = dataSourceDocumentationProvider.get()
                    .feedingPlans(index);
            return NullSafe.list(NullSafe.get(plans, DataSourceDocumentation.FeedingPlans::pipelines)).stream()
                    .filter(pipeline -> plans.plans().containsKey(pipeline) && documentAccess.canView(pipeline))
                    .toList();
        } catch (final RuntimeException e) {
            LOGGER.debug(() -> LogUtil.message("The pipelines feeding {} weren't read: {}", index, e.getMessage()),
                    e);
            return List.of();
        }
    }

    // What the events' Events XML gives (their classification, their values at the paths), read only for the events
    // neither an earlier run nor an earlier step of this one read, as the user (where they may view data), each read
    // kept for the next run; the progress says how many were reused.
    private XmlFactsRead readThrough(final ToolCallContext context,
                                     final AiWorkspaceConfig config,
                                     final XmlReads reads,
                                     final Map<Long, List<Long>> ids,
                                     final Collection<List<String>> xmlPaths,
                                     final String forWhat,
                                     final String purpose) {
        final TimelineXmlCache cache = reads.cache();
        final TimelineXmlCache.Lookup lookup = cache.lookup(ids, xmlPaths);
        final int wanted = lookup.wanted();
        final int toRead = lookup.toRead();
        final int known = wanted - toRead;
        if (toRead == 0 && lookup.reused() > 0) {
            context.progress().report("Reusing what the Events XML of " + wanted + " event(s)" + forWhat + " gave "
                                      + "on an earlier run");
        } else if (lookup.reused() > 0) {
            context.progress().report("Reading the Events XML of " + toRead + " of " + wanted + " event(s)" + forWhat
                                      + "; " + lookup.reused() + " reused from an earlier run");
        } else {
            context.progress().report("Reading the Events XML of " + wanted + " event(s)" + forWhat);
        }
        final IntConsumer counted = count -> context.progress().report("Read the Events XML of " + (known + count)
                                                                       + " of " + wanted + " event(s)" + forWhat);
        final TimelineEventXml.Read read;
        if (toRead == 0) {
            read = new TimelineEventXml.Read(Map.of(), 0, 0, 0, true);
        } else if (purpose == null) {
            read = eventXml.read(context.session(), lookup.unread(), config.getMaxEventBytes(), context.stopped(),
                    counted);
        } else {
            read = eventXml.read(context.session(), lookup.unread(), config.getMaxEventBytes(), context.stopped(),
                    counted, purpose);
        }
        final EventXmlFacts facts = cache.complete(lookup, read.xml(), xmlPaths);
        reads.keep();
        return new XmlFactsRead(facts, read);
    }

    // The pipeline that produced a stream, named where the user can read it; null where it isn't known.
    private static DocRef pipelineOf(final Provenance provenance, final Long streamId) {
        if (provenance == null || streamId == null) {
            return null;
        }
        return provenance.pipelineOf(streamId).map(PipelineFacts::pipeline).orElse(null);
    }

    // A thing's event-logging paths, for reading it from an event's Events XML: its convention's, else those an
    // index plan may map it from; none for a thing with no path.
    private static List<String> schemaPaths(final String thing) {
        final String convention = TimelineFields.CONVENTION_PATHS.get(thing);
        return convention != null
                ? List.of(convention)
                : TimelineFields.PLAN_PATHS.getOrDefault(thing, List.of());
    }

    // The raw stream a stream was translated from; null where it isn't known.
    private static Long parentOf(final Provenance provenance, final Long streamId) {
        if (provenance == null || streamId == null) {
            return null;
        }
        return NullSafe.get(provenance.streams().get(streamId), StreamProvenance.StreamSource::parentId);
    }

    // The catalogue's roles of the translation that produced each stream, read once per pipeline.
    private Function<String, Map<String, TimelineRoles.Role>> catalogue(final Provenance provenance) {
        if (provenance == null) {
            return streamId -> Map.of();
        }
        final Map<String, Map<String, TimelineRoles.Role>> byPipeline = new LinkedHashMap<>();
        final StreamProvenance streamProvenance = streamProvenanceProvider.get();
        return streamId -> {
            final Long id = number(streamId);
            final PipelineFacts facts = id == null
                    ? null
                    : provenance.pipelineOf(id).orElse(null);
            if (facts == null) {
                return Map.of();
            }
            return byPipeline.computeIfAbsent(facts.pipeline().getUuid(), uuid -> {
                try {
                    return NullSafe.map(streamProvenance.timelineRoles(facts));
                } catch (final RuntimeException e) {
                    LOGGER.debug(() -> LogUtil.message("No catalogue roles of {}: {}", uuid, e.getMessage()), e);
                    return Map.of();
                }
            });
        };
    }

    // Each automatic source's types given a role by the AGENTS docs where its index is.
    private Map<Integer, Map<String, TypeRoleRule>> agentsRoles(final ToolCallContext context,
                                                                final List<Source> sources) {
        final Map<Integer, Map<String, TypeRoleRule>> out = new LinkedHashMap<>();
        for (int i = 0; i < sources.size(); i++) {
            if (sources.get(i).automatic()) {
                final Map<String, TypeRoleRule> ruled = NullSafe.map(agentInstructions.eventTypesRuled(
                        context.session(), sources.get(i).doc()));
                if (!ruled.isEmpty()) {
                    out.put(i, ruled);
                }
            }
        }
        return out;
    }

    // The fields of the periods' keys the classification of a source's codes gave after the first read (otherwise
    // on-site periods are unkeyed), read again for its events and joined to
    // them by their documents, so the periods are keyed in this run: one more scan of the source, fetching only the
    // code's field and the keys' (not the host, the lane already).
    private Read withPeriodKeys(final ToolCallContext context,
                                final List<Source> sources,
                                final Read read,
                                final Map<Integer, Fields> fields,
                                final Map<Integer, Map<String, CodeRole>> codes,
                                final Period period,
                                final Instant deadline,
                                final AiWorkspaceConfig config,
                                final SourceFilters filters) {
        Map<String, Map<String, String>> extras = null;
        for (final Map.Entry<Integer, Map<String, CodeRole>> entry : codes.entrySet()) {
            final int i = entry.getKey();
            final Source source = sources.get(i);
            final Fields found = fields.get(i);
            if (found == null || found.eventType() == null) {
                continue;
            }
            final Set<String> keyedCodes = new LinkedHashSet<>();
            final List<String> wanted = new ArrayList<>();
            entry.getValue().forEach((code, role) -> {
                if (role.key() == null) {
                    return;
                }
                keyedCodes.add(code);
                TimelinePeriod.parts(role.key()).forEach(part -> part.stream()
                        .filter(field -> !TimelinePeriod.HOST.equalsIgnoreCase(field)
                                         && !source.extraFields().contains(field) && !wanted.contains(field))
                        .forEach(wanted::add));
            });
            if (wanted.isEmpty()) {
                continue;
            }
            final List<String> fetch = new ArrayList<>(wanted);
            fetch.add(found.eventType());
            context.progress().report("Reading the fields keying " + source.name() + "'s periods: "
                                      + String.join(", ", wanted));
            final Map<String, Map<String, String>> byDoc;
            try {
                byDoc = TimelineReader.more(keyStreams(filters), source, period.timeRange(), fetch,
                        new JoinBudget(config.getTimelineMaxEvents(), Long.MAX_VALUE, deadline, context.stopped()));
            } catch (final PermissionException e) {
                throw new WorkspaceException("You can't use Elastic Index '" + source.doc().getName() + "'.");
            }
            if (extras == null) {
                extras = new LinkedHashMap<>(read.extras());
            }
            for (final Event event : read.events()) {
                if (event.source() != i) {
                    continue;
                }
                final Map<String, String> values = byDoc.get(event.id().substring(0, Math.max(0,
                        event.id().lastIndexOf('/'))));
                if (values == null || !keyedCodes.contains(values.get(found.eventType()))) {
                    continue;
                }
                final Map<String, String> merged = new LinkedHashMap<>(extras.getOrDefault(event.id(), Map.of()));
                wanted.forEach(field -> NullSafe.consume(values.get(field), value -> merged.put(field, value)));
                extras.put(event.id(), merged);
            }
        }
        return extras == null
                ? read
                : read.with(read.events(), extras);
    }

    // The periods' start and end events of the sources with an event-type field ([PeriodKeyHints]): each one's code
    // and the index fields its period's key names (its host's field for `host`).
    private static Map<String, PeriodKeyHints.End> periodEnds(final List<Source> sources,
                                                              final List<Event> events,
                                                              final Map<String, Map<String, String>> extras,
                                                              final Map<String, Classified> classified,
                                                              final Map<Integer, Fields> fields) {
        final Map<String, PeriodKeyHints.End> out = new LinkedHashMap<>();
        for (final Event event : events) {
            final Fields found = fields.get(event.source());
            if (!event.role().isPeriod() || found == null || found.eventType() == null) {
                continue;
            }
            final String code = extras.getOrDefault(event.id(), Map.of()).get(found.eventType());
            if (code == null) {
                continue;
            }
            final Classified c = classified.get(event.id());
            final String key = c != null && c.period() != null
                    ? c.period().effectiveKey()
                    : TimelinePeriod.defaultKey(TimelinePeriod.kindOf(event.kind()));
            final Source source = sources.get(event.source());
            final Set<String> keyFields = new LinkedHashSet<>();
            TimelinePeriod.parts(key).forEach(part -> part.forEach(field -> {
                if (!TimelinePeriod.HOST.equalsIgnoreCase(field)) {
                    keyFields.add(field);
                } else {
                    NullSafe.consume(source.hostField(), keyFields::add);
                }
            }));
            out.put(event.id(), new PeriodKeyHints.End(event.source(), event.role() == Role.PERIOD_START, code,
                    keyFields));
        }
        return out;
    }

    // A source's index as its periods' fields are read from it ([PeriodKeyHints]); null where it has no event-type
    // field, no time field, or its user can't be filtered on in ES|QL.
    private PeriodKeyHints.SourceIndex periodIndex(final Source source, final Fields fields) {
        if (fields == null || fields.eventType() == null) {
            return null;
        }
        final String timeField = timeField(source.doc());
        if (!TimelineOverview.countable(source, timeField)) {
            return null;
        }
        final Set<String> leftOut = new LinkedHashSet<>(List.of(timeField, EqlSequenceResults.STREAM_ID,
                EqlSequenceResults.EVENT_ID, fields.eventType()));
        NullSafe.consume(source.userField(), leftOut::add);
        leftOut.addAll(source.alsoUserFields());
        return new PeriodKeyHints.SourceIndex(source.name(), source.doc(), timeField, fields.eventType(),
                keywordFields(source.doc()), leftOut, TimelineOverview.filter(source));
    }

    // An index's keyword fields, a period's key may name (the time, StreamId and EventId never), in name order.
    private List<String> keywordFields(final DocRef doc) {
        try {
            return target(doc, doc.getName()).fields().values().stream()
                    .filter(field -> keyword(field.nativeType()))
                    .map(ElasticEql.Field::name)
                    .filter(name -> !EqlSequenceResults.STREAM_ID.equals(name)
                                    && !EqlSequenceResults.EVENT_ID.equals(name))
                    .sorted()
                    .limit(KEY_FIELDS_SHOWN)
                    .toList();
        } catch (final RuntimeException e) {
            LOGGER.debug(() -> "Unable to read the fields of " + doc, e);
            return List.of();
        }
    }

    // The `## Event types` lines to offer for the codes classified this run (by the model), per index, so a later
    // run takes them from the AGENTS doc.
    private static Map<String, String> offers(final List<Source> sources,
                                              final Map<Integer, Map<String, CodeRole>> classifiedNow) {
        final Map<String, String> out = new LinkedHashMap<>();
        classifiedNow.forEach((i, codes) -> {
            final Map<String, String> roles = new LinkedHashMap<>();
            codes.forEach((code, role) -> TimelinePeriod.role(role.text()).ifPresent(found -> roles.put(code,
                    found.text())));
            if (!roles.isEmpty()) {
                out.put(sources.get(i).doc().getName(), InstructionRules.eventTypesTextSection(roles));
            }
        });
        return out;
    }

    // The event codes of each automatic source whose events neither XML nor an element field classify: kept from an
    // earlier run, else asked of the model once and confirmed by the user (a chat's form; over MCP used unconfirmed
    // and not kept). Where nothing gives any of a source's codes a role (no model to ask, as over a client that
    // doesn't sample, nor a skill's or the call's type_roles), the call is refused with the codes, for the calling
    // model to give their roles: a timeline of codes nothing classified has no focus, idle or window, so its
    // sessions would be wrong (e.g. far fewer sessions than the plan's). What the model's classification left
    // without a role (a failed call, codes its answer left out, codes past the most asked) is said in codeNotes, as
    // those codes' events are taken as actions named by their code.
    private Map<Integer, Map<String, CodeRole>> codes(final ToolCall request,
                                                      final ToolCallContext context,
                                                      final List<Source> sources,
                                                      final Read read,
                                                      final Map<Integer, Fields> fields,
                                                      final EventXmlFacts xml,
                                                      final TypeRoleLookup roles,
                                                      final Map<Integer, Map<String, CodeRole>> classifiedNow,
                                                      final List<String> codeNotes) {
        final Map<Integer, Map<String, CodeRole>> out = new LinkedHashMap<>();
        final Map<Integer, Map<String, Integer>> counts = new LinkedHashMap<>();
        final Set<Integer> settled = new LinkedHashSet<>();
        final Map<Integer, Map<String, Classified>> fromXml = TimelineClassification.codesFromXml(read.events(),
                read.extras(), fields, xml);
        for (final Event event : read.events()) {
            final Fields found = fields.get(event.source());
            if (found == null || found.eventType() == null || xml.has(event.streamId() + ":" + event.eventId())) {
                continue;
            }
            final Map<String, String> extra = read.extras().getOrDefault(event.id(), Map.of());
            if (found.element() != null && EventXmlClassifier.isElement(extra.get(found.element()))) {
                continue;
            }
            final String code = extra.get(found.eventType());
            // A code the call, the skill, its stream's catalogue or an AGENTS doc gives a role needs no other, nor
            // does one the Events XML of a few of its events classified.
            if (code != null && fromXml.getOrDefault(event.source(), Map.of()).containsKey(code)) {
                settled.add(event.source());
            } else if (code != null && roles.settles(event.source(), event.streamId(), code)) {
                settled.add(event.source());
            } else if (code != null) {
                counts.computeIfAbsent(event.source(), s -> new LinkedHashMap<>()).merge(code, 1, Integer::sum);
            }
        }
        final SessionWorkspace keptIn = context.userWorkspace().orElse(sessionWorkspace(context));
        for (final Map.Entry<Integer, Map<String, Integer>> source : counts.entrySet()) {
            final DocRef doc = sources.get(source.getKey()).doc();
            final Map<String, CodeRole> kept = new LinkedHashMap<>(EventCodes.kept(keptIn, doc.getUuid()));
            // Why the model's classification failed, for the refusal where nothing gives the codes a role.
            String failed = null;
            final Map<String, Integer> unknown = new LinkedHashMap<>();
            source.getValue().entrySet().stream()
                    .sorted((a, b) -> Integer.compare(b.getValue(), a.getValue()))
                    .filter(entry -> !kept.containsKey(entry.getKey()))
                    .forEach(entry -> unknown.put(entry.getKey(), entry.getValue()));
            if (!unknown.isEmpty()) {
                context.progress().report("Asking the model what " + unknown.size() + " event code(s) of "
                                          + sources.get(source.getKey()).name() + " mean");
                final EventCodes.Answered answered = EventCodes.ask(context.sideCalls(), doc.getName(), unknown,
                        keywordFields(doc));
                failed = answered.failed();
                if (context.sideCalls() != null && context.sideCalls().available()) {
                    codeNotes.addAll(EventCodes.notes(sources.get(source.getKey()).name(), answered,
                            unknown.size()));
                }
                if (answered.answered()) {
                    final Map<String, CodeRole> asked = answered.roles();
                    final Boolean confirmed = confirmCodes(request, context, doc, asked);
                    if (confirmed == null) {
                        // No form: used, but not kept, as the user hasn't confirmed it.
                        kept.putAll(asked);
                        classifiedNow.put(source.getKey(), asked);
                    } else if (confirmed) {
                        // Confirmed with its period's key, if it has one (otherwise dropped here).
                        asked.forEach((code, role) -> kept.put(code, new CodeRole(role.role(), role.kind(), true,
                                role.key())));
                        EventCodes.keep(keptIn, doc.getUuid(), kept);
                        classifiedNow.put(source.getKey(), asked);
                    }
                }
            }
            final boolean anyRole = settled.contains(source.getKey())
                                    || source.getValue().keySet().stream().anyMatch(kept::containsKey);
            if (!anyRole) {
                throw new WorkspaceException(EventCodes.unclassified(sources.get(source.getKey()).name(),
                        fields.get(source.getKey()).eventType(), source.getValue(), context.sideCalls(), failed));
            }
            out.put(source.getKey(), kept);
        }
        return out;
    }

    // ------------------------------------------------------------------------------------------------
    // Thematic spans

    // The middle level's plan, its model answers cached beside the characterisation's.
    private static Themes themesPlan(final SessionWorkspace workspace,
                                     final String folder,
                                     final Built built,
                                     final TimelineClassification.Result classification,
                                     final List<String> names,
                                     final long capMs,
                                     final ToolCallContext context,
                                     final CharacteriseView view) {
        final WorkspacePath cachePath = WorkspacePath.parse(folder + MERGED_CACHE_FILE);
        final Map<String, Map<String, Object>> cache = new LinkedHashMap<>(readCache(workspace,
                workspace.find(cachePath).isEmpty()
                        ? WorkspacePath.parse(folder + OLD_MERGED_CACHE_FILE)
                        : cachePath));
        final Map<String, Event> events = new LinkedHashMap<>();
        built.actions().forEach(action -> events.put(action.event().id(), view.event(action.event())));
        classification.events().forEach(event -> events.putIfAbsent(event.id(), view.event(event)));
        final Map<String, Event> read = new LinkedHashMap<>();
        classification.events().forEach(event -> read.put(event.id(), event));
        built.actions().forEach(action -> read.putIfAbsent(action.event().id(), action.event()));
        final Map<String, List<String>> titles = new LinkedHashMap<>();
        view.timeline(built.combined(), read).sessions().forEach(session -> titles.put(session.id(),
                session.titles()));
        final ThematicSpans.Plan plan = ThematicSpans.plan(built.spans(), titles, events, classification.byId(),
                names, capMs, cache, context.progress());
        return new Themes(plan, cache, cachePath);
    }

    // The middle level: the questions the characterisation's spend allows asked, in parallel with its workers.
    private static ThematicSpans.Levels themes(final ToolCallContext context,
                                               final SessionWorkspace workspace,
                                               final Themes themes,
                                               final Characterised characterised,
                                               final AiWorkspaceConfig config) {
        final int before = themes.cache().size();
        final ActivityCharacterisation.Spend spend = characterised.spend();
        final ThematicSpans.Levels levels = ThematicSpans.finish(themes.plan(), spend.themes(),
                characterised.modelAgreed()
                        ? context.sideCalls()
                        : ModelSideCalls.NONE, themes.cache(), Math.max(1, config.getCharacteriseWorkers()),
                context.progress());
        if (themes.cache().size() > before) {
            workspace.write(themes.path(), JsonUtil.writeValueAsString(themes.cache(), false), null);
        }
        // The tasks code grouped by what they share named by the model with the themes, where it named them.
        return levels.named(characterised.themeNames());
    }

    // The days of the findings (a source silent on this host only): Standard asks the model about them first.
    private static Set<LocalDate> findingDays(final List<TimelineSilences.Checked> silences, final ZoneId zone) {
        final Set<LocalDate> days = new LinkedHashSet<>();
        for (final TimelineSilences.Checked one : NullSafe.list(silences)) {
            if (one.kind() != TimelineSilences.Kind.TARGETED) {
                continue;
            }
            LocalDate day = Instant.ofEpochMilli(one.silence().fromMs()).atZone(zone).toLocalDate();
            final LocalDate last = Instant.ofEpochMilli(one.silence().toMs()).atZone(zone).toLocalDate();
            while (!day.isAfter(last) && days.size() < MAX_FINDING_DAYS) {
                days.add(day);
                day = day.plusDays(1);
            }
        }
        return days;
    }

    // ------------------------------------------------------------------------------------------------
    // Characterise

    // How characterising uses each source's fields, by its index's uuid: the skill's ## Characterise lines over those
    // of the AGENTS docs where the index is, a kind of line at a time; none where neither has any.
    private Map<String, CharacterisePolicy> characterisePolicies(final ToolCallContext context,
                                                                 final List<Source> sources,
                                                                 final SkillInUse skill) {
        final CharacterisePolicy skillPolicy = skill == null || skill.listed() == null
                ? CharacterisePolicy.NONE
                : CharacterisePolicy.parse(skill.listed().skill().sections().get(CharacterisePolicy.SECTION),
                        "the skill '" + skill.name() + "'");
        final Map<String, CharacterisePolicy> out = new LinkedHashMap<>();
        for (final Source source : sources) {
            final CharacterisePolicy agents = Objects.requireNonNullElse(agentInstructions.characteriseRuled(
                    context.session(), source.doc()), CharacterisePolicy.NONE);
            final CharacterisePolicy policy = skillPolicy.over(agents);
            if (!policy.isEmpty() || !policy.problems().isEmpty()) {
                out.put(source.doc().getUuid(), policy);
            }
        }
        return out;
    }

    // Each source also fetching the fields its by event type lines read.
    private static List<Source> withTypeFields(final List<Source> sources,
                                               final Map<String, CharacterisePolicy> policies) {
        if (policies.isEmpty()) {
            return sources;
        }
        return sources.stream()
                .map(source -> NullSafe.getOrElse(policies.get(source.doc().getUuid()),
                        policy -> source.withMoreFields(policy.typeFields()), source))
                .toList();
    }

    // What characterising sees of the events: each source's lines, its fields for the roles, its index's fields and
    // the classifying fields its labels read.
    private CharacteriseView characteriseView(final List<Source> sources,
                                              final Map<String, CharacterisePolicy> policies,
                                              final Map<Integer, Fields> fields,
                                              final TimelineClassification.Result classification,
                                              final Read read) {
        if (policies.isEmpty()) {
            return CharacteriseView.NONE;
        }
        final List<CharacteriseView.SourceRules> rules = new ArrayList<>();
        for (int i = 0; i < sources.size(); i++) {
            final Source source = sources.get(i);
            final CharacterisePolicy policy = policies.getOrDefault(source.doc().getUuid(),
                    CharacterisePolicy.NONE);
            rules.add(new CharacteriseView.SourceRules(source.name(), roleFields(source), policy.isEmpty()
                    ? Set.of()
                    : indexFields(source), policy, labelFields(fields.get(i))));
        }
        return CharacteriseView.of(rules, classification.byId(), read.extras());
    }

    // A source's field for each role characterising reads (application, title, object, text), null for none.
    private static Map<String, String> roleFields(final Source source) {
        final Map<String, String> roleFields = new LinkedHashMap<>();
        roleFields.put(CharacterisePolicy.APPLICATION, source.processField());
        roleFields.put(CharacterisePolicy.TITLE, source.titleField());
        roleFields.put(CharacterisePolicy.OBJECT, source.objectField());
        roleFields.put(CharacterisePolicy.TEXT, source.textField());
        return roleFields;
    }

    // The classifying fields a source's event labels are read from too (its element, Action and event type).
    private static Set<String> labelFields(final Fields fields) {
        final Set<String> out = new LinkedHashSet<>();
        if (fields != null) {
            NullSafe.consume(fields.element(), out::add);
            NullSafe.consume(fields.action(), out::add);
            NullSafe.consume(fields.eventType(), out::add);
        }
        return out;
    }

    // An index's fields, or none where they can't be told.
    private Set<String> indexFields(final Source source) {
        try {
            return target(source.doc(), source.name()).fields().keySet();
        } catch (final TaskTerminatedException e) {
            throw e;
        } catch (final RuntimeException e) {
            LOGGER.debug(() -> LogUtil.message("The fields of {} weren't read for characterising: {}",
                    source.doc().getName(), e.getMessage()), e);
            return Set.of();
        }
    }

    // ------------------------------------------------------------------------------------------------
    // Fields kept

    // The fields kept of each source: the lines of the AGENTS docs where its index is, then the skill's, then the
    // call's keep_fields (for every source); a call's field that no source has refused, before anything is read.
    private TimelineKeptFields.Kept keptFields(final ToolCall request,
                                               final ToolCallContext context,
                                               final List<Source> sources,
                                               final SkillInUse skill) {
        final List<TimelineKeptFields.Asked> common = new ArrayList<>();
        if (skill != null && skill.listed() != null) {
            final String section = skill.listed().skill().sections().get(
                    InstructionRules.KEEP_FIELDS_SECTION.toLowerCase(Locale.ROOT));
            InstructionRules.keptFieldsIn(section).forEach(rule -> common.add(new TimelineKeptFields.Asked(rule,
                    "the skill '" + skill.name() + "'")));
        }
        final List<String> called = stringListArg(request, KEEP_FIELDS_ARG);
        if (!called.isEmpty()) {
            common.add(new TimelineKeptFields.Asked(new InstructionRules.KeepFieldsRule(InstructionRules.ANY_SOURCE,
                    called, null), TimelineKeptFields.FROM_CALL));
        }
        final List<TimelineKeptFields.SourceFields> asked = new ArrayList<>();
        boolean any = false;
        for (final Source source : sources) {
            final List<TimelineKeptFields.Asked> lines = new ArrayList<>();
            for (final InstructionRules.KeepFieldsRule rule : NullSafe.list(agentInstructions.keptFieldsRuled(
                    context.session(), source.doc()))) {
                lines.add(new TimelineKeptFields.Asked(rule, "the AGENTS doc in " + rule.from()));
            }
            lines.addAll(common);
            final boolean applies = lines.stream()
                    .anyMatch(line -> line.rule().appliesTo(source.doc().getName(), source.doc().getUuid()));
            any |= applies;
            final Map<String, ElasticEql.Field> mapped = applies
                    ? target(source.doc(), source.name()).fields()
                    : Map.of();
            asked.add(new TimelineKeptFields.SourceFields(source.doc().getName(), source.doc().getUuid(),
                    mapped.keySet(), lines, containers(mapped)));
        }
        if (!any) {
            return TimelineKeptFields.Kept.NONE;
        }
        final List<String> unknown = TimelineKeptFields.unknownOfCall(called, asked);
        if (!unknown.isEmpty()) {
            throw new WorkspaceException(KEEP_FIELDS_ARG + " names " + String.join(", ", unknown) + ", which no "
                                         + "source has: give fields the sources' indexes have "
                                         + "(describe_data_source).");
        }
        return TimelineKeptFields.choose(asked, TimelineTables.EVENT_COLUMNS);
    }

    // An index's objects and arrays of objects, which a kept field naming one keeps whole: its nested (or object)
    // fields, and each dotted prefix of a field's name that isn't a field of its own.
    private static Set<String> containers(final Map<String, ElasticEql.Field> mapped) {
        final Set<String> nested = new LinkedHashSet<>();
        mapped.values().stream()
                .filter(field -> field != null && CONTAINER_TYPES.contains(field.nativeType()))
                .forEach(field -> nested.add(field.name()));
        final Set<String> out = new LinkedHashSet<>(nested);
        out.addAll(ObjectArrays.containers(mapped.keySet(), nested));
        return out;
    }

    // Each kept event's objects kept whole, read by the events' ids into a file to be written to events.jsonl; null
    // where none is kept whole.
    private TimelineWholeFields.Written wholeFields(final ToolCallContext context,
                                                    final SessionWorkspace workspace,
                                                    final AiWorkspaceConfig config,
                                                    final List<Source> sources,
                                                    final TimelineKeptFields.Kept keptFields,
                                                    final List<Event> events,
                                                    final Instant deadline) {
        if (keptFields.wholeFields().isEmpty()) {
            return null;
        }
        if (documentPagesProvider == null) {
            throw new WorkspaceException(KEEP_FIELDS_ARG + " names " + String.join(", ", keptFields.wholeFields())
                                         + ", objects kept whole, which this Stroom can't read: give their leaves "
                                         + "instead.");
        }
        context.progress().report("Reading the objects kept whole of " + events.size() + " event(s)");
        return TimelineWholeFields.read(documentPagesProvider.get(), sources, keptFields, events,
                Math.max(0, config.getTimelineMaxXmlEvents()), deadline, context.stopped(), workspace.tempFile());
    }

    // ------------------------------------------------------------------------------------------------
    // Noise

    // The exclusions written in the AGENTS docs where each source's index is, and in the skill in use (for any
    // source), applied with no form; each named with who last edited its doc and
    // when, so who chose to hide the events stays in view.
    private List<TimelineNoise.Exclusion> writtenExclusions(final ToolCallContext context,
                                                            final List<Source> sources,
                                                            final SkillInUse skill,
                                                            final ZoneId zone) {
        final WrittenEdits edits = new WrittenEdits(doc -> documentAccess.read(doc, DocumentationDoc.class)
                .map(read -> new WrittenEdits.Edit(read.getUpdateUser(), read.getUpdateTimeMs())), zone);
        final List<TimelineNoise.Exclusion> out = new ArrayList<>();
        for (final Source source : sources) {
            for (final InstructionRules.ExclusionRule rule : NullSafe.list(agentInstructions.exclusionsRuled(
                    context.session(), source.doc()))) {
                out.add(TimelineNoise.Exclusion.written(source.name(), rule.type(), rule.object(),
                        edits.said("the AGENTS doc in " + rule.from(), rule.doc())));
            }
        }
        if (skill != null && skill.listed() != null) {
            final String section = skill.listed().skill().sections().get(
                    InstructionRules.EXCLUSIONS_SECTION.toLowerCase(Locale.ROOT));
            final String where = edits.said("the skill '" + skill.name() + "'", skill.listed().doc());
            for (final InstructionRules.ExclusionRule rule : InstructionRules.exclusionsIn(section)) {
                out.add(TimelineNoise.Exclusion.written(null, rule.type(), rule.object(), where));
            }
        }
        return out;
    }

    // The exclusions written in an AGENTS doc or the skill applied first, with no form; then the noisy patterns
    // found in what is left, proposed in a chat's form (all ticked, so one click leaves them all out) and decided
    // there, kept for the chat (another chat is asked afresh); over MCP, or with no
    // form, only listed. The exclusions agreed to, now or before in the chat, applied.
    private static TimelineNoise.Outcome noise(final ToolCall request,
                                               final ToolCallContext context,
                                               final SessionWorkspace workspace,
                                               final TimelineClassification.Result classification,
                                               final List<String> names,
                                               final long capMs,
                                               final List<TimelineNoise.Exclusion> written) {
        final TimelineNoise.Applied byWritten = TimelineNoise.apply(classification.events(),
                classification.byId(), names, written);
        final List<TimelineNoise.Exclusion> decided = new ArrayList<>(TimelineNoise.kept(workspace));
        List<TimelineNoise.Noise> proposed = TimelineNoise.find(byWritten.kept(), classification.byId(),
                names, decided, capMs);
        boolean declined = false;
        if (!proposed.isEmpty() && context.session().isChat() && context.userQuestions().canAsk()) {
            final List<String> picked = askNoise(request, context, proposed);
            if (picked != null) {
                proposed.forEach(found -> decided.add(found.decided(picked.contains(found.id()))));
                TimelineNoise.keep(workspace, decided);
                proposed = List.of();
            } else {
                declined = true;
            }
        }
        final TimelineNoise.Applied byChoice = TimelineNoise.apply(byWritten.kept(), classification.byId(), names,
                decided);
        final Map<TimelineNoise.Exclusion, Integer> left = new LinkedHashMap<>(byWritten.left());
        left.putAll(byChoice.left());
        final Map<TimelineNoise.Exclusion, Integer> objects = new LinkedHashMap<>(byWritten.objects());
        objects.putAll(byChoice.objects());
        return new TimelineNoise.Outcome(proposed, new TimelineNoise.Applied(byChoice.kept(), left, objects),
                TimelineNoise.FILE, declined);
    }

    // The noise the user picks to leave out, by id; null if they couldn't be asked or didn't answer.
    private static List<String> askNoise(final ToolCall request,
                                         final ToolCallContext context,
                                         final List<TimelineNoise.Noise> proposed) {
        final List<Map<String, Object>> choices = proposed.stream()
                .map(found -> Map.<String, Object>of("const", found.id(), "title", found.said()))
                .toList();
        final Map<String, Object> field = Map.of("type", "array", "title", "Leave out", "items",
                Map.of("type", "string", "anyOf", choices), "default", proposed.stream()
                        .map(TimelineNoise.Noise::id).toList());
        final List<String> lines = new ArrayList<>();
        proposed.forEach(found -> lines.add("- " + found.said() + ", e.g. " + String.join("; ",
                found.examples())));
        final ElicitResult answer = context.formTitled("Background noise").userQuestions()
                .ask(ToolName.ACTIVITY_TIMELINE.id(),
                UserQuestions.formCallId(request.id(),
                NOISE_FORM), "These look like background noise, not the person's own activity. Leave them out of "
                                 + "this and later timelines (kept, and said in the result)?\n"
                                 + String.join("\n", lines), Map.of("type", "object", "properties",
                Map.of(EXCLUDE, field)));
        McpElicitations.unlessSentInstead(answer, "Leave these out of the timeline?", ToolName.ACTIVITY_TIMELINE.id(),
                "");
        if (answer.action() != ElicitResult.Action.ACCEPT) {
            return null;
        }
        final Object chosen = NullSafe.map(answer.content()).get(EXCLUDE);
        final List<String> out = new ArrayList<>();
        if (chosen instanceof final List<?> list) {
            list.forEach(id -> out.add(String.valueOf(id)));
        }
        return out;
    }

    // True if the user confirms the codes' classification, false if not, null if they can't be asked.
    private Boolean confirmCodes(final ToolCall request,
                                 final ToolCallContext context,
                                 final DocRef doc,
                                 final Map<String, CodeRole> asked) {
        if (!context.session().isChat() || !context.userQuestions().canAsk()) {
            return null;
        }
        final Map<String, Object> field = Map.of("type", "string", "title", "Use this classification?", "enum",
                List.of(USE_CODES, DONT_USE_CODES), "default", USE_CODES);
        final List<String> lines = EventCodes.lines(asked, CODES_SHOWN);
        final ElicitResult answer = context.formTitled("Event codes").userQuestions()
                .ask(ToolName.ACTIVITY_TIMELINE.id(),
                UserQuestions.formCallId(request.id(),
                CODES_FORM + "-" + doc.getUuid().substring(0, Math.min(8, doc.getUuid().length()))), "The events of "
                + doc.getName() + " have no Events XML to go by, so the model classified their event codes "
                + "(kept for this index once you confirm):\n" + String.join("\n", lines) + (asked.size() > lines.size()
                ? "\nand " + (asked.size() - lines.size()) + " more"
                : ""), Map.of("type", "object", "properties", Map.of("use", field), "required", List.of("use")));
        McpElicitations.unlessSentInstead(answer, "Use this classification of the event codes?",
                ToolName.ACTIVITY_TIMELINE.id(), "");
        return answer.action() == ElicitResult.Action.ACCEPT
               && USE_CODES.equals(String.valueOf(NullSafe.map(answer.content()).get("use")));
    }

    // The automatic sources' classified events as pairs (and keys bounding spans) are inferred by: never a focus, which
    // the focus sessions use, so a focus and its loss aren't inferred as a pair that takes the sessions' events. The
    // user going idle or coming back stays: a vendor's connect and disconnect are a session's pair.
    private static List<Typed> typed(final TimelineClassification.Result classification,
                                     final Map<String, Event> byId,
                                     final Options options) {
        final List<Typed> out = new ArrayList<>();
        classification.byId().forEach((id, c) -> {
            final Event event = byId.get(id);
            if (event != null && c.type() != null && event.role() != Role.FOCUS && !event.role().isPeriod()) {
                out.add(new Typed(id, event.source(), event.time(), TimelineSpans.lane(event, options), c.type(),
                        c.schemaType(), c.keys()));
            }
        });
        return out;
    }

    private static Long number(final String value) {
        try {
            return value == null
                    ? null
                    : Long.parseLong(value.strip());
        } catch (final NumberFormatException e) {
            return null;
        }
    }

    // The index field holding a pair's key path, as the events' keys name it: a field of the index by its name; the
    // process id's or command line's field by the schema's names; else an Events path (one below the action
    // element made whole), by the plans of the pipelines feeding the index. Null where none is known.
    private String keyField(final ToolCallContext context,
                            final Source source,
                            final Fields fields,
                            final String path,
                            final Set<String> names) {
        if (fields != null && "ProcessId".equals(path) && fields.processId() != null) {
            return fields.processId();
        }
        if (fields != null && TimelineClassification.COMMAND_KEY.equals(path) && fields.command() != null) {
            return fields.command();
        }
        if (names.isEmpty()) {
            return null;
        }
        if (names.contains(path)) {
            return path;
        }
        final String whole = Stream.of("EventSource/", "EventDetail/", "EventTime/").anyMatch(path::startsWith)
                ? path
                : "EventDetail/*/" + path;
        return timelineFields.planField(context.session(), source.doc(), whole, names::contains).orElse(null);
    }

    // The names of a source's index's fields; none where they can't be read.
    private Set<String> indexFieldNames(final Source source) {
        final Set<String> names = new HashSet<>();
        try {
            EsqlQueryTool.analysedFields(queryServiceProvider.get(), source.doc())
                    .forEach(field -> names.add(field.getFldName()));
        } catch (final RuntimeException e) {
            LOGGER.debug(() -> LogUtil.message("Unable to read the fields of {}: {}", source.name(),
                    e.getMessage()));
        }
        return names;
    }

    // ------------------------------------------------------------------------------------------------
    // The skill

    // The skill being run, its Event chains, and whether the user may change its doc.
    private SkillInUse skillInUse(final ToolCall request, final ToolCallContext context) {
        final String name = stringArg(request, SKILL_ARG);
        if (name == null) {
            return null;
        }
        final SkillCatalogue catalogue = skillCatalogueProvider.get();
        final List<DocRef> folders = context.session().chatId().isPresent()
                ? catalogue.contextFolders(context.session().chatId().getAsInt())
                : List.of();
        final Listed listed = catalogue.readable(folders).stream()
                .filter(skill -> skill.skill().name().equalsIgnoreCase(name)
                                 || SkillDoc.slug(skill.skill().name()).equals(SkillDoc.slug(name)))
                .min(Comparator.comparingInt(skill -> skill.near() < 0
                        ? Integer.MAX_VALUE
                        : skill.near()))
                .orElse(null);
        if (listed == null) {
            return new SkillInUse(name, null, EventChains.parse(""), false);
        }
        return new SkillInUse(name, listed, EventChains.parse(listed.skill().sections().get(EventChains.SECTION)),
                documentAccess.canEdit(listed.doc()));
    }

    // A folder the user may create a skills doc in: the chat's context folders', else a source index's folder.
    private CreateIn createIn(final ToolCallContext context, final List<Source> sources) {
        final List<DocRef> folders = new ArrayList<>();
        if (context.session().chatId().isPresent()) {
            folders.addAll(skillCatalogueProvider.get().contextFolders(context.session().chatId().getAsInt()));
        }
        for (final Source source : sources) {
            documentAccess.parent(source.doc()).ifPresent(folders::add);
        }
        for (final DocRef folder : folders) {
            if (documentAccess.canCreate(folder, DocumentationDoc.TYPE)) {
                return new CreateIn(folder, ExplorerConstants.SYSTEM_DOC_REF.equals(folder)
                        ? "/"
                        : agentInstructions.folderPath(folder));
            }
        }
        return null;
    }

    // What this run learned that a skill could hold: the pairs inferred and used, and the call's own pairs and type
    // roles (the user's corrections).
    private static List<Entry> learnedEntries(final ToolCall request,
                                              final List<Source> sources,
                                              final Inferred inferred,
                                              final Plan plan) {
        final List<Entry> entries = new ArrayList<>();
        for (final Candidate candidate : inferred.clear()) {
            entries.add(Entry.pair(sources.get(candidate.source()).doc().getName(), candidate.start(),
                    candidate.end(), candidate.by(), null));
        }
        for (final PairRule rule : plan.pairs()) {
            if (rule.origin() == Origin.CALL) {
                entries.add(Entry.pair(sources.get(rule.source()).doc().getName(), rule.start(), rule.end(),
                        rule.by(), rule.label()));
            }
        }
        plan.overrides().forEach((source, types) -> types.forEach((type, override) -> {
            if ("call".equals(override.from())) {
                entries.add(Entry.role(sources.get(source).doc().getName(), type, roleName(override)));
            }
        }));
        return entries;
    }

    private static String roleName(final RoleOverride override) {
        final Role role = override.role();
        if (role == null) {
            return "ignore";
        }
        if (override.period() != null) {
            return override.period().text(role == Role.PERIOD_START
                    ? TimelineRole.PERIOD_START
                    : TimelineRole.PERIOD_END);
        }
        return switch (role) {
            case IDLE_END -> "active";
            case IDLE_START -> "idle";
            case FOCUS -> "focus";
            case OPEN -> "open";
            case CLOSE -> "close";
            default -> "action";
        };
    }

    // ------------------------------------------------------------------------------------------------
    // A person's other accounts

    // What the call, the docs and the chat give of the person's other accounts: the ## Accounts lines of each
    // source's AGENTS docs and the skill's, the call's account_links, each source's run as and domain fields.
    private TimelineAccounts.Asked accountsAsked(final ToolCall request,
                                                 final ToolCallContext context,
                                                 final Who who,
                                                 final List<Source> sources,
                                                 final SkillInUse skill,
                                                 final Instant end) {
        final List<AccountRules.Line> lines = new ArrayList<>();
        final Map<Integer, String> runAs = new LinkedHashMap<>();
        final Map<Integer, String> domains = new LinkedHashMap<>();
        for (int i = 0; i < sources.size(); i++) {
            final Source source = sources.get(i);
            if (source.by() != PersonScope.By.LOGON) {
                continue;
            }
            for (final AccountRules.Line line : NullSafe.list(agentInstructions.accountsRuled(context.session(),
                    source.doc()))) {
                if (lines.stream().noneMatch(one -> one.text().equals(line.text())
                                                    && Objects.equals(one.from(), line.from()))) {
                    lines.add(line);
                }
            }
            final Set<String> fields = target(source.doc(), source.name()).fields().keySet();
            final int at = i;
            timelineFields.find(context.session(), source.doc(), InstructionRules.RUN_AS_FIELD, List.of(),
                    fields::contains).ifPresent(found -> runAs.put(at, found.field()));
            timelineFields.find(context.session(), source.doc(), InstructionRules.DOMAIN_FIELD, List.of(),
                    fields::contains).ifPresent(found -> domains.put(at, found.field()));
        }
        if (skill != null && skill.listed() != null) {
            lines.addAll(AccountRules.parse(skill.listed().skill().sections().get(
                    InstructionRules.ACCOUNTS_SECTION.toLowerCase(Locale.ROOT)), "the skill '" + skill.name() + "'"));
        }
        final IdentityRead identity = identity(request, context, who, sources, skill, end);
        return new TimelineAccounts.Asked(who.logons(), lines, accountLinks(request), runAs, domains,
                sessionWorkspace(context), identity.found().identity(), identity.found().notes(), identity.offers(),
                identity.lookup());
    }

    // The identity source where a source is read by logon id: the call's line, else the skill's, else the AGENTS
    // docs' (read for the person's accounts, as of the period's end); where none names one, an index found to hold a
    // person id and accounts is only offered.
    private IdentityRead identity(final ToolCall request,
                                  final ToolCallContext context,
                                  final Who who,
                                  final List<Source> sources,
                                  final SkillInUse skill,
                                  final Instant end) {
        final List<DocRef> logonSources = sources.stream()
                .filter(source -> source.by() == PersonScope.By.LOGON)
                .map(Source::doc)
                .toList();
        if (identitySources == null || logonSources.isEmpty() || who.logons().isEmpty()) {
            return new IdentityRead(IdentitySources.Found.NONE, List.of(), null);
        }
        final String skillSection = skill == null || skill.listed() == null
                ? null
                : skill.listed().skill().sections().get(InstructionRules.ACCOUNTS_SECTION.toLowerCase(Locale.ROOT));
        final String given = stringArg(request, IdentitySources.IDENTITY_ARG);
        final Optional<IdentityLine> line = identitySources.line(context, given, skillSection, skill == null
                ? null
                : "the skill '" + skill.name() + "'", logonSources);
        if (line.isEmpty()) {
            if (!IdentitySources.finding(given)) {
                // Indexes are looked at for one to offer only when the user asks.
                return new IdentityRead(IdentitySources.Found.NONE, List.of(), null);
            }
            final List<AccountLinking.Offer> offers = identitySources.offer(context, logonSources).stream()
                    .map(offered -> new AccountLinking.Offer(offered, "no ## Accounts identity line names an "
                                                                      + "identity source, and this index holds a "
                                                                      + "person id and accounts: add the line to "
                                                                      + "the AGENTS doc, or pass it as "
                                                                      + IdentitySources.IDENTITY_ARG
                                                                      + " for this call (it isn't used unasked)"))
                    .toList();
            return new IdentityRead(IdentitySources.Found.NONE, offers, null);
        }
        final IdentitySources.Found found = identitySources.read(context, line.get(), who.logons(), end);
        final List<AccountLinking.Offer> offers = found.offered() == null
                ? List.of()
                : List.of(new AccountLinking.Offer(found.offered(), "the line " + line.get().cited() + " written "
                                                                    + "in full (shown type, name, uuid)"));
        return new IdentityRead(found, offers, accounts -> identitySources.read(context, line.get(), accounts, end));
    }

    // The call's account_links: each account with true (the person's, as the user says) or false (not theirs).
    private static Map<String, Boolean> accountLinks(final ToolCall request) {
        final Object given = argsMap(request).get(TimelineAccounts.ACCOUNT_LINKS_ARG);
        if (given == null) {
            return Map.of();
        }
        if (!(given instanceof final Map<?, ?> map)) {
            throw new WorkspaceException(TimelineAccounts.ACCOUNT_LINKS_ARG + " is an object of accounts, each true "
                                         + "(the person's, as the user says) or false (not theirs).");
        }
        final Map<String, Boolean> out = new LinkedHashMap<>();
        map.forEach((account, linked) -> {
            final String name = account == null
                    ? ""
                    : String.valueOf(account).strip();
            if (name.isEmpty() || !(linked instanceof Boolean || "true".equals(String.valueOf(linked))
                                    || "false".equals(String.valueOf(linked)))) {
                throw new WorkspaceException(TimelineAccounts.ACCOUNT_LINKS_ARG + ": '" + account + "' needs true "
                                             + "(the person's) or false (not theirs).");
            }
            out.put(name, Boolean.parseBoolean(String.valueOf(linked)));
        });
        return out;
    }

    // The name candidates nothing decided, put to the user in a chat's form (theirs, not theirs, or not sure); over
    // MCP, or with no form, none are asked and the result lists them.
    private Map<String, Boolean> askAccounts(final ToolCall request,
                                             final ToolCallContext context,
                                             final String entity,
                                             final List<AccountLinking.Decision> askable) {
        if (!context.session().isChat() || !context.userQuestions().canAsk()) {
            return Map.of();
        }
        final Map<String, Object> properties = new LinkedHashMap<>();
        final Map<String, String> byKey = new LinkedHashMap<>();
        for (int i = 0; i < askable.size(); i++) {
            final AccountLinking.Decision decision = askable.get(i);
            final String key = "account_" + (i + 1);
            byKey.put(key, decision.account());
            properties.put(key, Map.of("type", "string", "title", decision.account() + " (like " + decision.to()
                                                                + ", " + decision.evidence().events()
                                                                + " events)", "enum",
                    List.of(TimelineAccounts.NOT_SURE, TimelineAccounts.THEIRS, TimelineAccounts.NOT_THEIRS),
                    "default", TimelineAccounts.NOT_SURE));
        }
        final ElicitResult answer = context.formTitled("Accounts").userQuestions().ask(ToolName.ACTIVITY_TIMELINE.id(),
                UserQuestions.formCallId(request.id(),
                ACCOUNTS_FORM), "These accounts hold " + entity + "'s name, but nothing shows they are theirs "
                                + "(no ## Accounts rule, no elevation, not on the same host near in time on "
                                + "repeated days). Are they " + entity + "'s own? Kept for this chat only.",
                Map.of("type", "object", "properties", properties));
        McpElicitations.unlessSentInstead(answer, "Whose accounts these are", ToolName.ACTIVITY_TIMELINE.id(), "");
        if (answer.action() != ElicitResult.Action.ACCEPT) {
            return Map.of();
        }
        final Map<String, Object> content = NullSafe.map(answer.content());
        final Map<String, Boolean> out = new LinkedHashMap<>();
        byKey.forEach((key, account) -> {
            final String given = content.get(key) == null
                    ? null
                    : String.valueOf(content.get(key));
            if (TimelineAccounts.THEIRS.equals(given)) {
                out.put(account, true);
            } else if (TimelineAccounts.NOT_THEIRS.equals(given)) {
                out.put(account, false);
            }
        });
        return out;
    }

    // ------------------------------------------------------------------------------------------------
    // The call

    // Whose timeline: a person id, and the logon ids (entity, then logon_ids), each once.
    private Who who(final ToolCall request) {
        final String person = stringArg(request, PERSON_ARG);
        final List<String> logons = new ArrayList<>();
        NullSafe.consume(stringArg(request, ENTITY_ARG), logons::add);
        for (final String logon : stringListArg(request, LOGON_IDS_ARG)) {
            if (logon != null && !logon.isBlank() && !logons.contains(logon.strip())) {
                logons.add(logon.strip());
            }
        }
        if (NullSafe.isBlankString(person) && logons.isEmpty()) {
            throw new WorkspaceException("Give " + ENTITY_ARG + " (the user whose timeline to build), " + PERSON_ARG
                                         + " (a person id) or " + LOGON_IDS_ARG + ".");
        }
        final String entity = stringArg(request, ENTITY_ARG);
        return new Who(NullSafe.isBlankString(person)
                ? null
                : person.strip(), logons, NullSafe.isBlankString(entity)
                ? null
                : entity.strip());
    }

    /// @param request The call.
    /// @param lanes   The lanes it asks for, or null for none.
    /// @return The view it asks for; where it names none, the levels ([#view(ToolCall)]), but the spans where its
    /// lanes are the spans view's alone (e.g. by account), as a call naming no view drew them before the default was
    /// the levels.
    static View view(final ToolCall request, final TimelineLanes.Choice lanes) {
        final Object given = argsMap(request).get(VIEW_ARG);
        if ((given == null || String.valueOf(given).isBlank()) && !levelsLanes(lanes)) {
            return View.SPANS;
        }
        return view(request);
    }

    // True for no lanes, or lanes the levels view draws: by day, by theme, by host,
    // or combined.
    private static boolean levelsLanes(final TimelineLanes.Choice lanes) {
        return lanes == null || TimelineLanes.DAY.equals(lanes.text()) || TimelineLanes.THEME.equals(lanes.text())
               || TimelineLanes.HOST.equals(lanes.text()) || lanes.combined();
    }

    static View view(final ToolCall request) {
        final Object given = argsMap(request).get(VIEW_ARG);
        if (given == null || String.valueOf(given).isBlank()) {
            // Levels by default: one chart, whose Activities level holds the spans, with the effort form asked and the
            // Themes/Tasks/Activities drop-down (a call giving no view would otherwise draw spans only; a default of
            // both would draw a second chart of the spans, with no levels, so no Detail, Colours or pinned tooltips,
            // and its spans' events couldn't be opened).
            return View.LEVELS;
        }
        final View view = View.named(String.valueOf(given));
        if (view == null) {
            throw new WorkspaceException(VIEW_ARG + " is one of levels, spans or both.");
        }
        return view;
    }

    private static EventsXml eventsXml(final ToolCall request) {
        final Object given = argsMap(request).get(READ_EVENTS_XML_ARG);
        if (given == null || String.valueOf(given).isBlank()) {
            return EventsXml.AS_NEEDED;
        }
        for (final EventsXml mode : EventsXml.values()) {
            if (mode.argName().equalsIgnoreCase(String.valueOf(given).strip())) {
                return mode;
            }
        }
        throw new WorkspaceException(READ_EVENTS_XML_ARG + " is one of " + EVENTS_XML_AS_NEEDED + " (the default) or "
                                     + EVENTS_XML_EACH + " (every event's Events XML, within the cap).");
    }

    private static TimelineLanes.Choice lanes(final ToolCall request) {
        final Object given = argsMap(request).get(LANES_ARG);
        return given == null
                ? null
                : TimelineLanes.parse(String.valueOf(given));
    }

    // Each source with the fields the lanes are by that its index has, fetched in its one scan; a field no source
    // has refused before anything is read.
    private List<Source> laneFields(final TimelineLanes.Choice lanes, final List<Source> sources) {
        if (lanes == null || lanes.fields().isEmpty()) {
            return sources;
        }
        final List<Source> out = new ArrayList<>();
        final Set<String> found = new LinkedHashSet<>();
        for (final Source source : sources) {
            final Set<String> fields = target(source.doc(), source.name()).fields().keySet();
            final List<String> held = lanes.fields().stream().filter(fields::contains).toList();
            found.addAll(held);
            out.add(source.withMoreFields(held));
        }
        final List<String> missing = lanes.fields().stream().filter(field -> !found.contains(field)).toList();
        if (!missing.isEmpty()) {
            throw new WorkspaceException(LANES_ARG + " names " + String.join(", ", missing) + ", which no source "
                                         + "has: give a field the sources' indexes have (describe_data_source), "
                                         + "or an Events XML path below Event.");
        }
        return out;
    }

    // The period to build: as given where it is short enough, else as the user chose in the form (null where they
    // cancelled); refused past what may be built ([TimelineWindow#check]).
    private static Period window(final ToolCall request,
                                 final ToolCallContext context,
                                 final Period period,
                                 final ZoneId zone) {
        if (!TimelineWindow.check(period, zone, () -> context.session().isChat()
                                                       && context.userQuestions().canAsk())) {
            return period;
        }
        final String question = TimelineWindow.question(period);
        final Map<String, Object> field = Map.of("type", "string", "title", "Period", "enum",
                TimelineWindow.options(period, zone), "default", TimelineWindow.whole(period, zone));
        final ElicitResult answer = context.formTitled("Time window").userQuestions()
                .ask(ToolName.ACTIVITY_TIMELINE.id(),
                UserQuestions.formCallId(request.id(),
                TimelineWindow.FORM), question, Map.of("type", "object", "properties", Map.of(TimelineWindow.FORM,
                field), "required", List.of(TimelineWindow.FORM)));
        McpElicitations.unlessSentInstead(answer, question, ToolName.ACTIVITY_TIMELINE.id(), "");
        if (answer.action() != ElicitResult.Action.ACCEPT) {
            return null;
        }
        return TimelineWindow.chosen(String.valueOf(NullSafe.map(answer.content()).get(TimelineWindow.FORM)),
                period, zone).orElse(null);
    }

    // What lanes by an Events XML value mean, as the user is asked it.
    private static String xmlLanesQuestion(final TimelineLanes.Choice lanes, final AiWorkspaceConfig config) {
        return "Lanes by " + String.join(" and ", lanes.xmlPaths()) + " mean reading each event's Events XML "
               + "(at most " + Math.max(0, config.getTimelineMaxXmlEvents()) + " events, the cap; the rest in a lane "
               + "of their own), which is slower and is audited as data viewed.";
    }

    // True if the user agrees to lanes by an Events XML value, false if they decline; null where they can't be
    // asked and the call has no run_anyway. Refused where the user may not view data, as the XML can't be read.
    private Boolean agreeToXmlLanes(final ToolCall request,
                                    final ToolCallContext context,
                                    final AiWorkspaceConfig config,
                                    final TimelineLanes.Choice lanes) {
        if (!eventXml.canViewData()) {
            throw new WorkspaceException(LANES_ARG + " " + lanes.text() + " needs each event's Events XML, and you "
                                         + "may not view data: choose other " + LANES_ARG + " (an indexed field).");
        }
        if (!context.session().isChat() || !context.userQuestions().canAsk()) {
            return booleanArg(request, RUN_ANYWAY_ARG, false)
                    ? Boolean.TRUE
                    : null;
        }
        final Map<String, Object> field = Map.of("type", "string", "title", "Read each event's Events XML?",
                "enum", List.of(XML_LANES_READ, XML_LANES_HOST), "default", XML_LANES_READ);
        final ElicitResult answer = context.formTitled("XML lanes").userQuestions().ask(ToolName.ACTIVITY_TIMELINE.id(),
                UserQuestions.formCallId(request.id(),
                XML_LANES_FORM), xmlLanesQuestion(lanes, config) + " Read it?", Map.of("type", "object",
                "properties", Map.of(XML_LANES_FORM, field), "required", List.of(XML_LANES_FORM)));
        McpElicitations.unlessSentInstead(answer, "Read each event's Events XML for the lanes?",
                ToolName.ACTIVITY_TIMELINE.id(), "");
        return answer.action() == ElicitResult.Action.ACCEPT
               && XML_LANES_READ.equals(String.valueOf(NullSafe.map(answer.content()).get(XML_LANES_FORM)));
    }

    // Each event's values at the lanes' Events XML paths, by path then event id: its XML read (what an earlier step
    // or run read reused) in time order within the cap, and those read already past it; what wasn't read said.
    private Map<String, Map<String, String>> xmlLaneValues(final ToolCallContext context,
                                                           final AiWorkspaceConfig config,
                                                           final TimelineLanes.Choice lanes,
                                                           final List<Event> events,
                                                           final XmlReads reads,
                                                           final Collection<List<String>> xmlPaths,
                                                           final List<String> notes) {
        final int cap = Math.max(0, config.getTimelineMaxXmlEvents());
        final List<Event> withIds = events.stream()
                .filter(event -> !event.role().isPeriod() && number(event.streamId()) != null
                                 && number(event.eventId()) != null)
                .sorted(Comparator.comparingLong(Event::time))
                .toList();
        final Set<String> wanted = new LinkedHashSet<>();
        withIds.forEach(event -> wanted.add(event.streamId() + ":" + event.eventId()));
        final Map<Long, List<Long>> ids = new TreeMap<>();
        int taken = 0;
        for (final String key : wanted) {
            if (taken < cap || reads.cache().knows(key, xmlPaths)) {
                final String[] parts = key.split(":", 2);
                ids.computeIfAbsent(Long.parseLong(parts[0]), k -> new ArrayList<>()).add(Long.parseLong(parts[1]));
            }
            taken++;
        }
        final XmlFactsRead xml = readThrough(context, config, reads, ids, xmlPaths, " for the lanes",
                "for an activity timeline's lanes (activity_timeline)");
        final EventXmlFacts texts = xml.facts();
        final Map<String, Map<String, String>> out = new LinkedHashMap<>();
        int read = 0;
        for (final String path : lanes.xmlPaths()) {
            final Map<String, String> values = new LinkedHashMap<>();
            for (final Event event : withIds) {
                texts.value(event.streamId() + ":" + event.eventId(), List.of(path))
                        .ifPresent(value -> values.put(event.id(), value));
            }
            out.put(path, values);
        }
        for (final String key : wanted) {
            if (texts.has(key)) {
                read++;
            }
        }
        final int pastCap = Math.max(0, wanted.size() - cap);
        final int noIds = (int) events.stream().filter(event -> !event.role().isPeriod()).count() - withIds.size();
        final List<String> unreadParts = new ArrayList<>();
        if (pastCap > 0) {
            unreadParts.add(pastCap + " past the cap of " + cap);
        }
        if (xml.read().missing() + xml.read().unreadable() > 0) {
            unreadParts.add((xml.read().missing() + xml.read().unreadable()) + " whose XML is gone or too large");
        }
        if (noIds > 0) {
            unreadParts.add(noIds + " with no StreamId and EventId");
        }
        notes.add("Lanes by " + String.join(" and ", lanes.xmlPaths()) + ": the Events XML of " + read + " of "
                  + wanted.size() + " event(s) read" + (unreadParts.isEmpty()
                ? ""
                : "; not read: " + String.join(", ", unreadParts) + ", in the lane "
                  + TimelineLanes.none(new TimelineLanes.Part(TimelineLanes.Kind.XML, lanes.xmlPaths().getFirst()))
                  + " unless another of their span's events has a value") + ".");
        return out;
    }

    // ------------------------------------------------------------------------------------------------
    // Helpers

    /// The period a call gives, its date expressions and times without an offset in the call's zone, as instants;
    /// by default the week to now.
    ///
    /// @param request The call.
    /// @param zone    The call's time zone.
    /// @param now     What now is.
    /// @return The period.
    Period period(final ToolCall request, final ToolTimeZone zone, final long now) {
        final String givenFrom = NullSafe.nonBlankStringElse(stringArg(request, TIME_FROM_ARG), DEFAULT_FROM);
        final String givenTo = NullSafe.nonBlankStringElse(stringArg(request, TIME_TO_ARG), DEFAULT_TO);
        final long from = bound(givenFrom, zone, now, false, TIME_FROM_ARG);
        final long to = bound(givenTo, zone, now, true, TIME_TO_ARG);
        if (to <= from) {
            throw new WorkspaceException(TIME_TO_ARG + " must be after " + TIME_FROM_ARG + ".");
        }
        return new Period(from, to, new TimeRange(null, Instant.ofEpochMilli(from).toString(),
                Instant.ofEpochMilli(to).toString()));
    }

    // A bound of the period: a date alone a whole day in the zone (an end date included), as compare_activity reads
    // it; else a time, one without an offset in the zone, or a date expression.
    private static long bound(final String value,
                              final ToolTimeZone zone,
                              final long now,
                              final boolean end,
                              final String arg) {
        return CompareActivityTool.dateBound(value, zone, end)
                .map(Instant::toEpochMilli)
                .orElseGet(() -> instant(StroomQlDatePoints.timeInZone(value, zone, now), now, arg));
    }

    private static long instant(final String value, final long now, final String arg) {
        try {
            final Optional<ZonedDateTime> parsed = DateExpressionParser.parse(value.strip(), now);
            if (parsed.isPresent()) {
                return parsed.get().toInstant().toEpochMilli();
            }
        } catch (final RuntimeException e) {
            // Said below.
        }
        throw new WorkspaceException(arg + " '" + value + "' isn't a time: give a date (yyyy-MM-dd), ISO 8601 "
                                     + "(e.g. 2026-11-10T00:00:00Z) or a date expression (e.g. now()-7d).");
    }

    private long idleCap(final ToolCall request, final AiWorkspaceConfig config) {
        final String given = stringArg(request, IDLE_CAP_ARG);
        final Duration cap;
        if (given == null) {
            cap = NullSafe.getOrElse(config.getTimelineIdleCap(), StroomDuration::getDuration,
                    Duration.ofMinutes(30));
        } else {
            try {
                cap = StroomDuration.parse(given).getDuration();
            } catch (final RuntimeException e) {
                throw new WorkspaceException(IDLE_CAP_ARG + " '" + given + "' isn't a duration: give e.g. 30m or 1h.");
            }
        }
        if (cap.compareTo(Duration.ofMinutes(1)) < 0 || cap.compareTo(Duration.ofHours(24)) > 0) {
            throw new WorkspaceException(IDLE_CAP_ARG + " must be from 1 minute to 24 hours.");
        }
        return cap.toMillis();
    }

    private static List<?> parsedList(final String text) {
        try {
            return JsonUtil.readValue(text, List.class);
        } catch (final RuntimeException e) {
            throw new WorkspaceException(SOURCES_ARG + " is a list of sources, each {index, user, roles, ...}.");
        }
    }

    private Source source(final Map<?, ?> map, final String what, final Who who) {
        final String index = text(map.get(INDEX_KEY));
        if (index == null) {
            throw new WorkspaceException(what + " has no " + INDEX_KEY + ": give its Elastic Index's uuid or name.");
        }
        final DocRef doc = dataSource(index);
        if (!ElasticIndexDoc.TYPE.equals(doc.getType())) {
            throw new WorkspaceException(what + ": " + DataSourceAccess.describe(doc) + " isn't an Elastic Index: "
                                         + "a timeline reads Elastic Indexes only.");
        }
        final String name = NullSafe.nonBlankStringElse(text(map.get(NAME_KEY)), doc.getName());
        final ElasticKeyStreams.Doc target = target(doc, what);
        if (target.timeField() == null) {
            throw new WorkspaceException(what + ": Elastic Index '" + doc.getName() + "' has no time field, so its "
                                         + "events can't be put in time order.");
        }
        final Map<String, ElasticEql.Field> mapping = target.fields();
        final Map<String, FieldType> types = new LinkedHashMap<>();
        for (final QueryField field : EsqlQueryTool.analysedFields(queryServiceProvider.get(), doc)) {
            types.put(field.getFldName(), field.getFldType());
        }
        String user = text(map.get(USER_KEY));
        if (user == null) {
            throw new WorkspaceException(what + " has no " + USER_KEY + ": give the field holding the user.");
        }
        user = keyField(user, mapping, what, doc);
        final JoinKeys.Kind kind = JoinKeys.kind(NullSafe.get(mapping.get(user), ElasticEql.Field::nativeType));
        if (kind == null) {
            throw new WorkspaceException(what + ": '" + user + "' in Elastic Index '" + doc.getName() + "' can't be "
                                         + "matched to one user: give a keyword, number or IP field.");
        }
        final List<Transform> transforms = transforms(map.get(TRANSFORM_KEY), what);
        if (!transforms.isEmpty() && kind != JoinKeys.Kind.TEXT) {
            throw new WorkspaceException(what + ": '" + user + "' isn't text, so it can't be transformed.");
        }
        final Map<String, String> fields = new LinkedHashMap<>();
        for (final String key : List.of(HOST_KEY, PROCESS_KEY, TITLE_KEY, WINDOW_KEY, OBJECT_KEY, TEXT_KEY)) {
            final String field = text(map.get(key));
            if (field != null) {
                checkField(field, mapping, types, what, doc);
                fields.put(key, field);
            }
        }
        final List<RoleRead> roles = roles(map.get(ROLES_KEY), what, mapping, types, doc);
        final boolean ids = mapping.containsKey(EqlSequenceResults.STREAM_ID)
                            && mapping.containsKey(EqlSequenceResults.EVENT_ID);
        if (who.logons().isEmpty()) {
            throw new WorkspaceException(what + " gives its roles, so it is read by its " + USER_KEY + " field: give "
                                         + ENTITY_ARG + " or " + LOGON_IDS_ARG + ".");
        }
        return new Source(name, doc, user, kind, transforms, fields.get(HOST_KEY), fields.get(PROCESS_KEY),
                fields.get(TITLE_KEY), fields.get(WINDOW_KEY), fields.get(OBJECT_KEY), fields.get(TEXT_KEY), ids,
                roles, false, List.of(), who.logons(), PersonScope.By.LOGON);
    }

    // The user field as a key: a text field's keyword subfield in its place.
    private static String keyField(final String field,
                                   final Map<String, ElasticEql.Field> mapping,
                                   final String what,
                                   final DocRef doc) {
        final ElasticEql.Field mapped = mapping.get(field);
        if (mapped == null && !mapping.isEmpty()) {
            throw new WorkspaceException(what + ": Elastic Index '" + doc.getName() + "' has no field '" + field
                                         + "'. describe_data_source gives its fields.");
        }
        if (mapped != null && Set.of("text", "match_only_text").contains(mapped.nativeType())) {
            return mapping.values().stream()
                    .filter(other -> field.equals(other.multiFieldParent())
                                     && "keyword".equals(other.nativeType()))
                    .map(ElasticEql.Field::name)
                    .findFirst()
                    .orElseThrow(() -> new WorkspaceException(what + ": '" + field + "' is a text field with no "
                                                              + "keyword subfield, so it can't be matched to one "
                                                              + "user."));
        }
        return field;
    }

    private static void checkField(final String field,
                                   final Map<String, ElasticEql.Field> mapping,
                                   final Map<String, FieldType> types,
                                   final String what,
                                   final DocRef doc) {
        if (!mapping.isEmpty() && !mapping.containsKey(field) && !types.containsKey(field)) {
            throw new WorkspaceException(what + ": Elastic Index '" + doc.getName() + "' has no field '" + field
                                         + "'. describe_data_source gives its fields.");
        }
    }

    // The roles: each its conditions as a Stroom expression, the actions one each.
    private static List<RoleRead> roles(final Object given,
                                        final String what,
                                        final Map<String, ElasticEql.Field> mapping,
                                        final Map<String, FieldType> types,
                                        final DocRef doc) {
        if (!(given instanceof final Map<?, ?> map) || map.isEmpty()) {
            throw new WorkspaceException(what + " has no " + ROLES_KEY + ": give what its events mean, e.g. "
                                         + "{\"focus\": {\"where\": [...]}, \"actions\": [{\"kind\": \"file copy\", "
                                         + "\"where\": [...]}]}.");
        }
        final List<RoleRead> roles = new ArrayList<>();
        for (final Map.Entry<?, ?> entry : map.entrySet()) {
            final String key = String.valueOf(entry.getKey()).strip().toLowerCase(Locale.ROOT);
            if (ACTIONS_KEY.equals(key)) {
                if (!(entry.getValue() instanceof final List<?> actions)) {
                    throw new WorkspaceException(what + "'s " + ACTIONS_KEY + " is a list of {kind, where, any_of}.");
                }
                for (final Object action : actions) {
                    if (!(action instanceof final Map<?, ?> one) || text(one.get(KIND_KEY)) == null) {
                        throw new WorkspaceException(what + "'s " + ACTIONS_KEY + " is a list of {kind, where, "
                                                     + "any_of}, each with a kind.");
                    }
                    final String kind = text(one.get(KIND_KEY));
                    roles.add(new RoleRead(Role.ACTION, kind, expression(one, what + "'s action '" + kind + "'",
                            mapping, types, doc)));
                }
            } else if (ROLE_NAMES.contains(key)) {
                if (!(entry.getValue() instanceof final Map<?, ?> conditions)) {
                    throw new WorkspaceException(what + "'s role " + key + " is {where, any_of}.");
                }
                final ExpressionOperator expression = expression(conditions, what + "'s role " + key, mapping,
                        types, doc);
                if (expression == null) {
                    throw new WorkspaceException(what + "'s role " + key + " has no conditions: give where or "
                                                 + "any_of, so its events can be told from the others.");
                }
                roles.add(new RoleRead(Role.valueOf(key.toUpperCase(Locale.ROOT)), null, expression));
            } else {
                throw new WorkspaceException(what + ": '" + key + "' isn't a role: give " + String.join(", ",
                        ROLE_NAMES) + " or " + ACTIONS_KEY + ".");
            }
        }
        return roles;
    }

    private static ExpressionOperator expression(final Map<?, ?> conditions,
                                                 final String what,
                                                 final Map<String, ElasticEql.Field> mapping,
                                                 final Map<String, FieldType> types,
                                                 final DocRef doc) {
        final List<ExpressionItem> items = new ArrayList<>();
        for (final Filter filter : SequenceSteps.filters(conditions.get(WHERE_KEY), what, WHERE_KEY)) {
            checkField(filter.field(), mapping, types, what, doc);
            items.add(StreamFilters.item(filter, types, what));
        }
        final List<Filter> anyOf = SequenceSteps.filters(conditions.get(ANY_OF_KEY), what, ANY_OF_KEY);
        if (!anyOf.isEmpty()) {
            final List<ExpressionItem> any = new ArrayList<>();
            for (final Filter filter : anyOf) {
                checkField(filter.field(), mapping, types, what, doc);
                any.add(StreamFilters.item(filter, types, what));
            }
            items.add(ExpressionOperator.builder().op(Op.OR).children(any).build());
        }
        return items.isEmpty()
                ? null
                : ExpressionOperator.builder().op(Op.AND).children(items).build();
    }

    private static List<Transform> transforms(final Object given, final String what) {
        final List<?> names = given == null
                ? List.of()
                : given instanceof final List<?> list
                        ? list
                        : List.of(String.valueOf(given).split(","));
        final List<Transform> transforms = new ArrayList<>();
        for (final Object name : names) {
            final String text = NullSafe.trim(name == null
                    ? null
                    : String.valueOf(name)).toLowerCase(Locale.ROOT);
            if (text.isEmpty()) {
                continue;
            }
            if (!SequenceQueryTool.TRANSFORMS.contains(text)) {
                throw new WorkspaceException(what + ": transform '" + name + "' isn't one of "
                                             + String.join(", ", SequenceQueryTool.TRANSFORMS) + ".");
            }
            transforms.add(Transform.valueOf(text.toUpperCase(Locale.ROOT)));
        }
        return transforms;
    }

    private ElasticKeyStreams.Doc target(final DocRef doc, final String what) {
        try {
            final ElasticKeyStreams.Target target = keyStreamsProvider.get().target(List.of(doc));
            if (target == null || target.docs().isEmpty()) {
                throw new UnreadableSource(what, doc.getName(), "Elastic Index '" + doc.getName() + "' can't be "
                                                                + "read: its cluster gave nothing for it");
            }
            return target.docs().getFirst();
        } catch (final Refusal refusal) {
            if (refusal.reason() == ElasticKeyStreams.Reason.STOPPED) {
                throw new TaskTerminatedException();
            }
            throw new UnreadableSource(what, doc.getName(), refusal.getMessage());
        } catch (final PermissionException e) {
            throw new UnreadableSource(what, doc.getName(), "you can't use Elastic Index '" + doc.getName() + "'");
        }
    }

    // True where the call names no sources (or asks the user): they are chosen.
    private static boolean asksSources(final ToolCall request) {
        final Object given = argsMap(request).get(SOURCES_ARG);
        return given == null || (given instanceof final String text && (text.isBlank()
                                                                        || ASK_SOURCES.equalsIgnoreCase(
                text.strip())));
    }

    // The key streams, each side on a filtered index (an attached table's data source) under its filter.
    private ElasticKeyStreams keyStreams(final SourceFilters filters) {
        return filters.keyStreams(keyStreamsProvider.get());
    }

    // ES|QL, each request on a filtered index under its filter; null where ES|QL isn't there.
    private ElasticEsql esql(final SourceFilters filters) {
        return filters.esql(elasticEsqlProvider.get());
    }

    // The sources asked in the chat's form, once per person in a chat (not again for the same user's second call with a
    // period): the user's answer for them in an earlier call reused where it still
    // gives sources, else asked, the answer kept (this call, made again once each of its forms is answered, is given
    // its own answers by the chat). Where no form can ask, chosen as before, nothing reused or kept.
    private TimelineSourceChoice.Chosen askedOnce(final ToolCall request,
                                                  final ToolCallContext context,
                                                  final Who who,
                                                  final Instant from,
                                                  final Instant to,
                                                  final AttachedSources.Attached attached,
                                                  final Instant tableFrom,
                                                  final Instant tableTo) {
        final boolean canAsk = context.session().isChat() && context.userQuestions().canAsk();
        final SessionWorkspace workspace = canAsk
                ? context.workspace().orElse(null)
                : null;
        final TimelineSourceChoice.Answer earlier = TimelineSourceAnswers.find(workspace, who.label(), request.id());
        final TimelineSourceChoice.Chosen reused = earlier == null
                ? null
                : sourceChoice.reuse(earlier, context, from, to, attached);
        if (reused != null) {
            return reused;
        }
        final TimelineSourceChoice.Chosen chosen = sourceChoice.choose(request, context,
                ToolName.ACTIVITY_TIMELINE.id(), from, to, attached,
                tableFrom, tableTo);
        TimelineSourceAnswers.keep(workspace, who.label(), chosen.answer(), request.id());
        return chosen;
    }

    // The default sources an AGENTS doc at the top of the tree names (## Sources, - timeline: ...), each an Elastic
    // Index the user can use; null where none is named, or none named can be used.
    private TimelineSourceChoice.Chosen agentsSources(final ToolCallContext context) {
        final InstructionRules.SourcesRule rule = agentInstructions.sourcesRuled(context.session(),
                InstructionRules.TIMELINE_SOURCES).orElse(null);
        if (rule == null) {
            return null;
        }
        final List<DocRef> found = new ArrayList<>();
        final List<String> missing = new ArrayList<>();
        for (final String name : rule.sources()) {
            final List<DocRef> docs = dataSourceAccess.find(name).stream()
                    .filter(doc -> ElasticIndexDoc.TYPE.equals(doc.getType()))
                    .toList();
            if (docs.size() == 1) {
                if (!found.contains(docs.getFirst())) {
                    found.add(docs.getFirst());
                }
            } else {
                missing.add(name);
            }
        }
        if (found.isEmpty()) {
            return null;
        }
        return new TimelineSourceChoice.Chosen(found, false, "the AGENTS doc's ## Sources (" + rule.from() + ")"
                                                              + (missing.isEmpty()
                ? ""
                : "; not one Elastic Index you can use: " + String.join(", ", missing)));
    }

    // The data source a source names, by uuid or name: any the user can use.
    private DocRef dataSource(final String given) {
        final List<DocRef> found = dataSourceAccess.find(given);
        if (found.size() == 1) {
            return found.getFirst();
        } else if (found.size() > 1) {
            final StringBuilder sb = new StringBuilder("Several data sources you can use are called '")
                    .append(given).append("'. Give the uuid of the one you mean:");
            found.forEach(docRef -> sb.append("\n- ").append(DataSourceAccess.describe(docRef)));
            throw new WorkspaceException(sb.toString());
        }
        throw new WorkspaceException("No data source with uuid or name '" + given + "' that you can use. "
                                     + "list_data_sources gives those you can.");
    }

    private static String text(final Object value) {
        if (value == null) {
            return null;
        }
        final String text = String.valueOf(value).strip();
        return text.isEmpty()
                ? null
                : text;
    }

    private void audit(final ToolCallContext context,
                       final List<Source> sources,
                       final Read read,
                       final String entity,
                       final Period period) {
        for (int i = 0; i < sources.size(); i++) {
            final Source source = sources.get(i);
            final StringBuilder sb = new StringBuilder("activity timeline of ").append(entity).append(" (")
                    .append(ToolName.ACTIVITY_TIMELINE.id()).append(")\nuser field: ").append(source.userField());
            for (final RoleRead role : source.roles()) {
                sb.append("\n").append(role.tag()).append(": ").append(role.filter());
            }
            sb.append("\ntime: ").append(period.timeRange().getFrom()).append(" to ").append(period.timeRange()
                    .getTo());
            auditLog.searched(context.session(), source.doc(), sb.toString(), i < read.counts().size()
                    ? read.counts().get(i)
                    : 0L, "Activity timeline by the " + ToolName.ACTIVITY_TIMELINE.id() + " tool");
        }
    }

    // ------------------------------------------------------------------------------------------------
    // Characterisation

    private Characterised characterise(final ToolCall request,
                                       final ToolCallContext context,
                                       final SessionWorkspace workspace,
                                       final AiWorkspaceConfig config,
                                       final Built built,
                                       final Map<String, Event> byId,
                                       final List<String> names,
                                       final String folder,
                                       final ToolTimeZone zone,
                                       final List<TimelinePeriods.Period> periods,
                                       final ThematicSpans.Plan themes,
                                       final Set<LocalDate> priorityDays,
                                       final LaneQuestion laneQuestion,
                                       final CharacteriseView view,
                                       final EventLabels eventLabels) {
        final WorkspacePath correctionsPath = WorkspacePath.parse(folder + CORRECTIONS_FILE);
        final WorkspacePath cachePath = WorkspacePath.parse(folder + CACHE_FILE);
        final List<Map<String, Object>> corrections = new ArrayList<>(readList(workspace, correctionsPath));
        final List<Map<String, Object>> given = givenCorrections(request);
        corrections.addAll(given);
        if (!given.isEmpty()) {
            // Kept with the investigation, so a re-run keeps them.
            workspace.write(correctionsPath, JsonUtil.writeValueAsString(corrections, true), null);
        }
        final Timeline timeline = view.timeline(built.combined(), byId);
        context.progress().report("Characterising " + timeline.sessions().size() + " session(s)");
        final ActivityCharacterisation.Level effort = effortArg(request);
        final ActivityCharacterisation.Settings settings = new ActivityCharacterisation.Settings(
                Math.max(1, config.getCharacteriseExcerptChars()), Math.max(1, config.getCharacteriseBatchItems()),
                Math.max(0, config.getCharacteriseMaxCalls()), effort == ActivityCharacterisation.Level.THOROUGH,
                Math.max(1, config.getCharacteriseWorkers()), zone.zone(), corrections,
                readCache(workspace, cachePath), estimate -> askLevel(request, context, estimate, effort,
                laneQuestion), periods, context.progress()).withThemes(themes.pending(), priorityDays)
                .withTopLinks(Math.max(1, config.getCharacteriseTopLinks()))
                .withNamed(ThematicSpans.toName(themes, built.spans(), actionCounts(eventLabels, byId)))
                .withActions(actionCounts(eventLabels, byId));
        final Characterised characterised = ActivityCharacterisation.characterise(timeline, view.events(byId),
                names, built.spans().stream().filter(TimelineSpans.Span::isItem).toList(), settings,
                context.sideCalls()).withNotesFirst(view.notes());
        if (!characterised.cache().isEmpty()) {
            workspace.write(cachePath, JsonUtil.writeValueAsString(characterised.cache(), false), null);
        }
        return characterised;
    }

    // Counts events' actions as their labels show them, by the events' ids, for the naming call to offer each
    // theme and task it names the actions it picks its own from.
    private static ActivityCharacterisation.ActionCounts actionCounts(final EventLabels eventLabels,
                                                                      final Map<String, Event> byId) {
        return eventIds -> eventLabels.actionCounts(NullSafe.list(eventIds).stream()
                .map(byId::get)
                .filter(Objects::nonNull)
                .toList());
    }

    // The effort the call names, or null.
    private ActivityCharacterisation.Level effortArg(final ToolCall request) {
        final String effort = NullSafe.trim(stringArg(request, EFFORT_ARG)).toLowerCase(Locale.ROOT);
        return switch (effort) {
            case "quick" -> ActivityCharacterisation.Level.QUICK;
            case "standard" -> ActivityCharacterisation.Level.STANDARD;
            case "thorough" -> ActivityCharacterisation.Level.THOROUGH;
            default -> null;
        };
    }

    // Before anything goes to the model, the user is asked for the model effort: Quick, Standard (the default) or
    // Thorough, each with its model calls and rough time, the thematic
    // spans' counted in. Where no form can be shown, the effort the call names, else Quick: the model (over /mcp the
    // client's, by sampling) isn't spent unasked. Where the default lanes collapse, the same form asks for the lanes.
    private ActivityCharacterisation.Chosen askLevel(final ToolCall request,
                                                     final ToolCallContext context,
                                                     final ActivityCharacterisation.Estimate estimate,
                                                     final ActivityCharacterisation.Level effort,
                                                     final LaneQuestion laneQuestion) {
        if (!context.session().isChat() || !context.userQuestions().canAsk()) {
            return new ActivityCharacterisation.Chosen(Objects.requireNonNullElse(effort,
                    ActivityCharacterisation.Level.QUICK), false);
        }
        final List<String> choices = List.of(LEVEL_QUICK, LEVEL_STANDARD, LEVEL_THOROUGH);
        final Map<String, Object> field = new LinkedHashMap<>();
        field.put("type", "string");
        field.put("title", LEVEL_TITLE);
        field.put("enum", choices);
        field.put("default", switch (Objects.requireNonNullElse(effort, ActivityCharacterisation.Level.STANDARD)) {
            case QUICK -> LEVEL_QUICK;
            case STANDARD -> LEVEL_STANDARD;
            case THOROUGH -> LEVEL_THOROUGH;
        });
        final boolean withLanes = laneQuestion != null && !laneQuestion.asked();
        final Map<String, Object> properties = new LinkedHashMap<>();
        properties.put(BEYOND_FORM, field);
        if (withLanes) {
            properties.put(LANES_FIELD, laneQuestion.field());
        }
        final Map<String, Object> form = new LinkedHashMap<>();
        form.put("type", "object");
        form.put("properties", properties);
        form.put("required", List.copyOf(properties.keySet()));
        final ElicitResult answer = context.formTitled("Timeline detail").userQuestions()
                .ask(ToolName.ACTIVITY_TIMELINE.id(),
                UserQuestions.formCallId(request.id(),
                BEYOND_FORM), withLanes
                ? levelQuestion(estimate) + " " + laneQuestion.question()
                : levelQuestion(estimate), form);
        McpElicitations.unlessSentInstead(answer, LEVEL_TITLE, ToolName.ACTIVITY_TIMELINE.id(), "");
        if (withLanes) {
            laneQuestion.answered(answer);
        }
        final String chosen = answer.action() == ElicitResult.Action.ACCEPT
                ? String.valueOf(NullSafe.map(answer.content()).get(BEYOND_FORM))
                : LEVEL_QUICK;
        final ActivityCharacterisation.Level level = switch (chosen) {
            case LEVEL_STANDARD -> ActivityCharacterisation.Level.STANDARD;
            case LEVEL_THOROUGH -> ActivityCharacterisation.Level.THOROUGH;
            default -> ActivityCharacterisation.Level.QUICK;
        };
        return new ActivityCharacterisation.Chosen(level, true);
    }

    /// @param estimate What each level would send.
    /// @return The form's question: what is to be asked, and each level's model calls and rough time.
    static String levelQuestion(final ActivityCharacterisation.Estimate estimate) {
        final StringBuilder sb = new StringBuilder("Characterising asks the model, outside this conversation");
        if (estimate.items() > 0) {
            sb.append(", about ").append(estimate.items()).append(" loose item(s) (").append(estimate.questions())
                    .append(" distinct text(s))");
        }
        if (estimate.themeQuestions() > 0) {
            sb.append(estimate.items() > 0
                    ? " and "
                    : ", about ").append(estimate.themeQuestions()).append(" task question(s)");
        }
        sb.append(", and names the themes. Quick: code alone, no model calls. Standard (recommended): ")
                .append(callsAndTime(estimate, estimate.standardCalls()));
        if (estimate.standardCalls() < estimate.thoroughCalls()) {
            sb.append(", within the budget of ").append(estimate.budget()).append(" (flagged days and the most "
                                                                                  + "recent first; the rest by code)");
        }
        return sb.append(". Thorough: ").append(callsAndTime(estimate, estimate.thoroughCalls()))
                .append(". How much effort?").toString();
    }

    private static String callsAndTime(final ActivityCharacterisation.Estimate estimate, final int calls) {
        return "about " + calls + " model call(s), about " + estimate.minutes(calls) + " min";
    }

    // Where the default lanes collapse and no model effort form asked for the lanes too: a form of its own, its
    // recommendation first and the default; declined, the lanes stay by host.
    private void askLanes(final ToolCall request, final ToolCallContext context, final LaneQuestion laneQuestion) {
        final Map<String, Object> form = new LinkedHashMap<>();
        form.put("type", "object");
        form.put("properties", Map.of(LANES_FIELD, laneQuestion.field()));
        form.put("required", List.of(LANES_FIELD));
        final ElicitResult answer = context.formTitled("Timeline lanes").userQuestions()
                .ask(ToolName.ACTIVITY_TIMELINE.id(),
                UserQuestions.formCallId(request.id(),
                LANES_FORM), laneQuestion.question(), form);
        McpElicitations.unlessSentInstead(answer, LANES_TITLE, ToolName.ACTIVITY_TIMELINE.id(), "");
        laneQuestion.answered(answer);
    }

    @SuppressWarnings("unchecked")
    private static List<Map<String, Object>> givenCorrections(final ToolCall request) {
        final Object given = argsMap(request).get(CORRECTIONS_ARG);
        final List<Map<String, Object>> corrections = new ArrayList<>();
        if (given instanceof final List<?> list) {
            for (final Object item : list) {
                if (item instanceof final Map<?, ?> map) {
                    corrections.add(new LinkedHashMap<>((Map<String, Object>) map));
                } else {
                    throw new WorkspaceException(CORRECTIONS_ARG + " is a list of objects: {move, to}, {merge} or "
                                                 + "{rename, label}.");
                }
            }
        } else if (given != null) {
            throw new WorkspaceException(CORRECTIONS_ARG + " is a list of objects: {move, to}, {merge} or "
                                         + "{rename, label}.");
        }
        return corrections;
    }

    @SuppressWarnings("unchecked")
    private static List<Map<String, Object>> readList(final SessionWorkspace workspace, final WorkspacePath path) {
        if (workspace.find(path).isEmpty()) {
            return List.of();
        }
        try {
            final String text = String.join("\n", workspace.readLines(path, 0, Integer.MAX_VALUE));
            final List<?> list = JsonUtil.readValue(text, List.class);
            final List<Map<String, Object>> maps = new ArrayList<>();
            for (final Object item : list) {
                if (item instanceof final Map<?, ?> map) {
                    maps.add((Map<String, Object>) map);
                }
            }
            return maps;
        } catch (final RuntimeException e) {
            throw new WorkspaceException(path + " can't be read as the corrections it holds: " + e.getMessage());
        }
    }

    @SuppressWarnings("unchecked")
    /// Removes the tables an older Stroom wrote by other names ([#OLD_FILES]) from the timeline's folder, so none is
    /// read beside the ones this run wrote, and the last run's tables redrawn for some themes or tasks
    /// ([TimelineRedraw#redrawn]).
    ///
    /// @param workspace The chat's workspace.
    /// @param folder    The timeline's folder.
    static void removeOldFiles(final SessionWorkspace workspace, final String folder) {
        for (final String old : OLD_FILES) {
            final WorkspacePath path = WorkspacePath.parse(folder + old);
            if (workspace.find(path).isPresent()) {
                workspace.delete(path);
            }
        }
        // The last run's tables redrawn for some themes or tasks, which are of its ids.
        TimelineRedraw.redrawn(workspace, folder).forEach(workspace::delete);
    }

    private static Map<String, Map<String, Object>> readCache(final SessionWorkspace workspace,
                                                              final WorkspacePath path) {
        if (workspace.find(path).isEmpty()) {
            return Map.of();
        }
        try {
            final String text = String.join("\n", workspace.readLines(path, 0, Integer.MAX_VALUE));
            final Map<?, ?> map = JsonUtil.readValue(text, Map.class);
            final Map<String, Map<String, Object>> cache = new LinkedHashMap<>();
            map.forEach((key, value) -> {
                if (value instanceof final Map<?, ?> answer) {
                    cache.put(String.valueOf(key), (Map<String, Object>) answer);
                }
            });
            return cache;
        } catch (final RuntimeException e) {
            // A cache that can't be read is asked again.
            return Map.of();
        }
    }

    /// @param entity A user.
    /// @return A folder name for them.
    static String safe(final String entity) {
        final String safe = entity.strip().replaceAll("[^A-Za-z0-9_.-]", "_");
        return safe.length() > 60
                ? safe.substring(0, 60)
                : safe;
    }


    // --------------------------------------------------------------------------------


    /// The sources planned: each to read, each index's note, how they were chosen, the automatic sources'
    /// classifying fields, and the pairs and type roles given (by a skill or the call).
    ///
    /// @param sources   The sources.
    /// @param notes     Each index considered.
    /// @param chosen    How they were chosen.
    /// @param fields    The automatic sources' classifying fields, by place.
    /// @param pairs     The pairs given, in the order they are applied.
    /// @param overrides The types given a role, by source.
    /// @param keys      The keys the call gives spans to be bounded by, by source.
    /// @param noneOfTheirs The automatic sources left out for holding none of the person's events in the period
    ///                  (things may still have been done to them there).
    /// @param filters   The filter each source is read under.
    /// @param period    The period read: an attached table's time range where its query is read and the call gives
    ///                  none, else the call's (or the default).
    private record Plan(List<Source> sources,
                        List<SourceNote> notes,
                        String chosen,
                        Map<Integer, Fields> fields,
                        List<PairRule> pairs,
                        Map<Integer, Map<String, RoleOverride>> overrides,
                        List<KeyRule> keys,
                        List<Automatic> noneOfTheirs,
                        SourceFilters filters,
                        Period period) {

    }


    // --------------------------------------------------------------------------------


    // The period the call gives (or the default), and the one an attached table's query gives where it is read (the
    // call's, where the call gives one or no table is attached).
    private record Periods(Period call, Period table) {

    }


    // --------------------------------------------------------------------------------


    // A source as given: read by its roles (source), or classified (automatic).
    private record Prepared(Map<?, ?> spec, Source source, Automatic automatic) {

    }


    // --------------------------------------------------------------------------------


    // An automatic source's index and the fields found in it.
    private record Automatic(String name,
                             DocRef doc,
                             Map<String, ElasticEql.Field> mapping,
                             Map<String, FieldType> types,
                             Found user,
                             String host,
                             String element,
                             String action,
                             String eventType,
                             String object,
                             Described described,
                             List<Transform> transforms,
                             PersonScope.By by,
                             List<String> values,
                             String leftOut,
                             List<String> suggestions,
                             Map<String, Found> mapped,
                             Map<String, List<String>> hints,
                             String account,
                             List<String> alsoObject) {

        Automatic withUser(final Found found) {
            final Map<String, Found> withIt = new LinkedHashMap<>(mapped);
            withIt.put(InstructionRules.USER_FIELD, found);
            final Map<String, List<String>> hinted = new LinkedHashMap<>(hints);
            hinted.remove(InstructionRules.USER_FIELD);
            return new Automatic(name, doc, mapping, types, found, host, element, action, eventType, object,
                    described, transforms, by, values, leftOut, withSuggestion(found), withIt, hinted, account,
                    alsoObject);
        }

        // It with the field the user gave for its event type.
        Automatic withEventType(final Found found) {
            final Map<String, Found> withIt = new LinkedHashMap<>(mapped);
            withIt.put(InstructionRules.EVENT_TYPE_FIELD, found);
            final Map<String, List<String>> hinted = new LinkedHashMap<>(hints);
            hinted.remove(InstructionRules.EVENT_TYPE_FIELD);
            return new Automatic(name, doc, mapping, types, user, host, element, action, found.field(), object,
                    described, transforms, by, values, leftOut, withSuggestion(found), withIt, hinted, account,
                    alsoObject);
        }

        // The ## Fields lines to offer, with the one of a field found by a guess or given by the user.
        private List<String> withSuggestion(final Found found) {
            final List<String> out = new ArrayList<>(suggestions);
            NullSafe.consume(found.suggestion(), out::add);
            return List.copyOf(out);
        }

        // The application, title, window and text are the call's or those mapped for the index ([TimelineFields]):
        // never guessed from a code or an element field, which say what an event was, not these (otherwise focus
        // sessions have no application).
        Source source(final List<Transform> sourceTransforms, final List<String> extraFields) {
            final boolean ids = mapping.containsKey(EqlSequenceResults.STREAM_ID)
                                && mapping.containsKey(EqlSequenceResults.EVENT_ID);
            final List<String> fetched = new ArrayList<>(extraFields);
            final Map<String, Varied> varied = varied();
            for (final Varied one : varied.values()) {
                one.fields().stream().filter(field -> !fetched.contains(field)).forEach(fetched::add);
            }
            for (final String thing : List.of(InstructionRules.SESSION_FIELD, TimelineFields.PROCESS_ID)) {
                NullSafe.consume(fieldOf(mapped, thing), field -> {
                    if (!fetched.contains(field)) {
                        fetched.add(field);
                    }
                });
            }
            // Read by person id: the logon account fetched too, for lanes by account.
            final String accountField = by == PersonScope.By.PERSON
                    ? account
                    : null;
            if (accountField != null && !fetched.contains(accountField)) {
                fetched.add(accountField);
            }
            return new Source(name, doc, user.field(), JoinKeys.kind(mapping.get(user.field()).nativeType()),
                    sourceTransforms, host, described.process(), described.title(), described.window(), object,
                    described.text(), ids, List.of(new RoleRead(Role.ACTION, null, null)), true, fetched, values,
                    by, otherUserFields(), varied, accountField, alsoObject);
        }

        // The other fields the feeding pipelines' plans put the user in, as keys of the same kind.
        private List<String> otherUserFields() {
            final List<String> out = new ArrayList<>();
            if (user == null || !user.varies()) {
                return out;
            }
            final JoinKeys.Kind kind = JoinKeys.kind(mapping.get(user.field()).nativeType());
            for (final String field : user.fields()) {
                final String key = userKey(field, mapping);
                if (key != null && !key.equals(user.field()) && !out.contains(key)
                    && JoinKeys.kind(mapping.get(key).nativeType()) == kind) {
                    out.add(key);
                }
            }
            return out;
        }

        // The things the feeding pipelines' plans put in different fields (the user aside, read by each of its
        // fields), each with its field per pipeline.
        private Map<String, Varied> varied() {
            final Map<String, Varied> out = new LinkedHashMap<>();
            mapped.forEach((thing, found) -> {
                if (!InstructionRules.USER_FIELD.equals(thing) && found.varies()) {
                    final Map<String, String> byPipeline = new LinkedHashMap<>();
                    found.byPipeline().forEach((field, pipelines) -> pipelines.forEach(pipeline ->
                            byPipeline.putIfAbsent(pipeline, field)));
                    out.put(thing, new Varied(found.field(), byPipeline, schemaPaths(thing)));
                }
            });
            return out;
        }

        Fields fields(final String detectedElement) {
            // The command line's field, unless it is the text's already.
            final String command = commandField(mapping);
            return new Fields(element != null
                    ? element
                    : detectedElement, action, eventType, fieldOf(mapped, TimelineFields.PROCESS_ID),
                    command == null || command.equals(described.text())
                            ? null
                            : command);
        }
    }


    // --------------------------------------------------------------------------------


    // The fields the call names for an automatic source's events' application, window title, window and text, each
    // null if not named.
    private record Described(String process, String title, String window, String text) {

    }


    // --------------------------------------------------------------------------------


    // What a probe found: the field holding the EventDetail element, or null.
    // The thematic spans' plan, with its cache and where the cache is kept.
    private record Themes(ThematicSpans.Plan plan,
                          Map<String, Map<String, Object>> cache,
                          WorkspacePath path) {

    }


    // --------------------------------------------------------------------------------


    private record Probed(String element) {

    }


    // --------------------------------------------------------------------------------


    // Whose timeline: a person id (or null), the logon ids, and the entity given (or null).
    private record Who(String person, List<String> logons, String entity) {

        // How the result names them: the person id, else the entity given (its other written forms in logon_ids
        // are its own accounts, each counted), else the logon ids.
        String label() {
            if (person != null) {
                return person;
            }
            return entity != null
                    ? entity
                    : String.join(", ", logons);
        }

        // True for one user given alone, as before persons: tried again without its domain and in lower case.
        boolean single() {
            return person == null && logons.size() == 1;
        }
    }


    // --------------------------------------------------------------------------------


    // The period read, the person's other accounts prepared and their events read in it; or the period's overview
    // instead, where they pass the cap.
    private record Scan(Period period, TimelineAccounts.Prepared accountsFound, Read read, ToolResult overview) {

    }


    // --------------------------------------------------------------------------------


    // The week to the person's latest events, where the default period held none (null where it isn't read), and
    // each source's first and last events at any time.
    private record LatestWeek(Period period, List<EventRange> ranges) {

    }


    // --------------------------------------------------------------------------------


    // What the Events XML read gave, and its summary.
    private record XmlOutcome(EventXmlFacts xml, XmlRead summary, List<XmlPaths> paths) {

    }


    // --------------------------------------------------------------------------------


    // What a read of events' Events XML gave: their facts (those reused, and those read), and the read's counts.
    private record XmlFactsRead(EventXmlFacts facts, TimelineEventXml.Read read) {

    }


    // --------------------------------------------------------------------------------


    // A run's reads of the Events XML: through the facts the chat keeps of the events read before, loaded at the
    // first read (and only where the user may view data; else this run's alone), kept again after each.
    private static final class XmlReads {

        private final TimelineEventXml eventXml;
        private final SessionWorkspace workspace;
        private final WorkspacePath path;
        private final long maxBytes;
        private TimelineXmlCache cache;

        private XmlReads(final TimelineEventXml eventXml,
                         final SessionWorkspace workspace,
                         final WorkspacePath path,
                         final long maxBytes) {
            this.eventXml = eventXml;
            this.workspace = workspace;
            this.path = path;
            this.maxBytes = maxBytes;
        }

        private TimelineXmlCache cache() {
            if (cache == null) {
                cache = eventXml.canViewData()
                        ? TimelineXmlCache.load(workspace, path, TimelineXmlCache.VERSION)
                        : TimelineXmlCache.forThisRun();
            }
            return cache;
        }

        private void keep() {
            if (cache != null) {
                cache.write(workspace, path, TimelineXmlCache.VERSION, maxBytes);
            }
        }
    }


    // --------------------------------------------------------------------------------


    // The question asking how to lay out the spans view's lanes where the default collapses, and its answer: asked
    // once, in the model effort's form or one of its own.
    private static final class LaneQuestion {

        private final TimelineLaneAdvice.Advice advice;
        private final List<TimelineLaneAdvice.Option> choices;
        private boolean asked;
        private TimelineLanes.Choice chosen;

        private LaneQuestion(final TimelineLaneAdvice.Advice advice) {
            this.advice = advice;
            this.choices = advice.choices();
        }

        // The form's field: the choices as said, the recommendation first and the default.
        private Map<String, Object> field() {
            final Map<String, Object> field = new LinkedHashMap<>();
            field.put("type", "string");
            field.put("title", LANES_TITLE);
            field.put("enum", choices.stream().map(TimelineLaneAdvice.Option::said).toList());
            field.put("default", choices.getFirst().said());
            return field;
        }

        private String question() {
            final String why = advice.why();
            return Character.toUpperCase(why.charAt(0)) + why.substring(1) + ". How should its lanes be laid out?";
        }

        // The answer's lanes: by host (null) where declined, unanswered or kept.
        private void answered(final ElicitResult answer) {
            asked = true;
            if (answer.action() != ElicitResult.Action.ACCEPT) {
                return;
            }
            final Object given = NullSafe.map(answer.content()).get(LANES_FIELD);
            chosen = choices.stream()
                    .filter(option -> option.said().equals(String.valueOf(given)))
                    .findFirst()
                    .filter(option -> !TimelineLanes.HOST.equals(option.lanes()))
                    .map(option -> TimelineLanes.parse(option.lanes()))
                    .orElse(null);
        }

        private boolean asked() {
            return asked;
        }

        private TimelineLanes.Choice chosen() {
            return chosen;
        }
    }


    // --------------------------------------------------------------------------------


    // A source that can't be read: its cluster refusing (no credentials, say), or the user not allowed to use it.
    private static final class UnreadableSource extends WorkspaceException {

        // What a source left out for this is said to be, before its reason.
        private static final String LEFT_OUT = "it can't be read: ";

        private final String index;
        private final String reason;

        private UnreadableSource(final String what, final String index, final String reason) {
            super(what + ": " + reason + ".");
            this.index = index;
            this.reason = reason;
        }

        // The index's name.
        private String index() {
            return index;
        }

        // Why it was left out, as its note says.
        private String leftOut() {
            return LEFT_OUT + reason;
        }
    }


    // --------------------------------------------------------------------------------


    // The identity source read, the identity lines to offer, and how to read it again for more accounts (null for
    // none).
    private record IdentityRead(IdentitySources.Found found,
                                List<AccountLinking.Offer> offers,
                                IdentitySources.Lookup lookup) {

    }
}
